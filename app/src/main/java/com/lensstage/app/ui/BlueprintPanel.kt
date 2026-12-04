package com.lensstage.app.ui

import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lensstage.app.ai.AiSettings
import com.lensstage.app.state.LensStageStore
import com.pico.spatial.ui.design.Text
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

@Composable
internal fun SpatialField(
    label: String,
    value: String,
    password: Boolean = false,
    onEdit: (String) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, color = GlassMuted, fontSize = 15.sp)
        BasicTextField(
            value = value,
            onValueChange = onEdit,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(GlassTile)
                .border(1.dp, GlassTileBorder, RoundedCornerShape(10.dp))
                .padding(horizontal = 12.dp, vertical = 9.dp),
            singleLine = true,
            textStyle = TextStyle(color = GlassPaper, fontSize = 18.sp),
            visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None
        )
    }
}

@Composable
internal fun rememberReferenceImagePicker(
    onBytesReady: (ByteArray) -> Unit,
    onError: (String) -> Unit
): ActivityResultLauncher<String>? {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val onPicked = rememberUpdatedState<(Uri?) -> Unit> { uri ->
        if (uri != null) {
            scope.launch {
                try {
                    val bytes = withContext(Dispatchers.IO) {
                        val source = ImageDecoder.createSource(ctx.contentResolver, uri)
                        val bmp = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                            val ratio = maxOf(1f, maxOf(info.size.width, info.size.height) / 1024f)
                            decoder.setTargetSize(
                                maxOf(1, (info.size.width / ratio).toInt()),
                                maxOf(1, (info.size.height / ratio).toInt())
                            )
                            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                        }
                        ByteArrayOutputStream().use { stream ->
                            check(bmp.compress(Bitmap.CompressFormat.JPEG, 87, stream))
                            bmp.recycle()
                            stream.toByteArray()
                        }
                    }
                    onBytesReady(bytes)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    onError("无法读取所选图片")
                }
            }
        }
    }
    val picker = remember(ctx) {
        generateSequence(ctx) { (it as? ContextWrapper)?.baseContext }
            .filterIsInstance<ComponentActivity>()
            .firstOrNull()
            ?.activityResultRegistry
            ?.register("lensstage-reference-${System.identityHashCode(ctx)}", ActivityResultContracts.GetContent()) {
                onPicked.value(it)
            }
    }
    DisposableEffect(picker) { onDispose { picker?.unregister() } }
    return picker
}

@Composable
internal fun SettingsPanel(done: () -> Unit) {
    val store = LensStageStore
    var llmBase by remember { mutableStateOf(store.config.llmBase) }
    var llmKey by remember { mutableStateOf(store.config.llmKey) }
    var vision by remember { mutableStateOf(store.config.vision) }
    var base by remember { mutableStateOf(store.config.base) }
    var key by remember { mutableStateOf(store.config.key) }
    var image by remember { mutableStateOf(store.config.image) }
    var video by remember { mutableStateOf(store.config.video) }
    var edits by remember { mutableStateOf(store.config.edits) }
    var buildSound by remember { mutableStateOf(store.state.value.buildSoundEnabled) }
    var error by remember { mutableStateOf(false) }

    Column(
        Modifier
            .fillMaxWidth()
            .glassCard(16.dp)
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("模型连接设置", color = GlassPaper, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Text("Key 仅本次运行有效", color = GlassMuted, fontSize = 14.sp)
        }
        Text("LLM 建模与布景（默认 DeepSeek 官方）", color = GlassMuted, fontSize = 13.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.weight(1f)) {
                SpatialField("LLM API 基址", llmBase) {
                    if (llmBase != it) llmKey = ""
                    llmBase = it
                }
            }
            Box(Modifier.weight(1f)) { SpatialField("LLM 模型 ID", vision) { vision = it } }
        }
        SpatialField("DeepSeek API Key · 仅本次运行", llmKey, password = true) { llmKey = it }
        Text("视觉与视频（默认火山方舟 Seedream / Seedance）", color = GlassMuted, fontSize = 13.sp)
        SpatialField("视觉 API 基址", base) {
            if (base != it) key = ""
            base = it
        }
        SpatialField("方舟 API Key · 仅本次运行", key, password = true) { key = it }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.weight(1f)) { SpatialField("多图生成模型", image) { image = it } }
            Box(Modifier.weight(1f)) { SpatialField("视频生成模型", video) { video = it } }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Control("方舟多图", chosen = !edits, fontSize = 16.sp) { edits = false }
            Control("兼容 images/edits", chosen = edits, fontSize = 16.sp) { edits = true }
            Control("建造音效", chosen = buildSound, fontSize = 16.sp) { buildSound = !buildSound }
            Spacer(Modifier.weight(1f))
            Control("返回", fontSize = 16.sp, onClick = done)
            Control("保存", chosen = true, fontSize = 16.sp, hapticType = HapticStrong) {
                try {
                    store.configure(
                        AiSettings(
                            base.trim(),
                            key.trim(),
                            vision.trim(),
                            image.trim(),
                            edits,
                            video.trim(),
                            llmBase.trim(),
                            llmKey.trim()
                        )
                    )
                    store.buildSound(buildSound)
                    done()
                } catch (_: Exception) {
                    error = true
                }
            }
        }
        if (error) Text("请填写有效的 HTTPS 基址和模型 ID", color = Color(0xFFFF8A8A), fontSize = 15.sp)
    }
}
