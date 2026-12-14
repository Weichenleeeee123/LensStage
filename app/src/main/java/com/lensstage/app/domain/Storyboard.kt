package com.lensstage.app.domain

import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

internal const val CONTINUITY_DIRECTION = "Image 3 fixes scene environment, lighting, and wardrobe continuity with the reference frame."

enum class Style(val folder: String,val label: String,val direction: String,val example: String) {
    RAIN("rain","雨夜侦探","Rain-soaked cyber-noir. Navy trench coat and amber collar, blue rain and amber practicals.",
        "雨夜巷口，侦探穿过拱门，街灯下有人跪地等候。"),
    NEON("neon","暖霓虹","1990s Hong Kong film, green knit shirt and scarlet dress, slatted diner windows, warm neon.",
        "霓虹餐厅，一人回眸，另一人隔着百叶窗坐在长桌旁。"),
    SUN("sun","落日暖阳","Golden-hour location photography. Auburn courier, blue scarf, orange satchel, honey sunlight.",
        "暖阳下，信使跑向山城拱门，旅人在阶梯旁伸手迎接。");
    fun asset(frame: String) = "styles/"+folder+"/"+frame+".jpg"
}

data class Still(val id: String,val number: Int,val focal: Int,val style: Style,val script: String,
                 val camera: Camera,val prompt: String,val guide: File,val millis: Double,
                 val image: String? = null,val source: String = "生成中",val motion: MotionClip? = null,
                 val aspectScope: Boolean = false,val videoPath: String? = null,val videoSource: String? = null,
                 val starred: Boolean = false,val actionPrompt: String = "",
                 val castImagePath: String? = null,val anchorImagePath: String? = null,
                 val projectId: String? = null, val renderedActionPrompt: String? = null)

internal fun Still.videoPrompts(props: List<Prop>): Pair<String, String> {
    val (zh, en) = motion?.analysis?.let { it.promptZh to it.promptEn }
        ?: MotionTranslator.staticPrompts(camera, focal, style, script, props, aspectScope)
    val action = actionPrompt.trim()
    if (action.isEmpty()) return zh to en
    return "$zh\n演员表演与动作：$action" to "$en\nActor performance and action: $action"
}

fun filmPrompt(
    props: List<Prop>,
    camera: Camera,
    mm: Int,
    style: Style,
    script: String,
    aspectScope: Boolean = false,
    customStylePrompt: String = "",
    shotActionPrompt: String = "",
    hasContinuityAnchor: Boolean = false,
    liveAction: Boolean = customStylePrompt.isBlank()
): String {
    val yaw = radians(camera.yaw)
    val tanHalfH = cameraFrustum(mm, depth = 1f).halfWidth
    fun right(position: V3) = (position.x - camera.position.x) * cos(yaw) - (position.z - camera.position.z) * sin(yaw)
    val lights = props.mapNotNull { prop -> prop.lamp?.takeIf { it.intensity > 0f }?.let { prop.position to it } }
        .sortedByDescending { it.second.intensity }
    val lighting = lights.mapIndexed { index, (position, lamp) ->
        val side = if (right(position) < 0) "left" else "right"
        val tone = lamp.temperature?.let { k -> "$k K" } ?: lamp.gel.label
        val role = if (index == 0) "Key light" else "Secondary/rim light"
        "$role camera-$side, $tone, ${lamp.intensity.toInt()} lm, height ${position.y}m."
    }.joinToString(" ").ifBlank { "Soft ambient light." }
    val actors = props.mapNotNull { prop ->
        val asset = prop.actorAsset ?: return@mapNotNull null
        val offset = right(prop.position)
        val depth = -(prop.position.x - camera.position.x) * sin(yaw) - (prop.position.z - camera.position.z) * cos(yaw)
        if (depth <= .1f || abs(offset) > depth * tanHalfH * 1.15f) return@mapNotNull null
        val side = when {
            offset < -.35f -> "left"
            offset > .35f -> "right"
            else -> "center"
        }
        val plane = when {
            depth < 2.5f -> "foreground"
            depth < 5f -> "midground"
            else -> "background"
        }
        "${prop.label} (${asset.name.lowercase(Locale.ROOT).replace('_', ' ')} pose), camera-$side $plane"
    }.joinToString("; ")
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
    val framing = String.format(Locale.ROOT,
        "Lens %d mm, camera (%.2f, %.2f, %.2f) m, yaw %.1f°, pitch %.1f°.",
        mm, camera.position.x, camera.position.y, camera.position.z, camera.yaw, camera.pitch)
    return listOf(framingPrefix,
        "Image 1 is a blocking model. Use its geometry as a layout guide only. Rebuild the visible location at full scale.",
        if (liveAction) "Create a photorealistic live-action feature film frame with believable materials, surface wear, atmospheric depth and real adult performers with natural skin, hair and fabric. Replace all jointed mannequins and plaster surfaces. Take only identity and wardrobe cues from image 2, even when the reference is illustrated. Never return a tinted render, figurines or a miniature." else
            "Realize performers and finished environments in the requested art direction, replacing the proxy geometry.",
        "Preserve visible actor count, screen positions, pose, silhouette, perspective and key light directions. Keep off-camera subjects out.",
        "Follow image 1 precisely for framing, blocking, occlusion and cast shadows. Image 2 fixes cast identity and wardrobe.",
        if (hasContinuityAnchor) CONTINUITY_DIRECTION else "",
        customStylePrompt.trim().ifBlank { style.direction }, script.trim(), framing, angle,
        if (abs(camera.roll) >= 3f) String.format(Locale.ROOT, "Dutch tilt %.0f°.", camera.roll) else "", lighting,
        if (actors.isNotEmpty()) "Actor blocking: $actors." else "", shotActionPrompt.trim(), "No lettering or overlays.")
        .filter(String::isNotBlank).joinToString(" ")
}
