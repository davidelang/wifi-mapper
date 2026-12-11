package com.davidlang.wifimapper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot
import java.io.File
import kotlin.math.cos
import kotlin.math.sin

class GnssCorrectionTest {
    @Test
    fun aSecondEpochInsideTheSameSecondWritesOneLine() {
        val gate = GnssSecondGate()
        val first = epoch(1)
        val second = epoch(2)
        val third = epoch(3)
        assertNull(gate.offer(first, 1_000L))
        assertNull(gate.offer(second, 1_500L))
        assertEquals(2, gate.offer(third, 2_000L)!!.timeNanos)
        assertNull(gate.offer(epoch(4), 2_400L))
        assertEquals(4, gate.due(3_000L)!!.timeNanos)
        assertNull(gate.due(3_200L))
    }

    @Test
    fun aMatchingCorrectionLengthensTheIntervalAndStaysAboveTheMinimum() {
        val schedule = NtripSchedule(180_000L, 60_000L)
        val same = NtripContent(1.0, 2.0, 3.0, mapOf(1 to 10.0))
        val other = same.copy(corrections = mapOf(2 to 10.0))
        assertEquals(180_000L, schedule.onSet(same))
        assertEquals(360_000L, schedule.onSet(same))
        assertEquals(180_000L, schedule.onSet(other))
        val floored = NtripSchedule(60_000L, 60_000L)
        assertEquals(60_000L, floored.onSet(same))
        assertEquals(60_000L, floored.onSet(other))
        assertEquals(60_000L, ntripWaitAfter(60_000L, matched = false, minMs = 60_000L))
        assertEquals(30L * 60L * 1000L, ntripWaitAfter(20L * 60L * 1000L, matched = true, minMs = 60_000L))
        assertEquals(120_000L, floored.onError())
        assertEquals(60_000L, ntripStartWait(30_000L, 60_000L))
    }

    @Test
    fun anEpochOnlyChangeLengthensTheWaitAndARealChangeShortensIt() {
        val station = frameOf("D300133ED02A03B9B6ACAD2E8A0300042E08F6C76101F632B5")
        val baseX = -2_700_000.1234
        val baseY = 4_300_000.5678
        val baseZ = 3_850_000.0001
        val toeS = 14_400
        val eph1 = rtcmFrame(gps1019(svid = 1, toeS = toeS, m0Semi = 0.2))
        val eph2 = rtcmFrame(gps1019(svid = 2, toeS = toeS, m0Semi = 0.55))
        val epochA = toeS * 1000
        val epochB = epochA + 180_000
        val decoded1 = gpsEphemerisOf(eph1)
        val decoded2 = gpsEphemerisOf(eph2)
        val rangeA1 = gpsClockedRangeM(decoded1, baseX, baseY, baseZ, epochA.toLong())
        val rangeB1 = gpsClockedRangeM(decoded1, baseX, baseY, baseZ, epochB.toLong())
        val rangeA2 = gpsClockedRangeM(decoded2, baseX, baseY, baseZ, epochA.toLong())
        val rangeB2 = gpsClockedRangeM(decoded2, baseX, baseY, baseZ, epochB.toLong())
        assertTrue(abs(rangeA1 - rangeB1) > 100.0)
        assertTrue(abs(rangeA2 - rangeB2) > 100.0)
        val bias1 = 4.0
        val bias2 = -2.5
        val common = 80.0
        val firstMsm = msm7Ranges(epochA, listOf(1 to rangeA1 + common + bias1, 2 to rangeA2 + common + bias2))
        val laterMsm = msm7Ranges(epochB, listOf(1 to rangeB1 + common + bias1, 2 to rangeB2 + common + bias2))
        val sameNumbers = msm7Ranges(epochB, listOf(1 to rangeA1 + common + bias1, 2 to rangeA2 + common + bias2))
        val extraClock = msm7Ranges(epochB, listOf(1 to rangeB1 + common + bias1 + 1_000.0, 2 to rangeB2 + common + bias2 + 1_000.0))
        val moved = msm7Ranges(epochB, listOf(1 to rangeB1 + common + bias1 + 0.05, 2 to rangeB2 + common + bias2))
        val first = listOf(station, eph1, eph2, rtcmFrame(firstMsm))
        val later = listOf(station, eph1, eph2, rtcmFrame(laterMsm))
        val unchangedRange = listOf(station, eph1, eph2, rtcmFrame(sameNumbers))
        val clocked = listOf(station, eph1, eph2, rtcmFrame(extraClock))
        val shifted = listOf(station, eph1, eph2, rtcmFrame(moved))
        val bare = listOf(station, rtcmFrame(firstMsm))
        assertFalse(bare[1].contentEquals(later[3]))
        assertTrue(ntripContent(first).matches(ntripContent(later)))
        assertTrue(ntripContent(first).matches(ntripContent(clocked)))
        assertFalse(ntripContent(first).matches(ntripContent(unchangedRange)))
        assertFalse(ntripContent(first).matches(ntripContent(shifted)))
        assertFalse(ntripContent(bare).matches(ntripContent(bare)))
        assertFalse(NtripContent(baseX, baseY, baseZ, emptyMap()).matches(NtripContent(baseX, baseY, baseZ, emptyMap())))
        val cache = GpsEphCache()
        val cachedFirst = ntripContent(first, cache)
        val fromCache = ntripContent(listOf(station, rtcmFrame(laterMsm)), cache)
        assertTrue(cachedFirst.matches(fromCache))
        val lateEpoch = epochA + 3 * 3_600_000
        val lateMsm = msm7Ranges(lateEpoch, listOf(1 to rangeA1, 2 to rangeA2))
        assertFalse(cachedFirst.matches(ntripContent(listOf(station, eph1, eph2, rtcmFrame(lateMsm)))))
        val schedule = NtripSchedule(180_000L, 60_000L)
        assertEquals(180_000L, schedule.onSet(ntripContent(first)))
        assertEquals(360_000L, schedule.onSet(ntripContent(later)))
        assertEquals(180_000L, schedule.onSet(ntripContent(shifted)))
        assertEquals(90_000L, schedule.onSet(ntripContent(unchangedRange)))
        val held = ntripContent(first)
        val near = held.copy(x = held.x!! + 0.005)
        val far = held.copy(x = held.x!! + 0.02)
        assertTrue(held.matches(near))
        assertFalse(held.matches(far))
        val id = held.corrections.keys.first()
        assertTrue(held.matches(held.copy(corrections = held.corrections + (id to held.corrections.getValue(id) + 0.005))))
        assertFalse(held.matches(held.copy(corrections = held.corrections + (id to held.corrections.getValue(id) + 0.02))))
        val stationSchedule = NtripSchedule(180_000L, 60_000L)
        assertEquals(180_000L, stationSchedule.onSet(held))
        assertEquals(360_000L, stationSchedule.onSet(near))
        assertEquals(180_000L, stationSchedule.onSet(far))
        val floored = NtripSchedule(60_000L, 60_000L)
        assertEquals(60_000L, floored.onSet(ntripContent(first)))
        assertEquals(120_000L, floored.onSet(ntripContent(later)))
        assertEquals(60_000L, floored.onSet(ntripContent(shifted)))
        val refused = NtripSchedule(180_000L, 60_000L)
        assertEquals(180_000L, refused.onSet(held))
        assertEquals(360_000L, refused.onSet(held))
        assertEquals(720_000L, refused.onError())
        assertEquals(60_000L, ntripWaitAfter(60_000L, matched = false, minMs = 60_000L))
        assertEquals(30L * 60L * 1000L, ntripWaitAfter(20L * 60L * 1000L, matched = true, minMs = 60_000L))
    }

    @Test
    fun correctionAgeIsReceiptMinusTheMessageEpoch() {
        val leap = 18
        val tow = 5_000L
        val received = 315964800000L + 604_800_000L + tow + 10_000L - leap * 1000L
        val age = rtcmAgeMs(received, tow, leap)
        assertEquals(10_000L, age)
        assertTrue(age != 0L)
        val msm = rtcmFrame(msm4(svid = 1, roughMs = 100, epochMs = tow.toInt()))
        assertEquals(tow, rtcmEpochTowMs(msm))
        assertEquals(age, rtcmStoredAgeMs(msm, received, leap))
        assertNull(rtcmStoredAgeMs(msm, received, null))
        val station = frameOf("D300133ED02A03B9B6ACAD2E8A0300042E08F6C76101F632B5")
        assertNull(rtcmEpochTowMs(station))
        assertNull(rtcmStoredAgeMs(station, received, leap))
        val wrapTow = 604_800_000L - 2_000L
        val wrapReceived = 315964800000L + 604_800_000L + 1_000L - leap * 1000L
        assertEquals(3_000L, rtcmAgeMs(wrapReceived, wrapTow, leap))
        val root = TestTemp.create("gnss-age")
        lateinit var recorder: WalkRecorder
        try {
        val runs = DirectoryRuns(File(root, "runs"))
        recorder = WalkRecorder(runs, LevelCatalog(File(root, "levels.json")), "device")
        val level = recorder.createLevel("Floor")
        recorder.start(level, RunInfo(gnssMeasurements = false), Clocks(1L, 1L))
        val password = "caster-secret"
        recorder.addRtcm(Clocks(received, 2L, leap), received, age, "aa", null, "gps")
        recorder.addRtcm(Clocks(received + 1_000L, 3L, leap), received + 1_000L, null, "bb", null, "none")
        recorder.recordedLines()
        val lines = runs.readLines(recorder.openRunId!!)
        val aged = lines.first { it.contains("\"payload_hex\":\"aa\"") }
        val plain = lines.first { it.contains("\"payload_hex\":\"bb\"") }
        assertTrue(aged.contains("\"type\":\"gnss\""))
        assertTrue(aged.contains("\"age_ms\":$age"))
        assertTrue(aged.contains("\"gga\":\"rounded\""))
        assertFalse(aged.contains("\"age_ms\":0"))
        assertFalse(plain.contains("age_ms"))
        assertTrue(plain.contains("\"gga\":\"none\""))
        assertFalse(aged.contains(password))
        assertFalse(plain.contains(password))
        assertTrue(lines.none { it.contains("\"type\":\"rtcm\"") || it.contains("\"type\":\"gps\"") })
        assertEquals(age, RecordedLine.parse(aged).rtcmAgeMs)
        assertEquals("rounded", RecordedLine.parse(aged).rtcmGga)
        assertNull(RecordedLine.parse(plain).rtcmAgeMs)
        assertEquals("none", RecordedLine.parse(plain).rtcmGga)
        recorder.addDifferential(
            Clocks(received + 2_000L, 4L, leap),
            Fix(lat = 1.0, lon = 2.0, accuracyM = 1.0, source = "differential"),
            LocationSnapshot(),
        )
        val gps = recorder.recordedLines().last { it.type == "gnss" }
        assertNull(gps.payloadHex)
        assertEquals("differential", gps.location!!.gps!!.source)
        } finally {
            if (::recorder.isInitialized) recorder.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun aCurrentFixSendsOneGgaAndNoFixSendsNone() {
        val utc = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC")).apply {
            clear()
            set(2024, java.util.Calendar.JUNE, 15, 12, 34, 56)
            set(java.util.Calendar.MILLISECOND, 780)
        }
        val fix = Fix(lat = 37.5, lon = -122.25, altitudeM = 12.5, timeMs = utc.timeInMillis)
        val sentence = ntripGga(fix)
        assertTrue(sentence != null)
        assertTrue(sentence!!.startsWith("\$GPGGA,123456.78,3730.0000,N,12212.0000,W,1,,,,,,,,"))
        assertFalse(sentence.contains("12.5"))
        val rounded = ntripGga(Fix(lat = 37.506, lon = -122.256, altitudeM = 40.0, timeMs = utc.timeInMillis))
        assertTrue(rounded!!.contains("3730.0000,N,12218.0000,W,1"))
        assertFalse(rounded.contains("40.0"))
        val star = sentence.lastIndexOf('*')
        val body = sentence.substring(1, star)
        var xor = 0
        for (ch in body) xor = xor xor ch.code
        assertEquals(java.lang.String.format(java.util.Locale.US, "%02X", xor), sentence.substring(star + 1))
        assertNull(ntripGga(null))
        assertNull(ntripGga(Fix(Double.NaN, 0.0, timeMs = utc.timeInMillis)))
        assertEquals("rounded", ntripGgaSource(sentence))
        assertEquals("none", ntripGgaSource(null))
        val password = "caster-secret"
        val sent = String(ntripRequest("MOUNT", "user", password, sentence), Charsets.US_ASCII)
        assertEquals(1, sent.split("\$GPGGA").size - 1)
        assertTrue(sent.contains(sentence))
        assertFalse(sent.contains(password))
        assertTrue(sent.contains("\r\n\r\n$sentence\r\n"))
        val quiet = String(ntripRequest("MOUNT", "user", password, null), Charsets.US_ASCII)
        assertFalse(quiet.contains("GPGGA"))
        assertFalse(quiet.contains(password))
    }

    @Test
    fun aLineThatContainsThePasswordIsRejected() {
        val password = "caster-secret"
        val leaked = """{"type":"rtcm","error":"$password"}"""
        assertFalse(walkAcceptsLine(leaked, password))
        val line = RecordedLine(
            seq = 1,
            type = "rtcm",
            device = "d",
            run = "r",
            level = "L",
            clocks = Clocks(1L, 1L),
            rtcmReceivedMs = 5L,
            rtcmError = "SocketTimeoutException",
        ).text()
        assertTrue(walkAcceptsLine(line, password))
        assertFalse(line.contains(password))
        assertEquals("error", publicNtripError(password, password))
        assertFalse(String(ntripRequest("MOUNT", "user", password), Charsets.US_ASCII).contains(password))
    }

    @Test
    fun roundedGgaFollowsTheMountAndARefusalDoesNotSendOne() {
        val ask = "STR;MOUNT;Name;RTCM 3;;2;GPS;net;US;37.00;-122.00;1;0;gen;none;N;N;9600;"
        val quiet = ask.replace(";1;0;gen", ";0;0;gen")
        assertEquals(1, mountNmeaFlag(ask, "MOUNT"))
        assertEquals(0, mountNmeaFlag(quiet, "MOUNT"))
        assertNull(mountNmeaFlag(ask, "OTHER"))
        val choice = NtripGgaChoice()
        choice.noteSourcetable(ask, "MOUNT")
        assertEquals(true, choice.send)
        val off = NtripGgaChoice()
        off.noteSourcetable(quiet, "MOUNT")
        assertEquals(false, off.send)
        val missing = NtripGgaChoice()
        missing.noteSourcetable(null, "MOUNT")
        missing.noteSourcetable("STR;OTHER;Name;RTCM 3;;2;GPS;net;US;0;0;1;0;gen;none;N;N;1;", "MOUNT")
        assertNull(missing.send)
        missing.noteProbe(refused = true, sawFrame = false, sentGga = false)
        assertNull(missing.send)
        missing.noteProbe(refused = false, sawFrame = true, sentGga = false)
        assertEquals(false, missing.send)
        val retry = NtripGgaChoice()
        retry.noteProbe(refused = false, sawFrame = false, sentGga = false)
        assertNull(retry.send)
        retry.noteProbe(refused = true, sawFrame = false, sentGga = true)
        assertNull(retry.send)
        retry.noteProbe(refused = false, sawFrame = true, sentGga = true)
        assertEquals(true, retry.send)
        val emptyRetry = NtripGgaChoice()
        emptyRetry.noteProbe(refused = false, sawFrame = false, sentGga = false)
        emptyRetry.noteProbe(refused = false, sawFrame = false, sentGga = true)
        assertEquals(false, emptyRetry.send)
        assertNull(sourcetableBody("HTTP/1.0 401 Unauthorized\r\n\r\n"))
        assertTrue(sourcetableBody("SOURCETABLE 200 OK\r\n\r\n$ask\r\nENDSOURCETABLE\r\n")!!.contains("STR;MOUNT;"))
    }

    @Test
    fun anUnparsablePayloadStoresRtcmAndWritesNoDifferentialFix() {
        val garbage = byteArrayOf(1, 2, 3, 4)
        val result = correctionResult(garbage, epoch(1), null, 0L, 180_000L)
        assertEquals(1, result.messages.size)
        assertNull(result.fix)
        val root = TestTemp.create("gnss-rtcm")
        lateinit var recorder: WalkRecorder
        try {
        val runs = DirectoryRuns(File(root, "runs"))
        recorder = WalkRecorder(runs, LevelCatalog(File(root, "levels.json")), "device")
        val level = recorder.createLevel("Floor")
        recorder.start(level, RunInfo(gnssMeasurements = false), Clocks(1L, 1L))
        recorder.addRtcm(Clocks(2L, 2L), 2L, 0L, "01020304", null)
        recorder.recordedLines()
        val lines = runs.readLines(recorder.openRunId!!)
        assertTrue(lines.any { it.contains("\"type\":\"gnss\"") && it.contains("01020304") })
        assertTrue(lines.none { it.contains("\"type\":\"gps\"") || it.contains("\"type\":\"rtcm\"") })
        val run = lines.first { it.contains("\"type\":\"run\"") }
        assertTrue(run.contains("\"gnss_measurements\":false"))
        assertFalse(run.contains("\"gnss\""))
        } finally {
            if (::recorder.isInitialized) recorder.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun crc24qMatchesTheAsciiCheckAndAKnownStationFrame() {
        val ascii = "123456789".toByteArray(Charsets.US_ASCII)
        assertEquals(0xCDE703, crc24q(ascii, 0, ascii.size))
        val known = frameOf("D300133ED02A03B9B6ACAD2E8A0300042E08F6C76101F632B5")
        val msm = rtcmFrame(msm4(svid = 1, roughMs = 100))
        val parsed = parseBaseCorrection(listOf(known, msm))
        assertEquals(-2_700_000.1234, parsed!!.x, 1e-4)
        assertEquals(4_300_000.5678, parsed.y, 1e-4)
        assertEquals(3_850_000.0001, parsed.z, 1e-4)
        assertEquals(100.0 * GnssMath.SPEED_OF_LIGHT_MPS * 0.001, parsed.ranges.getValue(1), 1e-3)
    }

    @Test
    fun msm7FinePseudorangeFollowsFourteenBitDf399() {
        val lightMs = GnssMath.SPEED_OF_LIGHT_MPS * 0.001
        val rows = listOf(
            Msm7Sat(1, 80, 0x5, 200, 0x2ABC, 1000),
            Msm7Sat(2, 81, 0x5, 300, 0x1555, -2000),
            Msm7Sat(3, 82, 0x5, 400, 0x0FF0, 3000),
            Msm7Sat(4, 83, 0x5, 500, 0x3111, -4000),
        )
        val parsed = parseBaseCorrection(
            listOf(
                frameOf("D300133ED02A03B9B6ACAD2E8A0300042E08F6C76101F632B5"),
                rtcmFrame(msm7(rows)),
            ),
        )
        assertTrue(parsed != null)
        val expected = LinkedHashMap<Int, Double>()
        for (row in rows) {
            val range = (row.roughMs + row.roughMod * Math.pow(2.0, -10.0)) * lightMs +
                row.fine * Math.pow(2.0, -29.0) * lightMs
            val skippedTen = (row.roughRate and 0xF).toLong() shl 16
            val shiftedFine = skippedTen or (row.fine.toLong() ushr 4 and 0xFFFF)
            val signed = if (shiftedFine and (1L shl 19) != 0L) shiftedFine - (1L shl 20) else shiftedFine
            val shifted = (row.roughMs + row.roughMod * Math.pow(2.0, -10.0)) * lightMs +
                signed * Math.pow(2.0, -29.0) * lightMs
            assertTrue(abs(shifted - range) > 1.0)
            expected[row.svid] = range
            assertEquals(range, parsed!!.ranges.getValue(row.svid), 1e-3)
        }
        val geo = ecefToGeodetic(parsed!!.x, parsed.y, parsed.z)
        val sights = listOf(0.0 to 45.0, 90.0 to 40.0, 180.0 to 35.0, 270.0 to 50.0)
        val sats = rows.mapIndexed { index, row ->
            GnssSat(
                svid = row.svid,
                signalDbhz = 40.0,
                pseudorangeM = expected.getValue(row.svid),
                pseudorangeRateMps = 0.0,
                receivedSvTimeNs = 1L,
                receivedSvTimeUncertaintyNs = 1L,
                state = 1,
                timeOffsetNs = 0.0,
                azimuthDeg = sights[index].first,
                elevationDeg = sights[index].second,
            )
        }
        val frames = listOf(
            frameOf("D300133ED02A03B9B6ACAD2E8A0300042E08F6C76101F632B5"),
            rtcmFrame(msm7(rows)),
        )
        val fix = solveCodeDifferential(
            frames.fold(ByteArray(0)) { acc, frame -> acc + frame },
            GnssFix(1L, null, null, mapOf("gps" to sats)),
            null,
            0L,
            180_000L,
        )
        assertTrue(fix != null)
        val north = (fix!!.lat - geo[0]) * 111_320.0
        val east = (fix.lon - geo[1]) * 111_320.0 * cos(Math.toRadians(geo[0]))
        assertTrue(hypot(north, east) < 5.0)
        assertEquals("differential", fix.source)
    }

    @Test
    fun codeDifferentialRecoversTheRoverAndGrowsWithAge() {
        val baseLat = 37.0
        val baseLon = -122.0
        val baseH = 10.0
        val base = geodeticToEcef(baseLat, baseLon, baseH)
        val userLat = baseLat + metersToDegrees(100.0)
        val user = geodeticToEcef(userLat, baseLon, baseH)
        val dx = user[0] - base[0]
        val dy = user[1] - base[1]
        val dz = user[2] - base[2]
        val sights = listOf(
            Triple(1, 0.0, 45.0),
            Triple(2, 90.0, 40.0),
            Triple(3, 180.0, 35.0),
            Triple(4, 270.0, 50.0),
            Triple(5, 45.0, 15.0),
        )
        val ranges = linkedMapOf<Int, Double>()
        val sats = ArrayList<GnssSat>()
        for ((id, az, el) in sights) {
            val los = unitEcef(baseLat, baseLon, az, el)
            val along = los[0] * dx + los[1] * dy + los[2] * dz
            val baseRange = 22_000_000.0
            ranges[id] = baseRange
            sats += GnssSat(
                svid = id,
                signalDbhz = 40.0,
                pseudorangeM = baseRange - along,
                pseudorangeRateMps = 0.0,
                receivedSvTimeNs = 1L,
                receivedSvTimeUncertaintyNs = 1L,
                state = 1,
                timeOffsetNs = 0.0,
                azimuthDeg = az,
                elevationDeg = el,
            )
        }
        val epoch = GnssFix(1L, null, null, mapOf("gps" to sats))
        val rtcm = rtcmFrame(station1005(base[0], base[1], base[2])) +
            rtcmFrame(msm7Ranges(0, ranges.map { it.key to it.value }))
        val fresh = solveCodeDifferential(rtcm, epoch, null, 0L, 180_000L)
        assertTrue(fresh != null)
        val north = (fresh!!.lat - userLat) * 111_320.0
        val east = (fresh.lon - baseLon) * 111_320.0 * cos(Math.toRadians(baseLat))
        assertTrue(kotlin.math.hypot(north, east) < 5.0)
        assertEquals("differential", fresh.source)
        assertNull(fresh.rtcmShiftEastM)
        assertNull(fresh.rtcmShiftNorthM)
        assertNull(fresh.rtcmShiftUpM)
        val approx = Fix(lat = baseLat, lon = baseLon, altitudeM = baseH, accuracyM = 5.0)
        val shifted = solveCodeDifferential(rtcm, epoch, approx, 0L, 180_000L)
        assertTrue(shifted != null)
        assertEquals(0.0, shifted!!.rtcmShiftEastM!!, 5.0)
        assertEquals(100.0, shifted.rtcmShiftNorthM!!, 5.0)
        assertEquals(0.0, shifted.rtcmShiftUpM!!, 5.0)
        val aged = solveCodeDifferential(rtcm, epoch, null, 200_000L, 200_000L)
        assertTrue(aged!!.accuracyM!! - fresh.accuracyM!! >= 1.0)
        assertNull(solveCodeDifferential(rtcm, epoch, null, 200_001L, 200_000L))
        val short = epoch.copy(byConstellation = mapOf("gps" to sats.take(3)))
        assertNull(solveCodeDifferential(rtcm, short, null, 0L, 180_000L))
    }

    private fun epoch(id: Long): GnssFix {
        return GnssFix(id, null, null, emptyMap())
    }

    private fun metersToDegrees(meters: Double): Double = meters / 111_320.0

    private fun unitEcef(latDeg: Double, lonDeg: Double, azDeg: Double, elDeg: Double): DoubleArray {
        val lat = Math.toRadians(latDeg)
        val lon = Math.toRadians(lonDeg)
        val az = Math.toRadians(azDeg)
        val el = Math.toRadians(elDeg)
        val east = cos(el) * sin(az)
        val north = cos(el) * cos(az)
        val up = sin(el)
        val sl = sin(lat)
        val cl = cos(lat)
        val so = sin(lon)
        val co = cos(lon)
        return doubleArrayOf(
            -so * east - sl * co * north + cl * co * up,
            co * east - sl * so * north + cl * so * up,
            cl * north + sl * up,
        )
    }

    private fun gpsEphemerisOf(frame: ByteArray): GpsEphemeris {
        val cache = GpsEphCache()
        ntripContent(listOf(frame), cache)
        val payload = frame.copyOfRange(3, frame.size - 3)
        val bits = TestBits(payload)
        val number = bits.u(12)
        check(number == 1019L)
        val svid = bits.u(6).toInt()
        return checkNotNull(cache.latest(svid))
    }

    private fun gps1019(svid: Int, toeS: Int, m0Semi: Double): ByteArray {
        val bits = BitWriter()
        bits.u(12, 1019)
        bits.u(6, svid.toLong())
        bits.u(10, 0)
        bits.u(4, 0)
        bits.u(2, 0)
        bits.s(14, 0)
        bits.u(8, 0)
        bits.u(16, (toeS / 16).toLong())
        bits.s(8, 0)
        bits.s(16, 0)
        bits.s(22, 0)
        bits.u(10, 0)
        bits.s(16, 0)
        bits.s(16, 0)
        bits.s(32, scaleSigned(m0Semi, 31))
        bits.s(16, 0)
        bits.u(32, scaleUnsigned(0.012, 33))
        bits.s(16, 0)
        bits.u(32, scaleUnsigned(5153.655, 19))
        bits.u(16, (toeS / 16).toLong())
        bits.s(16, 0)
        bits.s(32, 0)
        bits.s(16, 0)
        bits.s(32, scaleSigned(55.0 / 180.0, 31))
        bits.s(16, 0)
        bits.s(32, 0)
        bits.s(24, 0)
        bits.s(8, 0)
        bits.u(6, 0)
        bits.u(1, 0)
        bits.u(1, 0)
        return bits.bytes()
    }

    private fun scaleSigned(semicircles: Double, bits: Int): Long {
        val raw = kotlin.math.round(semicircles * Math.pow(2.0, bits.toDouble()))
        return raw.toLong()
    }

    private fun scaleUnsigned(value: Double, bits: Int): Long {
        return kotlin.math.round(value * Math.pow(2.0, bits.toDouble())).toLong()
    }

    private fun msm7Ranges(epochMs: Int, ranges: List<Pair<Int, Double>>): ByteArray {
        val lightMs = GnssMath.SPEED_OF_LIGHT_MPS * 0.001
        val rows = ranges.map { (svid, range) ->
            val msFloat = range / lightMs
            var ms = kotlin.math.floor(msFloat).toInt()
            var frac = msFloat - ms
            var mod = kotlin.math.floor(frac * 1024.0).toInt()
            frac -= mod / 1024.0
            var fine = kotlin.math.round(frac / Math.pow(2.0, -29.0)).toInt()
            if (fine > 524287) {
                mod += 1
                fine = 0
            }
            if (mod > 1023) {
                mod = 0
                ms += 1
            }
            Msm7Sat(svid, ms, 0, mod, 0, fine)
        }
        return msm7(rows, epochMs)
    }

    private class TestBits(private val data: ByteArray) {
        private var at = 0

        fun u(n: Int): Long {
            var v = 0L
            repeat(n) {
                val bit = 7 - (at % 8)
                v = (v shl 1) or ((data[at / 8].toInt() shr bit) and 1).toLong()
                at += 1
            }
            return v
        }
    }

    private data class Msm7Sat(
        val svid: Int,
        val roughMs: Int,
        val ext: Int,
        val roughMod: Int,
        val roughRate: Int,
        val fine: Int,
    )

    private fun msm7(rows: List<Msm7Sat>, epochMs: Int = 0): ByteArray {
        val ordered = rows.sortedBy { it.svid }
        val bits = BitWriter()
        bits.u(12, 1077)
        bits.u(12, 9)
        bits.u(30, epochMs.toLong())
        bits.u(1, 0)
        bits.u(3, 0)
        bits.u(7, 0)
        bits.u(2, 0)
        bits.u(2, 0)
        bits.u(1, 0)
        bits.u(3, 0)
        var satMask = 0L
        for (row in ordered) satMask = satMask or (1L shl (64 - row.svid))
        bits.u(64, satMask)
        bits.u(32, 1L shl 31)
        repeat(ordered.size) { bits.u(1, 1) }
        for (row in ordered) bits.u(8, row.roughMs.toLong())
        for (row in ordered) bits.u(4, row.ext.toLong())
        for (row in ordered) bits.u(10, row.roughMod.toLong())
        for (row in ordered) bits.u(14, row.roughRate.toLong())
        for (row in ordered) bits.s(20, row.fine.toLong())
        return bits.bytes()
    }

    private fun station1005(x: Double, y: Double, z: Double): ByteArray {
        val bits = BitWriter()
        bits.u(12, 1005)
        bits.u(12, 1)
        bits.u(6, 0)
        bits.u(4, 0)
        bits.s(38, kotlin.math.round(x / 0.0001).toLong())
        bits.u(1, 0)
        bits.u(1, 0)
        bits.s(38, kotlin.math.round(y / 0.0001).toLong())
        bits.u(2, 0)
        bits.s(38, kotlin.math.round(z / 0.0001).toLong())
        return bits.bytes()
    }

    private fun msm4(svid: Int, roughMs: Int, epochMs: Int = 0, fine: Int = 0): ByteArray {
        val bits = BitWriter()
        bits.u(12, 1074)
        bits.u(12, 7)
        bits.u(30, epochMs.toLong())
        bits.u(1, 0)
        bits.u(3, 0)
        bits.u(7, 0)
        bits.u(2, 0)
        bits.u(2, 0)
        bits.u(1, 0)
        bits.u(3, 0)
        bits.u(64, 1L shl (64 - svid))
        bits.u(32, 1L shl 31)
        bits.u(1, 1)
        bits.u(8, roughMs.toLong())
        bits.u(10, 0)
        bits.s(15, fine.toLong())
        return bits.bytes()
    }

    private fun rtcmFrame(payload: ByteArray): ByteArray {
        val head = byteArrayOf(
            0xD3.toByte(),
            ((payload.size shr 8) and 0x03).toByte(),
            (payload.size and 0xff).toByte(),
        )
        val body = head + payload
        val crc = crc24q(body, 0, body.size)
        return body + byteArrayOf(
            ((crc shr 16) and 0xff).toByte(),
            ((crc shr 8) and 0xff).toByte(),
            (crc and 0xff).toByte(),
        )
    }

    private fun frameOf(hex: String): ByteArray {
        return ByteArray(hex.length / 2) { i ->
            hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }

    private class BitWriter {
        private val bits = ArrayList<Int>()

        fun u(n: Int, value: Long) {
            for (i in n - 1 downTo 0) bits += ((value ushr i) and 1L).toInt()
        }

        fun s(n: Int, value: Long) {
            val wrapped = if (value < 0L) value + (1L shl n) else value
            u(n, wrapped)
        }

        fun bytes(): ByteArray {
            while (bits.size % 8 != 0) bits += 0
            val out = ByteArray(bits.size / 8)
            for (i in bits.indices) {
                if (bits[i] == 1) out[i / 8] = (out[i / 8].toInt() or (1 shl (7 - (i % 8)))).toByte()
            }
            return out
        }
    }
}
