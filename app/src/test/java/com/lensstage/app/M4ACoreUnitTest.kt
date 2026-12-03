package com.lensstage.app

import com.lensstage.app.domain.*
import com.lensstage.app.state.LensStageStore
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

class M4ACoreUnitTest {
    @Test fun studioSurfacesExcludesBackWallAndKeepsDeckAndFloor() {
        assertEquals(2, studioSurfaces.size)
        assertTrue(studioSurfaces.none { it.center.z < -1f })
    }

    @Test fun cameraFrustumNarrowsAcrossFocalLengthsAndKeeps16By9() {
        val f24 = cameraFrustum(24, depth = 2.0f)
        val f50 = cameraFrustum(50, depth = 2.0f)
        val f85 = cameraFrustum(85, depth = 2.0f)

        assertEquals(16f / 9f, f24.halfWidth / f24.halfHeight, 0.001f)
        assertEquals(16f / 9f, f50.halfWidth / f50.halfHeight, 0.001f)
        assertEquals(16f / 9f, f85.halfWidth / f85.halfHeight, 0.001f)

        assertTrue(f24.halfWidth > f50.halfWidth && f50.halfWidth > f85.halfWidth)
        assertTrue(f24.halfHeight > f50.halfHeight && f50.halfHeight > f85.halfHeight)
    }

    @Test fun frustumRayOrientationAlignsLocalMinusZWithAllFourCorners() {
        val f = cameraFrustum(24, depth = 2.0f)
        val corners = listOf(
            Triple(-f.halfWidth, f.halfHeight, -f.depth),
            Triple(f.halfWidth, f.halfHeight, -f.depth),
            Triple(-f.halfWidth, -f.halfHeight, -f.depth),
            Triple(f.halfWidth, -f.halfHeight, -f.depth)
        )
        for ((dx, dy, dz) in corners) {
            val orient = frustumRayOrientation(dx, dy, dz)
            val len = sqrt(dx * dx + dy * dy + dz * dz)
            assertEquals(len, orient.length, 1e-4f)

            val p = Math.toRadians(orient.pitchDeg.toDouble())
            val y = Math.toRadians(orient.yawDeg.toDouble())
            // Euler Ry(yaw) * Rx(pitch) applied to local (0, 0, -1)
            val rx = (-cos(p) * sin(y)).toFloat()
            val ry = sin(p).toFloat()
            val rz = (-cos(p) * cos(y)).toFloat()

            assertEquals(dx / len, rx, 1e-4f)
            assertEquals(dy / len, ry, 1e-4f)
            assertEquals(dz / len, rz, 1e-4f)
        }
    }

    @Test fun scopeBarHeightComputes239LetterboxBars() {
        val bar = scopeBarHeight(0.88f, 0.495f, 2.39f)
        // (0.495 - 0.88 / 2.39) / 2 ≈ 0.0634
        assertEquals(0.0634f, bar, 0.001f)
        assertEquals(0f, scopeBarHeight(0.88f, 0.495f, 1.77f), 0.002f)
    }

    @Test fun scopePromptsReflect239RatioWhileDefaultStays16By9() {
        val defaultStill = filmPrompt(openingSet, Camera(), 24, Style.RAIN, "雨夜")
        val scopeStill = filmPrompt(openingSet, Camera(), 24, Style.RAIN, "雨夜", aspectScope = true)
        assertTrue(defaultStill.startsWith("16:9 movie still."))
        assertTrue(scopeStill.startsWith("2.39:1 anamorphic widescreen cinemascope movie still"))

        val (zhDef, enDef) = MotionTranslator.staticPrompts(Camera(), 50, Style.NEON, "霓虹", openingSet, aspectScope = false)
        val (zhScope, enScope) = MotionTranslator.staticPrompts(Camera(), 50, Style.NEON, "霓虹", openingSet, aspectScope = true)
        assertFalse(zhDef.contains("2.39:1"))
        assertTrue(enDef.startsWith("16:9 cinematic shot"))
        assertTrue(zhScope.contains("2.39:1 宽银幕"))
        assertTrue(enScope.startsWith("2.39:1 anamorphic widescreen cinematic shot"))
    }

    @Test fun mrTableCameraPositionStaysInsideTabletopClipBoxAndTracksDelta() {
        val def = mrTableCameraPosition(Camera().position)
        assertTrue(kotlin.math.abs(def.x * 0.135f) < 0.34f)
        assertTrue(def.y in 0.35f..1.85f)
        assertTrue(kotlin.math.abs(def.z * 0.135f) < 0.25f)

        val closer = mrTableCameraPosition(V3(0.5f, 1.43f, 2.0f))
        assertTrue(closer.z < def.z)
        assertTrue(closer.x > def.x)
    }

    @Test fun storeTogglesViewfinderScopeDeleteProtectionAndReset() {
        val initial = LensStageStore.state.value
        try {
            LensStageStore.resetSet()
            LensStageStore.setViewfinderVisible(true)
            LensStageStore.setAspectScope(false)

            LensStageStore.toggleViewfinder()
            assertFalse(LensStageStore.state.value.viewfinderVisible)
            LensStageStore.toggleViewfinder()
            assertTrue(LensStageStore.state.value.viewfinderVisible)

            LensStageStore.toggleAspectScope()
            assertTrue(LensStageStore.state.value.aspectScope)
            LensStageStore.toggleAspectScope()
            assertFalse(LensStageStore.state.value.aspectScope)

            val originalCount = LensStageStore.state.value.props.size
            assertEquals(openingSet.size, originalCount)
            repeat(originalCount + 3) {
                LensStageStore.deleteSelected()
            }
            assertEquals(1, LensStageStore.state.value.props.size)
            assertNotNull(LensStageStore.state.value.subject)

            LensStageStore.resetSet()
            assertEquals(openingSet.size, LensStageStore.state.value.props.size)
            assertEquals(openingSet[1].id, LensStageStore.state.value.selected)
        } finally {
            LensStageStore.resetSet()
            LensStageStore.setViewfinderVisible(initial.viewfinderVisible)
            LensStageStore.setAspectScope(initial.aspectScope)
        }
    }
}
