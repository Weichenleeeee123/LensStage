package com.lensstage.app.ui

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
import com.lensstage.app.ai.SceneBlueprintClient
import com.lensstage.app.ai.CodeCadClient
import com.lensstage.app.ai.presetBooth
import com.lensstage.app.ai.presetNeonSign
import com.lensstage.app.ai.presetRailing
import com.lensstage.app.domain.*
import com.lensstage.app.platform.rememberVoiceInputController
import com.lensstage.app.state.LensStageStore
import com.lensstage.app.state.MotionRecorder
import com.lensstage.app.state.SetState
import com.lensstage.app.state.generatedReferencePath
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs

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
            com.lensstage.app.render.FilmSetRenderer.stopLiveTablePip()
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
    var tab by rememberSaveable { mutableStateOf(DeskTab.AI) }
    var settingsOpen by rememberSaveable { mutableStateOf(false) }
    var projectsOpen by rememberSaveable { mutableStateOf(false) }
    var animatic by remember { mutableStateOf(false) }
    val export = rememberStoryboardExport()

    export.pack?.let {
        StoryboardExportSheet(it, close = export::close)
        return
    }
    if (animatic) {
        AnimaticPlayer(state.board, close = { animatic = false })
        return
    }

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
                    .weight(1f)
                    .clip(pill)
                    .background(GlassTile)
                    .border(1.dp, GlassSectionBorder, pill)
                    .padding(horizontal = 12.dp, vertical = 5.dp)
            )
            Control("↶", enabled = state.canUndo && !projectsOpen, horizontalPadding = 8.dp) { store.undo() }
            Control("↷", enabled = state.canRedo && !projectsOpen, horizontalPadding = 8.dp) { store.redo() }
            if (state.board.isNotEmpty()) Control("连播预演", fontSize = 14.sp, horizontalPadding = 8.dp) { animatic = true }
            Control("场次", chosen = projectsOpen, fontSize = 16.sp, minHeight = 46.dp) {
                projectsOpen = !projectsOpen
                settingsOpen = false
            }
            Control("⚙ 设置", chosen = settingsOpen, fontSize = 16.sp, minHeight = 46.dp) {
                settingsOpen = !settingsOpen
                projectsOpen = false
            }
            DropIn(enabled = state.hasScene)
        }

        if (!settingsOpen && !projectsOpen) {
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

        AiDirectorPanel(visible = !settingsOpen && !projectsOpen && tab == DeskTab.AI)
        if (projectsOpen) {
            ProjectPanel(state, export, openAnimatic = { animatic = true }) { projectsOpen = false }
        } else if (settingsOpen) {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SettingsPanel { settingsOpen = false }
            }
        } else if (tab == DeskTab.STAGE) {
            StageTuning(state)
        }
    }
}

@Composable
private fun ProjectPanel(
    state: SetState,
    export: StoryboardExportControls,
    openAnimatic: () -> Unit,
    close: () -> Unit,
) {
    val store = LensStageStore
    val context = LocalContext.current
    val navigator = LocalSpatialNavigator.current
    val scope = rememberCoroutineScope()
    val current = state.projects.firstOrNull { it.projectId == state.currentProjectId }
    var name by remember(state.sceneRevision, current?.name) {
        mutableStateOf(current?.name ?: state.script.lineSequence().firstOrNull().orEmpty().take(24))
    }
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf<String?>(null) }
    var chooseAnchor by remember { mutableStateOf(false) }
    val anchors = remember(state.board, state.archivedShots) {
        (state.board + state.archivedShots).distinctBy { it.id }.sortedByDescending { it.number }
            .filter { it.generatedReferencePath() != null }
    }

    fun runProjectAction(message: String, action: () -> Unit) {
        if (busy) return
        busy = true
        confirmation = null
        scope.launch {
            try {
                withContext(Dispatchers.IO) { action() }
                notice = message
            } catch (exception: CancellationException) {
                throw exception
            } catch (_: Exception) {
                notice = "操作失败，原有场次未替换"
            } finally {
                busy = false
            }
        }
    }

    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.fillMaxWidth().glassCard().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("场次管理", color = GlassPaper, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            SpatialField("场次名称", name) { name = it.take(80) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Control("保存当前场次", chosen = true, enabled = !busy, fontSize = 16.sp) {
                    val title = name
                    runProjectAction("场次已保存") { store.saveProject(context, title) }
                }
                Control(if (confirmation == "new") "确认新建" else "新建空场次", enabled = !busy, fontSize = 16.sp) {
                    if (confirmation == "new" || (!state.hasScene && state.props.isEmpty() && state.castImagePath == null &&
                            state.customStylePrompt.isBlank() && state.anchorShotId == null && state.script.isBlank())) {
                        runProjectAction("已新建空场次") { store.newProject(context) }
                    } else confirmation = "new"
                }
            }
            if (confirmation == "new" || confirmation?.startsWith("load:") == true) {
                Text("未保存的修改不会保留。可先保存当前场次。", color = GlassMuted, fontSize = 14.sp)
            }
            if (notice.isNotBlank()) StatusPill(notice)
            if (state.projects.isEmpty()) Text("暂无已保存的场次", color = GlassMuted, fontSize = 14.sp)
            state.projects.forEach { project ->
                val id = project.projectId
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(if (id == state.currentProjectId) "${project.name} · 当前" else project.name,
                        modifier = Modifier.weight(1f), color = GlassPaper, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Control(if (confirmation == "load:$id") "确认加载" else "加载", enabled = !busy, fontSize = 14.sp) {
                        if (confirmation == "load:$id") runProjectAction("已加载「${project.name}」") { store.loadProject(context, id) }
                        else confirmation = "load:$id"
                    }
                    val removing = confirmation == "trash:$id"
                    Control(if (removing) "确认移除" else "移除", enabled = !busy, fontSize = 14.sp, accentFill = GlassCrimson.takeIf { removing },
                        accentText = GlassPaper.takeIf { removing }) {
                        if (removing) runProjectAction("场次已从列表移除，文件保留") { store.deleteProject(context, id) }
                        else confirmation = "trash:$id"
                    }
                }
            }
        }
        Column(Modifier.fillMaxWidth().glassCard().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("分镜与连续性", color = GlassPaper, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            if (state.board.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Control("连播预演", fontSize = 15.sp, onClick = openAnimatic)
                    Control(if (export.busy) "导出中…" else "整场导出 / 传电脑", chosen = true,
                        enabled = !export.busy, fontSize = 15.sp) { export.scene(state) }
                }
                if (export.problem) StatusPill("制片包导出失败")
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Control("历史分镜", enabled = state.archivedShots.isNotEmpty() && !busy, fontSize = 16.sp) {
                    val slots = state.archivedShots.map { state.boardSlot(it.number) }.distinct().sorted()
                    scope.launch {
                        for (slot in slots) {
                            val id = boardId(slot)
                            if (!navigator.restoreWindowContainer(id, tag = "wall")) navigator.openWindowContainer(id, tag = "wall")
                        }
                        close()
                    }
                }
                Control(if (chooseAnchor) "收起连续性锚点" else "选择连续性锚点", chosen = chooseAnchor,
                    enabled = anchors.isNotEmpty() && !busy, fontSize = 16.sp) { chooseAnchor = !chooseAnchor }
                if (state.anchorShotId != null) Control("清除锚点", enabled = !busy, fontSize = 16.sp) { store.setAnchorShot(null) }
            }
            anchors.firstOrNull { it.id == state.anchorShotId }?.let {
                Text("当前锚点：镜头 ${it.number}", color = GlassMint, fontSize = 14.sp)
            }
            if (chooseAnchor) anchors.forEach { frame ->
                Control("使用镜头 ${frame.number} · ${frame.style.label}", chosen = frame.id == state.anchorShotId, enabled = !busy, fontSize = 15.sp) {
                    store.setAnchorShot(frame.id)
                }
            }
        }
    }
}

@Composable
private fun StageTuning(state: SetState) {
    val store = LensStageStore
    val assets = LocalContext.current.assets
    var family by rememberSaveable { mutableStateOf(Family.ACTOR) }
    var clearArmed by remember(state.sceneRevision) { mutableStateOf(false) }
    LaunchedEffect(clearArmed) {
        if (clearArmed) {
            delay(3000)
            clearArmed = false
        }
    }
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
                Control("轴线", chosen = state.axisGuideVisible, fontSize = 15.sp) { store.toggleAxisGuide() }
                Control(if (clearArmed) "确认清空?" else "清空", enabled = state.props.isNotEmpty(), fontSize = 15.sp,
                    accentFill = GlassCrimson.takeIf { clearArmed }, accentText = Paper.takeIf { clearArmed }) {
                    if (clearArmed) {
                        clearArmed = false
                        store.clearSet()
                    } else clearArmed = true
                }
            }
            Asset.entries.filter { it.family == family }.chunked(4).forEach { group ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    group.forEach { asset ->
                        Control("＋ ${asset.label}", fontSize = 15.sp, modifier = Modifier.weight(1f)) { store.add(asset) }
                    }
                    repeat(4 - group.size) { Spacer(Modifier.weight(1f)) }
                }
            }
            if (family == Family.LIGHT) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("布光预设", color = GlassMuted, fontSize = 15.sp)
                    LightingPreset.entries.forEach { preset ->
                        Control(preset.label, fontSize = 15.sp, modifier = Modifier.weight(1f)) {
                            store.applyLightingPreset(preset)
                        }
                    }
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
                    Text(prop.label, modifier = Modifier.weight(1f), fontWeight = FontWeight.Bold, fontSize = 19.sp, color = Mint,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Control("›", enabled = state.props.size > 1) { selectRelative(1) }
                    Control("删除", fontSize = 15.sp, accentFill = Color(0x662B1417), accentText = Color(0xFFFF9B9B)) {
                        store.deleteSelected()
                    }
                }
                key(prop.id) {
                    PropSliders(prop)
                    prop.actorAsset?.let { ActorControls(prop, it) }
                    if (prop.lamp != null) {
                        val lead = primaryActorLightTarget(state.props)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Control("瞄准主角", enabled = lead != null, fontSize = 15.sp) {
                                lead?.let { store.aimLightAt(prop.id, it) }
                            }
                            Control("瞄准中心", fontSize = 15.sp) {
                                store.aimLightAt(prop.id, lightingSubjectCenter(store.state.value.props))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ActorControls(prop: Prop, activePose: Asset) {
    val store = LensStageStore
    var name by remember(prop.actorName) { mutableStateOf(prop.actorName.orEmpty()) }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (tag in listOf("主角 A", "对手 B", "路人")) {
            Control(tag, chosen = prop.actorName == tag, fontSize = 15.sp) { store.renameActor(prop.id, tag) }
        }
        Control("清除名", enabled = name.isNotEmpty() || prop.actorName != null, fontSize = 15.sp) {
            name = ""
            store.renameActor(prop.id, "")
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.Bottom) {
        Box(Modifier.weight(1f)) { SpatialField("角色名", name) { name = it } }
        Control("保存名", enabled = name.trim() != prop.actorName.orEmpty(), fontSize = 15.sp) {
            store.renameActor(prop.id, name)
        }
    }
    Text("原地换姿态", color = Paper, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
    Asset.entries.filter { it.family == Family.ACTOR }.chunked(4).forEach { poses ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            poses.forEach { pose ->
                Control(pose.label, chosen = pose == activePose, fontSize = 15.sp, modifier = Modifier.weight(1f)) {
                    store.changeActorPose(prop.id, pose)
                }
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
            Gel.WARM.kelvin.toFloat(), Gel.COOL.kelvin.toFloat(), 100f) { next, gesture ->
            store.edit(prop.id, gesture) { it.copy(lamp = it.lamp?.copy(temperature = next.toInt())) }
        }
        SpatialSlider("亮度", "${lamp.intensity.toInt()} lm", lamp.intensity, 0f, 25000f, 250f) { next, gesture ->
            store.edit(prop.id, gesture) { it.copy(lamp = it.lamp?.copy(intensity = SliderMath.clampIntensity(next))) }
        }
        SpatialSlider("俯仰", "${prop.rotation.x.toInt()}°", prop.rotation.x, -80f, 0f, 1f) { next, gesture ->
            store.edit(prop.id, gesture) { it.copy(rotation = it.rotation.copy(x = SliderMath.clampPitch(next))) }
        }
        val yaw = SliderMath.normalizeYaw(prop.rotation.y)
        SpatialSlider("方向", "${yaw.toInt()}°", yaw, -180f, 180f, 1f) { next, gesture ->
            store.edit(prop.id, gesture) { it.copy(rotation = it.rotation.copy(y = next)) }
        }
        SpatialSlider("高度", String.format(Locale.ROOT, "%.2f m", prop.position.y), prop.position.y, 1.8f, 6f, .05f) { next, gesture ->
            store.edit(prop.id, gesture) { it.copy(position = it.position.copy(y = next.coerceIn(1.8f, 6f))) }
        }
    } else {
        val yaw = SliderMath.normalizeYaw(prop.rotation.y)
        SpatialSlider("旋转", "${yaw.toInt()}°", yaw, -180f, 180f, 2f) { next, gesture ->
            store.edit(prop.id, gesture) { it.copy(rotation = it.rotation.copy(y = next)) }
        }
        SpatialSlider("缩放", String.format(Locale.ROOT, "%.2fx", prop.scale), prop.scale, .3f, 2.5f, .05f) { next, gesture ->
            store.edit(prop.id, gesture) { it.copy(scale = SliderMath.clampScale(next)) }
        }
        SpatialSlider("高度", String.format(Locale.ROOT, "%.2f m", prop.position.y), prop.position.y, 0f, 2.2f, .05f) { next, gesture ->
            store.edit(prop.id, gesture) { it.copy(position = it.position.copy(y = SliderMath.clampHeight(next, isLamp = false))) }
        }
    }
}

@Composable
internal fun ActionAxisWarning() = StatusPill("⚠ 越轴 (180°)", accent = Color(0xFFFFCC82))

@Composable
internal fun ViewfinderOsd() {
    val snapshot = LensStageStore.state.collectAsState()
    val readout by remember {
        derivedStateOf {
            val state = snapshot.value
            Triple(state.focal, state.aspectScope, state.recordingElapsedMs.div(1000).toInt().takeIf { state.recording })
        }
    }
    val (focal, scope, elapsed) = readout
    val duration by remember { derivedStateOf { snapshot.value.motionDurationSec } }
    val rollLabel by remember {
        derivedStateOf {
            val roll = snapshot.value.camera.roll
            if (abs(roll) >= 1f) String.format(Locale.ROOT, "  ·  R %+.0f°", roll) else ""
        }
    }
    val crossesAxis by remember { derivedStateOf { snapshot.value.crossesActionAxis } }
    Row(
        Modifier.width(615.dp).height(35.dp).glassPanel(8.dp).padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("${focal} mm  ·  ${if (scope) "2.39:1" else "16:9"}$rollLabel", color = Paper, fontSize = 15.sp, style = MonoNumStyle)
        if (crossesAxis) ActionAxisWarning()
        if (elapsed != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(8.dp).background(GlassCrimson, CircleShape))
                Text("REC 00:0${elapsed.coerceIn(0, duration)} / 00:0$duration", color = Paper,
                    fontWeight = FontWeight.Bold, fontSize = 15.sp, style = MonoNumStyle)
            }
        }
    }
}

private data class StudioControls(
    val focal: Int, val scope: Boolean, val recording: Boolean,
    val finder: Boolean, val style: Style, val shot: Shot?,
    val followHead: Boolean, val followController: Boolean,
)

@Composable
private fun StudioSubjectHud(prop: Prop, lead: Prop?) {
    val store = LensStageStore
    val pose = prop.actorAsset
    val lamp = prop.lamp
    Row(
        Modifier.glassPanel(12.dp).padding(horizontal = 10.dp, vertical = 5.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("VR 现场微调", color = Mint, fontSize = 13.sp)
        Text(prop.label, color = Paper, fontSize = 14.sp, maxLines = 1,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 130.dp))
        if (lamp != null) {
            fun brightness(delta: Float) = store.edit(prop.id) { item ->
                item.copy(lamp = item.lamp?.let { it.copy(intensity = SliderMath.clampIntensity(it.intensity + delta)) })
            }
            Control("−亮度", fontSize = 14.sp) { brightness(-1000f) }
            Control("+亮度", fontSize = 14.sp) { brightness(1000f) }
            Control("瞄准主角", enabled = lead != null, fontSize = 14.sp) {
                lead?.let { store.aimLightAt(prop.id, it.position + V3(y = 1.25f)) }
            }
            Control("冷/暖切换", fontSize = 14.sp) {
                store.edit(prop.id) { item ->
                    item.copy(lamp = item.lamp?.let {
                        it.copy(gel = if (it.kelvin < Gel.WHITE.kelvin) Gel.COOL else Gel.WARM, temperature = null)
                    })
                }
            }
        } else {
            if (pose != null) {
                Control("换姿", fontSize = 14.sp) {
                    val poses = Asset.entries.filter { it.family == Family.ACTOR }
                    store.changeActorPose(prop.id, poses[(poses.indexOf(pose) + 1) % poses.size])
                }
            }
            Control("↺ −15°", fontSize = 14.sp) { store.rotateYawBy(prop.id, -15f) }
            Control("↻ +15°", fontSize = 14.sp) { store.rotateYawBy(prop.id, 15f) }
            if (pose != null) {
                Control("左移", fontSize = 14.sp) { store.dragProp(prop.id, V3(x = -.2f)) }
                Control("右移", fontSize = 14.sp) { store.dragProp(prop.id, V3(x = .2f)) }
            } else {
                Control("缩小", fontSize = 14.sp) { store.scaleBy(prop.id, 1f / 1.1f) }
                Control("放大", fontSize = 14.sp) { store.scaleBy(prop.id, 1.1f) }
            }
        }
        Control("完成", fontSize = 14.sp) { store.select(-1) }
    }
}

private suspend fun directStudioVoice(instruction: String, baseline: SetState): String {
    val store = LensStageStore
    val config = store.config
    val intent = SceneEdit.intent(instruction, baseline.props, baseline.selected)
    val plan = if (intent == SceneIntent.AskOnline) {
        if (config.forLlm().key.isBlank()) return "此项微调需要在线模型"
        SceneBlueprintClient().planPatch(config, instruction, baseline.style, baseline.props)
    } else intent
    val patch = (resolveSceneCommand(plan, allowReplacement = false) as? SceneIntent.Patch)?.value
        ?: return "请说出要微调的灯光、演员或道具"
    if (baseline.hasScene && baseline.props.none { it.lamp == null && it.id !in patch.removals } &&
        patch.additions.none { it.lamp == null }) return "请至少保留一件布景"
    val refinement = patch.refineHero?.let { request ->
        val hero = sceneHero(baseline.props)
        val mesh = hero?.model as? Model.CodeMesh ?: return "当前片场缺少可改模主体"
        val result = CodeCadClient().refine(config, mesh.title, mesh.code, request)
        if (result.model == mesh) return result.source
        hero.id to result.model
    }
    val current = store.state.value
    if (current.space != com.lensstage.app.state.Space.STUDIO || current.progress != 1f)
        return "已结束现场调度"
    return if (store.applyScenePatch(baseline, patch, refinement)) patch.summary else "片场已更新，请重试微调"
}

@Composable
internal fun StudioBar(studioReady: Boolean, onReturn: () -> Unit) {
    val store = LensStageStore
    val snapshot = store.state.collectAsState()
    val controls by remember {
        derivedStateOf {
            val s = snapshot.value
            StudioControls(s.focal, s.aspectScope, s.recording, s.viewfinderVisible, s.style, s.shot,
                s.followHeadPose, s.followControllerPose)
        }
    }
    val subject by remember { derivedStateOf { snapshot.value.subject } }
    val lead by remember { derivedStateOf {
        snapshot.value.props.firstOrNull { it.actorAsset != null && it.actorName == "主角 A" }
            ?: snapshot.value.props.firstOrNull { it.actorAsset != null }
    } }
    val duration by remember { derivedStateOf { snapshot.value.motionDurationSec } }
    val blockingStart by remember { derivedStateOf { snapshot.value.pendingStartKeyframe } }
    val roll by remember { derivedStateOf { snapshot.value.camera.roll } }
    val ctx = LocalContext.current.applicationContext
    val haptic = LocalHandControllerHaptic.current
    val scope = rememberCoroutineScope()
    var ready by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var more by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    var voiceBusy by remember { mutableStateOf(false) }
    var preset by remember { mutableStateOf<CameraPreset?>(null) }
    val voice = rememberVoiceInputController { spoken ->
        if (!studioReady || voiceBusy) return@rememberVoiceInputController
        voiceBusy = true
        val baseline = store.state.value
        scope.launch {
            try {
                notice = directStudioVoice(spoken, baseline)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                notice = "语音调度失败 · ${e.message ?: "请重试"}"
            } finally {
                voiceBusy = false
            }
        }
    }
    val voiceState by voice.state.collectAsState()
    val flash by remember { derivedStateOf { snapshot.value.flashSeq } }
    var flashRim by remember { mutableStateOf(false) }

    LaunchedEffect(studioReady) {
        ready = false
        if (!studioReady) return@LaunchedEffect
        withFrameNanos { }
        try {
            com.lensstage.app.render.Shutter.prepare(ctx, store.state.value)
            ready = true
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.e("LensStageGuide", "Prepare failed", e)
            notice = "快门初始化失败"
        }
    }
    LaunchedEffect(flash) {
        if (flash == 0L) return@LaunchedEffect
        flashRim = true
        delay(140)
        flashRim = false
    }
    LaunchedEffect(notice) {
        if (notice.isNotBlank()) {
            delay(2100)
            notice = ""
        }
    }

    Column(
        Modifier.width(990.dp).glassPanel(18.dp, if (flashRim) Color.White else GlassBorder)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        if (studioReady) subject?.let { StudioSubjectHud(it, lead) }
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                Modifier.clip(RoundedCornerShape(10.dp)).background(Color(0xCC08080A))
                    .border(1.dp, GlassTileBorder, RoundedCornerShape(10.dp)).padding(3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                for (mm in cinemaFocals) {
                    Control("$mm", chosen = controls.focal == mm,
                        enabled = studioReady && !controls.recording && blockingStart == null,
                        fontSize = 16.sp, horizontalPadding = 8.dp) { store.lens(mm) }
                }
                Text("mm", color = GlassMuted, fontSize = 13.sp, modifier = Modifier.padding(end = 5.dp))
            }
            Control(if (controls.scope) "2.39:1" else "16:9", chosen = controls.scope,
                enabled = studioReady && !controls.recording && blockingStart == null, fontSize = 15.sp) { store.toggleAspectScope() }
            if (studioReady) {
                Control("跟头寻景", chosen = controls.followHead, fontSize = 15.sp, horizontalPadding = 8.dp) {
                    store.toggleFollowHeadPose()
                }
                Control("机位: ${preset?.label ?: "预设"}", enabled = !controls.recording,
                    fontSize = 15.sp, horizontalPadding = 8.dp) {
                    val next = CameraPreset.entries[((preset?.ordinal ?: -1) + 1) % CameraPreset.entries.size]
                    store.cameraPreset(next)
                    preset = next
                }
                Control("🎙 调度", enabled = !voiceBusy, chosen = voiceState.status == VoiceStatus.LISTENING,
                    fontSize = 15.sp, horizontalPadding = 8.dp) {
                    notice = ""
                    voice.toggle()
                }
            }

            Spacer(Modifier.weight(1f))
            Control("拍剧照", enabled = studioReady && ready && !busy && !controls.recording,
                fontSize = 19.sp, minHeight = 48.dp, horizontalPadding = 18.dp,
                hapticType = HapticStrong, accentFill = GlassCrimson, accentText = Paper) {
                val pressed = android.os.SystemClock.elapsedRealtimeNanos()
                store.finishConstruction()
                store.finishSceneAdjustment()
                busy = true
                com.lensstage.app.state.FilmProduction.expose(ctx, store.state.value, pressed) { result ->
                    notice = if (result.endsWith(" ms")) "白模已拍摄 · 剧照生成中" else result
                    busy = false
                }
            }
            StudioRecordControl(
                active = controls.recording,
                enabled = studioReady && ready && !busy && blockingStart == null,
                onRecord = { MotionRecorder.start(ctx) { result ->
                    if (!store.state.value.recording) notice = result
                } },
                onStop = { MotionRecorder.stop() }
            )

            Spacer(Modifier.weight(1f))
            Control(if (more) "收起" else "更多", chosen = more, fontSize = 15.sp) { more = !more }
            Control("返回沙盘", enabled = studioReady, fontSize = 16.sp, hapticType = HapticStrong, onClick = onReturn)
        }
        if (more) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Control("取景框", chosen = controls.finder, fontSize = 15.sp) { store.toggleViewfinder() }
                Shot.entries.forEach { shot ->
                    Control(shot.label, chosen = controls.shot == shot, fontSize = 15.sp) { store.startShot(shot) }
                }
                Control("${controls.style.label} ↻", fontSize = 15.sp) {
                    store.style(Style.entries[(controls.style.ordinal + 1) % Style.entries.size])
                }
                Control("复位", fontSize = 15.sp) { store.resetCamera() }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                CameraPreset.entries.forEach { option ->
                    Control(option.label, chosen = preset == option, fontSize = 14.sp, enabled = studioReady && !controls.recording) {
                        store.cameraPreset(option)
                        preset = option
                    }
                }
                Control("右手柄寻景", chosen = controls.followController, enabled = studioReady, fontSize = 14.sp) {
                    store.toggleFollowControllerPose()
                }
                Text("荷兰角", color = Mint, fontSize = 14.sp, modifier = Modifier.align(Alignment.CenterVertically))
                for (angle in listOf(-15, 0, 15)) {
                    Control(if (angle > 0) "+$angle°" else "$angle°", chosen = roll == angle.toFloat(),
                        enabled = studioReady, fontSize = 14.sp) { store.setCameraRoll(angle.toFloat()) }
                }
            }
        }
        if (studioReady && (more || blockingStart != null)) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("A→B 走位", color = Mint, fontSize = 15.sp)
                for (seconds in listOf(3, 5)) {
                    Control("${seconds}s", chosen = duration == seconds, enabled = !busy && !controls.recording,
                        fontSize = 14.sp) { store.setMotionDuration(seconds) }
                }
                Control(if (blockingStart == null) "设起幅 (A)" else "拍落幅 (B)",
                    enabled = ready && !busy && !controls.recording, fontSize = 15.sp) {
                    val captureStart = blockingStart == null
                    busy = true
                    scope.launch {
                        try {
                            if (captureStart) notice = MotionRecorder.stageBlockingStart(ctx)
                            else MotionRecorder.captureBlockingEnd(ctx) { notice = it }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            android.util.Log.e("LensStageMotion", "Blocking capture failed", e)
                            notice = if (captureStart) "起幅 A 拍摄失败" else "落幅 B 拍摄失败"
                        } finally {
                            busy = false
                        }
                    }
                }
                if (blockingStart != null) {
                    Control("取消 A", enabled = !busy, fontSize = 14.sp) {
                        store.clearBlockingStart()
                        notice = ""
                    }
                    Text("已设起幅 A · 移机位或调整演员后拍 B", color = Paper, fontSize = 14.sp)
                }
            }
        }
        if (more) {
            AndroidView(
                factory = { context -> CameraPad(context) { runCatching { haptic.feedback(HapticPress, HandController.Right) } } },
                modifier = Modifier.fillMaxWidth().height(40.dp).spatialHoverEffect(SpatialHoverStyle.Highlight)
            )
        }
        val status = if (voiceBusy) "正在调度…" else notice.ifBlank {
            voiceState.message.takeUnless { voiceState.status == VoiceStatus.IDLE }.orEmpty()
        }
        if (status.isNotBlank()) {
            Text(status, color = Paper, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.align(Alignment.CenterHorizontally))
        }
    }
}

@Composable
private fun StudioRecordControl(active: Boolean, enabled: Boolean, onRecord: () -> Unit, onStop: () -> Unit) {
    val latestActive by rememberUpdatedState(active)
    val latestEnabled by rememberUpdatedState(enabled)
    val latestRecord by rememberUpdatedState(onRecord)
    val latestStop by rememberUpdatedState(onStop)
    val haptic = LocalHandControllerHaptic.current
    Box(
        Modifier.height(48.dp).clip(RoundedCornerShape(12.dp))
            .alpha(if (enabled || active) 1f else .42f).background(Tile)
            .border(1.dp, if (active) GlassCrimson else GlassTileBorder, RoundedCornerShape(12.dp))
            .spatialHoverEffect(SpatialHoverStyle.Highlight, enabled = enabled || active)
            .semantics {
                if (enabled || active) onClick(label = if (active) "结束录制" else "录运镜") {
                    if (latestActive) latestStop() else if (latestEnabled) latestRecord()
                    true
                }
            }
            .pointerInput(haptic) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (!latestActive && !latestEnabled) return@awaitEachGesture
                    down.consume()
                    runCatching { haptic.feedback(HapticStrong, HandController.Right) }
                    val stopping = latestActive
                    if (!stopping) latestRecord()
                    val up = waitForUpOrCancellation()
                    up?.consume()
                    if (stopping || (up != null && up.uptimeMillis - down.uptimeMillis >= 450L)) latestStop()
                }
            }
            .padding(horizontal = 14.dp), contentAlignment = Alignment.Center
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).background(GlassCrimson, CircleShape))
            Text(if (active) "结束录制" else "录运镜", color = Paper, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}
