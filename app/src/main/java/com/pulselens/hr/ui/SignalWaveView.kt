package com.pulselens.hr.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View

/**
 * Scrolling live waveform (like a bedside monitor). Receives normalised samples
 * in [-1, 1] and draws the most recent ones, newest at the right edge.
 */
class SignalWaveView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    private val capacity = 300
    private val buffer = FloatArray(capacity)
    private var head = 0
    private var count = 0

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.4f * resources.displayMetrics.density
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
        color = Color.parseColor("#FF5B78")
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#14FF5B78")
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f
        color = Color.parseColor("#16223F")
    }

    private val path = Path()
    private val fillPath = Path()

    fun push(v: Float) {
        buffer[head] = v.coerceIn(-1.4f, 1.4f)
        head = (head + 1) % capacity
        if (count < capacity) count++
        invalidate()
    }

    fun clear() {
        head = 0
        count = 0
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val mid = h / 2f

        // faint horizontal guides
        val pad = 10f * resources.displayMetrics.density
        for (i in 0..4) {
            val y = pad + (h - 2 * pad) * i / 4f
            canvas.drawLine(pad, y, w - pad, y, gridPaint)
        }
        val usable = h - 2 * pad
        val scale = usable / 2f / 1.35f

        if (count < 2) return
        path.reset()
        fillPath.reset()

        val step = (w - 2 * pad) / (capacity - 1)
        // when the buffer isn't full, start drawing from the right edge
        val startX = w - pad - step * (count - 1)
        var first = true
        for (i in 0 until count) {
            val idx = (head - count + i + capacity * 2) % capacity
            val x = startX + step * i
            val y = mid - buffer[idx] * scale
            if (first) {
                path.moveTo(x, y)
                fillPath.moveTo(x, h - pad / 2)
                fillPath.lineTo(x, y)
                first = false
            } else {
                path.lineTo(x, y)
                fillPath.lineTo(x, y)
            }
        }
        fillPath.lineTo(w - pad, h - pad / 2)
        fillPath.close()

        canvas.drawPath(fillPath, fillPaint)
        canvas.drawPath(path, linePaint)
    }
}
