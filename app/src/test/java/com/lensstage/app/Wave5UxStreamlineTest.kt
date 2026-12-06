package com.lensstage.app

import com.lensstage.app.domain.Asset
import com.lensstage.app.domain.Still
import com.lensstage.app.domain.Style
import com.lensstage.app.state.LensStageStore
import com.lensstage.app.state.SceneProjectStore
import com.lensstage.app.state.SetState
import com.lensstage.app.state.StoryboardReveals
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class Wave5UxStreamlineTest {
    private val store = LensStageStore

    @Test fun stylePromptAutosavesEachEditAsOneUndoStep() {
        val original = store.state.value.customStylePrompt
        val gesture = store.beginGestureUndo()
        try {
            for (text in listOf("Soft", "Soft watercolor", "Soft watercolor with gold trim")) {
                store.setCustomStylePrompt(text, gesture)
                assertEquals(text, store.state.value.customStylePrompt)
            }
            store.commitGestureUndo(gesture)
            store.undo()
            assertEquals(original, store.state.value.customStylePrompt)
            store.redo()
            assertEquals("Soft watercolor with gold trim", store.state.value.customStylePrompt)
        } finally {
            store.commitGestureUndo(gesture)
            store.setCustomStylePrompt(original)
        }
    }

    @Test fun actorNameAutosavesEachEditAsOneUndoStep() = withActor { actor ->
        val gesture = store.beginGestureUndo()
        try {
            for (text in listOf("主", "主角", " 主角 A ")) {
                store.renameActor(actor, text, gesture)
                assertEquals(text.trim(), store.state.value.subject?.actorName)
            }
            store.commitGestureUndo(gesture)
            store.undo()
            assertNull(store.state.value.subject?.actorName)
            store.redo()
            assertEquals("主角 A", store.state.value.subject?.actorName)
        } finally {
            store.commitGestureUndo(gesture)
        }
    }

    @Test fun editsWithoutAGestureKeepDiscreteUndoSteps() = withActor { actor ->
        val original = store.state.value.customStylePrompt
        try {
            store.setCustomStylePrompt("Rim lighting")
            store.setCustomStylePrompt("Rim lighting with warm fill")
            store.renameActor(actor, "主角 A")
            store.renameActor(actor, "对手 B")
            store.undo()
            assertEquals("主角 A", store.state.value.subject?.actorName)
            store.undo()
            assertNull(store.state.value.subject?.actorName)
            store.undo()
            assertEquals("Rim lighting", store.state.value.customStylePrompt)
            store.undo()
            assertEquals(original, store.state.value.customStylePrompt)
        } finally {
            store.setCustomStylePrompt(original)
        }
    }

    @Test fun openingHistoryIsTransientAndDoesNotCreateUndoEntries() {
        val original = store.state.value.customStylePrompt
        val prompt = "History check: $original"
        try {
            store.setCustomStylePrompt(prompt)
            val before = store.state.value
            store.requestOpenHistory()
            store.requestOpenHistory()
            val sequence = before.openHistorySeq + 2L
            assertEquals(before.copy(openHistorySeq = sequence), store.state.value)
            store.undo()
            assertEquals(original, store.state.value.customStylePrompt)
            assertEquals(sequence, store.state.value.openHistorySeq)
            assertTrue(store.state.value.canRedo)
            store.redo()
            assertEquals(prompt, store.state.value.customStylePrompt)
            assertEquals(sequence, store.state.value.openHistorySeq)

            val persisted = SetState(customStylePrompt = prompt, style = Style.NEON, openHistorySeq = sequence)
            val root = Files.createTempDirectory("lensstage-history-signal").toFile()
            val id = SceneProjectStore(root).save(persisted, "History check").projectId
            assertEquals(persisted.copy(currentProjectId = id, openHistorySeq = 0L), SceneProjectStore(root).load(id))
        } finally {
            store.setCustomStylePrompt(original)
        }
    }

    @Test fun switchingInspirationCanRestoreThePreviousSceneInOneUndo() {
        store.pickInspiration(Style.RAIN)
        try {
            val before = store.state.value
            assertTrue(before.hasScene)
            assertTrue(store.pickInspiration(Style.NEON, before))
            try {
                assertEquals(Style.NEON, store.state.value.style)
                assertNotEquals(before.props, store.state.value.props)
            } finally {
                store.undo()
            }
            val restored = store.state.value
            assertEquals(before.props, restored.props)
            assertEquals(before.selected, restored.selected)
            assertEquals(before.camera, restored.camera)
            assertEquals(before.focal, restored.focal)
            assertEquals(before.script, restored.script)
            assertEquals(before.style, restored.style)
        } finally {
            store.undo()
        }
    }

    @Test fun reorderingPreservesShotNumbersAndDoesNotRevealAnAlreadySeenShot() {
        val root = Files.createTempDirectory("lensstage-wave5-order").toFile()
        val before = store.state.value
        val firstNumber = ((before.board + before.archivedShots).maxOfOrNull { it.number } ?: 0) + 1
        val first = shot(root, "first", firstNumber)
        val second = shot(root, "second", firstNumber + 1)
        val ids = setOf(first.id, second.id)
        val reveals = StoryboardReveals()
        val storyboard = SetState(boardSlotOffset = firstNumber - 1)
        assertTrue(reveals.newSlots(storyboard.copy(board = listOf(first.copy(image = null)))).isEmpty())

        try {
            store.publish(first)
            store.publish(second)
            assertEquals(listOf(0, 1), reveals.newSlots(storyboard.copy(board = listOf(first, second))))
            store.reorderShot(second.id, -1)
            val ordered = store.state.value.board.filter { it.id in ids }
            assertEquals(listOf(second, first), ordered)
            assertTrue(reveals.newSlots(storyboard.copy(board = ordered)).isEmpty())
        } finally {
            for (id in ids) store.deleteShot(id)
        }
    }

    private fun withActor(test: (Int) -> Unit) {
        val previousSelection = store.state.value.selected
        store.add(Asset.REACH)
        val actor = requireNotNull(store.state.value.subject).id
        try {
            test(actor)
        } finally {
            store.select(actor)
            store.deleteSelected()
            store.select(previousSelection)
        }
    }

    private fun shot(directory: File, suffix: String, number: Int): Still {
        val guide = File(directory, "$suffix.png")
        return Still("wave5-$suffix", number, 35, Style.RAIN, "", SetState().camera, "", guide, 20.0,
            image = guide.absolutePath, source = "白模")
    }
}
