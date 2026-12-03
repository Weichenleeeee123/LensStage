package com.lensstage.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lensstage.app.state.ExportResult
import com.lensstage.app.state.LensStageStore
import com.lensstage.app.state.StoryboardExporter
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.platform.containers.LocalSpatialNavigator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

@Composable
fun StoryboardPanel(slot: Int) {
    val state by LensStageStore.state.collectAsState()
    val frames = state.board.filter { (it.number - 1) % 3 == slot }
    val ctx = LocalContext.current
    val nav = LocalSpatialNavigator.current
    val scope = rememberCoroutineScope()
    // On a fresh app launch, restore successive neighbours after their placement anchor exists.
    LaunchedEffect(Unit) {
        if (slot < 2 && state.board.any { (it.number - 1) % 3 == slot + 1 })
            nav.openWindowContainer(com.lensstage.app.boardId(slot + 1), tag = "wall")
    }
    var index by remember(frames.lastOrNull()?.id) { mutableIntStateOf(frames.lastIndex.coerceAtLeast(0)) }
    val frame = frames.getOrNull(index)
    var guide by remember(frame?.id) { mutableStateOf(false) }
    var endFrame by remember(frame?.id) { mutableStateOf(false) }
    var showPrompt by remember(frame?.id) { mutableStateOf(false) }
    var exporting by remember(frame?.id) { mutableStateOf(false) }
    var exported by remember(frame?.id) { mutableStateOf<ExportResult?>(null) }
    var notice by remember(frame?.id) { mutableStateOf("") }

    Column(
        Modifier.fillMaxSize().glassPanel(22.dp).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (frame == null) {
            Text("定妆参考   /   " + state.style.label, color = Color.White, fontSize = 28.sp)
            val reference = remember(state.style) {
                ctx.assets.open(state.style.asset("cast")).use(BitmapFactory::decodeStream)
            }
            Image(
                reference.asImageBitmap(),
                state.style.label,
                Modifier.fillMaxWidth().weight(1f),
                contentScale = ContentScale.Fit
            )
            Text("拍摄或录制运镜后在这里查看剧照、提示词与导出分镜包", color = Color.LightGray, fontSize = 18.sp)
            return@Column
        }

        val motion = frame.motion
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    String.format(Locale.ROOT, "镜头 %02d  ·  %d mm", frame.number, frame.focal),
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    fontSize = 24.sp
                )
                if (motion != null) {
                    Box(
                        Modifier.clip(RoundedCornerShape(8.dp))
                            .background(Color(0xA0284643))
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                    ) {
                        Text(
                            "${motion.analysis.summaryZh} · ${String.format(Locale.ROOT, "%.1fs", motion.analysis.durationSeconds)}",
                            color = Color(0xFFB8EAD4),
                            fontSize = 15.sp,
                            maxLines = 1
                        )
                    }
                }
            }
            val activeSource = if (motion != null && endFrame) motion.endSource else frame.source
            Text(activeSource, color = Color(0xffb8ead4), fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }

        if (showPrompt) {
            val previewText = remember(frame.id, motion?.analysis?.promptZh, frame.prompt) {
                StoryboardExporter.buildPromptText(frame, state.props, exported?.files.orEmpty())
            }
            Column(
                Modifier.fillMaxWidth().weight(1f)
                    .glassCard(12.dp)
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    previewText,
                    color = Color(0xFFF1F1E9),
                    fontSize = 15.sp,
                    modifier = Modifier.weight(1f).verticalScroll(rememberScrollState())
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Control("复制提示词") {
                        val clipboard = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText("LensStage Prompt", previewText))
                        notice = "已复制中英文提示词"
                    }
                    exported?.let { res ->
                        Text(
                            "路径: ${res.displayPath}",
                            color = Color(0xFFB8EAD4),
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        } else {
            val path = if (motion != null && endFrame) {
                if (guide || motion.endImage == null) motion.endGuide.absolutePath else motion.endImage
            } else {
                if (guide || frame.image == null) frame.guide.absolutePath else frame.image
            }
            val picture by produceState<android.graphics.Bitmap?>(null, path) {
                value = withContext(Dispatchers.IO) {
                    fun stream() = if (path.startsWith("asset:")) ctx.assets.open(path.removePrefix("asset:"))
                    else File(path).inputStream()
                    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    stream().use { BitmapFactory.decodeStream(it, null, opts) }
                    opts.inJustDecodeBounds = false
                    opts.inSampleSize = 1
                    while (opts.outWidth / opts.inSampleSize > 1280) opts.inSampleSize *= 2
                    stream().use { BitmapFactory.decodeStream(it, null, opts) }
                }
            }
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                picture?.let {
                    Image(it.asImageBitmap(), frame.style.label, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                }
            }
        }

        if (notice.isNotBlank()) {
            Text(
                notice,
                color = Color(0xFFB8EAD4),
                fontSize = 14.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Control(if (guide) "看剧照" else "看白模", guide, fontSize = 18.sp, horizontalPadding = 11.dp) {
                showPrompt = false
                guide = !guide
            }
            if (motion != null) {
                Control(if (endFrame) "尾帧" else "首帧", endFrame, fontSize = 18.sp, horizontalPadding = 11.dp) {
                    showPrompt = false
                    endFrame = !endFrame
                }
            }
            Control("提示词", showPrompt, fontSize = 18.sp, horizontalPadding = 11.dp) { showPrompt = !showPrompt }
            Control(if (exporting) "导出中…" else "导出包", exported != null, fontSize = 18.sp, horizontalPadding = 11.dp) {
                if (!exporting) {
                    exporting = true
                    val snapProps = state.props
                    scope.launch {
                        try {
                            val res = withContext(Dispatchers.IO) {
                                StoryboardExporter.export(ctx, frame, snapProps)
                            }
                            exported = res
                            notice = "已导出 ${res.files.size} 个文件: ${res.displayPath}"
                        } catch (e: Exception) {
                            notice = "导出失败: ${e.message ?: "未知错误"}"
                        } finally {
                            exporting = false
                        }
                    }
                }
            }
            if (frames.size > 1) {
                Control("‹", fontSize = 18.sp, horizontalPadding = 11.dp) { index = Math.floorMod(index - 1, frames.size) }
                Control("›", fontSize = 18.sp, horizontalPadding = 11.dp) { index = (index + 1) % frames.size }
            }
        }
    }
}
