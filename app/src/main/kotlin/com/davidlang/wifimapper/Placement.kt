package com.davidlang.wifimapper

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sqrt

/** Drawn instead of the coverage color. Not green, yellow, orange, or red. */
const val CONTEND_FLOOR = "contend-floor"

/** Strongest and second-strongest overlapping radios are within the margin. */
const val CONTEND_MARGIN = "contend-margin"

const val CONTENTION_FLOOR_DBM = -82
const val CONTENTION_MARGIN_DB = 10

/** An RSSI-only estimate is at least this wide, so it is not a pin. */
const val RSSI_ONLY_MIN_RADIUS_M = 4.0

/** A usable range draws a tighter circle than an RSSI-only estimate. */
const val RTT_MIN_RADIUS_M = 0.75

/** Two surveyed pins disagree when they are more than this far apart. */
const val PIN_AGREE_M = 2.0

enum class SsidRole { UNCHANGED, TEST, EXCLUDE }

data class MhzSpan(val lowMhz: Double, val highMhz: Double)

data class ContendingRadio(
    val bssid: String,
    val ssid: String?,
    val channel: Int?,
    val rssi: Int,
)

data class ContentionHit(val close: Boolean, val radios: List<ContendingRadio>)

data class UsedRange(val seq: Int, val bssid: String, val distanceM: Double)

data class UsedSample(
    val seq: Int,
    val x: Double,
    val y: Double,
    val rssi: Int,
    val ranges: List<UsedRange>,
    val rangeOnly: Boolean = false,
    val sourceRun: String = "",
)

data class RadioEstimate(
    val bssid: String,
    val ssid: String?,
    val x: Double,
    val y: Double,
    val radiusM: Double,
    val rssiOnly: Boolean,
    val frameKey: String,
    val samples: List<UsedSample>,
    val otherFloor: Boolean = false,
)

data class SsidGroupReport(
    val ssid: String,
    val agree: Int,
    val moved: Int,
    val onlyOne: Int,
    val added: Int,
    val removed: Int,
    val untested: Int,
    val anythingMoved: Boolean,
)

data class SsidGroupFit(
    val similarity: Similarity?,
    val reports: List<SsidGroupReport>,
)

/** One source run and one frame key. The level is already chosen by the caller. */
data class FrameFit(val sourceRun: String, val frameKey: String)

/**
 * Center ± width/2. A missing width is 20 MHz at [BssidObs.freqMhz] and is not written back.
 * 80+80 uses each stored center as an 80 MHz span. A missing center is left out.
 */
fun spectrumSpans(obs: BssidObs): List<MhzSpan> {
    if (obs.channelWidth == "80+80") {
        val spans = ArrayList<MhzSpan>(2)
        obs.centerFreq0Mhz?.let { spans += MhzSpan(it - 40.0, it + 40.0) }
        obs.centerFreq1Mhz?.let { spans += MhzSpan(it - 40.0, it + 40.0) }
        return spans
    }
    val missing = obs.channelWidth.isNullOrBlank()
    val width = if (missing) {
        20
    } else {
        when (obs.channelWidth) {
            "20" -> 20
            "40" -> 40
            "80" -> 80
            "160" -> 160
            "320" -> 320
            else -> return emptyList()
        }
    }
    val center = if (!missing && obs.channelWidth != "20" && obs.centerFreq0Mhz != null) {
        obs.centerFreq0Mhz
    } else {
        obs.freqMhz
    }
    val half = width / 2.0
    return listOf(MhzSpan(center - half, center + half))
}

/**
 * Two 20 MHz networks on 2.4 GHz overlap when [channelOfMhz] differs by 4 or less.
 * Every other pair overlaps only when the occupied spans share an interior, not an edge.
 */
fun spectraOverlap(a: BssidObs, b: BssidObs): Boolean {
    if (isTwenty(a) && isTwenty(b) && bandOfMhz(a.freqMhz) == "2.4" && bandOfMhz(b.freqMhz) == "2.4") {
        val left = channelOfMhz(a.freqMhz)
        val right = channelOfMhz(b.freqMhz)
        if (left != null && right != null) return abs(left - right) <= 4
    }
    return spansOverlap(spectrumSpans(a), spectrumSpans(b))
}

/**
 * Firm members are one radio: an mbssid list, a shared non-empty mld, and an rnr
 * neighbor whose colocated bit is set when that BSSID was heard.
 * same_ssid and ess_colocated are not links. A sequential MAC pattern is not a link.
 * The file is not given a group id.
 */
fun highlightContention(
    drawing: LevelDrawing,
    lines: List<RecordedLine>,
    floorDbm: Int,
    marginDb: Int,
    ssidFocus: String?,
    hiddenSsids: Set<String>,
    hiddenBssids: Set<String>,
    ssids: Set<String>? = null,
): LevelDrawing {
    val radios = radioIndex(lines)
    val scans = HashMap<SourceSeq, RecordedLine>()
    for (line in lines) {
        if (line.type == "scan") scans[sourceSeqOf(line)] = line
    }
    val samples = drawing.samples.map { sample ->
        val scan = scans[SourceSeq(sample.sourceRun, sample.seq)] ?: return@map sample
        val hit = contentionUsing(
            radios,
            scan.bssids.orEmpty(),
            floorDbm,
            marginDb,
            ssidFocus,
            hiddenSsids,
            hiddenBssids,
            ssids,
        ) ?: return@map sample
        val mark = if (hit.close) CONTEND_MARGIN else CONTEND_FLOOR
        sample.copy(colorName = mark, contenders = hit.radios)
    }
    return drawing.copy(samples = samples)
}

fun contentionOf(
    lines: List<RecordedLine>,
    observations: List<BssidObs>,
    floorDbm: Int,
    marginDb: Int,
    ssidFocus: String? = null,
    hiddenSsids: Set<String> = emptySet(),
    hiddenBssids: Set<String> = emptySet(),
    ssids: Set<String>? = null,
): ContentionHit? {
    return contentionUsing(
        radioIndex(lines),
        observations,
        floorDbm,
        marginDb,
        ssidFocus,
        hiddenSsids,
        hiddenBssids,
        ssids,
    )
}

internal fun contentionForObservations(
    radios: RadioGroups,
    observations: List<BssidObs>,
    floorDbm: Int,
    marginDb: Int,
    ssidFocus: String?,
    hiddenSsids: Set<String>,
    hiddenBssids: Set<String>,
    ssids: Set<String>? = null,
): ContentionHit? {
    return contentionUsing(
        radios,
        observations,
        floorDbm,
        marginDb,
        ssidFocus,
        hiddenSsids,
        hiddenBssids,
        ssids,
    )
}

private fun contentionUsing(
    radios: RadioGroups,
    observations: List<BssidObs>,
    floorDbm: Int,
    marginDb: Int,
    ssidFocus: String?,
    hiddenSsids: Set<String>,
    hiddenBssids: Set<String>,
    ssids: Set<String>? = null,
): ContentionHit? {
    val focus = when {
        ssids != null -> ssids.takeIf { it.isNotEmpty() }
        else -> ssidFocus?.takeIf { it.isNotEmpty() }?.let { setOf(it) }
    } ?: return null
    data class Presence(
        val key: String,
        val bssid: String,
        val ssid: String?,
        val channel: Int?,
        val rssi: Int,
        val spans: List<MhzSpan>,
        val obs: BssidObs,
    )
    val present = ArrayList<Presence>()
    for (obs in observations) {
        val mac = realMac(obs.bssid) ?: continue
        val spans = spectrumSpans(obs)
        if (spans.isEmpty() && !isTwenty(obs)) continue
        present += Presence(
            radios.keyOf(mac),
            mac,
            obs.ssid,
            channelOfMhz(obs.freqMhz),
            obs.rssi,
            spans,
            obs,
        )
    }
    data class PairHit(val left: Int, val right: Int)
    val pairs = ArrayList<PairHit>()
    for (i in present.indices) {
        for (j in i + 1 until present.size) {
            val left = present[i]
            val right = present[j]
            if (left.key == right.key) continue
            if (left.rssi < floorDbm || right.rssi < floorDbm) continue
            val name = left.ssid
            if (name.isNullOrEmpty() || name !in focus || name != right.ssid) continue
            if (!pairOverlaps(left.obs, left.spans, right.obs, right.spans)) continue
            pairs += PairHit(i, j)
        }
    }
    if (pairs.isEmpty()) return null
    val bestRssi = HashMap<String, Int>()
    val best = HashMap<String, Presence>()
    for (pair in pairs) {
        for (index in intArrayOf(pair.left, pair.right)) {
            val row = present[index]
            val prev = bestRssi[row.key]
            if (prev == null || row.rssi > prev) {
                bestRssi[row.key] = row.rssi
                best[row.key] = row
            }
        }
    }
    val ranked = bestRssi.entries.sortedByDescending { it.value }
    if (ranked.size < 2) return null
    val close = ranked[0].value - ranked[1].value <= marginDb
    val listed = ranked.map { (key, rssi) ->
        val row = best.getValue(key)
        ContendingRadio(row.bssid, row.ssid, row.channel, rssi)
    }
    return ContentionHit(close, listed)
}

/**
 * One estimate per unpinned radio, from the passing scans that share one frame.
 * A success RTT with its own placeable snapshot is a station at that place.
 * A success line with only scan_seq stays on that scan. A fail is not a station.
 * Nothing is written back onto [lines].
 */
fun radioEstimates(
    lines: List<RecordedLine>,
    levelId: String,
    query: MapQuery,
    pins: List<ApPin>,
    useStoredMap: Boolean,
    placement: PlacementIndex? = null,
): List<RadioEstimate> {
    val radios = radioIndex(lines)
    val index = if (!useStoredMap) null else placement ?: placementIndexOf(lines)
    val pinned = HashSet<String>()
    for (pin in pins) {
        pinned += radios.keyOf(realMac(pin.bssid) ?: continue)
    }
    val ranges = rangesByScan(lines, radios, useStoredMap, index)
    data class Heard(
        val key: String,
        val macs: Set<String>,
        val frames: LinkedHashMap<String, MutableList<UsedSample>>,
        var bssid: String,
        var ssid: String?,
        var bestRssi: Int,
    )
    val heard = LinkedHashMap<String, Heard>()
    for (line in lines) {
        if (line.type != "scan" || line.level != levelId) continue
        val utc = line.clocks.utcMs
        if (query.fromUtcMs != null && utc < query.fromUtcMs) continue
        if (query.toUtcMs != null && utc > query.toUtcMs) continue
        val scanPlace = if (useStoredMap) drawPlace(line, index, lines) else placeSample(line, lines)
        if (scanPlace == null) continue
        val passing = line.bssids.orEmpty().filter { passes(it, query) }
        if (passing.isEmpty()) continue
        val byRadio = LinkedHashMap<String, BssidObs>()
        for (obs in passing) {
            val mac = realMac(obs.bssid) ?: continue
            val key = radios.keyOf(mac)
            val prev = byRadio[key]
            if (prev == null || obs.rssi > prev.rssi) byRadio[key] = obs
        }
        for ((key, obs) in byRadio) {
            if (key in pinned) continue
            val row = heard.getOrPut(key) {
                Heard(key, radios.macsOf(obs.bssid), LinkedHashMap(), obs.bssid, obs.ssid, obs.rssi)
            }
            if (obs.rssi > row.bestRssi) {
                row.bestRssi = obs.rssi
                row.bssid = realMac(obs.bssid) ?: row.bssid
                if (!obs.ssid.isNullOrEmpty()) row.ssid = obs.ssid
            } else if (row.ssid.isNullOrEmpty() && !obs.ssid.isNullOrEmpty()) {
                row.ssid = obs.ssid
            }
            val heardAt = observationPlace(lines, line, obs, useStoredMap) ?: scanPlace
            val matched = ranges[sourceSeqOf(line)].orEmpty().filter { it.bssid in row.macs }
            val same = heardAt.key == scanPlace.key && hypot(heardAt.x - scanPlace.x, heardAt.y - scanPlace.y) < 1e-4
            val group = estimateGroupKey(line, heardAt, useStoredMap)
            val used = UsedSample(
                seq = line.seq,
                x = heardAt.x,
                y = heardAt.y,
                rssi = obs.rssi,
                ranges = if (same) matched else emptyList(),
                sourceRun = sourceRunOf(line),
            )
            row.frames.getOrPut(group) { ArrayList() }.add(used)
            if (!same && matched.isNotEmpty()) {
                val scanGroup = estimateGroupKey(line, scanPlace, useStoredMap)
                row.frames.getOrPut(scanGroup) { ArrayList() }.add(
                    UsedSample(
                        line.seq,
                        scanPlace.x,
                        scanPlace.y,
                        obs.rssi,
                        matched,
                        rangeOnly = true,
                        sourceRun = sourceRunOf(line),
                    ),
                )
            }
        }
    }
    for (line in lines) {
        if (line.type != "rtt" || line.level != levelId) continue
        val utc = line.clocks.utcMs
        if (query.fromUtcMs != null && utc < query.fromUtcMs) continue
        if (query.toUtcMs != null && utc > query.toUtcMs) continue
        val placed = rttStation(line, lines, useStoredMap, index) ?: continue
        val mac = realMac(line.rttBssid) ?: continue
        val key = radios.keyOf(mac)
        if (key in pinned) continue
        val row = heard[key] ?: continue
        val distance = line.rtt?.distanceM ?: continue
        val group = estimateGroupKey(line, placed, useStoredMap)
        row.frames.getOrPut(group) { ArrayList() }.add(
            UsedSample(
                line.seq,
                placed.x,
                placed.y,
                row.bestRssi,
                listOf(UsedRange(line.seq, mac, distance)),
                rangeOnly = true,
                sourceRun = sourceRunOf(line),
            ),
        )
    }
    val estimates = ArrayList<RadioEstimate>()
    for (row in heard.values) {
        var chosen: List<UsedSample>? = null
        var frameKey = ""
        for ((key, samples) in row.frames) {
            val current = chosen
            if (current == null || samples.size > current.size) {
                chosen = samples
                frameKey = key
            }
        }
        val samples = chosen ?: continue
        if (samples.isEmpty()) continue
        estimates += estimateOf(row.bssid, row.ssid, frameKey, samples)
    }
    return filterEstimates(estimates, lines, levelId, query, radios)
}

/** Map coordinates share one group. A sample without them stays on the raw frame key. */
private fun estimateGroupKey(line: RecordedLine, placed: Placed, useStoredMap: Boolean): String {
    if (useStoredMap && line.mapX != null && line.mapY != null) return "map"
    return placed.key
}

/**
 * Positions already in each walk's drawn frame. [current] places the moving walk
 * before the moved test. The returned similarity maps the moving walk onto the reference.
 * Fewer than two anchors leaves the similarity null. Nothing is written.
 */
fun ssidGroupFit(
    reference: List<RecordedLine>,
    moving: List<RecordedLine>,
    referenceLevel: String,
    movingLevel: String,
    referenceQuery: MapQuery,
    movingQuery: MapQuery,
    roles: Map<String, SsidRole>,
    current: Similarity,
    lockScale: Boolean,
    frameFits: Map<FrameFit, Similarity> = emptyMap(),
    anchorFrame: String? = null,
    referenceFits: Map<FrameFit, Similarity> = emptyMap(),
    referenceFrame: String? = null,
    anchorSource: String? = null,
    referenceSource: String? = null,
): SsidGroupFit {
    val ref = referenceRadios(reference, referenceLevel, referenceQuery, referenceFits)
    val movStored = anchorFrame == null && frameFits.isEmpty() && !current.isApplied()
    val mov = northFrameRadios(
        moving,
        movingLevel,
        placedRadios(moving, movingLevel, movingQuery, useStoredMap = movStored),
        rawPose = !movStored,
    )
    val used = HashSet<Int>()
    data class PairRow(
        val ref: PlacedRadio,
        val mov: PlacedRadio,
        val moved: Boolean,
        val radiusM: Double,
        val untested: Boolean,
    )
    val shared = ArrayList<PairRow>()
    for (left in ref) {
        var best = -1
        var bestCount = 0
        for (i in mov.indices) {
            if (i in used) continue
            val count = left.macs.count { it in mov[i].macs }
            if (count > bestCount) {
                bestCount = count
                best = i
            }
        }
        if (best < 0) continue
        used += best
        val right = mov[best]
        val radius = max(left.radiusM, right.radiusM)
        val leftDrawn = if (left.x == null || left.y == null) null else left.x to left.y
        val rightDrawn = drawnPoint(right, frameFits, current, anchorFrame)
        val moved = if (leftDrawn == null || rightDrawn == null) {
            false
        } else {
            hypot(rightDrawn.first - leftDrawn.first, rightDrawn.second - leftDrawn.second) > radius
        }
        val untested = rssiOnlyRadius(left.radiusM) || rssiOnlyRadius(right.radiusM)
        shared += PairRow(left, right, moved, radius, untested)
    }
    val onlyRef = ref.filter { left -> shared.none { it.ref === left } }
    val onlyMov = mov.filterIndexed { index, _ -> index !in used }
    val ssids = LinkedHashSet<String>()
    for (row in ref) ssids += row.ssids
    for (row in mov) ssids += row.ssids
    val reports = ArrayList<SsidGroupReport>()
    for (ssid in ssids) {
        var agree = 0
        var moved = 0
        var added = 0
        var removed = 0
        var untested = 0
        for (pair in shared) {
            val onRef = ssid in pair.ref.ssids
            val onMov = ssid in pair.mov.ssids
            when {
                onRef && onMov && pair.untested -> untested += 1
                onRef && onMov && pair.moved -> moved += 1
                onRef && onMov -> agree += 1
                onRef -> removed += 1
                onMov -> added += 1
            }
        }
        for (row in onlyRef) if (ssid in row.ssids) removed += 1
        for (row in onlyMov) if (ssid in row.ssids) added += 1
        val onlyOne = added + removed
        if (agree == 0 && moved == 0 && onlyOne == 0 && untested == 0) continue
        reports += SsidGroupReport(ssid, agree, moved, onlyOne, added, removed, untested, moved > 0)
    }
    val unchangedPresent = ssids.any { (roles[it] ?: SsidRole.TEST) == SsidRole.UNCHANGED }
    val anchors = ArrayList<AnchorPair>()
    val anchorFrames = ArrayList<String>()
    for (pair in shared) {
        if (pair.moved || pair.untested) continue
        if (anchorFrame != null && pair.mov.frameKey != anchorFrame) continue
        if (anchorSource != null && pair.mov.sourceRun != anchorSource) continue
        if (referenceFrame != null && pair.ref.frameKey != referenceFrame) continue
        if (referenceSource != null && pair.ref.sourceRun != referenceSource) continue
        val sharedRef = if (pair.ref.x == null || pair.ref.y == null) null else pair.ref.x to pair.ref.y
        if (sharedRef == null) continue
        val x1 = sharedRef.first
        val y1 = sharedRef.second
        val x0 = pair.mov.x ?: continue
        val y0 = pair.mov.y ?: continue
        val role = anchorRole(pair.ref.ssids + pair.mov.ssids, roles)
        if (role == SsidRole.EXCLUDE) continue
        // Test radios are the fallback only when no SSID is unchanged.
        if (unchangedPresent && role != SsidRole.UNCHANGED) continue
        val radius = pair.radiusM.coerceAtLeast(0.5)
        anchors += AnchorPair(pair.ref.bssid, x0, y0, x1, y1, 1.0 / (radius * radius), "ap")
        anchorFrames += pair.mov.frameKey ?: ""
    }
    val north = anchorFrames.isNotEmpty() && anchorFrames.all { frame ->
        frame.isNotEmpty() && movingFrameNorthAnchored(moving, movingLevel, frame)
    }
    return SsidGroupFit(fitSimilarity(anchors, lockScale, lockRotation = north), reports)
}

private fun rssiOnlyRadius(radiusM: Double): Boolean = radiusM + 1e-9 >= RSSI_ONLY_MIN_RADIUS_M

/** True when every source of [frameKey] on this level is north-anchored. */
private fun movingFrameNorthAnchored(lines: List<RecordedLine>, levelId: String, frameKey: String): Boolean {
    if (frameKey == "steps" || frameKey == "gps") return true
    val sources = LinkedHashSet<String>()
    for (line in lines) {
        if (line.level != levelId) continue
        if (placeSample(line)?.key == frameKey) sources += sourceRunOf(line)
    }
    if (sources.isEmpty()) return stretchNorthAnchored(lines, "", levelId, frameKey)
    return sources.all { stretchNorthAnchored(lines, it, levelId, frameKey) }
}

/**
 * [this] is the stored drawing. A frame in [fits] is drawn from the raw pose in [raw],
 * including an identity fit. A frame with no fit keeps the stored map point.
 */
fun LevelDrawing.placedByFits(raw: LevelDrawing, fits: Map<FrameFit, Similarity>): LevelDrawing {
    if (fits.isEmpty()) return this
    val rawSamples = raw.samples.associateBy { SourceSeq(it.sourceRun, it.seq) }
    val samples = samples.map { sample ->
        val sim = fits[FrameFit(sample.sourceRun, sample.frameKey)] ?: return@map sample
        val source = rawSamples[SourceSeq(sample.sourceRun, sample.seq)] ?: return@map sample
        val (x, y) = sim.apply(source.x, source.y)
        if (x == sample.x && y == sample.y) sample else sample.copy(x = x, y = y)
    }
    val pins = pins.map { pin ->
        val sim = fits[FrameFit(pin.sourceRun, pin.frameKey)] ?: return@map pin
        val source = raw.pins.firstOrNull {
            it.bssid == pin.bssid && it.frameKey == pin.frameKey && it.sourceRun == pin.sourceRun
        } ?: return@map pin
        val (x, y) = sim.apply(source.x, source.y)
        if (x == pin.x && y == pin.y) pin else pin.copy(x = x, y = y)
    }
    val estimates = estimates.map { estimate ->
        val run = estimate.samples.firstOrNull()?.sourceRun.orEmpty()
        val sim = fits[FrameFit(run, estimate.frameKey)] ?: return@map estimate
        val source = raw.estimates.firstOrNull {
            it.bssid == estimate.bssid && it.frameKey == estimate.frameKey &&
                it.samples.firstOrNull()?.sourceRun.orEmpty() == run
        } ?: return@map estimate
        val moved = source.under(sim)
        moved.copy(
            samples = source.samples.map { sample ->
                val (x, y) = sim.apply(sample.x, sample.y)
                sample.copy(x = x, y = y)
            },
        )
    }
    return copy(samples = samples, pins = pins, estimates = estimates)
}

/** Each stretch uses its own similarity. A frame key with no fit stays where it was placed. */
fun LevelDrawing.underFrames(fits: Map<FrameFit, Similarity>): LevelDrawing {
    if (fits.values.none { it.isApplied() }) return this
    fun moved(source: String, key: String, x: Double, y: Double): Pair<Double, Double> {
        val sim = fits[FrameFit(source, key)] ?: return x to y
        if (!sim.isApplied()) return x to y
        return sim.apply(x, y)
    }
    val samples = samples.map { sample ->
        val (x, y) = moved(sample.sourceRun, sample.frameKey, sample.x, sample.y)
        if (x == sample.x && y == sample.y) sample else sample.copy(x = x, y = y)
    }
    val pins = pins.map { pin ->
        val (x, y) = moved(pin.sourceRun, pin.frameKey, pin.x, pin.y)
        if (x == pin.x && y == pin.y) pin else pin.copy(x = x, y = y)
    }
    val estimates = estimates.map { estimate ->
        val run = estimate.samples.firstOrNull()?.sourceRun.orEmpty()
        val sim = fits[FrameFit(run, estimate.frameKey)]
        if (sim == null || !sim.isApplied()) {
            estimate
        } else {
            val movedEstimate = estimate.under(sim)
            movedEstimate.copy(
                samples = estimate.samples.map { sample ->
                    val (x, y) = sim.apply(sample.x, sample.y)
                    sample.copy(x = x, y = y)
                },
            )
        }
    }
    return copy(samples = samples, pins = pins, estimates = estimates)
}

fun LevelDrawing.under(sim: Similarity): LevelDrawing {
    if (!sim.isApplied()) return this
    val samples = samples.map { sample ->
        val (x, y) = sim.apply(sample.x, sample.y)
        sample.copy(x = x, y = y)
    }
    val pins = pins.map { pin ->
        val (x, y) = sim.apply(pin.x, pin.y)
        pin.copy(x = x, y = y)
    }
    val estimates = estimates.map { estimate -> estimate.under(sim) }
    return copy(samples = samples, pins = pins, estimates = estimates)
}

private fun RadioEstimate.under(sim: Similarity): RadioEstimate {
    val (x2, y2) = sim.apply(x, y)
    return copy(x = x2, y = y2, radiusM = radiusM * abs(sim.scale))
}

private data class PlacedRadio(
    val macs: Set<String>,
    val ssids: Set<String>,
    val bssid: String,
    val x: Double?,
    val y: Double?,
    val radiusM: Double,
    val frameKey: String?,
    val sourceRun: String,
)

/**
 * Drawn position of one radio. [radio] is already in the north frame when it came from a raw pose.
 * An empty [fits] map uses [fallback] only for [fallbackFrame], or for every frame when [fallbackFrame] is null.
 * A frame with no entry keeps that north frame. One similarity is not applied to another frame key.
 */
private fun drawnPoint(
    radio: PlacedRadio,
    fits: Map<FrameFit, Similarity>,
    fallback: Similarity,
    fallbackFrame: String?,
): Pair<Double, Double>? {
    val x = radio.x ?: return null
    val y = radio.y ?: return null
    val sim = when {
        fits.isNotEmpty() -> fits[FrameFit(radio.sourceRun, radio.frameKey ?: "")] ?: Similarity.IDENTITY
        fallbackFrame == null || radio.frameKey == fallbackFrame -> fallback
        else -> Similarity.IDENTITY
    }
    return sim.apply(x, y)
}

/**
 * Stored map points when [fits] is empty.
 * A frame in [fits] is the north frame, then that similarity.
 * A frame with no entry keeps the north frame.
 */
private fun referenceRadios(
    lines: List<RecordedLine>,
    levelId: String,
    query: MapQuery,
    fits: Map<FrameFit, Similarity>,
): List<PlacedRadio> {
    val stored = placedRadios(lines, levelId, query, useStoredMap = true)
    if (fits.isEmpty()) return stored
    val raw = placedRadios(lines, levelId, query, useStoredMap = false)
    return stored.map { radio ->
        val frame = radio.frameKey
        val pose = raw.firstOrNull {
            it.bssid == radio.bssid && it.frameKey == frame && it.sourceRun == radio.sourceRun
        }
        val x = pose?.x
        val y = pose?.y
        if (frame == null || x == null || y == null) return@map radio
        val (nx, ny) = northFrameXY(lines, radio.sourceRun, levelId, frame, x, y)
        val sim = fits[FrameFit(radio.sourceRun, frame)] ?: return@map radio.copy(x = nx, y = ny)
        val (sx, sy) = sim.apply(nx, ny)
        radio.copy(x = sx, y = sy)
    }
}

/** Raw poses move into the north frame. Stored map points are already drawn. */
private fun northFrameRadios(
    lines: List<RecordedLine>,
    levelId: String,
    radios: List<PlacedRadio>,
    rawPose: Boolean,
): List<PlacedRadio> {
    if (!rawPose) return radios
    return radios.map { radio ->
        val x = radio.x
        val y = radio.y
        val frame = radio.frameKey
        if (x == null || y == null || frame == null) return@map radio
        val (nx, ny) = northFrameXY(lines, radio.sourceRun, levelId, frame, x, y)
        if (nx == x && ny == y) radio else radio.copy(x = nx, y = ny)
    }
}

private fun placedRadios(
    lines: List<RecordedLine>,
    levelId: String,
    query: MapQuery,
    useStoredMap: Boolean,
): List<PlacedRadio> {
    val radios = radioIndex(lines)
    data class Acc(val macs: MutableSet<String>, val ssids: MutableSet<String>, var bssid: String)
    val heard = LinkedHashMap<String, Acc>()
    for (line in lines) {
        if (line.type != "scan" || line.level != levelId) continue
        val utc = line.clocks.utcMs
        if (query.fromUtcMs != null && utc < query.fromUtcMs) continue
        if (query.toUtcMs != null && utc > query.toUtcMs) continue
        for (obs in line.bssids.orEmpty()) {
            if (!passes(obs, query)) continue
            val mac = realMac(obs.bssid) ?: continue
            val key = radios.keyOf(mac)
            val row = heard.getOrPut(key) { Acc(radios.macsOf(mac).toMutableSet(), LinkedHashSet(), mac) }
            row.macs += radios.macsOf(mac)
            if (!obs.ssid.isNullOrEmpty()) row.ssids += obs.ssid
        }
    }
    val pins = apPins(lines, levelId, query)
    for (pin in pins) {
        val mac = realMac(pin.bssid) ?: continue
        val key = radios.keyOf(mac)
        heard.getOrPut(key) { Acc(radios.macsOf(mac).toMutableSet(), LinkedHashSet(), mac) }
    }
    val estimates = radioEstimates(lines, levelId, query, pins, useStoredMap)
    val out = ArrayList<PlacedRadio>()
    for ((key, row) in heard) {
        val pin = pins.firstOrNull { realMac(it.bssid)?.let { mac -> radios.keyOf(mac) == key } == true }
        if (pin != null) {
            val keyName = pin.frameKey.takeIf { it.isNotEmpty() }
            out += PlacedRadio(
                row.macs,
                row.ssids,
                realMac(pin.bssid) ?: row.bssid,
                pin.x,
                pin.y,
                PIN_AGREE_M,
                keyName,
                pin.sourceRun,
            )
            continue
        }
        val estimate = estimates.firstOrNull { realMac(it.bssid)?.let { mac -> radios.keyOf(mac) == key } == true }
        if (estimate != null) {
            out += PlacedRadio(
                row.macs,
                row.ssids,
                estimate.bssid,
                estimate.x,
                estimate.y,
                estimate.radiusM,
                estimate.frameKey,
                estimate.samples.firstOrNull()?.sourceRun.orEmpty(),
            )
        } else {
            out += PlacedRadio(row.macs, row.ssids, row.bssid, null, null, PIN_AGREE_M, null, "")
        }
    }
    return out
}

private fun anchorRole(ssids: Set<String>, roles: Map<String, SsidRole>): SsidRole {
    if (ssids.isEmpty()) return SsidRole.EXCLUDE
    val assigned = ssids.map { roles[it] ?: SsidRole.TEST }
    if (assigned.all { it == SsidRole.EXCLUDE }) return SsidRole.EXCLUDE
    if (assigned.any { it == SsidRole.UNCHANGED }) return SsidRole.UNCHANGED
    return SsidRole.TEST
}

private fun estimateOf(bssid: String, ssid: String?, frameKey: String, samples: List<UsedSample>): RadioEstimate {
    val (cx, cy) = weightedCentroid(samples)
    val rssiRadius = max(weightedRms(samples, cx, cy), RSSI_ONLY_MIN_RADIUS_M)
    val stations = rangeStations(samples)
    if (stations.isEmpty()) {
        return RadioEstimate(bssid, ssid, cx, cy, rssiRadius, rssiOnly = true, frameKey, samples)
    }
    val (x, y) = solveRanges(stations, cx, cy)
    val residual = rangeResidual(stations, x, y)
    return RadioEstimate(
        bssid,
        ssid,
        x,
        y,
        max(residual, RTT_MIN_RADIUS_M),
        rssiOnly = false,
        frameKey,
        samples,
    )
}

private fun weightedCentroid(samples: List<UsedSample>): Pair<Double, Double> {
    val body = samples.filter { !it.rangeOnly }.ifEmpty { samples }
    val best = body.maxOf { it.rssi }
    var weightSum = 0.0
    var sx = 0.0
    var sy = 0.0
    for (sample in body) {
        val weight = 10.0.pow((sample.rssi - best) / 10.0)
        weightSum += weight
        sx += weight * sample.x
        sy += weight * sample.y
    }
    if (weightSum <= 0.0) return body[0].x to body[0].y
    return (sx / weightSum) to (sy / weightSum)
}

private fun weightedRms(samples: List<UsedSample>, x: Double, y: Double): Double {
    val body = samples.filter { !it.rangeOnly }.ifEmpty { samples }
    val best = body.maxOf { it.rssi }
    var weightSum = 0.0
    var sum = 0.0
    for (sample in body) {
        val weight = 10.0.pow((sample.rssi - best) / 10.0)
        val dx = sample.x - x
        val dy = sample.y - y
        weightSum += weight
        sum += weight * (dx * dx + dy * dy)
    }
    if (weightSum <= 0.0) return 0.0
    return sqrt(sum / weightSum)
}

private data class Station(val x: Double, val y: Double, val distanceM: Double)

private fun rangeStations(samples: List<UsedSample>): List<Station> {
    val stations = ArrayList<Station>()
    val distances = ArrayList<Double>()
    val counts = ArrayList<Int>()
    for (sample in samples) {
        if (sample.ranges.isEmpty()) continue
        var index = -1
        for (i in stations.indices) {
            if (hypot(stations[i].x - sample.x, stations[i].y - sample.y) < 1e-4) {
                index = i
                break
            }
        }
        val added = sample.ranges.sumOf { it.distanceM }
        if (index < 0) {
            stations += Station(sample.x, sample.y, 0.0)
            distances += added
            counts += sample.ranges.size
        } else {
            distances[index] = distances[index] + added
            counts[index] = counts[index] + sample.ranges.size
        }
    }
    return stations.mapIndexed { i, station ->
        Station(station.x, station.y, distances[i] / counts[i].toDouble())
    }
}

private fun solveRanges(stations: List<Station>, hintX: Double, hintY: Double): Pair<Double, Double> {
    if (stations.size == 1) return oneRange(stations[0], hintX, hintY)
    if (stations.size == 2) {
        val options = circleCuts(stations[0], stations[1])
        if (options.isNotEmpty()) return nearest(options, hintX, hintY)
        return oneRange(stations[0], hintX, hintY)
    }
    val seed = circleCuts(stations[0], stations[1])
    var x = hintX
    var y = hintY
    if (seed.isNotEmpty()) {
        val pick = nearest(seed, hintX, hintY)
        x = pick.first
        y = pick.second
    }
    repeat(40) {
        var a00 = 0.0
        var a01 = 0.0
        var a11 = 0.0
        var b0 = 0.0
        var b1 = 0.0
        for (station in stations) {
            var dx = x - station.x
            var dy = y - station.y
            var dist = hypot(dx, dy)
            if (dist < 1e-3) {
                dx = 1e-3
                dy = 0.0
                dist = 1e-3
            }
            val ux = dx / dist
            val uy = dy / dist
            val err = dist - station.distanceM
            a00 += ux * ux
            a01 += ux * uy
            a11 += uy * uy
            b0 += ux * err
            b1 += uy * err
        }
        val det = a00 * a11 - a01 * a01
        if (abs(det) < 1e-10) return@repeat
        val stepX = (a11 * b0 - a01 * b1) / det
        val stepY = (a00 * b1 - a01 * b0) / det
        x -= stepX
        y -= stepY
        if (hypot(stepX, stepY) < 1e-4) return x to y
    }
    return x to y
}

private fun oneRange(station: Station, hintX: Double, hintY: Double): Pair<Double, Double> {
    var dx = hintX - station.x
    var dy = hintY - station.y
    val len = hypot(dx, dy)
    if (len < 0.25) {
        dx = 1.0
        dy = 0.0
    } else {
        dx /= len
        dy /= len
    }
    return (station.x + dx * station.distanceM) to (station.y + dy * station.distanceM)
}

private fun circleCuts(a: Station, b: Station): List<Pair<Double, Double>> {
    val dx = b.x - a.x
    val dy = b.y - a.y
    val apart = hypot(dx, dy)
    if (apart < 1e-6) return emptyList()
    val reach = (apart * apart + a.distanceM * a.distanceM - b.distanceM * b.distanceM) / (2.0 * apart)
    val height2 = a.distanceM * a.distanceM - reach * reach
    val height = if (height2 <= 0.0) 0.0 else sqrt(height2)
    val px = a.x + reach * dx / apart
    val py = a.y + reach * dy / apart
    val ox = -dy / apart * height
    val oy = dx / apart * height
    if (height == 0.0) return listOf(px to py)
    return listOf((px + ox) to (py + oy), (px - ox) to (py - oy))
}

private fun nearest(options: List<Pair<Double, Double>>, x: Double, y: Double): Pair<Double, Double> {
    var best = options[0]
    var bestD = Double.POSITIVE_INFINITY
    for (option in options) {
        val distance = hypot(option.first - x, option.second - y)
        if (distance < bestD) {
            bestD = distance
            best = option
        }
    }
    return best
}

private fun rangeResidual(stations: List<Station>, x: Double, y: Double): Double {
    var sum = 0.0
    for (station in stations) {
        val err = hypot(x - station.x, y - station.y) - station.distanceM
        sum += err * err
    }
    return sqrt(sum / stations.size.toDouble())
}

/** A stored distance. Status "1" is the range-blank code for a filled fix, including zero. */
private fun filledRttDistance(fix: RttFix?): Double? {
    if (fix == null || !rttFilled(fix.status)) return null
    val distance = fix.distanceM ?: return null
    if (!distance.isFinite() || distance < 0.0) return null
    return distance
}

private fun rttStation(
    line: RecordedLine,
    lines: List<RecordedLine>,
    useStoredMap: Boolean,
    index: PlacementIndex?,
): Placed? {
    if (line.type != "rtt") return null
    if (filledRttDistance(line.rtt) == null) return null
    if (realMac(line.rttBssid) == null) return null
    return if (useStoredMap) drawPlace(line, index, lines) else placeSample(line, lines)
}

private fun rangesByScan(
    lines: List<RecordedLine>,
    radios: RadioGroups,
    useStoredMap: Boolean,
    index: PlacementIndex?,
): Map<SourceSeq, List<UsedRange>> {
    val out = HashMap<SourceSeq, MutableList<UsedRange>>()
    val separate = lines.any { it.type == "rtt" }
    for (line in lines) {
        if (line.type != "rtt") continue
        if (rttStation(line, lines, useStoredMap, index) != null) continue
        val scanSeq = line.scanSeq ?: continue
        val distance = filledRttDistance(line.rtt) ?: continue
        val mac = realMac(line.rttBssid) ?: continue
        out.getOrPut(SourceSeq(sourceRunOf(line), scanSeq)) { ArrayList() }.add(UsedRange(line.seq, mac, distance))
    }
    if (!separate) {
        for (line in lines) {
            if (line.type != "scan") continue
            for (obs in line.bssids.orEmpty()) {
                val distance = filledRttDistance(obs.rtt) ?: continue
                val mac = realMac(obs.bssid) ?: continue
                out.getOrPut(sourceSeqOf(line)) { ArrayList() }.add(UsedRange(line.seq, mac, distance))
            }
        }
    }
    return out
}

private fun filterEstimates(
    estimates: List<RadioEstimate>,
    lines: List<RecordedLine>,
    levelId: String,
    query: MapQuery,
    radios: RadioGroups,
): List<RadioEstimate> {
    val min = query.minSamples ?: return estimates
    if (min <= 0) return estimates
    val counts = passingRadioCounts(lines, levelId, query)
    return estimates.filter { estimate ->
        val mac = realMac(estimate.bssid) ?: return@filter false
        (counts[radios.keyOf(mac)] ?: 0) >= min
    }
}

internal class RadioGroups(
    private val rootOf: Map<String, String>,
    private val members: Map<String, Set<String>>,
) {
    fun keyOf(mac: String): String = rootOf[mac] ?: mac

    fun macsOf(bssid: String): Set<String> {
        val mac = realMac(bssid) ?: return emptySet()
        val key = keyOf(mac)
        return members[key] ?: setOf(mac)
    }
}

internal fun radioIndex(lines: List<RecordedLine>): RadioGroups {
    val parent = HashMap<String, String>()
    fun add(mac: String) {
        if (mac !in parent) parent[mac] = mac
    }
    fun find(mac: String): String {
        var at = mac
        while (parent[at] != at) {
            val next = parent[at] ?: at
            if (next == at) break
            at = next
        }
        val root = at
        var again = mac
        while (again != root) {
            val next = parent[again] ?: root
            parent[again] = root
            if (next == again) break
            again = next
        }
        return root
    }
    fun union(a: String, b: String) {
        val left = find(a)
        val right = find(b)
        if (left == right) return
        if (left < right) parent[right] = left else parent[left] = right
    }
    val byMld = HashMap<String, MutableList<String>>()
    val heard = HashSet<String>()
    for (line in lines) {
        for (obs in line.bssids.orEmpty()) {
            val mac = realMac(obs.bssid) ?: continue
            add(mac)
            heard += mac
            for (profile in obs.mbssid.orEmpty()) {
                val other = realMac(profile.bssid) ?: continue
                add(other)
                union(mac, other)
            }
            val mld = realMac(obs.mld) ?: continue
            byMld.getOrPut(mld) { ArrayList() }.add(mac)
        }
        if (line.type == "mark") {
            val mac = realMac(line.markBssid) ?: continue
            add(mac)
            heard += mac
        }
    }
    for (macs in byMld.values) {
        if (macs.isEmpty()) continue
        for (i in 1 until macs.size) union(macs[0], macs[i])
    }
    for (line in lines) {
        for (obs in line.bssids.orEmpty()) {
            val mac = realMac(obs.bssid) ?: continue
            for (neighbor in obs.rnr.orEmpty()) {
                if (neighbor.colocated != true) continue
                val other = realMac(neighbor.bssid) ?: continue
                if (other !in heard) continue
                union(mac, other)
            }
        }
    }
    val members = HashMap<String, MutableSet<String>>()
    for (mac in parent.keys) {
        members.getOrPut(find(mac)) { HashSet() }.add(mac)
    }
    val roots = HashMap<String, String>()
    for (mac in parent.keys) roots[mac] = find(mac)
    return RadioGroups(roots, members)
}

private fun isTwenty(obs: BssidObs): Boolean = obs.channelWidth.isNullOrBlank() || obs.channelWidth == "20"

private fun pairOverlaps(a: BssidObs, aSpans: List<MhzSpan>, b: BssidObs, bSpans: List<MhzSpan>): Boolean {
    if (isTwenty(a) && isTwenty(b) && bandOfMhz(a.freqMhz) == "2.4" && bandOfMhz(b.freqMhz) == "2.4") {
        val left = channelOfMhz(a.freqMhz)
        val right = channelOfMhz(b.freqMhz)
        if (left != null && right != null) return abs(left - right) <= 4
    }
    return spansOverlap(aSpans, bSpans)
}

private fun spansOverlap(left: List<MhzSpan>, right: List<MhzSpan>): Boolean {
    for (a in left) {
        for (b in right) {
            if (a.lowMhz < b.highMhz && b.lowMhz < a.highMhz) return true
        }
    }
    return false
}

