"""Offline tests. Never touch the workspace models or connect to a download host."""
import hashlib
import http.client
import io
import json
import tarfile
import tempfile
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import patch

from catalog import Download, InstallError, Library, WARPLAYER, FINISH, browser_library, wan_library, finish_library
from storage import GIB, RESERVE, Volume, disk, local_path, space_state
from transfer import Installer, exclusive, trusted


def pinned(data):
    return len(data), hashlib.sha256(data).hexdigest()


class Response(io.BytesIO):
    status = 200


class SpaceTests(unittest.TestCase):
    def test_thresholds_include_staging_and_reserve(self):
        self.assertEqual(space_state(12 * GIB, 2 * GIB, 4 * GIB), "READY")
        self.assertEqual(space_state(12 * GIB - 1, 2 * GIB, 4 * GIB), "LOW")
        self.assertEqual(space_state(4 * GIB + RESERVE, 2 * GIB, 4 * GIB), "LOW")
        self.assertEqual(space_state(4 * GIB + RESERVE - 1, 2 * GIB, 4 * GIB), "SHORT")

    def test_wsl_caps_virtual_space_by_its_host_in_both_directions(self):
        self.assertEqual(local_path(r"E:\models\files"), Path("/mnt/e/models/files"))
        for virtual, physical in [(1000, 2), (3, 1000)]:
            with (patch("storage.platform.release", return_value="WSL2-microsoft"),
                  patch("storage.Path.is_mount", return_value=True),
                  patch("storage.shutil.disk_usage", side_effect=[
                      SimpleNamespace(total=2000, free=virtual), SimpleNamespace(total=3000, free=physical)])):
                v = disk(Path.cwd(), "E")
                self.assertEqual((v.name, v.free, v.virtual), ("E:", min(virtual, physical), True))
        with patch("storage.platform.release", return_value="microsoft"):
            with self.assertRaises(OSError):
                disk(Path.cwd(), "")

    def test_untrusted_hosts_and_plain_http_are_rejected(self):
        self.assertTrue(trusted("https://cas-bridge.xethub.hf.co/file"))
        self.assertTrue(trusted("https://registry.npmjs.org/file"))
        for url in ("http://huggingface.co/file", "https://huggingface.co.other.invalid",
                    "https://localhost/file", "https://example.org@huggingface.co/path", "file:///model"):
            self.assertFalse(trusted(url))

    def test_old_browser_catalog_ignores_retired_variants_and_pins(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            music = "models/multilingual-e5-small/onnx/model_quantized.onnx"
            speech = "models/whisper-tiny/config.json"
            depth = "models/depth-anything-v2-small/config.json"
            retired = "models/Qwen3-1.7B-Split/onnx/model_q4f16.onnx_data"
            engine = "engine/transformers.min.js"
            lock = {
                "runtime": {"members": {engine: "dist/transformers.min.js"}, "url": "engine.tgz",
                            "archive": [40, ""]},
                "sources": {model: [model, "rev"] for model in
                            ("multilingual-e5-small", "whisper-tiny", "depth-anything-v2-small")},
                "files": {key: (10, "") for key in (music, speech, depth, engine, retired)},
                "variants": {"music": [music], "speech-tiny": [speech], "depth-cpu": [depth],
                             "writer-plus": [retired]},
                "bundles": {"compact": ["music", "speech-tiny"], "standard": ["depth-cpu", "writer-plus"],
                            "writer-only": ["writer-plus"]},
            }
            installed = root / ".hype-models" / retired
            installed.parent.mkdir(parents=True)
            installed.write_bytes(b"existing model")

            lib = browser_library(lock, root, "")
            self.assertEqual(set(lib.groups), {"compact", "standard", "full", "music", "speech-tiny", "depth-cpu"})
            self.assertEqual(set(lib.downloads), {music, speech, depth, engine})
            plan, _, jobs = lib.plan("full")
            self.assertEqual({key for keys in jobs.values() for key in keys}, {music, speech, depth, engine})
            self.assertEqual((plan["download"], plan["extra"], plan["peak"]), (70, 40, 80))
            self.assertEqual(installed.read_bytes(), b"existing model")

    def test_wan_common_assets_in_read_only_root_are_not_downloaded_twice(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            files = {k: {"bundle": k, "bytes": 10, "sha256": "sha", "source": "s", "revision": "r", "path": k}
                     for k in ("compact", "common", "cinema")}
            self.assertEqual(wan_library(files, root, "").plan("wan-cinema")[0]["state"], "NO_RUNNER")
            (root / "custom_nodes/ComfyUI-GGUF").mkdir(parents=True)
            (root / "custom_nodes/ComfyUI-GGUF/nodes.py").touch()
            (root / "nodes.py").touch()
            cfg = {"comfy": str(root), "binary": str(root / "nodes.py"),
                   "roots": [str(root / "new"), str(root / "shared")]}
            (root / "hype-wan.json").write_text(json.dumps(cfg))
            (root / "shared").mkdir()
            (root / "shared/common").write_bytes(bytes(10))
            lib = wan_library(files, root, "")
            plan, existing, jobs = lib.plan("wan-compact")
            self.assertEqual((plan["size"], plan["extra"], plan["peak"]), (20, 10, 10))
            self.assertEqual(list(existing), ["common"])
            self.assertEqual(list(jobs.values()), [["compact"]])
            self.assertFalse((root / "new").exists())


class FinishingTests(unittest.TestCase):
    def test_pinned_downloads_match_the_offline_runtime(self):
        import runpy
        files = runpy.run_path(str(Path(__file__).resolve().parents[1] / "motion/neural_finish.py"))["FILES"]
        self.assertEqual(files, {key: (job.size, job.digest) for key, job in FINISH.items()})
        self.assertTrue(all(trusted(job.url) for job in FINISH.values()))
        self.assertTrue(trusted(WARPLAYER + "?download=true"))
        self.assertFalse(trusted(WARPLAYER.replace("warplayer.py", "unrelated.py")))
        self.assertFalse(trusted(WARPLAYER + "?url=unexpected"))
        self.assertFalse(trusted(WARPLAYER.replace("https:", "http:")))

    def test_checks_the_actual_work_drive_and_reuses_verified_components(self):
        with tempfile.TemporaryDirectory() as d:
            root = Path(d)
            work = root / "work"
            work.mkdir()
            (root / "hype-wan.json").write_text(json.dumps({"work": str(work)}))
            self.assertEqual(finish_library(root, "", SimpleNamespace(roots=[])).plan("wan-finish")[0]["state"], "NO_RUNNER")
            with patch("catalog.disk", return_value=Volume("E:", 8 * GIB, 32 * GIB)) as probe:
                lib = finish_library(root, "C", SimpleNamespace(roots=[root]))
            probe.assert_called_once_with(work.resolve(), "C")
            plan, _, downloads = lib.plan("wan-finish")
            n = sum(job.size for job in FINISH.values())
            self.assertEqual((plan["state"], plan["extra"], plan["peak"], plan["download"]), ("LOW", n, n, n))
            self.assertEqual(len(downloads), 4)
            self.assertFalse((work / "hype-finish").exists())
            (work / "hype-finish").mkdir()
            item = work / "hype-finish/warplayer.py"
            item.write_bytes(bytes(FINISH["warplayer.py"].size))
            self.assertEqual(lib.plan("wan-finish")[0]["extra"], n - item.stat().st_size)
            with self.assertRaisesRegex(InstallError, "DAMAGED"):
                Installer(lib, lambda e: None, lambda: False).run("wan-finish", lib.plan("wan-finish")[0]["revision"], True)
            item.write_text("do not overwrite")
            self.assertEqual(lib.plan("wan-finish")[0]["state"], "CONFLICT")

    def test_rejects_missing_runner_directory_or_escaping_installation(self):
        with tempfile.TemporaryDirectory() as d:
            root = Path(d)
            runner = SimpleNamespace(roots=[root])
            for path in (root / "absent", Path("../work")):
                (root / "hype-wan.json").write_text(json.dumps({"work": str(path)}))
                self.assertEqual(finish_library(root, "", runner).plan("wan-finish")[0]["state"], "NO_RUNNER")
            (root / "hype-wan.json").write_text(json.dumps({"work": str(root)}))
            (root / "hype-finish").symlink_to(root / "unrelated", target_is_directory=True)
            self.assertEqual(finish_library(root, "", runner).plan("wan-finish")[0]["state"], "CONFLICT")


class InstallTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.volume = Volume("E:", 15 * GIB, 40 * GIB)
        self.patch("catalog.disk", side_effect=lambda *_: self.volume)
        self.patch("transfer.disk", side_effect=lambda *_: self.volume)
        self.data = {"a": b"first", "b": b"second"}
        files = {k: pinned(v) for k, v in self.data.items()}
        jobs = {k: Download(k, *meta) for k, meta in files.items()}
        self.lib = Library([self.root], "E", files, jobs, {"group": list(files)})
        self.events = []
        self.worker = Installer(self.lib, self.events.append, lambda: False)
        self.fetch = self.patch("transfer.request", side_effect=lambda url: Response(self.data[url]))

    def patch(self, name, **kwargs):
        p = patch(name, **kwargs)
        self.addCleanup(p.stop)
        return p.start()

    def install(self, ack=False):
        self.worker.run("group", self.lib.plan("group")[0]["revision"], ack)

    def test_publish_only_missing_content_and_remove_staging_folder(self):
        (self.root / "a").write_bytes(self.data["a"])
        self.install()
        self.assertEqual(self.lib.plan("group")[0]["state"], "INSTALLED")
        self.fetch.assert_called_once_with("b")
        self.assertEqual(self.events[-1]["bytes"], len(self.data["b"]))
        self.assertEqual({p.name for p in self.root.iterdir()}, {"a", "b"})
        with self.assertRaisesRegex(InstallError, "INSTALLED"):
            self.install()
        self.assertEqual(self.fetch.call_count, 1)

    def test_low_space_needs_opt_in_and_short_space_blocks_even_with_opt_in(self):
        self.lib.volume = self.volume = Volume("E:", GIB, 40 * GIB)
        with self.assertRaisesRegex(InstallError, "SHORT"):
            self.install(True)
        self.lib.volume = self.volume = Volume("E:", 2 * GIB, 40 * GIB)
        with self.assertRaisesRegex(InstallError, "LOW"):
            self.install()
        self.fetch.assert_not_called()
        self.install(True)
        self.assertTrue((self.root / "a").is_file())

    def test_reject_changed_plan_and_space_loss_before_network(self):
        with self.assertRaisesRegex(InstallError, "CHANGED"):
            self.worker.run("group", "stale", True)
        self.volume = Volume("E:", 2 * GIB, 40 * GIB)
        with self.assertRaisesRegex(InstallError, "CHANGED"):
            self.install()
        self.fetch.assert_not_called()

    def test_cancel_integrity_failure_and_space_loss_leave_no_outputs(self):
        self.worker.cancelled = lambda: self.worker.sent > 0
        with self.assertRaisesRegex(InstallError, "CANCELLED"):
            self.install()
        self.assertFalse(list(self.root.iterdir()))
        self.worker.cancelled = lambda: False
        self.data["b"] = b"broken"
        with self.assertRaisesRegex(InstallError, "DAMAGED"):
            self.install()
        self.assertFalse(list(self.root.iterdir()))
        def low(url):
            self.volume = Volume("E:", GIB, 40 * GIB)
            return Response(self.data[url])
        self.fetch.side_effect = low
        with self.assertRaisesRegex(InstallError, "SHORT"):
            self.install()
        self.assertFalse(list(self.root.iterdir()))

    def test_free_space_must_cover_the_remaining_bundle_during_each_transfer(self):
        def partial_space(url):
            # The first file fits, but the other file no longer does.
            self.volume = Volume("E:", RESERVE + len(self.data["a"]), 40 * GIB)
            return Response(self.data[url])
        self.fetch.side_effect = partial_space
        with self.assertRaisesRegex(InstallError, "SHORT"):
            self.install()
        self.fetch.assert_called_once_with("a")
        self.assertFalse(list(self.root.iterdir()))

    def test_incomplete_http_transfers_are_retried_without_publishing_partial_files(self):
        self.patch("transfer.time.sleep")
        self.fetch.side_effect = [
            Response(b"fir"), http.client.IncompleteRead(b"x"), Response(self.data["a"]), Response(self.data["b"])]
        self.install()
        self.assertEqual(self.fetch.call_count, 4)
        self.assertEqual({p.name: p.read_bytes() for p in self.root.iterdir()}, self.data)

    def test_do_not_replace_corrupt_links_or_another_process_output(self):
        path = self.root / "b"
        path.symlink_to(self.root / "not-here")
        with self.assertRaisesRegex(InstallError, "CONFLICT"):
            self.install()
        path.unlink()
        path.write_bytes(b"broken")
        with self.assertRaisesRegex(InstallError, "DAMAGED"):
            self.install()
        self.fetch.assert_not_called()
        self.assertEqual(path.read_bytes(), b"broken")
        path.unlink()
        def race(url):
            if url == "b":
                path.write_bytes(b"other")
            return Response(self.data[url])
        self.fetch.side_effect = race
        with self.assertRaises(FileExistsError):
            self.install()
        self.assertEqual(list(self.root.iterdir()), [path])
        self.assertEqual(path.read_bytes(), b"other")

    def test_concurrent_process_is_refused(self):
        with exclusive(self.root), self.assertRaisesRegex(InstallError, "BUSY"):
            self.install()
        self.fetch.assert_not_called()

    def test_runtime_downloaded_once_and_only_declared_members_published(self):
        stream = io.BytesIO()
        with tarfile.open(fileobj=stream, mode="w:gz") as tar:
            for k, data in {**self.data, "extra": b"unwanted"}.items():
                info = tarfile.TarInfo("dist/" + k)
                info.size = len(data)
                tar.addfile(info, io.BytesIO(data))
        archive = stream.getvalue()
        self.lib.members = {k: "dist/" + k for k in self.data}
        self.lib.downloads = {k: Download("tgz", *pinned(archive), "runtime") for k in self.data}
        self.fetch.side_effect = lambda _: Response(archive)
        self.assertEqual(self.lib.plan("group")[0]["peak"], len(archive) + 11)
        self.install()
        self.fetch.assert_called_once_with("tgz")
        self.assertEqual({p.name for p in self.root.iterdir()}, {"a", "b"})


if __name__ == "__main__":
    unittest.main()
