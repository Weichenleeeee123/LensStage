package com.lensstage.app.ai

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.net.URL
import java.util.Base64

internal class SpeechTranscribeException(message: String) : IllegalStateException(message)

internal class SpeechTranscribeClient(
    private val postJson: suspend (url: String, headers: Map<String, String>, body: JSONObject) -> JSONObject = { url, headers, body ->
        val token = headers["Authorization"]?.removePrefix("Bearer ")?.trim()
        val extra = headers.filterKeys { !it.equals("Authorization", ignoreCase = true) }
        val bytes = AiHttp.request(
            URL(url), token, body.toString().toByteArray(Charsets.UTF_8),
            "application/json", readTimeout = 18_000, extraHeaders = extra,
        )
        JSONObject(bytes.toString(Charsets.UTF_8))
    },
) {
    suspend fun transcribe(wavBytes: ByteArray, settings: AiSettings): String = withContext(Dispatchers.IO) {
        if (wavBytes.size <= 44) throw SpeechTranscribeException("未录制到有效音频")
        val audioB64 = Base64.getEncoder().encodeToString(wavBytes)
        val proxy = settings.vertexProxy
        val vertex = settings.vertex
        val trialBase = settings.activeTrialBase

        val isProxy = settings.mediaProvider == MediaProvider.VERTEX_PROXY &&
            proxy.base.isNotBlank() && proxy.accessToken.isNotBlank()
        val isDirectVertex = settings.mediaProvider == MediaProvider.VERTEX &&
            vertex.project.isNotBlank() && vertex.accessToken.isNotBlank()

        val (url, headers, body, isGeminiDirect) = when {
            isProxy -> Route(
                proxy.endpoint(VertexMediaOperation.TRANSCRIBE),
                mapOf("Authorization" to "Bearer ${proxy.accessToken}"),
                proxyBody(audioB64),
                false,
            )
            isDirectVertex -> Route(
                vertex.globalEndpoint(TRANSCRIBE_MODEL, VertexMediaOperation.TRANSCRIBE.action),
                mapOf("Authorization" to "Bearer ${vertex.accessToken}"),
                directVertexBody(audioB64),
                true,
            )
            trialBase != null -> Route(
                "$trialBase${VertexMediaOperation.TRANSCRIBE.proxyPath}",
                mapOf(TRIAL_CLIENT_HEADER to settings.trialClientId),
                proxyBody(audioB64),
                false,
            )
            else -> throw SpeechTranscribeException("离线模式下请点输入框使用系统键盘语音")
        }

        val reply = try {
            withTimeoutOrNull(18_000L) { postJson(url, headers, body) }
                ?: throw SpeechTranscribeException("语音转写超时，请重试或直接输入")
        } catch (e: CancellationException) {
            throw e
        } catch (e: SpeechTranscribeException) {
            throw e
        } catch (e: Exception) {
            throw SpeechTranscribeException(mapFailure(e, isTrial = !isProxy && !isDirectVertex))
        }

        val raw = if (isGeminiDirect) extractGeminiText(reply) else reply.optString("text", "")
        raw.trim().trim('"', '\'', '“', '”', '「', '」')
    }

    private data class Route(
        val url: String,
        val headers: Map<String, String>,
        val body: JSONObject,
        val isGeminiDirect: Boolean,
    )

    private fun proxyBody(audioB64: String) = JSONObject()
        .put("audioBase64", audioB64)
        .put("mimeType", "audio/wav")
        .put("language", "zh-CN")

    private fun directVertexBody(audioB64: String) = JSONObject()
        .put("contents", JSONArray().put(
            JSONObject().put("role", "user").put("parts", JSONArray()
                .put(JSONObject().put("text", DIRECT_PROMPT))
                .put(JSONObject().put("inlineData", JSONObject()
                    .put("mimeType", "audio/wav").put("data", audioB64))))
        ))
        .put("generationConfig", JSONObject()
            .put("temperature", 0.0)
            .put("maxOutputTokens", 256)
            .put("thinkingConfig", JSONObject().put("thinkingBudget", 0)))

    private fun extractGeminiText(reply: JSONObject): String {
        val candidates = reply.optJSONArray("candidates") ?: return ""
        val parts = candidates.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts") ?: return ""
        return buildString {
            for (i in 0 until parts.length()) {
                val part = parts.optJSONObject(i) ?: continue
                if (!part.optBoolean("thought", false)) append(part.optString("text", ""))
            }
        }
    }

    private fun mapFailure(error: Exception, isTrial: Boolean): String =
        when (val http = error.message?.takeIf { it.matches(Regex("HTTP [0-9]{3}")) }) {
            "HTTP 429" -> if (isTrial) "今日免费语音体验已用完，请直接输入或明天再试" else "请求过于频繁，请稍后再试"
            "HTTP 401", "HTTP 403" -> "语音转写服务未授权，请检查设置"
            else -> if (http != null) "语音转写失败（$http）" else "语音转写网络异常，请直接输入"
        }

    private companion object {
        const val TRANSCRIBE_MODEL = "gemini-3.1-flash-lite"
        const val DIRECT_PROMPT = "请准确转写这段语音中的电影场景或导演控制指令（中文或英文）。只输出纯转写文字，不要加引号、前缀或任何解释；若无清晰人声只输出空字符串。"
    }
}
