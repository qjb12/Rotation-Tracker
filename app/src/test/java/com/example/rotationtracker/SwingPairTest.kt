package com.example.rotationtracker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SwingPairTest {

    @Test
    fun syncStampSurvivesTheCsvRoundTrip() {
        val stamp = SyncStamp(startUs = 123_456_789L, synced = true, captureId = "1a2b3c4d-7", byHip = true)
        val csv = stamp.csvLine() + "# stand,0.1,0.2,9.8\n00:00:00.000,0,0,9.8,0,0,0\n"
        assertEquals(stamp, SyncStamp.fromCsv(csv))
    }

    @Test
    fun syncStampLineIsNotReadAsASample() {
        val csv = SyncStamp(5_000_000L, synced = false).csvLine() + "00:00:00.000,1,2,3,4,5,6\n"
        assertEquals(1, ImuCsvParser.parse(csv).size)
    }

    @Test
    fun noSyncStampInOldSwings() {
        assertNull(SyncStamp.fromCsv("00:00:00.000,1,2,3,4,5,6\n"))
    }

    @Test
    fun syncStampFromHeaders() {
        val headers = mapOf("X-Sync-Start-Us" to "987654", "X-Synced" to "1", "X-Capture" to "abc-3", "X-Trigger" to "hip")
        assertEquals(SyncStamp(987_654L, synced = true, captureId = "abc-3", byHip = true), SyncStamp.fromHeaders { headers[it] })
        assertNull(SyncStamp.fromHeaders { null })
    }

    @Test
    fun sameCaptureIdBelongsTogether() {
        val hip = SyncStamp(1_000_000L, synced = true, captureId = "s-4")
        assertTrue(SwingPair.belongTogether(hip, SyncStamp(9_000_000L, synced = false, captureId = "s-4", byHip = true)))
        assertFalse(SwingPair.belongTogether(hip, SyncStamp(1_000_000L, synced = true, captureId = "s-5", byHip = true)))
    }

    @Test
    fun withoutCaptureIdsSyncedStartsMustBeClose() {
        val hip = SyncStamp(10_000_000L, synced = true)
        assertTrue(SwingPair.belongTogether(hip, SyncStamp(10_040_000L, synced = true)))
        assertFalse(SwingPair.belongTogether(hip, SyncStamp(10_400_000L, synced = true)))
        assertFalse(SwingPair.belongTogether(hip, SyncStamp(10_000_000L, synced = false)))
        assertFalse(SwingPair.belongTogether(null, hip))
    }

    @Test
    fun alignmentIsTheStartDifference() {
        val align = SwingPair.align(SyncStamp(10_000_000L, true, "s-1"), SyncStamp(10_012_400L, true, "s-1", byHip = true))
        assertEquals(SwingPair.Alignment(12L, exact = true), align)
    }

    @Test
    fun unsyncedClubThatFollowedTheHipIsRoughlyAligned() {
        val align = SwingPair.align(SyncStamp(10_000_000L, true, "s-1"), SyncStamp(55_000_000L, false, "s-1", byHip = true))
        assertEquals(SwingPair.Alignment(0L, exact = false), align)
        assertNull(SwingPair.align(SyncStamp(10_000_000L, true), SyncStamp(55_000_000L, false)))
    }

    @Test
    fun hipIndexAtFindsTheNearestSample() {
        val times = longArrayOf(0, 1, 2, 4, 8)
        assertEquals(0, SwingPair.hipIndexAt(times, 0))
        assertEquals(2, SwingPair.hipIndexAt(times, 2))
        assertEquals(3, SwingPair.hipIndexAt(times, 5))
        assertEquals(4, SwingPair.hipIndexAt(times, 7))
        assertEquals(4, SwingPair.hipIndexAt(times, 12))
        assertNull(SwingPair.hipIndexAt(times, 20))
        assertNull(SwingPair.hipIndexAt(times, -10))
        assertNull(SwingPair.hipIndexAt(LongArray(0), 0))
    }

    @Test
    fun sequenceReadsTheClubsMomentsOnTheHipClock() {
        // 1 kHz, 2 s each. Hips: top at 900 ms, peak speed at 1150 ms, open 40 deg at
        // 1250 ms. Club: top at 980 ms, peak at 1240, impact at 1260 -- on its own clock,
        // which starts 10 ms after the hip's (hip time = club time + 10).
        val n = 2000
        val times = LongArray(n) { it.toLong() }
        val turn = FloatArray(n) { if (it == 1270) -40f else 0f }
        val speed = FloatArray(n) { if (it == 1270) 350f else 0f }
        val seq = SwingPair.sequence(
            hipTimesMs = times, hipTurnDeg = turn, hipSpeedDps = speed, hipTop = 900, hipPeakSpeed = 1150,
            clubTimesMs = times, clubTop = 980, clubPeakSpeed = 1240, clubImpact = 1260, offsetMs = 10
        )
        assertEquals(90L, seq.transitionLeadMs)
        assertEquals(100L, seq.speedPeakLeadMs)
        assertEquals(40f, seq.hipsOpenAtImpactDeg!!, 0.001f)
        assertEquals(350f, seq.hipSpeedAtImpactDps!!, 0.001f)
    }

    /**
     * A 1 kHz takeaway: the club starts at 500 ms and swings back 0.25 deg/ms (shaft level
     * at 860 ms, top at 1400); the face rolls open 0.1 deg per degree of arc. The hips start
     * at [hipStartMs] and turn 0.05 deg/ms. Both recordings start together (offset 0).
     */
    private fun takeawayFor(hipStartMs: Int, addressShaftAngle: Float? = 60f): SwingPair.Takeaway {
        val n = 2000
        val times = LongArray(n) { it.toLong() }
        val arc = FloatArray(n) { (if (it < 500) 0f else (it - 500) * 0.25f).coerceAtMost(270f) }
        val roll = FloatArray(n) { arc[it] * 0.1f }
        val turn = FloatArray(n) { if (it < hipStartMs) 0f else (it - hipStartMs) * 0.05f }
        return SwingPair.takeaway(
            hipTimesMs = times, hipTurnDeg = turn, hipTakeaway = hipStartMs,
            clubTimesMs = times, clubArcDeg = arc, clubFaceRollDeg = roll,
            clubTakeaway = 500, clubTop = 1400, addressShaftAngleDeg = addressShaftAngle, offsetMs = 0
        )
    }

    @Test
    fun takeawayMeasuresTheHipsAndFaceAtShaftLevel() {
        val t = takeawayFor(hipStartMs = 480)
        assertEquals(20L, t.startLeadMs)
        assertEquals(360L, t.toShaftLevelMs)
        // Hips turning since 480 ms, so 380 ms of turn by 860 ms.
        assertEquals(19f, t.hipTurnAtShaftLevelDeg!!, 0.1f)
        assertEquals(9f, t.faceRollAtShaftLevelDeg!!, 0.1f)
        // 60 deg shaft at address, rolled open 9: edge 51 deg from vertical.
        assertEquals(51f, t.leadingEdgeFromVerticalDeg!!, 0.1f)
        // The curve, degree by degree: at 45 deg of arc (680 ms) the hips had turned 10.
        assertEquals(10f, t.hipTurnByArc[45], 0.1f)
        assertEquals(4.5f, t.faceRollByArc[45], 0.1f)
        assertEquals(0f, t.faceRollByArc[0], 0.001f)
    }

    @Test
    fun armsFirstTakeawayShowsTheClubLeading() {
        val t = takeawayFor(hipStartMs = 700)
        assertEquals(-200L, t.startLeadMs)
        assertEquals(8f, t.hipTurnAtShaftLevelDeg!!, 0.1f)
        // Flat until the hips move at 700 ms (50 deg of arc).
        assertEquals(0f, t.hipTurnByArc[30], 0.001f)
    }

    @Test
    fun aMeasuredLeadingEdgeWinsOverThePlaneEstimate() {
        val n = 2000
        val times = LongArray(n) { it.toLong() }
        val arc = FloatArray(n) { (if (it < 500) 0f else (it - 500) * 0.25f).coerceAtMost(270f) }
        val t = SwingPair.takeaway(
            hipTimesMs = times, hipTurnDeg = FloatArray(n), hipTakeaway = 500,
            clubTimesMs = times, clubArcDeg = arc, clubFaceRollDeg = FloatArray(n) { arc[it] * 0.1f },
            clubTakeaway = 500, clubTop = 1400, addressShaftAngleDeg = 60f, offsetMs = 0,
            clubLeadingEdgeDeg = FloatArray(n) { -12f }
        )
        assertEquals(-12f, t.leadingEdgeFromVerticalDeg!!, 0.001f)
        // Square band, in roll: where the edge would be 25..55 deg, from 9 deg of roll at -12.
        assertEquals(9f - 12f - 55f, t.squareRollRange!!.start, 0.1f)
        assertEquals(9f - 12f - 25f, t.squareRollRange!!.endInclusive, 0.1f)
    }

    @Test
    fun noLeadingEdgeWithoutTheAddressShaftAngle() {
        assertNull(takeawayFor(hipStartMs = 500, addressShaftAngle = null).leadingEdgeFromVerticalDeg)
    }

    @Test
    fun shortBackswingNeverReachesShaftLevel() {
        val times = LongArray(1000) { it.toLong() }
        val arc = FloatArray(1000) { (it * 0.1f).coerceAtMost(60f) }
        val t = SwingPair.takeaway(
            hipTimesMs = times, hipTurnDeg = FloatArray(1000), hipTakeaway = 0,
            clubTimesMs = times, clubArcDeg = arc, clubFaceRollDeg = FloatArray(1000),
            clubTakeaway = 0, clubTop = 999, addressShaftAngleDeg = 60f, offsetMs = 0
        )
        assertNull(t.hipTurnAtShaftLevelDeg)
        assertNull(t.leadingEdgeFromVerticalDeg)
        assertTrue(t.faceRollByArc[60].isFinite())
        assertTrue(t.faceRollByArc[61].isNaN())
    }

    @Test
    fun sequenceLeavesOutWhatWasntFound() {
        val times = LongArray(100) { it.toLong() }
        val zeros = FloatArray(100)
        val seq = SwingPair.sequence(
            hipTimesMs = times, hipTurnDeg = zeros, hipSpeedDps = zeros, hipTop = null, hipPeakSpeed = 50,
            clubTimesMs = times, clubTop = 40, clubPeakSpeed = null, clubImpact = 500, offsetMs = 0
        )
        assertNull(seq.transitionLeadMs)
        assertNull(seq.speedPeakLeadMs)
        assertNull(seq.hipsOpenAtImpactDeg)
        assertNull(seq.hipSpeedAtImpactDps)
    }
}
