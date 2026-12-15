package com.example.rotationtracker

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import androidx.core.content.ContextCompat
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The backswing as one line: across, how far the hips have turned; up, how far the shaft
 * has lifted ([ClubSwingAnalysis.shaftLiftDeg]) -- from address to the top. The steeper
 * the line, the more the club is going up for each degree the body turns: an arms-only
 * takeaway shoots straight up before it moves right; a connected one climbs at a steady
 * slant. Where the hips start back before the club, it runs right first; where they
 * start down before the club reaches the top, it curls back left at the end.
 *
 * Faint rays from the corner are fixed ratios of lift to turn (2:1, 4:1, 8:1) to read the
 * slope against. Dots along the line are every 50 ms, so bunched dots are slow going.
 * Shaft level and the top are marked; a ring follows the replay.
 */
class LiftTurnChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = v * density
    private fun sp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)
    private fun color(id: Int) = ContextCompat.getColor(context, id)

    private var data: SwingPair.LiftVsTurn? = null
    private var point: Int? = null

    private val seriesColor = color(R.color.viz_series)
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2f)
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
        color = seriesColor
    }
    private val seriesFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = seriesColor }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = color(R.color.surface) }
    private val inkFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = color(R.color.ink) }
    private val playheadRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2f)
        color = color(R.color.ink)
    }
    private val gridPaint = Paint().apply {
        strokeWidth = dp(1f)
        color = color(R.color.viz_grid)
    }
    private val axisPaint = Paint().apply {
        strokeWidth = dp(1f)
        color = color(R.color.viz_axis)
    }
    private val rayPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
        color = color(R.color.ink_tertiary)
        pathEffect = DashPathEffect(floatArrayOf(dp(3f), dp(4f)), 0f)
    }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(10f)
        color = color(R.color.ink_tertiary)
        fontFeatureSettings = "tnum"
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(11f)
        color = color(R.color.ink)
        fontFeatureSettings = "tnum"
    }
    private val readoutPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(12f)
        color = color(R.color.ink)
        fontFeatureSettings = "tnum"
    }
    private val emptyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(12f)
        color = color(R.color.ink_tertiary)
        textAlign = Paint.Align.CENTER
    }

    private val path = Path()
    private val plot = RectF()
    private var xLo = 0f
    private var xHi = 45f
    private var yLo = 0f
    private var yHi = 180f

    fun setData(d: SwingPair.LiftVsTurn?) {
        data = d
        point = null
        contentDescription = describe(d)
        invalidate()
    }

    /** The replay's playhead, on the club recording's clock; off the backswing hides it. */
    fun setPositionMs(tMs: Long) {
        val p = data?.pointAt(tMs)
        if (p == point) return
        point = p
        invalidate()
    }

    private fun describe(d: SwingPair.LiftVsTurn?): String {
        if (d == null) return "Shaft lift against hip turn, not measured"
        val top = d.top
        val ratio = d.liftPerHipDegreeAtTop?.let { String.format(", %.1f degrees of lift per degree of hip turn", it) } ?: ""
        return "Shaft lift against hip turn: by the top the shaft lifted ${d.shaftLiftDeg[top].roundToInt()} degrees " +
            "and the hips turned ${d.hipTurnDeg[top].roundToInt()}$ratio"
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val d = data
        if (d == null) {
            canvas.drawText("Needs a swing on both sensors", width / 2f, height / 2f, emptyPaint)
            return
        }
        val top = d.top

        // Readouts: the playhead's point on the left, the slope by the top on the right.
        val readoutBaseline = sp(12f)
        point?.let { k ->
            canvas.drawText(
                "Hips ${d.hipTurnDeg[k].roundToInt()}° · lift ${d.shaftLiftDeg[k].roundToInt()}°",
                0f, readoutBaseline, readoutPaint
            )
        }
        d.liftPerHipDegreeAtTop?.let {
            readoutPaint.textAlign = Paint.Align.RIGHT
            canvas.drawText(String.format("Top: %.1f : 1 lift to turn", it), width.toFloat(), readoutBaseline, readoutPaint)
            readoutPaint.textAlign = Paint.Align.LEFT
        }

        // Scales: always from address (0, 0); at least 45 deg of hips and 180 of lift.
        val turns = d.hipTurnDeg
        val lifts = d.shaftLiftDeg
        xLo = floor(min(0f, turns.minOrNull() ?: 0f) / X_STEP) * X_STEP
        xHi = ceil(max(45f, turns.maxOrNull() ?: 0f) / X_STEP) * X_STEP
        yLo = floor(min(0f, lifts.minOrNull() ?: 0f) / Y_STEP) * Y_STEP
        yHi = ceil(max(180f, lifts.maxOrNull() ?: 0f) / Y_STEP) * Y_STEP

        val yTickWidth = tickPaint.measureText("000°") + dp(6f)
        plot.set(yTickWidth, readoutBaseline + sp(14f), width - dp(8f), height - sp(30f))

        // Grid, with the address lines a touch stronger.
        tickPaint.textAlign = Paint.Align.RIGHT
        var g = yLo
        while (g <= yHi + 0.01f) {
            val y = yFor(g)
            canvas.drawLine(plot.left, y, plot.right, y, if (g == 0f) axisPaint else gridPaint)
            canvas.drawText("${g.roundToInt()}°", plot.left - dp(5f), y + sp(3.5f), tickPaint)
            g += Y_STEP
        }
        tickPaint.textAlign = Paint.Align.CENTER
        g = xLo
        while (g <= xHi + 0.01f) {
            val x = xFor(g)
            canvas.drawLine(x, plot.top, x, plot.bottom, if (g == 0f) axisPaint else gridPaint)
            canvas.drawText("${g.roundToInt()}°", x, plot.bottom + sp(12f), tickPaint)
            g += X_STEP
        }
        // Axis names.
        tickPaint.textAlign = Paint.Align.RIGHT
        canvas.drawText("Hip turn →", plot.right, height - dp(2f), tickPaint)
        tickPaint.textAlign = Paint.Align.LEFT
        canvas.drawText("↑ Shaft lift", plot.left + dp(4f), plot.top + sp(10f), tickPaint)

        // Ratio rays from address, each named where it leaves the plot.
        canvas.save()
        canvas.clipRect(plot)
        for (ratio in RATIOS) {
            val endTurn = min(xHi, yHi / ratio)
            val ex = xFor(endTurn)
            val ey = yFor(endTurn * ratio)
            canvas.drawLine(xFor(0f), yFor(0f), ex, ey, rayPaint)
        }
        canvas.restore()
        tickPaint.textAlign = Paint.Align.RIGHT
        for (ratio in RATIOS) {
            val endTurn = min(xHi, yHi / ratio)
            val ex = xFor(endTurn)
            val ey = yFor(endTurn * ratio)
            val text = "${ratio.roundToInt()}:1"
            // At the top edge, just left of the ray; at the right edge, just above it.
            if (endTurn < xHi) canvas.drawText(text, ex - dp(4f), ey + sp(10f), tickPaint)
            else canvas.drawText(text, ex - dp(2f), ey - dp(4f), tickPaint)
        }

        // The backswing.
        path.reset()
        path.moveTo(xFor(turns[0]), yFor(lifts[0]))
        for (k in 1..top) path.lineTo(xFor(turns[k]), yFor(lifts[k]))
        canvas.drawPath(path, linePaint)

        // Time dots, every 50 ms.
        val t0 = d.clubTimesMs[0]
        var nextMs = t0 + DOT_MS
        for (k in 1 until top) {
            if (d.clubTimesMs[k] < nextMs) continue
            canvas.drawCircle(xFor(turns[k]), yFor(lifts[k]), dp(2.5f), seriesFill)
            nextMs += DOT_MS
        }

        // Shaft level (a diamond) and the top (a dot), each named.
        d.shaftLevel?.let { k ->
            val x = xFor(turns[k])
            val y = yFor(lifts[k])
            path.reset()
            val r = dp(6f)
            path.moveTo(x, y - r); path.lineTo(x + r, y); path.lineTo(x, y + r); path.lineTo(x - r, y); path.close()
            canvas.drawPath(path, ringPaint)
            path.reset()
            val q = dp(4.5f)
            path.moveTo(x, y - q); path.lineTo(x + q, y); path.lineTo(x, y + q); path.lineTo(x - q, y); path.close()
            canvas.drawPath(path, inkFill)
            labelPaint.textAlign = Paint.Align.LEFT
            canvas.drawText("Shaft level", x + dp(9f), y + sp(4f), labelPaint)
        }
        run {
            val x = xFor(turns[top])
            val y = yFor(lifts[top])
            canvas.drawCircle(x, y, dp(6f), ringPaint)
            canvas.drawCircle(x, y, dp(4.5f), inkFill)
            // Left of the dot when it sits near the right edge.
            val text = "Top"
            val w = labelPaint.measureText(text)
            labelPaint.textAlign = Paint.Align.LEFT
            val lx = if (x + dp(9f) + w > width) x - dp(9f) - w else x + dp(9f)
            canvas.drawText(text, lx, y + sp(4f), labelPaint)
        }

        // The replay's playhead.
        point?.let { k ->
            val x = xFor(turns[k])
            val y = yFor(lifts[k])
            canvas.drawCircle(x, y, dp(7f), ringPaint)
            canvas.drawCircle(x, y, dp(5.5f), playheadRing)
        }
    }

    private fun xFor(turn: Float) = plot.left + plot.width() * ((turn - xLo) / (xHi - xLo))
    private fun yFor(lift: Float) = plot.bottom - plot.height() * ((lift - yLo) / (yHi - yLo))

    private companion object {
        const val X_STEP = 15f
        const val Y_STEP = 60f
        const val DOT_MS = 50L
        val RATIOS = listOf(2f, 4f, 8f)
    }
}
