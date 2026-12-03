package com.lensstage.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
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
import androidx.compose.ui.viewinterop.AndroidView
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
import com.lensstage.app.STUDIO_ID
import com.lensstage.app.ai.loadSteps
import com.lensstage.app.ai.presetBooth
import com.lensstage.app.ai.presetNeonSign
import com.lensstage.app.ai.presetRailing
import com.lensstage.app.domain.*
import com.lensstage.app.state.LensStageStore
import com.pico.spatial.ui.design.Text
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
    fontSize: TextUnit = 20.sp,
    horizontalPadding: Dp = 14.dp,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(12.dp)
    Box(
        Modifier.clip(shape)
            .alpha(if (enabled) 1f else 0.42f)
            .background(if (chosen) Mint else Tile)
            .border(1.dp, if (chosen) Mint else GlassTileBorder, shape)
            .clickable(enabled = enabled, onClick = onClick)
            .heightIn(min = 44.dp)
            .padding(horizontal = horizontalPadding, vertical = 7.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text, fontSize = fontSize, color = if (chosen) Ink else Paper, maxLines = 1)
    }
}

@Composable
internal fun DropIn() {
    val nav = LocalSpatialNavigator.current
    val scope = rememberCoroutineScope()
    var opening by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    Control(if (error) "重试进入" else "Drop In  →", true) {
        if (!opening) scope.launch {
            opening = true
            try { error = nav.openStage(STUDIO_ID, style = StageStyle.Full) != OpenStageResult.Allowed }
            finally { opening = false }
        }
    }
}

@Composable
private fun Line(content: @Composable RowScope.() -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
        content = content)
}

private enum class DeskTab { ASSETS, BLUEPRINT, CODECAD }

@Composable
fun DirectorPanel() {
    val store = LensStageStore
    val state by store.state.collectAsState()
    val prop = state.subject
    val assets = LocalContext.current.assets
    val nav = LocalSpatialNavigator.current
    var family by rememberSaveable { mutableStateOf(Family.ACTOR) }
    var tab by rememberSaveable { mutableStateOf(DeskTab.ASSETS) }
    Column(Modifier.fillMaxSize().glassPanel(22.dp).verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically) {
            Text("造景台", color = Paper, fontWeight = FontWeight.Bold, fontSize = 30.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Control("资产台", tab == DeskTab.ASSETS, fontSize = 17.sp, horizontalPadding = 10.dp) { tab = DeskTab.ASSETS }
                Control("AI 布景", tab == DeskTab.BLUEPRINT, fontSize = 17.sp, horizontalPadding = 10.dp) { tab = DeskTab.BLUEPRINT }
                Control("AI 造物", tab == DeskTab.CODECAD, fontSize = 17.sp, horizontalPadding = 10.dp) { tab = DeskTab.CODECAD }
                if (state.board.isNotEmpty()) Control("分镜墙", fontSize = 17.sp, horizontalPadding = 10.dp) {
                    state.board.map { (it.number-1)%3 }.distinct().forEach {
                        nav.openWindowContainer(com.lensstage.app.boardId(it),tag="wall")
                    }
                }
                DropIn()
            }
        }
        when (tab) {
            DeskTab.BLUEPRINT -> {
                Column(Modifier.fillMaxWidth().glassCard().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    BlueprintPanel()
                }
                return@Column
            }
            DeskTab.CODECAD -> {
                CodeCadPanel()
                return@Column
            }
            DeskTab.ASSETS -> Unit
        }
        Column(Modifier.fillMaxWidth().glassCard().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Line {
                Family.entries.forEach { Control(it.label, it == family) { family = it } }
                Control("重置片场") { store.resetSet() }
            }
            Asset.entries.filter { it.family == family }.chunked(4).forEach { row ->
                Line { row.forEach { Control("＋ " + it.label) { store.add(it) } } }
            }
            if (family == Family.SET) {
                Line {
                    Control("＋ 阶梯台") { store.add(loadSteps(assets)) }
                    Control("＋ 霓虹牌") { store.add(presetNeonSign()) }
                    Control("＋ 护栏") { store.add(presetRailing()) }
                    Control("＋ 卡座") { store.add(presetBooth()) }
                }
            }
        }
        Column(Modifier.fillMaxWidth().glassCard().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Line {
                fun selectRelative(step: Int) {
                    val index = state.props.indexOfFirst { it.id == prop.id }
                    store.select(state.props[Math.floorMod(index + step, state.props.size)].id)
                }
                Control("‹") { selectRelative(-1) }
                Text("已选  " + prop.label, fontWeight = FontWeight.Bold, fontSize = 24.sp, color = Mint)
                Control("›") { selectRelative(1) }
                val p = prop.position
                Text(String.format(Locale.ROOT, "X %.2f   Y %.2f   Z %.2f m", p.x, p.y, p.z),
                    color = GlassMuted, fontSize = 17.sp)
            }
            Line {
                Box(Modifier.width(210.dp).height(50.dp).clip(RoundedCornerShape(10.dp))
                    .background(Tile).border(1.dp, GlassTileBorder, RoundedCornerShape(10.dp))
                    .pointerInput(prop.id) { detectDragGestures { change, d ->
                        change.consume()
                        store.offset(prop.id, V3(d.x * .004f,0f,d.y * .004f))
                    } }, contentAlignment = Alignment.Center) { Text("拖动平移  ↔ ↕", color = Paper, fontSize = 20.sp) }
                Control("降") { store.offset(prop.id,V3(0f,-.12f,0f)) }
                Control("升") { store.offset(prop.id,V3(0f,.12f,0f)) }
                Control("转 −") { store.edit(prop.id) { it.copy(rotation = it.rotation + V3(0f,-15f,0f)) } }
                Control("转 ＋") { store.edit(prop.id) { it.copy(rotation = it.rotation + V3(0f,15f,0f)) } }
            }
            if (prop.lamp != null) {
                Line {
                    Gel.entries.forEach { gel -> Control(gel.label, gel == prop.lamp.gel) {
                        store.edit(prop.id) { it.copy(lamp = it.lamp!!.copy(gel = gel)) }
                    } }
                    Text("${prop.lamp.intensity.toInt()} lm", color = Mint, fontSize = 18.sp)
                }
                Line {
                    for (direction in listOf(-1, 1)) {
                        Control(if (direction < 0) "压低" else "抬高") {
                            store.edit(prop.id) { it.copy(rotation = it.rotation + V3(direction*10f,0f,0f)) }
                        }
                        Control(if (direction < 0) "调暗" else "调亮") {
                            store.edit(prop.id) { it.copy(lamp = it.lamp!!.copy(intensity =
                                (it.lamp.intensity + direction*1500f).coerceIn(0f,30000f))) }
                        }
                    }
                    Control("删除选中", enabled = state.props.size > 1) { store.deleteSelected() }
                }
            } else Line {
                Control("缩小") { store.edit(prop.id) { it.copy(scale = (it.scale / 1.15f).coerceAtLeast(.2f)) } }
                Control("放大") { store.edit(prop.id) { it.copy(scale = (it.scale * 1.15f).coerceAtMost(4f)) } }
                Control("删除选中", enabled = state.props.size > 1) { store.deleteSelected() }
            }
        }
    }
}

@Composable
internal fun ViewfinderOsd() {
    val state by LensStageStore.state.collectAsState()
    var pulse by remember { mutableStateOf(true) }
    LaunchedEffect(state.recording) {
        if (!state.recording) {
            pulse = true
            return@LaunchedEffect
        }
        while (true) {
            pulse = !pulse
            kotlinx.coroutines.delay(400)
        }
    }
    Row(
        Modifier.width(620.dp).height(42.dp).glassPanel(12.dp).padding(horizontal = 14.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("${state.focal}mm", color = Mint, fontWeight = FontWeight.Bold, fontSize = 18.sp)
            Text(if (state.aspectScope) "2.39:1 SCOPE" else "16:9", color = Paper, fontSize = 16.sp)
            Text("24fps", color = GlassMuted, fontSize = 16.sp)
            Text(state.style.label, color = Paper, fontSize = 16.sp)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (state.recording) {
                Box(
                    Modifier.size(10.dp)
                        .alpha(if (pulse) 1f else 0.28f)
                        .background(Color(0xFFE94E58), CircleShape)
                )
                Text(
                    String.format(Locale.ROOT, "REC 00:%04.1f", state.recordingElapsedMs / 1000f),
                    color = Color(0xFFFF8890),
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp
                )
            } else {
                Box(Modifier.size(8.dp).background(Mint, CircleShape))
                Text("STBY", color = Mint, fontSize = 16.sp)
            }
        }
    }
}

@Composable
internal fun StudioBar(onReturn: () -> Unit) {
    val store = LensStageStore
    val state by store.state.collectAsState()
    val ctx = LocalContext.current.applicationContext
    var ready by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var flashRim by remember { mutableStateOf(false) }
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
            com.lensstage.app.render.Shutter.prepare(ctx,state)
            ready = true
            status = "就绪"
        } catch (e: Exception) {
            android.util.Log.e("LensStageGuide","Prepare failed",e)
            status = "快门初始化失败"
        }
    }
    Column(Modifier.width(780.dp)
        .glassPanel(20.dp, borderColor = if (flashRim) Color.White else GlassBorder)
        .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
            listOf(24,50,85).forEach { mm ->
                Control("${mm}mm", state.focal == mm, fontSize = 18.sp, horizontalPadding = 11.dp) { store.lens(mm) }
            }
            Control(
                if (state.aspectScope) "2.39:1" else "16:9",
                chosen = state.aspectScope,
                fontSize = 18.sp,
                horizontalPadding = 11.dp
            ) { store.toggleAspectScope() }
            Control(
                if (state.viewfinderVisible) "收起取景" else "举起取景",
                chosen = !state.viewfinderVisible,
                fontSize = 18.sp,
                horizontalPadding = 11.dp
            ) { store.toggleViewfinder() }
            Box(Modifier.clip(RoundedCornerShape(22.dp)).background(Color(0xffcd343d))
                .heightIn(min = 44.dp)
                .clickable(enabled = ready && !busy && !state.recording && state.progress == 1f) {
                    val pressed = android.os.SystemClock.elapsedRealtimeNanos()
                    val snap = store.state.value
                    busy = true
                    com.lensstage.app.state.FilmProduction.expose(ctx,snap,pressed) { result ->
                        status = result
                        busy = false
                    }
                }.padding(horizontal=14.dp,vertical=7.dp),
                contentAlignment = Alignment.Center) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(10.dp).background(Paper, CircleShape))
                    Spacer(Modifier.width(7.dp))
                    Text("快门", color = Paper, fontSize = 20.sp)
                }
            }
            val recReady by rememberUpdatedState(ready && !busy && state.progress == 1f)
            val recActive by rememberUpdatedState(state.recording)
            Box(
                Modifier.clip(RoundedCornerShape(22.dp))
                    .background(if (state.recording) Color(0xFFD97724) else Tile)
                    .heightIn(min = 44.dp)
                    .semantics {
                        onClick(label = "录制运镜") {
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
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                contentAlignment = Alignment.Center
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(10.dp)
                            .background(if (state.recording) Paper else Color(0xFFE9565C), CircleShape)
                    )
                    Spacer(Modifier.width(7.dp))
                    Text(
                        if (state.recording) "结束 ${String.format(Locale.ROOT, "%.1fs", state.recordingElapsedMs / 1000f)}"
                        else "录制运镜",
                        color = Paper,
                        fontSize = 18.sp
                    )
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
            Shot.entries.forEach { shot ->
                Control(shot.label, state.shot == shot, fontSize = 18.sp, horizontalPadding = 11.dp) { store.startShot(shot) }
            }
            Control("复位", fontSize = 18.sp, horizontalPadding = 11.dp) { store.resetCamera() }
            Control("${state.style.label} ↻", fontSize = 18.sp, horizontalPadding = 11.dp) {
                val all = Style.entries
                store.style(all[(state.style.ordinal + 1) % all.size])
            }
            Control("← 沙盘", fontSize = 18.sp, horizontalPadding = 11.dp, onClick = onReturn)
            Text(
                status,
                color = Mint,
                fontSize = 15.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
        }
        AndroidView(factory = { CameraPad(it) }, modifier = Modifier.fillMaxWidth().height(42.dp))
    }
}
