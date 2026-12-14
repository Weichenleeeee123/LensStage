package com.lensstage.app.render

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.lensstage.app.domain.BlockingReport
import com.lensstage.app.state.SetState
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors

data class Guide(
    val file: File,
    val millis: Double,
    val poseFile: File? = null,
    val blocking: BlockingReport? = null,
)

object Shutter {
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "LensStage-EGL") }.asCoroutineDispatcher()
    private var renderer: GuideRenderer? = null
    private fun engine(ctx: Context) = renderer ?: GuideRenderer(ctx.assets).also { renderer = it }

    suspend fun prepare(ctx: Context, state: SetState) = withContext(worker) {
        engine(ctx).png(state)
        Unit
    }

    suspend fun previewReview(ctx: Context, state: SetState) = withContext(worker) {
        engine(ctx).reviewSheet(state)
    }

    internal suspend fun previewModelReview(ctx: Context, model: com.lensstage.app.domain.Model.CodeMesh) =
        withContext(worker) {
            engine(ctx).modelReviewSheet(model)
        }

    internal suspend fun previewLayoutReview(
        ctx: Context,
        props: List<com.lensstage.app.domain.Prop>,
        camera: com.lensstage.app.domain.CameraSetup,
        style: com.lensstage.app.domain.Style,
    ) = withContext(worker) {
        engine(ctx).layoutReviewSheet(props, camera, style)
    }

    suspend fun shoot(ctx: Context, state: SetState, pressed: Long): Guide = withContext(worker) {
        val capture = engine(ctx).capture(state)
        val elapsed = (SystemClock.elapsedRealtimeNanos() - pressed) / 1e6
        val dir = File(ctx.filesDir, "storyboard").apply { mkdirs() }
        val id = UUID.randomUUID()
        val out = File(dir, "guide-$id.png")
        out.writeBytes(capture.guidePng)
        val poseOut = capture.posePng?.let { bytes ->
            File(dir, "pose-$id.png").apply { writeBytes(bytes) }
        }
        Log.i(
            "LensStageGuide",
            "png=${out.name} pose=${poseOut?.name} actors=${capture.blocking.actors.size} lens=${state.focal} ms=$elapsed bytes=${capture.guidePng.size}",
        )
        Guide(out, elapsed, poseOut, capture.blocking)
    }
}
