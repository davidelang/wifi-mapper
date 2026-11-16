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
    fun hasPlaces(): Boolean = radios.isNotEmpty() || gps.isNotEmpty()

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
                .put("x", radio.x)
                .put("y", radio.y)
                .put("radius_m", radio.radiusM)
                .put("estimate", radio.estimate)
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
                    val bssid = realMac(row.optStringOrNull("bssid")) ?: continue
                    val estimate = row.optBoolOrNull("estimate") ?: continue
                    val x = row.optDoubleOrNull("x") ?: continue
                    val y = row.optDoubleOrNull("y") ?: continue
                    val radius = row.optDoubleOrNull("radius_m") ?: continue
                    if (!x.isFinite() || !y.isFinite() || !radius.isFinite() || radius < 0.0) continue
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
                    radios += VenueRadio(
                        bssid = bssid,
                        members = members,
                        ssids = names,
                        x = x,
                        y = y,
                        radiusM = radius,
                        estimate = estimate,
                        sourceRun = row.optStringOrNull("source_run").orEmpty(),
                    )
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

/** Radios and SSIDs come from [built]. Bluetooth rows stay the ones already stored for the level. */
fun venueWithKeptBle(built: VenueMap, existing: VenueMap): VenueMap = built.copy(ble = existing.ble)

data class VenueBuilt(val map: VenueMap, val omitted: List<String>)

/** Level ids use the same character rule as floor-plan file names. */
fun venueFileName(levelId: String): String {
    return levelId.replace(Regex("[^A-Za-z0-9._-]"), "_") + ".json"
}

object VenueFiles {
    fun load(dir: File, levelId: String): VenueMap {
        val file = File(dir, venueFileName(levelId))
        if (!file.isFile) return VenueMap.empty()
        return try {
            VenueMap.parse(file.readText(Charsets.UTF_8))
        } catch (_: Exception) {
            VenueMap.empty()
        }
    }

    fun save(dir: File, levelId: String, map: VenueMap) {
        val file = File(dir, venueFileName(levelId))
        file.parentFile?.mkdirs()
        file.writeText(map.toJson().toString(), Charsets.UTF_8)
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
        if (radio.estimate) continue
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
        if (radio.estimate) continue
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
        val seq = estimate.samples.maxByOrNull { it.rssi }?.seq
        val line = lines.firstOrNull { it.seq == seq && it.level == levelId }
        if (line != null) return line.sourceRun?.takeIf { it.isNotEmpty() } ?: line.run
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
