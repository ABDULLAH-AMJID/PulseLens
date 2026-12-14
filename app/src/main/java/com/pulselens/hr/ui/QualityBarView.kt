package com.pulselens.hr.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View

/** Thin rounded quality meter; value 0..1. */
class QualityBarView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    var value: Float = 0f
        set(v) {
            field = v.coerceIn(0f, 1f)
            invalidate()
        }

    private val bg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val density = resources.displayMetrics.density

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        bg.color = Color.parseColor("#1C2745")
        fg.shader = LinearGradient(
            0f, 0f, w.toFloat(), 0f,
            intArrayOf(Color.parseColor("#FFB454"), Color.parseColor("#6BE38B")),
            null, Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val h = height.toFloat()
        val barH = 8f * density
        val top = (h - barH) / 2f
        val radius = barH / 2f
        rect.set(0f, top, width.toFloat(), top + barH)
        canvas.drawRoundRect(rect, radius, radius, bg)
        if (value > 0.01f) {
            rect.set(0f, top, width * value, top + barH)
            canvas.drawRoundRect(rect, radius, radius, fg)
        }
    }
}
