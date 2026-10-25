package com.example.rotationtracker

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat
import kotlin.math.max
import kotlin.math.min

/**
 * Seven columns of swings-per-day, oldest on the left and today on the right. One
 * series, so one color and no legend; only the selected day (today by default, or
 * whichever column was tapped) carries a value label.
 */
class WeeklyActivityView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private fun sp(value: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, resources.displayMetrics)
    private val valueBand = 22f * density
    private val labelBand = 24f * density
    private val maxBarWidth = 22f * density
    private val cornerRadius = 4f * density
    private val stubHeight = 3f * density

    private var counts = IntArray(7)
    private var dayLabels = Array(7) { "" }
    private var selectedIndex = 6

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.viz_series)
    }
    private val stubPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.viz_axis)
    }
    private val baselinePaint = Paint().apply {
        color = ContextCompat.getColor(context, R.color.viz_axis)
        strokeWidth = 1f * density
    }
    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.ink)
        textSize = sp(12f)
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val dayPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(11f)
        textAlign = Paint.Align.CENTER
    }
    private val dayColor = ContextCompat.getColor(context, R.color.ink_tertiary)
    private val selectedDayColor = ContextCompat.getColor(context, R.color.ink)
    private val regularFace = Typeface.create("sans-serif", Typeface.NORMAL)
    private val mediumFace = Typeface.create("sans-serif-medium", Typeface.NORMAL)

    private val barRect = RectF()
    private val barPath = Path()

    /** [dailyCounts] and [labels] are oldest-first, 7 entries, last one being today. */
    fun setData(dailyCounts: IntArray, labels: Array<String>) {
        counts = dailyCounts
        dayLabels = labels
        selectedIndex = counts.size - 1
        contentDescription = labels.indices.joinToString(", ") { "${labels[it]} ${counts[it]}" }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (counts.isEmpty()) return

        val slot = width / counts.size.toFloat()
        val barWidth = min(slot * 0.42f, maxBarWidth)
        val plotTop = valueBand
        val baseline = height - labelBand
        val plotHeight = baseline - plotTop
        val maxCount = max(counts.maxOrNull() ?: 0, 1)

        canvas.drawLine(0f, baseline, width.toFloat(), baseline, baselinePaint)

        counts.forEachIndexed { i, count ->
            val cx = slot * (i + 0.5f)
            val left = cx - barWidth / 2f
            val right = cx + barWidth / 2f
            if (count == 0) {
                // A short stub keeps empty days visible as "zero" rather than missing.
                barRect.set(left, baseline - stubHeight, right, baseline)
                canvas.drawRoundRect(barRect, stubHeight / 2f, stubHeight / 2f, stubPaint)
            } else {
                val top = baseline - plotHeight * (count / maxCount.toFloat())
                barRect.set(left, top, right, baseline)
                barPath.reset()
                barPath.addRoundRect(
                    barRect,
                    floatArrayOf(cornerRadius, cornerRadius, cornerRadius, cornerRadius, 0f, 0f, 0f, 0f),
                    Path.Direction.CW
                )
                canvas.drawPath(barPath, barPaint)
            }

            if (i == selectedIndex) {
                val top = if (count == 0) baseline - stubHeight else baseline - plotHeight * (count / maxCount.toFloat())
                canvas.drawText(count.toString(), cx, top - 6f * density, valuePaint)
            }

            dayPaint.color = if (i == selectedIndex) selectedDayColor else dayColor
            dayPaint.typeface = if (i == selectedIndex) mediumFace else regularFace
            canvas.drawText(dayLabels.getOrElse(i) { "" }, cx, height - 6f * density, dayPaint)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (counts.isEmpty()) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                val index = (event.x / (width / counts.size.toFloat())).toInt().coerceIn(0, counts.size - 1)
                if (index != selectedIndex) {
                    selectedIndex = index
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                performClick()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean = super.performClick()
}
