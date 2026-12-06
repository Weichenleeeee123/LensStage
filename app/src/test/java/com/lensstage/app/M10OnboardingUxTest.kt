package com.lensstage.app

import com.lensstage.app.domain.Asset
import com.lensstage.app.domain.CameraPreset
import com.lensstage.app.domain.CodeCadEngine
import com.lensstage.app.domain.Gel
import com.lensstage.app.domain.Lamp
import com.lensstage.app.domain.Still
import com.lensstage.app.domain.Style
import com.lensstage.app.domain.V3
import com.lensstage.app.domain.filmPrompt
import com.lensstage.app.state.LensStageStore
import com.lensstage.app.state.SetState
import com.lensstage.app.state.StoryboardReveals
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class M10OnboardingUxTest {
    @Test fun coldStartHasAnEmptyFullSizeStageAndSafeCamera() {
        val state = SetState()
        assertTrue(state.props.isEmpty())
        assertTrue(state.board.isEmpty())
        assertFalse(state.hasScene)
        assertFalse(state.hasCapturedShot)
        assertNull(state.subject)
        assertEquals(V3(14f, .14f, 12f), state.miniatureDeck.size)
        assertTrue(state.miniatureScale.isFinite() && state.miniatureScale > 0f)
        assertEquals(24, CameraPreset.WIDE.setup(state.props).focal)
        assertTrue(filmPrompt(state.props, state.camera, state.focal, state.style, state.script).contains("Soft ambient light."))
    }

    @Test fun manualAdditionAndDeletingTheLastPropReturnToAnEmptyStage() {
        val store = LensStageStore
        store.clearSet()
        try {
            val empty = store.state.value
            store.deleteSelected()
            assertSame(empty, store.state.value)
            store.add(Asset.SOFT)
            assertNotNull(store.state.value.subject?.lamp)
            assertFalse(store.state.value.hasScene)

            val (model) = CodeCadEngine.compileToModel("测试道具", "box(1,1,1)")
            store.add(model)
            assertTrue(store.state.value.hasScene)
            store.deleteSelected()
            store.deleteSelected()
            assertTrue(store.state.value.props.isEmpty())
            assertNull(store.state.value.subject)
            assertNull(store.state.value.construction)
        } finally {
            store.resetSet()
        }
    }

    @Test fun pickingInspirationFromEmptyStartsFullSceneConstruction() {
        val store = LensStageStore
        store.clearSet()
        try {
            store.pickInspiration(Style.RAIN)
            val state = store.state.value
            val build = checkNotNull(state.construction)
            assertTrue(state.hasScene)
            assertEquals("雨夜东方古亭庭院", state.script)
            assertEquals(8, state.props.size)
            assertNotNull(state.subject)
            assertTrue(build.fullSet)
            assertEquals(0f, build.elapsed, 0f)
            assertEquals(state.props.map { it.id }.toSet(), build.ids)
            store.advanceConstruction(build.generation, build.duration)
            assertNull(store.state.value.construction)
        } finally {
            store.resetSet()
        }
    }

    @Test fun storyboardRevealsOnlyCompletedShotsAndOnlyOncePerArrival() {
        val empty = SetState()
        val shutter = Still("first", 53, 24, Style.RAIN, "庭院", empty.camera, "", File("guide.png"), 42.0)
        val history = listOf(shutter.copy(id = "old", number = 52, image = "asset:old-demo.jpg"))
        val coldStart = empty.copy(archivedShots = history)
        val reveals = StoryboardReveals()
        assertTrue(coldStart.board.isEmpty())
        assertFalse(coldStart.hasCapturedShot)
        assertTrue(reveals.newSlots(coldStart).isEmpty())
        val pending = coldStart.copy(board = listOf(shutter))
        assertFalse(pending.hasCapturedShot)
        assertTrue(reveals.newSlots(pending).isEmpty())
        val first = shutter.copy(image = shutter.guide.path)
        val captured = coldStart.copy(board = listOf(first))
        assertTrue(captured.hasCapturedShot)
        assertEquals(listOf(0), reveals.newSlots(captured))
        assertTrue(reveals.newSlots(captured.copy(board = listOf(first.copy(videoPath = "clip.mp4")))).isEmpty())
        val second = first.copy(id = "second", number = 54)
        assertEquals(listOf(1), reveals.newSlots(captured.copy(board = listOf(first, second))))
    }

    @Test fun studioOpensAtGuideCaptureAndKeepsTheSameWindowWhenTheStillArrives() {
        val initial = SetState()
        val guide = File("guide.png")
        val pending = Still("pending", 1, 24, Style.RAIN, "", initial.camera, "", guide, 48.0)
        val reveals = StoryboardReveals()
        assertEquals(listOf(0), reveals.newSlots(initial.copy(board = listOf(pending)), includePending = true))
        val still = pending.copy(image = "generated.jpg")
        assertTrue(reveals.newSlots(initial.copy(board = listOf(still)), includePending = true).isEmpty())
        assertTrue(reveals.newSlots(initial.copy(board = listOf(still))).isEmpty())
    }

    @Test fun temperatureAdjustmentInterpolatesWithoutChangingExistingGels() {
        for (gel in Gel.entries) {
            assertEquals(gel.rgb, Lamp(gel).rgb)
            assertEquals(gel.rgb, Lamp(gel, temperature = gel.kelvin).rgb)
        }
        val midpoint = Lamp(Gel.WHITE, temperature = 6500)
        assertEquals(Gel.WHITE.rgb * .5f + Gel.COOL.rgb * .5f, midpoint.rgb)
    }
}
