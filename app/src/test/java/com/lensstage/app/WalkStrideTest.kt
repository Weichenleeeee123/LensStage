package com.lensstage.app

import com.lensstage.app.domain.*
import org.junit.Assert.*
import org.junit.Test

class WalkStrideTest {
    @Test fun eachClickMovesOneAxisAndCentreNeverMoves() {
        for (stride in WalkStride.entries) {
            assertEquals(stride, stride.next().next().next())
            assertNull(WalkButton.STRIDE.step(stride))
            val steps = WalkButton.entries.mapNotNull { it.step(stride) }
            assertEquals(8, steps.distinct().size)
            for (s in steps) {
                assertEquals(1, listOf(s.right, s.up, s.forward, s.turn).count { it != 0f })
                assertTrue(kotlin.math.abs(s.up) <= .5f)
                assertTrue(WalkStep(-s.right + 0f, -s.up + 0f, -s.forward + 0f, -s.turn + 0f) in steps)
            }
            assertEquals(stride.metres, WalkButton.FORWARD.step(stride)!!.forward, 0f)
            assertTrue(WalkButton.TURN_LEFT.step(stride)!!.turn > 0f)
        }
    }
}
