package com.davidlang.wifimapper

/** Pose handoff bits. Bit 0 is GPS, bit 1 is steps, bit 2 is ARCore. */
internal const val SOURCE_BIT_GPS = 1
internal const val SOURCE_BIT_STEPS = 2
internal const val SOURCE_BIT_AR = 4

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
 * ARCore is valid when it is present, updating, and tracking.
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
    if (arPresent && arUpdating && arTracking) bits = bits or SOURCE_BIT_AR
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
