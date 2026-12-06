package com.lensstage.app

import com.lensstage.app.domain.*
import com.lensstage.app.state.SetState
import com.lensstage.app.state.Space
import org.junit.Assert.*
import org.junit.Test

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

    private fun assertVector(expected: V3, actual: V3) {
        assertEquals(expected.x, actual.x, .0001f)
        assertEquals(expected.y, actual.y, .0001f)
        assertEquals(expected.z, actual.z, .0001f)
    }
}
