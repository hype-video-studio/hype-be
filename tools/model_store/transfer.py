"""Only stage pinned, size-limited downloads. No user-provided URL or archive path is accepted."""
import errno
import hashlib
import http.client
import json
import os
import tarfile
import tempfile
import time
import urllib.request
from contextlib import contextmanager
from pathlib import Path
from urllib.parse import urlsplit

from catalog import GRAPH, WARPLAYER, InstallError, checked
from storage import RESERVE, disk

BLOCK = 1024 * 1024


def trusted(url):
    # Limit the extra host to one specific file at a fixed revision.
    if url in (WARPLAYER, WARPLAYER + "?download=true"):
        return True
    target = urlsplit(url)
    host = target.hostname or ""
    return (target.scheme == "https" and target.port in (None, 443)
            and not target.username and not target.password
            and (host in ("huggingface.co", "registry.npmjs.org")
                 or host.endswith((".huggingface.co", ".hf.co"))))


class Redirects(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        if not trusted(newurl):
            raise InstallError("DOWNLOAD")
        return super().redirect_request(req, fp, code, msg, headers, newurl)


def request(url):
    if not trusted(url):
        raise InstallError("DOWNLOAD")
    opener = urllib.request.build_opener(Redirects())
    return opener.open(urllib.request.Request(url, headers={"User-Agent": "Hype-local-models/1"}), timeout=25)


@contextmanager
def exclusive(folder):
    # The server serializes jobs. This also covers separate Hype processes sharing a model folder.
    import fcntl
    descriptor = os.open(folder, os.O_RDONLY | os.O_DIRECTORY)
    try:
        try:
            fcntl.flock(descriptor, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError as error:
            raise InstallError("BUSY") from error
        yield
    finally:
        os.close(descriptor)


class Installer:
    def __init__(self, library, emit, cancelled):
        self.library = library
        self.root = library.roots[0] if library.roots else None
        self.emit = emit
        self.cancelled = cancelled
        self.last = None
        self.sent = self.total = 0

    def check(self):
        if self.cancelled():
            raise InstallError("CANCELLED")

    def progress(self, phase, count=0):
        self.check()
        now = time.monotonic()
        if self.last and self.last[0] == phase and now - self.last[1] < 0.25:
            return
        self.last = (phase, now)
        self.emit({"phase": phase, "bytes": self.sent + count, "total": self.total})

    def space(self, needed):
        if disk(self.root, self.library.drive).free < RESERVE + needed:
            raise InstallError("SHORT")

    def verify(self, path, expected):
        size, digest = expected
        if path.is_symlink() or not path.is_file() or path.stat().st_size != size:
            raise InstallError("DAMAGED")
        sha = hashlib.sha256()
        with path.open("rb") as source:
            while data := source.read(BLOCK):
                self.check()
                sha.update(data)
        if sha.hexdigest() != digest:
            raise InstallError("DAMAGED")

    def download(self, job, path, required):
        for attempt in range(3):
            self.progress("DOWNLOADING")
            self.space(required)
            sha = hashlib.sha256()
            count = 0
            suffix = "?download=true" if attempt == 1 else ""
            try:
                with request(job.url + suffix) as response:
                    if response.status != 200:
                        raise InstallError("DOWNLOAD")
                    with path.open("wb") as stream:
                        while data := response.read(BLOCK):
                            self.check()
                            if count + len(data) > job.size:
                                raise InstallError("DAMAGED")
                            if count % (32 * BLOCK) == 0:
                                self.space(required - count)
                            stream.write(data)
                            sha.update(data)
                            count += len(data)
                            self.progress("DOWNLOADING", count)
                if count < job.size:
                    raise http.client.IncompleteRead(b"", job.size - count)
                if sha.hexdigest() != job.digest:
                    raise InstallError("DAMAGED")
                self.sent += count
                return
            except (OSError, http.client.HTTPException) as error:
                # Disk write failures must not trigger another multi-GB download.
                if isinstance(error, (PermissionError, FileNotFoundError)) or getattr(error, "errno", None) in (
                        errno.EIO, errno.ENOSPC, errno.EROFS, errno.EDQUOT):
                    raise
                path.unlink(missing_ok=True)
                if attempt == 2:
                    raise InstallError("DOWNLOAD") from error
                time.sleep(1)
                self.check()

    def expand(self, job, raw, files):
        if job.kind == "file":
            raw.rename(next(iter(files.values())))
            return
        self.progress("PREPARING")
        if job.kind == "runtime":
            with tarfile.open(raw, "r:gz") as package:
                for key, path in files.items():
                    self.check()
                    member = package.getmember(self.library.members[key])
                    if not member.isfile() or member.size != self.library.sizes[key][0]:
                        raise InstallError("DAMAGED")
                    with package.extractfile(member) as source, path.open("xb") as target:
                        while part := source.read(BLOCK):
                            target.write(part)
        elif job.kind == "config":
            cfg = json.loads(raw.read_bytes())
            cfg["transformers.js_config"]["use_external_data_format"]["model_q4f16.onnx"] = True
            next(iter(files.values())).write_bytes(json.dumps(cfg).encode())
        elif job.kind == "graph":
            from onnx_weights import separate
            graph = raw.parent / Path(GRAPH).name
            self.space(self.library.sizes[GRAPH][0] + self.library.sizes[GRAPH + "_data"][0])
            separate(raw, graph)
            for key in (GRAPH, GRAPH + "_data"):
                output = raw.parent / Path(key).name
                if key in files:
                    output.rename(files[key])
                else:
                    output.unlink()
        else:
            raise InstallError("DAMAGED")
        raw.unlink()
        # Check transformed files against the hashes used by the model server.
        for key, path in files.items():
            self.verify(path, self.library.sizes[key])

    def publish(self, staged):
        self.progress("SAVING")
        linked = []
        try:
            for key, src in staged.items():
                dest = checked(self.root, key)
                dest.parent.mkdir(parents=True, exist_ok=True)
                checked(self.root, key)
                dest.hardlink_to(src)
                linked.append((dest, src))
        except Exception:
            for dest, src in reversed(linked):
                if dest.exists() and dest.samefile(src):
                    dest.unlink()
            raise

    def run(self, name, revision, accept_low):
        if not self.root:
            raise InstallError("NO_RUNNER")
        plan, found, jobs = self.library.plan(name)
        if plan["state"] not in ("READY", "LOW"):
            raise InstallError(plan["state"])
        if plan["revision"] != revision:
            raise InstallError("CHANGED")
        if plan["state"] == "LOW" and not accept_low:
            raise InstallError("LOW")
        self.total = plan["download"]
        self.progress("VERIFYING")
        self.root.mkdir(parents=True, exist_ok=True)
        with exclusive(self.root):
            for key, path in found.items():
                self.verify(path, self.library.sizes[key])
            self.check()
            # Hashing reused weights can take minutes. Recheck both disk and shared files.
            self.library.volume = disk(self.root, self.library.drive)
            if self.library.plan(name)[0]["revision"] != revision:
                raise InstallError("CHANGED")
            self.space(plan["peak"])
            with tempfile.TemporaryDirectory(prefix=".hype-stage-", dir=self.root) as temp:
                work = Path(temp)
                staged = {}
                remaining = plan["extra"]
                scratch = {job: self.library.scratch(job, found) for job in jobs}
                for job, keys in jobs.items():
                    self.check()
                    raw = work / "download.part"
                    # Recheck the entire unfinished bundle, including temporary files.
                    # A concurrent export may have consumed space since confirmation.
                    self.download(job, raw, remaining + max(scratch.values()))
                    files = {key: work / str(i) for i, key in enumerate(keys, start=len(staged))}
                    self.expand(job, raw, files)
                    staged.update(files)
                    remaining -= sum(self.library.sizes[key][0] for key in keys)
                    del scratch[job]
                self.space(0)
                self.publish(staged)
