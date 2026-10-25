package com.example.rotationtracker

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Renders a recorded IMU orientation trace as a flat hip-belt silhouette, shown from
 * two fixed, orthographic vantage points side by side instead of one free-roaming
 * oblique camera -- each view isolates a different motion so it doesn't take any
 * vector/3D intuition to read:
 *
 *  - OVERHEAD (looking straight down): turn shows as the whole oval visibly
 *    spinning, with a fading trace of the right hip's swept path.
 *  - DOWN THE LINE (looking straight down the target line): the belt is edge-on at
 *    rest, so pitch shows as it puffing into a thin oval, and lateral tilt shows as
 *    the two hip dots splitting apart vertically.
 *
 * The belt is a flat plane with one red face and one blue face, like a coin -- each
 * panel shows whichever single face is currently oriented toward that panel's camera
 * (never a 50/50 mix), so color tells you which side of the hips is tipped toward you.
 *
 * Purely rotational -- there's no notion of position/translation here by design.
 */
class ImuTraceView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    // Model: a flat ellipse in the local XZ-plane standing in for the hip belt --
    // wide left-right (X), shallow front-back (Z), no vertical extent (Y).
    private val beltHalfWidth = 1f
    private val beltHalfDepth = 0.42f
    private val outlinePointCount = 32
    private val beltOutline: Array<FloatArray> = Array(outlinePointCount) { i ->
        val angle = 2f * Math.PI.toFloat() * i / outlinePointCount
        floatArrayOf(beltHalfWidth * cos(angle), 0f, beltHalfDepth * sin(angle))
    }

    private val leftHipLocal = floatArrayOf(-beltHalfWidth, 0f, 0f)
    private val rightHipLocal = floatArrayOf(beltHalfWidth, 0f, 0f)
    private val frontMarkerLocal = floatArrayOf(0f, 0f, beltHalfDepth * 1.6f)
    private val centerLocal = floatArrayOf(0f, 0f, 0f)

    private fun themeColor(resId: Int) = ContextCompat.getColor(context, resId)

    private val density = resources.displayMetrics.density
    private val panelGap = 6f * density
    private val panelCorner = 12f * density

    private val labelPaint = Paint().apply {
        textSize = 26f
        textAlign = Paint.Align.CENTER
        color = themeColor(R.color.replay_label)
        letterSpacing = 0.12f
        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        isAntiAlias = true
    }
    private val panelPaint = Paint().apply {
        style = Paint.Style.FILL
        color = themeColor(R.color.replay_panel)
        isAntiAlias = true
    }
    private val levelLinePaint = Paint().apply {
        strokeWidth = 1.5f
        color = themeColor(R.color.replay_level_line)
        pathEffect = android.graphics.DashPathEffect(floatArrayOf(8f, 8f), 0f)
    }
    private val redFacePaint = Paint().apply {
        style = Paint.Style.FILL
        color = themeColor(R.color.replay_face_red)
        isAntiAlias = true
    }
    private val blueFacePaint = Paint().apply {
        style = Paint.Style.FILL
        color = themeColor(R.color.replay_face_blue)
        isAntiAlias = true
    }
    private val beltStrokePaint = Paint().apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
        color = themeColor(R.color.replay_belt_stroke)
        isAntiAlias = true
    }
    private val forwardLinePaint = Paint().apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
        strokeCap = Paint.Cap.ROUND
        color = themeColor(R.color.replay_forward_line)
        isAntiAlias = true
    }
    private val leftHipPaint = Paint().apply { color = themeColor(R.color.replay_hip_left); isAntiAlias = true }
    private val rightHipPaint = Paint().apply { color = themeColor(R.color.replay_hip_right); isAntiAlias = true }
    private val tracePaint = Paint().apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
        strokeJoin = Paint.Join.ROUND
        color = themeColor(R.color.replay_hip_right)
        alpha = 110
        isAntiAlias = true
    }
    private val emptyPaint = Paint().apply {
        color = themeColor(R.color.replay_label)
        textSize = 32f
        textAlign = Paint.Align.CENTER
        isAntiAlias = true
    }

    private var samples: List<ImuSample> = emptyList()
    private var matrices: List<FloatArray> = emptyList()
    private var currentIndex = 0
    private var peakTurnDeg = 0f

    fun setTrace(samples: List<ImuSample>, matrices: List<FloatArray>) {
        this.samples = samples
        this.matrices = matrices
        currentIndex = 0
        // Turn is angles[1] for this model (see currentEulerDeg/MainActivity.seekTo) --
        // its highest value across the whole swing is the deepest part of the
        // backswing, computed once per trace so callers don't have to re-scan it.
        peakTurnDeg = matrices.maxOfOrNull { OrientationEstimator.eulerAnglesDeg(it)[1] } ?: 0f
        invalidate()
    }

    fun totalDurationMs(): Long = samples.lastOrNull()?.tMs ?: 0L

    fun peakTurnDeg(): Float = peakTurnDeg

    fun currentEulerDeg(): FloatArray =
        if (matrices.isEmpty()) floatArrayOf(0f, 0f, 0f) else OrientationEstimator.eulerAnglesDeg(matrices[currentIndex])

    fun seekTo(tMs: Long) {
        if (samples.isEmpty()) return
        var lo = 0
        var hi = samples.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (samples[mid].tMs <= tMs) lo = mid else hi = mid - 1
        }
        currentIndex = lo
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        if (matrices.isEmpty()) {
            canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), panelCorner, panelCorner, panelPaint)
            canvas.drawText("No swing recorded yet", width / 2f, height / 2f, emptyPaint)
            return
        }

        val labelHeight = 40f
        val halfWidth = width / 2f
        val panelHeight = height - labelHeight
        val pixelsPerUnit = min(halfWidth, panelHeight) / 2f * 0.8f

        val overheadCx = halfWidth / 2f
        val lineCx = halfWidth + halfWidth / 2f
        val panelCy = labelHeight + panelHeight / 2f

        canvas.drawText("OVERHEAD", overheadCx, labelHeight * 0.65f, labelPaint)
        canvas.drawText("DOWN THE LINE", lineCx, labelHeight * 0.65f, labelPaint)
        // Two soft tiles instead of a divider line, so each vantage point reads as its own panel.
        val panelTop = labelHeight + 4f
        val panelBottom = height.toFloat()
        canvas.drawRoundRect(0f, panelTop, halfWidth - panelGap / 2f, panelBottom, panelCorner, panelCorner, panelPaint)
        canvas.drawRoundRect(halfWidth + panelGap / 2f, panelTop, width.toFloat(), panelBottom, panelCorner, panelCorner, panelPaint)

        val r = matrices[currentIndex]
        drawOverheadPanel(canvas, r, overheadCx, panelCy, pixelsPerUnit)
        drawDownTheLinePanel(canvas, r, lineCx, panelCy, pixelsPerUnit)
    }

    // Looking straight down: plot (X, Z) -- turn shows as the oval itself rotating.
    private fun drawOverheadPanel(canvas: Canvas, r: FloatArray, cx: Float, cy: Float, scale: Float) {
        drawTurnTrace(canvas, cx, cy, scale)

        val projector = { v: FloatArray -> projectOverhead(rotate(r, v), cx, cy, scale) }
        // World Y-component of the belt's normal: looking straight down, this face is
        // toward the camera whenever it's >= 0. A real swing's pitch/tilt stay well
        // under 90 deg, so this reads as solid red almost the entire time.
        drawBelt(canvas, projector, faceColor(r[4]))

        val center = projector(centerLocal)
        val front = projector(frontMarkerLocal)
        canvas.drawLine(center[0], center[1], front[0], front[1], forwardLinePaint)

        canvas.drawCircle(projector(leftHipLocal)[0], projector(leftHipLocal)[1], 10f, leftHipPaint)
        canvas.drawCircle(projector(rightHipLocal)[0], projector(rightHipLocal)[1], 10f, rightHipPaint)
    }

    /** Fading trace of the right hip's swept path so far, from the start of the swing to now. */
    private fun drawTurnTrace(canvas: Canvas, cx: Float, cy: Float, scale: Float) {
        if (currentIndex < 1) return
        val path = Path()
        for (i in 0..currentIndex) {
            val p = projectOverhead(rotate(matrices[i], rightHipLocal), cx, cy, scale)
            if (i == 0) path.moveTo(p[0], p[1]) else path.lineTo(p[0], p[1])
        }
        canvas.drawPath(path, tracePaint)
    }

    // Looking straight down the target line: plot (X, Y) -- the belt is edge-on at
    // rest (no Y extent), so pitch puffs it into an oval and lateral tilt splits the
    // hip dots.
    private fun drawDownTheLinePanel(canvas: Canvas, r: FloatArray, cx: Float, cy: Float, scale: Float) {
        canvas.drawLine(cx - scale * 1.15f, cy, cx + scale * 1.15f, cy, levelLinePaint)

        val projector = { v: FloatArray -> projectDownTheLine(rotate(r, v), cx, cy, scale) }
        // World Z-component of the belt's normal: at rest this is exactly 0 (the belt
        // is edge-on to this camera), and tips toward whichever face's normal swings
        // around to point down the line as pitch/tilt increase.
        drawBelt(canvas, projector, faceColor(r[7]))

        canvas.drawCircle(projector(leftHipLocal)[0], projector(leftHipLocal)[1], 10f, leftHipPaint)
        canvas.drawCircle(projector(rightHipLocal)[0], projector(rightHipLocal)[1], 10f, rightHipPaint)
    }

    /** Red if the belt's current face-normal component along the camera's view axis is
     *  pointing toward that camera, otherwise blue -- the belt is a flat plane, so only
     *  one face is ever visible from a given camera at a time, never a 50/50 mix. */
    private fun faceColor(normalComponentTowardCamera: Float): Paint =
        if (normalComponentTowardCamera >= 0f) redFacePaint else blueFacePaint

    private fun drawBelt(canvas: Canvas, projector: (FloatArray) -> FloatArray, fillPaint: Paint) {
        val path = beltPath(projector)
        canvas.drawPath(path, fillPaint)
        canvas.drawPath(path, beltStrokePaint)
    }

    private fun beltPath(projector: (FloatArray) -> FloatArray): Path {
        val path = Path()
        val projected = beltOutline.map(projector)
        path.moveTo(projected[0][0], projected[0][1])
        for (i in 1 until projected.size) path.lineTo(projected[i][0], projected[i][1])
        path.close()
        return path
    }

    private fun rotate(r: FloatArray, v: FloatArray) = floatArrayOf(
        r[0] * v[0] + r[1] * v[1] + r[2] * v[2],
        r[3] * v[0] + r[4] * v[1] + r[5] * v[2],
        r[6] * v[0] + r[7] * v[1] + r[8] * v[2]
    )

    /** Orthographic top-down: discard Y (height), plot X and Z (negated so "front" reads up). */
    private fun projectOverhead(rotated: FloatArray, cx: Float, cy: Float, scale: Float) = floatArrayOf(
        cx + rotated[0] * scale,
        cy - rotated[2] * scale
    )

    /** Orthographic down-the-line: discard Z (depth, the view axis), plot X and Y. */
    private fun projectDownTheLine(rotated: FloatArray, cx: Float, cy: Float, scale: Float) = floatArrayOf(
        cx + rotated[0] * scale,
        cy - rotated[1] * scale
    )
}
