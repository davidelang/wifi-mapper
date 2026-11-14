package com.davidlang.wifimapper

import android.Manifest
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult as BleScanResult
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.GnssMeasurementsEvent
import android.location.GnssStatus
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.MacAddress
import android.net.wifi.ScanResult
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
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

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
    return try {
        val availability = com.google.ar.core.ArCoreApk.getInstance().checkAvailability(context)
        if (availability.isUnknown) null else availability.name
    } catch (_: Throwable) {
        null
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
    utcMs = System.currentTimeMillis(),
    monoUs = SystemClock.elapsedRealtimeNanos() / 1000L,
    gpsUtcOffsetS = gpsUtcOffsetS,
)

fun granted(context: Context, permission: String): Boolean {
    return context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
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

data class PendingAp(val obs: BssidObs, val mac: MacAddress?, val responder: ResponderConfig?)

fun toPending(result: ScanResult): PendingAp? {
    val bssid = result.BSSID?.lowercase() ?: return null
    val mc = result.is80211mcResponder
    val az = if (Build.VERSION.SDK_INT >= 35) result.is80211azNtbResponder else false
    val ies = if (Build.VERSION.SDK_INT >= 30) {
        parseInformationElements(bssid, informationElements(result))
    } else {
        ParsedIe(null, null)
    }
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
    val mac = if (responder != null) MacAddress.fromString(result.BSSID) else null
    return PendingAp(obs, mac, responder)
}

fun fixOf(location: Location): Fix = Fix(
    lat = location.latitude,
    lon = location.longitude,
    accuracyM = if (location.hasAccuracy()) location.accuracy.toDouble() else null,
    altitudeM = if (location.hasAltitude()) location.altitude else null,
    speedMps = if (location.hasSpeed()) location.speed.toDouble() else null,
    bearingDeg = if (location.hasBearing()) location.bearing.toDouble() else null,
    timeMs = location.time,
)

class SourceHub(private val context: Context, private val recorder: WalkRecorder) {
    private val main = Handler(Looper.getMainLooper())
    private val executor: ExecutorService = Executors.newSingleThreadExecutor()
    private val wifi = context.getSystemService(WifiManager::class.java)
    private val rtt = if (Build.VERSION.SDK_INT >= 28) context.getSystemService(WifiRttManager::class.java) else null
    private val location = context.getSystemService(LocationManager::class.java)
    private val sensors = context.getSystemService(SensorManager::class.java)
    private var scanner: BluetoothLeScanner? = null
    private var scanCallback: WifiManager.ScanResultsCallback? = null
    private var bleCallback: ScanCallback? = null
    private var previousKey: List<Pair<String, Long>>? = null
    private val scanGate = Object()
    private val arrived = ArrayDeque<ArrivedScan>()
    private var lineHeld = false
    private var accepting = false
    private var gps: Fix? = null
    private var network: Fix? = null
    private var fused: Fix? = null
    private var gnss: GnssFix? = null
    private var gpsUtcOffsetS: Int? = null
    private var baro: Double? = null
    private var steps: StepSample? = null
    private var lastRaw: Long? = null
    private var lastHeading: Double? = null
    private val ble = mutableListOf<BleSighting>()
    private val uwb = mutableListOf<UwbSighting>()
    private val nan = mutableListOf<NanSighting>()
    @Volatile
    var ar: ArFix? = null
    var onLine: (() -> Unit)? = null
    private var running = false

    private val scanReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, intent: Intent?) {
            if (intent?.action == WifiManager.SCAN_RESULTS_AVAILABLE_ACTION) deliverScan()
        }
    }

    private val sensorListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            when (event.sensor.type) {
                Sensor.TYPE_PRESSURE -> {
                    val hpa = event.values[0].toDouble()
                    baro = hpa
                    val t = event.timestamp / 1_000_000_000.0
                    if (recorder.onPressure(t, hpa)) onLine?.let { main.post(it) }
                }
                Sensor.TYPE_STEP_COUNTER -> {
                    lastRaw = event.values[0].toLong()
                    publishSteps()
                }
                Sensor.TYPE_ROTATION_VECTOR -> {
                    val r = FloatArray(9)
                    val o = FloatArray(3)
                    SensorManager.getRotationMatrixFromVector(r, event.values)
                    SensorManager.getOrientation(r, o)
                    lastHeading = o[0].toDouble()
                    publishSteps()
                }
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    private val locationListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            when (location.provider) {
                LocationManager.GPS_PROVIDER -> gps = fixOf(location)
                LocationManager.NETWORK_PROVIDER -> network = fixOf(location)
                LocationManager.FUSED_PROVIDER -> fused = fixOf(location)
            }
        }

        @Deprecated("legacy")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
        override fun onProviderEnabled(provider: String) = Unit
        override fun onProviderDisabled(provider: String) = Unit
    }

    fun clocks(): Clocks = nowClocks(gpsUtcOffsetS)

    fun start() {
        synchronized(scanGate) {
            if (running) return
            running = true
        }
        previousKey = null
        if (Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(scanReceiver, IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION), Context.RECEIVER_NOT_EXPORTED)
        } else {
            context.registerReceiver(scanReceiver, IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION))
        }
        if (Build.VERSION.SDK_INT >= 30 && wifi != null) {
            val callback = object : WifiManager.ScanResultsCallback() {
                override fun onScanResultsAvailable() = deliverScan()
            }
            scanCallback = callback
            try {
                wifi.registerScanResultsCallback(executor, callback)
            } catch (_: Throwable) {
                scanCallback = null
            }
        }
        startSensors()
        startLocation()
        startGnss()
        startBle()
        try {
            wifi?.startScan()
        } catch (_: SecurityException) {
        }
        main.postDelayed(scanLoop, 30_000)
    }

    fun stop() {
        synchronized(scanGate) {
            if (!running && !lineHeld && arrived.isEmpty() && !accepting) return
            running = false
        }
        main.removeCallbacks(scanLoop)
        try {
            context.unregisterReceiver(scanReceiver)
        } catch (_: Throwable) {
        }
        val callback = scanCallback
        if (callback != null && wifi != null) {
            try {
                wifi.unregisterScanResultsCallback(callback)
            } catch (_: Throwable) {
            }
        }
        scanCallback = null
        sensors?.unregisterListener(sensorListener)
        location?.removeUpdates(locationListener)
        stopGnss()
        stopBle()
        // Captured lists, and the line in RTT, flush before Stop or screen-off closes the run.
        // The in-flight read still takes its location snapshot, including these ads.
        synchronized(scanGate) {
            while (lineHeld || arrived.isNotEmpty() || accepting) {
                try {
                    scanGate.wait()
                } catch (_: InterruptedException) {
                }
            }
        }
        ble.clear()
    }

    fun shutdown() {
        stop()
        executor.shutdown()
    }

    fun snapshot(): LocationSnapshot {
        val bleCopy = if (ble.isEmpty()) null else ble.toList()
        val uwbCopy = if (uwb.isEmpty()) null else uwb.toList()
        val nanCopy = if (nan.isEmpty()) null else nan.toList()
        ble.clear()
        uwb.clear()
        nan.clear()
        return LocationSnapshot(
            gps = gps,
            network = network,
            fused = fused,
            gnss = gnss,
            arcore = ar,
            steps = steps,
            baroHpa = baro,
            uwb = uwbCopy,
            ble = bleCopy,
            nan = nanCopy,
        )
    }

    private val scanLoop = object : Runnable {
        override fun run() {
            if (!running) return
            try {
                wifi?.startScan()
            } catch (_: SecurityException) {
            }
            main.postDelayed(this, 30_000)
        }
    }

    private fun deliverScan() {
        try {
            executor.execute { handleScan() }
        } catch (_: RejectedExecutionException) {
        }
    }

    /**
     * One delivery at a time, on [executor]. A fresh result list is copied here, with
     * clocks and the location snapshot, even while a line is held. The fresh-list check
     * and [previousKey] update happen before this returns, so the broadcast and the scan
     * callback cannot both append the same list. The next line is written and ranged
     * only after the previous line has been flushed.
     */
    private fun handleScan() {
        synchronized(scanGate) {
            if (!running) return
            accepting = true
        }
        var captured: ArrivedScan? = null
        try {
            captured = captureArrived()
        } finally {
            synchronized(scanGate) {
                accepting = false
                if (captured != null) arrived.addLast(captured)
                scanGate.notifyAll()
            }
        }
        pump()
    }

    /** Read [WifiManager.scanResults] now. A later read is a different list. */
    private fun captureArrived(): ArrivedScan? {
        if (wifi == null || !granted(context, Manifest.permission.ACCESS_FINE_LOCATION)) return null
        val results = try {
            wifi.scanResults
        } catch (_: SecurityException) {
            return null
        }
        val pairs = results.mapNotNull { result ->
            val bssid = result.BSSID ?: return@mapNotNull null
            bssid.lowercase() to result.timestamp
        }
        if (!isFreshResultList(previousKey, pairs)) return null
        previousKey = resultListKey(pairs)
        return ArrivedScan(clocks(), snapshot(), results.mapNotNull { toPending(it) })
    }

    private fun pump() {
        val item = synchronized(scanGate) {
            if (lineHeld || arrived.isEmpty()) return
            lineHeld = true
            arrived.removeFirst()
        }
        val pending = item.pending
        val responders = pending.filter { it.responder != null }
        if (!canRange() || responders.isEmpty()) {
            try {
                publishScan(item.clocks, pending.map { it.obs }, item.location)
            } finally {
                releaseHold()
            }
            return
        }
        var callbackRan = false
        try {
            range(responders) { fixes ->
                callbackRan = true
                val merged = pending.map { pendingAp ->
                    val fix = fixes[pendingAp.obs.bssid]
                    if (fix == null) pendingAp.obs else pendingAp.obs.copy(rtt = fix)
                }
                try {
                    publishScan(item.clocks, merged, item.location)
                } finally {
                    releaseHold()
                }
            }
        } catch (_: Throwable) {
            if (callbackRan) return
            try {
                publishScan(item.clocks, pending.map { it.obs }, item.location)
            } finally {
                releaseHold()
            }
        }
    }

    private fun publishScan(clocks: Clocks, bssids: List<BssidObs>, location: LocationSnapshot?) {
        if (recorder.openRunId == null) return
        try {
            recorder.addScan(clocks, bssids, location)
        } catch (_: IllegalStateException) {
            return
        }
        onLine?.let { main.post(it) }
    }

    private fun releaseHold() {
        synchronized(scanGate) {
            lineHeld = false
            scanGate.notifyAll()
        }
        pump()
    }

    private class ArrivedScan(
        val clocks: Clocks,
        val location: LocationSnapshot,
        val pending: List<PendingAp>,
    )

    private fun canRange(): Boolean {
        if (Build.VERSION.SDK_INT < 28 || rtt == null) return false
        if (!granted(context, Manifest.permission.ACCESS_FINE_LOCATION)) return false
        if (Build.VERSION.SDK_INT >= 33 && !granted(context, Manifest.permission.NEARBY_WIFI_DEVICES)) return false
        return try {
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_RTT) && rtt.isAvailable
        } catch (_: Throwable) {
            false
        }
    }

    private fun range(responders: List<PendingAp>, done: (Map<String, RttFix>) -> Unit) {
        val manager = rtt ?: return done(emptyMap())
        val max = RangingRequest.getMaxPeers().coerceAtLeast(1)
        val chunks = responders.chunked(max)
        val out = linkedMapOf<String, RttFix>()
        fun next(index: Int) {
            if (index >= chunks.size) {
                done(out)
                return
            }
            val chunk = chunks[index]
            val builder = RangingRequest.Builder()
            for (item in chunk) {
                val config = item.responder ?: continue
                builder.addResponder(config)
            }
            manager.startRanging(builder.build(), executor, object : RangingResultCallback() {
                override fun onRangingFailure(code: Int) {
                    for (item in chunk) {
                        out[item.obs.bssid] = requestedFix(item, "fail")
                    }
                    next(index + 1)
                }

                override fun onRangingResults(results: List<RangingResult>) {
                    val byMac = results.associateBy { it.macAddress?.toString()?.lowercase() }
                    for (item in chunk) {
                        val result = byMac[item.obs.bssid]
                        out[item.obs.bssid] = if (result == null) {
                            requestedFix(item, "fail")
                        } else {
                            rttFix(item, result)
                        }
                    }
                    next(index + 1)
                }
            })
        }
        next(0)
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
        if (!stepsPermissionGranted(context)) return
        val raw = lastRaw ?: return
        steps = recorder.noteSteps(raw, lastHeading)
    }

    private fun startSensors() {
        val sm = sensors ?: return
        sm.getDefaultSensor(Sensor.TYPE_PRESSURE)?.let {
            sm.registerListener(sensorListener, it, SensorManager.SENSOR_DELAY_NORMAL)
        }
        if (stepsPermissionGranted(context)) {
            sm.getDefaultSensor(Sensor.TYPE_STEP_COUNTER)?.let {
                sm.registerListener(sensorListener, it, SensorManager.SENSOR_DELAY_NORMAL)
            }
            sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)?.let {
                sm.registerListener(sensorListener, it, SensorManager.SENSOR_DELAY_NORMAL)
            }
        }
    }

    private fun startLocation() {
        val lm = location ?: return
        if (!granted(context, Manifest.permission.ACCESS_FINE_LOCATION)) return
        request(lm, LocationManager.GPS_PROVIDER)
        request(lm, LocationManager.NETWORK_PROVIDER)
        if (Build.VERSION.SDK_INT >= 31) request(lm, LocationManager.FUSED_PROVIDER)
    }

    private fun request(lm: LocationManager, provider: String) {
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                lm.requestLocationUpdates(provider, 0L, 0f, executor, locationListener)
            } else {
                lm.requestLocationUpdates(provider, 0L, 0f, locationListener, Looper.getMainLooper())
            }
            lm.getLastKnownLocation(provider)?.let { locationListener.onLocationChanged(it) }
        } catch (_: Throwable) {
        }
    }

    private var gnssMeasurements: GnssMeasurementsEvent.Callback? = null
    private var gnssStatus: GnssStatus.Callback? = null
    private var usedBySat = mapOf<Pair<String, Int>, Boolean>()

    private fun startGnss() {
        val lm = location ?: return
        if (!granted(context, Manifest.permission.ACCESS_FINE_LOCATION)) return
        val status = object : GnssStatus.Callback() {
            override fun onSatelliteStatusChanged(status: GnssStatus) {
                val map = linkedMapOf<Pair<String, Int>, Boolean>()
                for (i in 0 until status.satelliteCount) {
                    val name = constellationName(status.getConstellationType(i)) ?: continue
                    map[name to status.getSvid(i)] = status.usedInFix(i)
                }
                usedBySat = map
            }
        }
        gnssStatus = status
        try {
            if (Build.VERSION.SDK_INT >= 30) lm.registerGnssStatusCallback(executor, status) else lm.registerGnssStatusCallback(status)
        } catch (_: Throwable) {
            gnssStatus = null
        }
        val measurements = object : GnssMeasurementsEvent.Callback() {
            override fun onGnssMeasurementsReceived(event: GnssMeasurementsEvent) {
                gnss = gnssOf(event)
            }
        }
        gnssMeasurements = measurements
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                lm.registerGnssMeasurementsCallback(executor, measurements)
            } else {
                lm.registerGnssMeasurementsCallback(measurements)
            }
        } catch (_: Throwable) {
            gnssMeasurements = null
        }
    }

    private fun stopGnss() {
        val lm = location ?: return
        gnssStatus?.let {
            try {
                lm.unregisterGnssStatusCallback(it)
            } catch (_: Throwable) {
            }
        }
        gnssMeasurements?.let {
            try {
                lm.unregisterGnssMeasurementsCallback(it)
            } catch (_: Throwable) {
            }
        }
        gnssStatus = null
        gnssMeasurements = null
    }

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
            val sat = GnssSat(
                svid = m.svid,
                signalDbhz = m.cn0DbHz,
                pseudorangeM = pseudo,
                pseudorangeRateMps = m.pseudorangeRateMetersPerSecond,
                receivedSvTimeNs = m.receivedSvTimeNanos,
                receivedSvTimeUncertaintyNs = m.receivedSvTimeUncertaintyNanos,
                state = m.state,
                timeOffsetNs = m.timeOffsetNanos,
                used = usedBySat[name to m.svid],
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
                val record = result.scanRecord ?: return
                val address = result.device?.address ?: return
                ble += parseBleAdvertisement(address, result.rssi, record.bytes)
            }
        }
        bleCallback = callback
        try {
            le.startScan(callback)
        } catch (_: SecurityException) {
            bleCallback = null
        }
    }

    private fun stopBle() {
        val callback = bleCallback ?: return
        try {
            scanner?.stopScan(callback)
        } catch (_: Throwable) {
        }
        bleCallback = null
    }
}
