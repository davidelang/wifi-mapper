package com.davidlang.wifimapper

import org.json.JSONObject
import kotlin.math.hypot

data class AtApCandidate(
    val bssid: String,
    val rssi: Int,
    val freqMhz: Int,
    val band: String,
    val ssid: String? = null,
    val apName: String? = null,
    val apNameSource: String? = null,
    val capabilities: String? = null,
    val distanceM: Double? = null,
) {
    fun toJson(): JSONObject {
        val o = JSONObject()
        o.put("bssid", bssid)
        o.put("rssi", rssi)
        o.put("freq_mhz", freqMhz)
        o.put("band", band)
        o.putValue("ssid", ssid)
        o.putValue("ap_name", apName)
        o.putValue("ap_name_source", apNameSource)
        o.putValue("capabilities", capabilities)
        o.putValue("distance_m", distanceM)
        return o
    }

    companion object {
        fun parse(o: JSONObject) = AtApCandidate(
            bssid = o.getString("bssid"),
            rssi = o.getInt("rssi"),
            freqMhz = o.getInt("freq_mhz"),
            band = o.getString("band"),
            ssid = o.optStringOrNull("ssid"),
            apName = o.optStringOrNull("ap_name"),
            apNameSource = o.optStringOrNull("ap_name_source"),
            capabilities = o.optStringOrNull("capabilities"),
            distanceM = o.optDoubleOrNull("distance_m"),
        )
    }
}

data class AtApScanPick(val seq: Int, val ageMs: Long)

data class AtApChoice(val index: Int, val markOverride: Boolean)

data class WifiMacRead(
    val iface: String? = null,
    val wifiMac: String? = null,
    val wifiMacSource: String? = null,
    val wifiMacFactory: String? = null,
    val wifiMacUnavailable: Boolean? = null,
    val netHostname: String? = null,
)

enum class AtApListen { SKIP, WAIT_EXISTING, JOIN, NOT_AVAILABLE }

/** 2.4 below 3000 MHz, 5 below 5925 MHz, 6 at and above that. */
fun atApBand(freqMhz: Int): String = when {
    freqMhz < 3000 -> "2.4"
    freqMhz < 5925 -> "5"
    else -> "6"
}

fun atApBandSet(text: String?): Set<String> {
    val raw = text?.split(',')?.map { it.trim() }?.filter { it == "2.4" || it == "5" || it == "6" }.orEmpty()
    return if (raw.isEmpty()) setOf("2.4", "5", "6") else raw.toSet()
}

/**
 * One candidate per remaining BSSID. In-range RTT first, shortest distance.
 * Then the strongest RSSI. Band is not a rank.
 */
fun rankAtAp(
    observations: List<BssidObs>,
    rangesM: Map<String, Double>,
    venueSsids: List<String>,
    ssidFilter: Boolean,
    bands: Set<String>,
    rttAtApM: Double,
): List<AtApCandidate> {
    val allowed = venueSsids.map { it.trim() }.filter { it.isNotEmpty() }
    val filtering = ssidFilter && allowed.isNotEmpty()
    val best = LinkedHashMap<String, BssidObs>()
    for (obs in observations.sortedByDescending { it.rssi }) {
        val key = realMac(obs.bssid) ?: continue
        if (atApBand(obs.freqMhz) !in bands) continue
        if (filtering && obs.ssid?.trim() !in allowed) continue
        if (key !in best) best[key] = obs
    }
    val ranked = best.values.map { obs ->
        val key = realMac(obs.bssid) ?: obs.bssid
        val distance = rangesM[key]
        AtApCandidate(
            bssid = key,
            rssi = obs.rssi,
            freqMhz = obs.freqMhz,
            band = atApBand(obs.freqMhz),
            ssid = obs.ssid?.trim()?.takeIf { it.isNotEmpty() },
            apName = obs.apName?.trim()?.takeIf { it.isNotEmpty() },
            apNameSource = obs.apNameSource?.trim()?.takeIf { it.isNotEmpty() },
            capabilities = obs.capabilities,
            distanceM = distance,
        )
    }
    return ranked.sortedWith(compareBy<AtApCandidate> { candidate ->
        val distance = candidate.distanceM
        if (distance != null && distance <= rttAtApM) 0 else 1
    }.thenBy { candidate ->
        val distance = candidate.distanceM
        if (distance != null && distance <= rttAtApM) distance else Double.MAX_VALUE
    }.thenByDescending { it.rssi })
}

/** `rtt` when the proposal won on an in-range distance, otherwise `rssi`. */
fun atApRankKey(proposal: AtApCandidate, rttAtApM: Double): String {
    val distance = proposal.distanceM
    return if (distance != null && distance <= rttAtApM) "rtt" else "rssi"
}

/**
 * A scan that completes during the wait wins, including a cached delivery.
 * A refusal is not that scan. The previous scan is used only inside the age limit.
 * Age of a scan that completes during the wait is 0.
 */
fun pickAtApScan(
    completedDuringWait: Boolean,
    completedSeq: Int?,
    previousSeq: Int?,
    previousAgeMs: Long?,
    pauseMs: Long,
    scanTimeoutMs: Long,
): AtApScanPick? {
    if (completedDuringWait && completedSeq != null) return AtApScanPick(completedSeq, 0L)
    if (previousSeq != null && previousAgeMs != null && previousAgeMs <= pauseMs + scanTimeoutMs) {
        return AtApScanPick(previousSeq, previousAgeMs.coerceAtLeast(0L))
    }
    return null
}

/** Confirm off writes the top candidate. Leaving writes nothing. A later pick sets override. */
fun atApChoice(confirmOn: Boolean, pickedIndex: Int, left: Boolean): AtApChoice? {
    if (left) return null
    if (!confirmOn) return AtApChoice(0, markOverride = false)
    val index = pickedIndex.coerceAtLeast(0)
    return AtApChoice(index, markOverride = index != 0)
}

/** A beacon name skips the join and the LLDP wait. */
fun atApListen(
    candidate: AtApCandidate,
    lldpListen: Boolean,
    associatedBssid: String?,
    listenerUp: Boolean,
    canJoinApi: Boolean,
): AtApListen {
    if (!candidate.apName.isNullOrBlank()) return AtApListen.SKIP
    if (!lldpListen) return AtApListen.SKIP
    if (!listenerUp) return AtApListen.NOT_AVAILABLE
    if (realMac(associatedBssid) != null && realMac(associatedBssid) == realMac(candidate.bssid)) {
        return AtApListen.WAIT_EXISTING
    }
    val ssid = candidate.ssid?.trim()?.takeIf { it.isNotEmpty() } ?: return AtApListen.NOT_AVAILABLE
    if (openJoinKind(candidate.capabilities) == null) return AtApListen.NOT_AVAILABLE
    if (ssid.isEmpty() || !canJoinApi) return AtApListen.NOT_AVAILABLE
    return AtApListen.JOIN
}

/** Null when this BSSID is not an open or OWE join, or when it already has a beacon name. */
fun atApJoinTarget(candidate: AtApCandidate, associatedBssid: String?): JoinTarget? {
    if (atApListen(candidate, true, associatedBssid, true, true) != AtApListen.JOIN) return null
    val ssid = candidate.ssid?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val bssid = realMac(candidate.bssid) ?: return null
    val owe = openJoinKind(candidate.capabilities) == OpenJoin.OWE
    return JoinTarget(ssid, bssid, owe)
}

fun atApIdentity(apName: String?, lldpFrame: Boolean, rdnsName: String? = null): String {
    if (!apName.isNullOrBlank()) return "beacon"
    if (lldpFrame) return "lldp"
    if (!rdnsName.isNullOrBlank()) return "rdns"
    return "none"
}

/** Reverse lookup only when beacon and LLDP produced no name. It does not join. */
fun apReverseApplies(apName: String?, lldpFrame: Boolean): Boolean {
    return apName.isNullOrBlank() && !lldpFrame
}

data class SeenAddress(val mac: String, val ipv4: String)

/**
 * IPv4 already in [table] on [iface] whose MAC is [bssid].
 * Another interface does not count. An incomplete entry does not count.
 * [ifaceAlreadySelected] accepts `ip neigh` lines that omit `dev` because the command named the interface.
 */
fun ipv4ForBssid(
    bssid: String,
    iface: String?,
    table: String?,
    ifaceAlreadySelected: Boolean = false,
): String? {
    if (iface.isNullOrBlank() || table == null) return null
    val want = realMac(bssid) ?: return null
    val hits = parseSeenIpv4(table, iface, ifaceAlreadySelected).filter { realMac(it.mac) == want }
    return hits.firstOrNull { !it.ipv4.startsWith("169.254.") }?.ipv4 ?: hits.firstOrNull()?.ipv4
}

internal fun parseSeenIpv4(table: String, iface: String, ifaceAlreadySelected: Boolean): List<SeenAddress> {
    val out = ArrayList<SeenAddress>()
    for (raw in table.lineSequence()) {
        val line = raw.trim()
        if (line.isEmpty() || line.startsWith("IP address")) continue
        val seen = parseProcArp(line, iface) ?: parseIpNeigh(line, iface, ifaceAlreadySelected) ?: continue
        out.add(seen)
    }
    return out
}

private fun parseProcArp(line: String, iface: String): SeenAddress? {
    val parts = line.split(Regex("\\s+"))
    if (parts.size < 6 || !parts[1].startsWith("0x")) return null
    if (parts.last() != iface || parts[2] == "0x0") return null
    return seenIpv4(parts[0], parts[3])
}

private fun parseIpNeigh(line: String, iface: String, ifaceAlreadySelected: Boolean): SeenAddress? {
    val parts = line.split(Regex("\\s+"))
    val dev = parts.indexOf("dev")
    if (dev >= 0) {
        if (dev + 1 >= parts.size || parts[dev + 1] != iface) return null
    } else if (!ifaceAlreadySelected) {
        return null
    }
    val ll = parts.indexOf("lladdr")
    if (ll < 0 || ll + 1 >= parts.size) return null
    return seenIpv4(parts[0], parts[ll + 1])
}

private fun seenIpv4(address: String, mac: String): SeenAddress? {
    val host = ipv4Literal(address) ?: return null
    val hw = realMac(mac) ?: return null
    if (hw == "00:00:00:00:00:00") return null
    return SeenAddress(hw, host)
}

private fun ipv4Literal(text: String): String? {
    val host = text.substringBefore('%')
    val parts = host.split('.')
    if (parts.size != 4 || parts.any { it.toIntOrNull() !in 0..255 }) return null
    return host
}

fun atApLldpOutcome(listen: AtApListen, lldpFrame: Boolean): String? = when (listen) {
    AtApListen.SKIP -> null
    AtApListen.NOT_AVAILABLE -> "not_available"
    AtApListen.WAIT_EXISTING, AtApListen.JOIN -> if (lldpFrame) "got" else "timed_out"
}

/**
 * BSSID compared with the candidate. A registered join supplies its own BSSID.
 * The association sample is not that network.
 */
fun lldpComparedBssid(
    joinRegistered: Boolean,
    joinBssid: String?,
    associationBssid: String?,
    lineBssid: String?,
): String? {
    if (joinRegistered) return realMac(joinBssid) ?: realMac(lineBssid)
    return associationBssid ?: lineBssid
}

/**
 * Null when no LLDP frame was received.
 * A port text with no MAC does not by itself set a mismatch.
 * Another BSSID of the same radio is still a mismatch.
 */
fun bssidMismatch(picked: String, associated: String?, portText: String?, lldpReceived: Boolean): Boolean? {
    if (!lldpReceived) return null
    val want = realMac(picked) ?: return true
    var mismatch = false
    val assoc = realMac(associated)
    if (assoc != null && assoc != want) mismatch = true
    for (mac in macsInText(portText)) {
        if (mac != want) mismatch = true
    }
    return mismatch
}

private val MAC_IN_TEXT = Regex("[0-9a-f]{2}(?::[0-9a-f]{2}){5}")

fun macsInText(text: String?): List<String> {
    if (text.isNullOrBlank()) return emptyList()
    return MAC_IN_TEXT.findAll(text.lowercase()).map { it.value }.distinct().toList()
}

/** True when the two snapshots are in one frame and farther than [limitM]. False when they are within it. */
fun atApMoved(start: LocationSnapshot?, end: LocationSnapshot?, limitM: Double): Boolean? {
    val a = start?.let { placeSample(snapshotLine(it)) } ?: return null
    val b = end?.let { placeSample(snapshotLine(it)) } ?: return null
    if (a.key != b.key) return null
    return hypot(a.x - b.x, a.y - b.y) > limitM
}

private fun snapshotLine(location: LocationSnapshot): RecordedLine {
    return RecordedLine(
        seq = 0,
        type = "position",
        device = "",
        run = "",
        level = "",
        clocks = Clocks(0L, 0L),
        location = location,
    )
}

fun foundDetail(candidate: AtApCandidate): String {
    val name = candidate.apName?.takeIf { it.isNotBlank() }
        ?: candidate.ssid?.takeIf { it.isNotBlank() }
        ?: candidate.bssid
    val distance = candidate.distanceM
    return if (distance != null) {
        S("%1\$s, %2\$s, %3\$d dBm, %4\$.1f m", name, candidate.band, candidate.rssi, distance)
    } else {
        S("%1\$s, %2\$s, %3\$d dBm", name, candidate.band, candidate.rssi)
    }
}

/**
 * [output] is `ip -o link`, then a sysfs address, then the kernel hostname.
 * A factory-only sysfs address is not copied into [WifiMacRead.wifiMac].
 */
fun classifyWifiMac(
    iface: String?,
    output: String?,
    suMissing: Boolean = false,
    readFailed: Boolean = false,
): WifiMacRead {
    if (suMissing || readFailed || output.isNullOrBlank()) {
        return WifiMacRead(wifiMacUnavailable = true)
    }
    val parts = output.split("WIFI_MAPPER_SPLIT")
    val link = parts.getOrElse(0) { "" }
    val sysfs = parts.getOrElse(1) { "" }.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }
    val hostRaw = parts.getOrElse(2) { "" }.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }
    val hostname = hostRaw?.takeIf { it.isNotEmpty() && !it.equals("(none)", ignoreCase = true) }
    val ether = Regex("link/ether\\s+([0-9a-f:]{17})").find(link.lowercase())?.groupValues?.get(1)
    val perm = Regex("permaddr\\s+([0-9a-f:]{17})").find(link.lowercase())?.groupValues?.get(1)
    val current = realMac(ether)
    val permMac = realMac(perm)
    val sysfsMac = realMac(sysfs)
    if (iface.isNullOrBlank()) return WifiMacRead(wifiMacUnavailable = true, netHostname = hostname)
    if (current != null) {
        val factory = when {
            permMac != null && permMac != current -> permMac
            sysfsMac != null && sysfsMac != current -> sysfsMac
            else -> null
        }
        return WifiMacRead(iface, current, "ip link", factory, null, hostname)
    }
    if (ether != null) {
        val factory = permMac ?: sysfsMac
        return WifiMacRead(iface = iface, wifiMacFactory = factory, wifiMacUnavailable = true, netHostname = hostname)
    }
    if (sysfsMac != null) {
        return WifiMacRead(iface = iface, wifiMacFactory = sysfsMac, netHostname = hostname)
    }
    return WifiMacRead(iface = iface, wifiMacUnavailable = true, netHostname = hostname)
}
