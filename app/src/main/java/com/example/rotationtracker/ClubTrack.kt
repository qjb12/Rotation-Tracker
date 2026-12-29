package com.example.rotationtracker

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Where the club went, not just how it was turned: the sensor's own movement from address to
 * impact, by adding up its accelerometer twice, and from it the hands (up the shaft) and the
 * clubhead (down it).
 *
 * Adding up drifts, so it's pinned at both ends: the club is still at address, and at impact
 * the clubhead is back where it started, at the ball. In the downswing the accelerometer
 * passes its 16 g limit; the axis that's pinned reads low from there, so what's missing along
 * that axis is filled in by however much brings the clubhead back to the ball.
 *
 * In simulated swings with realistic sensor errors the clubhead comes out within 7-12 cm
 * (rms), and how far apart the hands are going back and coming down within 1-3 cm.
 *
 * Positions are in meters from the clubhead at address, in the address frame: along the
 * target axis, level toward the golfer, and up. NaN outside [start]..[impact].
 */
class ClubTrack private constructor(
    /** The still moment at address it's measured from. */
    val start: Int,
    val impact: Int,
    /**
     * Where the swing changes direction: the hands, having gone back, start down. The shaft
     * usually keeps going a little longer. Null if it couldn't be told.
     */
    val handsTurn: Int?,
    val handsTarget: FloatArray,
    val handsGolfer: FloatArray,
    val handsUp: FloatArray,
    /**
     * Up the shaft (clubhead to grip): what the positions are worked out with, and what puts
     * the clubhead on the ball at impact.
     */
    val shaftTarget: FloatArray,
    val shaftGolfer: FloatArray,
    val shaftUp: FloatArray,
    /** Middle of the hands to the clubhead, along the shaft. */
    val reachM: Float
) {

    companion object {
        /** Butt of the grip to the middle of the hands. */
        const val GRIP_TO_HANDS_M = 0.11f

        private const val MIN_RATE_HZ = 500f
        private const val MAX_GAP_MS = 15L
        /** Address: the stillest stretch this long, within this long before the takeaway. */
        private const val STILL_MS = 100
        private const val STILL_SEARCH_MS = 1200
        private const val STILL_MARGIN_MS = 25
        /** Each ms earlier counts as this much more movement (deg/s): less time to drift is better. */
        private const val EARLIER_COST_DPS = 0.02
        /** Turning faster than this, the club wasn't still. */
        private const val STILL_MAX_DPS = 20.0
        private const val GRAVITY_MIN = 8.8
        private const val GRAVITY_MAX = 10.8
        /** Readings at or past this are the accelerometer's 16 g limit (a calibrated one reads a little under). */
        private const val CLIP_MS2 = 150f

        /** The clubhead ending up further than this from the ball means the numbers can't be trusted. */
        private const val MAX_LEFT_OVER_M = 0.5
        /** In a swing the sensor travels at least this far; less, and it's data with no movement in it. */
        private const val MIN_TRAVEL_M = 0.3
        private const val MAX_TRAVEL_M = 3.0

        /** The hands count as coming back down at this speed: slower is lost in the drift. */
        private const val HANDS_DOWN_MPS = 0.2
        /** The way the hands were going is taken over their last this much travel. */
        private const val HANDS_BACK_OVER_M = 0.10
        private const val HANDS_SPEED_OVER_MS = 8

        /**
         * [shaft]: unit vector up the shaft, sensor axes. [target], [golfer], [up]: the address
         * frame's axes, in the frame [matrices] (OrientationEstimator.fromGyro: the
         * accelerometer says nothing about "down" while the club is moving) turn sensor axes
         * into. [turnaround]: where the
         * shaft stops going back. [belowHandsM]: from the middle of the hands down to the
         * sensor. Null when the recording can't support it.
         */
        fun of(
            samples: List<ImuSample>,
            matrices: List<FloatArray>,
            shaft: FloatArray,
            target: FloatArray,
            golfer: FloatArray,
            up: FloatArray,
            takeaway: Int,
            turnaround: Int,
            impact: Int,
            clubLengthM: Float,
            belowHandsM: Float
        ): ClubTrack? {
            val n = samples.size
            if (impact >= n || turnaround >= impact) return null
            val spanMs = samples[n - 1].tMs - samples[0].tMs
            if (spanMs <= 0) return null
            val perMs = (n - 1) / spanMs.toFloat()
            if (perMs * 1000f < MIN_RATE_HZ) return null
            fun count(ms: Int) = max(1, (ms * perMs).roundToInt())

            // The stillest moment before the club goes: gravity and "not moving" both come from it.
            val window = count(STILL_MS)
            val lastStart = min(takeaway, n - 1) - window
            if (lastStart < 0) return null
            val rate = DoubleArray(n) { val s = samples[it]; sqrt((s.gx * s.gx + s.gy * s.gy + s.gz * s.gz).toDouble()) }
            var stillFrom = -1
            var stillest = Double.MAX_VALUE
            var sum = 0.0
            val first = max(0, lastStart - count(STILL_SEARCH_MS))
            for (k in first until first + window) sum += rate[k]
            for (i in first..lastStart) {
                if (i > first) sum += rate[i + window - 1] - rate[i - 1]
                val score = sum / window + EARLIER_COST_DPS * (lastStart - i) / perMs
                if (score < stillest) { stillest = score; stillFrom = i }
            }
            if ((stillFrom until stillFrom + window).sumOf { rate[it] } / window > STILL_MAX_DPS) return null
            val start = stillFrom + window / 2
            for (i in start + 1..impact) if (samples[i].tMs - samples[i - 1].tMs > MAX_GAP_MS) return null

            val gravity = DoubleArray(3)
            // Not the window's end: the stillest stretch runs right up to the takeaway, and even
            // 2 ms of its push taken for gravity is 10 cm by the top.
            val settled = window - count(STILL_MARGIN_MS)
            for (i in stillFrom until stillFrom + settled) {
                val a = turn(matrices[i], samples[i].ax.toDouble(), samples[i].ay.toDouble(), samples[i].az.toDouble())
                for (k in 0..2) gravity[k] += a[k] / settled
            }
            if (length(gravity) !in GRAVITY_MIN..GRAVITY_MAX) return null

            val size = impact - start + 1
            val pos = Array(size) { DoubleArray(3) }
            val shaftDir = Array(size) { DoubleArray(3) }
            /** What one unit of missing acceleration, growing steadily while the limit is hit, adds up to. */
            val fill = Array(size) { DoubleArray(3) }
            val drift = DoubleArray(size)
            val v = DoubleArray(3)
            val p = DoubleArray(3)
            var before = DoubleArray(3)
            val fillV = DoubleArray(3)
            val fillP = DoubleArray(3)
            var pinnedMs = 0.0
            var elapsed = 0.0
            for (i in start..impact) {
                val s = samples[i]
                val r = matrices[i]
                val dt = if (i == start) 0.0 else (s.tMs - samples[i - 1].tMs) / 1000.0
                val now = turn(r, s.ax.toDouble(), s.ay.toDouble(), s.az.toDouble())
                val pinned = doubleArrayOf(pinnedSign(s.ax), pinnedSign(s.ay), pinnedSign(s.az))
                val clipped = pinned.any { it != 0.0 }
                pinnedMs = if (clipped) pinnedMs + dt * 1000.0 else 0.0
                val missing = turn(r, pinned[0], pinned[1], pinned[2])
                elapsed += dt
                val at = i - start
                for (k in 0..2) {
                    val a = now[k] - gravity[k]
                    val nextV = v[k] + (a + before[k]) * dt / 2
                    p[k] += (v[k] + nextV) * dt / 2
                    v[k] = nextV
                    before[k] = a
                    fillV[k] += missing[k] * pinnedMs * dt
                    fillP[k] += fillV[k] * dt
                    pos[at][k] = p[k]
                    fill[at][k] = fillP[k]
                }
                drift[at] = elapsed * elapsed
                shaftDir[at] = turn(r, shaft[0].toDouble(), shaft[1].toDouble(), shaft[2].toDouble())
            }

            // The clubhead has to come back to the ball. First, however much of the pinned
            // axis' missing reading does that best; the rest is drift, which grows as time squared.
            val reach = clubLengthM - GRIP_TO_HANDS_M
            val toHead = (reach - belowHandsM).toDouble()
            val end = size - 1
            val gap = DoubleArray(3) { pos[end][it] - shaftDir[end][it] * toHead + shaftDir[0][it] * toHead }
            val fillSize = dot(fill[end], fill[end])
            val amount = if (fillSize > 1e-12) max(0.0, -dot(gap, fill[end]) / fillSize) else 0.0
            val left = DoubleArray(3) { gap[it] + amount * fill[end][it] }
            if (length(left) > MAX_LEFT_OVER_M) return null

            val hands = Array(size) { DoubleArray(3) }
            var travel = 0.0
            for (at in 0..end) {
                val share = drift[at] / drift[end]
                val sensor = DoubleArray(3) { pos[at][it] + amount * fill[at][it] - left[it] * share }
                travel = max(travel, length(sensor))
                // From the clubhead at address; the hands are up the shaft from the sensor.
                for (k in 0..2) hands[at][k] = sensor[k] + shaftDir[0][k] * toHead + shaftDir[at][k] * belowHandsM
            }
            if (travel !in MIN_TRAVEL_M..MAX_TRAVEL_M) return null

            fun along(of: Array<DoubleArray>, axis: FloatArray) = FloatArray(n) { i ->
                if (i in start..impact) {
                    val h = of[i - start]
                    (h[0] * axis[0] + h[1] * axis[1] + h[2] * axis[2]).toFloat()
                } else {
                    Float.NaN
                }
            }
            val turnAt = handsTurn(samples, hands, start, turnaround, ::count)
            return ClubTrack(
                start, impact, turnAt,
                along(hands, target), along(hands, golfer), along(hands, up),
                along(shaftDir, target), along(shaftDir, golfer), along(shaftDir, up), reach
            )
        }

        /** First time, around the top, the hands move back against the way they'd been going. */
        private fun handsTurn(
            samples: List<ImuSample>, hands: Array<DoubleArray>, start: Int, turnaround: Int, count: (Int) -> Int
        ): Int? {
            val half = count(HANDS_SPEED_OVER_MS)
            val from = max(count(150), turnaround - start - count(250)).coerceAtLeast(half)
            val to = min(hands.size - half - 1, turnaround - start + count(100))
            var behind = 0
            for (i in from until to) {
                while (behind + 1 < i && distance(hands[i], hands[behind + 1]) >= HANDS_BACK_OVER_M) behind++
                val back = DoubleArray(3) { hands[i][it] - hands[behind][it] }
                val far = length(back)
                if (far < HANDS_BACK_OVER_M / 2) continue
                val dt = (samples[start + i + half].tMs - samples[start + i - half].tMs) / 1000.0
                if (dt <= 0.0) continue
                val speed = (0..2).sumOf { (hands[i + half][it] - hands[i - half][it]) * back[it] } / far / dt
                if (speed < -HANDS_DOWN_MPS) return start + i
            }
            return null
        }

        private fun pinnedSign(a: Float) = if (abs(a) < CLIP_MS2) 0.0 else if (a > 0f) 1.0 else -1.0

        private fun turn(r: FloatArray, x: Double, y: Double, z: Double) = doubleArrayOf(
            r[0] * x + r[1] * y + r[2] * z, r[3] * x + r[4] * y + r[5] * z, r[6] * x + r[7] * y + r[8] * z
        )

        private fun dot(a: DoubleArray, b: DoubleArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
        private fun length(a: DoubleArray) = sqrt(dot(a, a))
        private fun distance(a: DoubleArray, b: DoubleArray) =
            length(doubleArrayOf(a[0] - b[0], a[1] - b[1], a[2] - b[2]))
    }
}
