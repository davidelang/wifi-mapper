package com.davidlang.wifimapper

import android.content.Context
import android.net.ConnectivityManager
import android.net.DnsResolver
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.CancellationSignal
import android.os.SystemClock
import java.io.File
import java.net.InetAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

data class DhcpFacts(
    val outcome: String,
    val hostname: String? = null,
    val unavailable: Boolean? = null,
    val entries: List<DhcpOption> = emptyList(),
)

data class PtrFacts(
    val ptr: String? = null,
    val outcome: String,
    val reason: String? = null,
    val domains: String? = null,
)

/** Access-point reverse lookup. Not the phone's association `ptr` fields. */
data class RdnsFacts(
    val name: String? = null,
    val outcome: String,
    val reason: String? = null,
)

/** Client discover, request, and inform are `request`. Only a DHCPACK is `ack`. */
internal const val DHCP_DISCOVER = 1
internal const val DHCP_REQUEST = 3
internal const val DHCP_ACK = 5
internal const val DHCP_INFORM = 8

private const val DHCP_WAIT_MS = 4_000L
private const val PTR_WAIT_MS = 2_000L
private const val DHCP_COOKIE_0 = 99
private const val DHCP_COOKIE_1 = 130
private const val DHCP_COOKIE_2 = 83
private const val DHCP_COOKIE_3 = 99

/**
 * Hostname from a capture. [deviceLabel] is never copied.
 * A null capture is no listen: hostname omitted, `dhcp_hostname_unavailable` true.
 */
fun dhcpHostnameFields(deviceLabel: String?, payloads: List<ByteArray>?): DhcpFacts {
    if (deviceLabel != null && payloads == null) return noDhcpCapture()
    return dhcpFacts(payloads)
}

internal fun dhcpFacts(payloads: List<ByteArray>?): DhcpFacts {
    if (payloads == null) return noDhcpCapture()
    val messages = payloads.mapNotNull { parseDhcpMessage(it) }
    if (messages.isEmpty()) {
        return DhcpFacts(outcome = "timed_out", hostname = null, unavailable = true)
    }
    val entries = ArrayList<DhcpOption>()
    var hostname: String? = null
    var sawRequest = false
    var requestNamed = false
    for (message in messages) {
        for (option in message.options) {
            if (option.id != 12 && option.id != 15 && option.id != 81) continue
            val text = dhcpOptionText(option.id, option.value)
            entries.add(DhcpOption(message.side, option.id, hexBytes(option.value), text))
        }
        if (message.side != "request") continue
        sawRequest = true
        val name = requestHostname(message.options)
        if (name != null) {
            if (hostname == null) hostname = name
            requestNamed = true
        }
    }
    val unavailable = when {
        sawRequest && !requestNamed -> true
        else -> null
    }
    if (sawRequest && !requestNamed) hostname = null
    return DhcpFacts(outcome = "got", hostname = hostname, unavailable = unavailable, entries = entries)
}

internal fun decidePtr(
    associated: Boolean,
    sdk: Int,
    ipv4: String?,
    domains: String?,
    answeredName: String?,
    forwardAddresses: List<String>?,
    queried: Boolean,
): PtrFacts {
    val suffix = domains?.trim()?.takeIf { it.isNotEmpty() }
    if (!associated) return PtrFacts(outcome = "not_available")
    if (sdk < 29 || ipv4.isNullOrBlank() || !queried) {
        return PtrFacts(outcome = "not_available", domains = suffix)
    }
    val name = answeredName?.trim()?.trimEnd('.')?.takeIf { it.isNotEmpty() }
    if (name == null || forwardAddresses == null) {
        return PtrFacts(outcome = "failed", reason = "no_answer", domains = suffix)
    }
    val want = ipv4.substringBefore('%')
    val matched = forwardAddresses.any { it.substringBefore('%') == want }
    if (!matched) return PtrFacts(outcome = "failed", reason = "forward_mismatch", domains = suffix)
    return PtrFacts(ptr = name, outcome = "got", domains = suffix)
}

/**
 * A kept name forward-resolves to [ipv4]. A mismatch does not become the name.
 * Not associated, no address, or no lookup is `not_available`.
 */
internal fun decideApRdns(
    associated: Boolean,
    ipv4: String?,
    sdk: Int,
    answeredName: String?,
    forwardAddresses: List<String>?,
    queried: Boolean,
): RdnsFacts {
    if (!associated || ipv4.isNullOrBlank()) return RdnsFacts(outcome = "not_available")
    if (sdk < 29 || !queried) return RdnsFacts(outcome = "not_available")
    val name = answeredName?.trim()?.trimEnd('.')?.takeIf { it.isNotEmpty() }
    if (name == null || forwardAddresses == null) return RdnsFacts(outcome = "failed", reason = "no_answer")
    val want = ipv4.substringBefore('%')
    val matched = forwardAddresses.any { it.substringBefore('%') == want }
    if (!matched) return RdnsFacts(outcome = "failed", reason = "forward_mismatch")
    return RdnsFacts(name = name, outcome = "got")
}

/** Rooted UDP listen only. Never starts a join. A missing su or helper starts nothing. */
internal fun dhcpShouldStart(associated: Boolean, suIsFile: Boolean, helper: String?): Boolean {
    return associated && suIsFile && !helper.isNullOrEmpty()
}

internal fun ownIpv4(addresses: List<IpAddress>): String? {
    val v4 = addresses.filter { '.' in it.address && ':' !in it.address }
    return v4.firstOrNull { it.scope != "link-local" }?.address ?: v4.firstOrNull()?.address
}

internal fun ipv4PtrName(host: String): String? {
    val parts = host.substringBefore('%').split('.')
    if (parts.size != 4) return null
    if (parts.any { it.toIntOrNull() !in 0..255 }) return null
    return "${parts[3]}.${parts[2]}.${parts[1]}.${parts[0]}.in-addr.arpa"
}

internal fun dhcpHelperPath(nativeLibraryDir: String?): String? {
    if (nativeLibraryDir.isNullOrEmpty()) return null
    val file = File(nativeLibraryDir, "libdhcp_listen.so")
    return if (file.isFile) file.absolutePath else null
}

internal fun dhcpPacket(op: Int, messageType: Int, options: List<Pair<Int, ByteArray>> = emptyList()): ByteArray {
    var size = 240 + 3 + 1
    for ((_, value) in options) size += 2 + value.size
    val out = ByteArray(size)
    out[0] = op.toByte()
    out[1] = 1
    out[2] = 6
    out[236] = DHCP_COOKIE_0.toByte()
    out[237] = DHCP_COOKIE_1.toByte()
    out[238] = DHCP_COOKIE_2.toByte()
    out[239] = DHCP_COOKIE_3.toByte()
    var i = 240
    out[i++] = 53
    out[i++] = 1
    out[i++] = messageType.toByte()
    for ((code, value) in options) {
        out[i++] = code.toByte()
        out[i++] = value.size.toByte()
        value.copyInto(out, i)
        i += value.size
    }
    out[i] = 255.toByte()
    return out
}

internal fun option81(name: String, wire: Boolean = true): ByteArray {
    val body = if (wire) dnsWire(name) else name.toByteArray(Charsets.US_ASCII)
    val flags = if (wire) 0x04 else 0
    return byteArrayOf(flags.toByte(), 0.toByte(), 0.toByte()) + body
}

internal fun dnsWire(name: String): ByteArray {
    val labels = name.trim('.').split('.').filter { it.isNotEmpty() }
    val out = ArrayList<Byte>()
    for (label in labels) {
        val bytes = label.toByteArray(Charsets.US_ASCII)
        out.add(bytes.size.toByte())
        for (b in bytes) out.add(b)
    }
    out.add(0)
    return out.toByteArray()
}

internal fun dnsQuery(id: Int, name: String, type: Int): ByteArray {
    val qname = dnsWire(name)
    val out = ByteArray(12 + qname.size + 4)
    out[0] = (id ushr 8).toByte()
    out[1] = (id and 0xff).toByte()
    out[2] = 0x01
    out[5] = 1
    qname.copyInto(out, 12)
    val at = 12 + qname.size
    out[at] = (type ushr 8).toByte()
    out[at + 1] = (type and 0xff).toByte()
    out[at + 3] = 1
    return out
}

/** PTR targets in the answer section. A non-zero rcode yields none. */
internal fun dnsPtrNames(message: ByteArray): List<String> {
    if (message.size < 12 || (message[3].toInt() and 0x0f) != 0) return emptyList()
    val questions = u16(message, 4)
    val answers = u16(message, 6)
    var off = 12
    repeat(questions) {
        off = skipDnsName(message, off) ?: return emptyList()
        if (off + 4 > message.size) return emptyList()
        off += 4
    }
    val names = ArrayList<String>()
    repeat(answers) {
        val after = skipDnsName(message, off) ?: return names
        if (after + 10 > message.size) return names
        val type = u16(message, after)
        val rdlen = u16(message, after + 8)
        val rdata = after + 10
        if (rdata + rdlen > message.size) return names
        if (type == 12) {
            val name = readDnsName(message, rdata)?.first?.trimEnd('.')
            if (!name.isNullOrEmpty()) names.add(name)
        }
        off = rdata + rdlen
    }
    return names
}

/** True once both a request and an ACK have been parsed. The listen stops then. */
internal fun dhcpExchangeComplete(payloads: List<ByteArray>): Boolean {
    var request = false
    var ack = false
    for (payload in payloads) {
        val side = parseDhcpMessage(payload)?.side ?: continue
        if (side == "request") request = true
        if (side == "ack") ack = true
    }
    return request && ack
}

private data class RawOption(val id: Int, val value: ByteArray)

private data class DhcpMessage(val side: String, val options: List<RawOption>)

private fun noDhcpCapture(): DhcpFacts {
    return DhcpFacts(outcome = "not_available", hostname = null, unavailable = true)
}

private fun parseDhcpMessage(payload: ByteArray): DhcpMessage? {
    if (payload.size < 240) return null
    if (payload[236].toInt() and 0xff != DHCP_COOKIE_0) return null
    if (payload[237].toInt() and 0xff != DHCP_COOKIE_1) return null
    if (payload[238].toInt() and 0xff != DHCP_COOKIE_2) return null
    if (payload[239].toInt() and 0xff != DHCP_COOKIE_3) return null
    val options = ArrayList<RawOption>()
    var type: Int? = null
    var i = 240
    while (i < payload.size) {
        val code = payload[i].toInt() and 0xff
        if (code == 255) break
        if (code == 0) {
            i += 1
            continue
        }
        if (i + 1 >= payload.size) break
        val len = payload[i + 1].toInt() and 0xff
        val start = i + 2
        if (start + len > payload.size) break
        val value = payload.copyOfRange(start, start + len)
        if (code == 53 && value.isNotEmpty()) type = value[0].toInt() and 0xff
        options.add(RawOption(code, value))
        i = start + len
    }
    val side = dhcpSide(payload[0].toInt() and 0xff, type) ?: return null
    return DhcpMessage(side, options)
}

private fun dhcpSide(op: Int, type: Int?): String? = when (type) {
    DHCP_DISCOVER, DHCP_REQUEST, DHCP_INFORM -> "request"
    DHCP_ACK -> "ack"
    null -> when (op) {
        1 -> "request"
        2 -> "ack"
        else -> null
    }
    else -> null
}

private fun requestHostname(options: List<RawOption>): String? {
    val host = options.firstOrNull { it.id == 12 }?.let { dhcpOptionText(12, it.value) }
    if (host != null) return host
    return options.firstOrNull { it.id == 81 }?.let { dhcpOptionText(81, it.value) }
}

internal fun dhcpOptionText(id: Int, value: ByteArray): String? = when (id) {
    12, 15 -> asciiDhcp(value)
    81 -> fqdnText(value)
    else -> null
}

private fun asciiDhcp(value: ByteArray): String? {
    var end = value.size
    if (end > 0 && value[end - 1] == 0.toByte()) end -= 1
    if (end <= 0) return null
    for (i in 0 until end) {
        val b = value[i].toInt() and 0xff
        if (b !in 32..126) return null
    }
    return String(value, 0, end, Charsets.US_ASCII)
}

private fun fqdnText(value: ByteArray): String? {
    if (value.size < 4) return null
    val flags = value[0].toInt() and 0xff
    val name = value.copyOfRange(3, value.size)
    return if (flags and 0x04 != 0) readDnsName(name, 0)?.first?.trimEnd('.') else asciiDhcp(name)
}

private fun u16(bytes: ByteArray, offset: Int): Int {
    return ((bytes[offset].toInt() and 0xff) shl 8) or (bytes[offset + 1].toInt() and 0xff)
}

private fun skipDnsName(packet: ByteArray, offset: Int): Int? {
    var i = offset
    var jumps = 0
    while (i < packet.size && jumps < 16) {
        val len = packet[i].toInt() and 0xff
        if (len == 0) return i + 1
        if (len and 0xc0 == 0xc0) return if (i + 1 < packet.size) i + 2 else null
        if (i + 1 + len > packet.size) return null
        i += 1 + len
        jumps += 1
    }
    return null
}

private fun readDnsName(packet: ByteArray, offset: Int): Pair<String, Int>? {
    val labels = ArrayList<String>()
    var i = offset
    var end = -1
    var jumps = 0
    while (i < packet.size && jumps < 16) {
        val len = packet[i].toInt() and 0xff
        if (len == 0) {
            if (end < 0) end = i + 1
            return labels.joinToString(".") to end
        }
        if (len and 0xc0 == 0xc0) {
            if (i + 1 >= packet.size) return null
            if (end < 0) end = i + 2
            i = ((len and 0x3f) shl 8) or (packet[i + 1].toInt() and 0xff)
            jumps += 1
            continue
        }
        if (i + 1 + len > packet.size) return null
        val label = asciiDhcp(packet.copyOfRange(i + 1, i + 1 + len)) ?: return null
        labels.add(label)
        i += 1 + len
    }
    return null
}

private data class WifiLink(val network: Network?, val domains: String?, val iface: String? = null)

/**
 * PTR and DHCP for an association the phone already has. Does not join a network.
 * Not associated, or no su: `not_available` and no listen is started.
 */
fun attachLinkNames(context: Context, association: Association): Association {
    if (!association.associated) {
        val none = dhcpFacts(null)
        return association.copy(
            ptrOutcome = "not_available",
            dhcpOutcome = none.outcome,
            dhcpHostname = none.hostname,
            dhcpHostnameUnavailable = none.unavailable,
        )
    }
    val ipv4 = ownIpv4(association.addresses.orEmpty())
    val link = readWifiLink(context, ipv4)
    val ptrRef = AtomicReference<PtrFacts>()
    val ptrThread = Thread({
        ptrRef.set(queryPtr(link, ipv4))
    }, "ptr-lookup")
    ptrThread.isDaemon = true
    ptrThread.start()
    try {
        AppClock.join(ptrThread, PTR_WAIT_MS + 500L)
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
    }
    LinkNames.stop()
    try {
        AppClock.join(ptrThread, 500)
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
    }
    val ptr = ptrRef.get() ?: decidePtr(true, Build.VERSION.SDK_INT, ipv4, link.domains, null, null, queried = false)
    return association.copy(
        ptr = ptr.ptr,
        ptrOutcome = ptr.outcome,
        ptrReason = ptr.reason,
        domains = ptr.domains,
        dhcpOutcome = "not_observed",
        dhcpHostname = null,
        dhcpHostnameUnavailable = true,
    )
}

/** Local Wi-Fi facts plus the start DHCP outcome. Starts no listen and does not join. */
internal fun associationAtStart(association: Association): Association {
    val outcome = if (association.associated) "not_observed" else "not_available"
    return association.copy(
        dhcpOutcome = outcome,
        dhcp = null,
        dhcpHostname = null,
        dhcpHostnameUnavailable = true,
    )
}

/**
 * Starts the UDP 67/68 listen now, before the caller joins.
 * A missing su or helper starts nothing and records `not_available`.
 */
internal fun beginJoinedDhcp(context: Context): JoinedDhcp {
    val su = suBinary()
    val helper = dhcpHelperPath(context.applicationInfo.nativeLibraryDir)
    val suFile = su != "su" && File(su).isFile
    if (!dhcpShouldStart(associated = true, suIsFile = suFile, helper = helper)) {
        return JoinedDhcp(null, AtomicReference(DhcpFacts(outcome = "not_available", unavailable = true)))
    }
    val box = AtomicReference<DhcpFacts?>(null)
    val thread = Thread({
        box.set(queryDhcp(context))
    }, "dhcp-listen")
    thread.isDaemon = true
    thread.start()
    return JoinedDhcp(thread, box)
}

internal class JoinedDhcp(
    private val worker: Thread?,
    private val facts: AtomicReference<DhcpFacts?>,
) {
    fun await(): DhcpFacts {
        val thread = worker ?: return facts.get() ?: DhcpFacts(outcome = "not_available", unavailable = true)
        try {
            AppClock.join(thread, DHCP_WAIT_MS + 1_000L)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        return facts.get() ?: DhcpFacts(outcome = "timed_out", unavailable = true)
    }

    fun cancel() {
        DhcpListen.stop()
        val running = worker
        if (running != null) {
            try {
                AppClock.join(running, 500)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
        DhcpListen.stop()
        if (running != null) {
            try {
                AppClock.join(running, 500)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }
}

internal object LinkNames {
    private val ptrCancel = AtomicReference<CancellationSignal?>(null)

    fun stop() {
        val signal = ptrCancel.getAndSet(null)
        try {
            signal?.cancel()
        } catch (_: Throwable) {
        }
    }

    fun replacePtr(signal: CancellationSignal) {
        val previous = ptrCancel.getAndSet(signal)
        try {
            previous?.cancel()
        } catch (_: Throwable) {
        }
    }
}

private fun queryPtr(link: WifiLink, ipv4: String?): PtrFacts {
    val sdk = Build.VERSION.SDK_INT
    if (sdk < 29 || link.network == null || ipv4.isNullOrBlank()) {
        return decidePtr(true, sdk, ipv4, link.domains, null, null, queried = false)
    }
    val signal = CancellationSignal()
    LinkNames.replacePtr(signal)
    if (signal.isCanceled) {
        return decidePtr(true, sdk, ipv4, link.domains, null, null, queried = false)
    }
    val name = PtrDns.ptr(link.network, ipv4, signal)
    if (name == null) {
        return decidePtr(true, sdk, ipv4, link.domains, null, null, queried = !signal.isCanceled)
    }
    val forward = if (signal.isCanceled) null else PtrDns.forward(link.network, name, signal)
    return decidePtr(true, sdk, ipv4, link.domains, name, forward, queried = true)
}

/** Reverse lookup of an access-point address on the Wi-Fi network. Does not join and does not write `ptr`. */
internal fun apReverseFacts(context: Context, association: Association, apIpv4: String?): RdnsFacts {
    val sdk = Build.VERSION.SDK_INT
    if (!association.associated || apIpv4.isNullOrBlank()) {
        return decideApRdns(association.associated, apIpv4, sdk, null, null, queried = false)
    }
    val own = ownIpv4(association.addresses.orEmpty())
    val link = readWifiLink(context, own)
    return queryApReverse(link, apIpv4, sdk)
}

internal fun wifiLinkIface(context: Context, ipv4: String?): String? = readWifiLink(context, ipv4).iface

private fun queryApReverse(link: WifiLink, ipv4: String, sdk: Int): RdnsFacts {
    if (sdk < 29 || link.network == null) {
        return decideApRdns(true, ipv4, sdk, null, null, queried = false)
    }
    val signal = CancellationSignal()
    val name = PtrDns.ptr(link.network, ipv4, signal)
    if (name == null) {
        return decideApRdns(true, ipv4, sdk, null, null, queried = !signal.isCanceled)
    }
    val forward = if (signal.isCanceled) null else PtrDns.forward(link.network, name, signal)
    return decideApRdns(true, ipv4, sdk, name, forward, queried = true)
}

private fun queryDhcp(context: Context): DhcpFacts {
    val su = suBinary()
    val helper = dhcpHelperPath(context.applicationInfo.nativeLibraryDir)
    val suFile = su != "su" && File(su).isFile
    if (!dhcpShouldStart(associated = true, suIsFile = suFile, helper = helper)) {
        return dhcpHostnameFields(null, null)
    }
    val payloads = DhcpListen.listen(su, helper!!, DHCP_WAIT_MS)
    return dhcpHostnameFields(null, payloads)
}

private fun readWifiLink(context: Context, ipv4: String?): WifiLink {
    val cm = context.getSystemService(ConnectivityManager::class.java) ?: return WifiLink(null, null)
    val networks = try {
        cm.allNetworks
    } catch (_: Throwable) {
        return WifiLink(null, null)
    }
    var fallback: WifiLink? = null
    for (network in networks) {
        val caps = try {
            cm.getNetworkCapabilities(network)
        } catch (_: Throwable) {
            null
        } ?: continue
        if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) continue
        val props = try {
            cm.getLinkProperties(network)
        } catch (_: Throwable) {
            null
        }
        val domains = linkDomains(props)
        val iface = try {
            props?.interfaceName?.trim()?.takeIf { it.isNotEmpty() }
        } catch (_: Throwable) {
            null
        }
        val link = WifiLink(network, domains, iface)
        if (fallback == null) fallback = link
        if (ipv4 != null && props != null && linkHasIpv4(props, ipv4)) return link
    }
    return fallback ?: WifiLink(null, null)
}

private fun linkDomains(props: LinkProperties?): String? {
    return props?.domains?.trim()?.takeIf { it.isNotEmpty() }
}

private fun linkHasIpv4(props: LinkProperties, ipv4: String): Boolean {
    val want = ipv4.substringBefore('%')
    val addresses = try {
        props.linkAddresses
    } catch (_: Throwable) {
        return false
    }
    for (link in addresses) {
        val host = link.address?.hostAddress?.substringBefore('%') ?: continue
        if (host == want) return true
    }
    return false
}

/** API 29 DnsResolver. Not referenced on older releases. */
private object PtrDns {
    fun ptr(network: Network, ipv4: String, signal: CancellationSignal): String? {
        val qname = ipv4PtrName(ipv4) ?: return null
        val answer = raw(network, dnsQuery(1, qname, 12), signal) ?: return null
        return dnsPtrNames(answer).firstOrNull()
    }

    fun forward(network: Network, name: String, signal: CancellationSignal): List<String>? {
        val box = AtomicReference<List<String>?>()
        val latch = CountDownLatch(1)
        val executor = AppClock.singleThread()
        try {
            DnsResolver.getInstance().query(
                network,
                name,
                DnsResolver.FLAG_EMPTY,
                executor,
                signal,
                object : DnsResolver.Callback<List<InetAddress>> {
                    override fun onAnswer(answer: List<InetAddress>, rcode: Int) {
                        if (rcode == 0) {
                            box.set(answer.mapNotNull { it.hostAddress?.substringBefore('%') })
                        }
                        latch.countDown()
                    }

                    override fun onError(error: DnsResolver.DnsException) {
                        latch.countDown()
                    }
                },
            )
            AppClock.await(latch, PTR_WAIT_MS)
        } catch (_: Throwable) {
        } finally {
            executor.shutdownNow()
        }
        return box.get()
    }

    private fun raw(network: Network, query: ByteArray, signal: CancellationSignal): ByteArray? {
        val box = AtomicReference<ByteArray?>()
        val latch = CountDownLatch(1)
        val executor = AppClock.singleThread()
        try {
            DnsResolver.getInstance().rawQuery(
                network,
                query,
                DnsResolver.FLAG_EMPTY,
                executor,
                signal,
                object : DnsResolver.Callback<ByteArray> {
                    override fun onAnswer(answer: ByteArray, rcode: Int) {
                        if (rcode == 0) box.set(answer)
                        latch.countDown()
                    }

                    override fun onError(error: DnsResolver.DnsException) {
                        latch.countDown()
                    }
                },
            )
            AppClock.await(latch, PTR_WAIT_MS)
        } catch (_: Throwable) {
        } finally {
            executor.shutdownNow()
        }
        return box.get()
    }
}

private object DhcpListen {
    private val lock = Object()
    private var process: Process? = null

    fun stop() {
        val proc = synchronized(lock) {
            val current = process
            process = null
            current
        }
        end(proc)
    }

    /** Null when the process could not start. An empty list is a finished wait with no message. */
    fun listen(su: String, helper: String, waitMs: Long): List<ByteArray>? {
        val proc = try {
            ProcessBuilder(su, "-c", helper).start()
        } catch (_: Throwable) {
            return null
        }
        Thread({
            try {
                val err = proc.errorStream
                val buf = ByteArray(256)
                while (err.read(buf) >= 0) {
                }
            } catch (_: Throwable) {
            }
        }, "dhcp-err").apply { isDaemon = true }.start()
        synchronized(lock) {
            if (process != null) {
                end(proc)
                return null
            }
            process = proc
        }
        return try {
            readUntil(proc, waitMs)
        } finally {
            val current = synchronized(lock) {
                val owned = process === proc
                if (owned) process = null
                if (owned) proc else null
            }
            end(current ?: proc)
        }
    }

    private fun readUntil(proc: Process, waitMs: Long): List<ByteArray> {
        val lines = LinkedBlockingQueue<String?>()
        val reader = Thread({
            try {
                proc.inputStream.bufferedReader(Charsets.US_ASCII).use { input ->
                    while (true) {
                        val line = input.readLine() ?: break
                        lines.offer(line)
                    }
                }
            } catch (_: Throwable) {
            } finally {
                lines.offer(null)
            }
        }, "dhcp-read")
        reader.isDaemon = true
        reader.start()
        val payloads = ArrayList<ByteArray>()
        val end = AppClock.monoMs() + waitMs
        try {
            while (AppClock.monoMs() < end && !dhcpExchangeComplete(payloads)) {
                val remain = end - AppClock.monoMs()
                if (remain <= 0L) break
                val line = AppClock.poll(lines, remain) ?: break
                val bytes = hexToBytes(line) ?: continue
                payloads.add(bytes)
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } finally {
            end(proc)
            try {
                AppClock.join(reader, 200)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
        return payloads
    }

    private fun end(proc: Process?) {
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
}
