package com.example.cryptokb

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View

/** Fixed frame in the keyboard's shape; drag and pinch the photo inside it. */
class CropView(ctx: Context, private val bmp: Bitmap, private val aspect: Float) : View(ctx) {
    private var zoom = 1f          // 1 = photo just covers the frame
    private var x0 = 0f
    private var y0 = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var placed = false
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

    private val pinch = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            val old = scale()
            zoom = (zoom * d.scaleFactor).coerceIn(1f, 4f)
            val f = scale() / old
            x0 = d.focusX - (d.focusX - x0) * f
            y0 = d.focusY - (d.focusY - y0) * f
            return true
        }
    })

    private fun scale() = maxOf(width.toFloat() / bmp.width, height.toFloat() / bmp.height) * zoom

    private fun clamp() {
        x0 = x0.coerceIn(minOf(0f, width - bmp.width * scale()), 0f)
        y0 = y0.coerceIn(minOf(0f, height - bmp.height * scale()), 0f)
    }

    override fun onMeasure(w: Int, h: Int) {
        val width = MeasureSpec.getSize(w)
        setMeasuredDimension(width, (width / aspect).toInt())
    }

    override fun onDraw(c: Canvas) {
        if (!placed) {
            x0 = (width - bmp.width * scale()) / 2f
            y0 = (height - bmp.height * scale()) / 2f
            placed = true
        }
        val m = Matrix()
        m.setScale(scale(), scale())
        m.postTranslate(x0, y0)
        c.drawBitmap(bmp, m, paint)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        pinch.onTouchEvent(e)
        // Follow the midpoint of the fingers; ignore the jump when a finger is added or lifted.
        val up = if (e.actionMasked == MotionEvent.ACTION_POINTER_UP) e.actionIndex else -1
        val fingers = (0 until e.pointerCount).filter { it != up }
        val fx = fingers.map { e.getX(it) }.average().toFloat()
        val fy = fingers.map { e.getY(it) }.average().toFloat()
        if (e.actionMasked == MotionEvent.ACTION_MOVE) {
            x0 += fx - lastX; y0 += fy - lastY
            clamp(); invalidate()
        }
        lastX = fx; lastY = fy
        return true
    }

    /** The part of the photo inside the frame, at the photo's own resolution. */
    fun result(): Bitmap {
        clamp()
        val s = scale()
        val x = (-x0 / s).toInt().coerceIn(0, bmp.width - 1)
        val y = (-y0 / s).toInt().coerceIn(0, bmp.height - 1)
        val w = (width / s).toInt().coerceIn(1, bmp.width - x)
        val h = (height / s).toInt().coerceIn(1, bmp.height - y)
        val cut = Bitmap.createBitmap(bmp, x, y, w, h)
        if (w <= 2160) return cut
        return Bitmap.createScaledBitmap(cut, 2160, maxOf(1, h * 2160 / w), true)
    }
}
