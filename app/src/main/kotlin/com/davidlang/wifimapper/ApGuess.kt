package com.davidlang.wifimapper

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.sqrt

/** Fixed guess thresholds. They are not settings. */
internal const val GUESS_MIN_SHARED_SCANS = 20
internal const val GUESS_MIN_SPOTS = 2
internal const val GUESS_MIN_CORRELATION = 0.8
internal const val GUESS_MAX_OFFSET_IQR_DB = 8.0
internal const val GUESS_MAC_TAIL = 16

internal data class FirmAp(
    val key: String,
    val macs: Set<String>,
    val radios: List<HeardRadio>,
)

internal data class GuessAp(
    val id: String,
    val leftKey: String,
    val rightKey: String,
    val macs: Set<String>,
    val ready: Boolean,
)

internal data class ApCatalog(
    val firms: List<FirmAp>,
    val guesses: List<GuessAp>,
)

internal fun firmPickId(key: String): String = "firm:$key"

internal fun radioPickId(mac: String): String = "radio:$mac"

internal fun guessPickId(left: String, right: String): String {
    val a = minOf(left, right)
    val b = maxOf(left, right)
    return "guess:$a|$b"
}

/**
 * Firm APs on this walk, plus a guessed row for a pair that is not already one firm AP.
 * A walk with no placed spot has no guessed row. Compare passes one walk's lines.
 */
internal fun apCatalog(
    lines: List<RecordedLine>,
    hiddenSsids: Set<String>,
    hiddenBssids: Set<String>,
    spacingM: Double,
): ApCatalog {
    val groups = radioIndex(lines)
    val accs = LinkedHashMap<String, GroupAcc>()
    val order = ArrayList<String>()
    var anyPlaced = false
    fun acc(key: String): GroupAcc {
        return accs.getOrPut(key) { GroupAcc(key, groups.macsOf(key)) }
    }
    for (line in lines) {
        if (line.type != "scan") continue
        val spot = spotOf(line)
        if (spot != null) anyPlaced = true
        val id = sourceRunOf(line) + ":" + line.seq
        order += id
        val best = HashMap<String, BssidObs>()
        for (obs in line.bssids.orEmpty()) {
            if (hiddenObs(obs, hiddenSsids, hiddenBssids)) continue
            val mac = realMac(obs.bssid) ?: continue
            val key = groups.keyOf(mac)
            val row = acc(key)
            val name = obs.apName?.trim()?.takeIf { it.isNotEmpty() }
            if (name != null) row.names += name
            val radio = HeardRadio(mac, obs.ssid, channelOfMhz(obs.freqMhz), bandOfMhz(obs.freqMhz))
            val prev = row.radios[mac]
            if (prev == null || (prev.ssid == null && radio.ssid != null)) row.radios[mac] = radio
            val louder = best[key]
            if (louder == null || obs.rssi > louder.rssi) best[key] = obs
        }
        for ((key, obs) in best) {
            val row = acc(key)
            if (spot == null) {
                row.hits[id] = Hit(obs.rssi, obs.freqMhz, 0.0, 0.0, false)
            } else {
                row.hits[id] = Hit(obs.rssi, obs.freqMhz, spot.first, spot.second, true)
            }
        }
    }
    val firms = ArrayList<FirmAp>()
    for (row in accs.values.sortedBy { it.key }) {
        val band = row.radios.values.firstOrNull()?.band ?: ""
        for (mac in row.macs) {
            if (mac in row.radios) continue
            if (hiddenBssids.any { it.equals(mac, ignoreCase = true) }) continue
            row.radios[mac] = HeardRadio(mac, null, null, band)
        }
        firms += FirmAp(row.key, row.macs, row.radios.values.sortedBy { it.bssid })
    }
    val guesses = ArrayList<GuessAp>()
    if (anyPlaced) {
        val rows = accs.values.sortedBy { it.key }
        for (i in rows.indices) {
            for (j in i + 1 until rows.size) {
                val left = rows[i]
                val right = rows[j]
                if (!separates(left, right) || !macPair(left, right)) continue
                val ready = guessReady(left, right, order, spacingM)
                if (!ready && !belowMinimum(left, right, order, spacingM)) continue
                guesses += GuessAp(
                    guessPickId(left.key, right.key),
                    left.key,
                    right.key,
                    left.macs + right.macs,
                    ready,
                )
            }
        }
    }
    return ApCatalog(firms, guesses)
}

private data class CatalogCacheKey(
    val walk: Int,
    val count: Int,
    val hiddenSsids: List<String>,
    val hiddenBssids: List<String>,
    val spacingM: Double,
)

private var catalogCacheKey: CatalogCacheKey? = null
private var catalogCache: ApCatalog? = null

/** The catalog for this walk and line count. A new scan, a hidden list, or the spacing drops it. */
internal fun catalogFor(
    lines: List<RecordedLine>,
    hiddenSsids: Set<String>,
    hiddenBssids: Set<String>,
    spacingM: Double,
): ApCatalog {
    val key = CatalogCacheKey(
        walkStamp(lines),
        lines.size,
        hiddenSsids.sorted(),
        hiddenBssids.map { it.lowercase() }.sorted(),
        spacingM,
    )
    val cached = catalogCache
    if (catalogCacheKey == key && cached != null) return cached
    val built = apCatalog(lines, hiddenSsids, hiddenBssids, spacingM)
    catalogCacheKey = key
    catalogCache = built
    return built
}

/** Run, line count, and the latest scan. A new scan line changes it. */
private fun walkStamp(lines: List<RecordedLine>): Int {
    var hash = lines.firstOrNull()?.run?.hashCode() ?: 0
    val last = lines.lastOrNull { it.type == "scan" }
    hash = 31 * hash + (last?.seq ?: 0)
    hash = 31 * hash + (last?.bssids?.lastOrNull()?.bssid?.hashCode() ?: 0)
    hash = 31 * hash + lines.size
    return hash
}

/** BSSIDs that pass the picked AP rows. An unresolved pick matches nothing. */
internal fun resolveApBssids(
    picks: Set<String>,
    lines: List<RecordedLine>,
    hiddenSsids: Set<String>,
    hiddenBssids: Set<String>,
    spacingM: Double,
): Set<String> {
    if (picks.isEmpty()) return emptySet()
    val groups = radioIndex(lines)
    val out = HashSet<String>()
    val guessPicks = ArrayList<String>()
    for (pick in picks) {
        when {
            pick.startsWith("firm:") -> {
                val key = realMac(pick.removePrefix("firm:")) ?: continue
                out += groups.macsOf(key)
            }
            pick.startsWith("radio:") -> {
                val mac = realMac(pick.removePrefix("radio:")) ?: continue
                out += mac
            }
            pick.startsWith("guess:") -> guessPicks += pick
        }
    }
    if (guessPicks.isEmpty()) return out
    val guesses = catalogFor(lines, hiddenSsids, hiddenBssids, spacingM).guesses.associateBy { it.id }
    for (pick in guessPicks) {
        val row = guesses[pick] ?: continue
        if (!row.ready) continue
        out += row.macs
    }
    return out
}

private class GroupAcc(
    val key: String,
    val macs: Set<String>,
    val radios: LinkedHashMap<String, HeardRadio> = LinkedHashMap(),
    val names: LinkedHashSet<String> = LinkedHashSet(),
    val hits: LinkedHashMap<String, Hit> = LinkedHashMap(),
)

private class Hit(
    val rssi: Int,
    val freqMhz: Int,
    val x: Double,
    val y: Double,
    val placed: Boolean,
)

private fun spotOf(line: RecordedLine): Pair<Double, Double>? {
    val x = line.mapX
    val y = line.mapY
    if (x != null && y != null) return x to y
    val placed = placeSample(line) ?: return null
    return placed.x to placed.y
}

private fun separates(left: GroupAcc, right: GroupAcc): Boolean {
    val a = bandChannels(left)
    val b = bandChannels(right)
    if (a.isEmpty() || b.isEmpty()) return false
    for (x in a) {
        for (y in b) {
            if (x.first != y.first) return true
            if (x.second != null && y.second != null && x.second != y.second) return true
        }
    }
    return false
}

private fun bandChannels(row: GroupAcc): Set<Pair<String, Int?>> {
    val out = HashSet<Pair<String, Int?>>()
    for (hit in row.hits.values) out += bandOfMhz(hit.freqMhz) to channelOfMhz(hit.freqMhz)
    return out
}

private fun macPair(left: GroupAcc, right: GroupAcc): Boolean {
    if (left.names.size == 1 && left.names == right.names) return true
    for (a in left.macs) {
        for (b in right.macs) {
            if (macLooksShared(a, b)) return true
        }
    }
    return false
}

/** First 5 octets, or first 4 with the last 16 bits within [GUESS_MAC_TAIL]. The local bit is ignored. */
internal fun macLooksShared(a: String, b: String): Boolean {
    val left = macOctets(a) ?: return false
    val right = macOctets(b) ?: return false
    if ((0 until 4).any { left[it] != right[it] }) return false
    if (left[4] == right[4]) return true
    val tailA = (left[4] shl 8) or left[5]
    val tailB = (right[4] shl 8) or right[5]
    return abs(tailA - tailB) <= GUESS_MAC_TAIL
}

private fun macOctets(mac: String): IntArray? {
    val parts = mac.split(':')
    if (parts.size != 6) return null
    val out = IntArray(6)
    for (i in 0 until 6) {
        val value = parts[i].toIntOrNull(16) ?: return null
        if (value !in 0..255 || parts[i].length != 2) return null
        out[i] = value
    }
    out[0] = out[0] and 0xFD
    return out
}

private fun belowMinimum(
    left: GroupAcc,
    right: GroupAcc,
    order: List<String>,
    spacingM: Double,
): Boolean {
    val ids = sharedIds(left, right, order)
    if (ids.size < GUESS_MIN_SHARED_SCANS) return true
    return !farEnough(spotsOf(left, right, ids), spacingM)
}

private fun guessReady(
    left: GroupAcc,
    right: GroupAcc,
    order: List<String>,
    spacingM: Double,
): Boolean {
    val ids = sharedIds(left, right, order)
    if (ids.size < GUESS_MIN_SHARED_SCANS) return false
    if (!farEnough(spotsOf(left, right, ids), spacingM)) return false
    val xs = DoubleArray(ids.size)
    val ys = DoubleArray(ids.size)
    val offsets = DoubleArray(ids.size)
    for (i in ids.indices) {
        val a = left.hits.getValue(ids[i])
        val b = right.hits.getValue(ids[i])
        xs[i] = a.rssi.toDouble()
        ys[i] = b.rssi.toDouble()
        offsets[i] = correctedOffset(a.rssi, a.freqMhz, b.rssi, b.freqMhz)
    }
    if (pearson(xs, ys) < GUESS_MIN_CORRELATION) return false
    return quartileSpread(offsets) <= GUESS_MAX_OFFSET_IQR_DB
}

private fun sharedIds(left: GroupAcc, right: GroupAcc, order: List<String>): List<String> {
    val out = ArrayList<String>()
    for (id in order) {
        if (id in left.hits && id in right.hits) out += id
    }
    return out
}

private fun spotsOf(left: GroupAcc, right: GroupAcc, ids: List<String>): List<Pair<Double, Double>> {
    val spots = ArrayList<Pair<Double, Double>>()
    for (id in ids) {
        val hit = left.hits.getValue(id)
        if (hit.placed) spots += hit.x to hit.y
    }
    return spots
}

private fun farEnough(spots: List<Pair<Double, Double>>, spacingM: Double): Boolean {
    if (spots.size < GUESS_MIN_SPOTS || !spacingM.isFinite() || spacingM < 0.0) return false
    for (i in spots.indices) {
        for (j in i + 1 until spots.size) {
            val gap = hypot(spots[i].first - spots[j].first, spots[i].second - spots[j].second)
            if (gap > 0.0 && gap >= spacingM) return true
        }
    }
    return false
}

/** Free-space difference between the two frequencies, so the offset is not the band gap. */
private fun correctedOffset(rssiA: Int, freqA: Int, rssiB: Int, freqB: Int): Double {
    val raw = (rssiA - rssiB).toDouble()
    if (freqA <= 0 || freqB <= 0) return raw
    return raw + 20.0 * log10(freqA.toDouble() / freqB.toDouble())
}

private fun pearson(xs: DoubleArray, ys: DoubleArray): Double {
    val n = xs.size
    if (n == 0 || n != ys.size) return 0.0
    var meanX = 0.0
    var meanY = 0.0
    for (i in 0 until n) {
        meanX += xs[i]
        meanY += ys[i]
    }
    meanX /= n
    meanY /= n
    var num = 0.0
    var dx = 0.0
    var dy = 0.0
    for (i in 0 until n) {
        val a = xs[i] - meanX
        val b = ys[i] - meanY
        num += a * b
        dx += a * a
        dy += b * b
    }
    val den = sqrt(dx * dy)
    if (den == 0.0) return 0.0
    return num / den
}

private fun quartileSpread(values: DoubleArray): Double {
    val sorted = values.copyOf()
    sorted.sort()
    return quartile(sorted, 0.75) - quartile(sorted, 0.25)
}

private fun quartile(sorted: DoubleArray, p: Double): Double {
    if (sorted.size == 1) return sorted[0]
    val rank = p * (sorted.size - 1)
    val lo = rank.toInt()
    val hi = if (lo + 1 < sorted.size) lo + 1 else lo
    val frac = rank - lo
    return sorted[lo] * (1.0 - frac) + sorted[hi] * frac
}
