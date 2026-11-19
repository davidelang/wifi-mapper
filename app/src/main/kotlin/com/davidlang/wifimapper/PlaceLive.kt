package com.davidlang.wifimapper

import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Per-stretch state for the open run. A pass folds the new lines into this and
 * solves only the stretches those lines touch. Closing the run drops it.
 * The file is not changed by holding it.
 */
internal class PlaceBook {
    val lines = ArrayList<RecordedLine>()
    val closed = HashMap<StretchRef, StretchPlacement>()
    val drawn = HashMap<StretchRef, StretchPlacement>()
    val compass = HashMap<StretchRef, Double>()
    val lastLocal = HashMap<StretchRef, Pair<Double, Double>>()
    val lastWritten = HashMap<StretchRef, StretchPlacement>()
    val rejectAtUtc = HashMap<StretchRef, Long>()
    private val sums = HashMap<StretchRef, StretchSums>()
    private val lastPosition = HashMap<StretchRef, RecordedLine>()
    private val poses = HashMap<StretchRef, ArrayList<PoseStamp>>()
    private var opening = emptySet<StretchRef>()
    private val levels = LinkedHashSet<String>()
    private var ranges = false
    var snapshotLines: () -> List<RecordedLine> = { emptyList() }
    var fileSolve: ((Set<Int>, Map<StretchRef, StretchPlacement>, Map<StretchRef, StretchPlacement>, Map<String, VenueMap>, PlaceSettings) -> TouchedPlacements)? = null

    fun levels(): Set<String> = levels

    fun gradeOf(line: RecordedLine): Pair<String, Double?>? {
        val key = memberStretch(line) ?: return null
        val placed = drawn[key] ?: return null
        return placed.grade to placed.yawRad
    }

    fun clear() {
        lines.clear()
        closed.clear()
        drawn.clear()
        compass.clear()
        lastLocal.clear()
        lastWritten.clear()
        rejectAtUtc.clear()
        sums.clear()
        lastPosition.clear()
        poses.clear()
        opening = emptySet()
        levels.clear()
        ranges = false
    }

    fun note(batch: List<RecordedLine>) {
        for (line in batch) {
            levels.add(line.level)
            noteCompass(line)
            if (line.type == "uwb" && line.uwbResult?.distanceM != null) ranges = true
            if (line.type == "rtt" && line.rtt?.status == "success" && line.rtt?.distanceM != null) ranges = true
            if (line.type == "scan" && line.bssids.orEmpty().any { it.rtt?.status == "success" && it.rtt?.distanceM != null }) {
                ranges = true
            }
            if (line.type == "scan" && line.location?.uwb.orEmpty().any { it.distanceM != null }) ranges = true
            if (line.type == "position" || line.type == "gps" || line.type == "gnss") lines.add(line)
            val key = memberStretch(line) ?: continue
            val local = placeSample(line) ?: continue
            rememberPose(key, line, local.x, local.y)
            lastLocal[key] = local.x to local.y
            if (opening.isEmpty() && line.type !in NON_MEMBER) opening = setOf(key)
            if (line.type == "position") lastPosition[key] = line
        }
    }

    fun placementIndex(): PlacementIndex {
        return PlacementIndex(HashMap(drawn), HashMap(compass), opening)
    }

    fun canFast(batch: List<RecordedLine>, venues: Map<String, VenueMap>): Boolean {
        if (ranges) return false
        if (batch.isEmpty()) return true
        for (line in batch) {
            if (line.type !in FAST_TYPES) return false
            val venue = venues[line.level] ?: VenueMap.empty()
            if (venue.gps.isNotEmpty() || venue.radios.isNotEmpty()) return false
            val gps = line.location?.gps
            if (gps?.source == "differential") return false
            val key = placeKey(line) ?: continue
            val state = sums[key] ?: return false
            val placed = drawn[key] ?: return false
            if (placed.grade != GRADE_STRONG && placed.grade != GRADE_SOLID) return false
            if (placed.headingDriftRadPerM != null) return false
            if ((placed.into ?: INTO_WALK) != INTO_WALK) return false
            if (placed.bridge == true) return false
            if (placed.rejected.isNotEmpty()) return false
            if (key.frame.startsWith("ar:") && compass[key] == null) return false
            if (line.type == "position") {
                val prev = lastPosition[key]
                if (prev != null && prev.seq != line.seq && stillPair(prev, line)) return false
            }
            if (gps != null && fixMeters(line, state.settings) != null) {
                val time = gps.timeMs ?: return false
                if (time in state.times) return false
            }
        }
        return true
    }

    /** Fold [batch] with the sums already held. Does not scan older lines. */
    fun fast(batch: List<RecordedLine>, settings: PlaceSettings): TouchedPlacements {
        val touched = LinkedHashSet<StretchRef>()
        val nextSums = HashMap<StretchRef, StretchSums>()
        for ((key, state) in sums) nextSums[key] = state
        val grouped = LinkedHashMap<StretchRef, LinkedHashMap<Long, MutableList<RecordedLine>>>()
        for (line in batch) {
            val key = placeKey(line) ?: continue
            touched.add(key)
            if (nextSums[key] == null) return failFast(batch, settings)
            val gps = line.location?.gps ?: continue
            if (fixMeters(line, settings) == null) continue
            val time = gps.timeMs ?: return failFast(batch, settings)
            grouped.getOrPut(key) { LinkedHashMap() }.getOrPut(time) { ArrayList() }.add(line)
        }
        for ((key, byTime) in grouped) {
            var current = nextSums[key] ?: return failFast(batch, settings)
            for ((time, group) in byTime) {
                if (time in current.times) return failFast(batch, settings)
                val point = oneFix(key, time, group, settings) ?: continue
                if (!fastPointOk(key, current, point, settings)) return failFast(batch, settings)
                current = current.add(point, time)
            }
            nextSums[key] = current
        }
        if (touched.isEmpty()) return TouchedPlacements(HashMap(closed), HashMap(drawn))
        val closedOut = HashMap(closed)
        val drawnOut = HashMap(drawn)
        for (key in touched) {
            val state = nextSums[key] ?: continue
            val prev = drawn[key] ?: return failFast(batch, settings)
            val placement = placementFrom(key, state, prev, settings)
            if (placement.grade != GRADE_STRONG && placement.grade != GRADE_SOLID) return failFast(batch, settings)
            if (placement.rejected.isNotEmpty()) return failFast(batch, settings)
            closedOut[key] = placement
            drawnOut[key] = placement
        }
        sums.clear()
        sums.putAll(nextSums)
        closed.clear()
        closed.putAll(closedOut)
        drawn.clear()
        drawn.putAll(drawnOut)
        return TouchedPlacements(closedOut, drawnOut)
    }

    fun full(
        snapshot: List<RecordedLine>,
        batch: List<RecordedLine>,
        venues: Map<String, VenueMap>,
        settings: PlaceSettings,
        rawFixes: List<RecordedLine>? = null,
    ): TouchedPlacements {
        val seqs = batch.map { it.seq }.toSet()
        val solver = fileSolve
        val touched = if (solver != null) {
            solver(seqs, HashMap(closed), HashMap(drawn), venues, settings)
        } else {
            solveTouched(snapshot, venues, settings, seqs, closed, drawn, rawFixes)
        }
        closed.clear()
        closed.putAll(touched.closed)
        drawn.clear()
        drawn.putAll(touched.drawn)
        reseed(if (snapshot.isNotEmpty()) snapshot else lines, venues, settings)
        return touched
    }

    private var fastVenues: Map<String, VenueMap> = emptyMap()

    fun rememberVenues(venues: Map<String, VenueMap>) {
        fastVenues = HashMap(venues)
    }

    private fun failFast(batch: List<RecordedLine>, settings: PlaceSettings): TouchedPlacements {
        sums.clear()
        val venues = HashMap(fastVenues)
        for (level in levels) if (level !in venues) venues[level] = VenueMap.empty()
        if (fileSolve != null) return full(emptyList(), batch, venues, settings)
        return full(snapshotLines(), batch, venues, settings)
    }

    private fun reseed(snapshot: List<RecordedLine>, venues: Map<String, VenueMap>, settings: PlaceSettings) {
        sums.clear()
        for ((key, placement) in drawn) {
            if (placement.grade != GRADE_STRONG && placement.grade != GRADE_SOLID) continue
            if (placement.headingDriftRadPerM != null || placement.bridge == true) continue
            if (placement.rejected.isNotEmpty()) continue
            if ((placement.into ?: INTO_WALK) != INTO_WALK) continue
            val venue = venues[key.level] ?: VenueMap.empty()
            if (venue.gps.isNotEmpty() || venue.radios.isNotEmpty()) continue
            if (key.frame.startsWith("ar:") && compass[key] == null) continue
            val seeded = seed(key, snapshot, settings) ?: continue
            sums[key] = seeded
        }
    }

    private fun seed(key: StretchRef, snapshot: List<RecordedLine>, settings: PlaceSettings): StretchSums? {
        val positions = ArrayList<RecordedLine>()
        for (line in snapshot) {
            if (line.type == "position" && memberStretch(line) == key) positions.add(line)
        }
        for (i in 0 until positions.size - 1) {
            if (stillPair(positions[i], positions[i + 1])) return null
        }
        val grouped = LinkedHashMap<Long, MutableList<RecordedLine>>()
        for (line in snapshot) {
            if (memberStretch(line) != key) continue
            val gps = line.location?.gps ?: continue
            if (gps.source == "differential") return null
            val time = gps.timeMs ?: return null
            if (fixMeters(line, settings) == null) continue
            grouped.getOrPut(time) { ArrayList() }.add(line)
        }
        var state = StretchSums(settings)
        for ((time, group) in grouped) {
            val point = oneFix(key, time, group, settings) ?: continue
            state = state.add(point, time)
        }
        if (state.n < 2) return null
        return state
    }

    private fun fastPointOk(key: StretchRef, state: StretchSums, point: FitPoint, settings: PlaceSettings): Boolean {
        val yaw = fitYaw(key)
        val trial = state.add(point, point.timeMs)
        val scale = trial.scale(key)
        if (!scale.isFinite() || scale <= 0.05) return false
        if (key.frame.startsWith("ar:") && (scale < settings.arcoreScaleMin || scale > settings.arcoreScaleMax)) {
            return false
        }
        val (tx, ty) = trial.translation(yaw, scale)
        val turnedX = scale * (cos(yaw) * point.lx - sin(yaw) * point.ly)
        val turnedY = scale * (sin(yaw) * point.lx + cos(yaw) * point.ly)
        val err = hypot(tx + turnedX - point.wx, ty + turnedY - point.wy)
        if (err > settings.outlierSigma * max(point.acc, 1e-6)) return false
        val prev = state.last
        if (prev != null) {
            val lx = point.lx - prev.lx
            val ly = point.ly - prev.ly
            val wx = point.wx - prev.wx
            val wy = point.wy - prev.wy
            if (hypot(lx, ly) >= 0.5 && hypot(wx, wy) >= 0.5) {
                val chord = wrapPi(atan2(wy, wx) - atan2(ly, lx))
                if (angDiff(chord, yaw) > Math.toRadians(settings.directionDisagreeDeg)) return false
            }
        }
        return true
    }

    private fun placementFrom(
        key: StretchRef,
        state: StretchSums,
        prev: StretchPlacement,
        settings: PlaceSettings,
    ): StretchPlacement {
        val yaw = fitYaw(key)
        val raw = state.scale(key)
        val scale = when {
            key.frame == "gps" -> 1.0
            raw.isFinite() && raw > 0.05 -> raw
            else -> 1.0
        }
        val (tx, ty) = state.translation(yaw, scale)
        val norm = state.normalized(tx, ty, yaw, scale)
        val span = state.worldSpan()
        val spanOk = span != null && span.distance > settings.gpsPairFactor * max(span.a.acc, span.b.acc)
        var grade = if (state.n >= 2 && spanOk && norm <= settings.gpsResidualRms) GRADE_SOLID else GRADE_STRONG
        if (state.n >= 2 && norm > settings.outlierSigma) grade = GRADE_WEAK
        return prev.copy(
            version = 0,
            grade = grade,
            tx = tx,
            ty = ty,
            scale = scale,
            seqs = listOf(state.firstSeq, state.lastSeq).distinct().sorted(),
            residualM = if (state.n >= 2) norm else prev.residualM,
            movingCount = if (state.moving == 0) null else state.moving,
            yawRad = null,
            rejected = emptyList(),
            bridge = null,
            into = INTO_WALK,
            headingDriftRadPerM = null,
        )
    }

    private fun fitYaw(key: StretchRef): Double {
        if (key.frame == "steps" || key.frame == "gps") return 0.0
        return compass[key] ?: 0.0
    }

    private fun noteCompass(line: RecordedLine) {
        val anchor = line.anchor ?: return
        val heading = anchor.heading ?: return
        compass[StretchRef(sourceRunOf(line), line.level, "ar:" + anchor.generation)] = -heading
    }

    private fun placeKey(line: RecordedLine): StretchRef? {
        val local = placeSample(line) ?: return null
        return StretchRef(sourceRunOf(line), line.level, local.key)
    }

    private fun memberStretch(line: RecordedLine): StretchRef? {
        if (line.type in NON_MEMBER) return null
        return placeKey(line)
    }

    private fun rememberPose(key: StretchRef, line: RecordedLine, x: Double, y: Double) {
        val list = poses.getOrPut(key) { ArrayList() }
        val stamp = PoseStamp(line.clocks.monoUs, line.clocks.utcMs, x, y)
        if (list.isEmpty() || stamp.monoUs >= list.last().monoUs) {
            list.add(stamp)
            return
        }
        var lo = 0
        var hi = list.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (list[mid].monoUs < stamp.monoUs) lo = mid + 1 else hi = mid
        }
        list.add(lo, stamp)
    }

    /** One `time_ms` is one fix. The local pose is the bracket around `elapsedRealtimeMs`. */
    private fun oneFix(
        key: StretchRef,
        time: Long,
        group: List<RecordedLine>,
        settings: PlaceSettings,
    ): FitPoint? {
        if (group.isEmpty()) return null
        val chosen = group.minWith(compareBy({ abs(it.clocks.utcMs - time) }, { it.seq }))
        val meters = fixMeters(chosen, settings) ?: return null
        val local = bracketedPose(key, chosen) ?: return null
        return FitPoint(local.first, local.second, meters.first, meters.second, meters.third, chosen.seq, time)
    }

    /**
     * Same bracket as [pairedLocal]. A fix with no elapsed realtime uses the nearest pose by utc.
     * A gap wider than two seconds keeps the carrying line.
     */
    private fun bracketedPose(key: StretchRef, line: RecordedLine): Pair<Double, Double>? {
        val own = placeSample(line) ?: return null
        if (own.key != key.frame) return null
        val list = poses[key]
        if (list.isNullOrEmpty()) return own.x to own.y
        val elapsed = line.location?.gps?.elapsedRealtimeMs
        if (elapsed == null) {
            val target = line.location?.gps?.timeMs ?: line.clocks.utcMs
            var best = list[0]
            var bestD = abs(best.utcMs - target)
            for (i in 1 until list.size) {
                val d = abs(list[i].utcMs - target)
                if (d < bestD) {
                    best = list[i]
                    bestD = d
                }
            }
            return best.x to best.y
        }
        val target = elapsed * 1000L
        val before = lastMonoAtMost(list, target)
        val after = firstMonoAtLeast(list, target)
        if (before < 0 || after < 0) return own.x to own.y
        val lo = list[before]
        val hi = list[after]
        val span = hi.monoUs - lo.monoUs
        if (span > WalkConstants.SOURCE_MAX_AGE_NS / 1000L) return own.x to own.y
        if (span <= 0L) return lo.x to lo.y
        val t = (target - lo.monoUs).toDouble() / span.toDouble()
        return (lo.x + (hi.x - lo.x) * t) to (lo.y + (hi.y - lo.y) * t)
    }
}

private fun fixMeters(line: RecordedLine, settings: PlaceSettings): Triple<Double, Double, Double>? {
    val gps = line.location?.gps ?: return null
    val acc = gps.accuracyM ?: return null
    if (!acc.isFinite() || acc < 0.0 || acc > settings.gpsAnchorM) return null
    val east = line.location?.gpsEastM ?: return null
    val north = line.location?.gpsNorthM ?: return null
    if (!east.isFinite() || !north.isFinite()) return null
    return Triple(east, north, acc)
}

private data class PoseStamp(val monoUs: Long, val utcMs: Long, val x: Double, val y: Double)

private fun lastMonoAtMost(list: List<PoseStamp>, target: Long): Int {
    var lo = 0
    var hi = list.size - 1
    var ans = -1
    while (lo <= hi) {
        val mid = (lo + hi) ushr 1
        if (list[mid].monoUs <= target) {
            ans = mid
            lo = mid + 1
        } else {
            hi = mid - 1
        }
    }
    return ans
}

private fun firstMonoAtLeast(list: List<PoseStamp>, target: Long): Int {
    var lo = 0
    var hi = list.size - 1
    var ans = -1
    while (lo <= hi) {
        val mid = (lo + hi) ushr 1
        if (list[mid].monoUs >= target) {
            ans = mid
            hi = mid - 1
        } else {
            lo = mid + 1
        }
    }
    return ans
}

private val NON_MEMBER = setOf("rtt", "uwb", "ble", "scan", "placement", "placement_save", "placement_error")
private val FAST_TYPES = setOf("position", "gps", "rtt", "ble", "scan")

private data class FitPoint(
    val lx: Double,
    val ly: Double,
    val wx: Double,
    val wy: Double,
    val acc: Double,
    val seq: Int,
    val timeMs: Long,
)

private data class WorldSpan(val distance: Double, val a: FitPoint, val b: FitPoint)

private class StretchSums(val settings: PlaceSettings) {
    var n: Int = 0
    var moving: Int = 0
    var firstSeq: Int = 0
    var lastSeq: Int = 0
    var sumU: Double = 0.0
    var sumUlx: Double = 0.0
    var sumUly: Double = 0.0
    var sumUwx: Double = 0.0
    var sumUwy: Double = 0.0
    var sumUlx2: Double = 0.0
    var sumUly2: Double = 0.0
    var sumUlxly: Double = 0.0
    var sumUwx2: Double = 0.0
    var sumUwy2: Double = 0.0
    var sumUlxwx: Double = 0.0
    var sumUlxwy: Double = 0.0
    var sumUlywx: Double = 0.0
    var sumUlywy: Double = 0.0
    val times = HashSet<Long>()
    var localHull: List<FitPoint> = emptyList()
    var worldHull: List<FitPoint> = emptyList()
    var last: FitPoint? = null

    fun add(point: FitPoint, timeMs: Long): StretchSums {
        val next = StretchSums(settings)
        next.n = n + 1
        next.moving = moving + 1
        next.firstSeq = if (n == 0 || point.seq < firstSeq) point.seq else firstSeq
        next.lastSeq = if (n == 0 || point.seq > lastSeq) point.seq else lastSeq
        val u = 1.0 / (point.acc * point.acc).coerceAtLeast(1e-6)
        next.sumU = sumU + u
        next.sumUlx = sumUlx + u * point.lx
        next.sumUly = sumUly + u * point.ly
        next.sumUwx = sumUwx + u * point.wx
        next.sumUwy = sumUwy + u * point.wy
        next.sumUlx2 = sumUlx2 + u * point.lx * point.lx
        next.sumUly2 = sumUly2 + u * point.ly * point.ly
        next.sumUlxly = sumUlxly + u * point.lx * point.ly
        next.sumUwx2 = sumUwx2 + u * point.wx * point.wx
        next.sumUwy2 = sumUwy2 + u * point.wy * point.wy
        next.sumUlxwx = sumUlxwx + u * point.lx * point.wx
        next.sumUlxwy = sumUlxwy + u * point.lx * point.wy
        next.sumUlywx = sumUlywx + u * point.ly * point.wx
        next.sumUlywy = sumUlywy + u * point.ly * point.wy
        next.times.addAll(times)
        next.times.add(timeMs)
        next.localHull = growHull(localHull, point) { it.lx to it.ly }
        next.worldHull = growHull(worldHull, point) { it.wx to it.wy }
        next.last = point
        return next
    }

    fun scale(key: StretchRef): Double {
        if (key.frame == "gps") return 1.0
        val pair = farthest(localHull) { it.lx to it.ly } ?: return 1.0
        val local = hypot(pair.second.lx - pair.first.lx, pair.second.ly - pair.first.ly)
        if (local < 1e-9) return 1.0
        val world = hypot(pair.second.wx - pair.first.wx, pair.second.wy - pair.first.wy)
        return world / local
    }

    fun translation(yaw: Double, scale: Double): Pair<Double, Double> {
        if (sumU <= 0.0) return 0.0 to 0.0
        val c = cos(yaw)
        val s = sin(yaw)
        val tx = (sumUwx - (scale * c * sumUlx - scale * s * sumUly)) / sumU
        val ty = (sumUwy - (scale * s * sumUlx + scale * c * sumUly)) / sumU
        return tx to ty
    }

    fun normalized(tx: Double, ty: Double, yaw: Double, scale: Double): Double {
        if (n <= 0) return 0.0
        val c = cos(yaw)
        val s = sin(yaw)
        val p = scale * c
        val q = -scale * s
        val r = scale * s
        val t = scale * c
        val sum = quad(tx, p, q, sumUwx, sumUwx2, sumUlxwx, sumUlywx) +
            quad(ty, r, t, sumUwy, sumUwy2, sumUlxwy, sumUlywy)
        return sqrt((sum / n.toDouble()).coerceAtLeast(0.0))
    }

    private fun quad(
        k: Double,
        p: Double,
        q: Double,
        sumUw: Double,
        sumUw2: Double,
        sumUlxw: Double,
        sumUlyw: Double,
    ): Double {
        return k * k * sumU +
            p * p * sumUlx2 +
            q * q * sumUly2 +
            sumUw2 +
            2.0 * k * p * sumUlx +
            2.0 * k * q * sumUly -
            2.0 * k * sumUw +
            2.0 * p * q * sumUlxly -
            2.0 * p * sumUlxw -
            2.0 * q * sumUlyw
    }

    fun worldSpan(): WorldSpan? {
        val pair = farthest(worldHull) { it.wx to it.wy } ?: return null
        val distance = hypot(pair.second.wx - pair.first.wx, pair.second.wy - pair.first.wy)
        return WorldSpan(distance, pair.first, pair.second)
    }
}

private fun growHull(
    hull: List<FitPoint>,
    point: FitPoint,
    xy: (FitPoint) -> Pair<Double, Double>,
): List<FitPoint> {
    return convexOf(if (hull.isEmpty()) listOf(point) else hull + point, xy)
}

private data class HullV(val x: Double, val y: Double, val index: Int)

private fun convexOf(points: List<FitPoint>, xy: (FitPoint) -> Pair<Double, Double>): List<FitPoint> {
    if (points.size <= 2) return points
    val hull = ArrayList<HullV>(points.size)
    for (i in points.indices) {
        val (x, y) = xy(points[i])
        hull.add(HullV(x, y, i))
    }
    val sorted = hull.sortedWith(compareBy({ it.x }, { it.y }, { it.index }))
    val lower = ArrayList<HullV>()
    for (point in sorted) {
        while (lower.size >= 2 && cross(lower[lower.size - 2], lower.last(), point) <= 0.0) lower.removeAt(lower.lastIndex)
        lower.add(point)
    }
    val upper = ArrayList<HullV>()
    for (point in sorted.asReversed()) {
        while (upper.size >= 2 && cross(upper[upper.size - 2], upper.last(), point) <= 0.0) upper.removeAt(upper.lastIndex)
        upper.add(point)
    }
    lower.removeAt(lower.lastIndex)
    upper.removeAt(upper.lastIndex)
    lower.addAll(upper)
    val used = if (lower.size >= 2) lower else sorted
    return used.map { points[it.index] }
}

private fun cross(o: HullV, a: HullV, b: HullV): Double {
    return (a.x - o.x) * (b.y - o.y) - (a.y - o.y) * (b.x - o.x)
}

private fun farthest(
    points: List<FitPoint>,
    xy: (FitPoint) -> Pair<Double, Double>,
): Pair<FitPoint, FitPoint>? {
    if (points.size < 2) return null
    var best = -1.0
    var left = points[0]
    var right = points[1]
    for (i in points.indices) {
        val (ax, ay) = xy(points[i])
        for (j in i + 1 until points.size) {
            val (bx, by) = xy(points[j])
            val d = hypot(ax - bx, ay - by)
            if (d > best) {
                best = d
                left = points[i]
                right = points[j]
            }
        }
    }
    return left to right
}

internal fun PlaceSettings.writeOnto(o: JSONObject) {
    o.put("gps_anchor_m", gpsAnchorM)
    o.put("step_drift_m", stepDriftM)
    o.put("move_notice_m", moveNoticeM)
    o.put("arcore_scale_min", arcoreScaleMin)
    o.put("arcore_scale_max", arcoreScaleMax)
    o.put("gps_pair_factor", gpsPairFactor)
    o.put("direction_disagree_deg", directionDisagreeDeg)
    o.put("outlier_sigma", outlierSigma)
    o.put("venue_max_m", venueMaxM)
    o.put("rtt_max_stddev_m", rttMaxStddevM)
    o.put("rtt_min_successes", rttMinSuccesses)
    o.put("rtt_max_m", rttMaxM)
    o.put("fit_strong_m", fitStrongM)
    o.put("fit_weak_m", fitWeakM)
    o.put("residual_solid_m", residualSolidM)
    o.put("residual_strong_m", residualStrongM)
    o.put("residual_weak_m", residualWeakM)
    o.put("uwb_max_error_m", uwbMaxErrorM)
    o.put("uwb_min_count", uwbMinCount)
    o.put("uwb_off_axis_deg", uwbOffAxisDeg)
    o.put("uwb_angle_weight", uwbAngleWeight)
    o.put("rssi_min_aps", rssiMinAps)
    o.put("rssi_min_dbm", rssiMinDbm)
    o.put("rssi_agree_db", rssiAgreeDb)
    o.put("field_ut_min", fieldUtMin)
    o.put("field_ut_max", fieldUtMax)
    o.put("gps_residual_rms", gpsResidualRms)
}

internal fun placeSettingsFromSave(o: JSONObject): PlaceSettings {
    fun d(key: String, fallback: Double) = o.optDoubleOrNull(key) ?: fallback
    fun i(key: String, fallback: Int) = o.optIntOrNull(key) ?: fallback
    return PlaceSettings(
        gpsAnchorM = d("gps_anchor_m", WalkConstants.GPS_ANCHOR_ACCURACY_M),
        stepDriftM = d("step_drift_m", WalkConstants.STEP_DRIFT_M),
        moveNoticeM = d("move_notice_m", WalkConstants.MOVE_NOTICE_M),
        arcoreScaleMin = d("arcore_scale_min", WalkConstants.ARCORE_SCALE_MIN),
        arcoreScaleMax = d("arcore_scale_max", WalkConstants.ARCORE_SCALE_MAX),
        gpsPairFactor = d("gps_pair_factor", WalkConstants.GPS_PAIR_FACTOR),
        directionDisagreeDeg = d("direction_disagree_deg", WalkConstants.DIRECTION_DISAGREE_DEG),
        outlierSigma = d("outlier_sigma", WalkConstants.OUTLIER_SIGMA),
        venueMaxM = d("venue_max_m", WalkConstants.VENUE_MAX_M),
        rttMaxStddevM = d("rtt_max_stddev_m", WalkConstants.RTT_MAX_STDDEV_M),
        rttMinSuccesses = i("rtt_min_successes", WalkConstants.RTT_MIN_SUCCESSES),
        rttMaxM = d("rtt_max_m", WalkConstants.RTT_MAX_M),
        fitStrongM = d("fit_strong_m", WalkConstants.FIT_STRONG_M),
        fitWeakM = d("fit_weak_m", WalkConstants.FIT_WEAK_M),
        residualSolidM = d("residual_solid_m", WalkConstants.RESIDUAL_SOLID_M),
        residualStrongM = d("residual_strong_m", WalkConstants.RESIDUAL_STRONG_M),
        residualWeakM = d("residual_weak_m", WalkConstants.RESIDUAL_WEAK_M),
        uwbMaxErrorM = d("uwb_max_error_m", WalkConstants.UWB_MAX_ERROR_M),
        uwbMinCount = i("uwb_min_count", WalkConstants.UWB_MIN_COUNT),
        uwbOffAxisDeg = d("uwb_off_axis_deg", WalkConstants.UWB_OFF_AXIS_DEG),
        uwbAngleWeight = d("uwb_angle_weight", WalkConstants.UWB_ANGLE_WEIGHT),
        rssiMinAps = i("rssi_min_aps", WalkConstants.RSSI_MIN_APS),
        rssiMinDbm = i("rssi_min_dbm", WalkConstants.RSSI_MIN_DBM),
        rssiAgreeDb = d("rssi_agree_db", WalkConstants.RSSI_AGREE_DB),
        fieldUtMin = d("field_ut_min", WalkConstants.FIELD_UT_MIN),
        fieldUtMax = d("field_ut_max", WalkConstants.FIELD_UT_MAX),
        gpsResidualRms = d("gps_residual_rms", WalkConstants.GPS_RESIDUAL_RMS),
    )
}

/**
 * Drawn placements plus one `placement_save` line. Does not rewrite the run line.
 * Sequence numbers continue after [lines].
 */
fun placementSaveRecords(
    lines: List<RecordedLine>,
    drawn: Map<StretchRef, StretchPlacement>,
    settings: PlaceSettings,
    clocks: Clocks,
): List<RecordedLine> {
    if (lines.isEmpty()) return emptyList()
    val device = lines.first().device
    val run = lines.first().run
    var seq = lines.maxOf { it.seq }
    val known = filePlacements(lines)
    val out = ArrayList<RecordedLine>()
    val keys = drawn.keys.sortedWith(compareBy<StretchRef> { it.level }.thenBy { it.frame })
    for (key in keys) {
        val placement = drawn.getValue(key)
        seq += 1
        val version = (known[key]?.version ?: 0) + 1
        out += RecordedLine(
            seq = seq,
            type = "placement",
            device = device,
            run = run,
            level = key.level,
            clocks = clocks,
            sourceRun = key.run.takeIf { it != run },
            placement = placement.copy(version = version),
        )
    }
    seq += 1
    out += RecordedLine(
        seq = seq,
        type = "placement_save",
        device = device,
        run = run,
        level = lines.last().level,
        clocks = clocks,
        placeSave = settings,
    )
    return out
}
