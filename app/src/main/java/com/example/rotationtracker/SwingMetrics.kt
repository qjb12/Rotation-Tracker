package com.example.rotationtracker

import java.util.concurrent.ConcurrentHashMap

/**
 * Swaps the sensor's X and Y axes (both accel and gyro) to correct for how the IMU
 * is physically mounted relative to the hip-belt model's own axes. Z is negated
 * along with the swap -- exchanging two axes of a right-handed frame flips its
 * handedness unless a third axis is also negated, and the rotation math (cross
 * products, Rodrigues' formula) assumes a right-handed frame, so skipping that
 * would make turn (yaw) rotate the wrong direction. Shared by MainActivity's live
 * capture path and SwingMetrics' history-derived stats so both apply the same fix.
 * Hip sensor only: the club sensor works its frame out from calibration instead.
 */
fun swapXAndYAxes(samples: List<ImuSample>): List<ImuSample> = samples.map { s ->
    s.copy(ax = s.ay, ay = s.ax, az = -s.az, gx = s.gy, gy = s.gx, gz = -s.gz)
}

/**
 * Derived per-swing results for history/progression/compare views, for either sensor.
 * Analyzing a swing means re-parsing and re-estimating a whole trace, so results are
 * cached by file path -- history files are never edited in place, only written once or
 * deleted, so there's no invalidation to worry about. Everything goes through
 * SwingAnalysis / ClubSwingAnalysis, so history numbers always match what the replay
 * screen shows for the same swing.
 */
object SwingMetrics {
    private class Digest(
        val summary: SwingSummary,
        val curve: SwingCurve?,
        /** Null when the file held no samples at all, or for the other sensor. */
        val hipQuality: SwingAnalysis.Quality? = null,
        val clubQuality: ClubSwingAnalysis.Quality? = null,
        /** The hip clip's lean from the stand-up reading; null if the swing was recorded without one. */
        val mountLeanDeg: Float? = null,
        /** The club sensor's angle off the shaft from the upright reading; null without one. */
        val shaftOffAxisDeg: Float? = null
    )

    // Concurrent: live captures compute stats on the Wi-Fi callback thread while the
    // history screen reads the same cache on the main thread.
    private val cache = ConcurrentHashMap<String, Digest>()

    private val emptyHip = Digest(SwingAnalysis.Summary(0f, null, null, null, null, null, null, null, null, null, null, null), null)

    private val emptyClub = Digest(ClubSwingAnalysis.EMPTY_SUMMARY, null)

    /** A club swing's numbers also depend on where the sensor sits, so a new distance means reading it again. */
    private fun keyOf(entry: SwingHistoryEntry) =
        if (entry.kind == SensorKind.CLUB) "${entry.file.path}@${SensorPlacement.belowHandsM}" else entry.file.path

    /** The file behind [entry] was rewritten: read it again next time. */
    fun forget(entry: SwingHistoryEntry) {
        cache.remove(keyOf(entry))
    }

    private fun digestFor(entry: SwingHistoryEntry): Digest =
        cache.getOrPut(keyOf(entry)) {
            val raw = entry.file.readText()
            when (entry.kind) {
                SensorKind.HIP -> {
                    val samples = swapXAndYAxes(ImuCsvParser.parse(raw))
                    if (samples.isEmpty()) return@getOrPut emptyHip
                    val mount = BodyMount.fromCsv(raw)
                    digestOf(SwingAnalysis.analyze(samples, OrientationEstimator.estimate(samples), mount), mount)
                }
                SensorKind.CLUB -> {
                    val samples = ImuCsvParser.parse(raw)
                    if (samples.isEmpty()) return@getOrPut emptyClub
                    val mount = ClubMount.fromCsv(raw)
                    val analysis = ClubSwingAnalysis.analyze(
                        samples, mount, ClubCatalog.lengthMeters(entry.club), SensorPlacement.forCsv(raw)
                    )
                    digestOf(analysis, mount)
                }
            }
        }

    private fun digestOf(analysis: SwingAnalysis, mount: BodyMount?) =
        Digest(analysis.summary, SwingCurve.of(analysis), hipQuality = analysis.quality, mountLeanDeg = mount?.leanDeg)

    private fun digestOf(analysis: ClubSwingAnalysis, mount: ClubMount?) =
        Digest(analysis.summary, SwingCurve.of(analysis), clubQuality = analysis.quality, shaftOffAxisDeg = mount?.offAxisDeg)

    fun summaryFor(entry: SwingHistoryEntry): SwingSummary = digestFor(entry).summary

    /** This swing's traces for overlaying; null if there was no clear swing in it. */
    fun curveFor(entry: SwingHistoryEntry): SwingCurve? = digestFor(entry).curve

    /**
     * The one number each history row and club card leads with: peak turn for the hips,
     * peak shaft speed for the club. Null when the swing didn't have one.
     */
    fun headlineFor(entry: SwingHistoryEntry): Float? = headlineOf(summaryFor(entry))

    fun headlineOf(summary: SwingSummary): Float? = when (summary) {
        is SwingAnalysis.Summary -> summary.peakTurnDeg
        is ClubSwingAnalysis.Summary -> summary.peakShaftSpeedDps
        else -> null
    }

    /** Everything the data export lists for one hip recording. */
    fun exportedFor(entry: SwingHistoryEntry, player: String): ExportedSwing {
        val digest = digestFor(entry)
        return ExportedSwing(
            player = player,
            club = entry.club,
            timestampMillis = entry.timestampMillis,
            durationMs = entry.durationMs,
            summary = digest.summary as SwingAnalysis.Summary,
            quality = digest.hipQuality,
            mountLeanDeg = digest.mountLeanDeg
        )
    }

    /** Everything the data export lists for one club recording. */
    fun exportedClubFor(entry: SwingHistoryEntry, player: String): ExportedClubSwing {
        val digest = digestFor(entry)
        return ExportedClubSwing(
            player = player,
            club = entry.club,
            timestampMillis = entry.timestampMillis,
            durationMs = entry.durationMs,
            summary = digest.summary as ClubSwingAnalysis.Summary,
            quality = digest.clubQuality,
            shaftOffAxisDeg = digest.shaftOffAxisDeg
        )
    }

    /** Seeds the cache with a swing that was just analyzed, so it isn't re-parsed. */
    fun remember(entry: SwingHistoryEntry, analysis: SwingAnalysis, mount: BodyMount?) {
        cache[keyOf(entry)] = digestOf(analysis, mount)
    }

    fun remember(entry: SwingHistoryEntry, analysis: ClubSwingAnalysis, mount: ClubMount?) {
        cache[keyOf(entry)] = digestOf(analysis, mount)
    }
}
