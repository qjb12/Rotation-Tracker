package com.example.rotationtracker

import java.util.Locale
import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Simulated swings for the Preview player: both sensors' recordings of a swing built
 * from known motion, written exactly as the sensors would send them (raw axes, 1 kHz,
 * the session's readings and shared-clock stamp at the top). They go through the same
 * parsing and analysis as real swings, so every screen shows what it would for a real one.
 *
 * Club: the shaft swings about a plane through its address line while the club rolls
 * about its own shaft, the plane tipping steeper going back and flatter coming down, while
 * the hands swing round the shoulders and start down before the shaft does ([Style.lagMs]);
 * a strike's shock marks impact. Hips: the pelvis turns about its own long axis while
 * bent forward, starting just after the club and leading it down.
 */
object PreviewSwings {

    class Swing(val club: String, val hipCsv: String, val clubCsv: String, val hipSamples: Int, val clubSamples: Int, val durationMs: Long)

    /** One swing's character. Angles in degrees, times in ms. */
    class Style(
        val club: String,
        /** Shaft angle from the ground at address. */
        val lieDeg: Double,
        /** Hands pressed toward the target at address. */
        val forwardPressDeg: Double = 0.0,
        val topArcDeg: Double = 270.0,
        val backMs: Double = 820.0,
        val downMs: Double = 430.0,
        /** Face rolled open by the top, and still open at impact. */
        val openAtTopDeg: Double = 90.0,
        val openAtImpactDeg: Double = 2.0,
        /** The plane at the top against address (+ = steeper), and mid-downswing. */
        val topPlaneShiftDeg: Double = 3.0,
        val downPlaneShiftDeg: Double = -5.0,
        /** Hips start this long after the club, and start down this long before the club's top. */
        val hipDelayMs: Double = 20.0,
        val hipLeadMs: Double = 50.0,
        val hipTopDeg: Double = 45.0,
        val hipFinishOpenDeg: Double = 55.0,
        val bendDeg: Double = 28.0,
        val bendLossDeg: Double = 3.0,
        /** The hands start down this long before the shaft turns around. */
        val lagMs: Double = 60.0,
        val seed: Int = 1
    )

    /** The Preview player's swings, newest first: a few 7 irons, a driver or two, a wedge. */
    val styles: List<Style> = listOf(
        // Solid: turns together, face square, a touch shallower coming down.
        Style("7i", lieDeg = 62.5, forwardPressDeg = 4.0, seed = 1),
        // Arms-only takeaway with the face fanned open, the hips late and short of a full
        // turn; arrives open.
        Style("7i", lieDeg = 62.5, forwardPressDeg = 3.0, openAtTopDeg = 125.0, openAtImpactDeg = 6.0,
            hipDelayMs = 170.0, hipLeadMs = 10.0, hipTopDeg = 32.0, downPlaneShiftDeg = -2.0, lagMs = 45.0, seed = 2),
        // Over the top: steeper coming down, face a touch shut.
        Style("7i", lieDeg = 62.5, forwardPressDeg = 5.0, openAtImpactDeg = -3.0, topPlaneShiftDeg = 1.0,
            downPlaneShiftDeg = 7.0, hipLeadMs = 0.0, bendLossDeg = 6.0, lagMs = 25.0, seed = 3),
        Style("Dr", lieDeg = 58.0, topArcDeg = 285.0, backMs = 860.0, downMs = 380.0, openAtImpactDeg = 1.0,
            topPlaneShiftDeg = 2.0, downPlaneShiftDeg = -6.0, hipTopDeg = 48.0, lagMs = 75.0, seed = 4),
        Style("Dr", lieDeg = 58.0, topArcDeg = 280.0, backMs = 900.0, downMs = 390.0, openAtImpactDeg = 4.0,
            downPlaneShiftDeg = -3.0, hipDelayMs = 60.0, seed = 5),
        Style("PW", lieDeg = 64.0, forwardPressDeg = 6.0, topArcDeg = 240.0, backMs = 760.0, downMs = 440.0,
            openAtTopDeg = 80.0, openAtImpactDeg = 0.5, hipTopDeg = 40.0, hipFinishOpenDeg = 48.0, seed = 6)
    )

    private const val SETUP_MS = 600.0
    private const val FINISH_ARC_DEG = -200.0
    private const val TAIL_MS = 700.0
    private const val G = 9.81
    /** Where the simulated sensor sits, down the shaft from the hands. */
    const val BELOW_HANDS_M = 0.2f
    /** The accelerometer's 16 g limit. */
    private const val ACCEL_LIMIT = 156.9
    /** Shoulders to hands, the arms' swing at a parallel top, and how far they lean out from hanging. */
    private const val ARM_M = 0.62
    private const val ARM_TOP_DEG = 115.0
    private const val ARM_LEAN = 0.3

    fun generate(style: Style, captureId: String, startUs: Long): Swing {
        val club = ClubPlan(style)
        val endMs = (SETUP_MS + style.backMs + style.downMs + TAIL_MS).toInt()
        val random = java.util.Random(style.seed.toLong())

        // --- Club ---
        // Strapped on turned 30 deg about the shaft and 5 deg off it, as a real strap might sit.
        val mount = mul(rot(Y, 30.0), rot(X, 5.0))
        val clubSb = StringBuilder()
        clubSb.append(SyncStamp(startUs, true, captureId, byHip = true).csvLine())
        val shaftInSensor = mulVec(transpose(mount), Y)
        val edgeInSensor = mulVec(transpose(club.orientation(0.0, mount, withPress = false)), Y)
        clubSb.append(
            ClubMount.csvLine(
                ClubMount.readingFromAxis(shaftInSensor.toFloats()),
                edgeInSensor.toFloats()
            )
        )
        clubSb.append(SensorPlacement.csvLine(BELOW_HANDS_M))
        // The shock shows from the first sample after the ball is struck.
        val strike = ceil(club.impactMs).toInt()
        val kicks = doubleArrayOf(900.0, -850.0, 650.0, -450.0, 250.0)
        for (ms in 0..endMs) {
            val t = ms.toDouble()
            val r = club.orientation(t, mount)
            val w = bodyRate({ club.orientation(it, mount) }, r, t)
            // Gravity plus the sensor's own acceleration, up to what the accelerometer can read.
            val before = club.sensorAt(t - 0.5, mount)
            val here = club.sensorAt(t, mount)
            val after = club.sensorAt(t + 0.5, mount)
            val moving = DoubleArray(3) { (after[it] - 2 * here[it] + before[it]) / (0.0005 * 0.0005) + if (it == 2) G else 0.0 }
            val g = mulVec(transpose(r), moving)
            val kick = if (ms in strike until strike + kicks.size) kicks[ms - strike] else 0.0
            appendRow(
                clubSb, ms,
                limited(g[0] + noise(random, 0.04)), limited(g[1] + noise(random, 0.04)), limited(g[2] + noise(random, 0.04)),
                w[0] + kick + noise(random, 0.4), w[1] + kick + noise(random, 0.4), w[2] + kick + noise(random, 0.4)
            )
        }

        // --- Hips ---
        // Axis-corrected body frame (see swapXAndYAxes): Y along the pelvis, turning about it.
        val hipSb = StringBuilder()
        hipSb.append(SyncStamp(startUs, true, captureId, byHip = false).csvLine())
        // Standing tall: gravity straight along body Y, i.e. raw sensor X (a clip worn straight).
        // Then the hinge into address: tipped about body X by the address bend.
        val hingeBend = Math.toRadians(style.bendDeg)
        hipSb.append(
            BodyMount.csvLine(
                rawFromBody(0.0, G, 0.0).toFloats(),
                rawFromBody(0.0, G * cos(hingeBend), -G * sin(hingeBend)).toFloats()
            )
        )
        val hips = HipPlan(style, club)
        for (ms in 0..endMs) {
            val t = ms.toDouble()
            val turn = hips.turn(t)
            val bend = hips.bend(t)
            val a = Math.toRadians(turn)
            val b = mul(rx(Math.toRadians(bend)), ry(a))
            val h = 0.5
            val turnRate = (hips.turn(t + h) - hips.turn(t - h)) / (2 * h) * 1000.0
            val bendRate = (hips.bend(t + h) - hips.bend(t - h)) / (2 * h) * 1000.0
            // Gravity in the body frame: B^T (0, g, 0), the middle row of B.
            val accel = rawFromBody(b[3] * G, b[4] * G, b[5] * G)
            val gyro = rawFromBody(bendRate * cos(a), turnRate, bendRate * sin(a))
            appendRow(
                hipSb, ms,
                accel[0] + noise(random, 0.04), accel[1] + noise(random, 0.04), accel[2] + noise(random, 0.04),
                gyro[0] + noise(random, 0.3), gyro[1] + noise(random, 0.3), gyro[2] + noise(random, 0.3)
            )
        }
        return Swing(style.club, hipSb.toString(), clubSb.toString(), endMs + 1, endMs + 1, endMs.toLong())
    }

    /** The club's motion: arc around the hands, roll about the shaft, and the plane's tilt. */
    private class ClubPlan(val s: Style) {
        val lie = Math.toRadians(s.lieDeg)
        val shaft = doubleArrayOf(0.0, cos(lie), sin(lie))
        val face = X
        val address = run {
            val x = cross(shaft, face)
            doubleArrayOf(x[0], shaft[0], face[0], x[1], shaft[1], face[1], x[2], shaft[2], face[2])
        }
        val planeNormal = cross(shaft, face)
        val topMs = SETUP_MS + s.backMs
        /** Where the downswing's ease has brought the arc back to 0. */
        val impactShare = s.topArcDeg / (s.topArcDeg - FINISH_ARC_DEG)
        val impactMs = topMs + acos(1 - 2 * impactShare) / PI * s.downMs
        /** Roll by the finish that leaves the face [Style.openAtImpactDeg] open at impact. */
        val rollFinish = s.openAtTopDeg + (s.openAtImpactDeg - s.openAtTopDeg) / impactShare

        fun arc(t: Double) = when {
            t < SETUP_MS -> 0.0
            t < topMs -> s.topArcDeg * ease((t - SETUP_MS) / s.backMs)
            else -> s.topArcDeg + (FINISH_ARC_DEG - s.topArcDeg) * ease((t - topMs) / s.downMs)
        }

        fun roll(t: Double) = when {
            t < SETUP_MS -> 0.0
            t < topMs -> s.openAtTopDeg * ease((t - SETUP_MS) / s.backMs)
            else -> s.openAtTopDeg + (rollFinish - s.openAtTopDeg) * ease((t - topMs) / s.downMs)
        }

        /** Plane tilt against address, + = steeper: up going back, over or under coming down, square by impact. */
        fun planeShift(t: Double): Double = when {
            t < SETUP_MS -> 0.0
            t < topMs -> s.topPlaneShiftDeg * ease((t - SETUP_MS) / s.backMs)
            t < impactMs -> {
                val u = (t - topMs) / (impactMs - topMs)
                if (u < 0.5) s.topPlaneShiftDeg + (s.downPlaneShiftDeg - s.topPlaneShiftDeg) * ease(u / 0.5)
                else s.downPlaneShiftDeg * (1 - ease((u - 0.5) / 0.5))
            }
            else -> 0.0
        }

        private val reach = (ClubCatalog.lengthMeters(s.club) - ClubTrack.GRIP_TO_HANDS_M).toDouble()
        private val armTopDeg = ARM_TOP_DEG * s.topArcDeg / 270.0
        /** The hands start down here, ahead of the shaft, and get back to where they began at impact. */
        val handsTopMs = topMs - s.lagMs
        private val armDownMs = (impactMs - handsTopMs) * PI / acos(1 - 2 * armTopDeg / (2 * armTopDeg))

        /** How far round the arms have swung from address. */
        private fun arm(t: Double) = when {
            t < SETUP_MS -> 0.0
            t < handsTopMs -> armTopDeg * ease((t - SETUP_MS) / (handsTopMs - SETUP_MS))
            else -> armTopDeg - 2 * armTopDeg * ease((t - handsTopMs) / armDownMs)
        }

        /** Up the shaft, in the world. */
        private fun shaftAt(t: Double, mount: DoubleArray) = mulVec(orientation(t, mount), mulVec(transpose(mount), Y))

        /** The hands, from the ball: round a circle through where they were at address. */
        fun handsAt(t: Double, mount: DoubleArray): DoubleArray {
            val a = Math.toRadians(arm(t))
            val s0 = shaftAt(0.0, mount)
            val len = sqrt(ARM_LEAN * ARM_LEAN + 1)
            val up = doubleArrayOf(0.0, ARM_LEAN / len, 1 / len)
            return DoubleArray(3) { reach * s0[it] + ARM_M * (1 - cos(a)) * up[it] - if (it == 0) ARM_M * sin(a) else 0.0 }
        }

        fun sensorAt(t: Double, mount: DoubleArray): DoubleArray {
            val h = handsAt(t, mount)
            val sh = shaftAt(t, mount)
            return DoubleArray(3) { h[it] - BELOW_HANDS_M * sh[it] }
        }

        /** The clubhead, from the ball. */
        fun headAt(t: Double, mount: DoubleArray): DoubleArray {
            val h = handsAt(t, mount)
            val sh = shaftAt(t, mount)
            return DoubleArray(3) { h[it] - reach * sh[it] }
        }

        /** Sensor -> world (x to the target, z up, the golfer on +y). */
        fun orientation(t: Double, mount: DoubleArray, withPress: Boolean = true): DoubleArray {
            // Tipping the plane's normal about the target line tilts the plane by the same.
            val normal = mulVec(rot(X, planeShift(t)), planeNormal)
            val swing = rot(normal, arc(t))
            // Opening rolls about the shaft against the backswing's turn.
            val rollM = rot(Y, -roll(t))
            val press = if (withPress) rot(Y, s.forwardPressDeg) else IDENTITY
            return mul(mul(mul(mul(press, swing), address), rollM), mount)
        }
    }

    /** The hips' turn and bend through the same swing, on the same clock. */
    private class HipPlan(val s: Style, club: ClubPlan) {
        val startMs = SETUP_MS + s.hipDelayMs
        val topMs = club.topMs - s.hipLeadMs
        val endMs = club.impactMs + 160.0
        val impactMs = club.impactMs

        fun turn(t: Double) = when {
            t < startMs -> 0.0
            t < topMs -> s.hipTopDeg * ease((t - startMs) / (topMs - startMs))
            else -> s.hipTopDeg + (-s.hipFinishOpenDeg - s.hipTopDeg) * ease((t - topMs) / (endMs - topMs))
        }

        fun bend(t: Double) = when {
            t < startMs -> s.bendDeg
            else -> s.bendDeg - s.bendLossDeg * ease((t - startMs) / (impactMs - startMs))
        }
    }

    /** What a swing was built from, to check the analysis against: positions in meters from the ball (target, golfer, up). */
    internal class Truth(style: Style) {
        private val plan = ClubPlan(style)
        val handsTopMs = plan.handsTopMs
        val shaftTopMs = plan.topMs
        val impactMs = plan.impactMs
        fun handsAt(ms: Double) = plan.handsAt(ms, IDENTITY)
        fun headAt(ms: Double) = plan.headAt(ms, IDENTITY)
    }

    // --- Writing rows ---

    private fun appendRow(sb: StringBuilder, ms: Int, ax: Double, ay: Double, az: Double, gx: Double, gy: Double, gz: Double) {
        // Ten in the morning: the format the sensors use, ms of the day.
        val total = 10 * 3_600_000 + ms
        val h = total / 3_600_000
        val m = total / 60_000 % 60
        val sec = total / 1000 % 60
        val milli = total % 1000
        sb.append(String.format(Locale.US, "%02d:%02d:%02d.%03d,%.3f,%.3f,%.3f,%.2f,%.2f,%.2f\n", h, m, sec, milli, ax, ay, az, gx, gy, gz))
    }

    /** Raw hip-sensor axes from the axis-corrected body frame: swapXAndYAxes is its own inverse. */
    private fun rawFromBody(x: Double, y: Double, z: Double) = doubleArrayOf(y, x, -z)

    private fun limited(a: Double) = a.coerceIn(-ACCEL_LIMIT, ACCEL_LIMIT)

    private fun noise(random: java.util.Random, sd: Double) = random.nextGaussian() * sd

    private fun ease(u: Double) = (1 - cos(PI * u.coerceIn(0.0, 1.0))) / 2

    // --- 3x3 helpers (row-major doubles) ---

    private val X = doubleArrayOf(1.0, 0.0, 0.0)
    private val Y = doubleArrayOf(0.0, 1.0, 0.0)
    private val IDENTITY = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)

    /** Body-frame angular velocity (deg/s) at [t], from the orientation either side of it. */
    private fun bodyRate(at: (Double) -> DoubleArray, r: DoubleArray, t: Double): DoubleArray {
        val h = 0.25
        val delta = mul(transpose(r), at(t + h))
        val back = mul(transpose(r), at(t - h))
        return doubleArrayOf(
            (delta[7] - delta[5] - back[7] + back[5]) / 2,
            (delta[2] - delta[6] - back[2] + back[6]) / 2,
            (delta[3] - delta[1] - back[3] + back[1]) / 2
        ).map { Math.toDegrees(it / (2 * h / 1000.0)) }.toDoubleArray()
    }

    private fun rot(axis: DoubleArray, deg: Double): DoubleArray {
        val len = sqrt(axis[0] * axis[0] + axis[1] * axis[1] + axis[2] * axis[2])
        val x = axis[0] / len; val y = axis[1] / len; val z = axis[2] / len
        val r = Math.toRadians(deg); val c = cos(r); val s = sin(r); val t = 1 - c
        return doubleArrayOf(
            t * x * x + c, t * x * y - s * z, t * x * z + s * y,
            t * x * y + s * z, t * y * y + c, t * y * z - s * x,
            t * x * z - s * y, t * y * z + s * x, t * z * z + c
        )
    }

    private fun rx(a: Double) = doubleArrayOf(1.0, 0.0, 0.0, 0.0, cos(a), -sin(a), 0.0, sin(a), cos(a))
    private fun ry(a: Double) = doubleArrayOf(cos(a), 0.0, sin(a), 0.0, 1.0, 0.0, -sin(a), 0.0, cos(a))

    private fun mul(a: DoubleArray, b: DoubleArray) = DoubleArray(9) { i ->
        val row = i / 3; val col = i % 3
        a[row * 3] * b[col] + a[row * 3 + 1] * b[3 + col] + a[row * 3 + 2] * b[6 + col]
    }

    private fun transpose(m: DoubleArray) = doubleArrayOf(m[0], m[3], m[6], m[1], m[4], m[7], m[2], m[5], m[8])

    private fun mulVec(m: DoubleArray, v: DoubleArray) = DoubleArray(3) { r -> m[r * 3] * v[0] + m[r * 3 + 1] * v[1] + m[r * 3 + 2] * v[2] }

    private fun cross(a: DoubleArray, b: DoubleArray) = doubleArrayOf(
        a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]
    )

    private fun DoubleArray.toFloats() = FloatArray(size) { this[it].toFloat() }
}
