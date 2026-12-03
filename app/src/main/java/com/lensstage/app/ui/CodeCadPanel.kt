package com.lensstage.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lensstage.app.ai.CodeCadClient
import com.lensstage.app.domain.CodeCadEngine
import com.lensstage.app.domain.CompileReport
import com.lensstage.app.domain.Model
import com.lensstage.app.state.LensStageStore
import com.pico.spatial.ui.design.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

@Composable
internal fun CodeCadPanel() {
    val store = LensStageStore
    val state by store.state.collectAsState()
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    val selectedCodeMesh = state.subject.model as? Model.CodeMesh
    var refineMode by remember(selectedCodeMesh != null) { mutableStateOf(selectedCodeMesh != null) }
    var prompt by remember { mutableStateOf(CodeCadClient.PRESETS[1].prompt) }
    var activeCode by remember(selectedCodeMesh?.code) { mutableStateOf(selectedCodeMesh?.code ?: "") }
    var activeStats by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var showCode by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }

    fun formatStats(report: CompileReport): String =
        String.format(
            Locale.ROOT,
            "%d 顶点 · %d 三角面 · %d 批次 · %.2f ms",
            report.vertexCount, report.triangleCount, report.parts.size, report.compileMillis
        )

    // Sync stats when selecting an already-compiled CodeMesh on stage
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

    Column(
        Modifier.fillMaxWidth().glassCard().padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Mode switcher banner when selected prop is a CodeMesh
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Control("新建空投", chosen = !refineMode, fontSize = 17.sp, horizontalPadding = 11.dp) {
                    refineMode = false
                }
                if (selectedCodeMesh != null) {
                    Control(
                        "对话改模 · ${selectedCodeMesh.title}",
                        chosen = refineMode,
                        fontSize = 17.sp,
                        horizontalPadding = 11.dp
                    ) {
                        refineMode = true
                    }
                }
            }
            Text("Code-to-Mesh", color = GlassMint, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        }

        Text(
            if (refineMode && selectedCodeMesh != null) "修改指令（如：把灯笼改成青蓝色，整体加高 20%）"
            else "造物描述（支持自由曲面、阵列与自定义材质）",
            color = GlassMuted,
            fontSize = 16.sp
        )
        BasicTextField(
            value = prompt,
            onValueChange = { prompt = it },
            modifier = Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(GlassTile)
                .border(1.dp, GlassTileBorder, RoundedCornerShape(10.dp))
                .padding(10.dp),
            singleLine = true,
            textStyle = TextStyle(color = GlassPaper, fontSize = 19.sp)
        )

        // 4 showcase presets — each runs real CodeCadEngine.compile() on click
        Row(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
            CodeCadClient.PRESETS.forEach { preset ->
                Control(
                    preset.shortLabel,
                    chosen = selectedCodeMesh?.title == preset.title,
                    fontSize = 17.sp,
                    horizontalPadding = 11.dp
                ) {
                    if (!busy) {
                        busy = true
                        scope.launch {
                            try {
                                val (model, report) = withContext(Dispatchers.Default) {
                                    CodeCadEngine.compileToModel(preset.title, preset.code)
                                }
                                store.add(model)
                                prompt = preset.prompt
                                activeCode = model.code
                                activeStats = "${model.title} · ${formatStats(report)}"
                                status = "已代码编译空投「${model.title}」"
                                refineMode = true
                            } catch (e: Exception) {
                                status = "编译失败: ${e.message ?: "未知错误"}"
                            } finally {
                                busy = false
                            }
                        }
                    }
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            val actionLabel = when {
                busy -> "编译中…"
                refineMode && selectedCodeMesh != null -> "应用改模"
                else -> "生成空投"
            }
            Control(actionLabel, chosen = true, fontSize = 18.sp, horizontalPadding = 13.dp) {
                if (!busy && prompt.isNotBlank()) {
                    busy = true
                    val cfg = store.config
                    val inst = prompt.trim()
                    val editingId = state.subject.id
                    val editingMesh = selectedCodeMesh
                    val isRefine = refineMode && editingMesh != null
                    scope.launch {
                        try {
                            val res = if (isRefine) {
                                CodeCadClient().refine(cfg, editingMesh!!.title, editingMesh.code, inst)
                            } else {
                                CodeCadClient().generate(ctx, cfg, inst)
                            }
                            if (isRefine) {
                                store.replaceModel(editingId, res.model)
                            } else {
                                store.add(res.model)
                                refineMode = true
                            }
                            activeCode = res.model.code
                            activeStats = "${res.model.title} · ${formatStats(res.report)}"
                            status = "${res.source} · ${res.model.title}"
                        } catch (e: Exception) {
                            status = "造物失败: ${e.message ?: "未知错误"}"
                        } finally {
                            busy = false
                        }
                    }
                }
            }

            if (activeCode.isNotBlank()) {
                Control(
                    if (showCode) "收起源码" else "查看源码",
                    chosen = showCode,
                    fontSize = 18.sp,
                    horizontalPadding = 12.dp
                ) {
                    showCode = !showCode
                }
            }
        }

        if (activeStats.isNotBlank()) {
            Text(activeStats, color = GlassMint, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        }
        if (status.isNotBlank()) {
            Text(status, color = Color.White, fontSize = 16.sp)
        }

        if (showCode && activeCode.isNotBlank()) {
            Box(
                Modifier.fillMaxWidth()
                    .heightIn(min = 120.dp, max = 210.dp)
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
