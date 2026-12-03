package com.lensstage.app.state

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.lensstage.app.audio.SoundCue
import com.lensstage.app.audio.StudioAudio
import com.lensstage.app.domain.MotionSample
import com.lensstage.app.domain.MotionTranslator
import com.lensstage.app.render.Shutter
import kotlinx.coroutines.*

/** Coordinates 10Hz 6DoF camera sampling (up to 3s) with Plan B start/end frame capture. */
internal object MotionRecorder {
    private const val SAMPLE_PERIOD_MS = 100L
    private const val MAX_DURATION_MS = 3000L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var activeJob: Job? = null
    @Volatile
    private var stopRequested = false

    fun start(ctx: Context, onStatus: (String) -> Unit) {
        if (activeJob?.isActive == true) return
        stopRequested = false
        activeJob = scope.launch {
            val startSnap = LensStageStore.state.value
            val startNanos = SystemClock.elapsedRealtimeNanos()
            LensStageStore.triggerFlash()
            StudioAudio.play(ctx, SoundCue.REC_START)
            val startGuideDeferred = async { Shutter.shoot(ctx, startSnap, startNanos) }
            val samples = mutableListOf(MotionSample(0L, startSnap.camera))
            LensStageStore.setRecording(true, 0L, 1)
            onStatus("录制 0.0s")
            try {
                var elapsedMs = 0L
                while (!stopRequested && elapsedMs < MAX_DURATION_MS) {
                    delay(SAMPLE_PERIOD_MS)
                    elapsedMs = ((SystemClock.elapsedRealtimeNanos() - startNanos) / 1_000_000L)
                        .coerceAtMost(MAX_DURATION_MS)
                    val cam = LensStageStore.state.value.camera
                    samples.add(MotionSample(elapsedMs, cam))
                    LensStageStore.setRecording(true, elapsedMs, samples.size)
                    onStatus(String.format("%.1fs · %d帧", elapsedMs / 1000f, samples.size))
                    if (elapsedMs >= MAX_DURATION_MS) break
                }
                val endSnap = LensStageStore.state.value
                val finalElapsed = ((SystemClock.elapsedRealtimeNanos() - startNanos) / 1_000_000L)
                    .coerceIn(samples.last().timeMs, MAX_DURATION_MS)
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
