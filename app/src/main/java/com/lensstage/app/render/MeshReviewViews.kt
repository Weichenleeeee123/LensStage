package com.lensstage.app.render

import com.lensstage.app.domain.*
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

private fun axisFit(
    direction: V3,
    center: V3,
    width: Float,
    height: Float,
    depth: Float,
    yaw: Float,
    pitch: Float,
    minDistance: Float = .4f,
    margin: Float = 1.10f,
): CameraSetup {
    val lens = 50
    val fit = maxOf(width, height * 16f / 9f) * lens / 36f
    val distance = depth * .5f + maxOf(minDistance, fit * margin)
    return CameraSetup(Camera(center + direction * distance, yaw, pitch), lens)
}

private fun obliqueCamera(
    center: V3,
    radius: Float,
    yaw: Float,
    elev: Float,
    lens: Int,
    distanceScale: Float,
    minDistance: Float,
): CameraSetup {
    val yRad = radians(yaw)
    val eRad = radians(elev)
    val dir = V3(sin(yRad) * cos(eRad), sin(eRad), cos(yRad) * cos(eRad))
    val dist = maxOf(minDistance, radius * distanceScale)
    return CameraSetup(Camera(center + dir * dist, yaw, -elev), lens)
}

/** The first view keeps the director's lens. The other three fit the whole set. */
internal fun reviewViews(props: List<Prop>, current: CameraSetup): List<CameraSetup> {
    val content = props.filter { it.lamp == null }
    if (content.isEmpty()) return List(4) { current }
    val bounds = content.map(::propBounds).reduce(Bounds3::union)
    val size = bounds.max + bounds.min * -1f
    return listOf(
        current,
        axisFit(V3(z = 1f), bounds.center, size.x, size.y, size.z, 0f, 0f),
        axisFit(V3(x = 1f), bounds.center, size.z, size.y, size.x, 90f, 0f),
        axisFit(V3(y = 1f), bounds.center, size.x, size.z, size.y, 0f, -90f),
    )
}

internal fun layoutReviewViews(props: List<Prop>, current: CameraSetup): List<CameraSetup> {
    val content = props.filter { it.lamp == null }
    if (content.isEmpty()) return List(4) { current }
    val bounds = content.map(::propBounds).reduce(Bounds3::union)
    val size = bounds.max + bounds.min * -1f
    val radius = hypot(hypot(size.x, size.z), size.y) * .5f
    return listOf(
        current,
        axisFit(V3(y = 1f), bounds.center, size.x, size.z, size.y, 0f, -90f, minDistance = .8f, margin = 1.15f),
        obliqueCamera(bounds.center, radius, yaw = 28f, elev = 32f, lens = 35, distanceScale = 2.25f, minDistance = 1.2f),
        obliqueCamera(bounds.center, radius, yaw = -28f, elev = 32f, lens = 35, distanceScale = 2.25f, minDistance = 1.2f),
    )
}

internal fun standaloneModelViews(model: Model.CodeMesh): List<CameraSetup> {
    val bounds = propBounds(Prop(1, model, V3()))
    val size = bounds.max + bounds.min * -1f
    val radius = hypot(hypot(size.x, size.z), size.y) * .5f
    return listOf(
        obliqueCamera(bounds.center, radius, yaw = 32f, elev = 20f, lens = 35, distanceScale = 2.35f, minDistance = .45f),
        axisFit(V3(z = 1f), bounds.center, size.x, size.y, size.z, 0f, 0f),
        axisFit(V3(x = 1f), bounds.center, size.z, size.y, size.x, 90f, 0f),
        axisFit(V3(y = 1f), bounds.center, size.x, size.z, size.y, 0f, -90f),
    )
}

internal data class ReviewRect(val left: Float, val top: Float, val right: Float, val bottom: Float)

private fun projectUv(point: V3, setup: CameraSetup, matrix: FloatArray): Pair<Float, Float>? {
    val rel = point + setup.camera.position * -1f
    fun component(i: Int) = matrix[i] * rel.x + matrix[i + 1] * rel.y + matrix[i + 2] * rel.z
    val depth = -component(8)
    if (depth < CAMERA_NEAR) return null
    val scale = setup.focal / (36f * depth)
    return (.5f + component(0) * scale) to (.5f - component(4) * scale * 16f / 9f)
}

internal fun reviewPoint(point: V3, setup: CameraSetup): Pair<Float, Float>? {
    val camera = setup.camera
    val matrix = Mat4.rotateEulerDeg(camera.pitch, camera.yaw, camera.roll).m
    val (u, v) = projectUv(point, setup, matrix) ?: return null
    return if (u in .02f..0.98f && v in .02f..0.98f) u to v else null
}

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
            val (u, v) = projectUv(V3(x, y, z), setup, matrix) ?: return null
            left = minOf(left, u)
            right = maxOf(right, u)
            top = minOf(top, v)
            bottom = maxOf(bottom, v)
        }
    return if (left < right && top < bottom) ReviewRect(left, top, right, bottom) else null
}
