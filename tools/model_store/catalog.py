"""Calculate immutable per-model plans from Hype's two pinned manifests, never from request paths."""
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


def libraries(directory, workspace, drive):
    return [browser_library(read_json(directory / "device-models.json"), workspace, drive),
            wan_library(read_json(directory / "wan-files.json"), workspace, drive)]


def catalog(stores):
    return {"reserve": RESERVE, "warn": WARN,
            "plans": [store.plan(name)[0] for store in stores for name in store.groups]}
