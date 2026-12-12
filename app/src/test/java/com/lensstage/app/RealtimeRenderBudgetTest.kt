package com.lensstage.app

import com.lensstage.app.domain.Asset
import com.lensstage.app.domain.Camera
import com.lensstage.app.domain.Style
import com.lensstage.app.domain.V3
import com.lensstage.app.domain.stock
import com.lensstage.app.render.SKY_MERIDIANS
import com.lensstage.app.render.SKY_RINGS
import com.lensstage.app.render.ViewfinderCaptureCadence
import com.lensstage.app.render.StudioFloorCache
import com.lensstage.app.render.StudioTextures
import com.lensstage.app.render.mipmappedTexture
import com.lensstage.app.render.realtimeShadowLights
import com.lensstage.app.render.skyIsOpaque
import com.lensstage.app.render.trilinearSampler
import com.lensstage.app.render.viewfinderAntiAliasing
import com.lensstage.app.render.viewfinderPoseChanged
import com.pico.spatial.core.ecs.AntiAliasingMode
import com.pico.spatial.core.ecs.resource.SamplerMagFilter
import com.pico.spatial.core.ecs.resource.SamplerMinFilter
import com.pico.spatial.core.ecs.resource.SamplerWrapMode
import com.pico.spatial.core.ecs.resource.TextureColorSpace
import com.pico.spatial.core.ecs.resource.TextureMipmapMode
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class RealtimeRenderBudgetTest {
    @Test fun floorPixelsAreGeneratedOnAWorkerAndSharedByBothRenderers() = runBlocking {
        val caller = Thread.currentThread()
        val workers = ConcurrentHashMap<Style, Thread>()
        val cache = StudioFloorCache { style ->
            check(workers.putIfAbsent(style, Thread.currentThread()) == null)
            StudioTextures.floor(style)
        }
        cache.prewarm(Style.RAIN)
        for (style in Style.entries) {
            val tabletop = cache.floor(style)
            val studio = cache.floor(style)
            assertSame(tabletop, studio)
            assertSame(tabletop.await(), studio.await())
            assertNotSame(caller, workers[style])
            assertEquals(512 * 512, tabletop.await().color.size)
        }
    }

    @Test fun proceduralSurfacesUseMipmapsWithLinearMagnificationAndTrilinearMinification() {
        val albedo = mipmappedTexture("albedo")
        val roughness = mipmappedTexture("roughness", linear = true)
        assertEquals(TextureMipmapMode.GENERATE_ALL, albedo.mipmapMode)
        assertEquals(TextureMipmapMode.GENERATE_ALL, roughness.mipmapMode)
        assertEquals(TextureColorSpace.SRGB, albedo.colorSpace)
        assertEquals(TextureColorSpace.RAW, roughness.colorSpace)
        val panorama = trilinearSampler(SamplerWrapMode.REPEAT)
        val floor = trilinearSampler(SamplerWrapMode.REPEAT, SamplerWrapMode.REPEAT)
        for (sampler in listOf(panorama, floor)) {
            assertEquals(SamplerMinFilter.LINEAR_MIPMAP_LINEAR, sampler.minFilter)
            assertEquals(SamplerMagFilter.LINEAR, sampler.magFilter)
            assertEquals(SamplerWrapMode.REPEAT, sampler.sWrapMode)
        }
        assertEquals(SamplerWrapMode.CLAMP_TO_EDGE, panorama.tWrapMode)
        assertEquals(SamplerWrapMode.REPEAT, floor.tWrapMode)
    }
    @Test fun onlyTheTwoBrightestActiveSpotsAreGrantedShadows() {
        val lights = listOf(5000f, 2000f, 5000f, 0f, 9500f).mapIndexed { id, brightness ->
            val prop = stock(id, Asset.SOFT, V3())
            prop.copy(lamp = requireNotNull(prop.lamp).copy(intensity = brightness))
        }
        val actor = stock(8, Asset.REACH, V3())
        assertEquals(setOf(0, 4), realtimeShadowLights(lights.reversed() + actor))
        assertEquals(setOf(1), realtimeShadowLights(listOf(lights[3], lights[1], actor)))
        assertTrue(realtimeShadowLights(listOf(lights[3], actor)).isEmpty())
    }

    @Test fun skyUsesLessThanHalfTheOriginalVerticesAndBecomesOpaqueAtFullFade() {
        assertTrue((SKY_RINGS + 1) * (SKY_MERIDIANS + 1) < (49 * 97) / 2)
        assertFalse(skyIsOpaque(.998f))
        assertTrue(skyIsOpaque(.999f))
        assertTrue(skyIsOpaque(1f))
    }

    @Test fun hiddenAndSettledMonitorsSubmitNoCaptureAndMotionIsCoalesced() {
        val cadence = ViewfinderCaptureCadence()
        assertFalse(cadence.takeCapture(0))
        cadence.show(true)
        assertFalse(cadence.takeCapture(0))
        assertFalse(cadence.takeCapture(99_000_000))
        assertTrue(cadence.takeCapture(100_000_000))
        assertFalse(cadence.takeCapture(399_000_000))
        assertTrue(cadence.takeCapture(400_000_000))
        assertFalse(cadence.takeCapture(500_000_000))
        cadence.invalidate()
        assertTrue(cadence.takeCapture(600_000_000))
        repeat(4) { index ->
            cadence.invalidate()
            assertFalse(cadence.takeCapture(610_000_000L + index * 10_000_000L))
        }
        assertTrue(cadence.takeCapture(650_000_000))
        cadence.show(false)
        cadence.invalidate()
        assertFalse(cadence.takeCapture(700_000_000))
        cadence.show(true)
        assertFalse(cadence.takeCapture(710_000_000))
        assertTrue(cadence.takeCapture(810_000_000))
        assertFalse(cadence.takeCapture(1_000_000_000))
        assertTrue(cadence.takeCapture(1_110_000_000))
        assertFalse(cadence.takeCapture(2_200_000_000L))
    }

    @Test fun viewfinderRequestsTwoSamplesAndIgnoresPoseNoise() {
        assertEquals(AntiAliasingMode.MSAA_2X, viewfinderAntiAliasing)
        val pose = Camera(V3(1f, 1f, 2f), yaw = 179.95f)
        assertFalse(viewfinderPoseChanged(pose, pose.copy(yaw = -179.95f)))
        assertFalse(viewfinderPoseChanged(pose, pose.copy(position = V3(1.002f, 1f, 2f))))
        assertTrue(viewfinderPoseChanged(pose, pose.copy(position = V3(1.01f, 1f, 2f))))
        assertTrue(viewfinderPoseChanged(pose, pose.copy(roll = 1f)))
    }
}
