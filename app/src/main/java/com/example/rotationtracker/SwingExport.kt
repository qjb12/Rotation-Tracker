package com.example.rotationtracker

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.sqrt

/** One hip-sensor recording as the data export lists it. [club] is the short code from history. */
data class ExportedSwing(
    val player: String,
    val club: String,
    val timestampMillis: Long,
    val durationMs: Long,
    val summary: SwingAnalysis.Summary,
    /** Null when the recording held no samples at all. */
    val quality: SwingAnalysis.Quality?,
    val mountLeanDeg: Float?
)

/** One club-sensor recording as the data export lists it. */
data class ExportedClubSwing(
    val player: String,
    val club: String,
    val timestampMillis: Long,
    val durationMs: Long,
    val summary: ClubSwingAnalysis.Summary,
    /** Null when the recording held no samples at all. */
    val quality: ClubSwingAnalysis.Quality?,
    /** Sensor's angle off the shaft from the upright reading; null without one. */
    val shaftOffAxisDeg: Float?
)

/**
 * Every player's numbers as one plain-text file: a key to what each column means,
 * swing counts, per-club averages with their spread, and then every recording with
 * its data-quality checks, so someone (or something) reading it cold can tell real
 * patterns from sensor trouble. The tables are CSV; lines starting with # are notes.
 * Hip-sensor tables come first; club-sensor tables follow under club_ names when there
 * are any club recordings.
 */
object SwingExport {

    private class Metric<S>(
        val key: String,
        val meaning: String,
        val decimals: Int,
        val pick: (S) -> Float?
    )

    /** What the table writer needs to know about one recording, whichever sensor took it. */
    private class Row<S>(
        val player: String,
        val club: String,
        val timestampMillis: Long,
        val summary: S,
        val counts: Boolean,
        val swingDetected: Boolean,
        val qualityCells: List<String>
    )

    private val hipMetrics = listOf<Metric<SwingAnalysis.Summary>>(
        Metric("peak_turn_deg", "hip turn from address to the top of the backswing", 1) { it.peakTurnDeg },
        Metric("hips_open_deg", "furthest the hips turn past address toward the target after the top", 1) { it.maxOpenDeg },
        Metric("rotation_range_deg", "peak_turn_deg + hips_open_deg", 1) { it.rotationRangeDeg },
        Metric("peak_hip_speed_dps", "fastest hip rotation in the downswing (gyro about the pelvis axis)", 0) { it.peakHipSpeedDegPerSec },
        Metric("top_to_peak_speed_ms", "time from the top to peak hip speed", 0) { it.peakSpeedAfterTopMs?.toFloat() },
        Metric("backswing_ms", "time from takeaway to the top", 0) { it.backswingMs?.toFloat() },
        Metric("tempo_ratio", "backswing_ms / top_to_peak_speed_ms", 2) { it.tempoRatio },
        Metric("setup_bend_deg", "forward bend of the pelvis at address (0 = standing straight)", 1) { it.setupForwardBendDeg },
        Metric("setup_lead_hip_deg", "lead hip height at address (+ = lead hip higher)", 1) { it.setupLeadHipUpDeg },
        Metric("bend_lost_deg", "setup bend minus the least bend between the top and peak speed (+ = stood up)", 1) { it.bendLossDeg },
        Metric("lead_hip_at_top_deg", "lead hip height at the top (+ = higher)", 1) { it.leadHipUpAtTopDeg },
        Metric("lead_hip_at_speed_deg", "lead hip height at peak hip speed (+ = higher)", 1) { it.leadHipUpAtPeakSpeedDeg }
    )

    private val clubMetrics = listOf<Metric<ClubSwingAnalysis.Summary>>(
        Metric("club_speed_mph", "estimated clubhead speed at impact: shaft speed x (club length + ${fmt(ClubSwingAnalysis.EFFECTIVE_ARM_M, 2)} m)", 1) { it.clubSpeedMph },
        Metric("shaft_speed_at_impact_dps", "how fast the shaft was swinging at impact", 0) { it.shaftSpeedAtImpactDps },
        Metric("peak_shaft_speed_dps", "fastest the shaft swung in the downswing", 0) { it.peakShaftSpeedDps },
        Metric("peak_before_impact_ms", "how long before impact the shaft peaked (+ = early, speed bled off)", 0) { it.peakSpeedBeforeImpactMs?.toFloat() },
        Metric("face_at_impact_deg", "face direction at impact against its address aim (+ = open, - = closed)", 1) { it.faceAtImpactDeg },
        Metric("face_open_at_top_deg", "face roll about the shaft from address to the top (+ = opened)", 1) { it.faceRotationAtTopDeg },
        Metric("face_closure_deg", "face roll from the top to impact (+ = closed by that much)", 1) { it.faceClosureDeg },
        Metric("peak_closure_rate_dps", "fastest the face closed in the downswing", 0) { it.peakClosureRateDps },
        Metric("backswing_arc_deg", "clubhead's angle around the hands at the top, face-on (270 = about parallel)", 1) { it.backswingArcDeg },
        Metric("backswing_ms", "time from takeaway to the top", 0) { it.backswingMs?.toFloat() },
        Metric("downswing_ms", "time from the top to impact", 0) { it.downswingMs?.toFloat() },
        Metric("tempo_ratio", "backswing_ms / downswing_ms", 2) { it.tempoRatio },
        Metric("shaft_at_top_deg", "clubhead against the hands at the top (+ = short of parallel, - = past it)", 1) { it.shaftAtTopDeg },
        Metric("shaft_lean_at_impact_deg", "shaft lean at impact against address (+ = hands further ahead)", 1) { it.shaftLeanAtImpactDeg },
        Metric("shaft_angle_change_deg", "shaft angle from the ground at impact against address (+ = more upright)", 1) { it.shaftAngleChangeAtImpactDeg },
        Metric("address_shaft_angle_deg", "shaft angle from the ground at address", 1) { it.addressShaftAngleDeg },
        Metric("backswing_plane_deg", "tilt of the plane the shaft swings in going back, from the ground", 1) { it.backswingPlaneDeg },
        Metric("downswing_plane_deg", "the same coming down", 1) { it.downswingPlaneDeg },
        Metric("plane_shift_deg", "downswing_plane_deg - backswing_plane_deg (+ = steeper coming down)", 1) { it.planeShiftDeg }
    )

    private val hipQualityColumns = listOf(
        "duration_ms", "samples", "rate_hz", "max_gap_ms", "has_gaps", "gyro_clipped_at_dps",
        "setup_motion_dps", "moved_at_setup", "address_accel_ms2", "address_tilt_deg",
        "posture_issue", "mount_lean_deg"
    )

    private val clubQualityColumns = listOf(
        "duration_ms", "samples", "rate_hz", "max_gap_ms", "has_gaps", "gyro_clipped_at_dps",
        "setup_motion_dps", "moved_at_setup", "address_accel_ms2", "frame_issue",
        "shaft_from_reading", "shaft_off_axis_deg", "impact_from", "accel_clipped_ms"
    )

    fun report(
        swings: List<ExportedSwing>,
        playerOrder: List<String>,
        exportedAtMillis: Long,
        zone: TimeZone = TimeZone.getDefault(),
        clubSwings: List<ExportedClubSwing> = emptyList()
    ): String {
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).apply { timeZone = zone }
        val offset = SimpleDateFormat("'UTC'XXX", Locale.US).apply { timeZone = zone }.format(Date(exportedAtMillis))
        val hipRows = swings.map(::hipRow)
        val clubRows = clubSwings.map(::clubRow)
        val counted = hipRows.count { it.counts } + clubRows.count { it.counts }

        val out = StringBuilder()
        fun line(text: String = "") = out.append(text).append('\n')

        line("# Rotation Tracker data export")
        line("# Exported ${stamp.format(Date(exportedAtMillis))} ($offset); every time below is local time.")
        line("# ${playerOrder.size} player(s), ${swings.size + clubSwings.size} recording(s), $counted counted in the averages.")
        line("#")
        line("# HIP SENSOR (tables swing_counts, averages, recordings): on the belt, 1 kHz IMU.")
        line("# Angles in degrees, speeds in deg/s, times in ms.")
        line("# A recording counts toward the averages only if a swing was found (peak turn of at least")
        line("# ${fmt(SwingAnalysis.MIN_SWING_TURN_DEG, 0)} deg) and the hips turned through after the top; this matches the app's own numbers.")
        line("# \"Lead hip\" is the hip that moves toward the ball in the backswing, worked out per swing.")
        line("# Empty cells mean the value couldn't be measured for that swing.")
        line("#")
        line("# Metrics:")
        hipMetrics.forEach { line("#   ${it.key}: ${it.meaning}") }
        line("#")
        line("# Data-quality columns (recordings table):")
        line("#   samples, rate_hz, max_gap_ms: how much data arrived and the longest hole in it")
        line("#   gyro_clipped_at_dps: gyro full-scale limit it was pinned at (real speed was higher); empty = never clipped")
        line("#   setup_motion_dps: peak rotation while supposedly still at address; moved_at_setup = over ${fmt(SwingAnalysis.SETUP_MOTION_LIMIT_DPS, 0)}")
        line("#   address_accel_ms2: accelerometer magnitude at address (~9.81 when gravity is in the data)")
        line("#   address_tilt_deg: pelvis axis from vertical at address; posture isn't reported past ${fmt(SwingAnalysis.MAX_PLAUSIBLE_ADDRESS_TILT_DEG, 0)}")
        line("#   posture_issue: why bend / lead hip are empty (NO_GRAVITY or NOT_UPRIGHT)")
        line("#   mount_lean_deg: clip lean from the stand-up check, already corrected for; empty = no stand-up check")
        if (clubSwings.isNotEmpty()) {
            line("#")
            line("# CLUB SENSOR (tables club_swing_counts, club_averages, club_recordings): strapped to the shaft, 1 kHz IMU.")
            line("# Face numbers are against the face's aim at address (soled square), so + = open, - = closed")
            line("# for either hand. Club speed is an estimate from shaft rotation and the club's standard length.")
            line("# A recording counts if the club swung back at least ${fmt(ClubSwingAnalysis.MIN_SWING_ARC_DEG, 0)} deg and came back down through impact.")
            line("#")
            line("# Metrics:")
            clubMetrics.forEach { line("#   ${it.key}: ${it.meaning}") }
            line("#")
            line("# Data-quality columns (club_recordings table), beyond the hip ones above:")
            line("#   frame_issue: why there's no swing frame (NO_GRAVITY = no still 1 g at address, SHAFT_VERTICAL = shaft upright at address)")
            line("#   shaft_from_reading: the shaft axis came from the upright check; no = guessed from the nearest sensor axis")
            line("#   shaft_off_axis_deg: how far the sensor sat off the shaft in the upright check")
            line("#   impact_from: STRIKE = the ball strike's shock in the gyro; SHAFT_RETURN = no strike found (practice swing), shaft back at address")
            line("#   accel_clipped_ms: time the accelerometer sat at its 16 g limit (normal in the downswing; nothing relies on it there)")
        }
        line()

        tables(::line, stamp, playerOrder, "", hipRows, hipMetrics, hipQualityColumns)
        if (clubRows.isNotEmpty()) {
            line()
            tables(::line, stamp, playerOrder, "club_", clubRows, clubMetrics, clubQualityColumns)
        }
        return out.toString()
    }

    private fun hipRow(swing: ExportedSwing): Row<SwingAnalysis.Summary> {
        val q = swing.quality
        return Row(
            swing.player, swing.club, swing.timestampMillis, swing.summary,
            PlayerComparison.counts(swing.summary), q?.swingDetected ?: false,
            listOf(
                swing.durationMs.toString(),
                q?.sampleCount?.toString() ?: "0",
                q?.let { fmt(it.sampleRateHz, 1) } ?: "",
                q?.maxGapMs?.toString() ?: "",
                q?.let { yesNo(it.hasGaps) } ?: "",
                q?.gyroSaturatedAtDps?.let { fmt(it, 0) } ?: "",
                q?.let { fmt(it.setupMotionDps, 1) } ?: "",
                q?.let { yesNo(it.movedAtSetup) } ?: "",
                q?.let { fmt(it.addressAccelMs2, 2) } ?: "",
                q?.let { fmt(it.addressTiltDeg, 1) } ?: "",
                q?.postureIssue?.name ?: "",
                swing.mountLeanDeg?.let { fmt(it, 1) } ?: ""
            )
        )
    }

    private fun clubRow(swing: ExportedClubSwing): Row<ClubSwingAnalysis.Summary> {
        val q = swing.quality
        return Row(
            swing.player, swing.club, swing.timestampMillis, swing.summary,
            PlayerComparison.counts(swing.summary), q?.swingDetected ?: false,
            listOf(
                swing.durationMs.toString(),
                q?.sampleCount?.toString() ?: "0",
                q?.let { fmt(it.sampleRateHz, 1) } ?: "",
                q?.maxGapMs?.toString() ?: "",
                q?.let { yesNo(it.hasGaps) } ?: "",
                q?.gyroSaturatedAtDps?.let { fmt(it, 0) } ?: "",
                q?.let { fmt(it.setupMotionDps, 1) } ?: "",
                q?.let { yesNo(it.movedAtSetup) } ?: "",
                q?.let { fmt(it.addressAccelMs2, 2) } ?: "",
                q?.frameIssue?.name ?: "",
                q?.let { yesNo(it.shaftFromReading) } ?: "",
                swing.shaftOffAxisDeg?.let { fmt(it, 1) } ?: "",
                q?.impactSource?.name ?: "",
                q?.accelClippedMs?.toString() ?: ""
            )
        )
    }

    /** The three tables -- counts, averages, every recording -- for one sensor's swings. */
    private fun <S> tables(
        line: (String) -> StringBuilder,
        stamp: SimpleDateFormat,
        playerOrder: List<String>,
        prefix: String,
        rows: List<Row<S>>,
        metrics: List<Metric<S>>,
        qualityColumns: List<String>
    ) {
        val groups = rows
            .groupBy { it.player to it.club }
            .entries
            .sortedWith(compareBy({ playerRank(playerOrder, it.key.first) }, { bagRank(it.key.second) }, { it.key.second }))

        line("## ${prefix}swing_counts")
        line("player,club,recordings,counted,first,last")
        groups.forEach { (key, group) ->
            val times = group.map { it.timestampMillis }
            line(csv(
                key.first, ClubCatalog.displayName(key.second), group.size.toString(),
                group.count { it.counts }.toString(),
                stamp.format(Date(times.min())), stamp.format(Date(times.max()))
            ))
        }
        line("")

        line("## ${prefix}averages")
        line("# Over counted swings only. sd is the population standard deviation.")
        line("player,club,metric,n,mean,sd,min,median,max")
        groups.forEach { (key, group) ->
            val summaries = group.filter { it.counts }.map { it.summary }
            metrics.forEach { metric ->
                val values = summaries.mapNotNull(metric.pick)
                if (values.isEmpty()) return@forEach
                val mean = values.average()
                val sd = sqrt(values.map { (it - mean) * (it - mean) }.average())
                val d = metric.decimals
                line(csv(
                    key.first, ClubCatalog.displayName(key.second), metric.key, values.size.toString(),
                    fmt(mean, d + 1), fmt(sd, d + 1), fmt(values.min(), d), fmt(median(values), d), fmt(values.max(), d)
                ))
            }
        }
        line("")

        line("## ${prefix}recordings")
        line("# Every recording, oldest first, including the ones that didn't count.")
        line((listOf("player", "club", "recorded", "counted", "swing_detected") + metrics.map { it.key } + qualityColumns).joinToString(","))
        rows.sortedWith(compareBy({ it.timestampMillis }, { playerRank(playerOrder, it.player) })).forEach { row ->
            val cells = mutableListOf(
                row.player,
                ClubCatalog.displayName(row.club),
                stamp.format(Date(row.timestampMillis)),
                yesNo(row.counts),
                yesNo(row.swingDetected)
            )
            metrics.forEach { cells += it.pick(row.summary)?.let { v -> fmt(v, it.decimals) } ?: "" }
            cells += row.qualityCells
            line(csv(*cells.toTypedArray()))
        }
    }

    /** Roster order; anyone not on it (shouldn't happen) goes last. */
    private fun playerRank(order: List<String>, player: String): Int =
        order.indexOf(player).let { if (it < 0) order.size else it }

    /** Clubs in the order they sit in a bag, longest first. */
    internal fun bagRank(code: String): Int {
        val digit = code.firstOrNull()?.takeIf { it.isDigit() }?.let { it - '0' }
        return when {
            code == "Dr" -> 0
            digit != null && code.length == 2 && code[1] == 'w' -> 10 + digit
            code == "Hyb" -> 30
            code == "Di" -> 40
            digit != null && code.length == 2 && code[1] == 'i' -> 50 + digit
            code == "PW" -> 70
            code == "GW" -> 71
            code == "SW" -> 72
            else -> 100
        }
    }

    private fun median(values: List<Float>): Double {
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid].toDouble() else (sorted[mid - 1] + sorted[mid]) / 2.0
    }

    private fun yesNo(value: Boolean) = if (value) "yes" else "no"

    private fun fmt(value: Float, decimals: Int) = fmt(value.toDouble(), decimals)

    private fun fmt(value: Double, decimals: Int) = String.format(Locale.US, "%.${decimals}f", value)

    /** One CSV row; cells with commas, quotes or line breaks (a player's name, say) are quoted. */
    internal fun csv(vararg cells: String): String = cells.joinToString(",") { cell ->
        if (cell.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + cell.replace("\"", "\"\"") + "\"" else cell
    }
}
