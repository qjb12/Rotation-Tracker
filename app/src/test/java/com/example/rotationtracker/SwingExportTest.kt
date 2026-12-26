package com.example.rotationtracker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class SwingExportTest {

    private val utc = TimeZone.getTimeZone("UTC")

    private fun summary(turn: Float, open: Float? = 40f, speed: Float? = 500f) = SwingAnalysis.Summary(
        peakTurnDeg = turn,
        maxOpenDeg = open,
        rotationRangeDeg = open?.let { turn + it },
        peakHipSpeedDegPerSec = speed,
        peakSpeedAfterTopMs = 250L,
        backswingMs = 750L,
        tempoRatio = 3f,
        setupForwardBendDeg = 30f,
        setupLeadHipUpDeg = 1f,
        bendLossDeg = 4f,
        leadHipUpAtTopDeg = -2f,
        leadHipUpAtPeakSpeedDeg = 6f
    )

    private val quality = SwingAnalysis.Quality(
        sampleCount = 4000, sampleRateHz = 1000f, maxGapMs = 1, hasGaps = false,
        gyroSaturatedAtDps = null, setupMotionDps = 3.2f, movedAtSetup = false,
        addressAccelMs2 = 9.81f, addressTiltDeg = 28f, postureIssue = null, swingDetected = true
    )

    private fun swing(player: String, club: String, at: Long, s: SwingAnalysis.Summary, lean: Float? = 4f) =
        ExportedSwing(player, club, at, 3999L, s, quality, lean)

    private fun section(report: String, name: String): List<String> =
        report.lines()
            .dropWhile { it != "## $name" }
            .drop(1)
            .takeWhile { it.isNotBlank() }
            .filterNot { it.startsWith("#") }

    @Test
    fun averagesOnlyCountRealSwingsAndCarryTheirSpread() {
        val report = SwingExport.report(
            listOf(
                swing("Ann", "7i", 1_000, summary(40f)),
                swing("Ann", "7i", 2_000, summary(50f)),
                swing("Ann", "7i", 3_000, summary(60f)),
                // Walked off: no swing through, so it mustn't drag the average down.
                swing("Ann", "7i", 4_000, summary(3f, open = null, speed = null))
            ),
            listOf("Ann"), 0L, utc
        )
        val turn = section(report, "averages").single { it.startsWith("Ann,7 Iron,peak_turn_deg,") }
        // n, mean, sd (population), min, median, max
        assertEquals("Ann,7 Iron,peak_turn_deg,3,50.00,8.16,40.0,50.0,60.0", turn)

        val counts = section(report, "swing_counts")
        assertEquals(listOf("player,club,recordings,counted,first,last", "Ann,7 Iron,4,3,1970-01-01 00:00:01,1970-01-01 00:00:04"), counts)
    }

    @Test
    fun everyRecordingIsListedWithBlanksForWhatCouldNotBeMeasured() {
        val report = SwingExport.report(
            listOf(swing("Ann", "Dr", 5_000, summary(3f, open = null, speed = null), lean = null)),
            listOf("Ann"), 0L, utc
        )
        val rows = section(report, "recordings")
        val header = rows.first().split(',')
        val cells = rows[1].split(',')
        assertEquals(header.size, cells.size)
        val row = header.zip(cells).toMap()
        assertEquals("no", row["counted"])
        assertEquals("", row["hips_open_deg"])
        assertEquals("", row["peak_hip_speed_dps"])
        assertEquals("", row["mount_lean_deg"])
        assertEquals("3.0", row["peak_turn_deg"])
        assertEquals("1000.0", row["rate_hz"])
        assertEquals("Driver", row["club"])
    }

    @Test
    fun groupsFollowRosterThenBagOrder() {
        val report = SwingExport.report(
            listOf(
                swing("Zed", "PW", 1, summary(40f)),
                swing("Ann", "7i", 2, summary(40f)),
                swing("Zed", "Dr", 3, summary(40f)),
                swing("Ann", "Dr", 4, summary(40f))
            ),
            listOf("Zed", "Ann"), 0L, utc
        )
        val groups = section(report, "swing_counts").drop(1).map { it.split(',').take(2).joinToString(" ") }
        assertEquals(listOf("Zed Driver", "Zed Pitching Wedge", "Ann Driver", "Ann 7 Iron"), groups)
    }

    @Test
    fun bagOrderRunsLongestToShortest() {
        val bag = listOf("SW", "7i", "Hyb", "3w", "PW", "Dr", "Di", "4i", "GW")
        assertEquals(listOf("Dr", "3w", "Hyb", "Di", "4i", "7i", "PW", "GW", "SW"), bag.sortedBy { SwingExport.bagRank(it) })
    }

    private fun clubSummary(shaftDps: Float?) = ClubSwingAnalysis.EMPTY_SUMMARY.copy(
        backswingArcDeg = 265f, backswingMs = 800L, downswingMs = shaftDps?.let { 270L }, tempoRatio = 2.96f,
        peakShaftSpeedDps = shaftDps, backswingPlaneDeg = 55f, downswingPlaneDeg = 52f
    )

    private val clubQuality = ClubSwingAnalysis.Quality(
        sampleCount = 3000, sampleRateHz = 1000f, maxGapMs = 1, hasGaps = false, gyroSaturatedAtDps = null,
        setupMotionDps = 2f, movedAtSetup = false, addressAccelMs2 = 9.8f, frameIssue = null,
        shaftFromReading = true, faceFromReading = false, impactSource = ClubSwingAnalysis.ImpactSource.STRIKE, accelClippedMs = 40,
        swingDetected = true
    )

    @Test
    fun clubSwingsGetTheirOwnTablesAfterTheHipOnes() {
        val report = SwingExport.report(
            listOf(swing("Ann", "7i", 1_000, summary(40f))),
            listOf("Ann"), 0L, utc,
            clubSwings = listOf(
                ExportedClubSwing("Ann", "Dr", 2_000, 2999L, clubSummary(1800f), clubQuality, 3f),
                ExportedClubSwing("Ann", "Dr", 3_000, 2999L, clubSummary(1900f), clubQuality, 3f),
                // Never came down through impact: listed, but not averaged.
                ExportedClubSwing("Ann", "Dr", 4_000, 2999L, clubSummary(null), clubQuality, null)
            )
        )
        // The hip tables are untouched.
        assertTrue(section(report, "averages").any { it.startsWith("Ann,7 Iron,peak_turn_deg,1,") })

        assertEquals(
            "Ann,Driver,peak_shaft_speed_dps,2,1850.0,50.0,1800,1850,1900",
            section(report, "club_averages").single { it.startsWith("Ann,Driver,peak_shaft_speed_dps,") }
        )
        assertEquals(
            "Ann,Driver,plane_shift_deg,2,-3.00,0.00,-3.0,-3.0,-3.0",
            section(report, "club_averages").single { it.startsWith("Ann,Driver,plane_shift_deg,") }
        )
        assertEquals(
            listOf("player,club,recordings,counted,first,last", "Ann,Driver,3,2,1970-01-01 00:00:02,1970-01-01 00:00:04"),
            section(report, "club_swing_counts")
        )

        val rows = section(report, "club_recordings")
        val header = rows.first().split(',')
        val last = header.zip(rows.last().split(',')).toMap()
        assertEquals(header.size, rows.last().split(',').size)
        assertEquals("no", last["counted"])
        assertEquals("", last["peak_shaft_speed_dps"])
        // What the sensor can't measure closely enough stays out of the file.
        assertTrue(header.none { "face" in it || "mph" in it || "lean" in it })
        assertEquals("STRIKE", last["impact_from"])
        assertEquals("", last["shaft_off_axis_deg"])
    }

    @Test
    fun noClubTablesWithoutClubSwings() {
        val report = SwingExport.report(listOf(swing("Ann", "7i", 1, summary(40f))), listOf("Ann"), 0L, utc)
        assertTrue(report.lines().none { it.startsWith("## club_") })
    }

    @Test
    fun namesWithCommasOrQuotesStayInOneCell() {
        assertEquals("\"Smith, J\",\"say \"\"hi\"\"\",plain", SwingExport.csv("Smith, J", "say \"hi\"", "plain"))
        val report = SwingExport.report(listOf(swing("Smith, J", "7i", 1, summary(40f))), listOf("Smith, J"), 0L, utc)
        assertTrue(section(report, "averages").any { it.startsWith("\"Smith, J\",7 Iron,peak_turn_deg,1,") })
    }
}
