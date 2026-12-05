package com.lensstage.app.state

import android.content.Context
import android.util.Log
import com.lensstage.app.domain.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

data class ExportResult(
    val packId: String,
    val directory: File,
    val files: List<String>,
    val promptText: String,
    val displayPath: String
)

/** Packages white-model guides, generated stills, 10Hz camera trajectory JSON and Jimeng/Kling prompts. */
object StoryboardExporter {
    fun buildMotionJson(
        frame: Still,
        props: List<Prop>,
        packId: String,
        exportedAtIso: String
    ): String {
        val motion = frame.motion
        val lamps = JSONArray()
        for (prop in props) {
            val lamp = prop.lamp ?: continue
            lamps.put(
                JSONObject()
                    .put("id", prop.id)
                    .put("label", prop.label)
                    .put("gel", lamp.gel.name)
                    .put("gelLabel", lamp.gel.label)
                    .put("temperatureK", lamp.kelvin)
                    .put("intensityLumens", lamp.intensity.toDouble())
                    .put("position", vecJson(prop.position))
                    .put("rotation", vecJson(prop.rotation))
            )
        }

        val trajectory = JSONArray()
        val samples = motion?.samples ?: listOf(MotionSample(0L, frame.camera))
        for (sample in samples) {
            val c = sample.camera
            trajectory.put(
                JSONObject()
                    .put("tMs", sample.timeMs)
                    .put("x", round3(c.position.x))
                    .put("y", round3(c.position.y))
                    .put("z", round3(c.position.z))
                    .put("yaw", round2(c.yaw))
                    .put("pitch", round2(c.pitch))
            )
        }

        val root = JSONObject()
            .put("packId", packId)
            .put("shotNumber", frame.number)
            .put("shotId", frame.id)
            .put("exportedAt", exportedAtIso)
            .put("mode", if (motion != null) "motion" else "still")
            .put("focalMm", frame.focal)
            .put("aspectRatio", if (frame.aspectScope) "2.39:1" else "16:9")
            .put("verticalFovDeg", round2(verticalFov(frame.focal)))
            .put(
                "style",
                JSONObject()
                    .put("id", frame.style.name)
                    .put("label", frame.style.label)
                    .put("direction", frame.style.direction)
            )
            .put("script", frame.script)
            .put("lighting", lamps)
            .put("startCamera", camJson(frame.camera))
            .put("sampleRateHz", if (motion != null) 10 else 0)
            .put("durationSeconds", round2(motion?.analysis?.durationSeconds ?: 0f))

        if (motion != null) {
            val a = motion.analysis
            root.put("endCamera", camJson(motion.endCamera))
            root.put(
                "kinematics",
                JSONObject()
                    .put("primary", a.primary.name)
                    .put("secondary", a.secondary?.name ?: JSONObject.NULL)
                    .put("intensity", a.intensity.name)
                    .put("summaryZh", a.summaryZh)
                    .put("summaryEn", a.summaryEn)
                    .put("localRightMeters", round3(a.localRightMeters))
                    .put("localUpMeters", round3(a.localUpMeters))
                    .put("localForwardMeters", round3(a.localForwardMeters))
                    .put("deltaYawDegrees", round2(a.deltaYawDegrees))
                    .put("deltaPitchDegrees", round2(a.deltaPitchDegrees))
                    .put("pathLengthMeters", round3(a.pathLengthMeters))
                    .put("promptZh", a.promptZh)
                    .put("promptEn", a.promptEn)
            )
        } else {
            val (zh, en) = MotionTranslator.staticPrompts(
                frame.camera, frame.focal, frame.style, frame.script, props, frame.aspectScope
            )
            root.put(
                "kinematics",
                JSONObject()
                    .put("primary", MotionType.STATIC.name)
                    .put("secondary", JSONObject.NULL)
                    .put("intensity", MotionIntensity.SUBTLE.name)
                    .put("summaryZh", MotionType.STATIC.zh)
                    .put("summaryEn", MotionType.STATIC.en)
                    .put("promptZh", zh)
                    .put("promptEn", en)
            )
        }
        root.put("trajectory", trajectory)
        return root.toString(2)
    }

    fun buildPromptText(
        frame: Still,
        props: List<Prop>,
        files: List<String> = emptyList()
    ): String {
        val motion = frame.motion
        val (zhPrompt, enPrompt) = if (motion != null) {
            motion.analysis.promptZh to motion.analysis.promptEn
        } else {
            MotionTranslator.staticPrompts(frame.camera, frame.focal, frame.style, frame.script, props, frame.aspectScope)
        }
        val summary = motion?.analysis?.let {
            "${it.summaryZh} (${it.summaryEn}) | ${String.format(Locale.ROOT, "%.1fs", it.durationSeconds)} | ${it.sampleCount} samples @ 10Hz"
        } ?: "${MotionType.STATIC.zh} (${MotionType.STATIC.en})"

        return buildString {
            appendLine("# LensStage 分镜包 / Jimeng & Kling Storyboard Pack")
            appendLine("镜头编号: Shot ${String.format(Locale.ROOT, "%02d", frame.number)}")
            appendLine("风格定妆: ${frame.style.label} (${frame.style.name})")
            appendLine("焦段参数: ${frame.focal} mm (vFOV ${String.format(Locale.ROOT, "%.2f", verticalFov(frame.focal))}°)")
            appendLine("画幅比例: ${if (frame.aspectScope) "2.39:1 宽银幕" else "16:9"}")
            appendLine("运镜解析: $summary")
            if (files.isNotEmpty()) {
                appendLine("导出文件: ${files.joinToString(", ")}")
            }
            appendLine()
            appendLine("=== 即梦 / 可灵 中文运镜分镜提示词 ===")
            appendLine(zhPrompt)
            appendLine()
            appendLine("=== Jimeng / Kling English Camera-Motion Prompt ===")
            appendLine(enPrompt)
            appendLine()
            appendLine("=== 电影剧照机位提示词 (Still Prompt) ===")
            appendLine(frame.prompt)
        }
    }

    fun export(ctx: Context, frame: Still, props: List<Prop>): ExportResult {
        val base = ctx.getExternalFilesDir("exports") ?: File(ctx.filesDir, "exports")
        base.mkdirs()
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date())
        val shortId = frame.id.filter { it.isLetterOrDigit() }.take(6).ifEmpty { "shot" }
        val packId = String.format(Locale.ROOT, "shot%02d_%s_%s", frame.number, shortId, stamp)
        val dir = File(base, packId).apply { mkdirs() }

        val files = mutableListOf<String>()
        if (frame.guide.isFile) {
            frame.guide.copyTo(File(dir, "first_frame_guide.png"), overwrite = true)
            files.add("first_frame_guide.png")
        }
        readImageBytes(ctx, frame.image)?.let { bytes ->
            val name = "first_frame_still.${detectExtension(bytes)}"
            File(dir, name).writeBytes(bytes)
            files.add(name)
        }

        frame.motion?.let { m ->
            if (m.endGuide.isFile) {
                m.endGuide.copyTo(File(dir, "last_frame_guide.png"), overwrite = true)
                files.add("last_frame_guide.png")
            }
            readImageBytes(ctx, m.endImage)?.let { bytes ->
                val name = "last_frame_still.${detectExtension(bytes)}"
                File(dir, name).writeBytes(bytes)
                files.add(name)
            }
        }

        frame.videoPath?.let { vp ->
            val vf = File(vp)
            if (vf.isFile) {
                vf.copyTo(File(dir, "cinema_clip.mp4"), overwrite = true)
                files.add("cinema_clip.mp4")
            }
        }

        val isoFmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.ROOT).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val motionJson = buildMotionJson(frame, props, packId, isoFmt.format(Date()))
        File(dir, "camera_motion.json").writeText(motionJson, Charsets.UTF_8)
        files.add("camera_motion.json")

        val promptText = buildPromptText(frame, props, files + "jimeng_kling_prompt.txt")
        File(dir, "jimeng_kling_prompt.txt").writeText(promptText, Charsets.UTF_8)
        files.add("jimeng_kling_prompt.txt")

        Log.i("LensStageExport", "Exported pack=$packId dir=${dir.absolutePath} files=${files.size}")
        return ExportResult(
            packId = packId,
            directory = dir,
            files = files,
            promptText = promptText,
            displayPath = dir.absolutePath
        )
    }

    private fun readImageBytes(ctx: Context, ref: String?): ByteArray? {
        if (ref.isNullOrBlank()) return null
        return runCatching {
            if (ref.startsWith("asset:")) {
                ctx.assets.open(ref.removePrefix("asset:")).use { it.readBytes() }
            } else {
                File(ref).takeIf { it.isFile }?.readBytes()
            }
        }.getOrNull()
    }

    private fun detectExtension(bytes: ByteArray): String {
        val isPng = bytes.size >= 4 &&
            bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() &&
            bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte()
        return if (isPng) "png" else "jpg"
    }

    private fun vecJson(v: V3) = JSONArray().put(round3(v.x)).put(round3(v.y)).put(round3(v.z))

    private fun camJson(c: Camera) = JSONObject()
        .put("position", vecJson(c.position))
        .put("yaw", round2(c.yaw))
        .put("pitch", round2(c.pitch))

    private fun round2(v: Float) = (kotlin.math.round(v * 100.0) / 100.0)
    private fun round3(v: Float) = (kotlin.math.round(v * 1000.0) / 1000.0)
}
