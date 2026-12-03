package com.lensstage.app.ai

import android.content.Context
import android.util.Log
import com.lensstage.app.domain.MotionTranslator
import com.lensstage.app.domain.Prop
import com.lensstage.app.domain.Still
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class VideoResult(val videoPath: String?, val source: String)

internal sealed interface VideoTaskStatus {
    data object Pending : VideoTaskStatus
    data class Succeeded(val videoUrl: String) : VideoTaskStatus
    data class Failed(val reason: String) : VideoTaskStatus
}

/** Async Ark Seedance video generation client (first-frame & first+last-frame I2V with offline fallback). */
internal class VideoGeneratorClient(
    private val transport: AiTransport = ArkTransport,
    private val pollIntervalMs: Long = 3_000L,
    private val timeoutMs: Long = 90_000L
) {
    suspend fun generate(
        ctx: Context,
        settings: AiSettings,
        frame: Still,
        props: List<Prop>,
        onProgress: (String) -> Unit = {}
    ): VideoResult = withContext(Dispatchers.IO) {
        if (settings.key.isBlank()) {
            return@withContext VideoResult(null, "离线动态预演 · 无 Key")
        }
        var reason = "服务不可用"
        try {
            val res = withTimeoutOrNull(timeoutMs) {
                onProgress("提交 Seedance 任务…")
                val firstBytes = readFrameBytes(ctx, frame.image, frame.guide)
                val firstMime = detectMime(firstBytes)
                val firstUri = dataUri(firstMime, firstBytes)

                val lastUri = frame.motion?.let { m ->
                    val lastBytes = readFrameBytes(ctx, m.endImage, m.endGuide)
                    dataUri(detectMime(lastBytes), lastBytes)
                }

                val prompt = frame.motion?.analysis?.let { "${it.promptZh} ${it.promptEn}" }
                    ?: MotionTranslator.staticPrompts(
                        frame.camera, frame.focal, frame.style, frame.script, props, frame.aspectScope
                    ).let { "${it.first} ${it.second}" }

                val payload = buildCreatePayload(settings, prompt, firstUri, lastUri)
                val created = transport.post(settings, "contents/generations/tasks", payload)
                val taskId = created.getString("id")
                require(taskId.isNotBlank())

                while (true) {
                    onProgress("Seedance 生成中…")
                    val statusJson = transport.get(settings, "contents/generations/tasks/$taskId")
                    when (val status = parseTaskStatus(statusJson)) {
                        is VideoTaskStatus.Succeeded -> {
                            onProgress("下载 5 秒片花…")
                            val mp4Bytes = transport.download(status.videoUrl)
                            require(mp4Bytes.isNotEmpty())
                            val dir = frame.guide.parentFile ?: File(ctx.filesDir, "storyboard").also { it.mkdirs() }
                            val temp = File(dir, "video-${frame.id}.pending")
                            val dest = File(dir, "video-${frame.id}.mp4")
                            temp.writeBytes(mp4Bytes)
                            check(temp.renameTo(dest))
                            Log.i("LensStageVideo", "Generated shot=${frame.number} bytes=${mp4Bytes.size}")
                            return@withTimeoutOrNull VideoResult(dest.absolutePath, "Seedance 5s 真视频")
                        }
                        is VideoTaskStatus.Failed -> {
                            return@withTimeoutOrNull VideoResult(null, "离线动态预演 · ${status.reason}")
                        }
                        VideoTaskStatus.Pending -> {
                            delay(pollIntervalMs)
                        }
                    }
                }
                @Suppress("UNREACHABLE_CODE")
                VideoResult(null, "离线动态预演 · 终止")
            }
            if (res != null) return@withContext res
            reason = "超时"
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("LensStageVideo", "Seedance generation fallback", e)
            reason = e.message?.takeIf { it.matches(Regex("HTTP [0-9]{3}")) } ?: "服务不可用"
        }
        VideoResult(null, "离线动态预演 · $reason")
    }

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

    private fun detectMime(bytes: ByteArray): String {
        val isPng = bytes.size >= 4 &&
            bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() &&
            bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte()
        return if (isPng) "image/png" else "image/jpeg"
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
