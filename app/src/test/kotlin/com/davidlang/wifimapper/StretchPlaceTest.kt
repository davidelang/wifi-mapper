package com.davidlang.wifimapper

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot

class StretchPlaceTest {
    @Test
    fun oneGpsFixPlacesTheEarlierPartOfAnArcoreStretch() {
        val lines = listOf(
            anchor(1, 1, 0.0),
            pose(2, 1, 0.0, 0.0),
            pose(3, 1, 1.0, 2.0, east = 10.0, north = 20.0, accuracy = 3.0),
        )
        val placement = solve(lines).single { it.placement.frame == "ar:1" }.placement
        assertEquals(GRADE_STRONG, placement.grade)
        assertEquals(1.0, placement.scale, 1e-6)
        assertNull(placement.yawRad)
        assertEquals(9.0, placement.tx, 1e-6)
        assertEquals(18.0, placement.ty, 1e-6)
        val drawn = drawLevel(attach(lines), "L", MapQuery(ShowMode.NONE))
        val early = drawn.samples.first { it.seq == 2 }
        val fix = drawn.samples.first { it.seq == 3 }
        assertEquals(9.0, early.x, 1e-6)
        assertEquals(18.0, early.y, 1e-6)
        assertEquals(10.0, fix.x, 1e-6)
        assertEquals(20.0, fix.y, 1e-6)
        assertFalse(early.dashed)
        assertFalse(fix.dashed)
        assertEquals(0.0, lines[1].location!!.arcore!!.pose.tx, 0.0)
        assertEquals(1, lines[1].toJson().getInt("v"))
    }

    @Test
    fun differentialFixIsEligibleForPlacement() {
        val fix = pose(3, 1, 1.0, 2.0, east = 10.0, north = 20.0, accuracy = 3.0, type = "gps")
        val gps = fix.location!!.gps!!.copy(source = "differential")
        val lines = listOf(
            anchor(1, 1, 0.0),
            pose(2, 1, 0.0, 0.0),
            fix.copy(location = fix.location!!.copy(gps = gps)),
        )
        val placement = solve(lines).single { it.placement.frame == "ar:1" }.placement
        assertEquals(GRADE_STRONG, placement.grade)
        assertTrue(placement.seqs.contains(3))
        assertEquals(9.0, placement.tx, 1e-6)
        assertEquals(18.0, placement.ty, 1e-6)
    }

    @Test
    fun differentialFixStaysOutOfTheStopAverage() {
        val third = pose(
            3,
            1,
            0.0,
            0.0,
            east = 30.0,
            north = 0.0,
            accuracy = 3.0,
            utc = 1_500L,
            mono = 1_500L,
            type = "gps",
        )
        val lines = listOf(
            pose(1, 1, 0.0, 0.0, east = 0.0, north = 0.0, accuracy = 3.0, utc = 1_000L, mono = 1_000L),
            pose(2, 1, 0.0, 0.0, east = 0.0, north = 0.0, accuracy = 3.0, utc = 2_000L, mono = 2_000L),
            third.copy(location = third.location!!.copy(gps = third.location!!.gps!!.copy(source = "differential"))),
        )
        val placement = solve(lines).single { it.placement.frame == "ar:1" }.placement
        assertEquals(2, placement.fixCount)
        assertTrue(placement.seqs.contains(3))
    }

    @Test
    fun wildScaleStaysUndrawn() {
        val lines = listOf(
            anchor(1, 1, 0.0),
            pose(2, 1, 0.0, 0.0, east = 0.0, north = 0.0, accuracy = 1.0),
            pose(3, 1, 4.0, 0.0, east = 8.0, north = 0.0, accuracy = 1.0),
        )
        val placement = solve(lines).single().placement
        assertEquals(GRADE_SOLID, placement.grade)
        assertEquals(1.0, placement.scale, 1e-6)
        assertEquals(2.0, placement.rejectedScale!!, 1e-6)
        assertNull(placement.yawRad)
        assertTrue(placement.residualM != null)
        val drawn = drawLevel(attach(lines), "L", MapQuery(ShowMode.NONE))
        assertEquals(6.0, drawn.samples.first { it.seq == 3 }.x, 1e-6)
        assertFalse(drawn.samples.first { it.seq == 3 }.dashed)
    }

    @Test
    fun shortBridgeStaysWeakAndALongGapIsUnplaced() {
        val bridged = solve(bridgeLines(drift = 1.0))
        val steps = bridged.single { it.placement.frame == "steps" }.placement
        val ar = bridged.single { it.placement.frame == "ar:2" }.placement
        assertEquals(GRADE_WEAK, steps.grade)
        assertEquals(GRADE_WEAK, ar.grade)
        assertNull(ar.yawRad)
        assertEquals(true, ar.bridge)
        assertNull(steps.bridge)
        assertEquals(-0.6, ar.tx, 1e-6)
        assertEquals(-2.0, ar.ty, 1e-6)
        val bridgedLine = line(9, "placement", placement = ar.copy(version = 1))
        assertTrue(bridgedLine.text().contains("\"bridge\":true"))
        assertEquals(true, RecordedLine.parse(bridgedLine.text()).placement!!.bridge)
        val drawn = drawLevel(attach(bridgeLines(1.0)), "L", MapQuery(ShowMode.NONE))
        assertFalse(drawn.samples.first { it.seq == 2 }.dashed)
        assertTrue(drawn.samples.first { it.seq == 3 }.dashed)
        assertEquals(0.4, drawn.samples.first { it.seq == 3 }.x, 1e-6)
        assertEquals(0.0, drawn.samples.first { it.seq == 3 }.y, 1e-6)
        val lost = solve(bridgeLines(drift = 12.0)).single { it.placement.frame == "ar:2" }.placement
        assertEquals(GRADE_UNPLACED, lost.grade)
        val hidden = drawLevel(attach(bridgeLines(12.0)), "L", MapQuery(ShowMode.NONE))
        assertTrue(hidden.samples.none { it.seq == 3 })
    }

    @Test
    fun twoWeakChainsStayWeak() {
        val lines = bridgeLines(1.0) + listOf(
            pose(4, 1, 0.0, 0.0, type = "mark", label = "door").copy(
                location = LocationSnapshot(steps = StepSample(1L, 0.0, 0.75, 0.0, 0.0), goodSource = "steps"),
            ),
            pose(5, 2, 1.0, 2.0, type = "mark", label = "door", drift = 1.0, stepsAt = 0.4 to 0.0),
        )
        val solved = solve(lines)
        assertEquals(GRADE_WEAK, solved.single { it.placement.frame == "steps" }.placement.grade)
        assertEquals(GRADE_WEAK, solved.single { it.placement.frame == "ar:2" }.placement.grade)
        assertEquals(GRADE_WEAK, retainedGrade(GRADE_WEAK, handFit = true))
        assertEquals(GRADE_WEAK, retainedGrade(null, handFit = true))
        assertEquals(GRADE_STRONG, retainedGrade(GRADE_STRONG, handFit = true))
        assertEquals(GRADE_SOLID, retainedGrade(GRADE_SOLID, handFit = false))
    }

    @Test
    fun compassIsRejectedWhenTwoOtherDirectionsAgree() {
        val lines = listOf(
            anchor(1, 1, 0.0),
            pose(2, 1, 0.0, 0.0, east = 0.0, north = 0.0, accuracy = 3.0),
            pose(3, 1, 0.0, 10.0, east = 10.0, north = 0.0, accuracy = 3.0),
            pose(4, 1, 1.0, 0.0, type = "mark", bssid = "aa:aa:aa:aa:aa:01"),
            pose(5, 1, 1.0, 4.0, type = "mark", bssid = "bb:bb:bb:bb:bb:02"),
        )
        val venue = VenueMap(
            emptyList(),
            listOf(
                radio("aa:aa:aa:aa:aa:01", 0.0, -1.0, 2.0, false),
                radio("bb:bb:bb:bb:bb:02", 4.0, -1.0, 2.0, false),
            ),
            emptyList(),
            listOf(VenueBle("cc:cc:cc:cc:cc:03")),
        )
        val placement = solve(lines, venue).single().placement
        assertEquals(true, placement.compassRejected)
        assertEquals("two_directions", placement.rejectReason)
        assertEquals(GRADE_SOLID, placement.grade)
        assertTrue(placement.yawRad != null)
        assertTrue(abs(placement.yawRad!! - (-PI / 2.0)) < 1e-6)
        assertEquals(1.0, placement.scale, 1e-6)
    }

    @Test
    fun undecidedConflictKeepsTheLowerGradeAndOmitsYaw() {
        val lines = listOf(
            anchor(1, 1, 0.0),
            pose(2, 1, 0.0, 0.0, east = 0.0, north = 0.0, accuracy = 3.0),
            pose(3, 1, 0.0, 10.0, east = 10.0, north = 0.0, accuracy = 3.0),
        )
        val placement = solve(lines).single().placement
        assertEquals(GRADE_STRONG, placement.grade)
        assertNull(placement.yawRad)
        assertNull(placement.compassRejected)
        assertNull(placement.rejectReason)
        val badField = solve(listOf(anchor(1, 1, 0.0), pose(2, 1, 0.0, 0.0, east = 1.0, north = 2.0, accuracy = 3.0)), field = 10.0)
            .single().placement
        assertNull(badField.compassRejected)
        assertEquals(10.0, badField.fieldUt!!, 0.0)
        assertEquals(GRADE_STRONG, badField.grade)
    }

    @Test
    fun surveyedBssidIsAConstraintAndAnEstimateOrBleIsNot() {
        val mark = pose(2, 1, 1.0, 2.0, type = "mark", bssid = "aa:aa:aa:aa:aa:01")
        val lines = listOf(anchor(1, 1, 0.0), mark)
        val surveyed = solve(lines, VenueMap(emptyList(), listOf(radio("aa:aa:aa:aa:aa:01", 8.0, 9.0, 1.0, false)), emptyList()))
            .single().placement
        assertEquals(GRADE_STRONG, surveyed.grade)
        assertEquals(listOf(2), surveyed.seqs)
        val estimate = solve(lines, VenueMap(emptyList(), listOf(radio("aa:aa:aa:aa:aa:01", 8.0, 9.0, 1.0, true)), emptyList()))
            .single().placement
        assertEquals(GRADE_WEAK, estimate.grade)
        assertNull(estimate.bridge)
        val ble = solve(
            lines,
            VenueMap(emptyList(), emptyList(), emptyList(), listOf(VenueBle("aa:aa:aa:aa:aa:01"))),
        ).single().placement
        assertEquals(GRADE_WEAK, ble.grade)
        assertNull(ble.bridge)
    }

    @Test
    fun aStopAveragesFixesAndKeepsTheRawSamples() {
        val lines = listOf(
            anchor(1, 1, 0.0),
            pose(2, 1, 1.0, 2.0, east = 0.0, north = 0.0, accuracy = 4.0, utc = 1_000L, mono = 1_000L, raw = 5L),
            pose(3, 1, 1.1, 2.0, east = 1.0, north = 0.0, accuracy = 6.0, utc = 2_500L, mono = 2_000L, raw = 5L),
        )
        val placement = solve(lines).single().placement
        assertEquals(2, placement.fixCount)
        assertEquals(1_500L, placement.spanMs)
        assertEquals(0.5, placement.spreadM!!, 1e-6)
        assertEquals(5.0, placement.accuracyM!!, 1e-6)
        assertEquals(listOf(2, 3), placement.seqs)
        assertEquals(0.0, lines[1].location!!.gpsEastM!!, 0.0)
        assertEquals(1.0, lines[2].location!!.gpsEastM!!, 0.0)
    }

    @Test
    fun combineKeepsAWeakStretchAndOmitsOnlyTheUnplacedLevel() {
        val base = line(1, "position", "A", "base", LocationSnapshot(steps = StepSample(1L, 0.0, 0.75, 0.0, 0.0), goodSource = "steps"))
        val movingSteps = line(2, "position", "A", "move", LocationSnapshot(steps = StepSample(2L, 0.0, 0.75, 1.0, 1.0), goodSource = "steps"))
        val weak = line(
            3,
            "placement",
            "A",
            "move",
            placement = StretchPlacement(1, "steps", GRADE_WEAK, 5.0, 0.0, 1.0, listOf(2)),
        )
        val blocked = line(
            4,
            "position",
            "B",
            "move",
            LocationSnapshot(arcore = ArFix("TRACKING", 1, ArPose(3.0, 0.0, 4.0, 0.0, 0.0, 0.0, 1.0)), goodSource = "arcore"),
        )
        val unplaced = line(
            5,
            "placement",
            "B",
            "move",
            placement = StretchPlacement(1, "ar:1", GRADE_UNPLACED, 0.0, 0.0, 1.0),
        )
        val text = combineWalkText(
            listOf(
                CombinePart(base.text() + "\n", FrameRole.FIRST),
                CombinePart(listOf(movingSteps, weak, blocked, unplaced).joinToString("\n") { it.text() } + "\n", FrameRole.MOVING),
            ),
            "new",
        )
        assertTrue(text != null)
        val rows = parseWalkText(text!!)
        assertTrue(rows.none { it.level == "B" })
        assertTrue(rows.any { it.level == "A" && it.type == "position" && it.sourceRun == "move" })
        val grade = rows.first { it.type == "placement" }.placement!!
        assertEquals(GRADE_WEAK, grade.grade)
        val moved = rows.first { it.seq == 2 }
        assertEquals(6.0, moved.mapX!!, 1e-6)
        assertEquals(1.0, moved.mapY!!, 1e-6)
        assertEquals(1.0, moved.location!!.steps!!.x, 0.0)
    }

    @Test
    fun aShiftOverTwoMetersIsPendingAndRawSamplesStay() {
        val root = java.nio.file.Files.createTempDirectory("stretch-place").toFile()
        val recorder = WalkRecorder(DirectoryRuns(File(root, "runs")), LevelCatalog(File(root, "levels.json")), "d")
        val level = recorder.createLevel(null)
        recorder.start(level, RunInfo(stepDriftM = 10.0, moveNoticeM = 2.0), Clocks(1, 1))
        recorder.noteFieldUt(40.0)
        recorder.addAnchor(Clocks(2, 2), 1, 0.0, null)
        recorder.addPosition(
            Clocks(3, 3),
            LocationSnapshot(
                arcore = ArFix("TRACKING", 1, ArPose(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0)),
                gps = Fix(37.0, -122.0, accuracyM = 3.0, timeMs = 1L),
                heading = 0.0,
            ),
        )
        assertNull(recorder.takeMapShift())
        val lon = -122.0 + Math.toDegrees(10.0 / (6_378_137.0 * cos(Math.toRadians(37.0))))
        recorder.addPosition(
            Clocks(4, 4),
            LocationSnapshot(
                arcore = ArFix("TRACKING", 1, ArPose(0.05, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0)),
                gps = Fix(37.0, lon, accuracyM = 3.0, timeMs = 2L),
                heading = 0.0,
            ),
        )
        val shift = recorder.takeMapShift()
        assertTrue(shift != null)
        assertTrue(shift!!.meters > 2.0)
        assertEquals("ar:1", shift.frame)
        assertEquals(GRADE_STRONG, shift.grade)
        val rows = recorder.recordedLines()
        val latest = rows.last { it.type == "position" }
        assertEquals(0.05, latest.location!!.arcore!!.pose.tx, 0.0)
        assertEquals(0.0, latest.location!!.heading!!, 0.0)
        assertTrue(rows.count { it.type == "placement" && it.placement!!.frame == "ar:1" } >= 2)
        val placed = rows.last { it.type == "placement" }.placement!!
        assertEquals(40.0, placed.fieldUt!!, 0.0)
        assertFalse(rows.last { it.type == "placement" }.text().contains("yaw_rad"))
        assertTrue(rows.all { it.toJson().getInt("v") == 1 })
        assertTrue(rows.none { containsJsonNull(JSONObject(it.text())) })
        val again = RecordedLine.parse(rows.last { it.type == "placement" }.text())
        assertEquals(placed.grade, again.placement!!.grade)
        assertEquals(placed.tx, again.placement!!.tx, 0.0)
    }

    @Test
    fun rttDoesNotChangeAGrade() {
        val lines = listOf(
            anchor(1, 1, 0.0),
            pose(2, 1, 0.0, 0.0, east = 4.0, north = 5.0, accuracy = 3.0),
        )
        val alone = solve(lines).single().placement
        val rtt = line(
            9,
            "rtt",
            location = pose(9, 1, 30.0, 30.0, east = 80.0, north = 80.0, accuracy = 1.0).location,
        )
        val withRtt = solve(lines + rtt).single().placement
        assertEquals(alone.grade, withRtt.grade)
        assertEquals(alone.tx, withRtt.tx, 1e-6)
        assertEquals(alone.ty, withRtt.ty, 1e-6)
    }

    @Test
    fun scanDoesNotChangeAGrade() {
        val lines = listOf(
            anchor(1, 1, 0.0),
            pose(2, 1, 0.0, 0.0, east = 4.0, north = 5.0, accuracy = 3.0),
        )
        val alone = solve(lines).single().placement
        val scan = line(
            9,
            "scan",
            location = pose(9, 1, 30.0, 30.0, east = 80.0, north = 80.0, accuracy = 1.0).location,
        )
        val withScan = solve(lines + scan).single().placement
        assertEquals(alone.grade, withScan.grade)
        assertEquals(alone.tx, withScan.tx, 1e-6)
        assertEquals(alone.ty, withScan.ty, 1e-6)
        assertEquals(alone.scale, withScan.scale, 1e-6)
    }

    @Test
    fun threeRangesPlaceAnUnplacedStretch() {
        val a = "aa:aa:aa:aa:aa:01"
        val b = "bb:bb:bb:bb:bb:02"
        val c = "cc:cc:cc:cc:cc:03"
        val lines = listOf(
            anchor(1, 1, 0.0),
            pose(2, 1, 0.0, 0.0, east = 0.0, north = 0.0, accuracy = 2.0),
            pose(3, 1, 10.0, 0.0, east = 10.0, north = 0.0, accuracy = 2.0),
            rttAt(10, 1, 0.0, 0.0, a, 15.0),
            rttAt(11, 1, 10.0, 0.0, a, hypot(10.0, 15.0)),
            rttAt(12, 1, 0.0, 10.0, a, 5.0),
            rttAt(13, 1, 0.0, 0.0, b, 15.0),
            rttAt(14, 1, 10.0, 0.0, b, 5.0),
            rttAt(15, 1, 0.0, 10.0, b, hypot(15.0, 10.0)),
            rttAt(16, 1, 0.0, 0.0, c, hypot(10.0, 10.0)),
            rttAt(17, 1, 10.0, 0.0, c, 10.0),
            rttAt(18, 1, 0.0, 10.0, c, 10.0),
            pose(20, 2, 0.0, 0.0, drift = 100.0),
            rttAt(21, 2, 0.0, 0.0, a, hypot(5.0, 10.0)),
            rttAt(22, 2, 0.0, 0.0, b, hypot(10.0, 5.0)),
            rttAt(23, 2, 0.0, 0.0, c, hypot(5.0, 5.0)),
        )
        val solved = solve(lines)
        val placement = solved.single { it.placement.frame == "ar:2" }.placement
        assertEquals(GRADE_STRONG, placement.grade)
        assertTrue(placement.residualM != null && placement.residualM!! < 1.0)
        assertEquals(listOf(21, 22, 23), placement.seqs)
        val nodes = solved.single { it.placement.frame == "ar:1" }.placement.nodes
        assertEquals(3, nodes.size)
        assertTrue(nodes.all { abs(it.offsetM) < 1.0 })
    }

    @Test
    fun aGpsFixPastThreeSigmaStaysInTheFile() {
        val root = java.nio.file.Files.createTempDirectory("stretch-outlier").toFile()
        val recorder = WalkRecorder(DirectoryRuns(File(root, "runs")), LevelCatalog(File(root, "levels.json")), "d")
        val level = recorder.createLevel(null)
        recorder.start(level, RunInfo(stepDriftM = 10.0, moveNoticeM = 2.0), Clocks(1, 1))
        recorder.addAnchor(Clocks(2, 2), 1, 0.0, null)
        val lat = 37.0
        val lon = -122.0
        val radius = 6_378_137.0
        fun at(clock: Long, tx: Double, latFix: Double, lonFix: Double) {
            recorder.addPosition(
                Clocks(clock, clock),
                LocationSnapshot(
                    arcore = ArFix("TRACKING", 1, ArPose(tx, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0)),
                    gps = Fix(latFix, lonFix, accuracyM = 2.0, timeMs = clock),
                    heading = 0.0,
                ),
            )
        }
        at(3, 0.0, lat, lon)
        val lon10 = lon + Math.toDegrees(10.0 / (radius * cos(Math.toRadians(lat))))
        at(4, 10.0, lat, lon10)
        val lat40 = lat + Math.toDegrees(40.0 / radius)
        val lon5 = lon + Math.toDegrees(5.0 / (radius * cos(Math.toRadians(lat))))
        at(5, 5.0, lat40, lon5)
        val rows = recorder.recordedLines()
        val positions = rows.filter { it.type == "position" }
        assertEquals(3, positions.size)
        val bad = positions.maxWith(compareBy { it.location!!.gpsNorthM ?: 0.0 })
        assertTrue(bad.location!!.gpsNorthM!! > 30.0)
        val placement = rows.last { it.type == "placement" && it.placement!!.frame == "ar:1" }.placement!!
        val rejected = placement.rejected.single { it.seq == bad.seq }
        assertTrue(rejected.residualM > 6.0)
        assertTrue(rows.any { it.type == "position" && it.seq == bad.seq && it.location!!.gps != null })
        assertTrue(rows.joinToString("\n") { it.text() }.contains("rejected_seq"))
    }

    @Test
    fun aRecordedUwbRangeSolvesANode() {
        val root = java.nio.file.Files.createTempDirectory("stretch-uwb").toFile()
        val recorder = WalkRecorder(DirectoryRuns(File(root, "runs")), LevelCatalog(File(root, "levels.json")), "d")
        val level = recorder.createLevel(null)
        recorder.start(level, RunInfo(stepDriftM = 10.0, moveNoticeM = 2.0), Clocks(1, 1_000L))
        recorder.addAnchor(Clocks(2, 1_000L), 1, 0.0, null)
        val lat = 37.0
        val lon = -122.0
        val radius = 6_378_137.0
        fun at(mono: Long, tx: Double, tz: Double, east: Double, north: Double) {
            val latFix = lat + Math.toDegrees(north / radius)
            val lonFix = lon + Math.toDegrees(east / (radius * cos(Math.toRadians(lat))))
            recorder.addPosition(
                Clocks(mono, mono),
                LocationSnapshot(
                    arcore = ArFix("TRACKING", 1, ArPose(tx, 0.0, tz, 0.0, 0.0, 0.0, 1.0)),
                    gps = Fix(latFix, lonFix, accuracyM = 2.0, timeMs = mono),
                    heading = 0.0,
                ),
            )
        }
        fun range(mono: Long, distance: Double?) {
            recorder.addUwb(Clocks(mono, mono), UwbSighting(address = "uwb-1", distanceM = distance))
        }
        at(1_000_000L, 0.0, 0.0, 0.0, 0.0)
        range(2_000_000L, hypot(5.0, 15.0))
        at(3_000_000L, 10.0, 0.0, 10.0, 0.0)
        range(4_000_000L, hypot(5.0, 10.0))
        at(5_000_000L, 0.0, 10.0, 0.0, 10.0)
        range(6_000_000L, 10.0)
        val before = recorder.recordedLines().last { it.type == "placement" && it.placement!!.frame == "ar:1" }.placement!!
        assertTrue(before.nodes.none { it.address == "uwb-1" })
        at(7_000_000L, 0.0, 0.0, 0.0, 0.0)
        val rows = recorder.recordedLines()
        val early = rows.filter { it.type == "uwb" && it.uwbResult!!.distanceM != null }
        assertEquals(3, early.size)
        assertTrue(early.all { it.location == null })
        val placed = rows.last { it.type == "placement" && it.placement!!.frame == "ar:1" }.placement!!
        val node = placed.nodes.single { it.address == "uwb-1" }
        assertTrue(abs(node.offsetM) < 1.0)
        assertTrue(hypot(node.x, node.y - 15.0) < 1.0)
        val count = rows.count { it.type == "placement" }
        range(1_000_000L, null)
        val after = recorder.recordedLines()
        val latest = after.last { it.type == "placement" && it.placement!!.frame == "ar:1" }.placement!!
        assertEquals(count, after.count { it.type == "placement" })
        assertEquals(placed.grade, latest.grade)
        assertEquals(placed.tx, latest.tx, 1e-6)
        assertEquals(placed.ty, latest.ty, 1e-6)
        val stored = after.last { it.type == "uwb" && it.uwbResult!!.distanceM == null }
        assertEquals("arcore", stored.location!!.goodSource)
    }

    @Test
    fun aSurveyAtZeroOrOnAnotherLevelIsRejected() {
        val mark = pose(2, 1, 1.0, 2.0, type = "mark", bssid = "aa:aa:aa:aa:aa:01")
        val lines = listOf(anchor(1, 1, 0.0), mark)
        val zero = solve(
            lines,
            VenueMap(emptyList(), listOf(radio("aa:aa:aa:aa:aa:01", 0.0, 0.0, 1.0, false)), emptyList()),
        ).single().placement
        assertEquals(GRADE_WEAK, zero.grade)
        assertNull(zero.bridge)
        assertEquals(2, zero.rejected.single().seq)
        val other = solvePlacements(
            lines,
            mapOf(
                "L" to VenueMap.empty(),
                "B" to VenueMap(emptyList(), listOf(radio("aa:aa:aa:aa:aa:01", 4.0, 5.0, 1.0, false)), emptyList()),
            ),
            PlaceSettings(),
            null,
        ).single().placement
        assertEquals(GRADE_WEAK, other.grade)
        assertNull(other.bridge)
        assertEquals(2, other.rejected.single().seq)
        assertEquals("mark", lines[1].type)
    }

    @Test
    fun openingWalkIsWeakAndSolid() {
        val root = java.nio.file.Files.createTempDirectory("stretch-open").toFile()
        val recorder = WalkRecorder(DirectoryRuns(File(root, "runs")), LevelCatalog(File(root, "levels.json")), "d")
        val level = recorder.createLevel(null)
        recorder.start(level, RunInfo(stepDriftM = 10.0, moveNoticeM = 2.0), Clocks(1, 1))
        val heading = PI / 2.0
        recorder.addAnchor(Clocks(2, 2), 1, heading, 0.1)
        recorder.addPosition(
            Clocks(3, 3),
            LocationSnapshot(
                arcore = ArFix("TRACKING", 1, ArPose(1.0, 0.0, 2.0, 0.0, 0.0, 0.0, 1.0)),
                steps = StepSample(1L, 0.0, 0.75, 3.0, 4.0),
                heading = 0.4,
            ),
        )
        recorder.addPosition(
            Clocks(4, 4),
            LocationSnapshot(
                arcore = ArFix("TRACKING", 1, ArPose(4.0, 0.0, 6.0, 0.0, 0.0, 0.0, 1.0)),
                heading = 0.4,
            ),
        )
        val rows = recorder.recordedLines()
        val anchor = rows.first { it.type == "anchor" }
        assertEquals("start", anchor.anchor!!.source)
        assertEquals(heading, anchor.anchor!!.heading!!, 0.0)
        assertEquals(0.1, anchor.anchor!!.headingAccuracyRad!!, 0.0)
        assertEquals(2L, anchor.clocks.utcMs)
        val first = rows.first { it.type == "position" }
        val placement = rows.last { it.type == "placement" && it.placement!!.frame == "ar:1" }.placement!!
        assertEquals(GRADE_WEAK, placement.grade)
        assertEquals(1.0, placement.scale, 0.0)
        assertNull(placement.yawRad)
        assertNull(placement.bridge)
        assertEquals(-2.0, placement.tx, 1e-6)
        assertEquals(1.0, placement.ty, 1e-6)
        assertTrue(placement.seqs.contains(anchor.seq))
        assertTrue(placement.seqs.contains(first.seq))
        assertEquals(1.0, first.location!!.arcore!!.pose.tx, 0.0)
        assertEquals(2.0, first.location!!.arcore!!.pose.tz, 0.0)
        assertEquals(3.0, first.location!!.steps!!.x, 0.0)
        assertEquals(4.0, first.location!!.steps!!.y, 0.0)
        assertFalse(recorder.positionLost())
        val drawn = drawLevel(rows, level, MapQuery(ShowMode.NONE))
        assertTrue(drawn.samples.isNotEmpty())
        assertTrue(drawn.samples.all { !it.dashed })
        val start = drawn.samples.first { it.seq == first.seq }
        assertEquals(0.0, start.x, 1e-6)
        assertEquals(0.0, start.y, 1e-6)
        val later = drawn.samples.first { it.seq != first.seq }
        assertEquals(4.0, later.x, 1e-6)
        assertEquals(-3.0, later.y, 1e-6)
        assertTrue(rows.all { it.toJson().getInt("v") == 1 })
        recorder.addAnchor(Clocks(5, 5), 2, 0.3, null)
        val second = recorder.recordedLines().last { it.type == "anchor" }
        assertEquals(2, second.anchor!!.generation)
        assertEquals("magnetic", second.anchor!!.source)
        assertEquals(0.3, second.anchor!!.heading!!, 0.0)
    }

    @Test
    fun aLaterGpsFixRefitsTheOpeningStretch() {
        val root = java.nio.file.Files.createTempDirectory("stretch-open-gps").toFile()
        val recorder = WalkRecorder(DirectoryRuns(File(root, "runs")), LevelCatalog(File(root, "levels.json")), "d")
        val level = recorder.createLevel(null)
        recorder.start(level, RunInfo(stepDriftM = 10.0, moveNoticeM = 2.0), Clocks(1, 1))
        recorder.addAnchor(Clocks(2, 2), 1, 0.0, null)
        recorder.addPosition(
            Clocks(3, 3),
            LocationSnapshot(
                arcore = ArFix("TRACKING", 1, ArPose(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0)),
                heading = 0.0,
            ),
        )
        assertEquals(GRADE_WEAK, recorder.recordedLines().last { it.type == "placement" }.placement!!.grade)
        assertNull(recorder.takeMapShift())
        recorder.addPosition(
            Clocks(4, 4),
            LocationSnapshot(
                arcore = ArFix("TRACKING", 1, ArPose(5.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0)),
                gps = Fix(37.0, -122.0, accuracyM = 3.0, timeMs = 4L),
                heading = 0.0,
            ),
        )
        val shift = recorder.takeMapShift()
        assertTrue(shift != null)
        assertTrue(shift!!.meters > 2.0)
        val placed = recorder.recordedLines().last { it.type == "placement" && it.placement!!.frame == "ar:1" }.placement!!
        assertEquals(GRADE_STRONG, placed.grade)
        assertNull(placed.bridge)
        val raw = recorder.recordedLines().last { it.type == "position" }
        assertEquals(5.0, raw.location!!.arcore!!.pose.tx, 0.0)
        assertFalse(recorder.positionLost())
        assertEquals(level, raw.level)
    }

    @Test
    fun openingStepsStretchIsIdentityWeakAndSolid() {
        val lines = listOf(
            line(
                1,
                "position",
                location = LocationSnapshot(
                    steps = StepSample(1L, 0.0, 0.75, 1.0, 2.0),
                    goodSource = "steps",
                ),
            ),
        )
        val placement = solve(lines).single().placement
        assertEquals(GRADE_WEAK, placement.grade)
        assertEquals(0.0, placement.tx, 0.0)
        assertEquals(0.0, placement.ty, 0.0)
        assertEquals(1.0, placement.scale, 0.0)
        assertNull(placement.bridge)
        assertTrue(placement.seqs.isEmpty())
        assertTrue(lines.none { it.type == "anchor" })
        val drawn = drawLevel(attach(lines), "L", MapQuery(ShowMode.NONE))
        assertFalse(drawn.samples.single().dashed)
        assertEquals(1.0, drawn.samples.single().x, 1e-6)
        assertEquals(2.0, drawn.samples.single().y, 1e-6)
    }

    @Test
    fun aLaterUnlinkedStretchStaysUnplaced() {
        val lines = listOf(
            anchor(1, 1, 0.2),
            pose(2, 1, 0.0, 0.0),
            anchor(3, 2, 0.2),
            pose(4, 2, 3.0, 4.0, drift = 12.0, stepsAt = 1.0 to 1.0),
        )
        val solved = solve(lines)
        val first = solved.single { it.placement.frame == "ar:1" }.placement
        val later = solved.single { it.placement.frame == "ar:2" }.placement
        assertEquals(GRADE_WEAK, first.grade)
        assertNull(first.bridge)
        assertEquals(GRADE_UNPLACED, later.grade)
        assertNull(later.bridge)
        val drawn = drawLevel(attach(lines), "L", MapQuery(ShowMode.NONE))
        assertTrue(drawn.samples.any { it.seq == 2 && !it.dashed })
        assertTrue(drawn.samples.none { it.seq == 4 })
    }

    private fun rttAt(seq: Int, generation: Int, x: Double, z: Double, bssid: String, distance: Double): RecordedLine {
        return pose(seq, generation, x, z).copy(
            type = "rtt",
            rttBssid = bssid,
            rtt = RttFix(status = "success", distanceM = distance, distanceStddevM = 0.2, successes = 1),
        )
    }

    private fun solve(lines: List<RecordedLine>, venue: VenueMap = VenueMap.empty(), field: Double? = null): List<SolvedStretch> {
        return solvePlacements(lines, mapOf("L" to venue, "A" to venue, "B" to venue), PlaceSettings(), field)
    }

    private fun attach(lines: List<RecordedLine>): List<RecordedLine> {
        val solved = solve(lines)
        return lines + solved.map {
            line(20_000 + it.placement.frame.hashCode().and(0xffff), "placement", it.level, it.run, placement = it.placement.copy(version = 1))
        }
    }

    private fun bridgeLines(drift: Double): List<RecordedLine> {
        return listOf(
            anchor(1, 2, 0.0),
            line(
                2,
                "position",
                location = LocationSnapshot(steps = StepSample(1L, 0.0, 0.75, 0.0, 0.0), goodSource = "steps", heading = 0.0),
            ),
            pose(3, 2, 1.0, 2.0, drift = drift, stepsAt = 0.4 to 0.0),
        )
    }

    private fun anchor(seq: Int, generation: Int, heading: Double): RecordedLine {
        return line(seq, "anchor", anchor = NorthAnchor(generation, heading, "magnetic", "magnetic", null))
    }

    private fun pose(
        seq: Int,
        generation: Int,
        x: Double,
        z: Double,
        east: Double? = null,
        north: Double? = null,
        accuracy: Double? = null,
        utc: Long = 1_000L + seq,
        mono: Long = 1_000L + seq,
        raw: Long? = null,
        drift: Double? = 0.0,
        stepsAt: Pair<Double, Double>? = null,
        type: String = "position",
        label: String? = null,
        bssid: String? = null,
    ): RecordedLine {
        val steps = if (raw != null || stepsAt != null) {
            StepSample(raw ?: seq.toLong(), 0.0, 0.75, stepsAt?.first ?: 0.0, stepsAt?.second ?: 0.0)
        } else {
            null
        }
        return line(
            seq,
            type,
            location = LocationSnapshot(
                arcore = ArFix("TRACKING", generation, ArPose(x, 0.0, z, 0.0, 0.0, 0.0, 1.0)),
                goodSource = "arcore",
                heading = 0.0,
                stepDriftM = drift,
                steps = steps,
                gps = if (east != null && accuracy != null) Fix(1.0, 2.0, accuracyM = accuracy, timeMs = utc) else null,
                gpsEastM = east,
                gpsNorthM = north,
            ),
            markLabel = label,
            markBssid = bssid,
            utc = utc,
            mono = mono,
        )
    }

    private fun radio(bssid: String, x: Double, y: Double, radius: Double, estimate: Boolean): VenueRadio {
        return VenueRadio(bssid, emptyList(), emptyList(), x, y, radius, estimate, "survey")
    }

    private fun line(
        seq: Int,
        type: String,
        level: String = "L",
        run: String = "r",
        location: LocationSnapshot? = null,
        anchor: NorthAnchor? = null,
        markLabel: String? = null,
        markBssid: String? = null,
        placement: StretchPlacement? = null,
        utc: Long = 1_000L + seq,
        mono: Long = 1_000L + seq,
    ): RecordedLine {
        return RecordedLine(
            seq = seq,
            type = type,
            device = "d",
            run = run,
            level = level,
            clocks = Clocks(utc, mono),
            location = location,
            anchor = anchor,
            markLabel = markLabel,
            markBssid = markBssid,
            placement = placement,
        )
    }
}
