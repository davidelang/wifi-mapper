package com.davidlang.wifimapper

import android.content.Context

/** A missing walk_settings value follows the phone. A stored true or false stays. */
fun locationSourceOn(saved: Boolean?, available: Boolean): Boolean = saved ?: available

/** Nothing stored is on only when [allowlist] has a MAC. A stored true or false wins. */
fun bleRecordOn(saved: Boolean?, allowlist: List<String>): Boolean =
    locationSourceOn(saved, allowlist.isNotEmpty())

object WalkSettings {
    private const val PREFS = "walk_settings"

    fun scanChoices(): List<Long> = (8..20).map { it * 1000L }

    fun rttChoices(): List<Long> = (2..9).map { it * 1000L }

    fun pauseChoices(): List<Long> = (1..30).map { it * 1000L } + listOf(60_000L)

    fun bleWindowChoices(): List<Long> = listOf(1_000L, 2_000L, 5_000L, 10_000L)

    fun scanTimeoutMs(context: Context): Long = choice(context, "scan_timeout_ms", WalkConstants.SCAN_TIMEOUT_MS, scanChoices())

    fun rttTimeoutMs(context: Context): Long = choice(context, "rtt_timeout_ms", WalkConstants.RTT_TIMEOUT_MS, rttChoices())

    fun pauseMs(context: Context): Long = choice(context, "pause_ms", WalkConstants.PAUSE_MS, pauseChoices())

    fun bleWindowMs(context: Context): Long = choice(context, "ble_window_ms", WalkConstants.BLE_WINDOW_MS, bleWindowChoices())

    fun gpsOn(context: Context): Boolean = locationSourceOn(storedBool(context, "gps"), gpsReceiverPresent(context))

    fun stepsOn(context: Context): Boolean = locationSourceOn(storedBool(context, "steps"), stepCounterPresent(context))

    fun arcoreOn(context: Context): Boolean = locationSourceOn(storedBool(context, "arcore"), cameraTrackingPresent(context))

    fun arcoreStored(context: Context): Boolean = prefs(context).contains("arcore")

    fun bleRecordStored(context: Context): Boolean? = storedBool(context, "ble_record")

    fun setScanTimeoutMs(context: Context, value: Long) = putLong(context, "scan_timeout_ms", value)

    fun setRttTimeoutMs(context: Context, value: Long) = putLong(context, "rtt_timeout_ms", value)

    fun setPauseMs(context: Context, value: Long) = putLong(context, "pause_ms", value)

    fun setBleWindowMs(context: Context, value: Long) = putLong(context, "ble_window_ms", value)

    fun setGpsOn(context: Context, value: Boolean) = putBool(context, "gps", value)

    fun setStepsOn(context: Context, value: Boolean) = putBool(context, "steps", value)

    fun setArcoreOn(context: Context, value: Boolean) = putBool(context, "arcore", value)

    fun setBleRecordOn(context: Context, value: Boolean) = putBool(context, "ble_record", value)

    fun gpsAnchorAccuracyM(context: Context): Double {
        val stored = prefs(context).getString(GPS_ANCHOR_M, null)?.toDoubleOrNull()
        return if (stored != null && stored > 0.0) stored else WalkConstants.GPS_ANCHOR_ACCURACY_M
    }

    fun setGpsAnchorAccuracyM(context: Context, meters: Double) {
        if (!meters.isFinite() || meters <= 0.0) return
        prefs(context).edit().putString(GPS_ANCHOR_M, meters.toString()).apply()
    }

    fun stepDriftM(context: Context): Double {
        val stored = prefs(context).getString(STEP_DRIFT_M, null)?.toDoubleOrNull()
        return if (stored != null && stored > 0.0) stored else WalkConstants.STEP_DRIFT_M
    }

    fun setStepDriftM(context: Context, meters: Double) {
        if (!meters.isFinite() || meters <= 0.0) return
        prefs(context).edit().putString(STEP_DRIFT_M, meters.toString()).apply()
    }

    fun moveNoticeM(context: Context): Double = positive(context, MOVE_NOTICE_M, WalkConstants.MOVE_NOTICE_M)

    fun setMoveNoticeM(context: Context, meters: Double) = putPositive(context, MOVE_NOTICE_M, meters)

    fun arcoreScaleMin(context: Context): Double = positive(context, ARCORE_SCALE_MIN, WalkConstants.ARCORE_SCALE_MIN)

    fun setArcoreScaleMin(context: Context, scale: Double) {
        if (!scale.isFinite() || scale <= 0.0 || scale >= arcoreScaleMax(context)) return
        prefs(context).edit().putString(ARCORE_SCALE_MIN, scale.toString()).apply()
    }

    fun arcoreScaleMax(context: Context): Double = positive(context, ARCORE_SCALE_MAX, WalkConstants.ARCORE_SCALE_MAX)

    fun setArcoreScaleMax(context: Context, scale: Double) {
        if (!scale.isFinite() || scale <= 0.0 || scale <= arcoreScaleMin(context)) return
        prefs(context).edit().putString(ARCORE_SCALE_MAX, scale.toString()).apply()
    }

    fun gpsPairFactor(context: Context): Double = positive(context, GPS_PAIR_FACTOR, WalkConstants.GPS_PAIR_FACTOR)

    fun setGpsPairFactor(context: Context, factor: Double) = putPositive(context, GPS_PAIR_FACTOR, factor)

    fun directionDisagreeDeg(context: Context): Double = positive(context, DIRECTION_DISAGREE_DEG, WalkConstants.DIRECTION_DISAGREE_DEG)

    fun setDirectionDisagreeDeg(context: Context, degrees: Double) = putPositive(context, DIRECTION_DISAGREE_DEG, degrees)

    fun atApConfirm(context: Context): Boolean = storedBool(context, "at_ap_confirm") ?: true

    fun atApSsidFilter(context: Context): Boolean = storedBool(context, "at_ap_ssid_filter") ?: true

    fun lldpListen(context: Context): Boolean = storedBool(context, "lldp_listen") ?: true

    fun atApBands(context: Context): String {
        val stored = prefs(context).getString("at_ap_bands", null)?.trim()
        return if (stored.isNullOrEmpty()) WalkConstants.AT_AP_BANDS else stored
    }

    fun rttAtApM(context: Context): Double = positive(context, "rtt_at_ap_m", WalkConstants.RTT_AT_AP_M)

    fun atApMoveM(context: Context): Double = positive(context, "at_ap_move_m", WalkConstants.AT_AP_MOVE_M)

    fun lldpTimeoutMs(context: Context): Long {
        val stored = prefs(context).getLong("lldp_timeout_ms", WalkConstants.LLDP_TIMEOUT_MS)
        return if (stored > 0L) stored else WalkConstants.LLDP_TIMEOUT_MS
    }

    fun placeSettings(context: Context): PlaceSettings = PlaceSettings(
        gpsAnchorM = gpsAnchorAccuracyM(context),
        stepDriftM = stepDriftM(context),
        moveNoticeM = moveNoticeM(context),
        arcoreScaleMin = arcoreScaleMin(context),
        arcoreScaleMax = arcoreScaleMax(context),
        gpsPairFactor = gpsPairFactor(context),
        directionDisagreeDeg = directionDisagreeDeg(context),
    )

    fun thresholds(context: Context): RssiThresholds {
        val stored = prefs(context)
        return RssiThresholds(
            green = stored.getInt(GREEN, -65),
            yellow = stored.getInt(YELLOW, -75),
            orange = stored.getInt(ORANGE, -82),
        )
    }

    fun setThresholds(context: Context, thresholds: RssiThresholds) {
        prefs(context).edit()
            .putInt(GREEN, thresholds.green)
            .putInt(YELLOW, thresholds.yellow)
            .putInt(ORANGE, thresholds.orange)
            .apply()
    }

    fun contentionFloor(context: Context): Int = prefs(context).getInt(CONTENTION_FLOOR, CONTENTION_FLOOR_DBM)

    fun contentionMargin(context: Context): Int {
        return prefs(context).getInt(CONTENTION_MARGIN, CONTENTION_MARGIN_DB).coerceAtLeast(0)
    }

    fun setContention(context: Context, floorDbm: Int, marginDb: Int) {
        prefs(context).edit()
            .putInt(CONTENTION_FLOOR, floorDbm)
            .putInt(CONTENTION_MARGIN, marginDb.coerceAtLeast(0))
            .apply()
    }

    fun liveContentionTint(context: Context): Boolean = prefs(context).getBoolean(CONTENTION_TINT, false)

    fun setLiveContentionTint(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(CONTENTION_TINT, enabled).apply()
    }

    fun hiddenSsids(context: Context): Set<String> = stringSet(context, HIDDEN_SSIDS)

    fun hiddenBssids(context: Context): Set<String> = stringSet(context, HIDDEN_BSSIDS)

    fun hideSsid(context: Context, ssid: String) {
        val clean = ssid.trim()
        if (clean.isEmpty()) return
        putStringSet(context, HIDDEN_SSIDS, hiddenSsids(context) + clean)
    }

    fun unhideSsid(context: Context, ssid: String) {
        putStringSet(context, HIDDEN_SSIDS, hiddenSsids(context) - ssid)
    }

    fun hideBssid(context: Context, bssid: String) {
        val clean = bssid.trim().lowercase()
        if (clean.isEmpty()) return
        putStringSet(context, HIDDEN_BSSIDS, hiddenBssids(context) + clean)
    }

    fun unhideBssid(context: Context, bssid: String) {
        putStringSet(context, HIDDEN_BSSIDS, hiddenBssids(context) - bssid.trim().lowercase())
    }

    private fun storedBool(context: Context, key: String): Boolean? {
        val stored = prefs(context)
        if (!stored.contains(key)) return null
        return stored.getBoolean(key, false)
    }

    private fun choice(context: Context, key: String, fallback: Long, choices: List<Long>): Long {
        val stored = prefs(context).getLong(key, fallback)
        return if (stored in choices) stored else fallback
    }

    private fun putLong(context: Context, key: String, value: Long) {
        prefs(context).edit().putLong(key, value).apply()
    }

    private fun putBool(context: Context, key: String, value: Boolean) {
        prefs(context).edit().putBoolean(key, value).apply()
    }

    private fun positive(context: Context, key: String, fallback: Double): Double {
        val stored = prefs(context).getString(key, null)?.toDoubleOrNull()
        return if (stored != null && stored.isFinite() && stored > 0.0) stored else fallback
    }

    private fun putPositive(context: Context, key: String, value: Double) {
        if (!value.isFinite() || value <= 0.0) return
        prefs(context).edit().putString(key, value.toString()).apply()
    }

    private fun stringSet(context: Context, key: String): Set<String> {
        val raw = prefs(context).getStringSet(key, emptySet()) ?: emptySet()
        return raw.toSet()
    }

    private fun putStringSet(context: Context, key: String, values: Set<String>) {
        prefs(context).edit().putStringSet(key, HashSet(values)).apply()
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private const val GREEN = "green_dbm"
    private const val YELLOW = "yellow_dbm"
    private const val ORANGE = "orange_dbm"
    private const val HIDDEN_SSIDS = "hidden_ssids"
    private const val HIDDEN_BSSIDS = "hidden_bssids"
    private const val GPS_ANCHOR_M = "gps_anchor_m"
    private const val STEP_DRIFT_M = "step_drift_m"
    private const val MOVE_NOTICE_M = "move_notice_m"
    private const val ARCORE_SCALE_MIN = "arcore_scale_min"
    private const val ARCORE_SCALE_MAX = "arcore_scale_max"
    private const val GPS_PAIR_FACTOR = "gps_pair_factor"
    private const val DIRECTION_DISAGREE_DEG = "direction_disagree_deg"
    private const val CONTENTION_FLOOR = "contention_floor_dbm"
    private const val CONTENTION_MARGIN = "contention_margin_db"
    private const val CONTENTION_TINT = "contention_tint"
}
