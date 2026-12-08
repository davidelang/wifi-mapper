package com.davidlang.wifimapper

import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.util.ArrayDeque
import java.time.ZoneId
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

class DirectoryRuns(
    initial: File,
    private val attemptsRoot: File = File(initial.parentFile ?: initial, "attempts"),
) {
    var dir: File = initial
        private set
    private var store: FolderIo = FileFolder(initial)
    private var index = RunIndex(store)
    private var held = false
    private val openSessions = HashMap<String, WalkSession>()

    fun live(): Boolean = !held && store.live()

    fun holdUntilBound() {
        held = true
    }

    fun bind(io: FolderIo, display: File) {
        store = io
        dir = display
        index = RunIndex(io)
        held = false
    }

    fun file(runId: String): File {
        val name = index.fileName(runId) ?: "$runId.wm"
        return store.file(name)
    }

    fun trackFile(runId: String): File {
        val name = index.fileName(runId) ?: "$runId.wm"
        return store.file(trackNameOf(name))
    }

    fun attemptsFile(runId: String): File = File(attemptsRoot, "$runId.attempts")

    fun documentExists(runId: String): Boolean {
        if (!live()) return false
        val name = index.fileName(runId) ?: return false
        return store.exists(name)
    }

    fun row(runId: String): RunRow? = if (live()) index.row(runId) else null

    fun venueDir(): NamedDir = if (!live()) EmptyNamedDir else FolderNamedDir(store.subdir("venue"))

    fun open(runId: String): WalkSession {
        val name = index.fileName(runId) ?: "$runId.wm"
        val session = store.openSession(name)
        synchronized(openSessions) { openSessions[runId] = session }
        return session
    }

    fun release(runId: String) {
        synchronized(openSessions) { openSessions.remove(runId) }
    }

    fun allocate(
        runId: String,
        base: String,
        stamp: String,
        venue: String?,
        levels: String,
        levelCount: Int,
        device: String?,
        format: WalkNameFormat,
        startedMs: Long,
        combined: Boolean = false,
        title: String? = null,
        keepName: Boolean = false,
    ): String {
        val name = uniqueWalkName(base, takenNames())
        index.put(
            runId,
            RunRow(
                file = name,
                stamp = stamp,
                venue = venue,
                levels = levels,
                levelCount = levelCount,
                device = device,
                combined = combined,
                title = title,
                format = format.encode(),
                keepName = keepName,
                startedMs = startedMs,
            ),
        )
        index.save()
        return name
    }

    fun renameForLevels(runId: String, levels: List<Pair<String, String?>>, group: String) {
        val row = index.row(runId) ?: return
        if (row.keepName) return
        if (levels.size <= row.levelCount) return
        val base = walkFileBase(
            WalkNameFormat.parse(row.format),
            row.venue,
            levels,
            row.stamp,
            row.device,
            row.combined,
        )
        val name = if (stemMatches(row.file, base)) row.file else uniqueWalkName(base, takenNames(), row.file)
        val kept = row.copy(levels = group, levelCount = levels.size)
        if (name == row.file) {
            index.put(runId, kept)
            index.save()
            return
        }
        // The index names the document before the rename. A failed rename puts it back on the file that is still there.
        index.put(runId, kept.copy(file = name))
        index.save()
        if (!store.rename(row.file, name)) {
            index.put(runId, kept)
            index.save()
            return
        }
        val oldTrack = trackNameOf(row.file)
        if (store.exists(oldTrack) && !store.rename(oldTrack, trackNameOf(name))) {
            index.put(runId, kept)
            index.save()
            if (!store.rename(name, row.file)) {
                index.put(runId, kept.copy(file = name))
                index.save()
            }
        }
    }

    fun setTitle(runId: String, title: String?) {
        val row = index.row(runId) ?: return
        index.put(runId, row.copy(title = title?.takeIf { it.isNotBlank() }))
        index.save()
    }

    fun deleteDocument(runId: String) {
        val name = index.fileName(runId) ?: return
        store.delete(name)
        val track = trackNameOf(name)
        if (store.exists(track)) store.delete(track)
        index.remove(runId)
        index.save()
    }

    fun noteExternal() {
        if (!live()) return
        val known = index.takenNames()
        var changed = false
        for (name in store.list(".wm")) {
            if (name in known || name == WALK_INDEX) continue
            val lines = try {
                readWalkBytes(store.readBytes(name), null)
            } catch (_: Exception) {
                emptyList()
            }
            val facts = factsOf(lines)
            val id = facts?.runId?.takeIf { it.isNotEmpty() && index.row(it) == null } ?: "file:$name"
            if (index.row(id) != null) continue
            index.put(id, rowFor(id, name, facts, keepName = true, title = null))
            changed = true
        }
        if (changed) index.save()
    }

    fun listed(): List<Pair<String, RunRow>> {
        if (!live()) return emptyList()
        noteExternal()
        return index.all().filter { store.exists(it.value.file) }.map { it.key to it.value }
    }

    fun readAttemptLines(runId: String): List<String> {
        val file = attemptsFile(runId)
        if (!file.isFile) return emptyList()
        return readWalk(file, null).map { it.text() }
    }

    fun readRecorded(runId: String): List<RecordedLine> {
        synchronized(openSessions) { openSessions[runId] }?.sync()
        val name = index.fileName(runId) ?: return emptyList()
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
        val name = index.fileName(runId) ?: return 0L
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
        val name = index.fileName(runId) ?: return ByteArray(0)
        return if (store.exists(name)) store.readBytes(name) else ByteArray(0)
    }

    fun readTrackBytes(runId: String): ByteArray? {
        val name = index.fileName(runId) ?: return null
        val track = trackNameOf(name)
        return if (store.exists(track)) store.readBytes(track) else null
    }

    fun files(): List<File> {
        if (!live()) return emptyList()
        return store.list(".wm").map { store.file(it) }.sortedBy { it.name }
    }

    /** False when a private file is still unread. The caller retries and does not mark the move done. */
    fun importPrivate(
        runsDir: File,
        importsDir: File,
        venueDir: File,
        namesFile: File,
        format: WalkNameFormat,
        zone: ZoneId,
    ): Boolean {
        if (!live()) return false
        val names = readNameMap(namesFile)
        val rows = index.all().toMutableMap()
        val moves = ArrayList<PrivateMove>()
        val taken = HashSet<String>()
        taken.addAll(rows.values.map { it.file })
        taken.addAll(store.list(".wm"))
        var changed = false
        var blocked = false
        for (file in wmFiles(runsDir)) {
            val bytes = try {
                file.readBytes()
            } catch (_: Exception) {
                blocked = true
                continue
            }
            val facts = try {
                factsOf(readWalkBytes(bytes, null))
            } catch (_: Exception) {
                blocked = true
                continue
            }
            if (facts == null) {
                val id = "file:${file.name}"
                val named = rows[id]
                if (named != null) {
                    if (!queueLanded(file, named.file, bytes, moves)) blocked = true
                } else {
                    val name = uniqueWalkName(file.name.removeSuffix(".wm"), taken)
                    taken.add(name)
                    rows[id] = rowFor(id, name, null, keepName = true, title = null, format = format)
                    changed = true
                    moves.add(moveFor(file, name))
                }
                continue
            }
            val existing = rows[facts.runId]
            if (existing != null) {
                if (!queueLanded(file, existing.file, bytes, moves)) blocked = true
                continue
            }
            val base = if (isUuidFileName(file.name)) {
                walkFileBase(format, facts.venue, facts.levels, localWalkStamp(facts.startedMs, zone), facts.device, combined = false)
            } else {
                file.name.removeSuffix(".wm")
            }
            val name = uniqueWalkName(base, taken)
            taken.add(name)
            rows[facts.runId] = rowFor(facts.runId, name, facts, keepName = false, title = null, format = format)
            changed = true
            moves.add(moveFor(file, name))
        }
        for (file in wmFiles(importsDir)) {
            val bytes = try {
                file.readBytes()
            } catch (_: Exception) {
                blocked = true
                continue
            }
            val facts = try {
                factsOf(readWalkBytes(bytes, null))
            } catch (_: Exception) {
                blocked = true
                continue
            }
            val fileId = "file:${file.name}"
            val runId = facts?.runId?.takeIf { it.isNotEmpty() }
            val existingId = when {
                rows.containsKey(fileId) -> fileId
                runId != null && rows[runId]?.keepName == true -> runId
                else -> null
            }
            if (existingId != null) {
                if (!queueLanded(file, rows.getValue(existingId).file, bytes, moves)) blocked = true
                continue
            }
            val id = runId?.takeIf { !rows.containsKey(it) } ?: fileId
            if (rows.containsKey(id)) {
                if (!queueLanded(file, rows.getValue(id).file, bytes, moves)) blocked = true
                continue
            }
            val name = uniqueWalkName(file.name.removeSuffix(".wm"), taken)
            taken.add(name)
            val title = names[file.name]
            rows[id] = rowFor(id, name, facts, keepName = true, title = title, format = format)
            changed = true
            moves.add(moveFor(file, name))
        }
        if (changed) index.replace(rows)
        // The index names each document before it is copied. A miss stays private and is tried again.
        if (changed || moves.isNotEmpty()) index.save()
        var landed = !blocked
        for (move in moves) {
            if (!landMove(move)) landed = false
        }
        val venue = store.subdir("venue")
        val jsons = venueDir.listFiles() ?: emptyArray()
        for (json in jsons) {
            if (!json.isFile || !json.name.endsWith(".json")) continue
            if (!landFile(venue, json, json.name) || !removePrivate(json)) landed = false
        }
        if (!landed) return false
        if (wmFiles(runsDir).isNotEmpty() || wmFiles(importsDir).isNotEmpty()) return false
        val venueLeft = venueDir.listFiles()?.any { it.isFile && it.name.endsWith(".json") } == true
        if (venueLeft) return false
        namesFile.delete()
        return true
    }

    fun storeCombined(lines: List<RecordedLine>, format: WalkNameFormat, zone: ZoneId, title: String?): File {
        val facts = factsOf(lines) ?: return store.file("combined.wm")
        val started = facts.startedMs.takeIf { it != 0L } ?: System.currentTimeMillis()
        val stamp = localWalkStamp(started, zone)
        allocate(
            facts.runId,
            walkFileBase(format, facts.venue, facts.levels, stamp, facts.device, combined = true),
            stamp,
            facts.venue,
            locationGroup(null, facts.levels),
            facts.levels.size.coerceAtLeast(1),
            facts.device,
            format,
            started,
            combined = true,
            title = title,
        )
        val session = open(facts.runId)
        try {
            for (line in lines) session.append(line)
            session.sync()
        } finally {
            session.close()
            release(facts.runId)
        }
        return file(facts.runId)
    }

    fun importKept(bytes: ByteArray, displayName: String, track: ByteArray?, title: String?): String {
        val lines = try {
            readWalkBytes(bytes, track)
        } catch (_: Exception) {
            emptyList()
        }
        val facts = factsOf(lines)
        val id = facts?.runId?.takeIf { it.isNotEmpty() && index.row(it) == null }
            ?: "file:$displayName:${System.nanoTime()}"
        val started = facts?.startedMs ?: 0L
        val stamp = if (started == 0L) "" else localWalkStamp(started, ZoneId.systemDefault())
        val name = uniqueWalkName(keptBase(displayName), takenNames())
        index.put(
            id,
            RunRow(
                file = name,
                stamp = stamp,
                venue = facts?.venue,
                levels = locationGroup(null, facts?.levels ?: emptyList()),
                levelCount = facts?.levels?.size ?: 0,
                device = facts?.device,
                combined = false,
                title = title?.takeIf { it.isNotBlank() && it != name && it != displayName },
                format = WalkNameFormat.DEFAULT.encode(),
                keepName = true,
                startedMs = started,
            ),
        )
        index.save()
        store.writeBytes(name, bytes)
        if (track != null) store.writeBytes(trackNameOf(name), track)
        return id
    }

    private fun takenNames(): Set<String> {
        val names = HashSet<String>()
        names.addAll(index.takenNames())
        names.addAll(store.list(".wm"))
        return names
    }

    private fun rowFor(
        id: String,
        name: String,
        facts: WalkFacts?,
        keepName: Boolean,
        title: String?,
        format: WalkNameFormat = WalkNameFormat.DEFAULT,
    ): RunRow {
        val levels = facts?.levels ?: emptyList()
        return RunRow(
            file = name,
            stamp = if (facts == null || facts.startedMs == 0L) "" else localWalkStamp(facts.startedMs, ZoneId.systemDefault()),
            venue = facts?.venue,
            levels = locationGroup(null, levels),
            levelCount = levels.size.coerceAtLeast(if (keepName) 0 else 1),
            device = facts?.device,
            combined = false,
            title = title?.takeIf { it.isNotBlank() },
            format = format.encode(),
            keepName = keepName,
            startedMs = facts?.startedMs ?: 0L,
        )
    }

    private fun moveFor(file: File, dest: String): PrivateMove {
        val track = trackSibling(file)
        return PrivateMove(file, dest, if (track.isFile) track else null, trackNameOf(dest))
    }

    /** Copy when the indexed document is not this file. A matching document drops the private copy. */
    private fun queueLanded(file: File, dest: String, bytes: ByteArray, moves: MutableList<PrivateMove>): Boolean {
        val track = trackSibling(file)
        val trackBytes = if (!track.isFile) {
            null
        } else {
            try {
                track.readBytes()
            } catch (_: Exception) {
                return false
            }
        }
        val wmSame = sameBytes(store, dest, bytes)
        val trackSame = trackBytes == null || sameBytes(store, trackNameOf(dest), trackBytes)
        if (wmSame && trackSame) {
            if (!removePrivate(file)) return false
            if (track.isFile && !removePrivate(track)) return false
            return true
        }
        moves.add(PrivateMove(file, dest, if (trackBytes != null) track else null, trackNameOf(dest)))
        return true
    }

    private fun landMove(move: PrivateMove): Boolean {
        if (!landFile(store, move.src, move.dest)) return false
        val track = move.track
        if (track != null && !landFile(store, track, move.trackDest)) return false
        if (!removePrivate(move.src)) return false
        if (track != null && !removePrivate(track)) return false
        return true
    }

    private fun landFile(io: FolderIo, src: File, destName: String): Boolean {
        val bytes = try {
            src.readBytes()
        } catch (_: Exception) {
            return false
        }
        if (sameBytes(io, destName, bytes)) return true
        return try {
            io.writeBytes(destName, bytes)
            sameBytes(io, destName, bytes)
        } catch (_: Exception) {
            false
        }
    }

    private fun sameBytes(io: FolderIo, name: String, bytes: ByteArray): Boolean {
        if (!io.exists(name)) return false
        return try {
            io.readBytes(name).contentEquals(bytes)
        } catch (_: Exception) {
            false
        }
    }

    private fun removePrivate(file: File): Boolean {
        if (!file.exists()) return true
        file.delete()
        return !file.exists()
    }
}

private data class PrivateMove(val src: File, val dest: String, val track: File?, val trackDest: String)

private fun wmFiles(dir: File): List<File> {
    val found = dir.listFiles() ?: return emptyList()
    return found.filter { it.isFile && isWalkName(it.name) }
}

private fun trackSibling(file: File): File = trackFileFor(file)

private fun readNameMap(file: File): Map<String, String> {
    if (!file.isFile) return emptyMap()
    return try {
        val o = org.json.JSONObject(file.readText(Charsets.UTF_8))
        val map = LinkedHashMap<String, String>()
        val keys = o.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            map[key] = o.getString(key)
        }
        map
    } catch (_: Exception) {
        emptyMap()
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

    /** Stores the file bytes as they are. Does not open a run or change the device id. */
    @Synchronized
    fun importFile(bytes: ByteArray, dest: File) {
        importRecording(bytes, catalog, dest)
    }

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
        if (session != null && id !in levelOrder) levelOrder.add(id)
        if (levelId != id) {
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
        if (session != null) writeLevel(checkNotNull(clocks))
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
        segmentRunId = null
        steps.reset()
        drift.clear()
        gpsOrigins.clear()
        originNoted.clear()
        originToWrite = null
        northAlignmentGeneration = null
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
        )
        runInfo = stamped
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
        runs.allocate(
            run,
            walkFileBase(namedFormat, namedVenue, tokens, namedStamp, namedDevice, combined = false),
            namedStamp,
            namedVenue,
            locationGroup(null, tokens),
            tokens.size,
            namedDevice,
            namedFormat,
            clocks.utcMs,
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
        return guardWrite {
            append("run", clocks, runInfo = stamped, association = association)
            writeLevel(clocks)
        }
    }

    /**
     * Reopens [run] and appends. Starts a new segment ID, reloads existing records into
     * PlaceBook, and resets per-segment motion and drift state.
     */
    @Synchronized
    fun resume(run: String): Boolean {
        check(session == null) { "a run is already open" }
        fileMissing = false
        if (run.isBlank()) return false
        if (!runs.live() || !runs.documentExists(run)) {
            fileMissing = true
            return false
        }
        val opened = runs.open(run)
        val recorded = runs.readRecorded(run)
        val existing = if (recorded.isNotEmpty()) recorded else readWalk(opened.file, opened.trackFile)
        if (levelId == null) {
            levelId = existing.lastOrNull { it.type == "level" }?.level
        }
        levelOrder.clear()
        for (line in existing) {
            if (line.type == "level" && line.level.isNotEmpty() && line.level !in levelOrder) levelOrder.add(line.level)
        }
        runs.row(run)?.let { row ->
            namedStamp = row.stamp
            namedVenue = row.venue
            namedDevice = row.device
            namedFormat = WalkNameFormat.parse(row.format)
        }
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
        existing.firstOrNull { it.type == "run" }?.runInfo?.let { runInfo = it }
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
        val opened = prompt.sample(tSeconds, hpa)
        if (opened) promptOpen = true
        return opened
    }

    @Synchronized
    fun noteSteps(raw: Long, headingRad: Double?): StepSample? {
        val level = levelId ?: return null
        if (session == null) return null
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
        return scanLines
    }

    /** One scan row. Probe results already on the staged BSSIDs do not move the pose. */
    @Synchronized
    fun commitStaged(): Int {
        val held = staged ?: return 0
        staged = null
        uwbAccept = false
        check(session != null) { "no open run" }
        val pose = held.location?.copy(uwb = null)
        val written = append(
            "scan",
            held.clocks,
            bssids = held.bssids,
            location = stopMean(pose),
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
            moduleReports = held.reports,
        )
        val window = ScanWindow(
            held.seq,
            written,
            held.clocks,
            held.bssids,
            pose,
            held.compassHeading,
            held.compassUncertainty,
            held.reports,
            0,
            held.association,
            held.cached,
            held.resultsUpdated,
            held.requestedUs,
            held.how,
            held.durationUs,
            held.dropped,
        )
        scanWindow = window
        session?.reserveSlot(WalkSlots.SCAN, written, WalkSlots.scanCap(held.bssids.size))
        val elapsed = try {
            SystemClock.elapsedRealtime()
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
        if (!recordAttempts) return 0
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
        return append(
            "position",
            clocks,
            location = location,
            uncertaintyM = uncertaintyM,
            adoptSegment = adoptSegment,
        )
    }

    /** Net change since the previous record. Not an absolute pose. */
    @Synchronized
    fun addBreadcrumb(clocks: Clocks, breadcrumb: Breadcrumb): Int {
        check(session != null) { "no open run" }
        return append("breadcrumb", clocks, breadcrumb = breadcrumb)
    }

    /** One GPS provider fix. The record holds that fix and not an ARCore pose. */
    @Synchronized
    fun addGpsFix(clocks: Clocks, location: LocationSnapshot): Int {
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
        return append("gps", clocks, location = only)
    }

    /** One GNSS epoch. Azimuth and elevation stay off the line. */
    @Synchronized
    fun addGnss(clocks: Clocks, fix: GnssFix): Int {
        check(session != null) { "no open run" }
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
        check(session != null) { "no open run" }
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
        check(session != null) { "no open run" }
        return append("gps", clocks, location = pose.copy(gps = fix, gnss = null))
    }

    /** One magnetic north alignment for this ARCore generation. A repeat generation writes nothing. */
    @Synchronized
    fun addNorthAlignment(clocks: Clocks, generation: Int, heading: Double?, headingAccuracyRad: Double?): Int? {
        check(session != null) { "no open run" }
        if (northAlignmentGeneration == generation) return null
        val source = if (northAlignmentGeneration == null) "start" else "magnetic"
        northAlignmentGeneration = generation
        val field = fieldUt?.takeIf { it.isFinite() }
        val spread = fieldSpreadNow(heading)
        return append(
            "north_align",
            clocks,
            northAlignment = NorthAlignment(generation, heading, "magnetic", source, headingAccuracyRad, field, spread),
        )
    }

    /** One compass sample. The ARCore generation current at this write is copied on, and not filled in later. */
    @Synchronized
    fun addHeading(clocks: Clocks, heading: Double, headingAccuracyRad: Double?): Int {
        check(session != null) { "no open run" }
        if (!heading.isFinite()) return 0
        headingRing.addLast(clocks.monoUs to heading)
        while (headingRing.size > 4000) headingRing.removeFirst()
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
                headingFrame = "magnetic",
                headingAccuracyRad = headingAccuracyRad,
            ),
        )
    }

    /** The ARCore generation that is tracking now. Null when tracking is lost. */
    @Synchronized
    fun noteLiveSegment(generation: Int?) {
        currentSegmentId = generation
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
     * Compass heading and its spread for samples inside the scan window.
     * No sample omits both. One sample, and a steady window, store a spread of 0.
     */
    @Synchronized
    fun compassInWindow(startUs: Long, endUs: Long): Pair<Double?, Double?> {
        val samples = ArrayList<Double>()
        for ((us, value) in headingRing) {
            if (us in startUs..endUs) samples += value
        }
        if (samples.isEmpty()) return null to null
        return circularMeanRadians(samples) to (headingSpread(samples) ?: 0.0)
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
        held.location = location
        held.compassHeading = heading
        held.compassUncertainty = uncertainty
        held.reports = reports
    }

    /** Location, compass, and module report after RTT. A step during the pause is not in this window. */
    @Synchronized
    fun finishScanWindow(location: LocationSnapshot?, heading: Double?, uncertainty: Double?, reports: List<ModuleReport>): Int {
        val window = scanWindow ?: return 0
        window.location = stopMean(stamp("scan", location))
        window.compassHeading = heading
        window.compassUncertainty = uncertainty
        window.reports = reports
        fillScan(window)
        val placed = window.location?.goodSource != null
        val haveHeading = heading != null && heading.isFinite()
        val run = openRunId
        val level = levelId
        if ((placed || haveHeading) && run != null && level != null) {
            schedulePlacement(
                RecordedLine(
                    seq = window.fileSeq,
                    type = "scan",
                    device = deviceId,
                    run = run,
                    level = level,
                    clocks = window.clocks,
                    bssids = window.bssids.toList(),
                    location = window.location,
                    compassHeadingRad = window.compassHeading,
                    compassUncertaintyRad = window.compassUncertainty,
                    unplaced = if (placed) null else true,
                ),
            )
        }
        return window.fileSeq
    }

    @Synchronized
    fun noteRtt(clocks: Clocks, bssid: String, fix: RttFix, location: LocationSnapshot?, scanSeq: Int? = null) {
        check(session != null) { "no open run" }
        val held = staged
        if (held != null && (scanSeq == null || scanSeq == held.seq)) {
            mergeRttOnto(held.bssids, bssid, fix)
            rttNotes += RttNote(clocks, bssid, fix, location)
            return
        }
        val window = scanWindow
        if (window == null || (scanSeq != null && scanSeq != window.cycle)) {
            lateRtt += 1
            return
        }
        if (!mergeRttOnto(window.bssids, bssid, fix)) return
        rttNotes += RttNote(clocks, bssid, fix, location)
        if (rttFillsSlot(fix)) fillScan(window)
    }

    private fun mergeRttOnto(bssids: MutableList<BssidObs>, bssid: String, fix: RttFix): Boolean {
        val index = bssids.indexOfFirst { it.bssid.equals(bssid, ignoreCase = true) }
        if (index < 0) return false
        bssids[index] = bssids[index].copy(rtt = mergeRtt(bssids[index].rtt, fix))
        return true
    }

    private fun rttFillsSlot(fix: RttFix): Boolean {
        return fix.status != "via_group" && fix.status != "not_available" && fix.status != "no_11mc"
    }

    private fun fillScan(window: ScanWindow) {
        val session = session ?: return
        window.score += 1
        val line = RecordedLine(
            seq = window.fileSeq,
            type = "scan_fill",
            device = deviceId,
            run = openRunId ?: return,
            level = levelId ?: return,
            clocks = window.clocks,
            bssids = window.bssids.map { it.forScanFill() },
            location = window.location,
            association = window.association,
            cached = window.cached,
            resultsUpdated = window.resultsUpdated,
            requestedUs = window.requestedUs,
            how = window.how,
            durationUs = window.durationUs,
            dropped = window.dropped,
            compassHeadingRad = window.compassHeading,
            compassUncertaintyRad = window.compassUncertainty,
            moduleReports = window.reports,
        )
        session.fillSlot(WalkSlots.SCAN, window.fileSeq, window.score, line.toWalkMap())
    }

    /** One real ranging try. via_group and a not-available that never requested are not attempts. */
    @Synchronized
    fun addRttAttempt(clocks: Clocks, bssid: String, fix: RttFix): Int {
        check(session != null) { "no open run" }
        if (!recordAttempts) return 0
        return append("rtt_attempt", clocks, rttBssid = bssid, rtt = fix)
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

    /** One batch line. No location snapshot. An empty window writes nothing. */
    @Synchronized
    fun addBleBatch(clocks: Clocks, ads: List<BleSighting>, location: LocationSnapshot? = null): Int? {
        check(session != null) { "no open run" }
        if (ads.isEmpty()) return null
        return append("ble", clocks, location = location, bleAds = ads)
    }

    /** A scan failure or a screen change. Not an advertisement. */
    @Synchronized
    fun addBleState(clocks: Clocks, reason: String? = null, error: Int? = null): Int {
        check(session != null) { "no open run" }
        return append("ble_state", clocks, bleReason = reason, bleError = error)
    }

    @Synchronized
    fun addUwb(clocks: Clocks, sighting: UwbSighting): Int {
        check(session != null) { "no open run" }
        if (staged != null && uwbAccept) uwbSeen += sighting.address
        if (sighting.address.isNotEmpty()) uwbSighted += sighting.address
        val written = append("uwb", clocks, uwbResult = sighting)
        offerAnchorPose(null, listOf(sighting), null, clocks.monoUs * 1_000L)
        return written
    }

    /**
     * Peers ranging in this round. Closing the previous round drops each peer that had no sighting.
     * A peer that sighted stays. The offer itself is written by [offerAnchorPose].
     */
    @Synchronized
    fun armUwbProbes(addresses: Set<String>, nowNs: Long) {
        check(session != null) { "no open run" }
        if (addresses.isNotEmpty()) {
            val hadRound = uwbRoundPeers.isNotEmpty()
            if (hadRound) {
                for (peer in uwbRoundPeers) {
                    if (peer !in uwbSighted) uwbRoundDrop += peer
                }
            }
            uwbRoundPeers = addresses.toSet()
            uwbSighted.clear()
            if (hadRound) offerAnchorPose(null, emptyList(), null, nowNs)
        }
        uwbExpected.clear()
        uwbExpected.addAll(addresses)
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

    /** The staged scan, if one is still open. Phone-UWB ranges are already their own records. */
    @Synchronized
    fun flushUwb(): Int = if (staged == null) 0 else commitStaged()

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
        offerAnchorPose(null, null, listOf(range), clocks.monoUs * 1_000L)
        val address = range.address
        val distance = range.distanceM
        if (address != null && distance != null) {
            val venue = levelId?.let { venueForLevel(it) } ?: VenueMap.empty()
            if (rangedUwb(venue, address) == null) {
                moduleHits.addLast(ModuleHit(clocks.monoUs, address, distance))
                while (moduleHits.size > 4000) moduleHits.removeFirst()
            }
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
        check(session != null) { "no open run" }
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

    /** Lines already appended for the open run. A new list each call. Does not sync. */
    fun recordedLines(): List<RecordedLine> {
        val open = synchronized(this) { session } ?: return emptyList()
        return open.readRecords()
    }

    /** Published draw state plus a fresh snapshot of the official file and the track. */
    fun liveWalk(): LiveWalk {
        val open = synchronized(this) { session }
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
        try {
            append("placement_error", Clocks(0L, 0L), errorClass = "draw", errorText = error.javaClass.name)
        } catch (_: com.davidlang.walkformat.WalkFullException) {
            noteWalkFull()
            onFileFull?.invoke()
        } catch (encode: com.davidlang.walkformat.WalkEncodeException) {
            noteEncodeFailure(encode.message)
        } catch (_: Throwable) {
        }
    }

    fun noteWalkFull() {
        walkFull = true
    }

    /** One guard for sensor writes, marks, association, and placement errors. */
    fun guardWrite(block: () -> Unit): Boolean {
        return try {
            block()
            true
        } catch (_: com.davidlang.walkformat.WalkFullException) {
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
        try {
            append("placement_error", Clocks(0L, 0L), errorClass = "encode", errorText = encodeFailure)
        } catch (_: com.davidlang.walkformat.WalkFullException) {
            noteWalkFull()
            onFileFull?.invoke()
        } catch (_: Throwable) {
        }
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
        val closing = synchronized(this) {
            if (session != null) {
                guardWrite { finishRtt() }
                guardWrite { flushUwb() }
            }
            val open = session ?: return@synchronized null
            val run = openRunId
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
                runs.renameForLevels(run, tokens, locationGroup(null, tokens))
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
        breadcrumb: Breadcrumb? = null,
        uncertaintyM: Double? = null,
        compassHeadingRad: Double? = null,
        compassUncertaintyRad: Double? = null,
        moduleReports: List<ModuleReport>? = null,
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
        val unplaced = if (type == "scan" || type == "mark" || type == "rtt") {
            if (stamped?.goodSource == null) true else null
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
        val segmentStamp = liveSegment(type, stamped, adoptSegment)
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
            errorText = if (type == "placement_error") errorText else null,
            how = if (type == "scan") how else null,
            durationUs = if (type == "scan") durationUs else null,
            dropped = if (type == "scan") dropped else null,
            stopN = if (type == "scan") pendingStop?.n else null,
            stopNEff = if (type == "scan") pendingStop?.nEff else null,
            stopRho = if (type == "scan") pendingStop?.rho else null,
            stopSource = if (type == "scan") pendingStop?.source else null,
            stopSpanS = if (type == "scan") pendingStop?.spanS else null,
            breadcrumb = if (type == "breadcrumb") breadcrumb else null,
            segmentId = segmentStamp,
            uncertaintyM = if (type == "position") uncertaintyM else null,
            compassHeadingRad = if (type == "scan") compassHeadingRad else null,
            compassUncertaintyRad = if (type == "scan") compassUncertaintyRad else null,
            moduleReports = if (type == "scan") moduleReports else null,
        )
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
            marksBySeq[seq] = OpenMark(level, stamped, markBssid)
            markLines += graded
        }
        if (type == "north_align" && northAlignment != null) northAlignmentByGeneration[northAlignment.generation] = northAlignment
        if (type == "ble" && graded.bleAds.orEmpty().any { it.duringPause == true }) pauseBle += graded
        appendedSinceLog += 1
        if (type == "scan") rememberFirmLinks(graded.seq, graded.bssids)
        val extras = LinkedHashMap<String, Any>()
        if ((type == "scan_attempt" || type == "rtt_attempt") && attemptsWriter != null) {
            attemptsWriter!!.append(type, graded.toWalkMap())
        } else {
            session.append(graded, extras)
        }
        if (type == "lldp") noteLldp(graded)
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
        val gps = location?.gps ?: return location
        val east = out[0]
        val north = out[1]
        val differential = out[10] != 0.0
        val source = when {
            differential -> "differential"
            (info?.stopCorrSource ?: "estimated") == "time" -> "time"
            else -> "estimated"
        }
        pendingStop = StopFold(out[5].toInt(), out[6], out[7], source, out[8])
        val latLon = if (origin != null) metersToLatLon(east, north, origin.lat, origin.lon) else null
        val mean = if (latLon != null) {
            gps.copy(
                lat = latLon.first,
                lon = latLon.second,
                accuracyM = out[3],
                altitudeM = if (out[9] != 0.0) out[2] else gps.altitudeM,
                verticalAccuracyM = if (out[9] != 0.0) out[4] else gps.verticalAccuracyM,
                source = if (differential) "differential" else gps.source,
            )
        } else {
            gps
        }
        return location.copy(gps = mean, gpsEastM = east, gpsNorthM = north)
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
        val rawFixes: List<RecordedLine>?,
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
                val started = System.nanoTime()
                val touched = if (job.fast) {
                    book.fast(job.batch, job.settings)
                } else {
                    book.full(job.snapshot ?: emptyList(), job.batch, job.venues, job.settings, job.rawFixes)
                }
                lastPassNanos = System.nanoTime() - started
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
                        val clocks = job.batch.lastOrNull()?.clocks ?: Clocks(0L, 0L)
                        guardWrite {
                            append(
                                "placement_error",
                                clocks,
                                errorClass = name,
                                errorText = t.message,
                            )
                        }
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
            append("placement", clocks, levelOverride = key.level, placement = next, sourceRun = key.run.takeIf { it != openRunId })
            rememberPlacement(key, clocks, next)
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

    private fun rememberPlacement(key: StretchRef, clocks: Clocks, placement: StretchPlacement) {
        val session = session ?: return
        val link = stretchLink(key.run, key.level, key.frame)
        if (reservedPlace.add(link)) session.reserveSlot(WalkSlots.PLACE, link, WalkSlots.PLACE_CAP)
        val rank = gradeRank(placement.grade)
        if (rank <= 0) return
        val residual = placement.residualM
        val residualScore = if (residual == null || !residual.isFinite()) {
            0
        } else {
            (10000 - (residual * 100.0).toInt()).coerceAtLeast(0)
        }
        val score = rank * 1_000_000 + residualScore
        if (score <= (placeSlotScore[link] ?: 0)) return
        placeSlotScore[link] = score
        val line = RecordedLine(
            seq = placement.version,
            type = "placement",
            device = deviceId,
            run = key.run,
            level = key.level,
            clocks = clocks,
            placement = placement,
            sourceRun = key.run,
        )
        session.fillSlot(WalkSlots.PLACE, link, score, line.toWalkMap())
    }

    private fun compassOf(key: StretchRef): Double {
        if (key.frame == "steps" || key.frame == "gps") return 0.0
        val magnetic = book.compass[key] ?: return 0.0
        return magneticYawPlusDeclination(magnetic, finiteDeclinationDeg(book.lines, key.run, key.level))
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

    private class RttNote(val clocks: Clocks, val bssid: String, val fix: RttFix, val location: LocationSnapshot?)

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
    )

    private class ScanWindow(
        val cycle: Int,
        val fileSeq: Int,
        val clocks: Clocks,
        val bssids: MutableList<BssidObs>,
        var location: LocationSnapshot?,
        var compassHeading: Double?,
        var compassUncertainty: Double?,
        var reports: List<ModuleReport>?,
        var score: Int,
        val association: Association?,
        val cached: Boolean?,
        val resultsUpdated: Boolean?,
        val requestedUs: Long?,
        val how: String?,
        val durationUs: Long?,
        val dropped: Int?,
    )

    private class ModuleHit(val us: Long, val address: String, val distanceM: Double)

    private data class LiveRange(val x: Double, val y: Double, val range: Double, val sigma: Double, val atNs: Long)

    /** One live range per Wi-Fi BSSID. Written only by [offerAnchorPose]. */
    private val anchorWifi = LinkedHashMap<String, LiveRange>()

    /** One live range per phone-UWB address. Written only by [offerAnchorPose]. */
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
    private val moduleHits = ArrayDeque<ModuleHit>()
    private var scanWindow: ScanWindow? = null
    private val reservedPlace = HashSet<Int>()
    private val placeSlotScore = HashMap<Int, Int>()

    /** ARCore generation that is tracking. Copied onto records at append. Not rewritten later. */
    private var currentSegmentId: Int? = null

    private fun resetSegment() {
        currentSegmentId = null
        uwbRoundPeers = emptySet()
        uwbSighted.clear()
        uwbRoundDrop.clear()
        ebyteCursor = null
        storedHeading = null
        storedHeadingUs = -1L
        headingRing.clear()
        moduleHits.clear()
        scanWindow = null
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
            if (ar != null) currentSegmentId = if (ar.tracking == "TRACKING") ar.generation else null
        }
        return if (type in SEGMENT_TYPES) currentSegmentId else null
    }

    private fun clearAnchorSources() {
        anchorWifi.clear()
        anchorUwb.clear()
        anchorEbyte.clear()
        lastAnchorOffer = DoubleArray(0)
        com.davidlang.walkformat.Engine.offerAnchorPose(lastAnchorOffer)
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
                        obs.rssi < 0 -> {
                            val d = Math.pow(10.0, (-40.0 - obs.rssi) / 20.0)
                            LiveRange(radio.x, radio.y, d, maxOf(d, 5.0), nowNs)
                        }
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

private val SEGMENT_TYPES = setOf(
    "position",
    "breadcrumb",
    "gps",
    "north_align",
    "uwb",
    "uwb_range",
    "heading",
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

private fun mergeRtt(prev: RttFix?, next: RttFix): RttFix {
    val attempts = (prev?.attempts ?: 0) + (next.attempts ?: 1)
    val successes = (prev?.successes ?: 0) + if (next.status == "success") next.successes ?: 1 else 0
    val held = prev
    val body = when {
        next.status == "success" || (next.successes ?: 0) > 0 -> next
        held != null && (held.status == "success" || (held.successes ?: 0) > 0) -> held
        else -> next
    }
    val status = when {
        next.status != "success" -> next.status
        prev != null && prev.status != "success" -> prev.status
        else -> "success"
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

fun importRecording(bytes: ByteArray, catalog: LevelCatalog, dest: File) {
    dest.parentFile?.mkdirs()
    dest.writeBytes(bytes)
    val lines = try {
        readWalkBytes(bytes, null)
    } catch (_: Exception) {
        emptyList()
    }
    for (line in lines) {
        val label = if (line.type == "level") line.levelLabel else null
        catalog.add(line.level, label)
    }
}



data class MarkNote(val label: String, val bssid: String?, val source: String? = null)

data class HeldScan(val seq: Int, val elapsedMs: Long, val obs: List<BssidObs>)

internal fun walkWindowLog(linesPerSecond: Double, unflushed: Int, dropped: Long): String {
    val rate = String.format(Locale.US, "%.2f", linesPerSecond)
    return "lines/s=$rate unflushed=$unflushed dropped=$dropped"
}

fun isWalkName(name: String): Boolean = name.lowercase().endsWith(".wm")

/** Names of `.wm` files, or `.wm` entries inside a zip. A valid header is enough. */
fun listWalkNames(fileName: String, bytes: ByteArray): List<String> {
    val lower = fileName.lowercase()
    if (isWalkName(lower)) {
        return if (com.davidlang.walkformat.WalkFile.isWalk(bytes)) listOf(fileName) else emptyList()
    }
    if (!lower.endsWith(".zip")) return emptyList()
    val names = ArrayList<String>()
    ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
        var entry = zip.nextEntry
        while (entry != null) {
            val name = entry.name
            if (!entry.isDirectory && isWalkName(name) && !name.startsWith("__MACOSX")) {
                val body = zip.readBytes()
                if (com.davidlang.walkformat.WalkFile.isWalk(body)) names.add(name)
            }
            zip.closeEntry()
            entry = zip.nextEntry
        }
    }
    return names
}
