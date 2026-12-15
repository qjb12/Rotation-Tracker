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

/**
 * The hip swing replay: three instruments, each showing exactly one motion from the
 * camera angle that isolates it, so no 3D intuition or color legend is needed.
 *
 *  - TURN (top view, large): the pelvis seen from above inside a degree dial, with
 *    the address position ghosted at 0 and the swept angle filled in. Notches mark
 *    the top of the backswing and the most-open point.
 *  - BEND (down the line): the pelvis axis tilting toward the ball against vertical.
 *  - LEAD HIP (face-on): the hip line against the horizon.
 *
 * Filled dot = lead hip, hollow dot = trail hip, in every view (right-handed golfer).
 * Bend and lead hip are absolute (measured against gravity); turn is relative to
 * address. Values are drawn in each panel so the number sits beside its picture.
 */
class SwingGaugesView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : ReplayGaugesView(context, attrs, defStyleAttr) {

    private var analysis: SwingAnalysis? = null

    override val timesMs: LongArray? get() = analysis?.timesMs

    fun setSwing(newAnalysis: SwingAnalysis?) {
        analysis = newAnalysis
        index = 0
        invalidate()
    }

    // --- Drawing ---

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val gap = dp(8f)
        val leftWidth = (width - gap) * 0.56f
        val rightLeft = leftWidth + gap
        val halfHeight = (height - gap) / 2f

        drawTurnPanel(canvas, RectF(0f, 0f, leftWidth, height.toFloat()))
        drawBendPanel(canvas, RectF(rightLeft, 0f, width.toFloat(), halfHeight))
        drawLeadHipPanel(canvas, RectF(rightLeft, halfHeight + gap, width.toFloat(), height.toFloat()))
    }

    private fun drawTurnPanel(canvas: Canvas, panel: RectF) {
        val a = analysis
        val turn = a?.turnDeg?.getOrNull(index)
        val peak = a?.summary?.peakTurnDeg
        val atTop = turn != null && peak != null && a.quality.swingDetected && abs(turn - peak) <= 1.5f
        val area = drawPanel(
            canvas, panel, "TURN",
            turn?.let { String.format("%.1f°", it) } ?: "—",
            24f, "top view", atTop
        )
        if (atTop) drawTag(canvas, "TOP", panel.right - dp(12f), panel.top + dp(12f))

        val r = min(area.width(), area.height()) / 2f - dp(2f)
        if (r <= dp(10f)) return
        val cx = area.centerX()
        val cy = area.centerY()

        drawDial(canvas, cx, cy, r)

        // Swept angle from address (12 o'clock); clockwise = backswing.
        if (turn != null && abs(turn) > 0.2f) {
            rect.set(cx - r, cy - r, cx + r, cy + r)
            canvas.drawArc(rect, -90f, turn, true, wedgePaint)
            canvas.drawArc(rect, -90f, turn, false, arcPaint)
        }

        // Key-moment notches on the rim.
        val phases = a?.phases
        if (a != null && phases != null) {
            drawNotch(canvas, cx, cy, r, a.turnDeg[phases.top], inkFill)
            if (a.turnDeg[phases.maxOpen] < -1f) drawNotch(canvas, cx, cy, r, a.turnDeg[phases.maxOpen], mutedFill)
        }

        val halfWidth = r * 0.62f
        val halfDepth = r * 0.24f
        // Address ghost.
        rect.set(cx - halfWidth, cy - halfDepth, cx + halfWidth, cy + halfDepth)
        canvas.drawOval(rect, ghostPaint)

        // Pelvis from above: front faces up (toward the ball), lead hip on the left.
        canvas.save()
        canvas.rotate(turn ?: 0f, cx, cy)
        canvas.drawOval(rect, bodyFill)
        canvas.drawOval(rect, bodyStroke)
        canvas.drawLine(cx, cy - halfDepth, cx, cy - halfDepth - r * 0.16f, bodyStroke)
        drawHips(canvas, cx - halfWidth, cy, cx + halfWidth, cy)
        canvas.restore()
    }

    private fun drawBendPanel(canvas: Canvas, panel: RectF) {
        val a = analysis
        val bend = a?.forwardBendDeg?.getOrNull(index)
        val area = drawPanel(canvas, panel, "BEND", bend?.let { String.format("%.0f°", it) } ?: "—", 16f, "down the line", false, compact = true)
        if (a != null && a.forwardBendDeg == null) {
            drawMessage(canvas, area, unavailableMessage(a))
            return
        }

        val length = min(area.height() * 0.95f, area.width() * 0.8f)
        if (length <= dp(10f)) return
        val pivotX = area.centerX() - area.width() * 0.12f
        val pivotY = area.bottom - dp(2f)

        // Ground, the vertical reference, and the ball off to the right.
        canvas.drawLine(pivotX - length * 0.35f, pivotY, pivotX + length * 0.75f, pivotY, hairlinePaint)
        canvas.drawLine(pivotX, pivotY, pivotX, pivotY - length, hairlinePaint)
        canvas.drawCircle(pivotX + length * 0.68f, pivotY - dp(3.5f), dp(3.5f), mutedFill)

        val address = a?.forwardBendDeg?.firstOrNull()
        if (address != null) drawAxis(canvas, pivotX, pivotY, length, address, ghostPaint)

        val angle = bend ?: 0f
        if (abs(angle) > 0.2f) {
            val rr = length * 0.45f
            rect.set(pivotX - rr, pivotY - rr, pivotX + rr, pivotY + rr)
            canvas.drawArc(rect, -90f, angle, true, wedgePaint)
            canvas.drawArc(rect, -90f, angle, false, arcPaint)
        }
        drawAxis(canvas, pivotX, pivotY, length, angle, bodyStroke)
        canvas.drawCircle(pivotX, pivotY, dp(3.5f), inkFill)
    }

    private fun drawLeadHipPanel(canvas: Canvas, panel: RectF) {
        val a = analysis
        val lead = a?.leadHipUpDeg?.getOrNull(index)
        val value = when {
            lead == null -> "—"
            abs(lead) < 0.5f -> "Level"
            lead > 0f -> String.format("▲ %.0f°", lead)
            else -> String.format("▼ %.0f°", -lead)
        }
        val area = drawPanel(canvas, panel, "LEAD HIP", value, 16f, "face-on", false, compact = true)
        if (a != null && a.leadHipUpDeg == null) {
            drawMessage(canvas, area, unavailableMessage(a))
            return
        }

        val halfLength = min(area.width() * 0.42f, area.height() * 1.1f)
        if (halfLength <= dp(10f)) return
        val cx = area.centerX()
        val cy = area.centerY()
        canvas.drawLine(cx - halfLength * 1.15f, cy, cx + halfLength * 1.15f, cy, hairlinePaint)

        val address = a?.leadHipUpDeg?.firstOrNull()
        if (address != null) drawHipLine(canvas, cx, cy, halfLength, address, ghostPaint, withHips = false)

        val angle = lead ?: 0f
        if (abs(angle) > 0.2f) {
            // Arc on the lead (right) side, between horizon and hip line.
            val rr = halfLength * 0.6f
            rect.set(cx - rr, cy - rr, cx + rr, cy + rr)
            canvas.drawArc(rect, 0f, -angle, true, wedgePaint)
            canvas.drawArc(rect, 0f, -angle, false, arcPaint)
        }
        drawHipLine(canvas, cx, cy, halfLength, angle, bodyStroke, withHips = true)
    }

    // --- Pieces ---

    /** Face-on, the lead hip is on the screen's right; positive = lead hip raised. */
    private fun drawHipLine(canvas: Canvas, cx: Float, cy: Float, half: Float, leadUpDeg: Float, paint: Paint, withHips: Boolean) {
        val rad = Math.toRadians(-leadUpDeg.toDouble())
        val dx = (cos(rad) * half).toFloat()
        val dy = (sin(rad) * half).toFloat()
        canvas.drawLine(cx - dx, cy - dy, cx + dx, cy + dy, paint)
        if (withHips) drawHips(canvas, cx + dx, cy + dy, cx - dx, cy - dy)
    }

    /** Down the line, the ball is to the right; positive bend tips the axis toward it. */
    private fun drawAxis(canvas: Canvas, px: Float, py: Float, length: Float, bendDeg: Float, paint: Paint) {
        val rad = Math.toRadians(bendDeg.toDouble())
        canvas.drawLine(px, py, px + (sin(rad) * length).toFloat(), py - (cos(rad) * length).toFloat(), paint)
    }

    /** Filled = lead hip, hollow = trail hip. */
    private fun drawHips(canvas: Canvas, leadX: Float, leadY: Float, trailX: Float, trailY: Float) {
        val radius = dp(4.5f)
        canvas.drawCircle(leadX, leadY, radius, inkFill)
        canvas.drawCircle(trailX, trailY, radius, bodyFill)
        canvas.drawCircle(trailX, trailY, radius, bodyStroke)
    }

    private fun unavailableMessage(a: SwingAnalysis) =
        if (a.quality.postureIssue == SwingAnalysis.PostureIssue.NO_GRAVITY) "No gravity in data" else "Check sensor mount"
}
