package com.lensstage.app.domain

import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

enum class AuxReferenceMode { NONE, POSE_MAP, CONTINUITY, CUSTOM_CAST }

internal const val POSE_MAP_DIRECTION =
    "Image 2 is an aligned 2D joint map of the same visible actors. Keep the exact joint positions, limb directions and body scale, including their left/right orientation on screen. Missing joints are occluded. Treat all dots and lines as pose instructions only. Render real adult anatomy and clothing with no visible marks or artificial joints."

internal const val CONTINUITY_DIRECTION =
    "Image 2 is a continuity reference from another shot in the same scene. Match only environment materials, lighting mood, and recurring cast identity and wardrobe. Strictly follow Image 1 for this shot's camera, framing, actor count, visible bounds and poses."

internal const val CUSTOM_CAST_DIRECTION =
    "Image 2 is a cropped casting reference for the primary performer's face, hairstyle and wardrobe only. Ignore its framing, background, scale, pose and drawing style. Keep the exact wide shot, distances, actor count and poses from Image 1 with no inset, portrait or extra actor."

private val ALL_AUX_DIRECTIONS = listOf(POSE_MAP_DIRECTION, CONTINUITY_DIRECTION, CUSTOM_CAST_DIRECTION)

internal fun AuxReferenceMode.directive(): String = when (this) {
    AuxReferenceMode.NONE -> ""
    AuxReferenceMode.POSE_MAP -> POSE_MAP_DIRECTION
    AuxReferenceMode.CONTINUITY -> CONTINUITY_DIRECTION
    AuxReferenceMode.CUSTOM_CAST -> CUSTOM_CAST_DIRECTION
}

internal fun String.withAuxiliaryReference(mode: AuxReferenceMode): String {
    var cleaned = this
    for (dir in ALL_AUX_DIRECTIONS) {
        cleaned = cleaned
            .replace("\n$dir", "")
            .replace(" $dir", "")
            .replace(dir, "")
    }
    cleaned = cleaned.trim()
    val target = mode.directive()
    return if (target.isBlank()) cleaned else if (cleaned.isEmpty()) target else "$cleaned\n$target"
}

enum class Style(
    val folder: String,
    val label: String,
    val direction: String,
    val example: String,
    val atmosphere: String,
) {
    RAIN(
        "rain",
        "雨夜侦探",
        "Rain-soaked cyber-noir. Navy trench coat with amber collar worn by a woman, blue rain and amber practicals.",
        "雨夜巷口，侦探穿过拱门，街灯下有人跪地等候。",
        "Rain-soaked cinematic live-action location photography, realistic wet architectural textures, cool blue rain reflections and warm amber practical lights, natural 35mm film grain.",
    ),
    NEON(
        "neon",
        "暖霓虹",
        "1990s Hong Kong film, man in green knit shirt and woman in scarlet dress, slatted diner windows, warm neon.",
        "霓虹餐厅，一人回眸，另一人隔着百叶窗坐在长桌旁。",
        "1990s Hong Kong cinematic live-action location photography, rich weathered interior and street textures, warm practical neon spill and atmospheric depth, natural 35mm film grain.",
    ),
    SUN(
        "sun",
        "落日暖阳",
        "Golden-hour location photography. Auburn-haired female courier, blue scarf, orange satchel, honey sunlight.",
        "暖阳下，信使跑向山城拱门，旅人在阶梯旁伸手迎接。",
        "Golden-hour cinematic live-action location photography, warm natural sunlight casting crisp directional shadows and golden rim light across authentic weathered surfaces, realistic textures, fabric, organic foliage and subtle atmospheric haze, natural 35mm film grain.",
    );

    fun asset(frame: String) = "styles/" + folder + "/" + frame + ".jpg"
}

data class Still(
    val id: String,
    val number: Int,
    val focal: Int,
    val style: Style,
    val script: String,
    val camera: Camera,
    val prompt: String,
    val guide: File,
    val millis: Double,
    val image: String? = null,
    val source: String = "生成中",
    val motion: MotionClip? = null,
    val aspectScope: Boolean = false,
    val videoPath: String? = null,
    val videoSource: String? = null,
    val starred: Boolean = false,
    val actionPrompt: String = "",
    val castImagePath: String? = null,
    val anchorImagePath: String? = null,
    val projectId: String? = null,
    val renderedActionPrompt: String? = null,
    val poseFile: File? = null,
    val blocking: BlockingReport? = null,
)

internal fun Still.videoPrompts(props: List<Prop>): Pair<String, String> {
    val (zh, en) = motion?.analysis?.let { it.promptZh to it.promptEn }
        ?: MotionTranslator.staticPrompts(camera, focal, style, script, props, aspectScope)
    val action = actionPrompt.trim()
    if (action.isEmpty()) return zh to en
    return "$zh\n演员表演与动作：$action" to "$en\nActor performance and action: $action"
}

private fun countWord(count: Int): String = when (count) {
    1 -> "one"
    2 -> "two"
    3 -> "three"
    4 -> "four"
    5 -> "five"
    6 -> "six"
    else -> count.toString()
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
    liveAction: Boolean = customStylePrompt.isBlank(),
    blocking: BlockingReport? = null,
    auxMode: AuxReferenceMode = AuxReferenceMode.NONE,
): String {
    val effectiveAux = if (auxMode == AuxReferenceMode.NONE && hasContinuityAnchor) {
        AuxReferenceMode.CONTINUITY
    } else {
        auxMode
    }

    val yaw = radians(camera.yaw)
    fun right(position: V3) = (position.x - camera.position.x) * cos(yaw) - (position.z - camera.position.z) * sin(yaw)
    val lights = props.mapNotNull { prop -> prop.lamp?.takeIf { it.intensity > 0f }?.let { prop.position to it } }
        .sortedByDescending { it.second.intensity }
    val lighting = lights.mapIndexed { index, (position, lamp) ->
        val side = if (right(position) < 0) "left" else "right"
        val tone = lamp.temperature?.let { k -> "$k K" } ?: lamp.gel.label
        val role = if (index == 0) "Key light" else "Secondary/rim light"
        "$role camera-$side, $tone, ${lamp.intensity.toInt()} lm, height ${position.y}m."
    }.joinToString(" ").ifBlank { "Soft ambient light." }

    val usePresetAppearance = liveAction && customStylePrompt.isBlank() && effectiveAux != AuxReferenceMode.CUSTOM_CAST
    val report = blocking ?: analyzeBlocking(props, camera, mm, aspectScope)
    val castLockLines = if (report.actors.isNotEmpty()) {
        val count = report.actors.size
        val noun = if (count == 1) "adult performer" else "adult performers"
        val header =
            "CAST LOCK. Exactly ${countWord(count)} $noun total. Replace each jointed mannequin in its original silhouette, one for one. No other people, no foreground portraits, no bystanders, no remaining mannequins. Use the following visible bounds as precise screen positions measured from the top left in percentages of the full frame. Keep each actor's original height on screen and pose including arm directions."
        val rows = report.actors.map { actor ->
            val poseLower = actor.asset.name.lowercase(Locale.ROOT).replace('_', ' ')
            val armPart = actor.armDirection?.let { " $it." }.orEmpty()
            val prefix = when {
                !actor.actorName.isNullOrBlank() -> "${actor.slot}: ${actor.label} ($poseLower pose)"
                usePresetAppearance && !actor.actorAppearance.isNullOrBlank() ->
                    "${actor.slot}: ${actor.actorAppearance} ($poseLower pose)"
                else -> "${actor.slot}: ($poseLower pose)"
            }
            "$prefix, visible bounds ${actor.bounds.formatPercent()}, camera-${actor.side} ${actor.plane}. ${actor.poseDescription}$armPart"
        }
        listOf(header) + rows
    } else {
        listOf("CAST LOCK. Empty location shot with no people, no bystanders and no mannequins.")
    }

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
    val renderDirective = if (liveAction) {
        if (aspectScope) {
            "Render image 1 (a 3D blocking model) as a single photorealistic live-action 2.39:1 film still inside the letterboxed guide. Preserve this exact shot, camera, perspective, architecture, all foreground occlusions and empty floor area. Keep every edge of the original frame. No reframing, zoom, crops or text."
        } else {
            "Render image 1 (a 3D blocking model) as a single photorealistic live-action 16:9 film still. Preserve this exact shot, camera, perspective, architecture, all foreground occlusions and empty floor area. Keep every edge of the original frame. No reframing, zoom, crops, letterbox bars or text."
        }
    } else {
        "Render image 1 (a 3D blocking model) in the requested art direction at full scale, preserving exact camera, perspective, architecture, foreground occlusions and frame edges. No reframing, zoom, crops or text."
    }
    val materialDirective = if (liveAction) {
        "Transform every simplified 3D blocking shape into a richly detailed, weathered, full-scale real-world location and authentic props—real automotive bodywork, natural organic foliage, genuine wood, stone, metal and concrete craftsmanship, lived-in surface wear, natural skin and hair, authentic fabric drape, volumetric atmospheric depth, and 35mm live-action cinema optics with natural depth of field. Preserve the exact camera angle, layout, lighting directions, and spatial proportions, but NEVER return a 3D render, CGI game screenshot, low-poly geometry, plaster model, figurines, or a miniature."
    } else {
        "Realize performers and finished environments in the requested art direction, replacing the proxy geometry."
    }
    val framing = String.format(
        Locale.ROOT,
        "Lens %d mm, camera (%.2f, %.2f, %.2f) m, yaw %.1f°, pitch %.1f°.",
        mm, camera.position.x, camera.position.y, camera.position.z, camera.yaw, camera.pitch,
    )

    val rollLine = if (abs(camera.roll) >= 3f) String.format(Locale.ROOT, "Dutch tilt %.0f°.", camera.roll) else ""
    val defaultLook = if (props.any { it.direction != null } && props.none { !it.actorAppearance.isNullOrBlank() }) {
        style.atmosphere
    } else style.direction
    val styleAndCameraBlock = listOf(
        materialDirective,
        customStylePrompt.trim().ifBlank { defaultLook },
        script.trim(),
        framing,
        angle,
        rollLine,
        lighting,
        shotActionPrompt.trim(),
        "No lettering or overlays.",
    ).filter(String::isNotBlank).joinToString(" ")

    val blocks = buildList {
        add("$framingPrefix $renderDirective")
        addAll(castLockLines)
        add(styleAndCameraBlock)
        val auxDir = effectiveAux.directive()
        if (auxDir.isNotBlank()) add(auxDir)
    }
    return blocks.joinToString("\n")
}
