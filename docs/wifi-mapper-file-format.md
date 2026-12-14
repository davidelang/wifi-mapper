# Wi-Fi Mapper file format

Developer notes. This file stays English. It is not a translation source and it is not a user manual.

A write-once record omits an unknown field. A fixed record stores every field, and an unknown number is that field's sentinel. A stored 0 is a real zero. There is no per-value flag byte.

## App files

A recorded walk is a document in the one folder the user grants on this phone. The picker opens on Documents and the grant is persistable read and write. A folder that is not on this phone is refused. The file name is the venue when the first level has one, then the levels in the order first entered joined with `+`, then the local start time `YYYY-MM-DD_HHMM`. A level with no stored name uses the first 8 characters of its level id with hyphens removed. Characters outside `A-Za-z0-9._-` become `_`. Each part is capped at 40 characters and the whole base at 120. A second walk in the same minute ends in `_2`, then `_3`. A combined walk uses the fixed token `combined` after the levels and before the date. The `.track` uses that same base. The `run` field inside the file stays a UUID. The list finds that file by reading the folder. There is no index file. A file copied into the folder with another app is listed under the run id inside it. The title is `title` on a run record in that file. A later run record replaces the title. A file this app created stores `app_created`. Adding a level renames that file. A file without `app_created` keeps its name. Changing the name format does not rename files already written. A sibling track, the same base name with `.track`, holds `position`, `steps`, `heading`, `baro`, `gnss`, `uwb`, `uwb_range`, `uwb_module`, and (`planned (Plan 2)`) `tri_input` and `tri_solution`. A stop average is deferred and is not specified. The official file does not point at the track and is valid without it.

The official file and the track start with a short text header. A new `.wm` and a new `.track` start with `WALK 2`. `walk_open` rejects `WALK 1`, `WMAP 2`, and any other header. This build does not convert an older file and does not keep a second parser. The header states little-endian byte order. `length` is a little-endian `u32` and counts the payload bytes only. Framing is CRC-free (`planned (Plan 2)`): `u32le length`, `u16le type`, `payload[length]` with no trailing `u32le crc32` (`restamp_frame()` and all frame, end-offset, and reserved-slot bank CRC checks are removed because `.wm` files are memory-mapped and updated in place out of order). After the header text, two 12-byte generation slots publish the end offset (`planned (Plan 2)`): each slot is `u64le end`, `u32le generation` (24 bytes total, no CRC, no locking). Single-writer write order writes `end` into the older slot first and then writes its higher `generation`; a reader reads both slots and takes the higher `generation`. On a write-once record, a presence bitmap is little-endian. Bit 0 of byte 0 is field 0. A set bit means the field follows. Compact types are `u8`, `u16`, `u32`, `u64`, `i8`, `i16`, `i32`, `i64`, `f32`, and `f64`. A `bytes` field is `u32le` count then octets. A list is `u32le` count then items. An unknown record is skipped by its frame length (`planned (Plan 2)`). A reserved slot is type code 30 and is not a schema record. Its payload is `u16` kind, `u32` link, `u32` cap, then two banks. Each bank is `u32le` length, `cap` octets, `u32le` score, and `u32le` generation with no per-bank CRC (`planned (Plan 2)`). Generation 0 is empty. The higher valid generation / score wins, and every record after the slot still loads. The walk file does not store a placement in a reserved slot. A scan is not a reserved slot. Each heard BSSID uses fixed-stride `ssid32` ahead of a 15-byte RTT slot and a 16-byte UWB slot (`planned (Plan 2)`). Status 0 is unknown. Status 1 stores a distance, including zero. Status 2 was attempted with no distance (distance `-1` `cmu` unknown). A band the scan did not hear is not given a BSSID. A variable `rest` list follows the BSSID sections; error text follows it only on a failed try. `segment_start` is type 31. It is 173 bytes (`planned (Plan 2)`): an `i32` segment id (4 bytes), then 6 fixed entries totaling 169 bytes: GPS 60, direction 7, steps 18, bridge 20, anchor 32, and `calculated` 32 (replacing separate RTT, phone UWB, module UWB, and composite entries). A stored entry is replaced when the total of the measurement error and the projection error is smaller. The pose error does not have to be smaller by itself. It starts as sentinels, and is updated in place. It is not a two-bank slot. An unknown number is the sentinel. A stored 0 is a real zero. The bridge stays unknown. Variable-length data is not written into the segment block. The header's two generation slots still publish the end offset only after the record bytes are written. One line per record type lists each field's name, type, and unit. `END-HEADER` ends the text. The file is then one stream. A record may cross 64 KiB. There is no page used-length and no continuation part. The end offset is published only after the record bytes are written. Reopen keeps every complete record, truncates at the first truncated or invalid-length record, and appends after it. A known record is never dropped. A reader of a finished file maps the bytes on disk, read-only. The writer reserves a `PROT_NONE` virtual range. 64-bit reserves 16 GiB of address space and `posix_fallocate`s only the chunk being mapped, never the whole reserve. When `posix_fallocate` is refused, those reserved bytes are written. 32-bit reserves the largest range that succeeds, at least 512 MiB. A chunk follows about two minutes of the recent rate, rounded up to a power of two and a page, floored at the larger of 4 KiB and four times the largest record so far, and capped at 64 MiB. A record that cannot fit in 64 MiB is full. `map_gap()` extends mappings with `MAP_FIXED` at the same base address, so saved pointers into the writer's mapped scan fixed section stay valid for in-place backfill (`planned (Plan 2)`). Readers follow the published end and do not take the writer lock. Unmap happens only on close. The Linux tool (`walk_dump` / `walkformat`) built from the same native sources prints one JSON object per `.wm` record (including the updated `scan` and 6-entry `segment_start` slots) and, separately, one per `.track` record (including `tri_input` and `tri_solution`), without CRC verification (`planned (Plan 2)`). It does not fold the track into scan lines and does not emit one line per scan only. Reading stops at the end offset or first malformed/truncated frame length; CRC-based `--resync` is removed (`planned (Plan 2)`). JSONL is not how the app stores a walk.

The `walkformat` tool reads an official file, a track file, or both, and writes one JSONL stream. The app does not read or write that JSONL.

`filesDir/levels.json` is an array. Each object has `id` and, when the level was given a name, `label`.

A floor-plan image is `filesDir/floorplans/<level>.img`. A floor-plan image is not inside the walk file. The matching `filesDir/floorplans/<level>.json` has `tx`, `ty`, `radians`, `scale`, `hidden`, and `pins`. A walk save also stores `source_run` and `frame` for the stretch being saved. `frame` is `ar:<generation>`, `steps`, or `gps`. `source_run` is that source walk's run id. A venue save omits `source_run` and `frame`. An old file with `source_run` and no `frame` is that source's first positioned stretch. The walk's own picture shows the image for the named stretch. The venue picture still shows the stored transform. The pins are in the level frame. Each pin has `x` and `y`. Characters in the level id outside `A-Za-z0-9._-` are replaced with `_` in those two file names. The settled place for the overlay is public storage, in the venue file or referenced by it, with the run and level records pointing at it. That is not in place yet.

Each venue file is one JSON object in `venue/` inside the granted folder, named by its own `id`, not by the level id. A level may have many files. The object has `id`, `level`, `name`, `saved_ms`, `source`, optional `true_north_deg` and `true_north_sigma_deg` (`planned (Plan 2)`), and the arrays `ssids`, `radios`, `gps`, and `ble`. A venue file may also define `anchors` or separate `nfc` and `qr` arrays, or an `entries` array. The app does not ship a venue file. A real venue file is data: `venue/<id>.json` in the granted folder. The app reads and writes that file. There is no second copy under filesDir. An `entries` row requires `id`, `kind`, `x`, `y`, and `sigma_h`. `kind` is `surveyed`, `measured`, `estimated`, or `planned`. `planned` is not an anchor. A row may set `superseded_by` to the id of the row that replaced it, and `superseded_ms` to the time of that mark. The row stays in the file. Its id, name, and any nfc, qr, or uwb fields stay on that row. The map, placement, and anchor matching skip a superseded row. An older build that saves a venue file drops `superseded_by` and `superseded_ms` because venue JSON is written from known fields only. There is no venue-file migration. `map_id` is the floor and `level` on the file is the venue's level. An empty `level` is left empty. The app does not fill it from the level on screen. `uwb` is the address `rangedUwb` compares to the range address (`ebyte:` plus the logical 4-hex SRC for an Ebyte module, or the hello hash for phone ranging, 16 hex digits of the peer hello hash of `DeviceId`). The file stores one position per device and has no pairwise distance or pair-quality fields. Each anchor object has `id` or `name`, optional `level` or `map_id`, `nfc` (normalized or colon-separated UID or text), `qr` (QR payload), `x`, `y`, `sigma_h`/`radius_m`, and `kind` (`surveyed` or `measured`). Placed non-estimated anchors act as surveyed venue constraints. Unplaced anchors or tags missing from the venue file act as sync-point marks. A file may still carry `origin_id`. The app does not copy a venue file in or out. The file is not inside the walk and not inside `floorplans/`. Characters in the id outside `A-Za-z0-9._-` are replaced with `_`. `ssids` is the marked names. A positioned `radios` entry has `bssid`, `members`, `ssids`, `x`, `y`, `radius_m`, `estimate`, and `source_run`. `members` are the other firm BSSIDs of that radio: the `mbssid` list, a shared non-empty `mld`, and an `rnr` neighbor whose `colocated` bit is set when that BSSID was heard. `same_ssid` or `ess_colocated` alone does not add a member. A guessed AP is not stored in `members` or anywhere else in the walk or venue file. `estimate` false is a surveyed pin. `estimate` true is a saved estimate. A radio with a real BSSID and with `x`, `y`, and `radius_m` all omitted is kept, and `estimate` is omitted on that row. It is known and not placed. It is not an anchor and it is not drawn. A row with some but not all of `x`, `y`, and `radius_m` is skipped. Each `gps` entry is one fresh satellite fix and has `time_ms`, `lat`, `lon`, `accuracy_m`, `x`, and `y`. The same `time_ms` is stored once. Each `ble` entry has `address`, plus `x` and `y` only when both are finite. A venue `ble` entry with no position is not an anchor. It is not drawn and a fit does not use it. `buildVenue` does not create `ble` entries and does not invent an unpositioned radio. Saving the building writes the built radios and ssids into the selected file and keeps that file's `ble` list. It keeps an unpositioned radio whose BSSID the new build did not write with a position, and drops it when the build writes that BSSID with a position. Saving this file does not write `map_x`, `map_y`, or any other key into a walk. Top-level `true_north_deg` and `true_north_sigma_deg` (`planned (Plan 2)`) give the venue plan's orientation relative to true north and round-trip on `VenueMap`. `θ = true_north_deg` is measured clockwise from true north to venue `+y`: `x = E cos θ − N sin θ` and `y = E sin θ + N cos θ` (at `θ = 0°`, venue `+x` is east and `+y` is north). Worked example (`θ = +90°`): venue `+y` points east and venue `+x` points south, so east `(E = 1, N = 0)` maps to venue `(x = 0, y = 1)` and north `(E = 0, N = 1)` maps to venue `(x = −1, y = 0)`. When `true_north_deg` is set (including explicit `0`) and `true_north_sigma_deg` is omitted, `true_north_sigma_deg` defaults to `5°` (placeholder). When `true_north_deg` is absent: 0 GPS rows leaves venue north unknown; 1 GPS row uses `0°` at `5°` placeholder sigma with `scale = 1`; 2+ GPS rows derive rotation and scale from the GPS similarity. When both `true_north_deg` and 2+ GPS rows exist, the explicit angle (with its sigma) competes against the GPS similarity rotation (with its weighted least-squares rotation sigma, `hypot(acc1, acc2) / separation` for 2 rows); the smaller sigma wins, and when the explicit angle wins over 2+ GPS rows, `(scale, tx, ty)` are refit at the winning angle (1 GPS row keeps `scale = 1`).

These are preference files, not walk lines:

- `walk_settings` stores `scan_timeout_ms`, `rtt_timeout_ms`, `pause_ms`, `dwell_ms`, `rtt_retry_ms`, `uwb_timeout_ms`, `ble_window_ms`, `gps`, `steps`, `arcore`, `ble_record`, `gps_anchor_m`, `step_drift_m`, `move_notice_m`, `arcore_scale_min`, `arcore_scale_max`, `gps_pair_factor`, `gps_residual_rms`, `direction_disagree_deg`, `outlier_sigma`, `unknown_z_m`, `venue_max_m`, `rtt_max_stddev_m`, `rtt_min_successes`, `rtt_max_m`, `fit_strong_m`, `fit_weak_m`, `residual_solid_m`, `residual_strong_m`, `residual_weak_m`, `uwb_max_error_m`, `uwb_min_count`, `uwb_off_axis_deg`, `uwb_angle_weight`, `rssi_min_aps`, `rssi_min_dbm`, `rssi_agree_db`, `field_ut_min`, `field_ut_max`, `green_dbm`, `yellow_dbm`, `orange_dbm`, `contention_floor_dbm`, `contention_margin_db`, `contention_tint`, `hide_on_map`, `hidden_ssids`, `hidden_bssids`, `at_ap_confirm`, `at_ap_ssid_filter`, `at_ap_bands`, `rtt_at_ap_m`, `at_ap_move_m`, `lldp_listen`, `lldp_timeout_ms`, `ntrip_host`, `ntrip_port`, `ntrip_mount`, `ntrip_interval_ms`, `ntrip_min_interval_ms`, and (`planned (Plan 2)`) `uwb_module_offset_m`, `uwb_module_offset_sigma_m`, `uwb_phone_offset_m`, `uwb_phone_offset_sigma_m`, `rtt_offset_m`, `rtt_offset_sigma_m`, `phone_height_m`, `phone_height_sigma_m`, `tri_degen_err_m`, `uwb_angle_sigma_deg`, `rtt_noise_floor_m`, `uwb_phone_noise_floor_m`, `uwb_module_noise_floor_m`, `tri_drift_slope_sigma`, `tri_3d_min_ranges`, `tri_3d_min_z_spread_m`, and `tri_mirror_motion_max_m`. `at_ap_confirm`, `at_ap_ssid_filter`, and `lldp_listen` default on. `hide_on_map` defaults on. It is the display filter for the hidden lists. Turning it off does not clear `hidden_ssids` or `hidden_bssids`. `at_ap_bands` defaults to `2.4,5,6`. `rtt_at_ap_m` defaults to 8. `at_ap_move_m` defaults to 2. `lldp_timeout_ms` defaults to 10000. `step_drift_m` defaults to 10. `move_notice_m` defaults to 2. `arcore_scale_min` defaults to 0.9 and `arcore_scale_max` defaults to 1.1. `gps_pair_factor` defaults to 3. `gps_residual_rms` defaults to 1.5. `direction_disagree_deg` defaults to 20. `outlier_sigma` defaults to 3 (count of sigmas, reused by triangulation outlier and GPS Mahalanobis checks). `unknown_z_m` defaults to 1.5 (reused for 2D slant variance on anchors without `z`). `venue_max_m` defaults to 100. `rtt_max_stddev_m` defaults to 2. `rtt_min_successes` defaults to 1. `rtt_max_m` defaults to 25. `fit_strong_m` defaults to 5. `fit_weak_m` defaults to 15. `residual_solid_m` defaults to 1. `residual_strong_m` defaults to 5. `residual_weak_m` defaults to 15. `uwb_max_error_m` defaults to 1. `uwb_min_count` defaults to 3. `uwb_off_axis_deg` defaults to 60. `uwb_angle_weight` defaults to 1. `uwb_module_offset_m`, `uwb_phone_offset_m`, and `rtt_offset_m` (`planned (Plan 2)`) are signed finite meters (default 0; sign convention `corrected = measured + offset`, so a device reading 0.30 m too long uses −0.30) with non-negative sigmas `uwb_module_offset_sigma_m`, `uwb_phone_offset_sigma_m`, and `rtt_offset_sigma_m` (default 0). Placeholder triangulation defaults retuned from real walks (`planned (Plan 2)`): `phone_height_m` defaults to 1.2, `phone_height_sigma_m` to 0.3, `tri_degen_err_m` to 15 (distance-only `err_horizontal` degeneracy guard), `uwb_angle_sigma_deg` to 15 (placeholder phone-UWB angle sigma when the platform omits accuracy), `rtt_noise_floor_m` to 0.3, `uwb_phone_noise_floor_m` to 0.1, `uwb_module_noise_floor_m` to 0.1, `tri_drift_slope_sigma` to 3.0, `tri_3d_min_ranges` to 4, `tri_3d_min_z_spread_m` to 1.0, and `tri_mirror_motion_max_m` to 20. `rssi_min_aps` defaults to 4. `rssi_min_dbm` defaults to −82. `rssi_agree_db` defaults to 10. It is how far steps may run, in meters, after the last camera or in-threshold GPS fix before steps stop being a good position. `field_ut_min` defaults to 25 and `field_ut_max` defaults to 65. A missing `gps`, `steps`, or `arcore` value follows the phone. A missing `ble_record` is on when the picked venue file's `ble` list has a MAC, and off when that list is empty or none is picked. A stored true or false wins on every level. `ble_window_ms` is the Bluetooth batch window. The choices are 1, 2, 5, and 10 seconds. The default is 1000 ms. `ntrip_port` defaults to 2101. `ntrip_interval_ms` defaults to 180000. `ntrip_min_interval_ms` defaults to 60000. An empty `ntrip_host` means no fetch. The password is not in the walk file.
- `ntrip_credentials` stores `ntrip_username` and `ntrip_password`. It is excluded from backup. A value still in `walk_settings` is copied once and then removed. Host, port, and mount stay in `walk_settings`.
- `walk_library` stores `recording_folder`. The folder may be built-in storage, an SD card, or the Documents root on this phone. The older read-only `tree` grant is not this folder. A failed scan or failed ranging try is written into the walk file as the sample that would have been written, with the error text at the end of the record.
- `device_id` stores `id`, written once. `device_id` is excluded from backup.
- `tips` stores `tip_record` as `STATE|time|token`.

## Walk file records

The walk file holds eight record types:

1. `run`
2. `level`
3. `segment_start` (type 31). This is a record. It is the record the format exists to define.
4. `scan`
5. `association`
6. `uwb_state`
7. `mark`
8. `ble_state`

`position`, `steps`, `heading`, `baro`, `gnss`, phone-UWB `uwb`, `uwb_range`, `uwb_module`, and (`planned (Plan 2)`) `tri_input` and `tri_solution` are track records. They are not in the walk file. The satellite list and the correction octets are fields of the track `gnss` record. There is no `breadcrumb`, and no separate `gps` or `rtcm` record. A stop average is deferred and is not specified.

A value that can be filled or replaced after the record is first written is a fixed-width field. The file is mapped, and that field is updated in place. The bytes after it are not rewritten. An unknown value is an explicit placeholder that means there is no data. It is not stored as 0.

### `segment_start`

One record per ARCore segment, written at walk start and at each ARCore restart. It is a dump of every location type at the start of that segment.

Most of those values are not known when the segment starts. The record is written with whatever is known, and with an explicit placeholder for each unknown field. During the walk, a later measurement of that type is projected back to the segment start with the ARCore movement estimate. The projection adds the cumulative pose error from that scan. The total error is that measurement error plus the projection error. Where the measurement error is split into east, north, and up, the measurement part is the root-sum-square of the axes that are known (for `calculated`, comparisons use `err_horizontal` plus `projection_err` when known, `planned (Plan 4)`). A missing axis is left out of the sum. The new value replaces the stored value when that total is smaller. The pose error is part of the total and does not have to be smaller by itself. A pose error does not shrink, so requiring it to shrink would block every later fix.

Each location type carries two errors, because each type is measured at its own time. The first is the measurement's own error. The second is the projection error: the cumulative ARCore pose error stored on the scan where that measurement was taken, which is the error grown since the segment start. That number is already in memory with the pose. Updating `segment_start` reads it from memory and writes the field when the projected value is better. It does not re-read the walk to reconstruct the error. A type that is not yet known keeps both errors unknown.

A GPS value holds the fix, its error, and the differential correction. The per-satellite corrections and the raw satellite list are not in this record.

The fix error is never one number for all three axes. Vertical error is its own number. Horizontal error is two numbers, meters east and meters north, when the solution has them. A code-differential fix does: its east/north covariance is already computed, and one horizontal radius throws away which way the fix is loose. A platform fix that reports only a single horizontal radius keeps that one radius, and the east and north errors stay unknown. Latitude and longitude are not given separate errors in degrees. A degree of longitude is not a degree of latitude, so the split is east and north in meters, the same axes as the correction.

The correction is an east shift, a north shift, and an up shift. The correction server's error is three signed numbers: meters east, meters north, and meters up. West and south are negative. It is not folded into the primary fix error.

### `scan`

One record per sample. It is a dump of the location at that moment, without the segment-start projection error, plus one extra pose and that pose's error, plus everything learned at that point in space and time.

That includes the Wi-Fi BSSIDs and the ranging gathered with the sample: RTT, phone UWB, module UWB, and BLE. A phone UWB range and a module UWB range are stored whether or not the venue already has a position for that device. A band the scan did not hear is not given a BSSID.

Some of that data is not known when the Wi-Fi results return. RTT and deferred mirror resolution for `calculated` are examples. Those fields are written as fixed-width placeholders and filled in place through the writer's saved mapped address when the measurement or resolution arrives (`planned (Plan 2)`). The record is not rewritten to append them.

The extra pose is the corrected pose. It is reserved and left unknown. This build does not calculate it. Its purpose is later refinement. A solid fix partway along a segment, for example at 80 m of a 120 m walk, can make the pose at that sample exact, with no error. From there the corrected poses are filled backward and forward. Each step away adds pose error. Filling stops where that growing error is worse than the corrected pose coming from the next solid fix in that direction. On a linear error that would be about the 40 m mark in the example. Pose error is not linear. The raw pose is not rewritten.

The GPS value on a scan is the same shape as on `segment_start`. It does not include the projection error, and it does not include per-satellite corrections.

### Frames

Nothing in these records is converted into one shared x/y on the way in. Each type keeps the coordinates it was measured in. `segment_start` adds a projection back to the segment start. `scan` does not.

Venue file. `x` and `y` are meters in that venue's own plan. `z` is meters on the venue's vertical axis. The plan's axes are fixed by the surveyed points and the floor drawing. They are not redefined as east and north. Optional `true_north_deg` and `true_north_sigma_deg` (`planned (Plan 2)`) orient the plan relative to true north (`θ` clockwise from true north to venue `+y`: `x = E cos θ − N sin θ`, `y = E sin θ + N cos θ`). Absent `true_north_deg`, one venue GPS row is a translation using `0°` at `5°` placeholder sigma and `scale = 1`, and more than one venue GPS row is a similarity estimating rotation and scale relative to north; with `true_north_deg` present alongside 2+ GPS rows, the smaller rotation sigma wins and `(scale, tx, ty)` are refit at the winning angle. A radio is not a tie. `sigma_h` is the horizontal error in meters. `sigma_v` is the vertical error in meters.

GPS fix. Latitude and longitude are WGS84 degrees. That position is absolute. Altitude is meters above the WGS84 ellipsoid, as the receiver reported it. The error is meters east, meters north, and meters up, as already specified. The differential correction is meters east, north, and up in the same local frame, with its own error in those axes.

GPS east/north used while drawing a level. Meters east and north of the first fresh fix on that level. That fix's latitude and longitude are `gps_origin_lat` and `gps_origin_lon` on the level record. Later fixes on that level do not move the origin. This frame is not the venue plan. A combined file reprojects from latitude and longitude. It does not copy another walk's east/north as if the origins matched.

Steps. Meters. `x` is east and `y` is north of true north when declination is known (`planned (Plan 3)`), falling back to magnetic north when declination is unavailable. The origin is the first step sample on that level in this run. Each step is 0.75 m along that step's heading. In `.wm` (`scan.steps` and `segment_start.steps`), `steps` stores `x`/`y` offsets and `flags` `u16` (bit 0 = magnetic/declination unknown) instead of `heading` (`planned (Plan 2)`); `.track` `steps` keeps per-step `heading` alongside `flags` `u16` (`planned (Plan 2)`). The north-alignment offset does not rotate these x and y after the fact. Steps are not in the ARCore frame and not in the venue plan.

ARCore pose. Meters in that segment's ARCore session. The origin is where that segment started tracking. Horizontal position is `tx` and `tz`. `ty` is up. The pose is not rewritten into north. ARCore does not generate north. Its phone-top yaw is inside the session, and that session's zero is wherever tracking started. North comes from the compass, corrected to true north, or from a GPS bearing.

Direction at the segment start. Not a position. Radians (stored as `cdeg`). It turns the ARCore horizontal axes onto true north. Two sources can write it (`planned (Plan 3)`). The compass source is the true-north phone-top heading (declination applied once at sensor ingress, gated on `field_ut_min..field_ut_max`) minus the ARCore phone-top yaw. The GPS source (`source = 2`) is the bearing of the east/north displacement between two fixes far enough apart that the bearing is real; that bearing is already true north. The stored direction is whichever source has the smaller error. On `source` `u8`, bit 7 (`0x80`) marks magnetic/declination unknown (`planned (Plan 2)`). The step path is not rotated by this value.

Corrected pose. Same axes as the ARCore pose: meters, `tx`/`tz` horizontal, `ty` up, origin at the segment start. It has its own error in meters. It is reserved and left unknown. It is not a real-world position and it is not the differential correction.

Bridge. The slot stays on `segment_start` and is written unknown. A restart happens because tracking was lost, or because a new session replaced the old one. The new session's origin is a new zero at the moment tracking resumes. The last tracking pose is where the phone was when tracking died, in a frame the new session does not share, and the phone can move during the gap. Copying that pose would treat the new origin as the old pose. The same session can also keep publishing poses in the old frame after a long loss, and adding the old pose on top of those would count it twice. Nothing ARCore reports is the new origin expressed in the old frame. The path that continues across the gap is the step path, which keeps the level origin, and a GPS fix when one arrives.

Calculated position (`planned (Plan 2)` layout, `planned (Plan 4)` solver, `planned (Plan 5)` GPS tie fusion). Replaces the former separate RTT, phone-UWB, module-UWB, and composite positions with one joint triangulation slot. The walker's position is meters in the venue plan, the same `x`, `y`, and `z` axes as the venue file. On `scan` (`scan.calculated`) it is the value at the sample and has no projection error. On `segment_start` (`segment_start.calculated`) it is projected back to the segment start and carries `projection_err`. A range to a device the venue does not place does not become a calculated position; that range stays with the sample. A scan with GPS only and no range solution leaves `scan.calculated` unknown.

Anchor, the "I am here" mark. The mark stores the phone's measured location in the frames that were live: ARCore relative to the segment, steps relative to the step origin, GPS as latitude and longitude and as east/north from the level origin. The BSSID, NFC, or QR id points at a venue entry. That entry's `x`, `y`, and `z` stay in the venue file, in venue meters. The mark does not copy them in as the phone's pose. The anchor position on `segment_start`, when it is filled, is the walker's position implied by standing at that venue point, in venue meters, projected back to the segment start.

Barometer. Not a position. Pressure in hPa.

### How each value records its error

The scan's ARCore pose carries the cumulative position error, in meters, grown since the segment start. That is the only number added when a measurement on that scan is projected back onto `segment_start`. It is kept in memory with the pose.

GPS, primary fix. Vertical error is its own number, meters up. Horizontal error is meters east and meters north when the solution has them. A platform fix that reports one horizontal radius stores that radius, and the east and north errors stay unknown.

GPS, correction. The shift is meters east, north, and up, and west and south are negative. The correction error is three signed numbers on those same axes. These are not added into the primary fix error. On `segment_start` only, the projection error is a fourth number: the scan pose's cumulative error at the fix. A scan GPS value has no projection error.

ARCore pose, on a scan. One cumulative error, in meters, since the segment start. It is not split into east and north. The pose is relative to the segment origin, so this error is in that frame.

Corrected pose, on a scan. Its own error, in meters, in the same frame. Unknown until a later refinement fills it. At a solid fix the error is zero. It grows with the pose error as the fill moves away from that fix, and it stops where the next solid fix in that direction is more accurate. Not written by this build.

Direction. Radians (stored as `cdeg`), true north. The compass error is the heading uncertainty after declination is applied (no extra declination-model sigma is added; `planned (Plan 3)`). The GPS-bearing error is `hypot(acc1, acc2) / separation` radians (`planned (Plan 3)`). It is not a position error and the pose's cumulative error is not added to it. The new direction replaces the stored one only when its error is smaller. `source` bit 7 (`0x80`) flags magnetic/declination unknown (`planned (Plan 2)`).

Steps. Meters. `x` and `y` in `.wm` are offsets with `flags` `u16` (bit 0 = magnetic/declination unknown; `planned (Plan 2)`). The error is the distance walked on steps since the last good ARCore or GPS position, one horizontal number. There is no east/north split and no vertical error. Steps are not projected onto `segment_start` as a second copy of the step path. The walk-or-step position on `segment_start`, when filled, is that relative position projected back, and then it does carry the pose's cumulative error as the projection error.

Bridge. Unknown at a restart. There is no measured ARCore error for the gap, because there is no measured join. The step error covers the distance walked while tracking was lost.

Calculated position (`planned (Plan 2)` layout, `planned (Plan 4)` solver). The measurement error is in venue meters: `err_east` and `err_north` are marginal 1-sigmas `sqrt(Cov_xx)` and `sqrt(Cov_yy)` along venue `+x` and `+y`, `err_up` is set when 3D height is solved (unknown in 2D), and `err_horizontal` is `sqrt(λ_max)` of `Cov_xy` (1-sigma major axis, at least as large as either marginal sigma). On `segment_start.calculated`, `projection_err` captures the projection uncertainty back to the segment start (`cumulative_err + hypot(tx, tz) * hypot(direction_err, venue_north_sigma)` for ARCore+direction, or `steps_err + distance_since_open * venue_north_sigma` for steps fallback; unknown on a 1000 m fill). On a scan there is no `projection_err`. Until a solution exists, the position and errors stay unknown.

Venue point named by a mark. `sigma_h` is one horizontal error in venue meters. `sigma_v` is the vertical error in venue meters. The venue file does not store a separate east and north error. The anchor position on `segment_start` uses that venue error as the measurement error and the scan pose's cumulative error as the projection error.

Corrected pose and the raw pose do not share an error field. Refining one does not change the other.

### Binary types

A field that can be filled later is fixed width, and the unknown is a value outside the range that field can actually take. There is no flag byte. A stored 0 is a real zero.

Code differential is a meter-level measurement, not a millimeter one. One unit in the seventh decimal place of latitude is about 1.1 cm. That is finer than the fix and coarser than a double. A meter quantity is stored in centimeters. One centimeter is finer than UWB, RTT, a healthy ARCore pose, and a 0.75 m step. A millimeter is not. Headings are stored in hundredths of a degree. A hundredth of a degree is about 1.7 cm of cross-track at 100 m, finer than the compass.

| Type | Bytes | Unit | Unknown |
| --- | --- | --- | --- |
| `ll` | 4 | i32, 1e-7 degree. Latitude ±90°, longitude ±180° | 2147483647 |
| `cm` | 4 | i32 centimeters. Positions, shifts, and signed east/north/up correction errors. Real values stay within ±100 km | -2147483648 |
| `cmu` | 4 | i32 centimeters, zero or positive. A size of an error, never a direction | any negative |
| `cdeg` | 2 | i16, 0.01 degree. A heading is −180.00° to +180.00°, east of north positive. A heading error is 0 to 180.00° | heading unknown is -32768. An error's unknown is any negative |
| `q` | 4 | i32, 1e-7 of a quaternion component. A real component is about -1 to 1 | 2147483647, or any stored value outside ±1.5 |
| `ut` | 2 | i16, 1 µT. A phone magnetometer reads up to about ±4900. The useful compass band is about 25 to 65 | -32768 |
| `hpa` | 4 | i32, 0.01 hPa. Walking pressures are about 500 to 1100 | any negative |
| `ms` | 8 | i64 milliseconds since 1970. Only the run's start time, and a venue-file save time, which can be months before the walk | -1 |
| `dt` | 4 | i32 milliseconds after the run's start time. A walk is hours, so ±24 days is enough. A GPS fix time can be slightly negative when the GPS clock is behind the phone clock at the start | -2147483648 |
| `rssi` | 1 | i8 dBm. A heard radio is about -110 to 0 | -128 |
| `off` | 2 | u16 megahertz above that band's fixed base, stored with `band`. Bases: 2400 for 2.4 GHz, 4900 for 5 GHz, 5925 for 6 GHz, 56000 for 60 GHz. A real offset is under 20000. The base is a constant, not the first channel heard | 65535 |
| `mac` | 6 | six octets | ff:ff:ff:ff:ff:ff |
| `u8` | 1 | code or bool |  |
| `ssid32` | 33 | `ssid_len` `u8` (0–32, or 255 omitted) followed by 32 zero-padded UTF-8 bytes, clamped to 32 bytes (`planned (Plan 2)`) | `ssid_len` = 255 |
| `text` | 4 + n | u32 length, then octets. Write-once records only | omitted |

A pose is three `cm` (`tx`, `ty`, `tz`) and four `q` (`qx`, `qy`, `qz`, `qw`), 28 bytes. The whole pose is unknown when `tx` is the `cm` unknown. `ty` is up. `tx` and `tz` are the horizontal position in the segment frame.

`run`, `level`, `association`, `uwb_state`, `mark`, and `ble_state` are written once. An omitted field is unknown. They do not use the sentinel values.

### `segment_start` layout

The record is 173 bytes (`planned (Plan 2)`): the segment id (`i32`, 4 bytes), then 6 fixed entries totaling 169 bytes in this order (offsets from entry base: `0, 60, 67, 85, 105, 137`): `gps` (60), `direction` (7), `steps` (18), `bridge` (20), `anchor` (32), `calculated` (32; replacing the former separate RTT, phone UWB, module UWB, and composite entries). ARCore is not an entry.

GPS entry, 60 bytes. `lat` and `lon` are `ll`. `alt` is `cm`. `err_east`, `err_north`, `err_up`, and `err_horizontal` are `cmu`. `shift_east`, `shift_north`, and `shift_up` are `cm`, and so are `shift_err_east`, `shift_err_north`, and `shift_err_up`: west and south are negative. `projection_err` is `cmu`. `time` is `dt`: the fix's UTC minus the run start.

A platform fix sets `err_horizontal` and leaves `err_east` and `err_north` unknown. A differential fix with a covariance does the opposite. `projection_err` is the scan pose's cumulative error.

Direction entry, 7 bytes. `heading` is `cdeg` in the ±180° form (true north when declination is known). `err` is `cdeg` as a size, 0 to 180°. `field_ut` is `ut`. `source` is `u8`: low bits 0 unknown, 1 compass, 2 GPS bearing; bit 7 (`0x80`) = magnetic/declination unknown (`planned (Plan 2)`).

Steps entry, 18 bytes (`planned (Plan 2)`). `x` and `y` are `cm`, east and north offsets. `flags` is `u16` (replaces `heading`; bit 0 = magnetic/declination unknown, remaining bits 0). `err` and `projection_err` are `cmu`.

Bridge entry, 20 bytes, written unknown. `tx`, `ty`, and `tz` are `cm`. `yaw` is `cdeg` in the ±180° form. `yaw_err` is `cdeg` as a size. `err` is `cmu`. The slot is reserved for a later estimate of the new origin in the old frame. This build does not fill it from the last tracking pose.

Anchor entry, 32 bytes. `x`, `y`, and `z` are `cm` in the venue plan. `err_east`, `err_north`, `err_up`, `err_horizontal`, and `projection_err` are `cmu`.

Calculated entry, 32 bytes (`planned (Plan 2)` layout, `planned (Plan 4)` projection). `x`, `y`, and `z` are `cm` in the venue plan. `err_east` (`sqrt(Cov_xx)` along venue `+x`), `err_north` (`sqrt(Cov_yy)` along venue `+y`), `err_up` (unknown in 2D), `err_horizontal` (`sqrt(λ_max)` of `Cov_xy`), and `projection_err` are `cmu`. All start as unknown sentinels until filled. Projection rules (`planned (Plan 4)`):
- With `SEG_DIRECTION` and known venue north: rotate the segment's ARCore displacement `(tx, -tz)` (each segment starts cleanly at `(0, 0, 0)`) into true north by `SEG_DIRECTION`, then into venue axes by the winning venue-north angle, and subtract from `scan.calculated`; `projection_err = cumulative_err + hypot(tx, tz) * hypot(direction_err, venue_north_sigma)` (angles in radians). At `tx = tz = 0`, projection is the identity.
- Steps fallback (before `SEG_DIRECTION` exists, when venue north is known): project using true-north steps displacement since segment open rotated into venue axes by the winning venue-north angle; `projection_err = steps_err + distance_since_open * venue_north_sigma`. A later ARCore + `SEG_DIRECTION` projection with smaller total replaces it.
- 1000 m fill: when venue north is unknown (0 GPS rows and no `true_north_deg`) and the walker is displaced from the segment origin, or when neither ARCore+direction nor steps exists, store `x`, `y`, and `projection_err` as unknown sentinels and set `err_horizontal` to the 1000 m fill (`FILLED_GPS_ACCURACY_M = 1000 m`).
- Replacement rule: a candidate replaces the stored `segment_start.calculated` when its total (`err_horizontal`, plus `projection_err` when known) is smaller; a later 1000 m fill never replaces a stored real estimate.

### `scan` layout

Written when the Wi-Fi results return. The BSSID count is known then. Each BSSID has a fixed stride and fixed range slots, unknown until RTT or a matching UWB range fills them. The writer retains the saved mapped address of the scan's fixed section (`calculated` slot and BSSID range slots) and writes in-place backfills directly through that pointer (`map_gap()` extends with `MAP_FIXED` at the same base address, so saved pointers remain valid across growth; `planned (Plan 2)`). Cold readers walk the record normally. The rest of the sample (phone UWB with no beacon, a module with no beacon, BLE) is written when the range window ends, before the end offset is published. After that, only fixed slots already in the record (`calculated`, BSSID RTT/UWB) are updated in place (process death before a mirror backfill leaves `scan.calculated` unknown).

Header, written once (`planned (Plan 2)`): `v` `u8`, `seq` `i32`, `t` `dt`, `segment_id` `i32`. `device`, `run`, and `level` are dropped from `scan` and inherited by readers from the preceding `run` and `level` records (switching levels starts a new segment and writes a `level` record; combined walks emit `run` and `level` records before each source run's segments). `t` is milliseconds after the run start, taken from the monotonic clock so a wall-clock step does not reorder samples. `segment_id` is known when the record is written. 0 is a real id.

Pose, 32 bytes. `tx`, `ty`, `tz` are `cm`. `qx`, `qy`, `qz`, `qw` are `q`. `cumulative_err` is `cmu`, the meters grown since the segment start.

Corrected pose, 32 bytes. The same fields, with `err` instead of `cumulative_err`. Unknown until a later refinement.

Calculated, 28 bytes (`planned (Plan 2)`). Fixed slot in the scan prefix: `x`, `y`, `z` are `cm` in venue axes; `err_east` (`sqrt(Cov_xx)` along venue `+x`), `err_north` (`sqrt(Cov_yy)` along venue `+y`), `err_up` (unknown in 2D), and `err_horizontal` (`sqrt(λ_max)` of `Cov_xy`) are `cmu`. All fields store sentinels when unknown (including unresolved 2-range mirrors until backfilled in place, and GPS-only scans with no range solution). No calculation diary is stored in `.wm`.

GPS, 56 bytes. The segment GPS entry without `projection_err`.

Direction, 5 bytes (`planned (Plan 2)`). `heading` and `err` are `cdeg`, true north when declination is known. `source` is `u8` (low bits: 0 unknown, 1 compass; bit 7 `0x80` = magnetic/declination unknown). This is the phone's heading at the sample, not the segment's ARCore-to-north offset.

Steps, 18 bytes (`planned (Plan 2)`). `x` and `y` are `cm` offsets. `flags` is `u16` (replaces `heading`; bit 0 = magnetic/declination unknown, remaining bits 0). `err` is `cmu`. `raw` is `i32`, the step counter, and -2147483648 is unknown.

Barometer: `pressure_hpa` `hpa`.

BSSID section, fixed stride (`planned (Plan 2)`). Identity and signal are written once: `mac`, `rssi`, `band` `u8`, `freq` `off`, `ssid` `ssid32` (`ssid_len` `u8` 0–32 or 255 omitted + 32 zero-padded UTF-8 bytes clamped to 32 bytes), `channel` `u8`, `width` `u8`. `band` 0 is 2.4 GHz, 1 is 5, 2 is 6, 3 is 60 GHz. It is not an unknown. `freq` is megahertz above that band's base. Lookups use `band` and add the base when they need the absolute center. Readers walk the fixed header then `count × stride`. The range slots follow immediately in the fixed stride:

RTT, 15 bytes. `status` `u8` (0 unknown, 1 distance known, 2 tried with no distance). `distance_m` and `distance_stddev_m` are `cmu` (a reserved slot with no distance stores `-1` and `status = 2`). `attempts` and `successes` are `u16`, and 65535 is unknown. `mc` and `az` are `u8`.

UWB, 16 bytes. `distance_m` and `accuracy_m` are `cmu`. `azimuth` and `elevation` are `cdeg` in the ±180° form, phone-relative. `azimuth_err` and `elevation_err` are `cdeg` as sizes. A module leaves the angle fields unknown.

Rest entry, at the tail after the BSSID array, for a range or advertisement with no BSSID. `kind` `u8` (1 phone, 2 module, 3 ble, 4 nan). `name` `text` (hello hash, module address, BLE address, or NAN address). A phone or module range uses the UWB slot above. A NAN entry is `distance` `cmu` and `rssi`. A BLE entry is `rssi`, `adv` `text`, `t` `dt`.

Error text, only on a failed scan or failed ranging try, at the tail after `rest`: `text`. Variable length. It is not a patched slot.

### Records written once

`run`. Write-once header: `v` `u8`, `seq` `i32`, `device` `text`, `run` `text`, `level` `text`, `t` `dt` (`scan` drops `device`, `run`, and `level` and inherits them from preceding `run` and `level` records, `planned (Plan 2)`). `t` on the run is 0. `t0` is `ms`, the phone's UTC at that same instant, and it is the only walk-file clock that counts from 1970. A GPS `time` is that fix's UTC minus `t0`, so it stays on the GPS clock and can differ from a sample's `t` by the phone's clock error. Then `title` `text`, `app_created` `u8`, `venue_id` `text`, `venue_name` `text`, `venue_saved_ms` `ms`, `venue_source` `text`, `venue_none` `u8`. `venue_saved_ms` stays absolute because a venue file can be older than 24 days. The device and the settings in force follow: a bool is `u8`, a duration is an i32 millisecond count and is not an offset from `t0`, with the same unknown as `dt`, a distance is `cm`, an angle is `cdeg`, a dimensionless factor is an i16 in thousandths, and a name is `text`. Every setting key the run line stores today stays, retyped by those rules. A key that is already text stays text. The password is not stored. Satellite clock time stays on the track.

`level`. Header. Then `level_label` `text`, `map_id` `text`, `venue_id` `text`, `venue_name` `text`, `venue_saved_ms` `ms`, `venue_source` `text`, `venue_none` `u8`, `gps_origin_lat` `ll`, `gps_origin_lon` `ll`. The origin is the first fresh fix on that level.

`association`. Header and `segment_id` `i32`. The joined network: `associated` `u8`, `ssid` `text`, `bssid` `mac`, `rssi` `i8`, `band` `u8`, `freq` `off`. DHCP and name fields are `text` plus `dhcp_outcome` `text`. LLDP, when a frame was heard: `lldp_chassis` `text`, `lldp_port` `text`, `lldp_system` `text`, `lldp_iface` `text`, `lldp_src` `mac`. No separate `lldp` record.

`uwb_state`. Header. `uwb_ranging` `u8`.

`mark`. Header and `segment_id` `i32`. Identity: `mark_label` `text`, `mark_source` `text` (`nfc`, `qr`, or omitted for manual), `nfc_uid` `text`, `mark_bssid` `mac`. An at-AP mark adds `proposed_bssid` `mac`, `chosen_bssid` `mac`, `rank` `text`, `override` `u8`, `identity_method` `text`, `moved` `u8`. The phone's measured location at the press and at the end are two copies of the scan's pose, GPS, and steps slots, without a corrected pose and without ranging. The venue coordinates stay in the venue file.

`ble_state`. Header. `reason` `text` (`screen_off`, `screen_on`, `start_failed`). `error` `i32`, the platform code, or unknown. Not an advertisement.

## Track file records

The track is append-only. Each source writes its own record when it arrives. A record is not a grouped sample. Records are written once, so a satellite list or an RTCM payload is variable length. A missing number inside a record is still the sentinel from the walk-file types. There is no flag byte.

Every track record starts with `seq` `i32`, `t` `dt`, and `segment_id` `i32`. `t` is milliseconds after the run start, from the monotonic clock. `segment_id` is the ARCore generation current at the write, and unknown when none is current. Device, run, and level are not repeated on each line.

Walk-file types are reused. The extra types exist because a walk-file type cannot hold the value.

| Type | Bytes | Unit | Unknown |
| --- | --- | --- | --- |
| `ns` | 8 | i64 nanoseconds. A nanosecond of light time is about 0.3 m. A millisecond is about 300 km | -9223372036854775808 |
| `ps` | 8 | i64 picoseconds. The fractional part of the receiver clock. A picosecond is about 0.3 mm | -9223372036854775808 |
| `cm64` | 8 | i64 centimeters. Same unit as `cm`. A pseudorange is about 20,000 to 26,000 km, and `cm` stops at 21,474 km | -9223372036854775808 |
| `mm64` | 8 | i64 millimeters. Carrier-phase range. A centimeter is coarse for a 19 cm wavelength | -9223372036854775808 |
| `mmu` | 4 | i32 millimeters, zero or positive | any negative |
| `hz` | 4 | u32 hertz. GPS L1 is 1575420000, which fits | 0 |
| `cdb` | 2 | i16, 0.01 dB-Hz. A heard satellite is about 0 to 60 | -32768 |
| `cms` | 4 | i32 centimeters per second. Doppler. Real rates are hundreds of meters per second | -2147483648 |

### `position`

One ARCore pose, written when the pose is worth keeping. The triggers are 2 m walked, 5 s elapsed, 30° of yaw, 1 m of uncertainty growth, a still start, a still end, a floor change, or an anchor at a GPS fix. A debug setting stores every frame. A tracking loss stores the last good pose and does not connect it to the next session.

The pose is `cm` and `q`, the same 28 bytes as a walk pose. `uncertainty` is `cmu`. `tracking` is `u8` (0 lost, 1 tracking). `failure` is `u8` (0 none, 1 insufficient light, 2 excessive motion, 3 insufficient features).

The change since the previous pose is that pose subtracted from this one: `dx`, `dy`, `dz`, the yaw change, and the time gap. A stored breadcrumb repeats those numbers. Two poses in different segments are different frames, so they are not subtracted. A stop does not rewrite this uncertainty.

This record does not carry GPS, steps, barometer, compass, declination, UWB, or BLE. The schema currently types it as the whole location block. The writer already drops GPS and the radio lists, and still copies steps, barometer, heading, and declination from the surrounding snapshot.

### `steps`

The step path on its own cycle. Today, while ARCore is absent, a steps sample is written every 500 ms as a `position` record. That becomes this record.

`x` and `y` are `cm`, east and north of the level's step origin. Unlike `.wm` `steps`, `.track` `steps` keeps per-step `heading` (`cdeg`, true north when declination is known, falling back to magnetic when unavailable; `planned (Plan 3)`) plus `flags` `u16` (bit 0 = magnetic/declination unknown, remaining bits 0; `planned (Plan 2)`). `err` is `cmu`. `raw` is `i32`, the step counter, unknown -2147483648.

### `heading`

One compass sample. Written when the heading has moved 5°, or at least once a second.

`heading` is `cdeg`, true north (±180°) when declination is known (`planned (Plan 2)` schema, `planned (Plan 3)` ingress conversion), or magnetic when declination is unavailable. `err` is `cdeg` as a size. `field` is `ut`. `declination` is `cdeg`, the correction applied to reach true north, unknown when unavailable (so raw magnetic is recoverable as `true - declination`). The geomagnetic lat/lon inputs are not repeated on every sample.

### `baro`

One pressure sample, on the barometer's own cycle. Today the reading is copied onto whatever pose or fix is being written.

`pressure` is `hpa`.

### `gnss`

One measurement epoch, at most one a second. The satellite list, the correction in force, and the fix solved from them are this one record. A provider fix in a second with no measurement epoch is the same record with an empty satellite list. A measurement with no fix leaves the fix fields unknown. A correction is applied to each later epoch until a newer correction arrives. The raw octets are stored on the epoch that first uses a new correction. Later epochs keep `age` and the solved fix, and leave the payload unknown.

`time_nanos` and `full_bias_nanos` are `ns`. `bias` is `ps`. `leap_s` is `i8`, the GPS-UTC offset.

Satellites are one list. Each item: `constellation` `u8` (0 GPS, 1 GLONASS, 2 Galileo, 3 BeiDou, 4 QZSS, 5 SBAS, 6 IRNSS), `svid` `u8`, `cn0` `cdb`, `pseudorange` `cm64`, `rate` `cms`, `received_sv_time` `ns`, `received_sv_time_unc` `ns`, `state` `u32` (the platform bitfield, always present), `time_offset` `ps`, `used` `u8` (0 no, 1 yes, 255 unknown), `adr` `mm64`, `adr_unc` `mmu`, `carrier` `hz`, `azimuth` and `elevation` `cdeg`. The sky angles are computed today and then left off the written line. They belong on the satellite.

The correction, present while one is in force: `age` `dt`, unknown when the message has no epoch. `payload` is a u32 length and then the raw octets, not hex, and only on the epoch that first applies that correction. `gga` is `u8` (0 none, 1 rounded). `error` is `text` on a refusal, with no payload. The password is not stored. There is no decoded per-satellite correction table.

The fix solved from this epoch matches the walk scan GPS entry. `lat` and `lon` are `ll`. `alt` is `cm`. `err_east`, `err_north`, `err_up`, and `err_horizontal` are `cmu`. `shift_east`, `shift_north`, `shift_up`, and the three shift errors are `cm`. `time` is `dt`, the fix UTC minus the run start. `bearing` is `cdeg`, true north. `bearing_err` is `cdeg` as a size. `speed` and `speed_err` are `i16` centimeters per second, unknown -32768. `mock` is `u8`. `source` is `u8` (1 provider, 2 differential). The solver today returns one horizontal radius and one vertical radius, so `err_east` and `err_north` stay unknown until it keeps the split. A stop leaves these epochs as they were measured.

### Calculated positions

A stop average is deferred and is not specified. The samples that would have been averaged stay on their own records.

When `.track` recording is on, triangulation emits two lossless batched record types at most once per second (≤ 1 Hz): `tri_input` and `tri_solution` (`planned (Plan 2)` schemas; `planned (Plan 4)` triangulation writers; `planned (Plan 5)` GPS tie fusion fields). Scan commit flushes that second's batch so `.wm` has a matching `.track` record; between-scan solutions go to `.track` only.

#### `tri_input`

Batched raw range inputs observed by the triangulation solver in that second (lossless; at most 1 Hz, flushed on scan commit; `planned (Plan 2)` schema, `planned (Plan 4)` writer):
- Raw RTT tries (BSSID, timestamp, status, distance, stddev, attempts, successes).
- Phone UWB sightings (peer address / hello hash, timestamp, distance, accuracy, `orient_q` as four `q`, `azimuth`, `elevation`, heading, field µT).
- Ebyte module lines (module address, timestamp, distance, dB, `qual` including ok/zero/rejected/unparsed, `stale`, `buffered`, raw line).

#### `tri_solution`

Batched solver outputs in that second (lossless; at most 1 Hz, flushed on scan commit; between-scan solutions written to `.track` only; `planned (Plan 2)` schema, `planned (Plan 4)` triangulation writer, `planned (Plan 5)` GPS fusion writer):
- Solved venue position (`x`, `y`, `z` in venue meters) and full covariance in `m^2` (2D or 3D symmetric matrix elements).
- Per-device / per-sample drop counts and drop reasons (moving/unsettled, drift trim/reject, outlier, off-axis angle, bad magnetometer field, insufficient samples, invalid RTT status, unplaced anchor, etc.).
- Both 2-range mirror candidates when a mirror pair exists, and a resolution note identifying the winning branch and backfilled scan `seq` when a later observation resolves a prior mirror.
- Both venue-north angle candidates (explicit `true_north_deg` and GPS-derived similarity rotation), both sigmas, and the winner.
- GPS tie fusion outcome (`planned (Plan 5)`): agreement or disagreement (Mahalanobis distance vs `outlier_sigma`, whether GPS was fused or omitted).

### `uwb`

One phone-radio sighting. `address` is 8 octets, the hello hash. `distance` and `accuracy` are `cmu`. `azimuth` and `elevation` are `cdeg`, phone-relative, ±180°. Their errors are `cdeg` as sizes. `heading` is `cdeg`, true north when declination is known (`planned (Plan 3)`). The rotation vector `orient_q` is four `q`, rotated to true ENU when declination is known (`planned (Plan 3)`). `rssi` is `rssi`.

### `uwb_range`

One Ebyte module line. `address` is 2 octets. `distance` is `cmu`, the centimeter integer the module sent. `db` is `i8`. `role` is `u8` (1 base, 2 tag). `slot` is `u8`, unknown 255. `qual` is `u8` (1 ok, 2 zero, 3 rejected, 4 unparsed). `buffered` and `stale` are `u8`. `set_id` is `text`. `raw` is `text`. The module sends no uncertainty. A zero line and a rejected line are stored.

### `uwb_module`

One start, stop, or open stage. `phase` and `result` are `text`. `serial`, `version`, `fields_read`, `fields_written`, `read_back`, and `read_back_reason` are `text`. `profile_saved` and `needs_restore` are `u8`. `set_id` is `text`.

### Not a track record

A still start and a still end still write a `position`. A stop average is deferred and is not specified. Network and fused fixes are not stored. The raw pose is not rewritten into north. Combined-file products (`map_x`, `map_y`, `map_azimuth`, `map_q`) are not written while recording. A breadcrumb is not stored.

## Run line and level line

The user is never asked to type a MAC. A root read of the interface that holds the current Wi-Fi address stores `wifi_iface` and, when that read shows the address in use, `wifi_mac` and `wifi_mac_source`. A factory-only sysfs address is `wifi_mac_factory` and is not copied into `wifi_mac`. The address `02:00:00:00:00:00`, a missing `su`, or a failed read omits `wifi_mac` and sets `wifi_mac_unavailable` true. `dhcp_hostname` is option 12 or option 81 from the DHCP request when that capture has one. It is not copied from `device_label`. An ACK that lacks those options does not clear `dhcp_hostname` and does not set `dhcp_hostname_unavailable`. When the request has neither, or no capture exists, `dhcp_hostname` is omitted and `dhcp_hostname_unavailable` is true. `net_hostname` is stored when a root read can see the kernel hostname. A source the phone does not have is unknown. There is no end line. A torn last line is skipped.

### `run`

`RunInfo.write` adds, when set: `sdk`, `model`, `manufacturer`, `wifi`, `wifi_6ghz`, `rtt`, `uwb`, `uwb_azimuth`, `uwb_elevation`, `ble_scan`, `gnss_measurements`, `barometer`, `step_counter`, `rotation_vector`, `arcore`, `location_services`, `device_label`, `version_name`, `automatic_time`, `scan_timeout_ms`, `rtt_timeout_ms`, `pause_ms`, `ble_window_ms`, `ble_extended`, `ble_active`, `dwell_ms`, `rtt_retry_ms`, `uwb_timeout_ms`, `regdb_version`, `gps_off`, `arcore_off`, `steps_off`, `uwb_ranging`, `ble_record`, `ble_allow`, `ble_reason`, `step_drift_m`, `move_notice_m`, `arcore_scale_min`, `arcore_scale_max`, `gps_pair_factor`, `gps_residual_rms`, `place_write_m`, `place_write_yaw_deg`, `place_write_scale`, `direction_disagree_deg`, `outlier_sigma`, `unknown_z_m`, `venue_max_m`, `rtt_max_stddev_m`, `rtt_min_successes`, `rtt_max_m`, `fit_strong_m`, `fit_weak_m`, `residual_solid_m`, `residual_strong_m`, `residual_weak_m`, `uwb_max_error_m`, `uwb_min_count`, `uwb_off_axis_deg`, `uwb_angle_weight`, `uwb_module_offset_m`, `uwb_module_offset_sigma_m`, `uwb_phone_offset_m`, `uwb_phone_offset_sigma_m`, `rtt_offset_m`, `rtt_offset_sigma_m`, `phone_height_m`, `phone_height_sigma_m`, `tri_degen_err_m`, `uwb_angle_sigma_deg`, `rtt_noise_floor_m`, `uwb_phone_noise_floor_m`, `uwb_module_noise_floor_m`, `tri_drift_slope_sigma`, `tri_3d_min_ranges`, `tri_3d_min_z_spread_m`, `tri_mirror_motion_max_m`, `rssi_min_aps`, `rssi_min_dbm`, `rssi_agree_db`, `field_ut_min`, `field_ut_max`, `wifi_iface`, `wifi_mac`, `wifi_mac_source`, `wifi_mac_factory`, `wifi_mac_unavailable`, `dhcp_hostname`, `dhcp_hostname_unavailable`, `net_hostname`, `scan_throttle`, `scan_throttle_toggle`, `checks`, `at_ap_confirm`, `at_ap_ssid_filter`, `at_ap_bands`, `rtt_at_ap_m`, `at_ap_move_m`, `lldp_listen`, `lldp_timeout_ms`, `ntrip_host`, `ntrip_mount`, `ntrip_interval_ms`, `ntrip_min_interval_ms`, `venue_id`, `venue_name`, `venue_saved_ms`, `venue_source`, and `venue_none`. The ranging offset, height, degeneracy, angle-sigma, noise-floor, combining, 3D-spread, and mirror-motion-limit keys are `planned (Plan 2)` (signed offsets use signed `cm`, sigmas and distances `cmu`/`cm`, angles `cdeg`, counts integer, reusing `unknown_z_m` and `outlier_sigma`). `ntrip_host` and `ntrip_mount` are written when set. The username and the password are not on this line. On API 30 and newer, `scan_throttle` is true or false. Below API 30, `scan_throttle` is omitted and `scan_throttle_toggle` is false. `checks` holds `location_permission`, `camera_permission`, `bluetooth_permission`, `nearby_wifi_permission`, `activity_recognition`, `location_services`, `wifi_on`, `bluetooth_on`, and `battery_unrestricted`, each true or false. `nearby_wifi_permission` is false only on API 33 or newer when nearby Wi-Fi devices are denied, and true on older SDKs. `activity_recognition` is false only on API 29 or newer when activity recognition is denied, and true on older SDKs. `arcore_installed` is in `checks` unless ARCore availability was a transient unknown at start. `arcore_installed` is false when ARCore is not installed, including an unsupported device. `built_in_uwb` is absent when unknown and true or false when present. The ranging setting does not change it. `scan_throttle` stays its own key. `step_drift_m` is the walk setting for that run. The default is 10. `move_notice_m`, `arcore_scale_min`, `arcore_scale_max`, `gps_pair_factor`, and `direction_disagree_deg` are the walk settings at start. Defaults are 2, 0.9, 1.1, 3, and 20. `residual_solid_m`, `residual_strong_m`, and `residual_weak_m` are the closed-form residual limits at start. Defaults are 1, 5, and 15. They grade surveyed radios and other non-GPS constraints. They do not grade GPS. `gps_residual_rms` is the GPS grade limit at start. The default is 1.5. An old run line without the key uses 1.5. `place_write_m`, `place_write_yaw_deg`, and `place_write_scale` are the live write thresholds at start. Defaults are 0.25 m, 1 degree, and 0.5% of scale. An old run line without them uses those defaults. Those thresholds stay on the run line for an old reader. `segment_start` is the placement. `field_ut_min` and `field_ut_max` are the compass field band at start, in microteslas. Defaults are 25 and 65. `gps_off`, `arcore_off`, and `steps_off` are written only as `true`. `ble_window_ms` is the batch window used for that run. `ble_extended` is true when extended advertising was supported, and false when the adapter answered that it was not. `ble_record` is `true` or `false`, the value at start. When `ble_record` is `true`, `ble_allow` is the filter in use at start. An empty array means the list was empty and the walk did not scan. `ble_reason` is `no_list` when `ble_record` is true and `ble_allow` is empty. `ble_reason` is omitted when `ble_record` is false or `ble_allow` has a MAC. When `ble_record` is `false`, `ble_allow` is omitted. A mid-run toggle does not rewrite this line. A chosen venue file writes `venue_id`, `venue_name`, `venue_saved_ms`, and `venue_source`, and omits `venue_none`. None writes `venue_none` true and omits those four. The run line is not rewritten when the level changes. `uwb_azimuth` and `uwb_elevation` are written when a read of `UwbClientSessionScope.rangingCapabilities` succeeds. They are that scope's azimuth and elevation support. The read does not start ranging. No UWB hardware, an unavailable service, or a thrown read omits both keys and does not write false. `uwb` stays the hardware feature flag. The line may include an `association` object. A later run record may set `title`. `app_created` is true when this app created the file. A blank title is omitted.

### `level`

`level_label` when the catalog has a name for this level. A level line stores `ble_record`. While recording is on it carries that level's `ble_allow`, the filter in use. An empty array means the list was empty and the walk did not scan. `ble_reason` is `no_list` when recording is on and that array is empty. `ble_reason` is omitted when recording is off or `ble_allow` has a MAC. When recording is off, `ble_allow` is omitted. A level line records the venue choice for the level being entered. A chosen file writes `venue_id`, `venue_name`, `venue_saved_ms`, and `venue_source`, and omits `venue_none`. None writes `venue_none` true and omits those four. The first fresh fix of that level also writes `gps_origin_lat` and `gps_origin_lon` on a level line. Later fixes on that level do not move the origin. A later level line for that level repeats the same origin. Omitted keys mean no stored origin. The run line and each level line store `map_id`, the floor. The run line is not rewritten.

## Saving a drawing

Saving the drawing does not append a placement. `segment_start` is the placement. The run line is not rewritten.
