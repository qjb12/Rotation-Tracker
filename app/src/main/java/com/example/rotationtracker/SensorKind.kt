package com.example.rotationtracker

import android.content.Context

/**
 * Which sensor the app is working with. Each has its own network, its own swing history
 * and its own way of reading a swing: the hip sensor clips to the belt and measures the
 * pelvis, the club sensor straps to the shaft and measures the club.
 */
enum class SensorKind(
    /** What the sensor reports as "unit" in /status (the hip firmware predates it: null means hip). */
    val unitName: String,
    val ssid: String,
    val title: String,
    val shortName: String,
    /** Its sketch, for "reflash it" messages. */
    val firmwareFolder: String
) {
    HIP("hip", "HipSensor-AP", "Hip sensor", "Hip", "firmware/HipSensor"),
    CLUB("club", "HipSensor-club", "Club sensor", "Club", "firmware/ClubSensor");

    companion object {
        /** Each sensor's own fallback network: its password (from .env) and its address on it. */
        const val PASSWORD = BuildConfig.SENSOR_AP_PASS
        const val BASE_URL = "http://192.168.4.1"

        /**
         * The phone hotspot both sensors look for during their first minute switched on.
         * On it, the phone reaches both sensors at once. From .env, which the build also
         * writes out for the firmware (secrets.h).
         */
        const val HOTSPOT_SSID = BuildConfig.HOTSPOT_SSID
        const val HOTSPOT_PASS = BuildConfig.HOTSPOT_PASS

        /** The kind a /status "unit" names; firmware without the field is the hip sensor. */
        fun fromUnit(unit: String?): SensorKind = values().firstOrNull { it.unitName == unit } ?: HIP
    }
}

/**
 * What's being worn today: one sensor, or both at once. With both, the hip unit leads --
 * its still hold starts the recording on both, over their own radio link -- and each
 * swing is saved twice (once per sensor's history) under the same time, which is what
 * pairs them up again later.
 */
enum class Rig(val kinds: Set<SensorKind>, val title: String) {
    HIP(setOf(SensorKind.HIP), "Hip sensor"),
    CLUB(setOf(SensorKind.CLUB), "Club sensor"),
    BOTH(setOf(SensorKind.HIP, SensorKind.CLUB), "Hip + club sensors");

    /** The sensor that leads: recorded from, laid out for, and whose history shows first. */
    val primary: SensorKind get() = if (this == CLUB) SensorKind.CLUB else SensorKind.HIP

    val usesClub: Boolean get() = SensorKind.CLUB in kinds
}

/** What every sensor's swing summary shares. */
interface SwingSummary {
    /** A swing was found and followed through, so it belongs in averages and comparisons. */
    val counts: Boolean
}

/** The sensor(s) picked last time, offered first when the app opens, and where each was found. */
object SensorPrefs {
    private const val PREFS_NAME = "sensor_prefs"
    private const val KEY_KIND = "last_kind"
    private const val KEY_RIG = "last_rig"
    private const val KEY_IP_PREFIX = "hotspot_ip_"

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun lastRig(context: Context): Rig {
        val p = prefs(context)
        Rig.values().firstOrNull { it.name == p.getString(KEY_RIG, null) }?.let { return it }
        // Saved before there was a both-sensors mode: the one sensor picked.
        return if (p.getString(KEY_KIND, null) == SensorKind.CLUB.name) Rig.CLUB else Rig.HIP
    }

    fun saveRig(context: Context, rig: Rig) {
        prefs(context).edit().putString(KEY_RIG, rig.name).putString(KEY_KIND, rig.primary.name).apply()
    }

    /** The sensor's address on the phone hotspot last time: tried first, before a scan. */
    fun lastHotspotIp(context: Context, kind: SensorKind): String? = prefs(context).getString(KEY_IP_PREFIX + kind.name, null)

    fun saveHotspotIp(context: Context, kind: SensorKind, ip: String) {
        prefs(context).edit().putString(KEY_IP_PREFIX + kind.name, ip).apply()
    }

    /** The club sensor's last twirl, good for as long as it stays put on [club]. */
    class ClubReadings(
        val club: String,
        val takenAtMs: Long,
        val shaft: FloatArray,
        /** About how far out it could be ([ClubTwirl.Result.withinDeg]); null for twirls from before that was worked out. */
        val withinDeg: Float?
    )

    private const val KEY_CLUB_READINGS = "club_readings"

    fun saveClubReadings(context: Context, readings: ClubReadings) {
        val numbers = readings.shaft.joinToString(",")
        val within = readings.withinDeg?.let { "|$it" }.orEmpty()
        prefs(context).edit().putString(KEY_CLUB_READINGS, "${readings.club}|${readings.takenAtMs}|$numbers$within").apply()
    }

    fun lastClubReadings(context: Context): ClubReadings? {
        val parts = prefs(context).getString(KEY_CLUB_READINGS, null)?.split('|') ?: return null
        if (parts.size !in 3..4) return null
        val n = parts[2].split(',').mapNotNull { it.toFloatOrNull() }
        // Older saves have a second reading (the rock) after the shaft's three numbers.
        if (n.size < 3) return null
        val shaft = n.subList(0, 3).toFloatArray()
        ClubMount.fromSensorReading(shaft) ?: return null
        return ClubReadings(parts[0], parts[1].toLongOrNull() ?: return null, shaft, parts.getOrNull(3)?.toFloatOrNull())
    }

    /** The sensor has moved. */
    fun clearClubReadings(context: Context) = prefs(context).edit().remove(KEY_CLUB_READINGS).apply()
}
