package com.example.rotationtracker

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.ImageButton
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/** Drill-down from the history tab's "avg turn" badge: one club's max-turn trend over time. */
class SwingProgressionActivity : AppCompatActivity() {

    companion object {
        private const val EXTRA_CLUB = "club"

        fun intentFor(context: Context, club: String): Intent =
            Intent(context, SwingProgressionActivity::class.java).putExtra(EXTRA_CLUB, club)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_swing_progression)

        val club = intent.getStringExtra(EXTRA_CLUB)
        if (club == null) {
            finish()
            return
        }

        findViewById<TextView>(R.id.progressionTitle).text = "$club — Max Turn Progression"
        findViewById<ImageButton>(R.id.progressionBackButton).setOnClickListener { finish() }

        val peakTurns = SwingHistoryStore(this).list()
            .filter { it.club == club }
            .sortedBy { it.timestampMillis }
            .map { SwingMetrics.peakTurnDeg(it) }

        findViewById<SwingProgressionChartView>(R.id.progressionChart).setValues(peakTurns)

        findViewById<TextView>(R.id.progressionSummary).text = if (peakTurns.isEmpty()) {
            "No swings recorded for $club yet"
        } else {
            val avg = peakTurns.average().toFloat()
            val swingWord = if (peakTurns.size == 1) "swing" else "swings"
            String.format("Average: %.0f° over %d %s", avg, peakTurns.size, swingWord)
        }
    }
}
