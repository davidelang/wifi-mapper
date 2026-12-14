package com.davidlang.wifimapper

/** Pose handoff bits. Bit 0 is GPS, bit 1 is steps, bit 2 is ARCore. */
internal const val SOURCE_BIT_GPS = 1
internal const val SOURCE_BIT_STEPS = 2
internal const val SOURCE_BIT_AR = 4

internal const val SOURCE_COLOR_OK = 0xFF66BB6A.toInt()
internal const val SOURCE_COLOR_DEGRADED = 0xFFFFB300.toInt()
internal const val SOURCE_COLOR_BAD = 0xFFEF5350.toInt()
internal const val SOURCE_COLOR_OFF = 0xFF9E9E9E.toInt()

internal enum class SourceState {
    OK,
    DEGRADED,
    BAD,
    OFF,
}

internal fun sourceStateColor(state: SourceState): Int = when (state) {
    SourceState.OK -> SOURCE_COLOR_OK
    SourceState.DEGRADED -> SOURCE_COLOR_DEGRADED
    SourceState.BAD -> SOURCE_COLOR_BAD
    SourceState.OFF -> SOURCE_COLOR_OFF
}

internal fun sourceStateBadge(state: SourceState): String = when (state) {
    SourceState.OK -> ""
    SourceState.DEGRADED -> "!"
    SourceState.BAD -> "×"
    SourceState.OFF -> "–"
}

internal fun gpsSourceState(
    running: Boolean,
    gpsOn: Boolean,
    gpsPresent: Boolean,
    gpsUpdating: Boolean,
    gpsAccuracyM: Double?,
    gpsLimitM: Double,
): SourceState {
    if (!running || !gpsOn) return SourceState.OFF
    if (!gpsPresent || !gpsUpdating || gpsAccuracyM == null || !gpsAccuracyM.isFinite()) {
        return SourceState.BAD
    }
    if (gpsAccuracyM > gpsLimitM) return SourceState.DEGRADED
    return SourceState.OK
}

internal fun stepsSourceState(
    running: Boolean,
    stepsOn: Boolean,
    stepsPresent: Boolean,
    stepsUpdating: Boolean,
    stepDriftM: Double?,
    stepLimitM: Double,
): SourceState {
    if (!running || !stepsOn) return SourceState.OFF
    if (!stepsPresent || !stepsUpdating || stepDriftM == null || !stepDriftM.isFinite()) {
        return SourceState.BAD
    }
    if (stepDriftM > stepLimitM) return SourceState.DEGRADED
    return SourceState.OK
}

internal fun arSourceState(
    running: Boolean,
    arOn: Boolean,
    arPresent: Boolean,
    arUpdating: Boolean,
    arTracking: Boolean,
    arGrade: String?,
    arAccuracyM: Double?,
    arLimitM: Double,
    arCompassRejected: Boolean,
): SourceState {
    if (!running || !arOn) return SourceState.OFF
    if (!arPresent || !arUpdating || !arTracking) return SourceState.BAD
    if (arGrade == null || arGrade == GRADE_UNPLACED) return SourceState.BAD
    if (arAccuracyM != null && (!arAccuracyM.isFinite() || arAccuracyM > arLimitM)) return SourceState.BAD
    if (arCompassRejected || arAccuracyM == null || !arAccuracyM.isFinite() || arGrade == GRADE_WEAK) {
        return SourceState.DEGRADED
    }
    return SourceState.OK
}

internal enum class WaasState {
    IN_FIX,
    VISIBLE_UNUSED,
    NOT_REPORTED,
    GPS_OFF,
    LOCATION_DENIED,
    NO_STATUS,
}

/**
 * GPS is valid when the fix is present, updating, and the accuracy is finite and at or under the anchor limit.
 * Steps need a present updating sample and a finite drift at or under the step limit.
 * ARCore is valid when it is present, updating, tracking, with finite accuracy at or under limit and non-rejected compass.
 * A source that did not win [goodSource] can still be valid.
 */
internal fun sourceValidityBits(
    gpsPresent: Boolean,
    gpsUpdating: Boolean,
    gpsAccuracyM: Double?,
    gpsLimitM: Double,
    stepsPresent: Boolean,
    stepsUpdating: Boolean,
    stepDriftM: Double?,
    stepLimitM: Double,
    arPresent: Boolean,
    arUpdating: Boolean,
    arTracking: Boolean,
    arAccuracyM: Double? = null,
    arLimitM: Double = WalkConstants.FIT_WEAK_M,
    arCompassRejected: Boolean = false,
): Int {
    var bits = 0
    val gpsAcc = gpsAccuracyM
    if (gpsPresent && gpsUpdating && gpsAcc != null && gpsAcc.isFinite() && gpsAcc <= gpsLimitM) {
        bits = bits or SOURCE_BIT_GPS
    }
    val drift = stepDriftM
    if (stepsPresent && stepsUpdating && drift != null && drift.isFinite() && drift <= stepLimitM) {
        bits = bits or SOURCE_BIT_STEPS
    }
    if (arPresent && arUpdating && arTracking &&
        arAccuracyM != null && arAccuracyM.isFinite() && arAccuracyM <= arLimitM && !arCompassRejected
    ) {
        bits = bits or SOURCE_BIT_AR
    }
    return bits
}

/** Operational WAAS svids in the FAA report through September 2026. */
internal val WAAS_SVIDS = intArrayOf(131, 133, 135)

/**
 * Fine location denied, GPS off, and no status callback yet are named.
 * A used WAAS svid is in the fix. Visible and unused, and not reported, are the other two states.
 */
internal fun waasStateOf(
    fineLocation: Boolean,
    gpsOn: Boolean,
    statusSeen: Boolean,
    sbasUsed: Map<Int, Boolean>,
): WaasState {
    if (!fineLocation) return WaasState.LOCATION_DENIED
    if (!gpsOn) return WaasState.GPS_OFF
    if (!statusSeen) return WaasState.NO_STATUS
    var visible = false
    for (svid in WAAS_SVIDS) {
        val used = sbasUsed[svid] ?: continue
        if (used) return WaasState.IN_FIX
        visible = true
    }
    return if (visible) WaasState.VISIBLE_UNUSED else WaasState.NOT_REPORTED
}

internal fun waasCaption(state: WaasState): String = when (state) {
    WaasState.IN_FIX -> S("WAAS")
    WaasState.VISIBLE_UNUSED -> S("WAAS visible, not used")
    WaasState.NOT_REPORTED -> S("WAAS not reported")
    WaasState.GPS_OFF -> S("GPS off")
    WaasState.LOCATION_DENIED -> S("Fine location denied")
    WaasState.NO_STATUS -> S("No satellite status yet")
}

/** A missing accuracy is a dash, not 0. */
internal fun metersLabel(meters: Double): String {
    if (!meters.isFinite()) return "—"
    return S("%1$.1f m", meters)
}

internal const val COLOR_WAAS_IN_FIX = 0xFF66BB6A.toInt() // green
internal const val COLOR_WAAS_VISIBLE_UNUSED = 0xFF42A5F5.toInt() // blue

internal fun waasBadge(state: WaasState): Pair<String, Int>? = when (state) {
    WaasState.IN_FIX -> "W" to COLOR_WAAS_IN_FIX
    WaasState.VISIBLE_UNUSED -> "W" to COLOR_WAAS_VISIBLE_UNUSED
    WaasState.NOT_REPORTED,
    WaasState.GPS_OFF,
    WaasState.LOCATION_DENIED,
    WaasState.NO_STATUS -> null
}

internal fun correctionBadge(
    mount: String?,
    host: String?,
    port: Int?,
    ageMs: Long?,
    intervalMs: Long?,
    hasSolve: Boolean = true,
): String? {
    if (mount.isNullOrBlank()) return null
    if (host.isNullOrBlank() || port == null) return null
    if (ageMs == null || intervalMs == null) return null
    if (ageMs !in 0..intervalMs) return null
    if (!hasSolve) return null
    return if (host.equals(RTK2GO.host, ignoreCase = true) && port == RTK2GO.port) "R" else "L"
}

internal fun sourceText(badge: String, meters: Double): String {
    val base = metersLabel(meters)
    return if (badge.isEmpty()) base else "$badge $base"
}

internal fun gpsSourceReason(
    waasState: WaasState,
    gpsPresent: Boolean,
    gpsUpdating: Boolean,
    gpsAccuracyM: Double?,
    gpsLimitM: Double,
): String {
    if (waasState == WaasState.LOCATION_DENIED) return S("Fine location denied")
    if (waasState == WaasState.GPS_OFF) return S("GPS off")
    if (waasState == WaasState.NO_STATUS) return S("No satellite status yet")
    if (!gpsPresent || !gpsUpdating || gpsAccuracyM == null || !gpsAccuracyM.isFinite()) return S("Not updating")
    if (gpsAccuracyM > gpsLimitM) return S("Over limit")
    return S("OK")
}

internal fun stepsSourceReason(
    stepsOn: Boolean,
    stepsPresent: Boolean,
    stepsUpdating: Boolean,
    stepDriftM: Double?,
    stepLimitM: Double,
): String {
    if (!stepsOn) return S("Steps off")
    if (!stepsPresent || !stepsUpdating) return S("Not updating")
    if (stepDriftM == null || !stepDriftM.isFinite()) return S("Not updating")
    if (stepDriftM > stepLimitM) return S("Over limit")
    return S("OK")
}

internal fun arSourceReason(
    arOn: Boolean,
    arPresent: Boolean,
    arUpdating: Boolean,
    arTracking: Boolean,
    arCompassRejected: Boolean,
    arFitUnstable: Boolean,
    arGrade: String?,
    arAccuracyM: Double?,
    arLimitM: Double,
): String {
    if (!arOn) return S("ARCore off")
    if (!arPresent || !arUpdating || !arTracking) return S("Not updating")
    if (arCompassRejected) return S("Compass rejected")
    if (arFitUnstable) return S("Fit unstable")
    if (arGrade == null || arGrade == GRADE_UNPLACED) return S("Unplaced")
    if (arAccuracyM != null && (!arAccuracyM.isFinite() || arAccuracyM > arLimitM)) return S("Over limit")
    return S("OK")
}

internal fun calcSourceState(
    running: Boolean,
    next: SourceState,
    previous: SourceState,
    calculating: Boolean,
): SourceState {
    if (!running) return SourceState.OFF
    if (calculating) return previous
    return next
}

internal fun calcSourceReason(
    running: Boolean,
    state: SourceState,
    errHorizontalM: Double?,
): String {
    if (!running) return S("Calculated position off")
    return when (state) {
        SourceState.OK -> if (errHorizontalM != null && errHorizontalM.isFinite()) {
            S("Calculated position OK (%1$.1f m)", errHorizontalM)
        } else {
            S("Calculated position OK")
        }
        SourceState.DEGRADED -> S("Calculated position paused while moving")
        SourceState.BAD -> S("Calculated position failed or ranges dropped")
        SourceState.OFF -> S("Calculated position waiting for enough ranges")
    }
}
