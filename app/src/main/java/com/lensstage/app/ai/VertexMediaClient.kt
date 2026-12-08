package com.lensstage.app.ai

import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import java.net.URL
import java.util.Base64

internal fun interface VertexTransport {
    suspend fun post(url: String, token: String, body: JSONObject): JSONObject
}

internal class VertexMediaException(message: String) : IllegalStateException(message)

/** Gemini keeps both source images, and Veo returns the MP4 inline when no storage URI is supplied. */
internal class VertexMediaClient(
    private val transport: VertexTransport = VertexTransport { url, token, body ->
        val bytes = AiHttp.request(
            URL(url), token, body.toString().toByteArray(Charsets.UTF_8), "application/json", 75_000
        )
        JSONObject(bytes.toString(Charsets.UTF_8))
    },
    private val trialTransport: (suspend (url: String, clientId: String, body: JSONObject) -> JSONObject)? = null,
) {
    internal constructor(transport: VertexTransport) : this(transport, null)

    suspend fun image(
        settings: VertexMediaSettings, prompt: String, guide: ByteArray, cast: ByteArray,
        proxy: VertexProxySettings? = null, continuity: ByteArray? = null,
        trialBase: String? = null, trialClientId: String? = null,
    ): ByteArray {
        val parts = JSONArray()
            .put(JSONObject().put("text", prompt.withContinuityReference(continuity != null)))
            .put(JSONObject().put("inlineData", blob(guide, "image/png", "data")))
            .put(JSONObject().put("inlineData", blob(cast, mediaImageMime(cast), "data")))
        if (continuity != null) parts.put(JSONObject().put("inlineData", blob(continuity, mediaImageMime(continuity), "data")))
        val config = JSONObject()
            .put("responseModalities", JSONArray().put("TEXT").put("IMAGE"))
            .put("imageConfig", JSONObject().put("aspectRatio", "16:9"))
        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
            .put("generationConfig", config)
        val candidates = post(settings, proxy, VertexMediaOperation.IMAGE, body, trialBase, trialClientId).optJSONArray("candidates")
        for (i in 0 until (candidates?.length() ?: 0)) {
            val candidate = candidates?.optJSONObject(i)?.optJSONObject("content")?.optJSONArray("parts")
            for (j in 0 until (candidate?.length() ?: 0)) {
                val inline = candidate?.optJSONObject(j)?.optJSONObject("inlineData") ?: continue
                if (inline.optString("mimeType").startsWith("image/")) {
                    inline.optString("data").takeIf(String::isNotBlank)?.let { return decode(it) }
                }
            }
        }
        throw VertexMediaException("Gemini 未返回图像")
    }

    suspend fun video(
        settings: VertexMediaSettings, prompt: String, first: ByteArray, last: ByteArray?,
        pollIntervalMs: Long, proxy: VertexProxySettings? = null, durationSeconds: Int = 6, onProgress: (String) -> Unit,
    ): ByteArray {
        onProgress("提交 Veo 任务…")
        val instance = JSONObject().put("prompt", prompt).put("image", frame(first))
        if (last != null) instance.put("lastFrame", frame(last))
        val parameters = JSONObject().put("aspectRatio", "16:9").put("resolution", "720p")
            .put("sampleCount", 1).put("durationSeconds", durationSeconds).put("generateAudio", false)
        val body = JSONObject().put("instances", JSONArray().put(instance)).put("parameters", parameters)
        val created = post(settings, proxy, VertexMediaOperation.START_VIDEO, body)
        checkOperationError(created)
        val name = created.optString("name").takeIf(String::isNotBlank)
            ?: throw VertexMediaException("Veo 未返回任务 ID")
        val pollBody = JSONObject().put("operationName", name)
        var reply = created
        while (!reply.optBoolean("done")) {
            onProgress("Veo 生成中…")
            delay(pollIntervalMs)
            reply = post(settings, proxy, VertexMediaOperation.POLL_VIDEO, pollBody)
            checkOperationError(reply)
        }
        val result = reply.optJSONObject("response")
        val videos = result?.optJSONArray("videos")
        for (index in 0 until (videos?.length() ?: 0)) {
            val encoded = videos?.optJSONObject(index)?.optString("bytesBase64Encoded").orEmpty()
            if (encoded.isNotBlank()) {
                onProgress("接收 Veo 片花…")
                return decode(encoded)
            }
        }
        if ((result?.optInt("raiMediaFilteredCount") ?: 0) > 0) {
            throw VertexMediaException("Veo 内容审核未返回视频")
        }
        throw VertexMediaException("Veo 未返回内嵌视频")
    }

    private suspend fun post(
        settings: VertexMediaSettings, proxy: VertexProxySettings?, operation: VertexMediaOperation, body: JSONObject,
        trialBase: String? = null, trialClientId: String? = null,
    ): JSONObject {
        if (trialBase != null) {
            val url = "${trialBase.trimEnd('/')}${operation.proxyPath}"
            val clientId = trialClientId.orEmpty()
            trialTransport?.let { return it(url, clientId, body) }
            val bytes = AiHttp.request(
                URL(url), null, body.toString().toByteArray(Charsets.UTF_8), "application/json", 75_000,
                extraHeaders = mapOf(TRIAL_CLIENT_HEADER to clientId),
            )
            return JSONObject(bytes.toString(Charsets.UTF_8))
        }
        if (proxy != null) return transport.post(proxy.endpoint(operation), proxy.accessToken, body)
        val model = if (operation == VertexMediaOperation.IMAGE) settings.imageModel else settings.videoModel
        return transport.post(settings.endpoint(model, operation.action), settings.accessToken, body)
    }

    private fun checkOperationError(reply: JSONObject) {
        val error = reply.optJSONObject("error") ?: return
        val code = error.optInt("code")
        throw VertexMediaException(if (code > 0) "Veo 任务失败（代码 $code）" else "Veo 任务失败")
    }

    private fun frame(bytes: ByteArray) = blob(bytes, mediaImageMime(bytes), "bytesBase64Encoded")

    private fun blob(bytes: ByteArray, mime: String, dataKey: String) =
        JSONObject().put("mimeType", mime).put(dataKey, Base64.getEncoder().encodeToString(bytes))

    private fun decode(base64: String) = Base64.getDecoder().decode(base64)
}

internal fun mediaImageMime(bytes: ByteArray) =
    if (bytes.size >= 4 && bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() &&
        bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte()) "image/png" else "image/jpeg"

internal fun vertexMediaFailure(error: Exception, proxy: Boolean = false, trial: Boolean = false): String = when (error) {
    is VertexMediaException -> error.message ?: "服务不可用"
    else -> when (val http = error.message?.takeIf { it.matches(Regex("HTTP [0-9]{3}")) }) {
        "HTTP 401" -> when {
            trial -> "体验服务未就绪，请更新或重试"
            proxy -> "Vertex 代理访问凭证无效"
            else -> "Vertex AI OAuth 令牌无效或已过期"
        }
        "HTTP 403" -> when {
            trial -> "免费体验服务暂未开放，请在「设置」填 Key"
            proxy -> "代理服务账号缺少 Vertex AI 调用权限"
            else -> "Vertex AI 权限不足或 API 未启用"
        }
        "HTTP 404" -> if (proxy || trial) "代理地址或 Vertex 模型不可用" else "Vertex AI 项目、区域或模型不可用"
        "HTTP 429" -> if (trial) "今日免费体验次数已用完，可在「设置」填 Key 继续" else "请求过于频繁，请稍后再试"
        else -> http ?: "服务不可用"
    }
}
