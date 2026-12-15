package com.davidlang.walkformat

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

private val STRIP = emptySet<String>()

fun encodePayload(rec: RecordDef, values: Map<String, Any?>): ByteArray {
    val out = ByteArrayOutputStream()
    writeStruct(out, rec.fields, values)
    return out.toByteArray()
}

private fun writeStruct(out: ByteArrayOutputStream, fields: List<Field>, values: Map<String, Any?>) {
    val present = BooleanArray(fields.size)
    for (i in fields.indices) {
        val value = values[fields[i].name]
        present[i] = value != null
    }
    for ((key, value) in values) {
        if (value == null || key == "type") continue
        if (fields.none { it.name == key }) throw IllegalArgumentException("unknown field " + key)
    }
    val bits = ByteArray((fields.size + 7) / 8)
    for (i in fields.indices) {
        if (present[i]) bits[i / 8] = (bits[i / 8].toInt() or (1 shl (i % 8))).toByte()
    }
    out.write(bits)
    for (i in fields.indices) {
        if (!present[i]) continue
        writeValue(out, fields[i], values.getValue(fields[i].name)!!)
    }
}

private fun writeValue(out: ByteArrayOutputStream, field: Field, value: Any) {
    when (field.type) {
        "object" -> writeStruct(out, field.kids, asMap(value))
        "list" -> writeList(out, field, value)
        "u8" -> out.write(if (field.unit == "bool") boolByte(value) else numInt(value) and 0xff)
        "i8" -> out.write(numInt(value) and 0xff)
        "u16", "i16" -> writeNum(out, 2, numInt(value).toLong())
        "u32", "i32" -> writeNum(out, 4, numInt(value).toLong())
        "f32" -> {
            val buf = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
            buf.putFloat(numDouble(value).toFloat())
            out.write(buf.array())
        }
        "f64" -> {
            val buf = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            buf.putDouble(numDouble(value))
            out.write(buf.array())
        }
        "bytes" -> {
            val raw = when (field.unit) {
                "i64" -> ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(numLong(value)).array()
                "hex" -> hexToBytes(value as String)
                else -> (value as String).toByteArray(Charsets.UTF_8)
            }
            writeNum(out, 4, raw.size.toLong())
            out.write(raw)
        }
        else -> error("type " + field.type)
    }
}

private fun writeList(out: ByteArrayOutputStream, field: Field, value: Any) {
    val list = value as List<*>
    writeNum(out, 4, list.size.toLong())
    if (field.unit == "object") {
        for (item in list) writeStruct(out, field.kids, asMap(item!!))
        return
    }
    val item = field.kids.single()
    for (element in list) writeValue(out, item, element!!)
}

fun decodePayload(rec: RecordDef, bytes: ByteArray): Map<String, Any?> {
    val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    val map = readStruct(buf, rec.fields)
    if (buf.remaining() != 0) error("trailing payload")
    return map
}

private fun readStruct(buf: ByteBuffer, fields: List<Field>): LinkedHashMap<String, Any?> {
    val bits = ByteArray((fields.size + 7) / 8)
    buf.get(bits)
    val out = LinkedHashMap<String, Any?>()
    for (i in fields.indices) {
        val on = (bits[i / 8].toInt() shr (i % 8)) and 1 == 1
        if (!on) continue
        out[fields[i].name] = readValue(buf, fields[i])
    }
    return out
}

private fun readValue(buf: ByteBuffer, field: Field): Any? {
    return when (field.type) {
        "object" -> readStruct(buf, field.kids)
        "list" -> readList(buf, field)
        "u8" -> {
            val n = buf.get().toInt() and 0xff
            if (field.unit == "bool") n != 0 else n
        }
        "i8" -> buf.get().toInt()
        "u16" -> buf.short.toInt() and 0xffff
        "i16" -> buf.short.toInt()
        "u32" -> {
            val n = buf.int.toLong() and 0xffffffffL
            if (n <= Int.MAX_VALUE) n.toInt() else n
        }
        "i32" -> buf.int
        "f32" -> buf.float.toDouble()
        "f64" -> buf.double
        "bytes" -> {
            val n = buf.int
            if (n < 0 || n > buf.remaining()) error("bytes length")
            val raw = ByteArray(n)
            buf.get(raw)
            when (field.unit) {
                "i64" -> ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).long
                "hex" -> raw.joinToString("") { "%02x".format(it) }
                else -> String(raw, Charsets.UTF_8)
            }
        }
        else -> error("type " + field.type)
    }
}

private fun readList(buf: ByteBuffer, field: Field): List<Any?> {
    val n = buf.int
    if (n < 0) error("list")
    val out = ArrayList<Any?>(n)
    if (field.unit == "object") {
        repeat(n) { out += readStruct(buf, field.kids) }
    } else {
        val item = field.kids.single()
        repeat(n) { out += readValue(buf, item) }
    }
    return out
}

fun frame(typeCode: Int, payload: ByteArray): ByteArray {
    val buf = ByteBuffer.allocate(6 + payload.size).order(ByteOrder.LITTLE_ENDIAN)
    buf.putInt(payload.size)
    buf.putShort(typeCode.toShort())
    buf.put(payload)
    return buf.array()
}

data class RawFrame(val type: String, val map: Map<String, Any?>)

data class PageView(val buf: ByteBuffer, val used: Int)

data class Snapshot(val pages: List<PageView>, val pending: List<ByteArray>)

class WalkWriter(
    val file: File,
    val header: Header,
    private val openHandle: ((String, String) -> Long)? = null,
) {
    private val lock = Any()
    private val liveLock = Any()
    @Volatile private var handle: Long = 0
    @Volatile private var closed = false
    private var scratch = ByteBuffer.allocateDirect(65536).order(ByteOrder.LITTLE_ENDIAN)
    private var liveBuf = ByteBuffer.allocateDirect(65536).order(ByteOrder.LITTLE_ENDIAN)
    var lateAppends: Int = 0
        private set
    var retainedRecords: Int = 0
        private set

    fun pendingCount(): Int = synchronized(lock) {
        if (closed || handle == 0L) 0 else Engine.pending(handle)
    }

    fun append(type: String, values: Map<String, Any?>): Int {
        val rec = header.byName[type] ?: throw WalkEncodeException()
        val cleaned = keepKnown(rec.fields, values)
        val rc = synchronized(lock) {
            if (closed) {
                lateAppends += 1
                throw WalkEncodeException()
            }
            ensureOpen()
            val n = pack(cleaned)
            Engine.append(handle, rec.code, scratch, n)
        }
        if (rc == Engine.FULL) throw WalkFullException()
        if (rc != Engine.OK) throw WalkEncodeException("append " + type + " rc=" + rc)
        return 1
    }

    /** One fixed segment block. A second reserve of the same id leaves the first. */
    fun reserveSegment(segmentId: Int) {
        synchronized(lock) {
            if (closed) return
            ensureOpen()
            val rc = Engine.reserveSegment(handle, segmentId)
            if (rc == Engine.FULL) throw WalkFullException()
            if (rc != Engine.OK) throw WalkEncodeException()
        }
    }

    /** Replace one fixed entry in place without CRC restamping. */
    fun updateSegment(segmentId: Int, entry: Int, packed: DoubleArray) {
        synchronized(lock) {
            if (closed) return
            ensureOpen()
            val rc = Engine.updateSegment(handle, segmentId, entry, packed)
            if (rc == Engine.FULL) throw WalkFullException()
            if (rc != Engine.OK) throw WalkEncodeException()
        }
    }

    /** Backfill `scan.calculated` in place on a written fixed scan without CRC restamping. */
    fun backfillScanCalculated(
        seq: Int,
        x: Double?,
        y: Double?,
        z: Double?,
        errEast: Double?,
        errNorth: Double?,
        errUp: Double?,
        errHorizontal: Double?,
    ): Boolean {
        val packed = doubleArrayOf(
            x ?: Double.NaN,
            y ?: Double.NaN,
            z ?: Double.NaN,
            errEast ?: Double.NaN,
            errNorth ?: Double.NaN,
            errUp ?: Double.NaN,
            errHorizontal ?: Double.NaN,
        )
        return synchronized(lock) {
            if (closed || handle == 0L) return false
            Engine.backfillScanCalculated(handle, seq, packed) == Engine.OK
        }
    }

    /** Backfill a BSSID's 15-byte RTT slot in place on a written fixed scan without CRC restamping. */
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
    ): Boolean {
        val mac = parseMacBytes(bssid) ?: return false
        return synchronized(lock) {
            if (closed || handle == 0L) return false
            Engine.backfillScanBssidRtt(
                handle,
                seq,
                mac,
                status,
                distanceM ?: Double.NaN,
                stddevM ?: Double.NaN,
                attempts ?: -1,
                successes ?: -1,
                if (mc) 1 else 0,
                if (az) 1 else 0,
            ) == Engine.OK
        }
    }

    /** Backfill a BSSID's 16-byte UWB slot in place on a written fixed scan without CRC restamping. */
    fun backfillScanBssidUwb(
        seq: Int,
        bssid: String,
        distanceM: Double?,
        accuracyM: Double?,
        azimuthDeg: Double?,
        elevationDeg: Double?,
        azimuthErrDeg: Double?,
        elevationErrDeg: Double?,
    ): Boolean {
        val mac = parseMacBytes(bssid) ?: return false
        val packed = doubleArrayOf(
            distanceM ?: Double.NaN,
            accuracyM ?: Double.NaN,
            azimuthDeg ?: Double.NaN,
            elevationDeg ?: Double.NaN,
            azimuthErrDeg ?: Double.NaN,
            elevationErrDeg ?: Double.NaN,
        )
        return synchronized(lock) {
            if (closed || handle == 0L) return false
            Engine.backfillScanBssidUwb(handle, seq, mac, packed) == Engine.OK
        }
    }

    /** A fixed slot. A second reserve of the same kind and link leaves the first. */
    fun reserveSlot(kind: Int, link: Int, cap: Int) {
        synchronized(lock) {
            if (closed) return
            ensureOpen()
            val rc = Engine.reserveSlot(handle, kind, link, cap)
            if (rc == Engine.FULL) throw WalkFullException()
            if (rc != Engine.OK) throw WalkEncodeException()
        }
    }

    /** The best payload so far. A score that is not higher leaves the previous payload. */
    fun fillSlot(kind: Int, link: Int, score: Int, values: Map<String, Any?>) {
        val cleaned = LinkedHashMap<String, Any?>()
        for ((key, value) in values) {
            if (key == "type" || value == null) continue
            cleaned[key] = value
        }
        synchronized(lock) {
            if (closed || score <= 0) return
            ensureOpen()
            val n = pack(cleaned)
            val rc = Engine.fillSlot(handle, kind, link, scratch, n, score)
            if (rc == Engine.FULL) throw WalkFullException()
            if (rc != Engine.OK) throw WalkEncodeException()
        }
    }

    /** Indexes one record for live placement. Does not write the file. */
    fun note(type: String, values: Map<String, Any?>) {
        val cleaned = LinkedHashMap<String, Any?>()
        for ((key, value) in values) {
            if (key == "type" || value == null) continue
            cleaned[key] = value
        }
        synchronized(lock) {
            if (closed) return
            ensureOpen()
            val n = pack(cleaned)
            Engine.note(handle, type, scratch, n)
        }
    }

    fun sync(fsync: Boolean = true) {
        synchronized(lock) {
            if (!closed && handle != 0L) Engine.sync(handle, if (fsync) 1 else 0)
        }
    }

    fun close(fsync: Boolean = true) {
        synchronized(liveLock) {
            synchronized(lock) {
                val open = handle
                handle = 0
                closed = true
                if (open != 0L) {
                    Engine.sync(open, if (fsync) 1 else 0)
                    Engine.close(open)
                }
            }
        }
    }

    fun snapshot(): Snapshot = Snapshot(emptyList(), emptyList())

    fun <T> readLive(block: (ByteBuffer) -> T): T? {
        val h = handle
        if (closed || h == 0L) return null
        synchronized(liveLock) {
            if (closed || handle == 0L) return null
            var cap = liveBuf.capacity()
            while (true) {
                val n = Engine.livePoses(h, liveBuf, cap)
                if (n < 0) {
                    if (-n <= cap) return null
                    cap = -n
                    liveBuf = ByteBuffer.allocateDirect(cap).order(ByteOrder.LITTLE_ENDIAN)
                    continue
                }
                liveBuf.position(0)
                liveBuf.limit(n)
                return block(liveBuf)
            }
        }
    }

    fun livePoses(): ByteArray? = readLive { buf ->
        val out = ByteArray(buf.remaining())
        buf.get(out)
        out
    }

    fun readMaps(): List<RawFrame> {
        val blob = synchronized(lock) {
            if (closed || handle == 0L) return emptyList()
            Engine.records(handle)
        } ?: return emptyList()
        return Bags.unpackRecords(blob)
    }

    private fun pack(values: Map<String, Any?>): Int {
        while (true) {
            try {
                scratch.clear()
                Bags.writeInto(scratch, values)
                return scratch.position()
            } catch (_: java.nio.BufferOverflowException) {
                scratch = ByteBuffer.allocateDirect(scratch.capacity() * 2).order(ByteOrder.LITTLE_ENDIAN)
            }
        }
    }

    fun isLive(): Boolean = synchronized(lock) { handle != 0L }

    fun nativeHandle(): Long = synchronized(lock) { if (closed) 0L else handle }

    private fun ensureOpen() {
        if (handle != 0L) return
        val opened = if (openHandle != null) {
            openHandle.invoke(header.text, file.absolutePath)
        } else {
            file.parentFile?.mkdirs()
            Engine.open(file.absolutePath, header.text, 0)
        }
        if (opened < 0) {
            val code = (-opened).toInt()
            val detail = "walk open " + code + " " + file.name + " header=" + header.text.length +
                " bytes=" + (if (file.isFile) file.length() else -1L)
            if (code == Engine.FULL) throw WalkFullException()
            if (code == Engine.ENCODE) throw WalkEncodeException(detail)
            error(detail)
        }
        handle = opened
    }
}

private fun keepKnown(fields: List<Field>, values: Map<String, Any?>): LinkedHashMap<String, Any?> {
    val known = HashMap<String, Field>(fields.size)
    for (field in fields) known[field.name] = field
    val out = LinkedHashMap<String, Any?>()
    for ((key, value) in values) {
        if (value == null || key == "type") continue
        val field = known[key] ?: continue
        out[key] = when {
            field.type == "object" && value is Map<*, *> -> keepKnown(field.kids, stringMap(value))
            field.type == "list" && field.unit == "object" && value is List<*> ->
                value.mapNotNull { item ->
                    if (item is Map<*, *>) keepKnown(field.kids, stringMap(item)) else null
                }
            else -> value
        }
    }
    return out
}

private fun stringMap(value: Map<*, *>): Map<String, Any?> {
    val out = LinkedHashMap<String, Any?>()
    for ((key, item) in value) if (key != null && item != null) out[key.toString()] = item
    return out
}

fun decodePages(header: Header, pages: List<PageView>): List<RawFrame> {
    val out = ArrayList<RawFrame>()
    for (page in pages) {
        var p = 0
        val buf = page.buf
        while (p + 6 <= page.used) {
            val len = buf.getInt(4 + p)
            if (len < 0 || p + 6 + len > page.used) break
            val raw = ByteArray(6 + len)
            val dup = buf.duplicate().order(ByteOrder.LITTLE_ENDIAN)
            dup.position(4 + p)
            dup.get(raw)
            out += decodeFrame(header, raw)
            p += 6 + len
        }
    }
    return out
}

fun decodeFrame(header: Header, raw: ByteArray): RawFrame {
    val buf = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
    val length = buf.int
    val code = buf.short.toInt() and 0xffff
    val payload = ByteArray(length)
    buf.get(payload)
    val rec = header.byCode[code] ?: error("type " + code)
    val map = LinkedHashMap(decodePayload(rec, payload))
    map["type"] = rec.name
    if (map["v"] == null) map["v"] = header.version
    return RawFrame(rec.name, map)
}

class WalkFile(val header: Header, private val rows: List<RawFrame>) {
    fun pages(): List<PageView> = emptyList()

    fun frames(): List<RawFrame> = rows

    fun foreach(block: (String, Map<String, Any?>) -> Unit) {
        for (row in rows) block(row.type, row.map)
    }

    companion object {
        fun isWalk(bytes: ByteArray): Boolean {
            if (bytes.size < 8) return false
            val head = String(bytes, 0, minOf(bytes.size, 16), Charsets.UTF_8)
            if (!head.startsWith("WALK 2")) return false
            val end = indexOf(bytes, "END-HEADER\n".toByteArray(Charsets.UTF_8))
            if (end < 0) return false
            return try {
                parseHeader(String(bytes, 0, end + "END-HEADER\n".length, Charsets.UTF_8))
                true
            } catch (_: Exception) {
                false
            }
        }

        fun open(bytes: ByteArray): WalkFile {
            val marker = "END-HEADER\n".toByteArray(Charsets.UTF_8)
            val at = indexOf(bytes, marker)
            if (at < 0) error("missing END-HEADER")
            val header = parseHeader(String(bytes, 0, at + marker.size, Charsets.UTF_8))
            val blob = Engine.parse(bytes) ?: ByteArray(0)
            return WalkFile(header, Bags.unpackRecords(blob))
        }

        fun open(file: File): WalkFile {
            val prefixLen = minOf(file.length(), 1024L * 1024L).toInt()
            val prefix = ByteArray(prefixLen)
            RandomAccessFile(file, "r").use { raf ->
                raf.seek(0)
                raf.readFully(prefix)
            }
            val marker = "END-HEADER\n".toByteArray(Charsets.UTF_8)
            val at = indexOf(prefix, marker)
            if (at < 0) error("missing END-HEADER")
            val header = parseHeader(String(prefix, 0, at + marker.size, Charsets.UTF_8))
            val blob = Engine.readFile(file.absolutePath) ?: ByteArray(0)
            return WalkFile(header, Bags.unpackRecords(blob))
        }
    }
}

private fun indexOf(hay: ByteArray, needle: ByteArray): Int {
    if (needle.isEmpty() || hay.size < needle.size) return -1
    for (i in 0..hay.size - needle.size) {
        var ok = true
        for (j in needle.indices) {
            if (hay[i + j] != needle[j]) {
                ok = false
                break
            }
        }
        if (ok) return i
    }
    return -1
}

fun projectJsonl(rows: List<RawFrame>): String {
    val ordered = rows.sortedWith(compareBy<RawFrame> { numLong(it.map["mono_us"] ?: 0L) }.thenBy { numLong(it.map["seq"] ?: 0) })
    val out = StringBuilder()
    for (row in ordered) {
        if (out.isNotEmpty()) out.append('\n')
        out.append(toJson(row.map))
    }
    if (out.isNotEmpty()) out.append('\n')
    return out.toString()
}

fun toJson(map: Map<String, Any?>): String {
    val keys = ArrayList<String>()
    for (name in listOf("v", "seq", "type", "device", "run", "level", "utc_ms", "mono_us")) {
        if (map[name] != null) keys += name
    }
    val rest = map.keys.filter { key ->
        if (key in keys || key in STRIP) return@filter false
        if (key == "scan_seq" && map["type"] == "scan") return@filter false
        map[key] != null
    }.sorted()
    val out = StringBuilder()
    out.append('{')
    var first = true
    for (key in keys + rest) {
        if (key in STRIP) continue
        if (key == "scan_seq" && map["type"] == "scan") continue
        val value = map[key] ?: continue
        if (!first) out.append(',')
        first = false
        out.append(quote(key)).append(':')
        writeJson(out, value)
    }
    out.append('}')
    return out.toString()
}

private fun writeJson(out: StringBuilder, value: Any?) {
    when (value) {
        null -> out.append("null")
        is Boolean -> out.append(if (value) "true" else "false")
        is Int -> out.append(value)
        is Long -> out.append(value)
        is Double -> out.append(if (value.isFinite()) value.toString() else "null")
        is Float -> out.append(value.toString())
        is String -> out.append(quote(value))
        is Map<*, *> -> {
            out.append('{')
            var first = true
            for ((k, v) in value) {
                if (v == null || k == "cont") continue
                if (!first) out.append(',')
                first = false
                out.append(quote(k.toString())).append(':')
                writeJson(out, v)
            }
            out.append('}')
        }
        is List<*> -> {
            out.append('[')
            var first = true
            for (item in value) {
                if (!first) out.append(',')
                first = false
                writeJson(out, item)
            }
            out.append(']')
        }
        else -> out.append(quote(value.toString()))
    }
}

private fun quote(text: String): String {
    val out = StringBuilder(text.length + 2)
    out.append('"')
    for (ch in text) {
        when (ch) {
            '\\', '"' -> out.append('\\').append(ch)
            '\n' -> out.append("\\n")
            '\r' -> out.append("\\r")
            '\t' -> out.append("\\t")
            else -> if (ch.code < 0x20) out.append("\\u%04x".format(ch.code)) else out.append(ch)
        }
    }
    out.append('"')
    return out.toString()
}

fun main(args: Array<String>) {
    if (args.isEmpty()) {
        System.err.println("usage: walkformat <file.wm> [file.track]")
        return
    }
    for (name in args) {
        val file = File(name)
        if (!file.isFile) continue
        for (row in WalkFile.open(file).frames()) println(toJson(row.map))
    }
}

fun frameBytes(file: File): List<ByteArray> {
    val opened = WalkFile.open(file)
    val out = ArrayList<ByteArray>()
    for (page in opened.pages()) {
        var p = 0
        val buf = page.buf
        while (p + 6 <= page.used) {
            val len = buf.getInt(4 + p)
            if (len < 0 || p + 6 + len > page.used) break
            val raw = ByteArray(6 + len)
            val dup = buf.duplicate().order(ByteOrder.LITTLE_ENDIAN)
            dup.position(4 + p)
            dup.get(raw)
            out += raw
            p += 6 + len
        }
    }
    return out
}

fun lastPageTail(file: File): Pair<Int, Int> {
    val opened = WalkFile.open(file)
    val page = opened.pages().last()
    return page.used to (opened.header.pageSize - 4 - page.used)
}

private fun asMap(value: Any): Map<String, Any?> {
    @Suppress("UNCHECKED_CAST")
    return value as Map<String, Any?>
}

private fun boolByte(value: Any): Int = when (value) {
    is Boolean -> if (value) 1 else 0
    is Number -> if (value.toInt() != 0) 1 else 0
    else -> error("bool")
}

private fun numInt(value: Any): Int = when (value) {
    is Number -> value.toInt()
    else -> error("int")
}

private fun numLong(value: Any): Long = when (value) {
    is Number -> value.toLong()
    else -> error("long")
}

private fun numDouble(value: Any): Double = when (value) {
    is Number -> value.toDouble()
    else -> error("double")
}

private fun writeNum(out: ByteArrayOutputStream, width: Int, value: Long) {
    for (i in 0 until width) out.write(((value shr (8 * i)) and 0xff).toInt())
}

private fun hexToBytes(text: String): ByteArray {
    val clean = text.trim()
    val out = ByteArray(clean.length / 2)
    var i = 0
    while (i + 1 < clean.length) {
        out[i / 2] = clean.substring(i, i + 2).toInt(16).toByte()
        i += 2
    }
    return out
}

private fun parseMacBytes(text: String): ByteArray? {
    val clean = text.trim().replace(":", "").replace("-", "")
    if (clean.length != 12) return null
    val out = ByteArray(6)
    for (i in 0 until 6) {
        val v = clean.substring(i * 2, i * 2 + 2).toIntOrNull(16) ?: return null
        out[i] = v.toByte()
    }
    return out
}

