package com.davidlang.wifimapper

import android.content.Context
import android.content.SharedPreferences
import java.io.File

/** A missing walk_settings value follows the phone. A stored true or false stays. */
fun locationSourceOn(saved: Boolean?, available: Boolean): Boolean = saved ?: available

/** Nothing stored is on only when [allowlist] has a MAC. A stored true or false wins. */
fun bleRecordOn(saved: Boolean?, allowlist: List<String>): Boolean =
    locationSourceOn(saved, allowlist.isNotEmpty())

/** The walk scan runs only while the box is on and the list has a MAC. */
fun bleScanWanted(recordOn: Boolean, allow: Collection<String>): Boolean =
    recordOn && allow.isNotEmpty()

/** `no_list` when the box is on and the list has no MAC. Omitted otherwise. */
fun bleNoListReason(recordOn: Boolean, allow: Collection<String>): String? =
    if (recordOn && allow.isEmpty()) "no_list" else null

data class NtripConfig(
    val host: String,
    val port: Int,
    val mount: String,
    val username: String,
    val password: String,
    val intervalMs: Long,
    val minIntervalMs: Long,
)

object WalkSettings {
    private const val PREFS = "walk_settings"
    private const val CRED_PREFS = "ntrip_credentials"

    fun scanChoices(): List<Long> = (8..20).map { it * 1000L }

    fun rttChoices(): List<Long> = (2..9).map { it * 1000L }

    fun pauseChoices(): List<Long> = (1..30).map { it * 1000L } + listOf(60_000L)

    fun bleWindowChoices(): List<Long> = listOf(1_000L, 2_000L, 5_000L, 10_000L)

    fun scanTimeoutMs(context: Context): Long = choice(context, "scan_timeout_ms", WalkConstants.SCAN_TIMEOUT_MS, scanChoices())

    fun rttTimeoutMs(context: Context): Long = choice(context, "rtt_timeout_ms", WalkConstants.RTT_TIMEOUT_MS, rttChoices())

    fun pauseMs(context: Context): Long = choice(context, "pause_ms", WalkConstants.PAUSE_MS, pauseChoices())

    fun bleWindowMs(context: Context): Long = choice(context, "ble_window_ms", WalkConstants.BLE_WINDOW_MS, bleWindowChoices())

    fun dwellMs(context: Context): Long = prefs(context).getLong("dwell_ms", WalkConstants.DWELL_MS)

    fun rttRetryMs(context: Context): Long = prefs(context).getLong("rtt_retry_ms", WalkConstants.RTT_RETRY_MS)

    fun uwbTimeoutMs(context: Context): Long = prefs(context).getLong("uwb_timeout_ms", WalkConstants.UWB_TIMEOUT_MS)

    fun gpsOn(context: Context): Boolean = locationSourceOn(storedBool(context, "gps"), gpsReceiverPresent(context))

    fun stepsOn(context: Context): Boolean = locationSourceOn(storedBool(context, "steps"), stepCounterPresent(context))

    fun arcoreOn(context: Context): Boolean = locationSourceOn(storedBool(context, "arcore"), cameraTrackingPresent(context))

    fun nfcLocationsOn(context: Context): Boolean = locationSourceOn(storedBool(context, "nfc_locations"), nfcPresent(context))

    fun setNfcLocationsOn(context: Context, value: Boolean) = putBool(context, "nfc_locations", value)

    fun arcoreStored(context: Context): Boolean = prefs(context).contains("arcore")

    fun bleRecordStored(context: Context): Boolean? = storedBool(context, "ble_record")

    fun setScanTimeoutMs(context: Context, value: Long) = putLong(context, "scan_timeout_ms", value)

    fun setRttTimeoutMs(context: Context, value: Long) = putLong(context, "rtt_timeout_ms", value)

    fun setPauseMs(context: Context, value: Long) = putLong(context, "pause_ms", value)

    fun setDwellMs(context: Context, value: Long) = putLong(context, "dwell_ms", value)

    fun setRttRetryMs(context: Context, value: Long) = putLong(context, "rtt_retry_ms", value)

    fun setUwbTimeoutMs(context: Context, value: Long) = putLong(context, "uwb_timeout_ms", value)

    /**
     * Meters between samples that should still meet. Not stored in the walk file.
     * A stored 0 stays 0. Two scans at one point are not two spots.
     */
    fun walkSpacingM(context: Context): Double {
        val stored = prefs(context).getString("walk_spacing_m", null)?.toDoubleOrNull()
        if (stored == null || !stored.isFinite() || stored < 0.0) return 8.0
        return stored
    }

    fun setWalkSpacingM(context: Context, meters: Double) = putPositive(context, "walk_spacing_m", meters)

    fun setBleWindowMs(context: Context, value: Long) = putLong(context, "ble_window_ms", value)

    fun setGpsOn(context: Context, value: Boolean) = putBool(context, "gps", value)

    fun setStepsOn(context: Context, value: Boolean) = putBool(context, "steps", value)

    fun setArcoreOn(context: Context, value: Boolean) = putBool(context, "arcore", value)

    fun setBleRecordOn(context: Context, value: Boolean) = putBool(context, "ble_record", value)

    /** Off until the user asks. A stored value wins. */
    fun sendApproximatePosition(context: Context): Boolean = storedBool(context, "ntrip_send_position") ?: false

    fun setSendApproximatePosition(context: Context, value: Boolean) = putBool(context, "ntrip_send_position", value)

    /** On when nothing is stored. The caller still requires hardware, permission, and API 31. */
    fun uwbRanging(context: Context): Boolean = storedBool(context, "uwb_ranging") ?: true

    fun setUwbRanging(context: Context, value: Boolean) = putBool(context, "uwb_ranging", value)

    fun stopCorrSource(context: Context): String = prefs(context).getString("stop_corr_source", "estimated") ?: "estimated"

    fun setStopCorrSource(context: Context, value: String) {
        prefs(context).edit().putString("stop_corr_source", if (value == "time") "time" else "estimated").apply()
    }

    fun gpsCorrTimeS(context: Context): Double = positive(context, "gps_corr_time_s", 30.0)

    fun setGpsCorrTimeS(context: Context, seconds: Double) = putPositive(context, "gps_corr_time_s", seconds)

    fun stopCorrMinFixes(context: Context): Int = count(context, "stop_corr_min_fixes", 10)

    fun setStopCorrMinFixes(context: Context, value: Double) = putCount(context, "stop_corr_min_fixes", value)

    fun fsyncOn(context: Context): Boolean = storedBool(context, "fsync") ?: true

    fun setFsyncOn(context: Context, value: Boolean) = putBool(context, "fsync", value)

    /** Off until the user asks. Scan attempts stay out of the walk, the share, and backup. */
    fun recordAttempts(context: Context): Boolean = storedBool(context, "record_attempts") ?: false

    fun setRecordAttempts(context: Context, value: Boolean) = putBool(context, "record_attempts", value)

    fun walkNameFormat(context: Context): WalkNameFormat =
        WalkNameFormat.parse(prefs(context).getString("walk_name_format", null))

    fun setWalkNameFormat(context: Context, format: WalkNameFormat) {
        prefs(context).edit().putString("walk_name_format", format.encode()).apply()
    }

    fun walkListOrder(context: Context): WalkListOrder = when (prefs(context).getString("walk_list_order", null)) {
        "date" -> WalkListOrder.DATE
        "title" -> WalkListOrder.TITLE
        else -> WalkListOrder.LOCATION
    }

    fun setWalkListOrder(context: Context, order: WalkListOrder) {
        val stored = when (order) {
            WalkListOrder.DATE -> "date"
            WalkListOrder.TITLE -> "title"
            WalkListOrder.LOCATION -> "location"
        }
        prefs(context).edit().putString("walk_list_order", stored).apply()
    }

    fun channelPlanMode(context: Context): String {
        val stored = prefs(context).getString("channel_plan", "auto") ?: "auto"
        return if (stored == "country" || stored == "superset") stored else "auto"
    }

    fun setChannelPlanMode(context: Context, value: String) {
        val mode = if (value == "country" || value == "superset") value else "auto"
        prefs(context).edit().putString("channel_plan", mode).apply()
    }

    fun channelPlanCountry(context: Context): String = prefs(context).getString("channel_plan_country", "") ?: ""

    fun setChannelPlanCountry(context: Context, value: String) {
        prefs(context).edit().putString("channel_plan_country", value.trim().uppercase()).apply()
    }

    fun channelPlanDfs(context: Context): Boolean = storedBool(context, "channel_plan_dfs") ?: true

    fun setChannelPlanDfs(context: Context, value: Boolean) = putBool(context, "channel_plan_dfs", value)

    fun channelPlanNonstandard(context: Context): Boolean = storedBool(context, "channel_plan_nonstandard") ?: false

    fun setChannelPlanNonstandard(context: Context, value: Boolean) = putBool(context, "channel_plan_nonstandard", value)

    fun gpsAnchorAccuracyM(context: Context): Double {
        val stored = prefs(context).getString(GPS_ANCHOR_M, null)?.toDoubleOrNull()
        return if (stored != null && stored > 0.0) stored else WalkConstants.GPS_ANCHOR_ACCURACY_M
    }

    fun setGpsAnchorAccuracyM(context: Context, meters: Double) {
        if (!meters.isFinite() || meters <= 0.0) return
        prefs(context).edit().putString(GPS_ANCHOR_M, meters.toString()).apply()
    }

    fun ntrip(context: Context): NtripConfig {
        val stored = prefs(context)
        val port = stored.getInt(NTRIP_PORT, 2101).let { if (it in 1..65535) it else 2101 }
        val interval = stored.getLong(NTRIP_INTERVAL_MS, WalkConstants.NTRIP_INTERVAL_MS)
        val min = stored.getLong(NTRIP_MIN_INTERVAL_MS, WalkConstants.NTRIP_MIN_INTERVAL_MS)
        return NtripConfig(
            host = stored.getString(NTRIP_HOST, "").orEmpty().trim(),
            port = port,
            mount = stored.getString(NTRIP_MOUNT, "").orEmpty().trim(),
            username = creds(context).getString(NTRIP_USERNAME, "").orEmpty(),
            password = creds(context).getString(NTRIP_PASSWORD, "").orEmpty(),
            intervalMs = if (interval > 0L) interval else WalkConstants.NTRIP_INTERVAL_MS,
            minIntervalMs = if (min > 0L) min else WalkConstants.NTRIP_MIN_INTERVAL_MS,
        )
    }

    fun setNtripHost(context: Context, host: String) {
        prefs(context).edit().putString(NTRIP_HOST, host.trim()).apply()
    }

    fun setNtripPort(context: Context, port: Int) {
        if (port !in 1..65535) return
        prefs(context).edit().putInt(NTRIP_PORT, port).apply()
    }

    fun setNtripMount(context: Context, mount: String) {
        prefs(context).edit().putString(NTRIP_MOUNT, mount.trim()).apply()
    }

    fun setNtripUsername(context: Context, username: String) {
        creds(context).edit().putString(NTRIP_USERNAME, username).apply()
    }

    fun setNtripPassword(context: Context, password: String) {
        creds(context).edit().putString(NTRIP_PASSWORD, password).apply()
    }

    fun setNtripIntervalMs(context: Context, intervalMs: Long) {
        if (intervalMs <= 0L) return
        prefs(context).edit().putLong(NTRIP_INTERVAL_MS, intervalMs).apply()
    }

    fun setNtripMinIntervalMs(context: Context, intervalMs: Long) {
        if (intervalMs <= 0L) return
        prefs(context).edit().putLong(NTRIP_MIN_INTERVAL_MS, intervalMs).apply()
    }

    fun ntripEmail(context: Context): String = creds(context).getString(NTRIP_EMAIL, "").orEmpty()

    fun setNtripEmail(context: Context, email: String) {
        creds(context).edit().putString(NTRIP_EMAIL, email.trim()).apply()
    }

    fun ntripMountLat(context: Context): Double? = storedFinite(context, NTRIP_MOUNT_LAT)

    fun ntripMountLon(context: Context): Double? = storedFinite(context, NTRIP_MOUNT_LON)

    fun ntripSearchLat(context: Context): Double? = storedFinite(context, NTRIP_SEARCH_LAT)

    fun ntripSearchLon(context: Context): Double? = storedFinite(context, NTRIP_SEARCH_LON)

    fun setNtripSearchPlace(context: Context, lat: Double, lon: Double) {
        if (!lat.isFinite() || !lon.isFinite()) return
        prefs(context).edit().putString(NTRIP_SEARCH_LAT, lat.toString()).putString(NTRIP_SEARCH_LON, lon.toString()).apply()
    }

    fun clearNtripSearchPlace(context: Context) {
        prefs(context).edit().remove(NTRIP_SEARCH_LAT).remove(NTRIP_SEARCH_LON).apply()
    }

    /** Drops the saved mount so DGPS stays off. The email and per-host account passwords stay. */
    fun clearNtripMount(context: Context) {
        prefs(context).edit()
            .putString(NTRIP_HOST, "")
            .putString(NTRIP_MOUNT, "")
            .remove(NTRIP_MOUNT_LAT)
            .remove(NTRIP_MOUNT_LON)
            .apply()
        creds(context).edit().remove(NTRIP_USERNAME).remove(NTRIP_PASSWORD).apply()
    }

    /** Forgets the saved base position so the next fix searches again. The mount string stays until that search. */
    fun clearNtripMountPosition(context: Context) {
        prefs(context).edit()
            .remove(NTRIP_MOUNT_LAT)
            .remove(NTRIP_MOUNT_LON)
            .remove(NTRIP_SEARCH_LAT)
            .remove(NTRIP_SEARCH_LON)
            .apply()
    }

    internal fun saveFoundMount(context: Context, found: FoundMount) {
        setNtripHost(context, found.host)
        setNtripPort(context, found.port)
        setNtripMount(context, found.mount)
        setNtripUsername(context, found.username)
        setNtripPassword(context, found.password)
        prefs(context).edit()
            .putString(NTRIP_MOUNT_LAT, found.lat.toString())
            .putString(NTRIP_MOUNT_LON, found.lon.toString())
            .remove(NTRIP_SEARCH_LAT)
            .remove(NTRIP_SEARCH_LON)
            .apply()
    }

    fun accountLogin(context: Context, host: String): Pair<String, String>? {
        val user = creds(context).getString(accountUserKey(host), "").orEmpty()
        val password = creds(context).getString(accountPassKey(host), "").orEmpty()
        if (user.isBlank() || password.isBlank()) return null
        return user to password
    }

    fun hasAccountPassword(context: Context, host: String): Boolean {
        return creds(context).getString(accountPassKey(host), "").orEmpty().isNotBlank()
    }

    fun setAccountLogin(context: Context, host: String, username: String, password: String) {
        creds(context).edit()
            .putString(accountUserKey(host), username)
            .putString(accountPassKey(host), password)
            .apply()
    }

    /** The file he loaded, when it is present. Otherwise the shipped list. A bad file adds no hosts. */
    internal fun loadCasterEntries(context: Context): List<CasterEntry> {
        val text = try {
            val override = File(context.filesDir, CASTER_FILE)
            if (override.isFile) override.readText()
            else context.assets.open(CASTER_FILE).bufferedReader().use { it.readText() }
        } catch (_: Throwable) {
            return emptyList()
        }
        return parseCasterFile(text) ?: emptyList()
    }

    /** Replaces the shipped list only when the text is a caster array. */
    fun storeCasterFile(context: Context, text: String): Boolean {
        if (parseCasterFile(text) == null) return false
        return try {
            File(context.filesDir, CASTER_FILE).writeText(text)
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun storedFinite(context: Context, key: String): Double? {
        val value = prefs(context).getString(key, null)?.toDoubleOrNull() ?: return null
        return value.takeIf { it.isFinite() }
    }

    private fun accountUserKey(host: String) = "ntrip_acct_user_" + hostKey(host)

    private fun accountPassKey(host: String) = "ntrip_acct_pass_" + hostKey(host)

    private fun hostKey(host: String) = host.trim().lowercase().replace(Regex("[^a-z0-9]+"), "_")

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

    fun gpsResidualRms(context: Context): Double = positive(context, GPS_RESIDUAL_RMS, WalkConstants.GPS_RESIDUAL_RMS)

    fun setGpsResidualRms(context: Context, rms: Double) = putPositive(context, GPS_RESIDUAL_RMS, rms)

    fun setGpsPairFactor(context: Context, factor: Double) = putPositive(context, GPS_PAIR_FACTOR, factor)

    fun directionDisagreeDeg(context: Context): Double = positive(context, DIRECTION_DISAGREE_DEG, WalkConstants.DIRECTION_DISAGREE_DEG)

    fun setDirectionDisagreeDeg(context: Context, degrees: Double) = putPositive(context, DIRECTION_DISAGREE_DEG, degrees)

    fun outlierSigma(context: Context): Double = positive(context, OUTLIER_SIGMA, WalkConstants.OUTLIER_SIGMA)

    fun setOutlierSigma(context: Context, value: Double) = putPositive(context, OUTLIER_SIGMA, value)

    fun unknownZM(context: Context): Double = positive(context, UNKNOWN_Z_M, WalkConstants.UNKNOWN_Z_M)

    fun setUnknownZM(context: Context, meters: Double) = putPositive(context, UNKNOWN_Z_M, meters)

    fun venueMaxM(context: Context): Double = positive(context, VENUE_MAX_M, WalkConstants.VENUE_MAX_M)

    fun setVenueMaxM(context: Context, meters: Double) = putPositive(context, VENUE_MAX_M, meters)

    fun rttMaxStddevM(context: Context): Double = positive(context, RTT_MAX_STDDEV_M, WalkConstants.RTT_MAX_STDDEV_M)

    fun setRttMaxStddevM(context: Context, meters: Double) = putPositive(context, RTT_MAX_STDDEV_M, meters)

    fun rttMinSuccesses(context: Context): Int = count(context, RTT_MIN_SUCCESSES, WalkConstants.RTT_MIN_SUCCESSES)

    fun setRttMinSuccesses(context: Context, count: Double) = putCount(context, RTT_MIN_SUCCESSES, count)

    fun rttMaxM(context: Context): Double = positive(context, RTT_MAX_M, WalkConstants.RTT_MAX_M)

    fun setRttMaxM(context: Context, meters: Double) = putPositive(context, RTT_MAX_M, meters)

    fun fitStrongM(context: Context): Double = positive(context, FIT_STRONG_M, WalkConstants.FIT_STRONG_M)

    fun setFitStrongM(context: Context, meters: Double) = putPositive(context, FIT_STRONG_M, meters)

    fun fitWeakM(context: Context): Double = positive(context, FIT_WEAK_M, WalkConstants.FIT_WEAK_M)

    fun setFitWeakM(context: Context, meters: Double) = putPositive(context, FIT_WEAK_M, meters)

    fun residualSolidM(context: Context): Double = positive(context, RESIDUAL_SOLID_M, WalkConstants.RESIDUAL_SOLID_M)

    fun setResidualSolidM(context: Context, meters: Double) = putPositive(context, RESIDUAL_SOLID_M, meters)

    fun residualStrongM(context: Context): Double = positive(context, RESIDUAL_STRONG_M, WalkConstants.RESIDUAL_STRONG_M)

    fun setResidualStrongM(context: Context, meters: Double) = putPositive(context, RESIDUAL_STRONG_M, meters)

    fun residualWeakM(context: Context): Double = positive(context, RESIDUAL_WEAK_M, WalkConstants.RESIDUAL_WEAK_M)

    fun setResidualWeakM(context: Context, meters: Double) = putPositive(context, RESIDUAL_WEAK_M, meters)

    fun uwbMaxErrorM(context: Context): Double = positive(context, UWB_MAX_ERROR_M, WalkConstants.UWB_MAX_ERROR_M)

    fun setUwbMaxErrorM(context: Context, meters: Double) = putPositive(context, UWB_MAX_ERROR_M, meters)

    fun uwbMinCount(context: Context): Int = count(context, UWB_MIN_COUNT, WalkConstants.UWB_MIN_COUNT)

    fun setUwbMinCount(context: Context, count: Double) = putCount(context, UWB_MIN_COUNT, count)

    fun uwbOffAxisDeg(context: Context): Double = positive(context, UWB_OFF_AXIS_DEG, WalkConstants.UWB_OFF_AXIS_DEG)

    fun setUwbOffAxisDeg(context: Context, degrees: Double) = putPositive(context, UWB_OFF_AXIS_DEG, degrees)

    fun uwbAngleWeight(context: Context): Double = positive(context, UWB_ANGLE_WEIGHT, WalkConstants.UWB_ANGLE_WEIGHT)

    fun setUwbAngleWeight(context: Context, weight: Double) = putPositive(context, UWB_ANGLE_WEIGHT, weight)

    fun uwbModuleOffsetM(context: Context): Double = signedDouble(context, UWB_MODULE_OFFSET_M, WalkConstants.UWB_MODULE_OFFSET_M)

    fun setUwbModuleOffsetM(context: Context, meters: Double) = setSignedDouble(context, UWB_MODULE_OFFSET_M, meters)

    fun uwbModuleOffsetSigmaM(context: Context): Double = nonNegative(context, UWB_MODULE_OFFSET_SIGMA_M, WalkConstants.UWB_MODULE_OFFSET_SIGMA_M)

    fun setUwbModuleOffsetSigmaM(context: Context, meters: Double) = putNonNegative(context, UWB_MODULE_OFFSET_SIGMA_M, meters)

    fun uwbPhoneOffsetM(context: Context): Double = signedDouble(context, UWB_PHONE_OFFSET_M, WalkConstants.UWB_PHONE_OFFSET_M)

    fun setUwbPhoneOffsetM(context: Context, meters: Double) = setSignedDouble(context, UWB_PHONE_OFFSET_M, meters)

    fun uwbPhoneOffsetSigmaM(context: Context): Double = nonNegative(context, UWB_PHONE_OFFSET_SIGMA_M, WalkConstants.UWB_PHONE_OFFSET_SIGMA_M)

    fun setUwbPhoneOffsetSigmaM(context: Context, meters: Double) = putNonNegative(context, UWB_PHONE_OFFSET_SIGMA_M, meters)

    fun rttOffsetM(context: Context): Double = signedDouble(context, RTT_OFFSET_M, WalkConstants.RTT_OFFSET_M)

    fun setRttOffsetM(context: Context, meters: Double) = setSignedDouble(context, RTT_OFFSET_M, meters)

    fun rttOffsetSigmaM(context: Context): Double = nonNegative(context, RTT_OFFSET_SIGMA_M, WalkConstants.RTT_OFFSET_SIGMA_M)

    fun setRttOffsetSigmaM(context: Context, meters: Double) = putNonNegative(context, RTT_OFFSET_SIGMA_M, meters)

    fun phoneHeightM(context: Context): Double = nonNegative(context, PHONE_HEIGHT_M, WalkConstants.PHONE_HEIGHT_M)

    fun setPhoneHeightM(context: Context, meters: Double) = putNonNegative(context, PHONE_HEIGHT_M, meters)

    fun phoneHeightSigmaM(context: Context): Double = nonNegative(context, PHONE_HEIGHT_SIGMA_M, WalkConstants.PHONE_HEIGHT_SIGMA_M)

    fun setPhoneHeightSigmaM(context: Context, meters: Double) = putNonNegative(context, PHONE_HEIGHT_SIGMA_M, meters)

    fun triDegenErrM(context: Context): Double = positive(context, TRI_DEGEN_ERR_M, WalkConstants.TRI_DEGEN_ERR_M)

    fun setTriDegenErrM(context: Context, meters: Double) = putPositive(context, TRI_DEGEN_ERR_M, meters)

    fun uwbAngleSigmaDeg(context: Context): Double = positive(context, UWB_ANGLE_SIGMA_DEG, WalkConstants.UWB_ANGLE_SIGMA_DEG)

    fun setUwbAngleSigmaDeg(context: Context, degrees: Double) = putPositive(context, UWB_ANGLE_SIGMA_DEG, degrees)

    fun rttNoiseFloorM(context: Context): Double = nonNegative(context, RTT_NOISE_FLOOR_M, WalkConstants.RTT_NOISE_FLOOR_M)

    fun setRttNoiseFloorM(context: Context, meters: Double) = putNonNegative(context, RTT_NOISE_FLOOR_M, meters)

    fun uwbPhoneNoiseFloorM(context: Context): Double = nonNegative(context, UWB_PHONE_NOISE_FLOOR_M, WalkConstants.UWB_PHONE_NOISE_FLOOR_M)

    fun setUwbPhoneNoiseFloorM(context: Context, meters: Double) = putNonNegative(context, UWB_PHONE_NOISE_FLOOR_M, meters)

    fun uwbModuleNoiseFloorM(context: Context): Double = nonNegative(context, UWB_MODULE_NOISE_FLOOR_M, WalkConstants.UWB_MODULE_NOISE_FLOOR_M)

    fun setUwbModuleNoiseFloorM(context: Context, meters: Double) = putNonNegative(context, UWB_MODULE_NOISE_FLOOR_M, meters)

    fun triDriftSlopeSigma(context: Context): Double = positive(context, TRI_DRIFT_SLOPE_SIGMA, WalkConstants.TRI_DRIFT_SLOPE_SIGMA)

    fun setTriDriftSlopeSigma(context: Context, sigma: Double) = putPositive(context, TRI_DRIFT_SLOPE_SIGMA, sigma)

    fun tri3dMinRanges(context: Context): Int = count(context, TRI_3D_MIN_RANGES, WalkConstants.TRI_3D_MIN_RANGES)

    fun setTri3dMinRanges(context: Context, count: Double) = putCount(context, TRI_3D_MIN_RANGES, count)

    fun tri3dMinZSpreadM(context: Context): Double = positive(context, TRI_3D_MIN_Z_SPREAD_M, WalkConstants.TRI_3D_MIN_Z_SPREAD_M)

    fun setTri3dMinZSpreadM(context: Context, meters: Double) = putPositive(context, TRI_3D_MIN_Z_SPREAD_M, meters)

    fun triMirrorMotionMaxM(context: Context): Double = positive(context, TRI_MIRROR_MOTION_MAX_M, WalkConstants.TRI_MIRROR_MOTION_MAX_M)

    fun setTriMirrorMotionMaxM(context: Context, meters: Double) = putPositive(context, TRI_MIRROR_MOTION_MAX_M, meters)

    fun rssiMinAps(context: Context): Int = count(context, RSSI_MIN_APS, WalkConstants.RSSI_MIN_APS)

    fun setRssiMinAps(context: Context, count: Double) = putCount(context, RSSI_MIN_APS, count)

    fun rssiMinDbm(context: Context): Int {
        val stored = prefs(context).getString(RSSI_MIN_DBM, null)?.toDoubleOrNull()
        return if (stored != null && stored.isFinite()) stored.toInt() else WalkConstants.RSSI_MIN_DBM
    }

    fun setRssiMinDbm(context: Context, dbm: Double) {
        if (!dbm.isFinite()) return
        prefs(context).edit().putString(RSSI_MIN_DBM, dbm.toInt().toString()).apply()
    }

    fun rssiAgreeDb(context: Context): Double = positive(context, RSSI_AGREE_DB, WalkConstants.RSSI_AGREE_DB)

    fun setRssiAgreeDb(context: Context, db: Double) = putPositive(context, RSSI_AGREE_DB, db)

    fun fieldUtMin(context: Context): Double = positive(context, FIELD_UT_MIN, WalkConstants.FIELD_UT_MIN)

    fun setFieldUtMin(context: Context, microtesla: Double) = putPositive(context, FIELD_UT_MIN, microtesla)

    fun fieldUtMax(context: Context): Double = positive(context, FIELD_UT_MAX, WalkConstants.FIELD_UT_MAX)

    fun setFieldUtMax(context: Context, microtesla: Double) = putPositive(context, FIELD_UT_MAX, microtesla)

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

    fun recordEveryFrame(context: Context): Boolean = storedBool(context, "record_every_frame") ?: WalkConstants.POSE_RECORD_EVERY_FRAME

    fun setRecordEveryFrame(context: Context, value: Boolean) = putBool(context, "record_every_frame", value)

    fun poseDistanceM(context: Context): Double = positive(context, "pose_distance_m", WalkConstants.POSE_DISTANCE_M)

    fun setPoseDistanceM(context: Context, metres: Double) = putPositive(context, "pose_distance_m", metres)

    fun poseElapsedS(context: Context): Double = positive(context, "pose_elapsed_s", WalkConstants.POSE_ELAPSED_S)

    fun setPoseElapsedS(context: Context, seconds: Double) = putPositive(context, "pose_elapsed_s", seconds)

    fun poseHeadingDeg(context: Context): Double = positive(context, "pose_heading_deg", WalkConstants.POSE_HEADING_DEG)

    fun setPoseHeadingDeg(context: Context, degrees: Double) = putPositive(context, "pose_heading_deg", degrees)

    fun sectionJumpM(context: Context): Double = positive(context, "section_jump_m", WalkConstants.SECTION_JUMP_M)

    fun setSectionJumpM(context: Context, metres: Double) = putPositive(context, "section_jump_m", metres)

    fun stillEnterM(context: Context): Double = positive(context, "still_enter_m", WalkConstants.STILL_ENTER_M)

    fun setStillEnterM(context: Context, metres: Double) = putPositive(context, "still_enter_m", metres)

    fun stillWindowS(context: Context): Double = positive(context, "still_window_s", WalkConstants.STILL_WINDOW_S)

    fun setStillWindowS(context: Context, seconds: Double) = putPositive(context, "still_window_s", seconds)

    fun stillLeaveM(context: Context): Double = positive(context, "still_leave_m", WalkConstants.STILL_LEAVE_M)

    fun setStillLeaveM(context: Context, metres: Double) = putPositive(context, "still_leave_m", metres)

    fun stillAccelStd(context: Context): Double = positive(context, "still_accel_std", WalkConstants.STILL_ACCEL_STD)

    fun setStillAccelStd(context: Context, metresPerSecondSquared: Double) = putPositive(context, "still_accel_std", metresPerSecondSquared)

    fun uncertaintyGrowthM(context: Context): Double = positive(context, "uncertainty_growth_m", WalkConstants.UNCERTAINTY_GROWTH_M)

    fun setUncertaintyGrowthM(context: Context, metres: Double) = putPositive(context, "uncertainty_growth_m", metres)

    internal fun poseRecordSettings(context: Context): PoseRecordSettings = PoseRecordSettings(
        recordEveryFrame = recordEveryFrame(context),
        distanceM = poseDistanceM(context),
        elapsedS = poseElapsedS(context),
        headingDeg = poseHeadingDeg(context),
        sectionJumpM = sectionJumpM(context),
        stillEnterM = stillEnterM(context),
        stillWindowS = stillWindowS(context),
        stillLeaveM = stillLeaveM(context),
        stillAccelStd = stillAccelStd(context),
        uncertaintyGrowthM = uncertaintyGrowthM(context),
    )

    fun placeSettings(context: Context): PlaceSettings = PlaceSettings(
        gpsAnchorM = gpsAnchorAccuracyM(context),
        stepDriftM = stepDriftM(context),
        moveNoticeM = moveNoticeM(context),
        arcoreScaleMin = arcoreScaleMin(context),
        arcoreScaleMax = arcoreScaleMax(context),
        gpsPairFactor = gpsPairFactor(context),
        directionDisagreeDeg = directionDisagreeDeg(context),
        outlierSigma = outlierSigma(context),
        venueMaxM = venueMaxM(context),
        rttMaxStddevM = rttMaxStddevM(context),
        rttMinSuccesses = rttMinSuccesses(context),
        rttMaxM = rttMaxM(context),
        fitStrongM = fitStrongM(context),
        fitWeakM = fitWeakM(context),
        residualSolidM = residualSolidM(context),
        residualStrongM = residualStrongM(context),
        residualWeakM = residualWeakM(context),
        uwbMaxErrorM = uwbMaxErrorM(context),
        uwbMinCount = uwbMinCount(context),
        uwbOffAxisDeg = uwbOffAxisDeg(context),
        uwbAngleWeight = uwbAngleWeight(context),
        uwbModuleOffsetM = uwbModuleOffsetM(context),
        uwbModuleOffsetSigmaM = uwbModuleOffsetSigmaM(context),
        uwbPhoneOffsetM = uwbPhoneOffsetM(context),
        uwbPhoneOffsetSigmaM = uwbPhoneOffsetSigmaM(context),
        rttOffsetM = rttOffsetM(context),
        rttOffsetSigmaM = rttOffsetSigmaM(context),
        phoneHeightM = phoneHeightM(context),
        phoneHeightSigmaM = phoneHeightSigmaM(context),
        triDegenErrM = triDegenErrM(context),
        uwbAngleSigmaDeg = uwbAngleSigmaDeg(context),
        rttNoiseFloorM = rttNoiseFloorM(context),
        uwbPhoneNoiseFloorM = uwbPhoneNoiseFloorM(context),
        uwbModuleNoiseFloorM = uwbModuleNoiseFloorM(context),
        triDriftSlopeSigma = triDriftSlopeSigma(context),
        tri3dMinRanges = tri3dMinRanges(context),
        tri3dMinZSpreadM = tri3dMinZSpreadM(context),
        triMirrorMotionMaxM = triMirrorMotionMaxM(context),
        rssiMinAps = rssiMinAps(context),
        rssiMinDbm = rssiMinDbm(context),
        rssiAgreeDb = rssiAgreeDb(context),
        fieldUtMin = fieldUtMin(context),
        fieldUtMax = fieldUtMax(context),
        gpsResidualRms = gpsResidualRms(context),
        displayMergeM = positive(context, "display_merge_m", WalkConstants.DISPLAY_MERGE_M),
        atApOffsetM = positive(context, "at_ap_offset_m", WalkConstants.AT_AP_OFFSET_M),
        atApOffsetSigmaM = positive(context, "at_ap_offset_sigma_m", WalkConstants.AT_AP_OFFSET_SIGMA_M),
        unknownZM = unknownZM(context),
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

    /** Display filter for the hidden lists. Off leaves the lists in place. */
    fun hideOnMap(context: Context): Boolean = prefs(context).getBoolean(HIDE_ON_MAP, true)

    fun setHideOnMap(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(HIDE_ON_MAP, enabled).apply()
    }

    /** Hidden lists when the display filter is on. Empty when it is off. */
    fun hiddenForDisplay(context: Context): Pair<Set<String>, Set<String>> {
        if (!hideOnMap(context)) return emptySet<String>() to emptySet()
        return hiddenSsids(context) to hiddenBssids(context)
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

    /** Signed finite double getter (accepts negative, zero, and positive finite values). */
    fun signedDouble(context: Context, key: String, fallback: Double): Double {
        val stored = prefs(context).getString(key, null)?.toDoubleOrNull()
        return if (stored != null && stored.isFinite()) stored else fallback
    }

    /** Signed finite double setter (rejects NaN and infinities). */
    fun setSignedDouble(context: Context, key: String, value: Double) {
        if (!value.isFinite()) return
        prefs(context).edit().putString(key, value.toString()).apply()
    }

    private fun nonNegative(context: Context, key: String, fallback: Double): Double {
        val stored = prefs(context).getString(key, null)?.toDoubleOrNull()
        return if (stored != null && stored.isFinite() && stored >= 0.0) stored else fallback
    }

    private fun putNonNegative(context: Context, key: String, value: Double) {
        if (!value.isFinite() || value < 0.0) return
        prefs(context).edit().putString(key, value.toString()).apply()
    }

    private fun positive(context: Context, key: String, fallback: Double): Double {
        val stored = prefs(context).getString(key, null)?.toDoubleOrNull()
        return if (stored != null && stored.isFinite() && stored > 0.0) stored else fallback
    }

    private fun putPositive(context: Context, key: String, value: Double) {
        if (!value.isFinite() || value <= 0.0) return
        prefs(context).edit().putString(key, value.toString()).apply()
    }

    private fun count(context: Context, key: String, fallback: Int): Int {
        val stored = prefs(context).getString(key, null)?.toDoubleOrNull()
        return if (stored != null && stored >= 1.0) stored.toInt() else fallback
    }

    private fun putCount(context: Context, key: String, value: Double) {
        if (!value.isFinite() || value < 1.0) return
        prefs(context).edit().putString(key, value.toInt().toString()).apply()
    }

    private fun stringSet(context: Context, key: String): Set<String> {
        val raw = prefs(context).getStringSet(key, emptySet()) ?: emptySet()
        return raw.toSet()
    }

    private fun putStringSet(context: Context, key: String, values: Set<String>) {
        prefs(context).edit().putStringSet(key, HashSet(values)).apply()
    }

    private fun prefs(context: Context): SharedPreferences {
        QaBridge.hooks?.settingsStore()?.let { return it }
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

    private fun creds(context: Context): SharedPreferences {
        if (QaBridge.qa) return QaEmptyPrefs
        migrateCredentials(context)
        return context.getSharedPreferences(CRED_PREFS, Context.MODE_PRIVATE)
    }

    /** Copies a username or password still stored in walk_settings, then removes those keys. */
    private fun migrateCredentials(context: Context) {
        if (QaBridge.qa) return
        val stored = prefs(context)
        val hasUser = stored.contains(NTRIP_USERNAME)
        val hasPassword = stored.contains(NTRIP_PASSWORD)
        if (!hasUser && !hasPassword) return
        val cred = context.getSharedPreferences(CRED_PREFS, Context.MODE_PRIVATE)
        val copy = cred.edit()
        if (hasUser && !cred.contains(NTRIP_USERNAME)) {
            copy.putString(NTRIP_USERNAME, stored.getString(NTRIP_USERNAME, "").orEmpty())
        }
        if (hasPassword && !cred.contains(NTRIP_PASSWORD)) {
            copy.putString(NTRIP_PASSWORD, stored.getString(NTRIP_PASSWORD, "").orEmpty())
        }
        if (!copy.commit()) return
        stored.edit().remove(NTRIP_USERNAME).remove(NTRIP_PASSWORD).commit()
    }

    private const val GREEN = "green_dbm"
    private const val YELLOW = "yellow_dbm"
    private const val ORANGE = "orange_dbm"
    private const val HIDDEN_SSIDS = "hidden_ssids"
    private const val HIDDEN_BSSIDS = "hidden_bssids"
    private const val GPS_ANCHOR_M = "gps_anchor_m"
    private const val NTRIP_HOST = "ntrip_host"
    private const val NTRIP_PORT = "ntrip_port"
    private const val NTRIP_MOUNT = "ntrip_mount"
    private const val NTRIP_USERNAME = "ntrip_username"
    private const val NTRIP_PASSWORD = "ntrip_password"
    private const val NTRIP_INTERVAL_MS = "ntrip_interval_ms"
    private const val NTRIP_MIN_INTERVAL_MS = "ntrip_min_interval_ms"
    private const val NTRIP_EMAIL = "ntrip_email"
    private const val NTRIP_MOUNT_LAT = "ntrip_mount_lat"
    private const val NTRIP_MOUNT_LON = "ntrip_mount_lon"
    private const val NTRIP_SEARCH_LAT = "ntrip_search_lat"
    private const val NTRIP_SEARCH_LON = "ntrip_search_lon"
    private const val CASTER_FILE = "ntrip-casters.json"
    private const val STEP_DRIFT_M = "step_drift_m"
    private const val MOVE_NOTICE_M = "move_notice_m"
    private const val ARCORE_SCALE_MIN = "arcore_scale_min"
    private const val ARCORE_SCALE_MAX = "arcore_scale_max"
    private const val GPS_PAIR_FACTOR = "gps_pair_factor"
    private const val GPS_RESIDUAL_RMS = "gps_residual_rms"
    private const val DIRECTION_DISAGREE_DEG = "direction_disagree_deg"
    private const val OUTLIER_SIGMA = "outlier_sigma"
    private const val UNKNOWN_Z_M = "unknown_z_m"
    private const val VENUE_MAX_M = "venue_max_m"
    private const val RTT_MAX_STDDEV_M = "rtt_max_stddev_m"
    private const val RTT_MIN_SUCCESSES = "rtt_min_successes"
    private const val RTT_MAX_M = "rtt_max_m"
    private const val FIT_STRONG_M = "fit_strong_m"
    private const val FIT_WEAK_M = "fit_weak_m"
    private const val RESIDUAL_SOLID_M = "residual_solid_m"
    private const val RESIDUAL_STRONG_M = "residual_strong_m"
    private const val RESIDUAL_WEAK_M = "residual_weak_m"
    private const val UWB_MAX_ERROR_M = "uwb_max_error_m"
    private const val UWB_MIN_COUNT = "uwb_min_count"
    private const val UWB_OFF_AXIS_DEG = "uwb_off_axis_deg"
    private const val UWB_ANGLE_WEIGHT = "uwb_angle_weight"
    private const val UWB_MODULE_OFFSET_M = "uwb_module_offset_m"
    private const val UWB_MODULE_OFFSET_SIGMA_M = "uwb_module_offset_sigma_m"
    private const val UWB_PHONE_OFFSET_M = "uwb_phone_offset_m"
    private const val UWB_PHONE_OFFSET_SIGMA_M = "uwb_phone_offset_sigma_m"
    private const val RTT_OFFSET_M = "rtt_offset_m"
    private const val RTT_OFFSET_SIGMA_M = "rtt_offset_sigma_m"
    private const val PHONE_HEIGHT_M = "phone_height_m"
    private const val PHONE_HEIGHT_SIGMA_M = "phone_height_sigma_m"
    private const val TRI_DEGEN_ERR_M = "tri_degen_err_m"
    private const val UWB_ANGLE_SIGMA_DEG = "uwb_angle_sigma_deg"
    private const val RTT_NOISE_FLOOR_M = "rtt_noise_floor_m"
    private const val UWB_PHONE_NOISE_FLOOR_M = "uwb_phone_noise_floor_m"
    private const val UWB_MODULE_NOISE_FLOOR_M = "uwb_module_noise_floor_m"
    private const val TRI_DRIFT_SLOPE_SIGMA = "tri_drift_slope_sigma"
    private const val TRI_3D_MIN_RANGES = "tri_3d_min_ranges"
    private const val TRI_3D_MIN_Z_SPREAD_M = "tri_3d_min_z_spread_m"
    private const val TRI_MIRROR_MOTION_MAX_M = "tri_mirror_motion_max_m"
    private const val RSSI_MIN_APS = "rssi_min_aps"
    private const val RSSI_MIN_DBM = "rssi_min_dbm"
    private const val RSSI_AGREE_DB = "rssi_agree_db"
    private const val FIELD_UT_MIN = "field_ut_min"
    private const val FIELD_UT_MAX = "field_ut_max"
    private const val CONTENTION_FLOOR = "contention_floor_dbm"
    private const val CONTENTION_MARGIN = "contention_margin_db"
    private const val CONTENTION_TINT = "contention_tint"
    private const val HIDE_ON_MAP = "hide_on_map"
}
