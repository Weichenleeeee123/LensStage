package com.lensstage.app.ui

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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

private fun Still.animaticStillDuration() = motion?.analysis?.durationSeconds
    ?.let { (it * 1000f).coerceIn(2500f, 6000f) } ?: STILL_DURATION_MS

@Composable
internal fun AnimaticPlayer(board: List<Still>, modifier: Modifier = Modifier) {
    var starsOnly by remember { mutableStateOf(false) }
    var playing by remember { mutableStateOf(true) }
    var finished by remember { mutableStateOf(false) }
    var index by remember { mutableIntStateOf(0) }
    var visit by remember { mutableIntStateOf(0) }
    var progress by remember { mutableFloatStateOf(0f) }
    var durationMs by remember { mutableFloatStateOf(0f) }
    val shots = remember(board, starsOnly) { board.withIndex().filter { !starsOnly || it.value.starred } }
    val current = index.coerceAtMost(shots.lastIndex)
    val entry = shots.getOrNull(current)
    val shot = entry?.value

    fun goTo(next: Int) {
        index = next
        finished = false
        progress = 0f
        durationMs = 0f
        visit++
    }

    Column(modifier.fillMaxSize().padding(6.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (shot != null) {
                val summary = shot.motion?.analysis?.primary?.zh ?: MotionType.STATIC.zh
                val seconds = durationMs.takeIf { it > 0f } ?: shot.animaticStillDuration()
                val caption = String.format(Locale.ROOT, "第 %02d / %02d 镜 · %d mm · %s · %.1fs",
                    (entry?.index ?: 0) + 1, board.size, shot.focal, summary, seconds / 1000f)
                Text(caption, Modifier.weight(1f), color = GlassPaper, fontSize = 16.sp, style = MonoNumStyle,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            } else Spacer(Modifier.weight(1f))
            Control("仅播星标", chosen = starsOnly, tier = ControlTier.GHOST, fontSize = 14.sp) {
                starsOnly = !starsOnly
                goTo(0)
            }
        }
        if (shot == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(if (starsOnly) "暂无星标镜头" else "暂无分镜", color = GlassMuted, fontSize = 16.sp)
            }
        } else {
            key(shot.id, shot.videoPath, visit) {
                AnimaticShot(shot, playing, Modifier.weight(1f), onProgress = { fraction, duration ->
                    progress = fraction
                    durationMs = duration
                }) {
                    if (!finished) {
                        if (current < shots.lastIndex) goTo(current + 1)
                        else {
                            progress = 1f
                            finished = true
                            playing = false
                        }
                    }
                }
            }
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val segmentWidth = ((maxWidth - 5.dp * (shots.size - 1)) / shots.size).coerceAtLeast(44.dp)
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    shots.forEachIndexed { i, item ->
                        val fraction = when {
                            i < current -> 1f
                            i == current -> progress
                            else -> 0f
                        }
                        Box(Modifier.width(segmentWidth).height(44.dp)
                            .semantics { contentDescription = "跳到第 ${item.index + 1} 镜" }
                            .spatialClickable { goTo(i) }, contentAlignment = Alignment.Center) {
                            Box(Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(4.dp)).background(GlassTile)) {
                                Box(Modifier.fillMaxHeight().fillMaxWidth(fraction).background(GlassMint))
                            }
                            Text(sequenceLabel(item.index + 1), Modifier.align(Alignment.TopCenter), color = GlassMuted, fontSize = 11.sp)
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically) {
                Control("‹ 上一镜", enabled = current > 0, fontSize = 14.sp) { goTo(current - 1) }
                Control(if (finished) "重播" else if (playing) "暂停" else "播放", tier = ControlTier.PRIMARY, fontSize = 14.sp) {
                    if (finished) goTo(0)
                    playing = !playing
                }
                Control("下一镜 ›", enabled = current < shots.lastIndex, fontSize = 14.sp) { goTo(current + 1) }
            }
        }
    }
}

@Composable
private fun AnimaticShot(
    shot: Still,
    playing: Boolean,
    modifier: Modifier,
    onProgress: (Float, Float) -> Unit,
    onFinished: () -> Unit,
) {
    val context = LocalContext.current
    val latestFinished by rememberUpdatedState(onFinished)
    val updateProgress by rememberUpdatedState(onProgress)
    val stillDuration = shot.animaticStillDuration()
    var elapsedMs by remember { mutableFloatStateOf(0f) }
    var fallbackToStill by remember { mutableStateOf(false) }
    val path = remember(shot.videoPath) { shot.videoPath?.takeIf { File(it).isFile } }
    val video = if (path != null && !fallbackToStill) {
        rememberTextureVideo(path, looping = false, playing = playing, muted = false) { latestFinished() }
    } else null
    val videoFailed = video?.failed == true
    val still by produceState<Pair<Bitmap?, Boolean>>(null to false, shot.image, shot.guide) {
        value = (decodeBoundedBitmap(context, shot.image) ?: decodeBoundedBitmap(context, shot.guide.absolutePath)) to true
    }

    LaunchedEffect(videoFailed) {
        if (videoFailed) {
            elapsedMs = 0f
            fallbackToStill = true
        }
    }
    LaunchedEffect(playing, video, still.second) {
        if (!playing || (video == null && !still.second)) return@LaunchedEffect
        var previous = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            elapsedMs += (now - previous) / 1_000_000f
            previous = now
            if (video == null) {
                val fraction = (elapsedMs / stillDuration).coerceAtMost(1f)
                updateProgress(fraction, stillDuration)
                if (fraction == 1f) {
                    latestFinished()
                    break
                }
            } else if (!video.rendered && elapsedMs >= VIDEO_FALLBACK_MS) {
                elapsedMs = 0f
                fallbackToStill = true
                break
            } else if (video.ready) {
                val duration = video.durationMs.takeIf { it > 0 } ?: VIDEO_FALLBACK_MS
                updateProgress((video.positionMs().toFloat() / duration).coerceAtMost(.99f), duration.toFloat())
                if (elapsedMs >= duration + VIDEO_FALLBACK_MS + VIDEO_GRACE_MS) {
                    latestFinished()
                    break
                }
            }
        }
    }

    BoxWithConstraints(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        val width = minOf(maxWidth, maxHeight * (16f / 9f))
        Box(Modifier.size(width, width * (9f / 16f)).clip(RoundedCornerShape(10.dp)).background(Color.Black)) {
            if (video != null) TextureVideoCanvas(video, Modifier.matchParentSize())
            if (video?.rendered != true) still.first?.let { BoardStill(it, shot.aspectScope) }
            if (shot.aspectScope) ScopeMatte()
            if (shot.actionPrompt.isNotBlank()) {
                StatusPill(shot.actionPrompt, accent = GlassPaper,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(10.dp))
            }
        }
    }
}
