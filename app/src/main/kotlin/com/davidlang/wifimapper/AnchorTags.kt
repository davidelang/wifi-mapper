package com.davidlang.wifimapper

import android.nfc.NdefMessage
import android.nfc.NdefRecord
import android.nfc.Tag
import android.nfc.tech.Ndef
import java.util.Locale

private val NDEF_URI_PREFIXES = listOf(
    "", // 0x00
    "http://www.", // 0x01
    "https://www.", // 0x02
    "http://", // 0x03
    "https://", // 0x04
    "tel:", // 0x05
    "mailto:", // 0x06
    "ftp://anonymous:anonymous@", // 0x07
    "ftp://ftp.", // 0x08
    "ftps://", // 0x09
    "sftp://", // 0x0A
    "smb://", // 0x0B
    "nfs://", // 0x0C
    "ftp://", // 0x0D
    "dav://", // 0x0E
    "news:", // 0x0F
    "telnet://", // 0x10
    "imap:", // 0x11
    "rtsp://", // 0x12
    "urn:", // 0x13
    "pop:", // 0x14
    "sip:", // 0x15
    "sips:", // 0x16
    "tftp:", // 0x17
    "btspp://", // 0x18
    "btl2cap://", // 0x19
    "btgoep://", // 0x1A
    "tcpobex://", // 0x1B
    "irdaobex://", // 0x1C
    "file://", // 0x1D
    "urn:epc:id:", // 0x1E
    "urn:epc:tag:", // 0x1F
    "urn:epc:pat:", // 0x20
    "urn:epc:raw:", // 0x21
    "urn:epc:", // 0x22
    "urn:nfc:", // 0x23
)

fun formatNfcUid(bytes: ByteArray): String {
    return bytes.joinToString(":") { "%02x".format(Locale.US, it) }
}

fun normalizeNfcUid(raw: String?): String? {
    if (raw == null) return null
    var clean = raw.trim()
    if (clean.startsWith("nfc:", ignoreCase = true)) {
        clean = clean.substring(4).trim()
    }
    val hexOnly = clean.filter { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }.lowercase(Locale.US)
    if (hexOnly.length % 2 != 0) return null
    val byteCount = hexOnly.length / 2
    if (byteCount < 4 || byteCount > 10) return null
    return hexOnly.chunked(2).joinToString(":")
}

fun parseNdefTextPayload(payload: ByteArray): String? {
    if (payload.isEmpty()) return null
    val status = payload[0].toInt() and 0xff
    val isUtf16 = (status and 0x80) != 0
    val langLen = status and 0x3f
    val textStart = 1 + langLen
    if (textStart > payload.size) return null
    val charset = if (isUtf16) Charsets.UTF_16 else Charsets.UTF_8
    val text = String(payload, textStart, payload.size - textStart, charset)
    return text.trim().takeIf { it.isNotEmpty() }
}

fun parseNdefUriPayload(payload: ByteArray): String? {
    if (payload.isEmpty()) return null
    val prefixCode = payload[0].toInt() and 0xff
    val prefix = NDEF_URI_PREFIXES.getOrNull(prefixCode) ?: ""
    val rest = String(payload, 1, payload.size - 1, Charsets.UTF_8)
    val uri = "$prefix$rest"
    return uri.trim().takeIf { it.isNotEmpty() }
}

fun parseNdefRecordTextOrUri(tnf: Short, type: ByteArray, payload: ByteArray): String? {
    if (tnf == NdefRecord.TNF_WELL_KNOWN) {
        if (type.contentEquals(NdefRecord.RTD_TEXT)) {
            return parseNdefTextPayload(payload)
        }
        if (type.contentEquals(NdefRecord.RTD_URI)) {
            return parseNdefUriPayload(payload)
        }
    }
    return null
}

data class ResolvedNfcTag(val uid: String, val label: String)

fun resolveNfcTag(tag: Tag): ResolvedNfcTag {
    val uid = formatNfcUid(tag.id)
    var labelText: String? = null
    try {
        val ndef = Ndef.get(tag)
        if (ndef != null) {
            val message: NdefMessage? = ndef.cachedNdefMessage ?: run {
                ndef.connect()
                try {
                    ndef.ndefMessage
                } finally {
                    ndef.close()
                }
            }
            if (message != null) {
                for (record in message.records) {
                    val parsed = parseNdefRecordTextOrUri(record.tnf, record.type, record.payload)
                    if (!parsed.isNullOrBlank()) {
                        labelText = parsed
                        break
                    }
                }
            }
        }
    } catch (_: Throwable) {
    }
    val label = labelText?.trim()?.takeIf { it.isNotEmpty() } ?: "nfc:$uid"
    return ResolvedNfcTag(uid, label)
}

class TagTapDebouncer(private val windowMs: Long = 3000L) {
    private val lastSeen = HashMap<String, Long>()

    @Synchronized
    fun shouldAccept(tagKey: String, nowMs: Long): Boolean {
        val last = lastSeen[tagKey]
        if (last != null && nowMs - last < windowMs) {
            return false
        }
        lastSeen[tagKey] = nowMs
        return true
    }

    @Synchronized
    fun clear() {
        lastSeen.clear()
    }
}

fun isAnchorEligible(anchor: VenueAnchor): Boolean {
    return anchor.placed &&
        !anchor.estimate &&
        anchor.kind != "estimated" &&
        anchor.kind != "planned" &&
        !anchor.otherFloor &&
        anchor.x.isFinite() &&
        anchor.y.isFinite()
}

fun matchVenueAnchor(markLabel: String?, nfcUid: String?, anchor: VenueAnchor): Boolean {
    val markUidNorm = normalizeNfcUid(nfcUid)
    val ancNfcNorm = normalizeNfcUid(anchor.nfc)
    if (markUidNorm != null && ancNfcNorm != null && markUidNorm == ancNfcNorm) {
        return true
    }
    val cleanLabel = markLabel?.trim().orEmpty()
    val ancNfc = anchor.nfc.trim()
    if (ancNfc.isNotEmpty() && cleanLabel.isNotEmpty()) {
        if (cleanLabel.equals(ancNfc, ignoreCase = true)) return true
        val labelNorm = normalizeNfcUid(cleanLabel.removePrefix("nfc:").removePrefix("NFC:"))
        if (labelNorm != null && ancNfcNorm != null && labelNorm == ancNfcNorm) return true
    }
    val ancQr = anchor.qr.trim()
    if (ancQr.isNotEmpty() && cleanLabel.isNotEmpty() && cleanLabel == ancQr) {
        return true
    }
    val ancId = anchor.id.trim()
    val ancName = anchor.name.trim()
    if (cleanLabel.isNotEmpty()) {
        if (ancId.isNotEmpty() && cleanLabel == ancId) return true
        if (ancName.isNotEmpty() && cleanLabel == ancName) return true
    }
    return false
}

fun matchVenueAnchor(mark: RecordedLine, anchor: VenueAnchor): Boolean {
    if (mark.type != "mark") return false
    return matchVenueAnchor(mark.markLabel, mark.nfcUid, anchor)
}

fun matchVenueAnchor(venue: VenueMap, kind: String, label: String?, uid: String?): VenueAnchor? {
    for (anchor in venue.anchors) {
        if (matchVenueAnchor(label, uid, anchor)) {
            return anchor
        }
    }
    return null
}

