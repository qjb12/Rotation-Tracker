package com.example.rotationtracker

import com.example.rotationtracker.ClubConsistency.Stat
import com.example.rotationtracker.ClubConsistency.Steadiness
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ClubConsistencyTest {

    private fun swing(tempo: Float = 3f, top: Float? = 10f, shift: Float = 2f, speed: Float = 2000f, downMs: Long? = 300L) =
        ClubSwingAnalysis.EMPTY_SUMMARY.copy(
            tempoRatio = tempo, shaftAtTopDeg = top, backswingPlaneDeg = 60f, downswingPlaneDeg = 60f + shift,
            peakShaftSpeedDps = speed, downswingMs = downMs
        )

    /** Newest first, a minute apart. */
    private fun of(vararg swings: ClubSwingAnalysis.Summary) =
        ClubConsistency.of(swings.mapIndexed { i, s -> 1_000_000L - i * 60_000L to s })

    @Test
    fun `needs three real swings`() {
        assertNull(of(swing(), swing()))
        // A capture that never came back through the ball isn't one.
        assertNull(of(swing(), swing(), swing(downMs = null)))
        assertEquals(3, of(swing(), swing(), swing())!!.swings)
    }

    @Test
    fun `spreads are standard deviations, speed as a share of its average`() {
        val a = swing(tempo = 2.8f, top = 6f, shift = 0f, speed = 1900f)
        val b = swing(tempo = 3.2f, top = 14f, shift = 4f, speed = 2100f)
        val c = of(a, b, a, b)!!

        assertEquals(3f, c.row(Stat.TEMPO).average!!, 0.001f)
        assertEquals(0.2f, c.row(Stat.TEMPO).spread!!, 0.001f)
        assertEquals("±0.2", c.row(Stat.TEMPO).spreadWords)
        assertEquals(4f, c.row(Stat.AT_TOP).spread!!, 0.001f)
        assertEquals("±4°", c.row(Stat.AT_TOP).spreadWords)
        assertEquals(2f, c.row(Stat.PLANE_SHIFT).spread!!, 0.001f)
        assertEquals("±5%", c.row(Stat.SHAFT_SPEED).spreadWords)
        // 5% against the 3% the sensor resolves beats tempo's and the top's 1.33.
        assertEquals(Stat.SHAFT_SPEED, c.variesMost)
    }

    @Test
    fun `how steady each is goes by what the sensor can tell`() {
        val c = of(
            swing(tempo = 3.0f, top = 0f, shift = -10f),
            swing(tempo = 3.1f, top = 10f, shift = 10f),
            swing(tempo = 3.0f, top = 0f, shift = -10f),
            swing(tempo = 3.1f, top = 10f, shift = 10f)
        )!!

        assertEquals(Steadiness.STEADY, c.row(Stat.TEMPO).steadiness)
        assertEquals(Steadiness.SOME, c.row(Stat.AT_TOP).steadiness)
        assertEquals(Steadiness.LOTS, c.row(Stat.PLANE_SHIFT).steadiness)
        assertEquals(Stat.PLANE_SHIFT, c.variesMost)
    }

    @Test
    fun `nothing varies most when it's all within what the sensor can tell`() {
        assertNull(of(swing(top = 10f), swing(top = 12f), swing(top = 11f))!!.variesMost)
    }

    @Test
    fun `each swing's distance from the average is on one scale, longer and faster to the right`() {
        val c = of(
            swing(tempo = 3.15f, top = 4f, speed = 2060f),
            swing(tempo = 3f, top = 10f, speed = 2000f),
            swing(tempo = 2.85f, top = 16f, speed = 1940f)
        )!!

        // One step: 0.15 of tempo, 3% of speed. The top goes 6 deg further, which is two.
        for ((i, off) in listOf(1f, 0f, -1f).withIndex()) {
            assertEquals(off, c.row(Stat.TEMPO).offAverage(i)!!, 0.01f)
            assertEquals(off * 2f, c.row(Stat.AT_TOP).offAverage(i)!!, 0.01f)
            assertEquals(off, c.row(Stat.SHAFT_SPEED).offAverage(i)!!, 0.01f)
        }
    }

    @Test
    fun `only the latest ten count, and full ones keep their own times`() {
        val c = ClubConsistency.of(
            List(11) { i -> 1000L - i to swing(downMs = if (i == 1) null else 300L) } + List(5) { i -> 500L - i to swing(top = 40f) }
        )!!

        assertEquals(listOf(1000L) + (998L downTo 990L).toList(), c.times)
        assertEquals(0f, c.row(Stat.AT_TOP).spread!!, 0.001f)
    }

    @Test
    fun `a number measured in too few swings is left out`() {
        val c = of(swing(top = null), swing(), swing())!!

        val top = c.row(Stat.AT_TOP)
        assertNull(top.average)
        assertNull(top.steadiness)
        assertNull(top.offAverage(1))
        assertEquals(0f, c.row(Stat.TEMPO).spread!!, 0.001f)
    }

    @Test
    fun `a swing missing one number still lines up in the others`() {
        val c = of(swing(top = null, tempo = 3.3f), swing(), swing(), swing())!!

        assertNull(c.row(Stat.AT_TOP).offAverage(0))
        assertEquals(10f, c.row(Stat.AT_TOP).average!!, 0.001f)
        assertEquals(3.3f, c.row(Stat.TEMPO).readings[0]!!, 0.001f)
    }

    @Test
    fun `readings are worded as the tiles word them`() {
        assertEquals("3.0:1", Stat.TEMPO.words(3.02f))
        assertEquals(listOf("Parallel", "8° short", "5° past"), listOf(-2f, 8f, -5f).map { Stat.AT_TOP.words(it) })
        assertEquals(listOf("On plane", "4° steeper", "6° flatter"), listOf(1f, 4f, -6f).map { Stat.PLANE_SHIFT.words(it) })
        assertEquals("1,717°/s", Stat.SHAFT_SPEED.words(1717f))
    }
}
