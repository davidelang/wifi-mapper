# Wi-Fi Mapper file format

Developer notes. This file stays English. It is not a translation source and it is not a user manual.

A missing value is an omitted key. The file has no JSON null. A real zero is stored as `0`. A bit that is clear is stored as `false`.

## App files

A recorded walk is a document in the one folder the user grants on this phone. The picker opens on Documents and the grant is persistable read and write. A folder that is not on this phone is refused. The file name is the venue when the first level has one, then the levels in the order first entered joined with `+`, then the local start time `YYYY-MM-DD_HHMM`. A level with no stored name uses the first 8 characters of its level id with hyphens removed. Characters outside `A-Za-z0-9._-` become `_`. Each part is capped at 40 characters and the whole base at 120. A second walk in the same minute ends in `_2`, then `_3`. A combined walk uses the fixed token `combined` after the levels and before the date. The `.track` uses that same base. The `run` field inside the file stays a UUID. The list finds that file by reading the folder. There is no index file. A file copied into the folder with another app is listed under the run id inside it. The title is `title` on a run record in that file. A later run record replaces the title. A file this app created stores `app_created`. Adding a level renames that file. A file without `app_created` keeps its name. Changing the name format does not rename files already written. A sibling track, the same base name with `.track`, holds `position`, `gps`, raw `gnss`, phone-UWB `uwb`, `rtcm`, `breadcrumb`, `heading`, raw `uwb_range`, and `uwb_module`. Those records are not in the `.wm`. The official file does not point at the track and is valid without it.

The official file and the track start with a short text header. A new `.wm` and a new `.track` start with `WALK 2`. `walk_open` rejects `WALK 1`, `WMAP 2`, and any other header. This build does not convert an older file and does not keep a second parser. The header states little-endian byte order. `length` is a little-endian `u32` and counts the payload bytes only. The frame is `u32le length`, `u16le type`, `payload[length]`, `u32le crc32`. The CRC32 covers the type `u16` and the payload. The length is not covered. After the header text, two generation slots publish the end offset. Each slot is `u64le end`, `u32le crc32` of those 8 end bytes, and `u32le generation`. The higher valid generation wins. A presence bitmap is little-endian. Bit 0 of byte 0 is field 0. A set bit means the field follows. Compact types are `u8`, `u16`, `u32`, `u64`, `i8`, `i16`, `i32`, `i64`, `f32`, and `f64`. A `bytes` field is `u32le` count then octets. A list is `u32le` count then items. An unknown record whose checksum matches is skipped by its frame length. A reserved slot is type code 30 and is not a schema record. Its payload is `u16` kind, `u32` link, `u32` cap, then two banks. Each bank is `u32le` length, `cap` octets, `u32le` crc32 of the length and the used octets, `u32le` score, and `u32le` generation. Generation 0 is empty. The higher score whose crc matches is the best payload. A torn bank leaves the other bank, and every record after the slot still loads. The walk file does not store a placement in a reserved slot. A scan is not a reserved slot. When the scan's ranging flag is set, each BSSID section includes a fixed 111-byte range blank: RTT status, distance, a presence byte and the distance standard deviation, attempts, successes, the 11mc and 11az flags, and the responder location with a presence byte for altitude; then UWB distance and its accuracy or absent, azimuth and elevation each with accuracy or absent; then one optional 6-byte MAC of the BSSID the range was actually taken against, empty when the range belongs to this section. Status 0 was never filled. Status 1 stores a distance, including zero. Status 2 was attempted with no distance. The blank has no free text and no BSSID field of its own. When ranging is off, the section has no blank. A variable `rest` list follows the BSSID sections and is not sized in advance; error text follows it only on a failed try. A segment block is type 31. It is 1777 bytes: a `u32le` segment id and 9 entries of 197 bytes. It starts blank, and is updated in place. It is not a two-bank slot. A missing number is a clear flag, never a stored 0. A known 0 is the same bytes whether it was written on the first fill or a later one. Variable-length data is not written into the segment block or into a range blank. The header's two generation slots still publish the end offset only after the record bytes are written. A BSSID is 6 octets. An SSID is an 8-bit length then octets; 255 means omitted. RSSI is `i8` dBm. The channel is its own `u8`. The band is the low two bits of a `u8`: 0 is 2.4 GHz, 1 is 5 GHz, 2 is 6 GHz. Bit 2 of that byte is set when a frequency escape follows. Width codes are 0 unknown (the width key is omitted), 1 = 20, 2 = 40 with the secondary above, 3 = 40 with the secondary below, 4 = 80, 5 = 160, 6 = 80+80 plus one extra byte for segment 2's centre channel in the primary's band, 7 = 320-1, 8 = 320-2, 9 = 5, 10 = 10, 11–15 = 1, 2, 4, 8, 16 MHz, 16–19 = 2160, 4320, 6480, 8640, 20–21 = 2160+2160 and 4320+4320, 22–254 decode as reserved, and 255 is always followed by `u32le` width in kHz. Android width numbers 0–5 and −1 are not stored. An on-raster primary stores the channel number and the width code. 5935 MHz is 6 GHz channel 2. 5960 MHz, 5000 MHz, and every 60 GHz frequency escape. The frequency escape is three `u32le` kilohertz values, `freq_khz`, `centre0_khz`, and `centre1_khz`, and 0 means none. A centre that disagrees with the derived centre keeps the width code and escapes the frequency. Code 255 does not by itself escape the frequency. 60 GHz is stored in `u32` kilohertz. Capabilities and information elements are stored in full. One line per record type lists each field's name, type, and unit. `END-HEADER` ends the text. The file is then one stream. A record may cross 64 KiB. There is no page used-length and no continuation part. The end offset is published only after the record bytes are written. Reopen keeps every complete record, truncates at the first bad record, and appends after it. A known record is never dropped. A reader of a finished file maps the bytes on disk, read-only. The writer reserves a `PROT_NONE` virtual range. 64-bit reserves 16 GiB of address space and `posix_fallocate`s only the chunk being mapped, never the whole reserve. When `posix_fallocate` is refused, those reserved bytes are written. 32-bit reserves the largest range that succeeds, at least 512 MiB. A chunk follows about two minutes of the recent rate, rounded up to a power of two and a page, floored at the larger of 4 KiB and four times the largest record so far, and capped at 64 MiB. A record that cannot fit in 64 MiB is full. Readers follow the published end and do not take the writer lock. Unmap happens only on close. The Linux tool built from the same native sources prints one JSON object per `.wm` record and, separately, one per `.track` record. It does not fold the track into scan lines and does not emit one line per scan only. The default stops at the first bad record. `--resync` scans forward for the next valid length, type, and checksum, then reports each skipped range. JSONL is not how the app stores a walk.

`ies`, `vendor` `hex`, BLE `adv`, and RTCM `payload_hex` are raw bytes in the file and lowercase hex on a JSONL line. A BSSID `rssi` is `i8` dBm and `freq_mhz` is `u16` MHz. Clocks that must stay exact integers are `bytes` with unit `i64`. The `walkformat` tool reads an official file, a track file, or both, and writes one JSONL stream ordered by `mono_us`. Each JSONL line has schema `v` 1 and the key names in this document. The app does not read or write that JSONL.

`filesDir/levels.json` is an array. Each object has `id` and, when the level was given a name, `label`.

A floor-plan image is `filesDir/floorplans/<level>.img`. A floor-plan image is not inside the walk file. The matching `filesDir/floorplans/<level>.json` has `tx`, `ty`, `radians`, `scale`, `hidden`, and `pins`. A walk save also stores `source_run` and `frame` for the stretch being saved. `frame` is `ar:<generation>`, `steps`, or `gps`. `source_run` is that source walk's run id. A venue save omits `source_run` and `frame`. An old file with `source_run` and no `frame` is that source's first positioned stretch. The walk's own picture shows the image for the named stretch. The venue picture still shows the stored transform. The pins are in the level frame. Each pin has `x` and `y`. Characters in the level id outside `A-Za-z0-9._-` are replaced with `_` in those two file names. The settled place for the overlay is public storage, in the venue file or referenced by it, with the run and level records pointing at it (see Bookkeeping records). That is not in place yet.

Each venue file is one JSON object in `venue/` inside the granted folder, named by its own `id`, not by the level id. A level may have many files. The object has `id`, `level`, `name`, `saved_ms`, `source`, and the arrays `ssids`, `radios`, `gps`, and `ble`. A venue file may also define `anchors` or separate `nfc` and `qr` arrays, or an `entries` array. The app does not ship a venue file. A real venue file is data: `venue/<id>.json` in the granted folder. The app reads and writes that file. There is no second copy under filesDir. An `entries` row requires `id`, `kind`, `x`, `y`, and `sigma_h`. `kind` is `surveyed`, `measured`, `estimated`, or `planned`. `planned` is not an anchor. A row may set `superseded_by` to the id of the row that replaced it, and `superseded_ms` to the time of that mark. The row stays in the file. Its id, name, and any nfc, qr, or uwb fields stay on that row. The map, placement, and anchor matching skip a superseded row. An older build that saves a venue file drops `superseded_by` and `superseded_ms` because venue JSON is written from known fields only. There is no venue-file migration. `map_id` is the floor and `level` on the file is the venue's level. An empty `level` is left empty. The app does not fill it from the level on screen. `uwb` is the address `rangedUwb` compares to the range address (`ebyte:` plus the logical 4-hex SRC for an Ebyte module, or the hello hash for phone ranging, 16 hex digits of the peer hello hash of `DeviceId`). The file stores one position per device and has no pairwise distance or pair-quality fields. Each anchor object has `id` or `name`, optional `level` or `map_id`, `nfc` (normalized or colon-separated UID or text), `qr` (QR payload), `x`, `y`, `sigma_h`/`radius_m`, and `kind` (`surveyed` or `measured`). Placed non-estimated anchors act as surveyed venue constraints. Unplaced anchors or tags missing from the venue file act as sync-point marks. A file may still carry `origin_id`. The app does not copy a venue file in or out. The file is not inside the walk and not inside `floorplans/`. Characters in the id outside `A-Za-z0-9._-` are replaced with `_`. `ssids` is the marked names. A positioned `radios` entry has `bssid`, `members`, `ssids`, `x`, `y`, `radius_m`, `estimate`, and `source_run`. `members` are the other firm BSSIDs of that radio: the `mbssid` list, a shared non-empty `mld`, and an `rnr` neighbor whose `colocated` bit is set when that BSSID was heard. `same_ssid` or `ess_colocated` alone does not add a member. A guessed AP is not stored in `members` or anywhere else in the walk or venue file. `estimate` false is a surveyed pin. `estimate` true is a saved estimate. A radio with a real BSSID and with `x`, `y`, and `radius_m` all omitted is kept, and `estimate` is omitted on that row. It is known and not placed. It is not an anchor and it is not drawn. A row with some but not all of `x`, `y`, and `radius_m` is skipped. Each `gps` entry is one fresh satellite fix and has `time_ms`, `lat`, `lon`, `accuracy_m`, `x`, and `y`. The same `time_ms` is stored once. Each `ble` entry has `address`, plus `x` and `y` only when both are finite. A venue `ble` entry with no position is not an anchor. It is not drawn and a fit does not use it. `buildVenue` does not create `ble` entries and does not invent an unpositioned radio. Saving the building writes the built radios and ssids into the selected file and keeps that file's `ble` list. It keeps an unpositioned radio whose BSSID the new build did not write with a position, and drops it when the build writes that BSSID with a position. Saving this file does not write `map_x`, `map_y`, or any other key into a walk.

These are preference files, not walk lines:

- `walk_settings` stores `scan_timeout_ms`, `rtt_timeout_ms`, `pause_ms`, `dwell_ms`, `rtt_retry_ms`, `uwb_timeout_ms`, `ble_window_ms`, `gps`, `steps`, `arcore`, `ble_record`, `gps_anchor_m`, `step_drift_m`, `move_notice_m`, `arcore_scale_min`, `arcore_scale_max`, `gps_pair_factor`, `gps_residual_rms`, `direction_disagree_deg`, `outlier_sigma`, `venue_max_m`, `rtt_max_stddev_m`, `rtt_min_successes`, `rtt_max_m`, `fit_strong_m`, `fit_weak_m`, `residual_solid_m`, `residual_strong_m`, `residual_weak_m`, `uwb_max_error_m`, `uwb_min_count`, `uwb_off_axis_deg`, `uwb_angle_weight`, `rssi_min_aps`, `rssi_min_dbm`, `rssi_agree_db`, `field_ut_min`, `field_ut_max`, `green_dbm`, `yellow_dbm`, `orange_dbm`, `contention_floor_dbm`, `contention_margin_db`, `contention_tint`, `hide_on_map`, `hidden_ssids`, `hidden_bssids`, `at_ap_confirm`, `at_ap_ssid_filter`, `at_ap_bands`, `rtt_at_ap_m`, `at_ap_move_m`, `lldp_listen`, `lldp_timeout_ms`, `ntrip_host`, `ntrip_port`, `ntrip_mount`, `ntrip_interval_ms`, and `ntrip_min_interval_ms`. `at_ap_confirm`, `at_ap_ssid_filter`, and `lldp_listen` default on. `hide_on_map` defaults on. It is the display filter for the hidden lists. Turning it off does not clear `hidden_ssids` or `hidden_bssids`. `at_ap_bands` defaults to `2.4,5,6`. `rtt_at_ap_m` defaults to 8. `at_ap_move_m` defaults to 2. `lldp_timeout_ms` defaults to 10000. `step_drift_m` defaults to 10. `move_notice_m` defaults to 2. `arcore_scale_min` defaults to 0.9 and `arcore_scale_max` defaults to 1.1. `gps_pair_factor` defaults to 3. `gps_residual_rms` defaults to 1.5. `direction_disagree_deg` defaults to 20. `outlier_sigma` defaults to 3. `venue_max_m` defaults to 100. `rtt_max_stddev_m` defaults to 2. `rtt_min_successes` defaults to 1. `rtt_max_m` defaults to 25. `fit_strong_m` defaults to 5. `fit_weak_m` defaults to 15. `residual_solid_m` defaults to 1. `residual_strong_m` defaults to 5. `residual_weak_m` defaults to 15. `uwb_max_error_m` defaults to 1. `uwb_min_count` defaults to 3. `uwb_off_axis_deg` defaults to 60. `uwb_angle_weight` defaults to 1. `rssi_min_aps` defaults to 4. `rssi_min_dbm` defaults to −82. `rssi_agree_db` defaults to 10. It is how far steps may run, in meters, after the last camera or in-threshold GPS fix before steps stop being a good position. `field_ut_min` defaults to 25 and `field_ut_max` defaults to 65. A missing `gps`, `steps`, or `arcore` value follows the phone. A missing `ble_record` is on when the picked venue file's `ble` list has a MAC, and off when that list is empty or none is picked. A stored true or false wins on every level. `ble_window_ms` is the Bluetooth batch window. The choices are 1, 2, 5, and 10 seconds. The default is 1000 ms. `ntrip_port` defaults to 2101. `ntrip_interval_ms` defaults to 180000. `ntrip_min_interval_ms` defaults to 60000. An empty `ntrip_host` means no fetch. The password is not in the walk file.
- `ntrip_credentials` stores `ntrip_username` and `ntrip_password`. It is excluded from backup. A value still in `walk_settings` is copied once and then removed. Host, port, and mount stay in `walk_settings`.
- `walk_library` stores `recording_folder`. The folder may be built-in storage, an SD card, or the Documents root on this phone. The older read-only `tree` grant is not this folder. A failed scan or failed ranging try is written into the walk file as the sample that would have been written, with the error text at the end of the record.
- `device_id` stores `id`, written once. `device_id` is excluded from backup.
- `tips` stores `tip_record` as `STATE|time|token`.

## Record layouts

This section lists the layout of each file and record as settled on 2026-12-09.
The sections after it describe what each field means.
Where code at the time of writing differs from this section, this section is the layout.

### Files

| File | Header | Holds |
| --- | --- | --- |
| `<base>.wm` (walk file) | text header `WALK 2`, field lines per record type, `END-HEADER`, two generation slots | `run`, `level`, `scan` (sample), `association`, `uwb_state`, `mark` (anchor record), `ble_state`, and one segment-start block per segment |
| `<base>.track` (optional debug file) | same header form | `position`, `gps`, `gnss`, `uwb`, `uwb_range`, `uwb_module`, `breadcrumb`, `heading`, `rtcm` |

Every record is framed as `u32le length`, `u16le type`, `payload[length]`, `u32le crc32` of the type and the payload.
The walk file holds everything needed to open, draw, and place a walk.
Nothing that opens or places a walk reads the track file.

`.wm` type codes:

| Code | Record | Kind |
| --- | --- | --- |
| 1 | `run` | bookkeeping |
| 2 | `level` | bookkeeping |
| 5 | `scan` | sample |
| 7 | `association` | event, includes LLDP |
| 8 | `uwb_state` | event |
| 9 | `mark` | anchor record |
| 12 | `ble_state` | event |
| 31 | segment-start block | fixed block, not a schema record |

Codes 3, 4, 6, 10, 11 and 30 are not written in the `.wm`.
There is no `position`, `gps`, `uwb`, `rtcm`, `ble`, `rtt`, `lldp`, `north_align`, `placement`, `placement_save`, `placement_error`, `scan_attempt`, or `rtt_attempt` record in the `.wm`.

`.track` type codes:

| Code | Record | Holds |
| --- | --- | --- |
| 1 | `position` | ARCore pose trail and steps-only ticks between samples |
| 2 | `gps` | each GPS fix and each code-differential fix, with the RTCM correction used for that fix |
| 3 | `gnss` | raw satellite measurements, one epoch |
| 4 | `uwb` | one phone UWB sighting |
| 5 | `uwb_range` | one Ebyte module line |
| 6 | `breadcrumb` | net change since the previous position |
| 7 | `uwb_module` | one Ebyte module start, stop, or open stage |
| 8 | `heading` | one compass sample |
| 9 | `rtcm` | one RTCM message |

Schema records other than the fill-in areas below use the presence-bitmap encoding described under App files.
The fill-in areas are the segment-start block, the location block, and the per-BSSID range blank.

### Fill-in areas

Every fill-in area is made of fixed-size typed fields.
No fill-in area holds a variable-length blob.
Each number is one flag byte followed by its value.
Flag 1 means the value is known.
Flag 0 means unknown, and the value bytes are zero and are not read.
A missing value is never stored as 0.
A known 0 is flag 1 and the value 0.
A field filled when the record is first written is the same bytes as that field filled later.
Text in a fill-in area is fixed length, zero padded.
All values are little-endian.

Field sizes:

| Field type | Bytes |
| --- | --- |
| `f64` (IEEE double) | 1 flag + 8 = 9 |
| `i64` | 1 flag + 8 = 9 |
| `i32` | 1 flag + 4 = 5 |
| `u8` (code or bool) | 1 flag + 1 = 2 |
| pose | 1 flag + 7 × `f64` (`tx`, `ty`, `tz`, `qx`, `qy`, `qz`, `qw`) = 57; the one flag covers all seven |

### Segment-start block (type 31)

One per segment.
Reserved at walk start and at each ARCore restart, updated in place through the mapped file.
It is the best estimate so far and can be filled in later.
It is not a two-bank slot.
Payload is 1777 bytes: `u32le` segment id, then 9 entries of 197 bytes.
Entry `n` starts at payload offset `4 + 197 × n`.

| Entry | Source | x, y, z | azimuth, elevation |
| --- | --- | --- | --- |
| 0 | GPS | latitude deg, longitude deg, altitude m | bearing deg true north |
| 1 | compass | unknown (no position) | azimuth = phone-top magnetic heading minus ARCore phone-top yaw, rad |
| 2 | RTT position | venue m | unknown |
| 3 | phone-UWB position | venue m | azimuth and elevation deg, phone-relative, as reported |
| 4 | module-UWB position | venue m | unknown (module sends no direction) |
| 5 | anchor / known-location position | venue m | unknown |
| 6 | walk-or-step position | m, relative movement | unknown |
| 7 | bridge from the previous segment | previous segment's ARCore translation, m | azimuth = previous segment's phone-top yaw, rad |
| 8 | composite / calculated position | venue m | as calculated |

ARCore is not an entry.
Its pose is the frame the other entries are projected into.
Entries 2 to 6 and 8 stay unknown until a calculation fills them.
Values are stored as measured, not converted.

Layout of each 197-byte entry:

| Offset | Bytes | Field | Type | Meaning |
| --- | --- | --- | --- | --- |
| 0 | 9 | `x` | f64 | see entry table |
| 9 | 9 | `y` | f64 | see entry table |
| 18 | 9 | `z` | f64 | see entry table |
| 27 | 9 | `accuracy` | f64 | error of the fix itself, the source's own accuracy, m |
| 36 | 9 | `azimuth` | f64 | see entry table |
| 45 | 9 | `azimuth_accuracy` | f64 | same unit as `azimuth` |
| 54 | 9 | `elevation` | f64 | see entry table |
| 63 | 9 | `elevation_accuracy` | f64 | same unit as `elevation` |
| 72 | 9 | `time_us` | i64 | time of the fix, elapsed-realtime µs |
| 81 | 57 | `ar_x`, `ar_y`, `ar_z`, `ar_qx`, `ar_qy`, `ar_qz`, `ar_qw` | pose | ARCore pose used to project the fix back to the segment start, segment frame |
| 138 | 9 | `ar_error` | f64 | error from backtracking the fix to the segment start, m |
| 147 | 5 | `generation` | i32 | ARCore generation (compass entry) |
| 152 | 9 | `field_ut` | f64 | magnetic field strength, µT (compass entry) |
| 161 | 9 | `heading_spread` | f64 | heading spread, rad (compass entry) |
| 170 | 9 | `rtcm_shift_east_m` | f64 | east shift of the fix from the differential correction, m (GPS entry) |
| 179 | 9 | `rtcm_shift_north_m` | f64 | north shift, m (GPS entry) |
| 188 | 9 | `rtcm_shift_up_m` | f64 | height (up) shift, m (GPS entry) |

The three `rtcm_shift_*` fields are the same RTCM coordinate shift the location block stores with its GPS fix, so the correction is stored with the fix wherever the fix is stored. They are known only on entry 0 (GPS) when the fix is code differential. In every other entry they are unknown. Every entry has the same 197 bytes so the block stays uniform.
The block has no frame field.
The segment id says which segment's ARCore coordinates a pose is in.
On review, each segment is placed from its block; when nothing else is known, the bridge entry is the position.
A computed placement is written into these position fields, not into a separate record.

### Location block

One location block is on every sample (`scan`), every anchor record (`mark`, which also has a second block for the press position), and every `association`.
It holds every location source as far as each is known, with accuracy for each.
Android network and fused fixes are not in this block and are not stored.
It does not hold GNSS satellite detail, UWB, BLE, or NAN; those are track data or sample data.
Total size is 1678 bytes, in this order:

| Offset | Bytes | Entry |
| --- | --- | --- |
| 0 | 205 | GPS fix, with the RTCM coordinate shift |
| 205 | 66 | ARCore pose |
| 271 | 66 | corrected pose (reserved) |
| 337 | 70 | compass |
| 407 | 54 | steps |
| 461 | 9 | barometer |
| 470 | 26 | trail summary |
| 496 | 197 | RTT position (reserved) |
| 693 | 197 | phone-UWB position (reserved) |
| 890 | 197 | module-UWB position (reserved) |
| 1087 | 197 | anchor / known-location position (reserved) |
| 1284 | 197 | walk-or-step position (reserved) |
| 1481 | 197 | composite position (reserved) |

The six reserved position entries use the 197-byte segment entry layout above and stay unknown until calculated.
Space is reserved for a second pose, the corrected pose, beside the raw ARCore pose. It is left unknown. This build does not calculate it. Recorded poses stay in the raw segment coordinates.

GPS fix entry: 178 bytes of fix fields followed by the RTCM coordinate shift below, 205 bytes in all.

| Offset | Bytes | Field | Type | Meaning |
| --- | --- | --- | --- | --- |
| 0 | 9 | `lat` | f64 | deg |
| 9 | 9 | `lon` | f64 | deg |
| 18 | 9 | `accuracy_m` | f64 | horizontal 68% radius, m |
| 27 | 9 | `altitude_m` | f64 | m |
| 36 | 9 | `vertical_accuracy_m` | f64 | m |
| 45 | 9 | `speed_mps` | f64 | m/s |
| 54 | 9 | `speed_accuracy_mps` | f64 | m/s |
| 63 | 9 | `bearing_deg` | f64 | deg, true north |
| 72 | 9 | `bearing_accuracy_deg` | f64 | deg |
| 81 | 9 | `time_ms` | i64 | fix UTC ms |
| 90 | 9 | `elapsed_realtime_ms` | i64 | fix elapsed realtime, ms |
| 99 | 2 | `mock` | u8 | bool |
| 101 | 2 | `source` | u8 | 0 platform provider, 1 code differential |
| 103 | 57 | `ar_pose` | pose | ARCore pose at the fix |
| 160 | 9 | `ar_error_m` | f64 | backtrack error, m |
| 169 | 9 | `rtcm_age_ms` | i64 | age of the RTCM correction used for a differential fix |

The RTCM correction used for a differential fix belongs with that fix, as part of its accuracy information.
In the location block it is stored as the final correction, which is the coordinate shift, as listed below.
The per-satellite correction data and the raw RTCM messages stay in the track file.

RTCM correction stored with a GPS fix in the location block:

The walk file stores the final correction, which is the coordinate shift the differential correction applies to the fix.
The per-satellite correction data is stored in the track file, with the raw RTCM messages, as `rtcm` records and on the track `gps` record, the same way the walk file keeps a GPS position while the track keeps the full satellite data.
The correction for a satellite is the base pseudorange minus the geometric range from the base to that satellite, minus the mean of those differences over the satellites (the base clock removed), in meters.
The base antenna height, when the base provides it (RTCM 1006), is part of the raw RTCM data in the track file.
The coordinate shift is unknown when the fix is not a code-differential fix.

| Offset | Bytes | Field | Type | Meaning |
| --- | --- | --- | --- | --- |
| 178 | 9 | `rtcm_shift_east_m` | f64 | east shift of the fix from the differential correction, m |
| 187 | 9 | `rtcm_shift_north_m` | f64 | north shift, m |
| 196 | 9 | `rtcm_shift_up_m` | f64 | height (up) shift, m |

ARCore entry, 66 bytes:

| Offset | Bytes | Field | Type | Meaning |
| --- | --- | --- | --- | --- |
| 0 | 2 | `tracking` | u8 | 0 tracking, 1 paused, 2 stopped |
| 2 | 2 | `tracking_failure` | u8 | platform failure reason code |
| 4 | 5 | `generation` | i32 | segment id |
| 9 | 57 | `pose` | pose | raw pose, segment frame |

Corrected pose entry, 66 bytes: `pose` (57) at 0, `accuracy_m` f64 (9) at 57.

Compass entry, 70 bytes:

| Offset | Bytes | Field | Type | Meaning |
| --- | --- | --- | --- | --- |
| 0 | 9 | `heading` | f64 | phone-top magnetic heading minus ARCore phone-top yaw, rad |
| 9 | 9 | `accuracy_rad` | f64 | rad |
| 18 | 5 | `generation` | i32 | ARCore generation |
| 23 | 9 | `field_ut` | f64 | µT |
| 32 | 9 | `spread_rad` | f64 | heading spread, rad |
| 41 | 9 | `magnetic_heading` | f64 | phone-top magnetic heading, rad clockwise from magnetic north |
| 50 | 9 | `magnetic_heading_accuracy_rad` | f64 | rad |
| 59 | 9 | `declination_deg` | f64 | deg |
| 68 | 2 | `declination_source` | u8 | 0 gps, 1 network, 2 last_known, 3 venue |

Steps entry, 54 bytes:

| Offset | Bytes | Field | Type | Meaning |
| --- | --- | --- | --- | --- |
| 0 | 9 | `raw` | i64 | step counter |
| 9 | 9 | `x` | f64 | m east, relative |
| 18 | 9 | `y` | f64 | m north, relative |
| 27 | 9 | `heading` | f64 | magnetic rad |
| 36 | 9 | `step_length_m` | f64 | m |
| 45 | 9 | `step_drift_m` | f64 | step distance since the last good camera or GPS position, m |

Barometer entry, 9 bytes: `pressure_hpa` f64.

Trail summary, 26 bytes:

| Offset | Bytes | Field | Type | Meaning |
| --- | --- | --- | --- | --- |
| 0 | 2 | `good_source` | u8 | 0 arcore, 1 steps, 2 gps |
| 2 | 2 | `gps_updating` | u8 | bool |
| 4 | 2 | `arcore_updating` | u8 | bool |
| 6 | 2 | `steps_updating` | u8 | bool |
| 8 | 9 | `gps_east_m` | f64 | m east of the level's GPS origin |
| 17 | 9 | `gps_north_m` | f64 | m north of the level's GPS origin |

The trail summary is this sample's east and north and which sources were updating. It does not list fixes from between samples. A walk-file GPS fix stores its coordinates, its error estimate, and, when the fix is code-differential, the coordinate shift. The track stores the satellites heard and the detailed correction data: the raw RTCM messages and the per-satellite corrections.
The walk file has no stop record and no stop field.
Pose data is in the segment's ARCore frame.
GPS is real-world.
The compass is relative to magnetic north.
Steps are relative movement.
Venue and anchor positions are in venue coordinates.
There is no frame field.

### Sample (`scan`, type 5)

One record per sample, written once when the range window ends.
Nothing from a sample goes into a separate record.
In order:

1. Record header fields: `v`, `seq`, `device`, `run`, `level`, `utc_ms`, `mono_us`, `gps_utc_offset_s`, `level_prompt`, `segment_id`.
2. Sample fields: `how`, `duration_us`, `dropped`, `requested_us`, `cached`, `results_updated`, `ranging`, `compass_heading_rad`, `compass_uncertainty_rad`, and the `association` object.
3. Location block, 1678 bytes, shared by everything in the sample.
4. BSSID sections: `u32le` count, then one section per heard BSSID.
5. Rest of the sample: `u32le` count, then one entry per item tied to no BSSID.
6. Error text, only on a failed scan or failed ranging try, after everything else.

Fields in parts 1 and 2 use the presence-bitmap encoding.

BSSID section:

| Part | Bytes | Meaning |
| --- | --- | --- |
| `bssid` | 6 | MAC octets |
| `ssid` | 1 + n | length (255 = omitted), then octets |
| `rssi` | 1 | i8 dBm |
| channel | 1 | u8 |
| band byte | 1 | low two bits band (0 2.4 GHz, 1 5 GHz, 2 6 GHz); bit 2 = frequency escape follows |
| width code | 1 | width code as above; code 6 adds 1 byte, segment 2 centre channel; code 255 adds `u32le` width kHz |
| frequency escape | 0 or 12 | `freq_khz`, `centre0_khz`, `centre1_khz`, each `u32le`, when the escape bit is set |
| `capabilities` | 2 + n | `u16le` length (65535 = omitted), then text |
| `ies` | 4 + … | `u32le` count (0xffffffff = omitted), then per element `u16le` id, `u16le` length, octets |
| range blank | 111 | only when the sample's `ranging` flag is set |
| tail | bitmap + fields | presence bitmap, then the present fields of `heard_us`, `standard`, `chains`, `rnr`, `mbssid`, `mld`, `vendor`, `ap_name`, `ap_name_source`, `beacon_radio`, `beacon_label`, `beacon_x`, `beacon_y`, `beacon_floor`, `beacon_version`, `beacon_position`, `beacon_position_reason`, `punct_bitmap` |

RTT for that BSSID, and a UWB range to a device whose beacon was heard, including a `uwbXXXX` SSID, are in that section's range blank.

Range blank, 111 bytes:

| Offset | Bytes | Field | Type | Meaning |
| --- | --- | --- | --- | --- |
| 0 | 1 | RTT status | u8 | 0 never filled, 1 distance stored (including 0), 2 tried with no distance |
| 1 | 8 | `distance_m` | f64 | RTT distance |
| 9 | 1 | has stddev | u8 | presence |
| 10 | 8 | `distance_stddev_m` | f64 | |
| 18 | 2 | `attempts` | u16 | |
| 20 | 2 | `successes` | u16 | |
| 22 | 1 | `11mc` | u8 | bool |
| 23 | 1 | `11az` | u8 | bool |
| 24 | 1 | has responder location | u8 | presence |
| 25 | 8 | `latitude` | f64 | deg |
| 33 | 8 | `longitude` | f64 | deg |
| 41 | 1 | has altitude | u8 | presence |
| 42 | 8 | `altitude_m` | f64 | m |
| 50 | 1 | UWB status | u8 | 0 never filled, 1 distance stored, 2 tried with no distance |
| 51 | 8 | UWB `distance_m` | f64 | |
| 59 | 1 + 8 | `accuracy_m` | presence + f64 | |
| 68 | 1 + 8 | `azimuth_deg` | presence + f64 | phone-relative |
| 77 | 1 + 8 | `azimuth_accuracy_deg` | presence + f64 | |
| 86 | 1 + 8 | `elevation_deg` | presence + f64 | phone-relative |
| 95 | 1 + 8 | `elevation_accuracy_deg` | presence + f64 | |
| 104 | 1 | has via | u8 | presence |
| 105 | 6 | `via_bssid` | MAC | BSSID the RTT range was actually taken against |

Rest entry fields: `kind`, `name`, `distance_m`, `accuracy_m`, `azimuth_deg`, `azimuth_accuracy_deg`, `elevation_deg`, `elevation_accuracy_deg`, `compass_heading_rad`, `orient_qx`, `orient_qy`, `orient_qz`, `orient_qw`, `orient_frame`, `rssi`, `adv`, `mono_us`, `tx_power`, `placement`, `is_connectable`, `primary_phy`, `secondary_phy`, `advertising_sid`, `scan_tx_power`, `periodic_advertising_interval`, `data_status`, and `during_pause`.

| `kind` | `name` | Holds |
| --- | --- | --- |
| `phone` | the peer's hello hash | phone UWB range with no heard beacon: distance, azimuth and elevation as reported, compass heading, orientation |
| `module` | the module address | module UWB range with no `uwbXXXX` beacon in the sample: distance and its accuracy (unknown when the module reports none) |
| `ble` | the advertiser address | one BLE advertisement heard with the sample: `rssi`, `adv`, `mono_us`, `tx_power`, `placement`, and the scan-result fields |
| `nan` | the NAN peer address | `distance_m` and `rssi` |

Error text: a failed scan (refused or timed out) or a failed ranging try writes the sample that would have been written, filled with the data it has, with the error text at the end.
The error text field is variable length.

### Anchor record (`mark`, type 9)

"I am at a known place": at an AP, a QR code, an NFC tag, or a manual location.
In order: the record header fields; the identifying fields; `pos_start`, a location block for the press position; the location block for the end position.
It holds none of the heard data (no BSSID sections, no rest).

Identifying fields: `mark_label`, `mark_source` (`nfc`, `qr`, or omitted for manual), `nfc_uid`, `mark_bssid`.
An at-AP mark adds `chosen_bssid`, `proposed_bssid`, `rank`, `override`, `identity_method`, `candidates`, `scan_seq`, `scan_age_ms`, `moved`, `outcome`, `bssid_mismatch`, `rdns`, `rdns_outcome`, `rdns_reason`, `lldp_chassis`, `lldp_port`, and `lldp_system`.

### Event records

| Record | Fields |
| --- | --- |
| `association` (7) | header fields; `association` object (`associated`, `ssid_unreadable`, `ssid`, `bssid`, `rssi`, `freq_mhz`, `addresses`, `ptr`, `ptr_outcome`, `ptr_reason`, `domains`, `dhcp_outcome`, `dhcp`, `dhcp_hostname`, `dhcp_hostname_unavailable`); LLDP fields `mark_bssid`, `lldp_chassis`, `lldp_port`, `lldp_system`, `lldp_iface`, `lldp_src`, `lldp_ssid`; location block |
| `uwb_state` (8) | header fields; `uwb_ranging` |
| `ble_state` (12) | header fields; `reason` (`screen_off`, `screen_on`, `start_failed`); `error` (platform scan failure code) |

### Bookkeeping records

`run` (1): header fields; walk id, title, `app_created`, device details, and the settings in force, as listed under `run` below.
When the venue file holds or references the overlay, the run record points at that venue file.

`level` (2): header fields; `level_label`, the venue choice, the GPS origin, the BLE list, `map_id`, and the overlay used on that level.

The overlay (floor-plan image) and its placement (`tx`, `ty`, `radians`, `scale`, `hidden`, `pins`) belong in public storage, in the venue file or referenced by it, so that walks do not each carry a copy.
That is not in place yet: the image and its placement are still `filesDir/floorplans/<level>.img` and `.json` in app storage, and the run and level records do not yet have an overlay field.
The overlay field names are not fixed yet.

### Track records

| Code | Record | Fields |
| --- | --- | --- |
| 1 | `position` | header fields; the pose trail position (pose, steps, GPS, compass, barometer); `uncertainty_m`; `segment_id` |
| 2 | `gps` | header fields; the fix (fields as the fix entry); `segment_id`; the raw RTCM messages used for that fix: `received_ms`, `age_ms`, `payload_hex`, `gga`; the per-satellite correction data |
| 3 | `gnss` | header fields; `gnss` object (clock fields and one satellite list per constellation) |
| 4 | `uwb` | header fields; `address` (hello hash), `distance_m`, `rssi`, `azimuth_deg`, `azimuth_frame`, `elevation_deg`, `elevation_frame`, `heading`, `map_azimuth_deg`, `orient_qx`, `orient_qy`, `orient_qz`, `orient_qw`, `orient_frame`; `segment_id` |
| 5 | `uwb_range` | header fields; `raw`, `qual`, `address`, `distance_cm`, `distance_m`, `db`, `slot`, `role`, `buffered`, `stale`, `set_id`; `segment_id` |
| 6 | `breadcrumb` | header fields; `dx_m`, `dy_m`, `dz_m`, `heading_change_rad`, `elapsed_ns`, `uncertainty_m`, `segment_id` |
| 7 | `uwb_module` | header fields; `phase`, `serial`, `version`, `fields_read`, `fields_written`, `read_back`, `read_back_reason`, `result`, `profile_saved`, `needs_restore`, `set_id` |
| 8 | `heading` | header fields; `heading`, `heading_frame`, `heading_accuracy_rad`, `segment_id` |
| 9 | `rtcm` | header fields; `received_ms`, `age_ms`, `payload_hex`, `error`, `gga` |

Track records use the presence-bitmap encoding.
The pose trail between samples is kept in memory during the walk and written here only when the track is on.

### Corrected pose

The corrected pose is reserved beside the raw ARCore pose and left unknown. This build does not calculate it. Recorded poses stay in the raw segment coordinates.

## Walk lines

The official file stores `run`, `level`, `scan`, `association`, `uwb_state`, `mark`, and `ble_state`. A segment block, type 31, is reserved at walk start and at each ARCore restart and is updated in place. It is not a schema record. The track stores `position`, `gps`, `gnss`, phone-UWB `uwb`, `uwb_range`, `uwb_module`, `breadcrumb`, `heading`, and `rtcm`. The `.wm` does not contain `north_align`, a separate `position`, `gps`, `uwb`, or `ble` record, `lldp`, `placement`, `placement_save`, `placement_error`, `scan_attempt`, or `rtt_attempt`. `rtt` stays on the heard BSSID section of the scan. A phone UWB range to a beacon that was heard is in that BSSID's section. A phone range with no beacon, a module range with no beacon, BLE advertisements, and NAN are in the scan's `rest` list. An Ebyte module line is its own `uwb_range` track record, and the module start, stop, and open stages are each a `uwb_module` track record. There is no end line. A torn last record is skipped. Earlier records still load. Raw samples are unchanged: `tx`, `tz`, step `x` and `y`, and `heading` stay as recorded. The map draws scan poses, not a path between scans. Ordinary open, draw, and place read the `.wm` only. Each segment is placed from its segment-start block. When no other entry in that block is known, the bridge is the position. A finished file is not rewritten. `dwell_ms` stays unused. Schema `v` on a record stays 1.

The app passes field values. Native code writes `v`, `seq`, `type`, `device`, `run`, `level`, `utc_ms`, and `mono_us` on every record. Schema `v` stays 1. `gps_utc_offset_s` is written when the clocks have a GPS-UTC offset. JSON is not how a walk is stored or loaded.

The user is never asked to type a MAC. A root read of the interface that holds the current Wi-Fi address stores `wifi_iface` and, when that read shows the address in use, `wifi_mac` and `wifi_mac_source`. A factory-only sysfs address is `wifi_mac_factory` and is not copied into `wifi_mac`. The address `02:00:00:00:00:00`, a missing `su`, or a failed read omits `wifi_mac` and sets `wifi_mac_unavailable` true. `dhcp_hostname` is option 12 or option 81 from the DHCP request when that capture has one. It is not copied from `device_label`. An ACK that lacks those options does not clear `dhcp_hostname` and does not set `dhcp_hostname_unavailable`. When the request has neither, or no capture exists, `dhcp_hostname` is omitted and `dhcp_hostname_unavailable` is true. `net_hostname` is stored when a root read can see the kernel hostname. A source the phone does not have is unknown. There is no end line. A torn last line is skipped.

An older `rtt` line may still carry `scan_seq`, the `seq` of the scan in that same source file. An older `lldp` line may still carry `mark_seq`, the `seq` of the mark in that same source file. A reader still loads `scan_seq`, `mark_seq`, and a `ble` array inside an old snapshot. A combined file keeps those numbers, sets `source_run` to the original run id, and sets `run` to the new id. A reader joins a record on `source_run` plus `seq`. A line with no `source_run` uses its `run`. `scan_seq` and `mark_seq` still mean the sequence number inside that same source. A miss does not use another source's line.

`map_x` and `map_y` are written on a combined file for a positioned record. `map_azimuth_deg` is written only on a combined UWB line that has a map direction. On a camera stretch (`ar:<generation>`) it is that stretch's ARCore yaw at or before the line, plus `azimuth_deg`, then the similarity rotation. It does not use compass heading. No pose on a camera stretch omits `map_azimuth_deg`. A steps or GPS stretch uses compass heading plus `azimuth_deg`. `map_qx`, `map_qy`, `map_qz`, and `map_qw` are written on a combined pose when that stretch's similarity rotation is not zero. Raw `qx`, `qy`, `qz`, and `qw` stay. Translation and scale do not turn them. A zero rotation omits the `map_q` keys. A recorded walk does not gain those from alignment. `RecordedLine.toJson` also emits `source_run`, `map_x`, and `map_y` when those fields are already set.

### `run`

`RunInfo.write` adds, when set: `sdk`, `model`, `manufacturer`, `wifi`, `wifi_6ghz`, `rtt`, `uwb`, `uwb_azimuth`, `uwb_elevation`, `ble_scan`, `gnss_measurements`, `barometer`, `step_counter`, `rotation_vector`, `arcore`, `location_services`, `device_label`, `version_name`, `automatic_time`, `scan_timeout_ms`, `rtt_timeout_ms`, `pause_ms`, `ble_window_ms`, `ble_extended`, `ble_active`, `dwell_ms`, `rtt_retry_ms`, `uwb_timeout_ms`, `regdb_version`, `gps_off`, `arcore_off`, `steps_off`, `uwb_ranging`, `ble_record`, `ble_allow`, `ble_reason`, `step_drift_m`, `move_notice_m`, `arcore_scale_min`, `arcore_scale_max`, `gps_pair_factor`, `gps_residual_rms`, `place_write_m`, `place_write_yaw_deg`, `place_write_scale`, `direction_disagree_deg`, `outlier_sigma`, `venue_max_m`, `rtt_max_stddev_m`, `rtt_min_successes`, `rtt_max_m`, `fit_strong_m`, `fit_weak_m`, `residual_solid_m`, `residual_strong_m`, `residual_weak_m`, `uwb_max_error_m`, `uwb_min_count`, `uwb_off_axis_deg`, `uwb_angle_weight`, `rssi_min_aps`, `rssi_min_dbm`, `rssi_agree_db`, `field_ut_min`, `field_ut_max`, `wifi_iface`, `wifi_mac`, `wifi_mac_source`, `wifi_mac_factory`, `wifi_mac_unavailable`, `dhcp_hostname`, `dhcp_hostname_unavailable`, `net_hostname`, `scan_throttle`, `scan_throttle_toggle`, `checks`, `at_ap_confirm`, `at_ap_ssid_filter`, `at_ap_bands`, `rtt_at_ap_m`, `at_ap_move_m`, `lldp_listen`, `lldp_timeout_ms`, `ntrip_host`, `ntrip_mount`, `ntrip_interval_ms`, `ntrip_min_interval_ms`, `venue_id`, `venue_name`, `venue_saved_ms`, `venue_source`, and `venue_none`. `ntrip_host` and `ntrip_mount` are written when set. The username and the password are not on this line. On API 30 and newer, `scan_throttle` is true or false. Below API 30, `scan_throttle` is omitted and `scan_throttle_toggle` is false. `checks` holds `location_permission`, `camera_permission`, `bluetooth_permission`, `nearby_wifi_permission`, `activity_recognition`, `location_services`, `wifi_on`, `bluetooth_on`, and `battery_unrestricted`, each true or false. `nearby_wifi_permission` is false only on API 33 or newer when nearby Wi-Fi devices are denied, and true on older SDKs. `activity_recognition` is false only on API 29 or newer when activity recognition is denied, and true on older SDKs. `arcore_installed` is in `checks` unless ARCore availability was a transient unknown at start. `arcore_installed` is false when ARCore is not installed, including an unsupported device. `built_in_uwb` is absent when unknown and true or false when present. The ranging setting does not change it. `scan_throttle` stays its own key. `step_drift_m` is the walk setting for that run. The default is 10. `move_notice_m`, `arcore_scale_min`, `arcore_scale_max`, `gps_pair_factor`, and `direction_disagree_deg` are the walk settings at start. Defaults are 2, 0.9, 1.1, 3, and 20. `residual_solid_m`, `residual_strong_m`, and `residual_weak_m` are the closed-form residual limits at start. Defaults are 1, 5, and 15. They grade surveyed radios and other non-GPS constraints. They do not grade GPS. `gps_residual_rms` is the GPS grade limit at start. The default is 1.5. An old run line without the key uses 1.5. `stop_corr_source` is `estimated` or `time`, frozen at start. The default is `estimated`. `gps_corr_time_s` is the stop correlation time constant in seconds. The default is 30. `stop_corr_min_fixes` is the minimum fix count before an estimated lag-1 correlation replaces that time constant. The default is 10. An old run line without these three uses those defaults. The live solver uses these run-line values from the start of the walk. `place_write_m`, `place_write_yaw_deg`, and `place_write_scale` are the live write thresholds at start. Defaults are 0.25 m, 1 degree, and 0.5% of scale. An old run line without them uses those defaults. Those thresholds stay on the run line for an old reader. This build does not write a placement record. The segment-start block is the placement. `field_ut_min` and `field_ut_max` are the compass field band at start, in microteslas. Defaults are 25 and 65. `gps_off`, `arcore_off`, and `steps_off` are written only as `true`. `ble_window_ms` is the batch window used for that run. `ble_extended` is true when extended advertising was supported, and false when the adapter answered that it was not. `ble_record` is `true` or `false`, the value at start. When `ble_record` is `true`, `ble_allow` is the filter in use at start. An empty array means the list was empty and the walk did not scan. `ble_reason` is `no_list` when `ble_record` is true and `ble_allow` is empty. `ble_reason` is omitted when `ble_record` is false or `ble_allow` has a MAC. When `ble_record` is `false`, `ble_allow` is omitted. A mid-run toggle does not rewrite this line. A chosen venue file writes `venue_id`, `venue_name`, `venue_saved_ms`, and `venue_source`, and omits `venue_none`. None writes `venue_none` true and omits those four. The run line is not rewritten when the level changes. `uwb_azimuth` and `uwb_elevation` are written when a read of `UwbClientSessionScope.rangingCapabilities` succeeds. They are that scope's azimuth and elevation support. The read does not start ranging. No UWB hardware, an unavailable service, or a thrown read omits both keys and does not write false. `uwb` stays the hardware feature flag. The line may include an `association` object. A later run record may set `title`. `app_created` is true when this app created the file. A blank title is omitted.

### `level`

`level_label` when the catalog has a name for this level. A level line stores `ble_record`. While recording is on it carries that level's `ble_allow`, the filter in use. An empty array means the list was empty and the walk did not scan. `ble_reason` is `no_list` when recording is on and that array is empty. `ble_reason` is omitted when recording is off or `ble_allow` has a MAC. When recording is off, `ble_allow` is omitted. A level line records the venue choice for the level being entered. A chosen file writes `venue_id`, `venue_name`, `venue_saved_ms`, and `venue_source`, and omits `venue_none`. None writes `venue_none` true and omits those four. The first fresh fix of that level also writes `gps_origin_lat` and `gps_origin_lon` on a level line. Later fixes on that level do not move the origin. A later level line for that level repeats the same origin. Omitted keys mean no stored origin. The run line and each level line store `map_id`, the floor. The run line is not rewritten.

### `position`

A pose trail position in the track, when the track is on. It is not a `.wm` record. It uses a 2 second source age. It carries `baro` when there is a reading. A track `position` record does not carry `gnss`, `ble`, `uwb`, or `nan`. A sample's location block holds the entries listed under Location block. It has no `gnss` detail and no `uwb`, `ble`, or `nan` list. A missing accuracy stays unknown. `heading` is magnetic radians, clockwise from north, the same value steps integrate. It is never heading plus declination. `heading_frame` is `magnetic`. `heading_accuracy_rad` is present when the rotation vector reports one. `declination_deg`, `declination_lat`, `declination_lon`, `declination_alt_m`, and `declination_time_ms` are the `GeomagneticField` inputs and result. `declination_source` is `gps`, `network`, `last_known`, or `venue`. `declination_accuracy_m` is that location's accuracy when it is finite. The source is a fresh GPS fix, then a fresh `NETWORK_PROVIDER` fix, then the newest `getLastKnownLocation` of GPS or network, then the first GPS row of this level's venue file. A network callback older than the 2 second source age is not the fresh network source. Last known may be older. Fused location is not a source. With no source the line has `declination` `unknown` and omits those keys. A known source omits `declination`. Declination is not written into `heading` or into step `x` or `y`. `good_source` is `arcore` while that pose is `TRACKING`, otherwise `steps` while `step_drift_m` is within the run's `step_drift_m` setting, otherwise `gps` while accuracy is within `gps_anchor_m` and the fix is fresh, otherwise omitted. The first match wins. `step_drift_m` on this line is the step distance since the previous `arcore` or in-threshold `gps` good position. Step distances are unscaled 0.75 m estimates. `gps_east_m` and `gps_north_m` are present whenever the line has a fresh fix, including when `good_source` is the camera or steps. +x is east and +y is north from the first fresh fix of that level in the run. They do not change step `x`/`y` or ARCore `tx`/`tz`. A bracket wider than 2 seconds is not a place. A position is an absolute pose. `uncertainty_m` is the horizontal uncertainty in meters when it is known. `segment_id` is the ARCore generation while that generation is current, copied when the line is written, and omitted when no generation is current. Nothing rewrites it later.

### `breadcrumb`

The net change since the previous position record in the same section. It does not cross a section break. Keys: `dx_m`, `dy_m`, `dz_m`, `heading_change_rad`, `elapsed_ns`, `uncertainty_m`, and `segment_id`. `dx_m`, `dy_m`, and `dz_m` are meters. `heading_change_rad` is radians. `elapsed_ns` is nanoseconds. `uncertainty_m` is how far the horizontal uncertainty grew, in meters. `segment_id` is the ARCore generation while that generation is current, copied when the line is written, and omitted when no generation is current. An older reader skips this kind by its frame length. A position row stays an absolute pose.

### `heading`

One compass sample from the rotation vector, in the track. `heading` is magnetic radians, clockwise from north. `heading_frame` is `magnetic`. `heading_accuracy_rad` is present when the rotation vector reports one. `segment_id` is the ARCore generation while that generation is current, copied when the line is written, and omitted when no generation is current. The in-memory heading spread used by a north alignment is separate and is not this line.

### `gnss`

One epoch, written when the measurement callback is registered (`gnss_measurements` true on the run line). When the platform refuses that callback, `gnss_measurements` is false and no `gnss` lines are written. A registered callback writes at most one `gnss` line per second, for the latest epoch in that second. The line keeps the `gnss` object. A track `position` record still omits `gnss`.

### `rtcm`

One RTCM message in the track, when the track is on. It is not a `.wm` record. The raw RTCM messages stay in the track. In the walk file, the location block's GPS fix entry stores the final correction as a coordinate shift, not the per-satellite data or the raw messages. The per-satellite correction data is in the track. The raw messages include the base antenna height when the base provides it. One RTCM message from one correction set. The fetch connects, takes one set, and disconnects. When the mount's need for a sentence is not known yet, the sourcetable read, a no-sentence probe, and one rounded retry are each their own connection. Later fetches stay one connection, one set, and a disconnect. Keys: `received_ms`, `age_ms`, `payload_hex`, and `gga`. `age_ms` is receipt minus the message epoch. A message with no epoch omits `age_ms`. Two sets match when the 1005/1006 station is within 0.01 m, the GPS satellites that have both a pseudorange and a usable ephemeris are the same, and each clock-removed correction is within 0.01 m. The correction is the pseudorange minus the geometric range from the base to that satellite, minus the mean of those differences. Raw pseudorange is not compared. The 30-bit MSM epoch is not itself a difference. `gga` is `rounded` when the request sent one sentence rounded to 0.1 degree, and `none` when it did not. An older line with `gga` `gps` still parses. The sentence is not stored. A refusal or a connection error is one `rtcm` line with `error` set to the status or the exception name, and no payload. The password is not in the walk file, including on an error line. An offline phone writes no error line.

### `gps`

A GPS fix in the track, when the track is on. It is not a `.wm` record. A code-differential fix computed from the latest `gnss` epoch and a stored correction that share GPS satellites, while the correction's age is within the current interval. The raw RTCM payload used for that fix is stored on the track `gps` record. `source` is `differential`. `accuracy_m` is the horizontal 68% radius from the east/north covariance, with a small floor, and a term that grows with the correction's age on that horizontal figure only. `vertical_accuracy_m` is the up variance and is not that horizontal radius. The live fix is code differential. It is a normal GPS constraint. The Android fix is still recorded. Fewer than four corrected satellites, or a correction that does not parse, writes no differential fix. The `rtcm` bytes are still stored. A differential fix the solver rejects stays in the file. `segment_id` is the ARCore generation while that generation is current, copied when the line is written, and omitted when no generation is current.

### Compass

The walk file has no `north_align` record. The compass is entry 1 of the segment-start block and the compass entry of the location block on a sample and an anchor record. That object holds `heading`, `accuracy_rad`, `generation`, `field_ut`, and `spread_rad`. `heading` is the phone-top magnetic heading minus the ARCore phone-top yaw. `compass_heading_rad` on a scan is that same offset, and `compass_uncertainty_rad` is the spread of those samples. Declination is not added. The compass entry has no position. A missing number is a clear flag. A stored 0 is a known zero. The first alignment of a walk and a later generation both update that entry. Poses are not rewritten into north.

### Placement

The walk file has no `placement` record. A computed placement is the position fields of the segment-start block, or of the sample. On review, each segment is placed from that block. The frame is `ar:` plus the segment id. GPS is solid, and any other known entry is weak. When no other entry is known, the bridge is the position. Raw samples are unchanged.

A live fit still keeps these fields in memory. They are not written as a walk-file record. Keys: `version`, `frame`, `grade`, `tx`, `ty`, `scale`, `seqs`, and `moving_count` when moving fixes were used. `seqs` lists the averaged still-fix groups the fit used, the first moving fix, and the last moving fix. The list exists only in the in-memory fit. The walk file has no stop record and no stop field. It does not list every moving fix. The fit still uses every moving fix. `moving_count` is how many moving fixes were used. A missing seq is not an unused fix. `yaw_rad` is present only when the chosen direction is not the raw north alignment. `residual_m` is present when the fit used two or more constraints. `rejected_scale` is a solved ARCore scale outside `arcore_scale_min` to `arcore_scale_max`; the drawn `scale` stays 1. `field_ut` is the magnetometer magnitude from that stretch's north alignment. `heading_spread_rad` is the spread of headings on the stretch. An averaged still-fix group in the in-memory fit also holds `fix_count`, `span_ms`, `spread_m`, and `accuracy_m`. `accuracy_m` is the larger of the mean horizontal accuracy and the horizontal spread. `vertical_accuracy_m` is held on that group when any joined still fix has a vertical accuracy. It is the larger of the mean vertical accuracy and the altitude spread. Vertical accuracy is not the grade. Moving fixes stay separate. Only still fixes are averaged. `rejected_seq` lists a GPS fix or surveyed point left out of the fit. Each entry has `seq` and `residual_m`. `reason` on that entry is `far_from_walk`, `unknown_floor`, or `zero` when the fit rejected a surveyed radio, or `residual` when a non-GPS closed-form constraint is past the grade's residual limit. An omitted `reason` is the old reading, including a GPS point past `outlier_sigma` times its own `accuracy_m`. GPS is `solid` when the world span of the two farthest fixes is greater than `gps_pair_factor` times the larger of those two accuracies and the RMS of horizontal error divided by `accuracy_m` is at most `gps_residual_rms`. A residual above that limit with a chosen direction is `strong`. A residual above `outlier_sigma` is `weak`. A span that fails the factor test is not `solid`. `residual_solid_m`, `residual_strong_m`, and `residual_weak_m` do not grade GPS. They still grade surveyed radios and other non-GPS constraints. When both classes are present, `solid` requires each class to pass its own test. A non-GPS residual over `residual_solid_m` is `strong`. Over `residual_strong_m` it is `weak`. Over `residual_weak_m` that worst non-GPS constraint is left out and the fit is solved once more without it. Its `residual_m` is that constraint's meters. `into` is `venue` or `walk`. An omitted `into` is read as `walk`. New lines write `into`. `nodes` lists an RTT responder or UWB node solved from strong and solid stretches. Each entry has `x`, `y`, and `offset_m`, plus `bssid` or `address`. `rssi_offset_db` is the per-phone RSSI offset when the lines contain two device ids. `near_label` is the hint name when an unplaced stretch has an RSSI overlap. `geometry` is `ok` when a range fit is used, and `line` when one responder was seen only along a line. A `line` result does not change the closed-form grade, translation, yaw, or scale. `heading_drift_rad_per_m` is the steady heading bias, in radians per meter, on a steps stretch with two or more fixes. Drawing applies that one rate so the path meets the next fix. One fix omits it. Raw step `x` and `y` stay as recorded. Schema `v` stays 1.

`grade` is `unplaced`, `weak`, `strong`, or `solid`. A weak grade stays weak. Two weak chains that agree stay weak. An unplaced stretch is not drawn. `bridge` is written only as `true` on a weak step link between two stretches. A weak placement is drawn dashed, except the walk's opening stretch. A strong or solid placement is not dashed. The compass and the other direction readings are combined by their uncertainties, including when they already agree within `direction_disagree_deg`. The fit does not leave the compass as an unweighted default, and it does not set `compass_rejected` or `reject_reason` for `two_directions` or `quality`. An old placement may still carry those keys. A measured compass spread of 0 is a real uncertainty and is used. `heading_accuracy_rad` of 0 is not that uncertainty. Direction readings that share a constraint count as one direction. A field outside `field_ut_min` to `field_ut_max` lowers compass quality and does not by itself reject the compass. Defaults are 25 and 65. An undecided conflict with no compass keeps the lower grade and omits `yaw_rad`.

While a run is open the live pass keeps each stretch's new lines, its stop span, the sums the fit needs, its fingerprint, and the last closed and drawn placements. A pass updates only the stretches touched by the new lines. Untouched stretches are not rebuilt. Closing the run drops that state. The file is unchanged by holding it.

### Saving a drawing

The walk file has no `placement_save` record and no `placement_error` record. Saving the drawing does not append a placement. The segment-start block is the placement. The run line is not rewritten.

### `segment`

One fixed block per segment, type 31, not a schema record and not a two-bank slot. It is reserved at walk start and at each ARCore restart. It starts blank, which means every number is unknown, and is updated in place. A crash may leave it corrupt or unwritten. The payload is `u32le` segment id, then 9 entries of 197 bytes. The reader reports `segment_id`, `block_bytes`, and `entries`. A missing number is omitted. A stored 0 is a known zero. Each entry may hold `x`, `y`, `z`, `accuracy`, `azimuth`, `azimuth_accuracy`, `elevation`, `elevation_accuracy`, `time_us`, the ARCore pose used to project that fix back to the segment start (`ar_x`, `ar_y`, `ar_z`, `ar_qx`, `ar_qy`, `ar_qz`, `ar_qw`), `ar_error`, `generation`, `field_ut`, `heading_spread`, and the RTCM coordinate shift (`rtcm_shift_east_m`, `rtcm_shift_north_m`, `rtcm_shift_up_m`), which is known only on the GPS entry for a code-differential fix. Pose coordinates stay in that segment's ARCore frame. The segment id says which segment. There is no separate frame field. The entries, in order, are GPS, compass, RTT, phone UWB, module UWB, anchor, walk-or-step, the bridge from the previous segment, and composite. ARCore is not an entry. Its pose is the frame. The compass entry has no position. Phone UWB may hold azimuth and elevation as the phone reported them, and leaves position unknown. Module UWB direction stays unknown. RTT, phone position, module position, anchor, walk-or-step, and composite stay unknown until a later calculation fills them. This build does not fill them. Space for a second pose, the corrected pose, beside the raw ARCore pose is reserved on the location block and left unknown. Accuracy the source does not report stays unknown. Fix error is the source's own accuracy, not a settings margin. The bridge stores the previous segment's ARCore translation and yaw, and its accuracy stays unknown. Variable-length data is not written here. The byte layout is under Segment-start block in Record layouts.

### `scan`

`how` (`platform_active`, `listen_only`, or `passive`), `duration_us` when the measured duration is known, `dropped` (results dropped for falling outside the scan window), `bssids`, a location block, an `association` object, `cached` (only `true`), `results_updated`, `requested_us`, `compass_heading_rad`, `compass_uncertainty_rad`, `ranging`, `rest`, `error` when a scan or a ranging try failed, and `level_prompt` (only `true`, while the level prompt is unanswered). The scan is one record, held until the range window ends, then written once. The order is the record header, the full location captured when the Wi-Fi scan finishes, one section per heard BSSID, then the variable `rest` list, then the error text only on a failed scan or failed ranging try. The `rest` list ends the record when there is no error text. There is no walk-wide id table. A BSSID is its full 6-byte MAC in its own section, with its full information repeated each time it is heard. A mark taken during the window is its own record, written when it happens, not inside the scan. `position`, `gps`, phone-UWB `uwb`, and `rtcm` stay in the track. There is no separate `ble` record in the walk file. The `rest` list is part of the scan. It is not a reserved area and it is not sized in advance. A range that arrives after the record is closed is not inserted. When ranging is on, each BSSID section contains the fixed range blank described above. A blank status is distinct from a fix at zero. An Ebyte module range is written into every BSSID section of that module's broadcasts the scan heard. A module the scan did not hear is not given a BSSID. Module angles stay absent. A phone UWB range in a BSSID section stores azimuth and elevation when the phone reports them, and the accuracy fields stay unknown when the source does not report them. A range to a device whose beacon was heard, including a real `uwbXXXX` BSSID, is in that BSSID's section. Phone UWB with no beacon, a module range with no beacon, BLE advertisements, and NAN are in `rest`. A phone entry names the hello hash. A module entry names the module and carries its accuracy. The location block holds GPS, the ARCore pose, the reserved second (corrected) pose left unknown, compass, steps, barometer, and the trail summary, plus reserved entries for RTT position, phone-UWB position, module-UWB position, anchor position, walk-or-step position, and composite position. Those reserved calculated entries stay unknown. Values are stored as measured. A missing accuracy stays unknown. `anchor_error_m` and `ar_backtrack_m` are not filled from settings. Marks stay their own records. The `.track` stays a separate file. The scan still carries the location. `compass_heading_rad` is the phone-top magnetic heading minus the ARCore phone-top yaw. `compass_uncertainty_rad` is the spread of those samples in that window. A spread of 0 is stored and used. Only a window with no heading sample omits the compass heading and that uncertainty. Anchor ranges still feed the position thread. The pose trail is written in the track when the track is on, and the location block stores the firmed position. The pause starts when the range window has finished, and when ranging is off it starts as soon as the Wi-Fi results are in. The next scan does not start during the range window. There is no continuation field. A failed scan or a failed ranging try writes the sample it would have written, filled with the data it has, with `error` text at the end of the record, after everything else. That error text field is variable length and is not sized in advance. `requested_us` is the elapsed-realtime microseconds taken immediately before the accepted `startScan`. The location block from the arrival is still stored. A result whose timestamp is outside that window is counted in `dropped` and is not stored. `how` on a stock scan is `platform_active`. `duration_us` is omitted unless the platform reports a duration. The stock `startScan` path does not report one and does not apply `dwell_ms`. A sample has no `ble` array; each advertisement is a `rest` entry.

### Failed scan and failed ranging

The walk file has no `scan_attempt` record and no `rtt_attempt` record. A failed scan or a failed ranging try writes the `scan` that would have been written, with the data it has, with `error` text at the end of the record. The error text is variable length. `via_group` is not a try. `rtt` on a heard BSSID stays on that scan.

### `association`

The `association` object for the sample taken when the facts changed. When the phone is already associated, `dhcp_outcome` is `not_observed` and no listen is started. PTR is appended on a later association line. An at-AP join starts the UDP listen before the join. The object can carry `ptr`, `ptr_outcome`, `ptr_reason`, `domains`, `dhcp_outcome`, `dhcp`, `dhcp_hostname`, and `dhcp_hostname_unavailable`. This does not start a join. Schema `v` stays 1.

### `rtt`

The walk file has no `rtt` record. RTT for a heard BSSID is in that BSSID's section of the scan. A failed try stays on that sample, and `error` text ends the record. A reader still loads `scan_seq` when an older line has it, and that key is used only when the line has no placeable snapshot.

### `uwb`

One phone-radio sighting in the track, when the track is on. It is not a `.wm` record. A new recording writes one track record per sighting. The sample stores the range in the heard BSSID section or in `rest`. `address` is the 16 hex digits of that peer's hello hash of `DeviceId`, the same value a venue `uwb` field stores for a phone. The hash is stable across walks until app data is cleared. The session address is not the venue id and is not this field. The result is flat on the line: `address`, `distance_m`, `azimuth_deg`, `elevation_deg`, and `heading`. `azimuth_frame` is `phone` when `azimuth_deg` is present. `elevation_frame` is `phone` when `elevation_deg` is present. An old line without those tags still parses. `orient_qx`, `orient_qy`, `orient_qz`, `orient_qw`, and `orient_frame` are the rotation vector at that result. `orient_frame` is `magnetic`. No sample yet omits them. Combine does not turn them. An azimuth or an elevation past `uwb_off_axis_deg` is not used in the fit. The raw angles stay on the line. RSSI is not a field on this line. `map_azimuth_deg` is the combined-file key described above. `UwbSighting.writeResult` also emits `map_azimuth_deg` when the sighting already has a map direction. The line does not copy another source's pose. Placement reads the position trail at this line's `mono_us`. An older scan may still carry a `uwb` list from before this split. `segment_id` is the ARCore generation while that generation is current, copied when the line is written, and omitted when no generation is current.

### `uwb_range`

One Ebyte module line, in the track. It is not an official `.wm` record and it is not type `uwb` or `rtt`. `distance_cm` is the integer the module sent. `distance_m` is that integer in metres. `address` is `ebyte:` plus the address with its bytes swapped (`0200` is `ebyte:0002`). `db` is the module's dB value when the line has one. `role` is `base` or `tag`. `slot` is the base slot digit when the line has one. `buffered` is true for a line read in the first second after the port opens. `stale` is true for that same first second and for the first 300 ms after a reset. `set_id` is the one target set used for that walk. `qual` is `ok`, `zero`, `rejected`, or `unparsed`. `rejected` is a distance that is not plausible against the running median for that address. `raw` is the module's text. A `zero` line is stored. A `rejected` line is stored. An unparsed line keeps `raw` and omits the distance. The module sends no uncertainty, so the line has none. The raw line stays in the track. Lines during a scan and between scans are both stored, each with its own clocks. When the scan is written, each range from that window is copied into every heard BSSID section of that module, or into one module `rest` entry when the beacon was not heard. A band the scan did not hear does not gain a `uwbXXXX` section. A made-up MAC is not added. Module angles stay absent. `segment_id` is the ARCore generation while that generation is current, copied when the line is written, and omitted when no generation is current.

### `uwb_module`

One Ebyte module start, stop, or open stage, in the track. `phase` is `start` or `stop`, or an open stage: `attach`, `permission`, `serial`, `decision`, `claim`, `line`, `handshake`, or `exception`. `serial` is the USB serial when that stage has one. `version` is the firmware read before a start write. `fields_read` is the role, source, slots, responder count, channel, interval, and version read before the write. `fields_written` is the commands that were sent, or `none` when nothing differed. `read_back` is those fields when a read-back happened: after the reset on a start, and after the restore on a restore or a stop. `read_back_reason` is set when that read-back did not happen, or when it happened and the settings differ. `no-at-mode` means no `AT_MODE` within the 1.5 second wait. `no-reply` means no reply to a query. `halted` means the wait was cut short. `differ` means the read-back text is present and the settings differ. A missed read-back is not `differ` and it does not set `needs_restore`. `result` is the outcome (`written`, `matched`, `version`, `channel`, `floor`, `too_many`, `none`, `no-profile`, `mismatch`, `failed`, `restored`, or `restore-failed`). `mismatch` is a read-back that differs. A missed read-back stays `failed` or `restore-failed`. `profile_saved` is true when the restore profile was stored or kept. `needs_restore` is set only when a restore read-back shows the module is not in the restore profile. A missed read-back leaves it unchanged. A configure does not set it and does not clear it. `set_id` is the one target set used for that walk. A start records the serial, version, fields read, fields written, read-back, read-back reason, result, and whether the profile was saved. A restore and a stop record the read-back, the read-back reason, the result, and the needs-restore flag. An open records one line per stage. `result` on an `attach` line is `attached`. On `permission` it is `granted` or `denied`. On `serial` it is `read` or `empty`. On `decision` it is `saved`, `identified`, or `rejected`. On `claim` it is `claimed` or `failed`. On `line` it is `set` or `failed`. On `handshake` it is `ok` or `failed`. On `exception` it is the exception class and message.

### `uwb_state`

`uwb_ranging`.

### `mark`

`mark_label`, `mark_bssid`, `mark_source` (`nfc` or `qr`, omitted for manual marks), `nfc_uid` (normalized lowercase colon-separated UID for NFC tags), `lldp_chassis`, `lldp_port`, `lldp_system`, `level_prompt` (only `true`), and a location block. An at-AP mark also stores `scan_seq`, `scan_age_ms`, `proposed_bssid`, `chosen_bssid`, `rank` (`rtt` when the proposal won on an in-range distance, otherwise `rssi`), `override`, `identity_method` (`beacon`, `lldp`, `rdns`, or `none`), `moved`, `candidates`, and `pos_start`. `outcome` is `got`, `timed_out`, or `not_available` when an LLDP wait was considered. `bssid_mismatch` is true or false when an LLDP frame was received, and omitted when none was. `candidates` is the rank order. Each candidate has `bssid`, `rssi`, `freq_mhz`, `band`, and, when set, `ssid`, `ap_name`, `ap_name_source`, `capabilities`, and `distance_m`. `band` is `2.4`, `5`, or `6`. `pos_start` is the location block from the press. The record's own location block is the end position. A mark holds no heard data. A blank label or a redacted BSSID is omitted. This line has no `mark_seq`. When beacon and LLDP produced no name, `rdns` is the reverse-lookup name kept only when it resolves back to the same IPv4 the current association can already see for that BSSID. `rdns_outcome` is `got`, `failed`, or `not_available`. `rdns_reason` is set when `rdns_outcome` is `failed`. A forward mismatch is `rdns_reason` `forward_mismatch` and does not set `identity_method` to `rdns`. No answer is `rdns_reason` `no_answer`. No association, or a BSSID the phone cannot see, is `rdns_outcome` `not_available`. The lookup does not join.

### LLDP

The walk file has no `lldp` record. The switch and port are fields on the `association` record: `lldp_chassis`, `lldp_port`, `lldp_system`, `lldp_iface`, `lldp_src`, and `lldp_ssid`. An empty LLDP value writes no association line for that listen. A reader still loads `mark_seq` when an older line has it. An old `lldp` line without `lldp_iface`, `lldp_src`, and `lldp_ssid` still parses. LLDP already known at the press stays on the mark. A later result for that mark copies the mark's place and `mark_bssid`. A listen writes an `association` record without a mark. That record sets `mark_bssid` to the BSSID of the network the frame was heard on and stores a location block. During an at-AP join that BSSID is the pinned network, and `lldp_ssid` is that network's SSID with the surrounding quotes removed. `<unknown ssid>` omits `lldp_ssid`. With no join, `mark_bssid` is the associated BSSID and `lldp_ssid` is that association's SSID. `lldp_iface` is the interface name, or the decimal index when the name cannot be looked up. `lldp_src` is the sender MAC, lowercase, with colons. The sender MAC is not stored as the BSSID. A phone that is not associated writes no listen line. A redacted BSSID writes no listen line.

### `ble`

The walk file has no `ble` record. Advertisements heard with a sample are `rest` entries of kind `ble` on that sample. `ble_state` stays its own record. An empty window adds no entry. Each entry has `name` (the address), `rssi`, `adv`, and `mono_us`. `adv` is the advertising bytes, lowercase hex on a JSONL line. That `mono_us` is the advertisement timestamp in microseconds when the timestamp is positive, otherwise the enqueue time. `tx_power` and `placement` stay as the advertisement parser provides them. When the scan result reports them, the entry also has `is_connectable`, `primary_phy`, `secondary_phy`, `advertising_sid`, `scan_tx_power`, `periodic_advertising_interval`, and `data_status`. An unused phy, a missing advertising SID, and a zero periodic interval are omitted. A real zero `data_status` is stored. An advertisement enqueued during an at-AP pause stores `during_pause` true. Duplicates are not collapsed.

### `ble_state`

Not an advertisement. `error` is the platform scan failure code. `reason` is `screen_off` when the screen turns off during a run, and `screen_on` when it turns back on. Those screen lines are not written while recording is off. A thrown `startScan` writes `reason` `start_failed` and does not start the scan with a null filter.

## `association` object

`associated`, `ssid_unreadable` (only `true`), `ssid`, `bssid`, `rssi`, `freq_mhz`, and `addresses`. Each address has `address`, `prefix_length`, and `scope`. On a lookup, `ptr` is kept only when that name resolves back to the phone's own IPv4. `ptr_outcome` is `got`, `failed`, or `not_available`. Below API 29, `ptr_outcome` is `not_available`. `ptr_reason` is set when `ptr_outcome` is `failed`. A forward lookup that does not return that address is `ptr_reason` `forward_mismatch`. `domains` is the `LinkProperties` suffix when there is one. `dhcp_outcome` is `got`, `timed_out`, `not_observed`, or `not_available`. `not_observed` means the phone was already associated and no listen was started. `timed_out` means a join listen ran and saw no DHCP message. `not_available` means not associated, or no `su` or helper, so no listen was started. `got` means the listen parsed at least one DHCP message. An at-AP join starts the UDP listen before the join. A missing `su`, or a phone that is not associated at start, records `not_available` and starts no capture. `dhcp` lists options 12, 15, and 81 from the DHCP request and the ACK. Each entry has `side` (`request` or `ack`), `id`, `hex`, and `text` when the option decodes as text. Options other than 12, 15, and 81 are not stored. The rooted listen is UDP 67 and 68 only, in a helper started with `su`. The app opens no packet socket. The listen stops when the exchange is stored or the wait ends, and no process is left running. The password is not in the walk file.

## `bssids`

Each entry has `bssid`, `rssi`, `freq_mhz`, `heard_us`, `ssid`, `channel_width`, `center_freq0_mhz`, `center_freq1_mhz`, `freq_khz`, `centre0_khz`, `centre1_khz`, `width_khz`, `standard`, `capabilities`, `chains`, `rnr`, `mbssid`, `mld`, `rtt`, `vendor`, `ies`, `ap_name`, `ap_name_source`, `beacon_radio`, `beacon_label`, `beacon_x`, `beacon_y`, `beacon_floor`, `beacon_version`, `beacon_position`, `beacon_position_reason`, and `punct_bitmap`. `punct_bitmap` is an optional `u16`. `freq_khz`, `centre0_khz`, and `centre1_khz` are present when the frequency escapes. `width_khz` is present when the width code is 255. `out_of_plan` is not stored.

A `chains` entry has `id` and `rssi`. An `rnr` entry has `bssid`, `short_ssid`, `op_class`, `channel`, `colocated`, `same_ssid`, and `ess_colocated`. `colocated` is bit 0x40. `ess_colocated` is bit 0x10. Neither bit chooses the ranged BSSID. An `mbssid` entry has `bssid` and `ssid`.

`vendor` is written on API 30 and newer, one entry per element id 221 and per element id 133, in beacon order. Each entry has `id` and `hex`. `hex` is the element body, lowercase, with no separators. An empty list omits `vendor`. Below API 30 `vendor` is omitted. `ies` is every information element on API 30 and newer, including 221 and 133, each with `id` and `hex`. Below API 30 `ies` is omitted. `ap_name` and `ap_name_source` are set only when a body matches a known name field. `ap_name_source` is `cisco`, `aruba`, `ruckus`, `mikrotik`, `openwrt`, or `custom`. `custom` is vendor element 221, OUI `57:4d:01`, type byte 227, then ASCII `name|radio|label|x,y,floor|version`. Five fields, split on `|`, ends trimmed. A non-empty `custom` name wins, including when a Cisco 133 name is also present. `beacon_radio`, `beacon_label`, and `beacon_version` are those fields. `beacon_position` is the position field. `beacon_x` and `beacon_y` are its numbers, and `beacon_floor` is its floor token. `beacon_position_reason` is `empty`, `zero`, `out_of_bounds`, or `unknown_floor` when that check fails as the scan is stored. A blank or missing position is `empty` and omits `beacon_x`. `0,0` and `0,0,0` are `zero`. A position outside the axis-aligned box of that level's placed venue points is `out_of_bounds`. A level with no such points does not use that reason. A floor token that matches neither this level's id nor its label is `unknown_floor`, including a token that matches another level. An old BSSID without these keys still parses. A non-match keeps the hex and omits `ap_name`. The raw 221 hex stays in `vendor` and `ies`. Element id 227 does not set these keys. The phone does not read DHCP option 227. The whole beacon frame is not stored.

## `rtt` object

Used inside a BSSID section, stored in its range blank. Keys: `status`, `distance_m`, `distance_stddev_m`, `attempts`, `successes`, `11mc`, `11az`, `via_bssid`, and `responder_location`. `via_bssid` is optional. `responder_location` is written only when both coordinates are present, and has `latitude`, `longitude`, and `altitude_m`. A missing `distance_stddev_m` reloads absent, and a stored 0 stays 0. A responder location that omits `altitude_m` reloads without that field, and a stored 0 stays 0. The range blank keeps a presence byte for each of those two fields.

## Location block

The location block is on a `scan`, a `mark` (twice, with `pos_start`), and an `association`. Its byte layout is under Location block in Record layouts. On a JSONL line it is written as `gps`, `arcore`, `corrected_pose`, `compass`, `steps`, `baro`, the trail summary keys `good_source`, `gps_updating`, `arcore_updating`, `steps_updating`, `gps_east_m`, and `gps_north_m`, and the reserved `rtt_position`, `phone_uwb_position`, `module_uwb_position`, `anchor_position`, `walk_position`, and `composite_position`. An unknown entry is omitted on that line. It has no `gnss`, `uwb`, `ble`, or `nan`. A `scan` or `mark` whose block has no `good_source` stores `unplaced` true and is not drawn. No guessed point is written.

The GPS provider fix is the `gps` entry. It is stored as measured.

A fix (`gps`) has `lat`, `lon`, `accuracy_m`, `altitude_m`, `speed_mps`, `bearing_deg`, `bearing_frame`, `time_ms`, `vertical_accuracy_m`, `speed_accuracy_mps`, `bearing_accuracy_deg`, `mock`, and `elapsed_realtime_ms`. `accuracy_m` is the horizontal 68% radius. `vertical_accuracy_m` is the height radius. It is recorded and is not the GPS grade. `bearing_frame` is `true_north` when `bearing_deg` is present. An old fix without `bearing_frame` still parses. `elapsed_realtime_ms` is `Location.getElapsedRealtimeNanos` divided by 1,000,000. A missing elapsed key is an old fix: the solver uses the nearest pose by `utc_ms` and does not interpolate. A code-differential fix also has `source` `differential`. The live fix is code differential.

`gnss` is a track record, not part of the location block. It has `time_nanos`, `full_bias_nanos`, `bias_nanos`, and one array per constellation present: `gps`, `glonass`, `galileo`, `beidou`, `qzss`, `sbas`, and `irnss`. Each satellite has `svid`, `signal_dbhz`, `pseudorange_m`, `pseudorange_rate_mps`, `received_sv_time_ns`, `received_sv_time_uncertainty_ns`, `state`, `time_offset_ns`, and `used`. When the measurement reports them, the satellite also has `adr_m`, `adr_uncertainty_m`, and `carrier_hz`.

`arcore` has `tracking`, `generation`, `pose`, and `pose_frame`. `pose_frame` is `arcore`. `pose` has `tx`, `ty`, `tz`, `qx`, `qy`, `qz`, and `qw`. A combined pose also has `map_qx`, `map_qy`, `map_qz`, and `map_qw` when that stretch's similarity rotation is not zero. `tracking_failure` is stored when the pose is not `TRACKING` and the platform reports a reason.

`steps` has `raw`, `heading`, `step_length_m`, `x`, and `y`. `x` is east and `y` is north. `heading` here is the same magnetic radians as the track `position` record. `step_length_m` stays 0.75. The north alignment heading does not rotate `x` or `y`.

A track `uwb` sighting has `address`, `distance_m`, `rssi`, `azimuth_deg`, `azimuth_frame`, `elevation_deg`, `elevation_frame`, `heading`, `map_azimuth_deg`, `orient_qx`, `orient_qy`, `orient_qz`, `orient_qw`, and `orient_frame`. That list is the track `uwb` record's shape. It is not in the location block; a phone UWB range on a sample is in a BSSID section or a `rest` entry.

A BLE advertisement with an address is a `rest` entry on the sample, including one the placement parser does not recognize. Each advertisement has `address`, `rssi`, `tx_power`, `placement`, and `adv` when the advertisement bytes were stored. `placement` has `kind`, `uuid`, `major`, `minor`, `measured_power`, `namespace`, `instance`, `latitude`, `longitude`, `north_m`, `east_m`, `tx_power`, `floor`, `altitude_m`, `stationary`, and `precision`. `kind` is `ibeacon`, `altbeacon`, `eddystone-uid`, or `indoor`. An old line with `placement` and no `adv` still parses. A line with no `placement` still parses when it has `address` and `adv`.

A NAN sighting is a `rest` entry of kind `nan`, with `name` (the address), `distance_m`, and `rssi`. It is not in the location block.

## Frames

ARCore `tx` and `tz` stay in that session's frame. Step `x` is east and `y` is north. Neither frame is rewritten into the other.

`gps_east_m` and `gps_north_m` are meters east and north from the first fresh fix of that level. That fix's latitude and longitude are `gps_origin_lat` and `gps_origin_lon` on a level line. Later fixes on that level do not move the origin. The run line is not rewritten.

Venue `x` and `y` are meters in the venue file. A venue `gps` row is the lat/lon tie: one latitude, one longitude, and the venue `x` and `y` it marks. No row is no tie. A radio, including a radio at 0,0, is not a tie.

A stretch with poses and no venue tie draws in its own frame and is marked unanchored. A placement's `tx`, `ty`, `yaw_rad`, and `scale` map the stretch into one frame. `into` `venue` means the fit used the venue frame. `into` `walk` means the fit stayed in the walk-local frame. A surveyed radio, or an accepted beacon position, places the stretch in the venue frame with no lat/lon tie. GPS east/north stays walk-local and is not a constraint in that fit. A venue with a GPS tie still converts GPS and still uses it. `0,0` and another level stay rejected. `far_from_walk` applies only when a GPS tie exists.

`map_x` and `map_y` on a combined file are in the first walk's walk-local frame for that level. Another walk's `gps_east_m` is not copied in as if it already used that origin. The point is reprojected from its latitude and longitude through `localMeters`.

## Reading a line

An unknown key is ignored. A missing key is omitted. Schema `v` stays 1. `heading` and `heading_accuracy_rad` are radians. `azimuth_deg`, `elevation_deg`, `bearing_deg`, `declination_deg`, and `map_azimuth_deg` are degrees. `heading` is magnetic. `bearing_deg` is true north. `azimuth_deg` and `elevation_deg` are phone-relative. `heading_frame` is `magnetic`. `bearing_frame` is `true_north`. `pose_frame` is `arcore`. `azimuth_frame` and `elevation_frame` are `phone`. `orient_frame` is `magnetic`. An old line without a frame tag still parses. Combine does not change the tags or the raw values. `utc_ms` is raw UTC milliseconds. `mono_us`, `heard_us`, and `requested_us` are elapsed-realtime microseconds. ARCore `tx` and `tz` stay in that session's frame. Step `x` is east and `y` is north. GPS stays latitude and longitude. `map_x` and `map_y` are written on a combined file. An unplaced stretch omits that level. A weak stretch is copied and stays weak. The original walks are not rewritten. A join uses `source_run` together with `seq`.
