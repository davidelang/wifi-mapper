package com.davidlang.walkformat

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

/** Native walk engine. One load. WALKENGINE_LIB is the host library for JVM tests. */
object Engine {
    const val OK = 0
    const val FULL = 2
    const val ENCODE = 3
    const val IO = 4

    init {
        val path = System.getenv("WALKENGINE_LIB")
        if (path.isNullOrEmpty()) System.loadLibrary("walkengine") else System.load(path)
    }

    @JvmStatic external fun open(path: String, header: String, reserve: Long): Long
    @JvmStatic external fun openFd(fd: Int, key: String, header: String, reserve: Long): Long
    @JvmStatic external fun append(handle: Long, typeCode: Int, bag: java.nio.ByteBuffer, len: Int): Int
    @JvmStatic external fun reserveSlot(handle: Long, kind: Int, link: Int, cap: Int): Int
    @JvmStatic external fun fillSlot(handle: Long, kind: Int, link: Int, bag: java.nio.ByteBuffer, len: Int, score: Int): Int
    @JvmStatic external fun reserveSegment(handle: Long, segmentId: Int): Int
    @JvmStatic external fun updateSegment(handle: Long, segmentId: Int, entry: Int, packed: DoubleArray): Int
    @JvmStatic external fun rangeBlankBytes(): Int
    @JvmStatic external fun segmentBytes(): Int
    @JvmStatic external fun backfillScanCalculated(handle: Long, seq: Int, fields: DoubleArray): Int
    @JvmStatic external fun backfillScanBssidRtt(
        handle: Long,
        seq: Int,
        mac: ByteArray,
        status: Int,
        distanceM: Double,
        stddevM: Double,
        attempts: Int,
        successes: Int,
        mc: Int,
        az: Int,
    ): Int
    @JvmStatic external fun backfillScanBssidUwb(handle: Long, seq: Int, mac: ByteArray, fields: DoubleArray): Int
    @JvmStatic external fun note(handle: Long, type: String, bag: java.nio.ByteBuffer, len: Int)
    @JvmStatic external fun records(handle: Long): ByteArray?
    @JvmStatic external fun pending(handle: Long): Int
    @JvmStatic external fun sync(handle: Long, doFsync: Int): Int
    @JvmStatic external fun close(handle: Long)
    @JvmStatic external fun parse(file: ByteArray): ByteArray?
    @JvmStatic external fun readFile(path: String): ByteArray?
    @JvmStatic external fun defaultReserve(): Long
    @JvmStatic external fun publishPosition(fields: DoubleArray)
    @JvmStatic external fun readPosition(fields: DoubleArray): Int
    @JvmStatic external fun stopMean(
        packed: DoubleArray,
        n: Int,
        estimated: Int,
        tau: Double,
        minFixes: Int,
        out: DoubleArray,
    ): Int

    @JvmStatic external fun rtcmHasBase(rtcm: ByteArray): Int
    @JvmStatic external fun solveDiff(rtcm: ByteArray, packed: DoubleArray, n: Int, ageMs: Double, out: DoubleArray): Int

    @JvmStatic external fun anchorMove(
        oldRank: Int,
        newRank: Int,
        oldAccuracy: Double,
        newAccuracy: Double,
        venueTie: Int,
        newGrade: Int,
        oldGrade: Int,
        movedM: Double,
        mergeM: Double,
    ): Int

    @JvmStatic external fun offerAnchorPose(packed: DoubleArray)

    @JvmStatic external fun anchorOfferCount(): Int
    @JvmStatic external fun triResetSegment()
    @JvmStatic external fun triBeginWindow(settings: DoubleArray, ctx: DoubleArray)
    @JvmStatic external fun triSetContext(settings: DoubleArray, ctx: DoubleArray)
    @JvmStatic external fun triAddSample(deviceId: String, kind: Int, ints: IntArray, doubles: DoubleArray)
    @JvmStatic external fun triGetRunning(): ByteArray?
    @JvmStatic external fun triIsBusy(): Int
    @JvmStatic external fun triCommit(
        walkHandle: Long,
        segmentId: Int,
        scanSeq: Int,
        tS: Double,
        hadReservedRtt: Int,
        extraRttIds: Array<String>?,
        extraRttInts: IntArray?,
        extraRttDoubles: DoubleArray?,
        motion: DoubleArray?,
        gpsTie: DoubleArray?,
        fillAccuracyM: Double,
    ): ByteArray?
    @JvmStatic external fun triStop()
    @JvmStatic external fun refilterOpen(count: Int): Long
    @JvmStatic external fun refilterStep(handle: Long, budgetMs: Int, out: IntArray): Int
    @JvmStatic external fun refilterClose(handle: Long)
    @JvmStatic external fun mapOpen(path: String): Long
    @JvmStatic external fun mapOpenFd(fd: Int): Long
    @JvmStatic external fun mapIndex(handle: Long): ByteArray?
    @JvmStatic external fun mapScanCount(handle: Long): Int
    @JvmStatic external fun mapMaxSeq(handle: Long): Int
    @JvmStatic external fun mapPoses(handle: Long, limit: Int): ByteArray?
    @JvmStatic external fun livePoses(handle: Long, dst: java.nio.ByteBuffer, cap: Int): Int
    @JvmStatic external fun mapClose(handle: Long)
    @JvmStatic external fun fastClear()
    @JvmStatic external fun fastHas(key: String): Int
    @JvmStatic external fun fastTime(key: String, timeMs: Long): Int
    @JvmStatic external fun fastSeed(key: String, points: DoubleArray, n: Int, settings: DoubleArray, yaw: Double, gpsFrame: Int): Int
    @JvmStatic external fun fastAdd(
        key: String,
        point: DoubleArray,
        settings: DoubleArray,
        yaw: Double,
        gpsFrame: Int,
        arFrame: Int,
        out: DoubleArray,
    ): Int
    @JvmStatic external fun solve(bag: ByteArray): ByteArray?
    @JvmStatic external fun solveFile(wmPath: String, trackPath: String?, extra: ByteArray): ByteArray?
    @JvmStatic external fun solveLive(wmPath: String, extra: ByteArray): ByteArray?
    @JvmStatic external fun solveLiveFd(fd: Int, wmPath: String, extra: ByteArray): ByteArray?
    @JvmStatic external fun dupFd(fd: Int): Int
    @JvmStatic external fun openRead(path: String): Int
    @JvmStatic external fun closeFd(fd: Int)
    /** Qa sets the one monotonic clock native code reads. Debug and release leave it unset. */
    @JvmStatic external fun setFakeMonoMs(monoMs: Long, enabled: Boolean)
}

class WalkFullException : RuntimeException()

class WalkEncodeException(message: String? = null) : RuntimeException(message)

object Bags {
    private const val I32 = 1
    private const val F64 = 2
    private const val STR = 3
    private const val BOOL = 4
    private const val MAP = 5
    private const val LIST = 6
    private const val I64 = 7

    fun packMap(map: Map<String, Any?>): ByteArray {
        var buf = java.nio.ByteBuffer.allocate(256).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        while (true) {
            try {
                buf.clear()
                writeValue(buf, map)
                val n = buf.position()
                val out = ByteArray(n)
                buf.position(0)
                buf.get(out)
                return out
            } catch (_: java.nio.BufferOverflowException) {
                buf = java.nio.ByteBuffer.allocate(buf.capacity() * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            }
        }
    }

    fun unpackRoot(bytes: ByteArray): Any? {
        if (bytes.isEmpty()) return null
        return unpack(ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN))
    }

    fun unpackRecords(bytes: ByteArray): List<RawFrame> {
        if (bytes.isEmpty()) return emptyList()
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val count = buf.int
        val rows = ArrayList<RawFrame>(count)
        repeat(count) {
            val nameLen = buf.short.toInt() and 0xffff
            val nameRaw = ByteArray(nameLen)
            buf.get(nameRaw)
            val name = String(nameRaw, StandardCharsets.UTF_8)
            val bagLen = buf.int
            val bag = ByteArray(bagLen)
            buf.get(bag)
            val value = unpack(ByteBuffer.wrap(bag).order(ByteOrder.LITTLE_ENDIAN))
            val map = LinkedHashMap<String, Any?>()
            if (value is Map<*, *>) {
                for ((key, item) in value) {
                    if (key != null) map[key.toString()] = item
                }
            }
            map["type"] = name
            rows += RawFrame(name, map)
        }
        return rows
    }

    fun writeInto(out: java.nio.ByteBuffer, value: Any?) = writeValue(out, value)

    private fun writeValue(out: java.nio.ByteBuffer, value: Any?) {
        when (value) {
            null -> return
            is Boolean -> {
                out.put(BOOL.toByte())
                out.put(if (value) 1 else 0)
            }
            is Int -> {
                out.put(I32.toByte())
                writeInt(out, value)
            }
            is Long -> {
                out.put(I64.toByte())
                writeLong(out, value)
            }
            is Float -> {
                out.put(F64.toByte())
                writeLong(out, java.lang.Double.doubleToRawLongBits(value.toDouble()))
            }
            is Double -> {
                out.put(F64.toByte())
                writeLong(out, java.lang.Double.doubleToRawLongBits(value))
            }
            is String -> {
                val raw = value.toByteArray(StandardCharsets.UTF_8)
                out.put(STR.toByte())
                writeInt(out, raw.size)
                out.put(raw)
            }
            is Map<*, *> -> {
                val pairs = ArrayList<Pair<String, Any>>()
                for ((key, item) in value) {
                    if (key != null && item != null) pairs += key.toString() to item
                }
                out.put(MAP.toByte())
                writeInt(out, pairs.size)
                for ((key, item) in pairs) {
                    val raw = key.toByteArray(StandardCharsets.UTF_8)
                    writeShort(out, raw.size)
                    out.put(raw)
                    writeValue(out, item)
                }
            }
            is List<*> -> {
                val items = value.filterNotNull()
                out.put(LIST.toByte())
                writeInt(out, items.size)
                for (item in items) writeValue(out, item)
            }
            is Short -> writeValue(out, value.toInt())
            is Byte -> writeValue(out, value.toInt())
            else -> throw WalkEncodeException()
        }
    }

    private fun unpack(buf: ByteBuffer): Any? {
        if (!buf.hasRemaining()) return null
        return when (buf.get().toInt() and 0xff) {
            I32 -> buf.int
            I64 -> buf.long
            F64 -> java.lang.Double.longBitsToDouble(buf.long)
            BOOL -> buf.get().toInt() != 0
            STR -> {
                val n = buf.int
                val raw = ByteArray(n)
                buf.get(raw)
                String(raw, StandardCharsets.UTF_8)
            }
            MAP -> {
                val n = buf.int
                val map = LinkedHashMap<String, Any?>()
                repeat(n) {
                    val keyLen = buf.short.toInt() and 0xffff
                    val raw = ByteArray(keyLen)
                    buf.get(raw)
                    map[String(raw, StandardCharsets.UTF_8)] = unpack(buf)
                }
                map
            }
            LIST -> {
                val n = buf.int
                val list = ArrayList<Any?>(n)
                repeat(n) { list += unpack(buf) }
                list
            }
            else -> null
        }
    }

    private fun writeShort(out: java.nio.ByteBuffer, value: Int) {
        out.put((value and 0xff).toByte())
        out.put(((value shr 8) and 0xff).toByte())
    }

    private fun writeInt(out: java.nio.ByteBuffer, value: Int) {
        out.put((value and 0xff).toByte())
        out.put(((value shr 8) and 0xff).toByte())
        out.put(((value shr 16) and 0xff).toByte())
        out.put(((value shr 24) and 0xff).toByte())
    }

    private fun writeLong(out: java.nio.ByteBuffer, value: Long) {
        for (i in 0 until 8) out.put(((value shr (8 * i)) and 0xff).toByte())
    }
}
