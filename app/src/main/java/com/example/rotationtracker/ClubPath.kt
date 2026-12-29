package com.example.rotationtracker

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Where the clubhead and hands went through a swing: positions in meters from the ball, X
 * along the target line (+ toward the target), Y level toward the golfer and Z up from the
 * ground. A camera in front of the golfer sees X and Z ([ClubGaugesView]), one down the line
 * Y and Z ([PlaneTraceView]). Mirrored to a right-hander's view like everything else (the
 * frame comes from the backswing, so a left-hander's swing reads the same way round).
 *
 * Where the recording allows it the hands are measured, from the sensor's own movement
 * ([ClubTrack]): the path then shows the club narrowing as the hands start down ahead of it.
 *
 * Otherwise ([measured] is false) only the shaft's direction is known, and the hands are
 * modeled: they swing round a fixed circle (arms' length, on a plane through the target
 * line tilted back like the arms at address), as far round as half the club's arc. The clubhead is the measured shaft hung off those
 * hands, so the path's shape -- inside or outside, the loop between backswing and
 * downswing -- comes from how the shaft actually swung. Through the downswing the hands
 * are eased to where the measured shaft at impact puts the clubhead back on the ball.
 */
class ClubPath private constructor(
    val headX: FloatArray,
    val headY: FloatArray,
    val headZ: FloatArray,
    val handsX: FloatArray,
    val handsY: FloatArray,
    val handsZ: FloatArray,
    /** Where the path starts: the last still moment at address before the takeaway. */
    val start: Int,
    /** Where the hands start down ([ClubSwingAnalysis.Phases.top]) and, a little later, the shaft turns around. */
    val top: Int,
    val turnaround: Int,
    val impact: Int,
    /** The shaft at address, down the line (toward the golfer, up): the address plane's direction. */
    val addressY: Float,
    val addressZ: Float,
    /** The hands were measured, not modeled. */
    val measured: Boolean
) {

    companion object {
        /** Shoulder to hands, roughly: the radius the modeled hands swing round. */
        const val HAND_RADIUS_M = 0.62f
        /** The modeled hands' plane leans back toward the golfer by this, like arms hanging from the shoulders. */
        private const val ARM_LEAN_Y = 0.3f
        /** The hands go round half as far as the club (wrists hinge the other half). */
        private const val HAND_SHARE = 0.5f
        private const val MAX_HAND_TURN_DEG = 150f

        /** The path, or null when there's no frame or the swing never reached impact. */
        fun of(a: ClubSwingAnalysis): ClubPath? {
            if (a.quality.frameIssue != null) return null
            val p = a.phases ?: return null
            val impact = p.impact ?: return null
            val n = a.timesMs.size
            if (n == 0 || impact >= n || p.turnaround >= impact) return null

            // Onto the face's target line when the face was measured (a forward press
            // swings the shaft's own upright plane round).
            val yaw = Math.toRadians(a.aimYawDeg.toDouble())
            val cy = cos(yaw).toFloat()
            val sy = sin(yaw).toFloat()
            fun shaft(i: Int) = floatArrayOf(
                cy * a.shaftAlongTarget[i] + sy * a.shaftTowardGolfer[i],
                -sy * a.shaftAlongTarget[i] + cy * a.shaftTowardGolfer[i],
                a.shaftUp[i]
            )

            val length = a.clubLengthM
            val s0 = shaft(0)
            // Hands at address: up the shaft from the ball.
            val hands0 = floatArrayOf(length * s0[0], length * s0[1], length * s0[2])
            // Hand circle: up from the hands at address, leaning back toward the golfer.
            val dNorm = sqrt(ARM_LEAN_Y * ARM_LEAN_Y + 1f)
            val d = floatArrayOf(0f, ARM_LEAN_Y / dNorm, 1f / dNorm)
            val r = HAND_RADIUS_M
            val center = floatArrayOf(hands0[0] + r * d[0], hands0[1] + r * d[1], hands0[2] + r * d[2])
            fun modelHands(i: Int): FloatArray {
                val phi = Math.toRadians((a.arcDeg[i] * HAND_SHARE).coerceIn(-MAX_HAND_TURN_DEG, MAX_HAND_TURN_DEG).toDouble())
                val c = cos(phi).toFloat()
                val s = sin(phi).toFloat()
                // Back (away from the target, -x) as they rise.
                return floatArrayOf(
                    center[0] - r * (c * d[0] + s),
                    center[1] - r * c * d[1],
                    center[2] - r * c * d[2]
                )
            }

            a.track?.let { return measured(a, it, p, ::shaft, ::modelHands, cy, sy) }

            // Where the hands must be at impact for the measured shaft to put the clubhead on the ball.
            val sImpact = shaft(impact)
            val modelAtImpact = modelHands(impact)
            val fix = FloatArray(3) { length * sImpact[it] - modelAtImpact[it] }
            val tTop = a.timesMs[p.turnaround]
            val tImpact = a.timesMs[impact]

            val head = Array(3) { FloatArray(n) }
            val hands = Array(3) { FloatArray(n) }
            for (i in 0 until n) {
                val h = modelHands(i)
                val w = when {
                    i <= p.turnaround -> 0f
                    i >= impact -> 1f
                    else -> smoothstep((a.timesMs[i] - tTop).toFloat() / (tImpact - tTop).coerceAtLeast(1L))
                }
                val s = shaft(i)
                for (k in 0..2) {
                    hands[k][i] = h[k] + w * fix[k]
                    head[k][i] = hands[k][i] - length * s[k]
                }
            }

            return ClubPath(
                head[0], head[1], head[2], hands[0], hands[1], hands[2],
                pathStart(a, p), p.top, p.turnaround, impact, s0[1], s0[2], measured = false
            )
        }

        private fun pathStart(a: ClubSwingAnalysis, p: ClubSwingAnalysis.Phases) =
            (p.takeaway downTo 0).firstOrNull { abs(a.arcDeg[it]) < 1f } ?: p.takeaway

        /** The path from the tracked hands; past impact, where tracking ends, they carry on as modeled. */
        private fun measured(
            a: ClubSwingAnalysis, track: ClubTrack, p: ClubSwingAnalysis.Phases,
            shaft: (Int) -> FloatArray, modelHands: (Int) -> FloatArray, cy: Float, sy: Float
        ): ClubPath {
            val n = a.timesMs.size
            fun turned(target: Float, golfer: Float, up: Float) = floatArrayOf(cy * target + sy * golfer, -sy * target + cy * golfer, up)
            fun tracked(i: Int) = turned(track.handsTarget[i], track.handsGolfer[i], track.handsUp[i])
            fun trackedShaft(i: Int) = turned(track.shaftTarget[i], track.shaftGolfer[i], track.shaftUp[i])
            val last = tracked(track.impact)
            val shaftLast = trackedShaft(track.impact)
            // The two readings of the shaft part by a degree or so by impact; carried on, so the club doesn't jump.
            val shaftThen = shaft(track.impact)
            val modelLast = modelHands(track.impact)
            val head = Array(3) { FloatArray(n) }
            val hands = Array(3) { FloatArray(n) }
            for (i in 0 until n) {
                val h = when {
                    i <= track.start -> tracked(track.start)
                    i <= track.impact -> tracked(i)
                    else -> modelHands(i).let { m -> FloatArray(3) { last[it] + m[it] - modelLast[it] } }
                }
                val s = when {
                    i < track.start -> shaft(i)
                    i <= track.impact -> trackedShaft(i)
                    else -> shaft(i).let { now -> FloatArray(3) { now[it] + shaftLast[it] - shaftThen[it] } }
                }
                for (k in 0..2) {
                    hands[k][i] = h[k]
                    head[k][i] = h[k] - track.reachM * s[k]
                }
            }
            val s0 = trackedShaft(track.start)
            return ClubPath(
                head[0], head[1], head[2], hands[0], hands[1], hands[2],
                maxOf(pathStart(a, p), track.start), p.top, p.turnaround, track.impact, s0[1], s0[2], measured = true
            )
        }

        private fun smoothstep(t: Float): Float {
            val x = t.coerceIn(0f, 1f)
            return x * x * (3f - 2f * x)
        }
    }
}
