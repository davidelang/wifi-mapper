package com.davidlang.wifimapper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.charset.Charset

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
        assertNull(parseModuleLine("VERSION:7530-0-11"))
    }

    @Test
    fun aKnownSerialSkipsReplugAndAnUnknownSerialDoesNot() {
        val gate = ModuleGate(setOf("ABC"))
        assertTrue(gate.onAttach("ABC"))
        assertFalse(gate.onAttach("NEW"))
        assertFalse(gate.onAttach("NEW"))
        gate.onDetach("NEW")
        assertTrue(gate.onAttach("NEW"))
        assertTrue(gate.knownSerials().contains("NEW"))
        assertFalse(gate.onAttach(""))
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
        try {
            val recorder = WalkRecorder(DirectoryRuns(File(root, "runs")), LevelCatalog(File(root, "levels.json")), "d")
            val level = recorder.createLevel(null)
            recorder.start(level, RunInfo(stepDriftM = 10.0), Clocks(1, 1_000L))
            recorder.addPosition(
                Clocks(10, 10_000L),
                LocationSnapshot(gps = Fix(37.0, -122.0, accuracyM = 3.0, timeMs = 10), goodSource = "gps"),
            )
            recorder.addPosition(
                Clocks(11, 11_000L),
                LocationSnapshot(gps = Fix(37.1, -122.1, accuracyM = 4.0, timeMs = 11), goodSource = "gps"),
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
            val track = lines.filter { it.type == "position" || it.type == "uwb" || it.type == "uwb_range" }
            assertEquals(17, track.size)
            for (line in track) {
                var samples = 0
                if (line.location?.gps != null) samples += 1
                if (line.location?.arcore != null) samples += 1
                if (line.type == "uwb") samples += 1
                if (line.type == "uwb_range") samples += 1
                assertEquals(1, samples)
            }
            val ranges = lines.filter { it.type == "uwb_range" }
            assertEquals(7, ranges.size)
            assertEquals(listOf(100_000L, 100_001L, 100_002L, 200_000L, 200_001L, 200_002L, 200_003L), ranges.map { it.clocks.monoUs })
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
            root.deleteRecursively()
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
