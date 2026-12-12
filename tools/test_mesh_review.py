"""python -B -m unittest discover -s tools -p test_mesh_review.py"""
import unittest
import json
import os
from unittest.mock import Mock, patch
from pathlib import Path
from tempfile import mkdtemp

import numpy as np
from PIL import Image

if __package__:
    from . import mesh_review as review
else:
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

    def test_column_major_stock_transform(self):
        data = scene()
        matrix = np.eye(4)
        matrix[:3, 3] = [1., 2., 3.]
        data["stocks"] = [{"asset": "reach", "matrix": matrix.flatten(order="F")}]
        with patch.object(review, "_stock", return_value=(np.zeros((1, 3)), [], [1.] * 3)):
            transformed = list(review._parts(data))[-1]
            np.testing.assert_allclose(transformed["positions"], [[1., 2., 3.]])

    def test_only_local_stock_asset_stems(self):
        for invalid in ("../geometry/box", "https://example.org/a.glb", "D:\\unrelated", "unknown_asset"):
            with self.assertRaises(ValueError):
                review._stock(invalid)


@patch.dict(os.environ, {"LENSSTAGE_VISION_MODEL": "deepseek-flash"})
class VisionTest(unittest.TestCase):
    def setUp(self):
        self.out = Path(mkdtemp(prefix="lensstage-vision-test-"))
        self.answer = {"code": "406153", "scores": {"intent": 80, "geometry": 90,
                       "readability": 76, "composition": 82}, "summary": "翼片被遮挡。",
                       "defects": [{"view": "camera", "problem": "左侧翼片遮挡", "fix": "将左翼向外移 10%"}]}

    def respond(self, payload):
        self.assertEqual(payload["thinking"], {"type": "disabled"})
        self.assertEqual(payload["model"], "deepseek-flash")
        parts = payload["messages"][1]["content"]
        self.assertNotIn("406153", parts[0]["text"])
        self.assertIn(scene()["prompt"], parts[0]["text"])
        self.assertTrue(parts[1]["image_url"]["url"].startswith("data:image/jpeg;base64,"))
        return {"usage": {"total_tokens": 123}, "model": "deepseek-flash",
                "choices": [{"message": {"content": json.dumps(self.answer)}}]}

    def test_offline_and_unsupported_do_not_call_api(self):
        send = Mock()
        result = review.review_scene(scene(), self.out, width=128, transport=send)
        self.assertEqual(result["status"], "skipped")
        self.assertIsNone(result["score"])
        with patch.dict(os.environ, {"LENSSTAGE_VISION_MODEL": "deepseek-chat"}):
            result = review.review_scene(scene(), self.out, 128, True, transport=send)
        self.assertEqual(result["status"], "error")
        send.assert_not_called()

    @patch.object(review.secrets, "randbelow", return_value=306153)
    def test_scores_cost_and_local_repair(self, _):
        result = review.review_scene(scene(), self.out, 128, True, transport=self.respond)
        self.assertEqual(result["score"], 82)
        self.assertIn("左翼向外移", result["repair_instruction"])
        self.assertEqual(result["usage"]["total_tokens"], 123)
        self.assertEqual(json.loads((self.out / "review.json").read_text(encoding="utf-8")), result)

    @patch.object(review.secrets, "randbelow", return_value=306153)
    def test_missing_image_invalid_score_and_failure_never_trigger_edits(self, _):
        for code, score in [("000000", 80), ("406153", 120)]:
            self.answer["code"] = code
            self.answer["scores"]["intent"] = score
            result = review.review_scene(scene(), self.out, 128, True, transport=self.respond)
            self.assertEqual(result["status"], "error")
            self.assertEqual(result["repair_instruction"], "")
            self.assertIsNone(result["score"])
        result = review.review_scene(scene(), self.out, 128, True, transport=Mock(side_effect=TimeoutError()))
        self.assertEqual(result["status"], "error")
        self.assertTrue((self.out / "sheet.png").exists())
