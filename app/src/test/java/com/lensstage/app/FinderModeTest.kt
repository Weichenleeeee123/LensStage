package com.lensstage.app

import com.lensstage.app.domain.*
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
