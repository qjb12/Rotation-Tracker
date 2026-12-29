package com.example.rotationtracker

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

/**
 * How repeatable the last few swings were ([ClubConsistency]): a row for each number, a dot for
 * each swing, placed by how far it was from the average (the line down the middle). Every row
 * has the same scale, in steps of what the sensor can tell, so the row that scatters widest is
 * the one that varies most; dots inside the shaded band may differ by nothing but the sensor.
 *
 * The swing on show is picked out in every row with its reading under it. Tapping another dot
 * picks that swing out instead, to see whether an odd one was odd in everything.
 */
class ConsistencyView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = v * density
    private fun sp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)
    private fun color(id: Int) = ContextCompat.getColor(context, id)

    private var data: ClubConsistency? = null
    /** The swing the card is about, as an index into the data; null if it wasn't a full one. */
    private var shown: Int? = null
    /** The swing picked out: [shown] until another is tapped. */
    private var picked: Int? = null

    private class Dot(val swing: Int, val row: Int, val x: Float, val y: Float, val offScale: Int)
    private var dots = emptyList<Dot>()
    private var dotsWidth = -1

    private val medium = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
    private fun text(size: Float, colorId: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(size)
        color = color(colorId)
        fontFeatureSettings = "tnum"
    }
    private val labelPaint = text(LABEL_SP, R.color.ink_secondary)
    private val valuePaint = text(LABEL_SP, R.color.ink).apply { typeface = medium }
    private val spreadPaint = text(LABEL_SP, R.color.ink_secondary)
    private val verdictPaint = text(VERDICT_SP, R.color.ink_secondary)
    private val readingPaint = text(11f, R.color.ink).apply { typeface = medium }
    private val legendPaint = text(11.5f, R.color.ink_secondary)

    private val bandFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = color(R.color.surface_pressed) }
    private val trackPaint = Paint().apply { strokeWidth = dp(1f); color = color(R.color.viz_axis) }
    private val averagePaint = Paint().apply { strokeWidth = dp(1.5f); color = color(R.color.ink_tertiary) }
    private val dotFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = color(R.color.viz_series) }
    private val pickedFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = color(R.color.ink) }
    private val gapFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = color(R.color.surface) }
    private val statusFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val rect = RectF()

    private val headHeight = sp(17f)
    private val stripHeight = dp(28f)
    private val readingHeight = sp(13f)
    /** Clear space between a row's heading and its strip, the strip and the reading under it, and rows. */
    private val headGap = dp(8f)
    private val readingGap = dp(5f)
    private val rowGap = dp(22f)
    private val rowHeight = headHeight + headGap + stripHeight + readingGap + readingHeight + rowGap
    private val legendLine = sp(18f)

    fun setData(c: ClubConsistency?, shownSwing: Int?) {
        data = c
        shown = shownSwing
        picked = shownSwing
        dotsWidth = -1
        contentDescription = describe(c)
        requestLayout()
        invalidate()
    }

    private fun describe(c: ClubConsistency?): String {
        if (c == null) return "Consistency, not enough swings yet"
        return "Your last ${c.swings} swings. " + c.rows.joinToString(". ") { row ->
            val average = row.average
            val steadiness = row.steadiness
            if (average == null || steadiness == null) {
                "${row.stat.label}: too few readings"
            } else {
                "${row.stat.label}: ${steadiness.words.lowercase()}, average ${row.stat.words(average)}" +
                    (row.spreadWords?.let { ", give or take ${it.removePrefix("±")}" } ?: "") +
                    (shown?.let { row.readings[it] }?.let { ", this swing ${row.stat.words(it)}" } ?: "")
            }
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val rows = data?.rows?.size ?: 0
        val legend = if (rows == 0) 0f else legendLine * legendLines(w.toFloat())
        setMeasuredDimension(w, resolveSize((rows * rowHeight + legend).toInt(), heightMeasureSpec))
    }

    // --- Where the dots go ---

    private fun stripMiddle(row: Int) = row * rowHeight + headHeight + headGap + stripHeight / 2f

    /** Steps from the average to the edge of the strip: the same for every row, whatever fits them all. */
    private fun span(c: ClubConsistency): Float =
        c.rows.maxOf { row -> c.times.indices.maxOf { abs(row.offAverage(it) ?: 0f) } }.coerceIn(MIN_SPAN, MAX_SPAN)

    private fun halfWidth() = width / 2f - dp(PICKED_R + 1.5f)

    private fun layoutDots(c: ClubConsistency) {
        if (dotsWidth == width) return
        dotsWidth = width
        val span = span(c)
        val apart = dp(DOT_R * 2f + 1f)
        dots = c.rows.flatMapIndexed { r, row ->
            // Dots that would cover each other go above and below the line instead.
            val lastX = FloatArray(LANES.size) { Float.NEGATIVE_INFINITY }
            c.times.indices.mapNotNull { i -> row.offAverage(i)?.let { i to it } }.sortedBy { (_, off) -> off }.map { (i, off) ->
                val x = width / 2f + off.coerceIn(-span, span) / span * halfWidth()
                val lane = LANES.indices.firstOrNull { x - lastX[it] >= apart } ?: LANES.indices.minBy { lastX[it] }
                lastX[lane] = x
                val offScale = if (off > span) 1 else if (off < -span) -1 else 0
                Dot(i, r, x, stripMiddle(r) + LANES[lane] * dp(LANE_DP), offScale)
            }
        }
    }

    // --- Drawing ---

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val c = data ?: return
        layoutDots(c)
        fitHeads(c)
        c.rows.forEachIndexed { r, row -> drawRow(canvas, c, r, row) }
        drawLegend(canvas, c.rows.size * rowHeight)
    }

    /** The longest heading has to fit beside its verdict, however large the phone's text is. */
    private fun fitHeads(c: ClubConsistency) {
        labelPaint.textSize = sp(LABEL_SP)
        valuePaint.textSize = sp(LABEL_SP)
        spreadPaint.textSize = sp(LABEL_SP)
        verdictPaint.textSize = sp(VERDICT_SP)
        val widest = c.rows.maxOf { row ->
            labelPaint.measureText(row.stat.label) + valuePaint.measureText(averageWords(row)) +
                spreadPaint.measureText(row.spreadWords.orEmpty()) + verdictPaint.measureText(verdictWords(row))
        }
        val room = width - dp(LABEL_GAP + SPREAD_GAP + 14f + 11f)
        if (widest <= room) return
        val k = room / widest
        labelPaint.textSize *= k
        valuePaint.textSize *= k
        spreadPaint.textSize *= k
        verdictPaint.textSize *= k
    }

    private fun averageWords(row: ClubConsistency.Row): String = row.average?.let { row.stat.words(it) }.orEmpty()

    private fun verdictWords(row: ClubConsistency.Row) = row.steadiness?.words ?: "Too few readings"

    private fun drawRow(canvas: Canvas, c: ClubConsistency, r: Int, row: ClubConsistency.Row) {
        val baseline = r * rowHeight + sp(12.5f)
        canvas.drawText(row.stat.label, 0f, baseline, labelPaint)
        val average = averageWords(row)
        val averageX = labelPaint.measureText(row.stat.label) + dp(LABEL_GAP)
        canvas.drawText(average, averageX, baseline, valuePaint)
        canvas.drawText(row.spreadWords.orEmpty(), averageX + valuePaint.measureText(average) + dp(SPREAD_GAP), baseline, spreadPaint)
        val verdict = verdictWords(row)
        val verdictX = width - verdictPaint.measureText(verdict)
        canvas.drawText(verdict, verdictX, baseline, verdictPaint)
        row.steadiness?.let {
            statusFill.color = color(if (it == ClubConsistency.Steadiness.STEADY) R.color.status_ok else R.color.status_pending)
            canvas.drawCircle(verdictX - dp(8f), baseline - verdictPaint.textSize * 0.36f, dp(3.5f), statusFill)
        }

        val y = stripMiddle(r)
        val middle = width / 2f
        if (row.steadiness != null) {
            val band = halfWidth() / span(c)
            rect.set(middle - band, y - stripHeight / 2f, middle + band, y + stripHeight / 2f)
            canvas.drawRoundRect(rect, dp(6f), dp(6f), bandFill)
        }
        canvas.drawLine(0f, y, width.toFloat(), y, trackPaint)
        if (row.steadiness == null) return
        canvas.drawLine(middle, y - stripHeight / 2f, middle, y + stripHeight / 2f, averagePaint)

        val own = dots.filter { it.row == r }
        for (d in own) if (d.swing != picked) drawDot(canvas, d, DOT_R, dotFill)
        val d = own.firstOrNull { it.swing == picked } ?: return
        drawDot(canvas, d, PICKED_R, pickedFill)
        val words = row.stat.words(row.readings[d.swing]!!)
        val w = readingPaint.measureText(words)
        canvas.drawText(
            words, (d.x - w / 2f).coerceIn(0f, (width - w).coerceAtLeast(0f)), y + stripHeight / 2f + readingGap + sp(11f), readingPaint
        )
    }

    private fun drawDot(canvas: Canvas, d: Dot, radius: Float, fill: Paint) {
        val r = dp(radius)
        if (d.offScale == 0) {
            canvas.drawCircle(d.x, d.y, r + dp(1.5f), gapFill)
            canvas.drawCircle(d.x, d.y, r, fill)
            return
        }
        // Further out than the strip goes: an arrowhead at its end.
        val way = d.offScale * r
        path.reset()
        path.moveTo(d.x + way, d.y)
        path.lineTo(d.x - way, d.y - r)
        path.lineTo(d.x - way, d.y + r)
        path.close()
        canvas.drawPath(path, fill)
    }

    // --- Legend ---

    private fun legendItems(): List<Pair<Paint, String>> = buildList {
        picked?.let { add(pickedFill to if (it == shown) "This swing" else dateOf(it)) }
        add(dotFill to if (picked == null || picked == shown) "Earlier swings" else "Your other swings")
        add(bandFill to "Within sensor error")
    }

    private fun dateOf(swing: Int): String =
        data?.let { SimpleDateFormat("MMM d, h:mm a", Locale.getDefault()).format(Date(it.times[swing])) }.orEmpty()

    private fun itemWidth(words: String) = dp(14f) + legendPaint.measureText(words)

    /** Lines the legend may need: room for the longest wording, so picking a swing never changes the height. */
    private fun legendLines(width: Float): Int {
        val widest = listOf("Sep 30, 12:00 PM", "Your other swings", "Within sensor error").map { itemWidth(it) }
        return placeLegend(widest, width).last().second + 1
    }

    /** Each item's x and line. */
    private fun placeLegend(widths: List<Float>, width: Float): List<Pair<Float, Int>> {
        var x = 0f
        var line = 0
        return widths.map { w ->
            if (x > 0f && x + w > width) {
                x = 0f
                line++
            }
            (x to line).also { x += w + dp(14f) }
        }
    }

    private fun drawLegend(canvas: Canvas, top: Float) {
        val items = legendItems()
        placeLegend(items.map { itemWidth(it.second) }, width.toFloat()).forEachIndexed { k, (x, line) ->
            val (fill, words) = items[k]
            val baseline = top + legendLine * line + sp(12f)
            val y = baseline - legendPaint.textSize * 0.36f
            if (fill === bandFill) {
                rect.set(x, y - dp(5f), x + dp(10f), y + dp(5f))
                canvas.drawRoundRect(rect, dp(3f), dp(3f), fill)
            } else {
                canvas.drawCircle(x + dp(5f), y, dp(DOT_R), fill)
            }
            canvas.drawText(words, x + dp(14f), baseline, legendPaint)
        }
    }

    // --- Picking a swing out ---

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (data == null) return false
        if (event.actionMasked == MotionEvent.ACTION_UP) {
            val near = dots.minByOrNull { hypot(it.x - event.x, it.y - event.y) }
                ?.takeIf { hypot(it.x - event.x, it.y - event.y) <= dp(TOUCH_DP) }
            // The one already picked, or nowhere near a dot: back to the swing on show.
            picked = near?.swing?.takeIf { it != picked } ?: shown
            invalidate()
            performClick()
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()

    private companion object {
        const val LABEL_SP = 13f
        const val VERDICT_SP = 12f
        const val LABEL_GAP = 10f
        const val SPREAD_GAP = 7f
        const val DOT_R = 4f
        const val PICKED_R = 5.5f
        const val LANE_DP = 8.5f
        val LANES = floatArrayOf(0f, -1f, 1f)
        const val TOUCH_DP = 28f
        /** Never zoomed in past this, so steady swings look steady... */
        const val MIN_SPAN = 2.5f
        /** ...nor out past this, so one wild swing doesn't squash the rest together. */
        const val MAX_SPAN = 6f
    }
}
