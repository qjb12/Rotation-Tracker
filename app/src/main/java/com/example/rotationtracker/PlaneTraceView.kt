package com.example.rotationtracker

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * The swing down the line, like a tracer on a camera behind the golfer: the clubhead's
 * path ([ClubPath]) from address up to the top (muted) and back down to the ball (the
 * club's colour), the colour changing where the hands start down, with a second mark where
 * the club, lagging them, turns around; over the ground with the ball on it and the
 * golfer's side to the left.
 * The dashed line is the shaft's plane at address, run on up past the hands: a path above
 * it is steeper, below it flatter. The legend carries the measured planes (back, down,
 * address); "Plane" top right is the one the shaft is swinging on at the playhead.
 *
 * The playhead's club is drawn too -- the measured shaft from the hands -- so the
 * replay can be followed round the loop, and its head dragged to scrub it ([ClubheadDrag]).
 */
class PlaneTraceView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = v * density
    private fun sp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)
    private fun color(id: Int) = ContextCompat.getColor(context, id)

    private var analysis: ClubSwingAnalysis? = null
    private var clubPath: ClubPath? = null
    private var index: Int? = null

    /** Dragging the clubhead, or tapping its path, moves the replay. */
    val drag = ClubheadDrag(this, color(R.color.ink))

    private val backColor = color(R.color.ink_tertiary)
    private val downColor = color(R.color.viz_series)
    private val surfaceColor = color(R.color.surface)

    private fun tracePaint(c: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(3f)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = c
    }

    private val backTrace = tracePaint(backColor)
    private val downTrace = tracePaint(downColor)
    /** A surface-coloured halo under the downswing, so it reads where it crosses the backswing. */
    private val haloPaint = tracePaint(surfaceColor).apply { strokeWidth = dp(6f) }
    private val backDot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = backColor }
    private val downDot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = downColor }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = surfaceColor }
    private val addressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.5f)
        color = color(R.color.ink_secondary)
        pathEffect = DashPathEffect(floatArrayOf(dp(5f), dp(4f)), 0f)
    }
    private val groundPaint = Paint().apply {
        strokeWidth = dp(1f)
        color = color(R.color.viz_axis)
    }
    private val ballPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = color(R.color.ink_tertiary) }
    private val shaftPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2f)
        strokeCap = Paint.Cap.ROUND
        color = color(R.color.ink)
    }
    private val inkFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = color(R.color.ink) }
    private val handsStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.5f)
        color = color(R.color.ink)
    }
    private val legendPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(11f)
        color = color(R.color.ink_secondary)
        fontFeatureSettings = "tnum"
    }
    private val markPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(11f)
        color = color(R.color.ink_secondary)
    }
    private val leaderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = dp(1f)
        color = color(R.color.viz_axis)
    }
    private val nowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(12f)
        color = color(R.color.ink)
        fontFeatureSettings = "tnum"
        textAlign = Paint.Align.RIGHT
    }
    private val emptyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(12f)
        color = color(R.color.ink_tertiary)
        textAlign = Paint.Align.CENTER
    }

    private val path = Path()
    private val plot = RectF()

    fun setSwing(a: ClubSwingAnalysis?) {
        analysis = a
        clubPath = a?.let { ClubPath.of(it) }
        drag.setPath(
            // Toward the golfer is left on screen.
            clubPath?.let { cp -> PathScrubber(FloatArray(cp.headY.size) { -cp.headY[it] }, cp.headZ, cp.start, cp.impact, cp.turnaround) },
            a?.timesMs ?: LongArray(0)
        )
        index = null
        contentDescription = describe(a)
        invalidate()
    }

    /** The replay's playhead, on the club recording's clock. */
    fun setPositionMs(tMs: Long) {
        val times = analysis?.timesMs ?: return
        if (times.isEmpty()) return
        var lo = 0
        var hi = times.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (times[mid] <= tMs) lo = mid else hi = mid - 1
        }
        if (lo == index) return
        index = lo
        invalidate()
    }

    /** Whether there's a path to show at all: a frame, and a swing that came back to impact. */
    val hasPath: Boolean get() = clubPath != null

    /** The hands in it are measured, not modeled. */
    val isMeasured: Boolean get() = clubPath?.measured == true

    private fun describe(a: ClubSwingAnalysis?): String {
        val s = a?.summary ?: return "Club path, not measured"
        val parts = listOfNotNull(
            s.addressShaftAngleDeg?.let { "shaft at address ${it.roundToInt()} degrees" },
            s.backswingPlaneDeg?.let { "backswing plane ${it.roundToInt()}" },
            s.downswingPlaneDeg?.let { "downswing plane ${it.roundToInt()}" }
        )
        return "Club path down the line: " + parts.joinToString(", ").ifEmpty { "not measured" }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean = drag.onTouch(event, index ?: 0) || super.onTouchEvent(event)

    override fun performClick(): Boolean = super.performClick()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val a = analysis
        val cp = clubPath
        if (a == null || cp == null) {
            canvas.drawText("No club path — needs a club swing from a still address", width / 2f, height / 2f, emptyPaint)
            return
        }
        val s = a.summary

        // Legend, flowing onto a second line if it must: what each colour is, and its plane.
        fun deg(v: Float?) = v?.let { " ${it.roundToInt()}°" } ?: ""
        val items = listOf(
            Triple("Backswing" + deg(s.backswingPlaneDeg), backDot as Paint?, false),
            Triple("Downswing" + deg(s.downswingPlaneDeg), downDot, false),
            Triple("Address" + deg(s.addressShaftAngleDeg), null, true)
        )
        val lineHeight = sp(16f)
        var baseline = sp(11f)
        var x = 0f
        for ((label, dot, dashed) in items) {
            val swatch = if (dashed) dp(16f) else dp(8f)
            val itemWidth = swatch + dp(5f) + legendPaint.measureText(label)
            if (x > 0f && x + itemWidth > width) {
                x = 0f
                baseline += lineHeight
            }
            val midY = baseline - sp(3.5f)
            if (dashed) canvas.drawLine(x, midY, x + swatch, midY, addressPaint)
            else canvas.drawCircle(x + dp(4f), midY, dp(4f), dot!!)
            canvas.drawText(label, x + swatch + dp(5f), baseline, legendPaint)
            x += itemWidth + dp(14f)
        }

        // The plot: everything from address to impact (hands included) fitted in, ground at the bottom.
        val from = cp.start
        val to = cp.impact
        var minY = 0f
        var maxY = 0f
        var minZ = 0f
        var maxZ = 0f
        for (k in from..to) {
            minY = min(minY, min(cp.headY[k], cp.handsY[k]))
            maxY = max(maxY, max(cp.headY[k], cp.handsY[k]))
            minZ = min(minZ, min(cp.headZ[k], cp.handsZ[k]))
            maxZ = max(maxZ, max(cp.headZ[k], cp.handsZ[k]))
        }
        plot.set(dp(10f), baseline + sp(14f), width - dp(10f), height - dp(8f))
        val spanY = (maxY - minY).coerceAtLeast(0.5f)
        val spanZ = (maxZ - minZ).coerceAtLeast(0.5f)
        val scale = min(plot.width() / spanY, plot.height() / spanZ)
        if (scale <= 0f) return
        // Centred across, sitting on the bottom; toward the golfer is left.
        val left = plot.centerX() + scale * (minY + maxY) / 2f
        val bottom = plot.bottom + scale * minZ
        drag.placeAt(left, bottom, scale)
        fun sx(y: Float) = left - scale * y
        fun sy(z: Float) = bottom - scale * z

        val ground = sy(0f)
        canvas.drawLine(0f, ground, width.toFloat(), ground, groundPaint)

        canvas.save()
        canvas.clipRect(0f, plot.top - sp(6f), width.toFloat(), height.toFloat())

        // Address plane: from the ball up the address shaft, past the hands to the edge.
        val len = sqrt(cp.addressY * cp.addressY + cp.addressZ * cp.addressZ)
        if (len > 0.1f) {
            val far = (width + height).toFloat()
            canvas.drawLine(sx(0f), ground, sx(0f) - far * cp.addressY / len, ground - far * cp.addressZ / len, addressPaint)
        }

        // The tracer: backswing, then the downswing over it.
        tracePath(cp, from, cp.top, ::sx, ::sy)
        canvas.drawPath(path, backTrace)
        tracePath(cp, cp.top, to, ::sx, ::sy)
        canvas.drawPath(path, haloPaint)
        canvas.drawPath(path, downTrace)

        // The ball, on the ground where the path starts and ends.
        val ballR = dp(4.5f)
        canvas.drawCircle(sx(0f), ground - ballR, ballR + dp(1.5f), ringPaint)
        canvas.drawCircle(sx(0f), ground - ballR, ballR, ballPaint)

        drawMarks(canvas, cp, ::sx, ::sy)

        // The club at the playhead.
        val i = index?.coerceIn(0, cp.headY.size - 1)
        if (i != null) {
            val hx = sx(cp.handsY[i])
            val hy = sy(cp.handsZ[i])
            val cx = sx(cp.headY[i])
            val cy = sy(cp.headZ[i])
            drag.drawHalo(canvas, cx, cy)
            canvas.drawLine(hx, hy, cx, cy, shaftPaint)
            canvas.drawCircle(cx, cy, dp(6f), ringPaint)
            canvas.drawCircle(cx, cy, dp(4.5f), if (i in cp.top..cp.impact) downDot else if (i in cp.start..cp.top) backDot else inkFill)
            canvas.drawCircle(hx, hy, dp(4f), ringPaint)
            canvas.drawCircle(hx, hy, dp(4f), handsStroke)
        }
        canvas.restore()

        // The plane the shaft is swinging on right now, while it swings.
        val now = i?.takeIf { it in cp.start..cp.impact }?.let { a.planeDeg[it] }?.takeIf { !it.isNaN() }
        now?.let { canvas.drawText("Plane ${it.roundToInt()}°", width.toFloat(), plot.top + sp(8f), nowPaint) }
    }

    /**
     * Where the hands start down, and where the club turns around: a dot on the path each,
     * named off to the right (the ball's side), clear of the loop between them.
     */
    private fun drawMarks(canvas: Canvas, cp: ClubPath, sx: (Float) -> Float, sy: (Float) -> Float) {
        val marks = if (cp.top == cp.turnaround) listOf(cp.top to "Top")
        else listOf(cp.top to "Top · hands start down", cp.turnaround to "Club turns around")
        val points = marks.map { (i, label) -> Triple(sx(cp.headY[i]), sy(cp.headZ[i]), label) }.sortedBy { it.second }
        val row = sp(15f)
        val widest = points.maxOf { markPaint.measureText(it.third) }
        val labelX = (points.maxOf { it.first } + dp(26f)).coerceAtMost(width - widest)
        // Never up beside the "Plane" readout in the corner.
        var y = max(points.first().second - (if (points.size > 1) row / 2f else 0f), plot.top + sp(8f) + row)
        for ((px, py, label) in points) {
            y = max(y, py - row / 2f)
            canvas.drawLine(px, py, labelX - dp(4f), y, leaderPaint)
            canvas.drawCircle(px, py, dp(5f), ringPaint)
            canvas.drawCircle(px, py, dp(3f), inkFill)
            canvas.drawText(label, labelX, y + sp(4f), markPaint)
            y += row
        }
    }

    /** [path] through the clubhead from sample [from] to [to], every few ms. */
    private fun tracePath(cp: ClubPath, from: Int, to: Int, sx: (Float) -> Float, sy: (Float) -> Float) {
        path.reset()
        path.moveTo(sx(cp.headY[from]), sy(cp.headZ[from]))
        var k = from + STEP
        while (k < to) {
            path.lineTo(sx(cp.headY[k]), sy(cp.headZ[k]))
            k += STEP
        }
        path.lineTo(sx(cp.headY[to]), sy(cp.headZ[to]))
    }

    private companion object {
        /** Samples between path points (1 kHz: every 3 ms). */
        const val STEP = 3
    }
}
