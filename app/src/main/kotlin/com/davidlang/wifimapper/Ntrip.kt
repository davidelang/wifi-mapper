package com.davidlang.wifimapper

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.Base64

internal data class NtripFetch(val messages: List<ByteArray>, val error: String?)

/** One TCP connection, one correction set, then the socket is closed. */
internal fun fetchNtripSet(
    host: String,
    port: Int,
    mount: String,
    username: String,
    password: String,
    bind: (Socket) -> Unit = {},
): NtripFetch {
    val socket = Socket()
    try {
        bind(socket)
        socket.connect(InetSocketAddress(host, port), 10_000)
        socket.soTimeout = 8_000
        socket.getOutputStream().apply {
            write(ntripRequest(mount, username, password))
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

internal fun ntripRequest(mount: String, username: String, password: String): ByteArray {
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
    return sb.toString().toByteArray(Charsets.US_ASCII)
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
