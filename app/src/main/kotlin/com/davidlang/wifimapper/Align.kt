package com.davidlang.wifimapper

import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A similarity maps one walk's placed x/y onto another.
 * It does not rewrite an ARCore pose or a step point.
 * RTT distance is not an input.
 */
data class Similarity(
    val tx: Double = 0.0,
    val ty: Double = 0.0,
    val radians: Double = 0.0,
    val scale: Double = 1.0,
) {
    fun apply(x: Double, y: Double): Pair<Double, Double> {
        val c = cos(radians)
        val s = sin(radians)
        val rx = c * x - s * y
        val ry = s * x + c * y
        return (scale * rx + tx) to (scale * ry + ty)
    }

    fun invertPoint(x: Double, y: Double): Pair<Double, Double> {
        val c = cos(radians)
        val s = sin(radians)
        val px = (x - tx) / scale
        val py = (y - ty) / scale
        return (c * px + s * py) to (-s * px + c * py)
    }

    /** True when this would move a placed point. Identity stores nothing. */
    fun isApplied(): Boolean {
        return abs(tx) > 1e-7 || abs(ty) > 1e-7 || abs(radians) > 1e-9 || abs(scale - 1.0) > 1e-9
    }

    /**
     * Translate by [nudge], and rotate or scale about the world pivot.
     * The pivot stays put when translation is zero.
     */
    fun nudge(nudge: LayerNudge): Similarity {
        val (lx, ly) = invertPoint(nudge.pivotX, nudge.pivotY)
        val scale2 = scale * nudge.dScale
        if (!scale2.isFinite() || scale2 <= 0.0) return this
        val rot2 = radians + nudge.dRadians
        val c = cos(rot2)
        val s = sin(rot2)
        val rx = scale2 * (c * lx - s * ly)
        val ry = scale2 * (s * lx + c * ly)
        val tx2 = nudge.pivotX - rx + nudge.dx
        val ty2 = nudge.pivotY - ry + nudge.dy
        if (!tx2.isFinite() || !ty2.isFinite() || !rot2.isFinite()) return this
        return Similarity(tx2, ty2, rot2, scale2)
    }

    companion object {
        val IDENTITY = Similarity()
    }
}

data class LayerNudge(
    val dx: Double,
    val dy: Double,
    val dRadians: Double,
    val dScale: Double,
    val pivotX: Double,
    val pivotY: Double,
)

data class AnchorPair(
    val label: String,
    val fromX: Double,
    val fromY: Double,
    val toX: Double,
    val toY: Double,
    val weight: Double,
    val kind: String,
)

data class AnchorResidual(val label: String, val meters: Double, val kind: String)

/** A tag outweighs any GPS fix inside the accuracy setting. */
const val TAG_WEIGHT = 1.0e6

private const val EARTH_RADIUS_M = 6378137.0

/** East, north meters from [lat0], [lon0]. Satellite lat/lon only. */
fun localMeters(lat: Double, lon: Double, lat0: Double, lon0: Double): Pair<Double, Double> {
    val north = Math.toRadians(lat - lat0) * EARTH_RADIUS_M
    val east = Math.toRadians(lon - lon0) * EARTH_RADIUS_M * cos(Math.toRadians(lat0))
    return east to north
}

const val DEFAULT_TRUE_NORTH_SIGMA_DEG = 5.0

enum class VenueNorthWinner { NONE, EXPLICIT, GPS, DEFAULT_ZERO }

data class VenueNorthResolution(
    val angleDeg: Double?,
    val sigmaDeg: Double?,
    val winner: VenueNorthWinner,
    val explicitDeg: Double?,
    val explicitSigmaDeg: Double?,
    val gpsDeg: Double?,
    val gpsSigmaDeg: Double?,
    val similarity: Similarity?,
    val originLat: Double?,
    val originLon: Double?,
    val tieCenterX: Double? = null,
    val tieCenterY: Double? = null,
    val tieRowSigmaM: Double? = null,
    val tieResidualM: Double? = null,
)

/**
 * Rotates local true ENU `(east, north)` into venue `(x, y)` using `θ = trueNorthDeg`
 * measured clockwise from true north to venue `+y`: `x = E cos θ - N sin θ`, `y = E sin θ + N cos θ`.
 */
fun enuToVenue(east: Double, north: Double, trueNorthDeg: Double): Pair<Double, Double> {
    val rad = Math.toRadians(trueNorthDeg)
    val c = cos(rad)
    val s = sin(rad)
    return (east * c - north * s) to (east * s + north * c)
}

private fun wrapAngle180(deg: Double): Double {
    var d = deg
    while (d > 180.0) d -= 360.0
    while (d < -180.0) d += 360.0
    return d
}

/**
 * Refits `(scale, tx, ty)` at a fixed rotation angle [radians] using weighted least squares.
 * Returns null when fewer than two valid weighted pairs exist or variance is degenerate.
 */
fun fitSimilarityAtAngle(pairs: List<AnchorPair>, radians: Double, lockScale: Boolean = false): Similarity? {
    val c = cos(radians)
    val s = sin(radians)
    val rotated = pairs.map { row ->
        AnchorPair(
            row.label,
            c * row.fromX - s * row.fromY,
            s * row.fromX + c * row.fromY,
            row.toX,
            row.toY,
            row.weight,
            row.kind,
        )
    }
    val fit = fitSimilarity(rotated, lockScale = lockScale, lockRotation = true) ?: return null
    return Similarity(fit.tx, fit.ty, radians, fit.scale)
}

/**
 * Competes explicit `true_north_deg` (default sigma 5°) against 2+ venue GPS rows' weighted
 * least-squares similarity rotation sigma (`hypot(acc1, acc2)/separation` for 2 rows).
 * Smaller sigma wins; when explicit north wins over 2+ GPS rows, `(scale, tx, ty)` are refit
 * at the winning angle. One GPS row uses `scale = 1` (and `0°` at `5°` sigma when explicit north is absent).
 */
fun resolveVenueNorth(venue: VenueMap): VenueNorthResolution {
    val validGps = venue.gps.filter { it.lat.isFinite() && it.lon.isFinite() && it.x.isFinite() && it.y.isFinite() }
    val explicitDeg = venue.trueNorthDeg?.takeIf { it.isFinite() }
    val explicitSigmaDeg = if (explicitDeg != null) {
        venue.trueNorthSigmaDeg?.takeIf { it.isFinite() && it >= 0.0 } ?: DEFAULT_TRUE_NORTH_SIGMA_DEG
    } else {
        null
    }

    var gpsDeg: Double? = null
    var gpsSigmaDeg: Double? = null
    var gpsSim: Similarity? = null
    val pairs = ArrayList<AnchorPair>(validGps.size)
    val origin = validGps.firstOrNull()
    var tieCenterX: Double? = null
    var tieCenterY: Double? = null
    var tieRowSigmaM: Double? = null

    fun similarityResidualM(sim: Similarity?): Double {
        if (sim == null || pairs.size < 2) return 0.0
        var wsum = 0.0
        var wr2 = 0.0
        for (pair in pairs) {
            val (px, py) = sim.apply(pair.fromX, pair.fromY)
            val dx = px - pair.toX
            val dy = py - pair.toY
            wr2 += pair.weight * (dx * dx + dy * dy)
            wsum += pair.weight
        }
        return if (wsum > 0.0) sqrt(wr2 / wsum) else 0.0
    }

    if (validGps.size == 1 && origin != null) {
        val acc = if (origin.accuracyM.isFinite() && origin.accuracyM > 0.0) origin.accuracyM else 1.0
        tieCenterX = origin.x
        tieCenterY = origin.y
        tieRowSigmaM = acc
    } else if (validGps.size >= 2 && origin != null) {
        var wsum = 0.0
        var mx = 0.0
        var my = 0.0
        var txSum = 0.0
        var tySum = 0.0
        for (row in validGps) {
            val (east, north) = localMeters(row.lat, row.lon, origin.lat, origin.lon)
            val acc = if (row.accuracyM.isFinite() && row.accuracyM > 0.0) row.accuracyM else 1.0
            val w = 1.0 / (acc * acc)
            pairs += AnchorPair("tie", east, north, row.x, row.y, w, "gps")
            wsum += w
            mx += w * east
            my += w * north
            txSum += w * row.x
            tySum += w * row.y
        }
        if (wsum > 0.0) {
            mx /= wsum
            my /= wsum
            tieCenterX = txSum / wsum
            tieCenterY = tySum / wsum
            tieRowSigmaM = 1.0 / sqrt(wsum)
            var sumWDistSq = 0.0
            for (pair in pairs) {
                val dx = pair.fromX - mx
                val dy = pair.fromY - my
                sumWDistSq += pair.weight * (dx * dx + dy * dy)
            }
            val sim = fitSimilarity(pairs, lockScale = false)
            if (sim != null && sumWDistSq > 1e-12) {
                gpsSim = sim
                gpsDeg = wrapAngle180(Math.toDegrees(sim.radians))
                gpsSigmaDeg = Math.toDegrees(1.0 / sqrt(sumWDistSq))
            }
        }
    }

    return when {
        explicitDeg != null && gpsDeg != null && explicitSigmaDeg != null && gpsSigmaDeg != null -> {
            if (explicitSigmaDeg <= gpsSigmaDeg) {
                val rad = Math.toRadians(explicitDeg)
                val refit = fitSimilarityAtAngle(pairs, rad, lockScale = false)
                    ?: origin?.let { Similarity(it.x, it.y, rad, 1.0) }
                VenueNorthResolution(
                    angleDeg = explicitDeg,
                    sigmaDeg = explicitSigmaDeg,
                    winner = VenueNorthWinner.EXPLICIT,
                    explicitDeg = explicitDeg,
                    explicitSigmaDeg = explicitSigmaDeg,
                    gpsDeg = gpsDeg,
                    gpsSigmaDeg = gpsSigmaDeg,
                    similarity = refit,
                    originLat = origin?.lat,
                    originLon = origin?.lon,
                    tieCenterX = tieCenterX,
                    tieCenterY = tieCenterY,
                    tieRowSigmaM = tieRowSigmaM,
                    tieResidualM = similarityResidualM(refit),
                )
            } else {
                VenueNorthResolution(
                    angleDeg = gpsDeg,
                    sigmaDeg = gpsSigmaDeg,
                    winner = VenueNorthWinner.GPS,
                    explicitDeg = explicitDeg,
                    explicitSigmaDeg = explicitSigmaDeg,
                    gpsDeg = gpsDeg,
                    gpsSigmaDeg = gpsSigmaDeg,
                    similarity = gpsSim,
                    originLat = origin?.lat,
                    originLon = origin?.lon,
                    tieCenterX = tieCenterX,
                    tieCenterY = tieCenterY,
                    tieRowSigmaM = tieRowSigmaM,
                    tieResidualM = similarityResidualM(gpsSim),
                )
            }
        }
        explicitDeg != null && explicitSigmaDeg != null -> {
            val rad = Math.toRadians(explicitDeg)
            val sim = origin?.let { Similarity(it.x, it.y, rad, 1.0) }
            VenueNorthResolution(
                angleDeg = explicitDeg,
                sigmaDeg = explicitSigmaDeg,
                winner = VenueNorthWinner.EXPLICIT,
                explicitDeg = explicitDeg,
                explicitSigmaDeg = explicitSigmaDeg,
                gpsDeg = null,
                gpsSigmaDeg = null,
                similarity = sim,
                originLat = origin?.lat,
                originLon = origin?.lon,
                tieCenterX = tieCenterX,
                tieCenterY = tieCenterY,
                tieRowSigmaM = tieRowSigmaM,
                tieResidualM = if (sim != null) similarityResidualM(sim) else null,
            )
        }
        gpsDeg != null && gpsSigmaDeg != null -> {
            VenueNorthResolution(
                angleDeg = gpsDeg,
                sigmaDeg = gpsSigmaDeg,
                winner = VenueNorthWinner.GPS,
                explicitDeg = null,
                explicitSigmaDeg = null,
                gpsDeg = gpsDeg,
                gpsSigmaDeg = gpsSigmaDeg,
                similarity = gpsSim,
                originLat = origin?.lat,
                originLon = origin?.lon,
                tieCenterX = tieCenterX,
                tieCenterY = tieCenterY,
                tieRowSigmaM = tieRowSigmaM,
                tieResidualM = similarityResidualM(gpsSim),
            )
        }
        origin != null -> {
            val sim = Similarity(origin.x, origin.y, 0.0, 1.0)
            VenueNorthResolution(
                angleDeg = 0.0,
                sigmaDeg = DEFAULT_TRUE_NORTH_SIGMA_DEG,
                winner = VenueNorthWinner.DEFAULT_ZERO,
                explicitDeg = null,
                explicitSigmaDeg = null,
                gpsDeg = null,
                gpsSigmaDeg = null,
                similarity = sim,
                originLat = origin.lat,
                originLon = origin.lon,
                tieCenterX = tieCenterX,
                tieCenterY = tieCenterY,
                tieRowSigmaM = tieRowSigmaM,
                tieResidualM = similarityResidualM(sim),
            )
        }
        else -> VenueNorthResolution(
            angleDeg = null,
            sigmaDeg = null,
            winner = VenueNorthWinner.NONE,
            explicitDeg = null,
            explicitSigmaDeg = null,
            gpsDeg = null,
            gpsSigmaDeg = null,
            similarity = null,
            originLat = null,
            originLon = null,
        )
    }
}

/** Venue x/y for one lat/lon using [resolveVenueNorth] (competing explicit north vs GPS similarity). */
internal fun venueTiePoint(lat: Double, lon: Double, venue: VenueMap): Pair<Double, Double>? {
    if (!lat.isFinite() || !lon.isFinite()) return null
    val resolved = resolveVenueNorth(venue)
    val sim = resolved.similarity ?: return null
    val oLat = resolved.originLat ?: return null
    val oLon = resolved.originLon ?: return null
    val (east, north) = localMeters(lat, lon, oLat, oLon)
    return sim.apply(east, north)
}

/**
 * Venue x/y for one lat/lon through the venue GPS rows.
 * One row is a translation from that row. More rows are one similarity on [localMeters].
 * No row is no tie. A radio is not a tie.
 */
internal fun venueTiePoint(lat: Double, lon: Double, gps: List<VenueGps>): Pair<Double, Double>? {
    if (gps.isEmpty() || !lat.isFinite() || !lon.isFinite()) return null
    return venueTiePoint(lat, lon, VenueMap(emptyList(), emptyList(), gps))
}

/** The level's stored GPS origin, or the first fix when an older file omitted it. */
internal fun walkGpsOrigin(lines: List<RecordedLine>, levelId: String): Pair<Double, Double>? {
    for (line in lines) {
        if (line.type != "level" || line.level != levelId) continue
        val lat = line.gpsOriginLat
        val lon = line.gpsOriginLon
        if (lat != null && lon != null && lat.isFinite() && lon.isFinite()) return lat to lon
    }
    for (line in lines) {
        if (line.level != levelId) continue
        val gps = line.location?.gps ?: continue
        if (!gps.lat.isFinite() || !gps.lon.isFinite()) continue
        return gps.lat to gps.lon
    }
    return null
}

/**
 * Scale starts at 1 when every placed stretch on both walks is ARCore.
 * A steps stretch on either walk leaves scale free. The step length is assumed.
 */
fun scaleStartsLocked(reference: List<PlaceFrame>, moving: List<PlaceFrame>): Boolean {
    if (reference.isEmpty() || moving.isEmpty()) return false
    return reference.none { it == PlaceFrame.STEPS } && moving.none { it == PlaceFrame.STEPS }
}

fun placedFrames(lines: List<RecordedLine>, levelId: String): List<PlaceFrame> {
    val frames = ArrayList<PlaceFrame>()
    for (line in lines) {
        if (line.level != levelId) continue
        val placed = placeSample(line) ?: continue
        frames += placed.frame
    }
    return frames
}

/** Latest scan, strongest first, one row per BSSID. */
fun heardForMark(observations: List<BssidObs>): List<BssidObs> {
    val best = LinkedHashMap<String, BssidObs>()
    for (obs in observations.sortedByDescending { it.rssi }) {
        val key = obs.bssid.lowercase()
        if (key !in best) best[key] = obs
    }
    return best.values.toList()
}

/** Loudest row whose BSSID is not the redacted address. */
fun apForMark(observations: List<BssidObs>): BssidObs? {
    return heardForMark(observations).firstOrNull { realMac(it.bssid) != null }
}

fun realMac(raw: String?): String? {
    val key = raw?.trim()?.lowercase() ?: return null
    if (key.isEmpty() || key == REDACTED_BSSID) return null
    return key
}

private val BLE_MAC = Regex("^[0-9a-f]{2}(:[0-9a-f]{2}){5}$")

/** Lowercased 6-byte MAC. The redacted address and any other text are ignored. */
fun bleDeviceMac(raw: String?): String? {
    val key = realMac(raw) ?: return null
    if (!BLE_MAC.matches(key)) return null
    return key
}

/** Venue addresses the walk scan may filter on, in file order, without duplicates. */
fun bleAllowMacs(addresses: Iterable<String>): List<String> {
    val out = ArrayList<String>()
    val seen = HashSet<String>()
    for (raw in addresses) {
        val mac = bleDeviceMac(raw) ?: continue
        if (seen.add(mac)) out += mac
    }
    return out
}

/** An empty allowlist keeps every address. A list drops anything that is not on it. */
fun keptBleAddress(address: String, allow: Set<String>): Boolean {
    if (allow.isEmpty()) return true
    val mac = bleDeviceMac(address) ?: return false
    return mac in allow
}

/**
 * The anchor BSSID, each multiple-BSSID profile on that row, and any other
 * latest-scan row that shares its non-empty MLD address. The redacted address is not a device.
 */
fun deviceBssids(anchor: BssidObs, scan: List<BssidObs>): Set<String> {
    val ids = LinkedHashSet<String>()
    realMac(anchor.bssid)?.let { ids += it }
    anchor.mbssid.orEmpty().forEach { profile -> realMac(profile.bssid)?.let { ids += it } }
    val mld = realMac(anchor.mld)
    if (mld != null) {
        for (row in scan) {
            if (realMac(row.mld) == mld) realMac(row.bssid)?.let { ids += it }
        }
    }
    return ids
}

fun alreadyOnDevice(association: Association, device: Set<String>): Boolean {
    if (!association.associated) return false
    val bssid = realMac(association.bssid) ?: return false
    return bssid in device
}

enum class OpenJoin { OPEN, OWE }

/** Open or OWE from the capability string. A passphrase or enterprise network is neither. */
fun openJoinKind(capabilities: String?): OpenJoin? {
    if (capabilities.isNullOrBlank()) return null
    val caps = capabilities.uppercase()
    val locked = listOf("WEP", "PSK", "SAE", "EAP", "WPA", "WAPI").any { caps.contains(it) }
    val owe = caps.contains("OWE")
    if (owe && !locked) return OpenJoin.OWE
    if (owe || locked) return null
    if (caps.contains("RSN") || caps.contains("CCMP") || caps.contains("TKIP")) return null
    return OpenJoin.OPEN
}

data class JoinTarget(val ssid: String, val bssid: String, val owe: Boolean)

/** The anchor SSID when it is open or OWE, otherwise the strongest other open or OWE SSID on that device. */
fun joinTarget(anchor: BssidObs, scan: List<BssidObs>): JoinTarget? {
    val device = deviceBssids(anchor, scan)
    fun targetOf(row: BssidObs): JoinTarget? {
        val bssid = realMac(row.bssid) ?: return null
        if (bssid !in device) return null
        val ssid = row.ssid?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val kind = openJoinKind(row.capabilities) ?: return null
        return JoinTarget(ssid, bssid, kind == OpenJoin.OWE)
    }
    targetOf(anchor)?.let { return it }
    for (row in heardForMark(scan)) {
        if (realMac(row.bssid) == realMac(anchor.bssid)) continue
        targetOf(row)?.let { return it }
    }
    return null
}

/** Null when the phone is already on that device, or when no open or OWE SSID is on it. */
fun openJoin(anchor: BssidObs, scan: List<BssidObs>, association: Association): JoinTarget? {
    if (alreadyOnDevice(association, deviceBssids(anchor, scan))) return null
    return joinTarget(anchor, scan)
}

/**
 * Same mark text in both runs is one place. The first placed mark of that text wins.
 * A blank label is not an anchor. Zero marks is an empty list.
 */
fun tagAnchors(
    reference: List<RecordedLine>,
    moving: List<RecordedLine>,
    referenceLevel: String,
    movingLevel: String,
    movingFrame: String? = null,
    referenceFrame: String? = null,
    movingSource: String? = null,
    referenceSource: String? = null,
): List<AnchorPair> {
    val to = firstMarks(reference, referenceLevel, referenceFrame, referenceSource, onMap = true, placementIndexOf(reference))
    val from = firstMarks(moving, movingLevel, movingFrame, movingSource, onMap = false, null)
    val pairs = ArrayList<AnchorPair>()
    val matchedTo = HashSet<TagMarkPlaced>()
    val matchedFrom = HashSet<TagMarkPlaced>()

    for (src in from) {
        if (src.label.isEmpty()) continue
        val dst = to.firstOrNull { it !in matchedTo && it.label.isNotEmpty() && it.label == src.label } ?: continue
        pairs += AnchorPair(src.label, src.placed.x, src.placed.y, dst.placed.x, dst.placed.y, TAG_WEIGHT, "tag")
        matchedFrom += src
        matchedTo += dst
    }

    for (src in from) {
        if (src in matchedFrom || src.uid == null) continue
        val dst = to.firstOrNull { it !in matchedTo && it.uid != null && it.uid == src.uid } ?: continue
        val tagId = src.label.ifEmpty { "nfc:${src.uid}" }
        pairs += AnchorPair(tagId, src.placed.x, src.placed.y, dst.placed.x, dst.placed.y, TAG_WEIGHT, "tag")
        matchedFrom += src
        matchedTo += dst
    }
    return pairs
}

/**
 * A GPS fix anchors only when this sample stored a fresh satellite position
 * and its horizontal accuracy is within [limitM]. A worse fix is left out.
 * Network, fused, and RTT are not anchors. No qualifying fix returns an empty list.
 */
fun gpsAnchors(
    reference: List<RecordedLine>,
    moving: List<RecordedLine>,
    referenceLevel: String,
    movingLevel: String,
    limitM: Double,
    movingFrame: String? = null,
    referenceFrame: String? = null,
    movingSource: String? = null,
    referenceSource: String? = null,
): List<AnchorPair> {
    if (limitM <= 0.0) return emptyList()
    val refPts = gpsPlaced(reference, referenceLevel, limitM, referenceFrame, referenceSource, onMap = true, placementIndexOf(reference))
    val movPts = gpsPlaced(moving, movingLevel, limitM, movingFrame, movingSource, onMap = false, null)
    if (refPts.size < 2 || movPts.isEmpty()) return emptyList()
    val origin = refPts[0].fix
    val framePairs = refPts.map { point ->
        val (east, north) = localMeters(point.fix.lat, point.fix.lon, origin.lat, origin.lon)
        val acc = point.fix.accuracyM ?: return emptyList()
        AnchorPair("gps", point.x, point.y, east, north, 1.0 / (acc * acc), "gps")
    }
    val lock = refPts.none { it.frame == PlaceFrame.STEPS }
    val ontoReference = fitSimilarity(framePairs, lock) ?: return emptyList()
    return movPts.map { point ->
        val (east, north) = localMeters(point.fix.lat, point.fix.lon, origin.lat, origin.lon)
        val (x, y) = ontoReference.invertPoint(east, north)
        val acc = point.fix.accuracyM ?: 1.0
        AnchorPair("GPS", point.x, point.y, x, y, 1.0 / (acc * acc), "gps")
    }
}

/**
 * Null when fewer than two anchors can determine the free parameters.
 * [lockRotation] solves translation and scale only and stores radians 0.
 */
fun fitSimilarity(pairs: List<AnchorPair>, lockScale: Boolean, lockRotation: Boolean = false): Similarity? {
    val rows = pairs.filter { it.weight > 0.0 && it.weight.isFinite() }
    if (rows.size < 2) return null
    var wsum = 0.0
    var sx = 0.0
    var sy = 0.0
    var dx = 0.0
    var dy = 0.0
    for (row in rows) {
        wsum += row.weight
        sx += row.weight * row.fromX
        sy += row.weight * row.fromY
        dx += row.weight * row.toX
        dy += row.weight * row.toY
    }
    if (wsum <= 0.0) return null
    val mx = sx / wsum
    val my = sy / wsum
    val nx = dx / wsum
    val ny = dy / wsum
    var c00 = 0.0
    var c01 = 0.0
    var c10 = 0.0
    var c11 = 0.0
    var varFrom = 0.0
    for (row in rows) {
        val fx = row.fromX - mx
        val fy = row.fromY - my
        val tx = row.toX - nx
        val ty = row.toY - ny
        val w = row.weight
        c00 += w * tx * fx
        c01 += w * tx * fy
        c10 += w * ty * fx
        c11 += w * ty * fy
        varFrom += w * (fx * fx + fy * fy)
    }
    c00 /= wsum
    c01 /= wsum
    c10 /= wsum
    c11 /= wsum
    varFrom /= wsum
    if (varFrom < 1e-12) return null
    if (lockRotation) {
        val scale = if (lockScale) {
            1.0
        } else {
            val dot = c00 + c11
            if (dot <= 0.0) 1.0 else dot / varFrom
        }
        return Similarity(nx - scale * mx, ny - scale * my, 0.0, scale)
    }
    val svd = svd2(c00, c01, c10, c11)
    val detU = svd.u00 * svd.u11 - svd.u01 * svd.u10
    val detV = svd.v00 * svd.v11 - svd.v01 * svd.v10
    val reflect = if (detU * detV < 0.0) -1.0 else 1.0
    val m00 = svd.v00
    val m01 = svd.v10
    val m10 = reflect * svd.v01
    val m11 = reflect * svd.v11
    val r00 = svd.u00 * m00 + svd.u01 * m10
    val r01 = svd.u00 * m01 + svd.u01 * m11
    val r10 = svd.u10 * m00 + svd.u11 * m10
    val r11 = svd.u10 * m01 + svd.u11 * m11
    val scale = if (lockScale) {
        1.0
    } else {
        val trace = svd.s0 + reflect * svd.s1
        if (trace <= 0.0) 1.0 else trace / varFrom
    }
    val rx = r00 * mx + r01 * my
    val ry = r10 * mx + r11 * my
    val radians = atan2(r10, r00)
    return Similarity(nx - scale * rx, ny - scale * ry, radians, scale)
}

fun anchorResiduals(pairs: List<AnchorPair>, sim: Similarity): List<AnchorResidual> {
    return pairs.map { pair ->
        val (x, y) = sim.apply(pair.fromX, pair.fromY)
        AnchorResidual(pair.label, hypot(x - pair.toX, y - pair.toY), pair.kind)
    }
}

/** Every tag, then the worst few GPS rows. A bad label stays on the list. */
fun residualsToShow(all: List<AnchorResidual>): List<AnchorResidual> {
    val tags = all.filter { it.kind == "tag" }.sortedByDescending { it.meters }
    val gps = all.filter { it.kind != "tag" }.sortedByDescending { it.meters }.take(4)
    return tags + gps
}

/**
 * Image pixel space has its origin at the bottom-left, x to the right, y up.
 * The first pin is that corner. The second is the bottom-right corner.
 * The third, when present, is the top-left corner.
 */
fun fitImageToPins(widthPx: Int, heightPx: Int, pins: List<Pair<Double, Double>>): Similarity? {
    if (widthPx <= 0 || heightPx <= 0 || pins.size < 2) return null
    val pairs = ArrayList<AnchorPair>()
    pairs += AnchorPair("pin", 0.0, 0.0, pins[0].first, pins[0].second, 1.0, "pin")
    pairs += AnchorPair("pin", widthPx.toDouble(), 0.0, pins[1].first, pins[1].second, 1.0, "pin")
    if (pins.size >= 3) {
        pairs += AnchorPair("pin", 0.0, heightPx.toDouble(), pins[2].first, pins[2].second, 1.0, "pin")
    }
    return fitSimilarity(pairs, lockScale = false)
}

/** A floor image whose width starts at about 20 meters, until pins or a gesture move it. */
fun initialImageSimilarity(widthPx: Int): Similarity {
    if (widthPx <= 0) return Similarity.IDENTITY
    return Similarity(0.0, 0.0, 0.0, 20.0 / widthPx)
}

/**
 * Placed points after [sim], keyed by sequence. Identity returns nothing.
 * [frameKey] limits the result to that stretch. One similarity is not applied to another frame key.
 * The caller does not replace the recorded pose.
 */
fun transformedMapPoints(
    lines: List<RecordedLine>,
    levelId: String,
    sim: Similarity,
    frameKey: String? = null,
    sourceRun: String? = null,
): Map<SourceSeq, Pair<Double, Double>> {
    if (!sim.isApplied()) return emptyMap()
    val out = LinkedHashMap<SourceSeq, Pair<Double, Double>>()
    for (line in lines) {
        if (line.level != levelId) continue
        val placed = placeSample(line) ?: continue
        if (frameKey != null && placed.key != frameKey) continue
        if (sourceRun != null && sourceRunOf(line) != sourceRun) continue
        val point = northFramePoint(lines, line, placed)
        out[sourceSeqOf(line)] = sim.apply(point.x, point.y)
    }
    return out
}

/**
 * Writes `map_x` and `map_y` on the lines whose sequence is in [updates].
 * Every other line is copied unchanged. An empty update returns [text].
 */
fun applyMapPoints(text: String, updates: Map<SourceSeq, Pair<Double, Double>>): String {
    if (updates.isEmpty()) return text
    val rows = text.split('\n')
    val out = ArrayList<String>(rows.size)
    for (row in rows) {
        if (row.isBlank()) {
            out += row
            continue
        }
        val obj = try {
            JSONObject(row)
        } catch (_: Exception) {
            out += row
            continue
        }
        if (!obj.has("seq") || obj.isNull("seq")) {
            out += row
            continue
        }
        val source = obj.optStringOrNull("source_run")?.takeIf { it.isNotEmpty() } ?: obj.optString("run", "")
        val point = updates[SourceSeq(source, obj.getInt("seq"))]
        if (point == null) {
            out += row
        } else {
            obj.put("map_x", point.first)
            obj.put("map_y", point.second)
            out += obj.toString()
        }
    }
    return out.joinToString("\n")
}

enum class FrameRole { FIRST, MOVING, MAPPED }

/** The source walk, the level, and the frame key. An ARCore generation, steps, or GPS. */
data class StretchKey(val sourceRun: String, val levelId: String, val frameKey: String)

data class CombinePart(
    val text: String,
    val role: FrameRole,
    val fits: Map<StretchKey, Similarity> = emptyMap(),
    val records: List<RecordedLine>? = null,
)

private fun CombinePart.decoded(): List<RecordedLine> = records.orEmpty()

/** Positioned stretches in file order. A record with no placeable pose is not a stretch. */
fun positionedStretches(lines: List<RecordedLine>): List<StretchKey> {
    val out = LinkedHashSet<StretchKey>()
    for (line in lines) {
        val placed = placeSample(line) ?: continue
        out += StretchKey(sourceRunOf(line), line.level, placed.key)
    }
    return out.toList()
}

/** The first positioned stretch on [levelId]. That stretch is the base frame. */
fun baseStretch(lines: List<RecordedLine>, levelId: String): StretchKey? {
    for (line in lines) {
        if (line.level != levelId) continue
        val placed = placeSample(line) ?: continue
        return StretchKey(sourceRunOf(line), line.level, placed.key)
    }
    return null
}

/** The first walk's frame key for [levelId]. */
fun baseFrameKey(lines: List<RecordedLine>, levelId: String): String? = baseStretch(lines, levelId)?.frameKey

/**
 * Steps and GPS are already north. An ARCore generation is north-anchored when this
 * source has a compass heading for that generation, on a segment entry or an in-memory alignment.
 */
fun stretchNorthAnchored(
    lines: List<RecordedLine>,
    sourceRun: String,
    levelId: String,
    frameKey: String,
): Boolean {
    if (frameKey == "steps" || frameKey == "gps") return true
    if (!frameKey.startsWith("ar:")) return false
    val generation = frameKey.removePrefix("ar:").toIntOrNull() ?: return false
    return compassOffset(lines, sourceRun, levelId, generation) != null
}

/** The stored compass offset. Declination is not added. Null when this stretch is not north-anchored. */
fun anchorYawRadians(
    lines: List<RecordedLine>,
    sourceRun: String,
    levelId: String,
    frameKey: String,
): Double? {
    if (frameKey == "steps" || frameKey == "gps") return 0.0
    if (!frameKey.startsWith("ar:")) return null
    val generation = frameKey.removePrefix("ar:").toIntOrNull() ?: return null
    return compassOffset(lines, sourceRun, levelId, generation)
}

private fun compassOffset(lines: List<RecordedLine>, sourceRun: String, levelId: String, generation: Int): Double? {
    for (line in lines) {
        if (sourceRunOf(line) != sourceRun || line.level != levelId) continue
        val align = line.northAlignment
        if (align?.generation == generation && align.heading?.isFinite() == true) return align.heading
        if (line.type != "segment") continue
        val compass = line.segmentEntries?.getOrNull(1) ?: continue
        val heading = compass.heading ?: compass.azimuth ?: continue
        if (!heading.isFinite()) continue
        val id = compass.generation ?: line.segmentId
        if (id == generation) return heading
    }
    return null
}

/** Degrees east of magnetic north, from a pose on this level. Missing or non-finite stays null, not zero. */
internal fun finiteDeclinationDeg(lines: List<RecordedLine>, sourceRun: String, levelId: String): Double? {
    for (line in lines) {
        if (line.level != levelId || sourceRunOf(line) != sourceRun) continue
        val deg = line.location?.declinationDeg ?: continue
        if (deg.isFinite()) return deg
    }
    return null
}

/**
 * Phone top (+Y of the Android sensor frame) in an ARCore session.
 * [yaw] is clockwise from session -Z, the same sense as [arcoreYawRadians]. [up] is the session-up component.
 */
internal fun phoneTopInSession(qx: Double, qy: Double, qz: Double, qw: Double): Pair<Double, Double>? {
    val n2 = qx * qx + qy * qy + qz * qz + qw * qw
    if (!n2.isFinite() || n2 <= 0.0) return null
    val n = sqrt(n2)
    val x = qx / n
    val y = qy / n
    val z = qz / n
    val w = qw / n
    val wx = 2.0 * (x * y - w * z)
    val wy = 1.0 - 2.0 * (x * x + z * z)
    val wz = 2.0 * (y * z + w * x)
    if (!wx.isFinite() || !wy.isFinite() || !wz.isFinite()) return null
    val yaw = atan2(wx, -wz)
    if (!yaw.isFinite()) return null
    return yaw to wy
}

/** Steps and GPS as recorded. A north-anchored ARCore point after the compass yaw. Otherwise the raw pose. */
internal fun northFramePoint(lines: List<RecordedLine>, line: RecordedLine, raw: Placed): Placed {
    val (x, y) = northFrameXY(lines, sourceRunOf(line), line.level, raw.key, raw.x, raw.y)
    if (x == raw.x && y == raw.y) return raw
    return raw.copy(x = x, y = y)
}

/** One compass yaw. Steps, GPS, and a stretch that is not north-anchored stay put. */
internal fun northFrameXY(
    lines: List<RecordedLine>,
    sourceRun: String,
    levelId: String,
    frameKey: String,
    x: Double,
    y: Double,
): Pair<Double, Double> {
    val yaw = anchorYawRadians(lines, sourceRun, levelId, frameKey) ?: return x to y
    if (yaw == 0.0 || frameKey == "steps" || frameKey == "gps") return x to y
    return Similarity(radians = yaw).apply(x, y)
}

/** Tag and GPS anchors for one stretch. A north-anchored stretch solves translation and scale only. */
fun fitMovingStretch(
    reference: List<RecordedLine>,
    moving: List<RecordedLine>,
    levelId: String,
    movingSource: String,
    movingFrame: String,
    referenceSource: String?,
    referenceFrame: String?,
    lockScale: Boolean,
    gpsLimitM: Double,
): Similarity? {
    val pairs = tagAnchors(
        reference,
        moving,
        levelId,
        levelId,
        movingFrame,
        referenceFrame,
        movingSource,
        referenceSource,
    ) + gpsAnchors(
        reference,
        moving,
        levelId,
        levelId,
        gpsLimitM,
        movingFrame,
        referenceFrame,
        movingSource,
        referenceSource,
    )
    val north = stretchNorthAnchored(moving, movingSource, levelId, movingFrame)
    return fitSimilarity(pairs, lockScale, lockRotation = north)
}

/** A north-anchored stretch ignores a rotation nudge. Pan and pinch still apply. */
fun rotationHeldNudge(nudge: LayerNudge, northAnchored: Boolean): LayerNudge {
    if (!northAnchored || nudge.dRadians == 0.0) return nudge
    return nudge.copy(dRadians = 0.0)
}

/** A typed degree value does not rotate a north-anchored stretch. */
fun typedStretchSimilarity(
    tx: Double,
    ty: Double,
    degrees: Double,
    scale: Double,
    northAnchored: Boolean,
): Similarity {
    val radians = if (northAnchored) 0.0 else Math.toRadians(degrees)
    return Similarity(tx, ty, radians, scale)
}

fun rotationStaysNote(northAnchored: Boolean): String {
    return if (northAnchored) S("Rotation stays 0.") else ""
}

/**
 * True when every positioned stretch is in the first walk's frame.
 * The first walk's own base frame on a level needs no fit.
 * Any other stretch needs its own similarity. A fit is not reused for another frame key.
 */
fun partInBaseFrame(
    lines: List<RecordedLine>,
    role: FrameRole,
    fits: Map<StretchKey, Similarity>,
    baseLines: List<RecordedLine>,
): Boolean {
    for (stretch in positionedStretches(lines)) {
        val base = baseStretch(baseLines, stretch.levelId)
        if (role == FrameRole.FIRST && stretch == base) continue
        if (stretch !in fits) return false
    }
    return true
}

/** The first positioned stretch that still needs to be lined up, or null. */
fun unlinedStretch(parts: List<CombinePart>): StretchKey? = unplacedStretches(parts).firstOrNull()

/** Every stretch that is not in the base frame, not hand-fitted, and not drawable. */
fun unplacedStretches(parts: List<CombinePart>): List<StretchKey> {
    if (parts.isEmpty() || parts.first().role != FrameRole.FIRST) return emptyList()
    val baseLines = parts.first().decoded()
    val out = ArrayList<StretchKey>()
    for (part in parts) {
        val lines = part.decoded()
        val index = placementIndexOf(lines)
        for (stretch in positionedStretches(lines)) {
            if (stretchIsLined(part, lines, stretch, baseLines, index)) continue
            if (out.none { it == stretch }) out += stretch
        }
    }
    return out
}

private fun stretchIsLined(
    part: CombinePart,
    lines: List<RecordedLine>,
    stretch: StretchKey,
    baseLines: List<RecordedLine>,
    index: PlacementIndex?,
): Boolean {
    val base = baseStretch(baseLines, stretch.levelId)
    if (part.role == FrameRole.FIRST && stretch == base) return true
    if (stretch in part.fits) return true
    val sample = lines.firstOrNull {
        it.level == stretch.levelId &&
            sourceRunOf(it) == stretch.sourceRun &&
            placeSample(it)?.key == stretch.frameKey
    } ?: return false
    val grade = index?.get(sample, stretch.frameKey)?.grade
    return grade == GRADE_WEAK || grade == GRADE_STRONG || grade == GRADE_SOLID
}

/**
 * One `.wm` combine whose positioned points are in the first run's frame for each level.
 * An unplaced stretch omits that level only. A weak placement is copied and keeps its grade.
 * Every other record is copied. A record with no position keeps its fields.
 * A UWB line may also gain `map_azimuth_deg`. A camera stretch uses ARCore yaw, not compass heading.
 * A non-zero similarity rotation writes `map_q*` on that pose. Recorded angles stay.
 * The source text is not rewritten here.
 */
fun combineRecords(parts: List<CombinePart>, newRunId: String): List<RecordedLine>? {
    if (parts.size < 2 || parts.first().role != FrameRole.FIRST) return null
    val blocked = unplacedStretches(parts).map { it.levelId }.toSet()
    val baseLines = parts.first().decoded()
    val out = ArrayList<RecordedLine>()
    for (part in parts) {
        val partLines = part.decoded()
        val index = placementIndexOf(partLines)
        val latestFrame = HashMap<String, String>()
        val levelMeta = LinkedHashMap<String, RecordedLine>()
        var partRunMeta: RecordedLine? = null
        for (line in partLines) {
            if (line.type == "run" && partRunMeta == null) partRunMeta = line
            if (line.type == "level" && line.level.isNotEmpty() && line.level !in levelMeta) levelMeta[line.level] = line
        }
        var emittedRun = false
        var emittedLevel: String? = null
        for (line in partLines) {
            if (line.level in blocked) continue
            if (line.type == "run") {
                emittedRun = true
                if (line.level.isNotEmpty()) emittedLevel = line.level
            } else if (line.type == "level") {
                if (!emittedRun && partRunMeta != null) {
                    val synthRun = rewriteCombinedLine(partRunMeta.copy(level = line.level), newRunId, null, null, false, null)
                    out += synthRun
                    emittedRun = true
                }
                if (line.level.isNotEmpty()) emittedLevel = line.level
            } else {
                if (!emittedRun) {
                    val baseRun = partRunMeta ?: RecordedLine(
                        seq = line.seq,
                        type = "run",
                        device = line.device,
                        run = line.run,
                        level = line.level,
                        clocks = line.clocks,
                        runInfo = RunInfo(),
                    )
                    out += rewriteCombinedLine(baseRun.copy(level = line.level), newRunId, null, null, false, null)
                    emittedRun = true
                    if (line.level.isNotEmpty()) emittedLevel = line.level
                }
                if (line.level.isNotEmpty() && line.level != emittedLevel) {
                    val baseLevel = levelMeta[line.level] ?: RecordedLine(
                        seq = line.seq,
                        type = "level",
                        device = line.device,
                        run = line.run,
                        level = line.level,
                        clocks = line.clocks,
                    )
                    out += rewriteCombinedLine(baseLevel, newRunId, null, null, false, null)
                    emittedLevel = line.level
                }
            }
            val placed = placeSample(line)
            if (placed != null) latestFrame[line.level] = placed.key
            val azimuth = if (line.type == "uwb") {
                uwbMapAzimuth(line, latestFrame[line.level], part, baseLines, index, partLines)
            } else {
                null
            }
            out += rewriteCombinedLine(
                line,
                newRunId,
                sharedPoint(line, part, baseLines, index, partLines),
                azimuth,
                line.type == "uwb",
                combinedPoseQuaternion(line, part, baseLines, index),
            )
        }
    }
    return if (out.isEmpty()) null else out
}



/** The similarity that places [frameKey], or null when that stretch is not in the shared frame. */
private fun frameSimilarity(
    part: CombinePart,
    baseLines: List<RecordedLine>,
    sourceRun: String,
    levelId: String,
    frameKey: String,
): Similarity? {
    val stretch = StretchKey(sourceRun, levelId, frameKey)
    val base = part.role == FrameRole.FIRST && stretch == baseStretch(baseLines, levelId)
    if (base && stretch !in part.fits) return Similarity.IDENTITY
    return part.fits[stretch]
}

/**
 * Degrees clockwise from the stretch zero in the shared frame.
 * The base angle is clockwise. Positive platform azimuth is to the right, so it adds.
 * Only the similarity rotation is applied. Translation and scale do not change a direction.
 */
private fun mapAzimuthDeg(headingRad: Double, azimuthDeg: Double, sim: Similarity): Double {
    val local = headingRad + Math.toRadians(azimuthDeg)
    val turned = Similarity(radians = sim.radians).apply(sin(local), cos(local))
    val deg = Math.toDegrees(atan2(turned.first, turned.second))
    return if (deg == 0.0) 0.0 else deg
}

/**
 * Clockwise yaw from the ARCore session zero, in the same sense as [mapAzimuthDeg].
 * Identity looks along session -Z and is 0. A 90° clockwise turn is +π/2.
 */
internal fun arcoreYawRadians(qx: Double, qy: Double, qz: Double, qw: Double): Double? {
    val n2 = qx * qx + qy * qy + qz * qz + qw * qw
    if (!n2.isFinite() || n2 <= 0.0) return null
    val n = sqrt(n2)
    val x = qx / n
    val y = qy / n
    val z = qz / n
    val w = qw / n
    val fx = -2.0 * (x * z + w * y)
    val fz = 2.0 * (x * x + y * y) - 1.0
    val yaw = atan2(fx, -fz)
    if (!yaw.isFinite()) return null
    return yaw
}

/** Similarity rotation about Y, applied on the left. Translation and scale are not used. A zero rotation returns null. */
internal fun turnedPoseQuaternion(qx: Double, qy: Double, qz: Double, qw: Double, radians: Double): DoubleArray? {
    if (!radians.isFinite() || radians == 0.0) return null
    val n2 = qx * qx + qy * qy + qz * qz + qw * qw
    if (!n2.isFinite() || n2 <= 0.0) return null
    val n = sqrt(n2)
    val x = qx / n
    val y = qy / n
    val z = qz / n
    val w = qw / n
    val half = radians / 2.0
    val ry = sin(half)
    val rw = cos(half)
    return doubleArrayOf(
        rw * x + ry * z,
        rw * y + ry * w,
        rw * z - ry * x,
        rw * w - ry * y,
    )
}

private fun uwbMapAzimuth(
    line: RecordedLine,
    frameKey: String?,
    part: CombinePart,
    baseLines: List<RecordedLine>,
    index: PlacementIndex?,
    lines: List<RecordedLine>,
): Double? {
    val sighting = line.uwbResult ?: return null
    val azimuth = sighting.azimuthDeg ?: return null
    if (!azimuth.isFinite()) return null
    val key = frameKey ?: return null
    val sim = placementOrHand(part, line, key, index) ?: frameSimilarity(part, baseLines, sourceRunOf(line), line.level, key) ?: return null
    if (!sim.radians.isFinite()) return null
    val base = if (key.startsWith("ar:")) {
        cameraYawRadians(lines, line, key) ?: return null
    } else {
        val heading = sighting.heading ?: return null
        if (!heading.isFinite()) return null
        heading
    }
    val deg = mapAzimuthDeg(base, azimuth, sim)
    if (!deg.isFinite()) return null
    return deg
}

/** Latest TRACKING pose of this camera stretch at or before [line]. */
private fun cameraYawRadians(lines: List<RecordedLine>, line: RecordedLine, frameKey: String): Double? {
    val generation = frameKey.removePrefix("ar:").toIntOrNull() ?: return null
    var best: RecordedLine? = null
    for (row in lines) {
        if (row.level != line.level) continue
        if (row.clocks.monoUs > line.clocks.monoUs) continue
        if (row.clocks.monoUs == line.clocks.monoUs && row.seq > line.seq) continue
        val ar = row.location?.arcore ?: continue
        if (ar.generation != generation || ar.tracking != "TRACKING") continue
        if (best == null || row.clocks.monoUs > best.clocks.monoUs ||
            (row.clocks.monoUs == best.clocks.monoUs && row.seq > best.seq)
        ) {
            best = row
        }
    }
    val pose = best?.location?.arcore?.pose ?: return null
    return arcoreYawRadians(pose.qx, pose.qy, pose.qz, pose.qw)
}

private fun combinedPoseQuaternion(
    line: RecordedLine,
    part: CombinePart,
    baseLines: List<RecordedLine>,
    index: PlacementIndex?,
): DoubleArray? {
    val ar = line.location?.arcore ?: return null
    if (ar.tracking != "TRACKING") return null
    val key = "ar:" + ar.generation
    val sim = placementOrHand(part, line, key, index) ?: frameSimilarity(part, baseLines, sourceRunOf(line), line.level, key) ?: return null
    return turnedPoseQuaternion(ar.pose.qx, ar.pose.qy, ar.pose.qz, ar.pose.qw, sim.radians)
}

/** A strong or solid placement beats a hand fit. A hand fit beats a weak placement. */
private fun placementOrHand(
    part: CombinePart,
    line: RecordedLine,
    frameKey: String,
    index: PlacementIndex?,
): Similarity? {
    val placement = index?.get(line, frameKey)
    val hand = part.fits[StretchKey(sourceRunOf(line), line.level, frameKey)]
    if (placement != null && (placement.grade == GRADE_STRONG || placement.grade == GRADE_SOLID) && index != null) {
        return Similarity(placement.tx, placement.ty, index.yaw(line, frameKey, placement), placement.scale)
    }
    if (hand != null) return hand
    if (placement != null && placement.grade == GRADE_WEAK && index != null) {
        return Similarity(placement.tx, placement.ty, index.yaw(line, frameKey, placement), placement.scale)
    }
    return null
}

private fun sharedPoint(
    line: RecordedLine,
    part: CombinePart,
    baseLines: List<RecordedLine>,
    index: PlacementIndex?,
    partLines: List<RecordedLine>,
): Pair<Double, Double>? {
    val placed = placeSample(line) ?: return null
    if (placed.frame == PlaceFrame.GPS) {
        val gps = line.location?.gps
        val origin = if (gps != null) walkGpsOrigin(baseLines, line.level) else null
        if (gps != null && origin != null) {
            return localMeters(gps.lat, gps.lon, origin.first, origin.second)
        }
    }
    val stretch = StretchKey(sourceRunOf(line), line.level, placed.key)
    val hand = part.fits[stretch]
    val placement = index?.get(line, placed.key)
    val strong = placement != null && index != null &&
        (placement.grade == GRADE_STRONG || placement.grade == GRADE_SOLID)
    if (strong) {
        val sim = Similarity(placement.tx, placement.ty, index.yaw(line, placed.key, placement), placement.scale)
        return sim.apply(placed.x, placed.y)
    }
    if (hand != null) {
        val point = northFramePoint(partLines, line, placed)
        return hand.apply(point.x, point.y)
    }
    if (placement != null && placement.grade == GRADE_WEAK && index != null) {
        val sim = Similarity(placement.tx, placement.ty, index.yaw(line, placed.key, placement), placement.scale)
        return sim.apply(placed.x, placed.y)
    }
    val base = part.role == FrameRole.FIRST && stretch == baseStretch(baseLines, line.level)
    if (base && stretch !in part.fits) {
        val drawn = drawPlace(line) ?: return null
        return drawn.x to drawn.y
    }
    return null
}

private fun rewriteCombinedLine(
    line: RecordedLine,
    newRunId: String,
    point: Pair<Double, Double>?,
    mapAzimuthDeg: Double?,
    uwb: Boolean,
    mapQuaternion: DoubleArray?,
): RecordedLine {
    if (line.run.isEmpty()) return line
    val source = line.sourceRun?.takeIf { it.isNotEmpty() } ?: line.run
    var next = line.copy(sourceRun = source, run = newRunId)
    if (point != null) next = next.copy(mapX = point.first, mapY = point.second)
    if (uwb) {
        val sighting = next.uwbResult
        if (sighting != null) next = next.copy(uwbResult = sighting.copy(mapAzimuthDeg = mapAzimuthDeg))
        val loc = next.location
        val sightings = loc?.uwb
        if (loc != null && sightings != null) {
            next = next.copy(location = loc.copy(uwb = sightings.map { it.copy(mapAzimuthDeg = mapAzimuthDeg) }))
        }
    }
    val pose = next.location?.arcore?.pose
    if (pose != null && (mapQuaternion != null || pose.mapQx != null)) {
        val updated = if (mapQuaternion == null) {
            pose.copy(mapQx = null, mapQy = null, mapQz = null, mapQw = null)
        } else {
            pose.copy(
                mapQx = mapQuaternion[0],
                mapQy = mapQuaternion[1],
                mapQz = mapQuaternion[2],
                mapQw = mapQuaternion[3],
            )
        }
        val ar = next.location?.arcore?.copy(pose = updated)
        val loc = next.location
        if (ar != null && loc != null) next = next.copy(location = loc.copy(arcore = ar))
    }
    return next
}

private data class GpsPoint(val x: Double, val y: Double, val frame: PlaceFrame, val fix: Fix)

/** Fresh satellite fix within [limitM]. `gps_updating` false is not fresh. */
internal fun freshSatellite(line: RecordedLine, limitM: Double): Fix? {
    val loc = line.location ?: return null
    if (loc.gpsUpdating == false) return null
    val gps = loc.gps ?: return null
    val acc = gps.accuracyM ?: return null
    if (!acc.isFinite() || acc < 0.0 || acc > limitM) return null
    return gps
}

private fun gpsPlaced(
    lines: List<RecordedLine>,
    levelId: String,
    limitM: Double,
    frameKey: String?,
    sourceRun: String?,
    onMap: Boolean,
    index: PlacementIndex?,
): List<GpsPoint> {
    val out = ArrayList<GpsPoint>()
    val seenTime = HashSet<Long>()
    for (line in lines) {
        if (line.level != levelId) continue
        if (sourceRun != null && sourceRunOf(line) != sourceRun) continue
        if (line.type != "scan" && line.type != "position") continue
        val gps = freshSatellite(line, limitM) ?: continue
        val placed = anchorPlace(line, onMap, index, lines) ?: continue
        val time = gps.timeMs
        if (time != null && !seenTime.add(time)) continue
        if (frameKey != null && placed.key != frameKey) continue
        out += GpsPoint(placed.x, placed.y, placed.frame, gps)
    }
    return out
}

internal data class TagMarkPlaced(val label: String, val uid: String?, val placed: Placed)

private fun firstMarks(
    lines: List<RecordedLine>,
    levelId: String,
    frameKey: String?,
    sourceRun: String?,
    onMap: Boolean,
    index: PlacementIndex?,
): List<TagMarkPlaced> {
    val marks = ArrayList<TagMarkPlaced>()
    val seenLabels = HashSet<String>()
    val seenUids = HashSet<String>()
    for (line in lines) {
        if (line.level != levelId || line.type != "mark") continue
        if (sourceRun != null && sourceRunOf(line) != sourceRun) continue
        val label = line.markLabel?.trim().orEmpty()
        val uid = normalizeNfcUid(line.nfcUid)
        if (label.isEmpty() && uid == null) continue
        if (label.isNotEmpty() && label in seenLabels) continue
        if (uid != null && uid in seenUids) continue
        val placed = anchorPlace(line, onMap, index, lines) ?: continue
        if (frameKey != null && placed.key != frameKey) continue
        if (label.isNotEmpty()) seenLabels += label
        if (uid != null) seenUids += uid
        marks += TagMarkPlaced(label, uid, placed)
    }
    return marks
}

/**
 * Reference anchors sit on the stored map.
 * A moving north-anchored point is the north frame. Anything else stays on the raw pose.
 */
private fun anchorPlace(
    line: RecordedLine,
    onMap: Boolean,
    index: PlacementIndex?,
    lines: List<RecordedLine>,
): Placed? {
    val raw = placeSample(line) ?: return null
    if (onMap) {
        if (line.mapX != null && line.mapY != null) return drawPlace(line, index)
        if (index?.get(line, raw.key) != null) return drawPlace(line, index)
    }
    return northFramePoint(lines, line, raw)
}

private data class Svd2(
    val u00: Double,
    val u01: Double,
    val u10: Double,
    val u11: Double,
    val s0: Double,
    val s1: Double,
    val v00: Double,
    val v01: Double,
    val v10: Double,
    val v11: Double,
)

/** SVD of [[a, b], [c, d]]. V has a positive determinant. */
private fun svd2(a: Double, b: Double, c: Double, d: Double): Svd2 {
    val ata00 = a * a + c * c
    val ata01 = a * b + c * d
    val ata11 = b * b + d * d
    val trace = ata00 + ata11
    val det = ata00 * ata11 - ata01 * ata01
    val disc = sqrt(kotlin.math.max(0.0, trace * trace / 4.0 - det))
    val l0 = kotlin.math.max(0.0, trace / 2.0 + disc)
    val l1 = kotlin.math.max(0.0, trace / 2.0 - disc)
    val s0 = sqrt(l0)
    val s1 = sqrt(l1)
    val (v00, v10) = eigenVector(ata00, ata01, ata11, l0)
    val v01 = -v10
    val v11 = v00
    val (u00, u10) = singularColumn(a, b, c, d, v00, v10, s0, 1.0, 0.0)
    var (u01, u11) = singularColumn(a, b, c, d, v01, v11, s1, -u10, u00)
    if (s1 < 1e-12) {
        u01 = -u10
        u11 = u00
    }
    return Svd2(u00, u01, u10, u11, s0, s1, v00, v01, v10, v11)
}

private fun eigenVector(p: Double, q: Double, r: Double, lambda: Double): Pair<Double, Double> {
    if (abs(q) < 1e-15) {
        return if (abs(p - lambda) <= abs(r - lambda)) 1.0 to 0.0 else 0.0 to 1.0
    }
    val x = q
    val y = lambda - p
    val n = hypot(x, y)
    if (n < 1e-15) return 1.0 to 0.0
    return x / n to y / n
}

private fun singularColumn(
    a: Double,
    b: Double,
    c: Double,
    d: Double,
    vx: Double,
    vy: Double,
    sigma: Double,
    fallbackX: Double,
    fallbackY: Double,
): Pair<Double, Double> {
    if (sigma < 1e-12) return fallbackX to fallbackY
    val x = (a * vx + b * vy) / sigma
    val y = (c * vx + d * vy) / sigma
    val n = hypot(x, y)
    if (n < 1e-12) return fallbackX to fallbackY
    return x / n to y / n
}
