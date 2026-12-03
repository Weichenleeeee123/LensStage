package com.lensstage.app.ui

import android.content.Context
import android.graphics.Color
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.widget.TextView
import com.lensstage.app.platform.StudioKeys
import com.lensstage.app.state.LensStageStore

/** A focusable Android input surface inside the SDK's separate attachment window. */
internal class CameraPad(context: Context) : TextView(context) {
    private var previousX = 0f
    private var previousY = 0f

    init {
        text = "拖动转向   ·   WASD 移动   ·   Q / E 升降"
        gravity = Gravity.CENTER
        textSize = 20f
        setTextColor(Color.rgb(184,234,212))
        setBackgroundColor(Color.rgb(52,67,69))
        isFocusableInTouchMode = true
        isClickable = true
    }

    override fun onWindowFocusChanged(focused: Boolean) {
        super.onWindowFocusChanged(focused)
        if (focused) requestFocus() else StudioKeys.clear()
    }

    override fun dispatchKeyEventPreIme(event: KeyEvent) =
        StudioKeys.handle(event) || super.dispatchKeyEventPreIme(event)

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> requestFocus()
            MotionEvent.ACTION_MOVE -> {
                val d = resources.displayMetrics.density
                LensStageStore.look((previousX-event.x)*.18f/d, (previousY-event.y)*.18f/d)
            }
            MotionEvent.ACTION_UP -> {
                performClick()
                Log.i("LensStage", "Camera pad yaw=${LensStageStore.state.value.camera.yaw} pitch=${LensStageStore.state.value.camera.pitch}")
            }
        }
        previousX = event.x
        previousY = event.y
        return true
    }
    override fun performClick(): Boolean = super.performClick()
}
