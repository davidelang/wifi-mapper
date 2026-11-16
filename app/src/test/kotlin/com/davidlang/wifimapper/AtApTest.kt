package com.davidlang.wifimapper

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class AtApTest {
    @Test
    fun rankPrefersInRangeRttThenBandThenRssi() {
        val rows = listOf(
            obs("aa:aa:aa:aa:aa:01", -40, 2412, "lobby"),
            obs("aa:aa:aa:aa:aa:02", -70, 5955, "lobby"),
            obs("aa:aa:aa:aa:aa:03", -50, 5180, "lobby"),
            obs("aa:aa:aa:aa:aa:04", -80, 5220, "lobby", rssi2 = -30),
            obs("02:00:00:00:00:00", -10, 5955, "lobby"),
            obs("bb:bb:bb:bb:bb:01", -20, 2412, "other"),
        )
        val strong = rows[3].copy(rssi = -30)
        val ranges = mapOf("aa:aa:aa:aa:aa:01" to 4.0, "aa:aa:aa:aa:aa:02" to 9.0)
        val ranked = rankAtAp(rows + strong, ranges, listOf("lobby"), true, setOf("2.4", "5", "6"), 8.0)
        assertEquals(listOf("aa:aa:aa:aa:aa:01", "aa:aa:aa:aa:aa:02", "aa:aa:aa:aa:aa:04", "aa:aa:aa:aa:aa:03"), ranked.map { it.bssid })
        assertEquals("2.4", ranked[0].band)
        assertEquals(4.0, ranked[0].distanceM)
        val all = rankAtAp(rows, emptyMap(), emptyList(), true, setOf("2.4", "5", "6"), 8.0)
        assertTrue(all.any { it.ssid == "other" })
        val five = rankAtAp(rows, emptyMap(), emptyList(), false, setOf("5"), 8.0)
        assertTrue(five.all { it.band == "5" })
    }

    @Test
    fun beaconNameSkipsTheJoin() {
        val named = AtApCandidate("aa:aa:aa:aa:aa:01", -40, 2412, "2.4", ssid = "lobby", apName = "Lobby", capabilities = "[ESS]")
        assertEquals(AtApListen.SKIP, atApListen(named, true, null, true, true))
        assertNull(atApJoinTarget(named, null))
        assertEquals("beacon", atApIdentity(named.apName, false))
        val open = named.copy(apName = null)
        assertEquals(AtApListen.JOIN, atApListen(open, true, null, true, true))
        assertEquals("aa:aa:aa:aa:aa:01", atApJoinTarget(open, null)!!.bssid)
    }

    @Test
    fun confirmOffWritesTheTopCandidate() {
        val choice = atApChoice(confirmOn = false, pickedIndex = 2, left = false)
        assertEquals(0, choice!!.index)
        assertFalse(choice.markOverride)
        val h = recorder()
        val level = h.recorder.createLevel("A")
        h.recorder.start(level, RunInfo(), clocks())
        if (choice != null) {
            h.recorder.addMark(
                clocks(),
                null,
                null,
                "aa:aa:aa:aa:aa:01",
                markOverride = choice.markOverride,
                proposedBssid = "aa:aa:aa:aa:aa:01",
                chosenBssid = "aa:aa:aa:aa:aa:01",
                identityMethod = "none",
            )
        }
        val mark = marks(h).single()
        assertFalse(mark.getBoolean("override"))
        assertEquals("aa:aa:aa:aa:aa:01", mark.getString("chosen_bssid"))
    }

    @Test
    fun rejectedSearchWritesNoMark() {
        assertNull(atApChoice(confirmOn = true, pickedIndex = 1, left = true))
        val h = recorder()
        val level = h.recorder.createLevel("A")
        h.recorder.start(level, RunInfo(), clocks())
        val choice = atApChoice(confirmOn = true, pickedIndex = 1, left = true)
        if (choice != null) h.recorder.addMark(clocks(), "x", null, "aa:aa:aa:aa:aa:01")
        assertTrue(marks(h).isEmpty())
    }

    @Test
    fun portTextMismatchAndSameRadioStillDiffer() {
        assertEquals(true, bssidMismatch("aa:aa:aa:aa:aa:01", "aa:aa:aa:aa:aa:01", "Gi1/0/1 aa:aa:aa:aa:aa:02", true))
        assertEquals(false, bssidMismatch("aa:aa:aa:aa:aa:01", "aa:aa:aa:aa:aa:01", "Gi1/0/1", true))
        assertEquals(true, bssidMismatch("aa:aa:aa:aa:aa:01", "aa:aa:aa:aa:aa:09", "uplink", true))
        assertNull(bssidMismatch("aa:aa:aa:aa:aa:01", "aa:aa:aa:aa:aa:09", "aa:aa:aa:aa:aa:09", false))
    }

    @Test
    fun oldScanPastTheAgeLimitIsNotUsed() {
        val pause = 5_000L
        val timeout = 15_000L
        assertNull(pickAtApScan(false, null, 4, pause + timeout + 1, pause, timeout))
        val fresh = pickAtApScan(true, 9, 4, pause + timeout + 1, pause, timeout)
        assertEquals(9, fresh!!.seq)
        assertEquals(0L, fresh.ageMs)
        val previous = pickAtApScan(false, null, 4, pause + timeout, pause, timeout)
        assertEquals(4, previous!!.seq)
        assertEquals(pause + timeout, previous.ageMs)
    }

    @Test
    fun everyElementIdIsStoredAndEachDecoderMatches() {
        val cisco = ByteArray(26)
        "LobbyAP".encodeToByteArray().copyInto(cisco, 10)
        val aruba = byteArrayOf(0x00, 0x0b, 0x86.toByte(), 0x01, 0x03, 0x00) + "aruba-ap".encodeToByteArray()
        val ruckus = byteArrayOf(0x00, 0x13, 0x92.toByte(), 0x03) + "ruckus-ap".encodeToByteArray()
        val prefix = ByteArray(10)
        val name = "experiment".encodeToByteArray() + ByteArray(11)
        val mikro = byteArrayOf(0x00, 0x0c, 0x42, 0x00, 0x00, 0x00, 0x01, 0x1e) + prefix + name
        val wps = wpsBody("openwrt.org", "OpenWrt AP")
        val other = byteArrayOf(0x00, 0x11, 0x22, 0x0a)
        val elements = listOf(
            0 to byteArrayOf(0x01),
            48 to byteArrayOf(0x09),
            221 to other,
            133 to cisco,
            221 to aruba,
            221 to ruckus,
            221 to mikro,
            221 to wps,
        )
        val parsed = parseInformationElements("aa:aa:aa:aa:aa:01", elements)
        assertEquals(listOf(0, 48, 221, 133, 221, 221, 221, 221), parsed.ies!!.map { it.id })
        assertEquals(listOf(221, 133, 221, 221, 221, 221), parsed.vendor!!.map { it.id })
        assertEquals("LobbyAP", parsed.apName)
        assertEquals("cisco", parsed.apNameSource)
        assertEquals("aruba-ap", beaconApName(221, aruba)!!.first)
        assertEquals("aruba", beaconApName(221, aruba)!!.second)
        assertEquals("ruckus", beaconApName(221, ruckus)!!.second)
        assertEquals("mikrotik", beaconApName(221, mikro)!!.second)
        assertEquals("experiment", beaconApName(221, mikro)!!.first)
        assertEquals("openwrt", beaconApName(221, wps)!!.second)
        assertEquals("OpenWrt AP", beaconApName(221, wps)!!.first)
        assertNull(beaconApName(221, other))
        assertNull(parseInformationElements("aa:aa:aa:aa:aa:01", elements, includeIes = false).ies)
        assertEquals("00", parseInformationElements("aa:aa:aa:aa:aa:01", listOf(133 to byteArrayOf(0x00))).vendor!!.single().hex)
    }

    @Test
    fun factoryMacIsNotCopiedAndARedactedReadIsUnavailable() {
        val current = classifyWifiMac(
            "wlan0",
            "2: wlan0: link/ether 11:22:33:44:55:66 permaddr aa:bb:cc:dd:ee:ff WIFI_MAPPER_SPLIT aa:bb:cc:dd:ee:ff WIFI_MAPPER_SPLIT pixel",
        )
        assertEquals("11:22:33:44:55:66", current.wifiMac)
        assertEquals("ip link", current.wifiMacSource)
        assertEquals("aa:bb:cc:dd:ee:ff", current.wifiMacFactory)
        assertEquals("pixel", current.netHostname)
        val factory = classifyWifiMac("wlan0", "WIFI_MAPPER_SPLIT 10:00:00:00:00:01 WIFI_MAPPER_SPLIT")
        assertNull(factory.wifiMac)
        assertEquals("10:00:00:00:00:01", factory.wifiMacFactory)
        assertNull(factory.wifiMacUnavailable)
        val redacted = classifyWifiMac("wlan0", "link/ether 02:00:00:00:00:00 WIFI_MAPPER_SPLIT 02:00:00:00:00:00 WIFI_MAPPER_SPLIT")
        assertNull(redacted.wifiMac)
        assertEquals(true, redacted.wifiMacUnavailable)
        assertEquals(true, classifyWifiMac("wlan0", null, suMissing = true).wifiMacUnavailable)
        assertNull(classifyWifiMac("wlan0", null, suMissing = true).wifiMac)
    }

    private fun obs(bssid: String, rssi: Int, freq: Int, ssid: String, rssi2: Int? = null): BssidObs {
        return BssidObs(bssid, rssi2 ?: rssi, freq, 1L, ssid = ssid, capabilities = "[ESS]")
    }

    private fun wpsBody(manufacturer: String, device: String): ByteArray {
        val maker = manufacturer.encodeToByteArray()
        val dev = device.encodeToByteArray()
        return byteArrayOf(0x00, 0x50, 0xf2.toByte(), 0x04) +
            attr(0x1021, maker) +
            attr(0x1011, dev)
    }

    private fun attr(type: Int, value: ByteArray): ByteArray {
        return byteArrayOf((type shr 8).toByte(), (type and 0xff).toByte(), (value.size shr 8).toByte(), (value.size and 0xff).toByte()) + value
    }

    private fun clocks() = Clocks(1L, 2L)

    private fun recorder(): Harness {
        val root = Files.createTempDirectory("at-ap").toFile()
        val runs = DirectoryRuns(File(root, "runs"))
        val catalog = LevelCatalog(File(root, "levels.json"))
        return Harness(runs, WalkRecorder(runs, catalog, "device"))
    }

    private fun marks(h: Harness): List<JSONObject> {
        return h.runs.readLines(h.recorder.openRunId!!).map { JSONObject(it) }.filter { it.getString("type") == "mark" }
    }

    private class Harness(val runs: DirectoryRuns, val recorder: WalkRecorder)
}
