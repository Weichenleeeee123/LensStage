package com.lensstage.app.ai

import android.content.Context
import android.graphics.BitmapFactory
import android.util.Base64
import com.lensstage.app.domain.Still
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

internal class ImageGeneratorClient(
    private val transport: AiTransport = ArkTransport,
    private val vertex: VertexMediaClient = VertexMediaClient(),
) {
    suspend fun generate(ctx: Context, settings: AiSettings, frame: Still, styleIndex: Int): Still =
        withContext(Dispatchers.IO) {
            val unavailable = settings.mediaUnavailableReason
            val useVertex = settings.mediaProvider != MediaProvider.ARK
            val reason = if (unavailable != null) unavailable else try {
                val timeoutSeconds = if (useVertex) 80 else 25
                val result = withTimeoutOrNull(timeoutSeconds * 1_000L) {
                    val cast = ctx.assets.open(frame.style.asset("cast")).use { it.readBytes() }
                    val guide = frame.guide.readBytes()
                    val bytes = if (useVertex) vertex.image(settings.vertex, frame.prompt, guide, cast, settings.activeVertexProxy)
                        else arkImage(settings, frame.prompt, guide, cast)
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    require(bounds.outWidth > 0 && bounds.outHeight > 0)
                    val dest = File(frame.guide.parentFile, "still-${frame.id}.img")
                    dest.writeBytes(bytes)
                    val source = if (useVertex) "Vertex AI · Gemini" else "在线生成"
                    frame.copy(image = dest.absolutePath, source = source)
                }
                if (result != null) return@withContext result
                "${timeoutSeconds} 秒超时"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (useVertex) vertexMediaFailure(e, proxy = settings.activeVertexProxy != null)
                else e.message?.takeIf { it.matches(Regex("HTTP [0-9]{3}")) } ?: "服务不可用"
            }
            val take = if (styleIndex % 2 == 0) "wide" else "close"
            frame.copy(image = "asset:" + frame.style.asset(take), source = "离线示例 · $reason")
        }

    private suspend fun arkImage(settings: AiSettings, prompt: String, guide: ByteArray, cast: ByteArray): ByteArray {
        val reply = if (settings.edits) transport.edit(settings, prompt, guide, cast) else {
            val images = JSONArray().put(dataUri("image/png", guide)).put(dataUri("image/jpeg", cast))
            transport.post(settings, "images/generations", JSONObject().put("model", settings.image)
                .put("prompt", prompt).put("size", "2560x1440").put("image", images)
                .put("response_format", "url").put("sequential_image_generation", "disabled"))
        }
        val data = reply.getJSONArray("data").getJSONObject(0)
        return if (data.has("b64_json")) Base64.decode(data.getString("b64_json"), Base64.DEFAULT)
            else transport.download(data.getString("url"))
    }
}
