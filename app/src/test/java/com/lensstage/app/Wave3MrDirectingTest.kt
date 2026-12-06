package com.lensstage.app

import com.lensstage.app.domain.*
import com.lensstage.app.state.SetState
import com.lensstage.app.state.Space
import org.junit.Assert.*
import org.junit.Test
import java.io.File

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

    private fun assertVector(expected: V3, actual: V3) {
        assertEquals(expected.x, actual.x, .0001f)
        assertEquals(expected.y, actual.y, .0001f)
        assertEquals(expected.z, actual.z, .0001f)
    }
}
