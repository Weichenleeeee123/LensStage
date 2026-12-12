import json
import unittest
from pathlib import Path
from tempfile import mkdtemp

if __package__:
    from .mesh_report import collect, judgment
else:
    from mesh_report import collect, judgment


def version(step, score, intent=85, geometry=85, issues=()):
    return dict(step=step, issues=issues, review={
        "status": "reviewed", "score": score,
        "scores": {"intent": intent, "geometry": geometry},
    })


class CandidateTests(unittest.TestCase):
    def test_legacy_partial_replay_with_missing_image(self):
        folder = Path(mkdtemp(prefix="lensstage-legacy-"))
        row = dict(id="old-1", case={}, calls=[dict(stage="mesh", repair=False, seconds=1, reply={})],
                   attempts=[version("base", 70), version("correction", 81)])
        (folder / row["id"]).mkdir()
        (folder / row["id"] / "result.json").write_text(json.dumps(row), encoding="utf-8-sig")
        run = collect(folder, replay=True)
        self.assertTrue(run["partial"])
        self.assertEqual("base", run["entries"][0]["preferred"])
        self.assertEqual(1, run["stats"]["checked"])
        self.assertEqual(0, run["stats"]["usable"])
        self.assertEqual(0, run["stats"]["requests"])

    def test_director_metrics_separate_first_pass_from_usable_and_missing_evidence(self):
        folder = Path(mkdtemp(prefix="lensstage-metrics-"))
        rows = []
        for name in ("usable", "hard", "pending", "edit", "failed"):
            base = dict(step="base", issues=[], checks=[], relations=[], review={"status":"skipped"})
            row = dict(id=name, suite="director", case={"relations":["visible"]}, attempts=[base],
                       calls=[dict(stage="mesh", seconds=1, repair=False, reply={})])
            rows.append(row)
            if name == "failed":
                row["attempts"] = []
                continue
            if name == "usable":
                base["preview"] = [dict(phase="layout", ms=600),dict(phase="final", ms=1100)]
                row["calls"].append(dict(stage="mesh", seconds=2, repair=True, reply={"usage":{"total_tokens":12}}))
            if name == "edit":
                row["case"]["edit"] = "修改"
                row["error"] = "failed edit"
            if name != "pending":
                base["relations"].append(dict(type="visible",ok=name!="hard"))
            else:
                base["checks"].append(dict(name="visible",ok=None))
            dest = folder / name / "base"
            dest.mkdir(parents=True)
            (dest / "sheet.png").write_bytes(b"fixture")
        (folder / "results.json").write_text(json.dumps(rows),encoding="utf-8")
        stats = collect(folder)["stats"]
        for key, value in dict(n=5, built=4, first=3, checked=2, usable=1, hardFailed=1,
                               preview=1, previewMs=600, pending=1, relationRequired=5,
                               relationPassed=2, requests=6, missing=5, tokens=12).items():
            self.assertEqual(value, stats[key], key)

    def test_no_replacement_on_quality_loss_or_invalid_scale(self):
        original = version("base", 70)
        for edit in (version("correction", 80, intent=83), version("correction", 81, geometry=78),
                     version("correction", 90, issues=["width"]), version("correction", 72)):
            self.assertEqual("base", judgment({"attempts": [original, edit], "case": {}})[0])

    def test_candidate_compared_against_requested_revision(self):
        row = {"case": {"edit": "只升高中间一根"}, "attempts": [
            version("base", 55), version("revision", 74), version("correction", 76)]}
        self.assertEqual("revision", judgment(row)[0])
        row["attempts"][-1] = version("correction", 80)
        self.assertEqual("correction", judgment(row)[0])

    def test_failed_edit_or_missing_review_keeps_previous(self):
        row = {"case": {"edit": "调整"}, "attempts": [version("base", 70)], "error": "HTTP 402"}
        self.assertEqual("base", judgment(row)[0])
        row["attempts"].append(version("revision", 75))
        row["attempts"].append(dict(step="correction", review={"status": "error"}, issues=[]))
        self.assertEqual("revision", judgment(row)[0])
