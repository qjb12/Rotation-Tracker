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

/** One club's bucket of swings in the history list, plus whether it's expanded. */
data class ClubGroup(
    val club: String,
    val entries: List<SwingHistoryEntry>,
    val expanded: Boolean,
    val averagePeakTurnDeg: Float
)

/**
 * Each club is one card: a clickable header (club name, swing count, chevron) plus
 * a body of swing rows built directly into that same card, instead of a header
 * floating over separately-carded rows -- so a club's swings read as one cohesive
 * group rather than items scattered against bare background.
 */
class SwingHistoryAdapter(
    private val onHeaderClick: (club: String) -> Unit,
    private val onItemClick: (SwingHistoryEntry) -> Unit,
    private val onDeleteClick: (SwingHistoryEntry) -> Unit,
    private val onAvgTurnClick: (club: String) -> Unit
) : RecyclerView.Adapter<SwingHistoryAdapter.GroupViewHolder>() {

    private val dateFormat = SimpleDateFormat("MMM d, h:mm a", Locale.getDefault())
    private var groups: List<ClubGroup> = emptyList()

    fun submitList(newGroups: List<ClubGroup>) {
        groups = newGroups
        notifyDataSetChanged()
    }

    class GroupViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val headerRow: View = view.findViewById(R.id.headerRow)
        val club: TextView = view.findViewById(R.id.headerClub)
        val avgTurn: TextView = view.findViewById(R.id.headerAvgTurn)
        val count: TextView = view.findViewById(R.id.headerCount)
        val chevron: ImageView = view.findViewById(R.id.headerChevron)
        val body: LinearLayout = view.findViewById(R.id.groupBody)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): GroupViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_swing_history_group, parent, false)
        return GroupViewHolder(view)
    }

    override fun onBindViewHolder(holder: GroupViewHolder, position: Int) {
        val group = groups[position]
        holder.club.text = group.club
        holder.avgTurn.text = String.format("%.0f° avg", group.averagePeakTurnDeg)
        holder.avgTurn.setOnClickListener { onAvgTurnClick(group.club) }
        holder.count.text = if (group.entries.size == 1) "1 swing" else "${group.entries.size} swings"
        holder.chevron.rotation = if (group.expanded) 180f else 0f
        holder.headerRow.setOnClickListener { onHeaderClick(group.club) }

        holder.body.removeAllViews()
        holder.body.visibility = if (group.expanded) View.VISIBLE else View.GONE
        if (group.expanded) {
            val inflater = LayoutInflater.from(holder.body.context)
            group.entries.sortedByDescending { it.timestampMillis }.forEachIndexed { index, entry ->
                val row = inflater.inflate(R.layout.item_swing_history_row, holder.body, false)
                row.findViewById<View>(R.id.rowDivider).visibility = if (index == 0) View.GONE else View.VISIBLE
                row.findViewById<TextView>(R.id.historyCaption).text = String.format(
                    "%s · %.1fs · %d samples",
                    dateFormat.format(Date(entry.timestampMillis)),
                    entry.durationMs / 1000f,
                    entry.sampleCount
                )
                row.setOnClickListener { onItemClick(entry) }
                row.findViewById<ImageButton>(R.id.historyDeleteButton).setOnClickListener { onDeleteClick(entry) }
                holder.body.addView(row)
            }
        }
    }

    override fun getItemCount() = groups.size
}
