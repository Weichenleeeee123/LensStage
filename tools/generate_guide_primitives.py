"""Mesh equivalents of the SDK's unit box, Y-axis cylinder/cone, and sphere for EGL."""
from pathlib import Path
import math
import trimesh as tm

out = Path(__file__).resolve().parents[1] / "app/src/main/assets/geometry"
out.mkdir(parents=True, exist_ok=True)
box = tm.creation.box()
box.unmerge_vertices()
cone = tm.creation.cone(radius=.5,height=1,sections=48)
cone.apply_translation([0,0,-.5])
for name, mesh in dict(box=box, sphere=tm.creation.icosphere(subdivisions=3,radius=.5),
                       cylinder=tm.creation.cylinder(radius=.5,height=1,sections=48), cone=cone).items():
    if name in ("cone","cylinder"):
        mesh.apply_transform(tm.transformations.rotation_matrix(-math.pi/2,[1,0,0]))
    (out/(name+".glb")).write_bytes(tm.exchange.gltf.export_glb(tm.Scene(mesh), include_normals=True))
