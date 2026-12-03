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
    if (line == "AT_MODE" || line == "+OK" || line.startsWith("VERSION:") || line.startsWith("AT+")) return null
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
 * USB serial reader for the Ebyte module. Owns the port on its own thread.
 * The Wi-Fi scan thread does not call this.
 */
internal class EbyteReader(
    private val context: Context,
    private val onRange: (ModuleRange) -> Unit,
) {
    private val usb = context.getSystemService(UsbManager::class.java)
    private val wake = Object()
    private val gate = ModuleGate(loadKnown())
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
            val buf = ByteArray(512)
            while (!stopped && offered == device) {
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
