package com.davidlang.wifimapper

data class BlePlacement(
    val kind: String,
    val uuid: String? = null,
    val major: Int? = null,
    val minor: Int? = null,
    val measuredPower: Int? = null,
    val namespace: String? = null,
    val instance: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val northM: Double? = null,
    val eastM: Double? = null,
    val txPower: Int? = null,
    val floor: Int? = null,
    val altitudeM: Double? = null,
    val stationary: Boolean? = null,
    val precision: Int? = null,
) {
    companion object
}

data class BleSighting(
    val address: String,
    val rssi: Int,
    val txPower: Int?,
    val placement: BlePlacement? = null,
    val adv: String? = null,
    val eventMonoUs: Long? = null,
    val connectable: Boolean? = null,
    val primaryPhy: Int? = null,
    val secondaryPhy: Int? = null,
    val advertisingSid: Int? = null,
    val scanTxPower: Int? = null,
    val periodicInterval: Int? = null,
    val dataStatus: Int? = null,
    val duringPause: Boolean? = null,
) {
    companion object
}

private const val AD_TX_POWER = 0x0A
private const val AD_SERVICE_DATA_16 = 0x16
private const val AD_INDOOR = 0x25
private const val AD_MANUFACTURER = 0xFF
private const val EDDYSTONE = 0xFEAA

data class ParsedAdvertisement(val txPower: Int?, val placements: List<BlePlacement>)

/** Placement and tx-power fields. An empty placement list is still an advertisement. */
fun parseBleAdvertisement(address: String, rssi: Int, payload: ByteArray): ParsedAdvertisement {
    var txPower: Int? = null
    val placements = mutableListOf<BlePlacement>()
    var i = 0
    while (i < payload.size) {
        val len = payload[i].toInt() and 0xff
        if (len == 0) break
        if (i + 1 + len > payload.size) break
        val type = payload[i + 1].toInt() and 0xff
        val data = payload.copyOfRange(i + 2, i + 1 + len)
        when (type) {
            AD_TX_POWER -> if (data.isNotEmpty()) txPower = data[0].toInt()
            AD_MANUFACTURER -> parseManufacturer(data)?.let { placements += it }
            AD_SERVICE_DATA_16 -> parseService16(data)?.let { placements += it }
            AD_INDOOR -> placements += parseIndoor(data)
        }
        i += 1 + len
    }
    return ParsedAdvertisement(txPower, placements)
}

/** One line for the callback. The first placement is kept when the parser has one. */
fun bleSightings(address: String, rssi: Int, payload: ByteArray): List<BleSighting> {
    val parsed = parseBleAdvertisement(address, rssi, payload)
    return listOf(
        BleSighting(address, rssi, parsed.txPower, parsed.placements.firstOrNull(), hexBytes(payload)),
    )
}

/** Elapsed-realtime microseconds from a positive BLE timestamp, otherwise null. */
fun bleMonoUs(timestampNanos: Long): Long? = if (timestampNanos > 0L) timestampNanos / 1_000L else null

private fun parseManufacturer(data: ByteArray): BlePlacement? {
    if (data.size < 2) return null
    val company = (data[0].toInt() and 0xff) or ((data[1].toInt() and 0xff) shl 8)
    val rest = data.copyOfRange(2, data.size)
    if (company == 0x004C) return parseIBeacon(rest)
    if (rest.size >= 2 && (rest[0].toInt() and 0xff) == 0xBE && (rest[1].toInt() and 0xff) == 0xAC) {
        return parseAltBeacon(rest)
    }
    return null
}

private fun parseIBeacon(rest: ByteArray): BlePlacement? {
    if (rest.size < 23) return null
    if ((rest[0].toInt() and 0xff) != 0x02 || (rest[1].toInt() and 0xff) != 0x15) return null
    return BlePlacement(
        kind = "ibeacon",
        uuid = uuidText(rest, 2),
        major = u16be(rest, 18),
        minor = u16be(rest, 20),
        measuredPower = rest[22].toInt(),
    )
}

private fun parseAltBeacon(rest: ByteArray): BlePlacement? {
    if (rest.size < 24) return null
    return BlePlacement(
        kind = "altbeacon",
        uuid = uuidText(rest, 2),
        major = u16be(rest, 18),
        minor = u16be(rest, 20),
        measuredPower = rest[22].toInt(),
    )
}

private fun parseService16(data: ByteArray): BlePlacement? {
    if (data.size < 3) return null
    val uuid = (data[0].toInt() and 0xff) or ((data[1].toInt() and 0xff) shl 8)
    if (uuid != EDDYSTONE) return null
    if ((data[2].toInt() and 0xff) != 0x00 || data.size < 19) return null
    return BlePlacement(
        kind = "eddystone-uid",
        measuredPower = data[3].toInt(),
        namespace = hex(data, 4, 10),
        instance = hex(data, 14, 6),
    )
}

/** Indoor Positioning Service broadcast (AD type 0x25). Empty data is the address-only form. */
private fun parseIndoor(data: ByteArray): BlePlacement {
    if (data.isEmpty()) return BlePlacement(kind = "indoor")
    val flags = data[0].toInt() and 0xff
    var i = 1
    var latitude: Double? = null
    var longitude: Double? = null
    var northM: Double? = null
    var eastM: Double? = null
    if ((flags and 0x01) != 0) {
        if ((flags and 0x02) == 0) {
            if (i + 8 <= data.size) {
                latitude = signedMagnitudeDegrees(i32le(data, i), 90.0)
                longitude = signedMagnitudeDegrees(i32le(data, i + 4), 180.0)
                i += 8
            }
        } else if (i + 4 <= data.size) {
            northM = localMeters(i16le(data, i))
            eastM = localMeters(i16le(data, i + 2))
            i += 4
        }
    }
    var tx: Int? = null
    if ((flags and 0x04) != 0 && i < data.size) {
        tx = data[i].toInt()
        i += 1
    }
    var floor: Int? = null
    if ((flags and 0x10) != 0 && i < data.size) {
        floor = decodeFloor(data[i].toInt() and 0xff)
        i += 1
    }
    var altitudeM: Double? = null
    if ((flags and 0x08) != 0 && i + 1 < data.size) {
        altitudeM = decodeAltitude(u16le(data, i))
        i += 2
    }
    var stationary: Boolean? = null
    var precision: Int? = null
    if ((flags and 0x20) != 0 && i < data.size) {
        val u = data[i].toInt() and 0xff
        stationary = (u and 0x01) == 0
        precision = (u ushr 4) and 0x07
    }
    return BlePlacement(
        kind = "indoor",
        latitude = latitude,
        longitude = longitude,
        northM = northM,
        eastM = eastM,
        txPower = tx,
        floor = floor,
        altitudeM = altitudeM,
        stationary = stationary,
        precision = precision,
    )
}

private fun signedMagnitudeDegrees(bits: Int, span: Double): Double? {
    if (bits == 0x80000000.toInt()) return null
    val negative = (bits ushr 31) != 0
    val magnitude = bits and 0x7fffffff
    val n = if (negative) -magnitude else magnitude
    return n * span / 2147483648.0
}

private fun localMeters(raw: Int): Double? {
    if (raw == 0x8000.toShort().toInt() || raw == -32768) return null
    return raw / 10.0
}

private fun decodeFloor(code: Int): Int? {
    if (code == 255) return null
    if (code == 253) return 0
    if (code == 254) return 1
    return code - 20
}

private fun decodeAltitude(code: Int): Double? {
    if (code == 0xffff) return null
    val dm = when (code) {
        0 -> -1000
        65534 -> 64534
        else -> code - 1000
    }
    return dm / 10.0
}

private fun uuidText(bytes: ByteArray, offset: Int): String {
    val hex = hex(bytes, offset, 16)
    return hex.substring(0, 8) + "-" + hex.substring(8, 12) + "-" +
        hex.substring(12, 16) + "-" + hex.substring(16, 20) + "-" + hex.substring(20)
}

private fun hex(bytes: ByteArray, offset: Int, len: Int): String {
    return (0 until len).joinToString("") { "%02x".format(bytes[offset + it].toInt() and 0xff) }
}

private fun u16be(bytes: ByteArray, offset: Int): Int {
    return ((bytes[offset].toInt() and 0xff) shl 8) or (bytes[offset + 1].toInt() and 0xff)
}

private fun u16le(bytes: ByteArray, offset: Int): Int {
    return (bytes[offset].toInt() and 0xff) or ((bytes[offset + 1].toInt() and 0xff) shl 8)
}

private fun i16le(bytes: ByteArray, offset: Int): Int {
    val v = u16le(bytes, offset)
    return if (v and 0x8000 != 0) v - 0x10000 else v
}

private fun i32le(bytes: ByteArray, offset: Int): Int {
    var v = 0
    for (i in 0 until 4) {
        v = v or ((bytes[offset + i].toInt() and 0xff) shl (8 * i))
    }
    return v
}
