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
}
