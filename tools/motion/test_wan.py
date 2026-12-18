import unittest
from unittest.mock import patch
import tempfile
from pathlib import Path
import wan


class Profiles(unittest.TestCase):
    def ready(self, **override):
        stats = dict(memory=8192, free=6200, ram=16200, available=7200, load=3, commit=12900)
        stats.update(override)
        with tempfile.TemporaryDirectory() as d, patch.object(wan, "hardware", return_value=stats), patch.object(wan, "has", return_value=True):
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

    def test_runtime_never_contacts_a_model_host(self):
        for event in ("socket.connect", "socket.bind", "socket.getaddrinfo"):
            with self.assertRaises(PermissionError):
                wan.private_only(event, None)


if __name__ == "__main__":
    unittest.main()
