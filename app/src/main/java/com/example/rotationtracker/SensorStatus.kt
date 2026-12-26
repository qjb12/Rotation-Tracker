package com.example.rotationtracker

/**
 * The sensor's /status reply in hands-free mode, e.g.
 * {"state":"settling","auto":true,"still_ms":1200,"arm_ms":2500,"swing":4,...}
 *
 * Parsed with a few targeted regexes rather than org.json so it stays plain Kotlin
 * (and unit-testable on the JVM); only the fields the app acts on are read.
 */
data class SensorStatus(
    val state: State,
    val autoOn: Boolean,
    val stillMs: Int,
    val armMs: Int,
    /** Increments each time the sensor finishes recording a swing. */
    val swingId: Long,
    /** How long the sensor has been still, in any state -- the stand-up reading waits on this. */
    val holdMs: Int = 0,
    /** Average accelerometer reading (m/s^2, raw sensor axes) over that still stretch; null on older firmware. */
    val gravity: List<Float>? = null,
    /** Free internal RAM on the sensor, in bytes; null on older firmware. */
    val freeHeapBytes: Int? = null,
    /** The sensor says WiFi is short of memory: expect slow answers and failed downloads. */
    val lowMemory: Boolean = false,
    /** The sample buffers had to go in internal RAM (no PSRAM), which squeezes WiFi. */
    val buffersInInternalRam: Boolean = false,
    /** Why the sensor last restarted ("brownout", "crash", "power_on", ...); null on older firmware. */
    val lastReset: String? = null,
    /** Which unit answered ("hip" or "club"); null on firmware from before the club sensor. */
    val unit: String? = null,
    /** The gyro's full-scale range in deg/s; null on older firmware. */
    val gyroRangeDps: Int? = null,
    /** Club unit: recording whenever the hip unit starts a swing (both-sensors mode). */
    val followOn: Boolean = false,
    /** On the shared clock: always for the hip unit (it is the clock); the club when it hears the hip. Null on older firmware. */
    val syncOk: Boolean? = null,
    /** The sensor's accelerometer calibration (applied by the sensor itself); null on older firmware. */
    val accelCal: AccelCal? = null
) {
    /** The sensor this is, as far as it says; older firmware is always the hip unit. */
    val kind: SensorKind get() = SensorKind.fromUnit(unit)

    /** Something about the sensor itself the golfer should hear about; null when all is well. */
    val healthWarning: String?
        get() = when {
            lowMemory || buffersInInternalRam ->
                "The sensor is short of memory for WiFi, so it may answer slowly and swings can fail " +
                    "to download. Reflash it with Tools > PSRAM set to \"QSPI PSRAM\" in the Arduino IDE."
            lastReset == "brownout" ->
                "The sensor restarted because its power dipped too low. Its battery is probably low: " +
                    "charge it, or expect dropped connections."
            lastReset == "crash" || lastReset == "watchdog" ->
                "The sensor restarted after a fault ($lastReset). If it keeps happening, connect it to " +
                    "a computer and check the Serial Monitor."
            else -> null
        }

    /**
     * SETTLING: counting the still hold at address. RECORDING: the hold completed --
     * the sensor calibrated from it and is recording (the app buzzes: swing now).
     * RESET: swing saved; waiting for the golfer to move before the next hold counts.
     */
    enum class State { OFF, SETTLING, RECORDING, RESET }

    /** How far through the still-at-address hold the golfer is, 0..1. */
    val settleProgress: Float
        get() = if (armMs > 0) (stillMs / armMs.toFloat()).coerceIn(0f, 1f) else 0f

    companion object {
        private val STATE = Regex("\"state\"\\s*:\\s*\"(\\w+)\"")
        private val AUTO = Regex("\"auto\"\\s*:\\s*(true|false)")
        private val STILL = Regex("\"still_ms\"\\s*:\\s*(\\d+)")
        private val ARM = Regex("\"arm_ms\"\\s*:\\s*(\\d+)")
        private val SWING = Regex("\"swing\"\\s*:\\s*(\\d+)")
        private val HOLD = Regex("\"hold_ms\"\\s*:\\s*(\\d+)")
        private val NUMBER = "\\s*(-?\\d+(?:\\.\\d+)?)\\s*"
        private val GRAVITY = Regex("\"grav\"\\s*:\\s*\\[$NUMBER,$NUMBER,$NUMBER\\]")
        private val HEAP = Regex("\"heap\"\\s*:\\s*(\\d+)")
        private val LOW_MEM = Regex("\"low_mem\"\\s*:\\s*(true|false)")
        private val BUFFERS = Regex("\"bufs\"\\s*:\\s*\"(\\w+)\"")
        private val RESET = Regex("\"reset\"\\s*:\\s*\"(\\w+)\"")
        private val UNIT = Regex("\"unit\"\\s*:\\s*\"(\\w+)\"")
        private val GYRO_DPS = Regex("\"gyro_dps\"\\s*:\\s*(\\d+)")
        private val FOLLOW = Regex("\"follow\"\\s*:\\s*(true|false)")
        private val SYNC_OK = Regex("\"sync\"\\s*:\\s*\\{\\s*\"ok\"\\s*:\\s*(true|false)")

        fun parse(json: String): SensorStatus? {
            val state = when (STATE.find(json)?.groupValues?.get(1)) {
                "off" -> State.OFF
                "settling" -> State.SETTLING
                "recording" -> State.RECORDING
                "reset" -> State.RESET
                else -> return null
            }
            return SensorStatus(
                state = state,
                autoOn = AUTO.find(json)?.groupValues?.get(1) == "true",
                stillMs = STILL.find(json)?.groupValues?.get(1)?.toIntOrNull() ?: 0,
                armMs = ARM.find(json)?.groupValues?.get(1)?.toIntOrNull() ?: 0,
                swingId = SWING.find(json)?.groupValues?.get(1)?.toLongOrNull() ?: return null,
                holdMs = HOLD.find(json)?.groupValues?.get(1)?.toIntOrNull() ?: 0,
                gravity = GRAVITY.find(json)?.groupValues?.drop(1)?.map { it.toFloat() },
                freeHeapBytes = HEAP.find(json)?.groupValues?.get(1)?.toIntOrNull(),
                lowMemory = LOW_MEM.find(json)?.groupValues?.get(1) == "true",
                buffersInInternalRam = BUFFERS.find(json)?.groupValues?.get(1) == "internal",
                lastReset = RESET.find(json)?.groupValues?.get(1),
                unit = UNIT.find(json)?.groupValues?.get(1),
                gyroRangeDps = GYRO_DPS.find(json)?.groupValues?.get(1)?.toIntOrNull(),
                followOn = FOLLOW.find(json)?.groupValues?.get(1) == "true",
                syncOk = SYNC_OK.find(json)?.groupValues?.get(1)?.let { it == "true" },
                accelCal = AccelCal.parse(json)
            )
        }
    }
}
