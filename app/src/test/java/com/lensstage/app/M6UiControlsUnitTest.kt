package com.lensstage.app

import com.lensstage.app.domain.SliderMath
import com.lensstage.app.domain.VoiceStateMachine
import com.lensstage.app.domain.VoiceStatus
import com.lensstage.app.domain.gestureYawDelta
import com.lensstage.app.state.LensStageStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class M6UiControlsUnitTest {
    @Test
    fun sliderMath_roundTripAndClamping() {
        // -180..180 rotation midpoint is 0 deg
        val midFrac = SliderMath.valueToFraction(0f, -180f, 180f)
        assertEquals(0.5f, midFrac, 1e-4f)
        assertEquals(0f, SliderMath.fractionToValue(midFrac, -180f, 180f, step = 1f), 1e-4f)

        // Out-of-bounds fractions clamp cleanly
        assertEquals(-180f, SliderMath.fractionToValue(-0.3f, -180f, 180f), 1e-4f)
        assertEquals(180f, SliderMath.fractionToValue(1.5f, -180f, 180f), 1e-4f)
        assertEquals(0f, SliderMath.valueToFraction(-100f, 0f, 25000f), 1e-4f)
        assertEquals(1f, SliderMath.valueToFraction(40000f, 0f, 25000f), 1e-4f)
    }

    @Test
    fun sliderMath_stepSnappingAndDomainClamps() {
        // Intensity 250 lm step snapping
        val lm = SliderMath.fractionToValue(0.503f, 0f, 25000f, step = 250f)
        assertEquals(12500f, lm, 1e-3f)

        // Yaw wrap-around into [-180, 180]
        assertEquals(-170f, SliderMath.normalizeYaw(190f), 1e-4f)
        assertEquals(170f, SliderMath.normalizeYaw(-190f), 1e-4f)

        // Domain clamps
        assertEquals(0.3f, SliderMath.clampScale(0.1f), 1e-4f)
        assertEquals(2.5f, SliderMath.clampScale(5f), 1e-4f)
        assertEquals(-80f, SliderMath.clampPitch(-120f), 1e-4f)
        assertEquals(0f, SliderMath.clampPitch(25f), 1e-4f)
        assertEquals(2.2f, SliderMath.clampHeight(5f, isLamp = false), 1e-4f)
        assertEquals(3.6f, SliderMath.clampHeight(5f, isLamp = true), 1e-4f)
    }

    @Test
    fun voiceStateMachine_unavailableFallsBackWithoutCrash() {
        val sm = VoiceStateMachine()
        val s1 = sm.onStartRequested(serviceAvailable = false, hasPermission = true)
        assertEquals(VoiceStatus.UNAVAILABLE, s1.status)
        assertEquals(VoiceStateMachine.UNAVAILABLE_MESSAGE, s1.message)

        // Even after permission grant, still unavailable if OS has no recognizer
        val s2 = sm.onPermissionResult(granted = true, serviceAvailable = false)
        assertEquals(VoiceStatus.UNAVAILABLE, s2.status)
        assertEquals(VoiceStateMachine.UNAVAILABLE_MESSAGE, s2.message)
    }

    @Test
    fun voiceStateMachine_permissionAndRecognitionLifecycle() {
        val sm = VoiceStateMachine()
        val req = sm.onStartRequested(serviceAvailable = true, hasPermission = false)
        assertEquals(VoiceStatus.REQUESTING_PERMISSION, req.status)

        val denied = sm.onPermissionResult(granted = false, serviceAvailable = true)
        assertEquals(VoiceStatus.UNAVAILABLE, denied.status)

        val granted = sm.onPermissionResult(granted = true, serviceAvailable = true)
        assertEquals(VoiceStatus.LISTENING, granted.status)

        val ready = sm.onReadyForSpeech()
        assertEquals(VoiceStatus.LISTENING, ready.status)

        val partial = sm.onPartialResult("  赛博朋克 霓虹灯笼 ")
        assertEquals(VoiceStatus.LISTENING, partial.status)
        assertEquals("赛博朋克 霓虹灯笼", partial.partialText)
        assertTrue(partial.message.contains("赛博朋克 霓虹灯笼"))

        val finalState = sm.onFinalResult("雨夜小巷对峙")
        assertEquals(VoiceStatus.IDLE, finalState.status)
        assertEquals("雨夜小巷对峙", finalState.finalText)
    }

    @Test
    fun voiceStateMachine_stopAndErrorRecovery() {
        val sm = VoiceStateMachine()
        sm.onStartRequested(serviceAvailable = true, hasPermission = true)
        sm.onPartialResult("霓虹")
        val processing = sm.onStopRequested()
        assertEquals(VoiceStatus.PROCESSING, processing.status)

        val err = sm.onError(VoiceStateMachine.ERROR_NO_MATCH)
        assertEquals(VoiceStatus.ERROR, err.status)
        assertTrue(err.message.isNotBlank())

        // Can start again after error
        val restarted = sm.onStartRequested(serviceAvailable = true, hasPermission = true)
        assertEquals(VoiceStatus.LISTENING, restarted.status)
    }

    @Test
    fun gestureYawDelta_mapsYDominantZFallbackAndGuardsNonFinite() {
        assertEquals(18f, gestureYawDelta(20f, 0.9f, 0.1f), 1e-4f)
        assertEquals(-18f, gestureYawDelta(20f, 0.1f, 0.9f), 1e-4f)
        assertEquals(0f, gestureYawDelta(Float.NaN, 1f, 0f), 1e-4f)
        assertEquals(0f, gestureYawDelta(15f, Float.POSITIVE_INFINITY, 0f), 1e-4f)
        assertEquals(0f, gestureYawDelta(15f, 0f, Float.NEGATIVE_INFINITY), 1e-4f)
    }

    @Test
    fun storeScaleAndRotate_clampNormalizeAndPreserveLampScale() {
        LensStageStore.resetSet()
        val actor = LensStageStore.state.value.props.first { it.lamp == null }
        val lamp = LensStageStore.state.value.props.first { it.lamp != null }

        LensStageStore.scaleBy(actor.id, 100f)
        assertEquals(2.5f, LensStageStore.state.value.props.first { it.id == actor.id }.scale, 1e-4f)

        LensStageStore.scaleBy(actor.id, 0.01f)
        assertEquals(0.3f, LensStageStore.state.value.props.first { it.id == actor.id }.scale, 1e-4f)

        LensStageStore.scaleBy(actor.id, Float.NaN)
        LensStageStore.scaleBy(actor.id, -2f)
        assertEquals(0.3f, LensStageStore.state.value.props.first { it.id == actor.id }.scale, 1e-4f)

        val lampBeforeScale = lamp.scale
        LensStageStore.scaleBy(lamp.id, 2f)
        assertEquals(lampBeforeScale, LensStageStore.state.value.props.first { it.id == lamp.id }.scale, 1e-4f)

        LensStageStore.rotateYawBy(actor.id, 200f)
        val expectedYaw = SliderMath.normalizeYaw(actor.rotation.y + 200f)
        assertEquals(expectedYaw, LensStageStore.state.value.props.first { it.id == actor.id }.rotation.y, 1e-4f)

        LensStageStore.rotateYawBy(actor.id, Float.NaN)
        assertEquals(expectedYaw, LensStageStore.state.value.props.first { it.id == actor.id }.rotation.y, 1e-4f)

        LensStageStore.resetSet()
    }
}
