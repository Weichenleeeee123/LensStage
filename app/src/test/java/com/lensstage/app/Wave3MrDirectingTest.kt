package com.lensstage.app

import com.lensstage.app.domain.*
import com.lensstage.app.state.LensStageStore
import com.lensstage.app.state.SceneProjectStore
import com.lensstage.app.state.SetState
import com.lensstage.app.state.Space
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class Wave3MrDirectingTest {
    @Test fun tabletopCameraDragRoundTripsInsideTheDisplayBounds() {
        val camera = Camera(V3(-.4f, 1.2f, 1.4f), yaw = 27f, pitch = -12f)
        val tableDelta = V3(.35f, .13f, -.37f)
        assertVector(V3(.35f, .2f, -1f), mrTableDeltaToCameraDelta(tableDelta))
        val moved = moveCameraFromMrTable(camera, tableDelta)
        assertVector(mrTableCameraPosition(camera.position) + tableDelta, mrTableCameraPosition(moved.position))
        assertVector(camera.position, moveCameraFromMrTable(moved, tableDelta * -1f).position)
        assertEquals(camera.yaw, moved.yaw, 0f)
        assertEquals(camera.pitch, moved.pitch, 0f)
    }

    @Test fun tabletopCameraDragRespectsFullSizeAndDisplayBounds() {
        val upper = moveCameraFromMrTable(Camera(), V3(20f, 20f, 20f)).position
        val lower = moveCameraFromMrTable(Camera(), V3(-20f, -20f, -20f)).position
        assertEquals(V3(7.5f, 6f, 9.5f), upper)
        assertEquals(V3(-7.5f, .25f, -7.5f), lower)
        assertEquals(V3(2.25f, 1.85f, 1.60f), mrTableCameraPosition(upper))
        assertEquals(V3(-2.25f, .35f, -1.55f), mrTableCameraPosition(lower))
    }

    @Test fun miniatureCaptureRequiresAnOpenMonitorAndATableScene() {
        val table = SetState(props = openingSet, mrPipVisible = true)
        assertTrue(table.captureMrPip)
        assertFalse(table.copy(mrPipVisible = false).captureMrPip)
        assertFalse(table.copy(props = emptyList()).captureMrPip)
        assertFalse(table.copy(space = Space.STUDIO).captureMrPip)
    }

    @Test fun actionAxisUsesTwoActorsOrTheHeroAndRejectsCoincidentBlocking() {
        val first = stock(1, Asset.SPRINT, V3(1f, 0f, 2f))
        val second = stock(2, Asset.GLANCE, V3(3f, .2f, 1f))
        val hero = stock(3, Asset.TABLE, V3(-2f, 0f, 1f)).copy(buildRole = BuildRole.HERO)
        assertEquals(ActionAxis(first.position, second.position), computeActionAxis(listOf(hero, first, second)))
        assertEquals(ActionAxis(first.position, V3()), computeActionAxis(listOf(first)))
        val bounds = propBounds(hero)
        assertEquals(ActionAxis(first.position, (bounds.min + bounds.max) * .5f), computeActionAxis(listOf(first, hero)))
        assertNull(computeActionAxis(listOf(hero)))
        assertNull(computeActionAxis(listOf(first, second.copy(position = first.position.copy(y = 2f)))))
        assertNull(computeActionAxis(listOf(first.copy(position = V3(x = .3f)))))
    }

    @Test fun crossingRequiresBothCamerasOutsideThePerpendicularDeadzone() {
        val axis = ActionAxis(V3(), V3(x = 4f))
        fun camera(z: Float) = Camera(V3(2f, 1.5f, z))
        assertFalse(isCrossingActionAxis(axis, camera(1f), camera(.7f)))
        assertTrue(isCrossingActionAxis(axis, camera(1f), camera(-1f)))
        assertTrue(isCrossingActionAxis(axis, camera(-1f), camera(1f)))
        assertFalse(isCrossingActionAxis(axis, camera(.22f), camera(-1f)))
        assertFalse(isCrossingActionAxis(axis, camera(1f), camera(-.22f)))
        assertTrue(isCrossingActionAxis(axis, camera(.221f), camera(-.221f)))
        assertFalse(isCrossingActionAxis(axis, camera(1f), camera(-1f), deadzoneMeters = 1f))
        assertFalse(isCrossingActionAxis(ActionAxis(V3(), V3()), camera(1f), camera(-1f)))
        val diagonal = ActionAxis(V3(), V3(3f, 0f, 4f))
        assertTrue(isCrossingActionAxis(diagonal, Camera(V3(-.8f, 0f, .6f)), Camera(V3(.8f, 0f, -.6f))))
    }

    @Test fun actionAxisWarningPrefersTheContinuityAnchorOverTheFirstBoardShot() {
        val props = listOf(stock(1, Asset.STANDOFF, V3()), stock(2, Asset.GLANCE, V3(x = 3f)))
        val reference = Still("front", 1, 24, Style.RAIN, "", Camera(V3(z = 2f)), "", File("front.png"), 0.0)
        val anchor = reference.copy(id = "back", number = 2, camera = Camera(V3(z = -2f)))
        val state = SetState(props = props, board = listOf(reference), archivedShots = listOf(anchor), camera = anchor.camera)
        assertTrue(state.crossesActionAxis)
        assertTrue(state.copy(axisGuideVisible = false).crossesActionAxis)
        assertFalse(state.copy(anchorShotId = anchor.id).crossesActionAxis)
        assertTrue(state.copy(anchorShotId = "missing").crossesActionAxis)
        assertFalse(state.copy(board = emptyList()).crossesActionAxis)
    }

    @Test fun nameAndPoseEditsPreserveIdentityTransformAndUndoHistory() {
        val store = LensStageStore
        val actor = stock(1, Asset.STANDOFF, V3(1f, .25f, -1.5f))
            .copy(rotation = V3(4f, 36f, -7f), scale = 1.35f, buildRole = BuildRole.HERO)
        store.applyBlueprint(listOf(actor), "Wave 3 actor fixture")
        var changes = 1
        try {
            val original = store.state.value.props.single()
            store.renameActor(original.id, "  侦探 林  ")
            changes++
            val named = original.copy(actorName = "侦探 林")
            assertEquals(named, store.state.value.subject)
            store.changeActorPose(original.id, Asset.KNEEL)
            changes++
            val posed = named.copy(model = Model.Stock(Asset.KNEEL))
            assertEquals(posed, store.state.value.subject)
            assertEquals("侦探 林 · 跪望", posed.label)
            assertEquals("对峙", original.label)
            assertEquals("对峙", original.copy(actorName = " ").label)
            assertTrue(filmPrompt(listOf(posed), Camera(), 24, Style.RAIN, "").contains("Actor blocking: 侦探 林 · 跪望"))
            assertThrows(IllegalArgumentException::class.java) { store.changeActorPose(original.id, Asset.TABLE) }
            store.undo()
            changes--
            assertEquals(named, store.state.value.subject)
            store.undo()
            changes--
            assertEquals(original, store.state.value.subject)
            store.redo()
            changes++
            store.redo()
            changes++
            assertEquals(posed, store.state.value.subject)
            store.renameActor(original.id, "")
            changes++
            assertEquals(posed.copy(actorName = null), store.state.value.subject)
        } finally {
            repeat(changes) { store.undo() }
        }
    }

    @Test fun aimingRetainsTheFixtureAndClampsPitchAtItsMechanicalLimits() {
        val store = LensStageStore
        val fixture = stock(1, Asset.AMBER, V3(3f, 3.7f, 4f)).copy(rotation = V3(-3f, -15f, 7f))
        store.applyBlueprint(listOf(fixture), "Wave 3 lamp fixture")
        var changes = 1
        try {
            val original = store.state.value.props.single()
            val target = V3(.2f, 1.3f, -.4f)
            store.aimLightAt(original.id, target)
            changes++
            val aimed = store.state.value.subject!!
            val expected = Camera.aimed(original.position, target)
            assertEquals(original.copy(rotation = V3(expected.pitch, expected.yaw, 7f)), aimed)
            store.aimLightAt(original.id, original.position)
            assertEquals(aimed, store.state.value.subject)
            store.aimLightAt(original.id, original.position + V3(y = -2f))
            changes++
            assertEquals(-80f, store.state.value.subject!!.rotation.x, 0f)
            store.aimLightAt(original.id, original.position + V3(y = 2f))
            changes++
            assertEquals(0f, store.state.value.subject!!.rotation.x, 0f)
            store.undo()
            changes--
            assertEquals(-80f, store.state.value.subject!!.rotation.x, 0f)
            store.undo()
            changes--
            assertEquals(aimed, store.state.value.subject)
        } finally {
            repeat(changes) { store.undo() }
        }
    }

    @Test fun lightingPresetsReplaceFixturesInOneUndoableEditAndAimAtTheCast() {
        val store = LensStageStore
        val cast = listOf(stock(1, Asset.STANDOFF, V3(-1f, 0f, -1f)), stock(2, Asset.STANDOFF, V3(1f, 0f, -1f)))
        store.applyBlueprint(cast + stock(3, Asset.SOFT, V3(0f, 2f, 3f)), "Wave 3 rig fixture")
        var changes = 1
        try {
            val original = store.state.value.props
            val actors = original.take(2)
            val target = V3(0f, .9f, -1f)
            assertVector(V3(-1f, .9f, -1f), primaryActorLightTarget(actors)!!)
            assertVector(target, lightingSubjectCenter(actors))
            for (preset in LightingPreset.entries) {
                store.applyLightingPreset(preset)
                changes++
                val updated = store.state.value.props
                assertEquals(actors, updated.filter { it.lamp == null })
                val rig = updated.filter { it.lamp != null }
                assertEquals(3, rig.size)
                assertEquals(updated.size, updated.map { it.id }.toSet().size)
                assertTrue(rig.none { it.id == original.last().id })
                for (fixture in rig) {
                    val aim = Camera.aimed(fixture.position, target)
                    assertEquals(aim.pitch, fixture.rotation.x, .0001f)
                    assertEquals(aim.yaw, fixture.rotation.y, .0001f)
                    assertTrue(fixture.position.y in 1.8f..6f)
                    assertTrue(insideStageDeck(fixture))
                }
                when (preset) {
                    LightingPreset.THREE_POINT -> {
                        assertEquals(listOf(3200, 5200, 7600), rig.map { it.lamp!!.kelvin })
                        assertTrue(rig[0].position.x < target.x && rig[0].position.z > target.z)
                        assertTrue(rig[1].position.x > target.x && rig[1].position.z > target.z)
                        assertTrue(rig[2].position.z < target.z && rig[2].position.y > rig[0].position.y)
                    }
                    LightingPreset.NOIR -> {
                        assertEquals(listOf(LampBeam.HARD, LampBeam.HARD, LampBeam.SOFT), rig.map { it.lamp!!.beam })
                        assertTrue(rig[2].lamp!!.intensity * 10 < rig[0].lamp!!.intensity)
                    }
                    LightingPreset.BACKLIT -> {
                        assertTrue(rig.take(2).all { it.position.z < target.z })
                        assertTrue(rig[0].position.x < target.x && rig[1].position.x > target.x)
                        assertTrue(rig[2].position.z > target.z && rig[2].lamp!!.beam == LampBeam.SOFT)
                    }
                }
                store.undo()
                changes--
                assertEquals(original, store.state.value.props)
                store.redo()
                changes++
                assertEquals(updated, store.state.value.props)
                store.undo()
                changes--
            }
        } finally {
            repeat(changes) { store.undo() }
        }
    }

    @Test fun actorNameAndBeamSurviveProjectRoundTripWithLegacyDefaults() {
        val directory = Files.createTempDirectory("lensstage-wave3").toFile()
        val projects = SceneProjectStore(directory)
        val actor = stock(1, Asset.SEATED, V3()).copy(actorName = "路人")
        val hero = stock(2, Asset.TABLE, V3(2f, 0f, -1f)).copy(buildRole = BuildRole.HERO)
        val target = propBounds(hero).center
        assertEquals(target, lightingSubjectCenter(listOf(hero)))
        val fixture = LightingPreset.NOIR.rig(3, target).first()
        val props = listOf(actor, hero, fixture)
        val info = projects.save(SetState(props = props), "Wave 3 persistence")
        assertEquals(props, projects.load(info.projectId)!!.props)

        val file = File(directory, "projects/${info.projectId}.json")
        val legacy = JSONObject(file.readText())
        val legacyProps = legacy.getJSONArray("props")
        legacyProps.getJSONObject(0).remove("actorName")
        legacyProps.getJSONObject(2).getJSONObject("lamp").remove("beam")
        file.writeText(legacy.toString())
        val loaded = projects.load(info.projectId)!!.props
        assertNull(loaded.first().actorName)
        assertEquals(Asset.SEATED.label, loaded.first().label)
        assertEquals(fixture.lamp!!.copy(beam = LampBeam.STANDARD), loaded.last().lamp)
    }

    private fun assertVector(expected: V3, actual: V3) {
        assertEquals(expected.x, actual.x, .0001f)
        assertEquals(expected.y, actual.y, .0001f)
        assertEquals(expected.z, actual.z, .0001f)
    }
}
