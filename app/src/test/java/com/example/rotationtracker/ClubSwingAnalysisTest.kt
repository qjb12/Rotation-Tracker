package com.example.rotationtracker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Synthetic club swings with known geometry: the shaft swings in a fixed plane through
 * its address line (lie 60 deg), while the club rolls about its own shaft. World: x is
 * the target, z up; a right-hander stands on +y, a left-hander on -y.
 */
class ClubSwingAnalysisTest {

    private val lie = Math.toRadians(60.0)

    private fun ease(u: Double) = (1 - cos(PI * u.coerceIn(0.0, 1.0))) / 2

    /** Club arc (deg) and face roll open (deg) at [t] ms. */
    private class Plan(val setup: Double = 600.0, val back: Double = 800.0, val down: Double = 450.0,
                       val top: Double = 270.0, val finish: Double = -200.0,
                       val openAtTop: Double = 90.0, val rollAtFinish: Double = -60.0,
                       /** Face aimed this far open at address (and the whole swing rolled with it). */
                       val addressOpen: Double = 0.0)

    private fun arcAt(p: Plan, t: Double): Double = when {
        t < p.setup -> 0.0
        t < p.setup + p.back -> p.top * ease((t - p.setup) / p.back)
        else -> p.top + (p.finish - p.top) * ease((t - p.setup - p.back) / p.down)
    }

    private fun rollAt(p: Plan, t: Double): Double = p.addressOpen + when {
        t < p.setup -> 0.0
        t < p.setup + p.back -> p.openAtTop * ease((t - p.setup) / p.back)
        else -> p.openAtTop + (p.rollAtFinish - p.openAtTop) * ease((t - p.setup - p.back) / p.down)
    }

    /** When the downswing brings the arc back to 0, ms. */
    private fun impactTime(p: Plan): Double {
        val share = p.top / (p.top - p.finish)
        val u = kotlin.math.acos(1 - 2 * share) / PI
        return p.setup + p.back + u * p.down
    }

    // --- 3x3 helpers (row-major doubles) ---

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

    private fun mul(a: DoubleArray, b: DoubleArray) = DoubleArray(9) { i ->
        val row = i / 3; val col = i % 3
        (0..2).sumOf { a[row * 3 + it] * b[it * 3 + col] }
    }

    private fun transpose(m: DoubleArray) = doubleArrayOf(m[0], m[3], m[6], m[1], m[4], m[7], m[2], m[5], m[8])

    private fun mulVec(m: DoubleArray, v: DoubleArray) = DoubleArray(3) { r -> (0..2).sumOf { m[r * 3 + it] * v[it] } }

    private fun cross(a: DoubleArray, b: DoubleArray) = doubleArrayOf(
        a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]
    )

    /**
     * The sensor's orientation (sensor -> world) at [t]: the club's own frame (Y up the
     * shaft, Z out of the face) rotated by the swing, then the sensor's [mount] on the club.
     */
    /**
     * [leanDeg] presses the hands toward the target at address (+), tipping the whole swing
     * about the leading edge (world y): the face still aims down the line.
     */
    private fun orientation(p: Plan, side: Double, mount: DoubleArray, t: Double, leanDeg: Double = 0.0): DoubleArray {
        val shaft = doubleArrayOf(0.0, side * cos(lie), sin(lie))
        val face = doubleArrayOf(1.0, 0.0, 0.0)
        val x = cross(shaft, face)
        val address = doubleArrayOf(x[0], shaft[0], face[0], x[1], shaft[1], face[1], x[2], shaft[2], face[2])
        // Positive rotation about shaft x target swings the clubhead away from the target.
        val swing = rot(cross(shaft, face), arcAt(p, t))
        // Opening rolls about the shaft against the backswing's turn: -side here.
        val roll = rot(doubleArrayOf(0.0, 1.0, 0.0), -side * rollAt(p, t))
        val lean = rot(doubleArrayOf(0.0, 1.0, 0.0), leanDeg)
        return mul(mul(mul(mul(lean, swing), address), roll), mount)
    }

    private fun samples(
        p: Plan = Plan(),
        side: Double = 1.0,
        mount: DoubleArray = rot(doubleArrayOf(0.0, 1.0, 0.0), 0.0),
        endMs: Int = 2600,
        shock: Pair<Int, Int>? = null,
        leanDeg: Double = 0.0
    ): List<ImuSample> = (0..endMs).map { ms ->
        val t = ms.toDouble()
        val r = orientation(p, side, mount, t, leanDeg)
        val h = 0.25
        val delta = mul(transpose(r), orientation(p, side, mount, t + h, leanDeg))
        val back = mul(transpose(r), orientation(p, side, mount, t - h, leanDeg))
        // Body-frame angular velocity from the skew part of R^T dR, in deg/s.
        val w = doubleArrayOf(
            (delta[7] - delta[5] - back[7] + back[5]) / 2,
            (delta[2] - delta[6] - back[2] + back[6]) / 2,
            (delta[3] - delta[1] - back[3] + back[1]) / 2
        ).map { Math.toDegrees(it / (2 * h / 1000.0)) }
        val g = mulVec(transpose(r), doubleArrayOf(0.0, 0.0, 9.81))
        val kick = if (shock != null && ms in shock.first until shock.first + 5) shock.second.toFloat() else 0f
        ImuSample(ms.toLong(), g[0].toFloat(), g[1].toFloat(), g[2].toFloat(),
            w[0].toFloat() + kick, w[1].toFloat() + kick, w[2].toFloat() + kick)
    }

    private fun analyze(s: List<ImuSample>, mount: ClubMount? = null) =
        ClubSwingAnalysis.analyze(s, OrientationEstimator.estimate(s), mount, ClubCatalog.lengthMeters("7i"))

    /** A face rolled open by [rollDeg] about a shaft at 60 deg lie points this far right of target. */
    private fun headingFor(rollDeg: Double) = Math.toDegrees(atan(sin(lie) * tan(Math.toRadians(rollDeg)))).toFloat()

    @Test
    fun `measures the arc, face and tempo of a right-hander's swing`() {
        val plan = Plan()
        val a = analyze(samples(plan))
        val s = a.summary
        val impactMs = impactTime(plan)
        val rollAtImpact = rollAt(plan, impactMs)

        assertTrue(a.quality.swingDetected)
        assertEquals(ClubSwingAnalysis.ImpactSource.SHAFT_RETURN, a.quality.impactSource)
        assertEquals(270f, s.backswingArcDeg!!, 2f)
        assertEquals(90f, s.faceRotationAtTopDeg!!, 1.5f)
        assertEquals(headingFor(rollAtImpact), s.faceAtImpactDeg!!, 1f)
        assertEquals((90 - rollAtImpact).toFloat(), s.faceClosureDeg!!, 1.5f)
        assertEquals(impactMs.toFloat(), a.timesMs[a.phases!!.impact!!].toFloat(), 2f)

        val backswing = s.backswingMs!!.toFloat()
        val downswing = s.downswingMs!!.toFloat()
        // The top of a smooth backswing is flat for several ms, so its exact sample wanders.
        assertEquals(685f, backswing, 12f)
        assertEquals((impactMs - 1400).toFloat(), downswing, 12f)
        assertEquals(backswing / downswing, s.tempoRatio!!, 0.01f)
        assertTrue(s.counts)
    }

    @Test
    fun `measures the shaft's plane, lean and position at the top`() {
        val s = analyze(samples()).summary

        assertEquals(60f, s.addressShaftAngleDeg!!, 1f)
        assertEquals(60f, s.backswingPlaneDeg!!, 1.5f)
        assertEquals(60f, s.downswingPlaneDeg!!, 1.5f)
        assertEquals(0f, s.planeShiftDeg!!, 1.5f)
        // A 270 deg arc in this plane is a parallel top; impact is back at address.
        assertEquals(0f, s.shaftAtTopDeg!!, 2f)
        assertEquals(0f, s.shaftLeanAtImpactDeg!!, 1.5f)
        assertEquals(0f, s.shaftAngleChangeAtImpactDeg!!, 1.5f)
    }

    @Test
    fun `the plane is read moment by moment while the shaft swings`() {
        val a = analyze(samples())
        val p = a.phases!!

        // Still at address: no plane to read.
        assertTrue(a.planeDeg[0].isNaN())
        // This swing stays on the 60 deg plane it set at address, all the way.
        val swinging = (p.takeaway..p.impact!!).filter { !a.planeDeg[it].isNaN() }
        assertTrue(swinging.size > (p.impact!! - p.takeaway) / 2)
        for (k in swinging) assertEquals("at ${a.timesMs[k]} ms", 60f, a.planeDeg[k], 1.5f)
    }

    @Test
    fun `club speed is shaft speed at impact times the club's reach`() {
        val plan = Plan()
        val s = analyze(samples(plan)).summary
        val u = (impactTime(plan) - plan.setup - plan.back) / plan.down
        val shaftDps = (plan.top - plan.finish) * PI / (2 * plan.down / 1000) * sin(PI * u)

        assertEquals(shaftDps.toFloat(), s.shaftSpeedAtImpactDps!!, 15f)
        val mph = Math.toRadians(shaftDps) * (ClubCatalog.lengthMeters("7i") + ClubSwingAnalysis.EFFECTIVE_ARM_M) * 2.23694
        assertEquals(mph.toFloat(), s.clubSpeedMph!!, 1f)
        // Peaks mid-downswing, just before the shaft comes back to address.
        assertTrue(s.peakShaftSpeedDps!! >= s.shaftSpeedAtImpactDps!!)
    }

    @Test
    fun `a closed face reads closed`() {
        val plan = Plan(rollAtFinish = -100.0)
        val s = analyze(samples(plan)).summary
        val roll = rollAt(plan, impactTime(plan))

        assertTrue(roll < -10)
        assertEquals(headingFor(roll), s.faceAtImpactDeg!!, 1f)
        assertTrue(s.faceAtImpactDeg!! < 0f)
    }

    @Test
    fun `a left-hander reads the same as a right-hander`() {
        val plan = Plan()
        val right = analyze(samples(plan, side = 1.0)).summary
        val left = analyze(samples(plan, side = -1.0)).summary

        assertEquals(right.backswingArcDeg!!, left.backswingArcDeg!!, 1f)
        assertEquals(right.faceAtImpactDeg!!, left.faceAtImpactDeg!!, 1f)
        assertEquals(right.faceRotationAtTopDeg!!, left.faceRotationAtTopDeg!!, 1f)
        assertEquals(right.downswingPlaneDeg!!, left.downswingPlaneDeg!!, 1f)
    }

    @Test
    fun `the upright reading makes any mounting read the same`() {
        val plan = Plan()
        val square = analyze(samples(plan)).summary
        // Strapped on turned 40 deg about the shaft and 12 deg off it.
        val mount = mul(rot(doubleArrayOf(0.0, 1.0, 0.0), 40.0), rot(doubleArrayOf(1.0, 0.0, 0.0), 12.0))
        // Club held upright: gravity runs up the shaft, which is the club's Y in sensor axes.
        val shaftInSensor = mulVec(transpose(mount), doubleArrayOf(0.0, 1.0, 0.0)).map { (it * 9.81).toFloat() }
        val reading = ClubMount.fromSensorReading(shaftInSensor.toFloatArray())!!
        val skewed = analyze(samples(plan, mount = mount), reading)

        assertEquals(12f, reading.offAxisDeg, 0.5f)
        assertTrue(skewed.quality.shaftFromReading)
        assertEquals(square.faceAtImpactDeg!!, skewed.summary.faceAtImpactDeg!!, 1f)
        assertEquals(square.backswingArcDeg!!, skewed.summary.backswingArcDeg!!, 1f)
        assertEquals(square.faceClosureDeg!!, skewed.summary.faceClosureDeg!!, 1f)
    }

    @Test
    fun `the numbers shown hold up when the twirl is 2 degrees off`() {
        val plan = Plan()
        val truth = analyze(samples(plan), ClubMount.fromSensorReading(floatArrayOf(0f, 9.81f, 0f))).summary
        // The shaft's line read 2 deg wrong, in each direction round it.
        for (around in 0 until 360 step 30) {
            val off = mulVec(rot(doubleArrayOf(0.0, 1.0, 0.0), around.toDouble()), doubleArrayOf(sin(Math.toRadians(2.0)), cos(Math.toRadians(2.0)), 0.0))
            val mount = ClubMount.fromSensorReading(off.map { (it * 9.81).toFloat() }.toFloatArray())!!
            val s = analyze(samples(plan), mount).summary
            assertEquals("tempo, $around", truth.tempoRatio!!, s.tempoRatio!!, 0.15f)
            assertEquals("peak speed, $around", truth.peakShaftSpeedDps!!, s.peakShaftSpeedDps!!, truth.peakShaftSpeedDps!! * 0.03f)
            assertEquals("address, $around", truth.addressShaftAngleDeg!!, s.addressShaftAngleDeg!!, 2.1f)
            assertEquals("back plane, $around", truth.backswingPlaneDeg!!, s.backswingPlaneDeg!!, 3f)
            assertEquals("down plane, $around", truth.downswingPlaneDeg!!, s.downswingPlaneDeg!!, 3f)
            assertEquals("plane shift, $around", truth.planeShiftDeg!!, s.planeShiftDeg!!, 3f)
            assertEquals("top, $around", truth.shaftAtTopDeg!!, s.shaftAtTopDeg!!, 3f)
        }
    }

    @Test
    fun `two twirls compare by the angle between their lines, whichever way each points`() {
        val a = ClubMount.fromSensorReading(floatArrayOf(0f, 9.81f, 0f))!!
        val b = ClubMount.fromSensorReading(floatArrayOf((9.81 * sin(Math.toRadians(3.0))).toFloat(), (-9.81 * cos(Math.toRadians(3.0))).toFloat(), 0f))!!
        assertEquals(3f, a.shaftAngleTo(b), 0.05f)
    }

    /** The readings a sensor strapped on with [mount] gives: upright, then toe up (toe = -X for a right-hander's club). */
    private fun readings(mount: DoubleArray, side: Double = 1.0): Pair<FloatArray, FloatArray> {
        val upright = mulVec(transpose(mount), doubleArrayOf(0.0, 1.0, 0.0)).map { (it * 9.81).toFloat() }
        val toeUp = mulVec(transpose(mount), doubleArrayOf(-side, 0.0, 0.0)).map { (it * 9.81).toFloat() }
        return upright.toFloatArray() to toeUp.toFloatArray()
    }

    /** Face at impact against where it aimed at address: what every face number is measured from. */
    private fun faceFromAddress(plan: Plan) = headingFor(rollAt(plan, impactTime(plan))) - headingFor(plan.addressOpen)

    @Test
    fun `an old session's toe-up reading still locates the face`() {
        // Set up 6 deg open, with the sensor strapped on turned and tilted.
        val plan = Plan(addressOpen = 6.0)
        val mount = mul(rot(doubleArrayOf(0.0, 1.0, 0.0), 40.0), rot(doubleArrayOf(1.0, 0.0, 0.0), 12.0))
        val (upright, toeUp) = readings(mount)
        val calibrated = ClubMount.fromSensorReading(upright)!!.withToeReading(toeUp)!!
        val a = analyze(samples(plan, mount = mount), calibrated)

        assertTrue(a.quality.faceFromReading)
        assertEquals(faceFromAddress(plan), a.summary.faceAtImpactDeg!!, 1.5f)

        // With only the upright reading the face's direction is guessed from the shaft.
        val assumed = analyze(samples(plan, mount = mount), ClubMount.fromSensorReading(upright)!!)
        assertFalse(assumed.quality.faceFromReading)
        assertNull(assumed.summary.addressShaftLeanDeg)
    }

    @Test
    fun `a left-hander's toe-up reading reads the same`() {
        val plan = Plan(addressOpen = -4.0)
        val (upright, toeUp) = readings(rot(doubleArrayOf(0.0, 1.0, 0.0), 0.0), side = -1.0)
        val mount = ClubMount.fromSensorReading(upright)!!.withToeReading(toeUp)!!
        val a = analyze(samples(plan, side = -1.0), mount)

        assertEquals(faceFromAddress(plan), a.summary.faceAtImpactDeg!!, 1.5f)
    }

    @Test
    fun `the leading edge at shaft level is the shaft angle less the roll`() {
        // Swung back on plane: rolling open about the shaft is all that turns the edge.
        val plan = Plan()
        val a = analyze(samples(plan))
        val level = a.arcDeg.indexOfFirst { it >= 90f }

        assertEquals(60f, a.leadingEdgeDeg[0], 1f)
        val roll = rollAt(plan, a.timesMs[level].toDouble())
        assertEquals((60 - roll).toFloat(), a.leadingEdgeDeg[level], 1.5f)
    }

    @Test
    fun `the toe-up reading needs the shaft near level`() {
        val upright = ClubMount.fromSensorReading(floatArrayOf(0f, 0f, 9.81f))!!
        // Shaft 45 deg up from level: no clear "toe up".
        assertNull(upright.withToeReading(floatArrayOf(0f, 6.94f, 6.94f)))
        // Level, toe along sensor X (a few degrees of tilt are tidied away).
        val toe = upright.withToeReading(floatArrayOf(9.78f, 0f, 0.6f))!!.toeAxis!!
        assertEquals(1f, toe[0], 1e-3f)
        assertEquals(0f, toe[2], 1e-3f)
        assertEquals(86.5f, upright.shaftFromVerticalDeg(floatArrayOf(9.78f, 0f, 0.6f))!!, 0.2f)
    }

    /** Sensor axes for the club soled square at address (a right-hander's by default): world [v]. */
    private fun atAddress(mount: DoubleArray, v: DoubleArray, side: Double = 1.0) =
        mulVec(transpose(orientation(Plan(), side, mount, 0.0)), v)

    /** Gravity in sensor axes with the club soled square at address. */
    private fun soled(mount: DoubleArray, side: Double = 1.0) = atAddress(mount, doubleArrayOf(0.0, 0.0, 9.81), side)

    /** The leading edge in sensor axes: level along the ground, square to the target (world y) at address. */
    private fun edgeIn(mount: DoubleArray, side: Double = 1.0) = atAddress(mount, doubleArrayOf(0.0, 1.0, 0.0), side)

    /** The club's shaft in sensor axes, for a sensor strapped on with [mount]. */
    private fun shaftIn(mount: DoubleArray) = mulVec(transpose(mount), doubleArrayOf(0.0, 1.0, 0.0))

    private fun DoubleArray.toFloats() = map { it.toFloat() }.toFloatArray()

    /**
     * A twirl or rock: the club turned back and forth about [axis] (sensor axes) at up to
     * [peakDps], with [wobbleDps] of turning about a square axis mixed in; still for the
     * first 500 ms. The accelerometer reads [gravity] throughout.
     */
    private fun turning(
        axis: DoubleArray, peakDps: Double = 500.0, wobbleDps: Double = 0.0,
        gravity: DoubleArray = doubleArrayOf(0.0, 0.0, 9.81)
    ): List<ImuSample> {
        val len = sqrt(axis.sumOf { it * it })
        val a = axis.map { it / len }.toDoubleArray()
        val other = cross(a, if (kotlin.math.abs(a[0]) < 0.9) doubleArrayOf(1.0, 0.0, 0.0) else doubleArrayOf(0.0, 1.0, 0.0))
        val otherLen = sqrt(other.sumOf { it * it })
        return (0..3500).map { t ->
            val spin = if (t < 500) 0.0 else peakDps * sin(2 * PI * 2.0 * t / 1000.0)
            val wobble = if (t < 500) 0.0 else wobbleDps * sin(2 * PI * 3.1 * t / 1000.0)
            val w = DoubleArray(3) { a[it] * spin + other[it] / otherLen * wobble + 0.4 }
            ImuSample(t.toLong(), gravity[0].toFloat(), gravity[1].toFloat(), gravity[2].toFloat(),
                w[0].toFloat(), w[1].toFloat(), w[2].toFloat())
        }
    }

    private fun readTwirl(samples: List<ImuSample>) = ClubMount.readTwirl(ClubMount.Turning.of(samples, ClubMount.TWIRL_MIN_DPS))

    private fun ClubMount.readRock(samples: List<ImuSample>) = readRock(ClubMount.Turning.of(samples, ClubMount.ROCK_MIN_DPS))

    private fun shaftMount(mount: DoubleArray) =
        ClubMount.fromSensorReading(ClubMount.readingFromAxis(shaftIn(mount).toFloats()))!!

    private fun twirl(axis: DoubleArray, peakDps: Double = 500.0, wobbleDps: Double = 0.0) = turning(axis, peakDps, wobbleDps)

    /** Angle between two lines (either way along each), degrees. */
    private fun lineAngle(a: FloatArray, b: DoubleArray): Double {
        val dot = kotlin.math.abs(a[0] * b[0] + a[1] * b[1] + a[2] * b[2]) / sqrt(b.sumOf { it * it })
        return Math.toDegrees(kotlin.math.acos(dot.coerceAtMost(1.0)))
    }

    @Test
    fun `a twirl finds the shaft's line through the sensor`() {
        val mount = mul(rot(doubleArrayOf(0.0, 1.0, 0.0), 40.0), rot(doubleArrayOf(1.0, 0.0, 0.0), 12.0))
        val shaft = shaftIn(mount)
        val fit = readTwirl(twirl(shaft, wobbleDps = 60.0))

        val axis = fit.axis!!
        assertEquals(0.0, lineAngle(axis, shaft), 1.5)
        assertEquals(1f, fit.progress, 0f)
        assertEquals(12f, ClubMount.fromSensorReading(ClubMount.readingFromAxis(axis))!!.offAxisDeg, 0.5f)
    }

    @Test
    fun `a twirl that wobbles or barely turns is refused`() {
        val wobbly = readTwirl(twirl(doubleArrayOf(0.0, 1.0, 0.0), wobbleDps = 450.0))
        assertNull(wobbly.axis)
        assertFalse(wobbly.tooLittle)
        assertEquals(ClubMount.MotionProblem.NO_CLEAR_AXIS, wobbly.problem)
        assertEquals(0f, wobbly.progress, 0f)

        val slow = readTwirl(twirl(doubleArrayOf(0.0, 1.0, 0.0), peakDps = 60.0))
        assertNull(slow.axis)
        assertTrue(slow.tooLittle)

        val still = readTwirl((0..2000).map { ImuSample(it.toLong(), 0f, 0f, 9.81f, 0.3f, -0.2f, 0.1f) })
        assertNull(still.axis)
        assertTrue(still.tooLittle)
    }

    /** The session's readings for a sensor strapped on with [mount], from the gyro alone: twirl, then rock. */
    private fun calibrate(mount: DoubleArray, side: Double = 1.0, flip: Double = 1.0): ClubMount {
        val twirlAxis = readTwirl(twirl(shaftIn(mount).map { it * flip }.toDoubleArray())).axis!!
        val shaftMount = ClubMount.fromSensorReading(ClubMount.readingFromAxis(twirlAxis))!!
        val rock = shaftMount.readRock(turning(edgeIn(mount, side).map { it * flip }.toDoubleArray(), peakDps = 70.0, gravity = soled(mount, side)))
        assertNull(rock.problem)
        return shaftMount.withRock(rock.axis!!)!!
    }

    /** The toe's line in sensor axes: square to the shaft and the target at address. */
    private fun toeIn(mount: DoubleArray, side: Double = 1.0) =
        cross(shaftIn(mount), atAddress(mount, doubleArrayOf(1.0, 0.0, 0.0), side))

    @Test
    fun `a rock finds the toe's line`() {
        val mount = mul(rot(doubleArrayOf(0.0, 1.0, 0.0), 40.0), rot(doubleArrayOf(1.0, 0.0, 0.0), 12.0))
        val rock = shaftMount(mount).readRock(turning(edgeIn(mount), peakDps = 60.0, wobbleDps = 10.0, gravity = soled(mount)))

        assertEquals(0.0, lineAngle(rock.axis!!, toeIn(mount)), 1.5)
        assertEquals(1f, rock.progress, 0f)
    }

    @Test
    fun `a rock counts however the shaft twists with it`() {
        val mount = mul(rot(doubleArrayOf(0.0, 1.0, 0.0), 40.0), rot(doubleArrayOf(1.0, 0.0, 0.0), 12.0))
        val club = shaftMount(mount)
        val shaft = shaftIn(mount)
        // No twist at all (90 deg from the shaft, not the leading edge's 60).
        val square = club.readRock(turning(toeIn(mount), peakDps = 60.0, gravity = soled(mount)))
        assertNull(square.problem)
        assertEquals(0.0, lineAngle(square.axis!!, toeIn(mount)), 1.5)

        // The grip rolling in the hands, as fast as the rock and out of step with it.
        val twisting = club.readRock(turning(edgeIn(mount), peakDps = 60.0, gravity = soled(mount)).map { s ->
            val twist = if (s.tMs < 500) 0.0 else 60.0 * sin(2 * PI * 3.1 * s.tMs / 1000.0)
            ImuSample(s.tMs, s.ax, s.ay, s.az, (s.gx + shaft[0] * twist).toFloat(),
                (s.gy + shaft[1] * twist).toFloat(), (s.gz + shaft[2] * twist).toFloat())
        })
        assertNull(twisting.problem)
        assertEquals(0.0, lineAngle(twisting.axis!!, toeIn(mount)), 2.0)

        // A slow, gentle one, and one with the hands pressed forward.
        assertNotNull(club.readRock(turning(edgeIn(mount), peakDps = 25.0, gravity = soled(mount))).axis)
        val pressed = mulVec(transpose(orientation(Plan(), 1.0, mount, 0.0, leanDeg = 12.0)), doubleArrayOf(0.0, 0.0, 9.81))
        assertNotNull(club.readRock(turning(edgeIn(mount), gravity = pressed, peakDps = 60.0)).axis)
    }

    @Test
    fun `a rock about the wrong line is refused`() {
        val mount = rot(doubleArrayOf(0.0, 1.0, 0.0), 30.0)
        val club = shaftMount(mount)
        val gravity = soled(mount)
        fun problem(axis: DoubleArray, g: DoubleArray = gravity) =
            club.readRock(turning(axis, peakDps = 70.0, gravity = g)).also { if (it.problem != null) assertNull(it.axis) }.problem

        assertNull(problem(edgeIn(mount)))
        // Twirled again.
        assertEquals(ClubMount.MotionProblem.ALONG_SHAFT, problem(shaftIn(mount)))
        // Toe rocked up and down: about the face's normal (world x at address).
        assertEquals(ClubMount.MotionProblem.ACROSS_FACE, problem(atAddress(mount, doubleArrayOf(1.0, 0.0, 0.0))))
        // Held straight up, or level, rather than soled.
        assertEquals(ClubMount.MotionProblem.NOT_SOLED, problem(edgeIn(mount), g = shaftIn(mount).map { it * 9.81 }.toDoubleArray()))
        assertEquals(ClubMount.MotionProblem.NOT_SOLED, problem(edgeIn(mount), g = toeIn(mount).map { it * 9.81 }.toDoubleArray()))
        // Barely moved.
        val slow = club.readRock(turning(edgeIn(mount), peakDps = 8.0, gravity = gravity))
        assertTrue(slow.tooLittle)
        assertNull(slow.axis)
        assertTrue(slow.progress < 1f)
    }

    @Test
    fun `reads the turning the club reports live`() {
        // Exactly the shape New_ClubSensor.ino's handleMotion() sends: turning about the
        // line (3, 4, 0), 1500 ms of it.
        val turning = ClubMount.Turning.parse(
            "{\"ok\":true,\"ms\":3000,\"spin_ms\":1500,\"sum\":[900000.0,1200000.0,-0.0,1600000.0,0.0,0.0],\"acc\":[0.100,-4.900,8.490]}"
        )!!
        val spin = ClubMount.readTwirl(turning)
        assertEquals(0.0, lineAngle(spin.axis!!, doubleArrayOf(3.0, 4.0, 0.0)), 0.1)
        assertEquals(-4.9f, turning.meanAccel!![1], 0f)

        // Part of the way there fills part of the ring; nothing yet, none of it.
        val half = ClubMount.readTwirl(ClubMount.Turning.parse(
            "{\"ok\":true,\"ms\":900,\"spin_ms\":400,\"sum\":[900000.0,1200000.0,0.0,1600000.0,0.0,0.0],\"acc\":[0.1,-4.9,8.49]}"
        )!!)
        assertNull(half.axis)
        assertEquals(0.5f, half.progress, 0.01f)
        val none = ClubMount.Turning.parse("{\"ok\":true,\"ms\":200,\"spin_ms\":0,\"sum\":[0.0,0.0,0.0,0.0,0.0,0.0],\"acc\":[0.0,0.0,9.81]}")!!
        assertEquals(0f, ClubMount.readTwirl(none).progress, 0f)
        assertEquals(0f, shaftMount(rot(doubleArrayOf(0.0, 1.0, 0.0), 0.0)).readRock(none).progress, 0f)
        assertNull(ClubMount.Turning.parse("not found"))
    }

    @Test
    fun `twirl and rock locate the face, whichever way each spin points`() {
        // Set up 6 deg open, with the sensor strapped on turned and tilted.
        val plan = Plan(addressOpen = 6.0)
        val mount = mul(rot(doubleArrayOf(0.0, 1.0, 0.0), 40.0), rot(doubleArrayOf(1.0, 0.0, 0.0), 12.0))
        val swing = samples(plan, mount = mount)

        for (flip in listOf(1.0, -1.0)) {
            val a = analyze(swing, calibrate(mount, flip = flip))

            assertTrue(a.quality.shaftFromReading)
            assertTrue(a.quality.faceFromReading)
            assertEquals(faceFromAddress(plan), a.summary.faceAtImpactDeg!!, 1.5f)
            assertEquals(270f, a.summary.backswingArcDeg!!, 2f)
            assertEquals(90f, a.summary.faceRotationAtTopDeg!!, 1.5f)
        }
    }

    @Test
    fun `with the rock a forward press doesn't skew the face`() {
        val plan = Plan()
        val mount = mul(rot(doubleArrayOf(0.0, 1.0, 0.0), 40.0), rot(doubleArrayOf(1.0, 0.0, 0.0), 12.0))
        val calibrated = calibrate(mount)
        val neutral = analyze(samples(plan, mount = mount), calibrated).summary
        val pressed = analyze(samples(plan, mount = mount, leanDeg = 8.0), calibrated).summary

        assertEquals(0f, neutral.addressShaftLeanDeg!!, 1f)
        assertEquals(8f, pressed.addressShaftLeanDeg!!, 1f)
        assertEquals(neutral.faceAtImpactDeg!!, pressed.faceAtImpactDeg!!, 1.5f)
        // The leading edge is the club's own, pressed or not.
        assertEquals(60f, analyze(samples(plan, mount = mount, leanDeg = 8.0), calibrated).leadingEdgeDeg[0], 1.5f)
    }

    @Test
    fun `a left-hander's rock reads the same`() {
        val plan = Plan(addressOpen = -4.0)
        val mount = rot(doubleArrayOf(0.0, 1.0, 0.0), 25.0)
        val a = analyze(samples(plan, side = -1.0, mount = mount), calibrate(mount, side = -1.0))

        assertEquals(faceFromAddress(plan), a.summary.faceAtImpactDeg!!, 1.5f)
    }

    @Test
    fun `both readings travel in the swing's file`() {
        // Shaft along sensor Z; the edge 60 deg from it, toward sensor X.
        val csv = ClubMount.csvLine(floatArrayOf(0f, 0f, 9.81f), floatArrayOf(0.866f, 0f, 0.5f)) + "00:00:00.000,0,0,9.81,0,0,0\n"
        val mount = ClubMount.fromCsv(csv)!!
        assertTrue(mount.faceCalibrated)
        assertEquals(1f, mount.toeAxis!![0], 1e-3f)
        assertEquals(1, ImuCsvParser.parse(csv).size)
        assertFalse(ClubMount.fromCsv(ClubMount.csvLine(floatArrayOf(0f, 0f, 9.81f)))!!.faceCalibrated)

        // Older sessions' toe-up reading still loads.
        val old = ClubMount.fromCsv("# upright,0,0,9.81\n# toeup,9.81,0,0\n00:00:00.000,0,0,9.81,0,0,0\n")!!
        assertEquals(1f, old.toeAxis!![0], 1e-3f)
    }

    @Test
    fun `without a reading the axis nearest vertical stands in for the shaft`() {
        val a = analyze(samples())

        assertFalse(a.quality.shaftFromReading)
        assertEquals(270f, a.summary.backswingArcDeg!!, 2f)
    }

    @Test
    fun `a ball strike marks impact to the millisecond`() {
        val plan = Plan()
        val strikeAt = impactTime(plan).toInt() - 4
        val a = analyze(samples(plan, shock = strikeAt to 900))

        assertEquals(ClubSwingAnalysis.ImpactSource.STRIKE, a.quality.impactSource)
        assertEquals((strikeAt - 1).toLong(), a.timesMs[a.phases!!.impact!!])
        // Hands a touch ahead of address at the strike: the shaft hadn't quite returned.
        assertTrue(a.summary.shaftLeanAtImpactDeg!! > 0f)
    }

    @Test
    fun `holding still is not a swing`() {
        val still = (0..1500).map { ImuSample(it.toLong(), 0f, 4.9f, 8.5f, 0.1f, -0.1f, 0f) }
        val a = analyze(still)

        assertFalse(a.quality.swingDetected)
        assertNull(a.phases)
        assertFalse(a.summary.counts)
        assertNotNull(a.summary.addressShaftAngleDeg)
    }

    @Test
    fun `a reading that isn't 1 g is refused`() {
        assertNull(ClubMount.fromSensorReading(floatArrayOf(0f, 14f, 0f)))
        assertEquals(0f, ClubMount.fromSensorReading(floatArrayOf(0f, 0f, -9.8f))!!.offAxisDeg, 0.01f)
    }

    @Test
    fun `the reading travels in the swing's file`() {
        val raw = floatArrayOf(0.5f, 9.7f, -1.2f)
        val mount = ClubMount.fromCsv(ClubMount.csvLine(raw) + "00:00:00.000,0,0,9.81,0,0,0\n")!!
        val len = sqrt(0.5f * 0.5f + 9.7f * 9.7f + 1.2f * 1.2f)

        assertEquals(9.7f / len, mount.shaftAxis[1], 1e-3f)
        assertNull(ClubMount.fromCsv("00:00:00.000,0,0,9.81,0,0,0\n"))
    }
}
