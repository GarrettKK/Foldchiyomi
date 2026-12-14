package eu.kanade.tachiyomi.ui.reader.upscale

import eu.kanade.tachiyomi.ui.reader.viewer.webgpu.DevicePerformanceBudget
import eu.kanade.tachiyomi.ui.reader.viewer.webgpu.DevicePerformanceTier
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.Test

class JaNaiUpscalePolicyTest {

    private val flagship = DevicePerformanceBudget(
        tier = DevicePerformanceTier.FLAGSHIP,
        artCnnTileSize = 512,
        preloadAhead = 4,
        preloadBehind = 2,
        decodedCacheCap = 10,
        allowPageLevelNeuralBake = true,
    )

    private val constrainedTcl = DevicePerformanceBudget(
        tier = DevicePerformanceTier.CONSTRAINED,
        artCnnTileSize = 256,
        preloadAhead = 1,
        preloadBehind = 1,
        decodedCacheCap = 4,
        allowPageLevelNeuralBake = false,
    )

    @Test
    fun `detects grayscale vs color pages accurately`() {
        val grayPixels = IntArray(64 * 64) { (0xFF shl 24) or (180 shl 16) or (178 shl 8) or 175 }
        JaNaiUpscalePolicy.isGrayscaleArgb(grayPixels, 64, 64) shouldBe true

        val colorPixels = IntArray(64 * 64) { (0xFF shl 24) or (217 shl 16) or (58 shl 8) or 30 }
        JaNaiUpscalePolicy.isGrayscaleArgb(colorPixels, 64, 64) shouldBe false
    }

    @Test
    fun `selects MangaJaNai height variant for B&W and IllustrationJaNai V3 SPAN S denoise for color`() {
        JaNaiUpscalePolicy.selectModelVariant(1145, isGrayscale = true) shouldBe JaNaiModelVariant.MANGA_1200P
        JaNaiUpscalePolicy.selectModelVariant(1600, isGrayscale = true) shouldBe JaNaiModelVariant.MANGA_1600P
        JaNaiUpscalePolicy.selectModelVariant(1920, isGrayscale = true) shouldBe JaNaiModelVariant.MANGA_1920P
        JaNaiUpscalePolicy.selectModelVariant(1145, isGrayscale = false) shouldBe
            JaNaiModelVariant.ILLUSTRATION_V3_SPAN_S_DENOISE
    }

    @Test
    fun `784x1145 B&W manga page upscales on both flagship and 6 GB constrained tablet`() {
        val tclDecision = JaNaiUpscalePolicy.evaluatePage(784, 1145, isGrayscale = true, budget = constrainedTcl)
            .shouldBeInstanceOf<JaNaiUpscaleDecision.Upscale>()
        tclDecision.variant shouldBe JaNaiModelVariant.MANGA_1200P
        tclDecision.tileSize shouldBe 256

        val flagshipDecision = JaNaiUpscalePolicy.evaluatePage(784, 1145, isGrayscale = true, budget = flagship)
            .shouldBeInstanceOf<JaNaiUpscaleDecision.Upscale>()
        flagshipDecision.tileSize shouldBe 512
    }

    @Test
    fun `conditional cutoff skips near-print 1988x3057 color comic and 1200px wide pages`() {
        val comic = JaNaiUpscalePolicy.evaluatePage(1988, 3057, isGrayscale = false, budget = flagship)
            .shouldBeInstanceOf<JaNaiUpscaleDecision.Skip>()
        comic.reason shouldBe JaNaiSkipReason.ALREADY_HIGH_RES

        val borderWidth = JaNaiUpscalePolicy.evaluatePage(1200, 1800, isGrayscale = true, budget = flagship)
            .shouldBeInstanceOf<JaNaiUpscaleDecision.Skip>()
        borderWidth.reason shouldBe JaNaiSkipReason.ALREADY_HIGH_RES
    }

    @Test
    fun `tile count grows quadratically with resolution`() {
        val smallTiles = JaNaiUpscalePolicy.estimateTileCount(784, 1145, tileSize = 256)
        val hugeTiles = JaNaiUpscalePolicy.estimateTileCount(1988, 3057, tileSize = 256)
        (hugeTiles > smallTiles * 5) shouldBe true
    }

    @Test
    fun `color SPAN S model steps up to 512px adaptive tiles on constrained 6 GB budget while staying under peak RAM ceiling`() {
        val decision = JaNaiUpscalePolicy.evaluatePage(784, 1145, isGrayscale = false, budget = constrainedTcl)
            .shouldBeInstanceOf<JaNaiUpscaleDecision.Upscale>()
        decision.variant shouldBe JaNaiModelVariant.ILLUSTRATION_V3_SPAN_S_DENOISE
        decision.tileSize shouldBe 512
        decision.tileCount shouldBe 6
        (decision.estimatedPeakRamMiB <= JaNaiUpscalePolicy.CONSTRAINED_ADAPTIVE_PEAK_RAM_MIB) shouldBe true
        decision.overlapPx shouldBe JaNaiUpscalePolicy.TILE_OVERLAP_PX
        JaNaiModelVariant.ILLUSTRATION_V3_SPAN_S_DENOISE.isColorModel shouldBe true
        JaNaiModelVariant.ILLUSTRATION_V3_SPAN_S_DENOISE.approxWeightsMiB shouldBe 1

        // Matches Colab benchmark finding: 392x572 SPAN_S drops from 6 tiles (256px) to 2 tiles (512px)
        val colabSample = JaNaiUpscalePolicy.evaluatePage(392, 572, isGrayscale = false, budget = constrainedTcl)
            .shouldBeInstanceOf<JaNaiUpscaleDecision.Upscale>()
        colabSample.tileSize shouldBe 512
        colabSample.tileCount shouldBe 2

        // Small page below ceiling clamps to a single overlap-aware aligned tile
        val smallPage = JaNaiUpscalePolicy.evaluatePage(300, 400, isGrayscale = false, budget = flagship)
            .shouldBeInstanceOf<JaNaiUpscaleDecision.Upscale>()
        smallPage.tileSize shouldBe 432
        smallPage.tileCount shouldBe 1
    }

    @Test
    fun `B&W height cutoffs select exact MangaJaNai variant at boundaries 1400 1401 1760 1761`() {
        JaNaiUpscalePolicy.selectModelVariant(1400, isGrayscale = true) shouldBe JaNaiModelVariant.MANGA_1200P
        JaNaiUpscalePolicy.selectModelVariant(1401, isGrayscale = true) shouldBe JaNaiModelVariant.MANGA_1600P
        JaNaiUpscalePolicy.selectModelVariant(1760, isGrayscale = true) shouldBe JaNaiModelVariant.MANGA_1600P
        JaNaiUpscalePolicy.selectModelVariant(1761, isGrayscale = true) shouldBe JaNaiModelVariant.MANGA_1920P
    }

    @Test
    fun `pixel and width cutoff boundaries enforce under 1200px width and under 1_850_000 pixels`() {
        JaNaiUpscalePolicy.evaluatePage(1199, 1542, isGrayscale = true, budget = flagship)
            .shouldBeInstanceOf<JaNaiUpscaleDecision.Upscale>()

        val atPixelLimit = JaNaiUpscalePolicy.evaluatePage(1199, 1543, isGrayscale = true, budget = flagship)
            .shouldBeInstanceOf<JaNaiUpscaleDecision.Skip>()
        atPixelLimit.reason shouldBe JaNaiSkipReason.ALREADY_HIGH_RES

        val atWidthLimit = JaNaiUpscalePolicy.evaluatePage(1200, 1000, isGrayscale = true, budget = flagship)
            .shouldBeInstanceOf<JaNaiUpscaleDecision.Skip>()
        atWidthLimit.reason shouldBe JaNaiSkipReason.ALREADY_HIGH_RES
    }

    @Test
    fun `invalid dimensions skip cleanly`() {
        val zeroWidth = JaNaiUpscalePolicy.evaluatePage(0, 1000, isGrayscale = true, budget = flagship)
            .shouldBeInstanceOf<JaNaiUpscaleDecision.Skip>()
        zeroWidth.reason shouldBe JaNaiSkipReason.INVALID_DIMENSIONS

        val negativeHeight = JaNaiUpscalePolicy.evaluatePage(800, -1, isGrayscale = false, budget = flagship)
            .shouldBeInstanceOf<JaNaiUpscaleDecision.Skip>()
        negativeHeight.reason shouldBe JaNaiSkipReason.INVALID_DIMENSIONS
    }

    @Test
    fun `grayscale chroma tolerance respects 14 threshold and 1_5 percent ratio`() {
        val atTolerance = IntArray(32 * 32) { (0xFF shl 24) or (128 shl 16) or (142 shl 8) or 128 }
        JaNaiUpscalePolicy.isGrayscaleArgb(atTolerance, 32, 32, sampleStride = 1) shouldBe true

        val aboveTolerance = IntArray(32 * 32) { (0xFF shl 24) or (128 shl 16) or (143 shl 8) or 128 }
        JaNaiUpscalePolicy.isGrayscaleArgb(aboveTolerance, 32, 32, sampleStride = 1) shouldBe false

        // 100 sampled pixels: 1 colorful pixel (1.0% <= 1.5%) stays grayscale; 2 colorful pixels (2.0% > 1.5%) is color
        val gray = (0xFF shl 24) or (128 shl 16) or (128 shl 8) or 128
        val red = (0xFF shl 24) or (200 shl 16) or (50 shl 8) or 50
        val onePercentColor = IntArray(100) { idx -> if (idx == 0) red else gray }
        JaNaiUpscalePolicy.isGrayscaleArgb(onePercentColor, 10, 10, sampleStride = 1) shouldBe true

        val twoPercentColor = IntArray(100) { idx -> if (idx < 2) red else gray }
        JaNaiUpscalePolicy.isGrayscaleArgb(twoPercentColor, 10, 10, sampleStride = 1) shouldBe false
    }
}
