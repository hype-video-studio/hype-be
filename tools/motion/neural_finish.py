"""Optional Hype motion finishing pass. Input and output are one private in-memory shot."""
from functools import lru_cache
import hashlib
import importlib.util
import io
from pathlib import Path
import sys

# Reuse a verified, offline installation. Never import code from the caller's media path.
FILES = {
    "warplayer.py": (1209, "feb3af9475b724749b023d1913c3b135431eff13d0045b8efb472a699058385f"),
    "IFNet_HDv3.py": (6433, "655b4c772b037967b86c2dd31c8fa3b5323b79dd9a0e0088708d89149bbc8a32"),
    "flownet.pkl": (24636301, "6615790efd627772917205db291f51cd392528a157ecbb2ecaeec3bff8eb6de2"),
    "RealESRGAN_x2plus.pth": (67061725, "49fafd45f8fd7aa8d31ab2a22d14d91b536c34494a5cfe31eb5d89c2fa266abb"),
}
ROOT = Path("hype-finish")


def installed(root=ROOT, verify=False):
    try:
        if root.is_symlink() or not root.is_dir():
            return False
        for name, (size, expected) in FILES.items():
            file = root / name
            if not file.is_file() or file.is_symlink() or file.stat().st_size != size:
                return False
            if verify:
                with file.open("rb") as source:
                    if hashlib.file_digest(source, "sha256").hexdigest() != expected:
                        return False
        return True
    except OSError:
        return False


def import_net(name, source):
    spec = importlib.util.spec_from_file_location(name, ROOT / source)
    module = importlib.util.module_from_spec(spec)
    sys.modules[name] = module
    spec.loader.exec_module(module)
    return module


def motion_model(torch):
    import_net("model.warplayer", "warplayer.py")
    motion = import_net("hype_rife", "IFNet_HDv3.py").IFNet()
    weights = torch.load(ROOT / "flownet.pkl", map_location="cpu", weights_only=True)
    state = {k.removeprefix("module."): w for k, w in weights.items()}
    motion.load_state_dict({k: v for k, v in state.items() if not k.startswith(("teacher.", "caltime."))})
    return motion.cuda().eval()


def models(torch, *, native=False):
    motion = motion_model(torch)
    if native:
        return motion, None
    from spandrel import ModelLoader

    state = torch.load(ROOT / "RealESRGAN_x2plus.pth", map_location="cpu", weights_only=True)
    detail = ModelLoader().load_from_state_dict(state.get("params_ema", state))
    if detail.scale != 2:
        raise ValueError("Unexpected super-resolution model")
    return motion, detail.cuda().half().eval()


def times(source_frames, frames):
    if source_frames < 2 or not 2 <= frames <= 720:
        raise ValueError("Unexpected frame count")
    for i in range(frames):
        first, remainder = divmod(i * (source_frames - 1), frames - 1)
        yield first, remainder / (frames - 1)


def motion_samples(count, output_count, load, interpolate):
    """Sample monotonically. A restored image can be shared by many output frames."""
    cached = lru_cache(maxsize=2)(load)
    for index, fraction in times(count, output_count):
        if fraction <= .01:
            image = cached(index)
        elif fraction >= .99:
            image = cached(index + 1)
        else:
            image = interpolate(cached(index), cached(index + 1), fraction)
        yield (index + fraction) / (count - 1), image


def keep_source(guide, corrected, amount):
    """Constrain the enlarged frame to match its source when scaled back down."""
    import cv2 as cv

    small = cv.resize(corrected, guide.shape[1::-1], interpolation=cv.INTER_AREA)
    lost = cv.subtract(guide, small, dtype=cv.CV_32F)
    recovery = cv.resize(lost, corrected.shape[1::-1], interpolation=cv.INTER_CUBIC)
    return cv.addWeighted(corrected, 1., recovery, amount, 0., dtype=cv.CV_8U)


def softness(frames):
    """Choose one strength per shot. Compare edge energy at two blur radii."""
    import cv2 as cv
    import numpy as np

    values = []
    for i in np.linspace(0, len(frames) - 1, 5, dtype=int):
        y = cv.cvtColor(frames[i], cv.COLOR_RGB2GRAY)
        narrow = cv.GaussianBlur(y, (5, 5), .77)
        broad = cv.GaussianBlur(narrow, (7, 7), 1.25)
        energy = cv.norm(y, broad)
        if energy > 0:
            values.append(cv.norm(y, narrow) / energy)
    if not values:
        return 0.
    return float(np.clip((.55 - np.median(values)) / .10, 0., 1.))


def finish_detail(guide, base, correction, soft):
    """Limit false texture, recover edge contrast, then check against the source."""
    import cv2 as cv
    import numpy as np

    if guide.shape[1] == 720:
        # HD retains more source detail and is interpolated after this pass.
        change = np.clip(correction, -18., 18.)
        result = cv.addWeighted(base, 1., change, .18 + .36 * soft, 0., dtype=cv.CV_8U)
        return keep_source(guide, result, .87 - .15 * soft)

    # 480p needs extra local contrast. Limit the boost on sharp edges.
    amount, recovery = .36 + .25 * soft, .70 - .51 * soft
    blur = cv.GaussianBlur(base, (0, 0), 1.76)
    contrast = np.clip(cv.subtract(base, blur, dtype=cv.CV_32F), -18., 18.)
    change = cv.addWeighted(np.clip(correction, -38., 38.), amount, contrast, .1 + .11 * soft, 0.)
    result = cv.add(base, change, dtype=cv.CV_8U)
    return keep_source(guide, result, recovery)


def h264_options(seconds):
    # Keep the entire packet, including a two-second VBV buffer, below 50 MB.
    # Short, detailed shots can use the same peak rate as the FHD master.
    if not 1 <= seconds <= 30:
        raise ValueError("Invalid duration")
    peak = min(26000, 360000 // (seconds + 2))
    return {"preset": "fast", "crf": "14", "maxrate": f"{peak}k", "bufsize": f"{2 * peak}k"}


def native_strip(image):
    """Keep the same pixels as the selected portrait rectangle, with no resize."""
    if image.shape != (704, 1088, 3):
        raise ValueError("Unexpected full-width area")
    return image[46:658, 4:1084]


def render(clip, count, seconds, device, monitor, lock=None, *, native=False):
    if native and (count != 49 or lock is None):
        raise ValueError("Incomplete full-width area")
    if not 1 <= seconds <= 30 or count not in (29, 45, 49, 65, 81) or not installed(verify=True):
        raise ValueError("Unsupported shot or incomplete local installation")
    import av
    import cv2 as cv
    import numpy as np
    import torch
    import torch.nn.functional as nn

    torch.set_num_threads(2)
    cv.setNumThreads(2)
    torch.cuda.set_device(device)
    check = monitor(torch, device)
    if torch.cuda.mem_get_info()[0] < 3900 * 1024**2:
        raise RuntimeError("GPU unavailable")
    with av.open(io.BytesIO(clip), format="mp4") as source:
        video = source.streams.video[0]
        sizes = ((720, 1280),) if count in (29, 45) else (
            (288, 512), (384, 672), (480, 840), (480, 848), (480, 854), (848, 480))
        if native:
            sizes = ((1088, 704),)
        if (video.width, video.height) not in sizes:
            raise ValueError("Unexpected resolution")
        frames = []
        for frame in source.decode(video):
            if len(frames) >= count or (frame.width, frame.height) != (video.width, video.height):
                raise ValueError("Unexpected video")
            frames.append(frame.to_ndarray(format="rgb24"))
        if len(frames) != count:
            raise ValueError("Incomplete video")
    # Analyse the original samples only, before neural texture can bias tracking.
    tracking = [native_strip(frame) for frame in frames] if native else frames
    camera = lock(tracking) if lock is not None else None
    h, w = frames[0].shape[:2]
    area = w > h
    if area != bool(getattr(camera, "partial", False)):
        raise ValueError("Missing or unexpected area composition")
    out_height = 612 if area else 1920
    width = max(1080, round(out_height * w / h / 2) * 2)
    height = max(out_height, round(1080 * h / w / 2) * 2)
    top, left = (height - out_height) // 2, (width - 1080) // 2

    def gpu(array):
        return torch.from_numpy(array).permute(2, 0, 1)[None].cuda().float().div_(255)

    def cpu(tensor):
        return tensor[0].float().clamp(0, 1).mul_(255).round_().byte().permute(1, 2, 0).contiguous().cpu().numpy()

    # Restore each selected HD frame once, then use that texture to estimate
    # motion at FHD. Keep the lower-memory interpolation path for small inputs.
    restore_first = w == 720
    soft = softness(frames) if not native and min(h, w) >= 480 else None
    previous = None

    def restore(raw):
        nonlocal previous
        guide = cpu(raw)
        base = cv.resize(guide, (width, height), interpolation=cv.INTER_LANCZOS4)
        padded = nn.pad(raw, (12, 12, 12, 12), mode="reflect")
        restored = detail(padded.half())[:, :, 24:-24, 24:-24]
        method = cv.INTER_AREA if w * 2 >= width else cv.INTER_LANCZOS4
        enlarged = cv.resize(cpu(restored), (width, height), interpolation=method)
        correction = cv.subtract(enlarged, base, dtype=cv.CV_32F)
        # Smooth only the neural correction, and only on stationary edges.
        if previous is not None:
            last, old = previous
            change = cv.cvtColor(cv.absdiff(last, base), cv.COLOR_RGB2GRAY)
            delta = cv.boxFilter(change, cv.CV_32F, (5, 5))
            weight = np.maximum(0., 1. - delta / 7.) * .49
            correction = cv.blendLinear(correction, old, 1. - weight, weight)
        previous = base, correction
        # Reproject before the center crop so pixels stay aligned at every aspect ratio.
        if soft is None:
            full = cv.addWeighted(base, 1., correction, .67, 0., dtype=cv.CV_8U)
        else:
            full = finish_detail(guide, base, correction, soft)
        return full[top:top + out_height, left:left + 1080]

    def load(index):
        check()
        raw = gpu(frames[index])
        return gpu(restore(raw)) if restore_first else raw

    def interpolate(x, y, fraction):
        ih, iw = x.shape[-2:]
        pair = nn.pad(torch.cat((x, y), dim=1), (0, -iw % 64, 0, -ih % 64), mode="replicate")
        result = motion(pair, timestep=fraction, scale_list=[16, 8, 4, 2, 1])[2][-1]
        return result[:, :, :ih, :iw].clamp_(0, 1)

    output = io.BytesIO()
    with torch.inference_mode(), av.open(output, "w", format="mp4") as dest:
        motion, detail = models(torch, native=native)
        stream = dest.add_stream("libx264", rate=24, options=h264_options(seconds))
        stream.width, stream.height, stream.pix_fmt, stream.thread_count = 1080, 1920, "yuv420p", 2
        # H.264 value 1 denotes BT.709 for these three properties. Mark TV range as well.
        context = stream.codec_context
        context.colorspace = context.color_primaries = context.color_trc = context.color_range = 1
        for at, raw in motion_samples(count, seconds * 24, load, interpolate):
            check()
            if native:
                image = native_strip(cpu(raw))
            else:
                image = cpu(raw) if restore_first else restore(raw)
            if camera is not None:
                image = camera.apply(image, at)
            # Convert the RGB values using the same matrix advertised in the bitstream.
            frame = av.VideoFrame.from_ndarray(image, format="rgb24")
            for packet in stream.encode(frame.reformat(format="yuv420p", dst_colorspace="ITU709")):
                dest.mux(packet)
        for packet in stream.encode():
            dest.mux(packet)
    return output.getvalue(), camera is not None and getattr(camera, "stabilized", True)
