package com.lensstage.app

import com.lensstage.app.ai.OfflineFilmSets
import com.lensstage.app.domain.*
import com.lensstage.app.render.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs
import kotlin.math.roundToInt

class PoseMapRasterizerTest {
    private fun blankBuffer(depthMeters: Float = CAMERA_FAR): ByteArray {
        val (hi, lo) = encodeLinearDepthBytes(depthMeters)
        val buf = ByteArray(POSE_WIDTH * POSE_HEIGHT * 4)
        for (i in buf.indices step 4) {
            buf[i] = 0
            buf[i + 1] = hi.toByte()
            buf[i + 2] = lo.toByte()
            buf[i + 3] = 0xFF.toByte()
        }
        return buf
    }

    private fun paintRect(buf: ByteArray, x0: Int, y0: Int, x1: Int, y1: Int, actorId: Int, depthMeters: Float) {
        val (hi, lo) = encodeLinearDepthBytes(depthMeters)
        for (y in y0.coerceIn(0, POSE_HEIGHT - 1)..y1.coerceIn(0, POSE_HEIGHT - 1)) {
            for (x in x0.coerceIn(0, POSE_WIDTH - 1)..x1.coerceIn(0, POSE_WIDTH - 1)) {
                val off = (y * POSE_WIDTH + x) * 4
                buf[off] = actorId.toByte()
                buf[off + 1] = hi.toByte()
                buf[off + 2] = lo.toByte()
            }
        }
    }

    @Test fun linearDepthEncodingMaintainsSubTwoMillimeterPrecision() {
        for (sample in listOf(CAMERA_NEAR, 0.5f, 2.345f, 8.75f, 24.123f, 60f, CAMERA_FAR)) {
            val (g, b) = encodeLinearDepthBytes(sample)
            val decoded = decodeLinearDepth(g, b)
            assertTrue("depth=$sample decoded=$decoded", abs(sample - decoded) < 0.002f)
        }
    }

    @Test fun rasterizerMeasuresBoundsClipsForegroundOcclusionsAndKeepsSelfBodyVisible() {
        val props = listOf(stock(1, Asset.STANDOFF, V3(0f, 0f, -2f)))
        val cam = Camera(V3(0f, 1.43f, 4.2f))
        val skel = actorSkeletons(props, cam, 24).single()
        val head = skel.joints[0]
        val pelvis = skel.joints[2]
        val ankle0 = skel.joints[8]
        val ankle1 = skel.joints[14]

        val buf = blankBuffer(CAMERA_FAR)
        // Paint actor silhouette from head to ankles at actor depth (~6.2m)
        val ax0 = (skel.joints.minOf { it.x } - 10).roundToInt()
        val ax1 = (skel.joints.maxOf { it.x } + 10).roundToInt()
        val ay0 = (head.y - 10).roundToInt()
        val ay1 = (maxOf(ankle0.y, ankle1.y) + 5).roundToInt()
        paintRect(buf, ax0, ay0, ax1, ay1, actorId = 1, depthMeters = 6.2f)

        // Foreground lamp (actorId = 0) at 2.0m occludes pelvis and legs, leaving head & neck visible
        val py0 = (pelvis.y - 12).roundToInt()
        paintRect(buf, ax0 - 15, py0, ax1 + 15, ay1 + 15, actorId = 0, depthMeters = 2.0f)

        val result = rasterizePoseMap(props, cam, 24, aspectScope = false, idDepthRgba = buf)
        val pixels = checkNotNull(result.argbPixels)
        assertEquals(POSE_WIDTH * POSE_HEIGHT, pixels.size)
        assertEquals(1, result.blocking.actors.size)
        assertTrue(result.blocking.actors[0].occludedTorso)

        // Head must be white; occluded pelvis pixel must stay opaque black
        val headPx = head.x.roundToInt()
        val headPy = head.y.roundToInt()
        assertEquals(0xFFFFFFFF.toInt(), pixels[headPy * POSE_WIDTH + headPx])

        val pelvisPx = pelvis.x.roundToInt()
        val pelvisPy = pelvis.y.roundToInt()
        assertEquals(0xFF000000.toInt(), pixels[pelvisPy * POSE_WIDTH + pelvisPx])

        // Self-body pixel (actorId == 1 even with slightly closer self-depth) keeps wrist/joint visible
        val neck = skel.joints[1]
        paintRect(buf, neck.x.roundToInt() - 4, neck.y.roundToInt() - 4, neck.x.roundToInt() + 4, neck.y.roundToInt() + 4, actorId = 1, depthMeters = 5.0f)
        val selfResult = rasterizePoseMap(props, cam, 24, aspectScope = false, idDepthRgba = buf)
        assertTrue(selfResult.blocking.skeletons.single().joints[1].visible)
    }

    @Test fun fullyOccludedActorsAndScopeLetterboxFallBackCleanly() {
        val sun = OfflineFilmSets.build(Style.SUN)
        val cam = checkNotNull(sun.camera).camera
        // Empty ID buffer -> < MIN_VISIBLE_PIXELS for every actor -> Group C fallback (null pose pixels)
        val emptyResult = rasterizePoseMap(sun.props, cam, 24, aspectScope = false, idDepthRgba = blankBuffer(1.0f))
        assertNull(emptyResult.argbPixels)
        assertTrue(emptyResult.blocking.actors.isEmpty())

        // Scope matte bars keep pose pixels strictly black inside top/bottom letterbox strips
        val buf = blankBuffer(CAMERA_FAR)
        paintRect(buf, 0, 0, POSE_WIDTH - 1, POSE_HEIGHT - 1, actorId = 1, depthMeters = 6.2f)
        val scoped = rasterizePoseMap(
            listOf(stock(1, Asset.STANDOFF, V3(0f, 0f, -2f))),
            Camera(V3(0f, 1.43f, 4.2f)), 24, aspectScope = true, idDepthRgba = buf,
        )
        val pixels = checkNotNull(scoped.argbPixels)
        val matte = scopeBarPixels(POSE_WIDTH, POSE_HEIGHT)
        for (y in 0 until matte) {
            for (x in 0 until POSE_WIDTH) {
                assertEquals(0xFF000000.toInt(), pixels[y * POSE_WIDTH + x])
                assertEquals(0xFF000000.toInt(), pixels[(POSE_HEIGHT - 1 - y) * POSE_WIDTH + x])
            }
        }
    }
}
