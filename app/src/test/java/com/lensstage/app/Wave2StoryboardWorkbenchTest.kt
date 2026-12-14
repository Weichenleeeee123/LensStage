package com.lensstage.app

import com.lensstage.app.domain.Camera
import com.lensstage.app.domain.MotionClip
import com.lensstage.app.domain.MotionSample
import com.lensstage.app.domain.MotionTranslator
import com.lensstage.app.domain.Shot
import com.lensstage.app.domain.Still
import com.lensstage.app.domain.Style
import com.lensstage.app.domain.V3
import com.lensstage.app.domain.openingSet
import com.lensstage.app.domain.videoPrompts
import com.lensstage.app.state.FilmProduction
import com.lensstage.app.state.LensStageStore
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class Wave2StoryboardWorkbenchTest {
    private fun frame(dir: File, id: String, number: Int): Still {
        val guide = File(dir, "guide-$id.png").apply { writeText("guide") }
        return Still(id, number, 50, Style.RAIN, "雨夜", Camera(V3(1f, 2f, 3f), 12f, -9f),
            "Rain-soaked scene", guide, 35.0, image = guide.absolutePath, source = "白模", aspectScope = true)
    }

    @Test fun editsPersistAndReorderKeepsShotIdentityAcrossAFrameUpdate() {
        val store = LensStageStore
        val before = store.state.value
        val dir = Files.createTempDirectory("lensstage-workbench").toFile()
        val a = frame(dir, "wave2-first", 101)
        val b = frame(dir, "wave2-second", 102)
        val ids = setOf(a.id, b.id)
        FilmProduction.save(a)
        FilmProduction.save(b)
        try {
            store.publish(a)
            store.publish(b)
            store.setAnchorShot(a.id)
            store.toggleStar(a.id)
            store.updateShotActionPrompt(a.id, "侦探抬头")
            store.reorderShot(a.id, 1)
            assertEquals(listOf(b.id, a.id), store.state.value.board.filter { it.id in ids }.map { it.id })
            store.updateExistingShot(a.id) { it.copy(videoPath = "/unused.mp4") }
            val restored = FilmProduction.readShots(dir)
            assertEquals(listOf(b.id, a.id), restored.map { it.id })
            assertEquals(101, restored.last().number)
            assertTrue(restored.last().starred)
            assertEquals("侦探抬头", restored.last().actionPrompt)

            store.startShot(Shot.CRANE)
            store.jumpToShotCamera(a)
            assertEquals(a.camera, store.state.value.camera)
            assertEquals(a.focal, store.state.value.focal)
            assertEquals(a.aspectScope, store.state.value.aspectScope)
            assertNull(store.state.value.shot)

            store.deleteShot(a.id)
            assertFalse(store.updateExistingShot(a.id) { it.copy(source = "late result") })
            assertFalse(store.state.value.board.any { it.id == a.id })
            assertFalse(store.state.value.shotArrivals.values.any { it.id == a.id })
            assertNull(store.state.value.anchorShotId)
            assertTrue(File(dir, "trash/${a.id}/${a.guide.name}").isFile)
            assertEquals(listOf(b.id), FilmProduction.readShots(dir).map { it.id })
        } finally {
            for (id in ids) store.deleteShot(id)
            store.setAnchorShot(before.anchorShotId)
            store.jumpToShotCamera(a.copy(camera = before.camera, focal = before.focal, aspectScope = before.aspectScope))
        }
    }

    @Test fun oldMetadataAndArchivedDeletionPreserveSharedReferences() {
        val store = LensStageStore
        val before = store.state.value
        val dir = Files.createTempDirectory("lensstage-workbench-history").toFile()
        val old = frame(dir, "wave2-legacy", 100)
        val reference = File(dir, "shared.jpg").apply { writeText("cast") }
        FilmProduction.save(old.copy(starred = true, actionPrompt = "Look up", castImagePath = reference.absolutePath,
            anchorImagePath = "asset:rain.jpg"))
        val full = FilmProduction.readShots(dir).single()
        assertEquals(reference.absolutePath, full.castImagePath)
        assertEquals("asset:rain.jpg", full.anchorImagePath)
        val file = File(dir, "${old.id}.json")
        val legacy = JSONObject(file.readText())
        for (key in listOf("starred", "actionPrompt", "castImagePath", "anchorImagePath")) legacy.remove(key)
        file.writeText(legacy.toString())
        val archived = FilmProduction.readShots(dir).single()
        assertEquals(old, archived)
        try {
            store.restoreShotHistory(before.archivedShots + archived)
            store.setAnchorShot(archived.id)
            store.toggleStar(archived.id)
            assertTrue(FilmProduction.readShots(dir).single().starred)
            store.deleteShot(archived.id)
            assertFalse(store.state.value.archivedShots.any { it.id == archived.id })
            assertNull(store.state.value.anchorShotId)
            assertTrue(reference.isFile)
            assertTrue(FilmProduction.readShots(dir).isEmpty())
        } finally {
            store.restoreShotHistory(before.archivedShots)
            store.setAnchorShot(before.anchorShotId)
        }
    }

    @Test fun providerPromptsKeepStaticAndRecordedMotionWhenAddingAnAction() {
        val dir = Files.createTempDirectory("lensstage-workbench-prompts").toFile()
        val shot = frame(dir, "wave2-action", 103)
        val endCamera = Camera(V3(1f, 2f, 0f), 12f, -9f)
        val samples = listOf(MotionSample(0L, shot.camera), MotionSample(2_500L, endCamera))
        val analysis = MotionTranslator.analyze(samples, shot.focal, shot.style, shot.script, openingSet)
        val action = "侦探缓缓抬头"
        for (frame in listOf(shot, shot.copy(motion = MotionClip(samples, analysis, endCamera, shot.guide)))) {
            val (originalZh, originalEn) = frame.videoPrompts(openingSet)
            assertEquals(originalZh to originalEn, frame.copy(actionPrompt = "   ").videoPrompts(openingSet))
            val (zh, en) = frame.copy(actionPrompt = " $action ").videoPrompts(openingSet)
            assertEquals("$originalZh\n演员表演与动作：$action", zh)
            assertEquals("$originalEn\nActor performance and action: $action", en)
        }
    }

    @Test fun poseGuideFilesPersistRestoreAndMoveToTrashOnDelete() {
        val dir = Files.createTempDirectory("lensstage-workbench-pose").toFile()
        val poseStart = File(dir, "pose-shot.png").apply { writeText("pose") }
        val endGuide = File(dir, "guide-end.png").apply { writeText("guide") }
        val poseEnd = File(dir, "pose-end.png").apply { writeText("pose") }
        val endCamera = Camera(V3(1f, 2f, 0f), 12f, -9f)
        val samples = listOf(MotionSample(0L, Camera()), MotionSample(2_500L, endCamera))
        val analysis = MotionTranslator.analyze(samples, 50, Style.RAIN, "雨夜", openingSet)
        val motion = MotionClip(samples, analysis, endCamera, endGuide, endPoseFile = poseEnd)
        val shot = frame(dir, "wave2-pose", 104).copy(poseFile = poseStart, motion = motion)

        FilmProduction.save(shot)
        val restored = FilmProduction.readShots(dir).single()
        assertEquals(poseStart.absolutePath, restored.poseFile?.absolutePath)
        assertEquals(poseEnd.absolutePath, restored.motion?.endPoseFile?.absolutePath)

        val metaFile = File(dir, "${shot.id}.json")
        val legacy = JSONObject(metaFile.readText())
        legacy.remove("poseGuide")
        legacy.getJSONObject("motion").remove("endPoseGuide")
        metaFile.writeText(legacy.toString())
        val legacyRestored = FilmProduction.readShots(dir).single()
        assertNull(legacyRestored.poseFile)
        assertNull(legacyRestored.motion?.endPoseFile)

        FilmProduction.save(shot)
        FilmProduction.deleteShotFiles(null, shot)
        assertFalse(poseStart.exists())
        assertFalse(poseEnd.exists())
        assertTrue(File(dir, "trash/${shot.id}/${poseStart.name}").isFile)
        assertTrue(File(dir, "trash/${shot.id}/${poseEnd.name}").isFile)
    }
}
