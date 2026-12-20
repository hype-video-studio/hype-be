"""The memory-saving profile is opt-in and rechecks headroom at every stage."""
import io
from pathlib import Path
import tempfile
import unittest
from unittest.mock import Mock, patch

import staged_wan as stages
import wan

try:
    import numpy as np
except ImportError:
    np = None

READY = dict(index=0, memory=8192, ram=16000, free=6300, available=6600, load=4, commit=9500)


class StagedTests(unittest.TestCase):
    def probe(self, *, supported=True, missing=(), finish=False, **fields):
        with (tempfile.TemporaryDirectory() as folder,
              patch.object(wan, "hardware", return_value={**READY, **fields}),
              patch.object(wan, "has", side_effect=lambda roots, sub, name, size: name not in missing),
              patch.object(wan, "staged_runner", return_value=stages),
              patch.object(wan, "can_enhance", return_value=finish),
              patch.object(stages, "supports", return_value=supported)):
            root = Path(folder)
            (root / "nodes.py").touch()
            plugin = root / "custom_nodes/ComfyUI-GGUF"
            plugin.mkdir(parents=True)
            (plugin / "nodes.py").touch()
            return wan.profile(root, [root])

    def test_full_width_strip_requires_rife_and_extra_headroom(self):
        key = "STAGED_FHD_AREA"
        self.assertEqual(wan.SAMPLING[key], (1088, 704, 49, 4))
        self.assertIn(key, self.probe(free=7070, finish=True)["profiles"])
        self.assertNotIn(key, self.probe(free=7070, finish=True, supported=False)["installedProfiles"])
        for change in (dict(free=6999), dict(available=6599), dict(commit=9499), dict(memory=7999), dict(load=50)):
            stats = dict(free=7070, finish=True) | change
            self.assertNotIn(key, self.probe(**stats)["profiles"])
            self.assertIn(key, self.probe(**stats)["installedProfiles"])
        self.assertNotIn(key, self.probe(free=7070)["installedProfiles"])

    def test_displayed_minimums_match_execution_including_at_the_last_mib(self):
        state = self.probe(finish=True, available=1)
        self.assertEqual(state["profiles"], [])
        self.assertEqual(set(state["requirements"]), set(wan.SAMPLING))
        expected = {
            "COMPACT": (5500, 4650, 8500), "DETAIL": (8701, 6201, 8500),
            "CINEMA": (11200, 15800, 8500), "STAGED_FHD_AREA": (7000, 6600, 9500),
        }
        for key, limits in state["requirements"].items():
            with self.subTest(profile=key):
                self.assertEqual((limits["free"], limits["available"], limits["commit"]),
                                 expected.get(key, (6000, 6000, 9000)))
                at_limit = {k: limits[k] for k in ("memory", "ram", "free", "available", "commit")}
                at_limit["load"] = limits["loadBelow"] - 1
                self.assertIn(key, self.probe(finish=True, **at_limit)["profiles"])
                for field in at_limit:
                    delta = 1 if field == "load" else -1
                    below = at_limit | {field: at_limit[field] + delta}
                    self.assertNotIn(key, self.probe(finish=True, **below)["profiles"])

    def test_limits_are_visible_before_install_and_cannot_enable_a_missing_runner(self):
        missing = self.probe(missing=[wan.VAE])
        self.assertEqual(missing["problem"], "NOT_INSTALLED")
        self.assertEqual(missing["installedProfiles"], [])
        self.assertIn("STAGED", missing["requirements"])
        self.assertNotIn("STAGED", self.probe(supported=False)["requirements"])
        no_commit = {k: v for k, v in READY.items() if k != "commit"}
        self.assertTrue(wan.has_room(no_commit, "COMPACT"))
        self.assertFalse(wan.has_room(no_commit, "STAGED"))
        self.assertFalse(wan.has_room(dict(READY, load=-1), "STAGED"))

    def test_full_width_rechecks_headroom_before_reloading_weights(self):
        runner = Mock(__file__=__file__, has_room=wan.has_room)
        runner.hardware.return_value = READY
        with (patch.object(stages, "exchange", return_value=b"state") as launch,
              patch.object(stages.time, "monotonic", side_effect=[10, 101])):
            self.assertIsNone(stages.generate(runner, {"profile": "STAGED_FHD_AREA"}, 0))
            self.assertEqual(launch.call_count, 1)
        runner.send.assert_called_with(phase="BUSY")

    def test_high_resolution_conditioning_splits_only_space(self):
        vae, frames = Mock(), object()
        out = wan.TiledReference(vae).encode(frames)
        self.assertIs(out, vae.encode_tiled.return_value)
        vae.encode_tiled.assert_called_once_with(frames, tile_x=448, tile_y=448, overlap=96)
        vae.encode.assert_not_called()

    def test_reuses_complete_cinema_bundle_in_a_compatible_installation(self):
        self.assertEqual(self.probe()["profiles"], ["COMPACT", "STAGED", "STAGED_HD", "STAGED_HD_45"])
        self.assertEqual(self.probe(missing=[wan.CLIP])["profiles"], ["STAGED", "STAGED_HD", "STAGED_HD_45"])
        self.assertEqual(self.probe(missing=[wan.LORA.format("low")])["profiles"], ["COMPACT"])
        self.assertNotIn("STAGED", self.probe(supported=False)["installedProfiles"])
        self.assertEqual(self.probe(memory=24000, free=18600, ram=32000, available=17450, commit=24600)
                         ["profiles"], ["COMPACT", "DETAIL", "CINEMA", "STAGED_HD", "STAGED_HD_45"])

    def test_short_hd_reuses_weights_and_fits_a_similar_pixel_budget(self):
        width, height, frames, steps = wan.SAMPLING["STAGED_HD"]
        self.assertEqual((width, height, frames, steps), (720, 1280, 29, 4))
        self.assertEqual(frames % 4, 1)
        self.assertLess(width * height * frames, 480 * 848 * 65 * 1.02)
        self.assertNotIn("STAGED_HD", self.probe(supported=False)["installedProfiles"])
        self.assertNotIn("STAGED_HD", self.probe(free=5999)["profiles"])
        self.assertIn("STAGED_HD", self.probe(load=50)["installedProfiles"])

    def test_45_frame_profile_is_only_offered_when_staging_is_available(self):
        self.assertEqual(wan.SAMPLING["STAGED_HD_45"], (720, 1280, 45, 4))
        self.assertNotIn("STAGED_HD_45", self.probe(supported=False)["installedProfiles"])
        self.assertNotIn("STAGED_HD_45", self.probe(commit=8999)["profiles"])
        self.assertIn("STAGED_HD_45", self.probe(load=75)["installedProfiles"])

    @unittest.skipIf(np is None, "Uses the local video runner's NumPy")
    def test_query_slices_keep_the_entire_key_value_context(self):
        class Matrix(np.ndarray):
            def new_empty(self, shape):
                return np.empty(shape, dtype=self.dtype)

        def full(q, k, v, **options):
            logits = q @ k.transpose(0, 2, 1)
            weights = np.exp(logits - logits.max(axis=2, keepdims=True))
            return weights / weights.sum(axis=2, keepdims=True) @ v

        rng = np.random.default_rng(14032)
        q, k, v = [rng.normal(size=(2, 133, 32)).view(Matrix) for _ in range(3)]
        check = Mock()
        attend = stages.shorter_queries(full, check, window=22)
        np.testing.assert_allclose(attend(q, k, v, heads=1), full(q, k, v), atol=1e-10)
        self.assertEqual(check.call_count, 7)
        check.reset_mock()
        for a, b, c, kw in ((q, k, v, {"mask": object()}), (q, k[:, :18], v[:, :18], {}),
                             (q[:, :22], k[:, :22], v[:, :22], {})):
            np.testing.assert_allclose(attend(a, b, c, **kw), full(a, b, c))
        check.assert_not_called()

    def test_headroom_does_not_change_what_is_installed(self):
        for key, limit in [("load", -1), ("load", 50), ("free", 5999), ("available", 5999), ("commit", 8999)]:
            state = self.probe(missing=[wan.SMALL], **{key: limit})
            self.assertEqual(state["profiles"], [])
            self.assertEqual(state["problem"], "BUSY")
            self.assertEqual(state["installedProfiles"], ["CINEMA", "STAGED", "STAGED_HD", "STAGED_HD_45"])
        self.assertEqual(self.probe(available=5450)["profiles"], ["COMPACT"])

    def test_workers_receive_only_the_inputs_for_their_stage(self):
        runner = Mock(__file__=__file__, has_room=wan.has_room)
        runner.hardware.return_value = READY
        seen = []
        def worker(_, name, device, data, packets):
            seen.append((name, device, list(packets)))
            return name.encode()
        with patch.object(stages, "exchange", side_effect=worker):
            self.assertEqual(stages.generate(runner, {"profile": "STAGED"}, 0), b"DECODE")
        self.assertEqual(seen, [("TEXT", 0, []), ("COARSE", 0, [b"TEXT"]),
                                ("REFINE", 0, [b"TEXT", b"COARSE"]), ("DECODE", 0, [b"REFINE"])])
        self.assertEqual(runner.hardware.call_count, 3)

    def test_stops_before_the_next_model_when_device_changes_or_ram_is_low(self):
        for stats in [{**READY, "index": 3}, {**READY, "commit": 6200}]:
            runner = Mock(__file__=__file__, has_room=wan.has_room)
            runner.hardware.return_value = stats
            with (patch.object(stages, "exchange", return_value=b"state") as launch,
                  patch.object(stages.time, "monotonic", side_effect=[10, 101])):
                self.assertIsNone(stages.generate(runner, {"profile": "STAGED"}, 0))
                self.assertEqual(launch.call_count, 1)
            runner.send.assert_called_with(phase="BUSY")

    def test_temperature_pauses_until_cool_and_aborts_invalid_sensor_readings(self):
        torch = Mock()
        measure = Mock(side_effect=[78, 76, 73])
        with (patch.object(stages, "thermometer", return_value=measure),
              patch.object(stages.time, "sleep") as wait):
            stages.pace(torch, 0)
            self.assertEqual(wait.call_count, 2)
        with patch.object(stages, "thermometer", return_value=lambda: 92):
            with self.assertRaises(RuntimeError):
                stages.pace(torch, 0)

    def test_worker_protocol_rejects_incomplete_and_oversized_packets(self):
        self.assertEqual(stages.read_exact(io.BytesIO(b"ok"), 2), b"ok")
        for size in (0, -1, stages.LIMIT + 1):
            with self.assertRaises(ValueError):
                stages.read_exact(io.BytesIO(), size)
        with self.assertRaises(EOFError):
            stages.read_exact(io.BytesIO(b"partial"), 8)

    def test_failing_worker_is_reaped_without_publishing_an_incomplete_clip(self):
        child = Mock(stdin=io.BytesIO(), stdout=io.BytesIO(b"12\nabc"))
        child.poll.return_value = None
        with patch.object(stages.subprocess, "Popen") as create:
            create.return_value.__enter__.return_value = child
            with self.assertRaises(EOFError):
                stages.exchange(Path("wan.py"), "DECODE", 0, {}, [b"samples"])
        child.kill.assert_called_once()
        self.assertTrue(child.stdin.getvalue().endswith(b"\nsamples"))


if __name__ == "__main__":
    unittest.main()
