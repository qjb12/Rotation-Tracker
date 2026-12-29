package com.example.rotationtracker

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import androidx.core.graphics.ColorUtils
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The club swing replay from face-on, to scale, like a camera in front of the golfer: the
 * clubhead's path and the hands' ([ClubPath]) from address to impact, over the ground with
 * the ball on it, the target to the right.
 *
 * Coming down, the clubhead's trail is thicker and stronger the faster the shaft swings, and
 * the club is left behind every [GHOST_MS]: where those spread out, it's moving fast. The
 * swing's key moments ([moments]) are numbered on it, and listed under it by whoever shows
 * this view. The follow-through is only dotted: past impact the hands aren't tracked.
 *
 * The clubhead can be dragged along its path to scrub the replay ([ClubheadDrag]).
 *
 * Only what's measured is drawn, so no golfer: nothing says where the arms or shoulders are.
 *
 * A swing with no path (it never came back to impact) falls back to the club's angle around
 * the hands, on a dial. The view down the line is [PlaneTraceView]'s, below this.
 *
 * Everything is mirrored to a right-handed view, so a left-hander's swing reads the
 * same way round.
 */
class ClubGaugesView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : ReplayGaugesView(context, attrs, defStyleAttr) {

    private var analysis: ClubSwingAnalysis? = null
    private var clubPath: ClubPath? = null
    /** Everything drawn, in meters from the ball: along the target line, and up. */
    private val bounds = RectF()
    /** Where the dotted follow-through stops: the shaft level again, past impact. */
    private var throughEnd = 0

    /** The numbered moments, in order: number 1 is the first. Empty without a path to put them on. */
    var moments: List<KeyMoment> = emptyList()
        private set

    /** The hands in it are measured, not modeled. */
    val isMeasured: Boolean get() = clubPath?.measured == true

    /** Dragging the clubhead, or tapping its path, moves the replay. */
    val drag = ClubheadDrag(this, inkColor)

    override val timesMs: LongArray? get() = analysis?.timesMs

    fun setSwing(newAnalysis: ClubSwingAnalysis?) {
        analysis = newAnalysis
        val cp = newAnalysis?.let { ClubPath.of(it) }
        clubPath = cp
        moments = if (cp != null) KeyMoments.of(newAnalysis) else emptyList()
        if (cp != null) fitBounds(newAnalysis, cp)
        drag.setPath(
            cp?.let { PathScrubber(it.headX, it.headZ, it.start, throughEnd, it.turnaround) }, newAnalysis?.timesMs ?: LongArray(0)
        )
        contentDescription = "Swing from face-on: " +
            moments.joinToString(", ") { "${it.name}, ${it.value}" }.ifEmpty { "no path measured" }
        index = 0
        invalidate()
    }

    private fun fitBounds(a: ClubSwingAnalysis, cp: ClubPath) {
        throughEnd = cp.impact
        while (throughEnd + 1 < a.timesMs.size && a.arcDeg[throughEnd] > -90f) throughEnd++
        bounds.setEmpty()
        for (k in cp.start..throughEnd) {
            bounds.left = min(bounds.left, min(cp.headX[k], cp.handsX[k]))
            bounds.right = max(bounds.right, max(cp.headX[k], cp.handsX[k]))
            bounds.top = min(bounds.top, min(cp.headZ[k], cp.handsZ[k]))
            bounds.bottom = max(bounds.bottom, max(cp.headZ[k], cp.handsZ[k]))
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean = drag.onTouch(event, index) || super.onTouchEvent(event)

    override fun performClick(): Boolean = super.performClick()

    // --- Its own paints ---

    private val panelColor = color(R.color.surface_raised)
    private val backColor = color(R.color.ink_tertiary)
    private val slowColor = color(R.color.viz_speed_low)
    private val fastColor = color(R.color.viz_speed_high)

    private fun linePaint(c: Int, widthDp: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(widthDp)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = c
    }

    private val backTrail = linePaint(backColor, 3f)
    /** Under the downswing, so it reads where it crosses the backswing. */
    private val haloTrail = linePaint(panelColor, 8f)
    private val speedTrail = linePaint(slowColor, 3f)
    private val handsBack = linePaint(backColor, 1.5f)
    private val handsDown = linePaint(seriesColor, 1.5f)
    private val estimated = DashPathEffect(floatArrayOf(dp(4f), dp(4f)), 0f)
    private val throughTrail = linePaint(backColor, 1.5f).apply {
        pathEffect = DashPathEffect(floatArrayOf(dp(0.5f), dp(4f)), 0f)
    }
    private val ghostClub = linePaint(seriesColor, 1.25f).apply { alpha = 72 }
    private val leader = linePaint(color(R.color.ink_secondary), 1f)
    private val panelFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = panelColor }
    private val badgeFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = color(R.color.ink_secondary) }
    private val badgeText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(10.5f)
        typeface = labelPaint.typeface
        color = color(R.color.surface)
        textAlign = Paint.Align.CENTER
    }
    private val readoutPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(19f)
        typeface = labelPaint.typeface
        color = inkColor
        fontFeatureSettings = "tnum"
    }
    private val smallPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(10.5f)
        color = color(R.color.ink_tertiary)
    }
    private val legendPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(10.5f)
        color = color(R.color.ink_secondary)
    }
    private val clubNow = linePaint(inkColor, 2.5f)
    private val clubNowFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = inkColor }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val panel = RectF(0f, 0f, width.toFloat(), height.toFloat())
        val a = analysis
        val cp = clubPath
        if (a != null && cp != null) drawFaceOn(canvas, panel, a, cp) else drawDialPanel(canvas, panel)
    }

    private fun near(a: ClubSwingAnalysis, sample: Int?, windowMs: Long): Boolean {
        if (sample == null) return false
        return abs(a.timesMs[index.coerceIn(0, a.timesMs.size - 1)] - a.timesMs[sample]) <= windowMs
    }

    /** The moment the playhead is on, if any, in the panel's corner. */
    private fun drawMomentTag(canvas: Canvas, panel: RectF, a: ClubSwingAnalysis) {
        val p = a.phases
        val tag = when {
            near(a, p?.top, 8L) -> "TOP"
            near(a, p?.turnaround, 8L) -> "CLUB TURNS"
            near(a, p?.impact, 4L) -> "IMPACT"
            else -> return
        }
        drawTag(canvas, tag, panel.right - dp(12f), panel.top + dp(10f))
    }

    // --- The path, to scale ---

    private fun drawFaceOn(canvas: Canvas, panel: RectF, a: ClubSwingAnalysis, cp: ClubPath) {
        val i = index.coerceIn(0, a.timesMs.size - 1)
        val pad = dp(12f)
        canvas.drawRoundRect(panel, dp(14f), dp(14f), panelPaint)

        // Where the club is right now, in words.
        val labelBaseline = panel.top + pad + sp(10f)
        canvas.drawText("FACE-ON", panel.left + pad, labelBaseline, labelPaint)
        drawMomentTag(canvas, panel, a)
        val readouts = listOf(
            KeyMoments.shaftAt(a, i),
            KeyMoments.speedAt(a, i),
            KeyMoments.timeAt(a, i)
        )
        val valueBaseline = labelBaseline + sp(26f)
        val wordsBaseline = valueBaseline + sp(14f)
        val column = (panel.width() - pad * 2) / readouts.size
        readouts.forEachIndexed { k, (value, words) ->
            val x = panel.left + pad + k * column
            canvas.drawText(value, x, valueBaseline, readoutPaint)
            canvas.drawText(words, x, wordsBaseline, smallPaint)
        }

        val legendBaseline = panel.bottom - dp(12f)
        drawLegend(canvas, panel.left + pad, panel.right - pad, legendBaseline)

        // To scale, everything fitted in, with room round it for the numbers.
        val badge = dp(8f)
        val left = panel.left + pad + badge * 2
        val right = panel.right - pad - badge
        val top = wordsBaseline + dp(12f) + badge * 2
        val bottom = legendBaseline - sp(11f) - dp(12f) - badge * 2
        val scale = min((right - left) / bounds.width().coerceAtLeast(0.5f), (bottom - top) / bounds.height().coerceAtLeast(0.5f))
        if (scale <= 0f) return
        val originX = (left + right) / 2f - scale * bounds.centerX()
        val originY = bottom + scale * bounds.top
        drag.placeAt(originX, originY, scale)
        fun sx(x: Float) = originX + scale * x
        fun sy(z: Float) = originY - scale * z
        fun trail(xs: FloatArray, zs: FloatArray, from: Int, to: Int, paint: Paint) {
            if (to <= from) return
            path.reset()
            path.moveTo(sx(xs[from]), sy(zs[from]))
            var k = from + STEP
            while (k < to) {
                path.lineTo(sx(xs[k]), sy(zs[k]))
                k += STEP
            }
            path.lineTo(sx(xs[to]), sy(zs[to]))
            canvas.drawPath(path, paint)
        }

        // The path ends at the ball's middle, a ball's radius off the ground.
        val ballR = dp(4.5f)
        canvas.drawLine(panel.left + pad, sy(0f) + ballR, panel.right - pad, sy(0f) + ballR, hairlinePaint)

        // The club at even steps down from the top, the last of them at impact.
        var t = a.timesMs[cp.impact]
        var k = cp.impact
        while (k > cp.top) {
            canvas.drawLine(sx(cp.handsX[k]), sy(cp.handsZ[k]), sx(cp.headX[k]), sy(cp.headZ[k]), ghostClub)
            t -= GHOST_MS
            while (k > cp.top && a.timesMs[k] > t) k--
        }

        handsBack.pathEffect = if (cp.measured) null else estimated
        handsDown.pathEffect = handsBack.pathEffect
        trail(cp.handsX, cp.handsZ, cp.start, cp.top, handsBack)
        trail(cp.handsX, cp.handsZ, cp.top, cp.impact, handsDown)
        trail(cp.headX, cp.headZ, cp.impact, throughEnd, throughTrail)
        trail(cp.headX, cp.headZ, cp.start, cp.top, backTrail)
        trail(cp.headX, cp.headZ, cp.top, cp.impact, haloTrail)
        drawDownswing(canvas, a, cp, ::sx, ::sy)

        canvas.drawCircle(sx(0f), sy(0f), ballR + dp(1.5f), panelFill)
        canvas.drawCircle(sx(0f), sy(0f), ballR, mutedFill)

        drawBadges(canvas, panel, cp, badge, ::sx, ::sy)
        drawClubNow(canvas, panel, cp, i, ::sx, ::sy)
    }

    /** The clubhead coming down, each bit as thick and strong as the shaft is fast there. */
    private fun drawDownswing(canvas: Canvas, a: ClubSwingAnalysis, cp: ClubPath, sx: (Float) -> Float, sy: (Float) -> Float) {
        val fastest = (cp.top..cp.impact).maxOf { a.shaftSpeedDps[it] }.coerceAtLeast(1f)
        var k = cp.top
        while (k < cp.impact) {
            val next = min(k + STEP, cp.impact)
            setSpeed(a.shaftSpeedDps[k] / fastest)
            canvas.drawLine(sx(cp.headX[k]), sy(cp.headZ[k]), sx(cp.headX[next]), sy(cp.headZ[next]), speedTrail)
            k = next
        }
    }

    private fun setSpeed(share: Float) {
        val s = share.coerceIn(0f, 1f)
        speedTrail.color = ColorUtils.blendARGB(slowColor, fastColor, s)
        speedTrail.strokeWidth = dp(2f + 3.5f * s)
    }

    /**
     * A dot on the path at each key moment, its number just outside it, off the end of the
     * club. Numbers that would land on each other are pushed apart.
     */
    private fun drawBadges(canvas: Canvas, panel: RectF, cp: ClubPath, r: Float, sx: (Float) -> Float, sy: (Float) -> Float) {
        val n = moments.size
        val dotX = FloatArray(n) { sx(cp.headX[moments[it].index]) }
        val dotY = FloatArray(n) { sy(cp.headZ[moments[it].index]) }
        val x = FloatArray(n)
        val y = FloatArray(n)
        for (m in 0 until n) {
            val dx = dotX[m] - sx(cp.handsX[moments[m].index])
            val dy = dotY[m] - sy(cp.handsZ[moments[m].index])
            val len = hypot(dx, dy).coerceAtLeast(1f)
            x[m] = dotX[m] + dx / len * dp(17f)
            y[m] = dotY[m] + dy / len * dp(17f)
        }
        val apart = r * 2 + dp(2f)
        val minX = panel.left + r + dp(2f)
        val maxX = panel.right - r - dp(2f)
        repeat(40) {
            for (p in 0 until n) for (q in p + 1 until n) {
                var dx = x[q] - x[p]
                var dy = y[q] - y[p]
                var d = hypot(dx, dy)
                if (d >= apart) continue
                // Side by side against the panel's edge there's nowhere to go but up and down.
                if (abs(dy) < 1f) dy = if (dotY[q] >= dotY[p]) 1f else -1f
                d = hypot(dx, dy)
                val push = (apart - d).coerceAtLeast(0f) / 2f
                dx /= d
                dy /= d
                x[p] = (x[p] - dx * push).coerceIn(minX, maxX)
                y[p] -= dy * push
                x[q] = (x[q] + dx * push).coerceIn(minX, maxX)
                y[q] += dy * push
            }
            for (m in 0 until n) x[m] = x[m].coerceIn(minX, maxX)
        }
        for (m in 0 until n) canvas.drawLine(dotX[m], dotY[m], x[m], y[m], leader)
        for (m in 0 until n) {
            canvas.drawCircle(dotX[m], dotY[m], dp(4.5f), panelFill)
            canvas.drawCircle(dotX[m], dotY[m], dp(3f), inkFill)
        }
        for (m in 0 until n) {
            canvas.drawCircle(x[m], y[m], r + dp(1.5f), panelFill)
            canvas.drawCircle(x[m], y[m], r, badgeFill)
            canvas.drawText("${m + 1}", x[m], y[m] + sp(3.8f), badgeText)
        }
    }

    /** The club at the playhead; faint past impact, where the hands are only a guess. */
    private fun drawClubNow(canvas: Canvas, panel: RectF, cp: ClubPath, i: Int, sx: (Float) -> Float, sy: (Float) -> Float) {
        val alpha = if (i > cp.impact) 115 else 255
        clubNow.alpha = alpha
        clubNowFill.alpha = alpha
        val hx = sx(cp.handsX[i])
        val hy = sy(cp.handsZ[i])
        val cx = sx(cp.headX[i])
        val cy = sy(cp.headZ[i])
        canvas.save()
        canvas.clipRect(panel)
        drag.drawHalo(canvas, cx, cy)
        canvas.drawLine(hx, hy, cx, cy, clubNow)
        canvas.drawCircle(cx, cy, dp(6.5f), panelFill)
        canvas.drawCircle(cx, cy, dp(5f), clubNowFill)
        canvas.drawCircle(hx, hy, dp(4.5f), panelFill)
        canvas.drawCircle(hx, hy, dp(4.5f), clubNow)
        canvas.restore()
    }

    private fun drawLegend(canvas: Canvas, left: Float, right: Float, baseline: Float) {
        val y = baseline - sp(3.5f)
        val gap = dp(12f)
        var x = left
        fun word(text: String) {
            canvas.drawText(text, x, baseline, legendPaint)
            x += legendPaint.measureText(text)
        }
        canvas.drawLine(x + dp(1.5f), y, x + dp(14f), y, backTrail)
        x += dp(19f)
        word("Back")
        x += gap
        word("Down: slow")
        x += dp(7f)
        val steps = 24
        val step = dp(1.6f)
        for (k in 0 until steps) {
            setSpeed(k / (steps - 1f))
            canvas.drawLine(x, y, x + step, y, speedTrail)
            x += step
        }
        x += dp(7f)
        word("fast")
        x += gap
        canvas.drawLine(x, y, x + dp(14f), y, handsBack)
        x += dp(19f)
        word("Hands")
        val target = "target →"
        val targetX = right - smallPaint.measureText(target)
        // Large text settings can use up the line: the legend matters more.
        if (targetX >= x + dp(6f)) canvas.drawText(target, targetX, baseline, smallPaint)
    }

    // --- No path: the club's angle around the hands ---

    /**
     * The club around the hands inside a degree dial. 6 o'clock is where the shaft sat at
     * address; it sweeps back (left, away from the target on the right), up to the top and
     * through.
     */
    private fun drawDialPanel(canvas: Canvas, panel: RectF) {
        val a = analysis
        val i = index
        val hasFrame = a != null && a.quality.frameIssue == null && a.timesMs.isNotEmpty()
        val arc = if (hasFrame) a!!.arcDeg.getOrNull(i) else null
        val speed = if (a != null && a.timesMs.isNotEmpty()) a.shaftSpeedDps.getOrNull(i) else null
        val caption = when {
            speed != null && speed >= 30f -> String.format("face-on · shaft %,.0f°/s", speed)
            else -> "face-on · target →"
        }
        val area = drawPanel(canvas, panel, "FACE-ON", arc?.let { String.format("%.0f°", it) } ?: "—", 24f, caption, false)
        if (a == null) return
        if (a.timesMs.isNotEmpty()) drawMomentTag(canvas, panel, a)
        when (a.quality.frameIssue) {
            ClubSwingAnalysis.FrameIssue.NO_GRAVITY -> return drawMessage(canvas, area, "No gravity at address")
            ClubSwingAnalysis.FrameIssue.SHAFT_VERTICAL -> return drawMessage(canvas, area, "Shaft upright at address")
            null -> if (a.timesMs.isEmpty()) return
        }

        val r = min(area.width(), area.height()) / 2f - dp(2f)
        if (r <= dp(10f)) return
        val cx = area.centerX()
        val cy = area.centerY()
        drawDial(canvas, cx, cy, r)

        // Swept arc from 6 o'clock; clockwise = going back.
        val zero = 90f
        val now = (arc ?: 0f).coerceIn(-360f, 360f)
        if (abs(now) > 0.5f) {
            rect.set(cx - r, cy - r, cx + r, cy + r)
            canvas.drawArc(rect, zero, now, true, wedgePaint)
            canvas.drawArc(rect, zero, now, false, arcPaint)
        }
        a.phases?.let { p -> drawNotch(canvas, cx, cy, r, a.arcDeg[p.top], inkFill, zero) }

        // The club, as long as it looks face-on (shorter when pointing at the camera).
        val rad = Math.toRadians((zero + now).toDouble())
        val len = r * 0.8f * faceOnLength(a, i)
        val hx = cx + (cos(rad) * len).toFloat()
        val hy = cy + (sin(rad) * len).toFloat()
        canvas.drawLine(cx, cy, hx, hy, bodyStroke)
        canvas.drawCircle(hx, hy, dp(6.5f), bodyFill)
        canvas.drawCircle(hx, hy, dp(5f), inkFill)
        // The hands.
        canvas.drawCircle(cx, cy, dp(4.5f), bodyFill)
        canvas.drawCircle(cx, cy, dp(4.5f), bodyStroke)
    }

    /** How long the shaft looks to a face-on camera, 0..1 of its true length. */
    private fun faceOnLength(a: ClubSwingAnalysis, i: Int): Float {
        val t = a.shaftAlongTarget.getOrNull(i) ?: return 1f
        val u = a.shaftUp.getOrNull(i) ?: return 1f
        return sqrt(t * t + u * u).coerceIn(0.15f, 1f)
    }

    companion object {
        /** Coming down, the club is drawn every this many ms. */
        const val GHOST_MS = 20L
        /** Samples between path points (1 kHz: every 3 ms). */
        private const val STEP = 3
    }
}
