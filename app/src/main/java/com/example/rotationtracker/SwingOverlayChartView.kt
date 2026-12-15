package com.example.rotationtracker

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.util.AttributeSet
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.core.content.ContextCompat
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Up to three players' average traces on one axis, time 0 being the top of the
 * backswing. Each line has its player's color, its own dash pattern and the player's
 * initial at its end, so lines can be told apart without relying on color alone.
 *
 * Tap or drag sideways to read exact values, which replace nothing: the legend above
 * the plot simply gains a number per player. A vertical drag is left to the page.
 */
class SwingOverlayChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    /** [values] holds SwingCurve.POINTS entries; null when this player has no data for the metric. */
    class Series(val name: String, val initial: String, val color: Int, val onColor: Int, val values: FloatArray?)

    private val density = resources.displayMetrics.density
    private fun dp(value: Float) = value * density
    private fun sp(value: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, resources.displayMetrics)
    private fun color(id: Int) = ContextCompat.getColor(context, id)

    private val chartHeight = dp(236f)
    private val legendBand = dp(26f)
    private val xAxisBand = dp(22f)
    private val endLabelBand = dp(24f)
    private val endLabelRadius = dp(8f)
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private val surfaceColor = color(R.color.surface)
    private val inkColor = color(R.color.ink)
    private val gridPaint = Paint().apply {
        color = color(R.color.viz_grid)
        strokeWidth = dp(1f)
    }
    private val axisPaint = Paint().apply {
        color = color(R.color.viz_axis)
        strokeWidth = dp(1f)
    }
    private val axisLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = color(R.color.ink_tertiary)
        textSize = sp(11f)
        fontFeatureSettings = "tnum"
    }
    private val legendPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = color(R.color.ink_secondary)
        textSize = sp(12f)
    }
    private val legendValuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = inkColor
        textSize = sp(12f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        fontFeatureSettings = "tnum"
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2f)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    /** A surface-colored ring under each line, so crossing lines stay separate. */
    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = surfaceColor
        strokeWidth = dp(4f)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val endLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(10f)
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val cursorPaint = Paint().apply {
        color = inkColor
        strokeWidth = dp(1f)
    }
    private val cursorLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = inkColor
        textSize = sp(11f)
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        fontFeatureSettings = "tnum"
    }

    /** First line solid, then dashed, then dotted: the same order the legend shows. */
    private val dashes = listOf(
        null,
        DashPathEffect(floatArrayOf(dp(8f), dp(5f)), 0f),
        DashPathEffect(floatArrayOf(dp(0.5f), dp(5f)), 0f)
    )

    private var series: List<Series> = emptyList()
    private var unit = ""
    private var axisUnit = ""
    private var cursorIndex: Int? = null

    private var paths: List<Path> = emptyList()
    private var geometryValid = false
    private var plotLeft = 0f
    private var plotRight = 0f
    private var plotTop = 0f
    private var plotBottom = 0f
    private var lo = 0f
    private var hi = 1f
    private var ticks: List<Float> = emptyList()

    private var downX = 0f
    private var downY = 0f
    private var scrubbing = false

    fun setSeries(newSeries: List<Series>, newUnit: String, newAxisUnit: String) {
        series = newSeries
        unit = newUnit
        axisUnit = newAxisUnit
        cursorIndex = null
        geometryValid = false
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(
            getDefaultSize(suggestedMinimumWidth, widthMeasureSpec),
            resolveSize(chartHeight.toInt(), heightMeasureSpec)
        )
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        geometryValid = false
    }

    private fun label(value: Float, suffix: String, decimals: Int = 0): String {
        val number = String.format("%.${decimals}f", abs(value))
        return (if (value < 0f && number.any { it in '1'..'9' }) "−" else "") + number + suffix
    }

    private fun niceStep(raw: Float): Float {
        val magnitude = 10f.pow(floor(log10(raw)))
        val scaled = raw / magnitude
        return magnitude * when {
            scaled < 1.5f -> 1f
            scaled < 3f -> 2f
            scaled < 7f -> 5f
            else -> 10f
        }
    }

    private fun rebuildGeometry() {
        var low = Float.MAX_VALUE
        var high = -Float.MAX_VALUE
        for (s in series) {
            for (v in s.values ?: continue) {
                if (!v.isNaN()) {
                    low = min(low, v)
                    high = max(high, v)
                }
            }
        }
        if (low > high) {
            low = 0f
            high = 1f
        }
        val step = niceStep(max(high - low, 1f) / 3f)
        lo = floor(low / step) * step
        hi = ceil(high / step) * step
        if (hi <= lo) hi = lo + step
        ticks = generateSequence(lo) { it + step }.takeWhile { it <= hi + step * 0.01f }.toList()

        val gutter = ticks.maxOf { axisLabelPaint.measureText(label(it, axisUnit)) } + dp(6f)
        plotLeft = gutter
        plotRight = width - endLabelBand
        plotTop = legendBand + dp(6f)
        plotBottom = height - xAxisBand

        paths = series.map { s ->
            val path = Path()
            var drawing = false
            s.values?.forEachIndexed { i, v ->
                if (v.isNaN()) {
                    drawing = false
                } else {
                    if (drawing) path.lineTo(xFor(i), yFor(v)) else path.moveTo(xFor(i), yFor(v))
                    drawing = true
                }
            }
            path
        }
        geometryValid = true
    }

    private fun xFor(index: Int) = plotLeft + (plotRight - plotLeft) * index / (SwingCurve.POINTS - 1)

    private fun xForMs(ms: Int) = xFor((ms - SwingCurve.START_MS) / SwingCurve.STEP_MS)

    private fun yFor(value: Float) = plotBottom - (plotBottom - plotTop) * ((value - lo) / (hi - lo))

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (series.isEmpty()) return
        if (!geometryValid) rebuildGeometry()

        drawGrid(canvas)
        drawLines(canvas)
        drawEndLabels(canvas)
        drawCursor(canvas)
        drawLegend(canvas)
    }

    private fun drawGrid(canvas: Canvas) {
        val labelOffset = -(axisLabelPaint.descent() + axisLabelPaint.ascent()) / 2f
        axisLabelPaint.textAlign = Paint.Align.RIGHT
        for (tick in ticks) {
            val y = yFor(tick)
            canvas.drawLine(plotLeft, y, plotRight, y, if (tick == 0f) axisPaint else gridPaint)
            canvas.drawText(label(tick, axisUnit), plotLeft - dp(6f), y + labelOffset, axisLabelPaint)
        }

        canvas.drawLine(xForMs(0), plotTop, xForMs(0), plotBottom, axisPaint)
        axisLabelPaint.textAlign = Paint.Align.CENTER
        val reading = cursorIndex?.let { cursorLabelCenter(it) to cursorLabelHalfWidth(it) }
        for (ms in listOf(-1000, -500, 0, 500, 1000)) {
            val text = timeLabel(ms, 1)
            val x = xForMs(ms)
            // The readout takes this spot while the chart is being read.
            val half = axisLabelPaint.measureText(text) / 2f
            if (reading != null && abs(x - reading.first) < half + reading.second + dp(4f)) continue
            canvas.drawText(text, x, height - dp(6f), axisLabelPaint)
        }
    }

    private fun timeLabel(ms: Int, decimals: Int): String = when {
        ms == 0 -> "Top"
        ms > 0 -> "+" + label(ms / 1000f, " s", decimals)
        else -> label(ms / 1000f, " s", decimals)
    }

    private fun msAt(index: Int) = SwingCurve.START_MS + index * SwingCurve.STEP_MS

    private fun cursorLabelHalfWidth(index: Int) = cursorLabelPaint.measureText(timeLabel(msAt(index), 2)) / 2f

    private fun cursorLabelCenter(index: Int): Float {
        val half = cursorLabelHalfWidth(index)
        return xFor(index).coerceIn(half, width - half)
    }

    private fun drawLines(canvas: Canvas) {
        series.forEachIndexed { i, s ->
            canvas.drawPath(paths[i], haloPaint)
            linePaint.color = s.color
            linePaint.pathEffect = dashes[i % dashes.size]
            canvas.drawPath(paths[i], linePaint)
        }
        linePaint.pathEffect = null
    }

    /** The player's initial where their line ends, nudged apart if lines finish close together. */
    private fun drawEndLabels(canvas: Canvas) {
        class EndLabel(val s: Series, val x: Float, var y: Float)

        val labels = series.mapNotNull { s ->
            val values = s.values ?: return@mapNotNull null
            val last = values.indexOfLast { !it.isNaN() }
            if (last < 0) null else EndLabel(s, xFor(last) + dp(13f), yFor(values[last]))
        }.sortedBy { it.y }

        val spacing = endLabelRadius * 2f + dp(2f)
        for (i in 1 until labels.size) labels[i].y = max(labels[i].y, labels[i - 1].y + spacing)
        // Pushed back up as a group if that ran them into the time axis.
        for (i in labels.indices.reversed()) {
            val limit = if (i == labels.lastIndex) plotBottom - endLabelRadius else labels[i + 1].y - spacing
            labels[i].y = min(labels[i].y, limit)
        }

        val textOffset = -(endLabelPaint.descent() + endLabelPaint.ascent()) / 2f
        for (label in labels) {
            fillPaint.color = label.s.color
            canvas.drawCircle(label.x, label.y, endLabelRadius, fillPaint)
            endLabelPaint.color = label.s.onColor
            canvas.drawText(label.s.initial, label.x, label.y + textOffset, endLabelPaint)
        }
    }

    private fun drawCursor(canvas: Canvas) {
        val index = cursorIndex ?: return
        val x = xFor(index)
        canvas.drawLine(x, plotTop, x, plotBottom, cursorPaint)

        for (s in series) {
            val value = s.values?.get(index) ?: continue
            if (value.isNaN()) continue
            val y = yFor(value)
            fillPaint.color = surfaceColor
            canvas.drawCircle(x, y, dp(6f), fillPaint)
            fillPaint.color = s.color
            canvas.drawCircle(x, y, dp(4f), fillPaint)
        }

        canvas.drawText(timeLabel(msAt(index), 2), cursorLabelCenter(index), height - dp(6f), cursorLabelPaint)
    }

    /** Line sample + name for each player, plus their value while reading the chart. */
    private fun drawLegend(canvas: Canvas) {
        val sampleWidth = dp(18f)
        val sampleGap = dp(5f)
        val valueGap = dp(4f)
        val entryGap = dp(10f)
        val midY = legendBand / 2f
        val textY = midY - (legendPaint.descent() + legendPaint.ascent()) / 2f

        val valueTexts = series.map { s ->
            val value = cursorIndex?.let { s.values?.get(it) }?.takeUnless { it.isNaN() }
            value?.let { label(it, unit) } ?: if (s.values == null) "—" else ""
        }
        val valueWidths = valueTexts.map { if (it.isEmpty()) 0f else legendValuePaint.measureText(it) + valueGap }

        // Lines and values always fit; the names share whatever room that leaves.
        val room = width - series.size * (sampleWidth + sampleGap) - valueWidths.sum() - entryGap * (series.size - 1)
        val nameWidths = nameWidths(room)
        val spare = (room - nameWidths.sum()).coerceAtLeast(0f)
        val extraGap = if (series.size > 1) min(spare / (series.size - 1), dp(16f)) else 0f

        var x = 0f
        series.forEachIndexed { i, s ->
            linePaint.color = s.color
            linePaint.pathEffect = dashes[i % dashes.size]
            canvas.drawLine(x + dp(1f), midY, x + sampleWidth, midY, linePaint)
            linePaint.pathEffect = null
            x += sampleWidth + sampleGap

            canvas.drawText(fitted(s.name, nameWidths[i]), x, textY, legendPaint)
            x += nameWidths[i]
            if (valueTexts[i].isNotEmpty()) canvas.drawText(valueTexts[i], x + valueGap, textY, legendValuePaint)
            x += valueWidths[i] + entryGap + extraGap
        }
    }

    /** Shares [room] among the names: short ones keep their full width, long ones split the rest. */
    private fun nameWidths(room: Float): FloatArray {
        val full = FloatArray(series.size) { legendPaint.measureText(series[it].name) }
        val out = full.copyOf()
        var left = room
        var remaining = series.size
        for (i in series.indices.sortedBy { full[it] }) {
            out[i] = min(full[i], max(left, 0f) / remaining)
            left -= out[i]
            remaining--
        }
        return out
    }

    private fun fitted(text: String, room: Float): String {
        if (legendPaint.measureText(text) <= room) return text
        val ellipsis = legendPaint.measureText("…")
        var end = text.length
        while (end > 0 && legendPaint.measureText(text, 0, end) + ellipsis > room) end--
        return text.substring(0, end).trimEnd() + "…"
    }

    private fun indexAt(x: Float): Int {
        val span = plotRight - plotLeft
        if (span <= 0f) return 0
        return (((x - plotLeft) / span) * (SwingCurve.POINTS - 1)).roundToInt().coerceIn(0, SwingCurve.POINTS - 1)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (series.isEmpty()) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                scrubbing = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = abs(event.x - downX)
                if (!scrubbing && dx > touchSlop && dx > abs(event.y - downY)) {
                    scrubbing = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                if (scrubbing) moveCursor(indexAt(event.x))
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (!scrubbing) {
                    performClick()
                    // Tapping the marker again puts it away.
                    val index = indexAt(event.x)
                    val current = cursorIndex
                    moveCursor(if (current != null && abs(xFor(current) - event.x) < dp(12f)) null else index)
                }
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun moveCursor(index: Int?) {
        if (index != cursorIndex) {
            cursorIndex = index
            invalidate()
        }
    }

    override fun performClick(): Boolean = super.performClick()
}
