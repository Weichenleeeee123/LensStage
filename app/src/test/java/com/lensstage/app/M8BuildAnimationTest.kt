package com.lensstage.app

import com.lensstage.app.domain.*
import com.lensstage.app.state.LensStageStore
import org.junit.Assert.*
import org.junit.Test

class M8BuildAnimationTest {
    @Test fun buildsSevenTiersAroundPartBottomsAndRestoresExactVertexCoordinates() {
        val code = """
            stack(overlap = 0) {
              material(.38,.39,.41)
              box(.9,.5,.9); box(.8,.5,.8); box(.7,.5,.7)
              box(.6,.5,.6); box(.5,.5,.5); box(.4,.5,.4)
              material(.8,.29,.14,.91); box(.3,.5,.3)
            }
        """.trimIndent()
        val report = CodeCadEngine.compile(code)
        val start = BuildPlayback(1, setOf(8), fullSet = false)
        val final = start.copy(elapsed = start.duration)
        assertEquals((0..6).toList(), report.parts.map { it.buildTier })
        for (part in report.parts) {
            assertEquals(part.positions.indices.step(3).minOf { part.positions[it + 1] }, part.pivotY, 1e-6f)
            val initial = buildGrowth(start, BuildRole.HERO, part.buildTier)
            val complete = buildGrowth(final, BuildRole.HERO, part.buildTier)
            assertEquals(.01f, initial.scaleY, 1e-6f)
            assertEquals(part.pivotY, part.pivotY * initial.scaleY + initial.offsetY(part.pivotY), 1e-6f)
            assertTrue(complete.visible)
            val completedVertices = part.positions.mapIndexed { index, value ->
                if (index % 3 == 1) value * complete.scaleY + complete.offsetY(part.pivotY) else value * complete.scaleXZ
            }
            assertArrayEquals(part.positions, completedVertices.toFloatArray(), 0f)
            assertTrue(part.positions.all(Float::isFinite))
        }
        assertFalse(buildGrowth(start.copy(elapsed = .55f), BuildRole.HERO, BUILD_LAST_TIER).visible)
    }

    @Test fun manyMaterialsStayWithinTheDrawBudgetWithoutLosingGeometryOrEmissiveOrdering() {
        val report = CodeCadEngine.compile("""
            for (i in 0..<36) {
              material(i / 36,.24,.40, (i % 2) * .94)
              translate(0,.05 + i * .06,0) { box(.9,.10,.9) }
            }
        """.trimIndent())
        assertEquals(36 * 24, report.vertexCount)
        assertEquals(36 * 12, report.triangleCount)
        assertTrue(report.parts.size <= MAX_BUILD_BATCHES)
        assertEquals(report.vertexCount, report.parts.sumOf { it.positions.size / 3 })
        assertEquals(report.triangleCount, report.parts.sumOf { it.indices.size / 3 })
        for (part in report.parts) {
            assertTrue(part.indices.all { it in 0 until part.positions.size / 3 })
            assertEquals(part.emissive > .5f, part.buildTier == BUILD_LAST_TIER)
        }
    }

    @Test fun fullSetTimelineStaggersShellHeroDressingAndLights() {
        val build = BuildPlayback(2, setOf(9, 10), fullSet = true)
        val at30 = build.copy(elapsed = .30f * build.duration)
        val at70 = build.copy(elapsed = .70f * build.duration)
        assertEquals(1f, buildGrowth(at30, BuildRole.SHELL, 0).scaleY, 0f)
        assertTrue(buildGrowth(at30, BuildRole.HERO, 0).scaleY in .01f..<1f)
        assertFalse(buildGrowth(at30, BuildRole.DRESSING, 0).visible)
        assertEquals(0f, buildLightGain(at30), 0f)
        assertTrue(buildGrowth(at70, BuildRole.DRESSING, 0).visible)
        assertTrue(buildLightGain(at70) in 0f..<1f)
        assertEquals(1f, buildLightGain(build.copy(elapsed = build.duration)), 0f)
    }

    @Test fun editingAndCameraMovesDoNotRestartTheGenerationAndFlashCompletesIt() {
        val store = LensStageStore
        store.resetSet()
        try {
            val before = store.state.value.buildGeneration
            val model = CodeCadEngine.compileToModel("木台", "box(.6,.3,.6)").first
            store.add(model)
            val applied = store.state.value
            assertEquals(before + 1, applied.buildGeneration)
            assertEquals(setOf(applied.selected), applied.construction?.ids)
            store.advanceConstruction(applied.buildGeneration, .25f)
            store.lens(50)
            store.scaleBy(applied.selected, 1.12f)
            assertEquals(applied.buildGeneration, store.state.value.buildGeneration)
            assertEquals(.25f, store.state.value.construction!!.elapsed, 0f)
            store.triggerFlash()
            assertNull(store.state.value.construction)
            val revised = CodeCadEngine.compileToModel("高木台", "box(.6,.6,.6)").first
            store.replaceModel(applied.selected, revised)
            assertEquals(before + 2, store.state.value.buildGeneration)
            store.advanceConstruction(applied.buildGeneration, 2f)
            assertNotNull(store.state.value.construction)
            store.stage(true)
            assertNull(store.state.value.construction)
        } finally {
            store.stage(false)
            store.resetSet()
        }
    }

    @Test fun previewWaveStaggersMultiplePropsSequentiallyBeforeSettling() {
        val playback = BuildPlayback(1, setOf(10, 11, 12), fullSet = false, staggerOrder = listOf(10, 11, 12))
        assertTrue(playback.duration > 1.2f)
        val early = playback.copy(elapsed = .12f)
        val firstEarly = buildGrowth(early, BuildRole.DRESSING, 0, propIndex = 0)
        val thirdEarly = buildGrowth(early, BuildRole.DRESSING, 0, propIndex = 2)
        assertTrue(firstEarly.visible && firstEarly.scaleY > .01f)
        assertFalse(thirdEarly.visible)

        val end = playback.copy(elapsed = playback.duration)
        for (idx in 0..2) {
            val done = buildGrowth(end, BuildRole.DRESSING, BUILD_LAST_TIER, propIndex = idx)
            assertTrue(done.visible)
            assertEquals(1f, done.scaleY, 1e-6f)
        }
    }
}
