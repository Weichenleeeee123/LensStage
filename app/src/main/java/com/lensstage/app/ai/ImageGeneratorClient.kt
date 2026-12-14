package com.lensstage.app.ai

import android.content.Context
import android.graphics.BitmapFactory
import com.lensstage.app.domain.AuxReferenceMode
import com.lensstage.app.domain.Still
import com.lensstage.app.domain.Style
import com.lensstage.app.domain.withAuxiliaryReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Base64

private const val VERTEX_MAX_ATTEMPTS = 3

internal class ImageGeneratorClient(
    private val transport: AiTransport = ArkTransport,
    private val vertex: VertexMediaClient = VertexMediaClient(),
    private val retryDelayMs: (Int) -> Long = { attempt -> 6_000L * attempt },
) {
    suspend fun generate(
        ctx: Context,
        settings: AiSettings,
        frame: Still,
        castOverridePath: String? = null,
        continuityRefPath: String? = null,
        @Suppress("UNUSED_PARAMETER") builtInCastStyle: Style? = null,
        outputId: String = frame.id,
    ): Still =
        withContext(Dispatchers.IO) {
            val unavailable = settings.mediaUnavailableReason
            val useVertex = settings.mediaProvider != MediaProvider.ARK
            val useTrial = settings.mediaProvider == MediaProvider.TRIAL
            val reason = if (unavailable != null) unavailable else try {
                val timeoutSeconds = when (settings.mediaProvider) {
                    MediaProvider.ARK -> 25
                    MediaProvider.TRIAL -> 80
                    MediaProvider.VERTEX, MediaProvider.VERTEX_PROXY -> 120
                }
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
        settings: AiSettings,
        frame: Still,
        castOverridePath: String?,
        continuityRefPath: String?,
        @Suppress("UNUSED_PARAMETER") builtInCastStyle: Style? = null,
        readAsset: (String) -> ByteArray,
    ): ByteArray {
        val continuity = continuityRefPath?.let { path ->
            runCatching {
                if (path.startsWith("asset:")) readAsset(path.removePrefix("asset:"))
                else File(path).takeIf(File::isFile)?.readBytes()
            }.getOrNull()?.takeIf { it.isNotEmpty() }
        }
        val customCast = if (continuity == null) {
            castOverridePath?.let(::File)
                ?.takeIf { it.isFile && it.length() > 0L }
                ?.let { padCastReference(it.readBytes()) }
                ?.takeIf { it.isNotEmpty() }
        } else {
            null
        }
        val pose = if (continuity == null && customCast == null) {
            frame.poseFile?.takeIf { it.isFile && it.length() > 0L }?.readBytes()
        } else {
            null
        }
        val (mode, auxiliary, auxLabel) = when {
            continuity != null -> Triple(AuxReferenceMode.CONTINUITY, continuity, "continuity")
            customCast != null -> Triple(AuxReferenceMode.CUSTOM_CAST, customCast, "cast")
            pose != null -> Triple(AuxReferenceMode.POSE_MAP, pose, "pose")
            else -> Triple(AuxReferenceMode.NONE, null, "reference")
        }
        val prompt = frame.prompt.withAuxiliaryReference(mode)
        val guide = frame.guide.readBytes()
        return when (settings.mediaProvider) {
            MediaProvider.TRIAL -> vertex.image(
                settings.vertex, prompt, guide, auxiliary, proxy = null,
                trialBase = settings.activeTrialBase, trialClientId = settings.trialClientId,
            )
            MediaProvider.VERTEX, MediaProvider.VERTEX_PROXY -> withVertexRateLimitRetry {
                vertex.image(settings.vertex, prompt, guide, auxiliary, settings.activeVertexProxy)
            }
            MediaProvider.ARK -> arkImage(settings, prompt, guide, auxiliary, auxLabel)
        }
    }

    private suspend fun <T> withVertexRateLimitRetry(block: suspend () -> T): T {
        var attempt = 1
        while (true) {
            try {
                return block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (attempt >= VERTEX_MAX_ATTEMPTS || e.message?.trim() != "HTTP 429") throw e
                val waitMs = retryDelayMs(attempt)
                if (waitMs > 0L) delay(waitMs)
                attempt++
            }
        }
    }

    private suspend fun arkImage(
        settings: AiSettings,
        prompt: String,
        guide: ByteArray,
        auxiliary: ByteArray?,
        auxiliaryLabel: String,
    ): ByteArray {
        fun imageUri(mime: String, bytes: ByteArray) = "data:$mime;base64,${Base64.getEncoder().encodeToString(bytes)}"
        val reply = if (settings.edits) {
            transport.editImage(settings, prompt, guide, auxiliary, auxiliaryLabel)
        } else {
            val images = JSONArray().put(imageUri("image/png", guide))
            if (auxiliary != null && auxiliary.isNotEmpty()) {
                images.put(imageUri(mediaImageMime(auxiliary), auxiliary))
            }
            transport.post(
                settings,
                "images/generations",
                JSONObject().put("model", settings.image)
                    .put("prompt", prompt).put("size", "2560x1440").put("image", images)
                    .put("response_format", "url").put("sequential_image_generation", "disabled"),
            )
        }
        val data = reply.getJSONArray("data").getJSONObject(0)
        return if (data.has("b64_json")) Base64.getMimeDecoder().decode(data.getString("b64_json"))
        else transport.download(data.getString("url"))
    }
}
