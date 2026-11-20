# Wi-Fi Mapper

Wi-Fi Mapper records a walk through a building. The phone writes one file. You can export that file, and you can import a file from another phone. Menu opens a drawer. Prepare, Walk, and Review sit above Settings. Help and About stay at the bottom of the drawer and open their own screens. The walk page is a full-screen map. Review is an opened walk and uses the same map. There is no Start or Stop on Review. Two walks of one level can be compared. The difference is a change in dB, and the app does not reduce that to a score.

Each scan keeps every radio it heard. The map paints one disk per scan from that stored signal. Mapping criteria chooses one SSID, one BSSID, one band, or all access points. All is the default, and it uses the strongest signal on the scan. An empty choice stays on all. The disk radius is half the walk spacing. The placeholder spacing is 8 m, so the radius is 4 m. Walk and Review share that spacing. It is a preference, not a field in the walk file. A wider spacing paints a larger disk. A light line is drawn on top of the disks. Red is -80 dBm, then orange, yellow, and green, to cyan at -30 dBm. Space with no disk stays empty. Access-point crosses still draw.

# Help

Prepare sets the level, loads a venue file, and holds the collection switches. Startup checks run from Prepare. The walk page does not scroll those controls.

Start a run from the walk page when you are on the level you want to record. Start and Stop are one button. Walk. Stop ends the run, including Stop on the notification. Turning the screen off, locking the phone, or leaving the app does not. While the walk page is showing, it stays on until you blank it or press the power button. Blanking the screen does not end the run. The map fills the screen. Pinch zooms and drag pans. A drag turns follow off. Follow and fit sit on the map. One status line shows whether a walk is recording and the warnings that already existed. While a walk is recording, that page counts down the pause until the next scan, then says the scan is running until the result arrives. It does not count down the scan's own length.

A level is one floor, or one flat slice of the building. Pick an existing level or start a new one. You can switch to another level and switch back during the same walk. Each switch is marked. A later walk can use the same level, and that walk is a new file. The app does not add the new walk onto the old file.

If the air pressure changes faster than weather, the app asks you to pick the level. It does not pick for you, and it does not say how far you moved. Until you answer, new reports stay on the current level and are marked as waiting. Choose the level you are on, including the one already selected.

A mark is optional. You can type a label. Mark opens the list of marks for this walk. The same mark label in two walks lines those walks up, and a mark can name a BSSID. You are never asked to type a MAC.

Review holds the walk list, share, delete, import, and choose-folder. The list shows walks recorded on this phone, walks you open or receive, and walks in a folder you grant. A zip lists each walk inside it. Share sends one walk as that file, or several walks as a zip. Delete removes this app's copy. A file that only lives outside the app stays where it is and leaves the list. Import reads a file you choose, including one from another phone, and leaves that file's identity as it was. Review also keeps align, filters, the floor plan, compare, venue import and export, the building SSID, re-solve, and save placement.

A foreground phone allows about four Wi-Fi scans in two minutes. Location services must be on, or the BSSID list is empty. On Android 11 and higher, the throttle check applies and you can lift the cap. Turn on Developer options by tapping Build number seven times. Build number is under About phone, or under Software information on phones that put it there. Then turn off Developer options, Networking, Wi-Fi scan throttling. Wording and menu depth differ by phone, and some builds omit the toggle. The app can see whether throttling is on. While it is on, a refused scan waits 30 seconds before the next try. While it is off, a refusal or a scan that times out waits the pause you set. The scan timeout, the ranging timeout, and the pause are in Settings, with the hidden list, contention values, band thresholds, and the caster and solver fields. Defaults are 15 seconds, 5 seconds, and 5 seconds. The dwell setting defaults to 250 ms and the ranging retry defaults to 200 ms. The UWB timeout is its own setting. A stock scan is the phone's scan and takes a few seconds. It is not a dwell-controlled sweep of about 250 ms per channel, and this app does not apply that dwell on the stock path. Leave Wi-Fi non-persistent MAC randomization off when the phone lists it. Leave Switch to mobile data off during an at-AP visit. The app does not change those settings. Android 8 and 9 keep the cap and have no such toggle.

Send debug report emails the developer with the app version, the Android version, and the phone model. The message does not contain location, access points, or the walk file.

# About

Wi-Fi Mapper records the walk on this phone. About shows the version. The recording is a binary walk file. Position is recorded while the walk is open, not only when a scan completes. A scan report has the scan and one snapshot of the location sources the phone had at that moment.

Tip offers a small, medium, or large tip through Google Play. A build that is not from the Play Store says tips are on the Play Store version.

# Privacy

Backup is your own copy of your walk files and your venue files. The caster password and other credentials are not backed up. The app uses the internet to reach the correction service you configured. A position is sent only with the setting on, rounded to about 10 km, and only when the service asks for it or returns nothing without it. The app looks up the phone's own address with reverse and forward DNS. UWB left on advertises ranging parameters. Record Bluetooth devices we hear records only addresses on this venue file's list. Tips go through Google Play. The contact is david+wifi-mapper@lang.hm. The billing permission is for tips.

# Levels and runs

Use a level for each 2d slice you walk. A building usually has only a few. Going up or down is a level change. Coming back uses the same level again.

One run is one walk. Stop closes it. The next start is a new run. Channel, power, and position may have changed since the last walk, so the app keeps the walks apart.

# Walk

Hold the phone upright, with the screen toward you. Walk at a steady pace. Leave the back camera able to see the space.

The path is the camera while it is tracking, otherwise steps, otherwise a fresh accurate GPS fix. Position is recorded while the walk is open, not only when a scan completes.

Before Start, a notice says when neither camera tracking nor steps will produce a path. Start still starts.

The checks live on Prepare. The check screen appears only when a check fails. The checks are fine location, nearby Wi-Fi devices on Android 13 and newer, activity recognition on Android 10 and newer, the camera when the camera is wanted, Bluetooth scan permission on Android 12 and newer and Bluetooth being off, both only when Record Bluetooth devices we hear is on and this venue file has a Bluetooth address, location services, Wi-Fi, battery optimization, Wi-Fi scan throttling on Android 11 and newer, which is also where you lift the cap, and ARCore missing or too old. On Android 8 through 10 it also asks for Developer options, Force full GNSS measurements. When a correction host is set it asks for Developer options, Networking, Mobile data always active. Each row opens its fix. Continue does not start the walk. Start still needs fine location and a level.

The screen turns red when none of those position sources is good. It tells you to go back to a good position and continue. The app does not fill the gap. Going back to a place already on the path, or tagging a known access point, is how the walk recovers.

I am at an AP searches, then asks you to confirm the access point it found. Reject shows the others. Leaving the search stores no mark. A name read from the beacon does not join the network. Listening can ask Android to join an open network and does not ask for a password. Stand so your body does not block the access point. A phone hotspot, an access point with no round-trip range, a range that is off by calibration, a short range from another floor, a ceiling antenna, a difference in transmit power, and two access points close together can make the offered one the wrong one.

The venue pick is one file for the level, or none, shown by name, date, and source. None uses no saved positions. Several files require a choice before Start. Import of a venue file keeps the file already on the phone, and export writes the selected venue file. The venue file is not inside the walk.

Record Bluetooth devices we hear records devices and does not turn Bluetooth off. On with no list, it does not scan, and the screen says there is no Bluetooth list in this venue file. On with a list, it records that list.

# What is recorded

Each scan report lists the access points heard in that scan, with signal and frequency. A range is stored when the access point can answer a round-trip measurement, including a weak result, and that range does not hold up the next scan. The path is the camera while it is tracking, otherwise steps, otherwise a fresh accurate GPS fix. Position is recorded while the walk is open, not only when a scan completes. The phone also stores satellite measurements by constellation, steps, pressure, and camera tracking when those sources have something new to say. A source that has not updated is marked as not updating, and the old position is left out. GPS, steps, and camera tracking can each be switched off. The file also stores whether the phone is associated to Wi-Fi, the addresses on that network, and a line when a scan times out or is refused. When this phone has UWB and a peer is in range, the file stores that peer's distance and angle. Network and fused positions are not stored. A zero that was really measured is kept.

The file is append-only. A line stands on its own.
