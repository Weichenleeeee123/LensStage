package com.lensstage.app.platform

import android.util.Log
import androidx.compose.runtime.withFrameNanos
import com.lensstage.app.domain.MotionTranslator
import com.lensstage.app.domain.V3
import com.lensstage.app.domain.radians
import com.lensstage.app.state.LensStageStore
import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.tracking.DataProvider
import com.pico.spatial.tracking.controller.ControllerActionData
import com.pico.spatial.tracking.controller.ControllerTrackingProvider
import com.pico.spatial.tracking.hmd.HMDTrackingProvider
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

internal data class FramingPose(val position: V3, val yaw: Float, val pitch: Float, val roll: Float = 0f)
internal enum class FramingSource { RIGHT_HAND, HEADSET }

/** Rebase when a source recovers or is switched so the view never jumps between devices. */
internal class FramingSession {
    private var source: FramingSource? = null
    private var anchor: FramingAnchor? = null

    fun advance(hand: FramingPose?, head: FramingPose?, cameraYaw: Float): FramingPose? {
        val next = if (hand != null) FramingSource.RIGHT_HAND else head?.let { FramingSource.HEADSET }
        if (next != source) {
            source = next
            anchor = null
        }
        val pose = hand ?: head ?: return null
        val current = anchor ?: FramingAnchor(pose, cameraYaw).also { anchor = it }
        return current.advance(pose)
    }
}

/** Converts tracking-space motion to the direction the optical camera faced at activation. */
internal class FramingAnchor(private val start: FramingPose, cameraYaw: Float) {
    private val turn = radians(cameraYaw - start.yaw)
    private var applied = FramingPose(V3(), 0f, 0f)

    fun advance(pose: FramingPose): FramingPose {
        val d = pose.position + start.position * -1f
        val offset = FramingPose(
            V3(d.x * cos(turn) + d.z * sin(turn), d.y, -d.x * sin(turn) + d.z * cos(turn)),
            MotionTranslator.wrapAngle(pose.yaw - start.yaw),
            pose.pitch - start.pitch,
            MotionTranslator.wrapAngle(pose.roll - start.roll),
        )
        val movement = offset.position + applied.position * -1f
        val yaw = MotionTranslator.wrapAngle(offset.yaw - applied.yaw)
        val pitch = offset.pitch - applied.pitch
        val roll = MotionTranslator.wrapAngle(offset.roll - applied.roll)
        val translate = maxOf(abs(movement.x), abs(movement.y), abs(movement.z)) >= .001f
        val pan = abs(yaw) >= .08f
        val tilt = abs(pitch) >= .08f
        val bank = abs(roll) >= .08f
        applied = FramingPose(
            if (translate) offset.position else applied.position,
            if (pan) offset.yaw else applied.yaw,
            if (tilt) offset.pitch else applied.pitch,
            if (bank) offset.roll else applied.roll,
        )
        return FramingPose(if (translate) movement else V3(), if (pan) yaw else 0f, if (tilt) pitch else 0f,
            if (bank) roll else 0f)
    }
}

internal class FramingTracking {
    private val controllers by lazy { ControllerTrackingProvider() }

    fun startControllerInput(): AutoCloseable {
        val listener = object : ControllerTrackingProvider.ControllerActionListener {
            override fun onControllerAction(data: ControllerActionData) {
                val left = data.left
                val right = data.right
                // PICO thumbsticks report positive Y up. Android joystick events report positive Y down.
                StudioKeys.setSpatialAxes(StudioAxes(
                    left.thumbstickValue.x, -left.thumbstickValue.y,
                    right.thumbstickValue.x, -right.thumbstickValue.y,
                ), right.triggerValue)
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
            StudioKeys.setSpatialAxes(StudioAxes())
        }
    }

    suspend fun follow(controller: Boolean) {
        val headset = runCatching { HMDTrackingProvider().also { it.start() } }
            .onFailure { Log.w("LensStageTracking", "Headset tracking unavailable", it) }.getOrNull()
        val session = FramingSession()
        try {
            while (currentCoroutineContext().isActive) {
                withFrameNanos { }
                val hand = if (controller && controllers.state == DataProvider.State.STARTED) {
                    controllers.latestData?.right?.let { pose(it.position, it.rotation) }
                } else null
                val head = if (headset?.state == DataProvider.State.STARTED) {
                    headset.latestData?.hmdPose?.let { pose(it.position, it.rotation) }
                } else null
                val store = LensStageStore
                val delta = session.advance(hand, head, store.state.value.camera.yaw) ?: continue
                if (delta != FramingPose(V3(), 0f, 0f)) {
                    store.applyTrackedFraming(delta.position, delta.yaw, delta.pitch, delta.roll)
                }
            }
        } finally {
            headset?.let(::stop)
        }
    }

    private fun pose(position: Vector3, rotation: Quat): FramingPose? {
        if (!rotation.isFinite() || rotation.length() < .5f) return null
        val point = V3(position.x, position.y, position.z)
        if (!point.x.isFinite() || !point.y.isFinite() || !point.z.isFinite()) return null
        if (point == V3() && rotation.equivalentCheck(Quat.identity())) return null
        val angles = rotation.normalize().toEulerAngles()
        return FramingPose(point, angles.yaw, angles.pitch, angles.roll)
    }

    private fun stop(provider: DataProvider<*>) {
        runCatching { provider.stop() }.onFailure { Log.w("LensStageTracking", "Could not stop pose streaming", it) }
    }
}
