package com.lensstage.app

import com.lensstage.app.ai.AiSettings
import com.lensstage.app.ai.AiTransport
import com.lensstage.app.ai.ArkTransport
import com.lensstage.app.ai.CodeCadClient
import com.lensstage.app.ai.ScoredMeshReview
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
}
