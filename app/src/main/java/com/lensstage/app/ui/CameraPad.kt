package com.lensstage.app.ui

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.widget.TextView
import com.lensstage.app.platform.StudioKeys
import com.lensstage.app.state.LensStageStore

/** Slim deep-space glass touch/key camera look & movement strip inside the VR dock. */
internal class CameraPad(context: Context, private val onPress: () -> Unit) : TextView(context) {
    private var previousX = 0f
    private var previousY = 0f

    init {
        text = "拖动转向 · 键鼠走位"
        gravity = Gravity.CENTER
        textSize = 13.5f
        setTextColor(Color.argb(210, 235, 235, 240))
        val density = resources.displayMetrics.density
        background = GradientDrawable().apply {
            setColor(Color.argb(175, 14, 14, 17))
            cornerRadius = 10f * density
            setStroke((1f * density).toInt().coerceAtLeast(1), Color.argb(52, 255, 255, 255))
        }
        isFocusableInTouchMode = true
        isClickable = true
    }

    override fun onWindowFocusChanged(focused: Boolean) {
        super.onWindowFocusChanged(focused)
        if (focused) requestFocus() else StudioKeys.clear()
    }

    override fun dispatchKeyEventPreIme(event: KeyEvent) =
        StudioKeys.handle(event) || super.dispatchKeyEventPreIme(event)

    override fun dispatchGenericMotionEvent(event: MotionEvent) =
        StudioKeys.handle(event) || super.dispatchGenericMotionEvent(event)

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                requestFocus()
                onPress()
            }
            MotionEvent.ACTION_MOVE -> {
                val d = resources.displayMetrics.density
                LensStageStore.look((previousX - event.x) * .18f / d, (previousY - event.y) * .18f / d)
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
