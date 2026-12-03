package com.lensstage.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lensstage.app.ai.AiSettings
import com.lensstage.app.ai.AiTransport
import com.lensstage.app.ai.CodeCadClient
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class M5CodeCadClientTest {
    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val settings = AiSettings(key = "test-codecad-key")

    @Test fun generateTriggersSelfRepairOnFirstCompileErrorAndSucceeds(): Unit = runBlocking {
        var calls = 0
        val client = CodeCadClient(object : AiTransport {
            override suspend fun post(settings: AiSettings, route: String, body: JSONObject): JSONObject {
                calls++
                assertEquals("chat/completions", route)
                val reply = if (calls == 1) {
                    // Broken syntax on 1st attempt
                    "```\nbox(1.0, )\n```"
                } else {
                    // Verify repair prompt carries compiler error feedback
                    val messages = body.getJSONArray("messages")
                    val lastUser = messages.getJSONObject(messages.length() - 1).getString("content")
                    assertTrue(lastUser.contains("编译失败"))
                    "```kotlin\nmaterial(0.2, 0.85, 0.95, 0.9)\ntorus(0.6, 0.15, 24)\n```"
                }
                return JSONObject().put(
                    "choices",
                    JSONArray().put(JSONObject().put("message", JSONObject().put("content", reply)))
                )
            }

            override suspend fun get(settings: AiSettings, route: String): JSONObject = error("Unexpected get")
            override suspend fun download(url: String): ByteArray = error("Unexpected download")
            override suspend fun edit(settings: AiSettings, prompt: String, guide: ByteArray, cast: ByteArray): JSONObject =
                error("Unexpected edit")
        })

        val res = client.generate(ctx, settings, "发光能量环")
        assertEquals(2, calls)
        assertEquals("在线自修复成模", res.source)
        assertTrue(res.report.triangleCount > 100)
        assertEquals(1, res.model.parts.size)
        assertTrue(res.model.parts[0].emissive >= 0.89f)
    }

    @Test fun refinePassesCurrentCodeAndInstructionAndBlankKeyUsesPreset(): Unit = runBlocking {
        val client = CodeCadClient(object : AiTransport {
            override suspend fun post(settings: AiSettings, route: String, body: JSONObject): JSONObject {
                val userMsg = body.getJSONArray("messages").getJSONObject(1).getString("content")
                assertTrue(userMsg.contains("box(0.5, 0.5, 0.5)"))
                assertTrue(userMsg.contains("改成两倍高度"))
                val code = "material(0.8, 0.3, 0.2)\nbox(0.5, 1.0, 0.5)"
                return JSONObject().put(
                    "choices",
                    JSONArray().put(JSONObject().put("message", JSONObject().put("content", code)))
                )
            }

            override suspend fun get(settings: AiSettings, route: String): JSONObject = error("Unexpected get")
            override suspend fun download(url: String): ByteArray = error("Unexpected download")
            override suspend fun edit(settings: AiSettings, prompt: String, guide: ByteArray, cast: ByteArray): JSONObject =
                error("Unexpected edit")
        })

        val refined = client.refine(settings, "道具", "box(0.5, 0.5, 0.5)", "改成两倍高度")
        assertEquals("在线对话改模", refined.source)
        assertEquals(12, refined.report.triangleCount)
        assertTrue(refined.model.code.contains("box(0.5, 1.0, 0.5)"))

        val offline = client.generate(ctx, AiSettings(key = ""), "造一座飞檐古亭")
        assertTrue(offline.source.contains("无 Key"))
        assertEquals("飞檐灯笼古亭", offline.model.title)
        assertTrue(offline.report.triangleCount > 200)
    }
}
