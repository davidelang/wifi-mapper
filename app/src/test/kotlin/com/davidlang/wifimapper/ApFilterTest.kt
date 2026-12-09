package com.davidlang.wifimapper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** SSID, AP, and band lists, firm radios, and a guessed AP row. */
class ApFilterTest {
    @Test
    fun threeListsAndTogetherAndAnEmptyListIsAny() {
        val lobby = obs("aa:aa:aa:aa:aa:01", -40, 5180, "lobby")
        val guest = obs("bb:bb:bb:bb:bb:02", -30, 2412, "guest")
        val other = obs("cc:cc:cc:cc:cc:03", -20, 5180, "other")
        val open = MapQuery(mode = ShowMode.ALL)
        assertEquals(-20, loudest(listOf(lobby, guest, other), open)!!.rssi)
        val names = open.copy(ssids = setOf("lobby", "guest"))
        assertEquals(-30, loudest(listOf(lobby, guest, other), names)!!.rssi)
        val ap = names.copy(apBssids = setOf("aa:aa:aa:aa:aa:01", "cc:cc:cc:cc:cc:03"))
        assertEquals("aa:aa:aa:aa:aa:01", loudest(listOf(lobby, guest, other), ap)!!.bssid)
        val band = ap.copy(bands = setOf("2.4"))
        assertNull(loudest(listOf(lobby, guest, other), band))
        val five = MapQuery(mode = ShowMode.ALL, ssids = setOf("lobby"), bands = setOf("5"))
        assertNotNull(loudest(listOf(lobby), five))
        assertNull(loudest(listOf(lobby.copy(freqMhz = 2412)), five))
        assertFalse(passes(lobby, MapQuery(mode = ShowMode.NONE, ssids = setOf("lobby"))))
    }

    @Test
    fun firmRadiosIncludeHeardColocatedRnrOnly() {
        val named = "bb:bb:bb:bb:bb:02"
        val host = "aa:aa:aa:aa:aa:01"
        val colocated = rnr(named, colocated = true)
        val heard = radioIndex(listOf(scan(1, 0.0, obs(host, -40, 2412, rnr = listOf(colocated)), obs(named, -42, 5180))))
        assertEquals(heard.keyOf(host), heard.keyOf(named))
        val sameSsid = radioIndex(listOf(scan(1, 0.0, obs(host, -40, 2412, rnr = listOf(rnr(named, sameSsid = true))), obs(named, -42, 5180))))
        assertFalse(sameSsid.keyOf(host) == sameSsid.keyOf(named))
        val ess = radioIndex(listOf(scan(1, 0.0, obs(host, -40, 2412, rnr = listOf(rnr(named, ess = true))), obs(named, -42, 5180))))
        assertFalse(ess.keyOf(host) == ess.keyOf(named))
        val absent = radioIndex(listOf(scan(1, 0.0, obs(host, -40, 2412, rnr = listOf(colocated)))))
        assertFalse(absent.keyOf(host) == absent.keyOf(named))
        val sequential = radioIndex(listOf(scan(1, 0.0, obs(host, -40, 2412), obs("aa:aa:aa:aa:aa:02", -42, 2412))))
        assertFalse(sequential.keyOf(host) == sequential.keyOf("aa:aa:aa:aa:aa:02"))
        val linked = obs(host, -40, 2412, ssid = "lobby", mld = "dd:dd:dd:dd:dd:01")
        val other = obs(named, -42, 5180, ssid = "lobby", mld = "dd:dd:dd:dd:dd:01")
        val mld = radioIndex(listOf(scan(1, 0.0, linked, other)))
        assertEquals(mld.keyOf(host), mld.keyOf(named))
    }

    @Test
    fun oneBssidPickIsThatRadioAndAFirmPickIsTheGroup() {
        val host = "aa:aa:aa:aa:aa:01"
        val member = "aa:aa:aa:aa:aa:09"
        val lines = listOf(scan(1, 0.0, obs(host, -40, 2412, mbssid = listOf(MbssidProfile(member, "guest")))))
        val key = radioIndex(lines).keyOf(host)
        val firm = WalkFilter(aps = setOf(firmPickId(key))).toMapQuery(emptySet(), emptySet(), null, lines, 8.0)
        assertTrue(firm.apBssids.contains(host))
        assertTrue(firm.apBssids.contains(member))
        val one = WalkFilter(aps = setOf(radioPickId(host))).toMapQuery(emptySet(), emptySet(), null, lines, 8.0)
        assertEquals(setOf(host), one.apBssids)
        val firmHidden = WalkFilter(aps = setOf(firmPickId(key))).toMapQuery(setOf("lobby"), emptySet(), null, lines, 8.0)
        assertTrue(firmHidden.apBssids.contains(host))
        assertTrue(firmHidden.apBssids.contains(member))
    }

    @Test
    fun anRnrMemberUpdatesTheStoredRadioAndASharedBssidDoesNotFold() {
        val stored = radioEntry("old", "cc:cc:cc:cc:cc:03")
        val incoming = radioEntry("new", "aa:aa:aa:aa:aa:01", listOf("cc:cc:cc:cc:cc:03"))
        val updated = foldVenueEntry(listOf(stored), incoming, 0.3)
        assertEquals(1, updated.entries.size)
        assertEquals("old", updated.entries[0].id)
        assertEquals(venueMatchKey(incoming), venueMatchKey(updated.entries[0]))
        val left = radioEntry("a", "aa:aa:aa:aa:aa:01", listOf("bb:bb:bb:bb:bb:02"))
        val right = radioEntry("b", "aa:aa:aa:aa:aa:01", listOf("cc:cc:cc:cc:cc:03"))
        val apart = foldVenueEntry(listOf(left), right, 0.3)
        assertEquals(2, apart.entries.size)
    }

    @Test
    fun aColocatedPairSavedAsTwoRadiosUpdatesThatPair() {
        val a = radioEntry("a", "aa:aa:aa:aa:aa:01").copy(
            observations = listOf(VenueObservation(1.0, 2.0, null, 1.0, null, 1L, "from-a")),
            ssids = listOf("lobby"),
        )
        val b = radioEntry("b", "bb:bb:bb:bb:bb:02").copy(
            observations = listOf(VenueObservation(8.0, 9.0, null, 1.0, null, 2L, "from-b")),
            ssids = listOf("guest"),
        )
        val other = radioEntry("c", "cc:cc:cc:cc:cc:03")
        val incoming = radioEntry("new", "aa:aa:aa:aa:aa:01", listOf("bb:bb:bb:bb:bb:02"))
        val updated = foldVenueEntry(listOf(a, b, other), incoming, 0.3, 42L)
        assertEquals(3, updated.entries.size)
        assertEquals("a", updated.entries[0].id)
        assertEquals(venueMatchKey(incoming), venueMatchKey(updated.entries[0]))
        assertTrue(updated.entries[0].observations.any { it.source == "from-a" })
        assertTrue(updated.entries[0].observations.any { it.source == "from-b" })
        assertEquals(listOf("lobby", "guest"), updated.entries[0].ssids)
        assertEquals("b", updated.entries[1].id)
        assertEquals("a", updated.entries[1].supersededBy)
        assertEquals(42L, updated.entries[1].supersededMs)
        assertEquals("c", updated.entries[2].id)
        val sharedLeft = radioEntry("left", "aa:aa:aa:aa:aa:01", listOf("bb:bb:bb:bb:bb:02"))
        val sharedRight = radioEntry("right", "aa:aa:aa:aa:aa:01", listOf("cc:cc:cc:cc:cc:03"))
        val wider = radioEntry("wider", "aa:aa:aa:aa:aa:01", listOf("bb:bb:bb:bb:bb:02", "cc:cc:cc:cc:cc:03"))
        val kept = foldVenueEntry(listOf(sharedLeft, sharedRight), wider, 0.3)
        assertEquals(3, kept.entries.size)
        assertEquals(venueMatchKey(sharedLeft), venueMatchKey(kept.entries[0]))
        assertEquals(venueMatchKey(sharedRight), venueMatchKey(kept.entries[1]))
    }

    @Test
    fun aSurveyedPinIsNotReplacedByAnEstimateAndAFarOrOtherFloorPinStays() {
        val pin = radioEntry("pin", "aa:aa:aa:aa:aa:01").copy(kind = "surveyed", x = 0.0, sigmaH = 1.0, nfc = "04:aa", name = "Door")
        val estimate = radioEntry("est", "bb:bb:bb:bb:bb:02").copy(kind = "estimated", x = 0.2, sigmaH = 0.2)
        val incoming = radioEntry("new", "aa:aa:aa:aa:aa:01", listOf("bb:bb:bb:bb:bb:02")).copy(kind = "estimated", x = 0.1, sigmaH = 0.3)
        val folded = foldVenueEntry(listOf(pin, estimate), incoming, 0.3, 4L)
        val keptPin = folded.entries.single { it.id == "pin" }
        assertTrue(keptPin.supersededBy.isEmpty())
        assertEquals("Door", keptPin.name)
        assertEquals("04:aa", keptPin.nfc)
        val left = radioEntry("left", "aa:aa:aa:aa:aa:01").copy(x = 0.0)
        val right = radioEntry("right", "bb:bb:bb:bb:bb:02").copy(x = PIN_AGREE_M + 0.1)
        val join = radioEntry("join", "aa:aa:aa:aa:aa:01", listOf("bb:bb:bb:bb:bb:02"))
        val apart = foldVenueEntry(listOf(left, right), join, 0.3, 4L)
        assertTrue(apart.entries.filter { it.id == "left" || it.id == "right" }.all { it.supersededBy.isEmpty() })
        val upstairs = right.copy(id = "up", mapId = "M", x = 0.0)
        val floors = foldVenueEntry(listOf(left, upstairs), join.copy(mapId = "L"), 0.3, 4L)
        assertTrue(floors.entries.single { it.id == "up" }.supersededBy.isEmpty())
        val close = right.copy(x = 1.0)
        val joined = foldVenueEntry(listOf(left, close), join.copy(timeMs = 8L), 0.3, 9L)
        val dropped = joined.entries.single { it.supersededBy.isNotEmpty() }
        assertEquals("right", dropped.id)
        assertEquals("left", dropped.supersededBy)
        assertEquals(8L, dropped.supersededMs)
    }

    @Test
    fun rowsOnOppositeSidesOfTheKeeperAreNotBothJoined() {
        val keeper = radioEntry("keep", "aa:aa:aa:aa:aa:01").copy(x = 0.0, y = 0.0, sigmaH = 0.2)
        val left = radioEntry("left", "bb:bb:bb:bb:bb:02").copy(x = -1.5, y = 0.0, sigmaH = 1.0)
        val right = radioEntry("right", "cc:cc:cc:cc:cc:03").copy(x = 1.5, y = 0.0, sigmaH = 1.0)
        val incoming = radioEntry(
            "join",
            "aa:aa:aa:aa:aa:01",
            listOf("bb:bb:bb:bb:bb:02", "cc:cc:cc:cc:cc:03"),
        ).copy(x = 0.0, y = 0.0)
        val folded = foldVenueEntry(listOf(keeper, left, right), incoming, 0.3, 4L)
        val leftRow = folded.entries.single { it.id == "left" }
        val rightRow = folded.entries.single { it.id == "right" }
        assertTrue(leftRow.supersededBy.isEmpty() || rightRow.supersededBy.isEmpty())
        val nearLeft = left.copy(id = "near-left", x = -0.5)
        val nearRight = right.copy(id = "near-right", x = 0.5)
        val close = foldVenueEntry(listOf(keeper, nearLeft, nearRight), incoming, 0.3, 4L)
        assertEquals("keep", close.entries.single { it.id == "near-left" }.supersededBy)
        assertEquals("keep", close.entries.single { it.id == "near-right" }.supersededBy)
    }

    @Test
    fun saveKeepsARadioTheDisplayFilterWouldHide() {
        val host = "aa:aa:aa:aa:aa:01"
        val named = "bb:bb:bb:bb:bb:02"
        val lines = listOf(
            scan(1, 0.0, obs(host, -40, 2412, ssid = "lobby", rnr = listOf(rnr(named, colocated = true))), obs(named, -42, 5180, ssid = "lobby")),
            scan(2, 1.0, obs(host, -40, 2412, ssid = "lobby")).copy(type = "mark", bssids = null, markBssid = host),
        )
        val picture = drawLevel(lines, "L", MapQuery(ShowMode.STRONGEST))
        val hidden = MapQuery(
            mode = ShowMode.ALL,
            ssids = setOf("nope"),
            apBssids = setOf("ff:ff:ff:ff:ff:ff"),
            bands = setOf("6"),
            channels = setOf(11),
            fromUtcMs = 9_000_000L,
        )
        val built = buildVenue(lines, "L", hidden, listOf("lobby"), picture, 15.0, drawn = { 0.0 to 0.0 })
        val radios = built.map.entries.filter { it.bssid.isNotEmpty() }
        assertEquals(1, radios.size)
        assertEquals(host, radios[0].bssid)
        assertTrue(radios[0].members.contains(named))
    }

    @Test
    fun macPrefixIgnoresTheLocalBit() {
        assertTrue(macLooksShared("02:11:22:33:44:01", "00:11:22:33:44:99"))
        assertTrue(macLooksShared("aa:aa:aa:aa:00:f0", "aa:aa:aa:aa:01:00"))
        assertFalse(macLooksShared("aa:aa:aa:aa:00:00", "aa:aa:aa:aa:01:20"))
        assertFalse(macLooksShared("aa:aa:aa:aa:aa:01", "11:22:33:44:55:66"))
    }

    @Test
    fun aGuessIsItsOwnRowAndNeedsPlacedSpots() {
        val ready = correlated(20, 2.0)
        val catalog = apCatalog(ready, emptySet(), emptySet(), 1.0)
        assertEquals(2, catalog.firms.size)
        assertEquals(1, catalog.guesses.size)
        assertTrue(catalog.guesses[0].ready)
        val picked = WalkFilter(aps = setOf(catalog.guesses[0].id)).toMapQuery(emptySet(), emptySet(), null, ready, 1.0)
        assertTrue(picked.apBssids.contains("aa:aa:aa:aa:aa:01"))
        assertTrue(picked.apBssids.contains("aa:aa:aa:aa:aa:10"))
        val firmOnly = WalkFilter(aps = setOf(firmPickId(catalog.firms[0].key))).toMapQuery(emptySet(), emptySet(), null, ready, 1.0)
        assertFalse(firmOnly.apBssids.containsAll(catalog.guesses[0].macs))
        val short = apCatalog(correlated(5, 2.0), emptySet(), emptySet(), 1.0)
        assertEquals(1, short.guesses.size)
        assertFalse(short.guesses[0].ready)
        val unplaced = apCatalog(correlated(20, 2.0, placed = false), emptySet(), emptySet(), 1.0)
        assertTrue(unplaced.guesses.isEmpty())
        val stranger = apCatalog(correlated(20, 2.0, other = "11:22:33:44:55:66"), emptySet(), emptySet(), 1.0)
        assertTrue(stranger.guesses.isEmpty())
        val lines = correlated(20, 2.0)
        val guessId = apCatalog(lines, emptySet(), emptySet(), 1.0).guesses[0].id
        val close = WalkFilter(aps = setOf(guessId)).toMapQuery(emptySet(), emptySet(), null, lines, 1.0)
        assertTrue(close.apBssids.contains("aa:aa:aa:aa:aa:01"))
        val wide = WalkFilter(aps = setOf(guessId)).toMapQuery(emptySet(), emptySet(), null, lines, 100.0)
        assertEquals(setOf("\u0000"), wide.apBssids)
        val hidden = WalkFilter(aps = setOf(guessId)).toMapQuery(setOf("lobby"), emptySet(), null, lines, 1.0)
        assertEquals(setOf("\u0000"), hidden.apBssids)
        val piled = apCatalog(correlated(20, 0.0), emptySet(), emptySet(), 0.0)
        assertFalse(piled.guesses.any { it.ready })
        val separated = apCatalog(correlated(20, 2.0), emptySet(), emptySet(), 0.0)
        assertTrue(separated.guesses.any { it.ready })
        val named = correlated(20, 2.0, other = "11:22:33:44:55:66", apName = "Lobby")
        val byName = apCatalog(named, emptySet(), emptySet(), 1.0)
        assertEquals(1, byName.guesses.size)
        assertTrue(byName.guesses[0].ready)
        val swinging = apCatalog(correlated(20, 2.0, swing = true), emptySet(), emptySet(), 1.0)
        assertTrue(swinging.guesses.isEmpty())
    }

    @Test
    fun contentionUsesEachPickedSsid() {
        val oneA = obs("aa:aa:aa:aa:aa:01", -40, 2412, "one")
        val oneB = obs("bb:bb:bb:bb:bb:02", -42, 2432, "one")
        val two = obs("cc:cc:cc:cc:cc:03", -41, 2412, "two")
        val lines = listOf(scan(1, 0.0, oneA, oneB, two))
        assertNotNull(contentionOf(lines, lines[0].bssids!!, -82, 10, ssids = setOf("one", "two")))
        assertNull(contentionOf(lines, listOf(oneA, two), -82, 10, ssids = setOf("one", "two")))
        assertNull(contentionOf(lines, lines[0].bssids!!, -82, 10, ssids = emptySet()))
        assertNotNull(contentionOf(lines, listOf(oneA, oneB), -82, 10, ssidFocus = "one"))
    }

    private fun correlated(
        count: Int,
        stepM: Double,
        placed: Boolean = true,
        other: String = "aa:aa:aa:aa:aa:10",
        apName: String? = null,
        swing: Boolean = false,
    ): List<RecordedLine> {
        val lines = ArrayList<RecordedLine>()
        for (i in 0 until count) {
            val extra = if (swing && i % 2 == 0) 20 else 0
            lines += scan(
                i + 1,
                if (placed) i * stepM else null,
                obs("aa:aa:aa:aa:aa:01", -40 - i, 2412, apName = apName),
                obs(other, -48 - i + extra, 5180, apName = apName),
            )
        }
        return lines
    }

    private fun rnr(bssid: String, colocated: Boolean = false, sameSsid: Boolean = false, ess: Boolean = false) =
        RnrNeighbor(bssid, null, 81, 1, colocated, sameSsid, ess)

    private fun radioEntry(id: String, bssid: String, members: List<String> = emptyList()) = VenueEntry(
        id = id,
        mapId = "L",
        x = 1.0,
        y = 2.0,
        sigmaH = 1.0,
        kind = "measured",
        bssid = bssid,
        members = members,
    )

    private fun obs(
        bssid: String,
        rssi: Int,
        freq: Int,
        ssid: String? = "lobby",
        rnr: List<RnrNeighbor>? = null,
        mbssid: List<MbssidProfile>? = null,
        mld: String? = null,
        apName: String? = null,
    ) = BssidObs(
        bssid,
        rssi,
        freq,
        1L,
        ssid = ssid,
        channelWidth = "20",
        rnr = rnr,
        mbssid = mbssid,
        mld = mld,
        apName = apName,
    )

    private fun scan(seq: Int, x: Double?, vararg radios: BssidObs): RecordedLine {
        val steps = if (x == null) null else StepSample(seq.toLong(), null, 0.7, x, 0.0)
        return RecordedLine(
            seq = seq,
            type = "scan",
            device = "d",
            run = "r",
            level = "L",
            clocks = Clocks(1_000L + seq, 1_000L + seq),
            bssids = radios.toList(),
            location = if (steps == null) null else LocationSnapshot(steps = steps, goodSource = "steps", stepDriftM = 0.0),
        )
    }
}
