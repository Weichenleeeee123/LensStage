package com.lensstage.app.domain

import kotlin.math.atan

/** 36 mm horizontal sensor, cropped to 16:9. The SDK takes vertical FOV in degrees. */
fun verticalFov(mm: Int): Float = Math.toDegrees(2 * atan(36.0 * 9 / 16 / (2 * mm))).toFloat()

data class SetSurface(val center: V3, val size: V3, val shade: Float)
val studioSurfaces = listOf(
    SetSurface(V3(0f,-.07f,0f),V3(5.15f,.14f,3.55f),.32f),
    SetSurface(V3(0f,-.20f,0f),V3(45f,.1f,45f),.20f),
    SetSurface(V3(0f,4f,-7f),V3(30f,10f,.12f),.25f)
)
