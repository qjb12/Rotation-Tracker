package com.example.rotationtracker

import android.content.Context
import androidx.appcompat.app.AppCompatDelegate

/**
 * The in-app light/night choice. Stored explicitly (not "follow system") since it's
 * driven by a single toggle button, and defaults to light to match the original look.
 */
object ThemePrefs {
    private const val PREFS_NAME = "theme_prefs"
    private const val KEY_NIGHT = "night_mode"

    fun isNight(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getBoolean(KEY_NIGHT, false)

    fun apply(context: Context) {
        AppCompatDelegate.setDefaultNightMode(
            if (isNight(context)) AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO
        )
    }

    fun toggle(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_NIGHT, !isNight(context))
            .apply()
        apply(context)
    }
}
