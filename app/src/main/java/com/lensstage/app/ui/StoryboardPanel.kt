package com.lensstage.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lensstage.app.state.FilmProduction
import com.lensstage.app.state.LensStageStore
import com.lensstage.app.state.StoryboardExporter
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.foundation.hover.spatialHoverEffect
import com.pico.spatial.ui.graphics.SpatialHoverStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

private enum class BoardMode(val title: String) {
    STILL("电影剧照"), COMPARE("白模对比"), VIDEO("动态视频"),
}

private suspend fun decodeBoundedBitmap(ctx: Context, path: String?, maxDim: Int = 1280): Bitmap? {
    if (path.isNullOrBlank()) return null
    return withContext(Dispatchers.IO) {
        runCatching {
            fun stream() = if (path.startsWith("asset:")) ctx.assets.open(path.removePrefix("asset:"))
            else File(path).inputStream()
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            stream().use { BitmapFactory.decodeStream(it, null, opts) }
            if (opts.outWidth <= 0 || opts.outHeight <= 0) return@runCatching null
            opts.inJustDecodeBounds = false
            opts.inSampleSize = 1
            while (opts.outWidth / opts.inSampleSize > maxDim) opts.inSampleSize *= 2
            stream().use { BitmapFactory.decodeStream(it, null, opts) }
        }.getOrNull()
    }
}

@Composable
private fun CompareSplitView(
    guideBitmap: Bitmap?,
    stillBitmap: Bitmap?,
    styleLabel: String,
    modifier: Modifier = Modifier
) {
    var split by remember { mutableFloatStateOf(0.5f) }
    var boxWidthPx by remember { mutableFloatStateOf(1f) }
    val density = LocalDensity.current

    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Box(
            Modifier.fillMaxHeight()
                .aspectRatio(16f / 9f, matchHeightConstraintsFirst = true)
                .clip(RoundedCornerShape(10.dp))
                .background(Color(0xFF070709))
                .onSizeChanged { boxWidthPx = it.width.toFloat().coerceAtLeast(1f) }
                .pointerInput(Unit) {
                    detectHorizontalDragGestures { change, dragAmount ->
                        change.consume()
                        split = (split + dragAmount / boxWidthPx).coerceIn(0.05f, 0.95f)
                    }
                }
                .pointerInput(Unit) {
                    detectTapGestures { offset ->
                        split = (offset.x / boxWidthPx).coerceIn(0.05f, 0.95f)
                    }
                }
        ) {
            stillBitmap?.let { bmp ->
                Image(
                    bmp.asImageBitmap(),
                    "电影剧照",
                    Modifier.fillMaxSize(),
                    contentScale = ContentScale.FillBounds
                )
            }
            guideBitmap?.let { bmp ->
                Image(
                    bmp.asImageBitmap(),
                    "白模",
                    Modifier.fillMaxSize().drawWithContent {
                        clipRect(right = size.width * split) {
                            this@drawWithContent.drawContent()
                        }
                    },
                    contentScale = ContentScale.FillBounds
                )
            }

            Box(
                Modifier.offset { IntOffset((boxWidthPx * split - with(density) { 1.25.dp.toPx() }).roundToInt(), 0) }
                    .fillMaxHeight()
                    .width(2.5.dp)
                    .background(GlassMint)
            )
            Box(
                Modifier.align(Alignment.CenterStart)
                    .offset { IntOffset((boxWidthPx * split - with(density) { 18.dp.toPx() }).roundToInt(), 0) }
                    .size(36.dp)
                    .spatialHoverEffect(SpatialHoverStyle.Highlight)
                    .clip(CircleShape)
                    .background(Color(0xEE0B0B0E))
                    .border(2.dp, GlassMint, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Text("↔", color = GlassMint, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            }

            Box(
                Modifier.align(Alignment.TopStart)
                    .padding(10.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color(0xC40A0A0D))
                    .border(1.dp, Color(0x45FFFFFF), RoundedCornerShape(6.dp))
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            ) {
                Text("白模", color = GlassMint, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            }
            Box(
                Modifier.align(Alignment.TopEnd)
                    .padding(10.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color(0xC40A0A0D))
                    .border(1.dp, Color(0x45F5F5F7), RoundedCornerShape(6.dp))
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            ) {
                Text("剧照 · $styleLabel", color = GlassPaper, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
fun StoryboardPanel(slot: Int? = null) {
    val state by LensStageStore.state.collectAsState()
    val frames = remember(state.archivedShots, state.board, slot) {
        if (slot == null) state.board else (state.archivedShots + state.board).filter { state.boardSlot(it.number) == slot }
    }
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var index by remember(frames.lastOrNull()?.id) { mutableIntStateOf(frames.lastIndex.coerceAtLeast(0)) }
    val frame = frames.getOrNull(index)
    var mode by remember(frame?.id) { mutableStateOf(BoardMode.STILL) }
    var endFrame by remember(frame?.id) { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }

    LaunchedEffect(notice) {
        if (notice.isNotBlank()) {
            delay(2600)
            notice = ""
        }
    }
    val arrivalSlot = slot ?: frames.lastOrNull()?.let { state.boardSlot(it.number) }
    val arrival = state.shotArrivals[arrivalSlot]
    var lastPulsed by remember(slot) { mutableStateOf<String?>(null) }
    var pulseTarget by remember(slot) { mutableFloatStateOf(0f) }
    val pulse by animateFloatAsState(pulseTarget, tween(if (pulseTarget > 0f) 75 else 525), label = "shot-arrival")
    LaunchedEffect(arrival?.id) {
        if (arrival == null || lastPulsed == arrival.id || System.nanoTime() - arrival.atNanos > 2_000_000_000L) {
            pulseTarget = 0f
            return@LaunchedEffect
        }
        lastPulsed = arrival.id
        pulseTarget = 1f
        delay(75)
        pulseTarget = 0f
    }

    val nativeVideo = mode == BoardMode.VIDEO && frame?.videoPath != null
    val panelBacking = if (nativeVideo) Modifier else Modifier.glassPanel(22.dp)
    val videoControlBacking = if (nativeVideo) Modifier.glassPanel(9.dp).padding(5.dp) else Modifier
    Column(
        Modifier.fillMaxSize().then(panelBacking).drawWithContent {
            drawContent()
            if (pulse > .01f) {
                drawRoundRect(GlassPaper.copy(alpha = pulse * .68f), cornerRadius = CornerRadius(22.dp.toPx()),
                    style = Stroke(1.5.dp.toPx()))
            }
        }.padding(15.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (frame == null) {
            Text("拍下第一张镜头后，分镜会显示在这里", color = GlassPaper, fontSize = 20.sp)
            return@Column
        }

        val motion = frame.motion
        Row(Modifier.fillMaxWidth().then(videoControlBacking), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(String.format(Locale.ROOT, "镜头 %02d · %d mm", frame.number, frame.focal),
                color = GlassPaper, fontSize = 20.sp, fontWeight = FontWeight.Bold, style = MonoNumStyle)
            if (motion != null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(String.format(Locale.ROOT, "%s · %.1fs", motion.analysis.summaryZh, motion.analysis.durationSeconds),
                        color = GlassMuted, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (mode != BoardMode.VIDEO) {
                        Control(if (endFrame) "尾帧" else "首帧", chosen = endFrame, fontSize = 14.sp) { endFrame = !endFrame }
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().then(videoControlBacking), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            for (tab in BoardMode.entries) {
                Control(tab.title, chosen = mode == tab, modifier = Modifier.weight(1f)) { mode = tab }
            }
        }

        val guidePath = if (motion != null && endFrame) motion.endGuide.absolutePath else frame.guide.absolutePath
        val image = if (motion != null && endFrame) motion.endImage else frame.image
        val source = if (motion != null && endFrame) motion.endSource else frame.source
        val stillPath = image?.takeUnless { it == guidePath }
        val pending = image == null && source == "生成中"
        Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
            if (mode == BoardMode.VIDEO) {
                val path = remember(frame.videoPath) { frame.videoPath?.takeIf { File(it).isFile } }
                if (path != null) {
                    SpatialVideoPlayer(path, frame.videoSource ?: "动态视频", Modifier.fillMaxSize())
                } else {
                    val work by FilmProduction.videoWork.collectAsState()
                    val job = work[frame.id]
                    val start = frame.image ?: frame.guide.absolutePath
                    val picture by produceState<Bitmap?>(null, start) { value = decodeBoundedBitmap(ctx, start) }
                    picture?.let { Image(it.asImageBitmap(), "动态分镜首帧", Modifier.fillMaxSize().alpha(.44f), contentScale = ContentScale.Fit) }
                    val waitingForStills = (frame.image == null && frame.source == "生成中") ||
                        (motion != null && motion.endImage == null && motion.endSource == "生成中")
                    Column(Modifier.glassPanel(14.dp).padding(14.dp), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        when {
                            job?.active == true -> StatusPill(job.message, pulsing = true)
                            waitingForStills -> StatusPill("正在准备剧照…", pulsing = true)
                            else -> {
                                Control("生成动态分镜", chosen = true,
                                    fontSize = 17.sp, hapticType = HapticStrong) {
                                    FilmProduction.generateVideo(ctx.applicationContext, frame, state.props)
                                }
                                Text(job?.message ?: when {
                                    motion != null -> "基于首尾帧与录制运镜"
                                    frame.image == null -> "基于当前白模"
                                    else -> "基于当前电影剧照"
                                },
                                    color = GlassMuted, fontSize = 14.sp)
                            }
                        }
                    }
                }
            } else key(frame.id, endFrame) {
                val guide by produceState<Bitmap?>(null, guidePath) { value = decodeBoundedBitmap(ctx, guidePath) }
                val still by produceState<Bitmap?>(null, stillPath) { value = decodeBoundedBitmap(ctx, stillPath) }
                if (mode == BoardMode.COMPARE && still != null) {
                    CompareSplitView(guide, still, frame.style.label, Modifier.fillMaxSize())
                } else {
                    val blend by animateFloatAsState(if (still == null) 0f else 1f, tween(300), label = "still-reveal")
                    guide?.let { Image(it.asImageBitmap(), "白模构图", Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
                    still?.let { Image(it.asImageBitmap(), "电影剧照", Modifier.fillMaxSize().alpha(blend), contentScale = ContentScale.Fit) }
                    if (still == null) {
                        val caption = if (pending) "白模构图 · 正在生成电影剧照…" else "白模构图 · $source"
                        StatusPill(caption, pulsing = pending, modifier = Modifier.align(Alignment.BottomCenter).padding(8.dp))
                    }
                }
            }
            if (notice.isNotBlank()) {
                StatusPill(notice, modifier = Modifier.align(Alignment.BottomCenter).padding(8.dp))
            }
        }

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (frames.size > 1) {
                    Control("‹", enabled = index > 0) { index-- }
                    Text("${index + 1} / ${frames.size}", color = GlassMuted, fontSize = 15.sp, style = MonoNumStyle)
                    Control("›", enabled = index + 1 < frames.size) { index++ }
                }
            }
            Control(if (exporting) "导出中…" else "导出制片包", chosen = true, enabled = !exporting,
                fontSize = 16.sp, hapticType = HapticStrong) {
                exporting = true
                val props = state.props
                scope.launch {
                    try {
                        val result = withContext(Dispatchers.IO) { StoryboardExporter.export(ctx, frame, props) }
                        notice = "已导出 ${result.files.size} 个文件"
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        notice = "制片包导出失败"
                    } finally {
                        exporting = false
                    }
                }
            }
        }
    }
}
