package com.example.rotationtracker

import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Turns a trace of raw accel+gyro samples into one 3x3 rotation matrix per sample
 * (row-major, body-frame-to-world-frame, world Z+ treated as "down").
 *
 * Gyro is integrated exactly per-step via Rodrigues' rotation formula, then nudged
 * toward the gravity direction measured by the accelerometer (Mahony-style
 * complementary filter, proportional term only) -- but only when the accelerometer
 * reading is very close to 1g, and only gently (gain is a per-second rate, not
 * per-sample), so an ordinary slide/bump/swing doesn't get leveled out mid-motion.
 * There's no magnetometer, so yaw is uncorrected and free-drifts -- acceptable for
 * the ~1-2s clips this is built for.
 *
 * That suits the hips. A club in motion can read close to 1g while pointing nowhere near
 * down, so it's turned by its gyro alone: [fromGyro].
 */
object OrientationEstimator {

    // Only trust the accelerometer as a leveling reference when the reading is very
    // close to 1g (9.81 m/s^2) -- a slide, swing, or bump pushes it outside this and
    // gets rejected outright rather than partially trusted.
    private const val ACCEL_GATE_MIN = 9.0f
    private const val ACCEL_GATE_MAX = 10.6f

    // Expressed per second (not per sample) so the correction rate stays gentle and
    // consistent no matter how fast the device samples -- a flat per-sample gain
    // compounds much faster at a high sample rate (e.g. ~2000 Hz) than intended.
    private const val CORRECTION_GAIN_PER_SECOND = 0.4f

    private val WORLD_DOWN = floatArrayOf(0f, 0f, 1f)

    fun estimate(samples: List<ImuSample>): List<FloatArray> {
        if (samples.isEmpty()) return emptyList()

        // First pass: compute orientations exactly as before (gravity-anchored)
        val raw = ArrayList<FloatArray>(samples.size)
        var r = initialOrientation(samples.first())
        raw.add(r.copyOf())

        for (i in 1 until samples.size) {
            val dtSec = ((samples[i].tMs - samples[i - 1].tMs).coerceIn(0, 100)) / 1000f
            r = integrateGyro(r, samples[i], dtSec)
            r = correctWithAccel(r, samples[i], dtSec)
            raw.add(r.copyOf())
        }

        // Re-reference so the FIRST sample is the origin (identity).
        // Every sample becomes: inverse(R0) * R_i  -> R0 maps to identity.
        val r0inv = transpose(raw.first())   // rotation matrices: inverse == transpose
        val result = ArrayList<FloatArray>(samples.size)
        for (m in raw) {
            result.add(orthonormalize(multiply(r0inv, m)))
        }
        return result
    }

    /**
     * The same, turned by the gyro alone, each step at the average of the rates either end of
     * it; the first sample is the origin. For the club: at the top and in the downswing its
     * accelerometer passes through 1g without pointing at the ground, and leaning on it there
     * put the shaft up to 6 degrees out in simulated swings, against 0.2 this way. The sensor
     * takes the gyro's own zero error out before each swing, so there's little drift to correct.
     */
    fun fromGyro(samples: List<ImuSample>): List<FloatArray> {
        if (samples.isEmpty()) return emptyList()
        val result = ArrayList<FloatArray>(samples.size)
        var r = identity()
        result.add(r)
        for (i in 1 until samples.size) {
            val a = samples[i - 1]
            val b = samples[i]
            val dtSec = (b.tMs - a.tMs).coerceIn(0, 100) / 1000f
            val between = b.copy(gx = (a.gx + b.gx) / 2f, gy = (a.gy + b.gy) / 2f, gz = (a.gz + b.gz) / 2f)
            r = integrateGyro(r, between, dtSec)
            result.add(r)
        }
        return result
    }

    /** Transpose of a row-major 3x3 — for a rotation matrix this is its inverse. */
    private fun transpose(m: FloatArray) = floatArrayOf(
        m[0], m[3], m[6],
        m[1], m[4], m[7],
        m[2], m[5], m[8]
    )

    /** Decomposes a rotation matrix into [roll (about X), pitch (about Y), yaw (about Z)] degrees. */
    fun eulerAnglesDeg(r: FloatArray): FloatArray {
        val pitch = -asin(r[6].coerceIn(-1f, 1f))
        val roll = atan2(r[7], r[8])
        val yaw = atan2(r[3], r[0])
        return floatArrayOf(
            Math.toDegrees(roll.toDouble()).toFloat(),
            Math.toDegrees(pitch.toDouble()).toFloat(),
            Math.toDegrees(yaw.toDouble()).toFloat()
        )
    }

    private fun initialOrientation(first: ImuSample): FloatArray {
        val measuredDown = normalize(floatArrayOf(first.ax, first.ay, first.az))
        return rotationAligning(measuredDown, WORLD_DOWN)
    }

    private fun integrateGyro(r: FloatArray, sample: ImuSample, dtSec: Float): FloatArray {
        if (dtSec <= 0f) return r

        val omega = floatArrayOf(
            Math.toRadians(sample.gx.toDouble()).toFloat(),
            Math.toRadians(sample.gy.toDouble()).toFloat(),
            Math.toRadians(sample.gz.toDouble()).toFloat()
        )
        val theta = length(omega) * dtSec
        if (theta < 1e-6f) return r

        val axis = normalize(omega)
        val dR = rotationFromAxisAngle(axis, theta)
        return orthonormalize(multiply(r, dR))
    }

    private fun correctWithAccel(r: FloatArray, sample: ImuSample, dtSec: Float): FloatArray {
        val measured = floatArrayOf(sample.ax, sample.ay, sample.az)
        val mag = length(measured)
        if (mag < ACCEL_GATE_MIN || mag > ACCEL_GATE_MAX) return r

        val measuredWorldDown = normalize(multiplyVec(r, normalize(measured)))
        val dotVal = dot(measuredWorldDown, WORLD_DOWN).coerceIn(-1f, 1f)
        val errorAngle = acos(dotVal)
        if (errorAngle < 1e-4f) return r

        var axis = cross(measuredWorldDown, WORLD_DOWN)
        // cross() is proportional to sin(errorAngle), which is ~0 both at 0 deg AND
        // at 180 deg -- using it directly as the correction axis/magnitude would leave
        // almost no restoring torque near a flip, so drift that overshoots past
        // ~90 deg could get stuck there instead of recovering. Using the actual angle
        // (acos) avoids that, falling back to an arbitrary perpendicular axis in the
        // degenerate near-180-deg case where cross() is ~0 despite a large error.
        if (length(axis) < 1e-5f) axis = perpendicularOf(measuredWorldDown)
        axis = normalize(axis)

        val gain = (CORRECTION_GAIN_PER_SECOND * dtSec).coerceAtMost(0.5f)
        val rCorr = rotationFromAxisAngle(axis, errorAngle * gain)
        return orthonormalize(multiply(rCorr, r))
    }

    // --- Minimal vector/matrix helpers (row-major 3x3) ---

    private fun length(v: FloatArray) = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])

    private fun normalize(v: FloatArray): FloatArray {
        val len = length(v)
        if (len < 1e-9f) return floatArrayOf(0f, 0f, 0f)
        return floatArrayOf(v[0] / len, v[1] / len, v[2] / len)
    }

    private fun cross(a: FloatArray, b: FloatArray) = floatArrayOf(
        a[1] * b[2] - a[2] * b[1],
        a[2] * b[0] - a[0] * b[2],
        a[0] * b[1] - a[1] * b[0]
    )

    private fun dot(a: FloatArray, b: FloatArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]

    private fun identity() = floatArrayOf(
        1f, 0f, 0f,
        0f, 1f, 0f,
        0f, 0f, 1f
    )

    /** Row-major 3x3 * 3x3. */
    private fun multiply(a: FloatArray, b: FloatArray): FloatArray {
        val out = FloatArray(9)
        for (row in 0..2) {
            for (col in 0..2) {
                var sum = 0f
                for (k in 0..2) sum += a[row * 3 + k] * b[k * 3 + col]
                out[row * 3 + col] = sum
            }
        }
        return out
    }

    /** Row-major 3x3 * 3x1. */
    private fun multiplyVec(m: FloatArray, v: FloatArray) = floatArrayOf(
        m[0] * v[0] + m[1] * v[1] + m[2] * v[2],
        m[3] * v[0] + m[4] * v[1] + m[5] * v[2],
        m[6] * v[0] + m[7] * v[1] + m[8] * v[2]
    )

    /** Rodrigues' rotation formula: exact rotation by `theta` radians about unit `axis`. */
    private fun rotationFromAxisAngle(axis: FloatArray, theta: Float): FloatArray {
        val (x, y, z) = axis
        val s = sin(theta)
        val c = cos(theta)
        val t = 1 - c
        return floatArrayOf(
            t * x * x + c, t * x * y - s * z, t * x * z + s * y,
            t * x * y + s * z, t * y * y + c, t * y * z - s * x,
            t * x * z - s * y, t * y * z + s * x, t * z * z + c
        )
    }

    /** Minimal rotation mapping unit vector `from` onto unit vector `to`. */
    private fun rotationAligning(from: FloatArray, to: FloatArray): FloatArray {
        if (length(from) < 1e-9f) return identity()
        val c = dot(from, to).coerceIn(-1f, 1f)
        val axis = cross(from, to)
        val axisLen = length(axis)
        if (axisLen < 1e-6f) {
            // Already aligned, or exactly opposite (180 degrees -- pick any perpendicular axis).
            return if (c > 0f) identity() else rotationFromAxisAngle(perpendicularOf(from), Math.PI.toFloat())
        }
        return rotationFromAxisAngle(normalize(axis), acos(c))
    }

    private fun perpendicularOf(v: FloatArray): FloatArray {
        val candidate = if (kotlin.math.abs(v[0]) < 0.9f) floatArrayOf(1f, 0f, 0f) else floatArrayOf(0f, 1f, 0f)
        return normalize(cross(v, candidate))
    }

    /** Gram-Schmidt re-orthonormalization to counter float drift after repeated multiplies. */
    private fun orthonormalize(m: FloatArray): FloatArray {
        var x = floatArrayOf(m[0], m[3], m[6])
        var y = floatArrayOf(m[1], m[4], m[7])

        x = normalize(x)
        y = normalize(floatArrayOf(y[0] - dot(x, y) * x[0], y[1] - dot(x, y) * x[1], y[2] - dot(x, y) * x[2]))
        val z = cross(x, y)

        return floatArrayOf(
            x[0], y[0], z[0],
            x[1], y[1], z[1],
            x[2], y[2], z[2]
        )
    }

    private operator fun FloatArray.component1() = this[0]
    private operator fun FloatArray.component2() = this[1]
    private operator fun FloatArray.component3() = this[2]
}
