package com.lensstage.app

import com.lensstage.app.domain.*
import com.lensstage.app.render.opticalPitchRoll
import com.lensstage.app.state.FilmProduction
import com.lensstage.app.state.LensStageStore
import com.lensstage.app.state.StoryboardExporter
import com.pico.spatial.core.math.Vector3
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

class Wave4VrOpticsTest {
    @Test fun thirtyFiveMillimetersUsesCinemaSensorAndStore() {
        assertEquals(32.2684f, verticalFov(35), .01f)
        assertTrue(verticalFov(24) > verticalFov(35))
        assertTrue(verticalFov(35) > verticalFov(50))
        val store = LensStageStore
        val previous = store.state.value.focal
        try {
            store.lens(35)
            assertEquals(35, store.state.value.focal)
        } finally {
            store.lens(previous)
        }
    }

    @Test fun cameraRollClampsAndIsIncludedInStillsAndMotionPrompts() {
        assertEquals(30f, Camera(roll = 72f).bounded().roll, 0f)
        assertEquals(-30f, Camera(roll = -72f).bounded().roll, 0f)
        val camera = Camera(roll = -15f)
        assertTrue(filmPrompt(emptyList(), camera, 35, Style.RAIN, "").contains("Dutch tilt -15°."))
        assertFalse(filmPrompt(emptyList(), camera.copy(roll = 2f), 35, Style.RAIN, "").contains("Dutch tilt"))
        val motion = MotionTranslator.analyze(
            listOf(MotionSample(0, camera), MotionSample(3000, camera.copy(roll = 15f))),
            35, Style.RAIN, "", emptyList()
        )
        assertEquals(MotionType.DUTCH_TILT_LEFT, motion.primary)
        assertEquals(30f, motion.deltaRollDegrees, 0f)
        assertTrue(motion.promptEn.contains("Dutch tilt from -15° to 15°"))
        val right = MotionTranslator.analyze(
            listOf(MotionSample(0, Camera()), MotionSample(3000, Camera(roll = -4f))), 35, Style.RAIN, "", emptyList()
        )
        assertEquals(MotionType.DUTCH_TILT_RIGHT, right.primary)
    }

    @Test fun rolledObserverPreservesForwardVectorAndMatchesGuideRotationOrder() {
        val pitch = 27f
        val roll = 15f
        val observer = opticalPitchRoll(pitch, roll)
        val forward = observer.rotateVector(Vector3(0f, 0f, -1f))
        val up = observer.rotateVector(Vector3(0f, 1f, 0f))
        assertEquals(0f, forward.x, .0001f)
        assertEquals(sin(radians(pitch)), forward.y, .0001f)
        assertEquals(-cos(radians(pitch)), forward.z, .0001f)
        assertEquals(-sin(radians(roll)), up.x, .0001f)
        assertEquals(cos(radians(pitch)) * cos(radians(roll)), up.y, .0001f)
        assertEquals(sin(radians(pitch)) * cos(radians(roll)), up.z, .0001f)
        val anchor = TableAnchor.calibrated(.03f)
        fun entrance(camera: Camera) = stageTransitionFrame(1f, anchor, StageOrigin.at(camera), studioDeck)
        val camera = Camera()
        assertEquals(entrance(camera), entrance(camera.copy(position = camera.position.copy(y = .6f), pitch = pitch, roll = roll)))
    }

    @Test fun rollRoundTripsAndLegacyMotionMetadataDefaultsToLevel() {
        val dir = Files.createTempDirectory("lensstage-wave4-optics").toFile()
        val start = Camera(roll = -15f)
        val end = start.copy(roll = 12f)
        val samples = listOf(MotionSample(0, start), MotionSample(5000, end))
        val analysis = MotionTranslator.analyze(samples, 35, Style.RAIN, "", emptyList(), aspectScope = true)
        val guide = dir.resolve("guide.png").apply { writeText("test guide") }
        val endGuide = dir.resolve("end.png").apply { writeText("test end") }
        val frame = Still("scope", 1, 35, Style.RAIN, "", start, "", guide, 2.0,
            motion = MotionClip(samples, analysis, end, endGuide), aspectScope = true)
        FilmProduction.save(frame)
        assertEquals(frame.copy(source = "生成中断 · 白模可查看"), FilmProduction.readShots(dir).single())
        val export = JSONObject(StoryboardExporter.buildMotionJson(frame, emptyList(), "wave4", "2026-12-06"))
        assertEquals(-15.0, export.getJSONObject("startCamera").getDouble("roll"), 0.0)
        assertEquals(12.0, export.getJSONObject("endCamera").getDouble("roll"), 0.0)
        assertEquals(12.0, export.getJSONArray("trajectory").getJSONObject(1).getDouble("roll"), 0.0)
        assertEquals(27.0, export.getJSONObject("kinematics").getDouble("deltaRollDegrees"), 0.0)

        val metadata = dir.resolve("scope.json")
        val legacy = JSONObject(metadata.readText())
        legacy.remove("roll")
        val motion = legacy.getJSONObject("motion")
        motion.remove("endRoll")
        motion.getJSONObject("analysis").remove("deltaRollDegrees")
        val trajectory = motion.getJSONArray("samples")
        repeat(trajectory.length()) { trajectory.getJSONObject(it).remove("roll") }
        metadata.writeText(legacy.toString())
        val old = FilmProduction.readShots(dir).single()
        val oldMotion = checkNotNull(old.motion)
        assertEquals(0f, old.camera.roll, 0f)
        assertEquals(0f, oldMotion.endCamera.roll, 0f)
        assertEquals(0f, oldMotion.analysis.deltaRollDegrees, 0f)
        assertTrue(oldMotion.samples.all { it.camera.roll == 0f })
    }

    @Test fun scopeMatteUsesSeventyFourWholeRowsOnEachSide() {
        val expected = scopeBarHeight(1024f, 576f, 2.39f)
        val rows = scopeBarPixels(1024, 576)
        assertEquals(74, rows)
        assertEquals(expected.roundToInt(), rows)
        assertEquals(2.39f, 1024f / (576 - 2 * rows), .003f)
        assertEquals(0, scopeBarPixels(1024, 428))
    }
}
