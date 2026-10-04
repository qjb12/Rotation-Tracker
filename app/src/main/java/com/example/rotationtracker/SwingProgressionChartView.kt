package com.example.rotationtracker

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View
import kotlin.math.max

/**
 * A simple line+dot chart of peak turn angle (the deepest point of the backswing)
 * across a club's recorded swings in chronological order -- shows whether max turn
 * for this club is trending up, down, or holding steady over time.
 */
class SwingProgressionChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var values: List<Float> = emptyList()

    private val axisPaint = Paint().apply {
        strokeWidth = 1.5f
        color = 0xFFCFD8DC.toInt()
    }
    private val gridPaint = Paint().apply {
        strokeWidth = 1f
        color = 0xFFE9ECEF.toInt()
        pathEffect = DashPathEffect(floatArrayOf(6f, 6f), 0f)
    }
    private val linePaint = Paint().apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
        color = 0xFFC62828.toInt()
        isAntiAlias = true
    }
    private val dotPaint = Paint().apply {
        color = 0xFFC62828.toInt()
        isAntiAlias = true
    }
    private val yLabelPaint = Paint().apply {
        textSize = 22f
        textAlign = Paint.Align.RIGHT
        color = 0xFF7F8C8D.toInt()
        isAntiAlias = true
    }
    private val xLabelPaint = Paint().apply {
        textSize = 22f
        color = 0xFF7F8C8D.toInt()
        isAntiAlias = true
    }
    private val emptyPaint = Paint().apply {
        color = 0xFFADB5BD.toInt()
        textSize = 28f
        textAlign = Paint.Align.CENTER
        isAntiAlias = true
    }

    fun setValues(newValues: List<Float>) {
        values = newValues
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        if (values.size < 2) {
            val msg = if (values.isEmpty()) "No swings recorded yet" else "Record another swing to see a trend"
            canvas.drawText(msg, width / 2f, height / 2f, emptyPaint)
            return
        }

        val chartLeft = 56f
        val chartRight = width - 16f
        val chartTop = 24f
        val chartBottom = height - 40f

        val minVal = values.min()
        val maxVal = values.max()
        // Pad the range so points never sit exactly on the top/bottom edge.
        val rangePad = max((maxVal - minVal) * 0.15f, 2f)
        val loBound = minVal - rangePad
        val hiBound = maxVal + rangePad

        fun xFor(index: Int) = chartLeft + (chartRight - chartLeft) * (index / (values.size - 1).toFloat())
        fun yFor(value: Float) = chartBottom - (chartBottom - chartTop) * ((value - loBound) / (hiBound - loBound))

        // Horizontal gridlines + Y axis labels at even steps.
        val steps = 4
        for (i in 0..steps) {
            val value = loBound + (hiBound - loBound) * i / steps
            val y = yFor(value)
            canvas.drawLine(chartLeft, y, chartRight, y, gridPaint)
            canvas.drawText("${value.toInt()}°", chartLeft - 12f, y + 8f, yLabelPaint)
        }

        canvas.drawLine(chartLeft, chartTop, chartLeft, chartBottom, axisPaint)
        canvas.drawLine(chartLeft, chartBottom, chartRight, chartBottom, axisPaint)

        val path = Path()
        values.forEachIndexed { index, value ->
            val x = xFor(index)
            val y = yFor(value)
            if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        canvas.drawPath(path, linePaint)
        values.forEachIndexed { index, value ->
            canvas.drawCircle(xFor(index), yFor(value), 6f, dotPaint)
        }

        // X axis end labels (oldest / newest) -- enough context without crowding.
        xLabelPaint.textAlign = Paint.Align.LEFT
        canvas.drawText("oldest", chartLeft, chartBottom + 30f, xLabelPaint)
        xLabelPaint.textAlign = Paint.Align.RIGHT
        canvas.drawText("newest", chartRight, chartBottom + 30f, xLabelPaint)
    }
}
