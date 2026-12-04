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
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/** Generation belongs to the film project and continues when a spatial window is closed. */
internal object FilmProduction {
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private val shotSeq = AtomicInteger(0)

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
                val board=LensStageStore.state.value.board
                val frame=Still(id,number,snap.focal,snap.style,snap.script,
                    snap.camera,filmPrompt(snap.props,snap.camera,snap.focal,snap.style,snap.script,snap.aspectScope),
                    guide.file,guide.millis,aspectScope=snap.aspectScope)
                LensStageStore.publish(frame)
                pending = frame
                onGuide("${guide.millis.toInt()} ms")
                val completed=ImageGeneratorClient().generate(ctx,settings,frame,board.count { it.style==frame.style })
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
        val startPrompt = filmPrompt(startSnap.props, startSnap.camera, startSnap.focal, startSnap.style, startSnap.script, startSnap.aspectScope)
        val endPrompt = filmPrompt(endSnap.props, endSnap.camera, endSnap.focal, endSnap.style, endSnap.script, startSnap.aspectScope)
        val clip = MotionClip(samples, analysis, endSnap.camera, endGuide.file)
        val pending = Still(
            id = id,
            number = number,
            focal = startSnap.focal,
            style = startSnap.style,
            script = startSnap.script,
            camera = startSnap.camera,
            prompt = startPrompt,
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
                val styleIdx = boardSnapshot.count { it.style == startSnap.style }
                val client = ImageGeneratorClient()
                val startJob = async { client.generate(ctx, settings, pending, styleIdx) }
                val endSeed = pending.copy(
                    id = "$id-end",
                    camera = endSnap.camera,
                    prompt = endPrompt,
                    guide = endGuide.file,
                    millis = endGuide.millis
                )
                val endJob = async { client.generate(ctx, settings, endSeed, styleIdx + 1) }
                val completedStart = startJob.await()
                val completedEnd = endJob.await()
                val completed = completedStart.copy(
                    motion = clip.copy(
                        endImage = completedEnd.image,
                        endSource = completedEnd.source
                    )
                )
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

    fun generateVideo(
        ctx: Context,
        frame: Still,
        props: List<Prop>,
        onProgress: (String) -> Unit,
        onDone: (com.lensstage.app.ai.VideoResult) -> Unit
    ) {
        val settings = LensStageStore.config
        scope.launch {
            val result = com.lensstage.app.ai.VideoGeneratorClient().generate(ctx, settings, frame, props, onProgress)
            if (result.videoPath != null) {
                val updated = frame.copy(videoPath = result.videoPath, videoSource = result.source)
                withContext(Dispatchers.IO) { save(updated) }
                LensStageStore.publish(updated)
            }
            onDone(result)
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
                    LensStageStore.publish(restored, notify = false)
                }
            }.onFailure { Log.w("LensStageBoard","Unreadable shot metadata: ${file.name}") }
        }
    }
}
