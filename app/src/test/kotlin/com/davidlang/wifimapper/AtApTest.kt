package com.davidlang.wifimapper

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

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
        assertEquals(listOf("aa:aa:aa:aa:aa:01", "aa:aa:aa:aa:aa:04", "aa:aa:aa:aa:aa:03", "aa:aa:aa:aa:aa:02"), ranked.map { it.bssid })
        assertEquals("2.4", ranked[0].band)
        assertEquals(4.0, ranked[0].distanceM)
        assertEquals("rtt", atApRankKey(ranked[0], 8.0))
        val all = rankAtAp(rows, emptyMap(), emptyList(), true, setOf("2.4", "5", "6"), 8.0)
        assertTrue(all.any { it.ssid == "other" })
        val fiveOnly = listOf(
            obs("cc:cc:cc:cc:cc:01", -70, 5180, "lobby"),
            obs("cc:cc:cc:cc:cc:02", -40, 5220, "lobby"),
            obs("cc:cc:cc:cc:cc:03", -10, 2412, "lobby"),
        )
        val five = rankAtAp(fiveOnly, emptyMap(), emptyList(), false, setOf("5"), 8.0)
        assertEquals(listOf("cc:cc:cc:cc:cc:02", "cc:cc:cc:cc:cc:01"), five.map { it.bssid })
        assertTrue(five.all { it.band == "5" })
        val mixed = listOf(
            obs("dd:dd:dd:dd:dd:01", -88, 5955, "lobby"),
            obs("dd:dd:dd:dd:dd:02", -40, 5180, "lobby"),
        )
        val loud = rankAtAp(mixed, emptyMap(), emptyList(), false, setOf("2.4", "5", "6"), 8.0)
        assertEquals(listOf("dd:dd:dd:dd:dd:02", "dd:dd:dd:dd:dd:01"), loud.map { it.bssid })
        assertEquals("6", loud[1].band)
        assertEquals("rssi", atApRankKey(loud[0], 8.0))
        val nearer = obs("ee:ee:ee:ee:ee:01", -80, 5955, "lobby")
        val louder = obs("ee:ee:ee:ee:ee:02", -20, 2412, "lobby")
        val byDistance = rankAtAp(
            listOf(louder, nearer),
            mapOf("ee:ee:ee:ee:ee:01" to 3.0, "ee:ee:ee:ee:ee:02" to 8.0),
            emptyList(),
            false,
            setOf("2.4", "5", "6"),
            8.0,
        )
        assertEquals(listOf("ee:ee:ee:ee:ee:01", "ee:ee:ee:ee:ee:02"), byDistance.map { it.bssid })
        val short = obs("ff:ff:ff:ff:ff:01", -90, 2412, "a")
        val longIn = obs("ff:ff:ff:ff:ff:02", -30, 5955, "a")
        val two = rankAtAp(
            listOf(longIn, short),
            mapOf("ff:ff:ff:ff:ff:01" to 2.0, "ff:ff:ff:ff:ff:02" to 7.0),
            emptyList(),
            false,
            setOf("2.4", "5", "6"),
            8.0,
        )
        assertEquals(listOf("ff:ff:ff:ff:ff:01", "ff:ff:ff:ff:ff:02"), two.map { it.bssid })
        val past = rankAtAp(
            listOf(obs("11:11:11:11:11:01", -90, 5955, "a"), obs("11:11:11:11:11:02", -40, 2412, "a")),
            mapOf("11:11:11:11:11:01" to 9.0),
            emptyList(),
            false,
            setOf("2.4", "5", "6"),
            8.0,
        )
        assertEquals("11:11:11:11:11:02", past.first().bssid)
        assertEquals("6", past[1].band)
        assertEquals("rssi", atApRankKey(past.first(), 8.0))
        assertEquals("rtt", atApRankKey(past[1].copy(distanceM = 8.0), 8.0))
    }

    @Test
    fun markRecordsWhetherRttOrRssiProposedIt() {
        val h = recorder()
        try {
        val level = h.recorder.createLevel("A")
        h.recorder.start(level, RunInfo(), clocks())
        val inRange = AtApCandidate("aa:aa:aa:aa:aa:01", -80, 5955, "6", distanceM = 4.0)
        val loud = AtApCandidate("aa:aa:aa:aa:aa:02", -40, 5180, "5")
        h.recorder.addMark(
            clocks(),
            null,
            null,
            inRange.bssid,
            proposedBssid = inRange.bssid,
            chosenBssid = inRange.bssid,
            rank = atApRankKey(inRange, 8.0),
            candidates = listOf(inRange, loud),
        )
        h.recorder.addMark(
            clocks(),
            null,
            null,
            loud.bssid,
            proposedBssid = loud.bssid,
            chosenBssid = loud.bssid,
            rank = atApRankKey(loud, 8.0),
            candidates = listOf(loud, inRange.copy(distanceM = 9.0, band = "6")),
        )
        val written = marks(h)
        assertEquals("rtt", written[0].getString("rank"))
        assertEquals("6", written[0].getJSONArray("candidates").getJSONObject(0).getString("band"))
        assertEquals("rssi", written[1].getString("rank"))
        assertEquals("6", written[1].getJSONArray("candidates").getJSONObject(1).getString("band"))
        assertEquals("rtt", RecordedLine.parse(written[0].toString()).rank)
        assertEquals("rssi", RecordedLine.parse(written[1].toString()).rank)
        } finally {
            h.root.deleteRecursively()
        }
    }

    @Test
    fun beaconNameSkipsTheJoin() {
        val named = AtApCandidate("aa:aa:aa:aa:aa:01", -40, 2412, "2.4", ssid = "lobby", apName = "Lobby", capabilities = "[ESS]")
        assertEquals(AtApListen.SKIP, atApListen(named, true, null, true, true))
        assertNull(atApJoinTarget(named, null))
        assertEquals("beacon", atApIdentity(named.apName, false))
        assertEquals("beacon", atApIdentity(named.apName, true, "ap.lan"))
        assertFalse(apReverseApplies(named.apName, false))
        val open = named.copy(apName = null)
        assertEquals(AtApListen.JOIN, atApListen(open, true, null, true, true))
        assertEquals(AtApListen.WAIT_EXISTING, atApListen(open, true, open.bssid, true, true))
        assertEquals("aa:aa:aa:aa:aa:01", atApJoinTarget(open, null)!!.bssid)
        assertEquals("lldp", atApIdentity(null, true, "ap.lan"))
        assertFalse(apReverseApplies(null, true))
    }

    @Test
    fun reverseDnsKeepsANameThatMatchesAndDoesNotJoin() {
        assertTrue(apReverseApplies(null, false))
        assertTrue(apReverseApplies("  ", false))
        val got = decideApRdns(true, "10.0.0.1", 29, "ap.lan", listOf("10.0.0.1"), queried = true)
        assertEquals("got", got.outcome)
        assertEquals("ap.lan", got.name)
        assertNull(got.reason)
        assertEquals("rdns", atApIdentity(null, false, got.name))
        val mismatch = decideApRdns(true, "10.0.0.1", 29, "ap.lan", listOf("10.9.9.9"), queried = true)
        assertEquals("failed", mismatch.outcome)
        assertEquals("forward_mismatch", mismatch.reason)
        assertNull(mismatch.name)
        assertEquals("none", atApIdentity(null, false, mismatch.name))
        val quiet = decideApRdns(true, "10.0.0.1", 29, null, null, queried = true)
        assertEquals("failed", quiet.outcome)
        assertEquals("no_answer", quiet.reason)
        assertNull(quiet.name)
        assertEquals("not_available", decideApRdns(false, "10.0.0.1", 34, "ap.lan", listOf("10.0.0.1"), queried = true).outcome)
        assertEquals("not_available", decideApRdns(true, null, 34, null, null, queried = false).outcome)
        assertEquals("not_available", decideApRdns(true, "10.0.0.1", 28, "ap.lan", listOf("10.0.0.1"), queried = true).outcome)
        val table = """
            IP address       HW type     Flags       HW address            Mask     Device
            10.0.0.1         0x1         0x2         aa:aa:aa:aa:aa:01     *        wlan0
            10.0.0.3         0x1         0x0         aa:aa:aa:aa:aa:01     *        wlan0
            10.8.8.8         0x1         0x2         aa:aa:aa:aa:aa:01     *        wlan1
            169.254.1.1      0x1         0x2         aa:aa:aa:aa:aa:09     *        wlan0
            10.7.7.7         0x1         0x2         aa:aa:aa:aa:aa:09     *        wlan0
        """.trimIndent()
        assertEquals("10.0.0.1", ipv4ForBssid("AA:AA:AA:AA:AA:01", "wlan0", table))
        assertEquals("10.7.7.7", ipv4ForBssid("aa:aa:aa:aa:aa:09", "wlan0", table))
        assertNull(ipv4ForBssid("aa:aa:aa:aa:aa:03", "wlan0", table))
        assertNull(ipv4ForBssid("aa:aa:aa:aa:aa:01", "wlan0", null))
        val other = "10.9.9.9 dev rmnet0 lladdr aa:aa:aa:aa:aa:01 REACHABLE"
        assertNull(ipv4ForBssid("aa:aa:aa:aa:aa:01", "wlan0", other))
        val filtered = "10.1.1.1 lladdr aa:aa:aa:aa:aa:01 REACHABLE\n10.2.2.2 dev wlan0 FAILED"
        assertEquals("10.1.1.1", ipv4ForBssid("aa:aa:aa:aa:aa:01", "wlan0", filtered, ifaceAlreadySelected = true))
        assertNull(ipv4ForBssid("aa:aa:aa:aa:aa:01", "wlan0", filtered))
        val platform = repoFile("app/src/main/kotlin/com/davidlang/wifimapper/Platform.kt").readText()
        val calls = platform.lineSequence().count { "requestOpenJoin(" in it && !it.contains("fun requestOpenJoin") }
        assertEquals(1, calls)
        val resolveStart = platform.indexOf("private fun resolveCandidate")
        val resolveEnd = platform.indexOf("private fun apReverseOn")
        val resolve = platform.substring(resolveStart, resolveEnd)
        val listenAt = resolve.indexOf("beginJoinedDhcp(")
        val joinAt = resolve.indexOf("requestOpenJoin(")
        assertTrue(listenAt >= 0 && joinAt > listenAt)
        assertFalse(repoFile("app/src/main/kotlin/com/davidlang/wifimapper/AtAp.kt").readText().contains("requestOpenJoin"))
        assertFalse(repoFile("app/src/main/kotlin/com/davidlang/wifimapper/Dhcp.kt").readText().contains("requestOpenJoin"))
        assertFalse(platform.contains("AF_PACKET"))
        assertFalse(platform.contains("SOCK_RAW"))
        val format = repoFile("docs/wifi-mapper-file-format.md").readText()
        assertTrue(format.contains("`beacon`, `lldp`, `rdns`, or `none`"))
        assertTrue(format.contains("`rdns_outcome`"))
        assertTrue(format.contains("`rdns_reason`"))
        assertTrue(format.contains("`forward_mismatch`"))
        val design = repoFile("docs/wifi-mapper-design.md").readText()
        assertTrue(design.contains("beacon, then LLDP, then reverse DNS"))
        assertTrue(design.contains("The reverse lookup does not join."))
        assertFalse(design.contains("`dhcp_hostname` comes from `device_label` when that is set."))
        assertFalse(design.contains("No hostname is read from a DHCP ACK."))
        assertTrue(design.contains("clock-removed"))
    }

    @Test
    fun confirmOffWritesTheTopCandidate() {
        val choice = atApChoice(confirmOn = false, pickedIndex = 2, left = false)
        assertEquals(0, choice!!.index)
        assertFalse(choice.markOverride)
        val h = recorder()
        try {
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
        } finally {
            h.root.deleteRecursively()
        }
    }

    @Test
    fun rejectedSearchWritesNoMark() {
        assertNull(atApChoice(confirmOn = true, pickedIndex = 1, left = true))
        val h = recorder()
        try {
        val level = h.recorder.createLevel("A")
        h.recorder.start(level, RunInfo(), clocks())
        val choice = atApChoice(confirmOn = true, pickedIndex = 1, left = true)
        if (choice != null) h.recorder.addMark(clocks(), "x", null, "aa:aa:aa:aa:aa:01")
        assertTrue(marks(h).isEmpty())
        } finally {
            h.root.deleteRecursively()
        }
    }

    @Test
    fun portTextMismatchAndSameRadioStillDiffer() {
        assertEquals(true, bssidMismatch("aa:aa:aa:aa:aa:01", "aa:aa:aa:aa:aa:01", "Gi1/0/1 aa:aa:aa:aa:aa:02", true))
        assertEquals(false, bssidMismatch("aa:aa:aa:aa:aa:01", "aa:aa:aa:aa:aa:01", "Gi1/0/1", true))
        assertEquals(true, bssidMismatch("aa:aa:aa:aa:aa:01", "aa:aa:aa:aa:aa:09", "uplink", true))
        assertNull(bssidMismatch("aa:aa:aa:aa:aa:01", "aa:aa:aa:aa:aa:09", "aa:aa:aa:aa:aa:09", false))
        val pinned = lldpComparedBssid(true, "AA:AA:AA:AA:AA:01", "bb:bb:bb:bb:bb:02", "aa:aa:aa:aa:aa:01")
        assertEquals("aa:aa:aa:aa:aa:01", pinned)
        assertEquals(false, bssidMismatch("aa:aa:aa:aa:aa:01", pinned, "Gi1/0/1", true))
        assertEquals(true, bssidMismatch("aa:aa:aa:aa:aa:01", pinned, "Gi1/0/1 bb:bb:bb:bb:bb:02", true))
        assertEquals("bb:bb:bb:bb:bb:02", lldpComparedBssid(false, "aa:aa:aa:aa:aa:01", "bb:bb:bb:bb:bb:02", "aa:aa:aa:aa:aa:01"))
        val design = repoFile("docs/wifi-mapper-design.md").readText()
        assertTrue(design.contains("A listen line during a join names that pinned network."))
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
    fun cardTextUsesOneDecimalAndTheLivePoseStaysInFrame() {
        val named = AtApCandidate("aa:aa:aa:aa:aa:01", -40, 2412, "2.4", ssid = "lobby", apName = "Lobby", distanceM = 4.26)
        assertEquals(
            S("%1\$s, %2\$s, %3\$d dBm, %4\$.1f m", "Lobby", "2.4", -40, 4.26),
            foundDetail(named),
        )
        val quiet = named.copy(distanceM = null, apName = null, ssid = null)
        assertEquals(S("%1\$s, %2\$s, %3\$d dBm", quiet.bssid, "2.4", -40), foundDetail(quiet))
        assertFalse(foundDetail(quiet).contains("no RTT"))
        assertFalse(repoFile("app/src/main/kotlin/com/davidlang/wifimapper/AtAp.kt").readText().contains("no RTT"))

        val h = recorder()
        try {
        val level = h.recorder.createLevel("A")
        h.recorder.start(level, RunInfo(), clocks())
        val generation = ArGeneration()
        generation.onSessionCreated()
        generation.onTracking(true)
        val gen = generation.value
        val start = cameraSnap(gen, 0.0, 0.0)
        val still = cameraSnap(gen, 0.4, 0.0)
        val far = cameraSnap(gen, 3.0, 0.0)
        assertEquals(false, atApMoved(start, still, WalkConstants.AT_AP_MOVE_M))
        assertEquals(true, atApMoved(start, far, WalkConstants.AT_AP_MOVE_M))
        assertNull(atApMoved(start, cameraSnap(gen + 1, 0.4, 0.0), WalkConstants.AT_AP_MOVE_M))
        assertNull(atApMoved(start, LocationSnapshot(), WalkConstants.AT_AP_MOVE_M))
        h.recorder.suppressTrail = true
        val origin = h.recorder.noteSteps(10L, 0.0)
        val stepped = h.recorder.noteSteps(12L, 0.0)
        assertTrue(stepped!!.y > origin!!.y)
        val held = h.recorder.recordedLines().count { it.type == "position" }
        h.recorder.addPosition(clocks(), still)
        assertEquals(held + 1, h.recorder.recordedLines().count { it.type == "position" })
        h.recorder.suppressTrail = false
        generation.onTracking(true)
        h.recorder.addPosition(clocks(), still)
        val line = h.recorder.recordedLines().last { it.type == "position" }
        assertEquals(gen, line.location!!.arcore!!.generation)
        assertEquals(0.4, line.location!!.arcore!!.pose.tx, 0.0)
        generation.onTracking(false, nowMs = 10_000L)
        generation.onTracking(true, nowMs = 15_000L)
        assertEquals(gen + 1, generation.value)
        h.recorder.addMark(clocks(), null, far, "aa:aa:aa:aa:aa:01", moved = atApMoved(start, far, WalkConstants.AT_AP_MOVE_M), posStart = start)
        h.recorder.addMark(clocks(), null, LocationSnapshot(), "aa:aa:aa:aa:aa:01", moved = atApMoved(start, LocationSnapshot(), WalkConstants.AT_AP_MOVE_M), posStart = start)
        val written = h.recorder.recordedLines().filter { it.type == "mark" }
        assertEquals(true, written[0].moved)
        assertEquals(3.0, written[0].location!!.arcore!!.pose.tx, 0.0)
        assertEquals(0.0, written[0].posStart!!.arcore!!.pose.tx, 0.0)
        assertNull(written[1].moved)
        } finally {
            h.root.deleteRecursively()
        }
    }

    @Test
    fun cardDoesNotPauseTrackingAndARefusedWaitUsesTheThrottleInterval() {
        val retry = retryWaitMs(true, true, WalkConstants.PAUSE_MS)
        assertEquals(WalkConstants.THROTTLE_RETRY_MS, retry)
        assertEquals(1, attemptsInside(WalkConstants.SCAN_TIMEOUT_MS, retry))
        assertEquals(WalkConstants.PAUSE_MS, retryWaitMs(false, true, WalkConstants.PAUSE_MS))
        val platform = repoFile("app/src/main/kotlin/com/davidlang/wifimapper/Platform.kt").readText()
        val run = platform.substring(platform.indexOf("fun runAtAp"), platform.indexOf("private data class Resolved"))
        assertFalse(platform.contains("atApAwaiting"))
        assertFalse(platform.contains("if (atApAwaiting)"))
        val waits = platform.lineSequence().filter { "retryWaitMs(" in it }.toList()
        assertEquals(listOf("refused = true", "refused = false"), waits.map { if ("refused = true" in it) "refused = true" else "refused = false" })
        assertTrue(run.contains("val end = recorder.frozenSnapshot(snapshot())"))
        assertTrue(run.contains("posStart = startSnap"))
        assertTrue(run.contains("suppressTrail = true"))
        assertFalse(run.contains("addPosition"))
        assertFalse(run.contains("onHostPause"))
        assertFalse(run.contains(".pause("))
        val activity = repoFile("app/src/main/kotlin/com/davidlang/wifimapper/RecordingActivity.kt").readText()
        val refresh = activity.substring(activity.indexOf("private fun refreshMap()"), activity.indexOf("private fun paintSource"))
        assertTrue(refresh.contains("suppressTrail"))
        val card = activity.substring(activity.indexOf("private fun atAp("), activity.indexOf("private fun wireBle"))
        assertFalse(card.contains("onHostPause"))
        assertFalse(card.contains("Session"))
        assertFalse(card.contains(".pause("))
        val pause = activity.substring(activity.indexOf("override fun onPause()"), activity.indexOf("override fun onDestroy"))
        assertTrue(pause.contains("arWalker?.onHostPause()"))
        val walker = repoFile("app/src/main/kotlin/com/davidlang/wifimapper/ArWalker.kt").readText()
        assertEquals(1, walker.lineSequence().count { "Session(context)" in it })
        assertFalse(walker.contains("setRenderer"))
        assertFalse(walker.contains("GLSurfaceView"))
        val layout = repoFile("app/src/main/res/layout/recording.xml").readText()
        assertFalse(layout.contains("GLSurfaceView"))
        assertTrue(layout.contains("@+id/ar_view"))
        assertTrue(walker.contains("fun onHostPause()"))
        assertTrue(walker.contains("session?.pause()"))
        val manual = repoFile("docs/user-manual/manual.md").readText()
        assertTrue(manual.contains("On Android 11 and higher, the throttle check applies and you can lift the cap."))
        assertTrue(manual.contains("Wi-Fi scan throttling on Android 11 and newer, which is also where you lift the cap"))
        assertTrue(manual.contains("activity recognition on Android 10 and newer"))
        assertFalse(manual.contains("Android 10 and higher you can lift"))
        assertFalse(manual.contains("Wi-Fi scan throttling on Android 10"))
        val design = repoFile("docs/wifi-mapper-design.md").readText()
        assertTrue(design.contains("Camera tracking, steps, and the rotation vector keep running during the card."))
        assertTrue(design.contains("The map may stay frozen."))
        assertTrue(design.contains("The end position is that live pose."))
        assertTrue(design.contains("you may be near that place"))
        assertTrue(design.contains("one constraint per GPS `time_ms`"))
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

    @Test
    fun customBeaconNameWinsAndOtherBodiesDoNot() {
        val text = "north-ap|5|door|4,2,L1|1"
        val body = customBody(text)
        val cisco = ByteArray(26)
        "LobbyAP".encodeToByteArray().copyInto(cisco, 10)
        val parsed = parseInformationElements(
            "aa:aa:aa:aa:aa:01",
            listOf(133 to cisco, 221 to body, 0 to byteArrayOf(1)),
        )
        assertEquals("north-ap", parsed.apName)
        assertEquals("custom", parsed.apNameSource)
        assertEquals("5", parsed.beaconRadio)
        assertEquals("door", parsed.beaconLabel)
        assertEquals(4.0, parsed.beaconX!!, 0.0)
        assertEquals(2.0, parsed.beaconY!!, 0.0)
        assertEquals("L1", parsed.beaconFloor)
        assertEquals("1", parsed.beaconVersion)
        assertEquals("4,2,L1", parsed.beaconPosition)
        assertEquals(listOf(133, 221), parsed.vendor!!.map { it.id })
        assertEquals(listOf(133, 221, 0), parsed.ies!!.map { it.id })
        assertTrue(parsed.vendor!!.last().hex.startsWith("574d01e3"))
        assertNull(beaconApName(221, body))
        assertEquals("cisco", beaconApName(133, cisco)!!.second)

        val otherOui = parseInformationElements(
            "aa:aa:aa:aa:aa:01",
            listOf(221 to customBody(text, byteArrayOf(0x00, 0x11, 0x22))),
        )
        assertNull(otherOui.apName)
        assertNull(otherOui.beaconRadio)
        assertNull(otherOui.beaconPosition)
        assertEquals(221, otherOui.vendor!!.single().id)

        val otherType = parseInformationElements("aa:aa:aa:aa:aa:01", listOf(221 to customBody(text, type = 1)))
        assertNull(otherType.apName)
        assertNull(otherType.beaconX)
        assertEquals(221, otherType.vendor!!.single().id)

        val notVendor = parseInformationElements("aa:aa:aa:aa:aa:01", listOf(227 to body))
        assertNull(notVendor.apName)
        assertNull(notVendor.beaconPosition)
        assertNull(notVendor.vendor)
        assertEquals(227, notVendor.ies!!.single().id)

        val shortFields = parseInformationElements(
            "aa:aa:aa:aa:aa:01",
            listOf(221 to customBody("north-ap|5|door|4,2,L1")),
        )
        assertNull(shortFields.apName)
        assertNull(shortFields.beaconPosition)
    }

    @Test
    fun beaconPositionIsJudgedWhenTheScanIsStored() {
        val h = recorder()
        try {
        val here = h.recorder.createLevel("L1")
        val other = h.recorder.createLevel("Elsewhere")
        val box = VenueMap(
            emptyList(),
            listOf(VenueRadio("bb:bb:bb:bb:bb:02", emptyList(), emptyList(), 0.0, 0.0, 1.0, false, "s")),
            listOf(VenueGps(1L, 1.0, 2.0, 3.0, 10.0, 10.0)),
        )
        h.recorder.venueForLevel = { box }
        h.recorder.start(here, RunInfo(), clocks())
        val accepted = storedBeacon(h, "north-ap|5|door|4,2,L1|1")
        assertEquals("north-ap", accepted.getString("ap_name"))
        assertEquals("custom", accepted.getString("ap_name_source"))
        assertEquals("5", accepted.getString("beacon_radio"))
        assertEquals("door", accepted.getString("beacon_label"))
        assertEquals(4.0, accepted.getDouble("beacon_x"), 0.0)
        assertEquals(2.0, accepted.getDouble("beacon_y"), 0.0)
        assertEquals("L1", accepted.getString("beacon_floor"))
        assertEquals("1", accepted.getString("beacon_version"))
        assertEquals("4,2,L1", accepted.getString("beacon_position"))
        assertFalse(accepted.has("beacon_position_reason"))
        assertFalse(containsJsonNull(accepted))
        val round = RecordedLine.parse(scanText(h)).bssids!!.single()
        assertEquals("north-ap", round.apName)
        assertEquals(4.0, round.beaconX!!, 0.0)
        assertNull(round.beaconPositionReason)

        val withCisco = parseInformationElements(
            "aa:aa:aa:aa:aa:01",
            listOf(133 to ciscoName("LobbyAP"), 221 to customBody("north-ap|5|door|4,2,L1|1")),
        )
        h.recorder.addScan(clocks(), listOf(beaconObs(withCisco)), null)
        val stillCustom = storedBeacon(h, null)
        assertEquals("north-ap", stillCustom.getString("ap_name"))
        assertEquals("custom", stillCustom.getString("ap_name_source"))

        val blank = storedBeacon(h, "north-ap|5|door||1")
        assertEquals("empty", blank.getString("beacon_position_reason"))
        assertFalse(blank.has("beacon_x"))
        assertFalse(blank.has("beacon_y"))
        assertFalse(blank.has("beacon_position"))
        assertEquals("north-ap", blank.getString("ap_name"))
        assertEquals("5", blank.getString("beacon_radio"))

        val zero = storedBeacon(h, "north-ap|5|door|0,0|1")
        assertEquals("zero", zero.getString("beacon_position_reason"))
        assertEquals(0.0, zero.getDouble("beacon_x"), 0.0)
        assertEquals(0.0, zero.getDouble("beacon_y"), 0.0)
        val zeroFloor = storedBeacon(h, "north-ap|5|door|0,0,0|1")
        assertEquals("zero", zeroFloor.getString("beacon_position_reason"))
        assertEquals(0.0, zeroFloor.getDouble("beacon_x"), 0.0)

        val outside = storedBeacon(h, "north-ap|5|door|11,2,L1|1")
        assertEquals("out_of_bounds", outside.getString("beacon_position_reason"))
        assertEquals(11.0, outside.getDouble("beacon_x"), 0.0)
        assertEquals(2.0, outside.getDouble("beacon_y"), 0.0)

        val edge = storedBeacon(h, "north-ap|5|door|10,10,L1|1")
        assertFalse(edge.has("beacon_position_reason"))
        assertEquals(10.0, edge.getDouble("beacon_x"), 0.0)

        val byId = storedBeacon(h, "north-ap|5|door|4,2,$here|1")
        assertFalse(byId.has("beacon_position_reason"))
        assertEquals(here, byId.getString("beacon_floor"))

        val unknown = storedBeacon(h, "north-ap|5|door|4,2,nope|1")
        assertEquals("unknown_floor", unknown.getString("beacon_position_reason"))
        assertEquals(4.0, unknown.getDouble("beacon_x"), 0.0)
        val otherLevel = storedBeacon(h, "north-ap|5|door|4,2,Elsewhere|1")
        assertEquals("unknown_floor", otherLevel.getString("beacon_position_reason"))
        val otherId = storedBeacon(h, "north-ap|5|door|4,2,$other|1")
        assertEquals("unknown_floor", otherId.getString("beacon_position_reason"))

        h.recorder.venueForLevel = { VenueMap.empty() }
        val open = storedBeacon(h, "north-ap|5|door|100,100,L1|1")
        assertFalse(open.has("beacon_position_reason"))
        assertEquals(100.0, open.getDouble("beacon_x"), 0.0)

        h.recorder.venueForLevel = {
            VenueMap(
                emptyList(),
                listOf(VenueRadio("bb:bb:bb:bb:bb:02", emptyList(), emptyList(), 0.0, 0.0, 0.0, false, "s", placed = false)),
                emptyList(),
            )
        }
        val unplaced = storedBeacon(h, "north-ap|5|door|100,100,L1|1")
        assertFalse(unplaced.has("beacon_position_reason"))

        val old = RecordedLine.parse(
            """{"v":1,"seq":1,"type":"scan","device":"d","run":"r","level":"L","utc_ms":1,"mono_us":1,"bssids":[{"bssid":"aa:aa:aa:aa:aa:01","rssi":-40,"freq_mhz":2412,"heard_us":1}]}""",
        )
        assertNull(old.bssids!!.single().beaconX)
        assertNull(old.bssids!!.single().beaconPositionReason)
        assertNull(old.bssids!!.single().apNameSource)
        assertEquals(1, old.toJson().getInt("v"))
        } finally {
            h.root.deleteRecursively()
        }
    }

    private fun ciscoName(name: String): ByteArray {
        val cisco = ByteArray(26)
        name.encodeToByteArray().copyInto(cisco, 10)
        return cisco
    }

    private fun customBody(
        text: String,
        oui: ByteArray = byteArrayOf(0x57, 0x4d, 0x01),
        type: Int = 227,
    ): ByteArray {
        return oui + byteArrayOf(type.toByte()) + text.toByteArray(Charsets.US_ASCII)
    }

    private fun beaconObs(parsed: ParsedIe): BssidObs {
        return BssidObs(
            bssid = "aa:aa:aa:aa:aa:01",
            rssi = -40,
            freqMhz = 2412,
            heardUs = 1L,
            vendor = parsed.vendor,
            ies = parsed.ies,
            apName = parsed.apName,
            apNameSource = parsed.apNameSource,
            beaconRadio = parsed.beaconRadio,
            beaconLabel = parsed.beaconLabel,
            beaconX = parsed.beaconX,
            beaconY = parsed.beaconY,
            beaconFloor = parsed.beaconFloor,
            beaconVersion = parsed.beaconVersion,
            beaconPosition = parsed.beaconPosition,
        )
    }

    private fun storedBeacon(h: Harness, text: String?): JSONObject {
        if (text != null) {
            val parsed = parseInformationElements("aa:aa:aa:aa:aa:01", listOf(221 to customBody(text)))
            h.recorder.addScan(clocks(), listOf(beaconObs(parsed)), null)
        }
        return JSONObject(scanText(h)).getJSONArray("bssids").getJSONObject(0)
    }

    private fun scanText(h: Harness): String {
        return h.runs.readLines(h.recorder.openRunId!!).last { JSONObject(it).getString("type") == "scan" }
    }

    private fun repoFile(name: String): File {
        var dir = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (true) {
            val candidate = File(dir, name)
            if (candidate.isFile) return candidate
            dir = dir.parentFile ?: return File(name)
        }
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

    private fun cameraSnap(generation: Int, tx: Double, tz: Double): LocationSnapshot {
        return LocationSnapshot(
            arcore = ArFix("TRACKING", generation, ArPose(tx, 0.0, tz, 0.0, 0.0, 0.0, 1.0)),
            goodSource = "arcore",
        )
    }

    /** Attempts that start inside a wait when the next one is [retryMs] later. */
    private fun attemptsInside(waitMs: Long, retryMs: Long): Int {
        var at = 0L
        var count = 0
        while (at < waitMs) {
            count += 1
            at += retryMs
        }
        return count
    }

    private fun recorder(): Harness {
        val root = TestTemp.create("at-ap")
        val runs = DirectoryRuns(File(root, "runs"))
        val catalog = LevelCatalog(File(root, "levels.json"))
        return Harness(root, runs, WalkRecorder(runs, catalog, "device"))
    }

    private fun marks(h: Harness): List<JSONObject> {
        return h.runs.readLines(h.recorder.openRunId!!).map { JSONObject(it) }.filter { it.getString("type") == "mark" }
    }

    private class Harness(val root: File, val runs: DirectoryRuns, val recorder: WalkRecorder)
}
