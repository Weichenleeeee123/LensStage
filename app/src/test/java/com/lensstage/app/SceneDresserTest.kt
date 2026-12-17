package com.lensstage.app

import com.lensstage.app.ai.*
import com.lensstage.app.domain.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SceneDresserTest {
    @Test
    fun decodeDressingPlanFiltersForbiddenKindsAndEnforcesLimits() {
        val raw = """
            ```json
            {
              "nodes": [
                {"id": "lead", "kind": "mesh", "at": [0,0,0]},
                {"id": "extra_actor", "kind": "actor", "at": [1,0,0]},
                {"id": "extra_door", "kind": "door", "wall": "back", "at": [0,0,-4]},
                {"id": "extra_win", "kind": "window", "wall": "back", "at": [1,1,-4]},
                {"id": "pine_1", "name": "松树", "kind": "mesh", "at": [-3,0,-3], "size": [1.2, 3.0, 1.2], "tint": [0.22, 0.36, 0.24]},
                {"id": "pine_2", "name": "侧松", "copyOf": "pine_1", "at": [3,0,-3]},
                {"id": "m2", "kind": "mesh", "at": [-2,0,-1]},
                {"id": "m3", "kind": "mesh", "at": [2,0,-1]},
                {"id": "m4", "kind": "mesh", "at": [-2,0,1]},
                {"id": "m5", "kind": "mesh", "at": [2,0,1]},
                {"id": "m6", "kind": "mesh", "at": [0,0,2]},
                {"id": "lamp", "kind": "mesh", "on": "counter", "at": [0,0,-1], "size": [0.2, 0.4, 0.2]},
                {"id": "dropped_copy", "copyOf": "m6", "at": [1,0,2]},
                {"id": "side_tbl", "name": "茶几", "kind": "table", "on": "counter", "at": [0,0,0]}
              ]
            }
            ```
        """.trimIndent()

        val nodes = decodeDressingPlan(raw, existingKeys = setOf("lead", "counter"), maxNodes = 12, maxMeshes = 5)
        val keys = nodes.map { it.key }
        assertFalse("lead" in keys)
        assertFalse("extra_actor" in keys)
        assertFalse("extra_door" in keys)
        assertFalse("extra_win" in keys)
        assertFalse("m6" in keys)
        assertFalse("dropped_copy" in keys)
        assertEquals(5, nodes.count { it.kind == "mesh" && it.copyOf == null })
        assertTrue("pine_2" in keys)
        assertEquals("pine_1", nodes.first { it.key == "pine_2" }.copyOf)
        assertEquals("counter", nodes.first { it.key == "side_tbl" }.on)
    }

    @Test
    fun placeDressingSafelyRespectsIndoorWallsTabletopsCollisionsAndSightlines() {
        val plan = JSONObject("""
            {
              "beat": "接待台前两人对视且左侧可直走",
              "room": [9, 3.5, 8],
              "focus": "guest",
              "nodes": [
                {"id": "guest", "kind": "actor", "pose": "STANDOFF", "at": [-1.8, 0, 1.0]},
                {"id": "door", "kind": "door", "wall": "back", "open_deg": 30, "at": [-1.8, 0, -4.0], "size": [1.3, 2.2, 0.2]},
                {"id": "counter", "kind": "table", "at": [1.8, 0, -0.5], "size": [1.8, 0.9, 0.8]}
              ],
              "relations": [
                {"kind": "visible", "subject": "guest", "target": "door"},
                {"kind": "path", "subject": "guest", "target": "door"}
              ],
              "camera_preset": {"position": [2.2, 1.7, 5.2], "target": [0.0, 1.1, -1.0], "focal": 35}
            }
        """.trimIndent())
        val graph = decodeDirectorGraph(plan, Style.SUN)
        val layout = DirectorLayout(graph)
        val placedActors = layout.arrangeActors(layout.snapshots())
        val solved = solveBlocking(
            placedActors, graph.relations, graph.camera, propBounds(placedActors[graph.focus]).center,
            layout.movableDressing(), graph.room, layout.movableWallTargets(),
        )

        val cupMesh = CodeCadEngine.compileToModel("桌灯", "material(0.8,0.6,0.3)\ntranslate(0,0.18,0){cylinder(0.12,0.36)}").first
        val screenMesh = CodeCadEngine.compileToModel("宽屏风", "material(0.5,0.4,0.3)\ntranslate(0,1.0,0){box(3.2,2.0,0.25)}").first
        val planterMesh = CodeCadEngine.compileToModel("盆栽", "material(0.2,0.5,0.2)\ntranslate(0,0.4,0){cylinder(0.22,0.8)}").first
        val vaseMesh = CodeCadEngine.compileToModel("边柜", "material(0.4,0.3,0.2)\ntranslate(0,0.45,0){box(0.8,0.9,0.5)}").first

        val dressing = listOf(
            // Must sit cleanly on top of "counter" (y = 0.9).
            DressingNode("lamp", "桌灯", "mesh", V3(1.8f, 0f, -0.5f), V3(.24f, .36f, .24f), 0f, "桌灯", on = "counter"),
            // Wide barrier inside guest->door corridor: cannot clear even after radial nudge, must be rejected!
            DressingNode("blocker", "堵路屏风", "mesh", V3(-1.8f, 0f, -1.5f), V3(3.2f, 2.0f, .25f), 0f, "宽屏风"),
            // Initially overlaps actor "guest" at (-1.8, 0, 1.0): must cleanly nudge aside without collision.
            DressingNode("planter", "盆栽", "mesh", V3(-1.8f, 0f, 1.0f), V3(.44f, .8f, .44f), 0f, "盆栽"),
            // Overlaps doorway on back wall initially: must slide along wall clear of door opening.
            DressingNode("sideboard", "边柜", "mesh", V3(-1.8f, 0f, -4.0f), V3(.8f, .9f, .5f), 0f, "边柜", wall = "back"),
        )
        val compiled = mapOf(
            "lamp" to cupMesh,
            "blocker" to screenMesh,
            "planter" to planterMesh,
            "sideboard" to vaseMesh,
        )

        val dressed = placeDressingSafely(
            solved.props, graph, solved.camera, propBounds(placedActors[graph.focus]).center,
            dressing, compiled, remainingVertices = 10_000, remainingTriangles = 15_000, maxTotalProps = 33,
        )
        assertTrue(dressed.any { it.direction?.key == "lamp" })
        val placedLamp = dressed.first { it.direction?.key == "lamp" }
        assertEquals(.9f, propBounds(placedLamp).min.y, .02f)

        assertFalse("Sightline/path blocker must be rejected", dressed.any { it.direction?.key == "blocker" })

        val planter = dressed.firstOrNull { it.direction?.key == "planter" }
        assertNotNull(planter)
        val guestProp = dressed.first { it.direction?.key == "guest" }
        assertFalse(propBounds(planter!!).overlaps(propBounds(guestProp), .20f))

        val sideboard = dressed.firstOrNull { it.direction?.key == "sideboard" }
        assertNotNull(sideboard)
        val doorProp = dressed.first { it.direction?.key == "door" }
        assertFalse(propBounds(sideboard!!).overlaps(propBounds(doorProp), .05f))
        assertTrue(inspectRelations(dressed, graph.relations, solved.camera, propBounds(placedActors[graph.focus]).center).all { it.isEmpty() })
    }

    @Test
    fun placeDressingSafelySupportsOutdoorGroundSlabsAndCopies() {
        val plan = JSONObject("""
            {
              "beat": "山顶凉棚外景",
              "room": null,
              "focus": "person",
              "nodes": [
                {"id": "summit", "kind": "block", "at": [0, 0, 0], "size": [12, 0.35, 10]},
                {"id": "person", "kind": "actor", "pose": "STANDOFF", "at": [0, 0.35, 1]}
              ],
              "relations": [{"kind": "visible", "subject": "camera", "target": "person"}],
              "camera_preset": {"position": [0, 1.8, 7.0], "target": [0, 1.0, 0], "focal": 24}
            }
        """.trimIndent())
        val graph = decodeDirectorGraph(plan, Style.SUN)
        val layout = DirectorLayout(graph)
        val items = layout.arrangeActors(layout.snapshots())
        val rockMesh = CodeCadEngine.compileToModel("山石", "material(0.45,0.44,0.42)\ntranslate(0,0.4,0){box(0.9,0.8,0.8)}").first

        val dressing = listOf(
            DressingNode("rock_1", "岩块一", "mesh", V3(-3.5f, 0f, -2.0f), V3(.9f, .8f, .8f), 15f, "山石"),
            DressingNode("rock_2", "岩块二", "mesh", V3(3.5f, 0f, -2.2f), V3(.9f, .8f, .8f), 45f, "山石", copyOf = "rock_1"),
            // Elevated at platform height y=0.35 but past slab edge z=-5.6: must clamp cleanly onto slab instead of hovering off cliff!
            DressingNode("cliff_bush", "崖边灌木", "mesh", V3(0f, .35f, -5.6f), V3(.9f, .8f, .8f), 0f, "灌木", copyOf = "rock_1"),
        )
        val dressed = placeDressingSafely(
            items, graph, graph.camera, propBounds(items[1]).center,
            dressing, mapOf("rock_1" to rockMesh), remainingVertices = 8000, remainingTriangles = 12000, maxTotalProps = 33,
        )
        val placedRocks = dressed.filter {
            val k = it.direction?.key.orEmpty()
            k.startsWith("rock_") || k == "cliff_bush"
        }
        assertEquals(3, placedRocks.size)
        val summitBounds = propBounds(dressed.first { it.direction?.key == "summit" })
        for (rock in placedRocks) {
            val rb = propBounds(rock)
            assertEquals(summitBounds.max.y, rb.min.y, .02f)
            assertTrue(rb.min.z >= summitBounds.min.z && rb.max.z <= summitBounds.max.z)
        }
    }
}
