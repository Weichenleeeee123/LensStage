package com.lensstage.app.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lensstage.app.domain.MotionType
import com.lensstage.app.domain.Still
import com.pico.spatial.ui.design.Text
import java.io.File
import java.util.Locale

private const val STILL_DURATION_MS = 2_500f
private const val VIDEO_FALLBACK_MS = 6_000
private const val VIDEO_GRACE_MS = 2_000

@Composable
internal fun AnimaticPlayer(board: List<Still>, close: () -> Unit, modifier: Modifier = Modifier) {
    var starsOnly by remember { mutableStateOf(false) }
    var playing by remember { mutableStateOf(true) }
    var finished by remember { mutableStateOf(false) }
    var index by remember { mutableIntStateOf(0) }
    var visit by remember { mutableIntStateOf(0) }
    val shots = remember(board, starsOnly) { if (starsOnly) board.filter { it.starred } else board }
    val current = index.coerceAtMost(shots.lastIndex)
    val shot = shots.getOrNull(current)

    fun goTo(next: Int) {
        index = next
        finished = false
        visit++
    }

    Column(
        modifier.fillMaxSize().glassPanel(22.dp).padding(15.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("连播预演", color = GlassPaper, fontSize = 19.sp)
            Spacer(Modifier.weight(1f))
            Control("仅播星标", chosen = starsOnly, fontSize = 14.sp) {
                starsOnly = !starsOnly
                goTo(0)
            }
            Control("关闭", fontSize = 14.sp, onClick = close)
        }
        if (shot == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(if (starsOnly) "当前场次暂无星标镜头" else "当前场次暂无分镜", color = GlassMuted, fontSize = 16.sp)
            }
        } else {
            val summary = shot.motion?.analysis?.summaryZh ?: MotionType.STATIC.zh
            Text(String.format(Locale.ROOT, "镜头 %02d · %d mm · %s", shot.number, shot.focal, summary),
                color = GlassPaper, fontSize = 15.sp, style = MonoNumStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
            key(shot.id, shot.videoPath, visit) {
                AnimaticShot(shot, playing, Modifier.weight(1f)) {
                    if (!finished) {
                        if (current < shots.lastIndex) goTo(current + 1)
                        else {
                            finished = true
                            playing = false
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Control("‹ 上一镜", enabled = current > 0, fontSize = 14.sp) { goTo(current - 1) }
                Control(if (finished) "重播" else if (playing) "暂停" else "播放", chosen = true, fontSize = 14.sp) {
                    if (finished) goTo(0)
                    playing = !playing
                }
                Control("下一镜 ›", enabled = current < shots.lastIndex, fontSize = 14.sp) { goTo(current + 1) }
                Spacer(Modifier.weight(1f))
                Text("${current + 1} / ${shots.size}", color = GlassMuted, fontSize = 14.sp, style = MonoNumStyle)
            }
        }
    }
}

@Composable
private fun AnimaticShot(shot: Still, playing: Boolean, modifier: Modifier, onFinished: () -> Unit) {
    val context = LocalContext.current
    val latestFinished by rememberUpdatedState(onFinished)
    var progress by remember { mutableFloatStateOf(0f) }
    var elapsedMs by remember { mutableFloatStateOf(0f) }
    var fallbackToStill by remember { mutableStateOf(false) }
    val path = remember(shot.videoPath) { shot.videoPath?.takeIf { File(it).isFile } }
    val video = if (path != null && !fallbackToStill) {
        rememberTextureVideo(path, looping = false, playing = playing, muted = false) {
            progress = 1f
            latestFinished()
        }
    } else null
    val videoFailed = video?.failed == true
    val still by produceState<Pair<Bitmap?, Boolean>>(null to false, shot.image, shot.guide) {
        val bitmap = decodeBoundedBitmap(context, shot.image) ?: decodeBoundedBitmap(context, shot.guide.absolutePath)
        value = bitmap to true
    }

    LaunchedEffect(videoFailed) {
        if (videoFailed) {
            progress = 0f
            elapsedMs = 0f
            fallbackToStill = true
        }
    }
    LaunchedEffect(playing, video, still.second) {
        if (!playing || (video == null && !still.second)) return@LaunchedEffect
        var previous = withFrameNanos { it }
        while (progress < 1f) {
            val now = withFrameNanos { it }
            elapsedMs += (now - previous) / 1_000_000f
            previous = now
            if (video == null) {
                progress = (elapsedMs / STILL_DURATION_MS).coerceAtMost(1f)
                if (progress >= 1f) latestFinished()
            } else if (!video.rendered && elapsedMs >= VIDEO_FALLBACK_MS) {
                progress = 0f
                elapsedMs = 0f
                fallbackToStill = true
                break
            } else if (video.ready) {
                val duration = video.durationMs.takeIf { it > 0 } ?: VIDEO_FALLBACK_MS
                progress = (video.positionMs().toFloat() / duration).coerceAtMost(.99f)
                if (elapsedMs >= duration + VIDEO_FALLBACK_MS + VIDEO_GRACE_MS) {
                    progress = 1f
                    latestFinished()
                }
            }
        }
    }

    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
            if (video != null) {
                val width = minOf(maxWidth, maxHeight * (16f / 9f))
                TextureVideoCanvas(video, Modifier.size(width, width * (9f / 16f)))
            }
            if (video?.rendered != true) {
                still.first?.let {
                    Image(it.asImageBitmap(), "镜头 ${shot.number} 首帧", Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(3.dp).background(GlassTile)) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(progress).background(GlassPaper))
        }
    }
}
