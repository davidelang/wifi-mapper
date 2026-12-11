package com.davidlang.wifimapper

import com.davidlang.walkformat.Engine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.charset.Charset
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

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
    fun aLateAttachDoesNotJoinAndAReplugStaysOneArrival() {
        val late = PlugWatch()
        late.begin(emptyList())
        late.arm(20_000L)
        late.attach("one", 5_000L)
        late.attach("after", 20_000L)
        late.attach("later", 50_000L)
        assertEquals(listOf("one"), late.names())
        val replug = PlugWatch()
        replug.begin(emptyList())
        replug.arm(20_000L)
        replug.attach("bus-4", 1_000L)
        replug.detach("bus-4")
        replug.attach("bus-5", 2_000L)
        assertEquals(listOf("bus-5"), replug.names())
        val two = PlugWatch()
        two.begin(emptyList())
        two.arm(20_000L)
        two.attach("a", 1_000L)
        two.attach("b", 2_000L)
        assertEquals(listOf("a", "b"), two.names())
        two.detach("a")
        assertEquals(listOf("b"), two.names())
        two.attach("c", 3_000L)
        assertEquals(listOf("b", "c"), two.names())
        val already = PlugWatch()
        already.begin(listOf("bus-1"))
        already.attach("bus-1", 1_000L)
        assertTrue(already.names().isEmpty())
        already.detach("bus-1")
        already.attach("bus-1", 2_000L)
        assertEquals(listOf("bus-1"), already.names())
        val paused = PlugWatch()
        paused.attach("before-gap", 500L)
        paused.begin(listOf("before-gap"))
        assertTrue(paused.names().isEmpty())
        paused.end()
        paused.beginGap()
        paused.attach("during-pause", 2_000L)
        paused.endGap()
        paused.begin(listOf("before-gap", "during-pause"))
        assertEquals(listOf("during-pause"), paused.names())
    }

    @Test
    fun eachArrivalOpensUntilThePortIsHeld() {
        assertEquals("NEW", serialToOpen("NEW", portHeld = false))
        assertEquals("SAVED", serialToOpen("SAVED", portHeld = false))
        assertNull(serialToOpen("OTHER", portHeld = true))
        assertNull(serialToOpen("", portHeld = false))
        assertNull(serialToOpen(null, portHeld = false))
        assertEquals(modulePlugMessage(), plugPromptText(PlugPrompt.PLUG))
        assertEquals(moduleTryAgainMessage(), plugPromptText(PlugPrompt.TRY_AGAIN))
        assertEquals(moduleOpenFailedMessage(), plugPromptText(PlugPrompt.OPEN_FAILED))
        assertTrue(isPlugNotice(modulePlugMessage()))
        assertTrue(isPlugNotice(moduleTryAgainMessage()))
        assertTrue(isPlugNotice(moduleOpenFailedMessage()))
        assertFalse(isPlugNotice(moduleRestoreFailedMessage()))
        assertFalse(isPlugNotice(moduleNoneMessage()))
        assertTrue(PLUG_AGAIN_MS >= 1_000L)
        assertFalse(attachAssignsOffered(moduleOpen = true))
        assertTrue(attachAssignsOffered(moduleOpen = false))
        assertTrue(probePermissionWaits(stopped = false, openStillHeld = true))
        assertFalse(probePermissionWaits(stopped = true, openStillHeld = true))
        assertFalse(probePermissionWaits(stopped = false, openStillHeld = false))
        assertFalse(probePermissionWaits(stopped = true, openStillHeld = false))
    }

    @Test
    fun theModuleLineSaysTheWalkStoppedWhileTheModuleStaysAttached() {
        val line = ModuleLineState()
        line.setNeedsRestore(true)
        line.ranging(listOf("0022"))
        line.addFailure(moduleRestoreAgedMessage())
        line.showWalkStopped()
        val text = line.text()
        assertTrue(text.contains(moduleWalkStoppedMessage()))
        assertTrue(text.contains(moduleNeedsRestoreMessage()))
        assertTrue(text.contains(moduleRestoreAgedMessage()))
        assertFalse(text.isBlank())
        assertFalse(text.contains(modulePlugMessage()))
        line.resumeAfterStop()
        assertTrue(line.text().contains(moduleOpenedText()))
        assertFalse(line.text().contains(moduleWalkStoppedMessage()))
    }

    @Test
    fun aBaseWithNoSavedProfileIsSetToTagAndInitDoesNotWriteRoleOne() {
        val base = queryReplies(role = 1, slots = List(5) { "0000" }, rn = 5, intv = 80, source = "0001")
        val tagged = queryReplies(role = 0, slots = List(5) { "0000" }, rn = 5, intv = 80, source = "0001")
        val port = TimedPort(base + listOf("+OK\r\n", "+OK\r\n") + tagged + listOf("+OK\r\n"))
        val session = ModuleSession(port, {}, nowMs = { port.now })
        assertTrue(session.applyTagRole(0L))
        assertTrue(port.sent.contains("AT+ROLE=0"))
        assertFalse(port.sent.contains("AT+ROLE=1"))
        assertFalse(port.sent.any { it.startsWith("AT+SRCADDR=") && it != "AT+SRCADDR=?" })
        assertEquals("tag", session.lastDetail()?.label)

        val already = TimedPort(tagged + listOf("+OK\r\n"))
        val tagSession = ModuleSession(already, {}, nowMs = { already.now })
        assertTrue(tagSession.applyTagRole(0L))
        assertFalse(already.sent.contains("AT+ROLE=0"))
        assertFalse(already.sent.contains("AT+ROLE=1"))
    }

    @Test
    fun anArrivalAlreadyWaitingIsProbedEvenAfterTheDeadline() {
        assertEquals(PlugPace.PROBE, plugPace(readable = false, waiting = true, deadlinePassed = false))
        assertEquals(PlugPace.PROBE, plugPace(readable = true, waiting = true, deadlinePassed = false))
        assertEquals(PlugPace.PROBE, plugPace(readable = false, waiting = true, deadlinePassed = true))
        assertEquals(PlugPace.PROBE, plugPace(readable = true, waiting = true, deadlinePassed = true))
        assertEquals(PlugPace.OPEN, plugPace(readable = true, waiting = false, deadlinePassed = false))
        assertEquals(PlugPace.OPEN, plugPace(readable = true, waiting = false, deadlinePassed = true))
        assertEquals(PlugPace.WAIT, plugPace(readable = false, waiting = false, deadlinePassed = false))
        assertEquals(PlugPace.END, plugPace(readable = false, waiting = false, deadlinePassed = true))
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
        lateinit var recorder: WalkRecorder
        try {
            recorder = WalkRecorder(DirectoryRuns(File(root, "runs")), LevelCatalog(File(root, "levels.json")), "d")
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
                it.type == "position" || it.type == "gnss" || it.type == "uwb" || it.type == "uwb_range"
            }
            assertEquals(16, track.size)
            assertEquals(1, lines.count { it.type == "gnss" })
            assertEquals(3, lines.count { it.type == "position" })
            assertTrue(lines.none { it.type == "gps" })
            for (line in track) {
                var samples = 0
                if (line.location?.gps != null) samples += 1
                if (line.location?.arcore != null) samples += 1
                if (line.type == "uwb") samples += 1
                if (line.type == "uwb_range") samples += 1
                assertEquals(1, samples)
            }
            assertTrue(lines.filter { it.type == "gnss" }.all { it.location?.arcore == null && it.location?.steps == null })
            assertTrue(lines.filter { it.type == "position" }.all { it.location?.gps == null })
            val ranges = lines.filter { it.type == "uwb_range" }
            assertEquals(7, ranges.size)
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
            if (::recorder.isInitialized) recorder.close()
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
        lateinit var recorder: WalkRecorder
        try {
            recorder = WalkRecorder(DirectoryRuns(File(root, "runs")), LevelCatalog(File(root, "levels.json")), "d")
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
            assertNull(scan.stopN)
            assertEquals(far.lat, scan.location!!.gps!!.lat, 1e-6)
            assertEquals(far.lon, scan.location!!.gps!!.lon, 1e-6)
            assertNull(scan.location!!.gpsEastM)
            assertNull(scan.location!!.gpsNorthM)
            assertTrue(scan.location!!.uwb.isNullOrEmpty())
            recorder.close()
        } finally {
            if (::recorder.isInitialized) recorder.close()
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
        lateinit var uwbThenScan: WalkRecorder
        lateinit var scanThenUwb: WalkRecorder
        try {
            uwbThenScan = anchoredRecorder(first)
            uwbThenScan.addUwb(Clocks(2, 2_000L), sight)
            assertTrue(offerHas(uwbThenScan.lastAnchorOffer, 4.0, 0.0, 3.0))
            assertFalse(offerHas(uwbThenScan.lastAnchorOffer, 0.0, 0.0, 2.0))
            uwbThenScan.stageScan(Clocks(3, 3_000L), listOf(wifi), LocationSnapshot())
            uwbThenScan.commitStaged()
            assertTrue(offerHas(uwbThenScan.lastAnchorOffer, 4.0, 0.0, 3.0))
            assertTrue(offerHas(uwbThenScan.lastAnchorOffer, 0.0, 0.0, 2.0))
            val afterUwb = uwbThenScan.recordedLines().last { it.type == "scan" }
            assertTrue(afterUwb.location?.uwb.isNullOrEmpty())
            assertNull(afterUwb.moduleRange)
            uwbThenScan.close()

            scanThenUwb = anchoredRecorder(second)
            scanThenUwb.stageScan(Clocks(3, 3_000L), listOf(wifi), LocationSnapshot(uwb = listOf(sight)))
            scanThenUwb.commitStaged()
            assertTrue(offerHas(scanThenUwb.lastAnchorOffer, 0.0, 0.0, 2.0))
            assertFalse(offerHas(scanThenUwb.lastAnchorOffer, 4.0, 0.0, 3.0))
            scanThenUwb.addUwb(Clocks(4, 4_000L), sight)
            assertTrue(offerHas(scanThenUwb.lastAnchorOffer, 0.0, 0.0, 2.0))
            assertTrue(offerHas(scanThenUwb.lastAnchorOffer, 4.0, 0.0, 3.0))
            val afterScan = scanThenUwb.recordedLines().last { it.type == "scan" }
            assertTrue(afterScan.location?.uwb.isNullOrEmpty())
            scanThenUwb.close()
        } finally {
            if (::uwbThenScan.isInitialized) uwbThenScan.close()
            if (::scanThenUwb.isInitialized) scanThenUwb.close()
            first.deleteRecursively()
            second.deleteRecursively()
        }
    }

    @Test
    fun twoFreshPhoneUwbAddressesBothStayAndANewerRangeReplaces() {
        val root = TestTemp.create("two-uwb-addresses")
        lateinit var recorder: WalkRecorder
        try {
            recorder = anchoredRecorder(root)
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
            if (::recorder.isInitialized) recorder.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun aPhoneUwbPeerWithoutASightingLeavesWhenTheNextRoundIsArmed() {
        val root = TestTemp.create("uwb-offer-round")
        lateinit var recorder: WalkRecorder
        try {
            recorder = anchoredRecorder(root)
            recorder.venueForLevel = { twoPeers() }
            recorder.armUwbProbes(setOf("peer-1", "peer-2"), 0L, setOf("peer-1", "peer-2"))
            recorder.addUwb(Clocks(1, 0L), UwbSighting(address = "peer-1", distanceM = 3.0))
            recorder.expireLiveRanges(WalkConstants.SOURCE_MAX_AGE_NS + 1L)
            assertEquals(4, recorder.lastAnchorOffer.size)
            assertTrue(offerHas(recorder.lastAnchorOffer, 4.0, 0.0, 3.0))
            recorder.armUwbProbes(setOf("peer-1", "peer-2"), 1_000_000_000L, setOf("peer-1", "peer-2"))
            assertTrue(offerHas(recorder.lastAnchorOffer, 4.0, 0.0, 3.0))
            recorder.addUwb(Clocks(2, 1_000_000L), UwbSighting(address = "peer-2", distanceM = 5.0))
            assertEquals(8, recorder.lastAnchorOffer.size)
            recorder.expireLiveRanges(8_000_000_000L)
            assertTrue(offerHas(recorder.lastAnchorOffer, 4.0, 0.0, 3.0))
            assertTrue(offerHas(recorder.lastAnchorOffer, 8.0, 1.0, 5.0))
            recorder.armUwbProbes(setOf("peer-1", "peer-2"), 9_000_000_000L, setOf("peer-1", "peer-2"))
            assertEquals(4, recorder.lastAnchorOffer.size)
            assertFalse(offerHas(recorder.lastAnchorOffer, 4.0, 0.0, 3.0))
            assertTrue(offerHas(recorder.lastAnchorOffer, 8.0, 1.0, 5.0))
            recorder.close()
        } finally {
            if (::recorder.isInitialized) recorder.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun anEmptyPackDropsTheNativeOffer() {
        val root = TestTemp.create("uwb-offer-empty")
        lateinit var recorder: WalkRecorder
        try {
            recorder = anchoredRecorder(root)
            recorder.venueForLevel = { twoPeers() }
            recorder.addUwb(Clocks(1, 0L), UwbSighting(address = "peer-1", distanceM = 3.0))
            assertEquals(4, recorder.lastAnchorOffer.size)
            assertEquals(1, Engine.anchorOfferCount())
            recorder.addUwb(Clocks(2, 1_000L), UwbSighting(address = "peer-1", distanceM = null))
            assertEquals(0, recorder.lastAnchorOffer.size)
            assertEquals(0, Engine.anchorOfferCount())
            recorder.armUwbProbes(setOf("peer-1", "peer-2"), 0L, setOf("peer-1", "peer-2"))
            recorder.addUwb(Clocks(3, 0L), UwbSighting(address = "peer-1", distanceM = 3.0))
            recorder.armUwbProbes(setOf("peer-1", "peer-2"), 1_000_000_000L, setOf("peer-1", "peer-2"))
            assertEquals(4, recorder.lastAnchorOffer.size)
            recorder.addUwb(Clocks(4, 1_000L), UwbSighting(address = "peer-1", distanceM = null))
            assertEquals(0, recorder.lastAnchorOffer.size)
            assertEquals(0, Engine.anchorOfferCount())
            recorder.addUwb(Clocks(5, 2_000L), UwbSighting(address = "peer-2", distanceM = 5.0))
            assertEquals(1, Engine.anchorOfferCount())
            recorder.close()
            assertEquals(0, Engine.anchorOfferCount())
        } finally {
            if (::recorder.isInitialized) recorder.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun aScanReplacesWifiAndTheTickLeavesASightedRange() {
        val uwbRoot = TestTemp.create("live-range-tick")
        val wifiRoot = TestTemp.create("live-range-scan")
        lateinit var recorder: WalkRecorder
        lateinit var wifi: WalkRecorder
        try {
            recorder = anchoredRecorder(uwbRoot)
            recorder.venueForLevel = { twoPeers() }
            recorder.armUwbProbes(setOf("peer-1", "peer-2"), 0L, setOf("peer-1", "peer-2"))
            recorder.addUwb(Clocks(1, 0L), UwbSighting(address = "peer-1", distanceM = 3.0))
            recorder.addUwb(Clocks(2, 1_000L), UwbSighting(address = "peer-2", distanceM = 5.0))
            assertEquals(8, recorder.lastAnchorOffer.size)
            recorder.expireLiveRanges(WalkConstants.SOURCE_MAX_AGE_NS + 1L)
            assertEquals(8, recorder.lastAnchorOffer.size)
            assertTrue(offerHas(recorder.lastAnchorOffer, 4.0, 0.0, 3.0))
            assertTrue(offerHas(recorder.lastAnchorOffer, 8.0, 1.0, 5.0))
            recorder.close()

            wifi = anchoredRecorder(wifiRoot)
            val radio = BssidObs(
                "aa:aa:aa:aa:aa:01",
                -40,
                2412,
                1L,
                rtt = RttFix(status = "success", distanceM = 2.0, distanceStddevM = 0.25),
            )
            val other = BssidObs(
                "bb:bb:bb:bb:bb:02",
                -50,
                2412,
                1L,
                rtt = RttFix(status = "success", distanceM = 4.0, distanceStddevM = 0.25),
            )
            wifi.stageScan(Clocks(1, 0L), listOf(radio), LocationSnapshot())
            wifi.commitStaged()
            assertEquals(4, wifi.lastAnchorOffer.size)
            assertTrue(offerHas(wifi.lastAnchorOffer, 0.0, 0.0, 2.0))
            assertEquals(1, Engine.anchorOfferCount())
            wifi.expireLiveRanges(WalkConstants.SOURCE_MAX_AGE_NS + 1L)
            assertEquals(4, wifi.lastAnchorOffer.size)
            wifi.stageScan(Clocks(2, 1_000L), listOf(other), LocationSnapshot())
            wifi.commitStaged()
            assertEquals(0, wifi.lastAnchorOffer.size)
            assertEquals(0, Engine.anchorOfferCount())
            wifi.expireLiveRanges(1_000_000L)
            assertEquals(0, wifi.lastAnchorOffer.size)
            wifi.close()
        } finally {
            if (::recorder.isInitialized) recorder.close()
            if (::wifi.isInitialized) wifi.close()
            uwbRoot.deleteRecursively()
            wifiRoot.deleteRecursively()
        }
    }

    @Test
    fun aSegmentIdIsTheGenerationAndAnOutsideAnchorStaysUntied() {
        val root = TestTemp.create("segment-id")
        lateinit var recorder: WalkRecorder
        try {
            val pose = ArPose(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0)
            val tracking = LocationSnapshot(arcore = ArFix("TRACKING", 40, pose), goodSource = "arcore")
            val lost = LocationSnapshot(arcore = ArFix("STOPPED", 40, pose))
            val nextGen = LocationSnapshot(arcore = ArFix("TRACKING", 41, pose), goodSource = "arcore")
            val crumb = Breadcrumb(0.4, 0.0, 0.0, 0.1, 100_000_000L, 0.0)
            val fix = Fix(lat = 37.0, lon = -122.0, accuracyM = 4.0, timeMs = 1_000L)
            recorder = anchoredRecorder(root)
            val early = recorder.addNorthAlignment(Clocks(1, 1_000L), 7, 0.2, 0.01)
            assertEquals(7, early)
            assertNull(recorder.recordedLines().first { it.type == "segment" && it.segmentId == 7 }.segmentEntries!![1].azimuth)
            recorder.addPosition(Clocks(2, 2_000L), tracking, 1.5)
            val opened = recorder.recordedLines().last { it.type == "position" }
            assertEquals(40, opened.segmentId)
            assertNotEquals(early, opened.segmentId)
            assertEquals(1.5, opened.uncertaintyM!!, 0.0)
            assertNull(recorder.recordedLines().first { it.type == "segment" && it.segmentId == 7 }.segmentEntries!![1].azimuth)
            recorder.addBreadcrumb(Clocks(3, 3_000L), crumb)
            val during = recorder.addNorthAlignment(Clocks(4, 4_000L), 40, 0.3, 0.02)
            assertNotNull(during)
            val gpsSeq = recorder.addGpsFix(Clocks(5, 5_000L), LocationSnapshot(gps = fix))
            val uwbSeq = recorder.addUwb(Clocks(6, 6_000L), UwbSighting(address = "peer-1", distanceM = 3.0))
            val ebyteSeq = recorder.addModuleRange(Clocks(7, 7_000L), parseModuleLine("P0,0200,400cm,1dB")!!)
            val headingSeq = recorder.addHeading(Clocks(8, 8_000L), 0.4, 0.01)
            recorder.addPosition(Clocks(9, 9_000L), tracking)
            val lines = recorder.recordedLines()
            assertEquals(40, lines.first { it.type == "position" }.segmentId)
            assertEquals(40, lines.last { it.type == "position" }.segmentId)
            assertTrue(lines.none { it.type == "breadcrumb" || it.type == "gps" })
            assertTrue(lines.none { it.breadcrumb != null })
            assertNull(lines.first { it.type == "segment" && it.segmentId == 40 }.segmentEntries!![1].azimuth)
            assertNull(lines.last { it.type == "gnss" }.segmentId)
            assertEquals(40, lines.first { it.type == "uwb" }.segmentId)
            assertEquals(40, lines.first { it.type == "uwb_range" }.segmentId)
            assertEquals(40, lines.first { it.type == "heading" }.segmentId)
            assertEquals(0.4, lines.first { it.type == "heading" }.location!!.heading!!, 2e-4)
            assertNotEquals(gpsSeq, lines.first { it.type == "position" }.segmentId)
            assertEquals(during, lines.last { it.type == "position" }.segmentId)
            assertNotEquals(uwbSeq, lines.last { it.type == "position" }.segmentId)
            assertNotEquals(ebyteSeq, lines.first { it.type == "heading" }.segmentId)
            assertNull(lines.first { it.type == "segment" && it.segmentId == 40 }.segmentEntries!![1].azimuth)
            assertFalse(lines.any { it.text().contains("segment_anchor") })
            recorder.addPosition(Clocks(10, 10_000L), lost)
            assertNull(recorder.recordedLines().last { it.type == "position" }.segmentId)
            val orphan = recorder.addGpsFix(
                Clocks(11, 11_000L),
                LocationSnapshot(gps = fix.copy(timeMs = 11_000L)),
            )
            assertNull(recorder.recordedLines().last { it.type == "gnss" }.segmentId)
            recorder.addPosition(Clocks(12, 12_000L), tracking)
            val again = recorder.recordedLines().last { it.type == "position" }
            assertEquals(40, again.segmentId)
            assertNotEquals(orphan, again.segmentId)
            recorder.addPosition(Clocks(13, 13_000L), nextGen)
            val positions = recorder.recordedLines().filter { it.type == "position" }
            assertEquals(40, positions.first().segmentId)
            assertEquals(41, positions.last().segmentId)
            recorder.close()
        } finally {
            if (::recorder.isInitialized) recorder.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun aGenerationChangeIsCurrentBeforeTheAnchorAndLossClearsAfterIt() {
        val pose = ArPose(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0)
        val tracking = ArFix("TRACKING", 40, pose)
        val next = ArFix("TRACKING", 41, pose)
        val lost = ArFix("STOPPED", 40, pose)
        val changed = arSegmentNotes(tracking, next)
        assertEquals(41, changed.beforeNorthAlignment)
        assertTrue(changed.finishNorthAlignment)
        assertEquals(41, changed.afterNorthAlignment)
        val loss = arSegmentNotes(tracking, lost)
        assertNull(loss.beforeNorthAlignment)
        assertTrue(loss.finishNorthAlignment)
        assertNull(loss.afterNorthAlignment)
        val held = arSegmentNotes(tracking, tracking)
        assertNull(held.beforeNorthAlignment)
        assertFalse(held.finishNorthAlignment)
        assertEquals(40, held.afterNorthAlignment)
        val gone = arSegmentNotes(tracking, null)
        assertNull(gone.beforeNorthAlignment)
        assertTrue(gone.finishNorthAlignment)
        assertNull(gone.afterNorthAlignment)
    }

    @Test
    fun aStoredPoseDoesNotRestoreASegmentAndTheNewSectionKeepsItsId() {
        val root = TestTemp.create("segment-stored-pose")
        lateinit var recorder: WalkRecorder
        try {
            val pose = ArPose(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0)
            val tracking = LocationSnapshot(arcore = ArFix("TRACKING", 40, pose), goodSource = "arcore")
            val crumb = Breadcrumb(0.4, 0.0, 0.0, 0.1, 100_000_000L, 0.0)
            val fix = Fix(lat = 37.0, lon = -122.0, accuracyM = 4.0, timeMs = 1_000L)
            recorder = anchoredRecorder(root)
            recorder.noteLiveSegment(40)
            val during = recorder.addNorthAlignment(Clocks(1, 1_000L), 40, 0.2, 0.01)
            assertNotNull(during)
            assertNull(recorder.recordedLines().first { it.type == "segment" && it.segmentId == 40 }.segmentEntries!![1].azimuth)
            recorder.noteLiveSegment(41)
            recorder.addBreadcrumb(Clocks(2, 2_000L), crumb)
            recorder.addPosition(Clocks(3, 3_000L), tracking, adoptSegment = false)
            val posed = recorder.recordedLines().last { it.type == "position" }
            assertEquals(41, posed.segmentId)
            assertNull(posed.breadcrumb)
            recorder.addHeading(Clocks(4, 4_000L), 0.2, 0.01)
            assertEquals(41, recorder.recordedLines().last { it.type == "heading" }.segmentId)
            val closing = recorder.addNorthAlignment(Clocks(5, 5_000L), 41, 0.3, 0.02)
            assertNotNull(closing)
            assertNull(recorder.recordedLines().first { it.type == "segment" && it.segmentId == 41 }.segmentEntries!![1].azimuth)
            recorder.noteLiveSegment(null)
            recorder.addPosition(Clocks(6, 6_000L), tracking, adoptSegment = false)
            recorder.addGpsFix(Clocks(7, 7_000L), LocationSnapshot(gps = fix))
            recorder.addHeading(Clocks(8, 8_000L), 0.4, 0.01)
            recorder.addUwb(Clocks(9, 9_000L), UwbSighting(address = "peer-1", distanceM = 3.0))
            recorder.addModuleRange(Clocks(10, 10_000L), parseModuleLine("P0,0200,400cm,1dB")!!)
            recorder.addBreadcrumb(Clocks(11, 11_000L), crumb)
            val orphan = recorder.addNorthAlignment(Clocks(12, 12_000L), 42, 0.1, 0.01)
            assertEquals(42, orphan)
            val lines = recorder.recordedLines()
            val blocks = lines.filter { it.type == "segment" }
            assertNull(blocks.first { it.segmentId == 40 }.segmentEntries!![1].azimuth)
            assertNull(blocks.first { it.segmentId == 41 }.segmentEntries!![1].azimuth)
            assertTrue(blocks.none { it.segmentEntries?.getOrNull(1)?.generation == 42 })
            assertTrue(lines.none { it.type == "breadcrumb" || it.type == "gps" })
            assertNull(lines.last { it.type == "position" }.segmentId)
            assertNull(lines.last { it.type == "gnss" }.segmentId)
            assertNull(lines.last { it.type == "heading" }.segmentId)
            assertNull(lines.last { it.type == "uwb" }.segmentId)
            assertNull(lines.last { it.type == "uwb_range" }.segmentId)
            assertTrue(lines.none { it.breadcrumb != null })
            assertEquals(41, lines.first { it.type == "position" }.segmentId)
            recorder.close()
        } finally {
            if (::recorder.isInitialized) recorder.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun bridgeTimeUsesTheLastFixAndOmitsAMissingOne() {
        val root = TestTemp.create("segment-bridge-time")
        lateinit var recorder: WalkRecorder
        try {
            val pose = ArPose(1.0, 0.0, 2.0, 0.0, 0.0, 0.0, 1.0)
            recorder = anchoredRecorder(root)
            recorder.noteLiveSegment(40)
            recorder.noteLiveSegment(41)
            val empty = recorder.recordedLines().first { it.type == "segment" && it.segmentId == 41 }
            assertNull(empty.segmentEntries!![7].x)
            assertNull(empty.segmentEntries!![7].timeUs)
            recorder.addPosition(
                Clocks(3, 3_000L),
                LocationSnapshot(arcore = ArFix("TRACKING", 41, pose), goodSource = "arcore"),
            )
            recorder.noteLiveSegment(42)
            val opened = recorder.recordedLines().first { it.type == "segment" && it.segmentId == 42 }
            val bridge = opened.segmentEntries!![7]
            assertNull(bridge.x)
            assertNull(bridge.y)
            assertNull(bridge.z)
            assertNull(bridge.timeUs)
            assertFalse(opened.segmentEntries!![3].hasPosition())
            assertFalse(bridge.hasPosition())
            recorder.close()
        } finally {
            if (::recorder.isInitialized) recorder.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun aLiveAnchorDropsAPeerByItsHelloHash() {
        val hello = "0011223344556677"
        val other = "8899aabbccddeeff"
        val session = "AABB"
        val root = TestTemp.create("uwb-hello-drop")
        lateinit var recorder: WalkRecorder
        try {
            recorder = anchoredRecorder(root)
            recorder.venueForLevel = {
                VenueMap(
                    emptyList(),
                    emptyList(),
                    emptyList(),
                    entries = listOf(
                        VenueEntry(id = "u", mapId = "L", x = 4.0, y = 0.0, sigmaH = 0.3, kind = "surveyed", uwb = hello),
                        VenueEntry(id = "v", mapId = "L", x = 8.0, y = 1.0, sigmaH = 0.3, kind = "surveyed", uwb = other),
                    ),
                )
            }
            recorder.armUwbProbes(setOf(session), 0L, setOf(session))
            recorder.addUwb(Clocks(1, 0L), UwbSighting(address = hello, distanceM = 3.0))
            recorder.armUwbProbes(setOf(session), 1_000_000_000L, setOf(session))
            assertTrue(offerHas(recorder.lastAnchorOffer, 4.0, 0.0, 3.0))
            recorder.armUwbProbes(setOf(hello, other), 2_000_000_000L, setOf(hello, other))
            recorder.addUwb(Clocks(2, 2_000_000L), UwbSighting(address = hello, distanceM = 3.0))
            recorder.addUwb(Clocks(3, 3_000_000L), UwbSighting(address = other, distanceM = 5.0))
            recorder.armUwbProbes(setOf(hello, other), 4_000_000_000L, setOf(hello, other))
            assertTrue(offerHas(recorder.lastAnchorOffer, 4.0, 0.0, 3.0))
            assertTrue(offerHas(recorder.lastAnchorOffer, 8.0, 1.0, 5.0))
            recorder.addUwb(Clocks(4, 4_000_000L), UwbSighting(address = other, distanceM = 5.0))
            recorder.armUwbProbes(setOf(other), 5_000_000_000L, setOf(other))
            assertEquals(4, recorder.lastAnchorOffer.size)
            assertFalse(offerHas(recorder.lastAnchorOffer, 4.0, 0.0, 3.0))
            assertTrue(offerHas(recorder.lastAnchorOffer, 8.0, 1.0, 5.0))
            recorder.close()
        } finally {
            if (::recorder.isInitialized) recorder.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun aPhoneRangeWithoutAHelloHashIsNotTheSessionAddress() {
        assertNull(phoneWalkAddress("AABB", emptyMap()))
        assertEquals("0011223344556677", phoneWalkAddress("AABB", mapOf("AABB" to "0011223344556677")))
    }

    @Test
    fun aPhoneRangeWaitsForTheHelloHashAndIsStoredUnderIt() {
        val early = PhoneHelloBook()
        val range = HeldPhoneRange(1.5, 10.0, -2.0)
        assertNull(early.takeHash("AABB", range))
        assertTrue(early.noteHello("radio", "0011223344556677").isEmpty())
        val released = early.noteSession("radio", "AABB")
        assertEquals("0011223344556677", released.single().hello)
        assertNotEquals("AABB", released.single().hello)
        assertEquals("AABB", released.single().session)
        assertEquals(1.5, released.single().ranges.single().distanceM!!, 0.0)
        assertEquals(10.0, released.single().ranges.single().azimuthDeg!!, 0.0)
        assertFalse(early.isWaiting("AABB"))
        assertEquals("0011223344556677", early.takeHash("AABB", HeldPhoneRange(2.0, null, null)))
        assertEquals(setOf("0011223344556677"), early.hellosFor(listOf("AABB", "CCDD")))
        assertTrue(early.hellosFor(listOf("CCDD")).isEmpty())

        val late = PhoneHelloBook()
        late.noteSession("radio", "CCDD")
        assertNull(late.takeHash("CCDD", HeldPhoneRange(4.0, 1.0, 2.0)))
        val afterHello = late.noteHello("radio", "aabbccddeeff0011")
        assertEquals("aabbccddeeff0011", afterHello.single().hello)
        assertEquals(4.0, afterHello.single().ranges.single().distanceM!!, 0.0)
        assertNotEquals("CCDD", afterHello.single().hello)
    }

    @Test
    fun helloAndRangeMeetUnderTheLockOnce() {
        repeat(200) {
            val book = PhoneHelloBook()
            val range = HeldPhoneRange(1.0, null, null)
            val start = CountDownLatch(1)
            val done = CountDownLatch(2)
            val taken = AtomicReference<String?>("unset")
            val released = AtomicReference<List<ReleasedPhoneRanges>>()
            val taker = Thread {
                start.await()
                taken.set(book.takeHash("EEFF", range))
                done.countDown()
            }
            val hello = Thread {
                start.await()
                book.noteSession("radio", "EEFF")
                released.set(book.noteHello("radio", "aabbccddeeff0011"))
                done.countDown()
            }
            taker.start()
            hello.start()
            start.countDown()
            assertTrue(done.await(2, TimeUnit.SECONDS))
            val viaTake = taken.get()
            val viaRelease = released.get()?.singleOrNull()?.hello
            val hits = listOf(viaTake, viaRelease).count { it == "aabbccddeeff0011" }
            assertEquals(1, hits)
            assertNotEquals("EEFF", viaTake)
            if (viaRelease != null) {
                assertEquals("aabbccddeeff0011", viaRelease)
                assertEquals(1.0, released.get()!!.single().ranges.single().distanceM!!, 0.0)
            }
        }
    }

    @Test
    fun segmentEntriesFollowEachSourceAndLossLeavesTheStartBlock() {
        val root = TestTemp.create("segment-sources")
        lateinit var recorder: WalkRecorder
        try {
            val origin = Fix(lat = 37.0, lon = -122.0, accuracyM = 4.0, timeMs = 1_000L)
            val later = origin.copy(lat = 37.001, timeMs = 2_000L)
            val afterLoss = origin.copy(lat = 37.002, timeMs = 3_000L)
            val pose = ArPose(1.5, 0.2, -3.0, 0.0, 0.0, 0.0, 1.0)
            val tracking = LocationSnapshot(
                arcore = ArFix("TRACKING", 40, pose, phoneTopYaw = 0.4),
                goodSource = "arcore",
            )
            recorder = anchoredRecorder(root)
            recorder.addGpsFix(Clocks(2, 2_000L), LocationSnapshot(gps = origin))
            recorder.addPosition(Clocks(3, 3_000L), tracking)
            recorder.addGpsFix(Clocks(4, 4_000L), LocationSnapshot(gps = later))
            recorder.addNorthAlignment(Clocks(5, 5_000L), 40, 0.25, 0.01)
            val steps = LocationSnapshot(steps = StepSample(1L, null, 0.7, 6.0, 7.0))
            recorder.stageScan(Clocks(6, 6_000L), listOf(BssidObs("aa:aa:aa:aa:aa:01", -40, 2412, 1L)), steps)
            recorder.noteScanRanging()
            recorder.noteRtt(
                Clocks(7, 7_000L),
                "aa:aa:aa:aa:aa:01",
                RttFix(status = "success", distanceM = 2.5, distanceStddevM = 0.2),
                steps,
            )
            recorder.commitStaged()
            recorder.addUwb(
                Clocks(8, 8_000L),
                UwbSighting(address = "0011223344556677", distanceM = 3.0, azimuthDeg = 12.0),
            )
            recorder.addModuleRange(Clocks(9, 9_000L), parseModuleLine("P0,0200,400cm,1dB")!!)
            recorder.addMark(
                Clocks(10, 10_000L),
                "door",
                LocationSnapshot(steps = StepSample(2L, null, 0.7, 8.0, 9.0), heading = 0.55),
            )
            val next = LocationSnapshot(
                arcore = ArFix("TRACKING", 41, ArPose(0.1, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0), phoneTopYaw = 1.2),
                goodSource = "arcore",
            )
            recorder.addPosition(Clocks(11, 11_000L), next)
            recorder.addPosition(Clocks(12, 12_000L), LocationSnapshot(arcore = ArFix("STOPPED", 41, pose)))
            recorder.noteLiveSegment(null)
            recorder.addGpsFix(Clocks(13, 13_000L), LocationSnapshot(gps = afterLoss))
            val blocks = recorder.recordedLines().filter { it.type == "segment" }
            val start = blocks.first { it.segmentId == 0 }.segmentEntries!!
            val live = blocks.first { it.segmentId == 40 }.segmentEntries!!
            val restarted = blocks.first { it.segmentId == 41 }.segmentEntries!!
            assertEquals(9, start.size)
            assertNull(start[0].x)
            assertNull(start[0].y)
            assertNull(start[0].lat)
            assertNull(start[0].lon)
            assertTrue(start.drop(1).all { !it.hasPosition() && it.azimuth == null })
            assertNull(live[0].lat)
            assertNull(live[0].x)
            assertNull(live[1].azimuth)
            assertNull(live[1].generation)
            assertTrue(!live[2].hasPosition())
            assertNull(live[3].azimuth)
            assertTrue(!live[3].hasPosition())
            assertTrue(!live[4].hasPosition())
            assertTrue(!live[5].hasPosition())
            assertTrue(!live[8].hasPosition())
            assertNull(restarted[7].x)
            assertNull(restarted[7].y)
            assertNull(restarted[7].z)
            assertNull(restarted[7].azimuth)
            assertNull(start[0].lat)
            assertNull(live[0].lat)
            recorder.close()
        } finally {
            if (::recorder.isInitialized) recorder.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun anEbyteRangeStaysUntilALaterReportPassesIt() {
        val firstRoot = TestTemp.create("ebyte-loop")
        val secondRoot = TestTemp.create("ebyte-loop-again")
        lateinit var first: WalkRecorder
        lateinit var second: WalkRecorder
        try {
            first = anchoredRecorder(firstRoot)
            assertEquals(0, first.lastAnchorOffer.size)
            first.venueForLevel = { threeEbyte() }
            assertEbyteLoop(first)
            first.close()
            second = anchoredRecorder(secondRoot)
            assertEquals(0, second.lastAnchorOffer.size)
            second.venueForLevel = { threeEbyte() }
            assertEbyteLoop(second)
            second.close()
        } finally {
            if (::first.isInitialized) first.close()
            if (::second.isInitialized) second.close()
            firstRoot.deleteRecursively()
            secondRoot.deleteRecursively()
        }
    }

    @Test
    fun aReportInSlotOrderKeepsATargetTheModuleDidNotSkip() {
        val root = TestTemp.create("ebyte-slot-order")
        lateinit var recorder: WalkRecorder
        try {
            recorder = anchoredRecorder(root)
            recorder.venueForLevel = { threeEbyte() }
            val slots = checkNotNull(filledSlots(listOf("ebyte:0002", "ebyte:0001", "ebyte:0003")))
            assertEquals(listOf("0001", "0002", "0003", "0001", "0002"), slots)
            fun range(hex: String, cm: Int): ModuleRange {
                val printed = hex.substring(2, 4) + hex.substring(0, 2)
                return parseModuleLine("P0,$printed,${cm}cm,1dB")!!
            }
            val once = ArrayList<String>()
            for (hex in slots) {
                if (hex in once) break
                once += hex
            }
            var n = 1L
            for (hex in once) {
                recorder.addModuleRange(Clocks(n, n * 1_000L), range(hex, hex.takeLast(1).toInt() * 100))
                n += 1
            }
            assertEquals(12, recorder.lastAnchorOffer.size)
            assertTrue(offerHas(recorder.lastAnchorOffer, 1.0, 0.0, 1.0))
            assertTrue(offerHas(recorder.lastAnchorOffer, 2.0, 0.0, 2.0))
            assertTrue(offerHas(recorder.lastAnchorOffer, 3.0, 0.0, 3.0))
            val again = slots[once.size]
            assertEquals(once[0], again)
            recorder.addModuleRange(Clocks(n, n * 1_000L), range(again, 150))
            assertEquals(12, recorder.lastAnchorOffer.size)
            assertTrue(offerHas(recorder.lastAnchorOffer, 2.0, 0.0, 2.0))
            assertTrue(offerHas(recorder.lastAnchorOffer, 3.0, 0.0, 3.0))
            assertTrue(offerHas(recorder.lastAnchorOffer, 1.0, 0.0, 1.5))
            recorder.close()
        } finally {
            if (::recorder.isInitialized) recorder.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun aHeadingIsStoredOnFiveDegreesOrOnceASecond() {
        val root = TestTemp.create("heading-record")
        lateinit var recorder: WalkRecorder
        try {
            recorder = anchoredRecorder(root)
            assertTrue(recorder.addHeading(Clocks(1, 0L), 0.0, 0.01) > 0)
            assertEquals(0, recorder.addHeading(Clocks(2, 100_000L), Math.toRadians(4.0), 0.01))
            assertTrue(recorder.addHeading(Clocks(3, 200_000L), Math.toRadians(5.0), 0.01) > 0)
            assertEquals(0, recorder.addHeading(Clocks(4, 700_000L), Math.toRadians(5.0), 0.01))
            assertTrue(
                recorder.addHeading(Clocks(5, 200_000L + WalkConstants.HEADING_RECORD_US), Math.toRadians(5.0), 0.01) > 0,
            )
            assertEquals(3, recorder.recordedLines().count { it.type == "heading" })
            val heading = RecordedLine(
                seq = 1,
                type = "heading",
                device = "d",
                run = "r",
                level = "L",
                clocks = Clocks(1, 1),
                location = LocationSnapshot(
                    steps = StepSample(1L, 0.0, 0.75, 1.0, 2.0),
                    goodSource = "steps",
                ),
            )
            assertTrue(openingRefs(listOf(heading)).isEmpty())
            assertEquals(2_000_000_000L, WalkConstants.SOURCE_MAX_AGE_NS)
            recorder.close()
        } finally {
            if (::recorder.isInitialized) recorder.close()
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
    fun theSameAddressesInAnyOrderFillOneSortedCycle() {
        val cycle = listOf("0002", "0003", "0004", "0002", "0003")
        assertEquals(cycle, filledSlots(listOf("ebyte:0004", "0002", "ebyte:0003")))
        assertEquals(cycle, filledSlots(listOf("0003", "0004", "0002")))
        assertEquals(
            listOf("0002", "0005", "0002", "0005", "0002"),
            filledSlots(listOf("0005", "ebyte:0002")),
        )
        val ready = StoredModule(ModuleRole.BASE, cycle, 5, 80, "0001")
        val reversed = listOf("ebyte:0004", "0003", "ebyte:0002")
        assertTrue(slotPlan(ready, reversed) is SlotPlan.Skip)
        val skipped = walkPlan(ready, reversed, "0021") as WalkPlan.Skip
        assertEquals(listOf("0002", "0003", "0004"), skipped.anchors)
        val storedBackwards = StoredModule(
            ModuleRole.BASE,
            listOf("0004", "0003", "0002", "0004", "0003"),
            5,
            80,
            "0001",
        )
        val rewrite = walkPlan(storedBackwards, listOf("0002", "0004", "0003"), "0021") as WalkPlan.Write
        assertEquals(listOf("AT+DSTADDR=00020003000400020003"), rewrite.commands)
        assertEquals(listOf("0002", "0003", "0004"), rewrite.anchors)
        val plans = plansInOrder(listOf(storedBackwards to listOf("0004", "0002", "0003")))
        assertEquals(listOf("AT+DSTADDR=00020003000400020003"), (plans.single() as SlotPlan.Write).commands)

        fun obs(ssid: String) = BssidObs("aa:aa:aa:aa:aa:01", -40, 2412, 1L, ssid = ssid)
        val scan = listOf(
            obs("uwb00F0"),
            obs("uwb00E0"),
            obs("uwb00D0"),
            obs("uwb00C0"),
            obs("uwb00B0"),
            obs("uwb0002"),
        )
        assertEquals(listOf("00F0", "00E0", "00D0", "00C0", "00B0"), heardModuleTargets(scan))
        assertEquals(
            listOf("ebyte:0002", "ebyte:00B0", "ebyte:00C0", "ebyte:00D0", "ebyte:00E0"),
            moduleDeviceList(emptyList(), scan),
        )
        val venue = listOf(place("b", "ebyte:00B2"), place("a", "ebyte:00A1"))
        assertEquals(listOf("00B2", "00A1"), usableAnchors(venue))
        assertEquals(listOf("ebyte:00A1", "ebyte:00B2"), moduleDeviceList(venue, scan))
    }

    @Test
    fun aConfigureWritesFiveSlotsAtIntv80AndRn5() {
        val got = ArrayList<ModuleRange>()
        val written = listOf("0002", "0003", "0002", "0003", "0002")
        val port = ScriptPort(
            queryReplies(role = 0, slots = List(5) { "0000" }, rn = 1, intv = 500) +
                List(5) { "+OK\r\n" } +
                listOf("+OK\r\nP4,0200,885cm,2dB\r\n") +
                queryReplies(role = 1, slots = written, rn = 5, intv = 80, source = "0001") +
                listOf("+OK\r\n"),
        )
        val session = ModuleSession(port, { got += it }, nowMs = { 0L })
        assertTrue(session.configure(listOf("ebyte:0002", "ebyte:0003"), 0L, MapMemory()))
        assertEquals(
            readCommands() + listOf(
                "AT+ROLE=1",
                "AT+SRCADDR=0001",
                "AT+DSTADDR=00020003000200030002",
                "AT+RESPONDER_NUM=5",
                "AT+INTV=80",
                "AT+RESET",
            ) + readCommands() + listOf("AT+EXIT"),
            port.sent,
        )
        assertEquals(1, port.sent.count { it == "AT+RESET" })
        assertEquals(1, got.size)
        assertEquals("ebyte:0002", got[0].address)
        assertEquals(885, got[0].distanceCm)
    }

    @Test
    fun aMatchingConnectDoesNotResetAndARefusalDoesNotReset() {
        val memory = keptProfile()
        val match = ScriptPort(
            queryReplies(role = 1, slots = List(5) { "0002" }, rn = 5, intv = 80, source = "0001") + listOf("+OK\r\n"),
        )
        val session = ModuleSession(match, {}, nowMs = { 0L })
        assertTrue(session.configure(listOf("ebyte:0002"), 0L, memory = memory))
        assertEquals("AT+EXIT", match.sent.last())
        assertFalse(match.sent.contains("AT+RESET"))
        assertFalse(match.sent.any { it.startsWith("AT+DSTADDR=") && it != "AT+DSTADDR=?" })
        assertFalse(match.sent.any { it.startsWith("AT+INTV=") && it != "AT+INTV=?" })
        assertFalse(match.sent.any { it.startsWith("AT+RESPONDER_NUM=") && it != "AT+RESPONDER_NUM=?" })
        assertFalse(match.sent.any { it.startsWith("AT+ROLE=") && it != "AT+ROLE=?" })
        assertFalse(match.sent.any { it.startsWith("AT+SRCADDR=") && it != "AT+SRCADDR=?" })
        assertEquals("0021", memory.profile("")?.source)

        val refused = ScriptPort(
            queryReplies(role = 1, slots = List(5) { "0000" }, rn = 1, intv = 500) +
                listOf("+ERROR 2\r\n", "+OK\r\n"),
        )
        val refusedSession = ModuleSession(refused, {}, nowMs = { 0L })
        assertFalse(refusedSession.configure(listOf("0002", "0003"), 0L, MapMemory()))
        assertEquals("AT+EXIT", refused.sent.last())
        assertFalse(refused.sent.contains("AT+RESET"))
        assertFalse(refused.sent.any { it.startsWith("AT+INTV=") && it != "AT+INTV=?" })
        assertFalse(refused.sent.any { it.startsWith("AT+RESPONDER_NUM=") && it != "AT+RESPONDER_NUM=?" })
        assertFalse(refusedSession.lastRefused())
    }

    @Test
    fun aResetErrorLeavesAtModeAndAResetOkDoesNot() {
        val errorPort = ScriptPort(
            queryReplies(role = 0, slots = List(5) { "0000" }, rn = 1, intv = 500) +
                List(5) { "+OK\r\n" } +
                listOf("+ERROR\r\n", "+OK\r\n"),
        )
        val errorSession = ModuleSession(errorPort, {}, nowMs = { 0L })
        assertFalse(errorSession.configure(listOf("ebyte:0002", "ebyte:0003"), 0L, MapMemory()))
        assertFalse(errorSession.lastRefused())
        assertEquals(false, errorSession.lastDetail()?.resetSent)
        assertEquals(
            readCommands() + listOf(
                "AT+ROLE=1",
                "AT+SRCADDR=0001",
                "AT+DSTADDR=00020003000200030002",
                "AT+RESPONDER_NUM=5",
                "AT+INTV=80",
                "AT+RESET",
                "AT+EXIT",
            ),
            errorPort.sent,
        )
        assertEquals(1, errorPort.sent.count { it == "+++" })
    }

    @Test
    fun aResetWithNoReplyLeavesAtMode() {
        val port = TimedPort(
            queryReplies(role = 0, slots = List(5) { "0000" }, rn = 1, intv = 500) +
                List(5) { "+OK\r\n" },
        )
        val session = ModuleSession(port, {}, nowMs = { port.now })
        assertFalse(session.configure(listOf("ebyte:0002", "ebyte:0003"), 0L, MapMemory()))
        assertFalse(session.lastRefused())
        assertEquals(false, session.lastDetail()?.resetSent)
        assertEquals(
            readCommands() + listOf(
                "AT+ROLE=1",
                "AT+SRCADDR=0001",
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
    fun aHaltAfterResetIsSentOwesRestoreAndAMissedReadBackDoesNotSetTheFlag() {
        var cut = false
        val port = TimedPort(
            queryReplies(role = 0, slots = List(5) { "0000" }, rn = 1, intv = 500) +
                List(5) { "+OK\r\n" } +
                listOf("+OK\r\n"),
            onWrite = { if (it.sent.lastOrNull() == "AT+RESET") cut = true },
        )
        val session = ModuleSession(port, {}, nowMs = { port.now })
        session.halt = { cut }
        assertFalse(session.configure(listOf("ebyte:0002", "ebyte:0003"), 0L, MapMemory()))
        val detail = session.lastDetail()
        assertEquals(false, detail?.ok)
        assertEquals(false, detail?.resetDone)
        assertEquals(true, detail?.resetSent)
        assertEquals("failed", detail?.label)
        val resetAt = port.sent.indexOf("AT+RESET")
        assertTrue(resetAt > 0)
        assertEquals("AT+EXIT", port.sent[resetAt + 1])
        assertEquals(1, port.sent.count { it == "+++" })
        assertTrue(stopOwesRestore(baseLive = false, resetSent = true))
        assertTrue(stopOwesRestore(baseLive = true, resetSent = false))
        assertFalse(stopOwesRestore(baseLive = false, resetSent = false))
        val memory = MapMemory()
        noteStopRecord(memory, "usb-1", StopRestore.MISSED, nowMs = 40L)
        assertFalse(memory.needsRestore("usb-1"))
        assertNull(memory.baseAtMs("usb-1"))

        val early = TimedPort(queryReplies(role = 0, slots = List(5) { "0000" }, rn = 1, intv = 500))
        val earlySession = ModuleSession(early, {}, nowMs = { early.now })
        earlySession.halt = { true }
        assertFalse(earlySession.configure(listOf("ebyte:0002"), 0L, MapMemory()))
        assertEquals(false, earlySession.lastDetail()?.resetSent)
        assertFalse(early.sent.contains("AT+RESET"))

        var afterWrite = false
        val mid = TimedPort(
            queryReplies(role = 0, slots = List(5) { "0000" }, rn = 1, intv = 500) + List(5) { "+OK\r\n" },
            onWrite = { if (it.sent.lastOrNull() == "AT+INTV=80") afterWrite = true },
        )
        val midSession = ModuleSession(mid, {}, nowMs = { mid.now })
        midSession.halt = { afterWrite }
        assertFalse(midSession.configure(listOf("ebyte:0002", "ebyte:0003"), 0L, MapMemory()))
        assertEquals(false, midSession.lastDetail()?.resetSent)
        assertFalse(mid.sent.contains("AT+RESET"))
    }

    @Test
    fun aFailedConfigureIsReadAgainAndASuccessStaysForThatOpen() {
        val blanks = queryReplies(role = 1, slots = List(5) { "0000" }, rn = 1, intv = 500)
        val written = listOf("0002", "0003", "0002", "0003", "0002")
        val port = TimedPort(
            blanks + List(4) { "+OK\r\n" } + listOf("+ERROR\r\n", "+OK\r\n") +
                blanks + List(4) { "+OK\r\n" } + listOf("+OK\r\n") +
                queryReplies(role = 1, slots = written, rn = 5, intv = 80, source = "0001") +
                listOf("+OK\r\n"),
        )
        val devices = ModuleDevices()
        devices.setDevices(listOf("ebyte:0002", "ebyte:0003"))
        val session = ModuleSession(port, {}, nowMs = { port.now })
        devices.applyDevices(session, 0L, 1L, MapMemory())
        assertEquals("AT+RESET", port.sent[port.sent.lastIndex - 1])
        assertEquals("AT+EXIT", port.sent.last())
        val afterError = port.sent.size
        val failedAt = port.now
        devices.applyDevices(session, 0L, 1L, MapMemory())
        assertEquals(afterError, port.sent.size)
        port.now = failedAt + 4_999L
        devices.applyDevices(session, 0L, 1L, MapMemory())
        assertEquals(afterError, port.sent.size)
        port.now = failedAt + 5_000L
        devices.applyDevices(session, 0L, 1L, MapMemory())
        assertEquals(
            readCommands() + listOf(
                "AT+SRCADDR=0001",
                "AT+DSTADDR=00020003000200030002",
                "AT+RESPONDER_NUM=5",
                "AT+INTV=80",
                "AT+RESET",
            ) + readCommands() + listOf("AT+EXIT"),
            port.sent.subList(afterError, port.sent.size),
        )
        val applied = port.sent.size
        devices.applyDevices(session, 0L, 1L, MapMemory())
        assertEquals(applied, port.sent.size)
    }

    @Test
    fun aMissingReplyWaitsFiveSecondsWithoutAnotherPlusPlus() {
        val silent = TimedPort(emptyList())
        val silentDevices = ModuleDevices()
        silentDevices.setDevices(listOf("ebyte:0002"))
        val silentSession = ModuleSession(silent, {}, nowMs = { silent.now })
        silentDevices.applyDevices(silentSession, 0L, 1L, MapMemory())
        assertEquals(listOf("+++"), silent.sent)
        val silentFailed = silent.now
        silentDevices.applyDevices(silentSession, 0L, 1L, MapMemory())
        silent.now = silentFailed + 4_999L
        silentDevices.applyDevices(silentSession, 0L, 1L, MapMemory())
        assertEquals(listOf("+++"), silent.sent)
        silent.now = silentFailed + 5_000L
        silentDevices.applyDevices(silentSession, 0L, 1L, MapMemory())
        assertEquals(listOf("+++", "+++"), silent.sent)

        val dropped = TimedPort(listOf("AT_MODE\r\n"))
        val droppedDevices = ModuleDevices()
        droppedDevices.setDevices(listOf("ebyte:0002"))
        val droppedSession = ModuleSession(dropped, {}, nowMs = { dropped.now })
        droppedDevices.applyDevices(droppedSession, 0L, 1L, MapMemory())
        assertEquals(listOf("+++", "AT+VERSION", "AT+EXIT"), dropped.sent)
        assertFalse(droppedSession.lastRefused())
        val droppedFailed = dropped.now
        droppedDevices.applyDevices(droppedSession, 0L, 1L, MapMemory())
        dropped.now = droppedFailed + 4_999L
        droppedDevices.applyDevices(droppedSession, 0L, 1L, MapMemory())
        assertEquals(3, dropped.sent.size)
        dropped.now = droppedFailed + 5_000L
        droppedDevices.applyDevices(droppedSession, 0L, 1L, MapMemory())
        assertEquals("+++", dropped.sent[3])
    }

    @Test
    fun aNewDeviceListOrOpenTriesDuringTheWait() {
        val port = TimedPort(emptyList())
        val devices = ModuleDevices()
        devices.setDevices(listOf("ebyte:0002"))
        val session = ModuleSession(port, {}, nowMs = { port.now })
        devices.applyDevices(session, 0L, 1L, MapMemory())
        assertEquals(listOf("+++"), port.sent)
        val failedAt = port.now
        devices.applyDevices(session, 0L, 1L, MapMemory())
        assertEquals(1, port.sent.size)
        devices.applyDevices(session, 0L, 2L, MapMemory())
        assertEquals(listOf("+++", "+++"), port.sent)
        val secondFailure = port.now
        assertTrue(secondFailure < failedAt + 5_000L)
        devices.applyDevices(session, 0L, 2L, MapMemory())
        assertEquals(2, port.sent.size)
        devices.setDevices(listOf("ebyte:0003"))
        devices.applyDevices(session, 0L, 2L, MapMemory())
        assertEquals(listOf("+++", "+++", "+++"), port.sent)
    }

    @Test
    fun aNewOpenReadsAgainAfterTheSameListEpochWasApplied() {
        val match = queryReplies(role = 1, slots = List(5) { "0002" }, rn = 5, intv = 80, source = "0001") +
            listOf("+OK\r\n")
        val port = TimedPort(match + match)
        val devices = ModuleDevices()
        val memory = keptProfile()
        devices.setDevices(listOf("ebyte:0002"))
        val session = ModuleSession(port, {}, nowMs = { port.now })
        devices.applyDevices(session, 0L, 1L, memory = memory)
        assertEquals("AT+EXIT", port.sent.last())
        assertFalse(port.sent.contains("AT+RESET"))
        assertFalse(port.sent.any { it.startsWith("AT+DSTADDR=") && it != "AT+DSTADDR=?" })
        assertFalse(port.sent.any { it.startsWith("AT+INTV=") && it != "AT+INTV=?" })
        assertFalse(port.sent.any { it.startsWith("AT+RESPONDER_NUM=") && it != "AT+RESPONDER_NUM=?" })
        val once = port.sent.size
        devices.applyDevices(session, 0L, 1L, memory = memory)
        assertEquals(once, port.sent.size)
        devices.applyDevices(session, 0L, 2L, memory = memory)
        assertEquals(once * 2, port.sent.size)
        assertEquals("AT+EXIT", port.sent.last())
        assertFalse(port.sent.contains("AT+RESET"))
    }

    @Test
    fun aRefusalDoesNotResetOrQueryAgainOnThatOpen() {
        val blanks = queryReplies(role = 1, slots = List(5) { "0000" }, rn = 1, intv = 500)
        val written = List(5) { "0002" }
        val match = queryReplies(role = 1, slots = written, rn = 5, intv = 80, source = "0001") + listOf("+OK\r\n")
        val port = TimedPort(
            blanks + listOf("+OK\r\n") +
                blanks + listOf("+OK\r\n") +
                blanks + List(4) { "+OK\r\n" } + listOf("+OK\r\n") +
                queryReplies(role = 1, slots = written, rn = 5, intv = 80, source = "0001") +
                listOf("+OK\r\n") +
                match,
        )
        val devices = ModuleDevices()
        val memory = MapMemory()
        devices.setDevices(listOf("0002", "0003", "0004", "0005", "0006", "0007"))
        val session = ModuleSession(port, {}, nowMs = { port.now })
        devices.applyDevices(session, 0L, 1L, memory = memory)
        assertTrue(session.lastRefused())
        assertEquals(WalkRefuse.TOO_MANY, session.lastDetail()?.reason)
        assertEquals("AT+EXIT", port.sent.last())
        assertFalse(port.sent.contains("AT+RESET"))
        assertFalse(port.sent.any { it.startsWith("AT+INTV=") && it != "AT+INTV=?" })
        assertFalse(port.sent.any { it.startsWith("AT+RESPONDER_NUM=") && it != "AT+RESPONDER_NUM=?" })
        val held = port.sent.size
        devices.applyDevices(session, 0L, 1L, memory = memory)
        assertEquals(held, port.sent.size)
        devices.applyDevices(session, 0L, 2L, memory = memory)
        assertTrue(port.sent.size > held)
        assertEquals("AT+EXIT", port.sent.last())
        assertFalse(port.sent.contains("AT+RESET"))
        val reread = port.sent.size
        devices.applyDevices(session, 0L, 2L, memory = memory)
        assertEquals(reread, port.sent.size)
        devices.setDevices(listOf("ebyte:0002"))
        devices.applyDevices(session, 0L, 2L, memory = memory)
        assertEquals(
            readCommands() + listOf(
                "AT+SRCADDR=0001",
                "AT+DSTADDR=00020002000200020002",
                "AT+RESPONDER_NUM=5",
                "AT+INTV=80",
                "AT+RESET",
            ) + readCommands() + listOf("AT+EXIT"),
            port.sent.subList(reread, port.sent.size),
        )
        val applied = port.sent.size
        devices.applyDevices(session, 0L, 2L, memory = memory)
        assertEquals(applied, port.sent.size)
        devices.applyDevices(session, 0L, 3L, memory = memory)
        assertEquals("AT+EXIT", port.sent.last())
        assertEquals(1, port.sent.count { it == "AT+RESET" })
        assertFalse(session.lastRefused())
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
        lateinit var recorder: WalkRecorder
        try {
            recorder = WalkRecorder(DirectoryRuns(File(root, "runs")), LevelCatalog(File(root, "levels.json")), "d")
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
            if (::recorder.isInitialized) recorder.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun commandsAllowedTakesRoleAndSourceAndRejectsTheClosedSet() {
        val own = "0021"
        assertTrue(
            commandsAllowed(
                listOf(
                    "AT+ROLE=0",
                    "AT+ROLE=1",
                    "AT+SRCADDR=0001",
                    "AT+SRCADDR=0021",
                    "AT+DSTADDR=00020003000200030002",
                    "AT+RESPONDER_NUM=5",
                    "AT+INTV=80",
                ),
                own,
            ),
        )
        assertTrue(commandsAllowed(listOf("AT+DSTADDR=00010000000000000000"), own))
        assertFalse(commandsAllowed(listOf("AT+SLEEP=1")))
        assertFalse(commandsAllowed(listOf("AT+RESTORE")))
        assertFalse(commandsAllowed(listOf("AT+BAUD=115200")))
        assertFalse(commandsAllowed(listOf("AT+POWER=10")))
        assertFalse(commandsAllowed(listOf("AT+CH=9")))
        assertFalse(commandsAllowed(listOf("AT+RESPONDER_NUM=4")))
        assertFalse(commandsAllowed(listOf("AT+INTV=70")))
        assertFalse(commandsAllowed(listOf("AT+SRCADDR=0003"), own))
        assertFalse(commandsAllowed(listOf("AT+ROLE=2")))
    }

    @Test
    fun aWalkPlanWritesOnlyWhatDiffersAndRefusesBeforeAnyCommand() {
        val anchors = listOf("ebyte:0002", "ebyte:0003")
        val ready = StoredModule(ModuleRole.BASE, listOf("0002", "0003", "0002", "0003", "0002"), 5, 80, "0001")
        assertTrue(walkPlan(ready, anchors, "0021") is WalkPlan.Skip)
        val tag = StoredModule(ModuleRole.TAG, List(5) { "0000" }, 1, 500, "0021")
        val write = walkPlan(tag, anchors, "0021") as WalkPlan.Write
        assertEquals(
            listOf(
                "AT+ROLE=1",
                "AT+SRCADDR=0001",
                "AT+DSTADDR=00020003000200030002",
                "AT+RESPONDER_NUM=5",
                "AT+INTV=80",
            ),
            write.commands,
        )
        assertEquals(WalkRefuse.VERSION, (walkPlan(tag.copy(version = "7530-0-10"), anchors, "0021") as WalkPlan.Refuse).reason)
        assertEquals(WalkRefuse.CHANNEL, (walkPlan(tag.copy(channel = 5), anchors, "0021") as WalkPlan.Refuse).reason)
        assertEquals(WalkRefuse.FLOOR, (walkPlan(tag.copy(responderNum = 3, intvMs = 50), anchors, "0021") as WalkPlan.Refuse).reason)
        assertEquals(WalkRefuse.TOO_MANY, (walkPlan(tag, listOf("0002", "0003", "0004", "0005", "0006", "0007"), "0021") as WalkPlan.Refuse).reason)
    }

    @Test
    fun aMissingProfileWritesNothingAndASavedProfileComesBeforeTheWrite() {
        val working = ScriptPort(
            queryReplies(role = 1, slots = List(5) { "0002" }, rn = 5, intv = 80, source = "0001") + listOf("+OK\r\n"),
        )
        val empty = MapMemory()
        val asking = ModuleSession(working, {}, nowMs = { 0L })
        assertFalse(asking.configure(listOf("ebyte:0002"), 0L, memory = empty))
        assertTrue(asking.lastRefused())
        assertEquals(true, asking.lastDetail()?.askOwnAddress)
        assertEquals(0, empty.saves)
        assertFalse(working.sent.contains("AT+RESET"))

        val blocked = object : ModuleMemory {
            override fun profile(serial: String): RestoreProfile? = null
            override fun saveProfile(serial: String, profile: RestoreProfile) = false
            override fun needsRestore(serial: String) = false
            override fun setNeedsRestore(serial: String, needs: Boolean) = Unit
            override fun anyNeedsRestore() = false
            override fun baseAtMs(serial: String): Long? = null
            override fun noteBecameBase(serial: String, atMs: Long) = Unit
            override fun clearRecord(serial: String) = Unit
            override fun recordSerials(): List<String> = emptyList()
        }
        val port = ScriptPort(queryReplies(role = 0, slots = List(5) { "0001" }, rn = 5, intv = 80) + listOf("+OK\r\n"))
        val session = ModuleSession(port, {}, nowMs = { 0L })
        assertFalse(session.configure(listOf("ebyte:0002"), 0L, memory = blocked))
        assertFalse(port.sent.contains("AT+RESET"))
        assertFalse(port.sent.any { it == "AT+ROLE=1" || it == "AT+SRCADDR=0001" })
    }

    @Test
    fun restoreWritesTheTagStateThenReadsItBack() {
        val now = listOf("0002", "0002", "0002", "0002", "0002")
        val back = listOf("0001", "0000", "0000", "0000", "0000")
        val port = ScriptPort(
            queryReplies(role = 1, slots = now, rn = 5, intv = 80, source = "0001") +
                List(3) { "+OK\r\n" } +
                listOf("+OK\r\n") +
                queryReplies(role = 0, slots = back, rn = 5, intv = 80, source = "0021") +
                listOf("+OK\r\n"),
        )
        val session = ModuleSession(port, {}, nowMs = { 0L })
        val result = session.restore(RestoreProfile(ModuleRole.TAG, "0021", "0001", 5, 80), 0L, RESTORE_LIMIT_MS)
        assertTrue(result.ok)
        assertEquals("restored", result.label)
        assertEquals(
            readCommands() + listOf(
                "AT+ROLE=0",
                "AT+SRCADDR=0021",
                "AT+DSTADDR=00010000000000000000",
                "AT+RESET",
            ) + readCommands() + listOf("AT+EXIT"),
            port.sent,
        )
        val quiet = ScriptPort(
            queryReplies(role = 0, slots = back, rn = 5, intv = 80, source = "0021") + listOf("+OK\r\n"),
        )
        val again = ModuleSession(quiet, {}, nowMs = { 0L })
        assertTrue(again.restore(RestoreProfile(ModuleRole.TAG, "0021", "0001", 5, 80), 0L, RESTORE_LIMIT_MS).ok)
        assertFalse(quiet.sent.contains("AT+RESET"))
        assertEquals("AT+EXIT", quiet.sent.last())
    }

    @Test
    fun restoreGivesUpDuringTheReadAndStillExits() {
        val port = ClockPort(
            queryReplies(role = 1, slots = List(5) { "0002" }, rn = 5, intv = 80, source = "0001"),
            stepMs = 4_000L,
        )
        val session = ModuleSession(port, {}, nowMs = { port.now })
        val result = session.restore(RestoreProfile(ModuleRole.TAG, "0021", "0001", 5, 80), 0L, RESTORE_LIMIT_MS)
        assertFalse(result.ok)
        assertEquals("restore-failed", result.label)
        assertEquals(
            listOf("+++", "AT+VERSION", "AT+ROLE=?", "AT+SRCADDR=?", "AT+EXIT"),
            port.sent,
        )
        assertEquals(1, port.sent.count { it == "AT+EXIT" })
        assertTrue(port.now >= RESTORE_LIMIT_MS)
    }

    @Test
    fun restoreGivesUpAfterTheWritesAndStillExits() {
        val slots = List(5) { "0002" }
        val port = ClockPort(
            queryReplies(role = 1, slots = slots, rn = 5, intv = 80, source = "0001") + List(3) { "+OK\r\n" },
            onRead = { clock ->
                val last = clock.sent.lastOrNull().orEmpty()
                if (last.startsWith("AT+DSTADDR=") && !last.contains("?")) clock.now = RESTORE_LIMIT_MS
            },
        )
        val session = ModuleSession(port, {}, nowMs = { port.now })
        val result = session.restore(RestoreProfile(ModuleRole.TAG, "0021", "0001", 5, 80), 0L, RESTORE_LIMIT_MS)
        assertFalse(result.ok)
        assertEquals("restore-failed", result.label)
        assertEquals(
            readCommands() + listOf(
                "AT+ROLE=0",
                "AT+SRCADDR=0021",
                "AT+DSTADDR=00010000000000000000",
                "AT+EXIT",
            ),
            port.sent,
        )
        assertFalse(port.sent.contains("AT+RESET"))
        assertEquals(1, port.sent.count { it == "AT+EXIT" })
    }

    @Test
    fun aConfigureFailureIsTriedThreeTimesOnThatOpen() {
        val port = TimedPort(emptyList())
        val devices = ModuleDevices()
        devices.setDevices(listOf("ebyte:0002"))
        val session = ModuleSession(port, {}, nowMs = { port.now })
        assertTrue(devices.applyDevices(session, 0L, 1L, MapMemory()))
        val first = port.now
        port.now = first + 5_000L
        assertTrue(devices.applyDevices(session, 0L, 1L, MapMemory()))
        port.now = port.now + 5_000L
        assertTrue(devices.applyDevices(session, 0L, 1L, MapMemory()))
        val three = port.sent.size
        port.now = port.now + 5_000L
        assertFalse(devices.applyDevices(session, 0L, 1L, MapMemory()))
        assertEquals(three, port.sent.size)
        assertEquals(3, port.sent.count { it == "+++" })
    }

    @Test
    fun theFirstSecondAndTheResetWindowAreStaleAndAWildDistanceIsRejected() {
        val got = ArrayList<ModuleRange>()
        var now = 5_000L
        val session = ModuleSession(ScriptPort(emptyList()), { got += it }, nowMs = { now })
        session.accept("P0,0200,400cm,1dB\n".toByteArray(LATIN), 0L)
        assertNull(got[0].buffered)
        assertNull(got[0].stale)
        session.noteReset(4_800L)
        session.accept("P0,0200,401cm,1dB\n".toByteArray(LATIN), 0L)
        assertEquals(true, got[1].stale)
        assertNull(got[1].buffered)
        now = 5_200L
        session.accept("P0,0200,402cm,1dB\n".toByteArray(LATIN), 0L)
        assertNull(got[2].stale)
        val median = DistanceMedian()
        repeat(5) { assertTrue(median.keep("ebyte:0002", 400)) }
        assertFalse(median.keep("ebyte:0002", 73))
        assertFalse(median.keep("ebyte:0002", 630))
        assertTrue(median.keep("ebyte:0002", 450))
        val lines = ArrayList<ModuleRange>()
        val judged = ModuleSession(ScriptPort(emptyList()), { lines += it }, nowMs = { 5_000L })
        repeat(5) { judged.accept("P0,0200,400cm,1dB\n".toByteArray(LATIN), 0L) }
        judged.accept("P0,0200,73cm,1dB\n".toByteArray(LATIN), 0L)
        assertEquals("rejected", lines.last().qual)
        assertEquals(73, lines.last().distanceCm)
        assertEquals("P0,0200,73cm,1dB", lines.last().raw)
    }

    @Test
    fun noAnchorLineAfterTenSecondsIsNotABadConfiguration() {
        val watch = AnchorWatch(listOf("0002", "0003"), 10_000L)
        assertNull(watch.due(9_999L))
        watch.onRange("ebyte:0002")
        assertNull(watch.due(20_000L))
        val silent = AnchorWatch(listOf("0002"), 10_000L)
        assertEquals(moduleNoAnchorMessage(), silent.due(10_000L))
        assertNull(silent.due(11_000L))
    }

    @Test
    fun homeVenueFileBuildsCandidatesFromItsOwnEbyteEntries() {
        val resource = checkNotNull(javaClass.getResource("/example-venue.json"))
        assertFalse(resource.path.contains("sandbox"))
        val text = resource.readText()
        for (banned in listOf("5CDB259282", "5CDB258952", "5CDB258826", "0021", "0022", "0023")) {
            assertFalse(text.contains(banned))
        }
        val doc = VenueDoc.parse(text)
        val expected = ArrayList<String>()
        for (entry in doc.map.entries) {
            val uwb = entry.uwb.trim()
            if (!uwb.startsWith("ebyte:")) continue
            val hex = uwb.removePrefix("ebyte:").uppercase()
            if (hex.length != 4 || hex in BLOCKED_ANCHOR) continue
            if (hex !in expected) expected += hex
        }
        assertEquals(expected, usableAnchors(doc.map.entries))
        assertTrue(expected.isNotEmpty())
        assertTrue(expected.size <= 5)
    }

    @Test
    fun heardSsidsFillAtMostFiveAndAVenueAnchorReplacesThem() {
        fun obs(ssid: String?) = BssidObs("aa:aa:aa:aa:aa:01", -40, 2412, 1L, ssid = ssid)
        val heard = listOf(
            obs("uwb0001"),
            obs("uwb00A1"),
            obs("UWB00A1"),
            obs("uwbFFFF"),
            obs("uwbAA00"),
            obs("uwb0000"),
            obs("not-a-module"),
            obs("uwb12"),
            obs("uwb00B2"),
            obs(null),
            obs("uwb00C3"),
            obs("uwb00D4"),
            obs("uwb00E5"),
            obs("uwb00F6"),
        )
        assertEquals(listOf("00A1", "00B2", "00C3", "00D4", "00E5"), heardModuleTargets(heard))
        assertEquals(
            listOf("00B2", "00C3"),
            heardModuleTargets(listOf(obs("uwb00A1"), obs("uwb00B2"), obs("uwb00C3")), "00A1"),
        )
        val venue = listOf(place("a", "ebyte:00A1"), place("b", "ebyte:00B2"))
        assertEquals(listOf("ebyte:00A1", "ebyte:00B2"), moduleDeviceList(venue, listOf(obs("uwb00C3"))))
        assertEquals(listOf("ebyte:00C3"), moduleDeviceList(emptyList(), listOf(obs("uwb00C3"))))
        assertEquals(emptyList<String>(), moduleDeviceList(emptyList(), listOf(obs("cafe"))))
        assertEquals(emptyList<String>(), moduleDeviceList(listOf(place("x", "ebyte:0001")), listOf(obs("cafe"))))
    }

    @Test
    fun aHeardListStaysUntilTheLevelChangesOrTheVenueHasAnchors() {
        fun obs(ssid: String?) = BssidObs("aa:aa:aa:aa:aa:01", -40, 2412, 1L, ssid = ssid)
        val first = listOf(obs("uwb00C3"), obs("uwb00A1"), obs("uwb00B2"))
        val filled = moduleDeviceList(emptyList(), first)
        assertEquals(listOf("ebyte:00A1", "ebyte:00B2", "ebyte:00C3"), filled)

        val reordered = listOf(obs("uwb00B2"), obs("uwb00C3"), obs("uwb00A1"))
        assertEquals(filled, moduleDeviceList(emptyList(), reordered, current = filled))
        assertEquals(filled, moduleDeviceList(emptyList(), listOf(obs("uwb00A1")), current = filled))
        val withFreeSlot = listOf(obs("uwb00A1"), obs("uwb00B2"), obs("uwb00C3"), obs("uwb00D4"))
        val inserted = listOf("ebyte:00A1", "ebyte:00B2", "ebyte:00C3", "ebyte:00D4")
        assertEquals(inserted, moduleDeviceList(emptyList(), withFreeSlot, current = filled))
        assertEquals(filled, moduleDeviceList(emptyList(), listOf(obs("cafe")), current = filled))
        assertEquals(filled, moduleDeviceList(emptyList(), emptyList(), current = filled))

        assertEquals(
            inserted,
            moduleDeviceList(emptyList(), listOf(obs("uwb00D4")), current = filled, levelChanged = true),
        )
        assertEquals(
            filled,
            moduleDeviceList(emptyList(), emptyList(), current = filled, levelChanged = true),
        )
        val kept = moduleDeviceList(
            emptyList(),
            listOf(obs("uwb00D4"), obs("uwb00A1")),
            current = filled,
            levelChanged = true,
        )
        assertEquals(inserted, kept)
        assertEquals(kept, moduleDeviceList(emptyList(), listOf(obs("uwb00B2")), current = kept))
        val six = listOf("0011", "0012", "0013", "0014", "0015", "0016").map { obs("uwb$it") }
        val remembered = rememberedModuleHexes(emptyList(), six)
        assertEquals(listOf("0011", "0012", "0013", "0014", "0015", "0016"), remembered)
        assertEquals(remembered.take(5).map { "ebyte:$it" }, moduleDeviceList(emptyList(), six))

        val anchors = listOf(place("a", "ebyte:0011"), place("b", "ebyte:0010"))
        assertEquals(
            listOf("ebyte:0010", "ebyte:0011"),
            moduleDeviceList(anchors, listOf(obs("uwb00C3")), current = filled),
        )
        assertEquals(
            listOf("ebyte:0010", "ebyte:0011"),
            moduleDeviceList(anchors, first, current = filled, levelChanged = true),
        )
        assertEquals(emptyList<String>(), moduleDeviceList(emptyList(), emptyList()))
        assertEquals(emptyList<String>(), moduleDeviceList(emptyList(), listOf(obs("not-a-module"))))
    }

    @Test
    fun aBaseRecordNewerThanFourHoursIsKeptAndAnOlderOneIsDropped() {
        val memory = MapMemory()
        val profile = RestoreProfile(ModuleRole.TAG, "00A1", "0001", 5, 80)
        memory.saveProfile("usb-1", profile)
        assertEquals(RestoreAge.ABSENT, restoreAge(memory, "usb-1", 10_000L))
        assertFalse(memory.needsRestore("usb-1"))
        assertEquals(RestoreAge.ABSENT, restoreAge(memory, "usb-1", 1_000L))
        val wrong = StoredModule(ModuleRole.BASE, List(5) { "0002" }, 5, 80, "0001")
        applyRestoreRead(memory, "usb-1", wrong, ok = false, nowMs = 1_000L)
        assertTrue(memory.needsRestore("usb-1"))
        assertEquals(1_000L, memory.baseAtMs("usb-1"))
        assertEquals(RestoreAge.FRESH, restoreAge(memory, "usb-1", 1_000L + RESTORE_FRESH_MS - 1L))
        assertEquals(RestoreAge.AGED, restoreAge(memory, "usb-1", 1_000L + RESTORE_FRESH_MS))
        memory.saveProfile("usb-2", profile)
        assertFalse(memory.needsRestore("usb-2"))
        assertNull(memory.baseAtMs("usb-2"))
        applyRestoreRead(memory, "usb-2", wrong, ok = false, nowMs = 5_000L)
        assertTrue(memory.needsRestore("usb-2"))
        assertEquals(5_000L, memory.baseAtMs("usb-2"))
        assertFalse(memory.needsRestore("usb-3"))
        assertNull(memory.baseAtMs("usb-3"))
        val dropped = dropAgedRecords(memory, 1_000L + RESTORE_FRESH_MS)
        assertEquals(setOf("usb-1"), dropped.toSet())
        assertNull(memory.profile("usb-1"))
        assertFalse(memory.needsRestore("usb-1"))
        assertEquals(profile, memory.profile("usb-2"))
        memory.setNeedsRestore("usb-2", false)
        assertNull(memory.baseAtMs("usb-2"))
        assertEquals(profile, memory.profile("usb-2"))
        assertEquals(RestoreAge.ABSENT, restoreAge(memory, "usb-2", 5_000L))
    }

    @Test
    fun anAgedDropStaysWhenAnotherSerialStillNeedsRestore() {
        val aged = moduleRestoreAgedMessage()
        val needs = moduleNeedsRestoreMessage()
        assertEquals("$aged\n$needs", openingModuleNotice(aged, true))
        assertEquals(aged, openingModuleNotice(aged, false))
        assertEquals(needs, openingModuleNotice(null, true))
        assertNull(openingModuleNotice(null, false))
        assertEquals(needs, openingModuleNotice("", true))
    }

    @Test
    fun aMissedReadBackLeavesNeedsRestoreAndADisagreeingOneSetsIt() {
        val memory = MapMemory()
        val profile = RestoreProfile(ModuleRole.TAG, "00A1", "0001", 5, 80)
        memory.saveProfile("usb-1", profile)
        memory.setNeedsRestore("usb-1", false)
        assertNull(memory.baseAtMs("usb-1"))
        assertEquals(profile, memory.profile("usb-1"))
        val flagOnly = MapMemory()
        flagOnly.saveProfile("usb-1", profile)
        flagOnly.setNeedsRestore("usb-1", true)
        assertEquals(RestoreAge.ABSENT, restoreAge(flagOnly, "usb-1", 8_000L))
        noteStopRecord(memory, "usb-1", StopRestore.MISSED, nowMs = 8_000L)
        assertFalse(memory.needsRestore("usb-1"))
        assertNull(memory.baseAtMs("usb-1"))
        noteStopRecord(memory, "usb-1", StopRestore.DISAGREE, nowMs = 8_000L)
        assertTrue(memory.needsRestore("usb-1"))
        assertEquals(8_000L, memory.baseAtMs("usb-1"))
        assertEquals(RestoreAge.FRESH, restoreAge(memory, "usb-1", 8_000L))
        noteStopRecord(memory, "usb-1", StopRestore.DISAGREE, nowMs = 9_000L)
        assertEquals(8_000L, memory.baseAtMs("usb-1"))
        noteStopRecord(memory, "", StopRestore.DISAGREE, nowMs = 9_000L)
        assertEquals(8_000L, memory.baseAtMs("usb-1"))
        noteStopRecord(memory, "usb-1", StopRestore.RESTORED, nowMs = 9_500L)
        assertFalse(memory.needsRestore("usb-1"))
        assertNull(memory.baseAtMs("usb-1"))
        assertEquals(profile, memory.profile("usb-1"))
        assertEquals(RestoreAge.ABSENT, restoreAge(memory, "usb-1", 9_500L))
    }

    @Test
    fun placeholderTokensAreNotAnchorCandidates() {
        val entries = listOf(
            place("a", "ebyte:0001"),
            place("b", "ebyte:FFFF"),
            place("c", "ebyte:AA00"),
            place("d", "10AB"),
            place("e", "c0de"),
            place("f", "ebyte:0002"),
            place("g", "ebyte:0002"),
            place("h", "ebyte:0021"),
        )
        assertEquals(listOf("0002"), usableAnchors(entries, "0021"))
    }

    @Test
    fun aModuleNoteRoundTripsOnTheTrack() {
        val root = TestTemp.create("module-note")
        lateinit var recorder: WalkRecorder
        try {
            recorder = WalkRecorder(DirectoryRuns(File(root, "runs")), LevelCatalog(File(root, "levels.json")), "d")
            val level = recorder.createLevel(null)
            recorder.start(level, RunInfo(stepDriftM = 10.0), Clocks(1, 1_000L))
            val note = ModuleNote(
                phase = "start",
                serial = "usb-1",
                version = "7530-0-11",
                fieldsRead = "role=0 source=0021",
                fieldsWritten = "AT+ROLE=1",
                readBack = "role=1 source=0001",
                readBackReason = READ_BACK_DIFFER,
                result = "written",
                profileSaved = true,
                setId = "set-1",
            )
            recorder.addModuleNote(Clocks(1, 1_000L), note)
            val range = parseModuleLine("P0,0200,400cm,1dB")!!.copy(setId = "set-1", stale = true)
            recorder.addModuleRange(Clocks(2, 2_000L), range)
            val lines = recorder.recordedLines()
            val stored = lines.single { it.type == "uwb_module" }.moduleNote
            assertEquals(note.copy(needsRestore = false), stored)
            assertEquals("set-1", lines.single { it.type == "uwb_range" }.moduleRange!!.setId)
            val again = RecordedLine.parse(lines.single { it.type == "uwb_module" }.text())
            assertEquals(note.copy(needsRestore = false), again.moduleNote)
            recorder.close()
        } finally {
            if (::recorder.isInitialized) recorder.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun aSavedModuleAlreadyAttachedDoesNotShowThePlugSentence() {
        val attached = ModuleLineState()
        showModuleLineAtStart(
            attached,
            savedPermittedAttached = true,
            unknownAlready = false,
            needsRestore = false,
        )
        assertEquals("", attached.text())
        assertFalse(attached.text().contains(modulePlugMessage()))

        val needing = ModuleLineState()
        showModuleLineAtStart(
            needing,
            savedPermittedAttached = true,
            unknownAlready = true,
            needsRestore = true,
        )
        assertEquals(moduleNeedsRestoreMessage(), needing.text())
        assertFalse(needing.text().contains(modulePlugMessage()))
        assertFalse(needing.text().contains(moduleSkippedMessage()))
        needing.opened()
        assertEquals(moduleNeedsRestoreMessage() + "\n" + moduleOpenedText(), needing.text())
        needing.ranging(listOf("0022"))
        assertEquals(
            moduleNeedsRestoreMessage() + "\n" + moduleRangingText(listOf("0022")),
            needing.text(),
        )
        assertFalse(needing.text().contains(modulePlugMessage()))

        val plug = ModuleLineState()
        showModuleLineAtStart(
            plug,
            savedPermittedAttached = false,
            unknownAlready = false,
            needsRestore = false,
        )
        assertEquals(modulePlugMessage(), plug.text())

        val skip = ModuleLineState()
        showModuleLineAtStart(
            skip,
            savedPermittedAttached = false,
            unknownAlready = true,
            needsRestore = true,
        )
        assertEquals(moduleNeedsRestoreMessage() + "\n" + moduleSkippedMessage(), skip.text())
        assertFalse(skip.text().contains(modulePlugMessage()))
    }

    @Test
    fun theModuleLineKeepsNeedsRestoreBesideThePhaseSentence() {
        val line = ModuleLineState()
        line.setNeedsRestore(true)
        line.waiting(PlugPrompt.PLUG, unknownAlready = false)
        assertEquals(moduleNeedsRestoreMessage() + "\n" + modulePlugMessage(), line.text())
        line.waiting(PlugPrompt.TRY_AGAIN, unknownAlready = false)
        assertEquals(moduleNeedsRestoreMessage() + "\n" + moduleTryAgainMessage(), line.text())
        line.waiting(PlugPrompt.OPEN_FAILED, unknownAlready = false)
        assertEquals(moduleNeedsRestoreMessage() + "\n" + moduleOpenFailedMessage(), line.text())
        line.fail(moduleHandshakeFailedMessage())
        line.waiting(PlugPrompt.PLUG, unknownAlready = false)
        val held = line.text()
        assertEquals(
            moduleNeedsRestoreMessage() + "\n" + moduleHandshakeFailedMessage() + "\n" + modulePlugMessage(),
            held,
        )
        assertEquals(held, line.text())
        assertTrue(line.dismiss())
        assertEquals(moduleNeedsRestoreMessage() + "\n" + modulePlugMessage(), line.text())
        assertFalse(line.dismiss())
        line.opened()
        assertEquals(moduleNeedsRestoreMessage() + "\n" + moduleOpenedText(), line.text())
        line.fail(moduleMismatchMessage())
        assertTrue(line.text().contains(moduleMismatchMessage()))
        assertTrue(line.text().contains(moduleOpenedText()))
        line.ranging(listOf("0022", "ebyte:0023"))
        assertEquals(
            moduleNeedsRestoreMessage() + "\n" + moduleRangingText(listOf("0022", "ebyte:0023")),
            line.text(),
        )
        assertTrue(line.text().contains("uwb0022"))
        assertTrue(line.text().contains("uwb0023"))
        assertFalse(line.text().contains(moduleMismatchMessage()))
        line.fail(moduleNoAnchorMessage())
        assertTrue(line.text().contains(moduleNoAnchorMessage()))
        line.anchorHeard()
        assertFalse(line.text().contains(moduleNoAnchorMessage()))
        line.waiting(PlugPrompt.PLUG, unknownAlready = true)
        assertEquals(moduleNeedsRestoreMessage() + "\n" + moduleSkippedMessage(), line.text())
        line.setNeedsRestore(false)
        assertEquals(moduleSkippedMessage(), line.text())
        line.fail(moduleVersionMessage("7530-0-10"))
        line.fail(moduleChannelMessage(5))
        line.fail(moduleFloorMessage())
        line.fail(moduleTooManyMessage())
        line.fail(moduleNoneMessage())
        line.fail(moduleOwnAddressMessage())
        assertTrue(line.text().contains(moduleOwnAddressMessage()))
        line.ranging(listOf("0022"))
        assertEquals(moduleRangingText(listOf("0022")), line.text())
        line.addFailure(moduleRestoreAgedMessage())
        line.addFailure(moduleMismatchMessage())
        line.ranging(listOf("0022"))
        assertEquals(
            moduleRestoreAgedMessage() + "\n" + moduleRangingText(listOf("0022")),
            line.text(),
        )
        assertFalse(line.text().contains(moduleMismatchMessage()))
        line.waiting(PlugPrompt.OPEN_FAILED, unknownAlready = false)
        assertTrue(line.dismiss())
        assertEquals(modulePlugMessage(), line.text())
    }

    @Test
    fun aStillTrueWarningStaysAcrossNoAnchorAndARefusedConfigure() {
        val aged = moduleRestoreAgedMessage()
        val anchor = moduleNoAnchorMessage()
        val none = moduleNoneMessage()
        val version = moduleVersionMessage("7530-0-10")
        val mismatch = moduleMismatchMessage()
        val ranging = moduleRangingText(listOf("0022"))
        val line = ModuleLineState()
        line.addFailure(aged)
        line.ranging(listOf("0022"))
        line.fail(anchor)
        assertEquals("$aged\n$anchor\n$ranging", line.text())

        val refused = ConfigureResult(
            ok = false,
            refused = true,
            reason = WalkRefuse.NONE,
            label = "none",
        )
        applyConfigureDisplay(line, refused, nowMs = 1_000L)
        assertEquals("$aged\n$anchor\n$none\n$ranging", line.text())

        line.fail(version)
        assertEquals("$aged\n$anchor\n$version\n$ranging", line.text())
        assertFalse(line.text().contains(none))

        val differ = ConfigureResult(
            ok = false,
            refused = false,
            readBack = StoredModule(ModuleRole.BASE, List(5) { "0002" }, 5, 80, "0001"),
            readBackReason = READ_BACK_DIFFER,
            resetDone = true,
            label = "mismatch",
            anchors = listOf("0033"),
        )
        applyConfigureDisplay(line, differ, nowMs = 2_000L)
        assertEquals("$aged\n$mismatch\n${moduleOpenedText()}", line.text())
        assertFalse(line.text().contains(anchor))
        assertFalse(line.text().contains(version))
        assertFalse(line.text().contains("uwb0022"))

        val written = ConfigureResult(
            ok = true,
            refused = false,
            label = "written",
            anchors = listOf("0033"),
        )
        applyConfigureDisplay(line, written, nowMs = 3_000L)
        val next = moduleRangingText(listOf("0033"))
        assertEquals("$aged\n$next", line.text())
        assertFalse(line.text().contains(mismatch))
        line.fail(anchor)
        assertEquals("$aged\n$anchor\n$next", line.text())
        assertTrue(line.dismiss())
        assertEquals(next, line.text())
        assertFalse(line.text().contains(aged))

        val handshake = ModuleLineState()
        handshake.addFailure(aged)
        handshake.fail(moduleHandshakeFailedMessage())
        assertEquals("$aged\n${moduleHandshakeFailedMessage()}", handshake.text())
    }

    @Test
    fun aFinishedResetLeavesTheOldTargetsAndDropsTheAnchorWatch() {
        val line = ModuleLineState()
        line.opened()
        line.ranging(listOf("0022"))
        line.fail(moduleNoAnchorMessage())
        var watch: AnchorWatch? = AnchorWatch(listOf("0022"), deadlineMs = 0L)
        val missed = ConfigureResult(
            ok = false,
            refused = false,
            readBackReason = READ_BACK_NO_AT_MODE,
            resetDone = true,
            label = "failed",
            anchors = listOf("0022"),
        )
        val missedShown = applyConfigureDisplay(line, missed, nowMs = 10_000L)
        if (missedShown.replaceWatch) watch = missedShown.watch
        val missedDue = watch?.due(10_000L)
        if (missedDue != null) line.fail(missedDue)
        assertNull(watch)
        assertFalse(line.text().contains("uwb0022"))
        assertFalse(line.text().contains(moduleNoAnchorMessage()))
        assertFalse(line.text().contains(moduleMismatchMessage()))
        assertTrue(line.text().contains(moduleOpenedText()))

        line.ranging(listOf("0022"))
        line.fail(moduleNoAnchorMessage())
        watch = AnchorWatch(listOf("0022"), deadlineMs = 0L)
        val differ = ConfigureResult(
            ok = false,
            refused = false,
            readBack = StoredModule(ModuleRole.BASE, List(5) { "0002" }, 5, 80, "0001"),
            readBackReason = READ_BACK_DIFFER,
            resetDone = true,
            label = "mismatch",
            anchors = listOf("0033"),
        )
        val differShown = applyConfigureDisplay(line, differ, nowMs = 20_000L)
        if (differShown.replaceWatch) watch = differShown.watch
        val differDue = watch?.due(20_000L)
        if (differDue != null) line.fail(differDue)
        assertNull(watch)
        assertTrue(line.text().contains(moduleMismatchMessage()))
        assertTrue(line.text().contains(moduleOpenedText()))
        assertFalse(line.text().contains("uwb0022"))
        assertFalse(line.text().contains("uwb0033"))
        assertFalse(line.text().contains(moduleNoAnchorMessage()))

        val previous = AnchorWatch(listOf("0022"), deadlineMs = 50_000L)
        line.ranging(listOf("0022"))
        val refused = ConfigureResult(
            ok = false,
            refused = true,
            reason = WalkRefuse.NONE,
            label = "none",
        )
        val kept = applyConfigureDisplay(line, refused, nowMs = 1_000L)
        assertFalse(kept.replaceWatch)
        assertNull(previous.due(1_000L))
        assertTrue(line.text().contains(moduleNoneMessage()))
        assertTrue(line.text().contains("uwb0022"))

        val written = ConfigureResult(
            ok = true,
            refused = false,
            label = "written",
            anchors = listOf("0033"),
        )
        val next = applyConfigureDisplay(line, written, nowMs = 2_000L)
        assertTrue(next.replaceWatch)
        assertNotNull(next.watch)
        assertEquals(moduleRangingText(listOf("0033")), line.text())
        assertFalse(line.text().contains(moduleNoneMessage()))
        assertNull(next.watch!!.due(2_000L + ANCHOR_WAIT_MS - 1L))
        assertEquals(moduleNoAnchorMessage(), next.watch!!.due(2_000L + ANCHOR_WAIT_MS))
    }

    @Test
    fun aMissedReadBackIsNotAMismatchAndADifferingOneKeepsTheText() {
        val profile = RestoreProfile(ModuleRole.TAG, "0021", "0001", 5, 80)
        val missedPort = TimedPort(emptyList())
        val missedSession = ModuleSession(missedPort, {}, nowMs = { missedPort.now })
        val missedResult = missedSession.restore(profile, 0L, RESTORE_LIMIT_MS)
        assertFalse(missedResult.ok)
        assertNull(missedResult.readBack)
        assertEquals(READ_BACK_NO_AT_MODE, missedResult.readBackReason)
        assertEquals("restore-failed", missedResult.label)
        val (missedText, missedReason) = readBackFields(missedResult)
        assertNull(missedText)
        assertEquals(READ_BACK_NO_AT_MODE, missedReason)
        assertNotEquals("mismatch", missedResult.label)

        val quiet = queryReplies(role = 0, slots = List(5) { "0000" }, rn = 1, intv = 500)
        val noReplyPort = TimedPort(quiet + List(5) { "+OK\r\n" } + listOf("+OK\r\n", "AT_MODE\r\n"))
        val noReply = ModuleSession(noReplyPort, {}, nowMs = { noReplyPort.now })
        val noReplyResult = noReply.configure(listOf("ebyte:0002"), 0L, MapMemory())
        assertFalse(noReplyResult)
        val noReplyDetail = noReply.lastDetail()!!
        assertNull(noReplyDetail.readBack)
        assertEquals(READ_BACK_NO_REPLY, noReplyDetail.readBackReason)
        assertEquals("failed", noReplyDetail.label)
        assertNull(noticeFor(noReplyDetail))

        var cut = false
        val haltedPort = TimedPort(
            quiet + List(5) { "+OK\r\n" } + listOf("+OK\r\n"),
            onWrite = { if (it.sent.count { sent -> sent == "+++" } >= 2) cut = true },
        )
        val halted = ModuleSession(haltedPort, {}, nowMs = { haltedPort.now })
        halted.halt = { cut }
        assertFalse(halted.configure(listOf("ebyte:0002"), 0L, MapMemory()))
        val haltedDetail = halted.lastDetail()!!
        assertNull(haltedDetail.readBack)
        assertEquals(READ_BACK_HALTED, haltedDetail.readBackReason)
        assertEquals("failed", haltedDetail.label)
        assertNull(noticeFor(haltedDetail))

        val differPort = ScriptPort(
            quiet + List(5) { "+OK\r\n" } + listOf("+OK\r\n") +
                queryReplies(role = 0, slots = List(5) { "0000" }, rn = 1, intv = 500) +
                listOf("+OK\r\n"),
        )
        val differ = ModuleSession(differPort, {}, nowMs = { 0L })
        assertFalse(differ.configure(listOf("ebyte:0002"), 0L, MapMemory()))
        val differDetail = differ.lastDetail()!!
        assertNotNull(differDetail.readBack)
        assertEquals(READ_BACK_DIFFER, differDetail.readBackReason)
        assertEquals("mismatch", differDetail.label)
        assertEquals(moduleMismatchMessage(), noticeFor(differDetail))
        val (differText, differReason) = readBackFields(differDetail)
        assertNotNull(differText)
        assertTrue(differText!!.contains("role=0"))
        assertEquals(READ_BACK_DIFFER, differReason)

        val memory = MapMemory()
        applyRestoreRead(memory, "usb-1", readBack = null, ok = false, nowMs = 1_000L)
        assertFalse(memory.needsRestore("usb-1"))
        val wrong = StoredModule(ModuleRole.BASE, List(5) { "0002" }, 5, 80, "0001")
        applyRestoreRead(memory, "usb-1", wrong, ok = false, nowMs = 2_000L)
        assertTrue(memory.needsRestore("usb-1"))
        applyRestoreRead(memory, "usb-1", wrong, ok = true, nowMs = 3_000L)
        assertFalse(memory.needsRestore("usb-1"))
    }

    private fun place(id: String, uwb: String): VenueEntry {
        return VenueEntry(id = id, mapId = "L", x = 1.0, y = 2.0, sigmaH = 0.1, kind = "measured", uwb = uwb)
    }

    private fun anchoredRecorder(root: File): WalkRecorder {
        val recorder = WalkRecorder(DirectoryRuns(File(root, "runs")), LevelCatalog(File(root, "levels.json")), "d")
        try {
            val level = recorder.createLevel(null)
            recorder.venueForLevel = { anchorVenue() }
            recorder.start(level, RunInfo(stepDriftM = 10.0), Clocks(1, 1_000L))
            return recorder
        } catch (thrown: Throwable) {
            recorder.close()
            throw thrown
        }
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

    private fun assertEbyteLoop(recorder: WalkRecorder) {
        fun range(printed: String, cm: Int) = parseModuleLine("P0,$printed,${cm}cm,1dB")!!
        recorder.addModuleRange(Clocks(1, 0L), range("0100", 100))
        recorder.addModuleRange(Clocks(2, 1_000L), range("0200", 200))
        recorder.addModuleRange(Clocks(3, 2_000L), range("0300", 300))
        assertEquals(12, recorder.lastAnchorOffer.size)
        assertTrue(offerHas(recorder.lastAnchorOffer, 1.0, 0.0, 1.0))
        assertTrue(offerHas(recorder.lastAnchorOffer, 2.0, 0.0, 2.0))
        assertTrue(offerHas(recorder.lastAnchorOffer, 3.0, 0.0, 3.0))
        recorder.expireLiveRanges(100L * 1_000_000_000L)
        assertEquals(12, recorder.lastAnchorOffer.size)
        recorder.addModuleRange(Clocks(4, 3_000L), range("0100", 150))
        assertTrue(offerHas(recorder.lastAnchorOffer, 2.0, 0.0, 2.0))
        assertTrue(offerHas(recorder.lastAnchorOffer, 1.0, 0.0, 1.5))
        recorder.addModuleRange(Clocks(5, 4_000L), range("0300", 300))
        assertEquals(8, recorder.lastAnchorOffer.size)
        assertFalse(offerHas(recorder.lastAnchorOffer, 2.0, 0.0, 2.0))
        assertTrue(offerHas(recorder.lastAnchorOffer, 1.0, 0.0, 1.5))
        assertTrue(offerHas(recorder.lastAnchorOffer, 3.0, 0.0, 3.0))
    }

    private fun threeEbyte(): VenueMap {
        return VenueMap(
            emptyList(),
            emptyList(),
            emptyList(),
            entries = listOf(
                VenueEntry(id = "a", mapId = "L", x = 1.0, y = 0.0, sigmaH = 0.3, kind = "surveyed", uwb = "ebyte:0001"),
                VenueEntry(id = "b", mapId = "L", x = 2.0, y = 0.0, sigmaH = 0.3, kind = "surveyed", uwb = "ebyte:0002"),
                VenueEntry(id = "c", mapId = "L", x = 3.0, y = 0.0, sigmaH = 0.3, kind = "surveyed", uwb = "ebyte:0003"),
            ),
        )
    }

    private fun ebyteVenue(): VenueMap {
        return VenueMap(
            emptyList(),
            emptyList(),
            emptyList(),
            entries = listOf(
                VenueEntry(id = "e", mapId = "L", x = 3.0, y = 4.0, sigmaH = 0.3, kind = "surveyed", uwb = "ebyte:0002"),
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

    private fun keptProfile(): MapMemory {
        val memory = MapMemory()
        memory.saveProfile("", RestoreProfile(ModuleRole.TAG, "0021", "0001", 5, 80))
        return memory
    }

    private fun readCommands(): List<String> = listOf(
        "+++",
        "AT+VERSION",
        "AT+ROLE=?",
        "AT+SRCADDR=?",
        "AT+DSTADDR=?",
        "AT+RESPONDER_NUM=?",
        "AT+CH=?",
        "AT+INTV=?",
    )

    private fun queryReplies(
        role: Int,
        slots: List<String>,
        rn: Int,
        intv: Int,
        source: String = "0021",
        channel: Int = 9,
        version: String = "7530-0-11",
    ): List<String> {
        val dst = (1..5).joinToString("") { n -> "DST_ADDR$n:${slots[n - 1]}\r\n" }
        return listOf(
            "AT_MODE\r\n",
            "VERSION:$version\r\n",
            "ROLE:$role\r\n",
            "SRC_ADDR:$source\r\n",
            dst,
            "RESPONDER_NUM:$rn\r\n",
            "CH:$channel\r\n",
            "INTV:$intv\r\n",
        )
    }

    /**
     * Each delivered reply adds [stepMs]. An empty read adds 2s so a missed give-up cannot spin.
     * [onRead] runs after the step, before the reply is consumed.
     */
    private class ClockPort(
        private val replies: List<String>,
        private val stepMs: Long = 0L,
        private val onRead: (ClockPort) -> Unit = {},
    ) : ModulePort {
        val sent = ArrayList<String>()
        var now = 0L
        private var at = 0
        override fun write(bytes: ByteArray) {
            sent += bytes.toString(LATIN)
        }
        override fun read(timeoutMs: Int): ByteArray {
            if (at >= replies.size) now += 2_000L else now += stepMs
            onRead(this)
            if (at >= replies.size) return ByteArray(0)
            return replies[at++].toByteArray(LATIN)
        }
    }

    /** Empty reads advance the clock so a short script cannot hang `configure`. */
    private class TimedPort(
        private val replies: List<String>,
        private val onWrite: (TimedPort) -> Unit = {},
    ) : ModulePort {
        val sent = ArrayList<String>()
        var now = 0L
        private var at = 0
        override fun write(bytes: ByteArray) {
            sent += bytes.toString(LATIN)
            onWrite(this)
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
