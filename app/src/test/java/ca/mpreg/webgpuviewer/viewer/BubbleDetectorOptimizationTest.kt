package ca.mpreg.webgpuviewer.viewer

import ca.mpreg.webgpuviewer.renderer.InkMap
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.ByteBuffer

class BubbleDetectorOptimizationTest {

    @AfterEach
    fun tearDown() {
        BubbleDetectionCache.clearForTests()
    }

    private fun drawLettering(luma: ByteArray, w: Int, cx: Int, cy: Int, fgLuma: Int) {
        // Two rows x 5 detached 5x12 letter bars (well inside MIN_LETTERS >= 3 & MIN_ROW >= 3)
        val rowOffsets = intArrayOf(-12, 8)
        val colOffsets = intArrayOf(-28, -14, 0, 14, 28)
        for (ry in rowOffsets) {
            for (rx in colOffsets) {
                for (dy in 0 until 12) {
                    val py = cy + ry + dy
                    for (dx in 0 until 5) {
                        val px = cx + rx + dx
                        luma[py * w + px] = fgLuma.toByte()
                    }
                }
            }
        }
    }

    private fun fillEllipse(
        luma: ByteArray,
        w: Int,
        h: Int,
        cx: Int,
        cy: Int,
        rx: Int,
        ry: Int,
        fillLuma: Int,
        outlineLuma: Int,
        outlineWidth: Int = 3,
        gapTopRight: Boolean = false,
    ) {
        val y0 = (cy - ry - outlineWidth).coerceAtLeast(1)
        val y1 = (cy + ry + outlineWidth).coerceAtMost(h - 2)
        val x0 = (cx - rx - outlineWidth).coerceAtLeast(1)
        val x1 = (cx + rx + outlineWidth).coerceAtMost(w - 2)
        for (y in y0..y1) {
            val dy = (y - cy).toFloat() / ry
            for (x in x0..x1) {
                val dx = (x - cx).toFloat() / rx
                val distSq = dx * dx + dy * dy
                if (distSq <= 1f) {
                    luma[y * w + x] = fillLuma.toByte()
                } else {
                    val innerDx = (x - cx).toFloat() / (rx + outlineWidth)
                    val innerDy = (y - cy).toFloat() / (ry + outlineWidth)
                    if (innerDx * innerDx + innerDy * innerDy <= 1f) {
                        if (gapTopRight && x in cx..(cx + 2) && y < cy) {
                            // 2-3px gap leaking interior to surrounding white paper
                            luma[y * w + x] = fillLuma.toByte()
                        } else {
                            luma[y * w + x] = outlineLuma.toByte()
                        }
                    }
                }
            }
        }
    }

    private fun buildCleanPage(w: Int = 640, h: Int = 960): InkMap {
        val luma = ByteArray(w * h) { 210.toByte() } // non-gutter gray-white paper outside panel
        // Dark panel frame inside page margins
        for (y in 40 until h - 40) {
            for (x in 40 until w - 40) {
                if (x < 46 || x >= w - 46 || y < 46 || y >= h - 46) {
                    luma[y * w + x] = 20.toByte()
                } else {
                    luma[y * w + x] = 195.toByte()
                }
            }
        }
        // 1. Clean closed white bubble
        fillEllipse(luma, w, h, 200, 250, 75, 52, fillLuma = 248, outlineLuma = 12)
        drawLettering(luma, w, 200, 250, fgLuma = 15)

        // 2. Hard negative: solid black ink block inside a bright patch (no lettering)
        fillEllipse(luma, w, h, 450, 620, 70, 50, fillLuma = 248, outlineLuma = 12)
        for (y in 595..645) for (x in 410..490) luma[y * w + x] = 15.toByte()

        return InkMap(luma, w, h, 1f)
    }

    private fun buildChallengingPage(w: Int = 640, h: Int = 960): InkMap {
        // White outside gutter so broken outline bubble at (200, 250) leaks if unbridged!
        val luma = ByteArray(w * h) { 245.toByte() }
        // Panel 1: white interior touching top-right white gutter via 2px gap in broken outline
        fillEllipse(luma, w, h, 200, 250, 75, 52, fillLuma = 248, outlineLuma = 15, gapTopRight = true)
        drawLettering(luma, w, 200, 250, fgLuma = 15)

        // Panel 2: Dark inverted flashback bubble surrounded by mid-gray artwork (140)
        for (y in 380 until 620) for (x in 80 until 560) luma[y * w + x] = 140.toByte()
        fillEllipse(luma, w, h, 320, 500, 80, 56, fillLuma = 24, outlineLuma = 235)
        drawLettering(luma, w, 320, 500, fgLuma = 242)

        // Panel 3: Tinted screentone bubble (luma ~150) surrounded by mid-dark border
        for (y in 660 until 900) for (x in 80 until 560) luma[y * w + x] = 60.toByte()
        fillEllipse(luma, w, h, 320, 780, 78, 54, fillLuma = 150, outlineLuma = 18)
        drawLettering(luma, w, 320, 780, fgLuma = 18)

        return InkMap(luma, w, h, 1f)
    }

    @Test
    fun `fast-first matches baseline on clean bubbles and rescues broken, inverted, and tinted bubbles with zero hard-negative FPs`() {
        val clean = buildCleanPage()
        val tapCleanBaseline = BubbleDetector.findBaselineOnly(clean, 200, 250)
        val tapCleanFast = BubbleDetector.findFastFirst(clean, 200, 250)
        assertNotNull(tapCleanBaseline)
        assertNotNull(tapCleanFast)
        assertEquals(tapCleanBaseline!!.x0, tapCleanFast!!.x0)
        assertEquals(tapCleanBaseline.y0, tapCleanFast.y0)
        assertEquals(tapCleanBaseline.width, tapCleanFast.width)
        assertEquals(tapCleanBaseline.height, tapCleanFast.height)

        // Hard negative (large solid mark) is rejected by both
        assertNull(BubbleDetector.findFastFirst(clean, 450, 620))
        val cleanScan = BubbleDetector.findAllFastFirst(clean)
        assertEquals(1, cleanScan.size)

        // Challenging page: baseline misses all 3; fast-first finds all 3!
        BubbleDetectionCache.clearForTests()
        val tricky = buildChallengingPage()
        assertNull(BubbleDetector.findBaselineOnly(tricky, 200, 250))
        assertNull(BubbleDetector.findBaselineOnly(tricky, 320, 500))
        assertNull(BubbleDetector.findBaselineOnly(tricky, 320, 780))

        assertNotNull(BubbleDetector.findFastFirst(tricky, 200, 250))
        assertNotNull(BubbleDetector.findFastFirst(tricky, 320, 500))
        assertNotNull(BubbleDetector.findFastFirst(tricky, 320, 780))

        val allBaseline = BubbleDetector.findAllBaselineOnly(tricky)
        val allFast = BubbleDetector.findAllFastFirst(tricky)
        assertEquals(0, allBaseline.size)
        assertEquals(3, allFast.size)

        // Subsequent tap and scan hit per-InkMap cache with identical mask output
        val cachedHit = BubbleDetector.findFastFirst(tricky, 320, 500)
        assertNotNull(cachedHit)
        assertTrue(cachedHit!!.mask.isNotEmpty())
        assertEquals(allFast, BubbleDetector.findAllFastFirst(tricky))
    }

    @Test
    fun `optimized InkMap_from matches legacy 2x2 min-pool luma byte-for-byte and benchmarks fast-first speedup`() {
        val srcW = 1600
        val srcH = 2400
        val buf = ByteBuffer.allocateDirect(srcW * srcH * 4)
        for (y in 0 until srcH) {
            for (x in 0 until srcW) {
                val r = (x * 7 + y * 3) and 0xFF
                val g = (x * 5 + y * 11) and 0xFF
                val b = (x * 13 + y * 2) and 0xFF
                buf.put(r.toByte())
                buf.put(g.toByte())
                buf.put(b.toByte())
                buf.put(0xFF.toByte())
            }
        }
        buf.rewind()

        val inkStart = System.nanoTime()
        val map = InkMap.from(buf, srcW, srcH)!!
        val inkMs = (System.nanoTime() - inkStart) / 1_000_000.0

        // Recompute exact reference 2x2 min-pool formula independently
        val mw = map.width
        val mh = map.height
        val expected = ByteArray(mw * mh)
        val stepX = srcW.toFloat() / mw
        val stepY = srcH.toFloat() / mh
        for (y in 0 until mh) {
            val sy0 = minOf(srcH - 1, (y * stepY).toInt())
            val sy1 = minOf(srcH - 1, ((y + 0.5f) * stepY).toInt())
            for (x in 0 until mw) {
                val sx0 = minOf(srcW - 1, (x * stepX).toInt())
                val sx1 = minOf(srcW - 1, ((x + 0.5f) * stepX).toInt())
                fun refLuma(px: Int, py: Int): Int {
                    val idx = (py * srcW + px) * 4
                    val rr = buf.get(idx).toInt() and 0xFF
                    val gg = buf.get(idx + 1).toInt() and 0xFF
                    val bb = buf.get(idx + 2).toInt() and 0xFF
                    return (rr + 2 * gg + bb) shr 2
                }
                val d = minOf(refLuma(sx0, sy0), refLuma(sx1, sy0), refLuma(sx0, sy1), refLuma(sx1, sy1))
                expected[y * mw + x] = d.toByte()
            }
        }
        assertArrayEquals(expected, map.luma)

        // JVM CPU benchmark comparison (Linux CI JVM only — NOT Android device performance)
        val clean = buildCleanPage()
        val tricky = buildChallengingPage()
        BubbleDetectionCache.clearForTests()
        val baseTapNs = System.nanoTime()
        repeat(20) { BubbleDetector.findBaselineOnly(clean, 200, 250) }
        val baseTapMs = (System.nanoTime() - baseTapNs) / 20_000_000.0

        val fastCleanTapNs = System.nanoTime()
        repeat(20) { BubbleDetector.findFastFirst(clean, 200, 250) }
        val fastCleanTapMs = (System.nanoTime() - fastCleanTapNs) / 20_000_000.0

        BubbleDetectionCache.clearForTests()
        val coldTrickyTapNs = System.nanoTime()
        BubbleDetector.findFastFirst(tricky, 320, 500)
        val coldTrickyTapMs = (System.nanoTime() - coldTrickyTapNs) / 1_000_000.0

        val coldScanNs = System.nanoTime()
        BubbleDetector.findAllFastFirst(tricky)
        val coldScanMs = (System.nanoTime() - coldScanNs) / 1_000_000.0

        val warmTapNs = System.nanoTime()
        repeat(200) { BubbleDetector.findFastFirst(tricky, 320, 500) }
        val warmTapMs = (System.nanoTime() - warmTapNs) / 200_000_000.0

        println(
            "BUBBLE_BENCH (JVM x86_64): InkMap(1600x2400)=${"%.2f".format(inkMs)}ms | " +
                "tap_clean_base=${"%.2f".format(baseTapMs)}ms vs tap_clean_fast=${"%.2f".format(fastCleanTapMs)}ms | " +
                "tap_dark_roi_fallback=${"%.2f".format(coldTrickyTapMs)}ms | " +
                "cold_full_scan_all_passes=${"%.2f".format(coldScanMs)}ms | " +
                "cached_tap=${"%.4f".format(warmTapMs)}ms",
        )
    }
}
