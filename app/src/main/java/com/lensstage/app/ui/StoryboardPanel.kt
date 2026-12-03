package com.lensstage.app.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lensstage.app.state.LensStageStore
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.platform.containers.LocalSpatialNavigator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun StoryboardPanel(slot: Int) {
    val state by LensStageStore.state.collectAsState()
    val frames=state.board.filter { (it.number-1)%3==slot }
    val ctx=LocalContext.current
    val nav=LocalSpatialNavigator.current
    // On a fresh app launch, restore successive neighbours after their placement anchor exists.
    LaunchedEffect(Unit) {
        if (slot<2 && state.board.any { (it.number-1)%3==slot+1 })
            nav.openWindowContainer(com.lensstage.app.boardId(slot+1),tag="wall")
    }
    var index by remember(frames.lastOrNull()?.id) { mutableIntStateOf(frames.lastIndex.coerceAtLeast(0)) }
    val frame=frames.getOrNull(index)
    var guide by remember(frame?.id) { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().background(Color(0xff172322)).padding(16.dp),
        verticalArrangement=Arrangement.spacedBy(6.dp)) {
        if(frame==null) {
            Text("定妆参考   /   "+state.style.label,color=Color.White,fontSize=28.sp)
            val reference=remember(state.style) {
                ctx.assets.open(state.style.asset("cast")).use(BitmapFactory::decodeStream)
            }
            Image(reference.asImageBitmap(),state.style.label,Modifier.fillMaxWidth().weight(1f),contentScale=ContentScale.Fit)
            Text("拍摄后在这里查看剧照和白模",color=Color.LightGray,fontSize=18.sp)
            return@Column
        }
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
            Text("镜头 %02d".format(frame.number)+"   /   ${frame.focal} mm",color=Color.White,fontSize=26.sp)
            Text(frame.source,color=Color(0xffb8ead4),fontSize=18.sp)
        }
        val path=if(guide || frame.image==null) frame.guide.absolutePath else frame.image
        val picture by produceState<android.graphics.Bitmap?>(null,path) {
            value=withContext(Dispatchers.IO) {
                fun stream()=if(path.startsWith("asset:")) ctx.assets.open(path.removePrefix("asset:")) else File(path).inputStream()
                val opts=BitmapFactory.Options().apply { inJustDecodeBounds=true }
                stream().use { BitmapFactory.decodeStream(it,null,opts) }
                opts.inJustDecodeBounds=false
                opts.inSampleSize=1
                while(opts.outWidth/opts.inSampleSize>1800) opts.inSampleSize*=2
                stream().use { BitmapFactory.decodeStream(it,null,opts) }
            }
        }
        Box(Modifier.fillMaxWidth().weight(1f),contentAlignment=Alignment.Center) {
            picture?.let { Image(it.asImageBitmap(),frame.style.label,Modifier.fillMaxSize(),contentScale=ContentScale.Fit) }
        }
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            Control(if(guide) "看剧照" else "看白模",guide) { guide=!guide }
            if(frames.size>1) {
                Control("上一镜") { index=Math.floorMod(index-1,frames.size) }
                Control("下一镜") { index=(index+1)%frames.size }
            }
            Text(frame.style.label,color=Color.White,fontSize=18.sp)
        }
    }
}
