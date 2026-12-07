package com.lensstage.app.ai

import android.content.Context
import android.util.Log
import com.lensstage.app.domain.Prop
import com.lensstage.app.domain.Still
import com.lensstage.app.domain.videoPrompts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class VideoResult(val videoPath: String?, val source: String)

internal sealed interface VideoTaskStatus {
    data object Pending : VideoTaskStatus
    data class Succeeded(val videoUrl: String) : VideoTaskStatus
    data class Failed(val reason: String) : VideoTaskStatus
}

/** Shares the first/last frame selection and local output between Seedance and Veo. */
internal class VideoGeneratorClient(
    private val transport: AiTransport = ArkTransport,
    private val pollIntervalMs: Long = 3_000L,
    private val timeoutMs: Long = 90_000L,
    private val vertex: VertexMediaClient = VertexMediaClient(),
    private val vertexTimeoutMs: Long = 480_000L,
) {
    suspend fun generate(
        ctx: Context,
        settings: AiSettings,
        frame: Still,
        props: List<Prop>,
        onProgress: (String) -> Unit = {}
    ): VideoResult = withContext(Dispatchers.IO) {
        settings.mediaUnavailableReason?.let { return@withContext VideoResult(null, "离线动态预演 · $it") }
        val useVertex = settings.mediaProvider != MediaProvider.ARK
        val reason = try {
            val result = withTimeoutOrNull(if (useVertex) vertexTimeoutMs else timeoutMs) {
                val first = readFrameBytes(ctx, frame.image, frame.guide)
                val last = frame.motion?.let { readFrameBytes(ctx, it.endImage, it.endGuide) }
                val prompts = frame.videoPrompts(props)
                val bytes = if (useVertex) {
                    val durationSeconds = if (frame.motion != null && frame.motion.analysis.durationSeconds <= 3.6f) 4 else 6
                    vertex.video(settings.vertex, prompts.second, first, last, pollIntervalMs, settings.activeVertexProxy,
                        durationSeconds = durationSeconds, onProgress = onProgress)
                } else {
                    seedance(settings, "${prompts.first} ${prompts.second}", first, last, onProgress)
                }
                ensureActive()
                require(bytes.isNotEmpty())
                val dir = frame.guide.parentFile ?: File(ctx.filesDir, "storyboard").also { it.mkdirs() }
                val name = "video-${frame.id}.${UUID.randomUUID()}"
                val temp = File(dir, "$name.pending")
                val dest = File(dir, "$name.mp4")
                temp.writeBytes(bytes)
                check(temp.renameTo(dest))
                Log.i("LensStageVideo", "Generated shot=${frame.number} bytes=${bytes.size}")
                val source = if (useVertex) "Vertex AI · Veo 真视频" else "Seedance 5s 真视频"
                VideoResult(dest.absolutePath, source)
            }
            if (result != null) return@withContext result
            "超时"
        } catch (e: CancellationException) {
            throw e
        } catch (e: SeedanceTaskFailed) {
            e.message ?: "服务不可用"
        } catch (e: Exception) {
            if (useVertex) vertexMediaFailure(e, proxy = settings.activeVertexProxy != null)
            else e.message?.takeIf { it.matches(Regex("HTTP [0-9]{3}")) } ?: "服务不可用"
        }
        VideoResult(null, "离线动态预演 · $reason")
    }

    private suspend fun seedance(
        settings: AiSettings, prompt: String, first: ByteArray, last: ByteArray?,
        onProgress: (String) -> Unit,
    ): ByteArray {
        onProgress("提交 Seedance 任务…")
        val firstUri = dataUri(mediaImageMime(first), first)
        val lastUri = last?.let { dataUri(mediaImageMime(it), it) }
        val payload = buildCreatePayload(settings, prompt, firstUri, lastUri)
        val created = transport.post(settings, "contents/generations/tasks", payload)
        val taskId = created.getString("id")
        require(taskId.isNotBlank())
        while (true) {
            onProgress("Seedance 生成中…")
            when (val status = parseTaskStatus(transport.get(settings, "contents/generations/tasks/$taskId"))) {
                is VideoTaskStatus.Succeeded -> {
                    onProgress("下载 5 秒片花…")
                    return transport.download(status.videoUrl)
                }
                is VideoTaskStatus.Failed -> throw SeedanceTaskFailed(status.reason)
                VideoTaskStatus.Pending -> delay(pollIntervalMs)
            }
        }
    }

    private class SeedanceTaskFailed(reason: String) : IllegalStateException(reason)

    private fun readFrameBytes(ctx: Context, stillRef: String?, fallbackGuide: File): ByteArray {
        if (!stillRef.isNullOrBlank()) {
            if (stillRef.startsWith("asset:")) {
                return ctx.assets.open(stillRef.removePrefix("asset:")).use { it.readBytes() }
            }
            val file = File(stillRef)
            if (file.isFile) return file.readBytes()
        }
        return fallbackGuide.readBytes()
    }

    companion object {
        internal fun buildCreatePayload(
            settings: AiSettings,
            prompt: String,
            firstFrameDataUri: String,
            lastFrameDataUri: String?
        ): JSONObject {
            val content = JSONArray()
                .put(JSONObject().put("type", "text").put("text", prompt))
                .put(
                    JSONObject()
                        .put("type", "image_url")
                        .put("image_url", JSONObject().put("url", firstFrameDataUri))
                        .put("role", "first_frame")
                )
            if (!lastFrameDataUri.isNullOrBlank()) {
                content.put(
                    JSONObject()
                        .put("type", "image_url")
                        .put("image_url", JSONObject().put("url", lastFrameDataUri))
                        .put("role", "last_frame")
                )
            }
            return JSONObject()
                .put("model", settings.video)
                .put("ratio", "adaptive")
                .put("duration", 5)
                .put("resolution", "720p")
                .put("content", content)
        }

        internal fun parseTaskStatus(json: JSONObject): VideoTaskStatus {
            val state = json.optString("status", "").lowercase()
            return when (state) {
                "succeeded" -> {
                    val contentObj = json.optJSONObject("content")
                    val videoUrl = contentObj?.optString("video_url", "").orEmpty()
                    if (videoUrl.startsWith("https://") || videoUrl.startsWith("http://")) {
                        VideoTaskStatus.Succeeded(videoUrl)
                    } else {
                        VideoTaskStatus.Failed("缺少视频地址")
                    }
                }
                "failed", "cancelled", "canceled", "expired" -> {
                    val msg = json.optJSONObject("error")?.optString("message").orEmpty().ifBlank { state }
                    VideoTaskStatus.Failed(msg)
                }
                else -> VideoTaskStatus.Pending
            }
        }
    }
}
