package com.lensstage.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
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
import com.lensstage.app.boardId
import com.lensstage.app.ai.loadSteps
import com.lensstage.app.ai.presetBooth
import com.lensstage.app.ai.presetNeonSign
import com.lensstage.app.ai.presetRailing
import com.lensstage.app.domain.*
import com.lensstage.app.state.LensStageStore
import com.lensstage.app.state.SetState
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
            .sizeIn(minWidth = 44.dp, minHeight = minHeight.coerceAtLeast(44.dp))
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
internal fun DropIn(enabled: Boolean = true) {
    val nav = LocalSpatialNavigator.current
    val scope = rememberCoroutineScope()
    var opening by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    Control(
        text = if (error && enabled) "重试进入" else "步入片场 →",
        chosen = enabled,
        enabled = enabled && !opening,
        fontSize = 17.sp,
        horizontalPadding = 16.dp,
        minHeight = 46.dp,
        hapticType = HapticStrong
    ) {
        if (!opening && LensStageStore.state.value.hasScene) scope.launch {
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

private enum class DeskTab(val label: String) { AI("AI 造景"), STAGE("布景微调") }

@Composable
fun DirectorPanel() {
    val store = LensStageStore
    val state by store.state.collectAsState()
    val scope = rememberCoroutineScope()
    var tab by rememberSaveable { mutableStateOf(DeskTab.AI) }
    var settingsOpen by rememberSaveable { mutableStateOf(false) }

    Column(
        Modifier.fillMaxSize().glassPanel(22.dp).padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("造景台", color = Paper, fontWeight = FontWeight.Bold, fontSize = 29.sp)
            val name = state.script.lineSequence().firstOrNull()?.trim().orEmpty().ifBlank { "手搭片场" }
            val shortName = if (name.length > 14) name.take(13) + "…" else name
            val pill = RoundedCornerShape(50)
            Text(
                if (state.hasScene) "$shortName · ${state.props.size} 件" else "等待造景",
                color = if (state.hasScene) Mint else GlassMuted,
                fontSize = 15.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .clip(pill)
                    .background(GlassTile)
                    .border(1.dp, GlassSectionBorder, pill)
                    .padding(horizontal = 12.dp, vertical = 5.dp)
            )
            Spacer(Modifier.weight(1f))
            Control("⚙ 设置", chosen = settingsOpen, fontSize = 16.sp, minHeight = 46.dp) {
                settingsOpen = !settingsOpen
            }
            DropIn(enabled = state.hasScene)
        }

        if (!settingsOpen) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DeskTab.entries.forEach { item ->
                    val active = tab == item
                    Control(
                        text = item.label,
                        chosen = active,
                        accentFill = if (active) Color(0xFF28282E) else null,
                        accentText = if (active) Paper else GlassMuted,
                        fontSize = 19.sp,
                        minHeight = 48.dp,
                        modifier = Modifier.weight(1f)
                    ) { tab = item }
                }
            }
        }

        AiDirectorPanel(visible = !settingsOpen && tab == DeskTab.AI)
        if (settingsOpen) {
            val navigator = LocalSpatialNavigator.current
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (state.archivedShots.isNotEmpty()) {
                    Control("历史分镜", fontSize = 16.sp) {
                        val slots = state.archivedShots.map { state.boardSlot(it.number) }.distinct().sorted()
                        scope.launch {
                            for (slot in slots) {
                                val id = boardId(slot)
                                if (!navigator.restoreWindowContainer(id, tag = "wall")) {
                                    navigator.openWindowContainer(id, tag = "wall")
                                }
                            }
                        }
                        settingsOpen = false
                    }
                }
                SettingsPanel { settingsOpen = false }
            }
        } else if (tab == DeskTab.STAGE) {
            StageTuning(state)
        }
    }
}

@Composable
private fun StageTuning(state: SetState) {
    val store = LensStageStore
    val assets = LocalContext.current.assets
    var family by rememberSaveable { mutableStateOf(Family.ACTOR) }
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(Modifier.fillMaxWidth().glassCard().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("添置道具", color = Paper, fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
                Family.entries.forEach { item ->
                    Control(
                        text = if (item == Family.ACTOR) "人物" else item.label,
                        chosen = item == family,
                        fontSize = 16.sp,
                        modifier = Modifier.weight(1f)
                    ) { family = item }
                }
                Control("清空", enabled = state.props.isNotEmpty(), fontSize = 15.sp) { store.clearSet() }
            }
            Asset.entries.filter { it.family == family }.chunked(4).forEach { group ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    group.forEach { asset ->
                        Control("＋ ${asset.label}", fontSize = 15.sp, modifier = Modifier.weight(1f)) { store.add(asset) }
                    }
                    repeat(4 - group.size) { Spacer(Modifier.weight(1f)) }
                }
            }
            if (family == Family.SET) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Control("＋ 阶梯台", fontSize = 15.sp, modifier = Modifier.weight(1f)) { store.add(loadSteps(assets)) }
                    Control("＋ 霓虹牌", fontSize = 15.sp, modifier = Modifier.weight(1f)) { store.add(presetNeonSign()) }
                    Control("＋ 护栏", fontSize = 15.sp, modifier = Modifier.weight(1f)) { store.add(presetRailing()) }
                    Control("＋ 卡座", fontSize = 15.sp, modifier = Modifier.weight(1f)) { store.add(presetBooth()) }
                }
            }
        }

        val prop = state.subject
        Column(Modifier.fillMaxWidth().glassCard().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (prop == null) {
                Text("当前选中", color = Paper, fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    "轻点沙盘里的道具或灯光即可微调，也可以直接拖拽/双指缩放旋转",
                    color = GlassMuted,
                    fontSize = 17.sp,
                    modifier = Modifier.padding(vertical = 6.dp)
                )
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    fun selectRelative(step: Int) {
                        val index = state.props.indexOfFirst { it.id == prop.id }
                        store.select(state.props[Math.floorMod(index + step, state.props.size)].id)
                    }
                    Control("‹", enabled = state.props.size > 1) { selectRelative(-1) }
                    Text(prop.label, fontWeight = FontWeight.Bold, fontSize = 19.sp, color = Mint,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Control("›", enabled = state.props.size > 1) { selectRelative(1) }
                    Spacer(Modifier.weight(1f))
                    Control("删除", fontSize = 15.sp, accentFill = Color(0x662B1417), accentText = Color(0xFFFF9B9B)) {
                        store.deleteSelected()
                    }
                }
                key(prop.id) { PropSliders(prop) }
            }
        }
    }
}

@Composable
private fun PropSliders(prop: Prop) {
    val store = LensStageStore
    val lamp = prop.lamp
    if (lamp != null) {
        SpatialSlider("色温", "${lamp.kelvin} K", lamp.kelvin.toFloat(),
            Gel.WARM.kelvin.toFloat(), Gel.COOL.kelvin.toFloat(), 100f) { next ->
            store.edit(prop.id) { it.copy(lamp = it.lamp?.copy(temperature = next.toInt())) }
        }
        SpatialSlider("亮度", "${lamp.intensity.toInt()} lm", lamp.intensity, 0f, 25000f, 250f) { next ->
            store.edit(prop.id) { it.copy(lamp = it.lamp?.copy(intensity = SliderMath.clampIntensity(next))) }
        }
        SpatialSlider("俯仰", "${prop.rotation.x.toInt()}°", prop.rotation.x, -80f, 0f, 1f) { next ->
            store.edit(prop.id) { it.copy(rotation = it.rotation.copy(x = SliderMath.clampPitch(next))) }
        }
    } else {
        val yaw = SliderMath.normalizeYaw(prop.rotation.y)
        SpatialSlider("旋转", "${yaw.toInt()}°", yaw, -180f, 180f, 2f) { next ->
            store.edit(prop.id) { it.copy(rotation = it.rotation.copy(y = next)) }
        }
        SpatialSlider("缩放", String.format(Locale.ROOT, "%.2fx", prop.scale), prop.scale, .3f, 2.5f, .05f) { next ->
            store.edit(prop.id) { it.copy(scale = SliderMath.clampScale(next)) }
        }
        SpatialSlider("高度", String.format(Locale.ROOT, "%.2f m", prop.position.y), prop.position.y, 0f, 2.2f, .05f) { next ->
            store.edit(prop.id) { it.copy(position = it.position.copy(y = SliderMath.clampHeight(next, isLamp = false))) }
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
                    .background(Color(0xC208080A))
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
                            .sizeIn(minWidth = 44.dp, minHeight = 44.dp)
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
                    .background(if (state.recording) GlassCrimson else Tile)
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

        AndroidView(
            factory = { context ->
                CameraPad(context) { runCatching { haptic.feedback(HapticPress, HandController.Right) } }
            },
            modifier = Modifier.fillMaxWidth().height(44.dp).spatialHoverEffect(SpatialHoverStyle.Highlight)
        )
    }
}
