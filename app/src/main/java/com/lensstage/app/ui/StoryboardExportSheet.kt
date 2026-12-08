package com.lensstage.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lensstage.app.domain.Still
import com.lensstage.app.state.ExportShotSummary
import com.lensstage.app.state.LanExportServer
import com.lensstage.app.state.SetState
import com.lensstage.app.state.StoryboardExporter
import com.pico.spatial.ui.design.Text
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

internal data class TransferPack(
    val title: String,
    val zip: File,
    val manifest: File?,
    val prompts: String,
    val shots: List<ExportShotSummary>,
)

private enum class ExportScope { SCENE, SHOT }

private class StoryboardExportControls(
    private val context: Context,
    private val coroutineScope: CoroutineScope,
    private val scene: SetState,
    private val frame: Still,
    initialScope: ExportScope,
) {
    var selected by mutableStateOf(initialScope)
        private set
    var busy by mutableStateOf(false)
        private set
    var pack by mutableStateOf<TransferPack?>(null)
        private set
    var problem by mutableStateOf(false)
        private set

    fun select(next: ExportScope) {
        if (busy || (selected == next && pack != null)) return
        selected = next
        pack = null
        busy = true
        problem = false
        coroutineScope.launch {
            try {
                pack = withContext(Dispatchers.IO) {
                    when (next) {
                        ExportScope.SCENE -> {
                            val result = StoryboardExporter.exportScenePack(context, scene)
                            TransferPack(result.title, result.zip, result.manifest, result.promptText, result.shots)
                        }
                        ExportScope.SHOT -> {
                            val result = StoryboardExporter.export(context, frame, scene.props)
                            TransferPack("镜头 ${frame.number} · 制片包", StoryboardExporter.zipShot(result), null,
                                result.promptText, listOf(StoryboardExporter.summary(frame)))
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                problem = true
            } finally {
                busy = false
            }
        }
    }
}

@Composable
internal fun StoryboardExportSheet(scene: SetState, frame: Still, archived: Boolean, forceShot: Boolean = false, close: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snapshot = remember { scene }
    val initial = remember { if (snapshot.board.size > 1 && !archived && !forceShot) ExportScope.SCENE else ExportScope.SHOT }
    val controls = remember(context, scope, frame.id) {
        StoryboardExportControls(context.applicationContext, scope, snapshot, frame, initial)
    }
    LaunchedEffect(controls) { controls.select(initial) }
    val pack = controls.pack
    var share by remember { mutableStateOf(true) }
    var url by remember(pack, share) { mutableStateOf<String?>(null) }
    var lanError by remember(pack, share) { mutableStateOf(false) }
    var copied by remember(pack) { mutableStateOf(false) }
    LaunchedEffect(pack, share) {
        url = null
        lanError = false
        if (!share || pack == null) return@LaunchedEffect
        try {
            withContext(Dispatchers.IO) {
                LanExportServer(pack.zip, pack.title, pack.shots, pack.manifest).use { server ->
                    withContext(Dispatchers.Main) { url = server.url }
                    awaitCancellation()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            lanError = true
        }
    }
    Column(
        Modifier.fillMaxSize().glassPanel(22.dp).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(pack?.title ?: "导出制片包", modifier = Modifier.weight(1f), color = GlassPaper, fontSize = 21.sp,
                fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Control("关闭", fontSize = 15.sp, tier = ControlTier.GHOST, onClick = close)
        }
        if (archived) {
            StatusPill("历史镜头 (#${sequenceLabel(snapshot.archivedShots.indexOfFirst { it.id == frame.id } + 1)})")
        } else if (snapshot.board.size > 1) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val number = sequenceLabel(snapshot.board.indexOfFirst { it.id == frame.id } + 1)
                Control("整场制片包 (${snapshot.board.size}镜)", chosen = controls.selected == ExportScope.SCENE,
                    enabled = !controls.busy, fontSize = 15.sp) { controls.select(ExportScope.SCENE) }
                Control("当前镜头 (#$number)", chosen = controls.selected == ExportScope.SHOT,
                    enabled = !controls.busy, fontSize = 15.sp) { controls.select(ExportScope.SHOT) }
            }
        }
        if (pack == null) {
            if (controls.problem) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    StatusPill("制片包导出失败", accent = GlassAmber)
                    Control("重试", fontSize = 15.sp) { controls.select(controls.selected) }
                }
            } else {
                StatusPill("正在准备制片包…", pulsing = true)
            }
            return@Column
        }
        Column(Modifier.fillMaxWidth().glassCard().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("本机 ZIP 已保存 · ${pack.zip.name}", color = GlassMuted, fontSize = 14.sp, maxLines = 1)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Control(if (copied) "已复制" else "复制全部提示词", chosen = copied, fontSize = 15.sp) {
                context.getSystemService(ClipboardManager::class.java)
                    ?.setPrimaryClip(ClipData.newPlainText("LensStage 分镜提示词", pack.prompts))
                copied = true
            }
            Control("局域网扫码传电脑", chosen = share, fontSize = 15.sp) { share = !share }
        }
        if (share) {
            val address = url
            when {
                lanError -> StatusPill("无法开启局域网传输")
                address == null -> StatusPill("正在开启局域网传输…", pulsing = true)
                else -> Row(
                    Modifier.fillMaxWidth().weight(1f).glassCard().padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    BoxWithConstraints(Modifier.fillMaxHeight().widthIn(max = 180.dp), contentAlignment = Alignment.Center) {
                        QrCodeView(address, Modifier.size(minOf(maxHeight, maxWidth, 180.dp)))
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(address, color = GlassPaper, fontSize = 19.sp, style = MonoNumStyle)
                        Text("在同一局域网的电脑浏览器打开此地址。", color = GlassMuted, fontSize = 15.sp)
                    }
                }
            }
        }
    }
}
