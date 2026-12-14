package com.lensstage.app

import com.lensstage.app.ai.*
import com.lensstage.app.domain.*
import com.lensstage.app.render.reviewRect
import com.lensstage.app.render.reviewViews
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class MeshReviewTest {
    private val direct = AiSettings(llmKey = "llm-test", vision = "deepseek-flash", key = "media-test")
    private val sheet = ReviewSheet(byteArrayOf(1, 2, 3), "347192")

    private class Fake(val code: String, val fix: String) : AiTransport by ArkTransport {
        var calls = 0
        override suspend fun post(settings: AiSettings, route: String, body: JSONObject): JSONObject {
            calls++
            assertEquals("https://api.deepseek.com", settings.base)
            assertEquals("llm-test", settings.key)
            assertEquals("deepseek-flash", settings.vision)
            assertEquals("chat/completions", route)
            assertEquals("deepseek-flash", body.getString("model"))
            assertEquals("disabled", body.getJSONObject("thinking").getString("type"))
            val messages = body.getJSONArray("messages")
            assertEquals(1, messages.length())
            val parts = messages.getJSONObject(0).getJSONArray("content")
            assertEquals(2, parts.length())
            assertEquals("data:image/jpeg;base64,AQID", parts.getJSONObject(1).getJSONObject("image_url").getString("url"))
            for (secret in listOf("347192", "llm-test", "media-test")) assertFalse(body.toString().contains(secret))
            val answer = JSONObject().put("code", code).put("finding", "左侧横梁断开").put("suggestion", fix)
            val message = JSONObject().put("content", answer.toString())
            return JSONObject().put("choices", JSONArray().put(JSONObject().put("message", message)))
        }
    }

    @Test fun verifiedReplyProvidesOnlyASuggestionWithNoFollowup() = runBlocking {
        val fake = Fake(sheet.imageCode, "连接左侧横梁与立柱")
        val result = MeshReviewClient(fake).evaluate(direct, sheet)
        assertEquals("左侧横梁断开", result.finding)
        assertEquals("连接左侧横梁与立柱", result.suggestion)
        assertEquals(1, fake.calls)
    }

    @Test fun defaultChatKeyIsUsedForFlashOnlyDuringExplicitReview() = runBlocking {
        val config = AiSettings(llmKey = "llm-test", key = "media-test")
        val fake = Fake(sheet.imageCode, "")
        assertEquals("deepseek-flash", reviewProvider(config))
        assertEquals(0, fake.calls)
        assertEquals("", MeshReviewClient(fake).evaluate(config, sheet).suggestion)
        assertEquals(1, fake.calls)
        assertEquals("deepseek-chat", config.forLlm().vision)
    }

    @Test fun rejectMissingImageAndOverlongInstructions() {
        for (fake in listOf(Fake("123456", "改模"), Fake(sheet.imageCode, "改".repeat(161)))) {
            assertThrows(RuntimeException::class.java) { runBlocking { MeshReviewClient(fake).evaluate(direct, sheet) } }
            assertEquals(1, fake.calls)
        }
    }

    @Test fun mediaKeysUnknownModelsTrialsAndProxyHostsAreNeverUsed() {
        val fake = Fake(sheet.imageCode, "")
        val invalid = listOf(
            AiSettings(key = "only-media", vision = "deepseek-flash"),
            AiSettings(llmKey = "key", vision = "deepseek-reasoner"),
            AiSettings(llmKey = "key", llmBase = "https://api.openai.com/v1", vision = "gpt-4o"),
            AiSettings(llmKey = "key", llmBase = "https://api.deepseek.com:8443"),
            AiSettings(llmKey = "key", llmBase = "https://api.deepseek.com/proxy"),
            AiSettings(llmKey = "key", llmBase = "https://api.deepseek.com.invalid", vision = "deepseek-flash"),
            AiSettings(mediaProvider = MediaProvider.TRIAL, trialBase = "https://example.org", trialClientId = "trial",
                vision = "deepseek-flash")
        )
        for (settings in invalid) {
            assertNull(reviewProvider(settings))
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { MeshReviewClient(fake).evaluate(settings, sheet) }
            }
        }
        assertEquals(0, fake.calls)
    }

    @Test fun reviewAxesFitAllGeometryAndIgnoreLightingFixtures() {
        val parts = listOf(stock(1, Asset.STANDOFF, V3(-4f, 0f, -2f)),
            stock(2, Asset.ARCH, V3(3f, 0f, 4f), 57f))
        val shot = CameraSetup(Camera(V3(1f, 2f, 7f), 12f, -3f, 4f), 85)
        val views = reviewViews(parts, shot)
        assertEquals(views, reviewViews(parts + stock(3, Asset.CYAN, V3(100f, 12f, 100f)), shot))
        assertEquals(shot, views.first())
        assertEquals(4, views.size)
        assertEquals(90f, views[2].camera.yaw, .01f)
        assertEquals(-90f, views[3].camera.pitch, .01f)
        for (view in views.drop(1)) for (prop in parts) {
            val rect = checkNotNull(reviewRect(propBounds(prop), view))
            assertTrue(rect.left > 0 && rect.right < 1 && rect.top > 0 && rect.bottom < 1)
        }
        assertNull(reviewRect(Bounds3(V3(z = 1f), V3(1f, 1f, 2f)), CameraSetup(Camera(V3()))))
    }

    @Test fun scoredReviewAndRepairGatesPreventRegressions() = runBlocking {
        val high = ScoredMeshReview(86f, 88, 82, "轮廓完整", "微调桌撑")
        assertFalse(shouldTriggerAutoRepair(high))
        val low = ScoredMeshReview(46.25f, 45, 35, "缺少前叉和排气管", "补足前叉和排气管")
        assertTrue(shouldTriggerAutoRepair(low))

        val improved = ScoredMeshReview(70.5f, 72, 58, "已补足前叉", "")
        assertTrue(shouldAcceptRepair(low, improved))
        assertFalse(shouldAcceptRepair(high, ScoredMeshReview(84f, 88, 78, "略有穿插", "")))
        assertFalse(
            shouldAcceptRepair(
                ScoredMeshReview(77f, 78, 72, "表盘较薄", "加厚表框"),
                ScoredMeshReview(67f, 58, 62, "视窗被遮", ""),
            )
        )

        val transport = object : AiTransport by ArkTransport {
            override suspend fun post(settings: AiSettings, route: String, body: JSONObject): JSONObject {
                assertEquals("deepseek-flash", body.getString("model"))
                assertEquals("disabled", body.getJSONObject("thinking").getString("type"))
                val ans = JSONObject()
                    .put("code", sheet.imageCode)
                    .put("intent", 82)
                    .put("geometry", 78)
                    .put("composition", 80)
                    .put("readability", 84)
                    .put("finding", "主体可读")
                    .put("suggestion", "")
                return JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("content", ans.toString()))))
            }
        }
        val proSettings = AiSettings(llmKey = "llm-test", vision = "deepseek-v4-pro")
        assertEquals("deepseek-flash", reviewProvider(proSettings))
        val scored = MeshReviewClient(transport).evaluateScored(proSettings, sheet, "复古摩托车")
        assertTrue(scored.score in 80f..82f)
        assertFalse(shouldTriggerAutoRepair(scored))
    }
}
