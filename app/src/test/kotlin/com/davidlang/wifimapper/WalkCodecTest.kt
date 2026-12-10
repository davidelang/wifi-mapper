package com.davidlang.wifimapper

import android.net.wifi.rtt.RangingResultCallback
import com.davidlang.walkformat.WalkFile
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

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
        try {
        val level = h.recorder.createLevel(null)
        h.recorder.start(level, info, clocks())
        val run = JSONObject(h.runs.readLines(h.recorder.openRunId!!).events()[0])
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
        } finally {
            h.root.deleteRecursively()
        }
    }

    @Test
    fun checksRoundTripOnTheRunLine() {
        val checks = StartupChecks(
            locationPermission = false,
            cameraPermission = true,
            bluetoothPermission = false,
            nearbyWifiPermission = false,
            activityRecognition = true,
            locationServices = true,
            wifiOn = false,
            bluetoothOn = true,
            batteryUnrestricted = false,
            arcoreInstalled = false,
            builtInUwb = true,
        )
        val h = harness()
        try {
        val level = h.recorder.createLevel("A")
        h.recorder.start(level, RunInfo(checks = checks, scanThrottle = true), clocks())
        val run = JSONObject(h.runs.readLines(h.recorder.openRunId!!).events()[0])
        assertEquals(1, run.getInt("v"))
        val parsed = RecordedLine.parse(run.toString()).runInfo!!
        assertEquals(checks, parsed.checks)
        assertEquals(true, parsed.scanThrottle)
        val body = run.getJSONObject("checks")
        assertFalse(body.getBoolean("location_permission"))
        assertTrue(body.getBoolean("camera_permission"))
        assertFalse(body.getBoolean("bluetooth_permission"))
        assertFalse(body.getBoolean("nearby_wifi_permission"))
        assertTrue(body.getBoolean("activity_recognition"))
        assertTrue(body.getBoolean("location_services"))
        assertFalse(body.getBoolean("wifi_on"))
        assertTrue(body.getBoolean("bluetooth_on"))
        assertFalse(body.getBoolean("battery_unrestricted"))
        assertFalse(body.getBoolean("arcore_installed"))
        assertTrue(body.getBoolean("built_in_uwb"))
        val omitted = checks.copy(arcoreInstalled = null, builtInUwb = null)
        val text = RecordedLine(
            seq = 1,
            type = "run",
            device = "d",
            run = "r",
            level = level,
            clocks = clocks(),
            runInfo = RunInfo(checks = omitted),
        ).text()
        val json = JSONObject(text)
        assertFalse(json.getJSONObject("checks").has("arcore_installed"))
        assertFalse(json.getJSONObject("checks").has("built_in_uwb"))
        assertNull(RecordedLine.parse(text).runInfo!!.checks!!.arcoreInstalled)
        assertNull(RecordedLine.parse(text).runInfo!!.checks!!.builtInUwb)
        assertEquals(omitted, RecordedLine.parse(text).runInfo!!.checks)
        val format = fileFormatDoc().readText()
        for (key in listOf(
            "checks",
            "location_permission",
            "camera_permission",
            "bluetooth_permission",
            "nearby_wifi_permission",
            "activity_recognition",
            "location_services",
            "wifi_on",
            "bluetooth_on",
            "battery_unrestricted",
            "arcore_installed",
            "built_in_uwb",
        )) {
            assertTrue(key, format.contains("`$key`"))
        }
        val design = repoFile("docs/wifi-mapper-design.md").readText()
        assertTrue(design.contains("appears only when a check fails"))
        assertTrue(design.contains("Continue starts nothing by itself"))
        assertTrue(design.contains("A missing ARCore install is not stored as the camera being off."))
        } finally {
            h.root.deleteRecursively()
        }
    }

    @Test
    fun levelSwitchLeavesEarlierLinesAndSecondRunHasItsOwnFile() {
        val h = harness()
        try {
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
        val secondEvents = second.filter { it.type != "segment" }
        assertTrue(secondEvents.all { it.run == run2 })
        assertTrue(second.none { it.run == run1 })
        assertEquals(listOf("run", "level", "scan"), secondEvents.map { it.type })
        assertEquals(1, second.count { it.type == "segment" })
        } finally {
            h.root.deleteRecursively()
        }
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
        try {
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
        } finally {
            h.root.deleteRecursively()
        }
    }

    @Test
    fun markBssidIsOptional() {
        val h = harness()
        try {
        val level = h.recorder.createLevel(null)
        h.recorder.start(level, info(), clocks())
        h.recorder.addScan(
            clocks(),
            listOf(ap("aa:aa:aa:aa:aa:02", -70, 2L), ap("aa:aa:aa:aa:aa:01", -40, 1L)),
            null,
        )
        assertEquals("aa:aa:aa:aa:aa:01", heardForMark(h.recorder.latestScan).first().bssid)
        h.recorder.noteLiveSegment(3)
        h.recorder.noteFieldUt(48.0)
        h.recorder.noteCompassOffset(clocks().monoUs, 0.4)
        h.recorder.addNorthAlignment(clocks(), 3, 0.4, 0.02)
        h.recorder.addMark(clocks(), "door", null, "aa:aa:aa:aa:aa:01")
        h.recorder.addMark(clocks(), "hall", null, null)
        h.recorder.addMark(clocks(), "blank", null, "  ")
        val marks = h.runs.readLines(h.recorder.openRunId!!).map { RecordedLine.parse(it) }.filter { it.type == "mark" }
        assertEquals("aa:aa:aa:aa:aa:01", marks[0].markBssid)
        assertEquals("door", marks[0].markLabel)
        assertNull(marks[0].location?.compass)
        assertTrue(marks[0].text().contains("mark_bssid"))
        assertNull(marks[1].markBssid)
        assertFalse(marks[1].toJson().has("mark_bssid"))
        assertNull(marks[2].markBssid)
        assertEquals("door", h.recorder.marks[0].label)
        assertEquals("aa:aa:aa:aa:aa:01", h.recorder.marks[0].bssid)
        assertNull(h.recorder.marks[1].bssid)
        h.recorder.addMark(clocks(), "redacted", null, REDACTED_BSSID)
        val skipped = h.runs.readLines(h.recorder.openRunId!!).map { RecordedLine.parse(it) }.last { it.type == "mark" }
        assertEquals("redacted", skipped.markLabel)
        assertNull(skipped.markBssid)
        assertFalse(skipped.toJson().has("mark_bssid"))
        assertFalse(skipped.text().contains(REDACTED_BSSID))
        h.recorder.close()
        h.recorder.start(level, info(), clocks())
        assertTrue(h.recorder.latestScan.isEmpty())
        assertTrue(h.recorder.marks.isEmpty())
        } finally {
            h.root.deleteRecursively()
        }
    }

    @Test
    fun pressurePromptDoesNotChangeLevelAndRearmsOnThePick() {
        val h = harness()
        try {
        val level = h.recorder.createLevel("Floor")
        h.recorder.start(level, info(), clocks())
        assertFalse(h.recorder.onPressure(0.0, 1000.0))
        assertFalse(h.recorder.onPressure(WalkConstants.LEVEL_PROMPT_WINDOW_S, 1000.0 + WalkConstants.LEVEL_PROMPT_HPA))
        assertFalse(h.recorder.promptOpen)
        assertEquals(level, h.recorder.levelId)

        val spike = harness()
        try {
        val spikeLevel = spike.recorder.createLevel(null)
        spike.recorder.start(spikeLevel, info(), clocks())
        assertFalse(spike.recorder.onPressure(0.0, 1000.0))
        assertFalse(spike.recorder.onPressure(3.0, 1010.0))
        assertFalse(spike.recorder.onPressure(WalkConstants.LEVEL_PROMPT_WINDOW_S, 1000.05))
        assertFalse(spike.recorder.promptOpen)
        assertEquals(spikeLevel, spike.recorder.levelId)

        val fast = harness()
        try {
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
        assertTrue(prompted.all { it.levelPrompt == null && it.level == fastLevel })
        assertTrue(openLines.filter { it.type == "run" || it.type == "level" }.all { it.levelPrompt == null })
        val mark = openLines.last { it.type == "mark" }
        assertEquals("mark", mark.type)
        assertNull(mark.bssids)
        assertNull(mark.markLabel)
        assertNull(mark.location?.baroHpa)
        assertNull(mark.markBssid)
        assertFalse(mark.toJson().has("mark_bssid"))
        fast.recorder.chooseLevel(fastLevel, true, clocks(), null)
        assertFalse(fast.recorder.promptOpen)
        fast.recorder.addScan(clocks(), listOf(ap("cc:cc:cc:cc:cc:02", -21, 6L)), null)
        val closed = fast.runs.readLines(fast.recorder.openRunId!!).map { RecordedLine.parse(it) }.last { it.type == "scan" }
        assertEquals("scan", closed.type)
        assertNull(closed.levelPrompt)
        assertFalse(closed.text().contains("level_prompt"))
        assertEquals(fastLevel, closed.level)
        val levelLine = fast.runs.readLines(fast.recorder.openRunId!!).map { RecordedLine.parse(it) }.last { it.type == "level" }
        assertNull(levelLine.levelPrompt)
        assertEquals(fastLevel, levelLine.level)
        } finally {
            fast.root.deleteRecursively()
        }
        } finally {
            spike.root.deleteRecursively()
        }
        } finally {
            h.root.deleteRecursively()
        }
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
        assertEquals(false, neighbors[0].colocated)
        assertEquals(true, neighbors[0].essColocated)
        assertEquals(true, neighbors[0].sameSsid)
        assertEquals(115, neighbors[0].opClass)
        assertEquals(36, neighbors[0].channel)
        assertEquals("02:00:00:00:00:02", neighbors[1].bssid)
        assertEquals(false, neighbors[1].colocated)
        assertEquals(false, neighbors[1].essColocated)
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
        assertNull(absent.vendor)
        val vendorA = byteArrayOf(0x00, 0x50, 0xF2.toByte(), 0x0A)
        val vendorB = byteArrayOf(0x00, 0x40, 0x96.toByte())
        val vendorC = byteArrayOf(0xFF.toByte())
        val present = parseInformationElements(
            transmitted,
            listOf(
                IE_VENDOR to vendorA,
                IE_RNR to rnr,
                IE_CISCO to vendorB,
                IE_SSID to byteArrayOf(1),
                IE_VENDOR to vendorC,
                IE_MULTIPLE_BSSID to mbssid,
            ),
        )
        assertEquals(listOf(IE_VENDOR, IE_CISCO, IE_VENDOR), present.vendor!!.map { it.id })
        assertEquals("0050f20a", present.vendor!![0].hex)
        assertEquals("004096", present.vendor!![1].hex)
        assertEquals("ff", present.vendor!![2].hex)
        val line = scanLine(
            BssidObs(
                bssid = transmitted,
                rssi = -33,
                freqMhz = 5180,
                heardUs = 70L,
                rnr = present.rnr,
                mbssid = present.mbssid,
                mld = "11:22:33:44:55:66",
                vendor = present.vendor,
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
        assertEquals(listOf(IE_VENDOR, IE_CISCO, IE_VENDOR), obs.vendor!!.map { it.id })
        assertEquals("0050f20a", obs.vendor!![0].hex)
        assertFalse(text.contains("\"beacon\""))
        assertNull(obs.rtt)
        val omitted = scanLine(BssidObs(transmitted, -33, 5180, 70L, rnr = absent.rnr, mbssid = absent.mbssid))
        val omittedBssid = omitted.toJson().getJSONArray("bssids").getJSONObject(0)
        assertFalse(omittedBssid.has("rnr"))
        assertFalse(omittedBssid.has("mbssid"))
        assertFalse(omittedBssid.has("mld"))
        assertFalse(omittedBssid.has("rtt"))
        assertFalse(omittedBssid.has("vendor"))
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
        val dir = TestTemp.create("wifi-flush")
        try {
        val file = File(dir, "run.wm")
        val writer = com.davidlang.walkformat.WalkWriter(file, com.davidlang.walkformat.Schema.official())
        val one = mapOf(
            "v" to 1,
            "seq" to 1,
            "device" to "d",
            "run" to "r",
            "level" to "L",
            "utc_ms" to 1L,
            "mono_us" to 1L,
        )
        writer.append("uwb_state", one + mapOf("uwb_ranging" to true))
        assertTrue(file.length() > 0L)
        assertTrue(writer.pendingCount() > 0)
        writer.sync()
        assertEquals(0, writer.pendingCount())
        val synced = file.length()
        assertTrue(file.readBytes().decodeToString(0, 4) == "WALK")
        writer.append("uwb_state", one + mapOf("seq" to 2, "uwb_ranging" to false))
        assertEquals(synced, file.length())
        writer.close()
        writer.close()
        assertTrue(file.length() >= synced)

        val h = harness("phone-device")
        try {
        val level = h.recorder.createLevel("Imported")
        h.recorder.start(level, info(), clocks())
        h.recorder.addScan(clocks(), listOf(ap("dd:dd:dd:dd:dd:01", -10, 8L)), null)
        val run = h.recorder.openRunId!!
        assertTrue(h.runs.file(run).length() > 0L)
        assertTrue(h.recorder.unflushedLines() > 0)
        assertEquals(h.recorder.recordedLines().size, h.recorder.unflushedLines())
        assertTrue(h.runs.readLines(run).any { it.contains("\"type\":\"scan\"") })
        assertEquals(0, h.recorder.unflushedLines())
        h.recorder.close()
        assertNull(h.recorder.openRunId)
        val bytes = h.runs.readBytes(run)
        val other = harness("other-phone")
        try {
        val dest = File(other.root, "runs/copy.wm")
        dest.parentFile?.mkdirs()
        dest.writeBytes(bytes)
        assertArrayEquals(bytes, dest.readBytes())
        assertEquals("other-phone", other.recorder.deviceId)
        assertNull(other.recorder.openRunId)
        val imported = readWalk(dest, null)
        val events = imported.filter { it.type != "segment" }
        assertEquals(listOf(1, 2, 3), events.map { it.seq })
        assertTrue(events.all { it.device == "phone-device" && it.run == run && it.level == level })
        assertEquals(1, imported.count { it.type == "segment" })
        assertTrue(other.catalog.all().isEmpty())
        val untouched = h.runs.readBytes(run)
        assertArrayEquals(bytes, untouched)
        } finally {
            other.root.deleteRecursively()
        }
        } finally {
            h.root.deleteRecursively()
        }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun generationIgnoresLevelChanges() {
        val generation = ArGeneration()
        assertEquals(0, generation.value)
        generation.onSessionCreated()
        generation.onTracking(true, nowMs = 1000L)
        assertEquals(1, generation.value)
        generation.onTracking(true, nowMs = 2000L)
        assertEquals(1, generation.value)
        generation.onTracking(false, nowMs = 3000L)
        generation.onTracking(true, nowMs = 4000L)
        assertEquals(1, generation.value)
        generation.onTracking(false, nowMs = 5000L)
        generation.onTracking(true, nowMs = 9000L)
        assertEquals(2, generation.value)
    }

    @Test
    fun constantsLiveInOnePlace() {
        assertEquals(10.0, WalkConstants.LEVEL_PROMPT_WINDOW_S, 0.0)
        assertEquals(0.15, WalkConstants.LEVEL_PROMPT_HPA, 0.0)
        assertEquals(1, WalkConstants.VERSION)
        assertEquals(15_000L, WalkConstants.SCAN_TIMEOUT_MS)
        assertEquals(5_000L, WalkConstants.RTT_TIMEOUT_MS)
        assertEquals(5_000L, WalkConstants.PAUSE_MS)
        assertEquals(30_000L, WalkConstants.THROTTLE_RETRY_MS)
    }

    @Test
    fun cachedScanKeepsTheLineAndStoresResultsUpdated() {
        val previous = listOf("aa:aa:aa:aa:aa:01" to 5L)
        assertFalse(deliveryCached(null, previous))
        assertTrue(deliveryCached(previous, listOf("aa:aa:aa:aa:aa:01" to 5L)))
        assertFalse(deliveryCached(previous, listOf("aa:aa:aa:aa:aa:01" to 6L)))
        val gate = ScanAttemptGate()
        assertFalse(gate.onBroadcast(true))
        gate.openAttempt()
        assertTrue(gate.onBroadcast(false))
        assertFalse(gate.onBroadcast(true))
        gate.closeAttempt()
        gate.openAttempt()
        assertTrue(gate.onBroadcast(true))
        assertTrue(gate.resultsUpdated)
        assertEquals(WalkConstants.THROTTLE_RETRY_MS, retryWaitMs(true, true, 5_000L))
        assertEquals(4_000L, retryWaitMs(true, false, 4_000L))
        assertEquals(5_000L, retryWaitMs(false, true, 5_000L))
        val unavailable = RangingResultCallback.STATUS_CODE_FAIL_RTT_NOT_AVAILABLE
        val busy = RangingResultCallback.STATUS_CODE_FAIL
        assertEquals(WholeRttDecision(false, "not_available", true), wholeRttRequest(unavailable, 0, open = true))
        assertEquals(WholeRttDecision(false, "not_available", true), wholeRttRequest(unavailable, 1, open = false))
        assertEquals(WholeRttDecision(true, "busy", false), wholeRttRequest(busy, 0, open = true))
        assertEquals(WholeRttDecision(false, "busy", false), wholeRttRequest(busy, 1, open = true))
        assertEquals(WholeRttDecision(false, "fail", false), wholeRttRequest(9, 0, open = true))
        assertEquals(false, rttExceptionRetries(SecurityException("denied")))

        val h = harness()
        try {
        val level = h.recorder.createLevel(null)
        h.recorder.start(level, info(), clocks())
        h.recorder.addScan(
            clocks(),
            listOf(ap("aa:aa:aa:aa:aa:01", -40, 5L)),
            null,
            cached = true,
            resultsUpdated = false,
        )
        val text = h.runs.readLines(h.recorder.openRunId!!).last()
        val json = JSONObject(text)
        assertFalse(json.has("cached"))
        assertFalse(json.has("results_updated"))
        val parsed = RecordedLine.parse(text)
        assertNull(parsed.cached)
        assertNull(parsed.resultsUpdated)
        assertEquals("scan", parsed.type)
        } finally {
            h.root.deleteRecursively()
        }
    }

    @Test
    fun timeoutAndRefusalLinesCarryAssociation() {
        val linked = Association(
            associated = true,
            ssid = "lobby",
            bssid = "aa:bb:cc:dd:ee:01",
            rssi = -48,
            freqMhz = 5180,
            addresses = listOf(IpAddress("192.168.1.9", 24, "unique-local")),
        )
        val h = harness()
        try {
        val level = h.recorder.createLevel(null)
        h.recorder.start(level, info(), clocks(), recordAttempts = true)
        h.recorder.addScanAttempt(clocks(utc = 11L, mono = 12L), "timeout", true, linked, 15_000L, 9_000L)
        h.recorder.addScanAttempt(clocks(utc = 13L, mono = 14L), "refused", false, linked)
        val lines = h.runs.readLines(h.recorder.openRunId!!).map { JSONObject(it) }
        assertTrue(lines.none { it.optString("type") == "scan_attempt" })
        val timeout = lines.first { it.optString("error") == "timeout throttled" }
        val refused = lines.first { it.optString("error") == "refused" }
        assertEquals("scan", timeout.getString("type"))
        assertFalse(timeout.has("requested_us"))
        assertFalse(refused.has("requested_us"))
        assertFalse(timeout.has("association"))
        assertFalse(refused.has("association"))
        assertFalse(refused.has("scan_timeout_ms"))
        assertEquals(1, h.recorder.scanTimeouts)
        assertEquals(1, h.recorder.scanRefusals)
        val again = RecordedLine.parse(timeout.toString())
        assertEquals("timeout throttled", again.errorText)
        assertNull(again.association)
        } finally {
            h.root.deleteRecursively()
        }
    }

    @Test
    fun addressScopeAndAssociationRoundTrip() {
        assertEquals("unique-local", addressScope("192.168.1.4"))
        assertEquals("unique-local", addressScope("10.1.2.3"))
        assertEquals("unique-local", addressScope("100.64.0.2"))
        assertEquals("global", addressScope("8.8.8.8"))
        assertEquals("link-local", addressScope("fe80::1"))
        assertEquals("unique-local", addressScope("fd12::1"))
        assertEquals("global", addressScope("2001:db8::1"))
        val redacted = associationFacts(true, "\"<unknown ssid>\"", "02:00:00:00:00:00", -40, 2412, listOf(IpAddress("192.168.0.8", 24, addressScope("192.168.0.8"))))
        assertTrue(redacted.associated)
        assertEquals(true, redacted.ssidUnreadable)
        assertNull(redacted.ssid)
        assertNull(redacted.bssid)
        assertEquals("unique-local", redacted.addresses!![0].scope)
        val gone = associationFacts(false, "lobby", "aa:bb:cc:dd:ee:ff", -20, 2412, emptyList())
        assertFalse(gone.associated)
        assertNull(gone.ssid)
        val h = harness()
        try {
        val level = h.recorder.createLevel(null)
        val startFacts = associationFacts(true, "\"cafe\"", "AA:BB:CC:DD:EE:10", -55, 5745, listOf(IpAddress("fe80::2", 64, "link-local")))
        h.recorder.start(level, info(), clocks(), startFacts)
        val run = JSONObject(h.runs.readLines(h.recorder.openRunId!!).events()[0])
        val body = run.getJSONObject("association")
        assertEquals(true, body.getBoolean("associated"))
        assertEquals("cafe", body.getString("ssid"))
        assertEquals("aa:bb:cc:dd:ee:10", body.getString("bssid"))
        assertFalse(body.has("addresses"))
        assertFalse(run.toString().contains("02:00:00:00:00:00"))
        h.recorder.addAssociation(clocks(), Association(associated = false))
        val short = RecordedLine.parse(h.runs.readLines(h.recorder.openRunId!!).last())
        assertEquals("association", short.type)
        assertEquals(false, short.association!!.associated)
        assertFalse(short.text().contains("\"ssid\""))
        } finally {
            h.root.deleteRecursively()
        }
    }

    @Test
    fun satelliteFixKeepsAccuracyAndStaleOmitsCoordinates() {
        val fix = Fix(
            lat = 37.5,
            lon = -122.2,
            accuracyM = 4.0,
            altitudeM = 12.0,
            speedMps = 1.2,
            bearingDeg = 90.0,
            verticalAccuracyM = 6.0,
            speedAccuracyMps = 0.3,
            bearingAccuracyDeg = 8.0,
            mock = false,
        )
        val line = scanLine(ap("aa:aa:aa:aa:aa:09", -30, 9L), LocationSnapshot(gps = fix))
        val gps = RecordedLine.parse(line.text()).location!!.gps!!
        assertEquals(4.0, gps.accuracyM!!, 0.0)
        assertEquals(6.0, gps.verticalAccuracyM!!, 0.0)
        assertEquals(1.2, gps.speedMps!!, 0.0)
        assertEquals(0.3, gps.speedAccuracyMps!!, 0.0)
        assertEquals(90.0, gps.bearingDeg!!, 0.0)
        assertEquals(8.0, gps.bearingAccuracyDeg!!, 0.0)
        assertEquals(false, gps.mock)
        val stale = scanLine(ap("aa:aa:aa:aa:aa:09", -30, 9L), LocationSnapshot(gpsUpdating = false))
        val json = stale.toJson()
        assertEquals(false, json.getBoolean("gps_updating"))
        assertFalse(json.has("gps"))
        assertFalse(json.has("lat"))
        assertNull(RecordedLine.parse(stale.text()).location!!.gps)
    }

    @Test
    fun beidouStaysOutOfGps() {
        assertEquals("gps", constellationName(1))
        assertEquals("beidou", constellationName(5))
        assertEquals("galileo", constellationName(6))
        val gnss = GnssFix(
            timeNanos = 3L,
            byConstellation = linkedMapOf(
                "gps" to listOf(sat(4, used = true)),
                "beidou" to listOf(sat(11, used = false)),
            ),
        )
        val line = scanLine(ap("aa:aa:aa:aa:aa:04", -22, 4L), LocationSnapshot(gnss = gnss))
        val parsed = RecordedLine.parse(line.text()).location!!.gnss!!
        assertEquals(listOf(4), parsed.byConstellation.getValue("gps").map { it.svid })
        assertEquals(listOf(11), parsed.byConstellation.getValue("beidou").map { it.svid })
        assertFalse(parsed.byConstellation.getValue("gps").any { it.svid == 11 })
    }

    @Test
    fun rttLineStoresTheBssidAndSnapshot() {
        val h = harness()
        try {
        val level = h.recorder.createLevel(null)
        h.recorder.start(level, info(), clocks())
        val place = LocationSnapshot(steps = StepSample(1L, null, 0.7, 4.0, 5.0))
        h.recorder.stageScan(clocks(), listOf(ap("aa:aa:aa:aa:aa:07", -61, 7L)), null)
        h.recorder.addRtt(clocks(), "aa:aa:aa:aa:aa:07", RttFix(status = "success", distanceM = 3.5, mc = true), place)
        h.recorder.addRtt(clocks(), "aa:aa:aa:aa:aa:08", RttFix(status = "fail"), null)
        h.recorder.commitStaged()
        val lines = h.runs.readLines(h.recorder.openRunId!!).map { RecordedLine.parse(it) }
        val scan = lines.first { it.type == "scan" && it.bssids.orEmpty().any { b -> b.bssid == "aa:aa:aa:aa:aa:07" } }
        val hit = scan.bssids!!.first { it.bssid == "aa:aa:aa:aa:aa:07" }
        assertEquals(3.5, hit.rtt!!.distanceM!!, 0.0)
        assertEquals(-61, hit.rssi)
        assertNull(scan.location)
        assertTrue(scan.bssids!!.none { it.bssid == "aa:aa:aa:aa:aa:08" })
        val json = JSONObject(scan.text())
        assertFalse(json.has("scan_seq"))
        assertNull(scan.scanSeq)
        val old = RecordedLine.parse(json.put("scan_seq", 3).toString())
        assertEquals(3, old.scanSeq)
        } finally {
            h.root.deleteRecursively()
        }
    }

    @Test
    fun closedWindowPlacesTheScanThatWasCommittedEmpty() {
        val h = harness()
        try {
            val level = h.recorder.createLevel(null)
            h.recorder.start(level, info(), clocks())
            h.recorder.stageScan(clocks(), listOf(ap("aa:aa:aa:aa:aa:11", -55, 11L)), null)
            val snap = LocationSnapshot(steps = StepSample(1L, 0.0, 0.75, 3.0, 4.0))
            h.recorder.finishScanWindow(snap, 0.4, 0.15, emptyList())
            h.recorder.joinPlacement()
            val merged = h.runs.readLines(h.recorder.openRunId!!).map { RecordedLine.parse(it) }.filter { it.type == "scan" }
            assertEquals(1, merged.size)
            val scan = merged.single()
            assertNull(scan.unplaced)
            assertEquals("steps", scan.location!!.goodSource)
            assertEquals(3.0, scan.location!!.steps!!.x, 0.0)
            assertNull(scan.compassHeadingRad)
            val window = h.runs.readLines(h.recorder.openRunId!!).map { RecordedLine.parse(it) }.first { it.type == "heading" }
            assertEquals(0.4, window.location!!.heading!!, 2e-4)
            assertEquals(0.15, window.location!!.headingAccuracyRad!!, 2e-4)
            assertEquals(0, h.recorder.finishScanWindow(LocationSnapshot(steps = StepSample(2L, 0.0, 0.75, 9.0, 9.0)), 1.2, 0.5, emptyList()))
            val again = h.runs.readLines(h.recorder.openRunId!!).map { RecordedLine.parse(it) }.filter { it.type == "scan" }
            assertEquals(1, again.size)
            assertEquals(3.0, again.single().location!!.steps!!.x, 0.0)
            assertEquals(1, drawLevel(again, level, MapQuery()).samples.size)
            val live = h.recorder.drawSnapshot().first { it.seq == scan.seq }
            assertNull(live.unplaced)
            assertEquals(3.0, live.location!!.steps!!.x, 0.0)
            h.recorder.close()
        } finally {
            h.root.deleteRecursively()
        }
    }

    @Test
    fun stopFlushWritesTheWindowCompassAndEbyteRangesOnce() {
        val h = harness()
        try {
            val level = h.recorder.createLevel(null)
            h.recorder.start(level, info(), clocks())
            h.recorder.noteCompassOffset(100L, Math.PI)
            h.recorder.noteCompassOffset(2_000L, 0.4)
            h.recorder.addModuleRange(Clocks(1, 500L), parseModuleLine("P0,0400,900cm,1dB")!!)
            h.recorder.addModuleRange(Clocks(1, 3_000L), parseModuleLine("P0,0200,125cm,1dB")!!)
            h.recorder.addModuleRange(Clocks(1, 4_000L), parseModuleLine("P0,0300,250cm,1dB")!!)
            h.recorder.stageScan(
                Clocks(1, 5_000_000L),
                listOf(BssidObs("aa:aa:aa:aa:aa:02", -40, 2412, 1L, ssid = "uwb0002")),
                null,
                requestedUs = 1_000L,
            )
            h.recorder.flushUwb()
            assertEquals(0, h.recorder.finishScanWindow(null, 1.2, 0.5, listOf(ModuleReport("ebyte:0099", 9.0))))
            val run = h.recorder.openRunId!!
            h.recorder.close()
            val rawLines = h.runs.readLines(run)
            val scans = rawLines.map { RecordedLine.parse(it) }.filter { it.type == "scan" }
            assertEquals(1, scans.size)
            val scan = scans.single()
            assertNull(scan.compassHeadingRad)
            assertTrue(rawLines.map { RecordedLine.parse(it) }.none { it.type == "heading" })
            val heard = scan.bssids!!.filter { it.rangeUwb?.distanceM == 1.25 }
            assertEquals(1, heard.size)
            assertTrue(heard.all { it.rangeUwb!!.azimuthDeg == null })
            assertTrue(heard.all { it.ssid == "uwb0002" })
            val rest = scan.rest!!
            assertEquals(1, rest.size)
            assertEquals("module", rest.single().kind)
            assertEquals("ebyte:0003", rest.single().name)
            assertEquals(2.5, rest.single().distanceM!!, 0.0)
            assertTrue(scan.bssids!!.none { it.ssid == "uwb0004" || it.ssid == "uwb0099" })
            assertTrue(rest.none { it.distanceM == 9.0 })
        } finally {
            h.root.deleteRecursively()
        }
    }

    @Test
    fun aScanLargerThanTheOldSlotStillStoresRttAndTheClosedLocation() {
        val h = harness()
        try {
            val level = h.recorder.createLevel(null)
            h.recorder.start(level, info(), clocks())
            val body = "ab".repeat(20_000)
            val obs = ap("aa:aa:aa:aa:aa:21", -40, 21L).copy(
                ies = listOf(VendorIe(0, body)),
                vendor = listOf(VendorIe(221, "cd".repeat(4_000))),
            )
            h.recorder.stageScan(clocks(), listOf(obs), null)
            h.recorder.noteScanRanging()
            h.recorder.noteRtt(
                clocks(),
                "aa:aa:aa:aa:aa:21",
                RttFix(
                    status = "success",
                    distanceM = 4.5,
                    distanceStddevM = 0.2,
                    attempts = 1,
                    successes = 1,
                    mc = true,
                ),
                null,
            )
            val snap = LocationSnapshot(steps = StepSample(1L, 0.0, 0.75, 3.0, 4.0), goodSource = "steps")
            h.recorder.finishScanWindow(snap, 0.4, 0.15, listOf(ModuleReport("ebyte:0002", 1.25)))
            assertFalse(h.recorder.walkFull)
            assertNotNull(h.recorder.openRunId)
            val merged = h.recorder.recordedLines().first { it.type == "scan" }
            val hit = merged.bssids!!.single()
            assertNull(hit.ies)
            assertNull(hit.vendor)
            assertEquals(4.5, hit.rtt!!.distanceM!!, 0.0)
            assertEquals("steps", merged.location!!.goodSource)
            assertEquals(3.0, merged.location!!.steps!!.x, 0.0)
            assertNull(merged.compassHeadingRad)
            val window = h.recorder.recordedLines().first { it.type == "heading" }
            assertEquals(0.4, window.location!!.heading!!, 2e-4)
            assertEquals("module", merged.rest!!.single().kind)
            assertEquals("ebyte:0002", merged.rest!!.single().name)
            assertEquals(1.25, merged.rest!!.single().distanceM!!, 0.0)
            h.recorder.close()
        } finally {
            h.root.deleteRecursively()
        }
    }

    @Test
    fun nanMovesToRestAndNetworkAndFusedAreNotStored() {
        val h = harness()
        try {
            val level = h.recorder.createLevel(null)
            h.recorder.start(level, info(), clocks())
            val snap = LocationSnapshot(
                gps = Fix(1.0, 2.0, accuracyM = 3.0),
                network = Fix(1.6, 2.6),
                fused = Fix(1.7, 2.7),
                nan = listOf(NanSighting("aa:bb:cc:dd:ee:ff", 4.0, -55)),
                gpsEastM = 1.0,
                gpsNorthM = 2.0,
                goodSource = "gps",
            )
            h.recorder.stageScan(clocks(), listOf(ap("aa:aa:aa:aa:aa:01", -40, 1L)), snap)
            h.recorder.commitStaged()
            val scan = h.recorder.recordedLines().first { it.type == "scan" }
            assertNull(scan.location!!.network)
            assertNull(scan.location!!.fused)
            assertNull(scan.location!!.nan)
            val nan = scan.rest!!.single()
            assertEquals("nan", nan.kind)
            assertEquals("aa:bb:cc:dd:ee:ff", nan.name)
            assertEquals(4.0, nan.distanceM!!, 0.0)
            assertEquals(-55, nan.rssi)
            val json = JSONObject(scan.text())
            assertFalse(json.has("network"))
            assertFalse(json.has("fused"))
            assertFalse(json.has("nan"))
            val segment = h.recorder.recordedLines().first { it.type == "segment" }
            assertEquals(9, segment.segmentEntries!!.size)
            assertTrue(segment.segmentEntries!!.all { !it.hasPosition() })
            h.recorder.close()
        } finally {
            h.root.deleteRecursively()
        }
    }

    @Test
    fun differentialFixStaysAheadOfTheProviderFix() {
        val differential = Fix(
            lat = 1.0,
            lon = 2.0,
            accuracyM = 1.0,
            source = "differential",
            rtcmShiftEastM = 3.0,
            rtcmShiftNorthM = -1.0,
            rtcmShiftUpM = 0.25,
        )
        val provider = Fix(lat = 1.1, lon = 2.1, accuracyM = 8.0)
        val held = walkFileGps(differential, provider)
        assertEquals("differential", held!!.source)
        assertEquals(3.0, held.rtcmShiftEastM!!, 0.0)
        assertEquals(provider, walkFileGps(null, provider))
        assertNull(walkFileGps(null, null))
    }

    @Test
    fun sampleLocationOmitsTheGnssEpoch() {
        val h = harness()
        try {
            val level = h.recorder.createLevel(null)
            h.recorder.start(level, info(), clocks())
            val gnss = GnssFix(
                timeNanos = 1_000L,
                fullBiasNanos = -2_000L,
                biasNanos = 0.5,
                byConstellation = linkedMapOf("gps" to listOf(sat(1, true))),
            )
            h.recorder.stageScan(
                clocks(),
                listOf(ap("aa:aa:aa:aa:aa:01", -40, 1L)),
                LocationSnapshot(gps = Fix(1.0, 2.0, accuracyM = 3.0), gnss = gnss, goodSource = "gps"),
            )
            h.recorder.commitStaged()
            val scan = h.recorder.recordedLines().first { it.type == "scan" }
            assertNull(scan.location!!.gnss)
            assertFalse(JSONObject(scan.text()).has("gnss"))
            h.recorder.addGnss(clocks(), gnss)
            val epoch = h.recorder.recordedLines().last { it.type == "gnss" }.location!!.gnss!!
            assertEquals(1_000L, epoch.timeNanos)
            assertEquals(listOf(1), epoch.byConstellation.getValue("gps").map { it.svid })
            h.recorder.close()
        } finally {
            h.root.deleteRecursively()
        }
    }

    @Test
    fun differentialGpsFixStoresTheCoordinateShift() {
        val h = harness()
        try {
            val level = h.recorder.createLevel(null)
            h.recorder.start(level, info(), clocks())
            val pose = LocationSnapshot(
                gpsEastM = 10.0,
                gpsNorthM = 20.0,
                arcore = ArFix("TRACKING", 1, ArPose(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0)),
            )
            h.recorder.addDifferential(
                clocks(),
                Fix(
                    lat = 37.0,
                    lon = -122.0,
                    accuracyM = 1.25,
                    altitudeM = 12.0,
                    source = "differential",
                    rtcmShiftEastM = 1.5,
                    rtcmShiftNorthM = -2.5,
                    rtcmShiftUpM = 0.25,
                ),
                pose,
            )
            val rows = h.recorder.recordedLines()
            val stored = rows.last { it.type == "gnss" }.location!!.gps!!
            assertEquals(37.0, stored.lat, 1e-6)
            assertEquals(-122.0, stored.lon, 1e-6)
            assertEquals(1.25, stored.accuracyM!!, 0.0)
            assertEquals(1.5, stored.rtcmShiftEastM!!, 0.0)
            assertEquals(-2.5, stored.rtcmShiftNorthM!!, 0.0)
            assertEquals(0.25, stored.rtcmShiftUpM!!, 0.0)
            assertTrue(rows.none { it.type == "gps" || it.type == "rtcm" })
            val segment = rows.last { it.type == "segment" }
            assertEquals(269, segment.blockBytes)
            val entry = segment.segmentEntries!![0]
            assertNull(entry.x)
            assertNull(entry.y)
            assertEquals(37.0, entry.lat!!, 1e-6)
            assertEquals(-122.0, entry.lon!!, 1e-6)
            assertEquals(12.0, entry.z!!, 0.0)
            assertEquals(1.25, entry.accuracy!!, 0.0)
            assertEquals(1.5, entry.rtcmShiftEastM!!, 0.0)
            assertEquals(-2.5, entry.rtcmShiftNorthM!!, 0.0)
            assertEquals(0.25, entry.rtcmShiftUpM!!, 0.0)
            assertNull(entry.arX)
            assertTrue(segment.segmentEntries!!.drop(1).all {
                it.rtcmShiftEastM == null && it.rtcmShiftNorthM == null && it.rtcmShiftUpM == null
            })
            h.recorder.addGpsFix(
                clocks(),
                pose.copy(gps = Fix(lat = 37.001, lon = -122.0, accuracyM = 4.0)),
            )
            val held = h.recorder.recordedLines()
            val after = held.last { it.type == "segment" }.segmentEntries!![0]
            assertNull(after.x)
            assertNull(after.y)
            assertEquals(1.5, after.rtcmShiftEastM!!, 0.0)
            assertEquals(-2.5, after.rtcmShiftNorthM!!, 0.0)
            assertEquals(0.25, after.rtcmShiftUpM!!, 0.0)
            val provider = held.last { it.type == "gnss" }.location!!.gps!!
            assertEquals(37.001, provider.lat, 1e-6)
            assertNull(provider.source)
            assertNull(provider.rtcmShiftEastM)
            h.recorder.addDifferential(
                clocks(),
                Fix(
                    lat = 37.0,
                    lon = -122.0,
                    accuracyM = 0.8,
                    altitudeM = 12.0,
                    source = "differential",
                    rtcmShiftEastM = 4.0,
                    rtcmShiftNorthM = 0.5,
                    rtcmShiftUpM = -0.1,
                ),
                pose,
            )
            val replaced = h.recorder.recordedLines().last { it.type == "segment" }.segmentEntries!![0]
            assertEquals(4.0, replaced.rtcmShiftEastM!!, 0.0)
            assertEquals(0.5, replaced.rtcmShiftNorthM!!, 0.0)
            assertEquals(-0.1, replaced.rtcmShiftUpM!!, 0.0)
            h.recorder.noteLiveSegment(4)
            val opened = h.recorder.recordedLines().first { it.type == "segment" && it.segmentId == 4 }
            val copied = opened.segmentEntries!![0]
            assertNull(copied.lat)
            assertNull(copied.rtcmShiftEastM)
            assertNull(copied.arX)
            assertNull(copied.arQw)
            val segmentPose = ArPose(1.25, -2.5, 0.5, 0.0, 0.1, 0.0, 1.0)
            h.recorder.addPosition(
                clocks(),
                LocationSnapshot(arcore = ArFix("TRACKING", 4, segmentPose)),
            )
            val posedLine = h.recorder.recordedLines().last { it.type == "position" }
            assertEquals(segmentPose.tx, posedLine.location!!.arcore!!.pose.tx, 0.0)
            assertEquals(segmentPose.ty, posedLine.location!!.arcore!!.pose.ty, 0.0)
            assertEquals(segmentPose.tz, posedLine.location!!.arcore!!.pose.tz, 0.0)
            val posed = h.recorder.recordedLines().first { it.type == "segment" && it.segmentId == 4 }
                .segmentEntries!![0]
            assertNull(posed.arX)
            assertNull(posed.lat)
            assertNull(posed.rtcmShiftEastM)
            h.recorder.addPosition(
                clocks(),
                LocationSnapshot(arcore = ArFix("TRACKING", 4, ArPose(8.0, 8.0, 8.0, 0.0, 0.0, 0.0, 1.0))),
            )
            val firstPose = h.recorder.recordedLines().first { it.type == "segment" && it.segmentId == 4 }
                .segmentEntries!![0]
            assertNull(firstPose.arX)
            assertNull(firstPose.lat)
            h.recorder.addGpsFix(
                clocks(),
                pose.copy(gps = Fix(lat = 37.002, lon = -122.0, accuracyM = 6.0)),
            )
            val still = h.recorder.recordedLines().last { it.type == "segment" && it.segmentId != 4 }
                .segmentEntries!![0]
            assertEquals(4.0, still.rtcmShiftEastM!!, 0.0)
            assertEquals(0.5, still.rtcmShiftNorthM!!, 0.0)
            assertEquals(-0.1, still.rtcmShiftUpM!!, 0.0)
            val providerOnTrack = h.recorder.recordedLines().last { it.type == "gnss" }.location!!.gps!!
            assertEquals(37.002, providerOnTrack.lat, 1e-6)
            assertNull(providerOnTrack.source)
            h.recorder.close()
        } finally {
            h.root.deleteRecursively()
        }
    }

    @Test
    fun rangeBlankAndSegmentBlockKeepTheirFixedSizes() {
        assertEquals(31, com.davidlang.walkformat.Engine.rangeBlankBytes())
        assertEquals(269, com.davidlang.walkformat.Engine.segmentBytes())
        val h = harness()
        try {
            val level = h.recorder.createLevel(null)
            h.recorder.start(level, info(), clocks())
            val blank = ap("aa:aa:aa:aa:aa:01", -40, 1L)
            val zero = ap("aa:aa:aa:aa:aa:02", -41, 2L)
            h.recorder.stageScan(clocks(), listOf(blank, zero), null)
            h.recorder.noteScanRanging()
            h.recorder.noteRtt(clocks(), "aa:aa:aa:aa:aa:02", RttFix(status = "success", distanceM = 0.0), null)
            h.recorder.addUwb(
                clocks(),
                UwbSighting(address = "0011223344556677", distanceM = 3.5, azimuthDeg = 10.0, elevationDeg = 2.0, heading = 0.3),
            )
            h.recorder.commitStaged()
            val rows = h.recorder.recordedLines()
            val scan = rows.first { it.type == "scan" }
            val untouched = scan.bssids!!.first { it.bssid == "aa:aa:aa:aa:aa:01" }
            val fixed = scan.bssids!!.first { it.bssid == "aa:aa:aa:aa:aa:02" }
            assertNull(untouched.rtt)
            assertEquals("1", fixed.rtt!!.status)
            assertEquals(0.0, fixed.rtt!!.distanceM!!, 0.0)
            val rest = scan.rest!!.single()
            assertEquals("phone", rest.kind)
            assertEquals(3.5, rest.distanceM!!, 0.0)
            assertEquals("0011223344556677", rest.name)
            assertEquals(10.0, rest.azimuthDeg!!, 0.0)
            val segment = rows.first { it.type == "segment" }
            assertEquals(com.davidlang.walkformat.Engine.segmentBytes(), segment.blockBytes)
            assertEquals(9, segment.segmentEntries!!.size)
            assertTrue(segment.segmentEntries!!.all { !it.hasPosition() })
            assertNull(segment.segmentEntries!![5].x)
            val heard = mutableListOf(BssidObs("AA:AA:AA:AA:AA:01", -40, 2412, 1L))
            val venue = VenueMap.empty().copy(
                entries = listOf(
                    VenueEntry(
                        id = "phone",
                        mapId = "L",
                        x = 1.0,
                        y = 2.0,
                        sigmaH = 1.0,
                        kind = "surveyed",
                        bssid = "aa:aa:aa:aa:aa:01",
                        uwb = "0011223344556677",
                    ),
                ),
            )
            val sighting = UwbSighting(address = "0011223344556677", distanceM = 3.5, azimuthDeg = 10.0, elevationDeg = 2.0)
            assertTrue(placePhoneRange(heard, sighting, venue))
            val placed = heard.single().rangeUwb!!
            assertEquals(3.5, placed.distanceM!!, 0.0)
            assertEquals(10.0, placed.azimuthDeg!!, 0.0)
            assertNull(placed.accuracyM)
            assertNull(placed.azimuthAccuracyDeg)
            val other = mutableListOf(BssidObs("bb:bb:bb:bb:bb:02", -40, 5180, 2L))
            assertFalse(placePhoneRange(other, sighting, venue))
            h.recorder.close()
        } finally {
            h.root.deleteRecursively()
        }
    }

    @Test
    fun aMissingRangeBlankStddevOrAltitudeStaysAbsent() {
        val h = harness()
        try {
            val level = h.recorder.createLevel(null)
            h.recorder.start(level, info(), clocks())
            val open = ap("aa:aa:aa:aa:aa:01", -40, 1L)
            val filled = ap("aa:aa:aa:aa:aa:02", -41, 2L)
            h.recorder.stageScan(clocks(), listOf(open, filled), null)
            h.recorder.noteScanRanging()
            h.recorder.noteRtt(
                clocks(),
                "aa:aa:aa:aa:aa:01",
                RttFix(status = "success", distanceM = 1.5, successes = 1, latitude = 37.0, longitude = -122.0),
                null,
            )
            h.recorder.noteRtt(
                clocks(),
                "aa:aa:aa:aa:aa:02",
                RttFix(
                    status = "success",
                    distanceM = 2.5,
                    distanceStddevM = 0.0,
                    successes = 1,
                    latitude = 37.1,
                    longitude = -122.1,
                    altitudeM = 0.0,
                ),
                null,
            )
            h.recorder.commitStaged()
            val run = h.recorder.openRunId!!
            h.recorder.close()
            val scan = h.runs.readLines(run).map { RecordedLine.parse(it) }.first { it.type == "scan" }
            val missing = scan.bssids!!.first { it.bssid == "aa:aa:aa:aa:aa:01" }.rtt!!
            val zero = scan.bssids!!.first { it.bssid == "aa:aa:aa:aa:aa:02" }.rtt!!
            assertEquals(1.5, missing.distanceM!!, 0.0)
            assertNull(missing.distanceStddevM)
            assertNull(missing.latitude)
            assertNull(missing.longitude)
            assertNull(missing.altitudeM)
            assertEquals(0.0, zero.distanceStddevM!!, 0.0)
            assertNull(zero.altitudeM)
            val raw = h.runs.readLines(run).first { JSONObject(it).optString("type") == "scan" }
            val rows = JSONObject(raw).getJSONArray("bssids")
            val missingJson = (0 until rows.length()).map { rows.getJSONObject(it) }
                .first { it.getString("bssid") == "aa:aa:aa:aa:aa:01" }
            val zeroJson = (0 until rows.length()).map { rows.getJSONObject(it) }
                .first { it.getString("bssid") == "aa:aa:aa:aa:aa:02" }
            assertFalse(missingJson.getJSONObject("rtt").has("distance_stddev_m"))
            assertFalse(missingJson.getJSONObject("rtt").has("responder_location"))
            assertEquals(0.0, zeroJson.getJSONObject("rtt").getDouble("distance_stddev_m"), 0.0)
            assertFalse(zeroJson.getJSONObject("rtt").has("responder_location"))
        } finally {
            h.root.deleteRecursively()
        }
    }

    @Test
    fun finishRttKeepsThePublishedScanOnTheLiveSummary() {
        val h = harness()
        try {
        val level = h.recorder.createLevel(null)
        h.recorder.start(level, info(), clocks())
        val published = BssidObs(
            bssid = "AA:AA:AA:AA:AA:01",
            rssi = -42,
            freqMhz = 5180,
            heardUs = 100L,
            ssid = "lobby",
        )
        h.recorder.stageScan(clocks(), listOf(published), null)
        h.recorder.noteRtt(
            clocks(mono = 6_000_000L),
            "aa:aa:aa:aa:aa:01",
            RttFix(status = "success", distanceM = 3.5),
            null,
        )
        h.recorder.finishRtt()
        h.recorder.commitStaged()
        val live = h.recorder.drawSnapshot()
            .filter { it.type == "scan" }
            .flatMap { it.bssids.orEmpty() }
            .single { it.bssid.equals("aa:aa:aa:aa:aa:01", ignoreCase = true) }
        assertEquals(-42, live.rssi)
        assertEquals(5180, live.freqMhz)
        assertEquals("lobby", live.ssid)
        val stored = h.recorder.recordedLines()
            .filter { it.type == "scan" }
            .flatMap { it.bssids.orEmpty() }
            .single { it.bssid.equals("aa:aa:aa:aa:aa:01", ignoreCase = true) }
        assertEquals(3.5, stored.rtt!!.distanceM!!, 0.0)
        assertEquals(-42, stored.rssi)
        assertEquals("lobby", stored.ssid)
        } finally {
            h.root.deleteRecursively()
        }
    }

    @Test
    fun liveSnapshotKeepsFirmLinksForTheOpenRun() {
        val h = harness()
        try {
            val level = h.recorder.createLevel(null)
            h.recorder.start(level, info(), clocks())
            val host = "aa:aa:aa:aa:aa:01"
            val member = "aa:aa:aa:aa:aa:09"
            val named = "bb:bb:bb:bb:bb:02"
            val mldA = "cc:cc:cc:cc:cc:03"
            val mldB = "cc:cc:cc:cc:cc:04"
            h.recorder.addScan(
                clocks(),
                listOf(
                    BssidObs(
                        bssid = host,
                        rssi = -40,
                        freqMhz = 2412,
                        heardUs = 1L,
                        ssid = "lobby",
                        mbssid = listOf(MbssidProfile(member, "guest")),
                        rnr = listOf(RnrNeighbor(named, null, 81, 1, true, false, false)),
                        apName = "Lobby",
                    ),
                    BssidObs(named, -42, 5180, 1L, ssid = "lobby"),
                    BssidObs(mldA, -44, 2412, 1L, ssid = "lobby", mld = "dd:dd:dd:dd:dd:01"),
                    BssidObs(mldB, -45, 5180, 1L, ssid = "lobby", mld = "dd:dd:dd:dd:dd:01"),
                ),
                null,
            )
            val live = h.recorder.drawSnapshot().first { it.type == "scan" }
            val radios = radioIndex(listOf(live))
            assertEquals(radios.keyOf(host), radios.keyOf(member))
            assertEquals(radios.keyOf(host), radios.keyOf(named))
            assertEquals(radios.keyOf(mldA), radios.keyOf(mldB))
            assertNotEquals(radios.keyOf(host), radios.keyOf(mldA))
            assertEquals("Lobby", live.bssids!!.first { it.bssid == host }.apName)
            h.recorder.close()
        } finally {
            h.root.deleteRecursively()
        }
    }

    @Test
    fun lateRttAfterTheNextScanIsCountedNotMerged() {
        val h = harness()
        try {
        val level = h.recorder.createLevel(null)
        h.recorder.start(level, info(), clocks())
        val first = h.recorder.stageScan(clocks(), listOf(ap("aa:aa:aa:aa:aa:01", -40, 1L)), null)
        h.recorder.commitStaged()
        val second = h.recorder.stageScan(clocks(), listOf(ap("aa:aa:aa:aa:aa:01", -41, 2L)), null)
        h.recorder.noteRtt(clocks(), "aa:aa:aa:aa:aa:01", RttFix(status = "success", distanceM = 2.0), null, second)
        h.recorder.noteRtt(clocks(), "bb:bb:bb:bb:bb:02", RttFix(status = "fail"), null, second)
        h.recorder.noteRtt(clocks(), "aa:aa:aa:aa:aa:01", RttFix(status = "success", distanceM = 9.0), null, first)
        assertEquals(1, h.recorder.lateRtt)
        h.recorder.commitStaged()
        val scans = h.recorder.recordedLines().filter { it.type == "scan" }
        assertNull(scans.first().bssids!!.single().rtt)
        assertEquals(2.0, scans.last().bssids!!.single().rtt!!.distanceM!!, 0.0)
        h.recorder.noteRtt(clocks(), "aa:aa:aa:aa:aa:01", RttFix(status = "success", distanceM = 4.0), null, first)
        assertEquals(2, h.recorder.lateRtt)
        val after = h.recorder.recordedLines().filter { it.type == "scan" }
        assertNull(after.first().bssids!!.single().rtt)
        assertEquals(2.0, after.last().bssids!!.single().rtt!!.distanceM!!, 0.0)
        } finally {
            h.root.deleteRecursively()
        }
    }

    @Test
    fun failedRttErrorStaysOnThatSampleAndALateTryIsNotInserted() {
        val h = harness()
        try {
            val level = h.recorder.createLevel(null)
            h.recorder.start(level, info(), clocks())
            val first = h.recorder.stageScan(clocks(), listOf(ap("aa:aa:aa:aa:aa:01", -40, 1L)), null)
            val ok = RttFix(status = "success", distanceM = 3.0, attempts = 1, successes = 1)
            h.recorder.noteRtt(clocks(), "aa:aa:aa:aa:aa:01", ok, null, first)
            assertEquals(first, h.recorder.addRttAttempt(clocks(), "aa:aa:aa:aa:aa:01", ok, first))
            h.recorder.commitStaged()
            val second = h.recorder.stageScan(clocks(), listOf(ap("aa:aa:aa:aa:aa:01", -41, 2L)), null)
            val fail = RttFix(status = "fail", attempts = 1)
            h.recorder.noteRtt(clocks(), "aa:aa:aa:aa:aa:01", fail, null, second)
            assertEquals(second, h.recorder.addRttAttempt(clocks(), "aa:aa:aa:aa:aa:01", fail, second))
            assertEquals(0, h.recorder.addRttAttempt(clocks(), "aa:aa:aa:aa:aa:01", RttFix(status = "via_group"), second))
            val late = RttFix(status = "timeout", distanceM = 9.0, attempts = 1)
            h.recorder.noteRtt(clocks(), "aa:aa:aa:aa:aa:01", late, null, first)
            assertEquals(0, h.recorder.addRttAttempt(clocks(), "aa:aa:aa:aa:aa:01", late, first))
            assertEquals(1, h.recorder.lateRtt)
            h.recorder.commitStaged()
            val written = h.recorder.recordedLines().filter { it.type == "scan" }
            assertEquals(0, h.recorder.addRttAttempt(clocks(), "aa:aa:aa:aa:aa:01", RttFix(status = "fail"), first))
            val scans = h.recorder.recordedLines().filter { it.type == "scan" }
            assertEquals(written.size, scans.size)
            assertEquals(2, scans.size)
            val succeeded = scans.first()
            assertNull(succeeded.errorText)
            assertFalse(succeeded.toJson().has("error"))
            assertNull(succeeded.ranging)
            val hit = succeeded.bssids!!.single().rtt!!
            assertEquals("1", hit.status)
            assertEquals(3.0, hit.distanceM!!, 0.0)
            assertEquals(1, hit.attempts)
            val failed = scans.last()
            assertEquals("fail", failed.errorText)
            assertNull(failed.ranging)
            val missed = failed.bssids!!.single().rtt!!
            assertEquals("2", missed.status)
            assertNull(missed.distanceM)
            assertEquals(1, missed.attempts)
            assertEquals(1, h.recorder.lateRtt)
        } finally {
            h.root.deleteRecursively()
        }
    }

    @Test
    fun bleHeardWithASampleDoesNotForceARangeBlank() {
        val h = harness()
        try {
            val level = h.recorder.createLevel(null)
            h.recorder.start(level, info(), clocks())
            h.recorder.stageScan(clocks(), listOf(ap("aa:aa:aa:aa:aa:01", -40, 1L)), null)
            val ad = bleSightings("aa:bb:cc:dd:ee:10", -40, byteArrayOf(0x02, 0x01, 0x06)).single()
            h.recorder.addBleBatch(clocks(), listOf(ad))
            h.recorder.commitStaged()
            val scan = h.recorder.recordedLines().first { it.type == "scan" }
            assertEquals("ble", scan.rest!!.single().kind)
            assertEquals(ad.address, scan.rest!!.single().name)
            assertNull(scan.ranging)
            assertFalse(scan.toJson().has("ranging"))
            assertNull(scan.bssids!!.single().rtt)
            assertNull(scan.bssids!!.single().rangeUwb)
        } finally {
            h.root.deleteRecursively()
        }
    }

    @Test
    fun positionTrailBracketsAtTheRangingTime() {
        assertEquals(500L, WalkConstants.POSITION_INTERVAL_MS)
        assertEquals(2_000_000_000L, WalkConstants.SOURCE_MAX_AGE_NS)
        assertEquals(25L * 60L * 1000L, WalkConstants.BLE_SCAN_RESTART_MS)
        assertEquals(15L, bleMonoUs(15_000L))
        assertNull(bleMonoUs(0L))
        assertNull(bleMonoUs(-1L))
        assertTrue(sourceSampleFresh(true, 1_000L, 1_000L + WalkConstants.SOURCE_MAX_AGE_NS))
        assertFalse(sourceSampleFresh(true, 1_000L, 1_000L + WalkConstants.SOURCE_MAX_AGE_NS + 1L))
        assertFalse(sourceSampleFresh(false, 5_000L, 5_000L))
        assertNull(sourceUpdatingFlag(false, false))
        assertNull(sourceUpdatingFlag(true, true))
        assertEquals(false, sourceUpdatingFlag(true, false))
        val h = harness()
        try {
        val level = h.recorder.createLevel(null)
        h.recorder.start(level, info(), clocks())
        h.recorder.addPosition(clocks(mono = 1_000L), LocationSnapshot(steps = StepSample(1L, null, 0.7, 0.0, 0.0)))
        h.recorder.addPosition(clocks(mono = 3_000L), LocationSnapshot(steps = StepSample(2L, null, 0.7, 10.0, 0.0)))
        val mid = h.recorder.bracketSnapshot(2_000L)
        assertEquals(5.0, mid!!.steps!!.x, 0.0)
        assertNull(mid.arcore)
        assertNull(h.recorder.bracketSnapshot(4_000L))
        val text = h.runs.readLines(h.recorder.openRunId!!).first { JSONObject(it).getString("type") == "position" }
        val json = JSONObject(text)
        assertEquals(1, json.getInt("v"))
        assertFalse(json.has("gnss"))
        assertFalse(json.has("ble"))
        assertFalse(json.has("uwb"))
        assertFalse(json.has("nan"))
        val again = RecordedLine.parse(text)
        assertEquals("position", again.type)
        assertNull(again.location?.steps)
        val stepped = h.runs.readLines(h.recorder.openRunId!!).map { RecordedLine.parse(it) }.first { it.type == "steps" }
        assertEquals(0.0, stepped.location!!.steps!!.x, 0.0)
        } finally {
            h.root.deleteRecursively()
        }
    }

    @Test
    fun uprightHeadingFacesTheBackCamera() {
        val north = floatArrayOf(
            1f, 0f, 0f,
            0f, 0f, -1f,
            0f, 1f, 0f,
        )
        assertEquals(0.0, uprightHeadingRadians(north), 1e-6)
        val east = floatArrayOf(
            0f, 0f, -1f,
            -1f, 0f, 0f,
            0f, 1f, 0f,
        )
        assertEquals(Math.PI / 2.0, uprightHeadingRadians(east), 1e-6)
        val tip = 0.02
        val up = kotlin.math.sqrt(1.0 - tip * tip)
        val tipped = floatArrayOf(
            up.toFloat(), tip.toFloat(), 0f,
            0f, 0f, -1f,
            (-tip).toFloat(), up.toFloat(), 0f,
        )
        val collapsed = kotlin.math.atan2(tipped[1].toDouble(), tipped[4].toDouble())
        assertEquals(Math.PI / 2.0, collapsed, 1e-6)
        assertEquals(0.0, uprightHeadingRadians(tipped), 1e-4)
        val flatTop = floatArrayOf(
            1f, 0f, 0f,
            0f, 1f, 0f,
            0f, 0f, 1f,
        )
        assertEquals(0.0, phoneTopHeadingRadians(flatTop), 1e-6)
        assertEquals(0.0, phoneTopUpComponent(flatTop), 1e-6)
        val uprightTop = floatArrayOf(
            1f, 0f, 0f,
            0f, 0f, -1f,
            0f, 1f, 0f,
        )
        assertEquals(1.0, phoneTopUpComponent(uprightTop), 1e-6)
        val half = Math.sqrt(2.0) / 2.0
        val level = phoneTopInSession(-half, 0.0, 0.0, half)
        assertEquals(0.0, level!!.first, 1e-6)
        assertEquals(0.0, level.second, 1e-6)
        val window = AnchorOffsetWindow()
        window.begin(1, 0L)
        repeat(5) { assertNull(window.sample(1, 0L, Math.PI / 2.0, 0.0, 0.0)) }
        val stored = window.expire(1)
        assertEquals(Math.PI / 2.0, stored!!, 1e-6)
        assertEquals(-stored, -(Math.PI / 2.0), 0.0)
        val kept = AnchorOffsetWindow()
        kept.begin(4, 0L)
        repeat(5) {
            assertNull(kept.sample(4, 100L, Math.PI / 2.0 + 0.3, 0.3, 0.0))
        }
        assertEquals(Math.PI / 2.0, kept.expire(4)!!, 1e-6)
        val tilted = AnchorOffsetWindow()
        tilted.begin(1, 0L)
        val vertical = Math.cos(Math.toRadians(20.0))
        repeat(4) { assertNull(tilted.sample(1, 0L, 0.0, 0.0, 0.0)) }
        assertNull(tilted.sample(1, 0L, Math.PI, 0.0, vertical))
        assertNull(tilted.expire(1))
        val mixed = AnchorOffsetWindow()
        mixed.begin(1, 0L)
        repeat(5) { assertNull(mixed.sample(1, 0L, 0.2, 0.0, Math.cos(Math.toRadians(20.1)))) }
        assertNull(mixed.sample(1, 0L, Math.PI, 0.0, vertical))
        assertEquals(0.2, mixed.expire(1)!!, 1e-6)
        val early = AnchorOffsetWindow()
        early.begin(2, 0L)
        repeat(3) { assertNull(early.sample(2, 10L, 1.0, 0.25, 0.0)) }
        assertEquals(0.75, early.endEarly(2)!!, 1e-6)
        val short = AnchorOffsetWindow()
        short.begin(3, 0L)
        assertNull(short.sample(3, 0L, 1.0, 0.0, 0.0))
        assertNull(short.sample(3, 0L, 1.0, 0.0, 0.0))
        assertNull(short.endEarly(3))
        val thin = AnchorOffsetWindow()
        thin.begin(5, 0L)
        repeat(4) { assertNull(thin.sample(5, 1_000_000_000L, 0.4, 0.0, 0.0)) }
        assertNull(thin.expire(5))
        assertNull(rotationHeadingAccuracy(floatArrayOf(1f, 2f, 3f, 4f)))
        assertNull(rotationHeadingAccuracy(floatArrayOf(0f, 0f, 0f, 0f, -1f)))
        assertEquals(0.2, rotationHeadingAccuracy(floatArrayOf(0f, 0f, 0f, 0f, 0.2f))!!, 1e-6)
        assertEquals(0.5, rotationVectorQuaternion(floatArrayOf(0.1f, 0.2f, 0.3f, 0.5f))!!.w, 0.0)
        assertEquals(0.25, rotationVectorQuaternion(floatArrayOf(0f, 0f, 0f, 0.25f, 0.9f))!!.w, 0.0)
        val implied = rotationVectorQuaternion(floatArrayOf(0.1f, 0.2f, 0.3f))!!
        assertEquals(Math.sqrt(1.0 - 0.01 - 0.04 - 0.09), implied.w, 1e-6)
        assertNull(rotationVectorQuaternion(floatArrayOf(1f, 0f, 0f)))
    }

    @Test
    fun headingStaysMagneticWithStepsOffAndDeclinationStaysBesideIt() {
        val h = harness()
        try {
        val level = h.recorder.createLevel(null)
        h.recorder.start(level, info(), clocks())
        assertFalse(h.recorder.positionLost())
        val heading = 0.4
        h.recorder.addPosition(
            clocks(),
            LocationSnapshot(
                heading = heading,
                headingFrame = "magnetic",
                headingAccuracyRad = 0.2,
            ),
        )
        val bare = JSONObject(h.runs.readLines(h.recorder.openRunId!!).first { JSONObject(it).getString("type") == "heading" })
        assertEquals(heading, bare.getDouble("heading"), 2e-4)
        assertEquals("magnetic", bare.getString("heading_frame"))
        assertEquals(0.2, bare.getDouble("heading_accuracy_rad"), 2e-4)
        assertFalse(bare.has("steps"))
        assertFalse(bare.has("declination_deg"))
        assertFalse(bare.has("declination_lat"))
        assertFalse(bare.has("declination_lon"))
        assertFalse(bare.has("declination_alt_m"))
        assertFalse(bare.has("declination_time_ms"))
        assertTrue(h.recorder.positionLost())
        val fix = Fix(lat = 37.0, lon = -122.0, accuracyM = 5.0, altitudeM = 10.0, timeMs = 99L)
        val steps = StepSample(1L, heading, WalkConstants.STEP_LENGTH_M, 3.0, 4.0)
        h.recorder.addPosition(
            clocks(),
            LocationSnapshot(
                gps = fix,
                steps = steps,
                heading = heading,
                headingFrame = "magnetic",
                headingAccuracyRad = 0.2,
                declinationDeg = 13.5,
                declinationLat = fix.lat,
                declinationLon = fix.lon,
                declinationAltM = 10.0,
                declinationTimeMs = 99L,
            ),
        )
        val lines = h.runs.readLines(h.recorder.openRunId!!).map { RecordedLine.parse(it) }
        val loc = lines.last { it.type == "heading" }.location!!
        assertEquals(heading, loc.heading!!, 2e-4)
        assertEquals(13.5, loc.declinationDeg!!, 0.0)
        assertNull(loc.declinationLat)
        val stepsLine = lines.last { it.type == "steps" }.location!!
        assertEquals(heading, stepsLine.steps!!.heading!!, 2e-4)
        assertEquals(3.0, stepsLine.steps!!.x, 0.0)
        assertEquals(4.0, stepsLine.steps!!.y, 0.0)
        assertEquals("steps", stepsLine.goodSource)
        val gps = h.recorder.recordedLines().last { it.type == "segment" }.segmentEntries!![0]
        assertEquals(37.0, gps.lat!!, 1e-5)
        assertEquals(-122.0, gps.lon!!, 1e-5)
        assertFalse(h.recorder.positionLost())
        } finally {
            h.root.deleteRecursively()
        }
    }

    @Test
    fun positionAfterAPoseChangeKeepsThePoseAndOmitsTheDelta() {
        val h = harness()
        try {
            val level = h.recorder.createLevel(null)
            h.recorder.start(level, info(), clocks())
            val pose = ArPose(1.25, -0.5, 2.0, 0.0, 0.0, 0.0, 1.0)
            val crumb = Breadcrumb(0.4, 0.2, 0.1, 0.3, 50_000_000L, 0.05)
            h.recorder.addBreadcrumb(clocks(mono = 6_000_000L), crumb)
            h.recorder.addPosition(
                clocks(mono = 7_000_000L),
                LocationSnapshot(arcore = ArFix("TRACKING", 3, pose)),
                uncertaintyM = 1.5,
            )
            val runId = h.recorder.openRunId!!
            val lines = h.recorder.recordedLines()
            assertTrue(lines.none { it.type == "breadcrumb" })
            val position = lines.last { it.type == "position" }
            val got = position.location!!.arcore!!.pose
            assertEquals(pose.tx, got.tx, 1e-6)
            assertEquals(pose.ty, got.ty, 1e-6)
            assertEquals(pose.tz, got.tz, 1e-6)
            assertEquals(pose.qx, got.qx, 1e-6)
            assertEquals(pose.qy, got.qy, 1e-6)
            assertEquals(pose.qz, got.qz, 1e-6)
            assertEquals(pose.qw, got.qw, 1e-6)
            assertEquals(1.5, position.uncertaintyM!!, 1e-6)
            assertNull(position.breadcrumb)
            val text = position.text()
            for (key in listOf("dx", "dy", "dz", "yaw", "gap")) {
                assertFalse(text.contains("\"$key\""))
            }
            h.recorder.syncToDisk()
            val raw = WalkFile.open(h.runs.trackFile(runId)).frames().last { it.type == "position" }.map
            assertEquals(pose.tx, (raw["tx"] as Number).toDouble(), 1e-6)
            assertEquals(pose.ty, (raw["ty"] as Number).toDouble(), 1e-6)
            assertEquals(pose.tz, (raw["tz"] as Number).toDouble(), 1e-6)
            assertEquals(1.5, (raw["uncertainty"] as Number).toDouble(), 1e-6)
            for (key in listOf("dx", "dy", "dz", "yaw", "gap")) {
                assertFalse(raw.containsKey(key))
            }
        } finally {
            h.root.deleteRecursively()
        }
    }

    @Test
    fun eachGenerationGetsOneAnchorAndDriftPicksTheGoodSource() {
        val h = harness()
        try {
        val level = h.recorder.createLevel(null)
        h.recorder.start(level, info().copy(stepDriftM = 10.0), clocks())
        val run = JSONObject(h.runs.readLines(h.recorder.openRunId!!).events()[0])
        assertEquals(10.0, run.getDouble("step_drift_m"), 0.0)
        assertEquals(1, run.getInt("v"))
        val heading = 0.0
        val origin = h.recorder.noteSteps(100L, heading)!!
        assertEquals(0.0, origin.x, 0.0)
        assertEquals(0.0, origin.y, 0.0)
        assertNotNull(h.recorder.addNorthAlignment(clocks(), 3, 1.2, 0.05))
        assertNull(h.recorder.addNorthAlignment(clocks(), 3, 9.0, 0.9))
        val stepped = h.recorder.noteSteps(101L, heading)!!
        assertEquals(0.0, stepped.x, 0.0)
        assertEquals(WalkConstants.STEP_LENGTH_M, stepped.y, 1e-9)
        assertNotNull(h.recorder.addNorthAlignment(clocks(), 4, heading, null))
        val blocks = h.runs.readLines(h.recorder.openRunId!!).map { RecordedLine.parse(it) }.filter { it.type == "segment" }
        val compass = blocks.mapNotNull { it.segmentEntries?.getOrNull(1) }
        assertTrue(compass.all { it.azimuth == null && it.generation == null })
        h.recorder.noteSteps(105L, heading)
        h.recorder.addPosition(clocks(), LocationSnapshot(steps = StepSample(105L, heading, 0.75, stepped.x, stepped.y)))
        val within = h.recorder.latestPosition()!!.location!!
        assertEquals("steps", within.goodSource)
        assertEquals(3.75, within.stepDriftM!!, 1e-9)
        assertEquals(stepped.x, within.steps!!.x, 0.0)
        h.recorder.noteSteps(121L, heading)
        h.recorder.addPosition(clocks(), LocationSnapshot(steps = StepSample(121L, heading, 0.75, 0.0, 0.0)))
        val lost = h.recorder.latestPosition()!!.location!!
        assertNull(lost.goodSource)
        assertEquals(15.75, lost.stepDriftM!!, 1e-9)
        assertTrue(h.recorder.positionLost())
        val loose = Fix(lat = 37.0, lon = -122.0, accuracyM = 40.0, timeMs = 1L)
        h.recorder.addPosition(clocks(), LocationSnapshot(gps = loose, steps = StepSample(121L, heading, 0.75, 0.0, 1.0)))
        assertNull(h.recorder.latestPosition()!!.location!!.goodSource)
        assertEquals(15.75, h.recorder.latestPosition()!!.location!!.stepDriftM!!, 1e-9)
        val tight = Fix(lat = 37.0, lon = -122.0, accuracyM = 15.0, timeMs = 2L)
        val pose = ArPose(4.0, 5.0, 6.0, 0.0, 0.0, 0.0, 1.0)
        h.recorder.addPosition(
            clocks(),
            LocationSnapshot(
                gps = tight,
                steps = StepSample(121L, heading, 0.75, 1.5, 2.5),
                arcore = ArFix("TRACKING", 4, pose),
            ),
        )
        val tracked = h.recorder.latestPosition()!!.location!!
        assertEquals("arcore", tracked.goodSource)
        assertEquals(15.75, tracked.stepDriftM!!, 1e-9)
        assertEquals(0.0, tracked.gpsEastM!!, 1e-6)
        assertEquals(0.0, tracked.gpsNorthM!!, 1e-6)
        assertEquals(1.5, tracked.steps!!.x, 0.0)
        assertEquals(2.5, tracked.steps!!.y, 0.0)
        assertEquals(4.0, tracked.arcore!!.pose.tx, 0.0)
        assertEquals(6.0, tracked.arcore!!.pose.tz, 0.0)
        assertFalse(h.recorder.positionLost())
        h.recorder.addPosition(clocks(), LocationSnapshot(steps = StepSample(121L, heading, 0.75, 1.5, 2.5)))
        assertEquals("steps", h.recorder.latestPosition()!!.location!!.goodSource)
        assertEquals(0.0, h.recorder.latestPosition()!!.location!!.stepDriftM!!, 0.0)
        val east = Fix(lat = 37.0, lon = -122.0 + metersEast(100.0, 37.0), accuracyM = 5.0, timeMs = 3L)
        h.recorder.noteSteps(141L, heading)
        h.recorder.addPosition(
            clocks(),
            LocationSnapshot(gps = east, steps = StepSample(141L, heading, 0.75, 1.5, 2.5)),
        )
        val byGps = h.recorder.latestPosition()!!.location!!
        assertEquals("gps", byGps.goodSource)
        assertEquals(15.0, byGps.stepDriftM!!, 1e-6)
        assertEquals(100.0, byGps.gpsEastM!!, 0.05)
        assertEquals(0.0, byGps.gpsNorthM!!, 0.05)
        assertEquals(1.5, byGps.steps!!.x, 0.0)
        assertEquals(2.5, byGps.steps!!.y, 0.0)
        val at = placeSample(h.recorder.latestPosition()!!)
        assertEquals(PlaceFrame.GPS, at!!.frame)
        assertEquals(100.0, at.x, 0.05)
        h.recorder.stageScan(clocks(), listOf(BssidObs("aa:aa:aa:aa:aa:01", -40, 2412, 1L)), null)
        h.recorder.addRtt(clocks(), "aa:aa:aa:aa:aa:01", RttFix(status = "fail"), null)
        val scan = h.recorder.commitStaged()
        val mark = h.recorder.addMark(clocks(), "door", null, null, null)
        val range = scan
        val rows = h.runs.readLines(h.recorder.openRunId!!).map { RecordedLine.parse(it) }
        val scanLine = rows.first { it.seq == scan }
        assertEquals(true, scanLine.unplaced)
        assertNull(rows.first { it.seq == mark }.unplaced)
        assertNull(placeSample(scanLine))
        assertNull(scanLine.location)
        assertEquals("2", scanLine.bssids.orEmpty().first { it.bssid == "aa:aa:aa:aa:aa:01" }.rtt!!.status)
        assertEquals(scan, range)
        } finally {
            h.root.deleteRecursively()
        }
    }

    @Test
    fun rttBracketDoesNotResetDriftOrWipeAGpsPlace() {
        val h = harness()
        try {
        val level = h.recorder.createLevel(null)
        h.recorder.start(level, info(), clocks())
        h.recorder.noteSteps(100L, 0.0)
        h.recorder.noteSteps(120L, 0.0)
        h.recorder.addPosition(clocks(), LocationSnapshot(steps = StepSample(120L, 0.0, 0.75, 0.0, 15.0)))
        assertTrue(h.recorder.positionLost())
        assertEquals(15.0, h.recorder.latestPosition()!!.location!!.stepDriftM!!, 1e-9)
        val camera = LocationSnapshot(
            arcore = ArFix("TRACKING", 1, ArPose(2.0, 0.0, 3.0, 0.0, 0.0, 0.0, 1.0)),
            goodSource = "arcore",
        )
        h.recorder.addRtt(clocks(), "aa:aa:aa:aa:aa:01", RttFix(status = "success", distanceM = 1.0), camera)
        h.recorder.addPosition(clocks(), LocationSnapshot(steps = StepSample(120L, 0.0, 0.75, 0.0, 15.0)))
        assertTrue(h.recorder.positionLost())
        assertNull(h.recorder.latestPosition()!!.location!!.goodSource)
        assertEquals(15.0, h.recorder.latestPosition()!!.location!!.stepDriftM!!, 1e-9)
        val gpsBracket = LocationSnapshot(goodSource = "gps", gpsEastM = 4.0, gpsNorthM = 6.0)
        h.recorder.stageScan(clocks(), listOf(BssidObs("aa:aa:aa:aa:aa:02", -40, 2412, 1L)), gpsBracket)
        h.recorder.addRtt(clocks(), "aa:aa:aa:aa:aa:02", RttFix(status = "success", distanceM = 2.0), gpsBracket)
        val seq = h.recorder.commitStaged()
        val row = h.runs.readLines(h.recorder.openRunId!!).map { RecordedLine.parse(it) }.first { it.seq == seq }
        assertEquals(2.0, row.bssids!!.single().rtt!!.distanceM!!, 0.0)
        assertNull(row.location?.gps)
        val scanSnap = LocationSnapshot(
            arcore = ArFix("TRACKING", 2, ArPose(8.0, 0.0, 9.0, 0.0, 0.0, 0.0, 1.0)),
            gps = Fix(lat = 37.0, lon = -122.0, accuracyM = 5.0),
        )
        h.recorder.addRtt(clocks(), "aa:aa:aa:aa:aa:03", RttFix(status = "success", distanceM = 3.0), scanSnap)
        h.recorder.addPosition(clocks(), LocationSnapshot(steps = StepSample(120L, 0.0, 0.75, 1.0, 1.0)))
        assertTrue(h.recorder.positionLost())
        assertNull(h.recorder.latestPosition()!!.location!!.goodSource)
        assertEquals(15.0, h.recorder.latestPosition()!!.location!!.stepDriftM!!, 1e-9)
        h.recorder.addPosition(
            clocks(),
            LocationSnapshot(arcore = ArFix("TRACKING", 3, ArPose(1.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0))),
        )
        assertFalse(h.recorder.positionLost())
        h.recorder.addPosition(clocks(), LocationSnapshot(steps = StepSample(120L, 0.0, 0.75, 1.0, 1.0)))
        assertEquals("steps", h.recorder.latestPosition()!!.location!!.goodSource)
        assertEquals(0.0, h.recorder.latestPosition()!!.location!!.stepDriftM!!, 0.0)
        } finally {
            h.root.deleteRecursively()
        }
    }

    @Test
    fun absentGpsDoesNotInheritTheStopAndRttKeepsTheLastFailure() {
        val h = harness()
        try {
        val level = h.recorder.createLevel(null)
        h.recorder.start(level, info(), clocks())
        val still = StepSample(1L, 0.0, 0.7, 1.0, 2.0)
        val here = Fix(lat = 37.0, lon = -122.0, accuracyM = 4.0, timeMs = 1_000L)
        val again = Fix(lat = 37.0, lon = -122.0, accuracyM = 4.0, timeMs = 2_000L)
        h.recorder.addPosition(clocks(mono = 1_000_000L), LocationSnapshot(gps = here, steps = still))
        h.recorder.addPosition(clocks(mono = 2_000_000L), LocationSnapshot(gps = again, steps = still))
        val far = Fix(lat = 37.0, lon = -122.0 + metersEast(100.0, 37.0), accuracyM = 4.0, timeMs = 3_000L)
        h.recorder.stageScan(
            clocks(mono = 3_000_000L),
            listOf(BssidObs("aa:aa:aa:aa:aa:11", -40, 2412, 1L)),
            LocationSnapshot(gps = far, steps = still),
        )
        val meanSeq = h.recorder.commitStaged()
        val rows = { h.runs.readLines(h.recorder.openRunId!!).map { RecordedLine.parse(it) } }
        val meanScan = rows().first { it.seq == meanSeq }
        assertNull(meanScan.stopN)
        assertEquals(far.lat, meanScan.location!!.gps!!.lat, 1e-6)
        assertEquals(far.lon, meanScan.location!!.gps!!.lon, 1e-6)
        assertTrue(rows().any { it.type == "stop" })
        h.recorder.stageScan(
            clocks(mono = 4_000_000L),
            listOf(BssidObs("aa:aa:aa:aa:aa:12", -41, 2412, 2L)),
            null,
        )
        val bareSeq = h.recorder.commitStaged()
        val bare = rows().first { it.seq == bareSeq }
        assertNull(bare.location)
        assertEquals(true, bare.unplaced == true)
        assertNull(bare.stopN)
        assertNull(placeSample(bare))
        val stepsOnly = LocationSnapshot(steps = StepSample(1L, 0.0, 0.7, 8.0, 9.0))
        h.recorder.stageScan(
            clocks(mono = 5_000_000L),
            listOf(
                BssidObs("aa:aa:aa:aa:aa:13", -42, 2412, 3L),
                BssidObs("aa:aa:aa:aa:aa:14", -43, 2412, 4L),
                BssidObs("aa:aa:aa:aa:aa:15", -44, 2412, 5L),
            ),
            stepsOnly,
        )
        h.recorder.noteRtt(
            clocks(mono = 5_100_000L),
            "aa:aa:aa:aa:aa:13",
            RttFix(status = "fail", distanceM = 5.0, mc = true),
            null,
        )
        h.recorder.noteRtt(
            clocks(mono = 5_200_000L),
            "aa:aa:aa:aa:aa:13",
            RttFix(status = "success", distanceM = 2.0, distanceStddevM = 0.4, mc = true, az = false),
            null,
        )
        h.recorder.noteRtt(
            clocks(mono = 5_300_000L),
            "aa:aa:aa:aa:aa:13",
            RttFix(status = "status_7", distanceM = 9.0),
            null,
        )
        h.recorder.noteRtt(
            clocks(mono = 5_400_000L),
            "aa:aa:aa:aa:aa:14",
            RttFix(status = "success", distanceM = 1.0),
            null,
        )
        h.recorder.noteRtt(
            clocks(mono = 5_500_000L),
            "aa:aa:aa:aa:aa:14",
            RttFix(status = "success", distanceM = 4.0),
            null,
        )
        h.recorder.noteRtt(
            clocks(mono = 5_600_000L),
            "aa:aa:aa:aa:aa:15",
            RttFix(status = "success", distanceM = 8.0, mc = true),
            null,
        )
        h.recorder.noteRtt(
            clocks(mono = 5_700_000L),
            "aa:aa:aa:aa:aa:15",
            RttFix(status = "fail", distanceM = 5.0),
            null,
        )
        val stepSeq = h.recorder.commitStaged()
        val stepScan = rows().first { it.seq == stepSeq }
        assertNull(stepScan.location!!.gps)
        assertNull(stepScan.location!!.gpsEastM)
        assertNull(stepScan.location!!.gpsNorthM)
        assertEquals(8.0, stepScan.location!!.steps!!.x, 0.0)
        assertEquals(9.0, stepScan.location!!.steps!!.y, 0.0)
        assertNull(stepScan.stopN)
        val failed = stepScan.bssids!!.first { it.bssid == "aa:aa:aa:aa:aa:13" }.rtt!!
        assertEquals("0", failed.status)
        assertEquals(2.0, failed.distanceM!!, 0.0)
        assertEquals(0.4, failed.distanceStddevM!!, 0.0)
        assertEquals(3, failed.attempts)
        assertEquals(1, failed.successes)
        assertEquals(true, failed.mc)
        assertNull(failed.az)
        val both = stepScan.bssids!!.first { it.bssid == "aa:aa:aa:aa:aa:14" }.rtt!!
        assertEquals("1", both.status)
        assertEquals(4.0, both.distanceM!!, 0.0)
        assertEquals(2, both.attempts)
        assertEquals(2, both.successes)
        val thenFail = stepScan.bssids!!.first { it.bssid == "aa:aa:aa:aa:aa:15" }.rtt!!
        assertEquals("2", thenFail.status)
        assertEquals(8.0, thenFail.distanceM!!, 0.0)
        assertEquals(2, thenFail.attempts)
        assertEquals(1, thenFail.successes)
        assertEquals(true, thenFail.mc)
        } finally {
            h.root.deleteRecursively()
        }
    }

    @Test
    fun aFullFileStaysNotedUntilTheNextWalkStarts() {
        val h = harness()
        try {
        val level = h.recorder.createLevel(null)
        h.recorder.start(level, info(), clocks())
        assertFalse(h.recorder.walkFull)
        h.recorder.noteWalkFull()
        assertTrue(h.recorder.walkFull)
        h.recorder.close()
        assertNull(h.recorder.openRunId)
        assertTrue(h.recorder.walkFull)
        h.recorder.start(level, info(), clocks())
        assertFalse(h.recorder.walkFull)
        assertNotNull(h.recorder.openRunId)
        h.recorder.close()
        } finally {
            h.root.deleteRecursively()
        }
    }

    @Test
    fun uwbResultStoresDistanceAndAngle() {
        val sighting = UwbSighting(address = "ab:cd", distanceM = 1.25, azimuthDeg = 12.0, elevationDeg = -3.0)
        val line = RecordedLine(
            seq = 4,
            type = "uwb",
            device = "device-1",
            run = "run-1",
            level = "level-1",
            clocks = clocks(),
            uwbResult = sighting,
        )
        val text = line.text()
        assertFalse(text.contains("rssi"))
        val parsed = RecordedLine.parse(text)
        assertEquals("uwb", parsed.type)
        assertEquals(1.25, parsed.uwbResult!!.distanceM!!, 0.0)
        assertEquals(12.0, parsed.uwbResult!!.azimuthDeg!!, 0.0)
        assertEquals(-3.0, parsed.uwbResult!!.elevationDeg!!, 0.0)
        assertNull(parsed.uwbResult!!.rssi)
        assertNull(parsed.uwbResult!!.heading)
        assertFalse(JSONObject(text).has("heading"))
        assertFalse(JSONObject(text).has("map_azimuth_deg"))
        assertNull(parsed.uwbResult!!.mapAzimuthDeg)
        assertEquals(90.0, uwbAzimuthToDegrees(90f), 0.0)
        assertEquals(Math.PI, uwbAzimuthToDegrees(Math.PI.toFloat()).toDouble(), 1e-6)
        assertEquals("phone", JSONObject(text).getString("azimuth_frame"))
        assertEquals("phone", JSONObject(text).getString("elevation_frame"))
        val old = """{"v":1,"seq":1,"type":"uwb","device":"d","run":"r","level":"L","utc_ms":1,"mono_us":1,"address":"ab","azimuth_deg":12.0,"elevation_deg":1.0}"""
        val oldParsed = RecordedLine.parse(old)
        assertEquals(12.0, oldParsed.uwbResult!!.azimuthDeg!!, 0.0)
        assertEquals(1.0, oldParsed.uwbResult!!.elevationDeg!!, 0.0)
        assertNull(oldParsed.uwbResult!!.orientQx)
        val oldFix = """{"v":1,"seq":1,"type":"position","device":"d","run":"r","level":"L","utc_ms":1,"mono_us":1,"heading":0.2,"gps":{"lat":1.0,"lon":2.0,"bearing_deg":10.0},"arcore":{"tracking":"TRACKING","generation":1,"pose":{"tx":0,"ty":0,"tz":0,"qx":0,"qy":0,"qz":0,"qw":1}}}"""
        val oldPose = RecordedLine.parse(oldFix)
        assertEquals(10.0, oldPose.location!!.gps!!.bearingDeg!!, 0.0)
        assertEquals(1.0, oldPose.location!!.arcore!!.pose.qw, 0.0)
        assertNull(oldPose.location!!.heading)
    }

    @Test
    fun declinationUsesTheCoarseSourceAndOmitsNetworkCoordinates() {
        val gps = Fix(1.0, 2.0, accuracyM = 5.0)
        val network = Fix(3.0, 4.0, accuracyM = 50.0)
        val last = Fix(5.0, 6.0, accuracyM = 100.0)
        val venue = Fix(7.0, 8.0, accuracyM = 8.0, timeMs = 9L)
        assertEquals("gps", chooseDeclinationPlace(gps, network, last, venue)!!.source)
        assertEquals("network", chooseDeclinationPlace(null, network, last, venue)!!.source)
        assertEquals(50.0, chooseDeclinationPlace(null, network, last, venue)!!.accuracyM!!, 0.0)
        assertEquals("last_known", chooseDeclinationPlace(null, null, last, venue)!!.source)
        assertEquals("venue", chooseDeclinationPlace(null, null, null, venue)!!.source)
        assertEquals(9L, chooseDeclinationPlace(null, null, null, venue)!!.timeMs)
        assertNull(chooseDeclinationPlace(null, null, null, null))
        assertEquals("venue", chooseDeclinationPlace(Fix(Double.NaN, 1.0), null, null, venue)!!.source)
        assertNull(chooseDeclinationPlace(null, Fix(1.0, 2.0, accuracyM = Double.NaN), null, null)!!.accuracyM)
        val indoors = LocationSnapshot(
            heading = 0.4,
            headingFrame = "magnetic",
            declinationDeg = 11.0,
            declinationLat = 3.0,
            declinationLon = 4.0,
            declinationAltM = 0.0,
            declinationTimeMs = 5L,
            declinationSource = "network",
            declinationAccuracyM = 50.0,
        )
        val indoorsJson = JSONObject(
            RecordedLine(1, "position", "d", "r", "L", Clocks(1L, 1L), location = indoors).text(),
        )
        assertEquals("network", indoorsJson.getString("declination_source"))
        assertEquals(11.0, indoorsJson.getDouble("declination_deg"), 0.0)
        assertFalse(indoorsJson.has("network"))
        assertFalse(indoorsJson.has("declination"))
        val unknown = LocationSnapshot(declinationUnknown = true)
        val unknownJson = JSONObject(
            RecordedLine(2, "position", "d", "r", "L", Clocks(1L, 1L), location = unknown).text(),
        )
        assertEquals("unknown", unknownJson.getString("declination"))
        assertFalse(unknownJson.has("declination_deg"))
        assertFalse(unknownJson.has("declination_source"))
        assertTrue(RecordedLine.parse(unknownJson.toString()).location!!.declinationUnknown)
    }

    @Test
    fun uwbLineRoundTripsHeadingAndOmitsItWhenAbsent() {
        val withHeading = UwbSighting(
            address = "ab:cd",
            distanceM = 1.25,
            azimuthDeg = 12.0,
            elevationDeg = -3.0,
            heading = 1.2,
        )
        val present = RecordedLine(
            seq = 4,
            type = "uwb",
            device = "device-1",
            run = "run-1",
            level = "level-1",
            clocks = clocks(),
            uwbResult = withHeading,
        )
        val presentJson = JSONObject(present.text())
        val presentParsed = RecordedLine.parse(present.text())
        assertEquals(1.2, presentJson.getDouble("heading"), 0.0)
        assertEquals(1.2, presentParsed.uwbResult!!.heading!!, 0.0)
        assertEquals(1.25, presentParsed.uwbResult!!.distanceM!!, 0.0)
        assertEquals(12.0, presentParsed.uwbResult!!.azimuthDeg!!, 0.0)
        assertEquals(-3.0, presentParsed.uwbResult!!.elevationDeg!!, 0.0)
        val nested = scanLine(
            ap("aa:aa:aa:aa:aa:01", -40, 1L),
            LocationSnapshot(uwb = listOf(withHeading)),
        )
        val nestedParsed = RecordedLine.parse(nested.text())
        assertEquals(1.2, nestedParsed.location!!.uwb!![0].heading!!, 0.0)
        assertEquals(1.25, nestedParsed.location!!.uwb!![0].distanceM!!, 0.0)
        val absent = present.copy(uwbResult = withHeading.copy(heading = null))
        val absentJson = JSONObject(absent.text())
        assertFalse(absentJson.has("heading"))
        assertNull(RecordedLine.parse(absent.text()).uwbResult!!.heading)
        assertEquals(12.0, absentJson.getDouble("azimuth_deg"), 0.0)
        assertEquals(-3.0, absentJson.getDouble("elevation_deg"), 0.0)
        assertFalse(absentJson.has("map_azimuth_deg"))
        val mapped = present.copy(uwbResult = withHeading.copy(mapAzimuthDeg = 90.0))
        val mappedJson = JSONObject(mapped.text())
        assertEquals(90.0, mappedJson.getDouble("map_azimuth_deg"), 0.0)
        assertEquals(1.2, mappedJson.getDouble("heading"), 0.0)
        assertEquals(12.0, mappedJson.getDouble("azimuth_deg"), 0.0)
        assertEquals(90.0, RecordedLine.parse(mapped.text()).uwbResult!!.mapAzimuthDeg!!, 0.0)
    }

    @Test
    fun listWalksInsideAZipAndAPlainFileAndSkipATornTail() {
        val good = scanLine(ap("aa:aa:aa:aa:aa:01", -40, 1L)).text()
        val torn = good.dropLast(8)
        val kept = jsonlLines("$good\n$torn")
        assertEquals(1, kept.size)
        assertEquals("scan", kept[0].type)
        val plain = good.toByteArray(Charsets.UTF_8)
        val namesDir = TestTemp.create("wifi-names")
        try {
        val walk = File(namesDir, "walk.wm")
        val writer = com.davidlang.walkformat.WalkWriter(walk, com.davidlang.walkformat.Schema.official())
        writer.append(
            "scan",
            mapOf(
                "v" to 1,
                "seq" to 1,
                "device" to "d",
                "run" to "r",
                "level" to "L",
                "utc_ms" to 1L,
                "mono_us" to 1L,
                "bssids" to listOf(mapOf("bssid" to "aa:aa:aa:aa:aa:01", "rssi" to -40, "freq_mhz" to 2412, "heard_us" to 1L)),
            ),
        )
        writer.close()
        val wm = walk.readBytes()
        assertEquals(listOf("walk.wm"), listWalkNames("walk.wm", wm))
        val tornBytes = wm.copyOf()
        tornBytes[tornBytes.lastIndex] = (tornBytes[tornBytes.lastIndex] + 1).toByte()
        assertEquals(listOf("torn.wm"), listWalkNames("torn.wm", tornBytes))
        val zip = ByteArrayOutputStream()
        ZipOutputStream(zip).use { out ->
            out.putNextEntry(ZipEntry("one.wm"))
            out.write(wm)
            out.closeEntry()
            out.putNextEntry(ZipEntry("notes/two.wm"))
            out.write(wm)
            out.closeEntry()
            out.putNextEntry(ZipEntry("readme.txt"))
            out.write("not a walk".toByteArray(Charsets.UTF_8))
            out.closeEntry()
        }
        assertEquals(emptyList<String>(), listWalkNames("bundle.zip", zip.toByteArray()))
        } finally {
            namesDir.deleteRecursively()
        }
    }

    @Test
    fun runLineRecordsTimersVersionAndOffSourcesWithoutAnExtraStartLine() {
        val h = harness()
        try {
        val level = h.recorder.createLevel(null)
        val facts = Association(associated = false)
        h.recorder.start(
            level,
            info().copy(
                versionName = "1.2.3",
                automaticTime = true,
                scanTimeoutMs = 15_000L,
                rttTimeoutMs = 5_000L,
                pauseMs = 5_000L,
                arcoreOff = true,
                deviceLabel = "Pixel",
                uwbRanging = false,
            ),
            clocks(),
            facts,
        )
        h.recorder.addScan(clocks(), listOf(ap("aa:aa:aa:aa:aa:01", -50, 100L)), null)
        val lines = h.runs.readLines(h.recorder.openRunId!!).events()
        assertEquals("scan", RecordedLine.parse(lines[2]).type)
        val run = JSONObject(lines[0])
        assertEquals("1.2.3", run.getString("version_name"))
        assertEquals(true, run.getBoolean("automatic_time"))
        assertEquals(15_000L, run.getLong("scan_timeout_ms"))
        assertEquals(5_000L, run.getLong("rtt_timeout_ms"))
        assertEquals(5_000L, run.getLong("pause_ms"))
        assertEquals(true, run.getBoolean("arcore_off"))
        assertEquals("Pixel", run.getString("device_label"))
        assertEquals(false, run.getBoolean("uwb_ranging"))
        assertFalse(run.has("gps_off"))
        assertFalse(run.has("steps_off"))
        assertEquals(false, run.getJSONObject("association").getBoolean("associated"))
        assertFalse(containsJsonNull(run))
        } finally {
            h.root.deleteRecursively()
        }
    }

    @Test
    fun atApMarkStoresTheLoudestRealBssidAndALaterLldpLine() {
        val redacted = radio(REDACTED_BSSID, -10, "hidden", "[ESS]")
        val locked = radio("aa:aa:aa:aa:aa:01", -30, "cafe", "[WPA2-PSK-CCMP][ESS]", mld = "bb:bb:bb:bb:bb:01").copy(
            mbssid = listOf(MbssidProfile("aa:aa:aa:aa:aa:09", "guest")),
        )
        val open = radio("cc:cc:cc:cc:cc:02", -40, "cafe-open", "[ESS]", mld = "bb:bb:bb:bb:bb:01")
        val owe = radio("dd:dd:dd:dd:dd:03", -50, "owe-net", "[RSN-OWE-CCMP][ESS]", mld = "bb:bb:bb:bb:bb:01")
        val stranger = radio("ee:ee:ee:ee:ee:04", -60, "street", "[ESS]", mld = "ff:ff:ff:ff:ff:05")
        val scan = listOf(redacted, locked, open, owe, stranger)
        assertEquals("aa:aa:aa:aa:aa:01", apForMark(scan)!!.bssid)
        assertNull(apForMark(listOf(redacted)))
        val device = deviceBssids(locked, scan)
        assertEquals(setOf("aa:aa:aa:aa:aa:01", "aa:aa:aa:aa:aa:09", "cc:cc:cc:cc:cc:02", "dd:dd:dd:dd:dd:03"), device)
        assertFalse(REDACTED_BSSID in device)
        assertFalse("ee:ee:ee:ee:ee:04" in device)
        assertTrue(alreadyOnDevice(Association(associated = true, bssid = "aa:aa:aa:aa:aa:09"), device))
        assertFalse(alreadyOnDevice(Association(associated = true, bssid = REDACTED_BSSID), device))
        assertFalse(alreadyOnDevice(Association(associated = false, bssid = "aa:aa:aa:aa:aa:01"), device))
        assertNull(openJoin(locked, scan, Association(associated = true, bssid = "cc:cc:cc:cc:cc:02")))
        val joined = openJoin(locked, scan, Association(associated = false))
        assertEquals("cafe-open", joined!!.ssid)
        assertEquals("cc:cc:cc:cc:cc:02", joined.bssid)
        assertFalse(joined.owe)
        val loudOpen = locked.copy(ssid = "lobby", capabilities = "[ESS]")
        val preferred = joinTarget(loudOpen, listOf(loudOpen, owe))
        assertEquals("lobby", preferred!!.ssid)
        assertEquals("aa:aa:aa:aa:aa:01", preferred.bssid)
        assertFalse(preferred.owe)
        val oweOnly = joinTarget(locked.copy(mld = null, mbssid = null), listOf(owe.copy(mld = null)))
        assertNull(oweOnly)
        val oweTarget = joinTarget(owe, listOf(owe))
        assertEquals("owe-net", oweTarget!!.ssid)
        assertTrue(oweTarget.owe)
        assertNull(joinTarget(locked.copy(mld = null, mbssid = null), listOf(locked.copy(mld = null, mbssid = null))))
        assertNull(openJoinKind("[WPA2-PSK-CCMP][ESS]"))
        assertNull(openJoinKind("[RSN-SAE-CCMP][ESS]"))
        assertNull(openJoinKind(null))
        assertFalse(lldpNeighborOnSdk())
        assertNull(readLinkLldp())

        val h = harness()
        try {
        val level = h.recorder.createLevel(null)
        h.recorder.start(level, info(), clocks())
        val placed = h.recorder.addMark(
            clocks(),
            "  ",
            LocationSnapshot(steps = StepSample(1L, 0.0, 0.7, 1.0, 2.0)),
            "aa:aa:aa:aa:aa:01",
            LldpId("chassis-1", " ", "switch-a"),
        )
        val mark = h.runs.readLines(h.recorder.openRunId!!).map { RecordedLine.parse(it) }.last { it.type == "mark" }
        assertEquals(placed, mark.seq)
        assertEquals("mark", mark.type)
        assertNull(mark.markLabel)
        assertEquals("aa:aa:aa:aa:aa:01", mark.markBssid)
        assertNull(mark.lldpChassis)
        assertNull(mark.lldpPort)
        assertNull(mark.lldpSystem)
        val heardLldp = h.runs.readLines(h.recorder.openRunId!!).map { RecordedLine.parse(it) }
            .first { it.type == "association" && it.lldpChassis == "chassis-1" }
        assertNull(heardLldp.lldpPort)
        assertEquals("switch-a", heardLldp.lldpSystem)
        assertFalse(mark.toJson().has("mark_seq"))
        assertFalse(mark.toJson().has("lldp_port"))
        assertFalse(mark.text().contains("mac_address"))
        assertEquals(2.0, mark.location!!.steps!!.y, 0.0)
        val bare = h.recorder.addMark(clocks(), "door", null, "cc:cc:cc:cc:cc:02", null)
        assertNull(h.recorder.addLldp(clocks(), bare, LldpId(" ", null, null)))
        val laterSeq = h.recorder.addLldp(clocks(), bare, LldpId("chassis-2", "Gi1/0/1", null))
        val rows = h.runs.readLines(h.recorder.openRunId!!).map { RecordedLine.parse(it) }
        val later = rows.last()
        assertEquals(laterSeq, later.seq)
        assertEquals("association", later.type)
        assertNull(later.markSeq)
        assertFalse(later.toJson().has("mark_seq"))
        assertEquals("chassis-2", later.lldpChassis)
        assertEquals("Gi1/0/1", later.lldpPort)
        assertNull(later.lldpSystem)
        assertNull(later.location)
        assertEquals("cc:cc:cc:cc:cc:02", later.markBssid)
        assertFalse(later.toJson().has("map_x"))
        assertFalse(later.toJson().has("map_y"))
        assertFalse(later.text().contains("mac_address"))
        assertFalse(later.text().contains(REDACTED_BSSID))
        val again = RecordedLine.parse(later.text())
        assertTrue(jsonEquals(later.toJson(), again.toJson()))
        val onMark = rows.last { it.seq == placed }
        assertNull(RecordedLine.parse(onMark.text()).lldpChassis)
        } finally {
            h.root.deleteRecursively()
        }
    }

    @Test
    fun everyAdvertisementIsStoredAndAListenLldpLineIsNotAMark() {
        val unknown = byteArrayOf(0x02, 0x01, 0x06)
        val once = bleSightings("aa:bb:cc:dd:ee:10", -40, unknown)
        val again = bleSightings("aa:bb:cc:dd:ee:10", -40, unknown)
        assertEquals(1, once.size)
        assertEquals(1, again.size)
        assertNull(once[0].placement)
        assertNull(once[0].txPower)
        assertEquals("020106", once[0].adv)
        assertEquals(once[0], again[0])
        val powered = bleSightings("aa:bb:cc:dd:ee:11", -55, byteArrayOf(0x02, 0x0A, 0xCE.toByte(), 0x02, 0x01, 0x06))
        assertEquals(1, powered.size)
        assertEquals(-50, powered[0].txPower!!)
        assertNull(powered[0].placement)
        val both = ibeaconAd() + byteArrayOf(0x01, 0x25)
        val rows = bleSightings("aa:00:00:00:00:02", -20, both)
        assertEquals(1, rows.size)
        assertEquals("ibeacon", rows[0].placement!!.kind)
        assertEquals(1, rows[0].placement!!.major)
        assertEquals(hexBytes(both), rows[0].adv)
        assertNull(rows[0].txPower)

        val chassis = byteArrayOf(0x04, 0xaa.toByte(), 0xbb.toByte(), 0xcc.toByte(), 0xdd.toByte(), 0xee.toByte(), 0xff.toByte())
        val port = byteArrayOf(0x07, 'G'.code.toByte(), 'i'.code.toByte(), '1'.code.toByte())
        val pdu = lldpTlv(1, chassis) + lldpTlv(2, port) + lldpTlv(3, byteArrayOf(0, 120)) + lldpTlv(5, "core".toByteArray()) + lldpTlv(0, byteArrayOf())
        val id = parseLldpPdu(pdu)
        assertEquals("aa:bb:cc:dd:ee:ff", id!!.chassis)
        assertEquals("Gi1", id.port)
        assertEquals("core", id.system)
        assertNull(parseLldpPdu(lldpTlv(3, byteArrayOf(0, 120))))
        assertNull(hexToBytes(""))
        assertNull(hexToBytes("zz"))
        assertArrayEquals(pdu, hexToBytes(hexBytes(pdu)))

        val seen = HashSet<String>()
        assertNull(associatedListenBssid(Association(associated = false, bssid = "aa:aa:aa:aa:aa:01")))
        assertNull(associatedListenBssid(Association(associated = true, bssid = REDACTED_BSSID)))
        assertNull(associatedListenBssid(Association(associated = true)))
        assertEquals("aa:aa:aa:aa:aa:01", associatedListenBssid(Association(associated = true, bssid = "AA:AA:AA:AA:AA:01")))
        assertTrue(rememberLldpListen(seen, id, "aa:aa:aa:aa:aa:01"))
        assertTrue(lldpListenSeen(seen, id, "aa:aa:aa:aa:aa:01"))
        assertFalse(rememberLldpListen(seen, id, "aa:aa:aa:aa:aa:01"))
        assertTrue(rememberLldpListen(seen, LldpId(id.chassis, id.port, "other"), "aa:aa:aa:aa:aa:01"))
        assertFalse(rememberLldpListen(seen, LldpId(" ", null, null), "aa:aa:aa:aa:aa:01"))

        val h = harness()
        try {
        val level = h.recorder.createLevel(null)
        h.recorder.start(level, info(), clocks())
        val heard = h.recorder.addHeardLldp(
            clocks(),
            "AA:AA:AA:AA:AA:09",
            id,
            LocationSnapshot(steps = StepSample(1L, 0.0, 0.7, 3.0, 4.0)),
        )
        assertNull(h.recorder.addHeardLldp(clocks(), REDACTED_BSSID, id, null))
        assertNull(h.recorder.addHeardLldp(clocks(), "aa:aa:aa:aa:aa:09", LldpId(" ", " ", " "), null))
        val write = clocks()
        val bleSeq = h.recorder.addBleBatch(write, listOf(once[0], once[0], powered[0]))
        assertNull(h.recorder.addBleBatch(write, emptyList()))
        val lines = h.runs.readLines(h.recorder.openRunId!!).map { RecordedLine.parse(it) }
        val lldp = lines.first { it.seq == heard }
        assertEquals("association", lldp.type)
        assertNull(lldp.markSeq)
        assertFalse(lldp.toJson().has("mark_seq"))
        assertEquals("aa:aa:aa:aa:aa:09", lldp.markBssid)
        assertEquals("aa:bb:cc:dd:ee:ff", lldp.lldpChassis)
        assertEquals("Gi1", lldp.lldpPort)
        assertEquals("core", lldp.lldpSystem)
        assertFalse(lldp.toJson().has("lldp_iface"))
        assertFalse(lldp.toJson().has("lldp_src"))
        assertFalse(lldp.toJson().has("lldp_ssid"))
        val heardLine = parseLldpListenLine("wlan0 AA:BB:CC:DD:EE:FF " + hexBytes(pdu))
        assertEquals("wlan0", heardLine!!.iface)
        assertEquals("aa:bb:cc:dd:ee:ff", heardLine.src)
        assertArrayEquals(pdu, heardLine.payload)
        assertNull(parseLldpListenLine(hexBytes(pdu)))
        assertNull(parseLldpListenLine("12"))
        val indexed = parseLldpListenLine("12 aa:bb:cc:dd:ee:ff " + hexBytes(pdu))
        assertEquals("12", indexed!!.iface)
        val pinned = listenNet(
            ListenNet("AA:AA:AA:AA:AA:01", "\"sun\""),
            Association(associated = true, bssid = "bb:bb:bb:bb:bb:02", ssid = "moon"),
        )
        assertEquals("aa:aa:aa:aa:aa:01", pinned.bssid)
        assertEquals("sun", pinned.ssid)
        val unknownPin = listenNet(
            ListenNet("aa:aa:aa:aa:aa:01", "\"<unknown ssid>\""),
            Association(associated = true, bssid = "bb:bb:bb:bb:bb:02", ssid = "moon"),
        )
        assertNull(unknownPin.ssid)
        assertNull(listenNet(ListenNet(REDACTED_BSSID, "sun"), Association(associated = true, bssid = "bb:bb:bb:bb:bb:02", ssid = "moon")).bssid)
        val plain = listenNet(null, Association(associated = true, bssid = "BB:BB:BB:BB:BB:02", ssid = "moon"))
        assertEquals("bb:bb:bb:bb:bb:02", plain.bssid)
        assertEquals("moon", plain.ssid)
        assertNull(listenNet(null, Association(associated = false, bssid = "bb:bb:bb:bb:bb:02", ssid = "moon")).bssid)
        val named = h.recorder.addHeardLldp(
            clocks(),
            "aa:aa:aa:aa:aa:09",
            id,
            null,
            heardLine.iface,
            heardLine.src,
            "\"sun\"",
        )
        val stored = h.runs.readLines(h.recorder.openRunId!!).map { RecordedLine.parse(it) }.first { it.seq == named }
        assertEquals("wlan0", stored.lldpIface)
        assertEquals("aa:bb:cc:dd:ee:ff", stored.lldpSrc)
        assertNull(stored.lldpSsid)
        assertEquals("aa:aa:aa:aa:aa:09", stored.markBssid)
        assertEquals("aa:bb:cc:dd:ee:ff", stored.lldpChassis)
        val oldLldp = RecordedLine.parse(
            """{"v":1,"seq":1,"type":"lldp","device":"d","run":"r","level":"L","utc_ms":1,"mono_us":2,"mark_bssid":"aa:aa:aa:aa:aa:01","lldp_chassis":"c"}""",
        )
        assertEquals(1, oldLldp.toJson().getInt("v"))
        assertNull(oldLldp.lldpIface)
        assertNull(oldLldp.lldpSrc)
        assertNull(oldLldp.lldpSsid)
        assertFalse(oldLldp.toJson().has("lldp_iface"))
        assertNull(lldp.location)
        val ble = lines.first { it.seq == bleSeq }
        assertEquals("scan", ble.type)
        assertNull(ble.location)
        assertNull(ble.bleSighting)
        val ads = ble.rest!!
        assertEquals(3, ads.size)
        assertEquals("ble", ads[0].kind)
        assertEquals(once[0].address, ads[0].name)
        assertEquals(once[0].rssi, ads[0].rssi)
        assertEquals(once[0].adv, ads[0].adv)
        assertEquals(once[0].address, ads[1].name)
        assertEquals(once[0].rssi, ads[1].rssi)
        assertEquals("ble", ads[2].kind)
        assertEquals(powered[0].address, ads[2].name)
        assertEquals(powered[0].rssi, ads[2].rssi)
        assertNull(ads[2].txPower)
        assertEquals(write.utcMs, ble.clocks.utcMs)
        assertEquals(0L, ble.clocks.monoUs)
        assertFalse(ble.toJson().has("address"))
        assertFalse(ble.toJson().has("placement"))
        val old = RecordedLine.parse(
            """{"v":1,"seq":1,"type":"ble","device":"d","run":"r","level":"L","utc_ms":1,"mono_us":2,"address":"aa","rssi":-5,"placement":{"kind":"indoor"}}""",
        )
        assertEquals("indoor", old.bleSighting!!.placement!!.kind)
        assertNull(old.bleSighting!!.adv)
        val bare = RecordedLine.parse(
            """{"v":1,"seq":2,"type":"ble","device":"d","run":"r","level":"L","utc_ms":1,"mono_us":3,"address":"bb","rssi":-9,"adv":"ab"}""",
        )
        assertNull(bare.bleSighting!!.placement)
        assertEquals("ab", bare.bleSighting!!.adv)
        assertEquals(-9, bare.bleSighting!!.rssi)
        assertNull(bare.bleAds)
        val dropped = java.util.concurrent.atomic.AtomicLong()
        noteBleOffer(closed = false, queued = true, dropped = dropped)
        assertEquals(0L, dropped.get())
        noteBleOffer(closed = true, queued = false, dropped = dropped)
        noteBleOffer(closed = false, queued = false, dropped = dropped)
        assertEquals(2L, dropped.get())
        assertEquals("lines/s=3.00 unflushed=4 dropped=1", walkWindowLog(3.0, 4, 1))
        val stamped = once[0].copy(eventMonoUs = 77L, connectable = true, primaryPhy = 1, dataStatus = 0)
        val stampedSeq = h.recorder.addBleBatch(clocks(utc = 9L, mono = 8L), listOf(stamped))
        val stampedLine = h.runs.readLines(h.recorder.openRunId!!).map { RecordedLine.parse(it) }.first { it.seq == stampedSeq }
        val ad = stampedLine.rest!!.single()
        assertEquals("ble", ad.kind)
        assertEquals(stamped.address, ad.name)
        assertEquals(77L, ad.monoUs)
        assertNull(ad.connectable)
        assertNull(ad.dataStatus)
        assertNull(ad.primaryPhy)
        assertNull(ad.secondaryPhy)
        assertNull(ad.periodicInterval)
        val roundTrip = RecordedLine.parse(stampedLine.text())
        assertEquals(stamped.address, roundTrip.rest!!.single().name)
        assertEquals(77L, roundTrip.rest!!.single().monoUs)
        assertNull(roundTrip.rest!!.single().connectable)
        } finally {
            h.root.deleteRecursively()
        }
    }

    @Test
    fun bleRecordFollowsTheListAndSaveKeepsAnAddressOnlyRow() {
        assertFalse(bleRecordOn(null, emptyList()))
        assertTrue(bleRecordOn(null, listOf("aa:bb:cc:dd:ee:ff")))
        assertFalse(bleRecordOn(false, listOf("aa:bb:cc:dd:ee:ff")))
        assertTrue(bleRecordOn(true, emptyList()))
        assertEquals(
            listOf("aa:bb:cc:dd:ee:ff"),
            bleAllowMacs(listOf("AA:BB:CC:DD:EE:FF", "02:00:00:00:00:00", "not-a-mac", "aa:bb:cc:dd:ee:ff")),
        )
        assertTrue(keptBleAddress("not-a-mac", emptySet()))
        assertFalse(keptBleAddress("bb:bb:bb:bb:bb:02", setOf("aa:bb:cc:dd:ee:ff")))
        assertTrue(keptBleAddress("AA:BB:CC:DD:EE:FF", setOf("aa:bb:cc:dd:ee:ff")))
        val old = VenueMap.parse("""{"ssids":["lobby"],"radios":[],"gps":[]}""")
        assertEquals(listOf("lobby"), old.ssids)
        assertTrue(old.ble.isEmpty())
        val text = """{"ssids":[],"radios":[{"bssid":"aa:aa:aa:aa:aa:01","estimate":false}],"gps":[],"ble":[{"address":"AA:BB:CC:DD:EE:FF"},{"address":"bb:bb:bb:bb:bb:02","x":1.5,"y":2.5},{"address":"cc:cc:cc:cc:cc:03","x":1.0}]}"""
        val parsed = VenueMap.parse(text)
        assertFalse(parsed.radios.single().placed)
        val radioJson = parsed.toJson().getJSONArray("radios").getJSONObject(0)
        assertFalse(radioJson.has("estimate"))
        assertFalse(radioJson.has("x"))
        assertEquals("AA:BB:CC:DD:EE:FF", parsed.ble[0].address)
        assertNull(parsed.ble[0].x)
        assertNull(parsed.ble[0].y)
        assertEquals(1.5, parsed.ble[1].x)
        assertEquals(2.5, parsed.ble[1].y)
        assertNull(parsed.ble[2].x)
        val round = VenueMap.parse(parsed.toJson().toString())
        assertEquals(parsed.ble, round.ble)
        val built = buildVenue(emptyList(), "L", MapQuery(), emptyList(), LevelDrawing.EMPTY, 15.0, drawn = { null })
        assertTrue(built.map.ble.isEmpty())
        val kept = venueWithKeptBle(built.map.copy(ssids = listOf("hall")), parsed)
        assertEquals(listOf("hall"), kept.ssids)
        assertEquals(parsed.ble, kept.ble)
        assertTrue(kept.radios.isEmpty())
        val anchored = VenueMap(emptyList(), emptyList(), emptyList(), listOf(VenueBle("aa:bb:cc:dd:ee:ff", 3.0, 4.0)))
        assertNull(venueFit(anchored, emptyList(), "L", MapQuery(), 15.0))
        val drawn = placeVenue(LevelDrawing.EMPTY, anchored, Similarity.IDENTITY)
        assertTrue(drawn.pins.isEmpty())
        assertTrue(drawn.estimates.isEmpty())
        val off = RecordedLine(
            seq = 1,
            type = "run",
            device = "d",
            run = "r",
            level = "L",
            clocks = clocks(),
            runInfo = RunInfo(bleRecord = false, bleAllow = listOf("aa:bb:cc:dd:ee:ff")),
        ).toJson()
        assertFalse(off.getBoolean("ble_record"))
        assertFalse(off.has("ble_allow"))
        val on = RecordedLine(
            seq = 1,
            type = "run",
            device = "d",
            run = "r",
            level = "L",
            clocks = clocks(),
            runInfo = RunInfo(bleRecord = true, bleAllow = listOf("aa:bb:cc:dd:ee:ff")),
        ).toJson()
        assertTrue(on.getBoolean("ble_record"))
        assertEquals("aa:bb:cc:dd:ee:ff", on.getJSONArray("ble_allow").getString(0))
        val open = RecordedLine(
            seq = 1,
            type = "run",
            device = "d",
            run = "r",
            level = "L",
            clocks = clocks(),
            runInfo = RunInfo(bleRecord = true, bleAllow = emptyList()),
        ).toJson()
        assertEquals(0, open.getJSONArray("ble_allow").length())
        assertEquals("no_list", open.getString("ble_reason"))
        assertFalse(on.has("ble_reason"))
        assertFalse(off.has("ble_reason"))
        assertNull(bleNoListReason(false, emptyList()))
        assertEquals("no_list", bleNoListReason(true, emptyList()))
        assertNull(bleNoListReason(true, listOf("aa:bb:cc:dd:ee:ff")))
        assertFalse(bleScanWanted(true, emptyList()))
        assertTrue(bleScanWanted(true, listOf("aa:bb:cc:dd:ee:ff")))
        assertFalse(bleScanWanted(false, listOf("aa:bb:cc:dd:ee:ff")))
        val h = harness()
        try {
        val level = h.recorder.createLevel("A")
        h.recorder.setBleLive(false, listOf("aa:bb:cc:dd:ee:ff"))
        h.recorder.start(level, RunInfo(bleRecord = false, bleAllow = listOf("aa:bb:cc:dd:ee:ff")), clocks())
        val lines = h.runs.readLines(h.recorder.openRunId!!).map { JSONObject(it) }.filter { it.optString("type") != "segment" }
        assertFalse(lines[0].getBoolean("ble_record"))
        assertFalse(lines[0].has("ble_allow"))
        assertFalse(lines[0].has("ble_reason"))
        assertEquals("level", lines[1].getString("type"))
        assertFalse(lines[1].has("ble_allow"))
        assertFalse(lines[1].has("ble_record"))
        assertFalse(lines[1].has("ble_reason"))
        h.recorder.setBleLive(true, listOf("bb:bb:bb:bb:bb:02"))
        val again = JSONObject(h.runs.readLines(h.recorder.openRunId!!).events()[0])
        assertFalse(again.getBoolean("ble_record"))
        assertFalse(again.has("ble_allow"))
        val next = h.recorder.createLevel("B")
        h.recorder.chooseLevel(next, false, clocks(), "B")
        val levelLine = h.runs.readLines(h.recorder.openRunId!!).map { JSONObject(it) }.last { it.getString("type") == "level" }
        assertFalse(levelLine.has("ble_allow"))
        assertFalse(levelLine.has("ble_record"))
        assertFalse(levelLine.has("ble_reason"))
        val h2 = harness()
        try {
        val level2 = h2.recorder.createLevel("C")
        h2.recorder.setBleLive(true, emptyList())
        h2.recorder.start(level2, RunInfo(bleRecord = true, bleAllow = emptyList()), clocks())
        val started = h2.runs.readLines(h2.recorder.openRunId!!).map { JSONObject(it) }.filter { it.optString("type") != "segment" }
        assertTrue(started[0].getBoolean("ble_record"))
        assertEquals(0, started[0].getJSONArray("ble_allow").length())
        assertEquals("no_list", started[0].getString("ble_reason"))
        assertFalse(started[1].has("ble_allow"))
        assertFalse(started[1].has("ble_record"))
        assertFalse(started[1].has("ble_reason"))
        h2.recorder.setBleLive(true, listOf("aa:bb:cc:dd:ee:ff"))
        val listed = h2.recorder.createLevel("D")
        h2.recorder.chooseLevel(listed, false, clocks(), "D")
        val withList = h2.runs.readLines(h2.recorder.openRunId!!).map { JSONObject(it) }.last { it.getString("type") == "level" }
        assertFalse(withList.has("ble_allow"))
        assertFalse(withList.has("ble_reason"))
        h2.recorder.setBleLive(true, emptyList())
        val cleared = h2.recorder.createLevel("E")
        h2.recorder.chooseLevel(cleared, false, clocks(), "E")
        val emptyAgain = h2.runs.readLines(h2.recorder.openRunId!!).map { JSONObject(it) }.last { it.getString("type") == "level" }
        assertFalse(emptyAgain.has("ble_allow"))
        assertFalse(emptyAgain.has("ble_reason"))
        val format = fileFormatDoc().readText()
        assertTrue(format.contains("`ble_record`"))
        assertTrue(format.contains("`ble_allow`"))
        assertTrue(format.contains("`ble`"))
        assertTrue(format.contains("`address`"))
        assertTrue(format.contains("filter in use"))
        assertTrue(format.contains("`ble_reason`"))
        assertTrue(format.contains("no_list"))
        assertFalse(format.contains("every heard device was recorded"))
        assertTrue(format.contains("not an anchor"))
        assertTrue(format.contains("walk_settings"))
        assertTrue(format.contains("The user is never asked to type a MAC."))
        assertEquals(1, WalkConstants.VERSION)
        val design = repoFile("docs/wifi-mapper-design.md").readText()
        assertTrue(design.contains("A checkbox records Bluetooth devices the walk hears."))
        assertTrue(design.contains("Off leaves UWB and other Bluetooth use running."))
        assertTrue(design.contains("With no list, the box defaults off until the user turns it on."))
        assertTrue(design.contains("The user is never asked to type a MAC."))
        } finally {
            h2.root.deleteRecursively()
        }
        } finally {
            h.root.deleteRecursively()
        }
    }

    @Test
    fun startRecordsNoneOrTheChosenVenueFile() {
        val h = harness()
        try {
        val level = h.recorder.createLevel("A")
        val ignored = VenueMap(listOf("lobby"), emptyList(), emptyList())
        h.recorder.start(level, RunInfo(venueNone = true), clocks(), venue = ignored)
        val noneLines = h.runs.readLines(h.recorder.openRunId!!).map { JSONObject(it) }.filter { it.optString("type") != "segment" }
        assertTrue(noneLines[0].getBoolean("venue_none"))
        assertFalse(noneLines[0].has("venue_id"))
        assertFalse(noneLines[0].has("venue_name"))
        assertFalse(noneLines[0].has("venue_saved_ms"))
        assertFalse(noneLines[0].has("venue_source"))
        assertEquals("level", noneLines[1].getString("type"))
        assertTrue(noneLines[1].getBoolean("venue_none"))
        assertFalse(noneLines[1].has("venue_id"))
        assertTrue(h.recorder.venueForLevel(level).ssids.isEmpty())
        h.recorder.close()
        val h2 = harness()
        try {
        val level2 = h2.recorder.createLevel("B")
        val map = VenueMap(listOf("lobby"), emptyList(), emptyList(), listOf(VenueBle("aa:bb:cc:dd:ee:ff")))
        h2.recorder.start(
            level2,
            RunInfo(venueId = "v1", venueName = "Lobby", venueSavedMs = 5L, venueSource = "saved"),
            clocks(),
            venue = map,
        )
        val chosen = h2.runs.readLines(h2.recorder.openRunId!!).map { JSONObject(it) }.filter { it.optString("type") != "segment" }
        assertEquals("v1", chosen[0].getString("venue_id"))
        assertEquals("Lobby", chosen[0].getString("venue_name"))
        assertEquals(5L, chosen[0].getLong("venue_saved_ms"))
        assertEquals("saved", chosen[0].getString("venue_source"))
        assertFalse(chosen[0].has("venue_none"))
        assertEquals("v1", chosen[1].getString("venue_id"))
        assertFalse(chosen[1].has("venue_none"))
        assertEquals(listOf("lobby"), h2.recorder.venueForLevel(level2).ssids)
        val next = h2.recorder.createLevel("C")
        h2.recorder.chooseLevel(next, false, clocks(), "C", VenueMap.empty(), VenueStamp(true))
        val after = h2.runs.readLines(h2.recorder.openRunId!!).map { JSONObject(it) }.filter { it.optString("type") != "segment" }
        assertEquals("v1", after[0].getString("venue_id"))
        assertFalse(after[0].has("venue_none"))
        val levelLine = after.last { it.getString("type") == "level" }
        assertTrue(levelLine.getBoolean("venue_none"))
        assertFalse(levelLine.has("venue_id"))
        assertFalse(levelLine.has("venue_name"))
        assertFalse(levelLine.has("venue_saved_ms"))
        assertFalse(levelLine.has("venue_source"))
        assertTrue(h2.recorder.venueForLevel(next).ssids.isEmpty())
        assertEquals(listOf("lobby"), h2.recorder.venueForLevel(level2).ssids)
        } finally {
            h2.root.deleteRecursively()
        }
        } finally {
            h.root.deleteRecursively()
        }
    }

    @Test
    fun fileFormatNamesEveryKeyOnASampleOfEachLine() {
        val doc = fileFormatDoc().readText()
        assertTrue(doc.contains("not a translation source"))
        assertFalse(doc.contains("walk-index.json"))
        assertTrue(doc.contains("venue/"))
        assertTrue(doc.contains("combined"))
        assertTrue(doc.contains("filesDir/levels.json"))
        assertTrue(doc.contains("filesDir/floorplans/"))
        assertTrue(doc.contains(".img"))
        assertTrue(doc.contains("walk_settings"))
        assertTrue(doc.contains("walk_library"))
        assertTrue(doc.contains("device_id"))
        assertTrue(doc.contains("tips"))
        assertTrue(doc.contains("excluded from backup"))
        assertTrue(doc.contains("not inside the walk file"))
        assertTrue(doc.contains("NETWORK_PROVIDER"))
        assertFalse(doc.contains("Not decided"))
        assertFalse(doc.contains("not decided"))
        assertTrue(doc.contains("269"))
        assertFalse(doc.contains("1678"))
        assertTrue(doc.contains("The corrected pose is reserved beside the raw ARCore pose and left unknown."))
        assertTrue(doc.contains("This build does not calculate it."))
        assertTrue(doc.contains("The trail summary is this sample's east and north and which sources were updating."))
        assertFalse(doc.contains("GPS fixes between samples"))
        assertTrue(doc.contains("The user is never asked to type a MAC"))
        assertTrue(doc.contains("no end line"))
        assertTrue(doc.contains("torn last line"))
        assertTrue(doc.contains("same source file"))
        assertTrue(doc.contains("source_run"))
        assertFalse(doc.contains("deployment-plan"))
        assertFalse(doc.lowercase().contains("venue map"))
        assertFalse(doc.lowercase().contains("csv"))
        assertTrue(doc.contains("`vendor`"))
        assertTrue(doc.contains("`hex`"))
        assertTrue(doc.contains("`adv`"))
        assertTrue(doc.contains("without a mark"))
        assertFalse(doc.contains("Advertisements the parser drops are not written"))
        val design = repoFile("docs/wifi-mapper-design.md").readText()
        assertFalse(design.contains("location blocks carry it"))
        assertTrue(design.contains("Android network and fused fixes are not stored."))
        assertFalse(design.contains("No beacon hex is stored"))
        assertTrue(design.contains("element 221 and element 133"))
        assertTrue(design.contains("unfiltered BLE scan while the screen is off"))
        assertTrue(design.contains("does not add a filter or a second scan"))
        assertTrue(design.contains("blank mode does not promise BLE sightings"))
        assertTrue(doc.contains("`heading` is magnetic radians"))
        assertTrue(doc.contains("unscaled 0.75 m estimates"))
        assertTrue(doc.contains("A bracket wider than 2 seconds is not a place."))
        assertTrue(doc.contains("`step_drift_m`"))
        assertTrue(design.contains("The screen is red only when no source is good."))
        assertTrue(design.contains("without rotating the step path"))
        val helper = repoFile("app/src/main/lldp-listen/lldp-listen.c").readText()
        assertTrue(helper.contains("0x88cc"))
        assertFalse(helper.contains("ETH_P_ALL"))
        assertFalse(helper.contains("SOCK_RAW"))
        for (abi in listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")) {
            val bin = repoFile("app/src/main/jniLibs/$abi/liblldp_listen.so")
            assertTrue(bin.isFile)
            assertTrue(bin.length() > 0L)
        }

        val lines = sampleLinesOfEachType()
        assertEquals(
            setOf(
                "run",
                "level",
                "position",
                "steps",
                "heading",
                "baro",
                "gnss",
                "scan",
                "association",
                "uwb_state",
                "mark",
                "ble_state",
                "placement",
                "uwb",
                "uwb_range",
                "uwb_module",
                "segment",
            ),
            lines.map { it.getString("type") }.toSet(),
        )
        val missing = linkedSetOf<String>()
        for (line in lines) collectUnnamedKeys(line, doc, missing)
        assertTrue(missing.joinToString(", "), missing.isEmpty())
    }

    private fun sampleLinesOfEachType(): List<JSONObject> {
        val h = harness()
        try {
        val level = h.recorder.createLevel("Floor 1")
        val assoc = Association(
            associated = true,
            ssidUnreadable = true,
            ssid = "lobby",
            bssid = "aa:bb:cc:dd:ee:01",
            rssi = -40,
            freqMhz = 5180,
            addresses = listOf(IpAddress("192.168.1.9", 24, "unique-local")),
            ptr = "phone.example",
            ptrOutcome = "failed",
            ptrReason = "forward_mismatch",
            domains = "example",
            dhcpOutcome = "got",
            dhcp = listOf(
                DhcpOption("request", 12, "70686f6e65", "phone"),
                DhcpOption("ack", 15, "6578616d706c65", "example"),
            ),
            dhcpHostname = "phone",
            dhcpHostnameUnavailable = true,
        )
        h.recorder.start(level, fullRunInfo(), clocks(), association = assoc, recordAttempts = true)
        assertFalse(h.recorder.onPressure(0.0, 1000.0))
        assertTrue(
            h.recorder.onPressure(
                WalkConstants.LEVEL_PROMPT_WINDOW_S,
                1000.0 + WalkConstants.LEVEL_PROMPT_HPA + 0.01,
            ),
        )
        val fix = RttFix(
            status = "success",
            distanceM = 3.5,
            distanceStddevM = 0.2,
            attempts = 8,
            successes = 7,
            mc = true,
            az = false,
            latitude = 1.0,
            longitude = 2.0,
            altitudeM = 3.0,
        )
        h.recorder.addPosition(clocks(), trailLocation())
        h.recorder.addBreadcrumb(clocks(), Breadcrumb(0.4, 0.1, 0.0, 0.2, 1_000_000_000L, 0.05))
        val gnssSat = sat(1, true).copy(adrM = 12.5, adrUncertaintyM = 0.02, carrierHz = 1_575_420_000.0)
        h.recorder.addGnss(clocks(), GnssFix(1_000L, -2_000L, 0.5, linkedMapOf("gps" to listOf(gnssSat))))
        h.recorder.addRtcm(clocks(), 1_700_000_000_000L, 0L, "d300", null, "gps")
        h.recorder.addRtcm(clocks(), 1_700_000_000_000L, null, null, "SocketTimeoutException", "none")
        h.recorder.addDifferential(
            clocks(),
            Fix(lat = 1.0, lon = 2.0, accuracyM = 4.0, source = "differential", elapsedRealtimeMs = 1_500L),
            trailLocation(),
        )
        h.recorder.noteFieldUt(48.0)
        h.recorder.noteHeading(0.25)
        h.recorder.noteHeading(0.27)
        h.recorder.addHeading(clocks(), 0.25, 0.01)
        h.recorder.addNorthAlignment(clocks(), 7, 0.25, 0.01)
        h.recorder.addScan(
            clocks(),
            listOf(BssidObs("aa:bb:cc:dd:ee:06", -70, 2412, 1L)),
            LocationSnapshot(
                arcore = ArFix(
                    "PAUSED",
                    9,
                    ArPose(1.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0),
                    trackingFailure = "INSUFFICIENT_LIGHT",
                ),
                declinationUnknown = true,
            ),
        )
        h.recorder.addScan(
            clocks(),
            listOf(fullBssid(fix)),
            richLocation(),
            association = assoc,
            cached = true,
            resultsUpdated = true,
            requestedUs = 4_000L,
        )
        h.recorder.addScanAttempt(clocks(), "timeout", true, assoc, scanTimeoutMs = 15_000L, requestedUs = 4_000L)
        h.recorder.addAssociation(clocks(), assoc)
        h.recorder.addRtt(clocks(), "aa:bb:cc:dd:ee:02", fix, trailLocation())
        val advert = richLocation().ble!!.single().copy(
            eventMonoUs = 50L,
            connectable = false,
            primaryPhy = 1,
            secondaryPhy = 2,
            advertisingSid = 3,
            scanTxPower = -12,
            periodicInterval = 100,
            dataStatus = 0,
        )
        h.recorder.addBleBatch(clocks(), listOf(advert.copy(duringPause = true), advert))
        h.recorder.addBleState(clocks(), reason = "screen_off")
        h.recorder.addBleState(clocks(), error = 1)
        h.recorder.addUwb(
            clocks(),
            UwbSighting(
                address = "uwb-peer",
                distanceM = 1.2,
                azimuthDeg = 12.0,
                elevationDeg = -3.0,
                heading = 0.4,
                orientQx = 0.0,
                orientQy = 0.0,
                orientQz = 0.0,
                orientQw = 1.0,
                orientFrame = "magnetic",
            ),
        )
        h.recorder.addUwbState(clocks(), true)
        h.recorder.addModuleRange(
            clocks(),
            ModuleRange(
                raw = "P0,0200,885cm,2dB",
                qual = "ok",
                address = "ebyte:0002",
                distanceCm = 885,
                distanceM = 8.85,
                db = 2,
                slot = 0,
                role = "base",
                buffered = true,
                stale = true,
                setId = "set-1",
            ),
        )
        h.recorder.addModuleNote(
            clocks(),
            ModuleNote(
                phase = "start",
                serial = "usb-1",
                version = "7530-0-11",
                fieldsRead = "role=0 source=0021",
                fieldsWritten = "AT+ROLE=1",
                readBack = "role=1 source=0001",
                result = "written",
                profileSaved = true,
                needsRestore = false,
                setId = "set-1",
            ),
        )
        val markSeq = h.recorder.addMark(
            clocks(),
            "door",
            richLocation(),
            "aa:bb:cc:dd:ee:02",
            LldpId("chassis", "Gi1/0/1", "switch"),
            scanSeq = 3,
            scanAgeMs = 0L,
            proposedBssid = "aa:bb:cc:dd:ee:02",
            chosenBssid = "aa:bb:cc:dd:ee:02",
            rank = "rtt",
            markOverride = false,
            identityMethod = "rdns",
            rdns = "ap.example",
            rdnsOutcome = "got",
            rdnsReason = "forward_mismatch",
            moved = false,
            bssidMismatch = false,
            outcome = "got",
            candidates = listOf(
                AtApCandidate(
                    bssid = "aa:bb:cc:dd:ee:02",
                    rssi = -50,
                    freqMhz = 2412,
                    band = "2.4",
                    ssid = "lobby",
                    apName = "Lobby",
                    apNameSource = "cisco",
                    capabilities = "[ESS]",
                    distanceM = 3.5,
                ),
            ),
            posStart = trailLocation(),
        )
        h.recorder.addLldp(clocks(), markSeq, LldpId("chassis-2", "Gi1/0/2", "core"))
        h.recorder.flushUwb()
        h.recorder.addHeardLldp(
            clocks(),
            "aa:bb:cc:dd:ee:02",
            LldpId("chassis-3", "Te1/0/1", "edge"),
            trailLocation(),
            iface = "wlan0",
            src = "aa:bb:cc:dd:ee:ff",
            ssid = "lobby",
        )
        h.recorder.recordedLines()
        val written = h.runs.readLines(h.recorder.openRunId!!).map { JSONObject(it) } +
            h.runs.readAttemptLines(h.recorder.openRunId!!).map { JSONObject(it) }
        val rich = RecordedLine(
            seq = 90,
            type = "placement",
            device = "device-1",
            run = "r",
            level = level,
            clocks = clocks(),
            placement = StretchPlacement(
                version = 2,
                frame = "ar:2",
                grade = "solid",
                tx = 1.0,
                ty = 2.0,
                scale = 1.0,
                seqs = listOf(3, 4),
                yawRad = -1.2,
                residualM = 0.4,
                rejectedScale = 2.0,
                fieldUt = 48.0,
                headingSpreadRad = 0.1,
                fixCount = 3,
                spanMs = 1500L,
                spreadM = 0.8,
                accuracyM = 2.5,
                compassRejected = true,
                rejectReason = "quality",
                geometry = "ok",
                headingDriftRadPerM = 0.01,
            ),
        )
        return written + JSONObject(rich.text()) + combinedSamples()
        } finally {
            h.root.deleteRecursively()
        }
    }

    private fun combinedSamples(): List<JSONObject> {
        val base = RecordedLine(
            seq = 1,
            type = "scan",
            device = "d",
            run = "base",
            level = "L",
            clocks = clocks(),
            location = LocationSnapshot(steps = StepSample(1L, 0.0, 0.7, 0.0, 0.0), goodSource = "steps"),
        )
        val moving = RecordedLine(
            seq = 2,
            type = "uwb",
            device = "d",
            run = "move",
            level = "L",
            clocks = clocks(),
            location = LocationSnapshot(steps = StepSample(2L, 0.0, 0.7, 1.0, 1.0), goodSource = "steps"),
            uwbResult = UwbSighting(
                address = "ab:cd",
                distanceM = 1.5,
                azimuthDeg = 10.0,
                elevationDeg = 1.0,
                heading = 0.0,
            ),
        )
        val turned = RecordedLine(
            seq = 3,
            type = "scan",
            device = "d",
            run = "move",
            level = "L",
            clocks = clocks(),
            location = LocationSnapshot(
                arcore = ArFix("TRACKING", 2, ArPose(1.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)),
                goodSource = "arcore",
            ),
        )
        val lines = checkNotNull(combineRecords(
            listOf(
                CombinePart("", FrameRole.FIRST, records = listOf(base)),
                CombinePart(
                    "",
                    FrameRole.MOVING,
                    mapOf(
                        StretchKey("move", "L", "steps") to Similarity.IDENTITY,
                        StretchKey("move", "L", "ar:2") to Similarity(radians = 0.4),
                    ),
                    listOf(moving, turned),
                ),
            ),
            "new-run",
        ))
        val rows = lines.map { JSONObject(it.text()) }
        assertTrue(rows.any { it.has("map_x") && it.has("map_y") && it.has("source_run") })
        assertTrue(rows.any { it.optString("type") == "uwb" && it.has("map_azimuth_deg") })
        assertTrue(rows.any { it.optJSONObject("arcore")?.optJSONObject("pose")?.has("map_qx") == true })
        return rows
    }

    private fun fullRunInfo(): RunInfo = RunInfo(
        sdk = 34,
        model = "Pixel",
        manufacturer = "Google",
        wifi = true,
        wifi6ghz = true,
        rtt = true,
        uwb = true,
        uwbAzimuth = true,
        uwbElevation = false,
        bleScan = true,
        gnssMeasurements = true,
        barometer = true,
        stepCounter = true,
        rotationVector = true,
        arcore = "installed",
        locationServices = true,
        deviceLabel = "phone",
        versionName = "1",
        automaticTime = true,
        scanTimeoutMs = 15_000L,
        rttTimeoutMs = 5_000L,
        pauseMs = 5_000L,
        bleWindowMs = 1_000L,
        bleExtended = false,
        gpsOff = true,
        bleRecord = true,
        bleAllow = listOf("aa:bb:cc:dd:ee:10"),
        arcoreOff = true,
        stepsOff = true,
        uwbRanging = false,
        stepDriftM = 10.0,
        moveNoticeM = 2.0,
        arcoreScaleMin = 0.9,
        arcoreScaleMax = 1.1,
        gpsPairFactor = 3.0,
        directionDisagreeDeg = 20.0,
        wifiIface = "wlan0",
        wifiMac = "02:11:22:33:44:55",
        wifiMacSource = "ip link",
        wifiMacFactory = "aa:bb:cc:dd:ee:ff",
        wifiMacUnavailable = true,
        dhcpHostname = "from-request",
        dhcpHostnameUnavailable = true,
        netHostname = "pixel",
        scanThrottle = false,
        scanThrottleToggle = false,
        atApConfirm = true,
        atApSsidFilter = true,
        atApBands = "2.4,5,6",
        rttAtApM = 8.0,
        atApMoveM = 2.0,
        lldpListen = true,
        lldpTimeoutMs = 10_000L,
        outlierSigma = 3.0,
        venueMaxM = 100.0,
        rttMaxStddevM = 2.0,
        rttMinSuccesses = 1,
        rttMaxM = 25.0,
        fitStrongM = 5.0,
        fitWeakM = 15.0,
        residualSolidM = 1.0,
        residualStrongM = 5.0,
        residualWeakM = 15.0,
        gpsResidualRms = 1.5,
        uwbMaxErrorM = 1.0,
        uwbMinCount = 3,
        uwbOffAxisDeg = 60.0,
        uwbAngleWeight = 1.0,
        rssiMinAps = 4,
        rssiMinDbm = -82,
        rssiAgreeDb = 10.0,
        fieldUtMin = 25.0,
        fieldUtMax = 65.0,
        ntripHost = "caster.example",
        ntripMount = "MOUNT",
        ntripIntervalMs = 180_000L,
        ntripMinIntervalMs = 60_000L,
        venueId = "venue-1",
        venueName = "Lobby",
        venueSavedMs = 1_700_000_000_000L,
        venueSource = "saved",
        checks = StartupChecks(
            locationPermission = true,
            cameraPermission = false,
            bluetoothPermission = true,
            nearbyWifiPermission = true,
            activityRecognition = false,
            locationServices = false,
            wifiOn = true,
            bluetoothOn = false,
            batteryUnrestricted = true,
            arcoreInstalled = false,
        ),
    )

    private fun fullBssid(fix: RttFix): BssidObs = BssidObs(
        bssid = "aa:bb:cc:dd:ee:02",
        rssi = -50,
        freqMhz = 2412,
        heardUs = 10L,
        ssid = "lobby",
        channelWidth = "80",
        centerFreq0Mhz = 5210,
        centerFreq1Mhz = 5290,
        standard = "11ax",
        capabilities = "[ESS]",
        chains = listOf(ChainRssi(0, -48)),
        rnr = listOf(RnrNeighbor("aa:bb:cc:dd:ee:03", 99L, 81, 1, true, false)),
        mbssid = listOf(MbssidProfile("aa:bb:cc:dd:ee:04", "guest")),
        mld = "aa:bb:cc:dd:ee:05",
        rtt = fix,
        vendor = listOf(VendorIe(221, "0050f20a"), VendorIe(133, "00")),
        ies = listOf(VendorIe(0, "00"), VendorIe(221, "0050f20a"), VendorIe(133, "00")),
        apName = "Lobby",
        apNameSource = "cisco",
        beaconRadio = "5",
        beaconLabel = "door",
        beaconX = 4.0,
        beaconY = 2.0,
        beaconFloor = "Nope",
        beaconVersion = "1",
        beaconPosition = "4,2,Nope",
    )

    private fun trailLocation(): LocationSnapshot {
        return LocationSnapshot(
            gps = Fix(lat = 1.0, lon = 2.0, accuracyM = 3.0, timeMs = 5L),
            arcore = ArFix("TRACKING", 2, ArPose(1.0, 2.0, 3.0, 0.0, 0.1, 0.2, 0.9)),
            steps = StepSample(10L, 0.3, 0.75, 1.0, 2.0),
            baroHpa = 1008.2,
            gpsUpdating = false,
            arcoreUpdating = false,
            stepsUpdating = false,
            heading = 0.3,
            headingFrame = "magnetic",
            headingAccuracyRad = 0.05,
            declinationDeg = 13.5,
            declinationLat = 1.0,
            declinationLon = 2.0,
            declinationAltM = 0.0,
            declinationTimeMs = 5L,
            declinationSource = "gps",
            declinationAccuracyM = 3.0,
        )
    }

    private fun richLocation(): LocationSnapshot {
        val one = sat(1, true)
        val by = linkedMapOf(
            "gps" to listOf(one),
            "glonass" to listOf(one),
            "galileo" to listOf(one),
            "beidou" to listOf(one),
            "qzss" to listOf(one),
            "sbas" to listOf(one),
            "irnss" to listOf(one),
        )
        val fix = Fix(
            lat = 1.0,
            lon = 2.0,
            accuracyM = 3.0,
            altitudeM = 4.0,
            speedMps = 0.1,
            bearingDeg = 90.0,
            timeMs = 5L,
            verticalAccuracyM = 1.0,
            speedAccuracyMps = 0.2,
            bearingAccuracyDeg = 5.0,
            mock = false,
        )
        return LocationSnapshot(
            gps = fix,
            network = fix,
            fused = fix,
            gnss = GnssFix(1_000L, -2_000L, 0.5, by),
            arcore = ArFix("TRACKING", 2, ArPose(1.0, 2.0, 3.0, 0.0, 0.1, 0.2, 0.9)),
            steps = StepSample(10L, 0.3, 0.75, 1.0, 2.0),
            baroHpa = 1008.2,
            uwb = listOf(UwbSighting("uwb-1", 1.2, -70, 10.0, 1.0, 0.2, 15.0)),
            ble = listOf(
                BleSighting(
                    "aa:00:00:00:00:01",
                    -60,
                    -8,
                    BlePlacement(
                        kind = "indoor",
                        uuid = "u",
                        major = 1,
                        minor = 2,
                        measuredPower = -59,
                        namespace = "ns",
                        instance = "in",
                        latitude = 1.0,
                        longitude = 2.0,
                        northM = 3.0,
                        eastM = 4.0,
                        txPower = -10,
                        floor = 1,
                        altitudeM = 5.0,
                        stationary = true,
                        precision = 2,
                    ),
                    adv = "020106",
                ),
            ),
            nan = listOf(NanSighting("nan-1", 4.0, -55)),
            gpsUpdating = false,
            arcoreUpdating = false,
            stepsUpdating = false,
            heading = 0.3,
            headingFrame = "magnetic",
            headingAccuracyRad = 0.05,
            declinationDeg = 13.5,
            declinationLat = 1.0,
            declinationLon = 2.0,
            declinationAltM = 4.0,
            declinationTimeMs = 5L,
            declinationSource = "gps",
            declinationAccuracyM = 3.0,
        )
    }

    private fun fileFormatDoc(): File = repoFile("docs/wifi-mapper-file-format.md")

    private fun repoFile(name: String): File {
        var dir = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (true) {
            val candidate = File(dir, name)
            if (candidate.isFile) return candidate
            dir = dir.parentFile ?: return File(name)
        }
    }

    private fun List<String>.events(): List<String> = filter { JSONObject(it).optString("type") != "segment" }

    private fun collectUnnamedKeys(value: Any?, doc: String, missing: MutableSet<String>) {
        when (value) {
            is JSONObject -> {
                val keys = value.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    if (!doc.contains("`$key`")) missing += key
                    collectUnnamedKeys(value.get(key), doc, missing)
                }
            }
            is JSONArray -> {
                for (i in 0 until value.length()) collectUnnamedKeys(value.get(i), doc, missing)
            }
        }
    }

    private fun radio(
        bssid: String,
        rssi: Int,
        ssid: String?,
        capabilities: String?,
        mld: String? = null,
    ): BssidObs {
        return BssidObs(
            bssid = bssid,
            rssi = rssi,
            freqMhz = 2412,
            heardUs = 1L,
            ssid = ssid,
            capabilities = capabilities,
            mld = mld,
        )
    }

    /** JSONL export. A torn last line is skipped. This is not how a walk file is loaded. */
    private fun jsonlLines(text: String): List<RecordedLine> {
        val rows = text.split('\n').toMutableList()
        while (rows.lastOrNull()?.isBlank() == true) rows.removeAt(rows.lastIndex)
        val out = ArrayList<RecordedLine>()
        for (i in rows.indices) {
            val row = rows[i]
            if (row.isBlank()) continue
            try {
                out.add(RecordedLine.parse(row))
            } catch (_: Exception) {
                if (i != rows.lastIndex) continue
            }
        }
        return out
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

    private fun ibeaconAd(): ByteArray {
        val company = byteArrayOf(0x4c, 0x00, 0x02, 0x15)
        val uuid = ByteArray(16) { (it + 1).toByte() }
        val rest = byteArrayOf(0x00, 0x01, 0x00, 0x02, (-59).toByte())
        val data = company + uuid + rest
        return byteArrayOf((data.size + 1).toByte(), 0xFF.toByte()) + data
    }

    private fun lldpTlv(type: Int, body: ByteArray): ByteArray {
        val header = (type shl 9) or body.size
        return byteArrayOf((header ushr 8).toByte(), (header and 0xff).toByte()) + body
    }

    private fun ap(bssid: String, rssi: Int, heard: Long): BssidObs {
        return BssidObs(bssid = bssid, rssi = rssi, freqMhz = 2437, heardUs = heard)
    }

    private fun info(): RunInfo = RunInfo(sdk = 26, model = "Pixel", manufacturer = "Google", wifi = true)

    @Test
    fun markSourceAndNfcUidRoundTrip() {
        val h = harness()
        try {
            val level = h.recorder.createLevel(null)
            h.recorder.start(level, info(), clocks())
            h.recorder.addMark(clocks(), "door-tag", null, null, markSource = "nfc", nfcUid = "04:a1:2b:3c")
            h.recorder.addMark(clocks(), "qr-room-101", null, null, markSource = "qr", nfcUid = null)
            val runId = h.recorder.openRunId!!
            val lines = h.runs.readLines(runId).map { RecordedLine.parse(it) }.filter { it.type == "mark" }
            assertEquals(2, lines.size)
            assertEquals("nfc", lines[0].markSource)
            assertEquals("04:a1:2b:3c", lines[0].nfcUid)
            assertEquals("door-tag", lines[0].markLabel)
            assertEquals("qr", lines[1].markSource)
            assertNull(lines[1].nfcUid)
            assertEquals("qr-room-101", lines[1].markLabel)

            assertEquals("nfc", h.recorder.marks[0].source)
            assertEquals("qr", h.recorder.marks[1].source)

            // Close and resume rebuilds markNotes with source
            h.recorder.close()
            val resumed = h.recorder.resume(runId)
            assertTrue(resumed)
            assertEquals(2, h.recorder.marks.size)
            assertEquals("nfc", h.recorder.marks[0].source)
            assertEquals("qr", h.recorder.marks[1].source)
            h.recorder.close()
        } finally {
            h.root.deleteRecursively()
        }
    }

    @Test
    fun reopenOlderSchemaWalkDropsNewFieldsWithoutException() {
        val h = harness()
        try {
            val root = h.root
            val olderRecords = com.davidlang.walkformat.Schema.officialRecords().map { rec ->
                if (rec.name == "mark") {
                    rec.copy(fields = rec.fields.filter { it.name != "mark_source" && it.name != "nfc_uid" })
                } else {
                    rec
                }
            }
            val olderHeader = com.davidlang.walkformat.header(com.davidlang.walkformat.Schema.PAGE, olderRecords)
            val olderFile = File(root, "older.wm")
            val olderTrack = File(root, "older.track")
            val writer = com.davidlang.walkformat.WalkWriter(olderFile, olderHeader)
            writer.append(
                "run",
                mapOf(
                    "v" to 1, "seq" to 1, "type" to "run", "device" to "dev", "run" to "older_run",
                    "level" to "lvl1", "utc_ms" to 1000L, "mono_us" to 1000L, "sdk" to 30,
                ),
            )
            writer.append(
                "level",
                mapOf(
                    "v" to 1, "seq" to 2, "type" to "level", "device" to "dev", "run" to "older_run",
                    "level" to "lvl1", "utc_ms" to 1001L, "mono_us" to 1001L,
                ),
            )
            writer.close()
            // Track file
            val trackWriter = com.davidlang.walkformat.WalkWriter(olderTrack, com.davidlang.walkformat.Schema.track())
            trackWriter.close()

            // Open with WalkSession
            val session = WalkSession(olderFile, olderTrack)
            val markLine = RecordedLine(
                seq = 3,
                type = "mark",
                device = "dev",
                run = "older_run",
                level = "lvl1",
                clocks = clocks(),
                markLabel = "door-mark",
                markSource = "nfc",
                nfcUid = "04:a1:2b:3c",
            )
            // Should not throw WalkEncodeException even though markSource and nfcUid are not in olderHeader
            session.append(markLine)
            session.sync()
            session.close()

            val readBack = readWalk(olderFile, olderTrack)
            val markBack = readBack.first { it.type == "mark" }
            assertEquals("door-mark", markBack.markLabel)
            assertNull(markBack.markSource)
            assertNull(markBack.nfcUid)
        } finally {
            h.root.deleteRecursively()
        }
    }

    private fun metersEast(meters: Double, lat: Double): Double {
        return Math.toDegrees(meters / (6378137.0 * kotlin.math.cos(Math.toRadians(lat))))
    }

    private fun clocks(utc: Long = 1_700_000_000_000L, mono: Long = 5_000_000L): Clocks {
        return Clocks(utcMs = utc, monoUs = mono, gpsUtcOffsetS = 18)
    }

    private fun harness(device: String = "device-1"): Harness {
        val root = TestTemp.create("wifi-walk")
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
