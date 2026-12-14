package com.lensstage.app

import com.lensstage.app.domain.*
import com.lensstage.app.state.LensStageStore
import org.junit.Assert.*
import org.junit.Test

class FinderModeTest {
    @Test fun framingMatchesSensorAndScopeCrop() {
        for (mm in cinemaFocals) {
            val full = finderBounds(mm, false, 1f)
            val scope = finderBounds(mm, true, 1f)
            assertEquals(18f / mm, full.halfWidth, .00001f)
            assertEquals(full.halfWidth, scope.halfWidth, 0f)
            assertEquals(2.39f, scope.halfWidth / scope.halfHeight, .0001f)
        }
    }

    @Test fun monitorAdjustmentIsBoundedWithoutChangingTheLens() {
        val store = LensStageStore
        val original = store.state.value
        try {
            store.positionMonitor(8, -7)
            assertEquals(4, store.state.value.monitorAcross)
            assertEquals(-3, store.state.value.monitorLift)
            assertTrue(store.state.value.monitorVisible)
            assertEquals(original.camera, store.state.value.camera)
        } finally {
            store.positionMonitor(original.monitorAcross, original.monitorLift)
            store.changeFinder(original.finderMode)
        }
    }

    @Test fun cleanModeCanRecoverWithDownwardGaze() {
        assertTrue(controlsInSight(true, -18f, false))
        assertTrue(controlsInSight(true, -9f, true))
        assertFalse(controlsInSight(true, -9f, false))
        assertFalse(controlsInSight(true, 0f, true))
        assertTrue(controlsInSight(true, null, false))
        assertEquals(FinderMode.MONITOR, FinderMode.IMMERSIVE.effective(FramingMode.LOCKED))
        assertEquals(FinderMode.CLEAN, FinderMode.CLEAN.effective(FramingMode.LOCKED))
    }
}
