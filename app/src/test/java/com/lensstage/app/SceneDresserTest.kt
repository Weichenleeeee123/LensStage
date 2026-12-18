package com.lensstage.app

import com.lensstage.app.ai.*
import com.lensstage.app.domain.*
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SceneDresserTest {
    @Test fun wallReliefsStayWithinFrameAndUseLocalWidth() {
        val items = decodeDressingPlan("""{"nodes":[
            {"id":"a","kind":"panel","size":[0.06,0.8,1.25],"at":[-2,1,0],"wall":"left"},
            {"id":"b","copyOf":"a","at":[-2,1,0]},
            {"id":"c","copyOf":"a","at":[-2,1,2]}
        ]}""",emptySet())
        assertEquals(listOf("a","c"),items.map { it.key })
        assertTrue(items.all { it.size == V3(1.25f,.8f,.06f) && it.wall == "left" })
        val basic = CodeCadEngine.compileToModel("板","let w=1.25,h=.8,d=.06; translate(0,h/2,0){box(w,h,d)}").first
        for (kind in listOf("grid","graphic","landscape")) {
            val m = items.first().copy(pattern=kind).wallRelief(basic)
            assertTrue(kind,m.emissionBounds.size > 3)
            val b = propBounds(Prop(0,m,V3()))
            assertEquals(.06f,b.max.z-b.min.z,.001f)
            assertEquals(1.25f,b.max.x-b.min.x,.001f)
        }
    }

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

    @Test
    fun parseAndCompileDressingBatchHandlesSingleCallRepairAndWaves(): Unit = runBlocking {
        val rawBatch = """
            === lamp ===
            stack(0.02) {
              material(0.7, 0.55, 0.3) { cylinder(0.10, 0.04, 16) }
              material(0.8, 0.7, 0.4) { cylinder(0.02, 0.24, 12) }
              material(0.95, 0.9, 0.75) { frustum(0.14, 0.08, 0.14, 16) }
            }
            === bad_plant ===
            translate(0, 0.2, 0) { cylinder(0.12, 0.4) }
            translate(0, 0.95, 0) { sphere(0.18, 12) }
        """.trimIndent()
        val parsed = parseBatchedDsl(rawBatch, setOf("lamp", "bad_plant"))
        assertEquals(2, parsed.size)

        var batchCalls = 0
        val graph = decodeDirectorGraph(JSONObject("""{"beat":"室内书房","room":[8,3.5,7],"nodes":[{"id":"actor","kind":"actor","at":[0,0,0]}]}"""), Style.SUN)
        val nodes = listOf(
            DressingNode("lamp", "台灯", "mesh", V3(), V3(.28f, .4f, .28f), 0f, "铜台灯"),
            DressingNode("bad_plant", "盆栽", "mesh", V3(), V3(.35f, .7f, .35f), 0f, "绿植盆栽"),
        )
        val transport = object : AiTransport by ArkTransport {
            override suspend fun post(settings: AiSettings, route: String, body: JSONObject): JSONObject {
                batchCalls++
                val content = if (batchCalls == 1) rawBatch else {
                    val repairMsg = body.getJSONArray("messages").getJSONObject(3).getString("content")
                    assertTrue(repairMsg, "bad_plant" in repairMsg)
                    assertFalse(repairMsg, "id=lamp" in repairMsg)
                    """
                    === bad_plant ===
                    stack(0.02) {
                      material(0.55, 0.35, 0.22) { cylinder(0.12, 0.32, 14) }
                      material(0.28, 0.50, 0.26) { sphere(0.20, 12) }
                    }
                    """.trimIndent()
                }
                return JSONObject().put("choices", JSONArray().put(
                    JSONObject().put("finish_reason", "stop").put("message", JSONObject().put("content", content)),
                ))
            }
        }
        val compiled = compileDressingBatch(
            transport, AiSettings(llmKey = "sk-test", vision = "deepseek-flash"),
            graph, nodes, remainingVertices = 8000, remainingTriangles = 12000,
        )
        assertEquals(2, batchCalls)
        assertEquals(setOf("lamp", "bad_plant"), compiled.keys)

        // Ray-level sightline rejection even when baseIssues has a pre-existing failure
        val occludedPlan = JSONObject("""
            {
              "beat": "山顶凉棚",
              "room": null,
              "focus": "actor_a",
              "nodes": [
                {"id": "actor_a", "kind": "actor", "pose": "STANDOFF", "at": [-2, 0, 0]},
                {"id": "actor_b", "kind": "actor", "pose": "STANDOFF", "at": [2, 0, 0]},
                {"id": "wall_block", "kind": "block", "at": [0, 0, 0], "size": [0.4, 2.0, 0.4]}
              ],
              "relations": [
                {"kind": "visible", "subject": "actor_a", "target": "actor_b"},
                {"kind": "visible", "subject": "camera", "target": "actor_a"}
              ],
              "camera_preset": {"position": [0, 1.8, 7.0], "target": [0, 1.2, 0], "focal": 24}
            }
        """.trimIndent())
        val oGraph = decodeDirectorGraph(occludedPlan, Style.SUN)
        val oLayout = DirectorLayout(oGraph)
        val oBase = oLayout.arrangeActors(oLayout.snapshots())
        // Put wide barrier directly across camera -> actor_a ray (wider than spiral dodge), and verify ray-level rejection!
        val barrierMesh = CodeCadEngine.compileToModel("大屏风", "translate(0, 1.0, 0) { box(3.6, 2.0, 0.2) }").first
        val intruder = DressingNode("screen", "宽木屏风", "mesh", V3(-1.3f, 0f, 2.5f), V3(3.6f, 2.0f, .2f), 0f, "大屏风")
        val after = placeDressingSafely(
            oBase, oGraph, oGraph.camera, propBounds(oBase[0]).center,
            listOf(intruder), mapOf("screen" to barrierMesh), remainingVertices = 8000, remainingTriangles = 12000, maxTotalProps = 30,
        )
        assertFalse(
            "camera-ray blocker must be rejected even when actor visibility already had an issue",
            after.any { it.direction?.key == "screen" },
        )

        // Also confirm a narrow barrel placed on the ray either sidesteps out of the ray or is rejected
        val barrelMesh = CodeCadEngine.compileToModel("木桶", "translate(0, 0.9, 0) { cylinder(0.3, 1.8) }").first
        val narrow = DressingNode("barrel", "高木桶", "mesh", V3(-1.3f, 0f, 2.5f), V3(.6f, 1.8f, .6f), 0f, "高桶")
        val sidestepped = placeDressingSafely(
            oBase, oGraph, oGraph.camera, propBounds(oBase[0]).center,
            listOf(narrow), mapOf("barrel" to barrelMesh), remainingVertices = 8000, remainingTriangles = 12000, maxTotalProps = 30,
        )
        sidestepped.firstOrNull { it.direction?.key == "barrel" }?.let { placedBarrel ->
            assertFalse(
                "placed prop must sidestep clear of camera -> actor ray",
                SightProp(placedBarrel).blocks(oGraph.camera.camera.position, sightFocusPoint(oBase[0])),
            )
        }

        // Batch repair should still run when 3 items fail on the first pass, and indoor mid-air unanchored wall props are skipped.
        val tireMesh = CodeCadEngine.compileToModel("挂墙旧轮胎", "translate(0, 0.35, 0) { cylinder(0.35, 0.20, 14) }").first
        val indoorWallPlan = decodeDirectorGraph(JSONObject("""{"room":[8,3.6,7],"nodes":[{"id":"actor","kind":"actor","at":[0,0,0]}]}"""), Style.SUN)
        val indoorBase = DirectorLayout(indoorWallPlan).snapshots()
        val midAir = listOf(
            DressingNode("wall_tire", "挂墙旧轮胎", "mesh", V3(2.5f, 1.72f, 2.66f), V3(.7f, .7f, .25f), 0f, "旧轮胎"),
        )
        val afterMidAir = placeDressingSafely(
            indoorBase, indoorWallPlan, indoorWallPlan.camera, V3(0f, 1f, 0f),
            midAir, mapOf("wall_tire" to tireMesh), remainingVertices = 8000, remainingTriangles = 12000, maxTotalProps = 30,
        )
        assertFalse(afterMidAir.any { it.direction?.key == "wall_tire" })

        var repairCalls = 0
        val threeFailedRaw = """
            === a ===
            translate(0,0.2,0){box(0.4,0.4,0.4)} translate(0,1.2,0){box(0.4,0.4,0.4)}
            === b ===
            translate(0,0.2,0){box(0.4,0.4,0.4)} translate(0,1.2,0){box(0.4,0.4,0.4)}
            === c ===
            translate(0,0.2,0){box(0.4,0.4,0.4)} translate(0,1.2,0){box(0.4,0.4,0.4)}
        """.trimIndent()
        val repairTransport = object : AiTransport by ArkTransport {
            override suspend fun post(settings: AiSettings, route: String, body: JSONObject): JSONObject {
                repairCalls++
                val content = if (repairCalls == 1) threeFailedRaw else """
                    === a ===
                    translate(0,0.2,0){box(0.4,0.4,0.4)}
                    === b ===
                    translate(0,0.2,0){box(0.4,0.4,0.4)}
                    === c ===
                    translate(0,0.2,0){box(0.4,0.4,0.4)}
                """.trimIndent()
                return JSONObject().put("choices", JSONArray().put(
                    JSONObject().put("finish_reason", "stop").put("message", JSONObject().put("content", content)),
                ))
            }
        }
        val threeRepaired = compileDressingBatch(
            repairTransport, AiSettings(llmKey = "sk-test", vision = "deepseek-flash"),
            indoorWallPlan,
            listOf(
                DressingNode("a", "物A", "mesh", V3(), V3(.4f, .4f, .4f), 0f, "A"),
                DressingNode("b", "物B", "mesh", V3(), V3(.4f, .4f, .4f), 0f, "B"),
                DressingNode("c", "物C", "mesh", V3(), V3(.4f, .4f, .4f), 0f, "C"),
            ),
            remainingVertices = 8000, remainingTriangles = 12000,
        )
        assertEquals(2, repairCalls)
        assertEquals(setOf("a", "b", "c"), threeRepaired.keys)

        // Pass-2 oversized generated mesh (2.3m tire stack planned as 0.7m) must be scaled within 1.45x planned size.
        val tallTireStack = CodeCadEngine.compileToModel("旧轮胎堆", "translate(0, 1.15, 0) { cylinder(0.35, 2.30, 14) }").first
        val scaledDressing = placeDressingSafely(
            indoorBase, indoorWallPlan, indoorWallPlan.camera, V3(0f, 1f, 0f),
            listOf(DressingNode("tires", "旧轮胎堆", "mesh", V3(2.4f, 0f, 1.2f), V3(.7f, .7f, .7f), 0f, "叠放轮胎")),
            mapOf("tires" to tallTireStack), remainingVertices = 8000, remainingTriangles = 12000, maxTotalProps = 30,
        )
        val placedTires = scaledDressing.first { it.direction?.key == "tires" }
        assertTrue(propBounds(placedTires).max.y <= .7f * 1.45f + .02f)
    }

    @Test
    fun raycastTabletopLandingNearWallSnapAndTruncatedBatchChunkingWork(): Unit = runBlocking {
        // 1. Stepped counter: front tabletop y=0.86, center divider y=0.96 (at z=-0.50); prop on front counter must land at y=0.86!
        val steppedCounter = CodeCadEngine.compileToModel(
            "前台柜台",
            """
            material(0.55, 0.38, 0.25)
            translate(0, 0.43, 0) { box(2.0, 0.86, 0.8) }
            material(0.35, 0.24, 0.16)
            translate(0, 0.48, -0.05) { box(1.8, 0.96, 0.12) }
            """.trimIndent(),
        ).first
        val bellMesh = CodeCadEngine.compileToModel("服务铃", "material(0.85, 0.72, 0.3)\ntranslate(0, 0.05, 0){cylinder(0.06, 0.10)}").first
        val keyRackMesh = CodeCadEngine.compileToModel("钥匙架", "material(0.45, 0.3, 0.2)\ntranslate(0, 0.35, 0){box(0.8, 0.7, 0.08)}").first

        val counterGraph = decodeDirectorGraph(JSONObject("""
            {
              "beat": "老旅店大堂",
              "room": [10, 3.6, 8],
              "focus": "guest",
              "nodes": [
                {"id": "guest", "kind": "actor", "pose": "STANDOFF", "at": [0, 0, 1.5]},
                {"id": "counter", "kind": "block", "at": [0, 0, -0.6], "size": [2.0, 0.96, 0.8]}
              ],
              "relations": [{"kind": "visible", "subject": "camera", "target": "guest"}],
              "camera_preset": {"position": [0, 1.7, 5.8], "target": [0, 1.0, -0.5], "focal": 35}
            }
        """.trimIndent()), Style.SUN)
        val layout = DirectorLayout(counterGraph)
        val baseWithStepped = layout.snapshots().map { prop ->
            if (prop.direction?.key == "counter") prop.copy(model = steppedCounter, position = V3(0f, 0f, -0.6f))
            else prop
        }
        val dressed = placeDressingSafely(
            baseWithStepped, counterGraph, counterGraph.camera, propBounds(baseWithStepped[0]).center,
            listOf(
                // Front tabletop z = -0.35 (divider is at z = -0.65): should land on y = 0.86, NOT float at 0.96!
                DressingNode("bell", "服务铃", "mesh", V3(0.3f, 0f, -0.35f), V3(.12f, .10f, .12f), 0f, "铜铃", on = "counter"),
                // Missing wall="back", but z = -4.55 is within 0.65m of back wall (-0.75 - 4.0 = -4.75) and y=1.5 > 0.35 -> auto-snap!
                DressingNode("key_rack", "钥匙架", "mesh", V3(-1.5f, 1.5f, -4.55f), V3(.8f, .7f, .08f), 0f, "木钥匙架"),
            ),
            mapOf("bell" to bellMesh, "key_rack" to keyRackMesh),
            remainingVertices = 10_000, remainingTriangles = 15_000, maxTotalProps = 30,
        )
        val placedBell = dressed.firstOrNull { it.direction?.key == "bell" }
        assertNotNull(placedBell)
        assertEquals(.86f, propBounds(placedBell!!).min.y, .02f)

        val placedRack = dressed.firstOrNull { it.direction?.key == "key_rack" }
        assertNotNull("Indoor item near back wall should auto-snap instead of being dropped", placedRack)
        assertTrue(propBounds(placedRack!!).min.z < -4.5f)

        // 2. Chunked compileDressingBatch (6 items -> 2 batches) & finish_reason="length" clean single-item fallback (no truncated echo)
        val postMessages = mutableListOf<JSONArray>()
        val sixNodes = (1..6).map { idx ->
            DressingNode("item_$idx", "道具$idx", "mesh", V3(idx.toFloat(), 0f, 0f), V3(.4f, .5f, .4f), 0f, "道具$idx")
        }
        val chunkTransport = object : AiTransport by ArkTransport {
            override suspend fun post(settings: AiSettings, route: String, body: JSONObject): JSONObject {
                val msgs = body.getJSONArray("messages")
                synchronized(postMessages) { postMessages += msgs }
                val userPrompt = msgs.getJSONObject(msgs.length() - 1).getString("content")
                val isSingle = !userPrompt.contains("逐一生成风格统一")
                val reply = if (!isSingle && userPrompt.contains("item_4")) {
                    // Simulate length-truncated repetition loop on second chunk after emitting item_4 cleanly
                    """
                    === item_4 ===
                    material(0.5, 0.4, 0.3) { translate(0, 0.25, 0) { box(0.3, 0.5, 0.3) } }
                    === item_5 ===
                    TRUNCATED_REPETITION_JUNK
                    """.trimIndent() to "length"
                } else if (!isSingle) {
                    """
                    === item_1 ===
                    material(0.5, 0.4, 0.3) { translate(0, 0.25, 0) { box(0.3, 0.5, 0.3) } }
                    === item_2 ===
                    material(0.5, 0.4, 0.3) { translate(0, 0.25, 0) { box(0.3, 0.5, 0.3) } }
                    === item_3 ===
                    material(0.5, 0.4, 0.3) { translate(0, 0.25, 0) { box(0.3, 0.5, 0.3) } }
                    """.trimIndent() to "stop"
                } else {
                    "material(0.5, 0.4, 0.3) { translate(0, 0.25, 0) { box(0.3, 0.5, 0.3) } }" to "stop"
                }
                return JSONObject().put("choices", JSONArray().put(
                    JSONObject().put("finish_reason", reply.second).put("message", JSONObject().put("content", reply.first)),
                ))
            }
        }
        val compiledSix = compileDressingBatch(
            chunkTransport, AiSettings(llmKey = "sk-test", vision = "deepseek-chat"),
            counterGraph, sixNodes, remainingVertices = 12_000, remainingTriangles = 18_000,
        )
        assertEquals(setOf("item_1", "item_2", "item_3", "item_4", "item_5", "item_6"), compiledSix.keys)
        // Verify truncated repetition output was NEVER fed back into any follow-up conversation!
        assertTrue(postMessages.all { msgs ->
            (0 until msgs.length()).none { i -> "TRUNCATED_REPETITION_JUNK" in msgs.getJSONObject(i).getString("content") }
        })

        // 3. Outdoor mid-air prop without support slab must be dropped, and side-wall shelf width/depth swaps cleanly
        val outdoorGraph = decodeDirectorGraph(JSONObject("""
            {"beat":"早点摊", "room":null, "focus":"a", "nodes":[{"id":"a","kind":"actor","at":[0,0,0]}]}
        """), Style.SUN)
        val outdoorBase = DirectorLayout(outdoorGraph).snapshots()
        val hoverSign = DressingNode("sky_sign", "浮空价目牌", "mesh", V3(-1.5f, 1.85f, 0.35f), V3(.55f, .75f, .08f), 0f, "牌")
        val outdoorPlaced = placeDressingSafely(
            outdoorBase, outdoorGraph, outdoorGraph.camera, V3(0f, 1f, 0f),
            listOf(hoverSign), mapOf("sky_sign" to keyRackMesh), remainingVertices = 8000, remainingTriangles = 12000, maxTotalProps = 30,
        )
        assertFalse("Unsupported outdoor mid-air dressing must be rejected", outdoorPlaced.any { it.direction?.key == "sky_sign" })

        val wallShelfPlan = decodeDressingPlan("""{"nodes":[
            {"id":"left_rack","name":"钥匙格柜","kind":"shelf","wall":"left","size":[0.42,1.1,1.55],"at":[-4.7,1.5,-1.0]}
        ]}""", emptySet())
        assertEquals(V3(1.55f, 1.1f, .42f), wallShelfPlan.single().size)

        val mistFilterPlan = decodeDressingPlan("""{"nodes":[
            {"id":"river_mist","name":"河面薄雾","kind":"mesh","at":[0,0,-4],"size":[4.2,1.0,0.08]},
            {"id":"mist_trees","name":"晨雾树影","kind":"mesh","at":[-4,0,-5],"size":[1.2,3.0,1.2]},
            {"id":"steam_basket","name":"冒热气蒸笼","kind":"mesh","at":[0,0.8,0],"size":[0.4,0.3,0.4]}
        ]}""", emptySet())
        assertEquals(listOf("mist_trees", "steam_basket"), mistFilterPlan.map { it.key })
    }

    @Test
    fun canopyShelterAndTallStructuresAreRejectedAsOnSupports() {
        val stallMesh = CodeCadEngine.compileToModel(
            "早点摊棚",
            """
            mirror("x"){ mirror("z"){ translate(1.4, 1.3, 0.9){ cylinder(0.04, 0.04, 2.6, 12) } } }
            translate(0, 2.56, 0){ box(3.2, 0.08, 2.2) }
            translate(0, 0.45, -0.5){ box(2.6, 0.9, 0.6) }
            """.trimIndent(),
        ).first
        val plan = JSONObject("""
            {
              "beat": "早点摊",
              "room": null,
              "focus": "vendor",
              "nodes": [
                {"id": "vendor", "kind": "actor", "pose": "STANDOFF", "at": [0, 0, -0.6], "under": "stall"},
                {"id": "stall", "name": "早点摊棚", "kind": "mesh", "at": [0, 0, -0.6], "size": [3.2, 2.6, 2.2]},
                {"id": "counter", "name": "长条边桌", "kind": "table", "at": [2.2, 0, -0.6], "size": [1.4, 0.85, 0.6]}
              ],
              "relations": [{"kind": "under", "subject": "vendor", "target": "stall"}],
              "camera_preset": {"position": [2.5, 1.7, 5.2], "target": [0, 1.1, -0.5], "focal": 35}
            }
        """.trimIndent())
        val graph = decodeDirectorGraph(plan, Style.SUN)
        val vendorProp = stock(0, Asset.STANDOFF, V3(0f, 0f, -0.6f)).copy(direction = DirectionTag("vendor", "早点摊", emptyList()))
        val stallProp = Prop(1, stallMesh, V3(0f, 0f, -0.6f), buildRole = BuildRole.DRESSING, direction = DirectionTag("stall", "早点摊", emptyList()))
        val counterProp = Prop(2, CodeCadEngine.compileToModel("长条边桌", "translate(0,0.425,0){box(1.4,0.85,0.6)}").first, V3(2.2f, 0f, -0.6f), buildRole = BuildRole.DRESSING, direction = DirectionTag("counter", "早点摊", emptyList()))

        val prompt = buildDressingPrompt(graph, "早点摊", listOf(vendorProp, stallProp, counterProp))
        assertFalse(prompt, "台面 id=stall " in prompt)
        assertTrue(prompt, "台面 id=counter " in prompt)
        assertTrue(prompt, "严禁对带顶棚/遮盖结构（stall）" in prompt)

        val steamerMesh = CodeCadEngine.compileToModel("蒸笼", "translate(0,0.2,0){cylinder(0.22,0.22,0.4,16)}").first
        val kettleMesh = CodeCadEngine.compileToModel("水壶", "translate(0,0.15,0){cylinder(0.15,0.15,0.3,16)}").first
        val placed = placeDressingSafely(
            listOf(vendorProp, stallProp, counterProp), graph, graph.camera, V3(0f, 1.1f, -0.6f),
            listOf(
                DressingNode("rooftop_steamer", "蒸笼", "mesh", V3(0f, 0.9f, -0.6f), V3(.44f, .4f, .44f), 0f, "蒸笼", on = "stall"),
                DressingNode("counter_kettle", "水壶", "mesh", V3(2.2f, 0.85f, -0.6f), V3(.3f, .3f, .3f), 0f, "水壶", on = "counter"),
            ),
            mapOf("rooftop_steamer" to steamerMesh, "counter_kettle" to kettleMesh),
            remainingVertices = 10_000, remainingTriangles = 15_000, maxTotalProps = 20,
        )
        assertFalse("Steamer targeting canopy must be rejected", placed.any { it.direction?.key == "rooftop_steamer" })
        val placedKettle = placed.firstOrNull { it.direction?.key == "counter_kettle" }
        assertNotNull("Expected counter_kettle to land on counter", placedKettle)
        assertEquals(.85f, propBounds(placedKettle!!).min.y, .02f)
    }
}
