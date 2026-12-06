package com.lensstage.app.state

import android.content.Context
import android.util.Log
import com.lensstage.app.ai.ImageGeneratorClient
import com.lensstage.app.audio.SoundCue
import com.lensstage.app.audio.StudioAudio
import com.lensstage.app.domain.*
import com.lensstage.app.render.Guide
import com.lensstage.app.render.Shutter
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/** Generation belongs to the film project and continues when a spatial window is closed. */
internal object FilmProduction {
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private val shotSeq = AtomicInteger(0)
    internal data class VideoWork(val active: Boolean, val message: String)
    private val mutableVideo = MutableStateFlow<Map<String, VideoWork>>(emptyMap())
    internal val videoWork = mutableVideo.asStateFlow()

    internal fun allocateShotNumber(board: List<Still>): Int {
        val floor = board.maxOfOrNull { it.number } ?: 0
        return shotSeq.updateAndGet { cur -> maxOf(cur, floor) + 1 }
    }

    internal fun resetShotSequenceForTest(value: Int = 0) {
        shotSeq.set(value)
    }

    fun expose(ctx: Context,snap: SetState,pressed: Long,onGuide: (String)->Unit) {
        val settings=LensStageStore.config
        val number = allocateShotNumber(LensStageStore.state.value.board)
        LensStageStore.triggerFlash()
        StudioAudio.play(ctx, SoundCue.SHUTTER)
        scope.launch {
            var pending: Still? = null
            try {
                val guide=Shutter.shoot(ctx,snap,pressed)
                val id=guide.file.nameWithoutExtension.removePrefix("guide-")
                val anchor = snap.continuityAnchorPath()
                val frame=Still(id,number,snap.focal,snap.style,snap.script,
                    snap.camera,snap.exposurePrompt(anchor),
                    guide.file,guide.millis,aspectScope=snap.aspectScope)
                LensStageStore.publish(frame)
                pending = frame
                onGuide("${guide.millis.toInt()} ms")
                val completed=ImageGeneratorClient().generate(ctx,settings,frame,snap.castImagePath,anchor,snap.builtInCastStyle)
                withContext(Dispatchers.IO) { save(completed) }
                LensStageStore.publish(completed)
                Log.i("LensStageBoard","Ready shot=${frame.number} source=${completed.source}")
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                Log.e("LensStageBoard","Capture could not be completed",e)
                val frame = pending
                if (frame == null) onGuide("快门失败")
                else LensStageStore.publish(frame.copy(source="保存失败 · 白模可查看"))
            }
        }
    }

    fun exposeMotion(
        ctx: Context,
        startSnap: SetState,
        endSnap: SetState,
        startGuide: Guide,
        endGuide: Guide,
        samples: List<MotionSample>,
        analysis: MotionAnalysis,
        onReady: (String) -> Unit
    ) {
        val settings = LensStageStore.config
        val boardSnapshot = LensStageStore.state.value.board
        val number = allocateShotNumber(boardSnapshot)
        val id = startGuide.file.nameWithoutExtension.removePrefix("guide-")
        val anchor = startSnap.continuityAnchorPath()
        val clip = MotionClip(samples, analysis, endSnap.camera, endGuide.file)
        val pending = Still(
            id = id,
            number = number,
            focal = startSnap.focal,
            style = startSnap.style,
            script = startSnap.script,
            camera = startSnap.camera,
            prompt = startSnap.exposurePrompt(anchor),
            guide = startGuide.file,
            millis = startGuide.millis,
            motion = clip,
            aspectScope = startSnap.aspectScope
        )
        LensStageStore.publish(pending)
        onReady("${analysis.summaryZh} (${samples.size}帧)")
        Log.i(
            "LensStageMotion",
            "Recorded shot=$number samples=${samples.size} primary=${analysis.primary} secondary=${analysis.secondary} intensity=${analysis.intensity} startMs=${startGuide.millis.toInt()} endMs=${endGuide.millis.toInt()}"
        )
        scope.launch {
            try {
                val client = ImageGeneratorClient()
                val endSeed = pending.copy(
                    id = "$id-end",
                    camera = endSnap.camera,
                    guide = endGuide.file,
                    millis = endGuide.millis
                )
                val completed = generateMotionFrames(pending, endSeed, startSnap, endSnap) { frame, cast, continuity ->
                    client.generate(ctx, settings, frame, cast, continuity, startSnap.builtInCastStyle)
                }
                withContext(Dispatchers.IO) { save(completed) }
                LensStageStore.publish(completed)
                Log.i("LensStageBoard", "Ready motion shot=$number source=${completed.source}")
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                Log.e("LensStageBoard", "Motion capture could not be completed", e)
                LensStageStore.publish(pending.copy(source = "保存失败 · 白模可查看"))
            }
        }
    }

    internal suspend fun generateMotionFrames(
        start: Still, end: Still, startSnap: SetState, endSnap: SetState,
        generate: suspend (Still, String?, String?) -> Still,
    ): Still {
        val completedStart = generate(start, startSnap.castImagePath, startSnap.continuityAnchorPath())
        val continuity = completedStart.generatedReferencePath()
        val endDirection = endSnap.copy(style = startSnap.style, castImagePath = startSnap.castImagePath,
            customStylePrompt = startSnap.customStylePrompt, aspectScope = startSnap.aspectScope, builtInCastStyle = startSnap.builtInCastStyle)
        val completedEnd = generate(end.copy(prompt = endDirection.exposurePrompt(continuity)), startSnap.castImagePath, continuity)
        return completedStart.copy(motion = start.motion?.copy(endImage = completedEnd.image, endSource = completedEnd.source))
    }

    fun generateVideo(ctx: Context, frame: Still, props: List<Prop>) {
        if (mutableVideo.value[frame.id]?.active == true) return
        val settings = LensStageStore.config
        fun status(active: Boolean, message: String) {
            mutableVideo.update { it + (frame.id to VideoWork(active, message)) }
        }
        status(true, "正在提交${settings.mediaProvider.videoName}任务…")
        scope.launch {
            try {
                val result = com.lensstage.app.ai.VideoGeneratorClient().generate(ctx, settings, frame, props) {
                    status(true, it)
                }
                if (result.videoPath != null) {
                    val updated = frame.copy(videoPath = result.videoPath, videoSource = result.source)
                    withContext(Dispatchers.IO) { save(updated) }
                    LensStageStore.publish(updated)
                    mutableVideo.update { it - frame.id }
                } else {
                    status(false, result.source.removePrefix("离线动态预演 · "))
                }
            } catch (e: CancellationException) {
                mutableVideo.update { it - frame.id }
                throw e
            } catch (e: Exception) {
                Log.e("LensStageVideo", "Storyboard video could not be saved", e)
                status(false, "动态视频保存失败")
            }
        }
    }

    private fun save(f: Still) {
        val p=f.camera.position
        val doc=JSONObject().put("number",f.number).put("id",f.id).put("mm",f.focal).put("style",f.style.name)
            .put("script",f.script).put("prompt",f.prompt).put("guide",f.guide.name).put("millis",f.millis)
            .put("image",f.image).put("source",f.source).put("x",p.x).put("y",p.y).put("z",p.z)
            .put("yaw",f.camera.yaw).put("pitch",f.camera.pitch).put("aspectScope",f.aspectScope)
            .put("videoPath", f.videoPath).put("videoSource", f.videoSource)
        f.motion?.let { m ->
            val a = m.analysis
            val ep = m.endCamera.position
            val samplesJson = JSONArray()
            for (s in m.samples) {
                samplesJson.put(
                    JSONObject().put("t", s.timeMs)
                        .put("x", s.camera.position.x).put("y", s.camera.position.y).put("z", s.camera.position.z)
                        .put("yaw", s.camera.yaw).put("pitch", s.camera.pitch)
                )
            }
            val analysisJson = JSONObject()
                .put("primary", a.primary.name)
                .put("secondary", a.secondary?.name)
                .put("intensity", a.intensity.name)
                .put("durationSeconds", a.durationSeconds)
                .put("sampleCount", a.sampleCount)
                .put("localRightMeters", a.localRightMeters)
                .put("localUpMeters", a.localUpMeters)
                .put("localForwardMeters", a.localForwardMeters)
                .put("deltaYawDegrees", a.deltaYawDegrees)
                .put("deltaPitchDegrees", a.deltaPitchDegrees)
                .put("pathLengthMeters", a.pathLengthMeters)
                .put("summaryZh", a.summaryZh)
                .put("summaryEn", a.summaryEn)
                .put("promptZh", a.promptZh)
                .put("promptEn", a.promptEn)
            val motionJson = JSONObject()
                .put("endGuide", m.endGuide.name)
                .put("endImage", m.endImage)
                .put("endSource", m.endSource)
                .put("endX", ep.x).put("endY", ep.y).put("endZ", ep.z)
                .put("endYaw", m.endCamera.yaw).put("endPitch", m.endCamera.pitch)
                .put("samples", samplesJson)
                .put("analysis", analysisJson)
            doc.put("motion", motionJson)
        }
        val dir=f.guide.parentFile
        val temp=File(dir,f.id+".pending")
        temp.writeText(doc.toString())
        check(temp.renameTo(File(dir,f.id+".json")))
    }

    fun restore(ctx: Context) {
        val dir=File(ctx.filesDir,"storyboard")
        val shots = mutableListOf<Still>()
        for (file in dir.listFiles { f -> f.extension=="json" }.orEmpty()) {
            runCatching {
                val d=JSONObject(file.readText())
                fun v(k: String)=d.getDouble(k).toFloat()
                val c=Camera(V3(v("x"),v("y"),v("z")),v("yaw"),v("pitch"))
                val guide=File(dir,d.getString("guide"))
                val still=d.getString("image")
                val motion = d.optJSONObject("motion")?.let { m ->
                    val endGuide = File(dir, m.getString("endGuide"))
                    val endImg = m.optString("endImage").takeIf { it.isNotBlank() }
                    if (!endGuide.isFile) return@let null
                    val endCam = Camera(
                        V3(m.getDouble("endX").toFloat(), m.getDouble("endY").toFloat(), m.getDouble("endZ").toFloat()),
                        m.getDouble("endYaw").toFloat(), m.getDouble("endPitch").toFloat()
                    )
                    val sArr = m.getJSONArray("samples")
                    val samples = List(sArr.length()) { idx ->
                        val so = sArr.getJSONObject(idx)
                        MotionSample(
                            so.getLong("t"),
                            Camera(
                                V3(so.getDouble("x").toFloat(), so.getDouble("y").toFloat(), so.getDouble("z").toFloat()),
                                so.getDouble("yaw").toFloat(), so.getDouble("pitch").toFloat()
                            )
                        )
                    }
                    val aj = m.getJSONObject("analysis")
                    val analysis = MotionAnalysis(
                        primary = MotionType.valueOf(aj.getString("primary")),
                        secondary = aj.optString("secondary").takeIf { it.isNotBlank() && it != "null" }?.let(MotionType::valueOf),
                        intensity = MotionIntensity.valueOf(aj.getString("intensity")),
                        durationSeconds = aj.getDouble("durationSeconds").toFloat(),
                        sampleCount = aj.getInt("sampleCount"),
                        localRightMeters = aj.getDouble("localRightMeters").toFloat(),
                        localUpMeters = aj.getDouble("localUpMeters").toFloat(),
                        localForwardMeters = aj.getDouble("localForwardMeters").toFloat(),
                        deltaYawDegrees = aj.getDouble("deltaYawDegrees").toFloat(),
                        deltaPitchDegrees = aj.getDouble("deltaPitchDegrees").toFloat(),
                        pathLengthMeters = aj.getDouble("pathLengthMeters").toFloat(),
                        summaryZh = aj.getString("summaryZh"),
                        summaryEn = aj.getString("summaryEn"),
                        promptZh = aj.getString("promptZh"),
                        promptEn = aj.getString("promptEn")
                    )
                    MotionClip(samples, analysis, endCam, endGuide, endImg, m.optString("endSource", "离线示例"))
                }
                if(guide.isFile && (still.startsWith("asset:") || File(still).isFile)) {
                    val vp = d.optString("videoPath").takeIf { it.isNotBlank() && File(it).isFile }
                    val vs = if (vp != null) d.optString("videoSource").takeIf { it.isNotBlank() } else null
                    val restored = Still(d.getString("id"),d.getInt("number"),d.getInt("mm"),
                        Style.valueOf(d.getString("style")),d.getString("script"),c,d.getString("prompt"),
                        guide,d.getDouble("millis"),still,d.getString("source"),motion,
                        d.optBoolean("aspectScope", false), vp, vs)
                    shotSeq.accumulateAndGet(restored.number, ::maxOf)
                    shots += restored
                }
            }.onFailure { Log.w("LensStageBoard","Unreadable shot metadata: ${file.name}") }
        }
        LensStageStore.restoreShotHistory(shots)
    }
}

internal fun Still.generatedReferencePath(): String? = image?.takeIf { path ->
    path.isNotBlank() && path != guide.absolutePath && (path.startsWith("asset:") || File(path).isFile)
}

internal fun SetState.continuityAnchorPath(): String? = anchorShotId?.let { id ->
    (board + archivedShots).firstOrNull { it.id == id }?.generatedReferencePath()
}

internal fun SetState.exposurePrompt(continuity: String?): String = filmPrompt(
    props, camera, focal, style, script, aspectScope,
    customStylePrompt.ifBlank {
        if (castImagePath?.let(::File)?.isFile == true) "Match the cast reference for appearance and wardrobe; take visual direction from the scene description."
        else builtInCastStyle?.direction.orEmpty()
    },
    hasContinuityAnchor = continuity != null,
)
