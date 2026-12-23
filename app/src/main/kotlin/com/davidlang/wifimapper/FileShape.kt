package com.davidlang.wifimapper

import org.json.JSONArray
import org.json.JSONObject

/**
 * The file stores the research-spec records. The in-memory line keeps the names
 * the rest of the app already uses. This is the boundary between the two.
 */
internal object FileShape {
    private val BAND_BASE = intArrayOf(2400, 4900, 5925, 56000)
    private val CONSTELLATION = listOf("gps", "glonass", "galileo", "beidou", "qzss", "sbas", "irnss")
    /** `dt` spans ±24 days; values above this in a BLE rest `t` are legacy boot-time microseconds. */
    private const val BLE_REST_MAX_DT_MS = 2_073_600_000

    fun shape(type: String, values: Map<String, Any?>, t0Utc: Long?, t0Mono: Long?): Map<String, Any?> {
        val src = LinkedHashMap<String, Any?>()
        for ((k, v) in values) if (v != null) src[k] = v
        val mono = longOf(src["mono_us"])
        val utc = longOf(src["utc_ms"])
        if (t0Mono != null && mono != null) src["t"] = ((mono - t0Mono) / 1000L).toInt()
        else if (src["t"] == null) src["t"] = 0
        if (type == "run" && utc != null) src["t0"] = utc
        textFlags(src)
        return when (type) {
            "scan" -> shapeScan(src, t0Utc, t0Mono)
            "position" -> shapePosition(src)
            "steps" -> shapeSteps(src)
            "heading" -> shapeHeading(src)
            "baro" -> shapeBaro(src)
            "gnss" -> shapeGnss(src, t0Utc)
            "uwb" -> shapeUwb(src)
            "uwb_range" -> shapeUwbRange(src)
            "uwb_module" -> src
            "stop" -> src
            "tri_input" -> src
            "tri_solution" -> src
            "association" -> shapeAssociation(src)
            "mark" -> shapeMark(src, t0Utc)
            else -> src
        }
    }

    fun inflate(rows: List<MutableMap<String, Any?>>, seedT0: Long? = null) {
        var t0 = seedT0 ?: rows.firstOrNull { it["type"] == "run" }?.let { longOf(it["t0"]) }
        var curDevice = ""
        var curRun = ""
        var curLevel = ""
        for (row in rows) {
            val type = row["type"]?.toString()
            if (type == "run") {
                t0 = longOf(row["t0"]) ?: t0
                row["device"]?.toString()?.takeIf { it.isNotEmpty() }?.let { curDevice = it }
                row["run"]?.toString()?.takeIf { it.isNotEmpty() }?.let { curRun = it }
                row["level"]?.toString()?.takeIf { it.isNotEmpty() }?.let { curLevel = it }
            } else if (type == "level") {
                row["device"]?.toString()?.takeIf { it.isNotEmpty() }?.let { curDevice = it }
                row["run"]?.toString()?.takeIf { it.isNotEmpty() }?.let { curRun = it }
                row["level"]?.toString()?.takeIf { it.isNotEmpty() }?.let { curLevel = it }
            } else {
                if (row["device"]?.toString().isNullOrEmpty() && curDevice.isNotEmpty()) row["device"] = curDevice
                if (row["run"]?.toString().isNullOrEmpty() && curRun.isNotEmpty()) row["run"] = curRun
                if (row["level"]?.toString().isNullOrEmpty() && curLevel.isNotEmpty()) row["level"] = curLevel
            }
            inflateOne(row, t0)
        }
    }

    /** The spec stores this as text. The in-memory line keeps the boolean. */
    private fun textFlags(map: MutableMap<String, Any?>) {
        when (val flag = map["dhcp_hostname_unavailable"]) {
            true -> map["dhcp_hostname_unavailable"] = "unavailable"
            is Boolean -> map.remove("dhcp_hostname_unavailable")
            else -> if (flag != null && flag !is String) map.remove("dhcp_hostname_unavailable")
        }
        asMap(map["association"])?.let { nested ->
            val copy = LinkedHashMap(nested)
            textFlags(copy)
            map["association"] = copy
        }
    }

    private fun inflateOne(row: MutableMap<String, Any?>, t0: Long?) {
        if (row["seq"] == null) row["seq"] = 0
        if (row["device"] == null) row["device"] = ""
        if (row["run"] == null) row["run"] = ""
        if (row["level"] == null) row["level"] = ""
        val dt = intOf(row["t"]) ?: 0
        if (row["utc_ms"] == null) row["utc_ms"] = if (t0 != null) t0 + dt else 0L
        if (row["mono_us"] == null) row["mono_us"] = dt.toLong() * 1000L
        asMap(row["association"])?.let { nested ->
            val copy = LinkedHashMap(nested)
            val flag = copy["dhcp_hostname_unavailable"]
            if (flag is String && flag.isNotEmpty()) copy["dhcp_hostname_unavailable"] = true
            row["association"] = copy
        }
        when (row["type"]) {
            "scan" -> inflateScan(row, t0)
            "position" -> inflatePosition(row)
            "steps" -> inflateStepsRecord(row)
            "heading" -> inflateHeading(row)
            "baro" -> if (row["baro"] == null) row["pressure"]?.let { row["baro"] = it }
            "gnss" -> inflateGnss(row, t0)
            "association" -> inflateAssociation(row)
            "mark" -> inflateMark(row, t0)
            "uwb" -> inflateUwb(row)
            "uwb_range" -> inflateUwbRange(row)
        }
    }

    private fun shapeScan(src: MutableMap<String, Any?>, t0Utc: Long?, t0Mono: Long?): Map<String, Any?> {
        val out = LinkedHashMap<String, Any?>()
        for (key in listOf("v", "seq", "t", "segment_id")) src[key]?.let { out[key] = it }
        mapOfAr(src["arcore"])?.let { pose ->
            val copy = LinkedHashMap(pose)
            doubleOf(src["uncertainty_m"])?.let { copy["cumulative_err"] = it }
            out["pose"] = copy
        }
        asMap(src["calculated"])?.let { out["calculated"] = it }
        mapOfAr(src["gps"])?.let { out["gps"] = gpsFile(it, t0Utc) }
        val explicitDir = asMap(src["direction"])
        if (explicitDir != null) {
            out["direction"] = explicitDir
        } else {
            val heading = doubleOf(src["compass_heading_rad"])
            if (heading != null) {
                val dir = LinkedHashMap<String, Any?>()
                dir["heading"] = wrap180(Math.toDegrees(heading))
                dir["source"] = 1
                doubleOf(src["compass_uncertainty_rad"])?.let { dir["err"] = Math.toDegrees(it) }
                out["direction"] = dir
            }
        }
        mapOfAr(src["steps"])?.let { steps ->
            val copy = LinkedHashMap<String, Any?>()
            steps["x"]?.let { copy["x"] = it }
            steps["y"]?.let { copy["y"] = it }
            intOf(steps["flags"])?.let { copy["flags"] = it }
            (steps["err"] ?: steps["accuracy"])?.let { copy["err"] = it }
            steps["raw"]?.let { copy["raw"] = it }
            out["steps"] = copy
        }
        doubleOf(src["baro_hpa"])?.let { out["pressure_hpa"] = it }
        (src["bssids"] as? List<*>)?.let { out["bssids"] = it.mapNotNull { shapeBssid(it) } }
        (src["rest"] as? List<*>)?.let { out["rest"] = it.mapNotNull { shapeRest(it, t0Mono) } }
        src["error"]?.let { out["error"] = it }
        return out
    }

    private fun shapeBssid(item: Any?): Map<String, Any?>? {
        val m = asMap(item) ?: return null
        val out = LinkedHashMap<String, Any?>()
        m["bssid"]?.let { out["bssid"] = it }
        intOf(m["rssi"])?.let { out["rssi"] = it }
        val mhz = intOf(m["freq_mhz"])
        if (mhz != null) {
            val band = bandOf(mhz)
            out["band"] = band
            out["freq"] = mhz - BAND_BASE[band]
        }
        m["ssid"]?.let { out["ssid"] = it }
        intOf(m["channel"])?.let { out["channel"] = it }
        out["width"] = widthCode(m["channel_width"]?.toString())
        genCode(m["standard"]?.toString())?.let { out["gen"] = it }
        asMap(m["rtt"])?.let { out["rtt"] = rttFile(it) }
        asMap(m["range_uwb"])?.let { out["uwb"] = uwbFile(it) }
        return out
    }

    private fun rttFile(m: Map<String, Any?>): Map<String, Any?> {
        val out = LinkedHashMap<String, Any?>()
        val status = m["status"]?.toString()
        val dist = doubleOf(m["distance_m"])
        val hasValidDist = dist != null && dist >= 0.0
        val code = when {
            (status == "1" || status == "success" || status == "distance") && hasValidDist -> 1
            status == "0" || status.isNullOrEmpty() -> 0
            else -> 2
        }
        out["status"] = code
        if (code == 1) {
            out["distance_m"] = dist
            m["distance_stddev_m"]?.let { out["distance_stddev_m"] = it }
        } else if (code == 2) {
            out["distance_m"] = -1.0
        }
        m["attempts"]?.let { out["attempts"] = it }
        m["successes"]?.let { out["successes"] = it }
        if (m["11mc"] == true) out["mc"] = 1
        if (m["11az"] == true) out["az"] = 1
        return out
    }

    private fun uwbFile(m: Map<String, Any?>): Map<String, Any?> {
        val out = LinkedHashMap<String, Any?>()
        m["distance_m"]?.let { out["distance_m"] = it }
        m["accuracy_m"]?.let { out["accuracy_m"] = it }
        (doubleOf(m["azimuth_deg"]) ?: doubleOf(m["azimuth"]))?.let { out["azimuth"] = it }
        (doubleOf(m["elevation_deg"]) ?: doubleOf(m["elevation"]))?.let { out["elevation"] = it }
        doubleOf(m["azimuth_accuracy_deg"])?.let { out["azimuth_err"] = it }
        doubleOf(m["elevation_accuracy_deg"])?.let { out["elevation_err"] = it }
        return out
    }

    private fun shapeRest(item: Any?, t0Mono: Long?): Map<String, Any?>? {
        val m = asMap(item) ?: return null
        val kind = when (m["kind"]?.toString()) {
            "phone" -> 1
            "module" -> 2
            "ble" -> 3
            "nan" -> 4
            else -> intOf(m["kind"]) ?: 0
        }
        val out = LinkedHashMap<String, Any?>()
        out["kind"] = kind
        m["name"]?.let { out["name"] = it }
        if (kind == 1 || kind == 2) out["uwb"] = uwbFile(m)
        if (kind == 4) {
            m["distance_m"]?.let { out["distance_m"] = it }
            m["rssi"]?.let { out["rssi"] = it }
        }
        if (kind == 3) {
            m["rssi"]?.let { out["rssi"] = it }
            m["adv"]?.let { out["adv"] = it }
            longOf(m["mono_us"])?.let { mono ->
                out["t"] = if (t0Mono != null) ((mono - t0Mono) / 1000L).toInt() else 0
            }
        }
        return out
    }

    private fun gpsFile(m: Map<String, Any?>, t0Utc: Long?): Map<String, Any?> {
        val out = LinkedHashMap<String, Any?>()
        m["lat"]?.let { out["lat"] = it }
        m["lon"]?.let { out["lon"] = it }
        doubleOf(m["altitude_m"])?.let { out["alt"] = it }
        doubleOf(m["accuracy_m"])?.let { out["err_horizontal"] = it }
        doubleOf(m["vertical_accuracy_m"])?.let { out["err_up"] = it }
        doubleOf(m["rtcm_shift_east_m"])?.let { out["shift_east"] = it }
        doubleOf(m["rtcm_shift_north_m"])?.let { out["shift_north"] = it }
        doubleOf(m["rtcm_shift_up_m"])?.let { out["shift_up"] = it }
        val time = longOf(m["time_ms"])
        if (time != null && t0Utc != null) out["time"] = (time - t0Utc).toInt()
        doubleOf(m["bearing_deg"])?.let { out["bearing"] = it }
        doubleOf(m["bearing_accuracy_deg"])?.let { out["bearing_err"] = it }
        doubleOf(m["speed_mps"])?.let { out["speed"] = it }
        doubleOf(m["speed_accuracy_mps"])?.let { out["speed_err"] = it }
        m["mock"]?.let { out["mock"] = it }
        when (m["source"]?.toString()) {
            "differential" -> out["source"] = 2
            "provider" -> out["source"] = 1
        }
        return out
    }

    private fun shapePosition(src: Map<String, Any?>): Map<String, Any?> {
        val out = base(src)
        mapOfAr(src["arcore"])?.let { out.putAll(it) }
        doubleOf(src["uncertainty_m"])?.let { out["uncertainty"] = it }
        when (src["tracking"]?.toString()) {
            "tracking" -> out["tracking"] = 1
            "lost", "stopped" -> out["tracking"] = 0
        }
        when (src["tracking_failure"]?.toString()) {
            "insufficient_light" -> out["failure"] = 1
            "excessive_motion" -> out["failure"] = 2
            "insufficient_features" -> out["failure"] = 3
            else -> if (src["tracking"] != null) out["failure"] = 0
        }
        return out
    }

    private fun shapeSteps(src: Map<String, Any?>): Map<String, Any?> {
        val out = base(src)
        val steps = mapOfAr(src["steps"]) ?: src
        steps["x"]?.let { out["x"] = it }
        steps["y"]?.let { out["y"] = it }
        doubleOf(steps["heading"])?.let { out["heading"] = Math.toDegrees(it) }
        intOf(steps["flags"] ?: src["flags"])?.let { out["flags"] = it }
        (steps["err"] ?: steps["accuracy"])?.let { out["err"] = it }
        steps["raw"]?.let { out["raw"] = it }
        return out
    }

    private fun shapeHeading(src: Map<String, Any?>): Map<String, Any?> {
        val out = base(src)
        doubleOf(src["heading"])?.let { out["heading"] = Math.toDegrees(it) }
        doubleOf(src["heading_accuracy_rad"])?.let { out["err"] = Math.toDegrees(it) }
        doubleOf(src["field_ut"])?.let { out["field"] = it }
        doubleOf(src["declination_deg"])?.let { out["declination"] = it }
        return out
    }

    private fun shapeBaro(src: Map<String, Any?>): Map<String, Any?> {
        val out = base(src)
        (src["pressure"] ?: src["baro_hpa"])?.let { out["pressure"] = it }
        return out
    }

    private fun shapeGnss(src: Map<String, Any?>, t0Utc: Long?): Map<String, Any?> {
        val out = base(src)
        val gnss = asMap(src["gnss"]) ?: src
        gnss["time_nanos"]?.let { out["time_nanos"] = it }
        gnss["full_bias_nanos"]?.let { out["full_bias_nanos"] = it }
        doubleOf(gnss["bias_nanos"])?.let { out["bias"] = it * 1000.0 }
        val sats = ArrayList<Map<String, Any?>>()
        CONSTELLATION.forEachIndexed { index, name ->
            val list = gnss[name] as? List<*> ?: return@forEachIndexed
            for (item in list) {
                val sat = asMap(item) ?: continue
                val row = LinkedHashMap<String, Any?>()
                row["constellation"] = index
                intOf(sat["svid"])?.let { row["svid"] = it }
                doubleOf(sat["signal_dbhz"])?.let { row["cn0"] = it }
                doubleOf(sat["pseudorange_m"])?.let { row["pseudorange"] = it }
                doubleOf(sat["pseudorange_rate_mps"])?.let { row["rate"] = it }
                sat["received_sv_time_ns"]?.let { row["received_sv_time"] = it }
                sat["received_sv_time_uncertainty_ns"]?.let { row["received_sv_time_unc"] = it }
                sat["state"]?.let { row["state"] = it }
                doubleOf(sat["time_offset_ns"])?.let { row["time_offset"] = it * 1000.0 }
                when (sat["used"]) {
                    true -> row["used"] = 1
                    false -> row["used"] = 0
                }
                doubleOf(sat["adr_m"])?.let { row["adr"] = it }
                doubleOf(sat["adr_uncertainty_m"])?.let { row["adr_unc"] = it }
                doubleOf(sat["carrier_hz"])?.let { row["carrier"] = it }
                sats += row
            }
        }
        if (sats.isNotEmpty()) out["sats"] = sats
        src["age_ms"]?.let { out["age"] = it }
        src["payload_hex"]?.let { out["payload"] = it }
        when (src["gga"]?.toString()) {
            null, "none" -> out["gga"] = 0
            else -> out["gga"] = 1
        }
        src["error"]?.let { out["error"] = it }
        asMap(src["gps"])?.let { out["fix"] = gpsFile(it, t0Utc) }
        return out
    }

    private fun shapeUwb(src: Map<String, Any?>): Map<String, Any?> {
        val out = base(src)
        src["address"]?.let { out["address"] = it }
        doubleOf(src["distance_m"])?.let { out["distance"] = it }
        doubleOf(src["accuracy_m"])?.let { out["accuracy"] = it }
        doubleOf(src["azimuth_deg"])?.let { out["azimuth"] = it }
        doubleOf(src["elevation_deg"])?.let { out["elevation"] = it }
        doubleOf(src["heading"])?.let { out["heading"] = Math.toDegrees(it) }
        src["orient_qx"]?.let { out["qx"] = it }
        src["orient_qy"]?.let { out["qy"] = it }
        src["orient_qz"]?.let { out["qz"] = it }
        src["orient_qw"]?.let { out["qw"] = it }
        src["rssi"]?.let { out["rssi"] = it }
        return out
    }

    private fun shapeUwbRange(src: Map<String, Any?>): Map<String, Any?> {
        val out = base(src)
        src["address"]?.let { out["address"] = it }
        doubleOf(src["distance_m"])?.let { out["distance"] = it }
        src["db"]?.let { out["db"] = it }
        when (src["role"]?.toString()) {
            "base" -> out["role"] = 1
            "tag" -> out["role"] = 2
            else -> intOf(src["role"])?.let { out["role"] = it }
        }
        out["slot"] = intOf(src["slot"]) ?: 255
        out["qual"] = when (src["qual"]?.toString()) {
            "ok" -> 1
            "zero" -> 2
            "rejected" -> 3
            "unparsed" -> 4
            else -> intOf(src["qual"]) ?: 4
        }
        src["buffered"]?.let { out["buffered"] = it }
        src["stale"]?.let { out["stale"] = it }
        src["set_id"]?.let { out["set_id"] = it }
        src["raw"]?.let { out["raw"] = it }
        return out
    }

    private fun shapeAssociation(src: Map<String, Any?>): Map<String, Any?> {
        val nested = asMap(src["association"])
        val out = LinkedHashMap(src)
        if (nested != null) {
            nested["associated"]?.let { out["associated"] = it }
            nested["ssid"]?.let { out["ssid"] = it }
            nested["bssid"]?.let { out["bssid"] = it }
            nested["rssi"]?.let { out["rssi"] = it }
            intOf(nested["freq_mhz"])?.let { mhz ->
                val band = bandOf(mhz)
                out["band"] = band
                out["freq"] = mhz - BAND_BASE[band]
            }
            for (key in listOf("ptr", "ptr_outcome", "ptr_reason", "domains", "dhcp_outcome", "dhcp_hostname", "dhcp_hostname_unavailable")) {
                nested[key]?.let { out[key] = it }
            }
        }
        if (out["bssid"] == null) src["mark_bssid"]?.let { out["bssid"] = it }
        src["lldp_chassis"]?.let { out["lldp_chassis"] = it }
        src["lldp_port"]?.let { out["lldp_port"] = it }
        src["lldp_system"]?.let { out["lldp_system"] = it }
        src["lldp_iface"]?.let { out["lldp_iface"] = it }
        src["lldp_src"]?.let { out["lldp_src"] = it }
        return out
    }

    private fun shapeMark(src: Map<String, Any?>, t0Utc: Long?): Map<String, Any?> {
        val out = base(src)
        for (key in listOf(
            "segment_id", "mark_label", "mark_source", "nfc_uid", "mark_bssid",
            "proposed_bssid", "chosen_bssid", "rank", "override", "identity_method", "moved",
        )) {
            src[key]?.let { out[key] = it }
        }
        putMarkSlots(out, "end", src, t0Utc)
        asMap(src["pos_start"])?.let { putMarkSlots(out, "press", it, t0Utc) }
        return out
    }

    private fun putMarkSlots(out: MutableMap<String, Any?>, prefix: String, src: Map<String, Any?>, t0Utc: Long?) {
        poseFile(src["arcore"])?.let { out[prefix + "_pose"] = it }
        asMap(src["gps"])?.let { gps ->
            val file = gpsFile(gps, t0Utc)
            if (file["lat"] != null && file["lon"] != null) out[prefix + "_gps"] = file
        }
        stepsFile(src["steps"])?.let { out[prefix + "_steps"] = it }
    }

    private fun poseFile(value: Any?): Map<String, Any?>? {
        val pose = mapOfAr(value) ?: return null
        if (doubleOf(pose["tx"]) == null) return null
        val out = LinkedHashMap<String, Any?>()
        for (key in listOf("tx", "ty", "tz", "qx", "qy", "qz", "qw")) pose[key]?.let { out[key] = it }
        return out
    }

    private fun stepsFile(value: Any?): Map<String, Any?>? {
        val steps = asMap(value) ?: return null
        if (steps["x"] == null && steps["y"] == null) return null
        val out = LinkedHashMap<String, Any?>()
        steps["x"]?.let { out["x"] = it }
        steps["y"]?.let { out["y"] = it }
        intOf(steps["flags"])?.let { out["flags"] = it }
        (steps["err"] ?: steps["accuracy"])?.let { out["err"] = it }
        steps["raw"]?.let { out["raw"] = it }
        return out
    }

    private fun inflateScan(row: MutableMap<String, Any?>, t0: Long?) {
        asMap(row["pose"])?.let { pose ->
            arcoreOf(pose, intOf(row["segment_id"]))?.let { ar ->
                row["arcore"] = ar
                doubleOf(pose["cumulative_err"])?.let { row["uncertainty_m"] = it }
            }
        }
        asMap(row["gps"])?.let { gps ->
            val mem = gpsMemory(gps, t0)
            if (mem["lat"] != null && mem["lon"] != null) row["gps"] = mem else row.remove("gps")
        }
        asMap(row["direction"])?.let { dir -> rememberDirection(row, dir) }
        asMap(row["steps"])?.let { steps -> stepsMemory(steps)?.let { row["steps"] = it } ?: row.remove("steps") }
        if (row["baro"] == null) row["pressure_hpa"]?.let { row["baro"] = it }
        if (row["good_source"] == null) {
            when {
                row["arcore"] != null -> row["good_source"] = "arcore"
                row["steps"] != null -> row["good_source"] = "steps"
                row["gps"] != null -> row["good_source"] = "gps"
                else -> row["unplaced"] = true
            }
        }
        (row["bssids"] as? List<*>)?.let { list ->
            row["bssids"] = list.mapNotNull { inflateBssid(it) }
        }
        (row["rest"] as? List<*>)?.let { list ->
            row["rest"] = list.mapNotNull { inflateRest(it) }
        }
    }

    private fun arcoreOf(pose: Map<String, Any?>, generation: Int?): Map<String, Any?>? {
        val keys = listOf("tx", "ty", "tz", "qx", "qy", "qz", "qw")
        if (keys.any { doubleOf(pose[it]) == null }) return null
        val ar = LinkedHashMap<String, Any?>()
        ar["pose"] = pose
        ar["tracking"] = when (intOf(pose["tracking"])) {
            2 -> "PAUSED"
            3 -> "STOPPED"
            else -> "TRACKING"
        }
        ar["generation"] = intOf(pose["generation"]) ?: generation ?: 0
        return ar
    }

    private fun stepsMemory(steps: Map<String, Any?>): Map<String, Any?>? {
        if (steps["x"] == null && steps["y"] == null && steps["heading"] == null && steps["raw"] == null) return null
        val copy = LinkedHashMap<String, Any?>()
        copy["x"] = steps["x"] ?: 0.0
        copy["y"] = steps["y"] ?: 0.0
        doubleOf(steps["heading"])?.let { copy["heading"] = Math.toRadians(it) }
        intOf(steps["flags"])?.let { copy["flags"] = it }
        copy["raw"] = steps["raw"] ?: 0L
        copy["step_length_m"] = steps["step_length_m"] ?: 0.75
        return copy
    }

    private fun rememberDirection(row: MutableMap<String, Any?>, dir: Map<String, Any?>) {
        val heading = doubleOf(dir["heading"]) ?: return
        val rad = Math.toRadians(heading)
        row["compass_heading_rad"] = rad
        val compass = LinkedHashMap<String, Any?>()
        compass["heading"] = rad
        doubleOf(dir["err"])?.let { err ->
            val erad = Math.toRadians(err)
            row["compass_uncertainty_rad"] = erad
            compass["accuracy_rad"] = erad
            compass["spread_rad"] = erad
        }
        doubleOf(dir["field_ut"])?.let { compass["field_ut"] = it }
        intOf(dir["source"])?.let { compass["source"] = it }
        row["compass"] = compass
    }

    private fun inflateBssid(item: Any?): Map<String, Any?>? {
        val m = asMap(item) ?: return null
        val out = LinkedHashMap(m)
        if (out["rssi"] == null) out["rssi"] = 0
        if (out["heard_us"] == null) out["heard_us"] = 0L
        val band = intOf(m["band"])
        val off = intOf(m["freq"])
        if (band != null && off != null && band in BAND_BASE.indices) out["freq_mhz"] = BAND_BASE[band] + off
        if (out["freq_mhz"] == null) out["freq_mhz"] = 0
        asMap(m["rtt"])?.let { rtt ->
            val status = intOf(rtt["status"]) ?: 0
            val known = status != 0 || rtt["distance_m"] != null || rtt["attempts"] != null
            if (!known) {
                out.remove("rtt")
                return@let
            }
            val copy = LinkedHashMap(rtt)
            copy["status"] = when (status) {
                1 -> "1"
                2 -> "2"
                else -> status.toString()
            }
            if (intOf(rtt["mc"]) == 1) copy["11mc"] = true
            if (intOf(rtt["az"]) == 1) copy["11az"] = true
            out["rtt"] = copy
        }
        when (intOf(m["width"])) {
            1 -> out["channel_width"] = "20"
            2, 3 -> out["channel_width"] = "40"
            4 -> out["channel_width"] = "80"
            5 -> out["channel_width"] = "160"
            6 -> out["channel_width"] = "80+80"
            7, 8 -> out["channel_width"] = "320"
        }
        standardOf(intOf(m["gen"]))?.let { out["standard"] = it }
        asMap(m["uwb"])?.let { slot ->
            if (slot["distance_m"] != null || slot["azimuth"] != null || slot["elevation"] != null) out["range_uwb"] = slot
        }
        return out
    }

    private fun inflateRest(item: Any?): Map<String, Any?>? {
        val m = asMap(item) ?: return null
        val out = LinkedHashMap(m)
        out["kind"] = when (intOf(m["kind"])) {
            1 -> "phone"
            2 -> "module"
            3 -> "ble"
            4 -> "nan"
            else -> m["kind"]?.toString() ?: ""
        }
        asMap(m["uwb"])?.let { slot ->
            slot["distance_m"]?.let { out["distance_m"] = it }
            slot["azimuth"]?.let { out["azimuth_deg"] = it }
            slot["elevation"]?.let { out["elevation_deg"] = it }
        }
        if (out["kind"] == "ble") {
            val t = intOf(m["t"])
            if (t != null && t != Int.MIN_VALUE) {
                out["mono_us"] = if (t in 0..BLE_REST_MAX_DT_MS) t.toLong() * 1000L else t.toLong()
            }
        }
        return out
    }

    private fun inflatePosition(row: MutableMap<String, Any?>) {
        val pose = LinkedHashMap<String, Any?>()
        for (key in listOf("tx", "ty", "tz", "qx", "qy", "qz", "qw")) row[key]?.let { pose[key] = it }
        row["tracking"]?.let { pose["tracking"] = it }
        arcoreOf(pose, intOf(row["segment_id"]))?.let { row["arcore"] = it }
        doubleOf(row["uncertainty"])?.let { row["uncertainty_m"] = it }
    }

    private fun inflateStepsRecord(row: MutableMap<String, Any?>) {
        stepsMemory(row)?.let {
            row["steps"] = it
            if (row["good_source"] == null) row["good_source"] = "steps"
        }
    }

    private fun inflateHeading(row: MutableMap<String, Any?>) {
        doubleOf(row["declination"])?.let { row["declination_deg"] = it }
        if (row["declination"] is Number) row.remove("declination")
        doubleOf(row["heading"])?.let {
            row["heading"] = Math.toRadians(it)
            row["heading_frame"] = if (row["declination_deg"] != null) "true" else "magnetic"
        }
        doubleOf(row["err"])?.let { row["heading_accuracy_rad"] = Math.toRadians(it) }
        row.remove("err")
        row["field"]?.let { row["field_ut"] = it }
        row.remove("field")
    }

    private fun inflateMark(row: MutableMap<String, Any?>, t0: Long?) {
        val end = LinkedHashMap<String, Any?>()
        copyMarkMemory(end, row, "end", t0)
        for ((key, value) in end) row[key] = value
        val press = LinkedHashMap<String, Any?>()
        copyMarkMemory(press, row, "press", t0)
        if (press.isNotEmpty()) row["pos_start"] = press
        if (row["good_source"] == null && row["steps"] != null) row["good_source"] = "steps"
    }

    private fun copyMarkMemory(dest: MutableMap<String, Any?>, src: Map<String, Any?>, prefix: String, t0: Long?) {
        asMap(src[prefix + "_pose"])?.let { pose -> arcoreOf(pose, intOf(src["segment_id"]))?.let { dest["arcore"] = it } }
        asMap(src[prefix + "_gps"])?.let { gps ->
            val mem = gpsMemory(gps, t0)
            if (mem["lat"] != null && mem["lon"] != null) dest["gps"] = mem
        }
        asMap(src[prefix + "_steps"])?.let { steps -> stepsMemory(steps)?.let { dest["steps"] = it } }
    }

    private fun inflateGnss(row: MutableMap<String, Any?>, t0: Long?) {
        val gnss = LinkedHashMap<String, Any?>()
        row["time_nanos"]?.let { gnss["time_nanos"] = it }
        row["full_bias_nanos"]?.let { gnss["full_bias_nanos"] = it }
        doubleOf(row["bias"])?.let { gnss["bias_nanos"] = it / 1000.0 }
        val grouped = HashMap<String, ArrayList<Map<String, Any?>>>()
        val sats = row["sats"] as? List<*> ?: emptyList<Any>()
        for (item in sats) {
            val sat = asMap(item) ?: continue
            val name = CONSTELLATION.getOrNull(intOf(sat["constellation"]) ?: -1) ?: continue
            val copy = LinkedHashMap<String, Any?>()
            sat["svid"]?.let { copy["svid"] = it }
            doubleOf(sat["cn0"])?.let { copy["signal_dbhz"] = it }
            doubleOf(sat["pseudorange"])?.let { copy["pseudorange_m"] = it }
            doubleOf(sat["rate"])?.let { copy["pseudorange_rate_mps"] = it }
            sat["received_sv_time"]?.let { copy["received_sv_time_ns"] = it }
            sat["received_sv_time_unc"]?.let { copy["received_sv_time_uncertainty_ns"] = it }
            sat["state"]?.let { copy["state"] = it }
            doubleOf(sat["time_offset"])?.let { copy["time_offset_ns"] = it / 1000.0 }
            when (intOf(sat["used"])) {
                1 -> copy["used"] = true
                0 -> copy["used"] = false
            }
            grouped.getOrPut(name) { ArrayList() }.add(copy)
        }
        for ((name, list) in grouped) gnss[name] = list
        if (gnss.isNotEmpty()) row["gnss"] = gnss
        asMap(row["fix"])?.let { fix ->
            val mem = gpsMemory(fix, t0)
            if (mem["lat"] != null && mem["lon"] != null) row["gps"] = mem
        }
        row.remove("fix")
        row["age"]?.let { row["age_ms"] = it }
        row.remove("age")
        row["payload"]?.let { row["payload_hex"] = it }
        row.remove("payload")
        when (intOf(row["gga"])) {
            0 -> row["gga"] = "none"
            1 -> row["gga"] = "rounded"
            else -> if (row["gga"] is Number) row.remove("gga")
        }
    }

    private fun inflateAssociation(row: MutableMap<String, Any?>) {
        val band = intOf(row["band"])
        val off = intOf(row["freq"])
        val nested = LinkedHashMap<String, Any?>()
        nested["associated"] = when (row["associated"]) {
            is Boolean -> row["associated"]
            else -> intOf(row["associated"]) == 1
        }
        row["ssid"]?.let { nested["ssid"] = it }
        row["bssid"]?.let { nested["bssid"] = it }
        row["rssi"]?.let { nested["rssi"] = it }
        if (band != null && off != null && band in BAND_BASE.indices) nested["freq_mhz"] = BAND_BASE[band] + off
        for (key in listOf(
            "ptr", "ptr_outcome", "ptr_reason", "domains", "dhcp_outcome", "dhcp_hostname",
        )) {
            row[key]?.let { nested[key] = it }
        }
        val flag = row["dhcp_hostname_unavailable"]
        if (flag == true || intOf(flag) == 1 || (flag is String && flag.isNotEmpty())) {
            nested["dhcp_hostname_unavailable"] = true
        }
        if (row["mark_bssid"] == null && row["bssid"] != null) row["mark_bssid"] = row["bssid"]
        if (nested.isNotEmpty()) row["association"] = nested
    }

    private fun inflateUwbRange(row: MutableMap<String, Any?>) {
        doubleOf(row["distance"])?.let {
            row["distance_m"] = it
            row["distance_cm"] = kotlin.math.round(it * 100.0).toInt()
        }
        val address = row["address"]?.toString()
        if (address != null && !address.contains(':') && address.length == 4) row["address"] = "ebyte:$address"
        row["qual"] = when (intOf(row["qual"])) {
            1 -> "ok"
            2 -> "zero"
            3 -> "rejected"
            else -> "unparsed"
        }
        row["role"] = when (intOf(row["role"])) {
            1 -> "base"
            2 -> "tag"
            else -> row["role"]
        }
    }

    private fun inflateUwb(row: MutableMap<String, Any?>) {
        doubleOf(row["distance"])?.let { row["distance_m"] = it }
        doubleOf(row["accuracy"])?.let { row["accuracy_m"] = it }
        doubleOf(row["azimuth"])?.let { row["azimuth_deg"] = it }
        doubleOf(row["elevation"])?.let { row["elevation_deg"] = it }
        row["qx"]?.let { row["orient_qx"] = it }
        row["qy"]?.let { row["orient_qy"] = it }
        row["qz"]?.let { row["orient_qz"] = it }
        row["qw"]?.let { row["orient_qw"] = it }
    }

    private fun gpsMemory(m: Map<String, Any?>, t0: Long?): Map<String, Any?> {
        val out = LinkedHashMap<String, Any?>()
        m["lat"]?.let { out["lat"] = it }
        m["lon"]?.let { out["lon"] = it }
        doubleOf(m["alt"])?.let { out["altitude_m"] = it }
        val horiz = doubleOf(m["err_horizontal"])
        val east = doubleOf(m["err_east"])
        val north = doubleOf(m["err_north"])
        when {
            horiz != null -> out["accuracy_m"] = horiz
            east != null && north != null -> out["accuracy_m"] = kotlin.math.hypot(east, north)
        }
        doubleOf(m["err_up"])?.let { out["vertical_accuracy_m"] = it }
        doubleOf(m["shift_east"])?.let { out["rtcm_shift_east_m"] = it }
        doubleOf(m["shift_north"])?.let { out["rtcm_shift_north_m"] = it }
        doubleOf(m["shift_up"])?.let { out["rtcm_shift_up_m"] = it }
        val dt = intOf(m["time"])
        if (dt != null && t0 != null) out["time_ms"] = t0 + dt
        doubleOf(m["bearing"])?.let { out["bearing_deg"] = it }
        doubleOf(m["speed"])?.let { out["speed_mps"] = it }
        when (intOf(m["source"])) {
            2 -> out["source"] = "differential"
            1 -> out["source"] = "provider"
        }
        return out
    }

    private fun base(src: Map<String, Any?>): LinkedHashMap<String, Any?> {
        val out = LinkedHashMap<String, Any?>()
        for (key in listOf("v", "seq", "device", "run", "level", "t", "t0", "segment_id")) {
            src[key]?.let { out[key] = it }
        }
        return out
    }

    private fun mapOfAr(value: Any?): Map<String, Any?>? {
        val map = asMap(value) ?: return null
        val pose = asMap(map["pose"])
        return pose ?: map
    }

    private fun asMap(value: Any?): Map<String, Any?>? {
        if (value is Map<*, *>) {
            val out = LinkedHashMap<String, Any?>()
            for ((k, v) in value) if (k != null && v != null) out[k.toString()] = v
            return out
        }
        if (value is JSONObject) {
            val out = LinkedHashMap<String, Any?>()
            val keys = value.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                if (!value.isNull(key)) out[key] = jsonAny(value.get(key))
            }
            return out
        }
        return null
    }

    private fun jsonAny(value: Any): Any = when (value) {
        is JSONObject -> asMap(value) ?: emptyMap<String, Any?>()
        is JSONArray -> (0 until value.length()).map { jsonAny(value.get(it)) }
        else -> value
    }

    private fun bandOf(mhz: Int): Int = when {
        mhz >= 56000 -> 3
        mhz >= 5925 -> 2
        mhz >= 4900 -> 1
        else -> 0
    }

    private fun widthCode(text: String?): Int = when (text) {
        "20" -> 1
        "40" -> 2
        "80" -> 4
        "80+80" -> 6
        "160" -> 5
        "320" -> 7
        else -> 0
    }

    private fun genCode(text: String?): Int? = when (text) {
        "legacy" -> 1
        "11n" -> 2
        "11ac" -> 3
        "11ax" -> 4
        "11ad" -> 5
        "11be" -> 6
        else -> null
    }

    private fun standardOf(code: Int?): String? = when (code) {
        1 -> "legacy"
        2 -> "11n"
        3 -> "11ac"
        4 -> "11ax"
        5 -> "11ad"
        6 -> "11be"
        else -> null
    }

    private fun wrap180(deg: Double): Double {
        var d = deg
        while (d > 180.0) d -= 360.0
        while (d < -180.0) d += 360.0
        return d
    }

    private fun doubleOf(value: Any?): Double? = when (value) {
        is Double -> value
        is Float -> value.toDouble()
        is Int -> value.toDouble()
        is Long -> value.toDouble()
        is Number -> value.toDouble()
        else -> null
    }

    private fun intOf(value: Any?): Int? = when (value) {
        is Int -> value
        is Long -> value.toInt()
        is Double -> value.toInt()
        is Number -> value.toInt()
        else -> null
    }

    private fun longOf(value: Any?): Long? = when (value) {
        is Long -> value
        is Int -> value.toLong()
        is Double -> value.toLong()
        is Number -> value.toLong()
        else -> null
    }
}
