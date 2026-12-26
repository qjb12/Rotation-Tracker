package com.example.rotationtracker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AccelCalTest {

    // Exactly the shapes New_HipSensor.ino's accelCalJson() / handleAccelCal() send.
    private val calibrated = "{\"ok\":true,\"offset\":[0.0123,-0.0456,0.1500],\"scale\":[1.00120,0.99870,1.00230]}"

    @Test
    fun `reads the calibration in a status reply`() {
        val status = SensorStatus.parse(
            "{\"unit\":\"club\",\"state\":\"off\",\"auto\":false,\"still_ms\":0,\"arm_ms\":1500,\"swing\":3," +
                "\"hold_ms\":0,\"grav\":[9.781,0.152,-0.620],\"bias\":[0,0,0],\"bias_ok\":true,\"wobble\":0.84," +
                "\"rate\":1000,\"dropped\":0,\"accel_cal\":$calibrated,\"heap\":120000,\"heap_min\":90000," +
                "\"low_mem\":false,\"bufs\":\"psram\",\"reset\":\"power_on\"}"
        )!!
        val cal = status.accelCal!!
        assertTrue(cal.ok)
        assertEquals(listOf(0.0123f, -0.0456f, 0.15f), cal.offset)
        assertEquals(listOf(1.0012f, 0.9987f, 1.0023f), cal.scale)
        // The nested "ok" doesn't confuse the rest of the reply.
        assertEquals(SensorKind.CLUB, status.kind)
        assertEquals(3L, status.swingId)
    }

    @Test
    fun `an uncalibrated sensor says so, and older firmware says nothing`() {
        val raw = AccelCal.parse("{\"accel_cal\":{\"ok\":false,\"offset\":[0.0000,0.0000,0.0000],\"scale\":[1.00000,1.00000,1.00000]}}")!!
        assertFalse(raw.ok)
        assertNull(SensorStatus.parse("{\"state\":\"off\",\"auto\":false,\"still_ms\":0,\"arm_ms\":1500,\"swing\":0}")!!.accelCal)
    }

    @Test
    fun `reads a measured pose`() {
        val r = AccelCal.parsePose("{\"ok\":true,\"pose\":2,\"acc\":[0.0310,9.8120,-0.1200],\"norm\":9.8128,\"up\":\"+Y\",\"have\":\"111000\"}")!!
        assertTrue(r.ok)
        assertEquals(2, r.pose)
        assertNull(r.reason)
        assertEquals(listOf(0.031f, 9.812f, -0.12f), r.acc)
        assertEquals("+Y", r.up)
        assertEquals("111000", r.have)
    }

    @Test
    fun `explains each rejection`() {
        val notStill = AccelCal.parsePose("{\"ok\":false,\"pose\":0,\"reason\":\"not_still\",\"have\":\"000000\"}")!!
        assertFalse(notStill.ok)
        assertNull(notStill.acc)
        assertTrue(AccelCal.rejection(AccelCal.Pose.X_UP, notStill).contains("wasn't still"))

        val wrongSide = AccelCal.parsePose(
            "{\"ok\":false,\"pose\":0,\"reason\":\"wrong_side\",\"acc\":[0.1000,-9.7000,0.2000],\"norm\":9.7026,\"up\":\"-Y\",\"have\":\"000000\"}"
        )!!
        assertEquals("−Y is up. Turn the box so +X is up.", AccelCal.rejection(AccelCal.Pose.X_UP, wrongSide))

        val tilted = AccelCal.parsePose(
            "{\"ok\":false,\"pose\":1,\"reason\":\"wrong_side\",\"acc\":[-8.0000,5.0000,0.0000],\"norm\":9.4340,\"up\":\"\",\"have\":\"100000\"}"
        )!!
        assertTrue(AccelCal.rejection(AccelCal.Pose.X_DOWN, tilted).startsWith("No side is straight up"))

        val heavy = AccelCal.parsePose(
            "{\"ok\":false,\"pose\":4,\"reason\":\"bad_magnitude\",\"acc\":[0.0,0.0,11.2],\"norm\":11.2000,\"up\":\"+Z\",\"have\":\"111100\"}"
        )!!
        assertTrue(AccelCal.rejection(AccelCal.Pose.Z_UP, heavy).contains("11.20"))
    }

    @Test
    fun `reads a saved solve and a refused one`() {
        val saved = AccelCal.parseSolve("{\"ok\":true,\"accel_cal\":$calibrated}")!!
        assertTrue(saved.ok)
        assertTrue(saved.cal!!.ok)
        assertEquals(1.0023f, saved.cal!!.scale[2], 0f)

        val refused = AccelCal.parseSolve(
            "{\"ok\":false,\"reason\":\"scale_out_of_range\",\"axis\":\"y\",\"offset\":[0.0100,0.0200,0.0300],\"scale\":[1.00000,1.08000,1.00000]}"
        )!!
        assertFalse(refused.ok)
        assertEquals("y", refused.axis)
        assertFalse(refused.cal!!.ok)
        assertEquals(1.08f, refused.cal!!.scale[1], 0f)
        assertTrue(AccelCal.solveRejection(refused).contains("Y scale"))

        assertTrue(AccelCal.solveRejection(refused).contains("scale 1.080"))
        assertEquals(1, refused.axisIndex)

        // Failing to save isn't about one axis, though the firmware still names one.
        val unsaved = AccelCal.parseSolve(
            "{\"ok\":false,\"reason\":\"save_failed\",\"axis\":\"z\",\"offset\":[0.0100,0.0200,0.0300],\"scale\":[1.00000,1.00000,1.00000]}"
        )!!
        assertNull(unsaved.axisIndex)

        val missing = AccelCal.parseSolve("{\"ok\":false,\"reason\":\"missing_poses\",\"have\":\"110111\"}")!!
        assertNull(missing.axisIndex)
        assertNull(missing.cal)
        assertEquals("missing_poses", missing.reason)
    }

    @Test
    fun `the csv line round-trips and says none when uncalibrated`() {
        val cal = AccelCal.parse("{\"accel_cal\":$calibrated}")!!
        assertEquals("# accelcal,0.0123,-0.0456,0.1500,1.00120,0.99870,1.00230\n", cal.csvLine())
        assertEquals(cal, AccelCal.fromCsv(cal.csvLine() + "00:00:00.000,0,0,9.81,0,0,0\n"))

        val none = AccelCal(false, listOf(0f, 0f, 0f), listOf(1f, 1f, 1f))
        assertEquals("# accelcal,none\n", none.csvLine())
        assertFalse(AccelCal.fromCsv(none.csvLine())!!.ok)
        assertNull(AccelCal.fromCsv("00:00:00.000,0,0,9.81,0,0,0\n"))
    }

    @Test
    fun `the extra line leaves the samples and the other notes readable`() {
        val standing = floatArrayOf(9.78f, 0.15f, -0.62f)
        val hinge = floatArrayOf(8.4f, 0.2f, -5.0f)
        val csv = SyncStamp(5_000_000L, synced = true, captureId = "abc-1").csvLine() +
            AccelCal(true, listOf(0.01f, 0.02f, 0.03f), listOf(1f, 1f, 1f)).csvLine() +
            BodyMount.csvLine(standing, hinge) +
            "00:00:00.000,9.8,0.2,-0.6,0.1,0.2,0.3\n00:00:00.001,9.8,0.2,-0.6,0.1,0.2,0.3\n"

        assertEquals(2, ImuCsvParser.parse(csv).size)
        assertEquals(5_000_000L, SyncStamp.fromCsv(csv)!!.startUs)
        assertNotNull(BodyMount.fromCsv(csv))
        assertTrue(BodyMount.fromCsv(csv)!!.hipLineMeasured)

        val club = SyncStamp(5_000_000L, synced = true).csvLine() +
            AccelCal(true, listOf(0.01f, 0.02f, 0.03f), listOf(1f, 1f, 1f)).csvLine() +
            ClubMount.csvLine(floatArrayOf(0f, 0f, 9.81f), floatArrayOf(0.866f, 0f, 0.5f)) +
            "00:00:00.000,0,0,9.81,0,0,0\n"
        assertTrue(ClubMount.fromCsv(club)!!.faceCalibrated)
        assertEquals(1, ImuCsvParser.parse(club).size)
    }

    @Test
    fun `measures how far a pose is tilted`() {
        assertEquals(0f, AccelCal.tiltDeg(AccelCal.Pose.X_UP, listOf(9.81f, 0f, 0f)), 0.01f)
        assertEquals(0f, AccelCal.tiltDeg(AccelCal.Pose.Z_DOWN, listOf(0f, 0f, -9.81f)), 0.01f)
        // 20 degrees over: the firmware takes it (over 0.9 g on the axis), the app doesn't.
        val tilted = AccelCal.tiltDeg(AccelCal.Pose.Y_DOWN, listOf(3.355f, -9.218f, 0f))
        assertEquals(20f, tilted, 0.1f)
        assertTrue(tilted > AccelCal.MAX_TILT_DEG)
        assertEquals(180f, AccelCal.tiltDeg(AccelCal.Pose.X_UP, listOf(-9.81f, 0f, 0f)), 0.01f)
    }

    @Test
    fun `finds the face that is up`() {
        assertEquals("+X", AccelCal.upFace(listOf(9.8f, 0.3f, -0.2f)))
        assertEquals("−Z", AccelCal.upFace(listOf(0.1f, 0.3f, -9.7f)))
        // Tilted 45 degrees: no face is straight up.
        assertNull(AccelCal.upFace(listOf(6.93f, 6.93f, 0f)))
        assertEquals(AccelCal.Pose.Z_DOWN.face, AccelCal.upFace(listOf(0f, 0f, -9.81f)))
    }
}
