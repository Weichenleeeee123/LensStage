"""LensStage CPU mesh review. Requires NumPy and Pillow.

python -B tools/mesh_review.py scene.json --out preview
Input: prompt, camera (position, yaw/pitch/roll in degrees, focal in mm),
parts (world-space flat positions, triangle indices, RGB 0..1, role).
"""
import argparse
import json
from pathlib import Path

import numpy as np
from PIL import Image, ImageDraw, ImageFont


VIEWS = ("front", "side", "top", "camera")
NEAR = .05


def _geometry(parts):
    triangles, colors, roles = [], [], []
    for part in parts:
        points = np.asarray(part["positions"], dtype=float).reshape(-1, 3)
        faces = np.asarray(part["indices"]).reshape(-1, 3)
        color = np.asarray(part["color"], dtype=float)
        if not len(faces):
            continue
        if faces.dtype.kind not in "iu" or faces.min() < 0 or faces.max() >= len(points):
            raise ValueError("Invalid triangle indices")
        if not np.isfinite(points).all() or color.shape != (3,) or not ((0 <= color) & (color <= 1)).all():
            raise ValueError("Invalid position or color")
        triangles.append(points[faces])
        colors.append(np.broadcast_to(color, (len(faces), 3)))
        roles.extend([part["role"]] * len(faces))
    if not triangles:
        raise ValueError("No triangles")
    vertices = np.concatenate(triangles)
    normals = np.cross(vertices[:, 1] - vertices[:, 0], vertices[:, 2] - vertices[:, 0])
    lengths = np.linalg.norm(normals, axis=1)
    keep = lengths > 1e-12
    if not keep.any():
        raise ValueError("No non-degenerate triangles")
    return (vertices[keep], normals[keep] / lengths[keep, None],
            np.concatenate(colors)[keep], np.asarray(roles)[keep])


def _camera_matrix(camera):
    yaw, pitch, roll = np.radians([camera[k] for k in ("yaw", "pitch", "roll")])
    sy, sx, sz = np.sin([yaw, pitch, roll])
    cy, cx, cz = np.cos([yaw, pitch, roll])
    return (np.array([[cy, 0, sy], [0, 1, 0], [-sy, 0, cy]]) @
            np.array([[1, 0, 0], [0, cx, -sx], [0, sx, cx]]) @
            np.array([[cz, -sz, 0], [sz, cz, 0], [0, 0, 1]]))


def _clip(points):
    """Clip against the near plane before projection, preserving source face IDs."""
    inside = points[:, :, 2] >= NEAR
    counts = inside.sum(axis=1)
    ids = np.flatnonzero(counts == 3)
    fragments, parents = [points[ids]], [ids]
    for count in (1, 2):
        ids = np.flatnonzero(counts == count)
        if not len(ids):
            continue
        # Rotate to put the lone vertex on one side of the plane first.
        first = np.argmax(inside[ids] == (count == 1), axis=1)
        a, b, c = (points[ids, (first + i) % 3] for i in range(3))
        def cut(v):
            return a + (v - a) * ((NEAR - a[:, 2:]) / (v[:, 2:] - a[:, 2:]))
        ab, ac = cut(b), cut(c)
        fragments.append(np.stack([a if count == 1 else b, ab, ac], axis=1))
        parents.append(ids)
        if count == 2:
            fragments.append(np.stack([b, ac, c], axis=1))
            parents.append(ids)
    return np.concatenate(fragments), np.concatenate(parents)


def _orthographic(points, basis, width, height):
    projected = points @ basis
    lo, hi = projected.min(axis=(0, 1)), projected.max(axis=(0, 1))
    scale = .91 / max((hi[0] - lo[0]) / width, (hi[1] - lo[1]) / height, 1e-10)
    offset = np.array([width, height]) / 2 - (lo[:2] + hi[:2]) * [.5 * scale, -.5 * scale]
    projected[:, :, :2] = projected[:, :, :2] * [scale, -scale] + offset
    return projected, scale, offset


def _raster(points, ids, width, height):
    """Interpolate camera-space Z or reciprocal depth. Larger values win in both cases."""
    z = np.full(width * height, -np.inf)
    owner = np.full(width * height, -1, dtype=int)
    start = np.maximum(np.floor(points[:, :, :2].min(axis=1)), 0).astype(int)
    stop = np.minimum(np.ceil(points[:, :, :2].max(axis=1)), [width, height]).astype(int)
    span = np.maximum(0, stop - start)
    area = span[:, 0] * span[:, 1]
    a = points[:, 0]
    b, c = points[:, 1] - a, points[:, 2] - a
    det = b[:, 0] * c[:, 1] - b[:, 1] * c[:, 0]
    order = np.flatnonzero((area > 0) & (np.abs(det) > 1e-9))
    # Pack triangle bounding boxes into bounded chunks, including screen-sized faces.
    ends = np.cumsum(area[order])
    samples = ends[-1] if len(ends) else 0
    for begin in range(0, samples, 180000):
        sample = np.arange(begin, min(samples, begin + 180000))
        group = np.searchsorted(ends, sample, side="right")
        face = order[group]
        local = sample - ends[group] + area[face]
        x = start[face, 0] + local % span[face, 0]
        y = start[face, 1] + local // span[face, 0]
        dx, dy = x + .5 - a[face, 0], y + .5 - a[face, 1]
        u = (dx * c[face, 1] - dy * c[face, 0]) / det[face]
        v = (dy * b[face, 0] - dx * b[face, 1]) / det[face]
        hit = (u >= -1e-8) & (v >= -1e-8) & (u + v <= 1.00000001)
        depths = (a[face, 2] + u * b[face, 2] + v * c[face, 2])[hit]
        pixels = (y * width + x)[hit]
        np.maximum.at(z, pixels, depths)
        win = depths == z[pixels]
        owner[pixels[win]] = ids[face[hit][win]]
    return z.reshape(height, width), owner.reshape(height, width)


def _light_map(points, width):
    light = np.array([-.54, 1., .48])
    light /= np.linalg.norm(light)
    right = np.cross([0, 1, 0], light)
    right /= np.linalg.norm(right)
    basis = np.column_stack((right, np.cross(light, right), light))
    size = min(1024, width)
    projected, scale, offset = _orthographic(points, basis, size, size)
    depth, _ = _raster(projected, np.arange(len(points)), size, size)
    return basis, scale, offset, depth


def _view(name, mesh, camera, shadow, width, height):
    points, normals, colors, roles = mesh
    if name == "camera":
        basis = _camera_matrix(camera)
        origin = np.asarray(camera["position"], dtype=float)
        scale = float(camera["focal"]) * width / 36.
        if origin.shape != (3,) or not np.isfinite(origin).all() or not np.isfinite(basis).all() or not 0 < scale < np.inf:
            raise ValueError("Invalid camera")
        projected, ids = _clip((points - origin) @ basis * [1, 1, -1])
        offset = np.array([width, height]) / 2
        projected[:, :, 2] = 1 / projected[:, :, 2]
        projected[:, :, :2] = projected[:, :, :2] * [scale, -scale] * projected[:, :, 2:] + offset
    else:
        basis = {
            "front": np.eye(3),
            "side": np.array([[0, 0, 1], [0, 1, 0], [-1, 0, 0]]),
            "top": np.array([[1, 0, 0], [0, 0, 1], [0, -1, 0]]),
        }[name]
        projected, scale, offset = _orthographic(points, basis, width, height)
        ids = np.arange(len(points))
    depth, owner = _raster(projected, ids, width, height)
    y, x = np.nonzero(owner >= 0)
    face = owner[y, x]
    xy = (np.column_stack((x, y)) + .5 - offset) / [scale, -scale]
    z = depth[y, x]
    if name == "camera":
        world = np.column_stack((xy, -np.ones(len(face)))) @ basis.T / z[:, None] + origin
    else:
        world = np.column_stack((xy, z)) @ basis.T

    light, pixel_scale, shift, zmap = shadow
    pos = world @ light
    sx, sy = (pos[:, :2] * [pixel_scale, -pixel_scale] + shift).astype(int).T
    visibility = np.zeros(len(face))
    for dx, dy in ((0, 0), (1, 0), (0, 1), (-1, 0), (0, -1)):
        blocker = zmap[(sy + dy).clip(0, len(zmap) - 1), (sx + dx).clip(0, len(zmap) - 1)]
        visibility += .2 * (pos[:, 2] + 2.2 / pixel_scale >= blocker)
    normal = normals[face]
    toward = origin - world if name == "camera" else basis[:, 2]
    normal[(normal * toward).sum(axis=1) < 0] *= -1
    diffuse = np.maximum(0, normal @ light[:, 2])
    gain = .39 + .09 * normal[:, 1] + .67 * diffuse * visibility
    rgb = np.broadcast_to([34, 39, 48], (height, width, 3)).astype(np.uint8)
    rgb[y, x] = (255 * np.sqrt((colors[face] * gain[:, None]).clip(0, 1))).astype(np.uint8)
    counts = np.bincount(face, minlength=len(points))
    coverage = {str(role): round(float(np.sum(counts[roles == role]) / owner.size), 6)
                for role in np.unique(roles)}
    return Image.fromarray(rgb), {"coverage": round(len(face) / owner.size, 6), "by_role": coverage}


def render_views(scene, out_dir, width=768):
    """Write four 16:9 PNGs and a labelled sheet. No network access."""
    if not 128 <= width <= 1920:
        raise ValueError("Choose a width between 128 and 1920")
    out = Path(out_dir)
    out.mkdir(parents=True, exist_ok=True)
    mesh = _geometry(scene["parts"])
    height = round(width * 9 / 16)
    light = _light_map(mesh[0], width)
    bar = max(22, width // 22)
    sheet = Image.new("RGB", (width * 2, (height + bar) * 2), "#13171e")
    draw = ImageDraw.Draw(sheet)
    font = ImageFont.load_default(size=bar // 2)
    views = {}
    labels = ("FRONT  +Z", "SIDE  +X", "TOP  +Y", f"CAMERA  {scene['camera']['focal']} mm")
    for i, name in enumerate(VIEWS):
        image, info = _view(name, mesh, scene["camera"], light, width, height)
        image.save(out / f"{name}.png")
        views[name] = {"file": f"{name}.png", **info}
        x, y = width * (i % 2), (height + bar) * (i // 2)
        draw.text((x + 9, y + bar // 5), labels[i], font=font, fill="#eceff3")
        sheet.paste(image, (x, y + bar))
    sheet.save(out / "sheet.png")
    return views
