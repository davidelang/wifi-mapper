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
            scanAt(6, 0.0, 0.0, null).copy(location = LocationSnapshot(fused = Fix(37.0, -122.0, accuracyM = 1.0), steps = StepSample(1L, 0.0, 0.7, 0.0, 0.0))),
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
            ),
        )
        val other = steps(5, 1.0, 1.0).copy(level = "Other")
        val text = posed.text() + "\n" + other.text() + "\n"
        assertTrue(transformedMapPoints(listOf(posed), "L", Similarity.IDENTITY).isEmpty())
        assertEquals(text, applyMapPoints(text, emptyMap()))
        val sim = Similarity(tx = 10.0, ty = -3.0, radians = 0.0, scale = 1.0)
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
        val kept = applyMapPoints(torn, mapOf(4 to (1.0 to 2.0)))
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
            ),
        )
        val firstOther = camera(2, 3.0, 4.0).copy(run = "base", level = "Other")
        val mapped = camera(3, 8.0, 9.0).copy(run = "old", mapX = 1.5, mapY = 2.5)
        val stray = camera(4, 0.0, 0.0).copy(run = "old", level = "Other")
        val moving = camera(5, 1.0, 1.0).copy(run = "move")
        val noted = JSONObject(first.text())
        noted.put("note", "keep")
        val firstText = noted.toString() + "\n" + firstOther.text() + "\n"
        val mappedText = mapped.text() + "\n" + stray.text() + "\n"
        val movingText = moving.text() + "\n"
        val sim = Similarity(tx = 10.0, ty = -3.0, radians = 0.0, scale = 1.0)
        assertNull(
            combineWalkText(
                listOf(CombinePart(firstText, FrameRole.FIRST), CombinePart(stray.text() + "\n", FrameRole.MAPPED)),
                "L",
                "new",
                Similarity.IDENTITY,
            ),
        )
        val half = camera(3, 1.0, 1.0).copy(run = "old", mapX = 1.0)
        assertNull(
            combineWalkText(
                listOf(CombinePart(firstText, FrameRole.FIRST), CombinePart(half.text() + "\n", FrameRole.MAPPED)),
                "L",
                "new",
                Similarity.IDENTITY,
            ),
        )
        val combined = combineWalkText(
            listOf(
                CombinePart(firstText, FrameRole.FIRST),
                CombinePart(mappedText, FrameRole.MAPPED),
                CombinePart(movingText, FrameRole.MOVING),
            ),
            "L",
            "new-run",
            sim,
        )
        assertTrue(combined != null)
        assertFalse(combined!!.contains("condition"))
        val rows = parseWalkText(combined)
        assertEquals(listOf(1, 2, 3, 5), rows.map { it.seq })
        assertTrue(rows.all { it.run == "new-run" })
        assertEquals(listOf("base", "base", "old", "move"), rows.map { it.sourceRun })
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
        assertEquals(1.5, rows[2].mapX!!, 0.0)
        assertEquals(2.5, rows[2].mapY!!, 0.0)
        val expected = transformedMapPoints(listOf(moving), "L", sim)
        assertEquals(expected.getValue(5).first, rows[3].mapX!!, 1e-6)
        assertEquals(expected.getValue(5).second, rows[3].mapY!!, 1e-6)
        assertEquals(1.0, rows[3].location!!.arcore!!.pose.tx, 0.0)
        assertEquals(1.0, rows[3].location!!.arcore!!.pose.tz, 0.0)
        val drawn = drawLevel(rows, "L", MapQuery(ShowMode.SSID, ssid = "lobby"))
        val heard = drawn.samples.first { it.seq == 1 }
        assertEquals(-42, heard.blobRssi)
        assertEquals(1.0, heard.x, 0.0)
        assertEquals(2.0, heard.y, 0.0)
        val keptSource = camera(1, 0.0, 0.0).copy(run = "mid", sourceRun = "orig")
        val parked = camera(2, 0.0, 0.0).copy(run = "m", mapX = 0.0, mapY = 0.0)
        val again = combineWalkText(
            listOf(
                CombinePart(keptSource.text() + "\n", FrameRole.FIRST),
                CombinePart(parked.text() + "\n", FrameRole.MAPPED),
            ),
            "L",
            "newer",
            Similarity.IDENTITY,
        )
        val kept = parseWalkText(again!!).first { it.seq == 1 }
        assertEquals("orig", kept.sourceRun)
        assertEquals("newer", kept.run)
        val saved = camera(5, 1.0, 1.0).copy(run = "move", mapX = 4.0, mapY = 7.0)
        val identity = combineWalkText(
            listOf(
                CombinePart(first.text() + "\n", FrameRole.FIRST),
                CombinePart(saved.text() + "\n", FrameRole.MOVING),
            ),
            "L",
            "id-run",
            Similarity.IDENTITY,
        )
        val placed = parseWalkText(identity!!).first { it.seq == 5 }
        assertEquals(4.0, placed.mapX!!, 0.0)
        assertEquals(7.0, placed.mapY!!, 0.0)
        assertEquals(1.0, placed.location!!.arcore!!.pose.tx, 0.0)
        val otherLevel = camera(6, 1.0, 2.0).copy(run = "move", level = "Other")
        val shown = combineWalkText(
            listOf(
                CombinePart(first.text() + "\n", FrameRole.FIRST),
                CombinePart(otherLevel.text() + "\n", FrameRole.MOVING),
            ),
            "L",
            "shown-run",
            sim,
            movingLevelId = "Other",
        )
        val movedLevel = parseWalkText(shown!!).first { it.seq == 6 }
        val shownPoints = transformedMapPoints(listOf(otherLevel), "Other", sim)
        assertEquals(shownPoints.getValue(6).first, movedLevel.mapX!!, 1e-6)
        assertEquals(shownPoints.getValue(6).second, movedLevel.mapY!!, 1e-6)
        assertEquals(1.0, movedLevel.location!!.arcore!!.pose.tx, 0.0)
        assertEquals(2.0, movedLevel.location!!.arcore!!.pose.tz, 0.0)
        val savedOther = camera(7, 8.0, 9.0).copy(run = "old", level = "Other", mapX = 1.5, mapY = 2.5)
        val keptOther = combineWalkText(
            listOf(
                CombinePart(first.text() + "\n", FrameRole.FIRST),
                CombinePart(savedOther.text() + "\n", FrameRole.MAPPED),
            ),
            "L",
            "other-run",
            Similarity.IDENTITY,
        )
        val otherRow = parseWalkText(keptOther!!).first { it.seq == 7 }
        assertEquals(1.5, otherRow.mapX!!, 0.0)
        assertEquals(2.5, otherRow.mapY!!, 0.0)
        assertEquals(8.0, otherRow.location!!.arcore!!.pose.tx, 0.0)
        assertEquals(9.0, otherRow.location!!.arcore!!.pose.tz, 0.0)
        assertNull(
            combineWalkText(
                listOf(
                    CombinePart(first.text() + "\n", FrameRole.FIRST),
                    CombinePart(otherLevel.text() + "\n", FrameRole.MAPPED),
                ),
                "L",
                "no-map",
                Similarity.IDENTITY,
            ),
        )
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
        return placed(seq, label, LocationSnapshot(arcore = ArFix("TRACKING", 1, ArPose(x, 0.0, y, 0.0, 0.0, 0.0, 1.0))))
    }

    private fun steps(seq: Int, x: Double, y: Double, label: String? = null): RecordedLine {
        return placed(seq, label, LocationSnapshot(steps = StepSample(seq.toLong(), 0.0, 0.7, x, y)))
    }

    private fun markAt(seq: Int, x: Double, y: Double, label: String): RecordedLine {
        return placed(seq, label, LocationSnapshot(arcore = ArFix("TRACKING", 1, ArPose(x, 0.0, y, 0.0, 0.0, 0.0, 1.0))))
    }

    private fun scanAt(seq: Int, x: Double, y: Double, gps: Fix?): RecordedLine {
        return placed(
            seq,
            null,
            LocationSnapshot(
                gps = gps,
                arcore = ArFix("TRACKING", 1, ArPose(x, 0.0, y, 0.0, 0.0, 0.0, 1.0)),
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
