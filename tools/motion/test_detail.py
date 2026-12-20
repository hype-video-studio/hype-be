"""Tests for the optional CPU finishing step in the local Wan runner."""
import unittest
from unittest.mock import patch

import wan

try:
    import cv2
    import numpy as np
    from PIL import Image
except ImportError:
    cv2 = None


class Runner(unittest.TestCase):
    def test_opencv_is_optional(self):
        with patch.dict("sys.modules", {"cv2": None}):
            self.assertIsNone(wan.reference_detail(None, []))


@unittest.skipIf(cv2 is None, "Uses the optional local OpenCV stack")
class StationaryDetail(unittest.TestCase):
    def setUp(self):
        # Fine texture and distributed features are visible on a static wall.
        rng = np.random.default_rng(20261220)
        cells = rng.integers(26, 172, (100, 60, 3), dtype=np.uint8)
        self.source = cv2.resize(cells, (480, 854), interpolation=cv2.INTER_NEAREST)
        self.source[::3] += 51
        self.photo = Image.fromarray(self.source)
        self.first = cv2.resize(self.source, (288, 512), interpolation=cv2.INTER_AREA)

    def test_retains_reference_detail_but_never_paints_over_a_moving_object(self):
        samples = []
        for column in range(39, 180, 20):
            image = self.first.copy()
            image[168:304, column:column + 63] = [238, 23, 24]
            samples.append(image)
        size, restore = wan.reference_detail(self.photo, samples)
        self.assertEqual(size, (480, 854))
        for i, sample in enumerate(samples):
            original = cv2.resize(sample, size, interpolation=cv2.INTER_LANCZOS4)
            out = restore(i, sample)
            self.assertEqual(out.shape, self.source.shape)
            self.assertEqual(out.dtype, np.uint8)
            region = np.s_[43:212, 40:355]
            before = cv2.absdiff(original, self.source)[region].mean()
            after = cv2.absdiff(out, self.source)[region].mean()
            self.assertLess(after, before * .6)
            self.assertLessEqual(cv2.absdiff(out, original)[311:461, 93:362].max(), 1)

    def test_revealed_background_has_no_outline_of_the_departing_subject(self):
        original = self.source.copy()
        body = np.s_[250:590, 180:235]
        original[body] = 8
        frames = [original, self.source, self.source, self.source]
        _, render = wan.reference_detail(Image.fromarray(original), frames)
        clear = render(3, self.source)
        self.assertLessEqual(cv2.absdiff(clear, self.source)[body].max(), 1)

    def test_untracked_images_and_hard_cuts_keep_generated_frames(self):
        still = self.first
        blank = np.full_like(still, 164)
        for frames in [[still, blank, still], [blank] * 5, [still, still, 255 - still, still]]:
            self.assertIsNone(wan.reference_detail(self.photo, frames))

    def test_tracks_camera_motion_without_locking_the_world_to_frame_zero(self):
        samples = [np.roll(self.first, n, axis=1) for n in range(7)]
        _, restore = wan.reference_detail(self.photo, samples)
        start = restore(0, samples[0])
        end = restore(len(samples) - 1, samples[-1])
        delta, response = cv2.phaseCorrelate(
            cv2.cvtColor(start, cv2.COLOR_RGB2GRAY).astype("f"),
            cv2.cvtColor(end, cv2.COLOR_RGB2GRAY).astype("f"),
        )
        self.assertGreater(response, .3)
        self.assertGreater(delta[0], 7.)
        self.assertLess(delta[0], 12.)
        self.assertLess(abs(delta[1]), .35)


if __name__ == "__main__":
    unittest.main()
