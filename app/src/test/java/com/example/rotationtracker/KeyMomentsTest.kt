package com.example.rotationtracker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyMomentsTest {

    private fun analyze(style: PreviewSwings.Style, change: (List<ImuSample>) -> List<ImuSample> = { it }): ClubSwingAnalysis {
        val csv = PreviewSwings.generate(style, "moments-test", 1_000_000L).clubCsv
        val samples = change(ImuCsvParser.parse(csv))
        return ClubSwingAnalysis.analyze(
            samples, ClubMount.fromCsv(csv), ClubCatalog.lengthMeters(style.club), SensorPlacement.forCsv(csv)
        )
    }

    private fun label(style: PreviewSwings.Style) = "${style.club} #${style.seed}"

    @Test
    fun `a full swing has its five moments, in order and where they belong`() {
        for (style in PreviewSwings.styles) {
            val a = analyze(style)
            val p = a.phases!!
            val moments = KeyMoments.of(a)
            assertEquals(
                label(style),
                listOf("Shaft level going back", "Top: hands start down", "Club turns around", "Shaft level coming down", "Shaft fastest"),
                moments.map { it.name }
            )
            assertEquals(label(style), moments.map { it.index }.sorted(), moments.map { it.index })
            assertEquals(label(style), listOf(p.top, p.turnaround), listOf(moments[1].index, moments[2].index))
            assertEquals(label(style), p.peakSpeed!!, moments[4].index)
            // Level: the clubhead as high as the hands.
            for (m in listOf(moments[0], moments[3])) {
                val path = ClubPath.of(a)!!
                assertEquals("${label(style)} ${m.name}", path.handsZ[m.index], path.headZ[m.index], 0.05f)
            }
        }
    }

    @Test
    fun `the words match the numbers they stand for`() {
        for (style in PreviewSwings.styles) {
            val a = analyze(style)
            val s = a.summary
            val (_, top, turn, _, fastest) = KeyMoments.of(a)
            val atTop = s.shaftAtTopDeg!!
            val expected = when {
                kotlin.math.abs(atTop) < 3f -> "Parallel"
                atTop > 0 -> "%.0f° short of parallel".format(atTop)
                else -> "%.0f° past parallel".format(-atTop)
            }
            assertEquals(label(style), expected, top.value)
            assertEquals(label(style), "${s.transitionLagMs} ms later", turn.value)
            assertEquals(label(style), "%,.0f°/s".format(s.peakShaftSpeedDps), fastest.value)
            assertEquals(label(style), "${s.peakSpeedBeforeImpactMs} ms before impact", fastest.note)
        }
    }

    @Test
    fun `where the club is reads from level, then from parallel past straight up`() {
        val style = PreviewSwings.styles[0]
        val a = analyze(style)
        val p = a.phases!!
        // At address: hanging down at the shaft's angle from the ground.
        val (value, words) = KeyMoments.shaftAt(a, 0)
        assertEquals("shaft below level", words)
        assertEquals(style.lieDeg.toFloat(), value.removeSuffix("°").toFloat(), 1f)
        val goingUp = (p.takeaway..p.top).first { a.arcDeg[it] > 120f }
        assertEquals("shaft above level", KeyMoments.shaftAt(a, goingUp).second)
        val pastUp = (p.takeaway..p.top).first { a.arcDeg[it] > 200f }
        assertEquals("short of parallel", KeyMoments.shaftAt(a, pastUp).second)

        assertEquals("at address", KeyMoments.timeAt(a, 0).second)
        assertEquals("since takeaway", KeyMoments.timeAt(a, p.top - 1).second)
        assertEquals("${a.timesMs[p.impact!!] - a.timesMs[p.top]} ms" to "to impact", KeyMoments.timeAt(a, p.top))
        assertEquals("0 ms" to "at impact", KeyMoments.timeAt(a, p.impact!!))
        assertEquals("+30 ms" to "past impact", KeyMoments.timeAt(a, p.impact!! + 30))
    }

    @Test
    fun `shaft speed sits at zero until the club sets off, then never drops back to it`() {
        for (style in PreviewSwings.styles) {
            // A trembling hand at address, on top of the sensor's own noise.
            val a = analyze(style) { all -> all.mapIndexed { i, s -> if (i < 500) s.copy(gx = s.gx + if (i % 40 < 20) 2f else -2f) else s } }
            val p = a.phases!!
            fun speed(i: Int) = KeyMoments.speedAt(a, i).first
            val setOff = (0..p.takeaway).first { speed(it) != "0°/s" }
            assertTrue("${label(style)} set off at $setOff", setOff > 500)
            // The real speed from there on, including through the slow turn at the top.
            for (i in setOff until a.timesMs.size) assertEquals("%,.0f°/s".format(a.shaftSpeedDps[i]), speed(i))
        }
    }

    @Test
    fun `a swing that never comes back down has none`() {
        val style = PreviewSwings.styles[0]
        val top = PreviewSwings.Truth(style).shaftTopMs.toInt()
        val a = analyze(style) { it.take(top + 20) }
        assertTrue(KeyMoments.of(a).isEmpty())
        assertEquals("since takeaway", KeyMoments.timeAt(a, a.timesMs.size - 1).second)
    }

    @Test
    fun `without the hands the top is the club's own turn, and there's no lag to list`() {
        val style = PreviewSwings.styles[0]
        // The accelerometer reading gravity alone, at whatever angle the club is: nothing to follow.
        val a = analyze(style) { samples ->
            val turned = OrientationEstimator.fromGyro(samples)
            val up = floatArrayOf(samples[0].ax, samples[0].ay, samples[0].az)
            samples.mapIndexed { i, s ->
                val m = turned[i]
                s.copy(
                    ax = m[0] * up[0] + m[3] * up[1] + m[6] * up[2],
                    ay = m[1] * up[0] + m[4] * up[1] + m[7] * up[2],
                    az = m[2] * up[0] + m[5] * up[1] + m[8] * up[2]
                )
            }
        }
        assertEquals(
            listOf("Shaft level going back", "Top: club turns around", "Shaft level coming down", "Shaft fastest"),
            KeyMoments.of(a).map { it.name }
        )
    }
}
