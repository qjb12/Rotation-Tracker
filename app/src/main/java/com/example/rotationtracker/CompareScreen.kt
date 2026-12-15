package com.example.rotationtracker

import android.content.res.ColorStateList
import android.graphics.Color
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * The Compare tab. Direct mode puts up to three players side by side for one club.
 * Vs average holds one player's day of swings, or a single swing, up against their own
 * average. Both show a table of averages, then the swings overlaid. All players mode
 * shows everyone's averages as bars. Reads every player's swings, which can mean
 * analyzing a lot of them for the first time, so that happens off the main thread.
 */
class CompareScreen(
    private val root: View,
    private val activity: AppCompatActivity,
    private val selection: Selection,
    onAddPlayer: () -> Unit
) {

    enum class Mode { DIRECT, VS_AVERAGE, ALL_PLAYERS }

    /** What's been picked; held by MainActivity so it survives a theme rebuild. */
    class Selection {
        /** Whose swings: each sensor keeps its own history and its own numbers. */
        var kind = SensorKind.HIP
        var mode = Mode.DIRECT
        /** Null means every club, which only All players mode offers. */
        var club: String? = null
        var playerIds: List<Int> = emptyList()

        // Vs average. Null means the default: active player, latest club, latest day, all of it.
        var soloPlayerId: Int? = null
        var soloClub: String? = null
        var soloDay: Long? = null
        var soloSwingAt: Long? = null
        var lastActiveId = 0
    }

    /** One column of the table and one line on the charts: a player, or a set of swings. */
    private class Column(
        val name: String,
        val initial: String,
        val color: Int,
        val onColor: Int,
        val detail: String,
        val summaries: List<SwingSummary>,
        val curve: SwingCurve?
    )

    private val stats: List<CompareStat>
        get() = if (swingsKind == SensorKind.CLUB) ClubCompareMetric.values().toList() else CompareMetric.values().toList()

    private val overlayStats: List<OverlayStat>
        get() = if (swingsKind == SensorKind.CLUB) ClubOverlayMetric.values().toList() else OverlayMetric.values().toList()

    private val inflater = LayoutInflater.from(activity)
    private val subtitle = root.findViewById<TextView>(R.id.compareSubtitle)
    private val loading = root.findViewById<View>(R.id.compareLoading)
    private val message = root.findViewById<TextView>(R.id.compareMessage)
    private val addPlayerButton = root.findViewById<Button>(R.id.compareAddPlayer)
    private val content = root.findViewById<View>(R.id.compareContent)
    private val modeRow = root.findViewById<View>(R.id.compareModes)
    private val modeButtons = mapOf(
        Mode.DIRECT to root.findViewById<Button>(R.id.compareModeDirect),
        Mode.VS_AVERAGE to root.findViewById<Button>(R.id.compareModeAverage),
        Mode.ALL_PLAYERS to root.findViewById<Button>(R.id.compareModeAll)
    )
    private val clubChips = root.findViewById<ChipGroup>(R.id.compareClubs)
    private val playerLabel = root.findViewById<TextView>(R.id.comparePlayersLabel)
    private val playerRow = root.findViewById<View>(R.id.comparePlayersRow)
    private val sideBySide = root.findViewById<View>(R.id.compareSideBySide)
    private val soloPickers = root.findViewById<View>(R.id.compareSoloPickers)
    private val note = root.findViewById<TextView>(R.id.compareDirectNote)
    private val tableCard = root.findViewById<View>(R.id.compareTableCard)
    private val overlays = root.findViewById<LinearLayout>(R.id.compareOverlays)
    private val allContent = root.findViewById<View>(R.id.compareAll)
    private val sensorButtons = mapOf(
        SensorKind.HIP to root.findViewById<Button>(R.id.compareSensorHip),
        SensorKind.CLUB to root.findViewById<Button>(R.id.compareSensorClub)
    )

    private var players: List<Player> = emptyList()
    private var activeId = 0
    private var roster: PlayerRoster? = null
    /** Parallel to [players]; null until the first load finishes. */
    private var swings: List<List<ComparedSwing>>? = null
    /** Which sensor [swings] came from. */
    private var swingsKind = SensorKind.HIP
    private var loadGeneration = 0

    init {
        addPlayerButton.setOnClickListener { onAddPlayer() }
        modeButtons.forEach { (mode, button) ->
            button.setOnClickListener {
                selection.mode = mode
                bind()
            }
        }
        sensorButtons.forEach { (kind, button) ->
            button.setOnClickListener {
                if (selection.kind == kind) return@setOnClickListener
                selection.kind = kind
                // Clubs and days differ between sensors: start the picks afresh.
                selection.club = null
                selection.playerIds = emptyList()
                clearSoloPicks()
                roster?.let { show(it) }
            }
        }
    }

    /** Call on entering the tab, and when the roster or anyone's swings change. */
    fun show(roster: PlayerRoster) {
        this.roster = roster
        players = roster.players
        activeId = roster.activeId
        // Vs average follows whoever just became the active player.
        if (roster.activeId != selection.lastActiveId) {
            selection.lastActiveId = roster.activeId
            selection.soloPlayerId = null
            clearSoloPicks()
        }
        highlight(sensorButtons, selection.kind)
        val kind = selection.kind
        if (swings == null || swingsKind != kind) {
            loading.visibility = View.VISIBLE
            content.visibility = View.GONE
            message.visibility = View.GONE
            addPlayerButton.visibility = View.GONE
            subtitle.text = "Loading swings…"
        }

        val toLoad = players
        val generation = ++loadGeneration
        Thread {
            val loaded = toLoad.map { player ->
                SwingHistoryStore(activity, player.id, kind).list().mapNotNull { entry ->
                    runCatching {
                        ComparedSwing(entry.club, SwingMetrics.summaryFor(entry), SwingMetrics.curveFor(entry), entry.timestampMillis)
                    }.getOrNull()
                }
            }
            activity.runOnUiThread {
                if (generation == loadGeneration && !activity.isDestroyed) {
                    swings = loaded
                    swingsKind = kind
                    bind()
                }
            }
        }.start()
    }

    private fun clearSoloPicks() {
        selection.soloClub = null
        selection.soloDay = null
        selection.soloSwingAt = null
    }

    private fun bind() {
        val loaded = swings ?: return
        loading.visibility = View.GONE
        val clubs = PlayerComparison.clubs(loaded)
        // On your own, your own average is the only thing to compare against.
        val mode = if (players.size < 2) Mode.VS_AVERAGE else selection.mode

        val nothingYet = clubs.isEmpty()
        val sensor = swingsKind.title.lowercase(Locale.getDefault())
        message.text = if (players.size < 2) {
            "No $sensor swings yet. Record a few to compare them with your average, or add a player."
        } else {
            "No $sensor swings to compare yet. Record a few, then come back."
        }
        message.visibility = if (nothingYet) View.VISIBLE else View.GONE
        addPlayerButton.visibility = if (nothingYet && players.size < 2) View.VISIBLE else View.GONE
        content.visibility = if (nothingYet) View.GONE else View.VISIBLE
        if (nothingYet) {
            subtitle.text = "Nothing recorded yet"
            return
        }

        modeRow.visibility = if (players.size < 2) View.GONE else View.VISIBLE
        highlightSegment(mode)
        sideBySide.visibility = if (mode == Mode.ALL_PLAYERS) View.GONE else View.VISIBLE
        allContent.visibility = if (mode == Mode.ALL_PLAYERS) View.VISIBLE else View.GONE
        soloPickers.visibility = if (mode == Mode.VS_AVERAGE) View.VISIBLE else View.GONE
        note.visibility = View.GONE
        tableCard.visibility = View.VISIBLE

        if (mode == Mode.VS_AVERAGE) {
            bindVsAverage(loaded)
            return
        }
        settleClub(mode, clubs, loaded)
        val options = if (mode == Mode.DIRECT) clubs else listOf<String?>(null) + clubs
        bindClubChips(options, selection.club) { code ->
            selection.club = code
            bind()
        }
        if (mode == Mode.DIRECT) bindDirect(loaded) else bindAllPlayers(loaded)
    }

    private fun highlightSegment(selected: Mode) = highlight(modeButtons, selected)

    private fun <K> highlight(buttons: Map<K, Button>, selected: K) {
        buttons.forEach { (key, button) ->
            val isSelected = key == selected
            button.backgroundTintList = ColorStateList.valueOf(
                if (isSelected) ContextCompat.getColor(activity, R.color.segment_selected) else Color.TRANSPARENT
            )
            button.setTextColor(ContextCompat.getColor(activity, if (isSelected) R.color.ink else R.color.ink_secondary))
        }
    }

    /** Keeps the picked club if it still applies; otherwise starts on the fairest one. */
    private fun settleClub(mode: Mode, clubs: List<String>, loaded: List<List<ComparedSwing>>) {
        val club = selection.club
        val valid = if (club == null) mode == Mode.ALL_PLAYERS else club in clubs
        if (!valid) selection.club = PlayerComparison.startingClub(loaded) ?: clubs.first()
    }

    private fun bindClubChips(options: List<String?>, selected: String?, onPick: (String?) -> Unit) {
        bindChoiceChips(
            clubChips,
            options.map { code -> (code?.let { ClubCatalog.displayName(it) } ?: "All clubs") to { onPick(code) } },
            options.indexOf(selected)
        )
    }

    private fun bindChoiceChips(group: ChipGroup, choices: List<Pair<String, () -> Unit>>, selectedIndex: Int) {
        group.removeAllViews()
        choices.forEachIndexed { i, (label, onPick) ->
            val chip = inflater.inflate(R.layout.item_compare_club_chip, group, false) as Chip
            chip.text = label
            group.addView(chip)
            chip.isChecked = i == selectedIndex
            chip.setOnClickListener { onPick() }
        }
    }

    private fun bindPlayerChips(counts: List<Int>, isPicked: (Player) -> Boolean, onTap: (Player) -> Unit) {
        val group = root.findViewById<ChipGroup>(R.id.comparePlayers)
        group.removeAllViews()
        players.forEachIndexed { i, player ->
            val count = counts[i]
            val chip = inflater.inflate(R.layout.item_compare_club_chip, group, false) as Chip
            chip.text = "${player.name} · $count"
            chip.contentDescription = "${player.name}, $count swings"
            chip.isChipIconVisible = true
            chip.chipIcon = ContextCompat.getDrawable(activity, R.drawable.player_avatar)
            chip.chipIconTint = ColorStateList.valueOf(PlayerColors.fill(activity, player))
            chip.chipIconSize = 12f * activity.resources.displayMetrics.density
            group.addView(chip)
            chip.isChecked = isPicked(player)
            chip.isEnabled = count > 0
            chip.alpha = if (count > 0) 1f else 0.45f
            chip.setOnClickListener { onTap(player) }
        }
    }

    private fun swingCount(count: Int) = if (count == 1) "1 swing" else "$count swings"

    // --- Direct: up to three players, one club ---

    private fun bindDirect(loaded: List<List<ComparedSwing>>) {
        val club = selection.club ?: return
        val clubName = ClubCatalog.displayName(club)
        val perPlayer = loaded.map { PlayerComparison.summaries(it, club) }
        val candidates = players.indices.filter { perPlayer[it].isNotEmpty() }.map { players[it].id }
        selection.playerIds = PlayerComparison.directSelection(
            candidates,
            selection.playerIds.ifEmpty { listOf(activeId) }
        )
        playerLabel.text = "Players · up to ${PlayerComparison.MAX_DIRECT_PLAYERS}"
        playerLabel.visibility = View.VISIBLE
        playerRow.visibility = View.VISIBLE
        bindPlayerChips(perPlayer.map { it.size }, { it.id in selection.playerIds }, { togglePlayer(it.id) })

        val chosen = players.indices.filter { players[it].id in selection.playerIds }
        subtitle.text = clubName + " · " + joinNames(chosen.map { players[it].name })
        if (candidates.size < 2) {
            note.visibility = View.VISIBLE
            note.text = "Only ${chosen.firstOrNull()?.let { players[it].name }} has $clubName swings so far."
        }

        val columns = chosen.map { i ->
            val player = players[i]
            Column(
                player.name, player.initial, PlayerColors.fill(activity, player), PlayerColors.onFill(activity, player),
                swingCount(perPlayer[i].size), perPlayer[i], PlayerComparison.averageCurve(loaded[i], club)
            )
        }
        bindTable(columns) { metric, values -> metric.gapLabel(values) }
        bindOverlays(columns)
    }

    private fun joinNames(names: List<String>) = when (names.size) {
        0, 1 -> names.firstOrNull().orEmpty()
        else -> names.dropLast(1).joinToString(", ") + " vs " + names.last()
    }

    private fun togglePlayer(id: Int) {
        val updated = PlayerComparison.toggled(selection.playerIds, id)
        if (updated == selection.playerIds && id !in selection.playerIds) {
            Toast.makeText(
                activity,
                "Compare up to ${PlayerComparison.MAX_DIRECT_PLAYERS} at a time. Tap a player to take them out first.",
                Toast.LENGTH_SHORT
            ).show()
        }
        selection.playerIds = updated
        bind()
    }

    // --- Vs average: a day or a swing against the player's own average ---

    private fun bindVsAverage(loaded: List<List<ComparedSwing>>) {
        val index = players.indexOfFirst { it.id == (selection.soloPlayerId ?: activeId) }.coerceAtLeast(0)
        val player = players[index]
        val swings = loaded[index]

        playerLabel.text = "Player"
        val manyPlayers = players.size >= 2
        playerLabel.visibility = if (manyPlayers) View.VISIBLE else View.GONE
        playerRow.visibility = if (manyPlayers) View.VISIBLE else View.GONE
        bindPlayerChips(loaded.map { PlayerComparison.summaries(it, null).size }, { it.id == player.id }, {
            selection.soloPlayerId = it.id
            clearSoloPicks()
            bind()
        })

        val clubs = PlayerComparison.clubs(listOf(swings))
        val club = selection.soloClub?.takeIf { it in clubs } ?: PlayerComparison.latestClub(swings)
        if (club == null) {
            // Can only be a player with nothing recorded; the rest of the tab has data.
            bindClubChips(emptyList(), null) {}
            soloPickers.visibility = View.GONE
            tableCard.visibility = View.GONE
            overlays.removeAllViews()
            subtitle.text = "${player.name} · nothing recorded yet"
            return
        }
        bindClubChips(clubs, club) { code ->
            clearSoloPicks()
            selection.soloClub = code
            bind()
        }

        val sessions = PlayerComparison.sessions(swings, club)
        val session = sessions.firstOrNull { it.day == selection.soloDay } ?: sessions.first()
        bindChoiceChips(
            root.findViewById(R.id.compareSessions),
            sessions.map { day ->
                "${dayLabel(day.day)} · ${day.swings.size}" to {
                    selection.soloDay = day.day
                    selection.soloSwingAt = null
                    bind()
                }
            },
            sessions.indexOf(session)
        )

        val single = session.swings.firstOrNull { it.timestampMillis == selection.soloSwingAt }
        bindSessionSwings(session, single)

        val picked = if (single != null) listOf(single) else session.swings
        val others = PlayerComparison.otherSwings(swings, club, picked)
        val pickedName = if (single != null) timeLabel(single.timestampMillis) else dayLabel(session.day)
        val clubName = ClubCatalog.displayName(club)
        subtitle.text = "$clubName · $pickedName vs ${player.name}'s average"
        if (others.isEmpty()) {
            note.visibility = View.VISIBLE
            note.text = "That's all of ${player.name}'s $clubName swings, so there's no average to compare with yet."
        }

        val columns = buildList {
            add(
                Column(
                    pickedName, player.initial, PlayerColors.fill(activity, player), PlayerColors.onFill(activity, player),
                    swingCount(picked.size), PlayerComparison.summaries(picked, club), PlayerComparison.averageCurve(picked, club)
                )
            )
            if (others.isNotEmpty()) {
                add(
                    Column(
                        // A symbol, not "A": that would match anyone named Alex.
                        "Average", "≈", ContextCompat.getColor(activity, R.color.compare_average),
                        ContextCompat.getColor(activity, R.color.surface), swingCount(others.size),
                        PlayerComparison.summaries(others, club), PlayerComparison.averageCurve(others, club)
                    )
                )
            }
        }
        bindTable(columns) { metric, values -> metric.deltaLabel(values.getOrNull(0), values.getOrNull(1)) }
        bindOverlays(columns)
    }

    /** "All 5", then each swing of the day by time. Pointless for a day with one swing. */
    private fun bindSessionSwings(session: SwingSession, single: ComparedSwing?) {
        val row = root.findViewById<View>(R.id.compareSessionSwingsRow)
        row.visibility = if (session.swings.size > 1) View.VISIBLE else View.GONE
        val all: Pair<String, () -> Unit> = "All ${session.swings.size}" to {
            selection.soloSwingAt = null
            bind()
        }
        val each = session.swings.map { swing ->
            timeLabel(swing.timestampMillis) to {
                selection.soloDay = session.day
                selection.soloSwingAt = swing.timestampMillis
                bind()
            }
        }
        bindChoiceChips(
            root.findViewById(R.id.compareSessionSwings),
            listOf(all) + each,
            if (single == null) 0 else session.swings.indexOf(single) + 1
        )
    }

    private fun dayLabel(day: Long): String {
        val today = PlayerComparison.dayOf(System.currentTimeMillis())
        val yesterday = Calendar.getInstance().apply {
            timeInMillis = today
            add(Calendar.DAY_OF_YEAR, -1)
        }.timeInMillis
        return when (day) {
            today -> "Today"
            yesterday -> "Yesterday"
            else -> SimpleDateFormat("MMM d", Locale.getDefault()).format(Date(day))
        }
    }

    private fun timeLabel(millis: Long) = SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(millis))

    // --- Table and charts, shared by Direct and Vs average ---

    /** Numbers side by side: the table twin of the charts below it. */
    private fun bindTable(columns: List<Column>, rowNote: (CompareStat, List<Float?>) -> String?) {
        val header = root.findViewById<LinearLayout>(R.id.compareTableHeader)
        header.removeAllViews()
        columns.forEach { column ->
            val cell = inflater.inflate(R.layout.item_direct_column, header, false)
            cell.findViewById<TextView>(R.id.directColumnAvatar).apply {
                text = column.initial
                backgroundTintList = ColorStateList.valueOf(column.color)
                setTextColor(column.onColor)
            }
            cell.findViewById<TextView>(R.id.directColumnName).text = column.name
            cell.findViewById<TextView>(R.id.directColumnCount).text = column.detail
            header.addView(cell)
        }

        val table = root.findViewById<LinearLayout>(R.id.compareTable)
        table.removeAllViews()
        stats.forEach { metric ->
            val values = columns.map { metric.valueFor(it.summaries) }
            if (values.all { it == null }) return@forEach

            val row = inflater.inflate(R.layout.item_direct_row, table, false)
            row.findViewById<TextView>(R.id.directRowTitle).text = metric.title
            row.findViewById<TextView>(R.id.directRowGap).text = rowNote(metric, values).orEmpty()
            val cells = row.findViewById<LinearLayout>(R.id.directRowValues)
            values.forEach { value -> cells.addView(valueCell(value?.let(metric.format) ?: "—")) }
            table.addView(row)
        }
    }

    private fun valueCell(text: String) = TextView(activity).apply {
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        gravity = Gravity.CENTER
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        setTextColor(ContextCompat.getColor(activity, R.color.ink))
        fontFeatureSettings = "tnum"
    }

    private fun bindOverlays(columns: List<Column>) {
        overlays.removeAllViews()
        overlayStats.forEach { metric ->
            val series = columns.map { column ->
                SwingOverlayChartView.Series(
                    column.name, column.initial, column.color, column.onColor, column.curve?.let { metric.pick(it) }
                )
            }
            // Nobody has this trace (e.g. bend on captures without gravity): no empty card.
            if (series.all { it.values == null }) return@forEach

            val card = inflater.inflate(R.layout.item_compare_overlay, overlays, false)
            card.findViewById<TextView>(R.id.overlayTitle).text = metric.title
            card.findViewById<TextView>(R.id.overlayNote).text = metric.note
            card.findViewById<SwingOverlayChartView>(R.id.overlayChart).apply {
                setSeries(series, metric.unit, metric.axisUnit)
                contentDescription = "${metric.title} through the swing for " +
                    series.joinToString(", ") { it.name } + ". Tap or drag to read values."
            }
            overlays.addView(card)
        }
    }

    // --- All players: everyone, one club or all of them ---

    private fun bindAllPlayers(loaded: List<List<ComparedSwing>>) {
        val club = selection.club
        val perPlayer = loaded.map { PlayerComparison.summaries(it, club) }
        val clubName = club?.let { ClubCatalog.displayName(it) } ?: "All clubs"
        subtitle.text = "$clubName · ${players.size} players"
        root.findViewById<View>(R.id.compareClubNote).visibility = if (club == null) View.VISIBLE else View.GONE
        bindLegend(perPlayer)
        bindMetrics(perPlayer)
    }

    private fun bindLegend(perPlayer: List<List<SwingSummary>>) {
        val legend = root.findViewById<LinearLayout>(R.id.compareLegend)
        legend.removeAllViews()
        players.forEachIndexed { i, player ->
            val row = inflater.inflate(R.layout.item_compare_player, legend, false)
            PlayerColors.applyTo(row.findViewById(R.id.comparePlayerAvatar), player)
            row.findViewById<TextView>(R.id.comparePlayerName).text = player.name
            val count = perPlayer[i].size
            row.findViewById<TextView>(R.id.comparePlayerCount).text = if (count == 0) "No swings" else swingCount(count)
            legend.addView(row)
        }
    }

    private fun bindMetrics(perPlayer: List<List<SwingSummary>>) {
        val metrics = root.findViewById<LinearLayout>(R.id.compareMetrics)
        metrics.removeAllViews()
        stats.forEach { metric ->
            val rows = players.mapIndexed { i, player ->
                val value = metric.valueFor(perPlayer[i])
                CompareBarsView.Row(player.name, PlayerColors.fill(activity, player), value, value?.let(metric.format) ?: "—")
            }
            // Nobody has this one (e.g. bend on captures without gravity): no empty card.
            if (rows.all { it.value == null }) return@forEach

            val card = inflater.inflate(R.layout.item_compare_metric, metrics, false)
            card.findViewById<TextView>(R.id.compareMetricTitle).text = metric.title
            card.findViewById<TextView>(R.id.compareMetricNote).text = metric.note
            card.findViewById<CompareBarsView>(R.id.compareMetricBars).setRows(rows)
            metrics.addView(card)
        }
    }
}
