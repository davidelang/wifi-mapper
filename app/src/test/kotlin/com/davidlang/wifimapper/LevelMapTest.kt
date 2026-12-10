package com.davidlang.wifimapper

import java.io.File
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.cos
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LevelMapTest {
    @Test
    fun bandCut() {
        assertEquals("2.4", bandOfMhz(2412))
        assertEquals("2.4", bandOfMhz(2999))
        assertEquals("5", bandOfMhz(3000))
        assertEquals("5", bandOfMhz(5924))
        assertEquals("6", bandOfMhz(5925))
        assertEquals("6", bandOfMhz(6195))
        assertEquals(1, channelOfMhz(2412))
        assertEquals(14, channelOfMhz(2484))
        assertEquals(36, channelOfMhz(5180))
        assertEquals(1, channelOfMhz(5955))
        assertEquals(2, channelOfMhz(5935))
        assertNull(channelOfMhz(2413))
        assertNull(channelOfMhz(5960))
        assertNull(channelOfMhz(5000))
        assertNull(channelOfMhz(5965))
    }

    @Test
    fun colorForRssi() {
        val defaults = RssiThresholds()
        assertEquals("green", rssiColor(-40, defaults))
        assertEquals("green", rssiColor(-65, defaults))
        assertEquals("yellow", rssiColor(-66, defaults))
        assertEquals("yellow", rssiColor(-75, defaults))
        assertEquals("orange", rssiColor(-76, defaults))
        assertEquals("orange", rssiColor(-82, defaults))
        assertEquals("red", rssiColor(-83, defaults))
        val moved = RssiThresholds(green = -50, yellow = -60, orange = -70)
        assertEquals("yellow", rssiColor(-55, moved))
        assertEquals("red", rssiColor(-71, moved))
    }

    @Test
    fun loudestBssidOfSsid() {
        val scan = line(
            1,
            ar = tracking(1, 1.0, 9.0, -3.0),
            bssids = listOf(
                obs("aa:aa:aa:aa:aa:01", -70, 2412, ssid = "lobby"),
                obs("aa:aa:aa:aa:aa:02", -40, 5180, ssid = "lobby", width = "80", standard = "11ac"),
                obs("bb:bb:bb:bb:bb:03", -20, 5180, ssid = "other"),
            ),
        )
        val drawing = drawLevel(listOf(scan), "L", MapQuery(ShowMode.SSID, ssid = "lobby"))
        assertEquals(1, drawing.samples.size)
        assertEquals(-40, drawing.samples[0].blobRssi)
        assertEquals("aa:aa:aa:aa:aa:02", drawing.samples[0].blobBssid)
        assertEquals(1.0, drawing.samples[0].x, 0.0)
        assertEquals(3.0, drawing.samples[0].y, 0.0)
    }

    @Test
    fun hiddenNameDropped() {
        val scan = line(
            1,
            ar = tracking(1, 0.0, 0.0, 0.0),
            bssids = listOf(
                obs("aa:aa:aa:aa:aa:01", -50, 2412, ssid = "lobby"),
                obs("aa:aa:aa:aa:aa:02", -30, 5180, ssid = "lobby"),
            ),
        )
        val hiddenSsid = drawLevel(listOf(scan), "L", MapQuery(ShowMode.SSID, ssid = "lobby", hiddenSsids = setOf("lobby")))
        assertEquals(1, hiddenSsid.samples.size)
        assertNull(hiddenSsid.samples[0].blobRssi)
        assertTrue(hiddenSsid.samples[0].heard.isEmpty())
        val hiddenBssid = drawLevel(
            listOf(scan),
            "L",
            MapQuery(ShowMode.STRONGEST, hiddenBssids = setOf("AA:AA:AA:AA:AA:02")),
        )
        assertEquals(-50, hiddenBssid.samples[0].blobRssi)
        assertEquals("aa:aa:aa:aa:aa:01", hiddenBssid.samples[0].blobBssid)
        assertTrue(hiddenBssid.samples[0].heard.none { it.bssid.equals("aa:aa:aa:aa:aa:02", ignoreCase = true) })
    }

    @Test
    fun hiddenRadioDropsWalkAndVenuePins() {
        val lobby = "aa:aa:aa:aa:aa:01"
        val guest = "bb:bb:bb:bb:bb:02"
        val lines = listOf(
            line(1, steps = step(1, 1.0, 2.0), bssids = listOf(obs(lobby, -40, 2412, ssid = "lobby"))),
            pinLine(2, 1.0, 2.0, lobby),
            line(3, steps = step(3, 4.0, 5.0), bssids = listOf(obs(guest, -40, 2412, ssid = "guest"))),
            pinLine(4, 4.0, 5.0, guest),
        )
        val open = MapQuery(ShowMode.STRONGEST)
        assertEquals(listOf(lobby, guest), drawLevel(lines, "L", open).pins.map { it.bssid })
        val bySsid = drawLevel(lines, "L", open.copy(hiddenSsids = setOf("lobby")))
        assertEquals(listOf(guest), bySsid.pins.map { it.bssid })
        val byBssid = drawLevel(lines, "L", open.copy(hiddenBssids = setOf("BB:BB:BB:BB:BB:02")))
        assertEquals(listOf(lobby), byBssid.pins.map { it.bssid })
        val lobbyPin = VenueEntry(
            id = "lobby",
            mapId = "L",
            x = 1.0,
            y = 2.0,
            sigmaH = 1.0,
            kind = "measured",
            bssid = lobby,
            ssids = listOf("lobby"),
        )
        val guestPin = VenueEntry(
            id = "guest",
            mapId = "L",
            x = 4.0,
            y = 5.0,
            sigmaH = 1.0,
            kind = "estimated",
            bssid = guest,
            ssids = listOf("guest"),
        )
        val venue = VenueMap(emptyList(), emptyList(), emptyList(), entries = listOf(lobbyPin, guestPin))
        val shown = placeVenue(LevelDrawing.EMPTY, venue, Similarity.IDENTITY, "L")
        assertEquals(listOf(lobby), shown.pins.map { it.bssid })
        assertEquals(listOf(guest), shown.estimates.map { it.bssid })
        val hideLobby = placeVenue(LevelDrawing.EMPTY, venue, Similarity.IDENTITY, "L", hiddenSsids = setOf("lobby"))
        assertTrue(hideLobby.pins.isEmpty())
        assertEquals(listOf(guest), hideLobby.estimates.map { it.bssid })
        val hideGuest = placeVenue(LevelDrawing.EMPTY, venue, Similarity.IDENTITY, "L", hiddenSsids = setOf("guest"))
        assertEquals(listOf(lobby), hideGuest.pins.map { it.bssid })
        assertTrue(hideGuest.estimates.isEmpty())
        val hideMac = placeVenue(
            LevelDrawing.EMPTY,
            venue,
            Similarity.IDENTITY,
            "L",
            hiddenBssids = setOf("AA:AA:AA:AA:AA:01"),
        )
        assertTrue(hideMac.pins.isEmpty())
        assertEquals(listOf(guest), hideMac.estimates.map { it.bssid })
    }

    @Test
    fun arcorePointUsesTxTz() {
        val scan = line(1, ar = tracking(4, 2.5, 8.0, 1.5), steps = StepSample(1L, 0.0, 0.7, 4.0, 6.0))
        val drawing = drawLevel(listOf(scan), "L", MapQuery(ShowMode.NONE))
        assertEquals(1, drawing.samples.size)
        assertEquals(2.5, drawing.samples[0].x, 0.0)
        assertEquals(-1.5, drawing.samples[0].y, 0.0)
        assertEquals(PlaceFrame.CAMERA, drawing.samples[0].frame)
        assertEquals("ar:4", drawing.samples[0].frameKey)
        assertNull(drawing.samples[0].blobRssi)
    }

    @Test
    fun stepsOnlyWhenArcoreIsNotTracking() {
        val tracked = line(
            1,
            ar = tracking(1, 1.0, 9.0, -2.0),
            steps = StepSample(1L, 0.0, 0.7, 8.0, 8.0),
        )
        val paused = line(
            2,
            ar = ArFix("PAUSED", 2, ArPose(5.0, 9.0, 6.0, 0.0, 0.0, 0.0, 1.0)),
            steps = StepSample(2L, 0.0, 0.7, 4.0, 5.0),
        )
        val resumed = line(3, ar = tracking(2, 7.0, 1.0, 8.0))
        val drawing = drawLevel(listOf(tracked, paused, resumed), "L", MapQuery(ShowMode.NONE))
        assertEquals(3, drawing.samples.size)
        assertEquals(1.0, drawing.samples[0].x, 0.0)
        assertEquals(2.0, drawing.samples[0].y, 0.0)
        assertEquals(PlaceFrame.CAMERA, drawing.samples[0].frame)
        assertEquals(4.0, drawing.samples[1].x, 0.0)
        assertEquals(5.0, drawing.samples[1].y, 0.0)
        assertEquals(PlaceFrame.STEPS, drawing.samples[1].frame)
        assertEquals(PlaceFrame.CAMERA, drawing.samples[2].frame)
        assertEquals(emptyList<List<Int>>(), drawing.paths)
    }

    @Test
    fun noFreshPositionAddsNothing() {
        val placed = line(1, steps = StepSample(1L, null, 0.7, 1.0, 2.0))
        val gpsOnly = line(2).copy(location = LocationSnapshot(gps = Fix(1.0, 2.0)))
        val stopped = line(3, ar = ArFix("STOPPED", 3, ArPose(9.0, 9.0, 9.0, 0.0, 0.0, 0.0, 1.0)))
        val absent = line(4)
        val later = line(5, steps = StepSample(2L, null, 0.7, 3.0, 4.0))
        val drawing = drawLevel(listOf(placed, gpsOnly, stopped, absent, later), "L", MapQuery(ShowMode.NONE))
        assertEquals(listOf(1, 5), drawing.samples.map { it.seq })
        assertEquals(emptyList<List<Int>>(), drawing.paths)
    }

    @Test
    fun strongestAndMissingWidthAreNotGuessed() {
        val scan = line(
            1,
            steps = StepSample(1L, null, 0.7, 0.0, 0.0),
            bssids = listOf(
                obs("aa:aa:aa:aa:aa:01", -20, 2412, ssid = "lobby", width = null, standard = null),
                obs("aa:aa:aa:aa:aa:02", -55, 5180, ssid = "lobby", width = "80", standard = "11ax"),
            ),
        )
        val band = drawLevel(listOf(scan), "L", MapQuery(ShowMode.STRONGEST, bands = setOf("5")))
        assertEquals(-55, band.samples[0].blobRssi)
        val width = drawLevel(listOf(scan), "L", MapQuery(ShowMode.STRONGEST, widths = setOf("80")))
        assertEquals("aa:aa:aa:aa:aa:02", width.samples[0].blobBssid)
        val missingWidth = drawLevel(listOf(scan), "L", MapQuery(ShowMode.STRONGEST, widths = setOf("20")))
        assertNull(missingWidth.samples[0].blobRssi)
        val generation = drawLevel(listOf(scan), "L", MapQuery(ShowMode.SSID, ssid = "lobby", generations = setOf("11ax")))
        assertEquals(-55, generation.samples[0].blobRssi)
        val open = drawLevel(listOf(scan), "L", MapQuery(ShowMode.SSID, ssid = "lobby"))
        assertEquals(-20, open.samples[0].blobRssi)
    }

    @Test
    fun storedMapPointIsTheDrawnPoint() {
        val scan = line(
            1,
            ar = tracking(1, 1.25, 8.0, 2.5),
            steps = StepSample(1L, 0.0, 0.7, 4.5, 6.5),
        ).copy(mapX = 11.25, mapY = -5.5)
        val drawing = drawLevel(listOf(scan), "L", MapQuery(ShowMode.NONE))
        assertEquals(11.25, drawing.samples[0].x, 0.0)
        assertEquals(-5.5, drawing.samples[0].y, 0.0)
        assertEquals(1.25, scan.location!!.arcore!!.pose.tx, 0.0)
        assertEquals(2.5, scan.location!!.arcore!!.pose.tz, 0.0)
        assertEquals(4.5, scan.location!!.steps!!.x, 0.0)
        assertEquals(6.5, scan.location!!.steps!!.y, 0.0)
        val half = drawLevel(listOf(scan.copy(mapY = null)), "L", MapQuery(ShowMode.NONE))
        assertEquals(1.25, half.samples[0].x, 0.0)
        assertEquals(-2.5, half.samples[0].y, 0.0)
        val ignored = drawLevel(listOf(scan), "L", MapQuery(ShowMode.NONE), useStoredMap = false)
        assertEquals(1.25, ignored.samples[0].x, 0.0)
        val onlyMap = line(2).copy(mapX = 3.0, mapY = 4.0)
        val placed = drawLevel(listOf(onlyMap), "L", MapQuery(ShowMode.NONE))
        assertEquals(3.0, placed.samples[0].x, 0.0)
        assertEquals(4.0, placed.samples[0].y, 0.0)
        assertEquals(PlaceFrame.MAP, placed.samples[0].frame)
        assertNull(placeSample(onlyMap))
    }

    @Test
    fun differenceColorsTheNearestSampleAndSkipsFarSpots() {
        val base = line(
            1,
            ar = tracking(1, 0.0, 0.0, 0.0),
            bssids = listOf(
                obs("aa:aa:aa:aa:aa:01", -40, 2412, ssid = "lobby"),
                obs("bb:bb:bb:bb:bb:02", -20, 5180, ssid = "other"),
            ),
        )
        val near = line(2, ar = tracking(1, 1.0, 0.0, 0.0), bssids = listOf(obs("aa:aa:aa:aa:aa:01", -55, 2412, ssid = "lobby")))
        val same = line(3, ar = tracking(1, 0.0, 0.0, 5.0), bssids = listOf(obs("aa:aa:aa:aa:aa:01", -40, 2412, ssid = "lobby")))
        val far = line(4, ar = tracking(1, 0.0, 0.0, 5.1), bssids = listOf(obs("aa:aa:aa:aa:aa:01", -10, 2412, ssid = "lobby")))
        val query = MapQuery(ShowMode.SSID, ssid = "lobby")
        val diff = differenceDrawing(drawLevel(listOf(base), "L", query), drawLevel(listOf(near, same, far), "L", query))
        val bySeq = diff.samples.associateBy { it.seq }
        assertEquals(DIFF_WORSE, bySeq.getValue(1).colorName)
        assertEquals(-15, bySeq.getValue(1).deltaDb)
        assertEquals(DIFF_WORSE, bySeq.getValue(2).colorName)
        assertEquals(-15, bySeq.getValue(2).deltaDb)
        assertEquals(DIFF_SAME, bySeq.getValue(3).colorName)
        assertEquals(0, bySeq.getValue(3).deltaDb)
        assertEquals(DIFF_NONE, bySeq.getValue(4).colorName)
        assertNull(bySeq.getValue(4).deltaDb)
        assertTrue(diff.paths.isEmpty())
        val silent = differenceDrawing(
            drawLevel(listOf(base), "L", MapQuery(ShowMode.NONE)),
            drawLevel(listOf(near), "L", MapQuery(ShowMode.NONE)),
        )
        assertTrue(silent.samples.all { it.colorName == DIFF_NONE && it.deltaDb == null })
        assertFalse(differenceLegend(FAR_SAMPLE_M).lowercase().contains("score"))
    }

    @Test
    fun apPinUsesTheMarkPlaceAndDoesNotSplitThePath() {
        val scanA = line(1, ar = tracking(1, 0.0, 0.0, 0.0), bssids = listOf(obs("aa:aa:aa:aa:aa:01", -40, 2412)))
        val mark = line(2, ar = tracking(1, 1.0, 0.0, -2.0)).copy(
            type = "mark",
            bssids = null,
            markBssid = "aa:aa:aa:aa:aa:01",
            lldpChassis = "chassis-1",
        )
        val scanB = line(3, ar = tracking(1, 3.0, 0.0, -4.0), bssids = listOf(obs("aa:aa:aa:aa:aa:01", -50, 2412)))
        val later = line(4).copy(
            type = "lldp",
            location = null,
            markSeq = 2,
            lldpPort = "Gi1/0/1",
            lldpSystem = "switch-a",
        )
        val unplaced = line(5).copy(type = "mark", location = null, markBssid = "bb:bb:bb:bb:bb:02")
        val redacted = line(6).copy(type = "mark", location = null, markBssid = REDACTED_BSSID)
        val drawing = drawLevel(
            listOf(scanA, mark, scanB, later, unplaced, redacted),
            "L",
            MapQuery(ShowMode.NONE),
        )
        assertEquals(listOf(1, 2, 3), drawing.samples.map { it.seq })
        assertEquals(emptyList<List<Int>>(), drawing.paths)
        assertEquals(1, drawing.pins.size)
        assertEquals(1.0, drawing.pins[0].x, 0.0)
        assertEquals(2.0, drawing.pins[0].y, 0.0)
        assertEquals("aa:aa:aa:aa:aa:01", drawing.pins[0].bssid)
        val text = drawing.pins[0].lldp
        assertNotNull(text)
        assertTrue(text!!.contains("chassis-1"))
        assertTrue(text.contains("Gi1/0/1"))
        assertTrue(text.contains("switch-a"))
        val nowhere = drawLevel(listOf(unplaced), "L", MapQuery(ShowMode.NONE))
        assertTrue(nowhere.samples.isEmpty())
        assertTrue(nowhere.pins.isEmpty())
        assertTrue(nowhere.paths.isEmpty())
    }

    @Test
    fun twentyMegahertzOverlapOn24() {
        val ch1 = obs("aa:aa:aa:aa:aa:01", -40, 2412, ssid = "a")
        val ch5 = obs("bb:bb:bb:bb:bb:05", -40, 2432, ssid = "b")
        val ch6 = obs("cc:cc:cc:cc:cc:06", -40, 2437, ssid = "c")
        assertTrue(spectraOverlap(ch1, ch5))
        assertFalse(spectraOverlap(ch1, ch6))
        val missing = ch1.copy(channelWidth = null)
        assertNull(missing.channelWidth)
        assertEquals(2412.0 - 10.0, spectrumSpans(missing).single().lowMhz, 0.0)
        assertEquals(2412.0 + 10.0, spectrumSpans(missing).single().highMhz, 0.0)
        assertNull(missing.channelWidth)
    }

    @Test
    fun widerSpanAndEightyPlusEighty() {
        val wide = obs("aa:aa:aa:aa:aa:01", -40, 2412, ssid = "a", width = "40", center0 = 2432)
        val ch6 = obs("bb:bb:bb:bb:bb:06", -40, 2437, ssid = "b")
        val ch13 = obs("cc:cc:cc:cc:cc:0d", -40, 2472, ssid = "c")
        assertTrue(spectraOverlap(wide, ch6))
        assertFalse(spectraOverlap(wide, ch13))
        val split = obs("dd:dd:dd:dd:dd:0e", -40, 5180, ssid = "d", width = "80+80", center0 = 5210)
        val inside = obs("ee:ee:ee:ee:ee:0f", -40, 5180, ssid = "e")
        val far = obs("ff:ff:ff:ff:ff:10", -40, 5610, ssid = "f")
        assertEquals(1, spectrumSpans(split).size)
        assertTrue(spectraOverlap(split, inside))
        assertFalse(spectraOverlap(split, far))
        assertEquals("80+80", split.channelWidth)
        val both = obs("dd:dd:dd:dd:dd:1e", -40, 5180, ssid = "d", width = "80+80", center0 = 5210, center1 = 5530)
        val onSecond = obs("ee:ee:ee:ee:ee:1f", -40, 5530, ssid = "e")
        val gap = obs("ff:ff:ff:ff:ff:20", -40, 5320, ssid = "f")
        assertEquals(2, spectrumSpans(both).size)
        assertTrue(spectraOverlap(both, inside))
        assertTrue(spectraOverlap(both, onSecond))
        assertFalse(spectraOverlap(both, gap))
        val touch = obs("11:11:11:11:11:11", -40, 5180, ssid = "g")
        val next = obs("22:22:22:22:22:22", -40, 5200, ssid = "h")
        val skip = obs("33:33:33:33:33:33", -40, 5220, ssid = "i")
        val forty = obs("44:44:44:44:44:44", -40, 5180, ssid = "j", width = "40", center0 = 5190)
        assertFalse(spectraOverlap(touch, next))
        assertFalse(spectraOverlap(touch, skip))
        assertTrue(spectraOverlap(forty, touch))
        assertTrue(spectraOverlap(forty, next))
    }

    @Test
    fun trailAtKeepsTheCameraBracket() {
        val steps = (0 until 40).map { i ->
            line(i, steps = step(i, i.toDouble(), 0.0)).copy(
                type = "position",
                clocks = Clocks(i * 100L, i * 100L),
            )
        }
        val camera = listOf(
            line(100, ar = tracking(1, 0.0, 0.0, 0.0)).copy(type = "position", clocks = Clocks(0L, 0L)),
            line(101, ar = tracking(1, 40.0, 0.0, 0.0)).copy(type = "position", clocks = Clocks(4_000L, 4_000L)),
        )
        val at = trailAt(steps + camera, "L", 2_000L, useStoredMap = false)
        assertEquals(PlaceFrame.CAMERA, at!!.placed.frame)
        assertEquals(20.0, at.placed.x, 0.001)
        val stepsOnly = trailAt(steps, "L", 2_050L, useStoredMap = false)
        assertEquals(PlaceFrame.STEPS, stepsOnly!!.placed.frame)
        assertEquals(20.5, stepsOnly.placed.x, 0.001)
        assertNull(trailAt(steps, "L", 4_000L, useStoredMap = false))
    }

    @Test
    fun trailWiderThanTwoSecondsIsNotAPlaceAndCameraStillWinsInsideIt() {
        val limit = WalkConstants.SOURCE_MAX_AGE_NS / 1_000L
        val stepsLo = position(1, 0L, 0.0)
        val stepsWide = position(2, limit + 1L, 10.0)
        assertNull(trailAt(listOf(stepsLo, stepsWide), "L", limit / 2L, useStoredMap = false))
        val stepsInside = position(2, limit, 10.0)
        val stepped = trailAt(listOf(stepsLo, stepsInside), "L", limit / 2L, useStoredMap = false)
        assertEquals(PlaceFrame.STEPS, stepped!!.placed.frame)
        assertEquals(5.0, stepped.placed.x, 0.001)
        val cameraLo = position(3, 0L, 0.0).copy(
            location = LocationSnapshot(
                arcore = tracking(1, 0.0, 0.0, -1.0),
                steps = step(3, 0.0, 0.0),
                goodSource = "arcore",
            ),
        )
        val cameraHi = position(4, limit, 10.0).copy(
            location = LocationSnapshot(
                arcore = tracking(1, 8.0, 0.0, -1.0),
                steps = step(4, 10.0, 0.0),
                goodSource = "arcore",
            ),
        )
        val camera = trailAt(
            listOf(stepsLo, stepsInside, cameraLo, cameraHi),
            "L",
            limit / 2L,
            useStoredMap = false,
        )
        assertEquals(PlaceFrame.CAMERA, camera!!.placed.frame)
        assertEquals(4.0, camera.placed.x, 0.001)
        assertEquals(1.0, camera.placed.y, 0.001)
    }

    @Test
    fun heardBeforeTheRequestStaysOnTheTrail() {
        val left = position(1, 1_000L, 0.0)
        val right = position(2, 3_000L, 10.0)
        val early = obs("aa:aa:aa:aa:aa:01", -40, 2412, ssid = "lobby").copy(heardUs = 1_000L)
        val scan = line(3, steps = step(3, 99.0, 7.0), bssids = listOf(early)).copy(
            clocks = Clocks(3_000L, 2_500L),
            requestedUs = 1_500L,
        )
        val placed = observationPlace(listOf(left, right, scan), scan, early, useStoredMap = false)
        assertEquals(0.0, placed!!.x, 0.0)
        assertEquals(0.0, placed.y, 0.0)
        val wideLeft = position(1, 0L, 0.0)
        val wideRight = position(2, WalkConstants.SOURCE_MAX_AGE_NS / 1_000L + 1L, 10.0)
        val heard = obs("aa:aa:aa:aa:aa:01", -40, 2412).copy(heardUs = 1_000L)
        val gap = line(3, steps = step(3, 99.0, 7.0), bssids = listOf(heard)).copy(requestedUs = 2_000L)
        assertNull(observationPlace(listOf(wideLeft, wideRight, gap), gap, heard, useStoredMap = false))
    }

    @Test
    fun goodSourceOrderPlacesCameraThenStepsThenGps() {
        val pose = tracking(4, 2.0, 9.0, -3.0)
        val walked = step(1, 8.0, 7.0)
        val camera = line(1, ar = pose, steps = walked).copy(
            location = LocationSnapshot(
                arcore = pose,
                steps = walked,
                gpsEastM = 20.0,
                gpsNorthM = 30.0,
                goodSource = "arcore",
            ),
        )
        val atCamera = placeSample(camera)
        assertEquals(2.0, atCamera!!.x, 0.0)
        assertEquals(3.0, atCamera.y, 0.0)
        assertEquals(PlaceFrame.CAMERA, atCamera.frame)
        assertEquals("ar:4", atCamera.key)
        assertEquals(8.0, camera.location!!.steps!!.x, 0.0)
        assertEquals(2.0, camera.location!!.arcore!!.pose.tx, 0.0)
        val stepped = camera.copy(
            location = camera.location!!.copy(goodSource = "steps"),
        )
        val atSteps = placeSample(stepped)
        assertEquals(8.0, atSteps!!.x, 0.0)
        assertEquals(7.0, atSteps.y, 0.0)
        assertEquals(PlaceFrame.STEPS, atSteps.frame)
        val gps = camera.copy(location = camera.location!!.copy(goodSource = "gps"))
        val atGps = placeSample(gps)
        assertEquals(20.0, atGps!!.x, 0.0)
        assertEquals(30.0, atGps.y, 0.0)
        assertEquals(PlaceFrame.GPS, atGps.frame)
        assertEquals("gps", atGps.key)
        assertEquals(8.0, gps.location!!.steps!!.x, 0.0)
        assertEquals(-3.0, gps.location!!.arcore!!.pose.tz, 0.0)
        assertNull(placeSample(camera.copy(location = camera.location!!.copy(goodSource = null))))
        assertEquals("arcore", goodSource(true, true, 100.0, 10.0, true))
        assertEquals("steps", goodSource(false, true, 10.0, 10.0, true))
        assertEquals("gps", goodSource(false, true, 10.01, 10.0, true))
        assertNull(goodSource(false, true, 10.01, 10.0, false))
        assertNull(goodSource(false, false, 0.0, 10.0, false))
    }

    @Test
    fun sameRadioIsNotContention() {
        val primary = obs("aa:aa:aa:aa:aa:01", -40, 2412, ssid = "lobby", mbssid = listOf(MbssidProfile("aa:aa:aa:aa:aa:02", "guest")))
        val profile = obs("aa:aa:aa:aa:aa:02", -45, 2412, ssid = "guest")
        val lines = listOf(line(1, steps = step(1, 0.0, 0.0), bssids = listOf(primary, profile)))
        assertNull(contentionOf(lines, lines[0].bssids!!, -82, 10))
        val linked = obs("aa:aa:aa:aa:aa:01", -40, 2412, ssid = "lobby", mld = "dd:dd:dd:dd:dd:01")
        val otherBand = obs("bb:bb:bb:bb:bb:02", -42, 2412, ssid = "other", mld = "dd:dd:dd:dd:dd:01")
        val mldLines = listOf(line(1, steps = step(1, 0.0, 0.0), bssids = listOf(linked, otherBand)))
        assertNull(contentionOf(mldLines, mldLines[0].bssids!!, -82, 10))
    }

    @Test
    fun sequentialMacIsNotALink() {
        val left = obs("aa:aa:aa:aa:aa:01", -40, 2412, ssid = "one")
        val right = obs("aa:aa:aa:aa:aa:02", -50, 2412, ssid = "one")
        val scan = line(1, steps = step(1, 0.0, 0.0), bssids = listOf(left, right))
        val hit = contentionOf(listOf(scan), scan.bssids!!, -82, 10, ssidFocus = "one")
        assertNotNull(hit)
        assertEquals(2, hit!!.radios.size)
        assertTrue(hit.close)
        val far = contentionOf(listOf(scan), scan.bssids!!, -82, 4, ssidFocus = "one")
        assertNotNull(far)
        assertFalse(far!!.close)
        val below = contentionOf(listOf(scan), scan.bssids!!, -45, 10, ssidFocus = "one")
        assertNull(below)
        val hidden = contentionOf(listOf(scan), scan.bssids!!, -82, 10, ssidFocus = "one", hiddenSsids = setOf("one"))
        assertNotNull(hidden)
        assertEquals(2, hidden!!.radios.size)
        assertTrue(hidden.radios.all { it.ssid == "one" })
        val other = obs("aa:aa:aa:aa:aa:02", -50, 2412, ssid = "two")
        val mixed = line(1, steps = step(1, 0.0, 0.0), bssids = listOf(left, other))
        assertNull(contentionOf(listOf(mixed), mixed.bssids!!, -82, 10, ssidFocus = "one"))
        val base = drawLevel(listOf(scan), "L", MapQuery(ShowMode.SSID, ssid = "one"))
        val drawing = highlightContention(
            base,
            listOf(scan),
            -82,
            10,
            "one",
            emptySet(),
            emptySet(),
        )
        assertEquals(CONTEND_MARGIN, drawing.samples[0].colorName)
        assertEquals(2, drawing.samples[0].contenders.size)
        assertTrue(drawing.samples[0].contenders.all { it.ssid == "one" })
        val open = highlightContention(
            drawLevel(listOf(scan), "L", MapQuery(ShowMode.STRONGEST)),
            listOf(scan),
            -82,
            10,
            null,
            emptySet(),
            emptySet(),
        )
        assertEquals(1, open.samples.size)
        assertNull(open.samples[0].colorName)
        assertNotNull(open.samples[0].blobRssi)
        assertTrue(open.samples[0].contenders.isEmpty())
        val mixedDraw = highlightContention(
            drawLevel(listOf(mixed), "L", MapQuery(ShowMode.SSID, ssid = "one")),
            listOf(mixed),
            -82,
            10,
            "one",
            emptySet(),
            emptySet(),
        )
        assertEquals(1, mixedDraw.samples.size)
        assertNull(mixedDraw.samples[0].colorName)
        assertNotNull(mixedDraw.samples[0].blobRssi)

        val contentionHit = contentionForObservations(
            radioIndex(listOf(scan)),
            scan.bssids!!,
            -82,
            10,
            "one",
            emptySet(),
            emptySet(),
        )
        assertNotNull(contentionHit)
        assertTrue(contentionHit!!.close)
        assertEquals(2, contentionHit.radios.size)
    }

    @Test
    fun focusSsidAndHiddenName() {
        val selected = obs("aa:aa:aa:aa:aa:01", -40, 2412, ssid = "lobby")
        val mate = obs("bb:bb:bb:bb:bb:02", -48, 2432, ssid = "lobby")
        val other = obs("cc:cc:cc:cc:cc:03", -50, 2412, ssid = "secret")
        val third = obs("dd:dd:dd:dd:dd:04", -70, 5180, ssid = "far")
        val scan = line(1, steps = step(1, 0.0, 0.0), bssids = listOf(selected, mate, other, third))
        val lines = listOf(scan)
        assertNotNull(contentionOf(lines, scan.bssids!!, -82, 10, ssidFocus = "lobby"))
        assertNull(contentionOf(lines, scan.bssids!!, -82, 10, ssidFocus = "far"))
        assertNull(contentionOf(lines, scan.bssids!!, -82, 10))
        val mixed = line(2, steps = step(2, 0.0, 0.0), bssids = listOf(selected, other))
        assertNull(contentionOf(listOf(mixed), mixed.bssids!!, -82, 10, ssidFocus = "lobby"))
        val still = contentionOf(lines, scan.bssids!!, -82, 10, ssidFocus = "lobby", hiddenSsids = setOf("secret"))
        assertNotNull(still)
        val hidden = contentionOf(lines, scan.bssids!!, -82, 10, ssidFocus = "lobby", hiddenSsids = setOf("lobby"))
        assertNotNull(hidden)
        assertTrue(hidden!!.radios.any { it.ssid == "lobby" })
    }

    @Test
    fun estimateSkipsAPinnedRadio() {
        val scan = line(
            1,
            steps = step(1, 3.0, 4.0),
            bssids = listOf(
                obs("aa:aa:aa:aa:aa:01", -40, 2412, ssid = "lobby", mbssid = listOf(MbssidProfile("aa:aa:aa:aa:aa:02", "guest"))),
                obs("aa:aa:aa:aa:aa:02", -42, 2412, ssid = "guest"),
                obs("cc:cc:cc:cc:cc:03", -30, 5180, ssid = "guest"),
            ),
        )
        val pin = line(2, steps = step(2, 1.0, 2.0)).copy(type = "mark", bssids = null, markBssid = "aa:aa:aa:aa:aa:01")
        val lines = listOf(scan, pin)
        val drawing = drawLevel(lines, "L", MapQuery(ShowMode.STRONGEST))
        assertTrue(drawing.estimates.isEmpty())
        assertEquals(1.0, drawing.pins[0].x, 0.0)
        assertEquals(2.0, drawing.pins[0].y, 0.0)
        val estimates = radioEstimates(lines, "L", MapQuery(ShowMode.STRONGEST), drawing.pins, useStoredMap = true)
        assertEquals(listOf("cc:cc:cc:cc:cc:03"), estimates.map { it.bssid })
        assertTrue(estimates[0].rssiOnly)
        assertTrue(estimates[0].radiusM >= RSSI_ONLY_MIN_RADIUS_M)
    }

    @Test
    fun estimateUsesOneFrameAndASuccessfulRange() {
        val strong = obs("aa:aa:aa:aa:aa:01", -40, 2412, ssid = "lobby")
        val weaker = obs("aa:aa:aa:aa:aa:01", -50, 2412, ssid = "lobby")
        val atZero = line(1, steps = step(1, 0.0, 0.0), bssids = listOf(strong))
        val atTen = line(2, steps = step(2, 10.0, 0.0), bssids = listOf(weaker))
        val query = MapQuery(ShowMode.STRONGEST)
        val mixed = radioEstimates(listOf(atZero, atTen), "L", query, emptyList(), useStoredMap = true).single()
        assertEquals(true, mixed.rssiOnly)
        assertTrue(mixed.x > 0.5)
        val narrow = MapQuery(ShowMode.STRONGEST, rssiMin = -45)
        val kept = radioEstimates(listOf(atZero, atTen), "L", narrow, emptyList(), useStoredMap = true).single()
        assertEquals(0.0, kept.x, 0.0)
        val camera = line(3, ar = tracking(1, 1.0, 9.0, -2.0), bssids = listOf(strong))
        val stepped = line(4, steps = step(4, 9.0, 8.0), bssids = listOf(strong))
        val framed = radioEstimates(listOf(camera, stepped), "L", query, emptyList(), useStoredMap = true).single()
        assertEquals("ar:1", framed.frameKey)
        assertEquals(1.0, framed.x, 0.0)
        assertEquals(2.0, framed.y, 0.0)
        val fail = atZero.copy(
            seq = 5,
            type = "rtt",
            bssids = null,
            scanSeq = 1,
            rttBssid = "aa:aa:aa:aa:aa:01",
            rtt = RttFix(status = "fail"),
        )
        val failed = radioEstimates(listOf(atZero, fail), "L", query, emptyList(), useStoredMap = true).single()
        assertTrue(failed.rssiOnly)
        assertTrue(failed.samples[0].ranges.isEmpty())
        val left = line(1, steps = step(1, 0.0, 0.0), bssids = listOf(strong))
        val right = line(2, steps = step(2, 10.0, 0.0), bssids = listOf(strong))
        val rangeLeft = rttLine(3, 1, "aa:aa:aa:aa:aa:01", 5.0)
        val rangeRight = rttLine(4, 2, "aa:aa:aa:aa:aa:01", 5.0)
        val ranged = radioEstimates(listOf(left, right, rangeLeft, rangeRight), "L", query, emptyList(), useStoredMap = true).single()
        assertFalse(ranged.rssiOnly)
        assertEquals(5.0, ranged.x, 0.2)
        assertEquals(0.0, ranged.y, 0.2)
        assertTrue(ranged.radiusM < RSSI_ONLY_MIN_RADIUS_M)
        assertEquals(2, ranged.samples.size)
        assertEquals(5.0, ranged.samples[0].ranges.single().distanceM, 0.0)
        val own = line(8, steps = step(8, 3.0, 0.0)).copy(
            type = "rtt",
            bssids = null,
            rttBssid = "aa:aa:aa:aa:aa:01",
            rtt = RttFix(status = "success", distanceM = 5.0),
        )
        val stationed = radioEstimates(listOf(left, own), "L", query, emptyList(), useStoredMap = true).single()
        assertFalse(stationed.rssiOnly)
        assertEquals(-2.0, stationed.x, 0.2)
        val failedOwn = own.copy(seq = 9, rtt = RttFix(status = "fail", distanceM = 5.0))
        val noStation = radioEstimates(listOf(left, failedOwn), "L", query, emptyList(), useStoredMap = true).single()
        assertTrue(noStation.rssiOnly)
    }

    @Test
    fun positionTrailIsThePathAndTheBlobUsesHeardTime() {
        val left = position(1, 1_000L, 0.0)
        val right = position(2, 3_000L, 10.0)
        val scan = line(
            3,
            steps = step(3, 99.0, 7.0),
            bssids = listOf(obs("aa:aa:aa:aa:aa:01", -40, 2412, ssid = "lobby").copy(heardUs = 2_000L)),
        ).copy(clocks = Clocks(3_000L, 2_500L), requestedUs = 1_500L)
        val drawing = drawLevel(listOf(left, right, scan), "L", MapQuery(ShowMode.SSID, ssid = "lobby"))
        assertEquals(listOf(3), drawing.samples.map { it.seq })
        assertEquals(emptyList<List<Int>>(), drawing.paths)
        assertEquals(99.0, drawing.samples[0].x, 0.0)
        assertEquals(7.0, drawing.samples[0].y, 0.0)
        assertEquals(-40, drawing.samples[0].blobRssi)
        val carried = scan.copy(
            bssids = listOf(obs("aa:aa:aa:aa:aa:01", -40, 2412, ssid = "lobby").copy(heardUs = 1_000L)),
            requestedUs = 1_500L,
        )
        val onScan = drawLevel(listOf(left, right, carried), "L", MapQuery(ShowMode.SSID, ssid = "lobby"))
        assertEquals(99.0, onScan.samples.single().x, 0.0)
        val cameraLo = position(4, 1_000L, 0.0).copy(
            location = LocationSnapshot(
                arcore = tracking(1, 0.0, 0.0, 0.0),
                steps = step(4, 0.0, 0.0),
                goodSource = "arcore",
            ),
        )
        val cameraHi = position(5, 3_000L, 10.0).copy(
            location = LocationSnapshot(
                arcore = tracking(1, 0.0, 0.0, 4.0),
                steps = step(5, 10.0, 0.0),
                goodSource = "arcore",
            ),
        )
        val mixed = drawLevel(listOf(left, right, cameraLo, cameraHi, scan), "L", MapQuery(ShowMode.SSID, ssid = "lobby"))
        val blob = mixed.samples.first { it.seq == 3 }
        assertEquals(99.0, blob.x, 0.0)
        assertEquals(7.0, blob.y, 0.0)
        assertEquals("steps", blob.frameKey)
        val bare = drawLevel(listOf(scan), "L", MapQuery(ShowMode.SSID, ssid = "lobby"))
        assertEquals(listOf(3), bare.samples.map { it.seq })
        assertEquals(emptyList<List<Int>>(), bare.paths)
        assertEquals(99.0, bare.samples[0].x, 0.0)
    }

    @Test
    fun duringPauseBleIsPaintedAtTheStartPosition() {
        val trail = position(1, 1_000L, 0.0)
        val later = position(2, 3_000L, 10.0)
        val start = step(9, 4.0, 7.0)
        val ble = line(3, steps = start).copy(
            type = "ble",
            bssids = null,
            bleAds = listOf(
                BleSighting("aa:bb:cc:dd:ee:ff", -62, null, duringPause = true),
                BleSighting("11:22:33:44:55:66", -40, null, duringPause = true),
                BleSighting("22:33:44:55:66:77", -20, null),
            ),
        )
        val drawing = drawLevel(listOf(trail, later, ble), "L", MapQuery(ShowMode.NONE))
        assertTrue(drawing.samples.isEmpty())
        assertTrue(drawing.paths.isEmpty())
        val ordinary = ble.copy(
            seq = 4,
            bleAds = listOf(BleSighting("aa:bb:cc:dd:ee:ff", -30, null)),
        )
        val skipped = drawLevel(listOf(trail, later, ordinary), "L", MapQuery(ShowMode.NONE))
        assertTrue(skipped.samples.none { it.seq == 4 })
        assertTrue(drawLevel(listOf(ble), "L", MapQuery(ShowMode.NONE)).samples.isEmpty())
        val fit = line(5).copy(
            type = "placement",
            bssids = null,
            placement = StretchPlacement(1, "steps", GRADE_STRONG, 100.0, 50.0, 1.0),
        )
        val placed = drawLevel(listOf(trail, later, ble, fit), "L", MapQuery(ShowMode.NONE))
        assertTrue(placed.samples.isEmpty())
        val raw = drawLevel(listOf(trail, later, ble, fit), "L", MapQuery(ShowMode.NONE), useStoredMap = false)
        assertTrue(raw.samples.isEmpty())
        val ordinaryPlaced = drawLevel(listOf(trail, later, ordinary, fit), "L", MapQuery(ShowMode.NONE))
        assertTrue(ordinaryPlaced.samples.none { it.seq == 4 })
    }

    @Test
    fun lldpOnTheSameBssidFillsThePin() {
        val mark = line(1, steps = step(1, 1.0, 2.0)).copy(
            type = "mark",
            bssids = null,
            markBssid = "aa:aa:aa:aa:aa:01",
            lldpChassis = "old",
        )
        val first = line(2).copy(
            type = "lldp",
            location = LocationSnapshot(steps = step(2, 1.0, 2.0), goodSource = "steps"),
            markBssid = "AA:AA:AA:AA:AA:01",
            lldpPort = "Gi1/0/1",
        )
        val later = line(3).copy(
            type = "lldp",
            location = LocationSnapshot(steps = step(3, 9.0, 9.0), goodSource = "steps"),
            markBssid = "aa:aa:aa:aa:aa:01",
            lldpSystem = "core",
            lldpPort = "Gi1/0/2",
        )
        val bySeq = line(4).copy(type = "lldp", location = null, markSeq = 1, lldpChassis = "new")
        val pins = apPins(listOf(mark, first, later, bySeq), "L", MapQuery(ShowMode.NONE))
        assertEquals(1, pins.size)
        assertEquals(1.0, pins[0].x, 0.0)
        val text = pins[0].lldp!!
        assertTrue(text.contains("new"))
        assertFalse(text.contains("old"))
        assertTrue(text.contains("Gi1/0/2"))
        assertFalse(text.contains("Gi1/0/1"))
        assertTrue(text.contains("core"))
    }

    @Test
    fun ssidGroupRefitUsesPinsAndSkipsOutliers() {
        val reference = listOf(
            line(1, steps = step(1, 0.0, 0.0), bssids = listOf(obs("aa:aa:aa:aa:aa:01", -40, 2412, ssid = "venue"))),
            pinLine(2, 0.0, 0.0, "aa:aa:aa:aa:aa:01"),
            line(3, steps = step(3, 0.0, 10.0), bssids = listOf(obs("bb:bb:bb:bb:bb:02", -40, 2412, ssid = "venue"))),
            pinLine(4, 0.0, 10.0, "bb:bb:bb:bb:bb:02"),
            line(5, steps = step(5, 1.0, 1.0), bssids = listOf(obs("cc:cc:cc:cc:cc:03", -40, 2412, ssid = "venue"))),
            pinLine(6, 1.0, 1.0, "cc:cc:cc:cc:cc:03"),
        )
        val moving = listOf(
            line(1, steps = step(1, 10.0, 0.0), bssids = listOf(obs("aa:aa:aa:aa:aa:01", -40, 2412, ssid = "venue"))),
            pinLine(2, 10.0, 0.0, "aa:aa:aa:aa:aa:01"),
            line(3, steps = step(3, 10.0, 10.0), bssids = listOf(obs("bb:bb:bb:bb:bb:02", -40, 2412, ssid = "venue"))),
            pinLine(4, 10.0, 10.0, "bb:bb:bb:bb:bb:02"),
            line(7, steps = step(7, 4.0, 4.0), bssids = listOf(obs("dd:dd:dd:dd:dd:04", -40, 5180, ssid = "venue"))),
        )
        val query = MapQuery(ShowMode.STRONGEST)
        val unaligned = ssidGroupFit(
            reference,
            moving,
            "L",
            "L",
            query,
            query,
            emptyMap(),
            Similarity.IDENTITY,
            lockScale = false,
        )
        val venue = unaligned.reports.single { it.ssid == "venue" }
        assertTrue(venue.anythingMoved)
        assertEquals(0, venue.agree)
        assertNull(unaligned.similarity)
        val aligned = ssidGroupFit(
            reference,
            moving,
            "L",
            "L",
            query,
            query,
            emptyMap(),
            Similarity(-10.0, 0.0, 0.0, 1.0),
            lockScale = false,
        )
        val after = aligned.reports.single { it.ssid == "venue" }
        assertFalse(after.anythingMoved)
        assertEquals(2, after.agree)
        assertEquals(1, after.removed)
        assertEquals(1, after.added)
        assertEquals(2, after.onlyOne)
        assertNotNull(aligned.similarity)
        assertEquals(-10.0, aligned.similarity!!.tx, 0.05)
        assertEquals(1.0, aligned.similarity!!.scale, 0.05)
        val excluded = ssidGroupFit(
            reference,
            moving,
            "L",
            "L",
            query,
            query,
            mapOf("venue" to SsidRole.EXCLUDE),
            Similarity(-10.0, 0.0, 0.0, 1.0),
            lockScale = false,
        )
        assertNull(excluded.similarity)
        assertEquals(2, excluded.reports.single().agree)
        val barely = ssidGroupFit(
            listOf(pinLine(1, 0.0, 0.0, "aa:aa:aa:aa:aa:01"), line(2, steps = step(2, 0.0, 0.0), bssids = listOf(obs("aa:aa:aa:aa:aa:01", -40, 2412, ssid = "venue"))), pinLine(3, 0.0, 10.0, "bb:bb:bb:bb:bb:02"), line(4, steps = step(4, 0.0, 10.0), bssids = listOf(obs("bb:bb:bb:bb:bb:02", -40, 2412, ssid = "venue")))),
            listOf(pinLine(1, 2.0, 0.0, "aa:aa:aa:aa:aa:01"), line(2, steps = step(2, 2.0, 0.0), bssids = listOf(obs("aa:aa:aa:aa:aa:01", -40, 2412, ssid = "venue"))), pinLine(3, 2.0, 10.0, "bb:bb:bb:bb:bb:02"), line(4, steps = step(4, 2.0, 10.0), bssids = listOf(obs("bb:bb:bb:bb:bb:02", -40, 2412, ssid = "venue")))),
            "L",
            "L",
            query,
            query,
            emptyMap(),
            Similarity.IDENTITY,
            lockScale = true,
        )
        assertFalse(barely.reports.single().anythingMoved)
        val past = ssidGroupFit(
            listOf(pinLine(1, 0.0, 0.0, "aa:aa:aa:aa:aa:01"), line(2, steps = step(2, 0.0, 0.0), bssids = listOf(obs("aa:aa:aa:aa:aa:01", -40, 2412, ssid = "venue")))),
            listOf(pinLine(1, 2.1, 0.0, "aa:aa:aa:aa:aa:01"), line(2, steps = step(2, 2.1, 0.0), bssids = listOf(obs("aa:aa:aa:aa:aa:01", -40, 2412, ssid = "venue")))),
            "L",
            "L",
            query,
            query,
            emptyMap(),
            Similarity.IDENTITY,
            lockScale = true,
        )
        assertTrue(past.reports.single().anythingMoved)
        assertEquals(1, past.reports.single().moved)
    }

    @Test
    fun testSsidsDoNotSetTheAlignmentWhenOneIsUnchanged() {
        val reference = listOf(
            heardPin(1, 0.0, 0.0, "aa:aa:aa:aa:aa:01", "venue"),
            heardPin(3, 0.0, 10.0, "bb:bb:bb:bb:bb:02", "venue"),
            heardPin(5, 0.0, 0.0, "cc:cc:cc:cc:cc:03", "guest"),
            heardPin(7, 0.0, 10.0, "dd:dd:dd:dd:dd:04", "guest"),
        ).flatten()
        val moving = listOf(
            heardPin(1, 10.0, 0.0, "aa:aa:aa:aa:aa:01", "venue"),
            heardPin(3, 10.0, 10.0, "bb:bb:bb:bb:bb:02", "venue"),
            heardPin(5, 10.0, 1.0, "cc:cc:cc:cc:cc:03", "guest"),
            heardPin(7, 10.0, 11.0, "dd:dd:dd:dd:dd:04", "guest"),
        ).flatten()
        val query = MapQuery(ShowMode.STRONGEST)
        val current = Similarity(-10.0, 0.0, 0.0, 1.0)
        val mixed = ssidGroupFit(
            reference,
            moving,
            "L",
            "L",
            query,
            query,
            mapOf("venue" to SsidRole.UNCHANGED),
            current,
            lockScale = true,
        )
        val guest = mixed.reports.single { it.ssid == "guest" }
        assertEquals(2, guest.agree)
        assertFalse(guest.anythingMoved)
        assertNotNull(mixed.similarity)
        assertEquals(-10.0, mixed.similarity!!.tx, 0.05)
        assertEquals(0.0, mixed.similarity!!.ty, 0.05)
        val onlyTest = ssidGroupFit(
            reference,
            moving,
            "L",
            "L",
            query,
            query,
            emptyMap(),
            current,
            lockScale = true,
        )
        assertNotNull(onlyTest.similarity)
        assertTrue(abs(onlyTest.similarity!!.ty) > 0.2)
        val oneUnchanged = ssidGroupFit(
            heardPin(1, 0.0, 0.0, "aa:aa:aa:aa:aa:01", "venue") +
                heardPin(3, 0.0, 10.0, "cc:cc:cc:cc:cc:03", "guest") +
                heardPin(5, 0.0, 20.0, "dd:dd:dd:dd:dd:04", "guest"),
            heardPin(1, 10.0, 0.0, "aa:aa:aa:aa:aa:01", "venue") +
                heardPin(3, 10.0, 11.0, "cc:cc:cc:cc:cc:03", "guest") +
                heardPin(5, 10.0, 21.0, "dd:dd:dd:dd:dd:04", "guest"),
            "L",
            "L",
            query,
            query,
            mapOf("venue" to SsidRole.UNCHANGED),
            current,
            lockScale = true,
        )
        assertEquals(2, oneUnchanged.reports.single { it.ssid == "guest" }.agree)
        assertNull(oneUnchanged.similarity)
    }

    @Test
    fun refitStaysOnTheSelectedFrame() {
        val venue = "venue"
        val reference = heardPin(1, 0.0, 0.0, "aa:aa:aa:aa:aa:01", venue) +
            heardPin(3, 0.0, 10.0, "bb:bb:bb:bb:bb:02", venue) +
            heardAr(5, 0.0, 20.0, "cc:cc:cc:cc:cc:03", venue, 2)
        val moving = heardPin(1, 0.0, 0.0, "aa:aa:aa:aa:aa:01", venue) +
            heardPin(3, 0.0, 10.0, "bb:bb:bb:bb:bb:02", venue) +
            heardAr(5, 0.0, 20.0, "cc:cc:cc:cc:cc:03", venue, 2)
        val query = MapQuery(ShowMode.STRONGEST)
        val shifted = ssidGroupFit(
            reference,
            moving,
            "L",
            "L",
            query,
            query,
            emptyMap(),
            Similarity(20.0, 0.0, 0.0, 1.0),
            lockScale = true,
            anchorFrame = "steps",
            referenceFrame = "steps",
        )
        val counted = shifted.reports.single { it.ssid == venue }
        assertEquals(1, counted.agree)
        assertEquals(2, counted.moved)
        assertNull(shifted.similarity)
        val alignedRef = heardPin(1, 0.0, 0.0, "aa:aa:aa:aa:aa:01", venue) +
            heardPin(3, 0.0, 10.0, "bb:bb:bb:bb:bb:02", venue) +
            heardAr(5, 0.0, 21.9, "cc:cc:cc:cc:cc:03", venue, 2)
        val alignedMov = heardPin(1, 10.0, 0.0, "aa:aa:aa:aa:aa:01", venue) +
            heardPin(3, 10.0, 10.0, "bb:bb:bb:bb:bb:02", venue) +
            heardPin(5, 10.0, 20.0, "cc:cc:cc:cc:cc:03", venue)
        val solved = ssidGroupFit(
            alignedRef,
            alignedMov,
            "L",
            "L",
            query,
            query,
            emptyMap(),
            Similarity(-10.0, 0.0, 0.0, 1.0),
            lockScale = true,
            anchorFrame = "steps",
            referenceFrame = "steps",
        )
        assertNotNull(solved.similarity)
        assertEquals(-10.0, solved.similarity!!.tx, 0.05)
        assertEquals(0.0, solved.similarity!!.ty, 0.05)
    }

    @Test
    fun venueFileIsOneLevelAndDoesNotRewriteTheWalk() {
        assertEquals("Level_A_1.json", venueFileName("Level A/1"))
        assertEquals("Ok.1.json", venueFileName("Ok.1"))
        val lines = listOf(
            line(1, level = "L", steps = step(1, 0.0, 0.0), bssids = listOf(obs("aa:aa:aa:aa:aa:01", -40, 2412, ssid = "lobby"))),
            line(2, level = "M", steps = step(2, 3.0, 4.0), bssids = listOf(obs("bb:bb:bb:bb:bb:02", -40, 2412, ssid = "lobby"))),
        )
        val before = lines.map { it.toJson().toString() }
        val built = buildVenue(lines, "L", strong(), listOf("lobby"), pictureOf(lines, "L"), 15.0, ::storedPoint)
        assertEquals(before, lines.map { it.toJson().toString() })
        assertTrue(lines.all { it.mapX == null && it.mapY == null })
        assertTrue(built.map.radios.none { it.bssid == "bb:bb:bb:bb:bb:02" })
        assertEquals(listOf("lobby"), built.map.ssids)
        val dir = TestTemp.create("venue-ssid")
        try {
            val first = VenueFiles.create(dir, "L", "Lobby", "saved", 10L, "id-l", built.map)
            val second = VenueFiles.create(dir, "M", "Other", "saved", 11L, "id-m", VenueMap(listOf("other"), emptyList(), emptyList()))
            assertEquals(listOf("id-l", "id-m"), VenueFiles.list(dir, "L").map { it.id })
            assertEquals(listOf("id-l", "id-m"), VenueFiles.list(dir, "missing").map { it.id })
            assertEquals(listOf("lobby"), VenueFiles.read(dir, "id-l")!!.map.ssids)
            assertEquals(listOf("other"), VenueFiles.read(dir, "id-m")!!.map.ssids)
            val secondBytes = File(dir, venueFileName(second.id)).readBytes()
            val replacement = VenueMap(listOf("hall"), emptyList(), emptyList())
            VenueFiles.update(dir, first, replacement, 12L)
            assertEquals(listOf("hall"), VenueFiles.read(dir, "id-l")!!.map.ssids)
            assertTrue(secondBytes.contentEquals(File(dir, venueFileName(second.id)).readBytes()))
            assertEquals(listOf("id-l.json", "id-m.json"), dir.list()?.sorted())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun venueFilesAdoptImportAndKeepAnUnplacedRadio() {
        val dir = TestTemp.create("venue-files")
        val previous = VenueFiles.writeText
        try {
            val legacyMap = VenueMap(
                listOf("lobby"),
                listOf(VenueRadio("aa:aa:aa:aa:aa:01", listOf("aa:aa:aa:aa:aa:01"), listOf("lobby"), 1.0, 2.0, 3.0, false, "r")),
                emptyList(),
            )
            val legacy = File(dir, venueFileName("L"))
            legacy.writeText(legacyMap.toJson().toString(), Charsets.UTF_8)
            legacy.setLastModified(1_700_000_000_000L)
            assertTrue(VenueFiles.list(dir, "L").isEmpty())
            assertTrue(legacy.isFile)
            val adopted = VenueFiles.create(dir, "L", "L", "saved", legacy.lastModified(), "adopted-id", legacyMap)
            assertEquals("L", adopted.name)
            assertEquals("L", adopted.level)
            assertEquals("saved", adopted.source)
            assertTrue(sameVenueBody(legacyMap, adopted.map))
            val failedDir = TestTemp.create("venue-fail")
            try {
                val old = File(failedDir, venueFileName("L"))
                old.writeText(legacyMap.toJson().toString(), Charsets.UTF_8)
                assertTrue(VenueFiles.list(failedDir, "L").isEmpty())
                assertTrue(old.isFile)
                assertFalse(File(failedDir, "new-id.json").exists())
            } finally {
                failedDir.deleteRecursively()
            }
            val unplaced = VenueRadio("cc:cc:cc:cc:cc:03", listOf("cc:cc:cc:cc:cc:03"), emptyList(), 0.0, 0.0, 0.0, false, "", placed = false)
            val positioned = VenueRadio("aa:aa:aa:aa:aa:01", listOf("aa:aa:aa:aa:aa:01"), listOf("lobby"), 4.0, 5.0, 1.0, false, "r")
            val round = VenueMap.parse(VenueMap(emptyList(), listOf(unplaced, positioned), emptyList()).toJson().toString())
            val bareRadio = round.radios.first { it.bssid == "cc:cc:cc:cc:cc:03" }
            assertFalse(bareRadio.placed)
            val row = JSONObject(VenueMap(emptyList(), listOf(unplaced), emptyList()).toJson().toString()).getJSONArray("radios").getJSONObject(0)
            assertFalse(row.has("x"))
            assertFalse(row.has("y"))
            assertFalse(row.has("radius_m"))
            assertFalse(row.has("estimate"))
            assertNull(venueFit(VenueMap(emptyList(), listOf(bareRadio), emptyList()), emptyList(), "L", MapQuery(), 15.0))
            val drawn = placeVenue(LevelDrawing.EMPTY, VenueMap(emptyList(), listOf(bareRadio), emptyList()), Similarity.IDENTITY)
            assertTrue(drawn.pins.isEmpty())
            assertTrue(drawn.estimates.isEmpty())
            assertNull(surveyedRadio(VenueMap(emptyList(), listOf(bareRadio), emptyList()), "cc:cc:cc:cc:cc:03"))
            val partial = VenueMap.parse("""{"ssids":[],"radios":[{"bssid":"dd:dd:dd:dd:dd:04","x":1.0,"estimate":false}],"gps":[]}""")
            assertTrue(partial.radios.isEmpty())
            val some = VenueMap.parse("""{"ssids":[],"radios":[{"bssid":"dd:dd:dd:dd:dd:04","x":1.0,"y":2.0}],"gps":[]}""")
            assertTrue(some.radios.isEmpty())
            val built = VenueMap(listOf("lobby"), listOf(positioned), emptyList())
            val otherUnplaced = VenueRadio("bb:bb:bb:bb:bb:02", listOf("bb:bb:bb:bb:bb:02"), emptyList(), 0.0, 0.0, 0.0, false, "", placed = false)
            val sameUnplaced = VenueRadio("aa:aa:aa:aa:aa:01", listOf("aa:aa:aa:aa:aa:01"), emptyList(), 0.0, 0.0, 0.0, false, "", placed = false)
            val merged = keepUnplacedRadios(built, VenueMap(emptyList(), listOf(unplaced, otherUnplaced, sameUnplaced), emptyList()))
            assertTrue(merged.radios.any { it.bssid == "bb:bb:bb:bb:bb:02" && !it.placed })
            assertTrue(merged.radios.any { it.bssid == "cc:cc:cc:cc:cc:03" && !it.placed })
            assertFalse(merged.radios.any { it.bssid == "aa:aa:aa:aa:aa:01" && !it.placed })
            val other = VenueFiles.create(dir, "L", "Second", "saved", 20L, "other-id", VenueMap(listOf("keep"), emptyList(), emptyList()))
            val otherBytes = File(dir, venueFileName(other.id)).readBytes()
            VenueFiles.update(dir, adopted, built, 50L)
            assertTrue(otherBytes.contentEquals(File(dir, venueFileName(other.id)).readBytes()))
            assertEquals(listOf("lobby"), VenueFiles.read(dir, "adopted-id")!!.map.ssids)
            assertTrue(venueRowsFor(emptyList()).single() is VenueRow.None)
            assertFalse(venueRowBlocksStart(venueRowsFor(emptyList()), 0))
            val one = venueRowsFor(listOf(adopted))
            assertTrue(one[0] is VenueRow.File)
            assertTrue(one[1] is VenueRow.None)
            assertFalse(venueRowBlocksStart(one, 0))
            val many = venueRowsFor(listOf(adopted, other))
            assertTrue(many.first() is VenueRow.Ask)
            assertTrue(venueRowBlocksStart(many, 0))
            assertFalse(venueRowBlocksStart(many, 1))
            val only = openVenue(emptyList(), "L", listOf(adopted))
            assertEquals("adopted-id", only.doc!!.id)
            assertFalse(only.missing)
            val several = openVenue(emptyList(), "L", listOf(adopted, other))
            assertNull(several.doc)
            assertFalse(several.missing)
            val missing = openVenue(
                listOf(
                    RecordedLine(
                        seq = 1,
                        type = "level",
                        device = "d",
                        run = "r",
                        level = "L",
                        clocks = Clocks(1L, 1L),
                        venueId = "gone",
                        venueName = "Old",
                        venueSavedMs = 1L,
                        venueSource = "saved",
                    ),
                ),
                "L",
                listOf(adopted),
            )
            assertNull(missing.doc)
            assertTrue(missing.missing)
        } finally {
            VenueFiles.writeText = previous
            dir.deleteRecursively()
        }
    }

    @Test
    fun saveStoresPinsEstimatesMarksAndGps() {
        val linked = obs(
            "aa:aa:aa:aa:aa:01",
            -40,
            2412,
            ssid = "lobby",
            mbssid = listOf(MbssidProfile("aa:aa:aa:aa:aa:02", "lobby")),
        )
        val lines = listOf(
            line(1, steps = step(1, 0.0, 0.0), bssids = listOf(linked)),
            pinLine(2, 0.0, 0.0, "aa:aa:aa:aa:aa:01"),
            pinLine(3, 2.0, 0.0, "aa:aa:aa:aa:aa:02"),
            line(4, steps = step(4, 0.0, 0.0), bssids = listOf(obs("cc:cc:cc:cc:cc:03", -40, 2412, ssid = "lobby"))),
            line(5, steps = step(5, 10.0, 0.0), bssids = listOf(obs("cc:cc:cc:cc:cc:03", -40, 2412, ssid = "lobby"))),
            withGps(6, 1.0, 2.0, 37.0, -122.0, 10L),
            withGps(7, 9.0, 9.0, 37.0, -122.1, 10L),
            withGps(8, 4.0, 5.0, 37.1, -122.0, 11L),
            withGps(9, 8.0, 8.0, 37.2, -122.0, 12L, acc = 40.0),
        )
        val sim = Similarity(5.0, 0.0, 0.0, 1.0)
        val picture = pictureOf(lines).under(sim)
        val before = lines.map { it.toJson().toString() }
        val built = buildVenue(lines, "L", strong(), listOf("quiet", "lobby"), picture, 15.0, drawn = { line ->
            val placed = placeSample(line) ?: return@buildVenue null
            sim.apply(placed.x, placed.y)
        })
        assertEquals(before, lines.map { it.toJson().toString() })
        assertEquals(listOf("quiet", "lobby"), built.map.ssids)
        assertTrue(built.omitted.isEmpty())
        assertEquals(2, built.map.radios.size)
        val pinned = built.map.radios.first { it.bssid == "aa:aa:aa:aa:aa:02" }
        assertFalse(pinned.estimate)
        assertEquals(listOf("aa:aa:aa:aa:aa:01"), pinned.members)
        assertEquals(listOf("lobby"), pinned.ssids)
        assertEquals(7.0, pinned.x, 0.01)
        assertEquals(0.0, pinned.y, 0.01)
        assertEquals(PIN_AGREE_M, pinned.radiusM, 0.0)
        assertEquals("r", pinned.sourceRun)
        val estimated = built.map.radios.first { it.bssid == "cc:cc:cc:cc:cc:03" }
        assertTrue(estimated.estimate)
        assertEquals(10.0, estimated.x, 0.05)
        assertTrue(estimated.radiusM >= RSSI_ONLY_MIN_RADIUS_M)
        assertEquals(2, built.map.gps.size)
        assertEquals(10L, built.map.gps[0].timeMs)
        assertEquals(6.0, built.map.gps[0].x, 0.01)
        assertEquals(2.0, built.map.gps[0].y, 0.01)
        assertEquals(5.0, built.map.gps[0].accuracyM, 0.0)
        assertEquals(11L, built.map.gps[1].timeMs)
        val text = built.map.toJson().toString()
        assertTrue(text.contains("\"map_id\""))
        assertTrue(text.contains("\"sigma_h\""))
        assertTrue(text.contains("\"kind\""))
        assertTrue(text.contains("\"observations\""))
        assertTrue(text.contains("\"time_ms\""))
        assertTrue(text.contains("\"accuracy_m\""))
        assertTrue(text.contains("\"members\""))
        assertFalse(text.contains("\"estimate\""))
        assertFalse(text.contains("map_x"))
        assertFalse(text.contains("map_y"))
        val parsed = VenueMap.parse(text)
        assertFalse(parsed.radios.first { it.bssid == "aa:aa:aa:aa:aa:02" }.estimate)
        assertEquals(10L, parsed.gps[0].timeMs)
        val apart = listOf(
            line(1, steps = step(1, 0.0, 0.0), bssids = listOf(obs("dd:dd:dd:dd:dd:04", -40, 2412, ssid = "lobby"))),
            pinLine(2, 0.0, 0.0, "dd:dd:dd:dd:dd:04"),
            pinLine(3, 2.1, 0.0, "dd:dd:dd:dd:dd:04"),
        )
        val omitted = buildVenue(apart, "L", strong(), listOf("lobby"), pictureOf(apart), 15.0, ::storedPoint)
        assertTrue(omitted.map.radios.isEmpty())
        assertEquals(listOf("dd:dd:dd:dd:dd:04"), omitted.omitted)
    }

    @Test
    fun mappedPositionStaysUntilATighterEstimateIsFarEnough() {
        val mac = "aa:aa:aa:aa:aa:01"
        fun entry(id: String, x: Double, sigma: Double, kind: String) = VenueEntry(
            id = id,
            mapId = "L",
            x = x,
            y = 0.0,
            sigmaH = sigma,
            kind = kind,
            bssid = mac,
            observations = listOf(VenueObservation(x, 0.0, null, sigma)),
        )
        val planned = entry("p", 1.0, 1.0, "planned").copy(name = "Desk", nfc = "04:bb", qr = "desk", uwb = "ebyte:0004")
        val real = entry("r", 5.0, 0.4, "measured").copy(timeMs = 9L)
        val replaced = foldVenueEntry(listOf(planned), real, 0.3, 3L)
        assertEquals(2, replaced.entries.size)
        val measured = replaced.entries.single { it.kind == "measured" }
        val old = replaced.entries.single { it.kind == "planned" }
        assertEquals("r", measured.id)
        assertEquals(5.0, measured.x, 0.0)
        assertTrue(measured.observations.none { it.x == 1.0 })
        assertEquals("p", old.id)
        assertEquals("Desk", old.name)
        assertEquals("04:bb", old.nfc)
        assertEquals("desk", old.qr)
        assertEquals("ebyte:0004", old.uwb)
        assertEquals("r", old.supersededBy)
        assertEquals(9L, old.supersededMs)
        assertEquals(1.0, old.x, 0.0)
        assertTrue(visibleEntries(replaced.entries, 0.3, "L").none { it.id == "p" })
        val back = restoreVenueEntry(old)
        assertTrue(back.isCurrent())
        assertEquals(0L, back.supersededMs)
        assertEquals("Desk", back.name)
        assertEquals("04:bb", back.nfc)
        assertTrue(anchorRadios(listOf(measured, old), "L").none { it.x == 1.0 })
        val beside = foldVenueEntry(listOf(real), planned, 0.3)
        assertEquals(1, beside.entries.size)
        assertEquals("r", beside.entries[0].id)
        assertEquals("measured", beside.entries[0].kind)
        assertEquals(5.0, beside.entries[0].x, 0.0)
        val first = entry("a", 0.0, 1.0, "measured")
        val close = foldVenueEntry(listOf(first), entry("b", 0.1, 0.2, "measured"), 0.3)
        assertEquals(0.0, close.entries.single().x, 0.0)
        assertEquals(1.0, close.entries.single().sigmaH, 0.0)
        assertEquals(2, close.entries.single().observations.size)
        val far = foldVenueEntry(listOf(first), entry("c", 2.0, 0.2, "measured"), 0.3)
        assertEquals(2.0, far.entries.single().x, 0.0)
        val loose = foldVenueEntry(listOf(first), entry("d", 4.0, 2.0, "measured"), 0.3)
        assertEquals(0.0, loose.entries.single().x, 0.0)
        val second = entry("e", 5.0, 1.0, "measured")
        val dup = foldVenueEntry(listOf(first, second), entry("f", 0.05, 0.1, "measured"), 0.3)
        assertEquals(2, dup.entries.size)
        assertTrue(dup.duplicate)
        assertEquals(venueDuplicateNotice(), S("This venue file has more than one entry of the same kind for one device."))
        val other = entry("g", 0.0, 1.0, "measured").copy(bssid = "bb:bb:bb:bb:bb:02")
        assertEquals(2, foldVenueEntry(listOf(first), other, 0.3).entries.size)
        val marks = visibleEntries(listOf(entry("n", 0.0, 0.2, "estimated"), entry("m", 0.1, 1.0, "estimated")), 0.3, "L")
        assertEquals(1, marks.size)
        val apart = visibleEntries(listOf(entry("n", 0.0, 0.2, "estimated"), entry("m", 1.0, 1.0, "estimated")), 0.3, "L")
        assertEquals(2, apart.size)
        val anchors = anchorRadios(apart, "L")
        assertEquals(1, anchors.size)
        assertEquals(0.0, anchors[0].x, 0.0)
        assertTrue(anchors[0].estimate)
        val pin = entry("pin", 4.0, 2.0, "measured").copy(members = listOf("bb:bb:bb:bb:bb:02"))
        val slant = entry("slant", 0.0, 0.5, "estimated").copy(bssid = mac, members = listOf("bb:bb:bb:bb:bb:02"))
        val radios = anchorRadios(listOf(slant, pin), "L")
        assertEquals(1, radios.size)
        assertFalse(radios[0].estimate)
        assertEquals("measured", radios[0].kind)
        assertEquals(4.0, radios[0].x, 0.0)
        val shownPin = visibleEntries(listOf(slant, pin), 0.3, "L")
        assertEquals(2, shownPin.size)
        assertTrue(shownPin.any { it.kind == "measured" && it.x == 4.0 })
        val near = entry("near", 4.1, 0.5, "estimated").copy(bssid = mac, members = listOf("bb:bb:bb:bb:bb:02"))
        val oneMark = visibleEntries(listOf(near, pin), 0.3, "L")
        assertEquals("measured", oneMark.single().kind)
        assertEquals(4.0, oneMark.single().x, 0.0)
        val upstairs = entry("up", 3.0, 0.4, "measured").copy(mapId = "M", bssid = "cc:cc:cc:cc:cc:03")
        val shown = visibleEntries(listOf(first, upstairs), 0.3, "L")
        assertTrue(shown.first { it.mapId == "M" }.otherFloor)
        val region = slantRegion(0.0, 0.0, null, 2.0, 0.2, null, 1.0, 0.5, 1.5)
        assertEquals(0.0, region.x, 0.0)
        assertEquals(2.0, region.sigmaH, 0.0)
        assertEquals(1.5, region.sigmaV, 0.0)
        val aimed = slantRegion(0.0, 0.0, null, 0.2, 0.2, 0.0, 1.0, 0.5, 1.5)
        assertEquals(0.0, aimed.x, 0.01)
        assertEquals(1.0, aimed.y, 0.01)
        assertEquals(0.5, aimed.sigmaH, 0.0)
        val stored = entry("a", 0.0, 1.0, "measured")
        val added = listOf(stored, entry("b", 3.0, 1.0, "measured").copy(bssid = "bb:bb:bb:bb:bb:02"))
        assertTrue(venueEdits(listOf(stored), added).isEmpty())
        assertEquals(VenueEditKind.MOVED, venueEdits(listOf(stored), listOf(entry("a", 4.0, 1.0, "measured"))).single().kind)
        val withMember = stored.copy(members = listOf("bb:bb:bb:bb:bb:02"))
        assertEquals(VenueEditKind.MEMBERS, venueEdits(listOf(stored), listOf(withMember)).single().kind)
        val marked = stored.copy(supersededBy = "b", supersededMs = 1L, name = "North")
        assertEquals(VenueEditKind.SUPERSEDED, venueEdits(listOf(stored), listOf(marked)).single().kind)
        assertEquals(VenueEditKind.RESTORED, venueEdits(listOf(marked), listOf(stored)).single().kind)
        val revived = restoreVenueEntry(marked)
        assertEquals(1, visibleEntries(listOf(revived), 0.3, "L").size)
        assertEquals(1, anchorRadios(listOf(revived), "L").size)
        assertTrue(visibleEntries(listOf(marked), 0.3, "L").isEmpty())
        val parsed = parseVenueEntry(org.json.JSONObject(entryToJson(marked).toString()))
        assertEquals("b", parsed!!.supersededBy)
        assertEquals(1L, parsed.supersededMs)
        assertEquals("North", parsed.name)
        assertTrue(anchorPoints(listOf(marked.copy(bssid = "", nfc = "04:cc")), "L").isEmpty())
        val wide = maxPinchIn(1000f, 10f, 8.0)
        assertEquals(1000f / (10f * 3f * 8f), wide, 0.01f)
        assertTrue(maxPinchIn(1000f, 10f, 16.0) < wide)
        assertEquals(1f, maxPinchIn(100f, 50f, 8.0), 0f)
    }

    @Test
    fun aMemberRangeStaysOnThePinAndIsNotASecondDevice() {
        val primary = "aa:aa:aa:aa:aa:01"
        val member = "aa:aa:aa:aa:aa:02"
        val lines = listOf(
            line(
                1,
                steps = step(1, 0.0, 0.0),
                bssids = listOf(
                    obs(primary, -40, 2412, ssid = "lobby", mbssid = listOf(MbssidProfile(member, "lobby")))
                        .copy(rtt = RttFix(status = "success", distanceM = 0.2, distanceStddevM = 0.2)),
                ),
            ),
            pinLine(2, 5.0, 0.0, primary),
            line(
                3,
                steps = step(3, 0.0, 0.0),
                bssids = listOf(
                    obs(member, -40, 2412, ssid = "lobby")
                        .copy(rtt = RttFix(status = "success", distanceM = 0.2, distanceStddevM = 0.2)),
                ),
            ),
        )
        val built = buildVenue(lines, "L", strong(), listOf("lobby"), pictureOf(lines), 15.0, drawn = { 0.0 to 0.0 })
        val measured = built.map.entries.filter { it.kind == "measured" }
        val estimated = built.map.entries.filter { it.kind == "estimated" }
        assertEquals(1, measured.size)
        assertEquals(1, estimated.size)
        assertEquals(venueMatchKey(measured.single()), venueMatchKey(estimated.single()))
        assertEquals(primary, estimated.single().bssid)
        val anchors = anchorRadios(built.map.entries, "L")
        assertEquals(1, anchors.size)
        assertFalse(anchors.single().estimate)
        assertEquals(5.0, anchors.single().x, 0.01)
        assertEquals(0.0, anchors.single().y, 0.01)
    }

    @Test
    fun aRangedBssidWithoutAPinUsesTheSlantSettings() {
        val primary = "ee:ee:ee:ee:ee:05"
        val member = "ee:ee:ee:ee:ee:06"
        val alone = "ee:ee:ee:ee:ee:07"
        val lines = listOf(
            line(
                1,
                steps = step(1, 1.0, 1.0),
                bssids = listOf(
                    obs(primary, -40, 2412, ssid = "lobby", mbssid = listOf(MbssidProfile(member, "lobby"))),
                    obs(member, -40, 2412, ssid = "lobby")
                        .copy(rtt = RttFix(status = "success", distanceM = 0.2)),
                    obs(alone, -40, 2412, ssid = "other")
                        .copy(rtt = RttFix(status = "success", distanceM = 4.0, distanceStddevM = 0.3)),
                ),
            ),
        )
        val built = buildVenue(
            lines,
            "L",
            strong(),
            listOf("lobby"),
            LevelDrawing.EMPTY,
            15.0,
            drawn = { 8.0 to 9.0 },
            atApOffsetM = 2.5,
            atApOffsetSigmaM = 0.7,
            unknownZM = 3.25,
        )
        val grouped = built.map.entries.single { it.bssid == primary }
        assertEquals("estimated", grouped.kind)
        assertEquals(listOf(member), grouped.members)
        assertEquals(8.0, grouped.x, 0.01)
        assertEquals(9.0, grouped.y, 0.01)
        assertEquals(0.7, grouped.sigmaH, 0.01)
        assertEquals(3.25, grouped.sigmaV ?: -1.0, 0.01)
        assertTrue(built.map.entries.none { it.bssid == member })
        val other = built.map.entries.single { it.bssid == alone }
        assertEquals("estimated", other.kind)
        assertEquals(3.25, other.sigmaV ?: -1.0, 0.01)
        assertTrue(anchorRadios(built.map.entries, "L").all { it.estimate })
    }

    @Test
    fun anEstimatedEntryOnAnotherFloorKeepsTheMark() {
        val mac = "aa:aa:aa:aa:aa:01"
        val upstairs = VenueEntry(
            id = "up",
            mapId = "M",
            x = 3.0,
            y = 4.0,
            sigmaH = 2.0,
            kind = "estimated",
            bssid = mac,
        )
        val here = upstairs.copy(id = "here", mapId = "L", x = 1.0)
        val venue = VenueMap(emptyList(), emptyList(), emptyList(), entries = listOf(upstairs, here))
        val shown = placeVenue(LevelDrawing.EMPTY, venue, Similarity.IDENTITY, "L")
        val other = shown.estimates.single { it.x == 3.0 && it.y == 4.0 }
        assertTrue(other.otherFloor)
        assertEquals(mac, other.bssid)
        assertFalse(shown.estimates.single { it.x == 1.0 }.otherFloor)
        assertTrue(shown.pins.isEmpty())
        val radio = VenueRadio(mac, listOf(mac), emptyList(), 3.0, 4.0, 2.0, true, "s", otherFloor = true)
        val fromRadio = placeVenue(LevelDrawing.EMPTY, VenueMap(emptyList(), listOf(radio), emptyList()), Similarity.IDENTITY)
        assertTrue(fromRadio.estimates.single().otherFloor)
        val estimated = VenueRadio(mac, listOf(mac), emptyList(), 2.0, 3.0, 4.0, true, "s")
        val pin = VenueRadio(mac, listOf(mac), emptyList(), 8.0, 9.0, 1.0, false, "s")
        assertEquals(2.0, rangedRadio(VenueMap(emptyList(), listOf(estimated), emptyList()), mac)!!.x, 0.0)
        assertNull(surveyedRadio(VenueMap(emptyList(), listOf(estimated), emptyList()), mac))
        assertEquals(8.0, rangedRadio(VenueMap(emptyList(), listOf(estimated, pin), emptyList()), mac)!!.x, 0.0)
        val uwb = VenueEntry(id = "u", mapId = "L", x = 6.0, y = 7.0, sigmaH = 1.0, kind = "measured", uwb = "uwb-1")
        val planned = uwb.copy(id = "p", kind = "planned", x = 1.0, y = 1.0, uwb = "uwb-2")
        val mapped = VenueMap(emptyList(), emptyList(), emptyList(), entries = listOf(uwb, planned))
        assertEquals(6.0 to 7.0, rangedUwb(mapped, "UWB-1"))
        assertNull(rangedUwb(mapped, "uwb-2"))
    }

    @Test
    fun venueFitUsesPinsAndGpsNotSavedEstimates() {
        val query = strong()
        val venueLines = heardPin(1, 0.0, 0.0, "aa:aa:aa:aa:aa:01", "lobby") +
            heardPin(3, 0.0, 10.0, "bb:bb:bb:bb:bb:02", "lobby")
        val venue = buildVenue(venueLines, "L", query, listOf("lobby"), pictureOf(venueLines), 15.0, ::storedPoint).map
        val one = heardPin(1, 10.0, 0.0, "aa:aa:aa:aa:aa:01", "lobby")
        assertNull(venueFit(venue, one, "L", query, 15.0))
        val shifted = heardPin(1, 10.0, 0.0, "aa:aa:aa:aa:aa:01", "lobby") +
            heardPin(3, 10.0, 10.0, "bb:bb:bb:bb:bb:02", "lobby")
        val fit = venueFit(venue, shifted, "L", query, 15.0)
        assertNotNull(fit)
        assertEquals(-10.0, fit!!.tx, 0.05)
        assertEquals(0.0, fit.ty, 0.05)
        val pinWinsVenue = buildVenue(
            heardPin(1, 0.0, 0.0, "aa:aa:aa:aa:aa:01", "lobby") +
                heardPin(3, 0.0, 10.0, "bb:bb:bb:bb:bb:02", "lobby"),
            "L",
            query,
            listOf("lobby"),
            pictureOf(
                heardPin(1, 0.0, 0.0, "aa:aa:aa:aa:aa:01", "lobby") +
                    heardPin(3, 0.0, 10.0, "bb:bb:bb:bb:bb:02", "lobby"),
            ),
            15.0,
            ::storedPoint,
        ).map
        val pinNotEstimate = listOf(
            line(1, steps = step(1, 10.0, 5.0), bssids = listOf(obs("aa:aa:aa:aa:aa:01", -40, 2412, ssid = "lobby"))),
            pinLine(2, 10.0, 0.0, "aa:aa:aa:aa:aa:01"),
            line(3, steps = step(3, 10.0, 10.0), bssids = listOf(obs("bb:bb:bb:bb:bb:02", -40, 2412, ssid = "lobby"))),
            pinLine(4, 10.0, 10.0, "bb:bb:bb:bb:bb:02"),
        )
        val won = venueFit(pinWinsVenue, pinNotEstimate, "L", query, 15.0)
        assertNotNull(won)
        assertEquals(-10.0, won!!.tx, 0.05)
        assertEquals(0.0, won.ty, 0.05)
        val mixed = VenueMap(
            listOf("lobby"),
            listOf(
                VenueRadio("aa:aa:aa:aa:aa:01", listOf("aa:aa:aa:aa:aa:01"), listOf("lobby"), 0.0, 0.0, PIN_AGREE_M, false, "r"),
                VenueRadio("bb:bb:bb:bb:bb:02", listOf("bb:bb:bb:bb:bb:02"), listOf("lobby"), 0.0, 10.0, 4.0, true, "r"),
            ),
            emptyList(),
        )
        assertNull(
            venueFit(
                mixed,
                heardPin(1, 10.0, 0.0, "aa:aa:aa:aa:aa:01", "lobby") +
                    heardPin(3, 10.0, 50.0, "bb:bb:bb:bb:bb:02", "lobby"),
                "L",
                query,
                15.0,
            ),
        )
        val gpsVenue = VenueMap(
            listOf("lobby"),
            listOf(VenueRadio("aa:aa:aa:aa:aa:01", listOf("aa:aa:aa:aa:aa:01"), listOf("lobby"), 0.0, 0.0, PIN_AGREE_M, false, "r")),
            listOf(VenueGps(1L, 37.0, -122.0, 5.0, 0.0, 20.0)),
        )
        val gpsWalk = heardPin(1, 10.0, 0.0, "aa:aa:aa:aa:aa:01", "lobby") +
            listOf(withGps(8, 10.0, 20.0, 37.0, -122.0, 9L))
        val gpsFit = venueFit(gpsVenue, gpsWalk, "L", query, 15.0)
        assertNotNull(gpsFit)
        assertEquals(-10.0, gpsFit!!.tx, 0.05)
        assertEquals(0.0, gpsFit.ty, 0.05)
        val loose = withGps(8, 10.0, 20.0, 37.0, -122.0, 9L, acc = 40.0)
        assertNull(venueFit(gpsVenue, heardPin(1, 10.0, 0.0, "aa:aa:aa:aa:aa:01", "lobby") + listOf(loose), "L", query, 15.0))
        val east = lonEast(37.0, -122.0, 100.0)
        val twoGps = VenueMap(
            emptyList(),
            emptyList(),
            listOf(
                VenueGps(1L, 37.0, -122.0, 5.0, 0.0, 0.0),
                VenueGps(2L, 37.0, east, 5.0, 100.0, 0.0),
            ),
        )
        val movedGps = listOf(
            withGps(1, 10.0, 0.0, 37.0, -122.0, 3L),
            withGps(2, 110.0, 0.0, 37.0, east, 4L),
        )
        val gpsOnly = venueFit(twoGps, movedGps, "L", query, 15.0)
        assertNotNull(gpsOnly)
        assertEquals(-10.0, gpsOnly!!.tx, 0.5)
        assertEquals(0.0, gpsOnly.ty, 0.5)
        assertNull(venueFit(VenueMap(emptyList(), emptyList(), listOf(twoGps.gps[0])), movedGps, "L", query, 15.0))
    }

    @Test
    fun savedPlacesDrawOnlyAfterASimilarity() {
        val lines = listOf(
            line(1, steps = step(1, 1.0, 0.0), bssids = listOf(obs("aa:aa:aa:aa:aa:01", -40, 2412, ssid = "lobby"))),
            pinLine(2, 1.0, 0.0, "aa:aa:aa:aa:aa:01"),
        )
        val drawing = drawLevel(lines, "L", strong())
        val estimateOnly = listOf(
            line(1, steps = step(1, 0.0, 0.0), bssids = listOf(obs("bb:bb:bb:bb:bb:02", -40, 2412, ssid = "lobby"))),
            line(2, steps = step(2, 10.0, 0.0), bssids = listOf(obs("bb:bb:bb:bb:bb:02", -40, 2412, ssid = "lobby"))),
        )
        val estimated = pictureOf(estimateOnly)
        val venue = VenueMap(
            listOf("lobby"),
            listOf(
                VenueRadio("aa:aa:aa:aa:aa:01", listOf("aa:aa:aa:aa:aa:01"), listOf("lobby"), 40.0, 40.0, 4.0, true, "old"),
                VenueRadio("bb:bb:bb:bb:bb:02", listOf("bb:bb:bb:bb:bb:02"), listOf("lobby"), 80.0, 80.0, PIN_AGREE_M, false, "old"),
            ),
            emptyList(),
        )
        val hidden = placeVenue(drawing, venue, null)
        assertEquals(drawing.samples.map { it.x to it.y }, hidden.samples.map { it.x to it.y })
        assertEquals(drawing.paths, hidden.paths)
        assertTrue(hidden.pins.none { it.x == 40.0 || it.x == 80.0 })
        assertTrue(hidden.samples.none { it.x == 40.0 || it.x == 80.0 })
        val shown = placeVenue(drawing, venue, Similarity(2.0, 0.0, 0.0, 1.0))
        assertEquals(3.0, shown.pins.first { it.bssid == "aa:aa:aa:aa:aa:01" }.x, 0.01)
        assertTrue(shown.estimates.any { it.x == 40.0 && it.y == 40.0 && it.estimateLooksSaved() })
        assertTrue(shown.pins.none { it.x == 40.0 && it.y == 40.0 })
        assertEquals(drawing.paths, shown.paths)
        assertTrue(shown.samples.none { it.x == 40.0 && it.y == 40.0 })
        val covered = placeVenue(estimated, venue, Similarity.IDENTITY)
        assertTrue(covered.estimates.none { it.bssid == "bb:bb:bb:bb:bb:02" })
        assertTrue(covered.pins.any { it.bssid == "bb:bb:bb:bb:bb:02" && it.x == 80.0 && it.y == 80.0 })
        assertEquals(estimated.paths, covered.paths)
        assertTrue(covered.samples.none { it.x == 80.0 && it.y == 80.0 })
    }

    private fun RadioEstimate.estimateLooksSaved(): Boolean = samples.isEmpty()

    private fun strong() = MapQuery(ShowMode.STRONGEST)

    private fun pictureOf(lines: List<RecordedLine>, level: String = "L"): LevelDrawing {
        val drawn = drawLevel(lines, level, strong())
        return drawn.copy(estimates = radioEstimates(lines, level, strong(), drawn.pins, useStoredMap = true))
    }

    private fun storedPoint(line: RecordedLine): Pair<Double, Double>? {
        val placed = drawPlace(line) ?: return null
        return placed.x to placed.y
    }

    private fun withGps(
        seq: Int,
        x: Double,
        y: Double,
        lat: Double,
        lon: Double,
        time: Long,
        acc: Double = 5.0,
    ): RecordedLine {
        val steps = step(seq, x, y)
        return line(seq, steps = steps).copy(
            location = LocationSnapshot(
                steps = steps,
                gps = Fix(lat, lon, accuracyM = acc, timeMs = time),
                goodSource = "steps",
            ),
        )
    }

    private fun lonEast(lat: Double, lon: Double, eastM: Double): Double {
        val radius = 6378137.0
        return lon + Math.toDegrees(eastM / (radius * cos(Math.toRadians(lat))))
    }

    private fun position(seq: Int, mono: Long, x: Double): RecordedLine {
        return line(seq, steps = step(seq, x, 0.0)).copy(type = "position", bssids = null, clocks = Clocks(mono, mono))
    }

    @Test
    fun mapFrameIsOneEstimateAndTrailsStayOnTheSource() {
        val loud = obs("aa:aa:aa:aa:aa:01", -40, 2412, ssid = "lobby")
        val quiet = obs("aa:aa:aa:aa:aa:01", -55, 2412, ssid = "lobby")
        val onMapA = line(1, steps = step(1, 0.0, 0.0), bssids = listOf(loud)).copy(mapX = 5.0, mapY = 6.0)
        val onMapB = line(2, ar = tracking(1, 9.0, 0.0, 8.0), bssids = listOf(quiet)).copy(mapX = 5.5, mapY = 6.5)
        val raw = line(3, steps = step(3, 40.0, 0.0), bssids = listOf(loud))
        val query = MapQuery(ShowMode.STRONGEST)
        val grouped = radioEstimates(listOf(onMapA, onMapB, raw), "L", query, emptyList(), useStoredMap = true).single()
        assertEquals("map", grouped.frameKey)
        assertEquals(listOf(1, 2), grouped.samples.map { it.seq })
        val rawSteps = line(4, steps = step(4, 1.0, 0.0), bssids = listOf(loud))
        val rawAgain = line(5, steps = step(5, 2.0, 0.0), bssids = listOf(quiet))
        val stayed = radioEstimates(listOf(onMapA, rawSteps, rawAgain), "L", query, emptyList(), useStoredMap = true).single()
        assertEquals("steps", stayed.frameKey)
        assertEquals(listOf(4, 5), stayed.samples.map { it.seq })
        val a0 = position(1, 1_000L, 0.0).copy(sourceRun = "a")
        val a1 = position(2, 3_000L, 10.0).copy(sourceRun = "a")
        val b0 = position(3, 1_000L, 100.0).copy(sourceRun = "b")
        val b1 = position(4, 3_000L, 200.0).copy(sourceRun = "b")
        val trail = trailAt(listOf(a0, a1, b0, b1), "L", 2_000L, useStoredMap = false)
        assertNotNull(trail)
        assertEquals(5.0, trail!!.placed.x, 0.0)
        assertEquals("steps", trail.placed.key)
        val drawing = drawLevel(listOf(a0, a1, b0, b1), "L", MapQuery(ShowMode.NONE))
        assertTrue(drawing.samples.isEmpty())
        assertTrue(drawing.paths.isEmpty())
    }

    @Test
    fun sharedSeqStaysOnItsSource() {
        val left = obs("aa:aa:aa:aa:aa:01", -40, 2412, ssid = "one")
        val right = obs("aa:aa:aa:aa:aa:02", -50, 2412, ssid = "one")
        val scanA = line(1, steps = step(1, 0.0, 0.0), bssids = listOf(left, right)).copy(run = "file", sourceRun = "a")
        val scanB = line(1, steps = step(1, 8.0, 0.0), bssids = listOf(left)).copy(run = "file", sourceRun = "b")
        val highlighted = highlightContention(
            drawLevel(listOf(scanA, scanB), "L", MapQuery(ShowMode.SSID, ssid = "one")),
            listOf(scanA, scanB),
            -82,
            10,
            "one",
            emptySet(),
            emptySet(),
        )
        assertEquals(CONTEND_MARGIN, highlighted.samples.first { it.sourceRun == "a" }.colorName)
        assertNull(highlighted.samples.first { it.sourceRun == "b" }.colorName)
        val markA = line(1, steps = step(1, 1.0, 2.0)).copy(
            type = "mark",
            run = "file",
            sourceRun = "a",
            bssids = null,
            markBssid = "aa:aa:aa:aa:aa:01",
        )
        val markB = line(1, steps = step(1, 3.0, 4.0)).copy(
            type = "mark",
            run = "file",
            sourceRun = "b",
            bssids = null,
            markBssid = "bb:bb:bb:bb:bb:02",
        )
        val lldpA = line(2).copy(type = "lldp", location = null, sourceRun = "a", markSeq = 1, lldpChassis = "from-a")
        val lldpB = line(3).copy(type = "lldp", location = null, sourceRun = "b", markSeq = 1, lldpChassis = "from-b")
        val pins = apPins(listOf(markA, markB, lldpA, lldpB), "L", MapQuery(ShowMode.NONE))
        assertEquals("from-a", pins.first { it.sourceRun == "a" }.lldp)
        assertEquals("from-b", pins.first { it.sourceRun == "b" }.lldp)
        val rangeA = rttLine(4, 1, "aa:aa:aa:aa:aa:01", 4.0).copy(sourceRun = "a")
        val rangeB = rttLine(5, 1, "aa:aa:aa:aa:aa:01", 8.0).copy(sourceRun = "b")
        val ranged = radioEstimates(
            listOf(scanA, scanB, rangeA, rangeB),
            "L",
            MapQuery(ShowMode.STRONGEST),
            emptyList(),
            useStoredMap = true,
        ).single { it.bssid == "aa:aa:aa:aa:aa:01" }
        assertEquals(4.0, ranged.samples.first { it.sourceRun == "a" }.ranges.single().distanceM, 0.0)
        assertEquals(8.0, ranged.samples.first { it.sourceRun == "b" }.ranges.single().distanceM, 0.0)
        val estimate = RadioEstimate(
            "aa:aa:aa:aa:aa:01",
            "one",
            8.0,
            0.0,
            4.0,
            false,
            "steps",
            listOf(UsedSample(1, 8.0, 0.0, -40, emptyList(), sourceRun = "b")),
        )
        val built = buildVenue(
            listOf(scanA, scanB),
            "L",
            MapQuery(ShowMode.STRONGEST),
            listOf("one"),
            LevelDrawing(emptyList(), emptyList(), estimates = listOf(estimate)),
            0.0,
            drawn = { null },
        )
        assertEquals("b", built.map.radios.single().sourceRun)
        val raw = drawLevel(listOf(scanA, scanB), "L", MapQuery(ShowMode.NONE), useStoredMap = false)
        val stored = drawLevel(listOf(scanA, scanB), "L", MapQuery(ShowMode.NONE))
        val moved = stored.placedByFits(raw, mapOf(FrameFit("b", "steps") to Similarity(10.0, 0.0, 0.0, 1.0)))
        assertEquals(0.0, moved.samples.first { it.sourceRun == "a" }.x, 0.0)
        assertEquals(18.0, moved.samples.first { it.sourceRun == "b" }.x, 0.0)
    }

    @Test
    fun minimumSamplesHidesPinsAndEstimatesNotBlobs() {
        val many = obs("aa:aa:aa:aa:aa:01", -40, 2412, ssid = "lobby")
        val once = obs("bb:bb:bb:bb:bb:02", -42, 2412, ssid = "lobby")
        val lines = listOf(
            line(1, steps = step(1, 0.0, 0.0), bssids = listOf(once)),
            line(2, steps = step(2, 1.0, 0.0), bssids = listOf(many)),
            line(3, steps = step(3, 2.0, 0.0), bssids = listOf(many)),
            pinLine(4, 0.0, 1.0, "bb:bb:bb:bb:bb:02"),
            pinLine(5, 1.0, 1.0, "aa:aa:aa:aa:aa:01"),
        )
        val before = lines.map { it.toJson().toString() }
        val open = MapQuery(ShowMode.STRONGEST)
        assertEquals(2, drawLevel(lines, "L", open).pins.size)
        assertEquals(2, radioEstimates(listOf(lines[0], lines[1], lines[2]), "L", open, emptyList(), useStoredMap = true).size)
        val limited = open.copy(minSamples = 2)
        val drawn = drawLevel(lines, "L", limited)
        assertEquals(listOf("aa:aa:aa:aa:aa:01"), drawn.pins.map { it.bssid })
        assertTrue(drawn.samples.any { it.seq == 1 && it.blobRssi == -42 })
        val estimates = radioEstimates(listOf(lines[0], lines[1], lines[2]), "L", limited, emptyList(), useStoredMap = true)
        assertEquals(listOf("aa:aa:aa:aa:aa:01"), estimates.map { it.bssid })
        assertEquals(before, lines.map { it.toJson().toString() })
        val own = formatEstimate(
            RadioEstimate("aa:aa:aa:aa:aa:01", "lobby", 0.0, 0.0, 1.0, false, "steps", listOf(UsedSample(1, 0.0, 0.0, -40, emptyList(), sourceRun = "file"))),
            "file",
        )
        assertTrue(own.contains("Sample 1, RSSI -40 dBm."))
        assertFalse(own.contains("from"))
        val other = formatEstimate(
            RadioEstimate("aa:aa:aa:aa:aa:01", "lobby", 0.0, 0.0, 1.0, false, "steps", listOf(UsedSample(1, 0.0, 0.0, -41, emptyList(), sourceRun = "walk-b"))),
            "file",
        )
        assertTrue(other.contains("Sample 1 from walk-b, RSSI -41 dBm."))
    }

    @Test
    fun rssiOnlyRadiosAreUntestedAndNorthFramesKeepRotationAtZero() {
        val query = MapQuery(ShowMode.STRONGEST)
        val shared = obs("aa:aa:aa:aa:aa:01", -40, 2412, ssid = "lobby")
        val onlyRef = obs("bb:bb:bb:bb:bb:02", -40, 2412, ssid = "lobby")
        val onlyMov = obs("cc:cc:cc:cc:cc:03", -40, 2412, ssid = "lobby")
        val reference = listOf(
            line(1, steps = step(1, 0.0, 0.0), bssids = listOf(shared)),
            line(2, steps = step(2, 1.0, 0.0), bssids = listOf(onlyRef)),
        )
        val moving = listOf(
            line(1, steps = step(1, 40.0, 0.0), bssids = listOf(shared)),
            line(2, steps = step(2, 41.0, 0.0), bssids = listOf(onlyMov)),
        )
        val alone = ssidGroupFit(
            listOf(line(1, steps = step(1, 0.0, 0.0), bssids = listOf(shared))),
            listOf(line(1, steps = step(1, 40.0, 0.0), bssids = listOf(shared))),
            "L",
            "L",
            query,
            query,
            emptyMap(),
            Similarity.IDENTITY,
            lockScale = false,
        )
        assertEquals(1, alone.reports.single().untested)
        assertEquals(0, alone.reports.single().added)
        assertEquals(0, alone.reports.single().removed)
        assertTrue(formatGroupReport(alone.reports).contains("This set could not be tested."))
        val onlyUntested = ssidGroupFit(reference, moving, "L", "L", query, query, emptyMap(), Similarity.IDENTITY, lockScale = false)
        val report = onlyUntested.reports.single()
        assertEquals(1, report.untested)
        assertEquals(0, report.agree)
        assertEquals(0, report.moved)
        assertEquals(1, report.added)
        assertEquals(1, report.removed)
        assertFalse(report.anythingMoved)
        assertNull(onlyUntested.similarity)
        val text = formatGroupReport(listOf(SsidGroupReport("lobby", 0, 0, 0, 0, 0, 1, false)))
        assertTrue(text.contains("1 untested"))
        assertTrue(text.contains("This set could not be tested."))
        val movedText = formatGroupReport(listOf(SsidGroupReport("lobby", 0, 2, 0, 0, 0, 1, true)))
        assertTrue(movedText.contains("Something in this set moved."))
        val still = formatGroupReport(listOf(SsidGroupReport("lobby", 1, 0, 0, 0, 0, 0, false)))
        assertTrue(still.contains("Nothing in this set moved."))
        val pinnedRef = heardPin(1, 0.0, 0.0, "dd:dd:dd:dd:dd:04", "lobby") +
            heardPin(3, 0.0, 10.0, "ee:ee:ee:ee:ee:05", "lobby") +
            listOf(line(5, steps = step(5, 0.0, 0.0), bssids = listOf(shared)))
        val pinnedMov = heardPin(1, 0.0, 0.0, "dd:dd:dd:dd:dd:04", "lobby") +
            heardPin(3, 0.0, 10.0, "ee:ee:ee:ee:ee:05", "lobby") +
            listOf(line(5, steps = step(5, 40.0, 0.0), bssids = listOf(shared)))
        val mixed = ssidGroupFit(pinnedRef, pinnedMov, "L", "L", query, query, emptyMap(), Similarity.IDENTITY, lockScale = false)
        val mixedReport = mixed.reports.single()
        assertEquals(2, mixedReport.agree)
        assertEquals(1, mixedReport.untested)
        assertEquals(0, mixedReport.moved)
        assertFalse(mixedReport.anythingMoved)
        assertNotNull(mixed.similarity)
        assertEquals(0.0, mixed.similarity!!.tx, 0.05)
        assertEquals(0.0, mixed.similarity!!.radians, 1e-6)
        val turned = Similarity(radians = Math.PI / 2.0)
        val stepRef = heardPin(1, 0.0, 0.0, "aa:aa:aa:aa:aa:01", "lobby") +
            heardPin(3, 0.0, 10.0, "bb:bb:bb:bb:bb:02", "lobby")
        val stepMov = heardPin(1, 0.0, 0.0, "aa:aa:aa:aa:aa:01", "lobby") +
            heardPin(3, 10.0, 0.0, "bb:bb:bb:bb:bb:02", "lobby")
        val held = ssidGroupFit(stepRef, stepMov, "L", "L", query, query, emptyMap(), turned, lockScale = true)
        assertNotNull(held.similarity)
        assertEquals(0.0, held.similarity!!.radians, 1e-6)
        val arRef = heardAr(1, 0.0, 0.0, "aa:aa:aa:aa:aa:01", "lobby", 1) +
            heardAr(3, 0.0, 10.0, "bb:bb:bb:bb:bb:02", "lobby", 1)
        val arMov = heardAr(1, 0.0, 0.0, "aa:aa:aa:aa:aa:01", "lobby", 1) +
            heardAr(3, 10.0, 0.0, "bb:bb:bb:bb:bb:02", "lobby", 1)
        val solved = ssidGroupFit(arRef, arMov, "L", "L", query, query, emptyMap(), turned, lockScale = true)
        assertNotNull(solved.similarity)
        assertEquals(Math.PI / 2.0, solved.similarity!!.radians, 1e-5)
        val both = ssidGroupFit(
            stepRef + heardAr(5, 0.0, 10.0, "cc:cc:cc:cc:cc:03", "lobby", 1),
            heardPin(1, 0.0, 0.0, "aa:aa:aa:aa:aa:01", "lobby") +
                heardPin(3, 10.0, 0.0, "bb:bb:bb:bb:bb:02", "lobby") +
                heardAr(5, 10.0, 0.0, "cc:cc:cc:cc:cc:03", "lobby", 1),
            "L",
            "L",
            query,
            query,
            emptyMap(),
            turned,
            lockScale = true,
        )
        assertNotNull(both.similarity)
        assertEquals(Math.PI / 2.0, both.similarity!!.radians, 1e-5)
    }

    @Test
    fun northAnchoredSsidAnchorsUseTheDrawnNorthFrame() {
        val query = MapQuery(ShowMode.STRONGEST)
        val heading = Math.PI / 2.0
        val anchors = listOf(northAlignment(20, 1, heading), northAlignment(21, 2, heading))
        val moving = anchors +
            heardAr(1, 0.0, 0.0, "aa:aa:aa:aa:aa:01", "lobby", 1) +
            heardAr(3, 0.0, 10.0, "bb:bb:bb:bb:bb:02", "lobby", 1) +
            heardAr(5, 0.0, 10.0, "cc:cc:cc:cc:cc:03", "lobby", 2)
        val reference = heardPin(1, 3.0, 0.0, "aa:aa:aa:aa:aa:01", "lobby") +
            heardPin(3, -7.0, 0.0, "bb:bb:bb:bb:bb:02", "lobby") +
            heardPin(5, -10.0, 0.0, "cc:cc:cc:cc:cc:03", "lobby")
        val fitted = ssidGroupFit(
            reference,
            moving,
            "L",
            "L",
            query,
            query,
            emptyMap(),
            Similarity.IDENTITY,
            lockScale = true,
            frameFits = mapOf(FrameFit("r", "ar:1") to Similarity(tx = 3.0)),
            anchorFrame = "ar:1",
        )
        val report = fitted.reports.single()
        assertEquals(3, report.agree)
        assertEquals(0, report.moved)
        assertFalse(report.anythingMoved)
        assertNotNull(fitted.similarity)
        assertEquals(3.0, fitted.similarity!!.tx, 0.05)
        assertEquals(0.0, fitted.similarity!!.ty, 0.05)
        assertEquals(0.0, fitted.similarity!!.radians, 1e-6)
        val refDrawn = ssidGroupFit(
            anchors +
                heardAr(1, 0.0, 0.0, "aa:aa:aa:aa:aa:01", "lobby", 1) +
                heardAr(3, 0.0, 10.0, "bb:bb:bb:bb:bb:02", "lobby", 1) +
                heardAr(5, 0.0, 10.0, "cc:cc:cc:cc:cc:03", "side", 2),
            heardPin(1, 3.0, 0.0, "aa:aa:aa:aa:aa:01", "lobby") +
                heardPin(3, -7.0, 0.0, "bb:bb:bb:bb:bb:02", "lobby") +
                heardPin(5, -10.0, 0.0, "cc:cc:cc:cc:cc:03", "side"),
            "L",
            "L",
            query,
            query,
            emptyMap(),
            Similarity.IDENTITY,
            lockScale = true,
            referenceFits = mapOf(FrameFit("r", "ar:1") to Similarity(tx = 3.0)),
        )
        val lobby = refDrawn.reports.single { it.ssid == "lobby" }
        val side = refDrawn.reports.single { it.ssid == "side" }
        assertEquals(2, lobby.agree)
        assertEquals(0, lobby.moved)
        assertEquals(1, side.agree)
        assertEquals(0, side.moved)
    }

    @Test
    fun venueScreenPointUsesTheRawPoseTheMapDraws() {
        val heading = Math.PI / 2.0
        val scan = heardAr(1, 0.0, 10.0, "aa:aa:aa:aa:aa:01", "lobby", 1).first()
        val lines = listOf(northAlignment(9, 1, heading), scan)
        val venue = posedScreenPoint(
            scan,
            lines,
            Similarity(tx = 3.0, radians = Math.PI / 2.0),
            emptyMap(),
            99.0 to 99.0,
        )
        assertNotNull(venue)
        assertEquals(-7.0, venue!!.first, 1e-6)
        assertEquals(0.0, venue.second, 1e-6)
        val hand = posedScreenPoint(
            scan,
            lines,
            null,
            mapOf(FrameFit("r", "ar:1") to Similarity(tx = 3.0)),
            99.0 to 99.0,
        )
        assertNotNull(hand)
        assertEquals(-7.0, hand!!.first, 1e-6)
        assertEquals(0.0, hand.second, 1e-6)
        val missing = posedScreenPoint(
            scan,
            lines,
            null,
            mapOf(FrameFit("r", "ar:2") to Similarity(tx = 3.0)),
            99.0 to 99.0,
        )
        assertNotNull(missing)
        assertEquals(-10.0, missing!!.first, 1e-6)
        assertEquals(0.0, missing.second, 1e-6)
        val stored = posedScreenPoint(scan, lines, null, emptyMap(), 99.0 to 99.0)
        assertNotNull(stored)
        assertEquals(99.0, stored!!.first, 0.0)
        assertEquals(99.0, stored.second, 0.0)
        val steps = line(4, steps = step(4, 0.0, 10.0))
        val stepped = posedScreenPoint(steps, listOf(steps), Similarity(tx = 3.0), emptyMap(), 99.0 to 99.0)
        assertNotNull(stepped)
        assertEquals(3.0, stepped!!.first, 1e-6)
        assertEquals(10.0, stepped.second, 1e-6)
    }

    @Test
    fun coverageUsesStoredSignalAndHalfTheSpacing() {
        assertEquals(0xC0E53935.toInt(), coverageColor(-90))
        assertEquals(0xC0E53935.toInt(), coverageColor(-80))
        assertEquals(0xC0FDD835.toInt(), coverageColor(-55))
        assertEquals(0xC000E5FF.toInt(), coverageColor(-30))
        assertEquals(0xC000E5FF.toInt(), coverageColor(-10))
        assertEquals(4.0, diskRadiusM(8.0).toDouble(), 0.0)
        assertEquals(6.0, diskRadiusM(12.0).toDouble(), 0.0)
        val scan = line(
            1,
            ar = tracking(1, 1.0, 9.0, -3.0),
            bssids = listOf(
                obs("aa:aa:aa:aa:aa:01", -70, 2412, ssid = "lobby"),
                obs("aa:aa:aa:aa:aa:02", -40, 5180, ssid = "lobby"),
                obs("bb:bb:bb:bb:bb:03", -20, 5180, ssid = "other"),
            ),
        )
        val all = drawLevel(listOf(scan), "L", coverageQuery(ShowMode.ALL, null, null, null))
        assertEquals(-20, all.samples[0].blobRssi)
        val five = drawLevel(listOf(scan), "L", coverageQuery(ShowMode.BAND, null, null, "5"))
        assertEquals(-20, five.samples[0].blobRssi)
        val two = drawLevel(listOf(scan), "L", coverageQuery(ShowMode.BAND, null, null, "2.4"))
        assertEquals(-70, two.samples[0].blobRssi)
        val empty = coverageQuery(ShowMode.SSID, null, null, null)
        assertEquals(ShowMode.ALL, empty.mode)
        assertEquals(ShowMode.NONE, coverageQuery(ShowMode.NONE, null, null, null).mode)
        assertEquals("", scanClockLabel(ScanClock(ScanPhase.IDLE, 0L), 0L))
        assertEquals(S("Scan running"), scanClockLabel(ScanClock(ScanPhase.RUNNING, 0L), 0L))
        assertEquals(S("Next scan in %1\$d s", 3), scanClockLabel(ScanClock(ScanPhase.PAUSING, 2500L), 0L))
    }

    @Test
    fun aSavedFloorKeepsPriorEntriesAndPrivateBleDoesNotMatch() {
        assertTrue(bleAddressStable("40:00:00:00:00:01"))
        assertTrue(bleAddressStable("00:11:22:33:44:55"))
        assertFalse(bleAddressStable("42:00:00:00:00:01"))
        assertTrue(bleAddressStable("c0:11:22:33:44:55"))
        assertTrue(bleAddressStable("80:11:22:33:44:55"))
        val random = VenueEntry(
            id = "ble-a",
            mapId = "L",
            x = 0.0,
            y = 0.0,
            sigmaH = 1.0,
            kind = "measured",
            ble = "42:00:00:00:00:01",
        )
        assertEquals("id:ble-a", venueMatchKey(random))
        assertEquals("ble:00:11:22:33:44:55", venueMatchKey(random.copy(ble = "00:11:22:33:44:55")))
        val planned = VenueEntry(
            id = "plan",
            mapId = "L",
            x = 1.0,
            y = 1.0,
            sigmaH = 1.0,
            kind = "planned",
            bssid = "aa:aa:aa:aa:aa:01",
        )
        val prior = VenueEntry(
            id = "old",
            mapId = "L",
            x = 0.0,
            y = 0.0,
            sigmaH = 2.0,
            kind = "measured",
            bssid = "bb:bb:bb:bb:bb:02",
            observations = listOf(VenueObservation(0.0, 0.0, null, 2.0, null, 1L, "old")),
        )
        val again = prior.copy(
            id = "new",
            x = 5.0,
            sigmaH = 1.0,
            observations = listOf(VenueObservation(5.0, 0.0, null, 1.0, null, 2L, "new")),
        )
        val other = prior.copy(id = "other", bssid = "cc:cc:cc:cc:cc:03", x = 9.0, sigmaH = 3.0)
        val existing = VenueMap(
            listOf("hall"),
            listOf(VenueRadio("dd:dd:dd:dd:dd:04", listOf("dd:dd:dd:dd:dd:04"), emptyList(), 0.0, 0.0, 0.0, false, "", placed = false)),
            emptyList(),
            listOf(VenueBle("80:11:22:33:44:55", 1.0, 2.0)),
            listOf(planned, prior, other),
        )
        val built = VenueMap(listOf("hall"), emptyList(), emptyList(), entries = listOf(again))
        val merged = mergeVenueFloors(existing, built, "L", 0.3)
        assertTrue(merged.entries.any { it.kind == "planned" && it.id == "plan" })
        assertTrue(merged.entries.any { it.id == "other" })
        val kept = merged.entries.single { it.bssid == "bb:bb:bb:bb:bb:02" && it.kind == "measured" }
        assertEquals(2, kept.observations.size)
        assertEquals(5.0, kept.x, 0.0)
        val ontoReal = mergeVenueFloors(
            existing.copy(entries = listOf(prior)),
            VenueMap(
                emptyList(),
                emptyList(),
                emptyList(),
                entries = listOf(prior.copy(id = "plan2", kind = "planned", x = 9.0, sigmaH = 1.0, observations = emptyList())),
            ),
            "L",
            0.3,
        )
        assertEquals("measured", ontoReal.entries.single().kind)
        assertEquals(0.0, ontoReal.entries.single().x, 0.0)
        val pair = listOf(prior, prior.copy(id = "second", x = 4.0, sigmaH = 3.0))
        val duplicate = mergeVenueFloors(
            existing.copy(entries = pair),
            VenueMap(emptyList(), emptyList(), emptyList()),
            "L",
            0.3,
        )
        assertEquals(2, duplicate.entries.size)
        assertTrue(duplicate.duplicate)
        val stored = VenueMap(
            listOf("hall"),
            existing.radios,
            emptyList(),
            existing.ble,
            listOf(prior),
        )
        val text = stored.toJson().toString()
        assertTrue(text.contains("\"entries\""))
        assertTrue(text.contains("\"ble\""))
        assertTrue(text.contains("80:11:22:33:44:55"))
        assertFalse(text.contains("\"estimate\""))
        val parsed = VenueMap.parse(text)
        assertEquals("80:11:22:33:44:55", parsed.ble.single().address)
        assertTrue(parsed.radios.any { !it.placed && it.bssid == "dd:dd:dd:dd:dd:04" })
        assertEquals(1, parsed.entries.size)
    }

    private fun northAlignment(seq: Int, generation: Int, heading: Double): RecordedLine {
        return line(seq).copy(
            type = "segment",
            bssids = null,
            location = null,
            segmentId = generation,
            segmentEntries = listOf(
                SegmentEntry(kind = "gps"),
                SegmentEntry(kind = "direction", heading = heading, azimuth = heading),
            ),
        )
    }

    private fun step(seq: Int, x: Double, y: Double) = StepSample(seq.toLong(), null, 0.7, x, y)

    private fun pinLine(seq: Int, x: Double, y: Double, bssid: String): RecordedLine {
        return line(seq, steps = step(seq, x, y)).copy(type = "mark", bssids = null, markBssid = bssid)
    }

    private fun heardPin(seq: Int, x: Double, y: Double, bssid: String, ssid: String): List<RecordedLine> {
        return listOf(
            line(seq, steps = step(seq, x, y), bssids = listOf(obs(bssid, -40, 2412, ssid = ssid))),
            pinLine(seq + 1, x, y, bssid),
        )
    }

    private fun heardAr(seq: Int, x: Double, y: Double, bssid: String, ssid: String, generation: Int): List<RecordedLine> {
        val ar = tracking(generation, x, 0.0, -y)
        return listOf(
            line(seq, ar = ar, bssids = listOf(obs(bssid, -40, 2412, ssid = ssid))),
            line(seq + 1, ar = ar).copy(type = "mark", bssids = null, markBssid = bssid),
        )
    }

    @Test
    fun aReloadedRangeCodeKeepsTheFilledDistance() {
        val strong = obs("aa:aa:aa:aa:aa:01", -40, 2412, ssid = "lobby")
        val left = line(1, steps = step(1, 0.0, 0.0), bssids = listOf(strong))
        val right = line(2, steps = step(2, 10.0, 0.0), bssids = listOf(strong))
        val query = MapQuery(ShowMode.STRONGEST)
        val rangeLeft = rttLine(3, 1, "aa:aa:aa:aa:aa:01", 5.0).copy(rtt = RttFix(status = "1", distanceM = 5.0))
        val rangeRight = rttLine(4, 2, "aa:aa:aa:aa:aa:01", 5.0).copy(rtt = RttFix(status = "1", distanceM = 5.0))
        val ranged = radioEstimates(listOf(left, right, rangeLeft, rangeRight), "L", query, emptyList(), useStoredMap = true).single()
        assertFalse(ranged.rssiOnly)
        assertEquals(5.0, ranged.samples.first().ranges.single().distanceM, 0.0)
        val onScan = line(
            1,
            steps = step(1, 0.0, 0.0),
            bssids = listOf(strong.copy(rtt = RttFix(status = "1", distanceM = 4.0))),
        )
        val fromBlank = radioEstimates(listOf(onScan), "L", query, emptyList(), useStoredMap = true).single()
        assertEquals(4.0, fromBlank.samples.single().ranges.single().distanceM, 0.0)
        val attempted = line(
            1,
            steps = step(1, 0.0, 0.0),
            bssids = listOf(strong.copy(rtt = RttFix(status = "2"))),
        )
        val dropped = radioEstimates(listOf(attempted), "L", query, emptyList(), useStoredMap = true).single()
        assertTrue(dropped.samples.single().ranges.isEmpty())
        val coded = line(1, bssids = listOf(strong.copy(rtt = RttFix(status = "1", distanceM = 4.0))))
        val book = PlaceBook()
        book.note(listOf(coded))
        assertFalse(book.canFast(listOf(coded), emptyMap()))
        val missed = line(1, bssids = listOf(strong.copy(rtt = RttFix(status = "2"))))
        val open = PlaceBook()
        open.note(listOf(missed))
        assertTrue(open.canFast(listOf(missed), emptyMap()))
    }

    private fun rttLine(seq: Int, scanSeq: Int, bssid: String, distance: Double): RecordedLine {
        return line(seq).copy(
            type = "rtt",
            bssids = null,
            scanSeq = scanSeq,
            rttBssid = bssid,
            rtt = RttFix(status = "success", distanceM = distance),
        )
    }

    private fun tracking(generation: Int, tx: Double, ty: Double, tz: Double) =
        ArFix("TRACKING", generation, ArPose(tx, ty, tz, 0.0, 0.0, 0.0, 1.0))

    private fun obs(
        bssid: String,
        rssi: Int,
        freq: Int,
        ssid: String? = "lobby",
        width: String? = "20",
        standard: String? = "11n",
        center0: Int? = null,
        center1: Int? = null,
        mbssid: List<MbssidProfile>? = null,
        mld: String? = null,
    ) = BssidObs(
        bssid,
        rssi,
        freq,
        1L,
        ssid = ssid,
        channelWidth = width,
        centerFreq0Mhz = center0,
        centerFreq1Mhz = center1,
        standard = standard,
        mbssid = mbssid,
        mld = mld,
    )

    private fun line(
        seq: Int,
        level: String = "L",
        ar: ArFix? = null,
        steps: StepSample? = null,
        bssids: List<BssidObs>? = null,
    ): RecordedLine {
        val good = when {
            ar?.tracking == "TRACKING" -> "arcore"
            steps != null -> "steps"
            else -> null
        }
        val location = if (ar == null && steps == null) {
            null
        } else {
            LocationSnapshot(arcore = ar, steps = steps, goodSource = good, stepDriftM = 0.0)
        }
        return RecordedLine(
            seq = seq,
            type = "scan",
            device = "d",
            run = "r",
            level = level,
            clocks = Clocks(1_000L + seq, 1_000L + seq),
            bssids = bssids,
            location = location,
        )
    }

    @Test
    fun venueJsonParsingAndSerializingAnchors() {
        val jsonStr = """
        {
          "id": "venue-1",
          "level": "L",
          "name": "Test Venue",
          "saved_ms": 1700000000000,
          "source": "walk",
          "ssids": ["Office"],
          "radios": [],
          "gps": [],
          "ble": [],
          "anchors": [
            { "id": "anc1", "name": "Door Tag", "nfc": "04:a1:2b:3c", "x": 12.0, "y": 34.0, "radius_m": 0.5, "kind": "surveyed" }
          ],
          "nfc": [
            { "uid": "04:11:22:33", "name": "Printer Tag", "x": 15.0, "y": 25.0 }
          ],
          "qr": [
            { "content": "conf-room-a", "name": "Conf Room A", "x": 20.0, "y": 30.0 }
          ]
        }
        """.trimIndent()
        val parsed = VenueMap.parse(jsonStr)
        assertEquals(3, parsed.anchors.size)
        val anc1 = parsed.anchors.first { it.id == "anc1" }
        assertEquals("04:a1:2b:3c", anc1.nfc)
        assertEquals(12.0, anc1.x, 0.001)
        assertEquals(34.0, anc1.y, 0.001)
        assertEquals("surveyed", anc1.kind)

        val nfc1 = parsed.anchors.first { it.nfc == "04:11:22:33" }
        assertEquals(15.0, nfc1.x, 0.001)
        assertEquals(25.0, nfc1.y, 0.001)

        val qr1 = parsed.anchors.first { it.qr == "conf-room-a" }
        assertEquals(20.0, qr1.x, 0.001)
        assertEquals(30.0, qr1.y, 0.001)

        val serialized = parsed.toJson()
        assertTrue(serialized.has("anchors"))
        val reloaded = VenueMap.parse(serialized.toString())
        assertEquals(3, reloaded.anchors.size)
    }

    @Test
    fun buildVenueExportsNfcAndQrMarksAsMeasuredAnchors() {
        val nfcMark = RecordedLine(
            seq = 1,
            type = "mark",
            device = "d",
            run = "r",
            level = "L",
            clocks = Clocks(1000L, 1000L),
            markLabel = "desk-tag",
            markSource = "nfc",
            nfcUid = "04:aa:bb:cc",
            location = LocationSnapshot(steps = step(1, 10.0, 20.0), goodSource = "steps", stepDriftM = 0.0),
        )
        val qrMark = RecordedLine(
            seq = 2,
            type = "mark",
            device = "d",
            run = "r",
            level = "L",
            clocks = Clocks(2000L, 2000L),
            markLabel = "room-qr-42",
            markSource = "qr",
            location = LocationSnapshot(steps = step(2, 30.0, 40.0), goodSource = "steps", stepDriftM = 0.0),
        )
        val lines = listOf(nfcMark, qrMark)
        val built = buildVenue(lines, "L", strong(), listOf("Office"), pictureOf(lines), 15.0, drawn = { line ->
            val steps = line.location?.steps ?: return@buildVenue null
            steps.x to steps.y
        })
        val anchors = built.map.anchors
        assertEquals(2, anchors.size)
        val nfcAnc = anchors.first { it.nfc == "04:aa:bb:cc" }
        assertEquals("measured", nfcAnc.kind)
        assertEquals(10.0, nfcAnc.x, 0.01)
        assertEquals(20.0, nfcAnc.y, 0.01)
        assertEquals("desk-tag", nfcAnc.name)

        val qrAnc = anchors.first { it.qr == "room-qr-42" }
        assertEquals("measured", qrAnc.kind)
        assertEquals(30.0, qrAnc.x, 0.01)
        assertEquals(40.0, qrAnc.y, 0.01)
        assertEquals("room-qr-42", qrAnc.name)

        // Disagreeing NFC marks past PIN_AGREE_M (2.0m) are omitted
        val nfcMarkDisagree = RecordedLine(
            seq = 3,
            type = "mark",
            device = "d",
            run = "r",
            level = "L",
            clocks = Clocks(3000L, 3000L),
            markLabel = "desk-tag",
            markSource = "nfc",
            nfcUid = "04:aa:bb:cc",
            location = LocationSnapshot(steps = step(3, 15.0, 20.0), goodSource = "steps", stepDriftM = 0.0),
        )
        val builtDisagree = buildVenue(listOf(nfcMark, nfcMarkDisagree), "L", strong(), listOf("Office"), pictureOf(lines), 15.0, drawn = { line ->
            val steps = line.location?.steps ?: return@buildVenue null
            steps.x to steps.y
        })
        assertTrue(builtDisagree.map.anchors.none { it.nfc == "04:aa:bb:cc" })
    }

    @Test
    fun keepUnplacedAnchorsPreservesSurveyedAndUnplaced() {
        val existingSurveyed = VenueAnchor(
            id = "anc_survey",
            name = "Surveyed Tag",
            mapId = "L",
            x = 1.0,
            y = 2.0,
            radiusM = 0.1,
            kind = "surveyed",
            nfc = "04:12:34:56",
            qr = "",
            placed = true,
            estimate = false,
        )
        val existingUnplaced = VenueAnchor(
            id = "anc_unplaced",
            name = "Unplaced QR",
            mapId = "L",
            x = Double.NaN,
            y = Double.NaN,
            radiusM = 0.5,
            kind = "",
            nfc = "",
            qr = "qr-storage",
            placed = false,
            estimate = false,
        )
        val baseMap = VenueMap.empty().copy(anchors = listOf(existingSurveyed, existingUnplaced))

        // Incoming build measured anchor with same NFC UID
        val newMeasured = VenueAnchor(
            id = "anc_measured",
            name = "Walk Measured Tag",
            mapId = "L",
            x = 1.5,
            y = 2.5,
            radiusM = 1.0,
            kind = "measured",
            nfc = "04:12:34:56",
            qr = "",
            placed = true,
            estimate = false,
        )
        val builtMap = VenueMap.empty().copy(anchors = listOf(newMeasured))

        val merged = keepUnplacedAnchors(builtMap, baseMap)
        // Surveyed tag must outrank measured tag, and unplaced QR must be preserved
        assertEquals(2, merged.anchors.size)
        val keptSurveyed = merged.anchors.first { it.nfc == "04:12:34:56" }
        assertEquals("surveyed", keptSurveyed.kind)
        assertEquals(1.0, keptSurveyed.x, 0.001)
        assertEquals(2.0, keptSurveyed.y, 0.001)

        val keptUnplaced = merged.anchors.first { it.qr == "qr-storage" }
        assertFalse(keptUnplaced.placed)
    }

    @Test
    fun venueFitWithAnchorTags() {
        val query = strong()
        val anchor1 = VenueAnchor(
            id = "tag1", name = "Tag 1", mapId = "L", x = 0.0, y = 0.0, radiusM = 0.5,
            kind = "surveyed", nfc = "04:01:02:03", qr = "", placed = true, estimate = false,
        )
        val anchor2 = VenueAnchor(
            id = "qr2", name = "QR 2", mapId = "L", x = 10.0, y = 0.0, radiusM = 0.5,
            kind = "surveyed", nfc = "", qr = "qr-gate-2", placed = true, estimate = false,
        )
        val venue = VenueMap.empty().copy(anchors = listOf(anchor1, anchor2))

        // Mark lines in walk shifted by (+5.0, +2.0)
        val walkMarks = listOf(
            RecordedLine(
                seq = 1, type = "mark", device = "d", run = "r", level = "L", clocks = Clocks(1000L, 1000L),
                markLabel = "Tag 1", markSource = "nfc", nfcUid = "04:01:02:03",
                location = LocationSnapshot(steps = step(1, 5.0, 2.0), goodSource = "steps", stepDriftM = 0.0),
            ),
            RecordedLine(
                seq = 2, type = "mark", device = "d", run = "r", level = "L", clocks = Clocks(2000L, 2000L),
                markLabel = "qr-gate-2", markSource = "qr",
                location = LocationSnapshot(steps = step(2, 15.0, 2.0), goodSource = "steps", stepDriftM = 0.0),
            ),
        )
        val fit = venueFit(venue, walkMarks, "L", query, 15.0)
        assertNotNull(fit)
        assertEquals(-5.0, fit!!.tx, 0.05)
        assertEquals(-2.0, fit.ty, 0.05)
    }

    private fun repoFile(name: String): File {
        var dir = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (true) {
            val candidate = File(dir, name)
            if (candidate.isFile) return candidate
            dir = dir.parentFile ?: return File(name)
        }
    }
}
