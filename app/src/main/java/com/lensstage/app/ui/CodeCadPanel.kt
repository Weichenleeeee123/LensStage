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
import com.lensstage.app.domain.resolveSceneCommand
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
import java.io.File
import java.util.UUID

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
    var replaceScene by remember(state.sceneRevision, state.hasScene) { mutableStateOf(false) }
    var replaceRequest by remember(state.sceneRevision) { mutableStateOf<String?>(null) }
    var pickerRevision by remember { mutableLongStateOf(-1L) }
    var propReference by remember(state.sceneRevision) { mutableStateOf<ByteArray?>(null) }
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

    fun executeScene(text: String, confirmedReplacement: Boolean = false) {
        val instruction = text.trim()
        replaceRequest = null
        val baseline = store.state.value
        val castFile = baseline.castImagePath?.let(::File)?.takeIf(File::isFile)
        if (instruction.isEmpty() && castFile == null) return
        val config = store.config
        val allowRebuild = !baseline.hasScene || replaceScene || confirmedReplacement
        val intent = resolveSceneCommand(if (allowRebuild || instruction.isEmpty()) SceneIntent.Rebuild
            else SceneEdit.intent(instruction, baseline.props, baseline.selected), allowRebuild)
        if (intent == null) {
            replaceRequest = instruction
            return
        }
        runOperation(ScenePhase.PLAN.label) {
            val client = SceneBlueprintClient()
            val action = if (intent == SceneIntent.AskOnline) {
                if (config.forLlm().key.isBlank()) {
                    report("此项微调需要在线模型；也可试试调整灯光、移动或缩放道具", error = true)
                    return@runOperation
                }
                progress = "正在规划片场微调…"
                client.planPatch(config, instruction, baseline.style, baseline.props)
            } else intent
            when (val approved = resolveSceneCommand(action, allowRebuild)) {
                null -> {
                    replaceRequest = instruction
                    return@runOperation
                }
                SceneIntent.Rebuild -> {
                    val image = withContext(Dispatchers.IO) { castFile?.readBytes() }
                    val result = client.build(context, config, instruction, image, baseline.style,
                        useCustomDirection = baseline.customStylePrompt.isNotBlank() || castFile != null || baseline.builtInCastStyle != null) { phase ->
                        withContext(Dispatchers.Main.immediate) { progress = phase.label }
                    }
                    if (!store.replaceSceneIfUnchanged(baseline, result.props, instruction, result.style, result.camera)) {
                        report("片场已更新，请重新提交造景", error = true)
                        return@runOperation
                    }
                    replaceScene = false
                    report(result.source)
                }
                is SceneIntent.Patch -> {
                    var refineNote: String? = null
                    val patch = approved.value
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
        val baseline = store.state.value
        val target = baseline.subject?.takeIf { refineMode && it.model is Model.CodeMesh }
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
                val result = client.generate(context, config, instruction, propReference)
                if (store.state.value.sceneRevision != baseline.sceneRevision) {
                    report("场次已切换，请重新提交", error = true)
                    return@runOperation
                }
                store.add(result.model)
                report(result.source)
            }
            propInput = ""
        }
    }

    val voice = rememberVoiceInputController { spoken ->
        if (!visible) return@rememberVoiceInputController
        if (mode == AiMode.SCENE) {
            sceneInput = spoken
            executeScene(spoken)
        } else {
            propInput = spoken
            executeCodeCad(spoken)
        }
    }
    val voiceState by voice.state.collectAsState()
    val castPicker = rememberReferenceImagePicker(
        pickerId = "cast-reference",
        onBytesReady = {
            val revision = pickerRevision
            runOperation("正在保存定妆照…") {
                val path = withContext(Dispatchers.IO) {
                    val directory = File(context.filesDir, "cast")
                    check(directory.isDirectory || directory.mkdirs())
                    File(directory, "${UUID.randomUUID()}.jpg").apply { writeBytes(it) }.absolutePath
                }
                if (store.state.value.sceneRevision == revision) {
                    store.setCastImage(path)
                    report("参考图已设为剧照定妆照")
                }
            }
        },
        onError = { report(it, error = true) }
    )
    val propPicker = rememberReferenceImagePicker(
        pickerId = "prop-reference", onBytesReady = { propReference = it; report("道具参考图已加载") },
        onError = { report(it, error = true) },
    )

    fun openPicker(picker: androidx.activity.result.ActivityResultLauncher<String>?) {
        try {
            if (picker != null) picker.launch("image/*") else report("当前窗口无法打开选图器", error = true)
        } catch (_: ActivityNotFoundException) {
            report("系统未安装选图器", error = true)
        }
    }

    LaunchedEffect(notice, failed) {
        if (notice.isNotEmpty() && !failed) {
            delay(if (notice.contains("参考图")) 6000 else 2800)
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
        state.hasScene && !replaceScene -> "继续微调，如“把灯调暗一点”或“换暖阳风格”"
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
            if (sceneMode && state.hasScene) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Control("微调当前片场", chosen = !replaceScene, enabled = !busy && !listening, fontSize = 15.sp) {
                        replaceScene = false
                        replaceRequest = null
                    }
                    Control("新建片场", chosen = replaceScene, enabled = !busy && !listening, fontSize = 15.sp) {
                        replaceScene = true
                        replaceRequest = null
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
                    onValueChange = {
                        if (sceneMode) {
                            sceneInput = it
                            replaceRequest = null
                        } else propInput = it
                    },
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
                        input.isBlank() && (!sceneMode || state.castImagePath == null) -> commandFocus.requestFocus()
                        sceneMode -> executeScene(sceneInput)
                        else -> executeCodeCad(propInput)
                    }
                }
            }
            if (sceneMode && state.hasScene && replaceRequest != null) {
                StatusPill("检测到整景描述，请选择新建片场或改用微调指令", accent = GlassCrimson)
                Control("新建并替换", enabled = !busy && !listening, accentFill = GlassCrimson, accentText = GlassPaper, fontSize = 15.sp) {
                    replaceRequest?.let { executeScene(it, confirmedReplacement = true) }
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
            val castPath = state.castImagePath
            val castStyle = state.builtInCastStyle ?: state.style
            val preview by produceState<android.graphics.Bitmap?>(null, castStyle, castPath) {
                value = withContext(Dispatchers.IO) {
                    castPath?.let(BitmapFactory::decodeFile)
                        ?: context.assets.open(castStyle.asset("cast")).use(BitmapFactory::decodeStream)
                }
            }
            Column(Modifier.fillMaxWidth().glassCard().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("定妆与风格参考", color = GlassPaper, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    preview?.let { image ->
                        Image(image.asImageBitmap(), "定妆照预览", Modifier.size(74.dp, 44.dp).clip(RoundedCornerShape(8.dp)),
                            contentScale = ContentScale.Crop)
                    }
                    Control("上传定妆照", enabled = !busy, fontSize = 15.sp) {
                        pickerRevision = state.sceneRevision
                        openPicker(castPicker)
                    }
                    Control("定妆卡 · ${castStyle.label} ↻", enabled = !busy, fontSize = 15.sp) {
                        store.selectBuiltInCast(Style.entries[(castStyle.ordinal + 1) % Style.entries.size])
                    }
                    if (castPath != null) {
                        Control("清除定妆照", enabled = !busy, fontSize = 15.sp) { store.setCastImage(null) }
                    }
                }
                var direction by remember(state.sceneRevision, state.customStylePrompt) { mutableStateOf(state.customStylePrompt) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom) {
                    Box(Modifier.weight(1f)) {
                        SpatialField("自定义画风/服装词（可选）", direction) { direction = it }
                    }
                    Control("应用", enabled = direction != state.customStylePrompt && !busy, fontSize = 15.sp) {
                        store.setCustomStylePrompt(direction)
                    }
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Text("或直接选一座灵感片场", color = GlassPaper, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                if (state.hasScene && !replaceScene) Text("切换至「新建片场」后可选用预设替换当前布景", color = GlassMuted, fontSize = 14.sp)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    Style.entries.forEach { style ->
                        InspirationCard(style, state.hasScene && state.script == OfflineFilmSets.title(style),
                            enabled = !busy && !listening && (!state.hasScene || replaceScene), modifier = Modifier.weight(1f)) {
                            val baseline = store.state.value
                            runOperation(ScenePhase.BUILD.label) {
                                val applied = withContext(Dispatchers.Default) { store.pickInspiration(style, baseline) }
                                if (applied) {
                                    sceneInput = ""
                                    replaceScene = false
                                } else report("片场已更新，请重新选择灵感片场", error = true)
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
                        val baseline = store.state.value
                        runOperation("正在编译道具…") {
                            val (model) = withContext(Dispatchers.Default) {
                                CodeCadEngine.compileToModel(preset.title, preset.code)
                            }
                            if (store.state.value.sceneRevision != baseline.sceneRevision) {
                                report("场次已切换，请重新选择道具", error = true)
                                return@runOperation
                            }
                            store.add(model)
                            propInput = ""
                            refineMode = false
                        }
                    }
                }
            }
        }

        if (!sceneMode) Column(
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
                Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Control("上传道具参考图", enabled = !busy, fontSize = 15.sp) { openPicker(propPicker) }
                        if (propReference != null) Control("清除参考图", enabled = !busy, fontSize = 15.sp) { propReference = null }
                        Control("对话改模", chosen = refining,
                            enabled = selectedMesh != null && !busy && !listening, fontSize = 15.sp) {
                            mode = AiMode.CODECAD
                            refineMode = !refining
                        }
                        if (state.developerCodeMode) {
                            Control(if (showCode) "收起源码 ▴" else "查看/编辑源码 ▾", chosen = showCode,
                                enabled = selectedMesh != null, fontSize = 15.sp) { showCode = !showCode }
                        }
                    }
                    if (state.developerCodeMode && showCode && selectedProp != null && selectedMesh != null) {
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
