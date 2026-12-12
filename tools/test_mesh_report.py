import unittest

if __package__:
    from .mesh_report import judgment
else:
    from mesh_report import judgment


def version(step, score, intent=85, geometry=85, issues=()):
    return dict(step=step, issues=issues, review={
        "status": "reviewed", "score": score,
        "scores": {"intent": intent, "geometry": geometry},
    })


class CandidateTests(unittest.TestCase):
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
