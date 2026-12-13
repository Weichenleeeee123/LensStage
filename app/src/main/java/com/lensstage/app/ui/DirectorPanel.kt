package com.lensstage.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.ui.semantics.contentDescription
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
import com.lensstage.app.TABLE_ID
import com.lensstage.app.boardId
import com.lensstage.app.ai.loadSteps
import com.lensstage.app.ai.SceneBlueprintClient
import com.lensstage.app.ai.CodeCadClient
import com.lensstage.app.ai.presetBooth
import com.lensstage.app.ai.presetNeonSign
import com.lensstage.app.ai.presetRailing
import com.lensstage.app.domain.*
import com.lensstage.app.platform.rememberVoiceInputController
import com.lensstage.app.platform.StudioKeys
import androidx.compose.ui.input.pointer.pointerInput
import com.lensstage.app.domain.FramingMode
import com.lensstage.app.state.LensStageStore
import com.lensstage.app.state.MotionRecorder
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs

private val Ink = GlassInk
private val Tile = GlassTile
private val Mint = GlassMint
private val Paper = GlassPaper

internal enum class ControlTier { PRIMARY, SECONDARY, GHOST, DANGER }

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
    tier: ControlTier = ControlTier.SECONDARY,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(12.dp)
    val interactionSource = remember { MutableInteractionSource() }
    val fillColor = accentFill ?: when (tier) {
        ControlTier.PRIMARY -> Mint
        ControlTier.SECONDARY -> if (chosen) Color(0xFF2C2C34) else Tile
        ControlTier.GHOST -> if (chosen) Color(0x28FFFFFF) else Color.Transparent
        ControlTier.DANGER -> if (chosen) GlassCrimson else Color(0x38E53935)
    }
    val textColor = accentText ?: if (tier == ControlTier.PRIMARY && accentFill == null) Ink else Paper
    val borderColor = when (tier) {
        ControlTier.PRIMARY -> fillColor
        ControlTier.SECONDARY -> if (chosen) Mint else GlassTileBorder
        ControlTier.GHOST, ControlTier.DANGER -> Color.Transparent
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
            fontWeight = if (tier == ControlTier.PRIMARY || chosen || accentFill != null) FontWeight.SemiBold else FontWeight.Normal,
            style = MonoNumStyle,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
internal fun DropIn(enabled: Boolean = true) {
    val preview by LensStageStore.tablePreview.collectAsState()
    val showingPreview = preview?.appliesTo(LensStageStore.state.value) == true
    val nav = LocalSpatialNavigator.current
    val scope = rememberCoroutineScope()
    var opening by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    Control(
        text = if (error && enabled) "重试进片场" else "进片场",
        chosen = enabled,
        enabled = enabled && !opening && !showingPreview,
        fontSize = 17.sp,
        horizontalPadding = 16.dp,
        minHeight = 46.dp,
        hapticType = HapticStrong,
        tier = ControlTier.PRIMARY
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

private enum class DeskTab(val label: String) { AI("造景与画面"), STAGE("微调片场") }

@Composable
fun DirectorPanel() {
    val store = LensStageStore
    val state by store.state.collectAsState()
    val navigator = LocalSpatialNavigator.current
    var tab by rememberSaveable { mutableStateOf(DeskTab.AI) }
    var advanced by rememberSaveable { mutableStateOf(false) }
    var settingsOpen by rememberSaveable { mutableStateOf(false) }
    var projectsOpen by rememberSaveable { mutableStateOf(false) }
    var consumedSettings by rememberSaveable { mutableLongStateOf(0L) }
    LaunchedEffect(state.openSettingsSeq) {
        if (state.openSettingsSeq > consumedSettings) {
            consumedSettings = state.openSettingsSeq
            advanced = true
            settingsOpen = true
            projectsOpen = false
        }
    }
    Column(
        Modifier.fillMaxSize().glassPanel(22.dp).padding(horizontal = 20.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("造景台", color = Paper, fontWeight = FontWeight.Bold, fontSize = 26.sp)
            Spacer(Modifier.weight(1f))
            Control("面板归位", enabled = store.tablePreview.collectAsState().value == null,
                tier = ControlTier.GHOST, fontSize = 15.sp) {
                navigator.restoreWindowContainer(TABLE_ID)
                store.recenterTable()
            }
            if (state.board.isNotEmpty() || state.archivedShots.isNotEmpty()) {
                Control("审片", tier = ControlTier.GHOST) {
                    if (!navigator.restoreWindowContainer(boardId(0), tag = "wall")) {
                        navigator.openWindowContainer(boardId(0), tag = "wall")
                    }
                }
            }
            DropIn(enabled = state.hasScene)
            Control(if (advanced) "高级 ▴" else "高级 ▾", chosen = advanced, tier = ControlTier.GHOST) {
                advanced = !advanced
                if (!advanced) {
                    tab = DeskTab.AI
                    projectsOpen = false
                    settingsOpen = false
                }
            }
        }
        if (advanced) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            val name = state.projects.firstOrNull { it.projectId == state.currentProjectId }?.name
                ?: state.script.lineSequence().firstOrNull()?.trim().orEmpty().ifBlank { "手搭片场" }
            val shortName = if (name.length > 14) name.take(13) + "…" else name
            Control(
                if (state.hasScene) "$shortName · ${state.props.size}件 ▾" else "未建景 · 场次 ▾",
                chosen = projectsOpen, fontSize = 15.sp, modifier = Modifier.weight(1f)
            ) {
                projectsOpen = !projectsOpen
                settingsOpen = false
            }
            Control("↶", enabled = state.canUndo && !projectsOpen, tier = ControlTier.GHOST) { store.undo() }
            Control("↷", enabled = state.canRedo && !projectsOpen, tier = ControlTier.GHOST) { store.redo() }
            Control("设置", chosen = settingsOpen, tier = ControlTier.GHOST) {
                settingsOpen = !settingsOpen
                projectsOpen = false
            }
        }

        if (advanced && !settingsOpen && !projectsOpen) {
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

        AiDirectorPanel(visible = !settingsOpen && !projectsOpen && tab == DeskTab.AI, advanced = advanced)
        if (projectsOpen) {
            ProjectPanel(state) { projectsOpen = false }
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
    fun openBoard(history: Boolean) {
        if (history) store.requestOpenHistory()
        scope.launch {
            val id = boardId(0)
            if (!navigator.restoreWindowContainer(id, tag = "wall")) navigator.openWindowContainer(id, tag = "wall")
            close()
        }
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
                Control("保存当前场次", tier = ControlTier.PRIMARY, enabled = !busy, fontSize = 16.sp) {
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
                    Control(if (removing) "确认移除" else "移除", enabled = !busy, fontSize = 14.sp, chosen = removing, tier = ControlTier.DANGER) {
                        if (removing) runProjectAction("场次已从列表移除，文件保留") { store.deleteProject(context, id) }
                        else confirmation = "trash:$id"
                    }
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().glassCard().padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("分镜入口", color = Paper, fontSize = 17.sp, modifier = Modifier.weight(1f))
            Control("打开分镜台", enabled = state.board.isNotEmpty() && !busy, fontSize = 16.sp) { openBoard(false) }
            Control("历史分镜 (${state.archivedShots.size})", enabled = state.archivedShots.isNotEmpty() && !busy,
                fontSize = 16.sp, tier = ControlTier.GHOST) { openBoard(true) }
        }
    }
}

private enum class Catalog(val label: String, val family: Family? = null) {
    ACTORS("人物", Family.ACTOR), SETS("建筑", Family.SET), LIGHTS("灯光", Family.LIGHT), CUSTOM("AI 定制")
}

@Composable
private fun StageTuning(state: SetState) {
    val store = LensStageStore
    val assets = LocalContext.current.assets
    var catalog by rememberSaveable { mutableStateOf(Catalog.ACTORS) }
    val selectedId = state.subject?.id
    var catalogOpen by remember(selectedId, state.sceneRevision) { mutableStateOf(selectedId == null) }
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
                Control(if (catalogOpen) "＋ 添加道具 / AI 定制 ▴" else "＋ 添加道具 / AI 定制 ▾",
                    chosen = catalogOpen, fontSize = 16.sp, modifier = Modifier.weight(1f), tier = ControlTier.GHOST) {
                    catalogOpen = !catalogOpen
                }
                Control("取景小窗", chosen = state.mrPipVisible, enabled = state.hasScene, fontSize = 15.sp,
                    tier = ControlTier.GHOST) { store.toggleMrPip() }
                Control("演员朝向", chosen = state.axisGuideVisible, fontSize = 15.sp, tier = ControlTier.GHOST) {
                    store.toggleAxisGuide()
                }
                Control(if (clearArmed) "确认清空?" else "清空", enabled = state.props.isNotEmpty(), fontSize = 15.sp,
                    chosen = clearArmed, tier = ControlTier.DANGER) {
                    if (clearArmed) {
                        clearArmed = false
                        store.clearSet()
                    } else clearArmed = true
                }
            }
            val targets = state.props.filter { it.buildRole != BuildRole.SHELL }
            if (targets.isNotEmpty()) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Control("全部物件", chosen = state.activePick == TablePick.ALL, fontSize = 15.sp) {
                        store.setTablePick(TablePick.ALL)
                    }
                    Control("只选人和灯", chosen = state.activePick == TablePick.CAST, fontSize = 15.sp,
                        enabled = targets.any { it.actorAsset != null || it.lamp != null }) {
                        store.setTablePick(TablePick.CAST)
                    }
                    Control("只抓选中", chosen = state.activePick == TablePick.SELECTED, fontSize = 15.sp,
                        enabled = targets.any { it.id == state.selected }) { store.setTablePick(TablePick.SELECTED) }
                    Control("精细拖动 ¼", chosen = state.fineDrag, fontSize = 15.sp) { store.toggleFineDrag() }
                }
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    targets.sortedBy { if (it.actorAsset != null) 0 else if (it.lamp != null) 1 else 2 }.forEach { item ->
                        Control("${item.label.take(12)} #${item.id}", chosen = item.id == state.selected, fontSize = 15.sp) {
                            store.select(item.id)
                            if (state.activePick == TablePick.CAST && !item.canPick(TablePick.CAST, state.selected))
                                store.setTablePick(TablePick.SELECTED)
                        }
                    }
                }
            }
            if (catalogOpen) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Catalog.entries.forEach { item ->
                        Control(item.label, chosen = item == catalog, fontSize = 16.sp, modifier = Modifier.weight(1f),
                            tier = ControlTier.GHOST) { catalog = item }
                    }
                }
                Asset.entries.filter { it.family == catalog.family }.chunked(4).forEach { group ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        group.forEach { asset ->
                            Control("＋ ${asset.label}", fontSize = 15.sp, modifier = Modifier.weight(1f)) { store.add(asset) }
                        }
                        repeat(4 - group.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
                if (catalog == Catalog.LIGHTS) {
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
                if (catalog == Catalog.SETS) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Control("＋ 阶梯台", fontSize = 15.sp, modifier = Modifier.weight(1f)) { store.add(loadSteps(assets)) }
                        Control("＋ 霓虹牌", fontSize = 15.sp, modifier = Modifier.weight(1f)) { store.add(presetNeonSign()) }
                        Control("＋ 护栏", fontSize = 15.sp, modifier = Modifier.weight(1f)) { store.add(presetRailing()) }
                        Control("＋ 卡座", fontSize = 15.sp, modifier = Modifier.weight(1f)) { store.add(presetBooth()) }
                    }
                }
                CodeCadPropSection(visible = catalog == Catalog.CUSTOM)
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
                        val items = state.props.filter { it.buildRole != BuildRole.SHELL }
                        if (items.isEmpty()) return
                        val index = items.indexOfFirst { it.id == prop.id }
                        store.select(items[Math.floorMod(index + step, items.size)].id)
                    }
                    Control("‹", enabled = state.props.size > 1) { selectRelative(-1) }
                    Text(prop.label, modifier = Modifier.weight(1f), fontWeight = FontWeight.Bold, fontSize = 19.sp, color = Mint,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Control("›", enabled = state.props.size > 1) { selectRelative(1) }
                    Control("删除", fontSize = 15.sp, tier = ControlTier.DANGER) {
                        store.deleteSelected()
                    }
                }
                key(prop.id) {
                    if (prop.buildRole != BuildRole.SHELL) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            val stride = if (state.fineDrag) .01f else .05f
                            Text(if (state.fineDrag) "微移 1 cm" else "微移 5 cm", color = GlassMuted, fontSize = 15.sp)
                            for ((label, delta) in listOf("左" to V3(x=-stride), "右" to V3(x=stride),
                                "前" to V3(z=-stride), "后" to V3(z=stride))) {
                                Control(label, fontSize = 15.sp, modifier = Modifier.weight(1f)) {
                                    store.dragProp(prop.id, delta)
                                }
                            }
                        }
                    }
                    prop.actorAsset?.let { ActorControls(prop, it) }
                    PropSliders(prop, state.props)
                }
            }
        }
    }
}

@Composable
private fun ActorControls(prop: Prop, activePose: Asset) {
    val store = LensStageStore
    var actorGesture by remember(prop.id) { mutableStateOf<Any?>(null) }
    var name by remember(prop.id) { mutableStateOf(prop.actorName.orEmpty()) }
    fun commitName() {
        store.commitGestureUndo(actorGesture)
        actorGesture = null
    }
    DisposableEffect(prop.id) { onDispose { commitName() } }
    LaunchedEffect(prop.actorName) {
        if (!store.isGestureUndoActive(actorGesture)) name = prop.actorName.orEmpty()
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.Bottom) {
        for (tag in listOf("主角 A", "对手 B", "路人", "清除")) {
            val clearing = tag == "清除"
            Control(tag, chosen = prop.actorName == tag, enabled = !clearing || name.isNotEmpty(),
                fontSize = 15.sp, tier = ControlTier.GHOST) {
                commitName()
                name = if (clearing) "" else tag
                store.renameActor(prop.id, name)
            }
        }
        Box(Modifier.weight(1f)) {
            SpatialField("角色名", name) {
                if (!store.isGestureUndoActive(actorGesture)) actorGesture = store.beginGestureUndo()
                name = it
                store.renameActor(prop.id, it, actorGesture)
            }
        }
    }
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("原地换姿", color = GlassMuted, fontSize = 15.sp)
        Asset.entries.filter { it.family == Family.ACTOR }.forEach { pose ->
            Control(pose.label, chosen = pose == activePose, fontSize = 15.sp) {
                commitName()
                name = prop.actorName.orEmpty()
                store.changeActorPose(prop.id, pose)
            }
        }
    }
}

@Composable
private fun PropSliders(prop: Prop, props: List<Prop>) {
    val store = LensStageStore
    val lamp = prop.lamp
    if (lamp != null) {
        var positionOpen by remember(prop.id) { mutableStateOf(false) }
        val lead = primaryActorLightTarget(props)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Control("瞄准主角", enabled = lead != null, fontSize = 15.sp) {
                lead?.let { store.aimLightAt(prop.id, it) }
            }
            Control("瞄准中心", fontSize = 15.sp) {
                store.aimLightAt(prop.id, lightingSubjectCenter(store.state.value.props))
            }
            for ((label, gel) in listOf("暖" to Gel.WARM, "白" to Gel.WHITE, "冷" to Gel.COOL)) {
                Control(label, chosen = lamp.kelvin == gel.kelvin, fontSize = 15.sp, tier = ControlTier.GHOST) {
                    store.edit(prop.id) { it.copy(lamp = it.lamp?.copy(gel = gel, temperature = null)) }
                }
            }
        }
        SpatialSlider("亮度", "${lamp.intensity.toInt()} lm", lamp.intensity, 0f, 25000f, 250f) { next, gesture ->
            store.edit(prop.id, gesture) { it.copy(lamp = it.lamp?.copy(intensity = SliderMath.clampIntensity(next))) }
        }
        SpatialSlider("色温", "${lamp.kelvin} K", lamp.kelvin.toFloat(),
            Gel.WARM.kelvin.toFloat(), Gel.COOL.kelvin.toFloat(), 100f) { next, gesture ->
            store.edit(prop.id, gesture) { it.copy(lamp = it.lamp?.copy(temperature = next.toInt())) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Control(if (positionOpen) "灯位与角度 ▴" else "灯位与角度 ▾", chosen = positionOpen,
                fontSize = 15.sp, tier = ControlTier.GHOST) { positionOpen = !positionOpen }
            Text("光束", color = GlassMuted, fontSize = 15.sp)
            for ((label, beam) in listOf("柔" to LampBeam.SOFT, "标" to LampBeam.STANDARD, "硬" to LampBeam.HARD)) {
                Control(label, chosen = lamp.beam == beam, fontSize = 15.sp, tier = ControlTier.GHOST) {
                    store.edit(prop.id) { it.copy(lamp = it.lamp?.copy(beam = beam)) }
                }
            }
        }
        if (positionOpen) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SpatialSlider("俯仰", "${prop.rotation.x.toInt()}°", prop.rotation.x, -80f, 0f, 1f, modifier = Modifier.weight(1f), compact = true) { next, gesture ->
                    store.edit(prop.id, gesture) { it.copy(rotation = it.rotation.copy(x = SliderMath.clampPitch(next))) }
                }
                val yaw = SliderMath.normalizeYaw(prop.rotation.y)
                SpatialSlider("方向", "${yaw.toInt()}°", yaw, -180f, 180f, 1f, modifier = Modifier.weight(1f), compact = true) { next, gesture ->
                    store.edit(prop.id, gesture) { it.copy(rotation = it.rotation.copy(y = next)) }
                }
                SpatialSlider("高度", String.format(Locale.ROOT, "%.2f m", prop.position.y), prop.position.y, 1.8f, 6f, .05f,
                    modifier = Modifier.weight(1f), compact = true) { next, gesture ->
                    store.edit(prop.id, gesture) { it.copy(position = it.position.copy(y = next.coerceIn(1.8f, 6f))) }
                }
            }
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
private fun FramingRow(mode: FramingMode, editable: Boolean, hint: String?) {
    val axisWarning by LensStageStore.studioAxisWarning.collectAsState()
    // Keep the shutter row still when changing cameras or crossing the axis.
    Row(
        Modifier.fillMaxWidth().height(44.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically
    ) {
        StatusPill(if (mode == FramingMode.LOCKED) "定格 · 镜头不跟随" else mode.framingLabel,
            accent = if (mode == FramingMode.LOCKED) GlassAmber else GlassMint, fontSize = 17.sp)
        if (mode == FramingMode.LOCKED) {
            Control("恢复跟身", enabled = editable, fontSize = 17.sp, horizontalPadding = 9.dp) {
                LensStageStore.followBody()
            }
        }
        if (axisWarning) StatusPill("越轴 · 演员另一侧", accent = GlassAmber, fontSize = 16.sp)
        if (hint != null) {
            Text(hint, color = Paper, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false))
        }
    }
}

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
            val roll = LensStageStore.liveCamera(snapshot.value).roll
            if (abs(roll) >= 1f) String.format(Locale.ROOT, "  ·  R %+.0f°", roll) else ""
        }
    }
    Row(
        Modifier.width(615.dp).height(35.dp).glassPanel(8.dp).padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("${focal} mm  ·  ${if (scope) "2.39:1" else "16:9"}$rollLabel", color = Paper, fontSize = 15.sp, style = MonoNumStyle)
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
    val framingMode: FramingMode,
    val canUndo: Boolean, val developerCodeMode: Boolean, val autoRenderStill: Boolean, val shotCount: Int,
)

@Composable
private fun StudioSubjectHud(prop: Prop, lead: Prop?, status: String) {
    val store = LensStageStore
    val pose = prop.actorAsset
    val lamp = prop.lamp
    Row(
        Modifier.fillMaxWidth().glassCard().padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(prop.label, color = Paper, fontSize = 14.sp, maxLines = 1,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 130.dp))
        if (lamp != null) {
            fun brightness(delta: Float) = store.edit(prop.id) { item ->
                item.copy(lamp = item.lamp?.let { it.copy(intensity = SliderMath.clampIntensity(it.intensity + delta)) })
            }
            Control("−亮", fontSize = 14.sp, tier = ControlTier.GHOST) { brightness(-1000f) }
            Control("+亮", fontSize = 14.sp, tier = ControlTier.GHOST) { brightness(1000f) }
            Control("瞄准", enabled = lead != null, fontSize = 14.sp, tier = ControlTier.GHOST) {
                lead?.let { store.aimLightAt(prop.id, it.position + V3(y = 1.25f)) }
            }
            Control("冷暖", fontSize = 14.sp, tier = ControlTier.GHOST) {
                store.edit(prop.id) { item ->
                    item.copy(lamp = item.lamp?.let {
                        it.copy(gel = if (it.kelvin < Gel.WHITE.kelvin) Gel.COOL else Gel.WARM, temperature = null)
                    })
                }
            }
        } else {
            if (pose != null) {
                Control("换姿", fontSize = 14.sp, tier = ControlTier.GHOST) {
                    val poses = Asset.entries.filter { it.family == Family.ACTOR }
                    store.changeActorPose(prop.id, poses[(poses.indexOf(pose) + 1) % poses.size])
                }
            }
            Control("↺", fontSize = 14.sp, tier = ControlTier.GHOST, modifier = Modifier.semantics { contentDescription = "逆时针旋转 15 度" }) { store.rotateYawBy(prop.id, -15f) }
            Control("↻", fontSize = 14.sp, tier = ControlTier.GHOST, modifier = Modifier.semantics { contentDescription = "顺时针旋转 15 度" }) { store.rotateYawBy(prop.id, 15f) }
            if (pose != null) {
                Control("←", fontSize = 14.sp, tier = ControlTier.GHOST, modifier = Modifier.semantics { contentDescription = "左移" }) { store.dragProp(prop.id, V3(x = -.2f)) }
                Control("→", fontSize = 14.sp, tier = ControlTier.GHOST, modifier = Modifier.semantics { contentDescription = "右移" }) { store.dragProp(prop.id, V3(x = .2f)) }
            } else {
                Control("−", fontSize = 14.sp, tier = ControlTier.GHOST, modifier = Modifier.semantics { contentDescription = "缩小" }) { store.scaleBy(prop.id, 1f / 1.1f) }
                Control("+", fontSize = 14.sp, tier = ControlTier.GHOST, modifier = Modifier.semantics { contentDescription = "放大" }) { store.scaleBy(prop.id, 1.1f) }
            }
        }
        Control("✕", fontSize = 14.sp, tier = ControlTier.GHOST, modifier = Modifier.semantics { contentDescription = "取消选中" }) { store.select(-1) }
        if (status.isNotBlank()) {
            Text(status, color = GlassMuted, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

private var studioOnboardingShown = false

private suspend fun directStudioVoice(instruction: String, baseline: SetState): String {
    val store = LensStageStore
    val config = store.config
    val intent = SceneEdit.intent(instruction, baseline.props, baseline.selected)
    val plan = if (intent == SceneIntent.AskOnline) {
        if (!config.llmReady) return "此项微调需要在线模型"
        SceneBlueprintClient().planPatch(config, instruction, baseline.style, baseline.props)
    } else intent
    val patch = (resolveSceneCommand(plan, allowReplacement = false) as? SceneIntent.Patch)?.value
        ?: return "请说出要微调的灯光、演员或道具"
    if (baseline.hasScene && baseline.props.none { it.lamp == null && it.id !in patch.removals } &&
        patch.additions.none { it.lamp == null }) return "请至少保留一件布景"
    val refinement = patch.refineHero?.let { request ->
        val hero = patch.refinementTarget(baseline.props)
        val mesh = hero?.model as? Model.CodeMesh ?: return "当前片场缺少可改模主体"
        val result = CodeCadClient().refine(config, mesh.title, mesh.code, request)
        if (result.model == mesh) return result.unchangedNotice()
        hero.id to result.model
    }
    val current = store.state.value
    if (current.space != com.lensstage.app.state.Space.STUDIO || current.progress != 1f)
        return "已结束现场调度"
    return if (store.applyScenePatch(baseline, patch, refinement)) patch.summary else "片场已更新，请重试微调"
}

@Composable
internal fun StudioBar(studioReady: Boolean, revealVisible: Boolean, onReturn: (review: Boolean) -> Unit) {
    val store = LensStageStore
    val snapshot = store.state.collectAsState()
    val controls by remember {
        derivedStateOf {
            val s = snapshot.value
            StudioControls(s.focal, s.aspectScope, s.recording, s.viewfinderVisible, s.style, s.shot,
                s.framingMode, s.canUndo, s.developerCodeMode, s.autoRenderStill, s.board.size)
        }
    }
    val subject by remember { derivedStateOf { snapshot.value.subject } }
    val lead by remember { derivedStateOf {
        snapshot.value.props.firstOrNull { it.actorAsset != null && it.actorName == "主角 A" }
            ?: snapshot.value.props.firstOrNull { it.actorAsset != null }
    } }
    val duration by remember { derivedStateOf { snapshot.value.motionDurationSec } }
    val blockingStart by remember { derivedStateOf { snapshot.value.pendingStartKeyframe } }
    val ctx = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var ready by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var lastCapture by remember { mutableLongStateOf(0L) }
    var more by remember { mutableStateOf(false) }
    var walkPad by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    var voiceBusy by remember { mutableStateOf(false) }
    val voice = rememberVoiceInputController { spoken ->
        if (!studioReady || voiceBusy) return@rememberVoiceInputController
        voiceBusy = true
        val baseline = store.commitStudioFraming()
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
    var onboarding by remember { mutableStateOf(false) }
    LaunchedEffect(studioReady) {
        onboarding = studioReady && !studioOnboardingShown
        if (onboarding) studioOnboardingShown = true
    }
    val hint = if (onboarding && !revealVisible && !more && blockingStart == null && !controls.recording)
        controls.framingMode.framingHint() else null
    LaunchedEffect(hint) {
        if (hint != null) {
            delay(12_000)
            onboarding = false
        }
    }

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

    val editable = studioReady && !controls.recording
    val readyToCapture = editable && ready && !busy
    val listening = voiceState.status == VoiceStatus.LISTENING || voiceState.status == VoiceStatus.PROCESSING
    val status = if (voiceBusy) "正在调度…" else notice.ifBlank {
        voiceState.message.takeUnless { voiceState.status == VoiceStatus.IDLE }.orEmpty()
    }
    fun captureBlocking(start: Boolean) {
        busy = true
        scope.launch {
            try {
                if (start) notice = MotionRecorder.stageBlockingStart(ctx)
                else MotionRecorder.captureBlockingEnd(ctx) { notice = it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.e("LensStageMotion", "Blocking capture failed", e)
                notice = if (start) "开始画面拍摄失败" else "结束画面拍摄失败"
            } finally {
                busy = false
            }
        }
    }

    fun capture() {
        if (!readyToCapture || busy) return
        if (blockingStart != null) {
            captureBlocking(start = false)
            return
        }
        val pressed = android.os.SystemClock.elapsedRealtimeNanos()
        if (pressed - lastCapture < 300_000_000L) return
        lastCapture = pressed
        store.finishConstruction()
        store.finishSceneAdjustment()
        busy = true
        val snapshot = store.commitStudioFraming()
        com.lensstage.app.state.FilmProduction.expose(ctx, snapshot, pressed) { result ->
            notice = if (!result.endsWith(" ms")) result else ""
            busy = false
        }
    }
    val shutterAction by rememberUpdatedState { if (!revealVisible) capture() }
    LaunchedEffect(studioReady) {
        if (!studioReady) return@LaunchedEffect
        while (true) {
            withFrameNanos { }
            if (StudioKeys.consumeShutterPress()) shutterAction()
        }
    }

    Column(
        Modifier.width(if (more) 920.dp else if (walkPad) 680.dp else 590.dp).glassPanel(18.dp, if (flashRim) Color.White else GlassBorder)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        val selected = subject
        FramingRow(controls.framingMode, studioReady, hint)
        if (blockingStart != null) {
            Row(Modifier.fillMaxWidth().glassCard().padding(horizontal = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (!controls.autoRenderStill) Text("白模", color = GlassMuted, fontSize = 16.sp)
                Text("已拍开始画面，可以换位置再拍结束画面", color = GlassAmber, fontSize = 16.sp,
                    maxLines = 1, modifier = Modifier.weight(1f))
                Control("取消", enabled = !busy, fontSize = 16.sp, tier = ControlTier.GHOST) {
                    store.commitStudioFraming()
                    store.clearBlockingStart()
                    notice = ""
                }
            }
        } else if (studioReady && selected != null && more && status.isBlank()) {
            StudioSubjectHud(selected, lead, "")
        }
        if (status.isNotBlank()) {
            StatusPill(status, accent = GlassPaper, pulsing = voiceBusy || listening,
                modifier = Modifier.align(Alignment.CenterHorizontally),
                fontSize = 16.sp,
                audioLevel = voiceState.audioLevel.takeIf { voiceState.status == VoiceStatus.LISTENING })
        }

        if (walkPad && studioReady) {
            StudioWalkPad(!busy && !revealVisible)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically) {
            Control("造景", enabled = studioReady, fontSize = 17.sp, onClick = { onReturn(false) })
            Control("走位", chosen = walkPad, enabled = studioReady, fontSize = 17.sp, tier = ControlTier.GHOST) {
                walkPad = !walkPad
            }
            Control(if (blockingStart == null) "拍" else "拍结束画面", enabled = readyToCapture,
                fontSize = 24.sp, minHeight = 52.dp, horizontalPadding = 29.dp,
                hapticType = HapticStrong, accentFill = GlassCrimson, accentText = Paper, tier = ControlTier.PRIMARY,
                onClick = ::capture)
            Control("审片", enabled = studioReady && controls.shotCount > 0, fontSize = 17.sp,
                onClick = { onReturn(true) })
            Control(if (more) "高级 ▴" else "高级 ▾", chosen = more, enabled = studioReady,
                fontSize = 17.sp, tier = ControlTier.GHOST) {
                store.commitStudioFraming()
                more = !more
            }
        }
        if (more) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.glassCard(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    for (mm in cinemaFocals) {
                        Control("$mm", chosen = controls.focal == mm, enabled = editable && blockingStart == null,
                            fontSize = 16.sp, horizontalPadding = 4.dp, tier = ControlTier.GHOST,
                            modifier = Modifier.semantics { contentDescription = "$mm 毫米" }) { store.lens(mm) }
                    }
                    Control(if (controls.scope) "2.39" else "16:9", chosen = controls.scope, enabled = editable && blockingStart == null,
                        fontSize = 16.sp, horizontalPadding = 6.dp, tier = ControlTier.GHOST) { store.toggleAspectScope() }
                }
                StudioRecordControl(
                    active = controls.recording, enabled = readyToCapture && blockingStart == null, duration = duration,
                    onRecord = { MotionRecorder.start(ctx) { result ->
                        if (!store.state.value.recording) notice = result
                    } },
                    onStop = { MotionRecorder.stop() }
                )
                val voiceLabel = when (voiceState.status) {
                    VoiceStatus.LISTENING -> "停止"
                    VoiceStatus.PROCESSING -> "识别中…"
                    else -> "语音调整"
                }
                Control(voiceLabel, enabled = studioReady && !voiceBusy && voiceState.status != VoiceStatus.PROCESSING,
                    chosen = listening, fontSize = 16.sp, tier = ControlTier.GHOST) {
                    store.commitStudioFraming()
                    notice = ""
                    voice.toggle()
                }
                Control("↶", enabled = editable && controls.canUndo && blockingStart == null, tier = ControlTier.GHOST,
                    horizontalPadding = 5.dp, modifier = Modifier.semantics { contentDescription = "撤销" }) { store.undo() }
            }
            StudioDrawer(controls, editable, readyToCapture && blockingStart == null, duration,
                onStart = { captureBlocking(start = true) })
        }
    }
}

@Composable
private fun StudioDrawer(
    controls: StudioControls,
    editable: Boolean,
    readyToCapture: Boolean,
    duration: Int,
    onStart: () -> Unit
) {
    val store = LensStageStore
    val haptic = LocalHandControllerHaptic.current
    var padVisible by rememberSaveable { mutableStateOf(false) }
    var preset by remember { mutableStateOf<CameraPreset?>(null) }
    val snapshot = store.state.collectAsState()
    val roll by remember { derivedStateOf { snapshot.value.camera.roll } }
    Column(Modifier.fillMaxWidth().glassCard().padding(horizontal = 7.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(9.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                val presets = listOf(CameraPreset.WIDE to "大全景", CameraPreset.DIALOGUE to "中景",
                    CameraPreset.OVER_SHOULDER to "过肩", CameraPreset.LOW to "低机位")
                for ((option, label) in presets) {
                    Control(label, chosen = preset == option, enabled = editable, fontSize = 16.sp, horizontalPadding = 8.dp) {
                        store.cameraPreset(option)
                        preset = option
                    }
                }
            }
            Row(Modifier.glassCard(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("画面倾斜", color = GlassPaper, fontSize = 16.sp, modifier = Modifier.padding(horizontal = 8.dp))
                for (angle in listOf(-15, 0, 15)) {
                    Control(if (angle > 0) "+$angle°" else "$angle°", chosen = roll == angle.toFloat(), enabled = editable,
                        fontSize = 16.sp, horizontalPadding = 5.dp, tier = ControlTier.GHOST) { store.setCameraRoll(angle.toFloat()) }
                }
            }
            Control(if (snapshot.value.monitorRight) "移到左侧" else "移到右侧",
                fontSize = 15.sp, horizontalPadding = 7.dp, tier = ControlTier.GHOST) { store.swapMonitor() }
            Control("机位回正", enabled = editable, fontSize = 16.sp, tier = ControlTier.GHOST) {
                store.resetCamera()
                preset = null
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.glassCard(10.dp)) {
                for ((move, label) in listOf(Shot.DOLLY to "推", Shot.PAN to "摇", Shot.CRANE to "升", Shot.ORBIT to "环绕")) {
                    Control(label, chosen = controls.shot == move, enabled = editable, fontSize = 16.sp,
                        horizontalPadding = 6.dp, tier = ControlTier.GHOST) {
                        store.startShot(move)
                        preset = null
                    }
                }
            }
            Row(Modifier.glassCard(10.dp)) {
                for (seconds in listOf(3, 5)) {
                    Control("${seconds}s", chosen = duration == seconds, enabled = editable, fontSize = 16.sp,
                        horizontalPadding = 5.dp, tier = ControlTier.GHOST) { store.setMotionDuration(seconds) }
                }
            }
            Control("拍开始画面", enabled = readyToCapture, fontSize = 16.sp, horizontalPadding = 8.dp, onClick = onStart)
            Control(if (controls.autoRenderStill) "拍完生成剧照" else "拍完保留白模",
                chosen = !controls.autoRenderStill, enabled = editable, fontSize = 16.sp, horizontalPadding = 8.dp) {
                store.toggleAutoRenderStill()
            }
            Control("风格：${controls.style.label} ↻", enabled = editable, fontSize = 16.sp, horizontalPadding = 6.dp,
                tier = ControlTier.GHOST) { store.style(Style.entries[(controls.style.ordinal + 1) % Style.entries.size]) }
            Control("监视器", chosen = controls.finder, fontSize = 16.sp, horizontalPadding = 5.dp,
                tier = ControlTier.GHOST) { store.toggleViewfinder() }
            Control("键鼠", chosen = padVisible || controls.developerCodeMode, fontSize = 16.sp, horizontalPadding = 5.dp,
                tier = ControlTier.GHOST, enabled = !controls.developerCodeMode) {
                store.commitStudioFraming()
                padVisible = !padVisible
            }
        }
        if (padVisible || controls.developerCodeMode) {
            AndroidView(
                factory = { context -> CameraPad(context) { runCatching { haptic.feedback(HapticPress, HandController.Right) } } },
                modifier = Modifier.fillMaxWidth().height(44.dp).spatialHoverEffect(SpatialHoverStyle.Highlight)
            )
        }
    }
}

@Composable
private fun StudioWalkPad(enabled: Boolean) {
    Row(
        Modifier.fillMaxWidth().glassCard(12.dp).padding(horizontal = 6.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        HoldMoveControl("←左", enabled, right = -1f)
        HoldMoveControl("↑前", enabled, forward = 1f)
        HoldMoveControl("↓后", enabled, forward = -1f)
        HoldMoveControl("→右", enabled, right = 1f)
        HoldMoveControl("⤒升", enabled, up = 1f)
        HoldMoveControl("⤓降", enabled, up = -1f)
        HoldMoveControl("↺左转", enabled, turn = 1f)
        HoldMoveControl("↻右转", enabled, turn = -1f)
    }
}

@Composable
private fun HoldMoveControl(
    label: String,
    enabled: Boolean,
    right: Float = 0f,
    up: Float = 0f,
    forward: Float = 0f,
    turn: Float = 0f,
) {
    val latestEnabled by rememberUpdatedState(enabled)
    val scope = rememberCoroutineScope()
    val haptic = LocalHandControllerHaptic.current
    fun step() {
        LensStageStore.walkStudio(right * .25f, up * .20f, forward * .25f, turn * 15f, 0f)
        LensStageStore.commitStudioWalk()
    }
    Box(
        Modifier.height(40.dp).clip(RoundedCornerShape(10.dp))
            .alpha(if (enabled) 1f else .42f).background(Tile)
            .border(1.dp, GlassTileBorder, RoundedCornerShape(10.dp))
            .spatialHoverEffect(SpatialHoverStyle.Highlight, enabled = enabled)
            .semantics {
                if (latestEnabled) onClick(label = label) {
                    step()
                    true
                }
            }
            .pointerInput(enabled, right, up, forward, turn) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (!latestEnabled) return@awaitEachGesture
                    down.consume()
                    runCatching { haptic.feedback(HapticPress, HandController.Right) }
                    var repeating = false
                    val job = scope.launch {
                        delay(230L)
                        if (!latestEnabled) return@launch
                        repeating = true
                        step()
                        var prev = withFrameNanos { it }
                        while (isActive && latestEnabled) {
                            val now = withFrameNanos { it }
                            val dt = ((now - prev) * 1e-9f).coerceIn(0f, .05f)
                            prev = now
                            if (dt > 0f) {
                                LensStageStore.walkStudio(
                                    right * 1.5f * dt, up * 1.3f * dt, forward * 1.5f * dt, turn * 75f * dt, 0f
                                )
                            }
                        }
                    }
                    try {
                        val released = waitForUpOrCancellation()
                        released?.consume()
                        if (released != null && !repeating && latestEnabled) step()
                    } finally {
                        job.cancel()
                        if (repeating) LensStageStore.commitStudioWalk()
                    }
                }
            }
            .padding(horizontal = 9.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = Paper, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

@Composable
private fun StudioRecordControl(active: Boolean, enabled: Boolean, duration: Int, onRecord: () -> Unit, onStop: () -> Unit) {
    val label = if (active) "结束录制" else "录运镜 · ${duration}s"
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
                if (enabled || active) onClick(label = label) {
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
            .padding(horizontal = 9.dp), contentAlignment = Alignment.Center
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).background(GlassCrimson, CircleShape))
            Text(label, color = Paper, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
    }
}
