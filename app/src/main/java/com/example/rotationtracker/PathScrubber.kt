package com.example.rotationtracker

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

/**
 * Slides the clubhead along its path under a finger, like a bead on a wire: it goes to where
 * the wire is nearest the finger, but only by sliding there, never by leaving it. The backswing
 * and downswing run close together, and however near the finger gets to the other one, the
 * only way onto it is round the top.
 *
 * Where the path folds back on itself, as at the top, sliding up to the fold and pulling back
 * carries on over it, whichever way the club was being taken.
 *
 * A finger that cuts a corner leaves the club behind; it then catches up, on the same stretch
 * of path: between folds, and never across [turn], where the club itself turns round.
 *
 * [xs] and [ys] are the path as seen, in meters; the path runs from sample [first] and is
 * drawn as far as [shownLast]. Constants named "DP" are that many dp, turned into meters by
 * the size of a dp given with each touch.
 */
class PathScrubber(
    private val xs: FloatArray, private val ys: FloatArray,
    private val first: Int, private val shownLast: Int, turn: Int
) {
    /** How far along the path each sample is. */
    private val along = FloatArray(xs.size).also {
        for (i in first + 1 until xs.size) it[i] = it[i - 1] + hypot(xs[i] - xs[i - 1], ys[i] - ys[i - 1])
    }

    /** Where the path folds back on itself as seen, the sharpest point of each fold. */
    private val folds: List<Int> = buildList {
        var before = first
        var after = first
        var sharpest = Float.MAX_VALUE
        for (i in first..shownLast) {
            while (before < i && along[i] - along[before + 1] >= FOLD_ARM) before++
            while (after < shownLast && along[after] - along[i] < FOLD_ARM) after++
            val whole = along[i] - along[before] >= FOLD_ARM && along[after] - along[i] >= FOLD_ARM
            // Straight on, the two arms' ends are two arms apart; folded flat, together.
            val apart = if (whole) hypot(xs[before] - xs[after], ys[before] - ys[after]) else Float.MAX_VALUE
            if (apart > FOLD_ARM) {
                sharpest = Float.MAX_VALUE
            } else if (apart < sharpest) {
                if (sharpest != Float.MAX_VALUE) removeAt(size - 1)
                add(i)
                sharpest = apart
            }
        }
    }

    /** Where one stretch of the path ends and the next begins. */
    private val joins = (folds + turn).sorted()

    /** The fold where the club turns round, if that looks like one. */
    private val top = folds.minByOrNull { abs(along[it] - along[turn]) }?.takeIf { abs(along[it] - along[turn]) <= TOP_ARM }

    private var at = first
    /** Where this drag's wire stops: the drawn end, unless the club was taken hold of past it. */
    private var end = shownLast
    /** The way the club is being taken through the swing: 1 forward, -1 back. */
    private var way = 1
    /** It has really been taken that way, not just picked up. */
    private var going = false
    /** The furthest along it has got that way. */
    private var furthest = 0f
    /** From the clubhead to the finger, kept while dragging so the club doesn't jump to it. */
    private var offX = 0f
    private var offY = 0f

    private fun away(i: Int, x: Float, y: Float) = hypot(xs[i] - x, ys[i] - y)

    /** Takes hold of the club, now at sample [index], if the finger is near enough to its head. */
    fun grab(x: Float, y: Float, index: Int, dp: Float): Boolean {
        val i = index.coerceIn(0, xs.size - 1)
        if (away(i, x, y) > GRAB_DP * dp) return false
        at = i.coerceAtLeast(first)
        end = if (at > shownLast) xs.size - 1 else shownLast
        offX = x - xs[i]
        offY = y - ys[i]
        way = 1
        // Picked up right on a fold, pulling away from it carries on forward.
        going = folds.any { abs(along[it] - along[at]) <= START_DP * dp }
        furthest = along[at]
        return true
    }

    /** The sample for the finger's new place. */
    fun drag(fingerX: Float, fingerY: Float, dp: Float): Int {
        val x = fingerX - offX
        val y = fingerY - offY
        val ahead = slide(at, way, x, y, dp)
        val behind = slide(at, -way, x, y, dp)
        val fold = if (going) foldAhead(dp) else null
        at = when {
            away(ahead, x, y) <= away(behind, x, y) -> if (ahead == at) offTheTop(x, y, dp) else ahead
            // Pulled back at a fold: over it, not back the way it came.
            fold != null -> slide(fold, way, x, y, dp).let { if (it == fold) offTheTop(x, y, dp) else it }
            else -> behind
        }

        if (away(at, x, y) > LOST_DP * dp) at = nearestOnStretch(x, y)

        val gone = (along[at] - furthest) * way
        if (gone > 0f) {
            if (gone > START_DP * dp) going = true
            if (going) furthest = along[at]
        } else if (gone < -REVERSE_DP * dp && folds.none { abs(along[it] - along[at]) <= zone(it, dp) }) {
            way = -way
            going = true
            furthest = along[at]
        }
        return at
    }

    /** From sample [from], along the path one way for as long as that gets nearer the finger. */
    private fun slide(from: Int, step: Int, x: Float, y: Float, dp: Float): Int {
        var best = from
        var nearest = away(from, x, y)
        var i = from + step
        while (i in first..end) {
            val d = away(i, x, y)
            if (d < nearest) {
                nearest = d
                best = i
            } else if (d > nearest + BUMP_DP * dp) {
                break
            }
            // Back over a fold it has just come round only if the finger truly leads there.
            if (step != way && i in folds && d > nearest + dp) break
            i += step
        }
        return best
    }

    /**
     * The nearest place to the finger on this stretch of the path, no further along it than a
     * finger this far off could have cut a corner by.
     */
    private fun nearestOnStretch(x: Float, y: Float): Int {
        val from = joins.lastOrNull { if (way > 0) it <= at else it < at } ?: first
        val to = joins.firstOrNull { if (way > 0) it > at else it >= at } ?: end
        val reach = away(at, x, y) * CORNER
        return (min(from, at)..to.coerceIn(at, end)).filter { abs(along[it] - along[at]) <= reach }.minBy { away(it, x, y) }
    }

    /** How near a fold counts as having reached it: less where the next one is close. */
    private fun zone(fold: Int, dp: Float): Float =
        min(FOLD_DP * dp, (folds.filter { it != fold }.minOfOrNull { abs(along[it] - along[fold]) } ?: Float.MAX_VALUE) * 0.4f)

    /** The fold the club has reached, the way it's going. */
    private fun foldAhead(dp: Float): Int? =
        folds.firstOrNull { (it - at) * way >= 0 && abs(along[it] - along[at]) <= zone(it, dp) }

    /**
     * Held at the top going forward while the finger pulls well away: on into the downswing, if
     * the path past the next fold leads to the finger. (Down the line the top is a small zigzag;
     * nobody should have to trace it.) Anywhere else the club stays where it is.
     */
    private fun offTheTop(x: Float, y: Float, dp: Float): Int {
        val held = away(at, x, y)
        if (way < 0 || !going || top == null || held < PULL_DP * dp || abs(along[top] - along[at]) > zone(top, dp)) return at
        val next = folds.firstOrNull { it > top } ?: return at
        val beyond = slide(next, 1, x, y, dp)
        return if (away(beyond, x, y) < held - BUMP_DP * dp) beyond else at
    }

    /** The sample of the drawn path nearest a tap, if one is near enough. */
    fun tapped(x: Float, y: Float, dp: Float): Int? =
        (first..shownLast).minByOrNull { away(it, x, y) }?.takeIf { away(it, x, y) <= TAP_DP * dp }

    private companion object {
        /** A bend is judged by where the path is this far (meters) either side of it: closer together than this, a fold. */
        const val FOLD_ARM = 0.08f
        /** A fold this near (meters) to where the club turns round is the top. */
        const val TOP_ARM = 0.15f
        const val GRAB_DP = 40f
        const val TAP_DP = 28f
        /** Slid past, if the path only gets this much further from the finger before getting nearer. */
        const val BUMP_DP = 4f
        const val START_DP = 4f
        const val REVERSE_DP = 6f
        const val FOLD_DP = 14f
        const val PULL_DP = 12f
        const val LOST_DP = 30f
        const val CORNER = 2f
    }
}
