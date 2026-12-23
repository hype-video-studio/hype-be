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
import zipfile

HOME = Path("/opt/hype-editor") if Path("/opt/hype-editor").is_dir() else Path.home() / ".local/share/hype-video-studio/runtime/editor"
PAIRS = {
    "ko_en": "6da8f3db6ca40f42b1875570a1c06856f6e17c7ef62845d85de217ba548c1471",
    "en_ko": "e03d8e65e6d44525ec5808c3409fcf8728c76c2c76925372b6d3dc3278de17fc",
    "en_ja": "16300cc4eaa85320520cabcf433b63d01be40ef6966251de72043a083408f716",
    "ja_en": "623e3477959a815eb0a5ef53e09079ae8f1f9d3bbcd230473baf28c03fb83335",
    "en_zh": "433e7c4f034d87fbe2353161e05f18646d7999452f801a4e1f0378522b9850ab",
    "zh_en": "62e7af5a3a48b530e47b7b3e5c78c2de79073ecd815750d2bf3ab35b4a67da2d",
}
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
    subprocess.run([python, "-m", "pip", "install", "--only-binary=:all:", "ctranslate2==4.9.4",
                    "opencv-python-headless==4.14.0.94", "sentencepiece==0.2.3", "supertonic==1.3.1", "onnxruntime==1.32.0"], check=True)
    with tempfile.TemporaryDirectory(dir=HOME) as temp:
        work = Path(temp)
        for pair, digest in PAIRS.items():
            target = models / pair
            if (target / "model/model.bin").is_file() and (target / "sentencepiece.model").is_file():
                continue
            version = "1_9" if "zh" in pair else "1_1"
            archive = fetch(f"https://argos-net.com/v1/translate-{pair}-{version}.argosmodel", digest, work, args.cache)
            # Never unpack executable training or tokenizer pickles.
            with zipfile.ZipFile(archive) as package:
                for member in package.namelist():
                    _, _, name = member.partition("/")
                    if name not in {"sentencepiece.model", "model/model.bin", "model/shared_vocabulary.txt",
                                    "model/shared_vocabulary.json", "model/config.json", "metadata.json", "README.md"}:
                        continue
                    out = work / pair / name
                    out.parent.mkdir(parents=True, exist_ok=True)
                    with package.open(member) as source, out.open("wb") as dest:
                        shutil.copyfileobj(source, dest)
            (work / pair).rename(target)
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
