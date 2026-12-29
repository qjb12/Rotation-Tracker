package com.example.rotationtracker

import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Where a recording sits on the sensors' shared clock, from the headers each swing
 * download carries (X-Sync-Start-Us, X-Synced, X-Capture, X-Trigger). The app writes
 * it into the swing's CSV as a "# sync" line so a pair can be lined up again later.
 *
 * The hip unit's clock *is* the shared clock; the club unit converts to it.
 */
data class SyncStamp(
    /** Shared-clock time of the CSV's first row, in microseconds. */
    val startUs: Long,
    /** False: the club unit had no recent clock from the hip, so [startUs] is its own clock. */
    val synced: Boolean,
    /** The hip START this recording belongs to ("session-seq"); empty if none. */
    val captureId: String = "",
    /** The club started because the hip told it to (not on its own trigger). */
    val byHip: Boolean = false
) {
    fun csvLine(): String =
        String.format(Locale.US, "%s,%d,%d,%s,%s\n", CSV_TAG, startUs, if (synced) 1 else 0, captureId, if (byHip) "hip" else "self")

    companion object {
        const val CSV_TAG = "# sync"

        /** The stamp saved in a swing's CSV, or null for swings recorded without one. */
        fun fromCsv(csv: String): SyncStamp? {
            val line = csv.lineSequence().take(6).firstOrNull { it.startsWith(CSV_TAG) } ?: return null
            val parts = line.split(',')
            val startUs = parts.getOrNull(1)?.trim()?.toLongOrNull() ?: return null
            return SyncStamp(
                startUs = startUs,
                synced = parts.getOrNull(2)?.trim() == "1",
                captureId = parts.getOrNull(3)?.trim().orEmpty(),
                byHip = parts.getOrNull(4)?.trim() == "hip"
            )
        }

        /** From a swing download's headers ([header] looks one up by name); null on firmware without sync. */
        fun fromHeaders(header: (String) -> String?): SyncStamp? {
            val startUs = header("X-Sync-Start-Us")?.trim()?.toLongOrNull() ?: return null
            return SyncStamp(
                startUs = startUs,
                synced = header("X-Synced")?.trim() == "1",
                captureId = header("X-Capture")?.trim().orEmpty(),
                byHip = header("X-Trigger")?.trim() == "hip"
            )
        }
    }
}

/**
 * One swing seen by both sensors: lining the two recordings up, and what only the
 * pair can tell -- how the hips and the club move against each other.
 */
object SwingPair {

    /** Two synced recordings that started this close together are the same swing. */
    const val MATCH_WINDOW_MS = 100L

    /**
     * How the club recording sits against the hip one: hip time = club time + [offsetMs].
     * [exact] is false when the club wasn't synced and the offset is only "about the same
     * moment" (it started on the hip's radio message, within a few ms).
     */
    data class Alignment(val offsetMs: Long, val exact: Boolean)

    /** The hip and club recordings are of the same swing. */
    fun belongTogether(hip: SyncStamp?, club: SyncStamp?): Boolean {
        if (hip == null || club == null) return false
        if (hip.captureId.isNotEmpty() && club.captureId.isNotEmpty()) return hip.captureId == club.captureId
        return hip.synced && club.synced && abs(club.startUs - hip.startUs) <= MATCH_WINDOW_MS * 1000
    }

    fun align(hip: SyncStamp?, club: SyncStamp?): Alignment? {
        if (hip == null || club == null) return null
        if (hip.synced && club.synced) return Alignment(((club.startUs - hip.startUs) / 1000.0).roundToLong(), exact = true)
        // Not synced, but the club started on this hip START: same moment, give or take a few ms.
        if (club.byHip && hip.captureId.isNotEmpty() && hip.captureId == club.captureId) return Alignment(0L, exact = false)
        return null
    }

    /**
     * The kinematic sequence, with each number null when the moments it needs weren't found.
     * Positive leads mean the hips got there first, which is what a good downswing does.
     */
    data class Sequence(
        /** How long before the club turned around the hips were at their top (and turning back). */
        val transitionLeadMs: Long?,
        /** How long before the club's speed peaked the hips' speed peaked. */
        val speedPeakLeadMs: Long?,
        /** How far the hips had turned past address, toward the target, at impact (- = still closed). */
        val hipsOpenAtImpactDeg: Float?,
        /** How fast the hips were still turning at impact. */
        val hipSpeedAtImpactDps: Float?
    )

    fun sequence(hip: SwingAnalysis, club: ClubSwingAnalysis, offsetMs: Long): Sequence = sequence(
        hipTimesMs = hip.timesMs,
        hipTurnDeg = hip.turnDeg,
        hipSpeedDps = hip.hipSpeedDegPerSec,
        hipTop = hip.phases?.top,
        hipPeakSpeed = hip.phases?.peakSpeed,
        clubTimesMs = club.timesMs,
        clubTop = club.phases?.turnaround,
        clubPeakSpeed = club.phases?.peakSpeed,
        clubImpact = club.phases?.impact,
        offsetMs = offsetMs
    )

    /** [hipTurnDeg] is + going back (as [SwingAnalysis.turnDeg]); indices are into each sensor's own arrays. */
    fun sequence(
        hipTimesMs: LongArray,
        hipTurnDeg: FloatArray,
        hipSpeedDps: FloatArray,
        hipTop: Int?,
        hipPeakSpeed: Int?,
        clubTimesMs: LongArray,
        clubTop: Int?,
        clubPeakSpeed: Int?,
        clubImpact: Int?,
        offsetMs: Long
    ): Sequence {
        /** A club sample's time, on the hip recording's clock. */
        fun onHipClock(clubIndex: Int?): Long? = clubIndex?.let { clubTimesMs.getOrNull(it) }?.plus(offsetMs)

        val transition = onHipClock(clubTop)?.let { clubTopT -> hipTop?.let { hipTimesMs.getOrNull(it) }?.let { clubTopT - it } }
        val speedPeak = onHipClock(clubPeakSpeed)?.let { clubPeakT -> hipPeakSpeed?.let { hipTimesMs.getOrNull(it) }?.let { clubPeakT - it } }
        val atImpact = onHipClock(clubImpact)?.let { hipIndexAt(hipTimesMs, it) }
        return Sequence(
            transitionLeadMs = transition,
            speedPeakLeadMs = speedPeak,
            hipsOpenAtImpactDeg = atImpact?.let { hipTurnDeg.getOrNull(it) }?.let { -it },
            hipSpeedAtImpactDps = atImpact?.let { hipSpeedDps.getOrNull(it) }
        )
    }

    // --- The takeaway ---

    /** "Shaft level": the clubhead 90 deg round from address, halfway back (P2). */
    const val SHAFT_LEVEL_ARC_DEG = 90

    /** Start leads inside this count as moving together. */
    const val TOGETHER_MS = 50L

    /**
     * Hip turn by the time the shaft is level. Starting points, to be tuned against real
     * golfers: below the first the club has swung back on the arms alone; between them the
     * hips have barely joined in; above the last they're turning well ahead of the club.
     */
    const val HIPS_ARMS_ONLY_DEG = 4f
    const val HIPS_LITTLE_DEG = 8f
    const val HIPS_EARLY_DEG = 25f

    /**
     * Where the leading edge points at shaft level, seen down the line, in degrees from
     * vertical (0 = toe straight up, + = tipped toward the ground, - = past toe-up). Starting
     * points: past [EDGE_ROLLED_OPEN_DEG] the face has been rolled open; [EDGE_SQUARE_MIN_DEG]
     * to [EDGE_SHUT_DEG] is around a golfer's spine angle (square); beyond that it's shut.
     */
    const val EDGE_ROLLED_OPEN_DEG = -10f
    const val EDGE_SQUARE_MIN_DEG = 25f
    const val EDGE_SHUT_DEG = 55f

    /**
     * The takeaway, address to shaft level, seen by both sensors.
     *
     * [curve] follows it degree by degree of club arc (0..90): how far the hips had turned
     * and how far the face had rolled open by the time the club got that far round. A
     * one-piece takeaway turns the hips from the first degree; an arms-only one leaves the
     * hip line flat. Plotting against the club's progress, not time, makes swings of any
     * tempo comparable.
     *
     * The leading edge comes straight from the club's orientation at shaft level when the
     * club analysis has it (see [ClubSwingAnalysis.leadingEdgeDeg]). Failing that: the
     * face's roll about the shaft is measured from address, where the
     * face sits square. A club swung back purely on the shaft's plane doesn't roll at all,
     * and arrives at shaft level with its leading edge square to that plane -- tipped from
     * vertical by the shaft's angle at address. Rolling it open turns the edge up toward
     * toe-up and past. So edge-from-vertical = address shaft angle - roll.
     */
    data class Takeaway(
        /** How long before the club the hips started back (- = the club started first). */
        val startLeadMs: Long?,
        /** Club takeaway to shaft level. */
        val toShaftLevelMs: Long?,
        val hipTurnAtShaftLevelDeg: Float?,
        val faceRollAtShaftLevelDeg: Float?,
        val leadingEdgeFromVerticalDeg: Float?,
        /** Index = degrees of club arc; NaN where it isn't known. */
        val hipTurnByArc: FloatArray,
        val faceRollByArc: FloatArray
    ) {
        val hasCurve: Boolean get() = faceRollByArc.any { !it.isNaN() }

        /**
         * The face roll at shaft level that would put the leading edge in the square range:
         * past shaft level each extra degree of roll about the (level) shaft turns the edge
         * by a degree. Null without both numbers.
         */
        val squareRollRange: ClosedFloatingPointRange<Float>?
            get() {
                val roll = faceRollAtShaftLevelDeg ?: return null
                val edge = leadingEdgeFromVerticalDeg ?: return null
                return (roll + edge - EDGE_SHUT_DEG)..(roll + edge - EDGE_SQUARE_MIN_DEG)
            }
    }

    fun takeaway(hip: SwingAnalysis, club: ClubSwingAnalysis, offsetMs: Long): Takeaway? {
        val clubPhases = club.phases ?: return null
        return takeaway(
            hipTimesMs = hip.timesMs,
            hipTurnDeg = hip.turnDeg,
            hipTakeaway = hip.phases?.takeaway,
            clubTimesMs = club.timesMs,
            clubArcDeg = club.arcDeg,
            clubFaceRollDeg = club.faceRotationDeg,
            clubTakeaway = clubPhases.takeaway,
            clubTop = clubPhases.turnaround,
            addressShaftAngleDeg = club.summary.addressShaftAngleDeg,
            offsetMs = offsetMs,
            clubLeadingEdgeDeg = club.leadingEdgeDeg
        )
    }

    fun takeaway(
        hipTimesMs: LongArray,
        hipTurnDeg: FloatArray,
        hipTakeaway: Int?,
        clubTimesMs: LongArray,
        clubArcDeg: FloatArray,
        clubFaceRollDeg: FloatArray,
        clubTakeaway: Int,
        clubTop: Int,
        addressShaftAngleDeg: Float?,
        offsetMs: Long,
        /**
         * The club's leading edge from vertical per sample ([ClubSwingAnalysis.leadingEdgeDeg]),
         * read straight from its orientation; without it the edge is worked out from the
         * roll as if the club had swung back on its plane.
         */
        clubLeadingEdgeDeg: FloatArray? = null
    ): Takeaway {
        val top = clubTop.coerceAtMost(clubArcDeg.size - 1)
        // The last time the club got to each degree on its way to the top: waggles and
        // wobbles at address come before it, so they don't count.
        fun reached(deg: Int): Int? {
            if (top < 0 || clubArcDeg[top] < deg) return null
            var i = top
            while (i > 0 && clubArcDeg[i - 1] >= deg) i--
            return i
        }
        fun hipTurnAt(clubIndex: Int): Float? =
            hipIndexAt(hipTimesMs, clubTimesMs[clubIndex] + offsetMs)?.let { hipTurnDeg.getOrNull(it) }

        val hipTurnByArc = FloatArray(SHAFT_LEVEL_ARC_DEG + 1) { Float.NaN }
        val faceRollByArc = FloatArray(SHAFT_LEVEL_ARC_DEG + 1) { Float.NaN }
        for (deg in 0..SHAFT_LEVEL_ARC_DEG) {
            val i = (if (deg == 0) clubTakeaway else reached(deg)) ?: break
            faceRollByArc[deg] = clubFaceRollDeg[i]
            hipTurnAt(i)?.let { hipTurnByArc[deg] = it }
        }

        val level = reached(SHAFT_LEVEL_ARC_DEG)
        val roll = level?.let { clubFaceRollDeg[it] }
        val measuredEdge = level?.let { clubLeadingEdgeDeg?.getOrNull(it) }?.takeIf { it.isFinite() }
        val clubStartOnHipClock = clubTimesMs.getOrNull(clubTakeaway)?.plus(offsetMs)
        return Takeaway(
            startLeadMs = hipTakeaway?.let { hipTimesMs.getOrNull(it) }?.let { hipStart -> clubStartOnHipClock?.minus(hipStart) },
            toShaftLevelMs = level?.let { clubTimesMs[it] - clubTimesMs[clubTakeaway] },
            hipTurnAtShaftLevelDeg = level?.let { hipTurnAt(it) },
            faceRollAtShaftLevelDeg = roll,
            leadingEdgeFromVerticalDeg = measuredEdge
                ?: if (roll != null && addressShaftAngleDeg != null) addressShaftAngleDeg - roll else null,
            hipTurnByArc = hipTurnByArc,
            faceRollByArc = faceRollByArc
        )
    }

    /**
     * The backswing as shaft lift against hip turn: one point per club sample from just
     * before whichever started back first to the club's top. [clubTimesMs] is on the club's
     * clock; the lift counts from the first point.
     */
    class LiftVsTurn(
        val clubTimesMs: LongArray,
        val hipTurnDeg: FloatArray,
        val shaftLiftDeg: FloatArray,
        /** Point where the shaft got to level (90 deg of arc) for the last time before the top; null if it didn't. */
        val shaftLevel: Int?
    ) {
        val top: Int get() = clubTimesMs.size - 1

        /** Degrees of shaft lift per degree of hip turn by the top; null when the hips barely turned. */
        val liftPerHipDegreeAtTop: Float?
            get() = hipTurnDeg[top].takeIf { it >= MIN_TURN_FOR_RATIO_DEG }?.let { shaftLiftDeg[top] / it }

        /** The point at or just before [clubTimeMs], or null outside the backswing. */
        fun pointAt(clubTimeMs: Long): Int? {
            if (clubTimesMs.isEmpty() || clubTimeMs < clubTimesMs.first() || clubTimeMs > clubTimesMs.last()) return null
            var lo = 0
            var hi = clubTimesMs.size - 1
            while (lo < hi) {
                val mid = (lo + hi + 1) / 2
                if (clubTimesMs[mid] <= clubTimeMs) lo = mid else hi = mid - 1
            }
            return lo
        }
    }

    /** Hip turn this small makes a lift-to-turn ratio meaningless. */
    const val MIN_TURN_FOR_RATIO_DEG = 5f
    private const val LIFT_LEAD_IN_MS = 30L

    fun liftVsTurn(hip: SwingAnalysis, club: ClubSwingAnalysis, offsetMs: Long): LiftVsTurn? {
        val p = club.phases ?: return null
        if (club.quality.frameIssue != null) return null
        val times = club.timesMs
        // Start a touch before whichever moved first, so both lines begin at rest.
        val hipStartOnClubClock = hip.phases?.takeaway?.let { hip.timesMs.getOrNull(it) }?.minus(offsetMs)
        val firstMoveMs = minOf(times[p.takeaway], hipStartOnClubClock ?: Long.MAX_VALUE) - LIFT_LEAD_IN_MS
        var start = p.takeaway
        while (start > 0 && times[start - 1] >= firstMoveMs) start--
        val count = p.top - start + 1
        if (count < 2) return null

        val turn = FloatArray(count)
        for (k in 0 until count) {
            val h = hipIndexAt(hip.timesMs, times[start + k] + offsetMs) ?: return null
            turn[k] = hip.turnDeg[h]
        }
        val lift = FloatArray(count) { club.shaftLiftDeg[start + it] - club.shaftLiftDeg[start] }
        var level: Int? = null
        if (club.arcDeg[p.top] >= SHAFT_LEVEL_ARC_DEG) {
            var i = p.top
            while (i > start && club.arcDeg[i - 1] >= SHAFT_LEVEL_ARC_DEG) i--
            level = i - start
        }
        return LiftVsTurn(times.copyOfRange(start, p.top + 1), turn, lift, level)
    }

    /** The hip sample nearest [tMs], or null if the hip recording doesn't cover that moment. */
    fun hipIndexAt(timesMs: LongArray, tMs: Long): Int? {
        if (timesMs.isEmpty() || tMs < timesMs.first() - EDGE_SLACK_MS || tMs > timesMs.last() + EDGE_SLACK_MS) return null
        var lo = 0
        var hi = timesMs.size - 1
        while (lo < hi) {
            val mid = (lo + hi) / 2
            if (timesMs[mid] < tMs) lo = mid + 1 else hi = mid
        }
        // lo: first sample at or after tMs; the one before may be nearer.
        return if (lo > 0 && tMs - timesMs[lo - 1] < timesMs[lo] - tMs) lo - 1 else lo
    }

    private const val EDGE_SLACK_MS = 5L
}
