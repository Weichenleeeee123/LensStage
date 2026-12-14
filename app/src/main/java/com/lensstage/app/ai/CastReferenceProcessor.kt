package com.lensstage.app.ai

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt

private const val CAST_CANVAS_SIZE = 768
private const val CAST_BOX_SIZE = 360
private const val CAST_NEUTRAL_GREY = 0xFF808080.toInt()

/** Centers and downscales a user-uploaded cast portrait on neutral grey to avoid close-up framing hijack. */
internal fun padCastReference(bytes: ByteArray): ByteArray {
    if (bytes.isEmpty()) return bytes
    val decoded = runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull() ?: return bytes
    if (decoded.width <= 0 || decoded.height <= 0) {
        decoded.recycle()
        return bytes
    }
    var canvasBitmap: Bitmap? = null
    return try {
        canvasBitmap = Bitmap.createBitmap(CAST_CANVAS_SIZE, CAST_CANVAS_SIZE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(canvasBitmap)
        canvas.drawColor(CAST_NEUTRAL_GREY)
        val scale = minOf(
            CAST_BOX_SIZE.toFloat() / decoded.width,
            CAST_BOX_SIZE.toFloat() / decoded.height,
        )
        val targetW = (decoded.width * scale).roundToInt().coerceAtLeast(1)
        val targetH = (decoded.height * scale).roundToInt().coerceAtLeast(1)
        val left = (CAST_CANVAS_SIZE - targetW) / 2
        val top = (CAST_CANVAS_SIZE - targetH) / 2
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(decoded, null, Rect(left, top, left + targetW, top + targetH), paint)
        val out = ByteArrayOutputStream(64 * 1024)
        if (canvasBitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) out.toByteArray() else bytes
    } catch (_: Throwable) {
        bytes
    } finally {
        decoded.recycle()
        canvasBitmap?.recycle()
    }
}
