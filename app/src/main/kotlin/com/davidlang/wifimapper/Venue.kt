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
    val otherFloor: Boolean = false,
    val kind: String = "",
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
    val entries: List<VenueEntry> = emptyList(),
    val duplicate: Boolean = false,
) {
    fun hasPlaces(): Boolean = radios.any { it.placed } || gps.isNotEmpty() || entries.isNotEmpty()

    fun toJson(): JSONObject {
        val ssidJson = JSONArray()
        for (ssid in ssids) ssidJson.put(ssid)
        if (entries.isNotEmpty()) {
            val entryJson = JSONArray()
            for (entry in entries) entryJson.put(entryToJson(entry))
            val root = JSONObject().put("ssids", ssidJson).put("entries", entryJson)
            val unplaced = radios.filter { !it.placed }
            if (unplaced.isNotEmpty()) root.put("radios", radiosJson(unplaced))
            putBle(root, ble)
            return root
        }
        val radioJson = radiosJson(radios)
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
        putBle(root, ble)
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
            val entries = parseEntryList(root)
            if (entries != null) {
                val anchors = anchorRadios(entries, null)
                val placed = HashSet<String>()
                for (radio in anchors) placed += venueRadioMacs(radio)
                val unplaced = radios.filter { radio -> !radio.placed && venueRadioMacs(radio).none { it in placed } }
                return VenueMap(
                    ssids,
                    (anchors + unplaced).sortedBy { it.bssid },
                    gpsEntriesOf(entries),
                    ble,
                    entries,
                    sameKindDuplicate(entries),
                )
            }
            return VenueMap(ssids, radios, fixes, ble)
        }
    }
}

private fun radiosJson(radios: List<VenueRadio>): JSONArray {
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
    return radioJson
}

private fun putBle(root: JSONObject, ble: List<VenueBle>) {
    if (ble.isEmpty()) return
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
    return a.ssids == b.ssids && a.radios == b.radios && a.gps == b.gps && a.ble == b.ble && a.entries == b.entries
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

    /** Every venue file. [levelId] is not a file key: floors live in the entries. */
    fun list(dir: File, levelId: String, newId: () -> String = { java.util.UUID.randomUUID().toString() }): List<VenueDoc> {
        if (levelId.isEmpty() && false) newId()
        return readAll(dir).sortedWith(compareBy<VenueDoc> { it.savedMs }.thenBy { it.id })
    }

    fun read(dir: File, id: String): VenueDoc? {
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

    /** Updates one id. */
    fun update(dir: File, doc: VenueDoc, map: VenueMap, savedMs: Long, newId: () -> String = { java.util.UUID.randomUUID().toString() }): VenueDoc {
        if (false) newId()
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
    atApOffsetM: Double = WalkConstants.AT_AP_OFFSET_M,
    atApOffsetSigmaM: Double = WalkConstants.AT_AP_OFFSET_SIGMA_M,
    unknownZM: Double = WalkConstants.UNKNOWN_Z_M,
): VenueBuilt {
    val marked = LinkedHashSet<String>()
    for (ssid in markedSsids) {
        val name = ssid.trim()
        if (name.isNotEmpty()) marked += name
    }
    val parent = HashMap<String, String>()
    fun find(mac: String): String {
        var at = mac
        while (parent[at] != at) {
            val next = parent.getValue(at)
            parent[at] = parent.getValue(next)
            at = next
        }
        return at
    }
    fun union(a: String, b: String) {
        val ra = find(a)
        val rb = find(b)
        if (ra != rb) parent[rb] = ra
    }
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
            parent.putIfAbsent(mac, mac)
            val group = ArrayList<String>()
            group += mac
            for (profile in obs.mbssid.orEmpty()) {
                val other = realMac(profile.bssid) ?: continue
                if (other == mac) continue
                parent.putIfAbsent(other, other)
                union(mac, other)
                group += other
            }
            val key = find(mac)
            val row = heard.getOrPut(key) { Heard(LinkedHashSet(), LinkedHashSet(), mac) }
            row.macs += mac
            for (other in group) row.macs += other
            row.ssids += ssid
        }
    }
    val radios = ArrayList<VenueRadio>()
    val entries = ArrayList<VenueEntry>()
    val omitted = ArrayList<String>()
    for ((key, row) in heard) {
        val names = marked.filter { it in row.ssids }
        val pins = picture.pins.filter { pin ->
            val mac = realMac(pin.bssid) ?: return@filter false
            mac in row.macs
        }
        if (pins.size >= 2 && pinsDisagree(pins)) {
            omitted += key
            continue
        }
        val pin = pins.lastOrNull()
        val radio = if (pin != null) {
            val mac = realMac(pin.bssid) ?: key
            VenueRadio(
                bssid = mac,
                members = row.macs.filter { it != mac }.sorted(),
                ssids = names,
                x = pin.x,
                y = pin.y,
                radiusM = PIN_AGREE_M,
                estimate = false,
                sourceRun = sourceRun(lines, levelId, row.macs, null),
                kind = "measured",
            )
        } else {
            val estimate = picture.estimates.firstOrNull { est ->
                val mac = realMac(est.bssid) ?: return@firstOrNull false
                mac in row.macs
            } ?: continue
            val mac = realMac(estimate.bssid) ?: key
            VenueRadio(
                bssid = mac,
                members = row.macs.filter { it != mac }.sorted(),
                ssids = names,
                x = estimate.x,
                y = estimate.y,
                radiusM = estimate.radiusM,
                estimate = true,
                sourceRun = sourceRun(lines, levelId, row.macs, estimate),
                kind = "estimated",
            )
        }
        radios += radio
        val sigmaV = if (radio.estimate) WalkConstants.UNKNOWN_Z_M else null
        entries += VenueEntry(
            id = radio.bssid,
            mapId = levelId,
            x = radio.x,
            y = radio.y,
            sigmaH = radio.radiusM,
            sigmaV = sigmaV,
            kind = radio.kind.ifEmpty { if (radio.estimate) "estimated" else "measured" },
            source = radio.sourceRun,
            bssid = radio.bssid,
            members = radio.members,
            ssids = radio.ssids,
            observations = listOf(
                VenueObservation(radio.x, radio.y, null, radio.radiusM, sigmaV, 0L, radio.sourceRun),
            ),
        )
    }
    radios.sortBy { it.bssid }
    omitted.sort()
    val gps = venueGps(lines, levelId, query, gpsLimitM, drawn)
    for (fix in gps) {
        entries += VenueEntry(
            id = "gps-" + fix.timeMs,
            mapId = levelId,
            x = fix.x,
            y = fix.y,
            sigmaH = fix.accuracyM,
            kind = "surveyed",
            method = "gps",
            timeMs = fix.timeMs,
            lat = fix.lat,
            lon = fix.lon,
            accuracyM = fix.accuracyM,
            observations = listOf(VenueObservation(fix.x, fix.y, null, fix.accuracyM, null, fix.timeMs, "")),
        )
    }
    var folded = entries.toList()
    for (line in lines) {
        if (line.type != "scan" || line.level != levelId) continue
        val point = drawn(line) ?: continue
        for (obs in line.bssids.orEmpty()) {
            val dist = obs.rtt?.distanceM ?: continue
            if (!dist.isFinite() || dist <= 0.0) continue
            val mac = realMac(obs.bssid) ?: continue
            val known = radios.firstOrNull { it.bssid == mac || mac in it.members }
            val group = if (known == null) heard.values.firstOrNull { mac in it.macs } else null
            val bssid = known?.bssid ?: group?.let { realMac(it.bssid) } ?: mac
            val members = known?.members ?: group?.macs?.filter { it != bssid }?.sorted() ?: emptyList()
            val names = known?.ssids ?: group?.let { row -> marked.filter { it in row.ssids } } ?: emptyList()
            val macs = when {
                known != null -> (listOf(known.bssid) + known.members).toSet()
                group != null -> group.macs
                else -> setOf(mac)
            }
            val source = known?.sourceRun ?: sourceRun(lines, levelId, macs, null)
            val sigma = obs.rtt?.distanceStddevM?.takeIf { it.isFinite() && it > 0.0 } ?: atApOffsetSigmaM
            val region = slantRegion(
                point.first,
                point.second,
                null,
                dist,
                sigma,
                null,
                atApOffsetM,
                atApOffsetSigmaM,
                unknownZM,
            )
            val incoming = VenueEntry(
                id = "range-" + bssid,
                mapId = levelId,
                x = region.x,
                y = region.y,
                z = region.z,
                sigmaH = region.sigmaH,
                sigmaV = region.sigmaV,
                kind = "estimated",
                source = source,
                bssid = bssid,
                members = members,
                ssids = names,
                observations = listOf(
                    VenueObservation(region.x, region.y, region.z, region.sigmaH, region.sigmaV, line.clocks.utcMs, source),
                ),
            )
            val next = foldVenueEntry(folded, incoming, WalkConstants.DISPLAY_MERGE_M)
            folded = next.entries
        }
    }
    return VenueBuilt(
        VenueMap(marked.toList(), radios, gps, entries = folded),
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
    val use = if (venue.entries.isEmpty()) venue else venue.projected(levelId)
    val groups = radioIndex(lines)
    val pins = walkPins(lines, levelId, query)
    val estimates = radioEstimates(lines, levelId, query, pins, useStoredMap = false)
    val pairs = ArrayList<AnchorPair>()
    for (radio in use.radios) {
        if (!radio.placed || radio.estimate || radio.kind == "estimated" || radio.kind == "planned") continue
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
    pairs += venueGpsPairs(use, lines, levelId, query, gpsLimitM)
    val frames = placedFrames(lines, levelId)
    val lockScale = frames.isNotEmpty() && frames.none { it == PlaceFrame.STEPS }
    return fitSimilarity(pairs, lockScale)
}

/**
 * [similarity] null leaves the walk untouched, so saved x/y are not drawn and are not path points.
 * A saved pin is that radio's position: the walk estimate for it is dropped.
 * A saved estimate is drawn in the reference frame and does not move a walk pin.
 */
fun placeVenue(walk: LevelDrawing, venue: VenueMap, similarity: Similarity?, floorId: String? = null): LevelDrawing {
    if (similarity == null) return walk
    val shown = if (venue.entries.isEmpty()) venue else venue.projected(floorId)
    val moved = walk.under(similarity)
    val covered = HashSet<String>()
    for (radio in shown.radios) {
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
    if (venue.entries.isNotEmpty()) {
        for (entry in shown.entries) {
            val bssid = realMac(entry.bssid) ?: continue
            if (entry.kind == "estimated") {
                estimates += RadioEstimate(
                    bssid = bssid,
                    ssid = entry.ssids.firstOrNull(),
                    x = entry.x,
                    y = entry.y,
                    radiusM = entry.sigmaH,
                    rssiOnly = entry.sigmaH + 1e-9 >= RSSI_ONLY_MIN_RADIUS_M,
                    frameKey = "",
                    samples = emptyList(),
                    otherFloor = entry.otherFloor,
                )
            } else {
                pins += ApPin(entry.x, entry.y, bssid, null, "", otherFloor = entry.otherFloor)
            }
        }
        return moved.copy(pins = pins, estimates = estimates)
    }
    for (radio in shown.radios) {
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
                otherFloor = radio.otherFloor,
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
