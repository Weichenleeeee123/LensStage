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
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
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
import com.lensstage.app.ai.DEFAULT_TRIAL_BASE
import com.lensstage.app.ai.MediaProvider
import com.lensstage.app.ai.TrialClientIdentity
import com.lensstage.app.ai.TrialQuota
import com.lensstage.app.ai.TrialQuotaClient
import com.lensstage.app.ai.VertexMediaSettings
import com.lensstage.app.ai.VertexProxySettings
import com.lensstage.app.state.LensStageStore
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.foundation.haptic.controllerHapticFeedback
import com.pico.spatial.ui.foundation.hover.spatialHoverEffect
import com.pico.spatial.ui.graphics.SpatialHoverStyle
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
    val interactions = remember { MutableInteractionSource() }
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
                .spatialHoverEffect(SpatialHoverStyle.Highlight)
                .controllerHapticFeedback(type = HapticPress, interactionSource = interactions)
                .padding(horizontal = 12.dp, vertical = 12.dp),
            interactionSource = interactions,
            singleLine = true,
            textStyle = TextStyle(color = GlassPaper, fontSize = 18.sp),
            visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None
        )
    }
}

@Composable
internal fun rememberReferenceImagePicker(
    pickerId: String = "reference",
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
            ?.register("lensstage-$pickerId-${System.identityHashCode(ctx)}", ActivityResultContracts.GetContent()) {
                onPicked.value(it)
            }
    }
    DisposableEffect(picker) { onDispose { picker?.unregister() } }
    return picker
}

@Composable
internal fun SettingsPanel(done: () -> Unit) {
    val store = LensStageStore
    val context = LocalContext.current
    var provider by remember { mutableStateOf(store.config.mediaProvider) }
    var gcpProject by remember { mutableStateOf(store.config.vertex.project) }
    var vertexRegion by remember { mutableStateOf(store.config.vertex.region) }
    var vertexImage by remember { mutableStateOf(store.config.vertex.imageModel) }
    var vertexVideo by remember { mutableStateOf(store.config.vertex.videoModel) }
    var vertexToken by remember { mutableStateOf(store.config.vertex.accessToken) }
    var proxyBase by remember { mutableStateOf(store.config.vertexProxy.base) }
    var proxyToken by remember { mutableStateOf(store.config.vertexProxy.accessToken) }
    var llmBase by remember { mutableStateOf(store.config.llmBase) }
    var llmKey by remember { mutableStateOf(store.config.llmKey) }
    var vision by remember { mutableStateOf(store.config.vision) }
    var base by remember { mutableStateOf(store.config.base) }
    var key by remember { mutableStateOf(store.config.key) }
    var image by remember { mutableStateOf(store.config.image) }
    var video by remember { mutableStateOf(store.config.video) }
    var edits by remember { mutableStateOf(store.config.edits) }
    var buildSound by remember { mutableStateOf(store.state.value.buildSoundEnabled) }
    var developerCode by remember { mutableStateOf(store.state.value.developerCodeMode) }
    var quota by remember { mutableStateOf<TrialQuota?>(null) }
    var quotaLoading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val trialBase = store.config.trialBase.ifBlank { DEFAULT_TRIAL_BASE }
    val trialClientId = remember(context) {
        store.config.trialClientId.ifBlank { TrialClientIdentity.getOrCreate(context) }
    }
    LaunchedEffect(provider, trialBase, trialClientId) {
        if (provider == MediaProvider.TRIAL) {
            quotaLoading = true
            quota = TrialQuotaClient().fetch(trialBase, trialClientId)
            quotaLoading = false
        }
    }

    Column(
        Modifier
            .fillMaxWidth()
            .glassCard(16.dp)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("模型连接设置", color = GlassPaper, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        }
        Text("AI 服务模式", color = GlassMuted, fontSize = 13.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Control("免费体验", chosen = provider == MediaProvider.TRIAL, fontSize = 16.sp) {
                provider = MediaProvider.TRIAL
                error = null
            }
            Control("火山方舟", chosen = provider == MediaProvider.ARK, fontSize = 16.sp) {
                provider = MediaProvider.ARK
                error = null
            }
            Control("Google Vertex AI", chosen = provider == MediaProvider.VERTEX, fontSize = 16.sp) {
                provider = MediaProvider.VERTEX
                error = null
            }
            Control("Vertex 代理", chosen = provider == MediaProvider.VERTEX_PROXY, fontSize = 16.sp) {
                provider = MediaProvider.VERTEX_PROXY
                error = null
            }
        }
        if (provider == MediaProvider.TRIAL) {
            Column(
                Modifier.fillMaxWidth().glassCard(12.dp).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text("官方免费体验（免填 API Key）", color = GlassPaper, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                val quotaText = when {
                    quotaLoading -> "正在查询今日剩余额度…"
                    quota != null && quota!!.enabled -> {
                        val q = quota!!
                        "今日剩余：语音转写 ${q.voiceRemaining}/${q.voiceLimit} · AI 造景 ${q.llmRemaining}/${q.llmLimit} · AI 剧照 ${q.imageRemaining}/${q.imageLimit}"
                    }
                    quota != null && !quota!!.enabled -> "当前体验通道已关闭，可切到上方服务填写自己的 API Key"
                    else -> "每设备每日含：语音转写 30 次 · AI 造景/改景 10 次 · AI 剧照 5 张（当前离线）"
                }
                Text(quotaText, color = GlassCyan, fontSize = 14.sp)
                Text(
                    "动态视频需自配 API Key；如需更高额度或生成视频，可随时切到「火山方舟」或「Google Vertex AI」填入个人凭证。",
                    color = GlassMuted,
                    fontSize = 13.sp,
                )
            }
        } else {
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
            SpatialField("DeepSeek API Key · 加密保存在本机", llmKey, password = true) { llmKey = it }
            if (provider == MediaProvider.ARK) {
                SpatialField("视觉 API 基址", base) {
                    if (base != it) key = ""
                    base = it
                }
                SpatialField("方舟 API Key · 加密保存在本机", key, password = true) { key = it }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.weight(1f)) { SpatialField("多图生成模型", image) { image = it } }
                    Box(Modifier.weight(1f)) { SpatialField("视频生成模型", video) { video = it } }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Control("方舟多图", chosen = !edits, fontSize = 16.sp) { edits = false }
                    Control("兼容 images/edits", chosen = edits, fontSize = 16.sp) { edits = true }
                }
            } else if (provider == MediaProvider.VERTEX) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.weight(1f)) { SpatialField("GCP 项目 ID", gcpProject) { gcpProject = it } }
                    Box(Modifier.weight(1f)) { SpatialField("Vertex AI 区域", vertexRegion) { vertexRegion = it } }
                }
                SpatialField("Vertex AI OAuth 访问令牌 · 加密保存在本机", vertexToken, password = true) { vertexToken = it }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.weight(1f)) { SpatialField("Gemini 生图模型", vertexImage) { vertexImage = it } }
                    Box(Modifier.weight(1f)) { SpatialField("Veo 生视频模型", vertexVideo) { vertexVideo = it } }
                }
            } else {
                SpatialField("Vertex 代理 HTTPS 地址", proxyBase) {
                    if (proxyBase.trim().trimEnd('/') != it.trim().trimEnd('/')) proxyToken = ""
                    proxyBase = it
                }
                SpatialField("代理访问凭证 · 加密保存在本机", proxyToken, password = true) { proxyToken = it }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Control("建造音效", chosen = buildSound, fontSize = 16.sp) { buildSound = !buildSound }
            Control("开发者源码编辑", chosen = developerCode, fontSize = 16.sp) { developerCode = !developerCode }
            Spacer(Modifier.weight(1f))
            Control("返回", fontSize = 16.sp, onClick = done)
            Control("保存", chosen = true, fontSize = 16.sp, hapticType = HapticStrong) {
                val vertex = try {
                    VertexMediaSettings(
                        gcpProject.trim(), vertexRegion.trim(), vertexImage.trim(), vertexVideo.trim(),
                        vertexToken.trim(),
                    )
                } catch (_: IllegalArgumentException) {
                    error = "请检查 GCP 项目 ID、区域、模型和令牌"
                    return@Control
                }
                val proxy = try {
                    VertexProxySettings(proxyBase.trim().trimEnd('/'), proxyToken.trim())
                } catch (_: IllegalArgumentException) {
                    error = "请检查代理 HTTPS 地址和访问凭证"
                    return@Control
                }
                val settings = try {
                    AiSettings(
                        base.trim(), key.trim(), vision.trim(), image.trim(), edits, video.trim(),
                        llmBase.trim(), llmKey.trim(), provider, vertex, proxy,
                        trialBase = trialBase, trialClientId = trialClientId,
                    )
                } catch (_: Exception) {
                    error = "请填写有效的 HTTPS 基址和方舟、LLM 模型 ID"
                    return@Control
                }
                try {
                    store.saveConnection(
                        context, settings
                    )
                    store.buildSound(buildSound)
                    store.setDeveloperCodeMode(context, developerCode)
                    done()
                } catch (_: Exception) {
                    error = "无法保存模型连接设置"
                }
            }
        }
        error?.let { Text(it, color = Color(0xFFFF8A8A), fontSize = 15.sp) }
    }
}
