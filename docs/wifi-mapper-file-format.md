# Wi-Fi Mapper file format

Developer notes. This file stays English. It is not a translation source and it is not a user manual.

A missing value is an omitted key. The file has no JSON null. A real zero is stored as `0`. A bit that is clear is stored as `false`.

## App files

A recorded walk is `filesDir/runs/<run id>.jsonl`. Each line is one JSON object. `filesDir/imports/` holds imported walks under a new file name, `.jsonl` or `.json`, in the same line format. `filesDir/imports/names.json` is one object whose keys are those stored file names and whose values are display names.

`filesDir/levels.json` is an array. Each object has `id` and, when the level was given a name, `label`.

A floor-plan image is `filesDir/floorplans/<level>.img`. A floor-plan image is not inside the walk file. The matching `filesDir/floorplans/<level>.json` has `tx`, `ty`, `radians`, `scale`, `hidden`, `pins`, and `source_run` when the floor was saved from a walk's own picture. `source_run` is that walk's run id. It is omitted when the pins were saved from a venue similarity. The pins are in the level frame. Each pin has `x` and `y`. Characters in the level id outside `A-Za-z0-9._-` are replaced with `_` in those two file names.

Each venue file is one JSON object at `filesDir/venue/<id>.json`, named by its own `id`, not by the level id. A level may have many files. The object has `id`, `level`, `name`, `saved_ms`, `source`, and the arrays `ssids`, `radios`, `gps`, and `ble`. `origin_id` is the incoming `id` when an import stored a new `id` because that `id` was already on the phone. The file is not inside the walk and not inside `floorplans/`. Characters in the id outside `A-Za-z0-9._-` are replaced with `_`. `ssids` is the marked names. A positioned `radios` entry has `bssid`, `members`, `ssids`, `x`, `y`, `radius_m`, `estimate`, and `source_run`. `estimate` false is a surveyed pin. `estimate` true is a saved estimate. A radio with a real BSSID and with `x`, `y`, and `radius_m` all omitted is kept, and `estimate` is omitted on that row. It is known and not placed. It is not an anchor and it is not drawn. A row with some but not all of `x`, `y`, and `radius_m` is skipped. Each `gps` entry is one fresh satellite fix and has `time_ms`, `lat`, `lon`, `accuracy_m`, `x`, and `y`. The same `time_ms` is stored once. Each `ble` entry has `address`, plus `x` and `y` only when both are finite. A venue `ble` entry with no position is not an anchor. It is not drawn and a fit does not use it. `buildVenue` does not create `ble` entries and does not invent an unpositioned radio. Saving the building writes the built radios and ssids into the selected file and keeps that file's `ble` list. It keeps an unpositioned radio whose BSSID the new build did not write with a position, and drops it when the build writes that BSSID with a position. Saving this file does not write `map_x`, `map_y`, or any other key into a walk.

These are preference files, not walk lines:

- `walk_settings` stores `scan_timeout_ms`, `rtt_timeout_ms`, `pause_ms`, `ble_window_ms`, `gps`, `steps`, `arcore`, `ble_record`, `gps_anchor_m`, `step_drift_m`, `move_notice_m`, `arcore_scale_min`, `arcore_scale_max`, `gps_pair_factor`, `direction_disagree_deg`, `outlier_sigma`, `venue_max_m`, `rtt_max_stddev_m`, `rtt_min_successes`, `rtt_max_m`, `fit_strong_m`, `fit_weak_m`, `uwb_max_error_m`, `uwb_min_count`, `uwb_off_axis_deg`, `uwb_angle_weight`, `rssi_min_aps`, `rssi_min_dbm`, `rssi_agree_db`, `green_dbm`, `yellow_dbm`, `orange_dbm`, `contention_floor_dbm`, `contention_margin_db`, `contention_tint`, `hidden_ssids`, `hidden_bssids`, `at_ap_confirm`, `at_ap_ssid_filter`, `at_ap_bands`, `rtt_at_ap_m`, `at_ap_move_m`, `lldp_listen`, `lldp_timeout_ms`, `ntrip_host`, `ntrip_port`, `ntrip_mount`, `ntrip_interval_ms`, and `ntrip_min_interval_ms`. `at_ap_confirm`, `at_ap_ssid_filter`, and `lldp_listen` default on. `at_ap_bands` defaults to `2.4,5,6`. `rtt_at_ap_m` defaults to 8. `at_ap_move_m` defaults to 2. `lldp_timeout_ms` defaults to 10000. `step_drift_m` defaults to 10. `move_notice_m` defaults to 2. `arcore_scale_min` defaults to 0.9 and `arcore_scale_max` defaults to 1.1. `gps_pair_factor` defaults to 3. `direction_disagree_deg` defaults to 20. `outlier_sigma` defaults to 3. `venue_max_m` defaults to 100. `rtt_max_stddev_m` defaults to 2. `rtt_min_successes` defaults to 1. `rtt_max_m` defaults to 25. `fit_strong_m` defaults to 5. `fit_weak_m` defaults to 15. `uwb_max_error_m` defaults to 1. `uwb_min_count` defaults to 3. `uwb_off_axis_deg` defaults to 60. `uwb_angle_weight` defaults to 1. `rssi_min_aps` defaults to 4. `rssi_min_dbm` defaults to −82. `rssi_agree_db` defaults to 10. It is how far steps may run, in meters, after the last camera or in-threshold GPS fix before steps stop being a good position. A missing `gps`, `steps`, or `arcore` value follows the phone. A missing `ble_record` is on when the picked venue file's `ble` list has a MAC, and off when that list is empty or none is picked. A stored true or false wins on every level. `ble_window_ms` is the Bluetooth batch window. The choices are 1, 2, 5, and 10 seconds. The default is 1000 ms. `ntrip_port` defaults to 2101. `ntrip_interval_ms` defaults to 180000. `ntrip_min_interval_ms` defaults to 60000. An empty `ntrip_host` means no fetch. The password is not in the walk file.
- `ntrip_credentials` stores `ntrip_username` and `ntrip_password`. It is excluded from backup. A value still in `walk_settings` is copied once and then removed. Host, port, and mount stay in `walk_settings`.
- `walk_library` stores `tree` and `hidden`.
- `device_id` stores `id`, written once. `device_id` is excluded from backup.
- `tips` stores `tip_record` as `STATE|time|token`.

Sharing writes a temporary copy of the same walk bytes, or a zip of those files, under `cacheDir/share`. That copy is not another format.

## Walk lines

`Store` appends `run`, `level`, `position`, `gnss`, `rtcm`, `gps`, `anchor`, `placement`, `scan`, `scan_attempt`, `association`, `rtt`, `uwb`, `uwb_state`, `mark`, `lldp`, `ble`, and `ble_state`. There is no end line. A torn last line is skipped. Earlier lines still load. A `placement` line is derived. Raw samples are unchanged: `tx`, `tz`, step `x` and `y`, and `heading` stay as recorded.

`RecordedLine.toJson` writes `v`, `seq`, `type`, `device`, `run`, `level`, `utc_ms`, and `mono_us` on every line. Schema `v` stays 1. `gps_utc_offset_s` is written when the clocks have a GPS-UTC offset.

The user is never asked to type a MAC. A root read of the interface that holds the current Wi-Fi address stores `wifi_iface` and, when that read shows the address in use, `wifi_mac` and `wifi_mac_source`. A factory-only sysfs address is `wifi_mac_factory` and is not copied into `wifi_mac`. The address `02:00:00:00:00:00`, a missing `su`, or a failed read omits `wifi_mac` and sets `wifi_mac_unavailable` true. `dhcp_hostname` is option 12 or option 81 from the DHCP request when that capture has one. It is not copied from `device_label`. An ACK that lacks those options does not clear `dhcp_hostname` and does not set `dhcp_hostname_unavailable`. When the request has neither, or no capture exists, `dhcp_hostname` is omitted and `dhcp_hostname_unavailable` is true. `net_hostname` is stored when a root read can see the kernel hostname. `NETWORK_PROVIDER` and fused location are not written. There is no end line. A torn last line is skipped.

An older `rtt` line may still carry `scan_seq`, the `seq` of the scan in that same source file. An older `lldp` line may still carry `mark_seq`, the `seq` of the mark in that same source file. A reader still loads `scan_seq`, `mark_seq`, and a `ble` array inside an old snapshot. A combined file keeps those numbers, sets `source_run` to the original run id, and sets `run` to the new id. A join on `seq` alone can still hit the wrong source in a combined file that contains those old keys.

`map_x` and `map_y` are written on a combined file for a positioned record. `map_azimuth_deg` is written only on a combined UWB line that has a map direction. A recorded walk does not gain those from alignment. `RecordedLine.toJson` also emits `source_run`, `map_x`, and `map_y` when those fields are already set.

### `run`

`RunInfo.write` adds, when set: `sdk`, `model`, `manufacturer`, `wifi`, `wifi_6ghz`, `rtt`, `uwb`, `ble_scan`, `gnss_measurements`, `barometer`, `step_counter`, `rotation_vector`, `arcore`, `location_services`, `device_label`, `version_name`, `automatic_time`, `scan_timeout_ms`, `rtt_timeout_ms`, `pause_ms`, `ble_window_ms`, `ble_extended`, `gps_off`, `arcore_off`, `steps_off`, `uwb_ranging`, `ble_record`, `ble_allow`, `ble_reason`, `step_drift_m`, `move_notice_m`, `arcore_scale_min`, `arcore_scale_max`, `gps_pair_factor`, `direction_disagree_deg`, `outlier_sigma`, `venue_max_m`, `rtt_max_stddev_m`, `rtt_min_successes`, `rtt_max_m`, `fit_strong_m`, `fit_weak_m`, `uwb_max_error_m`, `uwb_min_count`, `uwb_off_axis_deg`, `uwb_angle_weight`, `rssi_min_aps`, `rssi_min_dbm`, `rssi_agree_db`, `wifi_iface`, `wifi_mac`, `wifi_mac_source`, `wifi_mac_factory`, `wifi_mac_unavailable`, `dhcp_hostname`, `dhcp_hostname_unavailable`, `net_hostname`, `scan_throttle`, `scan_throttle_toggle`, `checks`, `at_ap_confirm`, `at_ap_ssid_filter`, `at_ap_bands`, `rtt_at_ap_m`, `at_ap_move_m`, `lldp_listen`, `lldp_timeout_ms`, `ntrip_host`, `ntrip_mount`, `ntrip_interval_ms`, `ntrip_min_interval_ms`, `venue_id`, `venue_name`, `venue_saved_ms`, `venue_source`, and `venue_none`. `ntrip_host` and `ntrip_mount` are written when set. The username and the password are not on this line. On API 30 and newer, `scan_throttle` is true or false. Below API 30, `scan_throttle` is omitted and `scan_throttle_toggle` is false. `checks` holds `location_permission`, `camera_permission`, `bluetooth_permission`, `nearby_wifi_permission`, `activity_recognition`, `location_services`, `wifi_on`, `bluetooth_on`, and `battery_unrestricted`, each true or false. `nearby_wifi_permission` is false only on API 33 or newer when nearby Wi-Fi devices are denied, and true on older SDKs. `activity_recognition` is false only on API 29 or newer when activity recognition is denied, and true on older SDKs. `arcore_installed` is in `checks` unless ARCore availability was a transient unknown at start. `arcore_installed` is false when ARCore is not installed, including an unsupported device. `scan_throttle` stays its own key. `step_drift_m` is the walk setting for that run. The default is 10. `move_notice_m`, `arcore_scale_min`, `arcore_scale_max`, `gps_pair_factor`, and `direction_disagree_deg` are the walk settings at start. Defaults are 2, 0.9, 1.1, 3, and 20. `gps_off`, `arcore_off`, and `steps_off` are written only as `true`. `ble_window_ms` is the batch window used for that run. `ble_extended` is true when extended advertising was supported, and false when the adapter answered that it was not. `ble_record` is `true` or `false`, the value at start. When `ble_record` is `true`, `ble_allow` is the filter in use at start. An empty array means the list was empty and the walk did not scan. `ble_reason` is `no_list` when `ble_record` is true and `ble_allow` is empty. `ble_reason` is omitted when `ble_record` is false or `ble_allow` has a MAC. When `ble_record` is `false`, `ble_allow` is omitted. A mid-run toggle does not rewrite this line. A chosen venue file writes `venue_id`, `venue_name`, `venue_saved_ms`, and `venue_source`, and omits `venue_none`. None writes `venue_none` true and omits those four. The run line is not rewritten when the level changes. The line may include an `association` object.

### `level`

`level_label` when the catalog has a name for this level. A level line stores `ble_record`. While recording is on it carries that level's `ble_allow`, the filter in use. An empty array means the list was empty and the walk did not scan. `ble_reason` is `no_list` when recording is on and that array is empty. `ble_reason` is omitted when recording is off or `ble_allow` has a MAC. When recording is off, `ble_allow` is omitted. A level line records the venue choice for the level being entered. A chosen file writes `venue_id`, `venue_name`, `venue_saved_ms`, and `venue_source`, and omits `venue_none`. None writes `venue_none` true and omits those four. The first fresh fix of that level also writes `gps_origin_lat` and `gps_origin_lon` on a level line. Later fixes on that level do not move the origin. A later level line for that level repeats the same origin. Omitted keys mean no stored origin. The run line is not rewritten.

### `position`

A location snapshot written while the run is open. The snapshot uses a 2 second source age. It carries `baro` when there is a reading. It does not carry `gnss`, `ble`, `uwb`, or `nan`. A position line still omits `gnss`. `heading` is magnetic radians, clockwise from north, the same value steps integrate. It is never heading plus declination. `heading_frame` is `magnetic`. `heading_accuracy_rad` is present when the rotation vector reports one. `declination_deg`, `declination_lat`, `declination_lon`, `declination_alt_m`, and `declination_time_ms` are present when the line has a fresh GPS fix and come from `GeomagneticField`. With no fresh fix those keys are omitted. Declination is not written into `heading` or into step `x` or `y`. `good_source` is `arcore` while that pose is `TRACKING`, otherwise `steps` while `step_drift_m` is within the run's `step_drift_m` setting, otherwise `gps` while accuracy is within `gps_anchor_m` and the fix is fresh, otherwise omitted. The first match wins. `step_drift_m` on this line is the step distance since the previous `arcore` or in-threshold `gps` good position. Step distances are unscaled 0.75 m estimates. `gps_east_m` and `gps_north_m` are present whenever the line has a fresh fix, including when `good_source` is the camera or steps. +x is east and +y is north from the first fresh fix of that level in the run. They do not change step `x`/`y` or ARCore `tx`/`tz`. A bracket wider than 2 seconds is not a place.

### `gnss`

One epoch, written when the measurement callback is registered (`gnss_measurements` true on the run line). When the platform refuses that callback, `gnss_measurements` is false and no `gnss` lines are written. A registered callback writes at most one `gnss` line per second, for the latest epoch in that second. The line keeps the `gnss` object. A position line still omits `gnss`.

### `rtcm`

One RTCM message from one correction set. The fetch connects, takes one set, and disconnects. Keys: `received_ms`, `age_ms`, `payload_hex`, and `gga`. `age_ms` is receipt minus the message epoch. A message with no epoch omits `age_ms`. `gga` is `gps` when the request sent one sentence from the current fix, and `none` when no fix was available. A refusal or a connection error is one `rtcm` line with `error` set to the status or the exception name, and no payload. The password is not in the walk file, including on an error line. An offline phone writes no error line.

### `gps`

A code-differential fix computed from the latest `gnss` epoch and a stored correction that share GPS satellites, while the correction's age is within the current interval. `source` is `differential`. `accuracy_m` is the larger of the solution sigma and a term that grows with the correction's age. The live fix is code differential. It is a normal GPS constraint. The Android fix is still recorded. Fewer than four corrected satellites, or a correction that does not parse, writes no differential fix. The `rtcm` bytes are still stored. A differential fix the solver rejects stays in the file.

### `anchor`

One line when an ARCore generation enters `TRACKING`, including after a loss. A later generation gets its own line. Keys: `generation`, `heading`, `heading_frame`, `source`, `field_ut` and `field_spread_rad` when known, and `heading_accuracy_rad` when known. `field_ut` is the magnetometer magnitude when the anchor is written. `field_spread_rad` is the heading spread at that time. A later sample does not rewrite them. An omitted `field_ut` is an older anchor. `heading_frame` is `magnetic`. The walk's first anchor has `source` `start`. A later generation has `source` `magnetic`. The anchor does not rotate the step path or the ARCore pose. Poses are not rewritten into north. Schema `v` stays 1.

### `placement`

A derived transform for one stretch. The stretch is the source run, the level, and `frame` (`ar:<generation>`, `steps`, or `gps`). Older `placement` lines stay. The latest `version` for that stretch is the one drawn. Schema `v` stays 1. Raw samples are unchanged.

Keys: `version`, `frame`, `grade`, `tx`, `ty`, `scale`, and `seqs`. `seqs` lists the constraint sequence numbers. `yaw_rad` is present only when the chosen direction is not the raw compass anchor. `residual_m` is present when the fit used two or more constraints. `rejected_scale` is a solved ARCore scale outside `arcore_scale_min` to `arcore_scale_max`; the drawn `scale` stays 1. `field_ut` is the magnetometer magnitude from that stretch's anchor. `heading_spread_rad` is the spread of headings on the stretch. A stop average also stores `fix_count`, `span_ms`, `spread_m`, and `accuracy_m`. `accuracy_m` is the larger of the mean reported accuracy and `spread_m`. `rejected_seq` lists a GPS fix or surveyed point left out of the fit. Each entry has `seq` and `residual_m`. `reason` on that entry is `far_from_walk`, `unknown_floor`, or `zero` when the fit rejected a surveyed radio. An omitted `reason` is the old reading. `into` is `venue` or `walk`. An omitted `into` is read as `walk`. New lines write `into`. `nodes` lists an RTT responder or UWB node solved from strong and solid stretches. Each entry has `x`, `y`, and `offset_m`, plus `bssid` or `address`. `rssi_offset_db` is the per-phone RSSI offset when the lines contain two device ids. `near_label` is the hint name when an unplaced stretch has an RSSI overlap. Schema `v` stays 1.

`grade` is `unplaced`, `weak`, `strong`, or `solid`. A weak grade stays weak. Two weak chains that agree stay weak. An unplaced stretch is not drawn. `bridge` is written only as `true` on a weak step link between two stretches. A dashed path is that bridge. A weak grade that is not a bridge is drawn solid. The compass is rejected only by the quality rule: two or more agreeing non-compass directions, or one reading whose quality is at least twice the compass. Direction readings that share a constraint count as one direction. A field outside 25–65 µT does not by itself reject the compass. An undecided conflict keeps the lower grade and omits `yaw_rad`. `compass_rejected` is written only as `true`, with `reject_reason` `two_directions` or `quality`.

### `scan`

`bssids`, a location snapshot, an `association` object, `cached` (only `true`), `results_updated`, `requested_us`, and `level_prompt` (only `true`, while the level prompt is unanswered). `requested_us` is the elapsed-realtime microseconds of the accepted `startScan`. The arrival snapshot is still stored. A new scan does not carry a `ble` array. A snapshot that already has `ble` still parses.

### `scan_attempt`

`outcome`, `throttled`, and an `association` object. A timeout also writes `scan_timeout_ms` and `requested_us`. A refused attempt omits `requested_us`.

### `association`

The `association` object for the sample taken when the facts changed. When the phone is already associated, or after an at-AP join that was already going to happen, that object also carries `ptr`, `ptr_outcome`, `ptr_reason`, `domains`, `dhcp_outcome`, `dhcp`, `dhcp_hostname`, and `dhcp_hostname_unavailable`. This does not start a join. Schema `v` stays 1.

### `rtt`

`bssid`, `rtt`, and a location snapshot. `utc_ms` is the callback time. `mono_us` is the ranging time when the result has one, and the snapshot is the trail position at that time. Otherwise `mono_us` is the callback time and the snapshot is the current one. If the trail has no bracket at that time, the snapshot is the arrival snapshot of the scan that started that ranging. The line omits `scan_seq`. A reader still loads `scan_seq` when an older line has it, and that key is used only when the line has no placeable snapshot. A fail, a timeout, and an abandoned result are still written.

### `uwb`

The result is flat on the line: `address`, `distance_m`, `azimuth_deg`, `elevation_deg`, and `heading`. RSSI is not a field on this line. `map_azimuth_deg` is the combined-file key described above. `UwbSighting.writeResult` also emits `map_azimuth_deg` when the sighting already has a map direction. When the position trail brackets `mono_us` at write time, the line stores that snapshot. No pose is invented when the bracket is missing.

### `uwb_state`

`uwb_ranging`.

### `mark`

`mark_label`, `mark_bssid`, `lldp_chassis`, `lldp_port`, `lldp_system`, `level_prompt` (only `true`), and a location snapshot. An at-AP mark also stores `scan_seq`, `scan_age_ms`, `proposed_bssid`, `chosen_bssid`, `rank` (`rtt` when the proposal won on an in-range distance, otherwise `rssi`), `override`, `identity_method` (`beacon`, `lldp`, `rdns`, or `none`), `moved`, `candidates`, and `pos_start`. `outcome` is `got`, `timed_out`, or `not_available` when an LLDP wait was considered. `bssid_mismatch` is true or false when an LLDP frame was received, and omitted when none was. `candidates` is the rank order. Each candidate has `bssid`, `rssi`, `freq_mhz`, `band`, and, when set, `ssid`, `ap_name`, `ap_name_source`, `capabilities`, and `distance_m`. `band` is `2.4`, `5`, or `6`. `pos_start` is the position snapshot from the press. The line's own snapshot is the end position. A blank label or a redacted BSSID is omitted. This line has no `mark_seq`. When beacon and LLDP produced no name, `rdns` is the reverse-lookup name kept only when it resolves back to the same IPv4 the current association can already see for that BSSID. `rdns_outcome` is `got`, `failed`, or `not_available`. `rdns_reason` is set when `rdns_outcome` is `failed`. A forward mismatch is `rdns_reason` `forward_mismatch` and does not set `identity_method` to `rdns`. No answer is `rdns_reason` `no_answer`. No association, or a BSSID the phone cannot see, is `rdns_outcome` `not_available`. The lookup does not join.

### `lldp`

`mark_bssid`, a location snapshot, `lldp_chassis`, `lldp_port`, and `lldp_system`. The line omits `mark_seq`. An empty LLDP value writes no line. A reader still loads `mark_seq` when an older line has it. LLDP already known at the press stays on the mark. A later result for that mark copies the mark's place and `mark_bssid`. A listen can write an `lldp` line without a mark. That line sets `mark_bssid` to the associated BSSID and stores a trail snapshot. A phone that is not associated writes no listen line.

### `ble`

One `ble` line per window that has at least one advertisement. An empty window writes nothing. A normal line has no location snapshot. An advertisement enqueued during an at-AP pause stores `during_pause` true and the line stores the press snapshot so it can be drawn at that start position. Its `utc_ms` and `mono_us` are the write time. `ads` has one object per advertisement, with no dedupe. Each object has `address`, `rssi`, `adv`, and `mono_us`. `adv` is the advertising bytes, lowercase, with no separators. That `mono_us` is the advertisement timestamp in microseconds when the timestamp is positive, otherwise the enqueue time. The line does not invent a UTC time for the advert. `tx_power` and `placement` stay as the advertisement parser provides them. When the scan result reports them, the advert also has `is_connectable`, `primary_phy`, `secondary_phy`, `advertising_sid`, `scan_tx_power`, `periodic_advertising_interval`, and `data_status`. An unused phy, a missing advertising SID, and a zero periodic interval are omitted. A real zero `data_status` is stored. `is_connectable` is stored as `true` or `false`. An old single-advert `ble` line with a top-level `address` and no `ads` still parses, snapshot included. On that old line, `mono_us` is the advertisement timestamp when it is positive, and the snapshot is the trail position at that time when one exists, otherwise the current trail snapshot. A line with no `placement` still parses when it has `address` and `adv`. An old line with `placement` and no `adv` still parses. Duplicates are not collapsed. The map does not draw a normal `ble` line. A `during_pause` advertisement is drawn at the stored start position. Scan and mark snapshots do not take these sightings.

### `ble_state`

Not an advertisement. `error` is the platform scan failure code. `reason` is `screen_off` when the screen turns off during a run, and `screen_on` when it turns back on. Those screen lines are not written while recording is off. A thrown `startScan` writes `reason` `start_failed` and does not start the scan with a null filter.

## `association` object

`associated`, `ssid_unreadable` (only `true`), `ssid`, `bssid`, `rssi`, `freq_mhz`, and `addresses`. Each address has `address`, `prefix_length`, and `scope`. On a lookup, `ptr` is kept only when that name resolves back to the phone's own IPv4. `ptr_outcome` is `got`, `failed`, or `not_available`. Below API 29, `ptr_outcome` is `not_available`. `ptr_reason` is set when `ptr_outcome` is `failed`. A forward lookup that does not return that address is `ptr_reason` `forward_mismatch`. `domains` is the `LinkProperties` suffix when there is one. `dhcp_outcome` is `got`, `timed_out`, or `not_available`. A missing `su`, or a phone that is not associated, records `not_available` and starts no capture. `dhcp` lists options 12, 15, and 81 from the DHCP request and the ACK. Each entry has `side` (`request` or `ack`), `id`, `hex`, and `text` when the option decodes as text. Options other than 12, 15, and 81 are not stored. The rooted listen is UDP 67 and 68 only, in a helper started with `su`. The app opens no packet socket. The listen stops when the exchange is stored or the wait ends, and no process is left running. The password is not in the walk file.

## `bssids`

Each entry has `bssid`, `rssi`, `freq_mhz`, `heard_us`, `ssid`, `channel_width`, `center_freq0_mhz`, `center_freq1_mhz`, `standard`, `capabilities`, `chains`, `rnr`, `mbssid`, `mld`, `rtt`, `vendor`, `ies`, `ap_name`, and `ap_name_source`.

A `chains` entry has `id` and `rssi`. An `rnr` entry has `bssid`, `short_ssid`, `op_class`, `channel`, `colocated`, and `same_ssid`. An `mbssid` entry has `bssid` and `ssid`.

`vendor` is written on API 30 and newer, one entry per element id 221 and per element id 133, in beacon order. Each entry has `id` and `hex`. `hex` is the element body, lowercase, with no separators. An empty list omits `vendor`. Below API 30 `vendor` is omitted. `ies` is every information element on API 30 and newer, including 221 and 133, each with `id` and `hex`. Below API 30 `ies` is omitted. `ap_name` and `ap_name_source` are set only when a body matches a known name field. `ap_name_source` is `cisco`, `aruba`, `ruckus`, `mikrotik`, or `openwrt`. A non-match keeps the hex and omits `ap_name`. The whole beacon frame is not stored.

## `rtt` object

Used on an `rtt` line and inside a BSSID. Keys: `status`, `distance_m`, `distance_stddev_m`, `attempts`, `successes`, `11mc`, `11az`, and `responder_location`. `responder_location` is written only when both coordinates are present, and has `latitude`, `longitude`, and `altitude_m`.

## Location snapshot

`LocationSnapshot.write` puts the snapshot on the line that carries it (a `scan`, a `mark`, a `position`, an `rtt`, a `uwb`, an `lldp`, or a `ble` line). Keys: `gps_updating`, `arcore_updating`, and `steps_updating` (each only when `false`); `gps`, `network`, `fused`, `gnss`, `arcore`, `steps`, `baro`, `uwb`, `ble`, and `nan`; `heading`, `heading_frame`, `heading_accuracy_rad`, `declination_deg`, `declination_lat`, `declination_lon`, `declination_alt_m`, `declination_time_ms`, `good_source`, `step_drift_m`, `gps_east_m`, and `gps_north_m`. A `position` line omits `gnss`, `ble`, `uwb`, and `nan`. A `scan`, `mark`, or `rtt` line whose snapshot has no `good_source` stores `unplaced` true and is not drawn. No guessed point is written.

Collection writes the GPS provider fix as `gps`. It does not request `NETWORK_PROVIDER` or fused location, so a recorded line does not gain `network` or `fused`. The writer still emits those two objects when a snapshot already contains them.

A fix (`gps`, and the same shape for `network` and `fused`) has `lat`, `lon`, `accuracy_m`, `altitude_m`, `speed_mps`, `bearing_deg`, `time_ms`, `vertical_accuracy_m`, `speed_accuracy_mps`, `bearing_accuracy_deg`, and `mock`. A code-differential fix also has `source` `differential`. The live fix is code differential.

`gnss` has `time_nanos`, `full_bias_nanos`, `bias_nanos`, and one array per constellation present: `gps`, `glonass`, `galileo`, `beidou`, `qzss`, `sbas`, and `irnss`. Each satellite has `svid`, `signal_dbhz`, `pseudorange_m`, `pseudorange_rate_mps`, `received_sv_time_ns`, `received_sv_time_uncertainty_ns`, `state`, `time_offset_ns`, and `used`. When the measurement reports them, the satellite also has `adr_m`, `adr_uncertainty_m`, and `carrier_hz`.

`arcore` has `tracking`, `generation`, and `pose`. `pose` has `tx`, `ty`, `tz`, `qx`, `qy`, `qz`, and `qw`. `tracking_failure` is stored when the pose is not `TRACKING` and the platform reports a reason.

`steps` has `raw`, `heading`, `step_length_m`, `x`, and `y`. `x` is east and `y` is north. `heading` here is the same magnetic radians as the position line. `step_length_m` stays 0.75. The anchor heading does not rotate `x` or `y`.

Each entry in the snapshot's `uwb` array has `address`, `distance_m`, `rssi`, `azimuth_deg`, `elevation_deg`, `heading`, and `map_azimuth_deg`. That array is not the `uwb` line.

A BLE advertisement with an address is its own `ble` line, including one the placement parser does not recognize. An old snapshot may still carry a `ble` array, and a reader still loads that array. Each sighting has `address`, `rssi`, `tx_power`, `placement`, and `adv` when the advertisement bytes were stored. `placement` has `kind`, `uuid`, `major`, `minor`, `measured_power`, `namespace`, `instance`, `latitude`, `longitude`, `north_m`, `east_m`, `tx_power`, `floor`, `altitude_m`, `stationary`, and `precision`. `kind` is `ibeacon`, `altbeacon`, `eddystone-uid`, or `indoor`. An old line with `placement` and no `adv` still parses. A line with no `placement` still parses when it has `address` and `adv`.

Each `nan` entry has `address`, `distance_m`, and `rssi`. Collection does not add NAN sightings, so a recorded line omits `nan`. The writer emits the array when the snapshot has one.

## Frames

ARCore `tx` and `tz` stay in that session's frame. Step `x` is east and `y` is north. Neither frame is rewritten into the other.

`gps_east_m` and `gps_north_m` are meters east and north from the first fresh fix of that level. That fix's latitude and longitude are `gps_origin_lat` and `gps_origin_lon` on a level line. Later fixes on that level do not move the origin. The run line is not rewritten.

Venue `x` and `y` are meters in the venue file. A venue `gps` row is the lat/lon tie: one latitude, one longitude, and the venue `x` and `y` it marks. No row is no tie. A radio, including a radio at 0,0, is not a tie.

A placement's `tx`, `ty`, `yaw_rad`, and `scale` map the stretch into one frame. `into` `venue` means the fit used that tie. `into` `walk` means the fit stayed in the walk-local frame. A missing tie leaves GPS walk-local and does not use a surveyed radio as an absolute constraint.

`map_x` and `map_y` on a combined file are in the first walk's walk-local frame for that level. Another walk's `gps_east_m` is not copied in as if it already used that origin. The point is reprojected from its latitude and longitude through `localMeters`.

## Reading a line

An unknown key is ignored. A missing key is omitted. Schema `v` stays 1. `heading` and `heading_accuracy_rad` are radians. `azimuth_deg`, `elevation_deg`, `bearing_deg`, `declination_deg`, and `map_azimuth_deg` are degrees. `heading` is magnetic. `bearing_deg` is true north. `azimuth_deg` and `elevation_deg` are phone-relative. `utc_ms` is raw UTC milliseconds. `mono_us`, `heard_us`, and `requested_us` are elapsed-realtime microseconds. ARCore `tx` and `tz` stay in that session's frame. Step `x` is east and `y` is north. GPS stays latitude and longitude. `map_x` and `map_y` are written on a combined file. An unplaced stretch omits that level. A weak stretch is copied and stays weak. The original walks are not rewritten. A join uses `source_run` together with `seq`.
