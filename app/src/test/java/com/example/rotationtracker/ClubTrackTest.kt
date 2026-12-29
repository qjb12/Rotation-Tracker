package com.example.rotationtracker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * The tracked hands and club against simulated swings whose every position is known
 * ([PreviewSwings.Truth]), read from the CSV the way real ones are: 16 g limit, noise and all.
 */
class ClubTrackTest {

    private fun samplesOf(style: PreviewSwings.Style) =
        PreviewSwings.generate(style, "track-test", 1_000_000L).clubCsv.let { it to ImuCsvParser.parse(it) }

    private fun analyze(
        style: PreviewSwings.Style,
        belowHandsM: Float = PreviewSwings.BELOW_HANDS_M,
        change: (ImuSample) -> ImuSample = { it }
    ): ClubSwingAnalysis {
        val (csv, raw) = samplesOf(style)
        val samples = raw.map(change)
        return ClubSwingAnalysis.analyze(
            samples, ClubMount.fromCsv(csv), ClubCatalog.lengthMeters(style.club), belowHandsM
        )
    }

    private fun label(style: PreviewSwings.Style) = "${style.club} #${style.seed}"

    @Test
    fun `the top is where the hands start down, and the lag is how long the shaft keeps going`() {
        for (style in PreviewSwings.styles) {
            val a = analyze(style)
            val truth = PreviewSwings.Truth(style)
            val p = a.phases!!
            assertTrue(label(style), a.summary.topFromHands)
            assertEquals("${label(style)} top", truth.handsTopMs.toFloat(), a.timesMs[p.top].toFloat(), 12f)
            assertEquals("${label(style)} turnaround", truth.shaftTopMs.toFloat(), a.timesMs[p.turnaround].toFloat(), 8f)
            assertEquals("${label(style)} lag", style.lagMs.toFloat(), a.summary.transitionLagMs!!.toFloat(), 14f)
            // The shaft goes deeper after the top, so it's shorter of parallel there than at its deepest.
            assertTrue(label(style), a.arcDeg[p.top] < a.arcDeg[p.turnaround])
        }
    }

    @Test
    fun `the shaft's angle is right the whole way, not just at address`() {
        // Leaning on the accelerometer mid-swing once put it up to 6 degrees out by the top.
        for (style in PreviewSwings.styles) for (off in listOf(0f, 0.05f, -0.05f)) {
            val a = analyze(style) { it.copy(gx = it.gx + off, gy = it.gy - off, gz = it.gz + off) }
            val truth = PreviewSwings.Truth(style)
            val p = a.phases!!
            for (i in p.takeaway..p.impact!!) {
                val hands = truth.handsAt(a.timesMs[i].toDouble())
                val head = truth.headAt(a.timesMs[i].toDouble())
                val shaft = DoubleArray(3) { hands[it] - head[it] }
                val real = Math.toDegrees(kotlin.math.asin(shaft[2] / sqrt(shaft.sumOf { it * it })))
                val read = Math.toDegrees(kotlin.math.asin(a.shaftUp[i].toDouble().coerceIn(-1.0, 1.0)))
                assertEquals("${label(style)} gyro off $off, at ${a.timesMs[i]} ms", real, read, 0.5)
            }
        }
    }

    @Test
    fun `the clubhead is within an inch or so the whole way down the line`() {
        for (style in PreviewSwings.styles) {
            val a = analyze(style)
            val truth = PreviewSwings.Truth(style)
            val path = ClubPath.of(a)!!
            assertTrue(label(style), path.measured)
            for (i in path.start..path.impact step 10) {
                val head = truth.headAt(a.timesMs[i].toDouble())
                val off = hypot(path.headY[i] - head[1].toFloat(), path.headZ[i] - head[2].toFloat())
                assertTrue("${label(style)} off by $off m at ${a.timesMs[i]} ms", off < 0.03f)
            }
        }
    }

    @Test
    fun `hands and clubhead are within an inch or so the whole way face-on`() {
        for (style in PreviewSwings.styles) {
            val a = analyze(style)
            val truth = PreviewSwings.Truth(style)
            val path = ClubPath.of(a)!!
            for (i in path.start..path.impact step 10) {
                val t = a.timesMs[i].toDouble()
                val head = truth.headAt(t)
                val hands = truth.handsAt(t)
                val headOff = hypot(path.headX[i] - head[0].toFloat(), path.headZ[i] - head[2].toFloat())
                val handsOff = hypot(path.handsX[i] - hands[0].toFloat(), path.handsZ[i] - hands[2].toFloat())
                assertTrue("${label(style)} clubhead off by $headOff m at $t ms", headOff < 0.035f)
                assertTrue("${label(style)} hands off by $handsOff m at $t ms", handsOff < 0.035f)
            }
            // Back away from the target, and home to the ball.
            assertTrue(label(style), path.headX.slice(path.start..path.impact).min() < -0.8f)
            assertEquals(label(style), 0f, path.headX[path.impact], 0.01f)
        }
    }

    @Test
    fun `it finds how much the club narrows coming down`() {
        for (style in PreviewSwings.styles) {
            val a = analyze(style)
            val truth = PreviewSwings.Truth(style)
            val p = a.phases!!
            val t = a.track!!
            // The shaft pointing straight up, going back and coming down.
            val back = (p.takeaway..p.turnaround).first { a.arcDeg[it] >= 180f }
            val down = (p.turnaround..p.impact!!).first { a.arcDeg[it] <= 180f }
            fun apart(x: Float, y: Float, z: Float) = sqrt(x * x + y * y + z * z)
            val measured = apart(
                t.handsTarget[back] - t.handsTarget[down], t.handsGolfer[back] - t.handsGolfer[down], t.handsUp[back] - t.handsUp[down]
            )
            val h1 = truth.handsAt(a.timesMs[back].toDouble())
            val h2 = truth.handsAt(a.timesMs[down].toDouble())
            val real = apart((h1[0] - h2[0]).toFloat(), (h1[1] - h2[1]).toFloat(), (h1[2] - h2[2]).toFloat())
            assertEquals("${label(style)} hands apart", real, measured, 0.01f)
        }
    }

    @Test
    fun `none of the takeaway's push is taken for gravity`() {
        // The stillest stretch runs right up to the takeaway; its last 2 ms once put the hands 9 cm out by the top.
        for (style in PreviewSwings.styles) {
            val a = analyze(style)
            val t = a.track!!
            val top = a.phases!!.top
            val real = PreviewSwings.Truth(style).handsAt(a.timesMs[top].toDouble())
            val yaw = Math.toRadians(a.aimYawDeg.toDouble())
            val along = kotlin.math.cos(yaw) * t.handsTarget[top] + kotlin.math.sin(yaw) * t.handsGolfer[top]
            assertEquals("${label(style)} along the target line", real[0], along, 0.02)
        }
    }

    @Test
    fun `an accelerometer a little off still finds the change of direction`() {
        // What's left after calibrating: a small offset and scale on every axis, and the gyro a touch off zero.
        for (style in PreviewSwings.styles) for (sign in listOf(1f, -1f)) {
            val a = analyze(style) { s ->
                s.copy(
                    ax = s.ax * 1.003f + 0.03f * sign, ay = s.ay * 0.997f - 0.03f * sign, az = s.az * 1.003f + 0.03f * sign,
                    gx = s.gx + 0.05f * sign, gy = s.gy - 0.05f * sign, gz = s.gz + 0.05f * sign
                )
            }
            assertEquals(label(style), style.lagMs.toFloat(), a.summary.transitionLagMs!!.toFloat(), 20f)
        }
    }

    @Test
    fun `half an inch out on the sensor's distance hardly moves the lag`() {
        for (style in PreviewSwings.styles) {
            val right = analyze(style).summary.transitionLagMs!!
            for (offBy in listOf(-0.013f, 0.013f)) {
                val lag = analyze(style, PreviewSwings.BELOW_HANDS_M + offBy).summary.transitionLagMs!!
                assertTrue("${label(style)} $lag vs $right", abs(lag - right) <= 5)
            }
        }
    }

    @Test
    fun `without the sensor's movement the top falls back to the shaft's deepest point`() {
        // Gravity only, at the angle the club is at: nothing to follow.
        val style = PreviewSwings.styles[0]
        val (csv, raw) = samplesOf(style)
        val moving = OrientationEstimator.fromGyro(raw)
        val up = floatArrayOf(raw[0].ax, raw[0].ay, raw[0].az)
        val still = raw.mapIndexed { i, s ->
            val m = moving[i]
            s.copy(
                ax = m[0] * up[0] + m[3] * up[1] + m[6] * up[2],
                ay = m[1] * up[0] + m[4] * up[1] + m[7] * up[2],
                az = m[2] * up[0] + m[5] * up[1] + m[8] * up[2]
            )
        }
        val a = ClubSwingAnalysis.analyze(still, ClubMount.fromCsv(csv), ClubCatalog.lengthMeters(style.club))
        assertNull(a.track)
        assertEquals(a.phases!!.turnaround, a.phases!!.top)
        assertFalse(a.summary.topFromHands)
        assertNull(a.summary.transitionLagMs)
        // The path is still drawn, with the hands modeled.
        assertNotNull(ClubPath.of(a))
        assertFalse(ClubPath.of(a)!!.measured)
    }

    @Test
    fun `a recording's own sensor distance wins over the golfer's`() {
        assertEquals(0.15f, SensorPlacement.forCsv("# sync,1\n" + SensorPlacement.csvLine(0.15f) + "10:00:00.000,0,0,9.8,0,0,0\n"), 1e-4f)
        assertEquals(SensorPlacement.DEFAULT_M, SensorPlacement.forCsv("10:00:00.000,0,0,9.8,0,0,0\n"), 1e-4f)
    }

    @Test
    fun `the sensor is measured from the end of the grip`() {
        // 9 in down the grip, with the middle of the hands 4.3 in down it.
        assertEquals(4.67f, SensorPlacement.belowHandsFor(9f) / SensorPlacement.M_PER_IN, 0.01f)
        assertEquals(SensorPlacement.belowHandsFor(9f), SensorPlacement.DEFAULT_M, 1e-5f)
        assertEquals(10.5f, SensorPlacement.fromGripEndIn(SensorPlacement.belowHandsFor(10.5f)), 1e-3f)
        assertTrue(SensorPlacement.belowHandsFor(SensorPlacement.MIN_IN) > 0f)
    }
}
