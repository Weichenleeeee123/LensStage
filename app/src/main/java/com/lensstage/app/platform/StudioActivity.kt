package com.lensstage.app.platform

import android.util.Log
import android.view.KeyEvent
import android.view.InputDevice
import android.view.MotionEvent
import com.lensstage.app.domain.Shot
import com.lensstage.app.domain.V3
import com.lensstage.app.state.LensStageStore
import com.pico.spatial.ui.platform.stub.SpatialStubActivity
import kotlin.math.abs

internal data class StudioAxes(
    val leftX: Float = 0f, val leftY: Float = 0f,
    val rightX: Float = 0f, val rightY: Float = 0f,
    val leftTrigger: Float = 0f, val rightTrigger: Float = 0f,
) {
    fun translation() = V3(deadzone(leftX), deadzone(rightTrigger) - deadzone(leftTrigger), deadzone(-leftY))
    fun look() = V3(deadzone(-rightY), deadzone(-rightX))

    fun isMoving() = translation() != V3() || look() != V3()

    private fun deadzone(value: Float): Float {
        if (!value.isFinite() || abs(value) <= .14f) return 0f
        val clamped = value.coerceIn(-1f, 1f)
        return (clamped - .14f * kotlin.math.sign(clamped)) / .86f
    }
}

/** Spatial attachments have their own Android window and forward keys to this same controller. */
internal object StudioKeys {
    private val held = mutableSetOf<Int>()
    private var sticks = StudioAxes()
    @Volatile private var spatialSticks = StudioAxes()
    private val axes = mapOf(
        KeyEvent.KEYCODE_W to floatArrayOf(0f,0f,1f), KeyEvent.KEYCODE_S to floatArrayOf(0f,0f,-1f),
        KeyEvent.KEYCODE_A to floatArrayOf(-1f,0f,0f), KeyEvent.KEYCODE_D to floatArrayOf(1f,0f,0f),
        KeyEvent.KEYCODE_Q to floatArrayOf(0f,-1f,0f), KeyEvent.KEYCODE_E to floatArrayOf(0f,1f,0f),
        KeyEvent.KEYCODE_BUTTON_L1 to floatArrayOf(0f,-1f,0f),
        KeyEvent.KEYCODE_BUTTON_R1 to floatArrayOf(0f,1f,0f)
    )
    fun clear() {
        held.clear()
        sticks = StudioAxes()
        spatialSticks = StudioAxes()
    }
    fun setSpatialAxes(axes: StudioAxes) { spatialSticks = axes }

    fun handle(event: MotionEvent): Boolean {
        if (!event.isFromSource(InputDevice.SOURCE_JOYSTICK) || event.actionMasked != MotionEvent.ACTION_MOVE) return false
        sticks = StudioAxes(
            event.getAxisValue(MotionEvent.AXIS_X), event.getAxisValue(MotionEvent.AXIS_Y),
            event.getAxisValue(MotionEvent.AXIS_Z), event.getAxisValue(MotionEvent.AXIS_RZ),
            event.getAxisValue(MotionEvent.AXIS_LTRIGGER), event.getAxisValue(MotionEvent.AXIS_RTRIGGER),
        )
        return true
    }
    fun handle(event: KeyEvent): Boolean {
        val key = event.keyCode
        if (key in axes) {
            if (event.action == KeyEvent.ACTION_UP) {
                held.remove(key)
                Log.i("LensStage", "Key ${KeyEvent.keyCodeToString(key)} camera=${LensStageStore.state.value.camera}")
            } else if (event.action == KeyEvent.ACTION_DOWN && held.add(key)) {
                val axis = axes.getValue(key)
                LensStageStore.move(axis[0]*.055f,axis[1]*.055f,axis[2]*.055f)
            }
            return true
        }
        if (key in KeyEvent.KEYCODE_1..KeyEvent.KEYCODE_4) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0)
                LensStageStore.startShot(Shot.entries[key - KeyEvent.KEYCODE_1])
            return true
        }
        return false
    }
    fun advance(dt: Float) {
        val input = if (sticks.isMoving()) sticks else spatialSticks
        val translation = input.translation()
        var (x, y, z) = translation
        for (key in held) {
            val axis = axes.getValue(key)
            x += axis[0]
            y += axis[1]
            z += axis[2]
        }
        val step = dt.coerceIn(0f, .08f)
        val distance = 1.6f * step
        if (x != 0f || y != 0f || z != 0f) {
            LensStageStore.move(x.coerceIn(-1f, 1f) * distance, y.coerceIn(-1f, 1f) * distance,
                z.coerceIn(-1f, 1f) * distance)
        }
        val look = input.look()
        if (look != V3()) LensStageStore.look(look.y * 95f * step, look.x * 75f * step)
    }
}

class StudioActivity : SpatialStubActivity() {
    override fun dispatchKeyEvent(event: KeyEvent) = StudioKeys.handle(event) || super.dispatchKeyEvent(event)
    override fun dispatchGenericMotionEvent(event: MotionEvent) =
        StudioKeys.handle(event) || super.dispatchGenericMotionEvent(event)
    override fun onPause() {
        StudioKeys.clear()
        LensStageStore.flushDraft()
        super.onPause()
    }
}
