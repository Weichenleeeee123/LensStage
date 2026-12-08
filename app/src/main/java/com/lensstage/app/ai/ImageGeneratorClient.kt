package com.lensstage.app.ai

import android.content.Context
import android.graphics.BitmapFactory
import com.lensstage.app.domain.CONTINUITY_DIRECTION
import com.lensstage.app.domain.Still
import com.lensstage.app.domain.Style
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Base64

internal class ImageGeneratorClient(
    private val transport: AiTransport = ArkTransport,
    private val vertex: VertexMediaClient = VertexMediaClient(),
) {
    suspend fun generate(
        ctx: Context, settings: AiSettings, frame: Still,
        castOverridePath: String? = null, continuityRefPath: String? = null,
        builtInCastStyle: Style? = null,
        outputId: String = frame.id,
    ): Still =
        withContext(Dispatchers.IO) {
            val unavailable = settings.mediaUnavailableReason
            val useVertex = settings.mediaProvider != MediaProvider.ARK
            val useTrial = settings.mediaProvider == MediaProvider.TRIAL
            val reason = if (unavailable != null) unavailable else try {
                val timeoutSeconds = if (useVertex) 80 else 25
                val result = withTimeoutOrNull(timeoutSeconds * 1_000L) {
                    val bytes = render(settings, frame, castOverridePath, continuityRefPath, builtInCastStyle) { path ->
                        ctx.assets.open(path).use { it.readBytes() }
                    }
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    require(bounds.outWidth > 0 && bounds.outHeight > 0)
                    val dest = File(frame.guide.parentFile, "still-$outputId.img")
                    dest.writeBytes(bytes)
                    val source = when {
                        useTrial -> "免费体验 · Gemini"
                        useVertex -> "Vertex AI · Gemini"
                        else -> "在线生成"
                    }
                    frame.copy(image = dest.absolutePath, source = source)
                }
                if (result != null) return@withContext result
                "${timeoutSeconds} 秒超时"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (useVertex) vertexMediaFailure(e, proxy = settings.activeVertexProxy != null, trial = useTrial)
                else e.message?.takeIf { it.matches(Regex("HTTP [0-9]{3}")) } ?: "服务不可用"
            }
            frame.copy(image = frame.guide.absolutePath, source = "离线实拍 · $reason")
        }

    internal suspend fun render(
        settings: AiSettings, frame: Still, castOverridePath: String?, continuityRefPath: String?,
        builtInCastStyle: Style? = null,
        readAsset: (String) -> ByteArray,
    ): ByteArray {
        val cast = castOverridePath?.let(::File)?.takeIf(File::isFile)?.readBytes()
            ?: readAsset((builtInCastStyle ?: frame.style).asset("cast"))
        val continuity = continuityRefPath?.let { path ->
            runCatching {
                if (path.startsWith("asset:")) readAsset(path.removePrefix("asset:"))
                else File(path).takeIf(File::isFile)?.readBytes()
            }.getOrNull()
        }
        val prompt = frame.prompt.withContinuityReference(continuity != null)
        val guide = frame.guide.readBytes()
        return when (settings.mediaProvider) {
            MediaProvider.TRIAL -> vertex.image(
                settings.vertex, prompt, guide, cast, proxy = null, continuity = continuity,
                trialBase = settings.activeTrialBase, trialClientId = settings.trialClientId,
            )
            MediaProvider.VERTEX, MediaProvider.VERTEX_PROXY ->
                vertex.image(settings.vertex, prompt, guide, cast, settings.activeVertexProxy, continuity)
            MediaProvider.ARK -> arkImage(settings, prompt, guide, cast, continuity)
        }
    }

    private suspend fun arkImage(settings: AiSettings, prompt: String, guide: ByteArray, cast: ByteArray, continuity: ByteArray?): ByteArray {
        fun imageUri(mime: String, bytes: ByteArray) = "data:$mime;base64,${Base64.getEncoder().encodeToString(bytes)}"
        val reply = if (settings.edits) transport.edit(settings, prompt, guide, cast, continuity) else {
            val images = JSONArray().put(imageUri("image/png", guide)).put(imageUri(mediaImageMime(cast), cast))
            if (continuity != null) images.put(imageUri(mediaImageMime(continuity), continuity))
            transport.post(settings, "images/generations", JSONObject().put("model", settings.image)
                .put("prompt", prompt).put("size", "2560x1440").put("image", images)
                .put("response_format", "url").put("sequential_image_generation", "disabled"))
        }
        val data = reply.getJSONArray("data").getJSONObject(0)
        return if (data.has("b64_json")) Base64.getMimeDecoder().decode(data.getString("b64_json"))
            else transport.download(data.getString("url"))
    }
}

internal fun String.withContinuityReference(present: Boolean) = when {
    present && !contains(CONTINUITY_DIRECTION) -> "$this $CONTINUITY_DIRECTION".trim()
    !present && contains(CONTINUITY_DIRECTION) -> replace(" $CONTINUITY_DIRECTION", "").replace(CONTINUITY_DIRECTION, "").trim()
    else -> this
}
