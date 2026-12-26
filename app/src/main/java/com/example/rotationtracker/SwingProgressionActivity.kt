package com.example.rotationtracker

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Drill-down from a history club card's trend tile: one club's trends over time, for
 * whichever metric is selected. Hip sensor: peak turn, peak hip speed, setup forward
 * bend. Club sensor: tempo, peak shaft speed, plane shift.
 */
class SwingProgressionActivity : AppCompatActivity() {

    companion object {
        private const val EXTRA_CLUB = "club"
        private const val EXTRA_KIND = "kind"

        fun intentFor(context: Context, club: String, kind: SensorKind = SensorKind.HIP): Intent =
            Intent(context, SwingProgressionActivity::class.java)
                .putExtra(EXTRA_CLUB, club)
                .putExtra(EXTRA_KIND, kind.name)
    }

    private class Metric(
        val button: String,
        val heroLabel: String,
        val chartTitle: String,
        /** Appended to every value; "°" sits inline, longer units are set smaller. */
        val unit: String,
        /** Decimals on headline values (list rows and spreads get one more, up to 2). */
        val decimals: Int,
        /** Narrowest span the chart's y axis shows. */
        val minRange: Float,
        /** Label over the stat that [best] picks, and how it picks it. */
        val bestLabel: String,
        val best: (List<Float>) -> Int,
        val pick: (SwingSummary) -> Float?
    )

    private val highest: (List<Float>) -> Int = { values -> values.indices.maxBy { values[it] } }

    private fun hipMetrics() = listOf(
        Metric("Peak turn", "Average peak turn", "Peak turn by swing", "°", 0, 4f, "Highest", highest) {
            (it as? SwingAnalysis.Summary)?.peakTurnDeg
        },
        Metric("Hip speed", "Average peak hip speed", "Peak hip speed by swing", "°/s", 0, 4f, "Highest", highest) {
            (it as? SwingAnalysis.Summary)?.peakHipSpeedDegPerSec
        },
        Metric("Setup bend", "Average setup bend", "Forward bend at address", "°", 0, 4f, "Highest", highest) {
            (it as? SwingAnalysis.Summary)?.setupForwardBendDeg
        }
    )

    private fun clubMetrics() = listOf(
        // The classic 3:1; the best one is the closest to it.
        Metric("Tempo", "Average tempo", "Tempo (backswing : downswing)", ":1", 1, 0.8f, "Closest to 3:1",
            { values -> values.indices.minBy { abs(values[it] - 3f) } }) {
            (it as? ClubSwingAnalysis.Summary)?.tempoRatio
        },
        Metric("Shaft speed", "Average peak shaft speed", "Peak shaft speed by swing", "°/s", 0, 40f, "Fastest", highest) {
            (it as? ClubSwingAnalysis.Summary)?.peakShaftSpeedDps
        },
        // Signed: + steeper coming down, - flatter. The best one is the closest to on plane.
        Metric("Plane shift", "Average plane shift", "Plane shift by swing (+ steeper)", "°", 0, 4f, "Most on plane",
            { values -> values.indices.minBy { abs(values[it]) } }) {
            (it as? ClubSwingAnalysis.Summary)?.planeShiftDeg
        }
    )

    private lateinit var club: String
    private lateinit var entries: List<SwingHistoryEntry>
    private lateinit var metricButtons: Map<Metric, Button>
    private lateinit var metric: Metric

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_swing_progression)

        club = intent.getStringExtra(EXTRA_CLUB) ?: run {
            finish()
            return
        }
        val kind = intent.getStringExtra(EXTRA_KIND)
            ?.let { name -> SensorKind.values().firstOrNull { it.name == name } } ?: SensorKind.HIP

        findViewById<TextView>(R.id.progressionTitle).text = ClubCatalog.displayName(club)
        findViewById<TextView>(R.id.progressionClubCode).text = club
        findViewById<ImageButton>(R.id.progressionBackButton).setOnClickListener { finish() }

        entries = SwingHistoryStore(this, Players.load(this).activeId, kind).list()
            .filter { it.club == club }
            .sortedBy { it.timestampMillis }

        val metrics = if (kind == SensorKind.CLUB) clubMetrics() else hipMetrics()
        val buttons = listOf<Button>(findViewById(R.id.metricTurn), findViewById(R.id.metricSpeed), findViewById(R.id.metricBend))
        metricButtons = metrics.zip(buttons).toMap()
        metricButtons.forEach { (m, button) ->
            button.text = m.button
            button.setOnClickListener { select(m) }
        }
        select(metrics.first())
    }

    private fun select(newMetric: Metric) {
        metric = newMetric
        metricButtons.forEach { (m, button) ->
            val selected = m == newMetric
            button.backgroundTintList = ColorStateList.valueOf(
                if (selected) ContextCompat.getColor(this, R.color.segment_selected) else Color.TRANSPARENT
            )
            button.setTextColor(ContextCompat.getColor(this, if (selected) R.color.ink else R.color.ink_secondary))
        }

        // Swings where this metric couldn't be measured (e.g. bend with a tilted
        // sensor, speed when the downswing wasn't captured) are left out.
        val measured = entries.mapNotNull { entry -> metric.pick(SwingMetrics.summaryFor(entry))?.let { entry to it } }
        val measuredEntries = measured.map { it.first }
        val values = measured.map { it.second }

        findViewById<TextView>(R.id.progressionHeroLabel).text = metric.heroLabel
        findViewById<TextView>(R.id.progressionChartTitle).text = metric.chartTitle
        findViewById<TextView>(R.id.progressionBestLabel).text = metric.bestLabel
        findViewById<SwingProgressionChartView>(R.id.progressionChart).apply {
            unit = metric.unit
            setScale(metric.decimals, metric.minRange)
            setPoints(measuredEntries.zip(values) { entry, v -> SwingProgressionChartView.Point(entry.timestampMillis, v) })
        }

        bindHeadline(measuredEntries, values)
        bindList(measuredEntries, values)
    }

    /**
     * Value + unit. "°" sits inline; longer units ("°/s") are set smaller and
     * quieter so a big number doesn't drag a big unit along with it. [extra] adds
     * decimals for list rows and spreads, never past two.
     */
    private fun format(value: Float, extra: Int = 0): CharSequence {
        val number = number(value, extra)
        if (metric.unit == "°" || metric.unit == ":1") return number + metric.unit
        return SpannableStringBuilder(number).append(metric.unit).apply {
            setSpan(RelativeSizeSpan(0.55f), number.length, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(
                ForegroundColorSpan(ContextCompat.getColor(this@SwingProgressionActivity, R.color.ink_secondary)),
                number.length, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
    }

    /** Angles get a tenth in lists; speeds stay whole; ratios get hundredths. */
    private fun number(value: Float, extra: Int): String {
        val decimals = when (metric.unit) {
            "°/s" -> metric.decimals
            "°" -> (metric.decimals + extra).coerceAtMost(1)
            else -> (metric.decimals + extra).coerceAtMost(2)
        }
        return String.format("%.${decimals}f", value)
    }

    /** Plain-text value for places styled as a single run (pills, list deltas). */
    private fun plain(value: Float, extra: Int) = number(value, extra) + metric.unit

    private fun bindHeadline(measuredEntries: List<SwingHistoryEntry>, values: List<Float>) {
        val hero = findViewById<TextView>(R.id.progressionHero)
        val delta = findViewById<TextView>(R.id.progressionDelta)
        val summary = findViewById<TextView>(R.id.progressionSummary)
        val best = findViewById<TextView>(R.id.progressionBest)
        val latest = findViewById<TextView>(R.id.progressionLatest)
        val spread = findViewById<TextView>(R.id.progressionSpread)

        if (values.isEmpty()) {
            hero.text = "—"
            delta.visibility = View.GONE
            summary.text = if (entries.isEmpty()) {
                "No swings recorded for ${ClubCatalog.displayName(club)} yet"
            } else {
                "Not measured on any ${ClubCatalog.displayName(club)} swing yet"
            }
            best.text = "—"
            latest.text = "—"
            spread.text = "—"
            return
        }

        val avg = values.average().toFloat()
        hero.text = format(avg)

        val swingWord = if (values.size == 1) "swing" else "swings"
        val since = SimpleDateFormat("MMM d", Locale.getDefault()).format(Date(measuredEntries.first().timestampMillis))
        summary.text = "${values.size} $swingWord since $since"

        // Direction only, kept neutral: a bigger number isn't automatically better.
        if (values.size >= 2) {
            val change = values.last() - values.first()
            val arrow = if (change >= 0f) "▲" else "▼"
            delta.text = "$arrow ${plain(abs(change), 1)} since first swing"
            delta.visibility = View.VISIBLE
        } else {
            delta.visibility = View.GONE
        }

        best.text = format(values[metric.best(values)])
        latest.text = format(values.last())
        // Standard deviation -- smaller means a more repeatable swing.
        spread.text = if (values.size >= 2) {
            val variance = values.map { (it - avg) * (it - avg) }.average()
            SpannableStringBuilder("±").append(format(sqrt(variance).toFloat(), 1))
        } else {
            "—"
        }
    }

    /** Every swing with its value: the chart's table-view twin, newest first. */
    private fun bindList(measuredEntries: List<SwingHistoryEntry>, values: List<Float>) {
        val list = findViewById<LinearLayout>(R.id.progressionList)
        list.removeAllViews()
        findViewById<View>(R.id.progressionListCard).visibility = if (values.isEmpty()) View.GONE else View.VISIBLE
        if (values.isEmpty()) return

        val avg = values.average().toFloat()
        val highestIndex = metric.best(values)
        val dateFormat = SimpleDateFormat("MMM d · h:mm a", Locale.getDefault())
        val inflater = LayoutInflater.from(this)

        measuredEntries.indices.reversed().forEachIndexed { position, i ->
            val row = inflater.inflate(R.layout.item_progression_row, list, false)
            row.findViewById<View>(R.id.progressionRowDivider).visibility = if (position == 0) View.GONE else View.VISIBLE
            row.findViewById<TextView>(R.id.progressionRowDate).text = dateFormat.format(Date(measuredEntries[i].timestampMillis))
            row.findViewById<TextView>(R.id.progressionRowValue).text = format(values[i], 1)
            val diff = values[i] - avg
            row.findViewById<TextView>(R.id.progressionRowDelta).text =
                (if (diff >= 0f) "+" else "−") + plain(abs(diff), 1) + " vs avg"
            row.findViewById<ImageView>(R.id.progressionRowBest).visibility =
                if (i == highestIndex && values.size > 1) View.VISIBLE else View.GONE
            list.addView(row)
        }
    }
}
