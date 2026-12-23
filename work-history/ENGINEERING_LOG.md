# ENGINEERING_LOG


## 2026-08-21 - clone-orchestration-project execution start

- Approved plan: sandbox/plans/clone-orchestration-project-20260821-1819-plan.md
- Work: add ./clone-orchestration-project to clone this example into git_home/<name> with orchestration + master worktrees
- First action per STANDARD BLOCK; host has no ./build_app (phase gate: bash -n + forensic read)

## 2026-08-21 - clone-orchestration-project landed (staged)

- Added ./clone-orchestration-project (discovery, clone --no-hardlinks as primary, orchestration+master worktrees, fix-perms --skip-sudoers)
- README.md + project-facts.md document the helper
- Verified: bash -n; --dry-run SomeName from this tree, git_home, and --source (same source/dest)
- git commit blocked: ai-orchestrator has no user.name/email (changes remain staged)

## 2026-08-21 - clone-seed-worktree-config execution start

- Approved plan: sandbox/plans/clone-seed-worktree-config-20260821-1840-plan.md
- Work: seed dest+master project.config via ve_seed_worktree_project_config; dest-root DAC 2775; --repair; repair torque-ford-gas-tracking
- First action per STANDARD BLOCK; host has no ./build_app

## 2026-08-21 - clone-seed-worktree-config script landed; live --repair blocked

- clone-orchestration-project now seeds dest+master project.config via ve_seed_worktree_project_config, dest-root chown 2775, and --repair
- Live --repair of torque-ford-gas-tracking failed in this session: dest is 770 dlang:dlang and sudo is blocked (Landlock no-new-privileges)
- Human: run as dlang ./clone-orchestration-project --repair /home/dlang/git/torque-ford-gas-tracking

## 2026-08-21 - clone-landlock-exec-dac execution start

- Approved plan: sandbox/plans/clone-landlock-exec-dac-20260821-1901-plan.md
- Work: fix-perms lists agent-landlock+env; clone do_fix_perms uses this tree fix-perms with explicit DEST and DEST/master; force landlock 775
- First action per STANDARD BLOCK; host has no ./build_app

## 2026-08-21 - clone-landlock-exec-dac landed

- fix-perms: agent-landlock and env in executable-scripts list (2775/775 o+x)
- clone-orchestration-project: this-tree fix-perms --skip-sudoers DEST and DEST/master; force landlock 775
- Live dest not repaired from this session (sudo/Landlock nnp). Human: --repair torque-ford-gas-tracking as dlang

## 2026-11-12 - publish libpin kit 2026.10.24

- Vendored the libpin kit (fetch-deps, get-artifacts, VERSION, libpin-sandbox, libpin-bwrap, libpin-landlock) from libpin@1a98c91 (LIBPIN_VERSION 2026.10.24).
- rules.manifest now shares the full kit, not only fetch-deps, so deploy-orchestration can propagate it.
- Vendored fetch-deps keeps git_home=@@GIT_HOME@@ for manage-configs smudge (a leftover token is a hard error in this kit).
- .gitignore un-ignores third_party/VERSION so the kit stamp can be tracked.
- example pin: source_kind=seed-src, default=false, required artifact sha256.
- Kit tests: libpin/kit/tests/run.sh passed 134 / failed 0 at 1a98c91.

## 2026-11-14 - wifi walk collection execution start

- Approved plan: sandbox/plans/wifi-walk-collection-20261114-0026-plan.md
- Work: append-only JSONL walk recorder, collectors, codec tests, and the recording screen
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test

## 2026-11-14 - docs and translations execution start

- Approved plan: sandbox/plans/docs-and-translations-20261114-1811-plan.md
- Work: install the design note and English manual, add Help, About, and the manual reader, add scripts/i18n-outstanding, and translate the shipped locales
- First action per standard-plan-compliance-block.md

## 2026-11-14 - docs and translations continue

- Continuing the sent docs plan after the stopped executor
- Install the channel-ref design note and manual, keep Help, About, and the reader, and fill the locale catalogs
- English-only locale filter stays; debug email and Play tips are a later plan

## 2026-11-14 - help email, tips, and locales execution start

- Approved plan: sandbox/plans/help-email-tips-locales-20261114-2100-plan.md
- Work: Help sends a debug report, About can take a Play tip, and the build packages the shipped locale catalogs
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test

## 2026-11-14 - collection gaps execution start

- Approved plan: sandbox/plans/collection-gaps-20261114-2326-plan.md
- Work: keep a walk recording until Stop, record scan timing, association, GPS, RTT, and UWB, and list and share walks
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test

## 2026-11-15 - level map execution start

- Approved plan: sandbox/plans/level-map-20261114-2336-plan.md
- Work: draw one level as a path and coverage blobs, live and from a stored walk, with filters and thresholds on the phone
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test

## 2026-11-15 - map align execution start

- Approved plan: sandbox/plans/map-align-20261114-2336-plan.md
- Work: optional BSSID on a mark, align two level maps by hand and by shared labels, optional floor plan
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test

## 2026-11-15 - Combine and compare walks

- Implementing map-compare-20261114-2336-plan.md: draw stored map points, write a combined walk from aligned runs, and compare two level maps by flip, side by side, and difference color.

## 2026-11-15 - I am at an AP execution start

- Approved plan: sandbox/plans/map-at-ap-20261115-0249-plan.md
- Work: one live-map button records the loudest real AP at the current snapshot, joins an open or OWE SSID only through the system dialog, and stores LLDP only when the SDK exposes it
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test

## 2026-11-15 - contention and AP placement execution start

- Approved plan: sandbox/plans/map-contention-placement-20261114-2336-plan.md
- Work: highlight overlapping radios on the opened map, optional live warning tint, estimate unplaced radios from the walk, and refit two walks by SSID group
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test

## 2026-11-15 - manual matches the map execution start

- Approved plan: sandbox/plans/manual-matches-map-20261115-0351-plan.md
- Work: describe the level map, dB difference, and mark alignment in the manual and Help, and translate those changed sentences
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test

## 2026-11-15 - design note compares walks execution start

- Approved plan: sandbox/plans/design-compares-walks-20261115-0420-plan.md
- Work: the design note opening says the app draws one level and compares two walks of a level, and does not score a change
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test

## 2026-11-15 - location sources default on execution start

- Approved plan: sandbox/plans/location-defaults-20261115-0500-plan.md
- Work: GPS, steps, and camera tracking start on when this phone can use them, and a saved choice stays
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test

## 2026-11-15 - contention overlap matches the channels execution start

- Approved plan: sandbox/plans/contention-overlap-20261115-0500-plan.md
- Work: overlap only when spans share an interior, except the 2.4 GHz 20 MHz channel rule, and color contention only when both radios are the selected SSID
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test

## 2026-11-15 - uwb heading execution start

- Approved plan: sandbox/plans/uwb-heading-20261115-0500-plan.md
- Work: record the rotation-vector heading on each UWB line, including when steps are off
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test

## 2026-11-15 - Combine only after each stretch is lined up

- Alignment stays in memory per frame key. Save map points does not write the walk. Combine writes a new file only when every positioned stretch is in the first walk's frame.

## 2026-11-15 - UWB map direction execution start

- Approved plan: sandbox/plans/uwb-map-direction-20261115-0713-plan.md
- Work: store UWB azimuth in degrees and write map_azimuth_deg on the combined file only
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test

## 2026-11-15 - file format inventory execution start

- Approved plan: sandbox/plans/file-format-20261115-0851-plan.md
- Work: one English inventory of app files and every key a walk line writer emits, plus a test that a sample of each line type stays inside that list
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test

## 2026-11-15 - path ready notice execution start

- Approved plan: sandbox/plans/path-ready-20261115-0851-plan.md
- Work: before Start, say so when neither camera tracking nor steps will produce a path; Start stays enabled
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test

## 2026-11-15 - position trail execution start

- Approved plan: sandbox/plans/position-trail-20261115-0925-plan.md
- Work: write a position trail while a run is open, put position on rtt, lldp, and ble lines, and place the path from that trail
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test

## 2026-11-15 - beacon elements, BLE ads, rooted LLDP execution start

- Approved plan: sandbox/plans/beacon-ble-lldp-20261115-1014-plan.md
- Work: store beacon elements 221 and 133, write every BLE advertisement, restart the unfiltered scan every 25 minutes, and listen for LLDP only through a helper started with su
- First action per STANDARD BLOCK

## 2026-11-15 - venue SSID map execution start

- Approved plan: sandbox/plans/venue-ssid-map-20261115-1055-plan.md
- Work: save marked building SSIDs and radio positions per level, and load them as the reference frame on a later walk
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test

## 2026-11-15 - floor plan level frame execution start

- Approved plan: sandbox/plans/floor-level-frame-20261115-1142-plan.md
- Work: keep a floor image in the level frame; do not draw or rewrite it from another walk's own picture

## 2026-11-15 - append-only recording execution start

- Approved plan: sandbox/plans/append-only-recording-20261115-1704-plan.md
- Work: append records and draw the live map from memory; batch Bluetooth advertisements off the main thread; document clocks
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test

## 2026-11-15 - ble record allowlist execution start

- Approved plan: sandbox/plans/ble-record-allowlist-20261115-1734-plan.md
- Work: checkbox gates the walk Bluetooth collection scan; venue ble allowlist filters that scan; keep ble entries through save
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test

## 2026-11-15 - heading and good position execution start

- Approved plan: sandbox/plans/heading-and-good-position-20261115-1811-plan.md
- Work: upright magnetic heading and declination on position lines, one north anchor per ARCore generation, good-position placement, red screen, trail bracket cap, rows at heard_us
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test

## 2026-11-15 - stretch placement execution start

- Work: placement lines for stretch transforms, live map through the latest placement, compass quality rule, stop average, weak combine
- Plan: sandbox/plans/stretch-placement-20261115-1846-plan.md
- Started from builds c20f5524b1c377154e2ed9d0d776db83f1a63138

## 2026-11-15 - At-AP confirm, beacon names, and phone identity

- Implementing plan sandbox/plans/at-ap-confirm-20261115-2014-plan.md from f9e9ebe.
- Store every IE, decode beacon AP names, record on-air Wi-Fi MAC and sent hostname.
- Fresh scan, rank, confirm card, LLDP only when the beacon has no name.
- Throttle screen on API 30+ when throttling is on. Format and design docs updated.

## 2026-11-15 - joint placement solve

- Second pass after the closed-form stretch placement: weighted GPS, RTT and UWB, RSSI hint only.

## 2026-11-15 - GNSS corrections execution start

- Approved plan: sandbox/plans/gnss-corrections-20261115-2214-plan.md
- Work: store raw GNSS epochs and one-shot NTRIP corrections, then a code-differential GPS fix
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test

## 2026-11-15 - startup checks execution start

- Approved plan: sandbox/plans/startup-checks-20261115-2311-plan.md
- Work: show a check screen only when a startup check fails, offer ARCore install without storing the camera off, and record checks on the run line
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test

## 2026-11-15 - several venue files per level

- Implementing venue-files-20261115-2338-plan: many venue files per level, adopt the old path, keep unpositioned Wi-Fi radios out of anchors, pick one file or none at start.

## 2026-11-16 - walk manual and help

- Implementing plan sandbox/plans/walk-manual-20261116-0025-plan.md from 584732a.
- Manual, Help, design note, and format doc match the walk the app records now.
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test

## 2026-11-16 - sandbox tmp cleanup execution start

- Approved plan: sandbox/plans/sandbox-tmp-cleanup-20261116-0420-plan.md
- Work: point each build and its unit-test workers at sandbox/tmp/build_app.<pid> and remove that directory, Gradle temp directories, and leaked /tmp test directories on exit
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test

## 2026-11-16 - opening stretch from the compass anchor

- Approved plan: sandbox/plans/start-anchor-20261116-0452-plan.md
- Work: place the first stretch from its start and the compass, draw it solid, and dash only a step bridge
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test

## 2026-11-16 - incremental placement execution start

- Approved plan: sandbox/plans/incremental-placement-20261116-0544-plan.md
- Work: solve dirty stretches on one worker off the caller, write a placement line only past the draw thresholds, and open a finished walk with one full solve
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test

## 2026-11-16 - One GPS time is one constraint

- Implementing gps-one-constraint-20261116-0719-plan.md: collapse repeated GPS time_ms into one constraint paired with the pose at that time, apply the same separation test to a stop and a nearby fix, and leave an undirected ARCore stretch unplaced until two separated constraints exist.

## 2026-11-16 - placement frames

- Plan: sandbox/plans/placement-frames-20261116-0743-plan.md
- Keep venue x/y and walk-local GPS east/north in separate frames, record the GPS origin, and reproject combine from lat/lon

## 2026-11-16 - at-AP rank ignores band

- Implementing at-ap-rssi-rank-20261116-0829-plan.md: after in-range RTT, rank by strongest RSSI. Band is not a rank. The mark stores rank rtt or rssi.

## 2026-11-16 - NTRIP wait uses decoded corrections

- A steady station, satellite set, and ranges lengthens the NTRIP wait. The MSM epoch is not a change. age_ms is receipt minus that epoch in UTC, and a GGA sentence is sent only from the current fix.

## 2026-11-16 - play permissions execution start

- Approved plan: sandbox/plans/play-permissions-20261116-0902-plan.md
- Work: location foreground type unless UWB or at-AP is active; battery settings list; declare INTERNET; exclude NTRIP credentials from backup; privacy note
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test

## 2026-11-16 - no Bluetooth list means no scan

- Approved plan: sandbox/plans/ble-no-list-off-20261116-0922-plan.md
- Work: skip the walk scan when the allow list is empty, record ble_reason no_list, and stop saying an empty list records every device
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test

## 2026-11-16 - DHCP hostname from request and ACK

- Implementing sandbox/plans/dhcp-hostname-20261116-0942-plan.md on master at 33c6718e.
- Stop copying device_label into dhcp_hostname. Record PTR and DHCP request/ACK on the association line. Update the format doc and the format-key sample.

## 2026-11-16 - access-point reverse DNS

- Implementing sandbox/plans/ap-reverse-dns-20261116-2026-plan.md on master at b01ac48e.
- After beacon and LLDP miss, reverse-lookup the AP address only when the current association can already see that BSSID. Record rdns on the mark. No extra join.

## 2026-11-16 - startup nearby and activity permissions

- Implementing sandbox/plans/startup-more-permissions-20261116-2049-plan.md on master at 96b060a2.
- Add check-screen rows and checks keys for NEARBY_WIFI_DEVICES (API 33+) and ACTIVITY_RECOGNITION (API 29+). Rows open app details. Manual and format sample name both.

## 2026-11-16 - compass quality stays with its stretch

- Implementing sandbox/plans/compass-per-stretch-20261116-2058-plan.md on master at 61c7f1bc.
- Store field_ut and field_spread_rad on the anchor when it is written. Score each stretch from its own anchor. Count direction readings that share a constraint as one.
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test

## 2026-11-16 - closed-form residual grade

- Implementing sandbox/plans/residual-grade-20261116-2123-plan.md on master at 92a9f6e3.
- A count-based solid grade drops past residual_solid_m and residual_strong_m. Over residual_weak_m the worst constraint is left out and the fit is solved once more.
- The live map keeps a higher drawing and the recording screen names that fix. The three limits are walk settings on the run line.
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test

## 2026-11-16 - range geometry and step drift

- Implementing sandbox/plans/placement-quality-20261116-2212-plan.md on master at a56eb3b57fcc0cc260f4e2edfbf2535e3cb743aa.
- A one-responder range fit along a line stays the closed form with geometry line. An L path or three responders is ok. Steps with two fixes store heading_drift_rad_per_m and draw it. Field band and UWB azimuth use existing limits.
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test

## 2026-11-16 - orientation frames

- Implementing sandbox/plans/orientation-frames-20261116-2301-plan.md on master at e0eb594c52707ccfb654f62e3b6a2d167477afc5.
- Declination from GPS, then network, then last known, then the venue row. UWB angle support and rotation-vector quaternion on the run and result. Angle frames, and camera map azimuth from ARCore yaw.
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test

## 2026-11-16 - at-AP session execution start

- Approved plan: sandbox/plans/at-ap-session-20261116-2342-plan.md
- Work: keep camera, steps, and rotation running during the at-AP card; live end pose; S() range; throttle retry; Android 11 manual
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test

## 2026-11-17 - custom beacon position execution start

- Approved plan: sandbox/plans/beacon-position-20261117-0101-plan.md
- Work: decode vendor element 221 OUI 57:4d:01 type 227 into BSSID name and position; judge the position at scan store; use an accepted position as a mark anchor
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test
- Started from builds 03e44e8e45c8e950f80fbed17b5a581259513c9e

## 2026-11-17 - LLDP listen execution start

- Approved plan: sandbox/plans/lldp-listen-20261117-0136-plan.md
- Work: join LLDP multicast in the helper, record sender and interface, hold a multicast lock, attribute a listen line to the pinned join network's WifiInfo
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test
- Started from builds 8043bff354d58be7e46fe745f9f8bd8532afeca4

## 2026-11-17 - Combined-file identity and map selectors

- Implementing sandbox/plans/map-combine-20261117-0208-plan.md on master at 2efffd1a0612756bbc151be872510ac76d7a7ea8.
- Stretch identity becomes source run plus level plus frame. Record joins use source run plus seq. North-anchored hand fits store rotation 0. Estimates group by the map frame. SSID report counts untested radios. Floor meta names its stretch. Map query gains a minimum-sample field.

## 2026-11-17 - solver results and drawing execution start

- Approved plan: sandbox/plans/solver-results-20261117-1643-plan.md
- Work: keep moving GPS fixes separate, average only a stop, grade GPS with gps_residual_rms and horizontal accuracy, dash every weak placement except the walk's opening stretch, and place surveyed radios with no lat/lon tie
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test

## 2026-11-17 - incremental placement and opening a walk

- Approved plan: sandbox/plans/incremental-open-20261117-1752-plan.md
- Work: incremental live placement from kept per-stretch state, published draw state without copying the walk, LLDP signal instead of polling, open/re-solve/save as separate actions, write thresholds on the run line
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test
- Started from builds 01d67049ae35c8ec584169d9cfb86ee570b1f75d

## 2026-11-17 - NTRIP match, DHCP capture, and privacy text

- Approved plan: sandbox/plans/ntrip-dhcp-privacy-20261117-1931-plan.md
- Work: clock-removed NTRIP match with cached GPS ephemeris, rounded GGA only when the mount needs it, DHCP listen before an at-AP join and Start without waiting on PTR or DHCP, privacy text
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test
- Started from builds 0aa33bc20a18a4cf0101307edd342749a1b73ab6

## 2026-11-17 - unit test facts execution start

- Approved plan: sandbox/plans/unit-test-facts-20261117-2010-plan.md
- Work: name testDebugUnitTest as the unit-test task in project-facts.md; leave the Gradle hook and the local build scripts
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test
- Started from builds ec6284265b9aa9f7e6f6e53f301dd0665a700832

## 2026-11-17 - canon build_app execution start

- Approved plan: sandbox/plans/canon-build-app-20261117-2013-plan.md
- Work: replace build_app and android-build-info with the canon copies and drop the local unit-test Gradle hook and WIFI_MAPPER_TMP override
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test
- Started from builds 2889a652ca56974dc267f0f943906fe4b14f0a91

## 2026-11-18 - binary walk file execution start

- Approved plan: sandbox/plans/binary-walk-20261118-0541-plan.md
- Work: replace the JSONL walk with an append-only paged binary file, a sibling track, and a command-line JSONL converter
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test

## 2026-11-18 - align walk read execution start

- Approved plan: sandbox/plans/align-walk-read-20261118-0849-plan.md
- Work: load the walk being aligned with readWalkBytes and its track, same records as an opened walk
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test

## 2026-11-19 - native walk engine

- Approved plan: sandbox/plans/native-walk-engine-20261119-0408-plan.md
- Work: native walk file, position, placement, filter, and differential; Kotlin keeps UI and Android calls
- Preflight matched master at e09e4ea41fd92d4a0291742c4c6941ae0d38ea64

## 2026-11-20 - walk file integrity and format

- Approved plan: sandbox/plans/walk-file-format-20261120-0141-plan.md
- Work: mapping and handle lifetime, record layout, channel and width codes, lock-free readers, position handoff, Linux decode tool
- Preflight matched master at 676abfe1ce8863f06bb17ee71c58b5b9bf63e56e

## 2026-11-20 - walk screens execution start

- Approved plan: sandbox/plans/walk-screens-20261120-0324-plan.md
- Work: drawer of Prepare, Walk, Review, Settings; coverage disk from stored scan RSSI
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test
- Preflight matched master at 3bf5f343fd03130394d6134bfc3445df993b58fe

## 2026-11-20 - test temp directories execution start

- Approved plan: sandbox/plans/test-temp-dirs-20261120-0536-plan.md
- Work: point unit-test temp directories at an explicit parent and remove them before the test returns; delete leaked /tmp directories this user owns
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test
- Preflight matched master at 73e14d7fb4eadd2d662f2f1251d366ffc69660fb

## 2026-11-20 - walk radio execution start
- Plan: sandbox/plans/walk-radio-20261120-0141-plan.md
- Work: stock scans keep a fresh window, one RTT per Multiple BSSID beacon with busy retry and not-available pause, UWB peers time out on their own, channel popup and ranging use signed wireless-regdb plus the device list.
- First action: clock the scan window before startScan and keep only results inside it.
- Preflight HEAD: 8ac7856b5e8115eb09daf158e162b6c090d16543

## 2026-11-20 - walk radio review fixes

- Plan: sandbox/plans/walk-radio-20261120-0141-plan.md
- A late range for a scan that is no longer staged increments the walk summary and is not merged into the next scan.
- An unavailable RTT radio pauses ranging and records not_available.
- The GNSS developer-option sentence covers Android 8 through 11, which is API 26 through 30.

## 2026-11-20 - pause queued RTT

- Plan: sandbox/plans/walk-radio-20261120-0141-plan.md
- A not-available pause holds groups already queued or waiting to retry. They are not started until the platform says RTT is back.

## 2026-11-20 - venue and display execution start

- Approved plan: sandbox/plans/venue-and-display-20261120-0141-plan.md
- Work: one venue file for every floor, sticky mapped positions, stop accuracy, live placement without the track, compass, anchor pose
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test

## 2026-11-20 - venue live placement review

- Plan: sandbox/plans/venue-and-display-20261120-0141-plan.md
- A live pass does not pack the position history. Each position, gps, and gnss sample is noted once on the open placement cache, and the live solve does not append those rows again.

## 2026-11-20 - venue anchor review

- Plan: sandbox/plans/venue-and-display-20261120-0141-plan.md
- A live segment stays when the mapped position moves less than 300 mm, including a better rank. An estimated slant does not replace the pin or become a hard anchor, and a range on a member BSSID stays the same device.

## 2026-11-20 - venue anchor grade stays with the segment

- Plan: sandbox/plans/venue-and-display-20261120-0141-plan.md
- A better rank inside 300 mm keeps the new grade and solved nodes. The drawn coordinates stay.

## 2026-11-20 - venue notice and slant settings

- Plan: sandbox/plans/venue-and-display-20261120-0141-plan.md
- The duplicate notice stays when a venue file opens. A planned row does not remain beside a real position. A public BLE address matches. A ranged BSSID is stored with the place settings for unknown z and the at-AP offset.

## 2026-11-20 - venue pose handoff and live solve

- Plan: sandbox/plans/venue-and-display-20261120-0141-plan.md
- An anchor pose is kind 3 in venue coordinates and does not replace an AR or steps pose. A live solve snapshots the open cache and does not hold that lock across the placement pass.

## 2026-11-20 - venue live pass and anchor publish

- Plan: sandbox/plans/venue-and-display-20261120-0141-plan.md
- A live pass appends the records added since the last pass. It does not copy the open cache and it does not read the track.
- An anchor pose is published over an AR or steps pose, including a range to an estimate or a UWB entry.
- An estimated mark on another floor keeps the other-floor mark.

## 2026-11-20 - venue live groups and anchor pose

- Plan: sandbox/plans/venue-and-display-20261120-0141-plan.md
- A live pass appends new records into stretch groups. It does not regroup the whole walk.
- Anchor poses and the position handoff share one writer mutex. One range is not published on the AP.

## 2026-11-20 - walk north execution start

- Plan: sandbox/plans/walk-north-20261120-0357-plan.md
- Work: store the averaged phone-top magnetic north offset, add finite declination only where that yaw meets GPS or the map, and cap a rejected compass or out-of-gate steps scale below solid
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test

## 2026-11-20 - walk north landed

- Plan: sandbox/plans/walk-north-20261120-0357-plan.md
- An AR generation stores the averaged phone-top magnetic offset, and a finite declination is added only where that yaw meets GPS or the map.
- A rejected compass or a steps scale outside the AR scale gate is at most strong.

## 2026-11-20 - walk north review fix

- Plan: sandbox/plans/walk-north-20261120-0357-plan.md
- A drawn AR frame adds a finite declination when the placement stores no yaw. The stored anchor heading stays magnetic.
- A compass-rejected placement stays off the fast grade, so it cannot become solid.

## 2026-11-20 - walk page and review chrome

- Approved plan: sandbox/plans/walk-ui-20261120-1933-plan.md
- Work: scan clock on the walk map through the BLE window, continue or new walk, coverage bar, location row, filter sections, DGPS/NTRIP from the phone's GPS fix
- First action per standard-plan-compliance-block.md

## 2026-11-20 - walk page and review chrome landed

- Plan: sandbox/plans/walk-ui-20261120-1933-plan.md
- The walk map keeps the scan clock, coverage bar, and location row after Stop. Continue appends to that file. New walk starts a different file.
- Settings names the scan interval and the scan timeout. DGPS/NTRIP searches from the phone's GPS fix, with RTK2go and a caster file.

## 2026-11-21 - silent mount probe execution start

- Approved plan: sandbox/plans/ntrip-silent-probe-20261121-0202-plan.md
- Work: treat socket close before first byte in mount probe as not connected, leave search place unset
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test

## 2026-11-21 - field test fixes execution start

- Approved plan: sandbox/plans/field-test-fixes-20261121-2330-plan.md
- Work: AR camera ground frame (tx, -tz), walk pause vs stop/start segments, four-state source row, RTK2go email entry
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test

## 2026-11-22 - field test fixes landed

- Plan: sandbox/plans/field-test-fixes-20261121-2330-plan.md
- AR camera poses map to 2D local ground frame as (tx, -tz) across Kotlin and native engine so turns match compass orientation.
- Pause button pauses Wi-Fi scanning while keeping sensors, tracking, and continuous stretch alive. Stop and Continue reloads existing records and starts a distinct source_run segment that is not step-bridged across the stop gap.
- Four-state location source row (OK green, DEGRADED amber, BAD red, OFF grey) with non-color badges, and persistent WAAS/satellite status across walk stop.
- Visible, bordered RTK2go email entry on DgpsActivity saved on every edit, IME Done, focus loss, and onPause.

## 2026-11-22 - NFC tag locations and QR code anchors execution start

- Approved plan: sandbox/plans/nfc-qr-anchors-20261122-0213-plan.md
- Work: Add passive NFC tag location support controlled only by 'Support NFC tag locations' setting, QR scan button inside mark card with ARCore camera frame rate-limited tap and Camera2 fallback, surveyed/sync-point anchor semantics in venue files and native solver, venue save preservation and measured anchor export.
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test

## 2026-11-22 - review tools npe and polish execution start

- Approved plan: sandbox/plans/review-tools-npe-and-polish-20261122-0830-plan.md
- Work: fix LevelMapActivity tools/close NPE, HelpActivity light system bars, recording.xml mark_card margins, and add WalkUiTest regression tests
- First action per STANDARD BLOCK: exec-preflight and append-to-engineering-log

## 2026-11-22 - review tools npe and polish landed

- Plan: sandbox/plans/review-tools-npe-and-polish-20261122-0830-plan.md
- Resolved LevelMapActivity Tools and Close button NPE by caching toolsPanel at activity scope instead of calling Button.findViewById.
- Configured light status and navigation bar icons via WindowCompat in applySystemBarInsets() for legibility on light theme under Android 15 edge-to-edge.
- Replaced mark_card layout_margin with start/top/end margins preserving layout_marginBottom=64dp to sit above Walk bottom controls.
- Added WalkUiTest regression tests covering all three fixes.

## 2026-11-23 - Merge overlapping coverage circles execution start

- Approved plan: sandbox/plans/merge-overlapping-coverage-circles-20261123-0515-plan.md
- Work: Replace last-one-wins per-sample canvas.drawCircle with order-independent, footprint-clipped IDW coverage surface cached in world-space Bitmap; suppress non-scan mark open circles in Difference mode; fix Review contention tinting for native Engine.mapOpen walks.
- First action per STANDARD BLOCK: exec-preflight and append-to-engineering-log

## 2026-11-23 - Merge overlapping coverage circles landed

- Plan: sandbox/plans/merge-overlapping-coverage-circles-20261123-0515-plan.md
- Implemented pure-Kotlin footprint-clipped inverse-distance-weighted (IDW) coverage surface rasterizer in CoverageSurface.kt.
- Cached world-space Bitmap in LevelMapView for smooth pan/zoom with clean Bitmap recycling on rebuild and view detach.
- Suppressed hollow DIFF_NONE open circles for non-scan marks when valid filled Difference pixels exist.
- Fixed Review contention tinting for walks loaded via native Engine.mapOpen (mappedSamples path) using contentionForObservations.
- Added comprehensive unit tests in CoverageSurfaceTest and LevelMapTest verifying bit-for-bit order independence, footprint clipping, overlap blending, uniform alpha, large-span non-vanishing, and Review contention.

## 2026-11-23 - Enable R8 minification execution start

- Approved plan: sandbox/plans/enable-r8-minify-20261123-0525-plan.md
- Work: Enable R8 code shrinking/obfuscation, resource shrinking, and native symbol tables for release builds; add ProGuard rules preserving com.davidlang.walkformat.Engine and native methods; add regression test verifying release R8 config and Engine JNI exports.
- First action per STANDARD BLOCK: exec-preflight and append-to-engineering-log

## 2026-11-23 - Enable R8 minification landed

- Plan: sandbox/plans/enable-r8-minify-20261123-0525-plan.md
- Configured release build type in app/build.gradle.kts with isMinifyEnabled = true, isShrinkResources = true, proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro"), and ndk { debugSymbolLevel = "SYMBOL_TABLE" }.
- Created app/proguard-rules.pro keeping com.davidlang.walkformat.Engine and its native methods intact, plus SourceFile and LineNumberTable attributes.
- Added WalkUiTest.releaseMinifyKeepsEngineJniBindings regression test verifying release R8 configuration, proguard keep rules, and bidirectional correspondence of all 35 JNI bindings between native/walkengine/walk_jni.c and Engine.kt.

## 2026-11-23 - Modernize app look and feel to Material 3 execution start

- Approved plan: sandbox/plans/modernize-ui-look-and-feel-20261123-0600-plan.md
- Work: Replace Android 5.0 flat gray widgets with a cohesive Material 3 visual system across Walk, Prepare, Settings, Review, Navigation Drawer, Filter dialogs, DGPS, Help, About, and Manual while preserving all view IDs, widget classes, user strings, and test contracts.
- First action per STANDARD BLOCK: exec-preflight and append-to-engineering-log

## 2026-11-23 - Modernize app look and feel landed

- Plan: sandbox/plans/modernize-ui-look-and-feel-20261123-0600-plan.md
- Created AppTheme in app/src/main/res/values/styles.xml extending Theme.DeviceDefault.Light.NoActionBar with Material 3 palette and allCaps = false.
- Created XML shape drawables in app/src/main/res/drawable/ for rounded cards (bg_card, bg_floating_card), dark-glass map HUD pills (bg_hud_pill), outlined input boxes (bg_input_box), and top app bars (bg_top_bar).
- Implemented central UiStyle.kt providing programmatic styling for primary, danger, warning, tonal, dark-glass map floating, compact 44dp icon, nav item buttons, outlined input boxes, styled spinners, and typography helpers.
- Updated nav_drawer.xml and Nav.kt with app header title, section divider, compact 44dp icon button on nav_menu, and active-destination pill highlights.
- Modernized recording.xml and RecordingActivity.kt with dark-glass map HUD pills, rounded floating cards, semantic Start/Stop/Pause buttons, and card-grouped Prepare and Settings forms with 3-column thresholds.
- Modernized level_map.xml, LevelMapActivity.kt, WalkTransfer.kt, and MapUi.kt with top app bar, floating Fit pill, bottom HUD pill, 2x2 walk action grid, and active gesture button highlighting in Review Tools.
- Modernized DgpsActivity.kt, AboutActivity.kt, HelpActivity.kt, and ManualActivity.kt with consistent top app bars, rounded content cards, and styled action buttons.
- Added WalkUiTest.modernThemeAndUiStyleApplied unit test verifying AppTheme, allCaps = false, and UiStyle helper contracts.

## 2026-11-23 - Android 6.0 (API 23) Compatibility execution start

- Approved plan: sandbox/plans/android-6-compatibility-20261123-2135-plan.md
- Work: Lower minSdk from 26 to 23, add manifest ARCore override, guard or replace API 24-26+ platform/library/Java 8 calls across app.
- First action per STANDARD BLOCK: exec-preflight and append-to-engineering-log

## 2026-11-23 - Android 6.0 (API 23) Compatibility landed

- Plan: sandbox/plans/android-6-compatibility-20261123-2135-plan.md
- Lowered minSdk from 26 to 23 in app/build.gradle.kts and added <uses-sdk tools:overrideLibrary="com.google.ar.core" /> in app/src/main/AndroidManifest.xml.
- Guarded all ARCore entry points in Platform.kt, StartupChecks.kt, RecordingActivity.kt, and ArWalker.kt with Build.VERSION.SDK_INT >= 24.
- Prevented class verification failures on API 23 for GNSS / Wi-Fi RTT by typing PendingAp (mac, responder) and SourceHub (rtt, gnssMeasurements, gnssStatus) fields as Any?, guarding GNSS callbacks and carrierFrequencyHz, and casting inside guarded blocks.
- Guarded RecordingService startForegroundService, NotificationChannel, and Notification.Builder for API 26 compatibility, falling back to startService and deprecated Notification.Builder on API 23-25.
- Added API 26 guards for Location accuracy getters and BLE scan fields; replaced Process.waitFor / destroyForcibly with API 23-safe waitForTimeout and killForcibly in Platform.kt and Dhcp.kt.
- Handled java.time.Duration in Radio.kt retryAfterMillis via reflection to prevent bytecode class verification issues on API 23.
- Replaced java.util.Base64 with pure-Kotlin RFC 4648 Base64 encoder in Ntrip.kt; replaced HashMap.putIfAbsent (API 24) in Placement.kt and Venue.kt; guarded Configuration.locales[0] in ManualActivity.kt.
- Added WalkUiTest.android6Api23CompatibilityIsConfiguredAndGuarded unit test verifying minSdk 23, manifest override, and absence of unguarded API 24/26 standard library calls.

## 2026-11-24 - Walk-screen round execution start

- Approved plan: sandbox/plans/walk-round-20261124-0521-plan.md
- Scope: Source row live short GPS label with W/R/L, scan clock and status wrap fix, 15-second leave grace, Exit confirmation dialog, aligned heading sign, DGPS search-on-leave bug, country save, and placement save model.
- First action per STANDARD BLOCK: exec-preflight and append-to-engineering-log

## 2026-11-24 - Walk-screen round landed

- Plan: sandbox/plans/walk-round-20261124-0521-plan.md
- Corrected aligned heading rotation sign in `turnedPoseQuaternion` and updated `AlignTest` to verify synthetic +90° rotation yields map yaw -90°.
- Preserved pose fields 10–13 in `publish_pose` (native walkengine) alongside fields 6–9.
- Updated source row to show live short GPS label with W/R/L badges and fixed-width groups; clamp status text to 2 lines with tap dialog; paint OFF and hide marks when stopped.
- Moved scan clock below colour bar in fixed-height slot with 20 sp bold text, thin pause countdown progress bar, and "Paused" state label.
- Added 15-second grace period for leaving app via Home/Back/switch before walk closes; wired Exit in nav drawer and notification to confirm before ending open walk.
- Handled configuration changes (rotation, theme, locale) in RecordingActivity without AR restart; added 3 s hold and 3 m ground-point jump detection in ArGeneration.
- Fixed DGPS onPause search-on-leave bug; added country save without focus loss and regdbRules validation.
- Converted Placement settings and LevelMapActivity to focus loss / IME Done save model with validation and collapsible Placement helper; removed apply buttons.
- Updated user manual to reflect drawer Exit, Stop & Exit confirmation, 15-second grace period, scan clock, and source row badges.
- Added unit tests in WalkUiTest for source row states, W/R/L badges, tap reasons, ArGeneration pause/jump, scan clock label, and country validation.

## 2026-12-02 - UWB position records

- Implementing uwb-position-records-20261202-1859-plan.md: each phone-UWB sighting and each Ebyte range line is its own track record. The scan keeps one position. The module reader runs on the location side of SourceHub, not on the wifi-scan thread.

## 2026-12-02 - UWB responder slots

- Implementing uwb-responder-slots-20261202-1859-plan.md: the location-side module thread fills all five destination slots, repeating devices when fewer than five are present, and sets INTV 80 with RN 5. A matching connect does not reset. A refused set does not reset. Writes stay at or above the proven floors.

## 2026-12-03 - project-facts done check

- The Build and Commit lines now say a coder finishes with ./build_app <flags> "<message>" <every changed path>, then ./orch/done-check. <flags> is --standard --test. The Build line alone is never a commit.

## 2026-12-03 - separate GPS and ARCore samples

- Approved plan: sandbox/plans/uwb-separate-samples-20261203-1047-plan.md
- Work: a GPS provider fix is its own gps track record and an ARCore pose is its own position record; the 500 ms tick does not store both; a phone-UWB offer and a scan offer both stay in the live anchor

## 2026-12-03 - detached GPS fixes anchor the current pose

- Review of uwb-separate-samples: a gps record anchors the AR or steps stretch that was current within two seconds, and a fresh last-known GPS fix is written as its own gps record.

## 2026-12-03 - Retry a failed Ebyte configure

- Approved plan: sandbox/plans/uwb-configure-retry-20261203-1057-plan.md
- Work: remember a configure only when it succeeded on this open, and leave AT mode when AT+RESET is refused.
- First action per STANDARD BLOCK: exec-preflight and append-to-engineering-log

## 2026-12-03 - Back off a failed Ebyte configure

- Approved plan: sandbox/plans/uwb-configure-backoff-20261203-1331-plan.md
- Work: a configure that fails for a reason other than a refusal waits 5 seconds before the next try on that open, and a missing AT+RESET reply leaves AT mode.
- First action per STANDARD BLOCK: exec-preflight and append-to-engineering-log

## 2026-12-04 - Pose records during a walk

- Approved plan: sandbox/plans/uwb-record-policy-20261204-0927-plan.md
- Work: store an ARCore pose only at a significant point, store the net change as a breadcrumb, and keep a debug setting that stores every camera frame. During the walk the position file is append-only except a back-fill of the current unanchored segment. A live range leaves the offer when a newer range for that target arrives or when it is older than two seconds.
- First action per STANDARD BLOCK: exec-preflight and append-to-engineering-log

## 2026-12-04 - Pose record review fix

- Review sandbox/connect/uwb-support/dispatch/coder/20261204-101724-IMPLEMENT/review-1.md on sandbox/plans/uwb-record-policy-20261204-0927-plan.md
- A new walk resets the pose policy and the last good pose, so still, distance, and the previous pose do not carry into it.
- An empty live-range pack replaces the native offer, so a removed or expired range leaves it. The packed stride stays four doubles.

## 2026-12-04 - Example venue file

- Approved plan: sandbox/plans/venue-example-20261204-1118-plan.md
- Work: add a placeholder entries venue example and sidecar, and document that example and the entries schema in the file-format notes. The real venue file stays outside the repo.
- First action per STANDARD BLOCK: exec-preflight and append-to-engineering-log

## 2026-12-04 - Live range expiry and the pose that opens a segment

- Approved plan: sandbox/plans/uwb-live-range-expiry-20261204-1143-plan.md
- Work: the 500 ms position tick drops a live range older than two seconds and offers what remains, including an empty pack. A GPS fix, phone-UWB sighting, Ebyte line, or manual anchor that finds no open segment is the seq on the next pose or breadcrumb that opens the segment. A later anchor fills from the record after that pose. An ARCore generation change in a camera sample is a section break, so a breadcrumb does not cross it.
- First action per STANDARD BLOCK: exec-preflight and append-to-engineering-log

## 2026-12-04 - Start and restore the walker's Ebyte module

- Approved plan: sandbox/plans/ebyte-walk-module-20261204-1416-plan.md
- Work: read the attached module before writing, save a restore profile by USB serial, set role 1 and source 0001 for one to five venue anchors, and restore the module before the port closes when the walk stops.
- First action per STANDARD BLOCK: exec-preflight and append-to-engineering-log

## 2026-12-04 - Restore gives up at 15 seconds

- Review fix for sandbox/plans/ebyte-walk-module-20261204-1416-plan.md: the restore checks its 15s limit during the read, the write, and the read-back, sends AT+EXIT when it gives up, and the reader does not close the port while that exchange is still running.

## 2026-12-04 - Restore after a cut-off reset

- Approved plan: sandbox/plans/ebyte-walk-module-20261204-1416-plan.md
- Work: a stop after AT+RESET is sent and before +OK is read stores the needs-restore flag and still runs the restore while the port is open. baseLive is not required.
- First action per STANDARD BLOCK: exec-preflight and append-to-engineering-log

## 2026-12-04 - Ebyte module review fixes

- Approved plan: sandbox/plans/ebyte-module-review-fixes-20261204-1801-plan.md
- Work: require the module memory argument and move the in-memory double to tests; store the tag profile, needs-restore flag, and time when the module becomes the base, and restore a record newer than four hours on process start and on port open; when a venue has no anchor, range the first five heard uwbXXXX modules and rebuild that list when the level changes; point the venue test at a classpath example.
- First action per STANDARD BLOCK: exec-preflight and append-to-engineering-log

## 2026-12-04 - Aged module notice and restore time

- Review fix for sandbox/plans/ebyte-module-review-fixes-20261204-1801-plan.md: walk start keeps the aged-record notice when another serial still needs restore, and a failed stop after a cleared restore stores the time so the next start can apply that record.
- First action per STANDARD BLOCK: exec-preflight and append-to-engineering-log

## 2026-12-04 - Record a coordinate-system segment, and expire a range after one pass

- Approved plan: sandbox/plans/uwb-segment-record-20261204-1653-plan.md
- Work: a live range stays for one pass over that source's current targets plus one extra pass. An ARCore generation is the segment id copied onto pose, breadcrumb, anchor, and heading records written while it is current. An anchor outside a segment stores no segment id. The held anchor and the in-place fill go away.
- First action per STANDARD BLOCK: exec-preflight and append-to-engineering-log

## 2026-12-04 - Segment id follows the live generation, and an Ebyte set has a dwell

- Review fix for sandbox/plans/uwb-segment-record-20261204-1653-plan.md: a stored pose no longer puts a generation back after tracking is lost, the anchor and its pose share the generation current for that call, and a multi-set Ebyte pass uses one second per set.
- First action per STANDARD BLOCK: exec-preflight and append-to-engineering-log

## 2026-12-04 - Expire ranges by the loop, and rename the north record

- Approved plan: sandbox/plans/uwb-offer-lifetime-20261204-2135-plan.md
- Work: an Ebyte range stays until the sorted loop passes that address, a Wi-Fi or phone-UWB range stays until the next scan or ranging round leaves it out, stored headings wait for five degrees or one second, and the magnetic-north record is north_align.
- First action per STANDARD BLOCK: exec-preflight and append-to-engineering-log

## 2026-12-04 - Sort Ebyte slots by address

- Approved plan: sandbox/plans/ebyte-slot-order-20261204-2316-plan.md
- Work: sort the chosen Ebyte addresses by address before they are stored or written into the five slots, and repeat that cycle. The same addresses in another input order do not rewrite the module, and a report in that slot order does not drop a target the module did not skip.
- First action per STANDARD BLOCK: exec-preflight and append-to-engineering-log

## 2026-12-05 - Identify an Ebyte module by plugging it in

- Approved plan: sandbox/plans/ebyte-plug-identify-20261205-1728-plan.md
- Work: a saved serial opens on attach. A new module is the one Ebyte device plugged in during the 20 seconds after the instruction, and that serial is saved. Each open stage is recorded. Nothing waits for an unplug.
- First action per STANDARD BLOCK: exec-preflight and append-to-engineering-log

## 2026-12-05 - Plug-in window ignores a late attach and a departed name

- Review fix for sandbox/plans/ebyte-plug-identify-20261205-1728-plan.md: an Ebyte attach after the 20s deadline does not join the window while permission is still waiting, and a detach drops that device name so one module that leaves and enumerates again is one arrival.
- First action per STANDARD BLOCK: exec-preflight and append-to-engineering-log

## 2026-12-05 - Two plug-in arrivals stay rejected after one unplugs

- Review fix for sandbox/plans/ebyte-plug-identify-20261205-1728-plan.md: once two Ebyte devices have attached in the window, a detach no longer drops that name, so the one that remains is not saved or opened. A lone detach still drops its name so one module that leaves and enumerates again is one arrival.
- First action per STANDARD BLOCK: exec-preflight and append-to-engineering-log

## 2026-12-05 - Read a plug-in arrival after the serial read passes the window

- Approved plan: sandbox/plans/ebyte-plug-identify-20261205-1728-plan.md
- Work: a device that attached before the 20s deadline is still read when the first serial read runs past the window. A lone detach during that read leaves the one remaining pre-deadline arrival to be read and saved.
- First action per STANDARD BLOCK: exec-preflight and append-to-engineering-log

## 2026-12-05 - A saved serial does not skip the unread plug-in arrival

- Review fix for sandbox/plans/ebyte-plug-identify-20261205-1728-plan.md: when the device just read detaches during that read and exactly one other Ebyte attached before the deadline, that remaining device is read and saved even if the serial just read was already saved.
- First action per STANDARD BLOCK: exec-preflight and append-to-engineering-log

## 2026-12-05 - A saved serial stays closed while two arrivals remain

- Review fix for sandbox/plans/ebyte-plug-identify-20261205-1728-plan.md: a saved serial is not opened while two Ebyte arrivals are still on the plug-in list, including after one of them detaches. The test no longer expects that open.
- First action per STANDARD BLOCK: exec-preflight and append-to-engineering-log

## 2026-12-05 - A heard Ebyte list stays until the level changes

- Keep the first heard module list on a walk with no venue anchors. Later scans do not reconfigure it. A level change, or a venue that has anchors, replaces it.
- Plan: sandbox/plans/ebyte-heard-list-stable-20261204-1920-plan.md
- First action per STANDARD BLOCK: exec-preflight and append-to-engineering-log

## 2026-12-05 - uwb rejoin

- Plan: sandbox/plans/uwb-rejoin-20261205-2145-plan.md
- Phone UWB clears the session and advertises a fresh hello when ranging ends or 15 seconds pass with no distance
- The mobile-data startup row appears only when NTRIP is set, the phone has mobile data, and mobile_data_always_on is off

## 2026-12-05 - UWB re-pair advertises hello before the next session

- Review fix for sandbox/plans/uwb-rejoin-20261205-2145-plan.md: endSession keeps the session closed while it joins the old ranging job and advertises a fresh hello, and only then marks the phase undecided so a scan cannot open a session on a stale advert and have that hello replace it.
- First action per STANDARD BLOCK: exec-preflight and append-to-engineering-log

## 2026-12-06 - Probe each plugged-in UWB module

- Approved plan: sandbox/plans/ebyte-plug-probe-20261206-0300-plan.md
- Work: probe and open each module that attaches during the plug window, leave an already-attached unknown device alone, and show built-in UWB on the recording screen without holding prepare.
- First action per STANDARD BLOCK: exec-preflight and append-to-engineering-log

## 2026-12-06 - Probe an arrival that lands during a serial read

- Review fix for sandbox/plans/ebyte-plug-probe-20261206-0300-plan.md: an Ebyte device that attaches while another serial is being read is probed on the next pass. The plug window no longer sleeps until the deadline, and a failed first read no longer ends the window with that second device still unprobed.
- First action per STANDARD BLOCK: exec-preflight and append-to-engineering-log

## 2026-12-06 - Pace a failed phone-UWB re-pair

- Plan: sandbox/plans/uwb-rejoin-pace-20261206-0302-plan.md
- An error close waits 15 seconds before pairing starts again. A flow end or a no-range close still advertises hello and pairs at once.
- A throw while opening the session, or while advertising, leaves the phase undecided instead of closed or half-open.
- First action per STANDARD BLOCK: exec-preflight and append-to-engineering-log

## 2026-12-06 - An attach does not replace an open module

- Review fix for sandbox/plans/ebyte-plug-probe-20261206-0300-plan.md: an attach while a module is open does not assign offered. The open read loop stays on that device, so closePort does not run and permittedKnown does not open the second module while the port is held. The second serial is still probed and saved.
- First action per STANDARD BLOCK: exec-preflight and append-to-engineering-log

## 2026-12-07 - Probe a second module off the walk thread

- Approved plan: sandbox/plans/ebyte-second-probe-20261207-2112-plan.md
- Work: a second module that attaches during a walk is probed on its own thread, so the open module keeps ranging while the USB permission dialog is up. If the first module later unplugs, that second serial stays saved and is not opened for the rest of that walk. An old walk with no built-in UWB key stays unknown. A serial read does not start after the reader has stopped.
- First action per STANDARD BLOCK: exec-preflight and append-to-engineering-log

## 2026-12-07 - Scan in parallel and reopen from the walk file

- Approved plan: sandbox/plans/scan-file-reopen-20261207-2112-plan.md
- Work: open an old walk from the placement stored in the .wm and point the compass at the drawn map's north. Write gps, position, and phone-UWB sightings into the .wm with reserved slots a torn fill cannot drop. Run the other sensors during the Wi-Fi scan and its RTT, and start the pause when that RTT ends.
- First action per STANDARD BLOCK: exec-preflight and append-to-engineering-log

## 2026-12-08 - review-1 scan window location and compass yaw

- An RTT fill now places the scan it closes and puts that window's compass on the live solve.
- The review needle follows the open drawing, and the recording needle stays a slash until that drawing is north-up.

## 2026-12-08 - review-2 scan slot and review needle

- Review fix for sandbox/plans/scan-file-reopen-20261207-2112-plan.md: the scan slot stores the RTT and the closed window, and information elements stay on the scan line, so a scan the writer already stored does not end the walk. An unplaced step drawing on the review map draws the slash.
- First action per STANDARD BLOCK: exec-preflight and append-to-engineering-log

## 2026-12-08 - Map needle yaw and a compass spread of 0

- Resume of sandbox/plans/scan-file-reopen-20261207-2112-plan.md from the map-needle and compass-spread step.
- Each map needle uses the yaw of the drawing that map is showing, including compare OTHER and each beside picture's base stretch.
- A compass spread of 0 is stored and used. choose_direction weights the compass with the other directions even when they already agree.
- First action per STANDARD BLOCK: exec-preflight and append-to-engineering-log

## 2026-12-08 - Walks and venue files in one granted folder

- Approved plan: sandbox/plans/shared-walk-venue-files-20261207-2324-plan.md
- Work: record walks and venue JSON in one persistable read-write folder on this phone, name walks from venue, levels, and start time, and keep the run id as a UUID behind an index. Move the private copies once. Scan attempts stay in filesDir.
- First action per STANDARD BLOCK: exec-preflight and append-to-engineering-log

## 2026-12-08 - review-1 walk index, combined token, and rename

- Review fix for sandbox/plans/shared-walk-venue-files-20261207-2324-plan.md: the manual describes the run-id index. A combined walk places combined after the levels and before the date, including when the date token is first. A failed level rename puts the index back on the document that is still there, so the run stays in the list.
- First action per STANDARD BLOCK: exec-preflight and append-to-engineering-log

## 2026-12-08 - review-2 private walk move is retried

- Review fix for sandbox/plans/shared-walk-venue-files-20261207-2324-plan.md: a private walk whose copy fails stays indexed, is copied again on the next attempt, and recording_migrated is set only after every private walk and venue file has landed.
- First action per STANDARD BLOCK: exec-preflight and append-to-engineering-log

## 2026-12-08 - private files land before the folder is migrated

- Resume of sandbox/plans/shared-walk-venue-files-20261207-2324-plan.md from the migrated-folder and mapped-document step.
- A private walk whose read throws, and a recorded walk already indexed under another name, stay unmigrated until the bytes are in the granted folder.
- Live placement, open, and re-solve read that mapped document. When the shared-storage path is not readable they use the descriptor the file open already has, and a failed path open does not keep the previous placements.
- First action per STANDARD BLOCK: exec-preflight and append-to-engineering-log

## 2026-12-08 - Show module status and record a failed read-back

- Approved plan: sandbox/plans/module-status-20261207-2324-plan.md
- Work: give the Ebyte module its own line under built-in UWB, driven by reader state, and store the read-back or why it failed. Warn only when a read-back shows the settings are wrong. A missed read-back does not set needs_restore.
- First action per STANDARD BLOCK: exec-preflight and append-to-engineering-log

## 2026-12-08 - Module line leaves ranging when a later reset is not confirmed

- Review fix for sandbox/plans/module-status-20261207-2324-plan.md: a configure whose reset finished no longer stays on the old ranging targets, and the old anchor watch cannot replace the new failure. An unacked AT+RESET does not set needs_restore; a missed restore read-back leaves that flag unchanged.
- First action per STANDARD BLOCK: exec-preflight and append-to-engineering-log

## 2026-12-08 - Saved module skips the plug line

- Resume of sandbox/plans/module-status-20261207-2324-plan.md from the saved-module and needs-restore step.
- A saved permitted module already attached does not show "Plug the module in." needs_restore is set only when a restore read-back misses the profile. A later configure leaves that flag and its sentence in place.
- First action per STANDARD BLOCK: exec-preflight and append-to-engineering-log

## 2026-12-08 - Filter the map by SSID, AP, and band

- Approved plan: sandbox/plans/wifi-map-filters-20261207-2112-plan.md
- Work: replace the Show spinner with SSID, AP, and Band multi-select pickers. Firm radios stay the AP. A MAC-plus-signal guess is its own AP row. The display filter stops at the map, so recording and saveBuilding keep every radio.
- First action per STANDARD BLOCK: exec-preflight and append-to-engineering-log

## 2026-12-08 - Live map keeps firm radios and an RNR pair updates the stored entry

- Review fix for sandbox/plans/wifi-map-filters-20261207-2112-plan.md: a colocated pair already saved as two radios becomes that one venue entry, and an open recording's map filter still sees mbssid, mld, rnr, and ap_name.
- First action per STANDARD BLOCK: exec-preflight and append-to-engineering-log

## 2026-12-09 - Venue save review, hide filter, and zoom

- Approved plan: sandbox/plans/venue-map-review-20261209-0016-plan.md
- Work: a venue file changes only on Save, a joined or replaced row stays marked superseded, hiding a radio is a display filter, and pinch-in stops at three blob diameters.
- First action per STANDARD BLOCK: exec-preflight and append-to-engineering-log

## 2026-12-09 - Hide filter pins and unsaved venue marks

- Review fix for sandbox/plans/venue-map-review-20261209-0016-plan.md: a hidden SSID or BSSID is left out of walk and venue pins, two stored rows farther apart than PIN_AGREE_M are not joined through a nearer keeper, and dismissing a venue dialog or switching level no longer drops unsaved marks or leaves Save aimed at the other file.
- First action per STANDARD BLOCK: exec-preflight and append-to-engineering-log

## 2026-12-09 - Plain walk files and session Continue

- Approved plan: sandbox/plans/walk-folder-files-20261209-0016-plan.md
- Work: walks and venue files stay in the granted folder; remove share, import, export, and private-walk migration; Continue reopens the file open in this session
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test

## 2026-12-09 - Continue notices a missing walk file

- Review fix for sandbox/plans/walk-folder-files-20261209-0016-plan.md: the design doc's compare paragraph no longer describes venue import or `filesDir/venue/`. A cached folder child is rechecked by name, and Continue says the file is missing when that file has no records instead of resuming on a leftover level.
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test

## 2026-12-09 - radio roles

- Approved plan: sandbox/plans/radio-roles-20261209-0016-plan.md
- Phone UWB answers while the app is in the foreground and probes during a walk. An Ebyte module is a tag with no walk and a base during a walk.

## 2026-12-09 - Module line keeps a still-true warning

- Review fix for sandbox/plans/radio-roles-20261209-0016-plan.md: a module-line failure that is still true, including an aged restore record, stays when no-anchor is reported and when a configure is refused. A new configure sentence replaces only the previous configure sentence.
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test

## 2026-12-09 - Walk file is WALK 2

- A new walk is WALK 2 only. The scan is written once when the range window ends, with a fixed range blank on each heard BSSID and a stray block after them. A segment block is reserved at the start and at each ARCore restart. Scan compass heading is the north-alignment offset, and a phone UWB range stores the hello hash.

## 2026-12-09 - Walk file WALK 2 continue

- Continuing sandbox/plans/walk-file-format-20261209-0016-plan.md after the stopped executor
- The scan stays open until RTT and phone UWB finish, a phone range that matches a heard BSSID goes in that section, and the format and design docs describe WALK 2

## 2026-12-09 - Segment sources and reloaded ranges

- Review fix for sandbox/plans/walk-file-format-20261209-0016-plan.md: the segment block records RTT, phone UWB, module UWB, a landmark, and the bridge from the previous segment. A reloaded range status of 1 still places. A phone range with no hello hash is not stored as the session address. Tracking loss does not write later fixes into segment 0.

## 2026-12-09 - Stop closes the scan window

- Review fix for sandbox/plans/walk-file-format-20261209-0016-plan.md: stop and close write the staged scan with the window compass and the Ebyte blanks and strays. A phone range stays held until its hello hash is known, then is stored under that hash.
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test

## 2026-12-09 - Post-Stop screen and live title

- Review fix for sandbox/plans/walk-folder-files-20261209-0016-plan.md: after Stop the screen checks the session file by name and does not list the folder. A title during a recording is written on the recorder lock with the recorder's next seq. A closed walk is still titled in that file only.
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test

## 2026-12-09 - Manual test drops the walk index

- The walk-page test was still requiring an index sentence the manual no longer has. It now checks that the list reads the folder and that the manual does not name walk-index.json.

## 2026-12-09 - Answer-only UWB advert

- Review fix for sandbox/plans/radio-roles-20261209-0016-plan.md: a probing phone becomes controller against an answer-only advert without the hello tie-break, and the controller advert is sent only while probing is still on.
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test

## 2026-12-09 - Absent range blank and hello-hash drop

- Review fix for sandbox/plans/walk-file-format-20261209-0016-plan.md: a missing range-blank distance standard deviation or responder altitude stays absent on reload, and the live UWB anchor set drops a peer by its hello hash.
- First action per STANDARD BLOCK: exec-preflight and append-to-engineering-log

## 2026-12-09 - walk position records execution start

- Approved plan: sandbox/plans/walk-position-records-20261209-1607-plan.md
- Work: one self-contained sample record and one fixed field block per segment; explicit unknown instead of zero; ranges on the sample; pose trail and stops stay out of the walk file
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test

## 2026-12-09 - walk position records review 1

- Plan: sandbox/plans/walk-position-records-20261209-1607-plan.md
- Store the RTCM payload on the differential GPS track line, write the location-block compass on scans and marks, leave a missing segment-bridge time unknown, and drop the stray and separate uwb/ble wording from the format and design docs.

## 2026-12-09 - walk position records review 2

- Review fix for sandbox/plans/walk-position-records-20261209-1607-plan.md: a failed RTT try records its error on the sample still open for that scan, a success does not, and a try that arrives after the sample is closed is not inserted. A BLE advertisement in rest does not turn on the per-BSSID range blank.
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test --unit-test

## 2026-12-09 - walk position records review 3

- Review fix for sandbox/plans/walk-position-records-20261209-1607-plan.md: NAN sightings move into the rest of the sample, Android network and fused fixes are not stored, and the format doc states the reserved corrected pose and the differential-correction split.
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test --unit-test

## 2026-12-09 - walk position records review fix

- Review fix for sandbox/plans/walk-position-records-20261209-1607-plan.md: a code-differential GPS fix stores its coordinate shift on the segment entry and the gps object, and the format doc describes the 1777-byte segment block and the presence-encoded location fields this build writes.
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test --unit-test

## 2026-12-09 - walk position records differential hold

- Review fix for sandbox/plans/walk-position-records-20261209-1607-plan.md: a code-differential GPS fix keeps its coordinate shift until a newer differential fix replaces it, the sample location omits the GNSS epoch, and the scan field order matches the format doc.
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test

## 2026-12-09 - walk position records segment GPS and scan order

- Review fix for sandbox/plans/walk-position-records-20261209-1607-plan.md: a new ARCore segment receives the held code-differential GPS fix, and the scan field order follows the format doc.
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test

## 2026-12-09 - walk position records segment GPS pose

- Review fix for sandbox/plans/walk-position-records-20261209-1607-plan.md: a new segment copies the held code-differential GPS fix, and the first tracking pose of that generation fills the ARCore pose on that entry.
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test --unit-test

## 2026-12-09 - Walk and track records

- Approved plan: sandbox/plans/walk-track-records-20261209-2312-plan.md
- Work: store the walk and track records from the two research specs, with sentinel unknowns and no per-value flag byte; readers of the old kinds follow the new records
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test

## 2026-12-10 - Finish walk and track tests

- Approved plan: sandbox/plans/walk-track-readers-20261210-0048-plan.md
- Work: keep the uncommitted walk and track layout and update the unit tests that still expect the old records so they match what that layout writes
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test

## 2026-12-10 - Heading read-back

- Approved plan: sandbox/plans/heading-readback-20261210-1002-plan.md
- Work: one heading sample round-trips with the magnetic heading in radians and declination beside it
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test

## 2026-12-10 - Clean stale walk tests

- Approved plan: sandbox/plans/clean-stale-walk-tests-20261210-1052-plan.md
- Work: drop the three tests that do not check a current behavior, and point the placer at a segment direction heading in radians
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test

## 2026-12-10 - Finish clean stale walk tests

- Continuing sandbox/plans/clean-stale-walk-tests-20261210-1052-plan.md after the first session left the segment-heading placer change uncommitted
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test

## 2026-12-10 - Write the record docs

- Approved plan: sandbox/plans/format-doc-records-20261210-1104-plan.md
- Work: install the walk and track record notes into the format doc and the design doc so those docs are the record description
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test

## 2026-12-10 - Position stores no delta

- Approved plan: sandbox/plans/position-omits-delta-20261210-1104-plan.md
- Work: a position record keeps the ARCore pose and its uncertainty, and does not store the change since the previous pose
- First action per standard-plan-compliance-block.md; build path is ./build_app --standard --test

## 2026-12-10 - remaining record rules execution start

- Approved plan: sandbox/plans/remaining-record-rules-20261210-1215-plan.md
- Work: drop position delta fields, replace a segment GPS entry only when the total error is smaller, stop writing the BLE filter on a level line, delete the three stale walk tests, and place from a segment heading
- First action per STANDARD BLOCK: exec-preflight and append-to-engineering-log

## 2026-12-10 - Start compass-and-gps-total-20261210-1253-plan (dispatcher job 20261210-185232-IMPLEMENT)

## 2026-12-10 - Start gps-fill-only-on-segment-20261210-1925-plan (dispatcher job 20261210-203507-IMPLEMENT)

## 2026-12-11 - Start gps-fill-leftovers-20261210-2126-plan (dispatcher job 20261211-092911-IMPLEMENT)

## 2026-12-11 - Start gps-fill-all-unit-tests-20261211-1156-plan (dispatcher job 20261211-120058-IMPLEMENT)

## 2026-12-11 - Start test-text-checks-20261210-1930-plan (dispatcher job 20261211-124942-IMPLEMENT)

## 2026-12-11 - Start disable-unit-tests-20261211-1307-plan (dispatcher job 20261211-132203-IMPLEMENT)

## 2026-12-11 - Start delete-unit-tests-20261211-1347-plan (dispatcher job 20261211-134837-IMPLEMENT)

## 2026-12-11 - Start qa-test-build-20261211-1535-plan (dispatcher job 20261211-155503-IMPLEMENT)

## 2026-12-11 - Start qa-harness-review-20261211-1718-plan (dispatcher job 20261211-175517-IMPLEMENT)

## 2026-12-11 - history rewrite started (backup tag backup-uwb-support)

- Branch uwb-support, reference backup-uwb-support (047f83ffc).

## 2026-12-11 - reset to 69c182ed4 done

- Reset to merge-base with master; log kept; infra kept: 72 path(s).

## 2026-12-11 - Drop unit tests

- The suite cannot run the app. An empty test task succeeds, and project-facts records that and the commit path.

## 2026-12-11 - Ebyte module

- The module is read off the Wi-Fi scan thread, fills five slots, and is a tag until a walk makes it a base. The recording screen shows the module line and whether the phone has built-in UWB.

## 2026-12-11 - history rewrite redo (backup tag backup-uwb-support kept)

- Branch uwb-support, reference backup-uwb-support (047f83ffc).

## 2026-12-11 - reset to 69c182ed4 done

- Reset to merge-base with master; log kept; infra kept: 72 path(s).

## 2026-12-11 - Drop unit tests

- The suite cannot run the app. An empty test task succeeds, and project-facts records that and the commit path.

## 2026-12-11 - Ebyte module

- The module is read off the Wi-Fi scan thread, fills five slots, and is a tag until a walk makes it a base. The recording screen shows the module line and whether the phone has built-in UWB.

## 2026-12-11 - Phone UWB session

- The phone answers while the app is in front and probes only during a walk. A failed re-pair waits, and an answer-only advert does not take the hello tie-break.

## 2026-12-11 - Granted folder

- Walks and venue files live in one folder granted on this phone. Continue opens that file, and a missing file is reported as missing. The records inside the file are unchanged.

## 2026-12-11 - history rewrite redo (backup tag backup-uwb-support kept)

- Branch uwb-support, reference backup-uwb-support (047f83ffc).

## 2026-12-11 - reset to 69c182ed4 done

- Reset to merge-base with master; log kept; infra kept: 72 path(s).

## 2026-12-11 - Drop unit tests

- The suite cannot run the app. An empty test task succeeds, and project-facts records that and the commit path.

## 2026-12-11 - Ebyte module

- The module is read off the Wi-Fi scan thread, fills five slots, and is a tag until a walk makes it a base. The recording screen shows the module line and whether the phone has built-in UWB.

## 2026-12-11 - Phone UWB session

- The phone answers while the app is in front and probes only during a walk. A failed re-pair waits, and an answer-only advert does not take the hello tie-break.

## 2026-12-11 - Granted folder

- Walks and venue files live in one folder granted on this phone. Continue opens that file, and a missing file is reported as missing. The records inside the file are unchanged.

## 2026-12-11 - Walk records

- A walk stores one sample, one GPS fix, and one pose, in the final rules. A missing accuracy stays unknown on the fix. A module or phone range is stored with the scan that heard it.

## 2026-12-11 - Map filter

- The map filters by SSID, AP, and band, and a hidden radio stays in the recording and the save. The needle uses the drawing's north. A compass spread of 0 does not grade a wide GPS pair solid.

## 2026-12-11 - Qa harness clock

- Debug and release stay on the live clock. The qa build reads a harness clock and an injection socket, and the platform-clock check fails a build that reads a clock outside those wrappers.

## 2026-12-11 - Version base

- The Play versionCode base is 9. The version name still comes from git describe.

## 2026-12-11 - Walk, folder, map, and qa docs

- The manual, the design note, and the file-format note describe the finished walk records, the one granted folder, the map, and the qa build.

## 2026-12-11 - Local PR

- Prepared the local PR at sandbox/PRs/PR-uwb-support.md. Original tip remains backup-uwb-support.

## 2026-12-11 - Host walk engine

- The host compile of `wm_clock.c` uses `_DEFAULT_SOURCE`, so `clock_gettime` and `usleep` are declared under `gcc -std=c11`.

## 2026-12-11 - Manual keeps master's settings

- The manual keeps the folder and the map filter, and it also keeps the camera-permission sentence, the approximate-position setting, the UWB ranging setting, and the longer privacy section from master. The Play versionCode base stays 9, which is ahead of master's 4.

## 2026-12-14 - Start triangulation-1-spec-docs-20261214-0100-plan

## 2026-12-14 - Start triangulation-2-format-venue-settings-20261214-0100-plan

## 2026-12-14 - Start triangulation-3-sensors-declination-arcore-20261214-0100-plan

## 2026-12-14 - Start triangulation-3b-gps-bearing-live-pose-20261214-0817-plan

## 2026-12-14 - Start triangulation-4-joint-solver-20261214-0100-plan

## 2026-12-14 - Start triangulation-5-gps-fusion-20261214-0100-plan

## 2026-12-14 - Start qa-test-harness-walk-converter-20261214-1647-plan

## 2026-12-14 - Start qa-test-harness-walk-converter-2b-20261214-1746-plan

## 2026-12-14 - history rewrite started (backup tag backup-trianguation-positon-antigravity)

- Branch trianguation-positon-antigravity, reference backup-trianguation-positon-antigravity (f790d3ab7).

## 2026-12-14 - reset to 99e88d54d done

- Reset to merge-base with master; log kept; infra kept: 1 path(s).

## 2026-12-14 - CRC-free walk format

- The walk frame has no checksum. A scan is a fixed stride with a calculated slot, segment start has six entries, and venue north and the signed ranging settings are stored with that layout. The CRC sources are gone with the checksum.

## 2026-12-14 - Heading, stillness, and a clean ARCore restart

- Magnetic heading becomes true north at ingress. A new segment restarts ARCore. Wi-Fi signal strength no longer feeds a pose. Stillness is the 50 Hz IMU gate, and a GPS bearing uses the live ARCore pose.

## 2026-12-14 - Joint RF triangulation

- RTT, phone UWB, and module UWB solve together. Two ranges keep both mirrors until motion picks one, and that pick is written back into the scan. The fourth status mark follows the solution, and the host test covers the solver.

## 2026-12-14 - GPS tie fusion

- After an RF solution, the venue GPS tie is fused by inverse variance. The tie uncertainty always includes the distance from the tie center times the north sigma. A Mahalanobis check past the outlier limit keeps the RF position. A scan with no RF solution stays unknown.

## 2026-12-14 - QA walk harness

- A walk file becomes a scenario the qa build can replay. The converter and the driver cover accel, gyro, scan commit, reserved RTT, level and venue, and a true-north orientation. The two harness items are done.

## 2026-12-14 - Play version base

- The Play versionCode base is 11.

## 2026-12-14 - Triangulation notes

- The design note and the file-format note describe the CRC-free records, the joint solver, GPS tie fusion, and the qa walk tools.

## 2026-12-14 - Local PR

- Prepared the local PR at sandbox/PRs/PR-trianguation-positon-antigravity.md. The original tip remains backup-trianguation-positon-antigravity.

## 2026-12-23 - Walk file fields

Persist BLE advertisement time, segment GPS time, 80+80 width, and Wi-Fi generation on reload via FileShape, Store segment GPS, and BSSID gen in the walk schema.

## 2026-12-23 - review walk scans

- Map index includes scan records; poses carry width/gen; GPS-only scans place from lat/lon; review filters, combine, held walk, venue compare, and combined seq grouping per plan.

## 2026-12-23 - Review walk scans fix round

- pose_xy: read GPS lat/lon from scan gps, not only location
- placeSample: place GPS-only scans from lat/lon and level origin; Review poseBlobsOnly skips duplicate scan blobs

## 2026-12-23 - Review scan draw

- radioEstimates and rttStation pass walk lines into drawPlace and placeSample for GPS-only scans
- Review draws scan blobs from records when the map mmap handle is missing; pose rows when it is open
- openingRefs picks the opening stretch from scans when the opened walk has no position trail

## 2026-12-23 - review placement

- Re-solve recomputes placement in memory; save keeps that draw without writing the walk.
- Segment GPS placement uses each level's stored origin.
- Native file solve inflates on-disk scan pose, clocks, GPS, and integer RTT status.

## 2026-12-23 - review placement fix

- Re-solve opens via readWalk and nativeSolvePlacements instead of nativeSolveFileFull with a null track.
- finishOpened only uses the legacy gps/position fallback when drawing stored placement.

## 2026-12-23 - Review re-solve scans

- Native placer groups placeable scan poses when the solved walk has no position trail; packed solve inflates GPS east/north and run-start UTC including mono 0.

## 2026-12-23 - Review re-solve scans fix round

- earlier_stretch counts placeable scans when the walk has no position trail, matching group_stretches.

## 2026-12-23 - Walk record lifecycle

- Start and Stop heavy work off the UI thread; Starting/Stopping button states.
- GNSS registration only after walk file opens; service onDestroy restarts while walk stays open.
- Permission prompt rechecks grants and names denied sources; UWB checkbox refreshes on Prepare.
- RTT retry merge keeps later success; levels.json and SAF venue replace write via temp then rename.
- Manual: UWB ranging control named on Prepare.

## 2026-12-23 - Walk record lifecycle review fix

- Fine location already granted counts as OK when the prompt only covered other permissions.
- Run line `gnss_measurements` is written after `ensureGnss` via `sealStartRun`.
- Recording service restart after destroy posts on the main thread and retries through AppClock.

## 2026-12-23 - Walk start venue GNSS and SAF replace

- SourceHub.stop releases GNSS when start registered callbacks but hub never ran.
- SafFolder and FileFolder writeText move the old file aside before promoting .tmp.

## 2026-12-23 - Walk start venue review fix
- SafFolder writeText verifies temp bytes before promoting; read/exists fall back to .save when the live doc is missing.

## 2026-12-23 - venue save recover after interrupted replace

- List and read venue documents under the live .json name when only a .save copy remains; restore the live name when safe
- A replace no longer deletes .save when the live document is missing (SafFolder, FileFolder, FileNamedDir)

## 2026-12-23 - NTRIP loop schedule and header timeout

- ntripLoop keeps one NtripSchedule across fetches; rebuild only when interval or minimum changes
- readNtripHeader catches SocketTimeoutException so partial headers parse and connected reflects hasBytes

## 2026-12-23 - Device recovery

- Tip reconciler runs at app start; stale PENDING tips expire like STARTED; About reconnects billing when not ready, cancel clears only STARTED, launchBillingFlow failures surface.
- UWB abandons half-open scopes via endSession; stop clears held sessions.
- Module range lines drop non-parsing integers; AR walker resets after EGL failure; QA poll returns queue items during the wait.

## 2026-12-23 - Device recovery review fix

- endSession closes abandoned UWB scopes while stopped via prepareSession; stop and startRanging close held scopes the same way.

## 2026-12-23 - UWB EGL close

- closeOpenSession waits for RangingResultInitialized before cancel so prepareSession close runs; removed sid==0 bail
- stop and startRanging after stop launch abandoned close on closeScope (no runBlocking on main thread)
- becomeController and becomeControlee close scopes opened before CancellationException
- ArWalker releases OffscreenEgl when EGL setup fails; partial start steps call release

## 2026-12-23 - UWB EGL close review-1 fix

- stop leaves controller/controlee session refs when closeScope runs endSession for abandoned scope
- abandon and cancel-open closes run on closeScope via launchAbandonedClose and launchCloseOpenSession
- closeOpenSession cancels prepareSession collect after Initialized or Failure
