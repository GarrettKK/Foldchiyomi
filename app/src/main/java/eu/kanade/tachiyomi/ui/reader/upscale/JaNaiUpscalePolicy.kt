package eu.kanade.tachiyomi.ui.reader.upscale

import eu.kanade.tachiyomi.ui.reader.viewer.webgpu.DevicePerformanceBudget
import eu.kanade.tachiyomi.ui.reader.viewer.webgpu.DevicePerformanceTier
import kotlin.math.abs
import kotlin.math.ceil

enum class JaNaiModelVariant(
    val fileName: String,
    val isColorModel: Boolean,
    val approxWeightsMiB: Int,
) {
    MANGA_1200P("2x_MangaJaNai_1200p_V1_ESRGAN_70k_fp16.onnx", isColorModel = false, approxWeightsMiB = 34),
    MANGA_1600P("2x_MangaJaNai_1600p_V1_ESRGAN_90k_fp16.onnx", isColorModel = false, approxWeightsMiB = 34),
    MANGA_1920P("2x_MangaJaNai_1920p_V1_ESRGAN_70k_fp16.onnx", isColorModel = false, approxWeightsMiB = 34),
    ILLUSTRATION_V3_SPAN_S_DENOISE(
        fileName = "2x_IllustrationJaNai_V3denoise_SPAN_S_30k_fp16.onnx",
        isColorModel = true,
        approxWeightsMiB = 1,
    ),
    ILLUSTRATION_V3_SPAN_S_DETAIL(
        fileName = "2x_IllustrationJaNai_V3detail_SPAN_S_40k_fp16.onnx",
        isColorModel = true,
        approxWeightsMiB = 1,
    ),
}

enum class JaNaiSkipReason {
    INVALID_DIMENSIONS,
    ALREADY_HIGH_RES,
    EXCEEDS_RAM_BUDGET,
}

sealed interface JaNaiUpscaleDecision {
    data class Upscale(
        val variant: JaNaiModelVariant,
        val tileSize: Int,
        val overlapPx: Int,
        val tileCount: Int,
        val estimatedPeakRamMiB: Int,
    ) : JaNaiUpscaleDecision

    data class Skip(
        val reason: JaNaiSkipReason,
    ) : JaNaiUpscaleDecision
}

/**
 * Pure, deterministic routing and conditional-upscaling policy for the JaNai 2x spike.
 *
 * Conditional cutoff rationale (from Dec 8 comic & manga tests):
 * - Low/medium-res scans (< 1200px wide, < 1.85 MP, e.g. 784x1145 B&W manga) gain
 *   significant screentone/lettering clarity and produce manageable 2x outputs (~14 MB RGBA).
 * - Near-print pages (>= 1200px wide or >= 1.85 MP, e.g. 1988x3057 color comics) show minimal
 *   visual gain on 1600-2232px screens while multiplying tile count by ~6.7x and ballooning
 *   2x RGBA buffers to ~97 MB per page (unsafe on 6 GB TCL tablets with preload).
 */
object JaNaiUpscalePolicy {

    const val POLICY_VERSION = 1
    const val SCALE_FACTOR = 2
    const val TILE_OVERLAP_PX = 16
    const val MAX_SOURCE_WIDTH_PX = 1200
    const val MAX_SOURCE_PIXELS = 1_850_000L
    const val CONSTRAINED_MAX_OUTPUT_PIXELS = 8_000_000L // ~32 MiB RGBA per upscaled page
    const val GRAYSCALE_CHROMA_TOLERANCE = 14
    private const val BYTES_PER_MIB = 1024L * 1024L

    fun isGrayscaleArgb(
        pixels: IntArray,
        width: Int,
        height: Int,
        sampleStride: Int = 8,
    ): Boolean {
        if (width <= 0 || height <= 0 || pixels.size < width * height) return true
        val stride = sampleStride.coerceAtLeast(1)
        var sampled = 0
        var colorful = 0
        var y = 0
        while (y < height) {
            val rowOffset = y * width
            var x = 0
            while (x < width) {
                val argb = pixels[rowOffset + x]
                val r = (argb ushr 16) and 0xFF
                val g = (argb ushr 8) and 0xFF
                val b = argb and 0xFF
                val maxDelta = maxOf(abs(r - g), abs(g - b), abs(r - b))
                if (maxDelta > GRAYSCALE_CHROMA_TOLERANCE) {
                    colorful += 1
                }
                sampled += 1
                x += stride
            }
            y += stride
        }
        if (sampled == 0) return true
        // Treat page as color if more than 1.5% of sampled pixels carry real chroma
        return (colorful.toFloat() / sampled.toFloat()) <= 0.015f
    }

    fun selectModelVariant(
        height: Int,
        isGrayscale: Boolean,
    ): JaNaiModelVariant {
        if (!isGrayscale) return JaNaiModelVariant.ILLUSTRATION_V3_SPAN_S_DENOISE
        return when {
            height <= 1400 -> JaNaiModelVariant.MANGA_1200P
            height <= 1760 -> JaNaiModelVariant.MANGA_1600P
            else -> JaNaiModelVariant.MANGA_1920P
        }
    }

    fun estimateTileCount(
        width: Int,
        height: Int,
        tileSize: Int,
        overlapPx: Int = TILE_OVERLAP_PX,
    ): Int {
        val step = (tileSize - overlapPx * 2).coerceAtLeast(64)
        val cols = ceil(width.toDouble() / step.toDouble()).toInt().coerceAtLeast(1)
        val rows = ceil(height.toDouble() / step.toDouble()).toInt().coerceAtLeast(1)
        return cols * rows
    }

    fun estimatePeakRamMiB(
        width: Int,
        height: Int,
        tileSize: Int,
        variant: JaNaiModelVariant,
    ): Int {
        val srcRgba = width.toLong() * height.toLong() * 4L
        val dstRgba = (width.toLong() * SCALE_FACTOR) * (height.toLong() * SCALE_FACTOR) * 4L
        // One float32/fp16 tile tensor in + out + intermediate activations (~3x tile footprint)
        val tileWorkspace = tileSize.toLong() * tileSize.toLong() * 3L * 4L * 12L
        val runtimeOverheadMiB = variant.approxWeightsMiB * 2 + 48
        return ((srcRgba + dstRgba + tileWorkspace) / BYTES_PER_MIB).toInt() + runtimeOverheadMiB
    }

    const val LIGHTWEIGHT_MODEL_MAX_MIB = 4
    const val CONSTRAINED_ADAPTIVE_PEAK_RAM_MIB = 220

    /**
     * Selects a tile size tuned to both hardware RAM budget and model footprint:
     * - Heavy MangaJaNai (34 MiB) keeps the device's base ceiling (256 px on 6 GB constrained)
     *   to cap activation RAM cleanly.
     * - Lightweight SPAN_S color models (~832 KiB, 72 ops) benefit heavily from 512 px tiles
     *   (Colab T4: 175.2 ms @ 512 px vs 689.2 ms @ 256 px — 3.93x speedup from 3x fewer tiles)
     *   and stay well below 220 MiB peak RAM even on 6 GB tablets, so they step up when safe.
     * - Small pages below the ceiling are clamped to one multiple-of-16 tile to minimize padding.
     */
    fun selectAdaptiveTileSize(
        width: Int,
        height: Int,
        variant: JaNaiModelVariant,
        budget: DevicePerformanceBudget,
    ): Int {
        val baseTile = budget.artCnnTileSize.coerceIn(192, 512)
        val ceiling = if (!variant.isColorModel || variant.approxWeightsMiB > LIGHTWEIGHT_MODEL_MAX_MIB) {
            baseTile
        } else if (budget.tier != DevicePerformanceTier.CONSTRAINED) {
            512
        } else {
            when {
                estimatePeakRamMiB(width, height, 512, variant) <= CONSTRAINED_ADAPTIVE_PEAK_RAM_MIB -> 512
                estimatePeakRamMiB(width, height, 384, variant) <= CONSTRAINED_ADAPTIVE_PEAK_RAM_MIB -> 384
                else -> baseTile
            }
        }
        val maxSide = maxOf(width, height)
        val singleTileNeeded = maxSide + TILE_OVERLAP_PX * 2
        if (singleTileNeeded <= ceiling) {
            return (((singleTileNeeded + 15) / 16) * 16).coerceIn(192, ceiling)
        }
        return ceiling
    }

    fun evaluatePage(
        width: Int,
        height: Int,
        isGrayscale: Boolean,
        budget: DevicePerformanceBudget,
    ): JaNaiUpscaleDecision {
        if (width <= 0 || height <= 0) {
            return JaNaiUpscaleDecision.Skip(JaNaiSkipReason.INVALID_DIMENSIONS)
        }
        val pixels = width.toLong() * height.toLong()
        if (width >= MAX_SOURCE_WIDTH_PX || pixels >= MAX_SOURCE_PIXELS) {
            return JaNaiUpscaleDecision.Skip(JaNaiSkipReason.ALREADY_HIGH_RES)
        }
        val outputPixels = pixels * SCALE_FACTOR * SCALE_FACTOR
        if (budget.tier == DevicePerformanceTier.CONSTRAINED && outputPixels > CONSTRAINED_MAX_OUTPUT_PIXELS) {
            return JaNaiUpscaleDecision.Skip(JaNaiSkipReason.EXCEEDS_RAM_BUDGET)
        }
        val variant = selectModelVariant(height = height, isGrayscale = isGrayscale)
        val tileSize = selectAdaptiveTileSize(
            width = width,
            height = height,
            variant = variant,
            budget = budget,
        )
        val tiles = estimateTileCount(width, height, tileSize)
        val peakRamMiB = estimatePeakRamMiB(width, height, tileSize, variant)
        return JaNaiUpscaleDecision.Upscale(
            variant = variant,
            tileSize = tileSize,
            overlapPx = TILE_OVERLAP_PX,
            tileCount = tiles,
            estimatedPeakRamMiB = peakRamMiB,
        )
    }
}
