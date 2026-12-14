package com.davidlang.wifimapper

import java.util.ArrayDeque
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/** Thresholds for which camera frames become position records. Defaults match [WalkConstants]. */
internal data class PoseRecordSettings(
    val recordEveryFrame: Boolean = WalkConstants.POSE_RECORD_EVERY_FRAME,
    val distanceM: Double = WalkConstants.POSE_DISTANCE_M,
    val elapsedS: Double = WalkConstants.POSE_ELAPSED_S,
    val headingDeg: Double = WalkConstants.POSE_HEADING_DEG,
    val sectionJumpM: Double = WalkConstants.SECTION_JUMP_M,
    val stillEnterM: Double = WalkConstants.STILL_ENTER_M,
    val stillWindowS: Double = WalkConstants.STILL_WINDOW_S,
    val stillLeaveM: Double = WalkConstants.STILL_LEAVE_M,
    val stillAccelStd: Double = WalkConstants.STILL_ACCEL_STD,
    val stillGyroRms: Double = WalkConstants.STILL_GYRO_RMS,
    val uncertaintyGrowthM: Double = WalkConstants.UNCERTAINTY_GROWTH_M,
)

/** One camera sample in the walk frame. [x] and [z] are the horizontal ARCore axes. */
internal data class PoseSample(
    val timeNs: Long,
    val tracking: Boolean,
    val x: Double,
    val y: Double,
    val z: Double,
    val yawRad: Double,
    val uncertaintyM: Double,
    val generation: Int = 0,
)

/** Net change since the previous record. It is not an absolute pose. */
internal data class BreadcrumbSample(
    val dx: Double,
    val dy: Double,
    val dz: Double,
    val headingChangeRad: Double,
    val elapsedNs: Long,
    val uncertaintyM: Double,
)

internal enum class PoseSlot { CURRENT, LAST_GOOD }

/** A position to store, with the breadcrumb that leads up to it when one is allowed. */
internal data class PoseWrite(
    val slot: PoseSlot,
    val breadcrumb: BreadcrumbSample?,
    val uncertaintyM: Double,
)

/** Yaw of an ARCore pose about the vertical axis. */
internal fun poseYaw(pose: ArPose): Double {
    val siny = 2.0 * (pose.qw * pose.qy + pose.qx * pose.qz)
    val cosy = 1.0 - 2.0 * (pose.qy * pose.qy + pose.qz * pose.qz)
    return atan2(siny, cosy)
}

/**
 * While still, the stored uncertainty is the source uncertainty.
 * While moving, it also includes speed times the anchor's timing error.
 */
internal fun anchorPoseUncertainty(still: Boolean, sourceM: Double, speedMps: Double, timingErrorS: Double): Double {
    val source = if (sourceM.isFinite() && sourceM >= 0.0) sourceM else 0.0
    if (still) return source
    val extra = speedMps * timingErrorS
    if (!speedMps.isFinite() || !timingErrorS.isFinite() || extra <= 0.0) return source
    return hypot(source, extra)
}

/**
 * Decides which camera frames are stored.
 * A normal walk stores a position at a significant point and a breadcrumb for the net change.
 * The debug setting stores every frame and no breadcrumb.
 */
internal class PoseRecordPolicy(private val settings: () -> PoseRecordSettings) {
    private val lock = Any()
    private val poses = ArrayDeque<PoseSample>()
    private val accel = ArrayDeque<ImuSample>()
    private val gyro = ArrayDeque<ImuSample>()
    private var origin: PoseSample? = null
    private var lastTracking: PoseSample? = null
    private var wasTracking = false
    private var distanceM = 0.0
    private var broken = false
    private var still = false
    private var stillReported = false
    private var stillX = 0.0
    private var stillZ = 0.0
    private var recentSpeed = 0.0
    private var cachedCfg: PoseRecordSettings? = null
    private var lastCfgNs = 0L
    private var lastImuNs = 0L

    private data class ImuSample(val timeNs: Long, val magnitude: Double)

    fun heldUncertainty(): Double = synchronized(lock) { origin?.uncertaintyM ?: 0.0 }

    fun stillNow(): Boolean = synchronized(lock) { still }

    /** The next walk starts with no still, distance, or last pose. */
    fun reset() = synchronized(lock) {
        poses.clear()
        accel.clear()
        gyro.clear()
        origin = null
        lastTracking = null
        wasTracking = false
        distanceM = 0.0
        broken = false
        still = false
        stillReported = false
        stillX = 0.0
        stillZ = 0.0
        recentSpeed = 0.0
        cachedCfg = null
        lastCfgNs = 0L
        lastImuNs = 0L
    }

    /** Break the camera section across a level switch while keeping IMU stillness history. */
    fun onSegmentBreak() = synchronized(lock) {
        poses.clear()
        origin = null
        lastTracking = null
        wasTracking = false
        distanceM = 0.0
        broken = true
        stillReported = false
        still = if (lastImuNs > 0L) imuQuiet(lastImuNs, currentCfg(lastImuNs)) else false
    }

    fun onAccel(timeNs: Long, x: Double, y: Double, z: Double) = synchronized(lock) {
        if (!x.isFinite() || !y.isFinite() || !z.isFinite()) return
        val cfg = currentCfg(timeNs)
        accel.addLast(ImuSample(timeNs, hypot(x, hypot(y, z))))
        trimImu(accel, timeNs, cfg)
        updateStillFromImu(timeNs, cfg)
    }

    fun onGyro(timeNs: Long, x: Double, y: Double, z: Double) = synchronized(lock) {
        if (!x.isFinite() || !y.isFinite() || !z.isFinite()) return
        val cfg = currentCfg(timeNs)
        gyro.addLast(ImuSample(timeNs, hypot(x, hypot(y, z))))
        trimImu(gyro, timeNs, cfg)
        updateStillFromImu(timeNs, cfg)
    }

    fun onCamera(sample: PoseSample): List<PoseWrite> = synchronized(lock) {
        val cfg = settings()
        cachedCfg = cfg
        lastCfgNs = sample.timeNs
        if (cfg.recordEveryFrame) {
            noteMotion(sample, cfg)
            return listOf(store(sample, PoseSlot.CURRENT, allowBreadcrumb = false, uncertainty = sample.uncertaintyM))
        }
        if (!sample.tracking) {
            val out = ArrayList<PoseWrite>()
            closeSection(out)
            wasTracking = false
            stillReported = false
            still = imuQuiet(sample.timeNs, cfg)
            broken = true
            return out
        }
        val previous = lastTracking
        val jumped = wasTracking && previous != null && horizontal(previous, sample) >= cfg.sectionJumpM
        val generationBreak = wasTracking && previous != null && previous.generation != sample.generation
        if (!wasTracking || jumped || generationBreak) {
            val out = ArrayList<PoseWrite>()
            if (jumped || generationBreak) closeSection(out)
            broken = true
            still = false
            stillReported = false
            poses.clear()
            out.add(store(sample, PoseSlot.CURRENT, allowBreadcrumb = false, uncertainty = sample.uncertaintyM))
            rememberPose(sample, addDistance = false, cfg = cfg)
            wasTracking = true
            return out
        }
        noteMotion(sample, cfg)
        val stillEdge = updateStill(sample, cfg)
        if (stillEdge || significant(sample, cfg)) {
            return listOf(store(sample, PoseSlot.CURRENT, allowBreadcrumb = true, uncertainty = sample.uncertaintyM))
        }
        return emptyList()
    }

    /** A floor-change point. No pose is written while tracking is lost. */
    fun onFloor(sample: PoseSample): List<PoseWrite> = synchronized(lock) {
        if (!sample.tracking) return emptyList()
        val cfg = settings()
        cachedCfg = cfg
        lastCfgNs = sample.timeNs
        noteMotion(sample, cfg)
        wasTracking = true
        listOf(store(sample, PoseSlot.CURRENT, allowBreadcrumb = true, uncertainty = sample.uncertaintyM))
    }

    /**
     * The pose at a GPS fix or a manual anchor.
     * [speedMps] null uses the speed of the recent camera motion.
     */
    fun onAnchor(sample: PoseSample, sourceM: Double, timingErrorS: Double, speedMps: Double?): List<PoseWrite> =
        synchronized(lock) {
            if (!sample.tracking) return emptyList()
            val cfg = settings()
            cachedCfg = cfg
            lastCfgNs = sample.timeNs
            val speed = speedMps?.takeIf { it.isFinite() && it >= 0.0 } ?: recentSpeed
            val uncertainty = anchorPoseUncertainty(still, sourceM, speed, timingErrorS)
            val adjusted = sample.copy(uncertaintyM = uncertainty)
            noteMotion(adjusted, cfg)
            wasTracking = true
            listOf(store(adjusted, PoseSlot.CURRENT, allowBreadcrumb = true, uncertainty = uncertainty))
        }

    private fun closeSection(out: MutableList<PoseWrite>) {
        val good = lastTracking ?: return
        val held = origin
        if (held != null && held.timeNs == good.timeNs) return
        out.add(store(good, PoseSlot.LAST_GOOD, allowBreadcrumb = true, uncertainty = good.uncertaintyM))
    }

    private fun significant(sample: PoseSample, cfg: PoseRecordSettings): Boolean {
        val held = origin ?: return true
        val turned = abs(wrap(sample.yawRad - held.yawRad)) >= Math.toRadians(cfg.headingDeg)
        val walked = distanceM >= cfg.distanceM
        val elapsed = sample.timeNs - held.timeNs >= (cfg.elapsedS * 1_000_000_000.0).toLong()
        val grown = sample.uncertaintyM.isFinite() && held.uncertaintyM.isFinite() &&
            sample.uncertaintyM - held.uncertaintyM >= cfg.uncertaintyGrowthM
        return turned || walked || elapsed || grown
    }

    private fun store(sample: PoseSample, slot: PoseSlot, allowBreadcrumb: Boolean, uncertainty: Double): PoseWrite {
        val crumb = if (allowBreadcrumb && !broken) breadcrumb(sample) else null
        origin = sample.copy(uncertaintyM = uncertainty)
        distanceM = 0.0
        broken = false
        return PoseWrite(slot, crumb, uncertainty)
    }

    private fun breadcrumb(sample: PoseSample): BreadcrumbSample? {
        val held = origin ?: return null
        if (held.generation != sample.generation) return null
        val elapsed = sample.timeNs - held.timeNs
        val dx = sample.x - held.x
        val dy = sample.y - held.y
        val dz = sample.z - held.z
        if (elapsed <= 0L && dx == 0.0 && dy == 0.0 && dz == 0.0) return null
        val grown = if (sample.uncertaintyM.isFinite() && held.uncertaintyM.isFinite()) {
            (sample.uncertaintyM - held.uncertaintyM).coerceAtLeast(0.0)
        } else {
            0.0
        }
        return BreadcrumbSample(dx, dy, dz, wrap(sample.yawRad - held.yawRad), elapsed, grown)
    }

    private fun currentCfg(nowNs: Long): PoseRecordSettings {
        val held = cachedCfg
        if (held != null && nowNs - lastCfgNs < 500_000_000L) return held
        val fresh = settings()
        cachedCfg = fresh
        lastCfgNs = nowNs
        return fresh
    }

    private fun updateStillFromImu(timeNs: Long, cfg: PoseRecordSettings) {
        lastImuNs = timeNs
        val quiet = imuQuiet(timeNs, cfg)
        if (!wasTracking) {
            still = quiet
        } else if (still && !quiet) {
            still = false
        }
    }

    private fun noteMotion(sample: PoseSample, cfg: PoseRecordSettings) = rememberPose(sample, addDistance = true, cfg = cfg)

    /** [addDistance] is false across a section break, so the jump is not path length of the new section. */
    private fun rememberPose(sample: PoseSample, addDistance: Boolean, cfg: PoseRecordSettings) {
        val previous = lastTracking
        if (addDistance && sample.tracking && previous != null && wasTracking) {
            val step = horizontal(previous, sample)
            distanceM += step
            val dt = (sample.timeNs - previous.timeNs) / 1_000_000_000.0
            if (dt > 0.0) recentSpeed = step / dt
        }
        if (sample.tracking) {
            lastTracking = sample
            poses.addLast(sample)
            trimPoses(sample.timeNs, cfg)
        }
    }

    /** True when still starts or still ends on this sample. */
    private fun updateStill(sample: PoseSample, cfg: PoseRecordSettings): Boolean {
        val windowNs = (cfg.stillWindowS * 1_000_000_000.0).toLong()
        val imuStill = imuQuiet(sample.timeNs, cfg)
        if (stillReported) {
            if (!still || !imuStill || horizontalTo(stillX, stillZ, sample) > cfg.stillLeaveM) {
                still = false
                stillReported = false
                return true
            }
            return false
        }
        if (!covered(sample.timeNs, windowNs)) return false
        if (!motionInside(sample.timeNs, windowNs, cfg.stillEnterM)) return false
        if (!imuStill) return false
        still = true
        stillReported = true
        stillX = sample.x
        stillZ = sample.z
        return true
    }

    private fun imuQuiet(nowNs: Long, cfg: PoseRecordSettings): Boolean {
        val windowNs = (cfg.stillWindowS * 1_000_000_000.0).toLong()
        if (accel.isEmpty() && gyro.isEmpty()) return false
        if (accel.isNotEmpty() && !accelQuiet(nowNs, windowNs, cfg.stillAccelStd)) return false
        if (gyro.isNotEmpty() && !gyroQuiet(nowNs, windowNs, cfg.stillGyroRms)) return false
        return true
    }

    private fun covered(nowNs: Long, windowNs: Long): Boolean {
        if (poses.size < 2) return false
        val cutoff = nowNs - windowNs
        while (poses.size >= 2 && poses.elementAt(1).timeNs <= cutoff) poses.removeFirst()
        return poses.first().timeNs <= cutoff
    }

    private fun motionInside(nowNs: Long, windowNs: Long, radiusM: Double): Boolean {
        val cutoff = nowNs - windowNs
        val anchor = poses.firstOrNull { it.timeNs >= cutoff } ?: return false
        for (pose in poses) {
            if (pose.timeNs < cutoff) continue
            if (horizontal(anchor, pose) > radiusM) return false
        }
        return true
    }

    private fun accelQuiet(nowNs: Long, windowNs: Long, limit: Double): Boolean {
        val cutoff = nowNs - windowNs
        while (accel.size >= 2 && accel.elementAt(1).timeNs <= cutoff) accel.removeFirst()
        if (accel.isEmpty() || accel.first().timeNs > cutoff) return false
        if (nowNs - accel.last().timeNs > windowNs) return false
        var n = 0
        var sum = 0.0
        for (sample in accel) {
            if (sample.timeNs < cutoff) continue
            sum += sample.magnitude
            n += 1
        }
        if (n < 2) return false
        val mean = sum / n
        var square = 0.0
        for (sample in accel) {
            if (sample.timeNs < cutoff) continue
            val d = sample.magnitude - mean
            square += d * d
        }
        return sqrt(square / n) < limit
    }

    private fun gyroQuiet(nowNs: Long, windowNs: Long, limit: Double): Boolean {
        val cutoff = nowNs - windowNs
        while (gyro.size >= 2 && gyro.elementAt(1).timeNs <= cutoff) gyro.removeFirst()
        if (gyro.isEmpty() || gyro.first().timeNs > cutoff) return false
        if (nowNs - gyro.last().timeNs > windowNs) return false
        var n = 0
        var sumSq = 0.0
        for (sample in gyro) {
            if (sample.timeNs < cutoff) continue
            sumSq += sample.magnitude * sample.magnitude
            n += 1
        }
        if (n < 2) return false
        return sqrt(sumSq / n) < limit
    }

    private fun keepWindowNs(cfg: PoseRecordSettings): Long {
        val windowNs = (cfg.stillWindowS * 1_000_000_000.0).toLong()
        return maxOf(2_000_000_000L, windowNs + 1_000_000_000L)
    }

    private fun trimPoses(nowNs: Long, cfg: PoseRecordSettings) {
        val keep = nowNs - keepWindowNs(cfg)
        while (poses.size >= 2 && poses.elementAt(1).timeNs < keep) poses.removeFirst()
    }

    private fun trimImu(ring: ArrayDeque<ImuSample>, nowNs: Long, cfg: PoseRecordSettings) {
        val keep = nowNs - keepWindowNs(cfg)
        while (ring.size >= 2 && ring.elementAt(1).timeNs < keep) ring.removeFirst()
    }

    private fun horizontal(a: PoseSample, b: PoseSample): Double = hypot(b.x - a.x, b.z - a.z)

    private fun horizontalTo(x: Double, z: Double, b: PoseSample): Double = hypot(b.x - x, b.z - z)

    private fun wrap(rad: Double): Double {
        var value = rad % (2.0 * PI)
        if (value > PI) value -= 2.0 * PI
        if (value <= -PI) value += 2.0 * PI
        return value
    }
}
