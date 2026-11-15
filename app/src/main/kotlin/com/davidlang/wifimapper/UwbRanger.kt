package com.davidlang.wifimapper

import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.ParcelUuid
import androidx.core.uwb.RangingParameters
import androidx.core.uwb.RangingResult
import androidx.core.uwb.UwbDevice
import androidx.core.uwb.UwbManager
import androidx.core.uwb.UwbComplexChannel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID

/**
 * Ranging session on the public UWB API. BLE advertisements carry the out-of-band
 * parameters: address, complex channel, session id, and the 8-byte static STS key.
 * A peer is another phone running this app, or a FiRa MAC 1.3 device that advertises
 * that same blob. The Wi-Fi scan does not wait for this.
 */
class UwbRanger(
    private val context: Context,
    private val deviceId: String,
    private val onState: (Boolean) -> Unit,
    private val onResult: (UwbSighting) -> Unit,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val random = SecureRandom()
    private val service = ParcelUuid(UUID.fromString("6f0e1a40-8c3d-4b2e-9f10-0a7b6c5d4e3f"))
    private val hash = MessageDigest.getInstance("SHA-256").digest(deviceId.toByteArray(Charsets.UTF_8)).copyOf(8)
    private val tie = random.nextInt(256)
    @Volatile private var stopped = false
    private var advertised: ByteArray? = null
    private var phase = UNDECIDED
    private var sessionId = 0
    private var sessionKey = ByteArray(8)
    private var rangingJob: Job? = null
    private val peers = LinkedHashSet<String>()

    fun start() {
        scope.launch { run() }
    }

    fun stop() {
        stopped = true
        rangingJob?.cancel()
        scope.cancel()
        stopBle()
    }

    private suspend fun run() {
        val manager = try {
            UwbManager.createInstance(context)
        } catch (_: Throwable) {
            onState(false)
            return
        }
        val available = try {
            manager.isAvailable()
        } catch (_: Throwable) {
            false
        }
        if (stopped || !available) {
            onState(false)
            return
        }
        onState(false)
        startBle(hello())
        // Peer handling continues on scan callbacks until stop cancels the scope.
        kotlinx.coroutines.suspendCancellableCoroutine<Unit> { cont ->
            cont.invokeOnCancellation { stopBle() }
        }
    }

    private fun hello(): ByteArray {
        val bytes = ByteArray(20)
        bytes[0] = 'W'.code.toByte()
        bytes[1] = 'M'.code.toByte()
        bytes[2] = 1.toByte()
        bytes[3] = ROLE_HELLO.toByte()
        hash.copyInto(bytes, 4)
        bytes[12] = tie.toByte()
        return bytes
    }

    private fun controllerPayload(address: ByteArray, channel: Int, preamble: Int): ByteArray {
        val bytes = hello()
        bytes[3] = ROLE_CONTROLLER.toByte()
        writeInt(bytes, 4, sessionId)
        bytes[8] = channel.toByte()
        bytes[9] = preamble.toByte()
        address.copyInto(bytes, 10, 0, minOf(2, address.size))
        sessionKey.copyInto(bytes, 12)
        return bytes
    }

    private fun controleePayload(address: ByteArray): ByteArray {
        val bytes = hello()
        bytes[3] = ROLE_CONTROLEE.toByte()
        writeInt(bytes, 4, sessionId)
        address.copyInto(bytes, 10, 0, minOf(2, address.size))
        return bytes
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val data = result.scanRecord?.getServiceData(service) ?: return
            val parsed = parse(data) ?: return
            if (parsed.role == ROLE_HELLO && parsed.hash.contentEquals(hash) && parsed.tie == tie) return
            scope.launch { onPeer(parsed) }
        }
    }

    private suspend fun onPeer(parsed: Oob) {
        if (stopped) return
        when (parsed.role) {
            ROLE_CONTROLLER -> if (phase == UNDECIDED) becomeControlee(parsed)
            ROLE_CONTROLEE -> if (phase == CONTROLLER && parsed.sessionId == sessionId) addPeer(parsed.address)
            ROLE_HELLO -> if (phase == UNDECIDED && !rankLower(parsed.hash, parsed.tie)) becomeController()
        }
    }

    private suspend fun becomeController() {
        if (phase != UNDECIDED || stopped) return
        phase = CONTROLLER
        val manager = UwbManager.createInstance(context)
        val session = manager.controllerSessionScope()
        sessionId = random.nextInt(Int.MAX_VALUE - 1) + 1
        random.nextBytes(sessionKey)
        val channel = session.uwbComplexChannel
        refreshAdvertise(controllerPayload(session.localAddress.address, channel.channel, channel.preambleIndex))
        // Ranging starts when a controlee advertises its address.
        controllerSession = session
        controllerChannel = channel
    }

    private var controllerSession: androidx.core.uwb.UwbControllerSessionScope? = null
    private var controllerChannel: UwbComplexChannel? = null

    private suspend fun addPeer(address: ByteArray) {
        val hex = address.joinToString(":") { "%02x".format(it) }
        if (!peers.add(hex)) return
        val session = controllerSession ?: return
        val channel = controllerChannel ?: return
        if (rangingJob == null) {
            startRanging(session, listOf(address), channel, controller = true)
        } else {
            try {
                session.addControlee(androidx.core.uwb.UwbAddress(address))
            } catch (_: Throwable) {
            }
        }
    }

    private suspend fun becomeControlee(parsed: Oob) {
        if (phase != UNDECIDED || stopped) return
        phase = CONTROLEE
        sessionId = parsed.sessionId
        sessionKey = parsed.key
        val manager = UwbManager.createInstance(context)
        val session = manager.controleeSessionScope()
        refreshAdvertise(controleePayload(session.localAddress.address))
        val channel = UwbComplexChannel(parsed.channel, parsed.preamble)
        startRanging(session, listOf(parsed.address), channel, controller = false)
    }

    private fun startRanging(
        session: androidx.core.uwb.UwbClientSessionScope,
        peers: List<ByteArray>,
        channel: UwbComplexChannel,
        controller: Boolean,
    ) {
        val params = RangingParameters(
            RangingParameters.CONFIG_MULTICAST_DS_TWR,
            sessionId,
            0,
            sessionKey,
            null,
            if (controller) channel else channel,
            peers.map { UwbDevice.createForAddress(it) },
            RangingParameters.RANGING_UPDATE_RATE_AUTOMATIC,
        )
        onState(true)
        rangingJob = scope.launch {
            try {
                session.prepareSession(params).collect { result ->
                    if (result is RangingResult.RangingResultPosition) {
                        val position = result.position
                        onResult(
                            UwbSighting(
                                address = result.device.address.toString(),
                                distanceM = position.distance?.value?.toDouble(),
                                azimuthDeg = position.azimuth?.value?.toDouble(),
                                elevationDeg = position.elevation?.value?.toDouble(),
                            ),
                        )
                    }
                }
            } catch (_: Throwable) {
                if (!stopped) onState(false)
            }
        }
    }

    private fun rankLower(peerHash: ByteArray, peerTie: Int): Boolean {
        for (i in peerHash.indices) {
            val c = (peerHash[i].toInt() and 0xff) - (hash[i].toInt() and 0xff)
            if (c < 0) return true
            if (c > 0) return false
        }
        return peerTie < tie
    }

    private fun startBle(payload: ByteArray) {
        val manager = context.getSystemService(BluetoothManager::class.java) ?: return
        val adapter = try {
            manager.adapter
        } catch (_: Throwable) {
            null
        } ?: return
        val advertiser = try {
            adapter.bluetoothLeAdvertiser
        } catch (_: SecurityException) {
            null
        }
        val scanner = try {
            adapter.bluetoothLeScanner
        } catch (_: SecurityException) {
            null
        }
        refreshAdvertise(payload, advertiser)
        if (scanner != null) {
            val filters = listOf(ScanFilter.Builder().setServiceUuid(service).build())
            val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
            try {
                scanner.startScan(filters, settings, scanCallback)
            } catch (_: SecurityException) {
            }
        }
        this.scanner = scanner
        this.advertiser = advertiser
    }

    private var scanner: android.bluetooth.le.BluetoothLeScanner? = null
    private var advertiser: android.bluetooth.le.BluetoothLeAdvertiser? = null

    private fun refreshAdvertise(payload: ByteArray, advertiser: android.bluetooth.le.BluetoothLeAdvertiser? = this.advertiser) {
        if (advertised != null && advertised.contentEquals(payload)) return
        val target = advertiser ?: return
        try {
            target.stopAdvertising(advertiseCallback)
        } catch (_: Throwable) {
        }
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
            .setConnectable(false)
            .build()
        val data = AdvertiseData.Builder().addServiceUuid(service).setIncludeDeviceName(false).build()
        val response = AdvertiseData.Builder().addServiceData(service, payload).build()
        try {
            target.startAdvertising(settings, data, response, advertiseCallback)
            advertised = payload
        } catch (_: SecurityException) {
        }
    }

    private val advertiseCallback = object : AdvertiseCallback() {}

    private fun stopBle() {
        try {
            advertiser?.stopAdvertising(advertiseCallback)
        } catch (_: Throwable) {
        }
        try {
            scanner?.stopScan(scanCallback)
        } catch (_: Throwable) {
        }
    }

    private fun parse(bytes: ByteArray): Oob? {
        if (bytes.size < 20) return null
        if (bytes[0] != 'W'.code.toByte() || bytes[1] != 'M'.code.toByte() || bytes[2] != 1.toByte()) return null
        val role = bytes[3].toInt() and 0xff
        if (role == ROLE_HELLO) {
            return Oob(role, bytes.copyOfRange(4, 12), bytes[12].toInt() and 0xff, 0, 0, 0, ByteArray(0), ByteArray(8))
        }
        val sid = readInt(bytes, 4)
        val address = bytes.copyOfRange(10, 12)
        if (role == ROLE_CONTROLEE) return Oob(role, ByteArray(0), 0, sid, 0, 0, address, ByteArray(8))
        if (role == ROLE_CONTROLLER) {
            return Oob(
                role,
                ByteArray(0),
                0,
                sid,
                bytes[8].toInt() and 0xff,
                bytes[9].toInt() and 0xff,
                address,
                bytes.copyOfRange(12, 20),
            )
        }
        return null
    }

    private fun writeInt(bytes: ByteArray, at: Int, value: Int) {
        bytes[at] = (value ushr 24).toByte()
        bytes[at + 1] = (value ushr 16).toByte()
        bytes[at + 2] = (value ushr 8).toByte()
        bytes[at + 3] = value.toByte()
    }

    private fun readInt(bytes: ByteArray, at: Int): Int {
        return ((bytes[at].toInt() and 0xff) shl 24) or
            ((bytes[at + 1].toInt() and 0xff) shl 16) or
            ((bytes[at + 2].toInt() and 0xff) shl 8) or
            (bytes[at + 3].toInt() and 0xff)
    }

    private class Oob(
        val role: Int,
        val hash: ByteArray,
        val tie: Int,
        val sessionId: Int,
        val channel: Int,
        val preamble: Int,
        val address: ByteArray,
        val key: ByteArray,
    )

    companion object {
        private const val UNDECIDED = 0
        private const val CONTROLLER = 1
        private const val CONTROLEE = 2
        private const val ROLE_HELLO = 0
        private const val ROLE_CONTROLLER = 1
        private const val ROLE_CONTROLEE = 2
    }
}
