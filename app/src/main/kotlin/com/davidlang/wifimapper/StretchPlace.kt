package com.davidlang.wifimapper

import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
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
    val rssiMinAps: Int = WalkConstants.RSSI_MIN_APS,
    val rssiMinDbm: Int = WalkConstants.RSSI_MIN_DBM,
    val rssiAgreeDb: Double = WalkConstants.RSSI_AGREE_DB,
    val fieldUtMin: Double = WalkConstants.FIELD_UT_MIN,
    val fieldUtMax: Double = WalkConstants.FIELD_UT_MAX,
    val gpsResidualRms: Double = WalkConstants.GPS_RESIDUAL_RMS,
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

    private fun ref(line: RecordedLine, frame: String): StretchRef {
        return StretchRef(sourceRunOf(line), line.level, frame)
    }
}

/** Earliest placeable stretch of each source run, on any level. */
internal fun openingRefs(lines: List<RecordedLine>): Set<StretchRef> {
    val bestSeq = HashMap<String, Int>()
    val best = HashMap<String, StretchRef>()
    for (line in lines) {
        if (line.type == "rtt" || line.type == "uwb" || line.type == "ble" || line.type == "scan" || line.type == "placement") continue
        val placed = placeSample(line) ?: continue
        val run = sourceRunOf(line)
        val prev = bestSeq[run]
        if (prev != null && line.seq >= prev) continue
        bestSeq[run] = line.seq
        best[run] = StretchRef(run, line.level, placed.key)
    }
    return best.values.toSet()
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
    )
}

/** Opened-walk settings. No run line keeps [fallback]. A run line without the residual key uses 1.5. */
internal fun placeSettingsFromRun(lines: List<RecordedLine>, fallback: PlaceSettings): PlaceSettings {
    val info = lines.firstOrNull { it.runInfo != null }?.runInfo ?: return fallback
    return freezePlace(fallback, info, info.stepDriftM ?: fallback.stepDriftM)
}

/** Compass yaw from anchors, placements from [solved]. File placement lines are not read. */
fun placementIndexFrom(lines: List<RecordedLine>, solved: Map<StretchRef, StretchPlacement>): PlacementIndex {
    val yaw = HashMap<StretchRef, Double>()
    for (line in lines) {
        val anchor = line.anchor ?: continue
        val heading = anchor.heading ?: continue
        yaw[StretchRef(sourceRunOf(line), line.level, "ar:" + anchor.generation)] = -heading
    }
    return PlacementIndex(HashMap(solved), yaw, openingRefs(lines))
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
): OpenedWalk? {
    val solved = solvePlacements(lines, venues, settings)
    if (solved.isEmpty()) return null
    val map = LinkedHashMap<StretchRef, StretchPlacement>()
    for (item in solved) {
        map[StretchRef(item.run, item.level, item.placement.frame)] = item.placement
    }
    return OpenedWalk(placementIndexFrom(lines, map), map)
}

/** True when an explicit save has already recorded placements for this file. */
fun hasPlacementSave(lines: List<RecordedLine>): Boolean = lines.any { it.type == "placement_save" }

/** Latest placement per stretch already in the file. */
fun filePlacements(lines: List<RecordedLine>): Map<StretchRef, StretchPlacement> {
    val by = LinkedHashMap<StretchRef, StretchPlacement>()
    for (line in lines) {
        val placement = line.placement ?: continue
        val key = StretchRef(sourceRunOf(line), line.level, placement.frame)
        val prev = by[key]
        if (prev == null || placement.version >= prev.version) by[key] = placement
    }
    return by
}

/** Null when the file has no placement line. Drawing then keeps the recorded pose. */
fun placementIndexOf(lines: List<RecordedLine>): PlacementIndex? {
    if (lines.none { it.placement != null }) return null
    val by = LinkedHashMap<StretchRef, StretchPlacement>()
    for (line in lines) {
        val placement = line.placement ?: continue
        val key = StretchRef(sourceRunOf(line), line.level, placement.frame)
        val prev = by[key]
        if (prev == null || placement.version >= prev.version) by[key] = placement
    }
    val yaw = HashMap<StretchRef, Double>()
    for (line in lines) {
        val anchor = line.anchor ?: continue
        val heading = anchor.heading ?: continue
        yaw[StretchRef(sourceRunOf(line), line.level, "ar:" + anchor.generation)] = -heading
    }
    return PlacementIndex(by, yaw, openingRefs(lines))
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

/**
 * One placement per stretch. Older lines are not an input.
 * The closed-form pass does not use RTT, UWB, or RSSI. A scan line is read only for a beacon position.
 * A second pass refits GPS and may place a weaker stretch from RTT or UWB.
 */
/** RTT and UWB stored on a scan become the lines the solver already understands. */
internal fun withCarriedRanges(lines: List<RecordedLine>): List<RecordedLine> {
    if (lines.any { it.type == "rtt" || it.type == "uwb" }) return lines
    val extra = ArrayList<RecordedLine>()
    var n = 0
    for (line in lines) {
        if (line.type != "scan") continue
        for (obs in line.bssids.orEmpty()) {
            val fix = obs.rtt ?: continue
            n += 1
            extra += line.copy(
                seq = 1_000_000_000 + n,
                type = "rtt",
                bssids = null,
                rtt = fix,
                rttBssid = obs.bssid,
                association = null,
                stretchGrade = null,
                stretchYaw = null,
            )
        }
        val sightings = line.location?.uwb.orEmpty()
        for (sight in sightings) {
            n += 1
            extra += line.copy(
                seq = 1_000_000_000 + n,
                type = "uwb",
                bssids = null,
                uwbResult = sight,
                location = line.location?.copy(uwb = null),
                association = null,
            )
        }
    }
    return if (extra.isEmpty()) lines else lines + extra
}

fun solvePlacements(
    lines: List<RecordedLine>,
    venues: Map<String, VenueMap>,
    settings: PlaceSettings,
): List<SolvedStretch> {
    val expanded = withCarriedRanges(lines)
    if (expanded !== lines) return solvePlacements(expanded, venues, settings)
    if (countFullWalkSolves) fullWalkSolveCount.incrementAndGet()
    val groups = groupStretches(lines)
    val order = groups.keys.sortedBy { key -> groups.getValue(key).minOf { it.seq } }
    val opening = openingRefs(lines)
    var known = HashMap<StretchRef, StretchPlacement>()
    var round = 0
    while (round < 6) {
        val next = LinkedHashMap<StretchRef, StretchPlacement>()
        for (key in order) {
            val soFar = HashMap(known)
            soFar.putAll(next)
            val shared = sharedConstraints(key, groups, soFar, venues, lines)
            next[key] = solveOne(
                key,
                groups.getValue(key),
                lines,
                venues,
                settings,
                shared,
                soFar,
                key in opening,
            )
        }
        val changed = order.any { placementChanged(known[it], next.getValue(it)) }
        known = HashMap(next)
        round += 1
        if (!changed) break
    }
    val joint = jointPlacements(lines, venues, settings, order, groups, known)
    return order.map { SolvedStretch(it.run, it.level, joint.getValue(it)) }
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

private data class Constraint(
    val seq: Int,
    val seqs: List<Int>,
    val localX: Double,
    val localY: Double,
    val worldX: Double,
    val worldY: Double,
    val accuracyM: Double,
    val stop: StopStats? = null,
    val intoVenue: Boolean = false,
    val gps: Boolean = false,
    val utcMs: Long = 0L,
    val still: Boolean = false,
    val verticalAccuracyM: Double? = null,
)

private data class StopStats(val fixCount: Int, val spanMs: Long, val spreadM: Double, val accuracyM: Double)

private data class Reading(val yaw: Double, val quality: Double, val seqs: Set<Int>)

private fun solveOne(
    key: StretchRef,
    members: List<RecordedLine>,
    lines: List<RecordedLine>,
    venues: Map<String, VenueMap>,
    settings: PlaceSettings,
    shared: List<Constraint>,
    known: Map<StretchRef, StretchPlacement>,
    opening: Boolean = false,
): StretchPlacement {
    val venue = venues[key.level] ?: VenueMap.empty()
    val spread = headingSpread(members.mapNotNull { it.location?.heading })
    val field = anchorFieldUt(lines, key)
    val absolute = absoluteConstraints(key, members, lines, venue, settings, venues)
    val constraints = absolute + shared.filter { it.seq !in absolute.flatMap { row -> row.seqs }.toSet() }
    if (constraints.isNotEmpty()) {
        val into = if (constraints.any { it.intoVenue }) INTO_VENUE else INTO_WALK
        return fitConstraints(key, members, lines, settings, field, spread, constraints, into, opening)
    }
    if (key.frame.startsWith("ar:")) {
        return bridgeOrUnplaced(key, members, lines, settings, field, spread, known)
    }
    return base(key, GRADE_WEAK, 0.0, 0.0, 1.0, emptyList(), null, field, spread, null)
}

private fun Constraint.withoutDrift(rate: Double): Constraint {
    val (x, y) = undoHeadingDrift(localX, localY, rate)
    return copy(localX = x, localY = y)
}

private data class StepAlong(
    val x: Double,
    val y: Double,
    val heading: Double?,
    val sBefore: Double,
    val sAt: Double,
)

/**
 * One constant heading rate that fits the step track onto the fixes.
 * Two fixes keep the heading residual. Three or more use the rate whose undone track meets the fixes.
 * A straight walk with no bias returns null.
 */
private fun stepHeadingDrift(members: List<RecordedLine>, constraints: List<Constraint>): Double? {
    if (constraints.size < 2) return null
    val slope = headingResidualSlope(members, constraints)
    if (constraints.size < 3) return slope
    val fitted = leastSquaresDrift(constraints)
    if (!fitted.isFinite() || abs(fitted) < 1e-4) return null
    if (driftCost(constraints, fitted) + 1e-3 < driftCost(constraints, 0.0)) return fitted
    return null
}

/** Heading residual against distance. Null when the points do not show a slope. */
private fun headingResidualSlope(members: List<RecordedLine>, constraints: List<Constraint>): Double? {
    if (constraints.size < 2) return null
    val points = ArrayList<StepAlong>()
    var prevX = 0.0
    var prevY = 0.0
    var along = 0.0
    val steps = members.mapNotNull { line ->
        val step = line.location?.steps ?: return@mapNotNull null
        line.seq to step to (step.heading ?: line.location?.heading)
    }.sortedBy { it.first.first }
    for ((located, heading) in steps) {
        val step = located.second
        val ds = hypot(step.x - prevX, step.y - prevY)
        val sBefore = along
        along += ds
        points += StepAlong(step.x, step.y, heading, sBefore, along)
        prevX = step.x
        prevY = step.y
    }
    if (points.size < 2) return null
    val ordered = constraints.sortedBy { row ->
        points.minBy { hypot(it.x - row.localX, it.y - row.localY) }.sAt
    }
    val samplesS = ArrayList<Double>()
    val samplesR = ArrayList<Double>()
    for (i in 0 until ordered.size - 1) {
        val a = ordered[i]
        val b = ordered[i + 1]
        val chord = hypot(b.localX - a.localX, b.localY - a.localY)
        if (chord < 0.5) continue
        val hc = atan2(b.localX - a.localX, b.localY - a.localY)
        val pa = points.minBy { hypot(it.x - a.localX, it.y - a.localY) }
        val pb = points.minBy { hypot(it.x - b.localX, it.y - b.localY) }
        val lo = min(pa.sAt, pb.sAt)
        val hi = max(pa.sAt, pb.sAt)
        for (point in points) {
            if (point.sAt < lo - 1e-6 || point.sAt > hi + 1e-6) continue
            val heading = point.heading ?: continue
            if (!heading.isFinite()) continue
            samplesS += point.sBefore
            samplesR += wrapPi(heading - hc)
        }
    }
    if (samplesS.size < 2) return null
    val meanS = samplesS.average()
    val meanR = samplesR.average()
    var varS = 0.0
    var cov = 0.0
    for (i in samplesS.indices) {
        val ds = samplesS[i] - meanS
        varS += ds * ds
        cov += ds * (samplesR[i] - meanR)
    }
    if (varS < 1e-6) return null
    val slope = cov / varS
    if (!slope.isFinite() || abs(slope) < 1e-4) return null
    return slope
}

/** Metres of residual after undoing [rate] and fitting one similarity. */
private fun driftCost(rows: List<Constraint>, rate: Double): Double {
    val undone = if (abs(rate) < 1e-12) rows else rows.map { it.withoutDrift(rate) }
    val pair = farthestPair(undone) { it.localX to it.localY }
    val yaw = if (pair == null) {
        0.0
    } else {
        val lx = pair.second.localX - pair.first.localX
        val ly = pair.second.localY - pair.first.localY
        val wx = pair.second.worldX - pair.first.worldX
        val wy = pair.second.worldY - pair.first.worldY
        if (hypot(lx, ly) < 1e-9 || hypot(wx, wy) < 1e-9) 0.0 else wrapPi(atan2(wy, wx) - atan2(ly, lx))
    }
    val scale = if (pair == null) {
        1.0
    } else {
        val local = hypot(pair.second.localX - pair.first.localX, pair.second.localY - pair.first.localY)
        val world = hypot(pair.second.worldX - pair.first.worldX, pair.second.worldY - pair.first.worldY)
        if (local < 1e-9) 1.0 else world / local
    }
    val (tx, ty) = weightedConstraintTranslation(yaw, scale, undone)
    return residual(tx, ty, yaw, scale, undone)
}

/** Rate in rad/m that least-squares fits the undone step points onto the fixes. */
private fun leastSquaresDrift(rows: List<Constraint>): Double {
    var bestRate = 0.0
    var bestCost = driftCost(rows, 0.0)
    var rate = -0.2
    while (rate <= 0.2 + 1e-12) {
        val cost = driftCost(rows, rate)
        if (cost < bestCost) {
            bestCost = cost
            bestRate = rate
        }
        rate += 0.002
    }
    var left = bestRate - 0.004
    var right = bestRate + 0.004
    repeat(12) {
        val m1 = left + (right - left) / 3.0
        val m2 = right - (right - left) / 3.0
        if (driftCost(rows, m1) < driftCost(rows, m2)) right = m2 else left = m1
    }
    return (left + right) / 2.0
}

private fun fitConstraints(
    key: StretchRef,
    members: List<RecordedLine>,
    lines: List<RecordedLine>,
    settings: PlaceSettings,
    fieldUt: Double?,
    spread: Double?,
    constraints: List<Constraint>,
    into: String,
    opening: Boolean,
): StretchPlacement {
    val compass = compassYaw(lines, key)
    val compassQ = compassQuality(
        fieldUt,
        anchorQualitySpread(lines, key, spread),
        anchorAccuracy(lines, key),
        settings.fieldUtMin,
        settings.fieldUtMax,
    )
    fun closedFit(rows: List<Constraint>, rejected: List<RejectedFix>, allowExclude: Boolean): StretchPlacement {
        val drift = if (key.frame == "steps" && rows.size >= 2) stepHeadingDrift(members, rows) else null
        val fitRows = if (drift == null) rows else rows.map { it.withoutDrift(drift) }
        val (kept, dropped) = dropGpsOutliers(fitRows, key, settings)
        val choice = chooseDirection(directionReadings(kept), compass, compassQ, settings)
        val undirected = key.frame.startsWith("ar:") && kept.size < 2 && !choice.directionChosen
        if (kept.isEmpty() || (undirected && !opening)) {
            return base(key, GRADE_UNPLACED, 0.0, 0.0, 1.0, emptyList(), null, fieldUt, spread, null)
                .copy(rejected = rejected + dropped)
        }
        val geometryYaw = choice.yawRad ?: compass ?: 0.0
        val solvedScale = if (kept.size >= 2 && key.frame != "gps") farthestScale(kept) else 1.0
        val arcore = key.frame.startsWith("ar:")
        val rejectedScale = if (arcore && solvedScale.isFinite() && (solvedScale < settings.arcoreScaleMin || solvedScale > settings.arcoreScaleMax)) {
            solvedScale
        } else {
            null
        }
        val scale = when {
            rejectedScale != null -> 1.0
            key.frame == "gps" -> 1.0
            solvedScale.isFinite() && solvedScale > 0.05 -> solvedScale
            else -> 1.0
        }
        val (tx, ty) = weightedConstraintTranslation(geometryYaw, scale, kept)
        val gpsRows = kept.filter { it.gps }
        val otherRows = kept.filter { !it.gps }
        val gpsResidual = if (gpsRows.isNotEmpty()) normalizedResidual(tx, ty, geometryYaw, scale, gpsRows) else null
        val otherResidual = if (otherRows.size >= 2) residual(tx, ty, geometryYaw, scale, otherRows) else null
        val worstOther = otherRows.maxByOrNull { constraintError(tx, ty, geometryYaw, scale, it) }
        if (allowExclude && otherResidual != null && otherResidual > settings.residualWeakM && worstOther != null) {
            val err = constraintError(tx, ty, geometryYaw, scale, worstOther)
            val rest = rows.filter { it.seq != worstOther.seq && it.seqs.none { seq -> seq in worstOther.seqs } }
            val seqs = worstOther.seqs.ifEmpty { listOf(worstOther.seq) }.distinct()
            return closedFit(rest, rejected + dropped + seqs.map { RejectedFix(it, err, REJECT_RESIDUAL) }, false)
        }
        val grade = combinedGrade(gpsRows, otherRows, gpsResidual, otherResidual, choice, settings)
        val marked = ArrayList(rejected + dropped)
        if (otherResidual != null && otherResidual > settings.residualSolidM && worstOther != null) {
            val err = constraintError(tx, ty, geometryYaw, scale, worstOther)
            if (marked.none { it.seq == worstOther.seq && it.reason == REJECT_RESIDUAL }) {
                marked += RejectedFix(worstOther.seq, err, REJECT_RESIDUAL)
            }
        }
        val stop = kept.mapNotNull { it.stop }.maxByOrNull { it.fixCount }
        val stopRow = kept.filter { it.stop != null }.maxByOrNull { it.stop!!.fixCount }
        val moving = kept.filter { it.gps && it.stop == null }
        return StretchPlacement(
            version = 0,
            frame = key.frame,
            grade = grade,
            tx = tx,
            ty = ty,
            scale = scale,
            seqs = listedSeqs(kept),
            yawRad = choice.yawRad,
            residualM = gpsResidual ?: otherResidual,
            rejectedScale = rejectedScale,
            fieldUt = fieldUt?.takeIf { it.isFinite() },
            headingSpreadRad = spread,
            fixCount = stop?.fixCount,
            spanMs = stop?.spanMs,
            spreadM = stop?.spreadM,
            accuracyM = stop?.accuracyM,
            compassRejected = if (choice.rejected) true else null,
            rejectReason = choice.reason,
            rejected = marked,
            into = into,
            headingDriftRadPerM = if (kept.size >= 2) drift else null,
            movingCount = if (moving.isEmpty()) null else moving.size,
            verticalAccuracyM = stopRow?.verticalAccuracyM,
        )
    }
    return closedFit(constraints, emptyList(), true)
}

private fun combinedGrade(
    gpsRows: List<Constraint>,
    otherRows: List<Constraint>,
    gpsResidual: Double?,
    otherResidual: Double?,
    choice: DirectionChoice,
    settings: PlaceSettings,
): String {
    var gpsGrade: String? = null
    if (gpsRows.isNotEmpty()) {
        val pair = if (gpsRows.size >= 2) farthestPair(gpsRows) { it.worldX to it.worldY } else null
        val span = if (pair == null) 0.0 else hypot(pair.second.worldX - pair.first.worldX, pair.second.worldY - pair.first.worldY)
        val spanOk = pair != null && span > settings.gpsPairFactor * max(pair.first.accuracyM, pair.second.accuracyM)
        val norm = gpsResidual ?: 0.0
        var grade = when {
            gpsRows.size >= 2 && spanOk && norm <= settings.gpsResidualRms -> GRADE_SOLID
            choice.directionChosen -> GRADE_STRONG
            else -> GRADE_WEAK
        }
        if (gpsRows.size >= 2 && norm > settings.outlierSigma) grade = capGrade(grade, GRADE_WEAK)
        if (choice.undecided) grade = lowerGrade(grade)
        gpsGrade = grade
    }
    var otherGrade: String? = null
    if (otherRows.isNotEmpty()) {
        var grade = when {
            otherRows.size >= 2 -> GRADE_SOLID
            choice.directionChosen -> GRADE_STRONG
            else -> GRADE_WEAK
        }
        if (choice.undecided) grade = lowerGrade(grade)
        if (otherRows.size >= 2 && otherResidual != null && otherResidual > settings.residualSolidM) {
            grade = capGrade(grade, GRADE_STRONG)
        }
        if (otherRows.size >= 2 && otherResidual != null && otherResidual > settings.residualStrongM) {
            grade = capGrade(grade, GRADE_WEAK)
        }
        otherGrade = grade
    }
    val left = gpsGrade
    val right = otherGrade
    return when {
        left != null && right != null -> if (gradeRank(left) <= gradeRank(right)) left else right
        left != null -> left
        right != null -> right
        else -> GRADE_WEAK
    }
}

/** GPS points past outlier_sigma times their own accuracy are dropped before the grade. Reason stays omitted. */
private fun dropGpsOutliers(
    rows: List<Constraint>,
    key: StretchRef,
    settings: PlaceSettings,
): Pair<List<Constraint>, List<RejectedFix>> {
    var current = rows
    val marked = ArrayList<RejectedFix>()
    val guard = rows.size.coerceAtLeast(1)
    repeat(guard) {
        val gps = current.filter { it.gps }
        if (gps.size < 2) return current to marked
        val pair = farthestPair(gps) { it.localX to it.localY } ?: return current to marked
        val solvedScale = if (current.size >= 2 && key.frame != "gps") farthestScale(current) else 1.0
        val scale = when {
            key.frame.startsWith("ar:") && solvedScale.isFinite() &&
                (solvedScale < settings.arcoreScaleMin || solvedScale > settings.arcoreScaleMax) -> 1.0
            key.frame == "gps" -> 1.0
            solvedScale.isFinite() && solvedScale > 0.05 -> solvedScale
            else -> 1.0
        }
        val model = pairModel(pair.first, pair.second, scale)
        val worst = gps.maxByOrNull { gpsNorm(model, scale, it) } ?: return current to marked
        val err = constraintError(model.tx, model.ty, model.yaw, scale, worst)
        val limit = settings.outlierSigma * max(worst.accuracyM, 1e-6)
        if (err <= limit) return current to marked
        val defining = worst.seq == pair.first.seq || worst.seqs.any { seq -> seq == pair.first.seq || seq == pair.second.seq }
        if (defining) {
            val e1 = constraintError(model.tx, model.ty, model.yaw, scale, pair.first)
            val e2 = constraintError(model.tx, model.ty, model.yaw, scale, pair.second)
            if (e1 > settings.outlierSigma * max(pair.first.accuracyM, 1e-6) &&
                e2 > settings.outlierSigma * max(pair.second.accuracyM, 1e-6)
            ) {
                return current to marked
            }
        }
        val seqs = worst.seqs.ifEmpty { listOf(worst.seq) }.distinct()
        for (seq in seqs) {
            if (marked.none { it.seq == seq && it.reason == null }) marked += RejectedFix(seq, err, null)
        }
        val banned = seqs.toSet()
        current = current.filter { it.seq !in banned && it.seqs.none { seq -> seq in banned } }
    }
    return current to marked
}

private data class PairModel(val yaw: Double, val tx: Double, val ty: Double)

private fun pairModel(a: Constraint, b: Constraint, scale: Double): PairModel {
    val lx = b.localX - a.localX
    val ly = b.localY - a.localY
    val wx = b.worldX - a.worldX
    val wy = b.worldY - a.worldY
    val yaw = if (hypot(lx, ly) < 1e-9 || hypot(wx, wy) < 1e-9) 0.0 else wrapPi(atan2(wy, wx) - atan2(ly, lx))
    val (tx, ty) = weightedConstraintTranslation(yaw, scale, listOf(a, b))
    return PairModel(yaw, tx, ty)
}

private fun gpsNorm(model: PairModel, scale: Double, row: Constraint): Double {
    return constraintError(model.tx, model.ty, model.yaw, scale, row) / max(row.accuracyM, 1e-6)
}

private fun listedSeqs(rows: List<Constraint>): List<Int> {
    val seqs = ArrayList<Int>()
    for (row in rows) {
        if (!row.gps || row.stop != null) seqs += row.seqs.ifEmpty { listOf(row.seq) }
    }
    val moving = rows.filter { it.gps && it.stop == null }.sortedWith(compareBy({ it.utcMs }, { it.seq }))
    if (moving.isNotEmpty()) {
        seqs += moving.first().seqs.ifEmpty { listOf(moving.first().seq) }
        seqs += moving.last().seqs.ifEmpty { listOf(moving.last().seq) }
    }
    return seqs.distinct().sorted()
}

private fun weightedConstraintTranslation(yaw: Double, scale: Double, rows: List<Constraint>): Pair<Double, Double> {
    var wsum = 0.0
    var tx = 0.0
    var ty = 0.0
    val turn = Similarity(radians = yaw, scale = scale)
    for (row in rows) {
        val w = 1.0 / (row.accuracyM * row.accuracyM).coerceAtLeast(1e-6)
        val (rx, ry) = turn.apply(row.localX, row.localY)
        tx += w * (row.worldX - rx)
        ty += w * (row.worldY - ry)
        wsum += w
    }
    if (wsum <= 0.0) return 0.0 to 0.0
    return (tx / wsum) to (ty / wsum)
}

private fun normalizedResidual(tx: Double, ty: Double, yaw: Double, scale: Double, rows: List<Constraint>): Double {
    var sum = 0.0
    for (row in rows) {
        val ratio = constraintError(tx, ty, yaw, scale, row) / max(row.accuracyM, 1e-6)
        sum += ratio * ratio
    }
    return sqrt(sum / rows.size.toDouble())
}

private data class DirectionChoice(
    val yawRad: Double?,
    val rejected: Boolean,
    val reason: String?,
    val undecided: Boolean,
    val directionChosen: Boolean,
)

private fun chooseDirection(
    readings: List<Reading>,
    compass: Double?,
    compassQ: Double,
    settings: PlaceSettings,
): DirectionChoice {
    val limit = Math.toRadians(settings.directionDisagreeDeg)
    if (compass == null) {
        if (readings.isEmpty()) {
            return DirectionChoice(null, false, null, false, false)
        }
        val group = largestAgreeing(readings, limit)
        if (group.size == readings.size && readings.size >= 1 && groupAgree(group, limit)) {
            return DirectionChoice(circMean(group.map { it.yaw }), false, null, false, true)
        }
        if (!groupAgree(readings, limit)) {
            return DirectionChoice(null, false, null, true, false)
        }
        return DirectionChoice(circMean(readings.map { it.yaw }), false, null, false, true)
    }
    val disagree = readings.filter { angDiff(it.yaw, compass) > limit }
    if (disagree.isEmpty()) {
        return DirectionChoice(null, false, null, false, true)
    }
    val independent = independentAgreeing(disagree, limit)
    if (independent != null) {
        return DirectionChoice(circMean(independent.map { it.yaw }), true, "two_directions", false, true)
    }
    val best = disagree.maxByOrNull { it.quality }
    if (best != null && best.quality >= 2.0 * compassQ) {
        return DirectionChoice(best.yaw, true, "quality", false, true)
    }
    return DirectionChoice(null, false, null, true, false)
}

private fun groupAgree(readings: List<Reading>, limit: Double): Boolean {
    for (i in readings.indices) {
        for (j in i + 1 until readings.size) {
            if (angDiff(readings[i].yaw, readings[j].yaw) > limit) return false
        }
    }
    return true
}

private fun largestAgreeing(readings: List<Reading>, limit: Double): List<Reading> {
    var best = emptyList<Reading>()
    for (seed in readings) {
        val group = readings.filter { angDiff(it.yaw, seed.yaw) <= limit }
        if (!groupAgree(group, limit)) continue
        if (group.size > best.size) best = group
    }
    return best
}

/** Largest set that agrees and contains two readings with no shared constraint. */
private fun independentAgreeing(readings: List<Reading>, limit: Double): List<Reading>? {
    var best: List<Reading>? = null
    for (seed in readings) {
        val group = readings.filter { angDiff(it.yaw, seed.yaw) <= limit }
        if (!groupAgree(group, limit) || !twoIndependent(group)) continue
        if (best == null || group.size > best.size) best = group
    }
    return best
}

/** Two readings are independent when they share no constraint. */
private fun twoIndependent(readings: List<Reading>): Boolean {
    for (i in readings.indices) {
        val left = readings[i].seqs
        for (j in i + 1 until readings.size) {
            if (left.none { it in readings[j].seqs }) return true
        }
    }
    return false
}

private fun directionReadings(constraints: List<Constraint>): List<Reading> {
    val ordered = constraints.sortedWith(compareBy({ it.utcMs }, { it.seq }))
    val out = ArrayList<Reading>()
    for (i in 0 until ordered.size - 1) {
        val a = ordered[i]
        val b = ordered[i + 1]
        val lx = b.localX - a.localX
        val ly = b.localY - a.localY
        val wx = b.worldX - a.worldX
        val wy = b.worldY - a.worldY
        val local = hypot(lx, ly)
        val world = hypot(wx, wy)
        if (local < 0.5 || world < 0.5) continue
        val yaw = wrapPi(atan2(wy, wx) - atan2(ly, lx))
        val acc = max(max(a.accuracyM, b.accuracyM), 0.5)
        out += Reading(yaw, world / acc, (a.seqs + b.seqs).toSet())
    }
    return out
}

private fun farthestScale(constraints: List<Constraint>): Double {
    val pair = farthestPair(constraints) { it.localX to it.localY } ?: return 1.0
    val local = hypot(pair.second.localX - pair.first.localX, pair.second.localY - pair.first.localY)
    if (local < 1e-9) return 1.0
    val world = hypot(pair.second.worldX - pair.first.worldX, pair.second.worldY - pair.first.worldY)
    return world / local
}

private data class HullPt(val x: Double, val y: Double, val index: Int)

/** Farthest pair in the chosen plane. Convex hull, then rotating calipers. */
private fun farthestPair(
    rows: List<Constraint>,
    xy: (Constraint) -> Pair<Double, Double>,
): Pair<Constraint, Constraint>? {
    if (rows.size < 2) return null
    val points = rows.mapIndexed { index, row ->
        val (x, y) = xy(row)
        HullPt(x, y, index)
    }
    val hull = convexHull(points)
    if (hull.size < 2) return null
    if (hull.size == 2) return rows[hull[0].index] to rows[hull[1].index]
    var bestD = -1.0
    var bestI = hull[0].index
    var bestJ = hull[1].index
    var j = 1
    val n = hull.size
    var spins = 0
    for (i in hull.indices) {
        val next = hull[(i + 1) % n]
        var steps = 0
        while (steps < n) {
            val jn = (j + 1) % n
            val farther = abs(hullCross(hull[i], next, hull[jn])) > abs(hullCross(hull[i], next, hull[j]))
            if (!farther) break
            j = jn
            steps += 1
            spins += 1
            if (spins > n * n) break
        }
        val d = hypot(hull[i].x - hull[j].x, hull[i].y - hull[j].y)
        if (d > bestD) {
            bestD = d
            bestI = hull[i].index
            bestJ = hull[j].index
        }
    }
    if (bestI == bestJ) return null
    return rows[bestI] to rows[bestJ]
}

private fun hullCross(o: HullPt, a: HullPt, b: HullPt): Double {
    return (a.x - o.x) * (b.y - o.y) - (a.y - o.y) * (b.x - o.x)
}

private fun convexHull(points: List<HullPt>): List<HullPt> {
    val sorted = points.sortedWith(compareBy({ it.x }, { it.y }, { it.index }))
    if (sorted.size <= 2) return sorted
    val lower = ArrayList<HullPt>()
    for (point in sorted) {
        while (lower.size >= 2 && hullCross(lower[lower.size - 2], lower.last(), point) <= 0.0) {
            lower.removeAt(lower.lastIndex)
        }
        lower.add(point)
    }
    val upper = ArrayList<HullPt>()
    for (point in sorted.asReversed()) {
        while (upper.size >= 2 && hullCross(upper[upper.size - 2], upper.last(), point) <= 0.0) {
            upper.removeAt(upper.lastIndex)
        }
        upper.add(point)
    }
    lower.removeAt(lower.lastIndex)
    upper.removeAt(upper.lastIndex)
    lower.addAll(upper)
    return if (lower.size >= 2) lower else sorted
}

private fun residual(tx: Double, ty: Double, yaw: Double, scale: Double, constraints: List<Constraint>): Double {
    var sum = 0.0
    for (row in constraints) {
        val err = constraintError(tx, ty, yaw, scale, row)
        sum += err * err
    }
    return sqrt(sum / constraints.size.toDouble())
}

private fun constraintError(tx: Double, ty: Double, yaw: Double, scale: Double, row: Constraint): Double {
    val (x, y) = Similarity(tx, ty, yaw, scale).apply(row.localX, row.localY)
    return hypot(x - row.worldX, y - row.worldY)
}

private fun bridgeOrUnplaced(
    key: StretchRef,
    members: List<RecordedLine>,
    lines: List<RecordedLine>,
    settings: PlaceSettings,
    fieldUt: Double?,
    spread: Double?,
    known: Map<StretchRef, StretchPlacement>,
): StretchPlacement {
    val first = members.filter { it.type == "position" }.minByOrNull { it.seq } ?: members.minBy { it.seq }
    if (!earlierStretch(key, members, lines)) {
        return openingPlacement(key, first, lines, fieldUt, spread)
    }
    val drift = first.location?.stepDriftM ?: 0.0
    if (drift > settings.stepDriftM) {
        return base(key, GRADE_UNPLACED, 0.0, 0.0, 1.0, emptyList(), null, fieldUt, spread, null)
    }
    val prev = previousStretch(key, members, lines, known) ?: run {
        return base(key, GRADE_UNPLACED, 0.0, 0.0, 1.0, emptyList(), null, fieldUt, spread, null)
    }
    val end = prev.second
    val endPlaced = placeSample(end) ?: run {
        return base(key, GRADE_UNPLACED, 0.0, 0.0, 1.0, emptyList(), null, fieldUt, spread, null)
    }
    val placement = prev.first
    val yaw = placement.yawRad ?: compassYaw(lines, StretchRef(key.run, key.level, placement.frame)) ?: 0.0
    val (ex, ey) = applyPlacement(placement, endPlaced.x, endPlaced.y, yaw)
    val startSteps = first.location?.steps
    val endSteps = end.location?.steps
    val dx = if (startSteps != null && endSteps != null) startSteps.x - endSteps.x else 0.0
    val dy = if (startSteps != null && endSteps != null) startSteps.y - endSteps.y else 0.0
    val local = placeSample(first) ?: endPlaced
    val destX = ex + dx
    val destY = ey + dy
    val compass = compassYaw(lines, key) ?: 0.0
    val turned = Similarity(radians = compass).apply(local.x, local.y)
    val tx = destX - turned.first
    val ty = destY - turned.second
    return base(key, GRADE_WEAK, tx, ty, 1.0, listOf(end.seq, first.seq).distinct().sorted(), null, fieldUt, spread, null)
        .copy(bridge = true, into = placement.into ?: INTO_WALK)
}

/** The earliest stretch on this run and level. Its origin is the first pose. Its yaw is the compass anchor. */
private fun openingPlacement(
    key: StretchRef,
    first: RecordedLine,
    lines: List<RecordedLine>,
    fieldUt: Double?,
    spread: Double?,
): StretchPlacement {
    val compass = compassYaw(lines, key) ?: 0.0
    val local = placeSample(first)
    val turned = if (local == null) 0.0 to 0.0 else Similarity(radians = compass).apply(local.x, local.y)
    val anchor = anchorLine(lines, key)?.seq
    val seqs = listOfNotNull(anchor, first.seq).distinct().sorted()
    return base(key, GRADE_WEAK, -turned.first, -turned.second, 1.0, seqs, null, fieldUt, spread, null)
}

private fun earlierStretch(key: StretchRef, members: List<RecordedLine>, lines: List<RecordedLine>): Boolean {
    val start = members.minOf { it.seq }
    for (line in lines) {
        if (line.type == "rtt" || line.type == "uwb" || line.type == "ble" || line.type == "scan") continue
        if (sourceRunOf(line) != key.run || line.level != key.level) continue
        if (line.seq >= start) continue
        val placed = placeSample(line) ?: continue
        if (placed.key != key.frame) return true
    }
    return false
}

private fun anchorLine(lines: List<RecordedLine>, key: StretchRef): RecordedLine? {
    if (!key.frame.startsWith("ar:")) return null
    val generation = key.frame.removePrefix("ar:").toIntOrNull() ?: return null
    return lines.firstOrNull { line ->
        line.type == "anchor" &&
            line.level == key.level &&
            sourceRunOf(line) == key.run &&
            line.anchor?.generation == generation
    }
}

private fun previousStretch(
    key: StretchRef,
    members: List<RecordedLine>,
    lines: List<RecordedLine>,
    known: Map<StretchRef, StretchPlacement>,
): Pair<StretchPlacement, RecordedLine>? {
    val start = members.minOf { it.seq }
    var best: Pair<StretchPlacement, RecordedLine>? = null
    val seen = HashMap<StretchRef, RecordedLine>()
    for (line in lines) {
        if (sourceRunOf(line) != key.run || line.level != key.level) continue
        if (line.seq >= start) continue
        val placed = placeSample(line) ?: continue
        if (placed.key == key.frame) continue
        val ref = StretchRef(key.run, key.level, placed.key)
        val prev = seen[ref]
        if (prev == null || line.seq >= prev.seq) seen[ref] = line
    }
    for ((ref, line) in seen) {
        val placement = known[ref] ?: continue
        if (placement.grade == GRADE_UNPLACED) continue
        val current = best
        if (current == null || line.seq > current.second.seq) best = placement to line
    }
    return best
}

private fun base(
    key: StretchRef,
    grade: String,
    tx: Double,
    ty: Double,
    scale: Double,
    seqs: List<Int>,
    yaw: Double?,
    fieldUt: Double?,
    spread: Double?,
    stop: StopStats?,
): StretchPlacement {
    return StretchPlacement(
        version = 0,
        frame = key.frame,
        grade = grade,
        tx = tx,
        ty = ty,
        scale = scale,
        seqs = seqs,
        yawRad = yaw,
        fieldUt = fieldUt?.takeIf { it.isFinite() },
        headingSpreadRad = spread,
        fixCount = stop?.fixCount,
        spanMs = stop?.spanMs,
        spreadM = stop?.spreadM,
        accuracyM = stop?.accuracyM,
        into = INTO_WALK,
    )
}

private fun absoluteConstraints(
    key: StretchRef,
    members: List<RecordedLine>,
    lines: List<RecordedLine>,
    venue: VenueMap,
    settings: PlaceSettings,
    venues: Map<String, VenueMap> = emptyMap(),
): List<Constraint> {
    val fixes = collapseGpsTimes(gpsObservations(members, settings, venue))
    val gps = assembleGps(fixes, members, settings)
    val tied = venue.gps.isNotEmpty()
    val survey = ArrayList<Constraint>()
    for (line in lines) {
        if (line.type != "mark" || line.level != key.level || sourceRunOf(line) != key.run) continue
        val local = placeSample(line) ?: continue
        if (local.key != key.frame) continue
        val decision = surveyDecision(line, key, lines, venue, venues, settings)
        val radio = decision.radio ?: continue
        survey += Constraint(
            line.seq,
            listOf(line.seq),
            local.x,
            local.y,
            radio.x,
            radio.y,
            max(radio.radiusM, 0.5),
            intoVenue = true,
            utcMs = line.clocks.utcMs,
        )
    }
    val out = ArrayList<Constraint>()
    val omitGps = !tied && survey.isNotEmpty()
    if (!omitGps) {
        out += if (tied) gps.map { it.copy(intoVenue = true) } else gps
    }
    out += survey
    return out
}

/** A moving fix stays its own constraint. Averaging happens only inside a stop, then the adjacent fix may join it. */
private fun assembleGps(
    fixes: List<FixObs>,
    members: List<RecordedLine>,
    settings: PlaceSettings,
): List<Constraint> {
    val consumed = HashSet<Int>()
    val stops = ArrayList<Constraint>()
    for (span in stillSpans(members.filter { it.type == "position" }.sortedBy { it.seq })) {
        val spanSeqs = span.seqs.toSet()
        val inStop = fixes.filter { fix ->
            fix.timeMs != null && fix.seqs.any { it in spanSeqs }
        }
        if (inStop.size < 2) continue
        inStop.forEach { fix -> consumed.addAll(fix.seqs) }
        stops += stopConstraint(inStop)
    }
    val ordered = fixes.filter { it.timeMs != null }.sortedWith(compareBy({ it.utcMs }, { it.seq }))
    for (index in stops.indices) {
        var stop = stops[index]
        val membersOf = ordered.filter { fix -> fix.seqs.any { seq -> seq in stop.seqs } }
        if (membersOf.isEmpty()) continue
        val minU = membersOf.minOf { it.utcMs }
        val maxU = membersOf.maxOf { it.utcMs }
        val prev = ordered.lastOrNull { it.utcMs < minU && it.seqs.none { seq -> seq in consumed } }
        stop = joinNeighbor(stop, prev, settings, consumed) 
        val next = ordered.firstOrNull { it.utcMs > maxU && it.seqs.none { seq -> seq in consumed } }
        stop = joinNeighbor(stop, next, settings, consumed)
        stops[index] = stop
    }
    val moving = ordered.filter { it.seqs.none { seq -> seq in consumed } }.map { movingConstraint(it) }
    val apart = fixes.filter { it.timeMs == null }.map { loneFix(it) }
    return stops + moving + apart
}

private fun joinNeighbor(
    stop: Constraint,
    fix: FixObs?,
    settings: PlaceSettings,
    consumed: MutableSet<Int>,
): Constraint {
    if (!stop.still || fix == null) return stop
    if (fix.seqs.any { it in consumed }) return stop
    val dist = hypot(fix.east - stop.worldX, fix.north - stop.worldY)
    val limit = settings.gpsPairFactor * max(fix.accuracy, stop.accuracyM)
    if (dist > limit) return stop
    consumed.addAll(fix.seqs)
    return stop.copy(seqs = (stop.seqs + fix.seqs).distinct().sorted())
}

private fun movingConstraint(fix: FixObs): Constraint {
    val repeated = fix.lineCount > 1
    return Constraint(
        fix.seqs.minOrNull() ?: fix.seq,
        fix.seqs,
        fix.localX,
        fix.localY,
        fix.east,
        fix.north,
        fix.accuracy,
        stop = if (repeated) StopStats(1, fix.spanMs, 0.0, fix.accuracy) else null,
        gps = true,
        utcMs = fix.timeMs ?: fix.utcMs,
        verticalAccuracyM = fix.verticalAccuracy,
    )
}

private data class FixObs(
    val seq: Int,
    val utcMs: Long,
    val monoUs: Long,
    val localX: Double,
    val localY: Double,
    val east: Double,
    val north: Double,
    val accuracy: Double,
    val differential: Boolean = false,
    val timeMs: Long? = null,
    val seqs: List<Int> = listOf(seq),
    val lineCount: Int = 1,
    val spanMs: Long = 0L,
    val verticalAccuracy: Double? = null,
    val altitude: Double? = null,
)

private data class GoodFix(val east: Double, val north: Double, val accuracy: Double)

private fun goodFix(line: RecordedLine, settings: PlaceSettings): GoodFix? {
    val loc = line.location ?: return null
    val gps = loc.gps ?: return null
    val acc = gps.accuracyM ?: return null
    if (!acc.isFinite() || acc < 0.0 || acc > settings.gpsAnchorM) return null
    val east = loc.gpsEastM ?: return null
    val north = loc.gpsNorthM ?: return null
    if (!east.isFinite() || !north.isFinite()) return null
    return GoodFix(east, north, acc)
}

private data class StillSpan(val startMono: Long, val endMono: Long, val seqs: List<Int>)

private fun stillSpans(positions: List<RecordedLine>): List<StillSpan> {
    val spans = ArrayList<StillSpan>()
    var i = 0
    while (i < positions.size) {
        var j = i
        while (j + 1 < positions.size && stillPair(positions[j], positions[j + 1])) j++
        if (j > i) {
            val rows = positions.subList(i, j + 1)
            spans += StillSpan(rows.first().clocks.monoUs, rows.last().clocks.monoUs, rows.map { it.seq })
        }
        i = j + 1
    }
    return spans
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

private fun stopConstraint(fixes: List<FixObs>): Constraint {
    val n = fixes.size.toDouble()
    var east = 0.0
    var north = 0.0
    var lx = 0.0
    var ly = 0.0
    var acc = 0.0
    for (fix in fixes) {
        east += fix.east
        north += fix.north
        lx += fix.localX
        ly += fix.localY
        acc += fix.accuracy
    }
    east /= n
    north /= n
    lx /= n
    ly /= n
    acc /= n
    var spread = 0.0
    for (fix in fixes) {
        spread = max(spread, hypot(fix.east - east, fix.north - north))
    }
    val accuracy = max(acc, spread)
    val span = fixes.maxOf { it.utcMs } - fixes.minOf { it.utcMs }
    val seqs = fixes.flatMap { it.seqs }.distinct().sorted()
    val verts = fixes.mapNotNull { it.verticalAccuracy }
    val vertical = if (verts.isEmpty()) {
        null
    } else {
        val meanV = verts.average()
        val alts = fixes.mapNotNull { it.altitude }
        var spreadV = 0.0
        if (alts.isNotEmpty()) {
            val meanA = alts.average()
            for (alt in alts) spreadV = max(spreadV, abs(alt - meanA))
        }
        max(meanV, spreadV)
    }
    return Constraint(
        seqs.first(),
        seqs,
        lx,
        ly,
        east,
        north,
        accuracy,
        StopStats(fixes.size, span, spread, accuracy),
        gps = true,
        utcMs = fixes.minOf { it.utcMs },
        still = true,
        verticalAccuracyM = vertical,
    )
}

/** One `time_ms` is one fix. A missing time stays apart and is not merged. */
private fun collapseGpsTimes(fixes: List<FixObs>): List<FixObs> {
    val timed = LinkedHashMap<Long, MutableList<FixObs>>()
    val apart = ArrayList<FixObs>()
    for (fix in fixes) {
        val time = fix.timeMs
        if (time == null) apart += fix else timed.getOrPut(time) { ArrayList() }.add(fix)
    }
    val out = ArrayList<FixObs>(timed.size + apart.size)
    for ((time, group) in timed) out += collapseOneTime(time, group)
    out += apart
    return out
}

/** Local pose is the line closest to the fix time. A differential fix supplies the world point. */
private fun collapseOneTime(time: Long, group: List<FixObs>): FixObs {
    val local = group.minWith(compareBy<FixObs>({ abs(it.utcMs - time) }, { it.seq }))
    val world = group.filter { it.differential }.minWithOrNull(
        compareBy<FixObs>({ abs(it.utcMs - time) }, { it.accuracy }, { it.seq }),
    ) ?: local
    return local.copy(
        east = world.east,
        north = world.north,
        accuracy = world.accuracy,
        differential = world.differential,
        timeMs = time,
        seqs = group.map { it.seq }.distinct().sorted(),
        lineCount = group.size,
        spanMs = group.maxOf { it.utcMs } - group.minOf { it.utcMs },
        verticalAccuracy = world.verticalAccuracy,
        altitude = world.altitude,
    )
}

private fun gpsObservations(
    members: List<RecordedLine>,
    settings: PlaceSettings,
    venue: VenueMap = VenueMap.empty(),
    frame: String? = null,
): List<FixObs> {
    val out = ArrayList<FixObs>()
    for (line in members) {
        val gps = goodFix(line, settings) ?: continue
        val own = placeSample(line) ?: continue
        if (frame != null && own.key != frame) continue
        val local = pairedLocal(line, members, own.key) ?: continue
        val world = gpsWorld(line, gps.east, gps.north, venue)
        val fix = line.location?.gps
        out += FixObs(
            line.seq,
            line.clocks.utcMs,
            line.clocks.monoUs,
            local.first,
            local.second,
            world.first,
            world.second,
            gps.accuracy,
            fix?.source == "differential",
            fix?.timeMs,
            verticalAccuracy = fix?.verticalAccuracyM,
            altitude = fix?.altitudeM,
        )
    }
    return out
}

/**
 * Interpolate between poses whose mono_us surrounds the fix elapsed realtime, inside 2 seconds.
 * A wider gap keeps the carrying line. An old fix with no elapsed realtime uses the nearest pose by utc.
 */
private fun pairedLocal(line: RecordedLine, members: List<RecordedLine>, frame: String): Pair<Double, Double>? {
    val own = placeSample(line) ?: return null
    if (own.key != frame) return null
    val elapsed = line.location?.gps?.elapsedRealtimeMs
    val poses = ArrayList<Pair<RecordedLine, Placed>>()
    for (row in members) {
        val placed = placeSample(row) ?: continue
        if (placed.key != frame) continue
        poses += row to placed
    }
    if (poses.isEmpty()) return own.x to own.y
    if (elapsed == null) {
        val target = line.location?.gps?.timeMs ?: line.clocks.utcMs
        val nearest = poses.minByOrNull { abs(it.first.clocks.utcMs - target) } ?: return own.x to own.y
        return nearest.second.x to nearest.second.y
    }
    val target = elapsed * 1000L
    val before = poses.filter { it.first.clocks.monoUs <= target }.maxByOrNull { it.first.clocks.monoUs }
    val after = poses.filter { it.first.clocks.monoUs >= target }.minByOrNull { it.first.clocks.monoUs }
    if (before == null || after == null) return own.x to own.y
    val span = after.first.clocks.monoUs - before.first.clocks.monoUs
    if (span > WalkConstants.SOURCE_MAX_AGE_NS / 1000L) return own.x to own.y
    if (span <= 0L) return before.second.x to before.second.y
    val t = (target - before.first.clocks.monoUs).toDouble() / span.toDouble()
    val x = before.second.x + (after.second.x - before.second.x) * t
    val y = before.second.y + (after.second.y - before.second.y) * t
    return x to y
}

/** Venue x/y when the venue has a GPS tie. Otherwise the walk-local east/north. */
private fun gpsWorld(line: RecordedLine, east: Double, north: Double, venue: VenueMap): Pair<Double, Double> {
    val fix = line.location?.gps
    if (fix != null && venue.gps.isNotEmpty()) {
        venueTiePoint(fix.lat, fix.lon, venue.gps)?.let { return it }
    }
    return east to north
}

private fun loneFix(fix: FixObs): Constraint {
    return Constraint(
        fix.seq,
        fix.seqs,
        fix.localX,
        fix.localY,
        fix.east,
        fix.north,
        fix.accuracy,
        gps = true,
        utcMs = fix.utcMs,
        verticalAccuracyM = fix.verticalAccuracy,
    )
}

internal fun surveyedRadio(venue: VenueMap, bssid: String?): VenueRadio? {
    val mac = realMac(bssid) ?: return null
    return venue.radios.firstOrNull { radio ->
        radio.placed && !radio.estimate && radio.x.isFinite() && radio.y.isFinite() &&
            (realMac(radio.bssid) == mac || radio.members.any { realMac(it) == mac })
    }
}

private fun sharedConstraints(
    key: StretchRef,
    groups: Map<StretchRef, List<RecordedLine>>,
    known: Map<StretchRef, StretchPlacement>,
    venues: Map<String, VenueMap>,
    lines: List<RecordedLine>,
): List<Constraint> {
    val venue = venues[key.level] ?: VenueMap.empty()
    val marks = groups[key].orEmpty().filter { it.type == "mark" }
    val out = ArrayList<Constraint>()
    for (mark in marks) {
        val local = placeSample(mark) ?: continue
        if (local.key != key.frame) continue
        val label = mark.markLabel?.takeIf { it.isNotBlank() }
        if (label != null) {
            val linked = linkedPlacement(key, label, null, groups, known, lines)
            if (linked != null) {
                out += Constraint(
                    mark.seq,
                    listOf(mark.seq),
                    local.x,
                    local.y,
                    linked.second.first,
                    linked.second.second,
                    1.0,
                    intoVenue = linked.first.into == INTO_VENUE,
                    utcMs = mark.clocks.utcMs,
                )
                continue
            }
        }
        val mac = realMac(mark.markBssid) ?: continue
        if (surveyedRadio(venue, mac) == null) continue
        val linked = linkedPlacement(key, null, mac, groups, known, lines) ?: continue
        out += Constraint(
            mark.seq,
            listOf(mark.seq),
            local.x,
            local.y,
            linked.second.first,
            linked.second.second,
            1.0,
            intoVenue = linked.first.into == INTO_VENUE,
            utcMs = mark.clocks.utcMs,
        )
    }
    return out
}

private fun linkedPlacement(
    key: StretchRef,
    label: String?,
    mac: String?,
    groups: Map<StretchRef, List<RecordedLine>>,
    known: Map<StretchRef, StretchPlacement>,
    lines: List<RecordedLine>,
): Pair<StretchPlacement, Pair<Double, Double>>? {
    for ((otherKey, rows) in groups) {
        if (otherKey == key || otherKey.level != key.level || otherKey.run != key.run) continue
        val placement = known[otherKey] ?: continue
        if (placement.grade != GRADE_STRONG && placement.grade != GRADE_SOLID) continue
        for (row in rows) {
            if (row.type != "mark") continue
            val labelOk = label != null && row.markLabel == label
            val macOk = mac != null && realMac(row.markBssid) == mac
            if (!labelOk && !macOk) continue
            val local = placeSample(row) ?: continue
            val yaw = placement.yawRad ?: compassYaw(lines, otherKey) ?: 0.0
            return placement to applyPlacement(placement, local.x, local.y, yaw)
        }
    }
    return null
}

private fun compassYaw(lines: List<RecordedLine>, key: StretchRef): Double? {
    if (key.frame == "steps" || key.frame == "gps") return 0.0
    if (!key.frame.startsWith("ar:")) return null
    val generation = key.frame.removePrefix("ar:").toIntOrNull() ?: return null
    val heading = lines.firstOrNull { line ->
        line.level == key.level && sourceRunOf(line) == key.run && line.anchor?.generation == generation
    }?.anchor?.heading ?: return null
    return -heading
}

/** The magnitude stored on this stretch's anchor. A missing key is not another stretch's field. */
private fun anchorFieldUt(lines: List<RecordedLine>, key: StretchRef): Double? {
    return anchorLine(lines, key)?.anchor?.fieldUt?.takeIf { it.isFinite() }
}

/** Spread stored on the anchor. An older anchor keeps the stretch's own heading spread. */
private fun anchorQualitySpread(lines: List<RecordedLine>, key: StretchRef, memberSpread: Double?): Double? {
    val stored = anchorLine(lines, key)?.anchor?.fieldSpreadRad
    return if (stored != null && stored.isFinite()) stored else memberSpread
}

private fun anchorAccuracy(lines: List<RecordedLine>, key: StretchRef): Double? {
    if (!key.frame.startsWith("ar:")) return null
    val generation = key.frame.removePrefix("ar:").toIntOrNull() ?: return null
    return lines.firstOrNull { line ->
        line.level == key.level && sourceRunOf(line) == key.run && line.anchor?.generation == generation
    }?.anchor?.headingAccuracyRad
}

private fun compassQuality(
    fieldUt: Double?,
    spread: Double?,
    accuracy: Double?,
    fieldMin: Double,
    fieldMax: Double,
): Double {
    var quality = COMPASS_QUALITY
    val low = min(fieldMin, fieldMax)
    val high = max(fieldMin, fieldMax)
    if (fieldUt != null && fieldUt.isFinite() && low > 0.0 && (fieldUt < low || fieldUt > high)) {
        val excess = if (fieldUt < low) low - fieldUt else fieldUt - high
        quality *= low / (low + excess)
    }
    val wobble = spread ?: accuracy
    if (wobble != null && wobble.isFinite() && wobble > 0.0) quality *= 1.0 / (1.0 + wobble)
    return quality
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

private fun lowerGrade(grade: String): String = when (grade) {
    GRADE_SOLID -> GRADE_STRONG
    GRADE_STRONG -> GRADE_WEAK
    else -> grade
}

internal fun gradeRank(grade: String): Int = when (grade) {
    GRADE_SOLID -> 3
    GRADE_STRONG -> 2
    GRADE_WEAK -> 1
    else -> 0
}

private fun capGrade(grade: String, cap: String): String {
    return if (gradeRank(grade) > gradeRank(cap)) cap else grade
}

private fun circMean(yaws: List<Double>): Double {
    var x = 0.0
    var y = 0.0
    for (yaw in yaws) {
        x += cos(yaw)
        y += sin(yaw)
    }
    return atan2(y, x)
}

internal fun wrapPi(rad: Double): Double {
    var value = rad % (2.0 * Math.PI)
    if (value > Math.PI) value -= 2.0 * Math.PI
    if (value <= -Math.PI) value += 2.0 * Math.PI
    return value
}

internal fun angDiff(a: Double, b: Double): Double = abs(wrapPi(a - b))

private enum class PointKind { GPS, SURVEY }

private data class WPoint(
    val seq: Int,
    val localX: Double,
    val localY: Double,
    val worldX: Double,
    val worldY: Double,
    val weight: Double,
    val accuracyM: Double,
    val kind: PointKind,
)

private data class Refit(val placement: StretchPlacement, val measured: Boolean)

private data class RangeSample(
    val seq: Int,
    val px: Double,
    val py: Double,
    val lx: Double,
    val ly: Double,
    val distance: Double,
    val weight: Double,
    val stretch: StretchRef,
    val bssid: String?,
    val address: String?,
)

private data class AngleSample(
    val seq: Int,
    val lx: Double,
    val ly: Double,
    val azimuthRad: Double,
    val elevationDeg: Double,
    val heading: Double?,
    val distance: Double,
    val stretch: StretchRef,
    val address: String,
)

private data class NodeFit(
    val node: SolvedNode,
    val from: Set<StretchRef>,
)

private data class Finger(
    val aps: Map<String, Int>,
    val ssids: Map<String, String>,
    val seqs: List<Int>,
    val device: String,
)

private fun groupStretches(lines: List<RecordedLine>): LinkedHashMap<StretchRef, MutableList<RecordedLine>> {
    val groups = LinkedHashMap<StretchRef, MutableList<RecordedLine>>()
    for (line in lines) {
        if (line.type == "rtt" || line.type == "uwb" || line.type == "ble" || line.type == "scan") continue
        val placed = placeSample(line) ?: continue
        val key = StretchRef(sourceRunOf(line), line.level, placed.key)
        groups.getOrPut(key) { ArrayList() }.add(line)
    }
    return groups
}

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
): TouchedPlacements {
    val groups = groupStretches(lines)
    val order = groups.keys.sortedBy { key -> groups.getValue(key).minOf { it.seq } }
    val opening = openingRefs(lines)
    if (order.isEmpty()) return TouchedPlacements(closedKnown, drawnKnown)
    val fresh = lines.filter { it.seq in freshSeqs }
    var active = HashSet(touchedClosure(lines, groups, fresh, closedKnown, venues, settings))
    for (key in order) if (key !in closedKnown) active += key
    var closed = HashMap(closedKnown)
    var round = 0
    while (round < 6 && active.isNotEmpty()) {
        val next = HashMap(closed)
        for (key in order) {
            if (key !in active) continue
            val soFar = HashMap(closed)
            soFar.putAll(next)
            val shared = sharedConstraints(key, groups, soFar, venues, lines)
            next[key] = solveOne(
                key,
                groups.getValue(key),
                lines,
                venues,
                settings,
                shared,
                soFar,
                key in opening,
            )
        }
        val changed = active.any { key -> key in next && placementChanged(closed[key], next.getValue(key)) }
        closed = next
        round += 1
        if (!changed) break
        active.addAll(touchedClosure(lines, groups, fresh, closed, venues, settings))
        for (key in order) if (key !in closed) active += key
    }
    val joint = jointPlacements(lines, venues, settings, order, groups, closed, active, drawnKnown)
    val drawn = HashMap(drawnKnown)
    val closedOut = HashMap(closedKnown)
    for (key in active) {
        val placement = joint[key] ?: continue
        drawn[key] = placement
        closedOut[key] = closed.getValue(key)
    }
    return TouchedPlacements(closedOut, drawn)
}

private fun touchedClosure(
    lines: List<RecordedLine>,
    groups: Map<StretchRef, MutableList<RecordedLine>>,
    fresh: List<RecordedLine>,
    known: Map<StretchRef, StretchPlacement>,
    venues: Map<String, VenueMap>,
    settings: PlaceSettings,
): Set<StretchRef> {
    val dirty = HashSet<StretchRef>()
    for (line in fresh) directStretch(line, lines)?.let { dirty += it }
    var grew = true
    while (grew) {
        grew = false
        for (key in groups.keys) {
            if (key in dirty) continue
            if (!linkedTo(key, dirty, fresh, groups, lines, known, venues, settings)) continue
            dirty += key
            grew = true
        }
    }
    return dirty
}

private fun directStretch(line: RecordedLine, lines: List<RecordedLine>): StretchRef? {
    val placed = placeSample(line) ?: if (line.type == "uwb") {
        trailAt(lines, line.level, line.clocks.monoUs, useStoredMap = false)?.placed
    } else {
        null
    }
    if (placed != null) return StretchRef(sourceRunOf(line), line.level, placed.key)
    val generation = line.anchor?.generation ?: return null
    return StretchRef(sourceRunOf(line), line.level, "ar:$generation")
}

private fun linkedTo(
    key: StretchRef,
    dirty: Set<StretchRef>,
    fresh: List<RecordedLine>,
    groups: Map<StretchRef, MutableList<RecordedLine>>,
    lines: List<RecordedLine>,
    known: Map<StretchRef, StretchPlacement>,
    venues: Map<String, VenueMap>,
    settings: PlaceSettings,
): Boolean {
    if (sharesMark(key, dirty, fresh, groups)) return true
    if (sharesRange(key, dirty, fresh, lines, settings)) return true
    if (usesBridgeFrom(key, dirty, groups, lines, known, settings)) return true
    if (unplacedNearScan(key, dirty, lines, known, settings)) return true
    if (surveyDistanceFromFix(key, fresh, lines, venues, settings)) return true
    return false
}

/**
 * A surveyed mark is kept or dropped at [PlaceSettings.venueMaxM] in the venue frame.
 * A fresh fix dirties the stretch when that distance crosses the gate.
 */
private fun surveyDistanceFromFix(
    key: StretchRef,
    fresh: List<RecordedLine>,
    lines: List<RecordedLine>,
    venues: Map<String, VenueMap>,
    settings: PlaceSettings,
): Boolean {
    val skip = fresh.mapNotNull { line ->
        if (sourceRunOf(line) != key.run || goodFix(line, settings) == null) null else line.seq
    }.toSet()
    if (skip.isEmpty()) return false
    val venue = venues[key.level] ?: VenueMap.empty()
    val earlier = lines.filter { it.seq !in skip }
    for (line in lines) {
        if (line.type != "mark" || line.level != key.level || sourceRunOf(line) != key.run) continue
        val local = placeSample(line) ?: continue
        if (local.key != key.frame) continue
        val radio = surveyedRadio(venue, line.markBssid) ?: continue
        if (abs(radio.x) < 1e-9 && abs(radio.y) < 1e-9) continue
        if (surveyGate(radio.x, radio.y, key, earlier, venue, settings) !=
            surveyGate(radio.x, radio.y, key, lines, venue, settings)
        ) {
            return true
        }
    }
    return false
}

private fun surveyGate(
    x: Double,
    y: Double,
    key: StretchRef,
    lines: List<RecordedLine>,
    venue: VenueMap,
    settings: PlaceSettings,
): Boolean {
    val nearest = nearestWalkFix(x, y, key, lines, venue, settings)
    return nearest == null || nearest <= settings.venueMaxM
}

private fun sharesMark(
    key: StretchRef,
    dirty: Set<StretchRef>,
    fresh: List<RecordedLine>,
    groups: Map<StretchRef, MutableList<RecordedLine>>,
): Boolean {
    val mine = markLinks(groups[key].orEmpty())
    if (mine.isEmpty()) return false
    for (line in fresh) {
        val link = markLink(line) ?: continue
        if (mine.any { marksMatch(it, link) }) return true
    }
    for (other in dirty) {
        if (other.level != key.level || other.run != key.run) continue
        val theirs = markLinks(groups[other].orEmpty())
        if (mine.any { left -> theirs.any { right -> marksMatch(left, right) } }) return true
    }
    return false
}

private fun markLinks(rows: List<RecordedLine>): List<Pair<String?, String?>> {
    val out = ArrayList<Pair<String?, String?>>()
    for (line in rows) markLink(line)?.let { out += it }
    return out
}

private fun markLink(line: RecordedLine): Pair<String?, String?>? {
    if (line.type != "mark") return null
    val label = line.markLabel?.takeIf { it.isNotBlank() }
    val mac = realMac(line.markBssid)
    if (label == null && mac == null) return null
    return label to mac
}

private fun marksMatch(a: Pair<String?, String?>, b: Pair<String?, String?>): Boolean {
    if (a.first != null && a.first == b.first) return true
    if (a.second != null && a.second == b.second) return true
    return false
}

private fun sharesRange(
    key: StretchRef,
    dirty: Set<StretchRef>,
    fresh: List<RecordedLine>,
    lines: List<RecordedLine>,
    settings: PlaceSettings,
): Boolean {
    val mine = rangeIds(key, lines, settings)
    if (mine.first.isEmpty() && mine.second.isEmpty()) return false
    for (line in fresh) {
        val bssid = usableRttBssid(line, settings)
        if (bssid != null && bssid in mine.first) return true
        val address = usableUwbAddress(line)
        if (address != null && address in mine.second) return true
    }
    for (other in dirty) {
        if (other.level != key.level || other.run != key.run) continue
        val theirs = rangeIds(other, lines, settings)
        if (mine.first.any { it in theirs.first }) return true
        if (mine.second.any { it in theirs.second }) return true
    }
    return false
}

private fun rangeIds(key: StretchRef, lines: List<RecordedLine>, settings: PlaceSettings): Pair<Set<String>, Set<String>> {
    val bssids = HashSet<String>()
    val addresses = HashSet<String>()
    for (line in lines) {
        if (line.level != key.level || sourceRunOf(line) != key.run) continue
        val placed = placeSample(line) ?: if (line.type == "uwb") {
            trailAt(lines, line.level, line.clocks.monoUs, useStoredMap = false)?.placed
        } else {
            null
        }
        if (placed == null || placed.key != key.frame) continue
        usableRttBssid(line, settings)?.let { bssids += it }
        usableUwbAddress(line)?.let { addresses += it }
    }
    return bssids to addresses
}

private fun usableRttBssid(line: RecordedLine, settings: PlaceSettings): String? {
    if (line.type != "rtt") return null
    val fix = line.rtt ?: return null
    if (!fix.status.equals("success", ignoreCase = true)) return null
    val distance = fix.distanceM ?: return null
    val stddev = fix.distanceStddevM ?: return null
    val successes = fix.successes ?: return null
    if (!distance.isFinite() || distance <= 0.0 || distance > settings.rttMaxM) return null
    if (!stddev.isFinite() || stddev < 0.0 || stddev > settings.rttMaxStddevM) return null
    if (successes < settings.rttMinSuccesses) return null
    return line.rttBssid
}

private fun usableUwbAddress(line: RecordedLine): String? {
    if (line.type != "uwb") return null
    val distance = line.uwbResult?.distanceM ?: return null
    if (!distance.isFinite() || distance <= 0.0) return null
    return line.uwbResult?.address
}

private fun usesBridgeFrom(
    key: StretchRef,
    dirty: Set<StretchRef>,
    groups: Map<StretchRef, MutableList<RecordedLine>>,
    lines: List<RecordedLine>,
    known: Map<StretchRef, StretchPlacement>,
    settings: PlaceSettings,
): Boolean {
    if (!key.frame.startsWith("ar:")) return false
    val members = groups[key] ?: return false
    if (!earlierStretch(key, members, lines)) return false
    val first = members.filter { it.type == "position" }.minByOrNull { it.seq } ?: members.minByOrNull { it.seq } ?: return false
    val drift = first.location?.stepDriftM ?: 0.0
    if (drift > settings.stepDriftM) return false
    if (absoluteConstraints(key, members, lines, VenueMap.empty(), settings).isNotEmpty()) return false
    val prev = previousStretch(key, members, lines, known) ?: return false
    return StretchRef(key.run, key.level, prev.first.frame) in dirty
}

private fun unplacedNearScan(
    key: StretchRef,
    dirty: Set<StretchRef>,
    lines: List<RecordedLine>,
    known: Map<StretchRef, StretchPlacement>,
    settings: PlaceSettings,
): Boolean {
    val grade = known[key]?.grade ?: GRADE_UNPLACED
    if (grade != GRADE_UNPLACED) return false
    val mine = fingerOf(key, lines)
    if (mine.aps.isEmpty()) return false
    for (other in dirty) {
        if (other == key || other.level != key.level) continue
        val overlap = rssiOverlap(mine, fingerOf(other, lines), null, settings)
        if (overlap.size >= settings.rssiMinAps) return true
    }
    return false
}

private fun jointPlacements(
    lines: List<RecordedLine>,
    venues: Map<String, VenueMap>,
    settings: PlaceSettings,
    order: List<StretchRef>,
    groups: Map<StretchRef, MutableList<RecordedLine>>,
    closed: Map<StretchRef, StretchPlacement>,
    limit: Set<StretchRef>? = null,
    drawn: Map<StretchRef, StretchPlacement> = emptyMap(),
): Map<StretchRef, StretchPlacement> {
    fun frozen(key: StretchRef): StretchPlacement = drawn[key] ?: closed.getValue(key)
    val refit = LinkedHashMap<StretchRef, Refit>()
    val placed = LinkedHashMap<StretchRef, StretchPlacement>()
    for (key in order) {
        if (limit != null && key !in limit) {
            val kept = frozen(key)
            refit[key] = Refit(kept, false)
            placed[key] = kept
            continue
        }
        val fit = refitStretch(key, groups, lines, venues, settings, closed, placed, closed.getValue(key))
        refit[key] = fit
        placed[key] = fit.placement
    }
    val nodes = solveNodes(lines, placed, settings)
    val upgraded = LinkedHashMap<StretchRef, StretchPlacement>()
    val measured = HashMap<StretchRef, Boolean>()
    for (key in order) {
        if (limit != null && key !in limit) {
            upgraded[key] = frozen(key)
            measured[key] = false
            continue
        }
        val fit = refit.getValue(key)
        val raised = placeFromRanges(key, lines, fit.placement, nodes, settings)
        upgraded[key] = stampNodes(raised, nodes, key)
        measured[key] = fit.measured || raised.grade != fit.placement.grade || raised.seqs != fit.placement.seqs
    }
    val offset = rssiPhoneOffset(lines)
    val applied = applyRssi(lines, order, upgraded, measured, offset, settings)
    if (limit == null) return applied
    val out = LinkedHashMap<StretchRef, StretchPlacement>()
    for (key in order) out[key] = if (key in limit) applied.getValue(key) else frozen(key)
    return out
}

private fun refitStretch(
    key: StretchRef,
    groups: Map<StretchRef, MutableList<RecordedLine>>,
    lines: List<RecordedLine>,
    venues: Map<String, VenueMap>,
    settings: PlaceSettings,
    closed: Map<StretchRef, StretchPlacement>,
    soFar: Map<StretchRef, StretchPlacement>,
    base: StretchPlacement,
): Refit {
    val members = groups[key].orEmpty()
    val venue = venues[key.level] ?: VenueMap.empty()
    val heldOut = base.rejected.filter { it.seq !in base.seqs }.map { it.seq }.toSet()
    val rate = base.headingDriftRadPerM
    fun WPoint.drifted(): WPoint {
        val (x, y) = undoHeadingDrift(localX, localY, rate)
        return copy(localX = x, localY = y)
    }
    val survey = surveyPoints(key, lines, venues, settings)
    val surveyAccepted = survey.first.filter { it.seq !in heldOut }.map { it.drifted() }
    val omitGps = venue.gps.isEmpty() && surveyAccepted.isNotEmpty()
    val gps = if (omitGps) {
        emptyList()
    } else {
        gpsPoints(key, members, settings, venue).filter { it.seq !in heldOut }.map { it.drifted() }
    }
    if (gps.isEmpty() && surveyAccepted.isEmpty()) {
        if (survey.second.isNotEmpty()) {
            val bridged = bridgeOrUnplaced(key, members, lines, settings, base.fieldUt, base.headingSpreadRad, closed)
            return Refit(bridged.copy(rejected = keepResidual(base.rejected, survey.second)), false)
        }
        val measured = false
        return Refit(base, measured)
    }
    val rejected = ArrayList(keepResidual(base.rejected, survey.second))
    var active = gps + surveyAccepted
    val yaw = base.yawRad ?: compassYaw(lines, key) ?: 0.0
    var txTy = weightedTranslation(yaw, base.scale, active)
    repeat(8) {
        val tx = txTy.first
        val ty = txTy.second
        val worst = active.filter { it.kind == PointKind.GPS }.maxByOrNull { pointResidual(tx, ty, yaw, base.scale, it) / it.accuracyM }
        if (worst == null) return@repeat
        val err = pointResidual(tx, ty, yaw, base.scale, worst)
        if (err <= settings.outlierSigma * worst.accuracyM) return@repeat
        if (rejected.none { it.seq == worst.seq && it.reason == null }) rejected += RejectedFix(worst.seq, err)
        active = active.filter { it.seq != worst.seq }
        if (active.isEmpty()) return@repeat
        txTy = weightedTranslation(yaw, base.scale, active)
    }
    if (active.isEmpty()) {
        val bridged = bridgeOrUnplaced(key, members, lines, settings, base.fieldUt, base.headingSpreadRad, closed)
        return Refit(bridged.copy(rejected = keepResidual(base.rejected, rejected)), false)
    }
    val gpsActive = active.filter { it.kind == PointKind.GPS }
    val residual = when {
        gpsActive.isNotEmpty() -> normalizedPointRms(txTy.first, txTy.second, yaw, base.scale, gpsActive)
        active.size >= 2 -> pointRms(txTy.first, txTy.second, yaw, base.scale, active)
        else -> base.residualM
    }
    val measured = active.any { it.kind == PointKind.GPS || it.kind == PointKind.SURVEY }
    val into = when {
        omitGps -> INTO_VENUE
        venue.gps.isNotEmpty() && (gps.isNotEmpty() || survey.first.isNotEmpty()) -> INTO_VENUE
        else -> base.into ?: INTO_WALK
    }
    return Refit(
        base.copy(
            tx = txTy.first,
            ty = txTy.second,
            residualM = residual,
            rejected = rejected,
            bridge = null,
            into = into,
        ),
        measured,
    )
}

private fun keepResidual(base: List<RejectedFix>, extra: List<RejectedFix>): List<RejectedFix> {
    val out = ArrayList<RejectedFix>()
    out += base.filter { it.reason == REJECT_RESIDUAL || it.reason == null }
    for (row in extra) {
        if (out.any { it.seq == row.seq && it.reason == row.reason }) continue
        out += row
    }
    return out
}

private fun gpsPoints(
    key: StretchRef,
    members: List<RecordedLine>,
    settings: PlaceSettings,
    venue: VenueMap,
): List<WPoint> {
    val out = ArrayList<WPoint>()
    for (fix in collapseGpsTimes(gpsObservations(members, settings, venue, key.frame))) {
        val weight = 1.0 / (fix.accuracy * fix.accuracy)
        out += WPoint(fix.seq, fix.localX, fix.localY, fix.east, fix.north, weight, fix.accuracy, PointKind.GPS)
    }
    return out
}

private fun surveyPoints(
    key: StretchRef,
    lines: List<RecordedLine>,
    venues: Map<String, VenueMap>,
    settings: PlaceSettings,
): Pair<List<WPoint>, List<RejectedFix>> {
    val venue = venues[key.level] ?: VenueMap.empty()
    val accepted = ArrayList<WPoint>()
    val rejected = ArrayList<RejectedFix>()
    for (line in lines) {
        if (line.type != "mark" || line.level != key.level || sourceRunOf(line) != key.run) continue
        val local = placeSample(line) ?: continue
        if (local.key != key.frame) continue
        val decision = surveyDecision(line, key, lines, venue, venues, settings)
        val reject = decision.reject
        if (reject != null) {
            rejected += reject
            continue
        }
        val radio = decision.radio ?: continue
        val accuracy = max(radio.radiusM, 0.5)
        accepted += WPoint(
            line.seq,
            local.x,
            local.y,
            radio.x,
            radio.y,
            1.0 / (accuracy * accuracy),
            accuracy,
            PointKind.SURVEY,
        )
    }
    return accepted to rejected
}

private data class SurveyDecision(val radio: VenueRadio? = null, val reject: RejectedFix? = null)

/**
 * A surveyed radio with a real x,y places the stretch in the venue frame with or without a GPS tie.
 * It is not an anchor when it is on another level or at 0,0. `far_from_walk` applies only when a GPS tie
 * exists to measure it. A placed venue radio wins. Otherwise an accepted beacon position is the same
 * kind of venue constraint, with a 0.5 m radius. A rejected beacon position is not an anchor.
 */
private fun surveyDecision(
    line: RecordedLine,
    key: StretchRef,
    lines: List<RecordedLine>,
    venue: VenueMap,
    venues: Map<String, VenueMap>,
    settings: PlaceSettings,
): SurveyDecision {
    val radio = surveyedRadio(venue, line.markBssid)
    if (radio == null) {
        val beacon = beaconAnchor(lines, line)
        if (beacon != null) return tiedBeacon(beacon, line, key, lines, venue, settings)
        val other = otherLevelRadio(key, line.markBssid, venues) ?: return SurveyDecision()
        return SurveyDecision(reject = RejectedFix(line.seq, hypot(other.x, other.y), REJECT_UNKNOWN_FLOOR))
    }
    if (abs(radio.x) < 1e-9 && abs(radio.y) < 1e-9) {
        return SurveyDecision(reject = RejectedFix(line.seq, 0.0, REJECT_ZERO))
    }
    if (venue.gps.isEmpty()) return SurveyDecision(radio = radio)
    val nearest = nearestWalkFix(radio.x, radio.y, key, lines, venue, settings)
    if (nearest != null && nearest > settings.venueMaxM) {
        return SurveyDecision(reject = RejectedFix(line.seq, nearest, REJECT_FAR_FROM_WALK))
    }
    return SurveyDecision(radio = radio)
}

/** Latest beacon on this level at or before the mark. A stored rejection is not a point. */
private fun beaconAnchor(lines: List<RecordedLine>, mark: RecordedLine): VenueRadio? {
    val mac = realMac(mark.markBssid) ?: return null
    var bestSeq = Int.MIN_VALUE
    var best: BssidObs? = null
    for (line in lines) {
        if (line.type != "scan" || line.level != mark.level || sourceRunOf(line) != sourceRunOf(mark)) continue
        if (line.seq > mark.seq || line.seq < bestSeq) continue
        var row: BssidObs? = null
        for (obs in line.bssids.orEmpty()) {
            if (realMac(obs.bssid) != mac) continue
            if (obs.beaconX == null && obs.beaconY == null && obs.beaconPositionReason == null) continue
            row = obs
        }
        if (row != null) {
            best = row
            bestSeq = line.seq
        }
    }
    val chosen = best ?: return null
    if (chosen.beaconPositionReason != null) return null
    val x = chosen.beaconX ?: return null
    val y = chosen.beaconY ?: return null
    if (!x.isFinite() || !y.isFinite()) return null
    return VenueRadio(mac, listOf(mac), emptyList(), x, y, 0.5, false, "", placed = true)
}

private fun tiedBeacon(
    radio: VenueRadio,
    line: RecordedLine,
    key: StretchRef,
    lines: List<RecordedLine>,
    venue: VenueMap,
    settings: PlaceSettings,
): SurveyDecision {
    if (venue.gps.isEmpty()) return SurveyDecision(radio = radio)
    val nearest = nearestWalkFix(radio.x, radio.y, key, lines, venue, settings)
    if (nearest != null && nearest > settings.venueMaxM) {
        return SurveyDecision(reject = RejectedFix(line.seq, nearest, REJECT_FAR_FROM_WALK))
    }
    return SurveyDecision(radio = radio)
}

/** Distance in the venue frame from a radio to the nearest GPS fix. Not walk-local east/north. */
private fun nearestWalkFix(
    x: Double,
    y: Double,
    key: StretchRef,
    lines: List<RecordedLine>,
    venue: VenueMap,
    settings: PlaceSettings,
): Double? {
    var best = Double.POSITIVE_INFINITY
    var any = false
    for (line in lines) {
        if (sourceRunOf(line) != key.run || line.level != key.level) continue
        val fix = line.location?.gps ?: continue
        val acc = fix.accuracyM ?: continue
        if (!acc.isFinite() || acc < 0.0 || acc > settings.gpsAnchorM) continue
        if (!fix.lat.isFinite() || !fix.lon.isFinite()) continue
        val world = venueTiePoint(fix.lat, fix.lon, venue.gps) ?: continue
        val distance = hypot(world.first - x, world.second - y)
        any = true
        if (distance < best) best = distance
    }
    return if (any) best else null
}

private fun otherLevelRadio(key: StretchRef, bssid: String?, venues: Map<String, VenueMap>): VenueRadio? {
    for ((level, venue) in venues) {
        if (level == key.level) continue
        val radio = surveyedRadio(venue, bssid) ?: continue
        return radio
    }
    return null
}

private fun weightedTranslation(yaw: Double, scale: Double, points: List<WPoint>): Pair<Double, Double> {
    var wsum = 0.0
    var tx = 0.0
    var ty = 0.0
    val turn = Similarity(radians = yaw, scale = scale)
    for (point in points) {
        val (rx, ry) = turn.apply(point.localX, point.localY)
        tx += point.weight * (point.worldX - rx)
        ty += point.weight * (point.worldY - ry)
        wsum += point.weight
    }
    if (wsum <= 0.0) return 0.0 to 0.0
    return (tx / wsum) to (ty / wsum)
}

private fun pointResidual(tx: Double, ty: Double, yaw: Double, scale: Double, point: WPoint): Double {
    val (x, y) = Similarity(tx, ty, yaw, scale).apply(point.localX, point.localY)
    return hypot(x - point.worldX, y - point.worldY)
}

private fun normalizedPointRms(tx: Double, ty: Double, yaw: Double, scale: Double, points: List<WPoint>): Double {
    var sum = 0.0
    for (point in points) {
        val ratio = pointResidual(tx, ty, yaw, scale, point) / max(point.accuracyM, 1e-6)
        sum += ratio * ratio
    }
    return sqrt(sum / points.size.toDouble())
}

private fun pointRms(tx: Double, ty: Double, yaw: Double, scale: Double, points: List<WPoint>): Double {
    var sum = 0.0
    for (point in points) {
        val err = pointResidual(tx, ty, yaw, scale, point)
        sum += err * err
    }
    return sqrt(sum / points.size.toDouble())
}

private fun solveNodes(
    lines: List<RecordedLine>,
    placed: Map<StretchRef, StretchPlacement>,
    settings: PlaceSettings,
): List<NodeFit> {
    val ranges = ArrayList<RangeSample>()
    val uwb = ArrayList<RangeSample>()
    for (line in lines) {
        if (line.type == "rtt") {
            val sample = rttSample(line, lines, placed, settings) ?: continue
            if (strongStretch(placed, sample.stretch)) ranges += sample
        } else if (line.type == "uwb") {
            val sample = uwbSample(line, lines, placed, settings) ?: continue
            if (strongStretch(placed, sample.stretch)) uwb += sample
        }
    }
    val out = ArrayList<NodeFit>()
    for ((bssid, rows) in ranges.groupBy { it.bssid }) {
        if (bssid == null || rows.size < 3) continue
        val fit = solveNodePosition(rows) ?: continue
        out += NodeFit(SolvedNode(bssid = bssid, x = fit.first, y = fit.second, offsetM = fit.third), rows.map { it.stretch }.toSet())
    }
    for ((address, rows) in uwb.groupBy { it.address }) {
        if (address == null || rows.size < settings.uwbMinCount) continue
        val fit = solveNodePosition(rows) ?: continue
        val rms = nodeRms(rows, fit.first, fit.second, fit.third)
        if (rms > settings.uwbMaxErrorM) continue
        out += NodeFit(SolvedNode(address = address, x = fit.first, y = fit.second, offsetM = fit.third), rows.map { it.stretch }.toSet())
    }
    return out
}

private fun strongStretch(placed: Map<StretchRef, StretchPlacement>, key: StretchRef): Boolean {
    val grade = placed[key]?.grade ?: return false
    return grade == GRADE_STRONG || grade == GRADE_SOLID
}

private fun rttSample(
    line: RecordedLine,
    lines: List<RecordedLine>,
    placed: Map<StretchRef, StretchPlacement>,
    settings: PlaceSettings,
): RangeSample? {
    val fix = line.rtt ?: return null
    if (!fix.status.equals("success", ignoreCase = true)) return null
    val distance = fix.distanceM ?: return null
    val stddev = fix.distanceStddevM ?: return null
    val successes = fix.successes ?: return null
    if (!distance.isFinite() || distance <= 0.0 || distance > settings.rttMaxM) return null
    if (!stddev.isFinite() || stddev < 0.0 || stddev > settings.rttMaxStddevM) return null
    if (successes < settings.rttMinSuccesses) return null
    val local = placeSample(line) ?: return null
    val key = StretchRef(sourceRunOf(line), line.level, local.key)
    val placement = placed[key] ?: return null
    val yaw = placement.yawRad ?: compassYaw(lines, key) ?: 0.0
    val (wx, wy) = applyPlacement(placement, local.x, local.y, yaw)
    val weight = 1.0 / (stddev * stddev).coerceAtLeast(1e-4)
    val bssid = line.rttBssid ?: return null
    return RangeSample(line.seq, wx, wy, local.x, local.y, distance, weight, key, bssid, null)
}

private fun uwbSample(
    line: RecordedLine,
    lines: List<RecordedLine>,
    placed: Map<StretchRef, StretchPlacement>,
    settings: PlaceSettings,
): RangeSample? {
    val sight = line.uwbResult ?: return null
    val distance = sight.distanceM ?: return null
    if (!distance.isFinite() || distance <= 0.0) return null
    val local = uwbLocal(line, lines) ?: return null
    val key = StretchRef(sourceRunOf(line), line.level, local.key)
    val placement = placed[key] ?: return null
    val yaw = placement.yawRad ?: compassYaw(lines, key) ?: 0.0
    val (wx, wy) = applyPlacement(placement, local.x, local.y, yaw)
    val weight = 1.0 / (settings.uwbMaxErrorM * settings.uwbMaxErrorM).coerceAtLeast(1e-4)
    return RangeSample(line.seq, wx, wy, local.x, local.y, distance, weight, key, null, sight.address)
}

/** The stored snapshot, or the position-trail bracket at this line. No pose is invented. */
private fun uwbLocal(line: RecordedLine, lines: List<RecordedLine>): Placed? {
    placeSample(line)?.let { return it }
    return trailAt(lines, line.level, line.clocks.monoUs, useStoredMap = false)?.placed
}

private fun solveNodePosition(obs: List<RangeSample>): Triple<Double, Double, Double>? {
    if (obs.size < 3) return null
    val minX = obs.minOf { it.px - it.distance } - 2.0
    val maxX = obs.maxOf { it.px + it.distance } + 2.0
    val minY = obs.minOf { it.py - it.distance } - 2.0
    val maxY = obs.maxOf { it.py + it.distance } + 2.0
    val span = max(maxX - minX, maxY - minY).coerceAtLeast(1.0)
    val step = (span / 24.0).coerceIn(0.5, 2.0)
    var bestX = obs[0].px
    var bestY = obs[0].py
    var best = Double.POSITIVE_INFINITY
    var y = minY
    while (y <= maxY) {
        var x = minX
        while (x <= maxX) {
            val cost = nodeCost(obs, x, y, 0.0)
            if (cost < best) {
                best = cost
                bestX = x
                bestY = y
            }
            x += step
        }
        y += step
    }
    return polishNode(obs, bestX, bestY, 0.0)
}

private fun nodeCost(obs: List<RangeSample>, x: Double, y: Double, offset: Double): Double {
    var sum = 0.0
    var w = 0.0
    for (row in obs) {
        val err = hypot(x - row.px, y - row.py) + offset - row.distance
        sum += row.weight * err * err
        w += row.weight
    }
    if (w <= 0.0) return Double.POSITIVE_INFINITY
    return sum / w
}

private fun nodeRms(obs: List<RangeSample>, x: Double, y: Double, offset: Double): Double {
    var sum = 0.0
    for (row in obs) {
        val err = hypot(x - row.px, y - row.py) + offset - row.distance
        sum += err * err
    }
    return sqrt(sum / obs.size.toDouble())
}

private fun polishNode(obs: List<RangeSample>, x0: Double, y0: Double, b0: Double): Triple<Double, Double, Double>? {
    var x = x0
    var y = y0
    var b = b0
    repeat(20) {
        val jt = Array(3) { DoubleArray(3) }
        val rhs = DoubleArray(3)
        for (row in obs) {
            val dx = x - row.px
            val dy = y - row.py
            val r = hypot(dx, dy).coerceAtLeast(1e-3)
            val err = r + b - row.distance
            val js = doubleArrayOf(dx / r, dy / r, 1.0)
            for (i in 0..2) {
                rhs[i] += row.weight * js[i] * err
                for (k in 0..2) jt[i][k] += row.weight * js[i] * js[k]
            }
        }
        val delta = solveLinear3(jt, rhs) ?: return@repeat
        if (nodeCost(obs, x - delta[0], y - delta[1], b - delta[2]) <= nodeCost(obs, x, y, b) + 1e-6) {
            x -= delta[0]
            y -= delta[1]
            b -= delta[2]
        } else {
            x -= delta[0] * 0.5
            y -= delta[1] * 0.5
            b -= delta[2] * 0.5
        }
        if (hypot(delta[0], delta[1]) < 1e-3 && abs(delta[2]) < 1e-3) return Triple(x, y, b)
    }
    if (!x.isFinite() || !y.isFinite() || !b.isFinite()) return null
    return Triple(x, y, b)
}

private fun placeFromRanges(
    key: StretchRef,
    lines: List<RecordedLine>,
    base: StretchPlacement,
    nodes: List<NodeFit>,
    settings: PlaceSettings,
): StretchPlacement {
    if (base.grade != GRADE_WEAK && base.grade != GRADE_UNPLACED) return base
    if (nodes.isEmpty()) return base
    val byBssid = HashMap<String, NodeFit>()
    val byAddress = HashMap<String, NodeFit>()
    for (node in nodes) {
        val bssid = node.node.bssid
        val address = node.node.address
        if (bssid != null) byBssid[bssid] = node
        if (address != null) byAddress[address] = node
    }
    val ranges = ArrayList<RangeSample>()
    val angles = ArrayList<AngleSample>()
    for (line in lines) {
        if (sourceRunOf(line) != key.run || line.level != key.level) continue
        if (line.type == "rtt") {
            val local = placeSample(line) ?: continue
            if (local.key != key.frame) continue
            val fix = line.rtt ?: continue
            if (!fix.status.equals("success", ignoreCase = true)) continue
            val distance = fix.distanceM ?: continue
            val stddev = fix.distanceStddevM ?: continue
            val successes = fix.successes ?: continue
            if (!distance.isFinite() || distance <= 0.0 || distance > settings.rttMaxM) continue
            if (!stddev.isFinite() || stddev < 0.0 || stddev > settings.rttMaxStddevM) continue
            if (successes < settings.rttMinSuccesses) continue
            val node = byBssid[line.rttBssid] ?: continue
            val weight = 1.0 / (stddev * stddev).coerceAtLeast(1e-4)
            val (lx, ly) = undoHeadingDrift(local.x, local.y, base.headingDriftRadPerM)
            ranges += RangeSample(line.seq, 0.0, 0.0, lx, ly, distance, weight, key, node.node.bssid, null)
        } else if (line.type == "uwb") {
            val local = uwbLocal(line, lines) ?: continue
            if (local.key != key.frame) continue
            val sight = line.uwbResult ?: continue
            val distance = sight.distanceM ?: continue
            if (!distance.isFinite() || distance <= 0.0) continue
            val node = byAddress[sight.address] ?: continue
            if (!uwbNodeReady(lines, sight.address, settings)) continue
            val weight = 1.0 / (settings.uwbMaxErrorM * settings.uwbMaxErrorM).coerceAtLeast(1e-4)
            val (lx, ly) = undoHeadingDrift(local.x, local.y, base.headingDriftRadPerM)
            ranges += RangeSample(line.seq, 0.0, 0.0, lx, ly, distance, weight, key, null, sight.address)
            val elevation = sight.elevationDeg
            val azimuth = sight.azimuthDeg
            if (elevation != null && azimuth != null &&
                abs(elevation) <= settings.uwbOffAxisDeg &&
                abs(azimuth) <= settings.uwbOffAxisDeg
            ) {
                angles += AngleSample(
                    line.seq,
                    lx,
                    ly,
                    Math.toRadians(azimuth),
                    elevation,
                    sight.heading,
                    distance,
                    key,
                    sight.address,
                )
            }
        }
    }
    if (ranges.isEmpty() && angles.isEmpty()) return base
    if (ranges.isNotEmpty()) {
        val ids = ranges.mapNotNull { it.bssid ?: it.address }.distinct()
        if (ids.size < 3) {
            if (ids.size == 1 && phonePositionsCollinear(ranges)) return base.copy(geometry = "line")
            if (ids.size != 1) return base
        }
    }
    val yaw = base.yawRad ?: compassYaw(lines, key) ?: 0.0
    val angledNodes = angles.map { it.address }.distinct()
    val headingKnown = angles.any { it.heading != null }
    val solveHeading = !headingKnown && angledNodes.size >= 2
    val usableAngles = angles.filter { angle ->
        if (abs(angle.elevationDeg) > settings.uwbOffAxisDeg) return@filter false
        if (abs(Math.toDegrees(angle.azimuthRad)) > settings.uwbOffAxisDeg) return@filter false
        if (angledNodes.size < 2 && angle.heading == null) return@filter false
        true
    }
    val fit = fitTranslation(ranges, usableAngles, nodes, yaw, base.scale, solveHeading, settings.uwbAngleWeight)
    val rms = fit.third
    val distinct = ranges.map { it.bssid ?: it.address }.filterNotNull().distinct().size
    val grade = when {
        distinct >= 3 && rms <= settings.fitStrongM -> GRADE_STRONG
        angledNodes.size >= 2 && usableAngles.size >= 2 && rms <= settings.fitStrongM -> GRADE_STRONG
        distinct < 3 && ranges.isNotEmpty() && rms <= settings.fitWeakM -> GRADE_WEAK
        else -> null
    } ?: return base
    val seqs = (ranges.map { it.seq } + usableAngles.map { it.seq }).distinct().sorted()
    return base.copy(
        grade = grade,
        tx = fit.first,
        ty = fit.second,
        residualM = rms,
        seqs = seqs,
        bridge = null,
        geometry = "ok",
    )
}

/** One responder on a straight phone path can flip. Three points off that line cannot. */
private fun phonePositionsCollinear(ranges: List<RangeSample>): Boolean {
    val pts = ArrayList<Pair<Double, Double>>()
    for (row in ranges) {
        if (pts.any { hypot(it.first - row.lx, it.second - row.ly) < 0.05 }) continue
        pts += row.lx to row.ly
    }
    if (pts.size < 3) return true
    var best = 0.0
    var ax = pts[0].first
    var ay = pts[0].second
    var bx = pts[1].first
    var by = pts[1].second
    for (i in pts.indices) {
        for (j in i + 1 until pts.size) {
            val span = hypot(pts[j].first - pts[i].first, pts[j].second - pts[i].second)
            if (span > best) {
                best = span
                ax = pts[i].first
                ay = pts[i].second
                bx = pts[j].first
                by = pts[j].second
            }
        }
    }
    if (best < 0.5) return true
    val dx = bx - ax
    val dy = by - ay
    var off = 0.0
    for (point in pts) {
        val dist = abs((point.first - ax) * dy - (point.second - ay) * dx) / best
        if (dist > off) off = dist
    }
    return off < 0.5
}

private fun uwbNodeReady(lines: List<RecordedLine>, address: String, settings: PlaceSettings): Boolean {
    var count = 0
    for (line in lines) {
        if (line.type != "uwb") continue
        val sight = line.uwbResult ?: continue
        if (sight.address != address) continue
        val distance = sight.distanceM ?: continue
        if (distance.isFinite() && distance > 0.0) count += 1
    }
    return count >= settings.uwbMinCount
}

private fun fitTranslation(
    ranges: List<RangeSample>,
    angles: List<AngleSample>,
    nodes: List<NodeFit>,
    yaw: Double,
    scale: Double,
    solveHeading: Boolean,
    angleWeight: Double,
): Triple<Double, Double, Double> {
    val nodeAt = HashMap<String, SolvedNode>()
    for (node in nodes) {
        val bssid = node.node.bssid
        val address = node.node.address
        if (bssid != null) nodeAt[bssid] = node.node
        if (address != null) nodeAt[address] = node.node
    }
    var heading = angles.firstOrNull { it.heading != null }?.heading ?: 0.0
    val seed = seedTranslation(ranges, nodeAt, yaw, scale)
    var tx = seed.first
    var ty = seed.second
    repeat(if (solveHeading) 8 else 1) {
        val polished = polishTranslation(ranges, angles, nodeAt, tx, ty, yaw, scale, heading, angleWeight)
        tx = polished.first
        ty = polished.second
        if (solveHeading) heading = headingFromAngles(angles, nodeAt, tx, ty, yaw, scale)
    }
    val rms = translationRms(ranges, angles, nodeAt, tx, ty, yaw, scale, heading)
    return Triple(tx, ty, rms)
}

private fun seedTranslation(
    ranges: List<RangeSample>,
    nodeAt: Map<String, SolvedNode>,
    yaw: Double,
    scale: Double,
): Pair<Double, Double> {
    if (ranges.isEmpty()) return 0.0 to 0.0
    val turn = Similarity(radians = yaw, scale = scale)
    var minX = Double.POSITIVE_INFINITY
    var maxX = Double.NEGATIVE_INFINITY
    var minY = Double.POSITIVE_INFINITY
    var maxY = Double.NEGATIVE_INFINITY
    for (row in ranges) {
        val node = nodeAt[row.bssid ?: row.address] ?: continue
        val (lx, ly) = turn.apply(row.lx, row.ly)
        minX = minOf(minX, node.x - lx - row.distance)
        maxX = maxOf(maxX, node.x - lx + row.distance)
        minY = minOf(minY, node.y - ly - row.distance)
        maxY = maxOf(maxY, node.y - ly + row.distance)
    }
    if (!minX.isFinite()) return 0.0 to 0.0
    val span = max(maxX - minX, maxY - minY).coerceAtLeast(1.0)
    val step = (span / 24.0).coerceIn(0.5, 2.0)
    var bestX = 0.0
    var bestY = 0.0
    var best = Double.POSITIVE_INFINITY
    var y = minY
    while (y <= maxY) {
        var x = minX
        while (x <= maxX) {
            val cost = translationCost(ranges, nodeAt, x, y, yaw, scale)
            if (cost < best) {
                best = cost
                bestX = x
                bestY = y
            }
            x += step
        }
        y += step
    }
    return bestX to bestY
}

private fun translationCost(
    ranges: List<RangeSample>,
    nodeAt: Map<String, SolvedNode>,
    tx: Double,
    ty: Double,
    yaw: Double,
    scale: Double,
): Double {
    val sim = Similarity(tx, ty, yaw, scale)
    var sum = 0.0
    var n = 0
    for (row in ranges) {
        val node = nodeAt[row.bssid ?: row.address] ?: continue
        val (wx, wy) = sim.apply(row.lx, row.ly)
        val err = hypot(wx - node.x, wy - node.y) + node.offsetM - row.distance
        sum += err * err
        n += 1
    }
    if (n == 0) return Double.POSITIVE_INFINITY
    return sum / n.toDouble()
}

private fun polishTranslation(
    ranges: List<RangeSample>,
    angles: List<AngleSample>,
    nodeAt: Map<String, SolvedNode>,
    tx0: Double,
    ty0: Double,
    yaw: Double,
    scale: Double,
    heading: Double,
    angleWeight: Double,
): Pair<Double, Double> {
    var tx = tx0
    var ty = ty0
    repeat(20) {
        var a00 = 0.0
        var a01 = 0.0
        var a11 = 0.0
        var r0 = 0.0
        var r1 = 0.0
        val sim = Similarity(tx, ty, yaw, scale)
        for (row in ranges) {
            val node = nodeAt[row.bssid ?: row.address] ?: continue
            val (wx, wy) = sim.apply(row.lx, row.ly)
            val dx = wx - node.x
            val dy = wy - node.y
            val r = hypot(dx, dy).coerceAtLeast(1e-3)
            val err = r + node.offsetM - row.distance
            val j0 = dx / r
            val j1 = dy / r
            val w = row.weight
            a00 += w * j0 * j0
            a01 += w * j0 * j1
            a11 += w * j1 * j1
            r0 += w * j0 * err
            r1 += w * j1 * err
        }
        for (angle in angles) {
            val node = nodeAt[angle.address] ?: continue
            val (wx, wy) = sim.apply(angle.lx, angle.ly)
            val ex = node.x - wx
            val ny = node.y - wy
            val r2 = (ex * ex + ny * ny).coerceAtLeast(1e-4)
            val usedHeading = angle.heading ?: heading
            val errRad = wrapPi(usedHeading + angle.azimuthRad - atan2(ex, ny))
            val dist = angle.distance.coerceAtLeast(0.5)
            val err = errRad * dist
            val j0 = dist * ny / r2
            val j1 = -dist * ex / r2
            val w = angleWeight
            a00 += w * j0 * j0
            a01 += w * j0 * j1
            a11 += w * j1 * j1
            r0 += w * j0 * err
            r1 += w * j1 * err
        }
        val det = a00 * a11 - a01 * a01
        if (abs(det) < 1e-12) return@repeat
        val dtx = (r0 * a11 - r1 * a01) / det
        val dty = (a00 * r1 - a01 * r0) / det
        val nextCost = translationCost(ranges, nodeAt, tx - dtx, ty - dty, yaw, scale)
        val now = translationCost(ranges, nodeAt, tx, ty, yaw, scale)
        if (nextCost <= now + 1e-6) {
            tx -= dtx
            ty -= dty
        } else {
            tx -= dtx * 0.5
            ty -= dty * 0.5
        }
        if (hypot(dtx, dty) < 1e-3) return tx to ty
    }
    return tx to ty
}

private fun headingFromAngles(
    angles: List<AngleSample>,
    nodeAt: Map<String, SolvedNode>,
    tx: Double,
    ty: Double,
    yaw: Double,
    scale: Double,
): Double {
    val sim = Similarity(tx, ty, yaw, scale)
    val values = ArrayList<Double>()
    for (angle in angles) {
        val node = nodeAt[angle.address] ?: continue
        val (wx, wy) = sim.apply(angle.lx, angle.ly)
        values += wrapPi(atan2(node.x - wx, node.y - wy) - angle.azimuthRad)
    }
    if (values.isEmpty()) return 0.0
    return circMean(values)
}

private fun translationRms(
    ranges: List<RangeSample>,
    angles: List<AngleSample>,
    nodeAt: Map<String, SolvedNode>,
    tx: Double,
    ty: Double,
    yaw: Double,
    scale: Double,
    heading: Double,
): Double {
    val sim = Similarity(tx, ty, yaw, scale)
    var sum = 0.0
    var n = 0
    for (row in ranges) {
        val node = nodeAt[row.bssid ?: row.address] ?: continue
        val (wx, wy) = sim.apply(row.lx, row.ly)
        val err = hypot(wx - node.x, wy - node.y) + node.offsetM - row.distance
        sum += err * err
        n += 1
    }
    for (angle in angles) {
        val node = nodeAt[angle.address] ?: continue
        val (wx, wy) = sim.apply(angle.lx, angle.ly)
        val usedHeading = angle.heading ?: heading
        val errRad = wrapPi(usedHeading + angle.azimuthRad - atan2(node.x - wx, node.y - wy))
        val err = errRad * angle.distance.coerceAtLeast(0.5)
        sum += err * err
        n += 1
    }
    if (n == 0) return Double.POSITIVE_INFINITY
    return sqrt(sum / n.toDouble())
}

private fun stampNodes(placement: StretchPlacement, nodes: List<NodeFit>, key: StretchRef): StretchPlacement {
    val used = nodes.filter { key in it.from }.map { it.node }
    if (used.isEmpty()) return placement
    return placement.copy(nodes = used)
}

private data class PhoneOffset(val secondDevice: String, val db: Double)

private fun rssiPhoneOffset(lines: List<RecordedLine>): PhoneOffset? {
    val devices = lines.map { it.device }.filter { it.isNotEmpty() }.distinct()
    if (devices.size < 2) return null
    val first = rssiMap(lines, devices[0])
    val second = rssiMap(lines, devices[1])
    val diffs = ArrayList<Double>()
    for ((bssid, rssi) in first) {
        val other = second[bssid] ?: continue
        diffs += (rssi - other).toDouble()
    }
    if (diffs.isEmpty()) return null
    val sorted = diffs.sorted()
    val mid = sorted.size / 2
    val db = if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2.0
    return PhoneOffset(devices[1], db)
}

private fun rssiMap(lines: List<RecordedLine>, device: String): Map<String, Int> {
    val out = HashMap<String, Int>()
    for (line in lines) {
        if (line.type != "scan" || line.device != device) continue
        for (obs in line.bssids.orEmpty()) {
            val mac = realMac(obs.bssid) ?: continue
            val prev = out[mac]
            if (prev == null || obs.rssi > prev) out[mac] = obs.rssi
        }
    }
    return out
}

private fun applyRssi(
    lines: List<RecordedLine>,
    order: List<StretchRef>,
    placed: Map<StretchRef, StretchPlacement>,
    measured: Map<StretchRef, Boolean>,
    offset: PhoneOffset?,
    settings: PlaceSettings,
): Map<StretchRef, StretchPlacement> {
    val prints = LinkedHashMap<StretchRef, Finger>()
    for (key in order) prints[key] = fingerOf(key, lines)
    val out = LinkedHashMap<StretchRef, StretchPlacement>()
    for (key in order) {
        var placement = placed.getValue(key)
        val mine = prints.getValue(key)
        var bestCount = 0
        var bestLabel: String? = null
        val listed = ArrayList<Int>()
        for (otherKey in order) {
            if (otherKey == key || otherKey.level != key.level) continue
            val otherPlacement = placed[otherKey] ?: continue
            if (otherPlacement.grade == GRADE_UNPLACED) continue
            val other = prints.getValue(otherKey)
            val overlap = rssiOverlap(mine, other, offset, settings)
            if (overlap.size < settings.rssiMinAps) continue
            if (measured[key] == true) listed += mine.seqs
            if (placement.grade == GRADE_UNPLACED && overlap.size > bestCount) {
                bestCount = overlap.size
                bestLabel = overlapLabel(overlap, mine, other, otherKey)
            }
        }
        if (listed.isNotEmpty()) {
            placement = placement.copy(seqs = (placement.seqs + listed).distinct().sorted())
        }
        if (bestLabel != null) placement = placement.copy(nearLabel = bestLabel)
        if (offset != null) placement = placement.copy(rssiOffsetDb = offset.db)
        out[key] = placement
    }
    return out
}

private fun fingerOf(key: StretchRef, lines: List<RecordedLine>): Finger {
    val aps = HashMap<String, Int>()
    val ssids = HashMap<String, String>()
    val seqs = ArrayList<Int>()
    var device = ""
    for (line in lines) {
        if (line.type != "scan" || line.level != key.level || sourceRunOf(line) != key.run) continue
        val local = placeSample(line) ?: continue
        if (local.key != key.frame) continue
        var hit = false
        for (obs in line.bssids.orEmpty()) {
            val mac = realMac(obs.bssid) ?: continue
            val prev = aps[mac]
            if (prev == null || obs.rssi > prev) {
                aps[mac] = obs.rssi
                val name = obs.ssid?.takeIf { it.isNotBlank() }
                if (name != null) ssids[mac] = name
            }
            hit = true
        }
        if (hit) {
            seqs += line.seq
            if (device.isEmpty()) device = line.device
        }
    }
    return Finger(aps, ssids, seqs, device)
}

private fun rssiOverlap(a: Finger, b: Finger, offset: PhoneOffset?, settings: PlaceSettings): List<String> {
    val out = ArrayList<String>()
    for ((mac, rssi) in a.aps) {
        val other = b.aps[mac] ?: continue
        val left = adjustedRssi(rssi, a.device, offset)
        val right = adjustedRssi(other, b.device, offset)
        if (left < settings.rssiMinDbm || right < settings.rssiMinDbm) continue
        if (abs(left - right) > settings.rssiAgreeDb) continue
        out += mac
    }
    return out
}

private fun adjustedRssi(rssi: Int, device: String, offset: PhoneOffset?): Double {
    if (offset == null || device != offset.secondDevice) return rssi.toDouble()
    return rssi.toDouble() + offset.db
}

private fun overlapLabel(macs: List<String>, mine: Finger, other: Finger, otherKey: StretchRef): String {
    var bestMac = macs.first()
    var best = Int.MIN_VALUE
    for (mac in macs) {
        val rssi = minOf(mine.aps[mac] ?: Int.MIN_VALUE, other.aps[mac] ?: Int.MIN_VALUE)
        if (rssi > best) {
            best = rssi
            bestMac = mac
        }
    }
    return mine.ssids[bestMac] ?: other.ssids[bestMac] ?: otherKey.level
}

private fun solveLinear3(m: Array<DoubleArray>, rhsIn: DoubleArray): DoubleArray? {
    val a = Array(3) { m[it].copyOf() }
    val rhs = rhsIn.copyOf()
    for (col in 0..2) {
        var pivot = col
        for (row in col + 1..2) if (abs(a[row][col]) > abs(a[pivot][col])) pivot = row
        if (abs(a[pivot][col]) < 1e-12) return null
        val swap = a[col]
        a[col] = a[pivot]
        a[pivot] = swap
        val saved = rhs[col]
        rhs[col] = rhs[pivot]
        rhs[pivot] = saved
        val div = a[col][col]
        for (k in col..2) a[col][k] /= div
        rhs[col] /= div
        for (row in 0..2) {
            if (row == col) continue
            val factor = a[row][col]
            for (k in col..2) a[row][k] -= factor * a[col][k]
            rhs[row] -= factor * rhs[col]
        }
    }
    return rhs
}
