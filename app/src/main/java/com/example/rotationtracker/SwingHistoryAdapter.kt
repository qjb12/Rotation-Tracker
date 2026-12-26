package com.example.rotationtracker

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * One club's bucket of swings in the history list, plus whether it's expanded. The
 * headline is each sensor's lead number: peak turn for the hips, peak shaft speed for the club.
 */
data class ClubGroup(
    val club: String,
    val entries: List<SwingHistoryEntry>,
    val expanded: Boolean,
    val kind: SensorKind,
    /** Null when no swing in the group had a headline number. */
    val averageHeadline: Float?,
    val bestHeadline: Float?,
    /** Headline per swing, oldest -> newest, for the sparkline. */
    val headlineTrend: List<Float>
)

/** The history list's lead number for each sensor, as text. */
object Headline {
    fun label(kind: SensorKind) = when (kind) {
        SensorKind.HIP -> "Avg peak turn"
        SensorKind.CLUB -> "Avg shaft speed"
    }

    fun format(kind: SensorKind, value: Float?): String = when {
        value == null -> "—"
        kind == SensorKind.CLUB -> String.format("%,.0f°/s", value)
        else -> String.format("%.0f°", value)
    }
}

/**
 * Each club is one card: a header (club tile, name, count, chevron) that expands or
 * collapses, a trend tile (avg / best / sparkline) that opens the progression
 * screen, and the club's swing rows built directly into the same card.
 */
class SwingHistoryAdapter(
    private val onHeaderClick: (club: String) -> Unit,
    private val onItemClick: (SwingHistoryEntry) -> Unit,
    private val onDeleteClick: (SwingHistoryEntry) -> Unit,
    private val onAvgTurnClick: (club: String) -> Unit
) : RecyclerView.Adapter<SwingHistoryAdapter.GroupViewHolder>() {

    private val rowDateFormat = SimpleDateFormat("MMM d · h:mm a", Locale.getDefault())
    private val shortDateFormat = SimpleDateFormat("MMM d", Locale.getDefault())
    private var groups: List<ClubGroup> = emptyList()

    fun submitList(newGroups: List<ClubGroup>) {
        groups = newGroups
        notifyDataSetChanged()
    }

    class GroupViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val headerRow: View = view.findViewById(R.id.headerRow)
        val club: TextView = view.findViewById(R.id.headerClub)
        val clubName: TextView = view.findViewById(R.id.headerClubName)
        val count: TextView = view.findViewById(R.id.headerCount)
        val chevron: ImageView = view.findViewById(R.id.headerChevron)
        val trendTile: View = view.findViewById(R.id.trendTile)
        val avgLabel: TextView = view.findViewById(R.id.headerAvgLabel)
        val avgTurn: TextView = view.findViewById(R.id.headerAvgTurn)
        val bestTurn: TextView = view.findViewById(R.id.headerBestTurn)
        val sparkline: SparklineView = view.findViewById(R.id.headerSparkline)
        val scroll: View = view.findViewById(R.id.groupScroll)
        val body: LinearLayout = view.findViewById(R.id.groupBody)
        /** The club this card last showed: a recycled card starts back at its first swing. */
        var boundClub: String? = null
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): GroupViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_swing_history_group, parent, false)
        return GroupViewHolder(view)
    }

    override fun onBindViewHolder(holder: GroupViewHolder, position: Int) {
        val group = groups[position]
        val newestFirst = group.entries.sortedByDescending { it.timestampMillis }

        holder.club.text = group.club
        holder.clubName.text = ClubCatalog.displayName(group.club)
        val swingWord = if (group.entries.size == 1) "swing" else "swings"
        val lastDate = newestFirst.firstOrNull()?.let { shortDateFormat.format(Date(it.timestampMillis)) }
        holder.count.text = "${group.entries.size} $swingWord" + (lastDate?.let { " · last $it" } ?: "")
        holder.chevron.rotation = if (group.expanded) 180f else 0f
        holder.headerRow.setOnClickListener { onHeaderClick(group.club) }

        holder.avgLabel.text = Headline.label(group.kind)
        holder.avgTurn.text = Headline.format(group.kind, group.averageHeadline)
        holder.bestTurn.text = Headline.format(group.kind, group.bestHeadline)
        holder.sparkline.setValues(group.headlineTrend)
        holder.trendTile.setOnClickListener { onAvgTurnClick(group.club) }

        // Same club (e.g. after deleting one of its swings): keep the reader's place.
        if (holder.boundClub != group.club) holder.scroll.scrollTo(0, 0)
        holder.boundClub = group.club

        holder.body.removeAllViews()
        holder.scroll.visibility = if (group.expanded) View.VISIBLE else View.GONE
        if (group.expanded) {
            val inflater = LayoutInflater.from(holder.body.context)
            newestFirst.forEachIndexed { index, entry ->
                val row = inflater.inflate(R.layout.item_swing_history_row, holder.body, false)
                row.findViewById<View>(R.id.rowDivider).visibility = if (index == 0) View.GONE else View.VISIBLE
                row.findViewById<TextView>(R.id.historyCaption).text = rowDateFormat.format(Date(entry.timestampMillis))
                row.findViewById<TextView>(R.id.historyMeta).text = String.format(
                    "%.1fs · %d samples",
                    entry.durationMs / 1000f,
                    entry.sampleCount
                )
                row.findViewById<TextView>(R.id.historyPeakTurn).text =
                    Headline.format(entry.kind, SwingMetrics.headlineFor(entry))
                row.setOnClickListener { onItemClick(entry) }
                row.findViewById<ImageButton>(R.id.historyDeleteButton).setOnClickListener { onDeleteClick(entry) }
                holder.body.addView(row)
            }
        }
    }

    override fun getItemCount() = groups.size
}
