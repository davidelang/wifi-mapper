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
    const val DWELL_MS = 250L
    const val RTT_RETRY_MS = 200L
    const val UWB_TIMEOUT_MS = 2_000L
    const val RTT_AT_AP_M = 8.0
    const val AT_AP_MOVE_M = 2.0
    const val LLDP_TIMEOUT_MS = 10_000L
    const val AT_AP_BANDS = "2.4,5,6"
    const val BLE_WINDOW_MS = 1_000L
    const val THROTTLE_RETRY_MS = 30_000L
    const val DISPLAY_MERGE_M = 0.3
    const val AT_AP_OFFSET_M = 1.0
    const val AT_AP_OFFSET_SIGMA_M = 0.5
    const val UNKNOWN_Z_M = 1.5
    const val GPS_ANCHOR_ACCURACY_M = 15.0
    const val STEP_DRIFT_M = 10.0
    const val MOVE_NOTICE_M = 2.0
    const val ARCORE_SCALE_MIN = 0.9
    const val ARCORE_SCALE_MAX = 1.1
    const val GPS_PAIR_FACTOR = 3.0
    const val GPS_RESIDUAL_RMS = 1.5
    const val DIRECTION_DISAGREE_DEG = 20.0
    const val OUTLIER_SIGMA = 3.0
    const val VENUE_MAX_M = 100.0
    const val RTT_MAX_STDDEV_M = 2.0
    const val RTT_MIN_SUCCESSES = 1
    const val RTT_MAX_M = 25.0
    const val FIT_STRONG_M = 5.0
    const val FIT_WEAK_M = 15.0
    const val RESIDUAL_SOLID_M = 1.0
    const val RESIDUAL_STRONG_M = 5.0
    const val RESIDUAL_WEAK_M = 15.0
    const val UWB_MAX_ERROR_M = 1.0
    const val UWB_MIN_COUNT = 3
    const val UWB_OFF_AXIS_DEG = 60.0
    const val UWB_ANGLE_WEIGHT = 1.0
    const val UWB_MODULE_OFFSET_M = 0.0
    const val UWB_MODULE_OFFSET_SIGMA_M = 0.0
    const val UWB_PHONE_OFFSET_M = 0.0
    const val UWB_PHONE_OFFSET_SIGMA_M = 0.0
    const val RTT_OFFSET_M = 0.0
    const val RTT_OFFSET_SIGMA_M = 0.0
    const val PHONE_HEIGHT_M = 1.2
    const val PHONE_HEIGHT_SIGMA_M = 0.3
    const val TRI_DEGEN_ERR_M = 15.0
    const val UWB_ANGLE_SIGMA_DEG = 15.0
    const val RTT_NOISE_FLOOR_M = 0.3
    const val UWB_PHONE_NOISE_FLOOR_M = 0.1
    const val UWB_MODULE_NOISE_FLOOR_M = 0.1
    const val TRI_DRIFT_SLOPE_SIGMA = 3.0
    const val TRI_3D_MIN_RANGES = 4
    const val TRI_3D_MIN_Z_SPREAD_M = 1.0
    const val TRI_MIRROR_MOTION_MAX_M = 20.0
    const val RSSI_MIN_APS = 4
    const val RSSI_MIN_DBM = -82
    const val RSSI_AGREE_DB = 10.0
    const val FIELD_UT_MIN = 25.0
    const val FIELD_UT_MAX = 65.0
    const val POSITION_INTERVAL_MS = 500L
    const val SOURCE_MAX_AGE_NS = 2_000_000_000L

    /** Debug only. A normal walk stores significant points, not every camera frame. */
    const val POSE_RECORD_EVERY_FRAME = false
    const val POSE_DISTANCE_M = 2.0
    const val POSE_ELAPSED_S = 5.0
    const val POSE_HEADING_DEG = 30.0
    /** Store a heading when it has moved at least this far from the last stored sample. */
    const val HEADING_RECORD_DEG = 5.0
    /** Store a heading at least this often when it has not moved [HEADING_RECORD_DEG]. */
    const val HEADING_RECORD_US = 1_000_000L
    const val SECTION_JUMP_M = 0.5
    const val STILL_ENTER_M = 0.3
    const val STILL_WINDOW_S = 1.0
    const val STILL_LEAVE_M = 0.6
    const val STILL_ACCEL_STD = 0.2
    const val STILL_GYRO_RMS = 0.15
    const val UNCERTAINTY_GROWTH_M = 1.0
    const val NTRIP_INTERVAL_MS = 180_000L
    const val NTRIP_MIN_INTERVAL_MS = 60_000L
    const val NTRIP_MAX_INTERVAL_MS = 30L * 60L * 1000L
    const val NTRIP_OFFLINE_POLL_MS = 5_000L
    const val CORRECTION_AGE_M_PER_S = 0.01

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
