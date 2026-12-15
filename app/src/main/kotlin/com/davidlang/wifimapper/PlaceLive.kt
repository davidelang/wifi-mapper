package com.davidlang.wifimapper

import org.json.JSONObject
import kotlin.math.abs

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
    private var seededSettings = PlaceSettings()
    private val lastPosition = HashMap<StretchRef, RecordedLine>()
    private val poses = HashMap<StretchRef, ArrayList<PoseStamp>>()
    private var opening = emptySet<StretchRef>()
    private val levels = LinkedHashSet<String>()
    private var ranges = false
    var snapshotLines: () -> List<RecordedLine> = { emptyList() }
    var fileSolve: ((Set<Int>, Map<StretchRef, StretchPlacement>, Map<StretchRef, StretchPlacement>, Map<String, VenueMap>, PlaceSettings, List<RecordedLine>) -> TouchedPlacements)? = null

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
        com.davidlang.walkformat.Engine.fastClear()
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
            if (line.type == "rtt" && rttFilled(line.rtt?.status) && line.rtt?.distanceM != null) ranges = true
            if (line.type == "scan" && line.bssids.orEmpty().any { rttFilled(it.rtt?.status) && it.rtt?.distanceM != null }) {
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
        val yaw = HashMap<StretchRef, Double>(compass.size)
        for ((key, magnetic) in compass) {
            yaw[key] = magnetic
        }
        return PlacementIndex(HashMap(drawn), yaw, opening)
    }

    fun canFast(batch: List<RecordedLine>, venues: Map<String, VenueMap>): Boolean {
        if (ranges) return false
        if (batch.isEmpty()) return true
        for (line in batch) {
            if (line.type == "scan" && (line.compassHeadingRad != null || line.location?.goodSource != null)) return false
            if (line.type !in FAST_TYPES) return false
            val venue = venues[line.level] ?: VenueMap.empty()
            if (venue.gps.isNotEmpty() || venue.radios.isNotEmpty()) return false
            val gps = line.location?.gps
            if (gps?.source == "differential") return false
            val key = placeKey(line) ?: continue
            if (com.davidlang.walkformat.Engine.fastHas(fastId(key)) == 0) return false
            val placed = drawn[key] ?: return false
            if (placed.compassRejected == true) return false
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
            if (gps != null && fixMeters(line, seededSettings) != null) {
                val time = gps.timeMs ?: return false
                if (com.davidlang.walkformat.Engine.fastTime(fastId(key), time) == 1) return false
            }
        }
        return true
    }

    /** Fold [batch] through the native fast fit. Does not scan older lines. */
    fun fast(batch: List<RecordedLine>, settings: PlaceSettings): TouchedPlacements {
        val touched = LinkedHashSet<StretchRef>()
        val grouped = LinkedHashMap<StretchRef, LinkedHashMap<Long, MutableList<RecordedLine>>>()
        for (line in batch) {
            val key = placeKey(line) ?: continue
            touched.add(key)
            if (drawn[key]?.compassRejected == true) return failFast(batch, settings)
            if (com.davidlang.walkformat.Engine.fastHas(fastId(key)) == 0) return failFast(batch, settings)
            val gps = line.location?.gps ?: continue
            if (fixMeters(line, settings) == null) continue
            val time = gps.timeMs ?: return failFast(batch, settings)
            grouped.getOrPut(key) { LinkedHashMap() }.getOrPut(time) { ArrayList() }.add(line)
        }
        if (touched.isEmpty()) return TouchedPlacements(HashMap(closed), HashMap(drawn))
        val closedOut = HashMap(closed)
        val drawnOut = HashMap(drawn)
        val pack = fastPack(settings)
        for ((key, byTime) in grouped) {
            val id = fastId(key)
            val prev = drawn[key] ?: return failFast(batch, settings)
            var placement = prev
            for ((time, group) in byTime) {
                if (com.davidlang.walkformat.Engine.fastTime(id, time) == 1) return failFast(batch, settings)
                val point = oneFix(key, time, group, settings) ?: continue
                val out = DoubleArray(10)
                val rc = com.davidlang.walkformat.Engine.fastAdd(
                    id,
                    doubleArrayOf(point.lx, point.ly, point.wx, point.wy, point.acc, point.seq.toDouble(), point.timeMs.toDouble()),
                    pack,
                    fitYaw(key),
                    if (key.frame == "gps") 1 else 0,
                    if (key.frame.startsWith("ar:")) 1 else 0,
                    out,
                )
                if (rc != com.davidlang.walkformat.Engine.OK || out[0] == 0.0) return failFast(batch, settings)
                val grade = when (out[1].toInt()) {
                    3 -> GRADE_SOLID
                    2 -> GRADE_STRONG
                    else -> GRADE_WEAK
                }
                if (grade != GRADE_STRONG && grade != GRADE_SOLID) return failFast(batch, settings)
                placement = prev.copy(
                    version = 0,
                    grade = grade,
                    tx = out[2],
                    ty = out[3],
                    scale = out[4],
                    seqs = listOf(out[7].toInt(), out[8].toInt()).distinct().sorted(),
                    residualM = if (out[6] >= 2.0) out[5] else prev.residualM,
                    movingCount = if (out[9].toInt() == 0) null else out[9].toInt(),
                    yawRad = null,
                    rejected = emptyList(),
                    bridge = null,
                    into = INTO_WALK,
                    headingDriftRadPerM = null,
                )
            }
            closedOut[key] = placement
            drawnOut[key] = placement
        }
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
            solver(seqs, HashMap(closed), HashMap(drawn), venues, settings, batch)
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
        com.davidlang.walkformat.Engine.fastClear()
        val venues = HashMap(fastVenues)
        for (level in levels) if (level !in venues) venues[level] = VenueMap.empty()
        if (fileSolve != null) return full(emptyList(), batch, venues, settings)
        return full(snapshotLines(), batch, venues, settings)
    }

    private fun reseed(snapshot: List<RecordedLine>, venues: Map<String, VenueMap>, settings: PlaceSettings) {
        com.davidlang.walkformat.Engine.fastClear()
        seededSettings = settings
        for ((key, placement) in drawn) {
            if (placement.grade != GRADE_STRONG && placement.grade != GRADE_SOLID) continue
            if (placement.headingDriftRadPerM != null || placement.bridge == true) continue
            if (placement.rejected.isNotEmpty() || placement.compassRejected == true) continue
            if ((placement.into ?: INTO_WALK) != INTO_WALK) continue
            val venue = venues[key.level] ?: VenueMap.empty()
            if (venue.gps.isNotEmpty() || venue.radios.isNotEmpty()) continue
            if (key.frame.startsWith("ar:") && compass[key] == null) continue
            seed(key, snapshot, settings)
        }
    }

    private fun fastId(key: StretchRef): String = key.run + "\u001f" + key.level + "\u001f" + key.frame

    private fun fastPack(settings: PlaceSettings): DoubleArray = doubleArrayOf(
        settings.gpsPairFactor,
        settings.outlierSigma,
        settings.gpsResidualRms,
        settings.arcoreScaleMin,
        settings.arcoreScaleMax,
        settings.directionDisagreeDeg,
    )

    private fun seed(key: StretchRef, snapshot: List<RecordedLine>, settings: PlaceSettings) {
        val positions = ArrayList<RecordedLine>()
        for (line in snapshot) {
            if (line.type == "position" && memberStretch(line) == key) positions.add(line)
        }
        for (i in 0 until positions.size - 1) {
            if (stillPair(positions[i], positions[i + 1])) return
        }
        val grouped = LinkedHashMap<Long, MutableList<RecordedLine>>()
        for (line in snapshot) {
            if (memberStretch(line) != key) continue
            val gps = line.location?.gps ?: continue
            if (gps.source == "differential") return
            val time = gps.timeMs ?: return
            if (fixMeters(line, settings) == null) continue
            grouped.getOrPut(time) { ArrayList() }.add(line)
        }
        val packed = ArrayList<Double>()
        for ((time, group) in grouped) {
            val point = oneFix(key, time, group, settings) ?: continue
            packed.add(point.lx)
            packed.add(point.ly)
            packed.add(point.wx)
            packed.add(point.wy)
            packed.add(point.acc)
            packed.add(point.seq.toDouble())
            packed.add(time.toDouble())
        }
        if (packed.size < 14) return
        com.davidlang.walkformat.Engine.fastSeed(
            fastId(key),
            packed.toDoubleArray(),
            packed.size / 7,
            fastPack(settings),
            fitYaw(key),
            if (key.frame == "gps") 1 else 0,
        )
    }

    private fun fitYaw(key: StretchRef): Double {
        if (key.frame == "steps" || key.frame == "gps") return 0.0
        return compass[key] ?: 0.0
    }

    /** The compass offset for this generation. The stored heading is already the magnetic minus yaw difference. */
    fun noteHeading(run: String, level: String, generation: Int, heading: Double) {
        if (!heading.isFinite()) return
        compass[StretchRef(run, level, "ar:$generation")] = heading
    }

    /** The stored north-alignment offset. */
    private fun noteCompass(line: RecordedLine) {
        val anchor = line.northAlignment ?: return
        val heading = anchor.heading ?: return
        compass[StretchRef(sourceRunOf(line), line.level, "ar:" + anchor.generation)] = heading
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

private val NON_MEMBER = setOf("rtt", "uwb", "uwb_range", "uwb_module", "ble", "scan", "placement", "placement_save", "placement_error", "heading")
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

internal fun PlaceSettings.writeOnto(o: JSONObject) {
    o.put("gps_anchor_m", gpsAnchorM)
    o.put("step_drift_m", stepDriftM)
    o.put("move_notice_m", moveNoticeM)
    o.put("arcore_scale_min", arcoreScaleMin)
    o.put("arcore_scale_max", arcoreScaleMax)
    o.put("gps_pair_factor", gpsPairFactor)
    o.put("direction_disagree_deg", directionDisagreeDeg)
    o.put("outlier_sigma", outlierSigma)
    o.put("unknown_z_m", unknownZM)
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
    o.put("uwb_module_offset_m", uwbModuleOffsetM)
    o.put("uwb_module_offset_sigma_m", uwbModuleOffsetSigmaM)
    o.put("uwb_phone_offset_m", uwbPhoneOffsetM)
    o.put("uwb_phone_offset_sigma_m", uwbPhoneOffsetSigmaM)
    o.put("rtt_offset_m", rttOffsetM)
    o.put("rtt_offset_sigma_m", rttOffsetSigmaM)
    o.put("phone_height_m", phoneHeightM)
    o.put("phone_height_sigma_m", phoneHeightSigmaM)
    o.put("tri_degen_err_m", triDegenErrM)
    o.put("uwb_angle_sigma_deg", uwbAngleSigmaDeg)
    o.put("rtt_noise_floor_m", rttNoiseFloorM)
    o.put("uwb_phone_noise_floor_m", uwbPhoneNoiseFloorM)
    o.put("uwb_module_noise_floor_m", uwbModuleNoiseFloorM)
    o.put("tri_drift_slope_sigma", triDriftSlopeSigma)
    o.put("tri_3d_min_ranges", tri3dMinRanges)
    o.put("tri_3d_min_z_spread_m", tri3dMinZSpreadM)
    o.put("tri_mirror_motion_max_m", triMirrorMotionMaxM)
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
        unknownZM = d("unknown_z_m", WalkConstants.UNKNOWN_Z_M),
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
        uwbModuleOffsetM = d("uwb_module_offset_m", WalkConstants.UWB_MODULE_OFFSET_M),
        uwbModuleOffsetSigmaM = d("uwb_module_offset_sigma_m", WalkConstants.UWB_MODULE_OFFSET_SIGMA_M),
        uwbPhoneOffsetM = d("uwb_phone_offset_m", WalkConstants.UWB_PHONE_OFFSET_M),
        uwbPhoneOffsetSigmaM = d("uwb_phone_offset_sigma_m", WalkConstants.UWB_PHONE_OFFSET_SIGMA_M),
        rttOffsetM = d("rtt_offset_m", WalkConstants.RTT_OFFSET_M),
        rttOffsetSigmaM = d("rtt_offset_sigma_m", WalkConstants.RTT_OFFSET_SIGMA_M),
        phoneHeightM = d("phone_height_m", WalkConstants.PHONE_HEIGHT_M),
        phoneHeightSigmaM = d("phone_height_sigma_m", WalkConstants.PHONE_HEIGHT_SIGMA_M),
        triDegenErrM = d("tri_degen_err_m", WalkConstants.TRI_DEGEN_ERR_M),
        uwbAngleSigmaDeg = d("uwb_angle_sigma_deg", WalkConstants.UWB_ANGLE_SIGMA_DEG),
        rttNoiseFloorM = d("rtt_noise_floor_m", WalkConstants.RTT_NOISE_FLOOR_M),
        uwbPhoneNoiseFloorM = d("uwb_phone_noise_floor_m", WalkConstants.UWB_PHONE_NOISE_FLOOR_M),
        uwbModuleNoiseFloorM = d("uwb_module_noise_floor_m", WalkConstants.UWB_MODULE_NOISE_FLOOR_M),
        triDriftSlopeSigma = d("tri_drift_slope_sigma", WalkConstants.TRI_DRIFT_SLOPE_SIGMA),
        tri3dMinRanges = i("tri_3d_min_ranges", WalkConstants.TRI_3D_MIN_RANGES),
        tri3dMinZSpreadM = d("tri_3d_min_z_spread_m", WalkConstants.TRI_3D_MIN_Z_SPREAD_M),
        triMirrorMotionMaxM = d("tri_mirror_motion_max_m", WalkConstants.TRI_MIRROR_MOTION_MAX_M),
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
