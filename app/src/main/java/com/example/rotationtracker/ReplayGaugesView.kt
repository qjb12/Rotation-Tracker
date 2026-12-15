package com.example.rotationtracker

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import androidx.core.content.ContextCompat
import kotlin.math.cos
import kotlin.math.sin

/**
 * What the replay instruments share, hip or club: playback by time, and the look of
 * a panel -- a raised tile with a spaced-out label, the value beside its picture and a
 * caption naming the camera angle. Subclasses draw the pictures.
 */
abstract class ReplayGaugesView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    protected val density = resources.displayMetrics.density
    protected fun dp(v: Float) = v * density
    protected fun sp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)
    protected fun color(id: Int) = ContextCompat.getColor(context, id)

    /** Sample on show. */
    protected var index = 0

    /** Sample times of the swing on show; null with none loaded. */
    protected abstract val timesMs: LongArray?

    protected val inkColor = color(R.color.ink)
    protected val seriesColor = color(R.color.viz_series)
    protected val surfaceColor = color(R.color.surface)

    protected val panelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = color(R.color.surface_raised) }
    protected val hairlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
        color = color(R.color.viz_axis)
    }
    protected val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.25f)
        strokeCap = Paint.Cap.ROUND
        color = color(R.color.viz_axis)
    }
    protected val ghostPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.25f)
        strokeCap = Paint.Cap.ROUND
        color = color(R.color.ink_tertiary)
    }
    protected val bodyStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2.5f)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = inkColor
    }
    protected val bodyFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = surfaceColor }
    protected val inkFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = inkColor }
    protected val mutedFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = color(R.color.ink_tertiary) }
    protected val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(3f)
        strokeCap = Paint.Cap.ROUND
        color = seriesColor
    }
    protected val wedgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = (seriesColor and 0x00FFFFFF) or (0x1F shl 24)
    }

    /**
     * The colour the movement is drawn in. Alone, every sensor uses the series green; with
     * both sensors on screen the hips take their own colour, the same as on the timeline.
     */
    fun setSeriesColor(c: Int) {
        arcPaint.color = c
        wedgePaint.color = (c and 0x00FFFFFF) or (0x1F shl 24)
        invalidate()
    }
    protected val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(10.5f)
        letterSpacing = 0.14f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        color = color(R.color.ink_tertiary)
    }
    protected val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        color = inkColor
    }
    protected val captionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(10.5f)
        color = color(R.color.ink_tertiary)
        textAlign = Paint.Align.CENTER
    }
    protected val messagePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(11.5f)
        color = color(R.color.ink_secondary)
        textAlign = Paint.Align.CENTER
    }
    protected val tagPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = inkColor }
    protected val tagTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(9.5f)
        letterSpacing = 0.1f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        color = color(R.color.on_ink)
        textAlign = Paint.Align.CENTER
    }

    protected val rect = RectF()
    protected val path = Path()

    // --- Playback (driven by MainActivity) ---

    fun totalDurationMs(): Long = timesMs?.lastOrNull() ?: 0L

    /** Shows the last sample at or before [tMs]. */
    fun seekTo(tMs: Long) {
        val times = timesMs ?: return
        if (times.isEmpty()) return
        var lo = 0
        var hi = times.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (times[mid] <= tMs) lo = mid else hi = mid - 1
        }
        if (lo != index) {
            index = lo
            invalidate()
        }
    }

    /** Time of the next/previous distinct timestamp, for frame stepping. */
    fun neighbourTimeMs(direction: Int): Long? {
        val times = timesMs ?: return null
        if (times.isEmpty()) return null
        val current = times[index.coerceIn(0, times.size - 1)]
        return if (direction > 0) {
            times.firstOrNull { it > current }
        } else {
            var i = index.coerceIn(0, times.size - 1)
            while (i > 0 && times[i] >= current) i--
            if (times[i] < current) times[i] else null
        }
    }

    // --- Pieces ---

    /**
     * Panel tile + header; returns the gauge area below the header. A big panel
     * stacks label over value; small panels put them on one row ([compact]) so the
     * gauge keeps most of the height.
     */
    protected fun drawPanel(
        canvas: Canvas,
        panel: RectF,
        label: String,
        value: String,
        valueSize: Float,
        caption: String,
        bold: Boolean,
        compact: Boolean = false
    ): RectF {
        canvas.drawRoundRect(panel, dp(14f), dp(14f), panelPaint)
        val pad = dp(12f)
        valuePaint.textSize = sp(valueSize)
        valuePaint.isFakeBoldText = bold

        // One-row header only when label + value genuinely fit side by side (narrow
        // phones fall back to stacking rather than letting them collide).
        val fitsOnOneRow = labelPaint.measureText(label) + valuePaint.measureText(value) + dp(10f) <= panel.width() - pad * 2
        val headerBottom: Float
        if (compact && fitsOnOneRow) {
            val baseline = panel.top + pad + sp(valueSize) * 0.85f
            canvas.drawText(label, panel.left + pad, baseline, labelPaint)
            valuePaint.textAlign = Paint.Align.RIGHT
            canvas.drawText(value, panel.right - pad, baseline, valuePaint)
            valuePaint.textAlign = Paint.Align.LEFT
            headerBottom = baseline + dp(8f)
        } else {
            val labelBaseline = panel.top + pad + sp(10f)
            canvas.drawText(label, panel.left + pad, labelBaseline, labelPaint)
            val valueBaseline = labelBaseline + dp(6f) + sp(valueSize)
            canvas.drawText(value, panel.left + pad, valueBaseline, valuePaint)
            headerBottom = valueBaseline + dp(8f)
        }

        val captionBaseline = panel.bottom - dp(9f)
        canvas.drawText(caption, panel.centerX(), captionBaseline, captionPaint)

        return RectF(panel.left + pad, headerBottom, panel.right - pad, captionBaseline - sp(11f) - dp(4f))
    }

    /**
     * A triangle on a dial's rim pointing in at [angleDeg], measured clockwise from
     * [zeroDeg] (canvas degrees; -90 = 12 o'clock).
     */
    protected fun drawNotch(canvas: Canvas, cx: Float, cy: Float, r: Float, angleDeg: Float, paint: Paint, zeroDeg: Float = -90f) {
        val rad = Math.toRadians((angleDeg + zeroDeg).toDouble())
        val c = cos(rad).toFloat()
        val s = sin(rad).toFloat()
        val tipR = r - dp(9f)
        val baseR = r + dp(1f)
        val half = dp(4f)
        path.reset()
        path.moveTo(cx + c * tipR, cy + s * tipR)
        path.lineTo(cx + c * baseR - s * half, cy + s * baseR + c * half)
        path.lineTo(cx + c * baseR + s * half, cy + s * baseR - c * half)
        path.close()
        canvas.drawPath(path, paint)
    }

    /** A dial ring with a tick every 15 deg, longer every 45. */
    protected fun drawDial(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        canvas.drawCircle(cx, cy, r, hairlinePaint)
        for (i in 0 until 24) {
            val angle = Math.toRadians(i * 15.0 - 90.0)
            val len = if (i % 3 == 0) dp(7f) else dp(4f)
            val c = cos(angle).toFloat()
            val s = sin(angle).toFloat()
            canvas.drawLine(cx + c * r, cy + s * r, cx + c * (r - len), cy + s * (r - len), tickPaint)
        }
    }

    protected fun drawTag(canvas: Canvas, text: String, right: Float, top: Float) {
        val w = tagTextPaint.measureText(text) + dp(12f)
        val h = dp(18f)
        rect.set(right - w, top, right, top + h)
        canvas.drawRoundRect(rect, h / 2f, h / 2f, tagPaint)
        canvas.drawText(text, rect.centerX(), rect.centerY() + sp(3.4f), tagTextPaint)
    }

    protected fun drawMessage(canvas: Canvas, area: RectF, text: String) {
        canvas.drawText(text, area.centerX(), area.centerY() + sp(4f), messagePaint)
    }
}
