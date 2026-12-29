package com.example.rotationtracker

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Everything the app concludes from one club-sensor swing. The sensor is strapped to the
 * shaft, so it turns with the club: the gyro shows how the shaft swings and how the club
 * rolls about its own shaft, which is the face opening and closing.
 *
 * The frame comes from calibration, never from assumed axes:
 *  - the shaft axis, from the twirl (or an old session's upright reading) taken on
 *    connect ([ClubMount]); without one, the sensor axis nearest vertical at address
 *    stands in for it;
 *  - "up", from gravity while still at address;
 *  - the target, from the backswing: the clubhead always swings back away from it, so
 *    this works for either hand without being told which.
 * The sensors can't see the target, so the face is always taken as aimed square at it at
 * address, and every face number is measured against that address. Which way the face
 * points on the club is measured, from the rock ([ClubMount.toeAxis]), when there is one:
 * the target line then runs square to the face itself, so a forward press doesn't skew it,
 * and the takeaway's leading edge is the real one. Without it the face is taken as square
 * to the shaft's upright plane at address.
 *
 * Per-sample series:
 *  - arc: where the club is in the swing, as a face-on camera sees it. The clubhead's
 *    angle around the hands from address, + going back: 90 with the shaft level halfway
 *    back, 180 pointing straight up, about 270 at a parallel top; back through 0 at the
 *    bottom and negative into the follow-through.
 *  - face rotation: the club's roll about its own shaft since address, + = opening,
 *    against a face kept square to the plane the shaft swung up on.
 *  - face angle: where the face points against the target line, + = open; only while
 *    the face is roughly level (around address and impact), NaN elsewhere.
 *  - shaft speed: how fast the shaft itself swings (rotation across the shaft).
 *  - leading edge: the line from heel to toe, seen down the target line, in degrees from
 *    vertical: 0 = toe straight up, + = tipped toward the ground on the far side from the
 *    golfer, - = past toe-up. Read at shaft level in the takeaway (when it looks along
 *    the line), it says square, toe-up or rolled open.
 *
 * The accelerometer tops out at 16 g, which a shaft passes partway through the downswing, so
 * no angle here relies on it once the club is moving; only the club path does ([ClubTrack]),
 * which allows for it. Impact is found from the shock of
 * the strike in the gyro; a practice swing with no ball has none, and impact is then
 * taken where the shaft passes its address angle.
 */
class ClubSwingAnalysis private constructor(
    val timesMs: LongArray,
    val arcDeg: FloatArray,
    val faceRotationDeg: FloatArray,
    val faceAngleDeg: FloatArray,
    val shaftSpeedDps: FloatArray,
    /** Shaft direction (clubhead to grip) each sample, along the address frame's target axis. */
    val shaftAlongTarget: FloatArray,
    /** ... along the level axis pointing from the ball toward the golfer. */
    val shaftTowardGolfer: FloatArray,
    /** ... and up. */
    val shaftUp: FloatArray,
    /** Leading edge from vertical, down the line (see above); NaN without a frame. */
    val leadingEdgeDeg: FloatArray,
    /**
     * The plane the shaft is swinging on at each moment, as its tilt from the ground
     * (what a down-the-line camera sees when that plane runs along the target line). NaN
     * while the shaft swings too slowly for its plane to mean anything (address, the
     * turn at the top, the finish) and without a frame.
     */
    val planeDeg: FloatArray,
    /**
     * Shaft lift: how far the shaft has swung up and down, in degrees since the recording
     * began, + = up the backswing -- only the part of its swing about the level line square
     * to the target, not its turn round the body (about the vertical). A steep, armsy
     * backswing piles it up; a flat, turning one less so. Zeros without a frame.
     */
    val shaftLiftDeg: FloatArray,
    /** The club's length, as given to [analyze]. */
    val clubLengthM: Float,
    /**
     * Where the face aimed at address against the target axis of the shaft series above,
     * turned toward the golfer, in degrees. That axis is square to the shaft's own upright
     * plane, which a forward press swings round; with the face measured (the rock), this
     * turns the series onto the face's real target line. 0 without it.
     */
    val aimYawDeg: Float,
    val phases: Phases?,
    val summary: Summary,
    val quality: Quality,
    /** Where the hands and club went, address to impact; null when the recording can't support it. */
    val track: ClubTrack? = null
) {

    /** Sample indices of the swing's key moments. */
    data class Phases(
        val takeaway: Int,
        /**
         * The top: where the swing changes direction, the hands starting down ([ClubTrack.handsTurn]).
         * The club lags them, so it's still going back. Where the hands couldn't be tracked,
         * the same as [turnaround].
         */
        val top: Int,
        /** Where the shaft itself stops going back: its deepest point. Swing times and planes split here. */
        val turnaround: Int,
        /** Fastest the shaft swings on the way down; null if the downswing wasn't captured. */
        val peakSpeed: Int?,
        /** Ball strike, or where the shaft passed its address angle; null if it never came back down. */
        val impact: Int?
    )

    enum class ImpactSource {
        /** The strike's shock showed in the gyro: impact is known to the millisecond. */
        STRIKE,
        /** No strike (a practice swing): where the shaft passed its address angle, a few ms after impact would be. */
        SHAFT_RETURN
    }

    /** Why there's no swing frame to measure in. */
    enum class FrameIssue {
        /** No still, ~1 g accelerometer reading at address to find "up" from. */
        NO_GRAVITY,
        /** The shaft was almost vertical at address, so there's no telling where the target is. */
        SHAFT_VERTICAL
    }

    /** Headline numbers. Anything that can't be measured for this swing is null. */
    data class Summary(
        /** How far round the club went: the arc at its deepest, where the shaft turns around. */
        val backswingArcDeg: Float?,
        val backswingMs: Long?,
        /** The shaft's turnaround to impact. */
        val downswingMs: Long?,
        val tempoRatio: Float?,
        val peakShaftSpeedDps: Float?,
        val shaftSpeedAtImpactDps: Float?,
        /** How long before impact the shaft peaked (+ = peaked early, speed bled off by impact). */
        val peakSpeedBeforeImpactMs: Long?,
        /** Estimated clubhead speed: shaft speed at impact times the club's reach. */
        val clubSpeedMph: Float?,
        /** Face at impact against where it aimed at address (taken as square to the target), + = open. */
        val faceAtImpactDeg: Float?,
        /**
         * Shaft lean at address seen face-on, against the face's square line: + = hands
         * ahead of the clubhead. Needs the rock reading.
         */
        val addressShaftLeanDeg: Float?,
        /** Roll about the shaft by the top, + = opened. */
        val faceRotationAtTopDeg: Float?,
        /** Roll from the top to impact, + = closed by that much. */
        val faceClosureDeg: Float?,
        /** Fastest the face closed in the downswing. */
        val peakClosureRateDps: Float?,
        /** Shaft lean at impact against address, + = hands further ahead of the clubhead. */
        val shaftLeanAtImpactDeg: Float?,
        /** Shaft angle from the ground at impact against address, + = more upright. */
        val shaftAngleChangeAtImpactDeg: Float?,
        /** Shaft angle from the ground at address (the club's lie as you set it). */
        val addressShaftAngleDeg: Float?,
        /** Tilt of the plane the shaft swings in, from the ground. */
        val backswingPlaneDeg: Float?,
        val downswingPlaneDeg: Float?,
        /**
         * Clubhead against the hands at the top ([Phases.top]): + = short of parallel, - = past
         * it. Null if it hadn't got past vertical by then.
         */
        val shaftAtTopDeg: Float?,
        /** The top is where the hands started down, not (for want of that) the shaft's deepest point. */
        val topFromHands: Boolean = false,
        /** How long the shaft kept going back after the hands started down; - = the shaft turned first. */
        val transitionLagMs: Long? = null
    ) : SwingSummary {
        /** A swing was found and the club came back down through the ball. */
        override val counts: Boolean get() = downswingMs != null

        /** Downswing plane against the backswing's: + = steeper coming down, - = flatter. */
        val planeShiftDeg: Float?
            get() = if (backswingPlaneDeg != null && downswingPlaneDeg != null) downswingPlaneDeg - backswingPlaneDeg else null
    }

    data class Quality(
        val sampleCount: Int,
        val sampleRateHz: Float,
        val maxGapMs: Long,
        val hasGaps: Boolean,
        /** Full-scale limit (deg/s) the gyro was pinned at, or null if it never clipped. */
        val gyroSaturatedAtDps: Float?,
        /** Peak rotation rate while the club should have been still at address. */
        val setupMotionDps: Float,
        val movedAtSetup: Boolean,
        /** Average accelerometer magnitude while still at address (~9.81 when gravity is present). */
        val addressAccelMs2: Float,
        val frameIssue: FrameIssue?,
        /** The shaft axis came from the twirl (or upright reading), not a guess. */
        val shaftFromReading: Boolean,
        /** Which way the face points came from the sole reading, not from assuming it square at address. */
        val faceFromReading: Boolean,
        val impactSource: ImpactSource?,
        /** Milliseconds the accelerometer sat at its 16 g limit (expected in a full swing). */
        val accelClippedMs: Int,
        val swingDetected: Boolean
    )

    companion object {
        /** A club arc smaller than this isn't treated as a swing (a putt or a waggle). */
        const val MIN_SWING_ARC_DEG = 30f
        /** Rotation above this before takeaway means the club wasn't still at address. */
        const val SETUP_MOTION_LIMIT_DPS = 20f
        /** The club is clearly on its way once it turns this fast. */
        private const val TAKEAWAY_MOTION_DPS = 60f
        private const val GRAVITY_MIN_MS2 = 8.8f
        private const val GRAVITY_MAX_MS2 = 10.8f
        /** Below this (sin of ~15 deg) the shaft stood too close to vertical at address to find the target. */
        private const val MIN_SHAFT_TILT_SIN = 0.26f
        /** The face counts as level enough to have a heading while within ~60 deg of level. */
        private const val FACE_LEVEL_MIN = 0.5f
        /** Readings at or past this are the accelerometer's 16 g limit. */
        private const val ACCEL_CLIP_MS2 = 150f

        /**
         * A strike shows as a jump in the gyro far sharper than anything the swing itself
         * does: per millisecond, at least this much and [STRIKE_JERK_RATIO] times the
         * downswing's typical change. Starting points, to be tuned against real strikes.
         */
        const val STRIKE_MIN_JERK_DPS = 250f
        const val STRIKE_JERK_RATIO = 6f
        /** How far past the shaft's return to address a strike is still looked for. */
        private const val STRIKE_SEARCH_PAST_RETURN_MS = 60L

        /**
         * At impact the hands are moving too, so the clubhead travels further per degree of
         * shaft rotation than the club's length alone: roughly the club plus this much.
         */
        const val EFFECTIVE_ARM_M = 0.35f
        private const val MPS_TO_MPH = 2.23694f

        /**
         * [samples] in raw sensor axes (no swapXAndYAxes). [mount] is the session's upright
         * reading, if one was taken; [clubLengthM] scales the club speed estimate, and with
         * [belowHandsM] (the sensor's distance down the shaft from the hands) places the club path.
         */
        fun analyze(
            samples: List<ImuSample>,
            mount: ClubMount? = null,
            clubLengthM: Float = ClubCatalog.DEFAULT_LENGTH_M,
            belowHandsM: Float = SensorPlacement.DEFAULT_M
        ): ClubSwingAnalysis {
            // Every angle and the tracked path come from this one orientation, so they agree.
            val matrices = OrientationEstimator.fromGyro(samples)
            val n = samples.size
            val times = LongArray(n) { samples[it].tMs }
            val gyroSaturatedAt = SwingAnalysis.detectGyroSaturation(samples)

            val setupEnd = setupWindowEnd(samples)
            val accel = averageAccel(samples, setupEnd)
            val accelMagnitude = accel?.let { length(it) } ?: 0f
            // A still accelerometer reads 1 g pointing away from the ground: true up.
            val up = if (accel != null && accelMagnitude in GRAVITY_MIN_MS2..GRAVITY_MAX_MS2) normalize(accel) else null
            // Pointing up the shaft (clubhead to grip): the grip is above the clubhead at
            // address, which settles a twirl's axis (the same spun either way up).
            val shaft = (mount?.shaftAxis ?: up?.let { ClubMount.guessedShaftAxis(it) })?.let { normalize(it) }
                ?.let { s -> if (up != null && dot(s, up) < 0f) scale(s, -1f) else s }

            // Speed and roll need only the shaft axis: the gyro already reads in the sensor's frame.
            val shaftSpeed = FloatArray(n)
            val rollRate = FloatArray(n)
            if (shaft != null) {
                for (i in 0 until n) {
                    val w = gyro(samples[i])
                    val along = dot(w, shaft)
                    rollRate[i] = along
                    shaftSpeed[i] = length(sub(w, scale(shaft, along)))
                }
            }

            var setupMotion = 0f
            for (i in 0 until setupEnd.coerceAtMost(n)) setupMotion = max(setupMotion, length(gyro(samples[i])))
            val accelClipped = samples.count { maxOf(abs(it.ax), abs(it.ay), abs(it.az)) >= ACCEL_CLIP_MS2 }

            val frameIssue = when {
                up == null || shaft == null -> FrameIssue.NO_GRAVITY
                length(cross(shaft, up)) < MIN_SHAFT_TILT_SIN -> FrameIssue.SHAFT_VERTICAL
                else -> null
            }
            fun quality(impactSource: ImpactSource?, swingDetected: Boolean) = assessQuality(
                samples, gyroSaturatedAt, setupMotion, accelMagnitude, frameIssue, mount != null,
                frameIssue == null && mount?.toeAxis != null, impactSource, accelClipped, swingDetected
            )
            if (frameIssue != null || n == 0 || up == null || shaft == null) {
                val zeros = FloatArray(n)
                return ClubSwingAnalysis(
                    times, zeros, zeros, FloatArray(n) { Float.NaN }, shaftSpeed, zeros, zeros, zeros,
                    FloatArray(n) { Float.NaN }, FloatArray(n) { Float.NaN }, zeros, clubLengthM, 0f, null, EMPTY_SUMMARY,
                    quality(null, false)
                )
            }

            // --- The address frame ---
            val s = shaft
            val u = up
            // Level, square to the vertical plane the shaft stands in at address: the
            // target line, one way or the other.
            val across = normalize(cross(s, u))
            // Level, from the ball toward the golfer's hands.
            val golfer = normalize(sub(s, scale(u, dot(s, u))))
            val shaftNow = Array(n) { multiplyVec(matrices[it], s) }

            // Clubhead around the hands as seen face-on (the vertical plane along the
            // target line): 0 hanging down at address.
            val rawArc = FloatArray(n)
            var previous = 0f
            for (i in 0 until n) {
                val sh = shaftNow[i]
                // The clubhead is down the shaft from the hands: -sh.
                var angle = deg(atan2(-dot(sh, across), dot(sh, u)))
                if (i > 0) {
                    while (angle - previous > 180f) angle -= 360f
                    while (angle - previous < -180f) angle += 360f
                }
                rawArc[i] = angle
                previous = angle
            }
            // The first real move is the backswing, which swings the clubhead away from
            // the target: that settles which way along the line the target is.
            val backswingSign = SwingAnalysis.backswingDirection(rawArc)
            val arc = FloatArray(n) { rawArc[it] * backswingSign }
            val target = scale(across, -backswingSign)
            // Which way the club turns about vertical going back, and so which way an
            // open face points: rotated the same way as the backswing.
            val backswingTurn = if (dot(cross(golfer, target), u) < 0f) -1f else 1f

            // Roll rate about the shaft, signed so opening is +. (Rolling + about the shaft
            // swings a square face open, the way the backswing turns.)
            val openRate = FloatArray(n) { rollRate[it] * backswingTurn }

            // Which way the face points, in sensor axes. Measured: square to the shaft and
            // the toe (the toe away from the golfer, the face toward the target -- that
            // settles which hand the club is for). Assumed: square to the shaft's upright
            // plane at address, straight down the line.
            val measuredToe = mount?.toeAxis?.let { t -> normalize(sub(t, scale(s, dot(t, s)))) }
                ?.takeIf { length(it) > 0.5f }
                ?.let { if (dot(it, golfer) > 0f) scale(it, -1f) else it }
            val measuredFace = measuredToe?.let { t ->
                val f = normalize(cross(s, t))
                if (dot(f, target) < 0f) scale(f, -1f) else f
            }
            // The target line the face is read against. The sensors can't see the target, so
            // the face is taken as aimed square at it at address -- what a golfer sets first.
            // With the face measured, the line runs where the face actually aimed: a shaft
            // pressed forward at address (which swings the shaft's own upright plane round
            // by nearly twice the press) doesn't move it.
            val faceTarget = measuredFace?.let { f -> sub(f, scale(u, dot(f, u))) }
                ?.takeIf { length(it) > FACE_LEVEL_MIN }?.let { normalize(it) } ?: target
            val faceOpen = scale(cross(u, faceTarget), backswingTurn)
            val faceNormal = measuredFace ?: target
            // The toe: measured, or square to the shaft and that face, pointing away from the golfer.
            val toe = measuredToe ?: normalize(cross(target, s)).let { if (dot(it, golfer) > 0f) scale(it, -1f) else it }

            // Face angle: the face normal carried through the swing, as a heading against
            // the target line while it's near level.
            val faceAngle = FloatArray(n) { i ->
                val normal = multiplyVec(matrices[i], faceNormal)
                val level = sub(normal, scale(u, dot(normal, u)))
                if (length(level) < FACE_LEVEL_MIN) Float.NaN else deg(atan2(dot(level, faceOpen), dot(level, faceTarget)))
            }

            // Leading edge, down the line: the toe's direction against vertical, + tipped
            // away from the golfer (toward the ground on the ball's side).
            val leadingEdge = FloatArray(n) { i ->
                val e = multiplyVec(matrices[i], toe)
                deg(atan2(-dot(e, golfer), dot(e, u)))
            }

            val alongTarget = FloatArray(n) { dot(shaftNow[it], target) }
            val towardGolfer = FloatArray(n) { dot(shaftNow[it], golfer) }
            val upward = FloatArray(n) { dot(shaftNow[it], u) }

            // --- Phases ---
            val turnaround = arc.indices.maxBy { arc[it] }
            val swingDetected = arc[turnaround] >= MIN_SWING_ARC_DEG
            var phases: Phases? = null
            var track: ClubTrack? = null
            var impactSource: ImpactSource? = null
            if (swingDetected) {
                val takeaway = findTakeaway(arc, turnaround)
                val shaftReturn = (turnaround + 1 until n).firstOrNull { arc[it] <= 0f }
                val strike = findStrike(samples, arc, turnaround, shaftReturn)
                val impact = strike?.let { it - 1 } ?: shaftReturn
                impactSource = when {
                    strike != null -> ImpactSource.STRIKE
                    shaftReturn != null -> ImpactSource.SHAFT_RETURN
                    else -> null
                }
                val speedEnd = impact ?: (n - 1)
                val peakSpeed = (turnaround..speedEnd).maxByOrNull { shaftSpeed[it] }?.takeIf { it > turnaround }
                if (impact != null && gyroSaturatedAt == null) {
                    track = ClubTrack.of(
                        samples, matrices, s, target, golfer, u, takeaway, turnaround, impact, clubLengthM, belowHandsM
                    )
                }
                phases = Phases(takeaway, track?.handsTurn ?: turnaround, turnaround, peakSpeed, impact)
            }

            // Face rotation: how far the club has rolled about its shaft since address,
            // against a face kept square to the plane the shaft swung up on (its toe along
            // that plane's axis, wherever the shaft points). Read from the orientation each
            // sample, not by adding up the roll rate: that sum drifts by however much the
            // shaft's path encloses when it comes down on a different plane from the one it
            // went up on -- tens of degrees by impact. This doesn't, so with the shaft back
            // near address at impact it reads the face's real turn, as the face angle does.
            val swingAxis = phases?.let { p ->
                var sum = floatArrayOf(0f, 0f, 0f)
                for (i in p.takeaway + 1..p.turnaround) {
                    val w = gyro(samples[i])
                    val dt = (times[i] - times[i - 1]).coerceIn(0L, 100L) / 1000f
                    sum = add(sum, scale(multiplyVec(matrices[i], sub(w, scale(s, dot(w, s)))), dt))
                }
                sum.takeIf { length(it) > 1e-3f }?.let { normalize(it) }
            }?.let { if (dot(it, toe) < 0f) scale(it, -1f) else it } ?: toe
            val faceRotation = FloatArray(n)
            var previousRoll = 0f
            for (i in 0 until n) {
                val sh = shaftNow[i]
                val reference = sub(swingAxis, scale(sh, dot(swingAxis, sh)))
                val actual = multiplyVec(matrices[i], toe)
                var angle = if (length(reference) < 1e-3f) previousRoll else {
                    deg(atan2(dot(cross(reference, actual), sh), dot(reference, actual))) * backswingTurn
                }
                if (i > 0) {
                    while (angle - previousRoll > 180f) angle -= 360f
                    while (angle - previousRoll < -180f) angle += 360f
                }
                faceRotation[i] = angle
                previousRoll = angle
            }
            val rollAtStart = faceRotation.firstOrNull() ?: 0f
            for (i in 0 until n) faceRotation[i] -= rollAtStart

            // Shaft lift: the up-and-down part of the shaft's swing, added up. Its swing
            // (the gyro without the roll about the shaft), carried into the address frame,
            // split into turning about the vertical -- round the body -- and swinging about
            // the level line square to the target, which lifts the club up and back. Only
            // the second counts; + = up the backswing.
            val shaftLift = FloatArray(n)
            for (i in 1 until n) {
                val w = gyro(samples[i])
                val swingRate = multiplyVec(matrices[i], sub(w, scale(s, dot(w, s))))
                val dt = (times[i] - times[i - 1]).coerceIn(0L, 100L) / 1000f
                shaftLift[i] = shaftLift[i - 1] + dot(swingRate, golfer) * dt
            }
            phases?.let { p -> if (shaftLift[p.turnaround] < shaftLift[p.takeaway]) for (i in 0 until n) shaftLift[i] = -shaftLift[i] }

            // --- Summary ---
            val addressShaftAngle = deg(asin(dot(s, u).coerceIn(-1f, 1f)))
            // Seen face-on, against the face's square line: how far the hands sat ahead of
            // the clubhead. Only with the face measured; else the shaft defines that line.
            val addressLean = if (faceTarget === target) null else {
                deg(atan2(dot(s, faceTarget), dot(s, u)))
            }
            val summary = if (phases == null) {
                EMPTY_SUMMARY.copy(addressShaftAngleDeg = addressShaftAngle, addressShaftLeanDeg = addressLean)
            } else {
                val p = phases
                val impact = p.impact
                val backswing = (times[p.turnaround] - times[p.takeaway]).takeIf { it > 0 }
                val downswing = impact?.let { times[it] - times[p.turnaround] }?.takeIf { it > 0 }
                val speedAtImpact = impact?.let { shaftSpeed[it] }

                var closureRate: Float? = null
                if (impact != null) {
                    var fastest = 0f
                    for (i in p.turnaround + 1..impact) fastest = max(fastest, -openRate[i])
                    closureRate = fastest
                }

                fun plane(from: Int, to: Int): Float? {
                    if (to <= from) return null
                    var sum = floatArrayOf(0f, 0f, 0f)
                    for (i in from + 1..to) {
                        val w = gyro(samples[i])
                        val swinging = sub(w, scale(s, dot(w, s)))
                        val dt = (times[i] - times[i - 1]).coerceIn(0L, 100L) / 1000f
                        sum = add(sum, scale(multiplyVec(matrices[i], swinging), dt))
                    }
                    val len = length(sum)
                    if (len < 1e-3f) return null
                    // The axis the shaft swings about; its plane's tilt from the ground.
                    return deg(acos((abs(dot(sum, u)) / len).coerceAtMost(1f)))
                }

                Summary(
                    backswingArcDeg = arc[p.turnaround],
                    backswingMs = backswing,
                    downswingMs = downswing,
                    tempoRatio = if (backswing != null && downswing != null) backswing / downswing.toFloat() else null,
                    peakShaftSpeedDps = p.peakSpeed?.let { shaftSpeed[it] },
                    shaftSpeedAtImpactDps = speedAtImpact,
                    peakSpeedBeforeImpactMs = if (impact != null && p.peakSpeed != null) times[impact] - times[p.peakSpeed] else null,
                    clubSpeedMph = speedAtImpact?.let {
                        (it * PI.toFloat() / 180f) * (clubLengthM + EFFECTIVE_ARM_M) * MPS_TO_MPH
                    },
                    faceAtImpactDeg = impact?.let { faceAngle[it] }?.takeIf { !it.isNaN() },
                    addressShaftLeanDeg = addressLean,
                    faceRotationAtTopDeg = faceRotation[p.turnaround],
                    faceClosureDeg = impact?.let { faceRotation[p.turnaround] - faceRotation[it] },
                    peakClosureRateDps = closureRate,
                    shaftLeanAtImpactDeg = impact?.let { arc[it] },
                    shaftAngleChangeAtImpactDeg = impact?.let { deg(atan2(upward[it], towardGolfer[it])) - addressShaftAngle },
                    addressShaftAngleDeg = addressShaftAngle,
                    backswingPlaneDeg = plane(p.takeaway, p.turnaround),
                    downswingPlaneDeg = impact?.let { plane(p.turnaround, it) },
                    shaftAtTopDeg = if (arc[p.top] >= 180f) {
                        // Clubhead (down the shaft) against the hands: above them = short of parallel.
                        deg(asin((-upward[p.top]).coerceIn(-1f, 1f)))
                    } else {
                        null
                    },
                    topFromHands = track?.handsTurn != null,
                    transitionLagMs = track?.handsTurn?.let { times[p.turnaround] - times[it] }
                )
            }

            return ClubSwingAnalysis(
                times, arc, faceRotation, faceAngle, shaftSpeed, alongTarget, towardGolfer, upward,
                leadingEdge, planeTilts(samples, matrices, s, u, shaftSpeed), shaftLift, clubLengthM,
                deg(atan2(dot(faceTarget, golfer), dot(faceTarget, target))), phases, summary,
                quality(impactSource, swingDetected), track
            )
        }

        /** The shaft has to swing at least this fast for its plane to be read. */
        const val PLANE_MIN_SPEED_DPS = 90f
        /** Each sample's plane is the average over this many ms either side: the gyro is noisy sample to sample. */
        private const val PLANE_SMOOTH_MS = 8L

        /**
         * Each sample's swing plane, as tilt from the ground: square to the axis the shaft
         * swings about (its rotation less the roll about itself), carried into the address
         * frame. The same measure as [Summary.backswingPlaneDeg], moment by moment.
         */
        private fun planeTilts(
            samples: List<ImuSample>, matrices: List<FloatArray>, s: FloatArray, u: FloatArray, shaftSpeed: FloatArray
        ): FloatArray {
            val n = samples.size
            val axes = Array(n) { i ->
                val w = gyro(samples[i])
                multiplyVec(matrices[i], sub(w, scale(s, dot(w, s))))
            }
            val out = FloatArray(n) { Float.NaN }
            var lo = 0
            var hi = -1
            var sum = floatArrayOf(0f, 0f, 0f)
            for (i in 0 until n) {
                val t = samples[i].tMs
                // Slide the window to [t - PLANE_SMOOTH_MS, t + PLANE_SMOOTH_MS].
                while (hi + 1 < n && samples[hi + 1].tMs <= t + PLANE_SMOOTH_MS) sum = add(sum, axes[++hi])
                while (samples[lo].tMs < t - PLANE_SMOOTH_MS) sum = sub(sum, axes[lo++])
                if (shaftSpeed[i] < PLANE_MIN_SPEED_DPS) continue
                val len = length(sum)
                if (len < 1e-3f) continue
                out[i] = deg(acos((abs(dot(sum, u)) / len).coerceAtMost(1f)))
            }
            return out
        }

        internal val EMPTY_SUMMARY = Summary(
            null, null, null, null, null, null, null, null, null, null,
            null, null, null, null, null, null, null, null, null
        )

        // --- Phases ---

        /** Last moment before the top where the club was still essentially at address. */
        private fun findTakeaway(arc: FloatArray, top: Int): Int {
            val threshold = max(2f, arc[top] * 0.05f)
            for (i in top downTo 0) if (arc[i] <= threshold) return i
            return 0
        }

        /**
         * The strike: the first sample in the bottom of the downswing (from halfway down to
         * just past the shaft's return to address) where the gyro jumps far more sharply
         * than the swing does. Null for a practice swing.
         */
        private fun findStrike(samples: List<ImuSample>, arc: FloatArray, top: Int, shaftReturn: Int?): Int? {
            val n = samples.size
            val start = (top + 1 until n).firstOrNull { arc[it] <= 90f } ?: return null
            val endMs = (shaftReturn?.let { samples[it].tMs } ?: samples.last().tMs) + STRIKE_SEARCH_PAST_RETURN_MS
            var end = start
            while (end + 1 < n && samples[end + 1].tMs <= endMs) end++
            if (end - start < 4) return null

            val jerks = FloatArray(end - start) { k ->
                val i = start + 1 + k
                val dtMs = (samples[i].tMs - samples[i - 1].tMs).coerceAtLeast(1L).toFloat()
                length(sub(gyro(samples[i]), gyro(samples[i - 1]))) / dtMs
            }
            val typical = jerks.sorted()[jerks.size / 2]
            val threshold = max(STRIKE_MIN_JERK_DPS, STRIKE_JERK_RATIO * typical)
            for (k in jerks.indices) if (jerks[k] >= threshold) return start + 1 + k
            return null
        }

        // --- Setup window ---

        /**
         * End (exclusive) of the stretch treated as "still at address": up to 300 ms,
         * stopping 50 ms before the club is clearly moving.
         */
        private fun setupWindowEnd(samples: List<ImuSample>): Int {
            val n = samples.size
            if (n == 0) return 0
            val start = samples.first().tMs
            val moving = samples.indexOfFirst { length(gyro(it)) > TAKEAWAY_MOTION_DPS }.let { if (it < 0) n else it }
            var end = 0
            while (end < moving && samples[end].tMs - start <= 300L) end++
            if (moving < n) {
                val cutoff = samples[moving].tMs - 50L
                while (end > 1 && samples[end - 1].tMs > cutoff) end--
            }
            return end.coerceIn(1, n)
        }

        private fun averageAccel(samples: List<ImuSample>, end: Int): FloatArray? {
            if (end <= 0) return null
            var x = 0f; var y = 0f; var z = 0f
            for (i in 0 until end) { x += samples[i].ax; y += samples[i].ay; z += samples[i].az }
            return floatArrayOf(x / end, y / end, z / end)
        }

        // --- Quality ---

        private fun assessQuality(
            samples: List<ImuSample>,
            gyroSaturatedAt: Float?,
            setupMotion: Float,
            addressAccel: Float,
            frameIssue: FrameIssue?,
            shaftFromReading: Boolean,
            faceFromReading: Boolean,
            impactSource: ImpactSource?,
            accelClipped: Int,
            swingDetected: Boolean
        ): Quality {
            val n = samples.size
            val durationMs = if (n > 1) samples.last().tMs - samples.first().tMs else 0L
            val rate = if (durationMs > 0) (n - 1) * 1000f / durationMs else 0f
            val expectedInterval = if (n > 1) durationMs / (n - 1).toFloat() else 0f
            var maxGap = 0L
            for (i in 1 until n) maxGap = max(maxGap, samples[i].tMs - samples[i - 1].tMs)
            return Quality(
                sampleCount = n,
                sampleRateHz = rate,
                maxGapMs = maxGap,
                hasGaps = n > 2 && maxGap > max(4f * expectedInterval, 15f),
                gyroSaturatedAtDps = gyroSaturatedAt,
                setupMotionDps = setupMotion,
                movedAtSetup = setupMotion > SETUP_MOTION_LIMIT_DPS,
                addressAccelMs2 = addressAccel,
                frameIssue = frameIssue,
                shaftFromReading = shaftFromReading,
                faceFromReading = faceFromReading,
                impactSource = impactSource,
                accelClippedMs = accelClipped,
                swingDetected = swingDetected
            )
        }

        // --- Small vector helpers ---

        private fun gyro(s: ImuSample) = floatArrayOf(s.gx, s.gy, s.gz)
        private fun deg(rad: Float) = Math.toDegrees(rad.toDouble()).toFloat()
        private fun dot(a: FloatArray, b: FloatArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
        private fun length(v: FloatArray) = sqrt(dot(v, v))
        private fun scale(v: FloatArray, k: Float) = floatArrayOf(v[0] * k, v[1] * k, v[2] * k)
        private fun add(a: FloatArray, b: FloatArray) = floatArrayOf(a[0] + b[0], a[1] + b[1], a[2] + b[2])
        private fun sub(a: FloatArray, b: FloatArray) = floatArrayOf(a[0] - b[0], a[1] - b[1], a[2] - b[2])
        private fun cross(a: FloatArray, b: FloatArray) = floatArrayOf(
            a[1] * b[2] - a[2] * b[1],
            a[2] * b[0] - a[0] * b[2],
            a[0] * b[1] - a[1] * b[0]
        )
        private fun normalize(v: FloatArray): FloatArray {
            val len = length(v)
            return if (len < 1e-9f) floatArrayOf(0f, 0f, 0f) else scale(v, 1f / len)
        }
        /** Row-major 3x3 times a vector: a body-frame vector in the address frame. */
        private fun multiplyVec(m: FloatArray, v: FloatArray) = floatArrayOf(
            m[0] * v[0] + m[1] * v[1] + m[2] * v[2],
            m[3] * v[0] + m[4] * v[1] + m[5] * v[2],
            m[6] * v[0] + m[7] * v[1] + m[8] * v[2]
        )
    }
}
