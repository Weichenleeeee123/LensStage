package com.lensstage.app

import com.lensstage.app.domain.*
import com.lensstage.app.state.LensStageStore
import com.lensstage.app.state.ProxyCredentialStore
import com.lensstage.app.state.SceneProjectStore
import com.lensstage.app.state.SetState
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class Wave1FoundationTest {
    @Test fun sceneCommandNeverRebuildsInTweakModeWithoutConfirmation() {
        val descriptive = SceneEdit.intent("一座蓝色宫殿立在山岗上", openingSet, 2)
        assertEquals(SceneIntent.Rebuild, descriptive)
        assertNull(resolveSceneCommand(descriptive, allowReplacement = false))
        assertEquals(SceneIntent.Rebuild, resolveSceneCommand(descriptive, allowReplacement = true))
        val localPatch = SceneEdit.intent("把灯调暗一点", openingSet, 2)
        assertTrue(localPatch is SceneIntent.Patch)
        assertEquals(localPatch, resolveSceneCommand(localPatch, allowReplacement = false))
        assertEquals(SceneIntent.AskOnline, resolveSceneCommand(SceneIntent.AskOnline, allowReplacement = false))
    }

    @Test fun historyRetainsOnlyTwentyDiscreteChangesAndInvalidatesRedoOnEdit() {
        val store = LensStageStore
        val initial = store.state.value
        try {
            store.setCustomStylePrompt("Before history limit")
            for (index in 1..23) store.setCustomStylePrompt("Direction $index")
            repeat(20) { store.undo() }
            assertFalse(store.state.value.canUndo)
            assertTrue(store.state.value.canRedo)
            assertEquals("Direction 3", store.state.value.customStylePrompt)
            store.undo()
            assertEquals("Direction 3", store.state.value.customStylePrompt)
            repeat(20) { store.redo() }
            assertEquals("Direction 23", store.state.value.customStylePrompt)
            assertFalse(store.state.value.canRedo)
            store.undo()
            store.setCustomStylePrompt("Different direction")
            assertFalse(store.state.value.canRedo)
        } finally {
            store.setCustomStylePrompt(initial.customStylePrompt)
        }
    }

    @Test fun gestureMakesOneUndoStepAndClearRestoresCastStyleAnchorAndStage() {
        val store = LensStageStore
        val initial = store.state.value
        try {
            assertNull(SetState().castImagePath)
            assertEquals("", SetState().customStylePrompt)
            assertNull(SetState().anchorShotId)
            store.clearSet()
            store.add(Asset.REACH)
            store.setCustomStylePrompt("Soft watercolor")
            store.setCastImage("/files/cast/reference.jpg")
            store.setAnchorShot("approved")
            val before = store.state.value
            val id = requireNotNull(before.subject).id
            val gesture = store.beginGestureUndo()
            val simultaneous = store.beginGestureUndo()
            repeat(60) { index -> store.edit(id, gesture) { it.copy(rotation = V3(y = index + 1f)) } }
            store.edit(id, simultaneous) { it.copy(scale = 1.5f) }
            store.commitGestureUndo(simultaneous)
            store.commitGestureUndo(gesture)
            store.undo()
            assertEquals(before.props, store.state.value.props)
            store.redo()
            assertEquals(60f, requireNotNull(store.state.value.subject).rotation.y, 0f)
            store.clearSet()
            assertTrue(store.state.value.props.isEmpty())
            store.undo()
            assertEquals(60f, requireNotNull(store.state.value.subject).rotation.y, 0f)
            assertEquals(before.castImagePath, store.state.value.castImagePath)
            assertEquals(before.customStylePrompt, store.state.value.customStylePrompt)
            assertEquals(before.anchorShotId, store.state.value.anchorShotId)
            store.edit(id, gesture) { it.copy(rotation = V3()) }
            assertEquals(60f, requireNotNull(store.state.value.subject).rotation.y, 0f)
        } finally {
            store.applyBlueprint(initial.props, initial.script, initial.style, CameraSetup(initial.camera, initial.focal))
            store.setCastImage(initial.castImagePath)
            store.setCustomStylePrompt(initial.customStylePrompt)
            store.setAnchorShot(initial.anchorShotId)
            store.setAspectScope(initial.aspectScope)
        }
    }

    @Test fun projectRoundTripsEveryModelAndMovesTrashOutOfTheProjectList() {
        val dir = Files.createTempDirectory("lensstage-project-test").toFile()
        val projects = SceneProjectStore(dir)
        val blueprint = Model.Blueprint("Painted arch", Primitive(Solid.GROUP, children = listOf(
            Primitive(Solid.CYLINDER, position = V3(1f, 0f, 2f), size = V3(1f, 2f, 3f), shade = .6f,
                color = V3(.3f, .4f, .2f), emissive = .2f)
        )))
        val mesh = CodeCadEngine.compileToModel("Step", "grounded { box(2,.4,2) }").first
        val scene = SetState(
            style = Style.SUN, script = "Act two", customStylePrompt = "Watercolor", castImagePath = "/cast/a.jpg", builtInCastStyle = Style.NEON,
            anchorShotId = "approved", camera = Camera(V3(2f, 3f, 4f), -22f, 12f), selected = 2,
            focal = 85, aspectScope = true, fullSet = false,
            props = listOf(stock(1, Asset.CYAN, V3(0f, 3f, 2f)).copy(lamp = Lamp(Gel.COOL, 2300f, 6400)),
                Prop(2, blueprint, V3(1f, 2f, 3f), V3(4f, 5f, 6f), .7f, buildRole = BuildRole.HERO),
                Prop(3, mesh, V3(), buildRole = BuildRole.SHELL)),
        )
        val info = projects.save(scene, " Evening scene ")
        assertEquals("Evening scene", info.name)
        assertEquals(listOf(info), projects.list())
        val loaded = requireNotNull(SceneProjectStore(dir).load(info.projectId))
        assertEquals(scene.copy(currentProjectId = info.projectId), loaded)
        assertEquals(mesh.parts, (loaded.props[2].model as Model.CodeMesh).parts)
        assertEquals(info.projectId, projects.save(loaded.copy(script = "Updated"), "New name").projectId)
        assertEquals("Updated", projects.load(info.projectId)?.script)
        projects.trash(info.projectId)
        assertNull(projects.load(info.projectId))
        assertTrue(projects.list().isEmpty())
        assertTrue(File(dir, "projects/${info.projectId}.json").isFile)
    }

    @Test fun missingAndroidKeystoreDoesNotReturnPlaintextOrCrashJvm() {
        assertNull(ProxyCredentialStore.sealSecret("ark-key", "ark-key:test", "example-secret"))
        assertNull(ProxyCredentialStore.openSecret("ark-key", "ark-key:test", "invalid ciphertext"))
    }
}
