# Wi-Fi Mapper file format

Developer notes. This file stays English. It is not a translation source and it is not a user manual.

A missing value is an omitted key. The file has no JSON null. A real zero is stored as `0`. A bit that is clear is stored as `false`.

## App files

A recorded walk is `filesDir/runs/<run id>.jsonl`. Each line is one JSON object. `filesDir/imports/` holds imported walks under a new file name, `.jsonl` or `.json`, in the same line format. `filesDir/imports/names.json` is one object whose keys are those stored file names and whose values are display names.

`filesDir/levels.json` is an array. Each object has `id` and, when the level was given a name, `label`.

A floor-plan image is `filesDir/floorplans/<level>.img`. A floor-plan image is not inside the walk file. The matching `filesDir/floorplans/<level>.json` has `tx`, `ty`, `radians`, `scale`, `hidden`, `pins`, and `source_run` when the floor was saved from a walk's own picture. `source_run` is that walk's run id. It is omitted when the pins were saved from a venue similarity. The pins are in the level frame. Each pin has `x` and `y`. Characters in the level id outside `A-Za-z0-9._-` are replaced with `_` in those two file names.

A level's marked SSIDs and saved radio positions are `filesDir/venue/<level>.json`. That file is not inside the walk and not inside `floorplans/`. Characters in the level id outside `A-Za-z0-9._-` are replaced with `_`. A missing file means no SSID is marked. `ssids` is the marked names. Each `radios` entry is one radio and has `bssid`, `members`, `ssids`, `x`, `y`, `radius_m`, `estimate`, and `source_run`. `estimate` false is a surveyed pin. `estimate` true is a saved estimate. Each `gps` entry is one fresh satellite fix and has `time_ms`, `lat`, `lon`, `accuracy_m`, `x`, and `y`. The same `time_ms` is stored once. Each `ble` entry has `address`, plus `x` and `y` only when both are finite. A venue `ble` entry with no position is not an anchor. It is not drawn and a fit does not use it. `buildVenue` does not create `ble` entries. Saving the building writes the built radios and ssids and keeps the `ble` list already in that level's file. A Wi-Fi radio row with no `x`, `y`, or `radius_m` is still skipped. Saving this file does not write `map_x`, `map_y`, or any other key into a walk.

These are preference files, not walk lines:

- `walk_settings` stores `scan_timeout_ms`, `rtt_timeout_ms`, `pause_ms`, `ble_window_ms`, `gps`, `steps`, `arcore`, `ble_record`, `gps_anchor_m`, `green_dbm`, `yellow_dbm`, `orange_dbm`, `contention_floor_dbm`, `contention_margin_db`, `contention_tint`, `hidden_ssids`, and `hidden_bssids`. A missing `gps`, `steps`, or `arcore` value follows the phone. A missing `ble_record` is on when the selected level's venue `ble` list has a MAC, and off when that list is empty. A stored true or false wins on every level. `ble_window_ms` is the Bluetooth batch window. The choices are 1, 2, 5, and 10 seconds. The default is 1000 ms.
- `walk_library` stores `tree` and `hidden`.
- `device_id` stores `id`, written once. `device_id` is excluded from backup.
- `tips` stores `tip_record` as `STATE|time|token`.

Sharing writes a temporary copy of the same walk bytes, or a zip of those files, under `cacheDir/share`. That copy is not another format.

## Walk lines

`Store` appends `run`, `level`, `position`, `scan`, `scan_attempt`, `association`, `rtt`, `uwb`, `uwb_state`, `mark`, `lldp`, `ble`, and `ble_state`. There is no end line. A torn last line is skipped. Earlier lines still load.

`RecordedLine.toJson` writes `v`, `seq`, `type`, `device`, `run`, `level`, `utc_ms`, and `mono_us` on every line. Schema `v` stays 1. `gps_utc_offset_s` is written when the clocks have a GPS-UTC offset.

The phone MAC is not stored. `NETWORK_PROVIDER` and fused location are not written. There is no end line. A torn last line is skipped.

An older `rtt` line may still carry `scan_seq`, the `seq` of the scan in that same source file. An older `lldp` line may still carry `mark_seq`, the `seq` of the mark in that same source file. A reader still loads `scan_seq`, `mark_seq`, and a `ble` array inside an old snapshot. A combined file keeps those numbers, sets `source_run` to the original run id, and sets `run` to the new id. A join on `seq` alone can still hit the wrong source in a combined file that contains those old keys.

`map_x` and `map_y` are written on a combined file for a positioned record. `map_azimuth_deg` is written only on a combined UWB line that has a map direction. A recorded walk does not gain those from alignment. `RecordedLine.toJson` also emits `source_run`, `map_x`, and `map_y` when those fields are already set.

### `run`

`RunInfo.write` adds, when set: `sdk`, `model`, `manufacturer`, `wifi`, `wifi_6ghz`, `rtt`, `uwb`, `ble_scan`, `gnss_measurements`, `barometer`, `step_counter`, `rotation_vector`, `arcore`, `location_services`, `device_label`, `version_name`, `automatic_time`, `scan_timeout_ms`, `rtt_timeout_ms`, `pause_ms`, `ble_window_ms`, `ble_extended`, `gps_off`, `arcore_off`, `steps_off`, `uwb_ranging`, `ble_record`, and `ble_allow`. `gps_off`, `arcore_off`, and `steps_off` are written only as `true`. `ble_window_ms` is the batch window used for that run. `ble_extended` is true when extended advertising was supported, and false when the adapter answered that it was not. `ble_record` is `true` or `false`, the value at start. When `ble_record` is `true`, `ble_allow` is the filter in use at start. An empty array means every heard device was recorded. When `ble_record` is `false`, `ble_allow` is omitted. A mid-run toggle does not rewrite this line. The line may include an `association` object.

### `level`

`level_label` when the catalog has a name for this level. A level line written while recording is on carries that level's `ble_allow`, the filter in use. An empty array means every heard device was recorded. When recording is off, `ble_allow` is omitted.

### `position`

A location snapshot written while the run is open. The snapshot uses a 2 second source age. It carries `baro` when there is a reading. It does not carry `gnss`, `ble`, `uwb`, or `nan`.

### `scan`

`bssids`, a location snapshot, an `association` object, `cached` (only `true`), `results_updated`, `requested_us`, and `level_prompt` (only `true`, while the level prompt is unanswered). `requested_us` is the elapsed-realtime microseconds of the accepted `startScan`. The arrival snapshot is still stored. A new scan does not carry a `ble` array. A snapshot that already has `ble` still parses.

### `scan_attempt`

`outcome`, `throttled`, and an `association` object. A timeout also writes `scan_timeout_ms` and `requested_us`. A refused attempt omits `requested_us`.

### `association`

The `association` object for the sample taken when the facts changed.

### `rtt`

`bssid`, `rtt`, and a location snapshot. `utc_ms` is the callback time. `mono_us` is the ranging time when the result has one, and the snapshot is the trail position at that time. Otherwise `mono_us` is the callback time and the snapshot is the current one. If the trail has no bracket at that time, the snapshot is the arrival snapshot of the scan that started that ranging. The line omits `scan_seq`. A reader still loads `scan_seq` when an older line has it, and that key is used only when the line has no placeable snapshot. A fail, a timeout, and an abandoned result are still written.

### `uwb`

The result is flat on the line: `address`, `distance_m`, `azimuth_deg`, `elevation_deg`, and `heading`. RSSI is not a field on this line. `map_azimuth_deg` is the combined-file key described above. `UwbSighting.writeResult` also emits `map_azimuth_deg` when the sighting already has a map direction.

### `uwb_state`

`uwb_ranging`.

### `mark`

`mark_label`, `mark_bssid`, `lldp_chassis`, `lldp_port`, `lldp_system`, `level_prompt` (only `true`), and a location snapshot. A blank label or a redacted BSSID is omitted. This line has no `mark_seq`.

### `lldp`

`mark_bssid`, a location snapshot, `lldp_chassis`, `lldp_port`, and `lldp_system`. The line omits `mark_seq`. An empty LLDP value writes no line. A reader still loads `mark_seq` when an older line has it. LLDP already known at the press stays on the mark. A later result for that mark copies the mark's place and `mark_bssid`. A listen can write an `lldp` line without a mark. That line sets `mark_bssid` to the associated BSSID and stores a trail snapshot. A phone that is not associated writes no listen line.

### `ble`

One `ble` line per window that has at least one advertisement. An empty window writes nothing. The line has no location snapshot. Its `utc_ms` and `mono_us` are the write time. `ads` has one object per advertisement, with no dedupe. Each object has `address`, `rssi`, `adv`, and `mono_us`. `adv` is the advertising bytes, lowercase, with no separators. That `mono_us` is the advertisement timestamp in microseconds when the timestamp is positive, otherwise the enqueue time. The line does not invent a UTC time for the advert. `tx_power` and `placement` stay as the advertisement parser provides them. When the scan result reports them, the advert also has `is_connectable`, `primary_phy`, `secondary_phy`, `advertising_sid`, `scan_tx_power`, `periodic_advertising_interval`, and `data_status`. An unused phy, a missing advertising SID, and a zero periodic interval are omitted. A real zero `data_status` is stored. `is_connectable` is stored as `true` or `false`. An old single-advert `ble` line with a top-level `address` and no `ads` still parses, snapshot included. On that old line, `mono_us` is the advertisement timestamp when it is positive, and the snapshot is the trail position at that time when one exists, otherwise the current trail snapshot. A line with no `placement` still parses when it has `address` and `adv`. An old line with `placement` and no `adv` still parses. Duplicates are not collapsed. The map does not draw this line. Scan and mark snapshots do not take these sightings.

### `ble_state`

Not an advertisement. `error` is the platform scan failure code. `reason` is `screen_off` when the screen turns off during a run, and `screen_on` when it turns back on. Those screen lines are not written while recording is off. A thrown `startScan` writes `reason` `start_failed` and does not start the scan with a null filter.

## `association` object

`associated`, `ssid_unreadable` (only `true`), `ssid`, `bssid`, `rssi`, `freq_mhz`, and `addresses`. Each address has `address`, `prefix_length`, and `scope`.

## `bssids`

Each entry has `bssid`, `rssi`, `freq_mhz`, `heard_us`, `ssid`, `channel_width`, `center_freq0_mhz`, `center_freq1_mhz`, `standard`, `capabilities`, `chains`, `rnr`, `mbssid`, `mld`, `rtt`, and `vendor`.

A `chains` entry has `id` and `rssi`. An `rnr` entry has `bssid`, `short_ssid`, `op_class`, `channel`, `colocated`, and `same_ssid`. An `mbssid` entry has `bssid` and `ssid`.

`vendor` is written on API 30 and newer, one entry per element id 221 and per element id 133, in beacon order. Each entry has `id` and `hex`. `hex` is the element body, lowercase, with no separators. An empty list omits `vendor`. Below API 30 the key is omitted. Other element ids are not added. The whole beacon frame is not stored.

## `rtt` object

Used on an `rtt` line and inside a BSSID. Keys: `status`, `distance_m`, `distance_stddev_m`, `attempts`, `successes`, `11mc`, `11az`, and `responder_location`. `responder_location` is written only when both coordinates are present, and has `latitude`, `longitude`, and `altitude_m`.

## Location snapshot

`LocationSnapshot.write` puts the snapshot on the line that carries it (a `scan`, a `mark`, a `position`, an `rtt`, an `lldp`, or a `ble` line). Keys: `gps_updating`, `arcore_updating`, and `steps_updating` (each only when `false`); `gps`, `network`, `fused`, `gnss`, `arcore`, `steps`, `baro`, `uwb`, `ble`, and `nan`. A `position` line omits `gnss`, `ble`, `uwb`, and `nan`.

Collection writes the GPS provider fix as `gps`. It does not request `NETWORK_PROVIDER` or fused location, so a recorded line does not gain `network` or `fused`. The writer still emits those two objects when a snapshot already contains them.

A fix (`gps`, and the same shape for `network` and `fused`) has `lat`, `lon`, `accuracy_m`, `altitude_m`, `speed_mps`, `bearing_deg`, `time_ms`, `vertical_accuracy_m`, `speed_accuracy_mps`, `bearing_accuracy_deg`, and `mock`.

`gnss` has `time_nanos`, `full_bias_nanos`, `bias_nanos`, and one array per constellation present: `gps`, `glonass`, `galileo`, `beidou`, `qzss`, `sbas`, and `irnss`. Each satellite has `svid`, `signal_dbhz`, `pseudorange_m`, `pseudorange_rate_mps`, `received_sv_time_ns`, `received_sv_time_uncertainty_ns`, `state`, `time_offset_ns`, and `used`.

`arcore` has `tracking`, `generation`, and `pose`. `pose` has `tx`, `ty`, `tz`, `qx`, `qy`, `qz`, and `qw`.

`steps` has `raw`, `heading`, `step_length_m`, `x`, and `y`.

Each entry in the snapshot's `uwb` array has `address`, `distance_m`, `rssi`, `azimuth_deg`, `elevation_deg`, `heading`, and `map_azimuth_deg`. That array is not the `uwb` line.

A BLE advertisement with an address is its own `ble` line, including one the placement parser does not recognize. An old snapshot may still carry a `ble` array, and a reader still loads that array. Each sighting has `address`, `rssi`, `tx_power`, `placement`, and `adv` when the advertisement bytes were stored. `placement` has `kind`, `uuid`, `major`, `minor`, `measured_power`, `namespace`, `instance`, `latitude`, `longitude`, `north_m`, `east_m`, `tx_power`, `floor`, `altitude_m`, `stationary`, and `precision`. `kind` is `ibeacon`, `altbeacon`, `eddystone-uid`, or `indoor`. An old line with `placement` and no `adv` still parses. A line with no `placement` still parses when it has `address` and `adv`.

Each `nan` entry has `address`, `distance_m`, and `rssi`. Collection does not add NAN sightings, so a recorded line omits `nan`. The writer emits the array when the snapshot has one.
