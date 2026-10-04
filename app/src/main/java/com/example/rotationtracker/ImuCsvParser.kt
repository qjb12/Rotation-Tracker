package com.example.rotationtracker

object ImuCsvParser {

    private val SERIAL_LINE = Regex(
        """(\d{2}):(\d{2}):(\d{2})\.(\d{3})\s*->\s*A\s*X:(-?\d+(?:\.\d+)?)\s*Y:(-?\d+(?:\.\d+)?)\s*Z:(-?\d+(?:\.\d+)?)\s*G\s*X:(-?\d+(?:\.\d+)?)\s*Y:(-?\d+(?:\.\d+)?)\s*Z:(-?\d+(?:\.\d+)?)"""
    )

    private val CSV_LINE = Regex(
        """(\d{2}):(\d{2}):(\d{2})\.(\d{3})\s*,\s*(-?\d+(?:\.\d+)?)\s*,\s*(-?\d+(?:\.\d+)?)\s*,\s*(-?\d+(?:\.\d+)?)\s*,\s*(-?\d+(?:\.\d+)?)\s*,\s*(-?\d+(?:\.\d+)?)\s*,\s*(-?\d+(?:\.\d+)?)"""
    )

    fun parse(raw: String): List<ImuSample> {
        var firstMsOfDay: Long? = null
        val samples = mutableListOf<ImuSample>()

        for (line in raw.lineSequence()) {
            val match = SERIAL_LINE.find(line) ?: CSV_LINE.find(line) ?: continue
            val g = match.groupValues

            val msOfDay = g[1].toLong() * 3_600_000L +
                g[2].toLong() * 60_000L +
                g[3].toLong() * 1_000L +
                g[4].toLong()

            if (firstMsOfDay == null) firstMsOfDay = msOfDay

            samples.add(
                ImuSample(
                    tMs = msOfDay - firstMsOfDay!!,
                    ax = g[5].toFloat(),
                    ay = g[6].toFloat(),
                    az = g[7].toFloat(),
                    gx = g[8].toFloat(),
                    gy = g[9].toFloat(),
                    gz = g[10].toFloat()
                )
            )
        }

        return samples
    }
}
