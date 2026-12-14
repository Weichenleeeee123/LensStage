package com.lensstage.app

import com.lensstage.app.ai.OfflineFilmSets
import com.lensstage.app.domain.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class ActorBlockingTest {
    @Test fun sunProjectionMatchesReferenceCsvJointsAndArmDirection() {
        val sun = OfflineFilmSets.build(Style.SUN)
        val camera = checkNotNull(sun.camera).camera
        val skeletons = actorSkeletons(sun.props, camera, 24)
        assertEquals(3, skeletons.size)

        // Compare against D:\pico-dev\LensStage-1214\depth-pose-1797235160629\maps\sun-points.csv
        val courier = skeletons[0]
        assertEquals("head", courier.joints[0].name)
        assertEquals(517.36206f, courier.joints[0].x, 0.25f)
        assertEquals(243.47491f, courier.joints[0].y, 0.25f)
        assertEquals(6.239673f, courier.joints[0].depthMeters, 0.01f)
        // Raised wrist1
        assertEquals(474.42328f, courier.joints[12].x, 0.25f)
        assertEquals(211.173f, courier.joints[12].y, 0.25f)

        val upper = skeletons[1]
        assertEquals(456.31577f, upper.joints[0].x, 0.25f)
        assertEquals(163.79636f, upper.joints[0].y, 0.25f)

        val seated = skeletons[2]
        assertEquals(872.0078f, seated.joints[0].x, 0.25f)
        assertEquals(334.4828f, seated.joints[0].y, 0.25f)

        val report = analyzeBlocking(sun.props, camera, 24)
        assertEquals(3, report.actors.size)
        assertEquals(listOf("A", "B", "C"), report.actors.map { it.slot })

        val a = report.actors[0]
        assertTrue("SUN armDirection was: ${a.armDirection}", a.armDirection?.contains("UP toward screen LEFT") == true)
        assertTrue("minX=${a.bounds.minX}", abs(a.bounds.minX - 45.8f) < 2.5f)
        assertTrue("maxX=${a.bounds.maxX}", abs(a.bounds.maxX - 57.3f) < 2.5f)
        assertTrue("minY=${a.bounds.minY}", abs(a.bounds.minY - 35.4f) < 2.5f)
        assertTrue("maxY=${a.bounds.maxY}", abs(a.bounds.maxY - 73.6f) < 2.5f)
    }

    @Test fun rainAndNeonPresetsHaveThreeActorsAndExactArmDirection() {
        val rain = OfflineFilmSets.build(Style.RAIN)
        val rainReport = analyzeBlocking(rain.props, checkNotNull(rain.camera).camera, 24)
        assertEquals(3, rainReport.actors.size)
        assertEquals(Asset.KNEEL, rainReport.actors[2].asset)
        assertEquals("left", rainReport.actors[2].side)
        assertEquals("background", rainReport.actors[2].plane)

        val neon = OfflineFilmSets.build(Style.NEON)
        val neonReport = analyzeBlocking(neon.props, checkNotNull(neon.camera).camera, 24)
        assertEquals(3, neonReport.actors.size)
        val a = neonReport.actors[0]
        assertTrue("NEON armDirection was: ${a.armDirection}", a.armDirection?.contains("UP toward screen RIGHT") == true)
    }

    @Test fun backToBackExpandsToTwoSkeletonsAndTwoActorSlots() {
        val props = listOf(stock(1, Asset.BACK_TO_BACK, V3(0f, 0f, -2f)))
        val report = analyzeBlocking(props, Camera(V3(0f, 1.43f, 4.2f)), 24)
        assertEquals(2, report.skeletons.size)
        assertEquals(2, report.actors.size)
        assertEquals(listOf("A", "B"), report.actors.map { it.slot })
        assertEquals(listOf(0, 1), report.skeletons.map { it.figureIndex })
        assertTrue(report.actors[0].bounds.minX < report.actors[1].bounds.minX)
    }

    @Test fun filtersOutBehindCameraOffFrameTooCloseOccludedAndClampsScope() {
        val props = listOf(
            stock(1, Asset.REACH, V3(0.2f, 0f, -3f)).copy(actorName = "InFrame"),
            stock(2, Asset.STANDOFF, V3(0f, 0f, 6f)).copy(actorName = "BehindCamera"),
            stock(3, Asset.STANDOFF, V3(2f, 0f, -3f)).copy(actorName = "Outside85mm"),
            stock(4, Asset.STANDOFF, V3(0f, 0f, -0.05f)).copy(actorName = "TooClose"),
        )
        val cam = Camera(V3(0f, 1.43f, 0f))
        val narrow = analyzeBlocking(props, cam, 85)
        assertEquals(1, narrow.actors.size)
        assertEquals("InFrame · 伸探", narrow.actors[0].label)

        // Scope letterbox clamps Y bounds within active band
        val scoped = analyzeBlocking(listOf(props[0]), cam, 24, aspectScope = true)
        assertEquals(1, scoped.actors.size)
        val matte = scopeBarPixels(1024, 576)
        val minAllowed = matte.toFloat() / 576f * 100f
        val maxAllowed = (576 - matte).toFloat() / 576f * 100f
        assertTrue(scoped.actors[0].bounds.minY >= minAllowed - 0.01f)
        assertTrue(scoped.actors[0].bounds.maxY <= maxAllowed + 0.01f)

        // GPU occlusion: 0 visible pixels excludes actor; occluded pelvis & knees sets occludedTorso
        val zeroPixels = analyzeBlocking(listOf(props[0]), cam, 24, visiblePixels = mapOf(1 to 0))
        assertTrue(zeroPixels.actors.isEmpty())

        val partialVis = BooleanArray(SKELETON_JOINT_NAMES.size) { idx -> idx == 0 || idx == 1 }
        val torsoBlocked = analyzeBlocking(
            listOf(props[0]), cam, 24,
            jointVisibility = mapOf((1 to 0) to partialVis),
            visiblePixels = mapOf(1 to 200),
        )
        assertEquals(1, torsoBlocked.actors.size)
        assertTrue(torsoBlocked.actors[0].occludedTorso)
        assertTrue(torsoBlocked.actors[0].poseDescription.contains("foreground occlusion"))
    }

    @Test fun closeUpBehindNearPlaneJointsDoNotDropActorAndPresetsHaveFullMetadata() {
        // SPRINT has wrist0 forward (+0.61m). Placing actor at z=-0.55m puts wrist0 behind CAMERA_NEAR while chest/shoulders stay in frame.
        val sprintProp = listOf(stock(1, Asset.SPRINT, V3(0f, 0f, -0.55f)).copy(actorName = "Runner"))
        val closeCam = Camera(V3(0f, 1.20f, 0f))
        val skeletons = actorSkeletons(sprintProp, closeCam, 24)
        assertEquals(1, skeletons.size)
        val skel = skeletons.single()
        assertFalse(skel.joints[6].visible)
        assertTrue(skel.joints[6].depthMeters <= 0f)
        assertTrue(skel.joints[0].depthMeters > 0.1f)
        assertTrue(skel.joints[2].depthMeters > 0.1f)

        val closeReport = analyzeBlocking(sprintProp, closeCam, 24)
        assertEquals(1, closeReport.actors.size)
        val closeActor = closeReport.actors.single()
        assertFalse(closeActor.occludedTorso)
        assertTrue(closeActor.bounds.minX < closeActor.bounds.maxX)
        assertTrue(closeActor.bounds.minY < closeActor.bounds.maxY)

        // Frame-cropped lower body (pelvis below frame edge) must not trigger foreground occludedTorso
        val cropProps = listOf(stock(1, Asset.STANDOFF, V3(0f, 0f, -1.2f)))
        val cropCam = Camera(V3(0f, 1.55f, 0f))
        val cropVis = BooleanArray(SKELETON_JOINT_NAMES.size) { idx -> idx == 0 || idx == 1 }
        val cropReport = analyzeBlocking(
            cropProps, cropCam, 85,
            jointVisibility = mapOf((1 to 0) to cropVis),
            visiblePixels = mapOf(1 to 500),
        )
        assertEquals(1, cropReport.actors.size)
        assertFalse(cropReport.actors.single().occludedTorso)

        // Preset blocking metadata: appearances, feetVisible, distantSmall
        val sun = OfflineFilmSets.build(Style.SUN)
        val sunReport = analyzeBlocking(sun.props, checkNotNull(sun.camera).camera, 24)
        assertTrue(sunReport.actors.all { !it.actorAppearance.isNullOrBlank() })
        assertTrue(sunReport.actors[0].feetVisible)
        assertTrue(sunReport.actors[1].feetVisible)
        assertFalse(sunReport.actors[2].feetVisible)

        val rain = OfflineFilmSets.build(Style.RAIN)
        val rainReport = analyzeBlocking(rain.props, checkNotNull(rain.camera).camera, 24)
        assertTrue(rainReport.actors.all { !it.actorAppearance.isNullOrBlank() })
        assertTrue(rainReport.actors[0].feetVisible)
        assertTrue(rainReport.actors[1].feetVisible)
        assertFalse(rainReport.actors[2].feetVisible)
        assertTrue(rainReport.actors[2].distantSmall)

        val neon = OfflineFilmSets.build(Style.NEON)
        val neonReport = analyzeBlocking(neon.props, checkNotNull(neon.camera).camera, 24)
        assertTrue(neonReport.actors.all { !it.actorAppearance.isNullOrBlank() })
        assertTrue(neonReport.actors.all { it.feetVisible })
        assertTrue(neonReport.actors[2].distantSmall)
    }
}
