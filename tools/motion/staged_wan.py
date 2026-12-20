"""Low-VRAM Wan 2.2. Workers exchange bounded in-memory packets, with no saved prompts or tensors."""
import ast
import hashlib
import inspect
import io
import json
import os
from pathlib import Path
import subprocess
import sys
import threading
import time

# Verify the exact pointwise rotation before splitting its sequence dimension.
ROPE = "3523d230cf2f0df6328e778acdd8aadcba282d198c12440b03a6edea71912707"
STEPS = ("TEXT", "COARSE", "REFINE", "DECODE")
LIMIT = 96 * 1024 * 1024


def signature(source):
    return hashlib.sha256(source.strip().encode()).hexdigest()


def supports(comfy):
    if os.name != "nt" or "SystemRoot" not in os.environ:
        return False
    try:
        if not (Path(os.environ["SystemRoot"]) / "System32/nvml.dll").is_file():
            return False
        module = (comfy / "comfy/ldm/flux/math.py").read_text(encoding="utf-8")
        node = next(f for f in ast.parse(module).body if isinstance(f, ast.FunctionDef) and f.name == "apply_rope1")
        return signature(ast.get_source_segment(module, node)) == ROPE
    except (OSError, SyntaxError, StopIteration, UnicodeError):
        return False


def room(stats, *, native=False):
    # The wider shot peaked close to the 8 GiB card's capacity. Recheck
    # its extra headroom between workers as well as before the first one.
    if native and (stats["memory"] < 8000 or stats["free"] < 7000 or stats["available"] < 6600
                   or stats.get("commit", 0) < 9500):
        return False
    return (stats["memory"] >= 7400 and stats["ram"] >= 14200 and 0 <= stats["load"] < 50
            and stats["free"] >= 6000 and stats["available"] >= 6000 and stats.get("commit", 0) >= 9000)


def chunked(reference, length=2048):
    def apply(x, freqs_cis):
        if (x.ndim != 4 or freqs_cis.ndim != 6 or freqs_cis.shape[1] not in (1, x.shape[1])
                or x.shape[1] <= length):
            return reference(x, freqs_cis)
        result = x.new_empty(x.shape)
        for start in range(0, x.shape[1], length):
            stop = start + length
            f = freqs_cis if freqs_cis.shape[1] == 1 else freqs_cis[:, start:stop]
            result[:, start:stop] = reference(x[:, start:stop], f)
        return result
    return apply


def thermometer(device):
    import atexit
    import ctypes
    lib = ctypes.WinDLL(str(Path(os.environ["SystemRoot"]) / "System32/nvml.dll"))
    if lib.nvmlInit_v2():
        raise OSError("Temperature sensor unavailable")
    atexit.register(lib.nvmlShutdown)
    handle = ctypes.c_void_p()
    if lib.nvmlDeviceGetHandleByIndex_v2(device, ctypes.byref(handle)):
        raise OSError("Device not found")

    def read():
        value = ctypes.c_uint()
        if lib.nvmlDeviceGetTemperature(handle, 0, ctypes.byref(value)):
            raise OSError("Temperature unavailable")
        return value.value
    return read


def pace(torch, device):
    read = thermometer(device)
    last = 0.

    def check(*_):
        nonlocal last
        if time.monotonic() - last < .42:
            return
        torch.cuda.synchronize()
        start = time.monotonic()
        limit = 77
        while True:
            value = read()
            if not 0 < value < 90 or time.monotonic() - start > 45:
                raise RuntimeError("GPU busy")
            if value < limit:
                break
            time.sleep(.36)
            limit = 74
        last = time.monotonic()
    check()
    return check


def shorter_queries(reference, check, window=8192):
    """Keep the complete key/value context for every self-attention query."""
    def attend(q, k, v, *args, **options):
        # Preserve the backend's behavior for cross-attention, masks, alternate
        # tensor layouts, and any unfamiliar call signature.
        if (q.ndim != 3 or q.shape != k.shape or k.shape != v.shape
                or q.shape[1] <= window or args
                or set(options) - {"heads", "transformer_options"}):
            return reference(q, k, v, *args, **options)
        result = q.new_empty(q.shape)
        for start in range(0, q.shape[1], window):
            check()
            rows = slice(start, start + window)
            result[:, rows] = reference(q[:, rows], k, v, **options)
        return result
    return attend


def limit_memory(check, long_hd=False):
    import comfy.ldm.wan.model as wan
    if signature(inspect.getsource(wan.apply_rope1)) != ROPE:
        raise RuntimeError("Unsupported Wan operation")
    wan.apply_rope1 = chunked(wan.apply_rope1)
    if long_hd:
        wan.optimized_attention = shorter_queries(wan.optimized_attention, check)

    def paced(forward):
        def call(self, *args, **kwargs):
            check()
            return forward(self, *args, **kwargs)
        return call

    for cls in (wan.WanAttentionBlock, wan.WanT2VCrossAttention, wan.WanI2VCrossAttention):
        if "forward" in cls.__dict__:
            cls.forward = paced(cls.forward)


def serialize(torch, value):
    def host(x):
        if torch.is_tensor(x):
            if x.is_floating_point() and not torch.isfinite(x).all().item():
                raise ValueError("Invalid sample")
            return x.detach().cpu()
        if isinstance(x, dict):
            return {k: host(v) for k, v in x.items()}
        if isinstance(x, (list, tuple)):
            return type(x)(host(v) for v in x)
        return x
    target = io.BytesIO()
    torch.save(host(value), target)
    return target.getvalue()


def read_exact(pipe, size):
    if not 0 < size <= LIMIT:
        raise ValueError("Invalid packet size")
    result = pipe.read(size)
    if len(result) != size:
        raise EOFError("Worker disconnected")
    return result


def exchange(script, stage, device, data, blobs):
    # Keep stdin open until completion. Closing the parent (including WSL cancellation)
    # breaks this private pipe and signals the worker's disconnect watchdog.
    header = json.dumps([stage, device, data, [len(blob) for blob in blobs]], separators=(",", ":")).encode()
    with subprocess.Popen([sys.executable, "-I", "-B", "-u", str(script), "--stage"],
                          stdin=subprocess.PIPE, stdout=subprocess.PIPE) as child:
        try:
            child.stdin.write(header + b"\n")
            for blob in blobs:
                child.stdin.write(blob)
            child.stdin.flush()
            result = read_exact(child.stdout, int(child.stdout.readline(16)))
            if child.wait(timeout=25):
                raise RuntimeError("Worker failed")
            return result
        finally:
            if child.poll() is None:
                child.kill()


def worker(runner):
    stage, device, data, lengths = json.loads(sys.stdin.buffer.readline(4_000_000))
    if (stage not in STEPS or data["profile"] not in runner.STAGED_PROFILES or len(lengths) != (0, 1, 2, 1)[STEPS.index(stage)]):
        raise ValueError("Invalid stage")
    blobs = [read_exact(sys.stdin.buffer, n) for n in lengths]
    threading.Thread(target=runner.disconnect, daemon=True).start()
    if os.name == "nt":
        import psutil
        psutil.Process().nice(psutil.BELOW_NORMAL_PRIORITY_CLASS)
    core = runner.engine(Path(data["comfy"]), [Path(p) for p in data["roots"]], device,
                         low_vram=stage in ("COARSE", "REFINE"))
    torch = core[0]
    check = pace(torch, device)
    if stage in ("COARSE", "REFINE"):
        limit_memory(check, long_hd=data["profile"] in ("STAGED_HD_45", "STAGED_FHD_AREA"))
    previous = [torch.load(io.BytesIO(blob), map_location="cpu", weights_only=True) for blob in blobs]
    result = runner.sample(core, data["profile"], data, stage=stage, previous=previous, check=check)
    blob = result[1] if stage == "DECODE" else serialize(torch, result)
    runner.OUTPUT.write(("%d\n" % len(blob)).encode())
    runner.OUTPUT.write(blob)
    runner.OUTPUT.flush()


def generate(runner, data, device):
    blobs = []
    for stage in STEPS:
        if blobs:
            # CUDA contexts and their Windows commit are released asynchronously.
            deadline = time.monotonic() + 90
            while True:
                stats = runner.hardware()
                if stats["index"] == device and room(stats, native=data.get("profile") == "STAGED_FHD_AREA"):
                    break
                if time.monotonic() > deadline:
                    runner.send(phase="BUSY")
                    return None
                time.sleep(3)
        runner.send(phase=stage)
        result = exchange(Path(runner.__file__).resolve(), stage, device, data, blobs)
        if stage == "REFINE":
            blobs.clear()
        blobs.append(result)
    return blobs[-1]
