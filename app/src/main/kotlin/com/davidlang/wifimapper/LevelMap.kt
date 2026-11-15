package com.davidlang.wifimapper

import kotlin.math.hypot

/**
 * One level, drawn from recorded lines. Drawing does not change the walk file.
 * Ground plane is tx/tz. Y is up and is not a map axis.
 * A missing arcore or steps object did not update, so it is not drawn again.
 * RTT does not place the phone. A stored map point is not the recorded pose.
 * When both map coordinates are present, drawing uses that point.
 */
enum class ShowMode { NONE, SSID, BSSID, STRONGEST }

enum class PlaceFrame { CAMERA, STEPS, MAP }

/** A spot farther than this from either walk is not compared. */
const val FAR_SAMPLE_M = 5.0

const val DIFF_BETTER = "diff-better"
const val DIFF_WORSE = "diff-worse"
const val DIFF_SAME = "diff-same"
const val DIFF_NONE = "diff-none"

data class RssiThresholds(
    val green: Int = -65,
    val yellow: Int = -75,
    val orange: Int = -82,
)

data class MapQuery(
    val mode: ShowMode = ShowMode.NONE,
    val ssid: String? = null,
    val bssid: String? = null,
    val bands: Set<String> = emptySet(),
    val channels: Set<Int> = emptySet(),
    val widths: Set<String> = emptySet(),
    val generations: Set<String> = emptySet(),
    val rssiMin: Int? = null,
    val rssiMax: Int? = null,
    val fromUtcMs: Long? = null,
    val toUtcMs: Long? = null,
    val hiddenSsids: Set<String> = emptySet(),
    val hiddenBssids: Set<String> = emptySet(),
)

data class HeardAp(
    val ssid: String?,
    val bssid: String,
    val band: String,
    val channel: Int?,
    val width: String?,
    val generation: String?,
    val rssi: Int,
)

data class HeardRadio(
    val bssid: String,
    val ssid: String?,
    val channel: Int?,
    val band: String,
)

data class HeardLists(val ssids: List<String>, val radios: List<HeardRadio>)

data class LevelChoice(val id: String, val label: String?)

data class MapSample(
    val seq: Int,
    val x: Double,
    val y: Double,
    val frame: PlaceFrame,
    val frameKey: String,
    val utcMs: Long,
    val blobRssi: Int?,
    val blobBssid: String?,
    val heard: List<HeardAp>,
    val association: Association?,
    val colorName: String? = null,
    val deltaDb: Int? = null,
    val contenders: List<ContendingRadio> = emptyList(),
)

data class ApPin(
    val x: Double,
    val y: Double,
    val bssid: String,
    val lldp: String?,
    val frameKey: String = "",
)

data class LevelDrawing(
    val samples: List<MapSample>,
    val paths: List<List<Int>>,
    val pins: List<ApPin> = emptyList(),
    val estimates: List<RadioEstimate> = emptyList(),
) {
    companion object {
        val EMPTY = LevelDrawing(emptyList(), emptyList())
    }
}

/** Below 3000 is 2.4, below 5925 is 5, otherwise 6. */
fun bandOfMhz(freqMhz: Int): String = when {
    freqMhz < 3000 -> "2.4"
    freqMhz < 5925 -> "5"
    else -> "6"
}

/** Primary channel from the stored frequency. A frequency that is not a channel center is absent. */
fun channelOfMhz(freqMhz: Int): Int? {
    if (freqMhz == 2484) return 14
    if (freqMhz in 2412..2472 && (freqMhz - 2412) % 5 == 0) return (freqMhz - 2412) / 5 + 1
    if (freqMhz in 5000..5924 && (freqMhz - 5000) % 5 == 0) return (freqMhz - 5000) / 5
    if (freqMhz >= 5955 && (freqMhz - 5950) % 5 == 0) return (freqMhz - 5950) / 5
    return null
}

/** Green at [RssiThresholds.green] and stronger, then yellow, then orange, then red weaker than orange. */
fun rssiColor(rssi: Int, thresholds: RssiThresholds = RssiThresholds()): String = when {
    rssi >= thresholds.green -> "green"
    rssi >= thresholds.yellow -> "yellow"
    rssi >= thresholds.orange -> "orange"
    else -> "red"
}

fun levelsOf(lines: List<RecordedLine>): List<LevelChoice> {
    val order = linkedMapOf<String, String?>()
    for (line in lines) {
        if (line.level !in order) order[line.level] = null
        if (line.type == "level" && !line.levelLabel.isNullOrBlank()) order[line.level] = line.levelLabel
    }
    return order.map { LevelChoice(it.key, it.value) }
}

fun timeSpan(lines: List<RecordedLine>, levelId: String): Pair<Long, Long>? {
    var min = Long.MAX_VALUE
    var max = Long.MIN_VALUE
    var any = false
    for (line in lines) {
        if (line.level != levelId) continue
        any = true
        if (line.clocks.utcMs < min) min = line.clocks.utcMs
        if (line.clocks.utcMs > max) max = line.clocks.utcMs
    }
    return if (any) min to max else null
}

fun heardChoices(lines: List<RecordedLine>, hiddenSsids: Set<String>, hiddenBssids: Set<String>): HeardLists {
    val ssids = LinkedHashSet<String>()
    val radios = LinkedHashMap<String, HeardRadio>()
    for (line in lines) {
        for (obs in line.bssids.orEmpty()) {
            if (hiddenObs(obs, hiddenSsids, hiddenBssids)) continue
            if (!obs.ssid.isNullOrEmpty()) ssids += obs.ssid
            val key = obs.bssid.lowercase()
            val radio = HeardRadio(obs.bssid, obs.ssid, channelOfMhz(obs.freqMhz), bandOfMhz(obs.freqMhz))
            val prev = radios[key]
            if (prev == null || (prev.ssid == null && radio.ssid != null)) radios[key] = radio
        }
    }
    return HeardLists(ssids.toList(), radios.values.toList())
}

/**
 * Path points are fresh positions on [levelId]. A blob is the strongest observation
 * that passes [query] on a scan. SSID mode keeps that SSID on every band unless a band
 * filter is also set. BSSID mode keeps that radio. Strongest mode keeps the loudest
 * observation after the other filters. No fresh position adds no sample.
 * [useStoredMap] false keeps the recorded pose so a similarity can move the walk.
 */
fun drawLevel(
    lines: List<RecordedLine>,
    levelId: String,
    query: MapQuery,
    useStoredMap: Boolean = true,
): LevelDrawing {
    val samples = ArrayList<MapSample>()
    for (line in lines) {
        if (line.level != levelId) continue
        val utc = line.clocks.utcMs
        if (query.fromUtcMs != null && utc < query.fromUtcMs) continue
        if (query.toUtcMs != null && utc > query.toUtcMs) continue
        val placed = (if (useStoredMap) drawPlace(line) else placeSample(line)) ?: continue
        val observations = if (line.type == "scan") line.bssids.orEmpty() else emptyList()
        val heard = observations.map { toHeard(it) }.filter { !hiddenAp(it, query) }
        val blob = loudest(observations, query)
        samples += MapSample(
            seq = line.seq,
            x = placed.x,
            y = placed.y,
            frame = placed.frame,
            frameKey = placed.key,
            utcMs = utc,
            blobRssi = blob?.rssi,
            blobBssid = blob?.bssid,
            heard = heard,
            association = line.association,
        )
    }
    return LevelDrawing(samples, pathsOf(samples), apPins(lines, levelId, query))
}

/** Loudest observation that passes [query], or null when none do. */
fun loudest(observations: List<BssidObs>, query: MapQuery): BssidObs? {
    var best: BssidObs? = null
    for (obs in observations) {
        if (!passes(obs, query)) continue
        val current = best
        if (current == null || obs.rssi > current.rssi) best = obs
    }
    return best
}

internal data class Placed(val x: Double, val y: Double, val frame: PlaceFrame, val key: String)

/**
 * Both stored map coordinates, or else [placeSample].
 * The recorded pose is not changed.
 */
internal fun drawPlace(line: RecordedLine): Placed? {
    val x = line.mapX
    val y = line.mapY
    if (x != null && y != null) {
        val raw = placeSample(line)
        if (raw != null) return raw.copy(x = x, y = y)
        return Placed(x, y, PlaceFrame.MAP, "map")
    }
    return placeSample(line)
}

/** TRACKING uses tx/tz. Otherwise steps x/y. A stored map point is not used. */
internal fun placeSample(line: RecordedLine): Placed? {
    val loc = line.location ?: return null
    val ar = loc.arcore
    if (ar != null && ar.tracking == "TRACKING") {
        return Placed(ar.pose.tx, ar.pose.tz, PlaceFrame.CAMERA, "ar:" + ar.generation)
    }
    val steps = loc.steps ?: return null
    return Placed(steps.x, steps.y, PlaceFrame.STEPS, "steps")
}

private fun pathsOf(samples: List<MapSample>): List<List<Int>> {
    val paths = ArrayList<List<Int>>()
    var current = ArrayList<Int>()
    var key: String? = null
    for (i in samples.indices) {
        val next = samples[i].frameKey
        if (next != key) {
            if (current.isNotEmpty()) paths += current
            current = ArrayList()
            key = next
        }
        current += i
    }
    if (current.isNotEmpty()) paths += current
    return paths
}

private fun toHeard(obs: BssidObs) = HeardAp(
    ssid = obs.ssid,
    bssid = obs.bssid,
    band = bandOfMhz(obs.freqMhz),
    channel = channelOfMhz(obs.freqMhz),
    width = obs.channelWidth,
    generation = obs.standard,
    rssi = obs.rssi,
)

internal fun passes(obs: BssidObs, query: MapQuery): Boolean {
    if (query.mode == ShowMode.NONE) return false
    if (hiddenObs(obs, query.hiddenSsids, query.hiddenBssids)) return false
    if (query.mode == ShowMode.SSID) {
        val want = query.ssid
        if (want.isNullOrEmpty() || obs.ssid != want) return false
    }
    if (query.mode == ShowMode.BSSID) {
        val want = query.bssid
        if (want.isNullOrEmpty() || !obs.bssid.equals(want, ignoreCase = true)) return false
    }
    if (query.bands.isNotEmpty() && bandOfMhz(obs.freqMhz) !in query.bands) return false
    if (query.channels.isNotEmpty()) {
        val channel = channelOfMhz(obs.freqMhz) ?: return false
        if (channel !in query.channels) return false
    }
    if (query.widths.isNotEmpty()) {
        val width = obs.channelWidth ?: return false
        if (width !in query.widths) return false
    }
    if (query.generations.isNotEmpty()) {
        val generation = obs.standard ?: return false
        if (generation !in query.generations) return false
    }
    if (query.rssiMin != null && obs.rssi < query.rssiMin) return false
    if (query.rssiMax != null && obs.rssi > query.rssiMax) return false
    return true
}

internal fun hiddenObs(obs: BssidObs, hiddenSsids: Set<String>, hiddenBssids: Set<String>): Boolean {
    if (obs.ssid != null && obs.ssid in hiddenSsids) return true
    return hiddenBssids.any { it.equals(obs.bssid, ignoreCase = true) }
}

/**
 * Each spot is a sample from one walk. The other walk contributes its nearest sample.
 * The color is the other walk's filtered signal minus this walk's, in dB.
 * There is no score besides that color.
 */
fun differenceDrawing(
    base: LevelDrawing,
    other: LevelDrawing,
    farM: Double = FAR_SAMPLE_M,
): LevelDrawing {
    val spots = ArrayList<MapSample>()
    for (sample in base.samples) spots += diffSpot(sample, other.samples, farM, ownIsBase = true)
    for (sample in other.samples) spots += diffSpot(sample, base.samples, farM, ownIsBase = false)
    return LevelDrawing(spots, emptyList(), base.pins + other.pins)
}

/** Chassis, port, and system name. A blank part is left out. */
internal fun lldpCaption(chassis: String?, port: String?, system: String?): String? {
    val parts = ArrayList<String>(3)
    chassis?.trim()?.takeIf { it.isNotEmpty() }?.let { parts += it }
    port?.trim()?.takeIf { it.isNotEmpty() }?.let { parts += it }
    system?.trim()?.takeIf { it.isNotEmpty() }?.let { parts += it }
    if (parts.isEmpty()) return null
    return parts.joinToString(" ")
}

/**
 * A mark that names a real BSSID and has a place. The pin is not a path sample.
 * LLDP text comes from the mark or from a later lldp line with that mark_seq.
 */
internal fun apPins(lines: List<RecordedLine>, levelId: String, query: MapQuery): List<ApPin> {
    val later = HashMap<Int, RecordedLine>()
    for (line in lines) {
        if (line.type != "lldp") continue
        val seq = line.markSeq ?: continue
        later[seq] = line
    }
    val pins = ArrayList<ApPin>()
    for (line in lines) {
        if (line.level != levelId || line.type != "mark") continue
        val bssid = line.markBssid?.trim()?.takeIf { realMac(it) != null } ?: continue
        val utc = line.clocks.utcMs
        if (query.fromUtcMs != null && utc < query.fromUtcMs) continue
        if (query.toUtcMs != null && utc > query.toUtcMs) continue
        val placed = drawPlace(line) ?: continue
        val extra = later[line.seq]
        val text = lldpCaption(
            extra?.lldpChassis?.takeIf { it.isNotBlank() } ?: line.lldpChassis,
            extra?.lldpPort?.takeIf { it.isNotBlank() } ?: line.lldpPort,
            extra?.lldpSystem?.takeIf { it.isNotBlank() } ?: line.lldpSystem,
        )
        pins += ApPin(placed.x, placed.y, bssid, text, placed.key)
    }
    return pins
}

private fun diffSpot(own: MapSample, others: List<MapSample>, farM: Double, ownIsBase: Boolean): MapSample {
    val near = nearestSample(others, own.x, own.y)
    if (near == null || near.second > farM) return own.copy(colorName = DIFF_NONE, deltaDb = null)
    val baseRssi = if (ownIsBase) own.blobRssi else near.first.blobRssi
    val otherRssi = if (ownIsBase) near.first.blobRssi else own.blobRssi
    if (baseRssi == null || otherRssi == null) return own.copy(colorName = DIFF_NONE, deltaDb = null)
    val delta = otherRssi - baseRssi
    val color = when {
        delta > 0 -> DIFF_BETTER
        delta < 0 -> DIFF_WORSE
        else -> DIFF_SAME
    }
    return own.copy(colorName = color, deltaDb = delta)
}

private fun nearestSample(samples: List<MapSample>, x: Double, y: Double): Pair<MapSample, Double>? {
    var best: MapSample? = null
    var bestD = Double.POSITIVE_INFINITY
    for (sample in samples) {
        val distance = hypot(sample.x - x, sample.y - y)
        if (distance < bestD) {
            bestD = distance
            best = sample
        }
    }
    return best?.let { it to bestD }
}

private fun hiddenAp(ap: HeardAp, query: MapQuery): Boolean {
    if (ap.ssid != null && ap.ssid in query.hiddenSsids) return true
    return query.hiddenBssids.any { it.equals(ap.bssid, ignoreCase = true) }
}
