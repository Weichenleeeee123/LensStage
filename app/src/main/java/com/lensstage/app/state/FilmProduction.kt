package com.lensstage.app.state

import android.content.Context
import android.util.Log
import com.lensstage.app.ai.ImageGeneratorClient
import com.lensstage.app.domain.*
import com.lensstage.app.render.Shutter
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/** Generation belongs to the film project and continues when a spatial window is closed. */
internal object FilmProduction {
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private val shotSeq = AtomicInteger(0)

    internal fun allocateShotNumber(board: List<Still>): Int {
        val floor = board.maxOfOrNull { it.number } ?: 0
        return shotSeq.updateAndGet { cur -> maxOf(cur, floor) + 1 }
    }

    internal fun resetShotSequenceForTest(value: Int = 0) {
        shotSeq.set(value)
    }

    fun expose(ctx: Context,snap: SetState,pressed: Long,onGuide: (String)->Unit) {
        val settings=LensStageStore.config
        val number = allocateShotNumber(LensStageStore.state.value.board)
        scope.launch {
            var pending: Still? = null
            try {
                val guide=Shutter.shoot(ctx,snap,pressed)
                val id=guide.file.nameWithoutExtension.removePrefix("guide-")
                val board=LensStageStore.state.value.board
                val frame=Still(id,number,snap.focal,snap.style,snap.script,
                    snap.camera,filmPrompt(snap.props,snap.camera,snap.focal,snap.style,snap.script),guide.file,guide.millis)
                LensStageStore.publish(frame)
                pending = frame
                onGuide("${guide.millis.toInt()} ms")
                val completed=ImageGeneratorClient().generate(ctx,settings,frame,board.count { it.style==frame.style })
                withContext(Dispatchers.IO) { save(completed) }
                LensStageStore.publish(completed)
                Log.i("LensStageBoard","Ready shot=${frame.number} source=${completed.source}")
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                Log.e("LensStageBoard","Capture could not be completed",e)
                val frame = pending
                if (frame == null) onGuide("快门失败")
                else LensStageStore.publish(frame.copy(source="保存失败 · 白模可查看"))
            }
        }
    }

    private fun save(f: Still) {
        val p=f.camera.position
        val doc=JSONObject().put("number",f.number).put("id",f.id).put("mm",f.focal).put("style",f.style.name)
            .put("script",f.script).put("prompt",f.prompt).put("guide",f.guide.name).put("millis",f.millis)
            .put("image",f.image).put("source",f.source).put("x",p.x).put("y",p.y).put("z",p.z)
            .put("yaw",f.camera.yaw).put("pitch",f.camera.pitch)
        val dir=f.guide.parentFile
        val temp=File(dir,f.id+".pending")
        temp.writeText(doc.toString())
        check(temp.renameTo(File(dir,f.id+".json")))
    }

    fun restore(ctx: Context) {
        val dir=File(ctx.filesDir,"storyboard")
        for (file in dir.listFiles { f -> f.extension=="json" }.orEmpty()) {
            runCatching {
                val d=JSONObject(file.readText())
                fun v(k: String)=d.getDouble(k).toFloat()
                val c=Camera(V3(v("x"),v("y"),v("z")),v("yaw"),v("pitch"))
                val guide=File(dir,d.getString("guide"))
                val still=d.getString("image")
                if(guide.isFile && (still.startsWith("asset:") || File(still).isFile)) {
                    val restored = Still(d.getString("id"),d.getInt("number"),d.getInt("mm"),
                        Style.valueOf(d.getString("style")),d.getString("script"),c,d.getString("prompt"),
                        guide,d.getDouble("millis"),still,d.getString("source"))
                    shotSeq.accumulateAndGet(restored.number, ::maxOf)
                    LensStageStore.publish(restored)
                }
            }.onFailure { Log.w("LensStageBoard","Unreadable shot metadata: ${file.name}") }
        }
    }
}
