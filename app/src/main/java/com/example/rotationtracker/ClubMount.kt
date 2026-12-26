package com.example.rotationtracker

import java.util.Locale
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * How the club sensor sits on the club, from one quick move each time it's strapped on:
 *
 *  Twirl: the golfer rolls the grip back and forth in their fingers so the club spins on its
 *  own shaft. The line the gyro turns about is then the shaft's axis in the sensor's own
 *  frame ([readTwirl]): every plane and shaft number is measured about it, whatever way the
 *  sensor is strapped on, and none of them needs to know how it's turned about the shaft.
 *
 * Only the face needs that. A second move used to find it: the club soled while the golfer
 * rocked their hands toward the target and back, turning it about the toe's line
 * ([readRock]). It proved too fiddly to repeat closely enough, so the app no longer asks for
 * it or shows face numbers; swings recorded with one still load with it.
 *
 * Older sessions held the club straight up (gravity along the shaft, the "upright"
 * reading) and then toe up, shaft level (gravity along the toe); both still load. The
 * twirl's shaft line is kept in the upright reading's place, as a 1 g vector along it.
 * Spins don't say which way along their line they point, so the analysis settles the
 * signs at address: the grip above the clubhead, the toe away from the golfer.
 *
 * The club path uses raw sensor axes throughout (no swapXAndYAxes): it never assumes
 * which sensor axis is which, it works the frame out from these readings and each
 * swing's address.
 */
class ClubMount private constructor(
    /** Unit vector along the shaft, sensor axes. Up it (clubhead to grip) for upright readings; either way for a twirl. */
    val shaftAxis: FloatArray,
    /** How far the shaft runs from the nearest sensor axis; 0 = strapped square along one. */
    val offAxisDeg: Float,
    /**
     * Unit vector square to the shaft along the toe's side of the head (the leading edge,
     * less its share along the shaft), sensor axes; either way along that line. Null
     * without the rock (or an old toe-up) reading.
     */
    val toeAxis: FloatArray? = null
) {
    val faceCalibrated: Boolean get() = toeAxis != null

    /** What's wrong with a twirl or rock, if anything. */
    enum class MotionProblem {
        /** Turning about every which way. */
        NO_CLEAR_AXIS,
        /** A rock that mostly spun the shaft: twirled again. */
        ALONG_SHAFT,
        /** A rock that tipped the toe up and down, not the hands forward and back. */
        ACROSS_FACE,
        /** A rock with the shaft near upright or level: the club wasn't soled. */
        NOT_SOLED
    }

    /**
     * Reads a rock. Hands moving down the target line turn the shaft about the toe's line
     * (square to the shaft and to the target); any twist about the shaft that comes with it
     * says nothing about the face, so it's left out rather than held against the golfer.
     */
    fun readRock(turning: Turning): Spin {
        // Two directions square to the shaft and to each other.
        val helper = if (abs(shaftAxis[0]) < 0.9f) floatArrayOf(1f, 0f, 0f) else floatArrayOf(0f, 1f, 0f)
        val u = cross(shaftAxis, helper).let { c -> FloatArray(3) { c[it] / length(c) } }
        val v = cross(shaftAxis, u)
        val uu = turning.along(u, u)
        val vv = turning.along(v, v)
        val uv = turning.along(u, v)
        val across = uu + vv
        if (across <= 0.0) return Spin(null, turning.spinMs, ROCK_MIN_SPIN_MS, null)

        // The line most of the turning across the shaft is about.
        val angle = 0.5 * atan2(2 * uv, uu - vv)
        val line = FloatArray(3) { (cos(angle) * u[it] + sin(angle) * v[it]).toFloat() }
        val share = (across + hypot(uu - vv, 2 * uv)) / 2 / across
        val problem = when {
            turning.spinMs < JUDGE_FROM_MS -> null
            across / turning.total < ROCK_MIN_ACROSS_SHAFT -> MotionProblem.ALONG_SHAFT
            share < ROCK_MIN_PURITY -> MotionProblem.NO_CLEAR_AXIS
            else -> rockLineProblem(line, turning.meanAccel)
        }
        return Spin(line, turning.spinMs, ROCK_MIN_SPIN_MS, problem)
    }

    /**
     * With the club soled, gravity and the shaft show roughly where the target line is: a
     * rock's [line] should be nearer square to it than along it. Skipped without a clean 1 g.
     */
    private fun rockLineProblem(line: FloatArray, gravity: FloatArray?): MotionProblem? {
        val fromVertical = shaftFromVerticalDeg(gravity ?: return null) ?: return null
        if (fromVertical !in SOLED_MIN_FROM_VERTICAL_DEG..SOLED_MAX_FROM_VERTICAL_DEG) return MotionProblem.NOT_SOLED
        val target = cross(gravity, shaftAxis)
        val offDeg = 90.0 - Math.toDegrees(acos((abs(dot(line, target)) / length(target)).coerceIn(0f, 1f).toDouble()))
        return if (offDeg > ROCK_MAX_OFF_LINE_DEG) MotionProblem.ACROSS_FACE else null
    }

    /**
     * This mount with a rock's axis (sensor axes) added: only its share square to the shaft
     * counts. Null if it's too nearly along the shaft to have one.
     */
    fun withRock(axis: FloatArray): ClubMount? {
        val len = length(axis)
        if (len < 1e-6f) return null
        val e = floatArrayOf(axis[0] / len, axis[1] / len, axis[2] / len)
        val toShaft = Math.toDegrees(acos(abs(dot(e, shaftAxis)).coerceIn(0f, 1f).toDouble())).toFloat()
        return if (toShaft < ROCK_MIN_TO_SHAFT_DEG) null else withToe(e)
    }

    /**
     * An old session's toe-up reading ([raw], still, raw sensor axes): shaft near level,
     * toe pointing straight up. Null unless it's ~1 g with the shaft within
     * [TOE_UP_MAX_SHAFT_TILT_DEG] of level.
     */
    fun withToeReading(raw: FloatArray): ClubMount? {
        val tilt = shaftFromVerticalDeg(raw) ?: return null
        if (tilt < 90f - TOE_UP_MAX_SHAFT_TILT_DEG) return null
        val len = length(raw)
        return withToe(floatArrayOf(raw[0] / len, raw[1] / len, raw[2] / len))
    }

    /**
     * How far the shaft is from vertical (0..90, either end up) in a still reading [raw];
     * null unless it's a clean 1 g.
     */
    fun shaftFromVerticalDeg(raw: FloatArray): Float? {
        val len = length(raw)
        if (len !in GRAVITY_MIN_MS2..GRAVITY_MAX_MS2) return null
        val along = abs(dot(raw, shaftAxis)) / len
        return Math.toDegrees(acos(along.coerceIn(0f, 1f).toDouble())).toFloat()
    }

    /** Angle between this shaft line and [other]'s, 0..90 (a twirl's points either way along it). */
    fun shaftAngleTo(other: ClubMount): Float =
        Math.toDegrees(acos(abs(dot(shaftAxis, other.shaftAxis)).coerceIn(0f, 1f).toDouble())).toFloat()

    /** [direction], less whatever runs along the shaft: the toe's line, square to it. */
    private fun withToe(direction: FloatArray): ClubMount? {
        val along = dot(direction, shaftAxis)
        val toe = floatArrayOf(
            direction[0] - along * shaftAxis[0], direction[1] - along * shaftAxis[1], direction[2] - along * shaftAxis[2]
        )
        val toeLen = length(toe)
        if (toeLen < 1e-3f) return null
        return ClubMount(shaftAxis, offAxisDeg, floatArrayOf(toe[0] / toeLen, toe[1] / toeLen, toe[2] / toeLen))
    }

    /** What a twirl or rock has shown so far. */
    class Spin(
        private val line: FloatArray?,
        /** How long the club was turning fast enough to count. */
        val spinMs: Long,
        private val minSpinMs: Long,
        val problem: MotionProblem?
    ) {
        val tooLittle: Boolean get() = spinMs < minSpinMs
        /** Unit vector along the turning (either way), sensor axes; null until there's enough clean turning. */
        val axis: FloatArray? get() = line.takeIf { problem == null && !tooLittle }
        /** 0..1 toward enough; turning the wrong way counts for nothing. */
        val progress: Float get() = if (problem != null) 0f else (spinMs / minSpinMs.toFloat()).coerceIn(0f, 1f)
    }

    /**
     * How a sensor turned over a stretch of time, boiled down to the sum of w w^T over the
     * samples turning fast enough to count (w: angular velocity, each weighted by its time).
     * Worked out here from a recording, or on the sensor itself (GET /motion).
     */
    class Turning(val spinMs: Long, private val sum: DoubleArray, val meanAccel: FloatArray?) {
        val total: Double get() = sum[0] + sum[4] + sum[8]

        /** a^T (sum) b: with a == b, how much of the turning was about that line. */
        fun along(a: FloatArray, b: FloatArray): Double {
            var s = 0.0
            for (r in 0..2) for (c in 0..2) s += a[r] * sum[r * 3 + c] * b[c]
            return s
        }

        /**
         * The line most of it was about, and that line's share: the sum's principal axis.
         * Back-and-forth turning about one line puts nearly all of it there.
         */
        fun principal(): Pair<FloatArray, Double>? {
            if (total <= 0.0) return null
            // Power iteration from the largest column.
            val start = (0..2).maxByOrNull { sum[it * 4] } ?: return null
            var v = DoubleArray(3) { sum[it * 3 + start] }
            repeat(50) {
                val next = DoubleArray(3) { r -> sum[r * 3] * v[0] + sum[r * 3 + 1] * v[1] + sum[r * 3 + 2] * v[2] }
                val len = sqrt(next[0] * next[0] + next[1] * next[1] + next[2] * next[2])
                if (len == 0.0) return null
                v = DoubleArray(3) { next[it] / len }
            }
            val axis = FloatArray(3) { v[it].toFloat() }
            return axis to along(axis, axis) / total
        }

        companion object {
            private const val NUMBER = "\\s*(-?\\d+(?:\\.\\d+)?)\\s*"
            private val SPIN = Regex("\"spin_ms\"\\s*:\\s*(\\d+)")
            private val SUM = Regex("\"sum\"\\s*:\\s*\\[" + List(6) { NUMBER }.joinToString(",") + "\\]")
            private val ACC = Regex("\"acc\"\\s*:\\s*\\[$NUMBER,$NUMBER,$NUMBER\\]")

            /** From a recording, counting samples turning at [minDps] or more. */
            fun of(samples: List<ImuSample>, minDps: Float): Turning {
                val m = DoubleArray(9)
                val accel = DoubleArray(3)
                var spinMs = 0L
                for (i in samples.indices) {
                    val s = samples[i]
                    accel[0] += s.ax; accel[1] += s.ay; accel[2] += s.az
                    if (sqrt((s.gx * s.gx + s.gy * s.gy + s.gz * s.gz).toDouble()) < minDps) continue
                    val dt = if (i == 0) 1L else (s.tMs - samples[i - 1].tMs).coerceIn(0L, 20L)
                    spinMs += dt
                    val w = doubleArrayOf(s.gx.toDouble(), s.gy.toDouble(), s.gz.toDouble())
                    for (r in 0..2) for (c in 0..2) m[r * 3 + c] += dt * w[r] * w[c]
                }
                val mean = if (samples.isEmpty()) null else FloatArray(3) { (accel[it] / samples.size).toFloat() }
                return Turning(spinMs, m, mean)
            }

            /** The sensor's /motion reply; null if it isn't one. "sum" is xx, xy, xz, yy, yz, zz. */
            fun parse(json: String): Turning? {
                val spin = SPIN.find(json)?.groupValues?.get(1)?.toLongOrNull() ?: return null
                val s = SUM.find(json)?.groupValues?.drop(1)?.map { it.toDouble() } ?: return null
                val acc = ACC.find(json)?.groupValues?.drop(1)?.map { it.toFloat() } ?: return null
                return Turning(
                    spin, doubleArrayOf(s[0], s[1], s[2], s[1], s[3], s[4], s[2], s[4], s[5]), acc.toFloatArray()
                )
            }
        }
    }

    companion object {
        /** Old toe-up readings: the shaft within this of level. */
        const val TOE_UP_MAX_SHAFT_TILT_DEG = 20f

        /** Gyro readings slower than this aren't counted as twirling. */
        const val TWIRL_MIN_DPS = 90f
        /** Spinning time a twirl needs: a few back-and-forth rolls. */
        const val TWIRL_MIN_SPIN_MS = 800L
        /**
         * Share of the spin that has to be about one line. Rolling the grip turns the club
         * on its shaft almost purely; waggling the clubhead around mixes in other axes.
         */
        const val TWIRL_MIN_PURITY = 0.85f

        /** Rocking is gentler: hands moving a few inches either way, once a second or so, peak at 20-100 deg/s. */
        const val ROCK_MIN_DPS = 12f
        const val ROCK_MIN_SPIN_MS = 1200L
        /** Share of a rock's turning across the shaft that has to be about one line (0.5 = none in particular). */
        const val ROCK_MIN_PURITY = 0.8
        /** Share of a rock's turning that has to be across the shaft; less, and the club was twirled. */
        const val ROCK_MIN_ACROSS_SHAFT = 0.3
        /** The same limit for a single axis: at least this far from the shaft. */
        const val ROCK_MIN_TO_SHAFT_DEG = 30f
        /**
         * How far a rock's line may be from where gravity and the shaft put the toe's. That's
         * only a rough guide (a forward press turns it 15 deg or so), but tipping the toe up
         * and down is a full 90 off.
         */
        const val ROCK_MAX_OFF_LINE_DEG = 40.0
        /** A soled club's shaft is 25-35 deg from vertical; well outside that it's off the ground. */
        const val SOLED_MIN_FROM_VERTICAL_DEG = 12f
        const val SOLED_MAX_FROM_VERTICAL_DEG = 60f
        /** Too little turning to say yet what's wrong with it. */
        private const val JUDGE_FROM_MS = 300L

        /** Standard gravity: the twirl's axis is stored as a 1 g reading along the shaft. */
        private const val STANDARD_G = 9.80665f
        /** A still accelerometer reads 1 g; well outside this the club wasn't still. */
        private const val GRAVITY_MIN_MS2 = 8.8f
        private const val GRAVITY_MAX_MS2 = 10.8f
        private const val CSV_TAG = "# upright"
        private const val ROCK_CSV_TAG = "# rock"
        private const val TOE_CSV_TAG = "# toeup"

        /** From a still upright reading in raw sensor axes (as /status reports it); null unless it's ~1 g. */
        fun fromSensorReading(raw: FloatArray): ClubMount? {
            val len = length(raw)
            if (len !in GRAVITY_MIN_MS2..GRAVITY_MAX_MS2) return null
            val axis = floatArrayOf(raw[0] / len, raw[1] / len, raw[2] / len)
            return ClubMount(axis, offAxisDeg(axis))
        }

        /** The shaft's line from a twirl: the axis the gyro turned about while the club spun. */
        fun readTwirl(turning: Turning): Spin {
            val (axis, share) = turning.principal() ?: return Spin(null, turning.spinMs, TWIRL_MIN_SPIN_MS, null)
            val problem = MotionProblem.NO_CLEAR_AXIS.takeIf { turning.spinMs >= JUDGE_FROM_MS && share < TWIRL_MIN_PURITY }
            return Spin(axis, turning.spinMs, TWIRL_MIN_SPIN_MS, problem)
        }

        /** A twirl's axis as an upright-style reading: 1 g along the shaft. */
        fun readingFromAxis(axis: FloatArray): FloatArray {
            val len = length(axis)
            return FloatArray(3) { axis[it] / len * STANDARD_G }
        }

        /**
         * No shaft reading: the sensor axis nearest to "up" at address stands in for
         * the shaft, pointing up it. At address the shaft is the axis closest to
         * vertical (about 30 deg off it, the other two 60+), so this is right whenever
         * the sensor is strapped along the shaft.
         */
        fun guessedShaftAxis(addressUp: FloatArray): FloatArray {
            val axis = (0..2).maxBy { abs(addressUp[it]) }
            return FloatArray(3) { if (it == axis) (if (addressUp[axis] < 0f) -1f else 1f) else 0f }
        }

        /**
         * The lines written at the top of a club swing's CSV, so replaying it later uses
         * the readings from its own session. ImuCsvParser skips them like any non-sample line.
         * [shaft] is the twirl's axis as an upright-style reading; [rock] the rock's axis.
         */
        fun csvLine(shaft: FloatArray, rock: FloatArray? = null): String =
            String.format(Locale.US, "%s,%.4f,%.4f,%.4f\n", CSV_TAG, shaft[0], shaft[1], shaft[2]) +
                (rock?.let { String.format(Locale.US, "%s,%.5f,%.5f,%.5f\n", ROCK_CSV_TAG, it[0], it[1], it[2]) }.orEmpty())

        /** The readings saved in a swing's CSV, or null for swings recorded without one. */
        fun fromCsv(csv: String): ClubMount? {
            val head = csv.lineSequence().take(8).toList()
            fun reading(tag: String): FloatArray? {
                val line = head.firstOrNull { it.startsWith("$tag,") } ?: return null
                val values = line.split(',').drop(1).mapNotNull { it.trim().toFloatOrNull() }
                return if (values.size == 3) values.toFloatArray() else null
            }
            val mount = reading(CSV_TAG)?.let { fromSensorReading(it) } ?: return null
            reading(ROCK_CSV_TAG)?.let { mount.withRock(it) }?.let { return it }
            return reading(TOE_CSV_TAG)?.let { mount.withToeReading(it) } ?: mount
        }

        private fun offAxisDeg(unit: FloatArray): Float {
            val nearest = maxOf(abs(unit[0]), abs(unit[1]), abs(unit[2]))
            return Math.toDegrees(acos(nearest.coerceAtMost(1f).toDouble())).toFloat()
        }

        private fun dot(a: FloatArray, b: FloatArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
        private fun length(v: FloatArray) = sqrt(dot(v, v))
        private fun cross(a: FloatArray, b: FloatArray) = floatArrayOf(
            a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]
        )
    }
}
