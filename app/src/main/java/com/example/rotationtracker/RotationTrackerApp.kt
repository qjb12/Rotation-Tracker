package com.example.rotationtracker

import android.app.Application

/** Applies the saved light/night choice before any activity inflates. */
class RotationTrackerApp : Application() {
    override fun onCreate() {
        super.onCreate()
        ThemePrefs.apply(this)
        SensorPlacement.load(this)
    }
}
