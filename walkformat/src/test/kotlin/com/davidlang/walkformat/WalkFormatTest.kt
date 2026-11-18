package com.davidlang.walkformat

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WalkFormatTest {
    @Test
    fun headerRoundTripAndOneOfEachOfficialTypePlusASplitScanAndATrack() {
        val dir = scratch("one-each")
        try {
            val official = Schema.official(4096)
            assertEquals(1, official.version)
            assertTrue(official.text.startsWith("WMAP 1\n"))
            assertTrue(official.text.contains("endian little"))
            assertTrue(official.text.contains("page_size 4096"))
            assertTrue(official.text.contains("page_used_offset 0"))
            assertTrue(official.text.contains("END-HEADER\n"))
            val again = parseHeader(official.text)
            assertEquals(official.records.map { it.name }, again.records.map { it.name })
            val file = File(dir, "walk.wm")
            val writer = WalkWriter(file, official)
            val inputs = LinkedHashMap<String, Map<String, Any?>>()
            var seq = 1
            for (rec in official.records) {
                if (rec.name == "scan") continue
                val map = identity(rec.name, seq)
                inputs[rec.name] = map
                writer.append(rec.name, map)
                seq += 1
            }
            val scan = identity("scan", seq)
            val big = "ab".repeat(3000)
            scan["bssids"] = listOf(
                mapOf(
                    "bssid" to "aa:bb:cc:dd:ee:01",
                    "rssi" to -40,
                    "freq_mhz" to 2412,
                    "heard_us" to 10L,
                    "ies" to listOf(mapOf("id" to 0, "hex" to big)),
                ),
            )
            scan["part_last"] = true
            writer.append("scan", scan)
            writer.sync()
            assertEquals(0, writer.retainedRecords)
            val decoded = writer.readMaps()
            writer.close()
            assertEquals(0L, File(dir, "missing.track").length())
            for ((type, map) in inputs) {
                val got = decoded.first { it.type == type }.map
                assertEquals(type, map["seq"], got["seq"])
                assertEquals(type, map["device"], got["device"])
            }
            val scans = decoded.filter { it.type == "scan" }
            assertEquals(1, scans.size)
            val ies = ((scans[0].map["bssids"] as List<*>)[0] as Map<*, *>)["ies"] as List<*>
            val hex = (ies.single() as Map<*, *>)["hex"]
            assertEquals(big, hex)
            assertTrue((ies.single() as Map<*, *>).containsKey("cont").not())
            val trackFile = File(dir, "walk.track")
            val track = WalkWriter(trackFile, Schema.track(4096))
            val position = identity("position", 1)
            position["gps"] = mapOf("lat" to 1.5, "lon" to 2.5, "time_ms" to 9L)
            track.append("position", position)
            track.append("gps", identity("gps", 2))
            track.append("gnss", identity("gnss", 3).also { it["gnss"] = mapOf("time_nanos" to 4L) })
            track.sync()
            val tracked = track.readMaps()
            track.close()
            assertEquals(listOf("position", "gps", "gnss"), tracked.map { it.type })
            assertEquals(1.5, ((tracked[0].map["gps"] as Map<*, *>)["lat"]))
            val opened = WalkFile.open(file)
            val pageStart = opened.header.pagesBegin + (opened.pages().size - 1) * opened.header.pageSize
            val torn = file.readBytes()
            val at = pageStart + 4 + opened.pages().last().used - 1
            torn[at] = (torn[at] + 1).toByte()
            val damaged = File(dir, "torn.wm")
            damaged.writeBytes(torn)
            val kept = WalkFile.open(damaged).frames()
            assertTrue(kept.isNotEmpty())
            assertTrue(kept.size < decoded.size)
            assertEquals(decoded.first().map["seq"], kept.first().map["seq"])
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun syntheticWalkOfAbout1_4MillionResultsStaysUnder100Mb() {
        val dir = scratch("synthetic")
        try {
            val file = File(dir, "synthetic.wm")
            val writer = WalkWriter(file, Schema.official())
            val bssids = ArrayList<Map<String, Any?>>(800)
            for (i in 0 until 800) {
                val mac = "%02x:%02x:%02x:%02x:%02x:%02x".format(0, 0, i shr 8, i and 0xff, 1, 2)
                bssids += mapOf(
                    "bssid" to mac,
                    "rssi" to -50,
                    "freq_mhz" to 2412,
                    "heard_us" to 1000L,
                )
            }
            val withRtt = LinkedHashMap(bssids[0])
            withRtt["rtt"] = mapOf("status" to "success", "distance_m" to 1.5, "successes" to 1)
            val scanBssids = ArrayList<Map<String, Any?>>(800)
            scanBssids += withRtt
            for (i in 1 until bssids.size) scanBssids += bssids[i]
            val uwb = listOf(mapOf("address" to "aa", "distance_m" to 2.0))
            repeat(1750) { n ->
                writer.append(
                    "scan",
                    mapOf(
                        "v" to 1,
                        "seq" to (n + 1),
                        "device" to "d",
                        "run" to "synthetic",
                        "level" to "L",
                        "utc_ms" to n.toLong(),
                        "mono_us" to n.toLong(),
                        "bssids" to scanBssids,
                        "uwb" to uwb,
                    ),
                )
            }
            writer.sync()
            writer.close()
            assertEquals(0, writer.retainedRecords)
            assertTrue(file.length() < 100L * 1024 * 1024)
            val (used, tail) = lastPageTail(file)
            assertEquals(Schema.PAGE - 4 - used, tail)
            val frames = frameBytes(file)
            assertEquals(1750, frames.size)
            val header = Schema.official()
            val first = decodeFrame(header, frames.first()).map
            val last = decodeFrame(header, frames.last()).map
            assertEquals(1, first["seq"])
            assertEquals(1750, last["seq"])
            assertEquals(800, (first["bssids"] as List<*>).size)
            assertEquals(800, (last["bssids"] as List<*>).size)
            var sum = 0
            val opened = WalkFile.open(file)
            val lastPage = opened.pages().last()
            var p = 0
            while (p + 4 <= lastPage.used) {
                val len = lastPage.buf.getInt(4 + p)
                sum += 4 + len
                p += 4 + len
            }
            assertEquals(used, sum)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun anEarlierSnapshotDoesNotGrow() {
        val dir = scratch("snap")
        try {
            val writer = WalkWriter(File(dir, "a.wm"), Schema.official(65536))
            writer.append("anchor", identity("anchor", 1))
            val first = writer.readMaps()
            writer.append("uwb_state", identity("uwb_state", 2).also { it["uwb_ranging"] = true })
            val second = writer.readMaps()
            assertEquals(1, first.size)
            assertEquals(2, second.size)
            writer.close()
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun identity(type: String, seq: Int): LinkedHashMap<String, Any?> {
        return linkedMapOf(
            "v" to 1,
            "seq" to seq,
            "type" to type,
            "device" to "phone",
            "run" to "run-1",
            "level" to "L",
            "utc_ms" to seq.toLong(),
            "mono_us" to seq.toLong() * 1000L,
        )
    }

    private fun scratch(name: String): File {
        val dir = File("build/walkformat-" + name)
        dir.deleteRecursively()
        dir.mkdirs()
        return dir
    }
}
