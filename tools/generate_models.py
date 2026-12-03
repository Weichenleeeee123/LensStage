"""Regenerate the rigid LensStage white maquettes (metres, +Y up, +Z front)."""
from pathlib import Path
import math

import numpy as np
import trimesh as tm

OUT = Path(__file__).resolve().parents[1] / "app/src/main/assets/models"
CLAY = tm.visual.material.PBRMaterial(name="Porcelain", baseColorFactor=[221, 218, 208, 255],
                                     metallicFactor=0.0, roughnessFactor=0.78)


def box(center, size):
    mesh = tm.creation.box(extents=size)
    mesh.unmerge_vertices()
    mesh.apply_translation(center)
    return mesh


def oval(center, radii):
    mesh = tm.creation.icosphere(subdivisions=2)
    mesh.apply_scale(radii)
    mesh.apply_translation(center)
    return mesh


def bone(a, b, radius, width=1):
    a, b = np.array(a), np.array(b)
    mesh = oval((0, 0, 0), (radius * width, radius, np.linalg.norm(b - a) / 2 + radius * .55))
    mesh.apply_transform(tm.geometry.align_vectors([0, 0, 1], b - a))
    mesh.apply_translation((a + b) / 2)
    return mesh


def cylinder(a, b, radius):
    return tm.creation.cylinder(radius=radius, segment=[a, b], sections=24)


def chair():
    return [box((0, .49, -.03), (.49, .08, .47)),
            box((0, .78, -.23), (.49, .54, .065))] + [
                box((x, .24, z), (.045, .48, .045))
                for x in [-.19, .19] for z in [-.18, .16]]


# Hip, shoulder, face direction, left/right elbows, hands, knees, ankles.
POSES = {
    "standoff": ((0,.95,0),(0,1.44,.02),0, [(-.31,1.18,.04),(.32,1.19,.08)], [(-.28,.99,.16),(.23,1.02,.24)], [(-.19,.53,.08),(.18,.56,-.08)], [(-.25,.10,.07),(.23,.10,-.18)]),
    "glance": ((0,.97,0),(-.04,1.45,.02),63,[(-.33,1.28,-.09),(.24,1.20,.14)],[(-.48,1.12,-.16),(.08,1.13,.32)],[(-.13,.54,-.1),(.17,.55,.13)],[(-.18,.10,-.21),(.15,.10,.25)]),
    "reach": ((0,.96,0),(.08,1.43,.09),-15,[(-.33,1.22,-.06),(.40,1.69,.18)],[(-.42,1.03,-.15),(.49,1.93,.31)],[(-.18,.52,-.09),(.19,.53,.12)],[(-.25,.10,-.16),(.24,.10,.23)]),
    "sprint": ((0,.89,0),(0,1.29,.29),0,[(-.30,1.14,.50),(.29,1.10,-.03)],[(-.27,1.36,.61),(.21,.99,-.24)],[(-.13,.80,.45),(.14,.50,-.22)],[(-.14,.43,.60),(.14,.10,-.53)]),
    "stoop": ((0,.81,0),(0,.96,.47),0,[(-.28,.75,.62),(.27,.76,.40)],[(-.24,.45,.64),(.24,.64,.23)],[(-.14,.44,.19),(.15,.46,.22)],[(-.19,.10,-.06),(.20,.10,.08)]),
    "seated": ((0,.62,-.06),(0,1.10,-.11),-18,[(-.28,.88,.06),(.27,.88,.07)],[(-.15,.71,.24),(.12,.70,.26)],[(-.14,.54,.35),(.14,.53,.37)],[(-.16,.10,.35),(.18,.10,.41)]),
    "kneel": ((0,.49,-.03),(0,.96,-.09),12,[(-.30,.82,.10),(.31,.86,.08)],[(-.29,.97,.29),(.30,1.06,.25)],[(-.14,.13,.24),(.14,.13,.22)],[(-.15,.10,-.27),(.14,.10,-.30)]),
}


def actor(pose):
    hip, shoulder, yaw, elbows, hands, knees, feet = POSES[pose]
    hip, shoulder = np.array(hip), np.array(shoulder)
    spine = (shoulder - hip) / np.linalg.norm(shoulder - hip)
    head = shoulder + spine * .208
    forward = np.array([math.sin(math.radians(yaw)), .22 if pose == "kneel" else 0, math.cos(math.radians(yaw))])
    parts = [oval(hip, (.155,.15,.12)), bone(hip + spine*.07, shoulder-spine*.08,.137,1.38),
             bone(shoulder-spine*.05,head,.067), oval(head,(.109,.144,.115)),
             oval(head+forward*.082-spine*.028,(.077,.083,.061))]
    for i, sign in enumerate([-1, 1]):
        arm = shoulder + [sign*.162, -.045, 0]
        thigh = hip + [sign*.095, -.025, 0]
        parts += [oval(arm,(.085,.087,.085)), bone(arm,elbows[i],.064),
                  bone(elbows[i],hands[i],.051), oval(hands[i],(.05,.070,.049)),
                  bone(thigh,knees[i],.093), bone(knees[i],feet[i],.069),
                  oval(np.array(feet[i])+[0,-.032,.061],(.077,.060,.133))]
    if pose == "seated":
        parts += chair()
    return parts


def architecture():
    arch = [box((x,.82,0),(.25,1.64,.38)) for x in [-.925,.925]]
    # Wedge blocks share radial faces along the arch.
    for i in range(15):
        a, b = [math.pi * j / 15 for j in (i,i+1)]
        points = [[r*math.cos(t),1.64+r*math.sin(t),z] for r in [.80,1.05] for t in [a,b] for z in [-.19,.19]]
        block = tm.convex.convex_hull(points)
        block.unmerge_vertices()
        arch.append(block)
    blinds = [box((x,1.13,0),(.1,2.26,.17)) for x in [-1.12,1.12]]
    for i in range(10):
        slat = box((0,0,0),(2.20,.09,.18))
        slat.apply_transform(tm.transformations.rotation_matrix(.35,[1,0,0]))
        slat.apply_translation([0,.16+i*.216,0])
        blinds.append(slat)
    lamp = [cylinder((0,0,0),(0,.12,0),.22), cylinder((0,.12,0),(0,2.55,0),.057),
            cylinder((0,2.55,0),(.52,2.55,0),.046), oval((.52,2.48,0),(.18,.08,.15))]
    table = [box((0,.83,0),(1.9,.12,.86))] + [
        box((x,.39,z),(.10,.78,.10)) for x in [-.79,.79] for z in [-.31,.31]]
    return dict(arch=arch, blinds=blinds, streetlamp=lamp, table=table)


def fixture(index):
    # Origin at the emitter so the ECS spotlight and the visible housing aim together.
    radius = [.13,.16,.19][index]
    return [cylinder((0,0,.055),(0,0,.32),radius), cylinder((0,0,0),(0,0,.06),radius*1.2),
            box((0,-radius-.038,.19),(radius*2+.10,.045,.07))] + [
                box((s*(radius+.028),-radius/2,.19),(.042,radius+.09,.07)) for s in [-1,1]]


def save(name, parts):
    mesh = tm.util.concatenate(parts)
    mesh.visual = tm.visual.TextureVisuals(material=CLAY)
    data = tm.exchange.gltf.export_glb(tm.Scene(mesh), include_normals=True)
    assert len(data) < 2_000_000
    (OUT / (name + ".glb")).write_bytes(data)


if __name__ == "__main__":
    OUT.mkdir(parents=True, exist_ok=True)
    for name in POSES:
        save(name, actor(name))
    pair = []
    for sign in [-1,1]:
        figure = tm.util.concatenate(actor("standoff"))
        figure.apply_transform(tm.transformations.rotation_matrix(sign*math.pi/2,[0,1,0]))
        figure.apply_translation([sign*.18,0,0])
        pair.append(figure)
    save("back_to_back", pair)
    for name, parts in architecture().items():
        save(name, parts)
    for i, name in enumerate(["amber","cyan","soft"]):
        save(name, fixture(i))
