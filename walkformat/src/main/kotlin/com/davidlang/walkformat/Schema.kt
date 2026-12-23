package com.davidlang.walkformat

/** One field in a record. [type] is u8 i8 u16 i16 u32 i32 f32 f64 bytes, or list, or object. */
data class Field(
    val name: String,
    val type: String,
    val unit: String,
    val kids: List<Field> = emptyList(),
)

data class RecordDef(val name: String, val code: Int, val fields: List<Field>, val layout: String = "omit")

data class Header(
    val version: Int,
    val pageSize: Int,
    val pageUsedOffset: Int,
    val pagesBegin: Int,
    val records: List<RecordDef>,
    val text: String,
) {
    val byName: Map<String, RecordDef> = records.associateBy { it.name }
    val byCode: Map<Int, RecordDef> = records.associateBy { it.code }
    fun room(): Int = if (pageSize <= 0) Int.MAX_VALUE else pageSize - 4
}

fun f(name: String, type: String, unit: String) = Field(name, type, unit)

fun obj(name: String, kids: List<Field>) = Field(name, "object", "object", kids)

fun listObj(name: String, kids: List<Field>) = Field(name, "list", "object", kids)

fun texts(name: String) = Field(name, "list", "text", listOf(Field("item", "bytes", "text")))

fun ints(name: String) = Field(name, "list", "count", listOf(Field("item", "i32", "count")))

private val ID = listOf(
    f("v", "u8", "count"),
    f("seq", "i32", "count"),
    f("device", "bytes", "text"),
    f("run", "bytes", "text"),
    f("level", "bytes", "text"),
    f("utc_ms", "bytes", "i64"),
    f("mono_us", "bytes", "i64"),
    f("gps_utc_offset_s", "i32", "s"),
    f("level_prompt", "u8", "bool"),
    f("source_run", "bytes", "text"),
    f("map_x", "f64", "m"),
    f("map_y", "f64", "m"),
)

private val FIX = listOf(
    f("lat", "f64", "deg"),
    f("lon", "f64", "deg"),
    f("accuracy_m", "f64", "m"),
    f("altitude_m", "f64", "m"),
    f("speed_mps", "f64", "mps"),
    f("bearing_deg", "f64", "deg"),
    f("bearing_frame", "bytes", "text"),
    f("time_ms", "bytes", "i64"),
    f("vertical_accuracy_m", "f64", "m"),
    f("speed_accuracy_mps", "f64", "mps"),
    f("bearing_accuracy_deg", "f64", "deg"),
    f("mock", "u8", "bool"),
    f("source", "bytes", "text"),
    f("elapsed_realtime_ms", "bytes", "i64"),
    f("rtcm_shift_east_m", "f64", "m"),
    f("rtcm_shift_north_m", "f64", "m"),
    f("rtcm_shift_up_m", "f64", "m"),
)

private val SAT = listOf(
    f("svid", "i32", "count"),
    f("signal_dbhz", "f64", "dbhz"),
    f("pseudorange_m", "f64", "m"),
    f("pseudorange_rate_mps", "f64", "mps"),
    f("received_sv_time_ns", "bytes", "i64"),
    f("received_sv_time_uncertainty_ns", "bytes", "i64"),
    f("state", "i32", "count"),
    f("time_offset_ns", "f64", "ns"),
    f("used", "u8", "bool"),
    f("adr_m", "f64", "m"),
    f("adr_uncertainty_m", "f64", "m"),
    f("carrier_hz", "f64", "hz"),
    f("azimuth_deg", "f64", "deg"),
    f("elevation_deg", "f64", "deg"),
)

private val GNSS = listOf(
    f("time_nanos", "bytes", "i64"),
    f("full_bias_nanos", "bytes", "i64"),
    f("bias_nanos", "f64", "ns"),
    listObj("gps", SAT),
    listObj("glonass", SAT),
    listObj("galileo", SAT),
    listObj("beidou", SAT),
    listObj("qzss", SAT),
    listObj("sbas", SAT),
    listObj("irnss", SAT),
)

private val POSE = listOf(
    f("tx", "f64", "m"),
    f("ty", "f64", "m"),
    f("tz", "f64", "m"),
    f("qx", "f64", "count"),
    f("qy", "f64", "count"),
    f("qz", "f64", "count"),
    f("qw", "f64", "count"),
    f("map_qx", "f64", "count"),
    f("map_qy", "f64", "count"),
    f("map_qz", "f64", "count"),
    f("map_qw", "f64", "count"),
)

private val AR = listOf(
    f("tracking", "bytes", "text"),
    f("generation", "i32", "count"),
    obj("pose", POSE),
    f("pose_frame", "bytes", "text"),
    f("tracking_failure", "bytes", "text"),
)

private val STEPS = listOf(
    f("raw", "bytes", "i64"),
    f("heading", "f64", "rad"),
    f("step_length_m", "f64", "m"),
    f("x", "f64", "m"),
    f("y", "f64", "m"),
)

private val UWB = listOf(
    f("address", "bytes", "text"),
    f("distance_m", "f64", "m"),
    f("rssi", "i32", "dbm"),
    f("azimuth_deg", "f64", "deg"),
    f("azimuth_frame", "bytes", "text"),
    f("elevation_deg", "f64", "deg"),
    f("elevation_frame", "bytes", "text"),
    f("heading", "f64", "rad"),
    f("map_azimuth_deg", "f64", "deg"),
    f("orient_qx", "f64", "count"),
    f("orient_qy", "f64", "count"),
    f("orient_qz", "f64", "count"),
    f("orient_qw", "f64", "count"),
    f("orient_frame", "bytes", "text"),
)

private val MODULE_RANGE = listOf(
    f("raw", "bytes", "text"),
    f("qual", "bytes", "text"),
    f("address", "bytes", "text"),
    f("distance_cm", "i32", "cm"),
    f("distance_m", "f64", "m"),
    f("db", "i32", "db"),
    f("slot", "i32", "count"),
    f("role", "bytes", "text"),
    f("buffered", "u8", "bool"),
    f("stale", "u8", "bool"),
    f("set_id", "bytes", "text"),
)

private val MODULE_NOTE = listOf(
    f("phase", "bytes", "text"),
    f("serial", "bytes", "text"),
    f("version", "bytes", "text"),
    f("fields_read", "bytes", "text"),
    f("fields_written", "bytes", "text"),
    f("read_back", "bytes", "text"),
    f("read_back_reason", "bytes", "text"),
    f("result", "bytes", "text"),
    f("profile_saved", "u8", "bool"),
    f("needs_restore", "u8", "bool"),
    f("set_id", "bytes", "text"),
)

private val BLE_PLACE = listOf(
    f("kind", "bytes", "text"),
    f("uuid", "bytes", "text"),
    f("major", "i32", "count"),
    f("minor", "i32", "count"),
    f("measured_power", "i32", "dbm"),
    f("namespace", "bytes", "text"),
    f("instance", "bytes", "text"),
    f("latitude", "f64", "deg"),
    f("longitude", "f64", "deg"),
    f("north_m", "f64", "m"),
    f("east_m", "f64", "m"),
    f("tx_power", "i32", "dbm"),
    f("floor", "i32", "count"),
    f("altitude_m", "f64", "m"),
    f("stationary", "u8", "bool"),
    f("precision", "i32", "count"),
)

private val BLE = listOf(
    f("address", "bytes", "text"),
    f("rssi", "i32", "dbm"),
    f("tx_power", "i32", "dbm"),
    obj("placement", BLE_PLACE),
    f("adv", "bytes", "hex"),
    f("mono_us", "bytes", "i64"),
    f("is_connectable", "u8", "bool"),
    f("primary_phy", "i32", "count"),
    f("secondary_phy", "i32", "count"),
    f("advertising_sid", "i32", "count"),
    f("scan_tx_power", "i32", "dbm"),
    f("periodic_advertising_interval", "i32", "count"),
    f("data_status", "i32", "count"),
    f("during_pause", "u8", "bool"),
)

private val SEGMENT_ID = f("segment_id", "i32", "count")

private val POSE_TAIL = listOf(
    f("uncertainty_m", "f64", "m"),
    SEGMENT_ID,
)

private val BREADCRUMB_BODY = listOf(
    f("dx_m", "f64", "m"),
    f("dy_m", "f64", "m"),
    f("dz_m", "f64", "m"),
    f("heading_change_rad", "f64", "rad"),
    f("elapsed_ns", "bytes", "i64"),
    f("uncertainty_m", "f64", "m"),
    SEGMENT_ID,
)

private val HEADING_SAMPLE = listOf(
    f("heading", "f64", "rad"),
    f("heading_frame", "bytes", "text"),
    f("heading_accuracy_rad", "f64", "rad"),
    SEGMENT_ID,
)

private val RESERVED_POS = listOf(
    f("x", "f64", "m"),
    f("y", "f64", "m"),
    f("z", "f64", "m"),
    f("time_us", "bytes", "i64"),
    f("accuracy_m", "f64", "m"),
    f("ar_error_m", "f64", "m"),
    f("azimuth", "f64", "rad"),
    f("azimuth_accuracy", "f64", "rad"),
    f("elevation", "f64", "rad"),
    f("elevation_accuracy", "f64", "rad"),
    obj("ar_pose", POSE),
)

private val LOC = listOf(
    f("gps_updating", "u8", "bool"),
    f("arcore_updating", "u8", "bool"),
    f("steps_updating", "u8", "bool"),
    obj("gps", FIX),
    obj("arcore", AR),
    obj("corrected_pose", POSE),
    obj(
        "compass",
        listOf(
            f("heading", "f64", "rad"),
            f("accuracy_rad", "f64", "rad"),
            f("generation", "i32", "count"),
            f("field_ut", "f64", "ut"),
            f("spread_rad", "f64", "rad"),
        ),
    ),
    obj("steps", STEPS),
    f("baro", "f64", "hpa"),
    listObj("uwb", UWB),
    listObj("ble", BLE),
    f("heading", "f64", "rad"),
    f("heading_frame", "bytes", "text"),
    f("heading_accuracy_rad", "f64", "rad"),
    f("declination_deg", "f64", "deg"),
    f("declination_lat", "f64", "deg"),
    f("declination_lon", "f64", "deg"),
    f("declination_alt_m", "f64", "m"),
    f("declination_time_ms", "bytes", "i64"),
    f("declination_source", "bytes", "text"),
    f("declination_accuracy_m", "f64", "m"),
    f("declination", "bytes", "text"),
    f("good_source", "bytes", "text"),
    f("step_drift_m", "f64", "m"),
    f("gps_east_m", "f64", "m"),
    f("gps_north_m", "f64", "m"),
    f("anchor_error_m", "f64", "m"),
    f("ar_backtrack_m", "f64", "m"),
    obj("rtt_position", RESERVED_POS),
    obj("phone_uwb_position", RESERVED_POS),
    obj("module_uwb_position", RESERVED_POS),
    obj("anchor_position", RESERVED_POS),
    obj("walk_position", RESERVED_POS),
    obj("composite_position", RESERVED_POS),
)

private val ADDR = listOf(
    f("address", "bytes", "text"),
    f("prefix_length", "i32", "count"),
    f("scope", "bytes", "text"),
)

private val DHCP = listOf(
    f("side", "bytes", "text"),
    f("id", "i32", "count"),
    f("hex", "bytes", "hex"),
    f("text", "bytes", "text"),
)

private val ASSOC = listOf(
    f("associated", "u8", "bool"),
    f("ssid_unreadable", "u8", "bool"),
    f("ssid", "bytes", "text"),
    f("bssid", "bytes", "text"),
    f("rssi", "i32", "dbm"),
    f("freq_mhz", "i32", "mhz"),
    listObj("addresses", ADDR),
    f("ptr", "bytes", "text"),
    f("ptr_outcome", "bytes", "text"),
    f("ptr_reason", "bytes", "text"),
    f("domains", "bytes", "text"),
    f("dhcp_outcome", "bytes", "text"),
    listObj("dhcp", DHCP),
    f("dhcp_hostname", "bytes", "text"),
    f("dhcp_hostname_unavailable", "u8", "bool"),
)

private val CHECKS = listOf(
    f("location_permission", "u8", "bool"),
    f("camera_permission", "u8", "bool"),
    f("bluetooth_permission", "u8", "bool"),
    f("nearby_wifi_permission", "u8", "bool"),
    f("activity_recognition", "u8", "bool"),
    f("location_services", "u8", "bool"),
    f("wifi_on", "u8", "bool"),
    f("bluetooth_on", "u8", "bool"),
    f("battery_unrestricted", "u8", "bool"),
    f("arcore_installed", "u8", "bool"),
    f("built_in_uwb", "u8", "bool"),
)

private val RTT = listOf(
    f("status", "bytes", "text"),
    f("distance_m", "f64", "m"),
    f("distance_stddev_m", "f64", "m"),
    f("attempts", "i32", "count"),
    f("successes", "i32", "count"),
    f("11mc", "u8", "bool"),
    f("11az", "u8", "bool"),
    f("via_bssid", "bytes", "text"),
    obj(
        "responder_location",
        listOf(
            f("latitude", "f64", "deg"),
            f("longitude", "f64", "deg"),
            f("altitude_m", "f64", "m"),
        ),
    ),
)

private val IE = listOf(
    f("id", "i32", "count"),
    f("hex", "bytes", "hex"),
)

private val RANGE_UWB = listOf(
    f("distance_m", "f64", "m"),
    f("accuracy_m", "f64", "m"),
    f("azimuth_deg", "f64", "deg"),
    f("azimuth_accuracy_deg", "f64", "deg"),
    f("elevation_deg", "f64", "deg"),
    f("elevation_accuracy_deg", "f64", "deg"),
)

private val BSSID = listOf(
    f("bssid", "bytes", "text"),
    f("rssi", "i8", "dbm"),
    f("freq_mhz", "u16", "mhz"),
    f("heard_us", "bytes", "i64"),
    f("ssid", "bytes", "text"),
    f("channel_width", "bytes", "text"),
    f("center_freq0_mhz", "i32", "mhz"),
    f("center_freq1_mhz", "i32", "mhz"),
    f("freq_khz", "u32", "khz"),
    f("centre0_khz", "u32", "khz"),
    f("centre1_khz", "u32", "khz"),
    f("width_khz", "u32", "khz"),
    f("standard", "bytes", "text"),
    f("capabilities", "bytes", "text"),
    listObj("chains", listOf(f("id", "i32", "count"), f("rssi", "i32", "dbm"))),
    listObj(
        "rnr",
        listOf(
            f("bssid", "bytes", "text"),
            f("short_ssid", "bytes", "i64"),
            f("op_class", "i32", "count"),
            f("channel", "i32", "count"),
            f("colocated", "u8", "bool"),
            f("same_ssid", "u8", "bool"),
            f("ess_colocated", "u8", "bool"),
        ),
    ),
    listObj("mbssid", listOf(f("bssid", "bytes", "text"), f("ssid", "bytes", "text"))),
    f("mld", "bytes", "text"),
    obj("rtt", RTT),
    obj("range_uwb", RANGE_UWB),
    listObj("vendor", IE),
    listObj("ies", IE),
    f("ap_name", "bytes", "text"),
    f("ap_name_source", "bytes", "text"),
    f("beacon_radio", "bytes", "text"),
    f("beacon_label", "bytes", "text"),
    f("beacon_x", "f64", "m"),
    f("beacon_y", "f64", "m"),
    f("beacon_floor", "bytes", "text"),
    f("beacon_version", "bytes", "text"),
    f("beacon_position", "bytes", "text"),
    f("beacon_position_reason", "bytes", "text"),
    f("punct_bitmap", "u16", "bitmap"),
)

private val CANDIDATE = listOf(
    f("bssid", "bytes", "text"),
    f("rssi", "i32", "dbm"),
    f("freq_mhz", "i32", "mhz"),
    f("band", "bytes", "text"),
    f("ssid", "bytes", "text"),
    f("ap_name", "bytes", "text"),
    f("ap_name_source", "bytes", "text"),
    f("capabilities", "bytes", "text"),
    f("distance_m", "f64", "m"),
)

private val REJECTED = listOf(
    f("seq", "i32", "count"),
    f("residual_m", "f64", "m"),
    f("reason", "bytes", "text"),
)

private val NODE = listOf(
    f("x", "f64", "m"),
    f("y", "f64", "m"),
    f("offset_m", "f64", "m"),
    f("bssid", "bytes", "text"),
    f("address", "bytes", "text"),
)

private val PLACE = listOf(
    f("version", "i32", "count"),
    f("frame", "bytes", "text"),
    f("grade", "bytes", "text"),
    f("tx", "f64", "m"),
    f("ty", "f64", "m"),
    f("scale", "f64", "count"),
    ints("seqs"),
    f("yaw_rad", "f64", "rad"),
    f("residual_m", "f64", "m"),
    f("rejected_scale", "f64", "count"),
    f("field_ut", "f64", "ut"),
    f("heading_spread_rad", "f64", "rad"),
    f("fix_count", "i32", "count"),
    f("span_ms", "bytes", "i64"),
    f("spread_m", "f64", "m"),
    f("accuracy_m", "f64", "m"),
    f("compass_rejected", "u8", "bool"),
    f("reject_reason", "bytes", "text"),
    listObj("rejected_seq", REJECTED),
    listObj("nodes", NODE),
    f("rssi_offset_db", "f64", "db"),
    f("near_label", "bytes", "text"),
    f("bridge", "u8", "bool"),
    f("into", "bytes", "text"),
    f("geometry", "bytes", "text"),
    f("heading_drift_rad_per_m", "f64", "rad"),
    f("moving_count", "i32", "count"),
    f("vertical_accuracy_m", "f64", "m"),
    f("stop_n_eff", "f64", "count"),
    f("stop_rho", "f64", "count"),
    f("stop_source", "bytes", "text"),
)

private val SAVE = listOf(
    f("gps_anchor_m", "f64", "m"),
    f("step_drift_m", "f64", "m"),
    f("move_notice_m", "f64", "m"),
    f("arcore_scale_min", "f64", "count"),
    f("arcore_scale_max", "f64", "count"),
    f("gps_pair_factor", "f64", "count"),
    f("direction_disagree_deg", "f64", "deg"),
    f("outlier_sigma", "f64", "count"),
    f("unknown_z_m", "cmu", "m"),
    f("venue_max_m", "f64", "m"),
    f("rtt_max_stddev_m", "f64", "m"),
    f("rtt_min_successes", "i32", "count"),
    f("rtt_max_m", "f64", "m"),
    f("fit_strong_m", "f64", "m"),
    f("fit_weak_m", "f64", "m"),
    f("residual_solid_m", "f64", "m"),
    f("residual_strong_m", "f64", "m"),
    f("residual_weak_m", "f64", "m"),
    f("uwb_max_error_m", "f64", "m"),
    f("uwb_min_count", "i32", "count"),
    f("uwb_off_axis_deg", "f64", "deg"),
    f("uwb_angle_weight", "f64", "count"),
    f("uwb_module_offset_m", "f64", "m"),
    f("uwb_module_offset_sigma_m", "cmu", "m"),
    f("uwb_phone_offset_m", "f64", "m"),
    f("uwb_phone_offset_sigma_m", "cmu", "m"),
    f("rtt_offset_m", "f64", "m"),
    f("rtt_offset_sigma_m", "cmu", "m"),
    f("phone_height_m", "cmu", "m"),
    f("phone_height_sigma_m", "cmu", "m"),
    f("tri_degen_err_m", "cmu", "m"),
    f("uwb_angle_sigma_deg", "f64", "deg"),
    f("rtt_noise_floor_m", "cmu", "m"),
    f("uwb_phone_noise_floor_m", "cmu", "m"),
    f("uwb_module_noise_floor_m", "cmu", "m"),
    f("tri_drift_slope_sigma", "f64", "count"),
    f("tri_3d_min_ranges", "i32", "count"),
    f("tri_3d_min_z_spread_m", "cmu", "m"),
    f("tri_mirror_motion_max_m", "cmu", "m"),
    f("rssi_min_aps", "i32", "count"),
    f("rssi_min_dbm", "i32", "dbm"),
    f("rssi_agree_db", "f64", "db"),
    f("field_ut_min", "f64", "ut"),
    f("field_ut_max", "f64", "ut"),
    f("gps_residual_rms", "f64", "m"),
    f("place_write_m", "f64", "m"),
    f("place_write_yaw_deg", "f64", "deg"),
    f("place_write_scale", "f64", "count"),
)

private val RUN_BODY = listOf(
    f("sdk", "i32", "count"),
    f("model", "bytes", "text"),
    f("manufacturer", "bytes", "text"),
    f("wifi", "u8", "bool"),
    f("wifi_6ghz", "u8", "bool"),
    f("rtt", "u8", "bool"),
    f("uwb", "u8", "bool"),
    f("uwb_azimuth", "u8", "bool"),
    f("uwb_elevation", "u8", "bool"),
    f("ble_scan", "u8", "bool"),
    f("gnss_measurements", "u8", "bool"),
    f("barometer", "u8", "bool"),
    f("step_counter", "u8", "bool"),
    f("rotation_vector", "u8", "bool"),
    f("arcore", "bytes", "text"),
    f("location_services", "u8", "bool"),
    f("device_label", "bytes", "text"),
    f("version_name", "bytes", "text"),
    f("automatic_time", "u8", "bool"),
    f("scan_timeout_ms", "bytes", "i64"),
    f("rtt_timeout_ms", "bytes", "i64"),
    f("pause_ms", "bytes", "i64"),
    f("ble_window_ms", "bytes", "i64"),
    f("ble_extended", "u8", "bool"),
    f("gps_off", "u8", "bool"),
    f("arcore_off", "u8", "bool"),
    f("steps_off", "u8", "bool"),
    f("uwb_ranging", "u8", "bool"),
    f("ble_record", "u8", "bool"),
    texts("ble_allow"),
    f("ble_reason", "bytes", "text"),
    f("wifi_iface", "bytes", "text"),
    f("wifi_mac", "bytes", "text"),
    f("wifi_mac_source", "bytes", "text"),
    f("wifi_mac_factory", "bytes", "text"),
    f("wifi_mac_unavailable", "u8", "bool"),
    f("dhcp_hostname", "bytes", "text"),
    f("dhcp_hostname_unavailable", "u8", "bool"),
    f("net_hostname", "bytes", "text"),
    f("scan_throttle", "u8", "bool"),
    f("scan_throttle_toggle", "u8", "bool"),
    f("at_ap_confirm", "u8", "bool"),
    f("at_ap_ssid_filter", "u8", "bool"),
    f("at_ap_bands", "bytes", "text"),
    f("rtt_at_ap_m", "f64", "m"),
    f("at_ap_move_m", "f64", "m"),
    f("lldp_listen", "u8", "bool"),
    f("lldp_timeout_ms", "bytes", "i64"),
    f("ntrip_host", "bytes", "text"),
    f("ntrip_mount", "bytes", "text"),
    f("ntrip_interval_ms", "bytes", "i64"),
    f("ntrip_min_interval_ms", "bytes", "i64"),
    obj("checks", CHECKS),
    obj("association", ASSOC),
    f("venue_id", "bytes", "text"),
    f("venue_name", "bytes", "text"),
    f("venue_saved_ms", "bytes", "i64"),
    f("venue_source", "bytes", "text"),
    f("venue_none", "u8", "bool"),
    f("stop_corr_source", "bytes", "text"),
    f("gps_corr_time_s", "f64", "s"),
    f("stop_corr_min_fixes", "i32", "count"),
    f("channel_plan", "bytes", "text"),
    f("channel_plan_country", "bytes", "text"),
    f("channel_plan_dfs", "u8", "bool"),
    f("channel_plan_nonstandard", "u8", "bool"),
    f("channel_plan_cellular_iso", "bytes", "text"),
    f("channel_plan_sim_iso", "bytes", "text"),
    f("channel_plan_country_ie", "bytes", "text"),
    f("channel_plan_country_ie_count", "i32", "count"),
    f("channel_plan_allowed", "bytes", "text"),
    f("channel_plan_locale", "bytes", "text"),
    f("map_id", "bytes", "text"),
) + SAVE

private val RUN_FILE = listOf(
    f("title", "bytes", "text"),
    f("app_created", "u8", "bool"),
)

private val RUN_RADIO = listOf(
    f("dwell_ms", "bytes", "i64"),
    f("rtt_retry_ms", "bytes", "i64"),
    f("uwb_timeout_ms", "bytes", "i64"),
    f("regdb_version", "bytes", "text"),
    f("ble_active", "u8", "bool"),
)

private val LEVEL = listOf(
    f("level_label", "bytes", "text"),
    f("venue_id", "bytes", "text"),
    f("venue_name", "bytes", "text"),
    f("venue_saved_ms", "bytes", "i64"),
    f("venue_source", "bytes", "text"),
    f("venue_none", "u8", "bool"),
    f("gps_origin_lat", "f64", "deg"),
    f("gps_origin_lon", "f64", "deg"),
    f("stop_corr_source", "bytes", "text"),
    f("gps_corr_time_s", "f64", "s"),
    f("stop_corr_min_fixes", "i32", "count"),
    f("map_id", "bytes", "text"),
)

private val NORTH_ALIGN = listOf(
    f("generation", "i32", "count"),
    f("heading", "f64", "rad"),
    f("heading_frame", "bytes", "text"),
    f("source", "bytes", "text"),
    f("heading_accuracy_rad", "f64", "rad"),
    f("field_ut", "f64", "ut"),
    f("field_spread_rad", "f64", "rad"),
    SEGMENT_ID,
)

private val RTCM = listOf(
    f("received_ms", "bytes", "i64"),
    f("age_ms", "bytes", "i64"),
    f("payload_hex", "bytes", "hex"),
    f("error", "bytes", "text"),
    f("gga", "bytes", "text"),
)

private val SCAN_HEADER: List<Field> = ID.filter {
    it.name != "source_run" && it.name != "map_x" && it.name != "map_y"
}.flatMap { field ->
    if (field.name == "level_prompt") listOf(field, SEGMENT_ID) else listOf(field)
}

private val SCAN_SAMPLE = listOf(
    f("how", "bytes", "text"),
    f("duration_us", "bytes", "i64"),
    f("dropped", "i32", "count"),
    f("requested_us", "bytes", "i64"),
    f("cached", "u8", "bool"),
    f("results_updated", "u8", "bool"),
    f("ranging", "u8", "bool"),
    f("compass_heading_rad", "f64", "rad"),
    f("compass_uncertainty_rad", "f64", "rad"),
    obj("association", ASSOC),
)

/** End of the scan location block: after the shared fields, before the BSSID sections. */
private val SCAN_LOC_TAIL = listOf(
    f("unplaced", "u8", "bool"),
    f("source_run", "bytes", "text"),
    f("map_x", "f64", "m"),
    f("map_y", "f64", "m"),
)

private val REST = listOf(
    f("kind", "bytes", "text"),
    f("name", "bytes", "text"),
    f("distance_m", "f64", "m"),
    f("accuracy_m", "f64", "m"),
    f("azimuth_deg", "f64", "deg"),
    f("azimuth_accuracy_deg", "f64", "deg"),
    f("elevation_deg", "f64", "deg"),
    f("elevation_accuracy_deg", "f64", "deg"),
    f("compass_heading_rad", "f64", "rad"),
    f("orient_qx", "f64", "count"),
    f("orient_qy", "f64", "count"),
    f("orient_qz", "f64", "count"),
    f("orient_qw", "f64", "count"),
    f("orient_frame", "bytes", "text"),
    f("rssi", "i32", "dbm"),
    f("adv", "bytes", "hex"),
    f("mono_us", "bytes", "i64"),
    f("tx_power", "i32", "dbm"),
    obj("placement", BLE_PLACE),
    f("is_connectable", "u8", "bool"),
    f("primary_phy", "i32", "count"),
    f("secondary_phy", "i32", "count"),
    f("advertising_sid", "i32", "count"),
    f("scan_tx_power", "i32", "dbm"),
    f("periodic_advertising_interval", "i32", "count"),
    f("data_status", "i32", "count"),
    f("during_pause", "u8", "bool"),
)

private val LLDP_FIELDS = listOf(
    f("mark_bssid", "bytes", "text"),
    f("lldp_chassis", "bytes", "text"),
    f("lldp_port", "bytes", "text"),
    f("lldp_system", "bytes", "text"),
    f("lldp_iface", "bytes", "text"),
    f("lldp_src", "bytes", "text"),
    f("lldp_ssid", "bytes", "text"),
)

private val SCAN = SCAN_SAMPLE + LOC + SCAN_LOC_TAIL + listOf(
    listObj("bssids", BSSID),
    listObj("rest", REST),
    f("error", "bytes", "text"),
)

private val ATTEMPT = listOf(
    f("outcome", "bytes", "text"),
    f("throttled", "u8", "bool"),
    f("scan_timeout_ms", "bytes", "i64"),
    f("requested_us", "bytes", "i64"),
    obj("association", ASSOC),
)

private val RTT_ATTEMPT = listOf(
    f("bssid", "bytes", "text"),
    obj("rtt", RTT),
)

private val MARK = listOf(
    f("mark_label", "bytes", "text"),
    f("mark_bssid", "bytes", "text"),
    f("mark_source", "bytes", "text"),
    f("nfc_uid", "bytes", "text"),
    f("lldp_chassis", "bytes", "text"),
    f("lldp_port", "bytes", "text"),
    f("lldp_system", "bytes", "text"),
    f("outcome", "bytes", "text"),
    f("scan_seq", "i32", "count"),
    f("scan_age_ms", "bytes", "i64"),
    f("proposed_bssid", "bytes", "text"),
    f("rank", "bytes", "text"),
    f("chosen_bssid", "bytes", "text"),
    f("override", "u8", "bool"),
    f("identity_method", "bytes", "text"),
    f("rdns", "bytes", "text"),
    f("rdns_outcome", "bytes", "text"),
    f("rdns_reason", "bytes", "text"),
    f("moved", "u8", "bool"),
    f("bssid_mismatch", "u8", "bool"),
    f("unplaced", "u8", "bool"),
    listObj("candidates", CANDIDATE),
    obj("pos_start", LOC),
) + LOC + listOf(SEGMENT_ID)

private val LLDP = listOf(
    f("mark_bssid", "bytes", "text"),
    f("lldp_chassis", "bytes", "text"),
    f("lldp_port", "bytes", "text"),
    f("lldp_system", "bytes", "text"),
    f("lldp_iface", "bytes", "text"),
    f("lldp_src", "bytes", "text"),
    f("lldp_ssid", "bytes", "text"),
    f("mark_seq", "i32", "count"),
) + LOC

private val BLE_LINE = listOf(
    listObj("ads", BLE),
) + BLE.filter { it.name != "mono_us" } + LOC

private fun stored(field: Field): Field {
    val kids = field.kids.map { stored(it) }
    val next = if (kids == field.kids) field else field.copy(kids = kids)
    return when {
        next.name == "venue_saved_ms" || next.name == "t0" -> Field(next.name, "ms", "ms", next.kids)
        next.name == "gps_corr_time_s" -> Field(next.name, "sec", "s", next.kids)
        next.type == "object" || next.type == "list" -> next
        next.type == "cmu" || next.type == "cdegu" -> next
        next.unit == "text" || next.unit == "hex" -> Field(next.name, "text", "text")
        next.unit == "i64" && next.name.endsWith("_ms") -> Field(next.name, "dt", "ms")
        next.unit == "i64" -> Field(next.name, "ms", "ms")
        next.unit == "m" -> Field(next.name, "cm", "m")
        next.unit == "deg" -> Field(next.name, "cdeg", "deg")
        next.unit == "dbm" -> Field(next.name, "rssi", "dbm")
        next.unit == "db" -> Field(next.name, "cdb", "db")
        next.unit == "ut" -> Field(next.name, "ut", "ut")
        next.type == "f64" && next.unit == "count" -> Field(next.name, "milli", "count")
        else -> next
    }
}

private val FILE_HEAD = listOf(
    f("v", "u8", "count"),
    f("seq", "i32", "count"),
    f("device", "text", "text"),
    f("run", "text", "text"),
    f("level", "text", "text"),
    f("t", "dt", "ms"),
)

private val RUN_HEAD = FILE_HEAD + f("t0", "ms", "ms")

private val POSE_CM = listOf(
    f("tx", "cm", "m"), f("ty", "cm", "m"), f("tz", "cm", "m"),
    f("qx", "q", "count"), f("qy", "q", "count"), f("qz", "q", "count"), f("qw", "q", "count"),
)

private val GPS_FIX = listOf(
    f("lat", "ll", "deg"), f("lon", "ll", "deg"), f("alt", "cm", "m"),
    f("err_east", "cmu", "m"), f("err_north", "cmu", "m"), f("err_up", "cmu", "m"), f("err_horizontal", "cmu", "m"),
    f("shift_east", "cm", "m"), f("shift_north", "cm", "m"), f("shift_up", "cm", "m"),
    f("shift_err_east", "cm", "m"), f("shift_err_north", "cm", "m"), f("shift_err_up", "cm", "m"),
    f("time", "dt", "ms"),
)

private val SCAN_HEAD = listOf(
    f("v", "u8", "count"),
    f("seq", "i32", "count"),
    f("t", "dt", "ms"),
    f("segment_id", "i32", "count"),
)

private val CALC_SCAN = listOf(
    f("x", "cm", "m"), f("y", "cm", "m"), f("z", "cm", "m"),
    f("err_east", "cmu", "m"), f("err_north", "cmu", "m"), f("err_up", "cmu", "m"), f("err_horizontal", "cmu", "m"),
)

private val DIR_SCAN = listOf(
    f("heading", "cdeg", "deg"), f("err", "cdegu", "deg"), f("source", "u8", "count"),
)

private val STEPS_SCAN = listOf(
    f("x", "cm", "m"), f("y", "cm", "m"), f("flags", "u16", "count"), f("err", "cmu", "m"), f("raw", "i32", "count"),
)

private val RTT_SLOT = listOf(
    f("status", "u8", "count"), f("distance_m", "cmu", "m"), f("distance_stddev_m", "cmu", "m"),
    f("attempts", "u16u", "count"), f("successes", "u16u", "count"), f("mc", "u8", "count"), f("az", "u8", "count"),
)

private val UWB_SLOT = listOf(
    f("distance_m", "cmu", "m"), f("accuracy_m", "cmu", "m"),
    f("azimuth", "cdeg", "deg"), f("elevation", "cdeg", "deg"),
    f("azimuth_err", "cdegu", "deg"), f("elevation_err", "cdegu", "deg"),
)

private val BSSID_FILE = listOf(
    f("bssid", "mac", "mac"), f("rssi", "rssi", "dbm"), f("band", "u8", "count"), f("freq", "off", "mhz"),
    f("ssid", "ssid32", "text"), f("channel", "u8", "count"), f("width", "u8", "count"), f("gen", "u8", "count"),
    obj("rtt", RTT_SLOT), obj("uwb", UWB_SLOT),
)

private val REST_FILE = listOf(
    f("kind", "u8", "count"), f("name", "text", "text"), obj("uwb", UWB_SLOT),
    f("distance_m", "cmu", "m"), f("rssi", "rssi", "dbm"), f("adv", "text", "text"), f("t", "dt", "ms"),
)

private val SCAN_FILE = SCAN_HEAD + listOf(
    obj("pose", POSE_CM + f("cumulative_err", "cmu", "m")),
    obj("corrected", POSE_CM + f("err", "cmu", "m")),
    obj("calculated", CALC_SCAN),
    obj("gps", GPS_FIX),
    obj("direction", DIR_SCAN),
    obj("steps", STEPS_SCAN),
    f("pressure_hpa", "hpa", "hpa"),
    listObj("bssids", BSSID_FILE),
    listObj("rest", REST_FILE),
    f("error", "text", "text"),
)

private val LEVEL_FILE = listOf(
    f("level_label", "text", "text"), f("map_id", "text", "text"),
    f("venue_id", "text", "text"), f("venue_name", "text", "text"), f("venue_saved_ms", "ms", "ms"),
    f("venue_source", "text", "text"), f("venue_none", "u8", "bool"),
    f("gps_origin_lat", "ll", "deg"), f("gps_origin_lon", "ll", "deg"),
)

private val ASSOC_FILE = listOf(
    f("segment_id", "i32", "count"), f("associated", "u8", "bool"), f("ssid", "text", "text"),
    f("bssid", "mac", "mac"), f("rssi", "rssi", "dbm"), f("band", "u8", "count"), f("freq", "off", "mhz"),
    f("ptr", "text", "text"), f("ptr_outcome", "text", "text"), f("ptr_reason", "text", "text"),
    f("domains", "text", "text"), f("dhcp_outcome", "text", "text"), f("dhcp_hostname", "text", "text"),
    f("dhcp_hostname_unavailable", "text", "text"),
    f("lldp_chassis", "text", "text"), f("lldp_port", "text", "text"), f("lldp_system", "text", "text"),
    f("lldp_iface", "text", "text"), f("lldp_src", "mac", "mac"),
)

private val MARK_POSE = listOf(
    obj("pose", POSE_CM), obj("gps", GPS_FIX), obj("steps", STEPS_SCAN),
)

private val MARK_FILE = listOf(
    f("segment_id", "i32", "count"), f("mark_label", "text", "text"), f("mark_source", "text", "text"),
    f("nfc_uid", "text", "text"), f("mark_bssid", "mac", "mac"), f("proposed_bssid", "mac", "mac"),
    f("chosen_bssid", "mac", "mac"), f("rank", "text", "text"), f("override", "u8", "bool"),
    f("identity_method", "text", "text"), f("moved", "u8", "bool"),
) + MARK_POSE.map { if (it.name == "pose") it.copy(name = "press_pose") else it.copy(name = "press_" + it.name) } +
    MARK_POSE.map { it.copy(name = "end_" + it.name) }

private val TRACK_HEAD = listOf(
    f("seq", "i32", "count"), f("t", "dt", "ms"), f("segment_id", "i32", "count"),
)

private val SAT_FILE = listOf(
    f("constellation", "u8", "count"), f("svid", "u8", "count"), f("cn0", "cdb", "dbhz"),
    f("pseudorange", "cm64", "m"), f("rate", "cms", "mps"),
    f("received_sv_time", "ns", "ns"), f("received_sv_time_unc", "ns", "ns"), f("state", "u32", "count"),
    f("time_offset", "ps", "ps"), f("used", "u8", "count"), f("adr", "mm64", "m"), f("adr_unc", "mmu", "m"),
    f("carrier", "hz", "hz"), f("azimuth", "cdeg", "deg"), f("elevation", "cdeg", "deg"),
)

private val GNSS_FIX = GPS_FIX + listOf(
    f("bearing", "cdeg", "deg"), f("bearing_err", "cdegu", "deg"),
    f("speed", "cms16", "mps"), f("speed_err", "cms16", "mps"),
    f("mock", "u8", "bool"), f("source", "u8", "count"),
)

private val STOP_OUT = listOf(
    f("seq", "i32", "count"), f("residual", "cmu", "m"), f("reason", "u8", "count"),
)

private val TRI_RTT_ITEM = listOf(
    f("bssid", "mac", "mac"), f("t", "dt", "ms"), f("status", "u8", "count"),
    f("distance_m", "cmu", "m"), f("distance_stddev_m", "cmu", "m"),
    f("attempts", "u16u", "count"), f("successes", "u16u", "count"),
)

private val TRI_UWB_ITEM = listOf(
    f("address", "b8", "hex"), f("t", "dt", "ms"),
    f("distance_m", "cmu", "m"), f("accuracy_m", "cmu", "m"),
    f("qx", "q", "count"), f("qy", "q", "count"), f("qz", "q", "count"), f("qw", "q", "count"),
    f("azimuth", "cdeg", "deg"), f("elevation", "cdeg", "deg"),
    f("azimuth_err", "cdegu", "deg"), f("elevation_err", "cdegu", "deg"),
    f("heading", "cdeg", "deg"), f("field_ut", "ut", "ut"),
)

private val TRI_MODULE_ITEM = listOf(
    f("address", "b2", "hex"), f("t", "dt", "ms"),
    f("distance_m", "cmu", "m"), f("db", "i8", "dbm"), f("qual", "u8", "count"),
    f("stale", "u8", "bool"), f("buffered", "u8", "bool"), f("raw", "text", "text"),
)

private val TRI_DROP_ITEM = listOf(
    f("device", "text", "text"), f("kind", "u8", "count"),
    f("reason", "text", "text"), f("count", "u32", "count"),
)

private val TRI_SOL_ITEM = listOf(
    f("t", "dt", "ms"), f("scan_seq", "i32", "count"), f("solved", "u8", "bool"), f("dim", "u8", "count"),
    f("x", "cm", "m"), f("y", "cm", "m"), f("z", "cm", "m"),
    f("cov_xx", "f64", "m2"), f("cov_xy", "f64", "m2"), f("cov_xz", "f64", "m2"),
    f("cov_yy", "f64", "m2"), f("cov_yz", "f64", "m2"), f("cov_zz", "f64", "m2"),
    f("err_east", "cmu", "m"), f("err_north", "cmu", "m"), f("err_up", "cmu", "m"), f("err_horizontal", "cmu", "m"),
    listObj("drops", TRI_DROP_ITEM),
    f("mirror_present", "u8", "bool"),
    f("mirror_a_x", "cm", "m"), f("mirror_a_y", "cm", "m"),
    f("mirror_b_x", "cm", "m"), f("mirror_b_y", "cm", "m"),
    f("mirror_winner", "u8", "count"), f("mirror_resolved_seq", "i32", "count"), f("mirror_note", "text", "text"),
    f("north_explicit_deg", "cdeg", "deg"), f("north_explicit_sigma_deg", "cdegu", "deg"),
    f("north_gps_deg", "cdeg", "deg"), f("north_gps_sigma_deg", "cdegu", "deg"),
    f("north_winner", "u8", "count"),
    f("gps_outcome", "u8", "count"), f("gps_mahalanobis", "f64", "count"),
    f("gps_outlier_sigma", "f64", "count"), f("gps_fused", "u8", "bool"),
)

object Schema {
    const val PAGE = 65536

    fun official(pageSize: Int = PAGE): Header = header(pageSize, officialRecords())

    fun track(pageSize: Int = PAGE): Header = header(pageSize, trackRecords())

    fun officialRecords(): List<RecordDef> = walkKinds().map { RecordDef(it.wire, it.code, it.schemaFields(), it.layout) }

    fun trackRecords(): List<RecordDef> = trackKinds().map { RecordDef(it.wire, it.code, it.schemaFields(), "fixed") }
}

sealed class WalkKind(val wire: String, val code: Int, val layout: String) {
    data object Run : WalkKind("run", 1, "omit")
    data object Level : WalkKind("level", 2, "omit")
    data object Scan : WalkKind("scan", 5, "fixed")
    data object Association : WalkKind("association", 7, "omit")
    data object UwbState : WalkKind("uwb_state", 8, "omit")
    data object Mark : WalkKind("mark", 9, "omit")
    data object BleState : WalkKind("ble_state", 12, "omit")

    fun schemaFields(): List<Field> = when (this) {
        Run -> (RUN_HEAD + RUN_BODY + RUN_RADIO + RUN_FILE).map { stored(it) }.map { field ->
            if (field.name == "association") obj("association", ASSOC_FILE.filter { it.name != "segment_id" }) else field
        }
        Level -> FILE_HEAD + LEVEL_FILE
        Scan -> SCAN_FILE
        Association -> FILE_HEAD + ASSOC_FILE
        UwbState -> FILE_HEAD + f("uwb_ranging", "u8", "bool")
        Mark -> FILE_HEAD + MARK_FILE
        BleState -> FILE_HEAD + listOf(f("reason", "text", "text"), f("error", "i32", "count"))
    }
}

fun walkKinds(): List<WalkKind> = listOf(
    WalkKind.Run, WalkKind.Level, WalkKind.Scan, WalkKind.Association, WalkKind.UwbState, WalkKind.Mark,
    WalkKind.BleState,
)

fun encodeWalkKind(kind: WalkKind): List<Field> = kind.schemaFields()

sealed class TrackKind(val wire: String, val code: Int) {
    data object Position : TrackKind("position", 1)
    data object Steps : TrackKind("steps", 2)
    data object Heading : TrackKind("heading", 3)
    data object Baro : TrackKind("baro", 4)
    data object Gnss : TrackKind("gnss", 5)
    data object Uwb : TrackKind("uwb", 6)
    data object UwbRange : TrackKind("uwb_range", 7)
    data object UwbModule : TrackKind("uwb_module", 8)
    data object Stop : TrackKind("stop", 9)
    data object TriInput : TrackKind("tri_input", 10)
    data object TriSolution : TrackKind("tri_solution", 11)

    fun schemaFields(): List<Field> = when (this) {
        Position -> TRACK_HEAD + POSE_CM + listOf(
            f("uncertainty", "cmu", "m"), f("tracking", "u8", "count"), f("failure", "u8", "count"),
        )
        Steps -> TRACK_HEAD + listOf(
            f("x", "cm", "m"), f("y", "cm", "m"), f("heading", "cdeg", "deg"),
            f("flags", "u16", "count"), f("err", "cmu", "m"), f("raw", "i32", "count"),
        )
        Heading -> TRACK_HEAD + listOf(
            f("heading", "cdeg", "deg"), f("err", "cdegu", "deg"), f("field", "ut", "ut"), f("declination", "cdeg", "deg"),
        )
        Baro -> TRACK_HEAD + f("pressure", "hpa", "hpa")
        Gnss -> TRACK_HEAD + listOf(
            f("time_nanos", "ns", "ns"), f("full_bias_nanos", "ns", "ns"), f("bias", "ps", "ps"), f("leap_s", "i8", "s"),
            listObj("sats", SAT_FILE), f("age", "dt", "ms"), f("payload", "blob", "hex"), f("gga", "u8", "count"),
            f("error", "text", "text"), obj("fix", GNSS_FIX),
        )
        Uwb -> TRACK_HEAD + listOf(
            f("address", "b8", "hex"), f("distance", "cmu", "m"), f("accuracy", "cmu", "m"),
            f("azimuth", "cdeg", "deg"), f("elevation", "cdeg", "deg"),
            f("azimuth_err", "cdegu", "deg"), f("elevation_err", "cdegu", "deg"),
            f("heading", "cdeg", "deg"),
            f("qx", "q", "count"), f("qy", "q", "count"), f("qz", "q", "count"), f("qw", "q", "count"),
            f("rssi", "rssi", "dbm"),
        )
        UwbRange -> TRACK_HEAD + listOf(
            f("address", "b2", "hex"), f("distance", "cmu", "m"), f("db", "i8", "dbm"), f("role", "u8", "count"),
            f("slot", "u8", "count"), f("qual", "u8", "count"), f("buffered", "u8", "bool"), f("stale", "u8", "bool"),
            f("set_id", "text", "text"), f("raw", "text", "text"),
        )
        UwbModule -> TRACK_HEAD + listOf(
            f("phase", "text", "text"), f("result", "text", "text"), f("serial", "text", "text"),
            f("version", "text", "text"), f("fields_read", "text", "text"), f("fields_written", "text", "text"),
            f("read_back", "text", "text"), f("read_back_reason", "text", "text"), f("set_id", "text", "text"),
            f("profile_saved", "u8", "bool"), f("needs_restore", "u8", "bool"),
        )
        Stop -> TRACK_HEAD + listOf(
            f("lat", "ll", "deg"), f("lon", "ll", "deg"), f("alt", "cm", "m"),
            f("x", "cm", "m"), f("y", "cm", "m"), f("z", "cm", "m"),
            f("err_east", "cmu", "m"), f("err_north", "cmu", "m"), f("err_up", "cmu", "m"), f("err_horizontal", "cmu", "m"),
            f("source", "u8", "count"), ints("inputs"), f("t0", "dt", "ms"), f("t1", "dt", "ms"), f("n", "u16", "count"),
            f("stddev_east", "cmu", "m"), f("stddev_north", "cmu", "m"), f("stddev_up", "cmu", "m"),
            f("stddev_horizontal", "cmu", "m"),
            f("claimed_east", "cmu", "m"), f("claimed_north", "cmu", "m"), f("claimed_up", "cmu", "m"),
            f("claimed_horizontal", "cmu", "m"),
            f("method", "u8", "count"), f("corr_time", "dt", "ms"), f("rho", "milli", "count"), f("n_eff", "centi", "count"),
            listObj("outliers", STOP_OUT),
        )
        TriInput -> TRACK_HEAD + listOf(
            f("scan_seq", "i32", "count"),
            listObj("rtt", TRI_RTT_ITEM),
            listObj("uwb", TRI_UWB_ITEM),
            listObj("modules", TRI_MODULE_ITEM),
        )
        TriSolution -> TRACK_HEAD + listOf(
            listObj("solutions", TRI_SOL_ITEM),
        )
    }
}

fun trackKinds(): List<TrackKind> = listOf(
    TrackKind.Position, TrackKind.Steps, TrackKind.Heading, TrackKind.Baro, TrackKind.Gnss,
    TrackKind.Uwb, TrackKind.UwbRange, TrackKind.UwbModule, TrackKind.Stop,
    TrackKind.TriInput, TrackKind.TriSolution,
)

fun encodeTrackKind(kind: TrackKind): List<Field> = kind.schemaFields()

@Suppress("UNUSED_PARAMETER")
fun header(pageSize: Int, records: List<RecordDef>): Header {
    val body = StringBuilder()
    body.append("WALK 2\n")
    body.append("byte_order little-endian\n")
    body.append("endian little\n")
    body.append("length_counts payload_bytes\n")
    body.append("frame u32le length, u16le type, payload[length]\n")
    body.append("end_offset dual_slot u64le end, u32le generation; two 12-byte slots (24 bytes total); single-writer write order (end then generation); the higher non-zero generation wins\n")
    body.append("end_slots begin immediately after the header text\n")
    body.append("presence bitmap little-endian on an omit record; a fixed record stores every field and an unknown number is the sentinel\n")
    body.append("compact u8 u16 u32 u64 i8 i16 i32 i64 f32 f64\n")
    body.append("bytes u32le count then octets\n")
    body.append("list u32le count then items\n")
    body.append("unknown_record skip by frame length\n")
    body.append("reserved_slot kind u16 link u32 cap u32; two banks; each bank u32le len, octets[cap], u32le score, u32le generation; generation 0 is empty; the higher valid generation and score is the best payload\n")
    body.append("bssid 6 octets\n")
    body.append("ssid fixed ssid32: u8 length (0-32, 255 omitted) then 32 zero-padded UTF-8 bytes\n")
    body.append("rssi i8 dBm\n")
    body.append("channel u8\n")
    body.append("band 2 bits: 0=2.4 1=5 2=6; bit 2 marks a frequency escape\n")
    body.append("width u8 code: 0=unknown 1=20 2=40+ 3=40- 4=80 5=160 6=80+80 7=320-1 8=320-2 9=5 10=10 11-15=1,2,4,8,16 16-21=60 GHz widths 22-254=reserved 255=u32le width_khz; code 6 then seg2 u8\n")
    body.append("gen u8 code: 0=unknown 1=legacy 2=11n 3=11ac 4=11ax 5=11ad 6=11be\n")
    body.append("escape three u32le kHz values freq, centre0, centre1; 0 means none; 5935 is 6 GHz channel 2; 5960 and 60 GHz escape\n")
    body.append("capabilities u16 length then octets; 65535 means omitted; stored in full\n")
    body.append("ies u32 count then id u16, body length u16, body octets; 4294967295 means omitted; stored in full\n")
    body.append("rtt on the bssid is inside the range blank when ranging is set\n")
    body.append("range_blank each heard bssid stores a 15 byte rtt slot and a 16 byte uwb slot; an unheard band has no bssid\n")
    body.append("rest variable list after the bssids; a phone entry names the hello hash, a module entry names the module, and ble and nan sit here when they belong to no heard bssid\n")
    body.append("segment_block type 31, u32le segment id then six entries of 60, 7, 18, 20, 32, 32 bytes (gps, direction, steps, bridge, anchor, calculated), 173 bytes, updated in place; an unknown number is the sentinel and a stored 0 is a real zero; the bridge stays unknown\n")
    body.append("bssid_tail presence bitmap of the bssid fields that are not in the compact prefix\n")
    for (rec in records) {
        body.append("record ").append(rec.name).append(' ').append(rec.code).append(' ').append(rec.layout)
        for (field in rec.fields) {
            body.append(' ')
            writeField(body, field)
        }
        body.append('\n')
    }
    body.append("END-HEADER\n")
    for (rec in records) {
        val names = rec.fields.map { it.name }
        val dup = names.groupingBy { it }.eachCount().filter { it.value > 1 }
        if (dup.isNotEmpty()) error("duplicate fields in " + rec.name + " " + dup)
    }
    return parseHeader(body.toString())
}

private fun writeField(out: StringBuilder, field: Field) {
    when (field.type) {
        "object" -> {
            out.append(field.name).append(" object (")
            field.kids.forEachIndexed { i, kid ->
                if (i > 0) out.append(' ')
                writeField(out, kid)
            }
            out.append(')')
        }
        "list" -> {
            if (field.unit == "object") {
                out.append(field.name).append(" list object (")
                field.kids.forEachIndexed { i, kid ->
                    if (i > 0) out.append(' ')
                    writeField(out, kid)
                }
                out.append(')')
            } else {
                val item = field.kids.single()
                out.append(field.name).append(" list ").append(item.type).append(' ').append(item.unit)
            }
        }
        else -> out.append(field.name).append(' ').append(field.type).append(' ').append(field.unit)
    }
}

fun parseHeader(text: String): Header {
    val lines = text.split('\n')
    val first = lines.firstOrNull().orEmpty()
    if (first != "WALK 2") error("missing WALK 2")
    val version = 1
    val framed = true
    var pageSize = 0
    var usedOffset = 0
    var pagesBegin = 0
    val records = ArrayList<RecordDef>()
    var ended = false
    for (line in lines.drop(1)) {
        if (line.isEmpty()) continue
        if (line == "END-HEADER") {
            ended = true
            break
        }
        val tokens = tokenize(line)
        when (tokens.firstOrNull()) {
            "endian" -> if (tokens.getOrNull(1) != "little") error("endian")
            "page_size" -> pageSize = tokens[1].toInt()
            "page_used_offset" -> usedOffset = tokens[1].toInt()
            "page_used_type" -> if (tokens[1] != "u32") error("page_used_type")
            "pages_begin" -> pagesBegin = tokens[1].toInt()
            "frame", "bytes_len", "list_count", "presence",
            "byte_order", "length_counts", "end_offset", "end_slots",
            "compact", "bytes", "list", "unknown_record", "bssid", "ssid", "rssi",
            "channel", "band", "width", "escape", "capabilities", "ies", "rtt", "bssid_tail",
            "reserved_slot", "range_blank", "rest", "segment_block",
            -> Unit
            "record" -> {
                val name = tokens[1]
                val code = tokens[2].toInt()
                val layout = if (tokens.getOrNull(3) == "fixed" || tokens.getOrNull(3) == "omit") tokens[3] else "omit"
                val start = if (layout == tokens.getOrNull(3)) 4 else 3
                val (fields, _) = parseFields(tokens, start)
                records += RecordDef(name, code, fields, layout)
            }
            else -> error("header line " + line.take(40))
        }
    }
    if (!ended) error("missing END-HEADER")
    val stored = text.substringBefore("END-HEADER\n") + "END-HEADER\n"
    if (framed && pagesBegin <= 0) pagesBegin = stored.toByteArray(Charsets.UTF_8).size
    if (!framed && (pageSize <= 0 || pagesBegin <= 0)) error("page header")
    return Header(version, pageSize, usedOffset, pagesBegin, records, stored)
}

private fun tokenize(line: String): List<String> {
    val out = ArrayList<String>()
    val cur = StringBuilder()
    var depth = 0
    for (ch in line) {
        when (ch) {
            '(' -> {
                depth++
                cur.append(ch)
            }
            ')' -> {
                depth--
                cur.append(ch)
            }
            else -> {
                if (ch.isWhitespace() && depth == 0) {
                    if (cur.isNotEmpty()) {
                        out += cur.toString()
                        cur.clear()
                    }
                } else {
                    cur.append(ch)
                }
            }
        }
    }
    if (cur.isNotEmpty()) out += cur.toString()
    return out
}

private fun parseFields(tokens: List<String>, start: Int): Pair<List<Field>, Int> {
    var i = start
    val fields = ArrayList<Field>()
    while (i < tokens.size) {
        val name = tokens[i]
        if (name == ")" || name.startsWith(")")) break
        val kind = tokens[i + 1]
        when (kind) {
            "list" -> {
                val elem = tokens[i + 2]
                if (elem == "object") {
                    val body = unwrap(tokens[i + 3])
                    fields += Field(name, "list", "object", parseFields(tokenize(body), 0).first)
                    i += 4
                } else {
                    val unit = tokens[i + 3]
                    fields += Field(name, "list", unit, listOf(Field("item", elem, unit)))
                    i += 4
                }
            }
            "object" -> {
                val body = unwrap(tokens[i + 2])
                fields += Field(name, "object", "object", parseFields(tokenize(body), 0).first)
                i += 3
            }
            else -> {
                fields += Field(name, kind, tokens[i + 2])
                i += 3
            }
        }
    }
    return fields to i
}

private fun unwrap(token: String): String {
    var s = token.trim()
    if (s.startsWith("(")) s = s.substring(1)
    if (s.endsWith(")")) s = s.substring(0, s.length - 1)
    return s
}
