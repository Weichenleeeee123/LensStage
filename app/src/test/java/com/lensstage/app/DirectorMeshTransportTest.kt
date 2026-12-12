package com.lensstage.app

import com.lensstage.app.ai.*
import com.lensstage.app.domain.*
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DirectorMeshTransportTest {
    @Test fun repairOnlyTheMissingDelimiterBetweenBriefAndPosition() {
        val client = SceneBlueprintClient()
        val result = client.parsePlan("""{"hero":{"brief":"三跨连拱。"position":[0,0,-2]}}""")
        val hero = result.getJSONObject("hero")
        assertEquals("三跨连拱。", hero.getString("brief"))
        assertEquals(-2, hero.getJSONArray("position").getInt(2))
        assertThrows(org.json.JSONException::class.java) {
            client.parsePlan("""{"hero":{"brief":"坏数据"position":[0]}}""")
        }
        assertThrows(org.json.JSONException::class.java) {
            client.parsePlan("""{"hero":{"brief":"未结束""")
        }
    }

    @Test fun openStageUsesFullBudgetWithoutImposingBuildingsOrActors() = runBlocking {
        val brief = "空旷的地面只有一对跨度八米的声学反射板"
        val code = """mirror("x") {
            translate(3.75,0,0) {
                stack {
                    material(.3,.32,.34); box(.5,.15,2.4)
                    material(.76,.75,.71); box(.20,2.8,2.0)
                }
            }
        }"""
        var calls = 0
        val mock = object : AiTransport by ArkTransport {
            override suspend fun post(settings: AiSettings, route: String, body: JSONObject): JSONObject {
                val prompt = body.getJSONArray("messages").getJSONObject(0).getString("content")
                val reply = when (++calls) {
                    1 -> {
                        assertTrue(prompt.contains("open"))
                        // Planner underestimated the depth. The real assembly still fits the open stage.
                        """{"stage_shell":{"type":"open"},"hero":{"title":"反射板","brief":"$brief","max_width":9,"max_depth":1}}"""
                    }
                    2 -> {
                        assertTrue(prompt.contains("没有预制建筑"))
                        assertTrue(prompt.contains("${CodeCadEngine.MAX_VERTICES} 顶点"))
                        code
                    }
                    else -> error("Unexpected repair attempt")
                }
                return JSONObject().put("choices", JSONArray().put(
                    JSONObject().put("message", JSONObject().put("content", reply))))
            }
        }
        val scene = SceneBlueprintClient(mock).build(AiSettings(key = "mock"), brief, null, Style.NEON)
        assertEquals(2, calls)
        val hero = scene.props.single { it.lamp == null }
        assertEquals(BuildRole.HERO, hero.buildRole)
        assertEquals(code, (hero.model as Model.CodeMesh).code)
        val bounds = propBounds(hero)
        assertEquals(8f, bounds.max.x - bounds.min.x, .001f)
        assertTrue(insideStageDeck(hero))
        assertEquals(3, scene.props.count { it.lamp != null })
    }

    @Test fun missingCustomMeshNeverSilentlyBecomesAPreset() = runBlocking {
        val failure = runCatching {
            CodeCadClient().generate(AiSettings(), "自定义反射板", requireGenerated = true)
        }.exceptionOrNull()
        assertTrue(failure is CustomMeshUnavailable)
    }

    @Test fun emptyGalleryBuildsAndRefinesACustomTurntableWithAimedLights() = runBlocking {
        val script = "空展厅，只有一台巨型黑胶唱机，不要演员或路灯"
        val brief = "宽 2 米的黑胶唱机，深色机箱、银色转盘和唱片中央的红色圆标"
        val plan = """{
            "stage_shell":{"type":"interior","palette":"warm","options":{"arches":false}},
            "hero":{"title":"黑胶唱机","brief":"$brief","max_width":2.5,"max_depth":2.1,"yaw":10},
            "props":[],
            "lights":[
                {"asset":"AMBER","position":[-3,4,5]},
                {"asset":"CYAN","position":[2,3,-3],"target":[0,0.5,-1]},
                {"asset":"SOFT","position":[0,5,2],"rotation":[-44,15,3],"target":[1,1,1]}
            ],
            "camera_preset":{"position":[1,2,5],"focal":50}
        }"""
        val code = """
            let r = .64
            stack(overlap=.01) {
              material(.24,.21,.19); box(2,.5,1.5)
              material(.74,.72,.69); cylinder(r,.12)
              material(.09,.09,.09); cylinder(r*.95,.04)
              material(.88,.17,.12); cylinder(.15,.03)
            }
        """.trimIndent()
        val edit = "只将圆标半径改成 0.20 米"
        val revised = code.replace("cylinder(.15,", "cylinder(.20,")
        var calls = 0
        val mock = object : AiTransport {
            override suspend fun post(settings: AiSettings, route: String, body: JSONObject): JSONObject {
                assertEquals("chat/completions", route)
                val messages = body.getJSONArray("messages")
                val system = messages.getJSONObject(0).getString("content")
                val user = messages.getJSONObject(1).getString("content")
                val reply = when (++calls) {
                    1 -> {
                        assertEquals(script, user)
                        assertFalse(system.contains("古亭"))
                        plan
                    }
                    2 -> {
                        assertEquals(brief, user)
                        assertTrue(system.contains("50mm"))
                        assertTrue(system.contains("10.0°"))
                        assertTrue(system.contains("2.44"))
                        val shell = StageShells.build(StageShellSpec(StageShellType.INTERIOR, StagePalette.WARM, arches = false))
                        assertTrue(system.contains("${CodeCadEngine.MAX_VERTICES - shell.report.vertexCount} 顶点"))
                        assertTrue(system.contains("${CodeCadEngine.MAX_TRIANGLES - shell.report.triangleCount} 三角面"))
                        code
                    }
                    3 -> {
                        val scene = JSONObject(user).getJSONObject("scene")
                        val hero = scene.getJSONArray("props").getJSONObject(1)
                        assertEquals(scene.getInt("hero_id"), hero.getInt("id"))
                        assertTrue(hero.getJSONArray("world_size").getDouble(0) in 2.0..2.5)
                        """{"action":"patch","refine_hero":"$edit"}"""
                    }
                    4 -> {
                        assertTrue(user.contains(code) && user.contains(edit))
                        revised
                    }
                    else -> error("Unexpected request")
                }
                return JSONObject().put("choices", JSONArray().put(
                    JSONObject().put("message", JSONObject().put("content", reply))
                ))
            }
            override suspend fun get(settings: AiSettings, route: String): JSONObject = error("Unexpected get")
            override suspend fun download(url: String): ByteArray = error("Unexpected download")
            override suspend fun edit(settings: AiSettings, prompt: String, guide: ByteArray, cast: ByteArray): JSONObject =
                error("Unexpected image edit")
        }
        val config = AiSettings(key = "mock")
        val client = SceneBlueprintClient(mock)
        val result = client.build(config, script, null, Style.SUN)
        assertEquals("在线布景", result.source)
        assertEquals(50, result.camera?.focal)
        assertEquals(2, result.props.count { it.lamp == null })
        val hero = result.props.single { it.buildRole == BuildRole.HERO }
        val mesh = hero.model as Model.CodeMesh
        assertEquals(code, mesh.code)
        assertTrue(insideStageDeck(hero))
        assertTrue(mesh.parts.all { it.indices.isNotEmpty() })
        val lights = result.props.filter { it.lamp != null }
        fun rotation(i: Int, target: V3): V3 = Camera.aimed(lights[i].position, target).let { V3(it.pitch, it.yaw) }
        assertEquals(4.5f, lights[0].position.z, .001f)
        assertEquals(rotation(0, propBounds(hero).center), lights[0].rotation)
        assertEquals(rotation(1, V3(0f, .5f, -1f)), lights[1].rotation)
        assertEquals(V3(-44f, 15f, 3f), lights[2].rotation)
        val patch = client.planPatch(config, edit, result.style, result.props) as SceneIntent.Patch
        val refined = CodeCadClient(mock).refine(config, mesh.title, mesh.code, checkNotNull(patch.value.refineHero))
        assertEquals(revised, refined.model.code)
        assertEquals(4, calls)
    }
}
