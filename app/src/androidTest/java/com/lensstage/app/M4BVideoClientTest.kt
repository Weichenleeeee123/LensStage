package com.lensstage.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lensstage.app.ai.AiSettings
import com.lensstage.app.ai.AiTransport
import com.lensstage.app.ai.VideoGeneratorClient
import com.lensstage.app.domain.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class M4BVideoClientTest {
    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val settings = AiSettings(key = "test-seedance-key")

    private fun testStill(style: Style): Still {
        val dir = File(ctx.filesDir, "storyboard").apply { mkdirs() }
        val guide = File.createTempFile("m4b-guide-", ".png", dir)
        val endGuide = File.createTempFile("m4b-end-", ".png", dir)
        guide.writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3))
        endGuide.writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 4, 5, 6))
        val samples = listOf(MotionSample(0L, Camera()), MotionSample(1500L, Camera().translate(0f, 0f, 1.0f)))
        val analysis = MotionTranslator.analyze(samples, 24, style, "霓虹餐厅推镜", openingSet)
        return Still(
            id = guide.nameWithoutExtension.removePrefix("m4b-guide-"),
            number = 99,
            focal = 24,
            style = style,
            script = "霓虹餐厅推镜",
            camera = Camera(),
            prompt = "test",
            guide = guide,
            millis = 42.0,
            image = "asset:" + style.asset("wide"),
            source = "离线示例",
            motion = MotionClip(samples, analysis, Camera().translate(0f, 0f, 1.0f), endGuide, "asset:" + style.asset("close"))
        )
    }

    @Test fun seedanceCreatePollAndDownloadPersistsMp4(): Unit = runBlocking {
        val shot = testStill(Style.NEON)
        val fakeMp4 = "FAKE_MP4_HEADER_VIDEO".toByteArray()
        var pollCount = 0

        val transport = object : AiTransport {
            override suspend fun post(settings: AiSettings, route: String, body: JSONObject): JSONObject {
                assertEquals("contents/generations/tasks", route)
                assertEquals("doubao-seedance-2-5-260628", body.getString("model"))
                assertEquals(5, body.getInt("duration"))
                assertEquals("720p", body.getString("resolution"))
                assertEquals(3, body.getJSONArray("content").length())
                return JSONObject().put("id", "task-seedance-42")
            }

            override suspend fun get(settings: AiSettings, route: String): JSONObject {
                assertEquals("contents/generations/tasks/task-seedance-42", route)
                pollCount++
                return if (pollCount == 1) {
                    JSONObject().put("status", "running")
                } else {
                    JSONObject().put("status", "succeeded")
                        .put("content", JSONObject().put("video_url", "https://example.invalid/clip.mp4"))
                }
            }

            override suspend fun download(url: String): ByteArray {
                assertEquals("https://example.invalid/clip.mp4", url)
                return fakeMp4
            }

            override suspend fun edit(settings: AiSettings, prompt: String, guide: ByteArray, cast: ByteArray): JSONObject =
                error("Unexpected edit")
        }

        val client = VideoGeneratorClient(transport, pollIntervalMs = 20L, timeoutMs = 5_000L)
        val result = client.generate(ctx, settings, shot, openingSet)
        assertEquals("Seedance 5s 真视频", result.source)
        assertNotNull(result.videoPath)
        val file = File(result.videoPath!!)
        assertTrue(file.isFile)
        assertArrayEquals(fakeMp4, file.readBytes())
        assertEquals(2, pollCount)
        file.delete()
        shot.guide.delete()
        shot.motion?.endGuide?.delete()
    }

    @Test fun blankKeyAndTimeoutDegradeToOfflinePreview(): Unit = runBlocking {
        val shot = testStill(Style.RAIN)
        val neverCalled = object : AiTransport {
            override suspend fun post(settings: AiSettings, route: String, body: JSONObject): JSONObject = error("Must not call")
            override suspend fun get(settings: AiSettings, route: String): JSONObject = error("Must not call")
            override suspend fun download(url: String): ByteArray = error("Must not call")
            override suspend fun edit(settings: AiSettings, prompt: String, guide: ByteArray, cast: ByteArray): JSONObject = error("Must not call")
        }
        val noKeyRes = VideoGeneratorClient(neverCalled).generate(ctx, AiSettings(key = ""), shot, openingSet)
        assertNull(noKeyRes.videoPath)
        assertTrue(noKeyRes.source.contains("无 Key"))

        val slowTransport = object : AiTransport {
            override suspend fun post(settings: AiSettings, route: String, body: JSONObject): JSONObject =
                JSONObject().put("id", "slow-task")

            override suspend fun get(settings: AiSettings, route: String): JSONObject {
                delay(500L)
                return JSONObject().put("status", "running")
            }

            override suspend fun download(url: String): ByteArray = error("Must not call")
            override suspend fun edit(settings: AiSettings, prompt: String, guide: ByteArray, cast: ByteArray): JSONObject = error("Must not call")
        }
        val timeoutRes = VideoGeneratorClient(slowTransport, pollIntervalMs = 50L, timeoutMs = 200L)
            .generate(ctx, settings, shot, openingSet)
        assertNull(timeoutRes.videoPath)
        assertEquals("离线动态预演 · 超时", timeoutRes.source)
        shot.guide.delete()
        shot.motion?.endGuide?.delete()
    }
}
