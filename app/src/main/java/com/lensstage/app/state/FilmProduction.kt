package com.lensstage.app.state

import android.content.Context
import android.util.Log
import com.lensstage.app.ai.ImageGeneratorClient
import com.lensstage.app.ai.MediaProvider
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
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/** Generation belongs to the film project and continues when a spatial window is closed. */
internal object FilmProduction {
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private val shotSeq = AtomicInteger(0)
    internal data class VideoWork(val active: Boolean, val message: String)
    private val mutableVideo = MutableStateFlow<Map<String, VideoWork>>(emptyMap())
    private val videoJobs = mutableMapOf<String, Job>()
    internal val videoWork = mutableVideo.asStateFlow()
    private val mutableBatch = MutableStateFlow<BatchStillWork?>(null)
    val batchWork = mutableBatch.asStateFlow()
    private val mutableEndStills = MutableStateFlow<Set<String>>(emptySet())
    val endStillWork = mutableEndStills.asStateFlow()
    private var batchJob: Job? = null

    private const val DRAFT_SOURCE = "白模草稿 · 可出剧照"
    private const val END_GUIDE_SOURCE = "白模可查看 · 可按需补全尾帧"

    internal fun allocateShotNumber(board: List<Still>): Int {
        val floor = board.maxOfOrNull { it.number } ?: 0
        return shotSeq.updateAndGet { cur -> maxOf(cur, floor) + 1 }
    }

    internal fun resetShotSequenceForTest(value: Int = 0) {
        shotSeq.set(value)
    }

    internal fun captureFrame(snap: SetState, guide: Guide, number: Int, motion: MotionClip? = null): Still {
        val anchor = snap.continuityAnchorPath()
        val endSource = if (snap.autoRenderStill) END_GUIDE_SOURCE else "白模草稿"
        val auxMode = resolveAuxMode(anchor, snap.castImagePath, guide.poseFile != null)
        return Still(
            guide.file.nameWithoutExtension.removePrefix("guide-"), number, snap.focal, snap.style, snap.script,
            snap.camera, snap.exposurePrompt(anchor, blocking = guide.blocking, auxMode = auxMode),
            guide.file, guide.millis,
            source = if (snap.autoRenderStill) "生成中" else DRAFT_SOURCE,
            motion = motion?.copy(endSource = endSource), aspectScope = snap.aspectScope,
            castImagePath = snap.castImagePath, anchorImagePath = anchor,
            projectId = snap.currentProjectId ?: snap.draftBoardId, poseFile = guide.poseFile,
            blocking = guide.blocking,
        )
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
                val frame = captureFrame(snap, guide, number)
                LensStageStore.publishExposure(frame, snap.sceneRevision)
                pending = frame
                onGuide("${guide.millis.toInt()} ms")
                if (!snap.autoRenderStill) return@launch
                val completed = ImageGeneratorClient().generate(ctx, settings, frame, frame.castImagePath,
                    frame.anchorImagePath, snap.builtInCastStyle)
                finishStills(ctx, completed)
                Log.i("LensStageBoard","Ready shot=${frame.number} source=${completed.source}")
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                Log.e("LensStageBoard","Capture could not be completed",e)
                val frame = pending
                if (frame == null) onGuide("快门失败")
                else LensStageStore.updateExistingShot(frame.id, persist = false) {
                    it.copy(source = "保存失败 · 白模可查看")
                }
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
        val clip = MotionClip(
            samples, analysis, endSnap.camera, endGuide.file,
            endPoseFile = endGuide.poseFile, endBlocking = endGuide.blocking,
        )
        val pending = captureFrame(startSnap, startGuide, number, clip)
        LensStageStore.publishExposure(pending, startSnap.sceneRevision)
        onReady("${analysis.summaryZh} (${samples.size}帧)")
        if (!startSnap.autoRenderStill) return
        Log.i(
            "LensStageMotion",
            "Recorded shot=$number samples=${samples.size} primary=${analysis.primary} secondary=${analysis.secondary} intensity=${analysis.intensity} startMs=${startGuide.millis.toInt()} endMs=${endGuide.millis.toInt()}"
        )
        scope.launch {
            try {
                val completed = ImageGeneratorClient().generate(ctx, settings, pending, pending.castImagePath, pending.anchorImagePath,
                    startSnap.builtInCastStyle)
                finishStills(ctx, completed)
                Log.i("LensStageBoard", "Ready motion shot=$number source=${completed.source}")
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                Log.e("LensStageBoard", "Motion capture could not be completed", e)
                LensStageStore.updateExistingShot(pending.id, persist = false) {
                    it.copy(source = "保存失败 · 白模可查看")
                }
            }
        }
    }

    internal suspend fun generateMotionFrames(
        start: Still, end: Still, startSnap: SetState, endSnap: SetState,
        anchor: String? = startSnap.continuityAnchorPath(),
        generate: suspend (Still, String?, String?) -> Still,
    ): Still {
        val completedStart = generate(start, startSnap.castImagePath, anchor)
        val continuity = completedStart.generatedReferencePath()
        val endDirection = endSnap.copy(style = startSnap.style, castImagePath = startSnap.castImagePath,
            customStylePrompt = startSnap.customStylePrompt, aspectScope = startSnap.aspectScope, builtInCastStyle = startSnap.builtInCastStyle)
        val endPoseExists = end.poseFile?.let { it.isFile && it.length() > 0L } == true
        val completedEnd = generate(
            end.copy(
                prompt = endDirection.exposurePrompt(
                    continuity, start.actionPrompt,
                    blocking = end.blocking,
                    auxMode = resolveAuxMode(continuity, startSnap.castImagePath, endPoseExists),
                )
            ),
            startSnap.castImagePath, continuity
        )
        return completedStart.copy(motion = start.motion?.copy(endImage = completedEnd.image, endSource = completedEnd.source))
    }

    fun rerollStill(ctx: Context, frame: Still, snap: SetState, customActionPrompt: String) {
        val original = LensStageStore.state.value.findShot(frame.id) ?: return
        if (original.source == "生成中") return
        LensStageStore.updateShotActionPrompt(frame.id, customActionPrompt)
        LensStageStore.updateExistingShot(frame.id, persist = false) { it.copy(source = "生成中") }
        scope.launch {
            try {
                renderStartStill(ctx, original.copy(actionPrompt = customActionPrompt), snap, ImageGeneratorClient())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("LensStageBoard", "Could not reroll shot ${frame.id}", e)
                LensStageStore.updateExistingShot(frame.id, persist = false) { it.copy(source = "重绘保存失败") }
            }
        }
    }

    fun renderEndFrameStill(ctx: Context, frame: Still, snap: SetState) {
        val original = LensStageStore.state.value.findShot(frame.id) ?: return
        val motion = original.motion ?: return
        if (original.id in mutableEndStills.value || motion.generatedEndPath() != null) return
        mutableEndStills.update { it + original.id }
        scope.launch {
            val anchor = original.generatedReferencePath()
            val direction = snap.copy(camera = motion.endCamera, focal = original.focal,
                style = original.style, script = original.script, aspectScope = original.aspectScope,
                castImagePath = original.castImagePath)
            val endPoseExists = motion.endPoseFile?.let { it.isFile && it.length() > 0L } == true
            val seed = original.copy(
                id = "${original.id}-end", camera = motion.endCamera, guide = motion.endGuide,
                poseFile = motion.endPoseFile,
                prompt = direction.exposurePrompt(
                    anchor, original.actionPrompt,
                    blocking = motion.endBlocking,
                    auxMode = resolveAuxMode(anchor, original.castImagePath, endPoseExists),
                ),
            )
            val settings = LensStageStore.config
            try {
                val result = ImageGeneratorClient().generate(ctx, settings, seed, original.castImagePath, anchor, snap.builtInCastStyle)
                withContext(Dispatchers.IO) {
                    LensStageStore.updateExistingShot(original.id) {
                        it.copy(motion = it.motion?.copy(endImage = result.generatedReferencePath(), endSource = result.source))
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                LensStageStore.updateExistingShot(original.id, persist = false) {
                    it.copy(motion = it.motion?.copy(endSource = "尾帧保存失败 · 白模可查看"))
                }
            } finally {
                mutableEndStills.update { it - original.id }
                if (settings.mediaProvider == MediaProvider.TRIAL) LensStageStore.refreshTrialQuotaAsync()
            }
        }
    }

    fun renderPendingStills(ctx: Context, shots: List<Still>, snap: SetState) {
        if (batchJob?.isCompleted == false) return
        val ids = shots.map(Still::id).distinct()
        if (ids.isEmpty()) return
        val initial = BatchStillWork(true, 0, ids.size, null, "准备出剧照")
        mutableBatch.value = initial
        batchJob = scope.launch {
            var progress = initial
            var interrupted: Still? = null
            var message = "剧照队列已完成"
            try {
                val client = ImageGeneratorClient()
                for (id in ids) {
                    ensureActive()
                    val current = LensStageStore.state.value
                    if (current.sceneRevision != snap.sceneRevision) {
                        message = "已切换场次 · 剩余剧照未生成"
                        break
                    }
                    val shot = current.board.firstOrNull {
                        it.id == id && it.generatedReferencePath() == null && it.source != "生成中"
                    }
                    progress = progress.copy(currentShotId = shot?.id, message = "正在出剧照")
                    mutableBatch.value = progress
                    if (shot != null) {
                        interrupted = shot
                        LensStageStore.updateExistingShot(shot.id, persist = false) { it.copy(source = "生成中") }
                        val result = renderStartStill(ctx, shot, current, client)
                        interrupted = null
                        if (result.generatedReferencePath() == null &&
                            listOf("429", "配额", "上限", "用完", "请求过于频繁").any(result.source::contains)) {
                            message = "${result.source.removePrefix("离线实拍 · ")} · 剩余剧照未生成"
                            break
                        }
                    }
                    progress = progress.copy(completed = progress.completed + 1)
                }
            } catch (e: CancellationException) {
                message = "剧照队列已取消"
                throw e
            } catch (_: Exception) {
                message = "剧照保存失败 · 剩余剧照未生成"
            } finally {
                interrupted?.let { shot ->
                    LensStageStore.updateExistingShot(shot.id, persist = false) {
                        if (it.source == "生成中") it.copy(source = shot.source) else it
                    }
                }
                mutableBatch.value = progress.copy(active = false, currentShotId = null, message = message)
            }
        }
    }

    fun cancelBatchStills() { batchJob?.cancel() }

    private suspend fun renderStartStill(ctx: Context, shot: Still, direction: SetState, client: ImageGeneratorClient): Still {
        val anchor = LensStageStore.state.value
            .takeIf { it.sceneRevision == direction.sceneRevision && it.anchorShotId != shot.id }
            ?.continuityAnchorPath()
        val settings = LensStageStore.config
        val frame = direction.copy(camera = shot.camera, focal = shot.focal, style = shot.style,
            script = shot.script, aspectScope = shot.aspectScope)
        val poseExists = shot.poseFile?.let { it.isFile && it.length() > 0L } == true
        val auxMode = resolveAuxMode(anchor, direction.castImagePath, poseExists)
        val seed = shot.copy(
            prompt = frame.exposurePrompt(anchor, shot.actionPrompt, blocking = shot.blocking, auxMode = auxMode),
            castImagePath = direction.castImagePath, anchorImagePath = anchor,
        )
        return client.generate(ctx, settings, seed, seed.castImagePath, anchor,
            direction.builtInCastStyle, "${seed.id}.${UUID.randomUUID()}").also { finishStills(ctx, it) }
    }

    private suspend fun finishStills(ctx: Context, result: Still) = withContext(Dispatchers.IO) {
        val generated = result.generatedReferencePath() != null
        val found = LensStageStore.updateExistingShot(result.id) { current ->
            current.copy(
                prompt = result.prompt.takeIf { generated } ?: current.prompt,
                image = if (generated) result.image else current.image ?: result.image,
                source = result.source,
                castImagePath = result.castImagePath, anchorImagePath = result.anchorImagePath,
                renderedActionPrompt = if (generated) result.actionPrompt else current.renderedActionPrompt,
            )
        }
        if (!found) deleteShotFiles(ctx, result)
        if (LensStageStore.config.mediaProvider == MediaProvider.TRIAL) LensStageStore.refreshTrialQuotaAsync()
    }

    internal fun clearVideoWork(id: String) {
        val job = synchronized(videoJobs) {
            mutableVideo.update { it - id }
            videoJobs.remove(id)
        }
        job?.cancel()
    }

    fun cancelVideo(id: String) {
        val job = synchronized(videoJobs) {
            val active = videoJobs.remove(id) ?: return
            mutableVideo.update { it + (id to VideoWork(false, "已取消生成")) }
            active
        }
        job.cancel()
    }

    fun generateVideo(ctx: Context, frame: Still, props: List<Prop>) {
        val shot = LensStageStore.state.value.findShot(frame.id) ?: return
        val settings = LensStageStore.config
        launchVideoWork(shot.id, "正在提交${settings.mediaProvider.videoName}任务…") { reportProgress ->
            val result = com.lensstage.app.ai.VideoGeneratorClient().generate(ctx, settings, shot, props, reportProgress)
            val path = result.videoPath ?: return@launchVideoWork result.source.removePrefix("离线动态预演 · ")
            withContext(Dispatchers.IO) {
                val found = LensStageStore.updateExistingShot(shot.id) {
                    ensureActive()
                    it.copy(videoPath = path, videoSource = result.source)
                }
                if (!found) deleteShotFiles(ctx, shot.copy(videoPath = path))
            }
            null
        }
    }

    internal fun launchVideoWork(
        id: String, initialMessage: String, workScope: CoroutineScope = scope,
        generate: suspend ((String) -> Unit) -> String?,
    ) {
        val job = synchronized(videoJobs) {
            if (id in videoJobs) return
            val pending = workScope.launch(start = CoroutineStart.LAZY) {
                val running = coroutineContext.job
                val message = try {
                    generate { progress ->
                        synchronized(videoJobs) {
                            if (videoJobs[id] === running) mutableVideo.update { it + (id to VideoWork(true, progress)) }
                        }
                    }
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) {
                    Log.e("LensStageVideo", "Storyboard video could not be saved")
                    "动态视频保存失败"
                }
                synchronized(videoJobs) {
                    if (videoJobs[id] === running) {
                        videoJobs.remove(id)
                        mutableVideo.update { if (message == null) it - id else it + (id to VideoWork(false, message)) }
                    }
                }
            }
            videoJobs[id] = pending
            mutableVideo.update { it + (id to VideoWork(true, initialMessage)) }
            pending.invokeOnCompletion {
                synchronized(videoJobs) {
                    if (videoJobs[id] === pending) {
                        videoJobs.remove(id)
                        mutableVideo.update { it - id }
                    }
                }
            }
            pending
        }
        job.start()
    }

    internal fun save(f: Still) {
        val p=f.camera.position
        val doc=JSONObject().put("number",f.number).put("id",f.id).put("mm",f.focal).put("style",f.style.name)
            .put("script",f.script).put("prompt",f.prompt).put("guide",f.guide.name).put("millis",f.millis)
            .put("image",f.image).put("source",f.source).put("x",p.x).put("y",p.y).put("z",p.z)
            .put("yaw",f.camera.yaw).put("pitch",f.camera.pitch).put("roll",f.camera.roll).put("aspectScope",f.aspectScope)
            .put("videoPath", f.videoPath).put("videoSource", f.videoSource)
            .put("starred", f.starred).put("actionPrompt", f.actionPrompt)
            .put("renderedActionPrompt", f.renderedActionPrompt)
            .put("castImagePath", f.castImagePath).put("anchorImagePath", f.anchorImagePath)
            .put("projectId", f.projectId).put("poseGuide", f.poseFile?.name)
        f.motion?.let { m ->
            val a = m.analysis
            val ep = m.endCamera.position
            val samplesJson = JSONArray()
            for (s in m.samples) {
                samplesJson.put(
                    JSONObject().put("t", s.timeMs)
                        .put("x", s.camera.position.x).put("y", s.camera.position.y).put("z", s.camera.position.z)
                        .put("yaw", s.camera.yaw).put("pitch", s.camera.pitch).put("roll", s.camera.roll)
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
                .put("deltaRollDegrees", a.deltaRollDegrees)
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
                .put("endRoll", m.endCamera.roll)
                .put("endPoseGuide", m.endPoseFile?.name)
                .put("samples", samplesJson)
                .put("analysis", analysisJson)
            doc.put("motion", motionJson)
        }
        writeMetadata(File(f.guide.absoluteFile.parentFile, f.id + ".json"), doc.toString())
    }

    fun restore(ctx: Context) {
        val shots = readShots(File(ctx.filesDir, "storyboard")) { file ->
            Log.w("LensStageBoard", "Unreadable shot metadata: ${file.name}")
        }
        shots.maxOfOrNull { it.number }?.let { shotSeq.accumulateAndGet(it, ::maxOf) }
        LensStageStore.restoreShotHistory(shots)
    }

    internal fun saveShotOrder(shots: List<Still>) {
        val folder = shots.last().guide.absoluteFile.parentFile
        writeMetadata(File(folder, "sequence.order"), shots.joinToString("\n") { it.id })
    }

    private fun writeMetadata(file: File, content: String) {
        val pending = File(file.parentFile, "${file.name}.pending")
        pending.writeText(content)
        Files.move(pending.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    @Synchronized
    internal fun deleteShotFiles(ctx: Context?, frame: Still) {
        val dir = ctx?.let { File(it.filesDir, "storyboard") } ?: frame.guide.absoluteFile.parentFile
        val metadata = File(dir, "${frame.id}.json")
        val trash = File(File(dir, "trash"), frame.id)
        val guideNames = listOfNotNull(
            frame.guide.name, frame.poseFile?.name,
            frame.motion?.endGuide?.name, frame.motion?.endPoseFile?.name,
        )
        val stems = listOf("still-${frame.id}", "still-${frame.id}-end", "video-${frame.id}")
        val files = dir.listFiles { file ->
            file.isFile && (file == metadata || file.name == "${frame.id}.json.pending" ||
                file.name in guideNames || stems.any { file.name.startsWith("$it.") })
        }.orEmpty()
        if (files.isEmpty()) return
        check(trash.isDirectory || trash.mkdirs())
        val moved = mutableListOf<File>()
        try {
            for (file in files.sortedBy { it != metadata }) {
                if (!file.isFile) continue
                Files.move(file.toPath(), File(trash, file.name).toPath(), StandardCopyOption.ATOMIC_MOVE)
                moved += file
            }
        } catch (failure: java.io.IOException) {
            for (file in moved.asReversed()) {
                runCatching {
                    Files.move(File(trash, file.name).toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE)
                }.onFailure { failure.addSuppressed(it) }
            }
            throw failure
        }
    }

    internal fun readShots(dir: File, unreadable: (File) -> Unit = {}): List<Still> {
        val order = runCatching { File(dir, "sequence.order").readLines() }.getOrDefault(emptyList())
            .withIndex().associate { (index, id) -> id to index }
        return dir.listFiles { file -> file.extension == "json" }.orEmpty()
            .mapNotNull { file -> runCatching { readShot(dir, file) }.onFailure { unreadable(file) }.getOrNull() }
            .sortedWith(compareBy({ order[it.id] ?: Int.MAX_VALUE }, { it.number }))
    }

    private fun readShot(dir: File, file: File): Still? {
        val d=JSONObject(file.readText())
        fun v(k: String)=d.getDouble(k).toFloat()
        val c=Camera(V3(v("x"),v("y"),v("z")),v("yaw"),v("pitch"),d.optDouble("roll", 0.0).toFloat())
        val guide=File(dir,d.getString("guide"))
        if (!guide.isFile) return null
        val still = d.textOrNull("image")?.takeIf { it.startsWith("asset:") || File(it).isFile }
        val motion = d.optJSONObject("motion")?.let { m ->
            val endGuide = File(dir, m.getString("endGuide"))
            val endImg = m.textOrNull("endImage")
            if (!endGuide.isFile) return@let null
            val endCam = Camera(
                V3(m.getDouble("endX").toFloat(), m.getDouble("endY").toFloat(), m.getDouble("endZ").toFloat()),
                m.getDouble("endYaw").toFloat(), m.getDouble("endPitch").toFloat(),
                m.optDouble("endRoll", 0.0).toFloat()
            )
            val sArr = m.getJSONArray("samples")
            val samples = List(sArr.length()) { idx ->
                val so = sArr.getJSONObject(idx)
                MotionSample(
                    so.getLong("t"),
                    Camera(
                        V3(so.getDouble("x").toFloat(), so.getDouble("y").toFloat(), so.getDouble("z").toFloat()),
                        so.getDouble("yaw").toFloat(), so.getDouble("pitch").toFloat(),
                        so.optDouble("roll", 0.0).toFloat()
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
                promptEn = aj.getString("promptEn"),
                deltaRollDegrees = aj.optDouble("deltaRollDegrees", 0.0).toFloat()
            )
            MotionClip(samples, analysis, endCam, endGuide, endImg, m.optString("endSource", "离线示例"),
                endPoseFile = m.textOrNull("endPoseGuide")?.let { File(dir, it) }?.takeIf(File::isFile))
        }
        val vp = d.textOrNull("videoPath")?.takeIf { File(it).isFile }
        val vs = if (vp != null) d.textOrNull("videoSource") else null
        val source = d.optString("source", "白模可查看").let {
            if (it == "生成中") "生成中断 · 白模可查看" else it
        }
        val poseGuide = d.textOrNull("poseGuide")?.let { File(dir, it) }?.takeIf(File::isFile)
        return Still(d.getString("id"), d.getInt("number"), d.getInt("mm"),
            Style.valueOf(d.getString("style")), d.getString("script"), c, d.getString("prompt"),
            guide, d.getDouble("millis"), still, source, motion, d.optBoolean("aspectScope"), vp, vs,
            d.optBoolean("starred"), d.textOrNull("actionPrompt").orEmpty(),
            d.textOrNull("castImagePath"), d.textOrNull("anchorImagePath"), d.textOrNull("projectId"),
            d.optString("renderedActionPrompt").takeUnless { d.isNull("renderedActionPrompt") }, poseGuide)
    }

    private fun JSONObject.textOrNull(key: String): String? =
        if (isNull(key)) null else optString(key).takeIf { it.isNotBlank() }
}

internal data class BatchStillWork(val active: Boolean, val completed: Int, val total: Int, val currentShotId: String?, val message: String)

internal fun Still.generatedReferencePath(): String? = generatedPath(image, guide)
internal fun MotionClip.generatedEndPath(): String? = generatedPath(endImage, endGuide)

private fun generatedPath(image: String?, guide: File): String? = image?.takeIf { path ->
    path.isNotBlank() && path != guide.absolutePath && (path.startsWith("asset:") || File(path).isFile)
}

internal fun SetState.continuityAnchorPath(): String? = anchorShotId?.let { id ->
    (board + archivedShots).firstOrNull { it.id == id }?.generatedReferencePath()
}

internal fun resolveAuxMode(continuity: String?, castImagePath: String?, hasPoseFile: Boolean): AuxReferenceMode = when {
    continuity != null -> AuxReferenceMode.CONTINUITY
    castImagePath?.let(::File)?.let { it.isFile && it.length() > 0L } == true -> AuxReferenceMode.CUSTOM_CAST
    hasPoseFile -> AuxReferenceMode.POSE_MAP
    else -> AuxReferenceMode.NONE
}

internal fun SetState.exposurePrompt(
    continuity: String?,
    actionPrompt: String = "",
    blocking: BlockingReport? = null,
    auxMode: AuxReferenceMode? = null,
): String {
    val hasCastPhoto = castImagePath?.let(::File)?.let { it.isFile && it.length() > 0L } == true
    val resolvedBlocking = blocking ?: analyzeBlocking(props, camera, focal, aspectScope)
    val resolvedAux = auxMode ?: resolveAuxMode(continuity, castImagePath, resolvedBlocking.actors.isNotEmpty())
    return filmPrompt(
        props, camera, focal, style, script, aspectScope,
        customStylePrompt.ifBlank {
            if (hasCastPhoto) "Match the cast reference for appearance and wardrobe; take visual direction from the scene description."
            else builtInCastStyle?.direction.orEmpty()
        },
        shotActionPrompt = actionPrompt,
        hasContinuityAnchor = continuity != null,
        liveAction = customStylePrompt.isBlank(),
        blocking = resolvedBlocking,
        auxMode = resolvedAux,
    )
}
