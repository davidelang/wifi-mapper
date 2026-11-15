# Wi-Fi Mapper

Wi-Fi Mapper records a walk through a building. The phone writes one file. You can export that file, and you can import a file from another phone. The app does not draw a coverage map and it does not say whether a change is better.

# Help

Start a run when you are on the level you want to record. Walk. Stop ends the run. The screen turning off also ends the run.

A level is one floor, or one flat slice of the building. Pick an existing level or start a new one. You can switch to another level and switch back during the same walk. Each switch is marked. A later walk can use the same level, and that walk is a new file. The app does not add the new walk onto the old file.

If the air pressure changes faster than weather, the app asks you to pick the level. It does not pick for you, and it does not say how far you moved. Until you answer, new reports stay on the current level and are marked as waiting. Choose the level you are on, including the one already selected.

A mark is optional. You can type a label. The screen lists the marks for this walk. Marks are not used to line the walk up.

Export copies the closed file to a place you choose. Import reads a file you choose, including one from another phone, and leaves that file's identity as it was.

A foreground phone allows about four Wi-Fi scans in two minutes. Location services must be on, or the BSSID list is empty. On Android 10 and higher you can lift the cap. Turn on Developer options by tapping Build number seven times. Build number is under About phone, or under Software information on phones that put it there. Then turn off Developer options, Networking, Wi-Fi scan throttling. Wording and menu depth differ by phone, and some builds omit the toggle. The app cannot see whether throttling is off. Android 8 and 9 keep the cap and have no such toggle.

Send debug report emails the developer with the app version, the Android version, and the phone model. The message does not contain location, access points, or the walk file.

# About

Wi-Fi Mapper records the walk on this phone. About shows the version. The recording is a text file of one report per Wi-Fi scan. Each report has the scan and one snapshot of the location sources the phone had at that moment.

Tip offers a small, medium, or large tip through Google Play. A build that is not from the Play Store says tips are on the Play Store version.

# Levels and runs

Use a level for each 2d slice you walk. A building usually has only a few. Going up or down is a level change. Coming back uses the same level again.

One run is one walk. Stop closes it. The next start is a new run. Channel, power, and position may have changed since the last walk, so the app keeps the walks apart.

# What is recorded

Each scan report lists the access points heard in that scan, with signal and frequency. A range is stored when the access point can answer a round-trip measurement, including a weak result. The phone also stores a GPS fix, network and fused fixes, satellite measurements, steps, pressure, and camera tracking when those sources have something to say. A source with nothing to say is left out. A zero that was really measured is kept.

The file is append-only. A line stands on its own.
