"""Verification and timing contracts for the optional local postprocessor."""
import hashlib
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import Mock, patch

import neural_finish as finish
import wan

try:
    import cv2 as cv
    import numpy as np
except ImportError:
    cv = None


class FinishTests(unittest.TestCase):
    def test_full_width_area_loads_rife_without_running_super_resolution(self):
        with patch.object(finish, "motion_model", return_value="rife") as load:
            self.assertEqual(finish.models("torch", native=True), ("rife", None))
            load.assert_called_once_with("torch")
        with self.assertRaises(ValueError):
            finish.render(b"", 49, 3, 0, None, native=True)
        with self.assertRaises(ValueError):
            finish.render(b"", 65, 3, 0, None, lock=Mock(), native=True)

    @unittest.skipIf(cv is None, "Uses NumPy from the local video runner")
    def test_full_width_crop_does_not_resample_the_subject(self):
        pixels = np.arange(704 * 1088 * 3, dtype="uint8").reshape(704, 1088, 3)
        image = finish.native_strip(pixels)
        self.assertEqual(image.shape, (612, 1080, 3))
        self.assertTrue(np.shares_memory(image, pixels))
        np.testing.assert_array_equal(image, pixels[46:-46, 4:-4])
        with self.assertRaises(ValueError):
            finish.native_strip(image)

    def test_monotone_sampling_reuses_restored_frames_and_retains_endpoints(self):
        def load(i):
            self.assertTrue(0 <= i < count)
            loads.append(i)
            return float(i)

        def interpolate(left, right, weight):
            self.assertEqual(right, left + 1)
            self.assertTrue(.01 < weight < .99)
            return left + weight

        for count in (29, 45, 49, 65, 81):
            for seconds in (1, 2, 3, 5, 12, 30):
                with self.subTest(source=count, seconds=seconds):
                    loads = []
                    n = seconds * 24
                    pairs = list(finish.motion_samples(count, n, load, interpolate))
                    self.assertEqual(len(pairs), n)
                    self.assertEqual(pairs[0], (0., 0.))
                    self.assertEqual(pairs[-1], (1., count - 1))
                    self.assertEqual(loads, sorted(set(loads)))
                    if n >= count:
                        self.assertEqual(len(loads), count)
                    for i, (at, value) in enumerate(pairs):
                        self.assertAlmostEqual(at, i / (n - 1))
                        self.assertAlmostEqual(value, at * (count - 1), delta=.010001)

    @unittest.skipIf(cv is None, "Uses OpenCV from the local video runner")
    def test_one_focus_estimate_ignores_uniform_frames_and_a_single_outlier(self):
        gray = np.full((80, 128, 3), 133, dtype=np.uint8)
        lines = gray.copy()
        lines[:, ::5] = 8
        blurred = cv.GaussianBlur(lines, (7, 7), 1.69)
        self.assertEqual(finish.softness([gray] * 5), 0.)
        crisp = finish.softness([lines] * 5)
        soft = finish.softness([blurred, gray, blurred, lines, blurred])
        self.assertEqual(soft, finish.softness([blurred] * 5))
        self.assertGreater(soft, crisp)
        self.assertTrue(0. <= crisp < soft <= 1.)

    @unittest.skipIf(cv is None, "Uses OpenCV from the local video runner")
    def test_back_projection_bounds_texture_and_preserves_positive_and_negative_error(self):
        for width, height, scale in [(720, 64, 1.5), (480, 130, 2.25), (848, 64, 1.275)]:
            with self.subTest(width=width):
                guide = np.full((height, width, 3), (51, 130, 201), dtype=np.uint8)
                dims = round(width * scale), round(height * scale)
                base = cv.resize(guide, dims, interpolation=cv.INTER_LANCZOS4)
                shifted = base + np.array([22, 0, -22], dtype=np.int16)
                recovered = finish.keep_source(guide, shifted.astype('uint8'), 1.)
                np.testing.assert_allclose(recovered, base, atol=1)
                detail = np.full_like(base, (200., 0., -200.), dtype=np.float32)
                bounded = finish.finish_detail(guide, base, detail, 1.)
                self.assertEqual(bounded.dtype, np.uint8)
                self.assertEqual(bounded.shape, base.shape)
                self.assertLessEqual(cv.norm(bounded, base, cv.NORM_INF), 4 if width == 720 else 21)
                self.assertGreater(int(bounded[0, 0, 0]), 51)
                self.assertLess(int(bounded[0, 0, 2]), 201)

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
            load.return_value.render.assert_called_once_with(b"encoded", 65, 7, 1, runner.pace, None, native=False)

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
