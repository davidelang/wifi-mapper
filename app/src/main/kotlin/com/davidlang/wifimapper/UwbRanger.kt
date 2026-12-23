package com.davidlang.wifimapper

import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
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
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.CancellationException

/** First 8 bytes of SHA-256 of [deviceId]. The BLE hello and a phone venue `uwb` use this. */
internal fun deviceHelloHashBytes(deviceId: String): ByteArray {
    return MessageDigest.getInstance("SHA-256").digest(deviceId.toByteArray(Charsets.UTF_8)).copyOf(8)
}

/** [deviceHelloHashBytes] as 16 lowercase hex digits. Stable until app data is cleared. */
internal fun deviceHelloHash(deviceId: String): String {
    return deviceHelloHashBytes(deviceId).joinToString("") { "%02x".format(it) }
}

/**
 * Walk id for one phone range: the hello hash learned for this session address.
 * A missing hash is not replaced with the session address.
 */
internal fun phoneWalkAddress(sessionAddress: String, helloBySession: Map<String, String>): String? {
    val hello = helloBySession[sessionAddress] ?: return null
    if (hello.isEmpty()) return null
    return hello
}

/** One phone range held until the hello hash for its session address is known. */
internal data class HeldPhoneRange(
    val distanceM: Double?,
    val azimuthDeg: Double?,
    val elevationDeg: Double?,
)

/** Ranges whose hello hash just became known. [hello] is the walk id, not the session address. */
internal class ReleasedPhoneRanges(
    val session: String,
    val hello: String,
    val ranges: List<HeldPhoneRange>,
)

/**
 * Hello hash of a peer, by BLE advertiser and by UWB session address.
 * The session advert and the hello can arrive in either order. A range that arrives
 * before the hash is held and then released with that hash. The session address is not a walk id.
 * Every read and write takes the same lock.
 */
internal class PhoneHelloBook {
    private val lock = Any()
    private val hashByBle = HashMap<String, String>()
    private val sessionsByBle = HashMap<String, LinkedHashSet<String>>()
    private val hashByUwb = HashMap<String, String>()
    private val waiting = HashMap<String, ArrayList<HeldPhoneRange>>()

    /** Store the hello and release every range already held for this radio's session addresses. */
    fun noteHello(ble: String, hash: String): List<ReleasedPhoneRanges> {
        if (hash.isEmpty()) return emptyList()
        synchronized(lock) {
            hashByBle[ble] = hash
            val sessions = sessionsByBle[ble] ?: return emptyList()
            val released = ArrayList<ReleasedPhoneRanges>()
            for (session in sessions) {
                hashByUwb[session] = hash
                val held = waiting.remove(session) ?: continue
                if (held.isEmpty()) continue
                released += ReleasedPhoneRanges(session, hash, held.toList())
            }
            return released
        }
    }

    /** Remember this session address. A hello already seen for the radio releases ranges held for it. */
    fun noteSession(ble: String, session: String): List<ReleasedPhoneRanges> {
        if (session.isEmpty()) return emptyList()
        synchronized(lock) {
            sessionsByBle.getOrPut(ble) { LinkedHashSet() }.add(session)
            val hash = hashByBle[ble] ?: return emptyList()
            hashByUwb[session] = hash
            val held = waiting.remove(session) ?: return emptyList()
            if (held.isEmpty()) return emptyList()
            return listOf(ReleasedPhoneRanges(session, hash, held.toList()))
        }
    }

    /**
     * The hello hash for [session]. A missing hash keeps [range] until [noteHello] or [noteSession].
     * The session address is never returned in its place.
     */
    fun takeHash(session: String, range: HeldPhoneRange): String? {
        synchronized(lock) {
            val hello = phoneWalkAddress(session, hashByUwb)
            if (hello == null) {
                waiting.getOrPut(session) { ArrayList() }.add(range)
                return null
            }
            return hello
        }
    }

    fun isWaiting(session: String): Boolean = synchronized(lock) {
        waiting[session]?.isNotEmpty() == true
    }

    fun clear() {
        synchronized(lock) {
            hashByBle.clear()
            sessionsByBle.clear()
            hashByUwb.clear()
            waiting.clear()
        }
    }

    /** Hello hashes already learned for these session addresses. A session with no hash is omitted. */
    fun helloFor(session: String): String? = synchronized(lock) {
        hashByUwb[session]?.takeIf { it.isNotEmpty() }
    }

    fun hellosFor(sessions: Collection<String>): Set<String> = synchronized(lock) {
        val found = HashSet<String>()
        for (session in sessions) {
            val hello = hashByUwb[session] ?: continue
            if (hello.isNotEmpty()) found += hello
        }
        found
    }
}

/**
 * Azimuth and elevation support from a client scope.
 * Does not call prepareSession and does not keep the scope for [UwbRanger].
 * No radio, an unavailable service, or a thrown read returns null. It does not report false.
 */
internal fun uwbAngleSupport(context: Context): Pair<Boolean, Boolean>? {
    if (Build.VERSION.SDK_INT < 31) return null
    val present = try {
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_UWB)
    } catch (_: Throwable) {
        return null
    }
    if (!present) return null
    return try {
        val caps = runBlocking {
            AppClock.withTimeout(3_000L) {
                UwbManager.createInstance(context).clientSessionScope().rangingCapabilities
            }
        }
        caps.isAzimuthalAngleSupported to caps.isElevationAngleSupported
    } catch (_: Throwable) {
        null
    }
}

/**
 * Ranging session on the public UWB API. BLE advertisements carry the out-of-band
 * parameters: address, complex channel, session id, and the 8-byte static STS key.
 * A peer is another phone running this app, or a FiRa MAC 1.3 device that advertises
 * that same blob. With no walk this phone advertises answer-only and does not become controller.
 * A walk also probes.
 * The Wi-Fi scan waits for this cycle's results alongside RTT.
 */
class UwbRanger(
    private val context: Context,
    private val deviceId: String,
    private val onState: (Boolean) -> Unit,
    private val onResult: (UwbSighting) -> Unit,
    private val onProbeDone: (String) -> Unit = {},
    private val onPeerGone: (String) -> Unit = {},
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val closeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val random = SecureRandom()
    /** 16-bit carrier. A 128-bit service-data UUID plus the 20-byte blob is 38 bytes, and legacy advertising rejects a packet over 31. */
    private val serviceData = ParcelUuid(UUID.fromString("00006f0e-0000-1000-8000-00805f9b34fb"))
    private val hash = deviceHelloHashBytes(deviceId)
    private val tie = random.nextInt(256)
    @Volatile private var stopped = false
    /** True only while a walk wants this phone to probe. Otherwise it answers and does not become controller. */
    @Volatile private var probing = false
    private val advertiseLock = Any()
    private val sessionLock = Any()
    private var advertised: ByteArray? = null
    private var waiting: ByteArray? = null
    private var failedAdvertise: ByteArray? = null
    private var advertiseFailures = 0
    private var advertiseEpoch = 0
    private var activeCallback: AdvertiseCallback? = null
    @Volatile private var phase = UNDECIDED
    @Volatile private var sessionId = 0
    private var sessionKey = ByteArray(8)
    private var rangingJob: Job? = null
    private var noRangeJob: Job? = null
    private var sessionGen = 0
    @Volatile private var lastDistanceMs = 0L
    /** Error close, or a throw while opening. Zero lets [onPeer] open a session at once. */
    @Volatile private var errorCloseMs = 0L
    private class UwbPeer(var misses: Int, var lastAdvertMs: Long)
    private val peers = LinkedHashMap<String, UwbPeer>()
    /** Hello hash by BLE advertiser and by session address. Ranges wait here until the hash is known. */
    private val phoneIds = PhoneHelloBook()

    /** Session addresses still inside the advert window and under the miss limit. The scan waits on these. */
    fun peerAddresses(nowMs: Long = AppClock.monoMs()): Set<String> = synchronized(peers) {
        dropStale(nowMs)
        peers.keys.toSet()
    }

    /**
     * Hello hashes of the peers [peerAddresses] would return.
     * A peer whose hash is not known yet is omitted. This is the live-anchor id.
     */
    fun peerHelloHashes(nowMs: Long = AppClock.monoMs()): Set<String> {
        val sessions = peerAddresses(nowMs)
        return phoneIds.hellosFor(sessions)
    }

    /** A hit resets the miss count. Three misses, or advert silence, drops the peer. */
    fun noteRound(heard: Set<String>, nowMs: Long = AppClock.monoMs()) {
        val heardSet = heard.map { it.lowercase() }.toSet()
        synchronized(peers) {
            for ((address, peer) in peers) {
                peer.misses = uwbMissesAfterRound(peer.misses, address.lowercase() in heardSet)
            }
            dropStale(nowMs)
        }
    }

    private fun dropStale(nowMs: Long) {
        val gone = peers.filter { (_, peer) ->
            uwbDropped(false, peer.misses, peer.lastAdvertMs, nowMs)
        }.keys.toList()
        for (address in gone) forgetPeer(address)
    }

    private fun forgetPeer(address: String) {
        peers.remove(address)
        val hello = phoneIds.helloFor(address)
        if (!hello.isNullOrEmpty()) onPeerGone(hello)
    }

    private fun noteDisconnect(address: String) {
        synchronized(peers) { forgetPeer(address) }
    }

    private fun touchAdvert(address: String, nowMs: Long) {
        val peer = peers[address]
        if (peer == null) peers[address] = UwbPeer(0, nowMs) else peer.lastAdvertMs = nowMs
    }

    fun start() {
        AppClock.launch(scope) { run() }
    }

    /**
     * A walk turns probing on. While idle, that advertises a hello.
     * Stopping the walk turns probing off. While idle, that advertises answer-only.
     * A controller session is dropped, and the advert after it is answer-only.
     */
    fun setProbing(on: Boolean) {
        val drop = synchronized(sessionLock) {
            probing = on
            if (!on && phase == CONTROLLER) {
                true
            } else if (phase == UNDECIDED && !stopped) {
                refreshAdvertise(idlePayload())
                false
            } else {
                false
            }
        }
        if (!drop) return
        try {
            AppClock.launch(scope) { dropControllerRole() }
        } catch (_: Throwable) {
        }
    }

    fun stop() {
        stopped = true
        phoneIds.clear()
        val closeGen = synchronized(sessionLock) {
            val hadRanging = rangingJob != null
            rangingJob?.cancel()
            noRangeJob?.cancel()
            rangingJob = null
            noRangeJob = null
            phase = UNDECIDED
            if (!hadRanging && (controllerSession != null || controleeSession != null)) {
                sessionGen += 1
                sessionGen
            } else {
                controllerSession = null
                controleeSession = null
                controllerChannel = null
                controleeChannel = null
                null
            }
        }
        if (closeGen != null) {
            val gen = closeGen
            try {
                AppClock.launch(closeScope) {
                    try {
                        endSession(gen, "abandoned")
                    } catch (_: Throwable) {
                    }
                }
            } catch (_: Throwable) {
            }
        } else {
            synchronized(sessionLock) {
                controllerSession = null
                controleeSession = null
                controllerChannel = null
                controleeChannel = null
            }
        }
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
        startBle()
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

    /** Idle advert. Not a hello: a probing peer takes controller without the tie-break. The hash is the same 8 bytes. */
    private fun answer(): ByteArray {
        val bytes = hello()
        bytes[3] = ROLE_ANSWER.toByte()
        return bytes
    }

    /** Caller holds [sessionLock]. Hello while probing, answer-only otherwise. */
    private fun idlePayload(): ByteArray = if (probing) hello() else answer()

    private fun hashRole(role: Int): Boolean = role == ROLE_HELLO || role == ROLE_ANSWER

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
            val data = result.scanRecord?.getServiceData(serviceData) ?: return
            val parsed = parse(data) ?: return
            if (hashRole(parsed.role) && parsed.hash.contentEquals(hash) && parsed.tie == tie) return
            val ble = result.device.address
            val released = ArrayList<ReleasedPhoneRanges>()
            if (hashRole(parsed.role) && parsed.hash.isNotEmpty()) {
                val hello = parsed.hash.joinToString("") { "%02x".format(it) }
                released += phoneIds.noteHello(ble, hello)
            }
            if (parsed.address.size >= 2) {
                val session = androidx.core.uwb.UwbAddress(parsed.address).toString()
                released += phoneIds.noteSession(ble, session)
            }
            for (item in released) publishPhone(item)
            AppClock.launch(scope) { onPeer(parsed) }
        }
    }

    private suspend fun onPeer(parsed: Oob) {
        if (stopped) return
        if (parsed.address.size >= 2) {
            val hex = androidx.core.uwb.UwbAddress(parsed.address).toString()
            synchronized(peers) {
                if (peers.containsKey(hex)) touchAdvert(hex, AppClock.monoMs())
            }
        }
        val held = errorCloseHeld(AppClock.monoMs())
        when (parsed.role) {
            ROLE_CONTROLLER -> if (uwbTakeControlee(phase == UNDECIDED, held)) becomeControlee(parsed)
            ROLE_CONTROLEE -> if (probing && phase == CONTROLLER && parsed.sessionId == sessionId) addPeer(parsed.address)
            ROLE_HELLO -> if (uwbTakeController(probing, phase == UNDECIDED, held, rankLower(parsed.hash, parsed.tie))) {
                becomeController()
            }
            ROLE_ANSWER -> if (uwbTakeAnswer(probing, phase == UNDECIDED, held)) becomeController()
        }
    }

    /** True until [UWB_NO_RANGE_MS] has passed since [errorCloseMs]. A zero mark does not hold. */
    private fun errorCloseHeld(nowMs: Long): Boolean {
        val mark = errorCloseMs
        return mark != 0L && nowMs - mark < UWB_NO_RANGE_MS
    }

    private suspend fun becomeController() {
        synchronized(sessionLock) {
            if (!probing || phase != UNDECIDED || stopped || errorCloseHeld(AppClock.monoMs())) return
            phase = CONTROLLER
        }
        var abandonGen: Int? = null
        var cancelSession: androidx.core.uwb.UwbControllerSessionScope? = null
        var cancelChannel: UwbComplexChannel? = null
        var cancelSid = 0
        var cancelKey = ByteArray(8)
        val payload = try {
            val session = UwbManager.createInstance(context).controllerSessionScope()
            val sid = random.nextInt(Int.MAX_VALUE - 1) + 1
            val key = ByteArray(8)
            random.nextBytes(key)
            val channel = session.uwbComplexChannel
            cancelSession = session
            cancelChannel = channel
            cancelSid = sid
            cancelKey = key
            synchronized(sessionLock) {
                if (stopped || !probing || phase != CONTROLLER) {
                    sessionId = sid
                    sessionKey = key
                    controllerSession = session
                    controllerChannel = channel
                    sessionGen += 1
                    abandonGen = sessionGen
                    null
                } else {
                    sessionId = sid
                    sessionKey = key
                    controllerSession = session
                    controllerChannel = channel
                    val built = controllerPayload(session.localAddress.address, channel.channel, channel.preambleIndex)
                    // Still probing, and still holding the lock a walk stop has to take before it advertises.
                    refreshAdvertise(built)
                    built
                }
            }
        } catch (t: Throwable) {
            val open = cancelSession
            val openChannel = cancelChannel
            if (open != null && openChannel != null) {
                launchCloseOpenSession(open, openChannel, cancelSid, cancelKey, emptyList())
            }
            failOpen(t.javaClass.simpleName)
            if (t is CancellationException) throw t
            return
        }
        if (abandonGen != null) {
            launchAbandonedClose(abandonGen!!)
            return
        }
        if (payload == null && !probing) dropControllerRole()
    }

    /** Leaves a controller session when probing has stopped. A stopped ranger does not advertise again. */
    private suspend fun dropControllerRole() {
        val gen = synchronized(sessionLock) {
            if (probing || phase != CONTROLLER) return
            sessionGen
        }
        endSession(gen, "answer only")
    }

    private var controllerSession: androidx.core.uwb.UwbControllerSessionScope? = null
    private var controleeSession: androidx.core.uwb.UwbControleeSessionScope? = null
    private var controllerChannel: UwbComplexChannel? = null
    private var controleeChannel: UwbComplexChannel? = null

    private suspend fun addPeer(address: ByteArray) {
        val hex = androidx.core.uwb.UwbAddress(address).toString()
        var session: androidx.core.uwb.UwbControllerSessionScope? = null
        var channel: UwbComplexChannel? = null
        var start = false
        var extra = false
        synchronized(sessionLock) {
            val live = controllerSession
            val liveChannel = controllerChannel
            if (live == null || liveChannel == null) return@synchronized
            session = live
            channel = liveChannel
            val added = synchronized(peers) {
                val existing = peers[hex]
                if (existing == null) {
                    peers[hex] = UwbPeer(0, AppClock.monoMs())
                    true
                } else {
                    existing.lastAdvertMs = AppClock.monoMs()
                    false
                }
            }
            start = added && rangingJob == null
            extra = added && rangingJob != null
        }
        val liveSession = session ?: return
        val liveChannel = channel ?: return
        if (start) {
            startRanging(liveSession, listOf(address), liveChannel, controller = true)
        } else if (extra) {
            try {
                liveSession.addControlee(androidx.core.uwb.UwbAddress(address))
            } catch (_: Throwable) {
            }
        }
    }

    private suspend fun becomeControlee(parsed: Oob) {
        synchronized(sessionLock) {
            if (phase != UNDECIDED || stopped || errorCloseHeld(AppClock.monoMs())) return
            phase = CONTROLEE
            sessionId = parsed.sessionId
            sessionKey = parsed.key
        }
        val session: androidx.core.uwb.UwbControleeSessionScope
        val channel: UwbComplexChannel
        val payload: ByteArray
        var abandonGen: Int? = null
        var cancelSession: androidx.core.uwb.UwbControleeSessionScope? = null
        var cancelChannel: UwbComplexChannel? = null
        var cancelSid = 0
        var cancelKey = ByteArray(8)
        try {
            val opened = UwbManager.createInstance(context).controleeSessionScope()
            val openedChannel = UwbComplexChannel(parsed.channel, parsed.preamble)
            cancelSession = opened
            cancelChannel = openedChannel
            synchronized(sessionLock) {
                cancelSid = sessionId
                cancelKey = sessionKey.copyOf()
            }
            val openedPayload = synchronized(sessionLock) {
                if (stopped || phase != CONTROLEE) {
                    controleeSession = opened
                    controleeChannel = openedChannel
                    sessionGen += 1
                    abandonGen = sessionGen
                    null
                } else {
                    controleeSession = opened
                    controleeChannel = openedChannel
                    controleePayload(opened.localAddress.address)
                }
            }
            if (abandonGen != null) {
                launchAbandonedClose(abandonGen!!)
                return
            }
            if (openedPayload == null) return
            session = opened
            channel = openedChannel
            payload = openedPayload
        } catch (t: Throwable) {
            val open = cancelSession
            val openChannel = cancelChannel
            if (open != null && openChannel != null) {
                launchCloseOpenSession(open, openChannel, cancelSid, cancelKey, listOf(parsed.address))
            }
            failOpen(t.javaClass.simpleName)
            if (t is CancellationException) throw t
            return
        }
        refreshAdvertise(payload)
        startRanging(session, listOf(parsed.address), channel, controller = false)
    }

    /**
     * Creating the platform session threw. Drop the half-open role, advertise the idle role,
     * and hold [onPeer] for [UWB_NO_RANGE_MS]. A stopped ranger only clears the phase.
     */
    private fun failOpen(reason: String) {
        val recover = synchronized(sessionLock) {
            val opening = phase == CONTROLLER || phase == CONTROLEE
            if (!opening) return@synchronized false
            controllerSession = null
            controleeSession = null
            controllerChannel = null
            controleeChannel = null
            sessionId = 0
            sessionKey = ByteArray(8)
            if (!stopped) errorCloseMs = AppClock.monoMs()
            phase = UNDECIDED
            if (!stopped) refreshAdvertise(idlePayload())
            !stopped
        }
        if (!recover) return
        Log.i("WifiMapper", "uwb close reason=$reason")
        Log.i("WifiMapper", "uwb re-pair")
    }

    /** Store each held range under its hello hash, then mark that session's probe done. */
    private fun publishPhone(released: ReleasedPhoneRanges) {
        for (range in released.ranges) {
            onResult(
                UwbSighting(
                    address = released.hello,
                    distanceM = range.distanceM,
                    azimuthDeg = range.azimuthDeg,
                    elevationDeg = range.elevationDeg,
                ),
            )
        }
        if (released.ranges.isNotEmpty()) onProbeDone(released.session)
    }

    /** A failure or disconnect ends the wait unless a range is still held for the hello hash. */
    private fun finishProbe(sessionAddress: String) {
        if (!phoneIds.isWaiting(sessionAddress)) onProbeDone(sessionAddress)
    }

    private fun startRanging(
        session: androidx.core.uwb.UwbClientSessionScope,
        peers: List<ByteArray>,
        channel: UwbComplexChannel,
        controller: Boolean,
    ) {
        val rangingSid: Int
        val rangingKey: ByteArray
        synchronized(sessionLock) {
            rangingSid = sessionId
            rangingKey = sessionKey.copyOf()
        }
        val params = RangingParameters(
            RangingParameters.CONFIG_MULTICAST_DS_TWR,
            rangingSid,
            0,
            rangingKey,
            null,
            if (controller) channel else channel,
            peers.map { UwbDevice.createForAddress(it) },
            RangingParameters.RANGING_UPDATE_RATE_AUTOMATIC,
        )
        val gen = synchronized(sessionLock) {
            if (stopped) return@synchronized null
            if (controller) {
                if (phase != CONTROLLER) return@synchronized null
                controllerSession = session as androidx.core.uwb.UwbControllerSessionScope
                controllerChannel = channel
            } else {
                if (phase != CONTROLEE) return@synchronized null
                controleeSession = session as androidx.core.uwb.UwbControleeSessionScope
                controleeChannel = channel
            }
            sessionGen += 1
            sessionGen
        } ?: run {
            if (stopped) {
                try {
                    AppClock.launch(closeScope) {
                        closeOpenSession(session, channel, rangingSid, rangingKey, peers)
                    }
                } catch (_: Throwable) {
                }
            }
            return
        }
        val role = if (controller) "controller" else "controlee"
        Log.i(
            "WifiMapper",
            "uwb open role=$role channel=${channel.channel} preamble=${channel.preambleIndex} session=$sessionId",
        )
        onState(true)
        lastDistanceMs = AppClock.monoMs()
        val job = AppClock.launch(scope) {
            try {
                session.prepareSession(params).collect { result ->
                    when (result) {
                        is RangingResult.RangingResultPosition -> {
                            val position = result.position
                            if (position.distance != null) lastDistanceMs = AppClock.monoMs()
                            val sessionAddress = result.device.address.toString()
                            val held = HeldPhoneRange(
                                distanceM = position.distance?.value?.toDouble(),
                                azimuthDeg = position.azimuth?.value?.let(::uwbAzimuthToDegrees),
                                elevationDeg = position.elevation?.value?.toDouble(),
                            )
                            val hello = phoneIds.takeHash(sessionAddress, held)
                            if (hello != null) {
                                publishPhone(ReleasedPhoneRanges(sessionAddress, hello, listOf(held)))
                            }
                        }
                        is RangingResult.RangingResultFailure -> finishProbe(result.device.address.toString())
                        is RangingResult.RangingResultPeerDisconnected -> {
                            val address = result.device.address.toString()
                            noteDisconnect(address)
                            finishProbe(address)
                        }
                        is RangingResult.RangingResultInitialized -> Unit
                    }
                }
                endSession(gen, "flow ended")
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                endSession(gen, t.javaClass.simpleName)
            }
        }
        synchronized(sessionLock) {
            if (stopped || sessionGen != gen) {
                job.cancel()
                return
            }
            rangingJob = job
        }
        watchNoRange(gen)
    }

    /** Fifteen seconds from the last distance, then the same re-pair as a closed flow. */
    private fun watchNoRange(gen: Int) {
        val job = AppClock.launch(scope) {
            while (true) {
                val mark = lastDistanceMs
                val wait = UWB_NO_RANGE_MS - (AppClock.monoMs() - mark)
                if (wait > 0L) AppClock.delay(wait)
                if (uwbNoRange(lastDistanceMs, AppClock.monoMs())) {
                    endSession(gen, "no range")
                    return@launch
                }
            }
        }
        val drop = synchronized(sessionLock) {
            if (stopped || sessionGen != gen) {
                true
            } else {
                val previous = noRangeJob
                noRangeJob = job
                previous?.cancel()
                false
            }
        }
        if (drop) job.cancel()
    }

    /**
     * Clears the one session, joins the old ranging job, and advertises hello or answer-only.
     * [phase] stays [CLOSING] until that advert is out, then becomes [UNDECIDED].
     * "flow ended", "no range", and "answer only" let [onPeer] open a session at once. Any other reason
     * writes [errorCloseMs] so [onPeer] waits [UWB_NO_RANGE_MS]. Opening the phase sooner
     * lets a scan start a session on the peer's stale advert while the old job is still
     * closing, and this advert then replaces that session's advert. Advertising keeps
     * running; scanning was never stopped.
     */
    private fun launchAbandonedClose(gen: Int) {
        try {
            AppClock.launch(closeScope) {
                try {
                    endSession(gen, "abandoned")
                } catch (_: Throwable) {
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun launchCloseOpenSession(
        session: androidx.core.uwb.UwbClientSessionScope,
        channel: UwbComplexChannel,
        sid: Int,
        key: ByteArray,
        peers: List<ByteArray>,
    ) {
        try {
            AppClock.launch(closeScope) {
                try {
                    closeOpenSession(session, channel, sid, key, peers)
                } catch (_: Throwable) {
                }
            }
        } catch (_: Throwable) {
        }
    }

    /** Ends ranging through [prepareSession]'s close path when no ranging job is running yet. */
    private suspend fun closeOpenSession(
        session: androidx.core.uwb.UwbClientSessionScope,
        channel: UwbComplexChannel,
        sid: Int,
        key: ByteArray,
        peers: List<ByteArray>,
    ) {
        val params = RangingParameters(
            RangingParameters.CONFIG_MULTICAST_DS_TWR,
            sid,
            0,
            key,
            null,
            channel,
            peers.map { UwbDevice.createForAddress(it) },
            RangingParameters.RANGING_UPDATE_RATE_AUTOMATIC,
        )
        try {
            coroutineScope {
                val job = launch {
                    try {
                        session.prepareSession(params).collect { result ->
                            when (result) {
                                is RangingResult.RangingResultInitialized,
                                is RangingResult.RangingResultFailure,
                                -> coroutineContext[Job]?.cancel()
                                else -> Unit
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    }
                }
                AppClock.join(job)
            }
        } catch (t: CancellationException) {
            throw t
        } catch (_: Throwable) {
        }
    }

    private suspend fun endSession(gen: Int, reason: String) {
        var job: Job? = null
        var watch: Job? = null
        var cleared = false
        var orphan: androidx.core.uwb.UwbClientSessionScope? = null
        var orphanChannel: UwbComplexChannel? = null
        var orphanSid = 0
        var orphanKey = ByteArray(8)
        synchronized(sessionLock) {
            if (sessionGen != gen) return@synchronized
            orphan = controllerSession ?: controleeSession
            orphanChannel = if (controllerSession != null) controllerChannel else controleeChannel
            orphanSid = sessionId
            orphanKey = sessionKey.copyOf()
            sessionGen += 1
            phase = CLOSING
            controllerSession = null
            controleeSession = null
            controllerChannel = null
            controleeChannel = null
            sessionId = 0
            sessionKey = ByteArray(8)
            job = rangingJob
            rangingJob = null
            watch = noRangeJob
            noRangeJob = null
            synchronized(peers) { peers.clear() }
            if (reason != "flow ended" && reason != "no range" && reason != "answer only" && reason != "abandoned") {
                errorCloseMs = AppClock.monoMs()
            }
            cleared = true
        }
        if (!cleared) return
        val ranging = job
        val waiting = watch
        Log.i("WifiMapper", "uwb close reason=$reason")
        onState(false)
        val current = kotlin.coroutines.coroutineContext[Job]
        if (waiting != null && waiting != current) waiting.cancel()
        if (ranging != null && ranging != current) {
            ranging.cancel()
            try {
                AppClock.join(ranging)
            } catch (_: CancellationException) {
            }
        } else {
            val open = orphan
            val openChannel = orphanChannel
            if (open != null && openChannel != null) {
                closeOpenSession(open, openChannel, orphanSid, orphanKey, emptyList())
            }
        }
        if (stopped) return
        Log.i("WifiMapper", "uwb re-pair")
        synchronized(sessionLock) {
            if (stopped || phase != CLOSING) return
            try {
                refreshAdvertise(idlePayload())
            } finally {
                if (!stopped && phase == CLOSING) phase = UNDECIDED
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

    private fun startBle() {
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
        synchronized(sessionLock) {
            this.advertiser = advertiser
            refreshAdvertise(idlePayload(), advertiser)
        }
        if (scanner != null) {
            val wm = byteArrayOf('W'.code.toByte(), 'M'.code.toByte())
            val filters = listOf(ScanFilter.Builder().setServiceData(serviceData, wm).build())
            val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
            try {
                scanner.startScan(filters, settings, scanCallback)
            } catch (_: SecurityException) {
            }
        }
        this.scanner = scanner
    }

    private var scanner: android.bluetooth.le.BluetoothLeScanner? = null
    private var advertiser: android.bluetooth.le.BluetoothLeAdvertiser? = null

    /** Caller holds [sessionLock]. A failed start must not replay a role the walk has already left. */
    private fun advertStillCurrent(payload: ByteArray): Boolean {
        if (payload.size < 4) return false
        return when (payload[3].toInt() and 0xff) {
            ROLE_CONTROLLER -> probing && phase == CONTROLLER
            ROLE_CONTROLEE -> phase == CONTROLEE
            ROLE_HELLO -> probing && phase == UNDECIDED
            ROLE_ANSWER -> !probing && phase == UNDECIDED
            else -> false
        }
    }

    private fun refreshAdvertise(payload: ByteArray, advertiser: android.bluetooth.le.BluetoothLeAdvertiser? = this.advertiser) {
        if (stopped) return
        val target = advertiser ?: return
        val epoch: Int
        val callback: AdvertiseCallback
        val previous: AdvertiseCallback?
        synchronized(advertiseLock) {
            if (waiting != null && waiting.contentEquals(payload)) return
            if (waiting == null && advertised != null && advertised.contentEquals(payload)) return
            if (failedAdvertise == null || !failedAdvertise.contentEquals(payload)) advertiseFailures = 0
            advertiseEpoch += 1
            epoch = advertiseEpoch
            waiting = payload.copyOf()
            callback = advertiseCallback(epoch, payload.copyOf())
            previous = activeCallback
            activeCallback = callback
        }
        if (previous != null) {
            try {
                target.stopAdvertising(previous)
            } catch (_: Throwable) {
            }
        }
        try {
            val settings = AdvertiseSettings.Builder()
                .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
                .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
                .setConnectable(false)
                .build()
            // Flags are 3 bytes. 16-bit service data is 2 + 2 + 20. Together that is 27, inside the 31-byte legacy packet.
            val data = AdvertiseData.Builder()
                .addServiceData(serviceData, payload)
                .setIncludeDeviceName(false)
                .build()
            target.startAdvertising(settings, data, null, callback)
        } catch (_: Throwable) {
            synchronized(advertiseLock) {
                if (advertiseEpoch == epoch) waiting = null
            }
        }
    }

    private fun advertiseCallback(epoch: Int, payload: ByteArray) = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings) {
            synchronized(advertiseLock) {
                if (epoch != advertiseEpoch) return
                advertised = payload
                waiting = null
                failedAdvertise = null
                advertiseFailures = 0
            }
        }

        override fun onStartFailure(errorCode: Int) {
            val retry = synchronized(advertiseLock) {
                if (epoch != advertiseEpoch) return
                waiting = null
                failedAdvertise = payload
                advertiseFailures += 1
                !stopped && advertiseFailures <= 2
            }
            if (retry) {
                try {
                    AppClock.launch(scope) {
                        synchronized(sessionLock) {
                            if (stopped || !advertStillCurrent(payload)) return@launch
                            refreshAdvertise(payload)
                        }
                    }
                } catch (_: Throwable) {
                }
            }
        }
    }

    private fun stopBle() {
        val callback = activeCallback
        try {
            if (callback != null) advertiser?.stopAdvertising(callback)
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
        if (hashRole(role)) {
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
        /** Session is cleared. [onPeer] and [startRanging] must not open another until the idle advert is out. */
        private const val CLOSING = 3
        private const val ROLE_HELLO = 0
        private const val ROLE_CONTROLLER = 1
        private const val ROLE_CONTROLEE = 2
        /** Not a hello. A probing peer becomes controller without the tie-break. */
        private const val ROLE_ANSWER = 3
    }
}
