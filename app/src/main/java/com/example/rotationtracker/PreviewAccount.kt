package com.example.rotationtracker

import android.content.Context

/**
 * A "Preview" player, set up once, holding simulated swings from both sensors
 * ([PreviewSwings]) so every screen can be seen without hardware. It's an ordinary player
 * otherwise: rename it, record into it, or delete it, and it won't come back.
 */
object PreviewAccount {
    const val NAME = "Preview"
    private const val PREFS_NAME = "preview_account"
    private const val KEY_SET_UP = "set_up"
    private const val KEY_PLAYER_ID = "player_id"
    /** The swings are spread over the last few days, newest first, this far apart. */
    private const val SPACING_MS = 26L * 60 * 60 * 1000

    /**
     * Adds the Preview player the first time (without making it active), returning the
     * roster to use. No room on the roster, or already done once: unchanged.
     */
    fun ensurePlayer(context: Context, roster: PlayerRoster): PlayerRoster {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_SET_UP, false) || roster.isFull) return roster
        val name = if (roster.nameProblem(NAME) == null) NAME else "$NAME 2"
        val added = roster.added(name)
        val withPreview = added.withActive(roster.activeId)
        Players.save(context, withPreview)
        prefs.edit().putBoolean(KEY_SET_UP, true).putInt(KEY_PLAYER_ID, added.activeId).apply()
        return withPreview
    }

    fun isPreview(context: Context, player: Player): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getInt(KEY_PLAYER_ID, -1) == player.id

    /**
     * Background thread: writes the simulated swings into the Preview player's history, if
     * it has none yet. True if it wrote any.
     */
    fun fillSwings(context: Context, roster: PlayerRoster): Boolean {
        val player = roster.players.firstOrNull { isPreview(context, it) } ?: return false
        val hipStore = SwingHistoryStore(context, player.id, SensorKind.HIP)
        val clubStore = SwingHistoryStore(context, player.id, SensorKind.CLUB)
        if (hipStore.list().isNotEmpty() || clubStore.list().isNotEmpty()) return false
        val now = System.currentTimeMillis()
        PreviewSwings.styles.forEachIndexed { i, style ->
            val at = now - i * SPACING_MS
            val swing = PreviewSwings.generate(style, captureId = "preview-${i + 1}", startUs = at * 1000)
            // Both under one time: that's what pairs them up again.
            hipStore.save(swing.hipCsv, swing.club, swing.durationMs, swing.hipSamples, at)
            clubStore.save(swing.clubCsv, swing.club, swing.durationMs, swing.clubSamples, at)
        }
        return true
    }
}
