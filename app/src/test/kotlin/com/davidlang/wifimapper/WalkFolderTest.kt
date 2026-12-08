package com.davidlang.wifimapper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        assertEquals("Lobby_and_2.zip", shareZipName(listOf("Lobby.wm", "Roof.wm", "Hall.wm")))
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
        try {
            val runs = DirectoryRuns(File(root, "runs"))
            val catalog = LevelCatalog(File(root, "levels.json"))
            val recorder = WalkRecorder(runs, catalog, "device-1")
            recorder.nameZone = zone
            recorder.nameFormat = WalkNameFormat.DEFAULT
            val level = recorder.createLevel("Atrium")
            assertTrue(recorder.start(level, RunInfo(model = "Pixel", venueName = "Lobby"), clocks))
            val id = recorder.openRunId!!
            val named = runs.file(id)
            assertEquals("Lobby_Atrium_2023-11-14_2213.wm", named.name)
            assertTrue(named.isFile)
            assertTrue(File(root, "runs/walk-index.json").isFile)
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
            root.deleteRecursively()
        }
    }

    @Test
    fun sameMinuteAndSortOrder() {
        val root = TestTemp.create("wifi-folder-sort")
        try {
            val runs = DirectoryRuns(File(root, "runs"))
            val catalog = LevelCatalog(File(root, "levels.json"))
            val recorder = WalkRecorder(runs, catalog, "device-1")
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
            root.deleteRecursively()
        }
    }

    @Test
    fun failedLevelRenameKeepsTheIndexedDocument() {
        val root = TestTemp.create("wifi-folder-rename")
        try {
            val runs = DirectoryRuns(File(root, "runs"))
            val catalog = LevelCatalog(File(root, "levels.json"))
            val recorder = WalkRecorder(runs, catalog, "device-1")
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
            val index = File(root, "runs/walk-index.json").readText()
            assertTrue(index.contains("Lobby_Atrium_2023-11-14_2213.wm"))
            assertFalse(index.contains("Lobby_Atrium+Roof_2023-11-14_2213.wm"))
            assertTrue(blocked.delete())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun failedPrivateMoveStaysRetryableUntilTheCopyLands() {
        val root = TestTemp.create("wifi-folder-migrate")
        try {
            val runsDir = File(root, "runs")
            val importsDir = File(root, "imports")
            val venueDir = File(root, "venue")
            val recorded = DirectoryRuns(runsDir)
            val catalog = LevelCatalog(File(root, "levels.json"))
            val recorder = WalkRecorder(recorded, catalog, "device-1")
            recorder.nameZone = zone
            recorder.nameFormat = WalkNameFormat.DEFAULT
            val atrium = recorder.createLevel("Atrium")
            assertTrue(recorder.start(atrium, RunInfo(model = "Pixel", venueName = "Lobby"), clocks))
            val recordedId = recorder.openRunId!!
            recorder.close()
            val named = recorded.file(recordedId)
            val privateWalk = File(runsDir, "$recordedId.wm")
            assertTrue(named.renameTo(privateWalk))
            val namedTrack = trackFileFor(named)
            val privateTrack = File(runsDir, "$recordedId.track")
            if (namedTrack.isFile) assertTrue(namedTrack.renameTo(privateTrack))
            val annex = recorder.createLevel("Annex")
            assertTrue(recorder.start(annex, RunInfo(venueName = "Hall"), clocks))
            val importedId = recorder.openRunId!!
            recorder.close()
            assertTrue(importsDir.mkdirs())
            val brought = File(importsDir, "brought.wm")
            recorded.file(importedId).copyTo(brought)
            val broughtTrack = trackFileFor(recorded.file(importedId))
            if (broughtTrack.isFile) broughtTrack.copyTo(File(importsDir, "brought.track"))
            assertTrue(recorded.file(importedId).delete())
            if (broughtTrack.exists()) assertTrue(broughtTrack.delete())
            assertTrue(venueDir.mkdirs())
            val venueJson = """{"id":"hall"}"""
            File(venueDir, "place.json").writeText(venueJson)
            File(importsDir, "names.json").writeText("""{"brought.wm":"Custom title"}""")
            val walkBytes = privateWalk.readBytes()
            val importBytes = brought.readBytes()
            val facts = factsOf(readWalkBytes(walkBytes, null))
            assertTrue(facts != null)
            val expectedWm = uniqueWalkName(
                walkFileBase(
                    WalkNameFormat.DEFAULT,
                    facts!!.venue,
                    facts.levels,
                    localWalkStamp(facts.startedMs, zone),
                    facts.device,
                    combined = false,
                ),
                emptySet(),
            )
            assertFalse(expectedWm == "$recordedId.wm")

            val publicDir = File(root, "public")
            val dropping = DropBytes(FileFolder(publicDir)) { name ->
                val lower = name.lowercase()
                lower.endsWith(".wm") || lower.endsWith(".json")
            }
            val namesFile = File(importsDir, "names.json")
            fun migrate(runs: DirectoryRuns): Boolean {
                return runs.importPrivate(
                    runsDir,
                    importsDir,
                    venueDir,
                    namesFile,
                    WalkNameFormat.DEFAULT,
                    zone,
                )
            }
            val first = DirectoryRuns(File(root, "first"))
            first.bind(dropping, publicDir)
            assertFalse(migrate(first))
            assertTrue(privateWalk.isFile)
            assertTrue(brought.isFile)
            assertTrue(File(venueDir, "place.json").isFile)
            val indexed = File(publicDir, "walk-index.json").readText()
            assertTrue(indexed.contains(recordedId))
            assertTrue(indexed.contains(importedId))
            assertTrue(indexed.contains(expectedWm))
            assertTrue(indexed.contains("brought.wm"))
            assertTrue(indexed.contains("Custom title"))
            assertFalse(indexed.contains("file:brought.wm"))
            assertFalse(first.listed().any { it.first == recordedId || it.first == importedId })

            val second = DirectoryRuns(File(root, "second"))
            second.bind(DropBytes(FileFolder(publicDir)) { name ->
                val lower = name.lowercase()
                lower.endsWith(".wm") || lower.endsWith(".json")
            }, publicDir)
            assertFalse(migrate(second))
            assertTrue(privateWalk.isFile)
            assertTrue(brought.isFile)
            assertTrue(File(venueDir, "place.json").isFile)
            val still = File(publicDir, "walk-index.json").readText()
            assertTrue(still.contains(expectedWm))
            assertTrue(still.contains("brought.wm"))
            assertFalse(still.contains("file:brought.wm"))

            val done = DirectoryRuns(File(root, "done"))
            done.bind(FileFolder(publicDir), publicDir)
            assertTrue(migrate(done))
            assertFalse(privateWalk.exists())
            assertFalse(brought.exists())
            assertFalse(File(venueDir, "place.json").exists())
            assertFalse(namesFile.exists())
            val publicWalk = File(publicDir, expectedWm)
            val publicImport = File(publicDir, "brought.wm")
            assertTrue(walkBytes.contentEquals(publicWalk.readBytes()))
            assertTrue(importBytes.contentEquals(publicImport.readBytes()))
            assertEquals(venueJson, File(publicDir, "venue/place.json").readText())
            assertEquals(expectedWm, done.row(recordedId)!!.file)
            assertEquals("brought.wm", done.row(importedId)!!.file)
            assertEquals("Custom title", done.row(importedId)!!.title)
            assertEquals(recordedId, factsOf(done.readRecorded(recordedId))!!.runId)
            assertEquals(importedId, factsOf(done.readRecorded(importedId))!!.runId)
            val keys = done.listed().map { it.first }
            assertTrue(keys.contains(recordedId))
            assertTrue(keys.contains(importedId))
            assertFalse(keys.any { it.startsWith("file:") })
            assertTrue(migrate(done))
            assertFalse(File(publicDir, expectedWm.removeSuffix(".wm") + "_2.wm").exists())
            assertTrue(walkBytes.contentEquals(publicWalk.readBytes()))
        } finally {
            root.deleteRecursively()
        }
    }
}

private class DropBytes(
    private val inner: FolderIo,
    private val block: (String) -> Boolean,
) : FolderIo by inner {
    override fun writeBytes(name: String, bytes: ByteArray) {
        if (block(name)) return
        inner.writeBytes(name, bytes)
    }

    override fun subdir(name: String): FolderIo = DropBytes(inner.subdir(name), block)
}
