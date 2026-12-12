package com.davidlang.wifimapper

/** Stock scan. The phone's startScan, not a dwell sweep and not a listen-only scan. */
internal const val SCAN_HOW_PLATFORM = "platform_active"

/** Per-responder busy. API 37 names this; compile SDK 36 does not. */
internal const val RTT_BUSY_TRY_LATER = 12

internal const val UWB_MISS_LIMIT = 3
internal const val UWB_ADVERT_MS = 10_000L

/** Phone session with no distance. Not the platform 180s close. */
internal const val UWB_NO_RANGE_MS = 15_000L

/** A result timestamp is fresh only inside the window that starts just before startScan. */
internal fun freshScanTimestamp(timestampUs: Long, windowStartUs: Long, arrivalUs: Long): Boolean {
    if (timestampUs <= 0L && windowStartUs != 0L) return false
    return timestampUs in windowStartUs..arrivalUs
}

internal data class WholeRttDecision(val retry: Boolean, val status: String, val pauseAll: Boolean)

/**
 * Whole-request code. Busy (1) retries once. Not-available (2) pauses every RTT and does not retry.
 * Any other code is a final fail.
 */
internal fun wholeRttRequest(code: Int, tries: Int, open: Boolean): WholeRttDecision {
    val pause = code == 2
    val status = when (code) {
        1 -> "busy"
        2 -> "not_available"
        else -> "fail"
    }
    if (!open || code != 1 || tries >= 1) return WholeRttDecision(false, status, pause)
    return WholeRttDecision(true, "busy", false)
}

internal data class PeerRttDecision(val status: String, val retry: Boolean, val stop: Boolean)

/** Per-responder status. Fail and the app timeout do not retry. Status 12 retries once. Status 2 stops that BSSID. */
internal fun peerRttStatus(status: Int, tries: Int): PeerRttDecision {
    return when (status) {
        0 -> PeerRttDecision("success", false, false)
        1 -> PeerRttDecision("fail", false, false)
        2 -> PeerRttDecision("no_11mc", false, true)
        RTT_BUSY_TRY_LATER -> PeerRttDecision("busy", tries < 1, false)
        else -> PeerRttDecision("status_$status", false, false)
    }
}

/** A thrown startRanging, including SecurityException, is not retried. */
internal fun rttExceptionRetries(error: Throwable): Boolean = false

/** Reflective getRetryAfterDurationMillis. Long, Int, or java.time.Duration. */
internal fun retryAfterMillis(value: Any?): Long? {
    return when {
        value == null -> null
        value is Long -> value
        value is Int -> value.toLong()
        value.javaClass.name == "java.time.Duration" ->
            try {
                (value.javaClass.getMethod("toMillis").invoke(value) as? Number)?.toLong()
            } catch (_: Throwable) {
                null
            }
        else -> null
    }
}

internal data class RadioMember(
    val bssid: String,
    val freqMhz: Int,
    val profiles: List<String>,
    val responder: Boolean,
)

internal enum class RadioAction { RANGE, VIA, STOPPED, UNAVAILABLE }

internal data class RadioAssignment(
    val bssid: String,
    val action: RadioAction,
    val viaBssid: String? = null,
)

/**
 * One Multiple BSSID beacon on one frequency is one range.
 * The transmitted BSSID is preferred when it can answer and is not stopped.
 * MLD and RNR are not members of this grouping.
 */
internal fun planRadioRanges(
    members: List<RadioMember>,
    stopped: Set<String>,
    paused: Boolean,
): List<RadioAssignment> {
    val stoppedSet = stopped.map { it.lowercase() }.toSet()
    fun isStopped(bssid: String) = bssid.lowercase() in stoppedSet
    val claimed = BooleanArray(members.size)
    val groups = ArrayList<List<Int>>()
    for (i in members.indices) {
        if (members[i].profiles.isEmpty() || claimed[i]) continue
        val names = HashSet<String>()
        names += members[i].bssid.lowercase()
        for (profile in members[i].profiles) names += profile.lowercase()
        val group = ArrayList<Int>()
        for (j in members.indices) {
            if (claimed[j]) continue
            val other = members[j]
            if (other.freqMhz != members[i].freqMhz) continue
            if (other.bssid.lowercase() !in names) continue
            claimed[j] = true
            group += j
        }
        if (group.isNotEmpty()) groups += group
    }
    for (i in members.indices) {
        if (claimed[i]) continue
        if (members[i].responder) groups += listOf(i)
    }
    val out = ArrayList<RadioAssignment>()
    for (group in groups) {
        val rows = group.map { members[it] }
        if (paused) {
            for (row in rows) {
                if (!row.responder) continue
                if (isStopped(row.bssid)) out += RadioAssignment(row.bssid, RadioAction.STOPPED)
                else out += RadioAssignment(row.bssid, RadioAction.UNAVAILABLE)
            }
            continue
        }
        val transmitted = rows.firstOrNull { it.profiles.isNotEmpty() }
        val pick = when {
            transmitted != null && transmitted.responder && !isStopped(transmitted.bssid) -> transmitted
            else -> rows.firstOrNull { it.responder && !isStopped(it.bssid) }
        }
        if (pick == null) {
            for (row in rows) {
                if (row.responder && isStopped(row.bssid)) out += RadioAssignment(row.bssid, RadioAction.STOPPED)
            }
            continue
        }
        out += RadioAssignment(pick.bssid, RadioAction.RANGE)
        for (row in rows) {
            if (row.bssid.equals(pick.bssid, ignoreCase = true)) continue
            if (row.responder && isStopped(row.bssid)) out += RadioAssignment(row.bssid, RadioAction.STOPPED)
            else out += RadioAssignment(row.bssid, RadioAction.VIA, pick.bssid)
        }
    }
    return out
}

internal fun uwbMissesAfterRound(previous: Int, heard: Boolean): Int = if (heard) 0 else previous + 1

/** Disconnect, three missed rounds, or advert silence. This is not the RTT timeout. */
internal fun uwbDropped(disconnected: Boolean, misses: Int, lastAdvertMs: Long, nowMs: Long): Boolean {
    if (disconnected) return true
    if (misses >= UWB_MISS_LIMIT) return true
    return nowMs - lastAdvertMs >= UWB_ADVERT_MS
}

/** True once [limitMs] has passed since the last distance. */
internal fun uwbNoRange(lastDistanceMs: Long, nowMs: Long, limitMs: Long = UWB_NO_RANGE_MS): Boolean {
    return nowMs - lastDistanceMs >= limitMs
}

/**
 * A probing hello opens a controller session only while a walk is probing, and only when
 * this phone wins the tie-break. An answer-only advert is not a hello.
 */
internal fun uwbTakeController(probing: Boolean, undecided: Boolean, held: Boolean, rankLower: Boolean): Boolean =
    probing && undecided && !held && !rankLower

/**
 * An answer-only advert is not a hello. A probing phone becomes controller without the
 * tie-break, including when that peer's id would have won it.
 */
internal fun uwbTakeAnswer(probing: Boolean, undecided: Boolean, held: Boolean): Boolean =
    uwbTakeController(probing, undecided, held, rankLower = false)

/** A controller advert is answered when this phone has not already chosen a role. */
internal fun uwbTakeControlee(undecided: Boolean, held: Boolean): Boolean = undecided && !held

/** API 36.1 and newer. The constant is not named: compile SDK 36 has no SCAN_TYPE_PASSIVE. */
internal fun bleScanPassive(sdkInt: Int, sdkIntFull: Int): Boolean {
    return sdkInt >= 36 && sdkIntFull >= 3_600_001
}

internal fun gnssFullTracking(sdkInt: Int): Boolean = sdkInt >= 31
