package com.davidlang.wifimapper

/** Pressure prompt, step length, scan-loop timers, and the position-trail interval and source age. */
object WalkConstants {
    const val VERSION = 1
    const val LEVEL_PROMPT_WINDOW_S = 10.0
    const val LEVEL_PROMPT_HPA = 0.15
    const val STEP_LENGTH_M = 0.75
    const val SCAN_TIMEOUT_MS = 15_000L
    const val RTT_TIMEOUT_MS = 5_000L
    const val PAUSE_MS = 5_000L
    const val THROTTLE_RETRY_MS = 30_000L
    const val GPS_ANCHOR_ACCURACY_M = 15.0
    const val POSITION_INTERVAL_MS = 500L
    const val SOURCE_MAX_AGE_NS = 2_000_000_000L
}

/** True when [on] and the sample is not more than [WalkConstants.SOURCE_MAX_AGE_NS] older than the line. */
internal fun sourceSampleFresh(on: Boolean, sampleElapsedNs: Long, lineElapsedNs: Long): Boolean {
    if (!on || sampleElapsedNs <= 0L) return false
    return lineElapsedNs - sampleElapsedNs <= WalkConstants.SOURCE_MAX_AGE_NS
}

/** Omitted when the source is off or the sample is fresh. False when the source is on and the sample is stale. */
internal fun sourceUpdatingFlag(on: Boolean, fresh: Boolean): Boolean? {
    if (!on || fresh) return null
    return false
}
