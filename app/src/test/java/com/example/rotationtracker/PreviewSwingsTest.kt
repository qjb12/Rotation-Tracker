package com.example.rotationtracker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Preview player's simulated swings, read the way the app reads saved swings: each
 * must come out as the swing it was built to be, on every screen's numbers.
 */
class PreviewSwingsTest {

    private class Read(val hip: SwingAnalysis, val club: ClubSwingAnalysis, val alignment: SwingPair.Alignment)

    private fun read(style: PreviewSwings.Style): Read {
        val swing = PreviewSwings.generate(style, "preview-test", 1_000_000L)
        val hipSamples = swapXAndYAxes(ImuCsvParser.parse(swing.hipCsv))
        val hip = SwingAnalysis.analyze(hipSamples, OrientationEstimator.estimate(hipSamples), BodyMount.fromCsv(swing.hipCsv))
        val clubSamples = ImuCsvParser.parse(swing.clubCsv)
        val club = ClubSwingAnalysis.analyze(
            clubSamples, OrientationEstimator.estimate(clubSamples), ClubMount.fromCsv(swing.clubCsv),
            ClubCatalog.lengthMeters(style.club)
        )
        val alignment = SwingPair.align(SyncStamp.fromCsv(swing.hipCsv), SyncStamp.fromCsv(swing.clubCsv))!!
        assertEquals(swing.hipSamples, hipSamples.size)
        return Read(hip, club, alignment)
    }

    @Test
    fun `every preview swing reads as a full pair`() {
        for (style in PreviewSwings.styles) {
            val r = read(style)
            val c = r.club
            val label = "${style.club} #${style.seed}"

            assertTrue(label, r.hip.quality.swingDetected)
            assertTrue(label, c.quality.swingDetected)
            assertTrue(label, c.quality.shaftFromReading && c.quality.faceFromReading)
            assertEquals(label, ClubSwingAnalysis.ImpactSource.STRIKE, c.quality.impactSource)
            assertEquals(label, 0L, r.alignment.offsetMs)
            assertTrue(label, r.alignment.exact)

            val s = c.summary
            // A tipped plane shifts the face-on arc by a few degrees.
            assertEquals(label, style.topArcDeg.toFloat(), s.backswingArcDeg!!, 7f)
            assertEquals(label, style.forwardPressDeg.toFloat(), s.addressShaftLeanDeg!!, 1.5f)
            // Face at impact: the roll left at impact, seen as a heading (a few degrees either way).
            assertTrue(label, kotlin.math.abs(s.faceAtImpactDeg!!) < 8f)
            assertTrue("$label speed ${s.clubSpeedMph}", s.clubSpeedMph!! in 60f..125f)
            assertEquals(label, style.hipTopDeg.toFloat(), r.hip.summary.peakTurnDeg, 3f)

            assertNotNull(label, SwingPair.sequence(r.hip, c, r.alignment.offsetMs))
            assertTrue(label, SwingPair.takeaway(r.hip, c, r.alignment.offsetMs)!!.hasCurve)
        }
    }

    @Test
    fun `the planes go where each swing was built to send them`() {
        val solid = read(PreviewSwings.styles[0]).club.summary
        val overTheTop = read(PreviewSwings.styles[2]).club.summary

        // Shallower coming down than going back...
        assertTrue("${solid.downswingPlaneDeg} vs ${solid.backswingPlaneDeg}", solid.downswingPlaneDeg!! < solid.backswingPlaneDeg!!)
        // ...and over the top: steeper coming down than the shaft sat at address.
        assertTrue("${overTheTop.downswingPlaneDeg} vs ${overTheTop.addressShaftAngleDeg}", overTheTop.downswingPlaneDeg!! > overTheTop.addressShaftAngleDeg!!)
    }

    @Test
    fun `the face gauge at impact agrees with the face at impact`() {
        val report = PreviewSwings.styles.map { style ->
            val c = read(style).club
            val impact = c.phases!!.impact!!
            Triple("${style.club} #${style.seed}", c.faceRotationDeg[impact], c.summary.faceAtImpactDeg!!)
        }
        val message = report.joinToString("; ") { (l, roll, face) -> "$l roll %.1f face %.1f".format(roll, face) }
        for ((_, roll, face) in report) assertEquals(message, face, roll, 4f)
    }

    @Test
    fun `the down-the-line path leaves the ball, loops over the top and comes back to it`() {
        for (style in PreviewSwings.styles) {
            val c = read(style).club
            val label = "${style.club} #${style.seed}"
            val path = ClubPath.of(c)
            assertNotNull(label, path)
            path!!
            // Starts and ends on the ball.
            assertEquals(label, 0f, path.headY[path.start], 0.03f)
            assertEquals(label, 0f, path.headZ[path.start], 0.03f)
            assertEquals(label, 0f, path.headY[path.impact], 0.01f)
            assertEquals(label, 0f, path.headZ[path.impact], 0.01f)
            // At the top: well up, and back over the golfer's side.
            assertTrue("$label top z ${path.headZ[path.top]}", path.headZ[path.top] > 1.2f)
            assertTrue("$label top y ${path.headY[path.top]}", path.headY[path.top] > 0.3f)
            // Nothing goes far through the ground.
            for (k in path.start..path.impact) assertTrue("$label z ${path.headZ[k]} at $k", path.headZ[k] > -0.1f)
        }
    }

    @Test
    fun `the path is drawn on the face's target line, not the pressed shaft's`() {
        val c = read(PreviewSwings.styles[0]).club
        // In the turned frame, the address shaft leans toward the target by the measured lean.
        val yaw = Math.toRadians(c.aimYawDeg.toDouble())
        val along = kotlin.math.cos(yaw) * c.shaftAlongTarget[0] + kotlin.math.sin(yaw) * c.shaftTowardGolfer[0]
        val lean = Math.toDegrees(kotlin.math.atan2(along, c.shaftUp[0].toDouble())).toFloat()
        assertEquals(c.summary.addressShaftLeanDeg!!, lean, 0.5f)
        assertTrue("yaw ${c.aimYawDeg}", kotlin.math.abs(c.aimYawDeg) > 5f)
    }

    @Test
    fun `a shallow downswing loops inside the backswing and over-the-top outside`() {
        fun downMinusBack(style: PreviewSwings.Style): Float {
            val path = ClubPath.of(read(style).club)!!
            val zRef = 0.5f * path.handsZ[path.start]
            val back = (path.start..path.top).first { path.headZ[it] >= zRef }
            val down = (path.top..path.impact).last { path.headZ[it] >= zRef }
            // + = the downswing is further toward the golfer (inside) at that height.
            return path.headY[down] - path.headY[back]
        }
        val solid = downMinusBack(PreviewSwings.styles[0])
        val overTheTop = downMinusBack(PreviewSwings.styles[2])
        assertTrue("solid $solid", solid > 0f)
        assertTrue("over the top $overTheTop", overTheTop < 0f)
    }

    @Test
    fun `shaft lift is the up-and-down share of the swing`() {
        for (style in PreviewSwings.styles) {
            val c = read(style).club
            val label = "${style.club} #${style.seed}"
            val p = c.phases!!
            val lift = c.shaftLiftDeg[p.top] - c.shaftLiftDeg[p.takeaway]
            // Swung round a plane tilted P from the ground, sin P of the swing is lift.
            val expected = c.arcDeg[p.top] * kotlin.math.sin(Math.toRadians(c.summary.backswingPlaneDeg!!.toDouble())).toFloat()
            assertEquals("$label lift $lift expected $expected", expected, lift, expected * 0.1f)
        }
    }

    @Test
    fun `lift against turn runs from address to the top`() {
        for (style in PreviewSwings.styles) {
            val r = read(style)
            val label = "${style.club} #${style.seed}"
            val lt = SwingPair.liftVsTurn(r.hip, r.club, r.alignment.offsetMs)
            assertNotNull(label, lt)
            lt!!
            assertEquals(label, 0f, lt.shaftLiftDeg[0], 0.01f)
            assertEquals(label, 0f, lt.hipTurnDeg[0], 2f)
            assertEquals(label, r.club.phases!!.top, r.club.timesMs.indexOfFirst { it == lt.clubTimesMs[lt.top] })
            assertNotNull(label, lt.shaftLevel)
            assertTrue(label, lt.shaftLiftDeg[lt.shaftLevel!!] < lt.shaftLiftDeg[lt.top])
            assertEquals(label, lt.shaftLevel, lt.pointAt(lt.clubTimesMs[lt.shaftLevel!!]))
            assertEquals(label, null, lt.pointAt(lt.clubTimesMs[lt.top] + 1))
        }
    }

    @Test
    fun `the arms-only swing lifts more for its hip turn`() {
        fun ratio(style: PreviewSwings.Style): Float {
            val r = read(style)
            return SwingPair.liftVsTurn(r.hip, r.club, r.alignment.offsetMs)!!.liftPerHipDegreeAtTop!!
        }
        val together = ratio(PreviewSwings.styles[0])
        val armsOnly = ratio(PreviewSwings.styles[1])
        assertTrue("arms only $armsOnly vs together $together", armsOnly > together * 1.3f)
    }

    @Test
    fun `the arms-only swing's hips lag the club`() {
        val together = read(PreviewSwings.styles[0])
        val armsOnly = read(PreviewSwings.styles[1])
        val t1 = SwingPair.takeaway(together.hip, together.club, 0L)!!
        val t2 = SwingPair.takeaway(armsOnly.hip, armsOnly.club, 0L)!!

        // Lead is - when the club starts first: the arms-only club gets well ahead.
        assertTrue("${t2.startLeadMs} vs ${t1.startLeadMs}", t2.startLeadMs!! < t1.startLeadMs!!)
        assertTrue(t2.hipTurnAtShaftLevelDeg!! < t1.hipTurnAtShaftLevelDeg!!)
        assertTrue(t2.faceRollAtShaftLevelDeg!! > t1.faceRollAtShaftLevelDeg!!)
    }
}
