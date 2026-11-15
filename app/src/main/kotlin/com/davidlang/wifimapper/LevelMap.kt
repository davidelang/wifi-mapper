package com.davidlang.wifimapper

/**
 * One level, drawn from recorded lines. Drawing does not change the walk file.
 * Ground plane is tx/tz. Y is up and is not a map axis.
 * A missing arcore or steps object did not update, so it is not drawn again.
 * RTT does not place the phone. A stored map point is not the recorded pose.
 */
enum class ShowMode { NONE, SSID, BSSID, STRONGEST }

enum class PlaceFrame { CAMERA, STEPS }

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
)

data class LevelDrawing(val samples: List<MapSample>, val paths: List<List<Int>>) {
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
 */
fun drawLevel(lines: List<RecordedLine>, levelId: String, query: MapQuery): LevelDrawing {
    val samples = ArrayList<MapSample>()
    for (line in lines) {
        if (line.level != levelId) continue
        val utc = line.clocks.utcMs
        if (query.fromUtcMs != null && utc < query.fromUtcMs) continue
        if (query.toUtcMs != null && utc > query.toUtcMs) continue
        val placed = placeSample(line) ?: continue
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
    return LevelDrawing(samples, pathsOf(samples))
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

private fun passes(obs: BssidObs, query: MapQuery): Boolean {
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

private fun hiddenObs(obs: BssidObs, hiddenSsids: Set<String>, hiddenBssids: Set<String>): Boolean {
    if (obs.ssid != null && obs.ssid in hiddenSsids) return true
    return hiddenBssids.any { it.equals(obs.bssid, ignoreCase = true) }
}

private fun hiddenAp(ap: HeardAp, query: MapQuery): Boolean {
    if (ap.ssid != null && ap.ssid in query.hiddenSsids) return true
    return query.hiddenBssids.any { it.equals(ap.bssid, ignoreCase = true) }
}
