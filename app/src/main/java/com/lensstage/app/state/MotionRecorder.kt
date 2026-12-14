package com.lensstage.app.state

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.lensstage.app.audio.SoundCue
import com.lensstage.app.audio.StudioAudio
import com.lensstage.app.domain.BlockingKeyframe
import com.lensstage.app.domain.MotionSample
import com.lensstage.app.domain.MotionTranslator
import com.lensstage.app.render.Shutter
import com.lensstage.app.render.Guide
import kotlinx.coroutines.*

/** Coordinates 10Hz 6DoF sampling and A/B blocking with Plan B start/end frame capture. */
internal object MotionRecorder {
    private const val SAMPLE_PERIOD_MS = 100L
    private const val MAX_DURATION_MS = 5000L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var activeJob: Job? = null
    @Volatile
    private var stopRequested = false

    internal fun durationMs(snapshot: SetState) = (snapshot.motionDurationSec * 1000L).coerceIn(3000L, MAX_DURATION_MS)

    suspend fun stageBlockingStart(ctx: Context): String {
        val store = LensStageStore
        val snap = store.commitStudioFraming()
        val guide = shootBlockingFrame(ctx, snap)
        val keyframe = BlockingKeyframe(
            snap.camera, snap.focal, snap.aspectScope, snap.props, guide.file, guide.millis, guide.poseFile, guide.blocking,
        )
        return if (store.stageBlockingStart(keyframe, snap.currentProjectId)) {
            "已设起幅 A · 请移机位或调整人物站位后拍落幅 B"
        } else "起幅拍摄已取消"
    }

    suspend fun captureBlockingEnd(ctx: Context, onReady: (String) -> Unit) {
        val store = LensStageStore
        val end = store.commitStudioFraming()
        val keyframe = end.pendingStartKeyframe ?: return
        val endSnap = end.copy(focal = keyframe.focal, aspectScope = keyframe.aspectScope)
        val startSnap = endSnap.copy(camera = keyframe.camera, props = keyframe.props)
        val endGuide = shootBlockingFrame(ctx, endSnap)
        val (samples, analysis) = keyframe.rehearse(end.camera, end.props, durationMs(end), end.style, end.script)
        if (!store.clearBlockingStart(keyframe)) return
        FilmProduction.exposeMotion(
            ctx, startSnap, endSnap,
            Guide(keyframe.guideFile, keyframe.guideMillis, keyframe.poseFile, keyframe.blocking),
            endGuide, samples, analysis, onReady,
        )
    }

    private suspend fun shootBlockingFrame(ctx: Context, snapshot: SetState): Guide {
        val pressed = SystemClock.elapsedRealtimeNanos()
        LensStageStore.triggerFlash()
        StudioAudio.play(ctx, SoundCue.SHUTTER)
        return Shutter.shoot(ctx, snapshot, pressed)
    }

    fun start(ctx: Context, onStatus: (String) -> Unit) {
        if (activeJob?.isActive == true) return
        stopRequested = false
        activeJob = scope.launch {
            val startSnap = LensStageStore.commitStudioFraming()
            val maxDuration = durationMs(startSnap)
            val startNanos = SystemClock.elapsedRealtimeNanos()
            LensStageStore.triggerFlash()
            StudioAudio.play(ctx, SoundCue.REC_START)
            val startGuideDeferred = async { Shutter.shoot(ctx, startSnap, startNanos) }
            val samples = mutableListOf(MotionSample(0L, startSnap.camera))
            LensStageStore.setRecording(true, 0L, 1)
            onStatus("录制 0.0s")
            try {
                var elapsedMs = 0L
                while (!stopRequested && elapsedMs < maxDuration) {
                    delay(SAMPLE_PERIOD_MS)
                    elapsedMs = ((SystemClock.elapsedRealtimeNanos() - startNanos) / 1_000_000L)
                        .coerceAtMost(maxDuration)
                    val cam = LensStageStore.liveCamera()
                    samples.add(MotionSample(elapsedMs, cam))
                    LensStageStore.setRecording(true, elapsedMs, samples.size)
                    onStatus(String.format("%.1fs · %d帧", elapsedMs / 1000f, samples.size))
                    if (elapsedMs >= maxDuration) break
                }
                val endSnap = LensStageStore.commitStudioFraming()
                val finalElapsed = ((SystemClock.elapsedRealtimeNanos() - startNanos) / 1_000_000L)
                    .coerceIn(samples.last().timeMs, maxDuration)
                if (finalElapsed > samples.last().timeMs || endSnap.camera != samples.last().camera) {
                    samples.add(MotionSample(finalElapsed, endSnap.camera))
                }
                val endNanos = SystemClock.elapsedRealtimeNanos()
                LensStageStore.triggerFlash()
                StudioAudio.play(ctx, SoundCue.REC_STOP)
                val startGuide = startGuideDeferred.await()
                val endGuide = Shutter.shoot(ctx, endSnap, endNanos)
                val analysis = MotionTranslator.analyze(
                    samples = samples,
                    focalMm = startSnap.focal,
                    style = startSnap.style,
                    script = startSnap.script,
                    props = endSnap.props,
                    aspectScope = startSnap.aspectScope
                )
                LensStageStore.setRecording(false)
                FilmProduction.exposeMotion(
                    ctx = ctx,
                    startSnap = startSnap,
                    endSnap = endSnap,
                    startGuide = startGuide,
                    endGuide = endGuide,
                    samples = samples.toList(),
                    analysis = analysis,
                    onReady = onStatus
                )
            } catch (e: CancellationException) {
                startGuideDeferred.cancel()
                LensStageStore.setRecording(false)
                throw e
            } catch (e: Exception) {
                startGuideDeferred.cancel()
                Log.e("LensStageMotion", "Motion recording failed", e)
                LensStageStore.setRecording(false)
                onStatus("运镜录制失败")
            }
        }
    }

    fun stop() {
        stopRequested = true
    }

    fun cancel() {
        stopRequested = true
        activeJob?.cancel()
        activeJob = null
        LensStageStore.setRecording(false)
    }
}
