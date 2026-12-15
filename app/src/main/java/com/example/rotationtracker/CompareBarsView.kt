package com.example.rotationtracker

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import androidx.core.content.ContextCompat
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * One metric across players: a row each, always in roster order so a player sits on
 * the same line in every card. Every row carries the player's name and value, so
 * color only backs up identity; it's never the only way to tell players apart.
 * Bars share a zero baseline, which moves in from the left if a value is negative.
 */
class CompareBarsView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    /** [value] is null when this player has nothing measured for the metric. */
    data class Row(val name: String, val color: Int, val value: Float?, val label: String)

    private val density = resources.displayMetrics.density
    private fun sp(value: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, resources.displayMetrics)
    private val rowHeight = 30f * density
    private val barHeight = 12f * density
    private val cornerRadius = 4f * density
    private val gap = 10f * density

    private val namePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.ink_secondary)
        textSize = sp(13f)
    }
    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.ink)
        textSize = sp(13f)
        textAlign = Paint.Align.RIGHT
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        fontFeatureSettings = "tnum"
    }
    private val emptyColor = ContextCompat.getColor(context, R.color.ink_tertiary)
    private val inkColor = valuePaint.color
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val baselinePaint = Paint().apply {
        color = ContextCompat.getColor(context, R.color.viz_axis)
        strokeWidth = 1f * density
    }

    private var rows: List<Row> = emptyList()
    private val barRect = RectF()
    private val barPath = Path()

    fun setRows(newRows: List<Row>) {
        rows = newRows
        contentDescription = newRows.joinToString(", ") { "${it.name} ${it.label}" }
        requestLayout()
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val height = (rows.size * rowHeight).toInt() + paddingTop + paddingBottom
        setMeasuredDimension(getDefaultSize(suggestedMinimumWidth, widthMeasureSpec), resolveSize(height, heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (rows.isEmpty()) return

        val longestName = rows.maxOf { namePaint.measureText(it.name) }
        val nameWidth = min(longestName, width * 0.3f)
        val valueWidth = rows.maxOf { valuePaint.measureText(it.label) }
        val plotLeft = nameWidth + gap
        val plotRight = width - valueWidth - gap
        val plotWidth = plotRight - plotLeft

        val values = rows.mapNotNull { it.value }
        val low = min(0f, values.minOrNull() ?: 0f)
        val high = max(0f, values.maxOrNull() ?: 0f)
        val range = (high - low).takeIf { it > 0f } ?: 1f
        val zeroX = plotLeft + plotWidth * (-low / range)

        rows.forEachIndexed { i, row ->
            val cy = paddingTop + rowHeight * (i + 0.5f)
            val textY = cy - (namePaint.descent() + namePaint.ascent()) / 2f

            val name = TextUtils.ellipsize(row.name, namePaint, nameWidth, TextUtils.TruncateAt.END)
            canvas.drawText(name, 0, name.length, 0f, textY, namePaint)

            valuePaint.color = if (row.value == null) emptyColor else inkColor
            canvas.drawText(row.label, width.toFloat(), textY, valuePaint)

            if (row.value != null && row.value != 0f) {
                val barEnd = zeroX + plotWidth * (row.value / range)
                barRect.set(min(zeroX, barEnd), cy - barHeight / 2f, max(zeroX, barEnd), cy + barHeight / 2f)
                drawBar(canvas, row, abs(barEnd - zeroX))
            }
        }

        val top = paddingTop + (rowHeight - barHeight) / 2f - 2f * density
        val bottom = paddingTop + rows.size * rowHeight - (rowHeight - barHeight) / 2f + 2f * density
        canvas.drawLine(zeroX, top, zeroX, bottom, baselinePaint)
    }

    /** Rounded at the data end only; the baseline end stays flat. */
    private fun drawBar(canvas: Canvas, row: Row, length: Float) {
        val r = min(cornerRadius, length)
        val radii = if ((row.value ?: 0f) >= 0f) {
            floatArrayOf(0f, 0f, r, r, r, r, 0f, 0f)
        } else {
            floatArrayOf(r, r, 0f, 0f, 0f, 0f, r, r)
        }
        barPaint.color = row.color
        barPath.reset()
        barPath.addRoundRect(barRect, radii, Path.Direction.CW)
        canvas.drawPath(barPath, barPaint)
    }
}
