package com.davidlang.wifimapper

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DhcpHostnameTest {
    @Test
    fun deviceNameIsNotDhcpHostnameWhenNoCaptureExists() {
        val deviceLabel = "Pixel"
        val fields = dhcpHostnameFields(deviceLabel, null)
        assertTrue(deviceLabel.isNotEmpty())
        assertNull(fields.hostname)
        assertEquals(true, fields.unavailable)
        assertEquals("not_available", fields.outcome)
        val line = RecordedLine(
            seq = 1,
            type = "run",
            device = "d",
            run = "r",
            level = "L",
            clocks = Clocks(1L, 2L),
            runInfo = RunInfo(
                deviceLabel = deviceLabel,
                dhcpHostname = fields.hostname,
                dhcpHostnameUnavailable = fields.unavailable,
            ),
        )
        val json = JSONObject(line.text())
        assertEquals(1, json.getInt("v"))
        assertEquals("Pixel", json.getString("device_label"))
        assertFalse(json.has("dhcp_hostname"))
        assertEquals(true, json.getBoolean("dhcp_hostname_unavailable"))
        assertFalse(repoFile("app/src/main/kotlin/com/davidlang/wifimapper/RecordingActivity.kt").readText().contains("dhcpHostname = base.deviceLabel"))
        val associated = associationAtStart(Association(associated = true, ssid = "lan"))
        assertEquals("not_observed", associated.dhcpOutcome)
        assertNull(associated.dhcpHostname)
        assertEquals(true, associated.dhcpHostnameUnavailable)
        val away = associationAtStart(Association(associated = false))
        assertEquals("not_available", away.dhcpOutcome)
        assertNull(away.dhcpHostname)
        val activity = repoFile("app/src/main/kotlin/com/davidlang/wifimapper/RecordingActivity.kt").readText()
        val begin = activity.substring(activity.indexOf("private fun beginRecording"), activity.indexOf("private fun useLevel"))
        val startAt = begin.indexOf("recorder.start")
        assertTrue(startAt > 0)
        assertFalse(begin.substring(0, startAt).contains("attachLinkNames"))
        assertFalse(begin.substring(0, startAt).contains(".join("))
    }

    @Test
    fun requestOption12SurvivesAnAckWithoutIt() {
        val request = dhcpPacket(
            op = 1,
            messageType = DHCP_REQUEST,
            options = listOf(
                12 to "pixel-walk".toByteArray(Charsets.US_ASCII),
                15 to "example.com".toByteArray(Charsets.US_ASCII),
                81 to option81("pixel-walk.example.com"),
                1 to byteArrayOf(255.toByte(), 255.toByte(), 255.toByte(), 0.toByte()),
            ),
        )
        val ack = dhcpPacket(
            op = 2,
            messageType = DHCP_ACK,
            options = listOf(
                15 to "example.com".toByteArray(Charsets.US_ASCII),
                54 to byteArrayOf(192.toByte(), 168.toByte(), 1.toByte(), 1.toByte()),
            ),
        )
        val facts = dhcpFacts(listOf(request, ack))
        assertEquals("got", facts.outcome)
        assertEquals("pixel-walk", facts.hostname)
        assertNull(facts.unavailable)
        assertEquals(
            listOf("request" to 12, "request" to 15, "request" to 81, "ack" to 15),
            facts.entries.map { it.side to it.id },
        )
        assertEquals("pixel-walk", facts.entries[0].text)
        assertEquals(hexBytes("pixel-walk".toByteArray(Charsets.US_ASCII)), facts.entries[0].hex)
        assertEquals("example.com", facts.entries[1].text)
        assertEquals("pixel-walk.example.com", facts.entries[2].text)
        assertEquals("example.com", facts.entries[3].text)
        assertEquals("ack", facts.entries[3].side)
        assertTrue(facts.entries.none { it.id == 1 || it.id == 53 || it.id == 54 })
        val again = dhcpFacts(listOf(request, ack))
        assertEquals(facts.hostname, again.hostname)
        assertNull(again.unavailable)
    }

    @Test
    fun requestWithoutHostnameSetsUnavailableAndAckAloneDoesNot() {
        val request = dhcpPacket(
            op = 1,
            messageType = DHCP_REQUEST,
            options = listOf(15 to "lan".toByteArray(Charsets.US_ASCII), 1 to byteArrayOf(255.toByte(), 0.toByte(), 0.toByte(), 0.toByte())),
        )
        val bare = dhcpFacts(listOf(request))
        assertNull(bare.hostname)
        assertEquals(true, bare.unavailable)
        assertEquals(15, bare.entries.single().id)
        assertEquals("lan", bare.entries.single().text)
        val ack = dhcpPacket(op = 2, messageType = DHCP_ACK, options = listOf(15 to "lan".toByteArray(Charsets.US_ASCII)))
        val onlyAck = dhcpFacts(listOf(ack))
        assertNull(onlyAck.hostname)
        assertNull(onlyAck.unavailable)
        assertEquals("ack", onlyAck.entries.single().side)
        val from81 = dhcpFacts(listOf(dhcpPacket(1, DHCP_REQUEST, listOf(81 to option81("handset.lan")))))
        assertEquals("handset.lan", from81.hostname)
        assertNull(from81.unavailable)
        val plain = dhcpFacts(listOf(dhcpPacket(1, DHCP_REQUEST, listOf(81 to option81("plain", wire = false)))))
        assertEquals("plain", plain.entries.single().text)
        val binary = dhcpFacts(listOf(dhcpPacket(1, DHCP_REQUEST, listOf(12 to byteArrayOf(0x01.toByte())))))
        assertEquals("01", binary.entries.single().hex)
        assertNull(binary.entries.single().text)
        assertEquals(true, binary.unavailable)
        val offer = dhcpPacket(2, 2, listOf(12 to "nope".toByteArray(Charsets.US_ASCII)))
        assertTrue(dhcpFacts(listOf(offer)).entries.isEmpty())
    }

    @Test
    fun ptrIsKeptOnlyWhenTheForwardLookupMatches() {
        val got = decidePtr(true, 29, "10.0.2.1", "lan", "phone.lan", listOf("10.0.2.1"), queried = true)
        assertEquals("got", got.outcome)
        assertEquals("phone.lan", got.ptr)
        assertEquals("lan", got.domains)
        assertNull(got.reason)
        val mismatch = decidePtr(true, 29, "10.0.2.1", "lan", "phone.lan", listOf("10.9.9.9"), queried = true)
        assertEquals("failed", mismatch.outcome)
        assertEquals("forward_mismatch", mismatch.reason)
        assertNull(mismatch.ptr)
        assertEquals("lan", mismatch.domains)
        val old = decidePtr(true, 28, "10.0.2.1", "lan", "phone.lan", listOf("10.0.2.1"), queried = true)
        assertEquals("not_available", old.outcome)
        assertNull(old.ptr)
        assertEquals("lan", old.domains)
        val away = decidePtr(false, 34, "10.0.2.1", "lan", "phone.lan", listOf("10.0.2.1"), queried = true)
        assertEquals("not_available", away.outcome)
        assertNull(away.domains)
        assertNull(away.ptr)
        val qname = ipv4PtrName("10.0.2.1")
        assertEquals("1.2.0.10.in-addr.arpa", qname)
        val names = dnsPtrNames(ptrAnswer("1.2.0.10.in-addr.arpa", "phone.lan"))
        assertEquals(listOf("phone.lan"), names)
    }

    @Test
    fun rootedListenIsUdp67And68OnlyAndDoesNotJoin() {
        assertFalse(dhcpShouldStart(associated = false, suIsFile = true, helper = "/helper"))
        assertFalse(dhcpShouldStart(associated = true, suIsFile = false, helper = "/helper"))
        assertFalse(dhcpShouldStart(associated = true, suIsFile = true, helper = null))
        assertTrue(dhcpShouldStart(associated = true, suIsFile = true, helper = "/helper"))
        val request = dhcpPacket(1, DHCP_REQUEST, listOf(12 to "a".toByteArray(Charsets.US_ASCII)))
        val ack = dhcpPacket(2, DHCP_ACK, listOf(15 to "b".toByteArray(Charsets.US_ASCII)))
        assertFalse(dhcpExchangeComplete(listOf(request)))
        assertTrue(dhcpExchangeComplete(listOf(request, ack)))
        val kotlin = listOf(
            "app/src/main/kotlin/com/davidlang/wifimapper/Dhcp.kt",
            "app/src/main/kotlin/com/davidlang/wifimapper/Platform.kt",
            "app/src/main/kotlin/com/davidlang/wifimapper/RecordingActivity.kt",
        ).joinToString("\n") { repoFile(it).readText() }
        assertFalse(kotlin.contains("AF_PACKET"))
        assertFalse(kotlin.contains("SOCK_RAW"))
        assertFalse(kotlin.contains("DatagramSocket"))
        assertFalse(repoFile("app/src/main/kotlin/com/davidlang/wifimapper/Dhcp.kt").readText().contains("requestOpenJoin"))
        val helper = repoFile("app/src/main/dhcp-listen/dhcp-listen.c").readText()
        assertTrue(helper.contains("67"))
        assertTrue(helper.contains("68"))
        assertTrue(helper.contains("AF_PACKET"))
        assertTrue(helper.contains("SO_ATTACH_FILTER"))
        assertFalse(helper.contains("ETH_P_ALL"))
        assertFalse(helper.contains("SOCK_RAW"))
        for (abi in listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")) {
            val bin = repoFile("app/src/main/jniLibs/$abi/libdhcp_listen.so")
            assertTrue(bin.isFile)
            assertTrue(bin.length() > 0L)
        }
        val doc = repoFile("docs/wifi-mapper-file-format.md").readText()
        assertFalse(doc.contains("`dhcp_hostname` is `device_label`"))
        assertFalse(doc.contains("No hostname is read from a DHCP ACK"))
        assertTrue(doc.contains("`ptr_outcome`"))
        assertTrue(doc.contains("`ptr_reason`"))
        assertTrue(doc.contains("`forward_mismatch`"))
        assertTrue(doc.contains("`domains`"))
        assertTrue(doc.contains("`dhcp_outcome`"))
        assertTrue(doc.contains("`not_observed`"))
        assertTrue(doc.contains("before the join"))
        assertTrue(doc.contains("`dhcp`"))
        assertTrue(doc.contains("`side`"))
        assertTrue(doc.contains("`text`"))
        assertTrue(doc.contains("Schema `v` stays 1"))
    }

    private fun ptrAnswer(question: String, answer: String): ByteArray {
        val qname = dnsWire(question)
        val rdata = dnsWire(answer)
        val out = ByteArray(12 + qname.size + 4 + 12 + rdata.size)
        out[2] = 0x81.toByte()
        out[3] = 0x80.toByte()
        out[5] = 1
        out[7] = 1
        qname.copyInto(out, 12)
        val qtype = 12 + qname.size
        out[qtype] = 0
        out[qtype + 1] = 12
        out[qtype + 3] = 1
        val ans = qtype + 4
        out[ans] = 0xC0.toByte()
        out[ans + 1] = 12
        out[ans + 3] = 12
        out[ans + 5] = 1
        out[ans + 10] = (rdata.size ushr 8).toByte()
        out[ans + 11] = (rdata.size and 0xff).toByte()
        rdata.copyInto(out, ans + 12)
        return out
    }

    private fun repoFile(name: String): File {
        var dir = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (true) {
            val candidate = File(dir, name)
            if (candidate.isFile) return candidate
            dir = dir.parentFile ?: return File(name)
        }
    }
}
