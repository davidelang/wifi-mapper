package com.davidlang.wifimapper

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs

internal data class NtripFetch(
    val messages: List<ByteArray>,
    val error: String?,
    /** False when the socket never produced a response. An HTTP refusal is still connected. */
    val connected: Boolean = true,
)

/** One TCP connection, one correction set, then the socket is closed. */
internal fun fetchNtripSet(
    host: String,
    port: Int,
    mount: String,
    username: String,
    password: String,
    gga: String? = null,
    connectMs: Int = 10_000,
    headerMs: Int = 8_000,
    bind: (Socket) -> Unit = {},
): NtripFetch {
    val socket = Socket()
    try {
        bind(socket)
        socket.connect(InetSocketAddress(host, port), connectMs)
        socket.soTimeout = headerMs
        socket.getOutputStream().apply {
            write(ntripRequest(mount, username, password, gga))
            flush()
        }
        val input = socket.getInputStream()
        val header = readNtripHeader(input)
        val failure = ntripErrorStatus(header.status)?.let { publicNtripError(it, password) }
        if (failure != null) return NtripFetch(emptyList(), failure, connected = header.hasBytes)
        socket.soTimeout = 400
        val body = readOneSet(input, header.pending)
        return NtripFetch(rtcmMessages(body), null)
    } catch (e: Exception) {
        val name = e.javaClass.simpleName.ifBlank { "Exception" }
        return NtripFetch(emptyList(), publicNtripError(name, password), connected = false)
    } finally {
        try {
            socket.close()
        } catch (_: Throwable) {
        }
    }
}

private const val BASE64_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

internal fun encodeBase64(bytes: ByteArray): String {
    val out = StringBuilder((bytes.size + 2) / 3 * 4)
    var i = 0
    while (i < bytes.size) {
        val b0 = bytes[i].toInt() and 0xFF
        val b1 = if (i + 1 < bytes.size) bytes[i + 1].toInt() and 0xFF else -1
        val b2 = if (i + 2 < bytes.size) bytes[i + 2].toInt() and 0xFF else -1

        out.append(BASE64_ALPHABET[b0 ushr 2])
        if (b1 != -1) {
            out.append(BASE64_ALPHABET[((b0 and 0x03) shl 4) or (b1 ushr 4)])
            if (b2 != -1) {
                out.append(BASE64_ALPHABET[((b1 and 0x0F) shl 2) or (b2 ushr 6)])
                out.append(BASE64_ALPHABET[b2 and 0x3F])
            } else {
                out.append(BASE64_ALPHABET[(b1 and 0x0F) shl 2])
                out.append('=')
            }
        } else {
            out.append(BASE64_ALPHABET[(b0 and 0x03) shl 4])
            out.append("==")
        }
        i += 3
    }
    return out.toString()
}

internal fun ntripRequest(mount: String, username: String, password: String, gga: String? = null): ByteArray {
    val path = mount.trim().replace("\r", "").replace("\n", "")
    val sb = StringBuilder()
    sb.append("GET /").append(path).append(" HTTP/1.0\r\n")
    sb.append("User-Agent: NTRIP wifi-mapper\r\n")
    sb.append("Accept: */*\r\n")
    sb.append("Connection: close\r\n")
    if (username.isNotEmpty() || password.isNotEmpty()) {
        val token = encodeBase64("$username:$password".toByteArray(Charsets.UTF_8))
        sb.append("Authorization: Basic ").append(token).append("\r\n")
    }
    sb.append("\r\n")
    if (!gga.isNullOrBlank()) {
        sb.append(gga.replace("\r", "").replace("\n", "")).append("\r\n")
    }
    return sb.toString().toByteArray(Charsets.US_ASCII)
}

/** One GGA from the fix rounded to 0.1 degree. Altitude is omitted. No position is invented. */
internal fun ntripGga(fix: Fix?): String? {
    if (fix == null) return null
    if (!fix.lat.isFinite() || !fix.lon.isFinite()) return null
    if (abs(fix.lat) > 90.0 || abs(fix.lon) > 180.0) return null
    val latDeg = ntripRoundDeg(fix.lat)
    val lonDeg = ntripRoundDeg(fix.lon)
    if (abs(latDeg) > 90.0 || abs(lonDeg) > 180.0) return null
    val time = fix.timeMs?.let { nmeaUtc(it) }.orEmpty()
    val (lat, ns) = nmeaAngle(latDeg, longitude = false)
    val (lon, ew) = nmeaAngle(lonDeg, longitude = true)
    val body = "GPGGA,$time,$lat,$ns,$lon,$ew,1,,,,,,,,"
    return "\$${body}*${nmeaChecksum(body)}"
}

/** Nearest 0.1 degree. About 10 km. */
internal fun ntripRoundDeg(deg: Double): Double = kotlin.math.round(deg * 10.0) / 10.0

/** `rounded` when the request carried a sentence, otherwise `none`. */
internal fun ntripGgaSource(sentence: String?): String = if (sentence.isNullOrBlank()) "none" else "rounded"

/**
 * Whether this loop sends a rounded GGA. Null until the sourcetable or one probe decides.
 * A refusal does not decide and does not count as the empty-response probe.
 */
internal class NtripGgaChoice {
    var send: Boolean? = null
        private set

    val known: Boolean get() = send != null

    fun noteSourcetable(body: String?, mount: String) {
        if (send != null || body == null) return
        val flag = mountNmeaFlag(body, mount) ?: return
        send = flag == 1
    }

    /** [sentGga] is false for the no-sentence probe and true for the one retry. */
    fun noteProbe(refused: Boolean, sawFrame: Boolean, sentGga: Boolean) {
        if (send != null || refused) return
        if (!sentGga && !sawFrame) return
        send = sentGga && sawFrame
    }

    fun reset() {
        send = null
    }
}

/** NMEA field of the mount's STR row, or null when that mount has no row. 1 asks for a sentence. */
internal fun mountNmeaFlag(body: String, mount: String): Int? {
    val want = mount.trim()
    for (raw in body.split('\n')) {
        val line = raw.trim().trimEnd('\r')
        if (!line.startsWith("STR;")) continue
        val fields = line.split(';')
        if (fields.size < 12) continue
        if (fields[1] != want) continue
        return if (fields[11].trim() == "1") 1 else 0
    }
    return null
}

/** True when [messages] contain one RTCM frame. An empty or non-RTCM body does not. */
internal fun ntripSawFrame(messages: List<ByteArray>): Boolean {
    for (message in messages) {
        if (splitRtcm(message).isNotEmpty()) return true
    }
    return false
}

internal data class NtripText(
    val body: String?,
    val error: String?,
    /** False when the socket never produced a response. An error page with no STR row is still connected. */
    val connected: Boolean = true,
)

/** One connection, the caster sourcetable, then the socket is closed. */
internal fun fetchNtripSourcetable(
    host: String,
    port: Int,
    username: String,
    password: String,
    connectMs: Int = 10_000,
    headerMs: Int = 8_000,
    bind: (Socket) -> Unit = {},
): NtripText {
    val socket = Socket()
    try {
        bind(socket)
        socket.connect(InetSocketAddress(host, port), connectMs)
        socket.soTimeout = headerMs
        socket.getOutputStream().apply {
            write(ntripRequest("", username, password, null))
            flush()
        }
        val input = socket.getInputStream()
        val read = readUntilClose(input, 256 * 1024)
        return sourcetableRead(read.bytes, read.timedOut, password)
    } catch (e: Exception) {
        val name = e.javaClass.simpleName.ifBlank { "Exception" }
        return NtripText(null, publicNtripError(name, password), connected = false)
    } finally {
        try {
            socket.close()
        } catch (_: Throwable) {
        }
    }
}

/**
 * A sourcetable response. No bytes, including a timeout or a close before any byte, did not reach a table.
 * Bytes that contain STR rows, or an error page, are a reached response.
 */
internal fun sourcetableRead(bytes: ByteArray, timedOut: Boolean, password: String): NtripText {
    if (bytes.isEmpty()) {
        val name = if (timedOut) "SocketTimeoutException" else "EOFException"
        return NtripText(null, publicNtripError(name, password), connected = false)
    }
    return NtripText(sourcetableBody(bytes.toString(Charsets.ISO_8859_1)), null)
}

/** The table text, or null when the response is an error and has no STR row. */
internal fun sourcetableBody(raw: String): String? {
    if (raw.contains("STR;")) return raw
    val status = raw.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty()
    if (ntripErrorStatus(status) != null) return null
    return raw
}

private fun nmeaUtc(timeMs: Long): String {
    val utc = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
    utc.timeInMillis = timeMs
    return java.lang.String.format(
        Locale.US,
        "%02d%02d%02d.%02d",
        utc.get(Calendar.HOUR_OF_DAY),
        utc.get(Calendar.MINUTE),
        utc.get(Calendar.SECOND),
        utc.get(Calendar.MILLISECOND) / 10,
    )
}

private fun nmeaAngle(deg: Double, longitude: Boolean): Pair<String, String> {
    val hemi = if (longitude) {
        if (deg < 0.0) "W" else "E"
    } else {
        if (deg < 0.0) "S" else "N"
    }
    val absDeg = abs(deg)
    var degrees = Math.floor(absDeg).toInt()
    var minutes = (absDeg - degrees) * 60.0
    if (minutes >= 59.99995) {
        minutes = 0.0
        degrees += 1
    }
    val width = if (longitude) 3 else 2
    val text = java.lang.String.format(Locale.US, "%0${width}d%07.4f", degrees, minutes)
    return text to hemi
}

private fun nmeaChecksum(body: String): String {
    var xor = 0
    for (ch in body) xor = xor xor ch.code
    return java.lang.String.format(Locale.US, "%02X", xor)
}

internal data class NtripHeader(
    val status: String,
    val pending: ByteArray,
    val hasBytes: Boolean,
)

internal fun readNtripHeader(input: InputStream): NtripHeader {
    val buf = ByteArrayOutputStream()
    while (buf.size() < 4096) {
        val b =
            try {
                input.read()
            } catch (_: SocketTimeoutException) {
                break
            }
        if (b < 0) break
        buf.write(b)
        val all = buf.toByteArray()
        val n = all.size
        if (n >= 4 && all[n - 4] == 13.toByte() && all[n - 3] == 10.toByte() && all[n - 2] == 13.toByte() && all[n - 1] == 10.toByte()) {
            val text = all.toString(Charsets.ISO_8859_1)
            val status = text.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty()
            return NtripHeader(status, ByteArray(0), hasBytes = true)
        }
    }
    val all = buf.toByteArray()
    val text = all.toString(Charsets.ISO_8859_1)
    val status = text.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty()
    val marker = text.indexOf("\r\n")
    val rest = if (marker >= 0) all.copyOfRange((marker + 2).coerceAtMost(all.size), all.size) else ByteArray(0)
    return NtripHeader(status, rest, hasBytes = all.isNotEmpty())
}

private class ReadUntil(val bytes: ByteArray, val timedOut: Boolean)

private fun readUntilClose(input: InputStream, max: Int): ReadUntil {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(2048)
    val deadline = AppClock.wallMs() + 8_000L
    while (out.size() < max && AppClock.wallMs() < deadline) {
        val n = try {
            input.read(buf)
        } catch (_: SocketTimeoutException) {
            return ReadUntil(out.toByteArray(), timedOut = true)
        }
        if (n < 0) return ReadUntil(out.toByteArray(), timedOut = false)
        out.write(buf, 0, n)
    }
    val timedOut = out.size() < max && AppClock.wallMs() >= deadline
    return ReadUntil(out.toByteArray(), timedOut)
}

private fun readOneSet(input: InputStream, pending: ByteArray): ByteArray {
    val out = ByteArrayOutputStream()
    if (pending.isNotEmpty()) out.write(pending)
    val buf = ByteArray(2048)
    val deadline = AppClock.wallMs() + 2_000L
    while (out.size() < 32 * 1024 && AppClock.wallMs() < deadline) {
        val n = try {
            input.read(buf)
        } catch (_: SocketTimeoutException) {
            if (splitRtcm(out.toByteArray()).isNotEmpty() || out.size() > 0) break
            continue
        }
        if (n < 0) break
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}
