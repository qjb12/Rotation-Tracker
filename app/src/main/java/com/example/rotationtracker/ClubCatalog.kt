package com.example.rotationtracker

/** Display names for the short club codes stored in swing history filenames. */
object ClubCatalog {

    /** A 7 iron, for when the club isn't known. */
    const val DEFAULT_LENGTH_M = 37f * 0.0254f

    fun displayName(code: String): String = when (code) {
        "Dr" -> "Driver"
        "3w" -> "3 Wood"
        "Hyb" -> "Hybrid"
        "Di" -> "Driving Iron"
        "PW" -> "Pitching Wedge"
        "GW" -> "Gap Wedge"
        "SW" -> "Sand Wedge"
        else -> if (code.length == 2 && code[0].isDigit() && code[1] == 'i') "${code[0]} Iron" else code
    }

    /**
     * Where the shaft should sit at the top, in degrees short of parallel
     * ([ClubSwingAnalysis.Summary.shaftAtTopDeg]): a driver can reach about parallel; the
     * shorter the club, the shorter of parallel a controlled backswing stops -- a wedge
     * around three-quarters. A starting point, not a rule.
     */
    fun topTargetShortOfParallelDeg(code: String): ClosedFloatingPointRange<Float> = when (code) {
        "Dr", "3w" -> 0f..20f
        "Hyb", "Di" -> 10f..30f
        "PW", "GW", "SW", "LW" -> 25f..50f
        else -> {
            val digit = code.firstOrNull()?.takeIf { it.isDigit() && code.length == 2 && code[1] == 'i' }
            when {
                digit == null -> 15f..35f
                digit - '0' <= 5 -> 10f..30f
                else -> 15f..35f
            }
        }
    }

    /**
     * Standard men's steel lengths, for the club speed estimate. A club cut longer or
     * shorter than standard shifts that estimate by the same proportion of its reach.
     */
    fun lengthMeters(code: String): Float {
        val inches = when (code) {
            "Dr" -> 45.5f
            "3w" -> 43f
            "Hyb" -> 40.5f
            "Di" -> 39.5f
            "PW" -> 35.75f
            "GW" -> 35.5f
            "SW" -> 35.25f
            else -> {
                val digit = code.firstOrNull()?.takeIf { it.isDigit() && code.length == 2 && code[1] == 'i' }
                // Half an inch per iron, 37" at the 7.
                if (digit != null) 37f + (7 - (digit - '0')) * 0.5f else return DEFAULT_LENGTH_M
            }
        }
        return inches * 0.0254f
    }
}
