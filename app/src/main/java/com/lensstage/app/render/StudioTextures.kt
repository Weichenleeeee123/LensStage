package com.lensstage.app.render

import com.lensstage.app.domain.Prop
import com.lensstage.app.domain.Style
import com.lensstage.app.domain.V3
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import com.lensstage.app.domain.radians

internal data class StudioAtmosphere(
    val horizon: V3,
    val fill: StudioFill,
    val environmentExposure: Float,
    val particlesPerSecond: Float,
    val particleLifetime: Float,
    val particleSize: Float,
    val particleVelocity: V3,
    val particleTint: V3,
    val particleOpacity: Float,
)

internal fun studioAtmosphere(style: Style): StudioAtmosphere = when (style) {
    Style.RAIN -> StudioAtmosphere(V3(.045f, .085f, .135f), StudioFill(V3(.62f, .79f, 1f), 345f),
        -1.75f, 185f, 1.28f, .17f, V3(.28f, -4.6f, .12f), V3(.66f, .78f, 1f), .63f)
    Style.NEON -> StudioAtmosphere(V3(.080f, .063f, .13f), StudioFill(V3(.76f, .71f, 1f), 355f),
        -1.95f, 42f, 2.8f, .055f, V3(.20f, -.38f, .18f), V3(.75f, .69f, 1f), .34f)
    Style.SUN -> StudioAtmosphere(V3(.47f, .32f, .21f), StudioFill(V3(1f, .83f, .62f), 750f),
        -1.25f, 31f, 3.5f, .06f, V3(.18f, .12f, .08f), V3(1f, .85f, .67f), .44f)
}

internal fun plasterTint(color: V3): V3 {
    val light = (.2126f * color.x + .7152f * color.y + .0722f * color.z).coerceIn(0f, 1f)
    val t = ((light - .12f) / .66f).coerceIn(0f, 1f)
    val tone = .55f + .32f * t * t * (3f - 2f * t)
    return V3(tone + .017f, tone + .008f, tone)
}

internal fun practicalTint(color: V3, emission: Float): V3 {
    val strength = emission.coerceIn(0f, 1f)
    val mix = .22f + .36f * strength * strength
    return V3(.76f, .75f, .73f) * (1f - mix) + color * mix
}

internal data class SurfaceFinish(val roughness: Float, val metallic: Float)

internal data class SetSurfaceMaterial(val tint: V3, val finish: SurfaceFinish?)

internal val spotlightHousing = SetSurfaceMaterial(V3(.075f, .081f, .087f), SurfaceFinish(.91f, 0f))

/** Stock, blueprint and code mesh props share this palette at both set scales. */
internal fun setSurfaceMaterial(shade: Float, color: V3?, emission: Float): SetSurfaceMaterial {
    if (emission > .05f) {
        val base = practicalTint(color ?: V3(1f, .94f, .82f), emission)
        return SetSurfaceMaterial(base * .97f + V3(.03f, .03f, .03f), null)
    }
    return SetSurfaceMaterial(plasterTint(color ?: V3(shade, shade, shade)), SurfaceFinish(.81f, 0f))
}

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

internal fun fillAngles(style: Style) =
    if (style == Style.SUN) V3(-25f, -64f, 0f) else V3(-42f, -48f, 0f)

internal const val HAZE_START = .105f
internal const val HAZE_END = .48f

internal fun studioFill(style: Style): StudioFill = studioAtmosphere(style).fill

internal fun realtimeShadowLights(props: List<Prop>): Set<Int> = props.asSequence()
    .filter { (it.lamp?.intensity ?: 0f) > 10f }
    .sortedWith(compareByDescending<Prop> { it.lamp!!.intensity }.thenBy { it.id })
    .take(2)
    .map { it.id }
    .toSet()

internal const val SKY_RINGS = 32
internal const val SKY_MERIDIANS = 64
internal fun skyIsOpaque(fade: Float) = fade >= .999f

/** CPU pixels are shared across the tabletop and Stage; ECS resources remain container-owned. */
internal class StudioFloorCache(private val generate: (Style) -> StudioTextures.FloorPixels = StudioTextures::floor) {
    private val worker = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val styles = mutableMapOf<Style, Deferred<StudioTextures.FloorPixels>>()

    @Synchronized
    fun floor(style: Style): Deferred<StudioTextures.FloorPixels> = styles.getOrPut(style) {
        worker.async { generate(style) }
    }

    fun prewarm(first: Style) {
        val active = floor(first)
        worker.launch {
            active.await()
            for (style in Style.entries) if (style != first) floor(style).await()
        }
    }
}

internal val studioFloorCache = StudioFloorCache()

/** One quad in the local XZ plane. Its +Y face turns around the light's -Z axis. */
internal object StudioBeam {
    const val TEXTURE_HEIGHT = 128
    const val TEXTURE_WIDTH = 128

    data class Mesh(val positions: List<V3>, val uv: List<Pair<Float, Float>>, val indices: List<Int>)
    data class Facing(val roll: Float, val opacity: Float)

    fun mesh() = Mesh(
        listOf(V3(-.5f, 0f, -.004f), V3(.5f, 0f, -.004f), V3(.5f, 0f, -1f), V3(-.5f, 0f, -1f)),
        listOf(0f to 1f, 1f to 1f, 1f to 0f, 0f to 0f),
        listOf(0, 1, 2, 0, 2, 3),
    )

    fun facing(eyeInLamp: V3, length: Float): Facing {
        val lateral = hypot(eyeInLamp.x, eyeInLamp.y)
        if (lateral < .0001f) return Facing(0f, 0f)
        val sine = lateral / hypot(lateral, eyeInLamp.z + .4f * length)
        val t = ((sine - .08f) / .32f).coerceIn(0f, 1f)
        val roll = Math.toDegrees(atan2(-eyeInLamp.x, eyeInLamp.y).toDouble()).toFloat()
        return Facing(roll, t * t * (3f - 2f * t))
    }

    fun length(height: Float, pitch: Float): Float {
        val down = -sin(radians(pitch))
        return if (down > .12f) (height / down + .7f).coerceIn(5.6f, 8.8f) else 8.8f
    }

    fun materialOpacity(power: Float): Float = .065f + .105f * power

    fun texture(): IntArray = IntArray(TEXTURE_WIDTH * TEXTURE_HEIGHT) { index ->
        val distance = (index / TEXTURE_WIDTH) / (TEXTURE_HEIGHT - 1f)
        // Taper in texture space so the quad's diagonal cannot skew the cross-section.
        val width = .08f + .92f * distance
        val radial = (2f * (index % TEXTURE_WIDTH) / (TEXTURE_WIDTH - 1f) - 1f) / width
        val edge = (1f - radial * radial).coerceAtLeast(0f)
        val gaussian = exp(-3.4f * radial * radial - 2.8f * (distance - .35f) * (distance - .35f))
        val alpha = gaussian * edge * edge * StudioTextures.beamFalloff(distance)
        ((255f * alpha).roundToInt() shl 24) or 0xFFFFFF
    }
}

/** Deterministic surface pixels. Floor noise and stone bonding wrap in both directions. */
internal object StudioTextures {
    const val FLOOR_SIZE = 512
    const val SKY_WIDTH = 1024
    const val SKY_HEIGHT = 512

    data class FloorPixels(val color: IntArray, val roughness: IntArray)

    fun groundHaze(radius: Float): Float = smooth(HAZE_START, HAZE_END, radius) * .98f

    fun beamFalloff(distance: Float): Float =
        smooth(0f, .14f, distance) * (1f - smooth(.36f, 1f, distance))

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
                    Style.RAIN -> mix(.58f + .14f * mineral, .39f + .09f * mineral, wet)
                    Style.NEON -> mix(.58f + .16f * mineral, .35f + .10f * mineral, wet)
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
                val grad = haze * (1f - below)
                pixels[y * SKY_WIDTH + x] = rgb(grad.x, grad.y, grad.z)
            }
        }
        return pixels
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
