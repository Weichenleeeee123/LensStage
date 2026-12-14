package com.lensstage.app.render

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import com.lensstage.app.ai.ReviewSheet
import com.lensstage.app.domain.BuildRole
import com.lensstage.app.domain.CameraSetup
import com.lensstage.app.domain.Model
import com.lensstage.app.domain.Prop
import com.lensstage.app.domain.Style
import com.lensstage.app.domain.V3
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

private suspend fun GuideRenderer.renderSheet(
    headerPrefix: String,
    labels: List<String>,
    views: List<CameraSetup>,
    overlay: Canvas.(index: Int, x: Int, y: Int, setup: CameraSetup) -> Unit = { _, _, _, _ -> },
    stateForView: (index: Int, setup: CameraSetup) -> SetState,
): ReviewSheet {
    val code = (100000 + SecureRandom().nextInt(900000)).toString()
    val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 34f }
    val sheet = Bitmap.createBitmap(WIDTH * 2, HEADER + (HEIGHT + LABEL) * 2, Bitmap.Config.ARGB_8888)
    try {
        val canvas = Canvas(sheet)
        canvas.drawColor(Color.rgb(18, 24, 31))
        canvas.drawText("$headerPrefix  $code", 12f, 37f, text)
        text.textSize = 19f
        val options = BitmapFactory.Options().apply { inSampleSize = 2 }
        views.forEachIndexed { i, setup ->
            currentCoroutineContext().ensureActive()
            val x = (i % 2) * WIDTH
            val y = HEADER + (i / 2) * (HEIGHT + LABEL) + LABEL
            canvas.drawText(labels[i], x + 10f, y - 7f, text)
            val bytes = png(stateForView(i, setup))
            val tile = checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options))
            try {
                canvas.drawBitmap(tile, null, Rect(x, y, x + WIDTH, y + HEIGHT), null)
            } finally {
                tile.recycle()
            }
            canvas.overlay(i, x, y, setup)
        }
        val out = ByteArrayOutputStream()
        check(sheet.compress(Bitmap.CompressFormat.JPEG, 86, out))
        return ReviewSheet(out.toByteArray(), code)
    } finally {
        sheet.recycle()
    }
}

/** Called only on the shutter's EGL dispatcher. Each tile is released before drawing the next. */
internal suspend fun GuideRenderer.reviewSheet(state: SetState): ReviewSheet {
    val subject = requireNotNull(state.subject)
    require(subject.model is Model.CodeMesh)
    val bounds = propBounds(subject)
    val views = reviewViews(state.props, CameraSetup(state.camera, state.focal))
    val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.CYAN
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }
    return renderSheet(
        headerPrefix = "REVIEW",
        labels = listOf("CAMERA", "FRONT", "RIGHT", "TOP"),
        views = views,
        overlay = { _, x, y, setup ->
            reviewRect(bounds, setup)?.let { box ->
                drawRect(x + box.left * WIDTH, y + box.top * HEIGHT, x + box.right * WIDTH, y + box.bottom * HEIGHT, outline)
            }
        },
        stateForView = { i, setup ->
            // Pass only the live geometry and lens. No storyboard, drafts or reference images.
            SetState(props = state.props, camera = setup.camera, focal = setup.focal, aspectScope = i == 0 && state.aspectScope)
        },
    )
}

internal suspend fun GuideRenderer.modelReviewSheet(model: Model.CodeMesh): ReviewSheet {
    val subject = Prop(1, model, V3())
    val props = listOf(subject)
    val views = standaloneModelViews(model)
    return renderSheet(
        headerPrefix = "REVIEW",
        labels = listOf("CAMERA", "FRONT", "RIGHT", "TOP"),
        views = views,
        stateForView = { _, setup ->
            SetState(props = props, camera = setup.camera, focal = setup.focal, style = Style.SUN, aspectScope = false)
        },
    )
}

internal suspend fun GuideRenderer.layoutReviewSheet(
    props: List<Prop>,
    camera: CameraSetup,
    style: Style,
): ReviewSheet {
    val views = layoutReviewViews(props, camera)
    val badgeFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(190, 14, 18, 24) }
    val badgeText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.CYAN
        textSize = 15f
        isFakeBoldText = true
    }
    val labeledProps = props.filter { it.lamp == null && it.buildRole != BuildRole.SHELL }
    return renderSheet(
        headerPrefix = "LAYOUT",
        labels = listOf("CAMERA", "TOP", "3/4-R", "3/4-L"),
        views = views,
        overlay = { _, x, y, setup ->
            for (prop in labeledProps) {
                val (u, v) = reviewPoint(propBounds(prop).center, setup) ?: continue
                val badge = "#${prop.id}"
                val textWidth = badgeText.measureText(badge)
                val pillWidth = textWidth + 10f
                val pillHeight = 20f
                val cx = (x + u * WIDTH).coerceIn(x + pillWidth * .5f + 2f, x + WIDTH - pillWidth * .5f - 2f)
                val cy = (y + v * HEIGHT).coerceIn(y + pillHeight * .5f + 2f, y + HEIGHT - pillHeight * .5f - 2f)
                val box = RectF(cx - pillWidth * .5f, cy - pillHeight * .5f, cx + pillWidth * .5f, cy + pillHeight * .5f)
                drawRoundRect(box, 6f, 6f, badgeFill)
                drawText(badge, box.left + 5f, box.bottom - 5f, badgeText)
            }
        },
        stateForView = { _, setup ->
            SetState(props = props, camera = setup.camera, focal = setup.focal, style = style, aspectScope = false)
        },
    )
}
