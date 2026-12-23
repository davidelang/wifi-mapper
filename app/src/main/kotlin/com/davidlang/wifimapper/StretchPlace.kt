package com.davidlang.wifimapper

import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

const val GRADE_UNPLACED = "unplaced"
const val GRADE_WEAK = "weak"
const val GRADE_STRONG = "strong"
const val GRADE_SOLID = "solid"

/** Pose motion under this, with no new step, is one stop. */
private const val STILL_M = 0.25

/** Compass quality with a normal field and no heading spread. A pair must clear twice this. */
private const val COMPASS_QUALITY = 2.0

/** A live placement line is written only when the drawn transform moves past these. */
internal const val PLACE_WRITE_M = 0.25
internal const val PLACE_WRITE_YAW_DEG = 1.0
internal const val PLACE_WRITE_SCALE = 0.005

/** A reject-only change for one stretch waits this long before another reject-only line. */
internal const val PLACE_REJECT_WRITE_MS = 30_000L

internal enum class PlacementWrite { NONE, REJECT, OTHER }

/** The frame a placement maps into. An omitted file key is read as [INTO_WALK]. */
const val INTO_WALK = "walk"
const val INTO_VENUE = "venue"

const val REJECT_FAR_FROM_WALK = "far_from_walk"
const val REJECT_UNKNOWN_FLOOR = "unknown_floor"
const val REJECT_ZERO = "zero"
const val REJECT_RESIDUAL = "residual"

/** Test hook. Live passes do not call [solvePlacements]; this counts the full walk solve. */
internal val fullWalkSolveCount = java.util.concurrent.atomic.AtomicInteger(0)
internal var countFullWalkSolves = false

data class PlaceSettings(
    val gpsAnchorM: Double = WalkConstants.GPS_ANCHOR_ACCURACY_M,
    val stepDriftM: Double = WalkConstants.STEP_DRIFT_M,
    val moveNoticeM: Double = WalkConstants.MOVE_NOTICE_M,
    val arcoreScaleMin: Double = WalkConstants.ARCORE_SCALE_MIN,
    val arcoreScaleMax: Double = WalkConstants.ARCORE_SCALE_MAX,
    val gpsPairFactor: Double = WalkConstants.GPS_PAIR_FACTOR,
    val directionDisagreeDeg: Double = WalkConstants.DIRECTION_DISAGREE_DEG,
    val outlierSigma: Double = WalkConstants.OUTLIER_SIGMA,
    val venueMaxM: Double = WalkConstants.VENUE_MAX_M,
    val rttMaxStddevM: Double = WalkConstants.RTT_MAX_STDDEV_M,
    val rttMinSuccesses: Int = WalkConstants.RTT_MIN_SUCCESSES,
    val rttMaxM: Double = WalkConstants.RTT_MAX_M,
    val fitStrongM: Double = WalkConstants.FIT_STRONG_M,
    val fitWeakM: Double = WalkConstants.FIT_WEAK_M,
    val residualSolidM: Double = WalkConstants.RESIDUAL_SOLID_M,
    val residualStrongM: Double = WalkConstants.RESIDUAL_STRONG_M,
    val residualWeakM: Double = WalkConstants.RESIDUAL_WEAK_M,
    val uwbMaxErrorM: Double = WalkConstants.UWB_MAX_ERROR_M,
    val uwbMinCount: Int = WalkConstants.UWB_MIN_COUNT,
    val uwbOffAxisDeg: Double = WalkConstants.UWB_OFF_AXIS_DEG,
    val uwbAngleWeight: Double = WalkConstants.UWB_ANGLE_WEIGHT,
    val uwbModuleOffsetM: Double = WalkConstants.UWB_MODULE_OFFSET_M,
    val uwbModuleOffsetSigmaM: Double = WalkConstants.UWB_MODULE_OFFSET_SIGMA_M,
    val uwbPhoneOffsetM: Double = WalkConstants.UWB_PHONE_OFFSET_M,
    val uwbPhoneOffsetSigmaM: Double = WalkConstants.UWB_PHONE_OFFSET_SIGMA_M,
    val rttOffsetM: Double = WalkConstants.RTT_OFFSET_M,
    val rttOffsetSigmaM: Double = WalkConstants.RTT_OFFSET_SIGMA_M,
    val phoneHeightM: Double = WalkConstants.PHONE_HEIGHT_M,
    val phoneHeightSigmaM: Double = WalkConstants.PHONE_HEIGHT_SIGMA_M,
    val triDegenErrM: Double = WalkConstants.TRI_DEGEN_ERR_M,
    val uwbAngleSigmaDeg: Double = WalkConstants.UWB_ANGLE_SIGMA_DEG,
    val rttNoiseFloorM: Double = WalkConstants.RTT_NOISE_FLOOR_M,
    val uwbPhoneNoiseFloorM: Double = WalkConstants.UWB_PHONE_NOISE_FLOOR_M,
    val uwbModuleNoiseFloorM: Double = WalkConstants.UWB_MODULE_NOISE_FLOOR_M,
    val triDriftSlopeSigma: Double = WalkConstants.TRI_DRIFT_SLOPE_SIGMA,
    val tri3dMinRanges: Int = WalkConstants.TRI_3D_MIN_RANGES,
    val tri3dMinZSpreadM: Double = WalkConstants.TRI_3D_MIN_Z_SPREAD_M,
    val triMirrorMotionMaxM: Double = WalkConstants.TRI_MIRROR_MOTION_MAX_M,
    val rssiMinAps: Int = WalkConstants.RSSI_MIN_APS,
    val rssiMinDbm: Int = WalkConstants.RSSI_MIN_DBM,
    val rssiAgreeDb: Double = WalkConstants.RSSI_AGREE_DB,
    val fieldUtMin: Double = WalkConstants.FIELD_UT_MIN,
    val fieldUtMax: Double = WalkConstants.FIELD_UT_MAX,
    val gpsResidualRms: Double = WalkConstants.GPS_RESIDUAL_RMS,
    val stopCorrEstimated: Boolean = true,
    val gpsCorrTimeS: Double = 30.0,
    val stopCorrMinFixes: Int = 10,
    val displayMergeM: Double = WalkConstants.DISPLAY_MERGE_M,
    val atApOffsetM: Double = WalkConstants.AT_AP_OFFSET_M,
    val atApOffsetSigmaM: Double = WalkConstants.AT_AP_OFFSET_SIGMA_M,
    val unknownZM: Double = WalkConstants.UNKNOWN_Z_M,
)

/** Derived transform for one stretch. Raw samples are not rewritten. */
data class StretchPlacement(
    val version: Int,
    val frame: String,
    val grade: String,
    val tx: Double,
    val ty: Double,
    val scale: Double,
    val seqs: List<Int> = emptyList(),
    val yawRad: Double? = null,
    val residualM: Double? = null,
    val rejectedScale: Double? = null,
    val fieldUt: Double? = null,
    val headingSpreadRad: Double? = null,
    val fixCount: Int? = null,
    val spanMs: Long? = null,
    val spreadM: Double? = null,
    val accuracyM: Double? = null,
    val compassRejected: Boolean? = null,
    val rejectReason: String? = null,
    val rejected: List<RejectedFix> = emptyList(),
    val nodes: List<SolvedNode> = emptyList(),
    val rssiOffsetDb: Double? = null,
    val nearLabel: String? = null,
    val bridge: Boolean? = null,
    val into: String? = null,
    val geometry: String? = null,
    val headingDriftRadPerM: Double? = null,
    val movingCount: Int? = null,
    val verticalAccuracyM: Double? = null,
    val stopNEff: Double? = null,
    val stopRho: Double? = null,
    val stopSource: String? = null,
) {
    companion object
}

data class RejectedFix(val seq: Int, val residualM: Double, val reason: String? = null)

data class SolvedNode(
    val bssid: String? = null,
    val address: String? = null,
    val x: Double,
    val y: Double,
    val offsetM: Double,
)

data class SolvedStretch(val run: String, val level: String, val placement: StretchPlacement)

data class PlacementShift(val frame: String, val meters: Double, val grade: String)

data class StretchRef(val run: String, val level: String, val frame: String)

class PlacementIndex(
    private val byKey: Map<StretchRef, StretchPlacement>,
    private val compassYaw: Map<StretchRef, Double>,
    private val opening: Set<StretchRef> = emptySet(),
) {
    fun get(line: RecordedLine, frame: String): StretchPlacement? = byKey[ref(line, frame)]

    fun yaw(line: RecordedLine, frame: String, placement: StretchPlacement): Double {
        if (placement.yawRad != null) return placement.yawRad
        return compassYaw[ref(line, frame)] ?: 0.0
    }

    fun isOpening(line: RecordedLine, frame: String): Boolean = ref(line, frame) in opening

    fun at(run: String, level: String, frame: String): StretchPlacement? = byKey[StretchRef(run, level, frame)]

    fun yawAt(run: String, level: String, frame: String, placement: StretchPlacement): Double {
        if (placement.yawRad != null) return placement.yawRad
        return compassYaw[StretchRef(run, level, frame)] ?: 0.0
    }

    private fun ref(line: RecordedLine, frame: String): StretchRef {
        return StretchRef(sourceRunOf(line), line.level, frame)
    }
}

/** Earliest placeable stretch in the file (matching PlaceBook.opening). */
internal fun openingRefs(lines: List<RecordedLine>): Set<StretchRef> {
    val hasPosition = lines.any { it.type == "position" }
    var bestSeq: Int? = null
    var best: StretchRef? = null
    for (line in lines) {
        if (line.type == "rtt" || line.type == "uwb" || line.type == "uwb_range" || line.type == "uwb_module" || line.type == "ble" || line.type == "placement" || line.type == "heading") continue
        if (line.type == "scan" && hasPosition) continue
        val placed = placeSample(line, lines) ?: continue
        if (bestSeq != null && line.seq >= bestSeq) continue
        bestSeq = line.seq
        best = StretchRef(sourceRunOf(line), line.level, placed.key)
    }
    return if (best != null) setOf(best) else emptySet()
}

/** One snapshot of the run line. A missing `gps_residual_rms` is 1.5. `gpsAnchorM` stays the prefs value. */
internal fun freezePlace(prefs: PlaceSettings, info: RunInfo?, stepDriftM: Double): PlaceSettings {
    if (info == null) return prefs.copy(stepDriftM = stepDriftM)
    return prefs.copy(
        stepDriftM = info.stepDriftM ?: stepDriftM,
        moveNoticeM = info.moveNoticeM ?: prefs.moveNoticeM,
        arcoreScaleMin = info.arcoreScaleMin ?: prefs.arcoreScaleMin,
        arcoreScaleMax = info.arcoreScaleMax ?: prefs.arcoreScaleMax,
        gpsPairFactor = info.gpsPairFactor ?: prefs.gpsPairFactor,
        directionDisagreeDeg = info.directionDisagreeDeg ?: prefs.directionDisagreeDeg,
        outlierSigma = info.outlierSigma ?: prefs.outlierSigma,
        venueMaxM = info.venueMaxM ?: prefs.venueMaxM,
        rttMaxStddevM = info.rttMaxStddevM ?: prefs.rttMaxStddevM,
        rttMinSuccesses = info.rttMinSuccesses ?: prefs.rttMinSuccesses,
        rttMaxM = info.rttMaxM ?: prefs.rttMaxM,
        fitStrongM = info.fitStrongM ?: prefs.fitStrongM,
        fitWeakM = info.fitWeakM ?: prefs.fitWeakM,
        residualSolidM = info.residualSolidM ?: prefs.residualSolidM,
        residualStrongM = info.residualStrongM ?: prefs.residualStrongM,
        residualWeakM = info.residualWeakM ?: prefs.residualWeakM,
        uwbMaxErrorM = info.uwbMaxErrorM ?: prefs.uwbMaxErrorM,
        uwbMinCount = info.uwbMinCount ?: prefs.uwbMinCount,
        uwbOffAxisDeg = info.uwbOffAxisDeg ?: prefs.uwbOffAxisDeg,
        uwbAngleWeight = info.uwbAngleWeight ?: prefs.uwbAngleWeight,
        rssiMinAps = info.rssiMinAps ?: prefs.rssiMinAps,
        rssiMinDbm = info.rssiMinDbm ?: prefs.rssiMinDbm,
        rssiAgreeDb = info.rssiAgreeDb ?: prefs.rssiAgreeDb,
        fieldUtMin = info.fieldUtMin ?: prefs.fieldUtMin,
        fieldUtMax = info.fieldUtMax ?: prefs.fieldUtMax,
        gpsResidualRms = info.gpsResidualRms ?: WalkConstants.GPS_RESIDUAL_RMS,
        stopCorrEstimated = (info.stopCorrSource ?: "estimated") != "time",
        gpsCorrTimeS = info.gpsCorrTimeS ?: prefs.gpsCorrTimeS,
        stopCorrMinFixes = info.stopCorrMinFixes ?: prefs.stopCorrMinFixes,
    )
}

/** Opened-walk settings. No run line keeps [fallback]. A run line without the residual key uses 1.5. */
internal fun placeSettingsFromRun(lines: List<RecordedLine>, fallback: PlaceSettings): PlaceSettings {
    val info = lines.firstOrNull { it.runInfo != null }?.runInfo ?: return fallback
    return freezePlace(fallback, info, info.stepDriftM ?: fallback.stepDriftM)
}

/** Compass yaw from anchors, placements from [solved]. File placement lines are not read. */
fun placementIndexFrom(lines: List<RecordedLine>, solved: Map<StretchRef, StretchPlacement>): PlacementIndex {
    return PlacementIndex(HashMap(solved), compassYawForDraw(lines), openingRefs(lines))
}

/**
 * The stored compass offset: phone-top magnetic heading minus the ARCore phone-top yaw.
 * Declination is not added. A placement that stored [StretchPlacement.yawRad] does not use this value.
 */
internal fun compassYawForDraw(lines: List<RecordedLine>): Map<StretchRef, Double> {
    val yaw = HashMap<StretchRef, Double>()
    for (line in lines) {
        val anchor = line.northAlignment
        val heading = anchor?.heading
        if (heading != null && heading.isFinite()) {
            yaw[StretchRef(sourceRunOf(line), line.level, "ar:" + anchor.generation)] = heading
        }
        if (line.type != "segment") continue
        val compass = line.segmentEntries?.getOrNull(1) ?: continue
        val offset = compass.azimuth ?: continue
        if (!offset.isFinite()) continue
        val generation = compass.generation ?: line.segmentId ?: continue
        val run = sourceRunOf(line)
        if (run.isEmpty() || line.level.isEmpty()) continue
        val ref = StretchRef(run, line.level, "ar:$generation")
        if (!yaw.containsKey(ref)) yaw[ref] = offset
    }
    return yaw
}

data class OpenedWalk(
    val index: PlacementIndex,
    val drawn: Map<StretchRef, StretchPlacement>,
)

/**
 * One full solve for an opened walk. The result is drawn and not written back.
 * Returns null when the file has no stretch to place.
 */
fun openWalkPlacements(
    lines: List<RecordedLine>,
    venues: Map<String, VenueMap>,
    settings: PlaceSettings,
): PlacementIndex? = openWalkResult(lines, venues, settings)?.index

/** The solve and the placements that produced [OpenedWalk.index]. Not written. */
fun openWalkResult(
    lines: List<RecordedLine>,
    venues: Map<String, VenueMap>,
    settings: PlaceSettings,
    rawFixes: List<RecordedLine>? = null,
): OpenedWalk? {
    val solved = solvePlacements(lines, venues, settings, rawFixes)
    if (solved.isEmpty()) return null
    val map = LinkedHashMap<StretchRef, StretchPlacement>()
    for (item in solved) {
        map[StretchRef(item.run, item.level, item.placement.frame)] = item.placement
    }
    return OpenedWalk(placementIndexFrom(lines, map), map)
}

/**
 * Places an opened `.wm` from the file itself.
 * A walk with no `gps` and no `position` keeps the stored placement, including a grade that is not solid.
 * A walk with both is re-solved from the `.wm` alone. The file is not rewritten.
 * [indexLines] supplies anchors for the drawn index and is not the scan store.
 */
@Suppress("UNUSED_PARAMETER")
fun openWalkFile(
    wm: java.io.File,
    track: java.io.File?,
    indexLines: List<RecordedLine>,
    venues: Map<String, VenueMap>,
    settings: PlaceSettings,
): OpenedWalk? {
    return openedFromWalk(wm, indexLines, venues, settings, drawStored = true)
}

/** Explicit recompute. The `.track` is not read. A walk without both `gps` and `position` is left as stored. */
@Suppress("UNUSED_PARAMETER")
fun recomputePose(
    wm: java.io.File,
    track: java.io.File?,
    indexLines: List<RecordedLine>,
    venues: Map<String, VenueMap>,
    settings: PlaceSettings,
): OpenedWalk? {
    return openedFromWalk(wm, indexLines, venues, settings, drawStored = false)
}

private fun openedFromWalk(
    wm: java.io.File,
    indexLines: List<RecordedLine>,
    venues: Map<String, VenueMap>,
    settings: PlaceSettings,
    drawStored: Boolean,
): OpenedWalk? {
    val official = try {
        readWalk(wm, null)
    } catch (_: Throwable) {
        return null
    }
    return finishOpened(official, indexLines, venues, settings, drawStored) {
        nativeSolveFileFull(wm.absolutePath, null, venues, settings)
    }
}

/** Open or re-solve from lines already read off the mapped document. */
fun openWalkLines(
    official: List<RecordedLine>,
    indexLines: List<RecordedLine>,
    venues: Map<String, VenueMap>,
    settings: PlaceSettings,
    drawStored: Boolean,
): OpenedWalk? {
    return finishOpened(official, indexLines, venues, settings, drawStored) {
        nativeSolvePlacements(official, venues, settings, null)
    }
}

private fun finishOpened(
    official: List<RecordedLine>,
    indexLines: List<RecordedLine>,
    venues: Map<String, VenueMap>,
    settings: PlaceSettings,
    drawStored: Boolean,
    solve: () -> List<SolvedStretch>,
): OpenedWalk? {
    val fromSegments = placementsFromSegments(official)
    if (fromSegments.isNotEmpty()) {
        if (!drawStored) return null
        val index = placementIndexOf(official) ?: return null
        return OpenedWalk(index, fromSegments)
    }
    val hasGps = official.any { it.type == "gps" }
    val hasPosition = official.any { it.type == "position" }
    if (!hasGps || !hasPosition) {
        if (!drawStored) return null
        val placed = filePlacements(official)
        if (placed.isEmpty()) return null
        val index = placementIndexOf(official) ?: return null
        return OpenedWalk(index, placed)
    }
    val solved = solve()
    if (solved.isEmpty()) return null
    val map = LinkedHashMap<StretchRef, StretchPlacement>()
    for (item in solved) {
        map[StretchRef(item.run, item.level, item.placement.frame)] = item.placement
    }
    return OpenedWalk(placementIndexFrom(indexLines, map), map)
}

/**
 * Yaw of the recording picture. A placed stretch and a GPS fix are already north-up, so the needle uses 0.
 * An unplaced raw step drawing has no direction yet, so the needle stays the slash.
 */
internal fun recordingCompassYaw(lines: List<RecordedLine>, level: String, index: PlacementIndex?): Double? {
    for (line in lines) {
        if (line.level != level || line.unplaced == true) continue
        val raw = placeSample(line) ?: continue
        if (raw.key == "gps") return 0.0
        val placement = index?.get(line, raw.key) ?: continue
        if (placement.grade != GRADE_UNPLACED) return 0.0
    }
    return null
}

/**
 * Yaw of the open drawing. The venue picture wins. Otherwise the base stretch's fit is the picture's north.
 * A fit on another stretch moves that stretch into the base frame and does not turn the picture.
 */
internal fun openDrawingYaw(
    knowsNorth: Boolean,
    venueYaw: Double?,
    baseRun: String?,
    baseFrame: String?,
    fits: Map<FrameFit, Similarity>,
): Double? {
    if (!knowsNorth) return null
    if (venueYaw != null) return if (venueYaw.isFinite()) venueYaw else null
    if (baseRun != null && baseFrame != null) {
        val fit = fits[FrameFit(baseRun, baseFrame)]
        if (fit != null) return if (fit.radians.isFinite()) fit.radians else null
    }
    return 0.0
}

/**
 * Yaw of the review picture. A fit on the base stretch is that picture's north.
 * An unplaced step drawing has no direction, so the needle stays the slash.
 */
internal fun reviewDrawingYaw(
    lines: List<RecordedLine>,
    level: String,
    venueYaw: Double?,
    baseRun: String?,
    baseFrame: String?,
    fits: Map<FrameFit, Similarity>,
): Double? {
    val turned = baseRun != null && baseFrame != null && fits.containsKey(FrameFit(baseRun, baseFrame))
    return openDrawingYaw(levelKnowsNorth(lines, level) || turned, venueYaw, baseRun, baseFrame, fits)
}

/**
 * Yaw of the beside picture. The fit on that drawing's base stretch is its north.
 * A fit on another stretch moves that stretch and does not turn the picture.
 */
internal fun besideDrawingYaw(
    lines: List<RecordedLine>,
    level: String,
    baseRun: String?,
    baseFrame: String?,
    fits: Map<FrameFit, Similarity>,
): Double? = reviewDrawingYaw(lines, level, null, baseRun, baseFrame, fits)

/** OTHER shows the other walk. Every other compare mode shows the open drawing. */
internal fun reviewMapNeedleYaw(showingOther: Boolean, openYaw: Double?, otherYaw: Double?): Double? {
    return if (showingOther) otherYaw else openYaw
}

/** True when this level's drawing has a north. A step sample by itself does not. */
internal fun levelKnowsNorth(lines: List<RecordedLine>, level: String): Boolean {
    for (line in lines) {
        if (line.level != level) continue
        val aligned = line.northAlignment?.heading
        if (aligned != null && aligned.isFinite()) return true
        val compass = line.segmentEntries?.getOrNull(1)?.azimuth
        if (compass != null && compass.isFinite()) return true
        val placement = line.placement
        if (placement != null) {
            val yaw = placement.yawRad
            if (yaw != null && yaw.isFinite()) return true
            if (placement.grade != GRADE_UNPLACED) return true
        }
        val loc = line.location ?: continue
        if (loc.gpsEastM != null && loc.gpsNorthM != null) return true
    }
    return false
}

/** Stable slot id for one stretch. Zero is rewritten so an empty link is never used. */
internal fun stretchLink(run: String, level: String, frame: String): Int {
    val text = run + "\u0000" + level + "\u0000" + frame
    var hash = 2166136261u
    for (byte in text.toByteArray(Charsets.UTF_8)) {
        hash = hash xor byte.toUInt()
        hash *= 16777619u
    }
    val link = hash.toInt()
    return if (link == 0) 1 else link
}

/** True when an explicit save has already recorded placements for this file. */
fun hasPlacementSave(lines: List<RecordedLine>): Boolean = lines.any { it.type == "placement_save" }

/** Latest placement per stretch already in the file. A segment-start block is that placement when no placement record exists. */
fun filePlacements(lines: List<RecordedLine>): Map<StretchRef, StretchPlacement> {
    val stored = placementsFromRecords(lines)
    if (stored.isNotEmpty()) return stored
    return placementsFromSegments(lines)
}

/** Null when the file has no placement and no placed segment. Drawing then keeps the recorded pose. */
fun placementIndexOf(lines: List<RecordedLine>): PlacementIndex? {
    val by = placementsFromRecords(lines).ifEmpty { placementsFromSegments(lines) }
    if (by.isEmpty()) return null
    return PlacementIndex(by, compassYawForDraw(lines), openingRefs(lines))
}

private fun placementsFromRecords(lines: List<RecordedLine>): Map<StretchRef, StretchPlacement> {
    val by = LinkedHashMap<StretchRef, StretchPlacement>()
    for (line in lines) {
        val placement = line.placement ?: continue
        val key = StretchRef(sourceRunOf(line), line.level, placement.frame)
        val prev = by[key]
        if (prev == null || placement.version >= prev.version) by[key] = placement
    }
    return by
}

/** GPS, then anchor, calculated, steps. The bridge stays unknown. */
private fun placementsFromSegments(lines: List<RecordedLine>): Map<StretchRef, StretchPlacement> {
    val runBySeg = HashMap<Int, String>()
    val levelBySeg = HashMap<Int, String>()
    var fileRun = ""
    for (line in lines) {
        if (fileRun.isEmpty() && line.run.isNotEmpty()) fileRun = line.run
        val id = line.segmentId ?: continue
        if (line.run.isNotEmpty() && id !in runBySeg) runBySeg[id] = line.run
        if (line.level.isNotEmpty() && id !in levelBySeg) levelBySeg[id] = line.level
    }
    val order = intArrayOf(0, 4, 5, 2)
    val out = LinkedHashMap<StretchRef, StretchPlacement>()
    for (line in lines) {
        if (line.type != "segment") continue
        val entries = line.segmentEntries ?: continue
        val id = line.segmentId ?: line.seq
        var picked: SegmentEntry? = null
        var source = -1
        for (index in order) {
            val entry = entries.getOrNull(index) ?: continue
            if (!entry.hasPosition()) continue
            picked = entry
            source = index
            break
        }
        val entry = picked ?: continue
        val run = line.run.ifEmpty { runBySeg[id] ?: fileRun }
        if (run.isEmpty()) continue
        val level = line.level.ifEmpty { levelBySeg[id].orEmpty() }
        val compass = entries.getOrNull(1)
        val frame = "ar:$id"
        val grade = when (source) {
            0 -> GRADE_SOLID
            else -> GRADE_WEAK
        }
        val originLat = lines.firstOrNull { it.gpsOriginLat != null }?.gpsOriginLat
        val originLon = lines.firstOrNull { it.gpsOriginLon != null }?.gpsOriginLon
        val local = if (entry.kind == "gps" && entry.lat != null && entry.lon != null && originLat != null && originLon != null) {
            localMeters(entry.lat, entry.lon, originLat, originLon)
        } else {
            null
        }
        out[StretchRef(run, level, frame)] = StretchPlacement(
            version = 1,
            frame = frame,
            grade = grade,
            tx = local?.first ?: entry.x ?: 0.0,
            ty = local?.second ?: entry.y ?: 0.0,
            scale = 1.0,
            yawRad = compass?.azimuth?.takeIf { it.isFinite() },
            accuracyM = entry.accuracy,
            fieldUt = compass?.fieldUt,
            headingSpreadRad = compass?.headingSpread,
            bridge = null,
        )
    }
    return out
}

fun applyPlacement(placement: StretchPlacement, x: Double, y: Double, yaw: Double): Pair<Double, Double> {
    val (ux, uy) = undoHeadingDrift(x, y, placement.headingDriftRadPerM)
    return Similarity(placement.tx, placement.ty, yaw, placement.scale).apply(ux, uy)
}

/**
 * Recorded steps already include a steady heading bias. One rate, from the step origin,
 * bends that arc back. A missing rate leaves the raw point.
 */
internal fun undoHeadingDrift(x: Double, y: Double, rate: Double?): Pair<Double, Double> {
    if (rate == null || !rate.isFinite() || abs(rate) < 1e-12) return x to y
    val radius = hypot(x, y)
    if (radius < 1e-9) return x to y
    val arg = (radius * abs(rate) / 2.0).coerceAtMost(1.0)
    val theta = 2.0 * asin(arg) * if (rate < 0.0) -1.0 else 1.0
    val along = theta / rate
    val chord = atan2(x, y)
    val heading = chord - theta / 2.0
    return (along * sin(heading)) to (along * cos(heading))
}

/** A hand fit is weak unless a strong or solid placement is already on the stretch. */
fun retainedGrade(existing: String?, handFit: Boolean): String {
    if (existing == GRADE_STRONG || existing == GRADE_SOLID) return existing
    if (handFit || existing == GRADE_WEAK) return GRADE_WEAK
    return GRADE_UNPLACED
}

fun sourceRunOf(line: RecordedLine): String = line.sourceRun?.takeIf { it.isNotEmpty() } ?: line.run

/** One record in a combined file. A line with no `source_run` uses its `run`. */
data class SourceSeq(val sourceRun: String, val seq: Int)

fun sourceSeqOf(line: RecordedLine): SourceSeq = SourceSeq(sourceRunOf(line), line.seq)

fun solvePlacements(
    lines: List<RecordedLine>,
    venues: Map<String, VenueMap>,
    settings: PlaceSettings,
    rawFixes: List<RecordedLine>? = null,
): List<SolvedStretch> {
    if (countFullWalkSolves) fullWalkSolveCount.incrementAndGet()
    return nativeSolvePlacements(lines, venues, settings, rawFixes)
}
/**
 * A live line is written for a grade, bridge, near-label, frame, or rejection change, or when the
 * drawn transform moves past the run line's write thresholds. An old run line uses 0.25 m, 1 degree,
 * and 0.5% of scale. [PlacementWrite.REJECT] is only a rejection change.
 */
fun placementLineDue(
    prev: StretchPlacement?,
    next: StretchPlacement,
    prevDrawnYaw: Double,
    nextDrawnYaw: Double,
    writeM: Double = PLACE_WRITE_M,
    writeYawDeg: Double = PLACE_WRITE_YAW_DEG,
    writeScale: Double = PLACE_WRITE_SCALE,
): Boolean = placementWrite(prev, next, prevDrawnYaw, nextDrawnYaw, writeM, writeYawDeg, writeScale) != PlacementWrite.NONE

internal fun placementWrite(
    prev: StretchPlacement?,
    next: StretchPlacement,
    prevDrawnYaw: Double,
    nextDrawnYaw: Double,
    writeM: Double = PLACE_WRITE_M,
    writeYawDeg: Double = PLACE_WRITE_YAW_DEG,
    writeScale: Double = PLACE_WRITE_SCALE,
): PlacementWrite {
    if (prev == null) return PlacementWrite.OTHER
    val other = prev.grade != next.grade ||
        (prev.bridge == true) != (next.bridge == true) ||
        prev.nearLabel != next.nearLabel ||
        (prev.into ?: INTO_WALK) != (next.into ?: INTO_WALK) ||
        prev.geometry != next.geometry ||
        optChanged(prev.headingDriftRadPerM, next.headingDriftRadPerM, 1e-6) ||
        hypot(prev.tx - next.tx, prev.ty - next.ty) > writeM ||
        angDiff(prevDrawnYaw, nextDrawnYaw) > Math.toRadians(writeYawDeg) ||
        abs(prev.scale - next.scale) > writeScale * max(abs(prev.scale), 1e-9)
    if (other) return PlacementWrite.OTHER
    if (prev.rejected != next.rejected) return PlacementWrite.REJECT
    return PlacementWrite.NONE
}

/** True when a reject-only line for this stretch was written less than 30 seconds ago. */
internal fun rejectWriteBlocked(lastUtcMs: Long?, nowUtcMs: Long): Boolean {
    return lastUtcMs != null && nowUtcMs - lastUtcMs < PLACE_REJECT_WRITE_MS
}

fun placementChanged(prev: StretchPlacement?, next: StretchPlacement): Boolean {
    if (prev == null) return true
    if (prev.grade != next.grade) return true
    if (prev.frame != next.frame) return true
    if (abs(prev.tx - next.tx) > 1e-3 || abs(prev.ty - next.ty) > 1e-3) return true
    if (abs(prev.scale - next.scale) > 1e-4) return true
    if (yawChanged(prev.yawRad, next.yawRad)) return true
    if (optChanged(prev.residualM, next.residualM, 1e-3)) return true
    if (optChanged(prev.rejectedScale, next.rejectedScale, 1e-4)) return true
    if (prev.seqs != next.seqs) return true
    if (prev.fixCount != next.fixCount || prev.spanMs != next.spanMs) return true
    if (optChanged(prev.spreadM, next.spreadM, 1e-3)) return true
    if (optChanged(prev.accuracyM, next.accuracyM, 1e-3)) return true
    if (prev.compassRejected != next.compassRejected || prev.rejectReason != next.rejectReason) return true
    if (fieldChanged(prev.fieldUt, next.fieldUt)) return true
    if (optChanged(prev.headingSpreadRad, next.headingSpreadRad, 0.05)) return true
    if (prev.rejected != next.rejected || prev.nodes != next.nodes) return true
    if (optChanged(prev.rssiOffsetDb, next.rssiOffsetDb, 1e-3)) return true
    if (prev.nearLabel != next.nearLabel) return true
    if (prev.bridge != next.bridge) return true
    if ((prev.into ?: INTO_WALK) != (next.into ?: INTO_WALK)) return true
    if (prev.geometry != next.geometry) return true
    if (optChanged(prev.headingDriftRadPerM, next.headingDriftRadPerM, 1e-6)) return true
    if (prev.movingCount != next.movingCount) return true
    if (optChanged(prev.verticalAccuracyM, next.verticalAccuracyM, 1e-3)) return true
    if (optChanged(prev.stopNEff, next.stopNEff, 1e-3)) return true
    if (optChanged(prev.stopRho, next.stopRho, 1e-4)) return true
    if (prev.stopSource != next.stopSource) return true
    return false
}

private fun yawChanged(a: Double?, b: Double?): Boolean {
    if (a == null || b == null) return a != b
    return angDiff(a, b) > 1e-3
}

private fun optChanged(a: Double?, b: Double?, tol: Double): Boolean {
    if (a == null || b == null) return a != b
    return abs(a - b) > tol
}

private fun fieldChanged(prev: Double?, next: Double?): Boolean {
    if (next == null) return false
    if (prev == null) return true
    return abs(prev - next) >= 5.0
}


internal fun stillPair(a: RecordedLine, b: RecordedLine): Boolean {
    var evidence = false
    val arA = a.location?.arcore
    val arB = b.location?.arcore
    if (arA != null && arB != null) {
        val moved = hypot(arA.pose.tx - arB.pose.tx, arA.pose.tz - arB.pose.tz)
        if (moved >= STILL_M) return false
        evidence = true
    }
    val stepA = a.location?.steps
    val stepB = b.location?.steps
    if (stepA != null && stepB != null) {
        if (stepB.raw != stepA.raw) return false
        evidence = true
    }
    return evidence
}

/** A mapped radio, ranked surveyed > measured > estimated across current entries and legacy radios. */
internal fun rangedRadio(venue: VenueMap, bssid: String?, floorId: String? = null): VenueRadio? {
    val pt = knownPointForBssid(venue, bssid, floorId) ?: return null
    val mac = realMac(bssid) ?: return null
    return VenueRadio(
        bssid = pt.bssid.ifEmpty { mac },
        members = pt.members,
        ssids = emptyList(),
        x = pt.x,
        y = pt.y,
        radiusM = pt.sigmaH,
        estimate = pt.kind == "estimated",
        sourceRun = "",
        placed = true,
        otherFloor = pt.otherFloor,
        kind = pt.kind,
    )
}

/** A mapped UWB node from current entries or legacy radios/anchors, ranked surveyed > measured > estimated. */
internal fun rangedUwb(venue: VenueMap, address: String?, floorId: String? = null): Pair<Double, Double>? {
    val pt = knownPointForUwb(venue, address, floorId) ?: return null
    return pt.x to pt.y
}

internal fun surveyedRadio(venue: VenueMap, bssid: String?): VenueRadio? {
    val mac = realMac(bssid) ?: return null
    return venue.radios.firstOrNull { radio ->
        radio.placed && !radio.estimate && radio.x.isFinite() && radio.y.isFinite() &&
            (realMac(radio.bssid) == mac || radio.members.any { realMac(it) == mac })
    }
}

internal fun headingSpread(headings: List<Double>): Double? {
    if (headings.size < 2) return null
    var x = 0.0
    var y = 0.0
    for (heading in headings) {
        x += sin(heading)
        y += cos(heading)
    }
    val r = hypot(x, y) / headings.size.toDouble()
    if (r < 1e-9) return Math.PI
    return sqrt(-2.0 * kotlin.math.ln(r.coerceAtMost(1.0)))
}

internal fun gradeRank(grade: String): Int = when (grade) {
    GRADE_SOLID -> 3
    GRADE_STRONG -> 2
    GRADE_WEAK -> 1
    else -> 0
}

internal fun wrapPi(rad: Double): Double {
    var value = rad % (2.0 * Math.PI)
    if (value > Math.PI) value -= 2.0 * Math.PI
    if (value <= -Math.PI) value += 2.0 * Math.PI
    return value
}

internal fun angDiff(a: Double, b: Double): Double = abs(wrapPi(a - b))

internal data class TouchedPlacements(
    val closed: Map<StretchRef, StretchPlacement>,
    val drawn: Map<StretchRef, StretchPlacement>,
)

/**
 * Closed form and joint pass for [freshSeqs] and the stretches that use those lines.
 * Other stretches keep [closedKnown] and [drawnKnown]. Does not call [solvePlacements].
 */
internal fun solveTouched(
    lines: List<RecordedLine>,
    venues: Map<String, VenueMap>,
    settings: PlaceSettings,
    freshSeqs: Set<Int>,
    closedKnown: Map<StretchRef, StretchPlacement>,
    drawnKnown: Map<StretchRef, StretchPlacement>,
    rawFixes: List<RecordedLine>? = null,
): TouchedPlacements = nativeSolveTouched(lines, venues, settings, freshSeqs, closedKnown, drawnKnown, rawFixes)

