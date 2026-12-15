package com.example.rotationtracker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Drives SwingAnalysis with synthetic swings whose true angles are known, through the
 * real OrientationEstimator, so the metrics are checked end to end.
 */
class SwingAnalysisTest {

    // --- Synthetic swing generator ---------------------------------------------------

    /**
     * Body orientation (body -> world, world +Y up) is Rz(side) * Rx(bend) * Ry(turn):
     * a pelvis bent toward +Z, side-tilted, turning about its own long axis. Accel is
     * pure gravity in the body frame; gyro is the matching body-frame rate in deg/s.
     */
    private fun synth(
        durationMs: Int,
        turnDeg: (Double) -> Double,
        bendDeg: (Double) -> Double = { 25.0 },
        sideDeg: Double = 0.0,
        dtMs: Int = 2
    ): List<ImuSample> {
        val out = ArrayList<ImuSample>()
        val h = 0.5
        var t = 0
        while (t <= durationMs) {
            val ms = t.toDouble()
            val a = Math.toRadians(turnDeg(ms))
            val th = Math.toRadians(bendDeg(ms))
            val turnRate = (turnDeg(ms + h) - turnDeg(ms - h)) / (2 * h) * 1000.0
            val bendRate = (bendDeg(ms + h) - bendDeg(ms - h)) / (2 * h) * 1000.0
            val b = mul(rz(Math.toRadians(sideDeg)), mul(rx(th), ry(a)))
            // a_body = B^T * (0, g, 0) -> the middle row of B, read as a column.
            val g = 9.81
            out.add(
                ImuSample(
                    tMs = t.toLong(),
                    ax = (b[1][0] * g).toFloat(),
                    ay = (b[1][1] * g).toFloat(),
                    az = (b[1][2] * g).toFloat(),
                    gx = (bendRate * cos(a)).toFloat(),
                    gy = turnRate.toFloat(),
                    gz = (bendRate * sin(a)).toFloat()
                )
            )
            t += dtMs
        }
        return out
    }

    /** Cosine ease from [from] to [to] across [startMs, startMs + lengthMs]. */
    private fun ease(t: Double, startMs: Double, lengthMs: Double, from: Double, to: Double): Double {
        val u = ((t - startMs) / lengthMs).coerceIn(0.0, 1.0)
        return from + (to - from) * (1 - cos(PI * u)) / 2
    }

    /** 300 ms still, 800 ms backswing to [top], 250 ms downswing to [open], then held. */
    private fun swingTurn(top: Double = 45.0, open: Double = -40.0): (Double) -> Double = { t ->
        when {
            t < 300 -> 0.0
            t < 1100 -> ease(t, 300.0, 800.0, 0.0, top)
            else -> ease(t, 1100.0, 250.0, top, open)
        }
    }

    private fun analyze(samples: List<ImuSample>, mount: BodyMount? = null) =
        SwingAnalysis.analyze(samples, OrientationEstimator.estimate(samples), mount)

    /**
     * What a sensor clipped on at an angle reports for body-frame [samples]: [clip] holds
     * the sensor's axes, in body coordinates, as columns (v_sensor = clip^T * v_body).
     */
    private fun asClipped(samples: List<ImuSample>, clip: Array<DoubleArray>) = samples.map { s ->
        val a = toSensor(clip, s.ax, s.ay, s.az)
        val g = toSensor(clip, s.gx, s.gy, s.gz)
        s.copy(ax = a[0], ay = a[1], az = a[2], gx = g[0], gy = g[1], gz = g[2])
    }

    private fun toSensor(clip: Array<DoubleArray>, x: Float, y: Float, z: Float) =
        FloatArray(3) { i -> (clip[0][i] * x + clip[1][i] * y + clip[2][i] * z).toFloat() }

    // --- Tests ----------------------------------------------------------------------

    @Test
    fun `reads absolute forward bend at address`() {
        val result = analyze(synth(400, turnDeg = { 0.0 }, bendDeg = { 25.0 }))

        assertTrue(result.quality.postureAvailable)
        assertEquals(25f, result.summary.setupForwardBendDeg!!, 0.5f)
        assertEquals(0f, result.summary.setupLeadHipUpDeg!!, 0.5f)
    }

    @Test
    fun `side tilt toward the lead hip reads as lead hip lower`() {
        // Rz(+8 deg) tips the pelvis axis toward -X, the lead hip when nothing says otherwise.
        val result = analyze(synth(400, turnDeg = { 0.0 }, bendDeg = { 20.0 }, sideDeg = 8.0))

        assertEquals(-8f, result.summary.setupLeadHipUpDeg!!, 0.7f)
    }

    @Test
    fun `finds the key moments and speeds of a swing`() {
        val result = analyze(synth(1700, turnDeg = swingTurn()))
        val s = result.summary
        val phases = result.phases!!

        assertTrue(result.quality.swingDetected)
        assertEquals(45f, s.peakTurnDeg, 1.5f)
        assertEquals(40f, s.maxOpenDeg!!, 1.5f)
        assertEquals(85f, s.rotationRangeDeg!!, 2.5f)
        assertEquals(1100f, result.timesMs[phases.top].toFloat(), 10f)

        // Downswing covers 85 deg in 250 ms on a cosine ease: peak = 85 * pi / (2 * 0.25 s).
        assertEquals(534f, s.peakHipSpeedDegPerSec!!, 15f)
        // ...reached halfway through the downswing.
        assertEquals(125f, s.peakSpeedAfterTopMs!!.toFloat(), 8f)
        // Takeaway is detected once the turn passes 5% of the top, ~115 ms into the backswing.
        assertTrue("backswing ${s.backswingMs}", s.backswingMs!! in 650L..720L)
        assertEquals(s.backswingMs!! / s.peakSpeedAfterTopMs!!.toFloat(), s.tempoRatio!!, 0.01f)

        assertEquals(0f, s.bendLossDeg!!, 1f)
    }

    @Test
    fun `turn keeps counting past 90 degrees open`() {
        val result = analyze(synth(1700, turnDeg = swingTurn(top = 50.0, open = -115.0)))

        assertEquals(115f, result.summary.maxOpenDeg!!, 2f)
    }

    @Test
    fun `measures forward bend lost in the downswing`() {
        // Bend drops 25 -> 17 deg linearly over the downswing; peak hip speed lands at
        // its midpoint, where bend is 21 deg -> 4 deg lost by then.
        val bend: (Double) -> Double = { t ->
            when {
                t < 1100 -> 25.0
                t < 1350 -> 25.0 - 8.0 * (t - 1100) / 250.0
                else -> 17.0
            }
        }
        val result = analyze(synth(1700, turnDeg = swingTurn(), bendDeg = bend))

        assertEquals(4f, result.summary.bendLossDeg!!, 1f)
    }

    @Test
    fun `flags a gyro pinned at its full-scale limit`() {
        val still = synth(400, turnDeg = { 0.0 })
        val clipped = still.mapIndexed { i, s -> if (i in 100..103) s.copy(gx = 2000f) else s }

        assertEquals(2000f, SwingAnalysis.analyze(clipped, OrientationEstimator.estimate(clipped)).quality.gyroSaturatedAtDps)
        assertNull(analyze(still).quality.gyroSaturatedAtDps)
    }

    @Test
    fun `a smooth peak just under a full-scale value is not clipping`() {
        // 78.8 deg over 250 ms on a cosine ease peaks at ~495 deg/s -- within 1% of 500.
        val result = analyze(synth(1700, turnDeg = swingTurn(top = 45.0, open = -33.8)))

        assertEquals(495f, result.summary.peakHipSpeedDegPerSec!!, 6f)
        assertNull(result.quality.gyroSaturatedAtDps)
    }

    @Test
    fun `flags movement while the golfer should be still`() {
        val wobbly = synth(400, turnDeg = { 0.0 }).map { it.copy(gz = 40f) }

        assertTrue(analyze(wobbly).quality.movedAtSetup)
        assertFalse(analyze(synth(400, turnDeg = { 0.0 })).quality.movedAtSetup)
    }

    @Test
    fun `detects dropped samples`() {
        val samples = synth(400, turnDeg = { 0.0 }).filterNot { it.tMs in 150L..200L }

        val quality = analyze(samples).quality
        assertTrue(quality.hasGaps)
        assertTrue(quality.maxGapMs >= 50L)
    }

    @Test
    fun `refuses posture when the sensor was not upright at address`() {
        // The bundled desk sample's resting reading, axis-corrected.
        val desk = swapXAndYAxes(
            (0 until 20).map { ImuSample(it * 10L, 5.69f, 4.92f, -5.90f, 0.01f, 0.01f, 0.01f) }
        )
        val result = analyze(desk)

        assertEquals(SwingAnalysis.PostureIssue.NOT_UPRIGHT, result.quality.postureIssue)
        assertNull(result.summary.setupForwardBendDeg)
        assertNull(result.forwardBendDeg)
        assertNotNull(result.turnDeg)
    }

    @Test
    fun `gravity subtracted by the firmware disables posture but not rotation`() {
        // What the ESP32's /calibrate baseline subtraction produces: accel is the
        // reading minus the address reading, i.e. near zero at rest -- plus a little
        // noise, which has a direction but no meaning.
        val swing = synth(1700, turnDeg = swingTurn())
        val address = swing.first()
        val noGravity = swing.mapIndexed { i, s ->
            s.copy(
                ax = s.ax - address.ax + 0.02f * sin(i * 0.7f),
                ay = s.ay - address.ay + 0.03f * cos(i * 1.3f),
                az = s.az - address.az - 0.02f
            )
        }
        val result = analyze(noGravity)

        assertEquals(SwingAnalysis.PostureIssue.NO_GRAVITY, result.quality.postureIssue)
        assertNull(result.summary.setupForwardBendDeg)
        assertNull(result.summary.bendLossDeg)
        assertNull(result.leadHipUpDeg)
        // Rotation comes from the gyro, so it's unaffected.
        assertEquals(45f, result.summary.peakTurnDeg, 1.5f)
        assertEquals(534f, result.summary.peakHipSpeedDegPerSec!!, 15f)
    }

    @Test
    fun `a backswing that reads negative is still the backswing`() {
        // Negative about body Y: a right-handed golfer, with the sensor's Y pointing up.
        val result = analyze(synth(1700, turnDeg = swingTurn(top = -45.0, open = 40.0)))
        val s = result.summary

        assertEquals(45f, s.peakTurnDeg, 1.5f)
        assertEquals(40f, s.maxOpenDeg!!, 1.5f)
        assertEquals(1100f, result.timesMs[result.phases!!.top].toFloat(), 10f)
        assertEquals(534f, s.peakHipSpeedDegPerSec!!, 15f)
        assertEquals(125f, s.peakSpeedAfterTopMs!!.toFloat(), 8f)
        assertTrue("backswing ${s.backswingMs}", s.backswingMs!! in 650L..720L)
    }

    @Test
    fun `a follow-through bigger than the backswing doesn't take over`() {
        val result = analyze(synth(1700, turnDeg = swingTurn(top = -45.0, open = 115.0)))

        assertEquals(45f, result.summary.peakTurnDeg, 1.5f)
        assertEquals(115f, result.summary.maxOpenDeg!!, 2f)
    }

    @Test
    fun `a forward press isn't mistaken for the backswing`() {
        // 6 deg toward the target, then a full swing.
        val pressed: (Double) -> Double = { t ->
            when {
                t < 200 -> ease(t, 0.0, 200.0, 0.0, 6.0)
                t < 1100 -> ease(t, 200.0, 900.0, 6.0, -45.0)
                else -> ease(t, 1100.0, 250.0, -45.0, 100.0)
            }
        }

        assertEquals(45f, analyze(synth(1700, turnDeg = pressed)).summary.peakTurnDeg, 1.5f)
    }

    @Test
    fun `a short swing's small backswing still sets the direction`() {
        val result = analyze(synth(1700, turnDeg = swingTurn(top = -7.0, open = 30.0)))

        assertEquals(-30f, result.turnDeg.min(), 1.5f)
    }

    @Test
    fun `the lead hip is the one moving toward the ball in the backswing`() {
        // Right-handed golfer facing +Z with Y up: the backswing is negative about Y and
        // the lead hip is +X. Rz(+8 deg) lifts +X.
        val result = analyze(synth(1700, turnDeg = swingTurn(top = -45.0, open = 40.0), sideDeg = 8.0))

        assertEquals(8f, result.summary.setupLeadHipUpDeg!!, 0.7f)
    }

    @Test
    fun `how the clip is worn doesn't change the numbers`() {
        val swing = synth(1700, turnDeg = swingTurn(top = -45.0, open = 40.0), sideDeg = 5.0)
        val expected = analyze(swing).summary

        // Turned 180 deg about each axis: back to front, upside down, and both.
        listOf(ry(PI), rz(PI), rx(PI)).forEach { clip ->
            val s = analyze(asClipped(swing, clip)).summary

            assertEquals(expected.peakTurnDeg, s.peakTurnDeg, 0.5f)
            assertEquals(expected.maxOpenDeg!!, s.maxOpenDeg!!, 0.5f)
            assertEquals(expected.peakHipSpeedDegPerSec!!, s.peakHipSpeedDegPerSec!!, 2f)
            assertEquals(expected.setupForwardBendDeg!!, s.setupForwardBendDeg!!, 0.5f)
            assertEquals(expected.setupLeadHipUpDeg!!, s.setupLeadHipUpDeg!!, 0.5f)
            assertEquals(expected.leadHipUpAtTopDeg!!, s.leadHipUpAtTopDeg!!, 0.5f)
        }
    }

    @Test
    fun `the stand-up reading takes the clip's lean out of bend and hip height`() {
        // Clip leaning 6 deg forward/back and 4 deg sideways on the belt.
        val clip = mul(rz(Math.toRadians(4.0)), rx(Math.toRadians(6.0)))
        val swing = asClipped(synth(1700, turnDeg = swingTurn(), bendDeg = { 25.0 }), clip)
        val standing = toSensor(clip, 0f, 9.81f, 0f)

        val uncorrected = analyze(swing)
        val corrected = analyze(swing, BodyMount.fromStanding(standing))

        // Without the reading, the clip's lean lands in the posture numbers...
        assertTrue(abs(uncorrected.summary.setupForwardBendDeg!! - 25f) > 4f)
        assertTrue(abs(uncorrected.summary.setupLeadHipUpDeg!!) > 2.5f)
        // ...with it, they're the pelvis' own.
        assertEquals(25f, corrected.summary.setupForwardBendDeg!!, 0.5f)
        assertEquals(0f, corrected.summary.setupLeadHipUpDeg!!, 0.5f)
        assertEquals(45f, corrected.summary.peakTurnDeg, 1.5f)
        assertEquals(534f, corrected.summary.peakHipSpeedDegPerSec!!, 15f)
        assertEquals(0f, corrected.summary.bendLossDeg!!, 1f)
    }

    /** Gravity in the body frame with the pelvis hinged [hingeDeg] toward the ball and tipped [sideDeg] sideways. */
    private fun hinged(hingeDeg: Double, sideDeg: Double = 0.0): Triple<Float, Float, Float> {
        val h = Math.toRadians(hingeDeg)
        val s = Math.toRadians(sideDeg)
        val g = 9.81
        return Triple((g * sin(s)).toFloat(), (g * cos(s) * cos(h)).toFloat(), (-g * cos(s) * sin(h)).toFloat())
    }

    @Test
    fun `the hinge reading makes bend and hip tilt independent of where the clip sits`() {
        // Clipped 40 deg round the waist (and leaning 6 deg on the belt), not on the buckle.
        val clip = mul(rx(Math.toRadians(6.0)), ry(Math.toRadians(40.0)))
        val body = synth(1700, turnDeg = swingTurn(), bendDeg = { t -> ease(t, 300.0, 800.0, 25.0, 22.0) }, sideDeg = 5.0)
        val truth = analyze(body).summary
        val swing = asClipped(body, clip)
        val standing = toSensor(clip, 0f, 9.81f, 0f)
        val (hx, hy, hz) = hinged(30.0)
        val hinge = toSensor(clip, hx, hy, hz)

        val standOnly = analyze(swing, BodyMount.fromStanding(standing)).summary
        val mount = BodyMount.fromStandingAndHinge(standing, hinge)!!
        val withHinge = analyze(swing, mount).summary

        assertEquals(40f, mount.twistDeg!!, 1f)
        // Standing alone: about bend x sin(40) of the forward bend reads as hip tilt.
        assertTrue("${standOnly.setupLeadHipUpDeg} vs ${truth.setupLeadHipUpDeg}", abs(standOnly.setupLeadHipUpDeg!! - truth.setupLeadHipUpDeg!!) > 8f)
        // With the hinge, the pelvis' own numbers, as if clipped on the buckle.
        assertEquals(truth.setupForwardBendDeg!!, withHinge.setupForwardBendDeg!!, 0.7f)
        assertEquals(truth.setupLeadHipUpDeg!!, withHinge.setupLeadHipUpDeg!!, 0.7f)
        assertEquals(truth.leadHipUpAtTopDeg!!, withHinge.leadHipUpAtTopDeg!!, 1f)
        assertEquals(truth.bendLossDeg!!, withHinge.bendLossDeg!!, 1f)
        assertEquals(truth.peakTurnDeg, withHinge.peakTurnDeg, 1.5f)
    }

    @Test
    fun `a hinge tipped a little sideways costs a degree or two`() {
        val clip = ry(Math.toRadians(40.0))
        val body = synth(1700, turnDeg = swingTurn(), bendDeg = { 25.0 }, sideDeg = 5.0)
        val truth = analyze(body).summary
        val (hx, hy, hz) = hinged(30.0, sideDeg = 2.0)
        val mount = BodyMount.fromStandingAndHinge(toSensor(clip, 0f, 9.81f, 0f), toSensor(clip, hx, hy, hz))!!
        val s = analyze(asClipped(body, clip), mount).summary

        assertEquals(truth.setupLeadHipUpDeg!!, s.setupLeadHipUpDeg!!, 2f)
        assertEquals(truth.setupForwardBendDeg!!, s.setupForwardBendDeg!!, 1f)
    }

    @Test
    fun `clipping is still caught with a stand-up reading`() {
        val clip = rx(Math.toRadians(6.0))
        val still = asClipped(synth(400, turnDeg = { 0.0 }), clip)
        val clipped = still.mapIndexed { i, s -> if (i in 100..103) s.copy(gx = 2000f) else s }

        val mount = BodyMount.fromStanding(toSensor(clip, 0f, 9.81f, 0f))
        assertEquals(2000f, analyze(clipped, mount).quality.gyroSaturatedAtDps)
    }

    @Test
    fun `no swing means no phases`() {
        val result = analyze(synth(600, turnDeg = { 3.0 * sin(it / 100.0) }))

        assertFalse(result.quality.swingDetected)
        assertNull(result.phases)
        assertNull(result.summary.peakHipSpeedDegPerSec)
    }

    // --- Matrix helpers -------------------------------------------------------------

    private fun rx(a: Double) = arrayOf(
        doubleArrayOf(1.0, 0.0, 0.0),
        doubleArrayOf(0.0, cos(a), -sin(a)),
        doubleArrayOf(0.0, sin(a), cos(a))
    )

    private fun ry(a: Double) = arrayOf(
        doubleArrayOf(cos(a), 0.0, sin(a)),
        doubleArrayOf(0.0, 1.0, 0.0),
        doubleArrayOf(-sin(a), 0.0, cos(a))
    )

    private fun rz(a: Double) = arrayOf(
        doubleArrayOf(cos(a), -sin(a), 0.0),
        doubleArrayOf(sin(a), cos(a), 0.0),
        doubleArrayOf(0.0, 0.0, 1.0)
    )

    private fun mul(a: Array<DoubleArray>, b: Array<DoubleArray>) = Array(3) { r ->
        DoubleArray(3) { c -> (0 until 3).sumOf { k -> a[r][k] * b[k][c] } }
    }
}
