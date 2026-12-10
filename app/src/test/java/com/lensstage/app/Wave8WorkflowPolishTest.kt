package com.lensstage.app

import com.lensstage.app.domain.Camera
import com.lensstage.app.domain.MotionClip
import com.lensstage.app.domain.MotionSample
import com.lensstage.app.domain.MotionTranslator
import com.lensstage.app.domain.Still
import com.lensstage.app.domain.Style
import com.lensstage.app.domain.V3
import com.lensstage.app.domain.VoiceStateMachine
import com.lensstage.app.domain.interpolateMotionCamera
import com.lensstage.app.render.Guide
import com.lensstage.app.state.FilmProduction
import com.lensstage.app.state.LanExportServer
import com.lensstage.app.state.LensStageStore
import com.lensstage.app.state.SceneProjectStore
import com.lensstage.app.state.SetState
import com.lensstage.app.state.StoryboardExporter
import com.lensstage.app.state.continuityAnchorPath
import com.lensstage.app.state.generatedReferencePath
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
import java.util.zip.ZipFile
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class Wave8WorkflowPolishTest {
    private val store = LensStageStore

    @Test fun studioShowsOnlyNewExposuresAndKeepsDismissedResultsClosedWhenTheyFinish() = withScene { _, storyboard ->
        val old = draftShot(storyboard, "before-entry", 7)
        assertNull(store.state.value.latestStudioExposure(old.number, null))
        val take = draftShot(storyboard, "in-studio", 8)
        assertEquals(take.id, store.state.value.latestStudioExposure(old.number, null)?.id)
        assertNull(store.state.value.latestStudioExposure(old.number, take.id))
        store.updateExistingShot(take.id) { it.copy(image = "asset:in-studio.jpg", source = "在线生成") }
        assertNull(store.state.value.latestStudioExposure(old.number, take.id))
        val next = draftShot(storyboard, "next-take", 9)
        assertEquals(next.id, store.state.value.latestStudioExposure(old.number, take.id)?.id)
    }

    @Test fun recordedCameraUsesExactEndpointsAndInterpolatesShortestAngles() {
        val first = Camera(V3(-2f, 1f, 3f), 170f, -12f, 15f)
        val last = Camera(V3(4f, 3f, -1f), -170f, 20f, -5f)
        val samples = listOf(MotionSample(0, first), MotionSample(1000, last))
        for (elapsed in listOf(-100f, 0f)) assertEquals(first, interpolateMotionCamera(samples, elapsed))
        for (elapsed in listOf(1000f, 1200f)) assertEquals(last, interpolateMotionCamera(samples, elapsed))
        val midpoint = interpolateMotionCamera(samples, 500f)
        assertEquals(V3(1f, 2f, 1f), midpoint.position)
        assertEquals(180f, midpoint.yaw, .001f)
        assertEquals(4f, midpoint.pitch, .001f)
        assertEquals(5f, midpoint.roll, .001f)
        assertEquals(-175f, interpolateMotionCamera(samples, 750f).yaw, .001f)
        assertEquals(first, interpolateMotionCamera(samples.take(1), 999f))
        assertEquals(Camera(), interpolateMotionCamera(emptyList(), 0f))
    }

    @Test fun unsavedBoardRecoversAfterRestartAndBecomesPartOfSavedScene() = withScene { root, storyboard ->
        val first = draftShot(storyboard, "first", 14)
        val second = draftShot(storyboard, "second", 15)
        store.reorderShot(second.id, -1)
        store.flushDraft()
        val draftId = requireNotNull(store.state.value.draftBoardId)
        assertEquals(draftId, SceneProjectStore(root).loadDraft()?.draftBoardId)
        assertTrue(FilmProduction.readShots(storyboard).all { it.projectId == draftId })

        // Rebuild the store's shot history from disk before loading the draft, just as at startup.
        store.newProject(root.resolve("fresh-process"))
        store.restoreShotHistory(FilmProduction.readShots(storyboard))
        store.restoreProjects(root, null)
        assertEquals(listOf(second.id, first.id), store.state.value.board.map(Still::id))
        assertEquals(draftId, store.state.value.draftBoardId)

        val saved = store.saveProject(root, "雨夜外景")
        assertNull(store.state.value.draftBoardId)
        assertNull(SceneProjectStore(root).loadDraft())
        assertNull(SceneProjectStore(root).load(saved.projectId)?.draftBoardId)
        assertFalse(root.resolve("projects/${saved.projectId}.json").readText().contains("draftBoardId"))
        assertTrue(FilmProduction.readShots(storyboard).all { it.projectId == saved.projectId })
        store.newProject(root)
        assertTrue(store.state.value.board.isEmpty())
        store.loadProject(root, saved.projectId)
        assertEquals(listOf(second.id, first.id), store.state.value.board.map(Still::id))
    }

    @Test fun replacementArchivesBoardAndUndoRestoresEditedShotsAndContinuity() = withScene { _, storyboard ->
        val a = draftShot(storyboard, "rain-a", 41)
        val b = draftShot(storyboard, "rain-b", 42)
        store.reorderShot(b.id, -1)
        store.updateExistingShot(a.id) { it.copy(image = "asset:rain.jpg", source = "在线生成") }
        val before = store.state.value
        assertEquals(a.id, before.anchorShotId)

        assertTrue(store.pickInspiration(Style.NEON, before))
        assertTrue(store.state.value.board.isEmpty())
        assertNull(store.state.value.draftBoardId)
        assertNull(store.state.value.anchorShotId)
        assertEquals(listOf(b.id, a.id), store.state.value.archivedShots.map(Still::id))
        store.toggleStar(b.id)
        val neon = draftShot(storyboard, "neon-a", 43)

        store.undo()
        val restored = store.state.value
        assertEquals(before.props, restored.props)
        assertEquals(listOf(b.id, a.id), restored.board.map(Still::id))
        assertTrue(restored.board.first().starred)
        assertEquals(before.draftBoardId, restored.draftBoardId)
        assertEquals(a.id, restored.anchorShotId)
        assertEquals(neon.id, restored.archivedShots.single().id)

        store.redo()
        assertEquals(listOf(neon.id), store.state.value.board.map(Still::id))
        assertEquals(setOf(a.id, b.id), store.state.value.archivedShots.map(Still::id).toSet())
    }

    @Test fun onlyAnActiveGeneratedStillBecomesTheAutomaticAnchorAndManualClearSticks() = withScene { root, storyboard ->
        val first = draftShot(storyboard, "take-one", 6)
        store.updateExistingShot(first.id) { it.copy(image = it.guide.absolutePath, source = "离线实拍") }
        assertNull(store.state.value.anchorShotId)
        assertNull(store.state.value.continuityAnchorPath())
        store.updateExistingShot(first.id) { it.copy(image = "asset:first.jpg", source = "免费体验 · Gemini") }
        assertEquals(first.id, store.state.value.anchorShotId)
        assertEquals("asset:first.jpg", store.state.value.continuityAnchorPath())

        store.setAnchorShot(null)
        assertTrue(store.state.value.anchorManuallyCleared)
        val second = draftShot(storyboard, "take-two", 7)
        store.updateExistingShot(second.id) { it.copy(image = "asset:second.jpg", source = "在线生成") }
        assertNull(store.state.value.anchorShotId)
        store.flushDraft()
        assertTrue(requireNotNull(SceneProjectStore(root).loadDraft()).anchorManuallyCleared)

        store.setAnchorShot(second.id)
        assertFalse(store.state.value.anchorManuallyCleared)
        store.pickInspiration(Style.SUN)
        store.updateExistingShot(first.id) { it.copy(image = "asset:later.jpg") }
        assertNull(store.state.value.anchorShotId)
        assertFalse(store.state.value.anchorManuallyCleared)
    }

    @Test fun whiteModelCaptureHasGuidesAndPlaybackReturnsOrYieldsToCameraInput() = withScene { _, storyboard ->
        assertTrue(SetState().autoRenderStill)
        store.setAutoRenderStill(true)
        store.toggleAutoRenderStill()
        val scene = store.state.value
        assertFalse(scene.autoRenderStill)
        val first = Camera(V3(0f, 1.4f, 2f), 0f, 0f, 0f)
        val last = first.copy(position = V3(1f, 1.8f, 1f), yaw = 40f, roll = 10f)
        val samples = listOf(MotionSample(0, first), MotionSample(5000, last))
        val position = scene.copy(camera = first, focal = 85, aspectScope = true)
        val analysis = MotionTranslator.analyze(samples, position.focal, position.style, position.script, position.props)
        val motion = MotionClip(samples, analysis, last, file(storyboard, "guide-end.png"))
        val guide = Guide(file(storyboard, "guide-white-only.png"), 10.0)
        val still = FilmProduction.captureFrame(position, guide, 21)
        assertEquals("白模草稿 · 可出剧照", still.source)
        assertTrue(still.guide.isFile)
        assertNull(still.image)
        val shot = FilmProduction.captureFrame(position, guide, 21, motion)
        assertNull(shot.generatedReferencePath())
        assertNull(shot.motion?.endImage)
        assertEquals("白模草稿", shot.motion?.endSource)
        assertEquals("白模可查看 · 可按需补全尾帧",
            FilmProduction.captureFrame(position.copy(autoRenderStill = true), guide, 21, motion).motion?.endSource)

        store.publishExposure(shot, scene.sceneRevision)
        store.startMotionPlayback(shot)
        assertEquals(shot.id, store.state.value.activeMotionPlayback?.shotId)
        assertEquals(first, store.state.value.camera)
        assertEquals(85, store.state.value.focal)
        assertTrue(store.state.value.aspectScope)
        assertTrue(store.state.value.mrPipVisible)
        store.advanceMotionPlayback(2.5f)
        val halfway = interpolateMotionCamera(samples, 2500f)
        assertEquals(halfway, store.state.value.camera)
        assertEquals(2500f, store.state.value.activeMotionPlayback!!.elapsedMs, .001f)
        store.stopMotionPlayback()
        assertEquals(scene.camera, store.state.value.camera)
        assertEquals(scene.focal, store.state.value.focal)
        assertEquals(scene.aspectScope, store.state.value.aspectScope)
        store.startMotionPlayback(shot)
        store.advanceMotionPlayback(2.5f)
        store.move(.2f, 0f, 0f)
        val moved = halfway.translate(.2f, 0f, 0f).bounded()
        assertEquals(moved, store.state.value.camera)
        assertNull(store.state.value.activeMotionPlayback)
        store.advanceMotionPlayback(5f)
        assertEquals(moved, store.state.value.camera)
    }

    @Test fun filteredLanPackPresentsEscapedPromptsAndServesOnlyExportedMedia() {
        val root = Files.createTempDirectory("lensstage-wave8-delivery").toFile()
        val jpeg = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte(), 1)
        val jpegPath = root.resolve("take.jpg").apply { writeBytes(jpeg) }.path
        val clip = "test motion video".toByteArray()
        val action = "演员抬头 </script><em>&"
        val start = Camera()
        val end = Camera(V3(1f, 1.4f, 2f))
        val samples = listOf(MotionSample(0, start), MotionSample(3000, end))
        val motion = MotionClip(samples, MotionTranslator.analyze(samples, 35, Style.RAIN, "屋顶", emptyList()),
            end, file(root, "last.png"), jpegPath)
        val kept = Still("selected", 39, 35, Style.RAIN, "屋顶", start, "", file(root, "first.png"), 20.0,
            image = jpegPath, motion = motion, videoPath = root.resolve("take.mp4").apply { writeBytes(clip) }.path,
            starred = true, actionPrompt = action)
        val hidden = kept.copy(id = "other", number = 12, starred = false, actionPrompt = "另一镜")
        val board = listOf(hidden, kept)
        val exported = StoryboardExporter.exportScenePack(root.resolve("exports"), SetState(script = "屋顶 <夜>", board = board),
            shotsOverride = board.filter(Still::starred))
        assertEquals(listOf(39), exported.shots.map { it.number })
        val detail = exported.shotDetails.single()
        assertEquals(1, detail.sequence)
        assertTrue(detail.promptZh.contains(action))
        assertEquals(1, JSONObject(exported.manifest.readText()).getInt("shotCount"))
        ZipFile(exported.zip).use { zip ->
            assertNotNull(zip.getEntry(requireNotNull(detail.previewRelPath)))
            assertTrue(zip.entries().asSequence().none { it.name.contains("other") })
        }

        LanExportServer(exported.zip, exported.title, exported.shots, exported.manifest, "127.0.0.1",
            exported.directory, exported.shotDetails).use { server ->
            fun request(path: String, range: String? = null, verify: (HttpURLConnection) -> Unit) {
                val connection = URI(server.url + path).toURL().openConnection() as HttpURLConnection
                connection.connectTimeout = 2000
                connection.readTimeout = 2000
                range?.let { connection.setRequestProperty("Range", it) }
                try {
                    verify(connection)
                } finally {
                    connection.disconnect()
                }
            }
            request("") { page ->
                assertEquals(200, page.responseCode)
                val html = page.inputStream.bufferedReader().use { it.readText() }
                for (fragment in listOf("屋顶 &lt;夜&gt;", "#01", "35 mm", "下载完整制片包",
                    "复制中文提示词", "复制英文提示词", "navigator.clipboard.writeText",
                    "演员抬头 &lt;/script&gt;&lt;em&gt;&amp;", "/files/${detail.previewRelPath}",
                    "/files/${detail.endPreviewRelPath}", "/files/${detail.videoRelPath}",
                    "/files/${detail.motionJsonRelPath}")) {
                    assertTrue(fragment, html.contains(fragment))
                }
                val payload = html.substringAfter("<script type=\"application/json\">").substringBefore("</script>")
                assertEquals(detail.promptZh, JSONObject(payload).getString("zh"))
                assertFalse(html.contains("另一镜"))
            }
            request("files/${detail.previewRelPath}") { image ->
                assertEquals(200, image.responseCode)
                assertEquals("image/jpeg", image.contentType)
                assertArrayEquals(jpeg, image.inputStream.use { it.readBytes() })
            }
            request("files/${detail.videoRelPath}", "bytes=1-4") { video ->
                assertEquals(206, video.responseCode)
                assertEquals("video/mp4", video.contentType)
                assertArrayEquals(clip.copyOfRange(1, 5), video.inputStream.use { it.readBytes() })
            }
            for (invalid in listOf("files/%2e%2e/${exported.zip.name}", "files/%00", "files/missing.png")) {
                request(invalid) { assertTrue(it.responseCode in listOf(403, 404)) }
            }
        }
    }

    @Test fun speechLevelIsClampedAndClearedWhenListeningEnds() {
        val voice = VoiceStateMachine()
        assertEquals(1f, voice.onListeningProgress("响", 1.5f).audioLevel, 0f)
        assertEquals(0f, voice.onListeningProgress("静", -.2f).audioLevel, 0f)
        assertEquals(.47f, voice.onListeningProgress("正常", .47f).audioLevel, 0f)
        assertEquals(0f, voice.onProcessing().audioLevel, 0f)
        voice.onListeningProgress("正常", .5f)
        assertEquals(0f, voice.onFinalResult("把灯调暗").audioLevel, 0f)
        voice.onListeningProgress("正常", .5f)
        assertEquals(0f, voice.onErrorMessage("未识别").audioLevel, 0f)
        voice.onListeningProgress("正常", .5f)
        assertEquals(0f, voice.reset().audioLevel, 0f)
    }

    private fun file(dir: File, name: String): File = dir.resolve(name).apply { writeText("test guide") }

    private fun draftShot(dir: File, id: String, number: Int): Still {
        val current = store.state.value
        val shot = FilmProduction.captureFrame(current.copy(autoRenderStill = false),
            Guide(file(dir, "guide-$id.png"), 10.0), number)
        store.publishExposure(shot, current.sceneRevision)
        return shot
    }

    private fun withScene(test: (File, File) -> Unit) {
        val initial = store.state.value
        val root = Files.createTempDirectory("lensstage-wave8-scene").toFile()
        val storyboard = root.resolve("storyboard").apply { mkdir() }
        store.stage(false)
        store.newProject(root)
        store.restoreShotHistory(emptyList())
        store.pickInspiration(Style.RAIN)
        try {
            test(root, storyboard)
        } finally {
            store.newProject(root)
            store.restoreShotHistory(initial.archivedShots)
            store.setAutoRenderStill(initial.autoRenderStill)
            store.setMrPipVisible(false)
            store.setProjectsDirForTest(null)
        }
    }
}
