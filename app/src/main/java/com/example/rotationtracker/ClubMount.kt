package com.example.rotationtracker

import java.util.Locale
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.sqrt

/**
 * How the club sensor sits on the club, from two quick moves each time it's strapped on.
 * Neither needs the club held at an exact angle; both are read from the gyro:
 *
 *  1. Twirl: the golfer rolls the grip back and forth in their fingers so the club spins
 *     on its own shaft. The line the gyro turns about is then the shaft's axis in the
 *     sensor's own frame ([shaftFromTwirl]): every face and plane number is measured
 *     about it, whatever way the sensor is strapped on.
 *  2. Rock (optional): the club soled as at address while the golfer rocks their hands
 *     toward the target and back, so the head pivots on its sole. That turns the club
 *     about its leading edge ([rockFrom]), which pins down how the sensor is turned about
 *     the shaft -- the face is square to both. Unlike a still reading, it doesn't matter
 *     how far the shaft leans or whether the ground slopes: the lean is the movement.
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

    /** What's wrong with a rock's axis, if anything. */
    enum class RockProblem {
        /** Barely any turning, or turning about every which way. */
        NO_CLEAR_AXIS,
        /** Turning about the shaft: twirled again rather than rocked. */
        ALONG_SHAFT,
        /** Turning square to the shaft and edge: toe rocking up and down, not hands forward and back. */
        ACROSS_FACE,
        /** The axis wasn't level: the clubhead wasn't sitting on the ground. */
        NOT_LEVEL
    }

    /**
     * Checks a rock: its axis must be the leading edge, which runs at the club's lie
     * angle to the shaft (55-65 deg) and level along the ground. [gravity] is the
     * recording's average accelerometer reading, for the level check (skipped if null).
     */
    fun rockProblem(rock: Spin, gravity: FloatArray? = rock.meanAccel): RockProblem? {
        val axis = rock.axis ?: return RockProblem.NO_CLEAR_AXIS
        val toShaft = Math.toDegrees(acos((abs(dot(axis, shaftAxis)) / length(axis)).coerceIn(0f, 1f).toDouble())).toFloat()
        if (toShaft < ROCK_MIN_TO_SHAFT_DEG) return RockProblem.ALONG_SHAFT
        if (toShaft > ROCK_MAX_TO_SHAFT_DEG) return RockProblem.ACROSS_FACE
        val g = gravity?.takeIf { length(it) in GRAVITY_MIN_MS2..GRAVITY_MAX_MS2 } ?: return null
        val tilt = Math.toDegrees(kotlin.math.asin((abs(dot(axis, g)) / (length(axis) * length(g))).coerceIn(0f, 1f).toDouble()))
        return if (tilt > ROCK_MAX_TILT_DEG) RockProblem.NOT_LEVEL else null
    }

    /** This mount with a rock's axis (the leading edge, sensor axes) added; null if it can't be the edge. */
    fun withRock(edge: FloatArray): ClubMount? {
        val len = length(edge)
        if (len < 1e-6f) return null
        val e = floatArrayOf(edge[0] / len, edge[1] / len, edge[2] / len)
        val toShaft = Math.toDegrees(acos(abs(dot(e, shaftAxis)).coerceIn(0f, 1f).toDouble())).toFloat()
        if (toShaft !in ROCK_MIN_TO_SHAFT_DEG..ROCK_MAX_TO_SHAFT_DEG) return null
        return withToe(e)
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

    /** What a twirl or rock recording showed. [axis] is null unless the club turned cleanly about one line. */
    class Spin(
        /** Unit vector along the turning (either way), sensor axes; null if not clean. */
        val axis: FloatArray?,
        /** How long the club was turning fast enough to count. */
        val spinMs: Long,
        /** Share of the turning about the best line (1 = all of it); low when it wobbled. */
        val purity: Float,
        /** The recording's average accelerometer reading: about gravity, for a gentle motion. */
        val meanAccel: FloatArray?,
        private val minSpinMs: Long
    ) {
        val tooLittle: Boolean get() = spinMs < minSpinMs
    }

    companion object {
        /** Old toe-up readings: the shaft within this of level. */
        const val TOE_UP_MAX_SHAFT_TILT_DEG = 20f

        /** Gyro readings slower than this aren't counted as twirling. */
        const val TWIRL_MIN_DPS = 90f
        /** Spinning time a twirl needs: a few back-and-forth rolls. */
        const val TWIRL_MIN_SPIN_MS = 400L
        /**
         * Share of the spin that has to be about one line. Rolling the grip turns the club
         * on its shaft almost purely; waggling the clubhead around mixes in other axes.
         */
        const val TWIRL_MIN_PURITY = 0.85f

        /**
         * Rocking is gentler: hands moving a few inches either way tip the club ~5-10 deg,
         * 40-100 deg/s at a rock or two a second.
         */
        const val ROCK_MIN_DPS = 25f
        const val ROCK_MIN_SPIN_MS = 500L
        const val ROCK_MIN_PURITY = 0.85f
        /**
         * The leading edge runs at the lie angle to the shaft (55-65 deg on standard clubs).
         * Well short of that the club was twirled; well past it, the toe rocked up and down.
         */
        const val ROCK_MIN_TO_SHAFT_DEG = 40f
        const val ROCK_MAX_TO_SHAFT_DEG = 75f
        /** The leading edge lies along the ground: an axis tilted further than this wasn't it. */
        const val ROCK_MAX_TILT_DEG = 25.0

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
        fun shaftFromTwirl(samples: List<ImuSample>): Spin =
            spin(samples, TWIRL_MIN_DPS, TWIRL_MIN_SPIN_MS, TWIRL_MIN_PURITY)

        /** The leading edge's line from a rock; check it with [rockProblem] before use. */
        fun rockFrom(samples: List<ImuSample>): Spin =
            spin(samples, ROCK_MIN_DPS, ROCK_MIN_SPIN_MS, ROCK_MIN_PURITY)

        /**
         * The line the club turned about: the principal axis of the turning samples'
         * angular velocities. Back-and-forth turning about one line puts nearly all of
         * their spread along it, whichever way each sample turned.
         */
        private fun spin(samples: List<ImuSample>, minDps: Float, minSpinMs: Long, minPurity: Float): Spin {
            // Sum of w w^T over the turning samples, each weighted by its time step.
            val m = DoubleArray(9)
            var spinMs = 0L
            var strongest = -1
            var strongestRate = 0.0
            val accel = DoubleArray(3)
            for (i in samples.indices) {
                val s = samples[i]
                accel[0] += s.ax; accel[1] += s.ay; accel[2] += s.az
                val rate = sqrt((s.gx * s.gx + s.gy * s.gy + s.gz * s.gz).toDouble())
                if (rate < minDps) continue
                val dt = if (i == 0) 1L else (samples[i].tMs - samples[i - 1].tMs).coerceIn(0L, 20L)
                if (dt == 0L) continue
                spinMs += dt
                val w = doubleArrayOf(s.gx.toDouble(), s.gy.toDouble(), s.gz.toDouble())
                for (r in 0..2) for (c in 0..2) m[r * 3 + c] += dt * w[r] * w[c]
                if (rate > strongestRate) {
                    strongestRate = rate
                    strongest = i
                }
            }
            val meanAccel = if (samples.isEmpty()) null else FloatArray(3) { (accel[it] / samples.size).toFloat() }
            val trace = m[0] + m[4] + m[8]
            if (strongest < 0 || trace <= 0.0) return Spin(null, spinMs, 0f, meanAccel, minSpinMs)

            // Power iteration from the fastest sample's direction: the matrix is symmetric
            // and, for a clean spin, has one eigenvalue far above the others.
            val first = samples[strongest]
            var v = doubleArrayOf(first.gx.toDouble(), first.gy.toDouble(), first.gz.toDouble())
            repeat(50) {
                val next = DoubleArray(3) { r -> m[r * 3] * v[0] + m[r * 3 + 1] * v[1] + m[r * 3 + 2] * v[2] }
                val len = sqrt(next[0] * next[0] + next[1] * next[1] + next[2] * next[2])
                if (len == 0.0) return Spin(null, spinMs, 0f, meanAccel, minSpinMs)
                v = DoubleArray(3) { next[it] / len }
            }
            var along = 0.0
            for (r in 0..2) for (c in 0..2) along += v[r] * m[r * 3 + c] * v[c]
            val purity = (along / trace).toFloat()
            val axis = floatArrayOf(v[0].toFloat(), v[1].toFloat(), v[2].toFloat())
            val clean = spinMs >= minSpinMs && purity >= minPurity
            return Spin(if (clean) axis else null, spinMs, purity, meanAccel, minSpinMs)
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
    }
}
