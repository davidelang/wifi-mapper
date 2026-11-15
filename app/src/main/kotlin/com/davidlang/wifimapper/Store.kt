package com.davidlang.wifimapper

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.zip.ZipInputStream

data class LevelEntry(val id: String, val label: String?)

class LevelCatalog(private val file: File) {
    private val levels = linkedMapOf<String, String?>()

    init {
        if (file.isFile) {
            val arr = JSONArray(file.readText(Charsets.UTF_8))
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                levels[o.getString("id")] = o.optStringOrNull("label")
            }
        }
    }

    @Synchronized
    fun all(): List<LevelEntry> = levels.map { LevelEntry(it.key, it.value) }

    @Synchronized
    fun label(id: String): String? = levels[id]

    @Synchronized
    fun add(id: String, label: String?) {
        val clean = label?.takeIf { it.isNotBlank() }
        if (!levels.containsKey(id)) {
            levels[id] = clean
        } else if (clean != null) {
            levels[id] = clean
        }
        save()
    }

    private fun save() {
        file.parentFile?.mkdirs()
        val arr = JSONArray()
        for ((id, label) in levels) {
            val o = JSONObject().put("id", id)
            o.putValue("label", label)
            arr.put(o)
        }
        file.writeText(arr.toString(), Charsets.UTF_8)
    }
}

interface LineSink {
    fun appendLine(text: String)
    fun close()
}

class FileLineSink(file: File) : LineSink {
    private val stream = FileOutputStream(file, true)
    private var closed = false

    override fun appendLine(text: String) {
        check(!closed)
        stream.write(text.toByteArray(Charsets.UTF_8))
        stream.write('\n'.code)
        stream.flush()
        stream.fd.sync()
    }

    override fun close() {
        if (closed) return
        stream.flush()
        stream.fd.sync()
        stream.close()
        closed = true
    }
}

class DirectoryRuns(val dir: File) {
    fun file(runId: String): File = File(dir, "$runId.jsonl")

    fun open(runId: String): FileLineSink {
        dir.mkdirs()
        return FileLineSink(file(runId))
    }

    fun readLines(runId: String): List<String> {
        val f = file(runId)
        if (!f.isFile) return emptyList()
        return f.readText(Charsets.UTF_8).split('\n').filter { it.isNotEmpty() }
    }

    fun readBytes(runId: String): ByteArray = file(runId).readBytes()

    fun files(): List<File> {
        val found = dir.listFiles() ?: return emptyList()
        return found.filter { it.isFile && isWalkName(it.name) }.sortedBy { it.name }
    }
}

class WalkRecorder(
    private val runs: DirectoryRuns,
    private val catalog: LevelCatalog,
    val deviceId: String,
    private val newRunId: () -> String = { UUID.randomUUID().toString() },
    private val steps: StepTracker = StepTracker(),
) {
    var openRunId: String? = null
        private set
    var levelId: String? = null
        private set
    var scanLines: Int = 0
        private set
    var observations: Int = 0
        private set
    @Volatile var scanTimeouts: Int = 0
        private set
    @Volatile var scanRefusals: Int = 0
        private set
    private val distinct = linkedSetOf<String>()
    private val markNotes = mutableListOf<MarkNote>()
    private var latest = emptyList<BssidObs>()
    private var seq = 0
    private var sink: LineSink? = null
    private val trail = ArrayList<RecordedLine>()
    private val marksBySeq = HashMap<Int, OpenMark>()
    private val prompt = LevelPromptDetector()
    private var lastPressure: Pair<Double, Double>? = null
    var promptOpen: Boolean = false
        private set

    val distinctBssids: Int get() = distinct.size
    val marks: List<MarkNote> get() = markNotes.toList()
    val latestScan: List<BssidObs> get() = latest

    @Synchronized
    fun levels(): List<LevelEntry> = catalog.all()

    /** Stores the file bytes as they are. Does not open a run or change the device id. */
    @Synchronized
    fun importFile(bytes: ByteArray, dest: File) {
        importRecording(bytes, catalog, dest)
    }

    @Synchronized
    fun createLevel(label: String?): String {
        val id = UUID.randomUUID().toString()
        catalog.add(id, label)
        return id
    }

    /** Selects an existing catalog id. Writes a level line only while a run is open. */
    @Synchronized
    fun chooseLevel(id: String, answerPrompt: Boolean, clocks: Clocks?, label: String? = null) {
        catalog.add(id, label)
        levelId = id
        if (answerPrompt) {
            val last = lastPressure
            prompt.rearm(last?.first ?: 0.0, last?.second)
            promptOpen = false
        }
        if (sink != null) writeLevel(checkNotNull(clocks))
    }

    @Synchronized
    fun start(level: String, info: RunInfo, clocks: Clocks, association: Association? = null) {
        check(sink == null) { "a run is already open" }
        steps.reset()
        levelId = level
        val run = newRunId()
        openRunId = run
        seq = 0
        scanLines = 0
        observations = 0
        scanTimeouts = 0
        scanRefusals = 0
        distinct.clear()
        markNotes.clear()
        latest = emptyList()
        trail.clear()
        marksBySeq.clear()
        prompt.rearm(0.0, null)
        promptOpen = false
        lastPressure = null
        sink = runs.open(run)
        append("run", clocks, runInfo = info, association = association)
        writeLevel(clocks)
    }

    @Synchronized
    fun onPressure(tSeconds: Double, hpa: Double): Boolean {
        if (sink == null) return false
        lastPressure = tSeconds to hpa
        val opened = prompt.sample(tSeconds, hpa)
        if (opened) promptOpen = true
        return opened
    }

    @Synchronized
    fun noteSteps(raw: Long, headingRad: Double?): StepSample? {
        val level = levelId ?: return null
        if (sink == null) return null
        return steps.sample(level, raw, headingRad)
    }

    fun currentSteps(raw: Long, headingRad: Double?): StepSample? = noteSteps(raw, headingRad)

    @Synchronized
    fun addScan(
        clocks: Clocks,
        bssids: List<BssidObs>,
        location: LocationSnapshot?,
        association: Association? = null,
        cached: Boolean? = null,
        resultsUpdated: Boolean? = null,
        requestedUs: Long? = null,
    ): Int {
        check(sink != null) { "no open run" }
        scanLines += 1
        observations += bssids.size
        latest = bssids.toList()
        bssids.forEach { distinct += it.bssid }
        return append(
            "scan",
            clocks,
            bssids = bssids,
            location = location,
            promptFlag = promptOpen,
            association = association,
            cached = cached,
            resultsUpdated = resultsUpdated,
            requestedUs = requestedUs,
        )
    }

    @Synchronized
    fun addScanAttempt(
        clocks: Clocks,
        outcome: String,
        throttled: Boolean,
        association: Association?,
        scanTimeoutMs: Long? = null,
        requestedUs: Long? = null,
    ): Int {
        check(sink != null) { "no open run" }
        if (outcome == "timeout") scanTimeouts += 1
        if (outcome == "refused") scanRefusals += 1
        return append(
            "scan_attempt",
            clocks,
            association = association,
            outcome = outcome,
            throttled = throttled,
            scanTimeoutMs = scanTimeoutMs,
            requestedUs = requestedUs,
        )
    }

    @Synchronized
    fun addAssociation(clocks: Clocks, association: Association): Int {
        check(sink != null) { "no open run" }
        return append("association", clocks, association = association)
    }

    @Synchronized
    fun addPosition(clocks: Clocks, location: LocationSnapshot?): Int {
        check(sink != null) { "no open run" }
        return append("position", clocks, location = location)
    }

    /** The trail snapshot whose position lines bracket [timeUs] on the open level, or null. */
    @Synchronized
    fun bracketSnapshot(timeUs: Long): LocationSnapshot? {
        val level = levelId ?: return null
        return trailAt(trail, level, timeUs, useStoredMap = false)?.snapshot
    }

    @Synchronized
    fun addRtt(clocks: Clocks, bssid: String, fix: RttFix, location: LocationSnapshot?): Int {
        check(sink != null) { "no open run" }
        return append("rtt", clocks, rttBssid = bssid, rtt = fix, location = location)
    }

    @Synchronized
    fun addBle(clocks: Clocks, sighting: BleSighting, location: LocationSnapshot?): Int {
        check(sink != null) { "no open run" }
        return append("ble", clocks, location = location, bleSighting = sighting)
    }

    @Synchronized
    fun addUwb(clocks: Clocks, sighting: UwbSighting): Int {
        check(sink != null) { "no open run" }
        return append("uwb", clocks, uwbResult = sighting)
    }

    @Synchronized
    fun addUwbState(clocks: Clocks, ranging: Boolean): Int {
        check(sink != null) { "no open run" }
        return append("uwb_state", clocks, uwbRanging = ranging)
    }

    @Synchronized
    fun addMark(
        clocks: Clocks,
        label: String?,
        location: LocationSnapshot?,
        markBssid: String? = null,
        lldp: LldpId? = null,
    ): Int {
        check(sink != null) { "no open run" }
        val clean = label?.takeIf { it.isNotBlank() }
        val trimmed = markBssid?.trim()?.takeIf { it.isNotEmpty() }
        val bssid = trimmed?.takeUnless { it.equals(REDACTED_BSSID, ignoreCase = true) }
        val id = lldp?.stored()
        markNotes += MarkNote(clean ?: "", bssid)
        return append(
            "mark",
            clocks,
            markLabel = clean,
            markBssid = bssid,
            location = location,
            promptFlag = promptOpen,
            lldpChassis = id?.chassis,
            lldpPort = id?.port,
            lldpSystem = id?.system,
        )
    }

    /**
     * A listen result, not a mark. [bssid] is the associated BSSID.
     * [location] is the trail snapshot. Omits mark_seq.
     */
    @Synchronized
    fun addHeardLldp(clocks: Clocks, bssid: String, lldp: LldpId, location: LocationSnapshot?): Int? {
        val id = lldp.stored() ?: return null
        val mac = realMac(bssid) ?: return null
        check(sink != null) { "no open run" }
        return append(
            "lldp",
            clocks,
            markBssid = mac,
            location = location,
            lldpChassis = id.chassis,
            lldpPort = id.port,
            lldpSystem = id.system,
        )
    }

    /** A later LLDP result for [markSeq]. Copies that mark's place and BSSID. Omits [markSeq]. */
    @Synchronized
    fun addLldp(clocks: Clocks, markSeq: Int, lldp: LldpId): Int? {
        val id = lldp.stored() ?: return null
        check(sink != null) { "no open run" }
        val mark = marksBySeq[markSeq]
        return append(
            "lldp",
            clocks,
            markBssid = mark?.bssid,
            location = mark?.location,
            lldpChassis = id.chassis,
            lldpPort = id.port,
            lldpSystem = id.system,
            levelOverride = mark?.level,
        )
    }

    @Synchronized
    fun close() {
        val open = sink ?: return
        open.close()
        sink = null
        openRunId = null
        promptOpen = false
        trail.clear()
        marksBySeq.clear()
    }

    private fun writeLevel(clocks: Clocks) {
        append("level", clocks, levelLabel = levelId?.let { catalog.label(it) })
    }

    private fun append(
        type: String,
        clocks: Clocks,
        runInfo: RunInfo? = null,
        levelLabel: String? = null,
        markLabel: String? = null,
        markBssid: String? = null,
        bssids: List<BssidObs>? = null,
        location: LocationSnapshot? = null,
        promptFlag: Boolean = false,
        association: Association? = null,
        cached: Boolean? = null,
        resultsUpdated: Boolean? = null,
        outcome: String? = null,
        throttled: Boolean? = null,
        scanTimeoutMs: Long? = null,
        scanSeq: Int? = null,
        rttBssid: String? = null,
        rtt: RttFix? = null,
        uwbResult: UwbSighting? = null,
        uwbRanging: Boolean? = null,
        lldpChassis: String? = null,
        lldpPort: String? = null,
        lldpSystem: String? = null,
        markSeq: Int? = null,
        requestedUs: Long? = null,
        bleSighting: BleSighting? = null,
        levelOverride: String? = null,
    ): Int {
        val sink = checkNotNull(this.sink)
        val level = levelOverride ?: checkNotNull(levelId)
        val run = checkNotNull(openRunId)
        seq += 1
        val line = RecordedLine(
            seq = seq,
            type = type,
            device = deviceId,
            run = run,
            level = level,
            clocks = clocks,
            levelPrompt = if (promptFlag && (type == "scan" || type == "mark")) true else null,
            runInfo = runInfo,
            levelLabel = levelLabel?.takeIf { it.isNotBlank() },
            markLabel = markLabel,
            markBssid = markBssid,
            bssids = bssids,
            location = location,
            association = association,
            cached = cached,
            resultsUpdated = resultsUpdated,
            outcome = outcome,
            throttled = throttled,
            scanTimeoutMs = scanTimeoutMs,
            scanSeq = scanSeq,
            rttBssid = rttBssid,
            rtt = rtt,
            uwbResult = uwbResult,
            uwbRanging = uwbRanging,
            lldpChassis = lldpChassis,
            lldpPort = lldpPort,
            lldpSystem = lldpSystem,
            markSeq = markSeq,
            requestedUs = requestedUs,
            bleSighting = bleSighting,
        )
        if (type == "position") trail += line
        if (type == "mark") marksBySeq[seq] = OpenMark(level, location, markBssid)
        sink.appendLine(line.text())
        return seq
    }

    private class OpenMark(val level: String, val location: LocationSnapshot?, val bssid: String?)
}

fun importRecording(bytes: ByteArray, catalog: LevelCatalog, dest: File) {
    dest.parentFile?.mkdirs()
    dest.writeBytes(bytes)
    for (line in parseWalkText(bytes.toString(Charsets.UTF_8))) {
        val label = if (line.type == "level") line.levelLabel else null
        catalog.add(line.level, label)
    }
}

/** Reads a walk. A torn last line is skipped. Earlier lines still load. */
fun parseWalkText(text: String): List<RecordedLine> {
    val rows = text.split('\n').toMutableList()
    while (rows.lastOrNull()?.isBlank() == true) rows.removeAt(rows.lastIndex)
    if (rows.isEmpty()) return emptyList()
    val out = ArrayList<RecordedLine>(rows.size)
    for (i in rows.indices) {
        val row = rows[i]
        if (row.isBlank()) continue
        try {
            out.add(RecordedLine.parse(row))
        } catch (_: Exception) {
            if (i != rows.lastIndex) continue
        }
    }
    return out
}

data class MarkNote(val label: String, val bssid: String?)

fun isWalkName(name: String): Boolean {
    val lower = name.lowercase()
    return lower.endsWith(".json") || lower.endsWith(".jsonl")
}

/** Names of walk files in a JSONL or JSON file, or inside a zip. Other entries are left out. */
fun listWalkNames(fileName: String, bytes: ByteArray): List<String> {
    val lower = fileName.lowercase()
    if (isWalkName(lower)) {
        return if (parseWalkText(bytes.toString(Charsets.UTF_8)).isNotEmpty()) listOf(fileName) else emptyList()
    }
    if (!lower.endsWith(".zip")) return emptyList()
    val names = ArrayList<String>()
    ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
        var entry = zip.nextEntry
        while (entry != null) {
            val name = entry.name
            if (!entry.isDirectory && isWalkName(name) && !name.startsWith("__MACOSX")) {
                val body = zip.readBytes()
                if (parseWalkText(body.toString(Charsets.UTF_8)).isNotEmpty()) names.add(name)
            }
            zip.closeEntry()
            entry = zip.nextEntry
        }
    }
    return names
}
