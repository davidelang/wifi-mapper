package com.davidlang.wifimapper

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

class StretchPlaceTest {
    @Test
    fun oneGpsFixPlacesTheEarlierPartOfAnArcoreStretch() {
        val lines = listOf(
            directionLine(1, 1, 0.0),
            pose(2, 1, 0.0, 0.0),
            pose(3, 1, 1.0, -2.0, east = 10.0, north = 20.0, accuracy = 3.0),
        )
        val placement = solve(lines).single { it.placement.frame == "ar:1" }.placement
        assertEquals(GRADE_STRONG, placement.grade)
        assertEquals(1.0, placement.scale, 1e-6)
        assertNull(placement.yawRad)
        assertEquals(9.0, placement.tx, 1e-6)
        assertEquals(18.0, placement.ty, 1e-6)
        val attached = attach(lines)
        val index = placementIndexOf(attached)
        val early = drawPlace(lines[1], index)!!
        val fix = drawPlace(lines[2], index)!!
        assertEquals(9.0, early.x, 1e-6)
        assertEquals(18.0, early.y, 1e-6)
        assertEquals(10.0, fix.x, 1e-6)
        assertEquals(20.0, fix.y, 1e-6)
        assertFalse(early.dashed)
        assertFalse(fix.dashed)
        assertTrue(drawLevel(attached, "L", MapQuery(ShowMode.NONE)).samples.isEmpty())
        assertEquals(0.0, lines[1].location!!.arcore!!.pose.tx, 0.0)
        assertEquals(1, lines[1].toJson().getInt("v"))
        val phone = placedPhone(0.0, 0.0, "ar:1", "r", "L", index)
        assertEquals(early.x, phone!!.first, 1e-6)
        assertEquals(early.y, phone.second, 1e-6)
        val raw = placedPhone(0.0, 0.0, "ar:1", "r", "L", null)
        assertEquals(0.0, raw!!.first, 0.0)
        assertEquals(0.0, raw.second, 0.0)
        val lost = placementIndexFrom(
            emptyList(),
            mapOf(StretchRef("r", "L", "ar:1") to StretchPlacement(1, "ar:1", GRADE_UNPLACED, 10.0, 0.0, 1.0)),
        )
        assertNull(placedPhone(1.0, 2.0, "ar:1", "r", "L", lost))
        val steps = placementIndexFrom(
            emptyList(),
            mapOf(StretchRef("r", "L", "steps") to StretchPlacement(1, "steps", GRADE_STRONG, 4.0, 5.0, 1.0, yawRad = 0.0)),
        )
        val moved = placedPhone(1.0, 2.0, "steps", "r", "L", steps)
        assertEquals(5.0, moved!!.first, 1e-6)
        assertEquals(7.0, moved.second, 1e-6)
        assertEquals("ar:3", livePoseFrame(1.0, 3.0))
        assertEquals("steps", livePoseFrame(2.0, 0.0))
        assertEquals("venue", livePoseFrame(3.0, 0.0))
        assertNull(livePoseFrame(0.0, 0.0))
        val venuePhone = placedPhone(8.0, 9.0, "venue", "r", "L", steps)
        assertEquals(8.0, venuePhone!!.first, 0.0)
        assertEquals(9.0, venuePhone.second, 0.0)
    }

    @Test
    fun differentialFixIsEligibleForPlacement() {
        val fix = pose(3, 1, 1.0, -2.0, east = 10.0, north = 20.0, accuracy = 3.0, type = "gps")
        val gps = fix.location!!.gps!!.copy(source = "differential")
        val lines = listOf(
            directionLine(1, 1, 0.0),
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
    fun aDetachedGpsFixAnchorsThePoseThatWasCurrent() {
        val onSteps = listOf(
            stepAt(1, 0.0, 0.0, 0.0, 0L, east = 0.0, north = 0.0).atClock(1_000_000L),
            stepAt(2, 12.0, 0.0, 0.0, 16L, east = 12.0, north = 0.0).atClock(3_000_000L),
        )
        val splitSteps = listOf(
            stepsOnly(1, 0.0, 0.0, 1_000_000L),
            gpsOnly(2, 0.0, 0.0, 2.0, 1_000_000L),
            stepsOnly(3, 12.0, 0.0, 3_000_000L),
            gpsOnly(4, 12.0, 0.0, 2.0, 3_000_000L),
        )
        val wantSteps = solve(onSteps).single().placement
        val gotSteps = solve(splitSteps).single { it.placement.frame == "steps" }.placement
        assertEquals(wantSteps.grade, gotSteps.grade)
        assertEquals(wantSteps.tx, gotSteps.tx, 1e-6)
        assertEquals(wantSteps.ty, gotSteps.ty, 1e-6)
        assertEquals(wantSteps.scale, gotSteps.scale, 1e-6)
        assertTrue(gotSteps.seqs.containsAll(listOf(2, 4)))
        val onAr = listOf(
            directionLine(1, 1, 0.0),
            pose(2, 1, 0.0, 0.0, east = 0.0, north = 0.0, accuracy = 3.0, utc = 2_000_000L, mono = 2_000_000L),
            pose(3, 1, 10.0, 0.0, east = 10.0, north = 0.0, accuracy = 3.0, utc = 4_000_000L, mono = 4_000_000L),
        )
        val splitAr = listOf(
            directionLine(1, 1, 0.0),
            pose(2, 1, 0.0, 0.0, utc = 2_000_000L, mono = 2_000_000L),
            stepsOnly(3, 1.0, 0.0, 2_000_000L),
            gpsOnly(4, 0.0, 0.0, 3.0, 2_000_000L),
            pose(5, 1, 10.0, 0.0, utc = 4_000_000L, mono = 4_000_000L),
            stepsOnly(6, 11.0, 0.0, 4_000_000L),
            gpsOnly(7, 10.0, 0.0, 3.0, 4_000_000L),
        )
        val wantAr = solve(onAr).single().placement
        val solvedAr = solve(splitAr)
        val gotAr = solvedAr.single { it.placement.frame == "ar:1" }.placement
        assertEquals(wantAr.grade, gotAr.grade)
        assertEquals(wantAr.tx, gotAr.tx, 1e-6)
        assertEquals(wantAr.ty, gotAr.ty, 1e-6)
        assertEquals(wantAr.scale, gotAr.scale, 1e-6)
        assertTrue(gotAr.seqs.containsAll(listOf(4, 7)))
        val steps = solvedAr.single { it.placement.frame == "steps" }.placement
        assertFalse(steps.seqs.contains(4))
        assertFalse(steps.seqs.contains(7))
    }

    @Test
    fun aGpsFixWithNoNearbyPoseStaysOnTheGpsStretch() {
        val lines = listOf(
            stepsOnly(1, 0.0, 0.0, 1_000_000L),
            gpsOnly(2, 0.0, 0.0, 3.0, 1_000_000L + 5_000_000L),
            gpsOnly(3, 10.0, 0.0, 3.0, 1_000_000L + 8_000_000L),
        )
        val gps = solve(lines).single { it.placement.frame == "gps" }.placement
        assertTrue(gps.seqs.containsAll(listOf(2, 3)))
        val steps = solve(lines).single { it.placement.frame == "steps" }.placement
        assertFalse(steps.seqs.contains(2))
        assertFalse(steps.seqs.contains(3))
    }

    @Test
    fun differentialTakenWhileStoppedJoinsTheStop() {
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
        assertEquals(3, placement.fixCount)
        assertNull(placement.movingCount)
        assertTrue(placement.seqs.contains(3))
        assertEquals("differential", placement.stopSource)
    }

    @Test
    fun aStopKeepsTheDifferentialWorldAndLeavesAMovingFixOut() {
        fun phone(seq: Int, clock: Long): RecordedLine {
            return pose(seq, 1, 0.0, 0.0, east = 0.0, north = 0.0, accuracy = 8.0, utc = clock, mono = clock)
        }
        fun diffAt(seq: Int, time: Long, east: Double, north: Double, utc: Long = time): RecordedLine {
            val row = pose(seq, 1, 0.0, 0.0, east = east, north = north, accuracy = 1.0, utc = utc, mono = utc, type = "gps")
            val gps = row.location!!.gps!!.copy(source = "differential", timeMs = time)
            return row.copy(location = row.location!!.copy(gps = gps))
        }
        val paired = (0 until 3).flatMap { i ->
            val clock = 10_000L + i * 1_000L
            listOf(phone(2 + i * 2, clock), diffAt(3 + i * 2, clock, 4.0, 1.0, utc = clock + 10))
        }
        val base = listOf(directionLine(1, 1, 0.0)) + paired
        val placed = solve(base).single().placement
        assertEquals(3, placed.fixCount)
        assertEquals(4.0, placed.tx, 1e-6)
        assertEquals(1.0, placed.ty, 1e-6)
        assertNull(placed.movingCount)
        assertTrue(placed.seqs.containsAll(listOf(2, 3, 4, 5, 6, 7)))
        val inside = solve(base + diffAt(30, 10_500L, 20.0, 0.0)).single().placement
        assertEquals(4, inside.fixCount)
        assertNull(inside.movingCount)
        assertTrue(inside.seqs.contains(30))
        val near = solve(base + diffAt(31, 20_000L, 5.0, 1.0)).single().placement
        assertEquals(3, near.fixCount)
        assertEquals(1, near.movingCount)
        assertTrue(near.seqs.contains(31))
        val far = solve(base + diffAt(32, 20_000L, 40.0, 0.0)).single().placement
        assertEquals(3, far.fixCount)
        assertEquals(1, far.movingCount)
    }

    @Test
    fun wildScaleStaysUndrawn() {
        val lines = listOf(
            directionLine(1, 1, 0.0),
            pose(2, 1, 0.0, 0.0, east = 0.0, north = 0.0, accuracy = 1.0),
            pose(3, 1, 4.0, 0.0, east = 8.0, north = 0.0, accuracy = 1.0),
        )
        val placement = solve(lines).single().placement
        assertEquals(GRADE_STRONG, placement.grade)
        assertEquals(1.0, placement.scale, 1e-6)
        assertEquals(2.0, placement.rejectedScale!!, 1e-6)
        assertNull(placement.yawRad)
        assertTrue(placement.residualM != null && placement.residualM!! > 1.0)
        assertTrue(placement.rejected.none { it.reason == REJECT_RESIDUAL })
        val attached = attach(lines)
        val drawn = drawPlace(lines[2], placementIndexOf(attached))!!
        assertEquals(6.0, drawn.x, 1e-6)
        assertFalse(drawn.dashed)
        assertTrue(drawLevel(attached, "L", MapQuery(ShowMode.NONE)).samples.isEmpty())
    }

    @Test
    fun twoConstraintsInsideTheResidualLimitStaySolid() {
        val lines = listOf(
            directionLine(1, 1, 0.0),
            pose(2, 1, 0.0, 0.0, east = 0.0, north = 0.0, accuracy = 1.0, utc = 1_000L, mono = 1_000L),
            pose(3, 1, 4.0, 0.0, east = 4.0, north = 0.0, accuracy = 1.0, utc = 2_000L, mono = 2_000L),
        )
        val placement = solve(lines).single().placement
        assertEquals(GRADE_SOLID, placement.grade)
        assertTrue(placement.residualM != null && placement.residualM!! <= 1.0)
        assertTrue(placement.rejected.none { it.reason == REJECT_RESIDUAL })
        assertEquals(listOf(2, 3), placement.seqs)
    }

    @Test
    fun aResidualPastTheWeakLimitDropsTheWorstConstraint() {
        val lines = listOf(
            directionLine(1, 1, 0.0),
            pose(2, 1, 0.0, 0.0, east = 0.0, north = 0.0, accuracy = 1.0, utc = 1_000L, mono = 1_000L),
            pose(3, 1, 10.0, 0.0, east = 10.0, north = 0.0, accuracy = 1.0, utc = 2_000L, mono = 2_000L),
            pose(4, 1, 5.0, 0.0, east = 80.0, north = 0.0, accuracy = 1.0, utc = 3_000L, mono = 3_000L),
        )
        val placement = solve(lines).single().placement
        assertEquals(GRADE_SOLID, placement.grade)
        assertFalse(placement.seqs.contains(4))
        assertTrue(placement.residualM != null && placement.residualM!! <= 1.0)
        val rejected = placement.rejected.single { it.seq == 4 }
        assertNull(rejected.reason)
        assertTrue(rejected.residualM > WalkConstants.RESIDUAL_WEAK_M)
        val attached = attach(lines)
        val index = placementIndexOf(attached)
        assertEquals(10.0, drawPlace(lines[2], index)!!.x, 1e-6)
        assertEquals(5.0, drawPlace(lines[3], index)!!.x, 1e-6)
        assertTrue(drawLevel(attached, "L", MapQuery(ShowMode.NONE)).samples.isEmpty())
    }

    @Test
    fun aBundledConstraintPastTheWeakLimitIsLeftOutOfTheDrawnFit() {
        val bundled = (4..9).toList()
        val lines = listOf(
            directionLine(1, 1, 0.0),
            pose(2, 1, 0.0, 0.0, east = 0.0, north = 0.0, accuracy = 1.0, utc = 1_000L, mono = 1_000L),
            pose(3, 1, 10.0, 0.0, east = 10.0, north = 0.0, accuracy = 1.0, utc = 2_000L, mono = 2_000L),
        ) + bundled.map { seq ->
            pose(seq, 1, 5.0, 0.0, east = 80.0, north = 0.0, accuracy = 1.0, utc = 3_000L + seq, mono = 3_000L + seq)
        }
        val placement = solve(lines).single().placement
        assertEquals(GRADE_SOLID, placement.grade)
        assertEquals(listOf(2, 3), placement.seqs)
        assertEquals(0.0, placement.tx, 1e-6)
        assertEquals(0.0, placement.ty, 1e-6)
        val rejected = placement.rejected.filter { it.reason == null }
        assertEquals(bundled, rejected.map { it.seq }.sorted())
        assertTrue(rejected.all { it.residualM > WalkConstants.RESIDUAL_WEAK_M })
        val attached = attach(lines)
        val index = placementIndexOf(attached)
        assertEquals(10.0, drawPlace(lines[2], index)!!.x, 1e-6)
        assertEquals(5.0, drawPlace(lines.first { it.seq == 5 }, index)!!.x, 1e-6)
        assertTrue(drawLevel(attached, "L", MapQuery(ShowMode.NONE)).samples.isEmpty())
    }

    @Test
    fun aLowerResidualGradeKeepsTheDrawnPlacementUntilAFitIsInsideTheLimit() {
        val root = TestTemp.create("stretch-residual")
        lateinit var recorder: WalkRecorder
        try {
        recorder = WalkRecorder(DirectoryRuns(File(root, "runs")), LevelCatalog(File(root, "levels.json")), "d")
        val level = recorder.createLevel(null)
        recorder.start(level, RunInfo(stepDriftM = 10.0, moveNoticeM = 2.0), Clocks(1, 1))
        recorder.addNorthAlignment(Clocks(2, 2), 1, 0.0, null)
        val radius = 6_378_137.0
        fun at(clock: Long, x: Double, east: Double, accuracy: Double) {
            val lat = 37.0
            val lon = -122.0 + Math.toDegrees(east / (radius * cos(Math.toRadians(lat))))
            recorder.addPosition(
                Clocks(clock, clock),
                LocationSnapshot(
                    arcore = ArFix("TRACKING", 1, ArPose(x, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0)),
                    gps = Fix(lat, lon, accuracyM = accuracy, timeMs = clock),
                    heading = 0.0,
                ),
            )
        }
        at(3, 0.0, 0.0, 5.0)
        recorder.joinPlacement()
        val run = recorder.openRunId!!
        val first = recorder.liveWalk().drawn.getValue(StretchRef(run, level, "ar:1"))
        assertEquals(GRADE_STRONG, first.grade)
        assertNull(recorder.takeUnusedFixM())
        at(4, 2.0, 18.0, 5.0)
        recorder.joinPlacement()
        val held = recorder.liveWalk().drawn.getValue(StretchRef(run, level, "ar:1"))
        assertEquals(GRADE_STRONG, held.grade)
        assertNull(recorder.takeUnusedFixM())
        val kept = recorder.liveWalk().drawn.values.first { it.frame == "ar:1" }
        assertEquals(GRADE_STRONG, kept.grade)
        for (i in 0 until 260) {
            val along = 40.0 + i * 20.0
            at(100L + i, along, along, 5.0)
        }
        recorder.joinPlacement()
        val raised = recorder.liveWalk().drawn.getValue(StretchRef(run, level, "ar:1"))
        assertEquals(GRADE_SOLID, raised.grade)
        assertTrue((raised.movingCount ?: 0) > 2)
        recorder.close()
        } finally {
            if (::recorder.isInitialized) recorder.close()
            root.deleteRecursively()
        }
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
        val bridgedRows = attach(bridgeLines(1.0))
        val bridgedIndex = placementIndexOf(bridgedRows)
        val stepSample = drawPlace(bridgedRows.first { it.seq == 2 }, bridgedIndex)!!
        val arSample = drawPlace(bridgedRows.first { it.seq == 3 }, bridgedIndex)!!
        assertFalse(stepSample.dashed)
        assertTrue(arSample.dashed)
        assertEquals(0.4, arSample.x, 1e-6)
        assertEquals(0.0, arSample.y, 1e-6)
        assertTrue(drawLevel(bridgedRows, "L", MapQuery(ShowMode.NONE)).samples.isEmpty())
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
    fun declinationDoesNotTurnTheCompassOffset() {
        val east = 10.0 * cos(Math.toRadians(25.0))
        val north = 10.0 * sin(Math.toRadians(25.0))
        fun rows(declination: Double?): List<RecordedLine> {
            fun at(seq: Int, x: Double, e: Double, n: Double): RecordedLine {
                val row = pose(seq, 1, x, 0.0, east = e, north = n, accuracy = 3.0)
                if (declination == null) return row
                return row.copy(location = row.location!!.copy(declinationDeg = declination))
            }
            return listOf(directionLine(1, 1, 0.0), at(2, 0.0, 0.0, 0.0), at(3, 10.0, east, north))
        }
        val magnetic = solve(rows(null)).single().placement
        val turned = solve(rows(9.5)).single().placement
        assertNull(magnetic.compassRejected)
        assertEquals(GRADE_SOLID, turned.grade)
        assertNull(turned.compassRejected)
        val yaw = anchorYawRadians(rows(9.5), "r", "L", "ar:1")
        assertEquals(0.0, yaw!!, 1e-9)
        assertEquals(0.0, anchorYawRadians(rows(null), "r", "L", "ar:1")!!, 0.0)
        val missing = rows(Double.NaN)
        assertEquals(0.0, anchorYawRadians(missing, "r", "L", "ar:1")!!, 0.0)
    }

    @Test
    fun declinationDoesNotTurnTheDrawnFrame() {
        fun rows(declination: Double?): List<RecordedLine> {
            val row = pose(2, 1, 1.0, 0.0)
            val located = if (declination == null) row else row.copy(location = row.location!!.copy(declinationDeg = declination))
            return listOf(directionLine(1, 1, 0.0), located)
        }
        val accepted = StretchPlacement(1, "ar:1", GRADE_SOLID, 0.0, 0.0, 1.0)
        fun drawn(declination: Double?): Placed {
            val lines = rows(declination)
            val index = placementIndexFrom(lines, mapOf(StretchRef("r", "L", "ar:1") to accepted))
            val fromFile = placementIndexOf(lines + line(3, "placement", placement = accepted))!!
            val liveBook = PlaceBook()
            liveBook.note(lines)
            liveBook.drawn[StretchRef("r", "L", "ar:1")] = accepted
            val a = drawPlace(lines[1], index)!!
            val b = drawPlace(lines[1], fromFile)!!
            val c = drawPlace(lines[1], liveBook.placementIndex())!!
            assertEquals(a.x, b.x, 1e-9)
            assertEquals(a.y, b.y, 1e-9)
            assertEquals(a.x, c.x, 1e-9)
            assertEquals(a.y, c.y, 1e-9)
            return a
        }
        val magnetic = drawn(null)
        assertEquals(1.0, magnetic.x, 1e-9)
        assertEquals(0.0, magnetic.y, 1e-9)
        val turned = drawn(90.0)
        assertEquals(1.0, turned.x, 1e-6)
        assertEquals(0.0, turned.y, 1e-6)
        val nan = drawn(Double.NaN)
        assertEquals(1.0, nan.x, 1e-9)
        assertEquals(0.0, nan.y, 1e-9)
        val replaced = accepted.copy(yawRad = 0.0, compassRejected = true)
        val kept = drawPlace(rows(90.0)[1], placementIndexFrom(rows(90.0), mapOf(StretchRef("r", "L", "ar:1") to replaced)))!!
        assertEquals(1.0, kept.x, 1e-9)
        assertEquals(0.0, kept.y, 1e-9)
    }

    @Test
    fun aRejectedCompassDoesNotTakeTheFastGrade() {
        val book = PlaceBook()
        val key = StretchRef("r", "L", "ar:1")
        val id = "r\u001fL\u001far:1"
        try {
            book.note(listOf(directionLine(1, 1, 0.0), pose(2, 1, 1.0, 0.0)))
            val capped = StretchPlacement(
                version = 1,
                frame = "ar:1",
                grade = GRADE_STRONG,
                tx = 0.0,
                ty = 0.0,
                scale = 1.0,
                yawRad = -PI / 2.0,
                compassRejected = true,
                rejectReason = "two_directions",
            )
            book.drawn[key] = capped
            book.closed[key] = capped
            val points = doubleArrayOf(
                0.0, 0.0, 0.0, 0.0, 3.0, 2.0, 1000.0,
                10.0, 0.0, 10.0, 0.0, 3.0, 3.0, 2000.0,
            )
            assertEquals(1, com.davidlang.walkformat.Engine.fastSeed(id, points, 2, doubleArrayOf(3.0, 3.0, 1.5, 0.9, 1.1, 20.0), 0.0, 0))
            assertEquals(1, com.davidlang.walkformat.Engine.fastHas(id))
            val batch = listOf(pose(4, 1, 12.0, 0.0))
            assertFalse(book.canFast(batch, emptyMap()))
            book.drawn[key] = capped.copy(compassRejected = null)
            assertTrue(book.canFast(batch, emptyMap()))
            book.drawn[key] = capped
            var solved = false
            book.fileSolve = { _, _, _, _, _, _ ->
                solved = true
                TouchedPlacements(hashMapOf(key to capped), hashMapOf(key to capped))
            }
            val touched = book.fast(batch, PlaceSettings())
            assertTrue(solved)
            assertEquals(GRADE_STRONG, touched.drawn[key]!!.grade)
            assertEquals(true, touched.drawn[key]!!.compassRejected)
            assertEquals(-PI / 2.0, touched.drawn[key]!!.yawRad!!, 1e-9)
        } finally {
            com.davidlang.walkformat.Engine.fastClear()
        }
    }

    @Test
    fun stepsScaleOutsideTheGateIsNotSolid() {
        fun at(seq: Int, x: Double, east: Double): RecordedLine {
            return line(
                seq,
                "position",
                location = LocationSnapshot(
                    steps = StepSample(seq.toLong(), 0.0, 0.75, x, 0.0),
                    goodSource = "steps",
                    gps = Fix(1.0, 2.0, accuracyM = 1.0, timeMs = 1_000L + seq),
                    gpsEastM = east,
                    gpsNorthM = 0.0,
                ),
            )
        }
        val placement = solve(listOf(at(1, 0.0, 0.0), at(2, 20.0, 5.2))).single().placement
        assertEquals("steps", placement.frame)
        assertNotEquals(GRADE_SOLID, placement.grade)
        assertEquals(1.0, placement.scale, 1e-6)
        assertEquals(0.26, placement.rejectedScale!!, 1e-6)
    }

    @Test
    fun compassIsRejectedWhenTwoOtherDirectionsAgree() {
        val lines = listOf(
            directionLine(1, 1, 0.0),
            atMeters(pose(2, 1, 0.0, 0.0, east = 0.0, north = 0.0, accuracy = 3.0), 0.0, 0.0),
            atMeters(pose(3, 1, 0.0, -10.0, east = 10.0, north = 0.0, accuracy = 3.0), 10.0, 0.0),
            pose(4, 1, 1.0, 0.0, type = "mark", bssid = "aa:aa:aa:aa:aa:01"),
            pose(5, 1, 1.0, -4.0, type = "mark", bssid = "bb:bb:bb:bb:bb:02"),
        )
        val venue = VenueMap(
            emptyList(),
            listOf(
                radio("aa:aa:aa:aa:aa:01", 0.0, -1.0, 2.0, false),
                radio("bb:bb:bb:bb:bb:02", 4.0, -1.0, 2.0, false),
            ),
            listOf(originTie()),
            listOf(VenueBle("cc:cc:cc:cc:cc:03")),
        )
        val placement = solve(lines, venue).single().placement
        assertNull(placement.compassRejected)
        assertNull(placement.rejectReason)
        assertEquals(GRADE_SOLID, placement.grade)
        assertTrue(placement.yawRad != null && placement.yawRad!!.isFinite())
        assertEquals(1.0, placement.scale, 1e-6)
    }

    @Test
    fun undecidedConflictKeepsTheLowerGradeAndOmitsYaw() {
        val lines = listOf(
            directionLine(1, 1, 0.0),
            pose(2, 1, 0.0, 0.0, east = 0.0, north = 0.0, accuracy = 3.0),
            pose(3, 1, 0.0, -10.0, east = 10.0, north = 0.0, accuracy = 3.0),
        )
        val placement = solve(lines).single().placement
        assertNull(placement.compassRejected)
        assertNull(placement.rejectReason)
        assertTrue(placement.yawRad != null && placement.yawRad!!.isFinite())
        val badAnchor = directionLine(1, 1, 0.0, fieldUt = 10.0)
        val badField = solve(listOf(badAnchor, pose(2, 1, 0.0, 0.0, east = 1.0, north = 2.0, accuracy = 3.0)))
            .single().placement
        assertNull(badField.compassRejected)
        assertEquals(10.0, badField.fieldUt!!, 0.0)
        assertEquals(GRADE_STRONG, badField.grade)
    }

    @Test
    fun threeFixesOnOneLineDoNotRejectTheCompass() {
        val lines = listOf(
            directionLine(1, 1, 0.0),
            gpsAlong(2, 0.0),
            gpsAlong(3, 10.0),
            gpsAlong(4, 20.0),
        )
        val placement = solve(lines, settings = PlaceSettings(gpsPairFactor = 0.5)).single().placement
        assertNull(placement.compassRejected)
        assertNull(placement.rejectReason)
        assertTrue(placement.yawRad != null && placement.yawRad!!.isFinite())
    }

    @Test
    fun oneStrongPairStillRejectsTheCompass() {
        val lines = listOf(
            directionLine(1, 1, 0.0),
            gpsAlong(2, 0.0, accuracy = 3.0),
            gpsAlong(3, 20.0, accuracy = 3.0),
        )
        val placement = solve(lines).single().placement
        assertNull(placement.compassRejected)
        assertNull(placement.rejectReason)
        assertTrue(placement.yawRad != null && placement.yawRad!!.isFinite())
    }

    @Test
    fun aStretchWithNoFieldIsNotPenalizedByAnotherStretch() {
        val lines = listOf(
            directionLine(1, 1, 0.0, fieldUt = 5.0),
            gpsAlong(2, 0.0, accuracy = 3.0),
            gpsAlong(3, 10.0, accuracy = 3.0),
            directionLine(4, 2, 0.0),
            gpsAlong(5, 0.0, generation = 2, accuracy = 3.0),
            gpsAlong(6, 10.0, generation = 2, accuracy = 3.0),
        )
        val solved = solve(lines)
        val bad = solved.single { it.placement.frame == "ar:1" }.placement
        val clean = solved.single { it.placement.frame == "ar:2" }.placement
        assertNull(bad.compassRejected)
        assertNull(bad.rejectReason)
        assertEquals(5.0, bad.fieldUt!!, 0.0)
        assertNull(clean.compassRejected)
        assertNull(clean.rejectReason)
        assertNull(clean.fieldUt)
        assertTrue(clean.yawRad != null && clean.yawRad!!.isFinite())
    }

    @Test
    fun aLaterFieldDoesNotRewriteAnEarlierStretch() {
        val root = TestTemp.create("stretch-field")
        lateinit var recorder: WalkRecorder
        try {
        recorder = WalkRecorder(DirectoryRuns(File(root, "runs")), LevelCatalog(File(root, "levels.json")), "d")
        val level = recorder.createLevel(null)
        recorder.start(level, RunInfo(stepDriftM = 10.0, moveNoticeM = 2.0), Clocks(1, 1))
        recorder.noteHeading(0.0)
        recorder.noteHeading(0.02)
        recorder.noteFieldUt(40.0)
        recorder.addNorthAlignment(Clocks(2, 2), 1, 0.0, null)
        val stored = recorder.recordedLines().first { it.type == "segment" }.segmentEntries!![1]
        assertEquals(40.0, stored.fieldUt!!, 0.0)
        assertTrue(stored.headingSpread != null && stored.headingSpread!! > 0.0)
        atField(recorder, 3, 0.0)
        atField(recorder, 4, 10.0)
        recorder.joinPlacement()
        val placed = recorder.liveWalk().drawn.values.first { it.frame == "ar:1" }
        assertNull(placed.compassRejected)
        assertTrue(placed.yawRad != null && placed.yawRad!!.isFinite())
        assertEquals(40.0, placed.fieldUt!!, 0.0)
        recorder.noteFieldUt(5.0)
        recorder.addPosition(
            Clocks(5, 5),
            LocationSnapshot(
                arcore = ArFix("TRACKING", 1, ArPose(10.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0)),
                heading = 1.0,
            ),
        )
        recorder.joinPlacement()
        val still = recorder.recordedLines().first { it.type == "segment" }.segmentEntries!![1]
        assertEquals(40.0, still.fieldUt!!, 0.0)
        assertEquals(stored.headingSpread!!, still.headingSpread!!, 0.0)
        val after = recorder.liveWalk().drawn.getValue(StretchRef(recorder.openRunId!!, level, "ar:1"))
        assertEquals(placed.grade, after.grade)
        assertEquals(placed.yawRad, after.yawRad)
        assertEquals(40.0, after.fieldUt!!, 0.0)
        assertNull(after.compassRejected)
        val written = recorder.liveWalk().drawn.values.first { it.frame == "ar:1" }
        assertEquals(placed.grade, written.grade)
        assertEquals(placed.yawRad, written.yawRad)
        assertEquals(40.0, written.fieldUt!!, 0.0)
        recorder.close()
        } finally {
            if (::recorder.isInitialized) recorder.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun surveyedBssidIsAConstraintOnlyThroughAGpsTie() {
        val mark = pose(2, 1, 1.0, -2.0, type = "mark", bssid = "aa:aa:aa:aa:aa:01")
        val lines = listOf(directionLine(1, 1, 0.0), mark)
        val untied = solve(lines, VenueMap(emptyList(), listOf(radio("aa:aa:aa:aa:aa:01", 8.0, 9.0, 1.0, false)), emptyList()))
            .single().placement
        assertEquals(GRADE_STRONG, untied.grade)
        assertEquals(INTO_VENUE, untied.into)
        assertTrue(untied.rejected.isEmpty())
        assertEquals(7.0, untied.tx, 1e-6)
        assertEquals(7.0, untied.ty, 1e-6)
        assertTrue(untied.seqs.contains(2))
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
        val tiedMark = atMeters(
            pose(3, 1, 1.0, 2.0, type = "mark", bssid = "aa:aa:aa:aa:aa:01"),
            0.0,
            0.0,
        )
        val tiedFix = atMeters(
            pose(4, 1, 1.0, 2.0, east = 0.0, north = 0.0, accuracy = 3.0),
            0.0,
            0.0,
        )
        val tied = solve(
            listOf(directionLine(1, 1, 0.0), tiedMark, tiedFix),
            VenueMap(
                emptyList(),
                listOf(radio("aa:aa:aa:aa:aa:01", 8.0, 9.0, 1.0, false)),
                listOf(VenueGps(1L, 37.0, -122.0, 3.0, 8.0, 9.0)),
            ),
        ).single().placement
        assertEquals(INTO_VENUE, tied.into)
        assertTrue(tied.seqs.contains(3))
        assertTrue(tied.seqs.contains(4))
        assertTrue(tied.residualM != null && tied.residualM!! < 1.0)
    }

    @Test
    fun surveyedNfcAndQrAnchorsPlaceStretchesInVenue() {
        val nfcAnchor = VenueAnchor(
            id = "anc_nfc",
            name = "Tag 1",
            mapId = "",
            x = 8.0,
            y = 9.0,
            radiusM = 0.5,
            kind = "surveyed",
            nfc = "04:a1:2b:3c",
            qr = "",
            placed = true,
            estimate = false,
        )
        val markNfc = pose(2, 1, 1.0, -2.0, type = "mark").copy(
            markSource = "nfc",
            nfcUid = "04:a1:2b:3c",
            markLabel = "some-tag",
        )
        val linesNfc = listOf(directionLine(1, 1, 0.0), markNfc)
        val venueNfc = VenueMap.empty().copy(anchors = listOf(nfcAnchor))
        val solvedNfc = solve(linesNfc, venueNfc).single().placement
        assertEquals(GRADE_STRONG, solvedNfc.grade)
        assertEquals(INTO_VENUE, solvedNfc.into)
        assertEquals(7.0, solvedNfc.tx, 1e-6)
        assertEquals(7.0, solvedNfc.ty, 1e-6)

        val qrAnchor = VenueAnchor(
            id = "anc_qr",
            name = "QR Point",
            mapId = "",
            x = 18.0,
            y = 19.0,
            radiusM = 0.5,
            kind = "surveyed",
            nfc = "",
            qr = "room-qr-99",
            placed = true,
            estimate = false,
        )
        val markQr = pose(2, 1, 1.0, -2.0, type = "mark").copy(
            markSource = "qr",
            markLabel = "room-qr-99",
        )
        val linesQr = listOf(directionLine(1, 1, 0.0), markQr)
        val venueQr = VenueMap.empty().copy(anchors = listOf(qrAnchor))
        val solvedQr = solve(linesQr, venueQr).single().placement
        assertEquals(GRADE_STRONG, solvedQr.grade)
        assertEquals(INTO_VENUE, solvedQr.into)
        assertEquals(17.0, solvedQr.tx, 1e-6)
        assertEquals(17.0, solvedQr.ty, 1e-6)

        val otherFloorAnchor = nfcAnchor.copy(mapId = "other_level")
        val solvedOther = solve(linesNfc, VenueMap.empty().copy(anchors = listOf(otherFloorAnchor))).single().placement
        assertEquals(GRADE_WEAK, solvedOther.grade)
        assertTrue(solvedOther.rejected.any { it.reason == REJECT_UNKNOWN_FLOOR })

        val zeroAnchor = nfcAnchor.copy(x = 0.0, y = 0.0)
        val solvedZero = solve(linesNfc, VenueMap.empty().copy(anchors = listOf(zeroAnchor))).single().placement
        assertEquals(GRADE_WEAK, solvedZero.grade)
        assertTrue(solvedZero.rejected.any { it.reason == REJECT_ZERO })
    }

    @Test
    fun aStopAveragesFixesAndKeepsTheRawSamples() {
        val lines = listOf(
            directionLine(1, 1, 0.0),
            pose(2, 1, 1.0, 2.0, east = 0.0, north = 0.0, accuracy = 4.0, utc = 1_000L, mono = 1_000L, raw = 5L),
            pose(3, 1, 1.1, 2.0, east = 1.0, north = 0.0, accuracy = 6.0, utc = 2_500L, mono = 2_000L, raw = 5L),
        )
        val placement = solve(lines).single().placement
        assertEquals(2, placement.fixCount)
        assertEquals(1_500L, placement.spanMs)
        assertEquals(0.6923076923076923, placement.spreadM!!, 1e-6)
        assertEquals(4.3930591928819895, placement.accuracyM!!, 1e-6)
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
        val rows = checkNotNull(combineRecords(
            listOf(
                CombinePart("", FrameRole.FIRST, records = listOf(base)),
                CombinePart("", FrameRole.MOVING, records = listOf(movingSteps, weak, blocked, unplaced)),
            ),
            "new",
        ))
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
    fun aSameRankGpsJumpDoesNotShiftTheMapAndRawSamplesStay() {
        val root = TestTemp.create("stretch-place")
        lateinit var recorder: WalkRecorder
        try {
        recorder = WalkRecorder(DirectoryRuns(File(root, "runs")), LevelCatalog(File(root, "levels.json")), "d")
        val level = recorder.createLevel(null)
        recorder.start(level, RunInfo(stepDriftM = 10.0, moveNoticeM = 2.0), Clocks(1, 1))
        recorder.noteFieldUt(40.0)
        recorder.addNorthAlignment(Clocks(2, 2), 1, 0.0, null)
        recorder.addPosition(
            Clocks(3, 3),
            LocationSnapshot(
                arcore = ArFix("TRACKING", 1, ArPose(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0)),
                gps = Fix(37.0, -122.0, accuracyM = 3.0, timeMs = 1L),
                heading = 0.0,
            ),
        )
        recorder.joinPlacement()
        assertNull(recorder.takeMapShift())
        val held = recorder.liveWalk().drawn.values.first { it.frame == "ar:1" }
        val lon = -122.0 + Math.toDegrees(10.0 / (6_378_137.0 * cos(Math.toRadians(37.0))))
        recorder.addPosition(
            Clocks(4, 4),
            LocationSnapshot(
                arcore = ArFix("TRACKING", 1, ArPose(0.05, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0)),
                gps = Fix(37.0, lon, accuracyM = 3.0, timeMs = 2L),
                heading = 0.0,
            ),
        )
        recorder.joinPlacement()
        val shift = recorder.takeMapShift()
        assertEquals(5.0, shift!!.meters, 1e-4)
        val rows = recorder.recordedLines()
        val latest = rows.last { it.type == "position" }
        assertEquals(0.05, latest.location!!.arcore!!.pose.tx, 0.0)
        assertEquals(0.0, latest.location!!.heading!!, 0.0)
        val placed = recorder.liveWalk().drawn.values.first { it.frame == "ar:1" }
        assertTrue(hypot(placed.tx - held.tx, placed.ty - held.ty) >= 0.3)
        assertEquals(held.grade, placed.grade)
        assertEquals(40.0, placed.fieldUt!!, 0.0)
        assertNull(placed.yawRad)
        assertTrue(rows.none { it.type == "placement" || it.type == "north_align" })
        assertTrue(rows.all { it.toJson().getInt("v") == 1 })
        assertTrue(rows.none { containsJsonNull(JSONObject(it.text())) })
        } finally {
            if (::recorder.isInitialized) recorder.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun rttDoesNotChangeAGrade() {
        val lines = listOf(
            directionLine(1, 1, 0.0),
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
            directionLine(1, 1, 0.0),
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
            directionLine(1, 1, 0.0),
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
        val root = TestTemp.create("stretch-outlier")
        lateinit var recorder: WalkRecorder
        try {
        recorder = WalkRecorder(DirectoryRuns(File(root, "runs")), LevelCatalog(File(root, "levels.json")), "d")
        val level = recorder.createLevel(null)
        recorder.start(level, RunInfo(stepDriftM = 10.0, moveNoticeM = 2.0), Clocks(1, 1))
        recorder.addNorthAlignment(Clocks(2, 2), 1, 0.0, null)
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
        recorder.joinPlacement()
        val rows = recorder.recordedLines()
        val positions = rows.filter { it.type == "position" }
        assertEquals(3, positions.size)
        val bad = positions.maxWith(compareBy { it.location!!.gpsNorthM ?: 0.0 })
        assertTrue(bad.location!!.gpsNorthM!! > 30.0)
        val placement = recorder.liveWalk().drawn.values.first { it.frame == "ar:1" }
        val rejected = placement.rejected.single { it.seq == bad.seq }
        assertTrue(rejected.residualM > 6.0)
        assertTrue(rows.any { it.type == "position" && it.seq == bad.seq && it.location!!.gps != null })
        assertTrue(rows.none { it.type == "placement" })
        } finally {
            if (::recorder.isInitialized) recorder.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun aRecordedUwbRangeSolvesANode() {
        val root = TestTemp.create("stretch-uwb")
        lateinit var recorder: WalkRecorder
        try {
        recorder = WalkRecorder(DirectoryRuns(File(root, "runs")), LevelCatalog(File(root, "levels.json")), "d")
        val level = recorder.createLevel(null)
        recorder.start(level, RunInfo(stepDriftM = 10.0, moveNoticeM = 2.0), Clocks(1, 1_000L))
        recorder.addNorthAlignment(Clocks(2, 1_000L), 1, 0.0, null)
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
            recorder.stageScan(Clocks(mono, mono), emptyList(), null)
            recorder.addUwb(Clocks(mono, mono), UwbSighting(address = "uwb-1", distanceM = distance))
            recorder.commitStaged()
        }
        at(1_000_000L, 0.0, 0.0, 0.0, 0.0)
        range(2_000_000L, hypot(5.0, 15.0))
        at(3_000_000L, 10.0, 0.0, 10.0, 0.0)
        range(4_000_000L, hypot(5.0, 10.0))
        at(5_000_000L, 0.0, -10.0, 0.0, 10.0)
        range(6_000_000L, 10.0)
        recorder.joinPlacement()
        val before = recorder.liveWalk().drawn.values.first { it.frame == "ar:1" }
        assertTrue(before.nodes.none { it.address == "uwb-1" })
        at(7_000_000L, 0.0, 0.0, 0.0, 0.0)
        recorder.joinPlacement()
        val rows = recorder.recordedLines()
        val early = rows.filter { it.type == "uwb" && it.uwbResult?.distanceM != null }
        assertEquals(3, early.size)
        assertTrue(rows.none { it.type == "scan" && it.location?.uwb.orEmpty().isNotEmpty() })
        val run = recorder.openRunId!!
        val placed = recorder.liveWalk().drawn.getValue(StretchRef(run, level, "ar:1"))
        val node = placed.nodes.single { it.address == "uwb-1" }
        assertTrue(abs(node.offsetM) < 1.0)
        assertTrue(hypot(node.x, node.y - 15.0) < 1.0)
        assertTrue(rows.none { it.type == "placement" })
        range(1_000_000L, null)
        recorder.joinPlacement()
        val after = recorder.recordedLines()
        val latest = recorder.liveWalk().drawn.getValue(StretchRef(run, level, "ar:1"))
        assertTrue(after.none { it.type == "placement" })
        assertEquals(placed.grade, latest.grade)
        assertEquals(placed.tx, latest.tx, 1e-6)
        assertEquals(placed.ty, latest.ty, 1e-6)
        val stored = after.last { it.type == "uwb" && it.uwbResult?.distanceM == null }
        assertEquals("uwb-1", stored.uwbResult!!.address)
        assertNull(stored.location?.uwb)
        } finally {
            if (::recorder.isInitialized) recorder.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun aSurveyAtZeroOrOnAnotherLevelIsRejected() {
        val mark = pose(2, 1, 1.0, 2.0, type = "mark", bssid = "aa:aa:aa:aa:aa:01")
        val lines = listOf(directionLine(1, 1, 0.0), mark)
        val zero = solve(
            lines,
            VenueMap(emptyList(), listOf(radio("aa:aa:aa:aa:aa:01", 0.0, 0.0, 1.0, false)), emptyList()),
        ).single().placement
        assertEquals(GRADE_WEAK, zero.grade)
        assertNull(zero.bridge)
        assertEquals(2, zero.rejected.single().seq)
        assertEquals(REJECT_ZERO, zero.rejected.single().reason)
        assertEquals(INTO_WALK, zero.into)
        val other = solvePlacements(
            lines,
            mapOf(
                "L" to VenueMap.empty(),
                "B" to VenueMap(emptyList(), listOf(radio("aa:aa:aa:aa:aa:01", 4.0, 5.0, 1.0, false)), emptyList()),
            ),
            PlaceSettings(),
        ).single().placement
        assertEquals(GRADE_WEAK, other.grade)
        assertNull(other.bridge)
        assertEquals(2, other.rejected.single().seq)
        assertEquals(REJECT_UNKNOWN_FLOOR, other.rejected.single().reason)
        assertEquals("mark", lines[1].type)
    }

    @Test
    fun openingWalkIsWeakAndSolid() {
        val root = TestTemp.create("stretch-open")
        lateinit var recorder: WalkRecorder
        try {
        recorder = WalkRecorder(DirectoryRuns(File(root, "runs")), LevelCatalog(File(root, "levels.json")), "d")
        val level = recorder.createLevel(null)
        recorder.start(level, RunInfo(stepDriftM = 10.0, moveNoticeM = 2.0), Clocks(1, 1))
        val heading = PI / 2.0
        recorder.addNorthAlignment(Clocks(2, 2), 1, heading, 0.1)
        recorder.addPosition(
            Clocks(3, 3),
            LocationSnapshot(
                arcore = ArFix("TRACKING", 1, ArPose(1.0, 0.0, -2.0, 0.0, 0.0, 0.0, 1.0)),
                steps = StepSample(1L, 0.0, 0.75, 3.0, 4.0),
                heading = 0.4,
            ),
        )
        recorder.addPosition(
            Clocks(4, 4),
            LocationSnapshot(
                arcore = ArFix("TRACKING", 1, ArPose(4.0, 0.0, -6.0, 0.0, 0.0, 0.0, 1.0)),
                heading = 0.4,
            ),
        )
        recorder.joinPlacement()
        val rows = recorder.recordedLines()
        assertTrue(rows.none { it.type == "north_align" || it.type == "placement" })
        val compass = rows.filter { it.type == "segment" }.mapNotNull { it.segmentEntries?.getOrNull(1) }.first { it.azimuth != null }
        assertEquals(heading, compass.azimuth!!, 0.0)
        assertEquals(0.1, compass.azimuthAccuracy!!, 0.0)
        assertEquals(1, compass.generation)
        assertEquals(2L, compass.timeUs)
        val first = rows.first { it.type == "position" }
        val live = recorder.liveWalk()
        val placement = live.drawn.values.first { it.frame == "ar:1" }
        assertEquals(GRADE_WEAK, placement.grade)
        assertEquals(1.0, placement.scale, 0.0)
        assertNull(placement.yawRad)
        assertNull(placement.bridge)
        assertEquals(2.0, placement.tx, 1e-6)
        assertEquals(-1.0, placement.ty, 1e-6)
        assertTrue(placement.seqs.contains(-(1 + 1)))
        assertTrue(placement.seqs.contains(first.seq))
        assertEquals(1.0, first.location!!.arcore!!.pose.tx, 0.0)
        assertEquals(-2.0, first.location!!.arcore!!.pose.tz, 0.0)
        assertEquals(3.0, first.location!!.steps!!.x, 0.0)
        assertEquals(4.0, first.location!!.steps!!.y, 0.0)
        assertFalse(recorder.positionLost())
        val start = drawPlace(first, live.index)!!
        assertFalse(start.dashed)
        assertEquals(0.0, start.x, 1e-6)
        assertEquals(0.0, start.y, 1e-6)
        val later = drawPlace(rows.last { it.type == "position" }, live.index)!!
        assertEquals(-4.0, later.x, 1e-6)
        assertEquals(3.0, later.y, 1e-6)
        assertTrue(drawLevel(rows, level, MapQuery(ShowMode.NONE)).samples.isEmpty())
        assertTrue(rows.all { it.toJson().getInt("v") == 1 })
        recorder.addNorthAlignment(Clocks(5, 5), 2, 0.3, null)
        val second = recorder.recordedLines().filter { it.type == "segment" }.mapNotNull { it.segmentEntries?.getOrNull(1) }.last { it.generation == 2 }
        assertEquals(0.3, second.azimuth!!, 0.0)
        } finally {
            if (::recorder.isInitialized) recorder.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun aLaterGpsFixRefitsTheOpeningStretch() {
        val root = TestTemp.create("stretch-open-gps")
        lateinit var recorder: WalkRecorder
        try {
        recorder = WalkRecorder(DirectoryRuns(File(root, "runs")), LevelCatalog(File(root, "levels.json")), "d")
        val level = recorder.createLevel(null)
        recorder.start(level, RunInfo(stepDriftM = 10.0, moveNoticeM = 2.0), Clocks(1, 1))
        recorder.addNorthAlignment(Clocks(2, 2), 1, 0.0, null)
        recorder.addPosition(
            Clocks(3, 3),
            LocationSnapshot(
                arcore = ArFix("TRACKING", 1, ArPose(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0)),
                heading = 0.0,
            ),
        )
        recorder.joinPlacement()
        assertEquals(GRADE_WEAK, recorder.liveWalk().drawn.values.first { it.frame == "ar:1" }.grade)
        assertNull(recorder.takeMapShift())
        recorder.addPosition(
            Clocks(4, 4),
            LocationSnapshot(
                arcore = ArFix("TRACKING", 1, ArPose(5.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0)),
                gps = Fix(37.0, -122.0, accuracyM = 3.0, timeMs = 4L),
                heading = 0.0,
            ),
        )
        recorder.joinPlacement()
        val shift = recorder.takeMapShift()
        assertTrue(shift != null)
        assertTrue(shift!!.meters > 2.0)
        val placed = recorder.liveWalk().drawn.values.first { it.frame == "ar:1" }
        assertEquals(GRADE_STRONG, placed.grade)
        assertNull(placed.bridge)
        val raw = recorder.recordedLines().last { it.type == "position" }
        assertEquals(5.0, raw.location!!.arcore!!.pose.tx, 0.0)
        assertFalse(recorder.positionLost())
        assertEquals(level, raw.level)
        } finally {
            if (::recorder.isInitialized) recorder.close()
            root.deleteRecursively()
        }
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
        assertTrue(lines.none { it.type == "north_align" })
        val attached = attach(lines)
        val drawn = drawPlace(lines[0], placementIndexOf(attached))!!
        assertFalse(drawn.dashed)
        assertEquals(1.0, drawn.x, 1e-6)
        assertEquals(2.0, drawn.y, 1e-6)
        assertTrue(drawLevel(attached, "L", MapQuery(ShowMode.NONE)).samples.isEmpty())
    }

    @Test
    fun aLaterUnlinkedStretchStaysUnplaced() {
        val lines = listOf(
            directionLine(1, 1, 0.2),
            pose(2, 1, 0.0, 0.0),
            directionLine(3, 2, 0.2),
            pose(4, 2, 3.0, 4.0, drift = 12.0, stepsAt = 1.0 to 1.0),
        )
        val solved = solve(lines)
        val first = solved.single { it.placement.frame == "ar:1" }.placement
        val later = solved.single { it.placement.frame == "ar:2" }.placement
        assertEquals(GRADE_WEAK, first.grade)
        assertNull(first.bridge)
        assertEquals(GRADE_UNPLACED, later.grade)
        assertNull(later.bridge)
        val attached = attach(lines)
        val index = placementIndexOf(attached)
        val early = drawPlace(lines.first { it.seq == 2 }, index)!!
        assertFalse(early.dashed)
        assertNull(drawPlace(lines.first { it.seq == 4 }, index))
        assertTrue(drawLevel(attached, "L", MapQuery(ShowMode.NONE)).samples.isEmpty())
    }

    @Test
    fun aWriteThresholdStaysAndASameRankWalkSegmentDoesNotMove() {
        val base = StretchPlacement(1, "ar:1", GRADE_STRONG, 0.0, 0.0, 1.0)
        assertFalse(placementLineDue(base, base.copy(tx = 0.1), 0.0, 0.0))
        assertFalse(placementLineDue(base, base.copy(tx = PLACE_WRITE_M), 0.0, 0.0))
        assertTrue(placementLineDue(base, base.copy(tx = PLACE_WRITE_M + 1e-4), 0.0, 0.0))
        assertFalse(placementLineDue(base, base, 0.0, Math.toRadians(PLACE_WRITE_YAW_DEG)))
        assertTrue(placementLineDue(base, base, 0.0, Math.toRadians(PLACE_WRITE_YAW_DEG) + 1e-4))
        assertFalse(placementLineDue(base, base.copy(scale = 1.0 + PLACE_WRITE_SCALE), 0.0, 0.0))
        assertTrue(placementLineDue(base, base.copy(scale = 1.0 + PLACE_WRITE_SCALE + 1e-4), 0.0, 0.0))
        assertTrue(placementLineDue(base, base.copy(grade = GRADE_SOLID), 0.0, 0.0))
        assertTrue(placementLineDue(base, base.copy(bridge = true), 0.0, 0.0))
        assertTrue(placementLineDue(base, base.copy(nearLabel = "Hall"), 0.0, 0.0))
        assertFalse(placementLineDue(base, base.copy(residualM = 1.0), 0.0, 0.0))

        val root = TestTemp.create("stretch-threshold")
        lateinit var recorder: WalkRecorder
        try {
        val runs = DirectoryRuns(File(root, "runs"))
        recorder = WalkRecorder(runs, LevelCatalog(File(root, "levels.json")), "d")
        val level = recorder.createLevel(null)
        recorder.start(level, RunInfo(stepDriftM = 10.0, moveNoticeM = 2.0), Clocks(1, 1))
        recorder.addNorthAlignment(Clocks(2, 2), 1, 0.0, null)
        val radius = 6_378_137.0
        val time = 10_000L
        fun at(clock: Long, east: Double, accuracy: Double, differential: Boolean) {
            val lat = 37.0
            val lon = -122.0 + Math.toDegrees(east / (radius * cos(Math.toRadians(lat))))
            recorder.addPosition(
                Clocks(clock, clock),
                LocationSnapshot(
                    arcore = ArFix("TRACKING", 1, ArPose(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0)),
                    gps = Fix(
                        lat,
                        lon,
                        accuracyM = accuracy,
                        timeMs = time,
                        source = if (differential) "differential" else null,
                    ),
                    heading = 0.0,
                ),
            )
        }
        at(3, 0.0, 5.0, false)
        at(4, 0.0, 5.0, true)
        recorder.joinPlacement()
        val written = recorder.liveWalk().drawn.getValue(StretchRef(recorder.openRunId!!, level, "ar:1"))
        at(5, 0.1, 1.0, true)
        recorder.joinPlacement()
        assertTrue(recorder.recordedLines().none { it.type == "placement" || it.type == "north_align" })
        val live = recorder.liveWalk()
        val memory = live.drawn.getValue(StretchRef(recorder.openRunId!!, level, "ar:1"))
        assertEquals(written.grade, memory.grade)
        assertEquals(written.bridge, memory.bridge)
        val silent = hypot(memory.tx - written.tx, memory.ty - written.ty)
        assertEquals(0.0, silent, 1e-6)
        val drawn = drawLevel(live.lines, level, MapQuery(ShowMode.NONE), stored = live.index)
        assertTrue(drawn.samples.isEmpty())
        val posed = drawPlace(live.lines.first { it.type == "position" }, live.index)!!
        assertTrue(abs(posed.x - memory.tx) < 1e-6 && abs(posed.y - memory.ty) < 1e-6)
        val before = runs.readBytes(recorder.openRunId!!)
        countFullWalkSolves = true
        val solvesAt = fullWalkSolveCount.get()
        try {
            val opened = openWalkPlacements(
                live.lines,
                mapOf(level to VenueMap.empty()),
                recorder.placeSettings(),
            )
            assertEquals(1, fullWalkSolveCount.get() - solvesAt)
            assertTrue(before.contentEquals(runs.readBytes(recorder.openRunId!!)))
            val sample = live.lines.first { it.type == "position" }
            val openPlace = opened!!.get(sample, "ar:1")!!
            assertEquals(memory.grade, openPlace.grade)
            assertTrue(hypot(memory.tx - openPlace.tx, memory.ty - openPlace.ty) <= PLACE_WRITE_M)
            assertTrue(angDiff(memory.yawRad ?: 0.0, openPlace.yawRad ?: 0.0) <= Math.toRadians(PLACE_WRITE_YAW_DEG))
            val scale = maxOf(abs(memory.scale), 1e-9)
            assertTrue(abs(memory.scale - openPlace.scale) <= PLACE_WRITE_SCALE * scale + 1e-9)
        } finally {
            countFullWalkSolves = false
        }
        at(6, 1.0, 0.5, true)
        recorder.joinPlacement()
        val moved = recorder.liveWalk().drawn.values.first { it.frame == "ar:1" }
        assertEquals(1.0, moved.tx, 1e-6)
        assertEquals(written.ty, moved.ty, 1e-6)
        val stayed = recorder.liveWalk().drawn.getValue(StretchRef(recorder.openRunId!!, level, "ar:1"))
        assertEquals(moved.tx, stayed.tx, 1e-6)
        assertEquals(moved.ty, stayed.ty, 1e-6)
        recorder.close()
        } finally {
            if (::recorder.isInitialized) recorder.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun manyPositionLinesDoNotSolveTheWholeWalkOnceEach() {
        val root = TestTemp.create("stretch-many")
        lateinit var recorder: WalkRecorder
        try {
        recorder = WalkRecorder(DirectoryRuns(File(root, "runs")), LevelCatalog(File(root, "levels.json")), "d")
        val level = recorder.createLevel(null)
        recorder.start(level, RunInfo(stepDriftM = 10.0), Clocks(1, 1))
        countFullWalkSolves = true
        fullWalkSolveCount.set(0)
        try {
            repeat(20) { i ->
                recorder.addPosition(
                    Clocks(10L + i, 10L + i),
                    LocationSnapshot(steps = StepSample(i.toLong(), 0.0, 0.75, i * 0.4, 0.0)),
                )
            }
            recorder.joinPlacement()
            assertTrue(fullWalkSolveCount.get() < 20)
            assertTrue(recorder.liveWalk().drawn.values.any { it.frame == "steps" })
        } finally {
            countFullWalkSolves = false
            recorder.close()
        }
        } finally {
            if (::recorder.isInitialized) recorder.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun appendReturnsWithoutWaitingAndALaterLineIsTheNextPass() {
        val root = TestTemp.create("stretch-worker")
        lateinit var recorder: WalkRecorder
        try {
        recorder = WalkRecorder(DirectoryRuns(File(root, "runs")), LevelCatalog(File(root, "levels.json")), "d")
        val level = recorder.createLevel(null)
        recorder.start(level, RunInfo(stepDriftM = 10.0), Clocks(1, 1))
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val solver = AtomicReference<String>()
        val depth = intArrayOf(0)
        val maxDepth = intArrayOf(0)
        val firstCopy = AtomicReference<List<RecordedLine>>()
        var added = false
        recorder.placementPassHook = { lines ->
            synchronized(depth) {
                depth[0] += 1
                if (depth[0] > maxDepth[0]) maxDepth[0] = depth[0]
            }
            solver.set(Thread.currentThread().name)
            if (firstCopy.get() == null) firstCopy.set(lines)
            entered.countDown()
            if (!added) {
                added = true
                recorder.addPosition(
                    Clocks(9, 9),
                    LocationSnapshot(
                        arcore = ArFix("TRACKING", 1, ArPose(4.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0)),
                        gps = Fix(37.0, -122.0, accuracyM = 3.0, timeMs = 9L),
                        heading = 0.0,
                    ),
                )
            }
            assertTrue(release.await(5, TimeUnit.SECONDS))
            synchronized(depth) { depth[0] -= 1 }
        }
        val callerDone = CountDownLatch(1)
        val caller = Thread {
            recorder.addNorthAlignment(Clocks(2, 2), 1, 0.0, null)
            recorder.addPosition(
                Clocks(3, 3),
                LocationSnapshot(
                    arcore = ArFix("TRACKING", 1, ArPose(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0)),
                    heading = 0.0,
                ),
            )
            callerDone.countDown()
        }
        caller.name = "placement-caller"
        caller.start()
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        assertTrue(callerDone.await(5, TimeUnit.SECONDS))
        assertNotEquals(caller.name, solver.get())
        assertEquals("walk-place", solver.get())
        val copied = firstCopy.get()!!
        release.countDown()
        recorder.joinPlacement()
        recorder.placementPassHook = null
        assertEquals(1, maxDepth[0])
        val live = recorder.liveWalk()
        val extra = live.lines.first { it.type == "position" && it.location!!.gps != null }
        assertTrue(copied.none { it.seq == extra.seq })
        val placed = live.drawn.getValue(StretchRef(recorder.openRunId!!, level, "ar:1"))
        assertEquals(GRADE_STRONG, placed.grade)
        recorder.close()
        } finally {
            if (::recorder.isInitialized) recorder.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun aSegmentUnder300MmStaysIncludingABetterRank() {
        assertEquals(0, com.davidlang.walkformat.Engine.anchorMove(3, 5, 5.0, 9.0, 0, 1, 3, 0.0, 0.3))
        assertEquals(1, com.davidlang.walkformat.Engine.anchorMove(3, 5, 5.0, 9.0, 0, 1, 3, 0.3, 0.3))
        assertEquals(0, com.davidlang.walkformat.Engine.anchorMove(5, 3, 1.0, 0.2, 0, 3, 1, 1.0, 0.3))
        assertEquals(0, com.davidlang.walkformat.Engine.anchorMove(3, 3, 2.0, 1.0, 0, 3, 3, 0.1, 0.3))
        assertEquals(0, com.davidlang.walkformat.Engine.anchorMove(3, 3, 2.0, 1.0, 1, 3, 3, 0.2, 0.3))
        assertEquals(0, com.davidlang.walkformat.Engine.anchorMove(3, 3, 2.0, 1.0, 1, 1, 3, 5.0, 0.3))
        assertEquals(1, com.davidlang.walkformat.Engine.anchorMove(3, 3, 2.0, 1.9, 0, 3, 3, 0.3, 0.3))
    }

    @Test
    fun aLineUpdatesItsStretchAndNotAnUnrelatedOne() {
        val root = TestTemp.create("stretch-touch")
        lateinit var recorder: WalkRecorder
        try {
        recorder = WalkRecorder(DirectoryRuns(File(root, "runs")), LevelCatalog(File(root, "levels.json")), "d")
        val level = recorder.createLevel(null)
        recorder.start(level, RunInfo(stepDriftM = 10.0, moveNoticeM = 2.0), Clocks(1, 1))
        recorder.addNorthAlignment(Clocks(2, 2), 1, 0.0, null)
        recorder.addPosition(
            Clocks(3, 3),
            LocationSnapshot(
                arcore = ArFix("TRACKING", 1, ArPose(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0)),
                heading = 0.0,
            ),
        )
        recorder.joinPlacement()
        val run = recorder.openRunId!!
        val before = recorder.liveWalk().drawn.getValue(StretchRef(run, level, "ar:1"))
        recorder.addNorthAlignment(Clocks(4, 4), 2, 0.2, null)
        recorder.addPosition(
            Clocks(5, 5),
            LocationSnapshot(
                arcore = ArFix("TRACKING", 2, ArPose(3.0, 0.0, 4.0, 0.0, 0.0, 0.0, 1.0)),
                gps = Fix(37.0, -122.0, accuracyM = 3.0, timeMs = 5L),
                heading = 0.2,
            ),
        )
        recorder.joinPlacement()
        val after = recorder.liveWalk().drawn.getValue(StretchRef(run, level, "ar:1"))
        assertEquals(before.grade, after.grade)
        assertEquals(before.tx, after.tx, 0.0)
        assertEquals(before.ty, after.ty, 0.0)
        assertEquals(before.scale, after.scale, 0.0)
        assertEquals(before.yawRad, after.yawRad)
        val second = recorder.liveWalk().drawn.getValue(StretchRef(run, level, "ar:2"))
        assertEquals(GRADE_STRONG, second.grade)
        assertFalse(second.tx == before.tx && second.ty == before.ty && second.grade == before.grade)
        val failed = recorder.addRtt(Clocks(6, 6), "aa:aa:aa:aa:aa:01", RttFix(status = "fail"), null)
        recorder.joinPlacement()
        val still = recorder.liveWalk().drawn.getValue(StretchRef(run, level, "ar:2"))
        assertEquals(second.grade, still.grade)
        assertEquals(second.tx, still.tx, 1e-6)
        assertEquals(second.ty, still.ty, 1e-6)
        assertEquals(0, failed)
        recorder.addPosition(
            Clocks(7, 7),
            LocationSnapshot(
                steps = StepSample(1L, 0.0, 0.75, 0.0, 0.0),
                heading = 0.0,
            ),
        )
        recorder.addMark(Clocks(8, 8), "door", LocationSnapshot(steps = StepSample(1L, 0.0, 0.75, 0.0, 0.0)), null)
        recorder.addPosition(
            Clocks(9, 9),
            LocationSnapshot(
                arcore = ArFix("TRACKING", 2, ArPose(3.0, 0.0, 4.0, 0.0, 0.0, 0.0, 1.0)),
                steps = StepSample(1L, 0.0, 0.75, 1.0, 0.0),
                heading = 0.2,
            ),
        )
        recorder.addMark(
            Clocks(10, 10),
            "door",
            LocationSnapshot(
                arcore = ArFix("TRACKING", 2, ArPose(3.0, 0.0, 4.0, 0.0, 0.0, 0.0, 1.0)),
                heading = 0.2,
            ),
            null,
        )
        recorder.joinPlacement()
        val linked = recorder.liveWalk().drawn.getValue(StretchRef(run, level, "steps"))
        val moved = recorder.liveWalk().drawn.getValue(StretchRef(run, level, "ar:2"))
        assertEquals(GRADE_STRONG, linked.grade)
        assertEquals(second.grade, moved.grade)
        assertEquals(second.tx, moved.tx, 1e-6)
        assertEquals(second.ty, moved.ty, 1e-6)
        assertEquals(second.scale, moved.scale, 0.0)
        assertEquals(second.yawRad, moved.yawRad)
        recorder.close()
        } finally {
            if (::recorder.isInitialized) recorder.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun aGpsFixUpdatesAStretchThatUsesItAsASurveyDistance() {
        val root = TestTemp.create("stretch-survey-gps")
        lateinit var recorder: WalkRecorder
        try {
        recorder = WalkRecorder(DirectoryRuns(File(root, "runs")), LevelCatalog(File(root, "levels.json")), "d")
        val level = recorder.createLevel(null)
        val venue = VenueMap(
            emptyList(),
            listOf(radio("aa:aa:aa:aa:aa:01", 150.0, 0.0, 1.0, false)),
            listOf(VenueGps(7L, 37.0, -122.0, 3.0, 0.0, 0.0)),
        )
        recorder.venueForLevel = { venue }
        recorder.start(level, RunInfo(stepDriftM = 10.0, moveNoticeM = 2.0), Clocks(1, 1))
        val pose = ArPose(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0)
        recorder.addNorthAlignment(Clocks(2, 2), 1, 0.0, null)
        recorder.addPosition(Clocks(3, 3), LocationSnapshot(arcore = ArFix("TRACKING", 1, pose), heading = 0.0))
        recorder.addMark(Clocks(4, 4), null, LocationSnapshot(arcore = ArFix("TRACKING", 1, pose), heading = 0.0), "aa:aa:aa:aa:aa:01")
        recorder.addPosition(Clocks(5, 5), LocationSnapshot(steps = StepSample(1L, 0.0, 0.75, 0.0, 0.0), heading = 0.0))
        recorder.joinPlacement()
        val run = recorder.openRunId!!
        val before = recorder.liveWalk().drawn.getValue(StretchRef(run, level, "ar:1"))
        val stepsBefore = recorder.liveWalk().drawn.getValue(StretchRef(run, level, "steps"))
        assertEquals(GRADE_STRONG, before.grade)
        assertEquals(GRADE_WEAK, stepsBefore.grade)
        assertTrue(hypot(before.tx - 150.0, before.ty) < 1.0)
        recorder.addNorthAlignment(Clocks(6, 6), 2, 0.0, null)
        recorder.addPosition(
            Clocks(7, 7),
            LocationSnapshot(
                arcore = ArFix("TRACKING", 2, pose),
                gps = Fix(37.0, -122.0, accuracyM = 3.0, timeMs = 7L),
                heading = 0.0,
            ),
        )
        recorder.joinPlacement()
        val after = recorder.liveWalk().drawn.getValue(StretchRef(run, level, "ar:1"))
        val stepsAfter = recorder.liveWalk().drawn.getValue(StretchRef(run, level, "steps"))
        assertEquals(GRADE_STRONG, after.grade)
        assertEquals(before.tx, after.tx, 0.0)
        assertEquals(before.ty, after.ty, 0.0)
        assertEquals(stepsBefore.grade, stepsAfter.grade)
        assertEquals(stepsBefore.tx, stepsAfter.tx, 0.0)
        assertEquals(stepsBefore.ty, stepsAfter.ty, 0.0)
        assertEquals(stepsBefore.scale, stepsAfter.scale, 0.0)
        assertEquals(stepsBefore.yawRad, stepsAfter.yawRad)
        val opened = openWalkPlacements(
            recorder.liveWalk().lines,
            mapOf(level to venue),
            recorder.placeSettings(),
        )
        val sample = recorder.liveWalk().lines.first { it.type == "position" && it.location?.arcore?.generation == 1 }
        val openPlace = opened!!.get(sample, "ar:1")!!
        assertEquals(GRADE_WEAK, openPlace.grade)
        assertTrue(hypot(before.tx - openPlace.tx, before.ty - openPlace.ty) > PLACE_WRITE_M)
        recorder.close()
        } finally {
            if (::recorder.isInitialized) recorder.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun aGpsFixThatMovesASampleAcrossTheSurveyGate() {
        val root = TestTemp.create("stretch-survey-sample")
        lateinit var recorder: WalkRecorder
        try {
        val runs = DirectoryRuns(File(root, "runs"))
        recorder = WalkRecorder(runs, LevelCatalog(File(root, "levels.json")), "d")
        val level = recorder.createLevel(null)
        val radioY = 30.0
        val gate = 25.0
        val venue = VenueMap(
            emptyList(),
            listOf(radio("aa:aa:aa:aa:aa:01", 0.0, radioY, 1.0, false)),
            listOf(VenueGps(1L, 37.0, -122.0, 5.0, 0.0, 0.0)),
        )
        recorder.venueForLevel = { venue }
        recorder.start(level, RunInfo(stepDriftM = 10.0, moveNoticeM = 2.0), Clocks(1, 1))
        recorder.placeSettings = {
            PlaceSettings(
                gpsAnchorM = recorder.gpsAnchorLimit(),
                stepDriftM = recorder.stepDriftLimitM,
                venueMaxM = gate,
            )
        }
        recorder.addPosition(Clocks(2, 2), LocationSnapshot(steps = StepSample(1L, 0.0, 0.75, 0.0, 0.0), heading = 0.0))
        val pose = ArPose(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0)
        recorder.addNorthAlignment(Clocks(3, 3), 1, 0.0, null)
        recorder.addPosition(Clocks(4, 4), LocationSnapshot(arcore = ArFix("TRACKING", 1, pose), heading = 0.0))
        recorder.addMark(Clocks(5, 5), null, LocationSnapshot(arcore = ArFix("TRACKING", 1, pose), heading = 0.0), "aa:aa:aa:aa:aa:01")
        recorder.joinPlacement()
        val run = recorder.openRunId!!
        val before = recorder.liveWalk().drawn.getValue(StretchRef(run, level, "ar:1"))
        val stepsBefore = recorder.liveWalk().drawn.getValue(StretchRef(run, level, "steps"))
        assertEquals(GRADE_STRONG, before.grade)
        assertTrue(hypot(before.tx, before.ty - radioY) < 1.0)
        val radius = 6_378_137.0
        fun fixAt(clock: Long, north: Double) = Fix(
            37.0 + Math.toDegrees(north / radius),
            -122.0,
            accuracyM = 5.0,
            timeMs = clock,
        )
        recorder.addNorthAlignment(Clocks(6, 6), 2, 0.0, null)
        recorder.addPosition(
            Clocks(7, 7),
            LocationSnapshot(
                arcore = ArFix("TRACKING", 2, pose),
                gps = fixAt(7, 0.0),
                heading = 0.0,
            ),
        )
        val offset = ArPose(0.0, 0.0, 20.0, 0.0, 0.0, 0.0, 1.0)
        recorder.addPosition(Clocks(8, 8), LocationSnapshot(arcore = ArFix("TRACKING", 2, offset), heading = 0.0))
        recorder.joinPlacement()
        val held = recorder.liveWalk().drawn.getValue(StretchRef(run, level, "ar:1"))
        val stepsHeld = recorder.liveWalk().drawn.getValue(StretchRef(run, level, "steps"))
        val markSeq = recorder.liveWalk().lines.first { it.type == "mark" }.seq
        assertEquals(GRADE_STRONG, held.grade)
        assertEquals(before.tx, held.tx, 0.0)
        assertEquals(before.ty, held.ty, 0.0)
        assertEquals(stepsBefore.grade, stepsHeld.grade)
        assertEquals(stepsBefore.tx, stepsHeld.tx, 0.0)
        assertEquals(stepsBefore.ty, stepsHeld.ty, 0.0)
        assertEquals(stepsBefore.scale, stepsHeld.scale, 0.0)
        assertEquals(stepsBefore.yawRad, stepsHeld.yawRad)
        recorder.addPosition(
            Clocks(9, 9),
            LocationSnapshot(
                arcore = ArFix("TRACKING", 2, pose),
                gps = fixAt(9, -40.0),
                heading = 0.0,
            ),
        )
        recorder.joinPlacement()
        val after = recorder.liveWalk().drawn.getValue(StretchRef(run, level, "ar:1"))
        val stepsAfter = recorder.liveWalk().drawn.getValue(StretchRef(run, level, "steps"))
        assertEquals(GRADE_STRONG, after.grade)
        assertEquals(before.tx, after.tx, 0.0)
        assertEquals(before.ty, after.ty, 0.0)
        assertEquals(stepsBefore.grade, stepsAfter.grade)
        assertEquals(stepsBefore.tx, stepsAfter.tx, 0.0)
        assertEquals(stepsBefore.ty, stepsAfter.ty, 0.0)
        assertEquals(stepsBefore.scale, stepsAfter.scale, 0.0)
        assertEquals(stepsBefore.yawRad, stepsAfter.yawRad)
        val beforeBytes = runs.readBytes(run)
        countFullWalkSolves = true
        val solvesAt = fullWalkSolveCount.get()
        try {
            val opened = openWalkPlacements(
                recorder.liveWalk().lines,
                mapOf(level to venue),
                recorder.placeSettings(),
            )
            assertEquals(1, fullWalkSolveCount.get() - solvesAt)
            assertTrue(beforeBytes.contentEquals(runs.readBytes(run)))
            val sample = recorder.liveWalk().lines.first { it.type == "position" && it.location?.arcore?.generation == 1 }
            val openPlace = opened!!.get(sample, "ar:1")!!
            assertEquals(GRADE_WEAK, openPlace.grade)
            assertFalse(openPlace.seqs.contains(markSeq))
            val far = openPlace.rejected.single()
            assertEquals(markSeq, far.seq)
            assertEquals(REJECT_FAR_FROM_WALK, far.reason)
            assertEquals(radioY, far.residualM, 1.0)
        } finally {
            countFullWalkSolves = false
            recorder.close()
        }
        } finally {
            if (::recorder.isInitialized) recorder.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun repeatedGpsTimeIsOneFixOnThePoseAtThatTime() {
        val time = 10_000L
        val lines = listOf(directionLine(1, 1, 0.0)) + (0 until 4).map { step ->
            val clock = time + step * 500L
            withGpsTime(
                pose(
                    2 + step,
                    1,
                    1.4 * step * 0.5,
                    0.0,
                    east = 50.0,
                    north = 7.0,
                    accuracy = 4.0,
                    utc = clock,
                    mono = clock,
                ),
                time,
            )
        }
        val placement = solve(lines).single().placement
        assertEquals(GRADE_STRONG, placement.grade)
        assertNull(placement.fixCount)
        assertEquals(1, placement.movingCount)
        assertEquals(50.0, placement.tx, 1e-6)
        assertEquals(7.0, placement.ty, 1e-6)
    }

    @Test
    fun differentialAndAndroidAtOneTimeAreOneFix() {
        val time = 5_000L
        val android = withGpsTime(
            pose(2, 1, 0.0, 0.0, east = 0.0, north = 0.0, accuracy = 8.0, utc = time, mono = time),
            time,
        )
        val differential = withGpsTime(
            pose(3, 1, 2.1, 0.0, east = 12.0, north = 3.0, accuracy = 1.0, utc = time + 1_500L, mono = time + 1_500L, type = "gps"),
            time,
        )
        val gps = differential.location!!.gps!!.copy(source = "differential")
        val lines = listOf(
            directionLine(1, 1, 0.0),
            android,
            differential.copy(location = differential.location!!.copy(gps = gps)),
        )
        val placement = solve(lines).single().placement
        assertEquals(GRADE_STRONG, placement.grade)
        assertNull(placement.fixCount)
        assertEquals(1, placement.movingCount)
        assertEquals(12.0, placement.tx, 1e-6)
        assertEquals(3.0, placement.ty, 1e-6)
        assertTrue(placement.seqs.contains(2))
        assertTrue(placement.seqs.contains(3))
    }

    @Test
    fun aFixWithNoTimeIsNotMerged() {
        val lines = listOf(
            directionLine(1, 1, 0.0),
            withGpsTime(pose(2, 1, 0.0, 0.0, east = 0.0, north = 0.0, accuracy = 5.0, utc = 1_000L, mono = 1_000L), null),
            withGpsTime(pose(3, 1, 1.0, 0.0, east = 1.0, north = 0.0, accuracy = 5.0, utc = 2_000L, mono = 2_000L), null),
        )
        val placement = solve(lines).single().placement
        assertEquals(GRADE_STRONG, placement.grade)
        assertEquals(listOf(2, 3), placement.seqs)
    }

    @Test
    fun aStopAndANearbyFixAreOneConstraintUntilTheySeparate() {
        val still = (0 until 5).map { i ->
            val clock = 10_000L + i * 1_000L
            pose(2 + i, 1, 0.0, 0.0, east = 0.0, north = 0.0, accuracy = 8.0, utc = clock, mono = clock)
        }
        val near = pose(7, 1, 1.0, 0.0, east = 3.0, north = 0.0, accuracy = 8.0, utc = 20_000L, mono = 20_000L)
        val close = solve(listOf(directionLine(1, 1, 0.0)) + still + near).single().placement
        assertEquals(5, close.fixCount)
        assertEquals(1, close.movingCount)
        val far = pose(7, 1, 25.0, 0.0, east = 25.0, north = 0.0, accuracy = 8.0, utc = 20_000L, mono = 20_000L)
        val apart = solve(listOf(directionLine(1, 1, 0.0)) + still + far).single().placement
        assertEquals(GRADE_SOLID, apart.grade)
        assertEquals(5, apart.fixCount)
    }

    @Test
    fun anUndirectedArcoreStretchNeedsTwoSeparatedFixes() {
        val one = listOf(pose(1, 1, 1.0, 2.0, east = 10.0, north = 4.0, accuracy = 3.0))
        val missing = solve(one).single().placement
        assertEquals(GRADE_WEAK, missing.grade)
        val hidden = attach(one)
        val drawnOne = drawPlace(one[0], placementIndexOf(hidden))
        assertTrue(drawnOne != null)
        assertFalse(drawnOne!!.dashed)
        assertTrue(drawLevel(hidden, "L", MapQuery(ShowMode.NONE)).samples.none { it.seq == 1 })
        val two = listOf(
            pose(1, 1, 0.0, 0.0, east = 0.0, north = 0.0, accuracy = 3.0, utc = 1_000L, mono = 1_000L),
            pose(2, 1, 20.0, 0.0, east = 20.0, north = 0.0, accuracy = 3.0, utc = 2_000L, mono = 2_000L),
        )
        val placed = solve(two).single().placement
        assertEquals(GRADE_SOLID, placed.grade)
        assertTrue(drawPlace(two[0], placementIndexOf(attach(two))) != null)
        val opening = listOf(
            directionLine(1, 1, 0.0),
            pose(2, 1, 1.0, 2.0),
        )
        val weak = solve(opening).single().placement
        assertEquals(GRADE_WEAK, weak.grade)
        val opened = attach(opening)
        val drawn = drawPlace(opening[1], placementIndexOf(opened))!!
        assertFalse(drawn.dashed)
        assertTrue(drawLevel(opened, "L", MapQuery(ShowMode.NONE)).samples.isEmpty())
    }

    @Test
    fun aTiedVenueUsesLatLonAndAFarRadioStoresTheVenueDistance() {
        val mark = atMeters(pose(2, 1, 0.0, 0.0, type = "mark", bssid = "aa:aa:aa:aa:aa:01"), 0.0, 0.0)
        val fix = atMeters(pose(3, 1, 0.0, 0.0, east = 0.0, north = 0.0, accuracy = 3.0), 0.0, 0.0)
        val lines = listOf(directionLine(1, 1, 0.0), mark, fix)
        val tie = VenueGps(1L, 37.0, -122.0, 3.0, 1000.0, 2000.0)
        val same = solve(
            lines,
            VenueMap(emptyList(), listOf(radio("aa:aa:aa:aa:aa:01", 1000.0, 2000.0, 1.0, false)), listOf(tie)),
        ).single { it.placement.frame == "ar:1" }.placement
        assertEquals(INTO_VENUE, same.into)
        assertTrue(same.seqs.contains(2))
        assertTrue(same.seqs.contains(3))
        assertTrue(same.residualM != null && same.residualM!! < 1.0)
        assertTrue(same.rejected.isEmpty())
        val far = solve(
            lines,
            VenueMap(emptyList(), listOf(radio("aa:aa:aa:aa:aa:01", 1200.0, 2000.0, 1.0, false)), listOf(tie)),
        ).single { it.placement.frame == "ar:1" }.placement
        assertEquals(INTO_VENUE, far.into)
        assertFalse(far.seqs.contains(2))
        val rejected = far.rejected.single()
        assertEquals(REJECT_FAR_FROM_WALK, rejected.reason)
        assertEquals(200.0, rejected.residualM, 1.0)
        assertTrue(abs(rejected.residualM - hypot(1200.0, 2000.0)) > 100.0)
        val offset = VenueMap(
            emptyList(),
            listOf(radio("aa:aa:aa:aa:aa:01", 1050.0, 2000.0, 1.0, false)),
            listOf(tie),
        )
        val kept = solve(lines, offset).single { it.placement.frame == "ar:1" }.placement
        assertEquals(INTO_VENUE, kept.into)
        assertTrue(kept.seqs.contains(2))
        assertTrue(kept.rejected.none { it.reason == REJECT_FAR_FROM_WALK })
        val dropped = solvePlacements(
            lines,
            mapOf("L" to offset, "A" to offset, "B" to offset),
            PlaceSettings(venueMaxM = 40.0),
        ).single { it.placement.frame == "ar:1" }.placement
        assertFalse(dropped.seqs.contains(2))
        assertEquals(REJECT_FAR_FROM_WALK, dropped.rejected.single().reason)
        assertEquals(50.0, dropped.rejected.single().residualM, 1.0)
        val untied = solve(
            lines,
            VenueMap(emptyList(), listOf(radio("aa:aa:aa:aa:aa:01", 1000.0, 2000.0, 1.0, false)), emptyList()),
        ).single { it.placement.frame == "ar:1" }.placement
        assertEquals(INTO_VENUE, untied.into)
        assertTrue(untied.rejected.isEmpty())
        assertTrue(untied.seqs.contains(2))
        assertFalse(untied.seqs.contains(3))
        assertEquals(1000.0, untied.tx, 1e-6)
        assertEquals(2000.0, untied.ty, 1e-6)
    }

    @Test
    fun anOlderPlacementWithoutIntoIsWalkAndANewLineWritesInto() {
        val old = line(
            1,
            "placement",
            placement = StretchPlacement(1, "steps", GRADE_WEAK, 0.0, 0.0, 1.0, listOf(2)),
        )
        assertFalse(old.text().contains("\"into\""))
        val parsed = RecordedLine.parse(old.text()).placement!!
        assertNull(parsed.into)
        assertFalse(placementChanged(parsed, parsed.copy(into = INTO_WALK)))
        val fresh = solve(listOf(directionLine(1, 1, 0.0), pose(2, 1, 0.0, 0.0))).single().placement
        assertEquals(INTO_WALK, fresh.into)
        assertTrue(line(9, "placement", placement = fresh.copy(version = 1)).text().contains("\"into\":\"$INTO_WALK\""))
    }

    @Test
    fun theFirstFixWritesTheGpsOriginAndALaterFixKeepsIt() {
        val root = TestTemp.create("gps-origin")
        lateinit var recorder: WalkRecorder
        try {
        val runs = DirectoryRuns(File(root, "runs"))
        recorder = WalkRecorder(runs, LevelCatalog(File(root, "levels.json")), "d")
        val level = recorder.createLevel(null)
        recorder.start(level, RunInfo(stepDriftM = 10.0, moveNoticeM = 2.0), Clocks(1, 1))
        val runId = recorder.openRunId!!
        val runBefore = runs.readLines(runId).first { JSONObject(it).getString("type") == "run" }
        recorder.addPosition(
            Clocks(2, 2),
            LocationSnapshot(gps = Fix(37.0, -122.0, accuracyM = 40.0, timeMs = 1L)),
        )
        val afterFirst = recorder.recordedLines()
        val origins = afterFirst.filter { it.type == "level" && it.gpsOriginLat != null }
        assertEquals(1, origins.size)
        assertEquals(37.0, origins.single().gpsOriginLat!!, 0.0)
        assertEquals(-122.0, origins.single().gpsOriginLon!!, 0.0)
        val firstSlot = afterFirst.last { it.type == "segment" }.segmentEntries!![0]
        assertEquals(37.0, firstSlot.lat!!, 1e-6)
        assertEquals(-122.0, firstSlot.lon!!, 1e-6)
        assertEquals(runBefore, runs.readLines(runId).first { JSONObject(it).getString("type") == "run" })
        assertFalse(runBefore.contains("gps_origin"))
        val north = 30.0
        val laterLat = 37.0 + Math.toDegrees(north / 6_378_137.0)
        recorder.addPosition(
            Clocks(3, 3),
            LocationSnapshot(gps = Fix(laterLat, -122.0, accuracyM = 5.0, timeMs = 2L)),
        )
        val afterLater = recorder.recordedLines()
        val still = afterLater.filter { it.type == "level" && it.gpsOriginLat != null }
        assertEquals(1, still.size)
        assertEquals(37.0, still.single().gpsOriginLat!!, 0.0)
        assertEquals(-122.0, still.single().gpsOriginLon!!, 0.0)
        val movedSlot = afterLater.last { it.type == "segment" }.segmentEntries!![0]
        assertEquals(laterLat, movedSlot.lat!!, 1e-6)
        assertEquals(-122.0, movedSlot.lon!!, 1e-6)
        assertEquals(runBefore, runs.readLines(runId).first { JSONObject(it).getString("type") == "run" })
        recorder.close()
        } finally {
            if (::recorder.isInitialized) recorder.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun combinedGpsUsesTheFirstWalkOrigin() {
        val lat = 37.0
        val lon = -122.0
        val east = 30.0
        val lon2 = lon + Math.toDegrees(east / (6_378_137.0 * cos(Math.toRadians(lat))))
        val base = listOf(
            line(1, "level").copy(gpsOriginLat = lat, gpsOriginLon = lon, run = "base"),
            gpsAt(2, "base", lat, lon, 0.0, 0.0),
        )
        val moving = listOf(
            line(1, "level").copy(gpsOriginLat = lat, gpsOriginLon = lon2, run = "move"),
            gpsAt(2, "move", lat, lon2, 0.0, 0.0),
            gpsAt(3, "move", lat, lon, -east, 0.0),
            line(
                4,
                "placement",
                run = "move",
                placement = StretchPlacement(1, "gps", GRADE_WEAK, 50.0, 50.0, 1.0, listOf(3), into = INTO_WALK),
            ),
        )
        val rows = checkNotNull(combineRecords(
            listOf(
                CombinePart("", FrameRole.FIRST, records = base),
                CombinePart("", FrameRole.MOVING, records = moving),
            ),
            "new-run",
        ))
        val shared = rows.filter { it.location?.gps?.lat == lat && it.location?.gps?.lon == lon }
        assertEquals(2, shared.size)
        for (row in shared) {
            assertTrue(abs(row.mapX!! - 0.0) < 1.0)
            assertTrue(abs(row.mapY!! - 0.0) < 1.0)
        }
        val second = shared.first { it.sourceRun == "move" }
        assertEquals(-east, second.location!!.gpsEastM!!, 0.05)
        assertTrue(abs(second.mapX!! - second.location!!.gpsEastM!!) > 10.0)
        val origin = rows.first { it.sourceRun == "move" && it.location?.gps?.lon == lon2 }
        assertEquals(0.0, origin.location!!.gpsEastM!!, 0.0)
        assertTrue(abs(origin.mapX!! - east) < 1.0)
        assertTrue(abs(origin.mapY!! - 0.0) < 1.0)
    }

    @Test
    fun oneResponderOnALineStaysClosedAndABendOrThreePlaceIt() {
        val a = "aa:aa:aa:aa:aa:01"
        val b = "bb:bb:bb:bb:bb:02"
        val c = "cc:cc:cc:cc:cc:03"
        val strong = listOf(
            directionLine(1, 1, 0.0),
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
        )
        val closed = solve(strong).single { it.placement.frame == "ar:2" }.placement
        val line = solve(
            strong + listOf(
                rttAt(21, 2, 0.0, 0.0, a, 15.0),
                rttAt(22, 2, 10.0, 0.0, a, hypot(10.0, 15.0)),
                rttAt(23, 2, 20.0, 0.0, a, hypot(20.0, 15.0)),
            ),
        ).single { it.placement.frame == "ar:2" }.placement
        assertEquals("line", line.geometry)
        assertEquals(closed.grade, line.grade)
        assertEquals(closed.tx, line.tx, 0.0)
        assertEquals(closed.ty, line.ty, 0.0)
        assertEquals(closed.yawRad, line.yawRad)
        assertEquals(closed.scale, line.scale, 0.0)
        assertEquals(GRADE_UNPLACED, line.grade)
        val bent = solve(
            strong + listOf(
                rttAt(21, 2, 0.0, 0.0, a, 15.0),
                rttAt(22, 2, 10.0, 0.0, a, hypot(10.0, 15.0)),
                rttAt(23, 2, 10.0, 10.0, a, hypot(10.0, 5.0)),
            ),
        ).single { it.placement.frame == "ar:2" }.placement
        assertEquals("ok", bent.geometry)
        assertEquals(GRADE_WEAK, bent.grade)
        val bad = solve(
            strong + listOf(
                rttAt(21, 2, 0.0, 0.0, a, 100.0),
                rttAt(22, 2, 10.0, 0.0, a, 100.0),
                rttAt(23, 2, 10.0, 10.0, a, 100.0),
            ),
        ).single { it.placement.frame == "ar:2" }.placement
        assertNull(bad.geometry)
        assertEquals(closed.grade, bad.grade)
        assertEquals(closed.tx, bad.tx, 0.0)
        assertEquals(closed.ty, bad.ty, 0.0)
        val three = solve(
            strong + listOf(
                rttAt(21, 2, 0.0, 0.0, a, 15.0),
                rttAt(22, 2, 0.0, 0.0, b, 15.0),
                rttAt(23, 2, 0.0, 0.0, c, hypot(10.0, 10.0)),
                rttAt(24, 2, 10.0, 0.0, a, hypot(10.0, 15.0)),
                rttAt(25, 2, 10.0, 0.0, b, 5.0),
                rttAt(26, 2, 10.0, 0.0, c, 10.0),
                rttAt(27, 2, 20.0, 0.0, a, hypot(20.0, 15.0)),
                rttAt(28, 2, 20.0, 0.0, b, 5.0),
                rttAt(29, 2, 20.0, 0.0, c, hypot(10.0, 10.0)),
            ),
        ).single { it.placement.frame == "ar:2" }.placement
        assertEquals("ok", three.geometry)
        assertEquals(GRADE_STRONG, three.grade)
    }

    @Test
    fun stepHeadingDriftMeetsTheSecondFixAndOneFixDoesNotInventIt() {
        val rate = 0.02
        val ds = 0.75
        val n = 20
        val h0 = PI / 2.0
        val lines = ArrayList<RecordedLine>()
        var x = 0.0
        var y = 0.0
        var along = 0.0
        lines += stepAt(1, 0.0, 0.0, h0, 0L, east = 0.0, north = 0.0)
        for (i in 1..n) {
            val heading = h0 + rate * along
            x += ds * sin(heading)
            y += ds * cos(heading)
            along += ds
            val end = i == n
            lines += stepAt(
                i + 1,
                x,
                y,
                heading,
                i.toLong(),
                east = if (end) along else null,
                north = if (end) 0.0 else null,
            )
        }
        val rawEnd = lines.last().location!!.steps!!
        val solved = solve(lines).single().placement
        assertEquals("steps", solved.frame)
        assertEquals(rate, solved.headingDriftRadPerM!!, 1e-3)
        val index = placementIndexFrom(
            lines,
            mapOf(StretchRef("r", "L", "steps") to solved),
        )
        val drawnEnd = drawPlace(lines.last(), index)!!
        assertEquals(along, drawnEnd.x, 0.2)
        assertEquals(0.0, drawnEnd.y, 0.2)
        assertEquals(rawEnd.x, lines.last().location!!.steps!!.x, 0.0)
        assertEquals(rawEnd.y, lines.last().location!!.steps!!.y, 0.0)
        val mid = lines[n / 2]
        val drawnMid = drawPlace(mid, index)!!
        assertEquals(n / 2 * ds, drawnMid.x, 0.2)
        assertEquals(0.0, drawnMid.y, 0.2)
        val text = line(50, "placement", placement = solved.copy(version = 1)).text()
        assertEquals(1, JSONObject(text).getInt("v"))
        assertEquals(rate, RecordedLine.parse(text).placement!!.headingDriftRadPerM!!, 1e-3)
        val straight = listOf(
            stepAt(1, 0.0, 0.0, h0, 0L, east = 0.0, north = 0.0),
            stepAt(2, 15.0, 0.0, h0, 20L, east = 15.0, north = 0.0),
        )
        assertNull(solve(straight).single().placement.headingDriftRadPerM)
        val one = solve(listOf(stepAt(1, 0.0, 0.0, h0, 0L, east = 0.0, north = 0.0)) + lines.drop(1).map { row ->
            row.copy(location = row.location!!.copy(gps = null, gpsEastM = null, gpsNorthM = null))
        }).single().placement
        assertNull(one.headingDriftRadPerM)
    }

    @Test
    fun aLowFieldLowersCompassQualityUntilTheRunLowersTheMinimum() {
        assertEquals(25.0, PlaceSettings().fieldUtMin, 0.0)
        assertEquals(65.0, PlaceSettings().fieldUtMax, 0.0)
        fun placed(field: Double, settings: PlaceSettings = PlaceSettings()): StretchPlacement {
            return solve(
                listOf(
                    directionLine(1, 1, 0.0, fieldUt = field),
                    gpsAlong(2, 0.0, accuracy = 3.0),
                    gpsAlong(3, 11.0, accuracy = 3.0),
                ),
                settings = settings,
            ).single().placement
        }
        assertNull(placed(20.0).compassRejected)
        assertNull(placed(40.0).compassRejected)
        assertNull(placed(20.0, PlaceSettings(fieldUtMin = 10.0)).compassRejected)
        val root = TestTemp.create("field-band")
        lateinit var recorder: WalkRecorder
        try {
        recorder = WalkRecorder(DirectoryRuns(File(root, "runs")), LevelCatalog(File(root, "levels.json")), "d")
        val level = recorder.createLevel(null)
        recorder.start(level, RunInfo(fieldUtMin = 20.0, fieldUtMax = 70.0), Clocks(1, 1))
        val run = JSONObject(recorder.recordedLines().first { it.type == "run" }.text())
        assertEquals(20.0, run.getDouble("field_ut_min"), 0.0)
        assertEquals(70.0, run.getDouble("field_ut_max"), 0.0)
        assertEquals(1, run.getInt("v"))
        recorder.close()
        } finally {
            if (::recorder.isInitialized) recorder.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun anAzimuthPastTheOffAxisLimitIsNotUsed() {
        val strong = listOf(
            directionLine(1, 1, 0.0),
            pose(2, 1, 0.0, 0.0, east = 0.0, north = 0.0, accuracy = 2.0),
            pose(3, 1, 10.0, 0.0, east = 10.0, north = 0.0, accuracy = 2.0),
            uwbAt(10, 1, 0.0, 0.0, 15.0, null, null),
            uwbAt(11, 1, 10.0, 0.0, hypot(10.0, 15.0), null, null),
            uwbAt(12, 1, 0.0, 10.0, 5.0, null, null),
            pose(20, 2, 0.0, 0.0, drift = 100.0),
        )
        fun placed(azimuth: Double?, elevation: Double?, limit: Double): StretchPlacement {
            val sight = uwbAt(23, 2, 10.0, 10.0, hypot(10.0, 5.0), azimuth, elevation)
            val lines = strong + listOf(
                uwbAt(21, 2, 0.0, 0.0, 15.0, null, null),
                uwbAt(22, 2, 10.0, 0.0, hypot(10.0, 15.0), null, null),
                sight,
            )
            val placement = solve(lines, settings = PlaceSettings(uwbOffAxisDeg = limit))
                .single { it.placement.frame == "ar:2" }.placement
            assertEquals(azimuth, sight.uwbResult!!.azimuthDeg)
            return placement
        }
        val plain = placed(null, null, 60.0)
        val used = placed(0.0, 0.0, 60.0)
        val wideAzimuth = placed(80.0, 0.0, 60.0)
        val steep = placed(0.0, 80.0, 60.0)
        assertEquals("ok", plain.geometry)
        assertTrue(hypot(used.tx - plain.tx, used.ty - plain.ty) > 0.05)
        assertEquals(plain.tx, wideAzimuth.tx, 1e-6)
        assertEquals(plain.ty, wideAzimuth.ty, 1e-6)
        assertEquals(plain.tx, steep.tx, 1e-6)
        assertEquals(plain.ty, steep.ty, 1e-6)
        assertEquals(80.0, uwbAt(23, 2, 10.0, 10.0, 1.0, 80.0, 0.0).uwbResult!!.azimuthDeg!!, 0.0)
    }

    @Test
    fun aHundredFixesAlongNinetyNineMetersAreSolidAndRejectTheCompass() {
        val lines = listOf(directionLine(1, 1, 0.0)) + (0 until 100).map { i ->
            gpsAlong(2 + i, i.toDouble(), accuracy = 3.0)
        }
        val placement = solve(lines).single().placement
        assertEquals(GRADE_SOLID, placement.grade)
        assertNull(placement.compassRejected)
        assertNull(placement.rejectReason)
        assertEquals(100, placement.movingCount)
        assertEquals(listOf(2, 101), placement.seqs)
        val yaw = placement.yawRad!!
        assertTrue(yaw > 0.05 && yaw < PI / 6.0 - 0.05)
        val index = placementIndexFrom(lines, mapOf(StretchRef("r", "L", "ar:1") to placement))
        val end = drawPlace(lines.last(), index)!!
        val east = 99 * cos(PI / 6.0)
        val north = 99 * sin(PI / 6.0)
        val miss = hypot(end.x - east, end.y - north)
        assertTrue("end off the fixes by $miss", miss < 25.0)
    }

    @Test
    fun aStopOfOneHundredTwentyFixesKeepsThatCount() {
        val still = (0 until 120).map { i ->
            val clock = 10_000L + i * 1_000L
            pose(2 + i, 1, 0.0, 0.0, east = 0.0, north = 0.0, accuracy = 5.0, utc = clock, mono = clock)
        }
        val placement = solve(listOf(directionLine(1, 1, 0.0)) + still).single().placement
        assertEquals(120, placement.fixCount)
    }

    @Test
    fun anUnbiasedLStoresNoDriftAndASteadyBiasMeetsTheFixes() {
        val bend = listOf(
            stepAt(1, 0.0, 0.0, PI / 2.0, 0L, east = 0.0, north = 0.0),
            stepAt(2, 10.0, 0.0, PI / 2.0, 14L, east = 10.0, north = 0.0),
            stepAt(3, 10.0, 10.0, 0.0, 28L, east = 10.0, north = 10.0),
        )
        assertNull(solve(bend).single().placement.headingDriftRadPerM)
        val rate = Math.toRadians(2.0) / 10.0
        val ds = 0.75
        val n = 40
        val h0 = PI / 2.0
        val lines = ArrayList<RecordedLine>()
        var x = 0.0
        var y = 0.0
        var along = 0.0
        lines += stepAt(1, 0.0, 0.0, h0, 0L, east = 0.0, north = 0.0)
        for (i in 1..n) {
            val heading = h0 + rate * along
            x += ds * sin(heading)
            y += ds * cos(heading)
            along += ds
            val sample = i % 10 == 0 || i == n
            lines += stepAt(
                i + 1,
                x,
                y,
                heading,
                i.toLong(),
                east = if (sample) along else null,
                north = if (sample) 0.0 else null,
            )
        }
        val solved = solve(lines).single().placement
        assertEquals(rate, solved.headingDriftRadPerM!!, 1e-3)
        val index = placementIndexFrom(lines, mapOf(StretchRef("r", "L", "steps") to solved))
        val drawnEnd = drawPlace(lines.last(), index)!!
        assertEquals(along, drawnEnd.x, 0.5)
        assertEquals(0.0, drawnEnd.y, 0.5)
    }

    @Test
    fun elapsedRealtimeInterpolatesInsideTwoSecondsAndNotBeyond() {
        val early = pose(2, 1, 0.0, 0.0, utc = 1_000L, mono = 0L)
        val late = pose(3, 1, 10.0, 0.0, east = 5.0, north = 0.0, accuracy = 3.0, utc = 2_000L, mono = 1_000_000L)
        val gps = late.location!!.gps!!.copy(elapsedRealtimeMs = 500L)
        val inside = solve(listOf(directionLine(1, 1, 0.0), early, late.copy(location = late.location!!.copy(gps = gps)))).single().placement
        assertEquals(0.0, inside.tx, 0.05)
        val wide = late.copy(
            clocks = Clocks(2_000L, 3_000_000L),
            location = late.location!!.copy(gps = gps),
        )
        val outside = solve(listOf(directionLine(1, 1, 0.0), early, wide)).single().placement
        assertEquals(-5.0, outside.tx, 0.05)
        val bare = pose(4, 1, 8.0, 0.0, east = 1.0, north = 0.0, accuracy = 3.0, utc = 9_000L, mono = 9_000L)
        val other = pose(5, 1, 0.0, 0.0, utc = 1_000L, mono = 1_000L)
        val snapped = withGpsTime(bare, 1_000L)
        val nearest = solve(listOf(directionLine(1, 1, 0.0), other, snapped)).single().placement
        assertEquals(1.0, nearest.tx, 0.05)
    }

    @Test
    fun aLaterLevelsFirstStretchIsWeakAndDashed() {
        val lines = listOf(
            directionLine(1, 1, 0.0),
            pose(2, 1, 0.0, 0.0),
            directionLine(3, 1, 0.0, level = "A"),
            pose(4, 1, 1.0, 2.0).copy(level = "A"),
        )
        val solved = solve(lines)
        val later = solved.single { it.level == "A" }.placement
        assertEquals(GRADE_WEAK, later.grade)
        val attached = attach(lines)
        val index = placementIndexOf(attached)
        assertTrue(drawPlace(lines.first { it.seq == 4 }, index)!!.dashed)
        assertFalse(drawPlace(lines.first { it.seq == 2 }, index)!!.dashed)
        assertTrue(drawLevel(attached, "A", MapQuery(ShowMode.NONE)).samples.isEmpty())
        assertTrue(drawLevel(attached, "L", MapQuery(ShowMode.NONE)).samples.isEmpty())
    }

    @Test
    fun aStopStoresVerticalAccuracyFromTheStillFixes() {
        val lines = listOf(
            directionLine(1, 1, 0.0),
            pose(2, 1, 0.0, 0.0, east = 0.0, north = 0.0, accuracy = 4.0, utc = 1_000L, mono = 1_000L, raw = 5L).let { row ->
                val gps = row.location!!.gps!!.copy(verticalAccuracyM = 2.0, altitudeM = 10.0)
                row.copy(location = row.location!!.copy(gps = gps))
            },
            pose(3, 1, 0.1, 0.0, east = 1.0, north = 0.0, accuracy = 6.0, utc = 2_000L, mono = 2_000L, raw = 5L).let { row ->
                val gps = row.location!!.gps!!.copy(verticalAccuracyM = 4.0, altitudeM = 11.0)
                row.copy(location = row.location!!.copy(gps = gps))
            },
        )
        val placement = solve(lines).single().placement
        assertEquals(2, placement.fixCount)
        assertEquals(2.1693045781865616, placement.verticalAccuracyM!!, 1e-6)
    }

    @Test
    fun onePlacementErrorLinePerClassAndTheNextPassStillRuns() {
        val root = TestTemp.create("placement-error")
        lateinit var recorder: WalkRecorder
        try {
        recorder = WalkRecorder(DirectoryRuns(File(root, "runs")), LevelCatalog(File(root, "levels.json")), "d")
        val level = recorder.createLevel(null)
        recorder.start(level, RunInfo(stepDriftM = 10.0, moveNoticeM = 2.0), Clocks(1, 1))
        var pass = 0
        recorder.placementPassHook = {
            pass += 1
            if (pass == 1) throw IllegalStateException("boom")
            if (pass == 2) throw IllegalStateException("again")
            if (pass == 3) throw IllegalArgumentException("other")
        }
        recorder.addPosition(
            Clocks(2, 2),
            LocationSnapshot(arcore = ArFix("TRACKING", 1, ArPose(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0)), heading = 0.0),
        )
        recorder.joinPlacement()
        recorder.addPosition(
            Clocks(3, 3),
            LocationSnapshot(arcore = ArFix("TRACKING", 1, ArPose(1.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0)), heading = 0.0),
        )
        recorder.joinPlacement()
        recorder.addPosition(
            Clocks(4, 4),
            LocationSnapshot(arcore = ArFix("TRACKING", 1, ArPose(2.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0)), heading = 0.0),
        )
        recorder.joinPlacement()
        recorder.addPosition(
            Clocks(5, 5),
            LocationSnapshot(arcore = ArFix("TRACKING", 1, ArPose(3.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0)), heading = 0.0),
        )
        recorder.joinPlacement()
        assertTrue(recorder.recordedLines().none { it.type == "placement_error" || it.type == "placement" })
        assertEquals("java.lang.IllegalArgumentException", recorder.drawFailure)
        assertTrue(recorder.liveWalk().drawn.isNotEmpty())
        recorder.placementPassHook = null
        recorder.close()
        } finally {
            if (::recorder.isInitialized) recorder.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun aRunLineFreezesGpsResidualRms() {
        val wide = listOf(
            directionLine(1, 1, 0.0),
            pose(2, 1, 0.0, 0.0, east = 0.0, north = 0.0, accuracy = 1.0),
            pose(3, 1, 10.0, 0.0, east = 10.0, north = 3.5, accuracy = 1.0),
        )
        assertEquals(GRADE_SOLID, solve(wide).single().placement.grade)
        val frozen = freezePlace(PlaceSettings(gpsResidualRms = 9.0), RunInfo(gpsResidualRms = 2.5), 10.0)
        assertEquals(2.5, frozen.gpsResidualRms, 0.0)
        val missing = freezePlace(PlaceSettings(gpsResidualRms = 9.0), RunInfo(), 10.0)
        assertEquals(1.5, missing.gpsResidualRms, 0.0)
        val run = line(1, "run").copy(runInfo = RunInfo())
        val opened = placeSettingsFromRun(listOf(run), PlaceSettings(gpsResidualRms = 4.0))
        assertEquals(1.5, opened.gpsResidualRms, 0.0)
        assertEquals(4.0, placeSettingsFromRun(emptyList(), PlaceSettings(gpsResidualRms = 4.0)).gpsResidualRms, 0.0)
    }

    private fun stepAt(
        seq: Int,
        x: Double,
        y: Double,
        heading: Double,
        raw: Long,
        east: Double?,
        north: Double?,
    ): RecordedLine {
        return line(
            seq,
            "position",
            location = LocationSnapshot(
                steps = StepSample(raw, heading, 0.75, x, y),
                goodSource = "steps",
                heading = heading,
                gps = if (east != null && north != null) Fix(1.0, 2.0, accuracyM = 2.0, timeMs = 1_000L + seq) else null,
                gpsEastM = east,
                gpsNorthM = north,
            ),
        )
    }

    private fun uwbAt(
        seq: Int,
        generation: Int,
        x: Double,
        z: Double,
        distance: Double,
        azimuth: Double?,
        elevation: Double?,
    ): RecordedLine {
        return pose(seq, generation, x, z).copy(
            type = "uwb",
            uwbResult = UwbSighting(
                address = "uwb-1",
                distanceM = distance,
                azimuthDeg = azimuth,
                elevationDeg = elevation,
                heading = if (azimuth != null || elevation != null) 0.0 else null,
            ),
        )
    }

    private fun RecordedLine.atClock(us: Long): RecordedLine {
        val gps = location?.gps?.copy(timeMs = us)
        val loc = if (gps == null) location else location?.copy(gps = gps)
        return copy(clocks = Clocks(us, us), location = loc)
    }

    private fun stepsOnly(seq: Int, x: Double, y: Double, clock: Long): RecordedLine {
        return line(
            seq,
            "position",
            utc = clock,
            mono = clock,
            location = LocationSnapshot(
                steps = StepSample(seq.toLong(), 0.0, 0.75, x, y),
                goodSource = "steps",
                heading = 0.0,
            ),
        )
    }

    private fun gpsOnly(seq: Int, east: Double, north: Double, accuracy: Double, clock: Long): RecordedLine {
        return line(
            seq,
            "gps",
            utc = clock,
            mono = clock,
            location = LocationSnapshot(
                gps = Fix(1.0, 2.0, accuracyM = accuracy, timeMs = clock),
                gpsEastM = east,
                gpsNorthM = north,
                goodSource = "gps",
            ),
        )
    }

    private fun gpsAt(seq: Int, run: String, lat: Double, lon: Double, east: Double, north: Double): RecordedLine {
        return line(
            seq,
            "position",
            run = run,
            location = LocationSnapshot(
                gps = Fix(lat, lon, accuracyM = 5.0, timeMs = seq.toLong()),
                gpsEastM = east,
                gpsNorthM = north,
                goodSource = "gps",
            ),
        )
    }

    private fun withGpsTime(line: RecordedLine, timeMs: Long?): RecordedLine {
        val gps = line.location!!.gps!!.copy(timeMs = timeMs)
        return line.copy(location = line.location!!.copy(gps = gps))
    }

    private fun rttAt(seq: Int, generation: Int, x: Double, z: Double, bssid: String, distance: Double): RecordedLine {
        return pose(seq, generation, x, z).copy(
            type = "rtt",
            rttBssid = bssid,
            rtt = RttFix(status = "success", distanceM = distance, distanceStddevM = 0.2, successes = 1),
        )
    }

    @Test
    fun anAcceptedBeaconPositionAnchorsWhenNoVenueRadioDoes() {
        val tie = listOf(VenueGps(1L, 37.0, -122.0, 3.0, 0.0, 0.0))
        val mark = pose(3, 1, 0.0, 0.0, type = "mark", bssid = "aa:aa:aa:aa:aa:01")
        val fix = atMeters(pose(4, 1, 0.0, 0.0, east = 0.0, north = 0.0, accuracy = 15.0), 0.0, 0.0)
        val beacon = BssidObs(
            bssid = "aa:aa:aa:aa:aa:01",
            rssi = -40,
            freqMhz = 2412,
            heardUs = 1L,
            beaconX = 2.0,
            beaconY = 0.0,
            beaconFloor = "L",
            beaconPosition = "2,0,L",
        )
        val scan = line(2, "scan").copy(bssids = listOf(beacon))
        val lines = listOf(directionLine(1, 1, 0.0), scan, mark, fix)
        val venue = VenueMap(emptyList(), emptyList(), tie)
        val anchored = solve(lines, venue).single { it.placement.frame == "ar:1" }.placement
        val radioSame = solve(
            listOf(directionLine(1, 1, 0.0), mark, fix),
            VenueMap(emptyList(), listOf(radio("aa:aa:aa:aa:aa:01", 2.0, 0.0, 0.5, false)), tie),
        ).single { it.placement.frame == "ar:1" }.placement
        assertEquals(radioSame.tx, anchored.tx, 1e-6)
        assertEquals(radioSame.ty, anchored.ty, 1e-6)
        assertEquals(1800.0 / 901.0, anchored.tx, 1e-4)
        assertEquals(0.0, anchored.ty, 1e-4)
        assertTrue(anchored.seqs.contains(3))
        assertEquals(INTO_VENUE, anchored.into)
        assertTrue(anchored.rejected.none { it.reason == REJECT_FAR_FROM_WALK })

        val heavier = solve(
            listOf(directionLine(1, 1, 0.0), mark, fix),
            VenueMap(emptyList(), listOf(radio("aa:aa:aa:aa:aa:01", 2.0, 0.0, 5.0, false)), tie),
        ).single { it.placement.frame == "ar:1" }.placement
        assertEquals(1.8, heavier.tx, 1e-3)
        assertTrue(abs(heavier.tx - anchored.tx) > 0.05)

        val farScan = scan.copy(bssids = listOf(beacon.copy(beaconX = 200.0, beaconY = 0.0, beaconPosition = "200,0,L")))
        val far = solve(listOf(directionLine(1, 1, 0.0), farScan, mark, fix), venue)
            .single { it.placement.frame == "ar:1" }.placement
        assertFalse(far.seqs.contains(3))
        val farReject = far.rejected.single { it.seq == 3 }
        assertEquals(REJECT_FAR_FROM_WALK, farReject.reason)
        assertEquals(200.0, farReject.residualM, 1.0)

        val rejected = scan.copy(bssids = listOf(beacon.copy(beaconPositionReason = BEACON_REASON_OUT_OF_BOUNDS)))
        val dropped = solve(listOf(directionLine(1, 1, 0.0), rejected, mark, fix), venue)
            .single { it.placement.frame == "ar:1" }.placement
        assertFalse(dropped.seqs.contains(3))
        assertTrue(dropped.rejected.none { it.reason == REJECT_FAR_FROM_WALK })

        val untied = solve(lines, VenueMap.empty()).single { it.placement.frame == "ar:1" }.placement
        assertEquals(INTO_VENUE, untied.into)
        assertTrue(untied.seqs.contains(3))
        assertFalse(untied.seqs.contains(4))
        assertEquals(2.0, untied.tx, 1e-6)
        assertEquals(0.0, untied.ty, 1e-6)
        assertTrue(untied.rejected.isEmpty())

        val pinned = VenueGps(1L, 37.0, -122.0, 3.0, 8.0, 9.0)
        val both = solve(
            lines,
            VenueMap(emptyList(), listOf(radio("aa:aa:aa:aa:aa:01", 8.0, 9.0, 1.0, false)), listOf(pinned)),
        ).single { it.placement.frame == "ar:1" }.placement
        assertEquals(8.0, both.tx, 0.5)
        assertEquals(9.0, both.ty, 0.5)
        assertTrue(both.seqs.contains(3))
        assertTrue(both.rejected.none { it.reason == REJECT_FAR_FROM_WALK })
    }

    @Test
    fun rejectOnlyWriteWaitsAndOtherWritesImmediately() {
        val base = StretchPlacement(1, "ar:1", GRADE_STRONG, 0.0, 0.0, 1.0)
        assertEquals(PlacementWrite.NONE, placementWrite(base, base.copy(tx = 0.1), 0.0, 0.0))
        assertEquals(PlacementWrite.OTHER, placementWrite(base, base.copy(grade = GRADE_SOLID), 0.0, 0.0))
        assertEquals(
            PlacementWrite.REJECT,
            placementWrite(base, base.copy(rejected = listOf(RejectedFix(1, 2.0, REJECT_RESIDUAL))), 0.0, 0.0),
        )
        assertFalse(rejectWriteBlocked(null, 1_000L))
        assertTrue(rejectWriteBlocked(1_000L, 1_000L + PLACE_REJECT_WRITE_MS - 1))
        assertFalse(rejectWriteBlocked(1_000L, 1_000L + PLACE_REJECT_WRITE_MS))
    }

    @Test
    fun openSettingsStayOnTheRunLineAndASaveDoesNotRewriteIt() {
        val root = TestTemp.create("stretch-save")
        lateinit var recorder: WalkRecorder
        try {
        val runs = DirectoryRuns(File(root, "runs"))
        recorder = WalkRecorder(runs, LevelCatalog(File(root, "levels.json")), "d")
        val level = recorder.createLevel(null)
        recorder.start(level, RunInfo(stepDriftM = 10.0, gpsResidualRms = 1.25), Clocks(1, 1))
        val runJson = JSONObject(recorder.recordedLines().first { it.type == "run" }.text())
        assertEquals(PLACE_WRITE_M, runJson.getDouble("place_write_m"), 0.0)
        assertEquals(PLACE_WRITE_YAW_DEG, runJson.getDouble("place_write_yaw_deg"), 0.0)
        assertEquals(PLACE_WRITE_SCALE, runJson.getDouble("place_write_scale"), 0.0)
        val fromRun = placeSettingsFromRun(
            recorder.recordedLines(),
            PlaceSettings(gpsResidualRms = 9.0, stepDriftM = 4.0),
        )
        assertEquals(1.25, fromRun.gpsResidualRms, 0.0)
        recorder.addNorthAlignment(Clocks(2, 2), 1, 0.0, null)
        recorder.addPosition(
            Clocks(3, 3),
            LocationSnapshot(
                arcore = ArFix("TRACKING", 1, ArPose(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0)),
                gps = Fix(37.0, -122.0, accuracyM = 3.0, timeMs = 3L),
                heading = 0.0,
            ),
        )
        recorder.joinPlacement()
        val runLine = recorder.recordedLines().first { it.type == "run" }.text()
        val parsed = recorder.recordedLines()
        assertEquals(runLine, parsed.first { it.type == "run" }.text())
        assertFalse(hasPlacementSave(parsed))
        assertTrue(parsed.none { it.type == "placement" || it.type == "placement_save" || it.type == "placement_error" })
        countFullWalkSolves = true
        val solvesAt = fullWalkSolveCount.get()
        try {
            assertTrue(filePlacements(parsed).isNotEmpty())
            assertEquals(solvesAt, fullWalkSolveCount.get())
        } finally {
            countFullWalkSolves = false
            recorder.close()
        }
        } finally {
            if (::recorder.isInitialized) recorder.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun waitLldpReturnsTheAppendedLineAndTimesOut() {
        val root = TestTemp.create("stretch-lldp")
        lateinit var recorder: WalkRecorder
        try {
        recorder = WalkRecorder(DirectoryRuns(File(root, "runs")), LevelCatalog(File(root, "levels.json")), "d")
        val level = recorder.createLevel(null)
        recorder.start(level, RunInfo(stepDriftM = 10.0), Clocks(1, 1))
        val found = AtomicReference<RecordedLine?>()
        val thread = Thread { found.set(recorder.awaitNextLldp(2_000)) }
        thread.start()
        val end = System.nanoTime() + 1_000_000_000L
        while (found.get() == null && System.nanoTime() < end) {
            recorder.addLldp(Clocks(3, 3), 1, LldpId("chassis", "Gi1/0/1", "core"))
            Thread.sleep(10)
        }
        thread.join(2_000)
        assertNotNull(found.get())
        assertEquals("association", found.get()!!.type)
        assertNull(recorder.awaitNextLldp(40))
        recorder.close()
        } finally {
            if (::recorder.isInitialized) recorder.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun aSharedGpsTimeUsesTheBracketedPose() {
        val root = TestTemp.create("stretch-shared-time")
        lateinit var recorder: WalkRecorder
        try {
        recorder = WalkRecorder(DirectoryRuns(File(root, "runs")), LevelCatalog(File(root, "levels.json")), "d")
        val level = recorder.createLevel(null)
        recorder.start(level, RunInfo(stepDriftM = 10.0, moveNoticeM = 2.0), Clocks(1, 1))
        recorder.addNorthAlignment(Clocks(2, 2), 1, 0.0, null)
        val radius = 6_378_137.0
        val lat = 37.0
        fun place(east: Double, utc: Long, mono: Long, timeMs: Long?, elapsed: Long?) {
            val lon = -122.0 + Math.toDegrees(east / (radius * cos(Math.toRadians(lat))))
            val gps = if (timeMs != null) Fix(lat, lon, accuracyM = 3.0, timeMs = timeMs, elapsedRealtimeMs = elapsed) else null
            recorder.addPosition(
                Clocks(utc, mono),
                LocationSnapshot(
                    arcore = ArFix("TRACKING", 1, ArPose(east, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0)),
                    gps = gps,
                    heading = 0.0,
                ),
            )
        }
        place(0.0, 10_000L, 10_000L, 10_000L, null)
        place(20.0, 20_000L, 20_000L, 20_000L, null)
        recorder.joinPlacement()
        val run = recorder.openRunId!!
        assertEquals(GRADE_SOLID, recorder.liveWalk().drawn.getValue(StretchRef(run, level, "ar:1")).grade)
        val shared = 90_000L
        val elapsed = 10_500L
        val fixEast = 100.5
        val fixLon = -122.0 + Math.toDegrees(fixEast / (radius * cos(Math.toRadians(lat))))
        var injected = false
        recorder.placementPassHook = hook@{ batch ->
            if (injected || batch.any { it.location?.gps?.timeMs == shared }) return@hook
            injected = true
            val poses = listOf(100.0 to 10_000_000L, 101.0 to 11_000_000L, 103.0 to 12_000_000L)
            for ((index, pose) in poses.withIndex()) {
                recorder.addPosition(
                    Clocks(shared + index, pose.second),
                    LocationSnapshot(
                        arcore = ArFix("TRACKING", 1, ArPose(pose.first, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0)),
                        gps = Fix(lat, fixLon, accuracyM = 3.0, timeMs = shared, elapsedRealtimeMs = elapsed),
                        heading = 0.0,
                    ),
                )
            }
        }
        place(30.0, 30_000L, 30_000L, null, null)
        recorder.joinPlacement()
        recorder.placementPassHook = null
        val lines = recorder.recordedLines()
        assertEquals(3, lines.count { it.location?.gps?.timeMs == shared })
        val solved = solvePlacements(lines, mapOf(level to VenueMap.empty()), recorder.placeSettings())
        val got = recorder.liveWalk().drawn.getValue(StretchRef(run, level, "ar:1"))
        val item = solved.single { it.placement.frame == "ar:1" }.placement
        assertEquals(item.grade, got.grade)
        assertTrue(hypot(item.tx - got.tx, item.ty - got.ty) <= PLACE_WRITE_M)
        assertTrue(angDiff(item.yawRad ?: 0.0, got.yawRad ?: 0.0) <= Math.toRadians(PLACE_WRITE_YAW_DEG))
        val scale = maxOf(abs(item.scale), 1e-9)
        assertTrue(abs(item.scale - got.scale) <= PLACE_WRITE_SCALE * scale + 1e-9)
        assertEquals(item.headingDriftRadPerM, got.headingDriftRadPerM)
        assertEquals(item.into ?: INTO_WALK, got.into ?: INTO_WALK)
        recorder.close()
        } finally {
            if (::recorder.isInitialized) recorder.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun aLongWalkStaysFastAndAgreesWithOneFullSolve() {
        val root = TestTemp.create("stretch-long")
        lateinit var recorder: WalkRecorder
        try {
        recorder = WalkRecorder(DirectoryRuns(File(root, "runs")), LevelCatalog(File(root, "levels.json")), "d")
        val level = recorder.createLevel(null)
        recorder.start(level, RunInfo(stepDriftM = 10.0, moveNoticeM = 2.0), Clocks(1, 1))
        val linesBefore = recorder.liveWalk().lines
        val beforeCount = linesBefore.size
        recorder.addNorthAlignment(Clocks(2, 2), 1, 0.0, null)
        val pose = { east: Double ->
            ArFix("TRACKING", 1, ArPose(east, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0))
        }
        val radius = 6_378_137.0
        val lat = 37.0
        fun place(index: Int, withFix: Boolean) {
            val clock = 10_000L + index
            val east = index.toDouble()
            val lon = -122.0 + Math.toDegrees(east / (radius * cos(Math.toRadians(lat))))
            val gps = if (withFix) {
                Fix(lat, lon, accuracyM = 3.0, timeMs = clock)
            } else {
                null
            }
            recorder.addPosition(
                Clocks(clock, clock),
                LocationSnapshot(arcore = pose(east), gps = gps, heading = 0.0),
            )
        }
        repeat(40) { place(it, true) }
        recorder.joinPlacement()
        val run = recorder.openRunId!!
        assertEquals(GRADE_SOLID, recorder.liveWalk().drawn.getValue(StretchRef(run, level, "ar:1")).grade)
        var index = 40
        while (index < 1_200) {
            place(index, index % 4 == 0)
            if (index % 400 == 0) {
                recorder.addRtt(Clocks(20_000L + index, 20_000L + index), "aa:aa:aa:aa:aa:01", RttFix(status = "fail"), null)
                recorder.addBleBatch(Clocks(30_000L + index, 30_000L + index), listOf(BleSighting("aa:aa:aa:aa:aa:11", -60, null)))
            }
            index += 1
        }
        recorder.joinPlacement()
        repeat(3) {
            place(index, true)
            index += 1
            recorder.joinPlacement()
        }
        place(index, true)
        index += 1
        recorder.joinPlacement()
        val early = recorder.lastPassNanos
        while (index < 7_200) {
            place(index, index % 4 == 0)
            if (index % 500 == 0) {
                recorder.addScan(Clocks(40_000L + index, 40_000L + index), listOf(BssidObs("aa:aa:aa:aa:aa:21", -50, 2412, 1L)), null)
            }
            index += 1
        }
        recorder.joinPlacement()
        var placementBytes = 0
        for (line in recorder.recordedLines()) {
            if (line.type == "placement") placementBytes += line.text().toByteArray(Charsets.UTF_8).size + 1
        }
        assertEquals(0, placementBytes)
        while (index < 14_400) {
            place(index, index % 4 == 0)
            if (index % 800 == 0) {
                recorder.addRtt(Clocks(50_000L + index, 50_000L + index), "aa:aa:aa:aa:aa:01", RttFix(status = "fail"), null)
                recorder.addBleBatch(Clocks(60_000L + index, 60_000L + index), listOf(BleSighting("aa:aa:aa:aa:aa:12", -61, null)))
            }
            index += 1
        }
        recorder.joinPlacement()
        repeat(3) {
            place(index, true)
            index += 1
            recorder.joinPlacement()
        }
        place(index, true)
        recorder.joinPlacement()
        val late = recorder.lastPassNanos
        assertTrue("early=$early late=$late", late <= maxOf(early * 2, 5_000_000L))
        val linesAfter = recorder.liveWalk().lines
        assertNotSame(linesBefore, linesAfter)
        assertEquals(beforeCount, linesBefore.size)
        assertTrue(linesAfter.size > linesBefore.size)
        val scans = recorder.recordedLines().count { it.type == "scan" }
        assertTrue(scans >= 1)
        assertEquals(scans, recorder.liveWalk().lines.count { it.type == "scan" })
        val lines = recorder.recordedLines()
        val solved = solvePlacements(lines, mapOf(level to VenueMap.empty()), recorder.placeSettings())
        val live = recorder.liveWalk().drawn
        val item = solved.single { it.placement.frame == "ar:1" }
        val got = live.getValue(StretchRef(item.run, item.level, item.placement.frame))
        assertEquals(item.placement.grade, got.grade)
        assertTrue(hypot(item.placement.tx - got.tx, item.placement.ty - got.ty) <= PLACE_WRITE_M)
        assertTrue(angDiff(item.placement.yawRad ?: 0.0, got.yawRad ?: 0.0) <= Math.toRadians(PLACE_WRITE_YAW_DEG))
        val scale = maxOf(abs(item.placement.scale), 1e-9)
        assertTrue(abs(item.placement.scale - got.scale) <= PLACE_WRITE_SCALE * scale + 1e-9)
        assertEquals(item.placement.headingDriftRadPerM, got.headingDriftRadPerM)
        assertEquals(item.placement.into ?: INTO_WALK, got.into ?: INTO_WALK)
        recorder.close()
        } finally {
            if (::recorder.isInitialized) recorder.close()
            root.deleteRecursively()
        }
    }

    private fun solve(
        lines: List<RecordedLine>,
        venue: VenueMap = VenueMap.empty(),
        settings: PlaceSettings = PlaceSettings(),
    ): List<SolvedStretch> {
        return solvePlacements(lines, mapOf("L" to venue, "A" to venue, "B" to venue), settings)
    }

    private fun attach(lines: List<RecordedLine>): List<RecordedLine> {
        val solved = solve(lines)
        return lines + solved.map {
            line(20_000 + it.placement.frame.hashCode().and(0xffff), "placement", it.level, it.run, placement = it.placement.copy(version = 1))
        }
    }

    private fun bridgeLines(drift: Double): List<RecordedLine> {
        return listOf(
            directionLine(1, 2, 0.0),
            line(
                2,
                "position",
                location = LocationSnapshot(steps = StepSample(1L, 0.0, 0.75, 0.0, 0.0), goodSource = "steps", heading = 0.0),
            ),
            pose(3, 2, 1.0, -2.0, drift = drift, stepsAt = 0.4 to 0.0),
        )
    }

    private fun gpsAlong(seq: Int, x: Double, generation: Int = 1, accuracy: Double = 8.0): RecordedLine {
        val east = x * cos(PI / 6.0)
        val north = x * sin(PI / 6.0)
        return pose(seq, generation, x, 0.0, east = east, north = north, accuracy = accuracy)
    }

    private fun atField(recorder: WalkRecorder, clock: Long, x: Double) {
        val lat = 37.0
        val east = x * cos(PI / 6.0)
        val north = x * sin(PI / 6.0)
        val lon = -122.0 + Math.toDegrees(east / (6_378_137.0 * cos(Math.toRadians(lat))))
        val moved = lat + Math.toDegrees(north / 6_378_137.0)
        recorder.addPosition(
            Clocks(clock, clock),
            LocationSnapshot(
                arcore = ArFix("TRACKING", 1, ArPose(x, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0)),
                gps = Fix(moved, lon, accuracyM = 3.0, timeMs = clock),
                heading = 0.0,
            ),
        )
    }

    private fun directionLine(
        seq: Int,
        generation: Int,
        heading: Double,
        fieldUt: Double? = null,
        level: String = "L",
        err: Double? = null,
    ): RecordedLine {
        return line(seq, "segment", level = level).copy(
            segmentId = generation,
            segmentEntries = listOf(
                SegmentEntry(kind = "gps"),
                SegmentEntry(
                    kind = "direction",
                    heading = heading,
                    fieldUt = fieldUt,
                    azimuthAccuracy = err,
                ),
            ),
        )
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

    private fun originTie(): VenueGps = VenueGps(1L, 37.0, -122.0, 3.0, 0.0, 0.0)

    private fun atMeters(line: RecordedLine, east: Double, north: Double): RecordedLine {
        val gps = line.location?.gps ?: return line
        val lat0 = 37.0
        val lon0 = -122.0
        val lat = lat0 + Math.toDegrees(north / 6_378_137.0)
        val lon = lon0 + Math.toDegrees(east / (6_378_137.0 * cos(Math.toRadians(lat0))))
        return line.copy(location = line.location!!.copy(gps = gps.copy(lat = lat, lon = lon)))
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
        northAlignment: NorthAlignment? = null,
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
            northAlignment = northAlignment,
            markLabel = markLabel,
            markBssid = markBssid,
            placement = placement,
        )
    }

    @Test
    fun syntheticCameraClockwiseTurnPlacesClockwiseEastwardTurn() {
        val lines = listOf(
            directionLine(1, 1, 0.0),
            pose(2, 1, 0.0, 0.0),
            pose(3, 1, 0.0, -10.0),
            pose(4, 1, 10.0, -10.0),
        )
        val solved = solve(lines).single().placement
        assertEquals(GRADE_WEAK, solved.grade)
        val attached = attach(lines)
        val index = placementIndexOf(attached)
        val start = drawPlace(lines[1], index)!!
        val corner = drawPlace(lines[2], index)!!
        val end = drawPlace(lines[3], index)!!
        assertEquals(0.0, start.x, 1e-6)
        assertEquals(0.0, start.y, 1e-6)
        assertEquals(0.0, corner.x, 1e-6)
        assertEquals(10.0, corner.y, 1e-6)
        assertEquals(10.0, end.x, 1e-6)
        assertEquals(10.0, end.y, 1e-6)
    }

    @Test
    fun resumeAfterCloseCreatesNewSourceRunSegmentNotStepBridged() {
        val root = TestTemp.create("stretch-post-stop")
        lateinit var recorder: WalkRecorder
        try {
            recorder = WalkRecorder(DirectoryRuns(File(root, "runs")), LevelCatalog(File(root, "levels.json")), "d")
            val level = recorder.createLevel(null)
            recorder.start(level, RunInfo(stepDriftM = 10.0, moveNoticeM = 2.0), Clocks(1, 1_000L))
            val initialRun = checkNotNull(recorder.openRunId)
            assertNull(recorder.segmentRunId)
            assertEquals(initialRun, recorder.activeRunId)
            recorder.addNorthAlignment(Clocks(2, 2_000L), 1, 0.0, null)
            recorder.addPosition(
                Clocks(3, 3_000L),
                LocationSnapshot(
                    arcore = ArFix("TRACKING", 1, ArPose(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0)),
                    steps = StepSample(1L, 0.0, 0.75, 0.0, 0.0),
                    heading = 0.0,
                ),
            )
            recorder.addPosition(
                Clocks(4, 4_000L),
                LocationSnapshot(
                    arcore = ArFix("TRACKING", 1, ArPose(5.0, 0.0, -10.0, 0.0, 0.0, 0.0, 1.0)),
                    steps = StepSample(2L, 0.0, 0.75, 5.0, 10.0),
                    heading = 0.0,
                ),
            )
            recorder.joinPlacement()
            val preLines = recorder.recordedLines()
            assertTrue(recorder.liveWalk().drawn.isNotEmpty())
            assertTrue(preLines.none { it.type == "placement" || it.type == "north_align" })
            recorder.close()
            assertNull(recorder.openRunId)
            assertNull(recorder.segmentRunId)

            assertTrue(recorder.resume(initialRun))
            assertEquals(initialRun, recorder.openRunId)
            val segRun = checkNotNull(recorder.segmentRunId)
            assertNotEquals(initialRun, segRun)
            assertEquals(segRun, recorder.activeRunId)

            recorder.addNorthAlignment(Clocks(5, 5_000L), 2, 0.0, null)
            recorder.addPosition(
                Clocks(6, 6_000L),
                LocationSnapshot(
                    arcore = ArFix("TRACKING", 2, ArPose(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0)),
                    steps = StepSample(1L, 0.0, 0.75, 0.0, 0.0),
                    heading = 0.0,
                ),
            )
            recorder.joinPlacement()

            val linesAfter = recorder.recordedLines()
            val newPositions = linesAfter.filter { it.type == "position" && it.clocks.monoUs >= 5_000L }
            assertTrue(newPositions.isNotEmpty())
            assertTrue(newPositions.all { it.sourceRun == segRun })

            val placed = checkNotNull(recorder.liveWalk().drawn[StretchRef(segRun, level, "ar:2")])
            assertEquals(GRADE_WEAK, placed.grade)
            assertNull(placed.bridge)
            recorder.close()
        } finally {
            if (::recorder.isInitialized) recorder.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun compassNeedleFollowsTheDrawingYaw() {
        assertEquals(0.0, compassScreenHeading(0.0)!!, 1e-9)
        assertNull(compassScreenHeading(null))
        assertNull(compassScreenHeading(Double.NaN))
        val turned = compassScreenHeading(PI / 2.0)!!
        assertEquals(-1.0, sin(turned), 1e-9)
        assertEquals(0.0, cos(turned), 1e-9)
    }

    @Test
    fun openMapNeedleUsesTheOpenDrawingNotTheSelectedFit() {
        val base = FrameFit("open", "steps")
        val other = FrameFit("other", "steps")
        val fits = mapOf(base to Similarity(radians = 0.3), other to Similarity(radians = 1.2))
        assertEquals(0.3, openDrawingYaw(true, null, "open", "steps", fits)!!, 1e-9)
        assertEquals(0.0, openDrawingYaw(true, null, "open", "gps", mapOf(other to Similarity(radians = 1.2)))!!, 1e-9)
        assertNull(openDrawingYaw(false, 0.5, "open", "steps", fits))
        assertEquals(0.5, openDrawingYaw(true, 0.5, "open", "steps", fits)!!, 1e-9)
        assertNull(openDrawingYaw(true, Double.NaN, "open", "steps", fits))
    }

    @Test
    fun recordingNeedleSlashesUnplacedRawSteps() {
        val steps = line(
            1,
            "scan",
            location = LocationSnapshot(
                steps = StepSample(1L, 0.0, 0.75, 2.0, 3.0),
                goodSource = "steps",
            ),
        )
        assertNull(recordingCompassYaw(listOf(steps), "L", null))
        val gps = line(
            2,
            "position",
            location = LocationSnapshot(gpsEastM = 1.0, gpsNorthM = 2.0, goodSource = "gps"),
        )
        assertEquals(0.0, recordingCompassYaw(listOf(gps), "L", null)!!, 0.0)
        val placed = PlacementIndex(
            mapOf(StretchRef("r", "L", "steps") to StretchPlacement(1, "steps", GRADE_STRONG, 1.0, 2.0, 1.0, yawRad = 0.2)),
            emptyMap(),
        )
        assertEquals(0.0, recordingCompassYaw(listOf(steps), "L", placed)!!, 0.0)
        val lost = PlacementIndex(
            mapOf(StretchRef("r", "L", "steps") to StretchPlacement(1, "steps", GRADE_UNPLACED, 1.0, 2.0, 1.0)),
            emptyMap(),
        )
        assertNull(recordingCompassYaw(listOf(steps), "L", lost))
    }

    @Test
    fun reviewNeedleSlashesUnplacedSteps() {
        val steps = line(
            1,
            "scan",
            location = LocationSnapshot(
                steps = StepSample(1L, 0.0, 0.75, 2.0, 3.0),
                goodSource = "steps",
            ),
        )
        assertFalse(levelKnowsNorth(listOf(steps), "L"))
        assertNull(reviewDrawingYaw(listOf(steps), "L", null, "r", "steps", emptyMap()))
        assertNull(besideDrawingYaw(listOf(steps), "L", "r", "steps", emptyMap()))
        val fits = mapOf(FrameFit("r", "steps") to Similarity(radians = 0.3))
        assertEquals(0.3, reviewDrawingYaw(listOf(steps), "L", null, "r", "steps", fits)!!, 1e-9)
        assertEquals(0.3, besideDrawingYaw(listOf(steps), "L", "r", "steps", fits)!!, 1e-9)
        val gps = line(
            2,
            "position",
            location = LocationSnapshot(gpsEastM = 1.0, gpsNorthM = 2.0, goodSource = "gps"),
        )
        assertTrue(levelKnowsNorth(listOf(gps), "L"))
        assertEquals(0.0, reviewDrawingYaw(listOf(gps), "L", null, "r", "gps", emptyMap())!!, 0.0)
        assertEquals(0.0, besideDrawingYaw(listOf(gps), "L", "r", "gps", emptyMap())!!, 0.0)
        val placed = line(
            3,
            "placement",
            placement = StretchPlacement(1, "steps", GRADE_STRONG, 1.0, 2.0, 1.0),
        )
        assertTrue(levelKnowsNorth(listOf(steps, placed), "L"))
        assertEquals(0.0, reviewDrawingYaw(listOf(steps, placed), "L", null, "r", "steps", emptyMap())!!, 0.0)
        val lost = line(
            4,
            "placement",
            placement = StretchPlacement(1, "steps", GRADE_UNPLACED, 1.0, 2.0, 1.0),
        )
        assertFalse(levelKnowsNorth(listOf(steps, lost), "L"))
        assertNull(besideDrawingYaw(listOf(steps), "L", "r", "steps", mapOf(FrameFit("r", "steps") to Similarity(radians = Double.NaN))))
    }

    @Test
    fun eachMapNeedleUsesThatDrawingsBaseStretch() {
        val steps = line(
            1,
            "scan",
            location = LocationSnapshot(
                steps = StepSample(1L, 0.0, 0.75, 2.0, 3.0),
                goodSource = "steps",
            ),
        )
        val rotatedFirst = linkedMapOf(
            FrameFit("r", "ar:1") to Similarity(radians = 1.2),
            FrameFit("r", "steps") to Similarity(),
        )
        assertEquals(0.0, besideDrawingYaw(listOf(steps), "L", "r", "steps", rotatedFirst)!!, 0.0)
        val gps = line(
            2,
            "position",
            location = LocationSnapshot(gpsEastM = 1.0, gpsNorthM = 2.0, goodSource = "gps"),
        )
        assertEquals(
            0.0,
            besideDrawingYaw(listOf(gps), "L", "r", "gps", mapOf(FrameFit("r", "ar:1") to Similarity(radians = 1.2)))!!,
            0.0,
        )
        assertEquals(1.1, reviewMapNeedleYaw(true, 0.2, 1.1)!!, 0.0)
        assertEquals(0.2, reviewMapNeedleYaw(false, 0.2, 1.1)!!, 0.0)
        assertNull(reviewMapNeedleYaw(true, 0.2, null))
    }

    @Test
    fun agreeingDirectionsAreWeightedWithTheCompass() {
        val angle = Math.toRadians(10.0)
        fun at(seq: Int, x: Double) = pose(
            seq,
            1,
            x,
            0.0,
            east = x * cos(angle),
            north = x * sin(angle),
            accuracy = 3.0,
        )
        val placement = solve(listOf(directionLine(1, 1, 0.0), at(2, 0.0), at(3, 20.0))).single().placement
        val yaw = checkNotNull(placement.yawRad)
        assertTrue("yaw $yaw", yaw > Math.toRadians(2.0))
        assertTrue("yaw $yaw", yaw < angle)
        assertNull(placement.compassRejected)
        assertNull(placement.rejectReason)
    }

    @Test
    fun aLargeDirectionErrorAndNoSpreadLowersCompassQuality() {
        val bearing = PI / 2.0
        fun at(seq: Int, x: Double, north: Double): RecordedLine {
            val row = pose(seq, 1, x, 0.0, east = 0.0, north = north, accuracy = 3.0)
            return row.copy(location = row.location!!.copy(heading = null))
        }
        fun yaw(err: Double?): Double {
            val direction = directionLine(1, 1, 0.0, err = err)
            assertNull(direction.segmentEntries!![1].headingSpread)
            val placement = solve(listOf(direction, at(2, 0.0, 0.0), at(3, 2.0, 2.0))).single().placement
            return checkNotNull(placement.yawRad)
        }
        val full = yaw(null)
        val unknown = yaw(0.0)
        val loose = yaw(30.0)
        assertEquals(full, unknown, 1e-9)
        assertTrue(angDiff(full, 0.0) < angDiff(full, bearing))
        assertTrue(angDiff(loose, bearing) < angDiff(full, bearing))
    }

    @Test
    fun aCompassSpreadOfZeroIsUsed() {
        val angle = Math.toRadians(10.0)
        fun at(seq: Int, x: Double) = pose(
            seq,
            1,
            x,
            0.0,
            east = x * cos(angle),
            north = x * sin(angle),
            accuracy = 3.0,
        )
        val scan = line(
            6,
            "scan",
            location = LocationSnapshot(
                arcore = ArFix("TRACKING", 1, ArPose(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0)),
                goodSource = "arcore",
            ),
        ).copy(compassHeadingRad = angle, compassUncertaintyRad = 0.0)
        val placement = solve(listOf(directionLine(1, 1, 0.0), at(2, 0.0), at(3, 20.0), scan)).single().placement
        val yaw = checkNotNull(placement.yawRad)
        assertEquals(angle, yaw, 0.005)
        assertNull(placement.compassRejected)
        assertNull(placement.rejectReason)
    }

    @Test
    fun aSteadyHeadingWindowStoresSpreadZero() {
        val root = TestTemp.create("compass-spread")
        lateinit var recorder: WalkRecorder
        try {
            recorder = WalkRecorder(DirectoryRuns(File(root, "runs")), LevelCatalog(File(root, "levels.json")), "d")
            val level = recorder.createLevel(null)
            recorder.start(level, RunInfo(), Clocks(1, 1))
            recorder.noteDeclination(0.0)
            assertNull(recorder.compassInWindow(0, 10_000).first)
            recorder.addHeading(Clocks(1, 2_000), 0.4, 0.0)
            val one = recorder.compassInWindow(0, 10_000)
            assertEquals(0.4, one.first!!, 2e-4)
            assertEquals(0.0, one.second!!, 0.0)
            recorder.addHeading(Clocks(1, 3_000), 0.4, 0.0)
            val steady = recorder.compassInWindow(0, 10_000)
            assertEquals(0.4, steady.first!!, 2e-4)
            assertEquals(0.0, steady.second!!, 0.0)
            recorder.close()
        } finally {
            if (::recorder.isInitialized) recorder.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun openDrawsAStoredPlacementAndSolvesWhenGpsAndPositionAreInTheWalk() {
        val root = File("build/open-from-wm")
        root.deleteRecursively()
        root.mkdirs()
        try {
            val wm = File(root, "placed.wm")
            val track = File(root, "placed.track")
            val session = WalkSession(wm, track)
            val clocks = Clocks(1_000L, 2_000L)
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
            val packed = DoubleArray(16) { Double.NaN }
            packed[0] = 3.0
            packed[1] = 4.0
            packed[3] = 1.0
            session.reserveSegment(1)
            session.updateSegment(1, 0, packed)
            session.close()
            track.writeBytes(byteArrayOf(1, 2, 3, 4))
            val before = wm.length()
            val opened = openWalkFile(wm, track, emptyList(), emptyMap(), PlaceSettings())
            val drawn = checkNotNull(opened).drawn[StretchRef("run-1", "L", "ar:1")]
            assertEquals(GRADE_SOLID, checkNotNull(drawn).grade)
            assertEquals(3.0, drawn.tx, 1e-9)
            assertEquals(4.0, drawn.ty, 1e-9)
            assertEquals(before, wm.length())
            assertNull(recomputePose(wm, track, emptyList(), emptyMap(), PlaceSettings()))

            val solvedFile = File(root, "solved.wm")
            val solvedTrack = File(root, "solved.track")
            val again = WalkSession(solvedFile, solvedTrack)
            fun position(seq: Int, x: Double, east: Double): RecordedLine {
                return RecordedLine(
                    seq = seq,
                    type = "position",
                    device = "phone",
                    run = "run-1",
                    level = "L",
                    clocks = Clocks(seq.toLong(), seq.toLong() * 1000L),
                    location = LocationSnapshot(
                        steps = StepSample(seq.toLong(), 0.0, 0.75, x, 0.0),
                        goodSource = "steps",
                        gps = Fix(1.0, 2.0, accuracyM = 1.0, timeMs = 1_000L + seq),
                        gpsEastM = east,
                        gpsNorthM = 0.0,
                    ),
                )
            }
            again.append(position(1, 0.0, 0.0).copy(type = "gps"))
            again.append(position(2, 20.0, 5.2).copy(type = "gps"))
            again.append(position(3, 0.0, 0.0))
            again.append(position(4, 20.0, 5.2))
            again.close()
            solvedTrack.writeBytes(byteArrayOf(9, 9, 9))
            val solvedBefore = solvedFile.length()
            val solved = openWalkFile(solvedFile, solvedTrack, emptyList(), emptyMap(), PlaceSettings())
            assertNull(solved)
            assertEquals(solvedBefore, solvedFile.length())
        } finally {
            root.deleteRecursively()
        }
    }
}
