package com.example.rotationtracker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

class ClubTwirlTest {

    /** How the club is rolled in the hands. */
    private class Hands(
        /** Fastest the roll gets, deg/s, and how many times a second it goes back and forth. */
        val peakDps: Double = 500.0,
        val rollsPerS: Double = 1.4,
        /** The shaft tips this much for each degree of roll, always the same way in the room: a habit. */
        val tiltInStep: Double = 0.0,
        /** Turning across the shaft at random, rms deg/s. */
        val wobbleDps: Double = 0.0,
        /** The butt end this far above level. */
        val raisedDeg: Double = 0.0
    )

    /**
     * What the sensor feels, one sample a millisecond, with the club held level and rolled
     * by [hands]. The shaft runs along [SHAFT] in the sensor's axes. [halfTurn] is 0 with the
     * sensor on top, 180 with it underneath.
     */
    private fun roll(hands: Hands, halfTurn: Double, ms: Int, seed: Long = 1): List<ImuSample> {
        val random = Random(seed)
        val wobbles = List(2) { List(5) { Pair(0.4 + 3.6 * random.nextDouble(), 2 * PI * random.nextDouble()) } }
        val tiltToward = 2 * PI * random.nextDouble()
        val phase = 2 * PI * random.nextDouble()
        val swing = hands.peakDps / (2 * PI * hands.rollsPerS)
        val raised = Math.toRadians(hands.raisedDeg)
        return (0 until ms).map { t ->
            val s = t / 1000.0
            val rate = hands.peakDps * cos(2 * PI * hands.rollsPerS * s + phase)
            val angle = Math.toRadians(halfTurn + swing * sin(2 * PI * hands.rollsPerS * s + phase))
            // A direction across the shaft, fixed in the room at angle [a] from up, as the rolling sensor sees it.
            fun across(a: Double) = DoubleArray(3) { cos(a - angle) * UP[it] + sin(a - angle) * SIDE[it] }
            val tilt = across(tiltToward)
            val w = DoubleArray(3) { SHAFT[it] * rate + tilt[it] * rate * hands.tiltInStep }
            for ((k, axis) in listOf(across(0.0), across(PI / 2)).withIndex()) {
                val wobble = hands.wobbleDps / sqrt(2.0) * sqrt(2.0 / 5) * wobbles[k].sumOf { (f, p) -> sin(2 * PI * f * s + p) }
                for (i in 0..2) w[i] += axis[i] * wobble
            }
            // At rest it reads 1 g up; rolling pulls it in toward the shaft.
            val up = across(0.0)
            val pull = Math.toRadians(rate).let { it * it } * SENSOR_OUT_M
            val a = DoubleArray(3) { 9.81 * (cos(raised) * up[it] + sin(raised) * SHAFT[it]) - pull * UP[it] }
            ImuSample(t.toLong(), a[0].toFloat(), a[1].toFloat(), a[2].toFloat(), w[0].toFloat(), w[1].toFloat(), w[2].toFloat())
        }
    }

    /**
     * Rolls the club, turning it over when told to, until [twirl] is done or has said [most]
     * things. [sameEachTime]: the hands do exactly the same on each side.
     */
    private fun follow(
        twirl: ClubTwirl, hands: Hands, seed: Long = 1, most: Int = 6, sameEachTime: Boolean = true
    ): List<ClubTwirl.Event> {
        val events = ArrayList<ClubTwirl.Event>()
        var halfTurn = 0.0
        var part = 0L
        while (events.size < most && part < 40) {
            // The same habit each time: the tilt's direction comes from the seed.
            for (block in ClubTwirl.blocksOf(roll(hands, halfTurn, 3500, seed + if (sameEachTime) 0L else 1000L * part))) {
                val event = twirl.add(block)
                if (event == ClubTwirl.Event.NONE) continue
                events += event
                if (event == ClubTwirl.Event.DONE) return events
                if (event != ClubTwirl.Event.KEEP_GOING) {
                    halfTurn = 180.0 - halfTurn
                    break
                }
            }
            part++
        }
        return events
    }

    private fun offDeg(axis: FloatArray): Double =
        Math.toDegrees(acos(abs((0..2).sumOf { axis[it] * SHAFT[it] }).coerceAtMost(1.0)))

    private fun oneSide(hands: Hands, halfTurn: Double = 0.0, seed: Long = 1) =
        offDeg(ClubMount.Turning.of(roll(hands, halfTurn, 5000, seed), ClubTwirl.MIN_DPS).principal()!!.first)

    @Test
    fun `a clean twirl finds the shaft, one side and then the other`() {
        val twirl = ClubTwirl()
        assertEquals(listOf(ClubTwirl.Event.TURN_OVER, ClubTwirl.Event.DONE), follow(twirl, Hands(wobbleDps = 10.0)))

        val result = twirl.result!!
        assertEquals(0.0, offDeg(result.axis), 0.5)
        assertEquals(ClubTwirl.Quality.GOOD, ClubTwirl.Quality.of(result.withinDeg))
        assertEquals(1f, twirl.progress(), 0f)
    }

    @Test
    fun `a tilt in time with the roll cancels between the sides`() {
        for (seed in 1L..12L) {
            val hands = Hands(tiltInStep = 0.05)
            // Either side alone is out by a couple of degrees, and turning purely enough not to show it.
            assertTrue("seed $seed", oneSide(hands, seed = seed) > 1.8)
            assertNull(ClubTwirl().problemWith(ClubMount.Turning.of(roll(hands, 0.0, 500, seed), ClubTwirl.MIN_DPS)))

            val twirl = ClubTwirl()
            val events = follow(twirl, hands, seed)
            // The sides disagree, so it asks for more, then says how far out it could be.
            assertEquals(
                listOf(ClubTwirl.Event.TURN_OVER, ClubTwirl.Event.KEEP_GOING, ClubTwirl.Event.TURN_OVER, ClubTwirl.Event.DONE), events
            )
            assertTrue(twirl.goingAgain)
            assertEquals("seed $seed", 0.0, offDeg(twirl.result!!.axis), 0.6)
            // Both rounds came out the same: the tilt was a habit, and it has cancelled.
            assertEquals(ClubTwirl.Quality.GOOD, ClubTwirl.Quality.of(twirl.result!!.withinDeg))
        }
    }

    @Test
    fun `rounds that don't agree are rough`() {
        val twirl = ClubTwirl()
        // The shaft tilts with the roll one way in the first round, and another in the second.
        fun side(halfTurn: Double, tiltInStep: Double): ClubTwirl.Event {
            for (block in ClubTwirl.blocksOf(roll(Hands(tiltInStep = tiltInStep), halfTurn, 5000))) {
                val event = twirl.add(block)
                if (event != ClubTwirl.Event.NONE) return event
            }
            return ClubTwirl.Event.NONE
        }
        assertEquals(ClubTwirl.Event.TURN_OVER, side(0.0, 0.08))
        assertEquals(ClubTwirl.Event.KEEP_GOING, side(180.0, 0.0))
        assertEquals(ClubTwirl.Event.TURN_OVER, side(180.0, 0.16))
        assertEquals(ClubTwirl.Event.DONE, side(0.0, 0.0))
        assertEquals(ClubTwirl.Quality.ROUGH, ClubTwirl.Quality.of(twirl.result!!.withinDeg))
    }

    @Test
    fun `sides far apart start it over once, then a strong habit is let through`() {
        val twirl = ClubTwirl()
        val events = follow(twirl, Hands(tiltInStep = 0.2), most = 10)
        assertEquals(
            listOf(
                ClubTwirl.Event.TURN_OVER, ClubTwirl.Event.START_OVER,
                ClubTwirl.Event.TURN_OVER, ClubTwirl.Event.KEEP_GOING, ClubTwirl.Event.TURN_OVER, ClubTwirl.Event.DONE
            ), events
        )
        assertTrue(twirl.startedOver)
        assertEquals(0.0, offDeg(twirl.result!!.axis), 1.5)
        assertFalse(ClubTwirl.Quality.of(twirl.result!!.withinDeg) == ClubTwirl.Quality.GOOD)
    }

    @Test
    fun `sides hopelessly apart are never accepted`() {
        // The sensor turned on the shaft between the sides, every time.
        val twirl = ClubTwirl()
        val events = follow(twirl, Hands(tiltInStep = 0.45), most = 6)
        assertEquals(3, events.count { it == ClubTwirl.Event.START_OVER })
        assertNull(twirl.result)
    }

    @Test
    fun `a swinging shaft doesn't count, and spoils only its own stretch`() {
        val twirl = ClubTwirl()
        val swinging = ClubTwirl.blocksOf(roll(Hands(wobbleDps = 260.0), 0.0, 3000))
        for (block in swinging) {
            // The old limit was 0.85: these are what the stricter one is for.
            assertEquals(ClubTwirl.Problem.TILTING, twirl.problemWith(block))
            assertEquals(ClubTwirl.Event.NONE, twirl.add(block))
        }
        assertEquals(0f, twirl.progress(), 0f)
        assertEquals(0f, twirl.progress(swinging[0]), 0f)

        follow(twirl, Hands(wobbleDps = 10.0))
        assertEquals(0.0, offDeg(twirl.result!!.axis), 0.5)
    }

    @Test
    fun `too slow a roll, or none, gets nowhere but isn't called a problem`() {
        for (hands in listOf(Hands(peakDps = 60.0), Hands(peakDps = 0.0))) {
            val twirl = ClubTwirl()
            for (block in ClubTwirl.blocksOf(roll(hands, 0.0, 4000))) {
                assertNull(twirl.problemWith(block))
                assertEquals(ClubTwirl.Event.NONE, twirl.add(block))
            }
            assertEquals(0f, twirl.progress(), 0f)
        }
    }

    @Test
    fun `the second side only counts once the club is turned over`() {
        val twirl = ClubTwirl()
        val hands = Hands(wobbleDps = 10.0)
        val sameSide = ClubTwirl.blocksOf(roll(hands, 0.0, 5000))
        assertTrue(sameSide.any { twirl.add(it) == ClubTwirl.Event.TURN_OVER })
        assertTrue(twirl.onSecondSide)
        assertEquals(0.5f, twirl.progress(), 0.001f)

        for (block in sameSide) {
            assertEquals(ClubTwirl.Problem.NOT_TURNED_OVER, twirl.problemWith(block))
            assertEquals(ClubTwirl.Event.NONE, twirl.add(block))
        }
        assertEquals(0.5f, twirl.progress(), 0.001f)

        val other = ClubTwirl.blocksOf(roll(hands, 180.0, 5000))
        assertTrue(other.any { twirl.add(it) == ClubTwirl.Event.DONE })
        assertNotNull(twirl.result)
    }

    @Test
    fun `a twirl done right is never told to turn over again`() {
        // From small rolls to more than half a turn each way, gentle to very fast, club level or well off it.
        for (peak in listOf(200.0, 500.0, 900.0, 1400.0)) for (rolls in listOf(0.7, 1.2, 2.0)) for (raised in listOf(0.0, 40.0, 80.0)) {
            for (seed in 1L..4L) {
                val hands = Hands(peakDps = peak, rollsPerS = rolls, raisedDeg = raised, wobbleDps = 5.0)
                val twirl = ClubTwirl()
                val events = follow(twirl, hands, seed)
                assertEquals("$peak deg/s, $rolls a second, $raised deg up, seed $seed", ClubTwirl.Event.DONE, events.last())
                assertEquals(0.0, offDeg(twirl.result!!.axis), 1.0)
            }
        }
    }

    @Test
    fun `progress runs from nothing to all of it`() {
        val twirl = ClubTwirl()
        var last = 0f
        for (halfTurn in listOf(0.0, 180.0)) for (block in ClubTwirl.blocksOf(roll(Hands(), halfTurn, 5000))) {
            val partWay = twirl.progress(block)
            val event = twirl.add(block)
            assertTrue(partWay >= last && twirl.progress() >= last)
            last = twirl.progress()
            if (event != ClubTwirl.Event.NONE) break
        }
        assertEquals(1f, last, 0f)
    }

    @Test
    fun `how far out it says it could be is about how far out it is`() {
        for (wobble in listOf(30.0, 70.0)) {
            val results = (1L..40L).map { seed ->
                ClubTwirl().also { follow(it, Hands(wobbleDps = wobble), seed, sameEachTime = false) }.result!!
            }
            val off = results.map { offDeg(it.axis) }.average()
            val said = results.map { it.withinDeg.toDouble() }.average()
            assertTrue("wobble $wobble: said $said, was $off", off < said * 1.25 && said < off * 2.5)
        }
    }

    @Test
    fun `quality goes by how far out it could be`() {
        assertEquals(ClubTwirl.Quality.GOOD, ClubTwirl.Quality.of(0.5f))
        assertEquals(ClubTwirl.Quality.FAIR, ClubTwirl.Quality.of(1.4f))
        assertEquals(ClubTwirl.Quality.ROUGH, ClubTwirl.Quality.of(3f))
    }

    private companion object {
        /** The chip's height above the middle of the shaft. */
        const val SENSOR_OUT_M = 0.022

        /** The shaft in the sensor's axes, 12 deg off its Y: strapped on a little crooked. */
        val SHAFT = doubleArrayOf(sin(Math.toRadians(12.0)), cos(Math.toRadians(12.0)), 0.0)
        /** Square to it, out through the top of the sensor, and the third axis to go with them. */
        val UP = doubleArrayOf(0.0, 0.0, 1.0)
        val SIDE = doubleArrayOf(cos(Math.toRadians(12.0)), -sin(Math.toRadians(12.0)), 0.0)
    }
}
