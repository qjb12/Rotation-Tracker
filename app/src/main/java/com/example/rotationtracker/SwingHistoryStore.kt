package com.example.rotationtracker

import android.content.Context
import java.io.File

data class SwingHistoryEntry(
    val file: File,
    val timestampMillis: Long,
    val club: String,
    val durationMs: Long,
    val sampleCount: Int
)

/**
 * Persists captured swings as the raw BLE dump text, one file per swing, with all
 * list-display metadata encoded in the filename so browsing history never needs to
 * parse file contents. Storing the raw text (rather than parsed samples/matrices)
 * means replaying an old swing always goes through today's parsing/estimation
 * logic, not whatever logic existed when it was captured.
 */
class SwingHistoryStore(context: Context) {

    private val dir = File(context.filesDir, "swings").apply { mkdirs() }

    fun save(rawCsv: String, club: String, durationMs: Long, sampleCount: Int): SwingHistoryEntry {
        val timestampMillis = System.currentTimeMillis()
        val file = File(dir, "${timestampMillis}_${club}_${durationMs}_${sampleCount}.csv")
        file.writeText(rawCsv)
        return SwingHistoryEntry(file, timestampMillis, club, durationMs, sampleCount)
    }

    fun list(): List<SwingHistoryEntry> =
        (dir.listFiles() ?: emptyArray())
            .mapNotNull { parseEntry(it) }
            .sortedByDescending { it.timestampMillis }

    fun delete(entry: SwingHistoryEntry) {
        entry.file.delete()
    }

    /** Undo for delete: rewrites the same file, so the entry comes back with identical metadata. */
    fun restore(entry: SwingHistoryEntry, rawCsv: String) {
        entry.file.writeText(rawCsv)
    }

    private fun parseEntry(file: File): SwingHistoryEntry? {
        val parts = file.nameWithoutExtension.split("_")
        if (parts.size != 4) return null
        val timestampMillis = parts[0].toLongOrNull() ?: return null
        val durationMs = parts[2].toLongOrNull() ?: return null
        val sampleCount = parts[3].toIntOrNull() ?: return null
        return SwingHistoryEntry(file, timestampMillis, parts[1], durationMs, sampleCount)
    }
}
