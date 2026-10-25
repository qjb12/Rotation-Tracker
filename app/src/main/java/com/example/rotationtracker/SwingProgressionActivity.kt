package com.example.rotationtracker

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.sqrt

/** Drill-down from a history club card's trend tile: one club's max-turn trend over time. */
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

        findViewById<TextView>(R.id.progressionTitle).text = ClubCatalog.displayName(club)
        findViewById<TextView>(R.id.progressionClubCode).text = club
        findViewById<ImageButton>(R.id.progressionBackButton).setOnClickListener { finish() }

        val entries = SwingHistoryStore(this).list()
            .filter { it.club == club }
            .sortedBy { it.timestampMillis }
        val peakTurns = entries.map { SwingMetrics.peakTurnDeg(it) }

        findViewById<SwingProgressionChartView>(R.id.progressionChart).setPoints(
            entries.zip(peakTurns) { entry, turn -> SwingProgressionChartView.Point(entry.timestampMillis, turn) }
        )

        bindHeadline(club, entries, peakTurns)
        bindList(entries, peakTurns)
    }

    private fun bindHeadline(club: String, entries: List<SwingHistoryEntry>, peakTurns: List<Float>) {
        val hero = findViewById<TextView>(R.id.progressionHero)
        val delta = findViewById<TextView>(R.id.progressionDelta)
        val summary = findViewById<TextView>(R.id.progressionSummary)

        if (peakTurns.isEmpty()) {
            hero.text = "—"
            delta.visibility = View.GONE
            summary.text = "No swings recorded for ${ClubCatalog.displayName(club)} yet"
            return
        }

        val avg = peakTurns.average().toFloat()
        hero.text = String.format("%.0f°", avg)

        val swingWord = if (peakTurns.size == 1) "swing" else "swings"
        val since = SimpleDateFormat("MMM d", Locale.getDefault()).format(Date(entries.first().timestampMillis))
        summary.text = "Across ${peakTurns.size} $swingWord since $since"

        // Direction only, kept neutral: more hip turn isn't automatically better.
        if (peakTurns.size >= 2) {
            val change = peakTurns.last() - peakTurns.first()
            val arrow = if (change >= 0f) "▲" else "▼"
            delta.text = String.format("%s %.1f° since first swing", arrow, kotlin.math.abs(change))
            delta.visibility = View.VISIBLE
        } else {
            delta.visibility = View.GONE
        }

        findViewById<TextView>(R.id.progressionBest).text = String.format("%.0f°", peakTurns.max())
        findViewById<TextView>(R.id.progressionLatest).text = String.format("%.0f°", peakTurns.last())
        // Standard deviation of peak turn -- smaller means a more repeatable backswing.
        findViewById<TextView>(R.id.progressionSpread).text = if (peakTurns.size >= 2) {
            val variance = peakTurns.map { (it - avg) * (it - avg) }.average()
            String.format("±%.1f°", sqrt(variance))
        } else {
            "—"
        }
    }

    /** Every swing with its value: the chart's table-view twin, newest first. */
    private fun bindList(entries: List<SwingHistoryEntry>, peakTurns: List<Float>) {
        val list = findViewById<LinearLayout>(R.id.progressionList)
        list.removeAllViews()
        if (peakTurns.isEmpty()) {
            findViewById<View>(R.id.progressionListCard).visibility = View.GONE
            return
        }

        val avg = peakTurns.average().toFloat()
        val bestIndex = peakTurns.indices.maxBy { peakTurns[it] }
        val dateFormat = SimpleDateFormat("MMM d · h:mm a", Locale.getDefault())
        val inflater = LayoutInflater.from(this)

        entries.indices.reversed().forEachIndexed { position, i ->
            val row = inflater.inflate(R.layout.item_progression_row, list, false)
            row.findViewById<View>(R.id.progressionRowDivider).visibility = if (position == 0) View.GONE else View.VISIBLE
            row.findViewById<TextView>(R.id.progressionRowDate).text = dateFormat.format(Date(entries[i].timestampMillis))
            row.findViewById<TextView>(R.id.progressionRowValue).text = String.format("%.1f°", peakTurns[i])
            row.findViewById<TextView>(R.id.progressionRowDelta).text = String.format("%+.1f° vs avg", peakTurns[i] - avg)
            row.findViewById<ImageView>(R.id.progressionRowBest).visibility =
                if (i == bestIndex && peakTurns.size > 1) View.VISIBLE else View.GONE
            list.addView(row)
        }
    }
}
