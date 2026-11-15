package com.davidlang.wifimapper

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PathNoticeTest {
    @Test
    fun noticeWhenNeitherSourceWillProduceAPath() {
        assertTrue(walkPathUnavailable(cameraOn = false, camera = CameraTracking.PRESENT, stepsOn = false, stepsPresent = true))
        assertTrue(walkPathUnavailable(cameraOn = false, camera = CameraTracking.ABSENT, stepsOn = false, stepsPresent = false))
        assertTrue(walkPathUnavailable(cameraOn = true, camera = CameraTracking.ABSENT, stepsOn = true, stepsPresent = false))
        assertTrue(walkPathUnavailable(cameraOn = true, camera = CameraTracking.ABSENT, stepsOn = false, stepsPresent = true))
        assertTrue(walkPathUnavailable(cameraOn = false, camera = CameraTracking.PRESENT, stepsOn = true, stepsPresent = false))
    }

    @Test
    fun eitherSourceOnAndAvailableHidesTheNotice() {
        assertFalse(walkPathUnavailable(cameraOn = true, camera = CameraTracking.PRESENT, stepsOn = false, stepsPresent = false))
        assertFalse(walkPathUnavailable(cameraOn = false, camera = CameraTracking.ABSENT, stepsOn = true, stepsPresent = true))
        assertFalse(walkPathUnavailable(cameraOn = true, camera = CameraTracking.PRESENT, stepsOn = true, stepsPresent = true))
    }

    @Test
    fun unknownCameraCheckWaits() {
        assertFalse(walkPathUnavailable(cameraOn = false, camera = CameraTracking.UNKNOWN, stepsOn = false, stepsPresent = false))
        assertFalse(walkPathUnavailable(cameraOn = true, camera = CameraTracking.UNKNOWN, stepsOn = false, stepsPresent = false))
        assertFalse(walkPathUnavailable(cameraOn = true, camera = CameraTracking.UNKNOWN, stepsOn = true, stepsPresent = true))
    }
}
