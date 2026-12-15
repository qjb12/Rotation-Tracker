package com.example.rotationtracker

/**
 * One swing's traces on a common clock, so swings can be averaged and overlaid: time 0
 * is the top of the backswing, with a point every [STEP_MS]. Lining up on the top
 * rather than the start of the recording matters because golfers set off at different
 * moments after the buzz. A point the recording didn't reach is NaN.
 *
 * Traces are keyed by name, so the hip and club sensors each carry their own; a trace
 * a swing couldn't measure (bend without gravity, say) is simply absent.
 */
class SwingCurve(val traces: Map<String, FloatArray>) {

    /** The hip sensor's four traces. */
    constructor(
        turnDeg: FloatArray,
        hipSpeedDegPerSec: FloatArray,
        bendDeg: FloatArray?,
        leadHipDeg: FloatArray?
    ) : this(
        buildMap {
            put(TURN, turnDeg)
            put(HIP_SPEED, hipSpeedDegPerSec)
            bendDeg?.let { put(BEND, it) }
            leadHipDeg?.let { put(LEAD_HIP, it) }
        }
    )

    fun trace(key: String): FloatArray? = traces[key]

    val turnDeg: FloatArray get() = traces.getValue(TURN)
    val hipSpeedDegPerSec: FloatArray get() = traces.getValue(HIP_SPEED)
    val bendDeg: FloatArray? get() = traces[BEND]
    val leadHipDeg: FloatArray? get() = traces[LEAD_HIP]

    companion object {
        const val START_MS = -1200
        const val END_MS = 1000
        const val STEP_MS = 10
        const val POINTS = (END_MS - START_MS) / STEP_MS + 1

        // Hip sensor
        const val TURN = "turn"
        const val HIP_SPEED = "hip_speed"
        const val BEND = "bend"
        const val LEAD_HIP = "lead_hip"
        // Club sensor
        const val ARC = "arc"
        const val SHAFT_SPEED = "shaft_speed"
        const val FACE_ROTATION = "face_rotation"

        /** Null when there's no top to line up on (no clear swing in the recording). */
        fun of(analysis: SwingAnalysis): SwingCurve? {
            val phases = analysis.phases ?: return null
            val times = analysis.timesMs
            val topMs = times[phases.top]
            return SwingCurve(
                resample(times, analysis.turnDeg, topMs),
                resample(times, analysis.hipSpeedDegPerSec, topMs),
                analysis.forwardBendDeg?.let { resample(times, it, topMs) },
                analysis.leadHipUpDeg?.let { resample(times, it, topMs) }
            )
        }

        /** The club sensor's traces, lined up on its top the same way. */
        fun of(analysis: ClubSwingAnalysis): SwingCurve? {
            val phases = analysis.phases ?: return null
            val times = analysis.timesMs
            val topMs = times[phases.top]
            return SwingCurve(
                mapOf(
                    ARC to resample(times, analysis.arcDeg, topMs),
                    SHAFT_SPEED to resample(times, analysis.shaftSpeedDps, topMs),
                    FACE_ROTATION to resample(times, analysis.faceRotationDeg, topMs)
                )
            )
        }

        private fun resample(times: LongArray, values: FloatArray, topMs: Long): FloatArray {
            val out = FloatArray(POINTS) { Float.NaN }
            if (times.size < 2) return out
            var j = 0
            for (i in 0 until POINTS) {
                val t = topMs + START_MS + i * STEP_MS
                if (t < times.first() || t > times.last()) continue
                while (j < times.size - 2 && times[j + 1] < t) j++
                val span = (times[j + 1] - times[j]).toFloat()
                val u = if (span > 0f) ((t - times[j]) / span).coerceIn(0f, 1f) else 0f
                out[i] = values[j] + (values[j + 1] - values[j]) * u
            }
            return out
        }

        /** Point-by-point average of every trace any of [curves] has; null if there are no curves. */
        fun average(curves: List<SwingCurve>): SwingCurve? {
            if (curves.isEmpty()) return null
            val keys = curves.flatMap { it.traces.keys }.toSet()
            return SwingCurve(keys.associateWith { key -> averageOf(curves.mapNotNull { it.traces[key] }) })
        }

        /**
         * Only where at least half the swings have a value: out at the ends, where few
         * recordings reach, one swing dropping out would otherwise put a step in the line.
         */
        private fun averageOf(series: List<FloatArray>): FloatArray = FloatArray(POINTS) { i ->
            var sum = 0f
            var count = 0
            for (values in series) {
                if (!values[i].isNaN()) {
                    sum += values[i]
                    count++
                }
            }
            if (count * 2 >= series.size) sum / count else Float.NaN
        }
    }
}

/** A trace the Compare tab overlays, for either sensor. */
interface OverlayStat {
    val title: String
    val note: String
    val unit: String
    val axisUnit: String
    fun pick(curve: SwingCurve): FloatArray?
}

/** The hip sensor's traces overlaid on the Compare tab. */
enum class OverlayMetric(
    override val title: String,
    override val note: String,
    override val unit: String,
    override val axisUnit: String,
    private val key: String
) : OverlayStat {
    TURN("Hip turn", "Above 0 is the backswing, below 0 is open toward the target", "°", "°", SwingCurve.TURN),
    SPEED("Hip speed", "How fast the hips rotate, in °/s", "°/s", "", SwingCurve.HIP_SPEED),
    BEND("Forward bend", "Tilt toward the ball · dropping means standing up", "°", "°", SwingCurve.BEND),
    LEAD_HIP("Lead hip height", "Above 0 the lead hip is higher, below 0 lower", "°", "°", SwingCurve.LEAD_HIP);

    override fun pick(curve: SwingCurve) = curve.trace(key)
}

/** The club sensor's traces overlaid on the Compare tab. */
enum class ClubOverlayMetric(
    override val title: String,
    override val note: String,
    override val unit: String,
    override val axisUnit: String,
    private val key: String
) : OverlayStat {
    ARC(
        "Swing arc", "Clubhead around the hands, face-on · about 270° at a parallel top, 0 at the ball",
        "°", "°", SwingCurve.ARC
    ),
    SHAFT_SPEED("Shaft speed", "How fast the shaft swings, in °/s", "°/s", "", SwingCurve.SHAFT_SPEED),
    FACE_ROTATION(
        "Face rotation", "Roll about the shaft since address · above 0 open, below 0 closed",
        "°", "°", SwingCurve.FACE_ROTATION
    );

    override fun pick(curve: SwingCurve) = curve.trace(key)
}
