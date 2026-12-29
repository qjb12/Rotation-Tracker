package com.example.rotationtracker

import java.util.Calendar
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sqrt

/** One analyzed swing, from either sensor, as the Compare tab needs it. */
data class ComparedSwing(
    val club: String,
    val summary: SwingSummary,
    val curve: SwingCurve? = null,
    val timestampMillis: Long = 0L
)

/** One day's swings with a club, newest first. [day] is that day's local midnight. */
class SwingSession(val day: Long, val swings: List<ComparedSwing>)

/**
 * A number the Compare tab shows for each player, for either sensor: an average or a
 * spread over that player's swings, formatted the way the rest of the app shows it.
 */
interface CompareStat {
    val title: String
    val note: String
    val format: (Float) -> String
    fun valueFor(summaries: List<SwingSummary>): Float?

    /** How far apart the highest and lowest of [values] are; null with fewer than two to compare. */
    fun gapLabel(values: List<Float?>): String?

    /** [value] against the player's own [average]; null if either is missing. */
    fun deltaLabel(value: Float?, average: Float?): String?
}

private fun gapLabelOf(values: List<Float?>, unit: String, decimals: Int): String? {
    val known = values.filterNotNull()
    if (known.size < 2) return null
    return String.format("%.${decimals}f$unit apart", known.max() - known.min())
}

private fun deltaLabelOf(value: Float?, average: Float?, unit: String, decimals: Int): String? {
    if (value == null || average == null) return null
    val delta = value - average
    if (abs(delta) < 0.5f / 10f.pow(decimals)) return "Level with average"
    return String.format("%+.${decimals}f$unit vs average", delta)
}

/**
 * The hip sensor's numbers. Metrics stay neutral on purpose: more turn isn't
 * automatically better.
 */
enum class CompareMetric(
    override val title: String,
    override val note: String,
    private val compute: (List<SwingAnalysis.Summary>) -> Float?,
    override val format: (Float) -> String,
    private val gapUnit: String,
    private val gapDecimals: Int = 0
) : CompareStat {
    PEAK_TURN("Peak turn", "Average hip turn at the top of the backswing", average { it.peakTurnDeg }, ::degrees, "°"),
    TURN_SPREAD(
        "Turn consistency", "Swing-to-swing spread in peak turn · smaller is more repeatable",
        spread { it.peakTurnDeg }, { String.format("±%.1f°", it) }, "°", 1
    ),
    MAX_OPEN("Hips open", "Average hip turn past address in the follow-through", average { it.maxOpenDeg }, ::degrees, "°"),
    HIP_SPEED(
        "Peak hip speed", "Average fastest hip rotation in the downswing",
        average { it.peakHipSpeedDegPerSec }, { String.format("%.0f°/s", it) }, "°/s"
    ),
    TEMPO(
        "Hip tempo", "Backswing time ÷ time from the top to peak speed",
        average { it.tempoRatio }, { String.format("%.1f : 1", it) }, "", 1
    ),
    SETUP_BEND("Setup bend", "Average forward bend at address", average { it.setupForwardBendDeg }, ::degrees, "°"),
    BEND_LOST("Bend lost", "Average forward bend given up by peak hip speed", average { it.bendLossDeg }, ::degrees, "°"),
    LEAD_HIP(
        "Lead hip at speed", "At peak hip speed · + is lead hip higher, − lower",
        average { it.leadHipUpAtPeakSpeedDeg }, { String.format("%+.0f°", it) }, "°"
    );

    override fun valueFor(summaries: List<SwingSummary>): Float? = compute(summaries.filterIsInstance<SwingAnalysis.Summary>())
    override fun gapLabel(values: List<Float?>) = gapLabelOf(values, gapUnit, gapDecimals)
    override fun deltaLabel(value: Float?, average: Float?) = deltaLabelOf(value, average, gapUnit, gapDecimals)
}

/**
 * The club sensor's numbers: only the ones it measures closely enough to compare.
 */
enum class ClubCompareMetric(
    override val title: String,
    override val note: String,
    private val compute: (List<ClubSwingAnalysis.Summary>) -> Float?,
    override val format: (Float) -> String,
    private val gapUnit: String,
    private val gapDecimals: Int = 0
) : CompareStat {
    TEMPO(
        "Tempo", "Backswing time ÷ downswing time (top to impact)",
        average { it.tempoRatio }, { String.format("%.1f : 1", it) }, "", 1
    ),
    TEMPO_SPREAD(
        "Tempo consistency", "Swing-to-swing spread in tempo · smaller is more repeatable",
        spread { it.tempoRatio }, { String.format("±%.2f", it) }, "", 2
    ),
    SHAFT_SPEED(
        "Peak shaft speed", "Fastest the shaft swings coming down",
        average { it.peakShaftSpeedDps }, { String.format("%,.0f°/s", it) }, "°/s"
    ),
    BACK_PLANE("Backswing plane", "Tilt from the ground going back", average { it.backswingPlaneDeg }, ::degrees, "°"),
    PLANE_SHIFT(
        "Plane shift", "Downswing plane against the backswing's · + steeper, − flatter",
        average { it.planeShiftDeg }, { String.format("%+.0f°", it) }, "°"
    ),
    AT_TOP(
        "At the top", "Clubhead against parallel as the hands start down · + short of it, − past it",
        average { it.shaftAtTopDeg }, { String.format("%+.0f°", it) }, "°"
    ),
    TRANSITION_LAG(
        "Transition lag", "How long the club keeps going back after the hands start down",
        average { it.transitionLagMs?.toFloat() }, { String.format("%.0f ms", it) }, " ms"
    );

    override fun valueFor(summaries: List<SwingSummary>): Float? = compute(summaries.filterIsInstance<ClubSwingAnalysis.Summary>())
    override fun gapLabel(values: List<Float?>) = gapLabelOf(values, gapUnit, gapDecimals)
    override fun deltaLabel(value: Float?, average: Float?) = deltaLabelOf(value, average, gapUnit, gapDecimals)
}

private fun degrees(value: Float) = String.format("%.0f°", value)

/** Average over the swings where it could be measured; null if none could. */
private fun <S> average(pick: (S) -> Float?): (List<S>) -> Float? = { summaries ->
    summaries.mapNotNull(pick).takeIf { it.isNotEmpty() }?.average()?.toFloat()
}

/** Standard deviation, the same measure as the progression screen; needs two swings. */
private fun <S> spread(pick: (S) -> Float?): (List<S>) -> Float? = { summaries ->
    standardDeviation(summaries.mapNotNull(pick))
}

/** Null with fewer than two values. */
internal fun standardDeviation(values: List<Float>): Float? {
    if (values.size < 2) return null
    val mean = values.average()
    return sqrt(values.map { (it - mean) * (it - mean) }.average()).toFloat()
}

object PlayerComparison {

    /** The most players a direct comparison holds at once. */
    const val MAX_DIRECT_PLAYERS = 3

    /**
     * Whether a recording counts toward a player's numbers: a swing was found and it came
     * through after the top (the hips, or the club back down through the ball).
     */
    fun counts(summary: SwingSummary) = summary.counts

    private fun isRealSwing(swing: ComparedSwing) = counts(swing.summary)

    /**
     * The summaries behind one player's numbers: their swings with [club] (null = every
     * club). Hands-free can record a capture with no real swing in it (the golfer walked
     * off, say), which would only drag the averages down, so those don't count.
     */
    fun summaries(swings: List<ComparedSwing>, club: String?): List<SwingSummary> =
        swings.filter { (club == null || it.club == club) && isRealSwing(it) }.map { it.summary }

    /** One player's average swing with [club], for overlaying; null if they have none. */
    fun averageCurve(swings: List<ComparedSwing>, club: String): SwingCurve? =
        SwingCurve.average(swings.filter { it.club == club && isRealSwing(it) }.mapNotNull { it.curve })

    /** Every club with a real swing from anyone, most-swung first. */
    fun clubs(swingsByPlayer: List<List<ComparedSwing>>): List<String> =
        swingsByPlayer.flatten()
            .filter { isRealSwing(it) }
            .groupingBy { it.club }
            .eachCount()
            .entries
            .sortedByDescending { it.value }
            .map { it.key }

    /**
     * The fairest place to start: the club the most players have swung, since a driver
     * and a wedge shouldn't be compared. Null if nobody shares one.
     */
    fun startingClub(swingsByPlayer: List<List<ComparedSwing>>): String? {
        val sharedBy = clubs(swingsByPlayer).associateWith { club ->
            swingsByPlayer.count { summaries(it, club).isNotEmpty() }
        }
        val mostPlayers = sharedBy.values.maxOrNull() ?: return null
        if (mostPlayers < 2) return null
        // clubs() is most-swung first, so ties go to the club with the most swings.
        return sharedBy.entries.first { it.value == mostPlayers }.key
    }

    /**
     * Who's compared with a club, from the players who have swings with it ([candidates],
     * in roster order). [previous] picks carry over where they can; if that leaves
     * nobody to compare against, the next candidates fill in.
     */
    fun directSelection(candidates: List<Int>, previous: List<Int>): List<Int> {
        val kept = previous.filter { it in candidates }.take(MAX_DIRECT_PLAYERS)
        if (kept.size >= 2) return kept
        return (kept + candidates.filterNot { it in kept }).take(MAX_DIRECT_PLAYERS)
    }

    /** Local midnight of the day [millis] falls on. */
    fun dayOf(millis: Long): Long = Calendar.getInstance().apply {
        timeInMillis = millis
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    /** A player's real swings with [club], split into days, most recent day first. */
    fun sessions(swings: List<ComparedSwing>, club: String): List<SwingSession> =
        swings.filter { it.club == club && isRealSwing(it) }
            .sortedByDescending { it.timestampMillis }
            .groupBy { dayOf(it.timestampMillis) }
            .map { (day, daySwings) -> SwingSession(day, daySwings) }

    /**
     * The player's average to measure [picked] against: every other real swing with
     * [club]. Leaving the picked swings out keeps them from pulling their own
     * benchmark toward themselves.
     */
    fun otherSwings(swings: List<ComparedSwing>, club: String, picked: List<ComparedSwing>): List<ComparedSwing> {
        val pickedTimes = picked.map { it.timestampMillis }.toSet()
        return swings.filter { it.club == club && isRealSwing(it) && it.timestampMillis !in pickedTimes }
    }

    /** The club of the player's latest real swing: most likely what they want to look at. */
    fun latestClub(swings: List<ComparedSwing>): String? =
        swings.filter { isRealSwing(it) }.maxByOrNull { it.timestampMillis }?.club

    /** [id] in or out of [selection]. A full selection stays put, as does the last one left. */
    fun toggled(selection: List<Int>, id: Int): List<Int> = when {
        id in selection -> if (selection.size > 1) selection - id else selection
        selection.size >= MAX_DIRECT_PLAYERS -> selection
        else -> selection + id
    }
}
