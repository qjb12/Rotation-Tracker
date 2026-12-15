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
 * The club swing replay, built like the hip one: instruments that each show one motion
 * from the camera angle that isolates it.
 *
 *  - SWING (face-on, large): the club around the hands inside a degree dial. 6 o'clock is
 *    the shaft plumb; the club starts from where it sat at address, leaning by the
 *    measured shaft lean (with the rock reading), and sweeps back (left, away from the
 *    target on the right), up to the top and through. Notches mark the top and impact.
 *  - FACE (down the shaft): the clubhead's cross-section, so the face opening and
 *    closing is a plain rotation. 0 = square, as it was soled at address.
 *
 * The plane, down the line, is [PlaneTraceView]'s, below these.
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

    private val sideLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(9.5f)
        color = color(R.color.ink_tertiary)
        textAlign = Paint.Align.CENTER
    }

    fun setSwing(newAnalysis: ClubSwingAnalysis?) {
        analysis = newAnalysis
        index = 0
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val gap = dp(8f)
        val leftWidth = (width - gap) * 0.56f
        val rightLeft = leftWidth + gap

        // The plane, down the line, has its own full-width tracer below (PlaneTraceView).
        drawSwingPanel(canvas, RectF(0f, 0f, leftWidth, height.toFloat()))
        drawFacePanel(canvas, RectF(rightLeft, 0f, width.toFloat(), height.toFloat()))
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
        // Shaft lean at address (hands ahead +), measured against the face with the rock
        // reading: the club is drawn leaning as it really did, not hanging plumb.
        val lean = if (hasFrame) a!!.summary.addressShaftLeanDeg else null
        // Hands against the clubhead now, while the club is near the bottom of its arc.
        val leanNow = if (lean != null && arc != null && abs(arc) <= 30f) lean + arc else null
        val caption = when {
            leanNow != null && abs(leanNow) < 0.5f -> "face-on · shaft straight up"
            leanNow != null -> String.format("face-on · hands %.0f° %s", abs(leanNow), if (leanNow > 0f) "ahead" else "behind")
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

        // 6 o'clock is the shaft plumb; address sits off it by the lean (clockwise = the
        // clubhead behind the hands). Swept arc from address; clockwise = going back.
        val zero = 90f + (lean ?: 0f)
        val now = (arc ?: 0f).coerceIn(-360f, 360f)
        if (abs(now) > 0.5f) {
            rect.set(cx - r, cy - r, cx + r, cy + r)
            canvas.drawArc(rect, zero, now, true, wedgePaint)
            canvas.drawArc(rect, zero, now, false, arcPaint)
        }
        if (phases != null) {
            drawNotch(canvas, cx, cy, r, s.arcDeg[phases.top], inkFill, zeroDeg = zero)
            phases.impact?.let { drawNotch(canvas, cx, cy, r, s.arcDeg[it], mutedFill, zeroDeg = zero) }
        }

        val reach = r * 0.8f
        // Address ghost, leaning as it did, as long as the shaft looked face-on then.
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

    // --- FACE: down the shaft ---

    private fun drawFacePanel(canvas: Canvas, panel: RectF) {
        val a = analysis
        val hasFrame = a != null && a.quality.frameIssue == null && a.timesMs.isNotEmpty()
        val roll = if (hasFrame) a!!.faceRotationDeg.getOrNull(index) else null
        val value = when {
            roll == null -> "—"
            abs(roll) < 1f -> "Square"
            roll > 0f -> String.format("%.0f° open", roll)
            else -> String.format("%.0f° closed", -roll)
        }
        // Value always on its own line under the label, so it doesn't jump rows as it
        // changes width ("Square" vs "12° closed").
        val area = drawPanel(canvas, panel, "FACE", value, 16f, "down the shaft", false)
        val s = usable(canvas, area) ?: return

        val r = min(area.width() * 0.5f, area.height() * 0.5f) - dp(2f)
        if (r <= dp(10f)) return
        val cx = area.centerX()
        val cy = area.centerY() + dp(2f)
        canvas.drawCircle(cx, cy, r, hairlinePaint)
        // Which way is which, on the rim.
        val sideY = cy + sp(3.5f)
        val sideGap = sideLabelPaint.measureText("closed") / 2f + dp(6f)
        if (area.width() / 2f - r > sideGap) {
            canvas.drawText("closed", cx - r - sideGap, sideY, sideLabelPaint)
            canvas.drawText("open", cx + r + sideGap, sideY, sideLabelPaint)
        }

        val angle = (roll ?: 0f).coerceIn(-360f, 360f)
        if (abs(angle) > 0.5f) {
            rect.set(cx - r, cy - r, cx + r, cy + r)
            canvas.drawArc(rect, -90f, angle, true, wedgePaint)
            canvas.drawArc(rect, -90f, angle, false, arcPaint)
        }
        s.phases?.let { p ->
            drawNotch(canvas, cx, cy, r, s.faceRotationDeg[p.top], inkFill)
            p.impact?.let { drawNotch(canvas, cx, cy, r, s.faceRotationDeg[it], mutedFill) }
        }

        val half = r * 0.62f
        drawFace(canvas, cx, cy, half, 0f, ghostPaint, withShaft = false)
        drawFace(canvas, cx, cy, half, angle, bodyStroke, withShaft = true)
    }

    /**
     * The clubhead in cross-section: the face as a line, a tick out of its middle for
     * where it points. Square points up; open turns it clockwise.
     */
    private fun drawFace(canvas: Canvas, cx: Float, cy: Float, half: Float, angleDeg: Float, paint: Paint, withShaft: Boolean) {
        canvas.save()
        canvas.rotate(angleDeg, cx, cy)
        canvas.drawLine(cx - half, cy, cx + half, cy, paint)
        canvas.drawLine(cx, cy, cx, cy - half * 0.55f, paint)
        if (withShaft) {
            canvas.drawCircle(cx, cy + half * 0.18f, dp(3.5f), bodyFill)
            canvas.drawCircle(cx, cy + half * 0.18f, dp(3.5f), paint)
        }
        canvas.restore()
    }
}
