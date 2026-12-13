package com.lensstage.app

import com.lensstage.app.domain.Camera
import com.lensstage.app.domain.FramingMode
import com.lensstage.app.domain.Shot
import com.lensstage.app.domain.V3
import com.lensstage.app.platform.FramingPose
import com.lensstage.app.platform.StudioAxes
import com.lensstage.app.platform.ButtonEdge
import com.lensstage.app.platform.StudioHudFollow
import com.lensstage.app.state.LensStageStore
import org.junit.Assert.*
import org.junit.Test

class Wave4VrFramingTest {
    @Test fun controllerFallbackKeepsMissingAxesAndDoesNotDoubleReport() {
        val pico = StudioAxes(leftY = -.6f, vertical = 1f)
        val android = StudioAxes(leftY = -1f, rightX = .7f)
        val combined = pico.withFallback(android)
        assertEquals(-.6f, combined.leftY, 0f)
        assertEquals(.7f, combined.rightX, 0f)
        assertEquals(1f, combined.translation().y, 0f)
        assertEquals(-1f, StudioAxes(leftY = Float.NaN).withFallback(android).leftY, 0f)
        val edge = ButtonEdge()
        assertEquals(listOf(false,true,false,false,true), listOf(false,true,true,false,true).map(edge::press))
    }

    @Test fun forwardUsesLiveHeadYawWithoutTiltingOrRotatingRoom() {
        val store = LensStageStore
        store.resetCamera()
        store.stage(true)
        try {
            store.markStudioReady(true)
            val start = checkNotNull(store.state.value.stageOrigin)
            store.applyTrackedFraming(Camera(V3(start.x,1.4f,start.z),90f,60f))
            store.walkStudio(0f,0f,1f,0f,0f)
            val end = checkNotNull(store.liveStudioOrigin(store.state.value))
            assertEquals(start.x-1f,end.x,.001f)
            assertEquals(start.z,end.z,.001f)
            assertEquals(start.y,end.y,.001f)
            assertEquals(start.yaw,end.yaw,.001f)
        } finally { store.stage(false); store.resetCamera() }
    }

    @Test fun stickDeadzoneAndDirections() {
        assertEquals(V3(), StudioAxes(.14f, -.13f, .07f, -.14f, 0f).translation())
        assertEquals(V3(), StudioAxes(rightX = .14f, rightY = -.14f).look())
        val axes = StudioAxes(.57f, -1f, 1f, -.57f, 1f)
        assertEquals(.5f, axes.translation().x, .0001f)
        assertEquals(1f, axes.translation().z, .0001f)
        assertEquals(1f, axes.translation().y, .0001f)
        assertEquals(-1f, axes.look().y, .0001f)
        assertEquals(0f, axes.look().x, .0001f)
        val rightStickUp = StudioAxes(rightY = -1f)
        assertEquals(1f, rightStickUp.translation().y, .0001f)
        assertEquals(0f, rightStickUp.look().x, .0001f)
    }

    @Test fun headsetFollowAndLockedKeepTheSetAnchored() {
        val store = LensStageStore
        store.resetCamera()
        store.stage(true)
        try {
            store.markStudioReady(true)
            val entry = store.state.value
            val crouched = Camera(V3(.4f, .84f, 3.6f), 25f, 12f)
            assertEquals(FramingMode.FOLLOW, entry.framingMode)
            store.applyTrackedFraming(crouched)
            assertSame(entry, store.state.value)
            assertEquals(crouched, store.liveCamera())

            store.look(15f, -5f)
            val locked = store.state.value
            assertEquals(FramingMode.LOCKED, locked.framingMode)
            store.applyTrackedFraming(crouched.copy(yaw = 75f))
            assertEquals(locked.camera, store.liveCamera())
            store.walkStudio(.2f, 0f, .1f, 15f, 0f)
            assertEquals(entry.stageOrigin, store.state.value.stageOrigin)
            store.commitStudioWalk()
            assertNotEquals(entry.stageOrigin, store.state.value.stageOrigin)
            assertEquals(locked.camera, store.state.value.camera)

            store.followBody()
            store.applyTrackedFraming(crouched)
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
                store.applyTrackedFraming(sample)
                assertSame(entry, store.state.value)
                assertEquals(sample, store.liveCamera())
            }
            val live = store.liveCamera()
            val jitter = live.copy(position = live.position + V3(x = .001f), yaw = live.yaw + .04f)
            assertEquals(live, store.applyTrackedFraming(jitter))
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
            store.applyTrackedFraming(final.copy(position = final.position + V3(y = -.09f)))
            val beforeLens = store.liveCamera()
            store.lens(50)
            assertEquals(beforeLens, store.state.value.camera)
            assertEquals(50, store.state.value.focal)
            val exitCamera = beforeLens.copy(yaw = -170f)
            store.applyTrackedFraming(exitCamera)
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
        val monitor = hud.advance(null, 1f / 60f).bodyOffset(-.68f, -.04f, -1.68f, 16f)
        assertEquals(.91f, monitor.position.y, .001f)
        assertEquals(-.88f, monitor.position.x, .001f)
        assertEquals(.28f, monitor.position.z, .001f)
        assertEquals(106f, monitor.yaw, .001f)
        assertEquals(0f, monitor.roll, 0f)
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

    @Test fun verticalWalkMovesStageOriginAndKeepsHeadPitchSynced() {
        val store = LensStageStore
        store.resetCamera()
        store.stage(true)
        try {
            store.markStudioReady(true)
            val startCam = store.state.value.camera
            store.walkStudio(0f, .5f, 0f, 0f, 20f)
            val liveOrigin = checkNotNull(store.liveStudioOrigin(store.state.value))
            assertEquals(.5f, liveOrigin.y, .0001f)
            assertEquals(startCam.position.y + .5f, store.liveCamera().position.y, .0001f)
            assertEquals(startCam.pitch, store.liveCamera().pitch, .0001f)
            store.commitStudioWalk()
            assertEquals(.5f, checkNotNull(store.state.value.stageOrigin).y, .0001f)
            assertEquals(0f, store.state.value.seatedPitch, 0f)
            assertEquals(startCam.pitch, store.state.value.camera.pitch, .0001f)
        } finally {
            store.stage(false)
            store.resetCamera()
        }
    }
}
