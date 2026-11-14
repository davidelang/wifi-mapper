package com.davidlang.wifimapper

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class WalkCodecTest {
    @Test
    fun noJsonNullRssiZeroMissingSsidAndCachedHeardUs() {
        val line = scanLine(
            BssidObs(
                bssid = "aa:bb:cc:dd:ee:ff",
                rssi = 0,
                freqMhz = 2412,
                heardUs = 10L,
                ssid = null,
            ),
        )
        val json = line.toJson()
        assertFalse(containsJsonNull(json))
        assertFalse(line.text().contains("null"))
        val bssid = json.getJSONArray("bssids").getJSONObject(0)
        assertEquals(0, bssid.getInt("rssi"))
        assertFalse(bssid.has("ssid"))
        assertEquals(10L, bssid.getLong("heard_us"))
        assertTrue(line.clocks.monoUs > bssid.getLong("heard_us"))
        assertFalse(bssid.has("band"))
        assertFalse(json.has("associated"))
        assertFalse(bssid.has("ie"))
        assertFalse(bssid.has("beacon"))
        val parsed = RecordedLine.parse(line.text())
        assertEquals("scan", parsed.type)
        assertEquals(0, parsed.bssids!![0].rssi)
        assertNull(parsed.bssids!![0].ssid)
        assertEquals(10L, parsed.bssids!![0].heardUs)
    }

    @Test
    fun scanLineParsesAloneAndRoundTrips() {
        val gnss = GnssFix(
            timeNanos = 1_000L,
            fullBiasNanos = -2_000L,
            biasNanos = 0.5,
            byConstellation = linkedMapOf(
                "gps" to listOf(sat(3, used = true)),
                "galileo" to listOf(sat(9, used = false)),
            ),
        )
        val line = scanLine(
            BssidObs("00:11:22:33:44:55", -40, 5180, 99L, ssid = "lobby", channelWidth = "80"),
            LocationSnapshot(
                gps = Fix(1.5, 2.5, accuracyM = 3.0),
                network = Fix(1.6, 2.6),
                fused = Fix(1.7, 2.7),
                gnss = gnss,
                arcore = ArFix("TRACKING", 2, ArPose(1.0, 2.0, 3.0, 0.0, 0.0, 0.0, 1.0)),
                steps = StepSample(10L, 0.0, WalkConstants.STEP_LENGTH_M, 0.0, 1.5),
                baroHpa = 1008.2,
                uwb = listOf(UwbSighting("uwb-1", 1.2, -70)),
                ble = listOf(BleSighting("aa:00", -60, -8, BlePlacement(kind = "ibeacon", uuid = "u"))),
                nan = listOf(NanSighting("nan-1", 4.0, -55)),
            ),
        )
        val text = line.text()
        val parsed = RecordedLine.parse(text)
        assertEquals(listOf("v", "seq", "type", "device", "run", "level"), listOf("v", "seq", "type", "device", "run", "level"))
        assertEquals(1, JSONObject(text).getInt("v"))
        assertTrue(jsonEquals(line.toJson(), parsed.toJson()))
        val again = parsed.location!!.gnss!!
        assertEquals(listOf("gps", "galileo"), again.byConstellation.keys.toList())
        assertEquals(3, again.byConstellation.getValue("gps")[0].svid)
        assertEquals(9, again.byConstellation.getValue("galileo")[0].svid)
        assertTrue(parsed.location!!.baroHpa!! > 0)
        assertFalse(text.contains("\"passive\""))
    }

    @Test
    fun runLineOmitsUnansweredCapabilities() {
        val info = RunInfo(
            sdk = 26,
            model = "Pixel",
            manufacturer = "Google",
            wifi = false,
            rtt = true,
        )
        val h = harness()
        val level = h.recorder.createLevel(null)
        h.recorder.start(level, info, clocks())
        val run = JSONObject(h.runs.readLines(h.recorder.openRunId!!)[0])
        assertEquals(26, run.getInt("sdk"))
        assertEquals("Pixel", run.getString("model"))
        assertEquals("Google", run.getString("manufacturer"))
        assertFalse(run.getBoolean("wifi"))
        assertTrue(run.getBoolean("rtt"))
        assertFalse(run.has("arcore"))
        assertFalse(run.has("device_label"))
        assertFalse(run.has("uwb"))
        assertFalse(run.has("wifi_6ghz"))
        assertFalse(run.has("ble_scan"))
        assertFalse(run.has("gnss_measurements"))
        assertFalse(run.has("barometer"))
        assertFalse(run.has("step_counter"))
        assertFalse(run.has("rotation_vector"))
        assertFalse(run.has("location_services"))
        assertFalse(containsJsonNull(run))
        assertEquals("run", run.getString("type"))
    }

    @Test
    fun levelSwitchLeavesEarlierLinesAndSecondRunHasItsOwnFile() {
        val h = harness()
        val lobbyA = h.recorder.createLevel("Lobby")
        val lobbyB = h.recorder.createLevel("Lobby")
        assertEquals("Lobby", h.catalog.label(lobbyA))
        assertEquals("Lobby", h.catalog.label(lobbyB))
        h.recorder.start(lobbyA, info(), clocks())
        h.recorder.addScan(clocks(), listOf(ap("aa:aa:aa:aa:aa:01", -50, 100L)), null)
        val run1 = h.recorder.openRunId!!
        val before = h.runs.readLines(run1).toList()
        h.recorder.chooseLevel(lobbyB, false, clocks(), "Lobby")
        h.recorder.addScan(clocks(), listOf(ap("aa:aa:aa:aa:aa:02", -51, 200L)), null)
        h.recorder.chooseLevel(lobbyA, false, clocks(), null)
        val after = h.runs.readLines(run1)
        assertEquals(before, after.take(before.size))
        assertEquals(lobbyA, RecordedLine.parse(before[2]).level)
        val switched = RecordedLine.parse(after[before.size])
        assertEquals("level", switched.type)
        assertEquals(lobbyB, switched.level)
        assertEquals("Lobby", switched.levelLabel)
        assertEquals(lobbyB, RecordedLine.parse(after[before.size + 1]).level)
        assertEquals(lobbyA, RecordedLine.parse(after.last()).level)
        val bytes1 = h.runs.readBytes(run1)
        h.recorder.close()
        h.recorder.start(lobbyA, info(), clocks())
        val run2 = h.recorder.openRunId!!
        h.recorder.addScan(clocks(), listOf(ap("bb:bb:bb:bb:bb:02", -40, 300L)), null)
        h.recorder.close()
        assertNotEquals(run1, run2)
        assertArrayEquals(bytes1, h.runs.readBytes(run1))
        val second = h.runs.readLines(run2).map { RecordedLine.parse(it) }
        assertTrue(second.all { it.run == run2 })
        assertTrue(second.none { it.run == run1 })
        assertEquals(listOf("run", "level", "scan"), second.map { it.type })
    }

    @Test
    fun stepsPauseOnAnotherLevelAndALaterRunStartsAtTheOrigin() {
        val tracker = StepTracker(WalkConstants.STEP_LENGTH_M)
        val origin = tracker.sample("A", 100L, 0.0)
        val moved = tracker.sample("A", 102L, 0.0)
        val other = tracker.sample("B", 110L, 0.0)
        val paused = tracker.sample("A", 111L, 0.0)
        val continued = tracker.sample("A", 113L, 0.0)
        assertEquals(0.0, origin.x, 0.0)
        assertEquals(0.0, origin.y, 0.0)
        assertEquals(0.0, moved.x, 1e-9)
        assertEquals(1.5, moved.y, 1e-9)
        assertEquals(0.0, other.x, 0.0)
        assertEquals(0.0, other.y, 0.0)
        assertEquals(1.5, paused.y, 1e-9)
        assertEquals(3.0, continued.y, 1e-9)
        assertEquals(100L, origin.raw)
        assertEquals(113L, continued.raw)

        val h = harness()
        val level = h.recorder.createLevel(null)
        h.recorder.start(level, info(), clocks())
        h.recorder.noteSteps(100L, 0.0)
        val walking = h.recorder.noteSteps(110L, 0.0)
        assertEquals(7.5, walking!!.y, 1e-9)
        h.recorder.close()
        h.recorder.start(level, info(), clocks())
        val restarted = h.recorder.noteSteps(200L, 0.0)
        assertEquals(0.0, restarted!!.x, 0.0)
        assertEquals(0.0, restarted.y, 0.0)
        assertEquals(200L, restarted.raw)
    }

    @Test
    fun pressurePromptDoesNotChangeLevelAndRearmsOnThePick() {
        val h = harness()
        val level = h.recorder.createLevel("Floor")
        h.recorder.start(level, info(), clocks())
        assertFalse(h.recorder.onPressure(0.0, 1000.0))
        assertFalse(h.recorder.onPressure(WalkConstants.LEVEL_PROMPT_WINDOW_S, 1000.0 + WalkConstants.LEVEL_PROMPT_HPA))
        assertFalse(h.recorder.promptOpen)
        assertEquals(level, h.recorder.levelId)

        val spike = harness()
        val spikeLevel = spike.recorder.createLevel(null)
        spike.recorder.start(spikeLevel, info(), clocks())
        assertFalse(spike.recorder.onPressure(0.0, 1000.0))
        assertFalse(spike.recorder.onPressure(3.0, 1010.0))
        assertFalse(spike.recorder.onPressure(WalkConstants.LEVEL_PROMPT_WINDOW_S, 1000.05))
        assertFalse(spike.recorder.promptOpen)
        assertEquals(spikeLevel, spike.recorder.levelId)

        val fast = harness()
        val fastLevel = fast.recorder.createLevel(null)
        fast.recorder.start(fastLevel, info(), clocks())
        assertFalse(fast.recorder.onPressure(0.0, 1000.0))
        assertTrue(fast.recorder.onPressure(WalkConstants.LEVEL_PROMPT_WINDOW_S, 1000.0 + WalkConstants.LEVEL_PROMPT_HPA + 0.01))
        assertTrue(fast.recorder.promptOpen)
        assertEquals(fastLevel, fast.recorder.levelId)
        fast.recorder.addScan(clocks(), listOf(ap("cc:cc:cc:cc:cc:01", -20, 5L)), null)
        fast.recorder.addMark(clocks(), null, LocationSnapshot(baroHpa = 1000.16))
        val openLines = fast.runs.readLines(fast.recorder.openRunId!!).map { RecordedLine.parse(it) }
        val prompted = openLines.filter { it.type == "scan" || it.type == "mark" }
        assertTrue(prompted.all { it.levelPrompt == true && it.level == fastLevel })
        assertTrue(openLines.filter { it.type == "run" || it.type == "level" }.all { it.levelPrompt == null })
        val mark = openLines.last()
        assertEquals("mark", mark.type)
        assertNull(mark.bssids)
        assertNull(mark.markLabel)
        assertEquals(1000.16, mark.location!!.baroHpa!!, 0.0)
        fast.recorder.chooseLevel(fastLevel, true, clocks(), null)
        assertFalse(fast.recorder.promptOpen)
        fast.recorder.addScan(clocks(), listOf(ap("cc:cc:cc:cc:cc:02", -21, 6L)), null)
        val closed = RecordedLine.parse(fast.runs.readLines(fast.recorder.openRunId!!).last())
        assertEquals("scan", closed.type)
        assertNull(closed.levelPrompt)
        assertFalse(closed.text().contains("level_prompt"))
        assertEquals(fastLevel, closed.level)
        val levelLine = fast.runs.readLines(fast.recorder.openRunId!!).map { RecordedLine.parse(it) }.last { it.type == "level" }
        assertNull(levelLine.levelPrompt)
        assertEquals(fastLevel, levelLine.level)
    }

    @Test
    fun rnrNeighborsAndMbssidIndex() {
        val neighborA = byteArrayOf(0, 0x02, 0, 0, 0, 0, 0x01, 0x12)
        val neighborB = byteArrayOf(0, 0x02, 0, 0, 0, 0, 0x02, 0x00)
        val rnr = ByteArray(4 + neighborA.size + neighborB.size)
        rnr[0] = 0x10
        rnr[1] = 8
        rnr[2] = 115
        rnr[3] = 36
        neighborA.copyInto(rnr, 4)
        neighborB.copyInto(rnr, 4 + neighborA.size)
        val neighbors = parseRnr(rnr)
        assertEquals(2, neighbors.size)
        assertEquals("02:00:00:00:00:01", neighbors[0].bssid)
        assertEquals(true, neighbors[0].colocated)
        assertEquals(true, neighbors[0].sameSsid)
        assertEquals(115, neighbors[0].opClass)
        assertEquals(36, neighbors[0].channel)
        assertEquals("02:00:00:00:00:02", neighbors[1].bssid)
        assertEquals(false, neighbors[1].colocated)
        assertEquals(false, neighbors[1].sameSsid)

        val transmitted = "00:00:00:00:00:05"
        val profile0 = byteArrayOf(0, 0, IE_MULTIPLE_BSSID_INDEX.toByte(), 1, 0)
        val profile3 = byteArrayOf(0, 0, IE_SSID.toByte(), 4, 'c'.code.toByte(), 'a'.code.toByte(), 'f'.code.toByte(), 'e'.code.toByte(), IE_MULTIPLE_BSSID_INDEX.toByte(), 1, 3)
        val mbssid = ByteArray(1 + 2 + profile0.size + 2 + profile3.size)
        mbssid[0] = 4
        mbssid[1] = 0
        mbssid[2] = profile0.size.toByte()
        profile0.copyInto(mbssid, 3)
        val second = 3 + profile0.size
        mbssid[second] = 0
        mbssid[second + 1] = profile3.size.toByte()
        profile3.copyInto(mbssid, second + 2)
        val profiles = parseMbssid(transmitted, mbssid)
        assertEquals(1, profiles.size)
        assertEquals("00:00:00:00:00:03", profiles[0].bssid)
        assertEquals("cafe", profiles[0].ssid)
        assertNotEquals("00:00:00:00:00:06", profiles[0].bssid)
        assertNotEquals("00:00:00:00:00:08", profiles[0].bssid)
        assertEquals("00:00:00:00:00:03", deriveBssid(transmitted, 4, 3))

        val absent = parseInformationElements(transmitted, emptyList())
        assertNull(absent.rnr)
        assertNull(absent.mbssid)
        val present = parseInformationElements(transmitted, listOf(IE_RNR to rnr, IE_MULTIPLE_BSSID to mbssid))
        val line = scanLine(
            BssidObs(
                bssid = transmitted,
                rssi = -33,
                freqMhz = 5180,
                heardUs = 70L,
                rnr = present.rnr,
                mbssid = present.mbssid,
                mld = "11:22:33:44:55:66",
            ),
        )
        val text = line.text()
        assertFalse(text.contains("\"rnr\":false"))
        assertFalse(text.contains("\"rnr\":true"))
        assertFalse(text.contains("\"mbssid\":false"))
        assertFalse(text.contains("\"mbssid\":true"))
        val obs = RecordedLine.parse(text).bssids!![0]
        assertEquals(2, obs.rnr!!.size)
        assertEquals(false, obs.rnr!![1].sameSsid)
        assertEquals("00:00:00:00:00:03", obs.mbssid!![0].bssid)
        assertEquals("11:22:33:44:55:66", obs.mld)
        assertNull(obs.rtt)
        val omitted = scanLine(BssidObs(transmitted, -33, 5180, 70L, rnr = absent.rnr, mbssid = absent.mbssid))
        val omittedBssid = omitted.toJson().getJSONArray("bssids").getJSONObject(0)
        assertFalse(omittedBssid.has("rnr"))
        assertFalse(omittedBssid.has("mbssid"))
        assertFalse(omittedBssid.has("mld"))
        assertFalse(omittedBssid.has("rtt"))
    }

    @Test
    fun freshListDuplicateAndHeldClocks() {
        val first = listOf("aa:aa:aa:aa:aa:01" to 5L)
        assertTrue(isFreshResultList(null, emptyList()))
        assertTrue(isFreshResultList(null, first))
        val key = resultListKey(first)
        assertFalse(isFreshResultList(key, listOf("aa:aa:aa:aa:aa:01" to 5L)))
        assertTrue(isFreshResultList(key, listOf("aa:aa:aa:aa:aa:01" to 6L)))

        val arrival = clocks(utc = 42L, mono = 99L)
        var written: Clocks? = null
        var ranged = false
        ScanHold().submit(
            canRange = true,
            writeNow = { written = arrival },
            startRanging = { done ->
                ranged = true
                done()
            },
        )
        assertTrue(ranged)
        assertEquals(arrival, written)
        written = null
        ranged = false
        ScanHold().submit(canRange = false, writeNow = { written = arrival }, startRanging = { ranged = true })
        assertFalse(ranged)
        assertEquals(arrival, written)
    }

    @Test
    fun flushBeforeTheNextLineAndImportKeepsBytes() {
        val dir = Files.createTempDirectory("wifi-flush").toFile()
        val file = File(dir, "run.jsonl")
        val sink = FileLineSink(file)
        sink.appendLine("{\"seq\":1}")
        assertEquals("{\"seq\":1}\n", file.readText(Charsets.UTF_8))
        sink.appendLine("{\"seq\":2}")
        sink.close()
        sink.close()
        assertEquals("{\"seq\":1}\n{\"seq\":2}\n", file.readText(Charsets.UTF_8))

        val h = harness("phone-device")
        val level = h.recorder.createLevel("Imported")
        h.recorder.start(level, info(), clocks())
        h.recorder.addScan(clocks(), listOf(ap("dd:dd:dd:dd:dd:01", -10, 8L)), null)
        val run = h.recorder.openRunId!!
        h.recorder.close()
        assertNull(h.recorder.openRunId)
        val bytes = h.runs.readBytes(run)
        val other = harness("other-phone")
        val dest = File(other.root, "imports/copy.jsonl")
        other.recorder.importFile(bytes, dest)
        assertArrayEquals(bytes, dest.readBytes())
        assertEquals("other-phone", other.recorder.deviceId)
        assertNull(other.recorder.openRunId)
        val imported = dest.readText(Charsets.UTF_8).trim().split('\n').map { RecordedLine.parse(it) }
        assertEquals(listOf(1, 2, 3), imported.map { it.seq })
        assertTrue(imported.all { it.device == "phone-device" && it.run == run && it.level == level })
        assertEquals(level, other.catalog.all().single().id)
        assertEquals("Imported", other.catalog.label(level))
        val untouched = h.runs.readBytes(run)
        assertArrayEquals(bytes, untouched)
    }

    @Test
    fun generationIgnoresLevelChanges() {
        val generation = ArGeneration()
        assertEquals(0, generation.value)
        generation.onSessionCreated()
        generation.onTracking(true)
        assertEquals(1, generation.value)
        generation.onTracking(true)
        assertEquals(1, generation.value)
        generation.onTracking(false)
        assertEquals(2, generation.value)
        val levelBefore = generation.value
        generation.onTracking(true)
        assertEquals(levelBefore, generation.value)
    }

    @Test
    fun constantsLiveInOnePlace() {
        assertEquals(10.0, WalkConstants.LEVEL_PROMPT_WINDOW_S, 0.0)
        assertEquals(0.15, WalkConstants.LEVEL_PROMPT_HPA, 0.0)
        assertEquals(1, WalkConstants.VERSION)
    }

    private fun scanLine(obs: BssidObs, location: LocationSnapshot? = null): RecordedLine {
        return RecordedLine(
            seq = 3,
            type = "scan",
            device = "device-1",
            run = "run-1",
            level = "level-1",
            clocks = clocks(),
            bssids = listOf(obs),
            location = location,
        )
    }

    private fun sat(svid: Int, used: Boolean?): GnssSat {
        return GnssSat(
            svid = svid,
            signalDbhz = 30.0,
            pseudorangeM = 20_000_000.0,
            pseudorangeRateMps = 1.0,
            receivedSvTimeNs = 50L,
            receivedSvTimeUncertaintyNs = 2L,
            state = 1,
            timeOffsetNs = 0.0,
            used = used,
        )
    }

    private fun ap(bssid: String, rssi: Int, heard: Long): BssidObs {
        return BssidObs(bssid = bssid, rssi = rssi, freqMhz = 2437, heardUs = heard)
    }

    private fun info(): RunInfo = RunInfo(sdk = 26, model = "Pixel", manufacturer = "Google", wifi = true)

    private fun clocks(utc: Long = 1_700_000_000_000L, mono: Long = 5_000_000L): Clocks {
        return Clocks(utcMs = utc, monoUs = mono, gpsUtcOffsetS = 18)
    }

    private fun harness(device: String = "device-1"): Harness {
        val root = Files.createTempDirectory("wifi-walk").toFile()
        val runs = DirectoryRuns(File(root, "runs"))
        val catalog = LevelCatalog(File(root, "levels.json"))
        return Harness(root, runs, catalog, WalkRecorder(runs, catalog, device))
    }

    private class Harness(
        val root: File,
        val runs: DirectoryRuns,
        val catalog: LevelCatalog,
        val recorder: WalkRecorder,
    )
}
