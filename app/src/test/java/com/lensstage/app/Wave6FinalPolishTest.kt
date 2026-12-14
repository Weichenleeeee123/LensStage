package com.lensstage.app

import com.lensstage.app.domain.*
import com.lensstage.app.state.FilmProduction
import com.lensstage.app.state.LensStageStore
import com.lensstage.app.state.SceneProjectStore
import com.lensstage.app.state.SetState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class Wave6FinalPolishTest {
    @Test fun draftRoundTripsAndDoesNotAppearInTheProjectList() {
        val dir = Files.createTempDirectory("lensstage-wave6-draft").toFile()
        val projects = SceneProjectStore(dir)
        val scene = SetState(style = Style.SUN, script = "A new scene", camera = Camera(V3(1f, 2f, 3f), 16f, -8f, 5f),
            customStylePrompt = "Painted backdrop", castImagePath = "/cast/reference.jpg", anchorShotId = "approved-shot",
            builtInCastStyle = Style.NEON, focal = 35, aspectScope = true, fullSet = false, selected = 4,
            props = listOf(stock(4, Asset.REACH, V3(z = -2f))))
        val saved = projects.save(scene, "Saved scene")
        val draft = scene.copy(currentProjectId = saved.projectId, script = "Updated direction")
        projects.saveDraft(draft)
        assertEquals(draft, SceneProjectStore(dir).loadDraft())
        assertNull(projects.loadDraft(newerThanMs = Long.MAX_VALUE))
        assertEquals(listOf(saved), projects.list())
        projects.clearDraft()
        assertNull(SceneProjectStore(dir).loadDraft())
        assertEquals(listOf(saved), projects.list())
    }

    @Test fun boardsRestoreWithTheirProjectAndKeepSavedShotOrder() {
        val dir = Files.createTempDirectory("lensstage-wave6-projects").toFile()
        val storyboard = File(dir, "storyboard").apply { mkdir() }
        val store = LensStageStore
        val before = store.state.value
        fun shot(id: String, number: Int) = Still(id, number, 35, Style.RAIN, "", Camera(), "",
            File(storyboard, "guide-$id.png").apply { writeText("guide") }, 0.0)

        try {
            store.newProject(dir)
            store.restoreShotHistory(emptyList())
            val a = shot("wave6-a", 1)
            val b = shot("wave6-b", 2)
            store.publish(a)
            store.publish(b)
            store.reorderShot(a.id, 1)
            val first = store.saveProject(dir, "First scene").projectId
            assertEquals(listOf(first, first), store.state.value.board.map { it.projectId })
            store.newProject(dir)
            assertTrue(store.state.value.board.isEmpty())
            val c = shot("wave6-c", 3)
            store.publish(c)
            val second = store.saveProject(dir, "Second scene").projectId
            assertEquals(listOf(c.id), store.state.value.board.map { it.id })

            store.loadProject(dir, first)
            assertEquals(listOf(b.id, a.id), store.state.value.board.map { it.id })
            assertEquals(listOf(second), store.state.value.archivedShots.map { it.projectId })
            store.loadProject(dir, second)
            assertEquals(listOf(c.id), store.state.value.board.map { it.id })
            store.newProject(dir)
            store.restoreShotHistory(FilmProduction.readShots(storyboard))
            store.restoreProjects(dir, first)
            assertEquals(listOf(b.id, a.id), store.state.value.board.map { it.id })
            assertEquals(listOf(c.id), store.state.value.archivedShots.map { it.id })
        } finally {
            store.newProject(dir)
            store.setProjectsDirForTest(null)
            store.restoreShotHistory(before.archivedShots)
            for (frame in before.board) store.publish(frame)
        }
    }

    @Test fun newerDraftRecoversAcrossProjectRestoreAndExplicitLoadClearsIt() {
        val dir = Files.createTempDirectory("lensstage-wave6-recovery").toFile()
        val store = LensStageStore
        try {
            store.newProject(dir)
            store.setCustomStylePrompt("Saved style")
            val saved = store.saveProject(dir, "Draft recovery")
            store.setCustomStylePrompt("Unsaved style")
            store.lens(35)
            store.flushDraft()
            val draft = File(dir, "projects/draft.json")
            val doc = JSONObject(draft.readText())
            draft.writeText(doc.put("updatedAtMs", saved.updatedAtMs + 1).toString())
            store.restoreProjects(dir, saved.projectId)
            assertEquals(saved.projectId, store.state.value.currentProjectId)
            assertEquals("Unsaved style", store.state.value.customStylePrompt)
            assertEquals(35, store.state.value.focal)
            store.loadProject(dir, saved.projectId)
            assertEquals("Saved style", store.state.value.customStylePrompt)
            store.flushDraft()
            assertNull(SceneProjectStore(dir).loadDraft())
        } finally {
            store.newProject(dir)
            store.setProjectsDirForTest(null)
        }
    }

    @Test fun filmPromptAt85mmIncludesOnlyInFrameActors() {
        val props = listOf(
            stock(1, Asset.REACH, V3(.2f, 0f, -3f)).copy(actorName = "InFrame"),
            stock(2, Asset.REACH, V3(0f, 0f, 2f)).copy(actorName = "BehindCamera"),
            stock(3, Asset.REACH, V3(1f, 0f, -3f)).copy(actorName = "OutsideFrame"),
            stock(4, Asset.REACH, V3(0f, 0f, -.08f)).copy(actorName = "TooClose"),
        )
        val prompt = filmPrompt(props, Camera(V3(), 0f, 0f), 85, Style.RAIN, "")
        assertTrue(prompt.contains("A: InFrame · 伸探"))
        for (name in listOf("BehindCamera", "OutsideFrame", "TooClose")) assertFalse(prompt.contains(name))
    }

    @Test(timeout = 5000) fun cancellingVideoStopsTheJobAndIgnoresLateProgress() = runBlocking {
        val id = "wave6-video"
        val started = CompletableDeferred<(String) -> Unit>()
        val cancelled = CompletableDeferred<Unit>()
        try {
            FilmProduction.launchVideoWork(id, "正在提交", this) { progress ->
                started.complete(progress)
                try {
                    awaitCancellation()
                } finally {
                    cancelled.complete(Unit)
                }
            }
            val progress = started.await()
            assertTrue(FilmProduction.videoWork.value.getValue(id).active)
            FilmProduction.cancelVideo(id)
            cancelled.await()
            progress("过期进度")
            assertEquals(FilmProduction.VideoWork(false, "已取消生成"), FilmProduction.videoWork.value[id])
        } finally {
            FilmProduction.clearVideoWork(id)
        }
    }

    @Test fun sceneEditsPersistEachLampBeamSetting() {
        val dir = Files.createTempDirectory("lensstage-wave6-lamp").toFile()
        val store = LensStageStore
        try {
            store.newProject(dir)
            store.add(Asset.CYAN)
            val lamp = requireNotNull(store.state.value.subject)
            for (beam in listOf(LampBeam.SOFT, LampBeam.STANDARD, LampBeam.HARD)) {
                store.edit(lamp.id) { it.copy(lamp = requireNotNull(it.lamp).copy(beam = beam)) }
                store.flushDraft()
                val restored = SceneProjectStore(dir).loadDraft()
                assertEquals(beam, restored?.subject?.lamp?.beam)
            }
        } finally {
            store.newProject(dir)
            store.setProjectsDirForTest(null)
        }
    }

    @Test fun scopeCropMatchesGuideAndStillDimensionsAndSkipsAlreadyWideImages() {
        assertEquals(ScopeCrop(74, 428), scopeCropBounds(1024, 576))
        assertEquals(ScopeCrop(184, 1072), scopeCropBounds(2560, 1440))
        assertNull(scopeCropBounds(2560, 1072))
        assertNull(scopeCropBounds(0, 576))
    }

    @Test fun sceneProjectStoreRoundTripsActorAppearance() {
        val dir = Files.createTempDirectory("lensstage-wave6-appearance").toFile()
        val projects = SceneProjectStore(dir)
        val actor = stock(1, Asset.GLANCE, V3(z = -2f)).copy(actorAppearance = "Woman in navy coat")
        val scene = SetState(style = Style.RAIN, props = listOf(actor))
        val saved = projects.save(scene, "Appearance check")
        val restored = projects.load(saved.projectId)
        assertEquals("Woman in navy coat", restored?.props?.single()?.actorAppearance)
    }
}
