package com.lensstage.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.view.Surface
import android.view.TextureView
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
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
import androidx.compose.ui.viewinterop.AndroidView
import com.lensstage.app.domain.MotionAnalysis
import com.lensstage.app.domain.MotionType
import com.lensstage.app.state.ExportResult
import com.lensstage.app.state.FilmProduction
import com.lensstage.app.state.LensStageStore
import com.lensstage.app.state.StoryboardExporter
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.foundation.hover.spatialHoverEffect
import com.pico.spatial.ui.graphics.SpatialHoverStyle
import com.pico.spatial.ui.platform.containers.LocalSpatialNavigator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

private enum class BoardMode { STILL, COMPARE, GUIDE, EXPORT, VIDEO }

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
                .background(Color(0xFF0A1014))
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
                    "Plan B 白模",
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
                    .background(Color(0xEE101A1E))
                    .border(2.dp, GlassMint, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Text("↔", color = GlassMint, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            }

            Box(
                Modifier.align(Alignment.TopStart)
                    .padding(10.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color(0xB80E161A))
                    .border(1.dp, Color(0x45B8EAD4), RoundedCornerShape(6.dp))
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            ) {
                Text("白模 · Plan B", color = GlassMint, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            }
            Box(
                Modifier.align(Alignment.TopEnd)
                    .padding(10.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color(0xB80E161A))
                    .border(1.dp, Color(0x45F1F1E9), RoundedCornerShape(6.dp))
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            ) {
                Text("剧照 · $styleLabel", color = GlassPaper, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun SpatialVideoPlayer(videoPath: String, source: String, modifier: Modifier = Modifier) {
    var muted by remember { mutableStateOf(true) }
    val playerHolder = remember { mutableStateOf<MediaPlayer?>(null) }

    DisposableEffect(videoPath) {
        onDispose {
            runCatching {
                playerHolder.value?.stop()
                playerHolder.value?.release()
            }
            playerHolder.value = null
        }
    }

    Box(
        modifier.fillMaxSize()
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFF0A1014)),
        contentAlignment = Alignment.Center
    ) {
        AndroidView(
            factory = { ctx ->
                TextureView(ctx).apply {
                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                        private var surface: Surface? = null
                        override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                            val s = Surface(st)
                            surface = s
                            runCatching {
                                val mp = MediaPlayer().apply {
                                    setDataSource(videoPath)
                                    setSurface(s)
                                    isLooping = true
                                    setVolume(if (muted) 0f else 1f, if (muted) 0f else 1f)
                                    setOnPreparedListener { it.start() }
                                    prepareAsync()
                                }
                                playerHolder.value = mp
                            }
                        }

                        override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) = Unit

                        override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                            runCatching {
                                playerHolder.value?.stop()
                                playerHolder.value?.release()
                            }
                            playerHolder.value = null
                            surface?.release()
                            surface = null
                            return true
                        }

                        override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                    }
                }
            },
            update = {
                val vol = if (muted) 0f else 1f
                runCatching { playerHolder.value?.setVolume(vol, vol) }
            },
            modifier = Modifier.fillMaxHeight().aspectRatio(16f / 9f, matchHeightConstraintsFirst = true)
        )

        Box(
            Modifier.align(Alignment.TopEnd)
                .padding(10.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(Color(0xC0122227))
                .border(1.dp, Color(0x55B8EAD4), RoundedCornerShape(6.dp))
                .padding(horizontal = 9.dp, vertical = 4.dp)
        ) {
            Text(source, color = GlassMint, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        }
        Box(Modifier.align(Alignment.BottomEnd).padding(10.dp)) {
            Control(if (muted) "静音" else "有声", !muted, fontSize = 14.sp, horizontalPadding = 10.dp) {
                muted = !muted
            }
        }
    }
}

@Composable
private fun OfflineMotionPreview(
    firstBitmap: Bitmap?,
    lastBitmap: Bitmap?,
    analysis: MotionAnalysis?,
    badgeText: String,
    modifier: Modifier = Modifier
) {
    val transition = rememberInfiniteTransition(label = "offline-video")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 5000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "video-phase"
    )
    val u = phase * phase * (3f - 2f * phase)
    val motionType = analysis?.primary ?: MotionType.STATIC

    fun cameraLayerModifier(progress: Float): Modifier = Modifier.fillMaxSize().graphicsLayer {
        val sx: Float
        val tx: Float
        val ty: Float
        when (motionType) {
            MotionType.DOLLY_IN -> { sx = 1.0f + 0.16f * progress; tx = 0f; ty = 0f }
            MotionType.DOLLY_OUT -> { sx = 1.16f - 0.16f * progress; tx = 0f; ty = 0f }
            MotionType.TRUCK_RIGHT, MotionType.ORBIT_RIGHT, MotionType.PAN_RIGHT -> {
                sx = 1.12f; tx = (0.5f - progress) * 70f; ty = 0f
            }
            MotionType.TRUCK_LEFT, MotionType.ORBIT_LEFT, MotionType.PAN_LEFT -> {
                sx = 1.12f; tx = (progress - 0.5f) * 70f; ty = 0f
            }
            MotionType.CRANE_UP, MotionType.TILT_UP -> {
                sx = 1.12f; tx = 0f; ty = (progress - 0.5f) * 48f
            }
            MotionType.CRANE_DOWN, MotionType.TILT_DOWN -> {
                sx = 1.12f; tx = 0f; ty = (0.5f - progress) * 48f
            }
            MotionType.STATIC -> { sx = 1.02f + 0.05f * progress; tx = 0f; ty = 0f }
        }
        scaleX = sx
        scaleY = sx
        translationX = tx
        translationY = ty
    }

    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Box(
            Modifier.fillMaxHeight()
                .aspectRatio(16f / 9f, matchHeightConstraintsFirst = true)
                .clip(RoundedCornerShape(10.dp))
                .clipToBounds()
                .background(Color(0xFF0A1014))
        ) {
            firstBitmap?.let { bmp ->
                val alphaFirst = if (lastBitmap != null) (1f - u).coerceIn(0f, 1f) else 1f
                Image(
                    bmp.asImageBitmap(),
                    "首帧动态预演",
                    cameraLayerModifier(u).graphicsLayer { alpha = alphaFirst },
                    contentScale = ContentScale.Crop
                )
            }
            if (lastBitmap != null && lastBitmap !== firstBitmap) {
                Image(
                    lastBitmap.asImageBitmap(),
                    "尾帧动态预演",
                    cameraLayerModifier(u - 0.5f).graphicsLayer { alpha = u.coerceIn(0f, 1f) },
                    contentScale = ContentScale.Crop
                )
            }

            Box(
                Modifier.align(Alignment.TopStart)
                    .padding(10.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color(0xBA0D1519))
                    .border(1.dp, Color(0x45B8EAD4), RoundedCornerShape(6.dp))
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            ) {
                Text(
                    "▶ ${analysis?.summaryZh ?: "5s 电影推演"} · 5.0s",
                    color = GlassMint,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            Box(
                Modifier.align(Alignment.TopEnd)
                    .padding(10.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color(0xC2131B20))
                    .border(1.dp, Color(0x40F1F1E9), RoundedCornerShape(6.dp))
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            ) {
                Text(badgeText, color = GlassPaper, fontSize = 12.sp, maxLines = 1)
            }

            Column(
                Modifier.align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(Color(0xA6091014))
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(
                        String.format(Locale.ROOT, "00:%04.1f / 00:05.0", phase * 5.0f),
                        color = GlassMint,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        style = MonoNumStyle
                    )
                    Text("24fps · 离线预览环回", color = GlassMuted, fontSize = 12.sp)
                }
                Box(
                    Modifier.fillMaxWidth()
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(Color(0x40FFFFFF))
                ) {
                    Box(
                        Modifier.fillMaxHeight()
                            .fillMaxWidth(phase.coerceIn(0.02f, 1f))
                            .background(GlassMint)
                    )
                }
            }
        }
    }
}

@Composable
fun StoryboardPanel(slot: Int) {
    val state by LensStageStore.state.collectAsState()
    val frames = state.board.filter { (it.number - 1) % 3 == slot }
    val ctx = LocalContext.current
    val nav = LocalSpatialNavigator.current
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        if (slot < 2 && state.board.any { (it.number - 1) % 3 == slot + 1 })
            nav.openWindowContainer(com.lensstage.app.boardId(slot + 1), tag = "wall")
    }

    var index by remember(frames.lastOrNull()?.id) { mutableIntStateOf(frames.lastIndex.coerceAtLeast(0)) }
    val frame = frames.getOrNull(index)
    var mode by remember(frame?.id) { mutableStateOf(BoardMode.STILL) }
    var endFrame by remember(frame?.id) { mutableStateOf(false) }
    var exporting by remember(frame?.id) { mutableStateOf(false) }
    var exported by remember(frame?.id) { mutableStateOf<ExportResult?>(null) }
    var videoBusy by remember(frame?.id) { mutableStateOf(false) }
    var videoStatus by remember(frame?.id) { mutableStateOf("") }
    var notice by remember(frame?.id) { mutableStateOf("") }

    fun runExport(target: com.lensstage.app.domain.Still) {
        if (exporting) return
        exporting = true
        val snapProps = state.props
        scope.launch {
            try {
                val res = withContext(Dispatchers.IO) {
                    StoryboardExporter.export(ctx, target, snapProps)
                }
                exported = res
                notice = "已导出 ${res.files.size} 个文件: ${res.displayPath}"
            } catch (e: Exception) {
                notice = "导出失败: ${e.message ?: "未知错误"}"
            } finally {
                exporting = false
            }
        }
    }

    val arrival = state.shotArrivals[slot]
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

    Column(
        Modifier.fillMaxSize().glassPanel(22.dp).drawWithContent {
            drawContent()
            if (pulse > .01f) {
                drawRoundRect(GlassMint.copy(alpha = pulse * .13f), cornerRadius = CornerRadius(22.dp.toPx()),
                    style = Stroke(5.dp.toPx()))
                drawRoundRect(GlassMint.copy(alpha = pulse * .72f), cornerRadius = CornerRadius(22.dp.toPx()),
                    style = Stroke(1.5.dp.toPx()))
            }
        }.padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (frame == null) {
            Text("定妆参考  ·  " + state.style.label, color = GlassPaper, fontSize = 24.sp, fontWeight = FontWeight.Bold)
            val reference = remember(state.style) {
                ctx.assets.open(state.style.asset("cast")).use(BitmapFactory::decodeStream)
            }
            Image(
                reference.asImageBitmap(),
                state.style.label,
                Modifier.fillMaxWidth().weight(1f).clip(RoundedCornerShape(12.dp)),
                contentScale = ContentScale.Fit
            )
            StatusPill("拍摄或录制运镜后可对比白模、生成片花并导出分镜包")
            return@Column
        }

        val motion = frame.motion
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    String.format(Locale.ROOT, "镜头 %02d · %d mm", frame.number, frame.focal),
                    color = GlassPaper,
                    fontWeight = FontWeight.Bold,
                    fontSize = 22.sp,
                    style = MonoNumStyle
                )
                if (motion != null) {
                    Box(
                        Modifier.clip(RoundedCornerShape(8.dp))
                            .background(Color(0xA0284643))
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                    ) {
                        Text(
                            "${motion.analysis.summaryZh} · ${String.format(Locale.ROOT, "%.1fs", motion.analysis.durationSeconds)}",
                            color = GlassMint,
                            fontSize = 14.sp,
                            style = MonoNumStyle,
                            maxLines = 1
                        )
                    }
                    Control(
                        text = if (endFrame) "尾帧" else "首帧",
                        chosen = endFrame,
                        fontSize = 14.sp,
                        horizontalPadding = 10.dp,
                        minHeight = 34.dp
                    ) {
                        if (mode == BoardMode.EXPORT || mode == BoardMode.VIDEO) mode = BoardMode.STILL
                        endFrame = !endFrame
                    }
                }
            }
            val activeSource = when {
                mode == BoardMode.VIDEO && frame.videoPath != null -> frame.videoSource ?: "在线生成片花"
                mode == BoardMode.VIDEO && videoStatus.isNotBlank() -> videoStatus
                motion != null && endFrame -> motion.endSource
                else -> frame.source
            }
            Text(activeSource, color = GlassMint, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }

        val activeGuidePath = if (motion != null && endFrame) motion.endGuide.absolutePath else frame.guide.absolutePath
        val activeStillPath = if (motion != null && endFrame) {
            motion.endImage ?: motion.endGuide.absolutePath
        } else {
            frame.image ?: frame.guide.absolutePath
        }

        when (mode) {
            BoardMode.EXPORT -> {
                val previewText = remember(frame.id, motion?.analysis?.promptZh, frame.prompt, exported?.files) {
                    StoryboardExporter.buildPromptText(frame, state.props, exported?.files.orEmpty())
                }
                Column(
                    Modifier.fillMaxWidth().weight(1f)
                        .glassCard(12.dp)
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        previewText,
                        color = GlassPaper,
                        fontSize = 15.sp,
                        modifier = Modifier.weight(1f).verticalScroll(rememberScrollState())
                    )
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Control("复制提示词", chosen = true, fontSize = 15.sp, horizontalPadding = 12.dp) {
                            val clipboard = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            clipboard.setPrimaryClip(ClipData.newPlainText("LensStage Prompt", previewText))
                            notice = "已复制中英文运镜分镜提示词"
                        }
                        Control(
                            text = if (exporting) "导出中…" else "重新导出分镜包",
                            fontSize = 15.sp,
                            horizontalPadding = 12.dp
                        ) { runExport(frame) }
                        exported?.let { res ->
                            Text(
                                res.displayPath,
                                color = GlassMint,
                                fontSize = 13.sp,
                                style = MonoNumStyle,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }

            BoardMode.COMPARE -> {
                val guideBmp by produceState<Bitmap?>(null, activeGuidePath) {
                    value = decodeBoundedBitmap(ctx, activeGuidePath)
                }
                val stillBmp by produceState<Bitmap?>(null, activeStillPath) {
                    value = decodeBoundedBitmap(ctx, activeStillPath)
                }
                CompareSplitView(guideBmp, stillBmp, frame.style.label, Modifier.fillMaxWidth().weight(1f))
            }

            BoardMode.VIDEO -> {
                val localVideo = frame.videoPath?.takeIf { File(it).isFile }
                if (localVideo != null) {
                    SpatialVideoPlayer(localVideo, frame.videoSource ?: "在线生成片花", Modifier.fillMaxWidth().weight(1f))
                } else {
                    val startRef = frame.image ?: frame.guide.absolutePath
                    val endRef = motion?.endImage ?: motion?.endGuide?.absolutePath
                    val firstBmp by produceState<Bitmap?>(null, startRef) {
                        value = decodeBoundedBitmap(ctx, startRef)
                    }
                    val lastBmp by produceState<Bitmap?>(null, endRef) {
                        value = endRef?.let { decodeBoundedBitmap(ctx, it) }
                    }
                    val badge = when {
                        videoBusy && videoStatus.isNotBlank() -> videoStatus
                        videoStatus.isNotBlank() -> videoStatus
                        else -> "离线动态预演"
                    }
                    OfflineMotionPreview(firstBmp, lastBmp, motion?.analysis, badge, Modifier.fillMaxWidth().weight(1f))
                }
            }

            BoardMode.STILL, BoardMode.GUIDE -> {
                val path = if (mode == BoardMode.GUIDE) activeGuidePath else activeStillPath
                val picture by produceState<Bitmap?>(null, path) {
                    value = decodeBoundedBitmap(ctx, path)
                }
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    picture?.let {
                        Image(it.asImageBitmap(), frame.style.label, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                    }
                }
            }
        }

        if (notice.isNotBlank()) {
            StatusPill(notice, pulsing = exporting, modifier = Modifier.fillMaxWidth())
        }

        // Streamlined 4-item cinema storyboard bar: 1. 白模/对比  2. 动态片花  3. 导出  4. ‹ ›
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val compareLabel = when (mode) {
                BoardMode.COMPARE -> "对比 · 纯白模 ›"
                BoardMode.GUIDE -> "白模 · 看剧照 ›"
                else -> "白模/对比"
            }
            Control(
                text = compareLabel,
                chosen = mode == BoardMode.COMPARE || mode == BoardMode.GUIDE,
                fontSize = 17.sp,
                horizontalPadding = 14.dp,
                modifier = Modifier.weight(1f)
            ) {
                mode = when (mode) {
                    BoardMode.STILL -> BoardMode.COMPARE
                    BoardMode.COMPARE -> BoardMode.GUIDE
                    else -> BoardMode.STILL
                }
            }

            Control(
                text = if (videoBusy) "片花中…" else "动态片花",
                chosen = mode == BoardMode.VIDEO,
                fontSize = 17.sp,
                horizontalPadding = 14.dp,
                modifier = Modifier.weight(1f)
            ) {
                if (mode == BoardMode.VIDEO && !videoBusy) {
                    mode = BoardMode.STILL
                } else {
                    mode = BoardMode.VIDEO
                    val hasReal = frame.videoPath?.let { File(it).isFile } == true
                    if (!hasReal && !videoBusy) {
                        val cfg = LensStageStore.config
                        val unavailable = cfg.mediaUnavailableReason
                        if (unavailable != null) {
                            videoStatus = "离线动态预演 · $unavailable"
                        } else {
                            videoBusy = true
                            videoStatus = "提交 ${cfg.mediaProvider.videoName} 任务…"
                            FilmProduction.generateVideo(
                                ctx = ctx.applicationContext,
                                frame = frame,
                                props = state.props,
                                onProgress = { progressMsg -> videoStatus = progressMsg },
                                onDone = { res ->
                                    videoBusy = false
                                    videoStatus = res.source
                                }
                            )
                        }
                    }
                }
            }

            Control(
                text = if (exporting) "导出中…" else "导出",
                chosen = mode == BoardMode.EXPORT || exported != null,
                fontSize = 17.sp,
                horizontalPadding = 14.dp,
                hapticType = HapticStrong,
                modifier = Modifier.weight(1f)
            ) {
                if (mode == BoardMode.EXPORT) {
                    mode = BoardMode.STILL
                } else {
                    mode = BoardMode.EXPORT
                    if (exported == null) runExport(frame)
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Control(
                    text = "‹",
                    enabled = frames.size > 1,
                    fontSize = 18.sp,
                    horizontalPadding = 12.dp
                ) { index = Math.floorMod(index - 1, frames.size) }
                Control(
                    text = "›",
                    enabled = frames.size > 1,
                    fontSize = 18.sp,
                    horizontalPadding = 12.dp
                ) { index = (index + 1) % frames.size }
            }
        }
    }
}
