package com.davidlang.wifimapper

import com.davidlang.walkformat.Bags
import kotlin.math.PI

internal const val TRI_KIND_RTT = 1
internal const val TRI_KIND_UWB_PHONE = 2
internal const val TRI_KIND_UWB_MODULE = 3

internal const val TRI_STATUS_OK = 0
internal const val TRI_STATUS_MOVING = 1
internal const val TRI_STATUS_FAILED = 2
internal const val TRI_STATUS_INSUFFICIENT = 3
internal const val TRI_STATUS_MIRROR = 4

internal const val TRI_ATT_NONE = 0
internal const val TRI_ATT_ORIENT_Q = 1
internal const val TRI_ATT_HEADING = 2

internal data class TriStatusSnapshot(
    val state: SourceState = SourceState.OFF,
    val errHorizontalM: Double = Double.NaN,
    val calculating: Boolean = false,
)

internal fun packTriSettings(s: PlaceSettings): DoubleArray = doubleArrayOf(
    s.outlierSigma,
    s.unknownZM,
    s.rttMaxStddevM,
    s.rttMinSuccesses.toDouble(),
    s.rttMaxM,
    s.uwbMaxErrorM,
    s.uwbMinCount.toDouble(),
    s.uwbOffAxisDeg,
    s.uwbAngleWeight,
    s.uwbModuleOffsetM,
    s.uwbModuleOffsetSigmaM,
    s.uwbPhoneOffsetM,
    s.uwbPhoneOffsetSigmaM,
    s.rttOffsetM,
    s.rttOffsetSigmaM,
    s.phoneHeightM,
    s.phoneHeightSigmaM,
    s.triDegenErrM,
    s.uwbAngleSigmaDeg,
    s.rttNoiseFloorM,
    s.uwbPhoneNoiseFloorM,
    s.uwbModuleNoiseFloorM,
    s.triDriftSlopeSigma,
    s.tri3dMinRanges.toDouble(),
    s.tri3dMinZSpreadM,
    s.triMirrorMotionMaxM,
    s.fieldUtMin,
    s.fieldUtMax,
)

internal fun packTriContext(north: VenueNorthResolution, hasDeclination: Boolean): DoubleArray {
    val hasNorth = north.angleDeg != null && north.angleDeg.isFinite() &&
        north.winner != VenueNorthWinner.NONE
    return doubleArrayOf(
        if (hasNorth) 1.0 else 0.0,
        if (hasNorth) north.angleDeg!! else 0.0,
        if (hasNorth) (north.sigmaDeg ?: DEFAULT_TRUE_NORTH_SIGMA_DEG) else 0.0,
        if (hasDeclination) 1.0 else 0.0,
    )
}

internal fun packTriGpsTie(fix: Fix?, north: VenueNorthResolution): DoubleArray? {
    if (fix == null || !fix.lat.isFinite() || !fix.lon.isFinite()) return null
    val fixAcc = fix.accuracyM?.takeIf { it.isFinite() && it > 0.0 } ?: return null
    val sim = north.similarity ?: return null
    val oLat = north.originLat ?: return null
    val oLon = north.originLon ?: return null
    val cx = north.tieCenterX?.takeIf { it.isFinite() } ?: return null
    val cy = north.tieCenterY?.takeIf { it.isFinite() } ?: return null
    val rowSigma = north.tieRowSigmaM?.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
    val resM = north.tieResidualM?.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
    val northSigmaDeg = north.sigmaDeg?.takeIf { it.isFinite() && it >= 0.0 } ?: DEFAULT_TRUE_NORTH_SIGMA_DEG
    val (east, northM) = localMeters(fix.lat, fix.lon, oLat, oLon)
    val (vx, vy) = sim.apply(east, northM)
    if (!vx.isFinite() || !vy.isFinite()) return null
    val scale = if (sim.scale.isFinite() && sim.scale > 0.0) sim.scale else 1.0
    val fixSigmaVenue = fixAcc * scale
    return doubleArrayOf(
        1.0,
        vx,
        vy,
        fixSigmaVenue,
        cx,
        cy,
        rowSigma,
        resM,
        northSigmaDeg,
    )
}

internal fun packTriMotion(
    ar: ArFix?,
    arCumErr: Double?,
    segDirRad: Double?,
    segDirErrRad: Double?,
    segDirIsTrue: Boolean,
    steps: StepSample?,
    stepsOriginX: Double?,
    stepsOriginY: Double?,
    stepsDistSinceOpen: Double,
    stepsErr: Double?,
    stepsIsTrue: Boolean,
): DoubleArray {
    val hasAr = ar != null && ar.tracking == "TRACKING" &&
        ar.pose.tx.isFinite() && ar.pose.ty.isFinite() && ar.pose.tz.isFinite()
    val hasDir = segDirRad != null && segDirRad.isFinite()
    val hasSteps = steps != null && steps.x.isFinite() && steps.y.isFinite()
    val dx = if (hasSteps && stepsOriginX != null && stepsOriginX.isFinite()) steps!!.x - stepsOriginX else 0.0
    val dy = if (hasSteps && stepsOriginY != null && stepsOriginY.isFinite()) steps!!.y - stepsOriginY else 0.0
    return doubleArrayOf(
        if (hasAr) 1.0 else 0.0,
        if (hasAr) ar!!.pose.tx else 0.0,
        if (hasAr) ar!!.pose.ty else 0.0,
        if (hasAr) ar!!.pose.tz else 0.0,
        if (hasAr && arCumErr != null && arCumErr.isFinite() && arCumErr >= 0.0) arCumErr else 0.0,
        if (hasDir) 1.0 else 0.0,
        if (hasDir) segDirRad!! else 0.0,
        if (hasDir && segDirErrRad != null && segDirErrRad.isFinite() && segDirErrRad >= 0.0) segDirErrRad else 0.0,
        if (hasDir && segDirIsTrue) 1.0 else 0.0,
        if (hasSteps) 1.0 else 0.0,
        if (hasSteps) steps!!.x else 0.0,
        if (hasSteps) steps!!.y else 0.0,
        dx,
        dy,
        if (hasSteps && stepsErr != null && stepsErr.isFinite() && stepsErr >= 0.0) stepsErr else 0.0,
        if (hasSteps && stepsDistSinceOpen.isFinite() && stepsDistSinceOpen >= 0.0) stepsDistSinceOpen else 0.0,
        if (hasSteps && stepsIsTrue) 1.0 else 0.0,
    )
}

internal fun packTriSampleArrays(
    tS: Double,
    moving: Boolean,
    point: KnownPoint?,
    distanceM: Double?,
    stddevM: Double?,
    rttStatus: Int = 0,
    rttAttempts: Int = 0,
    rttSuccesses: Int = 0,
    ebyteQual: Int = 0,
    ebyteStale: Boolean = false,
    ebyteBuffered: Boolean = false,
    azimuthDeg: Double? = null,
    azimuthErrDeg: Double? = null,
    elevationDeg: Double? = null,
    elevationErrDeg: Double? = null,
    qx: Double? = null,
    qy: Double? = null,
    qz: Double? = null,
    qw: Double? = null,
    orientIsTrue: Boolean = false,
    headingRad: Double? = null,
    headingIsTrue: Boolean = false,
    headingErrRad: Double? = null,
    fieldUt: Double? = null,
    attSource: Int = TRI_ATT_NONE,
): Pair<IntArray, DoubleArray> {
    val hasAnchor = point != null && point.x.isFinite() && point.y.isFinite()
    val hasAz = hasAnchor && point!!.z != null && point.z.isFinite()
    val hasSigmaV = hasAnchor && point!!.sigmaV != null && point.sigmaV.isFinite() && point.sigmaV >= 0.0
    val ints = intArrayOf(
        if (moving) 1 else 0,
        if (hasAnchor) 1 else 0,
        if (hasAz) 1 else 0,
        if (hasSigmaV) 1 else 0,
        if (point?.otherFloor == true) 1 else 0,
        rttStatus,
        rttAttempts,
        rttSuccesses,
        ebyteQual,
        if (ebyteStale) 1 else 0,
        if (ebyteBuffered) 1 else 0,
        if (orientIsTrue) 1 else 0,
        if (headingIsTrue) 1 else 0,
        attSource,
    )
    val doubles = doubleArrayOf(
        tS,
        if (hasAnchor) point!!.x else Double.NaN,
        if (hasAnchor) point!!.y else Double.NaN,
        if (hasAz) point!!.z!! else Double.NaN,
        if (hasAnchor) point!!.sigmaH else Double.NaN,
        if (hasSigmaV) point!!.sigmaV!! else Double.NaN,
        distanceM?.takeIf { it.isFinite() } ?: -1.0,
        stddevM?.takeIf { it.isFinite() && it >= 0.0 } ?: Double.NaN,
        azimuthDeg?.takeIf { it.isFinite() } ?: Double.NaN,
        azimuthErrDeg?.takeIf { it.isFinite() && it >= 0.0 } ?: Double.NaN,
        elevationDeg?.takeIf { it.isFinite() } ?: Double.NaN,
        elevationErrDeg?.takeIf { it.isFinite() && it >= 0.0 } ?: Double.NaN,
        qx?.takeIf { it.isFinite() } ?: Double.NaN,
        qy?.takeIf { it.isFinite() } ?: Double.NaN,
        qz?.takeIf { it.isFinite() } ?: Double.NaN,
        qw?.takeIf { it.isFinite() } ?: Double.NaN,
        headingRad?.takeIf { it.isFinite() } ?: Double.NaN,
        headingErrRad?.takeIf { it.isFinite() && it >= 0.0 } ?: Double.NaN,
        fieldUt?.takeIf { it.isFinite() } ?: Double.NaN,
    )
    return ints to doubles
}

internal fun rttStatusCode(fix: RttFix): Int {
    val validDist = fix.distanceM != null && fix.distanceM.isFinite() && fix.distanceM >= 0.0
    return when {
        (fix.status == "success" || fix.status == "1" || fix.status == "distance") && validDist -> 1
        fix.status == "0" || fix.status.isEmpty() -> 0
        else -> 2
    }
}

internal fun ebyteQualCode(qual: String?): Int = when (qual) {
    "ok" -> 1
    "zero" -> 2
    "rejected" -> 3
    else -> 4
}

internal data class NativeTriOutcome(
    val solved: Boolean,
    val dim: Int,
    val statusCode: Int,
    val busy: Boolean,
    val calculated: CalculatedPosition?,
    val covXx: Double?,
    val covXy: Double?,
    val covXz: Double?,
    val covYy: Double?,
    val covYz: Double?,
    val covZz: Double?,
    val mirrorPresent: Boolean,
    val mirrorAX: Double?,
    val mirrorAY: Double?,
    val mirrorBX: Double?,
    val mirrorBY: Double?,
    val drops: List<Map<String, Any?>>,
    val resolutions: List<Map<String, Any?>>,
    val gpsOutcome: Int = 0,
    val gpsFused: Boolean = false,
    val gpsMahalanobis: Double? = null,
    val gpsOutlierSigma: Double? = null,
)

@Suppress("UNCHECKED_CAST")
internal fun unpackTriOutcome(bytes: ByteArray?): NativeTriOutcome? {
    if (bytes == null || bytes.isEmpty()) return null
    val map = Bags.unpackRoot(bytes) as? Map<String, Any?> ?: return null
    fun d(key: String): Double? = (map[key] as? Number)?.toDouble()?.takeIf { it.isFinite() }
    fun i(key: String): Int = (map[key] as? Number)?.toInt() ?: 0
    fun b(key: String): Boolean = map[key] == true

    val solved = b("solved")
    val calc = if (solved) {
        val x = d("x")
        val y = d("y")
        val ee = d("err_east")
        val en = d("err_north")
        val eh = d("err_horizontal")
        if (x != null && y != null && ee != null && en != null && eh != null) {
            CalculatedPosition(x, y, d("z"), ee, en, d("err_up"), eh)
        } else {
            null
        }
    } else {
        null
    }
    val drops = (map["drops"] as? List<*>)?.mapNotNull { it as? Map<String, Any?> } ?: emptyList()
    val resolutions = (map["resolutions"] as? List<*>)?.mapNotNull { it as? Map<String, Any?> } ?: emptyList()
    return NativeTriOutcome(
        solved = solved && calc != null,
        dim = i("dim"),
        statusCode = i("status_code"),
        busy = b("busy"),
        calculated = calc,
        covXx = d("cov_xx"),
        covXy = d("cov_xy"),
        covXz = d("cov_xz"),
        covYy = d("cov_yy"),
        covYz = d("cov_yz"),
        covZz = d("cov_zz"),
        mirrorPresent = b("mirror_present"),
        mirrorAX = d("mirror_a_x"),
        mirrorAY = d("mirror_a_y"),
        mirrorBX = d("mirror_b_x"),
        mirrorBY = d("mirror_b_y"),
        drops = drops,
        resolutions = resolutions,
        gpsOutcome = i("gps_outcome"),
        gpsFused = b("gps_fused"),
        gpsMahalanobis = d("gps_mahalanobis"),
        gpsOutlierSigma = d("gps_outlier_sigma"),
    )
}

/**
 * Lossless <= 1 Hz batcher for `.track` `tri_input` and `tri_solution` records.
 * Flushes at most once per second during normal operation, and flushes immediately on scan commit
 * so `.wm` always has a matching `.track` record.
 */
internal class TriTrackBatcher {
    private val rttBatch = ArrayList<Map<String, Any?>>()
    private val uwbBatch = ArrayList<Map<String, Any?>>()
    private val moduleBatch = ArrayList<Map<String, Any?>>()
    private val solBatch = ArrayList<Map<String, Any?>>()
    private var lastFlushMonoUs: Long = -1L

    fun clear() {
        rttBatch.clear()
        uwbBatch.clear()
        moduleBatch.clear()
        solBatch.clear()
        lastFlushMonoUs = -1L
    }

    fun addRtt(session: WalkSession?, clocks: Clocks, bssid: String, fix: RttFix) {
        val code = rttStatusCode(fix)
        val item = LinkedHashMap<String, Any?>()
        item["bssid"] = bssid
        item["t"] = session?.relDtMs(clocks.monoUs) ?: 0
        item["status"] = code
        if (code == 1 && fix.distanceM != null) {
            item["distance_m"] = fix.distanceM
            fix.distanceStddevM?.let { item["distance_stddev_m"] = it }
        } else if (code == 2) {
            item["distance_m"] = -1.0
        }
        fix.attempts?.let { item["attempts"] = it }
        fix.successes?.let { item["successes"] = it }
        rttBatch += item
    }

    fun addUwb(session: WalkSession?, clocks: Clocks, sighting: UwbSighting, fieldUt: Double?) {
        val item = LinkedHashMap<String, Any?>()
        item["address"] = sighting.address
        item["t"] = session?.relDtMs(clocks.monoUs) ?: 0
        sighting.distanceM?.takeIf { it.isFinite() }?.let { item["distance_m"] = it }
        sighting.orientQx?.takeIf { it.isFinite() }?.let { item["qx"] = it }
        sighting.orientQy?.takeIf { it.isFinite() }?.let { item["qy"] = it }
        sighting.orientQz?.takeIf { it.isFinite() }?.let { item["qz"] = it }
        sighting.orientQw?.takeIf { it.isFinite() }?.let { item["qw"] = it }
        sighting.azimuthDeg?.takeIf { it.isFinite() }?.let { item["azimuth"] = it }
        sighting.elevationDeg?.takeIf { it.isFinite() }?.let { item["elevation"] = it }
        sighting.heading?.takeIf { it.isFinite() }?.let { item["heading"] = Math.toDegrees(it) }
        fieldUt?.takeIf { it.isFinite() }?.let { item["field_ut"] = it }
        uwbBatch += item
    }

    fun addModule(session: WalkSession?, clocks: Clocks, range: ModuleRange) {
        val item = LinkedHashMap<String, Any?>()
        val addr = range.address?.removePrefix("ebyte:")
        if (!addr.isNullOrEmpty()) item["address"] = addr
        item["t"] = session?.relDtMs(clocks.monoUs) ?: 0
        range.distanceM?.takeIf { it.isFinite() }?.let { item["distance_m"] = it }
        range.db?.let { item["db"] = it }
        item["qual"] = ebyteQualCode(range.qual)
        item["stale"] = range.stale == true
        item["buffered"] = range.buffered == true
        item["raw"] = range.raw
        moduleBatch += item
    }

    fun addSolution(
        session: WalkSession?,
        clocks: Clocks,
        scanSeq: Int,
        outcome: NativeTriOutcome,
        north: VenueNorthResolution,
        resolvedSeq: Int? = null,
        resolvedWinner: Int = 0,
        resolvedNote: String? = null,
    ) {
        val item = LinkedHashMap<String, Any?>()
        item["t"] = session?.relDtMs(clocks.monoUs) ?: 0
        item["scan_seq"] = scanSeq
        item["solved"] = outcome.solved
        item["dim"] = outcome.dim
        outcome.calculated?.let { c ->
            item["x"] = c.x
            item["y"] = c.y
            c.z?.let { item["z"] = it }
            item["err_east"] = c.errEast
            item["err_north"] = c.errNorth
            c.errUp?.let { item["err_up"] = it }
            item["err_horizontal"] = c.errHorizontal
        }
        outcome.covXx?.let { item["cov_xx"] = it }
        outcome.covXy?.let { item["cov_xy"] = it }
        outcome.covXz?.let { item["cov_xz"] = it }
        outcome.covYy?.let { item["cov_yy"] = it }
        outcome.covYz?.let { item["cov_yz"] = it }
        outcome.covZz?.let { item["cov_zz"] = it }
        if (outcome.drops.isNotEmpty()) item["drops"] = outcome.drops
        item["mirror_present"] = outcome.mirrorPresent
        outcome.mirrorAX?.let { item["mirror_a_x"] = it }
        outcome.mirrorAY?.let { item["mirror_a_y"] = it }
        outcome.mirrorBX?.let { item["mirror_b_x"] = it }
        outcome.mirrorBY?.let { item["mirror_b_y"] = it }
        item["mirror_winner"] = resolvedWinner
        if (resolvedSeq != null) item["mirror_resolved_seq"] = resolvedSeq
        if (!resolvedNote.isNullOrEmpty()) item["mirror_note"] = resolvedNote
        putNorthFields(item, north)
        item["gps_outcome"] = outcome.gpsOutcome
        outcome.gpsMahalanobis?.takeIf { it.isFinite() }?.let { item["gps_mahalanobis"] = it }
        outcome.gpsOutlierSigma?.takeIf { it.isFinite() }?.let { item["gps_outlier_sigma"] = it }
        item["gps_fused"] = outcome.gpsFused
        solBatch += item
    }

    fun addMirrorResolutionNote(
        session: WalkSession?,
        clocks: Clocks,
        res: Map<String, Any?>,
        north: VenueNorthResolution,
    ) {
        val item = LinkedHashMap<String, Any?>()
        val rSeq = (res["scan_seq"] as? Number)?.toInt() ?: return
        item["t"] = session?.relDtMs(clocks.monoUs) ?: 0
        item["scan_seq"] = rSeq
        item["solved"] = true
        item["dim"] = 2
        (res["x"] as? Number)?.toDouble()?.let { item["x"] = it }
        (res["y"] as? Number)?.toDouble()?.let { item["y"] = it }
        (res["cov_xx"] as? Number)?.toDouble()?.let { item["cov_xx"] = it }
        (res["cov_xy"] as? Number)?.toDouble()?.let { item["cov_xy"] = it }
        (res["cov_yy"] as? Number)?.toDouble()?.let { item["cov_yy"] = it }
        (res["err_east"] as? Number)?.toDouble()?.let { item["err_east"] = it }
        (res["err_north"] as? Number)?.toDouble()?.let { item["err_north"] = it }
        (res["err_horizontal"] as? Number)?.toDouble()?.let { item["err_horizontal"] = it }
        item["mirror_present"] = false
        item["mirror_winner"] = (res["winner"] as? Number)?.toInt() ?: 0
        item["mirror_resolved_seq"] = rSeq
        (res["note"] as? String)?.let { item["mirror_note"] = it }
        putNorthFields(item, north)
        item["gps_outcome"] = outcome.gpsOutcome
        outcome.gpsMahalanobis?.takeIf { it.isFinite() }?.let { item["gps_mahalanobis"] = it }
        outcome.gpsOutlierSigma?.takeIf { it.isFinite() }?.let { item["gps_outlier_sigma"] = it }
        item["gps_fused"] = outcome.gpsFused
        solBatch += item
    }

    fun duePeriodic(monoUs: Long): Boolean {
        if (rttBatch.isEmpty() && uwbBatch.isEmpty() && moduleBatch.isEmpty() && solBatch.isEmpty()) return false
        return lastFlushMonoUs < 0L || (monoUs - lastFlushMonoUs) >= 1_000_000L
    }

    fun flush(
        session: WalkSession?,
        clocks: Clocks,
        nextSeq: () -> Int,
        segmentId: Int?,
        scanSeq: Int,
        force: Boolean,
    ) {
        if (session == null) return
        if (!force && !duePeriodic(clocks.monoUs)) return
        val hasInputs = rttBatch.isNotEmpty() || uwbBatch.isNotEmpty() || moduleBatch.isNotEmpty()
        val hasSols = solBatch.isNotEmpty()
        if (!hasInputs && !hasSols) return
        lastFlushMonoUs = clocks.monoUs

        if (hasInputs) {
            val rec = LinkedHashMap<String, Any?>()
            rec["seq"] = nextSeq()
            rec["mono_us"] = clocks.monoUs
            rec["utc_ms"] = clocks.utcMs
            if (segmentId != null) rec["segment_id"] = segmentId
            rec["scan_seq"] = scanSeq
            if (rttBatch.isNotEmpty()) rec["rtt"] = ArrayList(rttBatch)
            if (uwbBatch.isNotEmpty()) rec["uwb"] = ArrayList(uwbBatch)
            if (moduleBatch.isNotEmpty()) rec["modules"] = ArrayList(moduleBatch)
            session.appendTrackRaw("tri_input", rec)
            rttBatch.clear()
            uwbBatch.clear()
            moduleBatch.clear()
        }

        if (hasSols) {
            val rec = LinkedHashMap<String, Any?>()
            rec["seq"] = nextSeq()
            rec["mono_us"] = clocks.monoUs
            rec["utc_ms"] = clocks.utcMs
            if (segmentId != null) rec["segment_id"] = segmentId
            rec["solutions"] = ArrayList(solBatch)
            session.appendTrackRaw("tri_solution", rec)
            solBatch.clear()
        }
    }

    private fun putNorthFields(item: MutableMap<String, Any?>, north: VenueNorthResolution) {
        north.explicitDeg?.takeIf { it.isFinite() }?.let { item["north_explicit_deg"] = it }
        north.explicitSigmaDeg?.takeIf { it.isFinite() }?.let { item["north_explicit_sigma_deg"] = it }
        north.gpsDeg?.takeIf { it.isFinite() }?.let { item["north_gps_deg"] = it }
        north.gpsSigmaDeg?.takeIf { it.isFinite() }?.let { item["north_gps_sigma_deg"] = it }
        item["north_winner"] = when (north.winner) {
            VenueNorthWinner.EXPLICIT -> 1
            VenueNorthWinner.GPS -> 2
            else -> 0
        }
    }
}

internal fun statusFromTriCode(statusCode: Int, liveMoving: Boolean): SourceState = when (statusCode) {
    TRI_STATUS_OK -> SourceState.OK
    TRI_STATUS_MOVING -> SourceState.DEGRADED
    TRI_STATUS_FAILED -> if (liveMoving) SourceState.DEGRADED else SourceState.BAD
    TRI_STATUS_INSUFFICIENT, TRI_STATUS_MIRROR -> if (liveMoving) SourceState.DEGRADED else SourceState.OFF
    else -> SourceState.OFF
}

internal fun wrapRadPi(rad: Double): Double {
    var a = (rad + PI) % (2.0 * PI)
    if (a < 0.0) a += 2.0 * PI
    return a - PI
}
