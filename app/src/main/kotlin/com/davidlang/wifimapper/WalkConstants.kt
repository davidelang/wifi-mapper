package com.davidlang.wifimapper

/** Pressure prompt, step length, scan-loop timers, the position trail, and the BLE scan restart. */
object WalkConstants {
    const val VERSION = 1
    const val LEVEL_PROMPT_WINDOW_S = 10.0
    const val LEVEL_PROMPT_HPA = 0.15
    const val STEP_LENGTH_M = 0.75
    const val SCAN_TIMEOUT_MS = 15_000L
    const val RTT_TIMEOUT_MS = 5_000L
    const val PAUSE_MS = 5_000L
    const val RTT_AT_AP_M = 8.0
    const val AT_AP_MOVE_M = 2.0
    const val LLDP_TIMEOUT_MS = 10_000L
    const val AT_AP_BANDS = "2.4,5,6"
    const val BLE_WINDOW_MS = 1_000L
    const val THROTTLE_RETRY_MS = 30_000L
    const val GPS_ANCHOR_ACCURACY_M = 15.0
    const val STEP_DRIFT_M = 10.0
    const val MOVE_NOTICE_M = 2.0
    const val ARCORE_SCALE_MIN = 0.9
    const val ARCORE_SCALE_MAX = 1.1
    const val GPS_PAIR_FACTOR = 3.0
    const val DIRECTION_DISAGREE_DEG = 20.0
    const val POSITION_INTERVAL_MS = 500L
    const val SOURCE_MAX_AGE_NS = 2_000_000_000L

    /** Restart the unfiltered walk scan before Android downgrades one that runs 30 minutes. */
    const val BLE_SCAN_RESTART_MS = 25L * 60L * 1000L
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
