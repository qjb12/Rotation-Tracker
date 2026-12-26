package com.example.rotationtracker

import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.roundToInt

/**
 * The guided 6-position accelerometer calibration for one sensor (see [AccelCal] and the
 * firmware's ACCELEROMETER CALIBRATION notes): an intro, one step per pose, then the solve.
 *
 * Each pose is measured by the sensor (GET /accelcal?pose=N, which waits for a still
 * second and answers within ~5 s). Between measurements the dialog polls /status to show
 * which face is up right now, so the golfer can find each pose without knowing the axes.
 * [onFinished] gets the new calibration, or null if it was cancelled or didn't complete.
 */
class AccelCalDialog(
    private val activity: AppCompatActivity,
    private val wifi: WifiSessionManager,
    private val baseUrl: String,
    private val kind: SensorKind,
    private val onFinished: (AccelCal?) -> Unit
) {
    private companion object {
        const val LIVE_POLL_MS = 500L
        const val INTRO = -1
        const val SOLVING = 6
    }

    private val handler = Handler(Looper.getMainLooper())
    private val poses = AccelCal.Pose.values()

    /** [INTRO], a pose index 0..5, or [SOLVING] (also the result screen). */
    private var step = INTRO

    /** The poses to measure before solving: all six, or one axis's two after a refused solve. */
    private var firstPose = 0
    private var lastPose = 5
    private var busy = false
    private var solved = false
    private var closed = false
    private var livePollInFlight = false
    private var result: AccelCal? = null

    private lateinit var dialog: AlertDialog
    private lateinit var stepText: TextView
    private lateinit var titleText: TextView
    private lateinit var bodyText: TextView
    private lateinit var liveText: TextView
    private lateinit var progress: LinearProgressIndicator
    private lateinit var resultText: TextView
    private val primary: Button get() = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
    private val secondary: Button get() = dialog.getButton(AlertDialog.BUTTON_NEGATIVE)

    private val livePoll = object : Runnable {
        override fun run() {
            if (closed) return
            pollUpFace()
            handler.postDelayed(this, LIVE_POLL_MS)
        }
    }

    fun show() {
        dialog = MaterialAlertDialogBuilder(activity)
            .setTitle("Calibrate the ${kind.title.lowercase(Locale.getDefault())}")
            .setView(buildContent())
            .setPositiveButton("Start", null)
            .setNegativeButton("Cancel", null)
            .setCancelable(false)
            .create()
        dialog.setOnShowListener {
            // Set here so a tap doesn't close the dialog: each button decides for itself.
            primary.setOnClickListener { onPrimary() }
            secondary.setOnClickListener { dialog.dismiss() }
            showIntro()
        }
        dialog.setOnDismissListener {
            closed = true
            handler.removeCallbacksAndMessages(null)
            onFinished(result)
        }
        dialog.show()
        // A box sitting still must not start a hands-free recording.
        wifi.get(url("/auto?on=0"), quiet = true) {}
        handler.post(livePoll)
    }

    /** Closes it (e.g. the sensor disconnected); [onFinished] still runs. */
    fun dismiss() {
        if (!closed) dialog.dismiss()
    }

    private fun url(path: String) = baseUrl.trimEnd('/') + path

    private fun buildContent(): View {
        val pad = dp(24)
        return LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, dp(8), pad, dp(4))
            stepText = text(R.style.Text_Overline).also { addView(it) }
            titleText = text(R.style.Text_TitleLarge).also { addView(it, margins(top = 4)) }
            bodyText = text(R.style.Text_Body).also { addView(it, margins(top = 8)) }
            liveText = text(R.style.Text_Caption).also { addView(it, margins(top = 12)) }
            progress = LinearProgressIndicator(activity).apply {
                isIndeterminate = true
                visibility = View.INVISIBLE
            }.also { addView(it, margins(top = 12)) }
            resultText = text(R.style.Text_Body).also { addView(it, margins(top = 8)) }
        }
    }

    private fun text(style: Int) = TextView(activity, null, 0, style)

    private fun margins(top: Int) = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply { topMargin = dp(top) }

    private fun dp(value: Int) =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), activity.resources.displayMetrics).roundToInt()

    private fun color(res: Int) = ContextCompat.getColor(activity, res)

    // --- Steps ---

    private fun showIntro() {
        step = INTRO
        stepText.text = "Accelerometer · about a minute"
        titleText.text = "Six still positions"
        bodyText.text = "Take the sensor off ${if (kind == SensorKind.CLUB) "the club" else "your belt"} and rest it on a " +
            "flat, steady table. You'll turn it so each side faces straight up in turn, and the sensor " +
            "measures a still second in each position.\n\nIf its case has no flat sides, do this before " +
            "closing it up, with the sensor board taped squarely to a small box.\n\nIt works out its own offsets and scales and " +
            "keeps them, so this only needs doing once."
        liveText.text = ""
        showResult(null)
        primary.text = "Start"
        secondary.visibility = View.VISIBLE
    }

    private fun showPose(note: String? = null) {
        val pose = poses[step]
        stepText.text = "Step ${step + 1} of ${poses.size}"
        titleText.text = "${pose.face} up"
        bodyText.text = "${pose.howTo} Let go, then tap Measure."
        liveText.text = ""
        showResult(note, ok = true)
        primary.text = "Measure"
        primary.isEnabled = true
    }

    private fun onPrimary() {
        if (busy) return
        when {
            solved -> dialog.dismiss()
            step == INTRO -> { step = 0; showPose() }
            step in poses.indices -> measure(poses[step])
            else -> { step = firstPose; showPose() }     // the solve was turned down
        }
    }

    private fun measure(pose: AccelCal.Pose) {
        setBusy(true, "Measuring — keep your hands off it…")
        wifi.get(url("/accelcal?pose=${pose.number}"), quiet = true) { body ->
            val reply = body?.let { AccelCal.parsePose(it) }
            activity.runOnUiThread {
                if (closed) return@runOnUiThread
                setBusy(false)
                val tilt = reply?.acc?.let { AccelCal.tiltDeg(pose, it) } ?: 0f
                when {
                    reply == null -> showResult(
                        "No answer from the sensor. Is it still connected? If its firmware is older than this " +
                            "app, reflash it.", ok = false
                    )
                    !reply.ok -> showResult(AccelCal.rejection(pose, reply), ok = false)
                    // Measuring again replaces the reading the sensor just kept.
                    tilt > AccelCal.MAX_TILT_DEG -> showResult(
                        "${pose.face} is up but tilted ${tilt.roundToInt()}°. Square the sensor up to under " +
                            "${AccelCal.MAX_TILT_DEG.roundToInt()}°, the closer to 0° the better, then measure again.",
                        ok = false
                    )
                    else -> {
                        primary.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        step++
                        if (step <= lastPose) showPose("${pose.face} measured.") else solve()
                    }
                }
            }
        }
    }

    private fun solve() {
        step = SOLVING
        stepText.text = "Step ${poses.size} of ${poses.size}"
        titleText.text = "Working it out"
        bodyText.text = ""
        liveText.text = ""
        setBusy(true, "Saving the calibration on the sensor…")
        wifi.get(url("/accelcal?solve=1"), quiet = true) { body ->
            val reply = body?.let { AccelCal.parseSolve(it) }
            activity.runOnUiThread {
                if (closed) return@runOnUiThread
                setBusy(false)
                val cal = reply?.cal
                if (reply != null && reply.ok && cal != null && cal.ok) {
                    result = cal
                    solved = true
                    showSolved(cal)
                } else {
                    titleText.text = "Not saved"
                    showResult(reply?.let { AccelCal.solveRejection(it) } ?: "No answer from the sensor.", ok = false)
                    // The sensor keeps the other poses, so one bad axis means redoing just its two.
                    val axis = reply?.axisIndex
                    firstPose = if (axis == null) 0 else axis * 2
                    lastPose = if (axis == null) poses.lastIndex else axis * 2 + 1
                    primary.text = if (axis == null) "Start over" else "Redo ${"XYZ"[axis]}"
                }
            }
        }
    }

    private fun showSolved(cal: AccelCal) {
        titleText.text = "Calibrated"
        val worst = cal.offset.maxOf { abs(it) }
        val tiltDeg = Math.toDegrees(atan((worst / AccelCal.STANDARD_G).toDouble()))
        bodyText.text = String.format(
            Locale.US,
            "Saved on the sensor and in use from now on. The biggest error it corrects is worth about %.1f° of tilt.",
            tiltDeg
        )
        val table = String.format(
            Locale.US,
            "           X        Y        Z\nOffset  %+.3f   %+.3f   %+.3f  m/s²\nScale   %.4f   %.4f   %.4f",
            cal.offset[0], cal.offset[1], cal.offset[2], cal.scale[0], cal.scale[1], cal.scale[2]
        )
        liveText.text = table
        liveText.typeface = Typeface.MONOSPACE
        showResult(null)
        primary.text = "Done"
        secondary.visibility = View.GONE
    }

    private fun setBusy(on: Boolean, message: String? = null) {
        busy = on
        progress.visibility = if (on) View.VISIBLE else View.INVISIBLE
        primary.isEnabled = !on
        if (message != null) showResult(message, ok = true)
    }

    private fun showResult(message: String?, ok: Boolean = true) {
        resultText.text = message.orEmpty()
        resultText.visibility = if (message.isNullOrEmpty()) View.GONE else View.VISIBLE
        resultText.setTextColor(color(if (ok) R.color.ink_secondary else R.color.status_alert))
    }

    // --- Which face is up right now ---

    private fun pollUpFace() {
        if (busy || livePollInFlight || step !in poses.indices) return
        livePollInFlight = true
        wifi.get(url("/status"), quiet = true) { body ->
            val gravity = body?.let { SensorStatus.parse(it) }?.gravity
            activity.runOnUiThread {
                livePollInFlight = false
                if (closed || busy || step !in poses.indices) return@runOnUiThread
                val want = poses[step].face
                liveText.text = when (val up = gravity?.let { AccelCal.upFace(it) }) {
                    null -> if (gravity == null) "" else "Up now: no side straight up"
                    want -> {
                        val tilt = AccelCal.tiltDeg(poses[step], gravity)
                        "Up now: $up · tilted ${tilt.roundToInt()}°" + if (tilt <= AccelCal.MAX_TILT_DEG) " ✓" else ""
                    }
                    else -> "Up now: $up"
                }
            }
        }
    }
}
