package com.davidlang.wifimapper

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

internal const val NTRIP_NEAR_M = 100_000.0

internal data class CasterEntry(
    val host: String,
    val port: Int,
    val auth: String,
    val signup: String? = null,
    val south: Double? = null,
    val west: Double? = null,
    val north: Double? = null,
    val east: Double? = null,
)

internal data class FoundMount(
    val host: String,
    val port: Int,
    val mount: String,
    val lat: Double,
    val lon: Double,
    val username: String,
    val password: String,
    val distanceM: Double,
)

internal data class SourcetableMount(val name: String, val lat: Double, val lon: Double)

/** Always tried, even when the caster file is missing or invalid. */
internal val RTK2GO = CasterEntry(host = "rtk2go.com", port = 2101, auth = "email")

/** Null when the document is not a JSON array. A bad entry is skipped. */
internal fun parseCasterFile(text: String): List<CasterEntry>? {
    val root = try {
        JSONArray(text)
    } catch (_: Throwable) {
        return null
    }
    val out = ArrayList<CasterEntry>()
    for (i in 0 until root.length()) {
        val row = root.optJSONObject(i) ?: continue
        val entry = casterEntry(row) ?: continue
        out += entry
    }
    return out
}

private fun casterEntry(row: JSONObject): CasterEntry? {
    val host = row.optString("host").trim()
    val port = row.optInt("port", -1)
    val auth = row.optString("auth").trim()
    if (host.isEmpty() || port !in 1..65535) return null
    if (auth != "open" && auth != "email" && auth != "account") return null
    val signup = row.optString("signup").trim().ifEmpty { null }
    return CasterEntry(
        host = host,
        port = port,
        auth = auth,
        signup = signup,
        south = row.optFinite("south"),
        west = row.optFinite("west"),
        north = row.optFinite("north"),
        east = row.optFinite("east"),
    )
}

private fun JSONObject.optFinite(name: String): Double? {
    if (!has(name)) return null
    val value = optDouble(name, Double.NaN)
    return value.takeIf { it.isFinite() }
}

internal fun casterContains(lat: Double, lon: Double, entry: CasterEntry): Boolean {
    val south = entry.south ?: return false
    val north = entry.north ?: return false
    val west = entry.west ?: return false
    val east = entry.east ?: return false
    if (!lat.isFinite() || !lon.isFinite()) return false
    return lat in south..north && lon in west..east
}

internal fun haversineM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val r = 6_371_000.0
    val p1 = Math.toRadians(lat1)
    val p2 = Math.toRadians(lat2)
    val dLat = Math.toRadians(lat2 - lat1)
    val dLon = Math.toRadians(lon2 - lon1)
    val a = sin(dLat / 2) * sin(dLat / 2) + cos(p1) * cos(p2) * sin(dLon / 2) * sin(dLon / 2)
    return 2 * r * atan2(sqrt(a), sqrt(1 - a))
}

/** STR rows with a latitude and longitude. Other lines are ignored. */
internal fun sourcetableMounts(body: String): List<SourcetableMount> {
    val out = ArrayList<SourcetableMount>()
    for (raw in body.split('\n')) {
        val line = raw.trim().trimEnd('\r')
        if (!line.startsWith("STR;")) continue
        val fields = line.split(';')
        if (fields.size < 11) continue
        val name = fields[1].trim()
        val lat = fields[9].trim().toDoubleOrNull()
        val lon = fields[10].trim().toDoubleOrNull()
        if (name.isEmpty() || lat == null || lon == null) continue
        if (!lat.isFinite() || !lon.isFinite()) continue
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) continue
        out += SourcetableMount(name, lat, lon)
    }
    return out
}

/** True when the stream has a base position and GPS MSM4 or MSM7. MSM5 is not enough. */
internal fun ntripStreamUsable(messages: List<ByteArray>): Boolean {
    var base = false
    var msm = false
    for (message in messages) {
        for (frame in splitRtcm(message)) {
            val number = rtcmMessageNumber(frame) ?: continue
            if (number == 1005 || number == 1006) base = true
            if (number == 1074 || number == 1077) msm = true
        }
    }
    return base && msm
}

/** RTCM message number from the first 12 bits of the payload. */
internal fun rtcmMessageNumber(frame: ByteArray): Int? {
    if (frame.size < 5 || frame[0] != 0xD3.toByte()) return null
    val b0 = frame[3].toInt() and 0xFF
    val b1 = frame[4].toInt() and 0xFF
    val number = (b0 shl 4) or (b1 shr 4)
    return number.takeIf { it in 0..4095 }
}

/** A sourcetable read. [reached] is false only when the connection produced no response. */
internal data class SourcetableFetch(val body: String?, val reached: Boolean)

/** A mount probe. [reached] is false only when the connection produced no response. */
internal data class MountProbe(val messages: List<ByteArray>, val reached: Boolean)

internal enum class MountSearchStatus { FOUND, NONE, UNREACHABLE }

internal data class MountSearchResult(val status: MountSearchStatus, val mount: FoundMount?)

/**
 * SAVE stores the mount. CLEAR stores a finished search that found nothing.
 * RETRY drops a base the fix has already left and does not store the search place, so the next fix searches again.
 */
internal enum class NtripSearchWrite { SAVE, CLEAR, RETRY }

internal fun ntripSearchWrite(status: MountSearchStatus): NtripSearchWrite = when (status) {
    MountSearchStatus.FOUND -> NtripSearchWrite.SAVE
    MountSearchStatus.NONE -> NtripSearchWrite.CLEAR
    MountSearchStatus.UNREACHABLE -> NtripSearchWrite.RETRY
}

/**
 * Nearest mount within 100 km, from RTK2go and every caster this phone can sign in to,
 * whose probe has a base position and GPS MSM4 or MSM7.
 * An account caster without a stored password is not probed.
 * A null table or an empty probe is a reached caster that had nothing usable.
 */
internal fun searchNearestMount(
    lat: Double,
    lon: Double,
    email: String,
    entries: List<CasterEntry>,
    accountLogin: (String) -> Pair<String, String>?,
    table: (String, Int, String, String) -> String?,
    probe: (String, Int, String, String, String) -> List<ByteArray>,
): FoundMount? {
    val result = searchMountResult(
        lat,
        lon,
        email,
        entries,
        accountLogin,
        table = { host, port, user, pass -> SourcetableFetch(table(host, port, user, pass), reached = true) },
        probe = { host, port, mount, user, pass ->
            MountProbe(probe(host, port, mount, user, pass), reached = true)
        },
    )
    return result.mount.takeIf { result.status == MountSearchStatus.FOUND }
}

/**
 * Same search as [searchNearestMount], plus an unreachable result.
 * A caster or mount that cannot be connected is skipped. Mounts already collected are still probed.
 * The nearest stream that answers and passes the message check is saved.
 * [MountSearchStatus.UNREACHABLE] means no usable mount answered and at least one connection did not.
 * A reached table or a reached stream that fails the message check is a completed look at that caster.
 */
internal fun searchMountResult(
    lat: Double,
    lon: Double,
    email: String,
    entries: List<CasterEntry>,
    accountLogin: (String) -> Pair<String, String>?,
    table: (String, Int, String, String) -> SourcetableFetch,
    probe: (String, Int, String, String, String) -> MountProbe,
): MountSearchResult {
    if (!lat.isFinite() || !lon.isFinite()) return MountSearchResult(MountSearchStatus.NONE, null)
    val casters = ArrayList<CasterEntry>()
    casters += RTK2GO
    for (entry in entries) {
        if (entry.host.equals(RTK2GO.host, ignoreCase = true) && entry.port == RTK2GO.port) continue
        casters += entry
    }
    val candidates = ArrayList<FoundMount>()
    var missed = false
    for (caster in casters) {
        val login = casterLogin(caster, email, accountLogin) ?: continue
        val fetched = table(caster.host, caster.port, login.first, login.second)
        if (!fetched.reached) {
            missed = true
            continue
        }
        val body = fetched.body ?: continue
        for (mount in sourcetableMounts(body)) {
            val distance = haversineM(lat, lon, mount.lat, mount.lon)
            if (distance > NTRIP_NEAR_M) continue
            candidates += FoundMount(
                host = caster.host,
                port = caster.port,
                mount = mount.name,
                lat = mount.lat,
                lon = mount.lon,
                username = login.first,
                password = login.second,
                distanceM = distance,
            )
        }
    }
    candidates.sortBy { it.distanceM }
    for (candidate in candidates) {
        val probed = probe(candidate.host, candidate.port, candidate.mount, candidate.username, candidate.password)
        if (!probed.reached) {
            missed = true
            continue
        }
        if (ntripStreamUsable(probed.messages)) return MountSearchResult(MountSearchStatus.FOUND, candidate)
    }
    if (missed) return MountSearchResult(MountSearchStatus.UNREACHABLE, null)
    return MountSearchResult(MountSearchStatus.NONE, null)
}

/**
 * The no-sentence probe, then one rounded-GGA retry when the first stream is not usable.
 * Neither connection answering is unreachable. A refusal or an empty set is a judged stream.
 */
internal fun mountProbeResult(first: NtripFetch, second: NtripFetch?): MountProbe {
    if (ntripStreamUsable(first.messages)) return MountProbe(first.messages, reached = true)
    if (second == null) return MountProbe(first.messages, reached = first.connected)
    if (ntripStreamUsable(second.messages)) return MountProbe(second.messages, reached = true)
    if (first.connected || second.connected) {
        val messages = if (first.connected) first.messages else second.messages
        return MountProbe(messages, reached = true)
    }
    return MountProbe(emptyList(), reached = false)
}

/** Account casters whose box contains the fix and that have no stored password yet. */
internal fun accountSignups(
    lat: Double,
    lon: Double,
    entries: List<CasterEntry>,
    hasPassword: (String) -> Boolean,
): List<CasterEntry> {
    val out = ArrayList<CasterEntry>()
    for (entry in entries) {
        if (entry.auth != "account") continue
        if (entry.signup.isNullOrBlank()) continue
        if (!casterContains(lat, lon, entry)) continue
        if (hasPassword(entry.host)) continue
        out += entry
    }
    return out
}

private val ntripSearchLock = Any()

/** Search again when the fix is more than 100 km from the saved base, or from a search that found nothing. */
internal fun shouldSearchNtrip(context: android.content.Context, lat: Double, lon: Double): Boolean {
    if (!lat.isFinite() || !lon.isFinite()) return false
    val cfg = WalkSettings.ntrip(context)
    val baseLat = WalkSettings.ntripMountLat(context)
    val baseLon = WalkSettings.ntripMountLon(context)
    if (cfg.mount.isNotBlank() && baseLat != null && baseLon != null) {
        return haversineM(lat, lon, baseLat, baseLon) > NTRIP_NEAR_M
    }
    val searchLat = WalkSettings.ntripSearchLat(context)
    val searchLon = WalkSettings.ntripSearchLon(context)
    if (cfg.mount.isBlank() && searchLat != null && searchLon != null) {
        return haversineM(lat, lon, searchLat, searchLon) > NTRIP_NEAR_M
    }
    return true
}

/**
 * Nearest usable mount, written into the existing NTRIP settings.
 * A search that reaches every signed-in caster and finds nothing clears the saved mount and leaves DGPS off.
 * A connection that fails does not hide a mount another caster already answered.
 * When nothing answered, the saved mount is dropped and the search place is left unset, so a base more than 100 km away is not kept and the next fix searches again.
 */
internal fun ensureNtripMount(context: android.content.Context, lat: Double, lon: Double): NtripConfig {
    synchronized(ntripSearchLock) {
        if (!shouldSearchNtrip(context, lat, lon)) return WalkSettings.ntrip(context)
        val entries = WalkSettings.loadCasterEntries(context)
        val email = WalkSettings.ntripEmail(context)
        val send = WalkSettings.sendApproximatePosition(context)
        val gga = if (send) ntripGga(Fix(lat = lat, lon = lon)) else null
        val result = searchMountResult(
            lat,
            lon,
            email,
            entries,
            accountLogin = { host -> WalkSettings.accountLogin(context, host) },
            table = { host, port, user, pass ->
                val text = fetchNtripSourcetable(host, port, user, pass, connectMs = 8_000, headerMs = 8_000)
                SourcetableFetch(text.body, reached = text.connected)
            },
            probe = { host, port, mount, user, pass ->
                val first = fetchNtripSet(host, port, mount, user, pass, null, connectMs = 4_000, headerMs = 3_000)
                val second = if (ntripStreamUsable(first.messages) || gga == null) {
                    null
                } else {
                    fetchNtripSet(host, port, mount, user, pass, gga, connectMs = 4_000, headerMs = 3_000)
                }
                mountProbeResult(first, second)
            },
        )
        when (ntripSearchWrite(result.status)) {
            NtripSearchWrite.SAVE -> WalkSettings.saveFoundMount(context, result.mount!!)
            NtripSearchWrite.CLEAR -> {
                WalkSettings.clearNtripMount(context)
                WalkSettings.setNtripSearchPlace(context, lat, lon)
            }
            NtripSearchWrite.RETRY -> WalkSettings.clearNtripMount(context)
        }
        return WalkSettings.ntrip(context)
    }
}

internal fun dgpsAccuracyText(): String = S(
    "WAAS is already inside the phone's GPS fix when the chip can see it, needs no login, and on a WAAS receiver in open sky is about 1–2 m; a phone outdoors is often about 3–5 m, and indoors often 10 m or worse or no fix. This app's NTRIP result is code differential, not the centimeter carrier fix a survey rover gets from the same stream. The solver reports at least 0.05 m, and at least 0.01 m for each second of correction age. At the 3-minute fetch that age term is about 1.8 m. Outdoors with a nearby base the real phone result is about 1–3 m. A fixed survey RTK fix on that stream is about 1–2 cm, and this phone does not compute it. Fewer than four corrected satellites writes no differential fix. A nearby base that passes the message check is that same class of fix. It is worse when the base is far, its published position is wrong, or it drops offline. Coverage is only where the live table has a usable base, and no agency checks that base.",
)

private fun casterLogin(
    caster: CasterEntry,
    email: String,
    accountLogin: (String) -> Pair<String, String>?,
): Pair<String, String>? = when (caster.auth) {
    "open" -> "" to ""
    "email" -> {
        val address = email.trim()
        if (address.isEmpty()) null else address to "none"
    }
    "account" -> accountLogin(caster.host)
    else -> null
}
