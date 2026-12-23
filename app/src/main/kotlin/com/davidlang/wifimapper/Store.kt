package com.davidlang.wifimapper

import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.ArrayDeque
import java.time.ZoneId
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import kotlin.math.hypot

data class LevelEntry(val id: String, val label: String?)

class LevelCatalog(private val file: File) {
    private val levels = linkedMapOf<String, String?>()

    init {
        if (file.isFile) {
            try {
                val arr = JSONArray(file.readText(Charsets.UTF_8))
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    levels[o.getString("id")] = o.optStringOrNull("label")
                }
            } catch (_: Throwable) {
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
        val text = arr.toString()
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(text, Charsets.UTF_8)
        if (!tmp.renameTo(file)) {
            file.writeText(text, Charsets.UTF_8)
            tmp.delete()
        }
    }
}

class DirectoryRuns(
    initial: File,
    private val attemptsRoot: File = File(initial.parentFile ?: initial, "attempts"),
    boundInitially: Boolean = true,
) {
    var dir: File = initial
        private set
    private var store: FolderIo = FileFolder(initial)
    private var bound = boundInitially
    private val openSessions = HashMap<String, WalkSession>()
    /** The walk file this process has open. Not written to preferences. */
    var sessionRunId: String? = null
        private set
    var sessionFileName: String? = null
        private set
    private var cachedRows: List<Pair<String, RunRow>>? = null

    fun live(): Boolean = bound && store.live()

    fun bind(io: FolderIo, display: File) {
        store = io
        dir = display
        bound = true
        sessionRunId = null
        sessionFileName = null
        cachedRows = null
    }

    /** Recording stays off, and the private runs folder is no longer the store. */
    fun dropStore() {
        bound = false
        sessionRunId = null
        sessionFileName = null
        cachedRows = null
        openSessions.clear()
        dir = File("/dev/null")
        store = FileFolder(dir)
    }

    fun noteSession(runId: String, fileName: String) {
        sessionRunId = runId
        sessionFileName = fileName
    }

    fun existsName(name: String): Boolean = live() && name.isNotEmpty() && store.exists(name)

    /** One official file the caller already named. Does not list the folder, read the track, or read the other walks. */
    fun readNamed(name: String): List<RecordedLine> {
        if (!existsName(name)) return emptyList()
        return readWalkBytes(store.readBytes(name), null)
    }

    fun file(runId: String): File {
        val name = fileName(runId) ?: return store.file("$runId.wm")
        return store.file(name)
    }

    fun trackFile(runId: String): File {
        val name = fileName(runId) ?: return store.file("$runId.track")
        return store.file(trackNameOf(name))
    }

    fun attemptsFile(runId: String): File = File(attemptsRoot, "$runId.attempts")

    fun documentExists(runId: String): Boolean {
        val name = fileName(runId) ?: return false
        return store.exists(name)
    }

    fun row(runId: String): RunRow? = if (live()) rows().firstOrNull { it.first == runId }?.second else null

    fun venueDir(): NamedDir = if (!live()) EmptyNamedDir else FolderNamedDir(store.subdir("venue"))

    fun open(runId: String): WalkSession {
        val name = sessionFileName.takeIf { runId == sessionRunId } ?: fileName(runId)
        check(!name.isNullOrEmpty()) { "no walk file" }
        val session = store.openSession(name)
        synchronized(openSessions) { openSessions[runId] = session }
        return session
    }

    fun release(runId: String) {
        synchronized(openSessions) { openSessions.remove(runId) }
    }

    fun allocate(runId: String, base: String): String {
        val name = uniqueWalkName(base, takenNames())
        noteSession(runId, name)
        cachedRows = null
        return name
    }

    /** Renames only a file this app created. A missing mark keeps the current name. */
    fun renameForLevels(
        runId: String,
        levels: List<Pair<String, String?>>,
        format: WalkNameFormat,
        stamp: String,
        venue: String?,
        device: String?,
        combined: Boolean,
    ) {
        if (sessionRunId != runId) return
        val current = sessionFileName ?: return
        if (!store.exists(current)) return
        val lines = try {
            readWalkBytes(store.readBytes(current), null)
        } catch (_: Exception) {
            emptyList()
        }
        if (!appCreatedOf(lines)) return
        val base = walkFileBase(format, venue, levels, stamp, device, combined)
        val name = if (stemMatches(current, base)) current else uniqueWalkName(base, takenNames(), current)
        if (name == current) return
        if (!store.rename(current, name)) return
        val oldTrack = trackNameOf(current)
        if (store.exists(oldTrack) && !store.rename(oldTrack, trackNameOf(name))) {
            if (!store.rename(name, current)) sessionFileName = name
            cachedRows = null
            return
        }
        sessionFileName = name
        cachedRows = null
    }

    /** Title of a closed walk. An open recording is written by [WalkRecorder.writeTitle]. */
    fun setTitle(runId: String, title: String?) {
        if (!live()) return
        if (synchronized(openSessions) { openSessions.containsKey(runId) }) return
        val name = fileName(runId) ?: return
        val lines = readRecorded(runId)
        val first = lines.firstOrNull { it.type == "run" && it.run.isNotEmpty() } ?: return
        val nextSeq = (lines.maxOfOrNull { it.seq } ?: first.seq) + 1
        val line = RecordedLine(
            seq = nextSeq,
            type = "run",
            device = first.device,
            run = first.run,
            level = first.level,
            clocks = first.clocks,
            runInfo = RunInfo(title = title?.takeIf { it.isNotBlank() }, appCreated = first.runInfo?.appCreated),
        )
        val session = store.openSession(name)
        try {
            session.append(line)
            session.sync()
        } finally {
            session.close()
        }
        cachedRows = null
    }

    fun deleteDocument(runId: String) {
        val name = fileName(runId) ?: return
        store.delete(name)
        val track = trackNameOf(name)
        if (store.exists(track)) store.delete(track)
        if (sessionRunId == runId) {
            sessionRunId = null
            sessionFileName = null
        }
        cachedRows = null
    }

    fun listed(): List<Pair<String, RunRow>> {
        cachedRows = null
        return rows()
    }

    fun readAttemptLines(runId: String): List<String> {
        val file = attemptsFile(runId)
        if (!file.isFile) return emptyList()
        return readWalk(file, null).map { it.text() }
    }

    fun readRecorded(runId: String): List<RecordedLine> {
        synchronized(openSessions) { openSessions[runId] }?.sync()
        val name = fileName(runId) ?: return emptyList()
        if (!store.exists(name)) return emptyList()
        val track = trackNameOf(name)
        val trackBytes = if (store.exists(track)) store.readBytes(track) else null
        return readWalkBytes(store.readBytes(name), trackBytes)
    }

    fun readLines(runId: String): List<String> = readRecorded(runId).map { it.text() }

    fun openReadFd(name: String): Int {
        if (!live() || name.isEmpty()) return -1
        return store.openReadFd(name)
    }

    fun mapOpen(runId: String): Long {
        if (!live()) return 0L
        val name = fileName(runId) ?: return 0L
        if (!store.exists(name)) return 0L
        val path = store.file(name)
        if (path.isFile && path.canRead()) return com.davidlang.walkformat.Engine.mapOpen(path.absolutePath)
        val fd = store.openReadFd(name)
        if (fd < 0) return 0L
        return try {
            com.davidlang.walkformat.Engine.mapOpenFd(fd)
        } finally {
            try {
                android.os.ParcelFileDescriptor.adoptFd(fd).close()
            } catch (_: Exception) {
            }
        }
    }

    fun readBytes(runId: String): ByteArray {
        synchronized(openSessions) { openSessions[runId] }?.sync()
        val name = fileName(runId) ?: return ByteArray(0)
        return if (store.exists(name)) store.readBytes(name) else ByteArray(0)
    }

    fun readTrackBytes(runId: String): ByteArray? {
        val name = fileName(runId) ?: return null
        val track = trackNameOf(name)
        return if (store.exists(track)) store.readBytes(track) else null
    }

    fun files(): List<File> {
        if (!live()) return emptyList()
        return store.list(".wm").map { store.file(it) }.sortedBy { it.name }
    }

    fun storeCombined(lines: List<RecordedLine>, format: WalkNameFormat, zone: ZoneId, title: String?): File {
        val facts = factsOf(lines) ?: return store.file("combined.wm")
        val started = facts.startedMs.takeIf { it != 0L } ?: AppClock.wallMs()
        val stamp = localWalkStamp(started, zone)
        allocate(
            facts.runId,
            walkFileBase(format, facts.venue, facts.levels, stamp, facts.device, combined = true),
        )
        val session = open(facts.runId)
        try {
            var curDevice = ""
            var curRun = ""
            var curLevel = ""
            for (line in lines) {
                val written = if (line.type == "run") {
                    val info = line.runInfo ?: RunInfo()
                    line.copy(runInfo = info.copy(appCreated = true, title = title?.takeIf { it.isNotBlank() } ?: info.title))
                } else {
                    line
                }
                if (written.type == "run") {
                    if (written.device.isNotEmpty()) curDevice = written.device
                    if (written.run.isNotEmpty()) curRun = written.run
                    if (written.level.isNotEmpty()) curLevel = written.level
                    session.append(written)
                } else if (written.type == "level") {
                    if (written.device.isNotEmpty()) curDevice = written.device
                    if (written.run.isNotEmpty()) curRun = written.run
                    if (written.level.isNotEmpty()) curLevel = written.level
                    session.append(written)
                } else {
                    val needRun = written.run.isNotEmpty() && written.run != curRun
                    val needLevel = written.level.isNotEmpty() && written.level != curLevel
                    if (needRun) {
                        val runLine = RecordedLine(
                            seq = written.seq,
                            type = "run",
                            device = written.device.ifEmpty { curDevice },
                            run = written.run,
                            level = written.level.ifEmpty { curLevel },
                            clocks = written.clocks,
                            runInfo = RunInfo(appCreated = true),
                        )
                        session.append(runLine)
                        curDevice = runLine.device
                        curRun = runLine.run
                        if (runLine.level.isNotEmpty()) curLevel = runLine.level
                    }
                    if (needLevel && written.level != curLevel) {
                        val lvlLine = RecordedLine(
                            seq = written.seq,
                            type = "level",
                            device = written.device.ifEmpty { curDevice },
                            run = written.run.ifEmpty { curRun },
                            level = written.level,
                            clocks = written.clocks,
                        )
                        session.append(lvlLine)
                        curLevel = written.level
                    }
                    session.append(written)
                }
            }
            session.sync()
        } finally {
            session.close()
            release(facts.runId)
        }
        cachedRows = null
        return file(facts.runId)
    }

    private fun fileName(runId: String): String? {
        if (!live()) return sessionFileName.takeIf { runId == sessionRunId }
        rows().firstOrNull { it.first == runId }?.second?.file?.let { return it }
        return sessionFileName.takeIf { runId == sessionRunId }
    }

    private fun rows(): List<Pair<String, RunRow>> {
        if (!live()) return emptyList()
        cachedRows?.let { return it }
        val out = ArrayList<Pair<String, RunRow>>()
        val seen = HashSet<String>()
        for (name in store.list(".wm")) {
            val body = try {
                readWalkBytes(store.readBytes(name), null)
            } catch (_: Exception) {
                emptyList()
            }
            val facts = factsOf(body) ?: continue
            if (!seen.add(facts.runId)) continue
            out.add(facts.runId to rowFrom(name, facts, body))
        }
        cachedRows = out
        return out
    }

    private fun rowFrom(name: String, facts: WalkFacts, body: List<RecordedLine>): RunRow {
        val levels = facts.levels
        val started = facts.startedMs
        return RunRow(
            file = name,
            stamp = if (started == 0L) "" else localWalkStamp(started, ZoneId.systemDefault()),
            venue = facts.venue,
            levels = locationGroup(null, levels),
            levelCount = levels.size,
            device = facts.device,
            combined = false,
            title = walkTitle(body),
            format = WalkNameFormat.DEFAULT.encode(),
            appCreated = appCreatedOf(body),
            startedMs = started,
        )
    }

    private fun takenNames(): Set<String> {
        val names = HashSet<String>()
        if (live()) names.addAll(store.list(".wm"))
        sessionFileName?.let { names.add(it) }
        return names
    }
}

/** Index and drawn map from one placement pass. One reference, so a reader sees both or neither. */
class PublishedPlace(
    val index: PlacementIndex?,
    val drawn: Map<StretchRef, StretchPlacement>,
)

/** Open-run lines plus the in-memory placement the live map draws. */
data class LiveWalk(
    val lines: List<RecordedLine>,
    val index: PlacementIndex?,
    val drawn: Map<StretchRef, StretchPlacement>,
)

/** Recent compass headings kept so a north alignment can store the spread at that moment. */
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
        synchronized(this) {
            val direct = venueMaps[level]
            val raw = direct ?: venueMaps.values.firstOrNull { map -> map.entries.any { it.mapId == level } } ?: VenueMap.empty()
            raw.projected(level)
        }
    }
    @Volatile var fieldUt: Double? = null
    @Volatile private var latestHeadingAccuracyRad: Double? = null
    private val fieldHeadings = ArrayDeque<Double>()
    private var pendingShift: PlacementShift? = null
    private var pendingUnusedFixM: Double? = null
    private val pendingPlace = ArrayDeque<Int>()
    private val pendingLines = HashMap<Int, RecordedLine>()
    private var stopPacked = DoubleArray(128)
    private val book = PlaceBook()
    @Volatile private var publishedPlace = PublishedPlace(null, emptyMap())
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
    private var northAlignmentGeneration: Int? = null
    var nameFormat: WalkNameFormat = WalkNameFormat.DEFAULT
    var nameZone: ZoneId = ZoneId.systemDefault()
    private var namedLevelCount = 0
    var fileMissing: Boolean = false
        private set
    private val levelOrder = ArrayList<String>()
    private var namedVenue: String? = null
    private var namedDevice: String? = null
    private var namedStamp: String = ""
    private var namedFormat: WalkNameFormat = WalkNameFormat.DEFAULT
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
    @Volatile var lateRtt: Int = 0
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
    /** Clocks of the run line, so a later title sorts with that line and seq decides. */
    private var runClocks: Clocks? = null
    private var pendingRunAssociation: Association? = null
    private var runHeadPending = false
    private var session: WalkSession? = null
    private var attemptsWriter: com.davidlang.walkformat.WalkWriter? = null
    private var recordAttempts: Boolean = false
    private var lastFsync = true
    private val trail = ArrayList<RecordedLine>()
    private val markLines = ArrayList<RecordedLine>()
    /** Firm fields the live pose rows omit, keyed by scan seq and BSSID. Cleared when the run ends. */
    private val firmLinks = HashMap<Int, HashMap<String, FirmLink>>()
    private val pauseBle = ArrayList<RecordedLine>()
    private var pendingStop: StopFold? = null
    private val northAlignmentByGeneration = HashMap<Int, NorthAlignment>()
    private val stopRun = ArrayList<RecordedLine>()
    private val sinceMove = ArrayList<HeldDiff>()
    private val uwbExpected = HashSet<String>()
    private val uwbSeen = HashSet<String>()
    private var uwbAccept = false
    private val rttNotes = ArrayList<RttNote>()
    private var staged: StagedScan? = null
    private var lastRtcmHex: String? = null
    private var walkGpsDifferential = false
    private var declinationDeg: Double? = null
    private var poseCumulativeM: Double? = null
    private var gpsSlotLat: Double? = null
    private var gpsSlotLon: Double? = null
    private var gpsSlotTime: Long? = null
    private var gpsSlotTotal: Double? = null
    /** The stored horizontal accuracy was filled in for a blank receiver accuracy. */
    private var gpsSlotFilled = false
    private var dirSlotSet = false
    private var dirSlotErr: Double? = null
    private var dirSlotHeadingRad: Double? = null
    private var dirSlotErrRad: Double? = null
    private var dirSlotIsTrue = false
    private var stepsSlotSet = false
    private var stepsSlotTotal: Double? = null
    private var segStepsOriginX: Double? = null
    private var segStepsOriginY: Double? = null
    private var segStepsLastX: Double? = null
    private var segStepsLastY: Double? = null
    private var segStepsDist = 0.0
    private var segStepsIsTrue = false
    private var segStepsLast: StepSample? = null
    @Volatile private var liveStill = true
    @Volatile private var triStatus = TriStatusSnapshot()
    private val triBatcher = TriTrackBatcher()
    private var maxSegmentId = 0
    private data class SegGpsSample(
        val east: Double,
        val north: Double,
        val accuracyM: Double,
        val arX: Double?,
        val arY: Double?,
    )
    private val segGpsSamples = ArrayList<SegGpsSample>()
    private var gnssSecond: Long = Long.MIN_VALUE
    private var gnssFix: Fix? = null
    private var gnssMeas: GnssFix? = null
    private var gnssPayload: String? = null
    private var gnssPayloadUsed: String? = null
    private var gnssAge: Long? = null
    private var gnssError: String? = null
    private var gnssGga: String? = null
    private var gnssClocks: Clocks? = null
    private var stopExtras: Map<String, Any>? = null
    /** Last code-differential fix written on a segment GPS entry. Copied when a new segment is reserved. */
    private var heldDifferential: HeldGps? = null
    /** That copy landed before this segment's tracking pose. The next pose of this generation fills it. */
    private var gpsPosePending = false
    /** Lines the screen was drawing when this run stopped. A later start or a different opened file replaces it. */
    @Volatile var heldWalk: Pair<String, List<RecordedLine>>? = null
        private set

    fun heldLines(run: String): List<RecordedLine>? {
        val held = heldWalk ?: return null
        return if (held.first == run) held.second else null
    }

    /** Opening a file replaces the snapshot the recording screen would redraw. */
    fun noteOpenedFile(run: String, rows: List<RecordedLine>) {
        if (run.isEmpty()) return
        heldWalk = run to rows
    }
    @Volatile var drawFailure: String? = null
        private set
    @Volatile var walkFull: Boolean = false
        private set
    @Volatile var encodeFailure: String? = null
        private set
    private var encodeNoted = false
    private var drawNoted = false
    @Volatile var onFileFull: (() -> Unit)? = null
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

    @Synchronized
    fun adoptLevels(lines: List<RecordedLine>) {
        for (line in lines) {
            if (line.level.isEmpty()) continue
            catalog.add(line.level, line.levelLabel)
        }
    }

    @Synchronized
    fun createLevel(label: String?): String {
        val id = UUID.randomUUID().toString()
        catalog.add(id, label)
        return id
    }

    @Synchronized
    fun registerLevel(id: String, label: String? = null) {
        catalog.add(id, label)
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
        minSegmentId: Int = 0,
    ): Int? {
        catalog.add(id, label)
        if (session != null && id !in levelOrder) levelOrder.add(id)
        val changed = levelId != id
        if (changed) {
            clearAnchorSources()
        }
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
        if (session != null) {
            writeLevel(checkNotNull(clocks))
            if (changed) {
                val nextSegment = maxOf(maxSegmentId, minSegmentId) + 1
                adoptSegmentId(nextSegment)
                return nextSegment
            }
        }
        return null
    }

    var segmentRunId: String? = null
        private set

    val activeRunId: String? get() = segmentRunId ?: openRunId

    private fun solveOpenDocument(
        seqs: Set<Int>,
        closedKnown: Map<StretchRef, StretchPlacement>,
        drawnKnown: Map<StretchRef, StretchPlacement>,
        venues: Map<String, VenueMap>,
        settings: PlaceSettings,
        batch: List<RecordedLine>,
    ): TouchedPlacements {
        val open = session ?: return TouchedPlacements(closedKnown, drawnKnown)
        return nativeSolveLive(
            open.file.absolutePath,
            venues,
            settings,
            seqs,
            closedKnown,
            drawnKnown,
            batch,
        ) { runs.openReadFd(open.file.name) }
    }

    @Synchronized
    fun start(
        level: String,
        info: RunInfo,
        clocks: Clocks,
        association: Association? = null,
        venue: VenueMap = VenueMap.empty(),
        fsync: Boolean = true,
        recordAttempts: Boolean = false,
    ): Boolean {
        check(session == null) { "a run is already open" }
        if (!runs.live()) return false
        walkFull = false
        heldWalk = null
        lastRtcmHex = null
        walkGpsDifferential = false
        heldDifferential = null
        gpsPosePending = false
        segmentRunId = null
        steps.reset()
        drift.clear()
        gpsOrigins.clear()
        originNoted.clear()
        originToWrite = null
        northAlignmentGeneration = null
        fieldUt = null
        latestHeadingAccuracyRad = null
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
        lateRtt = 0
        distinct.clear()
        markNotes.clear()
        latest = emptyList()
        scanLog.clear()
        firmLinks.clear()
        val stamped = info.copy(
            placeWriteM = info.placeWriteM ?: PLACE_WRITE_M,
            placeWriteYawDeg = info.placeWriteYawDeg ?: PLACE_WRITE_YAW_DEG,
            placeWriteScale = info.placeWriteScale ?: PLACE_WRITE_SCALE,
            stopCorrSource = info.stopCorrSource ?: "estimated",
            gpsCorrTimeS = info.gpsCorrTimeS ?: 30.0,
            stopCorrMinFixes = info.stopCorrMinFixes ?: 10,
            mapId = info.mapId ?: level,
            appCreated = true,
        )
        runInfo = stamped
        runClocks = clocks
        suppressTrail = false
        placementErrors.clear()
        blePauseSnap = null
        trail.clear()
        markLines.clear()
        pauseBle.clear()
        northAlignmentByGeneration.clear()
        clearAnchorSources()
        resetSegment()
        stopRun.clear()
        sinceMove.clear()
        uwbAccept = false
        rttNotes.clear()
        pendingStop = null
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
        pendingLines.clear()
        book.clear()
        book.snapshotLines = { emptyList() }
        book.fileSolve = { seqs, closedKnown, drawnKnown, venues, settings, batch ->
            solveOpenDocument(seqs, closedKnown, drawnKnown, venues, settings, batch)
        }
        publishedPlace = PublishedPlace(null, emptyMap())
        lastPassNanos = 0L
        solvingNow = false
        val stamp = venueLive
        if (stamp != null) venueMaps[level] = if (stamp.none) VenueMap.empty() else venue
        levelOrder.clear()
        levelOrder.add(level)
        namedVenue = stamped.venueName?.takeIf { it.isNotBlank() && stamped.venueNone != true }
        namedDevice = stamped.deviceLabel?.takeIf { it.isNotBlank() } ?: stamped.model?.takeIf { it.isNotBlank() }
        namedStamp = localWalkStamp(clocks.utcMs, nameZone)
        namedFormat = nameFormat
        val tokens = levelTokens()
        namedLevelCount = tokens.size
        runs.allocate(
            run,
            walkFileBase(namedFormat, namedVenue, tokens, namedStamp, namedDevice, combined = false),
        )
        val opened = runs.open(run)
        lastFsync = fsync
        opened.fsyncOn = fsync
        session = opened
        this.recordAttempts = recordAttempts
        if (recordAttempts) {
            val attempts = runs.attemptsFile(run)
            attempts.parentFile?.mkdirs()
            attemptsWriter = com.davidlang.walkformat.WalkWriter(attempts, com.davidlang.walkformat.Schema.official())
        }
        pendingRunAssociation = association
        runHeadPending = true
        return true
    }

    /**
     * Writes the run and level lines after GNSS registration is known. [start] leaves the session
     * open until this runs.
     */
    @Synchronized
    fun sealStartRun(gnssMeasurements: Boolean?): Boolean {
        if (!runHeadPending) return true
        val clocks = runClocks ?: return false
        val association = pendingRunAssociation
        val stamped = runInfo?.copy(gnssMeasurements = gnssMeasurements) ?: return false
        runInfo = stamped
        pendingRunAssociation = null
        runHeadPending = false
        return guardWrite {
            append("run", clocks, runInfo = stamped, association = association)
            writeLevel(clocks)
            session?.reserveSegment(0)
        }
    }

    /**
     * Reopens [run] and appends. Starts a new segment ID, reloads existing records into
     * PlaceBook, and resets per-segment motion and drift state.
     */
    @Synchronized
    fun resume(run: String, fileName: String? = null): Boolean {
        check(session == null) { "a run is already open" }
        fileMissing = false
        val name = fileName?.takeIf { it.isNotEmpty() }
            ?: runs.sessionFileName.takeIf { runs.sessionRunId == run }
        if (run.isBlank() || name.isNullOrEmpty() || !runs.live() || !runs.existsName(name)) {
            fileMissing = true
            return false
        }
        runs.noteSession(run, name)
        val opened = runs.open(run)
        val recorded = runs.readRecorded(run)
        val existing = if (recorded.isNotEmpty()) recorded else readWalk(opened.file, opened.trackFile)
        if (existing.isEmpty()) {
            opened.close()
            runs.release(run)
            fileMissing = true
            return false
        }
        if (levelId == null) {
            levelId = existing.lastOrNull { it.type == "level" }?.level
        }
        levelOrder.clear()
        for (line in existing) {
            if (line.type == "level" && line.level.isNotEmpty() && line.level !in levelOrder) levelOrder.add(line.level)
        }
        if (namedStamp.isEmpty()) {
            val facts = factsOf(existing)
            if (facts != null) {
                namedStamp = if (facts.startedMs == 0L) "" else localWalkStamp(facts.startedMs, nameZone)
                namedVenue = facts.venue
                namedDevice = facts.device
            }
        }
        namedLevelCount = levelOrder.size
        if (levelId == null) {
            opened.close()
            return false
        }
        walkFull = false
        placeStopped = false
        openRunId = run
        segmentRunId = newRunId()
        seq = existing.maxOfOrNull { it.seq } ?: 0
        markNotes.clear()
        existing.firstOrNull { it.type == "run" }?.let { line ->
            line.runInfo?.let { runInfo = it }
            runClocks = line.clocks
        }
        for (line in existing) {
            if (line.type == "level" && line.gpsOriginLat != null && line.gpsOriginLon != null) {
                gpsOrigins[line.level] = Fix(line.gpsOriginLat, line.gpsOriginLon)
                originNoted.add(line.level)
            }
            if (line.type == "mark") {
                markLines += line
                marksBySeq[line.seq] = OpenMark(line.level, line.location, line.markBssid)
                markNotes += MarkNote(line.markLabel ?: "", line.markBssid, line.markSource)
            }
        }
        steps.reset()
        drift.clear()
        northAlignmentGeneration = null
        trail.clear()
        clearAnchorSources()
        resetSegment()
        maxSegmentId = existing.mapNotNull { it.segmentId }.maxOrNull() ?: 0
        stopRun.clear()
        sinceMove.clear()
        pendingStop = null
        pendingShift = null
        pendingUnusedFixM = null
        book.clear()
        book.snapshotLines = { emptyList() }
        book.fileSolve = { seqs, closedKnown, drawnKnown, venues, settings, batch ->
            solveOpenDocument(seqs, closedKnown, drawnKnown, venues, settings, batch)
        }
        val known = filePlacements(existing)
        book.drawn.putAll(known)
        book.closed.putAll(known)
        book.lastWritten.putAll(known)
        book.note(existing)
        publishedPlace = PublishedPlace(
            if (book.drawn.isEmpty()) null else book.placementIndex(),
            HashMap(book.drawn),
        )
        opened.fsyncOn = lastFsync
        session = opened
        if (recordAttempts && attemptsWriter == null) {
            val attempts = runs.attemptsFile(run)
            attempts.parentFile?.mkdirs()
            attemptsWriter = com.davidlang.walkformat.WalkWriter(attempts, com.davidlang.walkformat.Schema.official())
        }
        return true
    }

    /** Step drift for the location row. Not a new record. */
    fun liveDriftM(): Double = drift.meters

    /** Update live stillness gate from Platform sensors / ARCore. */
    fun noteStillness(still: Boolean) {
        liveStill = still
        val prev = triStatus
        if (!still && !prev.calculating) {
            triStatus = prev.copy(state = SourceState.DEGRADED, errHorizontalM = Double.NaN)
        }
    }

    /** Current state for the independent 4th walk-location status mark. */
    internal fun triStatusSnapshot(): TriStatusSnapshot {
        val busy = try {
            com.davidlang.walkformat.Engine.triIsBusy() != 0
        } catch (_: Throwable) {
            false
        }
        val cur = triStatus
        return if (busy) cur.copy(calculating = true) else cur
    }

    /** In-memory placement accuracy for this AR generation, or NaN when that place has none. */
    fun placementAccuracyM(generation: Int): Double {
        val run = activeRunId ?: return Double.NaN
        val level = levelId ?: return Double.NaN
        val accuracy = publishedPlace.drawn[StretchRef(run, level, "ar:$generation")]?.accuracyM
        return if (accuracy != null && accuracy.isFinite()) accuracy else Double.NaN
    }

    fun arPlacement(generation: Int): StretchPlacement? {
        val run = activeRunId ?: return null
        val level = levelId ?: return null
        return publishedPlace.drawn[StretchRef(run, level, "ar:$generation")]
    }

    @Synchronized
    fun onPressure(tSeconds: Double, hpa: Double): Boolean {
        if (session == null) return false
        lastPressure = tSeconds to hpa
        val clocks = Clocks((tSeconds * 1000.0).toLong(), (tSeconds * 1_000_000.0).toLong(), null)
        append("baro", clocks, location = LocationSnapshot(baroHpa = hpa))
        val opened = prompt.sample(tSeconds, hpa)
        if (opened) promptOpen = true
        return opened
    }

    @Synchronized
    fun noteSteps(raw: Long, headingRad: Double?, flags: Int = 0): StepSample? {
        val level = levelId ?: return null
        if (session == null) return null
        val sample = steps.sample(level, raw, headingRad, flags)
        drift.onStep(level, sample)
        if (segStepsOriginX == null) {
            segStepsOriginX = sample.x
            segStepsOriginY = sample.y
            segStepsLastX = sample.x
            segStepsLastY = sample.y
            segStepsDist = 0.0
        } else {
            val px = segStepsLastX ?: sample.x
            val py = segStepsLastY ?: sample.y
            segStepsDist += Math.hypot(sample.x - px, sample.y - py)
            segStepsLastX = sample.x
            segStepsLastY = sample.y
        }
        segStepsIsTrue = (sample.flags and 1) == 0
        segStepsLast = sample
        val err = drift.meters
        val projection = poseCumulativeM?.takeIf { it.isFinite() && it >= 0.0 }
        val total = err + (projection ?: 0.0)
        if (segmentToUpdate() != null && (!stepsSlotSet || (stepsSlotTotal != null && total < stepsSlotTotal!!))) {
            stepsSlotSet = true
            stepsSlotTotal = total
            updateSegmentEntry(SEG_STEPS, segSteps(sample.x, sample.y, sample.flags.toDouble(), err, projection))
        }
        return sample
    }

    fun currentSteps(raw: Long, headingRad: Double?, flags: Int = 0): StepSample? = noteSteps(raw, headingRad, flags)

    @Synchronized
    fun addScan(
        clocks: Clocks,
        bssids: List<BssidObs>,
        location: LocationSnapshot?,
        association: Association? = null,
        cached: Boolean? = null,
        resultsUpdated: Boolean? = null,
        requestedUs: Long? = null,
        how: String? = null,
        durationUs: Long? = null,
        dropped: Int? = null,
    ): Int {
        stageScan(clocks, bssids, location, association, cached, resultsUpdated, requestedUs, how, durationUs, dropped)
        return commitStaged()
    }

    /**
     * Pose and observations for one cycle. On-screen RSSI updates here.
     * The file row is written by [commitStaged] after the probes finish.
     */
    @Synchronized
    fun stageScan(
        clocks: Clocks,
        bssids: List<BssidObs>,
        location: LocationSnapshot?,
        association: Association? = null,
        cached: Boolean? = null,
        resultsUpdated: Boolean? = null,
        requestedUs: Long? = null,
        how: String? = null,
        durationUs: Long? = null,
        dropped: Int? = null,
    ): Int {
        check(session != null) { "no open run" }
        commitStaged()
        scanLines += 1
        val level = levelId
        val venue = if (level != null) venueForLevel(level) else VenueMap.empty()
        val judged = bssids.map { judgeBeaconPosition(it, level, catalog.all(), venue) }.toMutableList()
        observations += judged.size
        latest = judged.map { obs ->
            obs.copy(capabilities = null, chains = null, rnr = null, mbssid = null, vendor = null, ies = null)
        }
        judged.forEach { distinct += it.bssid }
        seq += 1
        staged = StagedScan(clocks, judged, location, association, cached, resultsUpdated, requestedUs, how, durationUs, dropped, scanLines, seq)
        uwbAccept = true
        uwbExpected.clear()
        uwbSeen.clear()
        beginNativeTriWindow(venue)
        return scanLines
    }

    /** One scan row. Probe results already on the staged BSSIDs do not move the pose. */
    @Synchronized
    fun commitStaged(): Int {
        val held = staged ?: return 0
        staged = null
        uwbAccept = false
        val openSession = checkNotNull(session) { "no open run" }
        val moduleRest = applyModuleRanges(held.bssids, held.reports.orEmpty(), held.clocks.monoUs)
        if (moduleRest.isNotEmpty()) held.rest.addAll(moduleRest)
        val nanRows = held.location?.nan.orEmpty().map { sight ->
            SampleRest(kind = "nan", name = sight.address, distanceM = sight.distanceM, rssi = sight.rssi)
        }
        if (nanRows.isNotEmpty()) held.rest.addAll(nanRows)

        /* Reserved RTT slots with no valid distance write status 2 and -1 (cmu unknown). */
        if (held.rttWindowReserved) {
            for (i in held.bssids.indices) {
                val obs = held.bssids[i]
                val reserved = obs.bssid.lowercase() in held.rttReserved
                val cur = obs.rtt
                if (reserved && (cur == null || rttStatusCode(cur) != 1)) {
                    val failed = (cur ?: RttFix(status = "2")).copy(status = "2", distanceM = -1.0, distanceStddevM = null)
                    held.bssids[i] = obs.copy(rtt = failed)
                } else if (cur != null && rttStatusCode(cur) == 2 && (cur.distanceM == null || cur.distanceM >= 0.0)) {
                    held.bssids[i] = obs.copy(rtt = cur.copy(status = "2", distanceM = -1.0, distanceStddevM = null))
                }
            }
        }

        val level = levelId
        val venue = if (level != null) venueForLevel(level) else VenueMap.empty()
        val north = resolveVenueNorth(venue)
        val triOutcome = runCommitTriangulation(openSession, held, venue, level, north)

        val pose = held.location?.copy(
            network = null,
            fused = null,
            gnss = null,
            uwb = null,
            ble = null,
            nan = null,
            anchorErrorM = null,
            arBacktrackM = null,
        )
        val storedLocation = stopMean(pose)
        val written = append(
            "scan",
            held.clocks,
            bssids = held.bssids,
            location = storedLocation,
            promptFlag = promptOpen,
            association = held.association,
            cached = held.cached,
            resultsUpdated = held.resultsUpdated,
            requestedUs = held.requestedUs,
            how = held.how,
            durationUs = held.durationUs,
            dropped = held.dropped,
            presetSeq = held.recordSeq,
            compassHeadingRad = held.compassHeading,
            compassUncertaintyRad = held.compassUncertainty,
            ranging = held.ranging || held.bssids.any { it.rtt != null || it.rangeUwb != null },
            rest = held.rest,
            calculated = triOutcome?.calculated,
            errorText = held.errorText,
        )
        if (triOutcome != null) {
            triBatcher.addSolution(openSession, held.clocks, written, triOutcome, north)
            for (res in triOutcome.resolutions) {
                triBatcher.addMirrorResolutionNote(openSession, held.clocks, res, north)
            }
        }
        triBatcher.flush(
            session = openSession,
            clocks = held.clocks,
            nextSeq = { seq += 1; seq },
            segmentId = currentSegmentId,
            scanSeq = written,
            force = true,
        )
        val windowHeading = held.compassHeading
        if (windowHeading != null && windowHeading.isFinite()) {
            append(
                "heading",
                held.clocks,
                location = LocationSnapshot(
                    heading = windowHeading,
                    headingFrame = "true",
                    headingAccuracyRad = held.compassUncertainty,
                    declinationDeg = held.location?.declinationDeg ?: declinationDeg,
                ),
            )
        }
        val elapsed = try {
            AppClock.monoMs()
        } catch (_: Throwable) {
            0L
        }
        scanLog.addLast(HeldScan(written, elapsed, held.bssids.map { obs ->
            obs.copy(capabilities = null, chains = null, rnr = null, mbssid = null, vendor = null, ies = null)
        }))
        while (scanLog.size > 8) scanLog.removeFirst()
        offerAnchorPose(held.bssids, null, null, held.clocks.monoUs * 1_000L)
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
        check(session != null) { "no open run" }
        if (outcome == "timeout") scanTimeouts += 1
        if (outcome == "refused") scanRefusals += 1
        val detail = if (throttled) "$outcome throttled" else outcome
        return append(
            "scan",
            clocks,
            association = association,
            bssids = emptyList(),
            requestedUs = requestedUs,
            errorText = detail,
            scanTimeoutMs = scanTimeoutMs,
        )
    }

    @Synchronized
    fun addAssociation(clocks: Clocks, association: Association): Int {
        check(session != null) { "no open run" }
        return append("association", clocks, association = association)
    }

    /**
     * One pose. [adoptSegment] false copies the generation already current and does not replace it.
     * A last-good pose stored after tracking has moved on uses that.
     */
    @Synchronized
    fun addPosition(
        clocks: Clocks,
        location: LocationSnapshot?,
        uncertaintyM: Double? = null,
        adoptSegment: Boolean = true,
    ): Int {
        check(session != null) { "no open run" }
        if (uncertaintyM != null && uncertaintyM.isFinite()) poseCumulativeM = uncertaintyM
        if (location?.steps != null) {
            append("steps", clocks, location = LocationSnapshot(steps = location.steps), adoptSegment = adoptSegment)
        }
        val heading = location?.heading
        if (heading != null && heading.isFinite()) {
            val isTrue = location.headingFrame == "true"
            append(
                "heading",
                clocks,
                location = LocationSnapshot(
                    heading = heading,
                    headingFrame = if (isTrue) "true" else "magnetic",
                    headingAccuracyRad = location.headingAccuracyRad,
                    declinationDeg = if (isTrue) location.declinationDeg else null,
                ),
            )
        }
        return append(
            "position",
            clocks,
            location = location,
            uncertaintyM = uncertaintyM,
            adoptSegment = adoptSegment,
        )
    }

    /** The change since the previous pose is not stored. Two positions already contain it. */
    @Synchronized
    fun addBreadcrumb(clocks: Clocks, breadcrumb: Breadcrumb): Int {
        check(session != null) { "no open run" }
        return 0
    }

    /** The step path. Magnetic x and y, not rotated to true north. */
    @Synchronized
    fun addSteps(clocks: Clocks, location: LocationSnapshot): Int {
        check(session != null) { "no open run" }
        return append("steps", clocks, location = location)
    }

    /** One GPS provider fix. The record holds that fix and not an ARCore pose. */
    @Synchronized
    fun addGpsFix(clocks: Clocks, location: LocationSnapshot, arPose: ArFix? = location.arcore): Int {
        check(session != null) { "no open run" }
        if (location.gps == null) return 0
        val only = location.copy(
            network = null,
            fused = null,
            gnss = null,
            arcore = null,
            steps = null,
            uwb = null,
            ble = null,
            nan = null,
            arcoreUpdating = null,
            stepsUpdating = null,
            goodSource = null,
            stepDriftM = null,
        )
        val fix = only.gps ?: return 0
        if (gnssFix?.source == "differential" && fix.source != "differential") return 0
        holdGnss(clocks)
        gnssFix = fix
        val level = levelId
        val eastNorth = if (only.gpsEastM != null && only.gpsNorthM != null) {
            only.gpsEastM to only.gpsNorthM
        } else if (level != null && fix.lat.isFinite() && fix.lon.isFinite()) {
            gpsMeters(level, fix)
        } else {
            null
        }
        val east = eastNorth?.first
        val north = eastNorth?.second
        if (east != null && north != null && (fix.source == "differential" || !walkGpsDifferential)) {
            writeMeasuredFix(SEG_GPS, east, north, fix, null, clocks.monoUs)
            noteGpsBearing(east, north, fix.accuracyM, arPose)
            if (fix.source == "differential") walkGpsDifferential = true
        }
        return 1
    }

    /** One GNSS epoch. The track line keeps carrier phase, azimuth, and elevation when they are set. */
    @Synchronized
    fun addGnss(clocks: Clocks, fix: GnssFix): Int {
        check(session != null) { "no open run" }
        holdGnss(clocks)
        gnssMeas = fix
        return 1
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
        check(session != null) { "no open run" }
        holdGnss(clocks)
        if (!payloadHex.isNullOrEmpty()) {
            lastRtcmHex = payloadHex
            if (payloadHex != gnssPayloadUsed) gnssPayload = payloadHex
        }
        gnssAge = ageMs
        gnssError = error
        gnssGga = gga
        return 1
    }

    private fun holdGnss(clocks: Clocks) {
        val sec = clocks.utcMs / 1000L
        if (gnssSecond != Long.MIN_VALUE && sec != gnssSecond) flushGnss()
        gnssSecond = sec
        gnssClocks = clocks
    }

    private fun flushGnss() {
        val clocks = gnssClocks
        if (clocks == null || (gnssFix == null && gnssMeas == null && gnssPayload == null && gnssError == null)) {
            gnssSecond = Long.MIN_VALUE
            return
        }
        append(
            "gnss",
            clocks,
            location = LocationSnapshot(gps = gnssFix, gnss = gnssMeas),
            payloadHex = gnssPayload,
            rtcmAgeMs = gnssAge,
            rtcmError = gnssError,
            rtcmGga = gnssGga,
        )
        if (gnssPayload != null) gnssPayloadUsed = gnssPayload
        gnssPayload = null
        gnssFix = null
        gnssMeas = null
        gnssError = null
        gnssSecond = Long.MIN_VALUE
    }

    @Synchronized
    fun noteDeclination(degrees: Double?) {
        if (degrees != null && degrees.isFinite()) declinationDeg = degrees
    }

    /** A code-differential GPS fix. The Android fix on position lines is left as it is. */
    @Synchronized
    fun addDifferential(clocks: Clocks, fix: Fix, pose: LocationSnapshot): Int {
        check(session != null) { "no open run" }
        holdGnss(clocks)
        gnssFix = fix
        val level = levelId
        val eastNorth = if (pose.gpsEastM != null && pose.gpsNorthM != null) {
            pose.gpsEastM to pose.gpsNorthM
        } else if (level != null && fix.lat.isFinite() && fix.lon.isFinite()) {
            gpsMeters(level, fix)
        } else {
            null
        }
        val east = eastNorth?.first
        val north = eastNorth?.second
        if (east != null && north != null) {
            writeMeasuredFix(SEG_GPS, east, north, fix, null, clocks.monoUs)
            noteGpsBearing(east, north, fix.accuracyM, pose.arcore)
            walkGpsDifferential = true
        }
        if (lastRtcmHex != null && lastRtcmHex != gnssPayloadUsed) gnssPayload = lastRtcmHex
        return 1
    }

    /** One true-north alignment for this ARCore generation. A repeat generation writes nothing. */
    @Synchronized
    fun addNorthAlignment(
        clocks: Clocks,
        generation: Int,
        heading: Double?,
        headingAccuracyRad: Double?,
        isTrue: Boolean = true,
    ): Int? {
        check(session != null) { "no open run" }
        if (northAlignmentGeneration == generation) return null
        adoptSegmentId(generation)
        val source = if (northAlignmentGeneration == null) "start" else "compass"
        northAlignmentGeneration = generation
        val field = fieldUt?.takeIf { it.isFinite() }
        val spread = fieldSpreadNow(heading)
        val frame = if (isTrue) "true" else "magnetic"
        northAlignmentByGeneration[generation] = NorthAlignment(generation, heading, frame, source, headingAccuracyRad, field, spread)
        val run = openRunId
        val level = levelId
        if (run != null && level != null && heading != null && heading.isFinite()) {
            book.noteHeading(run, level, generation, heading)
            schedulePlacement(
                RecordedLine(
                    seq = -(generation + 1),
                    type = "north_align",
                    device = deviceId,
                    run = run,
                    level = level,
                    clocks = clocks,
                    northAlignment = northAlignmentByGeneration[generation],
                    segmentId = currentSegmentId,
                ),
            )
        }
        val settings = placeSettings()
        val fieldOk = field != null && field >= settings.fieldUtMin && field <= settings.fieldUtMax
        if (isTrue && fieldOk && heading != null && heading.isFinite()) {
            val trueDeg = wrapDeg180(Math.toDegrees(heading))
            val errDeg = headingAccuracyRad?.takeIf { it.isFinite() && it > 0.0 }?.let { Math.toDegrees(it) }
            writeSegmentDirection(trueDeg, errDeg, field, 1.0)
        }
        return generation
    }

    /** One compass sample. The ARCore generation current at this write is copied on, and not filled in later. */
    @Synchronized
    fun addHeading(
        clocks: Clocks,
        heading: Double,
        headingAccuracyRad: Double?,
        isTrue: Boolean = true,
        declinationDeg: Double? = null,
    ): Int {
        check(session != null) { "no open run" }
        if (!heading.isFinite()) return 0
        latestHeadingAccuracyRad = headingAccuracyRad?.takeIf { it.isFinite() && it >= 0.0 }
        if (isTrue) {
            headingRing.addLast(clocks.monoUs to heading)
            while (headingRing.size > 4000) headingRing.removeFirst()
        }
        val previous = storedHeading
        val elapsedUs = if (storedHeadingUs < 0L) Long.MAX_VALUE else clocks.monoUs - storedHeadingUs
        val moved = previous == null || headingChangeRad(previous, heading) >= headingRecordRad()
        if (!moved && elapsedUs < WalkConstants.HEADING_RECORD_US) return 0
        storedHeading = heading
        storedHeadingUs = clocks.monoUs
        return append(
            "heading",
            clocks,
            location = LocationSnapshot(
                heading = heading,
                headingFrame = if (isTrue) "true" else "magnetic",
                headingAccuracyRad = headingAccuracyRad,
                declinationDeg = if (isTrue) (declinationDeg ?: this.declinationDeg) else null,
            ),
        )
    }

    private fun writeSegmentDirection(headingDeg: Double, errDeg: Double?, fieldUt: Double?, source: Double) {
        if (!headingDeg.isFinite() || segmentToUpdate() == null) return
        val err = errDeg?.takeIf { it.isFinite() && it > 0.0 }
        if (dirSlotSet) {
            val current = dirSlotErr
            val better = when {
                err == null -> false
                current == null -> true
                else -> err < current
            }
            if (!better) return
        }
        dirSlotSet = true
        dirSlotErr = err
        dirSlotHeadingRad = Math.toRadians(wrapDeg180(headingDeg))
        dirSlotErrRad = err?.let { Math.toRadians(it) }
        dirSlotIsTrue = (source.toInt() and 0x80) == 0
        updateSegmentEntry(SEG_DIRECTION, segDirection(wrapDeg180(headingDeg), err, fieldUt, source))
    }

    /** GPS-bearing direction (`source = 2`, error `hypot(acc1, acc2) / separation` rad) into `SEG_DIRECTION`. */
    private fun noteGpsBearing(east: Double, north: Double, accuracyM: Double?, arPose: ArFix?) {
        if (!east.isFinite() || !north.isFinite() || segmentToUpdate() == null) return
        val acc = accuracyM?.takeIf { it.isFinite() && it >= 0.0 } ?: return
        val ar = arPose?.takeIf { it.tracking == "TRACKING" && it.generation == currentSegmentId }
        val sample = SegGpsSample(east, north, acc, ar?.pose?.tx, ar?.pose?.let { -it.tz })
        var bestDirRad: Double? = null
        var bestErrRad = Double.POSITIVE_INFINITY
        for (prev in segGpsSamples) {
            val dE = sample.east - prev.east
            val dN = sample.north - prev.north
            val separation = Math.hypot(dE, dN)
            val accPair = Math.hypot(prev.accuracyM, sample.accuracyM)
            if (separation <= maxOf(1.0, accPair)) continue
            val errRad = accPair / separation
            if (!errRad.isFinite() || errRad >= Math.PI || errRad >= bestErrRad) continue
            val gpsBearing = Math.atan2(dE, dN)
            val dirRad = if (prev.arX != null && prev.arY != null && sample.arX != null && sample.arY != null) {
                val dArX = sample.arX - prev.arX
                val dArY = sample.arY - prev.arY
                if (Math.hypot(dArX, dArY) <= 0.5) continue
                wrapRadians(gpsBearing - Math.atan2(dArX, dArY))
            } else if (prev.arX == null && sample.arX == null) {
                gpsBearing
            } else {
                continue
            }
            bestErrRad = errRad
            bestDirRad = dirRad
        }
        if (segGpsSamples.size >= 64) {
            // Keep index 0 (segment anchor) for longest baseline; drop index 1.
            segGpsSamples.removeAt(1)
        }
        segGpsSamples.add(sample)
        val chosen = bestDirRad ?: return
        writeSegmentDirection(Math.toDegrees(chosen), Math.toDegrees(bestErrRad), null, 2.0)
    }

    private fun updateSegmentEntry(entry: Int, packed: DoubleArray) {
        val id = segmentToUpdate() ?: return
        session?.updateSegment(id, entry, packed)
    }

    /** Phone-top heading minus the ARCore phone-top yaw. Scan compass reads this ring. */
    @Synchronized
    fun noteCompassOffset(monoUs: Long, offset: Double) {
        if (!offset.isFinite()) return
        offsetRing.addLast(monoUs to offset)
        while (offsetRing.size > 4000) offsetRing.removeFirst()
    }

    /**
     * The ARCore generation that is tracking now. Null when tracking is lost.
     * A new generation reserves a segment block. Loss does not send later fixes to segment 0.
     */
    @Synchronized
    fun noteLiveSegment(generation: Int?) {
        adoptSegmentId(generation)
    }

    fun latestPosition(): RecordedLine? = synchronized(this) { trail.lastOrNull() }

    /** Hint for an unplaced stretch. It does not clear a lost-position screen. */
    fun nearHint(): String? = synchronized(this) {
        val level = levelId ?: return null
        val run = activeRunId ?: return null
        val drawn = publishedPlace.drawn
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

    /**
     * True-north compass heading and its spread for samples inside the scan window.
     * No sample (or unknown declination) omits both. One sample, and a steady window, store a spread of 0.
     */
    @Synchronized
    fun compassInWindow(startUs: Long, endUs: Long): Pair<Double?, Double?> {
        val samples = ArrayList<Double>()
        for ((us, value) in headingRing) {
            if (us in startUs..endUs) samples += value
        }
        if (samples.isEmpty()) return null to null
        val mean = circularMeanRadians(samples) ?: return null to null
        return mean to (headingSpread(samples) ?: 0.0)
    }

    /** One report per non-anchor address heard in the window. The distance is the median. */
    @Synchronized
    fun moduleReportsInWindow(startUs: Long, endUs: Long): List<ModuleReport> {
        val by = LinkedHashMap<String, ArrayList<Double>>()
        for (hit in moduleHits) {
            if (hit.us !in startUs..endUs) continue
            by.getOrPut(hit.address) { ArrayList() }.add(hit.distanceM)
        }
        return by.map { (address, distances) ->
            val sorted = distances.sorted()
            ModuleReport(address, sorted[sorted.size / 2])
        }
    }

    /** Put the closed window on the scan that is about to be written. */
    @Synchronized
    fun closeStaged(location: LocationSnapshot?, heading: Double?, uncertainty: Double?, reports: List<ModuleReport>) {
        val held = staged ?: return
        if (held.location == null) held.location = location
        held.compassHeading = heading
        held.compassUncertainty = uncertainty
        held.reports = reports
    }

    /** Monotonic start of the scan still open, or null when nothing is staged. */
    @Synchronized
    fun openScanStartUs(): Long? {
        val held = staged ?: return null
        return held.requestedUs ?: held.clocks.monoUs
    }

    /** The scan is still staged. This writes it once. A location already captured stays. */
    @Synchronized
    fun finishScanWindow(location: LocationSnapshot?, heading: Double?, uncertainty: Double?, reports: List<ModuleReport>): Int {
        val held = staged ?: return 0
        if (held.location == null) held.location = location
        held.compassHeading = heading
        held.compassUncertainty = uncertainty
        held.reports = reports
        return commitStaged()
    }

    /** The scan is still being ranged. A blank is written even when no distance comes back. */
    @Synchronized
    fun noteScanRanging() {
        staged?.ranging = true
    }

    /** Record BSSIDs whose RTT slots were reserved for the open scan window. */
    @Synchronized
    fun noteRttReserved(bssids: Collection<String>) {
        val held = staged ?: return
        held.ranging = true
        held.rttWindowReserved = true
        for (b in bssids) held.rttReserved += b.lowercase()
    }

    @Synchronized
    fun noteRtt(clocks: Clocks, bssid: String, fix: RttFix, location: LocationSnapshot?, scanSeq: Int? = null) {
        check(session != null) { "no open run" }
        triBatcher.addRtt(session, clocks, bssid, fix)
        val held = staged
        if (held != null && (scanSeq == null || scanSeq == held.seq)) {
            mergeRttOnto(held.bssids, bssid, fix)
            held.ranging = true
            held.rttWindowReserved = true
            held.rttReserved += bssid.lowercase()
            held.rttSamples += StagedRttSample(clocks.monoUs, bssid.lowercase(), fix, !liveStill)
            rttNotes += RttNote(clocks, bssid, fix, location)
            return
        }
        lateRtt += 1
    }

    private fun mergeRttOnto(bssids: MutableList<BssidObs>, bssid: String, fix: RttFix): Boolean {
        val index = bssids.indexOfFirst { it.bssid.equals(bssid, ignoreCase = true) }
        if (index < 0) return false
        bssids[index] = bssids[index].copy(rtt = mergeRtt(bssids[index].rtt, fix))
        return true
    }

    /**
     * One real ranging try on the sample still open for [scanSeq].
     * A failed try may set that sample's error text. A success does not.
     * via_group is not a try. A try whose sample has closed is not inserted.
     * The BSSID fix stays where [noteRtt] put it.
     */
    @Suppress("UNUSED_PARAMETER")
    @Synchronized
    fun addRttAttempt(clocks: Clocks, bssid: String, fix: RttFix, scanSeq: Int? = null): Int {
        check(session != null) { "no open run" }
        if (fix.status == "via_group") return 0
        val held = staged ?: return 0
        if (scanSeq != null && scanSeq != held.seq) return 0
        held.ranging = true
        if (fix.status != "success" && held.errorText == null) held.errorText = fix.status
        return held.seq
    }

    /** Probe results stay on the staged scan. A BSSID that was not heard is not stored. */
    @Synchronized
    fun finishRtt(): Int {
        rttNotes.clear()
        return 0
    }

    @Synchronized
    fun addRtt(clocks: Clocks, bssid: String, fix: RttFix, location: LocationSnapshot?): Int {
        noteRtt(clocks, bssid, fix, location)
        return finishRtt()
    }

    /** Advertisements heard in the open sample. An empty window writes nothing. */
    @Synchronized
    fun addBleBatch(clocks: Clocks, ads: List<BleSighting>, location: LocationSnapshot? = null): Int? {
        check(session != null) { "no open run" }
        if (ads.isEmpty()) return null
        val rows = ads.map { ad ->
            SampleRest(
                kind = "ble",
                name = ad.address,
                rssi = ad.rssi,
                adv = ad.adv,
                monoUs = ad.eventMonoUs,
                txPower = ad.txPower,
                placement = ad.placement,
                connectable = ad.connectable,
                primaryPhy = ad.primaryPhy,
                secondaryPhy = ad.secondaryPhy,
                advertisingSid = ad.advertisingSid,
                scanTxPower = ad.scanTxPower,
                periodicInterval = ad.periodicInterval,
                dataStatus = ad.dataStatus,
                duringPause = if (ad.duringPause == true) true else null,
            )
        }
        val held = staged
        if (held != null) {
            held.rest.addAll(rows)
            if (location != null && held.location == null) held.location = location
        }
        if (ads.any { it.duringPause == true }) {
            pauseBle += RecordedLine(
                seq = held?.recordSeq ?: seq + 1,
                type = "scan",
                device = deviceId,
                run = openRunId.orEmpty(),
                level = levelId.orEmpty(),
                clocks = clocks,
                rest = rows,
                location = location,
            )
        }
        if (held != null) return held.recordSeq
        val pause = rows.any { it.duringPause == true }
        return append("scan", clocks, location = if (pause) location else null, rest = rows)
    }

    /** A scan failure or a screen change. Not an advertisement. */
    @Synchronized
    fun addBleState(clocks: Clocks, reason: String? = null, error: Int? = null): Int {
        check(session != null) { "no open run" }
        return append("ble_state", clocks, bleReason = reason, bleError = error)
    }

    /** The phone hello is the 8-byte hash. A session address is not stored in that field. */
    private fun helloHash(address: String): Boolean {
        if (address.length != 16) return false
        return address.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
    }

    @Synchronized
    fun addUwb(clocks: Clocks, sighting: UwbSighting): Int {
        check(session != null) { "no open run" }
        if (staged != null && uwbAccept) uwbSeen += sighting.address
        if (sighting.address.isNotEmpty()) uwbSighted += sighting.address
        val distance = sighting.distanceM
        val held = staged
        if (held != null && distance != null) {
            val venue = levelId?.let { venueForLevel(it) } ?: VenueMap.empty()
            val onBssid = placePhoneRange(held.bssids, sighting, venue)
            if (!onBssid && helloHash(sighting.address)) {
                held.rest.add(
                    SampleRest(
                        kind = "phone",
                        name = sighting.address,
                        distanceM = distance,
                        azimuthDeg = sighting.azimuthDeg,
                        elevationDeg = sighting.elevationDeg,
                        compassHeadingRad = sighting.heading,
                        orientQx = sighting.orientQx,
                        orientQy = sighting.orientQy,
                        orientQz = sighting.orientQz,
                        orientQw = sighting.orientQw,
                        orientFrame = sighting.orientFrame,
                    ),
                )
            }
            held.ranging = true
        }
        val written = append("uwb", clocks, uwbResult = sighting)
        feedNativeTriUwb(clocks, sighting)
        offerAnchorPose(null, listOf(sighting), null, clocks.monoUs * 1_000L)
        return written
    }

    /**
     * Hello hashes ranging in this round. Closing the previous round drops each hash that had no sighting.
     * A peer that sighted stays. [waitFor] is who this scan still waits on; production passes session addresses.
     * The offer itself is written by [offerAnchorPose].
     */
    @Synchronized
    fun armUwbProbes(addresses: Set<String>, nowNs: Long, waitFor: Set<String>) {
        check(session != null) { "no open run" }
        val hadRound = uwbRoundPeers.isNotEmpty()
        if (hadRound) {
            for (peer in uwbRoundPeers) {
                if (peer !in uwbSighted) uwbRoundDrop += peer
            }
        }
        uwbRoundPeers = addresses.toSet()
        uwbSighted.clear()
        if (hadRound) offerAnchorPose(null, emptyList(), null, nowNs)
        uwbExpected.clear()
        uwbExpected.addAll(waitFor)
    }

    /** A probe that failed or disconnected. It does not add a range. */
    @Synchronized
    fun noteUwbProbe(address: String) {
        if (staged == null || !uwbAccept) return
        uwbSeen += address
    }

    /** True while a probe from this cycle has not succeeded, failed, or disconnected. */
    @Synchronized
    fun uwbWaiting(): Boolean = staged != null && uwbAccept && uwbExpected.any { it !in uwbSeen }

    @Synchronized
    fun uwbHeard(): Set<String> = uwbSeen.toSet()

    /** Further phone-UWB results belong to a later cycle. Records already written stay written. */
    @Synchronized
    fun sealUwbCycle() {
        uwbAccept = false
    }

    /**
     * Stop and close write the staged scan from here. The window compass and the Ebyte
     * blanks and the rest of the sample are applied first, the same close [finishScanWindow] performs.
     * A later finish then finds the scan already written.
     */
    @Synchronized
    fun flushUwb(): Int {
        val held = staged ?: return 0
        val start = held.requestedUs
        if (start != null) {
            val now = try {
                AppClock.monoNs() / 1_000L
            } catch (_: Throwable) {
                0L
            }
            val end = maxOf(now, held.clocks.monoUs)
            val (heading, uncertainty) = compassInWindow(start, end)
            held.compassHeading = heading
            held.compassUncertainty = uncertainty
            held.reports = moduleReportsInWindow(start, end)
        }
        return commitStaged()
    }

    /**
     * The 500 ms position tick. It re-offers what remains and removes nothing.
     * A null source list keeps that source. An empty pack still replaces the native offer.
     */
    @Synchronized
    fun expireLiveRanges(nowNs: Long) {
        offerAnchorPose(null, null, null, nowNs)
    }

    /** One Ebyte module line. Written as it arrives, during a scan or between scans. */
    @Synchronized
    fun addModuleRange(clocks: Clocks, range: ModuleRange): Int {
        check(session != null) { "no open run" }
        val written = append("uwb_range", clocks, moduleRange = range)
        feedNativeTriModule(clocks, range)
        offerAnchorPose(null, null, listOf(range), clocks.monoUs * 1_000L)
        val address = range.address
        val distance = range.distanceM
        if (address != null && distance != null) {
            moduleHits.addLast(ModuleHit(clocks.monoUs, address, distance))
            while (moduleHits.size > 4000) moduleHits.removeFirst()
        }
        return written
    }

    /** Start or stop of the attached Ebyte module. */
    @Synchronized
    fun addModuleNote(clocks: Clocks, note: ModuleNote): Int {
        check(session != null) { "no open run" }
        return append("uwb_module", clocks, moduleNote = note)
    }

    @Synchronized
    fun addUwbState(clocks: Clocks, ranging: Boolean): Int {
        check(session != null) { "no open run" }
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
        markSource: String? = null,
        nfcUid: String? = null,
    ): Int {
        check(session != null) { "no open run" }
        val clean = label?.takeIf { it.isNotBlank() }
        val trimmed = markBssid?.trim()?.takeIf { it.isNotEmpty() }
        val bssid = trimmed?.takeUnless { it.equals(REDACTED_BSSID, ignoreCase = true) }
        val id = lldp?.stored()
        markNotes += MarkNote(clean ?: "", bssid, markSource)
        if (id != null) {
            append(
                "association",
                clocks,
                markBssid = bssid,
                lldpChassis = id.chassis,
                lldpPort = id.port,
                lldpSystem = id.system,
            )
        }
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
            markSource = markSource,
            nfcUid = nfcUid,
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
        check(session != null) { "no open run" }
        return append(
            "association",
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
        check(session != null) { "no open run" }
        val mark = marksBySeq[markSeq]
        return append(
            "association",
            clocks,
            markBssid = mark?.bssid,
            location = mark?.location,
            lldpChassis = id.chassis,
            lldpPort = id.port,
            lldpSystem = id.system,
            levelOverride = mark?.level,
        )
    }

    /** Lines already appended for the open run. A new list each call. Does not sync. */
    fun recordedLines(): List<RecordedLine> {
        val open = synchronized(this) {
            flushGnss()
            session
        } ?: return emptyList()
        return open.readRecords()
    }

    /** Published draw state plus a fresh snapshot of the official file and the track. */
    fun liveWalk(): LiveWalk {
        val open = synchronized(this) {
            flushGnss()
            session
        }
        val lines = open?.readRecords() ?: emptyList()
        val place = publishedPlace
        return LiveWalk(lines, place.index, place.drawn)
    }

    fun liveIndex(): PlacementIndex? = publishedPlace.index

    /** Scan poses and marks for this draw. The list is not kept. The 2 Hz trail is not drawn. */
    fun drawSnapshot(): List<RecordedLine> {
        val open: WalkSession?
        val marks: List<RecordedLine>
        synchronized(this) {
            open = session
            marks = ArrayList(markLines)
        }
        val poses = open?.livePoses()
        val scans = if (poses == null) emptyList() else posesToScanLines(decodeMappedPoses(poses))
        val linked = synchronized(this) { attachFirmLinks(scans) }
        val out = ArrayList<RecordedLine>(linked.size + marks.size)
        out.addAll(linked)
        out.addAll(marks)
        return out
    }

    private fun rememberFirmLinks(seq: Int, bssids: List<BssidObs>?) {
        if (bssids.isNullOrEmpty()) return
        val byMac = HashMap<String, FirmLink>()
        for (obs in bssids) {
            val mac = realMac(obs.bssid) ?: continue
            val name = obs.apName?.trim()?.takeIf { it.isNotEmpty() }
            val mld = obs.mld?.trim()?.takeIf { it.isNotEmpty() }
            val mbssid = obs.mbssid?.takeIf { it.isNotEmpty() }
            val rnr = obs.rnr?.takeIf { it.isNotEmpty() }
            if (mbssid == null && mld == null && rnr == null && name == null) continue
            byMac[mac] = FirmLink(mbssid, mld, rnr, name)
        }
        if (byMac.isNotEmpty()) firmLinks[seq] = byMac
    }

    /** Puts mbssid, mld, rnr, and ap_name back on the pose rows for this open run. */
    private fun attachFirmLinks(lines: List<RecordedLine>): List<RecordedLine> {
        if (firmLinks.isEmpty()) return lines
        return lines.map { line ->
            if (line.type != "scan") return@map line
            val links = firmLinks[line.seq] ?: return@map line
            val bssids = line.bssids ?: return@map line
            line.copy(bssids = bssids.map { obs ->
                val mac = realMac(obs.bssid)
                val link = if (mac == null) null else links[mac]
                if (link == null) {
                    obs
                } else {
                    obs.copy(mbssid = link.mbssid, mld = link.mld, rnr = link.rnr, apName = link.apName)
                }
            })
        }
    }

    @Synchronized
    fun noteDrawFailure(error: Throwable) {
        if (drawFailure == null) drawFailure = error.javaClass.name
        if (drawNoted || session == null) return
        drawNoted = true
    }

    fun noteWalkFull() {
        walkFull = true
    }

    /** One guard for sensor writes, marks, association, and placement errors. */
    fun guardWrite(block: () -> Unit): Boolean {
        return try {
            block()
            true
        } catch (full: com.davidlang.walkformat.WalkFullException) {
            noteWalkFull()
            onFileFull?.invoke()
            false
        } catch (error: com.davidlang.walkformat.WalkEncodeException) {
            noteEncodeFailure(error.message)
            false
        } catch (_: IllegalStateException) {
            false
        }
    }

    @Synchronized
    fun noteEncodeFailure(message: String?) {
        encodeFailure = message ?: "encode"
        if (encodeNoted || session == null) return
        encodeNoted = true
    }

    /** Appends placement records through the open writer. Sources of a combine stay untouched. */
    @Synchronized
    fun appendSaved(lines: List<RecordedLine>) {
        val open = checkNotNull(session)
        for (line in lines) {
            if (line.type == "scan") rememberFirmLinks(line.seq, line.bssids)
            open.append(line)
        }
    }

    /**
     * The next lldp line appended after this call, or null when [timeoutMs] expires.
     * Does not read the walk.
     */
    fun awaitNextLldp(timeoutMs: Long): RecordedLine? {
        val deadline = AppClock.nanoTime() + timeoutMs.coerceAtLeast(0L) * 1_000_000L
        synchronized(lldpLock) {
            lldpInbox.clear()
            lldpArmed = true
            try {
                while (lldpInbox.isEmpty() && lldpArmed) {
                    val left = deadline - AppClock.nanoTime()
                    if (left <= 0L) return null
                    val ms = left / 1_000_000L
                    val ns = (left % 1_000_000L).toInt()
                    try {
                        AppClock.wait(lldpLock, ms, ns)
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
                AppClock.wait(this as Object)
            }
        }
    }

    fun noteFieldUt(ut: Double) {
        if (ut.isFinite() && ut >= 0.0) fieldUt = ut
    }

    /** One compass heading. The north alignment stores the spread of the recent headings. */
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
        val open = synchronized(this) { session } ?: return 0
        return open.pendingCount()
    }

    /**
     * Title while this run is recording. Takes the next seq on the recorder lock and appends
     * to the open session. Returns false when this run is not open, so the caller can write a closed file.
     */
    fun writeTitle(runId: String, title: String?): Boolean {
        val open = synchronized(this) {
            val current = session ?: return false
            if (openRunId != runId) return false
            val info = runInfo ?: return true
            val clean = title?.takeIf { it.isNotBlank() }
            val clocks = runClocks ?: Clocks(0L, 0L)
            val wrote = guardWrite {
                seq += 1
                current.append(
                    RecordedLine(
                        seq = seq,
                        type = "run",
                        device = deviceId,
                        run = runId,
                        level = levelId.orEmpty(),
                        clocks = clocks,
                        runInfo = RunInfo(title = clean, appCreated = info.appCreated),
                    ),
                )
                runInfo = info.copy(title = clean)
            }
            if (wrote) current else null
        }
        open?.sync()
        return true
    }

    /** Fsync off the recorder lock. The session does the sync off the main thread. */
    fun syncToDisk() {
        val open = synchronized(this) { session } ?: return
        open.sync()
    }

    fun close() {
        synchronized(this) {
            placeStopped = true
            placeGeneration += 1
            pendingPlace.clear()
            pendingLines.clear()
            (this as Object).notifyAll()
        }
        wakeLldp()
        joinPlacement()
        synchronized(this) {
            if (session != null) {
                guardWrite { finishRtt() }
                guardWrite { flushUwb() }
                guardWrite { flushGnss() }
            }
        }
        val drawn = try {
            drawSnapshot()
        } catch (_: Throwable) {
            emptyList()
        }
        val closing = synchronized(this) {
            if (runHeadPending) sealStartRun(null)
            val open = session ?: return@synchronized null
            val run = openRunId
            if (!run.isNullOrEmpty()) heldWalk = run to drawn
            val nowClocks = try {
                Clocks(AppClock.wallMs(), AppClock.monoNs() / 1_000L)
            } catch (_: Throwable) {
                Clocks(0L, 0L)
            }
            triBatcher.flush(open, nowClocks, { seq += 1; seq }, currentSegmentId, -1, force = true)
            triBatcher.clear()
            session = null
            openRunId = null
            segmentRunId = null
            promptOpen = false
            trail.clear()
            markLines.clear()
            firmLinks.clear()
            pauseBle.clear()
            northAlignmentByGeneration.clear()
            clearAnchorSources()
            resetSegment()
            stopRun.clear()
            sinceMove.clear()
            uwbAccept = false
            rttNotes.clear()
            marksBySeq.clear()
            pendingPlace.clear()
            pendingLines.clear()
            book.clear()
            publishedPlace = PublishedPlace(null, emptyMap())
            open to run
        }
        wakeLldp()
        if (closing != null) {
            closing.first.close()
            attemptsWriter?.close(fsync = true)
            attemptsWriter = null
            val run = closing.second
            if (run != null) {
                val tokens = levelTokens()
                if (tokens.size > namedLevelCount) {
                    runs.renameForLevels(run, tokens, namedFormat, namedStamp, namedVenue, namedDevice, combined = false)
                }
                runs.release(run)
            }
        }
        placeWorker?.shutdownNow()
        placeWorker = null
    }

    private fun levelTokens(): List<Pair<String, String?>> = levelOrder.map { it to catalog.label(it) }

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
        moduleRange: ModuleRange? = null,
        moduleNote: ModuleNote? = null,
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
        northAlignment: NorthAlignment? = null,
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
        how: String? = null,
        durationUs: Long? = null,
        dropped: Int? = null,
        gpsOriginLat: Double? = null,
        gpsOriginLon: Double? = null,
        levelBleRecord: Boolean? = null,
        errorClass: String? = null,
        errorText: String? = null,
        stampAs: String? = null,
        presetSeq: Int? = null,
        sourceRun: String? = null,
        markSource: String? = null,
        nfcUid: String? = null,
        uncertaintyM: Double? = null,
        compassHeadingRad: Double? = null,
        compassUncertaintyRad: Double? = null,
        ranging: Boolean = false,
        rest: List<SampleRest>? = null,
        calculated: CalculatedPosition? = null,
        adoptSegment: Boolean = true,
    ): Int {
        val session = checkNotNull(this.session)
        val level = levelOverride ?: checkNotNull(levelId)
        val run = checkNotNull(openRunId)
        val venueStamp = if (type == "level") venueLive else null
        val stamped = if (type == "north_align" || type == "placement" || type == "gnss" || type == "rtcm" || type == "heading") {
            location
        } else {
            stamp(stampAs ?: type, location)
        }
        val located = if (type == "scan" || type == "mark") {
            attachCompass(stamped, compassHeadingRad, compassUncertaintyRad, clocks.monoUs, live = type == "mark")
        } else {
            stamped
        }
        val unplaced = if (type == "scan" || type == "mark" || type == "rtt") {
            if (located?.goodSource == null) true else null
        } else {
            null
        }
        val lineSeq = if (presetSeq != null) {
            if (presetSeq > seq) seq = presetSeq
            presetSeq
        } else {
            seq += 1
            seq
        }
        val segmentStamp = liveSegment(type, located, adoptSegment)
        val line = RecordedLine(
            seq = lineSeq,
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
            markSource = markSource,
            nfcUid = nfcUid,
            bssids = bssids,
            location = located,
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
            moduleRange = moduleRange,
            moduleNote = moduleNote,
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
            sourceRun = if (type == "placement") sourceRun else segmentRunId,
            northAlignment = northAlignment,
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
            mapId = if (type == "level") level else null,
            gpsOriginLat = if (type == "level") gpsOriginLat else null,
            gpsOriginLon = if (type == "level") gpsOriginLon else null,
            levelBleRecord = if (type == "level") levelBleRecord else null,
            errorClass = if (type == "placement_error") errorClass else null,
            errorText = if (type == "scan" || type == "placement_error") errorText else null,
            how = if (type == "scan") how else null,
            durationUs = if (type == "scan") durationUs else null,
            dropped = if (type == "scan") dropped else null,
            segmentId = segmentStamp,
            uncertaintyM = if (type == "position") uncertaintyM else null,
            compassHeadingRad = if (type == "scan") compassHeadingRad else null,
            compassUncertaintyRad = if (type == "scan") compassUncertaintyRad else null,
            ranging = if (type == "scan" && ranging) true else null,
            rest = if (type == "scan") rest else null,
            calculated = if (type == "scan") calculated else null,
        )
        if (type == "gps" || type == "position") {
            val loc = line.location
            val ar = loc?.arcore ?: trail.lastOrNull()?.location?.arcore
            val gps = loc?.gps
            val east = loc?.gpsEastM
            val north = loc?.gpsNorthM
            if (gps != null && east != null && north != null && (gps.source == "differential" || !walkGpsDifferential)) {
                writeMeasuredFix(SEG_GPS, east, north, gps, ar, clocks.monoUs)
                if (gps.source == "differential") {
                    walkGpsDifferential = true
                    heldDifferential = HeldGps(east, north, gps, clocks.monoUs)
                    gpsPosePending = false
                }
            }
        }
        pendingStop = null
        val graded = if (type == "scan") {
            val known = book.gradeOf(line)
            if (known == null) line else line.copy(stretchGrade = known.first, stretchYaw = known.second)
        } else {
            line
        }
        if (type == "position") {
            val prev = trail.lastOrNull()
            if (prev != null && stillPair(prev, graded)) {
                if (stopRun.isEmpty()) stopRun += prev
                stopRun += graded
            } else {
                stopRun.clear()
                sinceMove.clear()
            }
            trail += graded
        }
        if (type == "gps") {
            val fix = graded.location?.gps
            if (fix != null) sinceMove += HeldDiff(graded.clocks.monoUs, fix)
        }
        if (type == "mark") {
            marksBySeq[seq] = OpenMark(level, located, markBssid)
            markLines += graded
        }
        if (type == "association" && graded.lldpChassis != null) noteLldp(graded)
        appendedSinceLog += 1
        if (type == "scan") rememberFirmLinks(graded.seq, graded.bssids)
        val extras = LinkedHashMap<String, Any>()
        stopExtras?.let { extras.putAll(it) }
        if (type != "placement" && type != "placement_save" && type != "placement_error") {
            session.append(graded, extras)
        }
        if (type != "level" && originToWrite == level && originNoted.add(level)) {
            originToWrite = null
            writeLevel(clocks)
        }
        if (type in setOf("position", "mark", "north_align", "scan", "gps", "gnss", "uwb")) {
            val placedLine = if (type == "scan") {
                val slim = retainedForMap(graded)
                if (graded.scanSeq != null) slim.copy(seq = graded.scanSeq) else slim
            } else {
                graded
            }
            schedulePlacement(placedLine)
        }
        return graded.seq
    }

    private fun stopMean(location: LocationSnapshot?): LocationSnapshot? {
        pendingStop = null
        if (stopRun.size < 2) return location
        val level = levelId ?: return location
        var packedN = 0
        fun push(east: Double, north: Double, fix: Fix, differential: Boolean) {
            val alt = fix.altitudeM
            val acc = fix.accuracyM
            val vacc = fix.verticalAccuracyM
            val hasSigma = acc != null && acc.isFinite() && acc > 0.0
            val hasAlt = alt != null && alt.isFinite()
            val hasV = vacc != null && vacc.isFinite() && vacc > 0.0
            var flags = 0
            if (hasSigma) flags = flags or 1
            if (hasAlt) flags = flags or 2
            if (hasV) flags = flags or 4
            if (differential) flags = flags or 8
            val at = packedN * 8
            if (at + 8 > stopPacked.size) stopPacked = stopPacked.copyOf(at + 64)
            stopPacked[at] = east
            stopPacked[at + 1] = north
            stopPacked[at + 2] = alt ?: 0.0
            stopPacked[at + 3] = if (hasSigma) acc!! else 0.0
            stopPacked[at + 4] = if (hasV) vacc!! else 0.0
            stopPacked[at + 5] = (fix.timeMs ?: 0L).toDouble()
            stopPacked[at + 6] = flags.toDouble()
            stopPacked[at + 7] = 0.0
            packedN += 1
        }
        for (line in stopRun) {
            val fix = line.location?.gps ?: continue
            val east = line.location?.gpsEastM ?: continue
            val north = line.location?.gpsNorthM ?: continue
            push(east, north, fix, fix.source == "differential")
        }
        val origin = gpsOrigins[level]
        val start = stopRun.first().clocks.monoUs
        if (origin != null) {
            for (held in sinceMove) {
                if (held.monoUs < start) continue
                val (east, north) = localMeters(held.fix.lat, held.fix.lon, origin.lat, origin.lon)
                push(east, north, held.fix, held.fix.source == "differential")
            }
        }
        val n = packedN
        if (n == 0) return location
        val out = DoubleArray(12)
        val info = runInfo
        val estimated = if ((info?.stopCorrSource ?: "estimated") == "time") 0 else 1
        val rc = com.davidlang.walkformat.Engine.stopMean(
            stopPacked,
            n,
            estimated,
            info?.gpsCorrTimeS ?: 30.0,
            info?.stopCorrMinFixes ?: 10,
            out,
        )
        if (rc != com.davidlang.walkformat.Engine.OK || out[11] == 0.0) return location
        val latLon = if (origin != null) metersToLatLon(out[0], out[1], origin.lat, origin.lon) else null
        if (latLon != null) {
            val extras = LinkedHashMap<String, Any>()
            extras["lat"] = latLon.first
            extras["lon"] = latLon.second
            if (out[9] != 0.0) extras["alt"] = out[2]
            extras["err_horizontal"] = out[3]
            if (out[9] != 0.0) extras["err_up"] = out[4]
            extras["claimed_horizontal"] = out[3]
            if (out[9] != 0.0) extras["claimed_up"] = out[4]
            extras["source"] = 1
            extras["inputs"] = stopRun.map { it.seq }
            extras["n"] = out[5].toInt()
            extras["n_eff"] = out[6]
            extras["rho"] = out[7]
            extras["method"] = if (estimated == 0) 1 else 2
            extras["corr_time"] = ((info?.gpsCorrTimeS ?: 30.0) * 1000.0).toInt()
            stopExtras = extras
            append("stop", stopRun.last().clocks)
            stopExtras = null
        }
        return location
    }

    private fun noteLldp(line: RecordedLine) {
        synchronized(lldpLock) {
            if (!lldpArmed) return
            lldpInbox.add(line)
            lldpLock.notifyAll()
        }
    }

    private fun schedulePlacement(line: RecordedLine) {
        if (placeStopped || session == null) return
        pendingPlace.add(line.seq)
        pendingLines[line.seq] = line
        startPlaceWorker()
        (this as Object).notifyAll()
    }

    private fun startPlaceWorker() {
        val existing = placeWorker
        if (existing != null && !existing.isShutdown) return
        val name = "walk-place"
        placeThreadName = name
        val generation = placeGeneration
        val worker = AppClock.singleThread { runnable ->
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
        val rawFixes: List<RecordedLine>?,
    )

    private fun placeLoop(generation: Int) {
        while (true) {
            val job = synchronized(this) {
                if (generation != placeGeneration) return
                while (pendingPlace.isEmpty() && !placeStopped && generation == placeGeneration) {
                    try {
                        AppClock.wait(this as Object)
                    } catch (_: InterruptedException) {
                        if (generation != placeGeneration || (placeStopped && pendingPlace.isEmpty())) return
                    }
                }
                if (generation != placeGeneration) return
                if (placeStopped && pendingPlace.isEmpty()) return
                val batch = ArrayList<RecordedLine>(pendingPlace.size)
                while (pendingPlace.isNotEmpty()) {
                    val seq = pendingPlace.removeFirst()
                    val line = pendingLines.remove(seq) ?: continue
                    batch.add(line)
                }
                val levels = HashSet(book.levels())
                for (line in batch) levels.add(line.level)
                val venues = HashMap<String, VenueMap>(levels.size)
                for (level in levels) venues[level] = venueForLevel(level)
                val fast = book.canFast(batch, venues)
                val prevDrawn = HashMap(book.drawn)
                book.rememberVenues(venues)
                book.note(batch)
                solvingNow = true
                PlacePass(batch, fast, null, venues, placeSettings(), prevDrawn, null)
            }
            var notify: (() -> Unit)? = null
            try {
                placementPassHook?.invoke(job.batch)
                val started = AppClock.nanoTime()
                val touched = if (job.fast) {
                    book.fast(job.batch, job.settings)
                } else {
                    book.full(job.snapshot ?: emptyList(), job.batch, job.venues, job.settings, job.rawFixes)
                }
                lastPassNanos = AppClock.nanoTime() - started
                synchronized(this) {
                    if (session != null) publishDrawn(job, touched.drawn)
                    solvingNow = false
                    (this as Object).notifyAll()
                    notify = onPlaced
                }
            } catch (t: Throwable) {
                synchronized(this) {
                    val name = t.javaClass.name
                    if (placementErrors.add(name)) {
                        drawFailure = name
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
            var placement = drawn.getValue(key)
            val prevMem = job.prevDrawn[key]
            if (prevMem != null) {
                val oldRank = anchorRank(prevMem)
                val newRank = anchorRank(placement)
                val venueTie = (prevMem.into ?: INTO_WALK) == INTO_VENUE &&
                    (placement.into ?: INTO_WALK) == INTO_VENUE
                val movedM = shiftMeters(key, prevMem, placement) ?: 0.0
                val move = com.davidlang.walkformat.Engine.anchorMove(
                    oldRank,
                    newRank,
                    prevMem.accuracyM ?: 0.0,
                    placement.accuracyM ?: 0.0,
                    if (venueTie) 1 else 0,
                    gradeRank(placement.grade),
                    gradeRank(prevMem.grade),
                    movedM,
                    job.settings.displayMergeM,
                )
                val rankUp = newRank > oldRank
                val rankDown = newRank < oldRank
                val gradeDown = gradeRank(placement.grade) < gradeRank(prevMem.grade)
                if (move == 0 && (rankDown || (!rankUp && gradeDown))) {
                    val unused = placement.rejected.filter { it.reason == REJECT_RESIDUAL }.maxByOrNull { it.residualM }
                    if (unused != null && (pendingUnusedFixM == null || unused.residualM > pendingUnusedFixM!!)) {
                        pendingUnusedFixM = unused.residualM
                    }
                    book.drawn[key] = prevMem
                    continue
                }
                if (move == 0) {
                    placement = placement.copy(
                        tx = prevMem.tx,
                        ty = prevMem.ty,
                        scale = prevMem.scale,
                        yawRad = prevMem.yawRad,
                        accuracyM = prevMem.accuracyM,
                    )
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
        }
        pendingShift = best
        publishedPlace = PublishedPlace(
            if (book.drawn.isEmpty()) null else book.placementIndex(),
            HashMap(book.drawn),
        )
    }

    /** Venue tie outranks a walk-local fit of the same grade. Grade stays a separate argument. */
    private fun anchorRank(placement: StretchPlacement): Int {
        val grade = gradeRank(placement.grade)
        return if ((placement.into ?: INTO_WALK) == INTO_VENUE) grade + 4 else grade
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
        val anchor = northAlignmentByGeneration[generation] ?: return 0.0
        if (levelId != level || activeRunId != run) return 0.0
        val heading = anchor.heading
        return heading ?: 0.0
    }

    /**
     * A position line is the live sample: it may reset drift.
     * An observation that already has a place, and every RTT snapshot, does not.
     * A bracket's good_source and gps meters stay as they are.
     */
    /**
     * Compass for a sample or an anchor. A scan uses the window heading and spread.
     * A mark uses the latest offset at [monoUs]. Accuracy, generation, and field strength
     * come from the alignment current at this write. A missing number stays absent.
     */
    private fun attachCompass(
        location: LocationSnapshot?,
        heading: Double?,
        spread: Double?,
        monoUs: Long,
        live: Boolean,
    ): LocationSnapshot? {
        if (location?.compass != null) return location
        val generation = currentSegmentId
        val align = generation?.let { northAlignmentByGeneration[it] }
        val liveHeading = if (live) latestOffset(monoUs) else null
        val knownHeading = heading?.takeIf { it.isFinite() }
            ?: liveHeading
            ?: if (live) align?.heading?.takeIf { it.isFinite() } else null
        val knownSpread = when {
            spread != null && spread.isFinite() -> spread
            live && liveHeading != null -> offsetSpread(monoUs)
            live -> align?.fieldSpreadRad?.takeIf { it.isFinite() }
            else -> null
        }
        if (knownHeading == null && knownSpread == null) return location
        val reading = CompassReading(
            heading = knownHeading,
            accuracyRad = align?.headingAccuracyRad?.takeIf { it.isFinite() },
            generation = generation,
            fieldUt = fieldUt?.takeIf { it.isFinite() },
            spreadRad = knownSpread,
        )
        if (reading.isEmpty()) return location
        if (location == null) return LocationSnapshot(compass = reading)
        return location.copy(compass = reading)
    }

    private fun latestOffset(monoUs: Long): Double? {
        var latest: Double? = null
        for ((us, value) in offsetRing) {
            if (us <= monoUs && value.isFinite()) latest = value
        }
        return latest
    }

    /** One sample, and a steady set, store a spread of 0. No sample stays unknown. */
    private fun offsetSpread(monoUs: Long): Double? {
        val samples = ArrayList<Double>()
        for ((us, value) in offsetRing) {
            if (us <= monoUs && value.isFinite()) samples += value
        }
        if (samples.isEmpty()) return null
        return headingSpread(samples) ?: 0.0
    }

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

    private class HeldGps(val east: Double, val north: Double, val fix: Fix, val timeUs: Long)

    private class OpenMark(val level: String, val location: LocationSnapshot?, val bssid: String?)

    private class RttNote(val clocks: Clocks, val bssid: String, val fix: RttFix, val location: LocationSnapshot?)

    private class StagedRttSample(
        val monoUs: Long,
        val bssid: String,
        val fix: RttFix,
        val moving: Boolean,
    )

    private class StagedScan(
        val clocks: Clocks,
        val bssids: MutableList<BssidObs>,
        var location: LocationSnapshot?,
        val association: Association?,
        val cached: Boolean?,
        val resultsUpdated: Boolean?,
        val requestedUs: Long?,
        val how: String?,
        val durationUs: Long?,
        val dropped: Int?,
        val seq: Int,
        val recordSeq: Int,
        var compassHeading: Double? = null,
        var compassUncertainty: Double? = null,
        var reports: List<ModuleReport>? = null,
        var ranging: Boolean = false,
        val rest: MutableList<SampleRest> = ArrayList(),
        var errorText: String? = null,
        var rttWindowReserved: Boolean = false,
        val rttReserved: MutableSet<String> = HashSet(),
        val rttSamples: MutableList<StagedRttSample> = ArrayList(),
    )

    private class ModuleHit(val us: Long, val address: String, val distanceM: Double)

    private data class LiveRange(val x: Double, val y: Double, val range: Double, val sigma: Double, val atNs: Long)

    /** One live range per Wi-Fi BSSID. Written only by [offerAnchorPose]. */
    private val anchorWifi = LinkedHashMap<String, LiveRange>()

    /** One live range per phone hello hash. Written only by [offerAnchorPose]. */
    private val anchorUwb = LinkedHashMap<String, LiveRange>()

    /** One live range per Ebyte address. Written only by [offerAnchorPose]. */
    private val anchorEbyte = LinkedHashMap<String, LiveRange>()

    /** The last array passed to the live anchor. A phone-UWB offer and a scan offer share it. */
    internal var lastAnchorOffer: DoubleArray = DoubleArray(0)
        private set

    /** Phone-UWB peers in the open round, which of them sighted, and peers the close should drop. */
    private var uwbRoundPeers: Set<String> = emptySet()
    private val uwbSighted = HashSet<String>()
    private val uwbRoundDrop = ArrayList<String>()

    /** Previous Ebyte address the sorted loop has reported. Elapsed time does not move it. */
    private var ebyteCursor: String? = null

    /** Last heading [addHeading] stored, and its monotonic time in microseconds. */
    private var storedHeading: Double? = null
    private var storedHeadingUs: Long = -1L
    private val headingRing = ArrayDeque<Pair<Long, Double>>()
    private val offsetRing = ArrayDeque<Pair<Long, Double>>()
    private val moduleHits = ArrayDeque<ModuleHit>()
    private val reservedPlace = HashSet<Int>()
    private val placeSlotScore = HashMap<Int, Int>()

    /** ARCore generation that is tracking. Copied onto records at append. Not rewritten later. */
    private var currentSegmentId: Int? = null

    /** True after a generation has been current. Loss then leaves segment 0 alone. */
    private var hadLiveSegment = false

    /** Last generation that was current, kept across tracking loss for the next bridge. */
    private var lastSegmentId: Int? = null

    /** Last tracking pose, used as the previous-segment bridge when a new generation starts. */
    private var lastTrackingPose: ArFix? = null

    private fun resetSegment() {
        currentSegmentId = null
        hadLiveSegment = false
        lastSegmentId = null
        lastTrackingPose = null
        heldDifferential = null
        gpsPosePending = false
        declinationDeg = null
        dirSlotSet = false
        dirSlotErr = null
        dirSlotHeadingRad = null
        dirSlotErrRad = null
        dirSlotIsTrue = false
        stepsSlotSet = false
        stepsSlotTotal = null
        segStepsOriginX = null
        segStepsOriginY = null
        segStepsLastX = null
        segStepsLastY = null
        segStepsDist = 0.0
        segStepsIsTrue = false
        segStepsLast = null
        triStatus = TriStatusSnapshot()
        triBatcher.clear()
        try {
            com.davidlang.walkformat.Engine.triResetSegment()
        } catch (_: Throwable) {
        }
        segGpsSamples.clear()
        maxSegmentId = 0
        uwbRoundPeers = emptySet()
        uwbSighted.clear()
        uwbRoundDrop.clear()
        ebyteCursor = null
        storedHeading = null
        storedHeadingUs = -1L
        headingRing.clear()
        offsetRing.clear()
        moduleHits.clear()
        reservedPlace.clear()
        placeSlotScore.clear()
    }

    /**
     * A live tracking pose updates which generation is current. A pose kept from an earlier fix does not.
     * The id current at this write is what the record stores.
     */
    private fun liveSegment(type: String, location: LocationSnapshot?, adopt: Boolean = true): Int? {
        if (adopt && (type == "position" || type == "breadcrumb")) {
            val ar = location?.arcore
            if (ar != null) {
                if (ar.tracking == "TRACKING") adoptSegmentId(ar.generation, ar) else adoptSegmentId(null)
            }
        }
        val ar = location?.arcore
        if (ar != null && ar.tracking == "TRACKING" && ar.generation == currentSegmentId) lastTrackingPose = ar
        return if (type in SEGMENT_TYPES) currentSegmentId else null
    }

    /** Segment 0 is the walk-start block. After a generation has been current, loss writes nothing. */
    private fun segmentToUpdate(): Int? {
        currentSegmentId?.let { return it }
        if (hadLiveSegment) return null
        return 0
    }

    private fun adoptSegmentId(generation: Int?, pose: ArFix? = null) {
        val previous = currentSegmentId
        val lastActive = previous ?: lastSegmentId
        val opened = generation != null && generation != lastActive
        if (opened) session?.reserveSegment(generation)
        if (generation != null && generation > maxSegmentId) maxSegmentId = generation
        if (previous != null) lastSegmentId = previous
        currentSegmentId = generation
        if (generation != null) hadLiveSegment = true
        if (opened) {
            gpsSlotLat = null
            gpsSlotLon = null
            gpsSlotTime = null
            gpsSlotTotal = null
            gpsSlotFilled = false
            dirSlotSet = false
            dirSlotErr = null
            dirSlotHeadingRad = null
            dirSlotErrRad = null
            dirSlotIsTrue = false
            stepsSlotSet = false
            stepsSlotTotal = null
            segStepsOriginX = null
            segStepsOriginY = null
            segStepsLastX = null
            segStepsLastY = null
            segStepsDist = 0.0
            segStepsIsTrue = false
            segStepsLast = null
            try {
                com.davidlang.walkformat.Engine.triResetSegment()
            } catch (_: Throwable) {
            }
            segGpsSamples.clear()
            copyHeldGps(generation, pose, requirePose = false)
        } else if (gpsPosePending && generation != null) {
            copyHeldGps(generation, pose, requirePose = true)
        }
    }

    /**
     * The held differential fix on this segment. A copy at segment open may have no pose yet.
     * The first tracking pose of that same generation fills it and is not replaced by a later one.
     */
    private fun copyHeldGps(generation: Int, pose: ArFix?, requirePose: Boolean) {
        val held = heldDifferential
        if (held == null) {
            gpsPosePending = false
            return
        }
        val ar = pose?.takeIf { it.tracking == "TRACKING" && it.generation == generation }
        if (requirePose && ar == null) return
        writeMeasuredFix(SEG_GPS, held.east, held.north, held.fix, ar, held.timeUs)
        gpsPosePending = ar == null
    }

    private fun writeMeasuredFix(entry: Int, east: Double, north: Double, fix: Fix, ar: ArFix?, timeUs: Long) {
        if (entry != SEG_GPS || segmentToUpdate() == null) return
        val projection = poseCumulativeM?.takeIf { it.isFinite() && it >= 0.0 }
        val filled = fix.accuracyM == null
        val measured = if (filled) fix.copy(accuracyM = FILLED_GPS_ACCURACY_M) else fix
        val total = gpsTotalM(measured, projection)
        val stored = gpsSlotTotal
        if (gpsSlotLat != null) {
            val replace = when {
                gpsSlotFilled -> true
                filled -> false
                else -> total != null && stored != null && total < stored
            }
            if (!replace) return
        }
        gpsSlotLat = fix.lat
        gpsSlotLon = fix.lon
        gpsSlotTime = fix.timeMs
        gpsSlotTotal = total
        gpsSlotFilled = filled
        val t0 = runClocks?.utcMs
        val dt = if (fix.timeMs != null && t0 != null) (fix.timeMs - t0).toDouble() else Double.NaN
        updateSegmentEntry(
            SEG_GPS,
            segGps(
                lat = fix.lat,
                lon = fix.lon,
                alt = fix.altitudeM,
                errHoriz = measured.accuracyM,
                errUp = fix.verticalAccuracyM,
                shiftEast = if (fix.source == "differential") fix.rtcmShiftEastM else null,
                shiftNorth = if (fix.source == "differential") fix.rtcmShiftNorthM else null,
                shiftUp = if (fix.source == "differential") fix.rtcmShiftUpM else null,
                projection = projection,
                timeMs = dt,
            ),
        )
    }

    /**
     * Measurement error is the root-sum-square of the known axes. East and north are not stored
     * separately, so horizontal accuracy is that pair. A missing axis is left out. The projection
     * is added afterwards, and it does not have to be smaller on its own.
     */
    private fun gpsTotalM(fix: Fix, projection: Double?): Double? {
        var sum = 0.0
        var n = 0
        val horiz = fix.accuracyM
        if (horiz != null && horiz.isFinite() && horiz >= 0.0) {
            sum += horiz * horiz
            n += 1
        }
        val up = fix.verticalAccuracyM
        if (up != null && up.isFinite() && up >= 0.0) {
            sum += up * up
            n += 1
        }
        if (n == 0) return null
        val extra = projection?.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
        return Math.sqrt(sum) + extra
    }

    private fun openRunUtc(): Long? = trail.firstOrNull { it.type == "run" }?.clocks?.utcMs

    /** A phone that has left this round drops out of the live offer. */
    @Synchronized
    fun dropAnchorPhone(hello: String) {
        if (hello.isEmpty() || anchorUwb.remove(hello) == null) return
        val now = try {
            AppClock.monoNs()
        } catch (_: Throwable) {
            0L
        }
        offerAnchorPose(null, null, null, now)
    }

    private fun clearAnchorSources() {
        anchorWifi.clear()
        anchorUwb.clear()
        anchorEbyte.clear()
        lastAnchorOffer = DoubleArray(0)
        com.davidlang.walkformat.Engine.offerAnchorPose(lastAnchorOffer)
        try {
            com.davidlang.walkformat.Engine.triResetSegment()
        } catch (_: Throwable) {
        }
    }

    private fun beginNativeTriWindow(venue: VenueMap) {
        val north = resolveVenueNorth(venue)
        try {
            com.davidlang.walkformat.Engine.triBeginWindow(
                packTriSettings(placeSettings()),
                packTriContext(north, declinationDeg != null),
            )
        } catch (_: Throwable) {
        }
    }

    private fun feedNativeTriUwb(clocks: Clocks, sighting: UwbSighting) {
        val openSession = session ?: return
        val level = levelId
        val venue = if (level != null) venueForLevel(level) else VenueMap.empty()
        val north = resolveVenueNorth(venue)
        val pt = knownPointForUwb(venue, sighting.address, level)
        val hasQ = sighting.orientQx != null && sighting.orientQy != null &&
            sighting.orientQz != null && sighting.orientQw != null
        val attSource = when {
            hasQ -> TRI_ATT_ORIENT_Q
            sighting.heading != null -> TRI_ATT_HEADING
            else -> TRI_ATT_NONE
        }
        val orientTrue = sighting.orientFrame == "true" || (sighting.orientFrame == null && declinationDeg != null)
        val headingTrue = declinationDeg != null
        val (ints, doubles) = packTriSampleArrays(
            tS = clocks.monoUs / 1_000_000.0,
            moving = !liveStill,
            point = pt,
            distanceM = sighting.distanceM,
            stddevM = null,
            azimuthDeg = sighting.azimuthDeg,
            elevationDeg = sighting.elevationDeg,
            qx = sighting.orientQx,
            qy = sighting.orientQy,
            qz = sighting.orientQz,
            qw = sighting.orientQw,
            orientIsTrue = orientTrue,
            headingRad = sighting.heading,
            headingIsTrue = headingTrue,
            headingErrRad = latestHeadingAccuracyRad,
            fieldUt = fieldUt,
            attSource = attSource,
        )
        triBatcher.addUwb(openSession, clocks, sighting, fieldUt)
        try {
            com.davidlang.walkformat.Engine.triSetContext(
                packTriSettings(placeSettings()),
                packTriContext(north, declinationDeg != null),
            )
            com.davidlang.walkformat.Engine.triAddSample(sighting.address, TRI_KIND_UWB_PHONE, ints, doubles)
        } catch (_: Throwable) {
        }
        maybeFlushBetweenScans(openSession, clocks, north)
    }

    private fun feedNativeTriModule(clocks: Clocks, range: ModuleRange) {
        val openSession = session ?: return
        val level = levelId
        val venue = if (level != null) venueForLevel(level) else VenueMap.empty()
        val north = resolveVenueNorth(venue)
        val addr = range.address.orEmpty()
        val pt = if (addr.isNotEmpty()) knownPointForUwb(venue, addr, level) else null
        val (ints, doubles) = packTriSampleArrays(
            tS = clocks.monoUs / 1_000_000.0,
            moving = !liveStill,
            point = pt,
            distanceM = range.distanceM,
            stddevM = null,
            ebyteQual = ebyteQualCode(range.qual),
            ebyteStale = range.stale == true,
            ebyteBuffered = range.buffered == true,
        )
        triBatcher.addModule(openSession, clocks, range)
        try {
            com.davidlang.walkformat.Engine.triSetContext(
                packTriSettings(placeSettings()),
                packTriContext(north, declinationDeg != null),
            )
            com.davidlang.walkformat.Engine.triAddSample(addr, TRI_KIND_UWB_MODULE, ints, doubles)
        } catch (_: Throwable) {
        }
        maybeFlushBetweenScans(openSession, clocks, north)
    }

    private fun maybeFlushBetweenScans(openSession: WalkSession, clocks: Clocks, north: VenueNorthResolution) {
        val running = try {
            unpackTriOutcome(com.davidlang.walkformat.Engine.triGetRunning())
        } catch (_: Throwable) {
            null
        }
        if (running != null && !running.busy) {
            val st = statusFromTriCode(running.statusCode, !liveStill)
            val errH = running.calculated?.errHorizontal ?: Double.NaN
            triStatus = TriStatusSnapshot(st, errH, false)
        }
        if (staged == null && triBatcher.duePeriodic(clocks.monoUs)) {
            if (running != null) {
                triBatcher.addSolution(openSession, clocks, -1, running, north)
            }
            triBatcher.flush(
                session = openSession,
                clocks = clocks,
                nextSeq = { seq += 1; seq },
                segmentId = currentSegmentId,
                scanSeq = -1,
                force = false,
            )
        }
    }

    private fun runCommitTriangulation(
        openSession: WalkSession,
        held: StagedScan,
        venue: VenueMap,
        level: String?,
        north: VenueNorthResolution,
    ): NativeTriOutcome? {
        val rttInputs = ArrayList<StagedRttSample>(held.rttSamples.size + held.bssids.size)
        val seenRttBssids = HashSet<String>(held.rttSamples.size)
        for (sample in held.rttSamples) {
            rttInputs += sample
            seenRttBssids += sample.bssid
        }
        for (obs in held.bssids) {
            val fix = obs.rtt ?: continue
            val key = obs.bssid.lowercase()
            if (key !in seenRttBssids) {
                rttInputs += StagedRttSample(held.clocks.monoUs, key, fix, !liveStill)
            }
        }
        val rttIds = Array(rttInputs.size) { "" }
        val rttInts = IntArray(rttInputs.size * 14)
        val rttDoubles = DoubleArray(rttInputs.size * 19)
        for (i in rttInputs.indices) {
            val sample = rttInputs[i]
            val fix = sample.fix
            val pt = knownPointForBssid(venue, sample.bssid, level)
            val (iv, dv) = packTriSampleArrays(
                tS = sample.monoUs / 1_000_000.0,
                moving = sample.moving,
                point = pt,
                distanceM = fix.distanceM,
                stddevM = fix.distanceStddevM,
                rttStatus = rttStatusCode(fix),
                rttAttempts = fix.attempts ?: 1,
                rttSuccesses = fix.successes ?: if (rttStatusCode(fix) == 1) 1 else 0,
            )
            rttIds[i] = sample.bssid
            System.arraycopy(iv, 0, rttInts, i * 14, 14)
            System.arraycopy(dv, 0, rttDoubles, i * 19, 19)
        }
        val ar = held.location?.arcore?.takeIf { it.tracking == "TRACKING" && it.generation == currentSegmentId }
            ?: lastTrackingPose?.takeIf { it.tracking == "TRACKING" && it.generation == currentSegmentId }
        val st = held.location?.steps ?: segStepsLast
        val motion = packTriMotion(
            ar = ar,
            arCumErr = poseCumulativeM,
            segDirRad = dirSlotHeadingRad,
            segDirErrRad = dirSlotErrRad,
            segDirIsTrue = dirSlotIsTrue,
            steps = st,
            stepsOriginX = segStepsOriginX,
            stepsOriginY = segStepsOriginY,
            stepsDistSinceOpen = segStepsDist,
            stepsErr = drift.meters,
            stepsIsTrue = if (st != null) (st.flags and 1) == 0 else segStepsIsTrue,
        )
        val gpsTie = packTriGpsTie(held.location?.gps, north)
        val raw = try {
            com.davidlang.walkformat.Engine.triSetContext(
                packTriSettings(placeSettings()),
                packTriContext(north, declinationDeg != null),
            )
            com.davidlang.walkformat.Engine.triCommit(
                walkHandle = openSession.officialHandle(),
                segmentId = segmentToUpdate() ?: -1,
                scanSeq = held.recordSeq,
                tS = held.clocks.monoUs / 1_000_000.0,
                hadReservedRtt = if (held.rttWindowReserved) 1 else 0,
                extraRttIds = if (rttInputs.isNotEmpty()) rttIds else null,
                extraRttInts = if (rttInputs.isNotEmpty()) rttInts else null,
                extraRttDoubles = if (rttInputs.isNotEmpty()) rttDoubles else null,
                motion = motion,
                gpsTie = gpsTie,
                fillAccuracyM = FILLED_GPS_ACCURACY_M,
            )
        } catch (_: Throwable) {
            null
        }
        val outcome = unpackTriOutcome(raw)
        if (outcome != null) {
            val nextState = statusFromTriCode(outcome.statusCode, !liveStill)
            val errH = outcome.calculated?.errHorizontal ?: Double.NaN
            triStatus = TriStatusSnapshot(nextState, errH, false)
        }
        return outcome
    }

    /**
     * Current Ebyte slots, ordered by address. [address] overwrites its slot after this returns.
     * Targets strictly between the previous report and this one are removed, wrapping at the ends.
     * The same address again is a full loop, so every other slot is removed.
     */
    private fun passEbyte(address: String) {
        val cursor = ebyteCursor
        if (cursor != null) {
            if (cursor == address) {
                val others = anchorEbyte.keys.filter { it != address }
                for (key in others) anchorEbyte.remove(key)
            } else {
                val ring = (anchorEbyte.keys + cursor + address).filter { it.isNotEmpty() }.distinct().sorted()
                val from = ring.indexOf(cursor)
                val to = ring.indexOf(address)
                if (from >= 0 && to >= 0) {
                    var i = from + 1
                    if (i == ring.size) i = 0
                    while (i != to) {
                        anchorEbyte.remove(ring[i])
                        i += 1
                        if (i == ring.size) i = 0
                    }
                }
            }
        }
        ebyteCursor = address
    }

    /**
     * A null list keeps that source. A scan replaces the Wi-Fi slots. A phone-UWB list updates those
     * peers, and a closed round drops peers that did not sight. An Ebyte report advances the sorted loop.
     * The packed array stays four doubles per range. An empty pack still replaces the native offer.
     */
    private fun offerAnchorPose(
        wifi: List<BssidObs>?,
        uwb: List<UwbSighting>?,
        module: List<ModuleRange>?,
        nowNs: Long,
    ) {
        val level = levelId
        val venue = if (level != null) venueForLevel(level) else null
        if (wifi != null) {
            anchorWifi.clear()
            if (venue != null) {
                for (obs in wifi) {
                    val key = obs.bssid.lowercase()
                    val radio = rangedRadio(venue, obs.bssid)
                    val rtt = obs.rtt
                    val distance = rtt?.distanceM
                    val range = when {
                        radio == null -> null
                        distance != null && distance > 0.0 -> LiveRange(radio.x, radio.y, distance, rtt.distanceStddevM ?: 1.0, nowNs)
                        else -> null
                    }
                    if (range != null && range.x.isFinite() && range.y.isFinite() && range.range > 0.0) {
                        val err = if (range.sigma.isFinite() && range.sigma > 0.0) range.sigma else range.range
                        anchorWifi[key] = range.copy(sigma = err)
                    }
                }
            }
        }
        if (uwbRoundDrop.isNotEmpty()) {
            for (key in uwbRoundDrop) anchorUwb.remove(key)
            uwbRoundDrop.clear()
        }
        if (uwb != null && venue != null) {
            for (sight in uwb) {
                val key = sight.address
                val distance = sight.distanceM
                val at = if (distance != null) rangedUwb(venue, sight.address) else null
                if (distance != null && distance > 0.0 && at != null && at.first.isFinite() && at.second.isFinite()) {
                    anchorUwb[key] = LiveRange(at.first, at.second, distance, 0.3, nowNs)
                } else if (key.isNotEmpty()) {
                    anchorUwb.remove(key)
                }
            }
        }
        if (module != null && venue != null) {
            for (row in module) {
                val key = row.address.orEmpty()
                if (key.isNotEmpty()) passEbyte(key)
                val distance = row.distanceM
                val at = if (distance != null) rangedUwb(venue, row.address) else null
                if (distance != null && distance > 0.0 && at != null && at.first.isFinite() && at.second.isFinite()) {
                    anchorEbyte[key] = LiveRange(at.first, at.second, distance, 0.3, nowNs)
                } else if (key.isNotEmpty()) {
                    anchorEbyte.remove(key)
                }
            }
        }
        val packed = ArrayList<Double>((anchorWifi.size + anchorUwb.size + anchorEbyte.size) * 4)
        fun push(range: LiveRange) {
            packed.add(range.x)
            packed.add(range.y)
            packed.add(range.range)
            packed.add(range.sigma)
        }
        for (range in anchorWifi.values) push(range)
        for (range in anchorUwb.values) push(range)
        for (range in anchorEbyte.values) push(range)
        val raw = packed.toDoubleArray()
        lastAnchorOffer = raw
        com.davidlang.walkformat.Engine.offerAnchorPose(raw)
    }
}

internal const val SEG_GPS = 0
internal const val SEG_DIRECTION = 1
internal const val SEG_STEPS = 2
internal const val SEG_BRIDGE = 3
internal const val SEG_ANCHOR = 4
internal const val SEG_CALCULATED = 5

/** Sixteen packed numbers. NaN is unknown. A finite value, including 0, is known. */
private fun segSlots(vararg values: Double?): DoubleArray {
    val out = DoubleArray(16) { Double.NaN }
    for (i in values.indices) {
        val v = values[i]
        if (i < 16 && v != null && v.isFinite()) out[i] = v
    }
    return out
}

private fun segGps(
    lat: Double,
    lon: Double,
    alt: Double?,
    errHoriz: Double?,
    errUp: Double?,
    shiftEast: Double?,
    shiftNorth: Double?,
    shiftUp: Double?,
    projection: Double?,
    timeMs: Double,
): DoubleArray = segSlots(
    lat, lon, alt, null, null, errUp, errHoriz, shiftEast, shiftNorth, shiftUp, null, null, null, projection, timeMs,
)

private fun segDirection(headingDeg: Double, errDeg: Double?, fieldUt: Double?, source: Double): DoubleArray =
    segSlots(headingDeg, errDeg, fieldUt, source)

private fun segSteps(x: Double, y: Double, flags: Double, err: Double?, projection: Double?): DoubleArray =
    segSlots(x, y, flags, err, projection)

private fun wrapDeg180(deg: Double): Double {
    var d = deg % 360.0
    if (d > 180.0) d -= 360.0
    if (d < -180.0) d += 360.0
    return d
}

private val SEGMENT_TYPES = setOf(
    "position",
    "breadcrumb",
    "gps",
    "north_align",
    "uwb",
    "uwb_range",
    "heading",
    "scan",
    "mark",
    "association",
)

/** Smallest turn from [from] to [to], in radians. */
private fun headingChangeRad(from: Double, to: Double): Double {
    var delta = to - from
    val turn = Math.PI * 2.0
    delta %= turn
    if (delta > Math.PI) delta -= turn
    if (delta < -Math.PI) delta += turn
    return Math.abs(delta)
}

private fun headingRecordRad(): Double = Math.toRadians(WalkConstants.HEADING_RECORD_DEG)

private fun rttMergeSuccess(fix: RttFix): Boolean {
    val validDist = fix.distanceM != null && fix.distanceM.isFinite() && fix.distanceM >= 0.0
    return (fix.status == "success" || fix.status == "1" || fix.status == "distance") && validDist
}

private fun mergeRtt(prev: RttFix?, next: RttFix): RttFix {
    val attempts = (prev?.attempts ?: 0) + (next.attempts ?: 1)
    val successes = (prev?.successes ?: 0) + if (next.status == "success") next.successes ?: 1 else 0
    val prevOk = prev != null && rttMergeSuccess(prev)
    val nextOk = rttMergeSuccess(next)
    val held = prev
    val body = when {
        nextOk -> next
        prevOk -> prev!!
        next.status == "success" || (next.successes ?: 0) > 0 -> next
        held != null && (held.status == "success" || (held.successes ?: 0) > 0) -> held
        else -> next
    }
    val status = if (nextOk || prevOk) {
        "success"
    } else when {
        next.status != "success" -> next.status
        prev != null && prev.status != "success" -> prev.status
        else -> next.status
    }
    return body.copy(status = status, attempts = attempts, successes = successes)
}

private class StopFold(val n: Int, val nEff: Double, val rho: Double, val source: String, val spanS: Double)

private class HeldDiff(val monoUs: Long, val fix: Fix)

/** mbssid, mld, rnr, and ap_name for one BSSID on a live scan, kept beside the pose row. */
private class FirmLink(
    val mbssid: List<MbssidProfile>?,
    val mld: String?,
    val rnr: List<RnrNeighbor>?,
    val apName: String?,
)

private fun metersToLatLon(east: Double, north: Double, lat0: Double, lon0: Double): Pair<Double, Double> {
    val lat = lat0 + Math.toDegrees(north / 6378137.0)
    val denom = 6378137.0 * kotlin.math.cos(Math.toRadians(lat0))
    val lon = if (kotlin.math.abs(denom) < 1e-6) lon0 else lon0 + Math.toDegrees(east / denom)
    return lat to lon
}

data class MarkNote(val label: String, val bssid: String?, val source: String? = null)

data class HeldScan(val seq: Int, val elapsedMs: Long, val obs: List<BssidObs>)

internal fun walkWindowLog(linesPerSecond: Double, unflushed: Int, dropped: Long): String {
    val rate = String.format(Locale.US, "%.2f", linesPerSecond)
    return "lines/s=$rate unflushed=$unflushed dropped=$dropped"
}

fun isWalkName(name: String): Boolean = name.lowercase().endsWith(".wm")

/** A `.wm` whose header is a walk. A zip is not unpacked. */
fun listWalkNames(fileName: String, bytes: ByteArray): List<String> {
    if (!isWalkName(fileName)) return emptyList()
    return if (com.davidlang.walkformat.WalkFile.isWalk(bytes)) listOf(fileName) else emptyList()
}
