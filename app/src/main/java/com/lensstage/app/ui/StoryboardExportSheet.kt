package com.lensstage.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lensstage.app.domain.Still
import com.lensstage.app.state.LanExportServer
import com.lensstage.app.state.SceneExportResult
import com.lensstage.app.state.SetState
import com.lensstage.app.state.StoryboardExporter
import com.pico.spatial.ui.design.Text
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withContext

private enum class ExportScope { STARS, SCENE, SHOT }

@Composable
internal fun StoryboardExportSheet(scene: SetState, frame: Still, archived: Boolean, forceShot: Boolean = false) {
    val context = LocalContext.current.applicationContext
    val board = scene.board
    val starred = board.filter(Still::starred)
    val hasStarScope = starred.size in 1 until board.size
    val initial = when {
        archived || forceShot -> ExportScope.SHOT
        hasStarScope -> ExportScope.STARS
        else -> ExportScope.SCENE
    }
    var selected by remember(frame.id, archived, initial) { mutableStateOf(initial) }
    var retry by remember { mutableIntStateOf(0) }
    var pack by remember(selected, frame.id, archived, retry) { mutableStateOf<SceneExportResult?>(null) }
    var problem by remember(selected, frame.id, archived, retry) { mutableStateOf(false) }
    val selection = if (archived) ExportScope.SHOT else if (selected == ExportScope.STARS && !hasStarScope) ExportScope.SCENE else selected
    LaunchedEffect(selection, frame.id, archived, retry) {
        pack = null
        problem = false
        val snapshot = if (archived) SetState(script = frame.script) else scene
        try {
            pack = withContext(Dispatchers.IO) {
                StoryboardExporter.exportScenePack(context, snapshot, shotsOverride = when (selection) {
                    ExportScope.STARS -> starred
                    ExportScope.SCENE -> board
                    ExportScope.SHOT -> listOf(frame)
                })
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            problem = true
        }
    }

    val result = pack
    var share by remember { mutableStateOf(true) }
    var url by remember(result, share) { mutableStateOf<String?>(null) }
    var lanError by remember(result, share) { mutableStateOf(false) }
    var copied by remember(result) { mutableStateOf(false) }
    LaunchedEffect(result, share) {
        if (!share || result == null) return@LaunchedEffect
        try {
            withContext(Dispatchers.IO) {
                LanExportServer(result.zip, result.title, result.shots, result.manifest,
                    exportDir = result.directory, shotDetails = result.shotDetails).use { server ->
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

    Column(Modifier.fillMaxSize().padding(6.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            val index = (if (archived) scene.archivedShots else board).indexOfFirst { it.id == frame.id }
            val label = "#${sequenceLabel(index + 1)}"
            if (archived) {
                StatusPill("历史镜头 ($label)", accent = GlassAmber)
            } else {
                if (hasStarScope) {
                    Control("星标精选 (${starred.size}镜)", chosen = selection == ExportScope.STARS) { selected = ExportScope.STARS }
                }
                Control("整场全部 (${board.size}镜)", chosen = selection == ExportScope.SCENE) { selected = ExportScope.SCENE }
                Control("当前镜头 ($label)", chosen = selection == ExportScope.SHOT) { selected = ExportScope.SHOT }
            }
        }
        if (result == null) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (problem) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        StatusPill("制片包导出失败", accent = GlassAmber)
                        Control("重试", tier = ControlTier.PRIMARY) { retry++ }
                    }
                } else StatusPill("正在准备制片包…", pulsing = true)
            }
            return@Column
        }

        val address = url
        Box(Modifier.fillMaxWidth().weight(1f).glassCard().padding(18.dp), contentAlignment = Alignment.Center) {
            when {
                !share -> StatusPill("局域网传输已暂停")
                lanError -> StatusPill("无法开启局域网传输", accent = GlassAmber)
                address == null -> StatusPill("正在开启局域网传输…", pulsing = true)
                else -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                    BoxWithConstraints(Modifier.fillMaxHeight().widthIn(max = 184.dp), contentAlignment = Alignment.Center) {
                        QrCodeView(address, Modifier.size(minOf(maxHeight, maxWidth, 184.dp)))
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("扫码，或在同一局域网的电脑上打开", color = GlassMuted, fontSize = 16.sp)
                        Text(address, color = GlassPaper, fontSize = 22.sp, style = MonoNumStyle)
                        Text("${result.shots.size} 镜 · 预览画面、提示词和 ZIP", color = GlassMuted, fontSize = 15.sp)
                    }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Control(if (copied) "已复制 ✓" else "复制全部提示词", tier = ControlTier.PRIMARY) {
                val clipboard = context.getSystemService(ClipboardManager::class.java)
                clipboard?.setPrimaryClip(ClipData.newPlainText("LensStage 分镜提示词", result.promptText))
                copied = clipboard != null
            }
            Control(if (share) "停止局域网传输" else "开启局域网传输", tier = ControlTier.GHOST) { share = !share }
            Text("本机 ZIP 已保存 · ${result.zip.name}", Modifier.weight(1f), color = GlassMuted, fontSize = 13.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
