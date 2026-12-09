package com.davidlang.wifimapper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class RadioTest {
    @Test
    fun freshWindowDropsStaleTimestamps() {
        assertTrue(freshScanTimestamp(100L, 100L, 200L))
        assertTrue(freshScanTimestamp(200L, 100L, 200L))
        assertFalse(freshScanTimestamp(99L, 100L, 200L))
        assertFalse(freshScanTimestamp(201L, 100L, 200L))
        assertFalse(freshScanTimestamp(0L, 100L, 200L))
        assertTrue(freshScanTimestamp(0L, 0L, 10L))
    }

    @Test
    fun oneMbssidBeaconIsOneRange() {
        val members = listOf(
            RadioMember("aa", 5180, listOf("bb"), true),
            RadioMember("bb", 5180, emptyList(), true),
            RadioMember("cc", 2412, emptyList(), true),
            RadioMember("dd", 5180, emptyList(), true),
        )
        val plan = planRadioRanges(members, emptySet(), paused = false)
        val ranged = plan.filter { it.action == RadioAction.RANGE }.map { it.bssid }
        assertEquals(listOf("aa", "cc", "dd"), ranged)
        val via = plan.first { it.bssid == "bb" }
        assertEquals(RadioAction.VIA, via.action)
        assertEquals("aa", via.viaBssid)
    }

    @Test
    fun stoppedMemberDefersAndOtherBandStays() {
        val members = listOf(
            RadioMember("aa", 5180, listOf("bb"), true),
            RadioMember("bb", 5180, emptyList(), true),
            RadioMember("ee", 5955, emptyList(), true),
        )
        val plan = planRadioRanges(members, setOf("AA"), paused = false)
        assertEquals(RadioAction.STOPPED, plan.first { it.bssid == "aa" }.action)
        assertEquals(RadioAction.RANGE, plan.first { it.bssid == "bb" }.action)
        assertEquals(RadioAction.RANGE, plan.first { it.bssid == "ee" }.action)
    }

    @Test
    fun pausedCapableRowsAreNotAvailableAndStoppedWins() {
        val members = listOf(
            RadioMember("aa", 2412, emptyList(), true),
            RadioMember("bb", 2412, emptyList(), true),
        )
        val plan = planRadioRanges(members, setOf("bb"), paused = true)
        assertEquals(RadioAction.UNAVAILABLE, plan.first { it.bssid == "aa" }.action)
        assertEquals(RadioAction.STOPPED, plan.first { it.bssid == "bb" }.action)
    }

    @Test
    fun peerBusyRetriesOnceAndDoesNotSupportStops() {
        assertEquals(PeerRttDecision("busy", true, false), peerRttStatus(RTT_BUSY_TRY_LATER, 0))
        assertEquals(PeerRttDecision("busy", false, false), peerRttStatus(RTT_BUSY_TRY_LATER, 1))
        assertEquals(PeerRttDecision("fail", false, false), peerRttStatus(1, 0))
        assertEquals(PeerRttDecision("no_11mc", false, true), peerRttStatus(2, 0))
        assertEquals(200L, retryAfterMillis(200))
        assertEquals(200L, retryAfterMillis(200))
        assertEquals(1500L, retryAfterMillis(java.time.Duration.ofMillis(1500)))
        assertFalse(rttExceptionRetries(SecurityException()))
    }

    @Test
    fun noIrSkipsAndNoOutdoorStays() {
        val country = plan("country", "US", dfs = true, nonstandard = true)
        assertTrue(skipRanging(5935, country))
        assertFalse(skipRanging(5180, country))
        val outdoor = plan("country", "AD", dfs = true, nonstandard = false)
        assertFalse(skipRanging(5180, outdoor))
        assertTrue(skipRanging(5260, plan("country", "US", dfs = false, nonstandard = false)))
        assertFalse(skipRanging(5260, plan("country", "US", dfs = true, nonstandard = false)))
        assertTrue(skipRanging(5000, plan("country", "US", dfs = true, nonstandard = false)))
        assertFalse(skipRanging(5000, plan("country", "US", dfs = true, nonstandard = true)))
        assertFalse(skipRanging(5180, plan("country", "ZZ", dfs = true, nonstandard = false)))
        assertFalse(skipRanging(5935, plan("superset", "US", dfs = true, nonstandard = false)))
        assertTrue(Regdb.VERSION.startsWith("wireless-regdb-"))
    }

    @Test
    fun popupHasThreeGroups() {
        val groups = channelGroups("US", setOf(2412, 9999), useTable = true)
        assertTrue(groups.both.contains(2412))
        assertTrue(groups.deviceOnly.contains(9999))
        assertTrue(groups.tableOnly.contains(5180))
        assertFalse(groups.tableOnly.contains(2412))
        val superset = channelGroups("US", setOf(2412), useTable = false)
        assertEquals(listOf(2412), superset.deviceOnly)
        assertTrue(superset.both.isEmpty())
        assertTrue(superset.tableOnly.isEmpty())
        val text = channelGroupText(ChannelGroups(emptyList(), emptyList(), emptyList()))
        assertTrue(text.contains("none"))
    }

    @Test
    fun uwbDropAndBleAndGnssChoices() {
        assertFalse(uwbDropped(false, 2, 0L, 9_999L))
        assertTrue(uwbDropped(true, 0, 0L, 1L))
        assertTrue(uwbDropped(false, 3, 0L, 1L))
        assertTrue(uwbDropped(false, 0, 0L, 10_000L))
        assertEquals(15_000L, UWB_NO_RANGE_MS)
        assertFalse(uwbNoRange(0L, 14_999L))
        assertTrue(uwbNoRange(0L, 15_000L))
        assertFalse(uwbNoRange(1_000L, 15_999L))
        assertTrue(uwbNoRange(1_000L, 16_000L))
        assertEquals(0, uwbMissesAfterRound(2, heard = true))
        assertEquals(3, uwbMissesAfterRound(2, heard = false))
        assertFalse(uwbTakeController(probing = false, undecided = true, held = false, rankLower = false))
        assertTrue(uwbTakeController(probing = true, undecided = true, held = false, rankLower = false))
        assertFalse(uwbTakeController(probing = true, undecided = true, held = false, rankLower = true))
        assertFalse(uwbTakeController(probing = true, undecided = false, held = false, rankLower = false))
        assertFalse(uwbTakeController(probing = true, undecided = true, held = true, rankLower = false))
        assertTrue(uwbTakeAnswer(probing = true, undecided = true, held = false))
        assertFalse(uwbTakeAnswer(probing = false, undecided = true, held = false))
        assertFalse(uwbTakeAnswer(probing = true, undecided = false, held = false))
        assertFalse(uwbTakeAnswer(probing = true, undecided = true, held = true))
        assertTrue(uwbTakeControlee(undecided = true, held = false))
        assertFalse(uwbTakeControlee(undecided = false, held = false))
        assertFalse(uwbTakeControlee(undecided = true, held = true))
        assertFalse(bleScanPassive(36, 3_600_000))
        assertTrue(bleScanPassive(36, 3_600_001))
        assertFalse(bleScanPassive(35, 3_600_001))
        assertTrue(gnssFullTracking(31))
        assertFalse(gnssFullTracking(30))
        assertEquals(250L, WalkConstants.DWELL_MS)
        assertEquals(200L, WalkConstants.RTT_RETRY_MS)
        assertTrue(WalkConstants.UWB_TIMEOUT_MS != WalkConstants.RTT_TIMEOUT_MS)
    }

    @Test
    fun stockScanTakesTheClockBeforeStartScan() {
        val src = repoFile("app/src/main/kotlin/com/davidlang/wifimapper/Platform.kt").readText()
        val loop = src.substring(src.indexOf("private fun scanLoop"), src.indexOf("private fun finishAttempt"))
        val clock = loop.indexOf("elapsedRealtimeNanos")
        val scan = loop.indexOf("startScan()")
        assertTrue(clock in 0 until scan)
        assertFalse(loop.contains("addNetwork"))
        assertFalse(loop.contains("setSsid"))
        assertTrue(loop.contains("SCAN_HOW_PLATFORM"))
        assertFalse(loop.contains("labelChannelPlan"))
    }

    private fun plan(mode: String, country: String, dfs: Boolean, nonstandard: Boolean) = ChannelPlan(
        mode = mode,
        country = country,
        dfs = dfs,
        nonstandard = nonstandard,
        allowedMhz = setOf(2412),
        cellularIso = null,
        simIso = null,
        countryIe = null,
        countryIeCount = null,
        allowedText = "2412",
        localeIso = null,
    )

    private fun repoFile(name: String): File {
        var dir = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (true) {
            val candidate = File(dir, name)
            if (candidate.isFile) return candidate
            dir = dir.parentFile ?: return File(name)
        }
    }
}
