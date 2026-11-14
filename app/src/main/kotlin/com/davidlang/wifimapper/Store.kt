package com.davidlang.wifimapper

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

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
    private val distinct = linkedSetOf<String>()
    private val markLabels = mutableListOf<String>()
    private var seq = 0
    private var sink: LineSink? = null
    private val prompt = LevelPromptDetector()
    private var lastPressure: Pair<Double, Double>? = null
    var promptOpen: Boolean = false
        private set

    val distinctBssids: Int get() = distinct.size
    val marks: List<String> get() = markLabels.toList()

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
    fun start(level: String, info: RunInfo, clocks: Clocks) {
        check(sink == null) { "a run is already open" }
        steps.reset()
        levelId = level
        val run = newRunId()
        openRunId = run
        seq = 0
        scanLines = 0
        observations = 0
        distinct.clear()
        markLabels.clear()
        prompt.rearm(0.0, null)
        promptOpen = false
        lastPressure = null
        sink = runs.open(run)
        append("run", clocks, runInfo = info)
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
    fun addScan(clocks: Clocks, bssids: List<BssidObs>, location: LocationSnapshot?) {
        check(sink != null) { "no open run" }
        scanLines += 1
        observations += bssids.size
        bssids.forEach { distinct += it.bssid }
        append("scan", clocks, bssids = bssids, location = location, promptFlag = promptOpen)
    }

    @Synchronized
    fun addMark(clocks: Clocks, label: String?, location: LocationSnapshot?) {
        check(sink != null) { "no open run" }
        val clean = label?.takeIf { it.isNotBlank() }
        markLabels += clean ?: ""
        append("mark", clocks, markLabel = clean, location = location, promptFlag = promptOpen)
    }

    @Synchronized
    fun close() {
        val open = sink ?: return
        open.close()
        sink = null
        openRunId = null
        promptOpen = false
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
        bssids: List<BssidObs>? = null,
        location: LocationSnapshot? = null,
        promptFlag: Boolean = false,
    ) {
        val sink = checkNotNull(this.sink)
        val level = checkNotNull(levelId)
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
            bssids = bssids,
            location = location,
        )
        sink.appendLine(line.text())
    }
}

fun importRecording(bytes: ByteArray, catalog: LevelCatalog, dest: File) {
    dest.parentFile?.mkdirs()
    dest.writeBytes(bytes)
    val text = bytes.toString(Charsets.UTF_8)
    for (line in text.split('\n')) {
        if (line.isBlank()) continue
        val o = try {
            JSONObject(line)
        } catch (_: Exception) {
            continue
        }
        val level = o.optStringOrNull("level") ?: continue
        val label = if (o.optStringOrNull("type") == "level") o.optStringOrNull("level_label") else null
        catalog.add(level, label)
    }
}
