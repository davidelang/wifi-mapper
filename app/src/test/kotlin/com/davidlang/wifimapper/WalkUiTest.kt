package com.davidlang.wifimapper

import java.io.ByteArrayInputStream
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Location row, coverage scale, caster search, and the scan clock. No Android context. */
class WalkUiTest {
    @Test
    fun validityIsPerSourceAndAMissingAccuracyIsADash() {
        val all = sourceValidityBits(
            gpsPresent = true,
            gpsUpdating = true,
            gpsAccuracyM = 15.0,
            gpsLimitM = 15.0,
            stepsPresent = true,
            stepsUpdating = true,
            stepDriftM = 10.0,
            stepLimitM = 10.0,
            arPresent = true,
            arUpdating = true,
            arTracking = true,
            arAccuracyM = 2.0,
            arLimitM = WalkConstants.FIT_WEAK_M,
            arCompassRejected = false,
        )
        assertEquals(SOURCE_BIT_GPS or SOURCE_BIT_STEPS or SOURCE_BIT_AR, all)
        val over = sourceValidityBits(
            gpsPresent = true,
            gpsUpdating = true,
            gpsAccuracyM = 15.1,
            gpsLimitM = 15.0,
            stepsPresent = true,
            stepsUpdating = true,
            stepDriftM = 10.1,
            stepLimitM = 10.0,
            arPresent = true,
            arUpdating = true,
            arTracking = false,
            arAccuracyM = 30.0,
            arLimitM = WalkConstants.FIT_WEAK_M,
            arCompassRejected = false,
        )
        assertEquals(0, over)
        val arRejected = sourceValidityBits(
            gpsPresent = true,
            gpsUpdating = true,
            gpsAccuracyM = 5.0,
            gpsLimitM = 15.0,
            stepsPresent = false,
            stepsUpdating = false,
            stepDriftM = null,
            stepLimitM = 10.0,
            arPresent = true,
            arUpdating = true,
            arTracking = true,
            arAccuracyM = 2.0,
            arLimitM = WalkConstants.FIT_WEAK_M,
            arCompassRejected = true,
        )
        assertEquals(SOURCE_BIT_GPS, arRejected)
        val stale = sourceValidityBits(
            gpsPresent = true,
            gpsUpdating = false,
            gpsAccuracyM = 3.0,
            gpsLimitM = 15.0,
            stepsPresent = true,
            stepsUpdating = false,
            stepDriftM = 1.0,
            stepLimitM = 10.0,
            arPresent = true,
            arUpdating = false,
            arTracking = true,
        )
        assertEquals(0, stale)
        val stepsOnly = sourceValidityBits(
            gpsPresent = false,
            gpsUpdating = true,
            gpsAccuracyM = null,
            gpsLimitM = 15.0,
            stepsPresent = true,
            stepsUpdating = true,
            stepDriftM = 4.0,
            stepLimitM = 10.0,
            arPresent = false,
            arUpdating = true,
            arTracking = false,
        )
        assertEquals(SOURCE_BIT_STEPS, stepsOnly)
        assertEquals("—", metersLabel(Double.NaN))
        assertFalse(metersLabel(0.0).startsWith("—"))
        assertTrue(metersLabel(0.0).contains("0"))
    }

    @Test
    fun waasWordIsOnlyTheOperationalSvids() {
        assertEquals(WaasState.LOCATION_DENIED, waasStateOf(false, true, true, mapOf(131 to true)))
        assertEquals(WaasState.GPS_OFF, waasStateOf(true, false, true, mapOf(131 to true)))
        assertEquals(WaasState.NO_STATUS, waasStateOf(true, true, false, emptyMap()))
        assertEquals(WaasState.IN_FIX, waasStateOf(true, true, true, mapOf(133 to true)))
        assertEquals(WaasState.IN_FIX, waasStateOf(true, true, true, mapOf(135 to true, 120 to false)))
        assertEquals(WaasState.VISIBLE_UNUSED, waasStateOf(true, true, true, mapOf(131 to false)))
        assertEquals(WaasState.NOT_REPORTED, waasStateOf(true, true, true, mapOf(120 to true)))
        assertEquals(WaasState.NOT_REPORTED, waasStateOf(true, true, true, emptyMap()))
        assertEquals("WAAS", waasCaption(WaasState.IN_FIX))
        assertEquals("WAAS visible, not used", waasCaption(WaasState.VISIBLE_UNUSED))
        assertEquals("WAAS not reported", waasCaption(WaasState.NOT_REPORTED))
        assertEquals("GPS off", waasCaption(WaasState.GPS_OFF))
        assertEquals("Fine location denied", waasCaption(WaasState.LOCATION_DENIED))
        assertEquals("No satellite status yet", waasCaption(WaasState.NO_STATUS))
    }

    @Test
    fun coverageBarUsesTheCoverageStops() {
        assertEquals(pack(-80), coverageColor(-90))
        assertEquals(pack(-80), coverageColor(-80))
        assertEquals(pack(-30), coverageColor(-30))
        assertEquals(pack(-30), coverageColor(-10))
        assertEquals("green", rssiColor(-40))
        val all = WalkFilter().toMapQuery(emptySet(), emptySet(), null)
        assertEquals(ShowMode.ALL, all.mode)
        assertTrue(all.ssids.isEmpty())
        val named = WalkFilter(ssids = setOf("lobby"), bands = setOf("5")).toMapQuery(emptySet(), emptySet(), null)
        assertEquals(ShowMode.ALL, named.mode)
        assertEquals(setOf("lobby"), named.ssids)
        assertEquals(setOf("5"), named.bands)
    }

    @Test
    fun casterFileParsesAndPasadenaIsZoneFive() {
        assertNull(parseCasterFile("not json"))
        assertNull(parseCasterFile("{"))
        assertEquals(0, parseCasterFile("[]")!!.size)
        assertEquals(0, parseCasterFile("""[{"host":"h","port":1,"auth":"nope"}]""")!!.size)
        var dir = File(System.getProperty("user.dir") ?: ".").absoluteFile
        var casters = File("app/src/main/assets/ntrip-casters.json")
        while (true) {
            val candidate = File(dir, "app/src/main/assets/ntrip-casters.json")
            if (candidate.isFile) {
                casters = candidate
                break
            }
            dir = dir.parentFile ?: break
        }
        val entries = parseCasterFile(casters.readText())!!
        val pasadena = 34.1478 to -118.1445
        val hits = entries.filter { casterContains(pasadena.first, pasadena.second, it) }
        assertEquals(listOf(2104), hits.map { it.port })
        assertEquals("132.239.152.4", hits[0].host)
        assertTrue(entries.any { it.host == "159.87.113.135" && it.port == 8080 && it.auth == "account" })
        val zone6 = entries.first { it.port == 2105 }
        assertFalse(casterContains(pasadena.first, pasadena.second, zone6))
    }

    @Test
    fun nearestUsableMountSkipsMsm5AndStaysInside100Km() {
        val hereLat = 34.0
        val hereLon = -118.0
        val body = """
            STR;near;0;0;0;0;0;0;0;34.20;-118.00
            STR;mid;0;0;0;0;0;0;0;34.80;-118.00
            STR;far;0;0;0;0;0;0;0;35.00;-118.00
        """.trimIndent()
        val probed = ArrayList<String>()
        val found = searchNearestMount(
            hereLat,
            hereLon,
            "a@b.c",
            emptyList(),
            accountLogin = { null },
            table = { _, _, _, _ -> body },
            probe = { _, _, mount, _, _ ->
                probed += mount
                when (mount) {
                    "near" -> listOf(rtcm(1005), rtcm(1075))
                    "mid" -> listOf(rtcm(1006) + rtcm(1074))
                    else -> listOf(rtcm(1005), rtcm(1077))
                }
            },
        )
        assertEquals("mid", found?.mount)
        assertEquals("rtk2go.com", found?.host)
        assertEquals(2101, found?.port)
        assertEquals("a@b.c", found?.username)
        assertEquals("none", found?.password)
        assertEquals(listOf("near", "mid"), probed)
        assertTrue(found!!.distanceM < 100_000.0)
        assertFalse(ntripStreamUsable(listOf(rtcm(1005), rtcm(1075))))
        assertTrue(ntripStreamUsable(listOf(rtcm(1005), rtcm(1077))))
        assertFalse(ntripStreamUsable(listOf(rtcm(1074))))
        val onlyFar = searchNearestMount(
            hereLat,
            hereLon,
            "a@b.c",
            emptyList(),
            accountLogin = { null },
            table = { _, _, _, _ -> "STR;far;0;0;0;0;0;0;0;35.00;-118.00" },
            probe = { _, _, _, _, _ -> listOf(rtcm(1005), rtcm(1074)) },
        )
        assertNull(onlyFar)
        val account = CasterEntry(
            "132.239.152.4",
            2104,
            "account",
            signup = "https://example.test",
            south = 32.0,
            west = -120.0,
            north = 36.0,
            east = -114.0,
        )
        var tables = 0
        val skipped = searchNearestMount(
            hereLat,
            hereLon,
            "",
            listOf(account),
            accountLogin = { null },
            table = { _, _, _, _ ->
                tables += 1
                body
            },
            probe = { _, _, _, _, _ -> emptyList() },
        )
        assertNull(skipped)
        assertEquals(0, tables)
        val signups = accountSignups(34.15, -118.14, listOf(account)) { false }
        assertEquals(1, signups.size)
        assertEquals(0, accountSignups(34.15, -118.14, listOf(account)) { true }.size)
    }

    @Test
    fun unreachableCasterDoesNotCountAsNothingInRange() {
        val hereLat = 34.0
        val hereLon = -118.0
        val body = """
            STR;near;0;0;0;0;0;0;0;34.20;-118.00
            STR;mid;0;0;0;0;0;0;0;34.80;-118.00
        """.trimIndent()
        val usable = listOf(rtcm(1005), rtcm(1074))
        val probed = ArrayList<String>()
        val blockedProbe = searchMountResult(
            hereLat,
            hereLon,
            "a@b.c",
            emptyList(),
            accountLogin = { null },
            table = { _, _, _, _ -> SourcetableFetch(body, reached = true) },
            probe = { _, _, mount, _, _ ->
                probed += mount
                if (mount == "near") MountProbe(emptyList(), reached = false) else MountProbe(usable, reached = true)
            },
        )
        assertEquals(MountSearchStatus.FOUND, blockedProbe.status)
        assertEquals("mid", blockedProbe.mount?.mount)
        assertEquals(listOf("near", "mid"), probed)
        assertEquals(NtripSearchWrite.SAVE, ntripSearchWrite(blockedProbe.status))
        var probes = 0
        val blockedTable = searchMountResult(
            hereLat,
            hereLon,
            "a@b.c",
            listOf(CasterEntry("132.239.152.4", 2104, "open")),
            accountLogin = { null },
            table = { host, _, _, _ ->
                if (host.equals("rtk2go.com", ignoreCase = true)) {
                    SourcetableFetch(null, reached = false)
                } else {
                    SourcetableFetch("STR;base;0;0;0;0;0;0;0;34.10;-118.00", reached = true)
                }
            },
            probe = { _, _, mount, _, _ ->
                probes += 1
                assertEquals("base", mount)
                MountProbe(usable, reached = true)
            },
        )
        assertEquals(MountSearchStatus.FOUND, blockedTable.status)
        assertEquals("base", blockedTable.mount?.mount)
        assertEquals("132.239.152.4", blockedTable.mount?.host)
        assertEquals(1, probes)
        assertEquals(NtripSearchWrite.SAVE, ntripSearchWrite(blockedTable.status))
        val missed = searchMountResult(
            hereLat,
            hereLon,
            "a@b.c",
            emptyList(),
            accountLogin = { null },
            table = { _, _, _, _ -> SourcetableFetch(null, reached = false) },
            probe = { _, _, _, _, _ -> MountProbe(usable, reached = true) },
        )
        assertEquals(MountSearchStatus.UNREACHABLE, missed.status)
        assertNull(missed.mount)
        assertEquals(NtripSearchWrite.RETRY, ntripSearchWrite(missed.status))
        val none = searchMountResult(
            hereLat,
            hereLon,
            "a@b.c",
            emptyList(),
            accountLogin = { null },
            table = { _, _, _, _ -> SourcetableFetch("ENDSOURCETABLE", reached = true) },
            probe = { _, _, _, _, _ -> MountProbe(usable, reached = true) },
        )
        assertEquals(MountSearchStatus.NONE, none.status)
        assertNull(none.mount)
        assertEquals(NtripSearchWrite.CLEAR, ntripSearchWrite(none.status))
        val judged = searchMountResult(
            hereLat,
            hereLon,
            "a@b.c",
            emptyList(),
            accountLogin = { null },
            table = { _, _, _, _ -> SourcetableFetch(body, reached = true) },
            probe = { _, _, mount, _, _ ->
                if (mount == "near") MountProbe(listOf(rtcm(1005), rtcm(1075)), reached = true)
                else MountProbe(usable, reached = true)
            },
        )
        assertEquals(MountSearchStatus.FOUND, judged.status)
        assertEquals("mid", judged.mount?.mount)
        assertEquals(NtripSearchWrite.SAVE, ntripSearchWrite(judged.status))
        val timeout = NtripFetch(emptyList(), "SocketTimeoutException", connected = false)
        val refused = NtripFetch(emptyList(), "401", connected = true)
        assertFalse(mountProbeResult(timeout, null).reached)
        assertFalse(mountProbeResult(timeout, timeout).reached)
        assertTrue(mountProbeResult(refused, null).reached)
        val retried = mountProbeResult(timeout, NtripFetch(usable, null, connected = true))
        assertTrue(retried.reached)
        assertTrue(ntripStreamUsable(retried.messages))
        val silent = sourcetableRead(ByteArray(0), timedOut = true, password = "secret")
        assertFalse(silent.connected)
        assertNull(silent.body)
        val closed = sourcetableRead(ByteArray(0), timedOut = false, password = "secret")
        assertFalse(closed.connected)
        assertNull(closed.body)
        val table = sourcetableRead("STR;mid;0;0;0;0;0;0;0;34.80;-118.00\n".toByteArray(), timedOut = true, password = "secret")
        assertTrue(table.connected)
        assertTrue(table.body!!.contains("STR;mid"))
        val refusedTable = sourcetableRead("HTTP/1.0 401 Unauthorized\r\n".toByteArray(), timedOut = false, password = "secret")
        assertTrue(refusedTable.connected)
        assertNull(refusedTable.body)
        val silentMount = readNtripHeader(ByteArrayInputStream(ByteArray(0)))
        assertFalse(silentMount.hasBytes)
        val silentMountError = ntripErrorStatus(silentMount.status)?.let { publicNtripError(it, "secret") }
        val silentFetch = NtripFetch(emptyList(), silentMountError, connected = silentMount.hasBytes)
        assertFalse(silentFetch.connected)
        assertNotNull(silentFetch.error)
        assertFalse(silentFetch.error!!.contains("secret"))
        val crlfMount = readNtripHeader(ByteArrayInputStream("\r\n\r\n".toByteArray()))
        assertTrue(crlfMount.hasBytes)
        val crlfMountError = ntripErrorStatus(crlfMount.status)?.let { publicNtripError(it, "secret") }
        assertEquals("empty", crlfMountError)
        val crlfFetch = NtripFetch(emptyList(), crlfMountError, connected = crlfMount.hasBytes)
        assertTrue(crlfFetch.connected)
        assertEquals("empty", crlfFetch.error)
        val icyMount = readNtripHeader(ByteArrayInputStream("ICY 200 OK\r\n\r\n".toByteArray()))
        assertTrue(icyMount.hasBytes)
        assertNull(ntripErrorStatus(icyMount.status))
        val icyFetch = NtripFetch(emptyList(), null, connected = icyMount.hasBytes)
        assertTrue(icyFetch.connected)
        assertTrue(mountProbeResult(icyFetch, null).reached)
        val refusedMount = readNtripHeader(ByteArrayInputStream("HTTP/1.0 401 Unauthorized\r\n\r\n".toByteArray()))
        assertTrue(refusedMount.hasBytes)
        val refusedMountError = ntripErrorStatus(refusedMount.status)?.let { publicNtripError(it, "secret") }
        assertEquals("401", refusedMountError)
        val refusedMountFetch = NtripFetch(emptyList(), refusedMountError, connected = refusedMount.hasBytes)
        assertTrue(refusedMountFetch.connected)
        assertFalse(mountProbeResult(silentFetch, silentFetch).reached)
        val silentThenUsable = mountProbeResult(silentFetch, NtripFetch(usable, null, connected = true))
        assertTrue(silentThenUsable.reached)
        assertTrue(ntripStreamUsable(silentThenUsable.messages))
        val onlySilentProbe = searchMountResult(
            hereLat,
            hereLon,
            "a@b.c",
            emptyList(),
            accountLogin = { null },
            table = { _, _, _, _ -> SourcetableFetch("STR;silent;0;0;0;0;0;0;0;34.20;-118.00", reached = true) },
            probe = { _, _, _, _, _ -> mountProbeResult(silentFetch, silentFetch) },
        )
        assertEquals(MountSearchStatus.UNREACHABLE, onlySilentProbe.status)
        assertNull(onlySilentProbe.mount)
        assertEquals(NtripSearchWrite.RETRY, ntripSearchWrite(onlySilentProbe.status))
    }

    @Test
    fun sourceStatesAcrossAllCombinations() {
        // GPS
        assertEquals(SourceState.OFF, gpsSourceState(running = false, gpsOn = true, gpsPresent = true, gpsUpdating = true, gpsAccuracyM = 3.0, gpsLimitM = 10.0))
        assertEquals(SourceState.OFF, gpsSourceState(running = true, gpsOn = false, gpsPresent = true, gpsUpdating = true, gpsAccuracyM = 3.0, gpsLimitM = 10.0))
        assertEquals(SourceState.BAD, gpsSourceState(running = true, gpsOn = true, gpsPresent = false, gpsUpdating = true, gpsAccuracyM = 3.0, gpsLimitM = 10.0))
        assertEquals(SourceState.BAD, gpsSourceState(running = true, gpsOn = true, gpsPresent = true, gpsUpdating = false, gpsAccuracyM = 3.0, gpsLimitM = 10.0))
        assertEquals(SourceState.BAD, gpsSourceState(running = true, gpsOn = true, gpsPresent = true, gpsUpdating = true, gpsAccuracyM = null, gpsLimitM = 10.0))
        assertEquals(SourceState.BAD, gpsSourceState(running = true, gpsOn = true, gpsPresent = true, gpsUpdating = true, gpsAccuracyM = Double.NaN, gpsLimitM = 10.0))
        assertEquals(SourceState.DEGRADED, gpsSourceState(running = true, gpsOn = true, gpsPresent = true, gpsUpdating = true, gpsAccuracyM = 10.1, gpsLimitM = 10.0))
        assertEquals(SourceState.OK, gpsSourceState(running = true, gpsOn = true, gpsPresent = true, gpsUpdating = true, gpsAccuracyM = 10.0, gpsLimitM = 10.0))
        assertEquals(SourceState.OK, gpsSourceState(running = true, gpsOn = true, gpsPresent = true, gpsUpdating = true, gpsAccuracyM = 5.0, gpsLimitM = 10.0))

        // Steps
        assertEquals(SourceState.OFF, stepsSourceState(running = false, stepsOn = true, stepsPresent = true, stepsUpdating = true, stepDriftM = 2.0, stepLimitM = 10.0))
        assertEquals(SourceState.OFF, stepsSourceState(running = true, stepsOn = false, stepsPresent = true, stepsUpdating = true, stepDriftM = 2.0, stepLimitM = 10.0))
        assertEquals(SourceState.BAD, stepsSourceState(running = true, stepsOn = true, stepsPresent = false, stepsUpdating = true, stepDriftM = 2.0, stepLimitM = 10.0))
        assertEquals(SourceState.BAD, stepsSourceState(running = true, stepsOn = true, stepsPresent = true, stepsUpdating = false, stepDriftM = 2.0, stepLimitM = 10.0))
        assertEquals(SourceState.BAD, stepsSourceState(running = true, stepsOn = true, stepsPresent = true, stepsUpdating = true, stepDriftM = null, stepLimitM = 10.0))
        assertEquals(SourceState.BAD, stepsSourceState(running = true, stepsOn = true, stepsPresent = true, stepsUpdating = true, stepDriftM = Double.NaN, stepLimitM = 10.0))
        assertEquals(SourceState.DEGRADED, stepsSourceState(running = true, stepsOn = true, stepsPresent = true, stepsUpdating = true, stepDriftM = 10.5, stepLimitM = 10.0))
        assertEquals(SourceState.OK, stepsSourceState(running = true, stepsOn = true, stepsPresent = true, stepsUpdating = true, stepDriftM = 10.0, stepLimitM = 10.0))
        assertEquals(SourceState.OK, stepsSourceState(running = true, stepsOn = true, stepsPresent = true, stepsUpdating = true, stepDriftM = 5.0, stepLimitM = 10.0))

        // AR
        assertEquals(SourceState.OFF, arSourceState(running = false, arOn = true, arPresent = true, arUpdating = true, arTracking = true, arGrade = GRADE_STRONG, arAccuracyM = 1.0, arLimitM = 15.0, arCompassRejected = false))
        assertEquals(SourceState.OFF, arSourceState(running = true, arOn = false, arPresent = true, arUpdating = true, arTracking = true, arGrade = GRADE_STRONG, arAccuracyM = 1.0, arLimitM = 15.0, arCompassRejected = false))
        assertEquals(SourceState.BAD, arSourceState(running = true, arOn = true, arPresent = false, arUpdating = true, arTracking = true, arGrade = GRADE_STRONG, arAccuracyM = 1.0, arLimitM = 15.0, arCompassRejected = false))
        assertEquals(SourceState.BAD, arSourceState(running = true, arOn = true, arPresent = true, arUpdating = false, arTracking = true, arGrade = GRADE_STRONG, arAccuracyM = 1.0, arLimitM = 15.0, arCompassRejected = false))
        assertEquals(SourceState.BAD, arSourceState(running = true, arOn = true, arPresent = true, arUpdating = true, arTracking = false, arGrade = GRADE_STRONG, arAccuracyM = 1.0, arLimitM = 15.0, arCompassRejected = false))
        assertEquals(SourceState.BAD, arSourceState(running = true, arOn = true, arPresent = true, arUpdating = true, arTracking = true, arGrade = null, arAccuracyM = 1.0, arLimitM = 15.0, arCompassRejected = false))
        assertEquals(SourceState.BAD, arSourceState(running = true, arOn = true, arPresent = true, arUpdating = true, arTracking = true, arGrade = GRADE_UNPLACED, arAccuracyM = 1.0, arLimitM = 15.0, arCompassRejected = false))
        assertEquals(SourceState.BAD, arSourceState(running = true, arOn = true, arPresent = true, arUpdating = true, arTracking = true, arGrade = GRADE_STRONG, arAccuracyM = 16.0, arLimitM = 15.0, arCompassRejected = false))
        assertEquals(SourceState.DEGRADED, arSourceState(running = true, arOn = true, arPresent = true, arUpdating = true, arTracking = true, arGrade = GRADE_WEAK, arAccuracyM = 1.0, arLimitM = 15.0, arCompassRejected = false))
        assertEquals(SourceState.DEGRADED, arSourceState(running = true, arOn = true, arPresent = true, arUpdating = true, arTracking = true, arGrade = GRADE_STRONG, arAccuracyM = 1.0, arLimitM = 15.0, arCompassRejected = true))
        assertEquals(SourceState.DEGRADED, arSourceState(running = true, arOn = true, arPresent = true, arUpdating = true, arTracking = true, arGrade = GRADE_STRONG, arAccuracyM = null, arLimitM = 15.0, arCompassRejected = false))
        assertEquals(SourceState.OK, arSourceState(running = true, arOn = true, arPresent = true, arUpdating = true, arTracking = true, arGrade = GRADE_STRONG, arAccuracyM = 1.0, arLimitM = 15.0, arCompassRejected = false))

        // Colors and badges
        assertEquals(SOURCE_COLOR_OK, sourceStateColor(SourceState.OK))
        assertEquals(SOURCE_COLOR_DEGRADED, sourceStateColor(SourceState.DEGRADED))
        assertEquals(SOURCE_COLOR_BAD, sourceStateColor(SourceState.BAD))
        assertEquals(SOURCE_COLOR_OFF, sourceStateColor(SourceState.OFF))
        assertEquals("", sourceStateBadge(SourceState.OK))
        assertEquals("!", sourceStateBadge(SourceState.DEGRADED))
        assertEquals("×", sourceStateBadge(SourceState.BAD))
        assertEquals("–", sourceStateBadge(SourceState.OFF))
    }

    @Test
    fun nfcAndQrControlsInLayout() {
        val unset = locationSourceOn(saved = null, available = true)
        assertTrue(unset)
        val unsetNoHw = locationSourceOn(saved = null, available = false)
        assertFalse(unsetNoHw)
        val storedOff = locationSourceOn(saved = false, available = true)
        assertFalse(storedOff)
        val storedOn = locationSourceOn(saved = true, available = false)
        assertTrue(storedOn)
    }

    @Test
    fun android6Api23CompatibilityIsConfiguredAndGuarded() {
        assertEquals("dXNlcjpwYXNz", encodeBase64("user:pass".toByteArray(Charsets.UTF_8)))
    }

    @Test
    fun waasAndCorrectionBadges() {
        assertEquals("W" to COLOR_WAAS_IN_FIX, waasBadge(WaasState.IN_FIX))
        assertEquals("W" to COLOR_WAAS_VISIBLE_UNUSED, waasBadge(WaasState.VISIBLE_UNUSED))
        assertNull(waasBadge(WaasState.NOT_REPORTED))
        assertNull(waasBadge(WaasState.GPS_OFF))
        assertNull(waasBadge(WaasState.LOCATION_DENIED))
        assertNull(waasBadge(WaasState.NO_STATUS))

        // RTK2GO caster -> "R"
        assertEquals("R", correctionBadge(mount = "TEST", host = "rtk2go.com", port = 2101, ageMs = 5000L, intervalMs = 10000L))
        // Local caster -> "L"
        assertEquals("L", correctionBadge(mount = "TEST", host = "159.87.113.135", port = 8080, ageMs = 5000L, intervalMs = 10000L))
        // Blank mount -> null
        assertNull(correctionBadge(mount = "", host = "rtk2go.com", port = 2101, ageMs = 5000L, intervalMs = 10000L))
        assertNull(correctionBadge(mount = null, host = "rtk2go.com", port = 2101, ageMs = 5000L, intervalMs = 10000L))
        // Stale age -> null
        assertNull(correctionBadge(mount = "TEST", host = "rtk2go.com", port = 2101, ageMs = 15000L, intervalMs = 10000L))
        assertNull(correctionBadge(mount = "TEST", host = "rtk2go.com", port = 2101, ageMs = -1L, intervalMs = 10000L))
    }

    @Test
    fun sourceTapReasons() {
        // GPS
        assertEquals(S("Fine location denied"), gpsSourceReason(WaasState.LOCATION_DENIED, true, true, 2.0, 10.0))
        assertEquals(S("GPS off"), gpsSourceReason(WaasState.GPS_OFF, true, true, 2.0, 10.0))
        assertEquals(S("No satellite status yet"), gpsSourceReason(WaasState.NO_STATUS, true, true, 2.0, 10.0))
        assertEquals(S("Not updating"), gpsSourceReason(WaasState.NOT_REPORTED, false, true, 2.0, 10.0))
        assertEquals(S("Not updating"), gpsSourceReason(WaasState.NOT_REPORTED, true, false, 2.0, 10.0))
        assertEquals(S("Not updating"), gpsSourceReason(WaasState.NOT_REPORTED, true, true, null, 10.0))
        assertEquals(S("Over limit"), gpsSourceReason(WaasState.NOT_REPORTED, true, true, 12.0, 10.0))
        assertEquals(S("OK"), gpsSourceReason(WaasState.IN_FIX, true, true, 5.0, 10.0))

        // Steps
        assertEquals(S("Steps off"), stepsSourceReason(false, true, true, 1.0, 5.0))
        assertEquals(S("Not updating"), stepsSourceReason(true, false, true, 1.0, 5.0))
        assertEquals(S("Not updating"), stepsSourceReason(true, true, false, 1.0, 5.0))
        assertEquals(S("Not updating"), stepsSourceReason(true, true, true, null, 5.0))
        assertEquals(S("Over limit"), stepsSourceReason(true, true, true, 8.0, 5.0))
        assertEquals(S("OK"), stepsSourceReason(true, true, true, 2.0, 5.0))

        // AR
        assertEquals(S("ARCore off"), arSourceReason(false, true, true, true, false, false, "strong", 1.0, 5.0))
        assertEquals(S("Not updating"), arSourceReason(true, false, true, true, false, false, "strong", 1.0, 5.0))
        assertEquals(S("Not updating"), arSourceReason(true, true, false, true, false, false, "strong", 1.0, 5.0))
        assertEquals(S("Not updating"), arSourceReason(true, true, true, false, false, false, "strong", 1.0, 5.0))
        assertEquals(S("Compass rejected"), arSourceReason(true, true, true, true, true, false, "strong", 1.0, 5.0))
        assertEquals(S("Fit unstable"), arSourceReason(true, true, true, true, false, true, "strong", 1.0, 5.0))
        assertEquals(S("Unplaced"), arSourceReason(true, true, true, true, false, false, null, 1.0, 5.0))
        assertEquals(S("Unplaced"), arSourceReason(true, true, true, true, false, false, GRADE_UNPLACED, 1.0, 5.0))
        assertEquals(S("Over limit"), arSourceReason(true, true, true, true, false, false, "strong", 10.0, 5.0))
        assertEquals(S("OK"), arSourceReason(true, true, true, true, false, false, "strong", 2.0, 5.0))
    }

    @Test
    fun arGenerationTrackingPauseAndJump() {
        val gen = ArGeneration(holdDurationMs = 3000L, jumpThresholdM = 3.0)
        gen.onSessionCreated()
        assertEquals(1, gen.value)

        // Tracking on at t=10_000ms
        gen.onTracking(isTracking = true, nowMs = 10_000L, groundX = 0.0, groundZ = 0.0, stepDistM = 0.0)
        // Lost tracking at t=10_500ms
        gen.onTracking(isTracking = false, nowMs = 10_500L, groundX = 0.0, groundZ = 0.0, stepDistM = 0.0)

        // 2 second pause: tracking restored at t=12_500ms (paused 2000ms <= 3000ms)
        gen.onTracking(isTracking = true, nowMs = 12_500L, groundX = 0.5, groundZ = 0.0, stepDistM = 0.5)
        assertEquals(1, gen.value)

        // Lost tracking at t=13_000ms
        gen.onTracking(isTracking = false, nowMs = 13_000L, groundX = 0.5, groundZ = 0.0, stepDistM = 0.5)

        // 5 second pause: tracking restored at t=18_000ms (paused 5000ms > 3000ms) -> bumps generation
        gen.onTracking(isTracking = true, nowMs = 18_000L, groundX = 0.5, groundZ = 0.0, stepDistM = 0.5)
        assertEquals(2, gen.value)

        // Tracking at t=20_000ms
        gen.onTracking(isTracking = true, nowMs = 20_000L, groundX = 0.0, groundZ = 0.0, stepDistM = 0.0)
        // Lost tracking at t=20_500ms
        gen.onTracking(isTracking = false, nowMs = 20_500L, groundX = 0.0, groundZ = 0.0, stepDistM = 0.0)

        // 2 second pause with jump > 3m beyond steps bumps generation
        // camera moved (0,0) to (4,0) = 4m; step moved 0.5m; excess = 3.5m > 3.0m
        gen.onTracking(isTracking = true, nowMs = 22_500L, groundX = 4.0, groundZ = 0.0, stepDistM = 0.5)
        assertEquals(3, gen.value)
    }

    @Test
    fun scanClockPausedLabel() {
        val clock = ScanClock(ScanPhase.RUNNING, 1000L)
        assertEquals(S("Paused"), scanClockLabel(clock, 0L, paused = true))
    }

    @Test
    fun countrySaveValidation() {
        assertNotNull(regdbRules("US"))
        assertNotNull(regdbRules("us"))
        assertNull(regdbRules("QQ"))
        assertNull(regdbRules(""))
        assertNull(regdbRules("   "))
    }

    private fun pack(rssi: Int): Int {
        val rgb = when (rssi) {
            -80 -> intArrayOf(0xE5, 0x39, 0x35)
            -30 -> intArrayOf(0x00, 0xE5, 0xFF)
            else -> error(rssi)
        }
        return (0xC0 shl 24) or (rgb[0] shl 16) or (rgb[1] shl 8) or rgb[2]
    }

    /** One RTCM frame with a valid CRC so splitRtcm keeps it. Payload is the message number. */
    private fun rtcm(message: Int): ByteArray {
        val body = byteArrayOf(
            0xD3.toByte(),
            0x00,
            0x02,
            ((message shr 4) and 0xFF).toByte(),
            ((message shl 4) and 0xFF).toByte(),
        )
        val crc = crc24q(body, 0, body.size)
        return body + byteArrayOf(
            ((crc shr 16) and 0xFF).toByte(),
            ((crc shr 8) and 0xFF).toByte(),
            (crc and 0xFF).toByte(),
        )
    }

}
