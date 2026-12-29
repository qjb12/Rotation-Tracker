package com.example.rotationtracker

import android.content.Context
import java.util.Locale

/**
 * Where on the club the sensor is strapped. The club path needs it to get from the sensor's
 * movement to the hands' and the clubhead's. Measured once by the golfer, from the end of the
 * grip (which places the clubhead exactly, wherever the hands are; the hands are taken to be
 * [ClubTrack.GRIP_TO_HANDS_M] down it); it applies to every swing, since the sensor goes back
 * in the same place. Kept here as its distance below the hands.
 */
object SensorPlacement {
    const val M_PER_IN = 0.0254f
    /** From the end of the grip: clamped over the grip's lower end, below the hands. */
    private const val DEFAULT_FROM_GRIP_END_IN = 9f
    const val DEFAULT_M = DEFAULT_FROM_GRIP_END_IN * M_PER_IN - ClubTrack.GRIP_TO_HANDS_M
    /** From the end of the grip: any higher and it would be in the hands. */
    const val MIN_IN = 5f
    const val MAX_IN = 34f

    fun fromGripEndIn(belowHandsM: Float): Float = (belowHandsM + ClubTrack.GRIP_TO_HANDS_M) / M_PER_IN
    fun belowHandsFor(fromGripEndIn: Float): Float = fromGripEndIn * M_PER_IN - ClubTrack.GRIP_TO_HANDS_M

    private const val PREFS_NAME = "sensor_placement"
    private const val KEY_BELOW_HANDS = "below_hands_m"
    private const val CSV_TAG = "# below_hands"

    @Volatile
    private var saved: Float? = null

    /** Null until the golfer has measured it. */
    val savedM: Float? get() = saved
    val belowHandsM: Float get() = saved ?: DEFAULT_M

    fun load(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        saved = prefs.getFloat(KEY_BELOW_HANDS, 0f).takeIf { it > 0f }
    }

    fun save(context: Context, meters: Float) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().putFloat(KEY_BELOW_HANDS, meters).apply()
        saved = meters
    }

    /** For a recording that knows its own (the simulated swings do), whatever the golfer's is. */
    fun csvLine(meters: Float): String = String.format(Locale.US, "%s,%.4f\n", CSV_TAG, meters)

    /** The distance to read a recording with: its own if it has one, else the golfer's. */
    fun forCsv(csv: String): Float =
        csv.lineSequence().take(8).firstOrNull { it.startsWith("$CSV_TAG,") }
            ?.substringAfter(',')?.trim()?.toFloatOrNull() ?: belowHandsM
}
