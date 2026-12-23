"""Inspect or prepare a verified Wan installation. No network activity unless --install was explicitly chosen."""
import argparse
import hashlib
import json
import pathlib
import shutil
import sys
import time
import urllib.request
import tempfile

HERE = pathlib.Path(__file__).resolve().parent
FILES = json.loads((HERE / "wan-files.json").read_text(encoding="utf-8"))


def verify(target, meta):
    if not target.is_file() or target.is_symlink() or target.stat().st_size != meta["bytes"]:
        return False
    with target.open("rb") as source:
        return hashlib.file_digest(source, "sha256").hexdigest() == meta["sha256"]


def fetch(out, meta):
    url = "https://huggingface.co/{source}/resolve/{revision}/{path}".format(**meta)
    out.parent.mkdir(exist_ok=True, parents=True)
    with tempfile.TemporaryDirectory(dir=out.parent) as tmp:
        part = pathlib.Path(tmp) / "model.part"
        for attempt in range(3):
            try:
                print("Downloading", out.name, meta["bytes"], flush=True)
                with urllib.request.urlopen(url, timeout=105) as response, part.open("wb") as stream:
                    if response.status != 200:
                        raise OSError("Incomplete response")
                    total = 0
                    sha = hashlib.sha256()
                    while data := response.read(1024 * 1024):
                        total += len(data)
                        if total > meta["bytes"]:
                            raise OSError("Unexpected length")
                        stream.write(data)
                        sha.update(data)
                        if total % (256 * 1024 * 1024) == 0:
                            print(round(100 * total / meta["bytes"]), "%", flush=True)
                if total != meta["bytes"] or sha.hexdigest() != meta["sha256"]:
                    raise OSError("Checksum mismatch")
                # Never replace another installation or a file created while the download ran.
                out.hardlink_to(part)
                return
            except FileExistsError as exc:
                raise SystemExit("File appeared during setup. Check " + str(out)) from exc
            except OSError as exc:
                if attempt == 2:
                    raise SystemExit("Unable to prepare " + str(out)) from exc
                time.sleep(2)


def prepare(roots, bundle, install, check):
    pending = []
    for filename, meta in FILES.items():
        if bundle != "all" and meta["bundle"] not in ("common", bundle):
            continue
        match = next((p / filename for p in roots if (p / filename).exists()), None)
        if match is None:
            pending.append((filename, meta))
            print("Missing", filename, flush=True)
        elif check or install:
            if not verify(match, meta):
                raise SystemExit("Damaged or unexpected model. Check " + str(match))
            print("Verified", filename, flush=True)
        else:
            print("Found", filename, flush=True)
    size = sum(meta["bytes"] for _, meta in pending)
    print(f"Missing model files: {len(pending)} ({size / 1e9:.2f} GB)", flush=True)
    if check and pending:
        raise SystemExit("Some required models are missing")
    if install and pending:
        target = roots[0]
        target.mkdir(exist_ok=True, parents=True)
        if shutil.disk_usage(target).free < size + 1024 ** 3:
            raise SystemExit("Not enough disk space for this bundle and 1 GiB of scratch space")
        for filename, meta in pending:
            fetch(target / filename, meta)


def configure(target, roots, comfy):
    if not (comfy / "nodes.py").is_file() or not (comfy / "custom_nodes/ComfyUI-GGUF/nodes.py").is_file():
        raise SystemExit("ComfyUI with ComfyUI-GGUF is required for the local video process")
    if target.exists():
        raise SystemExit("Configuration already exists. Keeping " + str(target))
    work = roots[0].parent / "work"
    work.mkdir(exist_ok=True, parents=True)
    settings = dict(binary=sys.executable, script=str(HERE / "wan.py"),
                    work=str(work), comfy=str(comfy), roots=[str(p) for p in roots])
    with target.open("x", encoding="utf-8") as file:
        file.write(json.dumps(settings, ensure_ascii=False, indent=2) + "\n")
    print("Created", target)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("models", type=pathlib.Path)
    parser.add_argument("--reuse", type=pathlib.Path, action="append", default=[], help="Additional read-only model root")
    parser.add_argument("--bundle", choices=("compact", "cinema", "all"), default="compact")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--check", action="store_true", help="Verify every file without network access")
    mode.add_argument("--install", action="store_true", help="Download only missing public weights")
    parser.add_argument("--write-config", type=pathlib.Path, help="New hype-wan.json path for a native installation")
    parser.add_argument("--comfy", type=pathlib.Path)
    args = parser.parse_args()
    if args.write_config and (not args.comfy or not (args.install or args.check)):
        parser.error("--write-config needs --comfy and either --install or --check")
    roots = [d.resolve() for d in [args.models, *args.reuse]]
    prepare(roots, args.bundle, args.install, args.check)
    if args.write_config:
        configure(args.write_config.resolve(), roots, args.comfy.resolve())


if __name__ == "__main__":
    main()
