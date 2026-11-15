# Wi-Fi Mapper

Wi-Fi Mapper records a walk through a building. The phone writes one file. You can export that file, and you can import a file from another phone. The recording screen and an opened walk draw one level as a path and coverage blobs for the selected SSID or BSSID. Two walks of one level can be compared. The difference is a change in dB, and the app does not reduce that to a score.

# Help

Start a run when you are on the level you want to record. Walk. Stop ends the run, including Stop on the notification. Turning the screen off, locking the phone, or leaving the app does not. While this screen is showing, it stays on until you blank it or press the power button. Blanking the screen does not end the run.

A level is one floor, or one flat slice of the building. Pick an existing level or start a new one. You can switch to another level and switch back during the same walk. Each switch is marked. A later walk can use the same level, and that walk is a new file. The app does not add the new walk onto the old file.

If the air pressure changes faster than weather, the app asks you to pick the level. It does not pick for you, and it does not say how far you moved. Until you answer, new reports stay on the current level and are marked as waiting. Choose the level you are on, including the one already selected.

A mark is optional. You can type a label. The screen lists the marks for this walk. The same mark label in two walks lines those walks up, and a mark can name a BSSID. I am at an AP records that you are standing at the strongest access point in the latest scan. The mark keeps that access point, and the map shows a pin there when the walk has a place for it. If the phone is not already on that access point, and a network there is open, Android asks you before joining. The app does not ask for a password. The screen says when this Android version cannot show an LLDP name for that access point.

The walk list shows walks recorded on this phone, walks you open or receive, and walks in a folder you grant. A zip lists each walk inside it. Share sends one walk as that file, or several walks as a zip. Delete removes this app's copy. A file that only lives outside the app stays where it is and leaves the list. Import reads a file you choose, including one from another phone, and leaves that file's identity as it was.

A foreground phone allows about four Wi-Fi scans in two minutes. Location services must be on, or the BSSID list is empty. On Android 10 and higher you can lift the cap. Turn on Developer options by tapping Build number seven times. Build number is under About phone, or under Software information on phones that put it there. Then turn off Developer options, Networking, Wi-Fi scan throttling. Wording and menu depth differ by phone, and some builds omit the toggle. The app can see whether throttling is on. While it is on, a refused scan waits 30 seconds before the next try. While it is off, a refusal or a scan that times out waits the pause you set. The scan timeout, the ranging timeout, and the pause are on the recording screen. Defaults are 15 seconds, 5 seconds, and 5 seconds. Android 8 and 9 keep the cap and have no such toggle.

Send debug report emails the developer with the app version, the Android version, and the phone model. The message does not contain location, access points, or the walk file.

# About

Wi-Fi Mapper records the walk on this phone. About shows the version. The recording is a text file of one report per Wi-Fi scan. Each report has the scan and one snapshot of the location sources the phone had at that moment.

Tip offers a small, medium, or large tip through Google Play. A build that is not from the Play Store says tips are on the Play Store version.

# Levels and runs

Use a level for each 2d slice you walk. A building usually has only a few. Going up or down is a level change. Coming back uses the same level again.

One run is one walk. Stop closes it. The next start is a new run. Channel, power, and position may have changed since the last walk, so the app keeps the walks apart.

# What is recorded

Each scan report lists the access points heard in that scan, with signal and frequency. A range is stored when the access point can answer a round-trip measurement, including a weak result, and that range does not hold up the next scan. The phone stores a GPS fix when a new satellite position has arrived since the last scan, satellite measurements by constellation, steps, pressure, and camera tracking when those sources have something new to say. A source that has not updated is marked as not updating, and the old position is left out. GPS, steps, and camera tracking can each be switched off. The file also stores whether the phone is associated to Wi-Fi, the addresses on that network, and a line when a scan times out or is refused. When this phone has UWB and a peer is in range, the file stores that peer's distance and angle. Network and fused positions are not stored. A zero that was really measured is kept.

The file is append-only. A line stands on its own.
