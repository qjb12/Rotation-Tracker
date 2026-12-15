package com.example.rotationtracker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos

class SwingCurveTest {

    private val topIndex = (0 - SwingCurve.START_MS) / SwingCurve.STEP_MS

    /** Upright and still for [setupMs], [backswing] ms up to 45 deg, 250 ms down to -40, then held. */
    private fun swing(setupMs: Int, backswing: Int = 800, end: Int = setupMs + backswing + 800): List<ImuSample> {
        fun ease(u: Double) = (1 - cos(PI * u.coerceIn(0.0, 1.0))) / 2
        fun turn(t: Double) = when {
            t < setupMs -> 0.0
            t < setupMs + backswing -> 45.0 * ease((t - setupMs) / backswing)
            else -> 45.0 - 85.0 * ease((t - setupMs - backswing) / 250.0)
        }
        return (0..end step 2).map { t ->
            val rate = (turn(t + 0.5) - turn(t - 0.5)) * 1000.0
            ImuSample(t.toLong(), 0f, 9.81f, 0f, 0f, rate.toFloat(), 0f)
        }
    }

    private fun curveOf(samples: List<ImuSample>) =
        SwingCurve.of(SwingAnalysis.analyze(samples, OrientationEstimator.estimate(samples)))!!

    @Test
    fun `time zero is the top of the backswing`() {
        val curve = curveOf(swing(setupMs = 300))

        assertEquals(45f, curve.turnDeg[topIndex], 1.5f)
        assertEquals(45f, curve.turnDeg.filterNot { it.isNaN() }.max(), 1.5f)
    }

    @Test
    fun `swings that set off at different times still line up`() {
        val early = curveOf(swing(setupMs = 300))
        val late = curveOf(swing(setupMs = 900))

        val points = listOf(topIndex - 40, topIndex, topIndex + 10, topIndex + 30)
        points.forEach { assertEquals(early.turnDeg[it], late.turnDeg[it], 1.5f) }
    }

    @Test
    fun `points the recording didn't reach are empty`() {
        val curve = curveOf(swing(setupMs = 300))

        // Recording starts 1100 ms before the top and ends 800 ms after it.
        assertTrue(curve.turnDeg[0].isNaN())
        assertTrue(curve.turnDeg.last().isNaN())
        assertTrue(!curve.turnDeg[topIndex - 100].isNaN())
        assertTrue(!curve.turnDeg[topIndex + 70].isNaN())
    }

    @Test
    fun `hip speed peaks in the downswing whichever way the sensor saw it`() {
        val curve = curveOf(swing(setupMs = 300).map { it.copy(gy = -it.gy) })

        // 85 deg in 250 ms on a cosine ease: peak = 85 * pi / (2 * 0.25 s), halfway down.
        val speeds = curve.hipSpeedDegPerSec
        assertEquals(534f, speeds[topIndex + 12], 15f)
        assertTrue(speeds.filterNot { it.isNaN() }.all { it >= 0f })
    }

    @Test
    fun `no clear swing has no curve`() {
        val still = (0..600 step 2).map { ImuSample(it.toLong(), 0f, 9.81f, 0f, 0f, 0f, 0f) }

        assertNull(SwingCurve.of(SwingAnalysis.analyze(still, OrientationEstimator.estimate(still))))
    }

    private fun flat(value: Float, reach: IntRange = 0 until SwingCurve.POINTS) =
        FloatArray(SwingCurve.POINTS) { if (it in reach) value else Float.NaN }

    private fun curve(turn: FloatArray, bend: FloatArray? = null) = SwingCurve(turn, turn, bend, null)

    @Test
    fun `averages point by point`() {
        val average = SwingCurve.average(listOf(curve(flat(40f)), curve(flat(50f))))!!

        assertEquals(45f, average.turnDeg[100], 0.001f)
    }

    @Test
    fun `a line only runs where at least half the swings reach`() {
        val average = SwingCurve.average(
            listOf(curve(flat(40f)), curve(flat(50f, 0..100)), curve(flat(60f, 0..50)))
        )!!

        assertEquals(50f, average.turnDeg[40], 0.001f)
        assertEquals(45f, average.turnDeg[80], 0.001f)   // two of three reach here
        assertTrue(average.turnDeg[150].isNaN())         // only one does
    }

    @Test
    fun `a trace only some swings have averages over those swings`() {
        val average = SwingCurve.average(listOf(curve(flat(40f), bend = flat(30f)), curve(flat(50f))))!!

        assertEquals(30f, average.bendDeg!![100], 0.001f)
    }

    @Test
    fun `a trace no swing has stays missing`() {
        assertNotNull(SwingCurve.average(listOf(curve(flat(40f)))))
        assertNull(SwingCurve.average(listOf(curve(flat(40f))))!!.bendDeg)
        assertNull(SwingCurve.average(emptyList()))
    }
}
