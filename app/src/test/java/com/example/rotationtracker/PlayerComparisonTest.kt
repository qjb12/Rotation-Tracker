package com.example.rotationtracker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlayerComparisonTest {

    private fun swing(
        club: String = "7i",
        peakTurn: Float = 45f,
        bend: Float? = 25f
    ) = ComparedSwing(
        club,
        SwingAnalysis.Summary(
            peakTurnDeg = peakTurn,
            maxOpenDeg = 40f,
            rotationRangeDeg = peakTurn + 40f,
            peakHipSpeedDegPerSec = 500f,
            peakSpeedAfterTopMs = 125L,
            backswingMs = 700L,
            tempoRatio = 5.6f,
            setupForwardBendDeg = bend,
            setupLeadHipUpDeg = 1f,
            bendLossDeg = 2f,
            leadHipUpAtTopDeg = 3f,
            leadHipUpAtPeakSpeedDeg = -4f
        )
    )

    /** What SwingAnalysis produces when there's no clear swing in the capture. */
    private fun noSwing(club: String = "7i") = ComparedSwing(
        club,
        SwingAnalysis.Summary(3f, null, null, null, null, null, null, 25f, 0f, null, null, null)
    )

    @Test
    fun `averages a player's swings with the chosen club`() {
        val swings = listOf(swing("7i", 40f), swing("7i", 50f), swing("Dr", 60f))

        assertEquals(45f, CompareMetric.PEAK_TURN.valueFor(PlayerComparison.summaries(swings, "7i"))!!, 0.01f)
        assertEquals(50f, CompareMetric.PEAK_TURN.valueFor(PlayerComparison.summaries(swings, null))!!, 0.01f)
    }

    @Test
    fun `captures with no real swing don't count`() {
        val swings = listOf(swing(peakTurn = 50f), noSwing())

        val summaries = PlayerComparison.summaries(swings, null)

        assertEquals(1, summaries.size)
        assertEquals(50f, CompareMetric.PEAK_TURN.valueFor(summaries)!!, 0.01f)
    }

    @Test
    fun `swings where a metric wasn't measured are left out of its average`() {
        val summaries = PlayerComparison.summaries(listOf(swing(bend = 20f), swing(bend = null)), null)

        assertEquals(20f, CompareMetric.SETUP_BEND.valueFor(summaries)!!, 0.01f)
    }

    @Test
    fun `a metric nobody measured has no value`() {
        assertNull(CompareMetric.SETUP_BEND.valueFor(PlayerComparison.summaries(listOf(swing(bend = null)), null)))
        assertNull(CompareMetric.PEAK_TURN.valueFor(emptyList()))
    }

    @Test
    fun `spread needs two swings`() {
        val one = PlayerComparison.summaries(listOf(swing()), null)
        val two = PlayerComparison.summaries(listOf(swing(peakTurn = 40f), swing(peakTurn = 50f)), null)

        assertNull(CompareMetric.TURN_SPREAD.valueFor(one))
        assertEquals(5f, CompareMetric.TURN_SPREAD.valueFor(two)!!, 0.01f)
    }

    @Test
    fun `lead hip keeps its sign`() {
        assertEquals("-4°", CompareMetric.LEAD_HIP.format(-4f))
        assertEquals("+3°", CompareMetric.LEAD_HIP.format(3f))
    }

    @Test
    fun `clubs are listed most-swung first, skipping non-swings`() {
        val clubs = PlayerComparison.clubs(
            listOf(listOf(swing("Dr"), swing("7i"), noSwing("PW")), listOf(swing("7i")))
        )

        assertEquals(listOf("7i", "Dr"), clubs)
    }

    @Test
    fun `starts on the club the most players share`() {
        // The driver has the most swings, but only one player has hit it.
        val club = PlayerComparison.startingClub(
            listOf(
                listOf(swing("Dr"), swing("Dr"), swing("Dr"), swing("7i")),
                listOf(swing("7i"))
            )
        )

        assertEquals("7i", club)
    }

    @Test
    fun `ties between shared clubs go to the most-swung`() {
        val club = PlayerComparison.startingClub(
            listOf(listOf(swing("7i"), swing("Dr"), swing("Dr")), listOf(swing("7i"), swing("Dr")))
        )

        assertEquals("Dr", club)
    }

    @Test
    fun `with no shared club there's no starting club`() {
        assertNull(PlayerComparison.startingClub(listOf(listOf(swing("Dr")), listOf(swing("7i")))))
    }

    @Test
    fun `direct selection keeps the picks that still apply`() {
        assertEquals(listOf(4, 2), PlayerComparison.directSelection(listOf(1, 2, 3, 4), listOf(4, 2)))
        assertEquals(listOf(1, 3), PlayerComparison.directSelection(listOf(1, 2, 3), listOf(1, 3, 5)))
    }

    @Test
    fun `direct selection fills in when too few picks carry over`() {
        // Player 5 hasn't hit this club and player 1 is the only pick left.
        assertEquals(listOf(1, 2, 3), PlayerComparison.directSelection(listOf(1, 2, 3, 4), listOf(1, 5)))
        // Starting out, from just the active player.
        assertEquals(listOf(3, 1, 2), PlayerComparison.directSelection(listOf(1, 2, 3, 4), listOf(3)))
        assertEquals(listOf(2), PlayerComparison.directSelection(listOf(2), listOf(1)))
    }

    @Test
    fun `never more than three in a direct comparison`() {
        val full = listOf(1, 2, 3)

        assertEquals(full, PlayerComparison.toggled(full, 4))
        assertEquals(listOf(1, 3), PlayerComparison.toggled(full, 2))
        assertEquals(listOf(1, 3, 4), PlayerComparison.toggled(listOf(1, 3), 4))
        assertEquals(3, PlayerComparison.directSelection(listOf(1, 2, 3, 4, 5, 6), listOf(1, 2, 3, 4)).size)
    }

    @Test
    fun `the last player can't be taken out`() {
        assertEquals(listOf(2), PlayerComparison.toggled(listOf(2), 2))
    }

    @Test
    fun `gap labels use each metric's units`() {
        assertEquals("15° apart", CompareMetric.PEAK_TURN.gapLabel(listOf(37f, 52f, 44f)))
        assertEquals("98°/s apart", CompareMetric.HIP_SPEED.gapLabel(listOf(516f, 418f)))
        assertEquals("0.5 apart", CompareMetric.TEMPO.gapLabel(listOf(3.0f, 3.5f)))
        assertEquals("1.4° apart", CompareMetric.TURN_SPREAD.gapLabel(listOf(2.4f, 1.0f, null)))
    }

    @Test
    fun `no gap without two values to compare`() {
        assertNull(CompareMetric.PEAK_TURN.gapLabel(listOf(44f, null)))
    }

    private fun at(month: Int, day: Int, hour: Int) = java.util.Calendar.getInstance().apply {
        set(2026, month, day, hour, 30, 0)
        set(java.util.Calendar.MILLISECOND, 0)
    }.timeInMillis

    private fun swingAt(time: Long, club: String = "7i", peakTurn: Float = 45f) =
        swing(club, peakTurn).copy(timestampMillis = time)

    @Test
    fun `sessions split a club's swings into days, latest first`() {
        val monday = at(10, 2, 9)
        val tuesdayEarly = at(10, 3, 8)
        val tuesdayLate = at(10, 3, 18)
        val swings = listOf(swingAt(monday), swingAt(tuesdayLate), swingAt(tuesdayEarly), swingAt(tuesdayEarly + 1, "Dr"))

        val sessions = PlayerComparison.sessions(swings, "7i")

        assertEquals(2, sessions.size)
        assertEquals(listOf(tuesdayLate, tuesdayEarly), sessions[0].swings.map { it.timestampMillis })
        assertEquals(listOf(monday), sessions[1].swings.map { it.timestampMillis })
    }

    @Test
    fun `sessions skip captures with no real swing`() {
        assertEquals(0, PlayerComparison.sessions(listOf(noSwing().copy(timestampMillis = at(10, 2, 9))), "7i").size)
    }

    @Test
    fun `the average leaves out the swings it's measured against`() {
        val today = listOf(swingAt(at(10, 3, 8), peakTurn = 50f), swingAt(at(10, 3, 9), peakTurn = 54f))
        val earlier = listOf(swingAt(at(10, 1, 8), peakTurn = 40f), swingAt(at(10, 2, 8), peakTurn = 44f))
        val driver = swingAt(at(10, 2, 9), "Dr", 60f)

        val others = PlayerComparison.otherSwings(today + earlier + driver, "7i", today)

        assertEquals(earlier, others)
        assertEquals(42f, CompareMetric.PEAK_TURN.valueFor(PlayerComparison.summaries(others, "7i"))!!, 0.01f)
    }

    @Test
    fun `one swing is measured against the rest of its own day too`() {
        val day = listOf(swingAt(at(10, 3, 8)), swingAt(at(10, 3, 9)))

        assertEquals(listOf(day[1]), PlayerComparison.otherSwings(day, "7i", listOf(day[0])))
    }

    @Test
    fun `the latest real swing picks the starting club`() {
        val swings = listOf(swingAt(at(10, 3, 8), "7i"), swingAt(at(10, 3, 9), "Dr"), noSwing("PW").copy(timestampMillis = at(10, 3, 10)))

        assertEquals("Dr", PlayerComparison.latestClub(swings))
        assertNull(PlayerComparison.latestClub(emptyList()))
    }

    @Test
    fun `differences from the average show their direction`() {
        assertEquals("+4° vs average", CompareMetric.PEAK_TURN.deltaLabel(46f, 42f))
        assertEquals("-30°/s vs average", CompareMetric.HIP_SPEED.deltaLabel(500f, 530f))
        assertEquals("+0.3 vs average", CompareMetric.TEMPO.deltaLabel(3.3f, 3.0f))
    }

    @Test
    fun `a difference too small to show reads as level`() {
        assertEquals("Level with average", CompareMetric.PEAK_TURN.deltaLabel(42.3f, 42f))
    }

    @Test
    fun `no difference without both numbers`() {
        assertNull(CompareMetric.TURN_SPREAD.deltaLabel(null, 2f))
        assertNull(CompareMetric.PEAK_TURN.deltaLabel(44f, null))
    }

    @Test
    fun `the average curve only uses real swings with that club`() {
        val curve = { value: Float ->
            val points = FloatArray(SwingCurve.POINTS) { value }
            SwingCurve(points, points, null, null)
        }
        val swings = listOf(
            swing("7i").copy(curve = curve(40f)),
            swing("7i").copy(curve = curve(50f)),
            swing("Dr").copy(curve = curve(90f)),
            noSwing("7i").copy(curve = curve(90f))
        )

        assertEquals(45f, PlayerComparison.averageCurve(swings, "7i")!!.turnDeg[0], 0.01f)
        assertNull(PlayerComparison.averageCurve(swings, "PW"))
    }
}
