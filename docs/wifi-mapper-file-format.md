# Wi-Fi Mapper file format

Developer notes. This file stays English. It is not a translation source and it is not a user manual.

A missing value is an omitted key. The file has no JSON null. A real zero is stored as `0`. A bit that is clear is stored as `false`.

## App files

A recorded walk is `filesDir/runs/<run id>.jsonl`. Each line is one JSON object. `filesDir/imports/` holds imported walks under a new file name, `.jsonl` or `.json`, in the same line format. `filesDir/imports/names.json` is one object whose keys are those stored file names and whose values are display names.

`filesDir/levels.json` is an array. Each object has `id` and, when the level was given a name, `label`.

A floor-plan image is `filesDir/floorplans/<level>.img`. A floor-plan image is not inside the walk file. The matching `filesDir/floorplans/<level>.json` has `tx`, `ty`, `radians`, `scale`, `hidden`, and `pins`. Each pin has `x` and `y`. Characters in the level id outside `A-Za-z0-9._-` are replaced with `_` in those two file names.

These are preference files, not walk lines:

- `walk_settings` stores `scan_timeout_ms`, `rtt_timeout_ms`, `pause_ms`, `gps`, `steps`, `arcore`, `gps_anchor_m`, `green_dbm`, `yellow_dbm`, `orange_dbm`, `contention_floor_dbm`, `contention_margin_db`, `contention_tint`, `hidden_ssids`, and `hidden_bssids`. A missing `gps`, `steps`, or `arcore` value follows the phone.
- `walk_library` stores `tree` and `hidden`.
- `device_id` stores `id`, written once. `device_id` is excluded from backup.
- `tips` stores `tip_record` as `STATE|time|token`.

Sharing writes a temporary copy of the same walk bytes, or a zip of those files, under `cacheDir/share`. That copy is not another format.

## Walk lines

`Store` appends `run`, `level`, `scan`, `scan_attempt`, `association`, `rtt`, `uwb`, `uwb_state`, `mark`, and `lldp`. There is no end line. A torn last line is skipped. Earlier lines still load.

`RecordedLine.toJson` writes `v`, `seq`, `type`, `device`, `run`, `level`, `utc_ms`, and `mono_us` on every line. `gps_utc_offset_s` is written when the clocks have a GPS-UTC offset.

The phone MAC is not stored. `NETWORK_PROVIDER` and fused location are not written. There is no end line. A torn last line is skipped.

An `rtt` line's `scan_seq` is the `seq` of the scan in that same source file. An `lldp` line's `mark_seq` is the `seq` of the mark in that same source file. A combined file keeps those numbers, sets `source_run` to the original run id, and sets `run` to the new id. A join on `seq` alone can match the other source when two walks share a number.

`map_x` and `map_y` are written on a combined file for a positioned record. `map_azimuth_deg` is written only on a combined UWB line that has a map direction. A recorded walk does not gain those from alignment. `RecordedLine.toJson` also emits `source_run`, `map_x`, and `map_y` when those fields are already set.

### `run`

`RunInfo.write` adds, when set: `sdk`, `model`, `manufacturer`, `wifi`, `wifi_6ghz`, `rtt`, `uwb`, `ble_scan`, `gnss_measurements`, `barometer`, `step_counter`, `rotation_vector`, `arcore`, `location_services`, `device_label`, `version_name`, `automatic_time`, `scan_timeout_ms`, `rtt_timeout_ms`, `pause_ms`, `gps_off`, `arcore_off`, `steps_off`, and `uwb_ranging`. `gps_off`, `arcore_off`, and `steps_off` are written only as `true`. The line may include an `association` object.

### `level`

`level_label` when the catalog has a name for this level.

### `scan`

`bssids`, a location snapshot, an `association` object, `cached` (only `true`), `results_updated`, and `level_prompt` (only `true`, while the level prompt is unanswered).

### `scan_attempt`

`outcome`, `throttled`, and an `association` object. A timeout also writes `scan_timeout_ms`.

### `association`

The `association` object for the sample taken when the facts changed.

### `rtt`

`scan_seq`, `bssid`, and `rtt`.

### `uwb`

The result is flat on the line: `address`, `distance_m`, `azimuth_deg`, `elevation_deg`, and `heading`. RSSI is not a field on this line. `map_azimuth_deg` is the combined-file key described above. `UwbSighting.writeResult` also emits `map_azimuth_deg` when the sighting already has a map direction.

### `uwb_state`

`uwb_ranging`.

### `mark`

`mark_label`, `mark_bssid`, `lldp_chassis`, `lldp_port`, `lldp_system`, `level_prompt` (only `true`), and a location snapshot. A blank label or a redacted BSSID is omitted. This line has no `mark_seq`.

### `lldp`

`mark_seq`, `lldp_chassis`, `lldp_port`, and `lldp_system`. No location snapshot is written.

## `association` object

`associated`, `ssid_unreadable` (only `true`), `ssid`, `bssid`, `rssi`, `freq_mhz`, and `addresses`. Each address has `address`, `prefix_length`, and `scope`.

## `bssids`

Each entry has `bssid`, `rssi`, `freq_mhz`, `heard_us`, `ssid`, `channel_width`, `center_freq0_mhz`, `center_freq1_mhz`, `standard`, `capabilities`, `chains`, `rnr`, `mbssid`, `mld`, and `rtt`.

A `chains` entry has `id` and `rssi`. An `rnr` entry has `bssid`, `short_ssid`, `op_class`, `channel`, `colocated`, and `same_ssid`. An `mbssid` entry has `bssid` and `ssid`.

## `rtt` object

Used on an `rtt` line and inside a BSSID. Keys: `status`, `distance_m`, `distance_stddev_m`, `attempts`, `successes`, `11mc`, `11az`, and `responder_location`. `responder_location` is written only when both coordinates are present, and has `latitude`, `longitude`, and `altitude_m`.

## Location snapshot

`LocationSnapshot.write` puts the snapshot on the line that carries it (a `scan` or a `mark`). Keys: `gps_updating`, `arcore_updating`, and `steps_updating` (each only when `false`); `gps`, `network`, `fused`, `gnss`, `arcore`, `steps`, `baro`, `uwb`, `ble`, and `nan`.

Collection writes the GPS provider fix as `gps`. It does not request `NETWORK_PROVIDER` or fused location, so a recorded line does not gain `network` or `fused`. The writer still emits those two objects when a snapshot already contains them.

A fix (`gps`, and the same shape for `network` and `fused`) has `lat`, `lon`, `accuracy_m`, `altitude_m`, `speed_mps`, `bearing_deg`, `time_ms`, `vertical_accuracy_m`, `speed_accuracy_mps`, `bearing_accuracy_deg`, and `mock`.

`gnss` has `time_nanos`, `full_bias_nanos`, `bias_nanos`, and one array per constellation present: `gps`, `glonass`, `galileo`, `beidou`, `qzss`, `sbas`, and `irnss`. Each satellite has `svid`, `signal_dbhz`, `pseudorange_m`, `pseudorange_rate_mps`, `received_sv_time_ns`, `received_sv_time_uncertainty_ns`, `state`, `time_offset_ns`, and `used`.

`arcore` has `tracking`, `generation`, and `pose`. `pose` has `tx`, `ty`, `tz`, `qx`, `qy`, `qz`, and `qw`.

`steps` has `raw`, `heading`, `step_length_m`, `x`, and `y`.

Each entry in the snapshot's `uwb` array has `address`, `distance_m`, `rssi`, `azimuth_deg`, `elevation_deg`, `heading`, and `map_azimuth_deg`. That array is not the `uwb` line.

A BLE sighting is written in the snapshot's `ble` array, not on its own line. Each sighting has `address`, `rssi`, `tx_power`, and `placement`. `placement` has `kind`, `uuid`, `major`, `minor`, `measured_power`, `namespace`, `instance`, `latitude`, `longitude`, `north_m`, `east_m`, `tx_power`, `floor`, `altitude_m`, `stationary`, and `precision`. `kind` is `ibeacon`, `altbeacon`, `eddystone-uid`, or `indoor`.

Each `nan` entry has `address`, `distance_m`, and `rssi`. Collection does not add NAN sightings, so a recorded line omits `nan`. The writer emits the array when the snapshot has one.
