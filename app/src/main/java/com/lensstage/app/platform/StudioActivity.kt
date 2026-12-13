package com.lensstage.app.platform

import android.view.KeyEvent
import android.view.InputDevice
import android.view.MotionEvent
import android.util.Log
import com.lensstage.app.BuildConfig
import com.lensstage.app.domain.Shot
import com.lensstage.app.domain.V3
import com.lensstage.app.state.LensStageStore
import com.pico.spatial.ui.platform.stub.SpatialStubActivity
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

internal data class StudioAxes(
    val leftX: Float = 0f, val leftY: Float = 0f,
    val rightX: Float = 0f, val rightY: Float = 0f,
    val vertical: Float = 0f,
) {
    fun translation() = V3(deadzone(leftX), (deadzone(vertical) + deadzone(-rightY)).coerceIn(-1f, 1f), deadzone(-leftY))
    fun look() = V3(0f, deadzone(-rightX))

    fun isMoving() = translation() != V3() || look() != V3()

    // Some firmware sends only the right stick through Android. Never discard the
    // other controller, or add two reports of the same physical movement.
    fun withFallback(other: StudioAxes): StudioAxes {
        fun axis(primary: Float, backup: Float) = if (deadzone(primary) != 0f) primary else backup
        return StudioAxes(axis(leftX, other.leftX), axis(leftY, other.leftY),
            axis(rightX, other.rightX), axis(rightY, other.rightY), axis(vertical, other.vertical))
    }

    private fun deadzone(value: Float): Float {
        if (!value.isFinite() || abs(value) <= .14f) return 0f
        val clamped = value.coerceIn(-1f, 1f)
        return (clamped - .14f * kotlin.math.sign(clamped)) / .86f
    }
}

internal class ButtonEdge {
    private var down = false
    @Synchronized fun press(pressed: Boolean): Boolean {
        val fire = pressed && !down
        down = pressed
        return fire
    }
}

internal object StudioKeys {
    private val held = mutableSetOf<Int>()
    private var sticks = StudioAxes()
    @Volatile private var spatialSticks = StudioAxes()
    private val shutterPressed = AtomicBoolean()
    private val cameraButton = ButtonEdge()
    private var lastTrace = 0L
    private var lastMoving = false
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
        cameraButton.press(false)
        shutterPressed.set(false)
    }
    fun setSpatialInput(axes: StudioAxes, shutter: Boolean = false) {
        spatialSticks = axes
        if (cameraButton.press(shutter)) queueShutter()
    }
    fun queueShutter() = shutterPressed.set(true)
    fun consumeShutterPress() = shutterPressed.getAndSet(false)

    fun handle(event: MotionEvent): Boolean {
        if (!event.isFromSource(InputDevice.SOURCE_JOYSTICK) || event.actionMasked != MotionEvent.ACTION_MOVE) return false
        sticks = StudioAxes(
            event.getAxisValue(MotionEvent.AXIS_X), event.getAxisValue(MotionEvent.AXIS_Y),
            event.getAxisValue(MotionEvent.AXIS_Z), event.getAxisValue(MotionEvent.AXIS_RZ),
        )
        return true
    }
    fun handle(event: KeyEvent): Boolean {
        val key = event.keyCode
        if (key == KeyEvent.KEYCODE_SPACE || key == KeyEvent.KEYCODE_BUTTON_A) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) queueShutter()
            return true
        }
        if (key in axes) {
            if (event.action == KeyEvent.ACTION_UP) {
                held.remove(key)
            } else if (event.action == KeyEvent.ACTION_DOWN && held.add(key)) {
                val axis = axes.getValue(key)
                LensStageStore.walkStudio(axis[0] * .055f, axis[1] * .055f, axis[2] * .055f, 0f, 0f)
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
    fun advance(dt: Float): Boolean {
        val spatial = spatialSticks
        val input = spatial.withFallback(sticks)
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
        val look = input.look()
        val moving = x != 0f || y != 0f || z != 0f || look != V3()
        if (BuildConfig.DEBUG && (lastMoving != moving || moving && System.nanoTime() - lastTrace >= 300_000_000L)) {
            lastTrace = System.nanoTime()
            lastMoving = moving
            Log.d("LensStageInput", "pico=$spatial android=$sticks xyz=($x,$y,$z) yaw=${look.y} " +
                "mode=${LensStageStore.state.value.framingMode} position=${LensStageStore.liveCamera().position}")
        }
        if (moving) {
            LensStageStore.walkStudio(x.coerceIn(-1f, 1f) * distance, y.coerceIn(-1f, 1f) * distance,
                z.coerceIn(-1f, 1f) * distance, look.y * 95f * step, look.x * 75f * step)
        }
        return moving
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
