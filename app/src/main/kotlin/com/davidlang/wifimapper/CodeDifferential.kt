package com.davidlang.wifimapper

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/** Holds the latest GNSS epoch and emits it once, when its second ends. */
internal class GnssSecondGate {
    private var held: GnssFix? = null
    private var heldSecond: Long = Long.MIN_VALUE
    private var publishedSecond: Long = Long.MIN_VALUE

    /** The previous second's latest epoch, or null when this epoch stays held. */
    @Synchronized
    fun offer(fix: GnssFix, utcMs: Long): GnssFix? {
        val second = Math.floorDiv(utcMs, 1000L)
        val emit = if (held != null && heldSecond != second && heldSecond != publishedSecond) held else null
        if (emit != null) publishedSecond = heldSecond
        held = fix
        heldSecond = second
        return emit
    }

    /** The held epoch once [utcMs] is in a later second. */
    @Synchronized
    fun due(utcMs: Long): GnssFix? {
        val second = Math.floorDiv(utcMs, 1000L)
        val fix = held ?: return null
        if (heldSecond >= second || heldSecond == publishedSecond) return null
        publishedSecond = heldSecond
        return fix
    }

    @Synchronized
    fun flush(): GnssFix? {
        val fix = held ?: return null
        if (heldSecond == publishedSecond) return null
        publishedSecond = heldSecond
        return fix
    }
}

/** Decoded station and ranges. The 30-bit MSM epoch is not compared. */
internal data class NtripContent(
    val x: Double?,
    val y: Double?,
    val z: Double?,
    val ranges: Map<Int, Double>,
) {
    fun matches(other: NtripContent): Boolean {
        if (!ntripStationNear(x, y, z, other.x, other.y, other.z)) return false
        if (ranges.size != other.ranges.size) return false
        for ((id, range) in ranges) {
            val otherRange = other.ranges[id] ?: return false
            if (abs(range - otherRange) > NTRIP_MATCH_M) return false
        }
        return true
    }
}

private const val NTRIP_MATCH_M = 0.01

private fun ntripStationNear(
    ax: Double?,
    ay: Double?,
    az: Double?,
    bx: Double?,
    by: Double?,
    bz: Double?,
): Boolean {
    if (ax == null || ay == null || az == null || bx == null || by == null || bz == null) {
        return ax == null && ay == null && az == null && bx == null && by == null && bz == null
    }
    return hypot(ax - bx, hypot(ay - by, az - bz)) <= NTRIP_MATCH_M
}

/** Wait after one NTRIP set. A matching decoded set doubles. A change steps back toward the minimum. */
internal class NtripSchedule(intervalMs: Long, minMs: Long) {
    private val minMs = if (minMs > 0L) minMs else WalkConstants.NTRIP_MIN_INTERVAL_MS
    var waitMs: Long = ntripStartWait(intervalMs, this.minMs)
        private set
    private var previous: NtripContent? = null

    fun onSet(content: NtripContent): Long {
        val prev = previous
        previous = content
        if (prev != null) waitMs = ntripWaitAfter(waitMs, prev.matches(content), minMs)
        return waitMs
    }

    fun onError(): Long {
        waitMs = ntripWaitAfter(waitMs, matched = true, minMs)
        return waitMs
    }
}

internal fun ntripStartWait(intervalMs: Long, minMs: Long): Long {
    val interval = if (intervalMs > 0L) intervalMs else WalkConstants.NTRIP_INTERVAL_MS
    val min = if (minMs > 0L) minMs else WalkConstants.NTRIP_MIN_INTERVAL_MS
    return max(interval, min).coerceAtMost(WalkConstants.NTRIP_MAX_INTERVAL_MS)
}

internal fun ntripWaitAfter(currentMs: Long, matched: Boolean, minMs: Long): Long {
    val next = if (matched) currentMs * 2 else currentMs / 2
    return next.coerceIn(minMs, WalkConstants.NTRIP_MAX_INTERVAL_MS)
}

/** Station position and ranges from one correction set. The MSM epoch is ignored. */
internal fun ntripContent(messages: List<ByteArray>): NtripContent {
    var x: Double? = null
    var y: Double? = null
    var z: Double? = null
    val ranges = linkedMapOf<Int, Double>()
    for (chunk in messages) {
        for (frame in splitRtcm(chunk)) {
            if (frame.size < 6) continue
            val payload = frame.copyOfRange(3, frame.size - 3)
            when (val part = decodeRtcmPayload(payload)) {
                is StationPart -> {
                    x = part.x
                    y = part.y
                    z = part.z
                }
                is RangePart -> for ((id, range) in part.ranges) ranges[id] = range
                null -> Unit
            }
        }
    }
    return NtripContent(x, y, z, ranges)
}

/** Milliseconds of GPS week from a GPS MSM frame, or null when the message has no epoch. */
internal fun rtcmEpochTowMs(message: ByteArray): Long? {
    val frames = splitRtcm(message)
    if (frames.size != 1) return null
    val frame = frames[0]
    if (frame.size < 6) return null
    return msmEpochTowMs(frame.copyOfRange(3, frame.size - 3))
}

private fun msmEpochTowMs(payload: ByteArray): Long? {
    if (payload.size < 2) return null
    val bits = Bits(payload)
    val number = bits.u(12).toInt()
    if (number != 1074 && number != 1077) return null
    bits.u(12)
    val tow = bits.u(30)
    if (!bits.ok) return null
    return tow
}

/** UTC milliseconds of 1980-01-06. Leap seconds come from the GNSS clock, not a table. */
internal const val GPS_EPOCH_UTC_MS = 315964800000L

internal const val GPS_WEEK_MS = 604_800_000L

/** Receipt UTC milliseconds minus the MSM epoch converted to UTC with the reported leap seconds. */
internal fun rtcmAgeMs(receivedUtcMs: Long, towMs: Long, leapS: Int): Long {
    val leapMs = leapS.toLong() * 1000L
    val gpsMs = receivedUtcMs - GPS_EPOCH_UTC_MS + leapMs
    val week = Math.floorDiv(gpsMs, GPS_WEEK_MS)
    var epochGps = week * GPS_WEEK_MS + towMs
    val ahead = epochGps - gpsMs
    if (ahead > GPS_WEEK_MS / 2) epochGps -= GPS_WEEK_MS
    else if (ahead < -(GPS_WEEK_MS / 2)) epochGps += GPS_WEEK_MS
    val epochUtc = GPS_EPOCH_UTC_MS + epochGps - leapMs
    return receivedUtcMs - epochUtc
}

/** Age to store, or null when the message has no epoch or the clock reported no leap seconds. */
internal fun rtcmStoredAgeMs(message: ByteArray, receivedUtcMs: Long, leapS: Int?): Long? {
    val tow = rtcmEpochTowMs(message) ?: return null
    val leap = leapS ?: return null
    return rtcmAgeMs(receivedUtcMs, tow, leap)
}

/** False when the walk text contains the caster password. */
internal fun walkAcceptsLine(text: String, password: String): Boolean {
    if (password.isEmpty()) return true
    return !text.contains(password)
}

/** Status code or exception name. A value that contains the password is not stored. */
internal fun publicNtripError(raw: String, password: String): String {
    if (password.isNotEmpty() && raw.contains(password)) return "error"
    return raw
}

/** Null when the status line is a successful NTRIP response. Otherwise the status token. */
internal fun ntripErrorStatus(statusLine: String): String? {
    val parts = statusLine.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (parts.isEmpty()) return "empty"
    val token = parts.getOrNull(1) ?: parts[0]
    if (token == "200") return null
    if (parts[0].equals("ICY", ignoreCase = true) && token == "200") return null
    if (token.all { it.isDigit() }) return token
    return parts[0]
}

internal data class CorrectionResult(val messages: List<ByteArray>, val fix: Fix?)

internal data class BaseCorrection(
    val x: Double,
    val y: Double,
    val z: Double,
    val ranges: Map<Int, Double>,
)

/** Stored RTCM messages, and a code-differential fix only when the payload parses. */
internal fun correctionResult(
    bytes: ByteArray,
    epoch: GnssFix,
    approx: Fix?,
    ageMs: Long,
    intervalMs: Long,
): CorrectionResult {
    val messages = rtcmMessages(bytes)
    val parsed = parseBaseCorrection(messages)
    val fix = if (parsed == null) null else solveCodeDifferential(parsed, epoch, approx, ageMs, intervalMs)
    return CorrectionResult(messages, fix)
}

internal fun rtcmMessages(bytes: ByteArray): List<ByteArray> {
    val frames = splitRtcm(bytes)
    return if (frames.isEmpty()) listOf(bytes) else frames
}

internal fun parseBaseCorrection(chunks: List<ByteArray>): BaseCorrection? {
    var x: Double? = null
    var y: Double? = null
    var z: Double? = null
    val ranges = linkedMapOf<Int, Double>()
    for (chunk in chunks) {
        for (frame in splitRtcm(chunk)) {
            if (frame.size < 6) continue
            val payload = frame.copyOfRange(3, frame.size - 3)
            when (val part = decodeRtcmPayload(payload)) {
                is StationPart -> {
                    x = part.x
                    y = part.y
                    z = part.z
                }
                is RangePart -> for ((id, range) in part.ranges) ranges[id] = range
                null -> Unit
            }
        }
    }
    val bx = x ?: return null
    val by = y ?: return null
    val bz = z ?: return null
    if (ranges.isEmpty()) return null
    return BaseCorrection(bx, by, bz, ranges)
}

/**
 * Code-only single difference. Satellite directions come from azimuth and elevation.
 * Integer ambiguities are not resolved.
 */
internal fun solveCodeDifferential(
    base: BaseCorrection,
    epoch: GnssFix,
    approx: Fix?,
    ageMs: Long,
    intervalMs: Long,
): Fix? {
    if (ageMs < 0L || ageMs > intervalMs) return null
    val sats = epoch.byConstellation["gps"].orEmpty()
    val rows = ArrayList<DiffRow>()
    for (sat in sats) {
        val range = base.ranges[sat.svid] ?: continue
        val az = sat.azimuthDeg ?: continue
        val el = sat.elevationDeg ?: continue
        if (!sat.pseudorangeM.isFinite() || !range.isFinite() || !az.isFinite() || !el.isFinite()) continue
        rows += DiffRow(sat.pseudorangeM - range, az, el)
    }
    if (rows.size < 4) return null
    val seed = approx?.takeIf { it.lat.isFinite() && it.lon.isFinite() }
    val seedLat = seed?.lat
    val seedLon = seed?.lon
    var h = seed?.altitudeM ?: 0.0
    var lat: Double
    var lon: Double
    if (seedLat != null && seedLon != null) {
        lat = seedLat
        lon = seedLon
    } else {
        val geo = ecefToGeodetic(base.x, base.y, base.z)
        lat = geo[0]
        lon = geo[1]
        if (seed?.altitudeM == null) h = geo[2]
    }
    repeat(5) {
        val user = geodeticToEcef(lat, lon, h)
        val designNow = Array(rows.size) { DoubleArray(4) }
        val y = DoubleArray(rows.size)
        for (i in rows.indices) {
            val row = rows[i]
            val e = enuToEcef(lat, lon, row.east, row.north, row.up)
            y[i] = row.deltaM - (e[0] * (base.x - user[0]) + e[1] * (base.y - user[1]) + e[2] * (base.z - user[2]))
            designNow[i][0] = -row.east
            designNow[i][1] = -row.north
            designNow[i][2] = -row.up
            designNow[i][3] = 1.0
        }
        val step = solveNormal(designNow, y) ?: return null
        val moved = enuOffset(lat, lon, h, step[0], step[1], step[2])
        lat = moved[0]
        lon = moved[1]
        h = moved[2]
        if (hypot(step[0], hypot(step[1], step[2])) < 0.01) return@repeat
    }
    if (!lat.isFinite() || !lon.isFinite() || !h.isFinite()) return null
    val user = geodeticToEcef(lat, lon, h)
    val designNow = Array(rows.size) { DoubleArray(4) }
    val y = DoubleArray(rows.size)
    for (i in rows.indices) {
        val row = rows[i]
        val e = enuToEcef(lat, lon, row.east, row.north, row.up)
        y[i] = row.deltaM - (e[0] * (base.x - user[0]) + e[1] * (base.y - user[1]) + e[2] * (base.z - user[2]))
        designNow[i][0] = -row.east
        designNow[i][1] = -row.north
        designNow[i][2] = -row.up
        designNow[i][3] = 1.0
    }
    val step = solveNormal(designNow, y) ?: return null
    val moved = enuOffset(lat, lon, h, step[0], step[1], step[2])
    lat = moved[0]
    lon = moved[1]
    h = moved[2]
    var ss = 0.0
    for (i in rows.indices) {
        var predicted = 0.0
        for (k in 0 until 4) predicted += designNow[i][k] * step[k]
        ss += (y[i] - predicted) * (y[i] - predicted)
    }
    val dof = (rows.size - 4).coerceAtLeast(1)
    val sigma0 = sqrt(ss / dof)
    val split = enuVariance(designNow) ?: return null
    val sigmaH = max(sigma0 * sqrt(split.first), 0.05)
    val sigmaU = max(sigma0 * sqrt(split.second), 0.05)
    val ageTerm = ageMs / 1000.0 * WalkConstants.CORRECTION_AGE_M_PER_S
    val accuracy = max(sigmaH, ageTerm)
    if (!accuracy.isFinite() || accuracy < 0.0 || !sigmaU.isFinite()) return null
    return Fix(
        lat = lat,
        lon = lon,
        accuracyM = accuracy,
        altitudeM = h,
        timeMs = approx?.timeMs,
        verticalAccuracyM = sigmaU,
        source = "differential",
    )
}

private data class DiffRow(val deltaM: Double, val azimuthDeg: Double, val elevationDeg: Double) {
    val east: Double
    val north: Double
    val up: Double

    init {
        val az = Math.toRadians(azimuthDeg)
        val el = Math.toRadians(elevationDeg)
        val c = cos(el)
        east = c * sin(az)
        north = c * cos(az)
        up = sin(el)
    }
}

private const val WGS_A = 6378137.0
private const val WGS_E2 = 6.69437999014e-3

internal fun geodeticToEcef(latDeg: Double, lonDeg: Double, h: Double): DoubleArray {
    val lat = Math.toRadians(latDeg)
    val lon = Math.toRadians(lonDeg)
    val s = sin(lat)
    val n = WGS_A / sqrt(1.0 - WGS_E2 * s * s)
    val c = cos(lat)
    return doubleArrayOf(
        (n + h) * c * cos(lon),
        (n + h) * c * sin(lon),
        (n * (1.0 - WGS_E2) + h) * s,
    )
}

internal fun ecefToGeodetic(x: Double, y: Double, z: Double): DoubleArray {
    val lon = atan2(y, x)
    val p = hypot(x, y)
    var lat = atan2(z, p * (1.0 - WGS_E2))
    var h = 0.0
    repeat(8) {
        val s = sin(lat)
        val n = WGS_A / sqrt(1.0 - WGS_E2 * s * s)
        h = p / cos(lat) - n
        lat = atan2(z, p * (1.0 - WGS_E2 * n / (n + h)))
    }
    return doubleArrayOf(Math.toDegrees(lat), Math.toDegrees(lon), h)
}

private fun enuToEcef(latDeg: Double, lonDeg: Double, east: Double, north: Double, up: Double): DoubleArray {
    val lat = Math.toRadians(latDeg)
    val lon = Math.toRadians(lonDeg)
    val sl = sin(lat)
    val cl = cos(lat)
    val so = sin(lon)
    val co = cos(lon)
    return doubleArrayOf(
        -so * east - sl * co * north + cl * co * up,
        co * east - sl * so * north + cl * so * up,
        cl * north + sl * up,
    )
}

private fun enuOffset(latDeg: Double, lonDeg: Double, h: Double, dE: Double, dN: Double, dU: Double): DoubleArray {
    val lat = Math.toRadians(latDeg)
    val sinL = sin(lat)
    val n = WGS_A / sqrt(1.0 - WGS_E2 * sinL * sinL)
    val m = WGS_A * (1.0 - WGS_E2) / Math.pow(1.0 - WGS_E2 * sinL * sinL, 1.5)
    val dLat = dN / (m + h)
    val dLon = dE / ((n + h) * cos(lat))
    return doubleArrayOf(latDeg + Math.toDegrees(dLat), lonDeg + Math.toDegrees(dLon), h + dU)
}

private fun solveNormal(h: Array<DoubleArray>, y: DoubleArray): DoubleArray? {
    val a = Array(4) { DoubleArray(5) }
    for (r in 0 until 4) {
        for (c in 0 until 4) {
            var sum = 0.0
            for (i in y.indices) sum += h[i][r] * h[i][c]
            a[r][c] = sum
        }
        var sum = 0.0
        for (i in y.indices) sum += h[i][r] * y[i]
        a[r][4] = sum
    }
    for (col in 0 until 4) {
        var pivot = col
        var best = abs(a[col][col])
        for (r in col + 1 until 4) {
            val v = abs(a[r][col])
            if (v > best) {
                best = v
                pivot = r
            }
        }
        if (best < 1e-12) return null
        if (pivot != col) {
            val tmp = a[col]
            a[col] = a[pivot]
            a[pivot] = tmp
        }
        val div = a[col][col]
        for (c in col..4) a[col][c] /= div
        for (r in 0 until 4) {
            if (r == col) continue
            val factor = a[r][col]
            if (factor == 0.0) continue
            for (c in col..4) a[r][c] -= factor * a[col][c]
        }
    }
    return DoubleArray(4) { a[it][4] }
}

/** East/north variance sum, then the up variance. Age is not part of either figure. */
private fun enuVariance(h: Array<DoubleArray>): Pair<Double, Double>? {
    val m = Array(4) { r -> DoubleArray(4) { c ->
        var sum = 0.0
        for (i in h.indices) sum += h[i][r] * h[i][c]
        sum
    } }
    val inv = invert4(m) ?: return null
    val horiz = inv[0][0] + inv[1][1]
    val up = inv[2][2]
    if (!horiz.isFinite() || horiz < 0.0 || !up.isFinite() || up < 0.0) return null
    return horiz to up
}

private fun invert4(m: Array<DoubleArray>): Array<DoubleArray>? {
    val a = Array(4) { r -> DoubleArray(8) { c -> if (c < 4) m[r][c] else if (c - 4 == r) 1.0 else 0.0 } }
    for (col in 0 until 4) {
        var pivot = col
        var best = abs(a[col][col])
        for (r in col + 1 until 4) {
            val v = abs(a[r][col])
            if (v > best) {
                best = v
                pivot = r
            }
        }
        if (best < 1e-14) return null
        if (pivot != col) {
            val tmp = a[col]
            a[col] = a[pivot]
            a[pivot] = tmp
        }
        val div = a[col][col]
        for (c in col until 8) a[col][c] /= div
        for (r in 0 until 4) {
            if (r == col) continue
            val factor = a[r][col]
            if (factor == 0.0) continue
            for (c in col until 8) a[r][c] -= factor * a[col][c]
        }
    }
    return Array(4) { r -> DoubleArray(4) { c -> a[r][c + 4] } }
}

private class Bits(private val data: ByteArray) {
    private var at = 0
    var ok = true
        private set

    fun u(n: Int): Long {
        if (n <= 0 || at + n > data.size * 8) {
            ok = false
            return 0L
        }
        var v = 0L
        repeat(n) {
            val bit = 7 - (at % 8)
            v = (v shl 1) or ((data[at / 8].toInt() shr bit) and 1).toLong()
            at += 1
        }
        return v
    }

    fun s(n: Int): Long {
        val v = u(n)
        val sign = 1L shl (n - 1)
        return if (v and sign != 0L) v - (1L shl n) else v
    }
}

private sealed class RtcmPart
private class StationPart(val x: Double, val y: Double, val z: Double) : RtcmPart()
private class RangePart(val ranges: Map<Int, Double>) : RtcmPart()

private fun decodeRtcmPayload(payload: ByteArray): RtcmPart? {
    if (payload.size < 2) return null
    val bits = Bits(payload)
    val number = bits.u(12).toInt()
    if (!bits.ok) return null
    return when (number) {
        1005, 1006 -> decodeStation(bits, number == 1006)
        1074 -> decodeMsm(bits, fineBits = 15, fineScale = 24, extended = false)
        1077 -> decodeMsm(bits, fineBits = 20, fineScale = 29, extended = true)
        else -> null
    }
}

private fun decodeStation(bits: Bits, height: Boolean): StationPart? {
    bits.u(12)
    bits.u(6)
    bits.u(4)
    val x = bits.s(38) * 0.0001
    bits.u(1)
    bits.u(1)
    val y = bits.s(38) * 0.0001
    bits.u(2)
    val z = bits.s(38) * 0.0001
    if (height) bits.u(16)
    if (!bits.ok || !x.isFinite() || !y.isFinite() || !z.isFinite()) return null
    return StationPart(x, y, z)
}

private fun decodeMsm(bits: Bits, fineBits: Int, fineScale: Int, extended: Boolean): RangePart? {
    bits.u(12)
    bits.u(30)
    bits.u(1)
    bits.u(3)
    bits.u(7)
    bits.u(2)
    bits.u(2)
    bits.u(1)
    bits.u(3)
    val satMask = bits.u(64)
    val sigMask = bits.u(32)
    val sats = maskIds(satMask, 64)
    val sigs = maskIds(sigMask, 32)
    if (!bits.ok || sats.isEmpty() || sigs.isEmpty()) return null
    val cells = ArrayList<Pair<Int, Int>>()
    for (sat in sats) {
        for (sig in sigs) {
            val on = bits.u(1) == 1L
            if (on) cells += sat to sig
        }
    }
    if (!bits.ok || cells.isEmpty()) return null
    val roughMs = LongArray(sats.size) { bits.u(8) }
    if (extended) repeat(sats.size) { bits.u(4) }
    val roughMod = LongArray(sats.size) { bits.u(10) }
    // DF399, the rough phase-range rate, is 14 bits. A 10-bit skip shifts every fine pseudorange.
    if (extended) repeat(sats.size) { bits.u(14) }
    val fine = LongArray(cells.size) { bits.s(fineBits) }
    if (!bits.ok) return null
    val invalidFine = -(1L shl (fineBits - 1))
    val lightMs = GnssMath.SPEED_OF_LIGHT_MPS * 0.001
    val scale = Math.pow(2.0, -fineScale.toDouble()) * lightMs
    val ranges = linkedMapOf<Int, Double>()
    for (cell in cells.indices) {
        val satIndex = sats.indexOf(cells[cell].first)
        if (satIndex < 0) continue
        val ms = roughMs[satIndex]
        val code = fine[cell]
        if (ms == 255L || code == invalidFine) continue
        val rough = (ms + roughMod[satIndex] * Math.pow(2.0, -10.0)) * lightMs
        val range = rough + code * scale
        if (!range.isFinite()) continue
        if (cells[cell].first !in ranges) ranges[cells[cell].first] = range
    }
    return RangePart(ranges)
}

private fun maskIds(mask: Long, width: Int): List<Int> {
    val ids = ArrayList<Int>()
    for (i in 0 until width) {
        if ((mask ushr (width - 1 - i)) and 1L == 1L) ids += i + 1
    }
    return ids
}

internal fun splitRtcm(bytes: ByteArray): List<ByteArray> {
    val out = ArrayList<ByteArray>()
    var i = 0
    while (i + 6 <= bytes.size) {
        if (bytes[i] != 0xD3.toByte()) {
            i += 1
            continue
        }
        val len = ((bytes[i + 1].toInt() and 0x03) shl 8) or (bytes[i + 2].toInt() and 0xff)
        val total = len + 6
        if (len < 2 || i + total > bytes.size) {
            i += 1
            continue
        }
        val crc = crc24q(bytes, i, len + 3)
        val got = ((bytes[i + len + 3].toInt() and 0xff) shl 16) or
            ((bytes[i + len + 4].toInt() and 0xff) shl 8) or
            (bytes[i + len + 5].toInt() and 0xff)
        if (crc != got) {
            i += 1
            continue
        }
        out += bytes.copyOfRange(i, i + total)
        i += total
    }
    return out
}

internal fun crc24q(data: ByteArray, offset: Int, len: Int): Int {
    var crc = 0
    for (i in 0 until len) {
        crc = crc xor ((data[offset + i].toInt() and 0xff) shl 16)
        repeat(8) {
            crc = crc shl 1
            if (crc and 0x1000000 != 0) crc = crc xor 0x1864CFB
        }
    }
    return crc and 0xFFFFFF
}
