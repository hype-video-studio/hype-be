"""Tripod mode should preserve motion and refuse incompatible shot geometries."""
from io import BytesIO
import unittest
from unittest.mock import patch

try:
    import cv2 as cv
    import numpy as np
    from PIL import Image
    import camera_lock as camera
except ImportError:
    camera = None


@unittest.skipIf(camera is None, "Install the video renderer to test camera correction")
class TripodTests(unittest.TestCase):
    def setUp(self):
        cv.setNumThreads(1)

    @staticmethod
    def backdrop():
        rng = np.random.default_rng(2080)
        image = rng.integers(15, 230, (192, 108, 3), dtype=np.uint8)
        return cv.resize(image, (432, 768), interpolation=cv.INTER_CUBIC)

    def test_corner_budget_includes_every_frame_and_the_photo(self):
        path = np.repeat(np.eye(3)[None, :2], 4, axis=0)
        path[:, 0, 2] = [0, -6, 4, 0]
        path[:, 1, 2] = [0, 3, -2, 0]
        crop = camera.safe_crop(path)
        self.assertIsNotNone(crop)
        self.assertLess(1 - crop[0, 0], .054)
        corners = np.array([[0, 0, 1], [432, 0, 1], [0, 768, 1], [432, 768, 1]])
        visible = path @ crop @ corners.T
        self.assertTrue((visible > 0).all())
        self.assertTrue((visible.max(axis=2) < (432, 768)).all())
        path[1, 0, 2] = -40
        self.assertIsNone(camera.safe_crop(path))

    def test_no_fixed_scene_or_too_much_drift_does_not_lock(self):
        frame = self.backdrop()
        gray = camera.gray(frame)
        self.assertIsNone(camera.path_for(np.zeros_like(gray), [frame] * 5))
        self.assertIsNone(camera.path_for(gray, [frame]))
        abrupt = np.roll(frame, 21, axis=1)
        self.assertIsNone(camera.path_for(gray, [frame, frame, abrupt, abrupt, frame]))

    def test_smoothing_the_static_mask_does_not_leave_the_original_silhouette(self):
        # A narrow limb against a textured background, visible only in the first sample.
        clear = self.backdrop() // 3 + 140
        poses = np.repeat(np.eye(3)[None, :2], 4, axis=0)
        for width in (3, 48):
            with self.subTest(width=width):
                photo = clear.copy()
                person = np.s_[260:500, 222:222 + width]
                photo[person] = 20
                mask, _ = camera.plate_masks(photo, [photo, clear, clear, clear], poses)
                self.assertLess(mask[person].max(), .01)
                self.assertGreater(mask[:180].mean(), .75)

    def test_still_detail_is_locked_but_a_crossing_subject_remains_visible(self):
        ref = self.backdrop()
        samples = []
        for i, dx in enumerate((0, 1, 2, 3, 4, 3, 2, 1, 0)):
            moving = ref.copy()
            left = 72 + i * 26
            moving[400:528, left:left+60] = (242, 15, 38)
            samples.append(np.roll(moving, dx, axis=1))
        photo = cv.resize(ref, camera.OUTPUT, interpolation=cv.INTER_CUBIC)
        with BytesIO() as buffer:
            Image.fromarray(photo).save(buffer, format="PNG")
            lock = camera.from_photo(buffer.getvalue(), samples)
        self.assertIsNotNone(lock)
        self.assertLess(lock.alpha[1150, 550], .05)
        self.assertGreater(lock.alpha[300:650].mean(), .65)
        first = cv.resize(samples[0], camera.OUTPUT)
        mid = cv.resize(samples[4], camera.OUTPUT)
        a, b = lock.apply(first, 0.), lock.apply(mid, .5)
        self.assertEqual(b.shape, (1920, 1080, 3))
        before = cv.absdiff(first, mid)[:750].mean()
        after = cv.absdiff(a, b)[:750].mean()
        self.assertLess(after, before * .12)
        self.assertGreater(b[1150, 550, 0], 235)
        self.assertLess(b[1150, 550, 1], 20)
        self.assertGreater(cv.absdiff(a, b)[1100:1180, 510:570].mean(), 30.)

    def test_optional_inputs_are_bounded_and_recoverable(self):
        with BytesIO() as buffer:
            Image.new("RGB", (720, 1280)).save(buffer, format="PNG")
            self.assertIsNone(camera.from_photo(buffer.getvalue(), []))
        with BytesIO() as buffer, patch.object(camera, "prepare", side_effect=cv.error()):
            Image.new("RGB", camera.OUTPUT).save(buffer, format="PNG")
            self.assertIsNone(camera.from_photo(buffer.getvalue(), []))


if __name__ == "__main__":
    unittest.main()
