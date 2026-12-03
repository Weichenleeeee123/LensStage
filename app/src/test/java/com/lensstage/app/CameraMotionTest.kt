package com.lensstage.app

import com.lensstage.app.domain.*
import org.junit.Assert.*
import org.junit.Test

class CameraMotionTest {
    private fun sampleSeq(
        steps: Int = 30,
        dtMs: Long = 100L,
        builder: (Float) -> Camera
    ): List<MotionSample> = (0..steps).map { i ->
        val t = i.toFloat() / steps.toFloat()
        MotionSample(i * dtMs, builder(t))
    }

    @Test fun staticAndMicroJitterClassifyAsStatic() {
        val empty = MotionTranslator.analyze(emptyList(), 24, Style.RAIN, "测试", openingSet)
        assertEquals(MotionType.STATIC, empty.primary)
        assertNull(empty.secondary)

        val single = MotionTranslator.analyze(listOf(MotionSample(0L, Camera())), 50, Style.NEON, "测试", openingSet)
        assertEquals(MotionType.STATIC, single.primary)

        val jitter = sampleSeq { t ->
            Camera(V3(0.03f * t, 0.02f * t, 4.2f - 0.04f * t), yaw = 1.5f * t, pitch = -1.2f * t)
        }
        val analyzed = MotionTranslator.analyze(jitter, 50, Style.SUN, "测试", openingSet)
        assertEquals(MotionType.STATIC, analyzed.primary)
        assertEquals(MotionIntensity.SUBTLE, analyzed.intensity)
        assertTrue(analyzed.promptZh.contains("固定机位"))
        assertTrue(analyzed.promptEn.contains("Static") || analyzed.promptEn.contains("static"))
    }

    @Test fun allPrimaryLinearAndAngularMotionTypesAreDetected() {
        val start = Camera(V3(0f, 1.43f, 4.2f), yaw = 0f, pitch = 0f)

        val cases = listOf(
            MotionType.DOLLY_IN to sampleSeq { t -> start.translate(0f, 0f, 1.0f * t) },
            MotionType.DOLLY_OUT to sampleSeq { t -> start.translate(0f, 0f, -1.0f * t) },
            MotionType.TRUCK_LEFT to sampleSeq { t -> start.translate(-1.0f * t, 0f, 0f) },
            MotionType.TRUCK_RIGHT to sampleSeq { t -> start.translate(1.0f * t, 0f, 0f) },
            MotionType.CRANE_UP to sampleSeq { t -> start.translate(0f, 0.8f * t, 0f) },
            MotionType.CRANE_DOWN to sampleSeq { t -> start.translate(0f, -0.8f * t, 0f) },
            MotionType.PAN_LEFT to sampleSeq { t -> start.copy(yaw = 24f * t) },
            MotionType.PAN_RIGHT to sampleSeq { t -> start.copy(yaw = -24f * t) },
            MotionType.TILT_UP to sampleSeq { t -> start.copy(pitch = 16f * t) },
            MotionType.TILT_DOWN to sampleSeq { t -> start.copy(pitch = -16f * t) }
        )

        for ((expected, samples) in cases) {
            val result = MotionTranslator.analyze(samples, 50, Style.RAIN, "雨夜巷口", openingSet)
            assertEquals("Expected $expected but got ${result.primary}", expected, result.primary)
            assertTrue(result.promptZh.contains("50mm"))
            assertTrue(result.promptEn.contains("50mm"))
            assertTrue(result.durationSeconds in 2.9f..3.1f)
            assertEquals(31, result.sampleCount)
        }
    }

    @Test fun orbitLeftAndOrbitRightAreDetected() {
        val start = Camera(V3(0f, 1.43f, 4.2f), yaw = 0f, pitch = 0f)
        val orbitRight = sampleSeq { t -> shotPose(Shot.ORBIT, start, t) }
        val rRight = MotionTranslator.analyze(orbitRight, 24, Style.NEON, "霓虹餐厅", openingSet)
        assertEquals(MotionType.ORBIT_RIGHT, rRight.primary)
        assertTrue(rRight.promptZh.contains("向右弧形环绕"))
        assertTrue(rRight.promptEn.contains("orbit right"))

        val orbitLeft = sampleSeq { t ->
            val angle = radians(-32f * t)
            val p = start.position
            start.copy(
                position = V3(
                    p.x * kotlin.math.cos(angle) + p.z * kotlin.math.sin(angle),
                    p.y,
                    p.z * kotlin.math.cos(angle) - p.x * kotlin.math.sin(angle)
                ),
                yaw = -32f * t
            )
        }
        val rLeft = MotionTranslator.analyze(orbitLeft, 24, Style.NEON, "霓虹餐厅", openingSet)
        assertEquals(MotionType.ORBIT_LEFT, rLeft.primary)
        assertTrue(rLeft.promptZh.contains("向左弧形环绕"))
        assertTrue(rLeft.promptEn.contains("orbit left"))
    }

    @Test fun localCoordinateDecompositionRespectsNonZeroYaw() {
        // Camera rotated 90 deg left (facing -X). Moving along -X is DOLLY_IN, moving along -Z is TRUCK_RIGHT.
        val start = Camera(V3(4.0f, 1.43f, 0f), yaw = 90f, pitch = 0f)
        val dollyAlongMinusX = sampleSeq { t -> start.copy(position = V3(4.0f - 1.2f * t, 1.43f, 0f)) }
        val dollyRes = MotionTranslator.analyze(dollyAlongMinusX, 85, Style.RAIN, "巷口", openingSet)
        assertEquals(MotionType.DOLLY_IN, dollyRes.primary)
        assertEquals(1.2f, dollyRes.localForwardMeters, 0.01f)
        assertEquals(0f, dollyRes.localRightMeters, 0.01f)

        val truckAlongMinusZ = sampleSeq { t -> start.copy(position = V3(4.0f, 1.43f, -1.1f * t)) }
        val truckRes = MotionTranslator.analyze(truckAlongMinusZ, 85, Style.RAIN, "巷口", openingSet)
        assertEquals(MotionType.TRUCK_RIGHT, truckRes.primary)
        assertEquals(1.1f, truckRes.localRightMeters, 0.01f)
    }

    @Test fun yawWraparoundAcross180Boundary() {
        val panLeftAcross180 = sampleSeq(steps = 10) { t ->
            val raw = 170f + 20f * t
            val wrapped = if (raw > 180f) raw - 360f else raw
            Camera(V3(0f, 1.43f, 4.2f), yaw = wrapped, pitch = 0f)
        }
        val resLeft = MotionTranslator.analyze(panLeftAcross180, 50, Style.SUN, "山城", openingSet)
        assertEquals(MotionType.PAN_LEFT, resLeft.primary)
        assertEquals(20f, resLeft.deltaYawDegrees, 0.1f)

        val panRightAcross180 = sampleSeq(steps = 10) { t ->
            val raw = -170f - 20f * t
            val wrapped = if (raw < -180f) raw + 360f else raw
            Camera(V3(0f, 1.43f, 4.2f), yaw = wrapped, pitch = 0f)
        }
        val resRight = MotionTranslator.analyze(panRightAcross180, 50, Style.SUN, "山城", openingSet)
        assertEquals(MotionType.PAN_RIGHT, resRight.primary)
        assertEquals(-20f, resRight.deltaYawDegrees, 0.1f)
    }

    @Test fun allFourPresetsAndCompoundMotionProduceExpectedActions() {
        val start = Camera()
        val dolly = MotionTranslator.analyze(sampleSeq(24) { t -> shotPose(Shot.DOLLY, start, t) }, 24, Style.RAIN, "", openingSet)
        assertEquals(MotionType.DOLLY_IN, dolly.primary)

        val truck = MotionTranslator.analyze(sampleSeq(24) { t -> shotPose(Shot.TRUCK, start, t) }, 24, Style.RAIN, "", openingSet)
        assertEquals(MotionType.TRUCK_RIGHT, truck.primary)

        val crane = MotionTranslator.analyze(sampleSeq(24) { t -> shotPose(Shot.CRANE, start, t) }, 24, Style.RAIN, "", openingSet)
        assertEquals(MotionType.CRANE_UP, crane.primary)
        assertEquals(MotionType.TILT_DOWN, crane.secondary)
        assertTrue(crane.summaryZh.contains("升镜+下俯"))

        val orbit = MotionTranslator.analyze(sampleSeq(24) { t -> shotPose(Shot.ORBIT, start, t) }, 24, Style.RAIN, "", openingSet)
        assertEquals(MotionType.ORBIT_RIGHT, orbit.primary)
    }

    @Test fun intensityTiersScaleWithMotionMagnitude() {
        val start = Camera()
        val subtle = MotionTranslator.analyze(sampleSeq { t -> start.translate(0f, 0f, 0.25f * t) }, 50, Style.RAIN, "微推", openingSet)
        val moderate = MotionTranslator.analyze(sampleSeq { t -> start.translate(0f, 0f, 0.90f * t) }, 50, Style.RAIN, "中推", openingSet)
        val dynamic = MotionTranslator.analyze(sampleSeq { t -> start.translate(0f, 0f, 1.80f * t) }, 50, Style.RAIN, "快推", openingSet)
        assertEquals(MotionIntensity.SUBTLE, subtle.intensity)
        assertEquals(MotionIntensity.MODERATE, moderate.intensity)
        assertEquals(MotionIntensity.DYNAMIC, dynamic.intensity)
    }
}
