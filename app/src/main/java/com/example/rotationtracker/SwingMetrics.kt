package com.example.rotationtracker

/**
 * Swaps the sensor's X and Y axes (both accel and gyro) to correct for how the IMU
 * is physically mounted relative to the hip-belt model's own axes. Z is negated
 * along with the swap -- exchanging two axes of a right-handed frame flips its
 * handedness unless a third axis is also negated, and the rotation math (cross
 * products, Rodrigues' formula) assumes a right-handed frame, so skipping that
 * would make turn (yaw) rotate the wrong direction. Shared by MainActivity's live
 * capture path and SwingMetrics' history-derived stats so both apply the same fix.
 */
fun swapXAndYAxes(samples: List<ImuSample>): List<ImuSample> = samples.map { s ->
    s.copy(ax = s.ay, ay = s.ax, az = -s.az, gx = s.gy, gy = s.gx, gz = -s.gz)
}

/**
 * Derived per-swing stats for history/progression views. Computing peak turn means
 * re-parsing and re-estimating a whole trace, so results are cached by file path --
 * history files are never edited in place, only written once or deleted, so there's
 * no invalidation to worry about.
 */
object SwingMetrics {
    private val peakTurnCache = mutableMapOf<String, Float>()

    /** The deepest point of the backswing -- the highest turn angle reached during the swing. */
    fun peakTurnDeg(entry: SwingHistoryEntry): Float {
        return peakTurnCache.getOrPut(entry.file.path) {
            val samples = swapXAndYAxes(ImuCsvParser.parse(entry.file.readText()))
            if (samples.isEmpty()) return@getOrPut 0f
            val matrices = OrientationEstimator.estimate(samples)
            matrices.maxOf { OrientationEstimator.eulerAnglesDeg(it)[1] }
        }
    }
}
