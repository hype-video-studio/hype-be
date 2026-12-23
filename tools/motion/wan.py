"""Hype's local image-to-video process. Reads one job on stdin. Never starts an HTTP server."""
import base64
import csv
import gc
import importlib.util
import io
import json
import os
from pathlib import Path
import shutil
import tempfile
import subprocess
import sys
import threading
import time

MIB = 1024 * 1024
CLIP = "clip_vision_h.safetensors"
SMALL = "wan2.1_fun_inp_1.3B_bf16.safetensors"
TEXT = "umt5-xxl-encoder-Q5_K_M.gguf"
VAE = "wan_2.1_vae.safetensors"
HIGH = "Wan2.2-I2V-A14B-HighNoise-Q5_K_M.gguf"
LOW = "Wan2.2-I2V-A14B-LowNoise-Q5_K_M.gguf"
LORA = "wan2.2_i2v_lightx2v_4steps_lora_v1_{}_noise.safetensors"
OUTPUT = sys.stdout.buffer

# Width, height, generated samples (4n + 1), denoising steps.
# With a fixed pixel budget, 29 full 720p samples cost about as much as 65 at 480p.
SAMPLING = {
    "COMPACT": (288, 512, 49, 16),
    "DETAIL": (384, 672, 65, 22),
    "CINEMA": (480, 848, 81, 4),
    "STAGED": (480, 848, 65, 4),
    "STAGED_HD": (720, 1280, 29, 4),
    "STAGED_HD_45": (720, 1280, 45, 4),
    # Keep surrounding pixels for conditioning and RIFE. Only the central
    # 1080 by 612 region is returned to the FHD portrait.
    "STAGED_FHD_AREA": (1088, 704, 49, 4),
}
HD_PROFILES = ("STAGED_HD", "STAGED_HD_45")
STAGED_PROFILES = ("STAGED", *HD_PROFILES, "STAGED_FHD_AREA")

# Minimums in MiB, using the same field names as hardware(). The UI, initial
# admission and the rechecks between workers all use this table.
BASE = dict(memory=7400, ram=14200, free=5500, available=4650, commit=8500, loadBelow=50)
STAGED = dict(BASE, free=6000, available=6000, commit=9000)
REQUIREMENTS = {
    "COMPACT": BASE,
    # The precision preset requires strictly more than 8700 and 6200 MiB.
    "DETAIL": dict(BASE, free=8701, available=6201),
    "CINEMA": dict(BASE, free=11200, available=15800),
    "STAGED": STAGED,
    "STAGED_HD": STAGED,
    "STAGED_HD_45": STAGED,
    "STAGED_FHD_AREA": dict(STAGED, memory=8000, free=7000, available=6600, commit=9500),
}


def has_room(stats, profile):
    need = REQUIREMENTS[profile]
    # Only the staged Windows runner requires both readings to be present.
    if profile in STAGED_PROFILES and (stats["load"] < 0 or "commit" not in stats):
        return False
    return (stats["load"] < need["loadBelow"] and stats.get("commit", need["commit"]) >= need["commit"]
            and all(stats[key] >= need[key] for key in ("memory", "ram", "free", "available")))


def send(**fields):
    OUTPUT.write(json.dumps(fields, separators=(",", ":")).encode() + b"\n")
    OUTPUT.flush()


def disconnect():
    # The owner explicitly closes stdin on user cancellation and shutdown.
    try:
        if os.name == "nt":
            # A blocking CRT read on fd 0 can prevent torch from importing on Windows.
            # Poll the OS handle instead, leaving the Python descriptor free.
            import msvcrt
            import ctypes
            pipe = ctypes.c_void_p(msvcrt.get_osfhandle(0))
            waiting = ctypes.c_uint32()
            while ctypes.windll.kernel32.PeekNamedPipe(pipe, None, 0, None, ctypes.byref(waiting), None):
                if waiting.value:
                    break
                time.sleep(0.2)
        else:
            os.read(0, 1)
    finally:
        os._exit(130)


def private_only(event, args):
    if event in ("socket.connect", "socket.bind", "socket.getaddrinfo"):
        raise PermissionError("Local model network access is disabled")


def select_gpu(rows):
    """Prefer an idle, usable device over a busy device with more free memory."""
    best, score = None, None
    for row in csv.reader(rows.splitlines(), skipinitialspace=True):
        try:
            index, name, total, free, load = row
            total, free, index = int(total), int(free), int(index)
            load = int(load) if load.isdigit() else -1
        except ValueError:
            continue
        candidate = (total >= BASE["memory"], load < BASE["loadBelow"] and free >= BASE["free"], free, -load)
        if score is None or candidate > score:
            best = dict(gpu=name[:100], memory=total, free=free, load=load, index=index)
            score = candidate
    return best


def hardware():
    import psutil
    v = psutil.virtual_memory()
    stats = {"ram": v.total // MIB, "available": v.available // MIB,
             "gpu": "", "memory": 0, "free": 0, "load": 0, "index": 0}
    if os.name == "nt":
        psutil.Process().nice(psutil.BELOW_NORMAL_PRIORITY_CLASS)
        import ctypes

        class Memory(ctypes.Structure):
            _fields_ = [("size", ctypes.c_uint32), ("load", ctypes.c_uint32)] + [
                (field, ctypes.c_uint64) for field in
                ("physical", "available", "limit", "remaining", "user", "address", "extended")]
        info = Memory()
        info.size = ctypes.sizeof(info)
        if ctypes.windll.kernel32.GlobalMemoryStatusEx(ctypes.byref(info)):
            stats["commit"] = info.remaining // MIB
    else:
        os.nice(8)
    binary = shutil.which("nvidia-smi")
    if not binary and os.name == "nt":
        binary = shutil.which("nvidia-smi.exe", path=r"C:\Windows\System32")
    if not binary:
        return stats
    try:
        rows = subprocess.check_output([binary, "--query-gpu=index,name,memory.total,memory.free,utilization.gpu",
                                        "--format=csv,noheader,nounits"], encoding="utf-8", timeout=6)
        stats.update(select_gpu(rows) or {})
    except (OSError, ValueError, subprocess.SubprocessError):
        pass
    return stats


def has(roots, sub, name, expected):
    for root in roots:
        file = root / sub / name
        if file.exists():
            return not file.is_symlink() and file.is_file() and file.stat().st_size == expected
    return False


def module(name):
    # The isolated interpreter does not put this directory on sys.path.
    file = Path(__file__).with_name(name + ".py")
    spec = importlib.util.spec_from_file_location(name, file)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def staged_runner():
    return module("staged_wan")


def can_enhance():
    return (os.name == "nt" and "SystemRoot" in os.environ
            and (Path(os.environ["SystemRoot"]) / "System32/nvml.dll").is_file()
            and all(Path(__file__).with_name(file).is_file() for file in ("staged_wan.py", "neural_finish.py"))
            and module("neural_finish").installed())


def profile(comfy, roots):
    info = hardware()
    small = has(roots, "diffusion_models", SMALL, 3128957992) and has(roots, "clip_vision", CLIP, 1264219396)
    large = all(has(roots, "diffusion_models", name, 10792055296) for name in (HIGH, LOW))
    large = large and all(has(roots, "loras", LORA.format(band), 1226977424) for band in ("high", "low"))
    ready = ((comfy / "nodes.py").is_file() and (comfy / "custom_nodes/ComfyUI-GGUF/nodes.py").is_file()
             and has(roots, "text_encoders", TEXT, 4145878880) and has(roots, "vae", VAE, 253815318))
    # Installation is independent of free memory. Only profiles below can run.
    installed = []
    if ready and small:
        installed.extend(("COMPACT", "DETAIL"))
    # A compatible runner can explain memory needs even before the weights
    # are installed. Never advertise those profiles as installed or runnable.
    staged = Path(__file__).with_name("staged_wan.py").is_file() and staged_runner().supports(comfy)
    if ready and large:
        installed.append("CINEMA")
        if staged:
            installed.extend(("STAGED", *HD_PROFILES))
            if can_enhance() and camera_option():
                installed.append("STAGED_FHD_AREA")
    options = []
    problem = None
    if not installed:
        problem = "NOT_INSTALLED"
    elif info["memory"] < BASE["memory"] or info["ram"] < BASE["ram"]:
        problem = "HARDWARE"
    elif not has_room(info, "COMPACT"):
        problem = "BUSY"
    else:
        options = [key for key in installed if has_room(info, key)]
        # The ordinary 480p pass takes precedence when both versions fit.
        if "CINEMA" in options and "STAGED" in options:
            options.remove("STAGED")
        if not options:
            problem = "BUSY" if staged else "HARDWARE"
    requirements = {key: need for key, need in REQUIREMENTS.items()
                    if key in installed or key not in STAGED_PROFILES or (staged and key == "STAGED")}
    return dict(info, profiles=options, installedProfiles=installed, problem=problem, requirements=requirements)


def load_gguf(comfy):
    package = comfy / "custom_nodes/ComfyUI-GGUF/__init__.py"
    spec = importlib.util.spec_from_file_location("hype_gguf", package)
    plugin = importlib.util.module_from_spec(spec)
    sys.modules[spec.name] = plugin
    spec.loader.exec_module(plugin)
    return plugin.NODE_CLASS_MAPPINGS


def engine(comfy, roots, device, low_vram=False):
    sys.path.insert(0, str(comfy))
    sys.argv = ["hype", "--lowvram" if low_vram else "--normalvram", "--reserve-vram", "1.5", "--fp16-unet", "--fp16-vae",
                "--fp16-text-enc", "--use-pytorch-cross-attention", "--disable-auto-launch",
                "--disable-api-nodes", "--disable-all-custom-nodes"]
    import comfy.options as options
    options.enable_args_parsing()
    import torch
    torch.set_num_threads(2)
    torch.cuda.set_device(device)
    import folder_paths
    for sub in ("diffusion_models", "clip_vision", "vae", "text_encoders", "loras"):
        folder_paths.folder_names_and_paths[sub] = (
            [str(p / sub) for p in roots], {".safetensors", ".gguf"})
    import nodes
    import comfy.model_management as memory
    from comfy_extras.nodes_model_advanced import ModelSamplingSD3
    from comfy_extras.nodes_wan import WanFunInpaintToVideo, WanImageToVideo
    return torch, nodes, load_gguf(comfy), memory, ModelSamplingSD3, WanFunInpaintToVideo, WanImageToVideo


def track_camera(cv, reference, samples):
    """Accept a small global motion only when widely distributed features agree."""
    import numpy as np

    h, w = reference.shape
    points = cv.goodFeaturesToTrack(reference, 650, .002, max(6., w / 51), blockSize=5)
    if points is None or len(points) < 20:
        return None

    transforms = []
    options = dict(winSize=(23, 23), maxLevel=3)
    for sample in samples:
        gray = cv.cvtColor(sample, cv.COLOR_RGB2GRAY)
        forward, ok, error = cv.calcOpticalFlowPyrLK(reference, gray, points, None, **options)
        back, retained, _ = cv.calcOpticalFlowPyrLK(gray, reference, forward, None, **options)
        valid = (ok > 0) & (retained > 0) & (error < 27) & (np.linalg.norm(points - back, axis=2) < 1.4)
        a, b = points[valid], forward[valid]
        if len(a) < 14:
            return None
        affine, inliers = cv.estimateAffinePartial2D(a, b, ransacReprojThreshold=1.75, maxIters=500)
        if affine is None or inliers.sum() < max(12, len(a) * .4) or not np.isfinite(affine).all():
            return None
        if np.any(a[inliers.ravel() > 0].std(axis=0) < np.array([w, h]) * .11):
            return None
        transforms.append(affine)
    if len(transforms) < 3:
        return None
    path = np.array(transforms)
    corners = np.array([[0, 0, 1], [w, 0, 1], [0, h, 1], [w, h, 1]], dtype="f")
    flow = path @ corners.T - corners.T[:2]
    if np.max(np.abs(flow)) > .105 * w or np.max(np.abs(np.diff(flow, axis=0))) > .019 * w:
        return None
    smooth = cv.GaussianBlur(path.reshape(-1, 6), (1, 7), 1.16, borderType=cv.BORDER_REPLICATE)
    return smooth.reshape(-1, 2, 3)


def stationary_detail(cv, picture, samples):
    """Recover still detail only on pixels that agree throughout this shot."""
    import numpy as np
    from PIL import Image, ImageOps

    h, w = samples[0].shape[:2]
    # Keep the native 720p detail. Smaller profiles share the 480p interpolation budget.
    size = (w, h) if w >= 720 else (480, round(h * 240 / w) * 2)
    photo = np.asarray(ImageOps.fit(picture.convert("RGB"), size, method=Image.Resampling.LANCZOS))
    ref = cv.resize(photo, (w, h), interpolation=cv.INTER_AREA)
    gray = cv.cvtColor(ref, cv.COLOR_RGB2GRAY)
    path = track_camera(cv, gray, samples)
    if path is None:
        return None

    def blur(arr, radius):
        return cv.GaussianBlur(arr, (0, 0), radius)

    def confidence(value, start, end):
        t = np.clip((end - value) / (end - start), 0., 1.)
        return t * t * (3. - 2. * t)

    low = np.full_like(ref, 255)
    high = np.zeros_like(ref)
    for sample, pose in zip(samples, path):
        aligned = cv.warpAffine(sample, pose, (w, h), flags=cv.INTER_LINEAR | cv.WARP_INVERSE_MAP,
                                borderMode=cv.BORDER_REPLICATE)
        band = blur(aligned, 1.15)
        np.minimum(low, band, out=low)
        np.maximum(high, band, out=high)
    # Protect moving edges, newly revealed areas, occlusions and changes of light.
    variation = (high - low).max(axis=2)
    expected = blur(ref, 2.5).astype("f")
    error = np.maximum(abs(blur(high, 2.2) - expected), abs(blur(low, 2.2) - expected)).max(axis=2)
    edge = cv.morphologyEx(blur(gray, 1.15), cv.MORPH_GRADIENT, np.ones((5, 5), "uint8")).astype("f")
    contrast = np.minimum(60., blur(edge, 3.55))
    score = confidence(variation / (1. + contrast * .009), 6., 24.)
    score *= confidence(error / (1. + contrast * .005), 14., 38.)
    # A single shared mask avoids toggling the original texture on and off.
    safe = cv.erode(score, np.ones((3, 3), "uint8"))
    # Limit feathering to the stationary side of a moving edge. Otherwise
    # the first frame's silhouette can be baked into every generated frame.
    confidence_map = blur(safe, 2.1) * confidence(1. - blur(safe, 1.1), .30, .75)
    if np.count_nonzero((confidence_map > .5) & (edge > 14)) < .008 * w * h:
        return None
    alpha = cv.resize(confidence_map * .79, size)
    path[:, :, 2] *= size[0] / w

    def restore(index, sample):
        crop = cv.resize(sample, size, interpolation=cv.INTER_LANCZOS4)
        aligned = cv.warpAffine(photo, path[index], size, flags=cv.INTER_CUBIC, borderMode=cv.BORDER_REPLICATE)
        mask = cv.warpAffine(alpha, path[index], size)
        return cv.blendLinear(crop, aligned, 1. - mask, mask)

    return size, restore


def reference_detail(picture, samples):
    try:
        import cv2
    except (ImportError, OSError):
        return None
    try:
        cv2.setNumThreads(2)
        return stationary_detail(cv2, picture, samples)
    except cv2.error:
        return None


def encode_video(frames, torch, picture=None, *, native=False):
    import av
    if not torch.isfinite(frames).all().item() or frames.std().item() < 0.009:
        raise ValueError("Bad samples")
    samples = [frame.mul(255).clamp_(0, 255).to(torch.uint8).cpu().contiguous().numpy() for frame in frames]
    detail = reference_detail(picture, samples) if picture is not None else None
    size = detail[0] if detail else (frames.shape[2], frames.shape[1])
    memory = io.BytesIO()
    with av.open(memory, "w", format="mp4") as target:
        stream = target.add_stream("libx264", rate=16, options={"preset": "veryfast", "crf": "12" if native else "15"})
        stream.width, stream.height = size
        stream.pix_fmt = "yuv420p"
        stream.thread_count = 2
        for index, rgb in enumerate(samples):
            if detail:
                rgb = detail[1](index, rgb)
            for packet in stream.encode(av.VideoFrame.from_ndarray(rgb, format="rgb24")):
                target.mux(packet)
        for packet in stream.encode():
            target.mux(packet)
    return memory.getvalue()


def vocabulary(loader, path, shape, torch):
    # Tokenizer metadata belongs to the public model. No prompts or embeddings are cached.
    f = Path(path).stat()
    cache = Path("umt5-%d-%d.model" % (f.st_size, f.st_mtime_ns))
    if cache.is_file() and not cache.is_symlink() and 100_000 < cache.stat().st_size < 32_000_000:
        return torch.frombuffer(bytearray(cache.read_bytes()), dtype=torch.uint8)
    data = loader.gguf_tokenizer_loader(path, shape)
    with tempfile.TemporaryDirectory(dir=".") as temp:
        part = Path(temp) / "tokenizer"
        part.write_bytes(data.numpy().tobytes())
        part.replace(cache)
    return data


def prompt_vectors(torch, gguf, positive, negative):
    """Only unpack embedding rows actually used by this pair of prompts.

    The full multilingual vocabulary has over one billion values. Rows 0/1
    remain padding/EOS, and all other ids are relabelled before inference.
    """
    import comfy.sd
    import folder_paths
    from hype_gguf import loader, dequant
    path = folder_paths.get_full_path_or_raise("clip", TEXT)
    weights, _ = loader.gguf_sd_loader(path, is_text_model=True)
    words = weights.pop("token_embd.weight")
    rows, width = words.tensor_shape
    if (rows, width) != (256384, 4096):
        raise ValueError("Expected UMT5 XXL")
    weights["spiece_model"] = vocabulary(loader, path, (rows, width), torch)
    mapped = loader.sd_map_replace(weights, loader.T5_SD_MAP)
    clip = gguf["CLIPLoaderGGUF"]().load_patcher([path], comfy.sd.CLIPType.WAN, [mapped])
    prompts = [clip.tokenize(positive), clip.tokenize(negative)]
    ordered = {0: 0, 1: 1}
    for prompt in prompts:
        for batch in prompt["umt5xxl"]:
            for i, (token, weight) in enumerate(batch):
                if not isinstance(token, int) or not 0 <= token < rows:
                    raise ValueError("Unexpected token")
                batch[i] = (ordered.setdefault(token, len(ordered)), weight)
    raw = words.as_subclass(torch.Tensor).view(rows, -1)
    subset = raw.index_select(0, torch.tensor(list(ordered), dtype=torch.int64))
    lookup = dequant.dequantize(subset, words.tensor_type, (len(ordered), width)).half()
    table = clip.cond_stage_model.umt5xxl.transformer.get_input_embeddings()
    table.weight = torch.nn.Parameter(lookup, requires_grad=False)
    table.num_embeddings = len(ordered)
    clip.patcher.size = 0
    return [clip.encode_from_tokens_scheduled(prompt) for prompt in prompts]


class TiledReference:
    """Keep the reference encoder within VRAM without changing video resolution."""

    def __init__(self, vae):
        self.vae = vae

    def encode(self, pixels):
        # Spatial tiles overlap by 96 px. Keep the causal sequence together.
        return self.vae.encode_tiled(pixels, tile_x=448, tile_y=448, overlap=96)


def sample(components, profile_id, request, *, stage=None, previous=None, check=None):
    import numpy as np
    from PIL import Image
    torch, nodes, gguf, memory, sampler, inpaint, i2v = components
    cinema = profile_id == "CINEMA" or profile_id in STAGED_PROFILES
    if (profile_id in STAGED_PROFILES) != bool(stage):
        raise ValueError("Unexpected execution mode")
    width, height, count, steps = SAMPLING[profile_id]
    picture = Image.open(io.BytesIO(base64.b64decode(request["image"], validate=True)))
    area = picture.size == (1080, 612) and profile_id in ("CINEMA", "STAGED")
    native = profile_id == "STAGED_FHD_AREA"
    if native:
        if picture.size != (width, height):
            raise ValueError("Expected full-width motion area with margins")
    elif area:
        # Trade height for width without increasing the token count.
        width, height = height, width
    elif picture.size != (720, 1280):
        raise ValueError("Invalid input size")
    rgb = torch.from_numpy(np.asarray(picture.convert("RGB")).copy()).float().div_(255).unsqueeze(0)
    seed = request["seed"]

    def unload():
        memory.unload_all_models()
        gc.collect()
        memory.soft_empty_cache()

    def describe():
        negative = ("washed out, text, subtitles, watermark, still photograph, distortion, blurred, jitter, "
                    "duplicate structures, camera shake, morphing objects, low quality, oversaturated")
        return prompt_vectors(torch, gguf, request["prompt"], negative)

    def reference():
        vision = nodes.CLIPVisionLoader().load_clip(CLIP)[0]
        return nodes.CLIPVisionEncode().encode(vision, rgb, "none")[0]

    def condition():
        vae = nodes.VAELoader().load_vae(VAE)[0]
        if profile_id in HD_PROFILES or native:
            vae = TiledReference(vae)
        method = i2v if cinema else inpaint
        result = method.execute(positive, negative, vae, width, height, count, 1,
                                start_image=rgb, clip_vision_output=features)
        return result[0], result[1], result[2]

    def compact():
        base = nodes.UNETLoader().load_unet(SMALL, "default")[0]
        network = sampler().patch(base, 8.0)[0]
        return nodes.KSampler().sample(network, seed, steps, 5.0, "uni_pc", "simple", pos, neg, latent)[0]

    def expert(band, noise):
        import comfy.sd
        import comfy.utils
        import folder_paths
        high = band == "high"
        base = gguf["UnetLoaderGGUFAdvanced"]().load_unet(
            HIGH if high else LOW, "float16", "float16", False)[0]
        if stage:
            # ComfyUI-GGUF otherwise copies the whole 10 GiB mapping on first use.
            base.mmap_released = True
        path = folder_paths.get_full_path_or_raise("loras", LORA.format(band))
        weights = comfy.utils.load_torch_file(path, safe_load=True)
        weights = {key.removesuffix(".diff_m") + ".modulation.diff" if key.endswith(".diff_m") else key: value
                   for key, value in weights.items()}
        tuned, _ = comfy.sd.load_lora_for_models(base, None, weights, 1.0, 0.0)
        if len(tuned.patches) == 0:
            raise ValueError("Missing adapter")
        network = sampler().patch(tuned, 5.0)[0]
        return nodes.KSamplerAdvanced().sample(
            network, "enable" if high else "disable", seed if high else 0,
            4, 1.0, "euler", "simple", pos, neg, noise,
            0 if high else 2, 2 if high else 4, "enable" if high else "disable")[0]

    with torch.inference_mode():
        if stage is None or stage == "TEXT":
            if not stage:
                send(phase="TEXT")
            positive, negative = describe()
            unload()
            if not stage:
                send(phase="IMAGE")
            features = None if cinema else reference()
            unload()
            pos, neg, latent = condition()
            if stage:
                return pos, neg, latent
            unload()
            send(phase="DENOISE")
            if cinema:
                noisy = expert("high", latent)
                unload()
                generated = expert("low", noisy)
            else:
                generated = compact()
            unload()
            send(phase="DECODE")
        elif stage in ("COARSE", "REFINE"):
            pos, neg, latent = previous[0]
            return expert("high", latent) if stage == "COARSE" else expert("low", previous[1])
        elif stage == "DECODE":
            generated = previous[0]
        else:
            raise ValueError("Invalid stage")
        video_vae = nodes.VAELoader().load_vae(VAE)[0]
        if check:
            for layer in video_vae.first_stage_model.modules():
                if layer.__class__.__name__ in ("CausalConv3d", "ResidualBlock"):
                    layer.register_forward_pre_hook(check)
        decoded = nodes.VAEDecodeTiled().decode(video_vae, generated, 256 if not cinema else 448, 48, 64, 8)[0]
        if len(decoded) != count:
            raise ValueError("Frame count")
        return count, encode_video(decoded, torch, None if area or native else picture, native=native)


def deliver(count, body, stabilized=False):
    if not 1024 < len(body) < 50_000_000:
        raise ValueError("Output size")
    send(phase="CLIP", frames=count, length=len(body), stabilized=stabilized)
    OUTPUT.write(body)
    OUTPUT.flush()


def camera_option():
    return Path(__file__).with_name("camera_lock.py").is_file()


def lock_background(photo, samples):
    try:
        return module("camera_lock").from_photo(photo, samples)
    except (ImportError, OSError, ValueError, MemoryError):
        # Extra camera correction must not discard a good interpolation.
        return None


def enhance(data):
    length, seconds, frames = data["length"], data["seconds"], data["frames"]
    size = data.get("photoLength", 0)
    top = data.get("areaTop")
    native = data.get("profile") == "STAGED_FHD_AREA"
    if native and (top is None or frames != 49):
        raise ValueError("Missing full-width motion area")
    if top is not None and (type(top) is not int or not 0 <= top <= 1308 or top % 2 or not size
                            or (not native and frames not in (65, 81))):
        raise ValueError("Invalid motion area")
    if type(size) is not int or not 0 <= size <= 8_000_000:
        raise ValueError("Invalid reference")
    if not 1024 <= length <= 50_000_000 or not 1 <= seconds <= 30 or frames not in (29, 45, 49, 65, 81):
        raise ValueError("Invalid shot")
    runner = staged_runner()
    clip = runner.read_exact(sys.stdin.buffer, length)
    photo = runner.read_exact(sys.stdin.buffer, size) if size else None
    threading.Thread(target=disconnect, daemon=True).start()
    if not can_enhance():
        send(phase="BUSY")
        return
    # The generation worker has exited, but CUDA memory may still be released.
    for attempt in range(6):
        stats = hardware()
        if (stats["free"] >= 4200 and stats["available"] >= 3000
                and stats.get("commit", 0) >= 6200 and 0 <= stats["load"] < 50):
            break
        if attempt < 5:
            time.sleep(1)
    else:
        send(phase="BUSY")
        return
    lock = None
    if top is not None:
        def lock(samples):
            return module("camera_lock").motion_area(photo, samples, top)
    elif photo is not None and camera_option():
        def lock(samples):
            return lock_background(photo, samples)
    body, stabilized = module("neural_finish").render(
        clip, frames, seconds, stats["index"], runner.pace, lock, native=native)
    deliver(seconds * 24, body, stabilized)


def run():
    global OUTPUT
    # Keep framework logs away from the private binary stream.
    OUTPUT = os.fdopen(os.dup(sys.stdout.fileno()), "wb", buffering=65536)
    os.dup2(sys.stderr.fileno(), sys.stdout.fileno())
    sys.addaudithook(private_only)
    if sys.argv[1:] == ["--stage"]:
        staged_runner().worker(sys.modules[__name__])
        return
    data = json.loads(sys.stdin.buffer.readline(4_000_000))
    if data["op"] == "enhance":
        enhance(data)
        return
    roots = [Path(root) for root in data["roots"]]
    comfy = Path(data["comfy"])
    stats = profile(comfy, roots)
    if data["op"] == "probe":
        ready = can_enhance()
        send(**stats, enhancement=ready, cameraLock=ready and camera_option(), motionArea=ready and camera_option())
        return
    if data["op"] != "generate" or data["profile"] not in stats["profiles"]:
        send(phase="BUSY")
        return
    threading.Thread(target=disconnect, daemon=True).start()
    send(phase="START")
    if data["profile"] in STAGED_PROFILES:
        body = staged_runner().generate(sys.modules[__name__], data, stats["index"])
        if body is None:
            return
        count = SAMPLING[data["profile"]][2]
    else:
        core = engine(comfy, roots, stats["index"])
        count, body = sample(core, data["profile"], data)
    deliver(count, body)


if __name__ == "__main__":
    run()
