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

    private fun passing() = StartupCheckInput(
        sdk = 31,
        fineLocationGranted = true,
        cameraGranted = true,
        cameraOn = true,
        cameraUnset = false,
        arcore = ArcoreAvailability.INSTALLED,
        bluetoothScanGranted = true,
        locationServicesOn = true,
        wifiOn = true,
        bluetoothOn = true,
        bluetoothRecordOn = true,
        batteryUnrestricted = true,
        throttleOn = false,
    )
}
