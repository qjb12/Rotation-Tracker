package com.example.rotationtracker

import android.graphics.Canvas
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import kotlin.math.hypot

/**
 * Lets a view that draws the clubhead's path be scrubbed on it: drag the clubhead to take the
 * swing back and forth, or tap the path to jump there. Touches anywhere else, and swipes that
 * only start on the path, are left to scroll the page.
 */
class ClubheadDrag(private val view: View, haloColor: Int) {

    /** Told the same things the timeline tells its own. */
    var listener: SwingTimelineView.Listener? = null

    private val density = view.resources.displayMetrics.density
    private val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = haloColor }
    private var scrubber: PathScrubber? = null
    private var timesMs = LongArray(0)
    private var held = false
    private var downX = 0f
    private var downY = 0f

    // Where the path was last drawn: pixels = origin + scale * path, up the screen for y.
    private var originX = 0f
    private var originY = 0f
    private var scale = 0f

    fun setPath(newScrubber: PathScrubber?, times: LongArray) {
        scrubber = newScrubber
        timesMs = times
        held = false
        scale = 0f
    }

    fun placeAt(x: Float, y: Float, pixelsPerUnit: Float) {
        originX = x
        originY = y
        scale = pixelsPerUnit
    }

    /** Behind the clubhead: something to take hold of, stronger while it's held. */
    fun drawHalo(canvas: Canvas, x: Float, y: Float) {
        halo.alpha = if (held) 70 else 32
        canvas.drawCircle(x, y, (if (held) 18f else 12f) * density, halo)
    }

    /** [index]: the sample the club is drawn at. True when the touch is this view's. */
    fun onTouch(event: MotionEvent, index: Int): Boolean {
        val s = scrubber ?: return false
        if (scale <= 0f) return false
        val x = (event.x - originX) / scale
        val y = (originY - event.y) / scale
        val dp = density / scale
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                held = s.grab(x, y, index, dp)
                if (held) {
                    view.parent?.requestDisallowInterceptTouchEvent(true)
                    listener?.onScrubStart()
                    view.invalidate()
                }
                return held || s.tapped(x, y, dp) != null
            }
            MotionEvent.ACTION_MOVE -> if (held && moved(event)) listener?.onScrub(timesMs[s.drag(x, y, dp)])
            MotionEvent.ACTION_UP -> {
                if (!moved(event)) {
                    s.tapped(x, y, dp)?.takeIf { !held }?.let {
                        listener?.onScrubStart()
                        listener?.onScrub(timesMs[it])
                    }
                    view.performClick()
                }
                letGo()
            }
            MotionEvent.ACTION_CANCEL -> letGo()
        }
        return true
    }

    /** Past a tap's wobble; once a drag has begun it stays one. */
    private fun moved(event: MotionEvent): Boolean {
        if (hypot(event.x - downX, event.y - downY) > SLOP_DP * density) downX = Float.NEGATIVE_INFINITY
        return downX == Float.NEGATIVE_INFINITY
    }

    private fun letGo() {
        if (held) view.parent?.requestDisallowInterceptTouchEvent(false)
        held = false
        view.invalidate()
    }

    private companion object {
        const val SLOP_DP = 4f
    }
}
