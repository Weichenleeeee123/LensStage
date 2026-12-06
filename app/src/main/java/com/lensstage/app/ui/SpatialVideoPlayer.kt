package com.lensstage.app.ui

import android.media.MediaPlayer
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.SortAsUIElementComponent
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.VideoComponent
import com.pico.spatial.core.ecs.resource.BlendingMode
import com.pico.spatial.core.ecs.resource.MaterialCullingMode
import com.pico.spatial.core.ecs.resource.MeshResource
import com.pico.spatial.core.ecs.resource.SurfaceRenderTexture
import com.pico.spatial.core.ecs.resource.VideoMaterial
import com.pico.spatial.core.ecs.video.VideoDimensionMode
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.foundation.content.SpatialView
import com.pico.spatial.ui.foundation.layout.depth
import com.pico.spatial.ui.platform.LengthUnit
import com.pico.spatial.ui.platform.LocalPhysicalLengthConverter

/** Android decodes directly into a PICO ECS surface. Compose only lays out the player controls. */
private class StoryboardVideo : AutoCloseable {
    val entity = Entity()
    val transform = TransformComponent()
    private val player = MediaPlayer()
    private var texture: SurfaceRenderTexture? = null
    private var material: VideoMaterial? = null
    private var mesh: MeshResource? = null
    private var surface: Surface? = null
    private var open = true
    private var prepared = false
    private var muted = true
    private var lagSignals = 0
    private var buffering = 0

    fun start(path: String, onStatus: (String) -> Unit) {
        val start = SystemClock.elapsedRealtime()
        try {
            val target = SurfaceRenderTexture(1280, 720).also { texture = it; it.toGlobal() }
            val video = VideoMaterial(BlendingMode.OPAQUE, VideoDimensionMode.MONO, MaterialCullingMode.NONE)
                .also { material = it; it.toGlobal() }
            video.setDepthWrite(false)
            video.setDepthTest(false)
            val panel = MeshResource.createPlane(1.6f, .9f, 0f).also { mesh = it; it.toGlobal() }
            video.bindSurfaceRenderTexture(target)
            val output = checkNotNull(target.acquireSurface()).also { surface = it }
            entity.components.set(transform)
            entity.components.set(SortAsUIElementComponent(distanceBias = .012f))
            entity.components.set(VideoComponent(panel, video))

            player.setDataSource(path)
            player.setSurface(output)
            player.isLooping = true
            player.setVolume(0f, 0f)
            player.setOnPreparedListener {
                if (open) {
                    prepared = true
                    setMuted(muted)
                    it.start()
                }
            }
            player.setOnInfoListener { _, info, _ ->
                if (open) {
                    when (info) {
                        MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START -> {
                            Log.i("LensStagePlayback", "ECS firstFrameMs=${SystemClock.elapsedRealtime() - start}")
                            onStatus("")
                        }
                        MediaPlayer.MEDIA_INFO_VIDEO_TRACK_LAGGING -> lagSignals++
                        MediaPlayer.MEDIA_INFO_BUFFERING_START -> { buffering++; onStatus("正在缓冲…") }
                        MediaPlayer.MEDIA_INFO_BUFFERING_END -> onStatus("")
                    }
                }
                true
            }
            player.setOnErrorListener { _, what, extra ->
                Log.w("LensStagePlayback", "ECS player error what=$what extra=$extra")
                if (open) onStatus("视频播放失败")
                true
            }
            player.prepareAsync()
        } catch (error: Exception) {
            Log.w("LensStagePlayback", "Could not prepare the ECS video surface", error)
            onStatus("视频播放失败")
        }
    }

    fun setMuted(value: Boolean) {
        muted = value
        if (prepared) {
            val volume = if (muted) 0f else 1f
            player.setVolume(volume, volume)
        }
    }

    fun replay() {
        if (prepared) player.seekTo(0L, MediaPlayer.SEEK_CLOSEST_SYNC)
    }

    override fun close() {
        open = false
        if (prepared) {
            val metrics = player.metrics
            val frames = metrics?.getLong("android.media.mediaplayer.frames", -1L) ?: -1L
            val dropped = metrics?.getLong("android.media.mediaplayer.dropped", -1L) ?: -1L
            Log.i("LensStagePlayback", "ECS frames=$frames dropped=$dropped lagSignals=$lagSignals buffering=$buffering")
        }
        player.release()
        surface?.release()
        if (entity.valid) entity.destroy()
        material?.takeIf { it.valid }?.close()
        mesh?.takeIf { it.valid }?.close()
        texture?.takeIf { it.valid }?.close()
    }
}

@Composable
internal fun SpatialVideoPlayer(videoPath: String, source: String, modifier: Modifier = Modifier) {
    key(videoPath) {
        val video = remember { StoryboardVideo() }
        var muted by remember { mutableStateOf(true) }
        var status by remember { mutableStateOf("正在准备播放…") }
        val lengths = LocalPhysicalLengthConverter.current
        DisposableEffect(video) {
            video.start(videoPath) { status = it }
            onDispose { video.close() }
        }
        Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                val width = minOf(maxWidth, maxHeight * (16f / 9f))
                val height = width * (9f / 16f)
                val widthMeters = lengths.dpToLength(width, LengthUnit.Meters)
                val heightMeters = lengths.dpToLength(height, LengthUnit.Meters)
                SpatialView(
                    modifier = Modifier.size(width, height).depth(0.dp),
                    initial = { content, _ -> content.addEntity(video.entity) },
                    update = { _, _ ->
                        video.transform.setScaleVector(Vector3(widthMeters / 1.6f, heightMeters / .9f, 1f))
                    }
                )
                if (status.isNotBlank()) {
                    Text(status, color = GlassPaper, modifier = Modifier.glassPanel(8.dp).padding(10.dp))
                }
            }
            Row(Modifier.glassPanel(10.dp).padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(source, color = GlassPaper, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 8.dp))
                Control(if (muted) "取消静音" else "静音", fontSize = 14.sp) {
                    muted = !muted
                    video.setMuted(muted)
                }
                Control("重播", enabled = status.isBlank(), fontSize = 14.sp) { video.replay() }
            }
        }
    }
}
