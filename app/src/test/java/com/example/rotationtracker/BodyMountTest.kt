package com.example.rotationtracker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale
import kotlin.math.cos
import kotlin.math.sin

class BodyMountTest {

    @Test
    fun `a straight clip changes nothing`() {
        val mount = BodyMount.fromStanding(floatArrayOf(0f, 9.81f, 0f))!!
        val s = ImuSample(10L, 1f, 9f, -2f, 30f, -40f, 50f)

        val body = mount.toBody(s)

        assertEquals(0f, mount.leanDeg, 1e-3f)
        assertEquals(s.ax, body.ax, 1e-4f)
        assertEquals(s.az, body.az, 1e-4f)
        assertEquals(s.gy, body.gy, 1e-4f)
        assertEquals(s.gz, body.gz, 1e-4f)
    }

    @Test
    fun `standing gravity becomes straight up in the body frame`() {
        // Clip leaning 6 deg: standing gravity is partly along the sensor's Z.
        val lean = Math.toRadians(6.0)
        val standing = floatArrayOf(0f, (9.81 * cos(lean)).toFloat(), (-9.81 * sin(lean)).toFloat())
        val mount = BodyMount.fromStanding(standing)!!

        val up = mount.toBody(ImuSample(0L, standing[0], standing[1], standing[2], 0f, 0f, 0f))

        assertEquals(6f, mount.leanDeg, 0.01f)
        assertEquals(0f, up.ax, 1e-4f)
        assertEquals(9.81f, up.ay, 1e-3f)
        assertEquals(0f, up.az, 1e-4f)
    }

    @Test
    fun `an upside-down clip is not a lean`() {
        assertEquals(0f, BodyMount.fromStanding(floatArrayOf(0f, -9.81f, 0f))!!.leanDeg, 1e-3f)
    }

    @Test
    fun `rejects a reading taken while moving`() {
        assertNull(BodyMount.fromStanding(floatArrayOf(0f, 13f, 0f)))
        assertNull(BodyMount.fromStanding(floatArrayOf(0f, 0.2f, 0f)))
    }

    @Test
    fun `the saved line round-trips and the CSV parser skips it`() {
        // Raw sensor axes, as /status reports them: raw X is the pelvis axis on this mount.
        val raw = floatArrayOf(9.78f, 0.15f, -0.62f)
        val csv = BodyMount.csvLine(raw) + "00:00:00.000,9.8,0.2,-0.6,0.1,0.2,0.3\n"

        val restored = BodyMount.fromCsv(csv)!!

        assertEquals(3.7f, restored.leanDeg, 0.1f)
        assertEquals(BodyMount.fromSensorReading(raw)!!.leanDeg, restored.leanDeg, 1e-3f)
        assertEquals(1, ImuCsvParser.parse(csv).size)
    }

    @Test
    fun `the saved line uses a dot for decimals in every locale`() {
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            assertNotNull(BodyMount.fromCsv(BodyMount.csvLine(floatArrayOf(9.78f, 0.15f, -0.62f))))
        } finally {
            Locale.setDefault(previous)
        }
    }

    /** Raw sensor axes (raw X is the pelvis axis on a straight clip) for a pelvis hinged [deg] toward the ball. */
    private fun rawHinge(deg: Double): FloatArray {
        val h = Math.toRadians(deg)
        // Axis-corrected (0, g cos, -g sin) -> raw (y, x, -z).
        return floatArrayOf((9.81 * cos(h)).toFloat(), 0f, (9.81 * sin(h)).toFloat())
    }

    @Test
    fun `the hinge has to be an address-like bend`() {
        val standing = floatArrayOf(9.81f, 0f, 0f)
        assertEquals(BodyMount.HingeProblem.TOO_SHALLOW, BodyMount.hingeProblemRaw(standing, rawHinge(8.0)))
        assertEquals(BodyMount.HingeProblem.TOO_DEEP, BodyMount.hingeProblemRaw(standing, rawHinge(85.0)))
        assertEquals(BodyMount.HingeProblem.NOT_STILL, BodyMount.hingeProblemRaw(standing, floatArrayOf(13f, 0f, 3f)))
        assertNull(BodyMount.hingeProblemRaw(standing, rawHinge(30.0)))
        assertEquals(30f, BodyMount.tiltDegRaw(standing, rawHinge(30.0)), 0.01f)
    }

    @Test
    fun `a clip on the buckle hinged straight forward reads no twist`() {
        val mount = BodyMount.fromSensorReadings(floatArrayOf(9.81f, 0f, 0f), rawHinge(30.0))!!
        assertTrue(mount.hipLineMeasured)
        assertEquals(0f, mount.twistDeg!!, 0.1f)
        assertEquals(0f, mount.leanDeg, 0.1f)
    }

    @Test
    fun `the hinge line round-trips, and a bad one falls back to standing alone`() {
        val standing = floatArrayOf(9.78f, 0.15f, -0.62f)
        val csv = BodyMount.csvLine(standing, rawHinge(30.0)) + "00:00:00.000,9.8,0.2,-0.6,0.1,0.2,0.3\n"
        val restored = BodyMount.fromCsv(csv)!!
        assertTrue(restored.hipLineMeasured)
        assertEquals(BodyMount.fromSensorReadings(standing, rawHinge(30.0))!!.twistDeg!!, restored.twistDeg!!, 1e-3f)
        assertEquals(1, ImuCsvParser.parse(csv).size)

        val shallow = BodyMount.fromCsv(BodyMount.csvLine(standing, rawHinge(5.0)))!!
        assertFalse(shallow.hipLineMeasured)
        assertEquals(BodyMount.fromSensorReading(standing)!!.leanDeg, shallow.leanDeg, 1e-3f)
    }

    @Test
    fun `swings saved without a reading have none`() {
        assertNull(BodyMount.fromCsv("00:00:00.000,0.6,0.2,-9.8,0.1,0.2,0.3\n"))
    }
}
