package com.example.rotationtracker

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import kotlin.math.max

/**
 * Tiny trend line for a club's peak turns (oldest -> newest). The line sits in a
 * de-emphasized ink; only the latest swing gets the series color, ringed in the tile
 * color so it reads cleanly where it sits on the line.
 */
class SparklineView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private val dotRadius = 3.5f * density
    private val ringWidth = 2f * density
    private val inset = dotRadius + ringWidth

    private var values: List<Float> = emptyList()

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = ContextCompat.getColor(context, R.color.ink_tertiary)
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.viz_series)
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.surface_raised)
    }
    private val path = Path()

    fun setValues(newValues: List<Float>) {
        values = newValues
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (values.isEmpty()) return

        val left = inset
        val right = width - inset
        val top = inset
        val bottom = height - inset
        val lo = values.min()
        val hi = values.max()
        val range = max(hi - lo, 1f)

        fun x(i: Int) = if (values.size == 1) right else left + (right - left) * i / (values.size - 1).toFloat()
        fun y(v: Float) = bottom - (bottom - top) * ((v - lo) / range)

        if (values.size > 1) {
            path.reset()
            values.forEachIndexed { i, v -> if (i == 0) path.moveTo(x(i), y(v)) else path.lineTo(x(i), y(v)) }
            canvas.drawPath(path, linePaint)
        }

        val lastX = x(values.size - 1)
        val lastY = if (values.size == 1) (top + bottom) / 2f else y(values.last())
        canvas.drawCircle(lastX, lastY, dotRadius + ringWidth, ringPaint)
        canvas.drawCircle(lastX, lastY, dotRadius, dotPaint)
    }
}
