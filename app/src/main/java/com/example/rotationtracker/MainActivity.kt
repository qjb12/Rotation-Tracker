package com.example.rotationtracker

import android.animation.Animator
import android.animation.ValueAnimator
import android.graphics.Typeface
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.Button
import android.widget.ImageButton
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.chip.Chip

class MainActivity : AppCompatActivity() {

    companion object {
        // The device always serves this same fixed AP -- no more BLE handshake to
        // discover it, so these are just hardcoded instead of arriving over BLE.
        private const val HIPSENSOR_SSID = "HipSensor-AP"
        private const val HIPSENSOR_PASS = "your-sensor-password"
        private const val HIPSENSOR_URL = "http://192.168.4.1"
        private const val PEAK_TURN_TOLERANCE_DEG = 1.5f
    }

    private lateinit var statusText: TextView
    private lateinit var connectButton: Button
    private lateinit var recordButton: Button
    private lateinit var countdownButtons: List<Button>
    private lateinit var selectedClubText: TextView
    private lateinit var clubChips: List<Chip>

    private lateinit var bottomNav: BottomNavigationView
    private lateinit var captureScreen: View
    private lateinit var historyScreen: View
    private lateinit var historyRecyclerView: RecyclerView
    private lateinit var historyEmptyText: TextView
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

    private val handler = Handler(Looper.getMainLooper())

    private lateinit var wifiSession: WifiSessionManager
    private var pendingBaseUrl: String? = null

    private var currentSamples: List<ImuSample> = emptyList()
    private var playbackAnimator: ValueAnimator? = null
    private var playbackSpeed = 0.1f
    private var countdownSeconds = 5
    private var isPlaying = false

    private lateinit var soundPool: SoundPool
    private var swingPingSoundId = 0
    private var swingPingLoaded = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        statusText = findViewById(R.id.statusText)
        connectButton = findViewById(R.id.connectButton)
        recordButton = findViewById(R.id.recordButton)
        countdownButtons = listOf(
            findViewById(R.id.countdown3Button),
            findViewById(R.id.countdown5Button),
            findViewById(R.id.countdown8Button)
        )
        selectedClubText = findViewById(R.id.selectedClubText)

        bottomNav = findViewById(R.id.bottomNav)
        captureScreen = findViewById(R.id.captureScreen)
        historyScreen = findViewById(R.id.historyScreen)
        historyRecyclerView = findViewById(R.id.historyRecyclerView)
        historyEmptyText = findViewById(R.id.historyEmptyText)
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
    }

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
                loadSwing(raw, entry.club, saveToHistory = false)
                bottomNav.selectedItemId = R.id.navCapture
            },
            onDeleteClick = { entry ->
                historyStore.delete(entry)
                refreshHistoryList()
            },
            onAvgTurnClick = { club ->
                startActivity(SwingProgressionActivity.intentFor(this, club))
            }
        )
        historyRecyclerView.layoutManager = LinearLayoutManager(this)
        historyRecyclerView.adapter = historyAdapter
    }

    private fun refreshHistoryList() {
        val entries = historyStore.list()

        // Group by club, most-recently-swung club first -- each becomes one card
        // with its own swings nested inside, collapsed/expanded per collapsedClubs.
        val groups = entries.groupBy { it.club }
            .entries
            .sortedByDescending { (_, group) -> group.maxOf { it.timestampMillis } }
            .map { (club, group) ->
                val avgPeakTurnDeg = group.map { SwingMetrics.peakTurnDeg(it) }.average().toFloat()
                ClubGroup(club, group, expanded = club !in collapsedClubs, averagePeakTurnDeg = avgPeakTurnDeg)
            }

        historyAdapter.submitList(groups)
        historyEmptyText.visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE
        historyRecyclerView.visibility = if (entries.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun setupClubSelection() {
        val clubs = listOf("SW", "GW", "PW", "9i", "8i", "7i", "6i", "5i", "4i", "Di", "Hyb", "3w", "Dr")

        clubChips.forEachIndexed { index, chip ->
            val clubName = clubs[index]
            chip.setOnClickListener {
                selectClub(clubName, chip)
            }
        }

        // Set initial selection (7i is already checked in the layout)
        updateClubDisplay()
    }

    private fun selectClub(clubName: String, selectedChip: Chip) {
        // Chip color/checkmark feedback comes from the checked-state ColorStateLists
        // in ClubChip's style -- toggling isChecked is all that's needed here, no
        // manual tint/text-color resetting like the old plain-Button strip required.
        clubChips.forEach { chip -> chip.isChecked = (chip === selectedChip) }

        selectedClub = clubName
        updateClubDisplay()
    }

    private fun updateClubDisplay() {
        selectedClubText.text = selectedClub
    }

    private fun setupCountdownControls() {
        val durations = listOf(3, 5, 8)
        countdownButtons.forEachIndexed { index, button ->
            button.setOnClickListener {
                countdownSeconds = durations[index]
                highlightCountdownButton(button)
            }
        }
        highlightCountdownButton(countdownButtons[1]) // 5s default, matches the layout
    }

    private fun highlightCountdownButton(selected: Button) {
        val selectedBg = ContextCompat.getColor(this, R.color.success_green)
        val unselectedBg = ContextCompat.getColor(this, R.color.surface_muted)
        val selectedText = ContextCompat.getColor(this, R.color.white)
        val unselectedText = ContextCompat.getColor(this, R.color.text_medium)
        countdownButtons.forEach { button ->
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
        highlightSpeedButton(speedButtons.first())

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

    private fun highlightSpeedButton(selected: Button) {
        val selectedBg = ContextCompat.getColor(this, R.color.brand_red_primary)
        val unselectedBg = ContextCompat.getColor(this, R.color.surface_muted)
        val selectedText = ContextCompat.getColor(this, R.color.white)
        val unselectedText = ContextCompat.getColor(this, R.color.text_medium)
        speedButtons.forEach { button ->
            val isSelected = button === selected
            button.setBackgroundTintList(
                android.content.res.ColorStateList.valueOf(if (isSelected) selectedBg else unselectedBg)
            )
            button.setTextColor(if (isSelected) selectedText else unselectedText)
        }
    }

    private fun requestSwingDump() {
        if (connectionState != SensorConnectionState.SESSION_ACTIVE || pendingBaseUrl == null) {
            Toast.makeText(this, "Wi-Fi session not active yet", Toast.LENGTH_SHORT).show()
            return
        }

        // Give the golfer time to get into address position before anything happens --
        // calibrating immediately would zero the baseline against whatever pose they're
        // in at the moment they tapped the button, not their actual setup.
        recordButton.isEnabled = false
        runCountdown(countdownSeconds)
    }

    private fun runCountdown(secondsRemaining: Int) {
        if (secondsRemaining > 0) {
            swingStatusText.text = "Get ready... $secondsRemaining"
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
            return
        }
        swingStatusText.text = "Calibrating..."
        wifiSession.get(endpointUrl(base, "/calibrate")) { response ->
            if (response != null) {
                startCapture(base)
            } else {
                runOnUiThread {
                    Toast.makeText(this, "Calibration request failed", Toast.LENGTH_SHORT).show()
                    swingStatusText.text = "Calibration failed"
                    recordButton.isEnabled = true
                }
            }
        }
    }

    /** /capture blocks device-side for the whole capture window, then returns the CSV body. */
    private fun startCapture(base: String) {
        runOnUiThread {
            swingStatusText.text = "Swing now!"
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
                }
            }
        }
    }

    /**
     * Drives statusText + connectButton + recordButton together from one source of
     * truth, since every transition in this lifecycle touches all three. Safe to
     * call from a background thread (WifiSessionManager callbacks aren't on main).
     */
    private fun setConnectionState(state: SensorConnectionState) {
        connectionState = state
        runOnUiThread {
            val (label, colorRes) = when (state) {
                SensorConnectionState.DISCONNECTED -> "● Not connected" to R.color.text_medium
                SensorConnectionState.JOINING_WIFI -> "● Joining Wi-Fi..." to R.color.brand_red_primary
                SensorConnectionState.SESSION_ACTIVE -> "● Session active" to R.color.success_green
                SensorConnectionState.ENDING_SESSION -> "● Ending session..." to R.color.text_medium
            }
            statusText.text = label
            statusText.setTextColor(ContextCompat.getColor(this, colorRes))

            connectButton.text = if (state == SensorConnectionState.SESSION_ACTIVE) "END SESSION" else "CONNECT"
            connectButton.isEnabled =
                state == SensorConnectionState.DISCONNECTED || state == SensorConnectionState.SESSION_ACTIVE

            recordButton.isEnabled = state == SensorConnectionState.SESSION_ACTIVE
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

    private fun loadSwing(raw: String, club: String, saveToHistory: Boolean) {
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

        if (saveToHistory && samples.isNotEmpty()) {
            historyStore.save(raw, club, samples.last().tMs, samples.size)
        }

        runOnUiThread {
            pausePlayback()
            currentSamples = samples
            imuTraceView.setTrace(samples, matrices)
            if (connectionState == SensorConnectionState.SESSION_ACTIVE) recordButton.isEnabled = true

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
