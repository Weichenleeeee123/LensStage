package com.lensstage.app

import com.lensstage.app.domain.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.sqrt

class M95TransitionTest {
    private val anchor = TableAnchor(V3(.26f, .98f, -1.58f), V3(15f, -9f, 4f), .035f)
    private val camera = Camera(V3(1.2f, 1.71f, 4.6f), yaw = -14f, pitch = -8f)

    @Test fun scaleIsLogarithmicWithExactEndpoints() {
        assertEquals(anchor.scale, opticalStageScale(anchor.scale, 0f), 0f)
        assertEquals(1f, opticalStageScale(anchor.scale, 1f), 0f)
        assertEquals(sqrt(anchor.scale), opticalStageScale(anchor.scale, .5f), 1e-6f)
        val a = opticalStageScale(anchor.scale, .2f)
        val b = opticalStageScale(anchor.scale, .4f)
        val c = opticalStageScale(anchor.scale, .6f)
        assertEquals(b / a, c / b, 1e-6f)
    }

    @Test fun rendererPosesMatchBothEndFramesAndConvergeContinuously() {
        fun at(progress: Float) = stageTransitionFrame(progress, anchor, StageOrigin.at(camera), openingDeck)
        val start = at(0f)
        assertEquals(0f, start.yaw, 0f)
        assertEquals(anchor.position.y - STAGE_EYE_HEIGHT, start.worldPosition.y, 0f)
        assertEquals(anchor.position.x, start.worldPosition.x, 0f)
        assertEquals(anchor.position.z, start.worldPosition.z, 0f)
        assertEquals(anchor.rotation, start.worldRotation)
        assertEquals(anchor.scale, start.scale, 0f)
        assertEquals(openingDeck, start.deck)
        assertEquals(0f, start.skyAlpha, 0f)
        val end = at(1f)
        assertEquals(-camera.yaw, end.yaw, 0f)
        assertEquals(V3(-camera.position.x, -STAGE_EYE_HEIGHT, -camera.position.z), end.worldPosition)
        assertEquals(V3(), end.worldRotation)
        assertEquals(1f, end.scale, 0f)
        assertEquals(studioDeck, end.deck)
        assertEquals(1f, end.skyAlpha, 0f)
        val elevated = stageTransitionFrame(1f, anchor, StageOrigin(1f, 2f, 0f, y = .8f), openingDeck)
        assertEquals(-STAGE_EYE_HEIGHT - .8f, elevated.worldPosition.y, 1e-5f)
        for ((edge, near) in listOf(start to at(.001f), end to at(.999f))) {
            assertEquals(edge.worldPosition.x, near.worldPosition.x, 1e-5f)
            assertEquals(edge.worldPosition.y, near.worldPosition.y, 1e-5f)
            assertEquals(edge.worldPosition.z, near.worldPosition.z, 1e-5f)
            assertEquals(edge.yaw, near.yaw, 1e-5f)
            assertEquals(edge.scale, near.scale, 1e-5f)
            assertEquals(edge.skyAlpha, near.skyAlpha, 0f)
        }
    }

    @Test fun skyAlphaKeepsPassthroughAndThenFullyCoversIt() {
        for (t in listOf(0f, .15f, .22f)) assertEquals(0f, stageSkyAlpha(t), 0f)
        assertEquals(.5f, stageSkyAlpha(.55f), 1e-6f)
        for (t in listOf(.88f, .99f, 1f)) assertEquals(1f, stageSkyAlpha(t), 0f)
        assertTrue((0..100).map { stageSkyAlpha(it / 100f) }.zipWithNext().all { it.first <= it.second })
    }

    @Test fun returnReplaysEveryParameterInReverse() {
        assertEquals(1f, stageTravelProgress(0, returning = true), 0f)
        assertEquals(0f, stageTravelProgress(STAGE_TRAVEL_NANOS + 100, returning = true), 0f)
        for (step in 0..20) {
            val elapsed = STAGE_TRAVEL_NANOS / 20 * step
            val forward = stageTravelProgress(elapsed, returning = false)
            val backward = stageTravelProgress(STAGE_TRAVEL_NANOS - elapsed, returning = true)
            assertEquals(forward, backward, 1e-7f)
            assertEquals(stageSkyAlpha(forward), stageSkyAlpha(backward), 1e-6f)
        }
    }

    @Test fun delayedCallbackCannotSkipTheHandoffAndElapsedStopsAtTheEndpoint() {
        val clock = StageTravelClock()
        clock.advance(-1L)
        assertEquals(0L, clock.elapsedNanos)
        clock.advance(16_666_667L)
        assertEquals(16_666_667L, clock.elapsedNanos)
        clock.advance(350_000_000L)
        assertEquals(16_666_667L + MAX_STAGE_FRAME_NANOS, clock.elapsedNanos)
        repeat(100) { clock.advance(16_666_667L) }
        assertEquals(STAGE_TRAVEL_NANOS, clock.elapsedNanos)
        assertEquals(1f, stageTravelProgress(clock.elapsedNanos, returning = false), 0f)
        assertEquals(0f, stageTravelProgress(clock.elapsedNanos, returning = true), 0f)
    }

    @Test fun invalidTrackingPoseCanFallBackToCalibratedTable() {
        assertFalse(anchor.copy(position = V3()).valid)
        assertFalse(anchor.copy(rotation = V3(Float.NaN)).valid)
        assertFalse(anchor.copy(scale = 0f).valid)
        assertTrue(TableAnchor.calibrated(anchor.scale).valid)
    }
}
