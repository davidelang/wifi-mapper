package com.davidlang.wifimapper

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/** One stored sighting. Full precision. It is not a second mapped position. */
data class VenueObservation(
    val x: Double,
    val y: Double,
    val z: Double? = null,
    val sigmaH: Double,
    val sigmaV: Double? = null,
    val timeMs: Long = 0L,
    val source: String = "",
)

/**
 * One device position in the venue file.
 * [kind] is surveyed, measured, estimated, or planned. Planned is not an anchor.
 * [members] is the other firm BSSIDs of this radio, or empty.
 */
data class VenueEntry(
    val id: String,
    val mapId: String,
    val name: String = "",
    val x: Double,
    val y: Double,
    val z: Double? = null,
    val sigmaH: Double,
    val sigmaV: Double? = null,
    val kind: String,
    val source: String = "",
    val timeMs: Long = 0L,
    val method: String = "",
    val bssid: String = "",
    val members: List<String> = emptyList(),
    val ssids: List<String> = emptyList(),
    val ble: String = "",
    val uwb: String = "",
    val nfc: String = "",
    val qr: String = "",
    val lat: Double? = null,
    val lon: Double? = null,
    val accuracyM: Double? = null,
    val observations: List<VenueObservation> = emptyList(),
    val otherFloor: Boolean = false,
)

data class VenueFold(val entries: List<VenueEntry>, val duplicate: Boolean)

data class SlantRegion(
    val x: Double,
    val y: Double,
    val z: Double?,
    val sigmaH: Double,
    val sigmaV: Double,
)

fun venueDuplicateNotice(): String =
    S("This venue file has more than one entry of the same kind for one device.")

/**
 * Public or static Bluetooth address. A random private address does not match.
 * Top bits 11 are static. Any other universal address is public, including a first octet below 0x80.
 */
fun bleAddressStable(address: String): Boolean {
    val mac = realMac(address) ?: return false
    val first = mac.substring(0, 2).toIntOrNull(16) ?: return false
    if ((first and 0xC0) == 0xC0) return true
    return first and 0x02 == 0
}

fun venueMatchKey(entry: VenueEntry): String {
    val bssid = realMac(entry.bssid)
    if (bssid != null) {
        val others = entry.members.mapNotNull { realMac(it) }.filter { it != bssid }.sorted()
        return "radio:" + bssid + "|" + others.joinToString(",")
    }
    val ble = entry.ble.trim()
    if (ble.isNotEmpty() && bleAddressStable(ble)) return "ble:" + ble.lowercase()
    val uwb = entry.uwb.trim()
    if (uwb.isNotEmpty()) return "uwb:" + uwb
    val nfc = entry.nfc.trim()
    if (nfc.isNotEmpty()) return "nfc:" + (normalizeNfcUid(nfc) ?: nfc)
    val qr = entry.qr.trim()
    if (qr.isNotEmpty()) return "qr:" + qr
    return "id:" + entry.id
}

fun sameKindDuplicate(entries: List<VenueEntry>): Boolean {
    val seen = HashSet<String>()
    for (entry in entries) {
        val key = entry.kind + "\u0000" + venueMatchKey(entry)
        if (!seen.add(key)) return true
    }
    return false
}

private fun observationOf(entry: VenueEntry): VenueObservation = VenueObservation(
    x = entry.x,
    y = entry.y,
    z = entry.z,
    sigmaH = entry.sigmaH,
    sigmaV = entry.sigmaV,
    timeMs = entry.timeMs,
    source = entry.source,
)

private fun withObservation(entry: VenueEntry): VenueEntry {
    if (entry.observations.isNotEmpty()) return entry
    return entry.copy(observations = listOf(observationOf(entry)))
}

/**
 * A tighter horizontal sigma moves the mapped position only when it is at least [mergeM] away.
 * A looser estimate never moves it. Vertical sigma is not used.
 */
internal fun applySticky(entry: VenueEntry, incoming: VenueEntry, mergeM: Double): VenueEntry {
    val added = if (incoming.observations.isNotEmpty()) incoming.observations else listOf(observationOf(incoming))
    var x = entry.x
    var y = entry.y
    var z = entry.z
    var sigma = entry.sigmaH
    var sigmaV = entry.sigmaV
    for (row in added) {
        val tighter = row.sigmaH.isFinite() && row.sigmaH < sigma
        val far = hypot(row.x - x, row.y - y) >= mergeM
        if (tighter && far) {
            x = row.x
            y = row.y
            z = row.z
            sigma = row.sigmaH
            if (row.sigmaV != null) sigmaV = row.sigmaV
        }
    }
    return entry.copy(
        x = x,
        y = y,
        z = z,
        sigmaH = sigma,
        sigmaV = sigmaV,
        observations = entry.observations + added,
        source = incoming.source.ifEmpty { entry.source },
        timeMs = if (incoming.timeMs != 0L) incoming.timeMs else entry.timeMs,
        ssids = if (incoming.ssids.isNotEmpty()) incoming.ssids else entry.ssids,
        members = if (incoming.members.isNotEmpty()) incoming.members else entry.members,
        name = incoming.name.ifEmpty { entry.name },
    )
}

private fun firmMacs(entry: VenueEntry): Set<String> {
    val bssid = realMac(entry.bssid) ?: return emptySet()
    val out = HashSet<String>()
    out += bssid
    for (member in entry.members) realMac(member)?.let { out += it }
    return out
}

/**
 * The entry that already holds this radio takes the incoming firm members.
 * Stored radios that share no BSSID, each a subset of the incoming set, become that one entry.
 * Two entries that share a BSSID are left as they are.
 * After the update, [venueMatchKey] matches the incoming key.
 */
private fun alignFirmEntries(entries: List<VenueEntry>, incoming: VenueEntry): List<VenueEntry>? {
    val want = firmMacs(incoming)
    if (want.isEmpty()) return null
    val groups = LinkedHashMap<Set<String>, MutableList<Int>>()
    entries.forEachIndexed { index, entry ->
        val set = firmMacs(entry)
        if (set.isEmpty() || !want.containsAll(set)) return@forEachIndexed
        groups.getOrPut(set) { ArrayList() }.add(index)
    }
    if (groups.isEmpty()) return null
    val maxima = groups.keys.filter { set ->
        groups.keys.none { other -> other.size > set.size && other.containsAll(set) }
    }
    if (maxima.isEmpty()) return null
    if (maxima.size > 1) {
        if (!disjointFirmSets(maxima)) return null
        return collapseDisjointFirmEntries(entries, groups, maxima, incoming)
    }
    val indexes = groups.getValue(maxima[0]).toSet()
    val key = venueMatchKey(incoming)
    if (indexes.all { venueMatchKey(entries[it]) == key }) return null
    val bssid = realMac(incoming.bssid) ?: return null
    return entries.mapIndexed { index, entry ->
        if (index in indexes) entry.copy(bssid = bssid, members = incoming.members) else entry
    }
}

/** True when no two sets name the same BSSID. */
private fun disjointFirmSets(sets: List<Set<String>>): Boolean {
    for (i in sets.indices) {
        for (j in i + 1 until sets.size) {
            if (sets[i].any { it in sets[j] }) return false
        }
    }
    return true
}

/**
 * Separate stored radios that this firm set now joins.
 * One entry keeps the sightings. The other stored radios are removed.
 */
private fun collapseDisjointFirmEntries(
    entries: List<VenueEntry>,
    groups: Map<Set<String>, MutableList<Int>>,
    maxima: List<Set<String>>,
    incoming: VenueEntry,
): List<VenueEntry>? {
    val bssid = realMac(incoming.bssid) ?: return null
    val indexes = maxima.flatMap { groups.getValue(it) }
    if (indexes.isEmpty()) return null
    val keep = indexes.minWith(compareBy<Int> { entries[it].sigmaH }.thenBy { it })
    val kept = entries[keep]
    val observations = ArrayList<VenueObservation>()
    observations += kept.observations
    val ssids = ArrayList<String>()
    for (name in kept.ssids) if (name !in ssids) ssids += name
    for (index in indexes) {
        if (index == keep) continue
        val row = entries[index]
        observations += row.observations
        for (name in row.ssids) if (name !in ssids) ssids += name
    }
    val updated = kept.copy(
        bssid = bssid,
        members = incoming.members,
        observations = observations,
        ssids = ssids,
    )
    val drop = indexes.toSet()
    val out = ArrayList<VenueEntry>(entries.size - drop.size + 1)
    entries.forEachIndexed { index, entry ->
        when (index) {
            keep -> out += updated
            in drop -> Unit
            else -> out += entry
        }
    }
    return out
}

/** A real position replaces one planned record. A planned row does not sit beside that real position. */
fun foldVenueEntry(entries: List<VenueEntry>, incoming: VenueEntry, mergeM: Double): VenueFold {
    val key = venueMatchKey(incoming)
    val same = entries.filter { venueMatchKey(it) == key }
    if (same.isEmpty()) {
        val aligned = alignFirmEntries(entries, incoming)
        if (aligned != null) return foldVenueEntry(aligned, incoming, mergeM)
    }
    if (incoming.kind == "planned" && same.any { it.kind != "planned" }) {
        return VenueFold(entries, sameKindDuplicate(entries))
    }
    if (incoming.kind != "planned") {
        val planned = same.firstOrNull { it.kind == "planned" }
        if (planned != null) {
            val replaced = withObservation(incoming).copy(id = planned.id, name = incoming.name.ifEmpty { planned.name })
            val out = ArrayList<VenueEntry>(entries.size)
            var done = false
            for (row in entries) {
                if (!done && row.id == planned.id && row.kind == "planned" && venueMatchKey(row) == key) {
                    out += replaced
                    done = true
                } else {
                    out += row
                }
            }
            return VenueFold(out, sameKindDuplicate(out))
        }
    }
    val sameKind = same.filter { it.kind == incoming.kind }
    if (sameKind.isEmpty()) {
        val out = entries + withObservation(incoming)
        return VenueFold(out, sameKindDuplicate(out))
    }
    if (sameKind.size >= 2) {
        val tighter = sameKind.minBy { it.sigmaH }
        val updated = applySticky(tighter, incoming, mergeM)
        val out = entries.map { row ->
            if (row.id == tighter.id && row.kind == tighter.kind && venueMatchKey(row) == key) updated else row
        }
        return VenueFold(out, true)
    }
    val one = sameKind[0]
    val updated = applySticky(one, incoming, mergeM)
    val out = entries.map { row ->
        if (row.id == one.id && row.kind == one.kind && venueMatchKey(row) == key) updated else row
    }
    return VenueFold(out, sameKindDuplicate(out))
}

/** Keeps every stored entry, including this floor, and folds [built] on top. Does not average two mapped positions. */
fun mergeVenueFloors(existing: VenueMap, built: VenueMap, mapId: String, mergeM: Double): VenueMap {
    var entries = existing.entries.toList()
    var duplicate = false
    val incoming = built.entries.map { if (it.mapId.isEmpty()) it.copy(mapId = mapId) else it }
    for (row in incoming) {
        val next = foldVenueEntry(entries, row, mergeM)
        entries = next.entries
        if (next.duplicate) duplicate = true
    }
    if (sameKindDuplicate(entries)) duplicate = true
    return built.copy(entries = entries, duplicate = duplicate, ble = built.ble.ifEmpty { existing.ble })
}

/**
 * One mark per match key inside [mergeM]. A mapped pin stays; an estimated slant does not replace it.
 * Z is not a reason to keep a second mark. Another floor is kept and flagged.
 */
fun visibleEntries(entries: List<VenueEntry>, mergeM: Double, floorId: String?): List<VenueEntry> {
    val rows = entries.filter { it.kind != "planned" }
    val kept = ArrayList<VenueEntry>()
    fun take(row: VenueEntry) {
        val key = venueMatchKey(row)
        val near = kept.any { venueMatchKey(it) == key && hypot(it.x - row.x, it.y - row.y) < mergeM }
        if (near) return
        val other = floorId != null && row.mapId.isNotEmpty() && row.mapId != floorId
        kept += if (other) row.copy(otherFloor = true) else row.copy(otherFloor = false)
    }
    for (row in rows.filter { it.kind != "estimated" }.sortedBy { it.sigmaH }) take(row)
    for (row in rows.filter { it.kind == "estimated" }.sortedBy { it.sigmaH }) take(row)
    return kept
}

private fun kindRank(kind: String): Int = when (kind) {
    "surveyed" -> 2
    "measured" -> 1
    "estimated" -> 0
    else -> 0
}

private fun preferAnchor(row: VenueEntry, prev: VenueEntry): Boolean {
    val rRank = kindRank(row.kind)
    val pRank = kindRank(prev.kind)
    if (rRank != pRank) return rRank > pRank
    return row.sigmaH < prev.sigmaH
}

fun anchorPoints(entries: List<VenueEntry>, floorId: String?): List<VenueAnchor> {
    val best = LinkedHashMap<String, VenueEntry>()
    for (row in entries) {
        if (row.kind == "planned") continue
        if (row.method == "gps") continue
        val isAnchor = row.nfc.isNotEmpty() || row.qr.isNotEmpty() || (row.bssid.isEmpty() && row.ble.isEmpty() && row.uwb.isEmpty() && (row.id.isNotEmpty() || row.name.isNotEmpty()))
        if (!isAnchor) continue
        val key = venueMatchKey(row)
        val prev = best[key]
        if (prev == null || preferAnchor(row, prev)) best[key] = row
    }
    return best.values.map { row ->
        val other = floorId != null && row.mapId.isNotEmpty() && row.mapId != floorId
        VenueAnchor(
            id = row.id,
            name = row.name,
            nfc = row.nfc,
            qr = row.qr,
            x = row.x,
            y = row.y,
            radiusM = row.sigmaH,
            estimate = row.kind == "estimated",
            sourceRun = row.source,
            placed = true,
            otherFloor = other,
            kind = row.kind,
            mapId = row.mapId,
        )
    }.sortedWith(compareBy<VenueAnchor> { it.id }.thenBy { it.name })
}

/** The mapped pin for each radio. An estimated slant is not a hard anchor and does not replace the pin. */
fun anchorRadios(entries: List<VenueEntry>, floorId: String?): List<VenueRadio> {
    val best = LinkedHashMap<String, VenueEntry>()
    for (row in entries) {
        if (row.kind == "planned") continue
        val bssid = realMac(row.bssid) ?: continue
        val key = venueMatchKey(row)
        val norm = row.copy(bssid = bssid)
        val prev = best[key]
        if (prev == null || preferAnchor(norm, prev)) best[key] = norm
    }
    return best.values.map { row ->
        val other = floorId != null && row.mapId.isNotEmpty() && row.mapId != floorId
        VenueRadio(
            bssid = row.bssid,
            members = row.members.mapNotNull { realMac(it) }.filter { it != row.bssid },
            ssids = row.ssids,
            x = row.x,
            y = row.y,
            radiusM = row.sigmaH,
            estimate = row.kind == "estimated",
            sourceRun = row.source,
            placed = true,
            otherFloor = other,
            kind = row.kind,
        )
    }.sortedBy { it.bssid }
}

fun gpsEntriesOf(entries: List<VenueEntry>): List<VenueGps> {
    val out = ArrayList<VenueGps>()
    for (entry in entries) {
        if (entry.kind != "surveyed" || entry.method != "gps") continue
        val lat = entry.lat ?: continue
        val lon = entry.lon ?: continue
        val accuracy = entry.accuracyM ?: entry.sigmaH
        out += VenueGps(entry.timeMs, lat, lon, accuracy, entry.x, entry.y)
    }
    return out
}

fun VenueMap.projected(floorId: String?, mergeM: Double = WalkConstants.DISPLAY_MERGE_M): VenueMap {
    if (entries.isEmpty()) {
        val mappedAnchors = anchors.map { anc ->
            val other = floorId != null && anc.mapId.isNotEmpty() && anc.mapId != floorId
            anc.copy(otherFloor = other)
        }
        return copy(anchors = mappedAnchors)
    }
    return copy(
        radios = anchorRadios(entries, floorId),
        anchors = anchorPoints(entries, floorId),
        gps = gpsEntriesOf(entries),
        entries = visibleEntries(entries, mergeM, floorId),
    )
}

/**
 * Centre plus horizontal and vertical error from a slant range.
 * Unknown z uses [unknownZM]. A short horizontal offset uses the at-AP minimum.
 */
fun slantRegion(
    phoneX: Double,
    phoneY: Double,
    phoneZ: Double?,
    slantM: Double,
    slantSigma: Double,
    headingRad: Double?,
    minOffsetM: Double,
    minOffsetSigma: Double,
    unknownZM: Double,
): SlantRegion {
    val dz = phoneZ ?: 0.0
    val horizSq = slantM * slantM - dz * dz
    var horiz = if (horizSq > 0.0) sqrt(horizSq) else 0.0
    var sigmaH = if (slantSigma.isFinite() && slantSigma > 0.0) slantSigma else horiz
    if (horiz < minOffsetM) {
        horiz = minOffsetM
        sigmaH = minOffsetSigma
    }
    val sigmaV = if (phoneZ != null) sigmaH else unknownZM
    if (headingRad != null && headingRad.isFinite()) {
        return SlantRegion(
            phoneX + sin(headingRad) * horiz,
            phoneY + cos(headingRad) * horiz,
            phoneZ,
            sigmaH,
            sigmaV,
        )
    }
    val regionSigma = if (horiz <= minOffsetM) minOffsetSigma else horiz
    return SlantRegion(phoneX, phoneY, phoneZ, regionSigma, sigmaV)
}

fun entryToJson(entry: VenueEntry): JSONObject {
    val o = JSONObject()
    o.put("id", entry.id)
    o.put("map_id", entry.mapId)
    if (entry.name.isNotEmpty()) o.put("name", entry.name)
    o.put("x", entry.x)
    o.put("y", entry.y)
    if (entry.z != null) o.put("z", entry.z)
    o.put("sigma_h", entry.sigmaH)
    if (entry.sigmaV != null) o.put("sigma_v", entry.sigmaV)
    o.put("kind", entry.kind)
    if (entry.source.isNotEmpty()) o.put("source", entry.source)
    if (entry.timeMs != 0L) o.put("time_ms", entry.timeMs)
    if (entry.method.isNotEmpty()) o.put("method", entry.method)
    if (entry.bssid.isNotEmpty()) o.put("bssid", entry.bssid)
    if (entry.members.isNotEmpty()) {
        val members = JSONArray()
        for (member in entry.members) members.put(member)
        o.put("members", members)
    }
    if (entry.ssids.isNotEmpty()) {
        val names = JSONArray()
        for (ssid in entry.ssids) names.put(ssid)
        o.put("ssids", names)
    }
    if (entry.ble.isNotEmpty()) o.put("ble", entry.ble)
    if (entry.uwb.isNotEmpty()) o.put("uwb", entry.uwb)
    if (entry.nfc.isNotEmpty()) o.put("nfc", entry.nfc)
    if (entry.qr.isNotEmpty()) o.put("qr", entry.qr)
    if (entry.lat != null) o.put("lat", entry.lat)
    if (entry.lon != null) o.put("lon", entry.lon)
    if (entry.accuracyM != null) o.put("accuracy_m", entry.accuracyM)
    val obs = JSONArray()
    for (row in entry.observations) {
        val item = JSONObject().put("x", row.x).put("y", row.y).put("sigma_h", row.sigmaH)
        if (row.z != null) item.put("z", row.z)
        if (row.sigmaV != null) item.put("sigma_v", row.sigmaV)
        if (row.timeMs != 0L) item.put("time_ms", row.timeMs)
        if (row.source.isNotEmpty()) item.put("source", row.source)
        obs.put(item)
    }
    o.put("observations", obs)
    return o
}

fun parseVenueEntry(row: JSONObject): VenueEntry? {
    val id = row.optStringOrNull("id")?.takeIf { it.isNotEmpty() } ?: return null
    val kind = row.optStringOrNull("kind")?.takeIf { it.isNotEmpty() } ?: return null
    val x = row.optDoubleOrNull("x") ?: return null
    val y = row.optDoubleOrNull("y") ?: return null
    val sigmaH = row.optDoubleOrNull("sigma_h") ?: return null
    if (!x.isFinite() || !y.isFinite() || !sigmaH.isFinite() || sigmaH < 0.0) return null
    val members = ArrayList<String>()
    val memberArr = row.optJSONArray("members")
    if (memberArr != null) {
        for (i in 0 until memberArr.length()) {
            val mac = realMac(memberArr.optString(i, "")) ?: continue
            if (mac !in members) members += mac
        }
    }
    val names = ArrayList<String>()
    val nameArr = row.optJSONArray("ssids")
    if (nameArr != null) {
        for (i in 0 until nameArr.length()) {
            val name = nameArr.optString(i, "").trim()
            if (name.isNotEmpty() && name !in names) names += name
        }
    }
    val observations = ArrayList<VenueObservation>()
    val obsArr = row.optJSONArray("observations")
    if (obsArr != null) {
        for (i in 0 until obsArr.length()) {
            val item = obsArr.optJSONObject(i) ?: continue
            val ox = item.optDoubleOrNull("x") ?: continue
            val oy = item.optDoubleOrNull("y") ?: continue
            val os = item.optDoubleOrNull("sigma_h") ?: continue
            if (!ox.isFinite() || !oy.isFinite() || !os.isFinite()) continue
            observations += VenueObservation(
                x = ox,
                y = oy,
                z = item.optDoubleOrNull("z"),
                sigmaH = os,
                sigmaV = item.optDoubleOrNull("sigma_v"),
                timeMs = item.optLongOrNull("time_ms") ?: 0L,
                source = item.optStringOrNull("source").orEmpty(),
            )
        }
    }
    val bssid = realMac(row.optStringOrNull("bssid")).orEmpty()
    return VenueEntry(
        id = id,
        mapId = row.optStringOrNull("map_id").orEmpty(),
        name = row.optStringOrNull("name").orEmpty(),
        x = x,
        y = y,
        z = row.optDoubleOrNull("z"),
        sigmaH = sigmaH,
        sigmaV = row.optDoubleOrNull("sigma_v"),
        kind = kind,
        source = row.optStringOrNull("source").orEmpty(),
        timeMs = row.optLongOrNull("time_ms") ?: 0L,
        method = row.optStringOrNull("method").orEmpty(),
        bssid = bssid,
        members = members.filter { it != bssid },
        ssids = names,
        ble = row.optStringOrNull("ble").orEmpty(),
        uwb = row.optStringOrNull("uwb").orEmpty(),
        nfc = row.optStringOrNull("nfc").orEmpty(),
        qr = row.optStringOrNull("qr").orEmpty(),
        lat = row.optDoubleOrNull("lat"),
        lon = row.optDoubleOrNull("lon"),
        accuracyM = row.optDoubleOrNull("accuracy_m"),
        observations = observations,
    )
}

fun parseEntryList(root: JSONObject): List<VenueEntry>? {
    if (!root.has("entries") || root.isNull("entries")) return null
    val arr = root.optJSONArray("entries") ?: return emptyList()
    val out = ArrayList<VenueEntry>()
    for (i in 0 until arr.length()) {
        val row = arr.optJSONObject(i) ?: continue
        val entry = parseVenueEntry(row) ?: continue
        out += entry
    }
    return out
}
