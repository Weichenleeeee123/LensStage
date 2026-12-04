package com.lensstage.app.ui

import android.content.ActivityNotFoundException
import android.graphics.BitmapFactory
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.ui.graphics.Color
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
import com.lensstage.app.ai.SceneBlueprintClient
import com.lensstage.app.ai.ScenePhase
import com.lensstage.app.ai.OfflineFilmSets
import com.lensstage.app.domain.CodeCadEngine
import com.lensstage.app.domain.CompileReport
import com.lensstage.app.domain.Model
import com.lensstage.app.domain.SceneEdit
import com.lensstage.app.domain.SceneIntent
import com.lensstage.app.domain.sceneHero
import com.lensstage.app.domain.Style
import com.lensstage.app.domain.VoiceStatus
import com.lensstage.app.platform.rememberVoiceInputController
import com.lensstage.app.state.LensStageStore
import com.pico.spatial.ui.design.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

private enum class AiMode { SCENE, CODECAD }

@Composable
internal fun AiDirectorPanel() {
    val store = LensStageStore
    val state by store.state.collectAsState()
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    val selectedCodeMesh = state.subject.model as? Model.CodeMesh
    var aiMode by rememberSaveable { mutableStateOf(AiMode.SCENE) }
    var refineMode by remember { mutableStateOf(false) }

    var sceneScript by rememberSaveable { mutableStateOf(state.script) }
    var cadPrompt by rememberSaveable { mutableStateOf(CodeCadClient.PRESETS[1].prompt) }
    var refBytes by remember { mutableStateOf<ByteArray?>(null) }
    var activeCode by remember(selectedCodeMesh?.code) { mutableStateOf(selectedCodeMesh?.code ?: "") }
    var activeStats by remember { mutableStateOf("") }
    var statusMsg by remember { mutableStateOf("支持语音或文字口令 · 未填 Key 自动离线演练") }
    var showCode by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var scenePhase by remember { mutableStateOf<ScenePhase?>(null) }

    fun formatStats(report: CompileReport): String = String.format(
        Locale.ROOT,
        "%d 顶点 · %d 三角面 · %d 批次 · %.2f ms",
        report.vertexCount, report.triangleCount, report.parts.size, report.compileMillis
    )

    LaunchedEffect(selectedCodeMesh) {
        if (selectedCodeMesh != null) {
            activeCode = selectedCodeMesh.code
            val vCount = selectedCodeMesh.parts.sumOf { it.positions.size / 3 }
            val tCount = selectedCodeMesh.parts.sumOf { it.indices.size / 3 }
            if (activeStats.isBlank()) {
                activeStats = "${selectedCodeMesh.title} · $vCount 顶点 · $tCount 三角面 · ${selectedCodeMesh.parts.size} 批次"
            }
        }
    }

    fun executeScene(text: String, preset: Style? = null) {
        if (busy || (preset == null && text.isBlank() && refBytes == null)) return
        busy = true
        val trimmed = text.trim()
        val image = refBytes
        val baseline = store.state.value
        val config = store.config
        scope.launch {
            try {
                val client = SceneBlueprintClient()
                val intent = if (preset != null || trimmed.isEmpty()) SceneIntent.Rebuild
                    else SceneEdit.intent(trimmed, baseline.props, baseline.selected)
                val action = if (intent == SceneIntent.AskOnline) {
                    statusMsg = "正在规划片场微调…"
                    client.planPatch(config, trimmed, baseline.style, baseline.props)
                } else intent
                when (action) {
                    SceneIntent.Rebuild -> {
                        scenePhase = if (preset == null) ScenePhase.PLAN else ScenePhase.BUILD
                        val res = if (preset == null) {
                            client.build(ctx, config, trimmed, image, baseline.style) { phase ->
                                withContext(Dispatchers.Main.immediate) { scenePhase = phase }
                            }
                        } else withContext(Dispatchers.Default) { OfflineFilmSets.build(preset) }
                        store.applyBlueprint(res.props, trimmed, res.style, res.camera)
                        statusMsg = "${res.source} · ${res.props.size} 件道具已布景"
                    }
                    is SceneIntent.Patch -> {
                        val patch = action.value
                        var refineNote: String? = null
                        val refinement = patch.refineHero?.let { instruction ->
                            val hero = sceneHero(baseline.props)
                            val mesh = hero?.model as? Model.CodeMesh
                            if (hero == null || mesh == null) {
                                refineNote = "当前片场缺少可改模主体"
                                null
                            } else {
                                statusMsg = "正在雕琢主体细节…"
                                val result = CodeCadClient().refine(config, mesh.title, mesh.code, instruction)
                                if (result.model == mesh) refineNote = result.source
                                hero.id to result.model
                            }
                        }
                        statusMsg = if (store.applyScenePatch(baseline, patch, refinement)) {
                            listOfNotNull(patch.summary, refineNote).joinToString(" · ")
                        } else "片场已更新，请重新提交微调"
                    }
                    SceneIntent.AskOnline -> error("微调方案缺失")
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                statusMsg = "片场操作失败 · ${e.message ?: "未知错误"}"
            } finally {
                scenePhase = null
                busy = false
            }
        }
    }

    fun executeCodeCad(text: String) {
        if (busy || text.isBlank()) return
        busy = true
        val cfg = store.config
        val inst = text.trim()
        val editingId = state.subject.id
        val editingMesh = selectedCodeMesh
        val isRefine = refineMode && editingMesh != null
        scope.launch {
            try {
                val res = if (isRefine) {
                    CodeCadClient().refine(cfg, editingMesh!!.title, editingMesh.code, inst)
                } else {
                    CodeCadClient().generate(ctx, cfg, inst, refBytes)
                }
                if (isRefine) {
                    store.replaceModel(editingId, res.model)
                } else {
                    store.add(res.model)
                }
                activeCode = res.model.code
                activeStats = "${res.model.title} · ${formatStats(res.report)}"
                statusMsg = "${res.source} · ${res.model.title}"
            } catch (e: Exception) {
                statusMsg = "造物失败: ${e.message ?: "未知错误"}"
            } finally {
                busy = false
            }
        }
    }

    val voiceController = rememberVoiceInputController { spoken ->
        if (aiMode == AiMode.SCENE) {
            sceneScript = spoken
            executeScene(spoken)
        } else {
            cadPrompt = spoken
            executeCodeCad(spoken)
        }
    }
    val voiceState by voiceController.state.collectAsState()

    val picker = rememberReferenceImagePicker(
        onBytesReady = {
            refBytes = it
            statusMsg = "参考图已加载"
        },
        onError = { msg -> statusMsg = msg }
    )

    val listening = voiceState.status == VoiceStatus.LISTENING || voiceState.status == VoiceStatus.PROCESSING
    val activeInput = if (aiMode == AiMode.SCENE) sceneScript else cadPrompt

    Column(
        Modifier.fillMaxWidth().glassCard(16.dp).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Mode switcher row
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Control("生成整套片场", chosen = aiMode == AiMode.SCENE, fontSize = 17.sp, horizontalPadding = 14.dp) {
                    aiMode = AiMode.SCENE
                }
                Control("追加定制道具", chosen = aiMode == AiMode.CODECAD && !refineMode, fontSize = 17.sp, horizontalPadding = 14.dp) {
                    aiMode = AiMode.CODECAD
                    refineMode = false
                }
            }
            if (selectedCodeMesh != null) {
                Control(
                    text = "对话改模 · ${selectedCodeMesh.title}",
                    chosen = aiMode == AiMode.CODECAD && refineMode,
                    fontSize = 15.sp,
                    horizontalPadding = 11.dp
                ) {
                    val wasCad = aiMode == AiMode.CODECAD
                    aiMode = AiMode.CODECAD
                    refineMode = if (wasCad) !refineMode else true
                }
            }
        }

        // Core command bar: Large Voice Mic + Single-line Text Input + Primary Execute
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier
                    .height(50.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (listening) Color(0xFF285549) else GlassTile)
                    .border(
                        width = if (listening) 2.dp else 1.dp,
                        color = if (listening) GlassMint else GlassTileBorder,
                        shape = RoundedCornerShape(14.dp)
                    )
                    .spatialClickable(hapticType = HapticStrong) { voiceController.toggle() }
                    .padding(horizontal = 14.dp),
                contentAlignment = Alignment.Center
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    if (listening) {
                        PulsingDot(GlassMint, active = true, size = 10.dp)
                        Text("停止", color = GlassMint, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                    } else {
                        Text("🎙 语音", color = GlassPaper, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }

            BasicTextField(
                value = if (listening && voiceState.partialText.isNotEmpty()) voiceState.partialText else activeInput,
                onValueChange = { next ->
                    if (aiMode == AiMode.SCENE) sceneScript = next else cadPrompt = next
                },
                modifier = Modifier
                    .weight(1f)
                    .height(50.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xD0192529))
                    .border(1.dp, GlassTileBorder, RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 12.dp),
                singleLine = true,
                textStyle = TextStyle(color = GlassPaper, fontSize = 17.sp)
            )

            Box(
                Modifier
                    .height(50.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (busy) Color(0xFF396356) else GlassMint)
                    .spatialClickable(enabled = !busy, hapticType = HapticStrong) {
                        if (aiMode == AiMode.SCENE) executeScene(sceneScript) else executeCodeCad(cadPrompt)
                    }
                    .padding(horizontal = 18.dp),
                contentAlignment = Alignment.Center
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    if (busy) PulsingDot(GlassInk, active = true, size = 9.dp)
                    Text(
                        when {
                            busy && aiMode == AiMode.SCENE -> "布景中"
                            busy -> "编译中"
                            aiMode == AiMode.CODECAD && refineMode && selectedCodeMesh != null -> "改模"
                            aiMode == AiMode.SCENE -> "生成"
                            else -> "追加"
                        },
                        color = GlassInk,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        // Fixed status pill (prevents layout jitter)
        val progressLabel = scenePhase?.label ?: ScenePhase.BUILD.label.takeIf { state.construction?.fullSet == true }
        val pillText = when {
            progressLabel != null -> progressLabel
            voiceState.message.isNotBlank() &&
                (voiceState.status != VoiceStatus.IDLE || statusMsg.startsWith("支持语音")) -> voiceState.message
            else -> statusMsg
        }
        val pillAccent = when (voiceState.status) {
            VoiceStatus.UNAVAILABLE, VoiceStatus.ERROR -> Color(0xFFF6C270)
            VoiceStatus.LISTENING, VoiceStatus.PROCESSING -> GlassMint
            else -> GlassMint
        }
        StatusPill(
            text = pillText,
            accent = pillAccent,
            pulsing = listening || busy || state.construction != null,
            modifier = Modifier.fillMaxWidth()
        )

        // Bottom mode-specific visual controls
        if (aiMode == AiMode.SCENE) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Style.entries.forEach { style ->
                    val selected = state.style == style
                    val thumb = remember(style) {
                        ctx.assets.open(style.asset("cast")).use(BitmapFactory::decodeStream)
                    }
                    Row(
                        Modifier
                            .weight(1f)
                            .height(58.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (selected) Color(0xFF284840) else GlassTile)
                            .border(
                                width = if (selected) 2.dp else 1.dp,
                                color = if (selected) GlassMint else GlassTileBorder,
                                shape = RoundedCornerShape(12.dp)
                            )
                            .spatialClickable(enabled = !busy) {
                                val script = OfflineFilmSets.title(style)
                                sceneScript = script
                                executeScene(script, preset = style)
                            }
                            .padding(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Image(
                            thumb.asImageBitmap(),
                            null,
                            Modifier.size(64.dp, 46.dp).clip(RoundedCornerShape(8.dp)),
                            contentScale = ContentScale.Crop
                        )
                        Text(
                            OfflineFilmSets.title(style),
                            color = if (selected) GlassMint else GlassPaper,
                            fontSize = 15.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val card = remember(state.style, refBytes) {
                    refBytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
                        ?: ctx.assets.open(state.style.asset("cast")).use(BitmapFactory::decodeStream)
                }
                Image(
                    card.asImageBitmap(),
                    "参考图",
                    Modifier.size(84.dp, 46.dp).clip(RoundedCornerShape(8.dp)),
                    contentScale = ContentScale.Crop
                )
                Control(if (refBytes == null) "选参考图" else "换参考图", fontSize = 15.sp, horizontalPadding = 12.dp) {
                    try {
                        if (picker != null) picker.launch("image/*") else statusMsg = "当前窗口无法打开选图器"
                    } catch (_: ActivityNotFoundException) {
                        statusMsg = "系统未安装选图器"
                    }
                }
                Control(
                    text = if (refBytes == null) "用定妆卡" else "清除参考图",
                    chosen = refBytes != null,
                    fontSize = 15.sp,
                    horizontalPadding = 12.dp
                ) {
                    refBytes = if (refBytes != null) null else ctx.assets.open(state.style.asset("cast")).use { it.readBytes() }
                }
            }
        } else {
            // 4 real-compiled Code-to-Mesh showcase presets
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                CodeCadClient.PRESETS.forEach { preset ->
                    Box(Modifier.weight(1f)) {
                        Control(
                            text = preset.shortLabel,
                            chosen = selectedCodeMesh?.title == preset.title,
                            fontSize = 15.sp,
                            horizontalPadding = 8.dp,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            if (!busy) {
                                busy = true
                                scope.launch {
                                    try {
                                        val (model, report) = withContext(Dispatchers.Default) {
                                            CodeCadEngine.compileToModel(preset.title, preset.code)
                                        }
                                        store.add(model)
                                        cadPrompt = preset.prompt
                                        activeCode = model.code
                                        activeStats = "${model.title} · ${formatStats(report)}"
                                        statusMsg = "已追加「${model.title}」"
                                        refineMode = false
                                    } catch (e: Exception) {
                                        statusMsg = "编译失败: ${e.message ?: "未知错误"}"
                                    } finally {
                                        busy = false
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    activeStats.ifBlank { "选上方示范一键编译，或说出想造的 3D 物件" },
                    color = GlassMint,
                    fontSize = 14.sp,
                    style = MonoNumStyle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (activeCode.isNotBlank()) {
                    Control(
                        text = if (showCode) "收起源码 ▴" else "查看源码 ▾",
                        chosen = showCode,
                        fontSize = 14.sp,
                        horizontalPadding = 11.dp
                    ) { showCode = !showCode }
                }
            }

            AnimatedVisibility(visible = showCode && activeCode.isNotBlank()) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 96.dp, max = 145.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xD80A1114))
                        .border(1.dp, GlassSectionBorder, RoundedCornerShape(10.dp))
                        .verticalScroll(rememberScrollState())
                        .horizontalScroll(rememberScrollState())
                        .padding(10.dp)
                ) {
                    Text(
                        activeCode.trim(),
                        color = Color(0xFFD5F6E8),
                        fontSize = 13.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
        }
    }
}
