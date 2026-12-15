package com.davidlang.wifimapper

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

internal const val STEP_FLAG_MAGNETIC = 1

data class StepSample(
    val raw: Long,
    val heading: Double?,
    val stepLengthM: Double,
    val x: Double,
    val y: Double,
    val flags: Int = 0,
) {
    companion object
}

/**
 * Origin is the first sample of this run on that level. Steps sampled while another
 * level is current do not move the paused level. A return continues the same x/y.
 */
class StepTracker(private val stepLengthM: Double = WalkConstants.STEP_LENGTH_M) {
    private var lastRaw: Long? = null
    private var lastLevel: String? = null
    private val frames = mutableMapOf<String, Frame>()

    private class Frame(var x: Double, var y: Double, var started: Boolean)

    fun sample(levelId: String, raw: Long, headingRad: Double?, flags: Int = 0): StepSample {
        val frame = frames.getOrPut(levelId) { Frame(0.0, 0.0, false) }
        if (!frame.started) {
            frame.started = true
            lastRaw = raw
            lastLevel = levelId
            return StepSample(raw, headingRad, stepLengthM, 0.0, 0.0, flags)
        }
        val prev = lastRaw
        val delta = if (prev == null) 0L else raw - prev
        if (lastLevel == levelId && delta > 0 && headingRad != null) {
            frame.x += delta * stepLengthM * sin(headingRad)
            frame.y += delta * stepLengthM * cos(headingRad)
        }
        lastRaw = raw
        lastLevel = levelId
        return StepSample(raw, headingRad, stepLengthM, frame.x, frame.y, flags)
    }

    /** A later run starts a new origin, including for a level id used before. */
    fun reset() {
        lastRaw = null
        lastLevel = null
        frames.clear()
    }
}

/**
 * Step distance since the last ARCore TRACKING sample or in-threshold GPS fix.
 * The path itself is not moved.
 */
class DriftMeter {
    var meters: Double = 0.0
        private set
    private var lastRaw: Long? = null
    private var lastLevel: String? = null

    fun onStep(level: String, sample: StepSample) {
        val prev = lastRaw
        val prevLevel = lastLevel
        lastRaw = sample.raw
        lastLevel = level
        if (prev == null || prevLevel != level || sample.heading == null) return
        val delta = sample.raw - prev
        if (delta > 0) meters += delta * sample.stepLengthM
    }

    fun reset() {
        meters = 0.0
    }

    fun clear() {
        meters = 0.0
        lastRaw = null
        lastLevel = null
    }
}

/**
 * Azimuth of an upright phone. The rotation-vector matrix is for a flat device, so pitch near
 * 90° collapses that azimuth. Remap so the heading is the back camera's horizontal direction.
 * Radians, magnetic, clockwise from north. 0 is north and +π/2 is east. Not heading plus declination.
 */
internal fun uprightHeadingRadians(rotation: FloatArray): Double {
    val out = FloatArray(9)
    if (!remapAxes(rotation, AXIS_X, AXIS_Z, out)) {
        return atan2(rotation.getOrElse(1) { 0f }.toDouble(), rotation.getOrElse(4) { 0f }.toDouble())
    }
    return atan2(out[1].toDouble(), out[4].toDouble())
}

/**
 * Azimuth of the phone's top (+Y), clockwise from magnetic north.
 * That axis stays horizontal when the screen tilts down. The back-camera axis does not.
 */
internal fun phoneTopHeadingRadians(rotation: FloatArray): Double {
    return atan2(rotation.getOrElse(1) { 0f }.toDouble(), rotation.getOrElse(4) { 0f }.toDouble())
}

/** World-up component of the phone's top. 1 is straight up. */
internal fun phoneTopUpComponent(rotation: FloatArray): Double = rotation.getOrElse(7) { 0f }.toDouble()

internal fun circularMeanRadians(samples: List<Double>): Double? {
    if (samples.isEmpty()) return null
    var east = 0.0
    var north = 0.0
    for (sample in samples) {
        if (!sample.isFinite()) return null
        east += sin(sample)
        north += cos(sample)
    }
    if (east == 0.0 && north == 0.0) return null
    return atan2(east, north)
}

/**
 * Magnetic offset of one ARCore generation: phone-top heading minus that axis's yaw in the session.
 * The window is 2 s and wants 5 usable samples. Ending the generation early accepts 3. Fewer writes nothing.
 * A sample whose top is within 20° of vertical is left out. Heading accuracy is not a reason to leave one out.
 */
internal class AnchorOffsetWindow(
    private val windowNs: Long = 2_000_000_000L,
    private val fullCount: Int = 5,
    private val earlyCount: Int = 3,
    private val verticalCos: Double = cos(Math.toRadians(20.0)),
) {
    private var generation = -1
    private var open = false
    private var startedNs = 0L
    private val samples = ArrayList<Double>()

    fun begin(generation: Int, nowNs: Long) {
        if (open && this.generation == generation) return
        this.generation = generation
        open = true
        startedNs = nowNs
        samples.clear()
    }

    fun openGeneration(): Int? = if (open) generation else null

    /** Null while the window stays open, or when it closes without enough samples. */
    fun sample(generation: Int, nowNs: Long, magnetic: Double, arYaw: Double, up: Double): Double? {
        if (!open || this.generation != generation) return null
        if (nowNs - startedNs >= windowNs) return finish(fullCount)
        accept(magnetic, arYaw, up)
        return null
    }

    fun endEarly(generation: Int): Double? {
        if (!open || this.generation != generation) return null
        return finish(earlyCount)
    }

    fun expire(generation: Int): Double? {
        if (!open || this.generation != generation) return null
        return finish(fullCount)
    }

    private fun accept(magnetic: Double, arYaw: Double, up: Double) {
        if (!magnetic.isFinite() || !arYaw.isFinite() || !up.isFinite()) return
        if (abs(up) >= verticalCos) return
        samples.add(atan2(sin(magnetic - arYaw), cos(magnetic - arYaw)))
    }

    private fun finish(need: Int): Double? {
        open = false
        if (samples.size < need) return null
        return circularMeanRadians(samples)
    }
}

internal fun rotationHeadingAccuracy(values: FloatArray): Double? {
    if (values.size < 5) return null
    val accuracy = values[4].toDouble()
    if (!accuracy.isFinite() || accuracy < 0.0) return null
    return accuracy
}

internal data class PhoneQuaternion(val x: Double, val y: Double, val z: Double, val w: Double)

internal fun wrapRadians(rad: Double): Double = atan2(sin(rad), cos(rad))

/** Rotate a magnetic-ENU quaternion around world +Z by -declination into true ENU. */
internal fun rotateQuaternionToTrueEnu(q: PhoneQuaternion, declinationDeg: Double): PhoneQuaternion {
    val half = -Math.toRadians(declinationDeg) * 0.5
    val sz = sin(half)
    val cw = cos(half)
    return PhoneQuaternion(
        x = cw * q.x - sz * q.y,
        y = cw * q.y + sz * q.x,
        z = cw * q.z + sz * q.w,
        w = cw * q.w - sz * q.z,
    )
}

/** `values[3]` is w when the event has it. Otherwise w is the positive square root, or there is no quaternion. */
internal fun rotationVectorQuaternion(values: FloatArray): PhoneQuaternion? {
    if (values.size < 3) return null
    val x = values[0].toDouble()
    val y = values[1].toDouble()
    val z = values[2].toDouble()
    if (!x.isFinite() || !y.isFinite() || !z.isFinite()) return null
    val w = if (values.size >= 4) {
        values[3].toDouble()
    } else {
        val rest = 1.0 - x * x - y * y - z * z
        if (!(rest > 0.0)) return null
        sqrt(rest)
    }
    if (!w.isFinite()) return null
    return PhoneQuaternion(x, y, z, w)
}

private const val AXIS_X = 1
private const val AXIS_Z = 3

/** Same axis remap as SensorManager.remapCoordinateSystem. [xAxis] and [yAxis] name the new axes. */
private fun remapAxes(inR: FloatArray, xAxis: Int, yAxis: Int, outR: FloatArray): Boolean {
    if (inR.size != outR.size || (outR.size != 9 && outR.size != 16)) return false
    if ((xAxis and 0x7C) != 0 || (yAxis and 0x7C) != 0) return false
    if ((xAxis and 0x3) == 0 || (yAxis and 0x3) == 0) return false
    if ((xAxis and 0x3) == (yAxis and 0x3)) return false
    var zAxis = xAxis xor yAxis
    val x = (xAxis and 0x3) - 1
    val y = (yAxis and 0x3) - 1
    val z = (zAxis and 0x3) - 1
    val axisY = (z + 1) % 3
    val axisZ = (z + 2) % 3
    if (((x xor axisY) or (y xor axisZ)) != 0) zAxis = zAxis xor 0x80
    val sx = xAxis >= 0x80
    val sy = yAxis >= 0x80
    val sz = zAxis >= 0x80
    val rowLength = if (outR.size == 16) 4 else 3
    for (row in 0 until 3) {
        val offset = row * rowLength
        for (col in 0 until 3) {
            if (x == col) outR[offset + col] = if (sx) -inR[offset] else inR[offset]
            if (y == col) outR[offset + col] = if (sy) -inR[offset + 1] else inR[offset + 1]
            if (z == col) outR[offset + col] = if (sz) -inR[offset + 2] else inR[offset + 2]
        }
    }
    if (outR.size == 16) {
        outR[3] = 0f
        outR[7] = 0f
        outR[11] = 0f
        outR[12] = 0f
        outR[13] = 0f
        outR[14] = 0f
        outR[15] = 1f
    }
    return true
}

internal fun arNowMs(): Long = try {
    AppClock.monoMs()
} catch (_: Throwable) {
    AppClock.nanoTime() / 1_000_000L
}

/**
 * Generation moves when a session is created or tracking leaves TRACKING.
 * A level change is not an input.
 */
class ArGeneration(
    private val holdDurationMs: Long = 3_000L,
    private val jumpThresholdM: Double = 3.0,
) {
    @Volatile
    var value: Int = 0
        private set

    private var tracking = false
    private var lostAtMs: Long = 0L
    private var lastGroundX: Double = Double.NaN
    private var lastGroundZ: Double = Double.NaN
    private var lastStepDistM: Double = Double.NaN

    @Synchronized
    fun onSessionCreated() {
        value += 1
        resetTrackingState()
    }

    @Synchronized
    fun adopt(target: Int) {
        if (target > value) value = target
        resetTrackingState()
    }

    @Synchronized
    fun resetTrackingState() {
        tracking = false
        lostAtMs = 0L
        lastGroundX = Double.NaN
        lastGroundZ = Double.NaN
        lastStepDistM = Double.NaN
    }

    @Synchronized
    fun onTracking(
        isTracking: Boolean,
        nowMs: Long = arNowMs(),
        groundX: Double = Double.NaN,
        groundZ: Double = Double.NaN,
        stepDistM: Double = Double.NaN,
    ): Boolean {
        if (tracking && !isTracking) {
            lostAtMs = nowMs
            if (groundX.isFinite()) lastGroundX = groundX
            if (groundZ.isFinite()) lastGroundZ = groundZ
            if (stepDistM.isFinite()) lastStepDistM = stepDistM
            tracking = false
            return false
        } else if (!tracking && isTracking) {
            val pausedMs = nowMs - lostAtMs
            val bumped = if (lostAtMs == 0L) {
                false
            } else if (pausedMs > holdDurationMs) {
                true
            } else if (groundX.isFinite() && lastGroundX.isFinite() && groundZ.isFinite() && lastGroundZ.isFinite()) {
                val camMoved = kotlin.math.hypot(groundX - lastGroundX, groundZ - lastGroundZ)
                val stepMoved = if (stepDistM.isFinite() && lastStepDistM.isFinite()) {
                    kotlin.math.abs(stepDistM - lastStepDistM)
                } else {
                    0.0
                }
                (camMoved - stepMoved) > jumpThresholdM
            } else {
                false
            }
            if (bumped) {
                value += 1
            }
            tracking = true
            lostAtMs = 0L
            lastGroundX = groundX
            lastGroundZ = groundZ
            lastStepDistM = stepDistM
            return bumped
        } else {
            if (tracking && isTracking && groundX.isFinite() && lastGroundX.isFinite() && groundZ.isFinite() && lastGroundZ.isFinite()) {
                val camMoved = kotlin.math.hypot(groundX - lastGroundX, groundZ - lastGroundZ)
                val stepMoved = if (stepDistM.isFinite() && lastStepDistM.isFinite()) {
                    kotlin.math.abs(stepDistM - lastStepDistM)
                } else {
                    0.0
                }
                if ((camMoved - stepMoved) > jumpThresholdM) {
                    value += 1
                    lastGroundX = groundX
                    lastGroundZ = groundZ
                    lastStepDistM = stepDistM
                    return true
                }
            }
            tracking = isTracking
            if (isTracking) {
                lastGroundX = groundX
                lastGroundZ = groundZ
                lastStepDistM = stepDistM
            }
            return false
        }
    }
}

/**
 * Prompts only when the net change across a full [windowS] exceeds [thresholdHpa].
 * A spike that has fallen back inside the window does not prompt.
 */
class LevelPromptDetector(
    private val windowS: Double = WalkConstants.LEVEL_PROMPT_WINDOW_S,
    private val thresholdHpa: Double = WalkConstants.LEVEL_PROMPT_HPA,
) {
    private data class Sample(val t: Double, val hpa: Double)

    private val samples = ArrayDeque<Sample>()
    var promptOpen: Boolean = false
        private set

    fun sample(tSeconds: Double, hpa: Double): Boolean {
        samples.addLast(Sample(tSeconds, hpa))
        val cutoff = tSeconds - windowS
        while (samples.size >= 2 && samples[1].t <= cutoff) {
            samples.removeFirst()
        }
        if (promptOpen) return false
        val base = samples.first()
        if (tSeconds - base.t + 1e-9 < windowS) return false
        if (abs(hpa - base.hpa) > thresholdHpa) {
            promptOpen = true
            return true
        }
        return false
    }

    fun rearm(tSeconds: Double, hpa: Double?) {
        promptOpen = false
        samples.clear()
        if (hpa != null) samples.addLast(Sample(tSeconds, hpa))
    }
}
