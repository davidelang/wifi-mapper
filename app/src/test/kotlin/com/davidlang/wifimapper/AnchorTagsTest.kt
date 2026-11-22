package com.davidlang.wifimapper

import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets

class AnchorTagsTest {
    @Test
    fun uidNormalizationAndFormatting() {
        val bytes4 = byteArrayOf(0x04, 0xa1.toByte(), 0x2b, 0x3c)
        assertEquals("04:a1:2b:3c", formatNfcUid(bytes4))
        assertEquals("04:a1:2b:3c", normalizeNfcUid("04:A1:2B:3C"))
        assertEquals("04:a1:2b:3c", normalizeNfcUid("nfc:04a12b3c"))
        assertEquals("04:a1:2b:3c", normalizeNfcUid("NFC: 04:a1:2b:3c "))
        assertEquals("04:a1:2b:3c", normalizeNfcUid("04-a1-2b-3c"))

        // 7-byte UID
        val bytes7 = byteArrayOf(0x04, 0x12, 0x34, 0x56, 0x78, 0x9a.toByte(), 0xbc.toByte())
        assertEquals("04:12:34:56:78:9a:bc", formatNfcUid(bytes7))
        assertEquals("04:12:34:56:78:9a:bc", normalizeNfcUid("04:12:34:56:78:9a:bc"))

        // Invalid UIDs
        assertNull(normalizeNfcUid(null))
        assertNull(normalizeNfcUid(""))
        assertNull(normalizeNfcUid("12:34")) // too short (2 bytes)
        assertNull(normalizeNfcUid("01:02:03:04:05:06:07:08:09:0a:0b")) // too long (11 bytes)
        assertNull(normalizeNfcUid("123")) // odd length
        assertNull(normalizeNfcUid("zz:yy:xx:ww")) // non-hex
    }

    @Test
    fun ndefTextPayloadParsing() {
        // UTF-8 with lang code "en" (len 2)
        // status byte: 0x02 (bit 7 = 0 for UTF-8, bits 0-5 = 2 for "en")
        val enBytes = "en".toByteArray(StandardCharsets.US_ASCII)
        val textBytes = "Desk Anchor 42".toByteArray(StandardCharsets.UTF_8)
        val payloadUtf8 = byteArrayOf(0x02) + enBytes + textBytes
        assertEquals("Desk Anchor 42", parseNdefTextPayload(payloadUtf8))

        // UTF-16 with lang code "fr" (len 2)
        // status byte: 0x82 (bit 7 = 1 for UTF-16, bits 0-5 = 2 for "fr")
        val frBytes = "fr".toByteArray(StandardCharsets.US_ASCII)
        val textUtf16 = "Porte Nord".toByteArray(StandardCharsets.UTF_16)
        val payloadUtf16 = byteArrayOf(0x82.toByte()) + frBytes + textUtf16
        assertEquals("Porte Nord", parseNdefTextPayload(payloadUtf16))

        // Empty payload
        assertNull(parseNdefTextPayload(byteArrayOf()))
        // Malformed payload
        assertNull(parseNdefTextPayload(byteArrayOf(0x10, 0x65)))
    }

    @Test
    fun ndefUriPayloadParsing() {
        // Prefix 0x04: "https://"
        val uriPayload1 = byteArrayOf(0x04) + "example.com/tag/room101".toByteArray(StandardCharsets.UTF_8)
        assertEquals("https://example.com/tag/room101", parseNdefUriPayload(uriPayload1))

        // Prefix 0x01: "http://www."
        val uriPayload2 = byteArrayOf(0x01) + "wifi-mapper.org/anchor".toByteArray(StandardCharsets.UTF_8)
        assertEquals("http://www.wifi-mapper.org/anchor", parseNdefUriPayload(uriPayload2))

        // Prefix 0x05: "tel:"
        val uriPayload3 = byteArrayOf(0x05) + "123456789".toByteArray(StandardCharsets.UTF_8)
        assertEquals("tel:123456789", parseNdefUriPayload(uriPayload3))

        // Prefix 0x00: raw / no prefix
        val uriPayloadRaw = byteArrayOf(0x00) + "geo:37.7749,-122.4194".toByteArray(StandardCharsets.UTF_8)
        assertEquals("geo:37.7749,-122.4194", parseNdefUriPayload(uriPayloadRaw))

        // Empty payload
        assertNull(parseNdefUriPayload(byteArrayOf()))
    }

    @Test
    fun tagTapDebouncerBehavior() {
        val debouncer = TagTapDebouncer(3000L)
        assertTrue(debouncer.shouldAccept("04:a1:2b:3c", 1000L))
        assertFalse(debouncer.shouldAccept("04:a1:2b:3c", 2000L)) // 1000ms later < 3000ms -> reject
        assertFalse(debouncer.shouldAccept("04:a1:2b:3c", 3999L)) // 2999ms later < 3000ms -> reject
        assertTrue(debouncer.shouldAccept("04:a1:2b:3c", 4001L))  // 3001ms later >= 3000ms -> accept

        // Different tag is accepted immediately
        assertTrue(debouncer.shouldAccept("04:99:88:77", 4500L))

        // Clear resets state
        assertFalse(debouncer.shouldAccept("04:99:88:77", 4600L))
        debouncer.clear()
        assertTrue(debouncer.shouldAccept("04:99:88:77", 4600L))
    }

    @Test
    fun venueAnchorMatching() {
        val anchorNfc = VenueAnchor(
            id = "anc_1",
            name = "Lobby Tag",
            levelId = "level_1",
            x = 10.0,
            y = 20.0,
            sigmaH = 0.5,
            kind = "surveyed",
            nfc = "04:a1:2b:3c",
            qr = "",
            placed = true,
            estimate = false,
        )
        val anchorQr = VenueAnchor(
            id = "anc_2",
            name = "Meeting Room QR",
            levelId = "level_1",
            x = 30.0,
            y = 40.0,
            sigmaH = 0.5,
            kind = "surveyed",
            nfc = "",
            qr = "room-101-qr",
            placed = true,
            estimate = false,
        )

        // Matching by NFC UID
        assertTrue(matchVenueAnchor("random label", "04:a1:2b:3c", anchorNfc))
        assertTrue(matchVenueAnchor("nfc:04:a1:2b:3c", null, anchorNfc))
        assertTrue(matchVenueAnchor("04:A1:2B:3C", null, anchorNfc))
        assertTrue(matchVenueAnchor("Lobby Tag", null, anchorNfc))
        assertTrue(matchVenueAnchor("anc_1", null, anchorNfc))

        // Matching QR
        assertTrue(matchVenueAnchor("room-101-qr", null, anchorQr))
        assertTrue(matchVenueAnchor("Meeting Room QR", null, anchorQr))
        assertTrue(matchVenueAnchor("anc_2", null, anchorQr))
        assertFalse(matchVenueAnchor("other-qr", null, anchorQr))

        // Unplaced or estimated anchor eligibility
        assertTrue(isAnchorEligible(anchorNfc))
        assertFalse(isAnchorEligible(anchorNfc.copy(placed = false)))
        assertFalse(isAnchorEligible(anchorNfc.copy(estimate = true)))
        assertFalse(isAnchorEligible(anchorNfc.copy(kind = "estimated")))
        assertFalse(isAnchorEligible(anchorNfc.copy(kind = "planned")))
        assertFalse(isAnchorEligible(anchorNfc.copy(otherFloor = true)))
        assertFalse(isAnchorEligible(anchorNfc.copy(x = Double.NaN)))
    }

    @Test
    fun zxingQrDecodeRoundTrip() {
        val content = "https://wifimapper.example/anchor/A-102"
        val writer = QRCodeWriter()
        val matrix = writer.encode(content, BarcodeFormat.QR_CODE, 200, 200)
        val width = matrix.width
        val height = matrix.height
        val luma = ByteArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                luma[y * width + x] = if (matrix.get(x, y)) 0.toByte() else 255.toByte()
            }
        }
        val decoded = decodeQrLuminance(luma, width, height)
        assertEquals(content, decoded)
    }
}
