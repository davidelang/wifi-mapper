package com.davidlang.wifimapper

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
        assertNull(channelOfMhz(2413))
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
            ar = tracking(1, 1.0, 9.0, 3.0),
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
    fun arcorePointUsesTxTz() {
        val scan = line(1, ar = tracking(4, 2.5, 8.0, -1.5), steps = StepSample(1L, 0.0, 0.7, 4.0, 6.0))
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
            ar = tracking(1, 1.0, 9.0, 2.0),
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
        assertEquals(listOf(listOf(0), listOf(1), listOf(2)), drawing.paths)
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
        assertEquals(listOf(listOf(0, 1)), drawing.paths)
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
            ar = tracking(1, 1.25, 8.0, -2.5),
            steps = StepSample(1L, 0.0, 0.7, 4.5, 6.5),
        ).copy(mapX = 11.25, mapY = -5.5)
        val drawing = drawLevel(listOf(scan), "L", MapQuery(ShowMode.NONE))
        assertEquals(11.25, drawing.samples[0].x, 0.0)
        assertEquals(-5.5, drawing.samples[0].y, 0.0)
        assertEquals(1.25, scan.location!!.arcore!!.pose.tx, 0.0)
        assertEquals(-2.5, scan.location!!.arcore!!.pose.tz, 0.0)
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
        val mark = line(2, ar = tracking(1, 1.0, 0.0, 2.0)).copy(
            type = "mark",
            bssids = null,
            markBssid = "aa:aa:aa:aa:aa:01",
            lldpChassis = "chassis-1",
        )
        val scanB = line(3, ar = tracking(1, 3.0, 0.0, 4.0), bssids = listOf(obs("aa:aa:aa:aa:aa:01", -50, 2412)))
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
        assertEquals(listOf(listOf(0, 1, 2)), drawing.paths)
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

    private fun tracking(generation: Int, tx: Double, ty: Double, tz: Double) =
        ArFix("TRACKING", generation, ArPose(tx, ty, tz, 0.0, 0.0, 0.0, 1.0))

    private fun obs(
        bssid: String,
        rssi: Int,
        freq: Int,
        ssid: String? = "lobby",
        width: String? = "20",
        standard: String? = "11n",
    ) = BssidObs(bssid, rssi, freq, 1L, ssid = ssid, channelWidth = width, standard = standard)

    private fun line(
        seq: Int,
        level: String = "L",
        ar: ArFix? = null,
        steps: StepSample? = null,
        bssids: List<BssidObs>? = null,
    ): RecordedLine {
        val location = if (ar == null && steps == null) null else LocationSnapshot(arcore = ar, steps = steps)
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
}
