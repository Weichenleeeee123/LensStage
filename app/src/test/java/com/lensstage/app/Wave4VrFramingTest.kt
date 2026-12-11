package com.lensstage.app

import com.lensstage.app.domain.Camera
import com.lensstage.app.domain.FramingMode
import com.lensstage.app.domain.Shot
import com.lensstage.app.domain.V3
import com.lensstage.app.platform.FramingPose
import com.lensstage.app.platform.GripFrame
import com.lensstage.app.platform.GripShutter
import com.lensstage.app.platform.ShutterEdge
import com.lensstage.app.platform.StudioAxes
import com.lensstage.app.platform.StudioHudFollow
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

    @Test fun headsetFollowAndHandheldTripodKeepTheSetAnchored() {
        val store = LensStageStore
        store.resetCamera()
        store.stage(true)
        try {
            store.markStudioReady(true)
            val entry = store.state.value
            val crouched = Camera(V3(.4f, .84f, 3.6f), 25f, 12f)
            val pointer = Camera(V3(.34f, .65f, 4f), 5f, -68f, 46f)
            assertEquals(FramingMode.FOLLOW, entry.framingMode)
            store.applyTrackedFraming(false, crouched, pointer)
            assertSame(entry, store.state.value)
            assertEquals(crouched, store.liveCamera())

            val raised = Camera(V3(.7f, 2.05f, 3.1f), 11f, -32f, 15f)
            store.applyTrackedFraming(true, crouched, raised)
            assertEquals(FramingMode.HANDHELD, store.state.value.framingMode)
            assertEquals(raised, store.state.value.camera)
            val lowered = raised.copy(position = V3(.7f, .27f, 2.9f), pitch = 22f)
            store.applyTrackedFraming(true, null, lowered)
            assertEquals(raised, store.state.value.camera)
            assertEquals(lowered, store.liveCamera())

            store.applyTrackedFraming(false, crouched, pointer)
            assertEquals(FramingMode.LOCKED, store.state.value.framingMode)
            assertEquals(entry.stageOrigin, store.state.value.stageOrigin)
            assertEquals(lowered, store.state.value.camera)
            store.applyTrackedFraming(false, crouched.copy(yaw = 75f), pointer)
            assertEquals(lowered, store.state.value.camera)
            store.walkStudio(.2f, 0f, .1f, 15f, 0f)
            assertEquals(entry.stageOrigin, store.state.value.stageOrigin)
            store.commitStudioWalk()
            assertNotEquals(entry.stageOrigin, store.state.value.stageOrigin)
            assertEquals(lowered, store.state.value.camera)

            store.applyTrackedFraming(true, crouched, raised)
            assertEquals(raised, store.state.value.camera)
            store.applyTrackedFraming(false, crouched, pointer)
            store.followBody()
            store.applyTrackedFraming(false, crouched, pointer)
            assertEquals(FramingMode.FOLLOW, store.state.value.framingMode)
            assertEquals(crouched, store.liveCamera())
        } finally {
            store.stage(false)
            store.resetCamera()
        }
        assertNull(store.state.value.stageOrigin)
        assertEquals(FramingMode.LOCKED, store.state.value.framingMode)
    }

    @Test fun ninetyHertzTrackingAndWalkingPublishOnlyAtActionBoundaries() {
        val originalFocal = LensStageStore.state.value.focal
        val store = LensStageStore
        store.resetCamera()
        store.stage(true)
        try {
            store.markStudioReady(true)
            val entry = store.state.value
            repeat(180) { frame ->
                val sample = Camera(V3(frame * .012f, 1.1f, 3f), frame * .4f, 10f)
                store.applyTrackedFraming(false, sample, null)
                assertSame(entry, store.state.value)
                assertEquals(sample, store.liveCamera())
            }
            val live = store.liveCamera()
            val jitter = live.copy(position = live.position + V3(x = .001f), yaw = live.yaw + .04f)
            assertEquals(live, store.applyTrackedFraming(false, jitter, null))
            val shutter = store.commitStudioFraming()
            assertEquals(live, shutter.camera)
            assertSame(shutter, store.state.value)
            repeat(90) { store.walkStudio(.01f, .001f, 0f, .1f, 0f) }
            assertSame(shutter, store.state.value)
            val walkedCamera = store.liveCamera()
            store.commitStudioWalk()
            assertEquals(walkedCamera, store.state.value.camera)
            assertNotEquals(shutter.stageOrigin, store.state.value.stageOrigin)
            val final = walkedCamera.copy(yaw = 145f)
            store.applyTrackedFraming(false, final.copy(position = final.position + V3(y = -.09f)), null)
            val beforeLens = store.liveCamera()
            store.lens(50)
            assertEquals(beforeLens, store.state.value.camera)
            assertEquals(50, store.state.value.focal)
            val exitCamera = beforeLens.copy(yaw = -170f)
            store.applyTrackedFraming(false, exitCamera, null)
            val finalCamera = store.liveCamera()
            store.stage(false)
            assertEquals(finalCamera, store.state.value.camera)
        } finally {
            store.stage(false)
            store.lens(originalFocal)
            store.resetCamera()
        }
    }

    @Test fun monitorEasesWithHeadHeightTranslationAndYaw() {
        val hud = StudioHudFollow()
        val crouched = FramingPose(V3(.8f, .95f, -.4f), 90f, -30f, 15f)
        val first = hud.advance(crouched, 1f / 60f)
        assertTrue(first.position.y in 1.4f..1.64f)
        assertTrue(first.yaw in 0f..20f)
        repeat(120) { hud.advance(crouched, 1f / 60f) }
        val monitor = hud.advance(null, 1f / 60f).bodyOffset(-.72f, -.07f, -1.74f)
        assertEquals(.88f, monitor.position.y, .001f)
        assertEquals(-.94f, monitor.position.x, .001f)
        assertEquals(.32f, monitor.position.z, .001f)
        assertEquals(90f, monitor.yaw, .001f)
        assertEquals(0f, monitor.roll, 0f)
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

    @Test fun triggerClicksInUiNeverBecomeAQueuedGripShutter() {
        val input = GripShutter()
        input.sample(false, 0f, .95f)
        assertEquals(GripFrame(false, false), input.takeFrame())
        input.sample(true, .7f, .95f)
        assertEquals(GripFrame(true, false), input.takeFrame())
        input.sample(true, .7f, 0f)
        input.sample(true, .7f, .95f)
        assertEquals(GripFrame(true, true), input.takeFrame())
        assertEquals(GripFrame(true, false), input.takeFrame())
        input.sample(false, .41f, .95f)
        assertEquals(GripFrame(true, false), input.takeFrame())
        input.sample(false, .1f, .95f)
        assertEquals(GripFrame(false, false), input.takeFrame())
        input.sample(false, .1f, 0f)
        input.sample(false, .1f, .95f)
        assertEquals(GripFrame(false, false), input.takeFrame())
    }

    @Test fun cameraMovesAndStudioExitEndHeadFollow() {
        val store = LensStageStore
        store.stage(true)
        try {
            assertEquals(FramingMode.FOLLOW, store.state.value.framingMode)
            store.startShot(Shot.entries.first())
            assertEquals(FramingMode.LOCKED, store.state.value.framingMode)
            store.followBody()
        } finally {
            store.stage(false)
        }
        assertEquals(FramingMode.LOCKED, store.state.value.framingMode)
    }
}
