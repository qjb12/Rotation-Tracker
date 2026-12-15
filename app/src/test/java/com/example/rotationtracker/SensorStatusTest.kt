package com.example.rotationtracker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SensorStatusTest {

    @Test
    fun `parses the firmware's status reply`() {
        // Exactly what HipSensor.ino's statusJson() produces.
        val json = "{\"state\":\"settling\",\"auto\":true,\"still_ms\":2600,\"arm_ms\":2500,\"swing\":4," +
            "\"hold_ms\":2600,\"grav\":[9.781,0.152,-0.620]," +
            "\"bias\":[0.512,-0.204,0.031],\"bias_ok\":true,\"wobble\":0.84,\"rate\":1000,\"dropped\":0}"

        val status = SensorStatus.parse(json)!!

        assertEquals(SensorStatus.State.SETTLING, status.state)
        assertTrue(status.autoOn)
        assertEquals(2600, status.stillMs)
        assertEquals(2500, status.armMs)
        assertEquals(4L, status.swingId)
        // Capped: a hold past the target still reads as complete.
        assertEquals(1f, status.settleProgress, 0f)
        assertEquals(2600, status.holdMs)
        assertEquals(listOf(9.781f, 0.152f, -0.620f), status.gravity)
    }

    @Test
    fun `firmware without the stand-up fields has no gravity reading`() {
        val status = SensorStatus.parse("{\"state\":\"off\",\"auto\":false,\"still_ms\":0,\"arm_ms\":2500,\"swing\":0}")!!

        assertNull(status.gravity)
        assertEquals(0, status.holdMs)
    }

    @Test
    fun `settle progress is a fraction of the hold time`() {
        val status = SensorStatus.parse("{\"state\":\"settling\",\"auto\":true,\"still_ms\":1000,\"arm_ms\":2500,\"swing\":0}")!!

        assertEquals(0.4f, status.settleProgress, 1e-6f)
    }

    @Test
    fun `reads the post-swing reset state`() {
        val status = SensorStatus.parse("{\"state\":\"reset\",\"auto\":true,\"still_ms\":0,\"arm_ms\":2500,\"swing\":7}")!!

        assertEquals(SensorStatus.State.RESET, status.state)
        assertEquals(7L, status.swingId)
    }

    private fun withHealth(health: String) = SensorStatus.parse(
        "{\"state\":\"off\",\"auto\":false,\"still_ms\":0,\"arm_ms\":1500,\"swing\":2," +
            "\"hold_ms\":0,\"grav\":[9.781,0.152,-0.620],\"bias\":[0,0,0],\"bias_ok\":true," +
            "\"wobble\":0.84,\"rate\":1000,\"dropped\":0,$health}"
    )!!

    @Test
    fun `a healthy sensor raises no warning`() {
        val status = withHealth("\"heap\":182340,\"heap_min\":151020,\"low_mem\":false,\"bufs\":\"psram\",\"reset\":\"power_on\"")

        assertEquals(182340, status.freeHeapBytes)   // not heap_min
        assertEquals("power_on", status.lastReset)
        assertNull(status.healthWarning)
    }

    @Test
    fun `warns when wifi is short of memory`() {
        val low = withHealth("\"heap\":31000,\"heap_min\":12000,\"low_mem\":true,\"bufs\":\"psram\",\"reset\":\"power_on\"")
        assertTrue(low.lowMemory)
        assertTrue(low.healthWarning!!.contains("short of memory"))

        // Buffers stuck in internal RAM are the same problem waiting to happen.
        val internal = withHealth("\"heap\":90000,\"heap_min\":60000,\"low_mem\":false,\"bufs\":\"internal\",\"reset\":\"power_on\"")
        assertTrue(internal.healthWarning!!.contains("PSRAM"))
    }

    @Test
    fun `warns after a brownout restart`() {
        val status = withHealth("\"heap\":182340,\"heap_min\":151020,\"low_mem\":false,\"bufs\":\"psram\",\"reset\":\"brownout\"")

        assertTrue(status.healthWarning!!.contains("battery"))
    }

    @Test
    fun `older firmware without health fields raises no warning`() {
        val status = SensorStatus.parse("{\"state\":\"off\",\"auto\":false,\"still_ms\":0,\"arm_ms\":2500,\"swing\":0}")!!

        assertNull(status.freeHeapBytes)
        assertNull(status.healthWarning)
    }

    @Test
    fun `says which sensor answered`() {
        // ClubSensor.ino's statusJson() leads with the unit and its gyro range.
        val club = SensorStatus.parse(
            "{\"unit\":\"club\",\"gyro_dps\":4000,\"state\":\"off\",\"auto\":false,\"still_ms\":0,\"arm_ms\":2500,\"swing\":0}"
        )!!
        assertEquals(SensorKind.CLUB, club.kind)
        assertEquals(4000, club.gyroRangeDps)

        val hip = SensorStatus.parse(
            "{\"unit\":\"hip\",\"gyro_dps\":2000,\"state\":\"off\",\"auto\":false,\"still_ms\":0,\"arm_ms\":2500,\"swing\":0}"
        )!!
        assertEquals(SensorKind.HIP, hip.kind)

        // Firmware from before the club sensor is the hip unit.
        val old = SensorStatus.parse("{\"state\":\"off\",\"auto\":false,\"still_ms\":0,\"arm_ms\":2500,\"swing\":0}")!!
        assertNull(old.unit)
        assertEquals(SensorKind.HIP, old.kind)
    }

    @Test
    fun `reads the both-sensors fields`() {
        // The shape New_ClubSensor.ino's statusJson() sends.
        val club = SensorStatus.parse(
            "{\"unit\":\"club\",\"gyro_dps\":4000,\"net\":\"hotspot\",\"ip\":\"10.42.0.7\"," +
                "\"sync\":{\"ok\":true,\"master\":false,\"spread_us\":180,\"age_ms\":40,\"packets\":512,\"espnow\":true}," +
                "\"state\":\"off\",\"auto\":false,\"follow\":true,\"still_ms\":0,\"arm_ms\":1500,\"swing\":3," +
                "\"hold_ms\":0,\"grav\":[0.1,9.7,0.4]}"
        )!!
        assertTrue(club.followOn)
        assertEquals(true, club.syncOk)
        assertEquals(3L, club.swingId)

        val unsynced = SensorStatus.parse(
            "{\"unit\":\"club\",\"sync\":{\"ok\":false,\"master\":false},\"state\":\"off\",\"auto\":false,\"follow\":false,\"swing\":0}"
        )!!
        assertFalse(unsynced.followOn)
        assertEquals(false, unsynced.syncOk)

        val old = SensorStatus.parse("{\"state\":\"off\",\"auto\":false,\"still_ms\":0,\"arm_ms\":2500,\"swing\":0}")!!
        assertFalse(old.followOn)
        assertNull(old.syncOk)
    }

    @Test
    fun `rejects replies that aren't a status`() {
        // e.g. the old firmware's 404 page, or /calibrate's reply.
        assertNull(SensorStatus.parse("Not found: /status"))
        assertNull(SensorStatus.parse("{\"ok\":true}"))
    }
}
