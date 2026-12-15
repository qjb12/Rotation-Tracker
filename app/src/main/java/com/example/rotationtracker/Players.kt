package com.example.rotationtracker

import android.content.Context
import android.content.res.ColorStateList
import android.widget.TextView
import androidx.core.content.ContextCompat

/**
 * The saved [PlayerRoster]. The first launch with players starts with one, who keeps
 * every swing already on the phone. Adopting happens before the roster is saved, so
 * a launch interrupted part-way simply finishes the job next time.
 */
object Players {
    private const val PREFS_NAME = "players"
    private const val KEY_ROSTER = "roster"

    fun load(context: Context): PlayerRoster {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.getString(KEY_ROSTER, null)?.let { PlayerRoster.decode(it) }?.let { return it }
        val first = PlayerRoster.starting()
        SwingHistoryStore.adoptLooseSwings(context, first.activeId)
        save(context, first)
        return first
    }

    fun save(context: Context, roster: PlayerRoster) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_ROSTER, roster.encode())
            .apply()
    }
}

/** A player's identity color, the same on every screen. */
object PlayerColors {
    private val FILLS = intArrayOf(
        R.color.player_1, R.color.player_2, R.color.player_3,
        R.color.player_4, R.color.player_5, R.color.player_6
    )
    /** Amber is the one fill too light to carry a white label. */
    private const val AMBER_SLOT = 3

    fun fill(context: Context, player: Player): Int =
        ContextCompat.getColor(context, FILLS[player.colorSlot % FILLS.size])

    /** The color of a label sitting on [fill]. */
    fun onFill(context: Context, player: Player): Int =
        ContextCompat.getColor(context, if (player.colorSlot == AMBER_SLOT) R.color.on_accent else R.color.white)

    /** Paints [avatar] (style PlayerAvatar) as [player]: their color, their initial. */
    fun applyTo(avatar: TextView, player: Player) {
        avatar.text = player.initial
        avatar.backgroundTintList = ColorStateList.valueOf(fill(avatar.context, player))
        avatar.setTextColor(onFill(avatar.context, player))
    }
}
