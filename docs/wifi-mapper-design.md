# Wi-Fi Mapper — design

Developer notes. This file stays English. It is not a user manual and it is not translated.

The phone records a walk. Another device can import the file. Other work joins it to AP logs. This app does not draw coverage, compare walks, or score a change.

## Three records

A level is one 2d slice of a building. There are few of them. During a run the user can move to another level and can come back. Each change writes a `level` line. Older lines keep the level they were recorded on. A later run may use the same level id. That run writes its own file. The session never appends into another run. Post-analysis may put runs together.

A run is one walk and one JSONL file.

A scan report is one fresh Wi-Fi result list. There are many. Channel, power, and position may differ from one report to the next, so reports are not merged.

A frame is not a fourth record. The step x/y for a level starts the first time this run is on that level, pauses while another level is current, and continues on return. A later run starts a new origin. ARCore stays in ARCore's frame. GPS stays lat/lon. Collection does not convert sources into one shared x/y.

## One line, one snapshot

Each line is one JSON object, flushed before the next scan is handled, and valid on its own. It repeats schema version, sequence, device id, run id, level id, UTC milliseconds, and monotonic microseconds.

The location snapshot is taken when the result list arrives. There is no second snapshot. `mono_us` and `heard_us` are elapsed-realtime microseconds. UTC is not shifted. A GPS-UTC offset is stored beside the clocks when a fix has one. The app does not contact a time server.

A missing measurement is an omitted key. The file has no JSON null. A real zero is `0`. A parsed bit that is clear is `false`.

## What a BSSID carries

`rssi` is dBm. `freq_mhz` is always stored. There is no band field. A BSSID whose hear-time is older than the scan is kept.

`rnr` is one entry per neighbor the beacon names: that neighbor's BSSID when the element has one, operating class, channel, and that neighbor's own co-located and same-SSID bits when the BSS Parameters octet is present. `mbssid` is the other BSSIDs that share the radio, derived from the profile index. Neither is a boolean. `mld` is the MLD address of a BSSID the phone heard. The writer does not group BSSIDs by MAC address. No beacon hex is stored.

RTT ranges every 802.11mc or 802.11az responder, in batches of the platform cap, and keeps weak and failed results. Strength is not a reason to skip one. One-sided ranging is not requested.

## Level prompt

The barometer is stored as pressure. It never selects a level. While a run is open it is watched between scans. A change faster than weather opens one prompt. The starting threshold is 0.15 hPa across 10 seconds, in `levelPromptHpa` and `levelPromptWindowS`. The prompt does not say how far. Lines written while it is unanswered stay on the current level and set `level_prompt`. The user picks the level, including the current one.

## Debug report and tips

Help is the only screen that sends a debug report. The address is david+wifimapper@lang.hm. The seed body is the version name, the version code, the Android release, the SDK integer, the manufacturer, the model, and the ABIs, then a blank line and a place for the user's message. The seed body excludes location, BSSIDs, the walk file, and the device id. About does not send that mail.

About is the only screen that queries Play products `tip_small`, `tip_medium`, and `tip_large`. Billing connects when the user taps Tip, or to finish a tip already recorded on this phone. An ordinary open does not connect. The dependency is `com.android.billingclient:billing-ktx:8.0.0`.

## Out of this app

Joining to AP logs, coverage colors, a score, roam and disconnect tracking, whether the phone is associated, screen-off recording, syslog, the phone MAC, an NTP query, and pairing or session setup for UWB, BLE channel sounding, or Wi-Fi NAN. Screen-off ends the run.
