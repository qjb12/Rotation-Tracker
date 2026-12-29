package com.example.rotationtracker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.abs
import kotlin.math.hypot

/** Fingers following the clubhead's path on both graphics, for every simulated swing. */
class PathScrubberTest {

    /** A dp in meters: the path is drawn at about 115 dp to the meter. */
    private val dp = 1f / 115f

    private class View(val label: String, val xs: FloatArray, val ys: FloatArray, val path: ClubPath) {
        val scrubber = PathScrubber(xs, ys, path.start, path.impact, path.turnaround)
    }

    private val views = PreviewSwings.styles.flatMap { style ->
        val csv = PreviewSwings.generate(style, "scrub-test", 1_000_000L).clubCsv
        val path = ClubPath.of(
            ClubSwingAnalysis.analyze(
                ImuCsvParser.parse(csv), ClubMount.fromCsv(csv), ClubCatalog.lengthMeters(style.club), SensorPlacement.forCsv(csv)
            )
        )!!
        listOf(
            View("${style.club} #${style.seed} face-on", path.headX, path.headZ, path),
            View("${style.club} #${style.seed} down the line", FloatArray(path.headY.size) { -path.headY[it] }, path.headZ, path)
        )
    }

    /** Moves the finger along the path from one sample to another, wobbling; checks the club stays under it. */
    private fun follow(v: View, from: Int, to: Int, random: Random) {
        assertTrue(v.label, v.scrubber.grab(v.xs[from], v.ys[from], from, dp))
        val step = if (to > from) 8 else -8
        var i = from
        var at = from
        while (abs(to - i) > 8) {
            i += step
            val x = v.xs[i] + (random.nextGaussian() * 2 * dp).toFloat()
            val y = v.ys[i] + (random.nextGaussian() * 2 * dp).toFloat()
            at = v.scrubber.drag(x, y, dp)
            val off = hypot(v.xs[at] - v.xs[i], v.ys[at] - v.ys[i]) / dp
            assertTrue("${v.label}: $off dp from the finger, at $at for $i", off < 24f)
        }
        // The right part of the swing, not one that only passes close by.
        assertTrue("${v.label}: ended at $at for $to", abs(at - to) < 60)
    }

    @Test
    fun `following the path goes through the whole swing, over the top and down to the ball`() {
        for (seed in 1L..6L) for (v in views) follow(v, v.path.start, v.path.impact, Random(seed))
    }

    @Test
    fun `and all the way back again`() {
        for (seed in 1L..6L) for (v in views) follow(v, v.path.impact, v.path.start + 150, Random(seed))
    }

    @Test
    fun `turning back part way retraces the same way`() {
        val random = Random(3)
        for (v in views) {
            val half = (v.path.start + v.path.top) / 2
            follow(v, half, v.path.start + 150, random)
            val down = (v.path.turnaround + v.path.impact) / 2
            follow(v, v.path.impact, down, random)
            follow(v, down, v.path.impact, random)
        }
    }

    @Test
    fun `taking hold beside the clubhead doesn't move it`() {
        for (v in views) {
            val i = v.path.top - 100
            val x = v.xs[i] + 20 * dp
            val y = v.ys[i] - 15 * dp
            assertTrue(v.label, v.scrubber.grab(x, y, i, dp))
            assertEquals(v.label, v.xs[i], v.xs[v.scrubber.drag(x, y, dp)], dp)
        }
    }

    @Test
    fun `away from the clubhead there's nothing to hold, and off the path nothing to tap`() {
        for (v in views) {
            assertFalse(v.label, v.scrubber.grab(v.xs[v.path.top] + 60 * dp, v.ys[v.path.top], v.path.top, dp))
            assertNull(v.label, v.scrubber.tapped(3f, 3f, dp))
            val i = v.path.top - 150
            val hit = v.scrubber.tapped(v.xs[i], v.ys[i], dp)!!
            assertEquals(v.label, 0f, hypot(v.xs[hit] - v.xs[i], v.ys[hit] - v.ys[i]), dp)
        }
    }

    @Test
    fun `the follow-through can be dragged back to the ball`() {
        for (v in views) follow(v, v.path.impact + 60, v.path.impact, Random(4))
    }

    @Test
    fun `however near the other path the finger gets, the club stays on its own`() {
        for (v in views) for (percent in 15..75 step 10) {
            val p = v.path
            // Part way up, the finger wanders over to the downswing and back; then the reverse.
            val up = p.start + (p.top - p.start) * percent / 100
            val down = (p.turnaround..p.impact).minBy { hypot(v.xs[it] - v.xs[up], v.ys[it] - v.ys[up]) }
            for ((from, other, own) in listOf(Triple(up, down, p.start..p.top), Triple(down, up, p.turnaround..p.impact))) {
                assertTrue(v.label, v.scrubber.grab(v.xs[from], v.ys[from], from, dp))
                for (k in -40..40) {
                    // Not at the top itself, where going round is right.
                    if (hypot(v.xs[other + k] - v.xs[p.turnaround], v.ys[other + k] - v.ys[p.turnaround]) < 40 * dp) continue
                    val at = v.scrubber.drag(v.xs[other + k], v.ys[other + k], dp)
                    assertTrue("${v.label} $percent%: from $from to $at", at in own)
                }
            }
        }
    }

    @Test
    fun `a finger held well to one side still goes round the right way`() {
        for (v in views) for (side in listOf(-12f, 12f)) {
            val p = v.path
            assertTrue(v.label, v.scrubber.grab(v.xs[p.start], v.ys[p.start], p.start, dp))
            // Up the backswing only: never on the downswing.
            for (i in p.start..p.start + (p.top - p.start) * 6 / 10 step 8) {
                val at = v.scrubber.drag(v.xs[i] + side * dp, v.ys[i], dp)
                assertTrue("${v.label} side $side: $at for $i", at < p.top)
            }
        }
    }

    @Test
    fun `up to the top and straight back down to the ball is the downswing`() {
        for (v in views) {
            val p = v.path
            val highest = (p.start..p.top).maxBy { v.ys[it] }
            val rest = p.top - highest
            assertTrue(v.label, v.scrubber.grab(v.xs[p.start], v.ys[p.start], p.start, dp))
            for (i in p.start..highest + rest step 4) v.scrubber.drag(v.xs[i], v.ys[i], dp)
            var at = 0
            for (k in 0..100) at = v.scrubber.drag(v.xs[p.top] * (1 - k / 100f), v.ys[p.top] * (1 - k / 100f), dp)
            assertTrue("${v.label}: ended at $at, impact ${p.impact}", at > p.impact - 40)
        }
    }
}
