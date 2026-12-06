package com.lensstage.app

import com.lensstage.app.domain.Shot
import com.lensstage.app.domain.V3
import com.lensstage.app.platform.FramingAnchor
import com.lensstage.app.platform.FramingPose
import com.lensstage.app.platform.StudioAxes
import com.lensstage.app.state.LensStageStore
import org.junit.Assert.*
import org.junit.Test

class Wave4VrFramingTest {
    @Test fun stickDeadzoneAndDirections() {
        assertEquals(V3(), StudioAxes(.14f, -.13f, .07f, -.14f, .04f, .1f).translation())
        assertEquals(V3(), StudioAxes(rightX = .14f, rightY = -.14f).look())
        val axes = StudioAxes(.57f, -1f, 1f, -.57f, .14f, 1f)
        assertEquals(.5f, axes.translation().x, .0001f)
        assertEquals(1f, axes.translation().z, .0001f)
        assertEquals(1f, axes.translation().y, .0001f)
        assertEquals(-1f, axes.look().y, .0001f)
        assertEquals(.5f, axes.look().x, .0001f)
        assertEquals(-1f, StudioAxes(leftTrigger = 1f).translation().y, .0001f)
    }

    @Test fun trackingUsesAnchorAndAppliesStaticPoseOnlyOnce() {
        val at = FramingPose(V3(1f, 2f, 3f), 0f, 5f)
        val anchor = FramingAnchor(at, 90f)
        assertEquals(FramingPose(V3(), 0f, 0f), anchor.advance(at))
        val leaned = FramingPose(V3(1f, 2.1f, 2.5f), 15f, 9f)
        val delta = anchor.advance(leaned)
        assertEquals(-.5f, delta.position.x, .0001f)
        assertEquals(.1f, delta.position.y, .0001f)
        assertEquals(0f, delta.position.z, .0001f)
        assertEquals(15f, delta.yaw, .0001f)
        assertEquals(4f, delta.pitch, .0001f)
        assertEquals(FramingPose(V3(), 0f, 0f), anchor.advance(leaned))
    }

    @Test fun trackingIsClearedByShotAndStudioExit() {
        val store = LensStageStore
        store.stage(true)
        try {
            store.toggleFollowHeadPose()
            assertTrue(store.state.value.followHeadPose)
            store.startShot(Shot.entries.first())
            assertFalse(store.state.value.followHeadPose)
            store.setFollowHeadPose(true)
        } finally {
            store.stage(false)
        }
        assertFalse(store.state.value.followHeadPose)
    }
}
