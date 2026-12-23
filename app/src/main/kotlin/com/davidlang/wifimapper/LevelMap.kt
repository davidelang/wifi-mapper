package com.davidlang.wifimapper

import kotlin.math.hypot

/**
 * One level, drawn from recorded lines. Drawing does not change the walk file.
 * Ground plane is tx/tz. Y is up and is not a map axis.
 * A line is drawn from good_source. No good source is not drawn and no point is guessed.
 * RTT does not place the phone. A stored map point is not the recorded pose.
 * When both map coordinates are present, drawing uses that point.
 */
enum class ShowMode { NONE, SSID, BSSID, STRONGEST, BAND, ALL }

enum class PlaceFrame { CAMERA, STEPS, GPS, MAP }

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

/**
 * Display choices for the open review. An empty SSID, AP, or band list means any value.
 * Those lists live in the bundle. They are not a preference.
 */
data class WalkFilter(
    val ssids: Set<String> = emptySet(),
    val aps: Set<String> = emptySet(),
    val bands: Set<String> = emptySet(),
    val channel: String = "",
    val widths: Set<String> = emptySet(),
    val generations: Set<String> = emptySet(),
    val rssiFrom: String = "",
    val rssiTo: String = "",
    val fromProgress: Int = 0,
    val toProgress: Int = 1000,
    val minSamples: String = "",
    val contention: Boolean = false,
)

val FILTER_WIDTHS = listOf("20", "40", "80", "160", "80+80", "320")
val FILTER_GENERATIONS = listOf("legacy", "11n", "11ac", "11ax", "11ad", "11be")

/** Whole walk when the span is missing or both ends are still at the limits. */
fun spanMillis(span: Pair<Long, Long>?, fromProgress: Int, toProgress: Int): Pair<Long?, Long?> {
    if (span == null) return null to null
    if (fromProgress <= 0 && toProgress >= 1000) return null to null
    val from = lerpSpan(span, fromProgress)
    val to = lerpSpan(span, toProgress)
    return if (from <= to) from to to else to to from
}

fun lerpSpan(span: Pair<Long, Long>, progress: Int): Long {
    val (start, end) = span
    if (end <= start) return start
    return start + (end - start) * progress.coerceIn(0, 1000) / 1000L
}

fun WalkFilter.toMapQuery(
    hiddenSsids: Set<String>,
    hiddenBssids: Set<String>,
    span: Pair<Long, Long>?,
    lines: List<RecordedLine> = emptyList(),
    spacingM: Double = 8.0,
): MapQuery {
    val channelText = channel.trim()
    val channels = when {
        channelText.isEmpty() -> emptySet()
        channelText.toIntOrNull() != null -> setOf(channelText.toInt())
        else -> setOf(Int.MIN_VALUE)
    }
    val (from, to) = spanMillis(span, fromProgress, toProgress)
    val min = minSamples.trim().toIntOrNull()?.takeIf { it > 0 }
    val low = rssiFrom.trim().toIntOrNull()
    val high = rssiTo.trim().toIntOrNull()
    val allowed = if (aps.isEmpty()) {
        emptySet()
    } else {
        val resolved = resolveApBssids(aps, lines, hiddenSsids, hiddenBssids, spacingM)
        if (resolved.isEmpty()) setOf("\u0000") else resolved
    }
    return MapQuery(
        mode = ShowMode.ALL,
        bands = bands,
        channels = channels,
        widths = widths,
        generations = generations,
        rssiMin = low,
        rssiMax = high,
        fromUtcMs = from,
        toUtcMs = to,
        hiddenSsids = hiddenSsids,
        hiddenBssids = hiddenBssids,
        minSamples = min,
        ssids = ssids,
        apBssids = allowed,
    )
}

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
    val minSamples: Int? = null,
    val ssids: Set<String> = emptySet(),
    val apBssids: Set<String> = emptySet(),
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
    val pathOnly: Boolean = false,
    val dashed: Boolean = false,
    val sourceRun: String = "",
    val unanchored: Boolean = false,
)

data class ApPin(
    val x: Double,
    val y: Double,
    val bssid: String,
    val lldp: String?,
    val frameKey: String = "",
    val sourceRun: String = "",
    val otherFloor: Boolean = false,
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

private val FIVE_GHZ_PRIMARIES = intArrayOf(
    36, 40, 44, 48, 52, 56, 60, 64,
    100, 104, 108, 112, 116, 120, 124, 128,
    132, 136, 140, 144, 149, 153, 157, 161,
    165, 169, 173, 177,
)

/** Primary channel from the stored frequency. A frequency that is not a channel center is absent. */
fun channelOfMhz(freqMhz: Int): Int? {
    if (freqMhz == 2484) return 14
    if (freqMhz in 2412..2472 && (freqMhz - 2412) % 5 == 0) {
        val channel = (freqMhz - 2412) / 5 + 1
        if (channel in 1..13) return channel
    }
    if (freqMhz in 5180..5885 && (freqMhz - 5000) % 5 == 0) {
        val channel = (freqMhz - 5000) / 5
        if (FIVE_GHZ_PRIMARIES.any { it == channel }) return channel
    }
    if (freqMhz == 5935) return 2
    if (freqMhz in 5955..7115 && (freqMhz - 5950) % 5 == 0) {
        val channel = (freqMhz - 5950) / 5
        if (channel in 1..233 && channel % 4 == 1) return channel
    }
    return null
}

/**
 * Coverage disk color. Red at -80 dBm, then orange, yellow, and green, to cyan at -30 dBm.
 * This is not [rssiColor]. Compare and contention keep those names.
 */
fun coverageColor(rssi: Int): Int {
    val stops = arrayOf(
        -80 to intArrayOf(0xE5, 0x39, 0x35),
        -68 to intArrayOf(0xFB, 0x8C, 0x00),
        -55 to intArrayOf(0xFD, 0xD8, 0x35),
        -42 to intArrayOf(0x43, 0xA0, 0x47),
        -30 to intArrayOf(0x00, 0xE5, 0xFF),
    )
    if (rssi <= stops.first().first) return packCoverage(stops.first().second)
    if (rssi >= stops.last().first) return packCoverage(stops.last().second)
    for (i in 0 until stops.size - 1) {
        val (lo, from) = stops[i]
        val (hi, to) = stops[i + 1]
        if (rssi > hi) continue
        val span = (hi - lo).toFloat()
        val t = if (span <= 0f) 0f else (rssi - lo) / span
        val rgb = IntArray(3) { channel ->
            (from[channel] + (to[channel] - from[channel]) * t).toInt().coerceIn(0, 255)
        }
        return packCoverage(rgb)
    }
    return packCoverage(stops.last().second)
}

private fun packCoverage(rgb: IntArray): Int {
    return (0xC0 shl 24) or (rgb[0] shl 16) or (rgb[1] shl 8) or rgb[2]
}

/** Disk radius is half the walk spacing, so two samples one spacing apart meet at the edge. */
fun diskRadiusM(spacingM: Double): Float = (spacingM / 2.0).toFloat()

/**
 * Closest pinch, as a multiple of the fit scale.
 * Three blob diameters across the narrower side. Fit stays reachable when the walk is already closer.
 */
fun maxPinchIn(narrowPx: Float, fitPxPerM: Float, spacingM: Double): Float {
    val diameter = spacingM.toFloat()
    if (narrowPx < 2f || !(fitPxPerM > 0f) || !(diameter > 0f)) return 1f
    val across = narrowPx / (fitPxPerM * 3f * diameter)
    return if (across < 1f) 1f else across
}

/**
 * The signal a coverage disk paints. An empty SSID, BSSID, or band does not become [ShowMode.NONE].
 * [ShowMode.NONE] is only the mode a caller asks for.
 */
fun coverageQuery(
    mode: ShowMode,
    ssid: String?,
    bssid: String?,
    band: String?,
    hiddenSsids: Set<String> = emptySet(),
    hiddenBssids: Set<String> = emptySet(),
): MapQuery {
    val hidden = MapQuery(hiddenSsids = hiddenSsids, hiddenBssids = hiddenBssids)
    return when (mode) {
        ShowMode.NONE -> hidden.copy(mode = ShowMode.NONE)
        ShowMode.SSID -> {
            val name = ssid?.trim()?.takeIf { it.isNotEmpty() } ?: return hidden.copy(mode = ShowMode.ALL)
            hidden.copy(mode = ShowMode.SSID, ssid = name)
        }
        ShowMode.BSSID -> {
            val mac = bssid?.trim()?.takeIf { it.isNotEmpty() } ?: return hidden.copy(mode = ShowMode.ALL)
            hidden.copy(mode = ShowMode.BSSID, bssid = mac)
        }
        ShowMode.BAND -> {
            val picked = band?.trim()?.takeIf { it.isNotEmpty() } ?: return hidden.copy(mode = ShowMode.ALL)
            hidden.copy(mode = ShowMode.BAND, bands = setOf(picked))
        }
        else -> hidden.copy(mode = ShowMode.ALL)
    }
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
 * that passes [query] on a scan. Empty SSID, AP, and band lists keep the loudest
 * observation after the other filters. No fresh position adds no sample.
 * [useStoredMap] false keeps the recorded pose so a similarity can move the walk.
 */
fun drawLevel(
    lines: List<RecordedLine>,
    levelId: String,
    query: MapQuery,
    useStoredMap: Boolean = true,
    stored: PlacementIndex? = null,
    /** When true, scan blobs come from mapped pose rows instead of scan records. */
    poseBlobsOnly: Boolean = false,
): LevelDrawing {
    val index = if (!useStoredMap) null else stored ?: placementIndexOf(lines)
    val blobs = ArrayList<MapSample>()
    for (line in lines) {
        if (line.level != levelId) continue
        if (line.type != "scan" && line.type != "mark") continue
        if (line.type == "scan" && poseBlobsOnly) continue
        if (line.unplaced == true) continue
        val utc = line.clocks.utcMs
        if (query.fromUtcMs != null && utc < query.fromUtcMs) continue
        if (query.toUtcMs != null && utc > query.toUtcMs) continue
        val placed = (if (useStoredMap) drawPlace(line, index, lines) else placeSample(line, lines)) ?: continue
        blobs += mapSample(line, placed, query, pathOnly = false)
    }
    return LevelDrawing(blobs, emptyList(), filterPinsBySamples(apPins(lines, levelId, query, index), lines, levelId, query))
}

/** Scans on this level whose radio passes [query]. Coverage blobs are not this count. */
internal fun passingRadioCounts(lines: List<RecordedLine>, levelId: String, query: MapQuery): Map<String, Int> {
    val radios = radioIndex(lines)
    val counts = HashMap<String, Int>()
    for (line in lines) {
        if (line.type != "scan" || line.level != levelId) continue
        val utc = line.clocks.utcMs
        if (query.fromUtcMs != null && utc < query.fromUtcMs) continue
        if (query.toUtcMs != null && utc > query.toUtcMs) continue
        val keys = LinkedHashSet<String>()
        for (obs in line.bssids.orEmpty()) {
            if (!passes(obs, query)) continue
            val mac = realMac(obs.bssid) ?: continue
            keys += radios.keyOf(mac)
        }
        for (key in keys) counts[key] = (counts[key] ?: 0) + 1
    }
    return counts
}

/** North-anchored ARCore points, in the same frame a hand fit solves. Steps and GPS stay as recorded. */
internal fun LevelDrawing.inNorthFrame(lines: List<RecordedLine>, levelId: String): LevelDrawing {
    fun adjust(source: String, frame: String, x: Double, y: Double): Pair<Double, Double> {
        return northFrameXY(lines, source, levelId, frame, x, y)
    }
    val movedSamples = samples.map { sample ->
        val (x, y) = adjust(sample.sourceRun, sample.frameKey, sample.x, sample.y)
        if (x == sample.x && y == sample.y) sample else sample.copy(x = x, y = y)
    }
    val movedPins = pins.map { pin ->
        val (x, y) = adjust(pin.sourceRun, pin.frameKey, pin.x, pin.y)
        if (x == pin.x && y == pin.y) pin else pin.copy(x = x, y = y)
    }
    val movedEstimates = estimates.map { estimate ->
        val source = estimate.samples.firstOrNull()?.sourceRun.orEmpty()
        val (x, y) = adjust(source, estimate.frameKey, estimate.x, estimate.y)
        if (x == estimate.x && y == estimate.y) {
            estimate
        } else {
            estimate.copy(
                x = x,
                y = y,
                samples = estimate.samples.map { sample ->
                    val (sx, sy) = adjust(sample.sourceRun, estimate.frameKey, sample.x, sample.y)
                    if (sx == sample.x && sy == sample.y) sample else sample.copy(x = sx, y = sy)
                },
            )
        }
    }
    return copy(samples = movedSamples, pins = movedPins, estimates = movedEstimates)
}

/**
 * The point the map draws.
 * [venueSim] is applied to the raw pose, the same as [LevelDrawing.under].
 * A hand fit is the compass yaw once, then that stored similarity.
 * A stretch with no fit keeps that north frame while any other fit is present.
 * No fit and no venue similarity keeps [stored].
 */
internal fun posedScreenPoint(
    line: RecordedLine,
    lines: List<RecordedLine>,
    venueSim: Similarity?,
    fits: Map<FrameFit, Similarity>,
    stored: Pair<Double, Double>?,
): Pair<Double, Double>? {
    val raw = placeSample(line)
    if (venueSim != null) {
        if (raw == null) return null
        return venueSim.apply(raw.x, raw.y)
    }
    val north = if (raw == null) null else northFramePoint(lines, line, raw)
    if (north != null && raw != null) {
        val fit = fits[FrameFit(sourceRunOf(line), raw.key)]
        if (fit != null) return fit.apply(north.x, north.y)
        if (fits.isNotEmpty()) return north.x to north.y
    }
    return stored
}

internal fun filterPinsBySamples(
    pins: List<ApPin>,
    lines: List<RecordedLine>,
    levelId: String,
    query: MapQuery,
): List<ApPin> {
    val min = query.minSamples ?: return pins
    if (min <= 0) return pins
    val counts = passingRadioCounts(lines, levelId, query)
    val radios = radioIndex(lines)
    return pins.filter { pin ->
        val mac = realMac(pin.bssid) ?: return@filter false
        (counts[radios.keyOf(mac)] ?: 0) >= min
    }
}

/** A walk circle is painted when a color or an RSSI is present. */
internal fun walkCirclePaints(sample: MapSample): Boolean =
    sample.colorName != null || sample.blobRssi != null

private fun mapSample(line: RecordedLine, placed: Placed, query: MapQuery, pathOnly: Boolean): MapSample {
    val observations = if (line.type == "scan") line.bssids.orEmpty() else emptyList()
    val heard = observations.map { toHeard(it) }.filter { !hiddenAp(it, query) }
    val blob = if (line.type == "scan") loudest(observations, query) else null
    return MapSample(
        seq = line.seq,
        x = placed.x,
        y = placed.y,
        frame = placed.frame,
        frameKey = placed.key,
        utcMs = line.clocks.utcMs,
        blobRssi = blob?.rssi ?: pauseBleRssi(line),
        blobBssid = blob?.bssid,
        heard = heard,
        association = line.association,
        pathOnly = pathOnly,
        dashed = placed.dashed,
        sourceRun = sourceRunOf(line),
        unanchored = placed.unanchored,
    )
}

/** Loudest RSSI on a during-pause Bluetooth advertisement. That RSSI is what the walk circle paints. */
private fun pauseBleRssi(line: RecordedLine): Int? {
    var best: Int? = null
    if (line.type == "ble") {
        for (ad in line.bleAds.orEmpty()) {
            if (ad.duringPause != true) continue
            val current = best
            if (current == null || ad.rssi > current) best = ad.rssi
        }
        return best
    }
    if (line.type != "scan") return null
    for (row in line.rest.orEmpty()) {
        if (row.kind != "ble" || row.duringPause != true) continue
        val rssi = row.rssi ?: continue
        val current = best
        if (current == null || rssi > current) best = rssi
    }
    return best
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

internal data class Placed(
    val x: Double,
    val y: Double,
    val frame: PlaceFrame,
    val key: String,
    val dashed: Boolean = false,
    val unanchored: Boolean = false,
)

/**
 * Both stored map coordinates, or else [placeSample] through the latest placement.
 * The recorded pose is not changed. An unplaced stretch is not drawn once any placement exists.
 */
internal fun drawPlace(
    line: RecordedLine,
    index: PlacementIndex? = null,
    lines: List<RecordedLine>? = null,
): Placed? {
    val x = line.mapX
    val y = line.mapY
    val raw = placeSample(line, lines)
    if (x != null && y != null) {
        val dashed = weakPlacement(line, raw?.key, index)
        val unanchored = stretchUnanchored(line, raw?.key, index)
        if (raw != null) return raw.copy(x = x, y = y, dashed = dashed, unanchored = unanchored)
        return Placed(x, y, PlaceFrame.MAP, "map", dashed, unanchored)
    }
    if (raw == null) return null
    if (index == null) return raw.copy(unanchored = true)
    val placement = index.get(line, raw.key) ?: return raw.copy(unanchored = true)
    if (placement.grade == GRADE_UNPLACED) return null
    val yaw = index.yaw(line, raw.key, placement)
    val (px, py) = applyPlacement(placement, raw.x, raw.y, yaw)
    val unanchored = (placement.into ?: INTO_WALK) != INTO_VENUE
    return Placed(px, py, raw.frame, raw.key, weakDashed(line, raw.key, index, placement), unanchored)
}

/** Same frame key the live pose handoff stores. Kind 1 is ARCore, kind 2 is steps, kind 3 is venue coordinates. */
internal fun livePoseFrame(kind: Double, generation: Double): String? = when (kind) {
    1.0 -> "ar:" + generation.toLong()
    2.0 -> "steps"
    3.0 -> "venue"
    else -> null
}

/**
 * The live phone, in the same coordinates [drawPlace] uses for a sample on that stretch.
 * A missing placement keeps the raw point. An unplaced stretch is not drawn.
 */
internal fun placedPhone(
    x: Double,
    y: Double,
    frame: String,
    run: String,
    level: String,
    index: PlacementIndex?,
): Pair<Double, Double>? {
    if (index == null) return x to y
    val placement = index.at(run, level, frame) ?: return x to y
    if (placement.grade == GRADE_UNPLACED) return null
    val yaw = index.yawAt(run, level, frame, placement)
    return applyPlacement(placement, x, y, yaw)
}

private fun stretchUnanchored(line: RecordedLine, frame: String?, index: PlacementIndex?): Boolean {
    if (frame == null || index == null) return true
    val placement = index.get(line, frame) ?: return true
    return (placement.into ?: INTO_WALK) != INTO_VENUE
}

/** A weak mapped sample is dashed unless [line] is the walk opening stretch. */
internal fun mappedSampleDashed(
    line: RecordedLine?,
    frame: String,
    index: PlacementIndex?,
    placement: StretchPlacement?,
): Boolean {
    if (placement?.grade != GRADE_WEAK) return false
    if (line == null || index == null) return true
    return !index.isOpening(line, frame)
}

/** A weak placement is dashed, except the walk's opening stretch. Strong and solid stay solid. */
private fun weakDashed(
    line: RecordedLine,
    frame: String,
    index: PlacementIndex,
    placement: StretchPlacement,
): Boolean {
    if (placement.grade != GRADE_WEAK) return false
    return !index.isOpening(line, frame)
}

private fun weakPlacement(line: RecordedLine, frame: String?, index: PlacementIndex?): Boolean {
    if (frame == null || index == null) return false
    val placement = index.get(line, frame) ?: return false
    return weakDashed(line, frame, index, placement)
}

/**
 * arcore while TRACKING, else steps while [stepDriftM] is within [stepDriftLimitM],
 * else gps while the fix is inside the accuracy limit, else none.
 */
internal fun goodSource(
    tracking: Boolean,
    hasSteps: Boolean,
    stepDriftM: Double,
    stepDriftLimitM: Double,
    gpsInLimit: Boolean,
): String? {
    if (tracking) return "arcore"
    if (hasSteps && stepDriftM <= stepDriftLimitM) return "steps"
    if (gpsInLimit) return "gps"
    return null
}

internal fun positionFrameKey(line: RecordedLine): String? {
    val loc = line.location ?: return null
    return when (loc.goodSource) {
        "arcore" -> {
            val ar = loc.arcore ?: return null
            if (ar.tracking != "TRACKING") return null
            "ar:" + ar.generation
        }
        "steps" -> if (loc.steps != null) "steps" else null
        "gps" -> when {
            loc.gpsEastM != null && loc.gpsNorthM != null -> "gps"
            loc.gps != null && loc.gps.lat.isFinite() && loc.gps.lon.isFinite() -> "gps"
            else -> null
        }
        else -> null
    }
}

/** good_source picks the coordinates. A stored map point is not used. No good source returns null. */
internal fun placeSample(line: RecordedLine, lines: List<RecordedLine>? = null): Placed? {
    val key = positionFrameKey(line) ?: return null
    val loc = line.location ?: return null
    if (key.startsWith("ar:")) {
        val ar = loc.arcore ?: return null
        return Placed(ar.pose.tx, -ar.pose.tz, PlaceFrame.CAMERA, key)
    }
    if (key == "gps") {
        val east = loc.gpsEastM
        val north = loc.gpsNorthM
        if (east != null && north != null) return Placed(east, north, PlaceFrame.GPS, key)
        val fix = loc.gps ?: return null
        val origin = lines?.let { walkGpsOrigin(it, line.level) } ?: return null
        val (e, n) = localMeters(fix.lat, fix.lon, origin.first, origin.second)
        return Placed(e, n, PlaceFrame.GPS, key)
    }
    val steps = loc.steps ?: return null
    return Placed(steps.x, steps.y, PlaceFrame.STEPS, key)
}

internal data class TrailPlace(val placed: Placed, val snapshot: LocationSnapshot)

/**
 * Camera bracket wins over a steps bracket. The frames are not mixed.
 * A pair more than [WalkConstants.SOURCE_MAX_AGE_NS] apart is not a bracket.
 * [timeUs] outside every same-frame pair returns null.
 */
/** Position lines, plus a GPS record that is only that fix. A pose copied onto a gps line stays off. */
private fun onPositionTrail(line: RecordedLine): Boolean {
    if (line.type == "position") return true
    if (line.type != "gps") return false
    val loc = line.location ?: return false
    return loc.arcore == null && loc.steps == null
}

internal fun trailAt(
    lines: List<RecordedLine>,
    levelId: String,
    timeUs: Long,
    useStoredMap: Boolean,
    index: PlacementIndex? = if (useStoredMap) placementIndexOf(lines) else null,
): TrailPlace? {
    val before = LinkedHashMap<String, RecordedLine>()
    val after = LinkedHashMap<String, RecordedLine>()
    for (line in lines) {
        if (line.level != levelId || !onPositionTrail(line)) continue
        val key = positionFrameKey(line) ?: continue
        val bracket = sourceRunOf(line) + "\u0000" + key
        val mono = line.clocks.monoUs
        val lo = before[bracket]
        if (mono <= timeUs && (lo == null || mono >= lo.clocks.monoUs)) before[bracket] = line
        val hi = after[bracket]
        if (mono >= timeUs && (hi == null || mono <= hi.clocks.monoUs)) after[bracket] = line
    }
    var bestKey: String? = null
    var bestSpan = Long.MAX_VALUE
    var bestCamera = false
    for (bracket in before.keys) {
        val start = before[bracket] ?: continue
        val stop = after[bracket] ?: continue
        val frame = bracket.substringAfter('\u0000')
        val camera = frame.startsWith("ar:")
        val span = stop.clocks.monoUs - start.clocks.monoUs
        if (span > WalkConstants.SOURCE_MAX_AGE_NS / 1_000L) continue
        val better = when {
            bestKey == null -> true
            camera && !bestCamera -> true
            camera == bestCamera && span < bestSpan -> true
            else -> false
        }
        if (better) {
            bestKey = bracket
            bestSpan = span
            bestCamera = camera
        }
    }
    val key = bestKey ?: return null
    val loLine = before[key] ?: return null
    val hiLine = after[key] ?: return null
    val rawLo = placeSample(loLine) ?: return null
    val rawHi = placeSample(hiLine) ?: return null
    val drawnLo = if (useStoredMap) drawPlace(loLine, index) ?: return null else rawLo
    val drawnHi = if (useStoredMap) drawPlace(hiLine, index) ?: return null else rawHi
    val span = (hiLine.clocks.monoUs - loLine.clocks.monoUs).toDouble()
    val t = if (span <= 0.0) 0.0 else ((timeUs - loLine.clocks.monoUs) / span).coerceIn(0.0, 1.0)
    val x = drawnLo.x + (drawnHi.x - drawnLo.x) * t
    val y = drawnLo.y + (drawnHi.y - drawnLo.y) * t
    return TrailPlace(Placed(x, y, rawLo.frame, rawLo.key), between(loLine, hiLine, t, rawLo.key))
}

/** The row sits on the trail at heard_us. A missing bracket does not use the scan's arrival place. */
internal fun observationPlace(
    lines: List<RecordedLine>,
    scan: RecordedLine,
    obs: BssidObs,
    useStoredMap: Boolean,
    index: PlacementIndex? = if (useStoredMap) placementIndexOf(lines) else null,
): Placed? {
    return trailAt(lines, scan.level, obs.heardUs, useStoredMap, index)?.placed
}

private fun between(lo: RecordedLine, hi: RecordedLine, t: Double, key: String): LocationSnapshot {
    if (key.startsWith("ar:")) {
        val a = lo.location!!.arcore!!
        val b = hi.location!!.arcore!!
        val pose = ArPose(
            a.pose.tx + (b.pose.tx - a.pose.tx) * t,
            a.pose.ty + (b.pose.ty - a.pose.ty) * t,
            a.pose.tz + (b.pose.tz - a.pose.tz) * t,
            a.pose.qx,
            a.pose.qy,
            a.pose.qz,
            a.pose.qw,
        )
        return LocationSnapshot(arcore = ArFix("TRACKING", a.generation, pose), goodSource = "arcore")
    }
    if (key == "gps") {
        val aE = lo.location!!.gpsEastM ?: 0.0
        val aN = lo.location!!.gpsNorthM ?: 0.0
        val bE = hi.location!!.gpsEastM ?: aE
        val bN = hi.location!!.gpsNorthM ?: aN
        return LocationSnapshot(
            goodSource = "gps",
            gpsEastM = aE + (bE - aE) * t,
            gpsNorthM = aN + (bN - aN) * t,
        )
    }
    val a = lo.location!!.steps!!
    val b = hi.location!!.steps!!
    return LocationSnapshot(
        steps = a.copy(x = a.x + (b.x - a.x) * t, y = a.y + (b.y - a.y) * t),
        goodSource = "steps",
    )
}

private fun pathsOf(samples: List<MapSample>): List<List<Int>> {
    val paths = ArrayList<List<Int>>()
    var current = ArrayList<Int>()
    var key: String? = null
    var source: String? = null
    for (i in samples.indices) {
        val next = samples[i].frameKey
        val nextSource = samples[i].sourceRun
        if (next != key || nextSource != source) {
            if (current.isNotEmpty()) paths += current
            current = ArrayList()
            key = next
            source = nextSource
        }
        current += i
    }
    if (current.isNotEmpty()) paths += current
    return paths
}

internal fun toHeard(obs: BssidObs) = HeardAp(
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
    if (query.ssids.isNotEmpty()) {
        if (obs.ssid !in query.ssids) return false
    } else if (query.mode == ShowMode.SSID) {
        val want = query.ssid
        if (want.isNullOrEmpty() || obs.ssid != want) return false
    }
    if (query.apBssids.isNotEmpty()) {
        val mac = realMac(obs.bssid) ?: return false
        if (mac !in query.apBssids) return false
    } else if (query.mode == ShowMode.BSSID) {
        val want = query.bssid
        if (want.isNullOrEmpty() || !obs.bssid.equals(want, ignoreCase = true)) return false
    }
    if (query.bands.isNotEmpty() && bandOfMhz(obs.freqMhz) !in query.bands) return false
    if (query.channels.isNotEmpty()) {
        val channel = channelOfMhz(obs.freqMhz) ?: return false
        if (channel !in query.channels) return false
    }
    if (query.widths.isNotEmpty()) {
        val width = obs.channelWidth
        if (width != null && width !in query.widths) return false
    }
    if (query.generations.isNotEmpty()) {
        val generation = obs.standard
        if (generation != null && generation !in query.generations) return false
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
    val baseSpots = base.samples.filter { !it.pathOnly }
    val otherSpots = other.samples.filter { !it.pathOnly }
    for (sample in baseSpots) spots += diffSpot(sample, otherSpots, farM, ownIsBase = true)
    for (sample in otherSpots) spots += diffSpot(sample, baseSpots, farM, ownIsBase = false)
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
 * LLDP text comes from the mark or from an lldp line with the same BSSID on this level.
 * An lldp line that only has mark_seq still fills the mark with that seq.
 * The latest non-blank chassis, port, and system name win.
 * A BSSID on the hidden list, or one heard under a hidden SSID, is left out.
 */
internal fun apPins(
    lines: List<RecordedLine>,
    levelId: String,
    query: MapQuery,
    index: PlacementIndex? = null,
): List<ApPin> {
    val hiddenMacs = macsHiddenOnMap(lines, query.hiddenSsids, query.hiddenBssids)
    val pins = ArrayList<ApPin>()
    for (mark in lines) {
        if (mark.level != levelId || mark.type != "mark") continue
        val bssid = mark.markBssid?.trim()?.takeIf { realMac(it) != null } ?: continue
        val utc = mark.clocks.utcMs
        if (query.fromUtcMs != null && utc < query.fromUtcMs) continue
        if (query.toUtcMs != null && utc > query.toUtcMs) continue
        val placed = drawPlace(mark, index) ?: continue
        val markAt = indexOf(lines, mark)
        var chassis = mark.lldpChassis?.trim()?.takeIf { it.isNotEmpty() }
        var port = mark.lldpPort?.trim()?.takeIf { it.isNotEmpty() }
        var system = mark.lldpSystem?.trim()?.takeIf { it.isNotEmpty() }
        var chassisAt = if (chassis != null) markAt else -1
        var portAt = if (port != null) markAt else -1
        var systemAt = if (system != null) markAt else -1
        for (i in lines.indices) {
            val line = lines[i]
            if (line.type != "lldp") continue
            val bySeq = line.markSeq != null && line.markSeq == mark.seq && sourceRunOf(line) == sourceRunOf(mark)
            val lineMac = realMac(line.markBssid)
            val byBssid = line.level == levelId && lineMac != null && lineMac == realMac(bssid)
            if (!bySeq && !byBssid) continue
            val nextChassis = line.lldpChassis?.trim()?.takeIf { it.isNotEmpty() }
            val nextPort = line.lldpPort?.trim()?.takeIf { it.isNotEmpty() }
            val nextSystem = line.lldpSystem?.trim()?.takeIf { it.isNotEmpty() }
            if (nextChassis != null && i >= chassisAt) {
                chassis = nextChassis
                chassisAt = i
            }
            if (nextPort != null && i >= portAt) {
                port = nextPort
                portAt = i
            }
            if (nextSystem != null && i >= systemAt) {
                system = nextSystem
                systemAt = i
            }
        }
        if (realMac(bssid) in hiddenMacs) continue
        pins += ApPin(placed.x, placed.y, bssid, lldpCaption(chassis, port, system), placed.key, sourceRunOf(mark))
    }
    return pins
}

/** BSSIDs the display filter leaves off the map. An empty hide list hides nothing. */
private fun macsHiddenOnMap(
    lines: List<RecordedLine>,
    hiddenSsids: Set<String>,
    hiddenBssids: Set<String>,
): Set<String> {
    if (hiddenSsids.isEmpty() && hiddenBssids.isEmpty()) return emptySet()
    val macs = HashSet<String>()
    for (hidden in hiddenBssids) realMac(hidden)?.let { macs += it }
    if (hiddenSsids.isEmpty()) return macs
    for (line in lines) {
        for (obs in line.bssids.orEmpty()) {
            val name = obs.ssid
            if (name.isNullOrEmpty() || name !in hiddenSsids) continue
            realMac(obs.bssid)?.let { macs += it }
        }
    }
    return macs
}

private fun indexOf(lines: List<RecordedLine>, line: RecordedLine): Int {
    val at = lines.indexOf(line)
    return if (at < 0) 0 else at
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

internal fun hiddenAp(ap: HeardAp, query: MapQuery): Boolean {
    if (ap.ssid != null && ap.ssid in query.hiddenSsids) return true
    return query.hiddenBssids.any { it.equals(ap.bssid, ignoreCase = true) }
}
