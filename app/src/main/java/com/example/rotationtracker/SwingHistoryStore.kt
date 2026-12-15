package com.example.rotationtracker

import android.content.Context
import java.io.File

data class SwingHistoryEntry(
    val file: File,
    val timestampMillis: Long,
    val club: String,
    val durationMs: Long,
    val sampleCount: Int,
    /** Which sensor recorded it, which decides how it's analyzed. */
    val kind: SensorKind = SensorKind.HIP
)

/**
 * Persists one player's captured swings from one sensor as the raw dump text, one file
 * per swing, with all list-display metadata encoded in the filename so browsing history
 * never needs to parse file contents. Storing the raw text (rather than parsed
 * samples/matrices) means replaying an old swing always goes through today's
 * parsing/estimation logic, not whatever logic existed when it was captured.
 *
 * Each sensor keeps its own folder: hip swings where they always were, club swings
 * beside them, so neither ever turns up in the other's history or averages.
 */
class SwingHistoryStore(context: Context, playerId: Int, val kind: SensorKind = SensorKind.HIP) {

    private val dir = playerDir(context, playerId, kind).apply { mkdirs() }

    /**
     * [timestampMillis]: a swing recorded by both sensors is saved in each one's history
     * under the same time, which is what pairs the two files up again.
     */
    fun save(
        rawCsv: String,
        club: String,
        durationMs: Long,
        sampleCount: Int,
        timestampMillis: Long = System.currentTimeMillis()
    ): SwingHistoryEntry {
        dir.mkdirs()   // gone if this player's history was just cleared
        val file = File(dir, "${timestampMillis}_${club}_${durationMs}_${sampleCount}.csv")
        file.writeText(rawCsv)
        return SwingHistoryEntry(file, timestampMillis, club, durationMs, sampleCount, kind)
    }

    fun list(): List<SwingHistoryEntry> =
        (dir.listFiles() ?: emptyArray())
            .mapNotNull { parseEntry(it) }
            .sortedByDescending { it.timestampMillis }

    /** The other sensor's recording of the same swing, saved under the same time; null if it was recorded alone. */
    fun partnerOf(entry: SwingHistoryEntry): SwingHistoryEntry? =
        list().firstOrNull { it.timestampMillis == entry.timestampMillis && it.club == entry.club }

    fun delete(entry: SwingHistoryEntry) {
        entry.file.delete()
    }

    /** Undo for delete: rewrites the same file, so the entry comes back with identical metadata. */
    fun restore(entry: SwingHistoryEntry, rawCsv: String) {
        entry.file.parentFile?.mkdirs()
        entry.file.writeText(rawCsv)
    }

    /** Removes every swing this player has from this sensor, for good (folder and all; [save] recreates it). */
    fun deleteAll() {
        dir.deleteRecursively()
    }

    private fun parseEntry(file: File): SwingHistoryEntry? {
        val parts = file.nameWithoutExtension.split("_")
        if (parts.size != 4) return null
        val timestampMillis = parts[0].toLongOrNull() ?: return null
        val durationMs = parts[2].toLongOrNull() ?: return null
        val sampleCount = parts[3].toIntOrNull() ?: return null
        return SwingHistoryEntry(file, timestampMillis, parts[1], durationMs, sampleCount, kind)
    }

    companion object {
        private fun rootDir(context: Context, kind: SensorKind) = File(
            context.filesDir,
            when (kind) {
                SensorKind.HIP -> "swings"
                SensorKind.CLUB -> "club_swings"
            }
        )

        private fun playerDir(context: Context, playerId: Int, kind: SensorKind) = File(rootDir(context, kind), "p$playerId")

        /** Every sensor's history for one player. */
        fun allFor(context: Context, playerId: Int): List<SwingHistoryStore> =
            SensorKind.values().map { SwingHistoryStore(context, playerId, it) }

        /** Swings saved before there were players sit directly in the hip root folder. */
        fun adoptLooseSwings(context: Context, playerId: Int) {
            val target = playerDir(context, playerId, SensorKind.HIP).apply { mkdirs() }
            rootDir(context, SensorKind.HIP).listFiles { file -> file.isFile }?.forEach { it.renameTo(File(target, it.name)) }
        }
    }
}
