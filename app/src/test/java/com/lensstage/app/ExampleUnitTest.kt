package com.lensstage.app

import com.lensstage.app.domain.*
import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Test

class FilmSetMathTest {
    @Test fun forwardAndTruckFollowCameraYaw() {
        val camera = Camera(V3(), yaw = 90f)
        val result = camera.translate(right = 1f, up = .5f, forward = 2f)
        assertEquals(-2f, result.position.x, .0001f)
        assertEquals(.5f, result.position.y, .0001f)
        assertEquals(-1f, result.position.z, .0001f)
    }

    @Test fun presetBeginsAtCurrentCameraAndClampsAtEnd() {
        val start = Camera(V3(.7f, 1.6f, 3.1f), -12f, 7f)
        for (shot in Shot.entries) {
            assertEquals(start, shotPose(shot, start, 0f))
            assertEquals(shotPose(shot, start, 1f), shotPose(shot, start, 1.2f))
        }
    }

    @Test fun orbitPreservesDistanceHeightAndRelativeHeading() {
        val start = Camera(V3(0f, 1.47f, 4f), yaw = -5f)
        val end = shotPose(Shot.ORBIT, start, 1f)
        assertEquals(4f, hypot(end.position.x,end.position.z), .0001f)
        assertEquals(start.position.y, end.position.y, 0f)
        assertEquals(27f, end.yaw, 0f)
    }
}
