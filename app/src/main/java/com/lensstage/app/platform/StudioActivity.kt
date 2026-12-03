package com.lensstage.app.platform

import android.util.Log
import android.view.KeyEvent
import com.lensstage.app.domain.Shot
import com.lensstage.app.state.LensStageStore
import com.pico.spatial.ui.platform.stub.SpatialStubActivity

/** Spatial attachments have their own Android window and forward keys to this same controller. */
internal object StudioKeys {
    private val held = mutableSetOf<Int>()
    private val axes = mapOf(
        KeyEvent.KEYCODE_W to floatArrayOf(0f,0f,1f), KeyEvent.KEYCODE_S to floatArrayOf(0f,0f,-1f),
        KeyEvent.KEYCODE_A to floatArrayOf(-1f,0f,0f), KeyEvent.KEYCODE_D to floatArrayOf(1f,0f,0f),
        KeyEvent.KEYCODE_Q to floatArrayOf(0f,-1f,0f), KeyEvent.KEYCODE_E to floatArrayOf(0f,1f,0f)
    )
    fun clear() = held.clear()
    fun handle(event: KeyEvent): Boolean {
        val key = event.keyCode
        if (key in axes) {
            if (event.action == KeyEvent.ACTION_UP) {
                held.remove(key)
                Log.d("LensStage", "Key ${KeyEvent.keyCodeToString(key)} camera=${LensStageStore.state.value.camera}")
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
        if (held.isEmpty()) return
        var x = 0f
        var y = 0f
        var z = 0f
        for (key in held) {
            val axis = axes.getValue(key)
            x += axis[0]
            y += axis[1]
            z += axis[2]
        }
        val distance = 1.6f * dt.coerceAtMost(.08f)
        LensStageStore.move(x*distance,y*distance,z*distance)
    }
}

class StudioActivity : SpatialStubActivity() {
    override fun dispatchKeyEvent(event: KeyEvent) = StudioKeys.handle(event) || super.dispatchKeyEvent(event)
    override fun onPause() {
        StudioKeys.clear()
        super.onPause()
    }
}
