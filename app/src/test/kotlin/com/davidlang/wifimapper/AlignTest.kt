package com.davidlang.wifimapper

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class AlignTest {
    @Test
    fun similarityRecoversShiftRotationAndScale() {
        val sim = Similarity(tx = 5.0, ty = 6.0, radians = Math.PI / 2.0, scale = 2.0)
        val pairs = listOf(
            pair(0.0, 0.0, sim),
            pair(1.0, 0.0, sim),
            pair(0.0, 1.0, sim),
        )
        val fit = fitSimilarity(pairs, lockScale = false)
        assertNotNullFit(fit)
        assertEquals(2.0, fit!!.scale, 1e-6)
        assertEquals(Math.PI / 2.0, fit.radians, 1e-6)
        assertEquals(5.0, fit.tx, 1e-6)
        assertEquals(6.0, fit.ty, 1e-6)
        assertTrue(anchorResiduals(pairs, fit).all { it.meters < 1e-6 })
    }

    @Test
    fun bothArcoreStretchesStartScaleAtOne() {
        val reference = listOf(camera(1, 0.0, 0.0), camera(2, 10.0, 0.0))
        val moving = listOf(camera(3, 0.0, 0.0), camera(4, 20.0, 0.0))
        assertTrue(scaleStartsLocked(placedFrames(reference, "L"), placedFrames(moving, "L")))
        val pairs = listOf(
            AnchorPair("a", 0.0, 0.0, 0.0, 0.0, 1.0, "tag"),
            AnchorPair("b", 20.0, 0.0, 10.0, 0.0, 1.0, "tag"),
        )
        val fit = fitSimilarity(pairs, lockScale = true)
        assertNotNullFit(fit)
        assertEquals(1.0, fit!!.scale, 0.0)
        assertEquals(0.0, fit.radians, 1e-6)
        val residuals = anchorResiduals(pairs, fit)
        assertTrue(residuals.all { abs(it.meters - 5.0) < 1e-6 })
        val freed = fitSimilarity(pairs, lockScale = false)
        assertNotNullFit(freed)
        assertEquals(0.5, freed!!.scale, 1e-6)
        assertTrue(anchorResiduals(pairs, freed).all { it.meters < 1e-6 })
    }

    @Test
    fun aStepsStretchLeavesScaleFree() {
        val reference = listOf(camera(1, 0.0, 0.0, "A"), camera(2, 10.0, 0.0, "B"))
        val moving = listOf(steps(3, 0.0, 0.0, "A"), steps(4, 20.0, 0.0, "B"))
        assertFalse(scaleStartsLocked(placedFrames(reference, "L"), placedFrames(moving, "L")))
        val fit = fitSimilarity(tagAnchors(reference, moving, "L", "L"), lockScale = false)
        assertNotNullFit(fit)
        assertEquals(0.5, fit!!.scale, 1e-6)
        assertEquals(0.0, fit.tx, 1e-5)
        assertEquals(0.0, fit.ty, 1e-5)
    }

    @Test
    fun oneStepsSampleAmongArcoreLeavesScaleFree() {
        val reference = listOf(camera(1, 0.0, 0.0), steps(2, 1.0, 0.0))
        val moving = listOf(camera(3, 0.0, 0.0))
        assertFalse(scaleStartsLocked(placedFrames(reference, "L"), placedFrames(moving, "L")))
    }

    @Test
    fun badLabelHasTheLargestResidual() {
        val reference = listOf(
            camera(1, 0.0, 0.0, "door"),
            camera(2, 10.0, 0.0, "hall"),
            camera(3, 0.0, 10.0, "window"),
        )
        val moving = listOf(
            camera(4, 0.0, 0.0, "door"),
            camera(5, 10.0, 0.0, "hall"),
            camera(6, 100.0, 100.0, "window"),
        )
        val pairs = tagAnchors(reference, moving, "L", "L")
        val fit = fitSimilarity(pairs, lockScale = true)
        assertNotNullFit(fit)
        val shown = residualsToShow(anchorResiduals(pairs, fit!!))
        assertEquals("window", shown.first().label)
        assertTrue(shown.first().meters > shown[1].meters)
        assertTrue(shown.first().meters > shown[2].meters)
    }

    @Test
    fun zeroMarksStayValidAndDoNotBlockTheMap() {
        val scan = camera(1, 2.0, 3.0)
        assertTrue(tagAnchors(listOf(scan), listOf(scan), "L", "L").isEmpty())
        assertNull(fitSimilarity(emptyList(), lockScale = true))
        val drawing = drawLevel(listOf(scan), "L", MapQuery(ShowMode.NONE))
        assertEquals(1, drawing.samples.size)
        assertEquals(listOf(listOf(0)), drawing.paths)
    }

    @Test
    fun transformDoesNotMergeFramesOrRewriteThePose() {
        val tracked = camera(1, 1.0, 2.0)
        val stepped = steps(2, 4.0, 5.0)
        val drawing = drawLevel(listOf(tracked, stepped), "L", MapQuery(ShowMode.NONE))
        assertEquals(listOf(listOf(0), listOf(1)), drawing.paths)
        assertEquals("ar:1", drawing.samples[0].frameKey)
        assertEquals("steps", drawing.samples[1].frameKey)
        val sim = Similarity(tx = 9.0, ty = -2.0, radians = 0.4, scale = 1.3)
        val moved = sim.apply(drawing.samples[0].x, drawing.samples[0].y)
        assertEquals(1.0, drawing.samples[0].x, 0.0)
        assertEquals(2.0, drawing.samples[0].y, 0.0)
        assertTrue(abs(moved.first - 1.0) > 1.0)
        val placed = placeSample(tracked)
        assertEquals(1.0, placed!!.x, 0.0)
        assertEquals(2.0, placed.y, 0.0)
    }

    @Test
    fun gpsInsideTheSettingAnchorsAndAWorseFixDoesNot() {
        assertEquals(15.0, WalkConstants.GPS_ANCHOR_ACCURACY_M, 0.0)
        val origin = Fix(37.0, -122.0, accuracyM = 5.0)
        val east = Fix(37.0, -122.0 + metersToLon(100.0, 37.0), accuracyM = 5.0)
        val reference = listOf(
            scanAt(1, 0.0, 0.0, origin),
            scanAt(2, 100.0, 0.0, east),
        )
        val moving = listOf(
            scanAt(3, 10.0, 0.0, origin),
            scanAt(4, 110.0, 0.0, east),
            scanAt(5, 10.0, 40.0, origin.copy(accuracyM = 40.0)),
            scanAt(6, 0.0, 0.0, null).copy(
                location = LocationSnapshot(
                    fused = Fix(37.0, -122.0, accuracyM = 1.0),
                    steps = StepSample(1L, 0.0, 0.7, 0.0, 0.0),
                    goodSource = "steps",
                ),
            ),
        )
        val anchors = gpsAnchors(reference, moving, "L", "L", WalkConstants.GPS_ANCHOR_ACCURACY_M)
        assertEquals(2, anchors.size)
        assertTrue(anchors.all { it.kind == "gps" })
        val fit = fitSimilarity(anchors, lockScale = true)
        assertNotNullFit(fit)
        assertEquals(-10.0, fit!!.tx, 0.05)
        assertEquals(0.0, fit.ty, 0.05)
        assertEquals(1.0, fit.scale, 1e-6)
    }

    @Test
    fun aGoodGpsFixDoesNotPullAgainstATag() {
        val origin = Fix(37.0, -122.0, accuracyM = 5.0)
        val east = Fix(37.0, -122.0 + metersToLon(100.0, 37.0), accuracyM = 5.0)
        val reference = listOf(
            scanAt(1, 0.0, 0.0, origin),
            scanAt(2, 100.0, 0.0, east),
            markAt(10, 0.0, 0.0, "door"),
            markAt(11, 0.0, 50.0, "hall"),
        )
        val far = Fix(37.0, -122.0 + metersToLon(50.0, 37.0), accuracyM = 5.0)
        val moving = listOf(
            scanAt(3, 10.0, 0.0, origin),
            scanAt(4, 110.0, 0.0, east),
            scanAt(5, 10.0, 25.0, far),
            markAt(12, 10.0, 0.0, "door"),
            markAt(13, 10.0, 50.0, "hall"),
        )
        val tags = tagAnchors(reference, moving, "L", "L")
        val gps = gpsAnchors(reference, moving, "L", "L", 15.0)
        assertEquals(2, tags.size)
        assertEquals(3, gps.size)
        val fit = fitSimilarity(tags + gps, lockScale = true)
        assertNotNullFit(fit)
        assertEquals(-10.0, fit!!.tx, 0.5)
        assertEquals(0.0, fit.ty, 0.5)
        val residuals = anchorResiduals(tags, fit)
        assertTrue(residuals.all { it.meters < 0.5 })
    }

    @Test
    fun positionFixIsAnAnchorAndTheSameTimeIsOne() {
        val origin = Fix(37.0, -122.0, accuracyM = 5.0, timeMs = 1L)
        val east = Fix(37.0, -122.0 + metersToLon(100.0, 37.0), accuracyM = 5.0, timeMs = 2L)
        val reference = listOf(
            scanAt(1, 0.0, 0.0, origin),
            scanAt(2, 100.0, 0.0, east),
        )
        val early = scanAt(3, 10.0, 0.0, origin).copy(type = "position")
        val again = scanAt(4, 80.0, 0.0, origin)
        val far = scanAt(5, 110.0, 0.0, east)
        val anchors = gpsAnchors(reference, listOf(early, again, far), "L", "L", 15.0)
        assertEquals(2, anchors.size)
        val fit = fitSimilarity(anchors, lockScale = true)
        assertNotNullFit(fit)
        assertEquals(-10.0, fit!!.tx, 0.05)
        assertEquals(0.0, fit.ty, 0.05)
        val tick = scanAt(6, 0.0, 0.0, origin).copy(
            type = "position",
            location = LocationSnapshot(gps = origin),
        )
        val stepped = scanAt(7, 10.0, 0.0, origin)
        val afterTick = gpsAnchors(reference, listOf(tick, stepped), "L", "L", 15.0)
        assertEquals(1, afterTick.size)
        assertEquals(10.0, afterTick[0].fromX, 0.05)
        assertEquals(0.0, afterTick[0].fromY, 0.05)
    }

    @Test
    fun alignmentWorksWithNoGps() {
        val reference = listOf(camera(1, 0.0, 0.0, "door"), camera(2, 0.0, 4.0, "hall"))
        val moving = listOf(camera(3, 3.0, 1.0, "door"), camera(4, 3.0, 5.0, "hall"))
        assertTrue(gpsAnchors(reference, moving, "L", "L", 15.0).isEmpty())
        val fit = fitSimilarity(tagAnchors(reference, moving, "L", "L"), lockScale = true)
        assertNotNullFit(fit)
        assertEquals(-3.0, fit!!.tx, 1e-6)
        assertEquals(-1.0, fit.ty, 1e-6)
        assertEquals(1.0, fit.scale, 0.0)
    }

    @Test
    fun staleOrLooseSatelliteFixesAreNotAnchors() {
        val fresh = Fix(1.0, 2.0, accuracyM = 15.0)
        val loose = Fix(1.0, 2.0, accuracyM = 15.01)
        val line = scanAt(1, 0.0, 0.0, fresh)
        assertEquals(15.0, freshSatellite(line, 15.0)!!.accuracyM!!, 0.0)
        assertNull(freshSatellite(line.copy(location = line.location!!.copy(gps = loose)), 15.0))
        assertNull(freshSatellite(line.copy(location = line.location!!.copy(gpsUpdating = false)), 15.0))
        assertNull(freshSatellite(line.copy(location = LocationSnapshot(network = fresh, steps = line.location!!.steps)), 15.0))
        assertNull(freshSatellite(scanAt(2, 0.0, 0.0, fresh.copy(accuracyM = null)), 15.0))
    }

    @Test
    fun rttDistanceDoesNotPlaceThePhone() {
        val ranged = RecordedLine(
            seq = 1,
            type = "rtt",
            device = "d",
            run = "r",
            level = "L",
            clocks = Clocks(1L, 1L),
            rttBssid = "aa:aa:aa:aa:aa:01",
            rtt = RttFix(status = "success", distanceM = 3.0),
        )
        assertNull(placeSample(ranged))
        assertTrue(placedFrames(listOf(ranged), "L").isEmpty())
        val stepped = steps(2, 5.0, 6.0).copy(
            bssids = listOf(
                BssidObs(
                    bssid = "aa:aa:aa:aa:aa:01",
                    rssi = -40,
                    freqMhz = 5180,
                    heardUs = 1L,
                    rtt = RttFix(status = "success", distanceM = 50.0),
                ),
            ),
        )
        val placed = placeSample(stepped)
        assertEquals(5.0, placed!!.x, 0.0)
        assertEquals(6.0, placed.y, 0.0)
        val drawing = drawLevel(listOf(ranged, stepped), "L", MapQuery(ShowMode.NONE))
        assertEquals(listOf(2), drawing.samples.map { it.seq })
        assertEquals(5.0, drawing.samples[0].x, 0.0)
        assertEquals(6.0, drawing.samples[0].y, 0.0)
    }

    @Test
    fun storedMapPointKeepsTheRecordedPose() {
        val posed = camera(4, 1.25, -2.5).copy(
            location = LocationSnapshot(
                arcore = ArFix("TRACKING", 3, ArPose(1.25, 8.0, -2.5, 0.0, 0.0, 0.0, 1.0)),
                steps = StepSample(9L, 0.2, 0.7, 4.5, 6.5),
                goodSource = "arcore",
            ),
        )
        val other = steps(5, 1.0, 1.0).copy(level = "Other")
        val text = posed.text() + "\n" + other.text() + "\n"
        assertTrue(transformedMapPoints(listOf(posed), "L", Similarity.IDENTITY).isEmpty())
        assertEquals(text, applyMapPoints(text, emptyMap()))
        val sim = Similarity(tx = 10.0, ty = -3.0, radians = 0.0, scale = 1.0)
        val stepped = steps(6, 4.0, 5.0)
        val onlyCamera = transformedMapPoints(listOf(posed, stepped), "L", sim, "ar:3")
        assertEquals(setOf(SourceSeq("r", 4)), onlyCamera.keys)
        assertEquals(11.25, onlyCamera.getValue(SourceSeq("r", 4)).first, 1e-6)
        val updated = applyMapPoints(text, transformedMapPoints(listOf(posed, other), "L", sim))
        val rows = updated.trimEnd().split('\n')
        assertEquals(other.text(), rows[1])
        val parsed = RecordedLine.parse(rows[0])
        assertEquals(1.25, parsed.location!!.arcore!!.pose.tx, 0.0)
        assertEquals(8.0, parsed.location!!.arcore!!.pose.ty, 0.0)
        assertEquals(-2.5, parsed.location!!.arcore!!.pose.tz, 0.0)
        assertEquals(4.5, parsed.location!!.steps!!.x, 0.0)
        assertEquals(6.5, parsed.location!!.steps!!.y, 0.0)
        assertEquals(11.25, parsed.mapX!!, 1e-6)
        assertEquals(-5.5, parsed.mapY!!, 1e-6)
        assertEquals(1.25, placeSample(parsed)!!.x, 0.0)
        assertEquals(-2.5, placeSample(parsed)!!.y, 0.0)
        assertTrue(rows[0].contains("\"arcore\""))
        assertFalse(other.text().contains("map_x"))
        val torn = updated + "{not-json"
        val kept = applyMapPoints(torn, mapOf(SourceSeq("r", 4) to (1.0 to 2.0)))
        assertTrue(kept.endsWith("{not-json"))
    }

    @Test
    fun combineKeepsThePoseAndWritesTheSharedFrame() {
        val first = camera(1, 1.0, 2.0).copy(
            run = "base",
            bssids = listOf(BssidObs("aa:aa:aa:aa:aa:01", -42, 2412, 1L, ssid = "lobby")),
            location = LocationSnapshot(
                arcore = ArFix("TRACKING", 1, ArPose(1.0, 8.0, 2.0, 0.0, 0.0, 0.0, 1.0)),
                steps = StepSample(1L, 0.2, 0.7, 4.5, 6.5),
                goodSource = "arcore",
            ),
        )
        val firstOther = camera(2, 3.0, 4.0).copy(run = "base", level = "Other")
        val noted = JSONObject(first.text())
        noted.put("note", "keep")
        val firstText = noted.toString() + "\n" + firstOther.text() + "\n"
        val stepsKey = StretchKey("move", "L", "steps")
        val arKey = StretchKey("move", "L", "ar:4")
        val otherKey = StretchKey("old", "Other", "ar:1")
        val simSteps = Similarity(tx = 10.0, ty = -3.0, radians = 0.0, scale = 1.0)
        val simAr = Similarity(tx = 1.0, ty = 2.0, radians = 0.0, scale = 1.0)
        val simOther = Similarity(tx = 5.0, ty = 6.0, radians = 0.0, scale = 1.0)
        val stepped = steps(5, 1.0, 1.0).copy(run = "move")
        val arMoving = camera(6, 2.0, 2.0).copy(
            run = "move",
            location = LocationSnapshot(
                arcore = ArFix("TRACKING", 4, ArPose(2.0, 0.0, 2.0, 0.0, 0.0, 0.0, 1.0)),
                goodSource = "arcore",
            ),
        )
        val bare = camera(7, 9.0, 9.0).copy(run = "move", location = null)
        val movingText = stepped.text() + "\n" + arMoving.text() + "\n" + bare.text() + "\n{not-json\n"
        val otherLine = camera(4, 8.0, 9.0).copy(run = "old", level = "Other", mapX = 1.5, mapY = 2.5)
        assertEquals(
            otherKey,
            unlinedStretch(listOf(CombinePart(firstText, FrameRole.FIRST), CombinePart(otherLine.text() + "\n", FrameRole.MAPPED))),
        )
        val partial = combineWalkText(
            listOf(
                CombinePart(firstText, FrameRole.FIRST),
                CombinePart(movingText, FrameRole.MOVING, mapOf(arKey to simAr)),
            ),
            "new",
        )
        assertTrue(partial != null)
        val partialRows = parseWalkText(partial!!)
        assertTrue(partialRows.none { it.level == "L" })
        assertTrue(partialRows.any { it.level == "Other" })
        assertEquals(stepsKey, unlinedStretch(listOf(
            CombinePart(firstText, FrameRole.FIRST),
            CombinePart(movingText, FrameRole.MOVING, mapOf(arKey to simAr)),
        )))
        assertFalse(partInBaseFrame(listOf(otherLine), FrameRole.MAPPED, emptyMap(), listOf(first, firstOther)))
        assertTrue(
            partInBaseFrame(
                listOf(otherLine),
                FrameRole.MAPPED,
                mapOf(otherKey to simOther),
                listOf(first, firstOther),
            ),
        )
        val second = camera(3, 4.0, 5.0).copy(
            run = "base",
            location = LocationSnapshot(
                arcore = ArFix("TRACKING", 2, ArPose(4.0, 0.0, 5.0, 0.0, 0.0, 0.0, 1.0)),
                goodSource = "arcore",
            ),
        )
        assertEquals(
            StretchKey("base", "L", "ar:2"),
            unlinedStretch(
                listOf(
                    CombinePart(first.text() + "\n" + second.text() + "\n", FrameRole.FIRST),
                    CombinePart(stepped.text() + "\n", FrameRole.MOVING, mapOf(stepsKey to Similarity.IDENTITY)),
                ),
            ),
        )
        val combined = combineWalkText(
            listOf(
                CombinePart(firstText, FrameRole.FIRST),
                CombinePart(otherLine.text() + "\n", FrameRole.MAPPED, mapOf(otherKey to simOther)),
                CombinePart(movingText, FrameRole.MOVING, mapOf(stepsKey to simSteps, arKey to simAr)),
            ),
            "new-run",
        )
        assertTrue(combined != null)
        assertFalse(combined!!.contains("condition"))
        assertTrue(combined.contains("{not-json"))
        val rows = parseWalkText(combined)
        assertEquals(listOf(1, 2, 4, 5, 6, 7), rows.map { it.seq })
        assertTrue(rows.all { it.run == "new-run" })
        assertEquals(listOf("base", "base", "old", "move", "move", "move"), rows.map { it.sourceRun })
        val base = rows[0]
        assertEquals(1.0, base.location!!.arcore!!.pose.tx, 0.0)
        assertEquals(8.0, base.location!!.arcore!!.pose.ty, 0.0)
        assertEquals(2.0, base.location!!.arcore!!.pose.tz, 0.0)
        assertEquals(4.5, base.location!!.steps!!.x, 0.0)
        assertEquals(6.5, base.location!!.steps!!.y, 0.0)
        assertEquals(1.0, base.mapX!!, 1e-6)
        assertEquals(2.0, base.mapY!!, 1e-6)
        assertEquals("keep", JSONObject(combined.trim().lines()[0]).getString("note"))
        assertEquals(3.0, rows[1].mapX!!, 0.0)
        assertEquals(4.0, rows[1].mapY!!, 0.0)
        assertEquals(3.0, rows[1].location!!.arcore!!.pose.tx, 0.0)
        assertEquals(8.0, rows[2].location!!.arcore!!.pose.tx, 0.0)
        assertEquals(9.0, rows[2].location!!.arcore!!.pose.tz, 0.0)
        assertEquals(13.0, rows[2].mapX!!, 0.0)
        assertEquals(15.0, rows[2].mapY!!, 0.0)
        val expectedSteps = transformedMapPoints(listOf(stepped), "L", simSteps, "steps")
        assertEquals(expectedSteps.getValue(SourceSeq("move", 5)).first, rows[3].mapX!!, 1e-6)
        assertEquals(expectedSteps.getValue(SourceSeq("move", 5)).second, rows[3].mapY!!, 1e-6)
        assertEquals(1.0, rows[3].location!!.steps!!.x, 0.0)
        assertEquals(1.0, rows[3].location!!.steps!!.y, 0.0)
        val expectedAr = transformedMapPoints(listOf(arMoving), "L", simAr, "ar:4")
        assertEquals(expectedAr.getValue(SourceSeq("move", 6)).first, rows[4].mapX!!, 1e-6)
        assertEquals(expectedAr.getValue(SourceSeq("move", 6)).second, rows[4].mapY!!, 1e-6)
        assertEquals(2.0, rows[4].location!!.arcore!!.pose.tx, 0.0)
        assertEquals(2.0, rows[4].location!!.arcore!!.pose.tz, 0.0)
        assertEquals(4, rows[4].location!!.arcore!!.generation)
        assertNull(rows[5].mapX)
        assertNull(rows[5].location)
        val drawn = drawLevel(rows, "L", MapQuery(ShowMode.SSID, ssid = "lobby"))
        val heard = drawn.samples.first { it.seq == 1 }
        assertEquals(-42, heard.blobRssi)
        assertEquals(1.0, heard.x, 0.0)
        assertEquals(2.0, heard.y, 0.0)
        val keptSource = camera(1, 0.0, 0.0).copy(run = "mid", sourceRun = "orig")
        val parked = steps(2, 3.0, 4.0).copy(run = "m")
        val again = combineWalkText(
            listOf(
                CombinePart(keptSource.text() + "\n", FrameRole.FIRST),
                CombinePart(parked.text() + "\n", FrameRole.MAPPED, mapOf(StretchKey("m", "L", "steps") to Similarity.IDENTITY)),
            ),
            "newer",
        )
        val kept = parseWalkText(again!!).first { it.seq == 1 }
        assertEquals("orig", kept.sourceRun)
        assertEquals("newer", kept.run)
        val saved = steps(5, 1.0, 1.0).copy(run = "move", mapX = 4.0, mapY = 7.0)
        val before = saved.text()
        val identity = combineWalkText(
            listOf(
                CombinePart(first.text() + "\n", FrameRole.FIRST),
                CombinePart(before + "\n", FrameRole.MOVING, mapOf(stepsKey to Similarity.IDENTITY)),
            ),
            "id-run",
        )
        assertEquals(before, saved.text())
        val placed = parseWalkText(identity!!).first { it.seq == 5 }
        assertEquals(1.0, placed.mapX!!, 0.0)
        assertEquals(1.0, placed.mapY!!, 0.0)
        assertEquals(1.0, placed.location!!.steps!!.x, 0.0)
        val hand = Similarity(tx = 3.0, ty = 4.0, radians = 0.0, scale = 1.0)
        val handWalk = steps(9, 2.0, 2.0).copy(run = "hand")
        val handed = combineWalkText(
            listOf(
                CombinePart(first.text() + "\n", FrameRole.FIRST),
                CombinePart(handWalk.text() + "\n", FrameRole.MOVING, mapOf(StretchKey("hand", "L", "steps") to hand)),
            ),
            "hand-run",
        )
        val handRow = parseWalkText(handed!!).first { it.seq == 9 }
        assertEquals(5.0, handRow.mapX!!, 1e-6)
        assertEquals(6.0, handRow.mapY!!, 1e-6)
        assertEquals(2.0, handRow.location!!.steps!!.x, 0.0)
        val movedLevel = parseWalkText(
            combineWalkText(
                listOf(
                    CombinePart(first.text() + "\n", FrameRole.FIRST),
                    CombinePart(otherLine.text() + "\n", FrameRole.MAPPED, mapOf(otherKey to simOther)),
                ),
                "shown-run",
            )!!,
        ).first { it.seq == 4 }
        assertEquals(13.0, movedLevel.mapX!!, 0.0)
        assertEquals(15.0, movedLevel.mapY!!, 0.0)
        assertEquals(8.0, movedLevel.location!!.arcore!!.pose.tx, 0.0)
        val drawing = drawLevel(listOf(camera(1, 1.0, 0.0), steps(2, 4.0, 5.0)), "L", MapQuery(ShowMode.NONE))
        val moved = drawing.underFrames(mapOf(FrameFit("r", "ar:1") to Similarity(10.0, 0.0, 0.0, 1.0)))
        assertEquals(11.0, moved.samples.first { it.seq == 1 }.x, 0.0)
        assertEquals(4.0, moved.samples.first { it.seq == 2 }.x, 0.0)
    }

    @Test
    fun combinedFileKeepsThePictureFrame() {
        val firstA = camera(1, 0.0, 0.0).copy(run = "base", mapX = 5.0, mapY = 6.0)
        val firstB = camera(2, 9.0, 9.0).copy(run = "base", mapX = 5.0, mapY = 7.0)
        val stepped = steps(3, 1.0, 1.0).copy(run = "move")
        val sim = Similarity(tx = 2.0, ty = 3.0, radians = 0.0, scale = 1.0)
        val firstText = firstA.text() + "\n" + firstB.text() + "\n"
        val combined = combineWalkText(
            listOf(
                CombinePart(firstText, FrameRole.FIRST),
                CombinePart(stepped.text() + "\n", FrameRole.MOVING, mapOf(StretchKey("move", "L", "steps") to sim)),
            ),
            "new-run",
        )
        val rows = parseWalkText(combined!!)
        val screen = drawLevel(listOf(firstA, firstB), "L", MapQuery(ShowMode.NONE))
        val writtenA = rows.first { it.seq == 1 }
        val writtenB = rows.first { it.seq == 2 }
        assertEquals(0.0, writtenA.location!!.arcore!!.pose.tx, 0.0)
        assertEquals(0.0, writtenA.location!!.arcore!!.pose.tz, 0.0)
        assertEquals(9.0, writtenB.location!!.arcore!!.pose.tx, 0.0)
        assertEquals(9.0, writtenB.location!!.arcore!!.pose.tz, 0.0)
        assertEquals(screen.samples.first { it.seq == 1 }.x, writtenA.mapX!!, 0.0)
        assertEquals(screen.samples.first { it.seq == 1 }.y, writtenA.mapY!!, 0.0)
        assertEquals(screen.samples.first { it.seq == 2 }.x, writtenB.mapX!!, 0.0)
        assertEquals(screen.samples.first { it.seq == 2 }.y, writtenB.mapY!!, 0.0)
        assertEquals(5.0, writtenA.mapX!!, 0.0)
        assertEquals(6.0, writtenA.mapY!!, 0.0)
        assertEquals(5.0, writtenB.mapX!!, 0.0)
        assertEquals(7.0, writtenB.mapY!!, 0.0)
        val writtenMove = rows.first { it.seq == 3 }
        assertEquals(3.0, writtenMove.mapX!!, 0.0)
        assertEquals(4.0, writtenMove.mapY!!, 0.0)
        assertEquals(1.0, writtenMove.location!!.steps!!.x, 0.0)
        assertEquals(1.0, writtenMove.location!!.steps!!.y, 0.0)
        val storedBase = camera(1, 0.0, 0.0).copy(mapX = 5.0, mapY = 6.0)
        val storedSteps = steps(2, 1.0, 1.0).copy(mapX = 8.0, mapY = 8.0)
        val query = MapQuery(ShowMode.NONE)
        val stored = drawLevel(listOf(storedBase, storedSteps), "L", query, useStoredMap = true)
        val raw = drawLevel(listOf(storedBase, storedSteps), "L", query, useStoredMap = false)
        val shift = Similarity(tx = 10.0, ty = 0.0, radians = 0.0, scale = 1.0)
        val fitted = stored.placedByFits(raw, mapOf(FrameFit("r", "steps") to shift))
        assertEquals(5.0, fitted.samples.first { it.seq == 1 }.x, 0.0)
        assertEquals(6.0, fitted.samples.first { it.seq == 1 }.y, 0.0)
        assertEquals(11.0, fitted.samples.first { it.seq == 2 }.x, 0.0)
        assertEquals(1.0, fitted.samples.first { it.seq == 2 }.y, 0.0)
        val identity = stored.placedByFits(raw, mapOf(FrameFit("r", "steps") to Similarity.IDENTITY))
        assertEquals(5.0, identity.samples.first { it.seq == 1 }.x, 0.0)
        assertEquals(1.0, identity.samples.first { it.seq == 2 }.x, 0.0)
        assertEquals(1.0, identity.samples.first { it.seq == 2 }.y, 0.0)
    }

    @Test
    fun anchorsStayInsideOneStretch() {
        val reference = listOf(camera(1, 0.0, 0.0, "door"), steps(2, 0.0, 4.0, "hall"))
        val moving = listOf(camera(3, 3.0, 1.0, "door"), steps(4, 9.0, 9.0, "hall"))
        val onlySteps = tagAnchors(reference, moving, "L", "L", "steps", "steps")
        assertEquals(1, onlySteps.size)
        assertEquals("hall", onlySteps[0].label)
        assertEquals(9.0, onlySteps[0].fromX, 0.0)
        assertTrue(tagAnchors(reference, moving, "L", "L", "steps", "ar:1").isEmpty())
    }

    @Test
    fun proposeUsesTheStoredMapFrame() {
        val reference = listOf(
            camera(1, 0.0, 0.0, "door").copy(mapX = 5.0, mapY = 6.0),
            camera(2, 10.0, 0.0, "hall").copy(mapX = 15.0, mapY = 6.0),
        )
        val moving = listOf(
            camera(3, 0.0, 0.0, "door").copy(mapX = 50.0, mapY = 50.0),
            camera(4, 10.0, 0.0, "hall").copy(mapX = 60.0, mapY = 50.0),
        )
        val pairs = tagAnchors(reference, moving, "L", "L", "ar:1", "ar:1")
        val door = pairs.first { it.label == "door" }
        assertEquals(0.0, door.fromX, 0.0)
        assertEquals(0.0, door.fromY, 0.0)
        assertEquals(5.0, door.toX, 0.0)
        assertEquals(6.0, door.toY, 0.0)
        val fit = fitSimilarity(pairs, lockScale = true)
        assertNotNullFit(fit)
        assertEquals(5.0, fit!!.tx, 1e-6)
        assertEquals(6.0, fit.ty, 1e-6)
        assertEquals(1.0, fit.scale, 0.0)
        assertTrue(anchorResiduals(pairs, fit).all { it.meters < 1e-6 })
        assertTrue(tagAnchors(reference, moving, "L", "L", "ar:1", "steps").isEmpty())
        val origin = Fix(37.0, -122.0, accuracyM = 5.0)
        val east = Fix(37.0, -122.0 + metersToLon(100.0, 37.0), accuracyM = 5.0)
        val loose = origin.copy(accuracyM = 40.0)
        val gpsReference = listOf(
            scanAt(1, 0.0, 0.0, origin).copy(mapX = 5.0, mapY = 1.0),
            scanAt(2, 100.0, 0.0, east).copy(mapX = 105.0, mapY = 1.0),
            scanAt(7, 0.0, 40.0, loose).copy(mapX = 5.0, mapY = 41.0),
        )
        val gpsMoving = listOf(
            scanAt(3, 0.0, 0.0, origin).copy(mapX = 80.0, mapY = 80.0),
            scanAt(4, 100.0, 0.0, east).copy(mapX = 180.0, mapY = 80.0),
        )
        val gps = gpsAnchors(gpsReference, gpsMoving, "L", "L", 15.0, "ar:1", "ar:1")
        assertEquals(2, gps.size)
        assertEquals(0.0, gps[0].fromX, 0.0)
        assertEquals(0.0, gps[0].fromY, 0.0)
        val gpsFit = fitSimilarity(gps, lockScale = true)
        assertNotNullFit(gpsFit)
        assertEquals(5.0, gpsFit!!.tx, 0.05)
        assertEquals(1.0, gpsFit.ty, 0.05)
        assertTrue(anchorResiduals(gps, gpsFit).all { it.meters < 0.05 })
        assertTrue(gpsAnchors(gpsReference, gpsMoving, "L", "L", 15.0, "steps", "ar:1").isEmpty())
    }

    @Test
    fun handMoveKeepsThePivotAndTranslates() {
        val sim = Similarity(tx = 5.0, ty = 6.0, radians = 0.0, scale = 2.0)
        val turned = sim.nudge(LayerNudge(0.0, 0.0, Math.PI / 2.0, 1.0, 5.0, 6.0))
        val pivot = turned.apply(0.0, 0.0)
        assertEquals(5.0, pivot.first, 1e-6)
        assertEquals(6.0, pivot.second, 1e-6)
        assertEquals(Math.PI / 2.0, turned.radians, 1e-6)
        val shifted = sim.nudge(LayerNudge(1.5, -2.0, 0.0, 1.0, 5.0, 6.0))
        assertEquals(6.5, shifted.tx, 1e-6)
        assertEquals(4.0, shifted.ty, 1e-6)
        assertEquals(2.0, shifted.scale, 0.0)
    }

    @Test
    fun floorPinsUseTheSameSimilarity() {
        val fit = fitImageToPins(100, 50, listOf(0.0 to 0.0, 10.0 to 0.0))
        assertNotNullFit(fit)
        val corner = fit!!.apply(100.0, 0.0)
        assertEquals(10.0, corner.first, 1e-6)
        assertEquals(0.0, corner.second, 1e-6)
        assertEquals(0.1, fit.scale, 1e-6)
        val turned = fitImageToPins(100, 50, listOf(0.0 to 0.0, 0.0 to 10.0))
        assertNotNullFit(turned)
        val edge = turned!!.apply(100.0, 0.0)
        assertEquals(0.0, edge.first, 1e-5)
        assertEquals(10.0, edge.second, 1e-5)
        val three = fitImageToPins(100, 50, listOf(0.0 to 0.0, 10.0 to 0.0, 0.0 to 5.0))
        assertNotNullFit(three)
        val top = three!!.apply(0.0, 50.0)
        assertEquals(0.0, top.first, 1e-4)
        assertEquals(5.0, top.second, 1e-4)
        assertNull(fitImageToPins(100, 50, listOf(1.0 to 1.0)))
        assertFalse(initialImageSimilarity(0).isApplied())
        assertTrue(initialImageSimilarity(1000).isApplied())
    }

    @Test
    fun floorMetaKeepsSourceRunOnlyForTheWalksOwnPicture() {
        val sim = Similarity(tx = 2.0, ty = 3.0, radians = 0.0, scale = 0.5)
        val pins = listOf(1.0 to 2.0, 3.0 to 4.0)
        val own = FloorMeta(sim, pins, false, "walk-a")
        val text = own.toJson().toString()
        assertTrue(text.contains("\"source_run\":\"walk-a\""))
        val parsed = FloorMeta.parse(text)
        assertEquals("walk-a", parsed.sourceRun)
        assertEquals(pins, parsed.pins)
        assertEquals(2.0, parsed.transform.tx, 0.0)
        val venue = FloorMeta(sim, pins, true, null)
        val venueText = venue.toJson().toString()
        assertFalse(venueText.contains("source_run"))
        assertNull(FloorMeta.parse(venueText).sourceRun)
        assertTrue(FloorMeta.parse(venueText).hidden)
        val legacy = """{"tx":1,"ty":0,"radians":0,"scale":1,"hidden":false,"pins":[{"x":4,"y":5}]}"""
        val old = FloorMeta.parse(legacy)
        assertNull(old.sourceRun)
        assertEquals(4.0, old.pins.single().first, 0.0)
        assertNull(FloorMeta.parse("""{"tx":0,"ty":0,"radians":0,"scale":1,"hidden":false,"pins":[],"source_run":""}""").sourceRun)
    }

    @Test
    fun floorImageStaysInTheLevelFrame() {
        assertTrue(floorShownInPicture("walk-a", FloorPicture.OWN, "walk-a"))
        assertTrue(floorNudgeWrites("walk-a", FloorPicture.OWN, "walk-a"))
        assertTrue(floorPinWrites("walk-a", FloorPicture.OWN, "walk-a"))
        assertEquals("walk-a", floorSourceRunForPicture(FloorPicture.OWN, "walk-a"))
        assertTrue(floorShownInPicture(null, FloorPicture.VENUE, "walk-b"))
        assertTrue(floorNudgeWrites(null, FloorPicture.VENUE, "walk-b"))
        assertNull(floorSourceRunForPicture(FloorPicture.VENUE, "walk-b"))
        assertFalse(floorShownInPicture(null, FloorPicture.OWN, "walk-b"))
        assertFalse(floorNudgeWrites(null, FloorPicture.OWN, "walk-b"))
        assertFalse(floorPinWrites(null, FloorPicture.OWN, "walk-b"))
        assertFalse(floorShownInPicture("walk-a", FloorPicture.OWN, "walk-b"))
        assertFalse(floorNudgeWrites("walk-a", FloorPicture.OWN, "walk-b"))
        assertFalse(floorPinWrites("walk-a", FloorPicture.OWN, "walk-b"))
        assertTrue(floorShownInPicture("walk-a", FloorPicture.VENUE, "walk-b"))
        assertTrue(floorNudgeWrites("walk-a", FloorPicture.VENUE, "walk-b"))
        assertTrue(floorPinWrites("walk-a", FloorPicture.VENUE, "walk-b"))
        assertNull(floorSourceRunForPicture(FloorPicture.VENUE, "walk-b"))
        assertFalse(floorShownInPicture("", FloorPicture.OWN, "walk-a"))
        assertTrue(floorShownInPicture("", FloorPicture.VENUE, "walk-a"))
    }

    @Test
    fun heardBssidsAreStrongestFirstWithoutDuplicates() {
        val heard = heardForMark(
            listOf(
                BssidObs("aa:aa:aa:aa:aa:01", -80, 2412, 1L, ssid = "a"),
                BssidObs("bb:bb:bb:bb:bb:02", -40, 5180, 2L, ssid = "b"),
                BssidObs("AA:AA:AA:AA:AA:01", -30, 2412, 3L, ssid = "a"),
            ),
        )
        assertEquals(listOf("AA:AA:AA:AA:AA:01", "bb:bb:bb:bb:bb:02"), heard.map { it.bssid })
        assertEquals(-30, heard[0].rssi)
    }

    @Test
    fun missingMarkBssidStaysAbsent() {
        val plain = RecordedLine(
            seq = 1,
            type = "mark",
            device = "d",
            run = "r",
            level = "L",
            clocks = Clocks(1L, 1L),
            markLabel = "door",
        )
        assertFalse(plain.toJson().has("mark_bssid"))
        assertNull(RecordedLine.parse(plain.text()).markBssid)
        val named = plain.copy(markBssid = "aa:bb:cc:dd:ee:ff")
        assertEquals("aa:bb:cc:dd:ee:ff", named.toJson().getString("mark_bssid"))
        assertEquals("aa:bb:cc:dd:ee:ff", RecordedLine.parse(named.text()).markBssid)
        assertFalse(named.text().contains("null"))
    }

    @Test
    fun combinedUwbLineStoresMapAzimuthAndLeavesTheRecordedAngle() {
        val first = RecordedLine(
            seq = 1,
            type = "scan",
            device = "d",
            run = "base",
            level = "L",
            clocks = Clocks(1L, 1L),
            location = LocationSnapshot(
                gps = Fix(1.0, 2.0, bearingDeg = 123.4),
                arcore = ArFix("TRACKING", 1, ArPose(0.0, 8.0, 0.0, 0.1, 0.2, 0.3, 0.9)),
                steps = StepSample(9L, 0.55, 0.7, 3.0, 4.0),
                goodSource = "arcore",
            ),
        )
        val stepsAnchor = steps(2, 1.0, 2.0).copy(run = "move")
        val beforeAny = uwb(14, heading = 0.0, azimuth = 30.0, elevation = 0.5)
        val ahead = uwb(3, heading = 0.0, azimuth = 0.0, elevation = 4.0)
        val right = uwb(4, heading = 0.0, azimuth = 90.0, elevation = 4.0)
        val facingEast = uwb(5, heading = Math.PI / 2.0, azimuth = 0.0, elevation = 1.0)
        val noHeading = uwb(6, heading = null, azimuth = 10.0, elevation = 1.0)
        val noAzimuth = uwb(7, heading = 0.2, azimuth = null, elevation = 1.0)
        val cameraAnchor = camera(8, 2.0, 2.0).copy(
            run = "move",
            location = LocationSnapshot(
                arcore = ArFix("TRACKING", 4, ArPose(2.0, 0.0, 2.0, 0.1, 0.2, 0.3, 0.9)),
                goodSource = "arcore",
            ),
        )
        val turned = uwb(9, heading = 0.0, azimuth = 0.0, elevation = -1.0)
        val turnedRight = uwb(10, heading = 0.0, azimuth = 90.0, elevation = 2.0)
        val otherBefore = uwb(11, heading = 0.0, azimuth = 20.0, elevation = 0.0).copy(level = "Other")
        val otherAnchor = steps(12, 3.0, 3.0).copy(run = "move", level = "Other")
        val otherAhead = uwb(13, heading = 0.0, azimuth = 0.0, elevation = 5.0).copy(level = "Other")
        val yaw90 = RecordedLine(
            seq = 15,
            type = "scan",
            device = "d",
            run = "move",
            level = "Yaw",
            clocks = Clocks(1_015L, 1_015L),
            location = LocationSnapshot(
                arcore = ArFix(
                    "TRACKING",
                    1,
                    ArPose(0.0, 0.0, 0.0, 0.0, -Math.sqrt(2.0) / 2.0, 0.0, Math.sqrt(2.0) / 2.0),
                ),
                goodSource = "arcore",
            ),
        )
        val yawAhead = uwb(16, heading = 0.0, azimuth = 0.0, elevation = 0.0).copy(
            level = "Yaw",
            clocks = Clocks(1_016L, 1_016L),
        )
        val sources = listOf(
            beforeAny, stepsAnchor, ahead, right, facingEast, noHeading, noAzimuth,
            cameraAnchor, turned, turnedRight, otherBefore, otherAnchor, otherAhead,
            yaw90, yawAhead,
        )
        val movingText = sources.joinToString("\n") { it.text() } + "\n"
        val firstText = first.text() + "\n"
        val stepsSim = Similarity(tx = 10.0, ty = -3.0, radians = 0.0, scale = 2.0)
        val turnedSim = Similarity(tx = 1.0, ty = 2.0, radians = Math.PI / 2.0, scale = 3.0)
        val otherSim = Similarity.IDENTITY
        val combined = combineWalkText(
            listOf(
                CombinePart(firstText, FrameRole.FIRST),
                CombinePart(
                    movingText,
                    FrameRole.MOVING,
                    mapOf(
                        StretchKey("move", "L", "steps") to stepsSim,
                        StretchKey("move", "L", "ar:4") to turnedSim,
                        StretchKey("move", "Other", "steps") to otherSim,
                        StretchKey("move", "Yaw", "ar:1") to Similarity.IDENTITY,
                    ),
                ),
            ),
            "new-run",
        )
        assertTrue(combined != null)
        assertEquals(firstText.trimEnd(), first.text())
        assertEquals(movingText.trimEnd(), sources.joinToString("\n") { it.text() })
        assertFalse(first.text().contains("map_azimuth_deg"))
        assertFalse(sources.any { it.text().contains("map_azimuth_deg") })
        val rows = parseWalkText(combined!!)
        val bySeq = rows.associateBy { it.seq }
        val jsonRows = combined.trim().lines().filter { it.isNotBlank() }
        val base = JSONObject(jsonRows.first { JSONObject(it).getInt("seq") == 1 })
        val baseSrc = JSONObject(first.text())
        assertEquals(123.4, base.getJSONObject("gps").getDouble("bearing_deg"), 0.0)
        assertEquals(123.4, baseSrc.getJSONObject("gps").getDouble("bearing_deg"), 0.0)
        assertEquals(0.55, base.getJSONObject("steps").getDouble("heading"), 0.0)
        assertEquals(0.55, baseSrc.getJSONObject("steps").getDouble("heading"), 0.0)
        val pose = base.getJSONObject("arcore").getJSONObject("pose")
        val poseSrc = baseSrc.getJSONObject("arcore").getJSONObject("pose")
        assertEquals(0.1, pose.getDouble("qx"), 0.0)
        assertEquals(0.2, pose.getDouble("qy"), 0.0)
        assertEquals(0.3, pose.getDouble("qz"), 0.0)
        assertEquals(0.9, pose.getDouble("qw"), 0.0)
        assertEquals("arcore", base.getJSONObject("arcore").getString("pose_frame"))
        assertEquals("true_north", base.getJSONObject("gps").getString("bearing_frame"))
        assertEquals(poseSrc.getDouble("qx"), pose.getDouble("qx"), 0.0)
        assertEquals(poseSrc.getDouble("qw"), pose.getDouble("qw"), 0.0)
        assertFalse(pose.has("map_qx"))
        assertNull(bySeq.getValue(14).uwbResult!!.mapAzimuthDeg)
        assertFalse(JSONObject(jsonRows.first { JSONObject(it).getInt("seq") == 14 }).has("map_azimuth_deg"))
        assertEquals(30.0, bySeq.getValue(14).uwbResult!!.azimuthDeg!!, 0.0)
        assertEquals(0.0, bySeq.getValue(3).uwbResult!!.mapAzimuthDeg!!, 1e-6)
        assertEquals(90.0, bySeq.getValue(4).uwbResult!!.mapAzimuthDeg!!, 1e-6)
        assertEquals(90.0, bySeq.getValue(5).uwbResult!!.mapAzimuthDeg!!, 1e-6)
        assertNull(bySeq.getValue(6).uwbResult!!.mapAzimuthDeg)
        assertNull(bySeq.getValue(7).uwbResult!!.mapAzimuthDeg)
        assertEquals(-116.29479007058386, bySeq.getValue(9).uwbResult!!.mapAzimuthDeg!!, 1e-6)
        assertEquals(-26.29479007058385, bySeq.getValue(10).uwbResult!!.mapAzimuthDeg!!, 1e-6)
        assertNull(bySeq.getValue(11).uwbResult!!.mapAzimuthDeg)
        assertEquals(0.0, bySeq.getValue(13).uwbResult!!.mapAzimuthDeg!!, 1e-6)
        val rightRow = JSONObject(jsonRows.first { JSONObject(it).getInt("seq") == 4 })
        assertEquals(90.0, rightRow.getDouble("azimuth_deg"), 0.0)
        assertEquals("phone", rightRow.getString("azimuth_frame"))
        assertEquals(4.0, rightRow.getDouble("elevation_deg"), 0.0)
        assertEquals("phone", rightRow.getString("elevation_frame"))
        assertEquals(0.0, rightRow.getDouble("heading"), 0.0)
        assertEquals(90.0, rightRow.getDouble("map_azimuth_deg"), 1e-6)
        assertFalse(JSONObject(jsonRows.first { JSONObject(it).getInt("seq") == 6 }).has("map_azimuth_deg"))
        assertEquals(10.0, bySeq.getValue(6).uwbResult!!.azimuthDeg!!, 0.0)
        assertEquals(0.2, bySeq.getValue(7).uwbResult!!.heading!!, 0.0)
        assertEquals(-1.0, bySeq.getValue(9).uwbResult!!.elevationDeg!!, 0.0)
        assertEquals(0.1, bySeq.getValue(8).location!!.arcore!!.pose.qx, 0.0)
        assertEquals(0.9, bySeq.getValue(8).location!!.arcore!!.pose.qw, 0.0)
        val turnedPose = JSONObject(jsonRows.first { JSONObject(it).getInt("seq") == 8 })
            .getJSONObject("arcore").getJSONObject("pose")
        assertEquals(0.1, turnedPose.getDouble("qx"), 0.0)
        assertEquals(0.2, turnedPose.getDouble("qy"), 0.0)
        assertEquals(0.3, turnedPose.getDouble("qz"), 0.0)
        assertEquals(0.9, turnedPose.getDouble("qw"), 0.0)
        assertEquals(-0.14509525002200227, turnedPose.getDouble("map_qx"), 1e-9)
        assertEquals(-0.5078333750770081, turnedPose.getDouble("map_qy"), 1e-9)
        assertEquals(0.29019050004400465, turnedPose.getDouble("map_qz"), 1e-9)
        assertEquals(0.7980238751210128, turnedPose.getDouble("map_qw"), 1e-9)
        assertEquals(1.0, bySeq.getValue(2).location!!.steps!!.x, 0.0)
        assertEquals(0.0, bySeq.getValue(2).location!!.steps!!.heading!!, 0.0)
        assertFalse(JSONObject(jsonRows.first { JSONObject(it).getInt("seq") == 2 }).has("map_qx"))
        assertEquals(90.0, bySeq.getValue(16).uwbResult!!.mapAzimuthDeg!!, 1e-6)
        assertEquals(0.0, bySeq.getValue(16).uwbResult!!.heading!!, 0.0)
        assertEquals(0.0, bySeq.getValue(16).uwbResult!!.azimuthDeg!!, 0.0)
        val yawPose = JSONObject(jsonRows.first { JSONObject(it).getInt("seq") == 15 })
            .getJSONObject("arcore").getJSONObject("pose")
        assertFalse(yawPose.has("map_qx"))
        assertEquals(Math.PI / 2.0, arcoreYawRadians(0.0, -Math.sqrt(2.0) / 2.0, 0.0, Math.sqrt(2.0) / 2.0)!!, 1e-9)
    }

    @Test
    fun combinedFileKeepsBothSourcesWhenSequenceNumbersRepeat() {
        val aDoor = steps(1, 0.0, 0.0, "door").copy(run = "walk-a")
        val aWindow = steps(2, 0.0, 10.0, "window").copy(run = "walk-a")
        val bDoor = steps(1, 2.0, 1.0, "door").copy(run = "walk-b")
        val bWindow = steps(2, 2.0, 21.0, "window").copy(run = "walk-b")
        val skipped = steps(3, 4.0, 4.0).copy(run = "walk-b", level = "Skip")
        val firstText = aDoor.text() + "\n" + aWindow.text() + "\n"
        val movingText = bDoor.text() + "\n" + bWindow.text() + "\n" + skipped.text() + "\n"
        val fit = Similarity(tx = -2.0, ty = -1.0, radians = 0.0, scale = 0.5)
        val parts = listOf(
            CombinePart(firstText, FrameRole.FIRST),
            CombinePart(
                movingText,
                FrameRole.MOVING,
                mapOf(StretchKey("walk-b", "L", "steps") to fit),
            ),
        )
        assertEquals(
            listOf(StretchKey("walk-a", "L", "steps"), StretchKey("walk-b", "L", "steps"), StretchKey("walk-b", "Skip", "steps")),
            positionedStretches(parseWalkText(firstText + movingText)),
        )
        assertEquals(listOf(StretchKey("walk-b", "Skip", "steps")), unplacedStretches(parts))
        val combined = combineWalkText(parts, "new-run")
        assertTrue(combined != null)
        val keptIn = listOf(aDoor, aWindow, bDoor, bWindow)
        val outRows = parseWalkText(combined!!)
        assertEquals(keptIn.size, outRows.size)
        assertEquals(keptIn.size, combined.split('\n').count { it.isNotBlank() })
        assertTrue(outRows.none { it.level == "Skip" })
        val seqOnes = outRows.filter { it.seq == 1 }
        assertEquals(setOf("walk-a", "walk-b"), seqOnes.map { it.sourceRun }.toSet())
        assertEquals(0.0, seqOnes.first { it.sourceRun == "walk-a" }.location!!.steps!!.x, 0.0)
        assertEquals(2.0, seqOnes.first { it.sourceRun == "walk-b" }.location!!.steps!!.x, 0.0)
        val touched = applyMapPoints(combined, mapOf(SourceSeq("walk-a", 1) to (9.0 to 8.0)))
        val touchedRows = parseWalkText(touched)
        assertEquals(9.0, touchedRows.first { it.sourceRun == "walk-a" && it.seq == 1 }.mapX!!, 0.0)
        assertEquals(8.0, touchedRows.first { it.sourceRun == "walk-a" && it.seq == 1 }.mapY!!, 0.0)
        val other = touchedRows.first { it.sourceRun == "walk-b" && it.seq == 1 }
        val before = outRows.first { it.sourceRun == "walk-b" && it.seq == 1 }
        assertEquals(before.mapX!!, other.mapX!!, 0.0)
        assertEquals(before.mapY!!, other.mapY!!, 0.0)
        assertEquals(combined, applyMapPoints(combined, mapOf(SourceSeq("walk-b-missing", 1) to (1.0 to 1.0))))
        val plain = applyMapPoints(aDoor.text(), mapOf(SourceSeq("walk-a", 1) to (4.0 to 5.0)))
        assertEquals(4.0, RecordedLine.parse(plain.trim()).mapX!!, 0.0)
        val points = transformedMapPoints(listOf(aDoor, bDoor), "L", Similarity(1.0, 0.0, 0.0, 1.0), "steps", "walk-a")
        assertEquals(setOf(SourceSeq("walk-a", 1)), points.keys)
    }

    @Test
    fun northAnchoredStretchSolvesTranslationAndScaleOnly() {
        val refDoor = steps(1, 0.0, 0.0, "door").copy(
            run = "base",
            location = LocationSnapshot(
                steps = StepSample(1L, 0.2, 0.7, 0.0, 0.0),
                heading = 0.2,
                headingFrame = "magnetic",
                goodSource = "steps",
            ),
        )
        val refWindow = steps(2, 0.0, 10.0, "window").copy(
            run = "base",
            location = LocationSnapshot(
                steps = StepSample(2L, 0.4, 0.7, 0.0, 10.0),
                heading = 0.4,
                headingFrame = "magnetic",
                goodSource = "steps",
            ),
        )
        val movDoor = steps(1, 2.0, 1.0, "door").copy(
            run = "move",
            location = LocationSnapshot(
                steps = StepSample(1L, 1.1, 0.7, 2.0, 1.0),
                gps = Fix(37.0, -122.0, accuracyM = 5.0, bearingDeg = 12.0),
                heading = 1.1,
                headingFrame = "magnetic",
                goodSource = "steps",
            ),
        )
        val movWindow = steps(2, 2.0, 21.0, "window").copy(
            run = "move",
            location = LocationSnapshot(
                steps = StepSample(2L, 1.3, 0.7, 2.0, 21.0),
                heading = 1.3,
                headingFrame = "magnetic",
                goodSource = "steps",
            ),
        )
        val fit = fitMovingStretch(
            listOf(refDoor, refWindow),
            listOf(movDoor, movWindow),
            "L",
            "move",
            "steps",
            "base",
            "steps",
            lockScale = false,
            gpsLimitM = 15.0,
        )
        assertNotNullFit(fit)
        assertEquals(0.0, fit!!.radians, 0.0)
        assertEquals(0.5, fit.scale, 1e-6)
        assertEquals(-1.0, fit.tx, 1e-6)
        assertEquals(-0.5, fit.ty, 1e-6)
        val door = fit.apply(2.0, 1.0)
        val east = fit.apply(3.0, 1.0)
        assertEquals(door.second, east.second, 1e-6)
        assertTrue(east.first > door.first)
        val combined = combineWalkText(
            listOf(
                CombinePart(refDoor.text() + "\n" + refWindow.text() + "\n", FrameRole.FIRST),
                CombinePart(
                    movDoor.text() + "\n" + movWindow.text() + "\n",
                    FrameRole.MOVING,
                    mapOf(StretchKey("move", "L", "steps") to fit),
                ),
            ),
            "new-run",
        )
        val written = parseWalkText(combined!!).first { it.sourceRun == "move" && it.seq == 1 }
        assertEquals(1.1, written.location!!.heading!!, 0.0)
        assertEquals(1.1, written.location!!.steps!!.heading!!, 0.0)
        assertEquals(12.0, written.location!!.gps!!.bearingDeg!!, 0.0)
        assertEquals(2.0, written.location!!.steps!!.x, 0.0)
        val moveRow = combined.lineSequence().first { line ->
            line.startsWith("{") && JSONObject(line).optString("source_run") == "move" && JSONObject(line).optInt("seq") == 1
        }
        assertFalse(JSONObject(moveRow).has("map_qx"))
        val freeAr = listOf(
            camera(1, 0.0, 0.0, "door").copy(run = "base"),
            camera(2, 0.0, 10.0, "window").copy(run = "base"),
        )
        val turnedAr = listOf(
            camera(1, 0.0, 0.0, "door").copy(run = "move"),
            camera(2, 10.0, 0.0, "window").copy(run = "move"),
        )
        assertFalse(stretchNorthAnchored(turnedAr, "move", "L", "ar:1"))
        assertTrue(scaleStartsLocked(placedFrames(freeAr, "L"), placedFrames(turnedAr, "L")))
        assertFalse(scaleStartsLocked(placedFrames(listOf(refDoor), "L"), placedFrames(listOf(movDoor), "L")))
        val rotated = fitMovingStretch(freeAr, turnedAr, "L", "move", "ar:1", "base", "ar:1", lockScale = true, gpsLimitM = 15.0)
        assertNotNullFit(rotated)
        assertEquals(Math.PI / 2.0, rotated!!.radians, 1e-6)
        assertEquals(1.0, rotated.scale, 1e-6)
        val yaw = Math.PI / 2.0
        val anchoredRef = listOf(
            northAnchor(3, 1, yaw, "base"),
            camera(1, 0.0, 0.0, "door").copy(run = "base"),
            camera(2, 0.0, 10.0, "window").copy(run = "base"),
        )
        val anchoredMov = listOf(
            northAnchor(3, 1, yaw, "move"),
            arMark(1, "door", "move", -1.0, 2.0, heading = 0.7, bearing = 33.0),
            arMark(2, "window", "move", -1.0, 22.0, heading = 0.8, bearing = 34.0),
        )
        assertTrue(stretchNorthAnchored(anchoredMov, "move", "L", "ar:1"))
        val northFit = fitMovingStretch(
            anchoredRef,
            anchoredMov,
            "L",
            "move",
            "ar:1",
            "base",
            "ar:1",
            lockScale = false,
            gpsLimitM = 15.0,
        )
        assertNotNullFit(northFit)
        assertEquals(0.0, northFit!!.radians, 1e-9)
        assertEquals(0.5, northFit.scale, 1e-6)
        assertEquals(-1.0, northFit.tx, 1e-6)
        assertEquals(-0.5, northFit.ty, 1e-6)
        val northWindow = Similarity(radians = -yaw).apply(-1.0, 22.0)
        val once = northFit.apply(northWindow.first, northWindow.second)
        val writtenPoints = transformedMapPoints(anchoredMov, "L", northFit, "ar:1", "move")
        assertEquals(once.first, writtenPoints.getValue(SourceSeq("move", 2)).first, 1e-6)
        assertEquals(once.second, writtenPoints.getValue(SourceSeq("move", 2)).second, 1e-6)
        assertEquals(10.0, once.first, 1e-6)
        assertEquals(0.0, once.second, 1e-6)
        val northCombined = combineWalkText(
            listOf(
                CombinePart(anchoredRef.joinToString("\n") { it.text() } + "\n", FrameRole.FIRST),
                CombinePart(
                    anchoredMov.joinToString("\n") { it.text() } + "\n",
                    FrameRole.MOVING,
                    mapOf(StretchKey("move", "L", "ar:1") to northFit),
                ),
            ),
            "new-run",
        )
        val poseRow = JSONObject(northCombined!!.lineSequence().first { line ->
            line.startsWith("{") && JSONObject(line).optString("source_run") == "move" && JSONObject(line).optInt("seq") == 2
        })
        assertFalse(poseRow.getJSONObject("arcore").getJSONObject("pose").has("map_qx"))
        val keptHeading = parseWalkText(northCombined).first { it.sourceRun == "move" && it.seq == 1 }
        assertEquals(0.7, keptHeading.location!!.heading!!, 0.0)
        assertEquals(33.0, keptHeading.location!!.gps!!.bearingDeg!!, 0.0)
        val held = rotationHeldNudge(LayerNudge(1.0, 2.0, 0.4, 1.5, 3.0, 4.0), true)
        assertEquals(0.0, held.dRadians, 0.0)
        assertEquals(1.0, held.dx, 0.0)
        assertEquals(2.0, held.dy, 0.0)
        assertEquals(1.5, held.dScale, 0.0)
        assertEquals(rotationHeldNudge(LayerNudge(1.0, 2.0, 0.4, 1.5, 3.0, 4.0), false).dRadians, 0.4, 0.0)
        val typed = typedStretchSimilarity(1.0, 2.0, 90.0, 2.0, true)
        assertEquals(0.0, typed.radians, 0.0)
        assertEquals(1.0, typed.tx, 0.0)
        assertEquals(2.0, typed.scale, 0.0)
        assertEquals(Math.PI / 2.0, typedStretchSimilarity(1.0, 2.0, 90.0, 2.0, false).radians, 1e-9)
        assertEquals("Rotation stays 0.", rotationStaysNote(true))
        assertEquals("", rotationStaysNote(false))
        val lon0 = -122.0
        val tie = venueTiePoint(
            37.0,
            lon0 + metersToLon(20.0, 37.0),
            listOf(
                VenueGps(1L, 37.0, lon0, 3.0, 0.0, 0.0),
                VenueGps(2L, 37.0, lon0 + metersToLon(10.0, 37.0), 3.0, 0.0, 10.0),
            ),
        )
        assertTrue(tie != null)
        assertEquals(0.0, tie!!.first, 1e-3)
        assertEquals(20.0, tie.second, 1e-2)
        val image = fitImageToPins(100, 50, listOf(0.0 to 0.0, 0.0 to 10.0))
        assertNotNullFit(image)
        assertEquals(Math.PI / 2.0, image!!.radians, 1e-6)
        val origin = Fix(37.0, lon0, accuracyM = 3.0, timeMs = 1L)
        val eastFix = Fix(37.0, lon0 + metersToLon(10.0, 37.0), accuracyM = 3.0, timeMs = 2L)
        val referenceGps = listOf(
            gpsSteps(1, "base", 0.0, 0.0, origin),
            gpsSteps(2, "base", 0.0, 10.0, eastFix),
        )
        val movingGps = listOf(gpsSteps(1, "move", 5.0, 6.0, eastFix.copy(timeMs = 3L)))
        val gps = gpsAnchors(referenceGps, movingGps, "L", "L", 15.0)
        assertEquals(1, gps.size)
        assertEquals(0.0, gps[0].toX, 1e-2)
        assertEquals(10.0, gps[0].toY, 1e-2)
    }

    @Test
    fun floorNamesTheStretchItWasSavedFor() {
        val sim = Similarity(tx = 2.0, ty = 3.0, radians = 0.0, scale = 0.5)
        val pins = listOf(1.0 to 2.0)
        val walk = FloorMeta(sim, pins, false, "walk-a", "steps")
        val text = walk.toJson().toString()
        assertTrue(text.contains("\"source_run\":\"walk-a\""))
        assertTrue(text.contains("\"frame\":\"steps\""))
        val parsed = FloorMeta.parse(text)
        assertEquals("walk-a", parsed.sourceRun)
        assertEquals("steps", parsed.frame)
        val venue = FloorMeta(sim, pins, false, null, null)
        val venueText = venue.toJson().toString()
        assertFalse(venueText.contains("source_run"))
        assertFalse(venueText.contains("frame"))
        val own = listOf(
            camera(1, 0.0, 0.0).copy(run = "walk-a"),
            steps(2, 1.0, 1.0).copy(run = "walk-a"),
        )
        val other = listOf(steps(1, 3.0, 4.0).copy(run = "walk-b"))
        val lines = own + other
        val stepsKey = StretchKey("walk-a", "L", "steps")
        val cameraKey = StretchKey("walk-a", "L", "ar:1")
        assertTrue(floorShownInPicture("walk-a", FloorPicture.OWN, "file", "steps", stepsKey, lines, "L"))
        assertFalse(floorShownInPicture("walk-a", FloorPicture.OWN, "file", "steps", cameraKey, lines, "L"))
        assertTrue(floorShownInPicture("walk-b", FloorPicture.OWN, "file", null, StretchKey("walk-b", "L", "steps"), lines, "L"))
        assertFalse(floorShownInPicture("walk-b", FloorPicture.OWN, "file", null, cameraKey, lines, "L"))
        assertTrue(floorShownInPicture("walk-a", FloorPicture.VENUE, "other", "steps", StretchKey("walk-b", "L", "steps"), lines, "L"))
        assertTrue(floorNudgeWrites("walk-a", FloorPicture.OWN, "file", "steps", stepsKey, lines, "L"))
        assertFalse(floorPinWrites("walk-a", FloorPicture.OWN, "file", "ar:1", stepsKey, lines, "L"))
    }

    private fun northAnchor(seq: Int, generation: Int, heading: Double?, run: String): RecordedLine {
        return RecordedLine(
            seq = seq,
            type = "anchor",
            device = "d",
            run = run,
            level = "L",
            clocks = Clocks(seq.toLong(), seq.toLong()),
            anchor = NorthAnchor(generation, heading, "magnetic", "magnetic", null),
        )
    }

    private fun arMark(
        seq: Int,
        label: String,
        run: String,
        x: Double,
        y: Double,
        heading: Double,
        bearing: Double,
    ): RecordedLine {
        return camera(seq, x, y, label).copy(
            run = run,
            location = LocationSnapshot(
                arcore = ArFix("TRACKING", 1, ArPose(x, 0.0, y, 0.0, 0.0, 0.0, 1.0)),
                gps = Fix(37.0, -122.0, accuracyM = 4.0, bearingDeg = bearing),
                heading = heading,
                headingFrame = "magnetic",
                goodSource = "arcore",
            ),
        )
    }

    private fun gpsSteps(seq: Int, run: String, x: Double, y: Double, fix: Fix): RecordedLine {
        return steps(seq, x, y).copy(
            run = run,
            location = LocationSnapshot(
                steps = StepSample(seq.toLong(), 0.0, 0.7, x, y),
                gps = fix,
                goodSource = "steps",
            ),
        )
    }

    private fun uwb(seq: Int, heading: Double?, azimuth: Double?, elevation: Double): RecordedLine {
        return RecordedLine(
            seq = seq,
            type = "uwb",
            device = "d",
            run = "move",
            level = "L",
            clocks = Clocks(1_000L + seq, 1_000L + seq),
            uwbResult = UwbSighting(
                address = "ab:cd",
                distanceM = 1.5,
                azimuthDeg = azimuth,
                elevationDeg = elevation,
                heading = heading,
            ),
        )
    }

    private fun pair(x: Double, y: Double, sim: Similarity): AnchorPair {
        val (tx, ty) = sim.apply(x, y)
        return AnchorPair("p", x, y, tx, ty, 1.0, "tag")
    }

    private fun assertNotNullFit(fit: Similarity?) {
        assertTrue(fit != null)
    }

    private fun metersToLon(meters: Double, lat: Double): Double {
        return Math.toDegrees(meters / (6378137.0 * kotlin.math.cos(Math.toRadians(lat))))
    }

    private fun camera(seq: Int, x: Double, y: Double, label: String? = null): RecordedLine {
        return placed(
            seq,
            label,
            LocationSnapshot(
                arcore = ArFix("TRACKING", 1, ArPose(x, 0.0, y, 0.0, 0.0, 0.0, 1.0)),
                goodSource = "arcore",
            ),
        )
    }

    private fun steps(seq: Int, x: Double, y: Double, label: String? = null): RecordedLine {
        return placed(
            seq,
            label,
            LocationSnapshot(steps = StepSample(seq.toLong(), 0.0, 0.7, x, y), goodSource = "steps"),
        )
    }

    private fun markAt(seq: Int, x: Double, y: Double, label: String): RecordedLine {
        return placed(
            seq,
            label,
            LocationSnapshot(
                arcore = ArFix("TRACKING", 1, ArPose(x, 0.0, y, 0.0, 0.0, 0.0, 1.0)),
                goodSource = "arcore",
            ),
        )
    }

    private fun scanAt(seq: Int, x: Double, y: Double, gps: Fix?): RecordedLine {
        return placed(
            seq,
            null,
            LocationSnapshot(
                gps = gps,
                arcore = ArFix("TRACKING", 1, ArPose(x, 0.0, y, 0.0, 0.0, 0.0, 1.0)),
                goodSource = "arcore",
            ),
        )
    }

    private fun placed(seq: Int, label: String?, location: LocationSnapshot): RecordedLine {
        return RecordedLine(
            seq = seq,
            type = if (label == null) "scan" else "mark",
            device = "d",
            run = "r",
            level = "L",
            clocks = Clocks(1_000L + seq, 1_000L + seq),
            markLabel = label,
            location = location,
        )
    }
}
