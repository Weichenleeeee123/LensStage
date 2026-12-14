package com.lensstage.app.domain

import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

data class MotionSample(val timeMs: Long, val camera: Camera)

fun interpolateMotionCamera(samples: List<MotionSample>, elapsedMs: Float): Camera {
    val first = samples.firstOrNull() ?: return Camera()
    if (elapsedMs.isNaN() || elapsedMs <= first.timeMs) return first.camera
    val last = samples.last()
    if (elapsedMs >= last.timeMs) return last.camera
    val nextIndex = samples.indexOfFirst { it.timeMs >= elapsedMs }
    val (endTime, end) = samples[nextIndex]
    if (elapsedMs == endTime.toFloat()) return end
    val (startTime, start) = samples[nextIndex - 1]
    val fraction = (elapsedMs - startTime) / (endTime - startTime)
    fun angle(a: Float, b: Float) = MotionTranslator.wrapAngle(a + MotionTranslator.wrapAngle(b - a) * fraction)
    return Camera(
        start.position * (1f - fraction) + end.position * fraction,
        angle(start.yaw, end.yaw), angle(start.pitch, end.pitch), angle(start.roll, end.roll),
    )
}

data class BlockingKeyframe(
    val camera: Camera,
    val focal: Int,
    val aspectScope: Boolean,
    val props: List<Prop>,
    val guideFile: File,
    val guideMillis: Double,
    val poseFile: File? = null,
    internal val blocking: BlockingReport? = null,
) {
    internal fun rehearse(
        endCamera: Camera, endProps: List<Prop>, durationMs: Long, style: Style, script: String,
    ): Pair<List<MotionSample>, MotionAnalysis> {
        val samples = listOf(MotionSample(0L, camera), MotionSample(durationMs, endCamera))
        val motion = MotionTranslator.analyze(samples, focal, style, script, endProps, aspectScope)
        val startActors = props.filter { it.actorAsset != null }.associateBy(Prop::id)
        val endActors = endProps.filter { it.actorAsset != null }.associateBy(Prop::id)
        val changes = (startActors.keys + endActors.keys).mapNotNull { id ->
            val a = startActors[id]
            val b = endActors[id]
            when {
                a == null -> checkNotNull(b).let { it.label to ("入场" to "enters") }
                b == null -> a.label to ("离场" to "exits")
                a.position != b.position || a.rotation != b.rotation || a.actorAsset != b.actorAsset -> {
                    val labels = listOfNotNull(
                        ("走位" to "moves to the end position").takeIf { a.position != b.position },
                        ("转身" to "turns").takeIf { a.rotation != b.rotation },
                        ("换姿" to "changes pose").takeIf { a.actorAsset != b.actorAsset },
                    )
                    b.label to (labels.joinToString("、") { it.first } to labels.joinToString(" and ") { it.second })
                }
                else -> null
            }
        }
        if (changes.isEmpty()) return samples to motion
        val zh = changes.joinToString("，") { (name, change) -> "${name}${change.first}" }
        val en = changes.joinToString(", ") { (name, change) -> "$name ${change.second}" }
        return samples to motion.copy(
            summaryZh = "${motion.summaryZh} · 演员走位",
            summaryEn = "${motion.summaryEn} · Actor blocking",
            promptZh = "${motion.promptZh} 按起落幅连续演出：$zh。",
            promptEn = "${motion.promptEn} Follow the A/B blocking: $en. Keep each actor's identity and wardrobe consistent.",
        )
    }
}

enum class MotionType(val zh: String, val en: String, val verbZh: String, val verbEn: String) {
    STATIC("固定机位", "Static locked-off shot", "保持机位静止", "static locked-off camera"),
    DOLLY_IN("推镜", "Dolly In", "向前推近", "dolly in smoothly toward the subject"),
    DOLLY_OUT("拉镜", "Dolly Out", "向后拉远", "dolly out smoothly from the subject"),
    TRUCK_LEFT("左横移", "Truck Left", "向左横移", "truck left laterally"),
    TRUCK_RIGHT("右横移", "Truck Right", "向右横移", "truck right laterally"),
    CRANE_UP("升镜", "Crane Up", "向上升起", "crane up smoothly"),
    CRANE_DOWN("降镜", "Crane Down", "向下降落", "crane down smoothly"),
    ORBIT_LEFT("左环绕", "Orbit Left", "向左弧形环绕", "orbit left around the subject"),
    ORBIT_RIGHT("右环绕", "Orbit Right", "向右弧形环绕", "orbit right around the subject"),
    PAN_LEFT("左摇", "Pan Left", "向左摇镜", "pan left smoothly"),
    PAN_RIGHT("右摇", "Pan Right", "向右摇镜", "pan right smoothly"),
    TILT_UP("上仰", "Tilt Up", "向上仰摇", "tilt up smoothly"),
    TILT_DOWN("下俯", "Tilt Down", "向下俯摇", "tilt down smoothly"),
    DUTCH_TILT_LEFT("左荷兰角", "Dutch Tilt Left", "向左转至荷兰角", "roll left into a Dutch tilt"),
    DUTCH_TILT_RIGHT("右荷兰角", "Dutch Tilt Right", "向右转至荷兰角", "roll right into a Dutch tilt")
}

enum class MotionIntensity(val zh: String, val en: String) {
    SUBTLE("微幅缓慢", "subtle slow"),
    MODERATE("平稳", "smooth steady"),
    DYNAMIC("大幅流畅", "dynamic sweeping")
}

data class MotionAnalysis(
    val primary: MotionType,
    val secondary: MotionType?,
    val intensity: MotionIntensity,
    val durationSeconds: Float,
    val sampleCount: Int,
    val localRightMeters: Float,
    val localUpMeters: Float,
    val localForwardMeters: Float,
    val deltaYawDegrees: Float,
    val deltaPitchDegrees: Float,
    val pathLengthMeters: Float,
    val summaryZh: String,
    val summaryEn: String,
    val promptZh: String,
    val promptEn: String,
    val deltaRollDegrees: Float = 0f,
)

data class MotionClip(
    val samples: List<MotionSample>,
    val analysis: MotionAnalysis,
    val endCamera: Camera,
    val endGuide: File,
    val endImage: String? = null,
    val endSource: String = "生成中",
    val endPoseFile: File? = null,
    val endBlocking: BlockingReport? = null,
)

/** Pure-Kotlin kinematics translator decomposing 6DoF camera poses in local camera space. */
object MotionTranslator {
    private const val LINEAR_MIN = 0.12f
    private const val ANGULAR_MIN = 4.0f

    internal fun wrapAngle(degrees: Float): Float {
        var d = (degrees + 180f) % 360f
        if (d < 0f) d += 360f
        val wrapped = d - 180f
        return if (wrapped == -180f && degrees > 0f) 180f else wrapped
    }

    private data class Candidate(val type: MotionType, val score: Float)

    fun analyze(
        samples: List<MotionSample>,
        focalMm: Int,
        style: Style,
        script: String,
        props: List<Prop>,
        aspectScope: Boolean = false
    ): MotionAnalysis {
        if (samples.size < 2) {
            val cam = samples.firstOrNull()?.camera ?: Camera()
            val (promptZh, promptEn) = buildPrompts(
                MotionType.STATIC, null, MotionIntensity.SUBTLE, 0f,
                cam, cam, focalMm, style, script, props, aspectScope
            )
            return MotionAnalysis(
                primary = MotionType.STATIC,
                secondary = null,
                intensity = MotionIntensity.SUBTLE,
                durationSeconds = 0f,
                sampleCount = samples.size,
                localRightMeters = 0f,
                localUpMeters = 0f,
                localForwardMeters = 0f,
                deltaYawDegrees = 0f,
                deltaPitchDegrees = 0f,
                pathLengthMeters = 0f,
                summaryZh = MotionType.STATIC.zh,
                summaryEn = MotionType.STATIC.en,
                promptZh = promptZh,
                promptEn = promptEn
            )
        }

        var localRight = 0f
        var localUp = 0f
        var localForward = 0f
        var deltaYaw = 0f
        var deltaPitch = 0f
        var deltaRoll = 0f
        var pathLength = 0f

        for (i in 0 until samples.lastIndex) {
            val a = samples[i].camera
            val b = samples[i + 1].camera
            val stepYaw = wrapAngle(b.yaw - a.yaw)
            val stepPitch = b.pitch - a.pitch
            val midYawRad = radians(a.yaw + 0.5f * stepYaw)
            val cosY = cos(midYawRad)
            val sinY = sin(midYawRad)

            val dx = b.position.x - a.position.x
            val dy = b.position.y - a.position.y
            val dz = b.position.z - a.position.z

            // Camera local basis in LensStage: right=(cos,-sin), forward=(-sin,-cos), up=+Y
            localRight += dx * cosY - dz * sinY
            localForward += -dx * sinY - dz * cosY
            localUp += dy
            deltaYaw += stepYaw
            deltaPitch += stepPitch
            deltaRoll += b.roll - a.roll
            pathLength += sqrt(dx * dx + dy * dy + dz * dz)
        }

        val durationSeconds = ((samples.last().timeMs - samples.first().timeMs).coerceAtLeast(0L)) / 1000f

        val candidates = mutableListOf<Candidate>()
        val isOrbit = abs(localRight) >= 0.25f && abs(deltaYaw) >= 10f && (localRight * deltaYaw > 0f)
        if (isOrbit) {
            val orbitType = if (localRight > 0f) MotionType.ORBIT_RIGHT else MotionType.ORBIT_LEFT
            val score = maxOf(abs(localRight) / 0.80f, abs(deltaYaw) / 20f) * 1.15f
            candidates.add(Candidate(orbitType, score))
        } else {
            if (abs(localRight) >= LINEAR_MIN) {
                candidates.add(
                    Candidate(
                        if (localRight > 0f) MotionType.TRUCK_RIGHT else MotionType.TRUCK_LEFT,
                        abs(localRight) / 0.75f
                    )
                )
            }
            if (abs(deltaYaw) >= ANGULAR_MIN) {
                candidates.add(
                    Candidate(
                        if (deltaYaw > 0f) MotionType.PAN_LEFT else MotionType.PAN_RIGHT,
                        abs(deltaYaw) / 18f
                    )
                )
            }
        }

        if (abs(localForward) >= LINEAR_MIN) {
            candidates.add(
                Candidate(
                    if (localForward > 0f) MotionType.DOLLY_IN else MotionType.DOLLY_OUT,
                    abs(localForward) / 0.75f
                )
            )
        }
        if (abs(localUp) >= LINEAR_MIN) {
            candidates.add(
                Candidate(
                    if (localUp > 0f) MotionType.CRANE_UP else MotionType.CRANE_DOWN,
                    abs(localUp) / 0.60f
                )
            )
        }
        if (abs(deltaPitch) >= ANGULAR_MIN) {
            candidates.add(
                Candidate(
                    if (deltaPitch > 0f) MotionType.TILT_UP else MotionType.TILT_DOWN,
                    abs(deltaPitch) / 14f
                )
            )
        }

        if (abs(deltaRoll) >= ANGULAR_MIN) {
            candidates.add(Candidate(
                if (deltaRoll > 0f) MotionType.DUTCH_TILT_LEFT else MotionType.DUTCH_TILT_RIGHT,
                abs(deltaRoll) / 12f
            ))
        }
        candidates.sortByDescending { it.score }

        val primaryCandidate = candidates.firstOrNull()
        val primary = primaryCandidate?.type ?: MotionType.STATIC
        val primaryScore = primaryCandidate?.score ?: 0f
        val secondary = candidates.getOrNull(1)
            ?.takeIf { it.score >= 0.35f && it.score >= primaryScore * 0.30f }
            ?.type

        val intensity = when {
            primary == MotionType.STATIC || primaryScore < 0.65f -> MotionIntensity.SUBTLE
            primaryScore < 1.65f -> MotionIntensity.MODERATE
            else -> MotionIntensity.DYNAMIC
        }

        val summaryZh = buildString {
            append(primary.zh)
            if (secondary != null) append("+").append(secondary.zh)
            append(" · ").append(intensity.zh)
        }
        val summaryEn = buildString {
            append(intensity.en.replaceFirstChar { it.uppercaseChar() }).append(" ").append(primary.en)
            if (secondary != null) append(" with ").append(secondary.en)
        }

        val (promptZh, promptEn) = buildPrompts(
            primary = primary,
            secondary = secondary,
            intensity = intensity,
            durationSeconds = durationSeconds,
            start = samples.first().camera,
            end = samples.last().camera,
            focalMm = focalMm,
            style = style,
            script = script,
            props = props,
            aspectScope = aspectScope
        )

        return MotionAnalysis(
            primary = primary,
            secondary = secondary,
            intensity = intensity,
            durationSeconds = durationSeconds,
            sampleCount = samples.size,
            localRightMeters = localRight,
            localUpMeters = localUp,
            localForwardMeters = localForward,
            deltaYawDegrees = deltaYaw,
            deltaPitchDegrees = deltaPitch,
            pathLengthMeters = pathLength,
            summaryZh = summaryZh,
            summaryEn = summaryEn,
            promptZh = promptZh,
            promptEn = promptEn,
            deltaRollDegrees = deltaRoll,
        )
    }

    fun staticPrompts(
        camera: Camera,
        focalMm: Int,
        style: Style,
        script: String,
        props: List<Prop>,
        aspectScope: Boolean = false
    ): Pair<String, String> = buildPrompts(
        MotionType.STATIC, null, MotionIntensity.SUBTLE, 0f,
        camera, camera, focalMm, style, script, props, aspectScope
    )

    private fun buildPrompts(
        primary: MotionType,
        secondary: MotionType?,
        intensity: MotionIntensity,
        durationSeconds: Float,
        start: Camera,
        end: Camera,
        focalMm: Int,
        style: Style,
        script: String,
        props: List<Prop>,
        aspectScope: Boolean = false
    ): Pair<String, String> {
        val keyLight = props.filter { it.lamp != null }.maxByOrNull { it.lamp!!.intensity }
        val yawRad = radians(start.yaw)
        val lightSide = keyLight?.let {
            val side = if ((it.position.x - start.position.x) * cos(yawRad) -
                (it.position.z - start.position.z) * sin(yawRad) < 0f
            ) "left" else "right"
            side to "${it.lamp!!.gel.label}主光位于画面${if (side == "left") "左侧" else "右侧"}"
        }
        val pitchZh = when {
            start.pitch > 8f -> "低角度仰拍"
            start.pitch < -8f -> "高角度俯拍"
            else -> "平视机位"
        }
        val pitchEn = when {
            start.pitch > 8f -> "low-angle framing"
            start.pitch < -8f -> "high-angle framing"
            else -> "eye-level framing"
        }

        val motionClauseZh = if (primary == MotionType.STATIC) {
            "镜头保持固定机位微动呼吸感，人物姿态与光影质感随时间自然推进。"
        } else {
            val secClause = secondary?.let { "并伴随${it.verbZh}" } ?: ""
            val durText = if (durationSeconds > 0.1f) String.format(Locale.ROOT, "%.1f秒", durationSeconds) else "3秒"
            "镜头在${durText}内以${intensity.zh}的节奏${primary.verbZh}${secClause}，平滑过渡至尾帧构图，严格保持主体身份、服装与空间透视连续一致。"
        }

        val motionClauseEn = if (primary == MotionType.STATIC) {
            "Locked-off static camera with subtle natural atmospheric motion, preserving composition and shadow continuity."
        } else {
            val secClause = secondary?.let { " combined with ${it.verbEn}" } ?: ""
            val durText = if (durationSeconds > 0.1f) String.format(Locale.ROOT, "%.1fs", durationSeconds) else "3.0s"
            "Over ${durText}, execute a ${intensity.en} ${primary.verbEn}${secClause}, transitioning seamlessly to the end frame while preserving character identity, wardrobe, and 3D perspective."
        }

        val sceneText = script.ifBlank { style.example }
        val lightZh = lightSide?.second ?: "柔和环境光照明"
        val lightEn = lightSide?.let { "Key light on camera-${it.first}." } ?: "Soft ambient lighting."
        val aspectTagZh = if (aspectScope) " · 2.39:1 宽银幕" else ""
        val aspectTagEn = if (aspectScope) "2.39:1 anamorphic widescreen cinematic shot" else "16:9 cinematic shot"
        val hasDutchAngle = abs(end.roll - start.roll) >= ANGULAR_MIN || maxOf(abs(start.roll), abs(end.roll)) >= 3f
        val rollZh = if (hasDutchAngle) String.format(Locale.ROOT, " 荷兰角从 %.0f° 到 %.0f°。", start.roll, end.roll) else ""
        val rollEn = if (hasDutchAngle) String.format(Locale.ROOT, " Dutch tilt from %.0f° to %.0f°.", start.roll, end.roll) else ""

        val promptZh = String.format(
            Locale.ROOT,
            "【${style.label} · ${focalMm}mm 电影镜头${aspectTagZh} · ${pitchZh}】${sceneText} ${motionClauseZh}${lightZh}，电影级质感，无字幕无水印。"
        )
        val promptEn = String.format(
            Locale.ROOT,
            "%s, %dmm lens, %s. %s %s %s %s Start camera (%.2f, %.2f, %.2f)m to end (%.2f, %.2f, %.2f)m. Consistent character design and lighting, no text or watermarks.",
            aspectTagEn, focalMm, pitchEn, style.direction, motionClauseEn, lightEn, sceneText,
            start.position.x, start.position.y, start.position.z,
            end.position.x, end.position.y, end.position.z
        )
        return (promptZh + rollZh) to (promptEn + rollEn)
    }
}
