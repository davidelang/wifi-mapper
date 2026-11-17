package com.davidlang.wifimapper

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.hypot
import kotlin.math.max

/**
 * Marked SSIDs and saved radio positions for one level.
 * The file is not a walk and not a floor plan.
 */
data class VenueRadio(
    val bssid: String,
    val members: List<String>,
    val ssids: List<String>,
    val x: Double,
    val y: Double,
    val radiusM: Double,
    val estimate: Boolean,
    val sourceRun: String,
    val placed: Boolean = true,
)

data class VenueGps(
    val timeMs: Long,
    val lat: Double,
    val lon: Double,
    val accuracyM: Double,
    val x: Double,
    val y: Double,
)

data class VenueBle(
    val address: String,
    val x: Double? = null,
    val y: Double? = null,
)

data class VenueMap(
    val ssids: List<String>,
    val radios: List<VenueRadio>,
    val gps: List<VenueGps>,
    val ble: List<VenueBle> = emptyList(),
) {
    fun hasPlaces(): Boolean = radios.any { it.placed } || gps.isNotEmpty()

    fun toJson(): JSONObject {
        val ssidJson = JSONArray()
        for (ssid in ssids) ssidJson.put(ssid)
        val radioJson = JSONArray()
        for (radio in radios) {
            val members = JSONArray()
            for (member in radio.members) members.put(member)
            val names = JSONArray()
            for (ssid in radio.ssids) names.put(ssid)
            val row = JSONObject()
                .put("bssid", radio.bssid)
                .put("members", members)
                .put("ssids", names)
            if (radio.placed) {
                row.put("x", radio.x)
                    .put("y", radio.y)
                    .put("radius_m", radio.radiusM)
                    .put("estimate", radio.estimate)
            }
            if (radio.sourceRun.isNotEmpty()) row.put("source_run", radio.sourceRun)
            radioJson.put(row)
        }
        val gpsJson = JSONArray()
        for (fix in gps) {
            gpsJson.put(
                JSONObject()
                    .put("time_ms", fix.timeMs)
                    .put("lat", fix.lat)
                    .put("lon", fix.lon)
                    .put("accuracy_m", fix.accuracyM)
                    .put("x", fix.x)
                    .put("y", fix.y),
            )
        }
        val root = JSONObject()
            .put("ssids", ssidJson)
            .put("radios", radioJson)
            .put("gps", gpsJson)
        if (ble.isNotEmpty()) {
            val bleJson = JSONArray()
            for (row in ble) {
                val item = JSONObject().put("address", row.address)
                if (row.x != null && row.y != null && row.x.isFinite() && row.y.isFinite()) {
                    item.put("x", row.x).put("y", row.y)
                }
                bleJson.put(item)
            }
            root.put("ble", bleJson)
        }
        return root
    }

    companion object {
        fun empty(): VenueMap = VenueMap(emptyList(), emptyList(), emptyList())

        fun parse(text: String): VenueMap {
            val root = JSONObject(text)
            val ssids = ArrayList<String>()
            val seenSsid = HashSet<String>()
            val ssidArr = root.optJSONArray("ssids")
            if (ssidArr != null) {
                for (i in 0 until ssidArr.length()) {
                    val name = ssidArr.optString(i, "").trim()
                    if (name.isEmpty() || !seenSsid.add(name)) continue
                    ssids += name
                }
            }
            val radios = ArrayList<VenueRadio>()
            val radioArr = root.optJSONArray("radios")
            if (radioArr != null) {
                for (i in 0 until radioArr.length()) {
                    val row = radioArr.optJSONObject(i) ?: continue
                    val radio = parseVenueRadio(row) ?: continue
                    radios += radio
                }
            }
            val fixes = ArrayList<VenueGps>()
            val seenTime = HashSet<Long>()
            val gpsArr = root.optJSONArray("gps")
            if (gpsArr != null) {
                for (i in 0 until gpsArr.length()) {
                    val row = gpsArr.optJSONObject(i) ?: continue
                    val time = row.optLongOrNull("time_ms") ?: continue
                    if (!seenTime.add(time)) continue
                    val lat = row.optDoubleOrNull("lat") ?: continue
                    val lon = row.optDoubleOrNull("lon") ?: continue
                    val accuracy = row.optDoubleOrNull("accuracy_m") ?: continue
                    val x = row.optDoubleOrNull("x") ?: continue
                    val y = row.optDoubleOrNull("y") ?: continue
                    if (!lat.isFinite() || !lon.isFinite() || !accuracy.isFinite() || accuracy < 0.0) continue
                    if (!x.isFinite() || !y.isFinite()) continue
                    fixes += VenueGps(time, lat, lon, accuracy, x, y)
                }
            }
            val ble = ArrayList<VenueBle>()
            val bleArr = root.optJSONArray("ble")
            if (bleArr != null) {
                for (i in 0 until bleArr.length()) {
                    val row = bleArr.optJSONObject(i) ?: continue
                    val address = row.optStringOrNull("address")?.trim()?.takeIf { it.isNotEmpty() } ?: continue
                    val x = row.optDoubleOrNull("x")
                    val y = row.optDoubleOrNull("y")
                    val positioned = x != null && y != null && x.isFinite() && y.isFinite()
                    ble += if (positioned) VenueBle(address, x, y) else VenueBle(address)
                }
            }
            return VenueMap(ssids, radios, fixes, ble)
        }
    }
}

private fun parseVenueRadio(row: JSONObject): VenueRadio? {
    val bssid = realMac(row.optStringOrNull("bssid")) ?: return null
    val members = ArrayList<String>()
    val seenMember = HashSet<String>()
    val memberArr = row.optJSONArray("members")
    if (memberArr != null) {
        for (m in 0 until memberArr.length()) {
            val mac = realMac(memberArr.optString(m, "")) ?: continue
            if (seenMember.add(mac)) members += mac
        }
    }
    if (bssid !in seenMember) members += bssid
    members.sort()
    val names = ArrayList<String>()
    val seenName = HashSet<String>()
    val nameArr = row.optJSONArray("ssids")
    if (nameArr != null) {
        for (s in 0 until nameArr.length()) {
            val name = nameArr.optString(s, "").trim()
            if (name.isEmpty() || !seenName.add(name)) continue
            names += name
        }
    }
    val hasX = row.has("x") && !row.isNull("x")
    val hasY = row.has("y") && !row.isNull("y")
    val hasRadius = row.has("radius_m") && !row.isNull("radius_m")
    val present = (if (hasX) 1 else 0) + (if (hasY) 1 else 0) + (if (hasRadius) 1 else 0)
    val source = row.optStringOrNull("source_run").orEmpty()
    if (present == 0) {
        return VenueRadio(bssid, members, names, 0.0, 0.0, 0.0, false, source, placed = false)
    }
    if (present != 3) return null
    val estimate = row.optBoolOrNull("estimate") ?: return null
    val x = row.optDoubleOrNull("x") ?: return null
    val y = row.optDoubleOrNull("y") ?: return null
    val radius = row.optDoubleOrNull("radius_m") ?: return null
    if (!x.isFinite() || !y.isFinite() || !radius.isFinite() || radius < 0.0) return null
    return VenueRadio(bssid, members, names, x, y, radius, estimate, source, placed = true)
}

private fun venueRadioMacs(radio: VenueRadio): Set<String> {
    val macs = HashSet<String>()
    realMac(radio.bssid)?.let { macs += it }
    for (member in radio.members) realMac(member)?.let { macs += it }
    return macs
}

/** Radios and SSIDs come from [built]. Bluetooth rows stay the ones already stored for the level. */
fun venueWithKeptBle(built: VenueMap, existing: VenueMap): VenueMap = built.copy(ble = existing.ble)

/**
 * Keeps an unpositioned radio when the new build did not write that BSSID with a position.
 * A positioned write of that BSSID drops the unpositioned row. [buildVenue] does not invent one.
 */
fun keepUnplacedRadios(built: VenueMap, existing: VenueMap): VenueMap {
    val taken = HashSet<String>()
    for (radio in built.radios) {
        if (radio.placed) taken += venueRadioMacs(radio)
    }
    val kept = existing.radios.filter { radio ->
        !radio.placed && venueRadioMacs(radio).none { it in taken }
    }
    if (kept.isEmpty()) return built
    return built.copy(radios = (built.radios + kept).sortedBy { it.bssid })
}

data class VenueBuilt(val map: VenueMap, val omitted: List<String>)

/** One stored venue file. The file name is [id], not the level id. */
data class VenueDoc(
    val id: String,
    val level: String,
    val name: String,
    val savedMs: Long,
    val source: String,
    val originId: String? = null,
    val map: VenueMap,
) {
    fun toJson(): JSONObject {
        val body = map.toJson()
        val root = JSONObject()
        root.put("id", id)
        root.put("level", level)
        root.put("name", name)
        root.put("saved_ms", savedMs)
        root.put("source", source)
        if (originId != null) root.put("origin_id", originId)
        val keys = body.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            root.put(key, body.get(key))
        }
        return root
    }

    companion object {
        fun parse(text: String): VenueDoc {
            val root = JSONObject(text)
            return VenueDoc(
                id = root.getString("id"),
                level = root.optStringOrNull("level").orEmpty(),
                name = root.optStringOrNull("name").orEmpty(),
                savedMs = root.optLongOrNull("saved_ms") ?: 0L,
                source = root.optStringOrNull("source").orEmpty(),
                originId = root.optStringOrNull("origin_id"),
                map = VenueMap.parse(text),
            )
        }
    }
}

/** The pick written on a run line or a level line. */
data class VenueStamp(
    val none: Boolean,
    val id: String? = null,
    val name: String? = null,
    val savedMs: Long? = null,
    val source: String? = null,
) {
    companion object {
        fun from(info: RunInfo): VenueStamp? {
            if (info.venueNone == true) return VenueStamp(true)
            if (info.venueId == null && info.venueName == null && info.venueSavedMs == null && info.venueSource == null) {
                return null
            }
            return VenueStamp(false, info.venueId, info.venueName, info.venueSavedMs, info.venueSource)
        }

        fun from(line: RecordedLine): VenueStamp? {
            if (line.type == "run") return line.runInfo?.let { from(it) }
            if (line.type != "level") return null
            if (line.venueNone == true) return VenueStamp(true)
            if (line.venueId == null && line.venueName == null && line.venueSavedMs == null && line.venueSource == null) {
                return null
            }
            return VenueStamp(false, line.venueId, line.venueName, line.venueSavedMs, line.venueSource)
        }
    }
}

/** A recording-screen row. [Ask] is the unset choice when a level has several files. */
sealed class VenueRow {
    data object Ask : VenueRow()
    data object None : VenueRow()
    data class File(val doc: VenueDoc) : VenueRow()
}

/** The file an opened walk starts on. [missing] means the recorded id is not on this phone. */
data class OpenedVenue(val doc: VenueDoc?, val missing: Boolean)

/** Ids and level ids use the same character rule as floor-plan file names. */
fun venueFileName(id: String): String {
    return id.replace(Regex("[^A-Za-z0-9._-]"), "_") + ".json"
}

fun sameVenueBody(a: VenueMap, b: VenueMap): Boolean {
    return a.ssids == b.ssids && a.radios == b.radios && a.gps == b.gps && a.ble == b.ble
}

fun latestVenueStamp(lines: List<RecordedLine>, levelId: String): VenueStamp? {
    for (index in lines.indices.reversed()) {
        val line = lines[index]
        if (line.level != levelId) continue
        val stamp = VenueStamp.from(line) ?: continue
        return stamp
    }
    return null
}

/** No venue keys: the only file, or none when the level has several. A missing id starts on none. */
fun openVenue(lines: List<RecordedLine>, levelId: String, files: List<VenueDoc>): OpenedVenue {
    val stamp = latestVenueStamp(lines, levelId)
    if (stamp == null) {
        return if (files.size == 1) OpenedVenue(files[0], false) else OpenedVenue(null, false)
    }
    if (stamp.none) return OpenedVenue(null, false)
    val doc = files.firstOrNull { it.id == stamp.id }
    return if (doc == null) OpenedVenue(null, true) else OpenedVenue(doc, false)
}

/** No files is None. One file is selected, and None stays available. Several files start unset. */
fun venueRowsFor(files: List<VenueDoc>): List<VenueRow> = when {
    files.isEmpty() -> listOf(VenueRow.None)
    files.size == 1 -> listOf(VenueRow.File(files[0]), VenueRow.None)
    else -> listOf(VenueRow.Ask) + files.map { VenueRow.File(it) } + listOf(VenueRow.None)
}

fun venueMapRows(files: List<VenueDoc>): List<VenueRow> {
    return files.map { VenueRow.File(it) } + VenueRow.None
}

fun venueRowBlocksStart(rows: List<VenueRow>, index: Int): Boolean {
    return rows.getOrNull(index) is VenueRow.Ask
}

object VenueFiles {
    internal var writeText: (File, String) -> Unit = { file, text ->
        file.parentFile?.mkdirs()
        file.writeText(text, Charsets.UTF_8)
    }

    /** `"adopted"`, `"absent"`, or `"failed"`. A failure leaves the old path in place. */
    fun adoptLegacy(dir: File, levelId: String, newId: String): String {
        val old = File(dir, venueFileName(levelId))
        if (!old.isFile) return "absent"
        val text = try {
            old.readText(Charsets.UTF_8)
        } catch (_: Exception) {
            return "failed"
        }
        val root = try {
            JSONObject(text)
        } catch (_: Exception) {
            return "failed"
        }
        if (root.has("id") && !root.isNull("id")) return "absent"
        val map = try {
            VenueMap.parse(text)
        } catch (_: Exception) {
            return "failed"
        }
        val saved = old.lastModified()
        val doc = VenueDoc(newId, levelId, levelId, saved, "saved", null, map)
        val dest = File(dir, venueFileName(newId))
        if (dest.absolutePath == old.absolutePath || dest.exists()) return "failed"
        try {
            writeText(dest, doc.toJson().toString())
        } catch (_: Exception) {
            if (dest.isFile) dest.delete()
            return "failed"
        }
        val back = try {
            VenueDoc.parse(dest.readText(Charsets.UTF_8))
        } catch (_: Exception) {
            dest.delete()
            return "failed"
        }
        if (!sameVenueBody(back.map, map) || back.level != levelId || back.name != levelId || back.source != "saved" || back.savedMs != saved) {
            dest.delete()
            return "failed"
        }
        if (!old.delete()) {
            dest.delete()
            return "failed"
        }
        return "adopted"
    }

    fun list(dir: File, levelId: String, newId: () -> String = { java.util.UUID.randomUUID().toString() }): List<VenueDoc> {
        adoptLegacy(dir, levelId, newId())
        val stored = readAll(dir).filter { it.level == levelId }
        val legacy = legacyDoc(dir, levelId)
        val rows = if (legacy == null) stored else stored + legacy
        return rows.sortedWith(compareBy<VenueDoc> { it.savedMs }.thenBy { it.id })
    }

    fun read(dir: File, id: String): VenueDoc? {
        if (id.startsWith(LEGACY_PREFIX)) {
            return legacyDoc(dir, id.removePrefix(LEGACY_PREFIX))
        }
        val file = File(dir, venueFileName(id))
        if (!file.isFile) {
            return readAll(dir).firstOrNull { it.id == id }
        }
        return try {
            val text = file.readText(Charsets.UTF_8)
            val root = JSONObject(text)
            if (!root.has("id") || root.isNull("id")) null else VenueDoc.parse(text)
        } catch (_: Exception) {
            null
        }
    }

    fun create(dir: File, levelId: String, name: String, source: String, savedMs: Long, id: String, map: VenueMap): VenueDoc {
        val doc = VenueDoc(id, levelId, name, savedMs, source, null, map)
        writeDoc(dir, doc)
        return doc
    }

    /** Updates one id. A legacy path is written as a new file and removed only after it parses back. */
    fun update(dir: File, doc: VenueDoc, map: VenueMap, savedMs: Long, newId: () -> String = { java.util.UUID.randomUUID().toString() }): VenueDoc {
        if (doc.id.startsWith(LEGACY_PREFIX)) {
            val levelId = doc.id.removePrefix(LEGACY_PREFIX)
            val created = VenueDoc(newId(), levelId, doc.name, savedMs, doc.source, null, map)
            val dest = File(dir, venueFileName(created.id))
            writeText(dest, created.toJson().toString())
            val back = VenueDoc.parse(dest.readText(Charsets.UTF_8))
            if (!sameVenueBody(back.map, map)) {
                dest.delete()
                throw java.io.IOException("venue")
            }
            File(dir, venueFileName(levelId)).delete()
            return created
        }
        val next = doc.copy(savedMs = savedMs, map = map)
        writeDoc(dir, next)
        return next
    }

    /**
     * Stores [text] as a new file. Bytes already in [dir] are not written.
     * A stored incoming id is kept as [VenueDoc.originId] on the new id.
     */
    fun importDoc(
        dir: File,
        text: String,
        displayName: String,
        screenLevel: String,
        nowMs: Long,
        newId: () -> String = { java.util.UUID.randomUUID().toString() },
    ): VenueDoc {
        val root = JSONObject(text)
        val map = VenueMap.parse(text)
        val incoming = root.optStringOrNull("id")?.takeIf { it.isNotEmpty() }
        val level = root.optStringOrNull("level")?.takeIf { it.isNotEmpty() } ?: screenLevel
        val name = if (root.has("name") && !root.isNull("name")) root.getString("name") else displayName
        val saved = root.optLongOrNull("saved_ms") ?: nowMs
        val source = if (root.has("source") && !root.isNull("source")) root.getString("source") else displayName
        var id = if (incoming != null && !idTaken(dir, incoming)) incoming else newId()
        var guard = 0
        while (idTaken(dir, id) && guard < 8) {
            id = newId()
            guard += 1
        }
        val origin = if (incoming != null && id != incoming) incoming else root.optStringOrNull("origin_id")
        val doc = VenueDoc(id, level, name, saved, source, origin, map)
        writeDoc(dir, doc)
        return doc
    }

    private fun writeDoc(dir: File, doc: VenueDoc) {
        writeText(File(dir, venueFileName(doc.id)), doc.toJson().toString())
    }

    private fun idTaken(dir: File, id: String): Boolean {
        if (readAll(dir).any { it.id == id }) return true
        return File(dir, venueFileName(id)).exists()
    }

    private fun readAll(dir: File): List<VenueDoc> {
        val files = dir.listFiles() ?: return emptyList()
        val out = ArrayList<VenueDoc>()
        for (file in files) {
            if (!file.isFile || !file.name.endsWith(".json")) continue
            val text = try {
                file.readText(Charsets.UTF_8)
            } catch (_: Exception) {
                continue
            }
            val root = try {
                JSONObject(text)
            } catch (_: Exception) {
                continue
            }
            if (!root.has("id") || root.isNull("id")) continue
            val doc = try {
                VenueDoc.parse(text)
            } catch (_: Exception) {
                continue
            }
            out += doc
        }
        return out
    }

    private fun legacyDoc(dir: File, levelId: String): VenueDoc? {
        val old = File(dir, venueFileName(levelId))
        if (!old.isFile) return null
        val text = try {
            old.readText(Charsets.UTF_8)
        } catch (_: Exception) {
            return null
        }
        val root = try {
            JSONObject(text)
        } catch (_: Exception) {
            return null
        }
        if (root.has("id") && !root.isNull("id")) return null
        val map = try {
            VenueMap.parse(text)
        } catch (_: Exception) {
            return null
        }
        return VenueDoc(LEGACY_PREFIX + levelId, levelId, levelId, old.lastModified(), "saved", null, map)
    }

    private const val LEGACY_PREFIX = "legacy:"
}

/**
 * Radios heard on a marked SSID in [picture]. Positions are the picture's drawn x/y.
 * Two surveyed pins farther apart than [PIN_AGREE_M] omit that radio.
 * Nothing is written into [lines].
 */
fun buildVenue(
    lines: List<RecordedLine>,
    levelId: String,
    query: MapQuery,
    markedSsids: List<String>,
    picture: LevelDrawing,
    gpsLimitM: Double,
    drawn: (RecordedLine) -> Pair<Double, Double>?,
): VenueBuilt {
    val marked = LinkedHashSet<String>()
    for (ssid in markedSsids) {
        val name = ssid.trim()
        if (name.isNotEmpty()) marked += name
    }
    val groups = radioIndex(lines)
    data class Heard(val macs: MutableSet<String>, val ssids: LinkedHashSet<String>, var bssid: String)
    val heard = LinkedHashMap<String, Heard>()
    for (line in lines) {
        if (line.type != "scan" || line.level != levelId) continue
        val utc = line.clocks.utcMs
        if (query.fromUtcMs != null && utc < query.fromUtcMs) continue
        if (query.toUtcMs != null && utc > query.toUtcMs) continue
        for (obs in line.bssids.orEmpty()) {
            if (!passes(obs, query)) continue
            val ssid = obs.ssid?.trim()?.takeIf { it.isNotEmpty() && it in marked } ?: continue
            val mac = realMac(obs.bssid) ?: continue
            val key = groups.keyOf(mac)
            val row = heard.getOrPut(key) {
                Heard(groups.macsOf(mac).toMutableSet(), LinkedHashSet(), groups.keyOf(mac))
            }
            row.macs += groups.macsOf(mac)
            row.ssids += ssid
            if (row.bssid !in row.macs) row.bssid = mac
        }
    }
    val radios = ArrayList<VenueRadio>()
    val omitted = ArrayList<String>()
    for ((key, row) in heard) {
        val names = marked.filter { it in row.ssids }
        val pins = picture.pins.filter { pin ->
            val mac = realMac(pin.bssid) ?: return@filter false
            mac in row.macs || groups.keyOf(mac) == key
        }
        if (pins.size >= 2 && pinsDisagree(pins)) {
            omitted += key
            continue
        }
        val pin = pins.lastOrNull()
        if (pin != null) {
            val mac = realMac(pin.bssid) ?: key
            radios += VenueRadio(
                bssid = mac,
                members = row.macs.sorted(),
                ssids = names,
                x = pin.x,
                y = pin.y,
                radiusM = PIN_AGREE_M,
                estimate = false,
                sourceRun = sourceRun(lines, levelId, row.macs, null),
            )
            continue
        }
        val estimate = picture.estimates.firstOrNull { est ->
            val mac = realMac(est.bssid) ?: return@firstOrNull false
            mac in row.macs || groups.keyOf(mac) == key
        } ?: continue
        val mac = realMac(estimate.bssid) ?: key
        radios += VenueRadio(
            bssid = mac,
            members = row.macs.sorted(),
            ssids = names,
            x = estimate.x,
            y = estimate.y,
            radiusM = estimate.radiusM,
            estimate = true,
            sourceRun = sourceRun(lines, levelId, row.macs, estimate),
        )
    }
    radios.sortBy { it.bssid }
    omitted.sort()
    return VenueBuilt(
        VenueMap(marked.toList(), radios, venueGps(lines, levelId, query, gpsLimitM, drawn)),
        omitted,
    )
}

/**
 * Maps the walk's raw pose onto the saved positions.
 * A saved estimate is not an anchor. A walk pin is used instead of a walk estimate.
 * Fewer than two pairs returns null. Nothing is written.
 */
fun venueFit(
    venue: VenueMap,
    lines: List<RecordedLine>,
    levelId: String,
    query: MapQuery,
    gpsLimitM: Double,
): Similarity? {
    val groups = radioIndex(lines)
    val pins = walkPins(lines, levelId, query)
    val estimates = radioEstimates(lines, levelId, query, pins, useStoredMap = false)
    val pairs = ArrayList<AnchorPair>()
    for (radio in venue.radios) {
        if (!radio.placed || radio.estimate) continue
        val members = HashSet<String>()
        realMac(radio.bssid)?.let { members += it }
        for (member in radio.members) realMac(member)?.let { members += it }
        val keys = members.map { groups.keyOf(it) }.toSet()
        fun matches(mac: String): Boolean = mac in members || groups.keyOf(mac) in keys
        var pinAt: Pair<Double, Double>? = null
        for (pin in pins) {
            val mac = realMac(pin.bssid) ?: continue
            if (!matches(mac)) continue
            pinAt = pin.x to pin.y
        }
        val point = if (pinAt != null) {
            pinAt
        } else {
            val estimate = estimates.firstOrNull { est ->
                val mac = realMac(est.bssid) ?: return@firstOrNull false
                matches(mac)
            } ?: continue
            estimate.x to estimate.y
        }
        val radius = if (pinAt != null) PIN_AGREE_M else {
            estimates.firstOrNull { est ->
                val mac = realMac(est.bssid) ?: return@firstOrNull false
                matches(mac)
            }?.radiusM ?: PIN_AGREE_M
        }
        val weightRadius = radius.coerceAtLeast(0.5)
        pairs += AnchorPair(radio.bssid, point.first, point.second, radio.x, radio.y, 1.0 / (weightRadius * weightRadius), "ap")
    }
    pairs += venueGpsPairs(venue, lines, levelId, query, gpsLimitM)
    val frames = placedFrames(lines, levelId)
    val lockScale = frames.isNotEmpty() && frames.none { it == PlaceFrame.STEPS }
    return fitSimilarity(pairs, lockScale)
}

/**
 * [similarity] null leaves the walk untouched, so saved x/y are not drawn and are not path points.
 * A saved pin is that radio's position: the walk estimate for it is dropped.
 * A saved estimate is drawn in the reference frame and does not move a walk pin.
 */
fun placeVenue(walk: LevelDrawing, venue: VenueMap, similarity: Similarity?): LevelDrawing {
    if (similarity == null) return walk
    val moved = walk.under(similarity)
    val covered = HashSet<String>()
    for (radio in venue.radios) {
        if (!radio.placed || radio.estimate) continue
        realMac(radio.bssid)?.let { covered += it }
        for (member in radio.members) realMac(member)?.let { covered += it }
    }
    val estimates = ArrayList<RadioEstimate>()
    for (estimate in moved.estimates) {
        val mac = realMac(estimate.bssid)
        if (mac != null && mac in covered) continue
        estimates += estimate
    }
    val pins = ArrayList(moved.pins)
    for (radio in venue.radios) {
        if (!radio.placed) continue
        if (radio.estimate) {
            estimates += RadioEstimate(
                bssid = radio.bssid,
                ssid = radio.ssids.firstOrNull(),
                x = radio.x,
                y = radio.y,
                radiusM = radio.radiusM,
                rssiOnly = radio.radiusM + 1e-9 >= RSSI_ONLY_MIN_RADIUS_M,
                frameKey = "",
                samples = emptyList(),
            )
        } else {
            pins += ApPin(radio.x, radio.y, radio.bssid, null, "")
        }
    }
    return moved.copy(pins = pins, estimates = estimates)
}

private fun pinsDisagree(pins: List<ApPin>): Boolean {
    for (i in pins.indices) {
        for (j in i + 1 until pins.size) {
            val apart = hypot(pins[i].x - pins[j].x, pins[i].y - pins[j].y)
            if (apart > PIN_AGREE_M) return true
        }
    }
    return false
}

private fun sourceRun(
    lines: List<RecordedLine>,
    levelId: String,
    macs: Set<String>,
    estimate: RadioEstimate?,
): String {
    if (estimate != null) {
        val sample = estimate.samples.maxByOrNull { it.rssi }
        if (sample != null) {
            val line = lines.firstOrNull { row ->
                row.seq == sample.seq && row.level == levelId &&
                    (sample.sourceRun.isEmpty() || sourceRunOf(row) == sample.sourceRun)
            }
            if (line != null && (sample.sourceRun.isEmpty() || sourceRunOf(line) == sample.sourceRun)) {
                return sourceRunOf(line)
            }
        }
    }
    val mark = lines.lastOrNull { line ->
        line.level == levelId && line.type == "mark" && realMac(line.markBssid) in macs
    }
    if (mark != null) return mark.sourceRun?.takeIf { it.isNotEmpty() } ?: mark.run
    val scan = lines.lastOrNull { line ->
        line.level == levelId && line.type == "scan" && line.bssids.orEmpty().any { realMac(it.bssid) in macs }
    }
    if (scan != null) return scan.sourceRun?.takeIf { it.isNotEmpty() } ?: scan.run
    return ""
}

private fun onLevelTime(line: RecordedLine, levelId: String, query: MapQuery): Boolean {
    if (line.level != levelId) return false
    val utc = line.clocks.utcMs
    if (query.fromUtcMs != null && utc < query.fromUtcMs) return false
    if (query.toUtcMs != null && utc > query.toUtcMs) return false
    return true
}

private fun venueGps(
    lines: List<RecordedLine>,
    levelId: String,
    query: MapQuery,
    gpsLimitM: Double,
    drawn: (RecordedLine) -> Pair<Double, Double>?,
): List<VenueGps> {
    if (gpsLimitM <= 0.0) return emptyList()
    val fixes = ArrayList<VenueGps>()
    val seen = HashSet<Long>()
    for (line in lines) {
        if (!onLevelTime(line, levelId, query)) continue
        if (line.type != "scan" && line.type != "position") continue
        val gps = freshSatellite(line, gpsLimitM) ?: continue
        val time = gps.timeMs ?: continue
        if (!seen.add(time)) continue
        val point = drawn(line) ?: continue
        val accuracy = gps.accuracyM ?: continue
        fixes += VenueGps(time, gps.lat, gps.lon, accuracy, point.first, point.second)
    }
    return fixes
}

/** Walk pins in the raw pose. A stored map point is not the moving side. */
private fun walkPins(lines: List<RecordedLine>, levelId: String, query: MapQuery): List<ApPin> {
    val pins = ArrayList<ApPin>()
    for (mark in lines) {
        if (mark.type != "mark" || !onLevelTime(mark, levelId, query)) continue
        val bssid = realMac(mark.markBssid) ?: continue
        val placed = placeSample(mark) ?: continue
        pins += ApPin(placed.x, placed.y, bssid, null, placed.key)
    }
    return pins
}

private fun venueGpsPairs(
    venue: VenueMap,
    lines: List<RecordedLine>,
    levelId: String,
    query: MapQuery,
    gpsLimitM: Double,
): List<AnchorPair> {
    if (gpsLimitM <= 0.0) return emptyList()
    val stored = venue.gps.filter { it.accuracyM.isFinite() && it.accuracyM >= 0.0 && it.accuracyM <= gpsLimitM }
    if (stored.isEmpty()) return emptyList()
    data class MoveFix(val x: Double, val y: Double, val lat: Double, val lon: Double, val accuracyM: Double)
    val moving = ArrayList<MoveFix>()
    val seen = HashSet<Long>()
    for (line in lines) {
        if (!onLevelTime(line, levelId, query)) continue
        if (line.type != "scan" && line.type != "position") continue
        val gps = freshSatellite(line, gpsLimitM) ?: continue
        val time = gps.timeMs
        if (time != null && !seen.add(time)) continue
        val placed = placeSample(line) ?: continue
        val accuracy = gps.accuracyM ?: continue
        moving += MoveFix(placed.x, placed.y, gps.lat, gps.lon, accuracy)
    }
    if (moving.isEmpty()) return emptyList()
    if (stored.size >= 2) {
        val origin = stored[0]
        val frame = ArrayList<AnchorPair>()
        for (fix in stored) {
            val (east, north) = localMeters(fix.lat, fix.lon, origin.lat, origin.lon)
            val acc = fix.accuracyM.coerceAtLeast(0.5)
            frame += AnchorPair("gps", fix.x, fix.y, east, north, 1.0 / (acc * acc), "gps")
        }
        val onto = fitSimilarity(frame, lockScale = false) ?: return emptyList()
        return moving.map { fix ->
            val (east, north) = localMeters(fix.lat, fix.lon, origin.lat, origin.lon)
            val (x, y) = onto.invertPoint(east, north)
            val acc = fix.accuracyM.coerceAtLeast(0.5)
            AnchorPair("GPS", fix.x, fix.y, x, y, 1.0 / (acc * acc), "gps")
        }
    }
    val anchor = stored[0]
    var best = moving[0]
    var bestD = Double.POSITIVE_INFINITY
    for (fix in moving) {
        val (east, north) = localMeters(fix.lat, fix.lon, anchor.lat, anchor.lon)
        val distance = hypot(east, north)
        if (distance < bestD) {
            bestD = distance
            best = fix
        }
    }
    val acc = max(best.accuracyM, anchor.accuracyM).coerceAtLeast(0.5)
    return listOf(AnchorPair("GPS", best.x, best.y, anchor.x, anchor.y, 1.0 / (acc * acc), "gps"))
}
