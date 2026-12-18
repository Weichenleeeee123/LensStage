package com.lensstage.app

import com.lensstage.app.ai.AiSettings
import com.lensstage.app.ai.AiTransport
import com.lensstage.app.ai.ArkTransport
import com.lensstage.app.ai.CodeCadClient
import com.lensstage.app.ai.ScoredMeshReview
import com.lensstage.app.ai.MeshRepair
import com.lensstage.app.domain.Bounds3
import com.lensstage.app.domain.CodeCadEngine
import com.lensstage.app.domain.CodeCadException
import com.lensstage.app.domain.MeshIntegrityValidator
import com.lensstage.app.domain.Prop
import com.lensstage.app.domain.V3
import com.lensstage.app.domain.propBounds
import org.junit.Assert.assertThrows
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CodeCadClientV2Test {
    @Test fun syntaxCleanupAndExactRepairsUseOnlyTheCurrentSource(): Unit = runBlocking {
        val source = "let pts=[[0,0,0],[1,0,0]]\nrod(pts[0],pts[pts.length-2],.02)"
        var calls = 0
        val client = CodeCadClient(object : AiTransport by ArkTransport {
            override suspend fun post(settings: AiSettings, route: String, body: JSONObject): JSONObject {
                val messages = body.getJSONArray("messages")
                val reply = when (++calls) {
                    1 -> "```dsl\n$source\n```\n</answer>"
                    2 -> {
                        assertEquals(source,messages.getJSONObject(2).getString("content"))
                        val diagnostic = messages.getJSONObject(3).getString("content")
                        assertTrue(diagnostic.contains("start=V3"))
                        assertTrue(diagnostic.contains("2 | rod("))
                        JSONObject().put("find","pts.length-2").put("replace","pts.length-1").toString()
                    }
                    else -> error("Unexpected retry")
                }
                return JSONObject().put("choices",JSONArray().put(JSONObject()
                    .put("message",JSONObject().put("content",reply))))
            }
        })
        val result = client.generate(AiSettings(key="fixture"),"横杆",requireGenerated=true)
        assertEquals(2,calls)
        assertEquals(source.replace("length-2","length-1"),result.model.code)
        assertThrows(CodeCadException::class.java) {
            MeshRepair.apply(source,"""{"find":"pts","replace":"other"}""")
        }
        assertThrows(CodeCadException::class.java) {
            MeshRepair.apply(source,"""{"find":"missing","replace":"x"}""")
        }
    }

    @Test fun unchangedInvalidResponseEndsRetryLoop(): Unit = runBlocking {
        var calls = 0
        val client = CodeCadClient(object : AiTransport by ArkTransport {
            override suspend fun post(settings: AiSettings, route: String, body: JSONObject): JSONObject {
                calls++
                return JSONObject().put("choices",JSONArray().put(JSONObject()
                    .put("message",JSONObject().put("content","box(1,)"))))
            }
        })
        assertTrue(runCatching { client.generate(AiSettings(key="fixture"),"无效",requireGenerated=true) }.isFailure)
        assertEquals(2,calls)
    }

    @Test
    fun deepSeekRequestsDisableThinkingAndUse6144TokensWhileArkStaysCompatible() = runBlocking {
        val captured = mutableListOf<JSONObject>()
        val transport = object : AiTransport by ArkTransport {
            override suspend fun post(settings: AiSettings, route: String, body: JSONObject): JSONObject {
                captured += body
                return JSONObject().put(
                    "choices",
                    JSONArray().put(
                        JSONObject().put(
                            "finish_reason",
                            "stop",
                        ).put(
                            "message",
                            JSONObject().put(
                                "content",
                                """
                                let seatY = 0.45
                                translate(0, seatY, 0) { rounded_box(0.4, 0.04, 0.4, 0.01) }
                                rod([0, 0, 0], [0, seatY, 0], 0.03, 12)
                                """.trimIndent(),
                            ),
                        ),
                    ),
                )
            }
        }
        val client = CodeCadClient(transport)
        val dsSettings = AiSettings(llmKey = "sk-test", vision = "deepseek-v4-pro")
        client.generate(dsSettings, "做一把木凳", requireGenerated = true)

        val dsReq = captured.single()
        assertEquals("deepseek-v4-pro", dsReq.getString("model"))
        assertEquals(6144, dsReq.getInt("max_tokens"))
        assertEquals(0.25, dsReq.getDouble("temperature"), 1e-4)
        assertEquals("disabled", dsReq.getJSONObject("thinking").getString("type"))
        val sysPrompt = dsReq.getJSONArray("messages").getJSONObject(0).getString("content")
        assertTrue(sysPrompt.contains("wheel("))
        assertTrue(sysPrompt.contains("frustum("))
        assertTrue(sysPrompt.contains("竖直 XY 平面"))

        captured.clear()
        val arkSettings = AiSettings(key = "ark-test", vision = "doubao-pro")
        client.generate(arkSettings, "做一把木凳", requireGenerated = true)
        val arkReq = captured.single()
        assertEquals(4096, arkReq.getInt("max_tokens"))
        assertFalse(arkReq.has("thinking"))
    }

    @Test
    fun visualFeedbackRepairProducesFixedMeshAndFallsBackToNullOnFailure() = runBlocking {
        val dsSettings = AiSettings(llmKey = "sk-test", vision = "deepseek-flash")
        val review = ScoredMeshReview(46.25f, 45, 35, "缺前叉", "补全前叉与排气管")
        val okClient = CodeCadClient(object : AiTransport by ArkTransport {
            override suspend fun post(settings: AiSettings, route: String, body: JSONObject): JSONObject {
                val userMsg = body.getJSONArray("messages").getJSONObject(1).getString("content")
                assertTrue(userMsg.contains("补全前叉与排气管"))
                return JSONObject().put(
                    "choices",
                    JSONArray().put(
                        JSONObject().put("finish_reason", "stop").put(
                            "message",
                            JSONObject().put(
                                "content",
                                """
                                let r = 0.30
                                translate(-0.6, r, 0) { wheel(r, 0.1, axis="z") }
                                translate(0.6, r, 0) { wheel(r, 0.1, axis="z") }
                                rod([-0.6, r, 0], [0.6, r, 0], 0.03, 12)
                                """.trimIndent(),
                            ),
                        ),
                    ),
                )
            }
        })
        val fixed = okClient.repairWithVisualFeedback(dsSettings, "机车", "box(1,1,1)", review)
        assertNotNull(fixed)
        assertTrue(fixed!!.report.parts.isNotEmpty() && fixed.report.triangleCount > 0)

        val brokenClient = CodeCadClient(object : AiTransport by ArkTransport {
            override suspend fun post(settings: AiSettings, route: String, body: JSONObject): JSONObject {
                return JSONObject().put(
                    "choices",
                    JSONArray().put(
                        JSONObject().put("finish_reason", "stop").put(
                            "message",
                            JSONObject().put("content", "invalid_syntax("),
                        ),
                    ),
                )
            }
        })
        assertNull(brokenClient.repairWithVisualFeedback(dsSettings, "机车", "box(1,1,1)", review))
    }

    @Test
    fun scenePropPromptRestoresV21PrimitivesAndDressingModeUsesCompactBudget() = runBlocking {
        assertTrue(CodeCadClient.SCENE_PROP_PROMPT.contains("wheel("))
        assertTrue(CodeCadClient.SCENE_PROP_PROMPT.contains("dome("))
        assertTrue(CodeCadClient.SCENE_PROP_PROMPT.contains("lathe("))
        assertTrue(CodeCadClient.SCENE_PROP_PROMPT.contains("taper_rod("))

        val captured = mutableListOf<JSONObject>()
        val client = CodeCadClient(object : AiTransport by ArkTransport {
            override suspend fun post(settings: AiSettings, route: String, body: JSONObject): JSONObject {
                captured += body
                return JSONObject().put(
                    "choices",
                    JSONArray().put(
                        JSONObject().put("finish_reason", "stop")
                            .put("message", JSONObject().put("content", "box(0.5,0.6,0.5)")),
                    ),
                )
            }
        })
        client.generate(AiSettings(llmKey = "sk-test", vision = "deepseek-flash"), "盆栽", requireGenerated = true, dressing = true)
        val req = captured.single()
        assertEquals(2560, req.getInt("max_tokens"))
        assertTrue(req.getJSONArray("messages").getJSONObject(0).getString("content").startsWith(CodeCadClient.DRESSING_PROP_PROMPT))
    }

    @Test
    fun validatorReportsDirectionalFloatingDeltasAndScenePromptTeachesStructuralHelpers() {
        assertTrue(CodeCadClient.SCENE_PROP_PROMPT.contains("stack("))
        assertTrue(CodeCadClient.SCENE_PROP_PROMPT.contains("grounded"))
        assertTrue(CodeCadClient.SCENE_PROP_PROMPT.contains("extrude("))
        assertTrue(CodeCadClient.SCENE_PROP_PROMPT.contains("along("))

        val base = MeshIntegrityValidator.Part(Bounds3(V3(-.5f, 0f, -.5f), V3(.5f, .74f, .5f)), floating = false, line = 2)
        val upper = MeshIntegrityValidator.Part(Bounds3(V3(-.3f, .82f, -.3f), V3(.3f, 1.1f, .3f)), floating = false, line = 15)
        val err = assertThrows(CodeCadException::class.java) {
            MeshIntegrityValidator.validate(listOf(base, upper), strict = true)
        }
        val msg = err.message.orEmpty()
        assertTrue(msg, "高出最近主体顶y=0.74" in msg)
        assertTrue(msg, "y下移约0.100m" in msg)
    }

    @Test
    fun compilerSupportsTernaryAndNamedSegsAndFloatingRepairIsNotShadowed() = runBlocking {
        val code = """
            material(0.4, 0.35, 0.3) {
              translate(0, 0.36, 0) { box(0.9, 0.06, 0.9) }
              for(i in 0..<2) {
                for(j in 0..<2) {
                  let sx = (i==0) ? -1 : 1
                  let sz = (j==0) ? -1 : 1
                  translate(sx * 0.35, 0.18, sz * 0.35) { cylinder(0.04, 0.36, segs=12) }
                }
              }
              translate(0, 0.45, 0) { sphere(0.08, segs=12) }
            }
        """.trimIndent()
        val (model, report) = CodeCadEngine.compileGeneratedToModel("圆腿茶几", code)
        assertTrue(model.parts.isNotEmpty() && report.triangleCount > 0)

        var calls = 0
        var repairPrompt = ""
        val floatingClient = CodeCadClient(object : AiTransport by ArkTransport {
            override suspend fun post(settings: AiSettings, route: String, body: JSONObject): JSONObject {
                calls++
                return if (calls == 1) {
                    JSONObject().put("choices", JSONArray().put(
                        JSONObject().put("finish_reason", "stop").put(
                            "message",
                            JSONObject().put(
                                "content",
                                "translate(0,0.2,0){box(0.4,0.4,0.4)}\ntranslate(0,1.2,0){box(0.4,0.4,0.4)}",
                            ),
                        ),
                    ))
                } else {
                    repairPrompt = body.getJSONArray("messages").getJSONObject(3).getString("content")
                    JSONObject().put("choices", JSONArray().put(
                        JSONObject().put("finish_reason", "stop").put(
                            "message",
                            JSONObject().put(
                                "content",
                                "translate(0,0.2,0){box(0.4,0.4,0.4)}\ntranslate(0,0.58,0){box(0.4,0.4,0.4)}",
                            ),
                        ),
                    ))
                }
            }
        })
        floatingClient.generate(AiSettings(llmKey = "sk-test", vision = "deepseek-flash"), "叠箱", requireGenerated = true)
        assertEquals(2, calls)
        assertTrue(repairPrompt, "存在悬空碎片" in repairPrompt)
        assertFalse(repairPrompt, "保留所有 part 和 join" in repairPrompt)
    }

    @Test
    fun groundShiftDiagnosticAndGroundedBoxAlongPostRecoveryWork() {
        val cabinError = assertThrows(CodeCadException::class.java) {
            CodeCadEngine.compileGeneratedToModel(
                "岸边小屋",
                """
                translate(0, 0.30, 0) { box(3.00, 1.90, 2.40) }
                translate(0, 2.20, 0) { box(3.20, 0.12, 2.60) }
                """.trimIndent(),
            )
        }
        assertTrue(cabinError.message.orEmpty(), "系统自动整体上移了 +0.650m" in cabinError.message.orEmpty())
        assertTrue(cabinError.message.orEmpty(), "第1行" in cabinError.message.orEmpty())

        val railingCode = """
            material(0.42,0.30,0.20){
              grounded {
                along(5, [-1.44,0,0], [1.44,0,0]) {
                  translate(0,0,0){ box(0.10,0.86,0.10) }
                }
                translate(0,0.86,0){ box(3.16,0.09,0.14) }
              }
            }
        """.trimIndent()
        val recovered = com.lensstage.app.ai.SceneGeometryRecovery.candidate(railingCode, V3(3.2f, 0.9f, 0.2f), truncated = false)
        assertNotNull(recovered)
        val compiled = CodeCadEngine.compileGeneratedToModel("矮栏杆", recovered!!)
        assertTrue(compiled.first.parts.isNotEmpty())
    }

    @Test
    fun floatingRepairWarnsOnExtrudeRotateAxisMismatchAndPegboardZOverlap() = runBlocking {
        var calls = 0
        var repairPrompt = ""
        val brokenCar = """
            material(0.2, 0.2, 0.2) {
              mirror("x") { mirror("z") { translate(1.38, 0.34, 0.86) { wheel(0.34, 0.22, axis="z", segs=16) } } }
            }
            material(0.5, 0.5, 0.5) {
              rotate(0,90,0) { extrude([[-2.2,0.22],[-1.5,0.8],[0.5,0.8],[2.2,0.5],[2.2,0.22]], 1.8) }
            }
        """.trimIndent()
        val fixedCar = """
            material(0.2, 0.2, 0.2) {
              mirror("x") { mirror("z") { translate(1.38, 0.34, 0.86) { wheel(0.34, 0.22, axis="z", segs=16) } } }
            }
            material(0.5, 0.5, 0.5) {
              extrude([[-2.2,0.22],[-1.5,0.8],[0.5,0.8],[2.2,0.5],[2.2,0.22]], 1.8)
            }
        """.trimIndent()
        val client = CodeCadClient(object : AiTransport by ArkTransport {
            override suspend fun post(settings: AiSettings, route: String, body: JSONObject): JSONObject {
                calls++
                val content = if (calls == 1) brokenCar else {
                    repairPrompt = body.getJSONArray("messages").getJSONObject(3).getString("content")
                    fixedCar
                }
                return JSONObject().put("choices", JSONArray().put(
                    JSONObject().put("finish_reason", "stop")
                        .put("message", JSONObject().put("content", content))
                ))
            }
        })
        client.generate(AiSettings(llmKey = "sk-test", vision = "deepseek-flash"), "轿车", requireGenerated = true, sceneProp = true)
        assertEquals(2, calls)
        assertTrue(repairPrompt, "rotate(0,90,0)" in repairPrompt && "extrude(" in repairPrompt)
        assertTrue(repairPrompt, "z=0 伸出" in repairPrompt)
    }

    @Test
    fun validatorReportsHorizontalSeparationOnSideSignAndFourSidedFrustumCompiles() = runBlocking {
        val counter = MeshIntegrityValidator.Part(Bounds3(V3(-1.2f, 0f, 0.4f), V3(1.2f, 0.95f, 1.0f)), floating = false, line = 10)
        val sideSign = MeshIntegrityValidator.Part(Bounds3(V3(1.56f, 1.24f, -0.26f), V3(1.60f, 1.86f, 0.26f)), floating = false, line = 36)
        val err = assertThrows(CodeCadException::class.java) {
            MeshIntegrityValidator.validate(listOf(counter, sideSign), strict = true)
        }
        val msg = err.message.orEmpty()
        assertTrue(msg, "水平脱节" in msg)
        assertFalse(msg, "高出最近主体顶y" in msg)

        val pillar = CodeCadEngine.compileGeneratedToModel("门柱", "material(0.5,0.5,0.5)\ntranslate(0,1.05,0){ frustum(0.30, 0.27, 2.10, 4) }")
        assertTrue(pillar.first.parts.isNotEmpty() && pillar.second.triangleCount > 0)

        var calls = 0
        var repairPrompt = ""
        val alongBroken = """
            material(0.4, 0.3, 0.2) { along(5, [0, 0.2, -2], [0, 0.2, 2]) { box(1.8, 0.06, 0.4) } }
            material(0.8, 0.7, 0.6) { translate(1.58, 1.55, 0.0) { box(0.04, 0.62, 0.52) } }
        """.trimIndent()
        val fixed = "material(0.4,0.3,0.2){ translate(0,0.2,0){ box(1.8,0.4,4.4) } }"
        val repairClient = CodeCadClient(object : AiTransport by ArkTransport {
            override suspend fun post(settings: AiSettings, route: String, body: JSONObject): JSONObject {
                calls++
                val content = if (calls == 1) alongBroken else {
                    repairPrompt = body.getJSONArray("messages").getJSONObject(3).getString("content")
                    fixed
                }
                return JSONObject().put("choices", JSONArray().put(
                    JSONObject().put("finish_reason", "stop")
                        .put("message", JSONObject().put("content", content))
                ))
            }
        })
        repairClient.generate(AiSettings(llmKey = "sk-test", vision = "deepseek-flash"), "木栈道", requireGenerated = true, sceneProp = true)
        assertEquals(2, calls)
        assertTrue(repairPrompt, "along(" in repairPrompt && "通长纵梁" in repairPrompt)
        assertTrue(repairPrompt, "水平脱节" in repairPrompt)

        var truncCalls = 0
        var secondReq: JSONObject? = null
        val repeatingLoop = "material(0.2,0.2,0.2){ translate(0,1,0){ box(0.1,0.1,0.1) } }\n".repeat(60)
        val truncClient = CodeCadClient(object : AiTransport by ArkTransport {
            override suspend fun post(settings: AiSettings, route: String, body: JSONObject): JSONObject {
                truncCalls++
                return if (truncCalls == 1) {
                    JSONObject().put("choices", JSONArray().put(
                        JSONObject().put("finish_reason", "length")
                            .put("message", JSONObject().put("content", repeatingLoop))
                    ))
                } else {
                    secondReq = body
                    JSONObject().put("choices", JSONArray().put(
                        JSONObject().put("finish_reason", "stop")
                            .put("message", JSONObject().put("content", "material(0.5,0.5,0.5){ translate(0,0.5,0){ box(1,1,1) } }"))
                    ))
                }
            }
        })
        val built = truncClient.generate(AiSettings(llmKey = "sk-test", vision = "deepseek-flash"), "小区门口", requireGenerated = true, sceneProp = true)
        assertEquals(2, truncCalls)
        assertTrue(built.model.parts.isNotEmpty())
        val req2 = secondReq!!
        assertEquals(0.55, req2.getDouble("frequency_penalty"), 1e-4)
        assertEquals(0.4, req2.getDouble("temperature"), 1e-4)
        val echoed = req2.getJSONArray("messages").getJSONObject(2).getString("content")
        assertTrue("Echoed truncated assistant loop must stay short: ${echoed.length}", echoed.length < 600)
    }

    @Test
    fun collapsedY0BoxesAreRejectedWhileStackAndPlantTreePrimitivesCompileCleanly() {
        // 1. Collapsed counter without stack/translate (simulated v8 reception-1 failure) must fail loudly!
        val collapsedCounter = """
            material(0.4, 0.3, 0.2) { box(2.4, 0.96, 0.72) }
            material(0.5, 0.4, 0.3) { box(2.2, 0.86, 0.68) }
            material(0.8, 0.75, 0.7) { box(2.3, 0.12, 0.66) }
        """.trimIndent()
        val collapsedErr = assertThrows(CodeCadException::class.java) {
            CodeCadEngine.compileGeneratedToModel("坍塌柜台", collapsedCounter)
        }
        assertTrue(collapsedErr.message.orEmpty(), "y=0" in collapsedErr.message.orEmpty() && "stack" in collapsedErr.message.orEmpty())

        // 2. Proper stack(0.02) and stepped plinth outside lower base must pass cleanly
        val validStackCounter = """
            stack(0.02) {
              material(0.4, 0.3, 0.2) { box(2.4, 0.12, 0.72) }
              material(0.5, 0.4, 0.3) { rounded_box(2.3, 0.72, 0.66, 0.02) }
              material(0.85, 0.8, 0.72) { rounded_box(2.46, 0.06, 0.78, 0.015) }
            }
        """.trimIndent()
        assertTrue(CodeCadEngine.compileGeneratedToModel("层叠柜台", validStackCounter).first.parts.isNotEmpty())

        // 3. New plant(...) and tree(...) parametric primitives compile under strict mode, grounded at y=0, within modest vertex budget
        val (plantModel, plantReport) = CodeCadEngine.compileGeneratedToModel("热带盆栽", "plant(0.20, 0.30, 0.85, 10)")
        val plantBounds = propBounds(Prop(0, plantModel, V3()))
        assertTrue(plantModel.parts.size >= 3)
        assertTrue(plantReport.vertexCount in 100..800)
        assertEquals(0f, plantBounds.min.y, .005f)
        assertEquals(.85f, plantBounds.max.y, .08f)

        val (treeModel, treeReport) = CodeCadEngine.compileGeneratedToModel("街边乔木", "tree(0.14, 1.4, 1.1, 1.4, 5)")
        val treeBounds = propBounds(Prop(0, treeModel, V3()))
        assertTrue(treeModel.parts.size >= 2)
        assertTrue(treeReport.vertexCount in 150..900)
        assertEquals(0f, treeBounds.min.y, .005f)
        assertTrue(treeBounds.max.y > 2.2f)

        // 4. Multi-level cabinet (plinth + body + countertop) and boat (keel + bottom planks) at distinct center.y must NOT trigger collapsed-stack false positives!
        val multiElevationCabinet = """
            material(0.4, 0.3, 0.2) { translate(1.18, 0.06, 0.10) { box(0.60, 0.08, 1.46) } }
            material(0.5, 0.4, 0.3) { translate(1.18, 0.42, 0.10) { box(0.56, 0.82, 1.42) } }
            material(0.6, 0.5, 0.4) { translate(1.18, 0.86, 0.10) { box(0.62, 0.06, 1.50) } }
            material(0.3, 0.2, 0.1) { translate(1.18, 0.65, 0.10) { box(0.58, 0.12, 0.40) } }
        """.trimIndent()
        assertTrue(CodeCadEngine.compileGeneratedToModel("多高程货柜", multiElevationCabinet).first.parts.isNotEmpty())

        val boatHullAndThwarts = """
            material(0.30, 0.20, 0.12) {
              stack(0.02) {
                translate(0, 0.02, 0) { box(1.24, 0.04, 2.92) }
                translate(0, 0.06, 0) { box(1.16, 0.04, 2.84) }
              }
            }
            material(0.55, 0.38, 0.22) {
              translate(0, 0.22, 0) { box(1.30, 0.42, 3.00) }
              translate(0, 0.34, 0) { box(1.18, 0.05, 2.70) }
            }
        """.trimIndent()
        assertTrue(CodeCadEngine.compileGeneratedToModel("小木船", boatHullAndThwarts).first.parts.isNotEmpty())
    }

    @Test
    fun truncatedHeroRecoversFromValidPrefixAfterRetryStopsInLoop() = runBlocking {
        val carBody = """
            material(0.16,0.17,0.19){ translate(0,0.34,0){ box(3.9,0.16,1.62) } }
            material(0.62,0.64,0.66){ extrude([[-2.2,0.42],[-1.55,0.86],[-0.55,1.34],[0.55,1.42],[1.62,0.92],[2.2,0.42]],1.72) }
            material(0.10,0.11,0.13){ translate(-0.20,1.38,0){ box(1.50,0.05,1.42) } }
            material(0.16,0.17,0.19){ mirror("x"){ mirror("z"){ translate(1.42,0.34,0.86){ wheel(0.34,0.22,rim=0.24,spokes=8,axis="z",segs=20) } } } }
            material(0.72,0.74,0.76){ translate(2.20,0.62,0.55){ box(0.06,0.14,0.30) } }
        """.trimIndent()
        val loopingCar = carBody + "\n" +
            (0 until 10).joinToString("\n") { k ->
                "material(0.30,0.32,0.35){\n  translate(-1.62,${0.98 - k * 0.04},0.78){ box(0.04,0.04,0.04) }\n}"
            } + "\nmaterial(0.1"
        var calls = 0
        var retrySnippet = ""
        val salvageClient = CodeCadClient(object : AiTransport by ArkTransport {
            override suspend fun post(settings: AiSettings, route: String, body: JSONObject): JSONObject {
                calls++
                if (calls == 2) {
                    retrySnippet = body.getJSONArray("messages").getJSONObject(2).getString("content")
                }
                return JSONObject().put("choices", JSONArray().put(
                    JSONObject().put("finish_reason", "length")
                        .put("message", JSONObject().put("content", loopingCar))
                ))
            }
        })
        val res = salvageClient.generate(
            AiSettings(llmKey = "sk-test", vision = "deepseek-flash"),
            "轿车",
            title = "待修轿车",
            requireGenerated = true,
            sceneProp = true,
            sceneSize = V3(4.4f, 1.5f, 1.9f),
        )
        assertEquals(2, calls)
        assertEquals("截断主干恢复", res.source)
        assertTrue(retrySnippet, "已整篇丢弃" in retrySnippet)
        assertTrue(res.model.parts.size >= 4)

        assertTrue(CodeCadClient.SCENE_PROP_PROMPT.contains("镜"))
        assertTrue(CodeCadClient.SCENE_PROP_PROMPT.contains("严禁外包重复 translate"))
        assertTrue(CodeCadClient.SCENE_PROP_PROMPT.contains("严禁用 stack"))
        assertTrue(CodeCadClient.SCENE_PROP_PROMPT.contains("范式三"))
        assertTrue(CodeCadClient.DRESSING_PROP_PROMPT.contains("范式三"))

        var rodCalls = 0
        var rodRepairPrompt = ""
        val brokenRodChair = """
            material(0.4,0.3,0.2){
              mirror("x"){ mirror("z"){ translate(0.19,0.22,0.19){ cylinder(0.02,0.44,12) } } }
              translate(0,0.44,0){ box(0.44,0.04,0.44) }
              translate(0,0.20,0.19){ rod([-0.19,0.20,0.19],[0.19,0.20,0.19],0.014) }
            }
        """.trimIndent()
        val fixedRodChair = """
            material(0.4,0.3,0.2){
              mirror("x"){ mirror("z"){ translate(0.19,0.22,0.19){ cylinder(0.02,0.44,12) } } }
              translate(0,0.44,0){ box(0.44,0.04,0.44) }
              rod([-0.19,0.20,0.19],[0.19,0.20,0.19],0.014)
            }
        """.trimIndent()
        val rodClient = CodeCadClient(object : AiTransport by ArkTransport {
            override suspend fun post(settings: AiSettings, route: String, body: JSONObject): JSONObject {
                rodCalls++
                val content = if (rodCalls == 1) brokenRodChair else {
                    rodRepairPrompt = body.getJSONArray("messages").getJSONObject(3).getString("content")
                    fixedRodChair
                }
                return JSONObject().put("choices", JSONArray().put(
                    JSONObject().put("finish_reason", "stop").put("message", JSONObject().put("content", content))
                ))
            }
        })
        rodClient.generate(AiSettings(llmKey = "sk-test", vision = "deepseek-flash"), "木椅", requireGenerated = true, sceneProp = true)
        assertEquals(2, rodCalls)
        assertTrue(rodRepairPrompt, "双重平移悬空" in rodRepairPrompt)
    }
}
