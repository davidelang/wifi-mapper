package com.davidlang.wifimapper

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import android.location.LocationManager
import android.provider.Settings
import android.telephony.TelephonyManager
import org.json.JSONObject

/** What a fresh recording screen can see. Rows and the run-line `checks` object both come from this. */
data class StartupCheckInput(
    val sdk: Int,
    val fineLocationGranted: Boolean,
    val cameraGranted: Boolean,
    val cameraOn: Boolean,
    val cameraUnset: Boolean,
    val arcore: ArcoreAvailability,
    val bluetoothScanGranted: Boolean,
    val nearbyWifiGranted: Boolean,
    val activityRecognitionGranted: Boolean,
    val locationServicesOn: Boolean,
    val wifiOn: Boolean,
    val bluetoothOn: Boolean,
    val bluetoothRecordOn: Boolean,
    val batteryUnrestricted: Boolean,
    val throttleOn: Boolean,
    val ntripEnabled: Boolean = false,
    val hasMobileData: Boolean = false,
    val mobileDataAlwaysOn: Boolean = false,
    val builtInUwb: Boolean = false,
)

enum class ArcoreAvailability {
    TRANSIENT,
    INSTALLED,
    NOT_INSTALLED,
    TOO_OLD,
    UNSUPPORTED,
}

enum class StartupRowKind {
    LOCATION_PERMISSION,
    CAMERA_PERMISSION,
    BLUETOOTH_PERMISSION,
    NEARBY_WIFI,
    ACTIVITY_RECOGNITION,
    LOCATION_SERVICES,
    WIFI,
    BLUETOOTH,
    BATTERY,
    THROTTLE,
    ARCORE_NOT_INSTALLED,
    ARCORE_TOO_OLD,
    GNSS_FULL,
    MOBILE_DATA,
}

/** Run-line `checks`. A null [arcoreInstalled] omits that key. */
data class StartupChecks(
    val locationPermission: Boolean,
    val cameraPermission: Boolean,
    val bluetoothPermission: Boolean,
    val nearbyWifiPermission: Boolean,
    val activityRecognition: Boolean,
    val locationServices: Boolean,
    val wifiOn: Boolean,
    val bluetoothOn: Boolean,
    val batteryUnrestricted: Boolean,
    val arcoreInstalled: Boolean? = null,
    val builtInUwb: Boolean = false,
) {
    fun writeInto(o: JSONObject) {
        val checks = JSONObject()
        checks.put("location_permission", locationPermission)
        checks.put("camera_permission", cameraPermission)
        checks.put("bluetooth_permission", bluetoothPermission)
        checks.put("nearby_wifi_permission", nearbyWifiPermission)
        checks.put("activity_recognition", activityRecognition)
        checks.put("location_services", locationServices)
        checks.put("wifi_on", wifiOn)
        checks.put("bluetooth_on", bluetoothOn)
        checks.put("battery_unrestricted", batteryUnrestricted)
        if (arcoreInstalled != null) checks.put("arcore_installed", arcoreInstalled)
        checks.put("built_in_uwb", builtInUwb)
        o.put("checks", checks)
    }

    companion object {
        fun parse(o: JSONObject): StartupChecks = StartupChecks(
            locationPermission = o.optBoolOrNull("location_permission") ?: false,
            cameraPermission = o.optBoolOrNull("camera_permission") ?: false,
            bluetoothPermission = o.optBoolOrNull("bluetooth_permission") ?: false,
            nearbyWifiPermission = o.optBoolOrNull("nearby_wifi_permission") ?: false,
            activityRecognition = o.optBoolOrNull("activity_recognition") ?: false,
            locationServices = o.optBoolOrNull("location_services") ?: false,
            wifiOn = o.optBoolOrNull("wifi_on") ?: false,
            bluetoothOn = o.optBoolOrNull("bluetooth_on") ?: false,
            batteryUnrestricted = o.optBoolOrNull("battery_unrestricted") ?: false,
            arcoreInstalled = o.optBoolOrNull("arcore_installed"),
            builtInUwb = o.optBoolOrNull("built_in_uwb") ?: false,
        )
    }
}

/** Absent when nothing failed, a run is open, or Continue already dismissed the screen. */
fun startupScreenShown(rowCount: Int, runOpen: Boolean, continued: Boolean): Boolean {
    if (runOpen || continued) return false
    return rowCount > 0
}

/**
 * Neither a cancelled install nor a successful one writes the camera preference.
 * An unset box turns on later through settleCameraDefault, which does not store it.
 */
fun arcoreStoredAfterInstall(wasStored: Boolean, cancelled: Boolean): Boolean {
    if (cancelled) return wasStored
    return wasStored
}

fun startupRows(input: StartupCheckInput): List<StartupRowKind> {
    val rows = ArrayList<StartupRowKind>()
    if (!input.fineLocationGranted) rows += StartupRowKind.LOCATION_PERMISSION
    val installable = input.arcore == ArcoreAvailability.INSTALLED ||
        input.arcore == ArcoreAvailability.NOT_INSTALLED ||
        input.arcore == ArcoreAvailability.TOO_OLD
    val cameraWanted = input.cameraOn || (input.cameraUnset && installable)
    if (!input.cameraGranted && cameraWanted) rows += StartupRowKind.CAMERA_PERMISSION
    if (input.bluetoothRecordOn && input.sdk >= 31 && !input.bluetoothScanGranted) {
        rows += StartupRowKind.BLUETOOTH_PERMISSION
    }
    if (input.sdk >= 33 && !input.nearbyWifiGranted) rows += StartupRowKind.NEARBY_WIFI
    if (input.sdk >= 29 && !input.activityRecognitionGranted) rows += StartupRowKind.ACTIVITY_RECOGNITION
    if (!input.locationServicesOn) rows += StartupRowKind.LOCATION_SERVICES
    if (!input.wifiOn) rows += StartupRowKind.WIFI
    if (!input.bluetoothOn && input.bluetoothRecordOn) rows += StartupRowKind.BLUETOOTH
    if (!input.batteryUnrestricted) rows += StartupRowKind.BATTERY
    if (input.sdk >= 30 && input.throttleOn) rows += StartupRowKind.THROTTLE
    if (input.arcore == ArcoreAvailability.NOT_INSTALLED) rows += StartupRowKind.ARCORE_NOT_INSTALLED
    if (input.arcore == ArcoreAvailability.TOO_OLD) rows += StartupRowKind.ARCORE_TOO_OLD
    if (input.sdk in 26..30) rows += StartupRowKind.GNSS_FULL
    if (input.ntripEnabled && input.hasMobileData && !input.mobileDataAlwaysOn) {
        rows += StartupRowKind.MOBILE_DATA
    }
    return rows
}

/** Built-in UWB is the phone feature. [rangingOn] does not change it. */
@Suppress("UNUSED_PARAMETER")
internal fun builtInUwbFlag(hasFeature: Boolean, rangingOn: Boolean): Boolean = hasFeature

internal fun builtInUwbSentence(builtInUwb: Boolean): String = if (builtInUwb) {
    S("This phone has built-in UWB.")
} else {
    S("This phone has no built-in UWB. Phone-to-phone ranging is unavailable.")
}

fun startupChecksOf(input: StartupCheckInput): StartupChecks = StartupChecks(
    locationPermission = input.fineLocationGranted,
    cameraPermission = input.cameraGranted,
    bluetoothPermission = input.sdk < 31 || input.bluetoothScanGranted,
    nearbyWifiPermission = input.sdk < 33 || input.nearbyWifiGranted,
    activityRecognition = input.sdk < 29 || input.activityRecognitionGranted,
    locationServices = input.locationServicesOn,
    wifiOn = input.wifiOn,
    bluetoothOn = input.bluetoothOn,
    batteryUnrestricted = input.batteryUnrestricted,
    arcoreInstalled = when (input.arcore) {
        ArcoreAvailability.TRANSIENT -> null
        ArcoreAvailability.INSTALLED -> true
        ArcoreAvailability.NOT_INSTALLED,
        ArcoreAvailability.TOO_OLD,
        ArcoreAvailability.UNSUPPORTED,
        -> false
    },
    builtInUwb = input.builtInUwb,
)

fun readArcoreAvailability(context: Context): ArcoreAvailability {
    if (Build.VERSION.SDK_INT < 24) return ArcoreAvailability.UNSUPPORTED
    return try {
        val availability = com.google.ar.core.ArCoreApk.getInstance().checkAvailability(context)
        if (availability.isTransient) return ArcoreAvailability.TRANSIENT
        when (availability) {
            com.google.ar.core.ArCoreApk.Availability.SUPPORTED_INSTALLED -> ArcoreAvailability.INSTALLED
            com.google.ar.core.ArCoreApk.Availability.SUPPORTED_NOT_INSTALLED -> ArcoreAvailability.NOT_INSTALLED
            com.google.ar.core.ArCoreApk.Availability.SUPPORTED_APK_TOO_OLD -> ArcoreAvailability.TOO_OLD
            else -> ArcoreAvailability.UNSUPPORTED
        }
    } catch (_: Throwable) {
        ArcoreAvailability.UNSUPPORTED
    }
}

fun readStartupCheckInput(
    context: Context,
    cameraOn: Boolean,
    cameraUnset: Boolean,
    bluetoothRecordOn: Boolean,
): StartupCheckInput {
    val wifi = context.getSystemService(WifiManager::class.java)
    return StartupCheckInput(
        sdk = Build.VERSION.SDK_INT,
        fineLocationGranted = granted(context, Manifest.permission.ACCESS_FINE_LOCATION),
        cameraGranted = granted(context, Manifest.permission.CAMERA),
        cameraOn = cameraOn,
        cameraUnset = cameraUnset,
        arcore = readArcoreAvailability(context),
        bluetoothScanGranted = granted(context, Manifest.permission.BLUETOOTH_SCAN),
        nearbyWifiGranted = granted(context, Manifest.permission.NEARBY_WIFI_DEVICES),
        activityRecognitionGranted = granted(context, Manifest.permission.ACTIVITY_RECOGNITION),
        locationServicesOn = locationServicesOn(context, context.getSystemService(LocationManager::class.java)),
        wifiOn = wifiRadioOn(wifi),
        bluetoothOn = bluetoothRadioOn(context),
        bluetoothRecordOn = bluetoothRecordOn,
        batteryUnrestricted = batteryUnrestricted(context),
        throttleOn = throttleOn(wifi),
        ntripEnabled = WalkSettings.ntrip(context).host.isNotBlank(),
        hasMobileData = phoneHasMobileData(context),
        mobileDataAlwaysOn = mobileDataAlwaysOn(context),
        builtInUwb = builtInUwbFlag(
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_UWB),
            WalkSettings.uwbRanging(context),
        ),
    )
}

/** A ready SIM on a phone. A missing radio, an absent SIM, or a failed read is no mobile data. */
private fun phoneHasMobileData(context: Context): Boolean {
    return try {
        if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)) return false
        val tm = context.getSystemService(TelephonyManager::class.java) ?: return false
        if (Build.VERSION.SDK_INT >= 26) {
            val slots = tm.phoneCount
            if (slots <= 0) return false
            (0 until slots).any { tm.getSimState(it) == TelephonyManager.SIM_STATE_READY }
        } else {
            @Suppress("DEPRECATION")
            tm.simState == TelephonyManager.SIM_STATE_READY
        }
    } catch (_: Throwable) {
        false
    }
}

/** Settings.Global mobile_data_always_on. The hidden constant is not in the public SDK stub. */
private fun mobileDataAlwaysOn(context: Context): Boolean {
    return try {
        Settings.Global.getInt(context.contentResolver, "mobile_data_always_on", 0) == 1
    } catch (_: Throwable) {
        false
    }
}

/** The recording screen and the check screen use the same throttle sentences. */
fun throttleScreenText(sdk: Int, throttled: Boolean): String {
    val cap = S("A foreground phone allows about four Wi-Fi scans in two minutes. Location services must be on, or the BSSID list is empty.")
    val how = if (sdk >= 29) {
        S("To lift that cap, turn on Developer options by tapping Build number seven times. Build number is under About phone, or under Software information on phones that put it there. Then turn off Developer options → Networking → Wi-Fi scan throttling. Wording and menu depth differ by phone, and some builds omit the toggle. These steps stay on screen.")
    } else {
        S("Android 8 and 9 keep that cap and have no Wi-Fi scan throttling toggle.")
    }
    val text = cap + "\n" + how
    if (sdk >= 30 && throttled) return text + "\n" + "adb shell settings put global wifi_scan_throttle_enabled 0"
    return text
}

private fun wifiRadioOn(wifi: WifiManager?): Boolean {
    return try {
        @Suppress("DEPRECATION")
        wifi?.isWifiEnabled == true
    } catch (_: Throwable) {
        false
    }
}

private fun bluetoothRadioOn(context: Context): Boolean {
    return try {
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
        @Suppress("DEPRECATION")
        adapter?.isEnabled == true
    } catch (_: Throwable) {
        // A missing Bluetooth permission is not the radio being off.
        true
    }
}

private fun batteryUnrestricted(context: Context): Boolean {
    return try {
        context.getSystemService(PowerManager::class.java)
            ?.isIgnoringBatteryOptimizations(context.packageName) == true
    } catch (_: Throwable) {
        false
    }
}
