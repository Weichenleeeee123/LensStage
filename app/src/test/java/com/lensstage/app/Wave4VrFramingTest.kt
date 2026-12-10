package com.lensstage.app

import com.lensstage.app.domain.Shot
import com.lensstage.app.domain.V3
import com.lensstage.app.platform.FramingAnchor
import com.lensstage.app.platform.FramingPose
import com.lensstage.app.platform.FramingSession
import com.lensstage.app.platform.ShutterEdge
import com.lensstage.app.platform.StudioAxes
import com.lensstage.app.state.LensStageStore
import org.junit.Assert.*
import org.junit.Test

class Wave4VrFramingTest {
    @Test fun stickDeadzoneAndDirections() {
        assertEquals(V3(), StudioAxes(.14f, -.13f, .07f, -.14f).translation())
        assertEquals(V3(), StudioAxes(rightX = .14f, rightY = -.14f).look())
        val axes = StudioAxes(.57f, -1f, 1f, -.57f)
        assertEquals(.5f, axes.translation().x, .0001f)
        assertEquals(1f, axes.translation().z, .0001f)
        assertEquals(0f, axes.translation().y, .0001f)
        assertEquals(-1f, axes.look().y, .0001f)
        assertEquals(.5f, axes.look().x, .0001f)
    }

    @Test fun trackingUsesAnchorAndAppliesStaticPoseOnlyOnce() {
        val at = FramingPose(V3(1f, 2f, 3f), 0f, 5f, 178f)
        val anchor = FramingAnchor(at, 90f)
        assertEquals(FramingPose(V3(), 0f, 0f), anchor.advance(at))
        val leaned = FramingPose(V3(1f, 2.1f, 2.5f), 15f, 9f, -176f)
        val delta = anchor.advance(leaned)
        assertEquals(-.5f, delta.position.x, .0001f)
        assertEquals(.1f, delta.position.y, .0001f)
        assertEquals(0f, delta.position.z, .0001f)
        assertEquals(15f, delta.yaw, .0001f)
        assertEquals(4f, delta.pitch, .0001f)
        assertEquals(6f, delta.roll, .0001f)
        assertEquals(FramingPose(V3(), 0f, 0f), anchor.advance(leaned))
    }

    @Test fun controllerTakesPriorityAndSourceSwitchesRebaseWithoutJumping() {
        val session = FramingSession()
        val head = FramingPose(V3(0f, 1.5f, 0f), 0f, 0f)
        val hand = FramingPose(V3(.35f, 1f, -.5f), 10f, 5f)
        val still = FramingPose(V3(), 0f, 0f)
        assertEquals(still, session.advance(null, head, 0f))
        assertEquals(-.5f, session.advance(null, head.copy(position = V3(0f, 1f, 0f)), 0f)!!.position.y, .001f)
        assertEquals(still, session.advance(hand, head, 0f))
        assertEquals(15f, session.advance(hand.copy(roll = 15f), head, 0f)!!.roll, 0f)
        assertEquals(still, session.advance(null, head, 0f))
        assertNull(session.advance(null, null, 0f))
    }

    @Test fun walkingAndWristPoseChangeCameraWhileOnlyStickInputMovesStageOrigin() {
        val store = LensStageStore
        store.resetCamera()
        store.stage(true)
        try {
            store.markStudioReady(true)
            val entry = store.state.value
            assertTrue(entry.followControllerPose)
            assertFalse(entry.followHeadPose)
            store.applyTrackedFraming(V3(.4f, -.5f, -.55f), 25f, 12f, 35f)
            val tracked = store.state.value
            assertEquals(entry.stageOrigin, tracked.stageOrigin)
            assertEquals(entry.camera.position.y - .5f, tracked.camera.position.y, 0f)
            assertEquals(35f, tracked.camera.roll, 0f)
            store.walkStudio(.2f, 0f, .1f, 15f, 0f)
            assertNotEquals(entry.stageOrigin, store.state.value.stageOrigin)
            assertEquals(tracked.camera.position.y, store.state.value.camera.position.y, 0f)
            assertEquals(tracked.camera.roll, store.state.value.camera.roll, 0f)
        } finally {
            store.stage(false)
            store.resetCamera()
        }
        assertNull(store.state.value.stageOrigin)
    }

    @Test fun triggerFiresOnceUntilReleasedPastTheDeadband() {
        val trigger = ShutterEdge()
        assertFalse(trigger.sample(.55f))
        assertTrue(trigger.sample(.8f))
        assertFalse(trigger.sample(.99f))
        assertFalse(trigger.sample(.45f))
        assertFalse(trigger.sample(.78f))
        assertFalse(trigger.sample(.2f))
        assertFalse(trigger.sample(Float.NaN))
        assertTrue(trigger.sample(.65f))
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
