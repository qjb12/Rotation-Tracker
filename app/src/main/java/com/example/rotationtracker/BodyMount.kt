package com.example.rotationtracker

import java.util.Locale
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.sqrt

/**
 * How the sensor sits on the belt, from the stand check: two still readings of gravity.
 *
 *  1. Standing up straight: gravity runs along the pelvis' long axis, so the reading shows
 *     how far the clip leans from it. Forward/back lean would otherwise land in every
 *     forward-bend number, side lean in every lead-hip height.
 *  2. Hinged forward from the hips into address, hips level (optional): the pelvis tips
 *     about its hip-to-hip line, so the axis gravity swung about between the two readings
 *     IS that line, in the sensor's own axes. That pins down how far round the waist the
 *     clip sits (its twist about the vertical), which gravity alone can't show: without
 *     it, a clip off the middle of the belt is taken as facing straight ahead, and some
 *     of the forward bend reads as hip tilt (about bend x sin(twist)) and the other way.
 *
 * [toBody] re-expresses sensor readings in the pelvis' own frame: body Y is the standing
 * "up"; body X is the hip-to-hip line from the hinge, or without one the sensor's X with
 * the lean taken out; Z completes the right-handed set (front to back). Which way along
 * each axis is which (up, front, lead hip) is still settled per swing by SwingAnalysis.
 *
 * Vectors here are in the app's axis-corrected frame (after swapXAndYAxes), except
 * where a function says it takes raw sensor axes.
 */
class BodyMount private constructor(
    /** Row-major 3x3 whose rows are the body axes in sensor coordinates (sensor -> body). */
    private val r: FloatArray,
    /** How far the clip leans from the pelvis' long axis. */
    val leanDeg: Float,
    /**
     * How far round the waist the clip is turned from facing straight ahead (0..90), from
     * the hinge; null without one, when it's assumed 0.
     */
    val twistDeg: Float? = null
) {

    /** Whether the hinge reading set the hip line (so bend and hip tilt don't depend on where the clip sits). */
    val hipLineMeasured: Boolean get() = twistDeg != null

    fun toBody(s: ImuSample): ImuSample {
        val a = rotate(s.ax, s.ay, s.az)
        val g = rotate(s.gx, s.gy, s.gz)
        return s.copy(ax = a[0], ay = a[1], az = a[2], gx = g[0], gy = g[1], gz = g[2])
    }

    /**
     * An OrientationEstimator matrix (sensor at time t -> sensor at address) as the
     * body's own: R * M * R^T. Same result as estimating from [toBody] samples.
     */
    fun toBody(m: FloatArray): FloatArray {
        val rm = multiply(r, m)
        val out = FloatArray(9)
        for (row in 0..2) for (col in 0..2) {
            var sum = 0f
            for (k in 0..2) sum += rm[row * 3 + k] * r[col * 3 + k]
            out[row * 3 + col] = sum
        }
        return out
    }

    private fun rotate(x: Float, y: Float, z: Float) = floatArrayOf(
        r[0] * x + r[1] * y + r[2] * z,
        r[3] * x + r[4] * y + r[5] * z,
        r[6] * x + r[7] * y + r[8] * z
    )

    /** Why a hinge reading can't be used. */
    enum class HingeProblem {
        /** Not a clean 1 g: still moving. */
        NOT_STILL,
        /** Too little bend to show which way it went. */
        TOO_SHALLOW,
        /** Bent much further than any address. */
        TOO_DEEP
    }

    companion object {
        /** A clip leaning more than this isn't sitting on the belt as intended; don't correct for it. */
        const val MAX_LEAN_DEG = 30f
        /** The hinge must tip the pelvis at least this far for its direction to be clear. */
        const val HINGE_MIN_DEG = 15f
        const val HINGE_MAX_DEG = 75f
        /** A still accelerometer reads 1 g; well outside this the golfer wasn't still. */
        private const val GRAVITY_MIN_MS2 = 8.8f
        private const val GRAVITY_MAX_MS2 = 10.8f
        private const val CSV_TAG = "# standing"
        private const val HINGE_CSV_TAG = "# hinge"

        /**
         * From a standing-still accelerometer reading in axis-corrected axes; null unless
         * it's ~1 g. Callers check [leanDeg] against [MAX_LEAN_DEG] before using it.
         */
        fun fromStanding(accel: FloatArray): BodyMount? {
            val y = standingUp(accel) ?: return null
            val x = leanFreeX(y) ?: return null   // clipped on sideways: X is the up axis
            val z = cross(x, y)
            return BodyMount(rows(x, y, z), leanOf(y))
        }

        /**
         * From the standing reading and the hinge (both axis-corrected): the hip line from
         * the axis gravity swung about between them. Null if the hinge can't be used (see
         * [hingeProblem]) or the standing reading isn't ~1 g.
         */
        fun fromStandingAndHinge(standing: FloatArray, hinge: FloatArray): BodyMount? {
            if (hingeProblem(standing, hinge) != null) return null
            val y = standingUp(standing) ?: return null
            val tilted = normalize(hinge)
            // The pelvis tipped about this axis: the hip-to-hip line. Square to the standing
            // "up" by construction.
            val axis = cross(normalize(standing), tilted)
            if (length(axis) < 1e-3f) return null
            var x = normalize(axis)
            // Which end is which hip is settled per swing; keep it on the sensor X's side
            // so the twist reads 0..90.
            val reference = leanFreeX(y)
            if (reference != null && dot(x, reference) < 0f) x = scale(x, -1f)
            val twist = reference?.let { Math.toDegrees(acos(abs(dot(x, it)).coerceIn(0f, 1f).toDouble())).toFloat() } ?: 90f
            val z = cross(x, y)
            return BodyMount(rows(x, y, z), leanOf(y), twist)
        }

        /** What's wrong with a hinge reading against the standing one (axis-corrected), or null if it's usable. */
        fun hingeProblem(standing: FloatArray, hinge: FloatArray): HingeProblem? {
            if (length(hinge) !in GRAVITY_MIN_MS2..GRAVITY_MAX_MS2) return HingeProblem.NOT_STILL
            if (length(standing) !in GRAVITY_MIN_MS2..GRAVITY_MAX_MS2) return HingeProblem.NOT_STILL
            val tilt = tiltDeg(standing, hinge)
            return when {
                tilt < HINGE_MIN_DEG -> HingeProblem.TOO_SHALLOW
                tilt > HINGE_MAX_DEG -> HingeProblem.TOO_DEEP
                else -> null
            }
        }

        /** Degrees between two gravity readings. */
        fun tiltDeg(a: FloatArray, b: FloatArray): Float =
            Math.toDegrees(acos(dot(normalize(a), normalize(b)).coerceIn(-1f, 1f).toDouble())).toFloat()

        /** Same, from readings in raw sensor axes (as /status and the CSV report them). */
        fun fromSensorReading(raw: FloatArray): BodyMount? = fromStanding(corrected(raw))

        fun fromSensorReadings(standingRaw: FloatArray, hingeRaw: FloatArray?): BodyMount? =
            if (hingeRaw == null) fromSensorReading(standingRaw)
            else fromStandingAndHinge(corrected(standingRaw), corrected(hingeRaw))

        fun hingeProblemRaw(standingRaw: FloatArray, hingeRaw: FloatArray): HingeProblem? =
            hingeProblem(corrected(standingRaw), corrected(hingeRaw))

        fun tiltDegRaw(aRaw: FloatArray, bRaw: FloatArray): Float = tiltDeg(corrected(aRaw), corrected(bRaw))

        private fun corrected(raw: FloatArray): FloatArray {
            val s = swapXAndYAxes(listOf(ImuSample(0L, raw[0], raw[1], raw[2], 0f, 0f, 0f))).first()
            return floatArrayOf(s.ax, s.ay, s.az)
        }

        /**
         * The lines written at the top of a swing's CSV, so replaying it later uses the
         * readings from its own session. ImuCsvParser skips them like any non-sample line.
         */
        fun csvLine(raw: FloatArray, hingeRaw: FloatArray? = null): String {
            val standing = String.format(Locale.US, "%s,%.4f,%.4f,%.4f\n", CSV_TAG, raw[0], raw[1], raw[2])
            val hinge = hingeRaw?.let { String.format(Locale.US, "%s,%.4f,%.4f,%.4f\n", HINGE_CSV_TAG, it[0], it[1], it[2]) }
            return standing + hinge.orEmpty()
        }

        /** The readings saved in a swing's CSV, or null for swings recorded without one. */
        fun fromCsv(csv: String): BodyMount? {
            val head = csv.lineSequence().take(8).toList()
            val standing = tagged(head, CSV_TAG) ?: return null
            val hinge = tagged(head, HINGE_CSV_TAG)
            // A hinge that doesn't work out falls back to the standing reading alone.
            val mount = hinge?.let { fromSensorReadings(standing, it) } ?: fromSensorReading(standing)
            return mount?.takeIf { it.leanDeg <= MAX_LEAN_DEG }
        }

        private fun tagged(lines: List<String>, tag: String): FloatArray? {
            val line = lines.firstOrNull { it.startsWith("$tag,") } ?: return null
            val values = line.split(',').drop(1).mapNotNull { it.trim().toFloatOrNull() }
            return values.takeIf { it.size == 3 }?.toFloatArray()
        }

        /** Standing "up", kept on the sensor Y's side whichever way up the clip is; null unless ~1 g. */
        private fun standingUp(accel: FloatArray): FloatArray? {
            val len = length(accel)
            if (len !in GRAVITY_MIN_MS2..GRAVITY_MAX_MS2) return null
            return scale(accel, (if (accel[1] < 0f) -1f else 1f) / len)
        }

        /** Sensor X with its component along [y] removed; null when X is nearly along it. */
        private fun leanFreeX(y: FloatArray): FloatArray? {
            val xRaw = floatArrayOf(1f - y[0] * y[0], -y[0] * y[1], -y[0] * y[2])
            return if (length(xRaw) < 0.1f) null else normalize(xRaw)
        }

        private fun leanOf(y: FloatArray) = Math.toDegrees(acos(y[1].coerceIn(-1f, 1f).toDouble())).toFloat()

        private fun rows(x: FloatArray, y: FloatArray, z: FloatArray) =
            floatArrayOf(x[0], x[1], x[2], y[0], y[1], y[2], z[0], z[1], z[2])

        private fun length(v: FloatArray) = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
        private fun dot(a: FloatArray, b: FloatArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
        private fun scale(v: FloatArray, k: Float) = floatArrayOf(v[0] * k, v[1] * k, v[2] * k)
        private fun normalize(v: FloatArray) = scale(v, 1f / length(v))
        private fun cross(a: FloatArray, b: FloatArray) = floatArrayOf(
            a[1] * b[2] - a[2] * b[1],
            a[2] * b[0] - a[0] * b[2],
            a[0] * b[1] - a[1] * b[0]
        )

        /** Row-major 3x3 * 3x3. */
        private fun multiply(a: FloatArray, b: FloatArray): FloatArray {
            val out = FloatArray(9)
            for (row in 0..2) for (col in 0..2) {
                var sum = 0f
                for (k in 0..2) sum += a[row * 3 + k] * b[k * 3 + col]
                out[row * 3 + col] = sum
            }
            return out
        }
    }
}
