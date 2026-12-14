package com.lensstage.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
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
import com.lensstage.app.DESK_ID
import com.lensstage.app.ai.MediaProvider
import com.lensstage.app.domain.MotionType
import com.lensstage.app.state.FilmProduction
import com.lensstage.app.state.LensStageStore
import com.lensstage.app.state.SetState
import com.lensstage.app.state.generatedEndPath
import com.lensstage.app.state.generatedReferencePath
import com.lensstage.app.domain.SCOPE_ASPECT
import com.lensstage.app.domain.Still
import com.lensstage.app.domain.scopeBarPixels
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.foundation.hover.spatialHoverEffect
import com.pico.spatial.ui.graphics.SpatialHoverStyle
import com.pico.spatial.ui.platform.containers.LocalSpatialNavigator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

private enum class BoardMode(val title: String) {
    STILL("剧照"), COMPARE("对比"), VIDEO("动态"),
}

private const val BOARD_FRAME_ASPECT = 16f / 9f
private const val SCOPE_FRACTION = BOARD_FRAME_ASPECT / SCOPE_ASPECT
internal const val SHOT_REVEAL_MS = 800

@Composable
internal fun BoxScope.ScopeMatte() {
    Canvas(Modifier.matchParentSize()) {
        val height = scopeBarPixels(size.width.roundToInt(), size.height.roundToInt()).toFloat()
        drawRect(Color.Black, size = Size(size.width, height))
        drawRect(Color.Black, topLeft = Offset(0f, size.height - height), size = Size(size.width, height))
    }
}

@Composable
internal fun BoxScope.BoardStill(bitmap: Bitmap, aspectScope: Boolean, alpha: Float = 1f, tint: ColorFilter? = null) {
    // Native widescreen frames occupy the aperture. A 16:9 frame retains its baked guide alignment.
    val nativeScope = aspectScope && bitmap.width.toFloat() / bitmap.height > 2.2f
    val frame = Modifier.align(Alignment.Center).fillMaxWidth().fillMaxHeight(if (nativeScope) SCOPE_FRACTION else 1f)
    Image(bitmap.asImageBitmap(), "电影剧照", frame.alpha(alpha), contentScale = ContentScale.FillBounds, colorFilter = tint)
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
    modifier: Modifier = Modifier,
    reveal: Boolean = false,
) {
    var split by remember(reveal) { mutableFloatStateOf(if (reveal) 1f else .5f) }
    var dragged by remember(reveal) { mutableStateOf(false) }
    var boxWidthPx by remember { mutableFloatStateOf(1f) }
    val density = LocalDensity.current
    LaunchedEffect(reveal, dragged, stillBitmap != null && guideBitmap != null) {
        if (reveal && !dragged && stillBitmap != null && guideBitmap != null) {
            Animatable(split).animateTo(0f, tween(SHOT_REVEAL_MS, easing = FastOutSlowInEasing)) { split = value }
        }
    }

    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Box(
            Modifier.fillMaxHeight()
                .aspectRatio(BOARD_FRAME_ASPECT, matchHeightConstraintsFirst = true)
                .clip(RoundedCornerShape(10.dp))
                .background(Color(0xFF070709))
                .onSizeChanged { boxWidthPx = it.width.toFloat().coerceAtLeast(1f) }
                .pointerInput(Unit) {
                    detectHorizontalDragGestures(onDragStart = { dragged = true }) { change, dragAmount ->
                        change.consume()
                        split = (split + dragAmount / boxWidthPx).coerceIn(0f, 1f)
                    }
                }
                .pointerInput(Unit) {
                    detectTapGestures { offset ->
                        dragged = true
                        split = (offset.x / boxWidthPx).coerceIn(0f, 1f)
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
                    .offset {
                        val radius = with(density) { 22.dp.toPx() }
                        IntOffset((boxWidthPx * split - radius).coerceIn(0f, (boxWidthPx - 2f * radius).coerceAtLeast(0f)).roundToInt(), 0)
                    }
                    .size(44.dp)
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
                Text(styleLabel, color = GlassPaper, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

private enum class ReviewTab(val title: String) {
    BOARD("审片"), ANIMATIC("连播"), DELIVERY("导出"),
}

@Composable
fun StoryboardPanel(slot: Int? = null, inStudio: Boolean = false) {
    if (inStudio) {
        StudioDailiesCard()
        return
    }
    val store = LensStageStore
    val state by store.state.collectAsState()
    val batch by FilmProduction.batchWork.collectAsState()
    val ctx = LocalContext.current
    val navigator = LocalSpatialNavigator.current
    var tab by rememberSaveable { mutableStateOf(ReviewTab.BOARD) }
    var showHistory by rememberSaveable { mutableStateOf(false) }
    var advanced by rememberSaveable { mutableStateOf(false) }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var starsOnly by rememberSaveable { mutableStateOf(false) }
    var forceShotScope by rememberSaveable { mutableStateOf(false) }
    var mode by remember(selectedId) { mutableStateOf(BoardMode.STILL) }

    LaunchedEffect(state.openHistorySeq) {
        if (state.openHistorySeq > 0L && state.archivedShots.isNotEmpty()) {
            advanced = true
            showHistory = true
            starsOnly = false
            selectedId = null
            tab = ReviewTab.BOARD
        }
    }
    LaunchedEffect(state.archivedShots.isEmpty()) {
        if (state.archivedShots.isEmpty() && showHistory) {
            showHistory = false
            selectedId = null
            tab = ReviewTab.BOARD
        }
    }

    val frames = remember(state.board, state.archivedShots, showHistory, slot) {
        val shots = if (showHistory) state.archivedShots else state.board
        if (slot == null) shots else shots.filter { state.boardSlot(it.number) == slot }
    }
    val frame = frames.firstOrNull { it.id == selectedId }
    val sequence = frames.indexOfFirst { it.id == selectedId } + 1
    val videoPath = frame?.videoPath
    val path = if (tab == ReviewTab.BOARD && mode == BoardMode.VIDEO) remember(videoPath) {
        videoPath?.takeIf { File(it).isFile }
    } else null
    val nativeVideo = !inStudio && path != null
    val panelBacking = if (nativeVideo) Modifier else Modifier.glassPanel(22.dp)
    val barBacking = if (nativeVideo) Modifier.glassPanel(9.dp) else Modifier

    Column(
        Modifier.fillMaxSize().then(panelBacking).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Row(Modifier.fillMaxWidth().then(barBacking), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.clip(RoundedCornerShape(12.dp)).background(GlassTile)) {
                for (destination in ReviewTab.entries) {
                    Control(destination.title, chosen = tab == destination, tier = ControlTier.GHOST) {
                        if (destination == ReviewTab.BOARD && tab != destination) selectedId = null
                        forceShotScope = false
                        tab = destination
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            if (advanced && state.archivedShots.isNotEmpty()) {
                Control("历史 (${state.archivedShots.size})", chosen = showHistory, tier = ControlTier.GHOST) {
                    showHistory = !showHistory
                    selectedId = null
                    starsOnly = false
                    tab = ReviewTab.BOARD
                }
            }
            Control(if (advanced) "高级 ▴" else "高级 ▾", chosen = advanced, tier = ControlTier.GHOST) {
                advanced = !advanced
                if (!advanced) starsOnly = false
            }
        }

        when (tab) {
            ReviewTab.BOARD -> {
                if (frame == null) {
                    val pending = remember(frames, showHistory) {
                        if (showHistory) emptyList() else frames.filter {
                            it.generatedReferencePath() == null && it.source != "生成中"
                        }
                    }
                    val starredCount = frames.count(Still::starred)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("${frames.size} 张${if (advanced) " · $starredCount 张已收藏" else ""}",
                            color = GlassMuted, fontSize = 15.sp)
                        if (advanced) Control("只看收藏", chosen = starsOnly, tier = ControlTier.GHOST) { starsOnly = !starsOnly }
                        Spacer(Modifier.weight(1f))
                        val queue = batch
                        if (!showHistory && queue?.active == true) {
                            PulsingDot(GlassMint, active = true)
                            Control("取消队列 (${queue.completed}/${queue.total})", tier = ControlTier.PRIMARY) {
                                FilmProduction.cancelBatchStills()
                            }
                        } else if (advanced && pending.isNotEmpty()) {
                            Control("生成全部剧照 (${pending.size})", tier = ControlTier.PRIMARY) {
                                FilmProduction.renderPendingStills(ctx.applicationContext, pending, state)
                            }
                        }
                    }
                    val queue = batch
                    if (!showHistory && queue?.active == false && queue.message != "剧照队列已完成") {
                        StatusPill(queue.message, accent = GlassAmber)
                    }
                    StoryboardGrid(frames, state.anchorShotId, showHistory, starsOnly, advanced) { selectedId = it }
                } else {
                    ReviewInspection(frame, sequence, state, showHistory, mode, path, nativeVideo, barBacking, advanced,
                        onMode = { mode = it },
                        onBack = { selectedId = null },
                        onDeliver = {
                            forceShotScope = true
                            tab = ReviewTab.DELIVERY
                        },
                        onSettings = {
                            if (!navigator.restoreWindowContainer(DESK_ID, tag = "controls")) {
                                navigator.openWindowContainer(DESK_ID, tag = "controls")
                            }
                            store.requestOpenSettings()
                        })
                }
            }
            ReviewTab.ANIMATIC -> AnimaticPlayer(frames)
            ReviewTab.DELIVERY -> {
                val current = frame ?: frames.firstOrNull().takeUnless { showHistory }
                if (current == null) {
                    EmptyReview(if (showHistory) "先选一镜历史分镜" else "拍下第一镜后即可交付")
                } else {
                    StoryboardExportSheet(state, current, archived = showHistory, forceShot = forceShotScope)
                }
            }
        }
    }
}

@Composable
private fun EmptyReview(label: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(label, color = GlassMuted, fontSize = 17.sp)
    }
}

@Composable
private fun StoryboardGrid(frames: List<Still>, anchorId: String?, archived: Boolean, starsOnly: Boolean,
                           advanced: Boolean, open: (String) -> Unit) {
    val shown = remember(frames, starsOnly) {
        frames.withIndex().filter { !starsOnly || it.value.starred }.chunked(2)
    }
    if (shown.isEmpty()) {
        EmptyReview(if (starsOnly) "暂无星标镜头" else if (archived) "暂无历史分镜" else "拍下第一镜后，分镜会显示在这里")
        return
    }
    val store = LensStageStore
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        items(shown) { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                for ((index, shot) in row) key(shot.id) {
                    Column(Modifier.weight(1f).glassCard().padding(8.dp)) {
                        Box(Modifier.fillMaxWidth().aspectRatio(BOARD_FRAME_ASPECT)
                            .clip(RoundedCornerShape(8.dp)).background(Color.Black).spatialClickable { open(shot.id) }) {
                            ShotPreview(shot, maxDim = 460)
                            Text(sequenceLabel(index + 1), Modifier.align(Alignment.TopStart).padding(8.dp)
                                .glassPanel(6.dp).padding(horizontal = 7.dp, vertical = 3.dp),
                                color = GlassPaper, fontSize = 15.sp, fontWeight = FontWeight.Bold, style = MonoNumStyle)
                            val badges = listOfNotNull(
                                "★".takeIf { shot.starred }, "参考图".takeIf { advanced && anchorId == shot.id },
                                "🎬".takeIf { advanced && (shot.motion != null || shot.videoPath != null) },
                                if (shot.source == "生成中") "生成中…" else "白模".takeIf { shot.generatedReferencePath() == null },
                            )
                            if (badges.isNotEmpty()) {
                                Text(badges.joinToString(" · "), Modifier.align(Alignment.TopEnd).padding(8.dp)
                                    .glassPanel(6.dp).padding(horizontal = 7.dp, vertical = 3.dp), color = GlassAmber, fontSize = 13.sp)
                            }
                        }
                        Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(shot.caption(), Modifier.weight(1f), color = GlassPaper, fontSize = 15.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (!archived) {
                                StarControl(shot)
                            }
                            if (!archived && advanced) {
                                Control("◀", enabled = index > 0, tier = ControlTier.GHOST, horizontalPadding = 4.dp,
                                    modifier = Modifier.semantics { contentDescription = "镜头前移" }) { store.reorderShot(shot.id, -1) }
                                Control("▶", enabled = index < frames.lastIndex, tier = ControlTier.GHOST, horizontalPadding = 4.dp,
                                    modifier = Modifier.semantics { contentDescription = "镜头后移" }) { store.reorderShot(shot.id, 1) }
                            }
                        }
                    }
                }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun ReviewInspection(
    frame: Still,
    sequence: Int,
    state: SetState,
    archived: Boolean,
    mode: BoardMode,
    path: String?,
    nativeVideo: Boolean,
    barBacking: Modifier,
    advanced: Boolean,
    onMode: (BoardMode) -> Unit,
    onBack: () -> Unit,
    onDeliver: () -> Unit,
    onSettings: () -> Unit,
) {
    val ctx = LocalContext.current
    val store = LensStageStore
    val videos by FilmProduction.videoWork.collectAsState()
    val endWork by FilmProduction.endStillWork.collectAsState()
    val job = videos[frame.id]
    val motion = frame.motion
    val generating = frame.source == "生成中"
    val generatingEnd = frame.id in endWork
    val stillPath = remember(frame.image, frame.guide) { frame.generatedReferencePath() }
    var endFrame by remember(frame.id) { mutableStateOf(false) }
    val rerenderLabel = when {
        stillPath == null -> "生成剧照"
        frame.renderedActionPrompt?.let { it != frame.actionPrompt } == true ||
            frame.renderedActionPrompt == null && frame.actionPrompt.isNotBlank() -> "按新词重绘"
        else -> "重绘剧照"
    }
    val renderStill = { FilmProduction.rerollStill(ctx.applicationContext, frame, store.state.value, frame.actionPrompt) }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(Modifier.fillMaxWidth().then(barBacking), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Control("‹ 全部照片", tier = ControlTier.GHOST, onClick = onBack)
            Text("第 $sequence 张", Modifier.weight(1f),
                color = GlassPaper, fontSize = 16.sp, style = MonoNumStyle, maxLines = 1)
            Row(Modifier.clip(RoundedCornerShape(10.dp)).background(GlassTile)) {
                for (view in BoardMode.entries) {
                    Control(view.title, chosen = mode == view, tier = ControlTier.GHOST) { onMode(view) }
                }
            }
            StarControl(frame)
            if (advanced) DeleteShotControl(frame, onDeleted = onBack)
        }

        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
            val pictureWidth = minOf(maxWidth, maxHeight * BOARD_FRAME_ASPECT)
            when (mode) {
                BoardMode.STILL -> {
                    Box(Modifier.size(pictureWidth, pictureWidth / BOARD_FRAME_ASPECT).clip(RoundedCornerShape(10.dp)).background(Color.Black)) {
                        ShotPreview(frame, endFrame)
                        if (motion != null) {
                            Row(Modifier.align(Alignment.TopEnd).padding(6.dp).glassPanel(9.dp),
                                horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                Control("首帧", chosen = !endFrame, tier = ControlTier.GHOST) { endFrame = false }
                                Control("尾帧", chosen = endFrame, tier = ControlTier.GHOST) { endFrame = true }
                            }
                            if (motion.generatedEndPath() == null && !generating && !generatingEnd) {
                                Control("补全尾帧剧照", fontSize = 14.sp, tier = ControlTier.GHOST,
                                    modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp).glassPanel(9.dp)) {
                                    endFrame = true
                                    FilmProduction.renderEndFrameStill(ctx.applicationContext, frame, store.state.value)
                                }
                            }
                        }
                        val source = if (endFrame) {
                            if (generatingEnd) "正在出尾帧…" else motion?.endSource?.takeUnless { it == "生成中" } ?: "白模可查看"
                        } else frame.source
                        if (generating || source == "生成中" || (if (endFrame) motion?.generatedEndPath() else stillPath) == null) {
                            StatusPill(source, pulsing = generating || endFrame && generatingEnd,
                                modifier = Modifier.align(Alignment.BottomStart).padding(8.dp))
                        }
                    }
                }
                BoardMode.COMPARE -> {
                    if (stillPath != null) ShotCompare(frame, stillPath)
                    else Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(if (frame.source.startsWith("离线实拍")) frame.source else "生成一张剧照后，即可和白模对比", color = GlassMuted, fontSize = 16.sp)
                        Control(if (generating) "正在生成…" else "生成本镜 AI 剧照", enabled = !generating,
                            tier = ControlTier.PRIMARY, onClick = renderStill)
                    }
                }
                BoardMode.VIDEO -> {
                    val videoReason = store.config.videoUnavailableReason
                    if (path != null) {
                        SpatialVideoPlayer(path, frame.videoSource ?: "动态视频", useEcsSurface = nativeVideo,
                            modifier = Modifier.fillMaxSize())
                        Box(Modifier.align(Alignment.TopEnd).padding(8.dp).glassPanel(9.dp)) {
                            if (job?.active == true) VideoGenerationStatus(frame.id, job.message)
                            else if (videoReason == null) {
                                Control("重新生成", enabled = !generating, tier = ControlTier.GHOST) {
                                    FilmProduction.generateVideo(ctx.applicationContext, frame, state.props)
                                }
                            }
                        }
                        if (job != null && !job.active) {
                            StatusPill(job.message, modifier = Modifier.align(Alignment.BottomCenter).padding(8.dp))
                        }
                    } else {
                        Column(Modifier.glassCard().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (videoReason != null) {
                                Text(if (store.config.mediaProvider == MediaProvider.TRIAL) "免费体验不含云端视频渲染" else videoReason,
                                    color = GlassPaper, fontSize = 18.sp)
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    if (motion != null) {
                                        val playing = state.activeMotionPlayback?.shotId == frame.id
                                        Control(if (playing) "停止 3D 预演" else "▶ 3D 运镜预演") {
                                            if (playing) store.stopMotionPlayback() else store.startMotionPlayback(frame)
                                        }
                                    }
                                    Control("带素材传电脑用即梦/可灵 →", tier = ControlTier.PRIMARY, onClick = onDeliver)
                                    Control("去设置配个人 Key", tier = ControlTier.GHOST, onClick = onSettings)
                                }
                            } else if (job?.active == true) {
                                VideoGenerationStatus(frame.id, job.message)
                            } else {
                                job?.let { StatusPill(it.message) }
                                Control("生成动态视频", enabled = !generating && !generatingEnd,
                                    tier = ControlTier.PRIMARY) {
                                    FilmProduction.generateVideo(ctx.applicationContext, frame, state.props)
                                }
                            }
                        }
                    }
                }
            }
        }

        if (advanced) Row(Modifier.fillMaxWidth().then(barBacking), horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            ShotActionField(frame.actionPrompt, Modifier.weight(1f)) { store.updateShotActionPrompt(frame.id, it) }
            if (mode != BoardMode.COMPARE || stillPath != null) {
                val primary = mode != BoardMode.VIDEO && rerenderLabel == "按新词重绘"
                Control(if (generating) "出剧照中…" else rerenderLabel, enabled = !generating && job?.active != true,
                    tier = if (primary) ControlTier.PRIMARY else ControlTier.SECONDARY, onClick = renderStill)
            }
            if (!archived) AnchorControl(frame, state.anchorShotId == frame.id)
            Control("⌖ 回到机位", tier = ControlTier.GHOST) { store.jumpToShotCamera(frame) }
        }
    }
}

@Composable
internal fun StudioShotReveal(frame: Still, onContinue: () -> Unit) = key(frame.id) {
    val context = LocalContext.current
    val stillPath = remember(frame.image, frame.guide) { frame.generatedReferencePath() }
    val waiting = frame.source == "生成中"
    val guide by produceState<Bitmap?>(null, frame.guide) {
        value = decodeBoundedBitmap(context, frame.guide.absolutePath)
    }
    val still by produceState<Bitmap?>(null, stillPath) {
        value = decodeBoundedBitmap(context, stillPath)
    }
    val comparison = still
    Column(
        Modifier.size(790.dp, 484.dp).glassPanel(20.dp).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("刚拍的画面", color = GlassPaper, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.weight(1f))
            Control("继续取景", fontSize = 16.sp, tier = ControlTier.GHOST, onClick = onContinue)
        }
        Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
            if (comparison != null && guide != null) {
                CompareSplitView(guide, comparison, "AI 电影剧照", frame.aspectScope, reveal = true)
            } else {
                Box(Modifier.fillMaxHeight().aspectRatio(BOARD_FRAME_ASPECT, matchHeightConstraintsFirst = true)
                    .clip(RoundedCornerShape(10.dp)).background(Color.Black)) {
                    guide?.let { BoardStill(it, frame.aspectScope) }
                    if (frame.aspectScope) ScopeMatte()
                    StatusPill(if (waiting) "白模已拍下 · 正在出剧照" else frame.source,
                        pulsing = waiting, modifier = Modifier.align(Alignment.BottomStart).padding(10.dp))
                }
            }
        }
        if (!waiting && stillPath == null) {
            Control(if (frame.source.startsWith("离线实拍")) "重试 AI 剧照" else "生成 AI 剧照",
                modifier = Modifier.align(Alignment.CenterHorizontally)) {
                FilmProduction.rerollStill(context.applicationContext, frame, LensStageStore.state.value, frame.actionPrompt)
            }
        }
        if (comparison != null) Text("左右拖动，对比白模和 AI 剧照", color = GlassMuted, fontSize = 14.sp,
            modifier = Modifier.align(Alignment.CenterHorizontally))
    }
}

internal fun shotStatus(source: String, hasStill: Boolean): String = when {
    source == "生成中" -> "生成中"
    hasStill -> "AI 剧照"
    source.startsWith("离线实拍") -> "生成失败"
    source.startsWith("白模草稿") -> "白模"
    else -> "仅白模"
}

@Composable
internal fun RecentShot(frame: Still, onOpen: () -> Unit) {
    val generated = remember(frame.image, frame.guide) { frame.generatedReferencePath() != null }
    Row(Modifier.width(148.dp).height(56.dp).glassCard(10.dp)
        .spatialHoverEffect(SpatialHoverStyle.Highlight).clickable(onClick = onOpen).padding(5.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(68.dp, 38.dp).clip(RoundedCornerShape(6.dp))) {
            ShotPreview(frame, maxDim = 256)
        }
        Column {
            Text("第 ${frame.number} 镜", color = GlassMuted, fontSize = 13.sp)
            Text(shotStatus(frame.source, generated), fontSize = 15.sp,
                color = if (generated) GlassMint else GlassPaper)
        }
    }
}

@Composable
internal fun StudioDailiesCard() {
    val store = LensStageStore
    val state by store.state.collectAsState()
    val frames = state.board
    val newest = frames.maxByOrNull(Still::number) ?: return
    var selectedId by rememberSaveable { mutableStateOf(newest.id) }
    var expanded by rememberSaveable { mutableStateOf(true) }
    val arrival = state.shotArrivals.values.maxByOrNull { it.atNanos }
    LaunchedEffect(newest.id, arrival?.id) { selectedId = newest.id }
    if (!expanded) {
        Control("分镜 (${frames.size})", modifier = Modifier.glassPanel(24.dp)) { expanded = true }
        return
    }
    val index = frames.indexOfFirst { it.id == selectedId }.takeIf { it >= 0 } ?: frames.indexOf(newest)
    val frame = frames[index]
    val stillPath = remember(frame.image) { frame.generatedReferencePath() }
    val anchor = state.anchorShotId == frame.id
    var compare by remember(frame.id) { mutableStateOf(false) }
    Column(Modifier.size(480.dp, 390.dp).glassPanel(20.dp).padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("第 ${sequenceLabel(index + 1)}/${sequenceLabel(frames.size)} 镜 · ${frame.caption()}",
                Modifier.weight(1f), color = GlassPaper, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (anchor) Text("基准", color = GlassAmber, fontSize = 13.sp)
            Control("‹", enabled = index > 0, tier = ControlTier.GHOST, horizontalPadding = 4.dp) {
                selectedId = frames[index - 1].id
            }
            Control("›", enabled = index < frames.lastIndex, tier = ControlTier.GHOST, horizontalPadding = 4.dp) {
                selectedId = frames[index + 1].id
            }
            Control("收起", tier = ControlTier.GHOST) { expanded = false }
        }
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
            val width = minOf(maxWidth, maxHeight * BOARD_FRAME_ASPECT)
            Box(Modifier.size(width, width / BOARD_FRAME_ASPECT).clip(RoundedCornerShape(8.dp)).background(Color.Black)) {
                if (compare && stillPath != null) ShotCompare(frame, stillPath) else ShotPreview(frame)
                Row(Modifier.align(Alignment.BottomEnd).padding(5.dp).glassPanel(8.dp)) {
                    if (stillPath != null) {
                        Control("对比白模", chosen = compare, tier = ControlTier.GHOST) { compare = !compare }
                    }
                    if (frame.motion != null) {
                        val playing = state.activeMotionPlayback?.shotId == frame.id
                        Control(if (playing) "停止回放" else "▶ 3D 回放", tier = ControlTier.GHOST, enabled = !state.recording) {
                            if (playing) store.stopMotionPlayback() else store.startMotionPlayback(frame)
                        }
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            StarControl(frame)
            AnchorControl(frame, anchor, label = "基准")
            Control("⌖ 复拍", tier = ControlTier.GHOST, enabled = !state.recording) { store.jumpToShotCamera(frame) }
            Spacer(Modifier.weight(1f))
            DeleteShotControl(frame)
        }
    }
}

internal fun sequenceLabel(index: Int) = String.format(Locale.ROOT, "%02d", index)
private fun Still.caption() = "${focal}mm · ${motion?.analysis?.primary?.zh ?: MotionType.STATIC.zh}"

@Composable
private fun BoxScope.ShotPreview(frame: Still, endFrame: Boolean = false, maxDim: Int = 1280) {
    val motion = frame.motion?.takeIf { endFrame }
    val guide = (motion?.endGuide ?: frame.guide).absolutePath
    val path = if (motion != null) motion.endImage else frame.image
    val ctx = LocalContext.current
    val bitmap by key(frame.id, endFrame) { produceState<Bitmap?>(null, path, guide, maxDim) {
        value = decodeBoundedBitmap(ctx, path, maxDim) ?: decodeBoundedBitmap(ctx, guide, maxDim)
    } }
    bitmap?.let { BoardStill(it, frame.aspectScope) }
    if (frame.aspectScope) ScopeMatte()
}

@Composable
private fun ShotCompare(frame: Still, stillPath: String) {
    val ctx = LocalContext.current
    val guide by produceState<Bitmap?>(null, frame.guide) { value = decodeBoundedBitmap(ctx, frame.guide.absolutePath) }
    val still by produceState<Bitmap?>(null, stillPath) { value = decodeBoundedBitmap(ctx, stillPath) }
    CompareSplitView(guide, still, "AI 剧照 · ${frame.style.label}", frame.aspectScope)
}

@Composable
private fun StarControl(frame: Still) {
    Control(if (frame.starred) "★" else "☆", chosen = frame.starred, tier = ControlTier.GHOST,
        horizontalPadding = 4.dp, accentText = GlassAmber.takeIf { frame.starred },
        modifier = Modifier.semantics { contentDescription = if (frame.starred) "取消星标" else "加星标" }) {
        LensStageStore.toggleStar(frame.id)
    }
}

@Composable
private fun AnchorControl(frame: Still, anchored: Boolean, label: String = if (anchored) "✓ 参考图" else "设为画面参考") {
    Control(label, chosen = anchored, enabled = anchored || frame.generatedReferencePath() != null,
        tier = ControlTier.GHOST, accentText = GlassAmber.takeIf { anchored }) {
        LensStageStore.setAnchorShot(frame.id.takeUnless { anchored })
    }
}

@Composable
private fun DeleteShotControl(frame: Still, onDeleted: () -> Unit = {}) {
    val ctx = LocalContext.current
    var confirm by remember(frame.id) { mutableStateOf(false) }
    LaunchedEffect(confirm) {
        if (confirm) {
            delay(3000)
            confirm = false
        }
    }
    Control(if (confirm) "确认删除" else "删除", chosen = confirm, tier = ControlTier.DANGER) {
        if (!confirm) confirm = true else {
            LensStageStore.deleteShot(frame.id, ctx.applicationContext)
            confirm = false
            onDeleted()
        }
    }
}

@Composable
private fun VideoGenerationStatus(id: String, message: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        StatusPill(message, pulsing = true)
        Control("取消", tier = ControlTier.GHOST) { FilmProduction.cancelVideo(id) }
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
