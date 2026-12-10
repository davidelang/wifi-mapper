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
            val big = "ab".repeat(3000)
            scan["how"] = "passive"
            scan["duration_us"] = 1000L
            scan["dropped"] = 2
            scan["ranging"] = true
            scan["bssids"] = listOf(
                mapOf(
                    "bssid" to "aa:bb:cc:dd:ee:01",
                    "rssi" to -40,
                    "freq_mhz" to 2412,
                    "heard_us" to 10L,
                    "punct_bitmap" to 3,
                    "ies" to listOf(mapOf("id" to 0, "hex" to big)),
                    "rtt" to mapOf("status" to "ok", "via_bssid" to "aa:bb:cc:dd:ee:02"),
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
            val ies = radio["ies"] as List<*>
            val hex = (ies.single() as Map<*, *>)["hex"]
            assertEquals(big, hex)
            assertTrue((ies.single() as Map<*, *>).containsKey("cont").not())
            assertEquals("passive", scans[0].map["how"])
            assertEquals(2, (scans[0].map["dropped"] as Number).toInt())
            assertEquals(3, (radio["punct_bitmap"] as Number).toInt())
            assertEquals("aa:bb:cc:dd:ee:02", (radio["rtt"] as Map<*, *>)["via_bssid"])
            assertTrue(scans[0].map.containsKey("cont").not())
            val trackFile = File(dir, "walk.track")
            val track = WalkWriter(trackFile, Schema.track(4096))
            val position = identity("position", 1)
            position["gps"] = mapOf("lat" to 1.5, "lon" to 2.5, "time_ms" to 9L)
            position["segment_id"] = 4
            track.append("position", position)
            track.append("gps", identity("gps", 2))
            track.append("gnss", identity("gnss", 3).also { it["gnss"] = mapOf("time_nanos" to 4L) })
            track.append("uwb", identity("uwb", 4).also {
                it["address"] = "aa:bb"
                it["distance_m"] = 1.25
            })
            track.append("uwb_range", identity("uwb_range", 5).also {
                it["raw"] = "P0,0200,885cm,2dB"
                it["qual"] = "ok"
                it["address"] = "ebyte:0002"
                it["distance_cm"] = 885
                it["distance_m"] = 8.85
                it["stale"] = true
                it["set_id"] = "set-1"
            })
            track.append("uwb_module", identity("uwb_module", 7).also {
                it["phase"] = "start"
                it["serial"] = "usb-1"
                it["version"] = "7530-0-11"
                it["result"] = "written"
                it["profile_saved"] = true
                it["set_id"] = "set-1"
            })
            track.append("breadcrumb", identity("breadcrumb", 6).also {
                it["dx_m"] = 1.25
                it["dy_m"] = 0.0
                it["dz_m"] = -0.5
                it["heading_change_rad"] = 0.1
                it["elapsed_ns"] = 5_000_000_000L
                it["uncertainty_m"] = 0.25
                it["segment_id"] = 4
            })
            track.append("heading", identity("heading", 8).also {
                it["heading"] = 0.4
                it["heading_frame"] = "magnetic"
                it["heading_accuracy_rad"] = 0.01
                it["segment_id"] = 4
            })
            track.sync()
            val tracked = track.readMaps()
            track.close()
            assertEquals(
                listOf("position", "gps", "gnss", "uwb", "uwb_range", "uwb_module", "breadcrumb", "heading"),
                tracked.map { it.type },
            )
            assertEquals(1.5, ((tracked[0].map["gps"] as Map<*, *>)["lat"]))
            assertEquals(1.25, tracked[3].map["distance_m"])
            assertEquals(885, (tracked[4].map["distance_cm"] as Number).toInt())
            assertEquals(8.85, tracked[4].map["distance_m"])
            assertEquals("set-1", tracked[4].map["set_id"])
            assertEquals("start", tracked[5].map["phase"])
            assertEquals(1.25, tracked[6].map["dx_m"])
            assertEquals(4, (tracked[0].map["segment_id"] as Number).toInt())
            assertEquals(4, (tracked[6].map["segment_id"] as Number).toInt())
            assertEquals(0.4, tracked[7].map["heading"])
            assertEquals(4, (tracked[7].map["segment_id"] as Number).toInt())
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
        val header = listOf(
            "v", "seq", "device", "run", "level", "utc_ms", "mono_us", "gps_utc_offset_s", "level_prompt", "segment_id",
        )
        assertEquals(header, names.take(header.size))
        assertEquals("how", names[header.size])
        val sample = listOf(
            "how", "duration_us", "dropped", "requested_us", "cached", "results_updated", "ranging",
            "compass_heading_rad", "compass_uncertainty_rad", "association",
        )
        val how = names.indexOf("how")
        assertEquals(sample, names.subList(how, how + sample.size))
        assertEquals("gps_updating", names[names.indexOf("association") + 1])
        val tail = listOf("unplaced", "source_run", "map_x", "map_y", "bssids", "rest", "error")
        val composite = names.indexOf("composite_position")
        assertEquals(tail, names.subList(composite + 1, composite + 1 + tail.size))
        assertEquals(names.size, composite + 1 + tail.size)
        assertEquals("error", names.last())
        assertFalse(names.contains("gnss"))
        assertFalse(names.contains("grade"))
        assertFalse(names.contains("yaw_rad"))
        assertFalse(names.contains("scan_seq"))
        assertFalse(names.contains("compass_generation"))
        assertTrue(TrackKind.Gnss.schemaFields().any { it.name == "gnss" })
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
            "utc_ms" to seq.toLong(),
            "mono_us" to seq.toLong() * 1000L,
        )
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
