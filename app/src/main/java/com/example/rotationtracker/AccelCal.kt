package com.example.rotationtracker

import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * A sensor's 6-position accelerometer calibration, as the firmware reports it in /status
 * ("accel_cal":{"ok":bool,"offset":[x,y,z],"scale":[x,y,z]}) and in its /accelcal replies.
 *
 * The firmware applies it to every reading itself (corrected = (raw - offset) / scale),
 * so the app never corrects anything: it only runs the calibration, shows whether each
 * sensor has one, and notes it in each saved swing's CSV ([csvLine]).
 *
 * Axes are the sensor's raw ones (as /status and the CSV report them), m/s^2.
 */
data class AccelCal(
    /** A stored calibration is being applied. False: the readings are raw. */
    val ok: Boolean,
    val offset: List<Float>,
    val scale: List<Float>
) {
    /** A "# accelcal" comment line for the top of a swing's CSV; "none" when uncalibrated. */
    fun csvLine(): String =
        if (!ok) "$CSV_TAG,none\n"
        else String.format(
            Locale.US, "%s,%.4f,%.4f,%.4f,%.5f,%.5f,%.5f\n",
            CSV_TAG, offset[0], offset[1], offset[2], scale[0], scale[1], scale[2]
        )

    /** One of the six poses: [axis] (0 = X, 1 = Y, 2 = Z) straight up, or straight down when not [positive]. */
    enum class Pose(val axis: Int, val positive: Boolean) {
        X_UP(0, true), X_DOWN(0, false), Y_UP(1, true), Y_DOWN(1, false), Z_UP(2, true), Z_DOWN(2, false);

        /** The number /accelcal?pose= takes. */
        val number: Int get() = ordinal

        /** "+X", "-Y", ...: the face that points up. */
        val face: String get() = (if (positive) "+" else "−") + "XYZ"[axis]

        /** Where that face is on the sensor board, for the instructions. */
        val howTo: String
            get() = when (this) {
                X_UP -> "Stand the box on its end so the board's X arrow points straight up."
                X_DOWN -> "Turn it over so the X arrow points straight down."
                Y_UP -> "Stand the box on its side so the board's Y arrow points straight up."
                Y_DOWN -> "Turn it over so the Y arrow points straight down."
                Z_UP -> "Lay the box flat with the board's chips facing up."
                Z_DOWN -> "Turn it over so the chips face down."
            }
    }

    /** What /accelcal?pose=N said. [acc] is the average raw reading; [up] the face that was up ("" for none). */
    data class PoseResult(
        val ok: Boolean,
        val pose: Int?,
        val reason: String?,
        val acc: List<Float>?,
        val norm: Float?,
        val up: String,
        /** Which poses the sensor has so far, one '1' or '0' per pose. */
        val have: String
    )

    /** What /accelcal?solve=1 (or clear=1) said: the calibration now in use, or why there isn't one. */
    data class SolveResult(
        val ok: Boolean,
        val reason: String?,
        /** The new calibration when [ok]; on a refusal, the values that were out of range (ok = false). */
        val cal: AccelCal?,
        val axis: String?
    ) {
        /** The refused axis (0 = X, 1 = Y, 2 = Z) when its values were out of range: only its two poses need redoing. */
        val axisIndex: Int?
            get() = if (reason == "offset_out_of_range" || reason == "scale_out_of_range") {
                axis?.let { "xyz".indexOf(it) }?.takeIf { it >= 0 }
            } else null
    }

    companion object {
        const val CSV_TAG = "# accelcal"
        const val STANDARD_G = 9.80665f

        private const val NUMBER = "\\s*(-?\\d+(?:\\.\\d+)?)\\s*"
        private const val TRIPLE = "\\[$NUMBER,$NUMBER,$NUMBER\\]"
        private val NESTED = Regex(
            "\"accel_cal\"\\s*:\\s*\\{\\s*\"ok\"\\s*:\\s*(true|false)\\s*,\\s*\"offset\"\\s*:\\s*$TRIPLE\\s*,\\s*\"scale\"\\s*:\\s*$TRIPLE"
        )
        private val TOP_OK = Regex("^\\s*\\{\\s*\"ok\"\\s*:\\s*(true|false)")
        private val POSE = Regex("\"pose\"\\s*:\\s*(\\d+)")
        private val REASON = Regex("\"reason\"\\s*:\\s*\"(\\w+)\"")
        private val ACC = Regex("\"acc\"\\s*:\\s*$TRIPLE")
        private val NORM = Regex("\"norm\"\\s*:$NUMBER")
        private val UP = Regex("\"up\"\\s*:\\s*\"([+\\-XYZ]*)\"")
        private val HAVE = Regex("\"have\"\\s*:\\s*\"([01]{6})\"")
        private val AXIS = Regex("\"axis\"\\s*:\\s*\"([xyz])\"")
        private val OFFSET = Regex("\"offset\"\\s*:\\s*$TRIPLE")
        private val SCALE = Regex("\"scale\"\\s*:\\s*$TRIPLE")

        private fun MatchResult.floats(from: Int) = groupValues.subList(from, from + 3).map { it.toFloat() }

        /** The "accel_cal" object in a /status (or /accelcal) reply; null on firmware without it. */
        fun parse(json: String): AccelCal? {
            val m = NESTED.find(json) ?: return null
            return AccelCal(m.groupValues[1] == "true", m.floats(2), m.floats(5))
        }

        fun parsePose(json: String): PoseResult? {
            val ok = TOP_OK.find(json)?.groupValues?.get(1) ?: return null
            return PoseResult(
                ok = ok == "true",
                pose = POSE.find(json)?.groupValues?.get(1)?.toIntOrNull(),
                reason = REASON.find(json)?.groupValues?.get(1),
                acc = ACC.find(json)?.floats(1),
                norm = NORM.find(json)?.groupValues?.get(1)?.toFloatOrNull(),
                up = UP.find(json)?.groupValues?.get(1).orEmpty(),
                have = HAVE.find(json)?.groupValues?.get(1) ?: "000000"
            )
        }

        fun parseSolve(json: String): SolveResult? {
            val ok = TOP_OK.find(json)?.groupValues?.get(1) ?: return null
            val cal = parse(json) ?: run {
                // A refusal carries the out-of-range values at the top level.
                val offset = OFFSET.find(json)?.floats(1)
                val scale = SCALE.find(json)?.floats(1)
                if (offset != null && scale != null) AccelCal(false, offset, scale) else null
            }
            return SolveResult(ok == "true", REASON.find(json)?.groupValues?.get(1), cal, AXIS.find(json)?.groupValues?.get(1))
        }

        /** The calibration noted in a swing's CSV: null if none was noted, ok = false for "none". */
        fun fromCsv(csv: String): AccelCal? {
            val line = csv.lineSequence().take(8).firstOrNull { it.startsWith(CSV_TAG) } ?: return null
            val parts = line.split(',').drop(1).map { it.trim() }
            if (parts.firstOrNull() == "none") return AccelCal(false, listOf(0f, 0f, 0f), listOf(1f, 1f, 1f))
            val values = parts.map { it.toFloatOrNull() ?: return null }
            if (values.size != 6) return null
            return AccelCal(true, values.subList(0, 3), values.subList(3, 6))
        }

        /** The face straight up in a resting reading ("+X", ...), or null if none carries 0.9 g (tilted, or moving). */
        fun upFace(gravity: List<Float>): String? {
            if (gravity.size != 3) return null
            val axis = (0..2).maxByOrNull { abs(gravity[it]) } ?: return null
            if (abs(gravity[axis]) < 0.9f * STANDARD_G) return null
            return (if (gravity[axis] >= 0) "+" else "−") + "XYZ"[axis]
        }

        /**
         * The most a pose may be tilted. The firmware alone lets ~25° through, but the solve
         * needs better: a pose tilted by t reads only cos(t) of 1 g on its axis.
         */
        const val MAX_TILT_DEG = 10f

        /** How far [pose]'s face is from straight up in a resting reading, in degrees. */
        fun tiltDeg(pose: Pose, acc: List<Float>): Float {
            val along = if (pose.positive) acc[pose.axis] else -acc[pose.axis]
            val across = (0..2).filter { it != pose.axis }.map { acc[it] }
            return Math.toDegrees(atan2(hypot(across[0], across[1]), along).toDouble()).toFloat()
        }

        /** The firmware's "+X" / "-Y" spelt the way the app shows it. */
        fun faceLabel(firmwareFace: String): String = firmwareFace.replace('-', '−')

        /** Why a pose was turned down, in words. */
        fun rejection(pose: Pose, result: PoseResult): String = when (result.reason) {
            "not_still" -> "It wasn't still for a full second. Leave the box alone on a steady table, then tap Measure."
            "bad_magnitude" -> String.format(
                Locale.US,
                "It read %.2f m/s², not about 9.8. The box has to rest on the table, not in your hand.",
                result.norm ?: 0f
            )
            "wrong_side" -> when (val up = faceLabel(result.up)) {
                "" -> "No side is straight up. Set the box flat on one face, ${pose.face} up."
                pose.face -> "${pose.face} is up but tilted. Set the box flat so ${pose.face} points straight up."
                else -> "$up is up. Turn the box so ${pose.face} is up."
            }
            "bad_pose", "bad_request" -> "The sensor didn't understand the request. Reflash it with this app's firmware."
            else -> "The sensor turned it down (${result.reason ?: "no reason given"})."
        }

        /** Why the solve was turned down, in words. */
        fun solveRejection(result: SolveResult): String {
            val axis = result.axis?.uppercase(Locale.US).orEmpty()
            val index = result.axisIndex
            val got = if (index == null || result.cal == null) "" else String.format(
                Locale.US, " (offset %+.2f m/s², scale %.3f)", result.cal.offset[index], result.cal.scale[index]
            )
            return when (result.reason) {
                "missing_poses" -> "The sensor lost some of the poses (did it restart?). Start over."
                "offset_out_of_range" -> "The $axis offset came out over 1 m/s², more than a real sensor's error$got. " +
                    "Measure +$axis and −$axis again, set as square as you can."
                "scale_out_of_range" -> "The $axis scale came out more than 5% off, more than a real sensor's error$got. " +
                    "Measure +$axis and −$axis again, set as square as you can."
                "save_failed" -> "The sensor couldn't save the calibration to its memory. Try again; if it keeps " +
                    "failing, reflash it."
                else -> "The sensor turned it down (${result.reason ?: "no reason given"})."
            }
        }
    }
}
