package com.davidlang.wifimapper

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.Base64
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs

internal data class NtripFetch(val messages: List<ByteArray>, val error: String?)

/** One TCP connection, one correction set, then the socket is closed. */
internal fun fetchNtripSet(
    host: String,
    port: Int,
    mount: String,
    username: String,
    password: String,
    gga: String? = null,
    bind: (Socket) -> Unit = {},
): NtripFetch {
    val socket = Socket()
    try {
        bind(socket)
        socket.connect(InetSocketAddress(host, port), 10_000)
        socket.soTimeout = 8_000
        socket.getOutputStream().apply {
            write(ntripRequest(mount, username, password, gga))
            flush()
        }
        val input = socket.getInputStream()
        val (status, pending) = readNtripHeader(input)
        val failure = ntripErrorStatus(status)?.let { publicNtripError(it, password) }
        if (failure != null) return NtripFetch(emptyList(), failure)
        socket.soTimeout = 400
        val body = readOneSet(input, pending)
        return NtripFetch(rtcmMessages(body), null)
    } catch (e: Exception) {
        val name = e.javaClass.simpleName.ifBlank { "Exception" }
        return NtripFetch(emptyList(), publicNtripError(name, password))
    } finally {
        try {
            socket.close()
        } catch (_: Throwable) {
        }
    }
}

internal fun ntripRequest(mount: String, username: String, password: String, gga: String? = null): ByteArray {
    val path = mount.trim().replace("\r", "").replace("\n", "")
    val sb = StringBuilder()
    sb.append("GET /").append(path).append(" HTTP/1.0\r\n")
    sb.append("User-Agent: NTRIP wifi-mapper\r\n")
    sb.append("Accept: */*\r\n")
    sb.append("Connection: close\r\n")
    if (username.isNotEmpty() || password.isNotEmpty()) {
        val token = Base64.getEncoder().encodeToString("$username:$password".toByteArray(Charsets.UTF_8))
        sb.append("Authorization: Basic ").append(token).append("\r\n")
    }
    sb.append("\r\n")
    if (!gga.isNullOrBlank()) {
        sb.append(gga.replace("\r", "").replace("\n", "")).append("\r\n")
    }
    return sb.toString().toByteArray(Charsets.US_ASCII)
}

/** One GGA from the current fix, or null when there is no fix. No position is invented. */
internal fun ntripGga(fix: Fix?): String? {
    if (fix == null) return null
    if (!fix.lat.isFinite() || !fix.lon.isFinite()) return null
    if (abs(fix.lat) > 90.0 || abs(fix.lon) > 180.0) return null
    val time = fix.timeMs?.let { nmeaUtc(it) }.orEmpty()
    val (lat, ns) = nmeaAngle(fix.lat, longitude = false)
    val (lon, ew) = nmeaAngle(fix.lon, longitude = true)
    val alt = fix.altitudeM?.takeIf { it.isFinite() }?.let { java.lang.String.format(Locale.US, "%.1f", it) }.orEmpty()
    val body = "GPGGA,$time,$lat,$ns,$lon,$ew,1,,,$alt,M,,M,,"
    return "\$${body}*${nmeaChecksum(body)}"
}

/** `gps` when the request carried a sentence, otherwise `none`. */
internal fun ntripGgaSource(sentence: String?): String = if (sentence.isNullOrBlank()) "none" else "gps"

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

private fun readNtripHeader(input: InputStream): Pair<String, ByteArray> {
    val buf = ByteArrayOutputStream()
    while (buf.size() < 4096) {
        val b = input.read()
        if (b < 0) break
        buf.write(b)
        val all = buf.toByteArray()
        val n = all.size
        if (n >= 4 && all[n - 4] == 13.toByte() && all[n - 3] == 10.toByte() && all[n - 2] == 13.toByte() && all[n - 1] == 10.toByte()) {
            val text = all.toString(Charsets.ISO_8859_1)
            val status = text.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty()
            return status to ByteArray(0)
        }
    }
    val all = buf.toByteArray()
    val text = all.toString(Charsets.ISO_8859_1)
    val status = text.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty()
    val marker = text.indexOf("\r\n")
    val rest = if (marker >= 0) all.copyOfRange((marker + 2).coerceAtMost(all.size), all.size) else ByteArray(0)
    return status to rest
}

private fun readOneSet(input: InputStream, pending: ByteArray): ByteArray {
    val out = ByteArrayOutputStream()
    if (pending.isNotEmpty()) out.write(pending)
    val buf = ByteArray(2048)
    val deadline = System.currentTimeMillis() + 2_000L
    while (out.size() < 32 * 1024 && System.currentTimeMillis() < deadline) {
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
