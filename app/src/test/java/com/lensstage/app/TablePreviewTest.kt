package com.lensstage.app

import com.lensstage.app.ai.DirectorPreview
import com.lensstage.app.domain.*
import com.lensstage.app.state.LensStageStore
import com.lensstage.app.state.SetState
import com.lensstage.app.state.TablePreview
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class TablePreviewTest {
    private val store = LensStageStore
    private val setup = CameraSetup(Camera(V3(0f, 2f, 6f)), 35)

    private fun snapshot(base: SetState, code: String, growing: Set<Int>): TablePreview {
        val mesh = CodeCadEngine.compileToModel("展台", code).first
        val props = listOf(
            Prop(40, mesh, V3(z = -1f), buildRole = BuildRole.HERO),
            stock(77, Asset.GLANCE, V3(2f, 0f, 1f))
        )
        return TablePreview(base, DirectorPreview(props, Style.SUN, setup, "展台位于演员身后", growing))
    }

    @Test fun projectionKeepsTheDraftAndReviewSeparateAndUsesTemporaryGrowth() {
        val shot = Still("review", 1, 24, Style.RAIN, "天台", Camera(), "", File("guide.png"), 1.0)
        val base = SetState(props = listOf(stock(99, Asset.ARCH, V3())), board = listOf(shot),
            selected = 99, mrPipVisible = true, buildGeneration = 22)
        val frame = snapshot(base, "box(2,.2,1)", setOf(77))
        assertTrue(frame.appliesTo(base))
        assertFalse(frame.appliesTo(base.copy(space = com.lensstage.app.state.Space.STUDIO)))
        assertFalse(frame.appliesTo(base.copy(camera = setup.camera.copy(yaw = 10f))))
        assertEquals(listOf(100, 101), frame.scene.props.map(Prop::id))
        assertEquals(setOf(101), frame.scene.construction!!.ids)
        assertTrue(frame.scene.construction!!.generation < 0)
        assertFalse(frame.scene.captureMrPip)
        assertTrue(frame.scene.board.isEmpty())
        assertEquals(listOf(shot), base.board)
        assertEquals(99, base.selected)
        assertEquals(22, base.buildGeneration)
        assertEquals(setup.camera, frame.scene.camera)
    }

    @Test fun cancellationAndStaleCleanupCannotCommitOrHideTheNextSnapshot() = runBlocking {
        val base = store.state.value
        val frame = snapshot(base, "box(1,.25,1)", setOf(40))
        val replacement = snapshot(base, "box(1,.75,1)", setOf(40))
        try {
            val request = launch(start = CoroutineStart.UNDISPATCHED) {
                store.showPreview(frame)
                try {
                    frame.awaitGrowth()
                    fail("Cancelled preview should not be committed")
                } finally {
                    store.hidePreview(frame)
                }
            }
            assertSame(frame, store.tablePreview.value)
            store.showPreview(replacement)
            request.cancelAndJoin()
            assertSame(replacement, store.tablePreview.value)
            assertSame(base, store.state.value)
        } finally {
            store.hidePreview(replacement)
            store.hidePreview(frame)
        }
        assertNull(store.tablePreview.value)
    }

    @Test fun finishedReplacementCommitsOnceWithoutGrowingTheSameModelsAgain() {
        val base = store.state.value
        val layout = snapshot(base, "box(1,.2,1)", setOf(40, 77))
        val final = snapshot(base, "stack { box(1,.2,1); pillar(.2,.8) }", setOf(40))
        try {
            store.showPreview(layout)
            layout.finishGrowth()
            store.showPreview(final)
            assertEquals(layout.scene.props.map(Prop::id), final.scene.props.map(Prop::id))
            assertEquals(setOf(final.scene.props.first().id), final.scene.construction!!.ids)
            assertNotEquals(layout.scene.construction!!.generation, final.scene.construction!!.generation)
            assertSame(base, store.state.value)
            final.finishGrowth()
            assertTrue(store.replaceSceneIfUnchanged(base, final.plan.props, "展厅", Style.SUN, setup, final))
            val committed = store.state.value
            assertEquals(final.scene.props, committed.props)
            assertEquals(base.sceneRevision + 1, committed.sceneRevision)
            assertNull(committed.construction)
            assertFalse(final.appliesTo(committed))
            assertFalse(store.replaceSceneIfUnchanged(base, final.plan.props, "过期结果", Style.NEON, setup, final))
            store.undo()
            assertEquals(base.props, store.state.value.props)
            assertEquals(base.board, store.state.value.board)
            assertEquals(base.camera, store.state.value.camera)
        } finally {
            store.hidePreview(final)
            store.hidePreview(layout)
        }
    }
}
