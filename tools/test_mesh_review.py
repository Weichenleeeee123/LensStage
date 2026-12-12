"""python -B -m unittest discover -s tools -p test_mesh_review.py"""
import unittest
from pathlib import Path
from tempfile import mkdtemp

import numpy as np
from PIL import Image

import mesh_review as review


def triangle(z, rgb, role):
    return {"positions": [-1, -1, z, 1, -1, z, 0, 1, z],
            "indices": [0, 1, 2], "color": rgb, "role": role}


def scene():
    return {"prompt": "红色翼片与绿色背板", "camera": {
        "position": [0, 0, 4], "yaw": 0, "pitch": 0, "roll": 0, "focal": 35},
        "parts": [triangle(1., [1, 0, 0], "HERO"), triangle(0., [0, 1, 0], "SHELL")]}


class RasterTest(unittest.TestCase):
    def setUp(self):
        self.out = Path(mkdtemp(prefix="lensstage-review-"))

    def test_depth_independent_of_order_and_views(self):
        data = scene()
        for reverse in (False, True):
            if reverse:
                data["parts"].reverse()
            views = review.render_views(data, self.out, 256)
            self.assertEqual(set(views), set(review.VIEWS))
            for name in ("front", "camera"):
                with Image.open(self.out / f"{name}.png") as im:
                    r, g, b = im.getpixel((128, 72))
                    self.assertGreater(r, 100)
                    self.assertEqual((g, b), (0, 0))
                self.assertEqual(views[name]["by_role"]["SHELL"], 0)
            self.assertEqual(views["top"]["coverage"], 0)
            with Image.open(self.out / "sheet.png") as sheet:
                self.assertGreater(sheet.height, 288)
                self.assertEqual(sheet.width, 512)

    def test_camera_pose_and_near_clipping(self):
        data = scene()
        data["camera"]["yaw"] = 180
        self.assertEqual(review.render_views(data, self.out, 128)["camera"]["coverage"], 0)
        data["camera"].update(yaw=-90, pitch=0, roll=0, position=[-4, 0, 0])
        data["parts"][0]["positions"] = [0, -1, 1, 0, -1, -1, -5, 1, 0]
        views = review.render_views(data, self.out, 128)
        self.assertGreater(views["camera"]["coverage"], 0)
        self.assertGreater(views["side"]["coverage"], 0)
        self.assertGreater(views["top"]["coverage"], 0)
        bad = scene()
        bad["parts"][0]["indices"] = [-1, 1, 2]
        with self.assertRaises(ValueError):
            review.render_views(bad, self.out, 128)

    def test_perspective_interpolates_reciprocal_depth(self):
        # A slanted face is closer at its centre than the flat one only in reciprocal depth.
        points = np.array([[[0, 0, 1.], [10, 0, .1], [0, 10, .1]],
                           [[0, 0, .33], [10, 0, .33], [0, 10, .33]]])
        _, owner = review._raster(points, np.array([0, 1]), 10, 10)
        self.assertEqual(owner[3, 3], 0)
        self.assertEqual(owner[4, 4], 1)
