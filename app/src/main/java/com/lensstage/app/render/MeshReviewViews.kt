package com.lensstage.app.render

import com.lensstage.app.domain.*

/** The first view keeps the director's lens. The other three fit the whole set. */
internal fun reviewViews(props: List<Prop>, current: CameraSetup): List<CameraSetup> {
    val bounds = props.filter { it.lamp == null }.map(::propBounds).reduce(Bounds3::union)
    val size = bounds.max + bounds.min * -1f
    fun axis(direction: V3, width: Float, height: Float, depth: Float, yaw: Float, pitch: Float): CameraSetup {
        val lens = 50
        val fit = maxOf(width, height * 16f / 9f) * lens / 36f
        val distance = depth * .5f + maxOf(.4f, fit * 1.10f)
        return CameraSetup(Camera(bounds.center + direction * distance, yaw, pitch), lens)
    }
    return listOf(current,
        axis(V3(z = 1f), size.x, size.y, size.z, 0f, 0f),
        axis(V3(x = 1f), size.z, size.y, size.x, 90f, 0f),
        axis(V3(y = 1f), size.x, size.z, size.y, 0f, -90f))
}

internal data class ReviewRect(val left: Float, val top: Float, val right: Float, val bottom: Float)

/** Normalized 16:9 coordinates matching GuideRenderer's rotated view and inverted readback. */
internal fun reviewRect(bounds: Bounds3, setup: CameraSetup): ReviewRect? {
    val camera = setup.camera
    val matrix = Mat4.rotateEulerDeg(camera.pitch, camera.yaw, camera.roll).m
    var left = 1f
    var top = 1f
    var right = 0f
    var bottom = 0f
    for (x in listOf(bounds.min.x, bounds.max.x)) for (y in listOf(bounds.min.y, bounds.max.y))
        for (z in listOf(bounds.min.z, bounds.max.z)) {
            val point = V3(x, y, z) + camera.position * -1f
            fun component(i: Int) = matrix[i]*point.x + matrix[i+1]*point.y + matrix[i+2]*point.z
            val depth = -component(8)
            if (depth < CAMERA_NEAR) return null
            val scale = setup.focal / (36f * depth)
            val u = .5f + component(0) * scale
            val v = .5f - component(4) * scale * 16f / 9f
            left = minOf(left, u)
            right = maxOf(right, u)
            top = minOf(top, v)
            bottom = maxOf(bottom, v)
        }
    return if (left < right && top < bottom) ReviewRect(left, top, right, bottom) else null
}
