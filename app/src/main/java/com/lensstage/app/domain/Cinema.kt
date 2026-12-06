package com.lensstage.app.domain

import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.sqrt
import kotlin.math.tan

/** 36 mm horizontal sensor, cropped to 16:9. The SDK takes vertical FOV in degrees. */
fun verticalFov(mm: Int): Float = Math.toDegrees(2 * atan(36.0 * 9 / 16 / (2 * mm))).toFloat()

data class FrustumDimensions(val halfWidth: Float, val halfHeight: Float, val depth: Float)

fun cameraFrustum(mm: Int, depth: Float = 2.0f, aspect: Float = 16f / 9f): FrustumDimensions {
    val halfHeight = tan(Math.toRadians(verticalFov(mm) / 2.0)).toFloat() * depth
    return FrustumDimensions(halfHeight * aspect, halfHeight, depth)
}

data class RayOrientation(val pitchDeg: Float, val yawDeg: Float, val length: Float)

/** Computes Euler pitch/yaw (degrees) rotating a -Z unit strut toward (dx, dy, dz). */
fun frustumRayOrientation(dx: Float, dy: Float, dz: Float): RayOrientation {
    val length = sqrt(dx * dx + dy * dy + dz * dz)
    val horiz = sqrt(dx * dx + dz * dz)
    val yawDeg = Math.toDegrees(atan2(-dx.toDouble(), -dz.toDouble())).toFloat()
    val pitchDeg = Math.toDegrees(atan2(dy.toDouble(), horiz.toDouble())).toFloat()
    return RayOrientation(pitchDeg, yawDeg, length)
}

/** Computes top/bottom letterbox bar height for overlaying an aspect mask onto a 16:9 screen. */
fun scopeBarHeight(screenWidth: Float, screenHeight: Float, scopeAspect: Float = 2.39f): Float =
    ((screenHeight - screenWidth / scopeAspect) / 2f).coerceAtLeast(0f)

private const val MR_CAMERA_HEIGHT_SCALE = .65f
private const val MR_CAMERA_DEPTH_SCALE = .37f

/** Maps full-scale set camera coordinates into the MR tabletop clip volume (front deck apron). */
fun mrTableCameraPosition(position: V3): V3 = V3(
    x = position.x.coerceIn(-2.25f, 2.25f),
    y = (position.y * MR_CAMERA_HEIGHT_SCALE).coerceIn(0.35f, 1.85f),
    z = (position.z * MR_CAMERA_DEPTH_SCALE).coerceIn(-1.55f, 1.60f)
)

fun mrTableDeltaToCameraDelta(mrDelta: V3): V3 =
    V3(mrDelta.x, mrDelta.y / MR_CAMERA_HEIGHT_SCALE, mrDelta.z / MR_CAMERA_DEPTH_SCALE)

data class SetSurface(val center: V3, val size: V3, val shade: Float)
val studioSurfaces = listOf(
    studioDeck,
    SetSurface(V3(0f,-.20f,0f),V3(36f,.1f,36f),.20f)
)
