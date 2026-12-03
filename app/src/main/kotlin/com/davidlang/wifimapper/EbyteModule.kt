package com.davidlang.wifimapper

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.SystemClock
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset

/** One Ebyte range line. `distance_cm` is the integer the module sent. Not a `uwb` or `rtt` record. */
data class ModuleRange(
    val raw: String,
    val qual: String,
    val address: String? = null,
    val distanceCm: Int? = null,
    val distanceM: Double? = null,
    val db: Int? = null,
    val slot: Int? = null,
    val role: String? = null,
    val buffered: Boolean? = null,
) {
    fun write(o: JSONObject) {
        o.put("raw", raw)
        o.put("qual", qual)
        o.putValue("address", address)
        o.putValue("distance_cm", distanceCm)
        o.putValue("distance_m", distanceM)
        o.putValue("db", db)
        o.putValue("slot", slot)
        o.putValue("role", role)
        if (buffered == true) o.put("buffered", true)
    }

    companion object {
        fun parse(o: JSONObject): ModuleRange {
            return ModuleRange(
                raw = o.optStringOrNull("raw").orEmpty(),
                qual = o.optStringOrNull("qual") ?: "ok",
                address = o.optStringOrNull("address"),
                distanceCm = o.optIntOrNull("distance_cm"),
                distanceM = o.optDoubleOrNull("distance_m"),
                db = o.optIntOrNull("db"),
                slot = o.optIntOrNull("slot"),
                role = o.optStringOrNull("role"),
                buffered = if (o.optBoolOrNull("buffered") == true) true else null,
            )
        }
    }
}

private val BASE_LINE = Regex("""P(\d),([0-9A-Fa-f]{4}),(-?\d+)cm,(-?\d+)dB""")
private val TAG_LINE = Regex("""P,([0-9A-Fa-f]{4}),(-?\d+)cm""")
private val ROLE_REPLY = Regex("""ROLE:(\d+)""")
private val RN_REPLY = Regex("""RESPONDER_NUM:(\d+)""")
private val INTV_REPLY = Regex("""INTV:(\d+)""")
private val MODULE_CHARSET = Charset.forName("ISO-8859-1")

/** Byte-swapped 4-hex address, as the module prints it. `0200` is tag `0002`. */
internal fun moduleAddress(printed: String): String {
    val hex = printed.lowercase()
    return "ebyte:" + hex.substring(2, 4) + hex.substring(0, 2)
}

/**
 * Strict whole-line match. A spliced fragment is `unparsed` and is kept.
 * `0cm` is kept with `qual` `zero`. AT replies are not range lines.
 */
internal fun parseModuleLine(text: String): ModuleRange? {
    val line = text.trim('\r', '\n')
    if (line.isEmpty()) return null
    if (line == "AT_MODE" || line == "+OK" || line.startsWith("+ERROR") ||
        line.startsWith("VERSION:") || line.startsWith("AT+") ||
        line.startsWith("ROLE:") || line.startsWith("SRC_ADDR:") ||
        line.startsWith("DST_ADDR") || line.startsWith("RESPONDER_NUM:") ||
        line.startsWith("CH:") || line.startsWith("INTV:")
    ) return null
    val base = BASE_LINE.matchEntire(line)
    if (base != null) {
        val cm = base.groupValues[3].toInt()
        return ModuleRange(
            raw = line,
            qual = if (cm == 0) "zero" else "ok",
            address = moduleAddress(base.groupValues[2]),
            distanceCm = cm,
            distanceM = cm / 100.0,
            db = base.groupValues[4].toInt(),
            slot = base.groupValues[1].toInt(),
            role = "base",
        )
    }
    val tag = TAG_LINE.matchEntire(line)
    if (tag != null) {
        val cm = tag.groupValues[2].toInt()
        return ModuleRange(
            raw = line,
            qual = if (cm == 0) "zero" else "ok",
            address = moduleAddress(tag.groupValues[1]),
            distanceCm = cm,
            distanceM = cm / 100.0,
            role = "tag",
        )
    }
    return ModuleRange(raw = line, qual = "unparsed")
}

/**
 * A known USB serial opens on the first attach. An unknown serial waits for unplug and replug.
 * The handshake is not decided here. The opener still runs it.
 */
internal class ModuleGate(known: Set<String> = emptySet()) {
    private val known = known.toMutableSet()
    private var pending: String? = null
    private var sawDetach = false

    fun knownSerials(): Set<String> = known.toSet()

    fun onAttach(serial: String): Boolean {
        if (serial.isEmpty()) return false
        if (serial in known) {
            pending = null
            sawDetach = false
            return true
        }
        if (pending == serial && sawDetach) {
            known += serial
            pending = null
            sawDetach = false
            return true
        }
        pending = serial
        sawDetach = false
        return false
    }

    fun onDetach(serial: String) {
        if (pending == serial) sawDetach = true
    }
}

internal interface ModulePort {
    fun write(bytes: ByteArray)
    /** Bytes read, or empty when the wait ends with nothing. */
    fun read(timeoutMs: Int): ByteArray
}

/** Operating point. RN 5 at 80 ms is above the proven RN 5 floor of 70 ms. */
internal const val OPERATING_RN = 5
internal const val OPERATING_INTV_MS = 80

internal enum class ModuleRole { TAG, BASE }

internal data class StoredModule(
    val role: ModuleRole,
    val slots: List<String>,
    val responderNum: Int,
    val intvMs: Int,
)

internal sealed class SlotPlan {
    data object Skip : SlotPlan()
    data class Write(val commands: List<String>) : SlotPlan()
    data object Refuse : SlotPlan()
}

internal data class ModuleJob(
    val role: ModuleRole,
    val belowFloor: Boolean,
    val plan: SlotPlan,
)

/** Proven floor for a responder count. RN 3 and RN 4 have none, so they are not written. */
internal fun provenFloorMs(rn: Int): Int? = when (rn) {
    1 -> 30
    2 -> 40
    5 -> 70
    else -> null
}

internal fun pairAllowed(rn: Int, intvMs: Int): Boolean {
    val floor = provenFloorMs(rn) ?: return false
    return intvMs >= floor
}

/** Logical 4-hex address. `0000` is an empty slot and is not a device. */
internal fun deviceHex(token: String): String? {
    val match = Regex("""^(?:ebyte:)?([0-9A-Fa-f]{4})$""").matchEntire(token.trim()) ?: return null
    val hex = match.groupValues[1].uppercase()
    if (hex == "0000") return null
    return hex
}

/**
 * Five destination slots. Fewer than five devices are repeated, in the order given.
 * An empty slot is not produced. No devices, or more than five, is not a write.
 */
internal fun filledSlots(devices: List<String>): List<String>? {
    val unique = ArrayList<String>()
    for (device in devices) {
        val hex = deviceHex(device) ?: continue
        if (hex !in unique) unique += hex
    }
    if (unique.isEmpty() || unique.size > 5) return null
    return List(5) { unique[it % unique.size] }
}

/** A tag whose stored interval is below the proven floor for its responder count. */
internal fun tagBelowFloor(current: StoredModule): Boolean {
    if (current.role != ModuleRole.TAG) return false
    val floor = provenFloorMs(current.responderNum) ?: return false
    return current.intvMs < floor
}

/** Tags stored below their floor come before any base write. */
internal fun orderJobs(jobs: List<ModuleJob>): List<ModuleJob> {
    val first = ArrayList<ModuleJob>()
    val rest = ArrayList<ModuleJob>()
    for (job in jobs) {
        if (job.role == ModuleRole.TAG && job.belowFloor) first += job else rest += job
    }
    return first + rest
}

/**
 * True when the interval is written before the responder count.
 * Null when no intermediate pair stays on a proven floor, so nothing is written.
 * A tag below its floor is moved off that value before the count changes.
 */
internal fun intvBeforeResponder(current: StoredModule): Boolean? {
    val floor = provenFloorMs(current.responderNum)
    val targetFloor = provenFloorMs(OPERATING_RN) ?: return null
    if (current.intvMs < targetFloor) {
        if (floor == null || OPERATING_INTV_MS < floor) return null
        return true
    }
    if (tagBelowFloor(current)) {
        if (floor == null || OPERATING_INTV_MS < floor) return null
        return true
    }
    return false
}

internal fun parseSlots(text: String): List<String>? {
    val slots = ArrayList<String>(5)
    for (n in 1..5) {
        val match = Regex("""DST_ADDR$n:([0-9A-Fa-f]{4})""").find(text) ?: return null
        slots += match.groupValues[1].uppercase()
    }
    return slots
}

internal fun commandsAllowed(commands: List<String>): Boolean {
    if (commands.isEmpty()) return false
    for (cmd in commands) {
        when {
            cmd.startsWith("AT+DSTADDR=") -> {
                val body = cmd.removePrefix("AT+DSTADDR=")
                if (!Regex("""[0-9A-F]{20}""").matches(body)) return false
                if (body.chunked(4).any { it == "0000" }) return false
            }
            cmd.startsWith("AT+RESPONDER_NUM=") -> {
                val rn = cmd.removePrefix("AT+RESPONDER_NUM=").toIntOrNull() ?: return false
                if (rn != OPERATING_RN || !pairAllowed(rn, OPERATING_INTV_MS)) return false
            }
            cmd.startsWith("AT+INTV=") -> {
                val intv = cmd.removePrefix("AT+INTV=").toIntOrNull() ?: return false
                if (intv != OPERATING_INTV_MS || !pairAllowed(OPERATING_RN, intv)) return false
            }
            else -> return false
        }
    }
    return true
}

internal fun slotPlan(current: StoredModule, devices: List<String>): SlotPlan {
    val slots = filledSlots(devices) ?: return SlotPlan.Refuse
    if (!pairAllowed(OPERATING_RN, OPERATING_INTV_MS)) return SlotPlan.Refuse
    if (current.slots == slots && current.responderNum == OPERATING_RN && current.intvMs == OPERATING_INTV_MS) {
        return SlotPlan.Skip
    }
    val commands = ArrayList<String>()
    if (current.slots != slots) commands += "AT+DSTADDR=" + slots.joinToString("")
    val needIntv = current.intvMs != OPERATING_INTV_MS
    val needRn = current.responderNum != OPERATING_RN
    if (needIntv || needRn) {
        val intvFirst = intvBeforeResponder(current) ?: return SlotPlan.Refuse
        val floor = provenFloorMs(current.responderNum)
        if (intvFirst && needIntv) {
            if (floor == null || OPERATING_INTV_MS < floor) return SlotPlan.Refuse
            commands += "AT+INTV=$OPERATING_INTV_MS"
        }
        if (needRn) {
            val intvNow = if (intvFirst && needIntv) OPERATING_INTV_MS else current.intvMs
            if (!pairAllowed(OPERATING_RN, intvNow)) return SlotPlan.Refuse
            commands += "AT+RESPONDER_NUM=$OPERATING_RN"
        }
        if (!intvFirst && needIntv) {
            if (!pairAllowed(OPERATING_RN, OPERATING_INTV_MS)) return SlotPlan.Refuse
            commands += "AT+INTV=$OPERATING_INTV_MS"
        }
    }
    if (commands.isEmpty() || !commandsAllowed(commands)) return SlotPlan.Refuse
    return SlotPlan.Write(commands)
}

/**
 * One plan per module. A tag that is below its floor is planned before any base.
 * When that tag cannot be moved off the floor, the base is not written either.
 */
internal fun plansInOrder(modules: List<Pair<StoredModule, List<String>>>): List<SlotPlan> {
    val jobs = modules.map { (current, devices) ->
        ModuleJob(current.role, tagBelowFloor(current), slotPlan(current, devices))
    }
    val ordered = orderJobs(jobs)
    val out = ArrayList<SlotPlan>()
    var blocked = false
    for (job in ordered) {
        if (blocked) {
            out += SlotPlan.Refuse
            continue
        }
        if (job.role == ModuleRole.TAG && job.belowFloor && job.plan is SlotPlan.Refuse) blocked = true
        out += job.plan
    }
    return out
}

internal fun planConfigure(current: StoredModule, devices: List<String>): SlotPlan {
    return plansInOrder(listOf(current to devices)).first()
}

/**
 * Handshake and line split for one open port. Range lines are delivered as they complete.
 * This object does not run on the Wi-Fi scan thread.
 */
internal class ModuleSession(
    private val port: ModulePort,
    private val onRange: (ModuleRange) -> Unit,
    private val nowMs: () -> Long = { SystemClock.elapsedRealtime() },
) {
    private val pending = StringBuilder()
    private var refused = false

    /** True when the last `configure` stopped on `SlotPlan.Refuse`. A failed write leaves this false. */
    internal fun lastRefused(): Boolean = refused

    /** The clock `configure` uses for reply deadlines. */
    internal fun elapsedMs(): Long = nowMs()

    /** `+++`, then `AT+VERSION`, then `AT+EXIT`. Returns false when identify does not answer. */
    fun handshake(openedAtMs: Long): Boolean {
        port.write("+++".toByteArray(MODULE_CHARSET))
        if (!pumpUntil("AT_MODE", openedAtMs)) return false
        port.write("AT+VERSION".toByteArray(MODULE_CHARSET))
        if (!pumpUntil("VERSION:", openedAtMs)) return false
        port.write("AT+EXIT".toByteArray(MODULE_CHARSET))
        pumpUntil("+OK", openedAtMs)
        return true
    }

    /**
     * Read the slots, the responder count, and the interval. A match leaves with
     * `AT+EXIT` and does not reset. A refused set does not reset. `AT+RESET`
     * answered `+OK` leaves AT mode by the reset. No reply and `+ERROR` do not,
     * so those are followed by `AT+EXIT`. Range lines in the replies are delivered;
     * the replies themselves are not range lines.
     */
    fun configure(devices: List<String>, openedAtMs: Long): Boolean {
        refused = false
        port.write("+++".toByteArray(MODULE_CHARSET))
        if (!pumpUntil("AT_MODE", openedAtMs)) return false
        val current = readStored(openedAtMs)
        if (current == null) {
            leaveAt(openedAtMs)
            return false
        }
        when (val plan = planConfigure(current, devices)) {
            SlotPlan.Skip -> {
                leaveAt(openedAtMs)
                return true
            }
            SlotPlan.Refuse -> {
                leaveAt(openedAtMs)
                refused = true
                return false
            }
            is SlotPlan.Write -> {
                for (cmd in plan.commands) {
                    val reply = exchange(cmd, openedAtMs) { it.contains("+OK") || it.contains("+ERROR") }
                    if (!okReply(reply)) {
                        leaveAt(openedAtMs)
                        return false
                    }
                }
                val reset = exchange("AT+RESET", openedAtMs) { it.contains("+OK") || it.contains("+ERROR") }
                if (!okReply(reset)) {
                    leaveAt(openedAtMs)
                    return false
                }
                return true
            }
        }
    }

    private fun readStored(openedAtMs: Long): StoredModule? {
        val roleText = query("AT+ROLE=?", openedAtMs) { ROLE_REPLY.containsMatchIn(it) } ?: return null
        val role = when (ROLE_REPLY.find(roleText)?.groupValues?.get(1)?.toIntOrNull()) {
            0 -> ModuleRole.TAG
            1 -> ModuleRole.BASE
            else -> return null
        }
        val dstText = query("AT+DSTADDR=?", openedAtMs) { parseSlots(it) != null } ?: return null
        val slots = parseSlots(dstText) ?: return null
        val rnText = query("AT+RESPONDER_NUM=?", openedAtMs) { RN_REPLY.containsMatchIn(it) } ?: return null
        val rn = RN_REPLY.find(rnText)?.groupValues?.get(1)?.toIntOrNull() ?: return null
        val intvText = query("AT+INTV=?", openedAtMs) { INTV_REPLY.containsMatchIn(it) } ?: return null
        val intv = INTV_REPLY.find(intvText)?.groupValues?.get(1)?.toIntOrNull() ?: return null
        return StoredModule(role, slots, rn, intv)
    }

    private fun query(command: String, openedAtMs: Long, ready: (String) -> Boolean): String? {
        val text = exchange(command, openedAtMs) { ready(it) || it.contains("+ERROR") } ?: return null
        if (text.contains("+ERROR") || !ready(text)) return null
        return text
    }

    private fun exchange(command: String, openedAtMs: Long, done: (String) -> Boolean): String? {
        port.write(command.toByteArray(MODULE_CHARSET))
        val seen = StringBuilder()
        val deadline = nowMs() + 1_500L
        while (nowMs() < deadline) {
            val bytes = port.read(200)
            if (bytes.isEmpty()) continue
            seen.append(bytes.toString(MODULE_CHARSET))
            accept(bytes, openedAtMs)
            if (done(seen.toString())) return seen.toString()
            if (seen.length > 4096) seen.delete(0, seen.length - 2048)
        }
        return null
    }

    private fun leaveAt(openedAtMs: Long) {
        port.write("AT+EXIT".toByteArray(MODULE_CHARSET))
        pumpUntil("+OK", openedAtMs)
    }

    private fun okReply(text: String?): Boolean {
        if (text == null) return false
        if (text.contains("+ERROR")) return false
        return text.contains("+OK")
    }

    fun accept(bytes: ByteArray, openedAtMs: Long) {
        if (bytes.isEmpty()) return
        pending.append(bytes.toString(MODULE_CHARSET))
        while (true) {
            var cut = pending.indexOf("\n")
            val cr = pending.indexOf("\r")
            if (cr >= 0 && (cut < 0 || cr < cut)) cut = cr
            if (cut < 0) return
            val line = pending.substring(0, cut)
            pending.delete(0, cut + 1)
            val parsed = parseModuleLine(line) ?: continue
            val now = nowMs()
            val buffered = now - openedAtMs < 1_000L
            onRange(if (buffered) parsed.copy(buffered = true) else parsed)
        }
    }

    private fun pumpUntil(token: String, openedAtMs: Long): Boolean {
        val seen = StringBuilder()
        val deadline = nowMs() + 1_500L
        while (nowMs() < deadline) {
            val bytes = port.read(200)
            if (bytes.isNotEmpty()) {
                seen.append(bytes.toString(MODULE_CHARSET))
                accept(bytes, openedAtMs)
                if (seen.contains(token)) return true
                if (seen.length > 4096) seen.delete(0, seen.length - 2048)
            }
        }
        return false
    }
}

private const val EBYTE_VID = 0x1a86
private const val EBYTE_PID = 0x55d4
private const val USB_PERMISSION = "com.davidlang.wifimapper.USB_PERMISSION"
private const val PREFS = "uwb_module"

/**
 * The tag list for one reader. `appliedEpoch` advances only when `configure` returns
 * true, and only for the rest of that open. A refusal is held for that open so the
 * AT exchange is not repeated, and it is not a success. Any other failure waits five
 * seconds on that open before the next try. A new device list or a new open tries at
 * once. That wait is not a success or a refusal.
 */
internal class ModuleDevices {
    private val lock = Any()
    private var deviceList: List<String> = emptyList()
    private var deviceEpoch = 0
    private var appliedEpoch = 0
    private var appliedOpen = Long.MIN_VALUE
    private var heldEpoch = 0
    private var heldOpen = Long.MIN_VALUE
    private var failedEpoch = 0
    private var failedOpen = Long.MIN_VALUE
    private var failedAt = Long.MIN_VALUE

    fun setDevices(devices: List<String>) {
        synchronized(lock) {
            deviceList = devices.toList()
            deviceEpoch += 1
        }
    }

    fun applyDevices(session: ModuleSession, openedAt: Long, openId: Long) {
        val (epoch, list) = synchronized(lock) { deviceEpoch to deviceList }
        if (appliedOpen == openId && appliedEpoch == epoch) return
        if (heldOpen == openId && heldEpoch == epoch) return
        if (failedOpen == openId && failedEpoch == epoch && session.elapsedMs() < failedAt + 5_000L) return
        if (list.isEmpty()) return
        val ok = session.configure(list, openedAt)
        val nowEpoch = synchronized(lock) { deviceEpoch }
        if (nowEpoch != epoch) return
        if (ok) {
            appliedEpoch = epoch
            appliedOpen = openId
        } else if (session.lastRefused()) {
            heldEpoch = epoch
            heldOpen = openId
        } else {
            failedEpoch = epoch
            failedOpen = openId
            failedAt = session.elapsedMs()
        }
    }
}

/**
 * USB serial reader for the Ebyte module. Owns the port on its own thread.
 * The Wi-Fi scan thread does not call this. Slot fills and interval writes run here.
 */
internal class EbyteReader(
    private val context: Context,
    private val onRange: (ModuleRange) -> Unit,
) {
    private val usb = context.getSystemService(UsbManager::class.java)
    private val wake = Object()
    private val gate = ModuleGate(loadKnown())
    private val moduleDevices = ModuleDevices()
    private var openSerial = 0L
    @Volatile private var stopped = false
    @Volatile private var connection: UsbDeviceConnection? = null
    private var thread: Thread? = null
    private var offered: UsbDevice? = null
    private var permitted: UsbDevice? = null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            val device = usbDevice(intent) ?: return
            when (intent.action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> offer(device)
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    gate.onDetach(serialOf(device))
                    if (offered == device) offered = null
                    closePort()
                    synchronized(wake) { wake.notifyAll() }
                }
                USB_PERMISSION -> {
                    if (intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) {
                        permitted = device
                    }
                    synchronized(wake) { wake.notifyAll() }
                }
            }
        }
    }

    fun start() {
        if (thread != null) return
        stopped = false
        val filter = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            addAction(USB_PERMISSION)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            context.registerReceiver(receiver, filter)
        }
        for (device in usb?.deviceList?.values.orEmpty()) offer(device)
        val worker = Thread({ loop() }, "uwb-module")
        thread = worker
        worker.start()
    }

    fun stop() {
        stopped = true
        closePort()
        synchronized(wake) { wake.notifyAll() }
        try {
            context.unregisterReceiver(receiver)
        } catch (_: Throwable) {
        }
        thread?.join(1_000L)
        thread = null
    }

    /** Tag list for the next configure. The uwb-module thread performs the write. */
    fun setDevices(devices: List<String>) {
        moduleDevices.setDevices(devices)
        synchronized(wake) { wake.notifyAll() }
    }

    fun deliver(intent: Intent?) {
        val device = intent?.let { usbDevice(it) } ?: return
        when (intent.action) {
            UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                gate.onDetach(serialOf(device))
                closePort()
            }
            else -> offer(device)
        }
    }

    private fun offer(device: UsbDevice) {
        if (!isEbyte(device)) return
        offered = device
        synchronized(wake) { wake.notifyAll() }
    }

    private fun loop() {
        while (!stopped) {
            val device = waitDevice() ?: continue
            if (!ensurePermission(device)) {
                sleepQuiet(400L)
                continue
            }
            val serial = serialOf(device)
            if (serial.isEmpty() || !gate.onAttach(serial)) {
                waitForChange()
                continue
            }
            saveKnown()
            if (!openAndRead(device)) sleepQuiet(400L)
        }
    }

    private fun waitDevice(): UsbDevice? {
        synchronized(wake) {
            while (!stopped && offered == null) {
                try {
                    wake.wait(500L)
                } catch (_: InterruptedException) {
                    return null
                }
            }
            return if (stopped) null else offered
        }
    }

    private fun ensurePermission(device: UsbDevice): Boolean {
        val manager = usb ?: return false
        if (manager.hasPermission(device)) return true
        requestPermission(manager, device)
        synchronized(wake) {
            val deadline = SystemClock.elapsedRealtime() + 30_000L
            while (!stopped && permitted != device && SystemClock.elapsedRealtime() < deadline) {
                val remain = deadline - SystemClock.elapsedRealtime()
                if (remain <= 0L) break
                try {
                    wake.wait(remain)
                } catch (_: InterruptedException) {
                    return false
                }
            }
        }
        return !stopped && manager.hasPermission(device)
    }

    private fun waitForChange() {
        synchronized(wake) {
            try {
                wake.wait(1_000L)
            } catch (_: InterruptedException) {
            }
        }
    }

    private fun openAndRead(device: UsbDevice): Boolean {
        val manager = usb ?: return false
        val ends = endpoints(device) ?: return false
        val conn = manager.openDevice(device) ?: return false
        connection = conn
        val claimed = ArrayList<UsbInterface>()
        try {
            for (i in 0 until device.interfaceCount) {
                val iface = device.getInterface(i)
                if (conn.claimInterface(iface, true)) claimed += iface
            }
            setLineCoding(conn, ends.control)
            val port = UsbModulePort(conn, ends.inn, ends.out)
            val openedAt = SystemClock.elapsedRealtime()
            val session = ModuleSession(port, onRange)
            if (!session.handshake(openedAt)) return false
            val openId = ++openSerial
            val buf = ByteArray(512)
            while (!stopped && offered == device) {
                moduleDevices.applyDevices(session, openedAt, openId)
                if (stopped || offered != device) break
                val n = conn.bulkTransfer(ends.inn, buf, buf.size, 200)
                if (n <= 0) continue
                session.accept(buf.copyOf(n), openedAt)
            }
            return true
        } catch (_: Throwable) {
            return false
        } finally {
            for (iface in claimed) {
                try {
                    conn.releaseInterface(iface)
                } catch (_: Throwable) {
                }
            }
            closePort()
        }
    }

    private fun requestPermission(manager: UsbManager, device: UsbDevice) {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        val intent = Intent(USB_PERMISSION).setPackage(context.packageName)
        val pending = PendingIntent.getBroadcast(context, 0, intent, flags)
        manager.requestPermission(device, pending)
    }

    private fun closePort() {
        val conn = connection
        connection = null
        try {
            conn?.close()
        } catch (_: Throwable) {
        }
    }

    private fun saveKnown() {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putStringSet("serials", gate.knownSerials())
            .apply()
    }

    private fun loadKnown(): Set<String> {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getStringSet("serials", emptySet())
            .orEmpty()
    }

    private fun sleepQuiet(ms: Long) {
        try {
            Thread.sleep(ms)
        } catch (_: InterruptedException) {
        }
    }
}

private class UsbEnds(val control: UsbInterface, val inn: UsbEndpoint, val out: UsbEndpoint)

private class UsbModulePort(
    private val conn: UsbDeviceConnection,
    private val inn: UsbEndpoint,
    private val out: UsbEndpoint,
) : ModulePort {
    override fun write(bytes: ByteArray) {
        var rest = bytes
        while (rest.isNotEmpty()) {
            val n = conn.bulkTransfer(out, rest, rest.size, 500)
            if (n <= 0) return
            if (n >= rest.size) return
            rest = rest.copyOfRange(n, rest.size)
        }
    }

    override fun read(timeoutMs: Int): ByteArray {
        val buf = ByteArray(512)
        val n = conn.bulkTransfer(inn, buf, buf.size, timeoutMs)
        if (n <= 0) return ByteArray(0)
        return buf.copyOf(n)
    }
}

private fun isEbyte(device: UsbDevice): Boolean {
    return device.vendorId == EBYTE_VID && device.productId == EBYTE_PID
}

private fun serialOf(device: UsbDevice): String {
    return try {
        device.serialNumber?.trim().orEmpty()
    } catch (_: SecurityException) {
        ""
    }
}

private fun endpoints(device: UsbDevice): UsbEnds? {
    var control: UsbInterface? = null
    var data: UsbInterface? = null
    var inn: UsbEndpoint? = null
    var out: UsbEndpoint? = null
    for (i in 0 until device.interfaceCount) {
        val iface = device.getInterface(i)
        if (iface.interfaceClass == UsbConstants.USB_CLASS_COMM) control = iface
        for (e in 0 until iface.endpointCount) {
            val ep = iface.getEndpoint(e)
            if (ep.type != UsbConstants.USB_ENDPOINT_XFER_BULK) continue
            if (ep.direction == UsbConstants.USB_DIR_IN) {
                inn = ep
                data = iface
            } else {
                out = ep
                if (data == null) data = iface
            }
        }
    }
    val face = data ?: return null
    return UsbEnds(control ?: face, inn ?: return null, out ?: return null)
}

private fun setLineCoding(conn: UsbDeviceConnection, iface: UsbInterface) {
    val coding = ByteBuffer.allocate(7).order(ByteOrder.LITTLE_ENDIAN)
    coding.putInt(921600)
    coding.put(0) // one stop bit
    coding.put(0) // no parity
    coding.put(8)
    val index = iface.id
    conn.controlTransfer(0x21, 0x20, 0, index, coding.array(), 7, 1_000)
    conn.controlTransfer(0x21, 0x22, 0x3, index, null, 0, 1_000)
}

private fun usbDevice(intent: Intent): UsbDevice? {
    return if (Build.VERSION.SDK_INT >= 33) {
        intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
    } else {
        @Suppress("DEPRECATION")
        intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
    }
}
