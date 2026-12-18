package com.lensstage.app.ui

import android.content.ActivityNotFoundException
import android.content.Context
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
import com.lensstage.app.ai.AiSettings
import com.lensstage.app.ai.CodeCadClient
import com.lensstage.app.ai.CodeCadResult
import com.lensstage.app.ai.CustomMeshUnavailable
import com.lensstage.app.ai.MediaProvider
import com.lensstage.app.ai.MeshReview
import com.lensstage.app.ai.MeshReviewClient
import com.lensstage.app.ai.directionIntents
import com.lensstage.app.ai.reviewProvider
import com.lensstage.app.ai.shouldAcceptLayoutPatch
import com.lensstage.app.ai.shouldAcceptRepair
import com.lensstage.app.ai.shouldTriggerAutoRepair
import com.lensstage.app.ai.shouldTriggerLayoutPatch
import com.lensstage.app.ai.OfflineFilmSets
import com.lensstage.app.ai.SceneBlueprintClient
import com.lensstage.app.ai.SceneBuildDraft
import com.lensstage.app.ai.DirectorPreview
import com.lensstage.app.ai.ScenePhase
import com.lensstage.app.domain.BuildRole
import com.lensstage.app.domain.CameraSetup
import com.lensstage.app.domain.CodeCadEngine
import com.lensstage.app.domain.Model
import com.lensstage.app.domain.Prop
import com.lensstage.app.domain.SceneEdit
import com.lensstage.app.domain.SceneIntent
import com.lensstage.app.domain.ScenePatch
import com.lensstage.app.domain.Style
import com.lensstage.app.domain.V3
import com.lensstage.app.domain.VoiceStatus
import com.lensstage.app.domain.VoiceUiState
import com.lensstage.app.domain.inspectBlocking
import com.lensstage.app.domain.propBounds
import com.lensstage.app.domain.resolveSceneCommand
import com.lensstage.app.platform.rememberVoiceInputController
import com.lensstage.app.render.Shutter
import com.lensstage.app.state.LensStageStore
import com.lensstage.app.state.TablePreview
import com.lensstage.app.state.checkLayoutAdjustment
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.foundation.haptic.controllerHapticFeedback
import com.pico.spatial.ui.foundation.hover.spatialHoverEffect
import com.pico.spatial.ui.graphics.SpatialHoverStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

@Composable
internal fun AiDirectorPanel(visible: Boolean, advanced: Boolean) {
    val store = LensStageStore
    val state by store.state.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scroll = rememberScrollState()
    var sceneInput by rememberSaveable { mutableStateOf("") }
    var castOpen by rememberSaveable { mutableStateOf(false) }
    var replaceRequest by remember(state.sceneRevision) { mutableStateOf<String?>(null) }
    var pickerRevision by remember { mutableLongStateOf(-1L) }
    var directionGesture by remember(state.sceneRevision) { mutableStateOf<Any?>(null) }
    var buildJob by remember { mutableStateOf<Job?>(null) }
    var brief by remember { mutableStateOf("") }
    var inspection by remember { mutableStateOf<Pair<Long, List<String>>?>(null) }
    var pendingModels by remember { mutableStateOf<Pair<Long, SceneBuildDraft>?>(null) }
    var frame by remember { mutableStateOf<TablePreview?>(null) }
    var original by remember { mutableStateOf(false) }
    val previewVisible by rememberUpdatedState(visible && !original)
    val displayed = frame?.takeIf { visible && !original && it.appliesTo(state) }
    DisposableEffect(displayed) {
        displayed?.let(store::showPreview)
        onDispose { displayed?.let(store::hidePreview) }
    }

    fun commitDirection() {
        store.commitGestureUndo(directionGesture)
        directionGesture = null
    }
    DisposableEffect(state.sceneRevision, visible) { onDispose { commitDirection() } }

    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf("") }
    var notice by remember { mutableStateOf("") }
    var failed by remember { mutableStateOf(false) }

    fun report(message: String, error: Boolean = false) {
        notice = message
        failed = error
    }

    fun stopBuild(message: String) {
        buildJob?.cancel()
        frame?.let(store::hidePreview)
        frame = null
        progress = message
        report(message)
    }

    LaunchedEffect(frame?.appliesTo(state)) {
        if (frame?.appliesTo(store.state.value) == false) stopBuild("片场已更改，已停止造景")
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
            } catch (e: CustomMeshUnavailable) {
                report(e.message.orEmpty(), error = true)
            } catch (e: Exception) {
                report("${label.removeSuffix("…")}失败 · ${e.message ?: "未知错误"}", error = true)
            } finally {
                frame?.let(store::hidePreview)
                frame = null
                brief = ""
                original = false
                buildJob = null
                progress = ""
                busy = false
            }
        }
    }

    fun executeScene(text: String, confirmedReplacement: Boolean = false, retry: SceneBuildDraft? = null) {
        commitDirection()
        val instruction = text.trim()
        replaceRequest = null
        val baseline = store.state.value
        if (retry != null && (pendingModels?.first != baseline.sceneRevision || pendingModels?.second !== retry)) {
            report("片场已更新，已取消补建", error = true)
            return
        }
        val castFile = baseline.castImagePath?.let(::File)?.takeIf(File::isFile)
        if (instruction.isEmpty() && castFile == null && retry == null) return
        val config = store.config
        val allowRebuild = !baseline.hasScene || confirmedReplacement
        val intent = resolveSceneCommand(if (allowRebuild || instruction.isEmpty()) SceneIntent.Rebuild
            else SceneEdit.intent(instruction, baseline.props, baseline.selected), allowRebuild)
        if (intent == null) {
            replaceRequest = instruction
            return
        }
        runOperation(ScenePhase.PLAN.label) {
            val client = SceneBlueprintClient()
            val action = if (intent == SceneIntent.AskOnline) {
                if (!config.llmReady) {
                    report("此项微调需要在线模型；也可试试调整灯光、移动或缩放道具", error = true)
                    return@runOperation
                }
                progress = "正在规划片场微调…"
                client.planPatch(config, instruction, baseline.style, baseline.props).also {
                    if (config.canUseTrialLlm) store.refreshTrialQuotaAsync()
                }
            } else intent
            when (val approved = resolveSceneCommand(action, allowRebuild)) {
                null -> {
                    replaceRequest = instruction
                    return@runOperation
                }
                SceneIntent.Rebuild -> {
                    if (!config.llmReady) {
                        report("离线模式 · 已保留片场，请选下方灵感片场或配置在线模型", error = true)
                        return@runOperation
                    }
                    buildJob = currentCoroutineContext().job
                    val preview: suspend (DirectorPreview) -> Unit = { plan ->
                        withContext(Dispatchers.Main.immediate) {
                            if (previewVisible) frame?.awaitGrowth()
                            ensureActive()
                            if (frame == null) brief = plan.label
                            frame = TablePreview(baseline, plan)
                        }
                    }
                    val result = if (retry != null) {
                        progress = "正在补建缺少的物件…"
                        client.retryMissing(config, retry, preview)
                    } else {
                        val image = withContext(Dispatchers.IO) { castFile?.readBytes() }
                        client.buildProgressive(config, instruction, image, baseline.style,
                            useCustomDirection = baseline.customStylePrompt.isNotBlank() || castFile != null || baseline.builtInCastStyle != null,
                            onProgress = { phase ->
                                withContext(Dispatchers.Main.immediate) { progress = phase.label }
                            }, onPreview = preview)
                    }
                    if (config.canUseTrialLlm) store.refreshTrialQuotaAsync()
                    if (result.fallbackReason != null) {
                        report("已保留片场 · ${result.fallbackReason}，请重试或选灵感片场", error = true)
                        return@runOperation
                    }
                    if (previewVisible) frame?.awaitGrowth()
                    currentCoroutineContext().ensureActive()
                    val patched = if (result.draft != null || retry != null) {
                        SceneLayoutPatchOutcome(result.props, result.warnings, result.source)
                    } else autoPatchSceneLayout(
                        context = context,
                        config = config,
                        props = result.props,
                        camera = result.camera,
                        style = result.style,
                        warnings = result.warnings,
                        source = result.source,
                        instruction = instruction,
                        onProgress = { label -> withContext(Dispatchers.Main.immediate) { progress = label } },
                    )
                    if (!store.replaceSceneIfUnchanged(baseline, patched.props, instruction, result.style, result.camera, frame)) {
                        report("片场已更新，请重新提交造景", error = true)
                        return@runOperation
                    }
                    inspection = store.state.value.sceneRevision to patched.warnings
                    pendingModels = result.draft?.let { store.state.value.sceneRevision to it }
                    report(patched.source)
                }
                is SceneIntent.Patch -> {
                    val patch = approved.value
                    val refinement = patch.refineHero?.let { request ->
                        val hero = patch.refinementTarget(baseline.props)
                        val mesh = hero?.model as? Model.CodeMesh
                        if (hero == null || mesh == null) {
                            report("当前片场缺少可改模主体，已保留片场", error = true)
                            return@runOperation
                        }
                        progress = "正在雕琢主体细节…"
                        val result = CodeCadClient().refine(config, mesh.title, mesh.code, request)
                        if (result.model == mesh) {
                            report(result.unchangedNotice(), error = true)
                            return@runOperation
                        }
                        hero.id to result.model
                    }
                    if (store.applyScenePatch(baseline, patch, refinement)) {
                        report(patch.summary)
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

    val voice = rememberVoiceInputController { spoken ->
        if (visible) {
            sceneInput = spoken
            executeScene(spoken)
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
    LaunchedEffect(notice, failed) {
        if (notice.isNotEmpty() && !failed) {
            delay(if (notice.contains("参考图")) 6000 else 2800)
            notice = ""
        }
    }

    if (!visible) return

    val listening = voiceState.status == VoiceStatus.LISTENING || voiceState.status == VoiceStatus.PROCESSING
    val voiceError = voiceState.status == VoiceStatus.ERROR || voiceState.status == VoiceStatus.UNAVAILABLE
    val status = when {
        busy -> progress
        listening || voiceError -> voiceState.message
        failed -> notice
        state.construction?.fullSet == true -> ScenePhase.BUILD.label
        else -> notice
    }
    Column(Modifier.fillMaxWidth().verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val quota = state.trialQuota
        val usbSession by store.headsetSession.collectAsState()
        if (usbSession && store.config.mediaProvider == MediaProvider.VERTEX_PROXY) {
            Text("真机测试 · 个人服务按量计费 · 重启后需重连", color = GlassMuted, fontSize = 15.sp)
        }
        if (advanced && store.config.mediaProvider == MediaProvider.TRIAL && quota?.enabled == true) {
            Control("免费体验 · 造景 ${quota.llmRemaining} · 剧照 ${quota.imageRemaining}",
                fontSize = 14.sp, accentText = GlassMuted, tier = ControlTier.GHOST) { store.requestOpenSettings() }
        }
        Column(Modifier.fillMaxWidth().glassCard(16.dp).padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            AiCommandRow(
                input = sceneInput,
                placeholder = if (state.hasScene) "微调当前片场，或描述一个新场景" else "说你想拍的场景，如“雨夜东方古亭庭院”",
                actionLabel = "造景", busy = busy, listening = listening, voiceState = voiceState,
                allowEmpty = state.castImagePath != null, onVoice = { voice.toggle() },
                onEdit = { sceneInput = it; replaceRequest = null }, onSubmit = { executeScene(sceneInput) }
            )
            replaceRequest?.let { request ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("检测到新场景描述", color = GlassAmber, fontSize = 15.sp)
                    Control("新建并替换", enabled = !busy && !listening, tier = ControlTier.DANGER, fontSize = 15.sp) {
                        executeScene(request, confirmedReplacement = true)
                    }
                    Control("取消", tier = ControlTier.GHOST, fontSize = 15.sp) { replaceRequest = null }
                }
            }
            if (buildJob != null) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(progress, color = GlassCyan, fontSize = 17.sp, modifier = Modifier.weight(1f))
                    if (frame != null && state.hasScene) {
                        Control(if (original) "看预览" else "看原景", fontSize = 16.sp) { original = !original }
                    }
                    Control("取消造景", fontSize = 16.sp, tier = ControlTier.GHOST) {
                        stopBuild("已取消造景，片场未替换")
                    }
                }
                frame?.let { preview ->
                    if (brief.isNotBlank()) Text(brief, color = GlassPaper, fontSize = 16.sp,
                        maxLines = 3, overflow = TextOverflow.Ellipsis)
                    preview.plan.risks.firstOrNull()?.let {
                        Text("拍摄提醒 · $it", color = GlassMuted, fontSize = 15.sp,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    if (preview.plan.label != brief) Text(preview.plan.label, color = GlassMint,
                        fontSize = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            } else if (failed && status == notice) {
                Text(notice, color = GlassAmber, fontSize = 16.sp)
            } else if (status.isNotBlank() && voiceState.status != VoiceStatus.LISTENING) StatusPill(status, accent = when {
                voiceError || (!busy && !listening && failed) -> GlassAmber
                busy || listening -> GlassCyan
                else -> GlassMint
            }, pulsing = busy || listening || state.construction != null, modifier = Modifier.fillMaxWidth())
            if (!busy) pendingModels?.takeIf { it.first == state.sceneRevision }?.let { (_, draft) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("保留已建模型，补建会联网", modifier = Modifier.weight(1f), color = GlassAmber, fontSize = 15.sp)
                    Control("补建缺件（${draft.failures.size}）", fontSize = 15.sp) {
                        executeScene(draft.script, confirmedReplacement = true, retry = draft)
                    }
                }
            }
            if (!busy) inspection?.takeIf { it.first == state.sceneRevision && it.second.isNotEmpty() }?.let { (_, checks) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("生成时发现 ${checks.size} 处待检查", modifier = Modifier.weight(1f),
                        color = GlassAmber, fontSize = 16.sp)
                    Control("收起", fontSize = 15.sp, tier = ControlTier.GHOST) { inspection = null }
                }
                checks.forEach { Text(it, color = GlassPaper, fontSize = 15.sp) }
            }
            if (notice == "已切换片场 · 可按 ↶ 撤销" && status != notice) {
                StatusPill(notice)
            }
        }

        Text("灵感片场", color = GlassPaper, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Style.entries.forEach { style ->
                InspirationCard(style, state.hasScene && state.script == OfflineFilmSets.title(style),
                    enabled = !busy && !listening, modifier = Modifier.weight(1f)) {
                    commitDirection()
                    val baseline = store.state.value
                    runOperation(ScenePhase.BUILD.label) {
                        val applied = withContext(Dispatchers.Default) { store.pickInspiration(style, baseline) }
                        if (applied) {
                            sceneInput = ""
                            replaceRequest = null
                            if (baseline.hasScene) report("已切换片场 · 可按 ↶ 撤销")
                        } else report("片场已更新，请重新选择灵感片场", error = true)
                    }
                }
            }
        }
        if (advanced) {
            val castPath = state.castImagePath
            val castStyle = state.builtInCastStyle ?: state.style
            val preview by produceState<android.graphics.Bitmap?>(null, castStyle, castPath) {
                value = withContext(Dispatchers.IO) {
                    castPath?.let(BitmapFactory::decodeFile)
                        ?: context.assets.open(castStyle.asset("cast")).use(BitmapFactory::decodeStream)
                }
            }
            Column(Modifier.fillMaxWidth().glassCard().padding(horizontal = 10.dp)) {
                Row(Modifier.fillMaxWidth().height(48.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(48.dp, 30.dp).clip(RoundedCornerShape(6.dp)).background(GlassTile)) {
                        preview?.let {
                            Image(it.asImageBitmap(), "定妆照预览", Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                        }
                    }
                    val castLabel = if (castPath != null) "自定义照片" else castStyle.label
                    val styleLabel = if (state.customStylePrompt.isNotBlank()) " · 自定义画风" else ""
                    Text("定妆：$castLabel$styleLabel", color = GlassPaper, fontSize = 15.sp, modifier = Modifier.weight(1f),
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Control(if (castOpen) "人物与画面 ▴" else "人物与画面 ▾", chosen = castOpen, tier = ControlTier.GHOST,
                        fontSize = 15.sp) {
                        if (castOpen) commitDirection()
                        castOpen = !castOpen
                    }
                }
                if (castOpen) {
                    Column(Modifier.padding(bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Control("上传人物照", enabled = !busy, fontSize = 15.sp) {
                                commitDirection()
                                pickerRevision = state.sceneRevision
                                openPicker(castPicker) { report(it, error = true) }
                            }
                            Control("人物样照 · ${castStyle.label} ↻", enabled = !busy, fontSize = 15.sp) {
                                commitDirection()
                                store.selectBuiltInCast(Style.entries[(castStyle.ordinal + 1) % Style.entries.size])
                            }
                            if (castPath != null) {
                                Control("清除人物照", enabled = !busy, fontSize = 15.sp) {
                                    commitDirection()
                                    store.setCastImage(null)
                                }
                            }
                        }
                        SpatialField("描述服装和画面风格（可选）", state.customStylePrompt) {
                            if (!store.isGestureUndoActive(directionGesture)) directionGesture = store.beginGestureUndo()
                            store.setCustomStylePrompt(it, directionGesture)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun CodeCadPropSection(visible: Boolean) {
    val store = LensStageStore
    // Capture the displayed snapshot. A delegated read inside the coroutine would follow later selections.
    val state = store.state.collectAsState().value
    val scope = rememberCoroutineScope()
    val context = LocalContext.current.applicationContext
    val settings = store.config
    val selectedProp = state.subject
    val selectedMesh = selectedProp?.model as? Model.CodeMesh
    val reviewModel = remember(settings) { reviewProvider(settings) }
    var review by remember(state.sceneRevision, state.selected, state.props, settings) { mutableStateOf<MeshReview?>(null) }
    // Keep a suggestion separate from a saved draft. It cannot become a new-object prompt on deselection.
    var reviewDraft by remember(state.sceneRevision, state.selected, state.props, settings) { mutableStateOf<String?>(null) }
    var propInput by rememberSaveable { mutableStateOf("") }
    var advanced by rememberSaveable { mutableStateOf(false) }
    var refineMode by remember(selectedProp?.id) { mutableStateOf(false) }
    var retryInput by remember(state.sceneRevision, selectedProp?.id, selectedMesh, refineMode) { mutableStateOf<String?>(null) }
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

    fun sameReviewTarget(): Boolean {
        val current = store.state.value
        return selectedMesh != null && store.config === settings && state.sceneRevision == current.sceneRevision &&
            current.selected == state.selected && current.props === state.props
    }

    fun reviewMesh() {
        if (reviewModel == null || !sameReviewTarget() || busy || reviewDraft != null) return
        review = null
        runOperation("正在绘制四视角白模…") {
            try {
                val sheet = Shutter.previewReview(context, state)
                if (!sameReviewTarget()) {
                    report("场景或配置已变更，未发送白模", error = true)
                    return@runOperation
                }
                progress = "正在联网复核选中模型…"
                val result = MeshReviewClient().evaluate(settings, sheet)
                if (sameReviewTarget()) review = result
                else report("场景或配置已变更，请重新复核", error = true)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                report("未取得可验证的复核结果，请检查视觉模型和网络。已保留原模型。", error = true)
            }
        }
    }

    fun executeCodeCad(text: String) {
        if (text.isBlank()) return
        val instruction = text.trim()
        val config = store.config
        val baseline = store.state.value
        val fromReview = reviewDraft != null
        val target = baseline.subject?.takeIf { (refineMode || fromReview) && it.model is Model.CodeMesh }
        if (fromReview && (target == null || !sameReviewTarget())) {
            report("复核对象已变化，请重新选中模型", error = true)
            return
        }
        retryInput = text
        runOperation(if (target == null) "正在编译道具…" else "正在修改模型…") {
            val client = CodeCadClient()
            if (target != null) {
                val mesh = target.model as Model.CodeMesh
                val result = client.refine(config, mesh.title, mesh.code, instruction)
                if (result.model == mesh) {
                    report(result.unchangedNotice(), error = true)
                    return@runOperation
                }
                if (store.replaceSelectedModel(baseline, result.model)) {
                    report(result.source)
                } else {
                    report("选中的模型已变更，请重新提交", error = true)
                    return@runOperation
                }
            } else {
                val generated = try {
                    client.generate(config, instruction, propReference, requireGenerated = true)
                } catch (error: CustomMeshUnavailable) {
                    report("未添加道具 · ${error.reason}，请重试或选下方预设", error = true)
                    return@runOperation
                }
                val result = autoRepairSingleMesh(
                    context = context,
                    config = config,
                    client = client,
                    generated = generated,
                    instruction = instruction,
                    onProgress = { label -> withContext(Dispatchers.Main.immediate) { progress = label } },
                )
                if (store.state.value.sceneRevision != baseline.sceneRevision) {
                    report("场次已切换，请重新提交", error = true)
                    return@runOperation
                }
                store.add(result.model)
                report(result.source)
            }
            if (fromReview) reviewDraft = null else propInput = ""
        }
    }

    val voice = rememberVoiceInputController { spoken ->
        if (visible && reviewDraft != null) {
            reviewDraft = spoken
        } else if (visible) {
            propInput = spoken
            executeCodeCad(spoken)
        }
    }
    val voiceState by voice.state.collectAsState()
    val propPicker = rememberReferenceImagePicker(
        pickerId = "prop-reference", onBytesReady = { propReference = it; report("道具参考图已加载") },
        onError = { report(it, error = true) },
    )

    LaunchedEffect(notice, failed) {
        if (notice.isNotEmpty() && !failed) {
            delay(if (notice.contains("参考图")) 6000 else 2800)
            notice = ""
        }
    }

    if (!visible) return

    val listening = voiceState.status == VoiceStatus.LISTENING || voiceState.status == VoiceStatus.PROCESSING
    val voiceError = voiceState.status == VoiceStatus.ERROR || voiceState.status == VoiceStatus.UNAVAILABLE
    val refining = (refineMode || reviewDraft != null) && selectedMesh != null
    val status = when {
        busy -> progress
        listening || voiceError -> voiceState.message
        else -> notice
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        AiCommandRow(
            input = reviewDraft ?: propInput,
            placeholder = if (refining) "说说想怎么修改「${selectedMesh?.title}」" else "说你想造的道具，如“螺旋楼梯”",
            actionLabel = when {
                reviewDraft != null -> "确认改模"
                failed && retryInput == propInput -> "重试"
                refining -> "改模"
                else -> "生成"
            },
            busy = busy, listening = listening, voiceState = voiceState,
            onVoice = { voice.toggle() },
            onEdit = { if (reviewDraft != null) reviewDraft = it else propInput = it },
            onSubmit = { executeCodeCad(reviewDraft ?: propInput) }
        )
        if (reviewDraft != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("确认后只修改「${selectedMesh?.title}」，可先编辑建议。", color = GlassMint,
                    fontSize = 15.sp, modifier = Modifier.weight(1f))
                Control("取消载入", enabled = !busy && !listening, fontSize = 15.sp) { reviewDraft = null }
            }
        }
        if (failed && status == notice) {
            Text(notice, color = GlassAmber, fontSize = 16.sp)
        } else if (status.isNotBlank() && voiceState.status != VoiceStatus.LISTENING) StatusPill(status, accent = when {
            voiceError || (!busy && !listening && failed) -> GlassAmber
            busy || listening -> GlassCyan
            else -> GlassMint
        }, pulsing = busy || listening)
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
                Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Control("上传道具参考图", enabled = !busy, fontSize = 15.sp) { openPicker(propPicker) { report(it, error = true) } }
                        if (propReference != null) Control("清除参考图", enabled = !busy, fontSize = 15.sp) { propReference = null }
                        Control("对话改模", chosen = refining,
                            enabled = selectedMesh != null && reviewDraft == null && !busy && !listening, fontSize = 15.sp) {
                            refineMode = !refining
                        }
                        if (state.developerCodeMode) {
                            Control(if (showCode) "收起源码 ▴" else "查看/编辑源码 ▾", chosen = showCode,
                                enabled = selectedMesh != null, fontSize = 15.sp) { showCode = !showCode }
                        }
                    }
                    if (selectedMesh != null) {
                        if (reviewModel == null) {
                            Text("复核需使用内置免费体验 / Vertex 代理，或在设置中填写 DeepSeek 官方直连 LLM Key（基址 https://api.deepseek.com）。",
                                color = GlassMuted, fontSize = 15.sp)
                        } else {
                            val viaNotice = if (settings.llmKey.isNotBlank()) {
                                "点击后用当前 LLM Key 直连 DeepSeek，向 $reviewModel 发送全场四视角白模图，复核「${selectedMesh.title}」。仅本次使用，可能计费。载入建议后须手动确认改模。"
                            } else {
                                "点击后通过体验/代理向 $reviewModel 发送全场四视角白模图，复核「${selectedMesh.title}」。载入建议后须手动确认改模。"
                            }
                            Text(viaNotice, color = GlassMuted, fontSize = 15.sp)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Control("联网复核白模", enabled = !busy && !listening && reviewDraft == null,
                                    fontSize = 15.sp) { reviewMesh() }
                                review?.suggestion?.takeIf { it.isNotBlank() }?.let { suggestion ->
                                    Control("载入改模建议", enabled = !busy && !listening && reviewDraft == null,
                                        fontSize = 15.sp) {
                                        if (sameReviewTarget()) {
                                            reviewDraft = suggestion
                                            report("")
                                        }
                                    }
                                }
                            }
                            review?.let { result ->
                                Text(result.finding, color = GlassPaper, fontSize = 16.sp)
                                if (result.suggestion.isNotBlank()) Text("建议 · ${result.suggestion}",
                                    color = GlassMint, fontSize = 16.sp)
                            }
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
                            val baseline = state
                            runOperation("正在编译源码…") {
                                val (model) = withContext(Dispatchers.Default) {
                                    CodeCadEngine.compileToModel(selectedMesh.title, draft)
                                }
                                if (store.replaceSelectedModel(baseline, model)) {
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
private fun AiCommandRow(
    input: String,
    placeholder: String,
    actionLabel: String,
    busy: Boolean,
    listening: Boolean,
    voiceState: VoiceUiState,
    allowEmpty: Boolean = false,
    onVoice: () -> Unit,
    onEdit: (String) -> Unit,
    onSubmit: () -> Unit
) {
    val focus = remember { FocusRequester() }
    val shape = RoundedCornerShape(12.dp)
    val interactions = remember { MutableInteractionSource() }
    val displayed = voiceState.partialText.takeIf { listening && it.isNotEmpty() } ?: input
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Control(if (listening) "停止" else "🎙 语音", chosen = listening, enabled = !busy,
            accentText = GlassCyan.takeIf { listening }, minHeight = 48.dp, hapticType = HapticStrong, onClick = onVoice)
        BasicTextField(
            value = displayed,
            onValueChange = onEdit,
            singleLine = true,
            readOnly = busy || listening,
            modifier = Modifier.weight(1f).height(48.dp).clip(shape)
                .background(Color(0xE60B0B0E)).border(1.dp, GlassTileBorder, shape)
                .focusRequester(focus)
                .spatialHoverEffect(SpatialHoverStyle.Highlight, enabled = !busy && !listening)
                .controllerHapticFeedback(type = HapticPress, interactionSource = interactions),
            interactionSource = interactions,
            textStyle = TextStyle(color = GlassPaper, fontSize = 17.sp),
            cursorBrush = SolidColor(GlassMint),
            decorationBox = { field ->
                Box(Modifier.fillMaxSize().padding(horizontal = 13.dp), contentAlignment = Alignment.CenterStart) {
                    if (displayed.isEmpty()) Text(placeholder, color = GlassMuted, fontSize = 17.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    field()
                }
            }
        )
        Control(actionLabel, enabled = !busy && !listening, fontSize = 18.sp, minHeight = 48.dp,
            horizontalPadding = 20.dp, hapticType = HapticStrong, tier = ControlTier.PRIMARY) {
            if (input.isBlank() && !allowEmpty) focus.requestFocus() else onSubmit()
        }
    }
    if (voiceState.status == VoiceStatus.LISTENING) {
        StatusPill(voiceState.message, accent = GlassCyan, modifier = Modifier.fillMaxWidth(),
            audioLevel = voiceState.audioLevel)
    }
}

private fun openPicker(picker: androidx.activity.result.ActivityResultLauncher<String>?, onError: (String) -> Unit) {
    try {
        if (picker != null) picker.launch("image/*") else onError("当前窗口无法打开选图器")
    } catch (_: ActivityNotFoundException) {
        onError("系统未安装选图器")
    }
}

@Composable
private fun InspirationCard(style: Style, selected: Boolean, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val assets = LocalContext.current.assets
    val image = remember(style) {
        assets.open("inspiration/${style.folder}.jpg").use(BitmapFactory::decodeStream).asImageBitmap()
    }
    val title = when (style) {
        Style.RAIN -> "雨夜庭院"
        Style.NEON -> "霓虹长街"
        Style.SUN -> "落日山城"
    }
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier.clip(shape).background(Color(0xE0111114))
            .border(if (selected) 1.5.dp else 1.dp, if (selected) GlassMint else GlassTileBorder, shape)
            .spatialClickable(enabled = enabled, onClick = onClick)
    ) {
        Image(image, null, Modifier.fillMaxWidth().height(102.dp), contentScale = ContentScale.Crop)
        Column(Modifier.fillMaxWidth().padding(horizontal = 9.dp, vertical = 7.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, color = if (selected) GlassMint else GlassPaper,
                fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

private data class SceneLayoutPatchOutcome(
    val props: List<Prop>,
    val warnings: List<String>,
    val source: String,
)

private fun focusOf(props: List<Prop>): V3 {
    val target = props.firstOrNull { it.lamp == null && it.buildRole == BuildRole.HERO }
        ?: props.firstOrNull { it.lamp == null && it.buildRole != BuildRole.SHELL }
    return target?.let { propBounds(it).center } ?: V3()
}

private suspend fun autoRepairSingleMesh(
    context: Context,
    config: AiSettings,
    client: CodeCadClient,
    generated: CodeCadResult,
    instruction: String,
    onProgress: suspend (String) -> Unit,
): CodeCadResult {
    if (reviewProvider(config) == null) return generated
    return try {
        onProgress("正在视觉复核模型…")
        val reviewer = MeshReviewClient()
        val beforeSheet = Shutter.previewModelReview(context, generated.model)
        val beforeReview = reviewer.evaluateScored(config, beforeSheet, instruction)
        if (!shouldTriggerAutoRepair(beforeReview)) return generated
        onProgress("正在按视觉复核优化模型…")
        val repaired = client.repairWithVisualFeedback(config, generated.model.title, generated.model.code, beforeReview)
            ?: return generated
        if (repaired.model == generated.model) return generated
        onProgress("正在复核修复结果…")
        val afterSheet = Shutter.previewModelReview(context, repaired.model)
        val afterReview = reviewer.evaluateScored(config, afterSheet, instruction)
        if (shouldAcceptRepair(beforeReview, afterReview)) {
            repaired.copy(source = "${repaired.source} · 视觉自检 ${beforeReview.score.toInt()}→${afterReview.score.toInt()}")
        } else generated
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        generated
    }
}

private suspend fun autoPatchSceneLayout(
    context: Context,
    config: AiSettings,
    props: List<Prop>,
    camera: CameraSetup?,
    style: Style,
    warnings: List<String>,
    source: String,
    instruction: String,
    onProgress: suspend (String) -> Unit,
): SceneLayoutPatchOutcome {
    val fallback = SceneLayoutPatchOutcome(props, warnings, source)
    if (reviewProvider(config) == null || camera == null) return fallback
    if (props.count { it.lamp == null && it.buildRole != BuildRole.SHELL } < 2) return fallback
    return try {
        onProgress("正在视觉复核整场布局…")
        val reviewer = MeshReviewClient()
        val beforeSheet = Shutter.previewLayoutReview(context, props, camera, style)
        val beforeReview = reviewer.evaluateLayout(config, beforeSheet, props, instruction)
        if (!shouldTriggerLayoutPatch(beforeReview)) return fallback
        val patchedProps = ScenePatch(updates = beforeReview.updates).apply(props)
        checkLayoutAdjustment(props, patchedProps)
        val beforeInspect = inspectBlocking(props, directionIntents(props), camera, focusOf(props))
        val afterInspect = inspectBlocking(patchedProps, directionIntents(patchedProps), camera, focusOf(patchedProps))
        if (afterInspect.any { it !in beforeInspect }) return fallback
        onProgress("正在校验布局微调效果…")
        val afterSheet = Shutter.previewLayoutReview(context, patchedProps, camera, style)
        val afterReview = reviewer.evaluateLayout(config, afterSheet, patchedProps, instruction)
        if (shouldAcceptLayoutPatch(beforeReview.score, afterReview.score, beforeInspect.size, afterInspect.size)) {
            SceneLayoutPatchOutcome(
                props = patchedProps,
                warnings = (warnings - beforeInspect.toSet() + afterInspect).distinct(),
                source = "$source · 布局自检 ${beforeReview.score.toInt()}→${afterReview.score.toInt()}",
            )
        } else fallback
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        fallback
    }
}
