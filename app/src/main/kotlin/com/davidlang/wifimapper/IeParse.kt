package com.davidlang.wifimapper

import kotlin.math.abs

/** Element id 201, Reduced Neighbor Report. Body bytes only, no element header. */
const val IE_RNR = 201

/** Element id 71, Multiple BSSID. */
const val IE_MULTIPLE_BSSID = 71

const val IE_SSID = 0
const val IE_MULTIPLE_BSSID_INDEX = 85

/** Vendor Specific element. */
const val IE_VENDOR = 221

/** Cisco CCX vendor element. */
const val IE_CISCO = 133

data class VendorIe(val id: Int, val hex: String)

internal fun hexBytes(bytes: ByteArray): String {
    val out = StringBuilder(bytes.size * 2)
    for (b in bytes) {
        val v = b.toInt() and 0xff
        out.append(HEX_DIGITS[v ushr 4])
        out.append(HEX_DIGITS[v and 0x0f])
    }
    return out.toString()
}

private const val HEX_DIGITS = "0123456789abcdef"

data class RnrNeighbor(
    val bssid: String?,
    val shortSsid: Long?,
    val opClass: Int,
    val channel: Int,
    /** Null when the BSS Parameters octet is absent. Otherwise each bit is true or false. */
    val colocated: Boolean?,
    val sameSsid: Boolean?,
    /** Bit 0x10: member of an ESS with a co-located AP on 2.4 or 5 GHz. Not the ranged BSSID. */
    val essColocated: Boolean? = null,
) {
    companion object
}

data class MbssidProfile(
    val bssid: String,
    val ssid: String?,
)

data class ParsedIe(
    val rnr: List<RnrNeighbor>?,
    val mbssid: List<MbssidProfile>?,
    val vendor: List<VendorIe>? = null,
    val ies: List<VendorIe>? = null,
    val apName: String? = null,
    val apNameSource: String? = null,
    val beaconRadio: String? = null,
    val beaconLabel: String? = null,
    val beaconX: Double? = null,
    val beaconY: Double? = null,
    val beaconFloor: String? = null,
    val beaconVersion: String? = null,
    val beaconPosition: String? = null,
)

fun parseInformationElements(
    transmittedBssid: String,
    elements: List<Pair<Int, ByteArray>>,
    includeIes: Boolean = true,
): ParsedIe {
    var rnr: List<RnrNeighbor>? = null
    var mbssid: List<MbssidProfile>? = null
    var sawRnr = false
    var sawMbssid = false
    val neighbors = mutableListOf<RnrNeighbor>()
    val profiles = mutableListOf<MbssidProfile>()
    val vendor = mutableListOf<VendorIe>()
    val ies = mutableListOf<VendorIe>()
    var apName: String? = null
    var apNameSource: String? = null
    var custom: CustomBeacon? = null
    for ((id, body) in elements) {
        if (includeIes) ies += VendorIe(id, hexBytes(body))
        if (id == IE_RNR) {
            sawRnr = true
            neighbors += parseRnr(body)
        } else if (id == IE_MULTIPLE_BSSID) {
            sawMbssid = true
            profiles += parseMbssid(transmittedBssid, body)
        } else if (id == IE_VENDOR || id == IE_CISCO) {
            vendor += VendorIe(id, hexBytes(body))
        }
        if (custom == null) custom = customBeacon(id, body)
        if (apName == null) {
            val named = beaconApName(id, body)
            if (named != null) {
                apName = named.first
                apNameSource = named.second
            }
        }
    }
    if (custom?.name != null) {
        apName = custom.name
        apNameSource = "custom"
    }
    if (sawRnr && neighbors.isNotEmpty()) rnr = neighbors
    if (sawMbssid && profiles.isNotEmpty()) mbssid = profiles
    return ParsedIe(
        rnr,
        mbssid,
        vendor.takeIf { it.isNotEmpty() },
        ies.takeIf { includeIes && it.isNotEmpty() },
        apName,
        apNameSource,
        custom?.radio,
        custom?.label,
        custom?.x,
        custom?.y,
        custom?.floor,
        custom?.version,
        custom?.position,
    )
}

private data class CustomBeacon(
    val name: String?,
    val radio: String?,
    val label: String?,
    val position: String?,
    val version: String?,
    val x: Double?,
    val y: Double?,
    val floor: String?,
)

/** Vendor 221, OUI 57:4d:01, type 227. Five `|` fields. Not element id 227. */
private fun customBeacon(id: Int, body: ByteArray): CustomBeacon? {
    if (id != IE_VENDOR || body.size < 4) return null
    if ((body[0].toInt() and 0xff) != 0x57) return null
    if ((body[1].toInt() and 0xff) != 0x4d) return null
    if ((body[2].toInt() and 0xff) != 0x01) return null
    if ((body[3].toInt() and 0xff) != 227) return null
    val text = asciiField(body, 4, body.size - 4, true) ?: return null
    val fields = text.split('|')
    if (fields.size != 5) return null
    val name = fields[0].trim().takeIf { it.isNotEmpty() }
    val radio = fields[1].trim().takeIf { it.isNotEmpty() }
    val label = fields[2].trim().takeIf { it.isNotEmpty() }
    val position = fields[3].trim().takeIf { it.isNotEmpty() }
    val version = fields[4].trim().takeIf { it.isNotEmpty() }
    val parsed = position?.let { parseBeaconPosition(it) }
    return CustomBeacon(name, radio, label, position, version, parsed?.x, parsed?.y, parsed?.floor)
}

private data class ParsedBeaconPosition(val x: Double, val y: Double, val floor: String?)

private fun parseBeaconPosition(position: String): ParsedBeaconPosition? {
    val parts = position.split(',').map { it.trim() }
    if (parts.size < 2) return null
    val x = parts[0].toDoubleOrNull() ?: return null
    val y = parts[1].toDoubleOrNull() ?: return null
    if (!x.isFinite() || !y.isFinite()) return null
    val floor = if (parts.size >= 3) parts[2].takeIf { it.isNotEmpty() } else null
    return ParsedBeaconPosition(x, y, floor)
}

internal const val BEACON_REASON_EMPTY = "empty"
internal const val BEACON_REASON_ZERO = "zero"
internal const val BEACON_REASON_OUT_OF_BOUNDS = "out_of_bounds"
internal const val BEACON_REASON_UNKNOWN_FLOOR = "unknown_floor"

/**
 * Empty, zero, floor, and bounds, in that order, against the level the scan is stored on.
 * A level with no placed venue points does not get [BEACON_REASON_OUT_OF_BOUNDS].
 */
internal fun judgeBeaconPosition(
    obs: BssidObs,
    levelId: String?,
    levels: List<LevelEntry>,
    venue: VenueMap,
): BssidObs {
    if (!hasBeaconFields(obs)) return obs
    val position = obs.beaconPosition?.trim()?.takeIf { it.isNotEmpty() }
    val parsed = position?.let { parseBeaconPosition(it) }
    if (position == null || parsed == null) {
        return obs.copy(
            beaconX = null,
            beaconY = null,
            beaconFloor = null,
            beaconPosition = position,
            beaconPositionReason = BEACON_REASON_EMPTY,
        )
    }
    val judged = obs.copy(
        beaconX = parsed.x,
        beaconY = parsed.y,
        beaconFloor = parsed.floor,
        beaconPosition = position,
        beaconPositionReason = null,
    )
    if (abs(parsed.x) < 1e-9 && abs(parsed.y) < 1e-9) {
        return judged.copy(beaconPositionReason = BEACON_REASON_ZERO)
    }
    val floor = parsed.floor
    if (floor != null && !floorMatchesThisLevel(floor, levelId, levels)) {
        return judged.copy(beaconPositionReason = BEACON_REASON_UNKNOWN_FLOOR)
    }
    val box = placedVenueBox(venue)
    if (box != null && (parsed.x < box.minX || parsed.x > box.maxX || parsed.y < box.minY || parsed.y > box.maxY)) {
        return judged.copy(beaconPositionReason = BEACON_REASON_OUT_OF_BOUNDS)
    }
    return judged
}

private fun hasBeaconFields(obs: BssidObs): Boolean {
    return obs.apNameSource == "custom" ||
        obs.beaconRadio != null ||
        obs.beaconLabel != null ||
        obs.beaconVersion != null ||
        obs.beaconPosition != null ||
        obs.beaconFloor != null ||
        obs.beaconX != null ||
        obs.beaconY != null ||
        obs.beaconPositionReason != null
}

private fun floorMatchesThisLevel(token: String, levelId: String?, levels: List<LevelEntry>): Boolean {
    if (levelId == null) return false
    if (token == levelId) return true
    val label = levels.firstOrNull { it.id == levelId }?.label?.trim()?.takeIf { it.isNotEmpty() }
    return label != null && token == label
}

private data class VenueBox(val minX: Double, val maxX: Double, val minY: Double, val maxY: Double)

/** Radios that have x and y, plus GPS rows. Unplaced radios are not points. */
private fun placedVenueBox(venue: VenueMap): VenueBox? {
    var minX = Double.POSITIVE_INFINITY
    var maxX = Double.NEGATIVE_INFINITY
    var minY = Double.POSITIVE_INFINITY
    var maxY = Double.NEGATIVE_INFINITY
    var any = false
    fun take(x: Double, y: Double) {
        if (!x.isFinite() || !y.isFinite()) return
        any = true
        if (x < minX) minX = x
        if (x > maxX) maxX = x
        if (y < minY) minY = y
        if (y > maxY) maxY = y
    }
    for (radio in venue.radios) {
        if (radio.placed) take(radio.x, radio.y)
    }
    for (fix in venue.gps) take(fix.x, fix.y)
    if (!any) return null
    return VenueBox(minX, maxX, minY, maxY)
}

/** Cisco 133, then Aruba, Ruckus, MikroTik, Cisco v2, and OpenWrt WPS. A non-match returns null. */
internal fun beaconApName(id: Int, body: ByteArray): Pair<String, String>? {
    if (id == IE_CISCO) {
        val name = asciiField(body, 10, 16, body.size >= 26)
        return name?.let { it to "cisco" }
    }
    if (id != IE_VENDOR || body.size < 4) return null
    val oui = "%02x:%02x:%02x".format(body[0].toInt() and 0xff, body[1].toInt() and 0xff, body[2].toInt() and 0xff)
    if (oui == "00:0b:86" && body.size >= 6 && (body[4].toInt() and 0xff) == 3) {
        return asciiRest(body, 6)?.let { it to "aruba" }
    }
    if (oui == "00:13:92" && (body[3].toInt() and 0xff) == 3) {
        return asciiRest(body, 4)?.let { it to "ruckus" }
    }
    if (oui == "00:0c:42") {
        return mikrotikName(body)?.let { it to "mikrotik" }
    }
    if (oui == "00:40:96" && (body[3].toInt() and 0xff) == 0x2f) {
        return asciiRest(body, 4)?.let { it to "cisco" }
    }
    if (oui == "00:50:f2" && (body[3].toInt() and 0xff) == 4) {
        return openWrtName(body)?.let { it to "openwrt" }
    }
    return null
}

private fun mikrotikName(body: ByteArray): String? {
    var i = 6
    while (i + 2 <= body.size) {
        val type = body[i].toInt() and 0xff
        val len = body[i + 1].toInt() and 0xff
        val start = i + 2
        if (start + len > body.size) break
        if (type == 1 && len == 30) return asciiField(body, start + 10, 20, true)
        i = start + len
    }
    return null
}

private fun openWrtName(body: ByteArray): String? {
    var manufacturer = false
    var device: String? = null
    var i = 4
    while (i + 4 <= body.size) {
        val type = u16be(body, i)
        val len = u16be(body, i + 2)
        val start = i + 4
        if (start + len > body.size) break
        if (type == 0x1021) {
            val text = asciiField(body, start, len, true)
            if (text != null && text.contains("openwrt", ignoreCase = true)) manufacturer = true
        } else if (type == 0x1011) {
            device = asciiField(body, start, len, true)
        }
        i = start + len
    }
    if (!manufacturer) return null
    return device
}

private fun u16be(bytes: ByteArray, offset: Int): Int {
    return ((bytes[offset].toInt() and 0xff) shl 8) or (bytes[offset + 1].toInt() and 0xff)
}

private fun asciiRest(body: ByteArray, offset: Int): String? {
    if (offset >= body.size) return null
    return asciiField(body, offset, body.size - offset, true)
}

private fun asciiField(body: ByteArray, offset: Int, length: Int, enabled: Boolean): String? {
    if (!enabled || offset < 0 || length <= 0 || offset + length > body.size) return null
    val slice = body.copyOfRange(offset, offset + length)
    val end = slice.indexOf(0).let { if (it < 0) slice.size else it }
    val text = String(slice, 0, end, Charsets.US_ASCII).trim()
    if (text.isEmpty()) return null
    if (text.any { it.code < 32 || it.code > 126 }) return null
    return text
}

fun parseRnr(body: ByteArray): List<RnrNeighbor> {
    val out = mutableListOf<RnrNeighbor>()
    var i = 0
    while (i + 4 <= body.size) {
        val count = (body[i].toInt() ushr 4) and 0x0f
        val length = body[i + 1].toInt() and 0xff
        val opClass = body[i + 2].toInt() and 0xff
        val channel = body[i + 3].toInt() and 0xff
        val n = count + 1
        if (length == 0) break
        val setStart = i + 4
        val setBytes = n * length
        if (setStart + setBytes > body.size) break
        for (k in 0 until n) {
            val start = setStart + k * length
            out += decodeTbtt(body.copyOfRange(start, start + length), opClass, channel)
        }
        i = setStart + setBytes
    }
    return out
}

private fun decodeTbtt(field: ByteArray, opClass: Int, channel: Int): RnrNeighbor {
    var bssid: String? = null
    var shortSsid: Long? = null
    var params: Int? = null
    when (field.size) {
        5 -> shortSsid = u32le(field, 1)
        7 -> bssid = formatMac(field, 1)
        8, 9 -> {
            bssid = formatMac(field, 1)
            params = field[7].toInt() and 0xff
        }
        11 -> {
            bssid = formatMac(field, 1)
            shortSsid = u32le(field, 7)
        }
        12, 13 -> {
            bssid = formatMac(field, 1)
            shortSsid = u32le(field, 7)
            params = field[11].toInt() and 0xff
        }
        else -> {
            if (field.size >= 7) bssid = formatMac(field, 1)
        }
    }
    val colocated = params?.let { (it and 0x40) != 0 }
    val sameSsid = params?.let { (it and 0x02) != 0 }
    val essColocated = params?.let { (it and 0x10) != 0 }
    return RnrNeighbor(bssid, shortSsid, opClass, channel, colocated, sameSsid, essColocated)
}

/**
 * Replaces the lowest [maxIndicator] bits of [transmitted] with [index].
 * This is not an add of the index onto the MAC.
 */
fun deriveBssid(transmitted: String, maxIndicator: Int, index: Int): String {
    var value = 0L
    for (b in macBytes(transmitted)) {
        value = (value shl 8) or (b.toLong() and 0xff)
    }
    val mask = if (maxIndicator <= 0) 0L else (1L shl maxIndicator) - 1L
    value = (value and mask.inv()) or (index.toLong() and mask)
    val bytes = ByteArray(6)
    var rest = value
    for (i in 5 downTo 0) {
        bytes[i] = (rest and 0xff).toByte()
        rest = rest ushr 8
    }
    return formatMac(bytes, 0)
}

fun parseMbssid(transmittedBssid: String, body: ByteArray): List<MbssidProfile> {
    if (body.isEmpty()) return emptyList()
    val maxIndicator = body[0].toInt() and 0xff
    val out = mutableListOf<MbssidProfile>()
    var i = 1
    while (i + 2 <= body.size) {
        val subId = body[i].toInt() and 0xff
        val subLen = body[i + 1].toInt() and 0xff
        val start = i + 2
        if (start + subLen > body.size) break
        if (subId == 0 && subLen >= 2) {
            val profile = body.copyOfRange(start, start + subLen)
            decodeProfile(transmittedBssid, maxIndicator, profile)?.let { out += it }
        }
        i = start + subLen
    }
    return out
}

private fun decodeProfile(transmitted: String, maxIndicator: Int, profile: ByteArray): MbssidProfile? {
    var i = 2
    var index: Int? = null
    var ssid: String? = null
    while (i + 2 <= profile.size) {
        val id = profile[i].toInt() and 0xff
        val len = profile[i + 1].toInt() and 0xff
        val start = i + 2
        if (start + len > profile.size) break
        if (id == IE_MULTIPLE_BSSID_INDEX && len >= 1) {
            index = profile[start].toInt() and 0xff
        } else if (id == IE_SSID && len > 0) {
            ssid = String(profile, start, len, Charsets.UTF_8)
        }
        i = start + len
    }
    val bssidIndex = index ?: return null
    if (bssidIndex == 0) return null
    return MbssidProfile(deriveBssid(transmitted, maxIndicator, bssidIndex), ssid)
}

private fun u32le(bytes: ByteArray, offset: Int): Long {
    var v = 0L
    for (i in 0 until 4) {
        v = v or ((bytes[offset + i].toLong() and 0xff) shl (8 * i))
    }
    return v
}

internal fun macBytes(text: String): ByteArray {
    val parts = text.split(":")
    require(parts.size == 6) { text }
    return ByteArray(6) { parts[it].toInt(16).toByte() }
}

internal fun formatMac(bytes: ByteArray, offset: Int): String {
    return (0 until 6).joinToString(":") { i ->
        "%02x".format(bytes[offset + i].toInt() and 0xff)
    }
}
