package com.lensstage.app.ui

import android.content.ActivityNotFoundException
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lensstage.app.ai.CodeCadClient
import com.lensstage.app.ai.OfflineFilmSets
import com.lensstage.app.ai.SceneBlueprintClient
import com.lensstage.app.ai.ScenePhase
import com.lensstage.app.domain.CodeCadEngine
import com.lensstage.app.domain.Model
import com.lensstage.app.domain.SceneEdit
import com.lensstage.app.domain.SceneIntent
import com.lensstage.app.domain.Style
import com.lensstage.app.domain.VoiceStatus
import com.lensstage.app.domain.sceneHero
import com.lensstage.app.platform.rememberVoiceInputController
import com.lensstage.app.state.LensStageStore
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.foundation.haptic.controllerHapticFeedback
import com.pico.spatial.ui.foundation.hover.spatialHoverEffect
import com.pico.spatial.ui.graphics.SpatialHoverStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class AiMode(val label: String) { SCENE("整套片场"), CODECAD("定制道具") }

@Composable
internal fun AiDirectorPanel(visible: Boolean) {
    val store = LensStageStore
    val state by store.state.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scroll = rememberScrollState()

    val selectedProp = state.subject
    val selectedMesh = selectedProp?.model as? Model.CodeMesh
    var mode by rememberSaveable { mutableStateOf(AiMode.SCENE) }
    var sceneInput by rememberSaveable { mutableStateOf("") }
    var propInput by rememberSaveable { mutableStateOf("") }
    var advanced by rememberSaveable { mutableStateOf(false) }
    var refineMode by remember { mutableStateOf(false) }
    var castStyle by remember { mutableStateOf<Style?>(null) }
    var reference by remember { mutableStateOf<ByteArray?>(null) }
    var showCode by remember { mutableStateOf(false) }
    var source by remember(selectedProp?.id, selectedMesh?.code) { mutableStateOf(selectedMesh?.code.orEmpty()) }
    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf("") }
    var notice by remember { mutableStateOf("") }
    var failed by remember { mutableStateOf(false) }

    fun report(message: String, error: Boolean = false) {
        notice = message
        failed = error
    }

    fun runOperation(label: String, operation: suspend () -> Unit) {
        if (busy) return
        busy = true
        progress = label
        report("")
        scope.launch {
            try {
                operation()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                report("${label.removeSuffix("…")}失败 · ${e.message ?: "未知错误"}", error = true)
            } finally {
                progress = ""
                busy = false
            }
        }
    }

    fun executeScene(text: String) {
        val instruction = text.trim()
        val image = reference
        if (instruction.isEmpty() && image == null) return
        val baseline = store.state.value
        val config = store.config
        runOperation(ScenePhase.PLAN.label) {
            val client = SceneBlueprintClient()
            val intent = if (!baseline.hasScene || instruction.isEmpty()) SceneIntent.Rebuild
                else SceneEdit.intent(instruction, baseline.props, baseline.selected)
            val action = if (intent == SceneIntent.AskOnline) {
                progress = "正在规划片场微调…"
                client.planPatch(config, instruction, baseline.style, baseline.props)
            } else intent
            when (action) {
                SceneIntent.Rebuild -> {
                    val result = client.build(context, config, instruction, image, baseline.style) { phase ->
                        withContext(Dispatchers.Main.immediate) { progress = phase.label }
                    }
                    store.applyBlueprint(result.props, instruction, result.style, result.camera)
                }
                is SceneIntent.Patch -> {
                    var refineNote: String? = null
                    val patch = action.value
                    val refinement = patch.refineHero?.let { request ->
                        val hero = sceneHero(baseline.props)
                        val mesh = hero?.model as? Model.CodeMesh
                        if (hero == null || mesh == null) {
                            refineNote = "当前片场缺少可改模主体"
                            null
                        } else {
                            progress = "正在雕琢主体细节…"
                            val result = CodeCadClient().refine(config, mesh.title, mesh.code, request)
                            if (result.model == mesh) refineNote = result.source
                            hero.id to result.model
                        }
                    }
                    if (store.applyScenePatch(baseline, patch, refinement)) {
                        report(listOfNotNull(patch.summary, refineNote).joinToString(" · "))
                    } else {
                        report("片场已更新，请重新提交微调", error = true)
                        return@runOperation
                    }
                }
                SceneIntent.AskOnline -> error("微调方案缺失")
            }
            sceneInput = ""
        }
    }

    fun executeCodeCad(text: String) {
        if (text.isBlank()) return
        val instruction = text.trim()
        val config = store.config
        val image = reference
        val target = store.state.value.subject?.takeIf { refineMode && it.model is Model.CodeMesh }
        runOperation(if (target == null) "正在编译道具…" else "正在修改模型…") {
            val client = CodeCadClient()
            if (target != null) {
                val mesh = target.model as Model.CodeMesh
                val result = client.refine(config, mesh.title, mesh.code, instruction)
                if (store.state.value.props.any { it.id == target.id && it.model === mesh }) {
                    store.replaceModel(target.id, result.model)
                    report(result.source)
                } else {
                    report("选中的模型已变更，请重新提交", error = true)
                    return@runOperation
                }
            } else {
                val result = client.generate(context, config, instruction, image)
                store.add(result.model)
                report(result.source)
            }
            propInput = ""
        }
    }

    val voice = rememberVoiceInputController { spoken ->
        if (mode == AiMode.SCENE) {
            sceneInput = spoken
            executeScene(spoken)
        } else {
            propInput = spoken
            executeCodeCad(spoken)
        }
    }
    val voiceState by voice.state.collectAsState()
    val picker = rememberReferenceImagePicker(
        onBytesReady = {
            reference = it
            report("参考图已加载")
        },
        onError = { report(it, error = true) }
    )

    LaunchedEffect(notice, failed) {
        if (notice.isNotEmpty() && !failed) {
            delay(2800)
            notice = ""
        }
    }

    if (!visible) return

    val listening = voiceState.status == VoiceStatus.LISTENING || voiceState.status == VoiceStatus.PROCESSING
    val sceneMode = mode == AiMode.SCENE
    val refining = !sceneMode && refineMode && selectedMesh != null
    val input = if (sceneMode) sceneInput else propInput
    val placeholder = when {
        refining -> "说说想怎么修改「${selectedMesh?.title}」"
        !sceneMode -> "说你想造的道具，如“螺旋楼梯”"
        state.hasScene -> "继续微调，如“把灯调暗一点”或“换暖阳风格”"
        else -> "说你想拍的场景，如“雨夜东方古亭庭院”"
    }
    val status = when {
        busy -> progress
        listening -> voiceState.message
        state.construction?.fullSet == true -> ScenePhase.BUILD.label
        voiceState.status == VoiceStatus.ERROR || voiceState.status == VoiceStatus.UNAVAILABLE -> voiceState.message
        else -> notice
    }

    Column(
        Modifier.fillMaxWidth().verticalScroll(scroll),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Column(
            Modifier.fillMaxWidth().glassCard(16.dp).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                Modifier.clip(RoundedCornerShape(16.dp)).background(Color(0xCC070709)).padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                AiMode.entries.forEach { item ->
                    val active = mode == item
                    Control(
                        item.label, chosen = active, enabled = !busy && !listening,
                        fontSize = 16.sp, horizontalPadding = 16.dp,
                        accentFill = if (active) Color(0xFF28282E) else null,
                        accentText = if (active) GlassPaper else GlassMuted
                    ) {
                        mode = item
                        refineMode = false
                        report("")
                    }
                }
            }
            val commandFocus = remember { FocusRequester() }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Control(
                    if (listening) "停止" else "🎙 语音", chosen = listening, enabled = !busy,
                    minHeight = 54.dp, horizontalPadding = 14.dp, hapticType = HapticStrong
                ) { voice.toggle() }
                val shape = RoundedCornerShape(12.dp)
                val interactions = remember { MutableInteractionSource() }
                BasicTextField(
                    value = voiceState.partialText.takeIf { listening && it.isNotEmpty() } ?: input,
                    onValueChange = { if (sceneMode) sceneInput = it else propInput = it },
                    singleLine = true,
                    readOnly = busy || listening,
                    modifier = Modifier.weight(1f).height(54.dp).clip(shape)
                        .background(Color(0xE60B0B0E))
                        .border(1.dp, GlassTileBorder, shape)
                        .focusRequester(commandFocus)
                        .spatialHoverEffect(SpatialHoverStyle.Highlight, enabled = !busy && !listening)
                        .controllerHapticFeedback(type = HapticPress, interactionSource = interactions),
                    interactionSource = interactions,
                    textStyle = TextStyle(color = GlassPaper, fontSize = 17.sp),
                    cursorBrush = SolidColor(GlassMint),
                    decorationBox = { field ->
                        Box(Modifier.fillMaxSize().padding(horizontal = 13.dp), contentAlignment = Alignment.CenterStart) {
                            if (input.isEmpty() && (!listening || voiceState.partialText.isEmpty())) {
                                Text(placeholder, color = GlassMuted, fontSize = 17.sp,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            field()
                        }
                    }
                )
                Control(
                    if (refining) "改模" else "生成", chosen = true,
                    enabled = !busy && !listening,
                    fontSize = 19.sp, minHeight = 54.dp, horizontalPadding = 20.dp, hapticType = HapticStrong
                ) {
                    when {
                        input.isBlank() && (!sceneMode || reference == null) -> commandFocus.requestFocus()
                        sceneMode -> executeScene(sceneInput)
                        else -> executeCodeCad(propInput)
                    }
                }
            }
            if (status.isNotBlank()) {
                StatusPill(
                    status,
                    accent = if (failed || voiceState.status == VoiceStatus.ERROR ||
                        voiceState.status == VoiceStatus.UNAVAILABLE) Color(0xFFF6C270) else GlassMint,
                    pulsing = busy || listening || state.construction != null,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        if (sceneMode) {
            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Text("或直接选一座灵感片场", color = GlassPaper, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    Style.entries.forEach { style ->
                        InspirationCard(style, state.hasScene && state.script == OfflineFilmSets.title(style),
                            enabled = !busy && !listening, modifier = Modifier.weight(1f)) {
                            runOperation(ScenePhase.BUILD.label) {
                                withContext(Dispatchers.Default) { store.pickInspiration(style) }
                                sceneInput = ""
                            }
                        }
                    }
                }
            }
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CodeCadClient.PRESETS.forEach { preset ->
                    Control(
                        preset.shortLabel, chosen = selectedMesh?.title == preset.title,
                        enabled = !busy && !listening, fontSize = 16.sp, modifier = Modifier.weight(1f)
                    ) {
                        runOperation("正在编译道具…") {
                            val (model) = withContext(Dispatchers.Default) {
                                CodeCadEngine.compileToModel(preset.title, preset.code)
                            }
                            store.add(model)
                            propInput = ""
                            refineMode = false
                        }
                    }
                }
            }
        }

        Column(
            Modifier.fillMaxWidth().glassCard(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                Modifier.fillMaxWidth().spatialClickable { advanced = !advanced }
                    .heightIn(min = 46.dp).padding(horizontal = 13.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(if (advanced) "进阶选项 ▴" else "进阶选项 ▾", color = GlassPaper, fontSize = 16.sp)
            }
            if (advanced) {
                val style = castStyle ?: state.style
                val preview = remember(style, reference) {
                    reference?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
                        ?: context.assets.open(style.asset("cast")).use(BitmapFactory::decodeStream)
                }
                Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Image(preview.asImageBitmap(), "参考图预览",
                            Modifier.size(74.dp, 44.dp).clip(RoundedCornerShape(8.dp)), contentScale = ContentScale.Crop)
                        Control("上传参考图", enabled = !busy, fontSize = 15.sp) {
                            try {
                                if (picker != null) picker.launch("image/*")
                                else report("当前窗口无法打开选图器", error = true)
                            } catch (_: ActivityNotFoundException) {
                                report("系统未安装选图器", error = true)
                            }
                        }
                        Control("定妆卡 · ${style.label} ↻", enabled = !busy, fontSize = 15.sp) {
                            castStyle = Style.entries[(style.ordinal + 1) % Style.entries.size]
                            reference = null
                        }
                        Control(if (reference == null) "用定妆卡" else "清除参考图",
                            enabled = !busy, fontSize = 15.sp) {
                            reference = if (reference != null) null else context.assets.open(style.asset("cast")).use { it.readBytes() }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Control("对话改模", chosen = refining,
                            enabled = selectedMesh != null && !busy && !listening, fontSize = 15.sp) {
                            mode = AiMode.CODECAD
                            refineMode = !refining
                        }
                        Control(if (showCode) "收起源码 ▴" else "查看/编辑源码 ▾", chosen = showCode,
                            enabled = selectedMesh != null, fontSize = 15.sp) { showCode = !showCode }
                    }
                    if (showCode && selectedProp != null && selectedMesh != null) {
                        val interactions = remember { MutableInteractionSource() }
                        BasicTextField(
                            value = source,
                            onValueChange = { source = it },
                            readOnly = busy,
                            textStyle = TextStyle(color = GlassPaper, fontSize = 14.sp, fontFamily = FontFamily.Monospace),
                            cursorBrush = SolidColor(GlassMint),
                            modifier = Modifier.fillMaxWidth().heightIn(min = 100.dp, max = 170.dp)
                                .clip(RoundedCornerShape(10.dp)).background(Color(0xE60B0B0E))
                                .spatialHoverEffect(SpatialHoverStyle.Highlight)
                                .controllerHapticFeedback(type = HapticPress, interactionSource = interactions)
                                .padding(10.dp),
                            interactionSource = interactions
                        )
                        Control("应用源码", chosen = true, enabled = !busy && source.isNotBlank() &&
                            source != selectedMesh.code, fontSize = 15.sp) {
                            val draft = source
                            runOperation("正在编译源码…") {
                                val (model) = withContext(Dispatchers.Default) {
                                    CodeCadEngine.compileToModel(selectedMesh.title, draft)
                                }
                                if (store.state.value.props.any { it.id == selectedProp.id && it.model === selectedMesh }) {
                                    store.replaceModel(selectedProp.id, model)
                                    report("源码已应用")
                                } else {
                                    report("选中的模型已变更，请重新选择", error = true)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InspirationCard(style: Style, selected: Boolean, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val assets = LocalContext.current.assets
    val image = remember(style) {
        assets.open("inspiration/${style.folder}.jpg").use(BitmapFactory::decodeStream).asImageBitmap()
    }
    val atmosphere = when (style) {
        Style.RAIN -> "冷雨里一亭暖灯"
        Style.NEON -> "穿过光轨天桥，望向长街尽头"
        Style.SUN -> "沿石阶拾级而上，迎着落日"
    }
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier.clip(shape).background(Color(0xE0111114))
            .border(if (selected) 1.5.dp else 1.dp, if (selected) GlassMint else GlassTileBorder, shape)
            .spatialClickable(enabled = enabled, onClick = onClick)
    ) {
        Image(image, null, Modifier.fillMaxWidth().height(115.dp), contentScale = ContentScale.Crop)
        Column(Modifier.fillMaxWidth().padding(horizontal = 9.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(OfflineFilmSets.title(style), color = if (selected) GlassMint else GlassPaper,
                fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(atmosphere, color = GlassMuted, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
