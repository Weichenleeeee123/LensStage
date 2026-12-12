"""Make a portable, offline gallery of LensStage benchmark runs."""
import argparse
import base64
import json
import statistics
from pathlib import Path


def verified(item):
    return (not item["issues"] and not item.get("warnings") and
            all(c.get("ok") is True for c in item.get("checks", []) + item.get("relations", [])))


def evidence(case, versions):
    by_step = {v["step"]: v for v in versions}
    base = by_step.get("base", {})
    required = ["base"] + (["revision"] if case.get("edit") else [])
    relations = base.get("relations", [])
    expected = case.get("relations", [])
    matched = all(any(r.get("type") == kind and r.get("ok") is True for r in relations)
                  for kind in expected)
    pending = (any(c.get("ok") is None for c in base.get("checks", []) + relations)
               or any(not any(r.get("type") == kind for r in relations) for kind in expected))
    preview = next((p for p in base.get("preview", []) if p.get("phase") in ("layout", "mesh")), None)
    return dict(
        usable=matched and all(step in by_step and by_step[step]["image"] and verified(by_step[step])
                               for step in required),
        hardFailed=bool(base.get("issues")) or any(c.get("ok") is False for c in base.get("checks", []) + relations),
        pending=bool(base and pending), preview=preview,
        relationRequired=bool(expected), relationPassed=bool(expected and matched and
            all(r.get("ok") is True for r in relations if r.get("type") in expected)))


def costs(calls, versions, replay):
    usage = {}

    def record(stage, seconds, counts):
        stats = usage.setdefault(stage, dict(requests=0, seconds=0, tokens=0, missing=0))
        stats["requests"] += 1
        stats["seconds"] = round(stats["seconds"] + seconds, 2)
        if isinstance(counts, dict) and type(counts.get("total_tokens")) is int:
            stats["tokens"] += counts["total_tokens"]
        else:
            stats["missing"] += 1

    if not replay:
        for c in calls:
            record(c["stage"], c["seconds"], c["reply"].get("usage"))
        for item in versions:
            review = item.get("review", {})
            if "visionSeconds" in item or review.get("status") == "reviewed" or review.get("usage"):
                record("vision", item.get("visionSeconds", 0), review.get("usage"))
    return usage


def judgment(row):
    versions = row["attempts"]
    good = [a for a in versions if a["step"] != "correction"]
    if not good:
        return None, "未出模"
    original = good[-1]
    if original["step"] == "revision" and not verified(original):
        return "base", "导演修改未通过全部检查，保留初始版本"
    if row["case"].get("edit") and original["step"] == "base":
        return "base", "修改未完成，原模型保留"
    if versions[-1]["step"] != "correction":
        return original["step"], "未采用视觉修复" if not row.get("error") else "修复未完成，保留原模型"
    alternative = versions[-1]
    before, after = original.get("review", {}), alternative.get("review", {})
    if all(r.get("status") == "reviewed" for r in (before, after)):
        gain = after["score"] - before["score"]
        stable = all(after["scores"][k] >= before["scores"][k] for k in ("intent", "geometry"))
        if verified(alternative) and stable and gain >= 5 and not row.get("error"):
            return "correction", "候选有改善，请人工复核"
    return original["step"], "保留原模型，修复未达到推荐条件"


def collect(path, replay=False):
    full = path / "results.json"
    if full.is_file():
        rows = json.loads(full.read_text(encoding="utf-8-sig"))
    else:
        rows = [json.loads(p.read_text(encoding="utf-8-sig")) for p in sorted(path.glob("*/result.json"))]
        if not rows:
            raise ValueError(f"No completed cases under {path}")
    replay = replay or bool(rows) and all(r.get("replay") for r in rows)
    entries = []
    totals = []
    for row in rows:
        calls, versions = row["calls"], row["attempts"]
        for item in versions:
            img = path / row["id"] / item["step"] / "sheet.png"
            item["image"] = base64.b64encode(img.read_bytes()).decode() if img.is_file() else None
            item["review"] = item.get("review", {"status": "error", "score": None, "summary": "未完成复核"})
        preferred, reason = judgment(row)
        if preferred == "correction" and not all(v["image"] for v in versions[-2:]):
            preferred, reason = versions[-2]["step"], "修复对照图不完整，保留原模型"
        usage = costs(calls, versions, replay or row.get("replay"))
        totals.extend(usage.values())
        errors = [c["reply"]["error"] for c in calls if "error" in c["reply"]]
        errors.extend(a["visionError"] for a in versions if "visionError" in a)
        entries.append(dict(id=row["id"], case=row["case"], versions=versions, reason=reason,
                            **evidence(row["case"], versions),
                            costs=usage, elapsed=row.get("elapsed"), suite=row.get("suite", "mesh"),
                            status=row.get("status", ""), passed=bool(versions and verified(versions[0])),
                            preferred=preferred, error=" · ".join(errors+[row.get("error","")]).strip(" ·"),
                            repairs=sum(c["stage"] == "mesh" and c["repair"] for c in calls),
                            seconds=round(sum(c["seconds"] for c in calls if c["stage"] != "edit"), 1),
                            trace=[str(c["reason"])[:240] for c in calls if "reason" in c]))
    made = [e for e in entries if e["versions"]]
    n = len(entries)
    pairs = [(e["versions"][-2]["review"]["score"], e["versions"][-1]["review"]["score"])
             for e in made if e["versions"][-1]["step"] == "correction"
             and all(a["review"].get("status") == "reviewed" for a in e["versions"][-2:])]
    preview_times = [e["preview"]["ms"] for e in made if e["preview"] and e["preview"].get("ms") is not None]
    stats = dict(n=n, built=len(made), first=sum(not e["repairs"] for e in made),
                 usable=sum(e["usable"] for e in entries), hardFailed=sum(e["hardFailed"] for e in made),
                 preview=sum(e["preview"] is not None for e in made),
                 previewMs=statistics.median(preview_times) if preview_times else None,
                 relationRequired=sum(e["relationRequired"] for e in entries),
                 relationPassed=sum(e["relationPassed"] for e in made),
                 checked=sum(e["passed"] for e in made),
                 multi=sum((e["versions"][0].get("meshCount") or 0) > 1 for e in made),
                 edited=sum(any(v["step"] == "revision" for v in e["versions"]) for e in entries),
                 edits=sum(bool(e["case"].get("edit")) for e in entries),
                 pending=sum(e["pending"] for e in made),
                 time=round(statistics.median(e["seconds"] for e in entries), 1) if n else None,
                 pairs=len(pairs), improved=sum(y > x for x, y in pairs),
                 same=sum(y == x for x, y in pairs), lower=sum(y < x for x, y in pairs),
                 tokens=sum(c["tokens"] for c in totals), requests=sum(c["requests"] for c in totals),
                 missing=sum(c["missing"] for c in totals))
    return dict(name=path.name, replay=replay, partial=not full.is_file(), stats=stats, entries=entries)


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
