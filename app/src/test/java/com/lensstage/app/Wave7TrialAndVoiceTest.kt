package com.lensstage.app

import android.content.ContextWrapper
import com.lensstage.app.ai.*
import com.lensstage.app.domain.*
import com.lensstage.app.platform.computeRms
import com.lensstage.app.platform.encodeWav
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files

class Wave7TrialAndVoiceTest {
    private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47)
    private val trialBase = "https://lensstage-trial.example"
    private val trialClientId = "device-test-123456"

    private fun trialSettings() = AiSettings(
        mediaProvider = MediaProvider.TRIAL,
        trialBase = trialBase,
        trialClientId = trialClientId,
    )

    @Test fun encodeWavWritesValidPcm16MonoHeaderAndComputeRmsBounds() {
        val pcm = byteArrayOf(0, 0, 100, 0, -100, -1, 50, 0)
        val wav = encodeWav(pcm, sampleRate = 16_000)
        assertEquals(44 + pcm.size, wav.size)
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
        assertEquals("fmt ", String(wav, 12, 4, Charsets.US_ASCII))
        assertEquals("data", String(wav, 36, 4, Charsets.US_ASCII))

        val le = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(36 + pcm.size, le.getInt(4))
        assertEquals(16, le.getInt(16))
        assertEquals(1, le.getShort(20).toInt())
        assertEquals(1, le.getShort(22).toInt())
        assertEquals(16_000, le.getInt(24))
        assertEquals(32_000, le.getInt(28))
        assertEquals(2, le.getShort(32).toInt())
        assertEquals(16, le.getShort(34).toInt())
        assertEquals(pcm.size, le.getInt(40))
        assertArrayEquals(pcm, wav.copyOfRange(44, wav.size))

        assertEquals(0f, computeRms(ShortArray(4), 0), 1e-6f)
        val loud = shortArrayOf(Short.MAX_VALUE, Short.MIN_VALUE)
        assertTrue(computeRms(loud, 2) > 0.99f)
        assertTrue(computeRms(shortArrayOf(0, 0), 2) == 0f)
    }

    @Test fun voiceStateMachineSupportsCloudListeningProcessingAndCustomErrors() {
        val machine = VoiceStateMachine()
        assertEquals(VoiceStatus.LISTENING, machine.onStartRequested(serviceAvailable = true, hasPermission = true).status)
        val progress = machine.onListeningProgress("正在聆听 1.5s（点击停止）")
        assertEquals(VoiceStatus.LISTENING, progress.status)
        assertEquals("正在聆听 1.5s（点击停止）", progress.message)

        val processing = machine.onProcessing("正在转写语音…")
        assertEquals(VoiceStatus.PROCESSING, processing.status)
        assertEquals("正在转写语音…", processing.message)

        val customErr = machine.onErrorMessage("今日免费语音体验已用完，请直接输入或明天再试")
        assertEquals(VoiceStatus.ERROR, customErr.status)
        assertEquals("今日免费语音体验已用完，请直接输入或明天再试", customErr.message)
    }

    @Test fun speechTranscribeClientRoutesTrialProxyVertexAndHandlesQuotaErrors() = runBlocking {
        val fakeWav = encodeWav(ByteArray(128) { 1 })

        // 1. Trial routing sends X-LensStage-Client-Id and cleans surrounding quotes
        val trialClient = SpeechTranscribeClient { url, headers, body ->
            assertEquals("$trialBase/v1/transcribe", url)
            assertEquals(trialClientId, headers[TRIAL_CLIENT_HEADER])
            assertFalse(headers.containsKey("Authorization"))
            assertEquals("audio/wav", body.getString("mimeType"))
            JSONObject("""{"text":"  “把灯光调暗换成暖黄” "}""")
        }
        assertEquals("把灯光调暗换成暖黄", trialClient.transcribe(fakeWav, trialSettings()))

        // 2. Private proxy routing prefers Bearer token
        val proxyKey = "p".repeat(40)
        val proxySettings = AiSettings(
            mediaProvider = MediaProvider.VERTEX_PROXY,
            vertexProxy = VertexProxySettings("https://proxy.example/", proxyKey),
            trialBase = trialBase,
            trialClientId = trialClientId,
        )
        val proxyClient = SpeechTranscribeClient { url, headers, _ ->
            assertEquals("https://proxy.example/v1/transcribe", url)
            assertEquals("Bearer $proxyKey", headers["Authorization"])
            JSONObject("""{"text":"拉近景别"}""")
        }
        assertEquals("拉近景别", proxyClient.transcribe(fakeWav, proxySettings))

        // 3. Direct Vertex skips thought parts
        val directSettings = AiSettings(
            mediaProvider = MediaProvider.VERTEX,
            vertex = VertexMediaSettings(project = "lensstage-test", accessToken = "oauth-123"),
        )
        val directClient = SpeechTranscribeClient { url, headers, body ->
            assertEquals("https://aiplatform.googleapis.com/v1/projects/lensstage-test/locations/global/publishers/google/models/gemini-3.1-flash-lite:generateContent", url)
            assertEquals("Bearer oauth-123", headers["Authorization"])
            assertEquals(0, body.getJSONObject("generationConfig").getJSONObject("thinkingConfig").getInt("thinkingBudget"))
            JSONObject("""{"candidates":[{"content":{"parts":[{"thought":true,"text":"thinking"},{"text":"雨夜古亭"}]}}]}""")
        }
        assertEquals("雨夜古亭", directClient.transcribe(fakeWav, directSettings))

        // 4. Trial 429 error mapping & offline missing configuration error
        val exhaustedClient = SpeechTranscribeClient { _, _, _ -> throw IllegalStateException("HTTP 429") }
        val rateErr = runCatching { exhaustedClient.transcribe(fakeWav, trialSettings()) }.exceptionOrNull()
        assertEquals("今日免费语音体验已用完，请直接输入或明天再试", rateErr?.message)

        val offlineErr = runCatching { trialClient.transcribe(fakeWav, AiSettings()) }.exceptionOrNull()
        assertEquals("离线模式下请点输入框使用系统键盘语音", offlineErr?.message)
    }

    @Test fun aiSettingsPreservesOfflineDefaultsAndEnablesTrialOrByokPriority() {
        val defaultOffline = AiSettings()
        assertFalse(defaultOffline.llmReady)
        assertFalse(defaultOffline.mediaReady)
        assertFalse(defaultOffline.canTranscribeCloud)

        val trial = trialSettings()
        assertTrue(trial.llmReady)
        assertTrue(trial.mediaReady)
        assertTrue(trial.canTranscribeCloud)
        assertNotNull(trial.videoUnavailableReason)
        val routedLlm = trial.forLlm()
        assertEquals("$trialBase/v1", routedLlm.base)
        assertEquals("", routedLlm.key)
        assertTrue(routedLlm.canUseTrialLlm)

        // Personal DeepSeek key overrides trial LLM even when mediaProvider == TRIAL
        val byokLlm = AiSettings(
            llmKey = "user-deepseek-key",
            mediaProvider = MediaProvider.TRIAL,
            trialBase = trialBase,
            trialClientId = trialClientId,
        )
        assertFalse(byokLlm.canUseTrialLlm)
        assertEquals("https://api.deepseek.com", byokLlm.forLlm().base)
        assertEquals("user-deepseek-key", byokLlm.forLlm().key)
    }

    @Test fun trialLlmImageAndVideoClientsRespectTrialCapsAndFriendlyErrors() = runBlocking {
        val dir = Files.createTempDirectory("lensstage-wave7-test").toFile()
        val guide = File(dir, "guide.png").apply { writeBytes(png) }
        val shot = Still("shot-1", 1, 35, Style.RAIN, "Courtyard.", Camera(), "Frame.", guide, 1.0)
        val settings = trialSettings()

        // LLM scene build via Trial routes to SceneBlueprintClient and maps 429 cleanly
        val blueprint429 = SceneBlueprintClient(object : AiTransport {
            override suspend fun get(settings: AiSettings, route: String) = error("unused")
            override suspend fun post(settings: AiSettings, route: String, body: JSONObject): JSONObject {
                assertEquals("$trialBase/v1", settings.base)
                assertTrue(settings.canUseTrialLlm)
                assertEquals("chat/completions", route)
                throw IllegalStateException("HTTP 429")
            }
            override suspend fun edit(settings: AiSettings, prompt: String, guide: ByteArray, cast: ByteArray) = error("unused")
            override suspend fun download(url: String) = error("unused")
        })
        val built = blueprint429.build(settings, "雨夜古巷", null, Style.RAIN)
        assertTrue(built.source.contains("今日免费造景体验已用完"))

        // Trial image sends X-LensStage-Client-Id header without Authorization and records image bytes
        val vertex = VertexMediaClient(
            transport = VertexTransport { _, _, _ -> error("Should use trialTransport") },
            trialTransport = { url, clientId, body ->
                assertEquals("$trialBase/v1/image", url)
                assertEquals(trialClientId, clientId)
                assertTrue(body.getJSONArray("contents").length() == 1)
                JSONObject("""{"candidates":[{"content":{"parts":[{"inlineData":{"mimeType":"image/png","data":"iVBORw=="}}]}}]}""")
            },
        )
        val imgBytes = ImageGeneratorClient(vertex = vertex).render(settings, shot, null, null) { png }
        assertArrayEquals(png, imgBytes)
        assertEquals("今日免费体验次数已用完，可在「设置」填 Key 继续", vertexMediaFailure(IllegalStateException("HTTP 429"), trial = true))

        // Trial video refuses cleanly BEFORE touching Context or network
        val videoClient = VideoGeneratorClient(
            transport = object : AiTransport {
                override suspend fun get(settings: AiSettings, route: String) = error("Must not hit network")
                override suspend fun post(settings: AiSettings, route: String, body: JSONObject) = error("Must not hit network")
                override suspend fun edit(settings: AiSettings, prompt: String, guide: ByteArray, cast: ByteArray) = error("Must not hit network")
                override suspend fun download(url: String) = error("Must not hit network")
            },
            vertex = VertexMediaClient { _, _, _ -> error("Must not hit network") },
        )
        val videoRes = videoClient.generate(ContextWrapper(null), settings, shot, emptyList())
        assertNull(videoRes.videoPath)
        assertTrue(videoRes.source.contains("动态视频需自配 API Key"))
    }

    @Test fun trialQuotaClientParsesQuotaJsonWithHeader() = runBlocking {
        val client = TrialQuotaClient { url, headers ->
            assertEquals(URL("$trialBase/v1/trial/quota"), url)
            assertEquals(trialClientId, headers[TRIAL_CLIENT_HEADER])
            """
            {
              "enabled": true,
              "limits": {"voice": 30, "llm": 10, "image": 5, "video": 0},
              "remaining": {"voice": 28, "llm": 9, "image": 4, "video": 0},
              "reset_utc": "2026-12-09T00:00:00Z"
            }
            """.trimIndent().toByteArray(Charsets.UTF_8)
        }
        val q = client.fetch("$trialBase/", trialClientId)
        assertNotNull(q)
        assertTrue(q!!.enabled)
        assertEquals(30, q.voiceLimit)
        assertEquals(28, q.voiceRemaining)
        assertEquals(10, q.llmLimit)
        assertEquals(9, q.llmRemaining)
        assertEquals(5, q.imageLimit)
        assertEquals(4, q.imageRemaining)
        assertEquals("2026-12-09T00:00:00Z", q.resetUtc)
    }
}
