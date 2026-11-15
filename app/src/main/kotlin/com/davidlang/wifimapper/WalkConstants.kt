package com.davidlang.wifimapper

/** Pressure prompt, step length, and the scan-loop timers. The two prompt numbers stay in this one object. */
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
}
