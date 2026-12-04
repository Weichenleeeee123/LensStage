package com.lensstage.app

import com.lensstage.app.ai.*
import com.lensstage.app.domain.*
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class M8StageArchitectTest {
    @Test fun parameterizedShellsFitDeckAndKeepTheSlotAndApproachClear() {
        val specs = StageShellType.entries.flatMap { type ->
            StagePalette.entries.mapIndexed { index, palette ->
                StageShellSpec(
                    type, palette, corridorHeight = if (index % 2 == 0) 1.8f else 3.4f,
                    lanterns = index != 1, bridge = index != 2, streetWidth = if (index % 2 == 0) 5.5f else 8f,
                    skybridge = index != 2, neon = index != 1, steps = if (index % 2 == 0) 5 else 18,
                    railLamps = index != 1, arches = index != 2, columns = if (index % 2 == 0) 4 else 10
                )
            }
        } + StageShellType.entries.map { StageShellSpec(it, StagePalette.RAIN) }
        val corridor = Bounds3(V3(-.65f, .5f, 2f), V3(.65f, 2.45f, 5.5f))
        for (spec in specs) {
            val shell = StageShells.build(spec)
            assertTrue("$spec must be covered by the deck", insideStageDeck(shell.prop))
            assertTrue(shell.report.vertexCount in 1 until CodeCadEngine.MAX_VERTICES)
            assertTrue(shell.report.triangleCount in 1 until CodeCadEngine.MAX_TRIANGLES)
            val parts = propCollisionBounds(shell.prop)
            val slot = shell.heroSlot.bounds.let { it.copy(min = it.min + V3(y = .02f)) }
            assertFalse("$spec obstructs its hero slot", parts.any { it.overlaps(slot) })
            assertFalse("$spec obstructs its camera corridor", parts.any { it.overlaps(corridor) })
            assertEquals(-1.8f, shell.heroSlot.center.z, 1e-5f)
        }
    }

    @Test fun livePlanningAndHeroCompilationUseSeparateRequestsAndFitTheOriginalMesh() = runBlocking {
        val rawPlan = """{
          "style":"RAIN",
          "stage_shell":{"type":"courtyard","palette":"jade","options":{"bridge":true,"lanterns":true}},
          "hero":{"title":"实测超宽古亭","brief":"制作横跨12米的双层古亭",
                  "position":[-6,0,-6.5],"yaw":37,"max_width":2.8,"max_depth":3.4},
          "props":[{"asset":"STANDOFF","position":[-1.4,0,1.4]},{"asset":"GLANCE","position":[1.3,0,1.4]}],
          "camera_preset":{"position":[4.7,1.52,2.9],"target":[0,1,-1.8],"focal":24}
        }"""
        val actualCode = "stack { box(12,.35,6); pillar(.42,4); roof(8,2.9,.65) }"
        var calls = 0
        val transport = object : AiTransport {
            override suspend fun post(settings: AiSettings, route: String, body: JSONObject): JSONObject {
                assertEquals("chat/completions", route)
                val messages = body.getJSONArray("messages")
                val reply = when (++calls) {
                    1 -> {
                        assertTrue(body.has("response_format"))
                        val system = messages.getJSONObject(0).getString("content")
                        assertTrue(system.contains("stage_shell"))
                        assertFalse(system.contains("CodeCadEngine") || system.contains("stack {"))
                        rawPlan
                    }
                    2 -> {
                        assertFalse(body.has("response_format"))
                        assertEquals("制作横跨12米的双层古亭", messages.getJSONObject(1).getString("content"))
                        actualCode
                    }
                    else -> error("Unnecessary LLM request")
                }
                return JSONObject().put("choices", JSONArray().put(
                    JSONObject().put("message", JSONObject().put("content", reply))
                ))
            }

            override suspend fun get(settings: AiSettings, route: String): JSONObject = error("Unexpected get")
            override suspend fun download(url: String): ByteArray = error("Unexpected download")
            override suspend fun edit(settings: AiSettings, prompt: String, guide: ByteArray, cast: ByteArray): JSONObject =
                error("Unexpected edit")
        }
        val phases = mutableListOf<ScenePhase>()
        val result = SceneBlueprintClient(transport).build(AiSettings(key = "mock-transport"), "雨夜古亭", null, Style.RAIN) {
            phases += it
        }
        assertEquals(ScenePhase.entries.toList(), phases)
        assertEquals(2, calls)
        assertEquals("在线布景", result.source)
        val shell = result.props.single { it.buildRole == BuildRole.SHELL }
        val hero = result.props.single { it.buildRole == BuildRole.HERO }
        val mesh = hero.model as Model.CodeMesh
        assertEquals(actualCode, mesh.code)
        assertTrue(hero.scale in .1f.. .5f)
        val bounds = propBounds(hero)
        assertTrue(bounds.max.x - bounds.min.x <= 2.8f && bounds.max.z - bounds.min.z <= 3.4f)
        assertTrue(insideStageDeck(hero))
        val vertexCount = listOf(shell, hero).sumOf { (it.model as Model.CodeMesh).parts.sumOf { p -> p.positions.size / 3 } }
        val triangleCount = listOf(shell, hero).sumOf { (it.model as Model.CodeMesh).parts.sumOf { p -> p.indices.size / 3 } }
        assertTrue(vertexCount <= CodeCadEngine.MAX_VERTICES && triangleCount <= CodeCadEngine.MAX_TRIANGLES)
        assertEquals(3, result.props.count { it.lamp != null })
        assertFalse(result.camera!!.camera.position == V3(4.7f, 1.52f, 2.9f))
    }

    @Test fun cameraGuardEscapesAWallAndKeepsAimingAtTheSubject() {
        val target = V3(0f, 1.28f, -1.8f)
        val camera = Camera(V3(0f, 1.60f, 4.4f))
        val wall = CodeCadEngine.compileToModel("前景挡墙", "box(3.6,2.46,.32)").first
        val props = listOf(Prop(1, wall, V3(0f, 0f, 4.4f)))
        assertFalse(cameraSightlineClear(camera.position, target, props))
        val corrected = ensureClearCameraSightline(camera, target, props)
        assertTrue(cameraSightlineClear(corrected.position, target, props))
        assertTrue(propBounds(props[0]).distance(Bounds3(corrected.position, corrected.position)) >= .45f)
        assertEquals(Camera.aimed(corrected.position, target), corrected)
        assertTrue(abs(corrected.position.z) <= 9.5f)
    }
}
