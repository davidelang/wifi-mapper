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
    private val accel = ArrayDeque<Accel>()
    private var origin: PoseSample? = null
    private var lastTracking: PoseSample? = null
    private var wasTracking = false
    private var distanceM = 0.0
    private var broken = false
    private var still = false
    private var stillX = 0.0
    private var stillZ = 0.0
    private var recentSpeed = 0.0

    private data class Accel(val timeNs: Long, val magnitude: Double)

    fun heldUncertainty(): Double = synchronized(lock) { origin?.uncertaintyM ?: 0.0 }

    fun stillNow(): Boolean = synchronized(lock) { still }

    /** The next walk starts with no still, distance, or last pose. */
    fun reset() = synchronized(lock) {
        poses.clear()
        accel.clear()
        origin = null
        lastTracking = null
        wasTracking = false
        distanceM = 0.0
        broken = false
        still = false
        stillX = 0.0
        stillZ = 0.0
        recentSpeed = 0.0
    }

    fun onAccel(timeNs: Long, x: Double, y: Double, z: Double) = synchronized(lock) {
        if (!x.isFinite() || !y.isFinite() || !z.isFinite()) return
        accel.addLast(Accel(timeNs, hypot(x, hypot(y, z))))
        trimAccel(timeNs)
    }

    fun onCamera(sample: PoseSample): List<PoseWrite> = synchronized(lock) {
        val cfg = settings()
        if (cfg.recordEveryFrame) {
            noteMotion(sample)
            return listOf(store(sample, PoseSlot.CURRENT, allowBreadcrumb = false, uncertainty = sample.uncertaintyM))
        }
        if (!sample.tracking) {
            val out = ArrayList<PoseWrite>()
            closeSection(out)
            wasTracking = false
            still = false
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
            out.add(store(sample, PoseSlot.CURRENT, allowBreadcrumb = false, uncertainty = sample.uncertaintyM))
            rememberPose(sample, addDistance = false)
            wasTracking = true
            return out
        }
        noteMotion(sample)
        val stillEdge = updateStill(sample, cfg)
        if (stillEdge || significant(sample, cfg)) {
            return listOf(store(sample, PoseSlot.CURRENT, allowBreadcrumb = true, uncertainty = sample.uncertaintyM))
        }
        return emptyList()
    }

    /** A floor-change point. No pose is written while tracking is lost. */
    fun onFloor(sample: PoseSample): List<PoseWrite> = synchronized(lock) {
        if (!sample.tracking) return emptyList()
        noteMotion(sample)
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
            val speed = speedMps?.takeIf { it.isFinite() && it >= 0.0 } ?: recentSpeed
            val uncertainty = anchorPoseUncertainty(still, sourceM, speed, timingErrorS)
            val adjusted = sample.copy(uncertaintyM = uncertainty)
            noteMotion(adjusted)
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

    private fun noteMotion(sample: PoseSample) = rememberPose(sample, addDistance = true)

    /** [addDistance] is false across a section break, so the jump is not path length of the new section. */
    private fun rememberPose(sample: PoseSample, addDistance: Boolean) {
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
            trimPoses(sample.timeNs)
        }
    }

    /** True when still starts or still ends on this sample. */
    private fun updateStill(sample: PoseSample, cfg: PoseRecordSettings): Boolean {
        val windowNs = (cfg.stillWindowS * 1_000_000_000.0).toLong()
        if (still) {
            if (horizontalTo(stillX, stillZ, sample) > cfg.stillLeaveM) {
                still = false
                return true
            }
            return false
        }
        if (!covered(sample.timeNs, windowNs)) return false
        if (!motionInside(sample.timeNs, windowNs, cfg.stillEnterM)) return false
        if (!accelQuiet(sample.timeNs, windowNs, cfg.stillAccelStd)) return false
        still = true
        stillX = sample.x
        stillZ = sample.z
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

    private fun trimPoses(nowNs: Long) {
        val keep = nowNs - 2_000_000_000L
        while (poses.size >= 2 && poses.elementAt(1).timeNs < keep) poses.removeFirst()
    }

    private fun trimAccel(nowNs: Long) {
        val keep = nowNs - 2_000_000_000L
        while (accel.size >= 2 && accel.elementAt(1).timeNs < keep) accel.removeFirst()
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
