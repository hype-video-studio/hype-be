"""Verify framing and transitions without invoking a GPU or downloading models."""
from io import BytesIO
import unittest
from unittest.mock import Mock, patch

import wan

try:
    import cv2 as cv
    from PIL import Image
    import numpy as np
    import camera_lock as camera
except ImportError:
    camera = None


class AreaProtocolTests(unittest.TestCase):
    def test_invalid_strip_request_is_rejected_without_reading_clip_or_loading_cuda(self):
        for top in (-1, 0.1, True, 1310, 1, "90"):
            with self.subTest(top=top), self.assertRaises(ValueError):
                wan.enhance(dict(seconds=5, frames=65, length=4096, photoLength=1100, areaTop=top))
        with self.assertRaises(ValueError):
            wan.enhance(dict(seconds=5, frames=65, length=4096, areaTop=500))
        for frames in (29, 45, 49):
            with self.assertRaises(ValueError):
                wan.enhance(dict(seconds=5, frames=frames, length=4096, photoLength=1100, areaTop=0))
        for top, count in ((None, 49), (0, 65), (654, 45)):
            with self.assertRaises(ValueError):
                wan.enhance(dict(seconds=5, frames=count, length=4096, photoLength=1100, areaTop=top,
                                 profile="STAGED_FHD_AREA"))

    def test_strip_top_zero_is_distinct_from_full_frame(self):
        runner = Mock()
        runner.read_exact.side_effect = [b"movie", b"picture"]
        ready = dict(index=0, free=7050, available=9100, commit=12600, load=7)
        with (patch.object(wan, "staged_runner", return_value=runner),
              patch.object(wan.threading, "Thread"), patch.object(wan, "camera_option", return_value=True),
              patch.object(wan, "can_enhance", return_value=True), patch.object(wan, "deliver") as deliver,
              patch.object(wan, "hardware", return_value=ready), patch.object(wan, "module") as load):
            load.return_value.render.return_value = b"ready", False
            wan.enhance(dict(length=4096, seconds=5, frames=65, photoLength=1100, areaTop=0))
            deliver.assert_called_once_with(120, b"ready", False)
            hook = load.return_value.render.call_args.args[-1]
            hook([0, 1, 2])
            load.return_value.motion_area.assert_called_once_with(b"picture", [0, 1, 2], 0)
            self.assertFalse(load.return_value.render.call_args.kwargs["native"])
            runner.read_exact.side_effect = [b"movie", b"picture"]
            wan.enhance(dict(length=4096, seconds=3, frames=49, photoLength=1100, areaTop=974,
                             profile="STAGED_FHD_AREA"))
            self.assertTrue(load.return_value.render.call_args.kwargs["native"])
            load.return_value.render.call_args.args[-1]([5, 6])
            load.return_value.motion_area.assert_called_with(b"picture", [5, 6], 974)


@unittest.skipIf(camera is None, "Install the video renderer to test motion areas")
class AreaPictureTests(unittest.TestCase):
    def setUp(self):
        cv.setNumThreads(1)
        self.buffer = BytesIO()
        Image.new("RGB", (1080, 1920), (11, 20, 255)).save(self.buffer, format="PNG")

    def test_center_is_animated_edges_fade_and_the_rest_is_unchanged(self):
        patch = np.full((480, 848, 3), (255, 32, 4), "uint8")
        image = cv.resize(patch, (1080, 612))
        for top in (0, 654, 1308):
            strip = camera.motion_area(self.buffer.getvalue(), [patch] * 3, top)
            self.assertFalse(strip.stabilized)
            actual = strip.apply(image, .5)
            self.assertEqual(actual.shape, (1920, 1080, 3))
            self.assertTrue(np.all(actual[:top] == (11, 20, 255)))
            self.assertTrue(np.all(actual[top+612:] == (11, 20, 255)))
            self.assertTrue(np.all(actual[top+295] == (255, 32, 4)))
            if top:
                self.assertTrue(np.all(actual[top] == (11, 20, 255)))
                self.assertTrue(120 < actual[top+41, 33, 0] < 145)
            else:
                self.assertTrue(np.all(actual[0] == (255, 32, 4)))
            if top == 1308:
                self.assertTrue(np.all(actual[-1] == (255, 32, 4)))

    def test_pan_does_not_duplicate_a_person_where_the_clip_meets_the_photo(self):
        # A shift exposes a margin of the photo. The same figure must not
        # appear once on the old side of the join and again on the new side.
        for sign in (-1, 1):
            with self.subTest(direction=sign):
                def scene(distance):
                    image = np.full((245, 432, 3), 170, "uint8")
                    image[90:155, 410-distance:430-distance] = (218, 38, 16)
                    image[90:155, 190-distance:210-distance] = (22, 35, 180)
                    return image if sign > 0 else cv.flip(image, 1)

                points = range(0, 25, 4)
                path = np.repeat(np.eye(3)[None, :2], len(points), axis=0)
                path[:, 0, 2] = np.array(points) * sign
                samples = [np.roll(scene(n), n * sign, axis=1) for n in points]
                photo = np.full((1920, 1080, 3), 170, "uint8")
                photo[600:1212] = cv.resize(scene(0), (1080, 612))
                with BytesIO() as data, patch.object(camera, "path_for", return_value=path):
                    Image.fromarray(photo).save(data, format="PNG")
                    strip = camera.motion_area(data.getvalue(), samples, 600)
                end = strip.apply(cv.resize(samples[-1], (1080, 612)), 1.)
                row = end[900] if sign > 0 else end[900, ::-1]
                # Keep the person at the edge and the motion in the center.
                np.testing.assert_array_equal(row[1050], [218, 38, 16])
                np.testing.assert_array_equal(row[990], [170, 170, 170])
                np.testing.assert_array_equal(row[440], [22, 35, 180])
                np.testing.assert_array_equal(row[500], [170, 170, 170])

    def test_never_expands_a_bad_strip_or_photo_to_the_full_frame(self):
        for top in (-2, 1310, "600", False, 311):
            with self.assertRaises(ValueError):
                camera.motion_area(self.buffer.getvalue(), [], top)
        with BytesIO() as short:
            Image.new("RGB", (720, 1280)).save(short, format="PNG")
            with self.assertRaises(ValueError):
                camera.motion_area(short.getvalue(), [], 0)


if __name__ == "__main__":
    unittest.main()
