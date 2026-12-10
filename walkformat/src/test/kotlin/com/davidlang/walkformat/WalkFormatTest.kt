package com.davidlang.walkformat

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WalkFormatTest {
    @Test
    fun headerRoundTripAndOneOfEachOfficialTypeAndATrack() {
        val dir = scratch("one-each")
        try {
            val official = Schema.official(4096)
            assertEquals(1, official.version)
            assertTrue(official.text.startsWith("WALK 2\n"))
            assertTrue(!official.text.startsWith("WALK 1"))
            assertTrue(!official.text.startsWith("WMAP "))
            assertTrue(official.text.contains("endian little"))
            assertTrue(official.text.contains("byte_order little-endian"))
            assertTrue(official.text.contains("length_counts payload_bytes"))
            assertTrue(official.text.contains("checksum crc32"))
            assertTrue(official.text.contains("end_offset dual_slot"))
            assertTrue(official.text.contains("END-HEADER\n"))
            assertTrue(!official.text.contains("page_size"))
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
            scan["t"] = 0
            scan["segment_id"] = 1
            val big = "ab".repeat(3000)
            scan["bssids"] = listOf(
                mapOf(
                    "bssid" to "aa:bb:cc:dd:ee:01",
                    "rssi" to -40,
                    "band" to 0,
                    "freq" to 12,
                    "ssid" to big,
                    "channel" to 1,
                    "width" to 1,
                    "rtt" to mapOf("status" to 1, "distance_m" to 2.5),
                ),
            )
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
            val radio = (scans[0].map["bssids"] as List<*>)[0] as Map<*, *>
            assertEquals(big, radio["ssid"])
            assertEquals(1, (radio["rtt"] as Map<*, *>)["status"])
            assertTrue(scans[0].map.containsKey("how").not())
            val trackFile = File(dir, "walk.track")
            val track = WalkWriter(trackFile, Schema.track(4096))
            val position = trackId(1)
            position["tx"] = 1.5
            position["segment_id"] = 4
            track.append("position", position)
            track.append("steps", trackId(2).also { it["x"] = 3.0; it["segment_id"] = 4 })
            track.append("heading", trackId(3).also { it["heading"] = 12.0; it["segment_id"] = 4 })
            track.append("baro", trackId(4).also { it["pressure"] = 1013.25 })
            track.append("gnss", trackId(5).also { it["time_nanos"] = 4L })
            track.append("uwb", trackId(6).also { it["address"] = "0011223344556677"; it["distance"] = 1.25 })
            track.append("uwb_range", trackId(7).also {
                it["raw"] = "P0,0200,885cm,2dB"
                it["qual"] = 1
                it["address"] = "0002"
                it["distance"] = 8.85
                it["stale"] = true
                it["set_id"] = "set-1"
            })
            track.append("uwb_module", trackId(8).also {
                it["phase"] = "start"
                it["serial"] = "usb-1"
                it["version"] = "7530-0-11"
                it["result"] = "written"
                it["profile_saved"] = true
                it["set_id"] = "set-1"
            })
            track.append("stop", trackId(9).also { it["lat"] = 1.5; it["source"] = 1 })
            track.sync()
            val tracked = track.readMaps()
            track.close()
            assertEquals(
                listOf("position", "steps", "heading", "baro", "gnss", "uwb", "uwb_range", "uwb_module", "stop"),
                tracked.map { it.type },
            )
            assertEquals(1.5, tracked[0].map["tx"])
            assertEquals(1.25, tracked[5].map["distance"])
            assertEquals(8.85, tracked[6].map["distance"])
            assertEquals("set-1", tracked[6].map["set_id"])
            assertEquals("start", tracked[7].map["phase"])
            assertEquals(4, (tracked[0].map["segment_id"] as Number).toInt())
            assertEquals(12.0, tracked[2].map["heading"])
            assertEquals(1.5, tracked[8].map["lat"])
            val torn = corruptLastRecord(file.readBytes())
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
    fun scanFieldOrderMatchesTheFormatDoc() {
        val names = WalkKind.Scan.schemaFields().map { it.name }
        assertEquals(
            listOf("v", "seq", "device", "run", "level", "t", "segment_id", "pose", "corrected", "gps", "direction", "steps", "pressure_hpa", "bssids", "rest", "error"),
            names,
        )
        assertEquals("error", names.last())
        assertFalse(names.contains("gnss"))
        assertTrue(TrackKind.Gnss.schemaFields().any { it.name == "sats" })
    }

    @Test
    fun anEarlierSnapshotDoesNotGrow() {
        val dir = scratch("snap")
        try {
            val writer = WalkWriter(File(dir, "a.wm"), Schema.official(65536))
            writer.append("mark", identity("mark", 1))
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
            "t" to seq,
        )
    }

    private fun trackId(seq: Int): LinkedHashMap<String, Any?> {
        return linkedMapOf("seq" to seq, "t" to seq, "segment_id" to 0)
    }

    private fun corruptLastRecord(bytes: ByteArray): ByteArray {
        val marker = "END-HEADER\n".toByteArray()
        var at = -1
        for (i in 0..bytes.size - marker.size) {
            var ok = true
            for (j in marker.indices) if (bytes[i + j] != marker[j]) ok = false
            if (ok) {
                at = i
                break
            }
        }
        check(at >= 0)
        val hend = at + marker.size
        fun u32(i: Int): Long {
            return (bytes[i].toLong() and 0xff) or
                ((bytes[i + 1].toLong() and 0xff) shl 8) or
                ((bytes[i + 2].toLong() and 0xff) shl 16) or
                ((bytes[i + 3].toLong() and 0xff) shl 24)
        }
        fun u64(i: Int): Long {
            var v = 0L
            for (k in 0 until 8) v = v or ((bytes[i + k].toLong() and 0xff) shl (8 * k))
            return v
        }
        var end = hend + 32
        var gen = -1L
        for (slot in 0 until 2) {
            val base = hend + slot * 16
            val value = u64(base)
            val crc = u32(base + 8)
            val generation = u32(base + 12)
            val raw = ByteArray(8)
            for (k in 0 until 8) raw[k] = (value shr (8 * k)).toByte()
            if (crc32(raw) == crc && generation >= gen) {
                gen = generation
                end = value.toInt()
            }
        }
        val torn = bytes.copyOf()
        val flip = end - 1
        torn[flip] = (torn[flip] + 1).toByte()
        return torn
    }

    private fun crc32(raw: ByteArray): Long {
        var crc = 0xffffffffL
        for (b in raw) {
            crc = crc xor (b.toLong() and 0xff)
            repeat(8) {
                crc = if ((crc and 1L) != 0L) (crc shr 1) xor 0xedb88320L else crc shr 1
            }
        }
        return crc.inv() and 0xffffffffL
    }

    private fun scratch(name: String): File {
        val dir = File("build/walkformat-" + name)
        dir.deleteRecursively()
        dir.mkdirs()
        return dir
    }
}
