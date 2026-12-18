package eu.kanade.tachiyomi.ui.reader.viewer.webgpu

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DevicePerformanceProfileTest {

    @Test
    fun `late hardware GPU refines future sessions without changing the original budget`() {
        val cache = DevicePerformanceProfile.AssessmentCache(
            DevicePerformanceProfile.DetectionInputs("unknown", "future-board", 15_360L),
        )

        val firstReader = cache.current(null).budget
        assertEquals(DevicePerformanceTier.BALANCED, firstReader.tier)
        assertEquals(firstReader, cache.current("  ").budget)
        assertEquals(null, cache.current(null).inputs.gpuRenderer)

        val nextReader = cache.current("Adreno (TM) 829")
        assertEquals("Adreno (TM) 829", nextReader.inputs.gpuRenderer)
        assertEquals(DevicePerformanceTier.FLAGSHIP, nextReader.budget.tier)
        assertEquals(512, nextReader.budget.artCnnTileSize)
        assertEquals(DevicePerformanceTier.BALANCED, firstReader.tier)
        assertEquals(384, firstReader.artCnnTileSize)
        assertEquals(nextReader, cache.current(null))
    }

    @Test
    fun `weak chip evidence still wins over a late flagship adapter`() {
        val cache = DevicePerformanceProfile.AssessmentCache(
            DevicePerformanceProfile.DetectionInputs("SM4450", "ravelin", 16_384L),
        )
        val refined = cache.current("Adreno (TM) 829").budget
        assertEquals(DevicePerformanceTier.CONSTRAINED, refined.tier)
        assertEquals(384, refined.artCnnTileSize)
    }

    @Test
    fun `weak GPU downgrades future sessions even when the SoC is flagged as flagship`() {
        val cache = DevicePerformanceProfile.AssessmentCache(
            DevicePerformanceProfile.DetectionInputs("SM8845", "blanc", 15_195L),
        )
        val firstReader = cache.current(null).budget
        assertEquals(DevicePerformanceTier.FLAGSHIP, firstReader.tier)
        val refined = cache.current("Mali-G57").budget
        assertEquals(DevicePerformanceTier.CONSTRAINED, refined.tier)
        assertEquals(256, refined.artCnnTileSize)
        assertEquals(512, firstReader.artCnnTileSize)
    }

    @Test
    fun `late flagship GPU cannot bypass the low RAM ceiling`() {
        val cache = DevicePerformanceProfile.AssessmentCache(
            DevicePerformanceProfile.DetectionInputs("unknown", "unknown", 6_144L),
        )
        val refined = cache.current("Adreno (TM) 829").budget
        assertEquals(DevicePerformanceTier.CONSTRAINED, refined.tier)
        assertEquals(256, refined.artCnnTileSize)
    }

    @Test
    fun `razr fold 16gb adreno 829 resolves to flagship budget`() {
        val budget = DevicePerformanceProfile.resolve(
            totalRamMiB = 15_360L,
            gpuRenderer = "Adreno (TM) 829",
        )
        assertEquals(DevicePerformanceTier.FLAGSHIP, budget.tier)
        assertEquals(512, budget.artCnnTileSize)
        assertEquals(3, budget.preloadAhead)
        assertEquals(9, budget.decodedCacheCap)
        assertTrue(budget.allowPageLevelNeuralBake)
    }

    @Test
    fun `razr fold 16gb snapdragon 8 gen 5 sm8850 soc resolves to flagship without gpu string`() {
        val budget = DevicePerformanceProfile.resolve(
            totalRamMiB = 15_360L,
            socModel = "SM8850",
        )
        assertEquals(DevicePerformanceTier.FLAGSHIP, budget.tier)
        assertEquals(512, budget.artCnnTileSize)
        assertEquals(3, budget.preloadAhead)
        assertEquals(9, budget.decodedCacheCap)
        assertTrue(budget.allowPageLevelNeuralBake)
    }

    @Test
    fun `razr fold diagnostics inputs sm8845 and blanc board with 15195 mib resolve to flagship budget`() {
        // Exact inputs from the Razr Fold 2026 Local Diagnostics paste (Dec 17, 2026):
        // SoC model SM8845, hardware/board "QTI qcom blanc", 15195 MiB RAM.
        val budget = DevicePerformanceProfile.resolve(
            totalRamMiB = 15_195L,
            socModel = "SM8845",
            hardware = "QTI qcom blanc",
        )
        assertEquals(DevicePerformanceTier.FLAGSHIP, budget.tier)
        assertEquals(512, budget.artCnnTileSize)
        assertEquals(3, budget.preloadAhead)
        assertEquals(9, budget.decodedCacheCap)
        assertTrue(budget.allowPageLevelNeuralBake)
    }

    @Test
    fun `snapdragon 8 gen 5 sm8845 soc alone with 16gb resolves to flagship budget`() {
        val budget = DevicePerformanceProfile.resolve(
            totalRamMiB = 15_360L,
            socModel = "SM8845",
        )
        assertEquals(DevicePerformanceTier.FLAGSHIP, budget.tier)
        assertEquals(512, budget.artCnnTileSize)
        assertEquals(3, budget.preloadAhead)
        assertEquals(9, budget.decodedCacheCap)
        assertTrue(budget.allowPageLevelNeuralBake)
    }

    @Test
    fun `razr fold board codename blanc alone with 16gb resolves to flagship budget`() {
        val budget = DevicePerformanceProfile.resolve(
            totalRamMiB = 15_360L,
            hardware = "blanc",
        )
        assertEquals(DevicePerformanceTier.FLAGSHIP, budget.tier)
        assertEquals(512, budget.artCnnTileSize)
        assertEquals(3, budget.preloadAhead)
        assertEquals(9, budget.decodedCacheCap)
        assertTrue(budget.allowPageLevelNeuralBake)
    }

    @Test
    fun `razr fold board codename canoe with 16gb resolves to flagship budget`() {
        val budget = DevicePerformanceProfile.resolve(
            totalRamMiB = 15_360L,
            hardware = "canoe",
        )
        assertEquals(DevicePerformanceTier.FLAGSHIP, budget.tier)
        assertEquals(512, budget.artCnnTileSize)
        assertEquals(3, budget.preloadAhead)
        assertEquals(9, budget.decodedCacheCap)
        assertTrue(budget.allowPageLevelNeuralBake)
    }

    @Test
    fun `snapdragon 8 elite board codename sun with 12gb resolves to flagship budget`() {
        val budget = DevicePerformanceProfile.resolve(
            totalRamMiB = 12_288L,
            hardware = "sun",
        )
        assertEquals(DevicePerformanceTier.FLAGSHIP, budget.tier)
        assertEquals(512, budget.artCnnTileSize)
        assertEquals(3, budget.preloadAhead)
        assertEquals(9, budget.decodedCacheCap)
        assertTrue(budget.allowPageLevelNeuralBake)
    }

    @Test
    fun `unknown board codename with 16gb lands on balanced via the ram floor safety net`() {
        val budget = DevicePerformanceProfile.resolve(
            totalRamMiB = 16_384L,
            hardware = "somefutureboard",
        )
        assertEquals(DevicePerformanceTier.BALANCED, budget.tier)
        assertEquals(384, budget.artCnnTileSize)
        assertEquals(2, budget.preloadAhead)
        assertEquals(7, budget.decodedCacheCap)
        assertFalse(budget.allowPageLevelNeuralBake)
    }

    @Test
    fun `unknown hardware below the ram floor still falls back to constrained`() {
        val budget = DevicePerformanceProfile.resolve(
            totalRamMiB = 8_192L,
            hardware = "somefutureboard",
        )
        assertEquals(DevicePerformanceTier.CONSTRAINED, budget.tier)
        assertEquals(256, budget.artCnnTileSize)
    }

    @Test
    fun `weak chip detection beats the ram floor safety net`() {
        // The TCL tablet's Adreno 613 class must stay CONSTRAINED even if a
        // future SKU ships with flagship-class RAM (Bryan's Dec 17 rule).
        val budget = DevicePerformanceProfile.resolve(
            totalRamMiB = 16_384L,
            gpuRenderer = "Adreno (TM) 613",
        )
        assertEquals(DevicePerformanceTier.CONSTRAINED, budget.tier)
        assertEquals(384, budget.artCnnTileSize)
    }

    @Test
    fun `tcl tab a1 plus 6gb adreno 613 resolves to constrained 384 tile budget`() {
        val budget = DevicePerformanceProfile.resolve(
            totalRamMiB = 5_800L,
            gpuRenderer = "Adreno (TM) 613",
        )
        assertEquals(DevicePerformanceTier.CONSTRAINED, budget.tier)
        assertEquals(384, budget.artCnnTileSize)
        assertEquals(1, budget.preloadAhead)
        assertEquals(6, budget.decodedCacheCap)
        assertFalse(budget.allowPageLevelNeuralBake)
    }

    @Test
    fun `tcl tab a1 plus 6gb sm4450 soc resolves to constrained 384 tile budget`() {
        val budget = DevicePerformanceProfile.resolve(
            totalRamMiB = 5_800L,
            socModel = "SM4450",
        )
        assertEquals(DevicePerformanceTier.CONSTRAINED, budget.tier)
        assertEquals(384, budget.artCnnTileSize)
        assertEquals(1, budget.preloadAhead)
        assertEquals(6, budget.decodedCacheCap)
        assertFalse(budget.allowPageLevelNeuralBake)
    }

    @Test
    fun `tcl note a1 8gb mali-g57 resolves to constrained 256 tile budget`() {
        val budget = DevicePerformanceProfile.resolve(
            totalRamMiB = 7_800L,
            gpuRenderer = "Mali-G57 MC2",
        )
        assertEquals(DevicePerformanceTier.CONSTRAINED, budget.tier)
        assertEquals(256, budget.artCnnTileSize)
        assertEquals(1, budget.preloadAhead)
        assertEquals(6, budget.decodedCacheCap)
        assertFalse(budget.allowPageLevelNeuralBake)
    }

    @Test
    fun `tcl note a1 8gb helio g99 mt6789 and g100 mt8781 resolve to constrained 256 tile budget`() {
        val g99 = DevicePerformanceProfile.resolve(
            totalRamMiB = 7_800L,
            socModel = "MT6789",
        )
        val g100 = DevicePerformanceProfile.resolve(
            totalRamMiB = 7_800L,
            hardware = "mt8781",
        )
        assertEquals(DevicePerformanceTier.CONSTRAINED, g99.tier)
        assertEquals(256, g99.artCnnTileSize)
        assertEquals(DevicePerformanceTier.CONSTRAINED, g100.tier)
        assertEquals(256, g100.artCnnTileSize)
    }

    @Test
    fun `recognized mid-tier snapdragon 7+ gen 3 with 8gb resolves to balanced budget`() {
        val budget = DevicePerformanceProfile.resolve(
            totalRamMiB = 7_800L,
            socModel = "SM7675",
        )
        assertEquals(DevicePerformanceTier.BALANCED, budget.tier)
        assertEquals(384, budget.artCnnTileSize)
        assertEquals(2, budget.preloadAhead)
        assertEquals(7, budget.decodedCacheCap)
        assertFalse(budget.allowPageLevelNeuralBake)
    }

    @Test
    fun `unknown or unrecognized soc and gpu with flagship class ram land on balanced`() {
        val blank = DevicePerformanceProfile.resolve(
            totalRamMiB = 16_384L,
        )
        val unrecognized = DevicePerformanceProfile.resolve(
            totalRamMiB = 12_288L,
            gpuRenderer = "PowerVR Rogue BXE-4-32",
            socModel = "UNISOC_T999",
        )
        assertEquals(DevicePerformanceTier.BALANCED, blank.tier)
        assertEquals(384, blank.artCnnTileSize)
        assertEquals(2, blank.preloadAhead)
        assertEquals(7, blank.decodedCacheCap)
        assertFalse(blank.allowPageLevelNeuralBake)

        assertEquals(DevicePerformanceTier.BALANCED, unrecognized.tier)
        assertEquals(384, unrecognized.artCnnTileSize)
        assertEquals(2, unrecognized.preloadAhead)
        assertEquals(7, unrecognized.decodedCacheCap)
        assertFalse(unrecognized.allowPageLevelNeuralBake)
    }
}
