package com.davidlang.wifimapper

import android.Manifest
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult as BleScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.GnssMeasurement
import android.location.GnssMeasurementRequest
import android.location.GnssMeasurementsEvent
import android.location.GnssStatus
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.MacAddress
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.ScanResult
import android.net.wifi.WifiInfo
import android.net.wifi.WifiNetworkSpecifier
import android.net.wifi.SupplicantState
import android.net.wifi.WifiManager
import android.net.wifi.rtt.RangingRequest
import android.net.wifi.rtt.RangingResult
import android.net.wifi.rtt.RangingResultCallback
import android.net.wifi.rtt.ResponderConfig
import android.net.wifi.rtt.WifiRttManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import java.net.Socket
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

fun readCapabilities(context: Context): RunInfo {
    val pm = context.packageManager
    fun feature(name: String): Boolean? = try {
        pm.hasSystemFeature(name)
    } catch (_: Throwable) {
        null
    }
    val wifiManager = context.getSystemService(WifiManager::class.java)
    val wifi6 = if (Build.VERSION.SDK_INT >= 30 && wifiManager != null) {
        try {
            wifiManager.is6GHzBandSupported
        } catch (_: Throwable) {
            null
        }
    } else {
        null
    }
    val sensors = context.getSystemService(SensorManager::class.java)
    fun hasSensor(type: Int): Boolean? = try {
        sensors?.getDefaultSensor(type) != null
    } catch (_: Throwable) {
        null
    }
    val location = context.getSystemService(LocationManager::class.java)
    val gnss = if (Build.VERSION.SDK_INT >= 31 && location != null) {
        try {
            location.gnssCapabilities.hasMeasurements()
        } catch (_: Throwable) {
            null
        }
    } else {
        null
    }
    val services = try {
        locationServicesOn(context, location)
    } catch (_: Throwable) {
        null
    }
    val label = try {
        Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)
            ?.takeIf { it.isNotBlank() }
    } catch (_: Throwable) {
        null
    }
    return RunInfo(
        sdk = Build.VERSION.SDK_INT,
        model = Build.MODEL,
        manufacturer = Build.MANUFACTURER,
        wifi = feature(PackageManager.FEATURE_WIFI),
        wifi6ghz = wifi6,
        rtt = feature(PackageManager.FEATURE_WIFI_RTT),
        uwb = feature(PackageManager.FEATURE_UWB),
        bleScan = feature(PackageManager.FEATURE_BLUETOOTH_LE),
        gnssMeasurements = gnss,
        barometer = hasSensor(Sensor.TYPE_PRESSURE),
        stepCounter = hasSensor(Sensor.TYPE_STEP_COUNTER),
        rotationVector = hasSensor(Sensor.TYPE_ROTATION_VECTOR),
        arcore = arcoreLabel(context),
        locationServices = services,
        deviceLabel = label,
    )
}

fun arcoreLabel(context: Context): String? {
    if (Build.VERSION.SDK_INT < 24) return null
    return try {
        val availability = com.google.ar.core.ArCoreApk.getInstance().checkAvailability(context)
        if (availability.isUnknown) null else availability.name
    } catch (_: Throwable) {
        null
    }
}

enum class CameraTracking { PRESENT, ABSENT, UNKNOWN }

/** Camera tracking is usable only when ARCore is installed. A transient check is not a no. */
fun cameraTracking(context: Context): CameraTracking {
    if (Build.VERSION.SDK_INT < 24) return CameraTracking.ABSENT
    return try {
        val availability = com.google.ar.core.ArCoreApk.getInstance().checkAvailability(context)
        when {
            availability == com.google.ar.core.ArCoreApk.Availability.SUPPORTED_INSTALLED -> CameraTracking.PRESENT
            availability.isTransient -> CameraTracking.UNKNOWN
            else -> CameraTracking.ABSENT
        }
    } catch (_: Throwable) {
        CameraTracking.ABSENT
    }
}

fun cameraTrackingPresent(context: Context): Boolean = cameraTracking(context) == CameraTracking.PRESENT

fun nfcPresent(context: Context): Boolean {
    return try {
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_NFC)
    } catch (_: Throwable) {
        false
    }
}

/** UNKNOWN waits. A box that is off, or a source the phone does not have, is not a path. GPS is not a path. */
fun walkPathUnavailable(cameraOn: Boolean, camera: CameraTracking, stepsOn: Boolean, stepsPresent: Boolean): Boolean {
    if (camera == CameraTracking.UNKNOWN) return false
    if (cameraOn && camera == CameraTracking.PRESENT) return false
    if (stepsOn && stepsPresent) return false
    return true
}

fun gpsReceiverPresent(context: Context): Boolean {
    return try {
        val providers = context.getSystemService(LocationManager::class.java)?.allProviders
        if (providers != null) return providers.contains(LocationManager.GPS_PROVIDER)
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_LOCATION_GPS)
    } catch (_: Throwable) {
        false
    }
}

fun stepCounterPresent(context: Context): Boolean {
    return try {
        context.getSystemService(SensorManager::class.java)?.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) != null
    } catch (_: Throwable) {
        false
    }
}

fun locationServicesOn(context: Context, location: LocationManager?): Boolean {
    if (Build.VERSION.SDK_INT >= 28 && location != null) return location.isLocationEnabled
    @Suppress("DEPRECATION")
    val mode = Settings.Secure.getInt(context.contentResolver, Settings.Secure.LOCATION_MODE, Settings.Secure.LOCATION_MODE_OFF)
    @Suppress("DEPRECATION")
    return mode != Settings.Secure.LOCATION_MODE_OFF
}

fun nowClocks(gpsUtcOffsetS: Int?): Clocks = Clocks(
    utcMs = AppClock.wallMs(),
    monoUs = AppClock.monoNs() / 1000L,
    gpsUtcOffsetS = gpsUtcOffsetS,
)

fun granted(context: Context, permission: String): Boolean {
    return context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
}

/** Hardware, the UWB permission, and the UWB ranging setting. The answerer and a walk probe share this. */
internal fun uwbReady(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < 31) return false
    val hardware = try {
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_UWB)
    } catch (_: Throwable) {
        false
    }
    if (!hardware) return false
    if (!granted(context, Manifest.permission.UWB_RANGING)) return false
    return WalkSettings.uwbRanging(context)
}

internal data class DeclinationPlace(
    val source: String,
    val lat: Double,
    val lon: Double,
    val altitudeM: Double?,
    val timeMs: Long?,
    val accuracyM: Double?,
)

/** Fresh GPS, then fresh network, then last known, then the venue row. A non-finite lat/lon is skipped. */
internal fun chooseDeclinationPlace(freshGps: Fix?, freshNetwork: Fix?, lastKnown: Fix?, venue: Fix?): DeclinationPlace? {
    val chosen = when {
        finiteLatLon(freshGps) -> "gps" to freshGps!!
        finiteLatLon(freshNetwork) -> "network" to freshNetwork!!
        finiteLatLon(lastKnown) -> "last_known" to lastKnown!!
        finiteLatLon(venue) -> "venue" to venue!!
        else -> return null
    }
    val fix = chosen.second
    return DeclinationPlace(
        source = chosen.first,
        lat = fix.lat,
        lon = fix.lon,
        altitudeM = fix.altitudeM,
        timeMs = fix.timeMs,
        accuracyM = fix.accuracyM?.takeIf { it.isFinite() },
    )
}

private fun finiteLatLon(fix: Fix?): Boolean {
    if (fix == null) return false
    return fix.lat.isFinite() && fix.lon.isFinite()
}

/** Newest fix. Equal times keep the GPS reading, which is passed first. */
internal fun newerLocation(gps: Location?, network: Location?): Location? {
    if (gps == null) return network
    if (network == null) return gps
    return if (gps.time >= network.time) gps else network
}

fun stepsPermissionGranted(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < 29) return true
    return granted(context, Manifest.permission.ACTIVITY_RECOGNITION)
}

private fun channelWidthLabel(width: Int): String? {
    if (width == ScanResult.CHANNEL_WIDTH_20MHZ) return "20"
    if (width == ScanResult.CHANNEL_WIDTH_40MHZ) return "40"
    if (width == ScanResult.CHANNEL_WIDTH_80MHZ) return "80"
    if (width == ScanResult.CHANNEL_WIDTH_160MHZ) return "160"
    if (width == ScanResult.CHANNEL_WIDTH_80MHZ_PLUS_MHZ) return "80+80"
    // 320 MHz is API 34. The field is not read on older devices.
    if (Build.VERSION.SDK_INT >= 34 && width == ScanResult.CHANNEL_WIDTH_320MHZ) return "320"
    return null
}

private fun standardLabel(result: ScanResult): String? {
    if (Build.VERSION.SDK_INT < 30) return null
    val standard = result.wifiStandard
    if (standard == ScanResult.WIFI_STANDARD_LEGACY) return "legacy"
    if (standard == ScanResult.WIFI_STANDARD_11N) return "11n"
    if (standard == ScanResult.WIFI_STANDARD_11AC) return "11ac"
    if (standard == ScanResult.WIFI_STANDARD_11AX) return "11ax"
    if (standard == ScanResult.WIFI_STANDARD_11AD) return "11ad"
    if (Build.VERSION.SDK_INT >= 34 && standard == ScanResult.WIFI_STANDARD_11BE) return "11be"
    return null
}

private fun ssidOf(result: ScanResult): String? {
    if (Build.VERSION.SDK_INT >= 33) {
        val bytes = result.wifiSsid?.bytes
        if (bytes != null && bytes.isNotEmpty()) {
            val text = String(bytes, Charsets.UTF_8)
            if (text.isNotEmpty()) return text
        }
    }
    @Suppress("DEPRECATION")
    val legacy = result.SSID
    if (legacy.isNullOrEmpty() || legacy == WifiManager.UNKNOWN_SSID) return null
    return legacy
}

private fun chainRssi(result: ScanResult): List<ChainRssi>? {
    return try {
        val field = ScanResult::class.java.getField("radioChainInfos")
        val raw = field.get(result) as? Array<*> ?: return null
        val out = mutableListOf<ChainRssi>()
        for (item in raw) {
            if (item == null) continue
            val id = item.javaClass.getField("id").getInt(item)
            val level = item.javaClass.getField("level").getInt(item)
            out += ChainRssi(id, level)
        }
        out.takeIf { it.isNotEmpty() }
    } catch (_: Throwable) {
        null
    }
}

private fun informationElements(result: ScanResult): List<Pair<Int, ByteArray>> {
    if (Build.VERSION.SDK_INT < 30) return emptyList()
    val list = result.informationElements ?: return emptyList()
    val out = mutableListOf<Pair<Int, ByteArray>>()
    for (ie in list) {
        val buf = ie.bytes.duplicate()
        val bytes = ByteArray(buf.remaining())
        buf.get(bytes)
        out += ie.id to bytes
    }
    return out
}

data class PendingAp(val obs: BssidObs, val mac: Any? = null, val responder: Any? = null)

fun toPending(result: ScanResult): PendingAp? {
    val bssid = result.BSSID?.lowercase() ?: return null
    val mc = result.is80211mcResponder
    val az = if (Build.VERSION.SDK_INT >= 35) result.is80211azNtbResponder else false
    val ies = parseInformationElements(
        bssid,
        informationElements(result),
        includeIes = Build.VERSION.SDK_INT >= 30,
    )
    val mld = if (Build.VERSION.SDK_INT >= 33) result.apMldMacAddress?.toString()?.lowercase() else null
    val obs = BssidObs(
        bssid = bssid,
        rssi = result.level,
        freqMhz = result.frequency,
        heardUs = result.timestamp,
        ssid = ssidOf(result),
        channelWidth = channelWidthLabel(result.channelWidth),
        centerFreq0Mhz = result.centerFreq0.takeIf { it != 0 },
        centerFreq1Mhz = result.centerFreq1.takeIf { it != 0 },
        standard = standardLabel(result),
        capabilities = result.capabilities?.takeIf { it.isNotEmpty() },
        chains = chainRssi(result),
        rnr = ies.rnr,
        mbssid = ies.mbssid,
        mld = mld,
        vendor = ies.vendor,
        ies = ies.ies,
        apName = ies.apName,
        apNameSource = ies.apNameSource,
        beaconRadio = ies.beaconRadio,
        beaconLabel = ies.beaconLabel,
        beaconX = ies.beaconX,
        beaconY = ies.beaconY,
        beaconFloor = ies.beaconFloor,
        beaconVersion = ies.beaconVersion,
        beaconPosition = ies.beaconPosition,
    )
    val responder = if ((mc || az) && Build.VERSION.SDK_INT >= 28) {
        try {
            ResponderConfig.fromScanResult(result)
        } catch (_: Throwable) {
            null
        }
    } else {
        null
    }
    val mac = if (responder != null && Build.VERSION.SDK_INT >= 28) {
        try {
            MacAddress.fromString(result.BSSID)
        } catch (_: Throwable) {
            null
        }
    } else null
    return PendingAp(obs, mac, responder)
}

/** Segment GPS horizontal error when the receiver omits one. Any later fix replaces that fill. */
internal const val FILLED_GPS_ACCURACY_M = 1000.0

fun fixOf(location: Location): Fix {
    val mock = if (Build.VERSION.SDK_INT >= 31) location.isMock else {
        @Suppress("DEPRECATION")
        location.isFromMockProvider
    }
    return Fix(
        lat = location.latitude,
        lon = location.longitude,
        accuracyM = if (location.hasAccuracy()) location.accuracy.toDouble() else null,
        altitudeM = if (location.hasAltitude()) location.altitude else null,
        speedMps = if (location.hasSpeed()) location.speed.toDouble() else null,
        bearingDeg = if (location.hasBearing()) location.bearing.toDouble() else null,
        timeMs = location.time,
        verticalAccuracyM = if (Build.VERSION.SDK_INT >= 26 && location.hasVerticalAccuracy()) location.verticalAccuracyMeters.toDouble() else null,
        speedAccuracyMps = if (Build.VERSION.SDK_INT >= 26 && location.hasSpeedAccuracy()) location.speedAccuracyMetersPerSecond.toDouble() else null,
        bearingAccuracyDeg = if (Build.VERSION.SDK_INT >= 26 && location.hasBearingAccuracy()) location.bearingAccuracyDegrees.toDouble() else null,
        mock = mock,
        elapsedRealtimeMs = location.elapsedRealtimeNanos / 1_000_000L,
    )
}

fun versionNameOf(context: Context): String? = try {
    context.packageManager.getPackageInfo(context.packageName, 0).versionName?.takeIf { it.isNotBlank() }
} catch (_: Throwable) {
    null
}

fun automaticTimeOn(context: Context): Boolean? = try {
    Settings.Global.getInt(context.contentResolver, Settings.Global.AUTO_TIME, 0) == 1
} catch (_: Throwable) {
    null
}

fun throttleOn(wifi: WifiManager?): Boolean {
    if (Build.VERSION.SDK_INT >= 30 && wifi != null) {
        return try {
            wifi.isScanThrottleEnabled
        } catch (_: Throwable) {
            true
        }
    }
    return true
}

fun wifiAddresses(context: Context): List<IpAddress> {
    val cm = context.getSystemService(ConnectivityManager::class.java) ?: return emptyList()
    val networks = try {
        cm.allNetworks
    } catch (_: Throwable) {
        return emptyList()
    }
    val out = ArrayList<IpAddress>()
    for (network in networks) {
        val caps = try {
            cm.getNetworkCapabilities(network)
        } catch (_: Throwable) {
            null
        } ?: continue
        if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) continue
        val links = try {
            cm.getLinkProperties(network)?.linkAddresses
        } catch (_: Throwable) {
            null
        } ?: continue
        for (link in links) {
            val host = link.address?.hostAddress?.substringBefore('%') ?: continue
            val scope = try {
                addressScope(host)
            } catch (_: Throwable) {
                continue
            }
            out.add(IpAddress(host, link.prefixLength, scope))
        }
    }
    return out.distinctBy { it.address }.sortedBy { it.address }
}

fun wifiInterfaceName(context: Context): String? {
    val cm = context.getSystemService(ConnectivityManager::class.java) ?: return null
    val networks = try {
        cm.allNetworks
    } catch (_: Throwable) {
        return null
    }
    for (network in networks) {
        val caps = try {
            cm.getNetworkCapabilities(network)
        } catch (_: Throwable) {
            null
        } ?: continue
        if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) continue
        val name = try {
            cm.getLinkProperties(network)?.interfaceName
        } catch (_: Throwable) {
            null
        }
        if (!name.isNullOrBlank()) return name
    }
    return null
}

/** Root read of the Wi-Fi interface. Not the LLDP helper. A failure does not stop the walk. */
fun readWifiIdentity(context: Context): WifiMacRead {
    val iface = wifiInterfaceName(context)
    if (iface.isNullOrBlank() || !iface.matches(Regex("^[A-Za-z0-9._-]+$"))) {
        return classifyWifiMac(iface, null, readFailed = true)
    }
    val su = suBinary()
    if (su == "su" || !java.io.File(su).isFile) {
        return classifyWifiMac(iface, null, suMissing = true)
    }
    val cmd = "ip -o link show $iface; echo WIFI_MAPPER_SPLIT; cat /sys/class/net/$iface/address; echo WIFI_MAPPER_SPLIT; cat /proc/sys/kernel/hostname"
    val proc = try {
        ProcessBuilder(su, "-c", cmd).redirectErrorStream(true).start()
    } catch (_: Throwable) {
        return classifyWifiMac(iface, null, suMissing = true)
    }
    val finished = try {
        proc.waitForTimeout(2_000L)
    } catch (_: Throwable) {
        false
    }
    if (!finished) {
        try {
            proc.killForcibly()
        } catch (_: Throwable) {
        }
        return classifyWifiMac(iface, null, readFailed = true)
    }
    val text = try {
        proc.inputStream.bufferedReader().readText()
    } catch (_: Throwable) {
        return classifyWifiMac(iface, null, readFailed = true)
    }
    if (proc.exitValue() != 0 && text.isBlank()) return classifyWifiMac(iface, null, readFailed = true)
    return classifyWifiMac(iface, text)
}

/**
 * IPv4 for [bssid] from the neighbor table of the current Wi-Fi association.
 * Reads what that interface already has. Does not join and opens no packet socket.
 * Null when the phone cannot see that BSSID, including when `su` is missing and the proc table has no match.
 */
internal fun seenApIpv4(context: Context, bssid: String, ownIpv4: String?): String? {
    val iface = wifiLinkIface(context, ownIpv4) ?: return null
    if (!iface.matches(Regex("^[A-Za-z0-9._-]+$"))) return null
    val proc = try {
        val file = java.io.File("/proc/net/arp")
        if (file.isFile) file.readText() else null
    } catch (_: Throwable) {
        null
    }
    val fromProc = ipv4ForBssid(bssid, iface, proc)
    if (fromProc != null) return fromProc
    return ipv4ForBssid(bssid, iface, neighShow(iface), ifaceAlreadySelected = true)
}

private fun neighShow(iface: String): String? {
    val su = suBinary()
    if (su == "su" || !java.io.File(su).isFile) return null
    val proc = try {
        ProcessBuilder(su, "-c", "ip neigh show dev $iface").redirectErrorStream(true).start()
    } catch (_: Throwable) {
        return null
    }
    val finished = try {
        proc.waitForTimeout(2_000L)
    } catch (_: Throwable) {
        false
    }
    if (!finished) {
        try {
            proc.killForcibly()
        } catch (_: Throwable) {
        }
        return null
    }
    val text = try {
        proc.inputStream.bufferedReader().readText()
    } catch (_: Throwable) {
        null
    }
    if (text.isNullOrBlank() || proc.exitValue() != 0) return null
    return text
}

internal fun Process.waitForTimeout(timeoutMs: Long): Boolean {
    if (Build.VERSION.SDK_INT >= 26) {
        return AppClock.processWait(this, timeoutMs)
    }
    val deadline = AppClock.monoMs() + timeoutMs.coerceAtLeast(0L)
    while (true) {
        try {
            exitValue()
            return true
        } catch (_: IllegalThreadStateException) {
            if (AppClock.monoMs() >= deadline) return false
            try {
                AppClock.sleep(20L)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return false
            }
        }
    }
}

internal fun Process.killForcibly() {
    if (Build.VERSION.SDK_INT >= 26) {
        destroyForcibly()
    } else {
        destroy()
    }
}

/**
 * This compile SDK's WifiInfo and LinkProperties expose no LLDP neighbor.
 * There is no chassis id, port id, or system name to store.
 * The on-air MAC is a separate root read. The user is never asked to type it.
 */
fun lldpNeighborOnSdk(): Boolean = false

fun readLinkLldp(): LldpId? = null

fun sampleAssociation(context: Context): Association {
    val wifi = context.getSystemService(WifiManager::class.java)
    val info = try {
        wifi?.connectionInfo
    } catch (_: Throwable) {
        null
    }
    val connected = info != null && info.networkId != -1 && info.supplicantState == SupplicantState.COMPLETED
    return associationFacts(
        connected = connected,
        ssid = info?.ssid,
        bssid = info?.bssid,
        rssi = if (connected) info?.rssi else null,
        freqMhz = if (connected) info?.frequency else null,
        addresses = if (connected) wifiAddresses(context) else emptyList(),
    )
}

data class SessionOptions(
    val gps: Boolean,
    val steps: Boolean,
    val arcore: Boolean,
    val uwb: Boolean,
    val scanTimeoutMs: Long,
    val rttTimeoutMs: Long,
    val pauseMs: Long,
    val rttRetryMs: Long = WalkConstants.RTT_RETRY_MS,
    val uwbTimeoutMs: Long = WalkConstants.UWB_TIMEOUT_MS,
    val bleWindowMs: Long,
    val bleExtended: Boolean?,
    val association: Association,
    val bleRecord: Boolean = false,
    val bleAllow: List<String> = emptyList(),
)

/** Dropped only when the callback cannot be queued. A queued advertisement is kept. */
internal fun noteBleOffer(closed: Boolean, queued: Boolean, dropped: AtomicLong) {
    if (closed || !queued) dropped.incrementAndGet()
}

/** Whole-request RTT failure. Busy retries once. Not-available pauses and does not retry. */

fun leExtendedAdvertising(context: Context): Boolean? {
    if (Build.VERSION.SDK_INT < 26) return null
    return try {
        val manager = context.getSystemService(android.bluetooth.BluetoothManager::class.java) ?: return null
        val adapter = manager.adapter ?: return null
        adapter.isLeExtendedAdvertisingSupported
    } catch (_: Throwable) {
        null
    }
}

enum class ScanPhase { IDLE, RUNNING, PAUSING }

data class ScanClock(val phase: ScanPhase, val pauseEndsAt: Long, val pauseTotalMs: Long = 0L)

/** Blank while idle. Running has no countdown. The pause counts down to the next startScan. */
fun scanClockLabel(clock: ScanClock, now: Long, paused: Boolean = false): String {
    if (paused) return S("Paused")
    return when (clock.phase) {
        ScanPhase.IDLE -> ""
        ScanPhase.RUNNING -> S("Scan running")
        ScanPhase.PAUSING -> {
            val remainMs = (clock.pauseEndsAt - now).coerceAtLeast(0L)
            val seconds = ((remainMs + 999L) / 1000L).toInt()
            S("Next scan in %1\$d s", seconds)
        }
    }
}

/**
 * The walk-file GPS entry. A code-differential fix stays, with its coordinate shift, until a newer
 * differential fix replaces it. A provider fix does not take its place.
 */
internal fun walkFileGps(differential: Fix?, provider: Fix?): Fix? = differential ?: provider

/** A GPS provider fix. Heading may sit beside it. The ARCore pose and steps do not. */
internal fun gpsTrackSnapshot(fix: Fix, around: LocationSnapshot = LocationSnapshot()): LocationSnapshot {
    return around.copy(
        gps = fix,
        network = null,
        fused = null,
        gnss = null,
        arcore = null,
        steps = null,
        uwb = null,
        ble = null,
        nan = null,
        arcoreUpdating = null,
        stepsUpdating = null,
        goodSource = null,
        stepDriftM = null,
    )
}

/** An ARCore pose. A fresh step sample may sit beside it. The GPS fix does not. */
internal fun arTrackSnapshot(fix: ArFix, around: LocationSnapshot = LocationSnapshot()): LocationSnapshot {
    return around.copy(
        gps = null,
        network = null,
        fused = null,
        gnss = null,
        arcore = fix,
        uwb = null,
        ble = null,
        nan = null,
        gpsUpdating = null,
        goodSource = null,
    )
}

/**
 * The 500 ms trail record. GPS fixes and ARCore poses are written when they arrive.
 * This record is steps only, and it never holds both a GPS fix and an ARCore pose.
 */
internal fun positionTickRecord(snap: LocationSnapshot): LocationSnapshot? {
    if (snap.arcore != null || snap.steps == null) return null
    val stored = snap.copy(
        gps = null,
        network = null,
        fused = null,
        gnss = null,
        arcore = null,
        uwb = null,
        ble = null,
        nan = null,
        gpsUpdating = null,
        arcoreUpdating = null,
        goodSource = null,
    )
    if (stored.gps != null || stored.arcore != null) return null
    return stored
}

/**
 * Segment notes for one ARCore update.
 * A generation that is tracking is current before the north alignment of that update, so the
 * alignment and the pose written with it share that id. Tracking loss writes the alignment first, then clears.
 */
internal data class ArSegmentNotes(
    val beforeNorthAlignment: Int?,
    val finishNorthAlignment: Boolean,
    val afterNorthAlignment: Int?,
)

internal fun arSegmentNotes(previous: ArFix?, next: ArFix?): ArSegmentNotes {
    val generation = next?.generation
    val tracking = next != null && next.tracking == "TRACKING"
    val sameGeneration = next != null && previous?.generation == next.generation
    val breaking = !tracking || !sameGeneration
    return ArSegmentNotes(
        beforeNorthAlignment = if (breaking && tracking) generation else null,
        finishNorthAlignment = breaking,
        afterNorthAlignment = if (tracking) generation else null,
    )
}

class SourceHub(private val context: Context, private val recorder: WalkRecorder) {
    private val main = Handler(Looper.getMainLooper())
    private val callbacks: ExecutorService = AppClock.singleThread()
    private val rangeExecutor: ExecutorService = AppClock.singleThread()
    private val wifi = context.getSystemService(WifiManager::class.java)
    private val rtt: Any? = if (Build.VERSION.SDK_INT >= 28) context.getSystemService(WifiRttManager::class.java) else null
    private val location = context.getSystemService(LocationManager::class.java)
    private val sensors = context.getSystemService(SensorManager::class.java)
    private var scanner: BluetoothLeScanner? = null
    private var bleCallback: ScanCallback? = null
    private val bleQueue = LinkedBlockingQueue<BleEvent>()
    private val bleLock = Any()
    private val bleDropped = AtomicLong()
    @Volatile private var bleClosed = false
    @Volatile private var bleStop = false
    private var bleWorker: Thread? = null
    private var bleWindowMs = WalkConstants.BLE_WINDOW_MS
    private var bleExtended: Boolean? = null
    @Volatile private var bleRecord = false
    @Volatile private var bleAllow: Set<String> = emptySet()
    private var screenRegistered = false
    private val bleRestart = Runnable {
        if (!running) return@Runnable
        haltBleScan()
        startBle()
    }
    private val lldpLock = Object()
    private var lldpProcess: Process? = null
    private val heardLldp = HashSet<String>()
    private var previousKey: List<Pair<String, Long>>? = null
    private val gate = ScanAttemptGate()
    private val sleepLock = Object()
    @Volatile private var atApKick = 0
    @Volatile private var joinHeld = false
    @Volatile private var lastSubmittedSeq = -1
    @Volatile private var gps: Fix? = null
    @Volatile private var gpsElapsed: Long = 0L
    @Volatile private var differentialFix: Fix? = null
    @Volatile private var networkFix: Fix? = null
    @Volatile private var networkElapsed: Long = 0L
    @Volatile private var gnss: GnssFix? = null
    @Volatile private var gpsUtcOffsetS: Int? = null
    @Volatile private var baro: Double? = null
    @Volatile private var steps: StepSample? = null
    @Volatile private var stepsElapsed: Long = 0L
    @Volatile private var lastAttemptDoneElapsed: Long = 0L
    @Volatile private var scanPhase = ScanPhase.IDLE
    @Volatile private var pauseEndsAt = 0L
    @Volatile private var pauseTotalMs = 0L
    private var lastRaw: Long? = null
    private var lastStepRaw: Long? = null
    @Volatile private var lastHeading: Double? = null
    @Volatile private var lastHeadingIsTrue: Boolean = false
    @Volatile private var lastHeadingAccuracy: Double? = null
    @Volatile private var phoneTopHeading: Double? = null
    @Volatile private var phoneTopIsTrue: Boolean = false
    @Volatile private var phoneTopUp: Double? = null
    @Volatile private var lastOrient: PhoneQuaternion? = null
    @Volatile private var lastOrientFrame: String? = null
    @Volatile private var lastDeclinationDeg: Double? = null
    @Volatile private var lastDeclinationInputs: DeclinationInputs? = null
    @Volatile private var lastDeclinationPlace: DeclinationPlace? = null
    private val anchorLock = Any()
    private val anchorWindow = AnchorOffsetWindow()
    @Volatile private var anchorExpireGeneration = -1
    private val anchorExpire = Runnable {
        val generation = anchorExpireGeneration
        val mean = synchronized(anchorLock) { anchorWindow.expire(generation) }
        if (mean != null) writeAnchor(generation, mean)
    }
    private val nan = mutableListOf<NanSighting>()
    @Volatile private var arFix: ArFix? = null
    @Volatile private var arElapsed: Long = 0L
    private val posePolicy = PoseRecordPolicy { WalkSettings.poseRecordSettings(context) }
    private var lastGoodFix: ArFix? = null
    private var anchorWindowStartNs = 0L
    private val positionTick: Runnable = object : Runnable {
        override fun run() {
            if (!running) return
            recorder.expireLiveRanges(AppClock.monoNs())
            writePositionNow()
            publishDueGnss()
            if (running) AppClock.postDelayed(main, this, WalkConstants.POSITION_INTERVAL_MS)
        }
    }
    var ar: ArFix?
        get() = arFix
        set(value) {
            val previous = arFix
            arFix = value
            arElapsed = if (value != null) AppClock.monoNs() else 0L
            val fix = value
            val sameGeneration = fix != null && previous?.generation == fix.generation
            val tracking = fix != null && fix.tracking == "TRACKING"
            val notes = arSegmentNotes(previous, fix)
            if (notes.beforeNorthAlignment != null) recorder.noteLiveSegment(notes.beforeNorthAlignment)
            if (notes.finishNorthAlignment) finishNorthAlignmentEarly()
            recorder.noteLiveSegment(notes.afterNorthAlignment)
            if (fix != null && tracking && (previous?.tracking != "TRACKING" || !sameGeneration)) {
                beginAnchor(fix.generation)
            }
            if (tracking) offerAnchorSample()
            if (fix != null && running) recordCamera(fix)
            if (previous?.tracking != fix?.tracking || previous?.generation != fix?.generation) {
                writePositionNow()
            }
        }

    /** Close the current ARCore alignment window and pose section before switching levels. */
    fun finishLevelSegment() {
        finishNorthAlignmentEarly()
        arFix = null
        arElapsed = 0L
        lastGoodFix = null
        posePolicy.onSegmentBreak()
    }

    fun isStill(): Boolean = posePolicy.stillNow()
    var onLine: (() -> Unit)? = null
    @Volatile private var running = false
    @Volatile private var generation = 0
    @Volatile var gpsOn = true
    @Volatile var stepsOn = true
    @Volatile var arcoreOn = false
    private var scanTimeoutMs = WalkConstants.SCAN_TIMEOUT_MS
    private var rttWaitMs = WalkConstants.RTT_TIMEOUT_MS
    private var pauseMs = WalkConstants.PAUSE_MS
    private var rttRetryMs = WalkConstants.RTT_RETRY_MS
    private var uwbTimeoutMs = WalkConstants.UWB_TIMEOUT_MS
    @Volatile private var bleEpoch = 0
    @Volatile var ntripNeedsPosition = false
    @Volatile var walkPaused: Boolean = false
        private set

    fun setWalkPaused(paused: Boolean) {
        walkPaused = paused
        if (!running) return
        if (paused) scanPhase = ScanPhase.IDLE
        synchronized(sleepLock) { sleepLock.notifyAll() }
    }
    private var lastAssociation: Association? = null
    private var uwbRanger: UwbRanger? = null
    /** True while this walk asked for phone UWB. Walk stop clears it and leaves the foreground answerer running. */
    @Volatile private var uwbProbe = false

    fun walkProbesUwb(): Boolean = running && uwbProbe
    private var module: EbyteReader? = null
    private var moduleDevices: List<String> = emptyList()
    private var moduleSetId: String? = null
    private var moduleNoneNoted = false
    var onModuleNotice: ((String) -> Unit)? = null
    var onAskOwnAddress: (() -> Unit)? = null
    private val ranging = RangingPump()
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val joinLock = Any()
    private var joinCallback: ConnectivityManager.NetworkCallback? = null
    private var joinNetwork: Network? = null
    private val lldpWritten = HashSet<Int>()
    private var lldpMulticast: WifiManager.MulticastLock? = null

    private val scanReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, intent: Intent?) {
            if (intent?.action != WifiManager.SCAN_RESULTS_AVAILABLE_ACTION) return
            val updated = intent.getBooleanExtra(WifiManager.EXTRA_RESULTS_UPDATED, false)
            gate.onBroadcast(updated)
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, intent: Intent?) {
            val reason = when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> "screen_off"
                Intent.ACTION_SCREEN_ON -> "screen_on"
                else -> return
            }
            if (!running || !bleScanWanted(bleRecord, bleAllow)) return
            enqueueBle(BleEvent.Screen(reason))
        }
    }

    private val sensorListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            when (event.sensor.type) {
                Sensor.TYPE_PRESSURE -> deliverPressure(event.timestamp / 1_000_000_000.0, event.values[0].toDouble())
                Sensor.TYPE_ACCELEROMETER -> {
                    if (event.values.size < 3) return
                    deliverAccel(
                        event.timestamp,
                        event.values[0].toDouble(),
                        event.values[1].toDouble(),
                        event.values[2].toDouble(),
                    )
                }
                Sensor.TYPE_GYROSCOPE -> {
                    if (event.values.size < 3) return
                    deliverGyro(
                        event.timestamp,
                        event.values[0].toDouble(),
                        event.values[1].toDouble(),
                        event.values[2].toDouble(),
                    )
                }
                Sensor.TYPE_STEP_COUNTER -> deliverSteps(event.values[0].toLong())
                Sensor.TYPE_ROTATION_VECTOR -> {
                    val r = FloatArray(9)
                    SensorManager.getRotationMatrixFromVector(r, event.values)
                    rotationVectorQuaternion(event.values)?.let { notePhoneOrientation(it) }
                    deliverHeading(
                        uprightHeadingRadians(r),
                        rotationHeadingAccuracy(event.values),
                        phoneTopHeadingRadians(r),
                        phoneTopUpComponent(r),
                    )
                }
                Sensor.TYPE_MAGNETIC_FIELD -> {
                    val values = event.values
                    if (values.size >= 3) {
                        val x = values[0].toDouble()
                        val y = values[1].toDouble()
                        val z = values[2].toDouble()
                        deliverField(Math.sqrt(x * x + y * y + z * z))
                    }
                }
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    private val locationListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            when (location.provider) {
                LocationManager.GPS_PROVIDER -> deliverGps(fixOf(location), location.elapsedRealtimeNanos)
                LocationManager.NETWORK_PROVIDER -> deliverNetwork(fixOf(location), location.elapsedRealtimeNanos)
            }
        }

        @Deprecated("legacy")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
        override fun onProviderEnabled(provider: String) = Unit
        override fun onProviderDisabled(provider: String) = Unit
    }

    fun clocks(): Clocks = nowClocks(gpsUtcOffsetS)

    fun start(options: SessionOptions) {
        val gen = synchronized(sleepLock) {
            if (running) return
            posePolicy.reset()
            lastGoodFix = null
            differentialFix = null
            lastDeclinationDeg = null
            lastDeclinationInputs = null
            lastDeclinationPlace = null
            lastHeading = null
            lastHeadingIsTrue = false
            phoneTopHeading = null
            phoneTopIsTrue = false
            lastOrient = null
            lastOrientFrame = null
            running = true
            generation += 1
            generation
        }
        gpsOn = options.gps
        stepsOn = options.steps
        arcoreOn = options.arcore
        walkPaused = false
        recorder.gpsAnchorLimit = { WalkSettings.gpsAnchorAccuracyM(context) }
        val frozen = freezePlace(
            WalkSettings.placeSettings(context),
            recorder.runInfo,
            recorder.stepDriftLimitM,
        )
        recorder.placeSettings = { frozen }
        recorder.onFileFull = { fileFilled() }
        scanTimeoutMs = options.scanTimeoutMs
        rttWaitMs = options.rttTimeoutMs
        pauseMs = options.pauseMs
        rttRetryMs = options.rttRetryMs
        uwbTimeoutMs = options.uwbTimeoutMs
        bleWindowMs = options.bleWindowMs.coerceAtLeast(1L)
        bleExtended = options.bleExtended
        bleRecord = options.bleRecord
        bleAllow = options.bleAllow.toSet()
        bleClosed = false
        bleStop = false
        bleDropped.set(0L)
        bleQueue.clear()
        lastAssociation = options.association.linkFacts()
        lastAttemptDoneElapsed = AppClock.monoNs()
        lastStepRaw = null
        synchronized(joinLock) { lldpWritten.clear() }
        previousKey = null
        ranging.reset(options.rttTimeoutMs)
        uwbProbe = options.uwb
        if (!QaBridge.qa) {
            registerRttState()
            if (Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(scanReceiver, IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION), Context.RECEIVER_NOT_EXPORTED)
            } else {
                context.registerReceiver(scanReceiver, IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION))
            }
            startLocation()
            refreshDeclination()
            startSensors()
            ensureGnss()
            registerScreen()
            ensureBleWorker()
            startBle()
            startLldp()
            try {
                RecordingService.prepareWalk()
                RecordingService.start(context)
            } catch (_: Throwable) {
            }
            bindWalkUwb()
            startModule()
            startNtrip()
        }
        publishPose(trailSnapshot())
        AppClock.postDelayed(main, positionTick, WalkConstants.POSITION_INTERVAL_MS)
        val already = arFix
        if (arcoreOn && already?.tracking == "TRACKING") beginAnchor(already.generation)
        if (!QaBridge.qa) Thread({ scanLoop(gen) }, "wifi-scan").start()
    }

    fun applyBle(on: Boolean, allow: List<String>) {
        bleRecord = on
        bleAllow = allow.toSet()
        if (!running || QaBridge.qa) return
        AppClock.removeCallbacks(main, bleRestart)
        haltBleScan()
        if (!bleScanWanted(on, allow)) {
            flushOpenBle()
            return
        }
        startBle()
    }

    fun setGpsEnabled(on: Boolean) {
        gpsOn = on
        if (!running || QaBridge.qa) return
        if (on) {
            startLocation()
            return
        }
        location?.removeUpdates(locationListener)
        requestNetwork()
    }

    fun setStepsEnabled(on: Boolean) {
        stepsOn = on
        if (!running || QaBridge.qa) return
        val sm = sensors ?: return
        if (on) registerSteps(sm) else unregisterSteps(sm)
    }

    fun setArcoreEnabled(on: Boolean) {
        arcoreOn = on
        if (!on) ar = null
    }

    fun rememberLldp(markSeq: Int) {
        synchronized(joinLock) { lldpWritten += markSeq }
    }

    /**
     * Asks the system to join one open or OWE SSID. No passphrase is set, and saved networks are not changed.
     * WifiNetworkSpecifier is API 29. Older releases keep the mark and do not join.
     */
    fun requestOpenJoin(ssid: String, bssid: String, owe: Boolean, markSeq: Int): Boolean {
        if (Build.VERSION.SDK_INT < 29) return false
        val specifier = try {
            val builder = WifiNetworkSpecifier.Builder().setSsid(ssid)
            val mac = realMac(bssid)
            if (mac != null) builder.setBssid(MacAddress.fromString(mac))
            if (owe) builder.setIsEnhancedOpen(true)
            builder.build()
        } catch (_: Throwable) {
            return false
        }
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(specifier)
            .build()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                noteJoinNetwork(this, network)
                noteArrived(markSeq)
            }
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                noteJoinNetwork(this, network)
                noteArrived(markSeq)
            }
            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                noteJoinNetwork(this, network)
                noteArrived(markSeq)
            }
            override fun onLost(network: Network) = clearJoinNetwork(this, network)
        }
        val cm = connectivity ?: return false
        return synchronized(joinLock) {
            val previous = joinCallback
            joinCallback = callback
            joinNetwork = null
            if (previous != null) {
                try {
                    cm.unregisterNetworkCallback(previous)
                } catch (_: Throwable) {
                }
            }
            try {
                cm.requestNetwork(request, callback)
                RecordingService.noteConnectedDevice(RecordingService.REASON_AT_AP, true)
                true
            } catch (denied: SecurityException) {
                // Missing CHANGE_NETWORK_STATE. The callback was never registered.
                if (joinCallback === callback) {
                    joinCallback = null
                    joinNetwork = null
                }
                RecordingService.noteConnectedDevice(RecordingService.REASON_AT_AP, false)
                throw denied
            } catch (_: Throwable) {
                if (joinCallback === callback) {
                    joinCallback = null
                    joinNetwork = null
                }
                RecordingService.noteConnectedDevice(RecordingService.REASON_AT_AP, false)
                false
            }
        }
    }

    fun releaseApJoin() {
        joinHeld = false
        val callback = synchronized(joinLock) {
            val current = joinCallback
            joinCallback = null
            joinNetwork = null
            RecordingService.noteConnectedDevice(RecordingService.REASON_AT_AP, false)
            current
        }
        if (callback != null) {
            try {
                connectivity?.unregisterNetworkCallback(callback)
            } catch (_: Throwable) {
            }
        }
        synchronized(sleepLock) { sleepLock.notifyAll() }
    }

    private fun noteArrived(markSeq: Int) {
        synchronized(joinLock) {
            if (markSeq in lldpWritten) return
        }
        val id = readLinkLldp()?.stored() ?: return
        val wrote = writeSeq { recorder.addLldp(clocks(), markSeq, id) ?: error("empty lldp") }
        if (wrote != null) synchronized(joinLock) { lldpWritten += markSeq }
    }

    fun scanClock(): ScanClock = ScanClock(scanPhase, pauseEndsAt, pauseTotalMs)

    fun stop() {
        uwbProbe = false
        walkPaused = false
        finishNorthAlignmentEarly()
        scanPhase = ScanPhase.IDLE
        pauseEndsAt = 0L
        pauseTotalMs = 0L
        recorder.onFileFull = null
        LinkNames.stop()
        releaseApJoin()
        synchronized(sleepLock) {
            if (!running) {
                ranging.abandonAll()
                recorder.wakeLldp()
                flushGnss()
                stopGnss()
                return
            }
            running = false
            differentialFix = null
            generation += 1
            sleepLock.notifyAll()
            posePolicy.reset()
            lastGoodFix = null
        }
        recorder.wakeLldp()
        AppClock.removeCallbacks(main, positionTick)
        gate.cancel()
        ranging.abandonAll()
        recorder.guardWrite { recorder.finishRtt() }
        recorder.guardWrite { recorder.flushUwb() }
        val ranger = uwbRanger
        uwbRanger = null
        ranger?.setProbing(false)
        endWalkModule()
        if (ranger != null) RecordingService.noteConnectedDevice(RecordingService.REASON_UWB, false)
        try {
            context.unregisterReceiver(scanReceiver)
        } catch (_: Throwable) {
        }
        unregisterRttState()
        sensors?.unregisterListener(sensorListener)
        location?.removeUpdates(locationListener)
        flushGnss()
        stopGnss()
        stopNtrip()
        stopBle()
        unregisterScreen()
        stopLldp()
    }

    fun shutdown() {
        stop()
        callbacks.shutdown()
        rangeExecutor.shutdown()
    }

    /**
     * One ranger for the foreground app. A walk reuses it and turns probing on.
     * This does not create a second ranger when the app already has one.
     */
    private fun bindWalkUwb() {
        val app = context.applicationContext as? WifiMapperApp
        if (app != null) {
            app.refreshUwb()
            return
        }
        if (uwbProbe) startUwb()
    }

    /** The foreground answerer, used while a walk is probing. Does not replace a ranger the app already holds. */
    fun attachUwb(ranger: UwbRanger) {
        val same = uwbRanger === ranger
        uwbRanger = ranger
        ranger.setProbing(true)
        if (!same) RecordingService.noteConnectedDevice(RecordingService.REASON_UWB, true)
    }

    /** The app left the foreground. Drop the reference. The caller stops the ranger. */
    fun forgetUwb(ranger: UwbRanger) {
        if (uwbRanger !== ranger) return
        uwbRanger = null
        RecordingService.noteConnectedDevice(RecordingService.REASON_UWB, false)
    }

    fun onUwbRanging(rangingNow: Boolean) {
        if (guardSensor { recorder.addUwbState(clocks(), rangingNow) }) {
            onLine?.let { AppClock.post(main, it) }
        }
    }

    internal fun notePhoneOrientation(orient: PhoneQuaternion, frame: String = "magnetic") {
        if (frame == "true") {
            lastOrient = orient
            lastOrientFrame = "true"
            return
        }
        val decl = lastDeclinationDeg ?: refreshDeclination()
        if (decl != null && decl.isFinite()) {
            lastOrient = rotateQuaternionToTrueEnu(orient, decl)
            lastOrientFrame = "true"
        } else {
            lastOrient = orient
            lastOrientFrame = "magnetic"
        }
    }

    fun onUwbSighting(sighting: UwbSighting) {
        recorder.noteStillness(posePolicy.stillNow())
        guardSensor {
            val orient = lastOrient
            val qx = orient?.x ?: sighting.orientQx
            val qy = orient?.y ?: sighting.orientQy
            val qz = orient?.z ?: sighting.orientQz
            val qw = orient?.w ?: sighting.orientQw
            recorder.addUwb(
                clocks(),
                sighting.copy(
                    heading = lastHeading ?: sighting.heading,
                    orientQx = qx,
                    orientQy = qy,
                    orientQz = qz,
                    orientQw = qw,
                    orientFrame = when {
                        orient != null -> lastOrientFrame ?: "magnetic"
                        qw != null -> sighting.orientFrame ?: "magnetic"
                        else -> null
                    },
                ),
            )
        }
        onLine?.let { AppClock.post(main, it) }
    }

    fun onUwbProbeDone(address: String) {
        guardSensor { recorder.noteUwbProbe(address) }
    }

    private fun startUwb() {
        if (Build.VERSION.SDK_INT < 31) return
        if (uwbRanger != null) {
            uwbRanger?.setProbing(true)
            return
        }
        val ranger = UwbRanger(
            context = context,
            deviceId = recorder.deviceId,
            onState = { onUwbRanging(it) },
            onResult = { onUwbSighting(it) },
            onProbeDone = { onUwbProbeDone(it) },
            onPeerGone = { hello -> recorder.dropAnchorPhone(hello) },
        )
        uwbRanger = ranger
        RecordingService.noteConnectedDevice(RecordingService.REASON_UWB, true)
        ranger.setProbing(true)
        ranger.start()
    }

    /** Tag list for the Ebyte module. The uwb-module thread writes it. wifi-scan does not. */
    fun setModuleDevices(devices: List<String>) {
        moduleDevices = devices.toList()
        if (moduleSetId == null && moduleDevices.isNotEmpty()) moduleSetId = java.util.UUID.randomUUID().toString()
        module?.setDevices(moduleDevices, moduleSetId)
    }

    /** Remembered module addresses, including names past the five written to the module. */
    private var rememberedModules: List<String> = emptyList()

    /**
     * Venue anchors for the current level, or heard `uwbXXXX` modules when the venue has none.
     * A newly heard name joins the remembered set in address order. Only the first five are written.
     * A scan that leaves the written list in place does not configure the module again.
     * The none notice is for an empty list in use. A quiet scan does not clear a list already ranging.
     */
    fun refreshModuleDevices(levelChanged: Boolean = false) {
        if (module == null) return
        if (levelChanged) moduleNoneNoted = false
        val level = recorder.levelId
        val entries = if (level != null) recorder.venueForLevel(level).entries else emptyList()
        val heard = recorder.newestScan()?.obs.orEmpty()
        val own = savedOwnHex()
        val anchors = usableAnchors(entries, own)
        rememberedModules = if (anchors.isNotEmpty()) {
            addressesInOrder(anchors)
        } else {
            rememberedModuleHexes(rememberedModules, heard, own)
        }
        val devices = rememberedModules.take(5).map { "ebyte:$it" }
        if (devices.isEmpty()) {
            if (!moduleNoneNoted) {
                moduleNoneNoted = true
                module?.showNoDevices()
            }
        } else {
            if (moduleNoneNoted) module?.clearNoDevices()
            moduleNoneNoted = false
        }
        if (devices == moduleDevices) return
        setModuleDevices(devices)
    }

    /** The saved tag address, when this phone has one module profile. */
    private fun savedOwnHex(): String? {
        val memory = PrefsMemory(context)
        val sources = LinkedHashSet<String>()
        for (serial in memory.recordSerials()) {
            val source = memory.profile(serial)?.source?.uppercase() ?: continue
            if (source.length == 4) sources += source
        }
        return sources.singleOrNull()
    }

    /** Store the typed own address and let the next configure write. */
    fun saveModuleAddress(hex: String) {
        module?.saveOwnAddress(hex)
    }

    /** The module line the reader last published. Blank before the reader starts. */
    fun moduleLine(): String = module?.currentLine().orEmpty()

    /** Drops a module-line failure. Needs-restore stays until a read-back shows it restored. */
    fun dismissModuleFailure(): Boolean = module?.dismissFailure() == true

    /** Ebyte serial port. The wifi-scan thread does not start this and does not read the port. */
    internal fun ensureModule() {
        if (QaBridge.qa) return
        if (module != null) return
        val reader = EbyteReader(
            context,
            onRange = { range ->
                recorder.noteStillness(posePolicy.stillNow())
                if (guardSensor { recorder.addModuleRange(clocks(), range) }) {
                    onLine?.let { AppClock.post(main, it) }
                }
            },
            onNote = { note ->
                if (guardSensor { recorder.addModuleNote(clocks(), note) }) {
                    onLine?.let { AppClock.post(main, it) }
                }
            },
            onNotice = { text -> AppClock.post(main) { onModuleNotice?.invoke(text) } },
            onAsk = { AppClock.post(main) { onAskOwnAddress?.invoke() } },
        )
        module = reader
        reader.start()
    }

    private fun startModule() {
        ensureModule()
        refreshModuleDevices()
        module?.beginWalk()
    }

    /** The walk ended. The reader stays up and sets the open module back to a tag. */
    private fun endWalkModule() {
        module?.endWalk()
    }

    fun deliverUsb(intent: Intent?) {
        module?.deliver(intent)
    }

    fun snapshot(): LocationSnapshot {
        val nanCopy = if (nan.isEmpty()) null else nan.toList()
        nan.clear()
        val done = lastAttemptDoneElapsed
        val (providerOut, gpsUpdating) = fresh(gpsOn, gps, gpsElapsed, done)
        val gpsOut = walkFileGps(differentialFix, providerOut)
        val (arOut, arUpdating) = fresh(arcoreOn, arFix, arElapsed, done)
        val (stepsOut, stepsUpdating) = fresh(stepsOn, steps, stepsElapsed, done)
        return withPose(
            LocationSnapshot(
                gps = gpsOut,
                arcore = arOut,
                steps = stepsOut,
                baroHpa = baro,
                nan = nanCopy,
                gpsUpdating = gpsUpdating,
                arcoreUpdating = arUpdating,
                stepsUpdating = stepsUpdating,
            ),
        )
    }

    /** GPS, camera, and steps aged against the line. No gnss, ble, uwb, or nan. */
    private fun trailSnapshot(): LocationSnapshot {
        val now = AppClock.monoNs()
        val (gpsOut, gpsUpdating) = aged(gpsOn, gps, gpsElapsed, now)
        val (arOut, arUpdating) = aged(arcoreOn, arFix, arElapsed, now)
        val (stepsOut, stepsUpdating) = aged(stepsOn, steps, stepsElapsed, now)
        return withPose(
            LocationSnapshot(
                gps = gpsOut,
                arcore = arOut,
                steps = stepsOut,
                baroHpa = baro,
                gpsUpdating = gpsUpdating,
                arcoreUpdating = arUpdating,
                stepsUpdating = stepsUpdating,
            ),
        )
    }

    /** Heading converted to true north at ingress when declination is known, else magnetic. */
    private fun withPose(base: LocationSnapshot): LocationSnapshot {
        val place = chooseDeclinationPlace(base.gps ?: freshGpsFix(), freshNetworkFix(), lastKnownFix(), venueFix())
        val declination = if (place != null) geomagneticDeclination(place) else null
        if (declination != null) {
            lastDeclinationDeg = declination.first
            lastDeclinationInputs = declination.second
            lastDeclinationPlace = place
            recorder.noteDeclination(declination.first)
        }
        val declDeg = declination?.first ?: lastDeclinationDeg
        val declInputs = declination?.second ?: lastDeclinationInputs
        val declPlace = place ?: lastDeclinationPlace
        val heading = lastHeading
        val headingFrame = if (heading != null) {
            if (lastHeadingIsTrue) "true" else "magnetic"
        } else {
            null
        }
        return base.copy(
            heading = heading,
            headingFrame = headingFrame,
            headingAccuracyRad = if (heading != null) lastHeadingAccuracy else null,
            declinationDeg = declDeg,
            declinationLat = declInputs?.lat,
            declinationLon = declInputs?.lon,
            declinationAltM = declInputs?.alt,
            declinationTimeMs = declInputs?.timeMs,
            declinationSource = declPlace?.source,
            declinationAccuracyM = declPlace?.accuracyM,
            declinationUnknown = declDeg == null,
        )
    }

    internal fun refreshDeclination(gpsOverride: Fix? = null): Double? {
        val place = chooseDeclinationPlace(gpsOverride ?: freshGpsFix(), freshNetworkFix(), lastKnownFix(), venueFix())
        if (place != null) {
            val declination = geomagneticDeclination(place)
            lastDeclinationDeg = declination.first
            lastDeclinationInputs = declination.second
            lastDeclinationPlace = place
            recorder.noteDeclination(declination.first)
            return declination.first
        }
        return lastDeclinationDeg
    }

    private fun freshGpsFix(): Fix? {
        differentialFix?.let { return it }
        val fix = gps ?: return null
        val now = AppClock.monoNs()
        return if (sourceSampleFresh(true, gpsElapsed, now)) fix else null
    }

    private fun beginAnchor(generation: Int) {
        if (!running) return
        val now = AppClock.monoNs()
        synchronized(anchorLock) {
            if (anchorWindow.openGeneration() == generation) return
            anchorWindow.begin(generation, now)
            anchorWindowStartNs = now
        }
        anchorExpireGeneration = generation
        AppClock.removeCallbacks(main, anchorExpire)
        AppClock.postDelayed(main, anchorExpire, 2_000L)
    }

    private fun offerAnchorSample() {
        val fix = arFix ?: return
        if (fix.tracking != "TRACKING") return
        if (!phoneTopIsTrue) return
        val top = phoneTopHeading ?: return
        val yaw = fix.phoneTopYaw ?: return
        val sessionUp = fix.phoneTopUp ?: return
        val sensorUp = phoneTopUp ?: return
        val up = if (Math.abs(sensorUp) >= Math.abs(sessionUp)) sensorUp else sessionUp
        val now = AppClock.monoNs()
        val mean = synchronized(anchorLock) {
            anchorWindow.sample(fix.generation, now, top, yaw, up)
        } ?: return
        AppClock.removeCallbacks(main, anchorExpire)
        writeAnchor(fix.generation, mean)
    }

    private fun finishNorthAlignmentEarly() {
        val generation: Int
        val mean: Double?
        synchronized(anchorLock) {
            generation = anchorWindow.openGeneration() ?: return
            mean = anchorWindow.endEarly(generation)
        }
        AppClock.removeCallbacks(main, anchorExpire)
        if (mean != null) writeAnchor(generation, mean)
    }

    private fun writeAnchor(generation: Int, heading: Double) {
        if (!running || !heading.isFinite()) return
        var wrote = false
        val ok = guardSensor {
            wrote = recorder.addNorthAlignment(clocks(), generation, heading, lastHeadingAccuracy) != null
        }
        if (!ok || !wrote) return
        onLine?.let { AppClock.post(main, it) }
        val now = AppClock.monoNs()
        val timing = if (anchorWindowStartNs > 0L) (now - anchorWindowStartNs) / 1_000_000_000.0 else 0.0
        recordAnchorPose(0.0, timing.coerceAtLeast(0.0), null)
    }

    private data class DeclinationInputs(val lat: Double, val lon: Double, val alt: Double, val timeMs: Long)

    private fun geomagneticDeclination(place: DeclinationPlace): Pair<Double, DeclinationInputs> {
        val alt = place.altitudeM?.takeIf { it.isFinite() } ?: 0.0
        val time = place.timeMs ?: AppClock.wallMs()
        val field = GeomagneticField(place.lat.toFloat(), place.lon.toFloat(), alt.toFloat(), time)
        return field.declination.toDouble() to DeclinationInputs(place.lat, place.lon, alt, time)
    }

    /** A network callback older than the GPS age window is not the fresh network source. */
    private fun freshNetworkFix(): Fix? {
        val fix = networkFix ?: return null
        val now = AppClock.monoNs()
        if (!sourceSampleFresh(true, networkElapsed, now)) return null
        return fix
    }

    private fun lastKnownFix(): Fix? {
        val lm = location ?: return null
        if (!granted(context, Manifest.permission.ACCESS_FINE_LOCATION)) return null
        val gpsKnown = lastKnown(lm, LocationManager.GPS_PROVIDER)
        val networkKnown = lastKnown(lm, LocationManager.NETWORK_PROVIDER)
        val newer = newerLocation(gpsKnown, networkKnown) ?: return null
        return fixOf(newer)
    }

    private fun lastKnown(lm: LocationManager, provider: String): Location? {
        return try {
            lm.getLastKnownLocation(provider)
        } catch (_: Throwable) {
            null
        }
    }

    private fun venueFix(): Fix? {
        val level = recorder.levelId ?: return null
        val row = recorder.venueForLevel(level).gps.firstOrNull() ?: return null
        return Fix(lat = row.lat, lon = row.lon, accuracyM = row.accuracyM, timeMs = row.timeMs)
    }

    private val poseFields = DoubleArray(16)

    private fun writeGpsFix(fix: Fix) {
        val elapsed = fix.elapsedRealtimeMs
        val timing = if (elapsed != null) {
            val age = AppClock.monoNs() - elapsed * 1_000_000L
            kotlin.math.abs(age) / 1_000_000_000.0
        } else {
            0.0
        }
        recordAnchorPose(fix.accuracyM ?: 0.0, timing, fix.speedMps)
        val around = withPose(LocationSnapshot(gps = fix, baroHpa = baro))
        val arPose = aged(arcoreOn, arFix, arElapsed, AppClock.monoNs()).first
        writeLine { recorder.addGpsFix(clocks(), gpsTrackSnapshot(fix, around), arPose) }
    }

    /** The pose just set, with fresh steps when there are some, and without the GPS fix. */
    private fun writeArPose(fix: ArFix, uncertaintyM: Double? = null, adoptSegment: Boolean = true) {
        val around = trailSnapshot().copy(arcore = fix)
        writeLine { recorder.addPosition(clocks(), arTrackSnapshot(fix, around), uncertaintyM, adoptSegment) }
    }

    private fun poseSample(fix: ArFix): PoseSample {
        val placed = recorder.placementAccuracyM(fix.generation)
        val uncertainty = if (placed.isFinite()) placed else posePolicy.heldUncertainty()
        return PoseSample(
            timeNs = AppClock.monoNs(),
            tracking = fix.tracking == "TRACKING",
            x = fix.pose.tx,
            y = fix.pose.ty,
            z = fix.pose.tz,
            yawRad = poseYaw(fix.pose),
            uncertaintyM = uncertainty,
            generation = fix.generation,
        )
    }

    private fun recordCamera(fix: ArFix) {
        val pending = synchronized(sleepLock) {
            if (!running) return
            val walk = generation
            val writes = posePolicy.onCamera(poseSample(fix))
            val previous = lastGoodFix
            if (fix.tracking == "TRACKING") lastGoodFix = fix
            Triple(writes, previous, walk)
        }
        if (pending.third != generation) return
        storePoseWrites(pending.first, fix, pending.second)
    }

    private fun recordFloorChange() {
        if (!running) return
        val fix = arFix ?: return
        storePoseWrites(posePolicy.onFloor(poseSample(fix)), fix)
    }

    private fun recordAnchorPose(sourceM: Double, timingErrorS: Double, speedMps: Double?) {
        if (!running) return
        val fix = arFix ?: return
        if (fix.tracking != "TRACKING") return
        storePoseWrites(posePolicy.onAnchor(poseSample(fix), sourceM, timingErrorS, speedMps), fix)
    }

    private fun storePoseWrites(writes: List<PoseWrite>, current: ArFix, lastGood: ArFix? = null) {
        for (write in writes) {
            val fix = if (write.slot == PoseSlot.LAST_GOOD) lastGood ?: continue else current
            val crumb = write.breadcrumb
            if (crumb != null) {
                writeLine {
                    recorder.addBreadcrumb(
                        clocks(),
                        Breadcrumb(crumb.dx, crumb.dy, crumb.dz, crumb.headingChangeRad, crumb.elapsedNs, crumb.uncertaintyM),
                    )
                }
            }
            writeArPose(fix, write.uncertaintyM, adoptSegment = write.slot == PoseSlot.CURRENT)
        }
    }

    private fun writePositionNow() {
        if (!running) return
        if (!gpsOn && !stepsOn && !arcoreOn) return
        val snap = trailSnapshot()
        publishPose(snap)
        val stored = positionTickRecord(snap) ?: return
        writeLine { recorder.addSteps(clocks(), stored) }
    }

    /** Fresh sources only. A stale source is already absent from [snap] and adds no pose. Fields 6–9 are the location row. */
    private fun publishPose(snap: LocationSnapshot) {
        java.util.Arrays.fill(poseFields, 0.0)
        val ar = snap.arcore
        val steps = snap.steps
        when {
            ar != null && ar.tracking == "TRACKING" -> {
                poseFields[0] = 1.0
                poseFields[1] = ar.pose.tx
                poseFields[2] = -ar.pose.tz
                poseFields[3] = snap.heading ?: 0.0
                poseFields[4] = 1.0
                poseFields[5] = ar.generation.toDouble()
            }
            steps != null -> {
                poseFields[0] = 1.0
                poseFields[1] = steps.x
                poseFields[2] = steps.y
                poseFields[3] = snap.heading ?: 0.0
                poseFields[4] = 2.0
            }
        }
        val gpsFix = snap.gps
        val gpsAcc = gpsFix?.accuracyM
        poseFields[6] = if (gpsFix != null && gpsAcc != null && gpsAcc.isFinite()) gpsAcc else Double.NaN
        val drift = if (snap.steps != null) recorder.liveDriftM() else Double.NaN
        poseFields[7] = if (drift.isFinite()) drift else Double.NaN
        val placed = if (ar != null) recorder.placementAccuracyM(ar.generation) else Double.NaN
        poseFields[8] = if (placed.isFinite()) placed else Double.NaN
        val arPlace = if (ar != null) recorder.arPlacement(ar.generation) else null
        val arLimit = recorder.placeSettings().fitWeakM
        val arAcc = if (placed.isFinite()) placed else null
        val arRej = arPlace?.compassRejected == true
        poseFields[9] = sourceValidityBits(
            gpsPresent = gpsFix != null,
            gpsUpdating = snap.gpsUpdating != false,
            gpsAccuracyM = gpsAcc,
            gpsLimitM = recorder.gpsAnchorLimit(),
            stepsPresent = snap.steps != null,
            stepsUpdating = snap.stepsUpdating != false,
            stepDriftM = if (snap.steps != null) drift else null,
            stepLimitM = recorder.stepDriftLimitM,
            arPresent = ar != null,
            arUpdating = snap.arcoreUpdating != false,
            arTracking = ar?.tracking == "TRACKING",
            arAccuracyM = arAcc,
            arLimitM = arLimit,
            arCompassRejected = arRej,
        ).toDouble()
        val waas = waasState()
        poseFields[10] = waas.ordinal.toDouble()
        val provOn = providerOn()
        poseFields[11] = gpsSourceState(running, gpsOn && provOn, gpsFix != null, snap.gpsUpdating != false, gpsAcc, recorder.gpsAnchorLimit()).ordinal.toDouble()
        poseFields[12] = arSourceState(running, arcoreOn, ar != null, snap.arcoreUpdating != false, ar?.tracking == "TRACKING", arPlace?.grade, arAcc, arLimit, arRej).ordinal.toDouble()
        poseFields[13] = stepsSourceState(running, stepsOn, snap.steps != null, snap.stepsUpdating != false, if (snap.steps != null && drift.isFinite()) drift else null, recorder.stepDriftLimitM).ordinal.toDouble()
        recorder.noteStillness(posePolicy.stillNow())
        com.davidlang.walkformat.Engine.publishPosition(poseFields)
    }

    private fun <T> aged(on: Boolean, value: T?, elapsed: Long, now: Long): Pair<T?, Boolean?> {
        val fresh = value != null && sourceSampleFresh(on, elapsed, now)
        return (if (fresh) value else null) to sourceUpdatingFlag(on, fresh)
    }

    private fun <T> fresh(on: Boolean, value: T?, elapsed: Long, done: Long): Pair<T?, Boolean?> {
        if (!on) return null to null
        if (value != null && elapsed > done) return value to null
        return null to false
    }

    /** One attempt at a time. The next startScan waits until this one finishes, then the pause. */
    private fun scanLoop(gen: Int) {
        while (running && generation == gen) {
            if (joinHeld || walkPaused) {
                synchronized(sleepLock) {
                    while (running && generation == gen && (joinHeld || walkPaused)) {
                        try {
                            AppClock.wait(sleepLock, 250)
                        } catch (_: InterruptedException) {
                        }
                    }
                }
                continue
            }
            val sample = try {
                sampleAssociation(context)
            } catch (_: Throwable) {
                Association(associated = false)
            }
            if (sample != lastAssociation) {
                if (!writeLine { recorder.addAssociation(clocks(), sample) }) return
                lastAssociation = sample
            }
            gate.openAttempt()
            releaseApJoin()
            val windowStartUs = AppClock.monoNs() / 1_000L
            val started = try {
                wifi?.startScan() == true
            } catch (_: SecurityException) {
                false
            }
            if (!running || generation != gen) {
                gate.closeAttempt()
                return
            }
            if (!started) {
                gate.closeAttempt()
                val throttled = throttleOn(wifi)
                finishAttempt()
                if (!writeLine { recorder.addScanAttempt(clocks(), "refused", throttled, sample) }) return
                val retry = retryWaitMs(refused = true, throttled = throttled, pauseMs = pauseMs)
                sleepMs(retry, gen)
                continue
            }
            scanPhase = ScanPhase.RUNNING
            val requestedUs = windowStartUs
            val deadline = AppClock.monoMs() + scanTimeoutMs
            val got = gate.awaitDelivery(deadline) { running && generation == gen }
            if (!running || generation != gen) {
                gate.closeAttempt()
                return
            }
            if (!got) {
                scanPhase = ScanPhase.IDLE
                gate.closeAttempt()
                val throttled = throttleOn(wifi)
                finishAttempt()
                if (!writeLine {
                        recorder.addScanAttempt(clocks(), "timeout", throttled, sample, scanTimeoutMs, requestedUs)
                    }
                ) return
                val retry = retryWaitMs(refused = false, throttled = throttled, pauseMs = pauseMs)
                sleepMs(retry, gen)
                continue
            }
            val updated = gate.resultsUpdated
            gate.closeAttempt()
            val captured = captureArrived(windowStartUs)
            val cached = if (deliveryCached(previousKey, captured.pairs)) true else null
            previousKey = resultListKey(captured.pairs)
            finishAttempt()
            val plan = channelPlanOf(recorder.runInfo)
            val labelled = captured.pending
            val cycle = writeSeq {
                recorder.stageScan(
                    clocks(),
                    labelled.map { it.obs },
                    snapshot(),
                    association = sample,
                    cached = cached,
                    resultsUpdated = updated,
                    requestedUs = requestedUs,
                    how = SCAN_HOW_PLATFORM,
                    durationUs = null,
                    dropped = captured.dropped,
                )
            }
            if (cycle == null) return
            val rangeRows = labelled.filter { !skipRanging(it.obs.freqMhz, plan) }
            val waitRtt = if (rttHardware()) ranging.submit(cycle, rangeRows, null) else false
            lastSubmittedSeq = cycle
            val ranger = uwbRanger
            val sessions = ranger?.peerAddresses().orEmpty()
            val hellos = ranger?.peerHelloHashes().orEmpty()
            if (ranger != null) recorder.armUwbProbes(hellos, AppClock.monoNs(), sessions)
            val waitUwb = sessions.isNotEmpty()
            if (waitRtt || waitUwb || rttHardware()) recorder.noteScanRanging()
            if (waitRtt && sample.associated && !sample.ssid.isNullOrBlank()) {
                try {
                    wifi?.reconnect()
                } catch (_: Throwable) {
                }
            }
            if (waitRtt || waitUwb) awaitProbes(gen, cycle, waitRtt, waitUwb)
            val closedUs = AppClock.monoNs() / 1_000L
            val (heading, uncertainty) = recorder.compassInWindow(windowStartUs, closedUs)
            val reports = recorder.moduleReportsInWindow(windowStartUs, closedUs)
            val seq = writeSeq { recorder.finishScanWindow(null, heading, uncertainty, reports) }
            if (seq == null) return
            if (waitRtt) ranging.alias(cycle, seq)
            uwbRanger?.noteRound(recorder.uwbHeard())
            AppClock.post(main) { refreshModuleDevices() }
            synchronized(sleepLock) { sleepLock.notifyAll() }
            sleepMs(pauseMs, gen)
        }
    }

    private fun finishAttempt() {
        lastAttemptDoneElapsed = AppClock.monoNs()
    }

    private fun sleepMs(ms: Long, gen: Int) {
        val end = AppClock.monoMs() + ms
        pauseTotalMs = ms
        pauseEndsAt = end
        scanPhase = ScanPhase.PAUSING
        val seen = atApKick
        try {
            synchronized(sleepLock) {
                while (running && generation == gen && !walkPaused && AppClock.monoMs() < end) {
                    if (atApKick != seen && !joinHeld) return
                    val remain = end - AppClock.monoMs()
                    if (remain <= 0L) break
                    try {
                        AppClock.wait(sleepLock, remain)
                    } catch (_: InterruptedException) {
                    }
                }
            }
        } finally {
            if (scanPhase == ScanPhase.PAUSING) scanPhase = ScanPhase.IDLE
        }
    }

    private fun armAtApScan() {
        synchronized(sleepLock) {
            atApKick += 1
            sleepLock.notifyAll()
        }
    }

    data class AtApAsk(val kind: String, val index: Int = 0)

    /**
     * Fresh scan, rank, optional confirm, and a join only when the beacon has no name.
     * Position lines keep being written. The live map does not rebuild the trail until this returns.
     */
    fun runAtAp(label: String?, ask: (String, List<Pair<Int, String>>) -> AtApAsk): String {
        if (!running || recorder.openRunId == null) return "idle"
        val info = recorder.runInfo
        val pause = info?.pauseMs ?: WalkConstants.PAUSE_MS
        val scanTimeout = info?.scanTimeoutMs ?: WalkConstants.SCAN_TIMEOUT_MS
        val rttTimeout = info?.rttTimeoutMs ?: WalkConstants.RTT_TIMEOUT_MS
        val confirmOn = info?.atApConfirm ?: true
        val filter = info?.atApSsidFilter ?: true
        val bands = atApBandSet(info?.atApBands)
        val rttLimit = info?.rttAtApM ?: WalkConstants.RTT_AT_AP_M
        val moveLimit = info?.atApMoveM ?: WalkConstants.AT_AP_MOVE_M
        val listenOn = info?.lldpListen ?: true
        val lldpTimeout = info?.lldpTimeoutMs ?: WalkConstants.LLDP_TIMEOUT_MS
        val startSnap = recorder.frozenSnapshot(snapshot())
        recorder.suppressTrail = true
        recorder.blePauseSnap = startSnap
        try {
            val prev = recorder.newestScan()
            val press = AppClock.monoMs()
            val prevAge = if (prev == null) null else (press - prev.elapsedMs).coerceAtLeast(0L)
            val seqAtPress = prev?.seq
            armAtApScan()
            val arrived = waitForScan(seqAtPress, scanTimeout)
            val pick = pickAtApScan(
                completedDuringWait = arrived != null,
                completedSeq = arrived?.seq,
                previousSeq = prev?.seq,
                previousAgeMs = prevAge,
                pauseMs = pause,
                scanTimeoutMs = scanTimeout,
            ) ?: return "none"
            awaitRanging(pick.seq, rttTimeout)
            val obs = recorder.scanRecord(pick.seq)?.obs ?: arrived?.obs ?: prev?.obs ?: emptyList()
            val venue = recorder.venueForLevel(recorder.levelId ?: "").ssids
            val ranked = rankAtAp(obs, ranging.successMeters(pick.seq), venue, filter, bands, rttLimit)
            if (ranked.isEmpty()) return "none"
            var index = 0
            var resolved = resolveCandidate(ranked[index], listenOn, lldpTimeout)
            if (confirmOn) {
                while (running) {
                    val others = ranked.indices.filter { it != index }.map { it to foundDetail(ranked[it]) }
                    val answer = ask(foundDetail(ranked[index]), others)
                    if (answer.kind == "leave" || !running) return "left"
                    if (answer.kind == "confirm") break
                    releaseApJoin()
                    if (answer.index !in ranked.indices) return "left"
                    index = answer.index
                    resolved = resolveCandidate(ranked[index], listenOn, lldpTimeout)
                }
            }
            if (!running) return "left"
            val choice = atApChoice(confirmOn, index, left = false) ?: return "left"
            val chosen = ranked[choice.index]
            val end = recorder.frozenSnapshot(snapshot())
            writeSeq {
                recorder.addMark(
                    clocks(),
                    label,
                    end,
                    chosen.bssid,
                    scanSeq = pick.seq,
                    scanAgeMs = pick.ageMs,
                    proposedBssid = ranked.first().bssid,
                    chosenBssid = chosen.bssid,
                    rank = atApRankKey(ranked.first(), rttLimit),
                    markOverride = choice.markOverride,
                    identityMethod = resolved.method,
                    moved = atApMoved(startSnap, end, moveLimit),
                    bssidMismatch = resolved.mismatch,
                    outcome = resolved.outcome,
                    candidates = ranked,
                    posStart = startSnap,
                    rdns = resolved.rdns,
                    rdnsOutcome = resolved.rdnsOutcome,
                    rdnsReason = resolved.rdnsReason,
                )
            }
            return "wrote"
        } finally {
            releaseApJoin()
            recorder.suppressTrail = false
            recorder.blePauseSnap = null
        }
    }

    private data class Resolved(
        val method: String,
        val outcome: String?,
        val mismatch: Boolean?,
        val rdns: String? = null,
        val rdnsOutcome: String? = null,
        val rdnsReason: String? = null,
    )

    private fun resolveCandidate(candidate: AtApCandidate, listenOn: Boolean, timeoutMs: Long): Resolved {
        val assoc = try {
            sampleAssociation(context)
        } catch (_: Throwable) {
            Association(associated = false)
        }
        val up = synchronized(lldpLock) { lldpProcess != null }
        val plan = atApListen(candidate, listenOn, assoc.bssid, up, Build.VERSION.SDK_INT >= 29)
        if (!candidate.apName.isNullOrBlank()) {
            return Resolved(atApIdentity(candidate.apName, false), atApLldpOutcome(plan, false), null)
        }
        var joined = false
        var joinFailed = false
        var joinedListen: JoinedDhcp? = null
        if (plan == AtApListen.JOIN) {
            val target = atApJoinTarget(candidate, assoc.bssid)
            if (target != null) {
                joinedListen = beginJoinedDhcp(context)
                joinHeld = true
                joined = try {
                    requestOpenJoin(target.ssid, target.bssid, target.owe, 0)
                } catch (_: Throwable) {
                    false
                }
                if (!joined) {
                    joinHeld = false
                    joinFailed = true
                    joinedListen.cancel()
                    joinedListen = null
                }
            }
        }
        val frame = if (!joinFailed && (plan == AtApListen.JOIN || plan == AtApListen.WAIT_EXISTING)) {
            waitLldp(timeoutMs)
        } else {
            null
        }
        val mismatch = if (frame != null) {
            val pinned = try {
                pinnedListen()
            } catch (_: Throwable) {
                null
            }
            val associationBssid = if (pinned != null) {
                null
            } else {
                val now = try {
                    sampleAssociation(context)
                } catch (_: Throwable) {
                    assoc
                }
                now.bssid
            }
            val compared = lldpComparedBssid(pinned != null, pinned?.bssid, associationBssid, frame.markBssid)
            bssidMismatch(candidate.bssid, compared, frame.lldpPort, true)
        } else {
            null
        }
        if (joined) recordJoinedNames(joinedListen)
        val lldpOutcome = if (joinFailed) "not_available" else atApLldpOutcome(plan, frame != null)
        if (!apReverseApplies(candidate.apName, frame != null)) {
            return Resolved(atApIdentity(candidate.apName, frame != null), lldpOutcome, mismatch)
        }
        val now = try {
            sampleAssociation(context)
        } catch (_: Throwable) {
            assoc
        }
        val facts = apReverseOn(now, candidate.bssid)
        return Resolved(
            atApIdentity(null, false, facts.name),
            lldpOutcome,
            mismatch,
            rdns = facts.name,
            rdnsOutcome = facts.outcome,
            rdnsReason = facts.reason,
        )
    }

    /** After beacon and LLDP missed. Does not start a join. */
    private fun apReverseOn(association: Association, bssid: String): RdnsFacts {
        if (!association.associated) return RdnsFacts(outcome = "not_available")
        val own = ownIpv4(association.addresses.orEmpty())
        val ipv4 = try {
            seenApIpv4(context, bssid, own)
        } catch (_: Throwable) {
            null
        }
        if (ipv4 == null) return RdnsFacts(outcome = "not_available")
        return try {
            apReverseFacts(context, association, ipv4)
        } catch (_: Throwable) {
            RdnsFacts(outcome = "not_available")
        }
    }

    /** After an at-AP join that was already going to happen. The listen was started before the join. */
    private fun recordJoinedNames(listen: JoinedDhcp?) {
        val runAtLookup = recorder.openRunId ?: return
        val now = try {
            sampleAssociation(context)
        } catch (_: Throwable) {
            Association(associated = false)
        }
        val named = try {
            val withPtr = attachLinkNames(context, now)
            val dhcp = listen?.await() ?: DhcpFacts(outcome = "not_available", unavailable = true)
            withPtr.copy(
                dhcpOutcome = dhcp.outcome,
                dhcp = dhcp.entries.takeIf { it.isNotEmpty() },
                dhcpHostname = dhcp.hostname,
                dhcpHostnameUnavailable = dhcp.unavailable,
            )
        } catch (_: Throwable) {
            now.copy(ptrOutcome = "not_available", dhcpOutcome = "not_available", dhcpHostnameUnavailable = true)
        }
        if (recorder.openRunId != runAtLookup) return
        writeLine { recorder.addAssociation(clocks(), named) }
        lastAssociation = named.linkFacts()
    }

    private fun waitForScan(seqAtPress: Int?, timeoutMs: Long): HeldScan? {
        val end = AppClock.monoMs() + timeoutMs
        while (running && AppClock.monoMs() < end) {
            val newest = recorder.newestScan()
            if (newest != null && (seqAtPress == null || newest.seq > seqAtPress)) return newest
            val remain = end - AppClock.monoMs()
            if (remain <= 0L) break
            synchronized(sleepLock) {
                try {
                    AppClock.wait(sleepLock, remain.coerceAtMost(200L))
                } catch (_: InterruptedException) {
                }
            }
        }
        return null
    }

    private fun awaitBleWindow(gen: Int) {
        if (!bleRecord) return
        val seen = bleEpoch
        val end = AppClock.monoMs() + bleWindowMs
        while (running && generation == gen && bleEpoch == seen && AppClock.monoMs() < end) {
            try {
                AppClock.sleep(20)
            } catch (_: InterruptedException) {
                return
            }
        }
    }

    /** RTT waits for its timeout. UWB waits for each armed peer or the UWB timeout. */
    private fun awaitProbes(gen: Int, seq: Int, waitRtt: Boolean, waitUwb: Boolean) {
        val rttEnd = AppClock.monoMs() + if (waitRtt) rttWaitMs else 0L
        val uwbEnd = AppClock.monoMs() + if (waitUwb) uwbTimeoutMs else 0L
        while (running && generation == gen) {
            val now = AppClock.monoMs()
            val rttDone = !waitRtt || now >= rttEnd || (lastSubmittedSeq >= seq && !ranging.busy(seq))
            val uwbDone = !waitUwb || now >= uwbEnd || !recorder.uwbWaiting()
            if (rttDone && uwbDone) break
            try {
                AppClock.sleep(50)
            } catch (_: InterruptedException) {
                break
            }
        }
        recorder.guardWrite { recorder.sealUwbCycle() }
    }

    private fun awaitRanging(seq: Int, timeoutMs: Long) {
        val end = AppClock.monoMs() + timeoutMs
        while (running && AppClock.monoMs() < end) {
            if (lastSubmittedSeq >= seq && !ranging.busy(seq)) return
            try {
                AppClock.sleep(50)
            } catch (_: InterruptedException) {
                return
            }
        }
    }

    private fun waitLldp(timeoutMs: Long): RecordedLine? {
        if (!running) return null
        return recorder.awaitNextLldp(timeoutMs)
    }

    private fun writeLine(block: () -> Int): Boolean = writeSeq(block) != null

    /** The file is full. End the walk. Stopping the sources leaves the run open. */
    private fun fileFilled() {
        recorder.noteWalkFull()
        AppClock.post(main) {
            val app = context.applicationContext as? WifiMapperApp
            if (app != null) app.endRecording() else {
                stop()
                try {
                    recorder.close()
                } catch (_: Throwable) {
                }
            }
        }
    }

    /** An encode or full-file failure stays on the walk. It does not leave the callback. */
    private fun guardSensor(block: () -> Unit): Boolean {
        if (recorder.openRunId == null) return false
        return recorder.guardWrite(block)
    }

    private fun writeSeq(block: () -> Int): Int? {
        var seq = 0
        if (!guardSensor { seq = block() }) return null
        onLine?.let { AppClock.post(main, it) }
        return seq
    }

    private class Captured(val pending: List<PendingAp>, val pairs: List<Pair<String, Long>>, val dropped: Int)

    /** Read [WifiManager.scanResults] now. A timestamp outside the scan window is counted and not stored. */
    private fun captureArrived(windowStartUs: Long): Captured {
        if (wifi == null || !granted(context, Manifest.permission.ACCESS_FINE_LOCATION)) {
            return Captured(emptyList(), emptyList(), 0)
        }
        val results = try {
            wifi.scanResults
        } catch (_: SecurityException) {
            return Captured(emptyList(), emptyList(), 0)
        }
        val arrivalUs = AppClock.monoNs() / 1_000L
        val pending = ArrayList<PendingAp>()
        var dropped = 0
        for (result in results) {
            if (!freshScanTimestamp(result.timestamp, windowStartUs, arrivalUs)) {
                dropped += 1
                continue
            }
            val row = toPending(result) ?: continue
            pending += row
        }
        return Captured(pending, pending.map { it.obs.bssid to it.obs.heardUs }, dropped)
    }

    private fun rttHardware(): Boolean {
        if (Build.VERSION.SDK_INT < 28 || rtt == null) return false
        if (!granted(context, Manifest.permission.ACCESS_FINE_LOCATION)) return false
        if (Build.VERSION.SDK_INT >= 33 && !granted(context, Manifest.permission.NEARBY_WIFI_DEVICES)) return false
        return try {
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_RTT)
        } catch (_: Throwable) {
            false
        }
    }

    private var rttStateRegistered = false
    private val rttStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent?.action != WifiRttManager.ACTION_WIFI_RTT_STATE_CHANGED) return
            val available = try {
                (rtt as? WifiRttManager)?.isAvailable == true
            } catch (_: Throwable) {
                false
            }
            if (available) ranging.resume()
        }
    }

    private fun registerRttState() {
        if (Build.VERSION.SDK_INT < 28 || rtt == null || rttStateRegistered) return
        val filter = IntentFilter(WifiRttManager.ACTION_WIFI_RTT_STATE_CHANGED)
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(rttStateReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                context.registerReceiver(rttStateReceiver, filter)
            }
            rttStateRegistered = true
        } catch (_: Throwable) {
        }
    }

    private fun unregisterRttState() {
        if (!rttStateRegistered) return
        rttStateRegistered = false
        try {
            context.unregisterReceiver(rttStateReceiver)
        } catch (_: Throwable) {
        }
    }

    private fun requestedFix(item: PendingAp, status: String): RttFix {
        val mc = item.obs.let { item.responder != null && it.rtt == null }
        return RttFix(status = status, mc = supports(item, mc = true), az = supports(item, mc = false))
    }

    private fun supports(item: PendingAp, mc: Boolean): Boolean? {
        val config = item.responder ?: return null
        return try {
            if (mc) {
                val method = config.javaClass.getMethod("is80211mcSupported")
                method.invoke(config) as? Boolean
            } else if (Build.VERSION.SDK_INT >= 35) {
                val method = config.javaClass.getMethod("is80211azNtbSupported")
                method.invoke(config) as? Boolean
            } else {
                false
            }
        } catch (_: Throwable) {
            if (mc) true else false
        }
    }

    private fun rttFix(item: PendingAp, result: RangingResult): RttFix {
        val status = when (result.status) {
            RangingResult.STATUS_SUCCESS -> "success"
            RangingResult.STATUS_FAIL -> "fail"
            RangingResult.STATUS_RESPONDER_DOES_NOT_SUPPORT_IEEE80211MC -> "no_11mc"
            else -> "status_${result.status}"
        }
        if (result.status != RangingResult.STATUS_SUCCESS) {
            return RttFix(status = status, mc = supports(item, mc = true), az = supports(item, mc = false))
        }
        val successes = result.numSuccessfulMeasurements
        val location = try {
            result.unverifiedResponderLocation
        } catch (_: Throwable) {
            null
        }
        val altitude = location?.let {
            if (it.altitudeType == android.net.wifi.rtt.ResponderLocation.ALTITUDE_METERS) it.altitude else null
        }
        return RttFix(
            status = status,
            distanceM = result.distanceMm / 1000.0,
            distanceStddevM = if (successes >= 2) result.distanceStdDevMm / 1000.0 else null,
            attempts = result.numAttemptedMeasurements,
            successes = successes,
            mc = try {
                result.is80211mcMeasurement
            } catch (_: Throwable) {
                supports(item, mc = true)
            },
            az = try {
                if (Build.VERSION.SDK_INT >= 35) result.is80211azNtbMeasurement else false
            } catch (_: Throwable) {
                supports(item, mc = false)
            },
            latitude = location?.latitude,
            longitude = location?.longitude,
            altitudeM = altitude,
        )
    }

    private fun publishSteps() {
        if (!QaBridge.qa && !stepsPermissionGranted(context)) return
        val raw = lastRaw ?: return
        val heading = lastHeading
        val flags = when {
            heading != null && !lastHeadingIsTrue -> STEP_FLAG_MAGNETIC
            heading == null && lastDeclinationDeg == null -> STEP_FLAG_MAGNETIC
            else -> 0
        }
        val sample = recorder.noteSteps(raw, heading, flags) ?: return
        val changed = sample.raw != lastStepRaw
        steps = sample
        stepsElapsed = AppClock.monoNs()
        lastStepRaw = sample.raw
        if (changed) writePositionNow()
    }

    private fun startSensors() {
        val sm = sensors ?: return
        sm.getDefaultSensor(Sensor.TYPE_PRESSURE)?.let {
            sm.registerListener(sensorListener, it, SensorManager.SENSOR_DELAY_NORMAL)
        }
        sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let {
            sm.registerListener(sensorListener, it, SensorManager.SENSOR_DELAY_GAME)
        }
        sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE)?.let {
            sm.registerListener(sensorListener, it, SensorManager.SENSOR_DELAY_GAME)
        }
        sm.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)?.let {
            sm.registerListener(sensorListener, it, SensorManager.SENSOR_DELAY_NORMAL)
        }
        registerRotation(sm)
        if (stepsOn) registerSteps(sm)
    }

    private fun registerRotation(sm: SensorManager) {
        sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)?.let {
            sm.registerListener(sensorListener, it, SensorManager.SENSOR_DELAY_NORMAL)
        }
    }

    private fun registerSteps(sm: SensorManager) {
        if (!stepsPermissionGranted(context)) return
        sm.getDefaultSensor(Sensor.TYPE_STEP_COUNTER)?.let {
            sm.registerListener(sensorListener, it, SensorManager.SENSOR_DELAY_NORMAL)
        }
    }

    private fun unregisterSteps(sm: SensorManager) {
        sm.getDefaultSensor(Sensor.TYPE_STEP_COUNTER)?.let { sm.unregisterListener(sensorListener, it) }
    }

    private fun startLocation() {
        val lm = location ?: return
        if (!granted(context, Manifest.permission.ACCESS_FINE_LOCATION)) return
        if (gpsOn) {
            request(lm, LocationManager.GPS_PROVIDER)
            if (gps == null) {
                val known = lastKnown(lm, LocationManager.GPS_PROVIDER)
                if (known != null && sourceSampleFresh(true, known.elapsedRealtimeNanos, AppClock.monoNs())) {
                    val fix = fixOf(known)
                    gps = fix
                    gpsElapsed = known.elapsedRealtimeNanos
                    if (running) writeGpsFix(fix)
                }
            }
        }
        requestNetwork()
    }

    /** Fine location denied writes no network request. The GPS box does not gate this. Fused is never requested. */
    private fun requestNetwork() {
        val lm = location ?: return
        if (!granted(context, Manifest.permission.ACCESS_FINE_LOCATION)) return
        request(lm, LocationManager.NETWORK_PROVIDER)
    }

    private fun request(lm: LocationManager, provider: String) {
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                lm.requestLocationUpdates(provider, 0L, 0f, callbacks, locationListener)
            } else {
                lm.requestLocationUpdates(provider, 0L, 0f, locationListener, Looper.getMainLooper())
            }
        } catch (_: Throwable) {
        }
    }

    private var gnssMeasurements: Any? = null
    private var gnssStatus: Any? = null
    private var skyBySat = mapOf<Pair<String, Int>, SkyAngle>()
    private val gnssGate = GnssSecondGate()
    @Volatile private var gnssMeasurementsOn: Boolean? = null
    @Volatile private var gnssStatusSeen = false
    private val correctionLock = Any()
    private var storedRtcm: ByteArray? = null
    private var storedReceivedMs: Long = 0L
    @Volatile private var ntripIntervalMs: Long = WalkConstants.NTRIP_INTERVAL_MS
    private var ntripThread: Thread? = null
    private val ntripLock = Any()
    private var ntripSocket: Socket? = null
    @Volatile private var latestEpoch: GnssFix? = null

    private fun providerOn(): Boolean = try {
        location?.isProviderEnabled(LocationManager.GPS_PROVIDER) == true
    } catch (_: Throwable) {
        false
    }

    /**
     * WAAS from the latest status callback. Svid 131, 133, or 135. Not reported is a chip limit.
     * GPS off includes the collection switch and a disabled GPS provider.
     */
    internal fun waasState(): WaasState {
        val fine = granted(context, Manifest.permission.ACCESS_FINE_LOCATION)
        val provOn = providerOn()
        val sbas = HashMap<Int, Boolean>()
        if (gnssStatusSeen) {
            for ((key, angle) in skyBySat) {
                if (key.first != "sbas") continue
                sbas[key.second] = angle.used
            }
        }
        val statusSeen = gnssStatusSeen || gps != null || gnss != null
        return waasStateOf(fine, gpsOn && provOn, statusSeen, sbas)
    }

    /** True when the measurement callback is registered. A refusal is false and writes no gnss lines. */
    fun ensureGnss(): Boolean {
        if (Build.VERSION.SDK_INT < 24) {
            gnssMeasurementsOn = false
            return false
        }
        gnssMeasurementsOn?.let { return it }
        return registerGnss()
    }

    private fun registerGnss(): Boolean {
        if (Build.VERSION.SDK_INT < 24) {
            gnssMeasurementsOn = false
            return false
        }
        val lm = location
        if (lm == null || !granted(context, Manifest.permission.ACCESS_FINE_LOCATION)) {
            gnssMeasurementsOn = false
            return false
        }
        if (gnssStatus == null) {
            val status = object : GnssStatus.Callback() {
                override fun onSatelliteStatusChanged(status: GnssStatus) {
                    val map = linkedMapOf<Pair<String, Int>, SkyAngle>()
                    for (i in 0 until status.satelliteCount) {
                        val name = constellationName(status.getConstellationType(i)) ?: continue
                        map[name to status.getSvid(i)] = SkyAngle(
                            status.usedInFix(i),
                            status.getAzimuthDegrees(i).toDouble(),
                            status.getElevationDegrees(i).toDouble(),
                        )
                    }
                    skyBySat = map
                    gnssStatusSeen = true
                }
            }
            gnssStatus = status
            try {
                if (Build.VERSION.SDK_INT >= 30) {
                    lm.registerGnssStatusCallback(callbacks, status)
                } else {
                    lm.registerGnssStatusCallback(status)
                }
            } catch (_: Throwable) {
                gnssStatus = null
            }
        }
        if (gnssMeasurements != null) {
            gnssMeasurementsOn = true
            return true
        }
        val measurements = object : GnssMeasurementsEvent.Callback() {
            override fun onGnssMeasurementsReceived(event: GnssMeasurementsEvent) {
                val fix = gnssOf(event) ?: return
                noteGnss(fix)
            }
        }
        val registered = try {
            if (gnssFullTracking(Build.VERSION.SDK_INT)) {
                val request = GnssMeasurementRequest.Builder().setFullTracking(true).build()
                lm.registerGnssMeasurementsCallback(request, callbacks, measurements)
            } else if (Build.VERSION.SDK_INT >= 30) {
                lm.registerGnssMeasurementsCallback(callbacks, measurements)
            } else {
                lm.registerGnssMeasurementsCallback(measurements)
            }
        } catch (_: Throwable) {
            false
        }
        if (!registered) {
            gnssMeasurements = null
            gnssMeasurementsOn = false
            return false
        }
        gnssMeasurements = measurements
        gnssMeasurementsOn = true
        return true
    }

    private fun noteGnss(fix: GnssFix) {
        gnss = fix
        latestEpoch = fix
        if (!running || gnssMeasurementsOn != true) return
        val now = clocks()
        val emitted = gnssGate.offer(fix, now.utcMs)
        if (emitted != null) writeGnss(emitted)
    }

    private fun publishDueGnss() {
        if (!running || gnssMeasurementsOn != true) return
        val emitted = gnssGate.due(clocks().utcMs) ?: return
        writeGnss(emitted)
    }

    private fun flushGnss() {
        if (gnssMeasurementsOn != true) return
        val emitted = gnssGate.flush() ?: return
        writeGnss(emitted)
    }

    private fun writeGnss(fix: GnssFix) {
        val now = clocks()
        if (!guardSensor { recorder.addGnss(now, fix) }) return
        onLine?.let { AppClock.post(main, it) }
        writeDifferential(fix, now)
    }

    private var lastDiffSolvedAt: Long = 0L

    private fun writeDifferential(epoch: GnssFix, now: Clocks) {
        val (rtcm, receivedMs) = synchronized(correctionLock) {
            val stored = storedRtcm ?: return
            stored to storedReceivedMs
        }
        val age = now.utcMs - receivedMs
        val fix = solveCodeDifferential(rtcm, epoch, gps, age, ntripIntervalMs) ?: return
        synchronized(correctionLock) {
            lastDiffSolvedAt = now.utcMs
        }
        val previous = differentialFix
        differentialFix = fix
        if (!guardSensor { recorder.addDifferential(now, fix, trailSnapshot()) }) {
            differentialFix = previous
            return
        }
        onLine?.let { AppClock.post(main, it) }
    }

    fun correctionBadge(): String? {
        val cfg = WalkSettings.ntrip(context)
        if (cfg.mount.isBlank()) return null
        val (receivedMs, solvedAt) = synchronized(correctionLock) {
            storedReceivedMs to lastDiffSolvedAt
        }
        if (receivedMs <= 0L || solvedAt <= 0L) return null
        val age = clocks().utcMs - receivedMs
        return correctionBadge(cfg.mount, cfg.host, cfg.port, age, ntripIntervalMs, hasSolve = true)
    }

    private fun rememberCorrection(rtcm: ByteArray, receivedMs: Long) {
        if (com.davidlang.walkformat.Engine.rtcmHasBase(rtcm) != 1) return
        synchronized(correctionLock) {
            storedRtcm = rtcm
            storedReceivedMs = receivedMs
        }
    }

    private fun startNtrip() {
        val cfg = WalkSettings.ntrip(context)
        ntripIntervalMs = ntripStartWait(cfg.intervalMs, cfg.minIntervalMs)
        val thread = Thread({ ntripLoop() }, "ntrip")
        ntripThread = thread
        thread.start()
    }

    private fun ntripLoop() {
        var cfg = WalkSettings.ntrip(context)
        var scheduleIntervalMs = cfg.intervalMs
        var scheduleMinMs = cfg.minIntervalMs
        var schedule = NtripSchedule(scheduleIntervalMs, scheduleMinMs)
        val choice = NtripGgaChoice()
        var choiceKey = ""
        ntripIntervalMs = schedule.waitMs
        while (running) {
            if (!networkUp()) {
                if (!waitMs(WalkConstants.NTRIP_OFFLINE_POLL_MS)) return
                continue
            }
            val fix = gps
            if (fix == null || !fix.lat.isFinite() || !fix.lon.isFinite()) {
                if (!waitMs(5_000L)) return
                continue
            }
            ensureNtripMount(context, fix.lat, fix.lon)
            if (!running) return
            cfg = WalkSettings.ntrip(context)
            if (cfg.intervalMs != scheduleIntervalMs || cfg.minIntervalMs != scheduleMinMs) {
                scheduleIntervalMs = cfg.intervalMs
                scheduleMinMs = cfg.minIntervalMs
                schedule = NtripSchedule(scheduleIntervalMs, scheduleMinMs)
                ntripIntervalMs = schedule.waitMs
            }
            if (cfg.host.isBlank() || cfg.mount.isBlank()) {
                val wait = cfg.minIntervalMs.coerceAtLeast(WalkConstants.NTRIP_MIN_INTERVAL_MS)
                if (!waitMs(wait)) return
                continue
            }
            val key = cfg.host + ":" + cfg.port + "/" + cfg.mount
            if (key != choiceKey) {
                choice.reset()
                choiceKey = key
            }
            val sendPosition = WalkSettings.sendApproximatePosition(context)
            val rounded = if (sendPosition) ntripGga(gps) else null
            ntripNeedsPosition = !sendPosition && choice.known && choice.send == true
            if (!choice.known) {
                val table = fetchNtripSourcetable(cfg.host, cfg.port, cfg.username, cfg.password) { socket ->
                    synchronized(ntripLock) { ntripSocket = socket }
                }
                synchronized(ntripLock) { ntripSocket = null }
                if (!running) return
                choice.noteSourcetable(if (table.error == null) table.body else null, cfg.mount)
            }
            if (!running) return
            if (!choice.known) {
                val probe = fetchNtripBound(cfg, null)
                if (!running) return
                if (probe.error != null) {
                    takeNtrip(probe, "none", schedule)
                } else if (ntripSawFrame(probe.messages)) {
                    choice.noteProbe(refused = false, sawFrame = true, sentGga = false)
                    takeNtrip(probe, "none", schedule)
                } else if (rounded != null) {
                    val retry = fetchNtripBound(cfg, rounded)
                    if (!running) return
                    if (retry.error == null) {
                        choice.noteProbe(refused = false, sawFrame = ntripSawFrame(retry.messages), sentGga = true)
                    }
                    takeNtrip(retry, "rounded", schedule)
                } else {
                    if (!sendPosition) ntripNeedsPosition = true
                    takeNtrip(probe, "none", schedule)
                }
            } else {
                if (choice.send == true && !sendPosition) ntripNeedsPosition = true
                val sentence = if (choice.send == true) rounded else null
                val fetch = fetchNtripBound(cfg, sentence)
                if (!running) return
                val gga = if (sentence.isNullOrBlank()) "none" else "rounded"
                takeNtrip(fetch, gga, schedule)
            }
            if (!waitMs(schedule.waitMs)) return
        }
    }

    private fun fetchNtripBound(cfg: NtripConfig, gga: String?): NtripFetch {
        val fetch = fetchNtripSet(cfg.host, cfg.port, cfg.mount, cfg.username, cfg.password, gga) { socket ->
            synchronized(ntripLock) { ntripSocket = socket }
        }
        synchronized(ntripLock) { ntripSocket = null }
        return fetch
    }

    private fun takeNtrip(fetch: NtripFetch, gga: String, schedule: NtripSchedule) {
        val now = AppClock.wallMs()
        val leap = gpsUtcOffsetS
        val error = fetch.error
        if (error != null) {
            writeRtcm(now, null, null, error, gga)
            ntripIntervalMs = schedule.onError()
            return
        }
        for (message in fetch.messages) {
            val hex = hexBytes(message)
            writeRtcm(now, rtcmStoredAgeMs(message, now, leap), hex, null, gga)
        }
        ntripIntervalMs = schedule.onSet(ntripContent(fetch.messages, schedule.ephemeris))
        val rtcm = ByteArray(fetch.messages.sumOf { it.size })
        var at = 0
        for (message in fetch.messages) {
            message.copyInto(rtcm, at)
            at += message.size
        }
        rememberCorrection(rtcm, now)
        val epoch = latestEpoch
        if (epoch != null) writeDifferential(epoch, clocks())
    }

    private fun writeRtcm(receivedMs: Long, ageMs: Long?, payloadHex: String?, error: String?, gga: String) {
        if (!guardSensor { recorder.addRtcm(clocks(), receivedMs, ageMs, payloadHex, error, gga) }) return
        onLine?.let { AppClock.post(main, it) }
    }

    private fun networkUp(): Boolean {
        val cm = connectivity ?: return false
        return try {
            cm.allNetworks.isNotEmpty()
        } catch (_: Throwable) {
            false
        }
    }

    private fun waitMs(ms: Long): Boolean {
        val end = AppClock.monoMs() + ms
        synchronized(sleepLock) {
            while (running) {
                val left = end - AppClock.monoMs()
                if (left <= 0L) return true
                try {
                    AppClock.wait(sleepLock, left)
                } catch (_: InterruptedException) {
                    if (!running) return false
                }
            }
        }
        return false
    }

    private fun stopNtrip() {
        synchronized(ntripLock) {
            try {
                ntripSocket?.close()
            } catch (_: Throwable) {
            }
            ntripSocket = null
        }
        ntripThread?.interrupt()
        ntripThread = null
    }

    private fun stopGnss() {
        if (Build.VERSION.SDK_INT < 24) return
        val lm = location ?: return
        (gnssStatus as? GnssStatus.Callback)?.let {
            try {
                lm.unregisterGnssStatusCallback(it)
            } catch (_: Throwable) {
            }
        }
        (gnssMeasurements as? GnssMeasurementsEvent.Callback)?.let {
            try {
                lm.unregisterGnssMeasurementsCallback(it)
            } catch (_: Throwable) {
            }
        }
        gnssStatus = null
        gnssMeasurements = null
        gnssMeasurementsOn = null
    }

    private data class SkyAngle(val used: Boolean, val azimuthDeg: Double, val elevationDeg: Double)

    private fun gnssOf(event: GnssMeasurementsEvent): GnssFix? {
        val clock = event.clock
        if (!clock.hasFullBiasNanos()) return null
        if (clock.hasLeapSecond()) gpsUtcOffsetS = clock.leapSecond
        val bias = if (clock.hasBiasNanos()) clock.biasNanos else 0.0
        val grouped = linkedMapOf<String, MutableList<GnssSat>>()
        for (m in event.measurements) {
            val name = constellationName(m.constellationType) ?: continue
            val pseudo = GnssMath.pseudorangeMeters(
                timeNanos = clock.timeNanos,
                fullBiasNanos = clock.fullBiasNanos,
                biasNanos = bias,
                timeOffsetNanos = m.timeOffsetNanos,
                receivedSvTimeNanos = m.receivedSvTimeNanos,
                constellation = name,
            )
            val sky = skyBySat[name to m.svid]
            val adrOk = (m.accumulatedDeltaRangeState and GnssMeasurement.ADR_STATE_VALID) != 0
            val sat = GnssSat(
                svid = m.svid,
                signalDbhz = m.cn0DbHz,
                pseudorangeM = pseudo,
                pseudorangeRateMps = m.pseudorangeRateMetersPerSecond,
                receivedSvTimeNs = m.receivedSvTimeNanos,
                receivedSvTimeUncertaintyNs = m.receivedSvTimeUncertaintyNanos,
                state = m.state,
                timeOffsetNs = m.timeOffsetNanos,
                used = sky?.used,
                adrM = if (adrOk) m.accumulatedDeltaRangeMeters else null,
                adrUncertaintyM = if (adrOk) m.accumulatedDeltaRangeUncertaintyMeters else null,
                carrierHz = if (Build.VERSION.SDK_INT >= 26 && m.hasCarrierFrequencyHz()) m.carrierFrequencyHz.toDouble() else null,
                azimuthDeg = sky?.azimuthDeg,
                elevationDeg = sky?.elevationDeg,
            )
            grouped.getOrPut(name) { mutableListOf() }.add(sat)
        }
        if (grouped.isEmpty()) return null
        return GnssFix(
            timeNanos = clock.timeNanos,
            fullBiasNanos = clock.fullBiasNanos,
            biasNanos = if (clock.hasBiasNanos()) clock.biasNanos else null,
            byConstellation = grouped,
        )
    }

    private fun startBle() {
        if (!running || !bleScanWanted(bleRecord, bleAllow)) return
        if (Build.VERSION.SDK_INT >= 31 && !granted(context, Manifest.permission.BLUETOOTH_SCAN)) return
        if (!granted(context, Manifest.permission.ACCESS_FINE_LOCATION) && Build.VERSION.SDK_INT <= 30) return
        val adapter = try {
            val manager = context.getSystemService(android.bluetooth.BluetoothManager::class.java)
            manager?.adapter
        } catch (_: Throwable) {
            null
        } ?: return
        val le = try {
            adapter.bluetoothLeScanner
        } catch (_: SecurityException) {
            null
        } ?: return
        scanner = le
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: BleScanResult) {
                val sighting = try {
                    sightingOf(result)
                } catch (_: Throwable) {
                    null
                } ?: return
                enqueueBle(BleEvent.Ad(sighting))
            }

            override fun onScanFailed(errorCode: Int) {
                enqueueBle(BleEvent.Failed(errorCode))
            }
        }
        bleCallback = callback
        val builder = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
        val sdkFull = if (Build.VERSION.SDK_INT >= 36) Build.VERSION.SDK_INT_FULL else 0
        if (bleScanPassive(Build.VERSION.SDK_INT, sdkFull)) {
            try {
                val method = ScanSettings.Builder::class.java.getMethod("setScanType", Integer.TYPE)
                method.invoke(builder, 1)
            } catch (_: Throwable) {
            }
        }
        if (Build.VERSION.SDK_INT >= 26 && bleExtended == true) builder.setLegacy(false)
        val settings = builder.build()
        val filters = scanFilters()
        if (filters.isNullOrEmpty()) {
            bleCallback = null
            return
        }
        try {
            le.startScan(filters, settings, callback)
        } catch (_: Throwable) {
            try {
                le.stopScan(callback)
            } catch (_: Throwable) {
            }
            bleCallback = null
            enqueueBle(BleEvent.StartFailed)
            return
        }
        AppClock.removeCallbacks(main, bleRestart)
        AppClock.postDelayed(main, bleRestart, WalkConstants.BLE_SCAN_RESTART_MS)
    }

    private fun scanFilters(): List<ScanFilter>? {
        val allow = bleAllow
        if (allow.isEmpty()) return null
        val filters = ArrayList<ScanFilter>(allow.size)
        for (mac in allow) {
            filters += ScanFilter.Builder().setDeviceAddress(mac.uppercase()).build()
        }
        return filters
    }

    private fun sightingOf(result: BleScanResult): BleSighting? {
        val address = try {
            result.device?.address
        } catch (_: Throwable) {
            null
        } ?: return null
        if (!keptBleAddress(address, bleAllow)) return null
        val payload = try {
            result.scanRecord?.bytes
        } catch (_: Throwable) {
            null
        } ?: ByteArray(0)
        val parsed = parseBleAdvertisement(address, result.rssi, payload)
        val enqueuedUs = AppClock.monoNs() / 1000L
        val eventUs = try {
            bleMonoUs(result.timestampNanos)
        } catch (_: Throwable) {
            null
        } ?: enqueuedUs
        val api26 = Build.VERSION.SDK_INT >= 26
        return BleSighting(
            address = address,
            rssi = result.rssi,
            txPower = parsed.txPower,
            placement = parsed.placements.firstOrNull(),
            adv = hexBytes(payload),
            eventMonoUs = eventUs,
            connectable = if (api26) scanBool { result.isConnectable } else null,
            primaryPhy = if (api26) scanInt { result.primaryPhy }?.takeUnless { it == BleScanResult.PHY_UNUSED } else null,
            secondaryPhy = if (api26) scanInt { result.secondaryPhy }?.takeUnless { it == BleScanResult.PHY_UNUSED } else null,
            advertisingSid = if (api26) scanInt { result.advertisingSid }?.takeUnless { it == 0xFF } else null,
            scanTxPower = if (api26) scanInt { result.txPower }?.takeUnless { it == BleScanResult.TX_POWER_NOT_PRESENT } else null,
            periodicInterval = if (api26) scanInt { result.periodicAdvertisingInterval }?.takeUnless { it == 0 } else null,
            dataStatus = if (api26) scanInt { result.dataStatus } else null,
        )
    }

    private fun scanInt(read: () -> Int): Int? = try {
        read()
    } catch (_: Throwable) {
        null
    }

    private fun scanBool(read: () -> Boolean): Boolean? = try {
        read()
    } catch (_: Throwable) {
        null
    }

    private fun enqueueBle(event: BleEvent) {
        synchronized(bleLock) {
            if (bleClosed) {
                noteBleOffer(closed = true, queued = false, dropped = bleDropped)
                return
            }
            val queued = bleQueue.offer(event)
            noteBleOffer(closed = false, queued = queued, dropped = bleDropped)
        }
    }

    private fun ensureBleWorker() {
        if (bleWorker != null) return
        val thread = Thread(this::bleLoop, "ble-batch")
        thread.isDaemon = true
        bleWorker = thread
        thread.start()
    }

    private fun bleLoop() {
        val window = bleWindowMs.coerceAtLeast(1L)
        val carrying = ArrayList<BleSighting>()
        try {
            while (!bleStop) {
                carrying.clear()
                val started = AppClock.monoMs()
                val deadline = started + window
                var flush = false
                while (!bleStop && !flush) {
                    val remain = deadline - AppClock.monoMs()
                    if (remain <= 0L) break
                    val event = try {
                        AppClock.poll(bleQueue, remain)
                    } catch (_: InterruptedException) {
                        break
                    } ?: continue
                    flush = acceptBle(event, carrying)
                }
                if (carrying.isNotEmpty()) {
                    val batch = carrying.toList()
                    carrying.clear()
                    writeBleBatch(batch)
                }
                bleEpoch += 1
                logAndSync(AppClock.monoMs() - started)
            }
        } finally {
            if (carrying.isNotEmpty()) {
                writeBleBatch(carrying.toList())
            }
            drainBleQueue()
            recorder.syncToDisk()
        }
    }

    private fun acceptBle(event: BleEvent, ads: MutableList<BleSighting>): Boolean {
        when (event) {
            is BleEvent.Ad -> ads.add(event.sighting)
            is BleEvent.Failed -> writeSeq { recorder.addBleState(clocks(), error = event.code) }
            is BleEvent.Screen -> {
                if (bleRecord) writeSeq { recorder.addBleState(clocks(), reason = event.reason) }
            }
            is BleEvent.StartFailed -> writeSeq { recorder.addBleState(clocks(), reason = "start_failed") }
            is BleEvent.Flush -> return true
        }
        return false
    }

    private fun drainBleQueue() {
        val ads = ArrayList<BleSighting>()
        while (true) {
            val event = bleQueue.poll() ?: break
            acceptBle(event, ads)
        }
        if (ads.isNotEmpty()) writeBleBatch(ads)
    }

    private fun sealBleQueue() {
        val left = ArrayList<BleEvent>()
        synchronized(bleLock) {
            bleClosed = true
            while (true) {
                val event = bleQueue.poll() ?: break
                left.add(event)
            }
        }
        val ads = ArrayList<BleSighting>()
        for (event in left) acceptBle(event, ads)
        if (ads.isNotEmpty()) writeBleBatch(ads)
    }

    private fun writeBleBatch(ads: List<BleSighting>) {
        val pause = recorder.blePauseSnap
        val stamped = if (pause != null) ads.map { it.copy(duringPause = true) } else ads
        writeSeq { recorder.addBleBatch(clocks(), stamped, pause) ?: error("empty ble") }
    }

    private fun logAndSync(elapsedMs: Long) {
        val appended = recorder.takeAppended()
        val unflushed = recorder.unflushedLines()
        val seconds = elapsedMs.coerceAtLeast(1L) / 1000.0
        Log.i("WifiMapper", walkWindowLog(appended / seconds, unflushed, bleDropped.get()))
        recorder.syncToDisk()
    }

    private fun registerScreen() {
        if (screenRegistered) return
        val filter = IntentFilter()
        filter.addAction(Intent.ACTION_SCREEN_OFF)
        filter.addAction(Intent.ACTION_SCREEN_ON)
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                context.registerReceiver(screenReceiver, filter)
            }
            screenRegistered = true
        } catch (_: Throwable) {
        }
    }

    private fun unregisterScreen() {
        if (!screenRegistered) return
        screenRegistered = false
        try {
            context.unregisterReceiver(screenReceiver)
        } catch (_: Throwable) {
        }
    }

    private fun flushOpenBle() {
        enqueueBle(BleEvent.Flush)
        bleWorker?.interrupt()
    }

    private fun haltBleScan() {
        val callback = bleCallback ?: return
        try {
            scanner?.stopScan(callback)
        } catch (_: Throwable) {
        }
        bleCallback = null
    }

    private fun stopBle() {
        AppClock.removeCallbacks(main, bleRestart)
        bleStop = true
        haltBleScan()
        scanner = null
        val worker = bleWorker
        worker?.interrupt()
        if (worker != null) {
            try {
                AppClock.join(worker)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
        bleWorker = null
        sealBleQueue()
        recorder.syncToDisk()
    }

    private sealed class BleEvent {
        class Ad(val sighting: BleSighting) : BleEvent()
        class Failed(val code: Int) : BleEvent()
        class Screen(val reason: String) : BleEvent()
        object StartFailed : BleEvent()
        object Flush : BleEvent()
    }

    /** Rooted listen. No packet socket in this process. A missing su or helper leaves nothing running. */
    private fun startLldp() {
        synchronized(lldpLock) { heardLldp.clear() }
        val thread = Thread({
            if (!running) return@Thread
            holdLldpMulticast()
            try {
                val proc = try {
                    openLldpProcess()
                } catch (_: Throwable) {
                    null
                } ?: return@Thread
                synchronized(lldpLock) {
                    if (!running) {
                        endLldp(proc)
                        return@Thread
                    }
                    lldpProcess = proc
                }
                try {
                    proc.inputStream.bufferedReader(Charsets.US_ASCII).use { reader ->
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (!running) break
                            onLldpLine(line)
                        }
                    }
                } catch (_: Throwable) {
                } finally {
                    endLldp(proc)
                    synchronized(lldpLock) {
                        if (lldpProcess === proc) lldpProcess = null
                    }
                }
            } finally {
                releaseLldpMulticast()
            }
        }, "lldp-listen")
        thread.isDaemon = true
        thread.start()
    }

    private fun openLldpProcess(): Process? {
        val helper = lldpHelperPath(context.applicationInfo.nativeLibraryDir) ?: return null
        val su = suBinary()
        val proc = ProcessBuilder(su, "-c", helper).start()
        Thread({
            try {
                val err = proc.errorStream
                val buf = ByteArray(256)
                while (err.read(buf) >= 0) {
                }
            } catch (_: Throwable) {
            }
        }, "lldp-err").apply { isDaemon = true }.start()
        return proc
    }

    private fun onLldpLine(line: String) {
        if (!running) return
        val heard = parseLldpListenLine(line) ?: return
        val id = parseLldpPdu(heard.payload) ?: return
        val pinned = try {
            pinnedListen()
        } catch (_: Throwable) {
            null
        }
        val assoc = if (pinned == null) {
            try {
                sampleAssociation(context)
            } catch (_: Throwable) {
                return
            }
        } else {
            Association(associated = false)
        }
        val net = listenNet(pinned, assoc)
        val bssid = net.bssid ?: return
        synchronized(lldpLock) {
            if (lldpListenSeen(heardLldp, id, bssid)) return
        }
        if (!running) return
        val snap = trailSnapshot()
        val seq = writeSeq {
            recorder.addHeardLldp(clocks(), bssid, id, snap, heard.iface, heard.src, net.ssid) ?: error("empty lldp")
        }
        if (seq != null) synchronized(lldpLock) { rememberLldpListen(heardLldp, id, bssid) }
    }

    /** Non-null while the join callback is registered, even when WifiInfo is not ready yet. */
    private fun pinnedListen(): ListenNet? {
        val registered: Boolean
        val network: Network?
        synchronized(joinLock) {
            registered = joinCallback != null
            network = joinNetwork
        }
        if (!registered) return null
        val info = try {
            transportWifiInfo(network)
        } catch (_: Throwable) {
            null
        }
        return ListenNet(info?.bssid, info?.ssid)
    }

    private fun transportWifiInfo(network: Network?): WifiInfo? {
        if (network == null || Build.VERSION.SDK_INT < 29) return null
        val caps = connectivity?.getNetworkCapabilities(network) ?: return null
        return caps.transportInfo as? WifiInfo
    }

    private fun noteJoinNetwork(callback: ConnectivityManager.NetworkCallback, network: Network) {
        synchronized(joinLock) {
            if (joinCallback === callback) joinNetwork = network
        }
    }

    private fun clearJoinNetwork(callback: ConnectivityManager.NetworkCallback, network: Network) {
        synchronized(joinLock) {
            if (joinCallback === callback && joinNetwork == network) joinNetwork = null
        }
    }

    private fun holdLldpMulticast() {
        val manager = wifi ?: return
        try {
            val lock = manager.createMulticastLock("lldp-listen")
            lock.setReferenceCounted(false)
            lock.acquire()
            synchronized(lldpLock) { lldpMulticast = lock }
        } catch (_: Throwable) {
        }
    }

    private fun releaseLldpMulticast() {
        val lock = synchronized(lldpLock) {
            val current = lldpMulticast
            lldpMulticast = null
            current
        } ?: return
        try {
            if (lock.isHeld) lock.release()
        } catch (_: Throwable) {
        }
    }

    private fun stopLldp() {
        val proc = synchronized(lldpLock) {
            val current = lldpProcess
            lldpProcess = null
            current
        }
        endLldp(proc)
    }

    private fun endLldp(proc: Process?) {
        if (proc == null) return
        try {
            proc.outputStream.close()
        } catch (_: Throwable) {
        }
        try {
            proc.destroy()
        } catch (_: Throwable) {
        }
        try {
            if (!proc.waitForTimeout(200L)) proc.killForcibly()
        } catch (_: Throwable) {
            try {
                proc.killForcibly()
            } catch (_: Throwable) {
            }
        }
    }

    /**
     * One startRanging call is one frequency and at most the platform peer cap.
     * A busy failure is recorded and that group is sent again when a call finishes.
     * Stop abandons unfinished groups and returns.
     */
    private inner class RangingPump {
        private val lock = Object()
        private val pending = ArrayDeque<Group>()
        private val inflight = LinkedHashMap<Int, Group>()
        private val lateGroups = LinkedHashMap<Int, Group>()
        private val timeouts = HashMap<Int, Runnable>()
        private val ranges = HashMap<Int, MutableMap<String, RttFix>>()
        private val stoppedBssids = HashSet<String>()
        private val delayedGroups = ArrayList<Group>()
        private var nextId = 0
        private var closed = false
        private var pumping = false
        private var paused = false
        private var retryEpoch = 0
        private var timeoutMs = WalkConstants.RTT_TIMEOUT_MS

        fun reset(rttTimeoutMs: Long) {
            synchronized(lock) {
                closed = false
                paused = false
                pending.clear()
                inflight.clear()
                lateGroups.clear()
                delayedGroups.clear()
                stoppedBssids.clear()
                retryEpoch += 1
                timeoutMs = rttTimeoutMs
            }
        }

        fun resume() {
            synchronized(lock) { paused = false }
            pump()
        }

        /** True when a real ranging call was queued. Status-only rows do not wait. */
        fun submit(scanSeq: Int, rows: List<PendingAp>, scanSnap: LocationSnapshot?): Boolean {
            val available = try {
                (rtt as? WifiRttManager)?.isAvailable == true
            } catch (_: Throwable) {
                false
            }
            val pausedNow = synchronized(lock) {
                if (!available) paused = true
                paused
            }
            val stopped = synchronized(lock) { stoppedBssids.toSet() }
            val members = rows.map { row ->
                RadioMember(
                    bssid = row.obs.bssid,
                    freqMhz = row.obs.freqMhz,
                    profiles = row.obs.mbssid?.map { it.bssid }.orEmpty(),
                    responder = row.responder != null,
                )
            }
            val assignments = planRadioRanges(members, stopped, pausedNow)
            val byBssid = HashMap<String, PendingAp>()
            for (row in rows) byBssid[row.obs.bssid.lowercase()] = row
            val rangePeers = ArrayList<PendingAp>()
            for (assignment in assignments) {
                when (assignment.action) {
                    RadioAction.RANGE -> {
                        val item = byBssid[assignment.bssid.lowercase()]
                        if (item?.responder != null) rangePeers += item
                    }
                    RadioAction.VIA -> noteFix(
                        scanSeq,
                        assignment.bssid,
                        RttFix(status = "via_group", viaBssid = assignment.viaBssid),
                        scanSnap,
                        attempt = false,
                    )
                    RadioAction.STOPPED -> noteFix(scanSeq, assignment.bssid, RttFix(status = "no_11mc"), scanSnap, false)
                    RadioAction.UNAVAILABLE -> noteFix(
                        scanSeq,
                        assignment.bssid,
                        RttFix(status = "not_available"),
                        scanSnap,
                        false,
                    )
                }
            }
            if (rangePeers.isEmpty()) return false
            recorder.noteRttReserved(rangePeers.map { it.obs.bssid })
            val max = RangingRequest.getMaxPeers().coerceAtLeast(1)
            val groups = rangePeers.groupBy { it.obs.freqMhz }.values.flatMap { it.chunked(max) }
            synchronized(lock) {
                if (closed) {
                    groups.forEach { record(Group(scanSeq, it, 0, nextId++, scanSnap), "abandoned", attempt = false) }
                    return false
                }
                for (peers in groups) pending.add(Group(scanSeq, peers, 0, nextId++, scanSnap))
            }
            pump()
            return true
        }

        fun busy(scanSeq: Int): Boolean = synchronized(lock) {
            pending.any { it.scanSeq == scanSeq } ||
                inflight.values.any { it.scanSeq == scanSeq } ||
                delayedGroups.any { it.scanSeq == scanSeq }
        }

        fun alias(cycle: Int, seq: Int) {
            synchronized(lock) {
                val found = ranges[cycle] ?: return
                ranges[seq] = HashMap(found)
            }
        }

        fun successMeters(scanSeq: Int): Map<String, Double> = synchronized(lock) {
            val out = HashMap<String, Double>()
            for ((bssid, fix) in ranges[scanSeq].orEmpty()) {
                val meters = fix.distanceM
                if (fix.status == "success" && meters != null) out[bssid] = meters
            }
            out
        }

        fun abandonAll() {
            val groups = synchronized(lock) {
                closed = true
                retryEpoch += 1
                val all = inflight.values.toList() + pending.toList() + delayedGroups.toList()
                inflight.clear()
                pending.clear()
                lateGroups.clear()
                delayedGroups.clear()
                all
            }
            for (group in groups) {
                cancelTimeout(group.id)
                record(group, "abandoned", attempt = false)
            }
        }

        private fun pump() {
            synchronized(lock) {
                if (pumping) return
                pumping = true
            }
            try {
                while (running) {
                    val group = synchronized(lock) {
                        if (closed || paused || pending.isEmpty() || inflight.isNotEmpty()) {
                            null
                        } else {
                            val next = pending.removeFirst()
                            inflight[next.id] = next
                            next
                        }
                    } ?: break
                    launch(group)
                }
            } finally {
                val again = synchronized(lock) {
                    pumping = false
                    !closed && !paused && pending.isNotEmpty() && inflight.isEmpty() && running
                }
                if (again) pump()
            }
        }

        private fun launch(group: Group) {
            val manager = (rtt as? WifiRttManager) ?: run {
                synchronized(lock) { inflight.remove(group.id) }
                record(group, "fail", attempt = false)
                return
            }
            val id = group.id
            try {
                val builder = RangingRequest.Builder()
                for (item in group.peers) {
                    val config = (item.responder as? ResponderConfig) ?: continue
                    builder.addResponder(config)
                }
                scheduleTimeout(id)
                manager.startRanging(builder.build(), rangeExecutor, object : RangingResultCallback() {
                    override fun onRangingFailure(code: Int) = finished(id, code, null)

                    override fun onRangingResults(results: List<RangingResult>) = finished(id, null, results)
                })
            } catch (denied: SecurityException) {
                synchronized(lock) { inflight.remove(id) }
                cancelTimeout(id)
                if (!rttExceptionRetries(denied)) record(group, "fail", attempt = true)
            } catch (error: Throwable) {
                synchronized(lock) { inflight.remove(id) }
                cancelTimeout(id)
                if (!rttExceptionRetries(error)) record(group, "fail", attempt = true)
            }
        }

        private fun finished(id: Int, code: Int?, results: List<RangingResult>?) {
            val group = synchronized(lock) { inflight[id] }
            if (group == null) {
                val late = synchronized(lock) { lateGroups.remove(id) } ?: return
                if (results != null) applyResults(late, results, lateArrival = true)
                return
            }
            cancelTimeout(id)
            if (results != null) {
                applyResults(group, results, lateArrival = false)
                synchronized(lock) {
                    inflight.remove(id)
                    lock.notifyAll()
                }
            } else {
                val open = synchronized(lock) { !closed && running }
                val decision = wholeRttRequest(
                    code ?: -1,
                    group.tries,
                    open,
                )
                synchronized(lock) {
                    inflight.remove(id)
                    if (decision.pauseAll) paused = true
                }
                record(group, decision.status, attempt = true)
                if (decision.retry) {
                    group.tries += 1
                    scheduleRetry(group, rttRetryMs)
                } else {
                    synchronized(lock) { lock.notifyAll() }
                }
            }
            pump()
        }

        private fun applyResults(group: Group, results: List<RangingResult>, lateArrival: Boolean) {
            val byMac = results.associateBy { it.macAddress?.toString()?.lowercase() }
            val retryPeers = ArrayList<PendingAp>()
            var after = rttRetryMs
            for (item in group.peers) {
                val result = byMac[item.obs.bssid.lowercase()]
                if (result == null) {
                    noteFix(group.scanSeq, item.obs.bssid, requestedFix(item, "fail"), group.scanSnap, !lateArrival)
                    continue
                }
                val decision = peerRttStatus(result.status, group.tries)
                if (decision.stop) synchronized(lock) { stoppedBssids += item.obs.bssid.lowercase() }
                val wait = retryAfterOf(result)
                if (wait != null) after = wait
                val fix = if (result.status == RangingResult.STATUS_SUCCESS) {
                    rttFix(item, result)
                } else {
                    requestedFix(item, decision.status)
                }
                noteFix(group.scanSeq, item.obs.bssid, fix, group.scanSnap, true)
                if (decision.retry && !lateArrival) retryPeers += item
            }
            recorder.guardWrite { recorder.finishRtt() }
            if (retryPeers.isNotEmpty()) {
                val again = Group(
                    group.scanSeq,
                    retryPeers,
                    group.tries + 1,
                    synchronized(lock) { nextId++ },
                    group.scanSnap,
                )
                scheduleRetry(again, after)
            }
        }

        /** The scan stays busy through the delay. A pause keeps the retry queued and does not start it. */
        private fun scheduleRetry(group: Group, delayMs: Long) {
            val epoch = synchronized(lock) {
                delayedGroups += group
                retryEpoch
            }
            AppClock.postDelayed(main, delayMs.coerceAtLeast(0L)) {
                val queued = synchronized(lock) {
                    delayedGroups.remove(group)
                    if (epoch != retryEpoch || closed || !running) {
                        false
                    } else {
                        pending.addFirst(group)
                        !paused
                    }
                }
                if (queued) pump() else synchronized(lock) { lock.notifyAll() }
            }
        }

        private fun retryAfterOf(result: RangingResult): Long? {
            return try {
                val method = result.javaClass.methods.firstOrNull {
                    it.name == "getRetryAfterDurationMillis" && it.parameterCount == 0
                } ?: return null
                retryAfterMillis(method.invoke(result))
            } catch (_: Throwable) {
                null
            }
        }

        private fun scheduleTimeout(id: Int) {
            val run = Runnable { onTimeout(id) }
            synchronized(lock) { timeouts[id] = run }
            AppClock.postDelayed(main, run, timeoutMs)
        }

        private fun cancelTimeout(id: Int) {
            val run = synchronized(lock) { timeouts.remove(id) } ?: return
            AppClock.removeCallbacks(main, run)
        }

        private fun onTimeout(id: Int) {
            val group = synchronized(lock) { inflight.remove(id) } ?: return
            synchronized(lock) { lateGroups[id] = group }
            record(group, "timeout", attempt = true)
            synchronized(lock) { lock.notifyAll() }
            pump()
        }

        private fun remember(scanSeq: Int, bssid: String, fix: RttFix) {
            synchronized(lock) {
                val map = ranges.getOrPut(scanSeq) { HashMap() }
                map[bssid.lowercase()] = fix
            }
        }

        private fun record(group: Group, status: String, attempt: Boolean) {
            for (item in group.peers) {
                noteFix(group.scanSeq, item.obs.bssid, requestedFix(item, status), group.scanSnap, attempt)
            }
            recorder.guardWrite { recorder.finishRtt() }
        }

        private fun noteFix(scanSeq: Int, bssid: String, fix: RttFix, snap: LocationSnapshot?, attempt: Boolean) {
            remember(scanSeq, bssid, fix)
            val now = clocks()
            val location = snap ?: trailSnapshot()
            recorder.guardWrite { recorder.noteRtt(now, bssid, fix, location, scanSeq) }
            if (attempt) recorder.guardWrite { recorder.addRttAttempt(now, bssid, fix, scanSeq) }
        }

    }

    internal fun deliverPressure(tSeconds: Double, hpa: Double) {
        baro = hpa
        if (recorder.onPressure(tSeconds, hpa)) {
            onLine?.let { line -> AppClock.post(main, Runnable { line() }) }
            recordFloorChange()
        }
    }

    internal fun deliverSteps(raw: Long) {
        lastRaw = raw
        publishSteps()
    }

    internal fun deliverAccel(timeNs: Long = AppClock.monoNs(), x: Double, y: Double, z: Double) {
        posePolicy.onAccel(timeNs, x, y, z)
        recorder.noteStillness(posePolicy.stillNow())
    }

    internal fun deliverGyro(timeNs: Long = AppClock.monoNs(), x: Double, y: Double, z: Double) {
        posePolicy.onGyro(timeNs, x, y, z)
        recorder.noteStillness(posePolicy.stillNow())
    }

    internal fun deliverHeading(heading: Double, accuracy: Double?, top: Double?, up: Double?) {
        val decl = lastDeclinationDeg ?: refreshDeclination()
        val isTrue = decl != null && decl.isFinite()
        val declRad = if (isTrue) Math.toRadians(decl!!) else 0.0
        val resolvedHeading = if (isTrue) wrapRadians(heading + declRad) else heading
        val resolvedTop = top?.let { if (isTrue) wrapRadians(it + declRad) else it }
        lastHeading = resolvedHeading
        lastHeadingIsTrue = isTrue
        lastHeadingAccuracy = accuracy
        if (resolvedTop != null) {
            phoneTopHeading = resolvedTop
            phoneTopIsTrue = isTrue
        }
        if (up != null) phoneTopUp = up
        recorder.noteHeading(resolvedHeading)
        val yaw = arFix?.phoneTopYaw
        val phoneTop = phoneTopHeading
        if (yaw != null && phoneTop != null && yaw.isFinite() && phoneTop.isFinite() && phoneTopIsTrue) {
            recorder.noteCompassOffset(clocks().monoUs, wrapRadians(phoneTop - yaw))
        }
        if (running) writeLine {
            recorder.addHeading(
                clocks(),
                resolvedHeading,
                lastHeadingAccuracy,
                isTrue = isTrue,
                declinationDeg = if (isTrue) decl else null,
            )
        }
        if (stepsOn) publishSteps()
        offerAnchorSample()
    }

    internal fun deliverField(ut: Double) {
        recorder.noteFieldUt(ut)
    }

    internal fun deliverGps(fix: Fix, elapsedNs: Long = AppClock.monoNs()) {
        gps = fix
        gpsElapsed = elapsedNs
        refreshDeclination(gpsOverride = fix)
        if (running && gpsOn) writeGpsFix(fix)
    }

    internal fun deliverNetwork(fix: Fix, elapsedNs: Long = AppClock.monoNs()) {
        networkFix = fix
        networkElapsed = elapsedNs
        refreshDeclination()
    }

    internal fun deliverGnss(fix: GnssFix) {
        gnssMeasurementsOn = true
        noteGnss(fix)
    }

    internal fun deliverCorrection(fix: Fix) {
        val now = clocks()
        val previous = differentialFix
        differentialFix = fix
        refreshDeclination(gpsOverride = fix)
        if (!guardSensor { recorder.addDifferential(now, fix, trailSnapshot()) }) {
            differentialFix = previous
            return
        }
        onLine?.let { line -> AppClock.post(main, Runnable { line() }) }
    }

    internal fun deliverAssociation(sample: Association) {
        lastAssociation = sample
        if (running) writeLine { recorder.addAssociation(clocks(), sample) }
    }

    internal fun finishInjectedScan() {
        if (recorder.openRunId == null) return
        try {
            val start = recorder.openScanStartUs()
            val end = AppClock.monoNs() / 1_000L
            val (heading, uncertainty) = recorder.compassInWindow(start ?: end, end)
            val reports = recorder.moduleReportsInWindow(start ?: end, end)
            recorder.finishScanWindow(snapshot(), heading, uncertainty, reports)
        } catch (_: Throwable) {
        }
    }

    internal fun deliverWifi(body: org.json.JSONObject) {
        if (recorder.openRunId == null) return
        val outcome = body.optStringOrNull("outcome")
        if (outcome == "timeout" || outcome == "refused") {
            writeLine {
                recorder.addScanAttempt(
                    clocks(),
                    outcome,
                    body.optBoolean("throttled", false),
                    lastAssociation,
                    body.optLongOrNull("scanTimeoutMs") ?: body.optLongOrNull("scan_timeout_ms"),
                )
            }
            return
        }
        val rows = body.optJSONArray("bssids") ?: org.json.JSONArray()
        val obs = ArrayList<BssidObs>(rows.length())
        val nowUs = clocks().monoUs
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            obs.add(bssidOf(row, nowUs))
        }
        val close = jsonBool(body, "close") == true
        try {
            recorder.stageScan(
                clocks(),
                obs,
                snapshot(),
                association = lastAssociation,
                cached = jsonBool(body, "cached"),
                resultsUpdated = jsonBool(body, "resultsUpdated", "results_updated"),
                requestedUs = jsonLong(body, "requestedUs", "requested_us"),
                how = body.optStringOrNull("how") ?: SCAN_HOW_PLATFORM,
                durationUs = jsonLong(body, "durationUs", "duration_us"),
                dropped = jsonInt(body, "dropped"),
            )
            val reservedArr = body.optJSONArray("rtt_reserved") ?: body.optJSONArray("rttReserved")
            if (reservedArr != null && reservedArr.length() > 0) {
                val reserved = ArrayList<String>(reservedArr.length())
                for (i in 0 until reservedArr.length()) {
                    val bssid = reservedArr.optString(i)
                    if (!bssid.isNullOrBlank()) reserved.add(bssid)
                }
                if (reserved.isNotEmpty()) recorder.noteRttReserved(reserved)
            }
            if (close) finishInjectedScan()
        } catch (_: Throwable) {
        }
        onLine?.let { line -> AppClock.post(main, Runnable { line() }) }
    }

    internal fun deliverRtt(body: org.json.JSONObject) {
        if (recorder.openRunId == null) return
        val fix = rttOf(body)
        val now = clocks()
        val seq = jsonInt(body, "scanSeq", "scan_seq")
        try {
            recorder.noteRtt(now, body.optString("bssid"), fix, snapshot(), seq)
            recorder.addRttAttempt(now, body.optString("bssid"), fix, seq)
            if (body.optBoolean("finish", true)) recorder.finishRtt()
        } catch (_: Throwable) {
        }
        onLine?.let { line -> AppClock.post(main, Runnable { line() }) }
    }

    internal fun deliverBle(sighting: BleSighting) {
        if (recorder.openRunId == null) return
        recorder.addBleBatch(clocks(), listOf(sighting), snapshot())
        onLine?.let { line -> AppClock.post(main, Runnable { line() }) }
    }

    internal fun deliverScreen(reason: String) {
        if (!running || !bleScanWanted(bleRecord, bleAllow)) return
        recorder.addBleState(clocks(), reason)
        onLine?.let { line -> AppClock.post(main, Runnable { line() }) }
    }

    internal fun deliverPeer(hello: String, present: Boolean) {
        if (present) onUwbSighting(UwbSighting(address = hello))
        else recorder.dropAnchorPhone(hello)
    }

    internal fun deliverEbyte(range: ModuleRange) {
        if (guardSensor { recorder.addModuleRange(clocks(), range) }) {
            onLine?.let { line -> AppClock.post(main, Runnable { line() }) }
        }
    }

    internal fun deliverModule(note: ModuleNote, notice: String?) {
        if (guardSensor { recorder.addModuleNote(clocks(), note) }) {
            onLine?.let { line -> AppClock.post(main, Runnable { line() }) }
        }
        if (!notice.isNullOrBlank()) {
            val tell = onModuleNotice
            if (tell != null) AppClock.post(main, Runnable { tell(notice) })
        }
    }

    internal fun deliverLldp(id: LldpId) {
        if (recorder.openRunId == null) return
        val seq = recorder.newestScan()?.seq ?: 0
        recorder.addLldp(clocks(), seq, id)
        onLine?.let { line -> AppClock.post(main, Runnable { line() }) }
    }

    internal fun deliverDhcp(body: org.json.JSONObject) {
        val sample = (lastAssociation ?: Association(associated = true)).copy(
            dhcpOutcome = body.optStringOrNull("dhcpOutcome") ?: "observed",
            dhcpHostname = body.optStringOrNull("dhcpHostname") ?: body.optStringOrNull("hostname"),
        )
        deliverAssociation(sample)
    }

    private class Group(
        val scanSeq: Int,
        val peers: List<PendingAp>,
        var tries: Int,
        val id: Int,
        val scanSnap: LocationSnapshot?,
    )
}

private fun jsonDouble(body: org.json.JSONObject, vararg keys: String): Double? {
    for (key in keys) {
        if (body.has(key) && !body.isNull(key)) return body.optDouble(key)
    }
    return null
}

private fun jsonLong(body: org.json.JSONObject, vararg keys: String): Long? {
    for (key in keys) {
        if (body.has(key) && !body.isNull(key)) return body.optLong(key)
    }
    return null
}

private fun jsonInt(body: org.json.JSONObject, vararg keys: String): Int? {
    for (key in keys) {
        if (body.has(key) && !body.isNull(key)) return body.optInt(key)
    }
    return null
}

private fun jsonBool(body: org.json.JSONObject, vararg keys: String): Boolean? {
    for (key in keys) {
        if (!body.has(key) || body.isNull(key)) continue
        when (val value = body.opt(key)) {
            is Boolean -> return value
            is Number -> return value.toInt() != 0
            is String -> if (value == "true" || value == "false") return value.toBoolean()
        }
    }
    return null
}

private fun jsonText(body: org.json.JSONObject, vararg keys: String): String? {
    for (key in keys) {
        val value = body.optStringOrNull(key)
        if (value != null) return value
    }
    return null
}

private fun bssidOf(row: org.json.JSONObject, nowUs: Long): BssidObs {
    val rttBody = row.optJSONObject("rtt")
    val uwbBody = row.optJSONObject("rangeUwb") ?: row.optJSONObject("range_uwb")
    return BssidObs(
        bssid = row.optString("bssid"),
        rssi = row.optInt("rssi", 0),
        freqMhz = jsonInt(row, "freqMhz", "freq_mhz", "freq") ?: 0,
        heardUs = jsonLong(row, "heardUs", "heard_us") ?: nowUs,
        ssid = jsonText(row, "ssid"),
        channelWidth = jsonText(row, "channelWidth", "channel_width"),
        centerFreq0Mhz = jsonInt(row, "centerFreq0Mhz", "center_freq0_mhz"),
        centerFreq1Mhz = jsonInt(row, "centerFreq1Mhz", "center_freq1_mhz"),
        standard = jsonText(row, "standard"),
        capabilities = jsonText(row, "capabilities"),
        chains = chainList(row),
        rnr = rnrList(row),
        mbssid = mbssidList(row),
        mld = jsonText(row, "mld"),
        rtt = if (rttBody != null) rttOf(rttBody) else null,
        rangeUwb = if (uwbBody != null) rangeUwbOf(uwbBody) else null,
        vendor = ieList(row, "vendor"),
        ies = ieList(row, "ies"),
        apName = jsonText(row, "apName", "ap_name"),
        apNameSource = jsonText(row, "apNameSource", "ap_name_source"),
        beaconRadio = jsonText(row, "beaconRadio", "beacon_radio"),
        beaconLabel = jsonText(row, "beaconLabel", "beacon_label"),
        beaconX = jsonDouble(row, "beaconX", "beacon_x"),
        beaconY = jsonDouble(row, "beaconY", "beacon_y"),
        beaconFloor = jsonText(row, "beaconFloor", "beacon_floor"),
        beaconVersion = jsonText(row, "beaconVersion", "beacon_version"),
        beaconPosition = jsonText(row, "beaconPosition", "beacon_position"),
        beaconPositionReason = jsonText(row, "beaconPositionReason", "beacon_position_reason"),
        outOfPlan = jsonBool(row, "outOfPlan", "out_of_plan")?.takeIf { it },
        punctBitmap = jsonInt(row, "punctBitmap", "punct_bitmap"),
    )
}

private fun chainList(row: org.json.JSONObject): List<ChainRssi>? {
    val rows = row.optJSONArray("chains") ?: return null
    val out = ArrayList<ChainRssi>()
    for (i in 0 until rows.length()) {
        val item = rows.optJSONObject(i) ?: continue
        out.add(ChainRssi(item.optInt("id"), item.optInt("rssi")))
    }
    return out.takeIf { it.isNotEmpty() }
}

private fun rnrList(row: org.json.JSONObject): List<RnrNeighbor>? {
    val rows = row.optJSONArray("rnr") ?: return null
    val out = ArrayList<RnrNeighbor>()
    for (i in 0 until rows.length()) {
        val item = rows.optJSONObject(i) ?: continue
        out.add(
            RnrNeighbor(
                bssid = jsonText(item, "bssid"),
                shortSsid = jsonLong(item, "shortSsid", "short_ssid"),
                opClass = jsonInt(item, "opClass", "op_class") ?: 0,
                channel = item.optInt("channel", 0),
                colocated = jsonBool(item, "colocated"),
                sameSsid = jsonBool(item, "sameSsid", "same_ssid"),
                essColocated = jsonBool(item, "essColocated", "ess_colocated"),
            ),
        )
    }
    return out.takeIf { it.isNotEmpty() }
}

private fun mbssidList(row: org.json.JSONObject): List<MbssidProfile>? {
    val rows = row.optJSONArray("mbssid") ?: return null
    val out = ArrayList<MbssidProfile>()
    for (i in 0 until rows.length()) {
        val item = rows.optJSONObject(i) ?: continue
        out.add(MbssidProfile(item.optString("bssid"), jsonText(item, "ssid")))
    }
    return out.takeIf { it.isNotEmpty() }
}

private fun ieList(row: org.json.JSONObject, key: String): List<VendorIe>? {
    val rows = row.optJSONArray(key) ?: return null
    val out = ArrayList<VendorIe>()
    for (i in 0 until rows.length()) {
        val item = rows.optJSONObject(i) ?: continue
        out.add(VendorIe(item.optInt("id"), item.optString("hex")))
    }
    return out.takeIf { it.isNotEmpty() }
}

private fun rangeUwbOf(body: org.json.JSONObject): RangeUwb = RangeUwb(
    distanceM = jsonDouble(body, "distanceM", "distance_m"),
    accuracyM = jsonDouble(body, "accuracyM", "accuracy_m"),
    azimuthDeg = jsonDouble(body, "azimuthDeg", "azimuth_deg"),
    azimuthAccuracyDeg = jsonDouble(body, "azimuthAccuracyDeg", "azimuth_accuracy_deg"),
    elevationDeg = jsonDouble(body, "elevationDeg", "elevation_deg"),
    elevationAccuracyDeg = jsonDouble(body, "elevationAccuracyDeg", "elevation_accuracy_deg"),
)

private fun rttOf(body: org.json.JSONObject): RttFix {
    val loc = body.optJSONObject("responderLocation") ?: body.optJSONObject("responder_location")
    return RttFix(
        status = body.optString("status", "success"),
        distanceM = jsonDouble(body, "distanceM", "distance_m"),
        distanceStddevM = jsonDouble(body, "distanceStddevM", "distance_stddev_m"),
        attempts = jsonInt(body, "attempts"),
        successes = jsonInt(body, "successes"),
        mc = jsonBool(body, "mc", "11mc"),
        az = jsonBool(body, "az", "11az"),
        latitude = jsonDouble(loc ?: body, "latitude", "lat"),
        longitude = jsonDouble(loc ?: body, "longitude", "lon"),
        altitudeM = jsonDouble(loc ?: body, "altitudeM", "altitude_m"),
        viaBssid = jsonText(body, "viaBssid", "via_bssid"),
    )
}
