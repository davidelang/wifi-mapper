package com.davidlang.wifimapper

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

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
