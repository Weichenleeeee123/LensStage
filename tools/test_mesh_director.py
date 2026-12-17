import copy
import json
import os
import sys
import threading
import unittest
from collections import Counter
from pathlib import Path
from tempfile import mkdtemp
from types import SimpleNamespace
from unittest.mock import Mock, patch
from urllib.error import HTTPError

if __package__:
    from . import mesh_bench as bench
    from .mesh_contract import assess, select_target, verify_edit
else:
    import mesh_bench as bench
    from mesh_contract import assess, select_target, verify_edit


def fixture():
    return dict(prompt="两件道具", actors=0, inBounds=True, camera=dict(
        position=[0, 1, 5], yaw=0, pitch=0, roll=0, focal=35),
        objects=[dict(name=name, id=i, editable=True, kind="mesh", code="box(1,1,1)",
                      min=[i-2,0,-.5], max=[i-1,1,.5]) for i, name in [(0, "老收音机"), (3, "水壶")]],
        parts=[dict(id=i, role="HERO", positions=[0,0,0,1,0,0,0,1,0],
                    indices=[0,1,2], color=[1,0,0]) for i in (0,3)])


class DirectorTests(unittest.TestCase):
    def test_blocking_cases_need_geometric_evidence_for_every_requested_relation(self):
        cases = bench.read(bench.ROOT / "tools/blocking_cases.json")
        self.assertEqual(len(cases), len({case["id"] for case in cases}))
        for case in cases:
            self.assertTrue(case["relations"])
            scene = fixture()
            scene["actors"] = case["actors"]
            scene["relations"] = [dict(type=kind, ok=True) for kind in case["relations"]]
            report = assess(scene, case, "base")
            self.assertTrue(all(check["ok"] for check in report["checks"]))
            omitted = scene["relations"].pop()["type"]
            checks = assess(scene, case, "base")["checks"]
            self.assertTrue(any(omitted in c["name"] and c["ok"] is None for c in checks))

    def test_offline_director_cli_defaults_and_legacy_mesh_requires_hero(self):
        out = Path(mkdtemp(prefix="lensstage-cli-"))
        cp = out / "cp.txt"
        cp.write_text("fixture")
        argv = ["mesh_bench.py", "--classpath", str(cp), "--replay", str(out), "--width", "128"]
        with patch.object(bench.subprocess, "Popen") as popen, patch.object(
                bench, "exchange", return_value=fixture()), patch.object(bench,"credential") as secret:
            popen.return_value.poll.return_value = 0
            for suite in ("director","mesh"):
                with patch.object(sys,"argv",argv+["--suite",suite,"--out",str(out/suite)]):
                    bench.main()
            secret.assert_not_called()
        director = bench.read(out / "director" / "results.json")
        self.assertEqual(["waitdoor-1","hide-1","ride-1"], [row["id"] for row in director])
        self.assertTrue(all(row["attempts"] and row["replay"] for row in director))
        legacy = bench.read(out / "mesh" / "results.json")
        self.assertTrue(all(not row["attempts"] and "自定义网格" in row["error"] for row in legacy))

    def test_suite_is_balanced_and_retains_everyday_examples(self):
        cases = bench.read(Path(__file__).with_name("director_cases.json"))
        self.assertEqual(30, len({c["id"] for c in cases}))
        self.assertEqual([5]*6, sorted(Counter(c["group"] for c in cases).values()))
        self.assertEqual(["waitdoor","hide","ride"], [c["id"] for c in cases if c["id"] in ("waitdoor","hide","ride")])
        self.assertTrue(all(c["avoid"] and c["accept"] and bool(c.get("edit")) == bool(c.get("target")) for c in cases))

    def test_checks_distinguish_missing_evidence_and_geometry_failures(self):
        scene = fixture()
        case = dict(actors=0, editable=2, layout="gap", relations=["visible"])
        before = assess(scene, case, "base")
        self.assertEqual(2, before["editableCount"])
        self.assertIsNone(before["checks"][-1]["ok"])
        self.assertFalse(before["issues"])
        scene["relations"] = [{"from":0,"to":3,"type":"visible","ok":False}]
        scene["objects"][1]["min"] = [-.9,0,-.5]
        after = assess(scene, case, "base")
        self.assertIn("机位下的排列", after["issues"])
        self.assertIn("要求关系 visible", after["issues"])
        self.assertNotIn("code", after["objects"][0])

    def test_no_default_hero_for_ambiguous_edits_and_no_multi_object_auto_repair(self):
        scene = fixture()
        self.assertEqual(0, select_target(scene, {"target":"收音机"}))
        for case in ({}, {"target":"机|壶"}, {"target":"台灯"}):
            with self.assertRaises(ValueError):
                select_target(scene, case)
        with self.assertRaises(ValueError):
            select_target(scene, {"target":"收音机"}, correction=True)
        change = copy.deepcopy(scene)
        change["objects"][0]["code"] = "box(2,1,1)"
        change["parts"][0]["positions"][3] = 2
        verify_edit(scene, change, 0)
        with self.assertRaises(ValueError):
            verify_edit(scene, change, 3)
        change["objects"][1]["position"] = [4,0,0]
        with self.assertRaises(ValueError):
            verify_edit(scene, change, 0)

    def test_incomplete_geometry_or_stock_motion_rejects_edit(self):
        scene = fixture()
        change = copy.deepcopy(scene)
        change["objects"][0]["code"] = "box(2,1,1)"
        change["parts"][0]["positions"][3] = 2
        change["stocks"] = [{"asset":"chair"}]
        with self.assertRaises(ValueError):
            verify_edit(scene, change, 0)
        change.pop("stocks")
        change["parts"].pop(0)
        with self.assertRaises(ValueError):
            verify_edit(scene, change, 0)

    def test_extra_object_is_failed_check_and_unknown_relation_needs_review(self):
        scene = fixture()
        scene["objects"].append(dict(scene["objects"][0], id=10))
        scene["relations"] = [{"from":0, "to":3, "type":"visible"}]
        result = assess(scene, dict(actors=0, layout="gap"), "base")
        self.assertIn("机位下的排列", result["issues"])
        self.assertIsNone(result["checks"][-1]["ok"])

    def test_correction_writes_separate_versions_and_never_reuses_folder(self):
        args = SimpleNamespace(width=128, vision=True, correct=True, replay=None,
                               suite="director", classpath=Mock())
        folder = Path(mkdtemp(prefix="lensstage-copy-")) / "mock-1"
        args.classpath.read_text.return_value = "fixture"
        scene = fixture()
        scene["objects"].pop()
        scene["parts"].pop()
        change = copy.deepcopy(scene)
        change["objects"][0]["code"] = "box(2,1,1)"
        change["parts"][0]["positions"][3] = 2
        case = {"actors":0, "prompt":"物件"}
        with patch.object(bench.subprocess, "Popen") as popen, patch.object(
                bench, "exchange", side_effect=[scene, change]) as exchange, patch.object(
                bench, "review_with_guard", return_value={"status":"reviewed", "score":60, "repair_instruction":"调整"}):
            popen.return_value.poll.return_value = 0
            row = bench.run(case, folder, args, None, threading.Event())
            self.assertEqual(["base","correction"], [a["step"] for a in row["attempts"]])
            self.assertEqual(0, exchange.call_args.args[1]["targetId"])
            with self.assertRaises(FileExistsError):
                bench.run(case, folder, args, None, threading.Event())
        for step, expected in (("base",scene), ("correction",change)):
            self.assertEqual(expected, bench.read(folder / step / "scene.json"))
            self.assertEqual(expected["objects"][0]["code"], (folder / step / "object-0.dsl").read_text())

    def test_rejection_halts_all_subsequent_generation_or_vision_requests(self):
        for code in (401,402,403,429):
            stop = threading.Event()
            with patch.object(bench.requests, "post", return_value=Mock(status_code=code)) as post:
                self.assertIn("error", bench.answer({}, "mesh", "fixture", stop))
                with self.assertRaises(RuntimeError):
                    bench.answer({}, "edit", "fixture", stop)
                self.assertEqual(1, post.call_count)
            stop.clear()
            args = SimpleNamespace(width=128, vision=True)
            error = HTTPError("https://example.invalid", code, "fixture", None, None)
            with patch.dict(os.environ, LENSSTAGE_VISION_MODEL="mock"), patch.object(
                    bench, "_send", side_effect=error) as send:
                out = Path(mkdtemp(prefix="lensstage-stop-"))
                result = bench.review_with_guard(fixture(), out, args, stop, {})
                self.assertEqual("error", result["status"])
                self.assertFalse(result["repair_instruction"])
                self.assertTrue(stop.is_set())
                with self.assertRaises(RuntimeError):
                    bench.review_with_guard(fixture(), out, args, stop, {})
                self.assertEqual(1, send.call_count)

    def test_visual_failure_cannot_issue_correction(self):
        args = SimpleNamespace(width=128, vision=True, correct=True, replay=None,
                               suite="director", classpath=Mock())
        folder = Path(mkdtemp(prefix="lensstage-mock-")) / "mock-1"
        args.classpath.read_text.return_value = "fixture"
        scene = fixture()
        scene["objects"].pop()
        scene["parts"].pop()
        with patch.object(bench.subprocess, "Popen") as popen, patch.object(
                bench, "exchange", return_value=scene) as exchange, patch.object(
                bench, "review_with_guard", return_value={"status":"error", "score":5, "repair_instruction":"bad"}):
            popen.return_value.poll.return_value = 0
            row = bench.run({"actors":0, "prompt":"物件"}, folder, args, None, threading.Event())
        self.assertEqual(1, exchange.call_count)
        self.assertEqual("flagged", row["status"])
        self.assertEqual(1, len(json.loads((folder/"result.json").read_text(encoding="utf-8"))["attempts"]))
