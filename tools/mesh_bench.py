"""Drive the actual Kotlin scene pipeline. Network use is explicit. See docs/mesh-bench.md."""
import argparse
import concurrent.futures
import json
import os
from pathlib import Path
import subprocess
import time
import threading

import requests

from mesh_review import review_scene

ROOT = Path(__file__).resolve().parents[1]
URL = "https://api.deepseek.com/chat/completions"


def write(path, obj):
    with path.open("x", encoding="utf-8") as f:
        json.dump(obj, f, ensure_ascii=False, indent=2)


def read(path):
    return json.loads(path.read_text(encoding="utf-8-sig"))


def credential():
    value = os.environ.get("DEEPSEEK_API_KEY")
    env = ROOT / ".env"
    if not value and env.is_file():
        for line in env.read_text(encoding="utf-8-sig").splitlines():
            name, _, v = line.partition("=")
            if name.strip() == "DEEPSEEK_API_KEY":
                value = v.strip().strip("\"'")
    if not value:
        raise SystemExit("DEEPSEEK_API_KEY missing")
    return value


def answer(body, stage, key):
    try:
        r = requests.post(URL, json=body, headers={"Authorization": "Bearer " + key},
                          allow_redirects=False, timeout=(5, 18 if stage == "plan" else 38))
        if r.status_code != 200:
            return {"error": "HTTP %s" % r.status_code}
        payload = r.json()
        choice = payload["choices"][0]
        return {"model": payload["model"], "usage": payload.get("usage", {}),
                "finish": choice.get("finish_reason"), "content": choice["message"]["content"]}
    except (ValueError, requests.RequestException, LookupError) as e:
        return {"error": type(e).__name__}


def exchange(proc, command, folder, log, key, replay):
    """One generation or edit, including any real compiler diagnostics and retries."""
    while True:
        proc.stdin.write(json.dumps(command, ensure_ascii=False) + "\n")
        proc.stdin.flush()
        event = json.loads(proc.stdout.readline())
        if "error" in event:
            raise ValueError(event["error"])
        if "geometry" in event:
            return event["geometry"]
        stage, body = event["stage"], event["body"]
        start = time.monotonic()
        if replay is not None:
            if len(log) >= len(replay) or replay[len(log)]["stage"] != stage:
                raise ValueError("Replay diverged from the recorded requests")
            reply = replay[len(log)]["reply"]
        else:
            reply = answer(body, stage, key)
        rec = {"stage": stage, "repair": event["repair"], "reply": reply,
               "seconds": round(time.monotonic() - start, 2)}
        if event["repair"]:
            rec["reason"] = body["messages"][-1]["content"]
        log.append(rec)
        write(folder / ("call-%02d.json" % len(log)), rec)
        print(folder.name, stage, rec["seconds"], reply.get("error", reply.get("finish")), flush=True)
        command = reply if "error" in reply else {"choices": [{"message": {"content": reply["content"]}}]}


def run(case, folder, args, key):
    folder.mkdir()
    calls = []
    replay = None
    if args.replay:
        replay = [read(p) for p in sorted((args.replay / folder.name).glob("call-*.json"))]
    summary = dict(id=folder.name, case=case, calls=calls, attempts=[], status="error")
    start = time.monotonic()
    cp = args.classpath.read_text(encoding="utf-8-sig").strip()
    java = Path(os.environ["JAVA_HOME"]) / "bin" / "java" if "JAVA_HOME" in os.environ else "java"
    jvm_args = folder / "runtime.args"
    jvm_args.write_text('-cp\n"' + cp.replace("\\", "/") + '"\n', encoding="utf-8")
    env = {k: v for k, v in os.environ.items() if k not in ("DEEPSEEK_API_KEY", "LENSSTAGE_VISION_KEY")}
    proc = subprocess.Popen([str(java), "-Dfile.encoding=UTF-8", "@"+str(jvm_args), "com.lensstage.app.MeshBench"],
                            stdin=subprocess.PIPE, stdout=subprocess.PIPE, encoding="utf-8", env=env)
    try:
        prompt = case["prompt"]
        command = {"prompt": prompt}
        pending_edit = case.get("edit")
        steps = ["base"] + (["revision"] if pending_edit else []) + ["correction"]
        for step in steps:
            scene = exchange(proc, command, folder, calls, key, replay)
            dest = folder / step
            dest.mkdir()
            write(dest / "scene.json", scene)
            (dest / "model.dsl").write_text(scene["heroCode"], encoding="utf-8")
            width = scene["heroSize"][0]
            issues = []
            if not scene["inBounds"]:
                issues.append("超出舞台")
            if scene["actors"] != case["actors"]:
                issues.append("人数不符")
            if "width" in case and abs(width / case["width"] - 1) > .15:
                issues.append("宽度误差超过 15%")
            candidate = dict(step=step, issues=issues, size=scene["heroSize"], actors=scene["actors"],
                             vertices=sum(len(p["positions"]) // 3 for p in scene["parts"]),
                             triangles=sum(len(p["indices"]) // 3 for p in scene["parts"]))
            summary["attempts"].append(candidate)
            review = review_scene(scene, dest, width=args.width, vision=args.vision)
            candidate["review"] = review
            if pending_edit:
                prompt += "\n修改要求：" + pending_edit
                command = dict(edit=pending_edit, prompt=prompt)
                pending_edit = None
                continue
            if (args.correct and step != "correction" and review["status"] == "reviewed"
                    and review["score"] < 80 and review["repair_instruction"]):
                command = dict(edit=review["repair_instruction"], prompt=prompt)
                continue
            break
        summary["status"] = "flagged" if issues or review["status"] == "error" else "compiled"
    except (ValueError, RuntimeError, KeyError, OSError) as e:
        summary["error"] = str(e)[:400]
    finally:
        if proc.poll() is None:
            try:
                proc.stdin.write("{}\n")
                proc.stdin.close()
                proc.wait(timeout=5)
            except (OSError, subprocess.TimeoutExpired):
                # Windows may report EINVAL when the compiler has already closed its pipe.
                if proc.poll() is None:
                    proc.kill()
                    proc.wait()
        proc.stdout.close()
        summary["elapsed"] = round(time.monotonic()-start, 2)
        write(folder / "result.json", summary)
        print(folder.name, summary["status"], summary.get("error", ""), flush=True)
    return summary


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--classpath", type=Path, required=True)
    p.add_argument("--out", type=Path, required=True)
    p.add_argument("--cases", default="columns,duel,bike", help="comma-separated IDs or all")
    p.add_argument("--repeat", type=int, choices=range(1, 4), default=1)
    p.add_argument("--jobs", type=int, choices=range(1, 7), default=1)
    p.add_argument("--width", type=int, default=640)
    source = p.add_mutually_exclusive_group(required=True)
    source.add_argument("--live", action="store_true")
    source.add_argument("--replay", type=Path)
    p.add_argument("--vision", action="store_true")
    p.add_argument("--correct", action="store_true")
    args = p.parse_args()
    if args.vision and not args.live or args.correct and not args.vision:
        p.error("Vision requires --live, corrections require --vision")
    if not 128 <= args.width <= 1920:
        p.error("--width must be between 128 and 1920")
    key = credential() if args.live else None
    if args.vision:
        os.environ.update(LENSSTAGE_VISION_URL=URL, LENSSTAGE_VISION_MODEL="deepseek-flash", LENSSTAGE_VISION_KEY=key)
    cases = {c["id"]: c for c in read(ROOT / "tools/mesh_cases.json")}
    ids = list(cases) if args.cases == "all" else args.cases.split(",")
    if not set(ids) <= set(cases) or len(ids) != len(set(ids)):
        p.error("Unknown or duplicate case")
    args.out.mkdir(parents=True, exist_ok=False)
    stop = threading.Event()
    def worker(job):
        if stop.is_set():
            return None
        name, i = job
        row = run(cases[name], args.out / f"{name}-{i}", args, key)
        if args.live and any(c["reply"].get("error") in ("HTTP 401", "HTTP 402", "HTTP 403", "HTTP 429") for c in row["calls"]):
            stop.set()
        return row
    jobs = [(name, i) for i in range(1, args.repeat + 1) for name in ids]
    with concurrent.futures.ThreadPoolExecutor(max_workers=args.jobs) as pool:
        rows = [r for r in pool.map(worker, jobs) if r is not None]
    write(args.out / "results.json", rows)
    if stop.is_set():
        raise SystemExit("Provider rejected the request, stopped batch")


if __name__ == "__main__":
    main()
