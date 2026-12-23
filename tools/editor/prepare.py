"""Install Hype's offline editor tools into a per-user directory. No project data is read."""
import argparse
import hashlib
from pathlib import Path
from concurrent.futures import ThreadPoolExecutor
import json
import shutil
import subprocess
import tempfile
import time
import urllib.error
import urllib.request
import venv

HOME = Path("/opt/hype-editor") if Path("/opt/hype-editor").is_dir() else Path.home() / ".local/share/hype-video-studio/runtime/editor"
YUNET = "https://media.githubusercontent.com/media/opencv/opencv_zoo/main/models/face_detection_yunet/face_detection_yunet_2023mar.onnx"
YUNET_DIGEST = "8f2383e4dd3cfbb4553ea8718107fc0423210dc964f9f4280604804ed2552fa4"


def fetch(url, digest, work, cache):
    name = url.rsplit("/", 1)[1]
    path = work / name
    if cache and (cache / name).is_file():
        path = cache / name
    else:
        for attempt in range(3):
            try:
                with urllib.request.urlopen(url, timeout=120) as remote, path.open("wb") as local:
                    shutil.copyfileobj(remote, local)
                break
            except (urllib.error.URLError, TimeoutError, ConnectionError):
                if attempt == 2:
                    raise
                time.sleep(2 ** attempt)
    with path.open("rb") as stream:
        if hashlib.file_digest(stream, "sha256").hexdigest() != digest:
            raise ValueError("Incorrect model checksum: " + name)
    return path


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--cache", type=Path, help="Use previously downloaded model archives if available")
    args = parser.parse_args()
    models = HOME / "models"
    models.mkdir(parents=True, exist_ok=True)
    env = HOME / "venv"
    if not (env / "pyvenv.cfg").is_file():
        venv.create(env, with_pip=True)
    python = env / ("Scripts/python.exe" if (env / "Scripts").exists() else "bin/python")
    subprocess.run([python, "-m", "pip", "install", "--only-binary=:all:",
                    "opencv-python-headless==4.14.0.94", "supertonic==1.3.1", "onnxruntime==1.32.0"], check=True)
    with tempfile.TemporaryDirectory(dir=HOME) as temp:
        work = Path(temp)
        if not (models / "yunet.onnx").exists():
            shutil.copyfile(fetch(YUNET, YUNET_DIGEST, work, args.cache), models / "yunet.onnx")
        manifest = json.loads(Path(__file__).with_name("supertonic.json").read_text())
        def install_voice(item):
            name, digest = item
            target = models / "supertonic-3" / name
            if target.is_file():
                with target.open("rb") as stream:
                    if hashlib.file_digest(stream, "sha256").hexdigest() == digest:
                        return
            target.parent.mkdir(exist_ok=True, parents=True)
            url = "https://huggingface.co/Supertone/supertonic-3/resolve/" + manifest["revision"] + "/" + name
            shutil.copyfile(fetch(url, digest, work, args.cache), target)
        with ThreadPoolExecutor(3) as pool:
            list(pool.map(install_voice, manifest["sha256"].items()))
    print("Offline editor tools ready in", HOME)


if __name__ == "__main__":
    main()
