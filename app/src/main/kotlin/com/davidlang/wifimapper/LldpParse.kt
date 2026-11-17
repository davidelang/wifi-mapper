package com.davidlang.wifimapper

import java.io.File

/** Chassis, port, and system name from an LLDP PDU. A frame with none of the three is null. */
fun parseLldpPdu(payload: ByteArray): LldpId? {
    var i = 0
    var chassis: String? = null
    var port: String? = null
    var system: String? = null
    while (i + 2 <= payload.size) {
        val header = ((payload[i].toInt() and 0xff) shl 8) or (payload[i + 1].toInt() and 0xff)
        val type = header ushr 9
        val len = header and 0x1ff
        val start = i + 2
        if (start + len > payload.size) break
        val body = payload.copyOfRange(start, start + len)
        when (type) {
            0 -> break
            1 -> if (chassis == null) chassis = lldpIdText(body, macSubtype = 4, networkSubtype = 5, textSubtypes = CHASSIS_TEXT)
            2 -> if (port == null) port = lldpIdText(body, macSubtype = 3, networkSubtype = 4, textSubtypes = PORT_TEXT)
            5 -> if (system == null) system = lldpUtf8(body)
        }
        i = start + len
    }
    return LldpId(chassis, port, system).stored()
}

/** Associated BSSID for a listen line, or null when the phone is not associated. */
fun associatedListenBssid(association: Association): String? {
    if (!association.associated) return null
    return realMac(association.bssid)
}

/**
 * [pinned] is set only while a join callback is registered.
 * Those fields then come from that network's WifiInfo, not from [association].
 */
fun listenNet(pinned: ListenNet?, association: Association): ListenNet {
    if (pinned != null) return ListenNet(realMac(pinned.bssid), unquotedSsid(pinned.ssid))
    return ListenNet(associatedListenBssid(association), unquotedSsid(association.ssid))
}

/** Interface, sender MAC, and PDU from one helper line. The prefix is not part of the PDU. */
fun parseLldpListenLine(line: String): LldpListen? {
    val parts = line.trim().split(' ')
    if (parts.size != 3) return null
    val iface = parts[0]
    if (iface.isEmpty()) return null
    val src = parts[1].lowercase()
    if (!LISTEN_MAC.matches(src)) return null
    val payload = hexToBytes(parts[2]) ?: return null
    return LldpListen(iface, src, payload)
}

data class ListenNet(val bssid: String?, val ssid: String?)

class LldpListen(val iface: String, val src: String, val payload: ByteArray)

/** True when this chassis, port, system name, and BSSID were already kept. */
fun lldpListenSeen(seen: Set<String>, id: LldpId, bssid: String): Boolean {
    val key = lldpListenKey(id, bssid) ?: return false
    return key in seen
}

/** Remembers the tuple. False when [id] has no chassis, port, or system name, or it was already kept. */
fun rememberLldpListen(seen: MutableSet<String>, id: LldpId, bssid: String): Boolean {
    val key = lldpListenKey(id, bssid) ?: return false
    return seen.add(key)
}

internal fun hexToBytes(text: String): ByteArray? {
    val hex = text.trim()
    if (hex.isEmpty() || hex.length % 2 != 0) return null
    val out = ByteArray(hex.length / 2)
    for (i in out.indices) {
        val hi = hexNibble(hex[i * 2]) ?: return null
        val lo = hexNibble(hex[i * 2 + 1]) ?: return null
        out[i] = ((hi shl 4) or lo).toByte()
    }
    return out
}

/** Extracted helper for this ABI, or null when the package has none. */
internal fun lldpHelperPath(nativeLibraryDir: String?): String? {
    if (nativeLibraryDir.isNullOrEmpty()) return null
    val file = File(nativeLibraryDir, "liblldp_listen.so")
    return if (file.isFile) file.absolutePath else null
}

/** `su` on this phone, or the name `su` when no known path exists. */
internal fun suBinary(): String {
    val candidates = listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/debug_ramdisk/su")
    for (path in candidates) {
        if (File(path).isFile) return path
    }
    return "su"
}

private val LISTEN_MAC = Regex("[0-9a-f]{2}(?::[0-9a-f]{2}){5}")
private val CHASSIS_TEXT = setOf(1, 2, 3, 6, 7)
private val PORT_TEXT = setOf(1, 2, 5, 7)

private fun lldpListenKey(id: LldpId, bssid: String): String? {
    val stored = id.stored() ?: return null
    return "${stored.chassis.orEmpty()}\u0000${stored.port.orEmpty()}\u0000${stored.system.orEmpty()}\u0000$bssid"
}

private fun lldpIdText(body: ByteArray, macSubtype: Int, networkSubtype: Int, textSubtypes: Set<Int>): String? {
    if (body.isEmpty()) return null
    val subtype = body[0].toInt() and 0xff
    val value = body.copyOfRange(1, body.size)
    if (value.isEmpty()) return null
    return when {
        subtype == macSubtype && value.size >= 6 -> formatMac(value, 0)
        subtype == networkSubtype -> lldpNetwork(value)
        subtype in textSubtypes -> lldpUtf8(value)
        else -> hexBytes(value)
    }
}

private fun lldpNetwork(value: ByteArray): String? {
    if (value.isEmpty()) return null
    val family = value[0].toInt() and 0xff
    val addr = value.copyOfRange(1, value.size)
    if (addr.isEmpty()) return null
    if (family == 1 && addr.size == 4) {
        return addr.joinToString(".") { (it.toInt() and 0xff).toString() }
    }
    return hexBytes(addr)
}

private fun lldpUtf8(value: ByteArray): String? {
    return String(value, Charsets.UTF_8).trim().takeIf { it.isNotEmpty() }
}

private fun hexNibble(c: Char): Int? {
    return when (c) {
        in '0'..'9' -> c.code - '0'.code
        in 'a'..'f' -> c.code - 'a'.code + 10
        in 'A'..'F' -> c.code - 'A'.code + 10
        else -> null
    }
}
