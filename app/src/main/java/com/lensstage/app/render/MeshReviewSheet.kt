package com.lensstage.app.render

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import com.lensstage.app.ai.ReviewSheet
import com.lensstage.app.domain.CameraSetup
import com.lensstage.app.domain.Model
import com.lensstage.app.domain.propBounds
import com.lensstage.app.state.SetState
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.ByteArrayOutputStream
import java.security.SecureRandom

private const val WIDTH = 512
private const val HEIGHT = 288
private const val HEADER = 50
private const val LABEL = 30

/** Called only on the shutter's EGL dispatcher. Each tile is released before drawing the next. */
internal suspend fun GuideRenderer.reviewSheet(state: SetState): ReviewSheet {
    val subject = requireNotNull(state.subject)
    require(subject.model is Model.CodeMesh)
    val bounds = propBounds(subject)
    val views = reviewViews(state.props, CameraSetup(state.camera, state.focal))
    val code = (100000 + SecureRandom().nextInt(900000)).toString()
    val labels = listOf("CAMERA", "FRONT", "RIGHT", "TOP")
    val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 34f }
    val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.CYAN
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }
    val sheet = Bitmap.createBitmap(WIDTH * 2, HEADER + (HEIGHT + LABEL) * 2, Bitmap.Config.ARGB_8888)
    try {
        val canvas = Canvas(sheet)
        canvas.drawColor(Color.rgb(18, 24, 31))
        canvas.drawText("REVIEW  $code", 12f, 37f, text)
        text.textSize = 19f
        val options = BitmapFactory.Options().apply { inSampleSize = 2 }
        views.forEachIndexed { i, setup ->
            currentCoroutineContext().ensureActive()
            val x = (i % 2) * WIDTH
            val y = HEADER + (i / 2) * (HEIGHT + LABEL) + LABEL
            canvas.drawText(labels[i], x + 10f, y - 7f, text)
            // Pass only the live geometry and lens. No storyboard, drafts or reference images.
            val bytes = png(SetState(props = state.props, camera = setup.camera, focal = setup.focal,
                aspectScope = i == 0 && state.aspectScope))
            val tile = checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options))
            try {
                canvas.drawBitmap(tile, null, Rect(x, y, x + WIDTH, y + HEIGHT), null)
            } finally {
                tile.recycle()
            }
            reviewRect(bounds, setup)?.let { box ->
                canvas.drawRect(x + box.left * WIDTH, y + box.top * HEIGHT,
                    x + box.right * WIDTH, y + box.bottom * HEIGHT, outline)
            }
        }
        val out = ByteArrayOutputStream()
        check(sheet.compress(Bitmap.CompressFormat.JPEG, 86, out))
        return ReviewSheet(out.toByteArray(), code)
    } finally {
        sheet.recycle()
    }
}
