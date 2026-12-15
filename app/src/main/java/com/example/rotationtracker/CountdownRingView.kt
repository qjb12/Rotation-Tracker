package com.example.rotationtracker

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import androidx.core.content.ContextCompat
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Stopwatch-style tick ring drawn around the record button. Purely a visual layer
 * over MainActivity's existing countdown/capture flow:
 *  - armed: sensor ready, soft accent glow behind the button
 *  - countdown: ticks light up clockwise over the get-ready time
 *  - active: every tick lit and gently pulsing while calibrate/capture runs
 */
class CountdownRingView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private val tickCount = 60
    private val tickLength = 7f * density
    private val majorTickLength = 11f * density

    private val litColor = ContextCompat.getColor(context, R.color.accent_strong)
    private val unlitColor = ContextCompat.getColor(context, R.color.viz_axis)
    private val glowColor = ContextCompat.getColor(context, R.color.accent)

    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        strokeCap = Paint.Cap.ROUND
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private var armed = false
    private var active = false
    private var progress = 0f
    private var pulse = 0f

    private var progressAnimator: ValueAnimator? = null
    private var pulseAnimator: ValueAnimator? = null

    fun setArmed(isArmed: Boolean) {
        armed = isArmed
        invalidate()
    }

    /**
     * Lights the ticks clockwise over [durationMs], in step with the get-ready
     * countdown. [fromProgress] resumes part-way (e.g. after a theme rebuild).
     */
    fun startCountdown(durationMs: Long, fromProgress: Float = 0f) {
        stopAnimators()
        active = false
        progress = fromProgress
        progressAnimator = ValueAnimator.ofFloat(fromProgress.coerceIn(0f, 1f), 1f).apply {
            duration = durationMs.coerceAtLeast(1)
            interpolator = LinearInterpolator()
            addUpdateListener {
                progress = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    /**
     * Hands-free mode while settling at address: ticks fill as the still hold builds
     * (driven by the sensor's reported progress, so no animation of its own).
     */
    fun showProgress(fraction: Float) {
        stopAnimators()
        active = false
        progress = fraction.coerceIn(0f, 1f)
        invalidate()
    }

    /** All ticks lit and pulsing -- calibrating / capturing. */
    fun showActive() {
        stopAnimators()
        progress = 1f
        active = true
        pulseAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 650
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener {
                pulse = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    fun reset() {
        stopAnimators()
        progress = 0f
        active = false
        pulse = 0f
        invalidate()
    }

    fun isBusy(): Boolean = active || progress > 0f

    private fun stopAnimators() {
        progressAnimator?.cancel()
        progressAnimator = null
        pulseAnimator?.cancel()
        pulseAnimator = null
    }

    override fun onDetachedFromWindow() {
        stopAnimators()
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val radius = min(w, h) / 2f
        if (radius <= 0f) return
        glowPaint.shader = RadialGradient(
            w / 2f, h / 2f, radius,
            // The button covers the inner ~2/3, so the glow is tuned for the band around it.
            intArrayOf(withAlpha(glowColor, 120), withAlpha(glowColor, 45), Color.TRANSPARENT),
            floatArrayOf(0.6f, 0.82f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val outer = min(width, height) / 2f - 2f * density

        if (armed || active) {
            glowPaint.alpha = if (active) (150 + 105 * pulse).toInt() else 150
            canvas.drawCircle(cx, cy, outer, glowPaint)
        }

        val litTicks = ceil(progress * tickCount).toInt()
        for (i in 0 until tickCount) {
            val angle = Math.toRadians(-90.0 + i * 360.0 / tickCount)
            val length = if (i % 5 == 0) majorTickLength else tickLength
            val lit = i < litTicks
            tickPaint.color = if (lit) litColor else unlitColor
            tickPaint.alpha = when {
                !lit -> 255
                active -> (150 + 105 * pulse).toInt()
                else -> 255
            }
            val c = cos(angle).toFloat()
            val s = sin(angle).toFloat()
            canvas.drawLine(cx + c * outer, cy + s * outer, cx + c * (outer - length), cy + s * (outer - length), tickPaint)
        }
    }

    private fun withAlpha(color: Int, alpha: Int) = (color and 0x00FFFFFF) or (alpha shl 24)
}
