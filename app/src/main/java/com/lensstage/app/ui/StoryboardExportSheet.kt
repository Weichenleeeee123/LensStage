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
import com.lensstage.app.domain.Prop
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

internal class StoryboardExportControls(private val context: Context, private val scope: CoroutineScope) {
    var busy by mutableStateOf(false)
        private set
    var pack by mutableStateOf<TransferPack?>(null)
        private set
    var problem by mutableStateOf(false)
        private set

    fun shot(frame: Still, props: List<Prop>) = export {
        val result = StoryboardExporter.export(context, frame, props)
        TransferPack("镜头 ${frame.number} · 制片包", StoryboardExporter.zipShot(result), null,
            result.promptText, listOf(StoryboardExporter.summary(frame)))
    }

    fun scene(scene: SetState) = export {
        val result = StoryboardExporter.exportScenePack(context, scene)
        TransferPack(result.title, result.zip, result.manifest, result.promptText, result.shots)
    }

    private fun export(build: () -> TransferPack) {
        if (busy) return
        busy = true
        problem = false
        scope.launch {
            try {
                pack = withContext(Dispatchers.IO) { build() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                problem = true
            } finally {
                busy = false
            }
        }
    }

    fun close() {
        pack = null
    }
}

@Composable
internal fun rememberStoryboardExport(): StoryboardExportControls {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    return remember(context, scope) { StoryboardExportControls(context, scope) }
}

@Composable
internal fun StoryboardExportSheet(pack: TransferPack, close: () -> Unit) {
    val context = LocalContext.current
    var share by remember(pack) { mutableStateOf(false) }
    var url by remember(pack) { mutableStateOf<String?>(null) }
    var lanError by remember(pack) { mutableStateOf(false) }
    var copied by remember(pack) { mutableStateOf(false) }
    LaunchedEffect(pack, share) {
        url = null
        lanError = false
        if (!share) return@LaunchedEffect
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
            Text(pack.title, modifier = Modifier.weight(1f), color = GlassPaper, fontSize = 21.sp,
                fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Control("关闭", fontSize = 15.sp, onClick = close)
        }
        Column(Modifier.fillMaxWidth().glassCard().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("本机 ZIP · ${pack.shots.size} 镜", color = GlassMuted, fontSize = 14.sp)
            Text(pack.zip.absolutePath, color = GlassPaper, fontSize = 15.sp, style = MonoNumStyle, maxLines = 3)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Control(if (copied) "已复制" else "复制提示词", chosen = copied, fontSize = 15.sp) {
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
