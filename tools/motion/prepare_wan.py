"""Explicit, offline-capable installation of the small Wan + vision adapter."""
import argparse
import hashlib
import time
import urllib.request
import pathlib
import tempfile

BASE = "https://huggingface.co/Comfy-Org/Wan-2.1/resolve/d6258323e18f14c60d37899da97ca555f3118259/split_files/"
FILES = (
    ("clip_vision/clip_vision_h.safetensors", 1264219396, "64a7ef761bfccbadbaa3da77366aac4185a6c58fa5de5f589b42a65bcc21f161"),
    ("diffusion_models/wan2.1_fun_inp_1.3B_bf16.safetensors", 3128957992, "8495d2b1673ffb18abb548a64ff3b0e4bd367734f653096f7a8a3ad46954d511"),
)


def verify(target, size, digest):
    if not target.is_file() or target.is_symlink() or target.stat().st_size != size:
        return False
    with target.open("rb") as source:
        return hashlib.file_digest(source, "sha256").hexdigest() == digest


def install(root, check):
    for filename, size, digest in FILES:
        out = root / filename
        if out.exists() or check:
            if not verify(out, size, digest):
                raise SystemExit("Missing or damaged model. Check " + str(out))
            print("Verified", filename)
            continue
        out.parent.mkdir(exist_ok=True, parents=True)
        with tempfile.TemporaryDirectory(dir=out.parent) as tmp:
            part = pathlib.Path(tmp) / "model.part"
            for attempt in range(3):
                try:
                    print("Downloading", filename, size, flush=True)
                    url = BASE + filename + ("?download=true" if attempt % 2 == 0 else "")
                    with urllib.request.urlopen(url, timeout=105) as response, part.open("wb") as stream:
                        if response.status != 200:
                            raise OSError("Incomplete response")
                        total = 0
                        sha = hashlib.sha256()
                        while data := response.read(1024 * 1024):
                            total += len(data)
                            if total > size:
                                raise OSError("Unexpected length")
                            stream.write(data)
                            sha.update(data)
                            if total % (256 * 1024 * 1024) == 0:
                                print(round(100 * total / size), "%", flush=True)
                    if total != size or sha.hexdigest() != digest:
                        raise OSError("Checksum mismatch")
                    if out.exists():
                        raise SystemExit("File appeared during setup")
                    part.rename(out)
                    print("Verified", filename, flush=True)
                    break
                except OSError as error:
                    if attempt == 2:
                        raise SystemExit("Unable to prepare " + filename) from error
                    time.sleep(2)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("models", type=pathlib.Path)
    parser.add_argument("--check", action="store_true")
    args = parser.parse_args()
    install(args.models.resolve(), args.check)
