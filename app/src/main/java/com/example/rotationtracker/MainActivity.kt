package com.example.rotationtracker

import android.animation.Animator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.res.Configuration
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
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.doOnLayout
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    companion object {
        // Each sensor always serves its own fixed AP (see SensorKind) -- no BLE
        // handshake to discover it, so its network and address are hardcoded.
        // Fast enough that the swing-now buzz lands within ~0.1 s of the sensor starting.
        private const val STATUS_POLL_MS = 100L
        /** Consecutive failed /status polls before the session is treated as lost (~2 s). */
        private const val MAX_STATUS_FAILURES = 20
        /** Standing still this long (after the prompt appears) takes the stand-up reading. */
        private const val STAND_HOLD_MS = 2000L
        /** Twirl recordings that fail to arrive in a row before the twirl is given up. */
        private const val MAX_MOTION_NETWORK_FAILURES = 3
        /** After a twirl comes back, how long a bump in the club unit's swing count is put down to it. */
        private const val MOTION_SWING_IGNORE_MS = 2000L
        /** Twirl: how often the club is asked how it's turning, and the longest stretch it can look back over. */
        private const val MOTION_POLL_MS = 120L
        private const val MOTION_WINDOW_MS = 3000L
        /** Time to get from one move to the next before it's watched. */
        private const val MOTION_SETTLE_MS = 800L
        /** Time to turn the club half over and take hold of it again. */
        private const val TWIRL_TURN_OVER_MS = 1500L
        /** What to do differently is only said once it has been true this long. */
        private const val MOTION_HINT_AFTER_MS = 1000L
        /** One side of the twirl not finished after this long: say to move more. */
        private const val MOTION_SLOW_AFTER_MS = 6000L
        /** A shaft this far past parallel at the top is an overswing (red); short of it, outside the club's target, amber. */
        private const val TOP_PAST_PARALLEL_ALERT_DEG = 5f
        /** What a folded-away explanation is headed, unless it has news about this swing. */
        private const val HOW_TO_READ = "How to read this"
        private const val HANDS_MODELED = "Your hands are modeled in this swing"
        /** A shaft fastest this long before impact was already slowing by the ball. */
        private const val RELEASE_EARLY_MS = 15L
        /** The replay's extra club moment, beside the four both sensors have (see momentIndex). */
        private const val MOMENT_CLUB_TURNS = 4
        /** Holding the unlock button this long lifts the pocket lock; pocket taps are far shorter. */
        private const val UNLOCK_HOLD_MS = 1200L
        /** Both sensors: how often the club unit (which follows the hips) is checked on. */
        private const val CLUB_POLL_MS = 200L
        /**
         * Both sensors: how long one sensor's recording waits for the other's before it's
         * saved alone. Both finish together; their downloads take a second or two each.
         */
        private const val PAIR_WAIT_MS = 8000L

        // Same order as clubChips.
        private val CLUB_NAMES = listOf("SW", "GW", "PW", "9i", "8i", "7i", "6i", "5i", "4i", "Di", "Hyb", "3w", "Dr")
    }

    private lateinit var mainRoot: View
    private lateinit var lockOverlay: View
    private lateinit var lockStatus: TextView
    private lateinit var lockSwings: TextView
    private lateinit var unlockButton: View
    private lateinit var unlockFill: View
    private lateinit var lockButton: Button
    private lateinit var lastClubReadingsButton: Button
    private lateinit var playerAvatar: TextView
    private lateinit var historyPlayerAvatar: TextView
    private lateinit var historyCompareButton: Button
    private lateinit var statusText: TextView
    private lateinit var statusDot: View
    private lateinit var sensorTitle: TextView
    private lateinit var sensorIcon: ImageView
    private lateinit var sensorSwitchPill: TextView
    private lateinit var sensorCalibratePill: TextView
    private lateinit var accelCalText: TextView
    private lateinit var standTitle: TextView
    private lateinit var connectButton: Button
    private lateinit var sensorLogButton: Button
    private lateinit var recordButton: Button
    private lateinit var recordRing: CountdownRingView
    private lateinit var recordHint: TextView
    private lateinit var recordClubPill: TextView
    private lateinit var countdownButtons: List<Button>
    private lateinit var modeAutoButton: Button
    private lateinit var modeManualButton: Button
    private lateinit var modeCaption: TextView
    private lateinit var getReadyRow: View
    private lateinit var standCaption: TextView
    private lateinit var standButton: Button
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
    private lateinit var summaryHeroLabel: TextView
    private lateinit var summaryDelta: TextView
    private lateinit var summaryWarnings: LinearLayout
    private lateinit var summaryDataLine: TextView
    private lateinit var summaryConsistency: View
    private lateinit var consistencyTitle: TextView
    private lateinit var consistencyHeadline: TextView
    private lateinit var consistencyNote: TextView
    private lateinit var consistencyChart: ConsistencyView
    private lateinit var consistencyInfo: View
    private lateinit var summaryClubDetails: View
    private lateinit var clubDetailsToggle: TextView
    private lateinit var clubDetailsRows: LinearLayout
    private lateinit var insightSpeed: View
    private lateinit var insightTempo: View
    private lateinit var insightSetup: View
    private lateinit var insightPosture: View
    private lateinit var insightLeadHip: View
    private lateinit var insightRange: View
    private lateinit var summaryPairToggle: View
    private lateinit var summaryShowClub: Button
    private lateinit var summaryShowHips: Button
    private lateinit var summarySequence: View
    private lateinit var sequenceTransition: View
    private lateinit var sequencePeaks: View
    private lateinit var sequenceHipsOpen: View
    private lateinit var sequenceHipSpeed: View
    private lateinit var sequenceNote: TextView
    private lateinit var summaryTakeaway: View
    private lateinit var takeawayStart: View
    private lateinit var takeawayHips: View
    private lateinit var takeawayPace: View
    private lateinit var takeawayNote: TextView

    private lateinit var bottomNav: BottomNavigationView
    private lateinit var captureScreen: View
    private lateinit var historyScreen: View
    private lateinit var compareTab: View
    private lateinit var compareScreen: CompareScreen
    private val compareSelection = CompareScreen.Selection()
    private lateinit var historyRecyclerView: RecyclerView
    private lateinit var historyEmptyState: View
    private lateinit var historyOverview: View
    private lateinit var historySubtitle: TextView
    private lateinit var historyEmptyText: TextView
    private lateinit var historySensorButtons: Map<SensorKind, Button>
    private lateinit var weekCount: TextView
    private lateinit var weekDelta: TextView
    private lateinit var weeklyChart: WeeklyActivityView
    private lateinit var bestTurnLabel: TextView
    private lateinit var bestTurnValue: TextView
    private lateinit var bestTurnMeta: TextView
    private lateinit var lastSwingValue: TextView
    private lateinit var lastSwingMeta: TextView
    private lateinit var historyAdapter: SwingHistoryAdapter
    /** The active player's swings from the sensor in use; every swing recorded goes here. */
    private lateinit var historyStore: SwingHistoryStore
    /** What the History tab lists: [historyStore], or the other sensor's swings. */
    private lateinit var viewedStore: SwingHistoryStore
    private lateinit var roster: PlayerRoster

    /** One sensor or both. */
    private var rig = Rig.HIP
    private val bothSensors get() = rig == Rig.BOTH
    /**
     * The sensor in use: what's connected to, recorded from, and laid out for on Capture.
     * With both sensors, the hip unit (it leads); the club unit rides along.
     */
    private var activeKind = SensorKind.HIP
    /** Whose swings the History tab shows; follows [activeKind] until toggled. */
    private var historyKind = SensorKind.HIP

    private lateinit var swingStatusText: TextView
    private lateinit var swingGauges: SwingGaugesView
    private lateinit var clubGauges: ClubGaugesView
    private lateinit var replayLegend: TextView
    private lateinit var swingTimeline: SwingTimelineView
    private lateinit var clubMomentsSection: View
    private lateinit var clubMomentRows: LinearLayout
    private lateinit var faceOnInfo: View
    private lateinit var planeSection: View
    private lateinit var planeTrace: PlaneTraceView
    private lateinit var planeInfo: View
    private lateinit var sensorSpotButton: TextView
    private lateinit var liftSection: View
    private lateinit var liftChart: LiftTurnChartView
    private lateinit var playPauseButton: ImageButton
    private lateinit var stepBackButton: ImageButton
    private lateinit var stepForwardButton: ImageButton
    private lateinit var speedButtons: List<Button>
    private lateinit var momentTakeaway: Button
    private lateinit var momentTop: Button
    private lateinit var momentClubTurns: Button
    private lateinit var momentPeakSpeed: Button
    private lateinit var momentMaxOpen: Button

    private var selectedClub = "7i"

    /** Lifecycle of joining the sensor's WiFi AP and running an HTTP session against it. */
    private enum class SensorConnectionState {
        DISCONNECTED, JOINING_WIFI, SESSION_ACTIVE, ENDING_SESSION
    }
    private var connectionState = SensorConnectionState.DISCONNECTED

    /** Which stage of a recording the record button/ring is showing. Purely visual. */
    private enum class RecordPhase {
        IDLE,
        // Right after connecting: standing up straight for the stand-up reading.
        STANDING,
        // Manual: countdown, then /calibrate + /capture.
        COUNTDOWN, CALIBRATING, SWING_NOW,
        // Hands-free: the sensor detects the still address and the takeaway itself.
        AUTO_SETTLING, AUTO_RECORDING, AUTO_RESET
    }
    private var recordPhase = RecordPhase.IDLE
    private var autoSettleProgress = 0f

    // --- Hands-free capture ---
    // Default mode: after a still hold at address the sensor recalibrates its gyro from
    // that hold and starts recording; the app buzzes (swing now), then downloads the
    // swing. The app polls /status to follow along.
    private var handsFree = true
    private var autoSessionActive = false
    private var lastSwingId = -1L
    private var lastSensorState: SensorStatus.State? = null
    private var statusInFlight = false
    private var statusFailures = 0
    /** Sensors whose health warning has been shown for this connection. */
    private val healthWarned = mutableSetOf<SensorKind>()
    /** Which sensor answered has been checked for this connection. */
    private var sensorUnitChecked = false
    private var swingFetchInFlight = false
    private val statusPoll = object : Runnable {
        override fun run() {
            if (!autoSessionActive && !standCheckActive) return
            pollStatus()
            handler.postDelayed(this, STATUS_POLL_MS)
        }
    }

    // --- Both sensors ---
    // Both join the phone's hotspot. The hip unit (pendingBaseUrl) runs the session as a
    // lone hip sensor would; the club unit (clubBaseUrl) is put in follow mode, records
    // whenever the hips start a swing, and is checked on for finished swings all session.
    /** The sensors were found on the phone's hotspot (not joined through their own network). */
    private var onHotspot = false
    private var clubBaseUrl: String? = null
    private var clubStatusInFlight = false
    private var clubStatusFailures = 0
    /** -1 until the club's first status this session: only swings after that are new. */
    private var lastClubSwingId = -1L
    private var clubFetchInFlight = false
    private var latestClubStatus: SensorStatus? = null
    private val clubPoll = object : Runnable {
        override fun run() {
            if (!bothSensors || clubBaseUrl == null || connectionState != SensorConnectionState.SESSION_ACTIVE) return
            pollClubStatus()
            handler.postDelayed(this, CLUB_POLL_MS)
        }
    }

    /** One sensor's download, waiting for the other's so the pair is saved together. */
    private class Recording(val kind: SensorKind, val raw: String, val stamp: SyncStamp?, val club: String)
    private var waitingHip: Recording? = null
    private var waitingClub: Recording? = null
    private val pairTimeout = Runnable { flushWaitingRecordings() }

    /** A pair on show: hip time = club time + this. Null when one sensor's swing is on show. */
    private var pairOffsetMs: Long? = null
    /** A pair on show: the summary card shows the hips' numbers (else the club's). */
    private var summaryShowsHips = false
    /** Hint shown while connecting: looking on the hotspot, or joining a sensor's own network. */
    private var joiningLabel = ""

    // --- Stand-up reading (hip) / upright reading (club) ---
    // On connect the golfer stands up straight and still for a moment. Gravity then
    // runs along the pelvis' long axis, so the sensor's reading shows how the clip leans
    // on the belt (see BodyMount); it's saved into every swing recorded this session.
    // The club sensor's version is one quick move (see ClubTwirl): the club rolled on its
    // shaft, whose spin axis is the shaft's line through the sensor.
    /**
     * Raw sensor axes, m/s^2; null until taken (or if skipped). Read on the Wi-Fi thread.
     * The [activeKind]'s reading; with both sensors, the hip's ([clubStandingReading] is the club's).
     * The club's is the twirl's shaft line, as a 1 g vector along it.
     */
    @Volatile private var standingReading: FloatArray? = null
    /** Hip: the clip's lean. Club: the sensor's angle off the shaft. */
    private var standingLeanDeg = 0f
    /**
     * The hip's second reading, straight after standing tall: hinged forward into address,
     * hips level. Gravity swung about the hip-to-hip line between the two, which shows how
     * far round the waist the clip sits (see [BodyMount]). Raw sensor axes; null until taken.
     */
    @Volatile private var hingeReading: FloatArray? = null
    /** How far round the waist the clip sits, from the hinge; null without one. */
    private var standingTwistDeg: Float? = null

    /** The hip's part of the stand check: standing tall, then the hinge. */
    private enum class HipStage { STAND, HINGE }
    private var hipStage = HipStage.STAND
    private var hipStageStartedAtMs = 0L
    /** Why the hinge isn't being taken yet, shown until it is. */
    private var hingeHint: String? = null
    /** Both sensors: the club's shaft reading, from the twirl after the hip's stand-up reading. */
    @Volatile private var clubStandingReading: FloatArray? = null
    private var clubStandingLeanDeg = 0f
    /** The club's part of the stand check, after the hip's (if any): the twirl. */
    private var twirling = false
    /** What the twirl under way has shown so far, side by side. */
    private var clubTwirl = ClubTwirl()
    /** Watching this side of the club starts here, once there has been time to get to it. */
    private var twirlSideFromMs = 0L
    /** The stretch being watched, not yet handed to [clubTwirl], starts here. */
    private var twirlBlockFromMs = 0L
    /** What was wrong with the latest stretch, until one goes by without it. */
    private var twirlProblem: ClubTwirl.Problem? = null
    /** About how far out the club's shaft reading could be; null for one from before that was worked out. */
    private var clubShaftWithinDeg: Float? = null
    /** A twirl's recording is on its way back from the club unit; polls of it wait meanwhile. */
    private var motionInFlight = false
    /** Bumped per recording, so one that returns after a skip or redo is ignored. */
    private var motionAttempt = 0
    private var motionNetworkFailures = 0
    /**
     * The club reports its turning live (GET /motion), which fills the ring. False: older
     * firmware, which records a few seconds at a time instead. Null until it's been asked.
     */
    private var liveMotion: Boolean? = null
    private var motionHintPending: String? = null
    private var motionHintPendingSinceMs = 0L
    /** Why the last twirl didn't count, shown until the next one does. */
    private var motionHint: String? = null
    /** On older firmware a twirl is a recording on the club unit too: the swing count it bumps, seen until now, isn't a swing. */
    private var ignoreClubSwingsUntilMs = 0L
    /** The club's shaft reading this session, whichever setup it came from. */
    private val clubShaftReading: FloatArray?
        get() = when (rig) {
            Rig.BOTH -> clubStandingReading
            Rig.CLUB -> standingReading
            Rig.HIP -> null
        }
    // --- Accelerometer calibration (6-position, see AccelCal) ---
    // Stored and applied on each sensor by its firmware; the app runs it, shows whether
    // each sensor has one, and notes it in every swing it saves.
    /** Each sensor's calibration, as it last reported it. Read on the Wi-Fi thread too. */
    @Volatile private var accelCals: Map<SensorKind, AccelCal> = emptyMap()
    /** A calibration is running: other polls of the sensors wait (a pose holds the sensor up to ~5 s). */
    private var accelCalActive = false
    private var accelCalDialog: AccelCalDialog? = null
    /** Sensors already offered a calibration on connect, this run of the app. */
    private val accelCalOffered = mutableSetOf<SensorKind>()

    /** Club swings saved since the upright reading: moving the sensor after that needs a new one. */
    private var swingsSinceReading = 0
    private var standCheckActive = false
    private var standCheckStartedAtMs = 0L
    /** Set while the reading says the clip leans too far to correct for. */
    private var standLeanWarningDeg: Int? = null
    /** The sensor is changing hands: the next tap on the record button takes the new reading. */
    private var standPending = false

    // --- Pocket lock ---
    // Hands-free runs with the screen on, often in a pocket, where stray touches would
    // stop the session or switch tabs. The lock covers the screen and ignores taps.
    private var screenLocked = false
    private var sessionSwings = 0
    private var unlockAnimator: ValueAnimator? = null
    /** While locked, the back gesture would close the app and drop the sensor. */
    private val lockedBack = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {}
    }
    private var countdownStartedAtMs = 0L
    private var countdownTotalMs = 0L
    private var countdownRemaining = 0

    /**
     * The swing currently loaded in the replay card, with what we concluded from it:
     * [hip] and/or [clubSwing], by the sensor(s) that recorded it.
     */
    private class LatestSwing(
        val club: String,
        val timestampMillis: Long,
        val hip: SwingAnalysis?,
        val clubSwing: ClubSwingAnalysis?,
        /** This club's *other* hip swings' peak turn, averaged; null if there are none. */
        val turnAverage: Float? = null,
        /** This club's *other* club-sensor swings' tempo, averaged; null if there are none. */
        val tempoAverage: Float? = null,
        /** ... and their peak shaft speed, averaged. */
        val shaftSpeedAverage: Float? = null,
        /** How repeatable this swing and the ones before it with this club were; null with too few. */
        val consistency: ClubConsistency? = null,
        /** Both sensors: how the two recordings line up, and the sequence that gives. */
        val alignment: SwingPair.Alignment? = null,
        val sequence: SwingPair.Sequence? = null,
        val takeaway: SwingPair.Takeaway? = null
    ) {
        val isPair: Boolean get() = hip != null && clubSwing != null
    }
    private var latestSwing: LatestSwing? = null

    private val handler = Handler(Looper.getMainLooper())

    private lateinit var wifiSession: WifiSessionManager
    private var pendingBaseUrl: String? = null

    /** The swing in the replay: at most one of these, by the sensor that recorded it. */
    private var currentAnalysis: SwingAnalysis? = null
    private var currentClubAnalysis: ClubSwingAnalysis? = null
    private val hasShownSwing get() = currentAnalysis != null || currentClubAnalysis != null
    /** The kind of swing in the replay, or the sensor in use while it's empty. */
    private val shownKind get() = when {
        currentClubAnalysis != null -> SensorKind.CLUB
        currentAnalysis != null -> SensorKind.HIP
        else -> activeKind
    }
    private val shownGauges: ReplayGaugesView get() = if (shownKind == SensorKind.CLUB) clubGauges else swingGauges
    private var playbackAnimator: ValueAnimator? = null
    private var playbackSpeed = 0.1f
    private var countdownSeconds = 5
    private var isPlaying = false

    private lateinit var soundPool: SoundPool
    private var swingPingSoundId = 0
    private var swingPingLoaded = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        roster = PreviewAccount.ensurePlayer(this, Players.load(this))
        rig = SensorPrefs.lastRig(this)
        activeKind = rig.primary
        historyKind = activeKind
        compareSelection.kind = activeKind
        refreshStores()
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
        onBackPressedDispatcher.addCallback(this, lockedBack)
        bindUi()
        // Whichever sensor is switched on today: asked on every fresh open.
        if (savedInstanceState == null) showSensorPicker()
        fillPreviewSwings()
    }

    /** First run with the Preview player: its simulated swings are written in the background. */
    private fun fillPreviewSwings() {
        val current = roster
        Thread {
            if (!PreviewAccount.fillSwings(this, current)) return@Thread
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                analyzeActivePlayer()
                if (PreviewAccount.isPreview(this, roster.active)) openLatestSwing()
            }
        }.start()
    }

    // --- Which sensor ---

    private fun refreshStores() {
        historyStore = SwingHistoryStore(this, roster.activeId, activeKind)
        viewedStore = if (historyKind == activeKind) historyStore else SwingHistoryStore(this, roster.activeId, historyKind)
    }

    /** Hip, club or both. Only while disconnected: the session belongs to the sensors it joined. */
    private fun showSensorPicker() {
        if (connectionState != SensorConnectionState.DISCONNECTED) {
            Toast.makeText(this, "End the session to switch sensors", Toast.LENGTH_SHORT).show()
            return
        }
        val content = layoutInflater.inflate(R.layout.dialog_pick_sensor, null)
        val lastUsed = SensorPrefs.lastRig(this)
        val cards = mapOf(
            Rig.HIP to (R.id.pickHip to R.id.pickHipLast),
            Rig.CLUB to (R.id.pickClub to R.id.pickClubLast),
            Rig.BOTH to (R.id.pickBoth to R.id.pickBothLast)
        )
        val dialog = MaterialAlertDialogBuilder(this)
            .setView(content)
            .create()
        cards.forEach { (choice, ids) ->
            content.findViewById<View>(ids.second).visibility = if (choice == lastUsed) View.VISIBLE else View.GONE
            content.findViewById<View>(ids.first).setOnClickListener {
                dialog.dismiss()
                setRig(choice)
            }
        }
        dialog.show()
    }

    private fun setRig(newRig: Rig) {
        if (newRig == rig) return
        if (connectionState != SensorConnectionState.DISCONNECTED || refuseDuringCapture()) return
        SensorPrefs.saveRig(this, newRig)
        rig = newRig
        val kind = newRig.primary
        activeKind = kind
        historyKind = kind
        compareSelection.kind = kind
        refreshStores()
        // The readings belong to the other sensor(s).
        standingReading = null
        hingeReading = null
        clubStandingReading = null
        standPending = false
        swingsSinceReading = 0
        // The last sensor's swing shouldn't sit under the new sensor's layout.
        clearShownSwing()
        applySensorKind()
        setRecordPhase(RecordPhase.IDLE)
        analyzeActivePlayer()
    }

    /** Lays the Capture tab out for [activeKind]; the replay follows the swing on show. */
    private fun applySensorKind() {
        sensorTitle.text = rig.title
        sensorIcon.setImageResource(if (activeKind == SensorKind.CLUB) R.drawable.ic_club else R.drawable.ic_sensor)
        standTitle.text = when (rig) {
            Rig.BOTH -> "Stand-up + club twirl"
            Rig.CLUB -> "Club twirl"
            Rig.HIP -> "Stand-up reading"
        }
        highlightSegment(historySensorButtons.values.toList(), historySensorButtons.getValue(historyKind))
        applyReplayKind()
        setConnectionState(connectionState)
        updateClubDisplay()
    }

    private fun applyReplayKind() {
        val club = shownKind == SensorKind.CLUB
        val pair = currentAnalysis != null && currentClubAnalysis != null
        swingGauges.visibility = if (club && !pair) View.GONE else View.VISIBLE
        clubGauges.visibility = if (club) View.VISIBLE else View.GONE
        replayLegend.text = when {
            pair -> "Hips above, club below, on the sensors' shared clock · ● lead hip ○ trail hip · " +
                "mirrored to a right-hander's view"
            club -> "Mirrored to a right-hander's view"
            else -> "● lead hip   ○ trail hip   ·   bend and hip height are measured against gravity; turn is from address"
        }
        momentMaxOpen.text = if (club) "Impact" else "Max open"
    }

    /**
     * The sensor that answered says which it is: if it isn't the one picked, swings would
     * be read the wrong way (and saved in the wrong history). Asked once per connection.
     */
    private fun checkSensorUnit(status: SensorStatus) {
        // Found on the hotspot: picked by the unit it named, so it's the right one.
        if (onHotspot) return
        if (sensorUnitChecked || status.unit == null || isFinishing) return
        sensorUnitChecked = true
        if (status.kind == activeKind) return
        MaterialAlertDialogBuilder(this)
            .setTitle("That's the ${status.kind.title.lowercase(Locale.getDefault())}")
            .setMessage(
                "The sensor you're connected to says it's the ${status.kind.title.lowercase(Locale.getDefault())}, " +
                    "but the app is set up for the ${activeKind.title.lowercase(Locale.getDefault())}. Its swings " +
                    "would be read the wrong way. End the session, then pick the ${status.kind.title.lowercase(Locale.getDefault())}."
            )
            .setPositiveButton("End session") { _, _ -> endSessionOverHttp() }
            .setNegativeButton("Keep going", null)
            .show()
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
        lockOverlay = findViewById(R.id.lockOverlay)
        lockStatus = findViewById(R.id.lockStatus)
        lockSwings = findViewById(R.id.lockSwings)
        unlockButton = findViewById(R.id.unlockButton)
        unlockFill = findViewById(R.id.unlockFill)
        lockButton = findViewById(R.id.lockButton)
        lastClubReadingsButton = findViewById(R.id.lastClubReadingsButton)
        lastClubReadingsButton.setOnClickListener { useLastClubReadings() }
        playerAvatar = findViewById(R.id.playerAvatar)
        historyPlayerAvatar = findViewById(R.id.historyPlayerAvatar)
        historyCompareButton = findViewById(R.id.historyCompareButton)
        statusText = findViewById(R.id.statusText)
        statusDot = findViewById(R.id.statusDot)
        sensorTitle = findViewById(R.id.sensorTitle)
        sensorIcon = findViewById(R.id.sensorIcon)
        sensorSwitchPill = findViewById(R.id.sensorSwitchPill)
        sensorCalibratePill = findViewById(R.id.sensorCalibratePill)
        accelCalText = findViewById(R.id.accelCalText)
        standTitle = findViewById(R.id.standTitle)
        connectButton = findViewById(R.id.connectButton)
        sensorLogButton = findViewById(R.id.sensorLogButton)
        recordButton = findViewById(R.id.recordButton)
        recordRing = findViewById(R.id.recordRing)
        recordHint = findViewById(R.id.recordHint)
        recordClubPill = findViewById(R.id.recordClubPill)
        modeAutoButton = findViewById(R.id.modeAutoButton)
        modeManualButton = findViewById(R.id.modeManualButton)
        modeCaption = findViewById(R.id.modeCaption)
        getReadyRow = findViewById(R.id.getReadyRow)
        standCaption = findViewById(R.id.standCaption)
        standButton = findViewById(R.id.standButton)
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
        summaryHeroLabel = findViewById(R.id.summaryHeroLabel)
        summaryDelta = findViewById(R.id.summaryDelta)
        summaryWarnings = findViewById(R.id.summaryWarnings)
        summaryDataLine = findViewById(R.id.summaryDataLine)
        summaryConsistency = findViewById(R.id.summaryConsistency)
        consistencyTitle = findViewById(R.id.consistencyTitle)
        consistencyHeadline = findViewById(R.id.consistencyHeadline)
        consistencyNote = findViewById(R.id.consistencyNote)
        consistencyChart = findViewById(R.id.consistencyChart)
        consistencyInfo = findViewById(R.id.consistencyInfo)
        setupDropdown(
            consistencyInfo, HOW_TO_READ,
            "Each dot is one swing, and the line down the middle is your average. The tighter the dots, the more " +
                "repeatable you are. The shaded band is about how far a number can move because of the sensor alone, so " +
                "treat swings inside it as the same. Every row has the same scale against that band, so you can compare " +
                "them. The ± is how far a typical swing is from your average. Tap a dot to find that swing in every row. " +
                "Moving the sensor between swings spreads the dots out."
        )
        summaryClubDetails = findViewById(R.id.summaryClubDetails)
        clubDetailsToggle = findViewById(R.id.clubDetailsToggle)
        clubDetailsRows = findViewById(R.id.clubDetailsRows)
        clubDetailsToggle.setOnClickListener {
            val open = clubDetailsRows.visibility != View.VISIBLE
            clubDetailsRows.visibility = if (open) View.VISIBLE else View.GONE
            clubDetailsToggle.text = if (open) "Hide details" else "Show details"
        }
        insightSpeed = findViewById(R.id.insightSpeed)
        insightTempo = findViewById(R.id.insightTempo)
        insightSetup = findViewById(R.id.insightSetup)
        insightPosture = findViewById(R.id.insightPosture)
        insightLeadHip = findViewById(R.id.insightLeadHip)
        insightRange = findViewById(R.id.insightRange)
        summaryPairToggle = findViewById(R.id.summaryPairToggle)
        summaryShowClub = findViewById(R.id.summaryShowClub)
        summaryShowHips = findViewById(R.id.summaryShowHips)
        summarySequence = findViewById(R.id.summarySequence)
        sequenceTransition = findViewById(R.id.sequenceTransition)
        sequencePeaks = findViewById(R.id.sequencePeaks)
        sequenceHipsOpen = findViewById(R.id.sequenceHipsOpen)
        sequenceHipSpeed = findViewById(R.id.sequenceHipSpeed)
        sequenceNote = findViewById(R.id.sequenceNote)
        summaryTakeaway = findViewById(R.id.summaryTakeaway)
        takeawayStart = findViewById(R.id.takeawayStart)
        takeawayHips = findViewById(R.id.takeawayHips)
        takeawayPace = findViewById(R.id.takeawayPace)
        takeawayNote = findViewById(R.id.takeawayNote)
        summaryShowClub.setOnClickListener {
            summaryShowsHips = false
            renderSummary()
        }
        summaryShowHips.setOnClickListener {
            summaryShowsHips = true
            renderSummary()
        }

        bottomNav = findViewById(R.id.bottomNav)
        captureScreen = findViewById(R.id.captureScreen)
        historyScreen = findViewById(R.id.historyScreen)
        compareTab = findViewById(R.id.compareScreen)
        compareScreen = CompareScreen(compareTab, this, compareSelection) { showAddPlayerDialog() }
        historyRecyclerView = findViewById(R.id.historyRecyclerView)
        historyEmptyState = findViewById(R.id.historyEmptyState)
        historyOverview = findViewById(R.id.historyOverview)
        historySubtitle = findViewById(R.id.historySubtitle)
        historyEmptyText = findViewById(R.id.historyEmptyText)
        historySensorButtons = mapOf(
            SensorKind.HIP to findViewById(R.id.historySensorHip),
            SensorKind.CLUB to findViewById(R.id.historySensorClub)
        )
        weekCount = findViewById(R.id.weekCount)
        weekDelta = findViewById(R.id.weekDelta)
        weeklyChart = findViewById(R.id.weeklyChart)
        bestTurnLabel = findViewById(R.id.bestTurnLabel)
        bestTurnValue = findViewById(R.id.bestTurnValue)
        bestTurnMeta = findViewById(R.id.bestTurnMeta)
        lastSwingValue = findViewById(R.id.lastSwingValue)
        lastSwingMeta = findViewById(R.id.lastSwingMeta)

        swingStatusText = findViewById(R.id.swingStatusText)
        swingGauges = findViewById(R.id.swingGauges)
        clubGauges = findViewById(R.id.clubGauges)
        replayLegend = findViewById(R.id.replayLegend)
        swingTimeline = findViewById(R.id.swingTimeline)
        clubMomentsSection = findViewById(R.id.clubMomentsSection)
        clubMomentRows = findViewById(R.id.clubMomentRows)
        faceOnInfo = findViewById(R.id.faceOnInfo)
        setupDropdown(faceOnInfo)
        planeSection = findViewById(R.id.planeSection)
        planeTrace = findViewById(R.id.planeTrace)
        planeInfo = findViewById(R.id.planeInfo)
        setupDropdown(planeInfo)
        sensorSpotButton = findViewById(R.id.sensorSpotButton)
        sensorSpotButton.setOnClickListener { showSensorSpotDialog() }
        liftSection = findViewById(R.id.liftSection)
        liftChart = findViewById(R.id.liftChart)
        setupDropdown(
            findViewById(R.id.liftInfo), HOW_TO_READ,
            "Shaft lift is the up-and-down part of the shaft's swing, measured by the club sensor, leaving out its turn " +
                "round your body. The steeper the line, the more the club is going up for each degree your hips turn: an " +
                "arms-only takeaway shoots straight up first. Dashed rays are fixed ratios to read the slope against; " +
                "dots are every 50 ms."
        )
        playPauseButton = findViewById(R.id.playPauseButton)
        stepBackButton = findViewById(R.id.stepBackButton)
        stepForwardButton = findViewById(R.id.stepForwardButton)
        momentTakeaway = findViewById(R.id.momentTakeaway)
        momentTop = findViewById(R.id.momentTop)
        momentClubTurns = findViewById(R.id.momentClubTurns)
        momentPeakSpeed = findViewById(R.id.momentPeakSpeed)
        momentMaxOpen = findViewById(R.id.momentMaxOpen)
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
        setupModeControls()
        setupPocketLock()
        setupBottomNav()
        setupHistoryScreen()
        updatePlayerViews()
        updateGreeting()
        applySensorKind()
        applyRecordPhaseVisuals()
        showSwing(currentAnalysis, currentClubAnalysis)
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

        sensorLogButton.setOnClickListener { downloadSensorLog() }
        sensorSwitchPill.setOnClickListener { showSensorPicker() }
        sensorCalibratePill.setOnClickListener { onCalibrateClicked() }
        standButton.setOnClickListener { startStandCheck() }
        historySensorButtons.forEach { (kind, button) ->
            button.setOnClickListener { showHistoryFor(kind) }
        }

        playerAvatar.setOnClickListener { showPlayerSheet() }
        historyPlayerAvatar.setOnClickListener { showPlayerSheet() }
        historyCompareButton.setOnClickListener { bottomNav.selectedItemId = R.id.navCompare }

        recordButton.setOnClickListener {
            when {
                standCheckActive -> skipStandCheck()
                standPending -> startStandCheck()
                !handsFree -> requestSwingDump()
                autoSessionActive -> stopAutoSession(notifySensor = true)
                else -> startAutoSession()
            }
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
        val positionMs = swingTimeline.positionMs
        val showingHistory = historyScreen.visibility == View.VISIBLE
        val showingCompare = compareTab.visibility == View.VISIBLE
        val captureScrollY = captureScreen.scrollY

        // bindUi() also re-applies connection state, record phase and the summary card.
        bindUi()
        applySystemBarColors()

        clubChips.forEachIndexed { index, chip -> chip.isChecked = CLUB_NAMES[index] == selectedClub }
        // Restored after setConnectionState, which would otherwise re-enable it mid-countdown/capture.
        recordButton.isEnabled = recordEnabled

        swingStatusText.text = swingStatus
        if (hasShownSwing) seekTo(positionMs)

        if (showingHistory) {
            bottomNav.selectedItemId = R.id.navHistory
        } else if (showingCompare) {
            bottomNav.selectedItemId = R.id.navCompare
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
        val greeting = when (now.get(Calendar.HOUR_OF_DAY)) {
            in 5..11 -> "Good morning"
            in 12..16 -> "Good afternoon"
            else -> "Good evening"
        }
        greetingTitle.text = "$greeting, ${roster.active.name}"
        // Either sensor's swings count as practice.
        val weekSwings = dailyCounts(allSwings(roster.activeId), now).sum()
        greetingSubtitle.text = when (weekSwings) {
            0 -> "No swings logged in the last 7 days"
            1 -> "1 swing logged in the last 7 days"
            else -> "$weekSwings swings logged in the last 7 days"
        }
    }

    // --- Players ---

    /**
     * A player's swings from every sensor, one per swing: a swing both sensors recorded is
     * saved in each one's history under the same time, and counts once.
     */
    private fun allSwings(playerId: Int): List<SwingHistoryEntry> =
        SwingHistoryStore.allFor(this, playerId).flatMap { it.list() }.distinctBy { it.timestampMillis }

    private fun updatePlayerViews() {
        val player = roster.active
        listOf(playerAvatar, historyPlayerAvatar).forEach { avatar ->
            PlayerColors.applyTo(avatar, player)
            avatar.contentDescription = "${player.name}. Switch player"
        }
        historyCompareButton.visibility = if (roster.players.size >= 2) View.VISIBLE else View.GONE
    }

    private fun setRoster(newRoster: PlayerRoster) {
        roster = newRoster
        Players.save(this, newRoster)
        refreshCompareTab()
    }

    private fun refreshCompareTab() {
        if (compareTab.visibility == View.VISIBLE) compareScreen.show(roster)
    }

    /** A swing that's on its way in belongs to whoever is active right now, so they have to stay active. */
    private fun refuseDuringCapture(): Boolean {
        val capturing = swingFetchInFlight || clubFetchInFlight || waitingHip != null || waitingClub != null ||
            recordPhase == RecordPhase.COUNTDOWN ||
            recordPhase == RecordPhase.CALIBRATING || recordPhase == RecordPhase.SWING_NOW ||
            recordPhase == RecordPhase.AUTO_RECORDING
        if (capturing) Toast.makeText(this, "Finish this swing first", Toast.LENGTH_SHORT).show()
        return capturing
    }

    private fun showPlayerSheet() {
        val sheet = BottomSheetDialog(this)
        val content = layoutInflater.inflate(R.layout.sheet_players, null)
        val list = content.findViewById<LinearLayout>(R.id.playerList)
        roster.players.forEach { player ->
            val row = layoutInflater.inflate(R.layout.item_player_row, list, false)
            PlayerColors.applyTo(row.findViewById(R.id.playerRowAvatar), player)
            row.findViewById<TextView>(R.id.playerRowName).text = player.name
            val swings = allSwings(player.id).size
            row.findViewById<TextView>(R.id.playerRowMeta).text = if (swings == 1) "1 swing" else "$swings swings"
            row.findViewById<View>(R.id.playerRowActive).visibility =
                if (player.id == roster.activeId) View.VISIBLE else View.INVISIBLE
            row.setOnClickListener {
                sheet.dismiss()
                switchPlayer(player.id)
            }
            row.findViewById<ImageButton>(R.id.playerRowEdit).apply {
                contentDescription = "Edit ${player.name}"
                setOnClickListener {
                    sheet.dismiss()
                    showEditPlayerDialog(player)
                }
            }
            list.addView(row)
        }

        content.findViewById<Button>(R.id.playerAddButton).apply {
            isEnabled = !roster.isFull
            text = if (roster.isFull) "${PlayerRoster.MAX_PLAYERS} players max" else "Add player"
            setOnClickListener {
                sheet.dismiss()
                showAddPlayerDialog()
            }
        }
        content.findViewById<Button>(R.id.playerCompareButton).apply {
            isEnabled = roster.players.size >= 2
            setOnClickListener {
                sheet.dismiss()
                bottomNav.selectedItemId = R.id.navCompare
            }
        }
        content.findViewById<Button>(R.id.playerExportButton).setOnClickListener {
            sheet.dismiss()
            exportSwingData()
        }
        sheet.setContentView(content)
        sheet.show()
    }

    // --- Data export ---

    /**
     * Every player's averages and recordings as one text file (see SwingExport), offered
     * to copy or share. Analyzing every swing can take a while the first time, so it's
     * built off the main thread.
     */
    private fun exportSwingData() {
        val players = roster.players
        Toast.makeText(this, "Preparing export…", Toast.LENGTH_SHORT).show()
        Thread {
            val result = runCatching {
                val swings = players.flatMap { player ->
                    SwingHistoryStore(this, player.id, SensorKind.HIP).list().mapNotNull { entry ->
                        runCatching { SwingMetrics.exportedFor(entry, player.name) }.getOrNull()
                    }
                }
                val clubSwings = players.flatMap { player ->
                    SwingHistoryStore(this, player.id, SensorKind.CLUB).list().mapNotNull { entry ->
                        runCatching { SwingMetrics.exportedClubFor(entry, player.name) }.getOrNull()
                    }
                }
                val now = System.currentTimeMillis()
                val text = SwingExport.report(swings, players.map { it.name }, now, clubSwings = clubSwings)
                Triple(text, writeShareFile("rotation-tracker", text, now), swings.size + clubSwings.size)
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                val (text, file, count) = result.getOrElse {
                    Log.e("MainActivity", "export failed", it)
                    Toast.makeText(this, "Couldn't build the export", Toast.LENGTH_SHORT).show()
                    return@runOnUiThread
                }
                if (count == 0) {
                    Toast.makeText(this, "No swings to export yet", Toast.LENGTH_SHORT).show()
                    return@runOnUiThread
                }
                showExportDialog(text, file, count, players.size)
            }
        }.start()
    }

    private fun showExportDialog(text: String, file: File, swingCount: Int, playerCount: Int) {
        val swings = if (swingCount == 1) "1 recording" else "$swingCount recordings"
        val players = if (playerCount == 1) "1 player" else "$playerCount players"
        offerText(
            "Export swing data",
            "$swings from $players: per-club averages with their spread, then every swing " +
                "with its data-quality checks. Plain text, ${(text.length / 1024).coerceAtLeast(1)} KB.",
            text, file, "Rotation Tracker data export"
        )
    }

    /**
     * Saves [text] where the share sheet can reach it, as [prefix]-<time>.txt. Only the
     * newest file per prefix is kept, so an export and a sensor log don't clear each other.
     */
    private fun writeShareFile(prefix: String, text: String, atMillis: Long): File {
        val dir = File(cacheDir, "exports").apply { mkdirs() }
        dir.listFiles { file -> file.name.startsWith("$prefix-") }?.forEach { it.delete() }
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date(atMillis))
        return File(dir, "$prefix-$stamp.txt").apply { writeText(text) }
    }

    /** A dialog offering [text] as a shared file or on the clipboard. */
    private fun offerText(title: String, message: String, text: String, file: File, subject: String) {
        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton("Share file") { _, _ -> shareFile(file, subject) }
            .setNeutralButton("Copy text") { _, _ ->
                val clipboard = getSystemService(ClipboardManager::class.java)
                clipboard.setPrimaryClip(ClipData.newPlainText(subject, text))
                // Android 13+ shows its own copied confirmation.
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                    Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun shareFile(file: File, subject: String) {
        val uri = FileProvider.getUriForFile(this, "$packageName.exports", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, subject)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(send, subject))
    }

    // --- Sensor log ---

    /**
     * Fetches the sensor's own event log (/log): boots and why, WiFi joins and drops,
     * captures, downloads, memory trouble. It's kept across the sensor's restarts.
     */
    private fun downloadSensorLog() {
        val club = clubBaseUrl
        if (bothSensors && club != null) {
            // Two sensors, two logs: whichever is wanted.
            MaterialAlertDialogBuilder(this)
                .setTitle("Which sensor's log?")
                .setItems(arrayOf("Hip sensor", "Club sensor")) { _, which ->
                    if (which == 0) pendingBaseUrl?.let { downloadSensorLog(it, SensorKind.HIP) }
                    else downloadSensorLog(club, SensorKind.CLUB)
                }
                .show()
            return
        }
        downloadSensorLog(pendingBaseUrl ?: return, activeKind)
    }

    private fun downloadSensorLog(base: String, kind: SensorKind) {
        sensorLogButton.isEnabled = false
        val prefix = if (kind == SensorKind.CLUB) "clubsensor-log" else "hipsensor-log"
        val subject = if (kind == SensorKind.CLUB) "ClubSensor log" else "HipSensor log"
        wifiSession.get(endpointUrl(base, "/log"), quiet = true) { body ->
            val now = System.currentTimeMillis()
            val file = body?.let { runCatching { writeShareFile(prefix, it, now) }.getOrNull() }
            runOnUiThread {
                sensorLogButton.isEnabled = true
                if (isDestroyed) return@runOnUiThread
                if (body == null || file == null) {
                    Toast.makeText(
                        this,
                        "Couldn't get the sensor log. If the sensor's firmware is older than this app, reflash it.",
                        Toast.LENGTH_LONG
                    ).show()
                    return@runOnUiThread
                }
                val lines = body.lines().count { it.startsWith("[") }
                offerText(
                    "Sensor log",
                    "$lines events from the sensor, oldest first, with its health at the top.\n\n" +
                        body.lines().drop(1).take(2).joinToString("\n"),
                    body, file, subject
                )
            }
        }
    }

    private fun switchPlayer(id: Int) {
        if (id == roster.activeId || refuseDuringCapture()) return
        setRoster(roster.withActive(id))
        applyActivePlayer()
    }

    private fun showAddPlayerDialog() {
        showNameDialog("Add player", "", exceptId = null, onDelete = null) { name ->
            if (!refuseDuringCapture()) {
                setRoster(roster.added(name))
                applyActivePlayer()
            }
        }
    }

    private fun showEditPlayerDialog(player: Player) {
        val onDelete = if (roster.players.size > 1) ({ confirmDeletePlayer(player) }) else null
        val swings = allSwings(player.id).size
        val onClear = if (swings > 0) ({ confirmClearHistory(player, swings) }) else null
        val clearLabel = if (swings == 1) "Clear swing history (1 swing)" else "Clear swing history ($swings swings)"
        showNameDialog(
            "Edit player", player.name, exceptId = player.id, onDelete = onDelete,
            clearHistory = onClear?.let { clearLabel to it }
        ) { name ->
            setRoster(roster.renamed(player.id, name))
            updatePlayerViews()
            updateGreeting()
            updateClubDisplay()
            updateRecordHint()
        }
    }

    private fun showNameDialog(
        title: String,
        currentName: String,
        exceptId: Int?,
        onDelete: (() -> Unit)?,
        /** Label and action for the clear-history link; null hides it. */
        clearHistory: Pair<String, () -> Unit>? = null,
        onSave: (String) -> Unit
    ) {
        val content = layoutInflater.inflate(R.layout.dialog_player_name, null)
        val input = content.findViewById<EditText>(R.id.playerNameInput)
        input.setText(currentName)
        input.setSelection(currentName.length)

        val builder = MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setView(content)
            .setPositiveButton("Save", null)
            .setNegativeButton("Cancel", null)
        if (onDelete != null) builder.setNeutralButton("Delete") { _, _ -> onDelete() }

        val dialog = builder.create()
        content.findViewById<Button>(R.id.playerClearHistory).apply {
            if (clearHistory == null) {
                visibility = View.GONE
            } else {
                text = clearHistory.first
                setOnClickListener {
                    dialog.dismiss()
                    clearHistory.second()
                }
            }
        }
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.setOnShowListener {
            input.requestFocus()
            // Set here, not on the builder: a bad name has to keep the dialog open.
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val name = input.text.toString()
                val problem = roster.nameProblem(name, exceptId)
                if (problem != null) {
                    input.error = problem
                } else {
                    dialog.dismiss()
                    onSave(name)
                }
            }
        }
        dialog.show()
    }

    private fun confirmDeletePlayer(player: Player) {
        val message = when (val swings = allSwings(player.id).size) {
            0 -> "${player.name} has no swings yet."
            1 -> "This permanently deletes ${player.name} and their 1 swing. It can't be undone."
            else -> "This permanently deletes ${player.name} and their $swings swings. It can't be undone."
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Delete ${player.name}?")
            .setMessage(message)
            .setPositiveButton("Delete") { _, _ -> deletePlayer(player) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmClearHistory(player: Player, swings: Int) {
        val count = if (swings == 1) "1 swing" else "all $swings swings"
        MaterialAlertDialogBuilder(this)
            .setTitle("Clear ${player.name}'s swing history?")
            .setMessage(
                "This permanently deletes $count, from both sensors. ${player.name} stays on the " +
                    "roster, ready for new swings. It can't be undone."
            )
            .setPositiveButton("Clear history") { _, _ -> clearHistory(player) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun clearHistory(player: Player) {
        val isActive = player.id == roster.activeId
        // A swing on its way in would land in the history being cleared.
        if (isActive && refuseDuringCapture()) return
        SwingHistoryStore.allFor(this, player.id).forEach { it.deleteAll() }
        if (isActive) {
            clearShownSwing()
            onHistoryChanged()
        } else {
            refreshCompareTab()
        }
        Toast.makeText(this, "${player.name}'s swing history cleared", Toast.LENGTH_SHORT).show()
    }

    private fun deletePlayer(player: Player) {
        val wasActive = player.id == roster.activeId
        if (wasActive && refuseDuringCapture()) return
        SwingHistoryStore.allFor(this, player.id).forEach { it.deleteAll() }
        setRoster(roster.removed(player.id))
        if (wasActive) applyActivePlayer() else updatePlayerViews()
    }

    /** Swaps over everything on screen that belongs to a player. */
    private fun applyActivePlayer() {
        if (autoSessionActive) stopAutoSession(notifySensor = true)
        if (standCheckActive) endStandCheck()
        refreshStores()
        collapsedClubs.clear()

        // The last player's swing shouldn't stay on screen under this player's name.
        clearShownSwing()

        // The hip sensor is moving to someone else, and a clip sits differently on each
        // person. The club sensor stays on the club, so its upright reading still holds.
        // (Both sensors: the next reading retakes the club's too, in the same moment.)
        if (activeKind == SensorKind.HIP) {
            standingReading = null
            hingeReading = null
            standPending = connectionState == SensorConnectionState.SESSION_ACTIVE
        }

        updatePlayerViews()
        updateGreeting()
        setRecordPhase(RecordPhase.IDLE)
        analyzeActivePlayer()
        // The Preview player is there to look at: straight to its newest swing.
        if (PreviewAccount.isPreview(this, roster.active)) openLatestSwing()
    }

    /** Empties the replay and the latest-swing card. */
    private fun clearShownSwing() {
        pausePlayback()
        currentAnalysis = null
        currentClubAnalysis = null
        pairOffsetMs = null
        latestSwing = null
        shownEntry = null
        showSwing(null, null)
        swingStatusText.text = "No swing recorded"
        seekTo(0)
        renderSummary()
    }

    /**
     * A player's stats mean analyzing their swings, which takes a moment the first time.
     * Doing that off the main thread keeps switching instant; their numbers fill in after.
     */
    private fun analyzeActivePlayer() {
        val store = historyStore
        val viewed = viewedStore
        selectedClubStats.text = "Loading swings…"
        if (historyScreen.visibility == View.VISIBLE) showHistoryLoading()
        Thread {
            listOf(store, viewed).distinct().forEach { s ->
                s.list().forEach { entry -> runCatching { SwingMetrics.summaryFor(entry) } }
            }
            runOnUiThread { if (store === historyStore && viewed === viewedStore && !isDestroyed) onHistoryChanged() }
        }.start()
    }

    private fun showHistoryLoading() {
        historySubtitle.text = "Loading swings…"
        historyOverview.visibility = View.GONE
        historyEmptyState.visibility = View.GONE
        historyRecyclerView.visibility = View.GONE
    }

    /** The History tab's Hip | Club toggle: either sensor's swings, whichever is in use. */
    private fun showHistoryFor(kind: SensorKind) {
        if (kind == historyKind) return
        historyKind = kind
        refreshStores()
        collapsedClubs.clear()
        highlightSegment(historySensorButtons.values.toList(), historySensorButtons.getValue(kind))
        // Another sensor's swings may not have been analyzed yet this run.
        val viewed = viewedStore
        showHistoryLoading()
        Thread {
            viewed.list().forEach { entry -> runCatching { SwingMetrics.summaryFor(entry) } }
            runOnUiThread { if (viewed === viewedStore && !isDestroyed) refreshHistoryList() }
        }.start()
    }

    // --- Navigation ---

    private fun setupBottomNav() {
        bottomNav.setOnItemSelectedListener { item ->
            when (item.itemId) {
                R.id.navCapture -> { showCaptureScreen(); true }
                R.id.navHistory -> { showHistoryScreen(); true }
                R.id.navCompare -> { showCompareTab(); true }
                else -> false
            }
        }
    }

    private fun showOnly(screen: View) {
        listOf(captureScreen, historyScreen, compareTab).forEach {
            it.visibility = if (it === screen) View.VISIBLE else View.GONE
        }
    }

    private fun showCaptureScreen() = showOnly(captureScreen)

    private fun showHistoryScreen() {
        showOnly(historyScreen)
        refreshHistoryList()
    }

    private fun showCompareTab() {
        showOnly(compareTab)
        compareScreen.show(roster)
    }

    // --- History ---

    /** The saved swing in the replay, if it's from (or in) history. */
    private var shownEntry: SwingHistoryEntry? = null

    // Clubs the user has explicitly collapsed in the history list -- absence here
    // means expanded, so every club's group starts open by default.
    private val collapsedClubs = mutableSetOf<String>()

    /** Puts a saved swing in the replay and the latest-swing card -- as a pair, if both sensors recorded it. */
    private fun openHistoryEntry(entry: SwingHistoryEntry) {
        shownEntry = entry
        val raw = entry.file.readText()
        // Recorded by both sensors: the other one's file has the same time. Open the pair.
        val otherKind = if (entry.kind == SensorKind.CLUB) SensorKind.HIP else SensorKind.CLUB
        val partner = storeFor(otherKind).partnerOf(entry)
        if (partner != null) {
            val partnerRaw = partner.file.readText()
            val (hipEntry, clubEntry) = if (entry.kind == SensorKind.HIP) entry to partner else partner to entry
            val (hipRaw, clubRaw) = if (entry.kind == SensorKind.HIP) raw to partnerRaw else partnerRaw to raw
            Thread { loadPair(hipRaw, clubRaw, entry.club, saveToHistory = false, hipEntry = hipEntry, clubEntry = clubEntry) }.start()
        } else {
            loadSwing(raw, entry.club, saveToHistory = false, sourceEntry = entry)
        }
    }

    /** The active player's newest swing (a pair if it has one), on screen. */
    private fun openLatestSwing() {
        val entry = storeFor(SensorKind.CLUB).list().firstOrNull() ?: storeFor(SensorKind.HIP).list().firstOrNull() ?: return
        openHistoryEntry(entry)
    }

    private fun setupHistoryScreen() {
        historyAdapter = SwingHistoryAdapter(
            onHeaderClick = { club ->
                if (!collapsedClubs.add(club)) collapsedClubs.remove(club)
                refreshHistoryList()
            },
            onItemClick = { entry ->
                openHistoryEntry(entry)
                bottomNav.selectedItemId = R.id.navCapture
            },
            onDeleteClick = { entry -> deleteWithUndo(entry) },
            onAvgTurnClick = { club ->
                startActivity(SwingProgressionActivity.intentFor(this, club, historyKind))
            }
        )
        // The list is laid out at full height inside the page, so it never scrolls itself.
        // Saying so stops it claiming vertical swipes, which then reach a club's own
        // scrolling swing list (or the page) instead of going nowhere.
        historyRecyclerView.layoutManager = object : LinearLayoutManager(this) {
            override fun canScrollVertically() = false
        }
        historyRecyclerView.adapter = historyAdapter
    }

    private fun deleteWithUndo(entry: SwingHistoryEntry) {
        val raw = runCatching { entry.file.readText() }.getOrNull()
        viewedStore.delete(entry)
        onHistoryChanged()

        val snackbar = Snackbar.make(mainRoot, "Swing deleted", Snackbar.LENGTH_LONG)
            .setAnchorView(bottomNav)
            .setBackgroundTint(color(R.color.ink))
            .setTextColor(color(R.color.on_ink))
            .setActionTextColor(color(R.color.inverse_accent))
        if (raw != null) {
            snackbar.setAction("Undo") {
                viewedStore.restore(entry, raw)
                onHistoryChanged()
            }
        }
        snackbar.show()
    }

    private fun onHistoryChanged() {
        if (historyScreen.visibility == View.VISIBLE) refreshHistoryList()
        refreshCompareTab()
        updateGreeting()
        updateClubDisplay()
    }

    private fun refreshHistoryList() {
        val entries = viewedStore.list()
        val kind = historyKind
        highlightSegment(historySensorButtons.values.toList(), historySensorButtons.getValue(kind))

        // Group by club, most-recently-swung club first -- each becomes one card
        // with its own swings nested inside, collapsed/expanded per collapsedClubs.
        val groups = entries.groupBy { it.club }
            .entries
            .sortedByDescending { (_, group) -> group.maxOf { it.timestampMillis } }
            .map { (club, group) ->
                // Peak turn (hip) or peak shaft speed (club); swings without one are left out.
                val chronological = group.sortedBy { it.timestampMillis }.mapNotNull { SwingMetrics.headlineFor(it) }
                ClubGroup(
                    club = club,
                    entries = group,
                    expanded = club !in collapsedClubs,
                    kind = kind,
                    averageHeadline = if (chronological.isEmpty()) null else chronological.average().toFloat(),
                    bestHeadline = chronological.maxOrNull(),
                    headlineTrend = chronological.takeLast(12)
                )
            }

        historyAdapter.submitList(groups)
        val isEmpty = entries.isEmpty()
        historyEmptyState.visibility = if (isEmpty) View.VISIBLE else View.GONE
        historyOverview.visibility = if (isEmpty) View.GONE else View.VISIBLE
        historyRecyclerView.visibility = if (isEmpty) View.GONE else View.VISIBLE

        val swingWord = if (entries.size == 1) "swing" else "swings"
        val clubWord = if (groups.size == 1) "club" else "clubs"
        val name = roster.active.name
        val sensor = kind.title.lowercase(Locale.getDefault())
        historySubtitle.text = if (isEmpty) "$name · no $sensor swings yet" else "$name · ${entries.size} $swingWord across ${groups.size} $clubWord"
        historyEmptyText.text = if (kind == activeKind) {
            "Connect your ${sensor} and record a swing. Every swing lands here, grouped by club, with your trends."
        } else {
            "Swings recorded with the $sensor land here. Pick it when you open the app to record with it."
        }

        if (!isEmpty) bindHistoryOverview(entries)
    }

    private fun bindHistoryOverview(entries: List<SwingHistoryEntry>) {
        val now = Calendar.getInstance()
        val counts = dailyCounts(entries, now)
        val dayName = SimpleDateFormat("EEE", Locale.getDefault())
        val labels = Array(7) { i ->
            val day = (now.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, i - 6) }
            dayName.format(day.time)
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

        val kind = historyKind
        bestTurnLabel.text = if (kind == SensorKind.CLUB) "Fastest shaft speed" else "Best peak turn"
        val best = entries.mapNotNull { entry -> SwingMetrics.headlineFor(entry)?.let { entry to it } }.maxByOrNull { it.second }
        bestTurnValue.text = Headline.format(kind, best?.second)
        bestTurnMeta.text = best?.first?.let {
            "${ClubCatalog.displayName(it.club)} · ${SimpleDateFormat("MMM d", Locale.getDefault()).format(Date(it.timestampMillis))}"
        } ?: "No full swing yet"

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

        val moved = clubName != selectedClub
        selectedClub = clubName
        updateClubDisplay()

        // The club sensor moving to another club sits differently on that shaft: once
        // it has recorded on this one, ask for a fresh twirl.
        if (moved && rig.usesClub && swingsSinceReading > 0 &&
            connectionState == SensorConnectionState.SESSION_ACTIVE && !standCheckActive
        ) {
            if (autoSessionActive) stopAutoSession(notifySensor = true)
            if (bothSensors) clubStandingReading = null else standingReading = null
            SensorPrefs.clearClubReadings(this)
            swingsSinceReading = 0
            standPending = true
            setRecordPhase(RecordPhase.IDLE)
            Toast.makeText(this, "Moved the sensor? Twirl this club to retake its reading", Toast.LENGTH_SHORT).show()
        }
    }

    private fun updateClubDisplay() {
        val name = ClubCatalog.displayName(selectedClub)
        selectedClubText.text = selectedClub
        selectedClubName.text = name
        // Who's recording, right beside the record button: this swing is saved to them.
        recordClubPill.text = "${roster.active.name} · $name"

        val swings = historyStore.list().filter { it.club == selectedClub }
        val values = swings.mapNotNull { SwingMetrics.headlineFor(it) }
        val what = if (activeKind == SensorKind.CLUB) "peak shaft speed" else "peak turn"
        val swingWord = if (swings.size == 1) "1 swing" else "${swings.size} swings"
        selectedClubStats.text = when {
            swings.isEmpty() -> "No ${activeKind.shortName.lowercase(Locale.getDefault())} sensor swings with this club yet"
            values.isEmpty() -> swingWord
            values.size == 1 -> "$swingWord · $what ${Headline.format(activeKind, values.first())}"
            else -> "$swingWord · avg $what ${Headline.format(activeKind, values.average().toFloat())}"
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

    // --- Capture mode: hands-free vs manual ---

    private fun setupModeControls() {
        modeAutoButton.setOnClickListener { setHandsFree(true) }
        modeManualButton.setOnClickListener { setHandsFree(false) }
        applyModeVisuals()
    }

    private fun setHandsFree(enabled: Boolean) {
        if (enabled == handsFree) return
        if (autoSessionActive) stopAutoSession(notifySensor = true)
        handsFree = enabled
        applyModeVisuals()
        applyRecordPhaseVisuals()
    }

    private fun applyModeVisuals() {
        highlightSegment(listOf(modeAutoButton, modeManualButton), if (handsFree) modeAutoButton else modeManualButton)
        modeCaption.text = if (handsFree) "Hold still at address, then swing" else "Countdown, then swing on the cue"
        getReadyRow.visibility = if (handsFree) View.GONE else View.VISIBLE
    }

    private fun startAutoSession() {
        val base = pendingBaseUrl ?: return
        recordButton.isEnabled = false
        wifiSession.get(endpointUrl(base, "/auto?on=1")) { body ->
            val status = body?.let { SensorStatus.parse(it) }
            runOnUiThread {
                recordButton.isEnabled = connectionState == SensorConnectionState.SESSION_ACTIVE
                if (status == null) {
                    Toast.makeText(
                        this,
                        "This sensor's firmware doesn't support hands-free mode yet. Flash ${activeKind.firmwareFolder}, or switch to Manual.",
                        Toast.LENGTH_LONG
                    ).show()
                    return@runOnUiThread
                }
                autoSessionActive = true
                sessionSwings = 0
                // Only swings recorded from here on are new.
                lastSwingId = status.swingId
                lastSensorState = null
                statusFailures = 0
                // The phone is usually set down nearby; keep it awake and listening.
                window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                autoSettleProgress = status.settleProgress
                setRecordPhase(RecordPhase.AUTO_SETTLING)
                handler.post(statusPoll)
                // Straight into the pocket, usually.
                setScreenLocked(true)
            }
        }
    }

    private fun stopAutoSession(notifySensor: Boolean) {
        autoSessionActive = false
        // However the session ended (Stop, lost sensor, player switch), show why.
        setScreenLocked(false)
        handler.removeCallbacks(statusPoll)
        window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val base = pendingBaseUrl
        if (notifySensor && base != null) wifiSession.get(endpointUrl(base, "/auto?on=0"), quiet = true) {}
        setRecordPhase(RecordPhase.IDLE)
    }

    // --- Pocket lock ---

    @SuppressLint("ClickableViewAccessibility")
    private fun setupPocketLock() {
        lockButton.setOnClickListener { setScreenLocked(true) }
        // Every touch is handled here, so it only unlocks by being held, never by a tap.
        unlockButton.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> startUnlockHold()
                MotionEvent.ACTION_UP -> {
                    view.performClick()
                    cancelUnlockHold()
                }
                MotionEvent.ACTION_CANCEL -> cancelUnlockHold()
            }
            true
        }
        // TalkBack's double-tap-and-hold arrives as a long click.
        unlockButton.setOnLongClickListener {
            setScreenLocked(false)
            true
        }
        applyLockVisuals()
    }

    /**
     * While locked, touches go to the lock screen and nothing else, decided here before
     * any view sees them, rather than trusting the cover to sit above everything.
     */
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (!screenLocked) return super.dispatchTouchEvent(event)
        val at = IntArray(2).also { lockOverlay.getLocationInWindow(it) }
        val local = MotionEvent.obtain(event)
        local.offsetLocation(-at[0].toFloat(), -at[1].toFloat())
        lockOverlay.dispatchTouchEvent(local)
        local.recycle()
        return true
    }

    private fun setScreenLocked(locked: Boolean) {
        screenLocked = locked && autoSessionActive
        cancelUnlockHold()
        applyLockVisuals()
    }

    private fun applyLockVisuals() {
        lockOverlay.visibility = if (screenLocked) View.VISIBLE else View.GONE
        lockButton.visibility = if (autoSessionActive && !screenLocked) View.VISIBLE else View.GONE
        lockedBack.isEnabled = screenLocked
        updateLockStatus()
    }

    private fun updateLockStatus() {
        lockStatus.text = when (recordPhase) {
            RecordPhase.AUTO_RECORDING -> "Recording — swing now"
            RecordPhase.AUTO_RESET -> "Swing saved · step away, then settle over your next ball"
            else -> "Settle over the ball and hold still"
        }
        val name = roster.active.name
        lockSwings.text = when (sessionSwings) {
            0 -> "No swings saved yet for $name"
            1 -> "1 swing saved for $name"
            else -> "$sessionSwings swings saved for $name"
        }
    }

    private val unlockAfterHold = Runnable {
        vibrate(30)
        setScreenLocked(false)
    }

    private fun startUnlockHold() {
        cancelUnlockHold()
        // The timer decides; the fill only shows progress. Animations finish instantly
        // when the phone has them turned off, which would make a tap enough to unlock.
        handler.postDelayed(unlockAfterHold, UNLOCK_HOLD_MS)
        val fill = unlockFill.background
        unlockAnimator = ValueAnimator.ofInt(0, 10000).apply {
            duration = UNLOCK_HOLD_MS
            addUpdateListener { fill.level = it.animatedValue as Int }
            start()
        }
    }

    private fun cancelUnlockHold() {
        handler.removeCallbacks(unlockAfterHold)
        unlockAnimator?.cancel()
        unlockAnimator = null
        unlockFill.background.level = 0
    }

    private fun pollStatus() {
        val base = pendingBaseUrl ?: return
        if (statusInFlight || accelCalActive) return
        // The club alone is busy recording the twirl, and answers nothing else until it's done.
        if (motionInFlight && !bothSensors) return
        statusInFlight = true
        wifiSession.get(endpointUrl(base, "/status"), quiet = true) { body ->
            val status = body?.let { SensorStatus.parse(it) }
            runOnUiThread {
                statusInFlight = false
                status?.let {
                    checkSensorHealth(it)
                    checkSensorUnit(it)
                    it.accelCal?.let { cal -> recordAccelCal(it.kind, cal) }
                }
                if (standCheckActive) {
                    onStandStatus(body, status)
                    return@runOnUiThread
                }
                if (!autoSessionActive) return@runOnUiThread
                if (status == null) {
                    if (++statusFailures >= MAX_STATUS_FAILURES) {
                        stopAutoSession(notifySensor = false)
                        Toast.makeText(this, "Lost contact with the sensor", Toast.LENGTH_SHORT).show()
                    }
                    return@runOnUiThread
                }
                statusFailures = 0
                onSensorStatus(status)
            }
        }
    }

    /**
     * The sensor reports its own trouble (WiFi short of memory, a restart from a power
     * dip or a crash) in every /status. Said once per connection; it's in the log too.
     */
    private fun checkSensorHealth(status: SensorStatus) {
        val warning = status.healthWarning ?: return
        if (!healthWarned.add(status.kind) || isFinishing) return
        Log.w("MainActivity", "sensor health (${status.kind}): $warning (heap=${status.freeHeapBytes}, reset=${status.lastReset})")
        MaterialAlertDialogBuilder(this)
            .setTitle(if (bothSensors) "${status.kind.title} problem" else "Sensor problem")
            .setMessage(warning)
            .setPositiveButton("OK", null)
            .show()
    }

    // --- Stand-up reading ---

    /** Runs on connect, and again from the Redo button. */
    private fun startStandCheck() {
        val base = pendingBaseUrl ?: return
        if (standCheckActive || connectionState != SensorConnectionState.SESSION_ACTIVE) return
        if (autoSessionActive) stopAutoSession(notifySensor = true)
        // The sensor may still be in hands-free from an earlier visit; standing still
        // must not start a recording.
        wifiSession.get(endpointUrl(base, "/auto?on=0"), quiet = true) {}
        standPending = false
        standCheckActive = true
        twirling = false
        hipStage = HipStage.STAND
        hingeHint = null
        standCheckStartedAtMs = SystemClock.uptimeMillis()
        standLeanWarningDeg = null
        statusFailures = 0
        autoSettleProgress = 0f
        // The club alone has no stand-up reading: straight to its twirl (which pauses the
        // status polls while it records, so it starts first).
        if (rig == Rig.CLUB) startTwirl(null) else setRecordPhase(RecordPhase.STANDING)
        handler.removeCallbacks(statusPoll)
        handler.post(statusPoll)
    }

    private fun onStandStatus(body: String?, status: SensorStatus?) {
        val gravity = status?.gravity
        if (gravity == null) {
            when {
                // Answered, but not with a stand-up reading: older firmware.
                body != null -> {
                    endStandCheck()
                    Toast.makeText(
                        this,
                        "This sensor's firmware can't take the ${readingName()} yet. Flash ${activeKind.firmwareFolder}.",
                        Toast.LENGTH_LONG
                    ).show()
                }
                ++statusFailures >= MAX_STATUS_FAILURES -> {
                    endStandCheck()
                    Toast.makeText(this, "Couldn't get the ${readingName()} from the sensor", Toast.LENGTH_SHORT).show()
                }
            }
            return
        }
        statusFailures = 0
        // The twirl comes back on its own requests.
        if (twirling) return
        if (hipStage == HipStage.HINGE) {
            onHingeStatus(gravity.toFloatArray(), status.holdMs.toLong())
            return
        }

        // The hip's stand-up reading (alone, or before the club's with both sensors). Only
        // stillness since the prompt went up counts, so there's a moment to stand tall.
        val held = minOf(status.holdMs.toLong(), SystemClock.uptimeMillis() - standCheckStartedAtMs)
        autoSettleProgress = (held / STAND_HOLD_MS.toFloat()).coerceIn(0f, 1f)
        recordRing.showProgress(autoSettleProgress)
        if (held < STAND_HOLD_MS) return

        val reading = gravity.toFloatArray()
        // Null: not a clean 1 g yet (still settling) -- keep waiting.
        val mount = BodyMount.fromSensorReading(reading) ?: return
        if (mount.leanDeg > BodyMount.MAX_LEAN_DEG) {
            // Re-clipping means moving, which restarts the hold.
            standLeanWarningDeg = mount.leanDeg.roundToInt()
            updateRecordHint()
            return
        }
        standLeanWarningDeg = null
        standingReading = reading
        standingLeanDeg = mount.leanDeg
        // A new stand-up reading means the clip may have moved: the hinge goes with it.
        hingeReading = null
        standingTwistDeg = null
        vibrate(60)
        // On to the hinge: from standing tall into address, hips level.
        hipStage = HipStage.HINGE
        hipStageStartedAtMs = SystemClock.uptimeMillis()
        hingeHint = null
        autoSettleProgress = 0f
        // Re-renders the ring, the button's label ("Hinge") and the hint.
        setRecordPhase(RecordPhase.STANDING)
        Toast.makeText(this, "Stand-up reading taken — now hinge into address and hold", Toast.LENGTH_SHORT).show()
    }

    /**
     * The hinge: once the golfer has bent forward into address and held still for as long
     * as the stand-up reading, the axis gravity swung about between the two is the hip
     * line. Too little bend (still standing) or far too much waits, with a hint.
     */
    private fun onHingeStatus(reading: FloatArray, holdMs: Long) {
        val standing = standingReading ?: return endStandCheck()
        val problem = BodyMount.hingeProblemRaw(standing, reading)
        val held = minOf(holdMs, SystemClock.uptimeMillis() - hipStageStartedAtMs)
        // Only a hold in an address-like posture fills the ring.
        autoSettleProgress = if (problem == null) (held / STAND_HOLD_MS.toFloat()).coerceIn(0f, 1f) else 0f
        recordRing.showProgress(autoSettleProgress)
        val hint = when {
            held < STAND_HOLD_MS || problem == null || problem == BodyMount.HingeProblem.NOT_STILL -> null
            problem == BodyMount.HingeProblem.TOO_SHALLOW -> "Bend forward from the hips into your address posture, then hold"
            else -> "Not so far — just your address posture"
        }
        if (hint != hingeHint) {
            hingeHint = hint
            updateRecordHint()
        }
        if (held < STAND_HOLD_MS || problem != null) return

        val mount = BodyMount.fromSensorReadings(standing, reading) ?: return
        hingeReading = reading
        standingTwistDeg = mount.twistDeg
        hingeHint = null
        vibrate(60)
        if (bothSensors) {
            startTwirl("Hip readings taken")
            return
        }
        endStandCheck()
        Toast.makeText(this, "Hip readings taken", Toast.LENGTH_SHORT).show()
    }

    /**
     * The club's twirl: the golfer rolls the club on its shaft, one side up and then the
     * other, and the line its gyro turned about is the shaft's (see [ClubTwirl]). The club is
     * asked how it has been turning several times a second, filling the ring as enough builds
     * up ([watchTwirl]); older firmware records a few seconds at a time ([recordTwirl]). Runs
     * until both sides are done, or the golfer taps to skip. [done] is what was finished just
     * before it.
     */
    private fun startTwirl(done: String?) {
        val base = (if (bothSensors) clubBaseUrl else pendingBaseUrl) ?: run {
            endStandCheck()
            return
        }
        if (!twirling) {
            twirling = true
            clubTwirl = ClubTwirl()
            watchTwirlSideAfter(MOTION_SETTLE_MS)
            motionNetworkFailures = 0
            autoSettleProgress = 0f
            setRecordPhase(RecordPhase.STANDING)
            done?.let { Toast.makeText(this, "$it — now twirl the club", Toast.LENGTH_SHORT).show() }
        }
        val attempt = ++motionAttempt
        if (liveMotion == false) recordTwirl(base, attempt) else watchTwirl(base, attempt)
    }

    private fun twirlCurrent(attempt: Int) = attempt == motionAttempt && standCheckActive && twirling

    /** A side of the twirl (or more of the same one) starts [settleMs] from now, with a clean slate for hints. */
    private fun watchTwirlSideAfter(settleMs: Long) {
        twirlSideFromMs = SystemClock.uptimeMillis() + settleMs
        twirlBlockFromMs = twirlSideFromMs
        twirlProblem = null
        motionHint = null
        motionHintPending = null
    }

    private fun watchTwirl(base: String, attempt: Int) {
        if (!twirlCurrent(attempt)) return
        fun again(delayMs: Long) = handler.postDelayed({ watchTwirl(base, attempt) }, delayMs)
        // Only movement since this stretch began counts.
        val askedAt = SystemClock.uptimeMillis()
        val watched = askedAt - twirlBlockFromMs
        if (watched < MOTION_POLL_MS) {
            again(MOTION_POLL_MS - watched)
            return
        }
        val path = "/motion?ms=${minOf(watched, MOTION_WINDOW_MS)}&min=${ClubTwirl.MIN_DPS.roundToInt()}"
        wifiSession.get(endpointUrl(base, path), quiet = true) { body ->
            val turning = body?.let { ClubMount.Turning.parse(it) }
            runOnUiThread {
                if (!twirlCurrent(attempt)) return@runOnUiThread
                when {
                    turning != null -> {
                        liveMotion = true
                        motionNetworkFailures = 0
                        val whole = watched >= ClubTwirl.BLOCK_MS
                        // A problem stands until a whole stretch goes by without one.
                        val problem = clubTwirl.problemWith(turning)
                        if (problem != null || whole) twirlProblem = problem
                        if (whole) twirlBlockFromMs = askedAt
                        val event = if (whole) clubTwirl.add(turning) else ClubTwirl.Event.NONE
                        if (event == ClubTwirl.Event.NONE) showTwirlProgress(turning.takeUnless { whole })
                        else onTwirlEvent(event)
                        // Finished or not (it checks).
                        again(MOTION_POLL_MS)
                    }
                    liveMotion == null -> checkLiveMotion(base, attempt)
                    ++motionNetworkFailures >= MAX_MOTION_NETWORK_FAILURES -> motionLost()
                    else -> again(MOTION_POLL_MS)
                }
            }
        }
    }

    /** /motion got no answer. If /status does, it's older firmware rather than a bad connection. */
    private fun checkLiveMotion(base: String, attempt: Int) {
        wifiSession.get(endpointUrl(base, "/status"), quiet = true) { body ->
            runOnUiThread {
                if (!twirlCurrent(attempt)) return@runOnUiThread
                val gaveUp = ++motionNetworkFailures >= MAX_MOTION_NETWORK_FAILURES
                // One lost request isn't old firmware: ask a few times before settling for recordings.
                if (body != null && gaveUp) {
                    liveMotion = false
                    motionNetworkFailures = 0
                    applyRecordPhaseVisuals()
                    Toast.makeText(
                        this, "For live progress here, flash the club sensor with ${SensorKind.CLUB.firmwareFolder}", Toast.LENGTH_LONG
                    ).show()
                    startTwirl(null)
                } else if (gaveUp) {
                    motionLost()
                } else {
                    watchTwirl(base, attempt)
                }
            }
        }
    }

    /** Older firmware: a few seconds' recording at a time, judged when it arrives. */
    private fun recordTwirl(base: String, attempt: Int) {
        motionInFlight = true
        wifiSession.get(endpointUrl(base, "/capture")) { body ->
            // Parsed here, off the main thread: a few thousand samples.
            val blocks = body?.let { ClubTwirl.blocksOf(ImuCsvParser.parse(it)) }
            runOnUiThread {
                // The capture bumped the unit's swing count: not a swing to download.
                ignoreClubSwingsUntilMs = SystemClock.uptimeMillis() + MOTION_SWING_IGNORE_MS
                if (attempt != motionAttempt) return@runOnUiThread
                motionInFlight = false
                if (!twirlCurrent(attempt)) return@runOnUiThread
                if (blocks == null) {
                    if (++motionNetworkFailures >= MAX_MOTION_NETWORK_FAILURES) motionLost() else startTwirl(null)
                    return@runOnUiThread
                }
                motionNetworkFailures = 0
                var event = ClubTwirl.Event.NONE
                val problems = ArrayList<ClubTwirl.Problem>()
                for (block in blocks) {
                    clubTwirl.problemWith(block)?.let { problems += it }
                    event = clubTwirl.add(block)
                    // What's left of the recording is from before the golfer was told.
                    if (event != ClubTwirl.Event.NONE) break
                }
                if (event == ClubTwirl.Event.NONE) {
                    // Only part of it was any good, or it wasn't enough yet.
                    twirlProblem = problems.lastOrNull()?.takeIf { problems.size * 2 >= blocks.size }
                    motionHint = twirlProblem?.let { twirlAdvice(it) }
                    updateRecordHint()
                } else {
                    onTwirlEvent(event)
                }
                val wait = (twirlSideFromMs - SystemClock.uptimeMillis()).coerceAtLeast(0L)
                handler.postDelayed({ if (twirlCurrent(attempt)) startTwirl(null) }, wait)
            }
        }
    }

    private fun motionLost() {
        endStandCheck()
        Toast.makeText(this, "Couldn't read the club sensor", Toast.LENGTH_SHORT).show()
    }

    /** [latest] is the stretch still being watched, if one is. */
    private fun showTwirlProgress(latest: ClubMount.Turning?) {
        autoSettleProgress = clubTwirl.progress(latest)
        recordRing.showProgress(autoSettleProgress)
        val now = SystemClock.uptimeMillis()
        val slow = now - twirlSideFromMs > MOTION_SLOW_AFTER_MS
        val hint = twirlProblem?.let { twirlAdvice(it) } ?: "Keep it going — roll it a bit faster and further".takeIf { slow }
        // The first moments of a move can look like anything: wait for it to last.
        if (hint != motionHintPending) {
            motionHintPending = hint
            motionHintPendingSinceMs = now
        }
        if (hint != motionHint && now - motionHintPendingSinceMs >= MOTION_HINT_AFTER_MS) {
            motionHint = hint
            updateRecordHint()
        }
    }

    /** What to do differently. */
    private fun twirlAdvice(problem: ClubTwirl.Problem): String = when (problem) {
        ClubTwirl.Problem.TILTING -> "The shaft is swinging around — keep it still and level, and only roll it"
        ClubTwirl.Problem.NOT_TURNED_OVER -> "Same side up as before — turn the club half over, then roll it"
    }

    /** What to do now. Both hands are on the club, so it's told when to turn over by buzz and ping. */
    private fun twirlPrompt(): String = when {
        clubTwirl.goingAgain && clubTwirl.onSecondSide ->
            "The two sides don't quite agree. Keep rolling it as it is, until it buzzes"
        clubTwirl.goingAgain -> "Turn the club over once more and roll it, until it buzzes"
        clubTwirl.onSecondSide -> "Turn the club half over, so the sensor is underneath, and roll it the same way until it buzzes"
        clubTwirl.startedOver -> "The two sides didn't match. Check the sensor is tight, then start again: sensor on top, club level, " +
            "and roll it until it buzzes"
        else -> "Hold the club level, sensor on top: grip in one hand, shaft resting in a loose ring of your other thumb and " +
            "finger near the head. Roll the grip back and forth, big and steady, until it buzzes"
    }

    private fun onTwirlEvent(event: ClubTwirl.Event) {
        when (event) {
            ClubTwirl.Event.NONE -> return
            ClubTwirl.Event.DONE -> {
                clubTwirl.result?.let { onTwirl(it) }
                return
            }
            ClubTwirl.Event.TURN_OVER -> watchTwirlSideAfter(TWIRL_TURN_OVER_MS)
            // The same side up, and already rolling.
            ClubTwirl.Event.KEEP_GOING -> watchTwirlSideAfter(0L)
            ClubTwirl.Event.START_OVER -> watchTwirlSideAfter(TWIRL_TURN_OVER_MS)
        }
        // Carrying on as they are needs no signal: the next one is to turn it over.
        if (event != ClubTwirl.Event.KEEP_GOING) {
            vibrate(250)
            playSwingPing()
        }
        autoSettleProgress = clubTwirl.progress()
        // Re-renders the ring, the button's label and the hint.
        setRecordPhase(RecordPhase.STANDING)
    }

    /** The shaft's line is found: that's all the club needs. Kept for next time, too. */
    private fun onTwirl(result: ClubTwirl.Result) {
        val reading = ClubMount.readingFromAxis(result.axis)
        val mount = ClubMount.fromSensorReading(reading) ?: return motionLost()
        // Taken again with the sensor untouched, the two should agree to a degree or so.
        val change = SensorPrefs.lastClubReadings(this)?.takeIf { it.club == selectedClub }
            ?.let { ClubMount.fromSensorReading(it.shaft) }?.shaftAngleTo(mount)
        setClubShaft(reading, mount, result.withinDeg)
        SensorPrefs.saveClubReadings(
            this, SensorPrefs.ClubReadings(selectedClub, System.currentTimeMillis(), reading, result.withinDeg)
        )
        endStandCheck()
        vibrateTwice()
        playSwingPing()
        val message = twirlQuality(result.withinDeg).replaceFirstChar { it.uppercase() } +
            change?.let { String.format(" · %.1f° from last time", it) }.orEmpty() +
            if (ClubTwirl.Quality.of(result.withinDeg) == ClubTwirl.Quality.ROUGH) " · tap Redo for a better one" else ""
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    private fun twirlQuality(withinDeg: Float) =
        String.format("%s twirl · within about %.1f°", ClubTwirl.Quality.of(withinDeg).label, withinDeg)

    private fun setClubShaft(reading: FloatArray, mount: ClubMount, withinDeg: Float?) {
        clubShaftWithinDeg = withinDeg
        if (bothSensors) {
            clubStandingReading = reading
            clubStandingLeanDeg = mount.offAxisDeg
        } else {
            standingReading = reading
            standingLeanDeg = mount.offAxisDeg
        }
        swingsSinceReading = 0
    }

    /** The sensor hasn't moved on the club since its last twirl: carry on with that one. */
    private fun useLastClubReadings() {
        if (!standCheckActive || !twirling) return
        val last = SensorPrefs.lastClubReadings(this) ?: return
        val mount = ClubMount.fromSensorReading(last.shaft) ?: return
        setClubShaft(last.shaft, mount, last.withinDeg)
        // The app may have opened on another club than the one the sensor is on.
        val index = CLUB_NAMES.indexOf(last.club)
        if (index >= 0 && last.club != selectedClub) selectClub(last.club, clubChips[index])
        endStandCheck()
        vibrate(60)
        Toast.makeText(this, "Using the ${ClubCatalog.displayName(last.club)}'s last calibration", Toast.LENGTH_SHORT).show()
    }

    private fun updateLastClubReadingsButton() {
        val last = if (standCheckActive && twirling) SensorPrefs.lastClubReadings(this) else null
        lastClubReadingsButton.visibility = if (last != null) View.VISIBLE else View.GONE
        if (last != null) {
            val day = relativeDay(last.takenAtMs, Calendar.getInstance())
            lastClubReadingsButton.text = "Use last calibration · ${ClubCatalog.displayName(last.club)}, $day"
        }
    }

    /** Tapping the record button mid-check: carry on without the reading in progress (and those after it). */
    private fun skipStandCheck() {
        val skippedTwirl = twirling
        val skippedHinge = !skippedTwirl && hipStage == HipStage.HINGE && standingReading != null
        endStandCheck()
        val message = when {
            // The stand-up reading is kept; only the clip's place round the waist goes unmeasured.
            skippedHinge && bothSensors -> "Skipped the hinge and club readings — the hip clip is taken as facing straight ahead"
            skippedHinge -> "Skipped the hinge — bend and hip tilt take the clip as facing straight ahead"
            skippedTwirl && clubShaftReading != null -> "Skipped — keeping the club's earlier twirl"
            skippedTwirl -> "Skipped — the shaft's line through the sensor will be guessed, so club angles will be rougher"
            bothSensors -> "Skipped the stand-up and club readings — swings use the sensors' own axes"
            else -> "Skipped — bend and hip height will use the sensor's own axes"
        }
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private fun readingName() = when {
        twirling -> "twirl"
        hipStage == HipStage.HINGE -> "hinge reading"
        else -> "stand-up reading"
    }

    private fun endStandCheck() {
        standCheckActive = false
        twirling = false
        hipStage = HipStage.STAND
        hingeHint = null
        motionHint = null
        standLeanWarningDeg = null
        if (!autoSessionActive) handler.removeCallbacks(statusPoll)
        setRecordPhase(RecordPhase.IDLE)
    }

    /** The hip clip's lean, and where round the waist it sits (with the hinge). */
    private fun hipClipSummary(): String {
        val lean = if (standingLeanDeg < 1f) "Clip straight" else String.format("Clip leans %.0f°", standingLeanDeg)
        val twist = standingTwistDeg
        val place = when {
            hingeReading == null || twist == null -> "hinge not taken"
            twist < 5f -> "facing straight ahead"
            else -> String.format("%.0f° round the waist", twist)
        }
        return "$lean · $place"
    }

    private fun updateStandRow() {
        val reading = standingReading ?: clubStandingReading.takeIf { bothSensors }
        val twirlNote = clubShaftWithinDeg?.let { " · ${twirlQuality(it)}" }.orEmpty()
        standCaption.text = if (twirling) {
            if (clubTwirl.onSecondSide) "Rolling the club, second side up…" else "Rolling the club, first side up…"
        } else if (bothSensors) when {
            standCheckActive && hipStage == HipStage.HINGE -> "Hinged into address and still…"
            standCheckActive -> "Standing tall and still…"
            reading != null -> listOf(
                if (standingReading == null) "Hips: not taken" else hipClipSummary(),
                when {
                    clubStandingReading == null -> "club: not taken"
                    clubStandingLeanDeg < 2f -> "club sensor along the shaft$twirlNote"
                    else -> String.format("club sensor %.0f° off the shaft", clubStandingLeanDeg) + twirlNote
                }
            ).joinToString(" · ")
            connectionState == SensorConnectionState.SESSION_ACTIVE -> "Not taken · both use the sensors' own axes"
            else -> "Taken when you connect: stand tall, hinge into address, then twirl the club"
        } else if (activeKind == SensorKind.CLUB) when {
            standCheckActive -> "Twirling the club…"
            reading != null && standingLeanDeg < 2f -> "Sensor sits along the shaft$twirlNote"
            reading != null -> String.format("Sensor %.0f° off the shaft · corrected", standingLeanDeg) + twirlNote
            connectionState == SensorConnectionState.SESSION_ACTIVE -> "Not taken · shaft line guessed at address"
            else -> "Taken when you connect: twirl the club"
        } else when {
            standCheckActive && hipStage == HipStage.HINGE -> "Hinged into address and still…"
            standCheckActive -> "Standing tall and still…"
            reading != null -> hipClipSummary() + if (hingeReading != null) " · corrected" else ""
            connectionState == SensorConnectionState.SESSION_ACTIVE -> "Not taken · bend uses the sensor's own axes"
            else -> "Taken when you connect: stand tall, then hinge into address"
        }
        standButton.text = if (reading != null) "Redo" else "Take"
        standButton.isEnabled = connectionState == SensorConnectionState.SESSION_ACTIVE && recordPhase == RecordPhase.IDLE
    }

    private fun onSensorStatus(status: SensorStatus) {
        // A new swing finished recording on the sensor: download it.
        if (status.swingId > lastSwingId) {
            lastSwingId = status.swingId
            fetchLatestSwing()
        }

        // The hold completed and the sensor started recording: swing now. Same strong
        // cue as manual mode -- the golfer is over the ball, not looking at the phone.
        if (status.state == SensorStatus.State.RECORDING && lastSensorState != SensorStatus.State.RECORDING) {
            vibrateSwingCue()
            playSwingPing()
        }
        lastSensorState = status.state

        // The sensor dropped out of hands-free (e.g. it rebooted): turn it back on.
        if (status.state == SensorStatus.State.OFF || !status.autoOn) {
            pendingBaseUrl?.let { wifiSession.get(endpointUrl(it, "/auto?on=1"), quiet = true) {} }
        }

        val phase = when (status.state) {
            SensorStatus.State.RECORDING -> RecordPhase.AUTO_RECORDING
            SensorStatus.State.RESET -> RecordPhase.AUTO_RESET
            else -> RecordPhase.AUTO_SETTLING
        }
        autoSettleProgress = status.settleProgress
        if (phase != recordPhase) {
            setRecordPhase(phase)
        } else if (phase == RecordPhase.AUTO_SETTLING) {
            // Same phase, new progress: just move the ring (no animation restarts).
            recordRing.showProgress(autoSettleProgress)
        }
    }

    private fun fetchLatestSwing() {
        val base = pendingBaseUrl ?: return
        if (swingFetchInFlight) return
        swingFetchInFlight = true
        val kind = activeKind
        wifiSession.getWithHeaders(endpointUrl(base, "/swing")) { response ->
            if (response != null) {
                onDumpReceived(response.body, SyncStamp.fromHeaders(response::header), kind)
            } else {
                runOnUiThread { Toast.makeText(this, "Couldn't download the swing", Toast.LENGTH_SHORT).show() }
            }
            // Only now: until it's saved, this swing still needs its player to stay active.
            runOnUiThread { swingFetchInFlight = false }
        }
    }

    // --- Both sensors: the club unit ---

    /** Puts the club unit in follow mode (it records when the hips start) and starts checking on it. */
    private fun startClubFollow() {
        val base = clubBaseUrl ?: return
        lastClubSwingId = -1L
        latestClubStatus = null
        clubStatusFailures = 0
        wifiSession.get(endpointUrl(base, "/follow?on=1"), quiet = true) { body ->
            val status = body?.let { SensorStatus.parse(it) }
            runOnUiThread {
                if (status != null && !status.followOn) {
                    Toast.makeText(
                        this,
                        "The club sensor's firmware can't follow the hip sensor yet. Flash ${SensorKind.CLUB.firmwareFolder}.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
        handler.removeCallbacks(clubPoll)
        handler.post(clubPoll)
    }

    private fun pollClubStatus() {
        val base = clubBaseUrl ?: return
        if (clubStatusInFlight || accelCalActive) return
        // Busy recording the twirl: it answers nothing else until that's done.
        if (motionInFlight) return
        clubStatusInFlight = true
        wifiSession.get(endpointUrl(base, "/status"), quiet = true) { body ->
            val status = body?.let { SensorStatus.parse(it) }
            runOnUiThread {
                clubStatusInFlight = false
                if (base != clubBaseUrl) return@runOnUiThread
                if (status == null) {
                    if (++clubStatusFailures == MAX_STATUS_FAILURES) {
                        Toast.makeText(this, "Lost contact with the club sensor — hip swings still record", Toast.LENGTH_LONG).show()
                    }
                    return@runOnUiThread
                }
                if (clubStatusFailures >= MAX_STATUS_FAILURES) {
                    Toast.makeText(this, "Club sensor back", Toast.LENGTH_SHORT).show()
                }
                clubStatusFailures = 0
                val previous = latestClubStatus
                latestClubStatus = status
                checkSensorHealth(status)
                status.accelCal?.let { recordAccelCal(SensorKind.CLUB, it) }
                if (previous?.syncOk == true && status.syncOk == false) {
                    Toast.makeText(this, "The club sensor lost the hip sensor's clock — timing between them is approximate", Toast.LENGTH_LONG).show()
                }
                // It restarted (or never took it): follow the hips again.
                if (!status.followOn) wifiSession.get(endpointUrl(base, "/follow?on=1"), quiet = true) {}
                when {
                    lastClubSwingId < 0 -> lastClubSwingId = status.swingId
                    status.swingId > lastClubSwingId -> {
                        lastClubSwingId = status.swingId
                        // A twirl, not a swing.
                        if (!standCheckActive && SystemClock.uptimeMillis() >= ignoreClubSwingsUntilMs) fetchClubSwing()
                    }
                    // Restarted: its count starts again from 0.
                    status.swingId < lastClubSwingId -> lastClubSwingId = status.swingId
                }
            }
        }
    }

    private fun fetchClubSwing() {
        val base = clubBaseUrl ?: return
        if (clubFetchInFlight) return
        clubFetchInFlight = true
        wifiSession.getWithHeaders(endpointUrl(base, "/swing")) { response ->
            if (response != null) {
                onDumpReceived(response.body, SyncStamp.fromHeaders(response::header), SensorKind.CLUB)
            } else {
                runOnUiThread { Toast.makeText(this, "Couldn't download the club sensor's swing", Toast.LENGTH_SHORT).show() }
            }
            runOnUiThread { clubFetchInFlight = false }
        }
    }

    /** Stops checking on the club unit and takes it out of follow mode (if it can still hear). */
    private fun stopClubFollow(notifySensor: Boolean) {
        handler.removeCallbacks(clubPoll)
        val base = clubBaseUrl
        if (notifySensor && base != null) wifiSession.get(endpointUrl(base, "/follow?on=0"), quiet = true) {}
        clubBaseUrl = null
        latestClubStatus = null
        clubStatusInFlight = false
    }

    // --- Both sensors: pairing the two recordings ---

    /**
     * Main thread. One sensor's swing arrived: hold it until the other's does, then save
     * and show the two as one swing. A recording that waits too long, or that turns out
     * to be from a different swing than the other sensor's, is saved on its own.
     */
    private fun offerRecording(recording: Recording) {
        if (recording.kind == SensorKind.CLUB) {
            waitingClub?.let { saveAlone(it) }
            waitingClub = recording
        } else {
            waitingHip?.let { saveAlone(it) }
            waitingHip = recording
        }
        val hip = waitingHip
        val club = waitingClub
        handler.removeCallbacks(pairTimeout)
        if (hip == null || club == null) {
            handler.postDelayed(pairTimeout, PAIR_WAIT_MS)
            return
        }
        waitingHip = null
        waitingClub = null
        if (SwingPair.belongTogether(hip.stamp, club.stamp)) {
            Thread { loadPair(hip.raw, club.raw, hip.club, saveToHistory = true) }.start()
        } else {
            Log.w("MainActivity", "hip ${hip.stamp} and club ${club.stamp} aren't the same swing: saving each alone")
            saveAlone(hip)
            saveAlone(club)
        }
    }

    private fun flushWaitingRecordings() {
        handler.removeCallbacks(pairTimeout)
        val alone = listOfNotNull(waitingHip, waitingClub)
        waitingHip = null
        waitingClub = null
        alone.forEach { saveAlone(it) }
    }

    private fun saveAlone(recording: Recording) {
        val other = if (recording.kind == SensorKind.CLUB) "hip" else "club"
        Toast.makeText(
            this,
            "${recording.kind.title} swing saved on its own — no matching $other sensor recording",
            Toast.LENGTH_SHORT
        ).show()
        Thread { loadSwing(recording.raw, recording.club, saveToHistory = true, kind = recording.kind) }.start()
    }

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

        val scrub = object : SwingTimelineView.Listener {
            override fun onScrubStart() = pausePlayback()
            override fun onScrub(positionMs: Long) = seekTo(positionMs)
        }
        swingTimeline.listener = scrub
        clubGauges.drag.listener = scrub
        planeTrace.drag.listener = scrub

        stepBackButton.setOnClickListener { stepFrame(-1) }
        stepForwardButton.setOnClickListener { stepFrame(1) }

        momentTakeaway.setOnClickListener { jumpToMoment(0) }
        momentTop.setOnClickListener { jumpToMoment(1) }
        momentClubTurns.setOnClickListener { jumpToMoment(MOMENT_CLUB_TURNS) }
        momentPeakSpeed.setOnClickListener { jumpToMoment(2) }
        // Max open for the hips, impact for the club.
        momentMaxOpen.setOnClickListener { jumpToMoment(3) }
    }

    /**
     * Loads a swing into the gauges + timeline and enables the moments it found: a hip
     * swing ([hip]), a club one ([club]), or both sensors' (the timeline and moments then
     * follow the club, and the hip gauges follow along on the shared clock). The replay's
     * layout follows it.
     */
    private fun showSwing(hip: SwingAnalysis?, club: ClubSwingAnalysis?) {
        swingGauges.setSwing(hip)
        clubGauges.setSwing(club)
        renderClubMoments(club)
        planeTrace.setSwing(club)
        planeSection.visibility = if (planeTrace.hasPath) View.VISIBLE else View.GONE
        renderPlaneCaption()
        val liftVsTurn = if (hip != null && club != null) SwingPair.liftVsTurn(hip, club, pairOffsetMs ?: 0L) else null
        liftChart.setData(liftVsTurn)
        liftSection.visibility = if (liftVsTurn != null) View.VISIBLE else View.GONE
        val pair = hip != null && club != null
        when {
            pair -> swingTimeline.setPair(club!!, hip!!, pairOffsetMs ?: 0L)
            club != null -> swingTimeline.setClubSwing(club)
            else -> swingTimeline.setSwing(hip)
        }
        // Two lanes need the room; the hips wear their own colour beside the club.
        swingTimeline.layoutParams = swingTimeline.layoutParams.apply { height = dp(if (pair) 168f else 96f).toInt() }
        swingGauges.setSeriesColor(color(if (pair) R.color.viz_hips else R.color.viz_series))
        applyReplayKind()
        for (slot in 0..3) {
            listOf(momentTakeaway, momentTop, momentPeakSpeed, momentMaxOpen)[slot].isEnabled = momentIndex(hip, club, slot) != null
        }
        momentClubTurns.visibility = if (momentIndex(hip, club, MOMENT_CLUB_TURNS) != null) View.VISIBLE else View.GONE
        val hasSwing = (hip?.timesMs?.isNotEmpty() ?: false) || (club?.timesMs?.isNotEmpty() ?: false)
        stepBackButton.isEnabled = hasSwing
        stepForwardButton.isEnabled = hasSwing
        playPauseButton.isEnabled = hasSwing
    }

    /** The moments numbered on the face-on picture, each a tap away, and what the picture rests on. */
    private fun renderClubMoments(club: ClubSwingAnalysis?) {
        val moments = clubGauges.moments
        clubMomentsSection.visibility = if (club != null && moments.isNotEmpty()) View.VISIBLE else View.GONE
        clubMomentRows.removeAllViews()
        if (club == null || moments.isEmpty()) return
        moments.forEachIndexed { k, moment ->
            val row = layoutInflater.inflate(R.layout.view_moment_row, clubMomentRows, false)
            row.findViewById<TextView>(R.id.momentRowNumber).text = "${k + 1}"
            row.findViewById<TextView>(R.id.momentRowName).text = moment.name
            row.findViewById<TextView>(R.id.momentRowNote).text = moment.note
            row.findViewById<TextView>(R.id.momentRowValue).text = moment.value
            row.setOnClickListener {
                pausePlayback()
                seekTo(club.timesMs[moment.index])
            }
            clubMomentRows.addView(row)
        }
        val ghosts = "Drag the clubhead to move through the swing, or tap its path to jump there. Faint lines are the club every ${ClubGaugesView.GHOST_MS} ms coming down: the wider apart, the faster. "
        if (clubGauges.isMeasured) {
            bindDropdown(
                faceOnInfo, HOW_TO_READ,
                ghosts + "To scale, from the sensor's own movement. Shaft angles are measured closely; where the hands and " +
                    "clubhead are can be a few inches off, more if you set up with your hands well ahead of the ball, because they're " +
                    "taken as straight above it. Past impact (dotted) the hands are a guess. Tap a line above to jump to it."
            )
        } else {
            bindDropdown(
                faceOnInfo, HANDS_MODELED,
                ghosts + "The sensor's movement couldn't be followed in this swing, so where the hands are (dashed) is modeled; " +
                    "the shaft's angle and speed are measured. Tap a line above to jump to it."
            )
        }
    }

    // --- Explanations folded away under one line ---

    /** Makes a view_dropdown open and close. It stays as it was left when the swing changes. */
    private fun setupDropdown(dropdown: View, title: String = HOW_TO_READ, text: String = "") {
        val header = dropdown.findViewById<View>(R.id.dropdownHeader)
        val body = dropdown.findViewById<View>(R.id.dropdownBody)
        fun show(open: Boolean) {
            body.visibility = if (open) View.VISIBLE else View.GONE
            dropdown.findViewById<View>(R.id.dropdownChevron).rotation = if (open) 180f else 0f
            ViewCompat.setStateDescription(header, if (open) "Open" else "Closed")
        }
        show(false)
        header.setOnClickListener { show(body.visibility != View.VISIBLE) }
        bindDropdown(dropdown, title, text)
    }

    private fun bindDropdown(dropdown: View, title: String, text: String) {
        dropdown.findViewById<TextView>(R.id.dropdownTitle).text = title
        dropdown.findViewById<TextView>(R.id.dropdownBody).text = text
    }

    /** What the club path rests on, and the sensor distance it needs. */
    private fun renderPlaneCaption() {
        if (planeTrace.isMeasured) {
            bindDropdown(
                planeInfo, HOW_TO_READ,
                "Drag the clubhead to move through the swing. The path runs from address to impact, seen from straight behind, measured from the sensor's own " +
                    "movement. Expect it to be a few inches off, more with your hands well ahead of the ball at address: " +
                    "the target line comes from how the shaft sits there. A phone's video looks different, since the club " +
                    "swings toward the camera. Late in the downswing the sensor passes its limit, so part of the path is " +
                    "filled in to end at the ball. Dashed: the shaft's plane at address. Mirrored to a right-hander's view."
            )
        } else {
            bindDropdown(
                planeInfo, HANDS_MODELED,
                "Drag the clubhead to move through the swing. The path runs from address to impact, as a camera behind you would see it. The sensor's movement " +
                    "couldn't be followed in this swing, so where the hands are is modeled; the shaft's angle and the " +
                    "plane numbers are measured. Dashed: the shaft's plane at address. Mirrored to a right-hander's view."
            )
        }
        val inches = SensorPlacement.fromGripEndIn(SensorPlacement.belowHandsM)
        sensorSpotButton.text = if (SensorPlacement.savedM == null) {
            String.format("Sensor assumed %.0f in from the end of the grip · Tap to set yours", inches)
        } else {
            String.format("Sensor %.1f in from the end of the grip · Change", inches)
        }
    }

    /** Where the sensor sits on the shaft: measured once, and every swing's path is read with it. */
    private fun showSensorSpotDialog() {
        val content = layoutInflater.inflate(R.layout.dialog_sensor_spot, null)
        val input = content.findViewById<EditText>(R.id.sensorSpotInput)
        SensorPlacement.savedM?.let { input.setText(String.format(Locale.US, "%.1f", SensorPlacement.fromGripEndIn(it))) }
        input.setSelection(input.text.length)
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle("Where the sensor sits")
            .setView(content)
            .setPositiveButton("Save", null)
            .setNegativeButton("Cancel", null)
            .create()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.setOnShowListener {
            input.requestFocus()
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val inches = input.text.toString().trim().replace(',', '.').toFloatOrNull()
                if (inches == null || inches !in SensorPlacement.MIN_IN..SensorPlacement.MAX_IN) {
                    input.error = String.format("Between %.0f and %.0f inches", SensorPlacement.MIN_IN, SensorPlacement.MAX_IN)
                } else {
                    dialog.dismiss()
                    SensorPlacement.save(this, SensorPlacement.belowHandsFor(inches))
                    renderPlaneCaption()
                    // Read again with the new distance: the swing on show, and the averages behind it.
                    shownEntry?.takeIf { it.file.exists() }?.let { openHistoryEntry(it) }
                    analyzeActivePlayer()
                }
            }
        }
        dialog.show()
    }

    /**
     * Sample index of key moment [slot]: takeaway, top, peak speed, then max open (hip) or impact
     * (club); [MOMENT_CLUB_TURNS] only where the shaft turned around apart from the top.
     */
    private fun momentIndex(hip: SwingAnalysis?, club: ClubSwingAnalysis?, slot: Int): Int? {
        if (slot == MOMENT_CLUB_TURNS) return club?.phases?.let { p -> p.turnaround.takeIf { it != p.top } }
        if (club != null) {
            val p = club.phases ?: return null
            return when (slot) {
                0 -> p.takeaway
                1 -> p.top
                2 -> p.peakSpeed
                else -> p.impact
            }
        }
        val p = hip?.phases ?: return null
        return when (slot) {
            0 -> p.takeaway
            1 -> p.top
            2 -> p.peakSpeed
            else -> p.maxOpen.takeIf { hip.turnDeg[it] < -1f }
        }
    }

    private fun seekTo(tMs: Long) {
        shownGauges.seekTo(tMs)
        // A pair: the timeline runs on the club recording's clock; the hips' is offset from it.
        val club = currentClubAnalysis
        if (currentAnalysis != null && club != null) {
            pairOffsetMs?.let { swingGauges.seekTo(tMs + it) }
        }
        // The timeline runs on the club's clock whenever there's a club swing.
        if (club != null) {
            planeTrace.setPositionMs(tMs)
            liftChart.setPositionMs(tMs)
        }
        swingTimeline.positionMs = tMs
    }

    private fun stepFrame(direction: Int) {
        pausePlayback()
        shownGauges.neighbourTimeMs(direction)?.let { seekTo(it) }
    }

    private fun jumpToMoment(slot: Int) {
        val times = currentClubAnalysis?.timesMs ?: currentAnalysis?.timesMs ?: return
        val index = momentIndex(currentAnalysis, currentClubAnalysis, slot) ?: return
        pausePlayback()
        seekTo(times[index])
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
        val kind = activeKind
        wifiSession.getWithHeaders(endpointUrl(base, "/capture")) { response ->
            if (response != null) {
                onDumpReceived(response.body, SyncStamp.fromHeaders(response::header), kind)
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
                showRecordButtonLabel(
                    when {
                        standPending -> standLabel()
                        handsFree -> "Start"
                        else -> "Record"
                    },
                    17f
                )
            }
            RecordPhase.STANDING -> {
                // Older club firmware can't say how a twirl is going: the ring pulses instead.
                if (twirling && liveMotion == false) recordRing.showActive() else recordRing.showProgress(autoSettleProgress)
                showRecordButtonLabel(standLabel(), 17f)
            }
            RecordPhase.AUTO_SETTLING -> {
                recordRing.showProgress(autoSettleProgress)
                showRecordButtonLabel("Settling", 17f)
            }
            RecordPhase.AUTO_RECORDING -> {
                recordRing.showActive()
                showRecordButtonLabel("Swing!", 24f)
            }
            RecordPhase.AUTO_RESET -> {
                recordRing.reset()
                showRecordButtonLabel("Saved", 17f)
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
        updateStandRow()
    }

    private fun standLabel() = when {
        twirling && clubTwirl.goingAgain -> "Twirl more"
        twirling -> if (clubTwirl.onSecondSide) "Twirl 2/2" else "Twirl 1/2"
        rig == Rig.CLUB -> "Twirl"
        hipStage == HipStage.HINGE -> "Hinge"
        else -> "Stand tall"
    }

    private fun showRecordButtonLabel(label: String, sizeSp: Float) {
        recordButton.text = label
        recordButton.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
    }

    private fun updateRecordHint() {
        updateLastClubReadingsButton()
        recordHint.text = when (recordPhase) {
            RecordPhase.STANDING -> when {
                twirling -> (motionHint ?: twirlPrompt()) + " · tap to skip"
                hipStage == HipStage.HINGE -> (hingeHint ?: "Hinge forward from the hips into your address posture, hips level, and hold until it buzzes") +
                    " · tap to skip"
                bothSensors -> standLeanWarningDeg?.let { "The hip sensor leans $it° — clip it on upright · tap to skip" }
                    ?: "Stand up straight and hold still · tap to skip"
                else -> standLeanWarningDeg?.let { "The sensor leans $it° — clip it on upright · tap to skip" }
                    ?: "Stand up straight and hold still · tap to skip"
            }
            RecordPhase.COUNTDOWN -> "Get set at address…"
            RecordPhase.CALIBRATING -> "Calibrating — hold your address position"
            RecordPhase.SWING_NOW -> "Recording — swing now"
            RecordPhase.AUTO_SETTLING -> "Hold still over the ball · tap to stop"
            RecordPhase.AUTO_RECORDING -> "Recording — swing now"
            RecordPhase.AUTO_RESET -> "Swing saved · step away, then settle over your next ball"
            RecordPhase.IDLE -> when (connectionState) {
                SensorConnectionState.DISCONNECTED -> if (bothSensors) {
                    "Turn on your hotspot (${SensorKind.HOTSPOT_SSID}), switch both sensors on, then connect"
                } else {
                    "Connect your sensor to start recording"
                }
                SensorConnectionState.JOINING_WIFI -> joiningLabel
                SensorConnectionState.SESSION_ACTIVE -> when {
                    standPending && bothSensors -> "Tap, then stand tall — then twirl the club"
                    standPending && activeKind == SensorKind.CLUB -> "Strap the sensor on, then tap and twirl the club"
                    standPending -> "Clip the sensor on ${roster.active.name}, then tap and stand up straight"
                    handsFree -> "Tap Start, then settle into your address"
                    else -> "Tap to calibrate, then swing"
                }
                SensorConnectionState.ENDING_SESSION -> "Ending session…"
            }
        }
        updateLockStatus()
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
                SensorConnectionState.JOINING_WIFI -> joiningLabel to R.color.status_pending
                SensorConnectionState.SESSION_ACTIVE ->
                    (if (onHotspot) "Connected · on your hotspot" else "Connected · ${activeKind.ssid}") to R.color.status_ok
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
            sensorLogButton.visibility = if (state == SensorConnectionState.SESSION_ACTIVE) View.VISIBLE else View.GONE
            sensorLogButton.isEnabled = true
            // Switching sensors only while disconnected: the session belongs to this one.
            sensorSwitchPill.visibility = if (state == SensorConnectionState.DISCONNECTED) View.VISIBLE else View.GONE
            sensorCalibratePill.visibility = if (state == SensorConnectionState.SESSION_ACTIVE) View.VISIBLE else View.GONE
            if (state != SensorConnectionState.SESSION_ACTIVE) accelCalDialog?.dismiss()

            recordButton.isEnabled = state == SensorConnectionState.SESSION_ACTIVE
            recordRing.setArmed(state == SensorConnectionState.SESSION_ACTIVE)
            // Lost or ended the connection: stop listening (the sensor can't be told).
            if (state != SensorConnectionState.SESSION_ACTIVE && autoSessionActive) {
                stopAutoSession(notifySensor = false)
            }
            if (state != SensorConnectionState.SESSION_ACTIVE && standCheckActive) endStandCheck()
            if (state != SensorConnectionState.SESSION_ACTIVE && clubBaseUrl != null) stopClubFollow(notifySensor = false)
            // The clip may sit differently next time; each connection takes a fresh reading.
            if (state == SensorConnectionState.DISCONNECTED) {
                // Whatever already downloaded is kept.
                flushWaitingRecordings()
                onHotspot = false
                standingReading = null
                hingeReading = null
                clubStandingReading = null
                motionInFlight = false
                liveMotion = null
                swingsSinceReading = 0
                // A different sensor may answer next time.
                accelCals = emptyMap()
                if (standPending) {
                    standPending = false
                    applyRecordPhaseVisuals()
                }
            }
            updateRecordHint()
            updateStandRow()
            updateAccelCalText()
        }
    }

    /**
     * The sensors look for the phone's hotspot for their first minute switched on, then
     * fall back to their own network. So: look on the hotspot first; a lone sensor not
     * there is joined on its own network. Both sensors need the hotspot (a phone joins
     * one network at a time).
     */
    private fun connectToSensor() {
        val wanted = rig.kinds
        joiningLabel = if (bothSensors) "Looking for both sensors on your hotspot…" else "Looking for the sensor…"
        setConnectionState(SensorConnectionState.JOINING_WIFI)
        // Unbound, so requests to the hotspot's addresses go out on the hotspot.
        wifiSession.disconnect()
        Thread {
            val found = SensorFinder.find(this, wanted)
            runOnUiThread { onSensorsFound(found) }
        }.start()
    }

    private fun onSensorsFound(result: SensorFinder.Result) {
        if (connectionState != SensorConnectionState.JOINING_WIFI || isDestroyed) return
        val found = result.urls
        if (found.keys.containsAll(rig.kinds)) {
            onHotspot = true
            pendingBaseUrl = found.getValue(rig.primary)
            setConnectionState(SensorConnectionState.SESSION_ACTIVE)
            clubBaseUrl = if (bothSensors) found.getValue(SensorKind.CLUB) else null
            onSessionStarted()
            return
        }
        if (!bothSensors) {
            joinSensorNetwork(activeKind)
            return
        }
        setConnectionState(SensorConnectionState.DISCONNECTED)
        val twice = result.duplicated
        if (twice != null) showSameUnitHelp(twice) else showHotspotHelp(found.keys)
    }

    /** Both boards are on the hotspot, but both say they're [kind]: one has the wrong sketch. */
    private fun showSameUnitHelp(kind: SensorKind) {
        val other = SensorKind.values().first { it != kind }
        val name = kind.title.lowercase(Locale.getDefault())
        val otherName = other.title.lowercase(Locale.getDefault())
        MaterialAlertDialogBuilder(this)
            .setTitle("Both sensors say they're the $name")
            .setMessage(
                "Two sensors are on your hotspot, but both are running the $name's firmware. " +
                    "Flash the one you use as the $otherName with the sketch in ${other.firmwareFolder}, then try again."
            )
            .setPositiveButton("Try again") { _, _ -> connectToSensor() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** No more BLE handshake -- the AP's credentials are fixed, so just join directly. */
    private fun joinSensorNetwork(kind: SensorKind) {
        pendingBaseUrl = SensorKind.BASE_URL
        joiningLabel = "Joining ${kind.ssid}…"
        setConnectionState(SensorConnectionState.JOINING_WIFI)
        wifiSession.connect(
            ssid = kind.ssid,
            pass = SensorKind.PASSWORD,
            onConnected = {
                setConnectionState(SensorConnectionState.SESSION_ACTIVE)
                runOnUiThread { onSessionStarted() }
            },
            onFailed = {
                pendingBaseUrl = null
                setConnectionState(SensorConnectionState.DISCONNECTED)
                runOnUiThread {
                    Toast.makeText(
                        this,
                        "Couldn't find the ${kind.title.lowercase(Locale.getDefault())} on your hotspot or join ${kind.ssid}. Is it on?",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        )
    }

    /** Main thread, connected. */
    private fun onSessionStarted() {
        healthWarned.clear()
        sensorUnitChecked = false
        if (bothSensors) startClubFollow()
        // An uncalibrated accelerometer is offered its calibration first (the stand-up
        // reading is itself an accelerometer reading); then the stand check, first thing
        // on every connection, while the golfer is standing up (or has the club in hand) anyway.
        offerAccelCalThen { startStandCheck() }
    }

    // --- Accelerometer calibration ---

    /** The address [kind] answers on this session, or null if it isn't connected. */
    private fun baseUrlFor(kind: SensorKind): String? = when {
        connectionState != SensorConnectionState.SESSION_ACTIVE -> null
        bothSensors && kind == SensorKind.CLUB -> clubBaseUrl
        kind in rig.kinds -> pendingBaseUrl
        else -> null
    }

    private fun recordAccelCal(kind: SensorKind, cal: AccelCal) {
        if (accelCals[kind] == cal) return
        accelCals = accelCals + (kind to cal)
        updateAccelCalText()
    }

    /** "Accelerometer calibrated", or with both sensors, each one's state. */
    private fun updateAccelCalText() {
        val kinds = SensorKind.values().filter { it in rig.kinds }
        val cals = accelCals
        if (connectionState != SensorConnectionState.SESSION_ACTIVE || kinds.none { it in cals }) {
            accelCalText.visibility = View.GONE
            return
        }
        fun state(kind: SensorKind) = when (cals[kind]?.ok) {
            true -> "calibrated"
            false -> "not calibrated"
            null -> "not known"
        }
        accelCalText.text = if (kinds.size == 1) {
            "Accelerometer ${state(kinds[0])}"
        } else {
            "Accelerometers: " + kinds.joinToString(" · ") { "${it.shortName.lowercase(Locale.getDefault())} ${state(it)}" }
        }
        accelCalText.visibility = View.VISIBLE
    }

    /**
     * On connect: asks each sensor whether it's calibrated, offers the calibration to any
     * that aren't (once per run of the app), then carries on with [then] either way.
     * Firmware without the calibration says nothing about it and isn't offered one.
     */
    private fun offerAccelCalThen(then: () -> Unit) {
        val bases = SensorKind.values().filter { it in rig.kinds }.mapNotNull { kind -> baseUrlFor(kind)?.let { kind to it } }
        if (bases.isEmpty()) return then()
        var waiting = bases.size
        bases.forEach { (kind, base) ->
            wifiSession.get(endpointUrl(base, "/status"), quiet = true) { body ->
                val cal = body?.let { SensorStatus.parse(it) }?.accelCal
                runOnUiThread {
                    cal?.let { recordAccelCal(kind, it) }
                    if (--waiting > 0) return@runOnUiThread
                    if (connectionState != SensorConnectionState.SESSION_ACTIVE || isDestroyed) return@runOnUiThread
                    val needed = bases.map { it.first }.filter { accelCals[it]?.ok == false && it !in accelCalOffered }
                    if (needed.isEmpty()) return@runOnUiThread then()
                    accelCalOffered += needed
                    val which = if (needed.size == 2) "Neither sensor's accelerometer is" else
                        "The ${needed[0].title.lowercase(Locale.getDefault())}'s accelerometer isn't"
                    MaterialAlertDialogBuilder(this)
                        .setTitle(if (needed.size == 2) "Calibrate the accelerometers?" else "Calibrate the accelerometer?")
                        .setMessage(
                            "$which calibrated yet, so everything measured against gravity (address posture, shaft " +
                                "angles, the plane) can be off by a degree or two.\n\nIt takes about a minute: you rest " +
                                "the sensor on a table in six positions. The sensor keeps the result, so it's a one-time job."
                        )
                        .setPositiveButton("Calibrate") { _, _ -> runAccelCal(needed, then) }
                        .setNegativeButton("Not now") { _, _ -> then() }
                        .setCancelable(false)
                        .show()
                }
            }
        }
    }

    /** The Calibrate pill: the sensor (or, with both, the one picked) is calibrated now. */
    private fun onCalibrateClicked() {
        if (accelCalActive) return
        if (autoSessionActive || standCheckActive || recordPhase != RecordPhase.IDLE) {
            Toast.makeText(this, "Finish or stop the recording first", Toast.LENGTH_SHORT).show()
            return
        }
        val afterwards = {
            // The stand-up reading was an accelerometer reading too: worth retaking.
            if (SensorKind.HIP in rig.kinds && standingReading != null && accelCals[SensorKind.HIP]?.ok == true) {
                Toast.makeText(this, "Tap Redo on the stand check so it's taken with the calibrated accelerometer", Toast.LENGTH_LONG).show()
            }
        }
        if (bothSensors && clubBaseUrl != null) {
            MaterialAlertDialogBuilder(this)
                .setTitle("Calibrate which sensor?")
                .setItems(arrayOf("Hip sensor", "Club sensor", "Both, one after the other")) { _, which ->
                    val kinds = when (which) {
                        0 -> listOf(SensorKind.HIP)
                        1 -> listOf(SensorKind.CLUB)
                        else -> listOf(SensorKind.HIP, SensorKind.CLUB)
                    }
                    runAccelCal(kinds, afterwards)
                }
                .show()
        } else {
            runAccelCal(listOf(activeKind), afterwards)
        }
    }

    /** Calibrates each of [queue] in turn, then runs [then] (not if the sensor disconnects meanwhile). */
    private fun runAccelCal(queue: List<SensorKind>, then: () -> Unit) {
        if (connectionState != SensorConnectionState.SESSION_ACTIVE || isDestroyed) {
            accelCalActive = false
            return
        }
        val kind = queue.firstOrNull()
        val base = kind?.let { baseUrlFor(it) }
        if (kind == null || base == null) {
            accelCalActive = false
            if (kind == null) then() else runAccelCal(queue.drop(1), then)
            return
        }
        accelCalActive = true
        accelCalDialog = AccelCalDialog(this, wifiSession, base, kind) { cal ->
            accelCalDialog = null
            cal?.let { recordAccelCal(kind, it) }
            runAccelCal(queue.drop(1), then)
        }.also { it.show() }
    }

    /**
     * Both sensors, not both found. Android doesn't let an app turn the hotspot on with
     * its own name and password, so this says how, and opens the hotspot settings.
     */
    private fun showHotspotHelp(found: Set<SensorKind>) {
        val seen = when {
            found.isEmpty() -> "Neither sensor is on your hotspot."
            SensorKind.HIP in found -> "The hip sensor answered on your hotspot, but the club sensor didn't."
            else -> "The club sensor answered on your hotspot, but the hip sensor didn't."
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Both sensors need your hotspot")
            .setMessage(
                "$seen\n\n" +
                    "1. Set your phone's hotspot name to \"${SensorKind.HOTSPOT_SSID}\" and its password to " +
                    "\"${SensorKind.HOTSPOT_PASS}\", on the 2.4 GHz band, and turn it on.\n" +
                    "2. Switch the sensors off and on again. They look for the hotspot for a minute after " +
                    "they're switched on, then start their own networks instead.\n" +
                    "3. Tap Try again."
            )
            .setPositiveButton("Try again") { _, _ -> connectToSensor() }
            .setNeutralButton("Hotspot settings") { _, _ -> openHotspotSettings() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** The phone's hotspot page where it has the usual one, else the network settings. */
    private fun openHotspotSettings() {
        val tether = Intent().setClassName("com.android.settings", "com.android.settings.TetherSettings")
        try {
            startActivity(tether)
        } catch (e: Exception) {
            try {
                startActivity(Intent(android.provider.Settings.ACTION_WIRELESS_SETTINGS))
            } catch (e2: Exception) {
                Toast.makeText(this, "Open Settings > Hotspot to turn it on", Toast.LENGTH_LONG).show()
            }
        }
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
        // Stop the sensor recording swings nobody will download.
        if (autoSessionActive) stopAutoSession(notifySensor = true)
        if (clubBaseUrl != null) stopClubFollow(notifySensor = true)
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

    /** Finished, as opposed to one long buzz for the next part. */
    private fun vibrateTwice() {
        getVibrator().vibrate(VibrationEffect.createWaveform(longArrayOf(0, 120, 100, 120), intArrayOf(0, 255, 0, 255), -1))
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
            // A hip recording: read as one (and filed with the hip swings) whichever sensor is picked.
            loadSwing(raw, selectedClub, saveToHistory = true, kind = SensorKind.HIP)
            Toast.makeText(this, "Loaded sample swing", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Couldn't load sample swing: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    /** Wi-Fi thread: a swing [kind] recorded, with where it sits on the shared clock ([stamp]). */
    private fun onDumpReceived(raw: String, stamp: SyncStamp?, kind: SensorKind) {
        // The session's stand-up / upright reading travels with the swing, so a replay
        // months from now still corrects for how the sensor sat that day. So does its
        // place on the shared clock, which lines a pair up again.
        val reading = if (bothSensors && kind == SensorKind.CLUB) clubStandingReading else standingReading
        val mountLine = reading?.let { if (kind == SensorKind.CLUB) ClubMount.csvLine(it) else BodyMount.csvLine(it, hingeReading) }.orEmpty()
        // And the accelerometer calibration the sensor applied (a note only: the data is already corrected).
        val calLine = accelCals[kind]?.csvLine().orEmpty()
        val tagged = (stamp?.csvLine().orEmpty()) + calLine + mountLine + raw
        val club = selectedClub
        if (bothSensors) {
            runOnUiThread { offerRecording(Recording(kind, tagged, stamp, club)) }
        } else {
            loadSwing(tagged, club, saveToHistory = true, kind = kind)
        }
    }

    /** A recording, analyzed (and saved, if asked), ready to show. */
    private class Prepared(
        val hip: SwingAnalysis?,
        val club: ClubSwingAnalysis?,
        val latest: LatestSwing?,
        val savedEntry: SwingHistoryEntry?,
        val sampleCount: Int
    )

    /**
     * Analyzes and shows one recording. [kind] is the sensor that recorded it, which
     * decides how it's read and which history it's saved to (a fresh capture: the
     * sensor in use; from history: the entry's own).
     */
    private fun loadSwing(
        raw: String,
        club: String,
        saveToHistory: Boolean,
        sourceEntry: SwingHistoryEntry? = null,
        kind: SensorKind = sourceEntry?.kind ?: activeKind
    ) {
        val prepared = if (kind == SensorKind.CLUB) {
            prepareClub(raw, club, saveToHistory, sourceEntry)
        } else {
            prepareHip(raw, club, saveToHistory, sourceEntry)
        }
        runOnUiThread {
            if (kind == SensorKind.CLUB && prepared.savedEntry != null) swingsSinceReading++
            showLoadedSwing(prepared.hip, prepared.club, prepared.latest, prepared.savedEntry, prepared.sampleCount)
        }
    }

    /**
     * Background thread. One swing both sensors recorded: each half analyzed (and saved
     * in its own history, under one shared time) and the two lined up on the shared clock.
     */
    private fun loadPair(
        hipRaw: String,
        clubRaw: String,
        club: String,
        saveToHistory: Boolean,
        hipEntry: SwingHistoryEntry? = null,
        clubEntry: SwingHistoryEntry? = null
    ) {
        val savedAt = if (saveToHistory) System.currentTimeMillis() else null
        val hip = prepareHip(hipRaw, club, saveToHistory, hipEntry, savedAt)
        val clubPart = prepareClub(clubRaw, club, saveToHistory, clubEntry, savedAt)
        val alignment = SwingPair.align(SyncStamp.fromCsv(hipRaw), SyncStamp.fromCsv(clubRaw))
        val hipAnalysis = hip.hip
        val clubAnalysis = clubPart.club
        val bothAligned = hipAnalysis != null && clubAnalysis != null && alignment != null
        val sequence = if (bothAligned) SwingPair.sequence(hipAnalysis!!, clubAnalysis!!, alignment!!.offsetMs) else null
        val takeaway = if (bothAligned) SwingPair.takeaway(hipAnalysis!!, clubAnalysis!!, alignment!!.offsetMs) else null
        val latest = if (hipAnalysis != null || clubAnalysis != null) {
            LatestSwing(
                club = club,
                timestampMillis = savedAt ?: hipEntry?.timestampMillis ?: clubEntry?.timestampMillis ?: System.currentTimeMillis(),
                hip = hipAnalysis,
                clubSwing = clubAnalysis,
                turnAverage = hip.latest?.turnAverage,
                tempoAverage = clubPart.latest?.tempoAverage,
                shaftSpeedAverage = clubPart.latest?.shaftSpeedAverage,
                consistency = clubPart.latest?.consistency,
                alignment = alignment,
                sequence = sequence,
                takeaway = takeaway
            )
        } else {
            null
        }
        runOnUiThread {
            if (clubPart.savedEntry != null) swingsSinceReading++
            summaryShowsHips = false
            showLoadedSwing(
                hipAnalysis, clubAnalysis, latest, hip.savedEntry ?: clubPart.savedEntry,
                maxOf(hip.sampleCount, clubPart.sampleCount),
                pairOffset = if (hipAnalysis != null && clubAnalysis != null) alignment?.offsetMs ?: 0L else null
            )
        }
    }

    /** A hip recording: analyzed, saved if asked ([timestampMillis]: the time to save it under). */
    private fun prepareHip(
        raw: String,
        club: String,
        saveToHistory: Boolean,
        sourceEntry: SwingHistoryEntry?,
        timestampMillis: Long? = null
    ): Prepared {
        val kind = SensorKind.HIP
        Log.d("MainActivity", "dump received (${kind.shortName}): ${raw.length} chars")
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

        // Analyzed here, off the main thread for live captures (this runs on the Wi-Fi
        // callback thread), since the club average may also parse other history files.
        val mount = BodyMount.fromCsv(raw)
        val analysis = if (samples.isEmpty()) null else SwingAnalysis.analyze(samples, matrices, mount)

        val store = storeFor(SensorKind.HIP)
        val savedEntry = if (saveToHistory && samples.isNotEmpty()) {
            store.save(raw, club, samples.last().tMs, samples.size, timestampMillis ?: System.currentTimeMillis())
        } else {
            null
        }
        val entry = savedEntry ?: sourceEntry
        if (entry != null && analysis != null) SwingMetrics.remember(entry, analysis, mount)

        val latest = analysis?.let {
            val otherTurns = store.list()
                .filter { other -> other.club == club && other.file.path != entry?.file?.path }
                .mapNotNull { other -> SwingMetrics.headlineFor(other) }
            LatestSwing(
                club = club,
                timestampMillis = entry?.timestampMillis ?: System.currentTimeMillis(),
                hip = it,
                clubSwing = null,
                turnAverage = if (otherTurns.isEmpty()) null else otherTurns.average().toFloat()
            )
        }
        return Prepared(analysis, null, latest, savedEntry, samples.size)
    }

    /** The club sensor's half of [loadSwing]: raw axes, the upright reading, the club's length. */
    private fun prepareClub(
        raw: String,
        club: String,
        saveToHistory: Boolean,
        sourceEntry: SwingHistoryEntry?,
        timestampMillis: Long? = null
    ): Prepared {
        val samples = ImuCsvParser.parse(raw)
        Log.d("MainActivity", "parsed ${samples.size} club samples")
        val mount = ClubMount.fromCsv(raw)
        val analysis = if (samples.isEmpty()) null else ClubSwingAnalysis.analyze(
            samples, mount, ClubCatalog.lengthMeters(club), SensorPlacement.forCsv(raw)
        )
        analysis?.let {
            Log.d(
                "MainActivity",
                "club swing: arc=${it.summary.backswingArcDeg} tempo=${it.summary.tempoRatio} " +
                    "peakShaft=${it.summary.peakShaftSpeedDps} impact=${it.quality.impactSource} frame=${it.quality.frameIssue}"
            )
        }

        val store = storeFor(SensorKind.CLUB)
        val savedEntry = if (saveToHistory && samples.isNotEmpty()) {
            store.save(raw, club, samples.last().tMs, samples.size, timestampMillis ?: System.currentTimeMillis())
        } else {
            null
        }
        val entry = savedEntry ?: sourceEntry
        if (entry != null && analysis != null) SwingMetrics.remember(entry, analysis, mount)

        val latest = analysis?.let {
            val shownAt = entry?.timestampMillis ?: System.currentTimeMillis()
            // This club's other real swings, newest first.
            val others = store.list()
                .filter { other -> other.club == club && other.file.path != entry?.file?.path }
                .mapNotNull { other ->
                    (SwingMetrics.summaryFor(other) as? ClubSwingAnalysis.Summary)?.takeIf { s -> s.counts }
                        ?.let { s -> other.timestampMillis to s }
                }
            fun average(pick: (ClubSwingAnalysis.Summary) -> Float?): Float? =
                others.mapNotNull { (_, s) -> pick(s) }.takeIf { values -> values.isNotEmpty() }?.average()?.toFloat()
            LatestSwing(
                club = club,
                timestampMillis = shownAt,
                hip = null,
                clubSwing = it,
                tempoAverage = average { s -> s.tempoRatio },
                shaftSpeedAverage = average { s -> s.peakShaftSpeedDps },
                // An older swing opened from history is read with the ones leading up to it.
                consistency = ClubConsistency.of(listOf(shownAt to it.summary) + others.filter { (at, _) -> at <= shownAt })
            )
        }
        return Prepared(null, analysis, latest, savedEntry, samples.size)
    }

    /** The active player's swings from [kind]: [historyStore] when that's the sensor in use. */
    private fun storeFor(kind: SensorKind) =
        if (kind == historyStore.kind) historyStore else SwingHistoryStore(this, roster.activeId, kind)

    /**
     * Main thread: puts a just-analyzed swing on screen, whichever sensor it's from -- or
     * both, lined up by [pairOffset] (hip time = club time + it).
     */
    private fun showLoadedSwing(
        hip: SwingAnalysis?,
        club: ClubSwingAnalysis?,
        latest: LatestSwing?,
        savedEntry: SwingHistoryEntry?,
        sampleCount: Int,
        pairOffset: Long? = null
    ) {
        pausePlayback()
        currentAnalysis = hip
        currentClubAnalysis = club
        pairOffsetMs = pairOffset
        showSwing(hip, club)
        if (connectionState == SensorConnectionState.SESSION_ACTIVE) recordButton.isEnabled = true
        // Hands-free carries straight on to the next swing (the sensor is waiting for
        // the golfer to step away); status polls take it from here, so don't flash
        // "Start" in between.
        if (autoSessionActive) {
            if (savedEntry != null) sessionSwings++
            setRecordPhase(RecordPhase.AUTO_RESET)
        } else if (!standCheckActive) {
            setRecordPhase(RecordPhase.IDLE)
        }

        latestSwing = latest
        if (savedEntry != null) shownEntry = savedEntry
        renderSummary()
        if (savedEntry != null) onHistoryChanged()

        if (sampleCount == 0) {
            swingStatusText.text = "No samples parsed"
            seekTo(0)
            return
        }

        val durationMs = shownGauges.totalDurationMs()
        swingStatusText.text = if (hip != null && club != null) {
            String.format("%.1fs · hips + club", durationMs / 1000f)
        } else {
            String.format("%.1fs · %d samples", durationMs / 1000f, sampleCount)
        }
        seekTo(0)
        playFromCurrent()
        scrollToResults()
    }

    // --- Latest swing: headline, cautions, insights ---

    private fun renderSummary() {
        val latest = latestSwing
        summaryCard.visibility = if (latest == null) View.GONE else View.VISIBLE
        if (latest == null) return

        val clubName = ClubCatalog.displayName(latest.club)
        val now = Calendar.getInstance()
        val timeFormat = if (latest.timestampMillis >= startOfDay(now, 0)) "h:mm a" else "MMM d, h:mm a"
        summaryMeta.text = "$clubName · ${SimpleDateFormat(timeFormat, Locale.getDefault()).format(Date(latest.timestampMillis))}"

        // Both sensors: one card, either sensor's numbers, and the sequence only the pair gives.
        summaryPairToggle.visibility = if (latest.isPair) View.VISIBLE else View.GONE
        if (latest.isPair) highlightSegment(listOf(summaryShowClub, summaryShowHips), if (summaryShowsHips) summaryShowHips else summaryShowClub)
        renderSequence(latest)
        renderTakeaway(latest)

        latest.clubSwing?.takeIf { !(latest.isPair && summaryShowsHips) }?.let {
            renderClubSummary(it, clubName, latest)
            return
        }
        summaryConsistency.visibility = View.GONE
        summaryClubDetails.visibility = View.GONE
        val hip = latest.hip ?: return
        val s = hip.summary
        val q = hip.quality

        summaryHeroLabel.text = "Peak hip turn"
        summaryPeakTurn.text = String.format("%.0f°", s.peakTurnDeg)

        // Neutral styling on purpose: more turn isn't automatically better.
        val avg = latest.turnAverage
        summaryDelta.text = when {
            avg == null -> "First $clubName swing"
            abs(s.peakTurnDeg - avg) < 0.5f -> "Right on your $clubName avg"
            s.peakTurnDeg > avg -> String.format("▲ %.1f° vs %s avg", s.peakTurnDeg - avg, clubName)
            else -> String.format("▼ %.1f° vs %s avg", avg - s.peakTurnDeg, clubName)
        }

        renderWarnings(q)
        renderInsights(s, q)
        renderDataLine(q.sampleRateHz, q.sampleCount, q.hasGaps, q.maxGapMs)
    }

    /**
     * Both sensors: the order things happen in. A good downswing goes from the ground up --
     * hips turn back toward the target before the club finishes going back, and their
     * speed peaks before the club's -- and the hips are already open at impact.
     */
    private fun renderSequence(latest: LatestSwing) {
        val seq = latest.sequence
        summarySequence.visibility = if (latest.isPair) View.VISIBLE else View.GONE
        if (!latest.isPair) return

        /** "Hips first · 40 ms" style reading of a lead; null when not measured. */
        fun lead(ms: Long?): String = when {
            ms == null -> "—"
            abs(ms) < 10L -> "Together"
            ms > 0L -> "Hips first"
            else -> "Club first"
        }

        val transition = seq?.transitionLeadMs
        bindInsight(
            sequenceTransition, R.drawable.ic_hips, "Transition",
            lead(transition),
            when {
                transition == null -> "Needs a full swing on both"
                abs(transition) < 10L -> "Hips and club turned back together"
                transition > 0L -> "Hips turned back ${transition} ms before the club did"
                else -> "Club turned back ${-transition} ms before the hips"
            },
            when {
                transition == null -> null
                transition >= 10L -> R.color.status_ok
                transition > -10L -> R.color.status_pending
                else -> R.color.status_alert
            }
        )

        val peaks = seq?.speedPeakLeadMs
        bindInsight(
            sequencePeaks, R.drawable.ic_bolt, "Speed peaks",
            lead(peaks),
            when {
                peaks == null -> "Needs a full swing on both"
                abs(peaks) < 10L -> "Hip and club speed peaked together"
                peaks > 0L -> "Hip speed peaked ${peaks} ms before the club's"
                else -> "Club speed peaked ${-peaks} ms before the hips'"
            },
            when {
                peaks == null -> null
                peaks >= 10L -> R.color.status_ok
                peaks > -10L -> R.color.status_pending
                else -> R.color.status_alert
            }
        )

        val open = seq?.hipsOpenAtImpactDeg
        bindInsight(
            sequenceHipsOpen, R.drawable.ic_rotate, "Hips at impact",
            when {
                open == null -> "—"
                abs(open) < 1f -> "Square"
                open > 0f -> String.format("%.0f° open", open)
                else -> String.format("%.0f° closed", -open)
            },
            when {
                open == null -> "Impact not found on both"
                open > 0f -> "Turned past address toward the target"
                else -> "Still turned away from the target"
            }
        )

        val speed = seq?.hipSpeedAtImpactDps
        val peakHipSpeed = latest.hip?.summary?.peakHipSpeedDegPerSec
        bindInsight(
            sequenceHipSpeed, R.drawable.ic_timer, "Hip speed at impact",
            speed?.let { valueWithUnit(String.format("%.0f", it), "°/s") } ?: "—",
            when {
                speed == null -> "Impact not found on both"
                peakHipSpeed != null && peakHipSpeed > 0f ->
                    String.format("%.0f%% of their peak · still turning through the ball", 100f * speed / peakHipSpeed)
                else -> "How fast the hips still turned"
            }
        )

        val alignment = latest.alignment
        val note = when {
            alignment == null -> "The two recordings couldn't be lined up (no shared clock), so the sequence isn't measured."
            !alignment.exact -> "The club sensor had lost the hip sensor's clock, so these timings are approximate (a few ms)."
            else -> null
        }
        sequenceNote.visibility = if (note == null) View.GONE else View.VISIBLE
        sequenceNote.text = note.orEmpty()
    }

    /**
     * Both sensors: the first move. Do the hips and club start back together (one piece)
     * or do the arms take it away alone?
     */
    private fun renderTakeaway(latest: LatestSwing) {
        summaryTakeaway.visibility = if (latest.isPair) View.VISIBLE else View.GONE
        if (!latest.isPair) return
        val t = latest.takeaway
        val clubSwing = latest.clubSwing

        // Who moved first.
        val lead = t?.startLeadMs
        bindInsight(
            takeawayStart, R.drawable.ic_hips, "First move",
            when {
                lead == null -> "—"
                abs(lead) <= SwingPair.TOGETHER_MS -> "Together"
                lead > 0L -> "Hips first"
                else -> "Hands first"
            },
            when {
                lead == null -> "Needs a takeaway on both"
                abs(lead) <= SwingPair.TOGETHER_MS -> "Hips and club started back within ${SwingPair.TOGETHER_MS} ms"
                lead > 0L -> "Hips started $lead ms before the club"
                else -> "Club started ${-lead} ms before the hips turned"
            },
            when {
                lead == null -> null
                lead < -SwingPair.TOGETHER_MS * 2 -> R.color.status_alert
                lead < -SwingPair.TOGETHER_MS -> R.color.status_pending
                else -> R.color.status_ok
            }
        )

        // Connection: how much the hips had turned by the time the shaft was level.
        val hips = t?.hipTurnAtShaftLevelDeg
        bindInsight(
            takeawayHips, R.drawable.ic_rotate, "Hips at shaft level",
            hips?.let { String.format("%.0f°", it) } ?: "—",
            when {
                hips == null -> "Club didn't reach shaft level"
                hips < SwingPair.HIPS_ARMS_ONLY_DEG -> "Arms only — the hips hadn't joined in"
                hips < SwingPair.HIPS_LITTLE_DEG -> "Mostly arms — the hips barely turned"
                hips <= SwingPair.HIPS_EARLY_DEG -> "Turning together with the club"
                else -> "Hips well ahead of the club"
            },
            when {
                hips == null -> null
                hips < SwingPair.HIPS_ARMS_ONLY_DEG -> R.color.status_alert
                hips < SwingPair.HIPS_LITTLE_DEG -> R.color.status_pending
                hips <= SwingPair.HIPS_EARLY_DEG -> R.color.status_ok
                else -> R.color.status_pending
            }
        )

        // Pace: how long the club took to get halfway back.
        val pace = t?.toShaftLevelMs
        bindInsight(
            takeawayPace, R.drawable.ic_timer, "To shaft level",
            pace?.let { String.format("%.2f s", it / 1000f) } ?: "—",
            clubSwing?.summary?.backswingMs?.let { back ->
                pace?.let { String.format("of a %.2f s backswing", back / 1000f) }
            } ?: "From the first move"
        )

        val notes = listOfNotNull(
            "The club wasn't twirled on connect, so club angles are rougher than usual.".takeIf {
                clubSwing?.quality?.shaftFromReading == false
            },
            "Timing between the sensors is approximate (the club sensor had lost the hip sensor's clock).".takeIf {
                latest.alignment?.exact == false
            }
        )
        takeawayNote.visibility = if (notes.isEmpty()) View.GONE else View.VISIBLE
        takeawayNote.text = notes.joinToString(" ")
    }

    private fun renderDataLine(rateHz: Float, samples: Int, hasGaps: Boolean, maxGapMs: Long) {
        val gaps = if (hasGaps) "longest gap $maxGapMs ms" else "no gaps"
        // The Preview player's swings are made up: said so wherever their numbers show.
        val simulated = if (PreviewAccount.isPreview(this, roster.active)) "Simulated preview swing · " else ""
        summaryDataLine.text = simulated + String.format(
            Locale.getDefault(), "%d Hz · %,d samples · %s", rateHz.roundToInt(), samples, gaps
        )
    }

    // --- Latest club swing ---

    /**
     * The club card leads with tempo, the club's surest number, with the shaft's speed, release
     * timing, plane and top in the tiles under it, then how repeatable they are. The face,
     * clubhead speed and shaft lean at impact aren't shown: setup by hand can't pin them down
     * closely enough to coach from.
     */
    private fun renderClubSummary(a: ClubSwingAnalysis, clubName: String, latest: LatestSwing) {
        val averageTempo = latest.tempoAverage
        val s = a.summary
        val q = a.quality
        val tempo = s.tempoRatio
        summaryPeakTurn.text = tempo?.let { String.format("%.1f:1", it) } ?: "—"
        summaryHeroLabel.text = "Tempo · back to down"
        summaryDelta.text = when {
            tempo == null -> if (q.swingDetected) "Needs a full swing" else "No swing found"
            averageTempo == null -> "First $clubName swing"
            abs(tempo - averageTempo) < 0.05f -> "Right on your $clubName avg"
            else -> String.format("%+.1f vs %s avg", tempo - averageTempo, clubName)
        }

        renderClubWarnings(q)
        renderClubInsights(s, q, latest.club, clubName, latest.shaftSpeedAverage)
        renderConsistency(latest.consistency, s, clubName)
        renderClubDetails(s)
        renderDataLine(q.sampleRateHz, q.sampleCount, q.hasGaps, q.maxGapMs)
    }

    private fun renderClubWarnings(q: ClubSwingAnalysis.Quality) {
        val messages = buildList {
            when (q.frameIssue) {
                ClubSwingAnalysis.FrameIssue.NO_GRAVITY -> add(
                    "There's no still moment at address to tell which way is up, so plane and arc " +
                        "can't be measured. Hold the club still behind the ball until the cue."
                )
                ClubSwingAnalysis.FrameIssue.SHAFT_VERTICAL -> add(
                    "The shaft stood almost straight up at address, so there's no telling where the target is. " +
                        "Sole the club behind the ball before you swing."
                )
                null -> if (!q.swingDetected) {
                    add("No clear swing found — the club swung back less than ${ClubSwingAnalysis.MIN_SWING_ARC_DEG.toInt()}°.")
                }
            }
            if (q.swingDetected && q.impactSource == ClubSwingAnalysis.ImpactSource.SHAFT_RETURN) add(
                "No ball strike found (a practice swing?), so impact is taken where the shaft came back to " +
                    "address. The downswing time may read a few milliseconds long."
            )
            if (q.frameIssue == null && !q.shaftFromReading) add(
                "No twirl for this swing, so the shaft's line through the sensor was guessed at " +
                    "address. Twirl the club on connect (or tap Redo) for exact plane and shaft angles."
            )
            if (q.movedAtSetup) add(
                String.format(
                    "The club was moving at address (%.0f°/s), so plane and shaft angles may be off. Hold still until the cue.",
                    q.setupMotionDps
                )
            )
            q.gyroSaturatedAtDps?.let {
                add(String.format("The swing hit the sensor's %.0f°/s limit — the real speed was higher.", it))
            }
            if (q.hasGaps) add("The sensor dropped samples (longest gap ${q.maxGapMs} ms); angles may be slightly off.")
        }
        showWarnings(messages)
    }

    private fun renderClubInsights(
        s: ClubSwingAnalysis.Summary,
        q: ClubSwingAnalysis.Quality,
        clubCode: String,
        clubName: String,
        averageSpeed: Float?
    ) {
        val clipped = q.gyroSaturatedAtDps != null

        // How fast the shaft itself turned, straight from the gyro. The raw number means little
        // on its own, so it's read against the player's other swings with this club.
        val peak = s.peakShaftSpeedDps
        val speedChange = if (peak != null && averageSpeed != null && averageSpeed > 0f && !clipped) {
            (peak / averageSpeed - 1f) * 100f
        } else {
            null
        }
        val rawSpeed = peak?.let { String.format(if (clipped) "%,.0f+" else "%,.0f", it) }
        bindInsight(
            insightSpeed, R.drawable.ic_bolt, "Peak shaft speed",
            when {
                rawSpeed == null -> "—"
                speedChange == null -> valueWithUnit(rawSpeed, "°/s")
                abs(speedChange) < 1f -> "On average"
                speedChange > 0f -> String.format("%.0f%% faster", speedChange)
                else -> String.format("%.0f%% slower", -speedChange)
            },
            when {
                rawSpeed == null -> "Downswing not captured"
                speedChange != null && abs(speedChange) < 1f -> "for your $clubName · $rawSpeed°/s"
                speedChange != null -> "than your $clubName avg · $rawSpeed°/s"
                clipped -> "Past the sensor's limit"
                else -> "First $clubName swing"
            }
        )

        // When the shaft was fastest: an early peak means it was already slowing by the ball.
        // A practice swing has no strike to time it against, only where the shaft came back.
        val early = s.peakSpeedBeforeImpactMs.takeIf { !clipped }
        bindInsight(
            insightSetup, R.drawable.ic_wave, "Release timing",
            when {
                early == null -> "—"
                early == 0L -> "At impact"
                else -> valueWithUnit("$early", "ms early")
            },
            when {
                clipped -> "Past the sensor's speed limit"
                early == null -> "Downswing not captured"
                q.impactSource == ClubSwingAnalysis.ImpactSource.SHAFT_RETURN -> "Approximate · no ball strike"
                early >= RELEASE_EARLY_MS -> "Shaft was slowing by the ball"
                else -> "Shaft fastest close to the ball"
            }
        )

        // The times behind the tempo.
        bindInsight(
            insightTempo, R.drawable.ic_timer, "Swing time",
            s.downswingMs?.let { down -> s.backswingMs?.let { back -> String.format("%.2f s", (back + down) / 1000f) } } ?: "—",
            if (s.backswingMs != null && s.downswingMs != null) {
                String.format("%.2f s back · %.2f s down", s.backswingMs / 1000f, s.downswingMs / 1000f)
            } else {
                "Needs a full swing"
            }
        )

        // Swing plane: the downswing's tilt against the backswing's.
        val shift = s.planeShiftDeg
        bindInsight(
            insightPosture, R.drawable.ic_level, "Plane shift",
            shift?.let { ClubConsistency.Stat.PLANE_SHIFT.words(it) } ?: "—",
            if (shift == null) "Needs a full swing" else "Coming down vs going back"
        )

        // At the top: where the club is as the hands start down, against a target short of parallel for it.
        val atTop = s.shaftAtTopDeg
        val arc = s.backswingArcDeg
        val target = ClubCatalog.topTargetShortOfParallelDeg(clubCode)
        val targetText = if (target.start <= 0f) {
            String.format("target parallel to %.0f° short", target.endInclusive)
        } else {
            String.format("target %.0f–%.0f° short", target.start, target.endInclusive)
        }
        bindInsight(
            insightLeadHip, R.drawable.ic_club, "At the top",
            when {
                atTop != null -> ClubConsistency.Stat.AT_TOP.words(atTop)
                arc != null -> "Short swing"
                else -> "—"
            },
            when {
                arc == null -> "Needs a full swing"
                atTop == null -> "Shaft wasn't past vertical · $targetText"
                s.topFromHands -> "As your hands start down · $targetText"
                else -> "Deepest point · $targetText"
            },
            when {
                atTop == null -> null
                atTop in target -> R.color.status_ok
                // Past parallel: an overswing.
                atTop < -TOP_PAST_PARALLEL_ALERT_DEG -> R.color.status_alert
                else -> R.color.status_pending
            }
        )

        // The narrowing at the top: the club still going back while the hands have started down.
        val lag = s.transitionLagMs
        bindInsight(
            insightRange, R.drawable.ic_timer, "Transition lag",
            when {
                lag == null -> "—"
                abs(lag) < KeyMoments.LAG_TOGETHER_MS -> "Together"
                else -> valueWithUnit("${abs(lag)}", "ms")
            },
            when {
                lag == null -> if (arc == null) "Needs a full swing" else "Hands couldn't be tracked"
                abs(lag) < KeyMoments.LAG_TOGETHER_MS -> "Hands and club changed direction as one"
                lag > 0L -> "Club kept going back after your hands started down"
                else -> "Club started down before your hands"
            }
        )
    }

    /** How repeatable the last few swings with this club were: what varies most, then every swing as a dot. */
    private fun renderConsistency(c: ClubConsistency?, shown: ClubSwingAnalysis.Summary, clubName: String) {
        summaryConsistency.visibility = View.VISIBLE
        val enough = if (c == null) View.GONE else View.VISIBLE
        consistencyHeadline.visibility = enough
        consistencyChart.visibility = enough
        consistencyInfo.visibility = enough
        // The swing on show leads the list, unless it wasn't a full one.
        consistencyChart.setData(c, if (shown.counts) 0 else null)
        consistencyNote.visibility = if (c?.variesMost == null) View.VISIBLE else View.GONE
        if (c == null) {
            consistencyTitle.text = "Consistency"
            consistencyNote.text = "Shows how repeatable you are after ${ClubConsistency.MIN_SWINGS} full swings with your $clubName."
            return
        }
        consistencyTitle.text = "Consistency · last ${c.swings} swings"
        consistencyHeadline.text = when (c.variesMost) {
            ClubConsistency.Stat.TEMPO -> "Your tempo varies the most"
            ClubConsistency.Stat.AT_TOP -> "Your position at the top varies the most"
            ClubConsistency.Stat.PLANE_SHIFT -> "Your plane shift varies the most"
            ClubConsistency.Stat.SHAFT_SPEED -> "Your shaft speed varies the most"
            null -> "Steady across the board"
        }
        consistencyNote.text = "Your swings are as alike as the sensor can tell."
    }

    /** Numbers that back up the tiles but don't say much alone, folded away until asked for. */
    private fun renderClubDetails(s: ClubSwingAnalysis.Summary) {
        summaryClubDetails.visibility = View.VISIBLE
        clubDetailsRows.removeAllViews()
        fun row(label: String, value: Float?, note: String) =
            addStatRow(clubDetailsRows, label, value?.let { String.format("%.0f°", it) } ?: "—", note)
        row("Shaft at address", s.addressShaftAngleDeg, "From the ground")
        row("Backswing length", s.backswingArcDeg, "At its deepest, around the hands · 270° is about parallel")
        row("Backswing plane", s.backswingPlaneDeg, "Tilt from the ground")
        row("Downswing plane", s.downswingPlaneDeg, "Tilt from the ground")
    }

    private fun addStatRow(parent: LinearLayout, label: String, value: String, note: String?) {
        val row = LayoutInflater.from(this).inflate(R.layout.view_stat_row, parent, false)
        row.findViewById<TextView>(R.id.statRowLabel).text = label
        row.findViewById<TextView>(R.id.statRowValue).text = value
        row.findViewById<TextView>(R.id.statRowNote).apply {
            visibility = if (note == null) View.GONE else View.VISIBLE
            text = note
        }
        parent.addView(row)
    }

    private fun renderWarnings(q: SwingAnalysis.Quality) {
        val messages = buildList {
            if (!q.swingDetected) add("No clear swing found — the hips turned less than ${SwingAnalysis.MIN_SWING_TURN_DEG.toInt()}°.")
            when (q.postureIssue) {
                SwingAnalysis.PostureIssue.NO_GRAVITY -> add(
                    "Bend and hip height need gravity in the accelerometer data, but this capture has it " +
                        "subtracted out (the sensor's calibration removes it). Turn, speed and tempo are unaffected."
                )
                SwingAnalysis.PostureIssue.NOT_UPRIGHT -> add(
                    String.format(
                        "The sensor was tilted %.0f° from upright at address, so bend and hip height are hidden. Check it sits flat on the belt.",
                        q.addressTiltDeg
                    )
                )
                null -> {}
            }
            if (q.movedAtSetup) add(
                String.format(
                    "You were moving at address (%.0f°/s), so setup numbers may be off. Hold still until the cue.",
                    q.setupMotionDps
                )
            )
            q.gyroSaturatedAtDps?.let {
                add(String.format("Hip speed hit the sensor's %.0f°/s limit — the real peak was higher.", it))
            }
            if (q.hasGaps) add("The sensor dropped samples (longest gap ${q.maxGapMs} ms); angles may be slightly off.")
        }
        showWarnings(messages)
    }

    private fun showWarnings(messages: List<String>) {
        summaryWarnings.removeAllViews()
        summaryWarnings.visibility = if (messages.isEmpty()) View.GONE else View.VISIBLE
        val inflater = LayoutInflater.from(this)
        messages.forEach { message ->
            val row = inflater.inflate(R.layout.item_insight_warning, summaryWarnings, false)
            row.findViewById<TextView>(R.id.warningText).text = message
            summaryWarnings.addView(row)
        }
    }

    private fun renderInsights(s: SwingAnalysis.Summary, q: SwingAnalysis.Quality) {
        // Peak hip speed: the fastest the pelvis rotates on the way down.
        val speed = s.peakHipSpeedDegPerSec
        bindInsight(
            insightSpeed, R.drawable.ic_bolt, "Peak hip speed",
            when {
                speed == null -> "—"
                q.gyroSaturatedAtDps != null -> valueWithUnit(String.format("%.0f+", speed), "°/s")
                else -> valueWithUnit(String.format("%.0f", speed), "°/s")
            },
            s.peakSpeedAfterTopMs?.let { String.format("%.2f s after the top", it / 1000f) } ?: "Downswing not captured"
        )

        // Hip tempo: backswing time vs. top-to-peak-speed time. Compare to yourself.
        bindInsight(
            insightTempo, R.drawable.ic_timer, "Hip tempo",
            s.tempoRatio?.let { String.format("%.1f : 1", it) } ?: "—",
            if (s.backswingMs != null && s.peakSpeedAfterTopMs != null) {
                String.format("%.2f s back · %.2f s to peak", s.backswingMs / 1000f, s.peakSpeedAfterTopMs / 1000f)
            } else {
                "Needs a full swing"
            }
        )

        // Setup posture, measured against gravity at address.
        val setupBend = s.setupForwardBendDeg
        val setupLead = s.setupLeadHipUpDeg
        bindInsight(
            insightSetup, R.drawable.ic_angle, "Setup posture",
            setupBend?.let { String.format("%.0f° bend", it) } ?: "—",
            when {
                setupLead == null -> postureUnavailable(q)
                abs(setupLead) < 1f -> "Hips level"
                setupLead > 0f -> String.format("Lead hip %.0f° higher", setupLead)
                else -> String.format("Lead hip %.0f° lower", -setupLead)
            }
        )

        // Posture through the downswing: forward bend lost by peak hip speed (early extension).
        val loss = s.bendLossDeg
        val (postureValue, postureDetail, postureStatus) = when {
            loss == null -> Triple("—", if (q.postureAvailable) "Needs a full swing" else postureUnavailable(q), null)
            loss < SwingAnalysis.BEND_LOSS_SLIGHT_DEG -> Triple(
                "Held",
                if (loss < -1f) String.format("Bend increased %.0f°", -loss) else "Bend kept through the downswing",
                R.color.status_ok
            )
            loss < SwingAnalysis.BEND_LOSS_CLEAR_DEG -> Triple("Slight loss", String.format("Lost %.0f° of forward bend", loss), R.color.status_pending)
            else -> Triple("Early extension", String.format("Lost %.0f° of forward bend", loss), R.color.status_alert)
        }
        bindInsight(insightPosture, R.drawable.ic_level, "Downswing posture", postureValue, postureDetail, postureStatus)

        // Lead hip height at peak speed (near impact), with the top for context.
        val leadAtSpeed = s.leadHipUpAtPeakSpeedDeg
        val leadAtTop = s.leadHipUpAtTopDeg
        bindInsight(
            insightLeadHip, R.drawable.ic_hips, "Lead hip",
            when {
                leadAtSpeed == null -> "—"
                abs(leadAtSpeed) < 1f -> "Level"
                leadAtSpeed > 0f -> String.format("%.0f° higher", leadAtSpeed)
                else -> String.format("%.0f° lower", -leadAtSpeed)
            },
            when {
                leadAtSpeed == null -> if (q.postureAvailable) "Needs a full swing" else postureUnavailable(q)
                leadAtTop == null -> "at peak hip speed"
                abs(leadAtTop) < 1f -> "at peak speed · level at the top"
                leadAtTop > 0f -> String.format("at peak speed · %.0f° higher at top", leadAtTop)
                else -> String.format("at peak speed · %.0f° lower at top", -leadAtTop)
            }
        )

        // Rotation range: backswing turn plus how far the hips open past address.
        bindInsight(
            insightRange, R.drawable.ic_rotate, "Rotation range",
            s.rotationRangeDeg?.let { String.format("%.0f°", it) } ?: "—",
            if (s.maxOpenDeg != null) String.format("%.0f° back · %.0f° open", s.peakTurnDeg, s.maxOpenDeg) else "Needs a full swing"
        )
    }

    /** Short tile detail for why a posture number is missing. */
    private fun postureUnavailable(q: SwingAnalysis.Quality) = when (q.postureIssue) {
        SwingAnalysis.PostureIssue.NO_GRAVITY -> "Needs gravity in sensor data"
        else -> "Sensor wasn't upright"
    }

    private fun bindInsight(tile: View, iconRes: Int, label: String, value: CharSequence, detail: String, statusColor: Int? = null) {
        tile.findViewById<ImageView>(R.id.insightIcon).setImageResource(iconRes)
        tile.findViewById<TextView>(R.id.insightLabel).text = label
        tile.findViewById<TextView>(R.id.insightValue).text = value
        tile.findViewById<TextView>(R.id.insightDetail).text = detail
        val dot = tile.findViewById<View>(R.id.insightStatusDot)
        if (statusColor == null) {
            dot.visibility = View.GONE
        } else {
            dot.visibility = View.VISIBLE
            (dot.background.mutate() as? GradientDrawable)?.setColor(color(statusColor))
        }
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
        val total = shownGauges.totalDurationMs()
        if (total <= 0 || !hasShownSwing) return

        // Pressing play at the very end replays from the start.
        if (swingTimeline.positionMs >= total) seekTo(0)
        val startMs = swingTimeline.positionMs.coerceIn(0, total).toInt()
        playbackAnimator?.cancel()

        val animator = ValueAnimator.ofInt(startMs, total.toInt())
        animator.duration = (((total - startMs) / playbackSpeed).toLong()).coerceAtLeast(1)
        animator.interpolator = LinearInterpolator()
        animator.addUpdateListener { anim ->
            seekTo((anim.animatedValue as Int).toLong())
        }
        animator.addListener(object : Animator.AnimatorListener {
            override fun onAnimationStart(animation: Animator) {}
            override fun onAnimationEnd(animation: Animator) {
                isPlaying = false
                showPlayIcon(playing = false)
            }
            override fun onAnimationCancel(animation: Animator) {}
            override fun onAnimationRepeat(animation: Animator) {}
        })
        animator.start()

        playbackAnimator = animator
        isPlaying = true
        showPlayIcon(playing = true)
    }

    private fun pausePlayback() {
        playbackAnimator?.cancel()
        playbackAnimator = null
        isPlaying = false
        showPlayIcon(playing = false)
    }

    private fun showPlayIcon(playing: Boolean) {
        playPauseButton.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
        playPauseButton.contentDescription = if (playing) "Pause" else "Play"
    }

    override fun onDestroy() {
        super.onDestroy()
        pausePlayback()
        autoSessionActive = false
        standCheckActive = false
        handler.removeCallbacks(statusPoll)
        handler.removeCallbacks(clubPoll)
        handler.removeCallbacks(pairTimeout)
        wifiSession.disconnect()
        soundPool.release()
    }
}
