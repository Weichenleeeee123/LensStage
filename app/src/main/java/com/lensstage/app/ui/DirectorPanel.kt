package com.lensstage.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.lensstage.app.STUDIO_ID
import com.lensstage.app.ai.loadSteps
import com.lensstage.app.ai.presetBooth
import com.lensstage.app.ai.presetNeonSign
import com.lensstage.app.ai.presetRailing
import com.lensstage.app.domain.*
import com.lensstage.app.state.LensStageStore
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.foundation.haptic.controllerHapticFeedback
import com.pico.spatial.ui.foundation.hover.spatialHoverEffect
import com.pico.spatial.ui.graphics.SpatialHoverStyle
import com.pico.spatial.ui.platform.HandController
import com.pico.spatial.ui.platform.HandControllerHapticType
import com.pico.spatial.ui.platform.LocalHandControllerHaptic
import com.pico.spatial.ui.platform.containers.LocalSpatialNavigator
import com.pico.spatial.ui.platform.containers.OpenStageResult
import com.pico.spatial.ui.platform.containers.StageStyle
import kotlinx.coroutines.launch
import java.util.Locale

private val Ink = GlassInk
private val Tile = GlassTile
private val Mint = GlassMint
private val Paper = GlassPaper

@Composable
internal fun Control(
    text: String,
    chosen: Boolean = false,
    enabled: Boolean = true,
    fontSize: TextUnit = 17.sp,
    horizontalPadding: Dp = 13.dp,
    minHeight: Dp = 44.dp,
    hapticType: HandControllerHapticType = HapticPress,
    accentFill: Color? = null,
    accentText: Color? = null,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(12.dp)
    val interactionSource = remember { MutableInteractionSource() }
    val fillColor = accentFill ?: if (chosen) Mint else Tile
    val textColor = accentText ?: if (chosen) Ink else Paper
    val borderColor = when {
        accentFill != null -> accentFill.copy(alpha = 0.8f)
        chosen -> Mint
        else -> GlassTileBorder
    }
    Box(
        modifier
            .clip(shape)
            .alpha(if (enabled) 1f else 0.42f)
            .background(fillColor)
            .border(1.dp, borderColor, shape)
            .spatialHoverEffect(SpatialHoverStyle.Highlight, enabled = enabled)
            .controllerHapticFeedback(type = hapticType, interactionSource = interactionSource)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
                onClick = onClick
            )
            .heightIn(min = minHeight)
            .padding(horizontal = horizontalPadding, vertical = 7.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            fontSize = fontSize,
            color = textColor,
            fontWeight = if (chosen || accentFill != null) FontWeight.SemiBold else FontWeight.Normal,
            style = MonoNumStyle,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
internal fun DropIn() {
    val nav = LocalSpatialNavigator.current
    val scope = rememberCoroutineScope()
    var opening by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    Control(
        text = if (error) "重试进入" else "步入片场 →",
        chosen = true,
        fontSize = 17.sp,
        horizontalPadding = 16.dp,
        minHeight = 46.dp,
        hapticType = HapticStrong
    ) {
        if (!opening) scope.launch {
            LensStageStore.finishConstruction()
            LensStageStore.finishSceneAdjustment()
            com.lensstage.app.render.FilmSetRenderer.captureLiveTable()
            opening = true
            try {
                error = nav.openStage(STUDIO_ID, style = StageStyle.Mixed) != OpenStageResult.Allowed
            } finally {
                opening = false
            }
        }
    }
}

@Composable
private fun Line(content: @Composable RowScope.() -> Unit) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content
    )
}

private enum class DeskTab(val label: String) { STAGE("搭景"), AI("AI 导演") }

@Composable
fun DirectorPanel() {
    val store = LensStageStore
    val state by store.state.collectAsState()
    val prop = state.subject
    val assets = LocalContext.current.assets
    var family by rememberSaveable { mutableStateOf(Family.ACTOR) }
    var tab by rememberSaveable { mutableStateOf(DeskTab.STAGE) }
    var settingsOpen by rememberSaveable { mutableStateOf(false) }

    Column(
        Modifier
            .fillMaxSize()
            .glassPanel(22.dp)
            .verticalScroll(rememberScrollState())
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Minimal 3-item top bar: [Left: Title + Count] ... [Right: Settings Gear + Primary DropIn]
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("造景台", color = Paper, fontWeight = FontWeight.Bold, fontSize = 26.sp)
                val lampCount = state.props.count { it.lamp != null }
                Box(
                    Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(Color(0x661D2B30))
                        .border(1.dp, GlassSectionBorder, RoundedCornerShape(999.dp))
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(
                        "${state.props.size} 件 · $lampCount 灯",
                        color = Mint,
                        fontSize = 14.sp,
                        style = MonoNumStyle
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                val shape = RoundedCornerShape(12.dp)
                val gearInteraction = remember { MutableInteractionSource() }
                Row(
                    Modifier
                        .heightIn(min = 46.dp)
                        .clip(shape)
                        .background(if (settingsOpen) Mint else Tile)
                        .border(1.dp, if (settingsOpen) Mint else GlassTileBorder, shape)
                        .spatialHoverEffect(SpatialHoverStyle.Highlight)
                        .controllerHapticFeedback(type = HapticPress, interactionSource = gearInteraction)
                        .clickable(interactionSource = gearInteraction, indication = null) {
                            settingsOpen = !settingsOpen
                        }
                        .padding(horizontal = 13.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    Box(
                        Modifier
                            .size(8.dp)
                            .background(if (state.onlineReady) GlassOnline else GlassMuted, CircleShape)
                    )
                    Text(
                        "⚙ 设置",
                        color = if (settingsOpen) Ink else Paper,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
                DropIn()
            }
        }

        if (settingsOpen) {
            SettingsPanel { settingsOpen = false }
            return@Column
        }

        // 2 Large XR-ergonomic navigation tabs (>= 48dp touch height)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DeskTab.entries.forEach { item ->
                Control(
                    text = item.label,
                    chosen = tab == item,
                    fontSize = 19.sp,
                    minHeight = 48.dp,
                    modifier = Modifier.weight(1f)
                ) { tab = item }
            }
        }

        if (tab == DeskTab.AI) {
            AiDirectorPanel()
            return@Column
        }

        // STAGE Tab — Card 1: Minimal category + quick add
        Column(Modifier.fillMaxWidth().glassCard().padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Line {
                    Family.entries.forEach {
                        Control(it.label, it == family, fontSize = 16.sp, horizontalPadding = 12.dp, minHeight = 38.dp) { family = it }
                    }
                }
                Control("重置", fontSize = 15.sp, horizontalPadding = 11.dp, minHeight = 36.dp) { store.resetSet() }
            }
            Asset.entries.filter { it.family == family }.chunked(5).forEach { row ->
                Line {
                    row.forEach { asset ->
                        Control("＋ ${asset.label}", fontSize = 15.sp, horizontalPadding = 10.dp, minHeight = 36.dp) { store.add(asset) }
                    }
                }
            }
            if (family == Family.SET) {
                Line {
                    Control("＋ 阶梯台", fontSize = 15.sp, horizontalPadding = 10.dp, minHeight = 36.dp) { store.add(loadSteps(assets)) }
                    Control("＋ 霓虹牌", fontSize = 15.sp, horizontalPadding = 10.dp, minHeight = 36.dp) { store.add(presetNeonSign()) }
                    Control("＋ 护栏", fontSize = 15.sp, horizontalPadding = 10.dp, minHeight = 36.dp) { store.add(presetRailing()) }
                    Control("＋ 卡座", fontSize = 15.sp, horizontalPadding = 10.dp, minHeight = 36.dp) { store.add(presetBooth()) }
                }
            }
        }

        // STAGE Tab — Card 2: Selected entity continuous SpatialSliders (no cluttered discrete step buttons)
        Column(Modifier.fillMaxWidth().glassCard().padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                fun selectRelative(step: Int) {
                    val index = state.props.indexOfFirst { it.id == prop.id }
                    store.select(state.props[Math.floorMod(index + step, state.props.size)].id)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Control("‹", fontSize = 18.sp, horizontalPadding = 12.dp, minHeight = 36.dp) { selectRelative(-1) }
                    Text(
                        prop.label,
                        fontWeight = FontWeight.Bold,
                        fontSize = 19.sp,
                        color = Mint,
                        maxLines = 1
                    )
                    Control("›", fontSize = 18.sp, horizontalPadding = 12.dp, minHeight = 36.dp) { selectRelative(1) }
                    val p = prop.position
                    Text(
                        String.format(Locale.ROOT, "%.2f, %.2f, %.2f m", p.x, p.y, p.z),
                        color = GlassMuted,
                        fontSize = 14.sp,
                        style = MonoNumStyle
                    )
                }
                Control(
                    text = "删除",
                    enabled = state.props.size > 1,
                    fontSize = 15.sp,
                    horizontalPadding = 12.dp,
                    minHeight = 36.dp,
                    accentFill = Color(0x706B2228),
                    accentText = Paper
                ) { store.deleteSelected() }
            }

            if (prop.lamp != null) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Gel.entries.forEach { gel ->
                        Control(
                            text = gel.label,
                            chosen = gel == prop.lamp.gel,
                            fontSize = 15.sp,
                            horizontalPadding = 12.dp,
                            modifier = Modifier.weight(1f)
                        ) {
                            store.edit(prop.id) { it.copy(lamp = it.lamp!!.copy(gel = gel)) }
                        }
                    }
                }
                SpatialSlider(
                    label = "亮度",
                    valueText = "${prop.lamp.intensity.toInt()} lm",
                    value = prop.lamp.intensity,
                    min = 0f,
                    max = 25000f,
                    step = 250f
                ) { next ->
                    val lm = SliderMath.clampIntensity(next)
                    store.edit(prop.id) { it.copy(lamp = it.lamp!!.copy(intensity = lm)) }
                }
                SpatialSlider(
                    label = "俯仰",
                    valueText = "${prop.rotation.x.toInt()}°",
                    value = prop.rotation.x,
                    min = -80f,
                    max = 0f,
                    step = 1f
                ) { next ->
                    val pitch = SliderMath.clampPitch(next)
                    store.edit(prop.id) { it.copy(rotation = it.rotation.copy(x = pitch)) }
                }
            } else {
                val yaw = SliderMath.normalizeYaw(prop.rotation.y)
                SpatialSlider(
                    label = "旋转",
                    valueText = "${yaw.toInt()}°",
                    value = yaw,
                    min = -180f,
                    max = 180f,
                    step = 2f
                ) { next ->
                    store.edit(prop.id) { it.copy(rotation = it.rotation.copy(y = next)) }
                }
                SpatialSlider(
                    label = "缩放",
                    valueText = String.format(Locale.ROOT, "%.2fx", prop.scale),
                    value = prop.scale,
                    min = 0.3f,
                    max = 2.5f,
                    step = 0.05f
                ) { next ->
                    store.edit(prop.id) { it.copy(scale = SliderMath.clampScale(next)) }
                }
                SpatialSlider(
                    label = "高度",
                    valueText = String.format(Locale.ROOT, "%.2f m", prop.position.y),
                    value = prop.position.y,
                    min = 0f,
                    max = 2.2f,
                    step = 0.05f
                ) { next ->
                    store.edit(prop.id) { it.copy(position = it.position.copy(y = SliderMath.clampHeight(next, isLamp = false))) }
                }
            }

            // Slim XZ planar micro-drag pad alongside direct 3D tabletop tap & drag
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(36.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Tile)
                    .border(1.dp, GlassTileBorder, RoundedCornerShape(10.dp))
                    .spatialHoverEffect(SpatialHoverStyle.Highlight)
                    .pointerInput(prop.id) {
                        detectDragGestures { change, d ->
                            change.consume()
                            store.offset(prop.id, V3(d.x * .004f, 0f, d.y * .004f))
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                Text("直接轻点/拖拽 3D 沙盘道具 · 或在此平面微调 XZ", color = GlassMuted, fontSize = 14.sp)
            }
        }
    }
}

@Composable
internal fun ViewfinderOsd() {
    val state by LensStageStore.state.collectAsState()
    Row(
        Modifier
            .width(620.dp)
            .height(42.dp)
            .glassPanel(12.dp)
            .padding(horizontal = 14.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("${state.focal}mm", color = Mint, fontWeight = FontWeight.Bold, fontSize = 18.sp, style = MonoNumStyle)
            Text(if (state.aspectScope) "2.39:1 SCOPE" else "16:9", color = Paper, fontSize = 16.sp, style = MonoNumStyle)
            Text("24fps", color = GlassMuted, fontSize = 16.sp, style = MonoNumStyle)
            Text(state.style.label, color = Paper, fontSize = 16.sp)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (state.recording) {
                PulsingDot(Color(0xFFE94E58), active = true, size = 10.dp)
                Text(
                    String.format(Locale.ROOT, "REC 00:%04.1f", state.recordingElapsedMs / 1000f),
                    color = Color(0xFFFF8890),
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp,
                    style = MonoNumStyle
                )
            } else {
                Box(Modifier.size(8.dp).background(Mint, CircleShape))
                Text("STBY", color = Mint, fontSize = 16.sp, style = MonoNumStyle)
            }
        }
    }
}

@Composable
internal fun StudioBar(onReturn: () -> Unit) {
    val store = LensStageStore
    val state by store.state.collectAsState()
    val ctx = LocalContext.current.applicationContext
    val haptic = LocalHandControllerHaptic.current
    var ready by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var flashRim by remember { mutableStateOf(false) }
    var moreExpanded by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("准备快门") }

    LaunchedEffect(state.flashSeq) {
        if (state.flashSeq == 0L) return@LaunchedEffect
        flashRim = true
        kotlinx.coroutines.delay(140)
        flashRim = false
    }
    LaunchedEffect(state.props) {
        ready = false
        try {
            com.lensstage.app.render.Shutter.prepare(ctx, state)
            ready = true
            status = "就绪"
        } catch (e: Exception) {
            android.util.Log.e("LensStageGuide", "Prepare failed", e)
            status = "快门初始化失败"
        }
    }

    Column(
        Modifier
            .width(760.dp)
            .glassPanel(20.dp, borderColor = if (flashRim) Color.White else GlassBorder)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Primary single-row 6-control cinema dock
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 1. Compact [ 24 | 50 | 85 ] focal segmented bar
            Row(
                Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0x90182327))
                    .border(1.dp, GlassTileBorder, RoundedCornerShape(12.dp))
                    .padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                listOf(24, 50, 85).forEach { mm ->
                    val chosen = state.focal == mm
                    val focalShape = RoundedCornerShape(9.dp)
                    val focalInteraction = remember(mm) { MutableInteractionSource() }
                    Box(
                        Modifier
                            .clip(focalShape)
                            .background(if (chosen) Mint else Color.Transparent)
                            .spatialHoverEffect(SpatialHoverStyle.Highlight)
                            .controllerHapticFeedback(type = HapticPress, interactionSource = focalInteraction)
                            .clickable(interactionSource = focalInteraction, indication = null) { store.lens(mm) }
                            .heightIn(min = 38.dp)
                            .padding(horizontal = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            "${mm}",
                            color = if (chosen) Ink else Paper,
                            fontSize = 17.sp,
                            fontWeight = if (chosen) FontWeight.Bold else FontWeight.Medium,
                            style = MonoNumStyle
                        )
                    }
                }
            }

            Spacer(Modifier.weight(1f))

            // 2. Hero Red Shutter button
            val shutterEnabled = ready && !busy && !state.recording && state.progress == 1f
            val shutterInteraction = remember { MutableInteractionSource() }
            Box(
                Modifier
                    .height(48.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .alpha(if (shutterEnabled) 1f else 0.5f)
                    .background(GlassCrimson)
                    .border(1.dp, Color(0x66FFFFFF), RoundedCornerShape(24.dp))
                    .spatialHoverEffect(SpatialHoverStyle.Highlight, enabled = shutterEnabled)
                    .controllerHapticFeedback(type = HapticStrong, interactionSource = shutterInteraction)
                    .clickable(
                        interactionSource = shutterInteraction,
                        indication = null,
                        enabled = shutterEnabled
                    ) {
                        val pressed = android.os.SystemClock.elapsedRealtimeNanos()
                        store.finishConstruction()
                        store.finishSceneAdjustment()
                        val snap = store.state.value
                        busy = true
                        com.lensstage.app.state.FilmProduction.expose(ctx, snap, pressed) { result ->
                            status = result
                            busy = false
                        }
                    }
                    .padding(horizontal = 18.dp),
                contentAlignment = Alignment.Center
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(10.dp).background(Paper, CircleShape))
                    Spacer(Modifier.width(7.dp))
                    Text(if (busy) "显影中" else "快门", color = Paper, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                }
            }

            // 3. Hero Motion Record button (click for 3s or hold to record + haptic feedback)
            val recReady by rememberUpdatedState(ready && !busy && state.progress == 1f)
            val recActive by rememberUpdatedState(state.recording)
            Box(
                Modifier
                    .height(48.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .background(if (state.recording) Color(0xFFD97724) else Tile)
                    .border(1.dp, if (state.recording) Color(0x88FFFFFF) else GlassTileBorder, RoundedCornerShape(24.dp))
                    .spatialHoverEffect(SpatialHoverStyle.Highlight)
                    .semantics {
                        onClick(label = "录运镜") {
                            runCatching { haptic.feedback(HapticStrong, HandController.Right) }
                            if (recActive) {
                                com.lensstage.app.state.MotionRecorder.stop()
                                true
                            } else if (recReady) {
                                com.lensstage.app.state.MotionRecorder.start(ctx) { result ->
                                    status = result
                                }
                                true
                            } else false
                        }
                    }
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            down.consume()
                            runCatching { haptic.feedback(HapticStrong, HandController.Right) }
                            val downAt = android.os.SystemClock.uptimeMillis()
                            val wasRecording = recActive
                            if (wasRecording) {
                                waitForUpOrCancellation()?.consume()
                                com.lensstage.app.state.MotionRecorder.stop()
                            } else if (recReady) {
                                com.lensstage.app.state.MotionRecorder.start(ctx) { result ->
                                    status = result
                                }
                                val up = waitForUpOrCancellation()
                                up?.consume()
                                val heldMs = android.os.SystemClock.uptimeMillis() - downAt
                                if (heldMs >= 450L) {
                                    com.lensstage.app.state.MotionRecorder.stop()
                                }
                            }
                        }
                    }
                    .padding(horizontal = 15.dp),
                contentAlignment = Alignment.Center
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PulsingDot(
                        color = if (state.recording) Paper else Color(0xFFE9565C),
                        active = state.recording,
                        size = 10.dp
                    )
                    Spacer(Modifier.width(7.dp))
                    Text(
                        if (state.recording) "结束 ${String.format(Locale.ROOT, "%.1fs", state.recordingElapsedMs / 1000f)}"
                        else "录运镜",
                        color = Paper,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold,
                        style = MonoNumStyle
                    )
                }
            }

            Spacer(Modifier.weight(1f))

            // 4. Viewfinder toggle
            Control(
                text = "取景框",
                chosen = state.viewfinderVisible,
                fontSize = 16.sp,
                horizontalPadding = 11.dp
            ) { store.toggleViewfinder() }

            // 5. Expandable secondary drawer toggle
            Control(
                text = if (moreExpanded) "收起 ⌄" else "更多 ⌃",
                chosen = moreExpanded,
                fontSize = 16.sp,
                horizontalPadding = 11.dp
            ) { moreExpanded = !moreExpanded }

            // 6. Return to MR table
            Control(
                text = "← 沙盘",
                fontSize = 16.sp,
                horizontalPadding = 11.dp,
                hapticType = HapticStrong,
                onClick = onReturn
            )
        }

        // Expandable 2nd row: Aspect ratio + 4 orbit presets + Sky style + Reset + status pill
        AnimatedVisibility(
            visible = moreExpanded,
            enter = expandVertically(),
            exit = shrinkVertically()
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Control(
                        text = if (state.aspectScope) "2.39:1" else "16:9",
                        chosen = state.aspectScope,
                        fontSize = 16.sp,
                        horizontalPadding = 10.dp
                    ) { store.toggleAspectScope() }
                    Shot.entries.forEach { shot ->
                        Control(
                            text = shot.label,
                            chosen = state.shot == shot,
                            fontSize = 16.sp,
                            horizontalPadding = 10.dp
                        ) { store.startShot(shot) }
                    }
                    Control(
                        text = "${state.style.label} ↻",
                        fontSize = 16.sp,
                        horizontalPadding = 10.dp
                    ) {
                        val all = Style.entries
                        store.style(all[(state.style.ordinal + 1) % all.size])
                    }
                    Control("复位", fontSize = 16.sp, horizontalPadding = 10.dp) { store.resetCamera() }
                    Spacer(Modifier.weight(1f))
                    StatusPill(status, pulsing = busy || state.recording)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    CameraPreset.entries.forEach { preset ->
                        Control(preset.label, fontSize = 15.sp, horizontalPadding = 10.dp) {
                            store.cameraPreset(preset)
                        }
                    }
                }
            }
        }

        // Ultra-slim 32dp deep-space glass CameraPad
        AndroidView(factory = { CameraPad(it) }, modifier = Modifier.fillMaxWidth().height(32.dp))
    }
}
