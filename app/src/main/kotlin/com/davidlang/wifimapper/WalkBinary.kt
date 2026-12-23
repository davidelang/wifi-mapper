package com.davidlang.wifimapper

import com.davidlang.walkformat.Field
import com.davidlang.walkformat.Header
import com.davidlang.walkformat.Schema
import com.davidlang.walkformat.WalkFile
import com.davidlang.walkformat.WalkWriter
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

private val TRACK_TYPES = setOf(
    "position", "steps", "heading", "baro", "gnss", "uwb", "uwb_range", "uwb_module", "stop",
    "tri_input", "tri_solution",
)

/** Official `.wm` plus the sibling track. Pending frames stay off disk until [sync]. */
class WalkSession(
    val file: File,
    val trackFile: File,
    private val openOfficial: ((String, String) -> Long)? = null,
    private val openTrack: ((String, String) -> Long)? = null,
    officialPrefix: ByteArray? = null,
    trackPrefix: ByteArray? = null,
) {
    private val officialHeader: Header = resolveHeader(file, Schema.official(), officialPrefix)
    private val trackHeader: Header = resolveHeader(trackFile, Schema.track(), trackPrefix)
    private val official: WalkWriter = WalkWriter(file, officialHeader, openOfficial)
    private val track: WalkWriter = WalkWriter(trackFile, trackHeader, openTrack)

    var fsyncOn: Boolean = true
    private var t0Utc: Long? = null
    private var t0Mono: Long? = null

    fun pendingCount(): Int = official.pendingCount() + track.pendingCount()

    fun append(line: RecordedLine, extras: Map<String, Any?> = emptyMap()) {
        val values = line.toWalkMap()
        for ((key, value) in extras) {
            if (value != null) values[key] = value
        }
        write(line.type, values)
    }

    fun sync() {
        official.sync(fsyncOn)
        if (track.pendingCount() > 0 || trackFile.isFile || track.isLive()) track.sync(fsyncOn)
    }

    fun close() {
        official.close(fsyncOn)
        if (track.pendingCount() > 0 || trackFile.isFile || track.isLive()) track.close(fsyncOn)
    }

    /** Official records only. The debug track is not merged. */
    fun readOfficial(): List<RecordedLine> = framesToLines(official.readMaps(), null)

    /** Raw fixes. Empty when the track was not recorded. */
    fun readTrackOnly(): List<RecordedLine> {
        if (track.pendingCount() == 0 && !trackFile.isFile) return emptyList()
        return framesToLines(track.readMaps(), t0Utc)
    }

    /** Poses of scans written so far. The caller drops the list. */
    fun livePoses(): ByteArray? = official.livePoses()

    fun reserveSlot(kind: Int, link: Int, cap: Int) = official.reserveSlot(kind, link, cap)

    fun fillSlot(kind: Int, link: Int, score: Int, values: Map<String, Any?>) = official.fillSlot(kind, link, score, values)

    fun reserveSegment(segmentId: Int) = official.reserveSegment(segmentId)

    fun updateSegment(segmentId: Int, entry: Int, packed: DoubleArray) = official.updateSegment(segmentId, entry, packed)

    fun officialHandle(): Long = official.nativeHandle()

    fun relDtMs(monoUs: Long): Int {
        val base = t0Mono ?: return 0
        return ((monoUs - base) / 1000L).toInt()
    }

    fun appendTrackRaw(type: String, values: Map<String, Any?>) {
        write(type, values)
    }

    fun backfillScanCalculated(
        seq: Int,
        x: Double?,
        y: Double?,
        z: Double?,
        errEast: Double?,
        errNorth: Double?,
        errUp: Double?,
        errHorizontal: Double?,
    ): Boolean = official.backfillScanCalculated(seq, x, y, z, errEast, errNorth, errUp, errHorizontal)

    fun backfillScanBssidRtt(
        seq: Int,
        bssid: String,
        status: Int,
        distanceM: Double?,
        stddevM: Double?,
        attempts: Int?,
        successes: Int?,
        mc: Boolean,
        az: Boolean,
    ): Boolean = official.backfillScanBssidRtt(seq, bssid, status, distanceM, stddevM, attempts, successes, mc, az)

    fun backfillScanBssidUwb(
        seq: Int,
        bssid: String,
        distanceM: Double?,
        accuracyM: Double?,
        azimuthDeg: Double?,
        elevationDeg: Double?,
        azimuthErrDeg: Double?,
        elevationErrDeg: Double?,
    ): Boolean = official.backfillScanBssidUwb(
        seq, bssid, distanceM, accuracyM, azimuthDeg, elevationDeg, azimuthErrDeg, elevationErrDeg,
    )

    /** Assembled records, including bytes not yet synced. A new list each call. */
    fun readRecords(): List<RecordedLine> {
        val rows = ArrayList<RecordedLine>()
        rows.addAll(readOfficial())
        rows.addAll(readTrackOnly())
        rows.sortWith(compareBy({ it.clocks.monoUs }, { it.seq }))
        return rows
    }

    private fun write(type: String, values: Map<String, Any?>) {
        if (type == "run") {
            val utc = (values["utc_ms"] as? Number)?.toLong()
            val mono = (values["mono_us"] as? Number)?.toLong()
            if (utc != null) t0Utc = utc
            if (mono != null) t0Mono = mono
        }
        val shaped = FileShape.shape(type, values, t0Utc, t0Mono)
        if (type in TRACK_TYPES) {
            val rec = trackHeader.byName[type] ?: return
            track.append(type, fitFields(rec.fields, shaped))
            return
        }
        val officialRec = officialHeader.byName[type]
        if (officialRec != null) {
            official.append(type, fitFields(officialRec.fields, shaped))
            return
        }
        val trackRec = trackHeader.byName[type] ?: return
        track.append(type, fitFields(trackRec.fields, shaped))
    }
}

fun readWalk(official: File, track: File?): List<RecordedLine> {
    val rows = ArrayList<RecordedLine>()
    if (official.isFile && WalkFile.isWalk(official.readBytes())) {
        rows.addAll(framesToLines(WalkFile.open(official).frames(), null))
    }
    val t0 = rows.firstOrNull { it.type == "run" }?.clocks?.utcMs
    if (track != null && track.isFile && WalkFile.isWalk(track.readBytes())) {
        rows.addAll(framesToLines(WalkFile.open(track).frames(), t0))
    }
    rows.sortWith(compareBy({ it.clocks.monoUs }, { it.seq }))
    return rows
}

fun readWalkBytes(official: ByteArray?, track: ByteArray?): List<RecordedLine> {
    val rows = ArrayList<RecordedLine>()
    if (official != null && WalkFile.isWalk(official)) rows.addAll(framesToLines(WalkFile.open(official).frames(), null))
    val t0 = rows.firstOrNull { it.type == "run" }?.clocks?.utcMs
    if (track != null && WalkFile.isWalk(track)) rows.addAll(framesToLines(WalkFile.open(track).frames(), t0))
    rows.sortWith(compareBy({ it.clocks.monoUs }, { it.seq }))
    return rows
}

/** Writes official records and, when any track type is present, the sibling track. */
fun writeWalk(official: File, track: File, lines: List<RecordedLine>) {
    val session = WalkSession(official, track)
    try {
        for (line in lines) session.append(line)
        session.sync()
    } finally {
        session.close()
    }
}

fun attemptsFileFor(official: File): File {
    val parent = official.parentFile?.parentFile ?: official.parentFile
    val name = official.name
    val base = if (name.lowercase().endsWith(".wm")) name.dropLast(3) else name.substringBeforeLast('.', name)
    return File(File(parent, "attempts"), base + ".attempts")
}

fun trackFileFor(official: File): File {
    val name = official.name
    val base = if (name.lowercase().endsWith(".wm")) name.dropLast(3) else name.substringBeforeLast('.', name)
    return File(official.parentFile, base + ".track")
}

/** One scan line per pose group. Built for a draw and not retained. */
internal fun posesToScanLines(rows: List<MappedPose>): List<RecordedLine> {
    val out = ArrayList<RecordedLine>()
    var i = 0
    while (i < rows.size) {
        val head = rows[i]
        val bssids = ArrayList<BssidObs>()
        var j = i
        while (j < rows.size && rows[j].seq == head.seq) {
            val row = rows[j]
            if (row.bssid.isNotEmpty()) {
                bssids += BssidObs(
                    bssid = row.bssid,
                    rssi = row.rssi,
                    freqMhz = row.freq,
                    heardUs = 0L,
                    ssid = row.ssid.ifEmpty { null },
                )
            }
            j++
        }
        out += RecordedLine(
            seq = head.seq,
            type = "scan",
            device = "",
            run = head.run,
            level = head.level,
            clocks = Clocks(head.utcMs, 0L),
            bssids = bssids.ifEmpty { null },
            location = locationFromPose(head),
            mapX = if (head.frame == "map") head.x else null,
            mapY = if (head.frame == "map") head.y else null,
            sourceRun = head.run.ifEmpty { null },
            unplaced = if (head.unplaced) true else null,
        )
        i = j
    }
    return out
}

private fun locationFromPose(row: MappedPose): LocationSnapshot? {
    return when {
        row.frame == "steps" -> LocationSnapshot(
            steps = StepSample(0L, null, 0.0, row.x, row.y),
            goodSource = "steps",
        )
        row.frame == "gps" -> LocationSnapshot(gpsEastM = row.x, gpsNorthM = row.y, goodSource = "gps")
        row.frame.startsWith("ar:") -> {
            val generation = row.frame.removePrefix("ar:").toIntOrNull() ?: 0
            LocationSnapshot(
                arcore = ArFix("TRACKING", generation, ArPose(row.x, 0.0, -row.y, 0.0, 0.0, 0.0, 1.0)),
                goodSource = "arcore",
            )
        }
        else -> null
    }
}

internal fun linesFromIndex(bytes: ByteArray): List<RecordedLine> {
    return framesToLines(com.davidlang.walkformat.Bags.unpackRecords(bytes), null)
}

internal class MappedPose(
    val seq: Int,
    val scanIndex: Int,
    val utcMs: Long,
    val x: Double,
    val y: Double,
    val rssi: Int,
    val freq: Int,
    val widthCode: Int,
    val genCode: Int,
    val unplaced: Boolean,
    val frame: String,
    val level: String,
    val run: String,
    val bssid: String,
    val ssid: String,
)

internal fun channelWidthOfCode(code: Int): String? = when (code) {
    1 -> "20"
    2, 3 -> "40"
    4 -> "80"
    5 -> "160"
    6 -> "80+80"
    7, 8 -> "320"
    else -> null
}

internal fun standardOfCode(code: Int): String? = when (code) {
    1 -> "legacy"
    2 -> "11n"
    3 -> "11ac"
    4 -> "11ax"
    5 -> "11ad"
    6 -> "11be"
    else -> null
}

internal fun decodeMappedPoses(bytes: ByteArray): List<MappedPose> {
    if (bytes.size < 4) return emptyList()
    val buf = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
    val count = buf.int
    val rows = ArrayList<MappedPose>(count)
    repeat(count) {
        if (buf.remaining() < 4) return rows
        val seq = buf.int
        val scanIndex = buf.int
        val utc = buf.long
        val x = buf.double
        val y = buf.double
        val rssi = buf.int
        val freq = buf.int
        val (widthCode, genCode, unplaced) = if (buf.remaining() >= 3) {
            Triple(buf.get().toInt() and 0xff, buf.get().toInt() and 0xff, buf.get().toInt() != 0)
        } else if (buf.remaining() >= 1) {
            Triple(0, 0, buf.get().toInt() != 0)
        } else {
            Triple(0, 0, false)
        }
        val frame = readZ(buf)
        val level = readZ(buf)
        val run = readZ(buf)
        val bssid = readZ(buf)
        val ssid = readZ(buf)
        rows += MappedPose(seq, scanIndex, utc, x, y, rssi, freq, widthCode, genCode, unplaced, frame, level, run, bssid, ssid)
    }
    return rows
}

private fun readZ(buf: java.nio.ByteBuffer): String {
    if (buf.remaining() < 2) return ""
    val n = buf.short.toInt() and 0xffff
    if (n == 0 || buf.remaining() < n) {
        if (buf.remaining() >= n) buf.position(buf.position() + n)
        return ""
    }
    val raw = ByteArray(n)
    buf.get(raw)
    return String(raw, java.nio.charset.StandardCharsets.UTF_8)
}

internal fun heardFromPoses(rows: List<MappedPose>, hiddenSsids: Set<String>, hiddenBssids: Set<String>): HeardLists {
    val ssids = LinkedHashSet<String>()
    val radios = LinkedHashMap<String, HeardRadio>()
    for (row in rows) {
        if (row.unplaced || row.bssid.isEmpty()) continue
        val obs = BssidObs(
            row.bssid,
            row.rssi,
            row.freq,
            0L,
            ssid = row.ssid.ifEmpty { null },
            channelWidth = channelWidthOfCode(row.widthCode),
            standard = standardOfCode(row.genCode),
        )
        if (hiddenObs(obs, hiddenSsids, hiddenBssids)) continue
        if (!obs.ssid.isNullOrEmpty()) ssids += obs.ssid
        val key = obs.bssid.lowercase()
        val radio = HeardRadio(obs.bssid, obs.ssid, channelOfMhz(obs.freqMhz), bandOfMhz(obs.freqMhz))
        val prev = radios[key]
        if (prev == null || (prev.ssid == null && radio.ssid != null)) radios[key] = radio
    }
    return HeardLists(ssids.toList(), radios.values.toList())
}

internal var decodeFailures: Int = 0

private fun framesToLines(rows: List<com.davidlang.walkformat.RawFrame>, seedT0: Long?): List<RecordedLine> {
    val maps = rows.map { row ->
        val copy = LinkedHashMap(row.map)
        if (copy["type"] == null) copy["type"] = row.type
        copy
    }
    FileShape.inflate(maps, seedT0)
    val out = ArrayList<RecordedLine>(maps.size)
    for (map in maps) {
        try {
            out += RecordedLine.parse(mapToJson(map))
        } catch (_: Exception) {
            decodeFailures += 1
        }
    }
    return out
}

private fun resolveHeader(file: File, fallback: Header, prefix: ByteArray? = null): Header {
    if (prefix != null && prefix.isNotEmpty() && WalkFile.isWalk(prefix)) {
        return try {
            WalkFile.open(prefix).header
        } catch (_: Exception) {
            fallback
        }
    }
    if (!file.isFile || file.length() == 0L) return fallback
    return try {
        WalkFile.open(file).header
    } catch (_: Exception) {
        fallback
    }
}

private fun fitFields(fields: List<Field>, values: Map<String, Any?>): Map<String, Any?> {
    val known = HashMap<String, Field>(fields.size)
    for (field in fields) known[field.name] = field
    val out = LinkedHashMap<String, Any?>()
    for ((key, value) in values) {
        if (value == null || key == "type") continue
        val field = known[key] ?: continue
        out[key] = fitValue(field, value)
    }
    return out
}

private fun fitValue(field: Field, value: Any): Any {
    return when (field.type) {
        "object" -> fitFields(field.kids, asStringMap(value))
        "list" -> {
            val list = value as? List<*> ?: emptyList<Any>()
            if (field.unit == "object") {
                list.mapNotNull { item ->
                    if (item == null) null else fitFields(field.kids, asStringMap(item))
                }
            } else {
                list.filterNotNull()
            }
        }
        else -> value
    }
}

private fun asStringMap(value: Any): Map<String, Any?> {
    if (value is Map<*, *>) {
        val out = LinkedHashMap<String, Any?>()
        for ((key, item) in value) {
            if (key != null && item != null) out[key.toString()] = item
        }
        return out
    }
    return emptyMap()
}

internal fun jsonToMap(o: JSONObject): LinkedHashMap<String, Any?> {
    val map = LinkedHashMap<String, Any?>()
    val keys = o.keys()
    while (keys.hasNext()) {
        val key = keys.next()
        if (o.isNull(key)) continue
        map[key] = jsonAny(o.get(key))
    }
    return map
}

private fun jsonAny(value: Any): Any {
    return when (value) {
        is JSONObject -> jsonToMap(value)
        is JSONArray -> {
            val out = ArrayList<Any>(value.length())
            for (i in 0 until value.length()) {
                if (!value.isNull(i)) out += jsonAny(value.get(i))
            }
            out
        }
        else -> value
    }
}

internal fun mapToJson(map: Map<String, Any?>): JSONObject {
    val o = JSONObject()
    for ((key, value) in map) {
        if (value != null) o.put(key, jsonOut(value))
    }
    return o
}

private fun jsonOut(value: Any): Any {
    return when (value) {
        is Map<*, *> -> {
            val o = JSONObject()
            for ((key, item) in value) {
                if (key != null && item != null) o.put(key.toString(), jsonOut(item))
            }
            o
        }
        is List<*> -> {
            val arr = JSONArray()
            for (item in value) if (item != null) arr.put(jsonOut(item))
            arr
        }
        else -> value
    }
}
