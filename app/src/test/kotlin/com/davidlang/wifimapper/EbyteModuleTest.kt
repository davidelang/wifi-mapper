package com.davidlang.wifimapper

import com.davidlang.walkformat.Engine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.charset.Charset

class EbyteModuleTest {
    @Test
    fun aParsedLineKeepsTheCentimetresTheModuleSent() {
        val line = parseModuleLine("P0,0200,885cm,2dB")!!
        assertEquals("ebyte:0002", line.address)
        assertEquals(885, line.distanceCm)
        assertEquals(885 / 100.0, line.distanceM!!, 0.0)
        assertEquals(2, line.db)
        assertEquals(0, line.slot)
        assertEquals("base", line.role)
        assertEquals("ok", line.qual)
        val tag = parseModuleLine("P,0100,900cm")!!
        assertEquals("ebyte:0001", tag.address)
        assertEquals(900, tag.distanceCm)
        assertEquals(9.0, tag.distanceM!!, 0.0)
        assertEquals("tag", tag.role)
        assertNull(tag.slot)
        val negative = parseModuleLine("P0,0200,885cm,-2dB")!!
        assertEquals(-2, negative.db)
        val zero = parseModuleLine("P0,0200,0cm,0dB")!!
        assertEquals("zero", zero.qual)
        assertEquals(0, zero.distanceCm)
        val spliced = parseModuleLine("P0,02P0,0200,905cm,-2dB")!!
        assertEquals("unparsed", spliced.qual)
        assertNull(spliced.distanceCm)
        assertEquals("P0,02P0,0200,905cm,-2dB", spliced.raw)
        assertNull(parseModuleLine("AT_MODE"))
        assertNull(parseModuleLine("+OK"))
        assertNull(parseModuleLine("+ERROR 2"))
        assertNull(parseModuleLine("VERSION:7530-0-11"))
        assertNull(parseModuleLine("ROLE:1"))
        assertNull(parseModuleLine("DST_ADDR1:0002"))
        assertNull(parseModuleLine("RESPONDER_NUM:5"))
        assertNull(parseModuleLine("INTV:80"))
    }

    @Test
    fun aKnownSerialSkipsReplugAndAnUnknownSerialDoesNot() {
        val gate = ModuleGate(setOf("ABC"))
        assertTrue(gate.onAttach("ABC"))
        assertFalse(gate.onAttach("NEW"))
        assertFalse(gate.onAttach("NEW"))
        gate.onDetach("NEW")
        assertTrue(gate.onAttach("NEW"))
        assertTrue(gate.knownSerials().contains("NEW"))
        assertFalse(gate.onAttach(""))
    }

    @Test
    fun theHandshakeStillRuns() {
        val port = ScriptPort(listOf("AT_MODE", "VERSION:7530-0-11", "+OK"))
        val session = ModuleSession(port, {}, nowMs = { 0L })
        assertTrue(session.handshake(0L))
        assertEquals(listOf("+++", "AT+VERSION", "AT+EXIT"), port.sent)
    }

    @Test
    fun linesSplitAcrossReadsKeepTheirOwnTimeAndTheFirstSecondIsBuffered() {
        val got = ArrayList<ModuleRange>()
        var now = 100L
        val session = ModuleSession(ScriptPort(emptyList()), { got += it }, nowMs = { now })
        session.accept("P0,02".toByteArray(LATIN), 0L)
        assertTrue(got.isEmpty())
        session.accept("00,885cm,2dB\r\nP0,0300,100cm,1dB\n".toByteArray(LATIN), 0L)
        assertEquals(2, got.size)
        assertEquals(885, got[0].distanceCm)
        assertEquals(true, got[0].buffered)
        assertEquals("ebyte:0003", got[1].address)
        now = 1_500L
        session.accept("P0,0200,886cm,2dB\n".toByteArray(LATIN), 0L)
        assertEquals(886, got[2].distanceCm)
        assertNull(got[2].buffered)
    }

    @Test
    fun seventeenSamplesStaySeparateAndTheScanKeepsOnePosition() {
        val root = TestTemp.create("position-records")
        try {
            val recorder = WalkRecorder(DirectoryRuns(File(root, "runs")), LevelCatalog(File(root, "levels.json")), "d")
            val level = recorder.createLevel(null)
            recorder.start(level, RunInfo(stepDriftM = 10.0), Clocks(1, 1_000L))
            recorder.addGpsFix(
                Clocks(10, 10_000L),
                LocationSnapshot(gps = Fix(37.0, -122.0, accuracyM = 3.0, timeMs = 10)),
            )
            recorder.addGpsFix(
                Clocks(11, 11_000L),
                LocationSnapshot(
                    gps = Fix(37.1, -122.1, accuracyM = 4.0, timeMs = 11),
                    arcore = ArFix("TRACKING", 1, ArPose(9.0, 0.0, 9.0, 0.0, 0.0, 0.0, 1.0)),
                ),
            )
            repeat(3) { i ->
                recorder.addPosition(
                    Clocks(20L + i, 20_000L + i),
                    LocationSnapshot(
                        arcore = ArFix("TRACKING", 1, ArPose(i.toDouble(), 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)),
                        goodSource = "arcore",
                    ),
                )
            }
            repeat(5) { i ->
                recorder.addUwb(Clocks(30L + i, 30_000L + i), UwbSighting(address = "peer-$i", distanceM = 1.0 + i))
            }
            val pose = LocationSnapshot(
                arcore = ArFix("TRACKING", 1, ArPose(1.0, 0.0, 2.0, 0.0, 0.0, 0.0, 1.0)),
                goodSource = "arcore",
            )
            recorder.stageScan(Clocks(100, 100_000L), emptyList(), pose)
            repeat(3) { i ->
                val cm = 885 + i
                recorder.addModuleRange(Clocks(100L + i, 100_000L + i), parseModuleLine("P0,0200,${cm}cm,2dB")!!)
            }
            recorder.commitStaged()
            repeat(4) { i ->
                val cm = 890 + i
                recorder.addModuleRange(Clocks(200L + i, 200_000L + i), parseModuleLine("P0,0300,${cm}cm,1dB")!!)
            }
            val lines = recorder.recordedLines()
            val track = lines.filter {
                it.type == "position" || it.type == "gps" || it.type == "uwb" || it.type == "uwb_range"
            }
            assertEquals(17, track.size)
            assertEquals(2, lines.count { it.type == "gps" })
            assertEquals(3, lines.count { it.type == "position" })
            for (line in track) {
                var samples = 0
                if (line.location?.gps != null) samples += 1
                if (line.location?.arcore != null) samples += 1
                if (line.type == "uwb") samples += 1
                if (line.type == "uwb_range") samples += 1
                assertEquals(1, samples)
            }
            assertTrue(lines.filter { it.type == "gps" }.all { it.location?.arcore == null && it.location?.steps == null })
            assertTrue(lines.filter { it.type == "position" }.all { it.location?.gps == null })
            val ranges = lines.filter { it.type == "uwb_range" }
            assertEquals(7, ranges.size)
            assertEquals(listOf(100_000L, 100_001L, 100_002L, 200_000L, 200_001L, 200_002L, 200_003L), ranges.map { it.clocks.monoUs })
            assertEquals(885, ranges[0].moduleRange!!.distanceCm)
            assertEquals(885 / 100.0, ranges[0].moduleRange!!.distanceM!!, 0.0)
            assertEquals(893, ranges.last().moduleRange!!.distanceCm)
            val scan = lines.last { it.type == "scan" }
            assertEquals("arcore", scan.location!!.goodSource)
            assertTrue(scan.location!!.uwb.isNullOrEmpty())
            assertNull(scan.moduleRange)
            assertEquals(5, lines.count { it.type == "uwb" })
            recorder.close()
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun theTickDoesNotStoreAGpsFixWithAnArcorePose() {
        val pose = ArPose(1.0, 0.0, 2.0, 0.0, 0.0, 0.0, 1.0)
        val fix = Fix(37.0, -122.0, accuracyM = 3.0, timeMs = 10)
        val ar = ArFix("TRACKING", 1, pose)
        val steps = StepSample(4L, 0.0, 0.75, 1.0, 2.0)
        val both = LocationSnapshot(gps = fix, arcore = ar, steps = steps)
        val gps = gpsTrackSnapshot(fix, both)
        assertEquals(37.0, gps.gps!!.lat, 0.0)
        assertNull(gps.arcore)
        assertNull(gps.steps)
        val camera = arTrackSnapshot(ar, both)
        assertNull(camera.gps)
        assertEquals("TRACKING", camera.arcore!!.tracking)
        assertEquals(4L, camera.steps!!.raw)
        assertNull(positionTickRecord(both))
        val stepsOnly = positionTickRecord(LocationSnapshot(gps = fix, steps = steps))
        assertNotNull(stepsOnly)
        assertNull(stepsOnly!!.gps)
        assertNull(stepsOnly.arcore)
        assertEquals(4L, stepsOnly.steps!!.raw)
        assertNull(positionTickRecord(both.copy(steps = null)))
        assertNull(positionTickRecord(LocationSnapshot(gps = fix, arcore = ar)))
    }

    @Test
    fun aGpsFixDuringAStopStillAveragesTheScan() {
        val root = TestTemp.create("gps-stop-mean")
        try {
            val recorder = WalkRecorder(DirectoryRuns(File(root, "runs")), LevelCatalog(File(root, "levels.json")), "d")
            val level = recorder.createLevel(null)
            recorder.start(level, RunInfo(stepDriftM = 10.0), Clocks(1, 1_000L))
            val still = StepSample(1L, 0.0, 0.7, 1.0, 2.0)
            val here = Fix(lat = 37.0, lon = -122.0, accuracyM = 4.0, timeMs = 1_000L)
            val again = Fix(lat = 37.0, lon = -122.0, accuracyM = 4.0, timeMs = 2_000L)
            recorder.addPosition(Clocks(1_000L, 1_000_000L), LocationSnapshot(steps = still))
            recorder.addGpsFix(Clocks(1_100L, 1_100_000L), LocationSnapshot(gps = here))
            recorder.addPosition(Clocks(2_000L, 2_000_000L), LocationSnapshot(steps = still))
            recorder.addGpsFix(Clocks(2_100L, 2_100_000L), LocationSnapshot(gps = again))
            val far = Fix(lat = 37.0, lon = -122.0 + 0.01, accuracyM = 4.0, timeMs = 3_000L)
            recorder.stageScan(
                Clocks(3_000L, 3_000_000L),
                listOf(BssidObs("aa:aa:aa:aa:aa:11", -40, 2412, 1L)),
                LocationSnapshot(gps = far, steps = still),
            )
            val seq = recorder.commitStaged()
            val scan = recorder.recordedLines().first { it.seq == seq }
            assertEquals(2, scan.stopN)
            assertEquals(0.0, scan.location!!.gpsEastM!!, 0.05)
            assertEquals(0.0, scan.location!!.gpsNorthM!!, 0.05)
            assertTrue(scan.location!!.uwb.isNullOrEmpty())
            recorder.close()
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun phoneUwbAndScanWifiBothStayInTheLiveAnchor() {
        val wifi = BssidObs(
            "aa:aa:aa:aa:aa:01",
            -40,
            2412,
            1L,
            rtt = RttFix(status = "success", distanceM = 2.0, distanceStddevM = 0.25),
        )
        val sight = UwbSighting(address = "peer-1", distanceM = 3.0)
        val first = TestTemp.create("anchor-uwb-then-scan")
        val second = TestTemp.create("anchor-scan-then-uwb")
        try {
            val uwbThenScan = anchoredRecorder(first)
            uwbThenScan.addUwb(Clocks(2, 2_000L), sight)
            assertTrue(offerHas(uwbThenScan.lastAnchorOffer, 4.0, 0.0, 3.0))
            assertFalse(offerHas(uwbThenScan.lastAnchorOffer, 0.0, 0.0, 2.0))
            uwbThenScan.stageScan(Clocks(3, 3_000L), listOf(wifi), LocationSnapshot())
            uwbThenScan.commitStaged()
            assertTrue(offerHas(uwbThenScan.lastAnchorOffer, 4.0, 0.0, 3.0))
            assertTrue(offerHas(uwbThenScan.lastAnchorOffer, 0.0, 0.0, 2.0))
            val afterUwb = uwbThenScan.recordedLines().last { it.type == "scan" }
            assertTrue(afterUwb.location!!.uwb.isNullOrEmpty())
            assertNull(afterUwb.moduleRange)
            uwbThenScan.close()

            val scanThenUwb = anchoredRecorder(second)
            scanThenUwb.stageScan(Clocks(3, 3_000L), listOf(wifi), LocationSnapshot(uwb = listOf(sight)))
            scanThenUwb.commitStaged()
            assertTrue(offerHas(scanThenUwb.lastAnchorOffer, 0.0, 0.0, 2.0))
            assertFalse(offerHas(scanThenUwb.lastAnchorOffer, 4.0, 0.0, 3.0))
            scanThenUwb.addUwb(Clocks(4, 4_000L), sight)
            assertTrue(offerHas(scanThenUwb.lastAnchorOffer, 0.0, 0.0, 2.0))
            assertTrue(offerHas(scanThenUwb.lastAnchorOffer, 4.0, 0.0, 3.0))
            val afterScan = scanThenUwb.recordedLines().last { it.type == "scan" }
            assertTrue(afterScan.location!!.uwb.isNullOrEmpty())
            scanThenUwb.close()
        } finally {
            first.deleteRecursively()
            second.deleteRecursively()
        }
    }

    @Test
    fun twoFreshPhoneUwbAddressesBothStayAndANewerRangeReplaces() {
        val root = TestTemp.create("two-uwb-addresses")
        try {
            val recorder = anchoredRecorder(root)
            recorder.venueForLevel = { twoPeers() }
            recorder.addUwb(Clocks(1, 0L), UwbSighting(address = "peer-1", distanceM = 3.0))
            recorder.addUwb(Clocks(2, 1_000L), UwbSighting(address = "peer-2", distanceM = 5.0))
            assertEquals(8, recorder.lastAnchorOffer.size)
            assertTrue(offerHas(recorder.lastAnchorOffer, 4.0, 0.0, 3.0))
            assertTrue(offerHas(recorder.lastAnchorOffer, 8.0, 1.0, 5.0))
            recorder.addUwb(Clocks(3, 2_000L), UwbSighting(address = "peer-1", distanceM = 1.5))
            assertEquals(8, recorder.lastAnchorOffer.size)
            assertTrue(offerHas(recorder.lastAnchorOffer, 4.0, 0.0, 1.5))
            assertFalse(offerHas(recorder.lastAnchorOffer, 4.0, 0.0, 3.0))
            assertTrue(offerHas(recorder.lastAnchorOffer, 8.0, 1.0, 5.0))
            recorder.addUwb(Clocks(4, 3_000L), UwbSighting(address = "peer-2", distanceM = null))
            assertEquals(4, recorder.lastAnchorOffer.size)
            assertFalse(offerHas(recorder.lastAnchorOffer, 8.0, 1.0, 5.0))
            recorder.close()
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun aRangeOlderThanTheSourceAgeLeavesTheLiveOffer() {
        val root = TestTemp.create("uwb-offer-age")
        try {
            val recorder = anchoredRecorder(root)
            recorder.venueForLevel = { twoPeers() }
            recorder.addUwb(Clocks(1, 0L), UwbSighting(address = "peer-1", distanceM = 3.0))
            val later = WalkConstants.SOURCE_MAX_AGE_NS / 1000L + 1L
            recorder.addUwb(Clocks(2, later), UwbSighting(address = "peer-2", distanceM = 5.0))
            assertEquals(4, recorder.lastAnchorOffer.size)
            assertFalse(offerHas(recorder.lastAnchorOffer, 4.0, 0.0, 3.0))
            assertTrue(offerHas(recorder.lastAnchorOffer, 8.0, 1.0, 5.0))
            recorder.close()
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun anEmptyPackDropsTheNativeOffer() {
        val root = TestTemp.create("uwb-offer-empty")
        try {
            val recorder = anchoredRecorder(root)
            recorder.venueForLevel = { twoPeers() }
            recorder.addUwb(Clocks(1, 0L), UwbSighting(address = "peer-1", distanceM = 3.0))
            assertEquals(4, recorder.lastAnchorOffer.size)
            assertEquals(1, Engine.anchorOfferCount())
            recorder.addUwb(Clocks(2, 1_000L), UwbSighting(address = "peer-1", distanceM = null))
            assertEquals(0, recorder.lastAnchorOffer.size)
            assertEquals(0, Engine.anchorOfferCount())
            val later = WalkConstants.SOURCE_MAX_AGE_NS / 1000L + 1L
            recorder.addUwb(Clocks(3, 0L), UwbSighting(address = "peer-1", distanceM = 3.0))
            recorder.addUwb(Clocks(4, later), UwbSighting(address = "peer-2", distanceM = null))
            assertEquals(0, recorder.lastAnchorOffer.size)
            assertEquals(0, Engine.anchorOfferCount())
            recorder.addUwb(Clocks(5, later), UwbSighting(address = "peer-2", distanceM = 5.0))
            assertEquals(1, Engine.anchorOfferCount())
            recorder.close()
            assertEquals(0, Engine.anchorOfferCount())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun aLiveRangeLeavesTheOfferWhenTimePassesWithNoNewSighting() {
        val uwbRoot = TestTemp.create("live-range-expiry")
        val wifiRoot = TestTemp.create("live-range-expiry-wifi")
        try {
            val recorder = anchoredRecorder(uwbRoot)
            recorder.venueForLevel = { twoPeers() }
            recorder.addUwb(Clocks(1, 0L), UwbSighting(address = "peer-1", distanceM = 3.0))
            recorder.addUwb(Clocks(2, 1_000L), UwbSighting(address = "peer-2", distanceM = 5.0))
            assertEquals(8, recorder.lastAnchorOffer.size)
            val age = WalkConstants.SOURCE_MAX_AGE_NS
            val peer2At = 1_000L * 1_000L
            recorder.expireLiveRanges(peer2At)
            assertEquals(8, recorder.lastAnchorOffer.size)
            assertTrue(offerHas(recorder.lastAnchorOffer, 4.0, 0.0, 3.0))
            assertTrue(offerHas(recorder.lastAnchorOffer, 8.0, 1.0, 5.0))
            recorder.expireLiveRanges(peer2At + age)
            assertEquals(4, recorder.lastAnchorOffer.size)
            assertFalse(offerHas(recorder.lastAnchorOffer, 4.0, 0.0, 3.0))
            assertTrue(offerHas(recorder.lastAnchorOffer, 8.0, 1.0, 5.0))
            recorder.expireLiveRanges(peer2At + age + 1L)
            assertEquals(0, recorder.lastAnchorOffer.size)
            assertEquals(0, Engine.anchorOfferCount())
            recorder.expireLiveRanges(peer2At)
            assertEquals(0, recorder.lastAnchorOffer.size)
            assertEquals(0, Engine.anchorOfferCount())
            recorder.addUwb(Clocks(3, 2_000L), UwbSighting(address = "peer-1", distanceM = 1.5))
            assertEquals(4, recorder.lastAnchorOffer.size)
            assertTrue(offerHas(recorder.lastAnchorOffer, 4.0, 0.0, 1.5))
            assertFalse(offerHas(recorder.lastAnchorOffer, 8.0, 1.0, 5.0))
            recorder.close()

            val wifi = anchoredRecorder(wifiRoot)
            wifi.stageScan(
                Clocks(1, 0L),
                listOf(
                    BssidObs(
                        "aa:aa:aa:aa:aa:01",
                        -40,
                        2412,
                        1L,
                        rtt = RttFix(status = "success", distanceM = 2.0, distanceStddevM = 0.25),
                    ),
                ),
                LocationSnapshot(),
            )
            wifi.commitStaged()
            assertEquals(4, wifi.lastAnchorOffer.size)
            assertTrue(offerHas(wifi.lastAnchorOffer, 0.0, 0.0, 2.0))
            assertEquals(1, Engine.anchorOfferCount())
            wifi.expireLiveRanges(age)
            assertEquals(4, wifi.lastAnchorOffer.size)
            wifi.expireLiveRanges(age + 1L)
            assertEquals(0, wifi.lastAnchorOffer.size)
            assertEquals(0, Engine.anchorOfferCount())
            wifi.expireLiveRanges(1_000_000L)
            assertEquals(0, wifi.lastAnchorOffer.size)
            assertEquals(0, Engine.anchorOfferCount())
            wifi.close()
        } finally {
            uwbRoot.deleteRecursively()
            wifiRoot.deleteRecursively()
        }
    }

    @Test
    fun aPoseThatOpensASegmentCarriesTheAnchorThatJustArrived() {
        val gpsRoot = TestTemp.create("segment-opener-gps")
        val manualRoot = TestTemp.create("segment-opener-manual")
        val uwbRoot = TestTemp.create("segment-opener-uwb")
        val ebyteRoot = TestTemp.create("segment-opener-ebyte")
        try {
            val pose = ArPose(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0)
            val first = LocationSnapshot(arcore = ArFix("TRACKING", 1, pose), goodSource = "arcore")
            val crumb = Breadcrumb(0.4, 0.0, 0.0, 0.1, 100_000_000L, 0.0)
            val fix = Fix(lat = 37.0, lon = -122.0, accuracyM = 4.0, timeMs = 1_000L)
            val recorder = anchoredRecorder(gpsRoot)
            val gpsSeq = recorder.addGpsFix(Clocks(1, 1_000L), LocationSnapshot(gps = fix))
            recorder.addPosition(Clocks(2, 2_000L), first, 1.5)
            val opened = recorder.recordedLines().last { it.type == "position" }
            assertEquals(gpsSeq, opened.segmentAnchor)
            assertEquals(1.5, opened.uncertaintyM!!, 0.0)
            recorder.addBreadcrumb(Clocks(3, 3_000L), crumb)
            recorder.addPosition(Clocks(4, 4_000L), first)
            val beforeSecond = recorder.recordedLines()
            assertEquals(gpsSeq, beforeSecond.first { it.type == "position" }.segmentAnchor)
            assertEquals(0, beforeSecond.first { it.type == "breadcrumb" }.segmentAnchor)
            assertEquals(0, beforeSecond.last { it.type == "position" }.segmentAnchor)
            val secondGps = recorder.addGpsFix(
                Clocks(5, 5_000L),
                LocationSnapshot(gps = fix.copy(timeMs = 5_000L)),
            )
            val filled = recorder.recordedLines()
            val positions = filled.filter { it.type == "position" }
            assertEquals(gpsSeq, positions[0].segmentAnchor)
            assertEquals(secondGps, positions[1].segmentAnchor)
            assertEquals(secondGps, filled.first { it.type == "breadcrumb" }.segmentAnchor)
            assertTrue(secondGps != gpsSeq)
            recorder.addPosition(Clocks(6, 6_000L), first)
            val thirdGps = recorder.addGpsFix(
                Clocks(7, 7_000L),
                LocationSnapshot(gps = fix.copy(timeMs = 7_000L)),
            )
            val stayed = recorder.recordedLines().last { it.type == "position" }
            assertEquals(secondGps, stayed.segmentAnchor)
            assertTrue(thirdGps != secondGps)
            recorder.close()

            val manual = anchoredRecorder(manualRoot)
            val anchorSeq = manual.addAnchor(Clocks(1, 1_000L), 1, 0.2, 0.01)
            assertNotNull(anchorSeq)
            manual.addPosition(Clocks(2, 2_000L), first)
            assertEquals(anchorSeq, manual.recordedLines().last { it.type == "position" }.segmentAnchor)
            manual.addBreadcrumb(Clocks(3, 3_000L), crumb)
            val later = manual.addGpsFix(Clocks(4, 4_000L), LocationSnapshot(gps = fix))
            val manualLines = manual.recordedLines()
            assertEquals(anchorSeq, manualLines.first { it.type == "position" }.segmentAnchor)
            assertEquals(later, manualLines.first { it.type == "breadcrumb" }.segmentAnchor)
            manual.close()

            val uwb = anchoredRecorder(uwbRoot)
            val uwbSeq = uwb.addUwb(Clocks(1, 1_000L), UwbSighting(address = "peer-1", distanceM = 3.0))
            uwb.addPosition(Clocks(2, 2_000L), first)
            assertEquals(uwbSeq, uwb.recordedLines().last { it.type == "position" }.segmentAnchor)
            uwb.close()

            val ebyte = anchoredRecorder(ebyteRoot)
            val ebyteSeq = ebyte.addModuleRange(Clocks(1, 1_000L), parseModuleLine("P0,0200,885cm,2dB")!!)
            ebyte.addPosition(Clocks(2, 2_000L), first)
            assertEquals(ebyteSeq, ebyte.recordedLines().last { it.type == "position" }.segmentAnchor)
            ebyte.close()
        } finally {
            gpsRoot.deleteRecursively()
            manualRoot.deleteRecursively()
            uwbRoot.deleteRecursively()
            ebyteRoot.deleteRecursively()
        }
    }

    @Test
    fun anAnchorFillsOnlyTheCurrentUnanchoredSegment() {
        val root = TestTemp.create("segment-fill")
        try {
            val recorder = anchoredRecorder(root)
            val pose = ArPose(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0)
            val first = LocationSnapshot(arcore = ArFix("TRACKING", 1, pose), goodSource = "arcore")
            val before = recorder.recordedLines().count { it.type == "position" || it.type == "breadcrumb" }
            recorder.addPosition(Clocks(1, 1_000L), first)
            recorder.addBreadcrumb(Clocks(2, 2_000L), Breadcrumb(0.4, 0.0, 0.0, 0.1, 100_000_000L, 0.0))
            recorder.stageScan(Clocks(3, 3_000L), emptyList(), LocationSnapshot())
            recorder.commitStaged()
            assertEquals(before + 2, recorder.recordedLines().count { it.type == "position" || it.type == "breadcrumb" })
            val gpsSeq = recorder.addGpsFix(
                Clocks(4, 4_000L),
                LocationSnapshot(gps = Fix(lat = 37.0, lon = -122.0, accuracyM = 4.0, timeMs = 4_000L)),
            )
            val filled = recorder.recordedLines()
            assertEquals(gpsSeq, filled.first { it.type == "position" }.segmentAnchor)
            assertEquals(gpsSeq, filled.first { it.type == "breadcrumb" }.segmentAnchor)
            recorder.addPosition(Clocks(5, 5_000L), first)
            val secondGps = recorder.addGpsFix(
                Clocks(6, 6_000L),
                LocationSnapshot(gps = Fix(lat = 37.0, lon = -122.0, accuracyM = 4.0, timeMs = 6_000L)),
            )
            val stayed = recorder.recordedLines().last { it.type == "position" }
            assertEquals(gpsSeq, stayed.segmentAnchor)
            assertTrue(secondGps != gpsSeq)
            val next = LocationSnapshot(arcore = ArFix("TRACKING", 2, pose), goodSource = "arcore")
            recorder.addPosition(Clocks(7, 7_000L), next)
            assertEquals(0, recorder.recordedLines().last { it.type == "position" }.segmentAnchor)
            val uwbSeq = recorder.addUwb(Clocks(8, 8_000L), UwbSighting(address = "peer-1", distanceM = 3.0))
            assertEquals(uwbSeq, recorder.recordedLines().last { it.type == "position" }.segmentAnchor)
            val manual = LocationSnapshot(arcore = ArFix("TRACKING", 3, pose), goodSource = "arcore")
            recorder.addPosition(Clocks(9, 9_000L), manual)
            val anchorSeq = recorder.addAnchor(Clocks(10, 10_000L), 3, 0.2, 0.01)
            assertNotNull(anchorSeq)
            assertEquals(anchorSeq, recorder.recordedLines().last { it.type == "position" }.segmentAnchor)
            recorder.close()
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun oneToFourDevicesFillFiveSlotsAndFiveAreWrittenOnce() {
        assertEquals(listOf("0002", "0002", "0002", "0002", "0002"), filledSlots(listOf("ebyte:0002")))
        assertEquals(listOf("0002", "0003", "0002", "0003", "0002"), filledSlots(listOf("0002", "ebyte:0003")))
        assertEquals(listOf("0002", "0003", "0004", "0002", "0003"), filledSlots(listOf("0002", "0003", "0004")))
        assertEquals(listOf("0002", "0003", "0004", "0005", "0002"), filledSlots(listOf("0002", "0003", "0004", "0005")))
        assertEquals(
            listOf("0002", "0003", "0004", "0005", "0006"),
            filledSlots(listOf("ebyte:0002", "0003", "0004", "0005", "0006")),
        )
        assertNull(filledSlots(emptyList()))
        assertNull(filledSlots(listOf("0000", "ebyte:0000")))
        assertNull(filledSlots(listOf("0002", "0003", "0004", "0005", "0006", "0007")))
        val dropped = filledSlots(listOf("ebyte:0002", "0000"))
        assertEquals(listOf("0002", "0002", "0002", "0002", "0002"), dropped)
        assertFalse(dropped!!.any { it.isEmpty() || it == "0000" })
    }

    @Test
    fun aConfigureWritesFiveSlotsAtIntv80AndRn5() {
        val got = ArrayList<ModuleRange>()
        val port = ScriptPort(
            queryReplies(role = 1, slots = List(5) { "0000" }, rn = 1, intv = 500) +
                listOf("+OK\r\n", "+OK\r\n", "+OK\r\n", "+OK\r\nP4,0200,885cm,2dB\r\n"),
        )
        val session = ModuleSession(port, { got += it }, nowMs = { 0L })
        assertTrue(session.configure(listOf("ebyte:0002", "ebyte:0003"), 0L))
        assertEquals(
            listOf(
                "+++",
                "AT+ROLE=?",
                "AT+DSTADDR=?",
                "AT+RESPONDER_NUM=?",
                "AT+INTV=?",
                "AT+DSTADDR=00020003000200030002",
                "AT+RESPONDER_NUM=5",
                "AT+INTV=80",
                "AT+RESET",
            ),
            port.sent,
        )
        assertFalse(port.sent.contains("AT+EXIT"))
        assertEquals(1, got.size)
        assertEquals("ebyte:0002", got[0].address)
        assertEquals(885, got[0].distanceCm)
    }

    @Test
    fun aMatchingConnectDoesNotResetAndARefusalDoesNotReset() {
        val match = ScriptPort(queryReplies(role = 1, slots = List(5) { "0002" }, rn = 5, intv = 80) + listOf("+OK\r\n"))
        val session = ModuleSession(match, {}, nowMs = { 0L })
        assertTrue(session.configure(listOf("ebyte:0002"), 0L))
        assertEquals("AT+EXIT", match.sent.last())
        assertFalse(match.sent.contains("AT+RESET"))
        assertFalse(match.sent.any { it.startsWith("AT+DSTADDR=") && it != "AT+DSTADDR=?" })
        assertFalse(match.sent.any { it.startsWith("AT+INTV=") && it != "AT+INTV=?" })
        assertFalse(match.sent.any { it.startsWith("AT+RESPONDER_NUM=") && it != "AT+RESPONDER_NUM=?" })

        val refused = ScriptPort(
            queryReplies(role = 1, slots = List(5) { "0000" }, rn = 1, intv = 500) +
                listOf("+ERROR 2\r\n", "+OK\r\n"),
        )
        val refusedSession = ModuleSession(refused, {}, nowMs = { 0L })
        assertFalse(refusedSession.configure(listOf("0002", "0003"), 0L))
        assertEquals("AT+EXIT", refused.sent.last())
        assertFalse(refused.sent.contains("AT+RESET"))
        assertFalse(refused.sent.any { it.startsWith("AT+INTV=") && it != "AT+INTV=?" })
        assertFalse(refused.sent.any { it.startsWith("AT+RESPONDER_NUM=") && it != "AT+RESPONDER_NUM=?" })
    }

    @Test
    fun aResetErrorLeavesAtModeAndAResetOkDoesNot() {
        val errorPort = ScriptPort(
            queryReplies(role = 1, slots = List(5) { "0000" }, rn = 1, intv = 500) +
                listOf("+OK\r\n", "+OK\r\n", "+OK\r\n", "+ERROR\r\n", "+OK\r\n"),
        )
        val errorSession = ModuleSession(errorPort, {}, nowMs = { 0L })
        assertFalse(errorSession.configure(listOf("ebyte:0002", "ebyte:0003"), 0L))
        assertFalse(errorSession.lastRefused())
        assertEquals(
            listOf(
                "+++",
                "AT+ROLE=?",
                "AT+DSTADDR=?",
                "AT+RESPONDER_NUM=?",
                "AT+INTV=?",
                "AT+DSTADDR=00020003000200030002",
                "AT+RESPONDER_NUM=5",
                "AT+INTV=80",
                "AT+RESET",
                "AT+EXIT",
            ),
            errorPort.sent,
        )
    }

    @Test
    fun aResetWithNoReplyLeavesAtMode() {
        val port = TimedPort(
            queryReplies(role = 1, slots = List(5) { "0000" }, rn = 1, intv = 500) +
                listOf("+OK\r\n", "+OK\r\n", "+OK\r\n"),
        )
        val session = ModuleSession(port, {}, nowMs = { port.now })
        assertFalse(session.configure(listOf("ebyte:0002", "ebyte:0003"), 0L))
        assertFalse(session.lastRefused())
        assertEquals(
            listOf(
                "+++",
                "AT+ROLE=?",
                "AT+DSTADDR=?",
                "AT+RESPONDER_NUM=?",
                "AT+INTV=?",
                "AT+DSTADDR=00020003000200030002",
                "AT+RESPONDER_NUM=5",
                "AT+INTV=80",
                "AT+RESET",
                "AT+EXIT",
            ),
            port.sent,
        )
    }

    @Test
    fun aFailedConfigureIsReadAgainAndASuccessStaysForThatOpen() {
        val blanks = queryReplies(role = 1, slots = List(5) { "0000" }, rn = 1, intv = 500)
        val port = TimedPort(
            blanks + listOf("+OK\r\n", "+OK\r\n", "+OK\r\n", "+ERROR\r\n", "+OK\r\n") +
                blanks + listOf("+OK\r\n", "+OK\r\n", "+OK\r\n", "+OK\r\n"),
        )
        val devices = ModuleDevices()
        devices.setDevices(listOf("ebyte:0002", "ebyte:0003"))
        val session = ModuleSession(port, {}, nowMs = { port.now })
        devices.applyDevices(session, 0L, 1L)
        assertEquals("AT+RESET", port.sent[port.sent.lastIndex - 1])
        assertEquals("AT+EXIT", port.sent.last())
        val afterError = port.sent.size
        val failedAt = port.now
        devices.applyDevices(session, 0L, 1L)
        assertEquals(afterError, port.sent.size)
        port.now = failedAt + 4_999L
        devices.applyDevices(session, 0L, 1L)
        assertEquals(afterError, port.sent.size)
        port.now = failedAt + 5_000L
        devices.applyDevices(session, 0L, 1L)
        assertEquals(
            listOf(
                "+++",
                "AT+ROLE=?",
                "AT+DSTADDR=?",
                "AT+RESPONDER_NUM=?",
                "AT+INTV=?",
                "AT+DSTADDR=00020003000200030002",
                "AT+RESPONDER_NUM=5",
                "AT+INTV=80",
                "AT+RESET",
            ),
            port.sent.subList(afterError, port.sent.size),
        )
        val applied = port.sent.size
        devices.applyDevices(session, 0L, 1L)
        assertEquals(applied, port.sent.size)
    }

    @Test
    fun aMissingReplyWaitsFiveSecondsWithoutAnotherPlusPlus() {
        val silent = TimedPort(emptyList())
        val silentDevices = ModuleDevices()
        silentDevices.setDevices(listOf("ebyte:0002"))
        val silentSession = ModuleSession(silent, {}, nowMs = { silent.now })
        silentDevices.applyDevices(silentSession, 0L, 1L)
        assertEquals(listOf("+++"), silent.sent)
        val silentFailed = silent.now
        silentDevices.applyDevices(silentSession, 0L, 1L)
        silent.now = silentFailed + 4_999L
        silentDevices.applyDevices(silentSession, 0L, 1L)
        assertEquals(listOf("+++"), silent.sent)
        silent.now = silentFailed + 5_000L
        silentDevices.applyDevices(silentSession, 0L, 1L)
        assertEquals(listOf("+++", "+++"), silent.sent)

        val dropped = TimedPort(listOf("AT_MODE\r\n"))
        val droppedDevices = ModuleDevices()
        droppedDevices.setDevices(listOf("ebyte:0002"))
        val droppedSession = ModuleSession(dropped, {}, nowMs = { dropped.now })
        droppedDevices.applyDevices(droppedSession, 0L, 1L)
        assertEquals(listOf("+++", "AT+ROLE=?", "AT+EXIT"), dropped.sent)
        assertFalse(droppedSession.lastRefused())
        val droppedFailed = dropped.now
        droppedDevices.applyDevices(droppedSession, 0L, 1L)
        dropped.now = droppedFailed + 4_999L
        droppedDevices.applyDevices(droppedSession, 0L, 1L)
        assertEquals(3, dropped.sent.size)
        dropped.now = droppedFailed + 5_000L
        droppedDevices.applyDevices(droppedSession, 0L, 1L)
        assertEquals("+++", dropped.sent[3])
    }

    @Test
    fun aNewDeviceListOrOpenTriesDuringTheWait() {
        val port = TimedPort(emptyList())
        val devices = ModuleDevices()
        devices.setDevices(listOf("ebyte:0002"))
        val session = ModuleSession(port, {}, nowMs = { port.now })
        devices.applyDevices(session, 0L, 1L)
        assertEquals(listOf("+++"), port.sent)
        val failedAt = port.now
        devices.applyDevices(session, 0L, 1L)
        assertEquals(1, port.sent.size)
        devices.applyDevices(session, 0L, 2L)
        assertEquals(listOf("+++", "+++"), port.sent)
        val secondFailure = port.now
        assertTrue(secondFailure < failedAt + 5_000L)
        devices.applyDevices(session, 0L, 2L)
        assertEquals(2, port.sent.size)
        devices.setDevices(listOf("ebyte:0003"))
        devices.applyDevices(session, 0L, 2L)
        assertEquals(listOf("+++", "+++", "+++"), port.sent)
    }

    @Test
    fun aNewOpenReadsAgainAfterTheSameListEpochWasApplied() {
        val match = queryReplies(role = 1, slots = List(5) { "0002" }, rn = 5, intv = 80) + listOf("+OK\r\n")
        val port = TimedPort(match + match)
        val devices = ModuleDevices()
        devices.setDevices(listOf("ebyte:0002"))
        val session = ModuleSession(port, {}, nowMs = { port.now })
        devices.applyDevices(session, 0L, 1L)
        assertEquals("AT+EXIT", port.sent.last())
        assertFalse(port.sent.contains("AT+RESET"))
        assertFalse(port.sent.any { it.startsWith("AT+DSTADDR=") && it != "AT+DSTADDR=?" })
        assertFalse(port.sent.any { it.startsWith("AT+INTV=") && it != "AT+INTV=?" })
        assertFalse(port.sent.any { it.startsWith("AT+RESPONDER_NUM=") && it != "AT+RESPONDER_NUM=?" })
        val once = port.sent.size
        devices.applyDevices(session, 0L, 1L)
        assertEquals(once, port.sent.size)
        devices.applyDevices(session, 0L, 2L)
        assertEquals(once * 2, port.sent.size)
        assertEquals("AT+EXIT", port.sent.last())
        assertFalse(port.sent.contains("AT+RESET"))
    }

    @Test
    fun aRefusalDoesNotResetOrQueryAgainOnThatOpen() {
        val blanks = queryReplies(role = 1, slots = List(5) { "0000" }, rn = 1, intv = 500)
        val match = queryReplies(role = 1, slots = List(5) { "0002" }, rn = 5, intv = 80) + listOf("+OK\r\n")
        val port = TimedPort(
            blanks + listOf("+OK\r\n") +
                blanks + listOf("+OK\r\n") +
                blanks + listOf("+OK\r\n", "+OK\r\n", "+OK\r\n", "+OK\r\n") +
                match,
        )
        val devices = ModuleDevices()
        devices.setDevices(listOf("0002", "0003", "0004", "0005", "0006", "0007"))
        val session = ModuleSession(port, {}, nowMs = { port.now })
        devices.applyDevices(session, 0L, 1L)
        assertTrue(session.lastRefused())
        assertEquals("AT+EXIT", port.sent.last())
        assertFalse(port.sent.contains("AT+RESET"))
        assertFalse(port.sent.any { it.startsWith("AT+INTV=") && it != "AT+INTV=?" })
        assertFalse(port.sent.any { it.startsWith("AT+RESPONDER_NUM=") && it != "AT+RESPONDER_NUM=?" })
        val held = port.sent.size
        devices.applyDevices(session, 0L, 1L)
        assertEquals(held, port.sent.size)
        devices.applyDevices(session, 0L, 2L)
        assertTrue(port.sent.size > held)
        assertEquals("AT+EXIT", port.sent.last())
        assertFalse(port.sent.contains("AT+RESET"))
        val reread = port.sent.size
        devices.applyDevices(session, 0L, 2L)
        assertEquals(reread, port.sent.size)
        devices.setDevices(listOf("ebyte:0002"))
        devices.applyDevices(session, 0L, 2L)
        assertEquals(
            listOf(
                "+++",
                "AT+ROLE=?",
                "AT+DSTADDR=?",
                "AT+RESPONDER_NUM=?",
                "AT+INTV=?",
                "AT+DSTADDR=00020002000200020002",
                "AT+RESPONDER_NUM=5",
                "AT+INTV=80",
                "AT+RESET",
            ),
            port.sent.subList(reread, port.sent.size),
        )
        assertFalse(port.sent.subList(reread, port.sent.size).contains("AT+EXIT"))
        val applied = port.sent.size
        devices.applyDevices(session, 0L, 2L)
        assertEquals(applied, port.sent.size)
        devices.applyDevices(session, 0L, 3L)
        assertEquals("AT+EXIT", port.sent.last())
        assertEquals(1, port.sent.count { it == "AT+RESET" })
    }

    @Test
    fun noWriteGoesBelowTheProvenFloorAndATagMovesOffItBeforeTheBase() {
        val devices = listOf("ebyte:0002")
        val blanks = List(5) { "0000" }
        for (rn in 1..6) {
            for (intv in listOf(20, 30, 35, 40, 50, 60, 69, 70, 80, 100)) {
                for (role in listOf(ModuleRole.TAG, ModuleRole.BASE)) {
                    val plan = planConfigure(StoredModule(role, blanks, rn, intv), devices)
                    if (plan !is SlotPlan.Write) continue
                    var rnAt = -1
                    var intvAt = -1
                    for ((index, cmd) in plan.commands.withIndex()) {
                        if (cmd.startsWith("AT+RESPONDER_NUM=")) {
                            val written = cmd.substringAfter("=").toInt()
                            assertEquals(5, written)
                            assertEquals(70, provenFloorMs(written))
                            rnAt = index
                        }
                        if (cmd.startsWith("AT+INTV=")) {
                            val written = cmd.substringAfter("=").toInt()
                            assertEquals(80, written)
                            assertTrue(written >= 70)
                            intvAt = index
                        }
                        if (cmd.startsWith("AT+DSTADDR=")) {
                            val body = cmd.substringAfter("=")
                            assertEquals(20, body.length)
                            assertFalse(body.chunked(4).any { it == "0000" || it.isEmpty() })
                        }
                        assertFalse(cmd.contains("AT+RESPONDER_NUM=3"))
                        assertFalse(cmd.contains("AT+RESPONDER_NUM=4"))
                    }
                    if (intv < 70 && intvAt >= 0 && rnAt >= 0) assertTrue(intvAt < rnAt)
                }
            }
        }
        assertTrue(planConfigure(StoredModule(ModuleRole.BASE, blanks, 3, 50), devices) is SlotPlan.Refuse)
        assertTrue(planConfigure(StoredModule(ModuleRole.TAG, blanks, 4, 60), devices) is SlotPlan.Refuse)
        val low = planConfigure(StoredModule(ModuleRole.BASE, List(5) { "0002" }, 1, 30), devices)
        val lowCommands = (low as SlotPlan.Write).commands
        assertEquals(listOf("AT+INTV=80", "AT+RESPONDER_NUM=5"), lowCommands)

        val filled = List(5) { "0002" }
        val tag = StoredModule(ModuleRole.TAG, filled, 2, 35)
        val base = StoredModule(ModuleRole.BASE, blanks, 5, 80)
        val ordered = plansInOrder(listOf(base to devices, tag to devices))
        assertEquals(listOf("AT+INTV=80", "AT+RESPONDER_NUM=5"), (ordered[0] as SlotPlan.Write).commands)
        assertEquals(listOf("AT+DSTADDR=00020002000200020002"), (ordered[1] as SlotPlan.Write).commands)
    }

    @Test
    fun aRepeatedAddressStaysOneRecordPerLine() {
        val root = TestTemp.create("repeated-slots")
        try {
            val recorder = WalkRecorder(DirectoryRuns(File(root, "runs")), LevelCatalog(File(root, "levels.json")), "d")
            val level = recorder.createLevel(null)
            recorder.start(level, RunInfo(stepDriftM = 10.0), Clocks(1, 1_000L))
            val first = parseModuleLine("P4,0200,885cm,2dB")!!
            val second = parseModuleLine("P4,0200,886cm,2dB")!!
            recorder.addModuleRange(Clocks(1, 1_000L), first)
            recorder.addModuleRange(Clocks(2, 2_000L), second)
            val ranges = recorder.recordedLines().filter { it.type == "uwb_range" }
            assertEquals(2, ranges.size)
            assertEquals(885, ranges[0].moduleRange!!.distanceCm)
            assertEquals(886, ranges[1].moduleRange!!.distanceCm)
            assertEquals("ebyte:0002", ranges[0].moduleRange!!.address)
            recorder.close()
        } finally {
            root.deleteRecursively()
        }
    }

    private fun anchoredRecorder(root: File): WalkRecorder {
        val recorder = WalkRecorder(DirectoryRuns(File(root, "runs")), LevelCatalog(File(root, "levels.json")), "d")
        val level = recorder.createLevel(null)
        recorder.venueForLevel = { anchorVenue() }
        recorder.start(level, RunInfo(stepDriftM = 10.0), Clocks(1, 1_000L))
        return recorder
    }

    private fun twoPeers(): VenueMap {
        return VenueMap(
            emptyList(),
            listOf(VenueRadio("aa:aa:aa:aa:aa:01", listOf("aa:aa:aa:aa:aa:01"), emptyList(), 0.0, 0.0, 1.0, false, "s")),
            emptyList(),
            entries = listOf(
                VenueEntry(id = "u", mapId = "L", x = 4.0, y = 0.0, sigmaH = 0.3, kind = "surveyed", uwb = "peer-1"),
                VenueEntry(id = "v", mapId = "L", x = 8.0, y = 1.0, sigmaH = 0.3, kind = "surveyed", uwb = "peer-2"),
            ),
        )
    }

    private fun anchorVenue(): VenueMap {
        return VenueMap(
            emptyList(),
            listOf(VenueRadio("aa:aa:aa:aa:aa:01", listOf("aa:aa:aa:aa:aa:01"), emptyList(), 0.0, 0.0, 1.0, false, "s")),
            emptyList(),
            entries = listOf(
                VenueEntry(id = "u", mapId = "L", x = 4.0, y = 0.0, sigmaH = 0.3, kind = "surveyed", uwb = "peer-1"),
            ),
        )
    }

    private fun offerHas(packed: DoubleArray, x: Double, y: Double, range: Double): Boolean {
        var i = 0
        while (i + 3 < packed.size) {
            if (packed[i] == x && packed[i + 1] == y && packed[i + 2] == range) return true
            i += 4
        }
        return false
    }

    private fun queryReplies(role: Int, slots: List<String>, rn: Int, intv: Int): List<String> {
        val dst = (1..5).joinToString("") { n -> "DST_ADDR$n:${slots[n - 1]}\r\n" }
        return listOf(
            "AT_MODE\r\n",
            "ROLE:$role\r\n",
            dst,
            "RESPONDER_NUM:$rn\r\n",
            "INTV:$intv\r\n",
        )
    }

    /** Empty reads advance the clock so a short script cannot hang `configure`. */
    private class TimedPort(private val replies: List<String>) : ModulePort {
        val sent = ArrayList<String>()
        var now = 0L
        private var at = 0
        override fun write(bytes: ByteArray) {
            sent += bytes.toString(LATIN)
        }
        override fun read(timeoutMs: Int): ByteArray {
            if (at >= replies.size) {
                now += 2_000L
                return ByteArray(0)
            }
            val next = replies[at++]
            return next.toByteArray(LATIN)
        }
    }

    private class ScriptPort(private val replies: List<String>) : ModulePort {
        val sent = ArrayList<String>()
        private var at = 0
        override fun write(bytes: ByteArray) {
            sent += bytes.toString(LATIN)
        }
        override fun read(timeoutMs: Int): ByteArray {
            if (at >= replies.size) return ByteArray(0)
            val next = replies[at++]
            return next.toByteArray(LATIN)
        }
    }

    private companion object {
        val LATIN: Charset = Charset.forName("ISO-8859-1")
    }
}
