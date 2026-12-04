package com.lensstage.app.render

import com.lensstage.app.domain.Style
import com.lensstage.app.domain.V3
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin

internal data class SurfaceFinish(val roughness: Float, val metallic: Float)

internal fun surfaceFinish(r: Float, g: Float, b: Float): SurfaceFinish {
    val max = maxOf(r, g, b)
    val min = minOf(r, g, b)
    val saturation = if (max > 0f) (max - min) / max else 0f
    val light = .2126f * r + .7152f * g + .0722f * b
    return when {
        g > maxOf(r, b) + .085f && saturation > .26f -> SurfaceFinish(.80f, 0f)
        light < .45f && max < .60f && (b > r + .035f || g > r + .075f) -> SurfaceFinish(.36f, .24f)
        saturation > .45f && r > .37f && r > g * 1.22f && r > b * 1.30f -> SurfaceFinish(.34f, .06f)
        saturation < .38f && light > .34f -> SurfaceFinish(.84f, 0f)
        else -> SurfaceFinish(.68f, .02f)
    }
}

internal data class StudioFill(val rgb: V3, val lux: Float)

internal fun studioFill(style: Style): StudioFill = when (style) {
    Style.RAIN -> StudioFill(V3(.68f, .82f, 1f), 430f)
    Style.NEON -> StudioFill(V3(.79f, .71f, 1f), 500f)
    Style.SUN -> StudioFill(V3(1f, .87f, .71f), 900f)
}

/** Deterministic surface pixels. Floor noise and stone bonding wrap in both directions. */
internal object StudioTextures {
    const val FLOOR_SIZE = 512
    const val SKY_WIDTH = 1024
    const val SKY_HEIGHT = 512

    data class FloorPixels(val color: IntArray, val roughness: IntArray)

    fun floor(style: Style): FloorPixels {
        val color = IntArray(FLOOR_SIZE * FLOOR_SIZE)
        val roughness = IntArray(color.size)
        val slabs = if (style == Style.SUN) 4 else 6
        val base = when (style) {
            Style.RAIN -> V3(78f, 96f, 99f)
            Style.NEON -> V3(50f, 51f, 61f)
            Style.SUN -> V3(159f, 139f, 115f)
        }
        for (y in 0 until FLOOR_SIZE) {
            val v = (y + .5f) / FLOOR_SIZE
            val row = (v * slabs).toInt()
            for (x in 0 until FLOOR_SIZE) {
                val u = (x + .5f) / FLOOR_SIZE
                val across = u * slabs + (row % 2) * .5f
                val tileU = across - floor(across)
                val tileV = v * slabs - row
                val edge = minOf(tileU, 1f - tileU, tileV, 1f - tileV)
                val joint = if (style == Style.NEON) 0f else 1f - smooth(.010f, .033f, edge)
                val aggregate = (noise(u, v, 67, 63, 12) - .5f) * 18f +
                    (noise(u, v, 19, 17, 20) - .5f) * 12f +
                    (hash(x, y, 61) - .5f) * if (style == Style.NEON) 21f else 11f
                val tileVariation = if (style == Style.NEON) 0f else
                    (hash(across.toInt() % slabs, row, 90) - .5f) * 26f
                val waterField = noise(u, v, 4, 4, 23) * .76f + noise(u, v, 11, 9, 27) * .24f
                val wet = when (style) {
                    Style.RAIN -> smooth(.44f, .62f, waterField)
                    Style.NEON -> smooth(.57f, .73f, waterField)
                    Style.SUN -> 0f
                }
                val level = aggregate + tileVariation - joint * 28f - wet * 17f
                val tint = if (style == Style.NEON) wet * (6f + 7f * sin((u * 2f + v) * 2f * PI).toFloat()) else wet * 2f
                val i = y * FLOOR_SIZE + x
                color[i] = rgb(base.x + level + tint, base.y + level, base.z + level + wet * 5f - tint * .35f)
                val mineral = noise(u, v, 24, 20, 43)
                val finish = when (style) {
                    Style.RAIN -> mix(.58f + .14f * mineral, .16f + .08f * mineral, wet)
                    Style.NEON -> mix(.58f + .16f * mineral, .22f + .08f * mineral, wet)
                    Style.SUN -> .66f + .22f * mineral
                }
                val gray = finish * 255f
                roughness[i] = rgb(gray, gray, gray)
            }
        }
        return FloorPixels(color, roughness)
    }

    /** Equirectangular grading with periodic cloud bands and a low, distant horizon. */
    fun sky(style: Style): IntArray {
        val zenith = when (style) {
            Style.RAIN -> V3(10f, 15f, 43f)
            Style.NEON -> V3(21f, 10f, 40f)
            Style.SUN -> V3(27f, 73f, 151f)
        }
        val horizon = when (style) {
            Style.RAIN -> V3(37f, 59f, 91f)
            Style.NEON -> V3(83f, 33f, 98f)
            Style.SUN -> V3(222f, 137f, 86f)
        }
        val cloudTint = when (style) {
            Style.RAIN -> V3(35f, 70f, 92f)
            Style.NEON -> V3(62f, 37f, 94f)
            Style.SUN -> V3(111f, 74f, 55f)
        }
        val pixels = IntArray(SKY_WIDTH * SKY_HEIGHT)
        val lights = FloatArray(SKY_WIDTH) { x ->
            val u = (x + .5f) / SKY_WIDTH
            noise(u, .37f, 7, 3, 65)
        }
        for (y in 0 until SKY_HEIGHT) {
            val v = (y + .5f) / SKY_HEIGHT
            val elevation = 1f - 2f * v
            val horizonFade = exp(-abs(elevation) * if (style == Style.SUN) 3.8f else 6f)
            val cloudVisibility = smooth(-.035f, .08f, elevation) * (1f - smooth(.43f, .84f, elevation))
            val below = smooth(0f, .31f, -elevation) * .86f
            for (x in 0 until SKY_WIDTH) {
                val u = (x + .5f) / SKY_WIDTH
                val broad = noise(u + .07f * v, v, 7, 21, 31)
                val filament = noise(u + .13f * v, v, 17, 42, 22)
                val veil = smooth(.47f, .79f, broad * .74f + filament * .26f) * cloudVisibility
                val glowBand = exp(-abs(elevation - .017f) * 19f)
                val horizonGlow = when (style) {
                    Style.RAIN -> V3(69f, 39f, 11f) * (lights[x] * lights[x] * glowBand)
                    Style.NEON -> V3((1f - lights[x]) * 77f, lights[x] * 63f, 74f) * glowBand
                    Style.SUN -> {
                        val du = abs(u - .085f).let { minOf(it, 1f - it) }
                        val distance = du * du * 4.8f + (elevation - .077f) * (elevation - .077f)
                        V3(117f, 96f, 52f) * (exp(-distance * 66f) + 1f - smooth(.00014f, .00031f, distance))
                    }
                }
                val haze = zenith * (1f - horizonFade) + horizon * horizonFade + cloudTint * veil + horizonGlow
                val city = if (style == Style.SUN) 0f else skyline(u, elevation)
                val silhouette = haze * (1f - city * .56f)
                val grad = silhouette * (1f - below)
                pixels[y * SKY_WIDTH + x] = rgb(grad.x, grad.y, grad.z)
            }
        }
        return pixels
    }

    private fun skyline(u: Float, elevation: Float): Float {
        val block = (u * 112f).toInt()
        val height = (.004f + .034f * hash(block, 2, 71))
        return if (elevation in -.021f..height) (1f - smooth(height - .004f, height, elevation)) * .62f else 0f
    }

    private fun noise(u: Float, v: Float, nx: Int, ny: Int, seed: Int): Float {
        val x = u * nx
        val y = v * ny
        val ix = floor(x).toInt()
        val iy = floor(y).toInt()
        val fx = smooth(0f, 1f, x - ix)
        val fy = smooth(0f, 1f, y - iy)
        val x0 = ix.mod(nx)
        val x1 = (ix + 1).mod(nx)
        val y0 = iy.mod(ny)
        val y1 = (iy + 1).mod(ny)
        return mix(mix(hash(x0, y0, seed), hash(x1, y0, seed), fx),
            mix(hash(x0, y1, seed), hash(x1, y1, seed), fx), fy)
    }

    private fun hash(x: Int, y: Int, seed: Int): Float {
        var bits = x * 0x1e35a7bd + y * 0x35a75669 + seed * 0x045d9f3b
        bits = (bits xor (bits ushr 16)) * 0x045d9f3b
        return ((bits xor (bits ushr 16)) and 0xffff) / 65535f
    }

    private fun mix(a: Float, b: Float, t: Float) = a + (b - a) * t
    private fun smooth(a: Float, b: Float, x: Float): Float {
        val t = ((x - a) / (b - a)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private fun rgb(r: Float, g: Float, b: Float): Int =
        (255 shl 24) or (r.roundToInt().coerceIn(0, 255) shl 16) or (g.roundToInt().coerceIn(0, 255) shl 8) or b.roundToInt().coerceIn(0, 255)
}
