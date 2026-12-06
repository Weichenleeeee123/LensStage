package com.lensstage.app

import com.lensstage.app.domain.*
import com.lensstage.app.state.LensStageStore
import com.lensstage.app.state.MotionRecorder
import com.lensstage.app.state.SetState
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class Wave4BlockingTest {
    private val actor = stock(1, Asset.STANDOFF, V3()).copy(actorName = "主角 A")
    private val keyframe = BlockingKeyframe(Camera(), 24, true, listOf(actor), File("guide-a.png"), 18.0)

    @Test fun captureStagesOneStartAndClearsItOnFinishCancelOrExit() {
        val store = LensStageStore
        store.stage(true)
        try {
            assertFalse(store.stageBlockingStart(keyframe, null))
            store.markStudioReady(true)
            assertTrue(store.stageBlockingStart(keyframe, store.state.value.currentProjectId))
            assertSame(keyframe, store.state.value.pendingStartKeyframe)
            assertFalse(store.stageBlockingStart(keyframe.copy(), store.state.value.currentProjectId))
            assertFalse(store.clearBlockingStart(keyframe.copy()))
            assertTrue(store.clearBlockingStart(keyframe))
            assertNull(store.state.value.pendingStartKeyframe)
            assertTrue(store.stageBlockingStart(keyframe, store.state.value.currentProjectId))
            assertTrue(store.clearBlockingStart())
            assertTrue(store.stageBlockingStart(keyframe, store.state.value.currentProjectId))
        } finally {
            store.stage(false)
            store.setAspectScope(false)
        }
        assertNull(store.state.value.pendingStartKeyframe)
    }

    @Test fun syntheticTakeIncludesCameraAndActorBlocking() {
        val b = keyframe.camera.translate(0f, 0f, 1f)
        val moved = actor.copy(position = V3(x = 1f), model = Model.Stock(Asset.GLANCE))
        val (samples, motion) = keyframe.rehearse(b, listOf(moved), 3000L, Style.RAIN, "排演")
        assertEquals(listOf(MotionSample(0L, keyframe.camera), MotionSample(3000L, b)), samples)
        assertEquals(MotionType.DOLLY_IN, motion.primary)
        assertEquals(3f, motion.durationSeconds, .0001f)
        assertTrue(motion.summaryZh.contains("演员走位"))
        assertTrue(motion.promptZh.contains("走位、换姿"))
        assertTrue(motion.promptEn.contains("moves to the end position and changes pose"))
        val still = keyframe.rehearse(keyframe.camera, keyframe.props, 5000L, Style.RAIN, "").second
        assertEquals(MotionType.STATIC, still.primary)
        assertFalse(still.summaryZh.contains("演员走位"))
        assertEquals(5f, still.durationSeconds, .0001f)
    }

    @Test fun recorderUsesFiveSecondsByDefaultAndAcceptsThree() {
        val store = LensStageStore
        assertEquals(5, SetState().motionDurationSec)
        assertEquals(5000L, MotionRecorder.durationMs(SetState()))
        store.setMotionDuration(3)
        try {
            assertEquals(3000L, MotionRecorder.durationMs(store.state.value))
            store.setMotionDuration(4)
            assertEquals(3, store.state.value.motionDurationSec)
        } finally {
            store.setMotionDuration(5)
        }
        assertEquals(5000L, MotionRecorder.durationMs(store.state.value))
    }
}
