package com.lensstage.app.render

import com.lensstage.app.domain.*
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.roundToInt

internal const val POSE_WIDTH = 1024
internal const val POSE_HEIGHT = 576
internal const val MIN_VISIBLE_PIXELS = 30
internal const val DEPTH_BIAS_METERS = 0.08f

private const val BLACK_ARGB = 0xFF000000.toInt()
private const val BONE_ARGB = 0xFFD8D8D8.toInt()
private const val JOINT_ARGB = 0xFFFFFFFF.toInt()

internal data class PoseRasterResult(
    val argbPixels: IntArray?,
    val blocking: BlockingReport,
)

internal fun encodeLinearDepthBytes(
    depthMeters: Float,
    near: Float = CAMERA_NEAR,
    far: Float = CAMERA_FAR,
): Pair<Int, Int> {
    val norm = ((depthMeters - near) / (far - near)).coerceIn(0f, 1f)
    val q = (norm * 65535f).roundToInt().coerceIn(0, 65535)
    return (q ushr 8) to (q and 0xFF)
}

internal fun decodeLinearDepth(
    gByte: Int,
    bByte: Int,
    near: Float = CAMERA_NEAR,
    far: Float = CAMERA_FAR,
): Float {
    val q = ((gByte and 0xFF) shl 8) or (bByte and 0xFF)
    return near + (q / 65535f) * (far - near)
}

internal fun rasterizePoseMap(
    props: List<Prop>,
    camera: Camera,
    focalMm: Int,
    aspectScope: Boolean,
    idDepthRgba: ByteArray,
    width: Int = POSE_WIDTH,
    height: Int = POSE_HEIGHT,
): PoseRasterResult {
    require(idDepthRgba.size == width * height * 4) {
        "Expected ${width * height * 4} RGBA bytes, got ${idDepthRgba.size}"
    }
    val matteHeight = if (aspectScope) scopeBarPixels(width, height) else 0
    val activeTop = matteHeight
    val activeBottom = height - matteHeight

    val minPx = IntArray(256) { width }
    val maxPx = IntArray(256) { -1 }
    val minPy = IntArray(256) { height }
    val maxPy = IntArray(256) { -1 }
    val counts = IntArray(256)

    for (py in activeTop until activeBottom) {
        val rowOff = py * width * 4
        for (px in 0 until width) {
            val id = idDepthRgba[rowOff + px * 4].toInt() and 0xFF
            if (id > 0) {
                counts[id]++
                if (px < minPx[id]) minPx[id] = px
                if (px > maxPx[id]) maxPx[id] = px
                if (py < minPy[id]) minPy[id] = py
                if (py > maxPy[id]) maxPy[id] = py
            }
        }
    }

    fun isVisible(actorId: Int, sx: Float, sy: Float, depthMeters: Float): Boolean {
        val px = sx.roundToInt()
        val py = sy.roundToInt()
        if (px !in 0 until width || py !in activeTop until activeBottom) return false
        val off = (py * width + px) * 4
        val pixId = idDepthRgba[off].toInt() and 0xFF
        if (pixId == actorId) return true
        val pixDepth = decodeLinearDepth(
            idDepthRgba[off + 1].toInt() and 0xFF,
            idDepthRgba[off + 2].toInt() and 0xFF,
        )
        return depthMeters <= pixDepth + DEPTH_BIAS_METERS
    }

    val rawSkeletons = actorSkeletons(props, camera, focalMm, width, height)
    val visiblePixels = mutableMapOf<Int, Int>()
    val measuredBounds = mutableMapOf<Int, ScreenBounds>()
    val jointVisibility = mutableMapOf<Pair<Int, Int>, BooleanArray>()

    for (skel in rawSkeletons) {
        val id = skel.actorId
        val count = if (id in 1..255) counts[id] else 0
        visiblePixels[id] = count
        if (count >= MIN_VISIBLE_PIXELS && id !in measuredBounds) {
            measuredBounds[id] = ScreenBounds(
                minX = minPx[id] * 100f / width,
                maxX = (maxPx[id] + 1) * 100f / width,
                minY = minPy[id] * 100f / height,
                maxY = (maxPy[id] + 1) * 100f / height,
            )
        }
        val mask = BooleanArray(skel.joints.size) { idx ->
            val joint = skel.joints[idx]
            isVisible(id, joint.x, joint.y, joint.depthMeters)
        }
        jointVisibility[id to skel.figureIndex] = mask
    }

    val blocking = analyzeBlocking(
        props = props,
        camera = camera,
        focalMm = focalMm,
        aspectScope = aspectScope,
        width = width,
        height = height,
        measuredBounds = measuredBounds,
        jointVisibility = jointVisibility,
        visiblePixels = visiblePixels,
    )
    if (blocking.actors.isEmpty()) {
        return PoseRasterResult(null, blocking)
    }

    val pixels = IntArray(width * height) { BLACK_ARGB }
    fun drawDisc(cx: Float, cy: Float, radius: Float, argb: Int) {
        val r2 = radius * radius
        val x0 = maxOf(0, floor(cx - radius).toInt())
        val x1 = minOf(width - 1, ceil(cx + radius).toInt())
        val y0 = maxOf(activeTop, floor(cy - radius).toInt())
        val y1 = minOf(activeBottom - 1, ceil(cy + radius).toInt())
        for (py in y0..y1) {
            val dy = py - cy
            val rowOff = py * width
            for (px in x0..x1) {
                val dx = px - cx
                if (dx * dx + dy * dy <= r2) {
                    pixels[rowOff + px] = argb
                }
            }
        }
    }

    for (skel in blocking.skeletons) {
        for ((aIdx, bIdx) in skel.edges) {
            val ja = skel.joints[aIdx]
            val jb = skel.joints[bIdx]
            val steps = maxOf(1, ceil(hypot(jb.x - ja.x, jb.y - ja.y)).toInt())
            for (s in 0..steps) {
                val t = s.toFloat() / steps
                val sx = ja.x + (jb.x - ja.x) * t
                val sy = ja.y + (jb.y - ja.y) * t
                val sDepth = ja.depthMeters + (jb.depthMeters - ja.depthMeters) * t
                if (isVisible(skel.actorId, sx, sy, sDepth)) {
                    drawDisc(sx, sy, 1.6f, BONE_ARGB)
                }
            }
        }
        for ((idx, joint) in skel.joints.withIndex()) {
            if (joint.visible) {
                drawDisc(joint.x, joint.y, if (idx == 0) 5.5f else 3.5f, JOINT_ARGB)
            }
        }
    }
    return PoseRasterResult(pixels, blocking)
}
