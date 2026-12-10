package com.lensstage.app.domain

import kotlin.math.pow

/** Miniature transform in the receiving space, with PICO's pitch/yaw/roll in degrees. */
data class TableAnchor(val position: V3, val rotation: V3, val scale: Float) {
    val valid: Boolean get() = position != V3() && position.isFinite() && rotation.isFinite() &&
        scale.isFinite() && scale > 0f && scale < 1f

    companion object {
        fun calibrated(scale: Float) = TableAnchor(V3(0f, 1.05f, -1.35f), V3(15f, -9f, 0f), scale)
    }
}

internal const val STAGE_EYE_HEIGHT = 1.43f
internal const val STAGE_TRAVEL_NANOS = 1_050_000_000L
internal const val MAX_STAGE_FRAME_NANOS = 33_000_000L

enum class FramingMode {
    FOLLOW, HANDHELD, LOCKED;

    internal fun withGrip(held: Boolean): FramingMode = when {
        held -> HANDHELD
        this == HANDHELD -> LOCKED
        else -> this
    }
}

/** Keeps one delayed display callback from skipping a large portion of the handoff. */
internal class StageTravelClock {
    var elapsedNanos: Long = 0
        private set

    fun advance(frameDeltaNanos: Long) {
        elapsedNanos = (elapsedNanos + frameDeltaNanos.coerceIn(0L, MAX_STAGE_FRAME_NANOS))
            .coerceAtMost(STAGE_TRAVEL_NANOS)
    }
}

internal data class StageTransitionFrame(
    val yaw: Float,
    val worldPosition: V3,
    val worldRotation: V3,
    val scale: Float,
    val deck: SetSurface,
    val skyAlpha: Float,
)

/** The physical floor stays at y = 0. Only explicit joystick travel moves the stage origin. */
data class StageOrigin(val x: Float, val z: Float, val yaw: Float) {
    fun walk(right: Float, forward: Float, turn: Float): StageOrigin {
        val position = Camera(V3(x, STAGE_EYE_HEIGHT, z), yaw).translate(right, 0f, forward).bounded().position
        return StageOrigin(position.x, position.z, MotionTranslator.wrapAngle(yaw + turn))
    }

    companion object {
        fun at(camera: Camera) = StageOrigin(camera.position.x, camera.position.z, camera.yaw)
    }
}

internal fun opticalStageScale(startScale: Float, u: Float): Float = when {
    u <= 0f -> startScale
    u >= 1f -> 1f
    else -> startScale * (1f / startScale).pow(u)
}

internal fun stageSkyAlpha(progress: Float): Float {
    if (progress <= .22f) return 0f
    if (progress >= .88f) return 1f
    val phase = (progress - .22f) / (.88f - .22f)
    return phase * phase * (3f - 2f * phase)
}

internal fun stageTravelProgress(elapsedNanos: Long, returning: Boolean): Float {
    val progress = (elapsedNanos.toFloat() / STAGE_TRAVEL_NANOS).coerceIn(0f, 1f)
    return if (returning) 1f - progress else progress
}

internal fun stageTransitionFrame(
    progress: Float, anchor: TableAnchor, origin: StageOrigin, miniatureDeck: SetSurface,
): StageTransitionFrame {
    val start = V3(anchor.position.x, anchor.position.y - STAGE_EYE_HEIGHT, anchor.position.z)
    val finish = V3(-origin.x, -STAGE_EYE_HEIGHT, -origin.z)
    if (progress <= 0f) {
        return StageTransitionFrame(0f, start, anchor.rotation, anchor.scale, miniatureDeck, 0f)
    }
    if (progress >= 1f) {
        return StageTransitionFrame(-origin.yaw, finish, V3(), 1f, studioDeck, 1f)
    }
    val u = if (progress < .5f) 4f * progress.pow(3) else 1f - 4f * (1f - progress).pow(3)
    val scale = opticalStageScale(anchor.scale, u)
    // Keep the expansion rooted at the table early, and approach the 1:1 camera as scale grows.
    val travel = (scale - anchor.scale) / (1f - anchor.scale)
    val deck = if (miniatureDeck == studioDeck) studioDeck else studioDeck.copy(
        center = mix(miniatureDeck.center, studioDeck.center, u),
        size = mix(miniatureDeck.size, studioDeck.size, u),
    )
    val remaining = 1f - u
    return StageTransitionFrame(-origin.yaw * u, mix(start, finish, travel),
        V3(shortestAngle(anchor.rotation.x), shortestAngle(anchor.rotation.y), shortestAngle(anchor.rotation.z)) * remaining,
        scale, deck, stageSkyAlpha(progress))
}

private fun V3.isFinite() = x.isFinite() && y.isFinite() && z.isFinite()
private fun mix(from: V3, to: V3, u: Float) = from * (1f - u) + to * u
private fun shortestAngle(value: Float): Float = ((value % 360f + 540f) % 360f) - 180f
