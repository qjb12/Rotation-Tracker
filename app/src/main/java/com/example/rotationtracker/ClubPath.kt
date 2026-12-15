package com.example.rotationtracker

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The clubhead's path through a swing as a down-the-line camera would see it: positions
 * in meters, [y] level from the ball toward the golfer and [z] up from the ground, the
 * ball at (0, 0). Mirrored to a right-hander's view like everything else (the frame
 * comes from the backswing, so a left-hander's swing reads the same way round).
 *
 * The club sensor measures the shaft's direction every sample but not where the hands
 * are, so the hands here are modeled: they swing round a fixed circle (arms' length,
 * on a plane through the target line tilted back like the arms at address), as far
 * round as half the club's arc. The clubhead is the measured shaft hung off those
 * hands, so the path's shape -- inside or outside, the loop between backswing and
 * downswing -- comes from how the shaft actually swung. Through the downswing the hands
 * are eased to where the measured shaft at impact puts the clubhead back on the ball.
 */
class ClubPath private constructor(
    val headY: FloatArray,
    val headZ: FloatArray,
    val handsY: FloatArray,
    val handsZ: FloatArray,
    /** Where the path starts: the last still moment at address before the takeaway. */
    val start: Int,
    val top: Int,
    val impact: Int,
    /** The shaft at address, down the line (toward the golfer, up): the address plane's direction. */
    val addressY: Float,
    val addressZ: Float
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
            if (n == 0 || impact >= n || p.top >= impact) return null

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

            // Where the hands must be at impact for the measured shaft to put the clubhead on the ball.
            val sImpact = shaft(impact)
            val modelAtImpact = modelHands(impact)
            val fix = FloatArray(3) { length * sImpact[it] - modelAtImpact[it] }
            val tTop = a.timesMs[p.top]
            val tImpact = a.timesMs[impact]

            val headY = FloatArray(n)
            val headZ = FloatArray(n)
            val handsY = FloatArray(n)
            val handsZ = FloatArray(n)
            for (i in 0 until n) {
                val h = modelHands(i)
                val w = when {
                    i <= p.top -> 0f
                    i >= impact -> 1f
                    else -> smoothstep((a.timesMs[i] - tTop).toFloat() / (tImpact - tTop).coerceAtLeast(1L))
                }
                val hy = h[1] + w * fix[1]
                val hz = h[2] + w * fix[2]
                val s = shaft(i)
                handsY[i] = hy
                handsZ[i] = hz
                headY[i] = hy - length * s[1]
                headZ[i] = hz - length * s[2]
            }

            val start = (p.takeaway downTo 0).firstOrNull { abs(a.arcDeg[it]) < 1f } ?: p.takeaway
            return ClubPath(headY, headZ, handsY, handsZ, start, p.top, impact, s0[1], s0[2])
        }

        private fun smoothstep(t: Float): Float {
            val x = t.coerceIn(0f, 1f)
            return x * x * (3f - 2f * x)
        }
    }
}
