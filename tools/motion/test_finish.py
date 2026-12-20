"""Verification and timing contracts for the optional local postprocessor."""
import hashlib
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import Mock, patch

import neural_finish as finish
import wan


class FinishTests(unittest.TestCase):
    def test_short_shots_can_use_master_bitrate_within_the_clip_limit(self):
        self.assertEqual(finish.h264_options(3)["maxrate"], "26000k")
        for length in range(1, 31):
            options = finish.h264_options(length)
            kbps = int(options["maxrate"].removesuffix("k"))
            buffer = int(options["bufsize"].removesuffix("k"))
            self.assertLessEqual(kbps * length + buffer, 360000)
            self.assertGreaterEqual(kbps, 11000)
        for length in (0, 31):
            with self.assertRaises(ValueError):
                finish.h264_options(length)

    def test_fractional_times_span_both_endpoints_even_for_a_long_or_short_cut(self):
        for source in (29, 45, 49, 65, 81):
            for seconds in (1, 4, 8, 30):
                samples = list(finish.times(source, seconds * 24))
                self.assertEqual(len(samples), seconds * 24)
                self.assertEqual(samples[0], (0, 0))
                self.assertEqual(samples[-1], (source - 1, 0))
                for k, (n, fraction) in enumerate(samples):
                    self.assertAlmostEqual(n + fraction, k * (source - 1) / (len(samples) - 1))
                    self.assertTrue(0 <= fraction < 1)
                    if fraction:
                        self.assertLess(n + 1, source)
        for n in (0, 1, 721):
            with self.assertRaises(ValueError):
                list(finish.times(49, n))

    def test_missing_changed_and_redirected_files_cannot_be_executed(self):
        content = b"local weights"
        manifest = {"weights": (len(content), hashlib.sha256(content).hexdigest())}
        with tempfile.TemporaryDirectory() as d, patch.object(finish, "FILES", manifest):
            root = Path(d)
            file = root / "weights"
            self.assertFalse(finish.installed(root))
            file.write_bytes(content)
            self.assertTrue(finish.installed(root, verify=True))
            file.write_bytes(content[::-1])
            self.assertFalse(finish.installed(root, verify=True))
            file.write_bytes(content + content)
            self.assertFalse(finish.installed(root))
            if os.name != "nt":
                file.rename(root / "elsewhere")
                file.symlink_to(root / "elsewhere")
                self.assertFalse(finish.installed(root))

    def test_rejects_invalid_media_parameters_without_starting_cuda(self):
        for field, value in (("length", 3), ("length", 50_000_001), ("frames", 71), ("seconds", 31), ("seconds", 0),
                             ("photoLength", -1), ("photoLength", 8_000_001), ("photoLength", 1.1)):
            job = dict(length=2048, frames=49, seconds=4)
            job[field] = value
            with self.assertRaises(ValueError):
                wan.enhance(job)

    def test_memory_pressure_falls_back_to_the_original_shot_without_running_torch(self):
        runner = Mock()
        runner.read_exact.return_value = b"encoded"
        busy = dict(free=3800, available=9000, commit=12000, load=9)
        with (patch.object(wan, "staged_runner", return_value=runner),
              patch.object(wan.threading, "Thread"), patch.object(wan.time, "sleep"),
              patch.object(wan, "can_enhance", return_value=True), patch.object(wan, "send") as send,
              patch.object(wan, "hardware", return_value=busy) as hardware, patch.object(wan, "module") as load):
            wan.enhance(dict(length=2048, seconds=4, frames=65))
            self.assertEqual(hardware.call_count, 6)
            send.assert_called_once_with(phase="BUSY")
            load.assert_not_called()

    def test_waits_for_device_release_then_sends_already_timed_frames(self):
        runner = Mock()
        runner.read_exact.return_value = b"encoded"
        ready = dict(index=1, free=6450, available=9000, commit=12000, load=3)
        with (patch.object(wan, "staged_runner", return_value=runner),
              patch.object(wan.threading, "Thread"), patch.object(wan.time, "sleep") as pause,
              patch.object(wan, "can_enhance", return_value=True), patch.object(wan, "deliver") as deliver,
              patch.object(wan, "hardware", side_effect=[{**ready, "load": 92}, ready]),
              patch.object(wan, "module") as load):
            load.return_value.render.return_value = b"finished", False
            wan.enhance(dict(length=2048, seconds=7, frames=65))
            pause.assert_called_once()
            deliver.assert_called_once_with(168, b"finished", False)
            load.return_value.render.assert_called_once_with(b"encoded", 65, 7, 1, runner.pace, None)

    def test_optional_reference_is_separate_and_result_counts_only_an_actual_lock(self):
        runner = Mock()
        runner.read_exact.side_effect = [b"movie", b"picture"]
        ready = dict(index=1, free=6450, available=9000, commit=12000, load=3)
        with (patch.object(wan, "staged_runner", return_value=runner),
              patch.object(wan.threading, "Thread"), patch.object(wan, "camera_option", return_value=True),
              patch.object(wan, "can_enhance", return_value=True), patch.object(wan, "deliver") as deliver,
              patch.object(wan, "hardware", return_value=ready), patch.object(wan, "module") as load):
            load.return_value.render.return_value = b"stable", True
            wan.enhance(dict(length=2048, seconds=3, frames=49, photoLength=4096))
            deliver.assert_called_once_with(72, b"stable", True)
            self.assertEqual([call.args[1] for call in runner.read_exact.call_args_list], [2048, 4096])
            hook = load.return_value.render.call_args.args[-1]
            hook([0, 1, 2])
            load.return_value.from_photo.assert_called_once_with(b"picture", [0, 1, 2])
            load.return_value.from_photo.side_effect = ValueError()
            self.assertIsNone(hook([]))


if __name__ == "__main__":
    unittest.main()
