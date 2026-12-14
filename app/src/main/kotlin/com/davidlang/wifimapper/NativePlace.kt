package com.davidlang.wifimapper

import com.davidlang.walkformat.Bags
import com.davidlang.walkformat.Engine

internal fun nativeSolvePlacements(
    lines: List<RecordedLine>,
    venues: Map<String, VenueMap>,
    settings: PlaceSettings,
    rawFixes: List<RecordedLine>?,
): List<SolvedStretch> {
    val root = solveBag(lines, venues, settings, rawFixes, "full", emptySet(), emptyMap(), emptyMap())
    val out = Engine.solve(Bags.packMap(root)) ?: return emptyList()
    return solvedOf(Bags.unpackRoot(out))
}

internal fun nativeSolveTouched(
    lines: List<RecordedLine>,
    venues: Map<String, VenueMap>,
    settings: PlaceSettings,
    freshSeqs: Set<Int>,
    closedKnown: Map<StretchRef, StretchPlacement>,
    drawnKnown: Map<StretchRef, StretchPlacement>,
    rawFixes: List<RecordedLine>?,
): TouchedPlacements {
    val root = solveBag(lines, venues, settings, rawFixes, "touched", freshSeqs, closedKnown, drawnKnown)
    val out = Engine.solve(Bags.packMap(root)) ?: return TouchedPlacements(closedKnown, drawnKnown)
    return touchedOf(Bags.unpackRoot(out), closedKnown, drawnKnown)
}

internal fun nativeSolveFileFull(
    wmPath: String,
    trackPath: String?,
    venues: Map<String, VenueMap>,
    settings: PlaceSettings,
): List<SolvedStretch> {
    val root = solveBag(emptyList(), venues, settings, null, "full", emptySet(), emptyMap(), emptyMap())
    val out = Engine.solveFile(wmPath, trackPath, Bags.packMap(root)) ?: return emptyList()
    return solvedOf(Bags.unpackRoot(out))
}

internal fun nativeSolveLive(
    wmPath: String,
    venues: Map<String, VenueMap>,
    settings: PlaceSettings,
    freshSeqs: Set<Int>,
    closedKnown: Map<StretchRef, StretchPlacement>,
    drawnKnown: Map<StretchRef, StretchPlacement>,
    batch: List<RecordedLine>,
    openFd: (() -> Int)? = null,
): TouchedPlacements {
    val root = solveBag(batch, venues, settings, null, "touched", freshSeqs, closedKnown, drawnKnown)
    val packed = Bags.packMap(root)
    val file = java.io.File(wmPath)
    val readable = file.isFile && file.canRead()
    var out = Engine.solveLive(wmPath, packed)
    if (out == null && openFd != null) {
        val fd = try {
            openFd()
        } catch (_: Exception) {
            -1
        }
        if (fd >= 0) {
            try {
                out = Engine.solveLiveFd(fd, wmPath, packed)
            } finally {
                Engine.closeFd(fd)
            }
        }
    }
    if (out == null) {
        if (readable) return TouchedPlacements(closedKnown, drawnKnown)
        return TouchedPlacements(emptyMap(), emptyMap())
    }
    return touchedOf(Bags.unpackRoot(out), closedKnown, drawnKnown)
}

internal fun nativeSolveFile(
    wmPath: String,
    trackPath: String?,
    venues: Map<String, VenueMap>,
    settings: PlaceSettings,
    freshSeqs: Set<Int>,
    closedKnown: Map<StretchRef, StretchPlacement>,
    drawnKnown: Map<StretchRef, StretchPlacement>,
): TouchedPlacements {
    val root = solveBag(emptyList(), venues, settings, null, "touched", freshSeqs, closedKnown, drawnKnown)
    val out = Engine.solveFile(wmPath, trackPath, Bags.packMap(root)) ?: return TouchedPlacements(closedKnown, drawnKnown)
    return touchedOf(Bags.unpackRoot(out), closedKnown, drawnKnown)
}

private fun solveBag(
    lines: List<RecordedLine>,
    venues: Map<String, VenueMap>,
    settings: PlaceSettings,
    rawFixes: List<RecordedLine>?,
    mode: String,
    freshSeqs: Set<Int>,
    closedKnown: Map<StretchRef, StretchPlacement>,
    drawnKnown: Map<StretchRef, StretchPlacement>,
): LinkedHashMap<String, Any?> {
    val root = LinkedHashMap<String, Any?>()
    root["lines"] = lines.map { it.toWalkMap() }
    root["venues"] = venues.map { (level, venue) -> venueBag(level, venue) }
    root["settings"] = settingsBag(settings)
    root["mode"] = mode
    root["raw_present"] = rawFixes != null
    if (rawFixes != null) root["raw"] = rawFixes.map { it.toWalkMap() }
    root["fresh"] = freshSeqs.toList()
    root["closed"] = placeRows(closedKnown)
    root["drawn"] = placeRows(drawnKnown)
    return root
}

private fun venueBag(level: String, venue: VenueMap): LinkedHashMap<String, Any?> {
    val row = LinkedHashMap<String, Any?>()
    row["level"] = level
    row["radios"] = venue.radios.map { radio ->
        val item = LinkedHashMap<String, Any?>()
        item["bssid"] = radio.bssid
        item["members"] = radio.members
        item["x"] = radio.x
        item["y"] = radio.y
        item["radius_m"] = radio.radiusM
        item["estimate"] = radio.estimate
        item["placed"] = radio.placed
        item
    }
    row["gps"] = venue.gps.map { fix ->
        val item = LinkedHashMap<String, Any?>()
        item["time_ms"] = fix.timeMs
        item["lat"] = fix.lat
        item["lon"] = fix.lon
        item["accuracy_m"] = fix.accuracyM
        item["x"] = fix.x
        item["y"] = fix.y
        item
    }
    val anchorList = if (venue.entries.isNotEmpty()) {
        anchorPoints(venue.entries, level)
    } else {
        venue.anchors.map { it.copy(otherFloor = it.mapId.isNotEmpty() && it.mapId != level) }
    }
    row["anchors"] = anchorList.map { anchor ->
        val item = LinkedHashMap<String, Any?>()
        item["id"] = anchor.id
        item["name"] = anchor.name
        item["nfc"] = anchor.nfc
        item["qr"] = anchor.qr
        item["x"] = anchor.x
        item["y"] = anchor.y
        item["radius_m"] = anchor.radiusM
        item["estimate"] = anchor.estimate
        item["placed"] = anchor.placed
        item["other_floor"] = anchor.otherFloor
        item
    }
    return row
}

private fun settingsBag(settings: PlaceSettings): LinkedHashMap<String, Any?> {
    val row = LinkedHashMap<String, Any?>()
    row["gps_anchor_m"] = settings.gpsAnchorM
    row["step_drift_m"] = settings.stepDriftM
    row["move_notice_m"] = settings.moveNoticeM
    row["arcore_scale_min"] = settings.arcoreScaleMin
    row["arcore_scale_max"] = settings.arcoreScaleMax
    row["gps_pair_factor"] = settings.gpsPairFactor
    row["direction_disagree_deg"] = settings.directionDisagreeDeg
    row["outlier_sigma"] = settings.outlierSigma
    row["unknown_z_m"] = settings.unknownZM
    row["venue_max_m"] = settings.venueMaxM
    row["rtt_max_stddev_m"] = settings.rttMaxStddevM
    row["rtt_min_successes"] = settings.rttMinSuccesses
    row["rtt_max_m"] = settings.rttMaxM
    row["fit_strong_m"] = settings.fitStrongM
    row["fit_weak_m"] = settings.fitWeakM
    row["residual_solid_m"] = settings.residualSolidM
    row["residual_strong_m"] = settings.residualStrongM
    row["residual_weak_m"] = settings.residualWeakM
    row["uwb_max_error_m"] = settings.uwbMaxErrorM
    row["uwb_min_count"] = settings.uwbMinCount
    row["uwb_off_axis_deg"] = settings.uwbOffAxisDeg
    row["uwb_angle_weight"] = settings.uwbAngleWeight
    row["uwb_module_offset_m"] = settings.uwbModuleOffsetM
    row["uwb_module_offset_sigma_m"] = settings.uwbModuleOffsetSigmaM
    row["uwb_phone_offset_m"] = settings.uwbPhoneOffsetM
    row["uwb_phone_offset_sigma_m"] = settings.uwbPhoneOffsetSigmaM
    row["rtt_offset_m"] = settings.rttOffsetM
    row["rtt_offset_sigma_m"] = settings.rttOffsetSigmaM
    row["phone_height_m"] = settings.phoneHeightM
    row["phone_height_sigma_m"] = settings.phoneHeightSigmaM
    row["tri_degen_err_m"] = settings.triDegenErrM
    row["uwb_angle_sigma_deg"] = settings.uwbAngleSigmaDeg
    row["rtt_noise_floor_m"] = settings.rttNoiseFloorM
    row["uwb_phone_noise_floor_m"] = settings.uwbPhoneNoiseFloorM
    row["uwb_module_noise_floor_m"] = settings.uwbModuleNoiseFloorM
    row["tri_drift_slope_sigma"] = settings.triDriftSlopeSigma
    row["tri_3d_min_ranges"] = settings.tri3dMinRanges
    row["tri_3d_min_z_spread_m"] = settings.tri3dMinZSpreadM
    row["tri_mirror_motion_max_m"] = settings.triMirrorMotionMaxM
    row["rssi_min_aps"] = settings.rssiMinAps
    row["rssi_min_dbm"] = settings.rssiMinDbm
    row["rssi_agree_db"] = settings.rssiAgreeDb
    row["field_ut_min"] = settings.fieldUtMin
    row["field_ut_max"] = settings.fieldUtMax
    row["gps_residual_rms"] = settings.gpsResidualRms
    row["stop_corr_estimated"] = settings.stopCorrEstimated
    row["gps_corr_time_s"] = settings.gpsCorrTimeS
    row["stop_corr_min_fixes"] = settings.stopCorrMinFixes
    return row
}

private fun placeRows(places: Map<StretchRef, StretchPlacement>): List<Map<String, Any?>> {
    val rows = ArrayList<Map<String, Any?>>()
    for ((key, placement) in places) {
        val row = LinkedHashMap<String, Any?>()
        row["run"] = key.run
        row["level"] = key.level
        row["placement"] = placementBag(placement)
        rows += row
    }
    return rows
}

private fun placementBag(placement: StretchPlacement): LinkedHashMap<String, Any?> {
    val row = LinkedHashMap<String, Any?>()
    row["version"] = placement.version
    row["frame"] = placement.frame
    row["grade"] = placement.grade
    row["tx"] = placement.tx
    row["ty"] = placement.ty
    row["scale"] = placement.scale
    row["seqs"] = placement.seqs
    if (placement.yawRad != null) row["yaw_rad"] = placement.yawRad
    if (placement.residualM != null) row["residual_m"] = placement.residualM
    if (placement.rejectedScale != null) row["rejected_scale"] = placement.rejectedScale
    if (placement.fieldUt != null) row["field_ut"] = placement.fieldUt
    if (placement.headingSpreadRad != null) row["heading_spread_rad"] = placement.headingSpreadRad
    if (placement.fixCount != null) row["fix_count"] = placement.fixCount
    if (placement.spanMs != null) row["span_ms"] = placement.spanMs
    if (placement.spreadM != null) row["spread_m"] = placement.spreadM
    if (placement.accuracyM != null) row["accuracy_m"] = placement.accuracyM
    if (placement.compassRejected == true) row["compass_rejected"] = true
    if (placement.rejectReason != null) row["reject_reason"] = placement.rejectReason
    if (placement.rejected.isNotEmpty()) {
        row["rejected_seq"] = placement.rejected.map { fix ->
            val item = LinkedHashMap<String, Any?>()
            item["seq"] = fix.seq
            item["residual_m"] = fix.residualM
            if (fix.reason != null) item["reason"] = fix.reason
            item
        }
    }
    if (placement.nodes.isNotEmpty()) {
        row["nodes"] = placement.nodes.map { node ->
            val item = LinkedHashMap<String, Any?>()
            item["x"] = node.x
            item["y"] = node.y
            item["offset_m"] = node.offsetM
            if (node.bssid != null) item["bssid"] = node.bssid
            if (node.address != null) item["address"] = node.address
            item
        }
    }
    if (placement.rssiOffsetDb != null) row["rssi_offset_db"] = placement.rssiOffsetDb
    if (placement.nearLabel != null) row["near_label"] = placement.nearLabel
    if (placement.bridge == true) row["bridge"] = true
    if (placement.into != null) row["into"] = placement.into
    if (placement.geometry != null) row["geometry"] = placement.geometry
    if (placement.headingDriftRadPerM != null) row["heading_drift_rad_per_m"] = placement.headingDriftRadPerM
    if (placement.movingCount != null) row["moving_count"] = placement.movingCount
    if (placement.verticalAccuracyM != null) row["vertical_accuracy_m"] = placement.verticalAccuracyM
    if (placement.stopNEff != null) row["stop_n_eff"] = placement.stopNEff
    if (placement.stopRho != null) row["stop_rho"] = placement.stopRho
    if (placement.stopSource != null) row["stop_source"] = placement.stopSource
    return row
}

private fun solvedOf(value: Any?): List<SolvedStretch> {
    val root = value as? Map<*, *> ?: return emptyList()
    val rows = root["solved"] as? List<*> ?: return emptyList()
    val out = ArrayList<SolvedStretch>()
    for (row in rows) {
        val map = row as? Map<*, *> ?: continue
        val placement = placementOf(map["placement"] as? Map<*, *>) ?: continue
        out += SolvedStretch(map["run"]?.toString() ?: "", map["level"]?.toString() ?: "", placement)
    }
    return out
}

private fun touchedOf(value: Any?, closedKnown: Map<StretchRef, StretchPlacement>, drawnKnown: Map<StretchRef, StretchPlacement>): TouchedPlacements {
    val root = value as? Map<*, *> ?: return TouchedPlacements(closedKnown, drawnKnown)
    return TouchedPlacements(placeMap(root["closed"]), placeMap(root["drawn"]))
}

private fun placeMap(value: Any?): Map<StretchRef, StretchPlacement> {
    val rows = value as? List<*> ?: return emptyMap()
    val out = LinkedHashMap<StretchRef, StretchPlacement>()
    for (row in rows) {
        val map = row as? Map<*, *> ?: continue
        val placement = placementOf(map["placement"] as? Map<*, *>) ?: continue
        out[StretchRef(map["run"]?.toString() ?: "", map["level"]?.toString() ?: "", placement.frame)] = placement
    }
    return out
}

private fun placementOf(map: Map<*, *>?): StretchPlacement? {
    if (map == null) return null
    val rejected = ArrayList<RejectedFix>()
    val rejectedRows = map["rejected_seq"] as? List<*>
    if (rejectedRows != null) {
        for (row in rejectedRows) {
            val item = row as? Map<*, *> ?: continue
            rejected += RejectedFix(asInt(item["seq"]) ?: 0, asDouble(item["residual_m"]) ?: 0.0, item["reason"]?.toString())
        }
    }
    val nodes = ArrayList<SolvedNode>()
    val nodeRows = map["nodes"] as? List<*>
    if (nodeRows != null) {
        for (row in nodeRows) {
            val item = row as? Map<*, *> ?: continue
            nodes += SolvedNode(
                bssid = item["bssid"]?.toString(),
                address = item["address"]?.toString(),
                x = asDouble(item["x"]) ?: 0.0,
                y = asDouble(item["y"]) ?: 0.0,
                offsetM = asDouble(item["offset_m"]) ?: 0.0,
            )
        }
    }
    val seqs = ArrayList<Int>()
    val seqRows = map["seqs"] as? List<*>
    if (seqRows != null) {
        for (row in seqRows) asInt(row)?.let { seqs += it }
    }
    return StretchPlacement(
        version = asInt(map["version"]) ?: 0,
        frame = map["frame"]?.toString() ?: "",
        grade = map["grade"]?.toString() ?: GRADE_UNPLACED,
        tx = asDouble(map["tx"]) ?: 0.0,
        ty = asDouble(map["ty"]) ?: 0.0,
        scale = asDouble(map["scale"]) ?: 1.0,
        seqs = seqs,
        yawRad = asDouble(map["yaw_rad"]),
        residualM = asDouble(map["residual_m"]),
        rejectedScale = asDouble(map["rejected_scale"]),
        fieldUt = asDouble(map["field_ut"]),
        headingSpreadRad = asDouble(map["heading_spread_rad"]),
        fixCount = asInt(map["fix_count"]),
        spanMs = asLong(map["span_ms"]),
        spreadM = asDouble(map["spread_m"]),
        accuracyM = asDouble(map["accuracy_m"]),
        compassRejected = if (map["compass_rejected"] == true) true else null,
        rejectReason = map["reject_reason"]?.toString(),
        rejected = rejected,
        nodes = nodes,
        rssiOffsetDb = asDouble(map["rssi_offset_db"]),
        nearLabel = map["near_label"]?.toString(),
        bridge = if (map["bridge"] == true) true else null,
        into = map["into"]?.toString(),
        geometry = map["geometry"]?.toString(),
        headingDriftRadPerM = asDouble(map["heading_drift_rad_per_m"]),
        movingCount = asInt(map["moving_count"]),
        verticalAccuracyM = asDouble(map["vertical_accuracy_m"]),
        stopNEff = asDouble(map["stop_n_eff"]),
        stopRho = asDouble(map["stop_rho"]),
        stopSource = map["stop_source"]?.toString(),
    )
}

private fun asDouble(value: Any?): Double? = when (value) {
    is Double -> value
    is Float -> value.toDouble()
    is Int -> value.toDouble()
    is Long -> value.toDouble()
    else -> null
}

private fun asInt(value: Any?): Int? = asDouble(value)?.toInt()

private fun asLong(value: Any?): Long? = when (value) {
    is Long -> value
    is Int -> value.toLong()
    is Double -> value.toLong()
    else -> null
}
