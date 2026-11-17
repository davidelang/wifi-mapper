package com.davidlang.wifimapper

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

data class StepSample(
    val raw: Long,
    val heading: Double?,
    val stepLengthM: Double,
    val x: Double,
    val y: Double,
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

    fun sample(levelId: String, raw: Long, headingRad: Double?): StepSample {
        val frame = frames.getOrPut(levelId) { Frame(0.0, 0.0, false) }
        if (!frame.started) {
            frame.started = true
            lastRaw = raw
            lastLevel = levelId
            return StepSample(raw, headingRad, stepLengthM, 0.0, 0.0)
        }
        val prev = lastRaw
        val delta = if (prev == null) 0L else raw - prev
        if (lastLevel == levelId && delta > 0 && headingRad != null) {
            frame.x += delta * stepLengthM * sin(headingRad)
            frame.y += delta * stepLengthM * cos(headingRad)
        }
        lastRaw = raw
        lastLevel = levelId
        return StepSample(raw, headingRad, stepLengthM, frame.x, frame.y)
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

internal fun rotationHeadingAccuracy(values: FloatArray): Double? {
    if (values.size < 5) return null
    val accuracy = values[4].toDouble()
    if (!accuracy.isFinite() || accuracy < 0.0) return null
    return accuracy
}

internal data class PhoneQuaternion(val x: Double, val y: Double, val z: Double, val w: Double)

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

/**
 * Generation moves when a session is created or tracking leaves TRACKING.
 * A level change is not an input.
 */
class ArGeneration {
    @Volatile
    var value: Int = 0
        private set

    private var tracking = false

    @Synchronized
    fun onSessionCreated() {
        value += 1
        tracking = false
    }

    @Synchronized
    fun onTracking(isTracking: Boolean) {
        if (tracking && !isTracking) value += 1
        tracking = isTracking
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
