package com.example.rotationtracker

/** Display names for the short club codes stored in swing history filenames. */
object ClubCatalog {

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
}
