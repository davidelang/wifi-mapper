package com.davidlang.wifimapper

import java.io.File
import java.time.Instant
import java.time.ZoneId
import org.json.JSONObject

enum class WalkNameToken { VENUE, LEVELS, TIME, DEVICE }

data class WalkNameFormat(val tokens: List<WalkNameToken>) {
    fun encode(): String = tokens.joinToString(",") { it.name.lowercase() }

    companion object {
        val DEFAULT = WalkNameFormat(listOf(WalkNameToken.VENUE, WalkNameToken.LEVELS, WalkNameToken.TIME))

        val PRESETS = listOf(
            "venue,levels,time",
            "venue,levels,time,device",
            "time,venue,levels",
            "levels,time",
            "venue,time",
            "device,venue,levels,time",
        )

        fun parse(raw: String?): WalkNameFormat {
            if (raw.isNullOrBlank()) return DEFAULT
            val tokens = raw.split(',').mapNotNull { piece ->
                when (piece.trim()) {
                    "venue" -> WalkNameToken.VENUE
                    "levels" -> WalkNameToken.LEVELS
                    "time" -> WalkNameToken.TIME
                    "device" -> WalkNameToken.DEVICE
                    else -> null
                }
            }.distinct()
            return if (tokens.isEmpty()) DEFAULT else WalkNameFormat(tokens)
        }
    }
}

enum class WalkListOrder { LOCATION, DATE, TITLE }

fun parseWalkListOrder(raw: String?): WalkListOrder = when (raw) {
    "date" -> WalkListOrder.DATE
    "title" -> WalkListOrder.TITLE
    else -> WalkListOrder.LOCATION
}

fun walkToken(raw: String): String = raw.replace(Regex("[^A-Za-z0-9._-]"), "_").take(40)

fun levelIdToken(id: String): String = walkToken(id.replace("-", "").take(8))

fun levelPiece(id: String, label: String?): String {
    val raw = label?.takeIf { it.isNotBlank() } ?: id.replace("-", "").take(8)
    return walkToken(raw)
}

fun levelsPart(levels: List<Pair<String, String?>>): String {
    val joined = levels.joinToString("+") { (id, label) -> levelPiece(id, label) }
    return if (joined.length <= 40) joined else joined.take(40).trimEnd('_', '+')
}

fun locationGroup(venue: String?, levels: List<Pair<String, String?>>): String {
    val shown = levels.joinToString("+") { (id, label) ->
        label?.takeIf { it.isNotBlank() } ?: id.replace("-", "").take(8)
    }
    return listOfNotNull(venue?.trim()?.takeIf { it.isNotEmpty() }, shown.takeIf { it.isNotEmpty() }).joinToString(" ")
}

fun localWalkStamp(utcMs: Long, zone: ZoneId): String {
    val zdt = Instant.ofEpochMilli(utcMs).atZone(zone)
    return "%04d-%02d-%02d_%02d%02d".format(zdt.year, zdt.monthValue, zdt.dayOfMonth, zdt.hour, zdt.minute)
}

fun walkFileBase(
    format: WalkNameFormat,
    venue: String?,
    levels: List<Pair<String, String?>>,
    stamp: String,
    device: String?,
    combined: Boolean,
): String {
    val parts = ArrayList<String>()
    var levelsAt = -1
    var timeAt = -1
    var dateAdded = false
    for (token in format.tokens) {
        when (token) {
            WalkNameToken.VENUE -> venue?.let { walkToken(it) }?.takeIf { it.isNotEmpty() }?.let { parts.add(it) }
            WalkNameToken.LEVELS -> levelsPart(levels).takeIf { it.isNotEmpty() }?.let {
                levelsAt = parts.size
                parts.add(it)
            }
            WalkNameToken.TIME -> {
                timeAt = parts.size
                walkToken(stamp).takeIf { it.isNotEmpty() }?.let {
                    parts.add(it)
                    dateAdded = true
                }
            }
            WalkNameToken.DEVICE -> device?.let { walkToken(it) }?.takeIf { it.isNotEmpty() }?.let { parts.add(it) }
        }
    }
    if (combined) {
        var levelsIdx = levelsAt
        var timeIdx = timeAt
        // The date token can sit before the levels. Combined still follows the levels and precedes the date.
        if (dateAdded && levelsIdx >= 0 && timeIdx < levelsIdx) {
            val date = parts.removeAt(timeIdx)
            levelsIdx -= 1
            parts.add(levelsIdx + 1, date)
            timeIdx = levelsIdx + 1
        }
        val at = when {
            levelsIdx >= 0 && timeIdx > levelsIdx -> timeIdx
            timeIdx >= 0 -> timeIdx
            levelsIdx >= 0 -> levelsIdx + 1
            else -> parts.size
        }
        parts.add(at, "combined")
    }
    val joined = parts.joinToString("_")
    if (joined.isEmpty()) return "walk"
    return if (joined.length <= 120) joined else joined.take(120).trimEnd('_').ifEmpty { "walk" }
}

fun capWalkBase(base: String): String {
    val trimmed = base.trim('_')
    val capped = if (trimmed.length <= 120) trimmed else trimmed.take(120).trimEnd('_')
    return capped.ifEmpty { "walk" }
}

fun stemMatches(fileName: String, base: String): Boolean {
    val stem = fileName.removeSuffix(".wm")
    val capped = capWalkBase(base)
    if (stem == capped) return true
    val cut = Regex("""^(.*)_(\d+)$""").matchEntire(stem) ?: return false
    return cut.groupValues[1] == capped
}

fun uniqueWalkName(base: String, taken: Set<String>, keep: String? = null): String {
    val stem = capWalkBase(base)
    val first = "$stem.wm"
    if (first == keep || first !in taken) return first
    var n = 2
    while (n < 10000) {
        val suffix = "_$n"
        val room = (120 - suffix.length).coerceAtLeast(1)
        val cut = capWalkBase(stem.take(room))
        val name = "$cut$suffix.wm"
        if (name == keep || name !in taken) return name
        n += 1
    }
    return "${stem}_$n.wm"
}

fun keptBase(display: String): String {
    val leaf = display.substringAfterLast('/').substringAfterLast('\\').trim()
    val base = if (leaf.lowercase().endsWith(".wm")) leaf.dropLast(3) else leaf
    return base.ifEmpty { "walk" }
}

fun trackNameOf(wmName: String): String {
    val base = if (wmName.lowercase().endsWith(".wm")) wmName.dropLast(3) else wmName.substringBeforeLast('.', wmName)
    return base + ".track"
}

fun isUuidFileName(name: String): Boolean {
    val base = if (name.lowercase().endsWith(".wm")) name.dropLast(3) else name
    return base.matches(Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"))
}

fun shareZipName(fileNames: List<String>): String {
    val first = fileNames.firstOrNull()?.removeSuffix(".wm")?.ifEmpty { null } ?: "walk"
    if (fileNames.size <= 1) return "$first.zip"
    return "${first}_and_${fileNames.size - 1}.zip"
}

data class WalkFacts(
    val runId: String,
    val venue: String?,
    val levels: List<Pair<String, String?>>,
    val startedMs: Long,
    val device: String?,
)

fun factsOf(lines: List<RecordedLine>): WalkFacts? {
    val runLine = lines.firstOrNull { it.type == "run" && it.run.isNotEmpty() } ?: return null
    val levels = ArrayList<Pair<String, String?>>()
    for (line in lines) {
        if (line.type != "level" || line.level.isEmpty()) continue
        if (levels.none { it.first == line.level }) levels.add(line.level to line.levelLabel)
    }
    val venue = if (runLine.venueNone == true) null else runLine.venueName?.takeIf { it.isNotBlank() }
    val device = runLine.runInfo?.deviceLabel?.takeIf { it.isNotBlank() } ?: runLine.runInfo?.model?.takeIf { it.isNotBlank() }
    return WalkFacts(runLine.run, venue, levels, runLine.clocks.utcMs, device)
}

data class RunRow(
    val file: String,
    val stamp: String,
    val venue: String?,
    val levels: String,
    val levelCount: Int,
    val device: String?,
    val combined: Boolean,
    val title: String?,
    val format: String,
    val keepName: Boolean,
    val startedMs: Long,
) {
    fun group(): String = listOfNotNull(venue?.trim()?.takeIf { it.isNotEmpty() }, levels.takeIf { it.isNotEmpty() }).joinToString(" ")
}

const val WALK_INDEX = "walk-index.json"

class RunIndex(private val io: FolderIo) {
    private val rows = LinkedHashMap<String, RunRow>()

    init {
        load()
    }

    fun row(id: String): RunRow? = rows[id]

    fun fileName(id: String): String? = rows[id]?.file

    fun all(): Map<String, RunRow> = LinkedHashMap(rows)

    fun put(id: String, row: RunRow) {
        rows[id] = row
    }

    fun remove(id: String) {
        rows.remove(id)
    }

    fun replace(next: Map<String, RunRow>) {
        rows.clear()
        rows.putAll(next)
    }

    fun save() {
        io.writeText(WALK_INDEX, toJson())
    }

    fun takenNames(): Set<String> = rows.values.map { it.file }.toSet()

    private fun load() {
        val text = io.readText(WALK_INDEX) ?: return
        try {
            val root = JSONObject(text)
            val runs = root.optJSONObject("runs") ?: return
            val keys = runs.keys()
            while (keys.hasNext()) {
                val id = keys.next()
                val o = runs.optJSONObject(id) ?: continue
                val file = o.optString("file", "")
                if (file.isEmpty()) continue
                rows[id] = RunRow(
                    file = file,
                    stamp = o.optString("stamp", ""),
                    venue = o.optStringOrNull("venue"),
                    levels = o.optString("levels", ""),
                    levelCount = o.optInt("level_count", 1),
                    device = o.optStringOrNull("device"),
                    combined = o.optBoolean("combined", false),
                    title = o.optStringOrNull("title"),
                    format = o.optString("format", WalkNameFormat.DEFAULT.encode()),
                    keepName = o.optBoolean("keep", false),
                    startedMs = o.optLong("started_ms", 0L),
                )
            }
        } catch (_: Exception) {
        }
    }

    private fun toJson(): String {
        val runs = JSONObject()
        for ((id, row) in rows) {
            val o = JSONObject()
            o.put("file", row.file)
            o.put("stamp", row.stamp)
            if (row.venue != null) o.put("venue", row.venue)
            o.put("levels", row.levels)
            o.put("level_count", row.levelCount)
            if (row.device != null) o.put("device", row.device)
            o.put("combined", row.combined)
            if (row.title != null) o.put("title", row.title)
            o.put("format", row.format)
            o.put("keep", row.keepName)
            o.put("started_ms", row.startedMs)
            runs.put(id, o)
        }
        return JSONObject().put("runs", runs).toString()
    }
}

interface FolderIo {
    fun live(): Boolean
    fun file(name: String): File
    fun exists(name: String): Boolean
    fun list(suffix: String): List<String>
    fun readBytes(name: String): ByteArray
    fun writeBytes(name: String, bytes: ByteArray)
    fun readText(name: String): String?
    fun writeText(name: String, text: String)
    fun delete(name: String)
    fun rename(from: String, to: String): Boolean
    fun subdir(name: String): FolderIo
    fun openSession(wmName: String): WalkSession
    fun readPrefix(name: String): ByteArray?
    fun openReadFd(name: String): Int = -1
}

class FileFolder(val dir: File) : FolderIo {
    override fun live(): Boolean = true

    override fun file(name: String): File = File(dir, name)

    override fun exists(name: String): Boolean = File(dir, name).isFile

    override fun list(suffix: String): List<String> {
        val found = dir.listFiles() ?: return emptyList()
        return found.filter { it.isFile && (suffix.isEmpty() || it.name.lowercase().endsWith(suffix.lowercase())) }
            .map { it.name }
            .sorted()
    }

    override fun readBytes(name: String): ByteArray {
        val file = File(dir, name)
        return if (file.isFile) file.readBytes() else ByteArray(0)
    }

    override fun writeBytes(name: String, bytes: ByteArray) {
        dir.mkdirs()
        File(dir, name).writeBytes(bytes)
    }

    override fun readText(name: String): String? {
        val file = File(dir, name)
        if (!file.isFile) return null
        return try {
            file.readText(Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    override fun writeText(name: String, text: String) {
        dir.mkdirs()
        val tmp = File(dir, "$name.tmp")
        tmp.writeText(text, Charsets.UTF_8)
        val dest = File(dir, name)
        if (!tmp.renameTo(dest)) {
            dest.writeText(text, Charsets.UTF_8)
            tmp.delete()
        }
    }

    override fun delete(name: String) {
        File(dir, name).delete()
    }

    override fun rename(from: String, to: String): Boolean {
        val src = File(dir, from)
        if (!src.isFile) return false
        return src.renameTo(File(dir, to))
    }

    override fun subdir(name: String): FolderIo {
        val child = File(dir, name)
        child.mkdirs()
        return FileFolder(child)
    }

    override fun openSession(wmName: String): WalkSession {
        return WalkSession(file(wmName), file(trackNameOf(wmName)))
    }

    override fun openReadFd(name: String): Int {
        val file = File(dir, name)
        if (!file.isFile) return -1
        return try {
            java.io.FileInputStream(file).use { input ->
                val field = java.io.FileDescriptor::class.java.getDeclaredField("fd")
                field.isAccessible = true
                val raw = field.getInt(input.fd)
                if (raw < 0) -1 else com.davidlang.walkformat.Engine.dupFd(raw)
            }
        } catch (_: Exception) {
            -1
        }
    }

    override fun readPrefix(name: String): ByteArray? {
        val file = File(dir, name)
        if (!file.isFile || file.length() == 0L) return null
        val n = minOf(file.length(), 1024L * 1024L).toInt()
        return file.inputStream().use { input ->
            val buf = ByteArray(n)
            var got = 0
            while (got < n) {
                val r = input.read(buf, got, n - got)
                if (r < 0) break
                got += r
            }
            if (got == n) buf else buf.copyOf(got)
        }
    }
}

fun sortWalkItems(items: List<WalkItem>, order: WalkListOrder): List<WalkItem> {
    return when (order) {
        WalkListOrder.DATE -> items.sortedByDescending { it.startedMs }
        WalkListOrder.TITLE -> items.sortedWith(compareBy<WalkItem> { it.label.lowercase() }.thenByDescending { it.startedMs })
        WalkListOrder.LOCATION -> items.sortedWith(compareBy<WalkItem> { it.venueGroup.lowercase() }.thenByDescending { it.startedMs })
    }
}
