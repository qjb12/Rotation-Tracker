package com.example.rotationtracker

import kotlin.math.abs

/**
 * How repeatable a player's recent swings with one club are: every swing's reading of each
 * club number the sensor measures well, and how far they spread. While the sensor stays put,
 * how it's strapped on shifts every swing about alike, so differences between swings are
 * surer than the numbers themselves.
 */
class ClubConsistency private constructor(
    /** When each swing was hit, newest first. Every row's readings line up with these. */
    val times: List<Long>,
    /** One per [Stat], in its order. */
    val rows: List<Row>
) {

    val swings: Int get() = times.size

    /**
     * The number that varies most, each against what the sensor can resolve (they're in
     * different units). Null when none varies by more than that.
     */
    val variesMost: Stat? =
        rows.filter { (it.spreadRatio ?: 0f) > 1f }.maxByOrNull { it.spreadRatio!! }?.stat

    fun row(stat: Stat): Row = rows.first { it.stat == stat }

    enum class Stat(val label: String) {
        TEMPO("Tempo"),
        AT_TOP("At the top"),
        PLANE_SHIFT("Plane shift"),
        SHAFT_SPEED("Peak shaft speed");

        /** A reading in words, the same ones the swing's own tiles use. */
        fun words(value: Float): String = when (this) {
            TEMPO -> String.format("%.1f:1", value)
            AT_TOP -> when {
                abs(value) < PARALLEL_DEG -> "Parallel"
                value > 0f -> String.format("%.0f° short", value)
                else -> String.format("%.0f° past", -value)
            }
            PLANE_SHIFT -> when {
                abs(value) < ON_PLANE_DEG -> "On plane"
                value > 0f -> String.format("%.0f° steeper", value)
                else -> String.format("%.0f° flatter", -value)
            }
            SHAFT_SPEED -> String.format("%,.0f°/s", value)
        }
    }

    enum class Steadiness(val words: String) {
        STEADY("Steady"), SOME("Varies a little"), LOTS("Varies a lot")
    }

    /** One number over the swings; [readings] has a null where a swing didn't give one. */
    class Row internal constructor(val stat: Stat, val readings: List<Float?>) {

        /** Null, like everything resting on it, with fewer than [MIN_SWINGS] readings. */
        val average: Float?
        /** Standard deviation, in the readings' units. */
        val spread: Float?
        /** The smallest difference the sensor can tell, in the readings' units. */
        private val resolution: Float?

        init {
            val known = readings.filterNotNull().takeIf { it.size >= MIN_SWINGS }
            average = known?.average()?.toFloat()
            spread = known?.let { standardDeviation(it) }
            resolution = when (stat) {
                Stat.TEMPO -> TEMPO_RESOLUTION
                Stat.AT_TOP, Stat.PLANE_SHIFT -> ANGLE_RESOLUTION_DEG
                Stat.SHAFT_SPEED -> average?.takeIf { it > 0f }?.times(SPEED_RESOLUTION)
            }
        }

        /** The spread against what the sensor can tell: up to 1, it may be nothing but the sensor. */
        val spreadRatio: Float? = if (spread != null && resolution != null) spread / resolution else null

        val steadiness: Steadiness? = spreadRatio?.let {
            when {
                it <= 1f -> Steadiness.STEADY
                it <= LOTS_RATIO -> Steadiness.SOME
                else -> Steadiness.LOTS
            }
        }

        /** "±0.2", "±3°", or for speed a share of the average. */
        val spreadWords: String? = if (spread == null || average == null) null else when (stat) {
            Stat.TEMPO -> String.format("±%.1f", spread)
            Stat.AT_TOP, Stat.PLANE_SHIFT -> String.format("±%.0f°", spread)
            Stat.SHAFT_SPEED -> if (average > 0f) String.format("±%.0f%%", spread / average * 100f) else null
        }

        /**
         * How far swing [i] was from the average, in steps of what the sensor can tell, so rows
         * in different units compare. + = a slower backswing for the downswing, further past
         * parallel, steeper coming down, or faster.
         */
        fun offAverage(i: Int): Float? {
            val off = (readings[i] ?: return null) - (average ?: return null)
            return off / (resolution ?: return null) * if (stat == Stat.AT_TOP) -1f else 1f
        }
    }

    companion object {
        /** The most recent swings looked at. */
        const val MAX_SWINGS = 10
        /** Fewer than this says nothing about repeatability. */
        const val MIN_SWINGS = 3

        /** Within this of level at the top counts as parallel, and of the backswing's plane as on it. */
        const val PARALLEL_DEG = 3f
        const val ON_PLANE_DEG = 2f

        // How far each number moved in simulated swings with the twirl 2 deg off (ClubSwingAnalysisTest).
        private const val TEMPO_RESOLUTION = 0.15f
        private const val ANGLE_RESOLUTION_DEG = 3f
        private const val SPEED_RESOLUTION = 0.03f

        /** Spread past this many times what the sensor can tell is a lot. A starting point, not a standard. */
        private const val LOTS_RATIO = 2f

        /** From one club's swings and when they were hit, [newestFirst]; null with too few real ones. */
        fun of(newestFirst: List<Pair<Long, ClubSwingAnalysis.Summary>>): ClubConsistency? {
            val recent = newestFirst.filter { (_, s) -> s.counts }.take(MAX_SWINGS)
            if (recent.size < MIN_SWINGS) return null
            val topFromHands = recent.first().second.topFromHands
            fun row(stat: Stat, pick: (ClubSwingAnalysis.Summary) -> Float?) = Row(stat, recent.map { (_, s) -> pick(s) })
            return ClubConsistency(
                recent.map { (at, _) -> at },
                listOf(
                    row(Stat.TEMPO) { it.tempoRatio },
                    // Where the hands couldn't be tracked the top is a different moment: don't mix the two.
                    row(Stat.AT_TOP) { s -> s.shaftAtTopDeg.takeIf { s.topFromHands == topFromHands } },
                    row(Stat.PLANE_SHIFT) { it.planeShiftDeg },
                    row(Stat.SHAFT_SPEED) { it.peakShaftSpeedDps }
                )
            )
        }
    }
}
