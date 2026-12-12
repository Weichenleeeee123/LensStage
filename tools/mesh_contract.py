"""Deterministic checks on exported props. Do not treat planned relations as verified geometry."""
import hashlib
import json
import re

import numpy as np

if __package__:
    from .mesh_review import _camera_matrix
else:
    from mesh_review import _camera_matrix


def props(scene):
    return [obj for obj in scene.get("objects", []) if obj["kind"].lower() not in ("actor", "shell", "light")]


def editable_meshes(scene):
    return [obj for obj in props(scene) if obj["kind"].lower() == "mesh" and obj.get("editable") and obj.get("code")]


def select_target(scene, case, correction=False):
    """Return a stable object id. No guess based on array order, size or a default hero."""
    if correction and (scene.get("actors") or scene.get("stocks") or
                       any(p["role"] == "SHELL" for p in scene["parts"])):
        raise ValueError("场景含其他可见对象，视觉建议未定位到唯一物件，保留原版本")
    if "objects" not in scene:
        if case.get("target") or correction and any(p["role"] != "HERO" for p in scene["parts"]):
            raise ValueError("缺少可定位的物件编号，保留原版本")
        return None  # Previous JVM: only the original single-hero suite supports this protocol.
    candidates = editable_meshes(scene)
    if correction and len(props(scene)) != 1:
        raise ValueError("多物件视觉建议未定位到唯一物件，保留原版本")
    if case.get("target"):
        candidates = [obj for obj in candidates if re.search(case["target"], obj["name"])]
    if len(candidates) != 1 or candidates[0].get("id") is None:
        raise ValueError("无法唯一确定要改的网格，保留原版本")
    return candidates[0]["id"]


def fingerprint(value):
    return hashlib.sha256(json.dumps(value, sort_keys=True, separators=(",", ":")).encode()).hexdigest()


def verify_edit(original, candidate, target_id):
    if target_id is None:
        if candidate.get("heroCode") == original.get("heroCode"):
            raise ValueError("修改未生效")
        return
    a = {obj["id"]: obj for obj in original["objects"]}
    b = {obj["id"]: obj for obj in candidate["objects"]}
    if (a.keys() != b.keys() or target_id not in a or
            len(a) != len(original["objects"]) or len(b) != len(candidate["objects"])):
        raise ValueError("修改时物件集合发生变化，保留原版本")
    if (any(a[i] != b[i] for i in a if i != target_id) or original["camera"] != candidate["camera"]
            or original.get("stocks") != candidate.get("stocks")):
        raise ValueError("修改波及其他物件或机位，保留原版本")
    for key in ("kind", "editable", "position", "rotation", "scale"):
        if a[target_id].get(key) != b[target_id].get(key):
            raise ValueError("修改改变了目标的类别或位姿，保留原版本")
    if not b[target_id].get("code") or a[target_id].get("code") == b[target_id]["code"]:
        raise ValueError("目标建模代码没有改变，保留原版本")
    def geometry(scene, target):
        parts = [p for p in scene["parts"] if (p["id"] == target_id) == target]
        if target and not any(p["indices"] and p["positions"] for p in parts):
            raise ValueError("目标网格缺失，保留原版本")
        return fingerprint(parts)
    if geometry(original, False) != geometry(candidate, False) or geometry(original, True) == geometry(candidate, True):
        raise ValueError("目标几何未变或其他物件被重建，保留原版本")


def layout_check(layout, objects, camera):
    """Use camera right and forward axes, not the order in which the planner listed objects."""
    basis = _camera_matrix(camera)
    records = []
    for obj in objects:
        lo, hi = np.array(obj["min"]), np.array(obj["max"])
        center = ((lo + hi) / 2 - camera["position"]) @ basis
        records.append((center[0], -center[2], hi[1] - lo[1], (hi - lo) @ np.abs(basis[:, 0]) / 2))
    records.sort()
    evidence = "从左至右 (横向,景深,高度)/m " + ", ".join("(%.2f,%.2f,%.2f)" % r[:3] for r in records)
    if layout in ("gap", "apart"):
        if len(records) != 2:
            return False, "物件数量不符"
        gap = records[1][0] - records[0][0] - sum(r[3] for r in records)
        return gap >= (.6 if layout == "gap" else .01), evidence + "，包围盒间距 %.2f m" % gap
    if len(records) != 3:
        return False, "物件数量不符"
    left, middle, right = records
    if layout == "ascending":
        return left[2] < middle[2] < right[2], evidence
    if layout == "middleFront":
        return middle[1] + .03 < min(left[1], right[1]), evidence
    if layout == "oneFront":
        front, back1, back2 = sorted(r[1] for r in records)
        return front + .1 < back1 and back2 - back1 < back1 - front, evidence
    raise ValueError("未知空间检查 " + layout)


def assess(scene, case, step):
    checks = list(scene.get("checks", []))

    def check(name, ok, detail=""):
        checks.append(dict(name=name, ok=None if ok is None else bool(ok), detail=detail))

    check("舞台边界", scene["inBounds"])
    check("演员人数", scene["actors"] == case["actors"], f'{scene["actors"]} / {case["actors"]}')
    if "width" in case:
        width = scene["heroSize"][0]
        check("宽度误差 ≤ 15%", abs(width / case["width"] - 1) <= .15, f'{width:.2f} / {case["width"]} m')
    objects = scene.get("objects", [])
    available = "objects" in scene
    items = [o for o in props(scene) if o.get("editable")]
    distinct = len({o["id"] for o in items})
    if available:
        check("物件编号唯一", len({o["id"] for o in objects}) == len(objects))
    for key, sign in (("editable", "="), ("minEditable", "≥")):
        if key in case:
            n = case[key]
            ok = distinct == n if key == "editable" else distinct >= n
            check(f"可独立编辑物件 {sign} {n}", ok if available else None, str(distinct) if available else "")
    if case.get("noShell"):
        check("无额外场景壳", not any(o["kind"].lower() == "shell" for o in objects) if available else None)
    if "layout" in case:
        if available and all("min" in o and "max" in o for o in items):
            check("机位下的排列", *layout_check(case["layout"], items, scene["camera"]))
        else:
            check("机位下的排列", None, "缺少物件包围盒")
    relations = scene.get("relations", [])
    for kind in case.get("relations", []):
        matching = [r for r in relations if r.get("type") == kind]
        ok = None if not matching else any(r.get("ok") is True for r in matching)
        if ok is False and any(r.get("ok") is None for r in matching):
            ok = None
        check("要求关系 " + kind, ok, f"{len(matching)} 条记录")
    for r in relations:
        if r.get("ok") is not True:
            check(f'{r["from"]} → {r["to"]} {r["type"]}', r.get("ok"), r.get("detail", ""))
    return dict(step=step, checks=checks, issues=[c["name"] for c in checks if c.get("ok") is False],
                size=scene.get("heroSize"), actors=scene["actors"], heroId=scene.get("heroId"),
                editableCount=distinct if available else None, meshCount=len(editable_meshes(scene)) if available else None,
                objects=[{k: v for k, v in o.items() if k != "code"} for o in objects],
                relations=relations, warnings=scene.get("warnings", []), preview=scene.get("preview", []),
                vertices=sum(len(p["positions"]) // 3 for p in scene["parts"]),
                triangles=sum(len(p["indices"]) // 3 for p in scene["parts"]))
