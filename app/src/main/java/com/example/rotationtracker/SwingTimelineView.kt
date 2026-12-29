package com.example.rotationtracker

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.util.AttributeSet
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat
import kotlin.math.max
import kotlin.math.roundToLong

/**
 * Scrubbable swing timeline: one curve over the capture (hip turn for the hip sensor,
 * club arc for the club sensor; one series, so no legend), the zero line marking
 * address, ringed markers on the key moments, and a playhead. Replaces the plain
 * SeekBar -- drag anywhere on it to scrub.
 *
 * A swing both sensors recorded gets two lanes on one time axis: the club above, the
 * hips below, each on its own scale (degrees of club arc and of hip turn are different
 * sizes) and named at its left. One playhead runs through both, so a moment that comes
 * earlier in one lane than the other is plain to see -- the hips turning back toward the
 * target while the club is still going up, say.
 */
class SwingTimelineView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    interface Listener {
        fun onScrubStart()
        fun onScrub(positionMs: Long)
    }

    /** What the timeline draws: a value per sample and the moments worth marking (sample index to label). */
    class Trace(val timesMs: LongArray, val values: FloatArray, val marks: List<Pair<Int, String>>)

    var listener: Listener? = null

    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = v * density
    private fun sp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)
    private fun color(id: Int) = ContextCompat.getColor(context, id)

    /** One curve, its scale, and where it sits in the view. */
    private inner class Lane(val trace: Trace, seriesColor: Int, val name: String?, val shiftMs: Long) {
        val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(2f)
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
            color = seriesColor
        }
        val areaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = (seriesColor and 0x00FFFFFF) or (0x1A shl 24) }
        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = seriesColor }
        val linePath = Path()
        val areaPath = Path()
        var top = 0f
        var bottom = 0f
        var lo = -1f
        var hi = 1f

        /** Timeline position of this lane's sample [i]: its own time, moved onto the main lane's clock. */
        fun timelineMs(i: Int) = trace.timesMs[i] - shiftMs

        fun y(value: Float) = bottom - (bottom - top) * ((value - lo) / (hi - lo))

        /** This lane's sample showing at timeline time [tMs], or null if it doesn't cover that moment. */
        fun indexAt(tMs: Long): Int? {
            val times = trace.timesMs
            if (times.isEmpty()) return null
            val own = tMs + shiftMs
            if (own < times.first() || own > times.last()) return null
            var lo = 0
            var hi = times.size - 1
            while (lo < hi) {
                val mid = (lo + hi + 1) / 2
                if (times[mid] <= own) lo = mid else hi = mid - 1
            }
            return lo
        }

        fun rebuild() {
            val minV = trace.values.minOrNull() ?: 0f
            val maxV = trace.values.maxOrNull() ?: 0f
            val pad = max((maxV - minV) * 0.12f, 2f)
            lo = minOf(minV, 0f) - pad
            hi = maxOf(maxV, 0f) + pad

            linePath.reset()
            areaPath.reset()
            val zeroY = y(0f)
            // At very high sample rates, plotting one point per horizontal pixel is plenty.
            val step = max(1, trace.values.size / max(1, (plotRight - plotLeft).toInt()))
            var first = true
            var lastX = 0f
            var i = 0
            while (i < trace.values.size) {
                val t = timelineMs(i)
                if (t in 0L..durationMs) {
                    val x = xForTime(t)
                    val yy = y(trace.values[i])
                    if (first) {
                        linePath.moveTo(x, yy)
                        areaPath.moveTo(x, zeroY)
                        areaPath.lineTo(x, yy)
                        first = false
                    } else {
                        linePath.lineTo(x, yy)
                        areaPath.lineTo(x, yy)
                    }
                    lastX = x
                }
                i += step
            }
            if (!first) {
                areaPath.lineTo(lastX, zeroY)
                areaPath.close()
            }
        }
    }

    private var lanes: List<Lane> = emptyList()
    private val main: Lane? get() = lanes.firstOrNull()

    /** Playhead position in ms from the start of the capture. */
    var positionMs: Long = 0L
        set(value) {
            val clamped = value.coerceIn(0L, durationMs)
            if (clamped != field) {
                field = clamped
                invalidate()
            }
        }

    val durationMs: Long get() = main?.trace?.timesMs?.lastOrNull() ?: 0L

    private val seriesColor = color(R.color.viz_series)
    private val hipsColor = color(R.color.viz_hips)
    private val zeroPaint = Paint().apply {
        strokeWidth = dp(1f)
        color = color(R.color.viz_axis)
    }
    private val playheadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = dp(1.5f)
        color = color(R.color.ink)
    }
    private val markerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = color(R.color.ink) }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = color(R.color.surface) }
    private val phaseLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(10f)
        color = color(R.color.ink_secondary)
        textAlign = Paint.Align.CENTER
    }
    private val laneNamePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(9.5f)
        letterSpacing = 0.12f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        color = color(R.color.ink_tertiary)
    }
    private val timePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(10.5f)
        color = color(R.color.ink_tertiary)
        fontFeatureSettings = "tnum"
    }
    private val currentTimePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(10.5f)
        color = color(R.color.ink)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        fontFeatureSettings = "tnum"
        textAlign = Paint.Align.CENTER
    }
    private val emptyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(12f)
        color = color(R.color.ink_tertiary)
        textAlign = Paint.Align.CENTER
    }

    private var pathsValid = false
    private var plotLeft = 0f
    private var plotRight = 0f

    /** Hip turn, marked at takeaway, the top, peak hip speed and (if they got there) max open. */
    fun setSwing(a: SwingAnalysis?) = setTrace(a?.let { hipTrace(it) })

    /** Club arc (+ going back, 0 at address), marked at takeaway, the top, the shaft's turnaround, peak shaft speed and impact. */
    fun setClubSwing(a: ClubSwingAnalysis?) = setTrace(a?.let { clubTrace(it) })

    /**
     * Both sensors' recordings of one swing: the club's lane above, setting the timeline's
     * clock, and the hips' below. [hipOffsetMs]: hip time = club time + it.
     */
    fun setPair(club: ClubSwingAnalysis, hip: SwingAnalysis, hipOffsetMs: Long) {
        lanes = listOf(
            Lane(clubTrace(club), seriesColor, "CLUB", 0L),
            Lane(hipTrace(hip, short = true), hipsColor, "HIPS", hipOffsetMs)
        )
        reset("Swing timeline, club and hips, drag to scrub")
    }

    fun setTrace(newAnalysis: Trace?) {
        lanes = listOfNotNull(newAnalysis?.let { Lane(it, seriesColor, null, 0L) })
        reset(if (newAnalysis == null) "Swing timeline, no swing loaded" else "Swing timeline, drag to scrub")
    }

    private fun reset(description: String) {
        positionMs = 0L
        pathsValid = false
        contentDescription = description
        invalidate()
    }

    private fun hipTrace(a: SwingAnalysis, short: Boolean = false): Trace {
        val p = a.phases
        return Trace(
            a.timesMs, a.turnDeg,
            if (p == null) emptyList() else listOfNotNull(
                p.takeaway to (if (short) "Start" else "Takeaway"),
                p.top to "Top",
                p.peakSpeed?.let { i -> i to (if (short) "Peak" else "Peak speed") },
                p.maxOpen.takeIf { i -> a.turnDeg[i] < -1f }?.let { i -> i to (if (short) "Open" else "Max open") }
            )
        )
    }

    private fun clubTrace(a: ClubSwingAnalysis): Trace {
        val p = a.phases
        return Trace(
            a.timesMs, a.arcDeg,
            if (p == null) emptyList() else listOfNotNull(
                p.takeaway to "Takeaway",
                p.top to "Top",
                p.turnaround.takeIf { it != p.top }?.let { i -> i to "Club turns" },
                p.peakSpeed?.let { i -> i to "Peak speed" },
                p.impact?.let { i -> i to "Impact" }
            )
        )
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        pathsValid = false
    }

    private fun xForTime(tMs: Long): Float {
        val d = durationMs
        return if (d <= 0) plotLeft else plotLeft + (plotRight - plotLeft) * (tMs / d.toFloat())
    }

    /**
     * Lays the lanes out: each gets a strip for its moment labels on top and its curve
     * below; the time labels run along the bottom.
     */
    private fun rebuildPaths() {
        plotLeft = dp(6f)
        plotRight = width - dp(6f)
        val labelRow = dp(16f)
        val gap = dp(6f)
        val areaTop = 0f
        val areaBottom = height - dp(20f)
        val laneHeight = (areaBottom - areaTop - gap * (lanes.size - 1)) / lanes.size
        lanes.forEachIndexed { k, lane ->
            val laneTop = areaTop + k * (laneHeight + gap)
            lane.top = laneTop + labelRow + dp(2f)
            lane.bottom = laneTop + laneHeight
            lane.rebuild()
        }
        pathsValid = true
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val m = main
        if (m == null || m.trace.timesMs.size < 2 || durationMs <= 0) {
            canvas.drawLine(dp(6f), height / 2f, width - dp(6f), height / 2f, zeroPaint)
            canvas.drawText("No swing loaded", width / 2f, height / 2f - dp(8f), emptyPaint)
            return
        }
        if (!pathsValid) rebuildPaths()

        val px = xForTime(positionMs)
        for (lane in lanes) {
            canvas.drawLine(plotLeft, lane.y(0f), plotRight, lane.y(0f), zeroPaint)
            canvas.drawPath(lane.areaPath, lane.areaPaint)
            canvas.drawPath(lane.linePath, lane.linePaint)

            // The lane's name at its left, in the label row; moment labels fit around it.
            val labelBaseline = lane.top - dp(7f)
            var lastLabelRight = Float.NEGATIVE_INFINITY
            lane.name?.let {
                canvas.drawText(it, 0f, labelBaseline, laneNamePaint)
                lastLabelRight = laneNamePaint.measureText(it)
            }
            // Key moments: ringed ink markers, labelled only where the label fits.
            lane.trace.marks.forEach { (index, label) ->
                val t = lane.timelineMs(index)
                if (t !in 0L..durationMs) return@forEach
                val x = xForTime(t)
                val y = lane.y(lane.trace.values[index])
                canvas.drawCircle(x, y, dp(5f), ringPaint)
                canvas.drawCircle(x, y, dp(3f), markerPaint)

                val half = phaseLabelPaint.measureText(label) / 2f
                val labelX = x.coerceIn(half, width - half)
                if (labelX - half > lastLabelRight + dp(6f)) {
                    canvas.drawText(label, labelX, labelBaseline, phaseLabelPaint)
                    lastLabelRight = labelX + half
                }
            }
        }

        // Playhead, through every lane, with a dot where it crosses each curve.
        canvas.drawLine(px, lanes.first().top - dp(2f), px, lanes.last().bottom + dp(2f), playheadPaint)
        for (lane in lanes) {
            val i = lane.indexAt(positionMs) ?: continue
            val py = lane.y(lane.trace.values[i])
            canvas.drawCircle(px, py, dp(6.5f), ringPaint)
            canvas.drawCircle(px, py, dp(4.5f), lane.dotPaint)
        }

        // Time labels: ends in muted ink, the playhead time in full ink; ends hide under it.
        val baseline = height - dp(5f)
        val current = String.format("%.2fs", positionMs / 1000f)
        val currentHalf = currentTimePaint.measureText(current) / 2f
        val currentX = px.coerceIn(currentHalf, width - currentHalf)
        val startLabel = "0.0s"
        val endLabel = String.format("%.1fs", durationMs / 1000f)
        timePaint.textAlign = Paint.Align.LEFT
        if (currentX - currentHalf > timePaint.measureText(startLabel) + dp(8f)) {
            canvas.drawText(startLabel, 0f, baseline, timePaint)
        }
        timePaint.textAlign = Paint.Align.RIGHT
        if (currentX + currentHalf < width - timePaint.measureText(endLabel) - dp(8f)) {
            canvas.drawText(endLabel, width.toFloat(), baseline, timePaint)
        }
        canvas.drawText(current, currentX, baseline, currentTimePaint)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (main == null || durationMs <= 0 || plotRight <= plotLeft) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                listener?.onScrubStart()
                scrubTo(event.x)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                scrubTo(event.x)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                if (event.actionMasked == MotionEvent.ACTION_UP) performClick()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun scrubTo(x: Float) {
        val fraction = ((x - plotLeft) / (plotRight - plotLeft)).coerceIn(0f, 1f)
        positionMs = (fraction * durationMs).roundToLong()
        listener?.onScrub(positionMs)
    }

    override fun performClick(): Boolean = super.performClick()
}
