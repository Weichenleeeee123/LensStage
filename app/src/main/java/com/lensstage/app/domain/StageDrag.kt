package com.lensstage.app.domain

import kotlin.math.abs
import kotlin.math.sqrt

internal const val TABLE_DRAG_RESPONSE = .84f

enum class TablePick { ALL, CAST, SELECTED }

internal fun Prop.canPick(mode: TablePick, selectedId: Int): Boolean =
    buildRole != BuildRole.SHELL && when (mode) {
        TablePick.ALL -> true
        TablePick.CAST -> actorAsset != null || lamp != null
        TablePick.SELECTED -> id == selectedId
    }

// Apply gain to the displacement from the initial grip, not to the error each
// frame. Scaling the latter merely delays the motion instead of reducing travel.
internal fun tableRayDelta(start: V3, point: V3, current: V3, fine: Boolean): V3 {
    val gain = if (fine) .25f else 1f
    val offset = start + (point + start * -1f) * gain + current * -1f
    return if (abs(offset.x) < .002f && abs(offset.z) < .002f) V3() else offset * TABLE_DRAG_RESPONSE
}

/** Keep the selection acquired by this gesture stable even if its hit crosses another object. */
internal class PropGestureTarget {
    var id: Int? = null
        private set

    fun lock(candidate: Int, selected: Int, select: (Int) -> Unit): Boolean {
        if (id != null) return false
        id = candidate
        if (candidate != selected) select(candidate)
        return true
    }

    fun clear() {
        id = null
    }
}

internal data class StageDragRay(val origin: V3, val direction: V3, val maxDistance: Float) {
    fun hitAtHeight(height: Float): V3? {
        val length = sqrt(direction.x * direction.x + direction.y * direction.y + direction.z * direction.z)
        if (!length.isFinite() || length <= 0f || abs(direction.y) < .10f * length) return null
        val distance = (height - origin.y) * length / direction.y
        if (!distance.isFinite() || distance !in 0f..maxDistance) return null
        val hit = origin + direction * (distance / length)
        return hit.copy(y = height).takeIf { it.x.isFinite() && it.z.isFinite() }
    }
}

internal class FloorDragAnchor private constructor(private val height: Float, private val offset: V3) {
    fun target(ray: StageDragRay): V3? = ray.hitAtHeight(height)?.plus(offset)

    companion object {
        fun start(position: V3, ray: StageDragRay): FloorDragAnchor? =
            ray.hitAtHeight(position.y)?.let { hit -> FloorDragAnchor(position.y, position + hit * -1f) }
    }
}

internal fun stageDragInput(delta: V3, tabletop: Boolean): V3? {
    if (!delta.x.isFinite() || !delta.y.isFinite() || !delta.z.isFinite()) return null
    if (tabletop && delta.x * delta.x + delta.y * delta.y + delta.z * delta.z < .3f * .3f) return null
    return delta
}

/** Only an untracked pointer can start in screen space. Spatial input wins for the rest of the gesture. */
internal class StageDragInput(untrackedPointer: Boolean) {
    var planar: Boolean = untrackedPointer
        private set

    fun pixels(delta: V3, tabletop: Boolean, untrackedPointer: Boolean): V3? {
        planar = planar && untrackedPointer && abs(delta.z) <= .5f
        val input = stageDragInput(delta, tabletop) ?: return null
        // View up is positive Y and view forward is negative Z.
        return if (planar) V3(input.x, 0f, -input.y) else input
    }
}

internal fun moveStageProp(prop: Prop, delta: V3): Prop {
    val light = prop.lamp != null
    val target = prop.position + if (light) delta else delta.copy(y = 0f)
    val bounded = boundStageProp(prop.copy(position = target))
    return if (light) bounded else bounded.copy(position = bounded.position.copy(y = prop.position.y))
}

fun moveCameraFromMrTable(camera: Camera, mrDelta: V3): Camera =
    camera.copy(position = camera.position + mrTableDeltaToCameraDelta(mrDelta)).bounded()
