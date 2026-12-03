package com.lensstage.app.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.activity.ComponentActivity
import android.content.ContextWrapper
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lensstage.app.ai.AiSettings
import com.lensstage.app.ai.SceneBlueprintClient
import com.lensstage.app.domain.Style
import com.lensstage.app.state.LensStageStore
import com.pico.spatial.ui.design.Text
import kotlinx.coroutines.*
import java.io.ByteArrayOutputStream

@Composable
private fun Field(label: String,value: String,password: Boolean=false,onEdit: (String)->Unit) {
    Text(label,color=GlassMuted,fontSize=17.sp)
    BasicTextField(
        value,
        onEdit,
        modifier=Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(GlassTile)
            .border(1.dp, GlassTileBorder, RoundedCornerShape(10.dp))
            .padding(10.dp),
        singleLine=true,
        textStyle=TextStyle(color=GlassPaper,fontSize=20.sp),
        visualTransformation=if(password) PasswordVisualTransformation() else VisualTransformation.None
    )
}

@Composable
internal fun BlueprintPanel() {
    val store = LensStageStore
    val state by store.state.collectAsState()
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var script by remember { mutableStateOf(state.script) }
    var ref by remember { mutableStateOf<ByteArray?>(null) }
    var editing by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val onPicked = rememberUpdatedState<(Uri?) -> Unit> { uri ->
        if (uri != null) scope.launch {
            try {
                ref = withContext(Dispatchers.IO) {
                    val source = ImageDecoder.createSource(ctx.contentResolver,uri)
                    val bmp = ImageDecoder.decodeBitmap(source) { decoder,info,_ ->
                        val ratio = maxOf(1f,maxOf(info.size.width,info.size.height)/1024f)
                        decoder.setTargetSize(maxOf(1,(info.size.width/ratio).toInt()),maxOf(1,(info.size.height/ratio).toInt()))
                        decoder.allocator=ImageDecoder.ALLOCATOR_SOFTWARE
                    }
                    ByteArrayOutputStream().use { stream ->
                        check(bmp.compress(Bitmap.CompressFormat.JPEG,87,stream))
                        bmp.recycle()
                        stream.toByteArray()
                    }
                }
                status="参考图已就绪"
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { status="无法读取所选图片" }
        }
    }
    val picker = remember(ctx) {
        generateSequence(ctx) { (it as? ContextWrapper)?.baseContext }
            .filterIsInstance<ComponentActivity>().firstOrNull()?.activityResultRegistry
            ?.register("lensstage-reference",ActivityResultContracts.GetContent()) { onPicked.value(it) }
    }
    DisposableEffect(picker) { onDispose { picker?.unregister() } }
    if (editing) {
        SettingsPanel { editing=false }
        return
    }
    Field("剧本",script) { script=it }
    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        Style.entries.forEach { style -> Control(style.label,state.style==style) {
            store.style(style)
            if (script.isBlank() || Style.entries.any { it.example==script }) script=style.example
        } }
    }
    val card = remember(state.style,ref) {
        ref?.let { BitmapFactory.decodeByteArray(it,0,it.size) } ?: ctx.assets.open(state.style.asset("cast")).use(BitmapFactory::decodeStream)
    }
    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        Image(card.asImageBitmap(),"参考图",Modifier.size(120.dp,72.dp))
        Control(if(ref==null) "选择参考图" else "换图") {
            try {
                if (picker!=null) picker.launch("image/*") else status="当前窗口无法打开选图器"
            } catch(e: android.content.ActivityNotFoundException) { status="系统未安装选图器" }
        }
        Control(if(ref==null) "用定妆卡布景" else "清除参考图") {
            ref=if(ref!=null) null else ctx.assets.open(state.style.asset("cast")).use { it.readBytes() }
        }
    }
    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        Control(if(busy) "正在布景…" else "应用布景",true) {
            if (!busy && (script.isNotBlank() || ref!=null)) {
                busy=true
                val text=script.trim()
                val image=ref
                val style=state.style
                scope.launch {
                    try {
                        val result=SceneBlueprintClient().build(ctx,store.config,text,image,style)
                        store.applyBlueprint(result.props,text)
                        status="${result.source} · ${result.props.size} 件"
                    } finally { busy=false }
                }
            }
        }
        Control("连接设置") { editing=true }
    }
    if(status.isNotBlank()) Text(status,color=Color.White,fontSize=20.sp)
}

@Composable
private fun SettingsPanel(done: ()->Unit) {
    val store=LensStageStore
    var base by remember { mutableStateOf(store.config.base) }
    var key by remember { mutableStateOf(store.config.key) }
    var vision by remember { mutableStateOf(store.config.vision) }
    var image by remember { mutableStateOf(store.config.image) }
    var video by remember { mutableStateOf(store.config.video) }
    var edits by remember { mutableStateOf(store.config.edits) }
    var error by remember { mutableStateOf(false) }
    Field("HTTPS API 基址",base) { if(base!=it) key=""; base=it }
    Field("API Key · 仅本次运行",key,true) { key=it }
    Field("多模态布景模型",vision) { vision=it }
    Field("多图生成模型",image) { image=it }
    Field("视频生成模型",video) { video=it }
    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        Control("方舟多图",!edits) { edits=false }
        Control("兼容 images/edits",edits) { edits=true }
    }
    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        Control("保存",true) {
            try { store.configure(AiSettings(base.trim(),key.trim(),vision.trim(),image.trim(),edits,video.trim())); done() }
            catch(e: Exception) { error=true }
        }
        Control("返回",onClick=done)
    }
    if(error) Text("请填写有效的 HTTPS 基址和模型 ID",color=Color.White)
}
