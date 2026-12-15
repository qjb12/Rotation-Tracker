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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Peak turn angle (the deepest point of the backswing) across a club's recorded
 * swings in chronological order -- shows whether max turn for this club is trending
 * up, down, or holding steady over time. One series: no legend, the card title names
 * it. Drag across the plot to read any swing; the list below the chart is the
 * table-view twin with every value.
 */
class SwingProgressionChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    data class Point(val timestampMillis: Long, val valueDeg: Float)

    private val density = resources.displayMetrics.density
    private fun sp(value: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, resources.displayMetrics)
    private fun color(resId: Int) = ContextCompat.getColor(context, resId)

    private var points: List<Point> = emptyList()

    /** Unit suffix for ticks, labels and the tooltip ("°", "°/s", " mph", ":1"). */
    var unit: String = "°"
        set(value) { field = value; invalidate() }

    /**
     * Decimals on ticks and labels, and the narrowest span the y axis shows: whole
     * numbers over at least 4 for angles and speeds, tenths over less for a ratio.
     */
    fun setScale(decimals: Int, minRange: Float) {
        labelDecimals = decimals
        this.minRange = minRange
        invalidate()
    }

    private var labelDecimals = 0
    private var minRange = 4f
    private fun label(value: Float) = String.format("%.${labelDecimals}f%s", value, unit)
    private var selectedIndex: Int? = null

    private val seriesColor = color(R.color.viz_series)
    private val dateFormat = SimpleDateFormat("MMM d", Locale.getDefault())
    private val tooltipDateFormat = SimpleDateFormat("MMM d, h:mm a", Locale.getDefault())

    private val gridPaint = Paint().apply {
        strokeWidth = 1f * density
        color = color(R.color.viz_grid)
    }
    private val axisPaint = Paint().apply {
        strokeWidth = 1f * density
        color = color(R.color.viz_axis)
    }
    private val avgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 1f * density
        color = color(R.color.ink_tertiary)
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
        color = seriesColor
    }
    private val areaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = (seriesColor and 0x00FFFFFF) or (0x1A shl 24) // ~10% wash
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = seriesColor }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = color(R.color.surface) }
    private val crosshairPaint = Paint().apply {
        strokeWidth = 1f * density
        color = color(R.color.ink_tertiary)
    }
    private val tickLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(11f)
        color = color(R.color.ink_tertiary)
        fontFeatureSettings = "tnum"
    }
    private val avgLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(11f)
        color = color(R.color.ink_secondary)
    }
    private val endLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(12f)
        color = color(R.color.ink)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textAlign = Paint.Align.RIGHT
    }
    private val tooltipPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = color(R.color.ink) }
    private val tooltipTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(12f)
        color = color(R.color.on_ink)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textAlign = Paint.Align.CENTER
    }
    private val emptyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = color(R.color.ink_tertiary)
        textSize = sp(13f)
        textAlign = Paint.Align.CENTER
    }

    private val path = Path()
    private val areaPath = Path()
    private val tooltipRect = RectF()

    // Plot edges, recomputed each draw and reused by touch handling.
    private var plotLeft = 0f
    private var plotRight = 0f

    fun setPoints(newPoints: List<Point>) {
        points = newPoints
        selectedIndex = null
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        if (points.size < 2) {
            val msg = if (points.isEmpty()) "No swings recorded yet" else "Record another swing to see a trend"
            canvas.drawText(msg, width / 2f, height / 2f, emptyPaint)
            return
        }

        val values = points.map { it.valueDeg }
        val avg = values.average().toFloat()

        // Clean, round tick values that bracket the data with a little headroom.
        val minVal = values.min()
        val maxVal = values.max()
        val step = niceStep((maxVal - minVal).coerceAtLeast(minRange) / 4f)
        val lo = floor((minVal - step * 0.25f) / step) * step
        val hi = ceil((maxVal + step * 0.25f) / step) * step

        plotLeft = max(tickLabelPaint.measureText(label(hi)), tickLabelPaint.measureText(label(lo))) + 10f * density
        plotRight = width - 14f * density
        val plotTop = 34f * density
        val plotBottom = height - 26f * density

        fun xFor(index: Int) = plotLeft + (plotRight - plotLeft) * (index / (points.size - 1).toFloat())
        fun yFor(value: Float) = plotBottom - (plotBottom - plotTop) * ((value - lo) / (hi - lo))

        // Solid hairline grid + y ticks; the lowest line doubles as the baseline.
        tickLabelPaint.textAlign = Paint.Align.RIGHT
        var tick = lo
        while (tick <= hi + step * 0.01f) {
            val y = yFor(tick)
            canvas.drawLine(plotLeft, y, plotRight, y, if (tick == lo) axisPaint else gridPaint)
            canvas.drawText(label(tick), plotLeft - 8f * density, y + 4f * density, tickLabelPaint)
            tick += step
        }

        path.reset()
        values.forEachIndexed { i, v -> if (i == 0) path.moveTo(xFor(i), yFor(v)) else path.lineTo(xFor(i), yFor(v)) }
        areaPath.reset()
        areaPath.addPath(path)
        areaPath.lineTo(xFor(values.size - 1), plotBottom)
        areaPath.lineTo(xFor(0), plotBottom)
        areaPath.close()
        canvas.drawPath(areaPath, areaPaint)

        // Average reference: a labeled hairline under the series line.
        val avgY = yFor(avg)
        canvas.drawLine(plotLeft, avgY, plotRight, avgY, avgPaint)
        canvas.drawText("avg ${label(avg)}", plotLeft + 6f * density, avgY - 6f * density, avgLabelPaint)

        canvas.drawPath(path, linePaint)

        // Ringed markers when there's room for them, and always on the latest swing.
        val showAllDots = values.size <= 30
        values.forEachIndexed { i, v ->
            val isLast = i == values.size - 1
            if (showAllDots || isLast) {
                val r = if (isLast) 4.5f * density else 3f * density
                canvas.drawCircle(xFor(i), yFor(v), r + 2f * density, ringPaint)
                canvas.drawCircle(xFor(i), yFor(v), r, dotPaint)
            }
        }

        // End label on the latest value (hidden while scrubbing, the tooltip takes over).
        if (selectedIndex == null) {
            canvas.drawText(
                label(values.last()),
                xFor(values.size - 1) + 4f * density,
                yFor(values.last()) - 12f * density,
                endLabelPaint
            )
        }

        // X axis: first and latest dates at the ends.
        tickLabelPaint.textAlign = Paint.Align.LEFT
        canvas.drawText(dateFormat.format(Date(points.first().timestampMillis)), plotLeft, height - 6f * density, tickLabelPaint)
        tickLabelPaint.textAlign = Paint.Align.RIGHT
        canvas.drawText(dateFormat.format(Date(points.last().timestampMillis)), plotRight, height - 6f * density, tickLabelPaint)

        selectedIndex?.let { index ->
            val x = xFor(index)
            val y = yFor(values[index])
            canvas.drawLine(x, plotTop - 4f * density, x, plotBottom, crosshairPaint)
            canvas.drawCircle(x, y, 7.5f * density, ringPaint)
            canvas.drawCircle(x, y, 5.5f * density, dotPaint)

            val label = "${tooltipDateFormat.format(Date(points[index].timestampMillis))} · ${String.format("%.1f%s", values[index], unit)}"
            val boxWidth = tooltipTextPaint.measureText(label) + 20f * density
            val boxHeight = 26f * density
            val left = (x - boxWidth / 2f).coerceIn(0f, (width - boxWidth).coerceAtLeast(0f))
            tooltipRect.set(left, 0f, left + boxWidth, boxHeight)
            canvas.drawRoundRect(tooltipRect, 8f * density, 8f * density, tooltipPaint)
            canvas.drawText(label, tooltipRect.centerX(), tooltipRect.centerY() + 4f * density, tooltipTextPaint)
        }
    }

    /** 1 / 2 / 2.5 / 5 x 10^k -- step sizes people read without effort. */
    private fun niceStep(raw: Float): Float {
        val magnitude = 10f.pow(floor(log10(raw)))
        val fraction = raw / magnitude
        val nice = when {
            fraction <= 1f -> 1f
            fraction <= 2f -> 2f
            fraction <= 2.5f -> 2.5f
            fraction <= 5f -> 5f
            else -> 10f
        }
        // Whole-number axes never step finer than 1; tenths-axes not finer than 0.1.
        return max(nice * magnitude, 10f.pow(-labelDecimals))
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (points.size < 2 || plotRight <= plotLeft) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val fraction = ((event.x - plotLeft) / (plotRight - plotLeft)).coerceIn(0f, 1f)
                val index = Math.round(fraction * (points.size - 1))
                if (index != selectedIndex) {
                    selectedIndex = index
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                selectedIndex = null
                invalidate()
                if (event.actionMasked == MotionEvent.ACTION_UP) performClick()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean = super.performClick()
}
