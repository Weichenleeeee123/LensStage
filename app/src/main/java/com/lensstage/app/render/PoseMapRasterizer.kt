package com.lensstage.app.render

import com.lensstage.app.domain.*
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.roundToInt

internal const val POSE_WIDTH = 1024
internal const val POSE_HEIGHT = 576
internal const val MIN_VISIBLE_PIXELS = 30
internal const val DEPTH_BIAS_METERS = 0.09f

private const val BONE_LIGHT = 191
private const val HEAD_LIGHT = 245
private const val JOINT_LIGHT = 255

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

    fun isPixelVisible(actorId: Int, px: Int, py: Int, depthMeters: Float): Boolean {
        if (px !in 0 until width || py !in activeTop until activeBottom || depthMeters <= MIN_ACTOR_DEPTH_METERS) {
            return false
        }
        val off = (py * width + px) * 4
        val pixId = idDepthRgba[off].toInt() and 0xFF
        if (pixId == actorId) return true
        val pixDepth = decodeLinearDepth(
            idDepthRgba[off + 1].toInt() and 0xFF,
            idDepthRgba[off + 2].toInt() and 0xFF,
        )
        return depthMeters <= pixDepth + DEPTH_BIAS_METERS
    }

    fun isVisible(actorId: Int, sx: Float, sy: Float, depthMeters: Float): Boolean {
        if (depthMeters <= MIN_ACTOR_DEPTH_METERS || !sx.isFinite() || !sy.isFinite()) return false
        return isPixelVisible(actorId, sx.roundToInt(), sy.roundToInt(), depthMeters)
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

    val luma = IntArray(width * height)
    val factor = focalMm * width / 36f
    fun drawDot(actorId: Int, vx: Float, vy: Float, sampleDepth: Float, r: Float, light: Int) {
        if (sampleDepth <= MIN_ACTOR_DEPTH_METERS || !vx.isFinite() || !vy.isFinite()) return
        val radius = ceil(r + 1f).toInt()
        val x0 = maxOf(0, vx.toInt() - radius)
        val x1 = minOf(width - 1, vx.toInt() + radius)
        val y0 = maxOf(activeTop, vy.toInt() - radius)
        val y1 = minOf(activeBottom - 1, vy.toInt() + radius)
        for (py in y0..y1) {
            val dy = py + 0.5f - vy
            val rowOff = py * width
            for (px in x0..x1) {
                if (!isPixelVisible(actorId, px, py, sampleDepth)) continue
                val dx = px + 0.5f - vx
                val coverage = (r + 0.5f - hypot(dx, dy)).coerceIn(0f, 1f)
                val v = (coverage * light).toInt()
                if (v > luma[rowOff + px]) {
                    luma[rowOff + px] = v
                }
            }
        }
    }

    for (skel in blocking.skeletons) {
        val hipDepth = skel.joints[2].depthMeters.takeIf { it > MIN_ACTOR_DEPTH_METERS }
            ?: skel.joints.firstOrNull { it.depthMeters > MIN_ACTOR_DEPTH_METERS }?.depthMeters
            ?: 4f
        val strokeWidth = (factor / hipDepth * 0.033f).coerceIn(1.9f, 4f)
        for ((aIdx, bIdx) in skel.edges) {
            val ja = skel.joints[aIdx]
            val jb = skel.joints[bIdx]
            if (ja.depthMeters <= MIN_ACTOR_DEPTH_METERS || jb.depthMeters <= MIN_ACTOR_DEPTH_METERS) continue
            val invZa = 1f / ja.depthMeters
            val invZb = 1f / jb.depthMeters
            val steps = ceil(hypot(jb.x - ja.x, jb.y - ja.y) * 2f).toInt().coerceAtLeast(1)
            for (s in 0..steps) {
                val t = s.toFloat() / steps
                val sx = ja.x + (jb.x - ja.x) * t
                val sy = ja.y + (jb.y - ja.y) * t
                val invZ = invZa + (invZb - invZa) * t
                drawDot(skel.actorId, sx, sy, 1f / invZ, 0.52f * strokeWidth, BONE_LIGHT)
            }
            drawDot(skel.actorId, ja.x, ja.y, ja.depthMeters, 1.06f * strokeWidth, JOINT_LIGHT)
            drawDot(skel.actorId, jb.x, jb.y, jb.depthMeters, 1.06f * strokeWidth, JOINT_LIGHT)
        }
        val head = skel.joints[0]
        if (head.depthMeters > MIN_ACTOR_DEPTH_METERS) {
            drawDot(skel.actorId, head.x, head.y, head.depthMeters, 2.25f * strokeWidth, HEAD_LIGHT)
        }
    }

    val pixels = IntArray(width * height) { i ->
        val v = luma[i]
        (0xFF shl 24) or (v shl 16) or (v shl 8) or v
    }
    return PoseRasterResult(pixels, blocking)
}
