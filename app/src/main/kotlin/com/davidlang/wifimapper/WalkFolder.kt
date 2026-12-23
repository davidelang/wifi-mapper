package com.davidlang.wifimapper

import java.io.File
import java.time.Instant
import java.time.ZoneId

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

/** The list title. A later run record replaces the one written at the start. */
fun walkTitle(lines: List<RecordedLine>): String? {
    val runs = lines.filter { it.type == "run" }
    if (runs.isEmpty()) return null
    val chosen = if (runs.size == 1) runs[0] else runs.last()
    return chosen.runInfo?.title?.takeIf { it.isNotBlank() }
}

/** True when a run record says this app created the file. */
fun appCreatedOf(lines: List<RecordedLine>): Boolean {
    return lines.any { it.type == "run" && it.runInfo?.appCreated == true }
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
    val appCreated: Boolean,
    val startedMs: Long,
) {
    fun group(): String = listOfNotNull(venue?.trim()?.takeIf { it.isNotEmpty() }, levels.takeIf { it.isNotEmpty() }).joinToString(" ")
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

internal fun File.saveSiblingName(live: String): String = "$live.save"

/** Renames [live].save to [live] when the live name is missing. */
internal fun File.recoverSavedLive(live: String): Boolean {
    val dest = File(this, live)
    if (dest.isFile) return true
    val save = File(this, saveSiblingName(live))
    if (!save.isFile) return false
    return save.renameTo(dest)
}

class FileFolder(val dir: File) : FolderIo {
    override fun live(): Boolean = true

    override fun file(name: String): File = File(dir, name)

    override fun exists(name: String): Boolean {
        if (File(dir, name).isFile) return true
        return File(dir, saveSiblingName(name)).isFile
    }

    override fun list(suffix: String): List<String> {
        val found = dir.listFiles() ?: return emptyList()
        val out = LinkedHashSet<String>()
        for (file in found) {
            if (!file.isFile) continue
            val n = file.name
            if (n.endsWith(".tmp")) continue
            if (n.endsWith(".save")) {
                val live = n.removeSuffix(".save")
                if (suffix.isEmpty() || live.lowercase().endsWith(suffix.lowercase())) {
                    dir.recoverSavedLive(live)
                    out.add(live)
                }
                continue
            }
            if (suffix.isEmpty() || n.lowercase().endsWith(suffix.lowercase())) out.add(n)
        }
        return out.sorted()
    }

    override fun readBytes(name: String): ByteArray {
        dir.recoverSavedLive(name)
        val file = File(dir, name)
        if (file.isFile) return file.readBytes()
        val save = File(dir, saveSiblingName(name))
        return if (save.isFile) save.readBytes() else ByteArray(0)
    }

    override fun writeBytes(name: String, bytes: ByteArray) {
        dir.mkdirs()
        File(dir, name).writeBytes(bytes)
    }

    override fun readText(name: String): String? {
        dir.recoverSavedLive(name)
        val file = File(dir, name)
        val source = when {
            file.isFile -> file
            else -> File(dir, saveSiblingName(name)).takeIf { it.isFile } ?: return null
        }
        return try {
            source.readText(Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    override fun writeText(name: String, text: String) {
        dir.mkdirs()
        val dest = File(dir, name)
        val tmp = File(dir, "$name.tmp")
        val save = File(dir, saveSiblingName(name))
        tmp.writeText(text, Charsets.UTF_8)
        if (tmp.renameTo(dest)) {
            if (save.isFile) save.delete()
            return
        }
        if (!dest.isFile) {
            if (save.isFile) {
                if (tmp.renameTo(dest)) save.delete()
                else tmp.delete()
            } else {
                tmp.delete()
            }
            return
        }
        save.delete()
        if (!dest.renameTo(save)) {
            tmp.delete()
            return
        }
        if (tmp.renameTo(dest)) {
            save.delete()
            return
        }
        save.renameTo(dest)
        tmp.delete()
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
        try {
            val pfd = android.os.ParcelFileDescriptor.open(file, android.os.ParcelFileDescriptor.MODE_READ_ONLY)
            val fd = pfd.detachFd()
            if (fd >= 0) return fd
        } catch (_: Exception) {
        }
        return try {
            com.davidlang.walkformat.Engine.openRead(file.absolutePath)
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
