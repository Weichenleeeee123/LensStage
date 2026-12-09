package com.lensstage.app.state

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import com.lensstage.app.domain.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class ExportResult(
    val packId: String,
    val directory: File,
    val files: List<String>,
    val promptText: String,
    val displayPath: String
)

data class ExportShotSummary(val number: Int, val focal: Int, val aspect: String, val motion: String)

data class LanShotDetail(
    val sequence: Int,
    val number: Int,
    val focal: Int,
    val aspect: String,
    val motion: String,
    val actionPrompt: String,
    val starred: Boolean,
    val previewRelPath: String?,
    val endPreviewRelPath: String?,
    val videoRelPath: String?,
    val promptZh: String,
    val promptEn: String,
    val promptFileRelPath: String,
    val motionJsonRelPath: String,
    val startGuideRelPath: String? = null,
    val endGuideRelPath: String? = null,
)

data class SceneExportResult(
    val directory: File,
    val zip: File,
    val manifest: File,
    val promptText: String,
    val title: String,
    val shots: List<ExportShotSummary>,
    val shotDetails: List<LanShotDetail> = emptyList(),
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
        val (zh, en) = frame.videoPrompts(props)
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
                    .put("roll", round2(c.roll))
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
        if (frame.actionPrompt.isNotBlank()) root.put("actionPrompt", frame.actionPrompt)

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
                    .put("deltaRollDegrees", round2(a.deltaRollDegrees))
                    .put("pathLengthMeters", round3(a.pathLengthMeters))
                    .put("promptZh", zh)
                    .put("promptEn", en)
            )
        } else {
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
        val (zhPrompt, enPrompt) = frame.videoPrompts(props)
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
            if (frame.actionPrompt.isNotBlank()) appendLine("单镜表演词: ${frame.actionPrompt}")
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
        val base = exportDirectory(ctx)
        val now = Date()
        val dir = createPackDirectory(base, "${shotFolder(frame.number, frame.id)}_${timestamp(now)}")
        val result = writeShotPack(dir, frame, props, isoTimestamp(now)) { ctx.assets.open(it).use { stream -> stream.readBytes() } }
        Log.i("LensStageExport", "Exported pack=${result.packId} dir=${dir.absolutePath} files=${result.files.size}")
        return result
    }

    fun exportScenePack(ctx: Context, scene: SetState, shotsOverride: List<Still>? = null): SceneExportResult =
        exportScenePack(exportDirectory(ctx), scene, shotsOverride) { ctx.assets.open(it).use { stream -> stream.readBytes() } }

    internal fun exportScenePack(
        base: File,
        scene: SetState,
        shotsOverride: List<Still>? = null,
        readAsset: (String) -> ByteArray? = { null },
    ): SceneExportResult {
        val selected = shotsOverride ?: scene.board
        require(selected.isNotEmpty())
        val now = Date()
        val dir = createPackDirectory(base, "scene_${timestamp(now)}")
        val title = scene.projects.firstOrNull { it.projectId == scene.currentProjectId }?.name
            ?: scene.script.lineSequence().firstOrNull()?.trim().orEmpty().ifBlank { "未命名场次" }
        val exportedAt = isoTimestamp(now)
        val files = mutableListOf<String>()
        val shots = JSONArray()
        val summaries = mutableListOf<ExportShotSummary>()
        val details = mutableListOf<LanShotDetail>()
        val rows = StringBuilder()
        val prompts = StringBuilder().appendLine("# $title · 分镜提示词")
        for ((index, shot) in selected.withIndex()) {
            val folder = shotFolder(index + 1, shot.id)
            val shotPack = writeShotPack(File(dir, folder), shot, scene.props, exportedAt, readAsset)
            val media = shotPack.files.associateBy { it.substringBeforeLast('.') }
            val summary = summary(shot)
            val (zh, en) = shot.videoPrompts(scene.props)
            val shotLabel = String.format(Locale.ROOT, "镜头 %02d", shot.number)
            summaries += summary
            fun relative(name: String?) = name?.let { "$folder/$it" }
            details += LanShotDetail(index + 1, shot.number, summary.focal, summary.aspect, summary.motion,
                shot.actionPrompt, shot.starred,
                relative(media["first_frame_still"] ?: media["first_frame_guide"]),
                relative(media["last_frame_still"] ?: media["last_frame_guide"]),
                relative(media["cinema_clip"]), zh, en, "$folder/jimeng_kling_prompt.txt", "$folder/camera_motion.json",
                relative(media["first_frame_guide"]), relative(media["last_frame_guide"]))
            files += shotPack.files.map { "$folder/$it" }
            prompts.appendLine()
                .appendLine("## $shotLabel · ${summary.focal} mm · ${summary.aspect}")
                .appendLine()
                .appendLine(summary.motion)
                .appendLine("单镜表演词 · ${shot.actionPrompt.ifBlank { "—" }}")
                .appendLine()
                .appendLine("### 中文").appendLine().appendLine(zh).appendLine()
                .appendLine("### English").appendLine().appendLine(en)
            shots.put(JSONObject()
                .put("sequence", index + 1)
                .put("number", shot.number)
                .put("id", shot.id)
                .put("directory", folder)
                .put("focalMm", summary.focal)
                .put("aspectRatio", summary.aspect)
                .put("style", shot.style.name)
                .put("motion", summary.motion)
                .put("actionPrompt", shot.actionPrompt)
                .put("starred", shot.starred)
                .put("files", JSONArray(shotPack.files)))
            rows.appendLine(shotRow(folder, shotLabel, summary, shot.actionPrompt, media))
        }
        val promptText = prompts.toString()
        File(dir, "storyboard_prompts.md").writeText(promptText)
        File(dir, "storyboard_sheet.html").writeText(sceneSheet(title, selected.size, rows.toString()))
        val manifest = File(dir, "scene_manifest.json").apply {
            writeText(JSONObject().put("packId", dir.name).put("exportedAt", exportedAt)
                .put("sceneId", scene.currentProjectId ?: JSONObject.NULL)
                .put("title", title).put("script", scene.script).put("shotCount", shots.length())
                .put("shots", shots).toString(2))
        }
        files += listOf("storyboard_prompts.md", "storyboard_sheet.html", manifest.name)
        return SceneExportResult(dir, zipPack(dir, files), manifest, promptText, title, summaries, details)
    }

    internal fun zipShot(pack: ExportResult): File = zipPack(pack.directory, pack.files)

    internal fun summary(frame: Still) = ExportShotSummary(
        frame.number, frame.focal, if (frame.aspectScope) "2.39:1" else "16:9",
        frame.motion?.analysis?.let { "${it.summaryZh} · ${String.format(Locale.ROOT, "%.1fs", it.durationSeconds)}" }
            ?: MotionType.STATIC.zh
    )

    private fun writeShotPack(
        dir: File,
        frame: Still,
        props: List<Prop>,
        exportedAt: String,
        readAsset: (String) -> ByteArray?,
    ): ExportResult {
        check(dir.isDirectory || dir.mkdirs())
        val files = mutableListOf<String>()
        fun writeFrame(name: String, bytes: ByteArray) {
            val content = if (frame.aspectScope) cropScopeImageIfPossible(bytes, name.endsWith(".png")) else bytes
            File(dir, name).writeBytes(content)
            files.add(name)
        }
        if (frame.guide.isFile) writeFrame("first_frame_guide.png", frame.guide.readBytes())
        readImageBytes(frame.image, readAsset)?.let { bytes ->
            writeFrame("first_frame_still.${detectExtension(bytes)}", bytes)
        }

        frame.motion?.let { m ->
            if (m.endGuide.isFile) writeFrame("last_frame_guide.png", m.endGuide.readBytes())
            readImageBytes(m.endImage, readAsset)?.let { bytes ->
                writeFrame("last_frame_still.${detectExtension(bytes)}", bytes)
            }
        }

        frame.videoPath?.let { vp ->
            val vf = File(vp)
            if (vf.isFile) {
                vf.copyTo(File(dir, "cinema_clip.mp4"), overwrite = true)
                files.add("cinema_clip.mp4")
            }
        }

        val motionJson = buildMotionJson(frame, props, dir.name, exportedAt)
        File(dir, "camera_motion.json").writeText(motionJson, Charsets.UTF_8)
        files.add("camera_motion.json")

        val promptText = buildPromptText(frame, props, files + "jimeng_kling_prompt.txt")
        File(dir, "jimeng_kling_prompt.txt").writeText(promptText, Charsets.UTF_8)
        files.add("jimeng_kling_prompt.txt")

        return ExportResult(
            packId = dir.name,
            directory = dir,
            files = files,
            promptText = promptText,
            displayPath = dir.absolutePath
        )
    }

    private fun cropScopeImageIfPossible(bytes: ByteArray, isPng: Boolean): ByteArray {
        try {
            val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return bytes
            try {
                val crop = scopeCropBounds(bitmap.width, bitmap.height) ?: return bytes
                val cropped = Bitmap.createBitmap(bitmap, 0, crop.top, bitmap.width, crop.height)
                try {
                    val output = ByteArrayOutputStream()
                    val format = if (isPng) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
                    return if (cropped.compress(format, 92, output)) output.toByteArray() else bytes
                } finally {
                    if (cropped !== bitmap) cropped.recycle()
                }
            } finally {
                bitmap.recycle()
            }
        } catch (_: Throwable) {
            return bytes
        }
    }

    private fun exportDirectory(ctx: Context): File = ctx.getExternalFilesDir("exports") ?: File(ctx.filesDir, "exports")

    private fun createPackDirectory(base: File, name: String): File {
        check(base.isDirectory || base.mkdirs())
        val preferred = File(base, name)
        if (preferred.mkdir()) return preferred
        return File(base, "${name}_${UUID.randomUUID().toString().take(8)}").also { check(it.mkdir()) }
    }

    private fun shotFolder(sequence: Int, id: String): String {
        val shortId = id.filter { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' }.take(6).ifEmpty { "shot" }
        return String.format(Locale.ROOT, "shot%02d_%s", sequence, shortId)
    }

    private fun timestamp(now: Date): String = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(now)

    private fun isoTimestamp(now: Date): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.ROOT).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }.format(now)

    private fun zipPack(directory: File, files: List<String>): File {
        val archive = File(directory.parentFile, "${directory.name}.zip")
        val pending = File(directory.parentFile, "${directory.name}.zip.pending")
        ZipOutputStream(pending.outputStream().buffered()).use { zip ->
            for (relative in files) {
                zip.putNextEntry(ZipEntry(relative))
                File(directory, relative).inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
        Files.move(pending.toPath(), archive.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        return archive
    }

    private fun readImageBytes(ref: String?, readAsset: (String) -> ByteArray?): ByteArray? {
        if (ref.isNullOrBlank()) return null
        return runCatching {
            if (ref.startsWith("asset:")) {
                readAsset(ref.removePrefix("asset:"))
            } else {
                File(ref).takeIf { it.isFile }?.readBytes()
            }
        }.getOrNull()
    }

    private fun shotRow(
        folder: String, label: String, shot: ExportShotSummary, action: String, media: Map<String, String>,
    ): String {
        val first = media["first_frame_still"] ?: media["first_frame_guide"]
        val last = media["last_frame_still"] ?: media["last_frame_guide"]
        val video = media["cinema_clip"]
        return buildString {
            append("<tr><th scope=\"row\">$label</th><td class=\"preview\">")
            if (video != null) {
                val poster = first?.let { " poster=\"$folder/$it\"" }.orEmpty()
                append("<video controls preload=\"metadata\" src=\"$folder/$video\"$poster aria-label=\"$label 成片\"></video>")
            } else if (first != null) append("<img loading=\"lazy\" src=\"$folder/$first\" alt=\"$label 首帧\">")
            if (last != null) append("<img loading=\"lazy\" src=\"$folder/$last\" alt=\"$label 尾帧\">")
            if (first == null && last == null && video == null) append("—")
            append("</td><td>${shot.focal} mm<br>${shot.aspect}</td><td>${htmlEscape(shot.motion)}</td>")
            append("<td>${htmlEscape(action.ifBlank { "—" })}</td>")
            append("<td><a href=\"$folder/jimeng_kling_prompt.txt\">提示词</a><br>")
            append("<a href=\"$folder/camera_motion.json\">运镜</a></td></tr>")
        }
    }

    private fun sceneSheet(title: String, shotCount: Int, rows: String): String = """
        <!doctype html>
        <html lang="zh-CN">
        <meta charset="utf-8">
        <meta name="viewport" content="width=device-width, initial-scale=1">
        <title>${htmlEscape(title)} · LensStage 造景台分镜表</title>
        <style>
        :root {
          color-scheme: dark;
          --bg: #09090b; --card: #111115; --line: rgba(255,255,255,0.09);
          --ink: #f5f5f7; --soft: #b8b8c2; --muted: #7e7e8a;
          font-family: "PingFang SC","HarmonyOS Sans SC","Microsoft YaHei UI",-apple-system,sans-serif;
        }
        * { box-sizing: border-box; }
        body { margin: 0; background: var(--bg); color: var(--ink); line-height: 1.55; }
        main { max-width: 1200px; margin: 0 auto; padding: clamp(20px,4vw,48px) clamp(16px,3vw,32px); }
        header { display: flex; flex-wrap: wrap; align-items: flex-end; justify-content: space-between; gap: 16px; padding-bottom: 20px; border-bottom: 1px solid var(--line); }
        .brand { font-size: 12px; letter-spacing: 0.12em; color: var(--muted); text-transform: uppercase; margin-bottom: 8px; }
        h1 { font-size: clamp(24px,3.6vw,38px); line-height: 1.18; margin: 0; letter-spacing: -0.02em; }
        p { color: var(--soft); margin: 8px 0 0; font-size: 14px; }
        a.pill { display: inline-flex; align-items: center; padding: 8px 16px; border-radius: 999px; background: #18181d; border: 1px solid var(--line); color: var(--ink); text-decoration: none; font-size: 13.5px; font-weight: 600; }
        a.pill:hover { background: #24242c; }
        .sheet { overflow-x: auto; margin-top: 24px; background: var(--card); border: 1px solid var(--line); border-radius: 18px; }
        table { border-collapse: collapse; width: 100%; text-align: left; }
        th, td { border-bottom: 1px solid var(--line); padding: 14px 16px; vertical-align: top; overflow-wrap: anywhere; font-size: 14px; }
        thead { background: rgba(255,255,255,0.04); color: var(--muted); font-size: 12.5px; }
        tbody tr:last-child th, tbody tr:last-child td { border-bottom: 0; }
        tbody th, td:nth-child(3) { white-space: nowrap; font-variant-numeric: tabular-nums; }
        .preview { width: clamp(190px,32vw,360px); }
        img, video { display: block; width: 100%; min-width: 150px; border-radius: 10px; background: #050507; border: 1px solid var(--line); }
        .preview :nth-child(2) { margin-top: 8px; }
        td a { display: inline-block; padding: 4px 10px; margin: 2px 0; border-radius: 999px; background: rgba(255,255,255,0.06); color: var(--soft); text-decoration: none; font-size: 12.5px; }
        td a:hover { background: rgba(255,255,255,0.14); color: #fff; }
        </style>
        <main>
        <header>
          <div>
            <div class="brand">LENSSTAGE · 造景台离线分镜表</div>
            <h1>${htmlEscape(title)}</h1>
            <p>共 $shotCount 镜 · 打开对应镜头目录即可获取全部剧照、白模与运镜参数</p>
          </div>
          <a class="pill" href="storyboard_prompts.md">查看全部提示词 (.md)</a>
        </header>
        <div class="sheet"><table>
        <thead><tr><th>镜头</th><th>画面</th><th>焦段与画幅</th><th>运镜</th><th>单镜表演词</th><th>附件</th></tr></thead>
        <tbody>$rows</tbody>
        </table></div>
        </main>
        </html>
    """.trimIndent()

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
        .put("roll", round2(c.roll))

    private fun round2(v: Float) = (kotlin.math.round(v * 100.0) / 100.0)
    private fun round3(v: Float) = (kotlin.math.round(v * 1000.0) / 1000.0)
}

internal fun htmlEscape(value: String): String = value.replace("&", "&amp;").replace("<", "&lt;")
    .replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;")
