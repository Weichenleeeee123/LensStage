package com.lensstage.app

import com.lensstage.app.domain.*
import com.lensstage.app.state.StoryboardExporter
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class StoryboardExportTest {
    @Test fun motionExportJsonAndPromptContainTrajectoryKinematicsAndLights() {
        val samples = (0..30).map { i ->
            val t = i / 30f
            MotionSample(i * 100L, shotPose(Shot.CRANE, Camera(), t))
        }
        val analysis = MotionTranslator.analyze(samples, 50, Style.RAIN, "雨夜巷口", openingSet)
        val clip = MotionClip(
            samples = samples,
            analysis = analysis,
            endCamera = samples.last().camera,
            endGuide = File("end_guide.png"),
            endImage = "end_still.jpg",
            endSource = "离线示例"
        )
        val still = Still(
            id = "abc123",
            number = 4,
            focal = 50,
            style = Style.RAIN,
            script = "雨夜巷口",
            camera = Camera(),
            prompt = "16:9 movie still",
            guide = File("guide.png"),
            millis = 42.5,
            image = "still.jpg",
            source = "离线示例",
            motion = clip
        )

        val jsonText = StoryboardExporter.buildMotionJson(
            still, openingSet, "shot04_abc123_test", "2026-12-03T12:00:00Z"
        )
        val doc = JSONObject(jsonText)
        assertEquals("shot04_abc123_test", doc.getString("packId"))
        assertEquals(4, doc.getInt("shotNumber"))
        assertEquals("motion", doc.getString("mode"))
        assertEquals(50, doc.getInt("focalMm"))
        assertEquals(10, doc.getInt("sampleRateHz"))
        assertEquals(3.0, doc.getDouble("durationSeconds"), 0.05)
        assertEquals(3, doc.getJSONArray("lighting").length())
        assertEquals(31, doc.getJSONArray("trajectory").length())
        val kin = doc.getJSONObject("kinematics")
        assertEquals("CRANE_UP", kin.getString("primary"))
        assertEquals("TILT_DOWN", kin.getString("secondary"))
        assertTrue(kin.getString("promptZh").isNotBlank())
        assertTrue(kin.getString("promptEn").isNotBlank())

        val promptTxt = StoryboardExporter.buildPromptText(
            still, openingSet, listOf("first_frame_guide.png", "camera_motion.json")
        )
        assertTrue(promptTxt.contains("=== 即梦 / 可灵 中文运镜分镜提示词 ==="))
        assertTrue(promptTxt.contains("=== Jimeng / Kling English Camera-Motion Prompt ==="))
        assertTrue(promptTxt.contains("first_frame_guide.png"))
        assertTrue(promptTxt.contains("50 mm"))
    }

    @Test fun staticStillExportJsonDefaultsToStaticMode() {
        val still = Still(
            id = "static1",
            number = 1,
            focal = 24,
            style = Style.SUN,
            script = "暖阳山城",
            camera = Camera(),
            prompt = "16:9 movie still",
            guide = File("guide.png"),
            millis = 38.0,
            image = "asset:styles/sun/wide.jpg",
            source = "离线示例"
        )
        val doc = JSONObject(
            StoryboardExporter.buildMotionJson(still, openingSet, "shot01_static1", "2026-12-03T12:00:00Z")
        )
        assertEquals("still", doc.getString("mode"))
        assertEquals(0, doc.getInt("sampleRateHz"))
        assertEquals(1, doc.getJSONArray("trajectory").length())
        assertEquals("STATIC", doc.getJSONObject("kinematics").getString("primary"))
    }
}
