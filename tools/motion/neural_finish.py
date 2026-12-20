"""Optional Hype motion finishing pass. Input and output are one private in-memory shot."""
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


def models(torch):
    from spandrel import ModelLoader

    import_net("model.warplayer", "warplayer.py")
    motion = import_net("hype_rife", "IFNet_HDv3.py").IFNet()
    weights = torch.load(ROOT / "flownet.pkl", map_location="cpu", weights_only=True)
    state = {k.removeprefix("module."): w for k, w in weights.items()}
    motion.load_state_dict({k: v for k, v in state.items() if not k.startswith(("teacher.", "caltime."))})
    state = torch.load(ROOT / "RealESRGAN_x2plus.pth", map_location="cpu", weights_only=True)
    detail = ModelLoader().load_from_state_dict(state.get("params_ema", state))
    if detail.scale != 2:
        raise ValueError("Unexpected super-resolution model")
    return motion.cuda().eval(), detail.cuda().half().eval()


def times(source_frames, frames):
    if source_frames < 2 or not 2 <= frames <= 720:
        raise ValueError("Unexpected frame count")
    for i in range(frames):
        first, remainder = divmod(i * (source_frames - 1), frames - 1)
        yield first, remainder / (frames - 1)


def h264_options(seconds):
    # Keep the entire packet, including a two-second VBV buffer, below 50 MB.
    # Short, detailed shots can use the same peak rate as the FHD master.
    if not 1 <= seconds <= 30:
        raise ValueError("Invalid duration")
    peak = min(26000, 360000 // (seconds + 2))
    return {"preset": "fast", "crf": "14", "maxrate": f"{peak}k", "bufsize": f"{2 * peak}k"}


def render(clip, count, seconds, device, monitor, lock=None):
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
    camera = lock(frames) if lock is not None else None
    h, w = frames[0].shape[:2]
    area = w > h
    if area != bool(getattr(camera, "partial", False)):
        raise ValueError("Missing or unexpected area composition")
    out_height = 612 if area else 1920
    width = max(1080, round(out_height * w / h / 2) * 2)
    height = max(out_height, round(1080 * h / w / 2) * 2)
    top, left = (height - out_height) // 2, (width - 1080) // 2

    def resize(rgb, interpolation):
        image = cv.resize(rgb, (width, height), interpolation=interpolation)
        return image[top:top + out_height, left:left + 1080]

    def gpu(index):
        return torch.from_numpy(frames[index]).permute(2, 0, 1)[None].cuda().float().div_(255)

    def cpu(tensor):
        return tensor[0].float().clamp(0, 1).mul_(255).round_().byte().permute(1, 2, 0).contiguous().cpu().numpy()

    def interpolate(index, fraction):
        x = gpu(index)
        if fraction <= .01:
            return x
        y = gpu(index + 1)
        if fraction >= .99:
            return y
        pair = nn.pad(torch.cat((x, y), dim=1), (0, -w % 64, 0, -h % 64), mode="replicate")
        result = motion(pair, timestep=fraction, scale_list=[16, 8, 4, 2, 1])[2][-1]
        return result[:, :, :h, :w].clamp_(0, 1)

    output = io.BytesIO()
    with torch.inference_mode(), av.open(output, "w", format="mp4") as dest:
        motion, detail = models(torch)
        stream = dest.add_stream("libx264", rate=24, options=h264_options(seconds))
        stream.width, stream.height, stream.pix_fmt, stream.thread_count = 1080, 1920, "yuv420p", 2
        # H.264 value 1 denotes BT.709 for these three properties. Mark TV range as well.
        context = stream.codec_context
        context.colorspace = context.color_primaries = context.color_trc = context.color_range = 1
        previous = None
        for i, fraction in times(count, seconds * 24):
            check()
            raw = interpolate(i, fraction)
            base = resize(cpu(raw), cv.INTER_LANCZOS4)
            padded = nn.pad(raw, (12, 12, 12, 12), mode="reflect")
            restored = detail(padded.half())[:, :, 24:-24, 24:-24]
            enlarged = resize(cpu(restored), cv.INTER_AREA if w * 2 >= width else cv.INTER_LANCZOS4)
            correction = cv.subtract(enlarged, base, dtype=cv.CV_32F)
            # Smooth only the neural correction, and only on stationary edges.
            if previous is not None:
                last, old = previous
                change = cv.cvtColor(cv.absdiff(last, base), cv.COLOR_RGB2GRAY)
                delta = cv.boxFilter(change, cv.CV_32F, (5, 5))
                weight = np.maximum(0., 1. - delta / 7.) * .49
                correction = cv.blendLinear(correction, old, 1. - weight, weight)
            previous = base, correction
            image = cv.addWeighted(base, 1., correction, .67, 0., dtype=cv.CV_8U)
            if camera is not None:
                image = camera.apply(image, (i + fraction) / (count - 1))
            # Convert the RGB values using the same matrix advertised in the bitstream.
            frame = av.VideoFrame.from_ndarray(image, format="rgb24")
            for packet in stream.encode(frame.reformat(format="yuv420p", dst_colorspace="ITU709")):
                dest.mux(packet)
        for packet in stream.encode():
            dest.mux(packet)
    return output.getvalue(), camera is not None and getattr(camera, "stabilized", True)
