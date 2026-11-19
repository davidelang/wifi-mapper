package com.davidlang.walkformat

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.zip.CRC32

private val STRIP = setOf("part_index", "part_last", "cont")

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
    val length = 2 + payload.size + 4
    val buf = ByteBuffer.allocate(4 + length).order(ByteOrder.LITTLE_ENDIAN)
    buf.putInt(length)
    buf.putShort(typeCode.toShort())
    buf.put(payload)
    val crc = CRC32()
    val raw = buf.array()
    crc.update(raw, 0, raw.size - 4)
    buf.putInt(crc.value.toInt())
    return raw
}

fun crcOk(frame: ByteArray): Boolean {
    if (frame.size < 10) return false
    val crc = CRC32()
    crc.update(frame, 0, frame.size - 4)
    val got = ByteBuffer.wrap(frame, frame.size - 4, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xffffffffL
    return crc.value == got
}

data class RawFrame(val type: String, val map: Map<String, Any?>)

fun splitRecord(header: Header, type: String, values: Map<String, Any?>, room: Int): List<Map<String, Any?>> {
    val rec = header.byName[type] ?: throw IllegalArgumentException(type)
    val cleaned = LinkedHashMap<String, Any?>()
    for ((k, v) in values) if (v != null && k != "type") cleaned[k] = v
    val parts = ArrayList<Map<String, Any?>>()
    halve(header, rec, cleaned, room - 64, parts)
    if (parts.size == 1) return parts
    val follow = cleaned["part_last"] == false || cleaned["part_last"] == 0
    val seq = cleaned["seq"]
    return parts.mapIndexed { index, part ->
        val copy = LinkedHashMap(part)
        copy["part_index"] = index
        copy["part_last"] = if (index == parts.lastIndex && !follow) true else false
        if (copy["scan_seq"] == null && seq != null) copy["scan_seq"] = seq
        copy
    }
}

private fun halve(header: Header, rec: RecordDef, values: Map<String, Any?>, room: Int, out: MutableList<Map<String, Any?>>) {
    val payload = encodePayload(rec, values)
    if (10 + payload.size <= room) {
        out += values
        return
    }
    val pieces = cut(values) ?: throw IllegalArgumentException("record does not fit on a page")
    for (piece in pieces) halve(header, rec, piece, room, out)
}

private fun cut(values: Map<String, Any?>): List<Map<String, Any?>>? {
    var bestName: String? = null
    var best = 1
    for ((name, value) in values) {
        val list = value as? List<*> ?: continue
        if (list.size > best) {
            best = list.size
            bestName = name
        }
    }
    if (bestName != null) {
        val list = values.getValue(bestName) as List<*>
        val mid = list.size / 2
        return listOf(replaced(values, bestName, list.take(mid)), replaced(values, bestName, list.drop(mid)))
    }
    return cutBytes(values)
}

private fun cutBytes(values: Map<String, Any?>): List<Map<String, Any?>>? {
    for ((name, value) in values) {
        val list = value as? List<*> ?: continue
        if (list.size != 1) continue
        val element = list[0] as? Map<*, *> ?: continue
        val hexName = element.keys.firstOrNull { key ->
            val text = element[key] as? String ?: return@firstOrNull false
            key == "hex" && text.length > 2
        } as? String ?: continue
        val hex = element[hexName] as String
        val mid = hex.length / 2
        val even = if (mid % 2 == 0) mid else mid - 1
        if (even <= 0 || even >= hex.length) continue
        val left = LinkedHashMap<String, Any?>()
        val right = LinkedHashMap<String, Any?>()
        for ((k, v) in element) {
            val key = k as String
            if (key == hexName) continue
            if (key != "cont") {
                left[key] = v
                right[key] = v
            }
        }
        left[hexName] = hex.substring(0, even)
        left["cont"] = true
        right[hexName] = hex.substring(even)
        return listOf(replaced(values, name, listOf(left)), replaced(values, name, listOf(right)))
    }
    for ((name, value) in values) {
        val text = value as? String ?: continue
        if (name != "payload_hex" || text.length < 4) continue
        val mid = text.length / 2
        val even = if (mid % 2 == 0) mid else mid - 1
        val left = LinkedHashMap(values)
        val right = LinkedHashMap(values)
        left[name] = text.substring(0, even)
        left["cont"] = true
        right[name] = text.substring(even)
        right.remove("cont")
        return listOf(left, right)
    }
    return null
}

private fun replaced(values: Map<String, Any?>, name: String, item: Any): Map<String, Any?> {
    val copy = LinkedHashMap(values)
    copy[name] = item
    return copy
}

data class PageView(val buf: ByteBuffer, val used: Int)

data class Snapshot(val pages: List<PageView>, val pending: List<ByteArray>)

class WalkWriter(val file: File, val header: Header) {
    private val lock = Any()
    private var handle: Long = 0
    var retainedRecords: Int = 0
        private set

    fun pendingCount(): Int {
        val open = synchronized(lock) { handle }
        return if (open == 0L) 0 else Engine.pending(open)
    }

    fun append(type: String, values: Map<String, Any?>): Int {
        if (type !in header.byName) throw IllegalArgumentException(type)
        val bag = Bags.packMap(values)
        val rc = synchronized(lock) {
            ensureOpen()
            Engine.append(handle, type, bag)
        }
        if (rc == Engine.FULL) throw WalkFullException()
        if (rc != Engine.OK) throw WalkEncodeException()
        return 1
    }

    /** fsync off the writer lock. The record bytes are already published. */
    fun sync(fsync: Boolean = true) {
        val open = synchronized(lock) { handle }
        if (open != 0L) Engine.sync(open, if (fsync) 1 else 0)
    }

    fun close(fsync: Boolean = true) {
        val open = synchronized(lock) {
            val current = handle
            handle = 0
            current
        }
        if (open != 0L) {
            Engine.sync(open, if (fsync) 1 else 0)
            Engine.close(open)
        }
    }

    fun snapshot(): Snapshot = Snapshot(emptyList(), emptyList())

    fun livePoses(): ByteArray? {
        val open = synchronized(lock) { handle }
        if (open == 0L) return null
        return Engine.livePoses(open)
    }

    fun readMaps(): List<RawFrame> {
        val blob = synchronized(lock) {
            if (handle == 0L) return emptyList()
            Engine.records(handle)
        } ?: return emptyList()
        return assemble(Bags.unpackRecords(blob))
    }

    private fun ensureOpen() {
        if (handle != 0L) return
        file.parentFile?.mkdirs()
        val opened = Engine.open(file.absolutePath, header.text, 0)
        if (opened < 0) error("walk open " + (-opened))
        handle = opened
    }
}

fun decodePages(header: Header, pages: List<PageView>): List<RawFrame> {
    val out = ArrayList<RawFrame>()
    for (page in pages) {
        var p = 0
        val buf = page.buf
        while (p + 4 <= page.used) {
            val len = buf.getInt(4 + p)
            if (len < 6 || p + 4 + len > page.used) break
            val raw = ByteArray(4 + len)
            val dup = buf.duplicate().order(ByteOrder.LITTLE_ENDIAN)
            dup.position(4 + p)
            dup.get(raw)
            if (!crcOk(raw)) break
            out += decodeFrame(header, raw)
            p += 4 + len
        }
    }
    return out
}

fun decodeFrame(header: Header, raw: ByteArray): RawFrame {
    val buf = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
    val length = buf.int
    val code = buf.short.toInt() and 0xffff
    val payload = ByteArray(length - 6)
    buf.get(payload)
    val rec = header.byCode[code] ?: error("type " + code)
    val map = LinkedHashMap(decodePayload(rec, payload))
    map["type"] = rec.name
    if (map["v"] == null) map["v"] = header.version
    return RawFrame(rec.name, map)
}

fun assemble(rows: List<RawFrame>): List<RawFrame> {
    val output = ArrayList<RawFrame?>(rows.size)
    val groups = LinkedHashMap<Long, MutableList<RawFrame>>()
    val at = HashMap<Long, Int>()
    for (row in rows) {
        if (row.type != "scan") {
            output += row
            continue
        }
        val key = scanGroup(row.map)
        val list = groups[key]
        if (list == null) {
            groups[key] = mutableListOf(row)
            at[key] = output.size
            output += null
        } else {
            list += row
        }
    }
    for ((key, parts) in groups) {
        output[at.getValue(key)] = mergeScan(key, parts)
    }
    return output.map { it!! }
}

private fun scanGroup(map: Map<String, Any?>): Long {
    val scanSeq = map["scan_seq"] as? Number
    if (scanSeq != null) return scanSeq.toLong()
    return (map["seq"] as? Number)?.toLong() ?: 0L
}

private fun mergeScan(key: Long, parts: List<RawFrame>): RawFrame {
    val ordered = parts.sortedWith(compareBy<RawFrame> { (it.map["part_index"] as? Number)?.toInt() ?: 0 }.thenBy { (it.map["seq"] as? Number)?.toLong() ?: 0L })
    val primary = ordered.firstOrNull { (it.map["seq"] as? Number)?.toLong() == key } ?: ordered.first()
    val map = LinkedHashMap<String, Any?>()
    for ((name, value) in primary.map) {
        if (name !in STRIP && name != "scan_seq") map[name] = value
    }
    map["seq"] = key.toInt()
    map["type"] = "scan"
    for (part in ordered) {
        if (part === primary) continue
        for ((name, value) in part.map) {
            if (value == null || name in STRIP || name == "scan_seq" || name == "seq" || name == "type") continue
            when (name) {
                "bssids" -> map[name] = mergeBssids(map[name] as? List<*>, value as List<*>)
                "uwb", "ads", "ble", "nan", "candidates" -> map[name] = concat(map[name] as? List<*>, value as List<*>)
                else -> if (map[name] == null) map[name] = value
            }
        }
    }
    val bssids = map["bssids"] as? List<*>
    if (bssids != null) map["bssids"] = bssids.map { joinCont(it as Map<*, *>) }
    return RawFrame("scan", map)
}

private fun mergeBssids(left: List<*>?, right: List<*>): List<MutableMap<String, Any?>> {
    val out = ArrayList<MutableMap<String, Any?>>()
    if (left != null) {
        for (item in left) out += LinkedHashMap(item as Map<String, Any?>)
    }
    for (item in right) {
        val row = item as Map<*, *>
        val mac = (row["bssid"] as? String)?.lowercase()
        val hit = if (mac == null) -1 else out.indexOfFirst { (it["bssid"] as? String)?.lowercase() == mac }
        if (hit < 0) {
            out += LinkedHashMap<String, Any?>().apply {
                for ((k, v) in row) if (k != "cont") put(k as String, v)
            }
        } else {
            val dest = out[hit]
            for ((k, v) in row) {
                val key = k as String
                if (v == null || key == "cont") continue
                if (key == "ies" || key == "vendor") dest[key] = concat(dest[key] as? List<*>, v as List<*>)
                else if (key == "rtt" || dest[key] == null) dest[key] = v
            }
        }
    }
    return out
}

private fun concat(left: List<*>?, right: List<*>): List<Any?> {
    val out = ArrayList<Any?>()
    if (left != null) out.addAll(left)
    out.addAll(right)
    return out
}

@Suppress("UNCHECKED_CAST")
private fun joinCont(row: Map<*, *>): Map<String, Any?> {
    val out = LinkedHashMap<String, Any?>()
    for ((k, v) in row) {
        val key = k as String
        if ((key == "ies" || key == "vendor") && v is List<*>) out[key] = joinContList(v) else out[key] = v
    }
    return out
}

private fun joinContList(items: List<*>): List<Map<String, Any?>> {
    val out = ArrayList<Map<String, Any?>>()
    var acc: LinkedHashMap<String, Any?>? = null
    var hex = ""
    for (item in items) {
        val row = item as Map<*, *>
        val piece = row["hex"] as? String ?: ""
        val cont = row["cont"] == true
        if (acc == null) {
            acc = LinkedHashMap()
            for ((k, v) in row) if (k != "cont" && k != "hex") acc[k as String] = v
            hex = piece
        } else {
            hex += piece
        }
        if (!cont) {
            acc["hex"] = hex
            out += acc
            acc = null
            hex = ""
        }
    }
    if (acc != null) {
        acc["hex"] = hex
        out += acc
    }
    return out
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
            if (!head.startsWith("WMAP ")) return false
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
            return WalkFile(header, assemble(Bags.unpackRecords(blob)))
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
            return WalkFile(header, assemble(Bags.unpackRecords(blob)))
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
    val rows = ArrayList<RawFrame>()
    for (name in args) {
        val file = File(name)
        if (!file.isFile) continue
        rows += WalkFile.open(file).frames()
    }
    print(projectJsonl(rows))
}

fun frameBytes(file: File): List<ByteArray> {
    val opened = WalkFile.open(file)
    val out = ArrayList<ByteArray>()
    for (page in opened.pages()) {
        var p = 0
        val buf = page.buf
        while (p + 4 <= page.used) {
            val len = buf.getInt(4 + p)
            if (len < 6 || p + 4 + len > page.used) break
            val raw = ByteArray(4 + len)
            val dup = buf.duplicate().order(ByteOrder.LITTLE_ENDIAN)
            dup.position(4 + p)
            dup.get(raw)
            if (!crcOk(raw)) break
            out += raw
            p += 4 + len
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

