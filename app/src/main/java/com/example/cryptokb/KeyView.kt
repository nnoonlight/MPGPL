package com.example.cryptokb

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View

/**
 * One keyboard key. The view fills its whole grid cell (so there are no dead zones between keys);
 * the visible rounded face is an inset background drawable. Draws a centred label plus an optional
 * small hint (e.g. the digit on the top letter row) in the top-right corner.
 */
class KeyView(ctx: Context) : View(ctx) {
    var text: String = ""
        set(v) { field = v; invalidate() }
    var hint: String = ""
    /** Optional icon, drawn centred instead of relying on a text glyph. */
    var icon: android.graphics.drawable.Drawable? = null
        set(v) { field = v; invalidate() }
    var fg: Int = Color.WHITE
    var hintColor: Int = Color.GRAY
    var textSizePx = 0f
    var hintSizePx = 0f
    var hintInsetXPx = 0f
    var hintTopPx = 0f

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    init { isClickable = true }

    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        icon?.let {
            val half = minOf(it.intrinsicWidth, width, height) / 2
            it.setBounds(width / 2 - half, height / 2 - half, width / 2 + half, height / 2 + half)
            it.draw(c)
        }
        paint.textAlign = Paint.Align.CENTER
        paint.color = fg
        var size = textSizePx
        paint.textSize = size
        val maxW = width * 0.78f
        while (size > textSizePx * 0.55f && paint.measureText(text) > maxW) { size -= 1f; paint.textSize = size }
        val y = height / 2f - (paint.descent() + paint.ascent()) / 2f
        c.drawText(text, width / 2f, y, paint)
        if (hint.isNotEmpty()) {
            paint.color = hintColor
            paint.textSize = hintSizePx
            paint.textAlign = Paint.Align.RIGHT
            c.drawText(hint, width - hintInsetXPx, hintTopPx + hintSizePx, paint)
        }
    }
}
