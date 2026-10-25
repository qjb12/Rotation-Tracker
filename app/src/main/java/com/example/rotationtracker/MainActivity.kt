package com.example.rotationtracker

import android.animation.Animator
import android.animation.ValueAnimator
import android.content.res.Configuration
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.util.Log
import android.util.TypedValue
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.Button
import android.widget.ImageButton
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.doOnLayout
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.chip.Chip
import com.google.android.material.snackbar.Snackbar
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs

class MainActivity : AppCompatActivity() {

    companion object {
        // The device always serves this same fixed AP -- no more BLE handshake to
        // discover it, so these are just hardcoded instead of arriving over BLE.
        private const val HIPSENSOR_SSID = "HipSensor-AP"
        private const val HIPSENSOR_PASS = "your-sensor-password"
        private const val HIPSENSOR_URL = "http://192.168.4.1"
        private const val PEAK_TURN_TOLERANCE_DEG = 1.5f

        // Same order as clubChips.
        private val CLUB_NAMES = listOf("SW", "GW", "PW", "9i", "8i", "7i", "6i", "5i", "4i", "Di", "Hyb", "3w", "Dr")
    }

    private lateinit var mainRoot: View
    private lateinit var statusText: TextView
    private lateinit var statusDot: View
    private lateinit var connectButton: Button
    private lateinit var recordButton: Button
    private lateinit var recordRing: CountdownRingView
    private lateinit var recordHint: TextView
    private lateinit var recordClubPill: TextView
    private lateinit var countdownButtons: List<Button>
    private lateinit var selectedClubText: TextView
    private lateinit var selectedClubName: TextView
    private lateinit var selectedClubStats: TextView
    private lateinit var clubChips: List<Chip>

    private lateinit var greetingDate: TextView
    private lateinit var greetingTitle: TextView
    private lateinit var greetingSubtitle: TextView

    private lateinit var summaryCard: View
    private lateinit var summaryMeta: TextView
    private lateinit var summaryPeakTurn: TextView
    private lateinit var summaryDelta: TextView
    private lateinit var summaryTurnRate: TextView
    private lateinit var summaryDuration: TextView
    private lateinit var summarySamples: TextView

    private lateinit var bottomNav: BottomNavigationView
    private lateinit var captureScreen: View
    private lateinit var historyScreen: View
    private lateinit var historyRecyclerView: RecyclerView
    private lateinit var historyEmptyState: View
    private lateinit var historyOverview: View
    private lateinit var historySubtitle: TextView
    private lateinit var weekCount: TextView
    private lateinit var weekDelta: TextView
    private lateinit var weeklyChart: WeeklyActivityView
    private lateinit var bestTurnValue: TextView
    private lateinit var bestTurnMeta: TextView
    private lateinit var lastSwingValue: TextView
    private lateinit var lastSwingMeta: TextView
    private lateinit var historyAdapter: SwingHistoryAdapter
    private lateinit var historyStore: SwingHistoryStore

    private lateinit var swingStatusText: TextView
    private lateinit var imuTraceView: ImuTraceView
    private lateinit var swingSeekBar: SeekBar
    private lateinit var playPauseButton: ImageButton
    private lateinit var speedButtons: List<Button>
    private lateinit var turnValue: TextView
    private lateinit var pitchValue: TextView
    private lateinit var tiltValue: TextView

    private var selectedClub = "7i"

    /** Lifecycle of joining the sensor's WiFi AP and running an HTTP session against it. */
    private enum class SensorConnectionState {
        DISCONNECTED, JOINING_WIFI, SESSION_ACTIVE, ENDING_SESSION
    }
    private var connectionState = SensorConnectionState.DISCONNECTED

    /** Which stage of a recording the record button/ring is showing. Purely visual. */
    private enum class RecordPhase { IDLE, COUNTDOWN, CALIBRATING, SWING_NOW }
    private var recordPhase = RecordPhase.IDLE
    private var countdownStartedAtMs = 0L
    private var countdownTotalMs = 0L
    private var countdownRemaining = 0

    /** Headline stats for the swing currently loaded in the replay card. */
    private data class SwingSummary(
        val club: String,
        val timestampMillis: Long,
        val peakTurnDeg: Float,
        val peakTurnRateDegPerSec: Float,
        val durationMs: Long,
        val sampleCount: Int,
        /** Average peak turn of this club's *other* swings, or null if this is the first. */
        val clubAveragePeakTurnDeg: Float?
    )
    private var latestSummary: SwingSummary? = null

    private val handler = Handler(Looper.getMainLooper())

    private lateinit var wifiSession: WifiSessionManager
    private var pendingBaseUrl: String? = null

    private var currentSamples: List<ImuSample> = emptyList()
    private var currentMatrices: List<FloatArray> = emptyList()
    private var playbackAnimator: ValueAnimator? = null
    private var playbackSpeed = 0.1f
    private var countdownSeconds = 5
    private var isPlaying = false

    private lateinit var soundPool: SoundPool
    private var swingPingSoundId = 0
    private var swingPingLoaded = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        historyStore = SwingHistoryStore(this)
        wifiSession = WifiSessionManager(this)

        soundPool = SoundPool.Builder()
            .setMaxStreams(1)
            .setAudioAttributes(
                // USAGE_MEDIA instead of USAGE_NOTIFICATION_EVENT -- the notification
                // stream gets muted by ringer/silent/vibrate-mode settings independent
                // of media volume, which is exactly the silent failure mode here: the
                // sound plays successfully (confirmed via streamId from play()) but is
                // inaudible because the device isn't in a ringer mode that allows it.
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            .build()
        soundPool.setOnLoadCompleteListener { _, sampleId, status ->
            swingPingLoaded = status == 0
            Log.d("MainActivity", "swing_ping load complete: sampleId=$sampleId status=$status loaded=$swingPingLoaded")
        }
        swingPingSoundId = soundPool.load(this, R.raw.swing_ping, 1)
        Log.d("MainActivity", "swing_ping load() called, soundId=$swingPingSoundId")

        appliedNightMode = currentNightMode()
        bindUi()
    }

    override fun onResume() {
        super.onResume()
        // The date/greeting and week count can go stale while the app sits in the background.
        updateGreeting()
    }

    /**
     * Inflates the layout and wires every view. Runs once from onCreate, and again
     * from rebuildUiForTheme() when the light/night toggle flips -- MainActivity
     * handles uiMode itself (see manifest) instead of being recreated, because
     * recreation would run onDestroy and drop the live Wi-Fi session.
     */
    private fun bindUi() {
        setContentView(R.layout.activity_main)

        mainRoot = findViewById(R.id.mainRoot)
        statusText = findViewById(R.id.statusText)
        statusDot = findViewById(R.id.statusDot)
        connectButton = findViewById(R.id.connectButton)
        recordButton = findViewById(R.id.recordButton)
        recordRing = findViewById(R.id.recordRing)
        recordHint = findViewById(R.id.recordHint)
        recordClubPill = findViewById(R.id.recordClubPill)
        countdownButtons = listOf(
            findViewById(R.id.countdown3Button),
            findViewById(R.id.countdown5Button),
            findViewById(R.id.countdown8Button)
        )
        selectedClubText = findViewById(R.id.selectedClubText)
        selectedClubName = findViewById(R.id.selectedClubName)
        selectedClubStats = findViewById(R.id.selectedClubStats)

        greetingDate = findViewById(R.id.greetingDate)
        greetingTitle = findViewById(R.id.greetingTitle)
        greetingSubtitle = findViewById(R.id.greetingSubtitle)

        summaryCard = findViewById(R.id.summaryCard)
        summaryMeta = findViewById(R.id.summaryMeta)
        summaryPeakTurn = findViewById(R.id.summaryPeakTurn)
        summaryDelta = findViewById(R.id.summaryDelta)
        summaryTurnRate = findViewById(R.id.summaryTurnRate)
        summaryDuration = findViewById(R.id.summaryDuration)
        summarySamples = findViewById(R.id.summarySamples)

        bottomNav = findViewById(R.id.bottomNav)
        captureScreen = findViewById(R.id.captureScreen)
        historyScreen = findViewById(R.id.historyScreen)
        historyRecyclerView = findViewById(R.id.historyRecyclerView)
        historyEmptyState = findViewById(R.id.historyEmptyState)
        historyOverview = findViewById(R.id.historyOverview)
        historySubtitle = findViewById(R.id.historySubtitle)
        weekCount = findViewById(R.id.weekCount)
        weekDelta = findViewById(R.id.weekDelta)
        weeklyChart = findViewById(R.id.weeklyChart)
        bestTurnValue = findViewById(R.id.bestTurnValue)
        bestTurnMeta = findViewById(R.id.bestTurnMeta)
        lastSwingValue = findViewById(R.id.lastSwingValue)
        lastSwingMeta = findViewById(R.id.lastSwingMeta)

        swingStatusText = findViewById(R.id.swingStatusText)
        imuTraceView = findViewById(R.id.imuTraceView)
        swingSeekBar = findViewById(R.id.swingSeekBar)
        playPauseButton = findViewById(R.id.playPauseButton)
        turnValue = findViewById(R.id.turnValue)
        pitchValue = findViewById(R.id.pitchValue)
        tiltValue = findViewById(R.id.tiltValue)
        speedButtons = listOf(
            findViewById(R.id.speed01Button),
            findViewById(R.id.speed025Button),
            findViewById(R.id.speed05Button),
            findViewById(R.id.speed1Button)
        )

        // Initialize club chips
        clubChips = listOf(
            findViewById(R.id.clubSW),
            findViewById(R.id.clubGW),
            findViewById(R.id.clubPW),
            findViewById(R.id.club9i),
            findViewById(R.id.club8i),
            findViewById(R.id.club7i),
            findViewById(R.id.club6i),
            findViewById(R.id.club5i),
            findViewById(R.id.club4i),
            findViewById(R.id.clubDi),
            findViewById(R.id.clubHyb),
            findViewById(R.id.club3w),
            findViewById(R.id.clubDr)
        )

        // Set up club selection
        setupClubSelection()
        setupSwingReplayControls()
        setupCountdownControls()
        setupBottomNav()
        setupHistoryScreen()
        updateGreeting()
        setConnectionState(connectionState)
        applyRecordPhaseVisuals()
        renderSummary()

        // One button drives the whole lifecycle -- tap to join the sensor's WiFi AP
        // and start a session, tap again to end it. Mid-transition states disable
        // the button (see setConnectionState) since there's no meaningful action
        // while a join/end request is already in flight.
        connectButton.setOnClickListener {
            when (connectionState) {
                SensorConnectionState.DISCONNECTED -> connectToSensor()
                SensorConnectionState.SESSION_ACTIVE -> endSessionOverHttp()
                else -> {}
            }
        }

        recordButton.setOnClickListener {
            requestSwingDump()
        }

        recordButton.setOnLongClickListener {
            loadSampleSwingFromAssets()
            true
        }

        findViewById<ImageButton>(R.id.themeToggleButton).setOnClickListener {
            ThemePrefs.toggle(this)
        }
    }

    // --- Light / night theme ---

    private var appliedNightMode = Configuration.UI_MODE_NIGHT_NO

    private fun currentNightMode() = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Compare against resources (not newConfig): AppCompat has already applied the
        // app's own light/night choice there, overriding whatever the system reported.
        val nightMode = currentNightMode()
        if (nightMode != appliedNightMode) {
            appliedNightMode = nightMode
            rebuildUiForTheme()
        }
    }

    /** Re-inflates with the new theme's colors, then puts every piece of on-screen state back. */
    private fun rebuildUiForTheme() {
        val wasPlaying = isPlaying
        pausePlayback()
        val recordEnabled = recordButton.isEnabled
        val swingStatus = swingStatusText.text
        val seekMax = swingSeekBar.max
        val seekProgress = swingSeekBar.progress
        val showingHistory = historyScreen.visibility == View.VISIBLE
        val captureScrollY = captureScreen.scrollY

        // bindUi() also re-applies connection state, record phase and the summary card.
        bindUi()
        applySystemBarColors()

        clubChips.forEachIndexed { index, chip -> chip.isChecked = CLUB_NAMES[index] == selectedClub }
        // Restored after setConnectionState, which would otherwise re-enable it mid-countdown/capture.
        recordButton.isEnabled = recordEnabled

        if (currentSamples.isNotEmpty()) imuTraceView.setTrace(currentSamples, currentMatrices)
        swingStatusText.text = swingStatus
        swingSeekBar.max = seekMax
        swingSeekBar.progress = seekProgress
        if (currentSamples.isNotEmpty()) seekTo(seekProgress.toLong())

        if (showingHistory) {
            bottomNav.selectedItemId = R.id.navHistory
        } else {
            captureScreen.post { captureScreen.scrollTo(0, captureScrollY) }
        }
        if (wasPlaying) playFromCurrent()
    }

    /** The window's bar colors come from the theme only at launch, so refresh them by hand. */
    private fun applySystemBarColors() {
        val page = ContextCompat.getColor(this, R.color.page)
        window.setBackgroundDrawable(ColorDrawable(page))
        window.statusBarColor = page
        window.navigationBarColor = page
        val lightBars = resources.getBoolean(R.bool.light_system_bars)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = lightBars
            isAppearanceLightNavigationBars = lightBars
        }
    }

    private fun color(resId: Int) = ContextCompat.getColor(this, resId)

    private fun dp(value: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)

    // --- Greeting ---

    private fun updateGreeting() {
        if (!::greetingTitle.isInitialized) return
        val now = Calendar.getInstance()
        greetingDate.text = SimpleDateFormat("EEEE · MMM d", Locale.getDefault()).format(now.time)
        greetingTitle.text = when (now.get(Calendar.HOUR_OF_DAY)) {
            in 5..11 -> "Good morning"
            in 12..16 -> "Good afternoon"
            else -> "Good evening"
        }
        val weekSwings = dailyCounts(historyStore.list(), now).sum()
        greetingSubtitle.text = when (weekSwings) {
            0 -> "No swings logged in the last 7 days"
            1 -> "1 swing logged in the last 7 days"
            else -> "$weekSwings swings logged in the last 7 days"
        }
    }

    // --- Navigation ---

    private fun setupBottomNav() {
        bottomNav.setOnItemSelectedListener { item ->
            when (item.itemId) {
                R.id.navCapture -> { showCaptureScreen(); true }
                R.id.navHistory -> { showHistoryScreen(); true }
                else -> false
            }
        }
    }

    private fun showCaptureScreen() {
        captureScreen.visibility = View.VISIBLE
        historyScreen.visibility = View.GONE
    }

    private fun showHistoryScreen() {
        captureScreen.visibility = View.GONE
        historyScreen.visibility = View.VISIBLE
        refreshHistoryList()
    }

    // --- History ---

    // Clubs the user has explicitly collapsed in the history list -- absence here
    // means expanded, so every club's group starts open by default.
    private val collapsedClubs = mutableSetOf<String>()

    private fun setupHistoryScreen() {
        historyAdapter = SwingHistoryAdapter(
            onHeaderClick = { club ->
                if (!collapsedClubs.add(club)) collapsedClubs.remove(club)
                refreshHistoryList()
            },
            onItemClick = { entry ->
                val raw = entry.file.readText()
                loadSwing(raw, entry.club, saveToHistory = false, sourceEntry = entry)
                bottomNav.selectedItemId = R.id.navCapture
            },
            onDeleteClick = { entry -> deleteWithUndo(entry) },
            onAvgTurnClick = { club ->
                startActivity(SwingProgressionActivity.intentFor(this, club))
            }
        )
        historyRecyclerView.layoutManager = LinearLayoutManager(this)
        historyRecyclerView.adapter = historyAdapter
    }

    private fun deleteWithUndo(entry: SwingHistoryEntry) {
        val raw = runCatching { entry.file.readText() }.getOrNull()
        historyStore.delete(entry)
        onHistoryChanged()

        val snackbar = Snackbar.make(mainRoot, "Swing deleted", Snackbar.LENGTH_LONG)
            .setAnchorView(bottomNav)
            .setBackgroundTint(color(R.color.ink))
            .setTextColor(color(R.color.on_ink))
            .setActionTextColor(color(R.color.inverse_accent))
        if (raw != null) {
            snackbar.setAction("Undo") {
                historyStore.restore(entry, raw)
                onHistoryChanged()
            }
        }
        snackbar.show()
    }

    private fun onHistoryChanged() {
        if (historyScreen.visibility == View.VISIBLE) refreshHistoryList()
        updateGreeting()
        updateClubDisplay()
    }

    private fun refreshHistoryList() {
        val entries = historyStore.list()

        // Group by club, most-recently-swung club first -- each becomes one card
        // with its own swings nested inside, collapsed/expanded per collapsedClubs.
        val groups = entries.groupBy { it.club }
            .entries
            .sortedByDescending { (_, group) -> group.maxOf { it.timestampMillis } }
            .map { (club, group) ->
                val chronologicalTurns = group.sortedBy { it.timestampMillis }.map { SwingMetrics.peakTurnDeg(it) }
                ClubGroup(
                    club = club,
                    entries = group,
                    expanded = club !in collapsedClubs,
                    averagePeakTurnDeg = chronologicalTurns.average().toFloat(),
                    bestPeakTurnDeg = chronologicalTurns.max(),
                    peakTurnTrend = chronologicalTurns.takeLast(12)
                )
            }

        historyAdapter.submitList(groups)
        val isEmpty = entries.isEmpty()
        historyEmptyState.visibility = if (isEmpty) View.VISIBLE else View.GONE
        historyOverview.visibility = if (isEmpty) View.GONE else View.VISIBLE
        historyRecyclerView.visibility = if (isEmpty) View.GONE else View.VISIBLE

        val swingWord = if (entries.size == 1) "swing" else "swings"
        val clubWord = if (groups.size == 1) "club" else "clubs"
        historySubtitle.text = if (isEmpty) "Nothing recorded yet" else "${entries.size} $swingWord across ${groups.size} $clubWord"

        if (!isEmpty) bindHistoryOverview(entries)
    }

    private fun bindHistoryOverview(entries: List<SwingHistoryEntry>) {
        val now = Calendar.getInstance()
        val counts = dailyCounts(entries, now)
        val dayLetter = SimpleDateFormat("EEEEE", Locale.getDefault())
        val labels = Array(7) { i ->
            val day = (now.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, i - 6) }
            dayLetter.format(day.time)
        }
        weeklyChart.setData(counts, labels)

        val thisWeek = counts.sum()
        weekCount.text = thisWeek.toString()
        val previousWeek = countInWindow(entries, startOfDay(now, -13), startOfDay(now, -6))
        val diff = thisWeek - previousWeek
        weekDelta.text = when {
            diff > 0 -> "▲ $diff vs previous 7 days"
            diff < 0 -> "▼ ${-diff} vs previous 7 days"
            else -> "Same as previous 7 days"
        }

        val best = entries.maxBy { SwingMetrics.peakTurnDeg(it) }
        bestTurnValue.text = String.format("%.0f°", SwingMetrics.peakTurnDeg(best))
        bestTurnMeta.text = "${ClubCatalog.displayName(best.club)} · ${SimpleDateFormat("MMM d", Locale.getDefault()).format(Date(best.timestampMillis))}"

        val last = entries.maxBy { it.timestampMillis }
        lastSwingValue.text = relativeDay(last.timestampMillis, now)
        lastSwingMeta.text = "${SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(last.timestampMillis))} · ${ClubCatalog.displayName(last.club)}"
    }

    /** Swings per calendar day for the last 7 days, oldest first, today last. */
    private fun dailyCounts(entries: List<SwingHistoryEntry>, now: Calendar): IntArray =
        IntArray(7) { i -> countInWindow(entries, startOfDay(now, i - 6), startOfDay(now, i - 5)) }

    private fun countInWindow(entries: List<SwingHistoryEntry>, fromMillis: Long, untilMillis: Long) =
        entries.count { it.timestampMillis in fromMillis until untilMillis }

    /** Local midnight, [dayOffset] days from today (DST-safe via Calendar). */
    private fun startOfDay(now: Calendar, dayOffset: Int): Long =
        (now.clone() as Calendar).apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            add(Calendar.DAY_OF_YEAR, dayOffset)
        }.timeInMillis

    private fun relativeDay(timestampMillis: Long, now: Calendar): String = when {
        timestampMillis >= startOfDay(now, 0) -> "Today"
        timestampMillis >= startOfDay(now, -1) -> "Yesterday"
        else -> SimpleDateFormat("MMM d", Locale.getDefault()).format(Date(timestampMillis))
    }

    // --- Club selection ---

    private fun setupClubSelection() {
        clubChips.forEachIndexed { index, chip ->
            val clubName = CLUB_NAMES[index]
            chip.setOnClickListener {
                selectClub(clubName, chip)
            }
        }

        // Set initial selection (7i is already checked in the layout)
        updateClubDisplay()
    }

    private fun selectClub(clubName: String, selectedChip: Chip) {
        // Chip color feedback comes from the checked-state ColorStateLists in
        // ClubChip's style -- toggling isChecked is all that's needed here.
        clubChips.forEach { chip -> chip.isChecked = (chip === selectedChip) }

        selectedClub = clubName
        updateClubDisplay()
    }

    private fun updateClubDisplay() {
        val name = ClubCatalog.displayName(selectedClub)
        selectedClubText.text = selectedClub
        selectedClubName.text = name
        recordClubPill.text = name

        val clubTurns = historyStore.list().filter { it.club == selectedClub }.map { SwingMetrics.peakTurnDeg(it) }
        selectedClubStats.text = when (clubTurns.size) {
            0 -> "No swings with this club yet"
            1 -> String.format("1 swing · peak turn %.0f°", clubTurns.first())
            else -> String.format("%d swings · avg peak turn %.0f°", clubTurns.size, clubTurns.average())
        }
    }

    // --- Get-ready countdown selector ---

    private fun setupCountdownControls() {
        val durations = listOf(3, 5, 8)
        countdownButtons.forEachIndexed { index, button ->
            button.setOnClickListener {
                countdownSeconds = durations[index]
                highlightCountdownButton(button)
            }
        }
        // 5s by default (matches the layout); a theme rebuild re-highlights the current pick.
        highlightCountdownButton(countdownButtons[durations.indexOf(countdownSeconds)])
    }

    private fun highlightCountdownButton(selected: Button) = highlightSegment(countdownButtons, selected)

    /** Segmented-control look: the selected option is a raised chip inside the track. */
    private fun highlightSegment(buttons: List<Button>, selected: Button) {
        val selectedBg = color(R.color.segment_selected)
        val unselectedBg = android.graphics.Color.TRANSPARENT
        val selectedText = color(R.color.ink)
        val unselectedText = color(R.color.ink_secondary)
        buttons.forEach { button ->
            val isSelected = button === selected
            button.setBackgroundTintList(
                android.content.res.ColorStateList.valueOf(if (isSelected) selectedBg else unselectedBg)
            )
            button.setTextColor(if (isSelected) selectedText else unselectedText)
        }
    }

    // --- Swing capture & replay ---

    private fun setupSwingReplayControls() {
        val speeds = listOf(0.1f, 0.25f, 0.5f, 1f)

        speedButtons.forEachIndexed { index, button ->
            button.setOnClickListener {
                playbackSpeed = speeds[index]
                highlightSpeedButton(button)
                if (isPlaying) playFromCurrent()
            }
        }
        highlightSpeedButton(speedButtons[speeds.indexOf(playbackSpeed)])

        playPauseButton.setOnClickListener {
            if (isPlaying) pausePlayback() else playFromCurrent()
        }

        swingSeekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) seekTo(progress.toLong())
            }

            override fun onStartTrackingTouch(seekBar: SeekBar) {
                pausePlayback()
            }

            override fun onStopTrackingTouch(seekBar: SeekBar) {}
        })
    }

    private fun seekTo(tMs: Long) {
        imuTraceView.seekTo(tMs)
        // currentEulerDeg() returns [roll (about X), pitch (about Y), yaw (about Z)].
        // The belt's plane is XZ with Y as its vertical/normal axis, so for THIS
        // model: turn = rotation about Y, hip pitch = rotation about X, lateral tilt =
        // rotation about Z -- not the same order as the underlying roll/pitch/yaw names.
        val angles = imuTraceView.currentEulerDeg()
        turnValue.text = String.format("%.1f°", angles[1])
        pitchValue.text = String.format("%.1f°", angles[0])
        tiltValue.text = String.format("%.1f°", angles[2])

        // Highlight the deepest part of the backswing -- the moment turn is at its
        // most positive -- by bolding all three readouts together, within a small
        // tolerance window so it's not relying on landing on the exact peak sample.
        val atPeakBackswing = angles[1] >= imuTraceView.peakTurnDeg() - PEAK_TURN_TOLERANCE_DEG
        val style = if (atPeakBackswing) Typeface.BOLD else Typeface.NORMAL
        turnValue.setTypeface(turnValue.typeface, style)
        pitchValue.setTypeface(pitchValue.typeface, style)
        tiltValue.setTypeface(tiltValue.typeface, style)
    }

    private fun highlightSpeedButton(selected: Button) = highlightSegment(speedButtons, selected)

    private fun requestSwingDump() {
        if (connectionState != SensorConnectionState.SESSION_ACTIVE || pendingBaseUrl == null) {
            Toast.makeText(this, "Wi-Fi session not active yet", Toast.LENGTH_SHORT).show()
            return
        }

        // Give the golfer time to get into address position before anything happens --
        // calibrating immediately would zero the baseline against whatever pose they're
        // in at the moment they tapped the button, not their actual setup.
        recordButton.isEnabled = false
        countdownStartedAtMs = SystemClock.uptimeMillis()
        countdownTotalMs = countdownSeconds * 1000L
        countdownRemaining = countdownSeconds
        setRecordPhase(RecordPhase.COUNTDOWN)
        runCountdown(countdownSeconds)
    }

    private fun runCountdown(secondsRemaining: Int) {
        if (secondsRemaining > 0) {
            swingStatusText.text = "Get ready... $secondsRemaining"
            countdownRemaining = secondsRemaining
            showRecordButtonLabel(secondsRemaining.toString(), 48f)
            vibrate(60)
            handler.postDelayed({ runCountdown(secondsRemaining - 1) }, 1000)
        } else {
            calibrateThenRecord()
        }
    }

    private fun endpointUrl(base: String, path: String) = base.trimEnd('/') + path

    /** Calibrate and capture are plain HTTP GETs against the session's base URL. */
    private fun calibrateThenRecord() {
        val base = pendingBaseUrl
        if (base == null) {
            recordButton.isEnabled = true
            setRecordPhase(RecordPhase.IDLE)
            return
        }
        swingStatusText.text = "Calibrating..."
        setRecordPhase(RecordPhase.CALIBRATING)
        wifiSession.get(endpointUrl(base, "/calibrate")) { response ->
            if (response != null) {
                startCapture(base)
            } else {
                runOnUiThread {
                    Toast.makeText(this, "Calibration request failed", Toast.LENGTH_SHORT).show()
                    swingStatusText.text = "Calibration failed"
                    recordButton.isEnabled = true
                    setRecordPhase(RecordPhase.IDLE)
                }
            }
        }
    }

    /** /capture blocks device-side for the whole capture window, then returns the CSV body. */
    private fun startCapture(base: String) {
        runOnUiThread {
            swingStatusText.text = "Swing now!"
            setRecordPhase(RecordPhase.SWING_NOW)
            vibrateSwingCue()
            playSwingPing()
        }
        wifiSession.get(endpointUrl(base, "/capture")) { csv ->
            if (csv != null) {
                onDumpReceived(csv)
            } else {
                runOnUiThread {
                    Toast.makeText(this, "Capture request failed", Toast.LENGTH_SHORT).show()
                    swingStatusText.text = "Capture failed"
                    recordButton.isEnabled = true
                    setRecordPhase(RecordPhase.IDLE)
                }
            }
        }
    }

    // --- Record button / ring visuals ---

    private fun setRecordPhase(phase: RecordPhase) {
        recordPhase = phase
        applyRecordPhaseVisuals()
    }

    /** Renders the current phase onto the (possibly freshly inflated) ring, button and hint. */
    private fun applyRecordPhaseVisuals() {
        when (recordPhase) {
            RecordPhase.IDLE -> {
                recordRing.reset()
                showRecordButtonLabel("Record", 17f)
            }
            RecordPhase.COUNTDOWN -> {
                val elapsed = (SystemClock.uptimeMillis() - countdownStartedAtMs).coerceIn(0, countdownTotalMs)
                val fraction = if (countdownTotalMs > 0) elapsed / countdownTotalMs.toFloat() else 1f
                recordRing.startCountdown(countdownTotalMs - elapsed, fraction)
                showRecordButtonLabel(countdownRemaining.toString(), 48f)
            }
            RecordPhase.CALIBRATING -> {
                recordRing.showActive()
                showRecordButtonLabel("Hold still", 17f)
            }
            RecordPhase.SWING_NOW -> {
                recordRing.showActive()
                showRecordButtonLabel("Swing!", 24f)
            }
        }
        updateRecordHint()
    }

    private fun showRecordButtonLabel(label: String, sizeSp: Float) {
        recordButton.text = label
        recordButton.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
    }

    private fun updateRecordHint() {
        recordHint.text = when (recordPhase) {
            RecordPhase.COUNTDOWN -> "Get set at address…"
            RecordPhase.CALIBRATING -> "Calibrating — hold your address position"
            RecordPhase.SWING_NOW -> "Recording — swing now"
            RecordPhase.IDLE -> when (connectionState) {
                SensorConnectionState.DISCONNECTED -> "Connect your sensor to start recording"
                SensorConnectionState.JOINING_WIFI -> "Joining $HIPSENSOR_SSID…"
                SensorConnectionState.SESSION_ACTIVE -> "Tap to calibrate, then swing"
                SensorConnectionState.ENDING_SESSION -> "Ending session…"
            }
        }
    }

    /**
     * Drives the sensor tile + connectButton + recordButton together from one source
     * of truth, since every transition in this lifecycle touches all of them. Safe to
     * call from a background thread (WifiSessionManager callbacks aren't on main).
     */
    private fun setConnectionState(state: SensorConnectionState) {
        connectionState = state
        runOnUiThread {
            val (label, colorRes) = when (state) {
                SensorConnectionState.DISCONNECTED -> "Not connected" to R.color.status_off
                SensorConnectionState.JOINING_WIFI -> "Joining $HIPSENSOR_SSID…" to R.color.status_pending
                SensorConnectionState.SESSION_ACTIVE -> "Connected · $HIPSENSOR_SSID" to R.color.status_ok
                SensorConnectionState.ENDING_SESSION -> "Ending session…" to R.color.status_pending
            }
            statusText.text = label
            (statusDot.background.mutate() as? GradientDrawable)?.setColor(color(colorRes))

            connectButton.text = when (state) {
                SensorConnectionState.DISCONNECTED -> "Connect sensor"
                SensorConnectionState.JOINING_WIFI -> "Connecting…"
                SensorConnectionState.SESSION_ACTIVE -> "End session"
                SensorConnectionState.ENDING_SESSION -> "Ending…"
            }
            connectButton.isEnabled =
                state == SensorConnectionState.DISCONNECTED || state == SensorConnectionState.SESSION_ACTIVE

            recordButton.isEnabled = state == SensorConnectionState.SESSION_ACTIVE
            recordRing.setArmed(state == SensorConnectionState.SESSION_ACTIVE)
            updateRecordHint()
        }
    }

    /** No more BLE handshake -- the AP's credentials are fixed, so just join directly. */
    private fun connectToSensor() {
        pendingBaseUrl = HIPSENSOR_URL
        setConnectionState(SensorConnectionState.JOINING_WIFI)
        wifiSession.connect(
            ssid = HIPSENSOR_SSID,
            pass = HIPSENSOR_PASS,
            onConnected = { setConnectionState(SensorConnectionState.SESSION_ACTIVE) },
            onFailed = {
                pendingBaseUrl = null
                setConnectionState(SensorConnectionState.DISCONNECTED)
                runOnUiThread {
                    Toast.makeText(this, "Couldn't join $HIPSENSOR_SSID", Toast.LENGTH_SHORT).show()
                }
            }
        )
    }

    /**
     * /end tells the device to reboot back into BLE/idle mode. ESP.restart() can
     * sever the TCP connection before the HTTP response is fully flushed, so a
     * failed GET here doesn't necessarily mean anything went wrong -- either way,
     * the device is resetting and the app should drop back to DISCONNECTED.
     */
    private fun endSessionOverHttp() {
        val base = pendingBaseUrl
        if (base == null) {
            setConnectionState(SensorConnectionState.DISCONNECTED)
            return
        }
        setConnectionState(SensorConnectionState.ENDING_SESSION)
        wifiSession.get(endpointUrl(base, "/end")) {
            wifiSession.disconnect()
            pendingBaseUrl = null
            setConnectionState(SensorConnectionState.DISCONNECTED)
        }
    }

    private fun getVibrator(): Vibrator {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (getSystemService(VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(VIBRATOR_SERVICE) as Vibrator
        }
    }

    private fun vibrate(durationMs: Long) {
        getVibrator().vibrate(VibrationEffect.createOneShot(durationMs, 255))
    }

    /**
     * The "swing now!" cue needs to read as far more urgent than the countdown
     * ticks, but amplitude is already maxed at 255 (createOneShot's ceiling) --
     * there's no "harder" to ask the motor for. A rapid burst of sharp pulses at
     * that same max amplitude reads as much more intense than one continuous buzz
     * of equal length, since each restart re-triggers the motor's strongest initial
     * kick instead of settling into steady-state.
     */
    private fun vibrateSwingCue() {
        val timings = longArrayOf(0, 90, 50, 90, 50, 90, 50, 90, 50, 90)
        val amplitudes = intArrayOf(0, 255, 0, 255, 0, 255, 0, 255, 0, 255)
        getVibrator().vibrate(VibrationEffect.createWaveform(timings, amplitudes, -1))
    }

    /**
     * A short audible "ping" alongside the swing-cue vibration -- useful since the
     * phone may not be on/near the body at this point (set down to get into address
     * position) where a vibration alone wouldn't be felt. SoundPool is preloaded in
     * onCreate so it's ready well before this fires (the get-ready countdown always
     * runs first); if it somehow isn't loaded yet, this silently does nothing rather
     * than blocking on it -- the vibration cue still gets through either way.
     */
    private fun playSwingPing() {
        Log.d("MainActivity", "playSwingPing: loaded=$swingPingLoaded soundId=$swingPingSoundId")
        if (swingPingLoaded) {
            val streamId = soundPool.play(swingPingSoundId, 1f, 1f, 1, 0, 1f)
            Log.d("MainActivity", "playSwingPing: soundPool.play returned streamId=$streamId")
        }
    }

    /** Debug aid: replay the bundled sample CSV without needing real hardware. */
    private fun loadSampleSwingFromAssets() {
        try {
            val raw = assets.open("sample_swing.csv").bufferedReader().readText()
            onDumpReceived(raw)
            Toast.makeText(this, "Loaded sample swing", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Couldn't load sample swing: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun onDumpReceived(raw: String) {
        loadSwing(raw, selectedClub, saveToHistory = true)
    }

    private fun loadSwing(raw: String, club: String, saveToHistory: Boolean, sourceEntry: SwingHistoryEntry? = null) {
        Log.d("MainActivity", "dump received: ${raw.length} chars")
        Log.d("MainActivity", "first 300 chars: ${raw.take(300)}")
        Log.d("Parser", "raw length=${raw.length}, total lines=${raw.lineSequence().count()}, " +
            "first 3 lines:\n" + raw.lineSequence().take(3).joinToString("\n") +
            "\n...last 3 lines:\n" + raw.lineSequence().toList().takeLast(3).joinToString("\n"))
        val samples = swapXAndYAxes(ImuCsvParser.parse(raw))
        Log.d("MainActivity", "parsed ${samples.size} samples")
        val matrices = OrientationEstimator.estimate(samples)
        if (samples.isNotEmpty()) {
            val mags = samples.map { kotlin.math.sqrt(it.ax * it.ax + it.ay * it.ay + it.az * it.az) }
            val startAngles = OrientationEstimator.eulerAnglesDeg(matrices.first())
            val endAngles = OrientationEstimator.eulerAnglesDeg(matrices.last())
            Log.d(
                "MainActivity",
                "accel mag range: ${mags.min()} to ${mags.max()} m/s^2 (1g=9.81); " +
                    "roll/pitch/yaw start=${startAngles.toList()} end=${endAngles.toList()}"
            )
        }

        val savedEntry = if (saveToHistory && samples.isNotEmpty()) {
            historyStore.save(raw, club, samples.last().tMs, samples.size)
        } else {
            null
        }
        // Computed here, off the main thread for live captures (this runs on the
        // Wi-Fi callback thread), since the club average may parse other history files.
        val summary = if (samples.isEmpty()) null else buildSummary(club, samples, matrices, savedEntry ?: sourceEntry)

        runOnUiThread {
            pausePlayback()
            currentSamples = samples
            currentMatrices = matrices
            imuTraceView.setTrace(samples, matrices)
            if (connectionState == SensorConnectionState.SESSION_ACTIVE) recordButton.isEnabled = true
            setRecordPhase(RecordPhase.IDLE)

            latestSummary = summary
            renderSummary()
            if (savedEntry != null) onHistoryChanged()

            if (samples.isEmpty()) {
                swingStatusText.text = "No samples parsed"
                swingSeekBar.max = 1
                swingSeekBar.progress = 0
                seekTo(0)
                return@runOnUiThread
            }

            val durationMs = imuTraceView.totalDurationMs()
            swingStatusText.text = String.format("%.1fs · %d samples", durationMs / 1000f, samples.size)
            swingSeekBar.max = durationMs.toInt().coerceAtLeast(1)
            swingSeekBar.progress = 0
            seekTo(0)
            playFromCurrent()
            scrollToResults()
        }
    }

    private fun buildSummary(
        club: String,
        samples: List<ImuSample>,
        matrices: List<FloatArray>,
        entry: SwingHistoryEntry?
    ): SwingSummary {
        val otherTurns = historyStore.list()
            .filter { it.club == club && it.file.path != entry?.file?.path }
            .map { SwingMetrics.peakTurnDeg(it) }
        return SwingSummary(
            club = club,
            timestampMillis = entry?.timestampMillis ?: System.currentTimeMillis(),
            // Same definition as ImuTraceView.peakTurnDeg(): the highest turn angle in the swing.
            peakTurnDeg = matrices.maxOf { OrientationEstimator.eulerAnglesDeg(it)[1] },
            peakTurnRateDegPerSec = SwingMetrics.peakTurnRateDegPerSec(samples),
            durationMs = samples.last().tMs,
            sampleCount = samples.size,
            clubAveragePeakTurnDeg = if (otherTurns.isEmpty()) null else otherTurns.average().toFloat()
        )
    }

    private fun renderSummary() {
        val summary = latestSummary
        summaryCard.visibility = if (summary == null) View.GONE else View.VISIBLE
        if (summary == null) return

        val clubName = ClubCatalog.displayName(summary.club)
        val now = Calendar.getInstance()
        val timeFormat = if (summary.timestampMillis >= startOfDay(now, 0)) "h:mm a" else "MMM d, h:mm a"
        summaryMeta.text = "$clubName · ${SimpleDateFormat(timeFormat, Locale.getDefault()).format(Date(summary.timestampMillis))}"
        summaryPeakTurn.text = String.format("%.0f°", summary.peakTurnDeg)

        // Neutral styling on purpose: more turn isn't automatically better.
        val avg = summary.clubAveragePeakTurnDeg
        summaryDelta.text = when {
            avg == null -> "First $clubName swing"
            abs(summary.peakTurnDeg - avg) < 0.5f -> "Right on your $clubName avg"
            summary.peakTurnDeg > avg -> String.format("▲ %.1f° vs %s avg", summary.peakTurnDeg - avg, clubName)
            else -> String.format("▼ %.1f° vs %s avg", avg - summary.peakTurnDeg, clubName)
        }

        summaryTurnRate.text = valueWithUnit(String.format("%.0f", summary.peakTurnRateDegPerSec), "°/s")
        summaryDuration.text = valueWithUnit(String.format("%.1f", summary.durationMs / 1000f), "s")
        summarySamples.text = summary.sampleCount.toString()
    }

    /** "512 °/s" with the unit smaller and quieter than the number. */
    private fun valueWithUnit(value: String, unit: String): CharSequence {
        val builder = SpannableStringBuilder(value).append(" ").append(unit)
        val start = value.length + 1
        builder.setSpan(RelativeSizeSpan(0.6f), start, builder.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        builder.setSpan(ForegroundColorSpan(color(R.color.ink_secondary)), start, builder.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return builder
    }

    /** After a swing loads, bring its results into view. */
    private fun scrollToResults() {
        summaryCard.doOnLayout { card ->
            (captureScreen as? android.widget.ScrollView)?.smoothScrollTo(0, (card.top - dp(12f)).toInt().coerceAtLeast(0))
        }
    }

    private fun playFromCurrent() {
        val total = imuTraceView.totalDurationMs()
        if (total <= 0 || currentSamples.isEmpty()) return

        val startMs = swingSeekBar.progress.coerceIn(0, total.toInt())
        playbackAnimator?.cancel()

        val animator = ValueAnimator.ofInt(startMs, total.toInt())
        animator.duration = (((total - startMs) / playbackSpeed).toLong()).coerceAtLeast(1)
        animator.interpolator = LinearInterpolator()
        animator.addUpdateListener { anim ->
            val t = anim.animatedValue as Int
            swingSeekBar.progress = t
            seekTo(t.toLong())
        }
        animator.addListener(object : Animator.AnimatorListener {
            override fun onAnimationStart(animation: Animator) {}
            override fun onAnimationEnd(animation: Animator) {
                isPlaying = false
                playPauseButton.setImageResource(android.R.drawable.ic_media_play)
            }
            override fun onAnimationCancel(animation: Animator) {}
            override fun onAnimationRepeat(animation: Animator) {}
        })
        animator.start()

        playbackAnimator = animator
        isPlaying = true
        playPauseButton.setImageResource(android.R.drawable.ic_media_pause)
    }

    private fun pausePlayback() {
        playbackAnimator?.cancel()
        playbackAnimator = null
        isPlaying = false
        playPauseButton.setImageResource(android.R.drawable.ic_media_play)
    }

    override fun onDestroy() {
        super.onDestroy()
        pausePlayback()
        wifiSession.disconnect()
        soundPool.release()
    }
}
