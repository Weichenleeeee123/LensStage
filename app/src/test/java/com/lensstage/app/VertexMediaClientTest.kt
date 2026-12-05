package com.lensstage.app

import com.lensstage.app.ai.AiSettings
import com.lensstage.app.ai.MediaProvider
import com.lensstage.app.ai.VertexMediaClient
import com.lensstage.app.ai.VertexMediaException
import com.lensstage.app.ai.VertexMediaSettings
import com.lensstage.app.ai.VertexTransport
import com.lensstage.app.ai.vertexMediaFailure
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class VertexMediaClientTest {
    private val vertex = VertexMediaSettings(project = "lensstage-test", accessToken = "test-oauth")
    private val guide = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47)
    private val cast = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte())

    @Test fun providerSelectionKeepsMediaAndLlmCredentialsIndependent() {
        assertFalse(AiSettings(llmKey = "test-llm").mediaReady)
        val settings = AiSettings(key = "test-ark", llmKey = "test-llm")
        assertTrue(settings.mediaReady)
        assertEquals(MediaProvider.ARK, settings.mediaProvider)
        val inactive = settings.withMedia(MediaProvider.VERTEX, VertexMediaSettings(project = vertex.project))
        assertFalse(inactive.mediaReady)
        assertEquals("缺少 Vertex AI OAuth 令牌", inactive.mediaUnavailableReason)
        val active = settings.withMedia(MediaProvider.VERTEX, vertex)
        assertTrue(active.mediaReady)
        assertEquals("test-llm", active.forLlm().key)
        assertEquals("test-ark", active.withMedia(MediaProvider.ARK, vertex).key)
    }

    @Test fun sendsGuideAndCastToGeminiAndReadsInlineImageAfterText() = runBlocking {
        val client = VertexMediaClient(VertexTransport { url, token, body ->
            assertEquals("https://us-central1-aiplatform.googleapis.com/v1/projects/lensstage-test" +
                "/locations/us-central1/publishers/google/models/gemini-2.5-flash-image:generateContent", url)
            assertEquals("test-oauth", token)
            val parts = body.getJSONArray("contents").getJSONObject(0).getJSONArray("parts")
            assertEquals("keep both references", parts.getJSONObject(0).getString("text"))
            assertEquals("image/png", parts.getJSONObject(1).getJSONObject("inlineData").getString("mimeType"))
            assertEquals("iVBORw==", parts.getJSONObject(1).getJSONObject("inlineData").getString("data"))
            assertEquals("image/jpeg", parts.getJSONObject(2).getJSONObject("inlineData").getString("mimeType"))
            assertEquals("16:9", body.getJSONObject("generationConfig").getJSONObject("imageConfig").getString("aspectRatio"))
            JSONObject("""{"candidates":[{"content":{"parts":[{"text":"rendered"},
                {"inlineData":{"mimeType":"image/png","data":"iVBORw=="}}]}}]}""")
        })
        assertArrayEquals(guide, client.image(vertex, "keep both references", guide, cast))
    }

    @Test fun veoPollsOperationAndSupportsBothWithAndWithoutLastFrame() = runBlocking {
        for (last in listOf(null, cast)) {
            var requests = 0
            val progress = mutableListOf<String>()
            val client = VertexMediaClient(VertexTransport { url, token, body ->
                assertEquals("test-oauth", token)
                assertTrue(url.contains("/models/veo-3.1-generate-001:"))
                when (requests++) {
                    0 -> {
                        assertTrue(url.endsWith(":predictLongRunning"))
                        val instance = body.getJSONArray("instances").getJSONObject(0)
                        val first = instance.getJSONObject("image")
                        assertEquals("iVBORw==", first.getString("bytesBase64Encoded"))
                        assertEquals("image/png", first.getString("mimeType"))
                        assertEquals(last != null, instance.has("lastFrame"))
                        last?.let {
                            assertEquals("/9j/", instance.getJSONObject("lastFrame").getString("bytesBase64Encoded"))
                        }
                        val args = body.getJSONObject("parameters")
                        assertEquals(6, args.getInt("durationSeconds"))
                        assertEquals("720p", args.getString("resolution"))
                        assertFalse(args.has("storageUri"))
                        JSONObject("""{"name":"projects/lensstage-test/operations/example"}""")
                    }
                    1, 2 -> {
                        assertTrue(url.endsWith(":fetchPredictOperation"))
                        assertEquals("projects/lensstage-test/operations/example", body.getString("operationName"))
                        if (requests == 2) JSONObject("""{"done":false}""")
                        else JSONObject("""{"done":true,"response":{"videos":[{"mimeType":"video/mp4",
                            "bytesBase64Encoded":"AQID"}]}}""")
                    }
                    else -> error("Unexpected poll")
                }
            })
            assertArrayEquals(byteArrayOf(1, 2, 3), client.video(vertex, "dolly forward", guide, last, 0L, progress::add))
            assertEquals(3, requests)
            assertEquals(listOf("提交 Veo 任务…", "Veo 生成中…", "Veo 生成中…", "接收 Veo 片花…"), progress)
        }
    }

    @Test fun surfacesVeoFailureAndExpiredAuthWithoutPassingThroughServiceText() = runBlocking {
        val vertexClient = VertexMediaClient(VertexTransport { _, _, _ ->
            JSONObject("""{"done":true,"error":{"code":7,"message":"server detail"}}""")
        })
        val failure = runCatching { vertexClient.video(vertex, "pan", guide, null, 0L) {} }.exceptionOrNull()
        assertTrue(failure is VertexMediaException)
        assertEquals("Veo 任务失败（代码 7）", failure?.message)
        assertEquals("Vertex AI OAuth 令牌无效或已过期", vertexMediaFailure(IllegalStateException("HTTP 401")))
    }

    @Test fun rejectsEndpointComponentsThatCouldChangeTheRequestHostOrRoute() {
        assertThrows(IllegalArgumentException::class.java) { VertexMediaSettings(project = "../projects/example") }
        assertThrows(IllegalArgumentException::class.java) { VertexMediaSettings(region = "us-central1.example") }
        assertThrows(IllegalArgumentException::class.java) { VertexMediaSettings(videoModel = "veo:id") }
    }
}
