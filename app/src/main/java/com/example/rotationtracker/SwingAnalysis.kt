package com.example.rotationtracker

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Everything the app concludes from one hip-sensor swing, beyond the raw orientation
 * trace. Only metrics that rotation + gravity can support with high confidence live
 * here -- nothing that needs double-integrating acceleration into position.
 *
 * Axis assumptions (the same ones the rest of the app already relies on, after
 * swapXAndYAxes): body Y lies along the pelvis' long axis, X runs hip to hip and Z
 * front to back. Which way along those lines each axis points depends on how the
 * clip is worn, so that's never assumed; each swing settles it. The first real move
 * is the backswing, and the pelvis bends toward the ball at address. "Lead hip" then
 * follows for either hand: it's the hip that moves toward the ball in the backswing.
 *
 * Three per-sample angle series are derived:
 *  - turn: rotation of the hip line about the address pelvis axis, unwrapped, + =
 *    backswing. Same quantity as the old Euler "turn" in the normal range, but it
 *    doesn't fold back past 90 deg in a full follow-through.
 *  - forward bend: tilt of the pelvis axis toward the ball, measured against gravity
 *    (so it's absolute, not relative to address).
 *  - lead-hip height: angle of the hip-to-hip line against the horizon, + = lead hip
 *    higher -- literally which hip sits higher, as a face-on camera would see it.
 * With a [BodyMount] from the stand-up reading, the clip's lean on the belt is taken
 * out first, so 0 deg of bend / hip height means "as you stand up straight"; without
 * one, the sensor's own axes stand in for the pelvis'.
 * Bend and lead-hip height need the sensor roughly upright at address; when it isn't
 * (see [Quality.addressTiltDeg]) they're left null rather than shown wrong.
 */
class SwingAnalysis private constructor(
    val timesMs: LongArray,
    val turnDeg: FloatArray,
    /** How fast the hips are rotating about the pelvis axis, whichever way they're going. */
    val hipSpeedDegPerSec: FloatArray,
    val forwardBendDeg: FloatArray?,
    val leadHipUpDeg: FloatArray?,
    val phases: Phases?,
    val summary: Summary,
    val quality: Quality
) {

    /** Sample indices of the swing's key moments. */
    data class Phases(
        val takeaway: Int,
        val top: Int,
        /** Peak downswing hip speed; null if the capture ends at the top. */
        val peakSpeed: Int?,
        /** Most open the hips get after the top. */
        val maxOpen: Int
    )

    /** Headline numbers. Anything that can't be measured for this swing is null. */
    data class Summary(
        val peakTurnDeg: Float,
        val maxOpenDeg: Float?,
        val rotationRangeDeg: Float?,
        val peakHipSpeedDegPerSec: Float?,
        val peakSpeedAfterTopMs: Long?,
        val backswingMs: Long?,
        val tempoRatio: Float?,
        val setupForwardBendDeg: Float?,
        val setupLeadHipUpDeg: Float?,
        /** Forward bend lost between address and peak hip speed (+ = lost, i.e. stood up). */
        val bendLossDeg: Float?,
        val leadHipUpAtTopDeg: Float?,
        val leadHipUpAtPeakSpeedDeg: Float?
    ) : SwingSummary {
        /** A swing was found and the hips came through after the top. */
        override val counts: Boolean get() = maxOpenDeg != null
    }

    data class Quality(
        val sampleCount: Int,
        val sampleRateHz: Float,
        val maxGapMs: Long,
        val hasGaps: Boolean,
        /** Full-scale limit (deg/s) the gyro was pinned at, or null if it never clipped. */
        val gyroSaturatedAtDps: Float?,
        /** Peak rotation rate while the golfer should have been still at address. */
        val setupMotionDps: Float,
        val movedAtSetup: Boolean,
        /** Average accelerometer magnitude while still at address (~9.81 when gravity is present). */
        val addressAccelMs2: Float,
        /** How far the pelvis axis was from vertical at address. */
        val addressTiltDeg: Float,
        /** Why bend / lead-hip height aren't available, or null when they are. */
        val postureIssue: PostureIssue?,
        val swingDetected: Boolean
    ) {
        val postureAvailable: Boolean get() = postureIssue == null
    }

    enum class PostureIssue {
        /** The accelerometer data has gravity subtracted out, so there's nothing to measure posture against. */
        NO_GRAVITY,
        /** The sensor was far from upright at address, so the mount doesn't match the model. */
        NOT_UPRIGHT
    }

    companion object {
        /** A hip turn smaller than this isn't treated as a swing. */
        const val MIN_SWING_TURN_DEG = 10f
        /**
         * The backswing is the first move past this share of the swing's largest angle
         * (never under the floor): clear of a forward press in a full swing, while a
         * short swing's small backswing still counts.
         */
        private const val BACKSWING_SHARE_OF_LARGEST = 0.15f
        private const val BACKSWING_MIN_DEG = 5f
        /**
         * Beyond this the sensor clearly wasn't sitting upright on the belt at address
         * (a golf-posture pelvis tilts well under this), so posture isn't reported.
         */
        const val MAX_PLAUSIBLE_ADDRESS_TILT_DEG = 45f
        /** A still accelerometer reads 1 g; well outside this, gravity isn't in the data. */
        private const val GRAVITY_MIN_MS2 = 8.8f
        private const val GRAVITY_MAX_MS2 = 10.8f
        /** Pelvis rotation above this before takeaway means the golfer wasn't still. */
        const val SETUP_MOTION_LIMIT_DPS = 20f
        /**
         * Starting points for labelling posture change, to be tuned against real
         * captures: under SLIGHT the bend counts as held, past CLEAR as early extension.
         */
        const val BEND_LOSS_SLIGHT_DEG = 3f
        const val BEND_LOSS_CLEAR_DEG = 6f

        private val GYRO_FULL_SCALES_DPS = floatArrayOf(250f, 500f, 1000f, 2000f, 4000f)

        /**
         * [samples] must already be axis-corrected (swapXAndYAxes) and [matrices] from
         * OrientationEstimator on those same samples. [mount] is the session's stand-up
         * reading, if one was taken.
         */
        fun analyze(samples: List<ImuSample>, matrices: List<FloatArray>, mount: BodyMount? = null): SwingAnalysis {
            require(samples.size == matrices.size) { "samples and matrices must line up" }
            // Clipping is judged on the readings exactly as the sensor reported them (a
            // pinned axis stops looking flat once mixed with the others); everything else
            // in the pelvis' own frame.
            val gyroSaturatedAt = detectGyroSaturation(samples)
            val body = if (mount == null) samples else samples.map { mount.toBody(it) }
            val orientation = if (mount == null) matrices else matrices.map { mount.toBody(it) }
            val n = body.size
            val times = LongArray(n) { body[it].tMs }

            val rawTurn = turnSeries(orientation)
            val backswingSign = backswingDirection(rawTurn)
            val turn = FloatArray(n) { rawTurn[it] * backswingSign }
            val peakTurnIndex = if (n == 0) -1 else turn.indices.maxBy { turn[it] }
            val peakTurn = if (peakTurnIndex >= 0) turn[peakTurnIndex] else 0f
            val swingDetected = peakTurn >= MIN_SWING_TURN_DEG

            val takeaway = if (swingDetected) findTakeaway(turn, peakTurnIndex) else n
            val setupEnd = setupWindowEnd(body, takeaway)

            // Gravity at address, averaged over the still window, as a body-frame axis.
            // Only trusted when it really measures ~1 g: firmware that subtracts a
            // calibration baseline from the accelerometer leaves just noise here, and
            // noise has a direction too -- just a meaningless one.
            val accel = averageAccel(body, setupEnd)
            val accelMagnitude = accel?.let { length(it) } ?: 0f
            val hasGravity = accel != null && accelMagnitude in GRAVITY_MIN_MS2..GRAVITY_MAX_MS2
            // A still accelerometer reads 1 g pointing away from the ground: true up.
            val up = if (hasGravity && accel != null) normalize(accel) else null
            val addressTilt = up?.let { Math.toDegrees(acos(abs(it[1]).coerceAtMost(1f).toDouble())).toFloat() } ?: 0f
            val postureIssue = when {
                !hasGravity -> PostureIssue.NO_GRAVITY
                addressTilt > MAX_PLAUSIBLE_ADDRESS_TILT_DEG -> PostureIssue.NOT_UPRIGHT
                else -> null
            }
            val postureAvailable = postureIssue == null

            var bend: FloatArray? = null
            var leadHipUp: FloatArray? = null
            if (postureAvailable && up != null) {
                // The pelvis axis is whichever end of Y points up.
                val pelvisSign = if (up[1] < 0f) -1f else 1f
                // Bending toward the ball leans true up toward the pelvis' back, which
                // shows which end of Z faces the ball. (Past ~1 deg; a golfer standing
                // bolt upright gives no clue either way.)
                val frontSign = if (up[2] > 0.02f) -1f else 1f
                // The lead hip moves toward the ball in the backswing, so lead = front x
                // backswing axis, which puts the trail hip on this end of X.
                val trailSign = frontSign * backswingSign
                // "Toward the ball", fixed at address: the pelvis' front axis, levelled.
                val front = scale(normalize(sub(Z_AXIS, scale(up, dot(Z_AXIS, up)))), frontSign)
                val b = FloatArray(n)
                val l = FloatArray(n)
                for (i in 0 until n) {
                    val m = orientation[i]
                    // Pelvis long axis (body Y) in the address frame, projected into the
                    // vertical plane that faces the ball -- turning about its own axis
                    // doesn't change it, so a hip turn never reads as lost posture.
                    val y = scale(floatArrayOf(m[1], m[4], m[7]), pelvisSign)
                    b[i] = deg(atan2(dot(y, front), dot(y, up)))
                    // Hip line (body X, pointed at the trail hip) against the horizon: trail
                    // hip above horizontal means the lead hip is lower.
                    val x = scale(floatArrayOf(m[0], m[3], m[6]), trailSign)
                    l[i] = -deg(asin(dot(x, up).coerceIn(-1f, 1f)))
                }
                bend = b
                leadHipUp = l
            }

            val phases = if (swingDetected) findPhases(body, turn, takeaway, peakTurnIndex) else null
            val quality = assessQuality(body, setupEnd, gyroSaturatedAt, accelMagnitude, addressTilt, postureIssue, swingDetected)
            val summary = summarize(body, turn, bend, leadHipUp, phases, peakTurn, setupEnd)

            val hipSpeed = FloatArray(n) { abs(body[it].gy) }
            return SwingAnalysis(times, turn, hipSpeed, bend, leadHipUp, phases, summary, quality)
        }

        // --- Series ---

        /** Hip-line heading about the address pelvis axis, unwrapped across +-180. */
        private fun turnSeries(matrices: List<FloatArray>): FloatArray {
            val out = FloatArray(matrices.size)
            var previous = 0f
            for (i in matrices.indices) {
                val m = matrices[i]
                // Body X (hip line) in the address frame is column 0: (m[0], m[3], m[6]).
                // A pure rotation by a about Y maps X to (cos a, 0, -sin a).
                var angle = deg(atan2(-m[6], m[0]))
                if (i > 0) {
                    while (angle - previous > 180f) angle -= 360f
                    while (angle - previous < -180f) angle += 360f
                }
                out[i] = angle
                previous = angle
            }
            return out
        }

        /**
         * +1 if [turn] leaves address in the positive direction, else -1. A swing always
         * starts with the backswing, so that's the direction that counts as +. The sign
         * of the raw angle says nothing by itself: it depends on how the clip is worn and
         * which hand the golfer swings with. With no real move to go on, leaves it as is.
         */
        internal fun backswingDirection(turn: FloatArray): Float {
            var largest = 0f
            for (angle in turn) largest = max(largest, abs(angle))
            val threshold = max(BACKSWING_MIN_DEG, largest * BACKSWING_SHARE_OF_LARGEST)
            val firstMove = turn.firstOrNull { abs(it) >= threshold } ?: return 1f
            return if (firstMove < 0f) -1f else 1f
        }

        // --- Phases ---

        /** Last moment before the top where the hips were still essentially at address. */
        private fun findTakeaway(turn: FloatArray, top: Int): Int {
            val threshold = max(1.5f, turn[top] * 0.05f)
            for (i in top downTo 0) if (turn[i] <= threshold) return i
            return 0
        }

        private fun findPhases(samples: List<ImuSample>, turn: FloatArray, takeaway: Int, top: Int): Phases {
            val n = samples.size
            // Which way gy runs during the backswing; the downswing is the opposite.
            var backswingRate = 0.0
            for (i in takeaway..top) backswingRate += samples[i].gy
            val backswingSign = if (backswingRate >= 0.0) 1f else -1f

            var peakSpeed: Int? = null
            var best = 0f
            for (i in top until n) {
                val downswingRate = -backswingSign * samples[i].gy
                if (downswingRate > best) {
                    best = downswingRate
                    peakSpeed = i
                }
            }
            var maxOpen = top
            for (i in top until n) if (turn[i] < turn[maxOpen]) maxOpen = i
            return Phases(takeaway, top, peakSpeed?.takeIf { it > top }, maxOpen)
        }

        // --- Summary ---

        private fun summarize(
            samples: List<ImuSample>,
            turn: FloatArray,
            bend: FloatArray?,
            leadHipUp: FloatArray?,
            phases: Phases?,
            peakTurn: Float,
            setupEnd: Int
        ): Summary {
            val setupBend = bend?.let { averageOver(it, setupEnd) }
            val setupLead = leadHipUp?.let { averageOver(it, setupEnd) }
            if (phases == null) {
                return Summary(peakTurn, null, null, null, null, null, null, setupBend, setupLead, null, null, null)
            }

            val maxOpen = (-turn[phases.maxOpen]).takeIf { it > 0f } ?: 0f
            val peakSpeedIndex = phases.peakSpeed
            val peakSpeed = peakSpeedIndex?.let { abs(samples[it].gy) }
            val afterTop = peakSpeedIndex?.let { samples[it].tMs - samples[phases.top].tMs }
            val backswing = samples[phases.top].tMs - samples[phases.takeaway].tMs
            val tempo = if (afterTop != null && afterTop > 0 && backswing > 0) backswing / afterTop.toFloat() else null

            val bendLoss = if (bend != null && setupBend != null && peakSpeedIndex != null) {
                var minBend = Float.MAX_VALUE
                for (i in phases.top..peakSpeedIndex) minBend = minOf(minBend, bend[i])
                setupBend - minBend
            } else {
                null
            }

            return Summary(
                peakTurnDeg = peakTurn,
                maxOpenDeg = maxOpen,
                rotationRangeDeg = peakTurn + maxOpen,
                peakHipSpeedDegPerSec = peakSpeed,
                peakSpeedAfterTopMs = afterTop,
                backswingMs = backswing.takeIf { it > 0 },
                tempoRatio = tempo,
                setupForwardBendDeg = setupBend,
                setupLeadHipUpDeg = setupLead,
                bendLossDeg = bendLoss,
                leadHipUpAtTopDeg = leadHipUp?.get(phases.top),
                leadHipUpAtPeakSpeedDeg = if (leadHipUp != null && peakSpeedIndex != null) leadHipUp[peakSpeedIndex] else null
            )
        }

        // --- Quality ---

        private fun assessQuality(
            samples: List<ImuSample>,
            setupEnd: Int,
            gyroSaturatedAt: Float?,
            addressAccel: Float,
            addressTilt: Float,
            postureIssue: PostureIssue?,
            swingDetected: Boolean
        ): Quality {
            val n = samples.size
            val durationMs = if (n > 1) samples.last().tMs - samples.first().tMs else 0L
            val rate = if (durationMs > 0) (n - 1) * 1000f / durationMs else 0f
            val expectedInterval = if (n > 1) durationMs / (n - 1).toFloat() else 0f

            var maxGap = 0L
            for (i in 1 until n) maxGap = max(maxGap, samples[i].tMs - samples[i - 1].tMs)
            val hasGaps = n > 2 && maxGap > max(4f * expectedInterval, 15f)

            var setupMotion = 0f
            for (i in 0 until setupEnd.coerceAtMost(n)) setupMotion = max(setupMotion, gyroMagnitude(samples[i]))

            return Quality(
                sampleCount = n,
                sampleRateHz = rate,
                maxGapMs = maxGap,
                hasGaps = hasGaps,
                gyroSaturatedAtDps = gyroSaturatedAt,
                setupMotionDps = setupMotion,
                movedAtSetup = setupMotion > SETUP_MOTION_LIMIT_DPS,
                addressAccelMs2 = addressAccel,
                addressTiltDeg = addressTilt,
                postureIssue = postureIssue,
                swingDetected = swingDetected
            )
        }

        /**
         * A gyro axis pinned at a standard full-scale value (250/500/1000/2000/4000
         * deg/s) means it clipped: the real peak was higher than reported. Clipping
         * shows up as a flat run of *identical* readings at the limit -- a smooth peak
         * that merely tops out near a full-scale value doesn't count.
         */
        internal fun detectGyroSaturation(samples: List<ImuSample>): Float? {
            var maxAbs = 0f
            for (s in samples) maxAbs = max(maxAbs, max(abs(s.gx), max(abs(s.gy), abs(s.gz))))
            val scale = GYRO_FULL_SCALES_DPS.firstOrNull { maxAbs >= it * 0.98f && maxAbs <= it * 1.02f } ?: return null
            for (axis in 0..2) {
                var run = 1
                for (i in 1 until samples.size) {
                    val previous = axisValue(samples[i - 1], axis)
                    val current = axisValue(samples[i], axis)
                    if (abs(current) >= scale * 0.98f && abs(current - previous) < 0.005f) {
                        if (++run >= 3) return scale
                    } else {
                        run = 1
                    }
                }
            }
            return null
        }

        private fun axisValue(s: ImuSample, axis: Int) = when (axis) {
            0 -> s.gx
            1 -> s.gy
            else -> s.gz
        }

        // --- Setup window ---

        /**
         * End (exclusive) of the stretch treated as "still at address": everything
         * before takeaway, minus a short lead-in, capped at 300 ms. Falls back to the
         * first few samples when no swing was found.
         */
        private fun setupWindowEnd(samples: List<ImuSample>, takeaway: Int): Int {
            val n = samples.size
            if (n == 0) return 0
            val start = samples.first().tMs
            val limit = minOf(takeaway, n)
            var end = 0
            while (end < limit && samples[end].tMs - start <= 300L) end++
            // Drop the last 50 ms before takeaway: the hips start moving a touch before
            // the turn crosses the takeaway threshold.
            if (limit < n) {
                val cutoff = samples[limit.coerceAtMost(n - 1)].tMs - 50L
                while (end > 1 && samples[end - 1].tMs > cutoff) end--
            }
            return end.coerceAtLeast(1).coerceAtMost(n)
        }

        private fun averageAccel(samples: List<ImuSample>, end: Int): FloatArray? {
            if (end <= 0) return null
            var x = 0f; var y = 0f; var z = 0f
            for (i in 0 until end) { x += samples[i].ax; y += samples[i].ay; z += samples[i].az }
            return floatArrayOf(x / end, y / end, z / end)
        }

        private fun averageOver(values: FloatArray, end: Int): Float {
            val count = end.coerceIn(1, values.size)
            var sum = 0f
            for (i in 0 until count) sum += values[i]
            return sum / count
        }

        // --- Small vector helpers ---

        private val Z_AXIS = floatArrayOf(0f, 0f, 1f)

        private fun gyroMagnitude(s: ImuSample) = sqrt(s.gx * s.gx + s.gy * s.gy + s.gz * s.gz)
        private fun deg(rad: Float) = Math.toDegrees(rad.toDouble()).toFloat()
        private fun dot(a: FloatArray, b: FloatArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
        private fun length(v: FloatArray) = sqrt(dot(v, v))
        private fun scale(v: FloatArray, k: Float) = floatArrayOf(v[0] * k, v[1] * k, v[2] * k)
        private fun sub(a: FloatArray, b: FloatArray) = floatArrayOf(a[0] - b[0], a[1] - b[1], a[2] - b[2])
        private fun normalize(v: FloatArray): FloatArray {
            val len = length(v)
            return if (len < 1e-9f) floatArrayOf(0f, 0f, 0f) else scale(v, 1f / len)
        }

    }
}
