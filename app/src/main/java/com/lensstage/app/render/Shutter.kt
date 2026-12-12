package com.lensstage.app.render

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.lensstage.app.state.SetState
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors

data class Guide(val file: File,val millis: Double)
object Shutter {
    private val worker = Executors.newSingleThreadExecutor { Thread(it,"LensStage-EGL") }.asCoroutineDispatcher()
    private var renderer: GuideRenderer? = null
    private fun engine(ctx: Context) = renderer ?: GuideRenderer(ctx.assets).also { renderer=it }
    suspend fun prepare(ctx: Context,state: SetState) = withContext(worker) {
        engine(ctx).png(state)
        Unit
    }
    internal suspend fun previewReview(ctx: Context, state: SetState) = withContext(worker) {
        engine(ctx).reviewSheet(state)
    }
    suspend fun shoot(ctx: Context,state: SetState,pressed: Long): Guide = withContext(worker) {
        val bytes = engine(ctx).png(state)
        val elapsed = (SystemClock.elapsedRealtimeNanos()-pressed)/1e6
        val dir = File(ctx.filesDir,"storyboard").apply { mkdirs() }
        val out = File(dir,"guide-${UUID.randomUUID()}.png")
        out.writeBytes(bytes)
        Log.i("LensStageGuide","png=${out.name} lens=${state.focal} ms=$elapsed bytes=${bytes.size}")
        Guide(out,elapsed)
    }
}
