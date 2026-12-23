import unittest
from unittest.mock import patch
import tempfile
from pathlib import Path
import prepare_wan
import wan


class Profiles(unittest.TestCase):
    def ready(self, missing=(), **override):
        stats = dict(memory=8192, free=6200, ram=16200, available=7200, load=3, commit=12900)
        stats.update(override)
        def has(roots, sub, name, expected):
            return name not in missing

        with tempfile.TemporaryDirectory() as d, patch.object(wan, "hardware", return_value=stats), patch.object(wan, "has", side_effect=has):
            root = Path(d)
            (root / "nodes.py").touch()
            plugin = root / "custom_nodes/ComfyUI-GGUF"
            plugin.mkdir(parents=True)
            (plugin / "nodes.py").touch()
            return wan.profile(root, [root])

    def test_low_headroom_is_not_allowed_to_page_or_fall_back_to_a_network_model(self):
        for field in ("available", "commit", "free"):
            result = self.ready(**{field: 2048})
            self.assertEqual(result["problem"], "BUSY")
            self.assertEqual(result["profiles"], [])
        self.assertEqual(self.ready(memory=4096)["problem"], "HARDWARE")
        self.assertEqual(self.ready(load=91)["profiles"], [])

    def test_recommendations_depend_on_both_free_device_and_host_memory(self):
        self.assertEqual(self.ready()["profiles"], ["COMPACT"])
        self.assertEqual(self.ready(memory=12288, free=9400)["profiles"], ["COMPACT", "DETAIL"])
        high = self.ready(memory=24000, free=20500, ram=32000, available=18200, commit=27000)
        self.assertEqual(high["profiles"], ["COMPACT", "DETAIL", "CINEMA"])

    def test_installation_survives_a_busy_gpu_but_never_enables_missing_or_blocked_models(self):
        busy = self.ready(load=89)
        self.assertEqual(busy["installedProfiles"], ["COMPACT", "DETAIL", "CINEMA"])
        self.assertEqual(busy["profiles"], [])
        small = self.ready(missing=[wan.LOW])
        self.assertEqual(small["installedProfiles"], ["COMPACT", "DETAIL"])
        self.assertEqual(small["profiles"], ["COMPACT"])
        large = self.ready(missing=[wan.CLIP])
        self.assertEqual(large["installedProfiles"], ["CINEMA"])
        self.assertEqual(large["profiles"], [])
        self.assertEqual(large["problem"], "HARDWARE")
        incomplete = self.ready(missing=[wan.VAE])
        self.assertEqual(incomplete["installedProfiles"], [])
        self.assertEqual(incomplete["problem"], "NOT_INSTALLED")

    def test_runtime_never_contacts_a_model_host(self):
        for event in ("socket.connect", "socket.bind", "socket.getaddrinfo"):
            with self.assertRaises(PermissionError):
                wan.private_only(event, None)


    def test_idle_gpu_with_room_wins_and_an_unreadable_row_does_not_hide_it(self):
        rows = "0, Busy, 24000, 18400, 91\n1, unknown, N/A, N/A, 0\n2, Idle, 8192, 6580, 7\n"
        self.assertEqual(wan.select_gpu(rows)["gpu"], "Idle")
        self.assertEqual(wan.select_gpu(rows + "3, Spare, 16384, 14100, 6\n")["index"], 3)
        self.assertEqual(wan.select_gpu("0, Idle, 8192, 7000, [N/A]")["load"], -1)
        self.assertIsNone(wan.select_gpu("missing"))

    def test_unexpected_local_files_are_not_silently_replaced_or_loaded(self):
        with tempfile.TemporaryDirectory() as d, patch.object(prepare_wan, "fetch") as fetch:
            path = Path(d)
            bad = path / "clip_vision" / wan.CLIP
            bad.parent.mkdir()
            bad.write_bytes(b"test")
            self.assertFalse(wan.has([path], "clip_vision", wan.CLIP, 12))
            with self.assertRaises(SystemExit):
                prepare_wan.prepare([path], "compact", True, False)
            fetch.assert_not_called()
            self.assertEqual(bad.read_bytes(), b"test")

    def test_setup_plan_has_no_side_effects_and_the_installer_reuses_verified_weights(self):
        import hashlib
        spec = {"x.safetensors": {"bundle": "common", "bytes": 4, "sha256": hashlib.sha256(b"test").hexdigest()}}
        with tempfile.TemporaryDirectory() as d, patch.object(prepare_wan, "FILES", spec), patch.object(prepare_wan, "fetch") as fetch:
            original = Path(d)
            fresh = original / "new"
            prepare_wan.prepare([fresh], "all", False, False)
            self.assertFalse(fresh.exists())
            (original / "x.safetensors").write_bytes(b"test")
            prepare_wan.prepare([fresh, original], "all", True, False)
            self.assertFalse(fresh.exists())
            fetch.assert_not_called()


if __name__ == "__main__":
    unittest.main()
