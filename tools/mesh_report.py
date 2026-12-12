"""Make a portable, offline gallery of LensStage benchmark runs."""
import argparse
import base64
import json
import statistics
from pathlib import Path


def judgment(row):
    versions = row["attempts"]
    good = [a for a in versions if a["step"] != "correction"]
    if not good:
        return None, "未出模"
    original = good[-1]
    if row["case"].get("edit") and original["step"] == "base":
        return "base", "修改未完成，原模型保留"
    if versions[-1]["step"] != "correction":
        return original["step"], "保留已验证版本" if not row.get("error") else "修复未完成，保留原模型"
    alternative = versions[-1]
    before, after = original["review"], alternative["review"]
    if all(r.get("status") == "reviewed" for r in (before, after)):
        gain = after["score"] - before["score"]
        stable = all(after["scores"][k] >= before["scores"][k] for k in ("intent", "geometry"))
        if not alternative["issues"] and stable and gain >= 5:
            return "correction", "候选有改善，请人工复核"
    return original["step"], "保留原模型，修复未达到推荐条件"


def collect(path, replay=False):
    rows = json.loads((path / "results.json").read_text(encoding="utf-8"))
    entries = []
    costs = []
    for row in rows:
        calls, versions = row["calls"], row["attempts"]
        preferred, reason = judgment(row)
        for item in versions:
            img = path / row["id"] / item["step"] / "sheet.png"
            item["image"] = base64.b64encode(img.read_bytes()).decode()
            item["review"] = item.get("review", {"status": "error", "score": None, "summary": "未完成复核"})
        if not replay:
            costs.extend([c["reply"].get("usage", {}) for c in calls])
            costs.extend(a["review"].get("usage", {}) for a in versions)
        errors = [c["reply"]["error"] for c in calls if "error" in c["reply"]]
        entries.append(dict(id=row["id"], case=row["case"], versions=versions, reason=reason,
                            preferred=preferred, error=" · ".join(errors+[row.get("error","")]).strip(" ·"),
                            repairs=sum(c["stage"] == "mesh" and c["repair"] for c in calls),
                            seconds=round(sum(c["seconds"] for c in calls if c["stage"] != "edit"), 1),
                            trace=[str(c["reason"])[:240] for c in calls if "reason" in c]))
    made = [e for e in entries if e["versions"]]
    n = len(entries)
    pairs = [(e["versions"][-2]["review"]["score"], e["versions"][-1]["review"]["score"])
             for e in made if e["versions"][-1]["step"] == "correction"
             and all(a["review"].get("status") == "reviewed" for a in e["versions"][-2:])]
    stats = dict(n=n, built=len(made), first=sum(not e["repairs"] for e in made),
                 checked=sum(not e["versions"][0]["issues"] for e in made),
                 time=round(statistics.median(e["seconds"] for e in entries), 1) if n else None,
                 pairs=len(pairs), improved=sum(y > x for x, y in pairs),
                 same=sum(y == x for x, y in pairs), lower=sum(y < x for x, y in pairs),
                 tokens=sum(c.get("total_tokens", 0) for c in costs))
    return dict(name=path.name, replay=replay, stats=stats, entries=entries)


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("runs", nargs="+", type=Path)
    p.add_argument("--replay", type=Path, action="append", default=[])
    p.add_argument("--out", type=Path, required=True)
    args = p.parse_args()
    runs = [collect(r) for r in args.runs] + [collect(r, True) for r in args.replay]
    for run in runs:
        print(run["name"], run["stats"])
    payload = json.dumps(runs, ensure_ascii=False, separators=(",", ":")).replace("<", "\\u003c")
    with args.out.open("x", encoding="utf-8") as f:
        f.write(Path(__file__).with_suffix(".html").read_text(encoding="utf-8").replace("/*DATA*/", payload))


if __name__ == "__main__":
    main()
