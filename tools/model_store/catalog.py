"""Calculate immutable per-model plans from Hype's pinned file lists, never from request paths."""
import hashlib
import json
from dataclasses import dataclass
from pathlib import Path

from storage import RESERVE, WARN, disk, local_path, space_state

LARGE = "models/Qwen3-1.7B-Split/"
GRAPH = LARGE + "onnx/model_q4f16.onnx"
CONFIG = LARGE + "config.json"


class InstallError(Exception):
    pass


def read_json(path):
    return json.loads(path.read_text(encoding="utf-8"))


def checked(root, key):
    path = root / key
    if not path.is_relative_to(root) or path.resolve() != path or path.is_symlink():
        raise InstallError("CONFLICT")
    return path


@dataclass(frozen=True)
class Download:
    url: str
    size: int
    digest: str
    kind: str = "file"


def source(repository, revision, path):
    return f"https://huggingface.co/{repository}/resolve/{revision}/{path}"


class Library:
    def __init__(self, roots, drive, sizes, downloads, groups, members=None):
        self.roots = roots
        self.drive = drive
        self.sizes = sizes
        self.downloads = downloads
        self.groups = groups
        self.members = members or {}
        self.volume = None
        if roots:
            try:
                self.volume = disk(roots[0], drive)
            except OSError:
                pass

    def locate(self, key):
        for root in self.roots:
            path = checked(root, key)
            if path.exists():
                if not path.is_file() or path.stat().st_size != self.sizes[key][0]:
                    raise InstallError("CONFLICT")
                return path
        return None

    def scratch(self, job, found):
        if job.kind == "file":
            return 0
        # The raw archive or embedded ONNX graph coexists with its outputs.
        # The splitter always creates both parts, even when one is installed.
        if job.kind == "graph":
            return job.size + sum(self.sizes[k][0] for k in (GRAPH, GRAPH + "_data") if k in found)
        return job.size

    def plan(self, name):
        keys = sorted(set(self.groups[name]))
        missing, found = [], {}
        problem = "NO_RUNNER" if not self.roots else None
        for key in keys:
            try:
                path = self.locate(key)
            except (OSError, RuntimeError, InstallError):
                problem = "CONFLICT"
                path = None
            if path is None:
                missing.append(key)
            else:
                found[key] = path
        jobs = {}
        for key in missing:
            jobs.setdefault(self.downloads[key], []).append(key)
        extra = sum(self.sizes[key][0] for key in missing)
        # Only one temporary source is present alongside all the staged outputs.
        peak = extra + max((self.scratch(job, found) for job in jobs), default=0)
        if not problem:
            if not missing:
                problem = "INSTALLED"
            elif not self.volume:
                problem = "UNKNOWN"
            else:
                problem = space_state(self.volume.free, extra, peak)
        # Free bytes fluctuate between reads. Bind the confirmation to the actual files,
        # destination and warning level, then measure the volume again before writing.
        identity = [name, str(self.roots[0]) if self.roots else "", self.volume.name if self.volume else "",
                    [(k, self.sizes[k]) for k in missing], peak, problem]
        revision = hashlib.sha256(json.dumps(identity).encode()).hexdigest()
        return {
            "id": name, "state": problem, "revision": revision,
            "volume": self.volume.public() if self.volume else None,
            "size": sum(self.sizes[key][0] for key in keys),
            "extra": extra, "peak": peak, "download": sum(job.size for job in jobs),
            "engine": any(job.kind == "runtime" for job in jobs),
        }, found, jobs


def browser_library(lock, workspace, drive):
    sizes = lock["files"]
    runtime = lock["runtime"]
    engine = Download(runtime["url"], *runtime["archive"], "runtime")
    downloads = {}
    for key in sizes:
        if key in runtime["members"]:
            downloads[key] = engine
            continue
        _, folder, path = key.split("/", 2)
        repo, revision = lock["sources"][folder]
        if key == CONFIG:
            downloads[key] = Download(source(repo, revision, path), *lock["embedded"][path], "config")
        elif key in (GRAPH, GRAPH + "_data"):
            raw = path.removesuffix("_data")
            downloads[key] = Download(source(repo, revision, raw), *lock["embedded"][raw], "graph")
        else:
            downloads[key] = Download(source(repo, revision, path), *sizes[key])
    groups = {name: list(runtime["members"]) + files for name, files in lock["variants"].items()}
    for name, variants in {**lock["bundles"], "full": tuple(lock["variants"])}.items():
        groups[name] = [key for variant in variants for key in groups[variant]]
    return Library([(workspace / ".hype-models").resolve()], drive, sizes, downloads,
                   groups, runtime["members"])


def wan_library(lock, workspace, drive):
    roots = []
    try:
        cfg = read_json(workspace / "hype-wan.json")
        comfy = local_path(cfg["comfy"])
        if (local_path(cfg["binary"]).is_file() and (comfy / "nodes.py").is_file()
                and (comfy / "custom_nodes/ComfyUI-GGUF/nodes.py").is_file()):
            roots = [local_path(p).resolve() for p in cfg["roots"]]
    except (OSError, ValueError, KeyError, TypeError, RuntimeError):
        pass
    groups = {"wan-" + name: [key for key, meta in lock.items() if meta["bundle"] in ("common", name)]
              for name in ("compact", "cinema")}
    sizes = {key: (meta["bytes"], meta["sha256"]) for key, meta in lock.items()}
    downloads = {key: Download(source(meta["source"], meta["revision"], meta["path"]), *sizes[key])
                 for key, meta in lock.items()}
    return Library(roots, drive, sizes, downloads, groups)


# These pins must match the runtime check in motion/neural_finish.py. Treat the
# two Python modules like weights: never install unverified files or import them here.
WARPLAYER = "https://raw.githubusercontent.com/hzwer/Practical-RIFE/bbfd2ea90910789a860ea3e2b32a240cd577b75e/model/warplayer.py"
RIFE = "MonsterMMORPG/Practical-RIFE", "4bbe4c19fb5363333cca83b6e82bb65ee02d741b"
FINISH = {
    "warplayer.py": Download(WARPLAYER, 1209, "feb3af9475b724749b023d1913c3b135431eff13d0045b8efb472a699058385f"),
    "IFNet_HDv3.py": Download(source(*RIFE, "train_log/IFNet_HDv3.py"), 6433,
                               "655b4c772b037967b86c2dd31c8fa3b5323b79dd9a0e0088708d89149bbc8a32"),
    "flownet.pkl": Download(source(*RIFE, "train_log/flownet.pkl"), 24636301,
                             "6615790efd627772917205db291f51cd392528a157ecbb2ecaeec3bff8eb6de2"),
    "RealESRGAN_x2plus.pth": Download(source("2kpr/Real-ESRGAN", "d43aff1f1c922c1d974ae3d9ee9be86580428231",
                                           "RealESRGAN_x2plus.pth"), 67061725,
                                      "49fafd45f8fd7aa8d31ab2a22d14d91b536c34494a5cfe31eb5d89c2fa266abb"),
}


def finish_library(workspace, drive, runner):
    roots = []
    if runner.roots:
        try:
            work = local_path(read_json(workspace / "hype-wan.json")["work"])
            if work.is_dir() and not work.is_symlink():
                roots = [work.resolve()]
        except (OSError, ValueError, KeyError, TypeError, RuntimeError):
            pass
    downloads = {"hype-finish/" + key: job for key, job in FINISH.items()}
    sizes = {key: (job.size, job.digest) for key, job in downloads.items()}
    return Library(roots, drive, sizes, downloads, {"wan-finish": list(downloads)})


def libraries(directory, workspace, drive):
    wan = wan_library(read_json(directory / "wan-files.json"), workspace, drive)
    return [browser_library(read_json(directory / "device-models.json"), workspace, drive),
            wan, finish_library(workspace, drive, wan)]


def catalog(stores):
    return {"reserve": RESERVE, "warn": WARN,
            "plans": [store.plan(name)[0] for store in stores for name in store.groups]}
