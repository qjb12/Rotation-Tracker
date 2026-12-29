package com.example.rotationtracker

import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.roundToInt

/**
 * One of a club swing's key moments: a numbered dot on the face-on picture
 * ([ClubGaugesView]) and the line that goes with it underneath.
 */
class KeyMoment(
    /** Sample it happens at. */
    val index: Int,
    val name: String,
    val value: String,
    val note: String
)

/** What the replay says about a club swing in words: its key moments, and where the club is at any one. */
object KeyMoments {

    /** Hands and shaft turning around closer together than this count as together: about what can be told. */
    const val LAG_TOGETHER_MS = 10L

    /** In the order they came. Empty for a swing that never came back to impact. */
    fun of(a: ClubSwingAnalysis): List<KeyMoment> {
        val p = a.phases ?: return emptyList()
        val impact = p.impact ?: return emptyList()
        val times = a.timesMs
        fun beforeImpact(i: Int) = times[impact] - times[i]
        val moments = ArrayList<KeyMoment>()

        // Level going back, and again coming down: the clubhead as high as the hands.
        (p.takeaway..p.turnaround).firstOrNull { a.arcDeg[it] >= 90f }?.let {
            moments += KeyMoment(
                it, "Shaft level going back", String.format("%.2f s", (times[it] - times[p.takeaway]) / 1000f), "After the club starts back"
            )
        }
        val fromHands = a.summary.topFromHands
        moments += KeyMoment(
            p.top, if (fromHands) "Top: hands start down" else "Top: club turns around",
            atTop(a), "${beforeImpact(p.top)} ms before impact"
        )
        val lag = a.summary.transitionLagMs
        if (fromHands && lag != null && p.turnaround != p.top) {
            moments += KeyMoment(
                p.turnaround, "Club turns around",
                when {
                    abs(lag) < LAG_TOGETHER_MS -> "Together"
                    lag > 0 -> "$lag ms later"
                    else -> "${-lag} ms sooner"
                },
                if (abs(lag) < LAG_TOGETHER_MS) "With your hands" else "Than your hands"
            )
        }
        val fastest = p.peakSpeed
        val clipped = a.quality.gyroSaturatedAtDps != null
        (p.turnaround..impact).firstOrNull { a.arcDeg[it] <= 90f }?.takeIf { a.arcDeg[p.turnaround] > 90f }?.let {
            val share = if (fastest != null && !clipped && a.shaftSpeedDps[fastest] > 0f) {
                " · ${(a.shaftSpeedDps[it] / a.shaftSpeedDps[fastest] * 100).roundToInt()}% of top speed"
            } else {
                ""
            }
            moments += KeyMoment(it, "Shaft level coming down", "${beforeImpact(it)} ms", "Before impact$share")
        }
        if (fastest != null && !clipped) {
            val before = beforeImpact(fastest)
            moments += KeyMoment(
                fastest, "Shaft fastest", String.format("%,.0f°/s", a.shaftSpeedDps[fastest]),
                if (before <= 0L) "Right at impact" else "$before ms before impact"
            )
        }
        return moments.sortedBy { it.index }
    }

    private fun atTop(a: ClubSwingAnalysis): String {
        val v = a.summary.shaftAtTopDeg ?: return shaftAt(a, a.phases!!.top).let { (deg, words) -> "$deg ${words.removePrefix("shaft ")}" }
        return when {
            abs(v) < ClubConsistency.PARALLEL_DEG -> "Parallel"
            v > 0f -> String.format("%.0f° short of parallel", v)
            else -> String.format("%.0f° past parallel", -v)
        }
    }

    /**
     * How the shaft sits at sample [i], as a number and what it's of: the clubhead against
     * the hands, measured from level, or from parallel once the club is past straight up.
     */
    fun shaftAt(a: ClubSwingAnalysis, i: Int): Pair<String, String> {
        // Down the shaft to the clubhead: + = above the hands.
        val above = Math.toDegrees(asin((-a.shaftUp[i]).coerceIn(-1f, 1f)).toDouble()).roundToInt()
        val words = when {
            a.arcDeg[i] >= 180f -> if (above >= 0) "short of parallel" else "past parallel"
            above >= 0 -> "shaft above level"
            else -> "shaft below level"
        }
        return "${abs(above)}°" to words
    }

    /** Slower than this before the swing is the sensor's noise and the hands' own tremble, not the club going. */
    const val STILL_DPS = 5f

    /**
     * How fast the shaft is turning at sample [i]: a plain zero until it sets off, since the
     * flicker at address says nothing. It has set off once it stays above [STILL_DPS] all the
     * way to the takeaway.
     */
    fun speedAt(a: ClubSwingAnalysis, i: Int): Pair<String, String> {
        val takeaway = a.phases?.takeaway ?: i
        val still = i <= takeaway && (i..takeaway).any { a.shaftSpeedDps[it] < STILL_DPS }
        return String.format("%,.0f°/s", if (still) 0f else a.shaftSpeedDps[i]) to "shaft speed"
    }

    /** Where sample [i] is in the swing: since the takeaway going back, to impact once the hands start down. */
    fun timeAt(a: ClubSwingAnalysis, i: Int): Pair<String, String> {
        val p = a.phases ?: return "—" to "no swing found"
        val t = a.timesMs[i]
        val impact = p.impact?.let { a.timesMs[it] }
        return when {
            i <= p.takeaway -> "—" to "at address"
            i < p.top || impact == null -> String.format("%.2f s", (t - a.timesMs[p.takeaway]) / 1000f) to "since takeaway"
            t < impact -> "${impact - t} ms" to "to impact"
            t == impact -> "0 ms" to "at impact"
            else -> "+${t - impact} ms" to "past impact"
        }
    }
}
