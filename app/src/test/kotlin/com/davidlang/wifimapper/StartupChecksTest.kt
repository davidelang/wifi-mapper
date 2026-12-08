package com.davidlang.wifimapper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StartupChecksTest {
    @Test
    fun screenIsAbsentWhenEveryCheckPasses() {
        val rows = startupRows(passing())
        assertTrue(rows.isEmpty())
        assertFalse(startupScreenShown(rows.size, runOpen = false, continued = false))
    }

    @Test
    fun oneFailureProducesARow() {
        val rows = startupRows(passing().copy(wifiOn = false))
        assertEquals(listOf(StartupRowKind.WIFI), rows)
        assertTrue(startupScreenShown(rows.size, runOpen = false, continued = false))
        assertFalse(startupScreenShown(rows.size, runOpen = true, continued = false))
        assertFalse(startupScreenShown(rows.size, runOpen = false, continued = true))
    }

    @Test
    fun cancelledInstallLeavesArcoreStoredFalse() {
        assertFalse(arcoreStoredAfterInstall(wasStored = false, cancelled = true))
        assertFalse(arcoreStoredAfterInstall(wasStored = false, cancelled = false))
        assertTrue(arcoreStoredAfterInstall(wasStored = true, cancelled = true))
    }

    @Test
    fun arcoreInstallAndPermissionRowsFollowTheCheckRules() {
        val missing = passing().copy(
            cameraGranted = false,
            cameraOn = false,
            cameraUnset = true,
            arcore = ArcoreAvailability.NOT_INSTALLED,
        )
        val rows = startupRows(missing)
        assertTrue(rows.contains(StartupRowKind.CAMERA_PERMISSION))
        assertTrue(rows.contains(StartupRowKind.ARCORE_NOT_INSTALLED))
        val storedOff = passing().copy(
            cameraGranted = false,
            cameraOn = false,
            cameraUnset = false,
            arcore = ArcoreAvailability.INSTALLED,
        )
        assertFalse(startupRows(storedOff).contains(StartupRowKind.CAMERA_PERMISSION))
        assertTrue(startupRows(passing().copy(arcore = ArcoreAvailability.TOO_OLD)).contains(StartupRowKind.ARCORE_TOO_OLD))
        val unsupported = startupRows(passing().copy(arcore = ArcoreAvailability.UNSUPPORTED))
        assertFalse(unsupported.contains(StartupRowKind.ARCORE_NOT_INSTALLED))
        assertFalse(unsupported.contains(StartupRowKind.ARCORE_TOO_OLD))
        val unknown = startupRows(passing().copy(arcore = ArcoreAvailability.TRANSIENT))
        assertFalse(unknown.contains(StartupRowKind.ARCORE_NOT_INSTALLED))
        assertFalse(unknown.contains(StartupRowKind.ARCORE_TOO_OLD))
        assertNull(startupChecksOf(passing().copy(arcore = ArcoreAvailability.TRANSIENT)).arcoreInstalled)
        assertEquals(false, startupChecksOf(passing().copy(arcore = ArcoreAvailability.UNSUPPORTED)).arcoreInstalled)
        assertEquals(false, startupChecksOf(passing().copy(arcore = ArcoreAvailability.NOT_INSTALLED)).arcoreInstalled)
        assertEquals(true, startupChecksOf(passing()).arcoreInstalled)
        assertFalse(startupRows(passing().copy(bluetoothOn = false, bluetoothRecordOn = false)).contains(StartupRowKind.BLUETOOTH))
        assertTrue(startupRows(passing().copy(bluetoothOn = false, bluetoothRecordOn = true)).contains(StartupRowKind.BLUETOOTH))
        assertFalse(startupRows(passing().copy(sdk = 29, throttleOn = true)).contains(StartupRowKind.THROTTLE))
        assertTrue(startupRows(passing().copy(sdk = 30, throttleOn = true)).contains(StartupRowKind.THROTTLE))
        assertFalse(startupRows(passing().copy(sdk = 30, bluetoothScanGranted = false)).contains(StartupRowKind.BLUETOOTH_PERMISSION))
        assertFalse(startupRows(passing().copy(sdk = 31, bluetoothScanGranted = false, bluetoothRecordOn = false)).contains(StartupRowKind.BLUETOOTH_PERMISSION))
        assertTrue(startupRows(passing().copy(sdk = 31, bluetoothScanGranted = false, bluetoothRecordOn = true)).contains(StartupRowKind.BLUETOOTH_PERMISSION))
        assertEquals(true, startupChecksOf(passing().copy(sdk = 26, bluetoothScanGranted = false)).bluetoothPermission)
        assertEquals(false, startupChecksOf(passing().copy(sdk = 31, bluetoothScanGranted = false)).bluetoothPermission)
    }

    @Test
    fun nearbyWifiAndActivityRecognitionFollowTheSdk() {
        val nearbyDenied = passing().copy(sdk = 33, nearbyWifiGranted = false)
        assertTrue(startupRows(nearbyDenied).contains(StartupRowKind.NEARBY_WIFI))
        assertEquals(false, startupChecksOf(nearbyDenied).nearbyWifiPermission)
        val nearbyOld = passing().copy(sdk = 32, nearbyWifiGranted = false)
        assertFalse(startupRows(nearbyOld).contains(StartupRowKind.NEARBY_WIFI))
        assertEquals(true, startupChecksOf(nearbyOld).nearbyWifiPermission)
        val stepsDenied = passing().copy(sdk = 29, activityRecognitionGranted = false)
        assertTrue(startupRows(stepsDenied).contains(StartupRowKind.ACTIVITY_RECOGNITION))
        assertEquals(false, startupChecksOf(stepsDenied).activityRecognition)
        val stepsOld = passing().copy(sdk = 28, activityRecognitionGranted = false)
        assertFalse(startupRows(stepsOld).contains(StartupRowKind.ACTIVITY_RECOGNITION))
        assertEquals(true, startupChecksOf(stepsOld).activityRecognition)
        assertTrue(startupRows(passing()).isEmpty())
        assertEquals(listOf(StartupRowKind.GNSS_FULL), startupRows(passing().copy(sdk = 28)))
        assertFalse(startupRows(passing().copy(sdk = 31)).contains(StartupRowKind.GNSS_FULL))
    }

    @Test
    fun mobileDataRowNeedsAPhoneWithMobileDataAndTheSettingOff() {
        val show = passing().copy(ntripEnabled = true, hasMobileData = true, mobileDataAlwaysOn = false)
        assertTrue(startupRows(show).contains(StartupRowKind.MOBILE_DATA))
        assertFalse(startupRows(show.copy(hasMobileData = false)).contains(StartupRowKind.MOBILE_DATA))
        assertFalse(startupRows(show.copy(mobileDataAlwaysOn = true)).contains(StartupRowKind.MOBILE_DATA))
        assertFalse(startupRows(passing()).contains(StartupRowKind.MOBILE_DATA))
    }

    @Test
    fun missingBuiltInUwbDoesNotHoldThePrepareScreen() {
        val missing = passing().copy(builtInUwb = false)
        assertTrue(startupRows(missing).isEmpty())
        assertFalse(startupScreenShown(startupRows(missing).size, runOpen = false, continued = false))
        val present = passing().copy(builtInUwb = true)
        assertTrue(startupRows(present).isEmpty())
        assertFalse(startupScreenShown(startupRows(present).size, runOpen = false, continued = false))
        assertEquals(S("This phone has built-in UWB."), builtInUwbSentence(true))
        assertEquals(
            S("This phone has no built-in UWB. Phone-to-phone ranging is unavailable."),
            builtInUwbSentence(false),
        )
    }

    @Test
    fun builtInUwbRoundTripsBothValues() {
        for (value in listOf(true, false)) {
            val checks = StartupChecks(
                locationPermission = true,
                cameraPermission = true,
                bluetoothPermission = true,
                nearbyWifiPermission = true,
                activityRecognition = true,
                locationServices = true,
                wifiOn = true,
                bluetoothOn = true,
                batteryUnrestricted = true,
                builtInUwb = value,
            )
            val stored = org.json.JSONObject()
            checks.writeInto(stored)
            val parsed = StartupChecks.parse(stored.getJSONObject("checks"))
            assertEquals(value, parsed.builtInUwb)
            assertEquals(value, stored.getJSONObject("checks").getBoolean("built_in_uwb"))
            assertEquals(checks, parsed)
        }
    }

    @Test
    fun absentBuiltInUwbStaysUnknown() {
        val checks = StartupChecks(
            locationPermission = false,
            cameraPermission = false,
            bluetoothPermission = false,
            nearbyWifiPermission = false,
            activityRecognition = false,
            locationServices = false,
            wifiOn = false,
            bluetoothOn = false,
            batteryUnrestricted = false,
        )
        val stored = org.json.JSONObject()
        checks.writeInto(stored)
        val body = stored.getJSONObject("checks")
        assertFalse(body.has("built_in_uwb"))
        val parsed = StartupChecks.parse(body)
        assertNull(parsed.builtInUwb)
        assertEquals(checks, parsed)
        assertNull(StartupChecks.parse(org.json.JSONObject()).builtInUwb)
    }

    private fun passing() = StartupCheckInput(
        sdk = 31,
        fineLocationGranted = true,
        cameraGranted = true,
        cameraOn = true,
        cameraUnset = false,
        arcore = ArcoreAvailability.INSTALLED,
        bluetoothScanGranted = true,
        nearbyWifiGranted = true,
        activityRecognitionGranted = true,
        locationServicesOn = true,
        wifiOn = true,
        bluetoothOn = true,
        bluetoothRecordOn = true,
        batteryUnrestricted = true,
        throttleOn = false,
    )
}
