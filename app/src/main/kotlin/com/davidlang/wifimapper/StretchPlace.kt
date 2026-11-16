package com.davidlang.wifimapper

import kotlin.math.abs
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

/** A normal geomagnetic field is this band, in microteslas. Outside it lowers compass quality. */
private const val FIELD_UT_MIN = 25.0
private const val FIELD_UT_MAX = 65.0

/** Compass quality with a normal field and no heading spread. A pair must clear twice this. */
private const val COMPASS_QUALITY = 2.0

data class PlaceSettings(
    val gpsAnchorM: Double = WalkConstants.GPS_ANCHOR_ACCURACY_M,
    val stepDriftM: Double = WalkConstants.STEP_DRIFT_M,
    val moveNoticeM: Double = WalkConstants.MOVE_NOTICE_M,
    val arcoreScaleMin: Double = WalkConstants.ARCORE_SCALE_MIN,
    val arcoreScaleMax: Double = WalkConstants.ARCORE_SCALE_MAX,
    val gpsPairFactor: Double = WalkConstants.GPS_PAIR_FACTOR,
    val directionDisagreeDeg: Double = WalkConstants.DIRECTION_DISAGREE_DEG,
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
) {
    companion object
}

data class SolvedStretch(val run: String, val level: String, val placement: StretchPlacement)

data class PlacementShift(val frame: String, val meters: Double, val grade: String)

data class StretchRef(val run: String, val level: String, val frame: String)

class PlacementIndex(
    private val byKey: Map<StretchRef, StretchPlacement>,
    private val compassYaw: Map<StretchRef, Double>,
) {
    fun get(line: RecordedLine, frame: String): StretchPlacement? = byKey[ref(line, frame)]

    fun yaw(line: RecordedLine, frame: String, placement: StretchPlacement): Double {
        if (placement.yawRad != null) return placement.yawRad
        return compassYaw[ref(line, frame)] ?: 0.0
    }

    private fun ref(line: RecordedLine, frame: String): StretchRef {
        return StretchRef(sourceRunOf(line), line.level, frame)
    }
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
    return PlacementIndex(by, yaw)
}

fun applyPlacement(placement: StretchPlacement, x: Double, y: Double, yaw: Double): Pair<Double, Double> {
    return Similarity(placement.tx, placement.ty, yaw, placement.scale).apply(x, y)
}

/** A hand fit is weak unless a strong or solid placement is already on the stretch. */
fun retainedGrade(existing: String?, handFit: Boolean): String {
    if (existing == GRADE_STRONG || existing == GRADE_SOLID) return existing
    if (handFit || existing == GRADE_WEAK) return GRADE_WEAK
    return GRADE_UNPLACED
}

fun sourceRunOf(line: RecordedLine): String = line.sourceRun?.takeIf { it.isNotEmpty() } ?: line.run

/**
 * One placement per stretch. Older lines are not an input.
 * RTT, UWB, RSSI, and scan lines are not stretch members and are not constraints.
 */
fun solvePlacements(
    lines: List<RecordedLine>,
    venues: Map<String, VenueMap>,
    settings: PlaceSettings,
    fieldUt: Double?,
): List<SolvedStretch> {
    val groups = LinkedHashMap<StretchRef, MutableList<RecordedLine>>()
    for (line in lines) {
        if (line.type == "rtt" || line.type == "uwb" || line.type == "ble" || line.type == "scan") continue
        val placed = placeSample(line) ?: continue
        val key = StretchRef(sourceRunOf(line), line.level, placed.key)
        groups.getOrPut(key) { ArrayList() }.add(line)
    }
    val order = groups.keys.sortedBy { key -> groups.getValue(key).minOf { it.seq } }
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
                venues[key.level] ?: VenueMap.empty(),
                settings,
                fieldUt,
                shared,
                soFar,
            )
        }
        val changed = order.any { placementChanged(known[it], next.getValue(it)) }
        known = HashMap(next)
        round += 1
        if (!changed) break
    }
    return order.map { SolvedStretch(it.run, it.level, known.getValue(it)) }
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
)

private data class StopStats(val fixCount: Int, val spanMs: Long, val spreadM: Double, val accuracyM: Double)

private data class Reading(val yaw: Double, val quality: Double)

private fun solveOne(
    key: StretchRef,
    members: List<RecordedLine>,
    lines: List<RecordedLine>,
    venue: VenueMap,
    settings: PlaceSettings,
    fieldUt: Double?,
    shared: List<Constraint>,
    known: Map<StretchRef, StretchPlacement>,
): StretchPlacement {
    val spread = headingSpread(members.mapNotNull { it.location?.heading })
    val absolute = absoluteConstraints(key, members, lines, venue, settings)
    val constraints = absolute + shared.filter { it.seq !in absolute.flatMap { row -> row.seqs }.toSet() }
    if (constraints.isNotEmpty()) {
        return fitConstraints(key, members, lines, settings, fieldUt, spread, constraints)
    }
    if (key.frame.startsWith("ar:")) {
        return bridgeOrUnplaced(key, members, lines, settings, fieldUt, spread, known)
    }
    return base(key, GRADE_WEAK, 0.0, 0.0, 1.0, emptyList(), null, fieldUt, spread, null)
}

private fun fitConstraints(
    key: StretchRef,
    members: List<RecordedLine>,
    lines: List<RecordedLine>,
    settings: PlaceSettings,
    fieldUt: Double?,
    spread: Double?,
    constraints: List<Constraint>,
): StretchPlacement {
    val compass = compassYaw(lines, key)
    val compassQ = compassQuality(fieldUt, spread, anchorAccuracy(lines, key))
    val readings = directionReadings(constraints)
    val choice = chooseDirection(readings, compass, compassQ, settings)
    val geometryYaw = choice.yawRad ?: compass ?: 0.0
    val solvedScale = if (constraints.size >= 2 && key.frame != "gps") farthestScale(constraints) else 1.0
    val arcore = key.frame.startsWith("ar:")
    val rejected = if (arcore && solvedScale.isFinite() && (solvedScale < settings.arcoreScaleMin || solvedScale > settings.arcoreScaleMax)) {
        solvedScale
    } else {
        null
    }
    val scale = when {
        rejected != null -> 1.0
        key.frame == "gps" -> 1.0
        solvedScale.isFinite() && solvedScale > 0.05 -> solvedScale
        else -> 1.0
    }
    val (tx, ty) = translation(geometryYaw, scale, constraints)
    var grade = when {
        constraints.size >= 2 -> GRADE_SOLID
        choice.directionChosen -> GRADE_STRONG
        else -> GRADE_WEAK
    }
    if (choice.undecided) grade = lowerGrade(grade)
    val residual = if (constraints.size >= 2) residual(tx, ty, geometryYaw, scale, constraints) else null
    val stop = constraints.mapNotNull { it.stop }.maxByOrNull { it.fixCount }
    val seqs = constraints.flatMap { it.seqs }.distinct().sorted()
    return StretchPlacement(
        version = 0,
        frame = key.frame,
        grade = grade,
        tx = tx,
        ty = ty,
        scale = scale,
        seqs = seqs,
        yawRad = choice.yawRad,
        residualM = residual,
        rejectedScale = rejected,
        fieldUt = fieldUt?.takeIf { it.isFinite() },
        headingSpreadRad = spread,
        fixCount = stop?.fixCount,
        spanMs = stop?.spanMs,
        spreadM = stop?.spreadM,
        accuracyM = stop?.accuracyM,
        compassRejected = if (choice.rejected) true else null,
        rejectReason = choice.reason,
    )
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
    val group = largestAgreeing(disagree, limit)
    if (group.size >= 2) {
        return DirectionChoice(circMean(group.map { it.yaw }), true, "two_directions", false, true)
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

private fun directionReadings(constraints: List<Constraint>): List<Reading> {
    val out = ArrayList<Reading>()
    for (i in constraints.indices) {
        for (j in i + 1 until constraints.size) {
            val a = constraints[i]
            val b = constraints[j]
            val lx = b.localX - a.localX
            val ly = b.localY - a.localY
            val wx = b.worldX - a.worldX
            val wy = b.worldY - a.worldY
            val local = hypot(lx, ly)
            val world = hypot(wx, wy)
            if (local < 0.5 || world < 0.5) continue
            val yaw = wrapPi(atan2(wy, wx) - atan2(ly, lx))
            val acc = max(max(a.accuracyM, b.accuracyM), 0.5)
            out += Reading(yaw, world / acc)
        }
    }
    return out
}

private fun farthestScale(constraints: List<Constraint>): Double {
    var best = 0.0
    var scale = 1.0
    for (i in constraints.indices) {
        for (j in i + 1 until constraints.size) {
            val a = constraints[i]
            val b = constraints[j]
            val local = hypot(b.localX - a.localX, b.localY - a.localY)
            val world = hypot(b.worldX - a.worldX, b.worldY - a.worldY)
            if (local > best) {
                best = local
                scale = world / local
            }
        }
    }
    return scale
}

private fun translation(yaw: Double, scale: Double, constraints: List<Constraint>): Pair<Double, Double> {
    var lx = 0.0
    var ly = 0.0
    var wx = 0.0
    var wy = 0.0
    for (row in constraints) {
        val turned = Similarity(radians = yaw).apply(row.localX, row.localY)
        lx += scale * turned.first
        ly += scale * turned.second
        wx += row.worldX
        wy += row.worldY
    }
    val n = constraints.size.toDouble()
    return (wx / n - lx / n) to (wy / n - ly / n)
}

private fun residual(tx: Double, ty: Double, yaw: Double, scale: Double, constraints: List<Constraint>): Double {
    var sum = 0.0
    val sim = Similarity(tx, ty, yaw, scale)
    for (row in constraints) {
        val (x, y) = sim.apply(row.localX, row.localY)
        val err = hypot(x - row.worldX, y - row.worldY)
        sum += err * err
    }
    return sqrt(sum / constraints.size.toDouble())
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
    )
}

private fun absoluteConstraints(
    key: StretchRef,
    members: List<RecordedLine>,
    lines: List<RecordedLine>,
    venue: VenueMap,
    settings: PlaceSettings,
): List<Constraint> {
    val fixes = ArrayList<FixObs>()
    for (line in members) {
        val gps = goodFix(line, settings) ?: continue
        val local = placeSample(line) ?: continue
        fixes += FixObs(line.seq, line.clocks.utcMs, line.clocks.monoUs, local.x, local.y, gps.east, gps.north, gps.accuracy)
    }
    val consumed = HashSet<Int>()
    val out = ArrayList<Constraint>()
    for (span in stillSpans(members.filter { it.type == "position" }.sortedBy { it.seq })) {
        val inStop = fixes.filter { it.monoUs in span.startMono..span.endMono || it.seq in span.seqs }
        if (inStop.size < 2) continue
        inStop.forEach { consumed += it.seq }
        out += stopConstraint(inStop)
    }
    val free = fixes.filter { it.seq !in consumed }
    out += clusterFixes(free, settings.gpsPairFactor)
    for (line in lines) {
        if (line.type != "mark" || line.level != key.level || sourceRunOf(line) != key.run) continue
        val local = placeSample(line) ?: continue
        if (local.key != key.frame) continue
        val radio = surveyedRadio(venue, line.markBssid) ?: continue
        out += Constraint(
            line.seq,
            listOf(line.seq),
            local.x,
            local.y,
            radio.x,
            radio.y,
            max(radio.radiusM, 0.5),
        )
    }
    return out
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

private fun stillPair(a: RecordedLine, b: RecordedLine): Boolean {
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
    val seqs = fixes.map { it.seq }.distinct().sorted()
    return Constraint(
        seqs.first(),
        seqs,
        lx,
        ly,
        east,
        north,
        accuracy,
        StopStats(fixes.size, span, spread, accuracy),
    )
}

private fun clusterFixes(fixes: List<FixObs>, factor: Double): List<Constraint> {
    val parent = IntArray(fixes.size) { it }
    fun find(i: Int): Int {
        var at = i
        while (parent[at] != at) at = parent[at]
        return at
    }
    for (i in fixes.indices) {
        for (j in i + 1 until fixes.size) {
            val dist = hypot(fixes[i].east - fixes[j].east, fixes[i].north - fixes[j].north)
            val limit = factor * max(fixes[i].accuracy, fixes[j].accuracy)
            if (dist <= limit) parent[find(i)] = find(j)
        }
    }
    val groups = LinkedHashMap<Int, MutableList<FixObs>>()
    for (i in fixes.indices) groups.getOrPut(find(i)) { ArrayList() }.add(fixes[i])
    return groups.values.map { group ->
        val best = group.minWith(compareBy<FixObs> { it.accuracy }.thenBy { it.seq })
        Constraint(
            best.seq,
            group.map { it.seq }.distinct().sorted(),
            best.localX,
            best.localY,
            best.east,
            best.north,
            best.accuracy,
        )
    }
}

private fun surveyedRadio(venue: VenueMap, bssid: String?): VenueRadio? {
    val mac = realMac(bssid) ?: return null
    return venue.radios.firstOrNull { radio ->
        !radio.estimate && radio.x.isFinite() && radio.y.isFinite() &&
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
            val linked = linkedWorld(key, label, null, groups, known, lines)
            if (linked != null) {
                out += Constraint(mark.seq, listOf(mark.seq), local.x, local.y, linked.first, linked.second, 1.0)
                continue
            }
        }
        val mac = realMac(mark.markBssid) ?: continue
        if (surveyedRadio(venue, mac) == null) continue
        val linked = linkedWorld(key, null, mac, groups, known, lines) ?: continue
        out += Constraint(mark.seq, listOf(mark.seq), local.x, local.y, linked.first, linked.second, 1.0)
    }
    return out
}

private fun linkedWorld(
    key: StretchRef,
    label: String?,
    mac: String?,
    groups: Map<StretchRef, List<RecordedLine>>,
    known: Map<StretchRef, StretchPlacement>,
    lines: List<RecordedLine>,
): Pair<Double, Double>? {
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
            return applyPlacement(placement, local.x, local.y, yaw)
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

private fun anchorAccuracy(lines: List<RecordedLine>, key: StretchRef): Double? {
    if (!key.frame.startsWith("ar:")) return null
    val generation = key.frame.removePrefix("ar:").toIntOrNull() ?: return null
    return lines.firstOrNull { line ->
        line.level == key.level && sourceRunOf(line) == key.run && line.anchor?.generation == generation
    }?.anchor?.headingAccuracyRad
}

private fun compassQuality(fieldUt: Double?, spread: Double?, accuracy: Double?): Double {
    var quality = COMPASS_QUALITY
    if (fieldUt != null && fieldUt.isFinite() && (fieldUt < FIELD_UT_MIN || fieldUt > FIELD_UT_MAX)) {
        val excess = if (fieldUt < FIELD_UT_MIN) FIELD_UT_MIN - fieldUt else fieldUt - FIELD_UT_MAX
        quality *= FIELD_UT_MIN / (FIELD_UT_MIN + excess)
    }
    val wobble = spread ?: accuracy
    if (wobble != null && wobble.isFinite() && wobble > 0.0) quality *= 1.0 / (1.0 + wobble)
    return quality
}

private fun headingSpread(headings: List<Double>): Double? {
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
