package com.davidlang.wifimapper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.ZoneId

class WalkFolderTest {
    private val zone = ZoneId.of("UTC")
    private val clocks = Clocks(utcMs = 1_700_000_000_000L, monoUs = 5_000_000L)

    @Test
    fun nameUsesVenueLevelsAndStartTime() {
        val base = walkFileBase(
            WalkNameFormat.DEFAULT,
            "Lobby",
            listOf("abc-def1-2345" to "Atrium", "other" to null),
            "2023-11-14_2213",
            "Pixel",
            combined = false,
        )
        assertEquals("Lobby_Atrium+other_2023-11-14_2213", base)
        val combined = walkFileBase(
            WalkNameFormat.DEFAULT,
            "Lobby",
            listOf("abc-def1-2345" to "Atrium"),
            "2023-11-14_2213",
            null,
            combined = true,
        )
        assertEquals("Lobby_Atrium_combined_2023-11-14_2213", combined)
        assertEquals("Atrium_2023-11-14_2213", walkFileBase(
            WalkNameFormat.parse("levels,time"),
            "Lobby",
            listOf("id" to "Atrium"),
            "2023-11-14_2213",
            "Pixel",
            combined = false,
        ))
        assertEquals("walk_2.wm", uniqueWalkName("walk", setOf("walk.wm")))
    }

    @Test
    fun combinedFollowsLevelsAndPrecedesTheDate() {
        val levels = listOf("id" to "Atrium")
        val stamp = "2023-11-14_2213"
        val dateFirst = WalkNameFormat.parse("time,venue,levels")
        assertEquals(
            "2023-11-14_2213_Lobby_Atrium",
            walkFileBase(dateFirst, "Lobby", levels, stamp, null, combined = false),
        )
        assertEquals(
            "Lobby_Atrium_combined_2023-11-14_2213",
            walkFileBase(dateFirst, "Lobby", levels, stamp, null, combined = true),
        )
        assertEquals(
            "Pixel_Lobby_Atrium_combined_2023-11-14_2213",
            walkFileBase(
                WalkNameFormat.parse("device,time,venue,levels"),
                "Lobby",
                levels,
                stamp,
                "Pixel",
                combined = true,
            ),
        )
        assertEquals(
            "Lobby_Atrium_Pixel_combined_2023-11-14_2213",
            walkFileBase(
                WalkNameFormat.parse("venue,levels,device,time"),
                "Lobby",
                levels,
                stamp,
                "Pixel",
                combined = true,
            ),
        )
    }

    @Test
    fun recordedWalkKeepsRunIdBehindTheIndex() {
        val root = TestTemp.create("wifi-folder")
        lateinit var recorder: WalkRecorder
        try {
            val runs = DirectoryRuns(File(root, "runs"))
            val catalog = LevelCatalog(File(root, "levels.json"))
            recorder = WalkRecorder(runs, catalog, "device-1")
            recorder.nameZone = zone
            recorder.nameFormat = WalkNameFormat.DEFAULT
            val level = recorder.createLevel("Atrium")
            assertTrue(recorder.start(level, RunInfo(model = "Pixel", venueName = "Lobby"), clocks))
            val id = recorder.openRunId!!
            val named = runs.file(id)
            assertEquals("Lobby_Atrium_2023-11-14_2213.wm", named.name)
            assertTrue(named.isFile)
            assertFalse(File(root, "runs/walk-index.json").exists())
            assertEquals(id, factsOf(runs.readRecorded(id))!!.runId)
            recorder.nameFormat = WalkNameFormat.parse("device,venue,levels,time")
            val roof = recorder.createLevel("Roof")
            recorder.chooseLevel(roof, false, clocks, "Roof")
            recorder.close()
            val renamed = runs.file(id)
            assertEquals("Lobby_Atrium+Roof_2023-11-14_2213.wm", renamed.name)
            assertFalse(File(root, "runs/$id.wm").exists())
            assertTrue(renamed.delete())
            assertFalse(recorder.resume(id))
            assertTrue(recorder.fileMissing)
            assertFalse(runs.file(id).exists())
        } finally {
            if (::recorder.isInitialized) recorder.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun resumeOfAnEmptyFileSaysMissing() {
        val root = TestTemp.create("wifi-folder-empty")
        lateinit var recorder: WalkRecorder
        try {
            val runs = DirectoryRuns(File(root, "runs"))
            val catalog = LevelCatalog(File(root, "levels.json"))
            recorder = WalkRecorder(runs, catalog, "device-1")
            recorder.nameZone = zone
            val level = recorder.createLevel("Atrium")
            assertTrue(recorder.start(level, RunInfo(venueName = "Lobby"), clocks))
            val id = recorder.openRunId!!
            assertNotNull(recorder.levelId)
            recorder.close()
            assertNotNull(recorder.levelId)
            val named = runs.file(id)
            assertTrue(named.isFile)
            named.writeBytes(ByteArray(0))
            val track = runs.trackFile(id)
            if (track.isFile) track.writeBytes(ByteArray(0))
            assertFalse(recorder.resume(id))
            assertTrue(recorder.fileMissing)
            assertNull(recorder.openRunId)
            assertEquals(0L, named.length())
        } finally {
            if (::recorder.isInitialized) recorder.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun sameMinuteAndSortOrder() {
        val root = TestTemp.create("wifi-folder-sort")
        lateinit var recorder: WalkRecorder
        try {
            val runs = DirectoryRuns(File(root, "runs"))
            val catalog = LevelCatalog(File(root, "levels.json"))
            recorder = WalkRecorder(runs, catalog, "device-1")
            recorder.nameZone = zone
            val firstLevel = recorder.createLevel("Atrium")
            assertTrue(recorder.start(firstLevel, RunInfo(venueName = "Lobby"), clocks))
            val first = recorder.openRunId!!
            recorder.close()
            val secondLevel = recorder.createLevel("Atrium")
            assertTrue(recorder.start(secondLevel, RunInfo(venueName = "Lobby"), clocks))
            val second = recorder.openRunId!!
            recorder.close()
            assertEquals("Lobby_Atrium_2023-11-14_2213.wm", runs.file(first).name)
            assertEquals("Lobby_Atrium_2023-11-14_2213_2.wm", runs.file(second).name)
            val items = listOf(
                WalkItem(second, "b", runs.file(second), null, null, "Lobby Atrium", 20L, runs.file(second).name),
                WalkItem(first, "a", runs.file(first), null, null, "Lobby Atrium", 10L, runs.file(first).name),
                WalkItem("z", "m", null, null, null, "Annex", 50L, "m.wm"),
            )
            assertEquals(listOf("z", second, first), sortWalkItems(items, WalkListOrder.LOCATION).map { it.key })
            assertEquals(listOf("z", second, first), sortWalkItems(items, WalkListOrder.DATE).map { it.key })
            assertEquals(listOf(first, second, "z"), sortWalkItems(items, WalkListOrder.TITLE).map { it.key })
        } finally {
            if (::recorder.isInitialized) recorder.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun failedLevelRenameKeepsTheIndexedDocument() {
        val root = TestTemp.create("wifi-folder-rename")
        lateinit var recorder: WalkRecorder
        try {
            val runs = DirectoryRuns(File(root, "runs"))
            val catalog = LevelCatalog(File(root, "levels.json"))
            recorder = WalkRecorder(runs, catalog, "device-1")
            recorder.nameZone = zone
            recorder.nameFormat = WalkNameFormat.DEFAULT
            val level = recorder.createLevel("Atrium")
            assertTrue(recorder.start(level, RunInfo(model = "Pixel", venueName = "Lobby"), clocks))
            val id = recorder.openRunId!!
            val named = runs.file(id)
            assertEquals("Lobby_Atrium_2023-11-14_2213.wm", named.name)
            val blocked = File(root, "runs/Lobby_Atrium+Roof_2023-11-14_2213.wm")
            assertTrue(blocked.mkdir())
            val roof = recorder.createLevel("Roof")
            recorder.chooseLevel(roof, false, clocks, "Roof")
            recorder.close()
            assertEquals("Lobby_Atrium_2023-11-14_2213.wm", runs.file(id).name)
            assertTrue(named.isFile)
            assertTrue(runs.listed().any { it.first == id })
            assertFalse(File(root, "runs/walk-index.json").exists())
            assertTrue(blocked.delete())
        } finally {
            if (::recorder.isInitialized) recorder.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun copiedWalkOpensUnderItsOwnRunId() {
        val root = TestTemp.create("wifi-folder-copy")
        lateinit var recorder: WalkRecorder
        try {
            val source = DirectoryRuns(File(root, "source"))
            val catalog = LevelCatalog(File(root, "levels.json"))
            recorder = WalkRecorder(source, catalog, "device-1")
            recorder.nameZone = zone
            val level = recorder.createLevel("Atrium")
            assertTrue(recorder.start(level, RunInfo(venueName = "Lobby"), clocks))
            val id = recorder.openRunId!!
            recorder.close()
            val bytes = source.file(id).readBytes()
            val folder = File(root, "folder")
            assertTrue(folder.mkdirs())
            File(folder, "brought.wm").writeBytes(bytes)
            val runs = DirectoryRuns(folder)
            assertEquals("brought.wm", runs.file(id).name)
            assertEquals(id, factsOf(runs.readRecorded(id))!!.runId)
            File(folder, "again.wm").writeBytes(bytes)
            assertEquals(1, runs.listed().count { it.first == id })
            assertFalse(runs.listed().any { it.first.startsWith("file:") })
            assertFalse(File(folder, "walk-index.json").exists())
        } finally {
            if (::recorder.isInitialized) recorder.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun titleLivesInTheWalkFile() {
        val root = TestTemp.create("wifi-folder-title")
        lateinit var recorder: WalkRecorder
        try {
            val runs = DirectoryRuns(File(root, "runs"))
            val catalog = LevelCatalog(File(root, "levels.json"))
            recorder = WalkRecorder(runs, catalog, "device-1")
            recorder.nameZone = zone
            val level = recorder.createLevel("Atrium")
            assertTrue(recorder.start(level, RunInfo(venueName = "Lobby"), clocks))
            val id = recorder.openRunId!!
            recorder.close()
            assertNull(walkTitle(runs.readRecorded(id)))
            runs.setTitle(id, "Night walk")
            assertEquals("Night walk", walkTitle(runs.readRecorded(id)))
            assertEquals("Night walk", runs.row(id)!!.title)
            runs.setTitle(id, " ")
            assertNull(walkTitle(runs.readRecorded(id)))
            assertNull(runs.row(id)!!.title)
        } finally {
            if (::recorder.isInitialized) recorder.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun titleDuringRecordingUsesTheRecorderSeq() {
        val root = TestTemp.create("wifi-folder-title-live")
        lateinit var recorder: WalkRecorder
        try {
            val runs = DirectoryRuns(File(root, "runs"))
            val catalog = LevelCatalog(File(root, "levels.json"))
            recorder = WalkRecorder(runs, catalog, "device-1")
            recorder.nameZone = zone
            val level = recorder.createLevel("Atrium")
            assertTrue(recorder.start(level, RunInfo(venueName = "Lobby"), clocks))
            val id = recorder.openRunId!!
            assertTrue(recorder.writeTitle(id, "Night walk"))
            val roof = recorder.createLevel("Roof")
            recorder.chooseLevel(roof, false, clocks, "Roof")
            assertTrue(recorder.writeTitle(id, "Day walk"))
            assertEquals("Day walk", recorder.runInfo?.title)
            runs.setTitle(id, "From review")
            recorder.close()
            assertFalse(recorder.writeTitle(id, "After"))
            val lines = runs.readRecorded(id)
            val seqs = lines.map { it.seq }
            assertEquals(seqs.size, seqs.toSet().size)
            val night = lines.filter { it.runInfo?.title == "Night walk" }
            val day = lines.filter { it.runInfo?.title == "Day walk" }
            val roofLine = lines.filter { it.type == "level" && it.levelLabel == "Roof" }
            assertEquals(1, night.size)
            assertEquals(1, day.size)
            assertEquals(1, roofLine.size)
            assertTrue(night[0].seq < roofLine[0].seq)
            assertTrue(roofLine[0].seq < day[0].seq)
            assertEquals("Day walk", walkTitle(lines))
            assertFalse(lines.any { it.runInfo?.title == "From review" })
            runs.setTitle(id, "After")
            assertEquals("After", walkTitle(runs.readRecorded(id)))
        } finally {
            if (::recorder.isInitialized) recorder.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun sessionReadDoesNotListTheFolder() {
        val root = TestTemp.create("wifi-folder-session-read")
        lateinit var recorder: WalkRecorder
        try {
            val dir = File(root, "runs")
            val runs = DirectoryRuns(dir)
            val catalog = LevelCatalog(File(root, "levels.json"))
            recorder = WalkRecorder(runs, catalog, "device-1")
            recorder.nameZone = zone
            val level = recorder.createLevel("Atrium")
            assertTrue(recorder.start(level, RunInfo(venueName = "Lobby"), clocks))
            val id = recorder.openRunId!!
            val name = runs.sessionFileName!!
            recorder.close()
            File(dir, "other.wm").writeBytes(File(dir, name).readBytes())
            val counting = CountingFolder(FileFolder(dir))
            runs.bind(counting, dir)
            runs.noteSession(id, name)
            assertEquals(0, counting.lists)
            val lines = runs.readNamed(name)
            assertTrue(lines.isNotEmpty())
            assertEquals(0, counting.lists)
            assertFalse(counting.reads.contains("other.wm"))
            assertTrue(counting.reads.contains(name))
            assertFalse(runs.existsName("gone.wm"))
            assertEquals(0, counting.lists)
            assertFalse(File(dir, "gone.wm").exists())
        } finally {
            if (::recorder.isInitialized) recorder.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun fileTheAppDidNotCreateKeepsItsName() {
        val root = TestTemp.create("wifi-folder-foreign")
        try {
            val runs = DirectoryRuns(File(root, "runs"))
            val name = "visitor.wm"
            val run = "run-foreign"
            val session = WalkSession(File(root, "runs/$name"), File(root, "runs/visitor.track"))
            session.append(
                RecordedLine(
                    seq = 1,
                    type = "run",
                    device = "other",
                    run = run,
                    level = "L",
                    clocks = clocks,
                    runInfo = RunInfo(model = "Pixel", venueName = "Lobby"),
                ),
            )
            session.append(
                RecordedLine(
                    seq = 2,
                    type = "level",
                    device = "other",
                    run = run,
                    level = "L",
                    clocks = clocks,
                    levelLabel = "Atrium",
                ),
            )
            session.close()
            runs.noteSession(run, name)
            runs.renameForLevels(
                run,
                listOf("L" to "Atrium", "R" to "Roof"),
                WalkNameFormat.DEFAULT,
                "2023-11-14_2213",
                "Lobby",
                "Pixel",
                combined = false,
            )
            assertTrue(File(root, "runs/visitor.wm").isFile)
            assertEquals(name, runs.sessionFileName)
            assertFalse(File(root, "runs/Lobby_Atrium+Roof_2023-11-14_2213.wm").exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun liveSolveUsesTheDescriptorWhenThePathCannotBeRead() {
        val root = TestTemp.create("wifi-live-fd")
        try {
            val wm = File(root, "placed.wm")
            val session = WalkSession(wm, File(root, "placed.track"))
            session.append(
                RecordedLine(
                    seq = 1,
                    type = "mark",
                    device = "phone",
                    run = "run-1",
                    level = "L",
                    clocks = clocks,
                    markLabel = "door",
                    segmentId = 1,
                ),
            )
            val entry = DoubleArray(16) { Double.NaN }
            entry[0] = 3.0
            entry[1] = 4.0
            entry[3] = 1.0
            session.reserveSegment(1)
            session.updateSegment(1, 0, entry)
            session.close()
            val lines = readWalk(wm, null)
            val fromFile = openWalkFile(wm, null, lines, emptyMap(), PlaceSettings())
            assertTrue(wm.setReadable(false, false))
            assertNull(openWalkFile(wm, null, lines, emptyMap(), PlaceSettings()))
            val fromLines = openWalkLines(lines, lines, emptyMap(), PlaceSettings(), drawStored = true)
            val ref = StretchRef("run-1", "L", "ar:1")
            assertEquals(fromFile!!.drawn.getValue(ref).tx, fromLines!!.drawn.getValue(ref).tx, 1e-9)
            assertEquals(3.0, fromLines.drawn.getValue(ref).tx, 1e-9)
            assertEquals(4.0, fromLines.drawn.getValue(ref).ty, 1e-9)
            assertEquals(GRADE_SOLID, fromLines.drawn.getValue(ref).grade)
            assertTrue(wm.setReadable(true, false))
            val runs = DirectoryRuns(root)
            val missing = File(root, "missing.wm").absolutePath
            val marker = StretchRef("other-run", "L", "gps")
            val previous = StretchPlacement(
                version = 1,
                frame = "gps",
                grade = GRADE_SOLID,
                tx = 9.0,
                ty = 8.0,
                scale = 1.0,
            )
            val known = mapOf(marker to previous)
            val missed = nativeSolveLive(missing, emptyMap(), PlaceSettings(), emptySet(), known, known, emptyList()) { -1 }
            assertFalse(missed.closed.containsKey(marker))
            assertTrue(missed.closed.isEmpty())
            val packed = com.davidlang.walkformat.Bags.packMap(
                linkedMapOf(
                    "lines" to emptyList<Any>(),
                    "venues" to emptyList<Any>(),
                    "settings" to linkedMapOf<String, Any?>(),
                    "mode" to "touched",
                    "raw_present" to false,
                    "fresh" to emptyList<Int>(),
                    "closed" to emptyList<Any>(),
                    "drawn" to emptyList<Any>(),
                ),
            )
            val pathBytes = com.davidlang.walkformat.Engine.solveLive(wm.absolutePath, packed)
            val fd = runs.openReadFd(wm.name)
            assertTrue(fd >= 0)
            val fdBytes = try {
                com.davidlang.walkformat.Engine.solveLiveFd(fd, missing, packed)
            } finally {
                com.davidlang.walkformat.Engine.closeFd(fd)
            }
            assertNotNull(pathBytes)
            assertNotNull(fdBytes)
            assertTrue(pathBytes!!.contentEquals(fdBytes))
            assertNull(com.davidlang.walkformat.Engine.solveLive(missing, packed))
        } finally {
            File(root, "placed.wm").setReadable(true, false)
            root.deleteRecursively()
        }
    }
}

private class CountingFolder(private val inner: FolderIo) : FolderIo {
    var lists = 0
    val reads = ArrayList<String>()

    override fun live(): Boolean = inner.live()

    override fun file(name: String): File = inner.file(name)

    override fun exists(name: String): Boolean = inner.exists(name)

    override fun list(suffix: String): List<String> {
        lists += 1
        return inner.list(suffix)
    }

    override fun readBytes(name: String): ByteArray {
        reads.add(name)
        return inner.readBytes(name)
    }

    override fun writeBytes(name: String, bytes: ByteArray) = inner.writeBytes(name, bytes)

    override fun readText(name: String): String? = inner.readText(name)

    override fun writeText(name: String, text: String) = inner.writeText(name, text)

    override fun delete(name: String) = inner.delete(name)

    override fun rename(from: String, to: String): Boolean = inner.rename(from, to)

    override fun subdir(name: String): FolderIo = inner.subdir(name)

    override fun openSession(wmName: String): WalkSession = inner.openSession(wmName)

    override fun readPrefix(name: String): ByteArray? = inner.readPrefix(name)

    override fun openReadFd(name: String): Int = inner.openReadFd(name)
}

