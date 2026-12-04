package com.davidlang.wifimapper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

class PoseRecordTest {
    @Test
    fun defaultsMatchWalkConstantsAndDebugIsOff() {
        val settings = PoseRecordSettings()
        assertFalse(settings.recordEveryFrame)
        assertEquals(WalkConstants.POSE_RECORD_EVERY_FRAME, settings.recordEveryFrame)
        assertEquals(WalkConstants.POSE_DISTANCE_M, settings.distanceM, 0.0)
        assertEquals(WalkConstants.POSE_ELAPSED_S, settings.elapsedS, 0.0)
        assertEquals(WalkConstants.POSE_HEADING_DEG, settings.headingDeg, 0.0)
        assertEquals(WalkConstants.SECTION_JUMP_M, settings.sectionJumpM, 0.0)
        assertEquals(WalkConstants.STILL_ENTER_M, settings.stillEnterM, 0.0)
        assertEquals(WalkConstants.STILL_WINDOW_S, settings.stillWindowS, 0.0)
        assertEquals(WalkConstants.STILL_LEAVE_M, settings.stillLeaveM, 0.0)
        assertEquals(WalkConstants.STILL_ACCEL_STD, settings.stillAccelStd, 0.0)
        assertEquals(WalkConstants.UNCERTAINTY_GROWTH_M, settings.uncertaintyGrowthM, 0.0)
        assertEquals(2_000_000_000L, WalkConstants.SOURCE_MAX_AGE_NS)
    }

    @Test
    fun distanceAndElapsedEachResetBothCounters() {
        val distance = policy()
        assertEquals(1, distance.onCamera(at(0L, 0.0)).size)
        var t = 0L
        var x = 0.0
        repeat(7) {
            t += STEP_NS
            x += 0.25
            assertTrue(distance.onCamera(at(t, x)).isEmpty())
        }
        t += STEP_NS
        x += 0.25
        val byDistance = distance.onCamera(at(t, x))
        assertEquals(1, byDistance.size)
        assertEquals(2.0, byDistance[0].breadcrumb!!.dx, 0.0)
        assertTrue(distance.onCamera(at(5 * S, x)).isEmpty())
        val byTime = distance.onCamera(at(t + 5 * S, x))
        assertEquals(1, byTime.size)
        assertEquals(5 * S, byTime[0].breadcrumb!!.elapsedNs)

        val time = policy()
        time.onCamera(at(0L, 0.0))
        var walked = 0.0
        var at = 0L
        repeat(7) {
            at += STEP_NS
            walked += 0.25
            assertTrue(time.onCamera(at(at, walked)).isEmpty())
        }
        val held = walked
        val onTime = time.onCamera(at(5 * S, held))
        assertEquals(1, onTime.size)
        repeat(7) {
            at = 5 * S + STEP_NS
            walked += 0.25
            assertTrue(time.onCamera(at(at, walked)).isEmpty())
        }
        walked += 0.25
        val again = time.onCamera(at(5 * S + 2 * STEP_NS, walked))
        assertEquals(1, again.size)
        assertEquals(2.0, again[0].breadcrumb!!.dx, 0.0)
    }

    @Test
    fun aHeadingChangeOfThirtyDegreesIsAPoint() {
        val quiet = policy()
        quiet.onCamera(at(0L, 0.0))
        assertTrue(quiet.onCamera(at(TENTH, 0.0, yaw = Math.toRadians(29.0))).isEmpty())
        val turn = policy()
        turn.onCamera(at(0L, 0.0))
        val wrote = turn.onCamera(at(TENTH, 0.0, yaw = Math.toRadians(30.0)))
        assertEquals(1, wrote.size)
        assertEquals(Math.toRadians(30.0), wrote[0].breadcrumb!!.headingChangeRad, 1e-9)
    }

    @Test
    fun uncertaintyGrowthOfOneMeterIsAPoint() {
        val policy = policy()
        policy.onCamera(at(0L, 0.0, uncertainty = 1.0))
        assertTrue(policy.onCamera(at(TENTH, 0.0, uncertainty = 1.9)).isEmpty())
        val wrote = policy.onCamera(at(2 * TENTH, 0.0, uncertainty = 2.0))
        assertEquals(1, wrote.size)
        assertEquals(2.0, wrote[0].uncertaintyM, 0.0)
        assertEquals(1.0, wrote[0].breadcrumb!!.uncertaintyM, 1e-9)
    }

    @Test
    fun aPoseJumpStoresTheLastGoodPoseThenTheNewOneWithoutABreadcrumbAcrossIt() {
        val policy = policy()
        policy.onCamera(at(0L, 0.0))
        assertTrue(policy.onCamera(at(TENTH, 0.25)).isEmpty())
        val jump = policy.onCamera(at(2 * TENTH, 0.75))
        assertEquals(2, jump.size)
        assertEquals(PoseSlot.LAST_GOOD, jump[0].slot)
        assertEquals(0.25, jump[0].breadcrumb!!.dx, 0.0)
        assertEquals(PoseSlot.CURRENT, jump[1].slot)
        assertNull(jump[1].breadcrumb)
        var x = 0.75
        repeat(7) {
            x += 0.25
            assertTrue(policy.onCamera(at(S, x)).isEmpty())
        }
        x += 0.25
        val next = policy.onCamera(at(S + TENTH, x))
        assertEquals(1, next.size)
        assertEquals(2.0, next[0].breadcrumb!!.dx, 0.0)
    }

    @Test
    fun aGenerationChangeStoresTheLastGoodPoseAndDoesNotBreadcrumbAcrossIt() {
        val policy = policy()
        policy.onCamera(at(0L, 0.0, generation = 1))
        assertTrue(policy.onCamera(at(TENTH, 0.25, generation = 1)).isEmpty())
        val changed = policy.onCamera(at(2 * TENTH, 0.4, generation = 2))
        assertEquals(2, changed.size)
        assertEquals(PoseSlot.LAST_GOOD, changed[0].slot)
        assertEquals(0.25, changed[0].breadcrumb!!.dx, 0.0)
        assertEquals(PoseSlot.CURRENT, changed[1].slot)
        assertNull(changed[1].breadcrumb)
        var x = 0.4
        repeat(7) {
            x += 0.25
            assertTrue(policy.onCamera(at(S, x, generation = 2)).isEmpty())
        }
        x += 0.25
        val next = policy.onCamera(at(S + TENTH, x, generation = 2))
        assertEquals(1, next.size)
        assertEquals(2.0, next[0].breadcrumb!!.dx, 0.0)
    }

    @Test
    fun trackingLostStoresTheLastGoodPoseAndNotTheBadFrame() {
        val policy = policy()
        policy.onCamera(at(0L, 0.0))
        assertTrue(policy.onCamera(at(TENTH, 0.2)).isEmpty())
        val lost = policy.onCamera(at(2 * TENTH, 9.0, tracking = false))
        assertEquals(1, lost.size)
        assertEquals(PoseSlot.LAST_GOOD, lost[0].slot)
        assertEquals(0.2, lost[0].breadcrumb!!.dx, 1e-9)
        val back = policy.onCamera(at(3 * TENTH, 5.0))
        assertEquals(1, back.size)
        assertEquals(PoseSlot.CURRENT, back[0].slot)
        assertNull(back[0].breadcrumb)
    }

    @Test
    fun stillStartsInsideTheWindowAndEndsOutsideTheLeaveRadius() {
        val policy = policy()
        policy.onAccel(0L, 0.0, 0.0, 9.8)
        policy.onCamera(at(0L, 0.0))
        policy.onAccel(S, 0.0, 0.0, 9.8)
        val started = policy.onCamera(at(S, 0.0))
        assertEquals(1, started.size)
        assertTrue(policy.stillNow())
        assertTrue(policy.onCamera(at(S + TENTH, 0.25)).isEmpty())
        assertTrue(policy.stillNow())
        val ended = policy.onCamera(at(S + 2 * TENTH, 0.625))
        assertEquals(1, ended.size)
        assertFalse(policy.stillNow())

        val noisy = policy()
        noisy.onAccel(0L, 0.0, 0.0, 9.8)
        noisy.onCamera(at(0L, 0.0))
        noisy.onAccel(S, 0.0, 0.0, 10.3)
        assertTrue(noisy.onCamera(at(S, 0.0)).isEmpty())
        assertFalse(noisy.stillNow())
    }

    @Test
    fun aJumpClearsStillWithoutASeparateStillEnd() {
        val policy = policy()
        policy.onAccel(0L, 0.0, 0.0, 9.8)
        policy.onCamera(at(0L, 0.0))
        policy.onAccel(S, 0.0, 0.0, 9.8)
        assertEquals(1, policy.onCamera(at(S, 0.0)).size)
        assertTrue(policy.stillNow())
        val jump = policy.onCamera(at(S + TENTH, 0.5))
        assertEquals(1, jump.size)
        assertEquals(PoseSlot.CURRENT, jump[0].slot)
        assertNull(jump[0].breadcrumb)
        assertFalse(policy.stillNow())
    }

    @Test
    fun debugStoresEveryFrameIncludingNotTrackingAndNoBreadcrumb() {
        val policy = PoseRecordPolicy { PoseRecordSettings(recordEveryFrame = true) }
        val first = policy.onCamera(at(0L, 0.0))
        val second = policy.onCamera(at(TENTH, 3.0))
        val lost = policy.onCamera(at(2 * TENTH, 4.0, tracking = false))
        assertEquals(1, first.size)
        assertEquals(1, second.size)
        assertEquals(1, lost.size)
        assertEquals(PoseSlot.CURRENT, lost[0].slot)
        assertNull(first[0].breadcrumb)
        assertNull(second[0].breadcrumb)
        assertNull(lost[0].breadcrumb)
    }

    @Test
    fun anAnchorPoseUsesStillOrSpeedTimesTimingError() {
        assertEquals(3.0, anchorPoseUncertainty(true, 3.0, 4.0, 0.5), 0.0)
        assertEquals(hypot(3.0, 2.0), anchorPoseUncertainty(false, 3.0, 4.0, 0.5), 1e-9)

        val moving = policy()
        moving.onCamera(at(0L, 0.0))
        assertTrue(moving.onCamera(at(STEP_NS, 0.25)).isEmpty())
        val wrote = moving.onAnchor(at(2 * STEP_NS, 0.25), 3.0, 0.5, null)
        assertEquals(1, wrote.size)
        assertEquals(hypot(3.0, 2.0), wrote[0].uncertaintyM, 1e-9)

        val still = policy()
        still.onAccel(0L, 0.0, 0.0, 9.8)
        still.onCamera(at(0L, 0.0))
        still.onAccel(S, 0.0, 0.0, 9.8)
        assertTrue(still.onCamera(at(S, 0.0)).isNotEmpty())
        val held = still.onAnchor(at(S + TENTH, 0.0), 3.0, 0.5, 4.0)
        assertEquals(3.0, held[0].uncertaintyM, 0.0)
        assertTrue(still.onFloor(at(S + 2 * TENTH, 0.0, tracking = false)).isEmpty())
        assertEquals(1, still.onFloor(at(S + 3 * TENTH, 0.1)).size)
    }

    @Test
    fun resetDropsThePreviousStillDistanceAndLastPose() {
        val policy = policy()
        policy.onAccel(0L, 0.0, 0.0, 9.8)
        policy.onCamera(at(0L, 0.0))
        policy.onAccel(S, 0.0, 0.0, 9.8)
        assertEquals(1, policy.onCamera(at(S, 0.0)).size)
        assertTrue(policy.stillNow())
        policy.reset()
        assertFalse(policy.stillNow())
        val next = policy.onCamera(at(S + 30 * S, 20.0))
        assertEquals(1, next.size)
        assertEquals(PoseSlot.CURRENT, next[0].slot)
        assertNull(next[0].breadcrumb)
        assertTrue(policy.onCamera(at(S + 30 * S + TENTH, 20.25)).isEmpty())
    }

    private fun policy() = PoseRecordPolicy { PoseRecordSettings() }

    private fun at(
        timeNs: Long,
        x: Double,
        yaw: Double = 0.0,
        uncertainty: Double = 1.0,
        tracking: Boolean = true,
        generation: Int = 0,
    ) = PoseSample(timeNs, tracking, x, 0.0, 0.0, yaw, uncertainty, generation)

    private companion object {
        const val S = 1_000_000_000L
        const val TENTH = 100_000_000L
        const val STEP_NS = 62_500_000L
    }
}
