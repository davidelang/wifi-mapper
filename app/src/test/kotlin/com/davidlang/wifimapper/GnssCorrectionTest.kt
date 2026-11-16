package com.davidlang.wifimapper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot
import java.io.File
import java.nio.file.Files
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
        assertEquals(180_000L, schedule.onSet("same"))
        assertEquals(360_000L, schedule.onSet("same"))
        assertEquals(180_000L, schedule.onSet("other"))
        val floored = NtripSchedule(60_000L, 60_000L)
        assertEquals(60_000L, floored.onSet("same"))
        assertEquals(60_000L, floored.onSet("other"))
        assertEquals(60_000L, ntripWaitAfter(60_000L, matched = false, minMs = 60_000L))
        assertEquals(30L * 60L * 1000L, ntripWaitAfter(20L * 60L * 1000L, matched = true, minMs = 60_000L))
        assertEquals(120_000L, floored.onError())
        assertEquals(60_000L, ntripStartWait(30_000L, 60_000L))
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
    fun anUnparsablePayloadStoresRtcmAndWritesNoDifferentialFix() {
        val garbage = byteArrayOf(1, 2, 3, 4)
        val result = correctionResult(garbage, epoch(1), null, 0L, 180_000L)
        assertEquals(1, result.messages.size)
        assertNull(result.fix)
        val root = Files.createTempDirectory("gnss-rtcm").toFile()
        val runs = DirectoryRuns(File(root, "runs"))
        val recorder = WalkRecorder(runs, LevelCatalog(File(root, "levels.json")), "device")
        val level = recorder.createLevel("Floor")
        recorder.start(level, RunInfo(gnssMeasurements = false), Clocks(1L, 1L))
        recorder.addRtcm(Clocks(2L, 2L), 2L, 0L, "01020304", null)
        val lines = runs.readLines(recorder.openRunId!!)
        assertTrue(lines.any { it.contains("\"type\":\"rtcm\"") && it.contains("01020304") })
        assertTrue(lines.none { it.contains("\"type\":\"gps\"") })
        val run = lines.first { it.contains("\"type\":\"run\"") }
        assertTrue(run.contains("\"gnss_measurements\":false"))
        assertFalse(run.contains("\"gnss\""))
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
        val fix = solveCodeDifferential(
            parsed,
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
        val correction = BaseCorrection(base[0], base[1], base[2], ranges)
        val fresh = solveCodeDifferential(correction, epoch, null, 0L, 180_000L)
        assertTrue(fresh != null)
        val north = (fresh!!.lat - userLat) * 111_320.0
        val east = (fresh.lon - baseLon) * 111_320.0 * cos(Math.toRadians(baseLat))
        assertTrue(kotlin.math.hypot(north, east) < 5.0)
        assertEquals("differential", fresh.source)
        val aged = solveCodeDifferential(correction, epoch, null, 200_000L, 200_000L)
        assertTrue(aged!!.accuracyM!! - fresh.accuracyM!! >= 1.0)
        assertNull(solveCodeDifferential(correction, epoch, null, 200_001L, 200_000L))
        val short = epoch.copy(byConstellation = mapOf("gps" to sats.take(3)))
        assertNull(solveCodeDifferential(correction, short, null, 0L, 180_000L))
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

    private data class Msm7Sat(
        val svid: Int,
        val roughMs: Int,
        val ext: Int,
        val roughMod: Int,
        val roughRate: Int,
        val fine: Int,
    )

    private fun msm7(rows: List<Msm7Sat>): ByteArray {
        val ordered = rows.sortedBy { it.svid }
        val bits = BitWriter()
        bits.u(12, 1077)
        bits.u(12, 9)
        bits.u(30, 0)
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

    private fun msm4(svid: Int, roughMs: Int): ByteArray {
        val bits = BitWriter()
        bits.u(12, 1074)
        bits.u(12, 7)
        bits.u(30, 0)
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
        bits.u(15, 0)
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
