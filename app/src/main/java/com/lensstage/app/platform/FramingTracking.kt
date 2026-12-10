package com.lensstage.app.platform

import android.util.Log
import androidx.compose.runtime.withFrameNanos
import com.lensstage.app.domain.MotionTranslator
import com.lensstage.app.domain.V3
import com.lensstage.app.domain.radians
import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.tracking.DataProvider
import com.pico.spatial.tracking.controller.ControllerActionData
import com.pico.spatial.tracking.controller.ControllerTrackingProvider
import com.pico.spatial.tracking.hmd.HMDTrackingProvider
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

internal data class FramingPose(val position: V3, val yaw: Float, val pitch: Float = 0f, val roll: Float = 0f) {
    fun bodyOffset(x: Float, y: Float, z: Float): FramingPose {
        val angle = radians(yaw)
        return FramingPose(position + V3(x * cos(angle) + z * sin(angle), y, -x * sin(angle) + z * cos(angle)), yaw)
    }
}

/** Eases the monitor and controls into a comfortable position as the user turns or crouches. */
internal class StudioHudFollow {
    private var body = FramingPose(V3(0f, 1.65f, 0f), 0f)

    fun advance(head: FramingPose?, elapsed: Float): FramingPose {
        if (head != null) {
            val mix = 1f - exp(-8f * elapsed.coerceIn(0f, .1f))
            body = FramingPose(
                body.position * (1f - mix) + head.position * mix,
                MotionTranslator.wrapAngle(body.yaw + MotionTranslator.wrapAngle(head.yaw - body.yaw) * mix),
            )
        }
        return body
    }
}

internal data class TrackedDevice(val position: Vector3, val rotation: Quat)

internal class FramingTracking {
    private val controllers by lazy { ControllerTrackingProvider() }
    private val gripShutter = GripShutter()

    fun startControllerInput(): AutoCloseable {
        val listener = object : ControllerTrackingProvider.ControllerActionListener {
            override fun onControllerAction(data: ControllerActionData) {
                val left = data.left
                val right = data.right
                // PICO thumbsticks report positive Y up. Android joystick events report positive Y down.
                StudioKeys.setSpatialInput(StudioAxes(
                    left.thumbstickValue.x, -left.thumbstickValue.y,
                    right.thumbstickValue.x, -right.thumbstickValue.y,
                ), gripShutter.sample(right.gripPressed, right.gripValue,
                    if (right.triggerPressed) 1f else right.triggerValue))
            }
        }
        val started = runCatching {
            controllers.start()
            controllers.addControllerActionListener(listener)
        }.onFailure { Log.w("LensStageTracking", "Controller input unavailable", it) }.isSuccess
        return AutoCloseable {
            if (started) {
                runCatching { controllers.removeControllerActionListener(listener) }
                stop(controllers)
            }
            gripShutter.clear()
            StudioKeys.setSpatialInput(StudioAxes(), false)
        }
    }

    suspend fun follow(onFrame: (TrackedDevice?, TrackedDevice?, Boolean, Float) -> Boolean) {
        val headset = runCatching { HMDTrackingProvider().also { it.start() } }
            .onFailure { Log.w("LensStageTracking", "Headset tracking unavailable", it) }.getOrNull()
        try {
            var previous = withFrameNanos { it }
            while (currentCoroutineContext().isActive) {
                val frame = withFrameNanos { it }
                val elapsed = (frame - previous) * 1e-9f
                previous = frame
                val input = gripShutter.takeFrame()
                val hand = if (input.held && controllers.state == DataProvider.State.STARTED) {
                    controllers.latestData?.right?.let { device(it.position, it.rotation, allowOrigin = false) }
                } else null
                val head = if (headset?.state == DataProvider.State.STARTED) {
                    headset.latestData?.hmdPose?.let { device(it.position, it.rotation, allowOrigin = true) }
                } else null
                if (onFrame(head, hand, input.held, elapsed) && input.shutter) StudioKeys.queueShutter()
            }
        } finally {
            headset?.let(::stop)
        }
    }

    private fun device(position: Vector3, rotation: Quat, allowOrigin: Boolean): TrackedDevice? {
        if (!rotation.isFinite() || rotation.length() < .5f) return null
        if (!position.x.isFinite() || !position.y.isFinite() || !position.z.isFinite()) return null
        if (!allowOrigin && position == Vector3(0f) && rotation.equivalentCheck(Quat.identity())) return null
        return TrackedDevice(position, rotation.normalize())
    }

    private fun stop(provider: DataProvider<*>) {
        runCatching { provider.stop() }.onFailure { Log.w("LensStageTracking", "Could not stop pose streaming", it) }
    }
}
