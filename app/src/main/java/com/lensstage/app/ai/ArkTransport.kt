package com.lensstage.app.ai

import android.util.Base64
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.URL
import java.util.concurrent.Executors
import javax.net.ssl.HttpsURLConnection
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class AiSettings(
    val base: String = "https://ark.cn-beijing.volces.com/api/v3",
    val key: String = "",
    val vision: String = "deepseek-chat",
    val image: String = "doubao-seedream-5-0-flash-260915",
    val edits: Boolean = false,
    val video: String = "doubao-seedance-2-5-260628",
    val llmBase: String = "https://api.deepseek.com",
    val llmKey: String = "",
    val mediaProvider: MediaProvider = MediaProvider.ARK,
    val vertex: VertexMediaSettings = VertexMediaSettings(),
    val vertexProxy: VertexProxySettings = VertexProxySettings(),
) {
    init {
        for (raw in listOf(base, llmBase)) {
            val url = URL(raw)
            require(
                url.protocol == "https" && !url.host.isNullOrBlank() && url.userInfo == null &&
                    url.query == null && url.ref == null
            )
        }
        require(vision.isNotBlank() && image.isNotBlank() && video.isNotBlank())
    }

    val mediaReady get() = mediaUnavailableReason == null
    val mediaUnavailableReason: String? get() = when (mediaProvider) {
        MediaProvider.ARK -> if (key.isBlank()) "无 Key" else null
        MediaProvider.VERTEX -> when {
            vertex.project.isBlank() -> "未填写 GCP 项目 ID"
            vertex.accessToken.isBlank() -> "缺少 Vertex AI OAuth 令牌"
            else -> null
        }
        MediaProvider.VERTEX_PROXY -> when {
            vertexProxy.base.isBlank() -> "未填写 Vertex 代理地址"
            vertexProxy.accessToken.isBlank() -> "缺少 Vertex 代理访问凭证"
            else -> null
        }
    }

    internal val activeVertexProxy get() = vertexProxy.takeIf { mediaProvider == MediaProvider.VERTEX_PROXY }

    fun withMedia(provider: MediaProvider, vertex: VertexMediaSettings, proxy: VertexProxySettings = vertexProxy) =
        AiSettings(base, key, vision, image, edits, video, llmBase, llmKey, provider, vertex, proxy)

    /** Returns settings routed to the dedicated LLM endpoint when [llmKey] is configured. */
    fun forLlm(): AiSettings =
        if (llmKey.isNotBlank()) AiSettings(
            base = llmBase,
            key = llmKey,
            vision = vision,
            image = image,
            edits = edits,
            video = video,
            llmBase = llmBase,
            llmKey = llmKey
        ) else this
}

internal interface AiTransport {
    suspend fun get(settings: AiSettings, route: String): JSONObject
    suspend fun post(settings: AiSettings, route: String, body: JSONObject): JSONObject
    suspend fun download(url: String): ByteArray
    suspend fun edit(settings: AiSettings, prompt: String, guide: ByteArray, cast: ByteArray): JSONObject
    suspend fun edit(settings: AiSettings, prompt: String, guide: ByteArray, cast: ByteArray, continuity: ByteArray?): JSONObject {
        require(continuity == null) { "This transport does not support continuity references" }
        return edit(settings, prompt, guide, cast)
    }
}

internal object ArkTransport : AiTransport {
    override suspend fun get(settings: AiSettings, route: String): JSONObject {
        val bytes = AiHttp.request(URL(settings.base.trimEnd('/') + "/" + route), settings.key, null, null)
        return JSONObject(bytes.toString(Charsets.UTF_8))
    }

    override suspend fun post(settings: AiSettings, route: String, body: JSONObject): JSONObject {
        val bytes = AiHttp.request(
            URL(settings.base.trimEnd('/') + "/" + route),
            settings.key,
            body.toString().toByteArray(),
            "application/json",
            readTimeout = if (route == "chat/completions") 40_000 else 25_000
        )
        return JSONObject(bytes.toString(Charsets.UTF_8))
    }

    override suspend fun edit(settings: AiSettings, prompt: String, guide: ByteArray, cast: ByteArray): JSONObject =
        edit(settings, prompt, guide, cast, null)

    override suspend fun edit(settings: AiSettings, prompt: String, guide: ByteArray, cast: ByteArray, continuity: ByteArray?): JSONObject {
        val boundary = "LensStage-" + java.util.UUID.randomUUID()
        return JSONObject(
            AiHttp.request(
                URL(settings.base.trimEnd('/') + "/images/edits"), settings.key,
                editPayload(boundary, settings.image, prompt, guide, cast, continuity),
                "multipart/form-data; boundary=" + boundary
            ).toString(Charsets.UTF_8)
        )
    }

    internal fun editPayload(boundary: String, model: String, prompt: String, guide: ByteArray, cast: ByteArray, continuity: ByteArray?): ByteArray {
        val body = ByteArrayOutputStream()
        fun line(s: String) { body.write((s + "\r\n").toByteArray()) }
        for ((key, value) in mapOf("model" to model, "prompt" to prompt.withContinuityReference(continuity != null), "size" to "auto", "n" to "1")) {
            line("--" + boundary); line("Content-Disposition: form-data; name=\"$key\""); line(""); line(value)
        }
        for ((label, bytes) in listOfNotNull("guide" to guide, "cast" to cast, continuity?.let { "continuity" to it })) {
            val mime = if (label == "guide") "image/png" else mediaImageMime(bytes)
            val name = "$label.${mime.substringAfter('/')}"
            line("--" + boundary); line("Content-Disposition: form-data; name=\"image[]\"; filename=\"$name\"")
            line("Content-Type: $mime")
            line(""); body.write(bytes); line("")
        }
        line("--" + boundary + "--")
        return body.toByteArray()
    }

    override suspend fun download(url: String) = AiHttp.request(URL(url), null, null, null)
}

internal object AiHttp {
    private val workers = Executors.newCachedThreadPool()

    suspend fun request(
        url: URL, token: String?, data: ByteArray?, contentType: String?, readTimeout: Int = 25_000
    ): ByteArray =
        suspendCancellableCoroutine { continuation ->
            require(url.protocol == "https")
            val conn = url.openConnection() as HttpsURLConnection
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 4000
            conn.readTimeout = readTimeout
            continuation.invokeOnCancellation { workers.execute { conn.disconnect() } }
            workers.execute {
                try {
                    if (!continuation.isActive) return@execute
                    if (!token.isNullOrBlank()) {
                        conn.setRequestProperty("Authorization", "Bearer $token")
                    }
                    if (data != null) {
                        conn.requestMethod = "POST"
                        conn.doOutput = true
                        conn.setRequestProperty("Content-Type", contentType)
                        conn.setFixedLengthStreamingMode(data.size)
                        conn.outputStream.use { it.write(data) }
                    }
                    val status = conn.responseCode
                    check(status in 200..299) { "HTTP $status" }
                    val bytes = conn.inputStream.use { input ->
                        val output = ByteArrayOutputStream()
                        val buffer = ByteArray(32768)
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            require(output.size() + n <= 64 * 1024 * 1024)
                            output.write(buffer, 0, n)
                        }
                        output.toByteArray()
                    }
                    if (continuation.isActive) continuation.resume(bytes)
                } catch (e: Exception) {
                    if (continuation.isActive) continuation.resumeWithException(e)
                } finally {
                    conn.disconnect()
                }
            }
        }
}

internal fun dataUri(type: String, bytes: ByteArray) =
    "data:" + type + ";base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)
