package com.davidlang.wifimapper

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal data class SurfaceSample(
    val x: Double,
    val y: Double,
    val blobRssi: Int?,
    val colorName: String?,
    val deltaDb: Int?,
)

internal class CoverageGrid(
    val minX: Double,
    val minY: Double,
    val maxX: Double,
    val maxY: Double,
    val width: Int,
    val height: Int,
    val pixels: IntArray,
)

internal fun namedBlobRgb(name: String): Int = when (name) {
    "green" -> 0x2E7D32
    "yellow" -> 0xF9A825
    "orange" -> 0xEF6C00
    else -> 0xC62828
}

internal fun rasterizeCoverageSurface(
    samples: List<SurfaceSample>,
    radiusM: Double,
    maxGridDim: Int = 768,
): CoverageGrid? {
    if (radiusM <= 0.0 || !radiusM.isFinite()) return null

    val filled = samples.filter { sample ->
        sample.x.isFinite() && sample.y.isFinite() &&
            sample.colorName != DIFF_NONE &&
            !(sample.colorName == null && sample.blobRssi == null)
    }
    if (filled.isEmpty()) return null

    // Canonical sort for bit-for-bit order independence
    val sortedSamples = filled.sortedWith(
        compareBy(
            { it.x },
            { it.y },
            { it.blobRssi ?: Int.MIN_VALUE },
            { it.deltaDb ?: Int.MIN_VALUE },
            { it.colorName.orEmpty() },
        )
    )

    var sMinX = Double.POSITIVE_INFINITY
    var sMaxX = Double.NEGATIVE_INFINITY
    var sMinY = Double.POSITIVE_INFINITY
    var sMaxY = Double.NEGATIVE_INFINITY
    for (s in sortedSamples) {
        if (s.x < sMinX) sMinX = s.x
        if (s.x > sMaxX) sMaxX = s.x
        if (s.y < sMinY) sMinY = s.y
        if (s.y > sMaxY) sMaxY = s.y
    }

    val minX = sMinX - radiusM
    val rawMaxX = sMaxX + radiusM
    val rawMinY = sMinY - radiusM
    val maxY = sMaxY + radiusM

    val spanX = max(1e-6, rawMaxX - minX)
    val spanY = max(1e-6, maxY - rawMinY)

    val targetCell = max(0.20, radiusM / 8.0)
    val maxSpan = max(spanX, spanY)
    val cellM = max(targetCell, maxSpan / maxGridDim.toDouble())

    val width = ceil(spanX / cellM).toInt().coerceIn(2, maxGridDim)
    val height = ceil(spanY / cellM).toInt().coerceIn(2, maxGridDim)

    val maxX = minX + width * cellM
    val minY = maxY - height * cellM

    val effectiveR = if (cellM > radiusM * 0.75) max(radiusM, cellM * 0.85) else radiusM

    val count = width * height
    val minDist = FloatArray(count) { Float.POSITIVE_INFINITY }

    val hasDiff = sortedSamples.any {
        (it.colorName == DIFF_BETTER || it.colorName == DIFF_WORSE || it.colorName == DIFF_SAME) && it.deltaDb != null
    }
    val hasContention = sortedSamples.any {
        it.colorName == CONTEND_MARGIN || it.colorName == CONTEND_FLOOR
    }
    val hasNamed = sortedSamples.any {
        val name = it.colorName
        name != null && name != DIFF_BETTER && name != DIFF_WORSE && name != DIFF_SAME &&
            name != CONTEND_MARGIN && name != CONTEND_FLOOR && name != DIFF_NONE
    }
    val hasRssi = sortedSamples.any { it.blobRssi != null }

    val sumDelta = if (hasDiff) DoubleArray(count) else null
    val sumDeltaW = if (hasDiff) DoubleArray(count) else null

    val contendMarginW = if (hasContention) DoubleArray(count) else null
    val contendFloorW = if (hasContention) DoubleArray(count) else null
    val cleanW = if (hasContention) DoubleArray(count) else null

    val sumRssi = if (hasRssi) DoubleArray(count) else null
    val sumRssiW = if (hasRssi) DoubleArray(count) else null

    val sumR = if (hasNamed) DoubleArray(count) else null
    val sumG = if (hasNamed) DoubleArray(count) else null
    val sumB = if (hasNamed) DoubleArray(count) else null
    val sumNamedW = if (hasNamed) DoubleArray(count) else null

    for (sample in sortedSamples) {
        val sx = sample.x
        val sy = sample.y
        val col0 = floor((sx - effectiveR - minX) / cellM).toInt().coerceIn(0, width - 1)
        val col1 = ceil((sx + effectiveR - minX) / cellM).toInt().coerceIn(0, width - 1)
        val row0 = floor((maxY - (sy + effectiveR)) / cellM).toInt().coerceIn(0, height - 1)
        val row1 = ceil((maxY - (sy - effectiveR)) / cellM).toInt().coerceIn(0, height - 1)

        val isDiff = (sample.colorName == DIFF_BETTER || sample.colorName == DIFF_WORSE || sample.colorName == DIFF_SAME) && sample.deltaDb != null
        val isContendMargin = sample.colorName == CONTEND_MARGIN
        val isContendFloor = sample.colorName == CONTEND_FLOOR
        val isNormalRssi = sample.colorName == null && sample.blobRssi != null
        val isNamed = sample.colorName != null && !isDiff && !isContendMargin && !isContendFloor && sample.colorName != DIFF_NONE
        val namedRgb = if (isNamed) namedBlobRgb(sample.colorName!!) else 0
        val nr = (namedRgb ushr 16) and 0xFF
        val ng = (namedRgb ushr 8) and 0xFF
        val nb = namedRgb and 0xFF

        for (row in row0..row1) {
            val wy = maxY - (row + 0.5) * cellM
            val dy = wy - sy
            val rowOffset = row * width
            for (col in col0..col1) {
                val wx = minX + (col + 0.5) * cellM
                val dx = wx - sx
                val d = hypot(dx, dy)
                if (d >= effectiveR) continue

                val idx = rowOffset + col
                if (d.toFloat() < minDist[idx]) {
                    minDist[idx] = d.toFloat()
                }

                val r = d / effectiveR
                val t = 1.0 - r
                val w = (t * t) / (r * r + 0.04)

                when {
                    isDiff -> {
                        sumDelta!![idx] += w * sample.deltaDb!!
                        sumDeltaW!![idx] += w
                    }
                    isContendMargin -> {
                        contendMarginW!![idx] += w
                        if (sample.blobRssi != null) {
                            sumRssi!![idx] += w * sample.blobRssi
                            sumRssiW!![idx] += w
                        }
                    }
                    isContendFloor -> {
                        contendFloorW!![idx] += w
                        if (sample.blobRssi != null) {
                            sumRssi!![idx] += w * sample.blobRssi
                            sumRssiW!![idx] += w
                        }
                    }
                    isNormalRssi -> {
                        sumRssi!![idx] += w * sample.blobRssi!!
                        sumRssiW!![idx] += w
                        cleanW?.let { it[idx] += w }
                    }
                    isNamed -> {
                        sumR!![idx] += w * nr
                        sumG!![idx] += w * ng
                        sumB!![idx] += w * nb
                        sumNamedW!![idx] += w
                    }
                }
            }
        }
    }

    val pixels = IntArray(count)
    for (idx in 0 until count) {
        val dist = minDist[idx]
        if (dist >= Float.POSITIVE_INFINITY) continue

        val edge = ((effectiveR - dist) / cellM).coerceIn(0.0, 1.0)
        val cmW = contendMarginW?.get(idx) ?: 0.0
        val cfW = contendFloorW?.get(idx) ?: 0.0
        val cW = cleanW?.get(idx) ?: 0.0

        val baseColor = when {
            sumDelta != null && sumDeltaW != null && sumDeltaW[idx] > 0.0 -> {
                val merged = sumDelta[idx] / sumDeltaW[idx]
                when {
                    merged >= 0.5 -> (0xA0 shl 24) or 0x1565C0
                    merged <= -0.5 -> (0xA0 shl 24) or 0xC62828
                    else -> (0xA0 shl 24) or 0x757575
                }
            }
            hasContention && (cmW + cfW) > 0.0 && (cmW + cfW) >= cW -> {
                if (cmW > 0.0 && cmW >= cfW) {
                    (0xC0 shl 24) or 0xC2185B
                } else {
                    (0xC0 shl 24) or 0x3949AB
                }
            }
            sumRssi != null && sumRssiW != null && sumRssiW[idx] > 0.0 -> {
                coverageColor((sumRssi[idx] / sumRssiW[idx]).roundToInt())
            }
            sumNamedW != null && sumNamedW[idx] > 0.0 -> {
                val nw = sumNamedW[idx]
                val r = (sumR!![idx] / nw).roundToInt().coerceIn(0, 255)
                val g = (sumG!![idx] / nw).roundToInt().coerceIn(0, 255)
                val b = (sumB!![idx] / nw).roundToInt().coerceIn(0, 255)
                (0xA0 shl 24) or (r shl 16) or (g shl 8) or b
            }
            else -> 0
        }

        if (baseColor != 0) {
            val targetAlpha = (baseColor ushr 24) and 0xFF
            val alpha = (targetAlpha * edge).roundToInt().coerceIn(0, 255)
            pixels[idx] = if (alpha == 0) 0 else (alpha shl 24) or (baseColor and 0x00FFFFFF)
        }
    }

    return CoverageGrid(minX, minY, maxX, maxY, width, height, pixels)
}
