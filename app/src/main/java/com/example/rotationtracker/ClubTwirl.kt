package com.example.rotationtracker

import kotlin.math.acos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sqrt

/**
 * The twirl that finds the shaft's line through the club sensor: the club rolled back and
 * forth on its shaft, first with one side up, then turned half over with the other side up.
 *
 * The gyro only shows the line the club turned about, which is the shaft's if nothing but the
 * roll was going on. A shaft that also tilts pulls it off, in one of two ways:
 *  - at random: it averages out, so each side takes [SIDE_SPIN_MS] of rolling, and stretches
 *    that aren't nearly all about one line are left out;
 *  - in time with the roll, a habit of the hands: that's still turning about one steady line,
 *    just the wrong one, so no amount of rolling shows it. But it stays put in the room, so
 *    with the club turned over it pulls the other way in the sensor's frame: the two sides
 *    disagree, and the middle of them is back on the shaft.
 *
 * So the line is the middle of the two sides'. If they nearly agree that's that. If not,
 * both go round once more, and how closely the two rounds' middles agree tells the two causes
 * apart: a habit is the same each time and has cancelled, anything else hasn't. How far out it
 * could be ([Result.withinDeg]) goes by that, and by how steady the line was throughout.
 */
class ClubTwirl {

    enum class Event {
        NONE,
        /** This side has enough: the club goes half over, then the same again. */
        TURN_OVER,
        /** The sides don't agree closely enough: a second round, starting with this side. */
        KEEP_GOING,
        /** They're so far apart that something may have slipped: begun again from nothing. */
        START_OVER,
        DONE
    }

    /** Why the latest stretch doesn't count. */
    enum class Problem {
        /** Turning about every which way: the shaft is swinging around, not just rolling. */
        TILTING,
        /** The same side is still up as in the half that's done. */
        NOT_TURNED_OVER
    }

    enum class Quality(val label: String) {
        GOOD("good"), FAIR("fair"), ROUGH("rough");

        companion object {
            fun of(withinDeg: Float) = when {
                withinDeg <= GOOD_WITHIN_DEG -> GOOD
                withinDeg <= FAIR_WITHIN_DEG -> FAIR
                else -> ROUGH
            }
        }
    }

    class Result(
        /** Unit vector along the shaft (either way), sensor axes. */
        val axis: FloatArray,
        /** About how far from the shaft it could be, going by how well the sides (or rounds) agree. */
        val withinDeg: Float
    )

    /** Each side's turning this round, and in the round before it. */
    private val now = arrayOfNulls<ClubMount.Turning>(2)
    private val before = arrayOfNulls<ClubMount.Turning>(2)
    private var firstMiddle: FloatArray? = null
    /** The line of each stretch taken in, side by side. */
    private val lines = List(2) { ArrayList<FloatArray>() }
    private var side = 0

    var result: Result? = null
        private set

    /** On the second round, the sides not having agreed closely enough. */
    val goingAgain: Boolean get() = firstMiddle != null
    val onSecondSide: Boolean get() = side == 1
    /** The sides were so far apart that it began again. */
    var startedOver = false
        private set

    private fun spinMs(i: Int) = now[i]?.spinMs ?: 0L

    /** All of side [i]'s turning so far. */
    private fun whole(i: Int): ClubMount.Turning? {
        val earlier = before[i] ?: return now[i]
        return now[i]?.let { earlier + it } ?: earlier
    }

    /** 0..1 toward enough on both sides; [latest] is a stretch still under way, not [add]ed yet. */
    fun progress(latest: ClubMount.Turning? = null): Float {
        if (result != null) return 1f
        val more = latest?.takeIf { problemWith(it) == null }?.spinMs ?: 0L
        val done = minOf(SIDE_SPIN_MS, spinMs(side) + more) + minOf(SIDE_SPIN_MS, spinMs(1 - side))
        val thisRound = done / (2f * SIDE_SPIN_MS)
        return if (goingAgain) (1 + thisRound) / 2 else thisRound
    }

    /** What's wrong with a stretch on the side that's up now; null if it's fine, or too short to say. */
    fun problemWith(latest: ClubMount.Turning): Problem? {
        if (latest.spinMs < JUDGE_FROM_MS) return null
        val (axis, share) = latest.principal() ?: return null
        if (share < MIN_PURITY) return Problem.TILTING
        val other = whole(1 - side) ?: return null
        val upNow = upAcross(now[side]?.plus(latest) ?: latest, axis) ?: return null
        val upThen = upAcross(other, axis) ?: return null
        return if (dot(upNow, upThen) > 0f) Problem.NOT_TURNED_OVER else null
    }

    /** Takes in the next finished stretch of [BLOCK_MS] or so. */
    fun add(block: ClubMount.Turning): Event {
        if (result != null) return Event.DONE
        if (block.spinMs < JUDGE_FROM_MS || problemWith(block) != null) return Event.NONE
        now[side] = now[side]?.plus(block) ?: block
        block.principal()?.let { lines[side] += it.first }
        if (spinMs(side) < SIDE_SPIN_MS) return Event.NONE
        if (spinMs(1 - side) < SIDE_SPIN_MS) {
            side = 1 - side
            return Event.TURN_OVER
        }
        return judge()
    }

    private fun judge(): Event {
        val (middle, apart) = between(whole(0), whole(1)) ?: return Event.NONE
        val first = firstMiddle
        // The same again after starting over is a habit rather than a slip: carry on, within reason.
        if (apart / 2 > if (startedOver) MAX_OUT_DEG else MAX_OUT_FIRST_DEG) {
            now.fill(null)
            before.fill(null)
            lines.forEach { it.clear() }
            firstMiddle = null
            side = 0
            startedOver = true
            return Event.START_OVER
        }
        val unsteady = unsteadyDeg()
        val within = when {
            // Unsteady hands can bring the sides together by luck: that alone isn't enough.
            max(apart / 2, unsteady) <= GOOD_WITHIN_DEG -> max(apart / 2, unsteady)
            first == null -> {
                for (i in 0..1) before[i] = now[i]
                now.fill(null)
                firstMiddle = middle
                return Event.KEEP_GOING
            }
            else -> {
                val second = between(now[0], now[1])?.first ?: return Event.NONE
                max(unsteady, hypot(angleDeg(first, second) / 2, apart / 2 * HABIT_LEFT))
            }
        }
        result = Result(middle, max(MIN_WITHIN_DEG, within))
        return Event.DONE
    }

    /**
     * How far out the middle could be going by how much the line moved from one stretch to
     * the next: the usual error of an average, for each side and then for the two together.
     * A habit doesn't show here (it's the same in every stretch), only what's random.
     */
    private fun unsteadyDeg(): Float {
        var sum = 0f
        for (i in 0..1) {
            val n = lines[i].size
            val line = whole(i)?.principal()?.first ?: continue
            if (n < 2) continue
            sum += lines[i].map { angleDeg(it, line) }.sumOf { (it * it).toDouble() }.toFloat() / (n * (n - 1))
        }
        return sqrt(sum) / 2
    }

    /** The line midway between the two sides', and the angle between them. */
    private fun between(one: ClubMount.Turning?, other: ClubMount.Turning?): Pair<FloatArray, Float>? {
        val a = one?.principal()?.first ?: return null
        val b = other?.principal()?.first ?: return null
        // Lines, not arrows: each may point either way along the shaft.
        val sign = if (dot(a, b) < 0f) -1 else 1
        val sum = FloatArray(3) { a[it] + sign * b[it] }
        val length = sqrt(dot(sum, sum))
        return FloatArray(3) { sum[it] / length } to angleDeg(a, b)
    }

    /**
     * Which side of the sensor is up: gravity's share square to the shaft. Null with the club
     * held too near upright to say, or rolled so far each way that it averages out. The pull
     * toward the shaft from rolling is the same with either side up, so it has to stand clear
     * of the most that could be: a fast roll done right mustn't be turned down.
     */
    private fun upAcross(turning: ClubMount.Turning, axis: FloatArray): FloatArray? {
        val up = turning.meanAccel ?: return null
        if (turning.spinMs <= 0) return null
        val along = dot(up, axis)
        val across = FloatArray(3) { up[it] - along * axis[it] }
        val radPerS = Math.toRadians(sqrt(turning.total / turning.spinMs))
        val pull = radPerS * radPerS * MAX_OUT_FROM_SHAFT_M
        return across.takeIf { sqrt(dot(it, it)) >= MIN_ACROSS_MS2 + pull }
    }

    companion object {
        /** Gyro readings slower than this aren't counted as rolling. */
        const val MIN_DPS = 90f
        /** Rolling each side needs, each round. */
        const val SIDE_SPIN_MS = 2000L
        /** Taken in this much at a time, so a bad moment costs only itself. */
        const val BLOCK_MS = 500L
        /** Too little rolling to judge, or to count. */
        private const val JUDGE_FROM_MS = 150L
        /** Share of a stretch's turning that has to be about one line. */
        private const val MIN_PURITY = 0.95

        /** Two sides agreeing exactly is still luck: never claimed closer than this. */
        private const val MIN_WITHIN_DEG = 0.5f
        /** Good enough to stop at without a second round. */
        const val GOOD_WITHIN_DEG = 1f
        const val FAIR_WITHIN_DEG = 2f
        /** Hands don't repeat themselves exactly with the club turned over: how much of a habit is taken to be left. */
        private const val HABIT_LEFT = 0.25f
        /** Each side further out than this and the sensor may have slipped, or it wasn't a twirl. */
        private const val MAX_OUT_FIRST_DEG = 6f
        /** The same once it has already started over, so that a strong habit isn't sent round for ever. */
        private const val MAX_OUT_DEG = 15f
        /** A quarter of 1 g. */
        private const val MIN_ACROSS_MS2 = 2.5f
        /** The sensor's chip sits no further than this from the middle of the shaft. */
        private const val MAX_OUT_FROM_SHAFT_M = 0.025

        /** A recording (from firmware that can't report its turning live), cut into stretches to [add]. */
        fun blocksOf(samples: List<ImuSample>): List<ClubMount.Turning> {
            val first = samples.firstOrNull()?.tMs ?: return emptyList()
            return samples.groupBy { (it.tMs - first) / BLOCK_MS }.toSortedMap().values.map { ClubMount.Turning.of(it, MIN_DPS) }
        }

        private fun dot(a: FloatArray, b: FloatArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]

        /** Between two lines, 0..90. */
        private fun angleDeg(a: FloatArray, b: FloatArray) =
            Math.toDegrees(acos(kotlin.math.abs(dot(a, b)).coerceAtMost(1f).toDouble())).toFloat()
    }
}
