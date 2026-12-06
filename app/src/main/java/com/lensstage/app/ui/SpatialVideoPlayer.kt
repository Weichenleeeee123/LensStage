package com.lensstage.app.ui

import android.content.Context
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import android.view.TextureView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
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
internal fun SpatialVideoPlayer(
    videoPath: String,
    source: String,
    useEcsSurface: Boolean = true,
    modifier: Modifier = Modifier,
) {
    if (useEcsSurface) EcsVideoPlayer(videoPath, source, modifier)
    else TextureVideoPlayer(videoPath, source, modifier)
}

@Composable
private fun EcsVideoPlayer(videoPath: String, source: String, modifier: Modifier) {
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
            VideoControls(source, muted, status.isBlank(), onReplay = video::replay) {
                muted = !muted
                video.setMuted(muted)
            }
        }
    }
}

@Composable
private fun TextureVideoPlayer(videoPath: String, source: String, modifier: Modifier) {
    key(videoPath) {
        var muted by remember { mutableStateOf(true) }
        val video = rememberTextureVideo(videoPath, looping = true, playing = true, muted = muted)
        Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                val width = minOf(maxWidth, maxHeight * (16f / 9f))
                TextureVideoCanvas(video, Modifier.size(width, width * (9f / 16f)))
                when {
                    video.failed -> StatusPill("视频播放失败")
                    !video.rendered -> StatusPill("正在准备播放…", pulsing = true)
                }
            }
            VideoControls(source, muted, video.ready, onReplay = video::replay) { muted = !muted }
        }
    }
}

@Composable
private fun VideoControls(source: String, muted: Boolean, ready: Boolean, onReplay: () -> Unit, onMute: () -> Unit) {
    Row(Modifier.glassPanel(10.dp).padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(source, color = GlassPaper, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 8.dp))
        Control(if (muted) "取消静音" else "静音", fontSize = 14.sp, onClick = onMute)
        Control("重播", enabled = ready, fontSize = 14.sp, onClick = onReplay)
    }
}

/** Decodes into the attachment's Android canvas, so a VR wall needs no child ECS entity. */
internal class TextureVideoPlayback(
    private val path: String,
    private val looping: Boolean,
    private val onComplete: () -> Unit,
) : TextureView.SurfaceTextureListener, AutoCloseable {
    private var view: TextureView? = null
    private var player: MediaPlayer? = null
    private var surface: Surface? = null
    private var closed = false
    private var wantsPlayback = false
    private var muted = true
    private var resumeAtMs = 0
    private var videoWidth = 0
    private var videoHeight = 0
    var ready by mutableStateOf(false)
        private set
    var rendered by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set
    var durationMs by mutableIntStateOf(0)
        private set

    fun createView(context: Context): TextureView = TextureView(context).also {
        view = it
        it.isOpaque = true
        it.surfaceTextureListener = this
    }

    fun applyControls(playing: Boolean, silent: Boolean) {
        if (wantsPlayback == playing && muted == silent) return
        wantsPlayback = playing
        muted = silent
        player?.takeIf { ready }?.let(::applyControls)
    }

    private fun applyControls(media: MediaPlayer) {
        val volume = if (muted) 0f else 1f
        media.setVolume(volume, volume)
        if (wantsPlayback && !media.isPlaying) media.start()
        else if (!wantsPlayback && media.isPlaying) media.pause()
    }

    fun replay() {
        player?.takeIf { ready }?.seekTo(0L, MediaPlayer.SEEK_CLOSEST_SYNC)
    }

    fun positionMs(): Int = player?.takeIf { ready }?.currentPosition ?: resumeAtMs

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        if (closed) return
        surface = Surface(texture)
        val media = MediaPlayer().also { player = it }
        try {
            media.setDataSource(path)
            media.setSurface(surface)
            media.isLooping = looping
            media.setOnVideoSizeChangedListener { _, w, h ->
                videoWidth = w
                videoHeight = h
                fitContent()
            }
            media.setOnPreparedListener {
                ready = true
                durationMs = it.duration
                if (resumeAtMs > 0) it.seekTo(resumeAtMs.toLong(), MediaPlayer.SEEK_CLOSEST)
                applyControls(it)
            }
            media.setOnCompletionListener { onComplete() }
            media.setOnErrorListener { _, what, extra ->
                Log.w("LensStagePlayback", "TextureView player error what=$what extra=$extra")
                failed = true
                releasePlayer()
                true
            }
            media.prepareAsync()
        } catch (error: Exception) {
            Log.w("LensStagePlayback", "Could not prepare TextureView video", error)
            failed = true
            releasePlayer()
        }
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = fitContent()

    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {
        if (ready) rendered = true
    }

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        resumeAtMs = positionMs()
        releasePlayer()
        return true
    }

    private fun fitContent() {
        val target = view ?: return
        if (videoWidth == 0 || videoHeight == 0 || target.width == 0 || target.height == 0) return
        val ratio = (videoWidth.toFloat() / videoHeight) / (target.width.toFloat() / target.height)
        target.setTransform(Matrix().apply {
            setScale(minOf(ratio, 1f), minOf(1f / ratio, 1f), target.width / 2f, target.height / 2f)
        })
    }

    private fun releasePlayer() {
        ready = false
        rendered = false
        player?.release()
        player = null
        surface?.release()
        surface = null
    }

    override fun close() {
        closed = true
        view?.surfaceTextureListener = null
        view = null
        releasePlayer()
    }
}

@Composable
internal fun rememberTextureVideo(
    path: String,
    looping: Boolean,
    playing: Boolean,
    muted: Boolean,
    onComplete: () -> Unit = {},
): TextureVideoPlayback {
    val latestComplete by rememberUpdatedState(onComplete)
    val video = remember(path, looping) { TextureVideoPlayback(path, looping) { latestComplete() } }
    SideEffect { video.applyControls(playing, muted) }
    DisposableEffect(video) { onDispose { video.close() } }
    return video
}

@Composable
internal fun TextureVideoCanvas(video: TextureVideoPlayback, modifier: Modifier = Modifier) {
    key(video) {
        AndroidView(factory = video::createView, modifier = modifier.background(GlassInk))
    }
}
