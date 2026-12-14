package ca.mpreg.webgpuviewer.viewer

import ca.mpreg.webgpuviewer.renderer.InkMap
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * A bubble mask detected on an [InkMap], split out publicly for fast-first detection,
 * per-[InkMap] caching, and JVM benchmarking without pulling in WebGPU device dependencies.
 */
class DetectedBubble(
    val x0: Int,
    val y0: Int,
    val width: Int,
    val height: Int,
    val mask: ByteArray,
)

/**
 * Bounded weak per-[InkMap] cache storing pre-computed bubble detections, gutter masks,
 * and panel reading orders so repeated taps, bubble-stepping, and Panel Zoom never re-scan
 * the same page's [InkMap]. Automatically freed by GC when the page's [InkMap] leaves memory.
 */
object BubbleDetectionCache {

    private class CachedAnalysis {
        val bubblesByEdge = HashMap<Int, List<DetectedBubble>>(2)
        var gutters: BooleanArray? = null
        var panelsLtr: List<IntArray>? = null
        var panelsRtl: List<IntArray>? = null
    }

    private val entries = WeakHashMap<InkMap, CachedAnalysis>()

    private fun entryLocked(map: InkMap): CachedAnalysis =
        entries.getOrPut(map) { CachedAnalysis() }

    fun getBubbles(map: InkMap, openEdge: Int): List<DetectedBubble>? =
        synchronized(entries) { entries[map]?.bubblesByEdge?.get(openEdge) }

    fun putBubbles(
        map: InkMap,
        openEdge: Int,
        bubbles: List<DetectedBubble>,
    ): List<DetectedBubble> = synchronized(entries) {
        entryLocked(map).bubblesByEdge[openEdge] = bubbles
        bubbles
    }

    fun getOrComputeGutters(map: InkMap, compute: () -> BooleanArray): BooleanArray {
        synchronized(entries) {
            entries[map]?.gutters?.let { return it }
        }
        val computed = compute()
        synchronized(entries) {
            val entry = entryLocked(map)
            return entry.gutters ?: computed.also { entry.gutters = it }
        }
    }

    fun getOrComputePanels(
        map: InkMap,
        rightToLeft: Boolean,
        compute: () -> List<IntArray>,
    ): List<IntArray> {
        synchronized(entries) {
            val cached = entries[map]
            val existing = if (rightToLeft) cached?.panelsRtl else cached?.panelsLtr
            if (existing != null) return existing
        }
        val computed = compute()
        synchronized(entries) {
            val entry = entryLocked(map)
            return if (rightToLeft) {
                entry.panelsRtl ?: computed.also { entry.panelsRtl = it }
            } else {
                entry.panelsLtr ?: computed.also { entry.panelsLtr = it }
            }
        }
    }

    fun clearForTests() {
        synchronized(entries) { entries.clear() }
    }
}

/**
 * Fast-first speech bubble detector combining:
 * 1. Cache-first hit testing against precomputed per-[InkMap] detections;
 * 2. Zero-allocation Tier 0 baseline BFS on clean/spiky bright bubbles;
 * 3. Selective, polarity-gated local ROI fallback for broken outlines (morphological
 *    bridge), tinted/screentone bubbles, and inverted dark bubbles identified in Colab testing.
 */
object BubbleDetector {

    const val NO_EDGE = 0
    const val LEFT_EDGE = 1
    const val RIGHT_EDGE = 2

    private const val MIN_SEED_LUMA = 165
    private const val PAPER_FRACTION = 0.82f
    private const val SEED_RADIUS = 10
    private const val MAX_AREA = 0.12f
    private const val MIN_INK = 0.015f
    private const val MAX_INK = 0.45f
    private const val MAX_MARK = 0.2f
    private const val MIN_COMPACTNESS = 0.33f
    private const val MIN_FILL = 0.3f
    private const val CLOSE = 3
    private const val OUTLINE = 2
    private const val MIN_LETTERS = 3
    private const val LETTER_UNIFORMITY = 0.5f
    private const val MIN_ROW = 3
    private const val PAD = 4

    // Polarity-gated fallback thresholds matching Colab V2 benchmarks
    private const val DARK_BODY_MAX_LUMA = 72
    private const val DARK_INV_MIN_SEED_LUMA = 180
    private const val DARK_INV_PAPER_FRACTION = 0.78f
    private const val TINTED_MIN_SEED_LUMA = 122
    private const val TINTED_MIN_BODY_LUMA = 103 // int(122 * 0.85)
    private const val TINTED_MAX_BODY_LUMA = 174
    private const val TINTED_PAPER_FRACTION = 0.84f
    private const val FALLBACK_MIN_COMPACTNESS = 0.30f

    /**
     * Exact zero-allocation baseline flood at ([x], [y]), exported for before/after benchmarks.
     */
    fun findBaselineOnly(
        map: InkMap,
        x: Int,
        y: Int,
        openEdge: Int = NO_EDGE,
        strict: Boolean = false,
    ): DetectedBubble? {
        if (map.width <= 0 || map.height <= 0 || x !in 0 until map.width || y !in 0 until map.height) {
            return null
        }
        return findInGrid(
            luma = map.luma,
            gridW = map.width,
            gridH = map.height,
            fullW = map.width,
            fullH = map.height,
            offsetX = 0,
            offsetY = 0,
            localX = x,
            localY = y,
            openEdge = openEdge,
            strict = strict,
            floodMask = null,
            minSeedLuma = MIN_SEED_LUMA,
            paperFraction = PAPER_FRACTION,
            minCompactness = MIN_COMPACTNESS,
        )
    }

    /**
     * Fast-first detection at ([x], [y]): checks per-[InkMap] cache first, then fast Tier 0
     * baseline flood, and only on miss runs polarity-gated local ROI fallback.
     */
    fun findFastFirst(
        map: InkMap,
        x: Int,
        y: Int,
        openEdge: Int = NO_EDGE,
        strict: Boolean = false,
    ): DetectedBubble? {
        val w = map.width
        val h = map.height
        if (w <= 0 || h <= 0 || x !in 0 until w || y !in 0 until h) return null

        BubbleDetectionCache.getBubbles(map, openEdge)?.let { cached ->
            lookupCachedAt(cached, x, y)?.let { return it }
        }

        // Tier 0: Fast baseline path — zero morphology cost on clean/spiky white bubbles.
        findBaselineOnly(map, x, y, openEdge, strict)?.let { return it }

        // Probe SEED_RADIUS around tap once to choose only plausible polarity branches on a local ROI.
        val luma = map.luma
        var maxLuma = -1
        var maxX = x
        var maxY = y
        var minLuma = 256
        var minX = x
        var minY = y
        val yMin = max(0, y - SEED_RADIUS)
        val yMax = min(h - 1, y + SEED_RADIUS)
        val xMin = max(0, x - SEED_RADIUS)
        val xMax = min(w - 1, x + SEED_RADIUS)
        for (py in yMin..yMax) {
            val row = py * w
            for (px in xMin..xMax) {
                val lv = luma[row + px].toInt() and 0xFF
                if (lv > maxLuma) {
                    maxLuma = lv
                    maxX = px
                    maxY = py
                }
                if (lv < minLuma) {
                    minLuma = lv
                    minX = px
                    minY = py
                }
            }
        }

        val roiRadius = max(96, (0.36f * max(w, h)).toInt())
        val rx0 = max(0, x - roiRadius)
        val ry0 = max(0, y - roiRadius)
        val rx1 = min(w, x + roiRadius + 1)
        val ry1 = min(h, y + roiRadius + 1)
        val rw = rx1 - rx0
        val rh = ry1 - ry0
        if (rw <= 0 || rh <= 0) return null

        val roiLuma = ByteArray(rw * rh)
        for (ry in 0 until rh) {
            System.arraycopy(luma, (ry0 + ry) * w + rx0, roiLuma, ry * rw, rw)
        }

        // Branch B: Broken-outline light bubble (morphological gap-bridge r=1 then r=2 inside ROI)
        if (maxLuma >= MIN_SEED_LUMA) {
            val paperThresh = (MIN_SEED_LUMA * PAPER_FRACTION).toInt()
            val rawPaper = BooleanArray(rw * rh) { (roiLuma[it].toInt() and 0xFF) >= paperThresh }
            val eroded1 = morphPass(rawPaper, rw, rh, 1, dilate = false)
            val bridged1 = morphPass(eroded1, rw, rh, 1, dilate = true)
            findInGrid(
                luma = roiLuma,
                gridW = rw,
                gridH = rh,
                fullW = w,
                fullH = h,
                offsetX = rx0,
                offsetY = ry0,
                localX = maxX - rx0,
                localY = maxY - ry0,
                openEdge = openEdge,
                strict = strict,
                floodMask = bridged1,
                minSeedLuma = MIN_SEED_LUMA,
                paperFraction = PAPER_FRACTION,
                minCompactness = MIN_COMPACTNESS,
            )?.let { return it }

            val eroded2 = morphPass(eroded1, rw, rh, 1, dilate = false)
            val bridged2 = morphPass(morphPass(eroded2, rw, rh, 1, dilate = true), rw, rh, 1, dilate = true)
            findInGrid(
                luma = roiLuma,
                gridW = rw,
                gridH = rh,
                fullW = w,
                fullH = h,
                offsetX = rx0,
                offsetY = ry0,
                localX = maxX - rx0,
                localY = maxY - ry0,
                openEdge = openEdge,
                strict = strict,
                floodMask = bridged2,
                minSeedLuma = MIN_SEED_LUMA,
                paperFraction = PAPER_FRACTION,
                minCompactness = MIN_COMPACTNESS,
            )?.let { return it }
        }

        // Branch C: Tinted / screentone bubble inside local ROI
        var hasTintedInSeed = false
        for (py in yMin..yMax) {
            val row = py * w
            for (px in xMin..xMax) {
                val lv = luma[row + px].toInt() and 0xFF
                if (lv in TINTED_MIN_SEED_LUMA..TINTED_MAX_BODY_LUMA) {
                    hasTintedInSeed = true
                    break
                }
            }
            if (hasTintedInSeed) break
        }
        if (hasTintedInSeed) {
            val rawTinted = BooleanArray(rw * rh) {
                val v = roiLuma[it].toInt() and 0xFF
                v in TINTED_MIN_BODY_LUMA..TINTED_MAX_BODY_LUMA
            }
            val bridgedTinted = morphPass(morphPass(rawTinted, rw, rh, 1, dilate = false), rw, rh, 1, dilate = true)
            // Pick highest tinted luma inside local seed radius
            var tintedSeedX = x - rx0
            var tintedSeedY = y - ry0
            var tintedBest = -1
            for (py in (yMin - ry0)..(yMax - ry0)) {
                val row = py * rw
                for (px in (xMin - rx0)..(xMax - rx0)) {
                    val lv = roiLuma[row + px].toInt() and 0xFF
                    if (lv in TINTED_MIN_SEED_LUMA..TINTED_MAX_BODY_LUMA && lv > tintedBest) {
                        tintedBest = lv
                        tintedSeedX = px
                        tintedSeedY = py
                    }
                }
            }
            if (tintedBest >= TINTED_MIN_SEED_LUMA) {
                findInGrid(
                    luma = roiLuma,
                    gridW = rw,
                    gridH = rh,
                    fullW = w,
                    fullH = h,
                    offsetX = rx0,
                    offsetY = ry0,
                    localX = tintedSeedX,
                    localY = tintedSeedY,
                    openEdge = openEdge,
                    strict = strict,
                    floodMask = bridgedTinted,
                    minSeedLuma = TINTED_MIN_SEED_LUMA,
                    paperFraction = TINTED_PAPER_FRACTION,
                    minCompactness = FALLBACK_MIN_COMPACTNESS,
                )?.let { return it }
            }
        }

        // Branch A: Inverted dark bubble (white text inside dark flashback body)
        if (minLuma <= DARK_BODY_MAX_LUMA) {
            val invRoi = ByteArray(rw * rh) { (255 - (roiLuma[it].toInt() and 0xFF)).toByte() }
            val darkBody = BooleanArray(rw * rh) { (roiLuma[it].toInt() and 0xFF) <= DARK_BODY_MAX_LUMA }
            val bridgedDark = morphPass(morphPass(darkBody, rw, rh, 1, dilate = false), rw, rh, 1, dilate = true)
            findInGrid(
                luma = invRoi,
                gridW = rw,
                gridH = rh,
                fullW = w,
                fullH = h,
                offsetX = rx0,
                offsetY = ry0,
                localX = minX - rx0,
                localY = minY - ry0,
                openEdge = openEdge,
                strict = strict,
                floodMask = bridgedDark,
                minSeedLuma = DARK_INV_MIN_SEED_LUMA,
                paperFraction = DARK_INV_PAPER_FRACTION,
                minCompactness = FALLBACK_MIN_COMPACTNESS,
            )?.let { return it }
        }

        return null
    }

    /**
     * Exact zero-allocation baseline full-page scan, exported for benchmarks.
     */
    fun findAllBaselineOnly(map: InkMap, openEdge: Int = NO_EDGE): List<DetectedBubble> {
        val w = map.width
        val h = map.height
        if (w <= 0 || h <= 0) return emptyList()
        val luma = map.luma
        val paper = (MIN_SEED_LUMA * PAPER_FRACTION).toInt()
        val seen = BooleanArray(w * h)
        val queue = IntArray(w * h)
        val out = ArrayList<DetectedBubble>()
        scanComponentMask(
            luma = luma,
            w = w,
            h = h,
            openEdge = openEdge,
            floodMask = null,
            seedThreshold = paper,
            minSeedLuma = MIN_SEED_LUMA,
            paperFraction = PAPER_FRACTION,
            minCompactness = MIN_COMPACTNESS,
            seen = seen,
            queue = queue,
            claimedBoxes = null,
            out = out,
        )
        return out
    }

    /**
     * Cache-backed fast-first whole-page scan: serves cached results immediately on repeat
     * lookups and gates morphology / tinted / dark fallback scans on cheap Pass-0 statistics
     * while skipping regions already matched by earlier passes.
     */
    fun findAllFastFirst(map: InkMap, openEdge: Int = NO_EDGE): List<DetectedBubble> {
        val w = map.width
        val h = map.height
        if (w <= 0 || h <= 0) return emptyList()

        BubbleDetectionCache.getBubbles(map, openEdge)?.let { return it }

        val luma = map.luma
        val n = w * h
        val paper = (MIN_SEED_LUMA * PAPER_FRACTION).toInt()
        val seen = BooleanArray(n)
        val queue = IntArray(n)
        val out = ArrayList<DetectedBubble>()

        val stats = scanComponentMask(
            luma = luma,
            w = w,
            h = h,
            openEdge = openEdge,
            floodMask = null,
            seedThreshold = paper,
            minSeedLuma = MIN_SEED_LUMA,
            paperFraction = PAPER_FRACTION,
            minCompactness = MIN_COMPACTNESS,
            seen = seen,
            queue = queue,
            claimedBoxes = null,
            out = out,
        )

        // Broken-outline light bubble fallback only needed when a bright patch touched an edge or overflowed.
        if (stats.hasLeakedBrightPatch) {
            val rawPaper = BooleanArray(n) { (luma[it].toInt() and 0xFF) >= paper }
            val eroded1 = morphPass(rawPaper, w, h, 1, dilate = false)
            val bridged1 = morphPass(eroded1, w, h, 1, dilate = true)
            seen.fill(false)
            scanComponentMask(
                luma = luma,
                w = w,
                h = h,
                openEdge = openEdge,
                floodMask = bridged1,
                seedThreshold = paper,
                minSeedLuma = MIN_SEED_LUMA,
                paperFraction = PAPER_FRACTION,
                minCompactness = MIN_COMPACTNESS,
                seen = seen,
                queue = queue,
                claimedBoxes = out,
                out = out,
            )

            val eroded2 = morphPass(eroded1, w, h, 1, dilate = false)
            val bridged2 = morphPass(morphPass(eroded2, w, h, 1, dilate = true), w, h, 1, dilate = true)
            seen.fill(false)
            scanComponentMask(
                luma = luma,
                w = w,
                h = h,
                openEdge = openEdge,
                floodMask = bridged2,
                seedThreshold = paper,
                minSeedLuma = MIN_SEED_LUMA,
                paperFraction = PAPER_FRACTION,
                minCompactness = MIN_COMPACTNESS,
                seen = seen,
                queue = queue,
                claimedBoxes = out,
                out = out,
            )
        }

        // Gated by Pass-0 telemetry counts so crisp B&W manga pays zero extra passes.
        var darkCount = 0
        var tintedCount = 0
        for (i in 0 until n) {
            val v = luma[i].toInt() and 0xFF
            if (v <= DARK_BODY_MAX_LUMA) darkCount++
            else if (v in TINTED_MIN_BODY_LUMA..TINTED_MAX_BODY_LUMA) tintedCount++
        }

        if (tintedCount >= 300) {
            val rawTinted = BooleanArray(n) {
                val v = luma[it].toInt() and 0xFF
                v in TINTED_MIN_BODY_LUMA..TINTED_MAX_BODY_LUMA
            }
            val bridgedTinted = morphPass(morphPass(rawTinted, w, h, 1, dilate = false), w, h, 1, dilate = true)
            seen.fill(false)
            scanComponentMask(
                luma = luma,
                w = w,
                h = h,
                openEdge = openEdge,
                floodMask = bridgedTinted,
                seedThreshold = TINTED_MIN_BODY_LUMA,
                minSeedLuma = TINTED_MIN_SEED_LUMA,
                paperFraction = TINTED_PAPER_FRACTION,
                minCompactness = FALLBACK_MIN_COMPACTNESS,
                seen = seen,
                queue = queue,
                claimedBoxes = out,
                out = out,
            )
        }

        if (darkCount >= 300) {
            val darkBody = BooleanArray(n) { (luma[it].toInt() and 0xFF) <= DARK_BODY_MAX_LUMA }
            val bridgedDark = morphPass(morphPass(darkBody, w, h, 1, dilate = false), w, h, 1, dilate = true)
            val invLuma = ByteArray(n) { (255 - (luma[it].toInt() and 0xFF)).toByte() }
            seen.fill(false)
            scanComponentMask(
                luma = invLuma,
                w = w,
                h = h,
                openEdge = openEdge,
                floodMask = bridgedDark,
                seedThreshold = (DARK_INV_MIN_SEED_LUMA * DARK_INV_PAPER_FRACTION).toInt(),
                minSeedLuma = DARK_INV_MIN_SEED_LUMA,
                paperFraction = DARK_INV_PAPER_FRACTION,
                minCompactness = FALLBACK_MIN_COMPACTNESS,
                seen = seen,
                queue = queue,
                claimedBoxes = out,
                out = out,
            )
        }

        val frozen = out.toList()
        return BubbleDetectionCache.putBubbles(map, openEdge, frozen)
    }

    private class ScanStats(val hasLeakedBrightPatch: Boolean)

    private fun scanComponentMask(
        luma: ByteArray,
        w: Int,
        h: Int,
        openEdge: Int,
        floodMask: BooleanArray?,
        seedThreshold: Int,
        minSeedLuma: Int,
        paperFraction: Float,
        minCompactness: Float,
        seen: BooleanArray,
        queue: IntArray,
        claimedBoxes: List<DetectedBubble>?,
        out: MutableList<DetectedBubble>,
    ): ScanStats {
        val n = w * h
        val maxArea = (MAX_AREA * n).toInt()
        val minW = 0.03f * w
        val minH = 0.02f * h
        var hasLeaked = false

        for (start in 0 until n) {
            if (seen[start]) continue
            val inRegion = if (floodMask != null) {
                floodMask[start]
            } else {
                (luma[start].toInt() and 0xFF) >= seedThreshold
            }
            if (!inRegion) continue

            var head = 0
            var tail = 0
            seen[start] = true
            queue[tail++] = start
            var brightest = start
            var brightestVal = luma[start].toInt() and 0xFF
            var edge = false
            val sx = start % w
            val sy = start / w
            var x0 = sx
            var x1 = sx
            var y0 = sy
            var y1 = sy

            while (head < tail) {
                val i = queue[head++]
                val px = i % w
                val py = i / w
                if (px < x0) x0 = px
                if (px > x1) x1 = px
                if (py < y0) y0 = py
                if (py > y1) y1 = py
                if (py == 0 || py == h - 1 ||
                    (px == 0 && openEdge != LEFT_EDGE) ||
                    (px == w - 1 && openEdge != RIGHT_EDGE)
                ) {
                    edge = true
                }
                val lv = luma[i].toInt() and 0xFF
                if (lv > brightestVal) {
                    brightestVal = lv
                    brightest = i
                }
                if (px > 0) {
                    val left = i - 1
                    if (!seen[left] && (floodMask?.get(left) ?: ((luma[left].toInt() and 0xFF) >= seedThreshold))) {
                        seen[left] = true
                        queue[tail++] = left
                    }
                }
                if (px < w - 1) {
                    val right = i + 1
                    if (!seen[right] && (floodMask?.get(right) ?: ((luma[right].toInt() and 0xFF) >= seedThreshold))) {
                        seen[right] = true
                        queue[tail++] = right
                    }
                }
                if (py > 0) {
                    val up = i - w
                    if (!seen[up] && (floodMask?.get(up) ?: ((luma[up].toInt() and 0xFF) >= seedThreshold))) {
                        seen[up] = true
                        queue[tail++] = up
                    }
                }
                if (py < h - 1) {
                    val down = i + w
                    if (!seen[down] && (floodMask?.get(down) ?: ((luma[down].toInt() and 0xFF) >= seedThreshold))) {
                        seen[down] = true
                        queue[tail++] = down
                    }
                }
            }

            if (edge && tail >= 400) hasLeaked = true
            if (edge || tail > maxArea || tail < 200) continue
            val compW = x1 - x0 + 1
            val compH = y1 - y0 + 1
            if (compW < minW || compH < minH) continue
            if (brightestVal < minSeedLuma) continue
            if (claimedBoxes != null && overlapsAny(x0, y0, compW, compH, claimedBoxes)) continue

            val found = findInGrid(
                luma = luma,
                gridW = w,
                gridH = h,
                fullW = w,
                fullH = h,
                offsetX = 0,
                offsetY = 0,
                localX = brightest % w,
                localY = brightest / w,
                openEdge = openEdge,
                strict = true,
                floodMask = floodMask,
                minSeedLuma = minSeedLuma,
                paperFraction = paperFraction,
                minCompactness = minCompactness,
            ) ?: continue

            if (!overlapsAny(found.x0, found.y0, found.width, found.height, out)) {
                out += found
            }
        }
        return ScanStats(hasLeakedBrightPatch = hasLeaked)
    }

    private fun lookupCachedAt(cached: List<DetectedBubble>, x: Int, y: Int): DetectedBubble? {
        for (i in cached.indices) {
            val b = cached[i]
            if (x >= b.x0 && x < b.x0 + b.width && y >= b.y0 && y < b.y0 + b.height) {
                val maskVal = b.mask[(y - b.y0) * b.width + (x - b.x0)].toInt() and 0xFF
                if (maskVal >= 64) return b
            }
        }
        return null
    }

    private fun overlapsAny(
        x0: Int,
        y0: Int,
        width: Int,
        height: Int,
        others: List<DetectedBubble>,
    ): Boolean {
        val x1 = x0 + width
        val y1 = y0 + height
        val area = width * height
        for (i in others.indices) {
            val o = others[i]
            val ix = max(0, min(x1, o.x0 + o.width) - max(x0, o.x0))
            val iy = max(0, min(y1, o.y0 + o.height) - max(y0, o.y0))
            if (ix * iy > 0.5f * min(area, o.width * o.height)) return true
        }
        return false
    }

    private fun findInGrid(
        luma: ByteArray,
        gridW: Int,
        gridH: Int,
        fullW: Int,
        fullH: Int,
        offsetX: Int,
        offsetY: Int,
        localX: Int,
        localY: Int,
        openEdge: Int,
        strict: Boolean,
        floodMask: BooleanArray?,
        minSeedLuma: Int,
        paperFraction: Float,
        minCompactness: Float,
    ): DetectedBubble? {
        if (localX !in 0 until gridW || localY !in 0 until gridH) return null

        var seedX = localX
        var seedY = localY
        var seedLuma = luma[seedY * gridW + seedX].toInt() and 0xFF
        if (seedLuma < minSeedLuma) {
            val yStart = max(0, localY - SEED_RADIUS)
            val yEnd = min(gridH - 1, localY + SEED_RADIUS)
            val xStart = max(0, localX - SEED_RADIUS)
            val xEnd = min(gridW - 1, localX + SEED_RADIUS)
            for (py in yStart..yEnd) {
                val row = py * gridW
                for (px in xStart..xEnd) {
                    val idx = row + px
                    if (floodMask != null && !floodMask[idx]) continue
                    val lv = luma[idx].toInt() and 0xFF
                    if (lv > seedLuma) {
                        seedLuma = lv
                        seedX = px
                        seedY = py
                    }
                }
            }
            if (seedLuma < minSeedLuma) return null
        }

        val seedIdx = seedY * gridW + seedX
        val paper = (seedLuma * paperFraction).toInt()
        if ((luma[seedIdx].toInt() and 0xFF) < paper) return null
        if (floodMask != null && !floodMask[seedIdx]) return null

        val maxArea = (MAX_AREA * fullW * fullH).toInt()
        val inside = BooleanArray(gridW * gridH)
        val queue = IntArray(maxArea + 1)
        var head = 0
        var tail = 0
        var x0 = seedX
        var x1 = seedX
        var y0 = seedY
        var y1 = seedY
        inside[seedIdx] = true
        queue[tail++] = seedIdx

        while (head < tail) {
            val i = queue[head++]
            val px = i % gridW
            val py = i / gridW
            val absX = offsetX + px
            val absY = offsetY + py
            if (absY == 0 || absY == fullH - 1 || py == 0 || py == gridH - 1) return null
            val atPageLeft = absX == 0
            val atPageRight = absX == fullW - 1
            if ((atPageLeft && openEdge != LEFT_EDGE) || (atPageRight && openEdge != RIGHT_EDGE)) return null
            if ((!atPageLeft && px == 0) || (!atPageRight && px == gridW - 1)) return null

            if (px < x0) x0 = px
            if (px > x1) x1 = px
            if (py < y0) y0 = py
            if (py > y1) y1 = py

            if (px > 0) {
                val n = i - 1
                if (!inside[n] && (luma[n].toInt() and 0xFF) >= paper && (floodMask == null || floodMask[n])) {
                    if (tail >= maxArea) return null
                    inside[n] = true
                    queue[tail++] = n
                }
            }
            if (px < gridW - 1) {
                val n = i + 1
                if (!inside[n] && (luma[n].toInt() and 0xFF) >= paper && (floodMask == null || floodMask[n])) {
                    if (tail >= maxArea) return null
                    inside[n] = true
                    queue[tail++] = n
                }
            }
            if (py > 0) {
                val n = i - gridW
                if (!inside[n] && (luma[n].toInt() and 0xFF) >= paper && (floodMask == null || floodMask[n])) {
                    if (tail >= maxArea) return null
                    inside[n] = true
                    queue[tail++] = n
                }
            }
            if (py < gridH - 1) {
                val n = i + gridW
                if (!inside[n] && (luma[n].toInt() and 0xFF) >= paper && (floodMask == null || floodMask[n])) {
                    if (tail >= maxArea) return null
                    inside[n] = true
                    queue[tail++] = n
                }
            }
        }
        var paperArea = tail
        val bw = x1 - x0 + 1
        val bh = y1 - y0 + 1
        if (bw < 0.03f * fullW || bh < 0.02f * fullH || paperArea < 200) return null

        val outW = bw + 2 * PAD
        val outH = bh + 2 * PAD
        val ox = x0 - PAD
        val oy = y0 - PAD
        val shape = BooleanArray(outW * outH)
        for (sy in 0 until outH) {
            val my = oy + sy
            if (my !in 0 until gridH) continue
            val srcRow = my * gridW
            val dstRow = sy * outW
            for (sx in 0 until outW) {
                val mx = ox + sx
                if (mx in 0 until gridW && inside[srcRow + mx]) {
                    shape[dstRow + sx] = true
                }
            }
        }

        // In gap-bridge mode, recover any 1px dilated hull pixels meeting the paper luma threshold.
        if (floodMask != null) {
            val dilated1 = morphPass(shape, outW, outH, 1, dilate = true)
            paperArea = 0
            for (sy in 0 until outH) {
                val my = oy + sy
                val srcRow = my * gridW
                val dstRow = sy * outW
                for (sx in 0 until outW) {
                    val idx = dstRow + sx
                    val mx = ox + sx
                    if (!shape[idx] && dilated1[idx] && mx in 0 until gridW && my in 0 until gridH &&
                        (luma[srcRow + mx].toInt() and 0xFF) >= paper
                    ) {
                        shape[idx] = true
                    }
                    if (shape[idx]) paperArea++
                }
            }
        }

        val outside = outsideOf(shape, outW, outH)
        var filledArea = 0
        for (i in shape.indices) if (!outside[i]) filledArea++

        if (filledArea < MIN_FILL * bw * bh || filledArea > maxArea) return null
        val ink = (filledArea - paperArea).toFloat() / filledArea
        if (ink < MIN_INK || ink > MAX_INK) return null
        if (largestMark(shape, outside, outW, outH) > MAX_MARK * filledArea) return null
        if (strict && !lettered(shape, outside, outW, outH)) return null

        val solid = BooleanArray(outW * outH) { !outside[it] }
        val closed = morphPass(morphPass(solid, outW, outH, CLOSE, dilate = true), outW, outH, CLOSE, dilate = false)
        val closedOutside = outsideOf(closed, outW, outH)

        var closedArea = 0
        var edges = 0
        for (sy in 0 until outH) {
            val row = sy * outW
            for (sx in 0 until outW) {
                val i = row + sx
                val outFlag = closedOutside[i]
                if (!outFlag) closedArea++
                if (sx > 0 && outFlag != closedOutside[i - 1]) edges++
                if (sy > 0 && outFlag != closedOutside[i - outW]) edges++
            }
        }
        val compactness = 64f * closedArea / (Math.PI.toFloat() * edges * edges)
        if (compactness < minCompactness) return null

        val grown = morphPass(BooleanArray(outW * outH) { !closedOutside[it] }, outW, outH, OUTLINE, dilate = true)
        val mask = ByteArray(outW * outH) { if (grown[it]) 0xFF.toByte() else 0 }
        return DetectedBubble(
            x0 = offsetX + ox,
            y0 = offsetY + oy,
            width = outW,
            height = outH,
            mask = soften(mask, outW, outH),
        )
    }

    private fun outsideOf(shape: BooleanArray, w: Int, h: Int): BooleanArray {
        val outside = BooleanArray(w * h)
        val queue = IntArray(w * h)
        var head = 0
        var tail = 0
        for (x in 0 until w) {
            if (!shape[x] && !outside[x]) {
                outside[x] = true
                queue[tail++] = x
            }
            val bottom = (h - 1) * w + x
            if (!shape[bottom] && !outside[bottom]) {
                outside[bottom] = true
                queue[tail++] = bottom
            }
        }
        for (y in 0 until h) {
            val left = y * w
            if (!shape[left] && !outside[left]) {
                outside[left] = true
                queue[tail++] = left
            }
            val right = left + w - 1
            if (!shape[right] && !outside[right]) {
                outside[right] = true
                queue[tail++] = right
            }
        }
        while (head < tail) {
            val i = queue[head++]
            val x = i % w
            val y = i / w
            if (x > 0) {
                val n = i - 1
                if (!shape[n] && !outside[n]) {
                    outside[n] = true
                    queue[tail++] = n
                }
            }
            if (x < w - 1) {
                val n = i + 1
                if (!shape[n] && !outside[n]) {
                    outside[n] = true
                    queue[tail++] = n
                }
            }
            if (y > 0) {
                val n = i - w
                if (!shape[n] && !outside[n]) {
                    outside[n] = true
                    queue[tail++] = n
                }
            }
            if (y < h - 1) {
                val n = i + w
                if (!shape[n] && !outside[n]) {
                    outside[n] = true
                    queue[tail++] = n
                }
            }
        }
        return outside
    }

    /**
     * Separable O(1)-window horizontal + vertical morphological pass (square of radius [r]).
     * Semantically identical to the reference two-pass window check, with zero inner loop allocations.
     */
    private fun morphPass(shape: BooleanArray, w: Int, h: Int, r: Int, dilate: Boolean): BooleanArray {
        val horiz = BooleanArray(w * h)
        val vert = BooleanArray(w * h)
        val diameter = 2 * r + 1

        if (dilate) {
            for (y in 0 until h) {
                val row = y * w
                var count = 0
                for (dx in 0 until min(r + 1, w)) {
                    if (shape[row + dx]) count++
                }
                for (x in 0 until w) {
                    horiz[row + x] = count > 0
                    val addX = x + r + 1
                    val remX = x - r
                    if (addX < w && shape[row + addX]) count++
                    if (remX >= 0 && shape[row + remX]) count--
                }
            }
            for (x in 0 until w) {
                var count = 0
                for (dy in 0 until min(r + 1, h)) {
                    if (horiz[dy * w + x]) count++
                }
                for (y in 0 until h) {
                    vert[y * w + x] = count > 0
                    val addY = y + r + 1
                    val remY = y - r
                    if (addY < h && horiz[addY * w + x]) count++
                    if (remY >= 0 && horiz[remY * w + x]) count--
                }
            }
        } else {
            for (y in 0 until h) {
                val row = y * w
                var trueCount = 0
                for (dx in 0 until min(r + 1, w)) {
                    if (shape[row + dx]) trueCount++
                }
                for (x in 0 until w) {
                    // Out-of-bounds pixels count as false for erosion.
                    horiz[row + x] = trueCount == diameter
                    val addX = x + r + 1
                    val remX = x - r
                    if (addX < w && shape[row + addX]) trueCount++
                    if (remX >= 0 && shape[row + remX]) trueCount--
                }
            }
            for (x in 0 until w) {
                var trueCount = 0
                for (dy in 0 until min(r + 1, h)) {
                    if (horiz[dy * w + x]) trueCount++
                }
                for (y in 0 until h) {
                    vert[y * w + x] = trueCount == diameter
                    val addY = y + r + 1
                    val remY = y - r
                    if (addY < h && horiz[addY * w + x]) trueCount++
                    if (remY >= 0 && horiz[remY * w + x]) trueCount--
                }
            }
        }
        return vert
    }

    private fun soften(mask: ByteArray, w: Int, h: Int): ByteArray {
        val radius = 2
        val invWindow = 1f / (2 * radius + 1)
        var src = FloatArray(mask.size) { (mask[it].toInt() and 0xFF) / 255f }
        var tmp = FloatArray(mask.size)
        var dst = FloatArray(mask.size)
        repeat(2) {
            for (y in 0 until h) {
                val row = y * w
                for (x in 0 until w) {
                    var sum = 0f
                    for (d in -radius..radius) sum += src[row + (x + d).coerceIn(0, w - 1)]
                    tmp[row + x] = sum * invWindow
                }
            }
            for (y in 0 until h) {
                val row = y * w
                for (x in 0 until w) {
                    var sum = 0f
                    for (d in -radius..radius) sum += tmp[(y + d).coerceIn(0, h - 1) * w + x]
                    dst[row + x] = sum * invWindow
                }
            }
            val swap = src
            src = dst
            dst = swap
        }
        return ByteArray(src.size) { (src[it] * 255f + 0.5f).toInt().coerceIn(0, 255).toByte() }
    }

    private fun lettered(paper: BooleanArray, outside: BooleanArray, w: Int, h: Int): Boolean {
        val n = w * h
        val seen = BooleanArray(n)
        val queue = IntArray(n)
        val heights = ArrayList<Int>()
        val centers = ArrayList<Float>()
        for (start in 0 until n) {
            if (paper[start] || outside[start] || seen[start]) continue
            var head = 0
            var tail = 0
            seen[start] = true
            queue[tail++] = start
            var y0 = h
            var y1 = -1
            while (head < tail) {
                val i = queue[head++]
                val x = i % w
                val y = i / w
                if (y < y0) y0 = y
                if (y > y1) y1 = y
                if (x > 0) {
                    val left = i - 1
                    if (!paper[left] && !outside[left] && !seen[left]) {
                        seen[left] = true
                        queue[tail++] = left
                    }
                }
                if (x < w - 1) {
                    val right = i + 1
                    if (!paper[right] && !outside[right] && !seen[right]) {
                        seen[right] = true
                        queue[tail++] = right
                    }
                }
                if (y > 0) {
                    val up = i - w
                    if (!paper[up] && !outside[up] && !seen[up]) {
                        seen[up] = true
                        queue[tail++] = up
                    }
                }
                if (y < h - 1) {
                    val down = i + w
                    if (!paper[down] && !outside[down] && !seen[down]) {
                        seen[down] = true
                        queue[tail++] = down
                    }
                }
            }
            if (tail < 3) continue
            heights += y1 - y0 + 1
            centers += (y0 + y1) * 0.5f
        }
        if (heights.size < MIN_LETTERS) return false
        val median = heights.sorted()[heights.size / 2].toFloat()
        val alike = heights.count { it >= 0.5f * median && it <= 1.7f * median }
        if (alike < LETTER_UNIFORMITY * heights.size) return false
        val order = centers.indices.sortedBy { centers[it] }
        var longestRow = 0
        var rowSum = 0f
        var rowCount = 0
        for (i in order) {
            if (rowCount > 0 && abs(centers[i] - rowSum / rowCount) > 0.6f * median) {
                longestRow = max(longestRow, rowCount)
                rowSum = 0f
                rowCount = 0
            }
            rowSum += centers[i]
            rowCount++
        }
        longestRow = max(longestRow, rowCount)
        return longestRow >= MIN_ROW
    }

    private fun largestMark(paper: BooleanArray, outside: BooleanArray, w: Int, h: Int): Int {
        val n = w * h
        val seen = BooleanArray(n)
        val queue = IntArray(n)
        var largest = 0
        for (start in 0 until n) {
            if (paper[start] || outside[start] || seen[start]) continue
            var head = 0
            var tail = 0
            seen[start] = true
            queue[tail++] = start
            while (head < tail) {
                val i = queue[head++]
                val x = i % w
                val y = i / w
                if (x > 0) {
                    val left = i - 1
                    if (!paper[left] && !outside[left] && !seen[left]) {
                        seen[left] = true
                        queue[tail++] = left
                    }
                }
                if (x < w - 1) {
                    val right = i + 1
                    if (!paper[right] && !outside[right] && !seen[right]) {
                        seen[right] = true
                        queue[tail++] = right
                    }
                }
                if (y > 0) {
                    val up = i - w
                    if (!paper[up] && !outside[up] && !seen[up]) {
                        seen[up] = true
                        queue[tail++] = up
                    }
                }
                if (y < h - 1) {
                    val down = i + w
                    if (!paper[down] && !outside[down] && !seen[down]) {
                        seen[down] = true
                        queue[tail++] = down
                    }
                }
            }
            if (tail > largest) largest = tail
        }
        return largest
    }
}
