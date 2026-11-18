package com.davidlang.wifimapper

import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.util.ArrayDeque
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.zip.ZipInputStream
import kotlin.math.hypot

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
    fun sync()
    fun pendingCount(): Int
    fun close()
}

class FileLineSink(file: File) : LineSink {
    private val stream = FileOutputStream(file, true)
    private val pending = ArrayList<String>()
    private val lock = Any()
    @Volatile private var closed = false
    private val syncThreadName = "walk-sync-" + System.identityHashCode(this)
    private val io = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, syncThreadName).apply { isDaemon = true }
    }

    override fun appendLine(text: String) {
        synchronized(lock) {
            check(!closed)
            pending.add(text)
        }
    }

    override fun pendingCount(): Int = synchronized(lock) { pending.size }

    /** Flush and fsync. Not the recorder lock, and not the caller's thread when that thread is not the sync thread. */
    override fun sync() {
        if (closed) return
        try {
            runSync {
                synchronized(lock) {
                    if (!closed) writePendingLocked()
                }
            }
        } catch (_: RejectedExecutionException) {
        }
    }

    override fun close() {
        if (closed) return
        try {
            runSync {
                synchronized(lock) {
                    if (closed) return@runSync
                    writePendingLocked()
                    stream.close()
                    closed = true
                }
            }
        } catch (_: RejectedExecutionException) {
        }
        io.shutdown()
    }

    private fun writePendingLocked() {
        for (text in pending) {
            stream.write(text.toByteArray(Charsets.UTF_8))
            stream.write('\n'.code)
        }
        pending.clear()
        stream.flush()
        try {
            stream.fd.sync()
        } catch (_: Exception) {
        }
    }

    private fun runSync(block: () -> Unit) {
        if (Thread.currentThread().name == syncThreadName) {
            block()
        } else {
            io.submit(block).get()
        }
    }
}

class DirectoryRuns(val dir: File) {
    private val openSinks = HashMap<String, FileLineSink>()

    fun file(runId: String): File = File(dir, "$runId.jsonl")

    fun open(runId: String): FileLineSink {
        dir.mkdirs()
        val sink = FileLineSink(file(runId))
        synchronized(openSinks) { openSinks[runId] = sink }
        return sink
    }

    fun release(runId: String) {
        synchronized(openSinks) { openSinks.remove(runId) }
    }

    fun readLines(runId: String): List<String> {
        synchronized(openSinks) { openSinks[runId] }?.sync()
        val f = file(runId)
        if (!f.isFile) return emptyList()
        return f.readText(Charsets.UTF_8).split('\n').filter { it.isNotEmpty() }
    }

    fun readBytes(runId: String): ByteArray {
        synchronized(openSinks) { openSinks[runId] }?.sync()
        return file(runId).readBytes()
    }

    fun files(): List<File> {
        val found = dir.listFiles() ?: return emptyList()
        return found.filter { it.isFile && isWalkName(it.name) }.sortedBy { it.name }
    }
}

/** Open-run lines plus the in-memory placement the live map draws. */
data class LiveWalk(
    val lines: List<RecordedLine>,
    val index: PlacementIndex?,
    val drawn: Map<StretchRef, StretchPlacement>,
)

/** Recent compass headings kept so an anchor can store the spread at that moment. */
private const val FIELD_HEADING_CAP = 32

class WalkRecorder(
    private val runs: DirectoryRuns,
    private val catalog: LevelCatalog,
    val deviceId: String,
    private val newRunId: () -> String = { UUID.randomUUID().toString() },
    private val steps: StepTracker = StepTracker(),
) {
    private val drift = DriftMeter()
    private val gpsOrigins = HashMap<String, Fix>()
    private val originNoted = HashSet<String>()
    private var originToWrite: String? = null
    var stepDriftLimitM: Double = WalkConstants.STEP_DRIFT_M
        private set
    var gpsAnchorLimit: () -> Double = { WalkConstants.GPS_ANCHOR_ACCURACY_M }
    var placeSettings: () -> PlaceSettings = {
        PlaceSettings(gpsAnchorM = gpsAnchorLimit(), stepDriftM = stepDriftLimitM)
    }
    private val venueMaps = HashMap<String, VenueMap>()
    private var venueLive: VenueStamp? = null
    var venueForLevel: (String) -> VenueMap = { level ->
        synchronized(this) { venueMaps[level] ?: VenueMap.empty() }
    }
    @Volatile var fieldUt: Double? = null
    private val fieldHeadings = ArrayDeque<Double>()
    private var pendingShift: PlacementShift? = null
    private var pendingUnusedFixM: Double? = null
    private val pendingPlace = ArrayDeque<RecordedLine>()
    private val book = PlaceBook()
    @Volatile private var published = LiveWalk(emptyList(), null, emptyMap())
    @Volatile var lastPassNanos: Long = 0L
    private val lldpLock = Object()
    private val lldpInbox = ArrayDeque<RecordedLine>()
    private var lldpArmed = false
    private var placeWorker: ExecutorService? = null
    private var placeThreadName: String? = null
    private var placeGeneration = 0
    private var placeStopped = false
    private var solvingNow = false
    /** Runs on the worker, outside the recorder lock, with the new lines for this pass. */
    @Volatile var placementPassHook: ((List<RecordedLine>) -> Unit)? = null
    private val placementErrors = HashSet<String>()
    /** Fired after a pass publishes. The caller is not the recorder lock. */
    @Volatile var onPlaced: (() -> Unit)? = null
    private var anchoredGeneration: Int? = null
    var openRunId: String? = null
        private set
    var levelId: String? = null
        private set
    private var bleRecordLive = false
    private var bleAllowLive: List<String> = emptyList()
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
    private val scanLog = ArrayDeque<HeldScan>()
    var runInfo: RunInfo? = null
        private set
    @Volatile var suppressTrail: Boolean = false
    @Volatile var blePauseSnap: LocationSnapshot? = null
    private var seq = 0
    private var sink: LineSink? = null
    private val trail = ArrayList<RecordedLine>()
    private val held = ArrayList<RecordedLine>()
    private var appendedSinceLog = 0
    @Volatile var batchWindowMs: Long = WalkConstants.BLE_WINDOW_MS
        private set
    private val marksBySeq = HashMap<Int, OpenMark>()
    private val prompt = LevelPromptDetector()
    private var lastPressure: Pair<Double, Double>? = null
    var promptOpen: Boolean = false
        private set

    val distinctBssids: Int get() = distinct.size
    val marks: List<MarkNote> get() = markNotes.toList()
    val latestScan: List<BssidObs> get() = latest

    fun newestScan(): HeldScan? = synchronized(this) { scanLog.lastOrNull() }

    fun scanRecord(seq: Int): HeldScan? = synchronized(this) { scanLog.lastOrNull { it.seq == seq } }

    /** A placeable snapshot that does not reset step drift. */
    fun frozenSnapshot(location: LocationSnapshot): LocationSnapshot {
        val level = levelId ?: return location
        val gps = location.gps
        val accuracy = gps?.accuracyM
        val gpsOk = gps != null && accuracy != null && accuracy.isFinite() && accuracy <= gpsAnchorLimit()
        val tracking = location.arcore?.tracking == "TRACKING"
        val driftM = drift.meters
        val good = goodSource(tracking, location.steps != null, driftM, stepDriftLimitM, gpsOk)
        val eastNorth = if (gps != null) gpsMeters(level, gps) else null
        return location.copy(
            goodSource = good,
            stepDriftM = driftM,
            gpsEastM = eastNorth?.first ?: location.gpsEastM,
            gpsNorthM = eastNorth?.second ?: location.gpsNorthM,
        )
    }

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

    /** The list the open run is recording. Does not rewrite the run line. */
    @Synchronized
    fun setBleLive(on: Boolean, allow: List<String>) {
        bleRecordLive = on
        bleAllowLive = allow
    }

    /** Selects an existing catalog id. Writes a level line only while a run is open. */
    @Synchronized
    fun chooseLevel(
        id: String,
        answerPrompt: Boolean,
        clocks: Clocks?,
        label: String? = null,
        venue: VenueMap? = null,
        venueStamp: VenueStamp? = null,
    ) {
        catalog.add(id, label)
        levelId = id
        if (venueStamp != null) {
            venueLive = venueStamp
            venueMaps[id] = if (venueStamp.none) VenueMap.empty() else (venue ?: VenueMap.empty())
        }
        if (answerPrompt) {
            val last = lastPressure
            prompt.rearm(last?.first ?: 0.0, last?.second)
            promptOpen = false
        }
        if (sink != null) writeLevel(checkNotNull(clocks))
    }

    @Synchronized
    fun start(level: String, info: RunInfo, clocks: Clocks, association: Association? = null, venue: VenueMap = VenueMap.empty()) {
        check(sink == null) { "a run is already open" }
        steps.reset()
        drift.clear()
        gpsOrigins.clear()
        originNoted.clear()
        originToWrite = null
        anchoredGeneration = null
        fieldUt = null
        fieldHeadings.clear()
        pendingShift = null
        pendingUnusedFixM = null
        stepDriftLimitM = info.stepDriftM ?: WalkConstants.STEP_DRIFT_M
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
        scanLog.clear()
        val stamped = info.copy(
            placeWriteM = info.placeWriteM ?: PLACE_WRITE_M,
            placeWriteYawDeg = info.placeWriteYawDeg ?: PLACE_WRITE_YAW_DEG,
            placeWriteScale = info.placeWriteScale ?: PLACE_WRITE_SCALE,
        )
        runInfo = stamped
        suppressTrail = false
        placementErrors.clear()
        blePauseSnap = null
        trail.clear()
        held.clear()
        appendedSinceLog = 0
        batchWindowMs = info.bleWindowMs?.takeIf { it > 0L } ?: WalkConstants.BLE_WINDOW_MS
        marksBySeq.clear()
        prompt.rearm(0.0, null)
        promptOpen = false
        lastPressure = null
        venueMaps.clear()
        venueLive = VenueStamp.from(stamped)
        placeStopped = false
        pendingPlace.clear()
        book.clear()
        published = LiveWalk(held, null, emptyMap())
        lastPassNanos = 0L
        solvingNow = false
        val stamp = venueLive
        if (stamp != null) venueMaps[level] = if (stamp.none) VenueMap.empty() else venue
        sink = runs.open(run)
        append("run", clocks, runInfo = stamped, association = association)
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
        val sample = steps.sample(level, raw, headingRad)
        drift.onStep(level, sample)
        return sample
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
        val level = levelId
        val venue = if (level != null) venueForLevel(level) else VenueMap.empty()
        val judged = bssids.map { judgeBeaconPosition(it, level, catalog.all(), venue) }
        observations += judged.size
        latest = judged
        judged.forEach { distinct += it.bssid }
        val written = append(
            "scan",
            clocks,
            bssids = judged,
            location = location,
            promptFlag = promptOpen,
            association = association,
            cached = cached,
            resultsUpdated = resultsUpdated,
            requestedUs = requestedUs,
        )
        val elapsed = try {
            SystemClock.elapsedRealtime()
        } catch (_: Throwable) {
            0L
        }
        scanLog.addLast(HeldScan(written, elapsed, judged))
        while (scanLog.size > 8) scanLog.removeFirst()
        return written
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

    /** One GNSS epoch. Azimuth and elevation stay off the line. */
    @Synchronized
    fun addGnss(clocks: Clocks, fix: GnssFix): Int {
        check(sink != null) { "no open run" }
        return append("gnss", clocks, location = LocationSnapshot(gnss = fix))
    }

    /** One RTCM message, or one refusal. The password is not a field. */
    @Synchronized
    fun addRtcm(
        clocks: Clocks,
        receivedMs: Long,
        ageMs: Long?,
        payloadHex: String?,
        error: String?,
        gga: String? = null,
    ): Int {
        check(sink != null) { "no open run" }
        return append(
            "rtcm",
            clocks,
            rtcmReceivedMs = receivedMs,
            rtcmAgeMs = ageMs,
            payloadHex = payloadHex,
            rtcmError = error,
            rtcmGga = gga,
        )
    }

    /** A code-differential GPS fix. The Android fix on position lines is left as it is. */
    @Synchronized
    fun addDifferential(clocks: Clocks, fix: Fix, pose: LocationSnapshot): Int {
        check(sink != null) { "no open run" }
        return append("gps", clocks, location = pose.copy(gps = fix, gnss = null))
    }

    /** One magnetic north anchor for this ARCore generation. A repeat generation writes nothing. */
    @Synchronized
    fun addAnchor(clocks: Clocks, generation: Int, heading: Double?, headingAccuracyRad: Double?): Int? {
        check(sink != null) { "no open run" }
        if (anchoredGeneration == generation) return null
        val source = if (anchoredGeneration == null) "start" else "magnetic"
        anchoredGeneration = generation
        val field = fieldUt?.takeIf { it.isFinite() }
        val spread = fieldSpreadNow(heading)
        return append(
            "anchor",
            clocks,
            anchor = NorthAnchor(generation, heading, "magnetic", source, headingAccuracyRad, field, spread),
        )
    }

    fun latestPosition(): RecordedLine? = synchronized(this) { trail.lastOrNull() }

    /** Hint for an unplaced stretch. It does not clear a lost-position screen. */
    fun nearHint(): String? = synchronized(this) {
        val level = levelId ?: return null
        val run = openRunId ?: return null
        val drawn = published.drawn
        val latest = trail.lastOrNull()
        val frame = if (latest != null) looseFrame(latest) else null
        if (frame != null) {
            val placed = drawn[StretchRef(run, level, frame)]
            if (placed != null && placed.grade == GRADE_UNPLACED && !placed.nearLabel.isNullOrBlank()) {
                return placed.nearLabel
            }
        }
        var label: String? = null
        var version = -1
        for ((key, placement) in drawn) {
            if (key.level != level || key.run != run) continue
            if (placement.grade != GRADE_UNPLACED) continue
            val near = placement.nearLabel ?: continue
            if (placement.version >= version) {
                version = placement.version
                label = near
            }
        }
        return label
    }

    /** True when a position line exists and it has no good source. No position line is not lost. */
    fun positionLost(): Boolean {
        val latest = latestPosition() ?: return false
        return latest.location?.goodSource == null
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

    /** One batch line. No location snapshot. An empty window writes nothing. */
    @Synchronized
    fun addBleBatch(clocks: Clocks, ads: List<BleSighting>, location: LocationSnapshot? = null): Int? {
        check(sink != null) { "no open run" }
        if (ads.isEmpty()) return null
        return append("ble", clocks, location = location, bleAds = ads)
    }

    /** A scan failure or a screen change. Not an advertisement. */
    @Synchronized
    fun addBleState(clocks: Clocks, reason: String? = null, error: Int? = null): Int {
        check(sink != null) { "no open run" }
        return append("ble_state", clocks, bleReason = reason, bleError = error)
    }

    @Synchronized
    fun addUwb(clocks: Clocks, sighting: UwbSighting): Int {
        check(sink != null) { "no open run" }
        return append("uwb", clocks, uwbResult = sighting, location = bracketSnapshot(clocks.monoUs))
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
        scanSeq: Int? = null,
        scanAgeMs: Long? = null,
        proposedBssid: String? = null,
        chosenBssid: String? = null,
        markOverride: Boolean? = null,
        identityMethod: String? = null,
        moved: Boolean? = null,
        bssidMismatch: Boolean? = null,
        outcome: String? = null,
        candidates: List<AtApCandidate>? = null,
        posStart: LocationSnapshot? = null,
        rank: String? = null,
        rdns: String? = null,
        rdnsOutcome: String? = null,
        rdnsReason: String? = null,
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
            outcome = outcome,
            scanSeq = scanSeq,
            lldpChassis = id?.chassis,
            lldpPort = id?.port,
            lldpSystem = id?.system,
            scanAgeMs = scanAgeMs,
            proposedBssid = proposedBssid,
            chosenBssid = chosenBssid,
            markOverride = markOverride,
            identityMethod = identityMethod,
            moved = moved,
            bssidMismatch = bssidMismatch,
            candidates = candidates,
            posStart = posStart,
            rank = rank,
            rdns = rdns,
            rdnsOutcome = rdnsOutcome,
            rdnsReason = rdnsReason,
        )
    }

    /**
     * A listen result, not a mark. [bssid] is the network the frame was heard on.
     * [src] is the sender and is not stored as the BSSID. Omits mark_seq.
     */
    @Synchronized
    fun addHeardLldp(
        clocks: Clocks,
        bssid: String,
        lldp: LldpId,
        location: LocationSnapshot?,
        iface: String? = null,
        src: String? = null,
        ssid: String? = null,
    ): Int? {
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
            lldpIface = iface?.trim()?.takeIf { it.isNotEmpty() },
            lldpSrc = src?.trim()?.lowercase()?.takeIf { it.isNotEmpty() },
            lldpSsid = unquotedSsid(ssid),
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

    /** Lines already appended for the open run. The live map reads this and not the file. */
    fun recordedLines(): List<RecordedLine> = synchronized(this) { held.toList() }

    /** Published draw state. Does not copy the walk and does not wait for a pass. */
    fun liveWalk(): LiveWalk = published

    /**
     * The next lldp line appended after this call, or null when [timeoutMs] expires.
     * Does not read the walk.
     */
    fun awaitNextLldp(timeoutMs: Long): RecordedLine? {
        val deadline = System.nanoTime() + timeoutMs.coerceAtLeast(0L) * 1_000_000L
        synchronized(lldpLock) {
            lldpInbox.clear()
            lldpArmed = true
            try {
                while (lldpInbox.isEmpty() && lldpArmed) {
                    val left = deadline - System.nanoTime()
                    if (left <= 0L) return null
                    val ms = left / 1_000_000L
                    val ns = (left % 1_000_000L).toInt()
                    try {
                        lldpLock.wait(ms, ns)
                    } catch (_: InterruptedException) {
                        return null
                    }
                }
                if (lldpInbox.isEmpty()) return null
                return lldpInbox.removeFirst()
            } finally {
                lldpArmed = false
                lldpInbox.clear()
            }
        }
    }

    /** Wakes [awaitNextLldp] so a stopped recorder does not keep the caller waiting. */
    fun wakeLldp() {
        synchronized(lldpLock) {
            lldpArmed = false
            lldpLock.notifyAll()
        }
    }

    /** Wait until the placement worker has published every line already appended. Not for the UI thread. */
    fun joinPlacement() {
        synchronized(this) {
            if (Thread.currentThread().name == placeThreadName) return
            while (pendingPlace.isNotEmpty() || solvingNow) {
                if (placeStopped && !solvingNow) return
                val worker = placeWorker
                if (worker == null || worker.isShutdown) return
                (this as Object).wait()
            }
        }
    }

    fun noteFieldUt(ut: Double) {
        if (ut.isFinite() && ut >= 0.0) fieldUt = ut
    }

    /** One compass heading. The anchor stores the spread of the recent headings. */
    fun noteHeading(heading: Double) {
        if (!heading.isFinite()) return
        synchronized(this) {
            fieldHeadings.addLast(heading)
            while (fieldHeadings.size > FIELD_HEADING_CAP) fieldHeadings.removeFirst()
        }
    }

    private fun fieldSpreadNow(heading: Double?): Double? {
        val sample = ArrayList<Double>(fieldHeadings.size + 1)
        sample.addAll(fieldHeadings)
        if (heading != null && heading.isFinite()) sample.add(heading)
        return headingSpread(sample)
    }

    fun takeMapShift(): PlacementShift? = synchronized(this) {
        val shift = pendingShift
        pendingShift = null
        shift
    }

    /** Meters of a GPS fix left unused because the new grade was lower. One take clears it. */
    fun takeUnusedFixM(): Double? = synchronized(this) {
        val meters = pendingUnusedFixM
        pendingUnusedFixM = null
        meters
    }

    fun takeAppended(): Int = synchronized(this) {
        val count = appendedSinceLog
        appendedSinceLog = 0
        count
    }

    fun unflushedLines(): Int {
        val open = synchronized(this) { sink } ?: return 0
        return open.pendingCount()
    }

    /** Fsync off the recorder lock. The sink does the sync off the main thread. */
    fun syncToDisk() {
        val open = synchronized(this) { sink } ?: return
        open.sync()
    }

    fun close() {
        synchronized(this) {
            placeStopped = true
            placeGeneration += 1
            pendingPlace.clear()
            (this as Object).notifyAll()
        }
        wakeLldp()
        joinPlacement()
        val closing = synchronized(this) {
            val open = sink ?: return@synchronized null
            val run = openRunId
            sink = null
            openRunId = null
            promptOpen = false
            trail.clear()
            held.clear()
            marksBySeq.clear()
            pendingPlace.clear()
            book.clear()
            published = LiveWalk(emptyList(), null, emptyMap())
            open to run
        }
        wakeLldp()
        if (closing != null) {
            closing.first.close()
            val run = closing.second
            if (run != null) runs.release(run)
        }
        placeWorker?.shutdownNow()
        placeWorker = null
    }

    private fun writeLevel(clocks: Clocks) {
        val id = levelId
        val origin = if (id != null) gpsOrigins[id] else null
        val allow = if (bleRecordLive) bleAllowLive else null
        append(
            "level",
            clocks,
            levelLabel = id?.let { catalog.label(it) },
            bleAllow = allow,
            bleReason = bleNoListReason(bleRecordLive, bleAllowLive),
            levelBleRecord = bleRecordLive,
            gpsOriginLat = origin?.lat,
            gpsOriginLon = origin?.lon,
        )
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
        lldpIface: String? = null,
        lldpSrc: String? = null,
        lldpSsid: String? = null,
        markSeq: Int? = null,
        requestedUs: Long? = null,
        bleSighting: BleSighting? = null,
        bleAds: List<BleSighting>? = null,
        bleReason: String? = null,
        bleError: Int? = null,
        levelOverride: String? = null,
        bleAllow: List<String>? = null,
        anchor: NorthAnchor? = null,
        placement: StretchPlacement? = null,
        scanAgeMs: Long? = null,
        proposedBssid: String? = null,
        chosenBssid: String? = null,
        markOverride: Boolean? = null,
        identityMethod: String? = null,
        moved: Boolean? = null,
        bssidMismatch: Boolean? = null,
        candidates: List<AtApCandidate>? = null,
        posStart: LocationSnapshot? = null,
        rank: String? = null,
        rdns: String? = null,
        rdnsOutcome: String? = null,
        rdnsReason: String? = null,
        rtcmReceivedMs: Long? = null,
        rtcmAgeMs: Long? = null,
        payloadHex: String? = null,
        rtcmError: String? = null,
        rtcmGga: String? = null,
        gpsOriginLat: Double? = null,
        gpsOriginLon: Double? = null,
        levelBleRecord: Boolean? = null,
        errorClass: String? = null,
        errorText: String? = null,
    ): Int {
        val sink = checkNotNull(this.sink)
        val level = levelOverride ?: checkNotNull(levelId)
        val run = checkNotNull(openRunId)
        val venueStamp = if (type == "level") venueLive else null
        val stamped = if (type == "anchor" || type == "placement" || type == "gnss" || type == "rtcm") {
            location
        } else {
            stamp(type, location)
        }
        val unplaced = if (type == "scan" || type == "mark" || type == "rtt") {
            if (stamped?.goodSource == null) true else null
        } else {
            null
        }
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
            location = stamped,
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
            lldpIface = lldpIface,
            lldpSrc = lldpSrc,
            lldpSsid = lldpSsid,
            markSeq = markSeq,
            requestedUs = requestedUs,
            bleSighting = bleSighting,
            bleAds = bleAds,
            bleReason = bleReason,
            bleError = bleError,
            bleAllow = bleAllow,
            unplaced = unplaced,
            anchor = anchor,
            placement = placement,
            scanAgeMs = scanAgeMs,
            proposedBssid = proposedBssid,
            chosenBssid = chosenBssid,
            rank = rank,
            markOverride = markOverride,
            identityMethod = identityMethod,
            moved = moved,
            bssidMismatch = bssidMismatch,
            candidates = candidates,
            posStart = posStart,
            rdns = rdns,
            rdnsOutcome = rdnsOutcome,
            rdnsReason = rdnsReason,
            rtcmReceivedMs = rtcmReceivedMs,
            rtcmAgeMs = rtcmAgeMs,
            payloadHex = payloadHex,
            rtcmError = rtcmError,
            rtcmGga = rtcmGga,
            venueId = if (venueStamp != null && venueStamp.none) null else venueStamp?.id,
            venueName = if (venueStamp != null && venueStamp.none) null else venueStamp?.name,
            venueSavedMs = if (venueStamp != null && venueStamp.none) null else venueStamp?.savedMs,
            venueSource = if (venueStamp != null && venueStamp.none) null else venueStamp?.source,
            venueNone = if (venueStamp?.none == true) true else null,
            gpsOriginLat = if (type == "level") gpsOriginLat else null,
            gpsOriginLon = if (type == "level") gpsOriginLon else null,
            levelBleRecord = if (type == "level") levelBleRecord else null,
            errorClass = if (type == "placement_error") errorClass else null,
            errorText = if (type == "placement_error") errorText else null,
        )
        if (type == "position") trail += line
        if (type == "mark") marksBySeq[seq] = OpenMark(level, stamped, markBssid)
        held += line
        appendedSinceLog += 1
        sink.appendLine(line.text())
        if (type == "lldp") noteLldp(line)
        if (type != "level" && originToWrite == level && originNoted.add(level)) {
            originToWrite = null
            writeLevel(clocks)
        }
        if (type in setOf("position", "mark", "anchor", "scan", "rtt", "uwb", "gps")) {
            schedulePlacement(line)
        }
        return line.seq
    }

    private fun noteLldp(line: RecordedLine) {
        synchronized(lldpLock) {
            if (!lldpArmed) return
            lldpInbox.add(line)
            lldpLock.notifyAll()
        }
    }

    private fun schedulePlacement(line: RecordedLine) {
        if (placeStopped || sink == null) return
        pendingPlace.add(line)
        startPlaceWorker()
        (this as Object).notifyAll()
    }

    private fun startPlaceWorker() {
        val existing = placeWorker
        if (existing != null && !existing.isShutdown) return
        val name = "walk-place"
        placeThreadName = name
        val generation = placeGeneration
        val worker = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, name).apply { isDaemon = true }
        }
        placeWorker = worker
        worker.execute { placeLoop(generation) }
    }

    private class PlacePass(
        val batch: List<RecordedLine>,
        val fast: Boolean,
        val snapshot: List<RecordedLine>?,
        val venues: Map<String, VenueMap>,
        val settings: PlaceSettings,
        val prevDrawn: Map<StretchRef, StretchPlacement>,
    )

    private fun placeLoop(generation: Int) {
        while (true) {
            val job = synchronized(this) {
                if (generation != placeGeneration) return
                while (pendingPlace.isEmpty() && !placeStopped && generation == placeGeneration) {
                    try {
                        (this as Object).wait()
                    } catch (_: InterruptedException) {
                        if (generation != placeGeneration || (placeStopped && pendingPlace.isEmpty())) return
                    }
                }
                if (generation != placeGeneration) return
                if (placeStopped && pendingPlace.isEmpty()) return
                val batch = ArrayList<RecordedLine>(pendingPlace.size)
                while (pendingPlace.isNotEmpty()) batch.add(pendingPlace.removeFirst())
                val levels = HashSet(book.levels())
                for (line in batch) levels.add(line.level)
                val venues = HashMap<String, VenueMap>(levels.size)
                for (level in levels) venues[level] = venueForLevel(level)
                val fast = book.canFast(batch, venues)
                val prevDrawn = HashMap(book.drawn)
                book.note(batch)
                val snapshot = if (fast) null else ArrayList(held)
                solvingNow = true
                PlacePass(batch, fast, snapshot, venues, placeSettings(), prevDrawn)
            }
            var notify: (() -> Unit)? = null
            try {
                placementPassHook?.invoke(job.batch)
                val started = System.nanoTime()
                val touched = if (job.fast) {
                    book.fast(job.batch, job.settings)
                } else {
                    book.full(job.snapshot ?: emptyList(), job.batch, job.venues, job.settings)
                }
                lastPassNanos = System.nanoTime() - started
                synchronized(this) {
                    if (sink != null) publishDrawn(job, touched.drawn)
                    solvingNow = false
                    (this as Object).notifyAll()
                    notify = onPlaced
                }
            } catch (t: Throwable) {
                synchronized(this) {
                    val name = t.javaClass.name
                    if (placementErrors.add(name)) {
                        val clocks = job.batch.lastOrNull()?.clocks ?: Clocks(0L, 0L)
                        append(
                            "placement_error",
                            clocks,
                            errorClass = name,
                            errorText = t.message,
                        )
                    }
                    solvingNow = false
                    (this as Object).notifyAll()
                }
            }
            notify?.invoke()
        }
    }

    private fun publishDrawn(job: PlacePass, drawn: Map<StretchRef, StretchPlacement>) {
        val clocks = job.batch.lastOrNull()?.clocks ?: return
        val info = runInfo
        val writeM = info?.placeWriteM ?: PLACE_WRITE_M
        val writeYaw = info?.placeWriteYawDeg ?: PLACE_WRITE_YAW_DEG
        val writeScale = info?.placeWriteScale ?: PLACE_WRITE_SCALE
        var best = pendingShift
        val keys = drawn.keys.sortedWith(compareBy<StretchRef> { it.level }.thenBy { it.frame })
        for (key in keys) {
            val placement = drawn.getValue(key)
            val prevMem = job.prevDrawn[key]
            if (prevMem != null && gradeRank(placement.grade) < gradeRank(prevMem.grade)) {
                val unused = placement.rejected.filter { it.reason == REJECT_RESIDUAL }.maxByOrNull { it.residualM }
                if (unused != null && (pendingUnusedFixM == null || unused.residualM > pendingUnusedFixM!!)) {
                    pendingUnusedFixM = unused.residualM
                }
                if (unused != null) {
                    book.drawn[key] = prevMem
                    continue
                }
            }
            if (prevMem != null && !placementChanged(prevMem, placement)) {
                book.drawn[key] = prevMem
                continue
            }
            val prevWritten = book.lastWritten[key]
            val compass = compassOf(key)
            val prevYaw = if (prevWritten == null) compass else prevWritten.yawRad ?: compass
            val nextYaw = placement.yawRad ?: compass
            if (prevMem != null) {
                val moved = shiftMeters(key, prevMem, placement)
                if (moved != null && moved > job.settings.moveNoticeM) {
                    val shift = PlacementShift(placement.frame, moved, placement.grade)
                    if (best == null || shift.meters > best.meters) best = shift
                }
            }
            val kind = placementWrite(prevWritten, placement, prevYaw, nextYaw, writeM, writeYaw, writeScale)
            val blocked = kind == PlacementWrite.REJECT && rejectWriteBlocked(book.rejectAtUtc[key], clocks.utcMs)
            if (kind == PlacementWrite.NONE || blocked) {
                book.drawn[key] = placement.copy(version = prevWritten?.version ?: 0)
                continue
            }
            val next = placement.copy(version = (prevWritten?.version ?: 0) + 1)
            book.drawn[key] = next
            book.lastWritten[key] = next
            if (kind == PlacementWrite.REJECT) book.rejectAtUtc[key] = clocks.utcMs else book.rejectAtUtc.remove(key)
            append("placement", clocks, levelOverride = key.level, placement = next)
        }
        pendingShift = best
        val index = if (book.drawn.isEmpty()) null else book.placementIndex()
        published = LiveWalk(held, index, HashMap(book.drawn))
    }

    private fun compassOf(key: StretchRef): Double {
        if (key.frame == "steps" || key.frame == "gps") return 0.0
        return book.compass[key] ?: 0.0
    }

    private fun shiftMeters(key: StretchRef, prev: StretchPlacement, next: StretchPlacement): Double? {
        val local = book.lastLocal[key] ?: return null
        val compass = compassOf(key)
        val oldYaw = prev.yawRad ?: compass
        val newYaw = next.yawRad ?: compass
        val (ox, oy) = applyPlacement(prev, local.first, local.second, oldYaw)
        val (nx, ny) = applyPlacement(next, local.first, local.second, newYaw)
        return hypot(nx - ox, ny - oy)
    }

    private fun looseFrame(line: RecordedLine): String? {
        val loc = line.location ?: return null
        val ar = loc.arcore
        if (ar != null) return "ar:" + ar.generation
        if (loc.steps != null) return "steps"
        if (loc.gpsEastM != null && loc.gpsNorthM != null) return "gps"
        return null
    }

    private fun compassYawOf(run: String, level: String, frame: String): Double {
        if (frame == "steps" || frame == "gps") return 0.0
        if (!frame.startsWith("ar:")) return 0.0
        val generation = frame.removePrefix("ar:").toIntOrNull() ?: return 0.0
        val heading = held.firstOrNull { line ->
            line.level == level && sourceRunOf(line) == run && line.anchor?.generation == generation
        }?.anchor?.heading
        return if (heading == null) 0.0 else -heading
    }

    /**
     * A position line is the live sample: it may reset drift.
     * An observation that already has a place, and every RTT snapshot, does not.
     * A bracket's good_source and gps meters stay as they are.
     */
    private fun stamp(type: String, location: LocationSnapshot?): LocationSnapshot? {
        if (location == null) return null
        val level = levelId ?: return location
        if (type != "position" && location.goodSource != null) return location
        val gps = location.gps
        val accuracy = gps?.accuracyM
        val gpsOk = gps != null && accuracy != null && accuracy.isFinite() && accuracy <= gpsAnchorLimit()
        val tracking = location.arcore?.tracking == "TRACKING"
        val driftM = drift.meters
        val good = goodSource(tracking, location.steps != null, driftM, stepDriftLimitM, gpsOk)
        if (type != "rtt" && (tracking || gpsOk)) drift.reset()
        val eastNorth = if (gps != null) gpsMeters(level, gps) else null
        return location.copy(
            goodSource = good,
            stepDriftM = driftM,
            gpsEastM = eastNorth?.first ?: location.gpsEastM,
            gpsNorthM = eastNorth?.second ?: location.gpsNorthM,
        )
    }

    private fun gpsMeters(level: String, fix: Fix): Pair<Double, Double> {
        if (level !in gpsOrigins) {
            gpsOrigins[level] = fix
            if (level !in originNoted) originToWrite = level
        }
        val origin = gpsOrigins.getValue(level)
        return localMeters(fix.lat, fix.lon, origin.lat, origin.lon)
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

data class HeldScan(val seq: Int, val elapsedMs: Long, val obs: List<BssidObs>)

internal fun walkWindowLog(linesPerSecond: Double, unflushed: Int, dropped: Long): String {
    val rate = String.format(Locale.US, "%.2f", linesPerSecond)
    return "lines/s=$rate unflushed=$unflushed dropped=$dropped"
}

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
