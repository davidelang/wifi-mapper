package com.davidlang.wifimapper

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot
import kotlin.random.Random

class CoverageSurfaceTest {

    private fun pixelAt(grid: CoverageGrid, wx: Double, wy: Double): Int {
        val cellM = (grid.maxX - grid.minX) / grid.width
        val col = ((wx - grid.minX) / cellM).toInt().coerceIn(0, grid.width - 1)
        val row = ((grid.maxY - wy) / cellM).toInt().coerceIn(0, grid.height - 1)
        return grid.pixels[row * grid.width + col]
    }

    @Test
    fun bitForBitOrderIndependenceAcrossModes() {
        // Normal RSSI mode
        val rssiSamples = listOf(
            SurfaceSample(0.0, 0.0, blobRssi = -40, colorName = null, deltaDb = null),
            SurfaceSample(1.5, 0.5, blobRssi = -60, colorName = null, deltaDb = null),
            SurfaceSample(0.8, 1.2, blobRssi = -75, colorName = null, deltaDb = null),
            SurfaceSample(2.0, 1.0, blobRssi = -50, colorName = null, deltaDb = null),
        )
        val rssiGrid1 = rasterizeCoverageSurface(rssiSamples, 2.5)!!
        val rssiGrid2 = rasterizeCoverageSurface(rssiSamples.reversed(), 2.5)!!
        val rssiGrid3 = rasterizeCoverageSurface(rssiSamples.shuffled(Random(123)), 2.5)!!
        assertArrayEquals(rssiGrid1.pixels, rssiGrid2.pixels)
        assertArrayEquals(rssiGrid1.pixels, rssiGrid3.pixels)

        // Difference mode
        val diffSamples = listOf(
            SurfaceSample(0.0, 0.0, blobRssi = null, colorName = DIFF_BETTER, deltaDb = 12),
            SurfaceSample(1.0, 0.0, blobRssi = null, colorName = DIFF_WORSE, deltaDb = -6),
            SurfaceSample(0.5, 0.5, blobRssi = null, colorName = DIFF_SAME, deltaDb = 0),
        )
        val diffGrid1 = rasterizeCoverageSurface(diffSamples, 2.0)!!
        val diffGrid2 = rasterizeCoverageSurface(diffSamples.reversed(), 2.0)!!
        val diffGrid3 = rasterizeCoverageSurface(diffSamples.shuffled(Random(456)), 2.0)!!
        assertArrayEquals(diffGrid1.pixels, diffGrid2.pixels)
        assertArrayEquals(diffGrid1.pixels, diffGrid3.pixels)

        // Contention mode
        val contendSamples = listOf(
            SurfaceSample(0.0, 0.0, blobRssi = -50, colorName = CONTEND_MARGIN, deltaDb = null),
            SurfaceSample(1.0, 0.0, blobRssi = -55, colorName = CONTEND_FLOOR, deltaDb = null),
            SurfaceSample(0.5, 0.8, blobRssi = -65, colorName = null, deltaDb = null),
        )
        val contendGrid1 = rasterizeCoverageSurface(contendSamples, 2.0)!!
        val contendGrid2 = rasterizeCoverageSurface(contendSamples.reversed(), 2.0)!!
        val contendGrid3 = rasterizeCoverageSurface(contendSamples.shuffled(Random(789)), 2.0)!!
        assertArrayEquals(contendGrid1.pixels, contendGrid2.pixels)
        assertArrayEquals(contendGrid1.pixels, contendGrid3.pixels)
    }

    @Test
    fun centerAnchoringAndSmoothOverlapBlending() {
        val s1 = SurfaceSample(0.0, 0.0, blobRssi = -35, colorName = null, deltaDb = null)
        val s2 = SurfaceSample(4.0, 0.0, blobRssi = -75, colorName = null, deltaDb = null)
        val r = 4.0
        val grid = rasterizeCoverageSurface(listOf(s1, s2), r)!!

        // Centers should be anchored near -35 dBm and -75 dBm
        val p1 = pixelAt(grid, 0.0, 0.0)
        val p2 = pixelAt(grid, 4.0, 0.0)
        assertEquals(coverageColor(-35), p1)
        assertEquals(coverageColor(-75), p2)

        // Midpoint at (2.0, 0.0) blends smoothly to ~ -55 dBm (yellow)
        val pMid = pixelAt(grid, 2.0, 0.0)
        val midAlpha = (pMid ushr 24) and 0xFF
        assertEquals(0xC0, midAlpha)
        val midR = (pMid ushr 16) and 0xFF
        val midG = (pMid ushr 8) and 0xFF
        assertTrue("midpoint should have yellow/orange hue (R > 200)", midR > 200)
        assertTrue("midpoint should have yellow/orange hue (G > 100)", midG > 100)
        assertTrue("midpoint is an intermediate blend between s1 and s2", pMid != p1 && pMid != p2)

        // Outside distance R of both centers, pixels must stay strictly transparent (0x00000000)
        val cellM = (grid.maxX - grid.minX) / grid.width
        for (row in 0 until grid.height) {
            val wy = grid.maxY - (row + 0.5) * cellM
            for (col in 0 until grid.width) {
                val wx = grid.minX + (col + 0.5) * cellM
                val d1 = hypot(wx - 0.0, wy - 0.0)
                val d2 = hypot(wx - 4.0, wy - 0.0)
                if (d1 >= r && d2 >= r) {
                    val px = grid.pixels[row * grid.width + col]
                    assertEquals(0, px)
                }
            }
        }
    }

    @Test
    fun repeatedSpotAveragingAndUniformAlpha() {
        val single = SurfaceSample(0.0, 0.0, blobRssi = -50, colorName = null, deltaDb = null)
        val singleGrid = rasterizeCoverageSurface(listOf(single), 2.0)!!
        val singlePixel = pixelAt(singleGrid, 0.0, 0.0)
        val singleAlpha = (singlePixel ushr 24) and 0xFF
        assertEquals(0xC0, singleAlpha)

        val pair = listOf(
            SurfaceSample(0.0, 0.0, blobRssi = -40, colorName = null, deltaDb = null),
            SurfaceSample(0.0, 0.0, blobRssi = -60, colorName = null, deltaDb = null),
        )
        val pairGrid = rasterizeCoverageSurface(pair, 2.0)!!
        val pairPixel = pixelAt(pairGrid, 0.0, 0.0)
        val pairAlpha = (pairPixel ushr 24) and 0xFF
        assertEquals(0xC0, pairAlpha)
        assertEquals(coverageColor(-50), pairPixel)
        assertEquals(singlePixel, pairPixel)
    }

    @Test
    fun differenceModeMerging() {
        // Overlapping +12 dB and +8 dB merge cleanly to blue
        val sBetter1 = SurfaceSample(0.0, 0.0, blobRssi = null, colorName = DIFF_BETTER, deltaDb = 12)
        val sBetter2 = SurfaceSample(1.0, 0.0, blobRssi = null, colorName = DIFF_BETTER, deltaDb = 8)
        val blueGrid = rasterizeCoverageSurface(listOf(sBetter1, sBetter2), 2.0)!!
        val midBlue = pixelAt(blueGrid, 0.5, 0.0)
        assertEquals((0xA0 shl 24) or 0x1565C0, midBlue)

        // +10 dB and -10 dB at the same point cancel to gray
        val sCancel1 = SurfaceSample(0.0, 0.0, blobRssi = null, colorName = DIFF_BETTER, deltaDb = 10)
        val sCancel2 = SurfaceSample(0.0, 0.0, blobRssi = null, colorName = DIFF_WORSE, deltaDb = -10)
        val grayGrid = rasterizeCoverageSurface(listOf(sCancel1, sCancel2), 2.0)!!
        val cancelPixel = pixelAt(grayGrid, 0.0, 0.0)
        assertEquals((0xA0 shl 24) or 0x757575, cancelPixel)

        // DIFF_NONE samples do not corrupt or alter filled pixels
        val sNone = SurfaceSample(0.0, 0.0, blobRssi = null, colorName = DIFF_NONE, deltaDb = null)
        val mixedGrid = rasterizeCoverageSurface(listOf(sCancel1, sCancel2, sNone), 2.0)!!
        assertArrayEquals(grayGrid.pixels, mixedGrid.pixels)
    }

    @Test
    fun contentionModeMergingAndPriorities() {
        // Co-located clean and contending samples resolve order-independently to contention
        val clean = SurfaceSample(0.0, 0.0, blobRssi = -50, colorName = null, deltaDb = null)
        val contendMargin = SurfaceSample(0.0, 0.0, blobRssi = -50, colorName = CONTEND_MARGIN, deltaDb = null)
        val gridContend1 = rasterizeCoverageSurface(listOf(clean, contendMargin), 2.0)!!
        val gridContend2 = rasterizeCoverageSurface(listOf(contendMargin, clean), 2.0)!!
        assertArrayEquals(gridContend1.pixels, gridContend2.pixels)
        val px = pixelAt(gridContend1, 0.0, 0.0)
        assertEquals((0xC0 shl 24) or 0xC2185B, px)

        // CONTEND_MARGIN beats CONTEND_FLOOR on ties
        val contendFloor = SurfaceSample(0.0, 0.0, blobRssi = -50, colorName = CONTEND_FLOOR, deltaDb = null)
        val tieGrid = rasterizeCoverageSurface(listOf(contendMargin, contendFloor), 2.0)!!
        val tiePx = pixelAt(tieGrid, 0.0, 0.0)
        assertEquals((0xC0 shl 24) or 0xC2185B, tiePx)

        // Clean sample center is not overwritten by grazing contending sample near distance R
        val cleanCenter = SurfaceSample(0.0, 0.0, blobRssi = -45, colorName = null, deltaDb = null)
        val grazingContend = SurfaceSample(3.5, 0.0, blobRssi = -70, colorName = CONTEND_MARGIN, deltaDb = null)
        val grazingGrid = rasterizeCoverageSurface(listOf(cleanCenter, grazingContend), 4.0)!!
        val centerPx = pixelAt(grazingGrid, 0.0, 0.0)
        // Center weight of clean (dist=0) vastly exceeds grazing contend (dist=3.5/4.0), so clean coverage wins
        val centerAlpha = (centerPx ushr 24) and 0xFF
        assertEquals(0xC0, centerAlpha)
        assertEquals(coverageColor(-45), centerPx)
    }

    @Test
    fun largeSpanOutdoorWalkDoesNotVanish() {
        // 2,000 m span outdoor walk with radiusM = 2.5
        val s1 = SurfaceSample(0.0, 0.0, blobRssi = -50, colorName = null, deltaDb = null)
        val s2 = SurfaceSample(2000.0, 2000.0, blobRssi = -60, colorName = null, deltaDb = null)
        val grid = rasterizeCoverageSurface(listOf(s1, s2), 2.5, maxGridDim = 768)
        assertNotNull(grid)
        val g = grid!!

        val p1 = pixelAt(g, 0.0, 0.0)
        val p2 = pixelAt(g, 2000.0, 2000.0)
        assertTrue("Sample 1 must not vanish (alpha > 0)", (p1 ushr 24) and 0xFF > 0)
        assertTrue("Sample 2 must not vanish (alpha > 0)", (p2 ushr 24) and 0xFF > 0)
    }

    @Test
    fun invalidInputsReturnNull() {
        assertNull(rasterizeCoverageSurface(emptyList(), 2.0))
        assertNull(rasterizeCoverageSurface(listOf(SurfaceSample(0.0, 0.0, null, null, null)), 2.0))
        assertNull(rasterizeCoverageSurface(listOf(SurfaceSample(0.0, 0.0, null, DIFF_NONE, null)), 2.0))
        assertNull(rasterizeCoverageSurface(listOf(SurfaceSample(0.0, 0.0, -50, null, null)), -1.0))
        assertNull(rasterizeCoverageSurface(listOf(SurfaceSample(0.0, 0.0, -50, null, null)), 0.0))
        assertNull(rasterizeCoverageSurface(listOf(SurfaceSample(0.0, 0.0, -50, null, null)), Double.NaN))
    }
}
