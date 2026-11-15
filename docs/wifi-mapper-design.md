# Wi-Fi Mapper — design

Developer notes. This file stays English. It is not a user manual and it is not translated. File keys are listed in `docs/wifi-mapper-file-format.md`.

The phone records a walk and draws one level of it. Another device can import the file and draw that level the same way. Other work joins the file to AP logs. This app draws one level and compares two walks of a level. It does not score a change.

## Three records

A level is one 2d slice of a building. There are few of them. During a run the user can move to another level and can come back. Each change writes a `level` line. Older lines keep the level they were recorded on. A later run may use the same level id. That run writes its own file. The session never appends into another run. Post-analysis may put runs together.

A run is one walk and one JSONL file.

A scan report is one Wi-Fi result list. A list that matches the previous delivery is written and marked cached. It is not dropped. There are many. Channel, power, and position may differ from one report to the next, so reports are not merged.

A frame is not a fourth record. The step x/y for a level starts the first time this run is on that level, pauses while another level is current, and continues on return. A later run starts a new origin. ARCore stays in ARCore's frame. GPS stays lat/lon. Collection does not convert sources into one shared x/y.

## One line, one snapshot

Each line is one JSON object, flushed before the next scan is handled, and valid on its own. It repeats schema version, sequence, device id, run id, level id, UTC milliseconds, and monotonic microseconds.

A scan line stores the location snapshot from when the result list arrives, plus `requested_us` from the accepted `startScan`. While a run is open, a `position` line is written as well. That is another snapshot, not a second copy of the scan. `mono_us` and `heard_us` are elapsed-realtime microseconds. UTC is not shifted. A GPS-UTC offset is stored beside the clocks when a fix has one. The app does not contact a time server.

A missing measurement is an omitted key. The file has no JSON null. A real zero is `0`. A parsed bit that is clear is `false`.

## What a BSSID carries

`rssi` is dBm. `freq_mhz` is always stored. There is no band field. A BSSID whose hear-time is older than the scan is kept. A row whose `heard_us` is older than the scan's `requested_us` is carried over.

`rnr` is one entry per neighbor the beacon names: that neighbor's BSSID when the element has one, operating class, channel, and that neighbor's own co-located and same-SSID bits when the BSS Parameters octet is present. `mbssid` is the other BSSIDs that share the radio, derived from the profile index. Neither is a boolean. `mld` is the MLD address of a BSSID the phone heard. The writer does not group BSSIDs by MAC address. No beacon hex is stored.

RTT ranges every 802.11mc or 802.11az responder. Responders are grouped by frequency. One `startRanging` call is one frequency and at most the platform peer cap. Further calls go out as the platform accepts them. A busy failure is recorded and that group is sent again when a call finishes. The scan line is written when the result list is captured. It does not wait for ranging, and the next scan does not wait either. Each result is its own line, with the BSSID, the result, and a location snapshot, including weak and failed results. The line does not store `scan_seq`. A reader still loads `scan_seq` from an older line that has it. A call with no callback within the RTT timeout is abandoned and recorded. Stop does not wait for ranging. Unfinished ranging is abandoned in the file, and Stop returns. Strength is not a reason to skip one. One-sided ranging is not requested.

## Level prompt

The barometer is stored as pressure. It never selects a level. While a run is open it is watched between scans. A change faster than weather opens one prompt. The starting threshold is 0.15 hPa across 10 seconds, in `levelPromptHpa` and `levelPromptWindowS`. The prompt does not say how far. Lines written while it is unanswered stay on the current level and set `level_prompt`. The user picks the level, including the current one.

## Debug report and tips

Help is the only screen that sends a debug report. The address is david+wifimapper@lang.hm. The seed body is the version name, the version code, the Android release, the SDK integer, the manufacturer, the model, and the ABIs, then a blank line and a place for the user's message. The seed body excludes location, BSSIDs, the walk file, and the device id. About does not send that mail.

About is the only screen that queries Play products `tip_small`, `tip_medium`, and `tip_large`. Billing connects when the user taps Tip, or to finish a tip already recorded on this phone. An ordinary open does not connect. The dependency is `com.android.billingclient:billing-ktx:8.0.0`.

## While the screen is off

Turning the screen off, locking the phone, or leaving the app does not end the run. No timer ends it. Only Stop ends it, including Stop on the foreground notification. The notification shows that a run is in progress. Scans and the satellite listener keep running while the screen is off. While the recording screen is visible, the screen does not time out on its own. A control can blank the screen, and the run continues. The power button still locks the phone.

## What the walk records

The run line records `versionName`, whether automatic time was on at start, the scan timeout, the RTT timeout, the pause, and which of GPS, ARCore, and steps were off. `device_label` is present when the phone has a name and omitted when it has none.

Association is sampled when the scan is requested: SSID, BSSID, RSSI, and frequency, or not associated. The strings `02:00:00:00:00:00` and `<unknown ssid>` are not stored. An associated network whose SSID cannot be read is distinct from not associated. IPv4 and IPv6 come from that Wi-Fi network, not from the default network. Each address has its prefix length and a scope of link-local, unique-local, or global. Those facts are on the run line at start. A short line is written when they change between scans. The phone MAC is not read.

A scan timeout or a refused `startScan` is its own line, with the outcome, the clocks, and the throttle state. A timeout also stores the limit. While scan throttling is on, a refusal waits 30 seconds. A timeout, and a refusal while throttling is off, wait the pause. Defaults are 15 seconds, 5 seconds, and 5 seconds.

The one satellite position is the GPS provider fix. It is written only when that provider has delivered a new fix since the previous scan completed, compared with elapsed realtime. Otherwise the line says the satellite position is not updating and has no latitude or longitude. `NETWORK_PROVIDER` and `FUSED_PROVIDER` are not requested and are not written. `getLastKnownLocation` is not used. A written fix includes horizontal accuracy, vertical accuracy, speed, speed accuracy, bearing, bearing accuracy, and the mock flag when the platform reports them. Satellite measurements stay grouped by constellation: `gps`, `galileo`, `glonass`, and `beidou`, plus `qzss`, `sbas`, and `irnss` when the phone reports them. A satellite is not placed under another constellation's name. An ARCore pose or a step sample is written only when that source has updated since the previous scan completed. Otherwise the line says that source is not updating and leaves the old pose off. GPS, ARCore, and steps can each be switched off. Off means that source is not started and is not marked as failed. Camera permission is requested when ARCore is turned on, not with the permissions requested at Start. A `position` line is written every 500 ms while GPS, camera tracking, or steps is on, and also when the step count changes or ARCore's tracking state or generation changes. A source whose latest sample is more than 2 seconds older than that line is omitted and its updating flag is false. The 500 ms interval and the 2 second age live in one place. The line carries the current barometer reading when there is one, and it does not carry satellite measurements, BLE, UWB, or NAN.

When the phone has UWB hardware and the UWB service is on, the app sets up a ranging session over the public third-party UWB API and BLE out-of-band parameters. A peer is another phone running this app, or a FiRa MAC 1.3 device that supplies those parameters. Each result records distance and angle for that peer. RSSI is not the measurement. UWB does not delay the Wi-Fi scan. With no peer, or no UWB hardware, the walk continues and the file says UWB is not ranging. Stop ends the session.

There is no end line. A torn last line is skipped on read. Earlier lines still load. A killed run is not badged incomplete.

The app lists walks it recorded, walks it imported, and walks in a folder the user granted. Opening a `.json`, `.jsonl`, or `.zip`, or receiving one shared into the app, puts those walks on the list. A zip shows each walk file inside it. One walk shares as that file. Several walks share as a zip of those files. Delete removes the app's copy and does not delete a file that only lives outside the app.

## Level map

One canvas draws one level. The live recording screen and an opened walk use that same drawing. The background is blank. The walk file does not gain a band field, color thresholds, or a hide list. Those stay on this phone.

A dot is the latest fresh position. A thin line joins earlier positions that share a frame. A larger blob is a scan where the current selection was heard. A stretch of the line with no blob was not heard. There is no separate not-heard marker and no gridded heat map. On a level that has a `position` line, the path is the position lines `placeSample` can place, and the live map follows the latest one. A scan is the loudest passing blob at that observation's trail place, not a path vertex. A carried-over row, and a time with no same-frame bracket, stays on the scan. A camera bracket wins over a steps bracket. Camera and steps are not mixed. GPS is not the path. A level with no `position` line keeps a placed scan as both the path vertex and the blob.

A sample whose `arcore.tracking` is `TRACKING` is drawn at `tx`, `tz`. A later sample that is not tracking is not joined to that line. It is drawn at `steps.x`, `steps.y` when the steps object is present. A sample with neither object adds no dot and no blob. A missing `arcore` or `steps` object means that source did not update, and the old point is not drawn again.

Before or during a run the user picks one SSID or one BSSID. The choices grow as names are heard. Any SSID is allowed. The pick does not change what is recorded. An SSID blob is the strongest RSSI of that SSID on that scan, on every band. A BSSID blob is that radio only.

After the walk the same canvas takes filters together: SSID, BSSID, strongest heard, band, channel, channel width, generation, an RSSI range, a time span, and the hide list. Strongest heard is the strongest RSSI left on that scan after the other filters. Width is the stored string `20`, `40`, `80`, `160`, `80+80`, or `320`. Generation is the stored string `legacy`, `11n`, `11ac`, `11ax`, `11ad`, or `11be`. A missing width or generation is left out of that filter. It is not filed under a guessed name. Band comes from `freq_mhz`: below 3000 is 2.4, below 5925 is 5, otherwise 6. Hidden names stay hidden on later runs and are not written into a shared file. The file does not invent a group id. On the map, a BSSID, the BSSIDs on its `mbssid` list, and any row with the same non-empty `mld` are one radio. A sequential MAC pattern is not a link. The same radio's other SSIDs are not contention with each other.

The legend shows the color thresholds in use. The user can change them. The same thresholds apply live and after the walk. The defaults, in dBm, are green at −65 and stronger, yellow from −75, orange from −82, and red weaker than −82.

During a run the map follows the walker. Panning or zooming stops following until the user asks to follow again. An opened walk can pan and zoom. The current level is shown. Choosing another level switches the canvas.

Tapping a sample shows the SSID, BSSID, band, channel, width, and RSSI heard there, the time, which frame placed the dot, and the association recorded on that scan.

A mark may name a BSSID. During the walk the user still types the label, and can pick one BSSID heard on the latest scan, strongest first, without typing it. The mark line stores that BSSID as `mark_bssid`. A mark with no pick omits it. Zero marks remain valid. The level map does not require any.

I am at an AP does not replace that button or the BSSID list. It writes one mark at the press, using the position snapshot from that moment and the loudest real BSSID on the latest scan. The typed label is stored only when it is not blank. The redacted BSSID `02:00:00:00:00:00` is skipped and is not stored. With no real BSSID the file is left unchanged and the screen says there is no scan yet. That BSSID, each multiple-BSSID profile on the same row, and any other latest-scan row with the same non-empty MLD address are one device. When the phone is already associated to one of those BSSIDs, no join is started. Otherwise the app asks the system, through `WifiNetworkSpecifier` and the system dialog, to join an open or OWE SSID on that device. The loudest row's SSID is used when it qualifies. A passphrase network is not joined. The app does not ask for a password and does not change saved networks. The join request is released when the run stops and before the next `startScan`. A declined or abandoned join leaves the mark in the file. A mark with `mark_bssid` and a placeable point draws a pin on the live map and on an opened level map, at `drawPlace` of that line. The pin shows the BSSID. It is not a coverage blob and it does not change how the path is split. A mark with no placeable point stays in the file and draws no pin. When the SDK exposes an LLDP neighbor on the connected Wi-Fi link, the chassis id, port id, and system name are stored on the mark if they are already known, or on one later `lldp` line that copies that mark's position and `mark_bssid`. That line does not store `mark_seq`. The pin shows that text. This SDK has no such getter, so those keys are omitted, no capture or VPN is added, and the screen says LLDP is not available on this Android version. The phone MAC is not stored.

Two walks of one level can be shown together and aligned by hand and by shared mark labels. A stretch is one frame key on one level: one ARCore generation, or the step frame. The user lines each stretch up on its own. One similarity is not applied to a different frame key. The user can line a stretch up by hand when it has no shared mark and no GPS fix. The same mark label in both walks, on the stretches being lined up, is one tagged anchor. With enough anchors the map proposes a shift, a rotation, and a scale for that stretch, and the user can still move it by hand. The anchor residual is shown, so a bad label stands out. When both stretches are ARCore, that scale starts at 1. When either stretch is steps, the scale starts free, because the step length is assumed.

A GPS fix is an anchor only when that sample has a fresh satellite position and its horizontal accuracy is within the setting. The default is 15 meters. A fresh satellite fix on a `position` line is an anchor as well as one on a scan. Two lines with the same GPS `time_ms` on the same level are one anchor, the earlier line. A stale or inaccurate fix does not propose the fit. A worse fix does not pull against a tag. Alignment works with no GPS at all. RTT distances are not used to place the phone.

The user can import an image for a level and pin two or three points with the same gestures. The image can be hidden. The blank canvas still works with no image.

A recorded walk is not rewritten by alignment. Save map points does not write `map_x` or `map_y` into it. The fit stays on this screen. Combine writes a new file only after every positioned stretch, on any level, is in the first walk's frame for that level. The new file contains every record from every selected walk. A positioned record has `map_x` and `map_y` in that level's shared frame. A record with no position is copied as it is. The combined file adds `map_azimuth_deg` on a UWB line that has both `heading` and `azimuth_deg` when a positioned sample on the same level is at or before that line, and leaves the recorded angle and heading in place. The original walk file does not gain `map_azimuth_deg`. Recorded ARCore poses and step points stay. The original files stay unless the user confirms Replace, which removes them from this list and leaves the new file. Collection still does not merge the recorded frames into one x/y.

Contention is computed when the map is drawn. It is not written into the walk. The floor defaults to −82 dBm and the margin to 10 dB. Both stay on this phone. The coverage thresholds stay separate. Contention colors only two radios of the selected SSID. Coverage colors remain when no SSID is selected. A placed scan sample is highlighted when two different radios of that SSID are each at or above the floor on overlapping spectrum. The margin marks a sample whose strongest and second-strongest of those radios are within that many dB. Inspecting a highlighted sample lists the radios, with channel and RSSI. Hidden names stay hidden.

Overlap uses the center and the width. Two 20 MHz networks on 2.4 GHz overlap when `channelOfMhz` differs by 4 or less, so channel 1 overlaps channel 5 and does not overlap channel 6. A wider width uses its megahertz span, center ± width/2. `80+80` uses each stored center as an 80 MHz span, and a missing center is left out. A missing width is a 20 MHz span at `freq_mhz` and is not stored back as a width string. A shared edge does not overlap. Channel 36 and channel 40 at 20 MHz do not overlap. Channel 1 still overlaps channel 5.

On the live map, with an SSID selected, the user can turn on a warning tint for a contending sample. The control defaults off. Turning it off leaves the coverage colors. The tint is not those colors. The live tint reads the same floor and margin.

After the walk, a radio with no surveyed pin can be drawn at an estimated position with an uncertainty. The estimate uses scan samples that pass the current map query and that `drawPlace` puts in one frame. A success `rtt` line with its own placeable snapshot is a station at that place for its BSSID. A success line with only `scan_seq` stays on that scan. A fail is not a station. A range tightens the uncertainty. An estimate with no range is labeled RSSI-only and is drawn large enough that it does not look like a pin. Narrowing the query recomputes the estimate. Inspect shows the samples and ranges used. The estimate is not drawn on the live map and is not written into the file. A pin places that whole radio, including BSSIDs tied to it by `mbssid` or `mld`. No estimate is drawn for that radio, and the pin is not moved.

When two walks of a level are shown together, the user sets each SSID to unchanged, test, or exclude. The default is test. The choice lasts for the session and is not written into a file. The fit uses the positions already drawn, including the other walk's current similarity. A placed pin is that radio's position. A radio with no pin uses its estimate. Radios that disagree beyond the larger uncertainty are probably moved and are not anchors. Two pins disagree past 2 meters. A radio heard in only one walk is listed as added or removed and is not an anchor. Per SSID the report says how many agree, how many look moved, and how many are in only one walk, plus whether anything in the set moved. The user can change a group and refit. The anchor residual stays visible. The refit does not write a combined file. There is no planned-spot import and no venue-SSID map.

The recording screen is still where a run starts and stops. The walk list, share, and delete stay. Opening a listed walk shows one level. When the file has more than one level id, the user picks the level.

## Out of this app

Joining to AP logs, a score, roam and disconnect tracking, syslog, the phone MAC, an NTP query, BLE channel sounding, and Wi-Fi NAN.
