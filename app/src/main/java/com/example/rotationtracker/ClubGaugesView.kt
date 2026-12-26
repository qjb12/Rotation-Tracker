package com.example.rotationtracker

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The club swing replay: the club around the hands from face-on, inside a degree dial. 6
 * o'clock is where the shaft sat at address; it sweeps back (left, away from the target on
 * the right), up to the top and through. Notches mark the top and impact.
 *
 * The plane, down the line, is [PlaneTraceView]'s, below this.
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

    override val timesMs: LongArray? get() = analysis?.timesMs

    fun setSwing(newAnalysis: ClubSwingAnalysis?) {
        analysis = newAnalysis
        index = 0
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        // The plane, down the line, has its own full-width tracer below (PlaneTraceView).
        drawSwingPanel(canvas, RectF(0f, 0f, width.toFloat(), height.toFloat()))
    }

    /** A swing with a frame to draw in; null (with a message drawn) otherwise. */
    private fun usable(canvas: Canvas, area: RectF): ClubSwingAnalysis? {
        val a = analysis ?: return null
        when (a.quality.frameIssue) {
            ClubSwingAnalysis.FrameIssue.NO_GRAVITY -> drawMessage(canvas, area, "No gravity at address")
            ClubSwingAnalysis.FrameIssue.SHAFT_VERTICAL -> drawMessage(canvas, area, "Shaft upright at address")
            null -> return a.takeIf { it.timesMs.isNotEmpty() }
        }
        return null
    }

    private fun near(a: ClubSwingAnalysis, sample: Int?, windowMs: Long): Boolean {
        if (sample == null) return false
        return abs(a.timesMs[index.coerceIn(0, a.timesMs.size - 1)] - a.timesMs[sample]) <= windowMs
    }

    // --- SWING: face-on ---

    private fun drawSwingPanel(canvas: Canvas, panel: RectF) {
        val a = analysis
        val i = index
        val hasFrame = a != null && a.quality.frameIssue == null && a.timesMs.isNotEmpty()
        val arc = if (hasFrame) a!!.arcDeg.getOrNull(i) else null
        val phases = a?.phases
        val atTop = a != null && near(a, phases?.top, 8L)
        val atImpact = a != null && !atTop && near(a, phases?.impact, 4L)
        val speed = if (a != null && a.timesMs.isNotEmpty()) a.shaftSpeedDps.getOrNull(i) else null
        val caption = when {
            speed != null && speed >= 30f -> String.format("face-on · shaft %,.0f°/s", speed)
            else -> "face-on · target →"
        }
        val area = drawPanel(
            canvas, panel, "SWING",
            arc?.let { String.format("%.0f°", it) } ?: "—",
            24f, caption, atTop || atImpact
        )
        when {
            atTop -> drawTag(canvas, "TOP", panel.right - dp(12f), panel.top + dp(12f))
            atImpact -> drawTag(canvas, "IMPACT", panel.right - dp(12f), panel.top + dp(12f))
        }
        val s = usable(canvas, area) ?: return

        val r = min(area.width(), area.height()) / 2f - dp(2f)
        if (r <= dp(10f)) return
        val cx = area.centerX()
        val cy = area.centerY()
        drawDial(canvas, cx, cy, r)

        // 6 o'clock is the shaft at address. Swept arc from there; clockwise = going back.
        val zero = 90f
        val now = (arc ?: 0f).coerceIn(-360f, 360f)
        if (abs(now) > 0.5f) {
            rect.set(cx - r, cy - r, cx + r, cy + r)
            canvas.drawArc(rect, zero, now, true, wedgePaint)
            canvas.drawArc(rect, zero, now, false, arcPaint)
        }
        if (phases != null) {
            drawNotch(canvas, cx, cy, r, s.arcDeg[phases.top], inkFill)
            phases.impact?.let { drawNotch(canvas, cx, cy, r, s.arcDeg[it], mutedFill) }
        }

        val reach = r * 0.8f
        // Address ghost, as long as the shaft looked face-on then.
        val zeroRad = Math.toRadians(zero.toDouble())
        val ghostLen = reach * faceOnLength(s, 0)
        canvas.drawLine(cx, cy, cx + (cos(zeroRad) * ghostLen).toFloat(), cy + (sin(zeroRad) * ghostLen).toFloat(), ghostPaint)

        // The club now: as long as it looks face-on (shorter when pointing at the camera).
        val rad = Math.toRadians((zero + now).toDouble())
        val len = reach * faceOnLength(s, i)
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
}
