package com.pulselens.hr.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator

/**
 * Circular progress ring with progress sweep, glow, and a subtle "beat" pulse animation.
 */
class PulseRingView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = Color.parseColor("#1C2745")
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = Color.parseColor("#33FF3D64")
    }
    private val progressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val pulsePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.parseColor("#55FF3D64")
    }

    private val rect = RectF()

    /** 0..1 progress shown by the arc. */
    var progress: Float = 0f
        set(value) {
            field = value.coerceIn(0f, 1f)
            invalidate()
        }

    private var pulsePhase = 0f              // 0..1, decaying pulse radius
    private var pulseActive = false
    private var pulseAnimator: ValueAnimator? = null
    private var sweep: SweepGradient? = null

    private val density = resources.displayMetrics.density

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val stroke = 10f * density
        val inset = stroke / 2f + 14f * density
        rect.set(inset, inset, w - inset, h - inset)
        trackPaint.strokeWidth = stroke
        progressPaint.strokeWidth = stroke
        glowPaint.strokeWidth = stroke * 1.9f
        pulsePaint.strokeWidth = 2.5f * density
        val shader = SweepGradient(
            w / 2f, h / 2f,
            intArrayOf(Color.parseColor("#FF3D64"), Color.parseColor("#FF8A4A"), Color.parseColor("#FF3D64")),
            floatArrayOf(0f, 0.55f, 1f)
        )
        sweep = shader
        progressPaint.shader = shader
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f

        // start at top: rotate canvas -90 around center
        canvas.save()
        canvas.rotate(-90f, cx, cy)

        canvas.drawArc(rect, 0f, 360f, false, trackPaint)

        // faint full-circle tick marks every 30 degrees (decorative dial)
        val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.2f * density
            color = Color.parseColor("#2A3A63")
        }
        val r = rect.width() / 2f
        for (deg in 0 until 360 step 30) {
            val a = Math.toRadians(deg.toDouble())
            val cos = Math.cos(a).toFloat()
            val sin = Math.sin(a).toFloat()
            canvas.drawLine(
                cx + cos * (r + 14f * density), cy + sin * (r + 14f * density),
                cx + cos * (r + 19f * density), cy + sin * (r + 19f * density),
                tickPaint
            )
        }

        if (progress > 0.002f) {
            val sweepAngle = 360f * progress
            canvas.drawArc(rect, 0f, sweepAngle, false, glowPaint)
            canvas.drawArc(rect, 0f, sweepAngle, false, progressPaint)
        }

        // beat pulse ring: expanding faint circle
        if (pulseActive) {
            val radius = r + pulsePhase * 26f * density
            pulsePaint.alpha = ((1f - pulsePhase) * 130f).toInt().coerceIn(0, 255)
            canvas.drawCircle(cx, cy, radius, pulsePaint)
        }

        canvas.restore()
    }

    /** Trigger a short expanding-ring pulse; call at every detected beat. */
    fun beat() {
        pulseAnimator?.cancel()
        pulseActive = true
        pulseAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 320
            interpolator = LinearInterpolator()
            addUpdateListener {
                pulsePhase = it.animatedValue as Float
                invalidate()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    pulseActive = false
                    invalidate()
                }
            })
            start()
        }
    }
}
