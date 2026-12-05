package com.lensstage.app.domain

import java.io.File
import java.util.Locale
import kotlin.math.cos
import kotlin.math.sin

enum class Style(val folder: String,val label: String,val direction: String,val example: String) {
    RAIN("rain","雨夜侦探","Rain-soaked cyber-noir. Navy trench coat and amber collar, blue rain and amber practicals.",
        "雨夜巷口，侦探穿过拱门，街灯下有人跪地等候。"),
    NEON("neon","暖霓虹","1990s Hong Kong film, green knit shirt and scarlet dress, slatted diner windows, warm neon.",
        "霓虹餐厅，一人回眸，另一人隔着百叶窗坐在长桌旁。"),
    SUN("sun","暖阳手绘","Hand-painted pastoral cel animation. Auburn courier, blue scarf, orange satchel, honey sunlight.",
        "暖阳下，信使跑向山城拱门，旅人在阶梯旁伸手迎接。");
    fun asset(frame: String) = "styles/"+folder+"/"+frame+".jpg"
}

data class Still(val id: String,val number: Int,val focal: Int,val style: Style,val script: String,
                 val camera: Camera,val prompt: String,val guide: File,val millis: Double,
                 val image: String? = null,val source: String = "生成中",val motion: MotionClip? = null,
                 val aspectScope: Boolean = false,val videoPath: String? = null,val videoSource: String? = null)

fun filmPrompt(
    props: List<Prop>,
    camera: Camera,
    mm: Int,
    style: Style,
    script: String,
    aspectScope: Boolean = false
): String {
    val key = props.filter { it.lamp != null }.maxByOrNull { it.lamp!!.intensity }
    val yaw = radians(camera.yaw)
    val lighting = key?.let {
        val p = it.position
        val side = if ((p.x-camera.position.x)*cos(yaw)-(p.z-camera.position.z)*sin(yaw)<0) "left" else "right"
        val lamp = checkNotNull(it.lamp)
        val tone = lamp.temperature?.let { k -> "$k K" } ?: lamp.gel.label
        "Key light camera-$side, $tone, ${lamp.intensity.toInt()} lm, height ${p.y}m."
    } ?: "Soft ambient light."
    val angle = when {
        camera.pitch > 8f -> "Low-angle framing, looking up."
        camera.pitch < -8f -> "High-angle framing, looking down."
        else -> "Level framing."
    }
    val framingPrefix = if (aspectScope) {
        "2.39:1 anamorphic widescreen cinemascope movie still (composed within 16:9 guide with letterbox framing)."
    } else {
        "16:9 movie still."
    }
    return String.format(Locale.ROOT,
        "%s Follow image 1 precisely for framing, blocking, occlusion and cast shadows. Image 2 fixes cast identity and wardrobe. %s %s Lens %d mm, camera (%.2f, %.2f, %.2f) m, yaw %.1f°, pitch %.1f°. %s No lettering or overlays.",
        framingPrefix,style.direction,script,mm,camera.position.x,camera.position.y,camera.position.z,camera.yaw,camera.pitch,"$angle $lighting")
}
