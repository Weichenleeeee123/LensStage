package com.lensstage.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lensstage.app.state.FilmProduction
import com.lensstage.app.state.LensStageStore
import com.lensstage.app.state.generatedReferencePath
import com.lensstage.app.domain.SCOPE_ASPECT
import com.lensstage.app.domain.Still
import com.lensstage.app.domain.scopeBarPixels
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.foundation.hover.spatialHoverEffect
import com.pico.spatial.ui.graphics.SpatialHoverStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

private enum class BoardMode(val title: String) {
    STILL("剧照"), COMPARE("对比"), VIDEO("视频"),
}

private const val BOARD_FRAME_ASPECT = 16f / 9f
private const val SCOPE_FRACTION = BOARD_FRAME_ASPECT / SCOPE_ASPECT

@Composable
private fun BoxScope.ScopeMatte() {
    Canvas(Modifier.matchParentSize()) {
        val height = scopeBarPixels(size.width.roundToInt(), size.height.roundToInt()).toFloat()
        drawRect(Color.Black, size = Size(size.width, height))
        drawRect(Color.Black, topLeft = Offset(0f, size.height - height), size = Size(size.width, height))
    }
}

@Composable
private fun BoxScope.BoardStill(bitmap: Bitmap, aspectScope: Boolean, alpha: Float = 1f) {
    // Native widescreen frames occupy the aperture. A 16:9 frame retains its baked guide alignment.
    val nativeScope = aspectScope && bitmap.width.toFloat() / bitmap.height > 2.2f
    val frame = Modifier.align(Alignment.Center).fillMaxWidth().fillMaxHeight(if (nativeScope) SCOPE_FRACTION else 1f)
    Image(bitmap.asImageBitmap(), "电影剧照", frame.alpha(alpha), contentScale = ContentScale.FillBounds)
}

internal suspend fun decodeBoundedBitmap(ctx: Context, path: String?, maxDim: Int = 1280): Bitmap? {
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
            while (maxOf(opts.outWidth, opts.outHeight) / opts.inSampleSize > maxDim) opts.inSampleSize *= 2
            stream().use { BitmapFactory.decodeStream(it, null, opts) }
        }.getOrNull()
    }
}

@Composable
private fun CompareSplitView(
    guideBitmap: Bitmap?,
    stillBitmap: Bitmap?,
    styleLabel: String,
    aspectScope: Boolean,
    modifier: Modifier = Modifier
) {
    var split by remember { mutableFloatStateOf(0.5f) }
    var boxWidthPx by remember { mutableFloatStateOf(1f) }
    val density = LocalDensity.current

    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Box(
            Modifier.fillMaxHeight()
                .aspectRatio(BOARD_FRAME_ASPECT, matchHeightConstraintsFirst = true)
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
            stillBitmap?.let { BoardStill(it, aspectScope) }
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

            if (aspectScope) ScopeMatte()
            Box(
                Modifier.align(Alignment.CenterStart)
                    .offset { IntOffset((boxWidthPx * split - with(density) { 1.25.dp.toPx() }).roundToInt(), 0) }
                    .fillMaxHeight(if (aspectScope) SCOPE_FRACTION else 1f)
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
fun StoryboardPanel(slot: Int? = null, inStudio: Boolean = false) {
    val store = LensStageStore
    val state by store.state.collectAsState()
    var showHistory by rememberSaveable { mutableStateOf(false) }
    // A history request belongs to the MR window opened by the project drawer.
    LaunchedEffect(state.openHistorySeq) {
        if (!inStudio && state.openHistorySeq > 0L && state.archivedShots.isNotEmpty()) showHistory = true
    }
    LaunchedEffect(state.archivedShots.isEmpty()) {
        if (state.archivedShots.isEmpty()) showHistory = false
    }
    val frames = remember(state.archivedShots, state.board, slot, showHistory) {
        val shots = if (showHistory) state.archivedShots else state.board
        if (slot == null) shots else shots.filter { state.boardSlot(it.number) == slot }
    }
    val ctx = LocalContext.current
    val newest = frames.maxByOrNull { it.number }
    var selectedId by remember(showHistory, slot) { mutableStateOf<String?>(null) }
    LaunchedEffect(newest?.id) { selectedId = newest?.id }
    val index = frames.indexOfFirst { it.id == selectedId }.takeIf { it >= 0 }
        ?: frames.indexOfFirst { it.id == newest?.id }
    val frame = frames.getOrNull(index)
    var mode by remember(frame?.id) { mutableStateOf(BoardMode.STILL) }
    var endFrame by remember(frame?.id) { mutableStateOf(false) }
    var actionsOpen by remember { mutableStateOf(false) }
    var showPrompt by remember(frame?.id) { mutableStateOf(false) }
    var confirmDelete by remember(frame?.id, actionsOpen) { mutableStateOf(false) }
    var animatic by remember { mutableStateOf(false) }
    var exportFrame by remember { mutableStateOf<Still?>(null) }
    var notice by remember { mutableStateOf("") }

    LaunchedEffect(confirmDelete) {
        if (confirmDelete) {
            delay(3000)
            confirmDelete = false
        }
    }
    LaunchedEffect(notice) {
        if (notice.isNotBlank()) {
            delay(2600)
            notice = ""
        }
    }
    val arrival = if (showHistory) null else if (slot != null) state.shotArrivals[slot]
        else state.shotArrivals.values.maxByOrNull { it.atNanos }
    var lastPulsed by remember(slot) { mutableStateOf<String?>(null) }
    var pulseTarget by remember(slot) { mutableFloatStateOf(0f) }
    val pulse by animateFloatAsState(pulseTarget, tween(if (pulseTarget > 0f) 75 else 525), label = "shot-arrival")
    LaunchedEffect(arrival?.id) {
        if (arrival == null || lastPulsed == arrival.id || System.nanoTime() - arrival.atNanos > 2_000_000_000L) {
            pulseTarget = 0f
            return@LaunchedEffect
        }
        lastPulsed = arrival.id
        selectedId = arrival.id
        pulseTarget = 1f
        delay(75)
        pulseTarget = 0f
    }

    exportFrame?.let { shot ->
        StoryboardExportSheet(state, shot, archived = showHistory, close = { exportFrame = null })
        return
    }
    if (animatic) {
        AnimaticPlayer(frames, close = { animatic = false })
        return
    }
    val path = if (mode == BoardMode.VIDEO) remember(frame?.videoPath) {
        frame?.videoPath?.takeIf { File(it).isFile }
    } else null
    val nativeVideo = !inStudio && path != null
    val panelBacking = if (nativeVideo) Modifier else Modifier.glassPanel(22.dp)
    val videoControlBacking = if (nativeVideo) Modifier.glassPanel(9.dp) else Modifier
    Column(
        Modifier.fillMaxSize().then(panelBacking).drawWithContent {
            drawContent()
            if (pulse > .01f) {
                drawRoundRect(GlassPaper.copy(alpha = pulse * .68f), cornerRadius = CornerRadius(22.dp.toPx()),
                    style = Stroke(1.5.dp.toPx()))
            }
        }.padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        val motion = frame?.motion
        val anchor = frame != null && state.anchorShotId == frame.id
        Row(Modifier.fillMaxWidth().height(44.dp).then(videoControlBacking),
            horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically) {
                val caption = frame?.let { String.format(Locale.ROOT, "#%02d · %dmm", it.number, it.focal) }
                    ?: if (showHistory) "历史分镜" else "分镜台"
                Text(caption, modifier = Modifier.widthIn(max = 125.dp), color = GlassPaper, fontSize = 16.sp,
                    fontWeight = FontWeight.Bold, style = MonoNumStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (anchor) Text("基准", color = GlassAmber, fontSize = 14.sp)
                if (motion != null && mode != BoardMode.VIDEO) {
                    Control(if (endFrame) "尾帧" else "首帧", chosen = endFrame, fontSize = 14.sp,
                        horizontalPadding = 7.dp, tier = ControlTier.GHOST) { endFrame = !endFrame }
                }
            }
            if (frame != null) {
                Row(Modifier.clip(RoundedCornerShape(12.dp)).background(GlassTile)) {
                    for (tab in BoardMode.entries) {
                        Control(tab.title, chosen = mode == tab, fontSize = 15.sp, horizontalPadding = 10.dp,
                            tier = ControlTier.GHOST) { mode = tab }
                    }
                }
            }
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically) {
                if (state.archivedShots.isNotEmpty()) {
                    Control("历史", chosen = showHistory, fontSize = 14.sp, horizontalPadding = 8.dp,
                        tier = ControlTier.GHOST) {
                        actionsOpen = false
                        showHistory = !showHistory
                    }
                }
                if (frame != null) {
                    Control(if (frame.starred) "★" else "☆", chosen = frame.starred, horizontalPadding = 6.dp,
                        tier = ControlTier.GHOST, accentText = GlassAmber.takeIf { frame.starred },
                        modifier = Modifier.semantics { contentDescription = if (frame.starred) "取消星标" else "加星标" }) {
                        runCatching { store.toggleStar(frame.id) }.onFailure { notice = "星标保存失败" }
                    }
                    Control("⋯", chosen = actionsOpen, horizontalPadding = 6.dp, tier = ControlTier.GHOST,
                        modifier = Modifier.semantics { contentDescription = "镜头操作" }) { actionsOpen = !actionsOpen }
                }
            }
        }
        if (frame == null) {
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                Text(if (showHistory) "暂无历史分镜" else "拍下第一张镜头后，分镜会显示在这里",
                    color = GlassMuted, fontSize = 18.sp)
            }
            return@Column
        }

        val boardPosition = state.board.indexOfFirst { it.id == frame.id }
        val videoWork by FilmProduction.videoWork.collectAsState()
        val job = videoWork[frame.id]
        val waitingForStills = frame.source == "生成中" || (motion != null && motion.endSource == "生成中")
        if (actionsOpen) {
            Row(Modifier.fillMaxWidth().then(videoControlBacking), horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Control(if (anchor) "取消基准" else "设为基准", chosen = anchor, enabled = anchor || frame.generatedReferencePath() != null,
                    fontSize = 14.sp, horizontalPadding = 8.dp, tier = ControlTier.GHOST) {
                    store.setAnchorShot(frame.id.takeUnless { anchor })
                }
                Control("⌖ 复拍", fontSize = 14.sp, horizontalPadding = 8.dp, tier = ControlTier.GHOST) {
                    store.jumpToShotCamera(frame)
                }
                Control("↺ 重绘", enabled = !waitingForStills && job?.active != true,
                    fontSize = 14.sp, horizontalPadding = 8.dp, tier = ControlTier.GHOST) {
                    runCatching { FilmProduction.rerollStill(ctx.applicationContext, frame, store.state.value, frame.actionPrompt) }
                        .onFailure { notice = "重绘启动失败" }
                }
                Control("表演词", chosen = showPrompt || mode == BoardMode.VIDEO, enabled = mode != BoardMode.VIDEO,
                    fontSize = 14.sp, horizontalPadding = 8.dp, tier = ControlTier.GHOST) { showPrompt = !showPrompt }
                Spacer(Modifier.weight(1f))
                Control("◀", enabled = boardPosition > 0, fontSize = 14.sp, horizontalPadding = 6.dp, tier = ControlTier.GHOST,
                    modifier = Modifier.semantics { contentDescription = "镜头前移" }) {
                    runCatching { store.reorderShot(frame.id, -1) }.onFailure { notice = "顺序保存失败" }
                }
                Control("▶", enabled = boardPosition in 0 until state.board.lastIndex, fontSize = 14.sp,
                    horizontalPadding = 6.dp, tier = ControlTier.GHOST, modifier = Modifier.semantics { contentDescription = "镜头后移" }) {
                    runCatching { store.reorderShot(frame.id, 1) }.onFailure { notice = "顺序保存失败" }
                }
                Control(if (confirmDelete) "确认删?" else "删除", chosen = confirmDelete, fontSize = 14.sp,
                    horizontalPadding = 8.dp, tier = ControlTier.DANGER) {
                    if (confirmDelete) {
                        confirmDelete = false
                        runCatching { store.deleteShot(frame.id, ctx.applicationContext) }.onFailure { notice = "镜头移除失败" }
                    } else confirmDelete = true
                }
            }
        }
        if (showPrompt || mode == BoardMode.VIDEO) {
            Row(Modifier.fillMaxWidth().then(videoControlBacking), horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                ShotActionField(frame.actionPrompt, Modifier.weight(1f)) { action ->
                    runCatching { store.updateShotActionPrompt(frame.id, action) }
                        .onFailure { notice = "表演词保存失败" }
                }
                if (path != null) {
                    if (job?.active == true) VideoGenerationStatus(frame.id, job.message)
                    else {
                        job?.let { StatusPill(it.message) }
                        Control("重新生成视频", enabled = !waitingForStills, fontSize = 14.sp) {
                            FilmProduction.generateVideo(ctx.applicationContext, frame, state.props)
                        }
                    }
                }
            }
        }

        val guidePath = if (motion != null && endFrame) motion.endGuide.absolutePath else frame.guide.absolutePath
        val image = if (motion != null && endFrame) motion.endImage else frame.image
        val source = if (motion != null && endFrame) motion.endSource else frame.source
        val stillPath = image?.takeUnless { it == guidePath }
        val pending = image == null && source == "生成中"
        Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
            if (mode == BoardMode.VIDEO) {
                if (path != null) {
                    SpatialVideoPlayer(path, frame.videoSource ?: "动态视频", useEcsSurface = !inStudio,
                        modifier = Modifier.fillMaxSize())
                } else {
                    val start = frame.image ?: frame.guide.absolutePath
                    val picture by produceState<Bitmap?>(null, start) { value = decodeBoundedBitmap(ctx, start) }
                    picture?.let { Image(it.asImageBitmap(), "动态分镜首帧", Modifier.fillMaxSize().alpha(.44f), contentScale = ContentScale.Fit) }
                    Column(Modifier.glassPanel(14.dp).padding(14.dp), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        when {
                            job?.active == true -> VideoGenerationStatus(frame.id, job.message)
                            waitingForStills -> StatusPill("正在准备剧照…", pulsing = true)
                            else -> {
                                Control("生成动态分镜", chosen = true,
                                    fontSize = 17.sp, hapticType = HapticStrong, tier = ControlTier.PRIMARY) {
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
                    CompareSplitView(guide, still, frame.style.label, frame.aspectScope, Modifier.fillMaxSize())
                } else {
                    val blend by animateFloatAsState(if (still == null) 0f else 1f, tween(300), label = "still-reveal")
                    if (frame.aspectScope) {
                        Box(Modifier.fillMaxHeight().aspectRatio(BOARD_FRAME_ASPECT, matchHeightConstraintsFirst = true)
                            .clip(RoundedCornerShape(10.dp)).background(Color.Black)) {
                            guide?.let { Image(it.asImageBitmap(), "白模构图", Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds) }
                            still?.let { BoardStill(it, aspectScope = true, alpha = blend) }
                            ScopeMatte()
                        }
                    } else {
                        guide?.let { Image(it.asImageBitmap(), "白模构图", Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
                        still?.let { Image(it.asImageBitmap(), "电影剧照", Modifier.fillMaxSize().alpha(blend), contentScale = ContentScale.Fit) }
                    }
                    if (still == null) {
                        val caption = if (pending) "白模构图 · 正在生成电影剧照…" else "白模构图 · $source"
                        StatusPill(caption, pulsing = pending, modifier = Modifier.align(Alignment.BottomCenter).padding(8.dp))
                    } else if (waitingForStills) {
                        StatusPill("正在重绘剧照…", pulsing = true, modifier = Modifier.align(Alignment.BottomCenter).padding(8.dp))
                    }
                }
            }
            if (notice.isNotBlank()) {
                StatusPill(notice, modifier = Modifier.align(Alignment.BottomCenter).padding(8.dp))
            } else if (path != null && job != null) {
                StatusPill(job.message, pulsing = job.active, modifier = Modifier.align(Alignment.BottomCenter).padding(8.dp))
            } else if (motion != null && mode != BoardMode.VIDEO) {
                Text(String.format(Locale.ROOT, "%s · %.1fs", motion.analysis.summaryZh, motion.analysis.durationSeconds),
                    modifier = Modifier.align(Alignment.TopStart).padding(8.dp).glassPanel(8.dp).padding(horizontal = 8.dp, vertical = 4.dp),
                    color = GlassPaper, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }

        Row(Modifier.fillMaxWidth().height(68.dp).then(videoControlBacking), horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            StoryboardFilmstrip(frames, frame.id, index, state.anchorShotId, Modifier.weight(1f)) { selectedId = it }
            Control("▶ 预演", fontSize = 15.sp, horizontalPadding = 10.dp) { animatic = true }
            Control("↗ 导出", fontSize = 15.sp, horizontalPadding = 10.dp, tier = ControlTier.PRIMARY) {
                exportFrame = frame
            }
        }
    }
}

@Composable
private fun VideoGenerationStatus(id: String, message: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        StatusPill(message, pulsing = true)
        Control("取消", fontSize = 14.sp, tier = ControlTier.GHOST) { FilmProduction.cancelVideo(id) }
    }
}

@Composable
private fun StoryboardFilmstrip(
    frames: List<Still>,
    selectedId: String,
    selectedIndex: Int,
    anchorId: String?,
    modifier: Modifier,
    onSelect: (String) -> Unit
) {
    val context = LocalContext.current
    val scroll = rememberScrollState()
    val density = LocalDensity.current
    var viewport by remember { mutableIntStateOf(0) }
    LaunchedEffect(selectedId, selectedIndex, viewport) {
        if (viewport == 0) return@LaunchedEffect
        val start = with(density) { (90.dp * selectedIndex).roundToPx() }
        val end = start + with(density) { 84.dp.roundToPx() }
        val target = when {
            start < scroll.value -> start
            end > scroll.value + viewport -> end - viewport
            else -> scroll.value
        }
        scroll.scrollTo(target.coerceIn(0, scroll.maxValue))
    }
    Row(modifier.onSizeChanged { viewport = it.width }.horizontalScroll(scroll),
        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        for (shot in frames) key(shot.id) {
            val guide = shot.guide.absolutePath
            val picture by produceState<Bitmap?>(null, shot.image, guide, context) {
                value = decodeBoundedBitmap(context, shot.image, maxDim = 192)
                    ?: decodeBoundedBitmap(context, guide, maxDim = 192)
            }
            val selected = shot.id == selectedId
            val anchored = shot.id == anchorId
            val shape = RoundedCornerShape(8.dp)
            val caption = String.format(Locale.ROOT, "#%02d", shot.number)
            Box(Modifier.size(84.dp, 54.dp).clip(shape).background(GlassTile)
                .border(if (selected) 2.dp else 1.dp, if (selected) GlassMint else GlassTileBorder, shape)
                .semantics { contentDescription = "镜头 ${shot.number}" }
                .spatialClickable { onSelect(shot.id) }) {
                Box(Modifier.fillMaxSize().padding(2.dp).clip(RoundedCornerShape(6.dp))) {
                    picture?.let {
                        Image(it.asImageBitmap(), contentDescription = null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    }
                    Row(Modifier.align(Alignment.BottomStart).background(Color(0xCE09090B)).padding(horizontal = 5.dp, vertical = 2.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(caption, color = GlassPaper, fontSize = 12.sp, style = MonoNumStyle)
                        if (shot.starred) Text("★", color = GlassAmber, fontSize = 12.sp)
                        if (anchored) Box(Modifier.size(5.dp).background(GlassAmber, CircleShape))
                    }
                }
            }
        }
    }
}

@Composable
private fun ShotActionField(value: String, modifier: Modifier, onEdit: (String) -> Unit) {
    BasicTextField(
        value = value,
        onValueChange = onEdit,
        singleLine = true,
        textStyle = TextStyle(color = GlassPaper, fontSize = 15.sp),
        cursorBrush = SolidColor(GlassPaper),
        modifier = modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(10.dp))
            .background(GlassInk).border(1.dp, GlassTileBorder, RoundedCornerShape(10.dp))
            .spatialHoverEffect(SpatialHoverStyle.Highlight),
        decorationBox = { field ->
            Box(Modifier.padding(horizontal = 10.dp), contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty()) {
                    Text("单镜表演/动作，如：侦探缓缓抬头望向镜头，雨水滑落帽檐",
                        color = GlassMuted, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                field()
            }
        }
    )
}
