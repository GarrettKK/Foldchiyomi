package eu.kanade.tachiyomi.ui.reader.viewer.webgpu

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import ca.mpreg.webgpuviewer.renderer.WebGpuAdapterIdentity

/**
 * Hardware-aware performance budgets so InkCurl delivers full-power 120 Hz rendering on
 * flagship foldables (Motorola Razr Fold, Snapdragon 8 Gen 5, 16 GB RAM) while protecting
 * memory and frame pacing on 6 GB / lower-GPU TCL NXTPAPER tablets (Adreno 613 / SM4450,
 * Mali-G57 / Helio G99 / G100).
 *
 * Starts with Android SoC, board and RAM; collects adapter identity only after WebGPU
 * initializes normally. Reader sessions take one snapshot, so late GPU detection can
 * refine the next session without changing the current reader's hardware budget.
 */
enum class DevicePerformanceTier {
    FLAGSHIP,
    BALANCED,
    CONSTRAINED,
}

data class DevicePerformanceBudget(
    val tier: DevicePerformanceTier,
    val artCnnTileSize: Int,
    val preloadAhead: Int,
    val preloadBehind: Int,
    val decodedCacheCap: Int,
    val allowPageLevelNeuralBake: Boolean,
)

object DevicePerformanceProfile {
    private const val FLAGSHIP_RAM_MIB = 10_240L // >= 10 GB
    private const val CONSTRAINED_RAM_MIB = 6_656L // <= 6.5 GB (6 GB SKUs report ~5.5-6.0 GB)
    private const val BYTES_PER_MIB = 1024L * 1024L

    private val MALI_G57_CHIPS = setOf(
        "mt6789", // MediaTek Helio G99
        "mt8781", // MediaTek Helio G99 / G100 tablet variant (TCL Note A1)
    )

    private val ADRENO_613_CHIPS = setOf(
        "sm4450", // Qualcomm Snapdragon 4 Gen 2 (TCL Tab A1 Plus)
        "ravelin",
    )

    private val FLAGSHIP_CHIPS = setOf(
        "sm8850", // Snapdragon 8 Elite Gen 5
        "sm8845", // Snapdragon 8 Gen 5 (Motorola Razr Fold 2026)
        "sm8750", // Snapdragon 8 Elite
        "sm8735", // Snapdragon 8s Gen 4
        "sm8650", // Snapdragon 8 Gen 3
        "sm8635", // Snapdragon 8s Gen 3
        "sm8550", // Snapdragon 8 Gen 2
        "sm8475", // Snapdragon 8+ Gen 1
        "sm8450", // Snapdragon 8 Gen 1
        "mt6991", // Dimensity 9400
        "mt6989", // Dimensity 9300
        "mt6985", // Dimensity 9200
        "mt6983", // Dimensity 9000
        "zuma", // Tensor G3
        "laguna", // Tensor G5
        "s5e9945", // Exynos 2400
        "s5e9955", // Exynos 2500
    )

    /**
     * Qualcomm board-platform codenames for the flagship chips in [FLAGSHIP_CHIPS].
     * Many devices report the platform codename in Build.BOARD instead of the
     * SMxxxx part number (e.g. a Snapdragon 8 Gen 5 device reports "canoe",
     * not "sm8850"), so the part-number list alone misses them.
     */
    private val FLAGSHIP_PLATFORM_CODENAMES = setOf(
        "canoe", // SM8850 (Snapdragon 8 Elite Gen 5)
        "blanc", // SM8845 (Snapdragon 8 Gen 5, as reported by the Razr Fold 2026)
        "sun", // SM8750 (Snapdragon 8 Elite)
        "pineapple", // SM8650 (Snapdragon 8 Gen 3)
        "kalama", // SM8550 (Snapdragon 8 Gen 2)
        "taro", // SM8450 / SM8475 (Snapdragon 8 Gen 1 / 8+ Gen 1)
    )

    private val BALANCED_CHIPS = setOf(
        "sm7750",
        "sm7675", // Snapdragon 7+ Gen 3
        "sm7635", // Snapdragon 7s Gen 3
        "sm7550", // Snapdragon 7 Gen 3
        "sm7475", // Snapdragon 7+ Gen 2
        "sm7450", // Snapdragon 7 Gen 1
        "mt6897", // Dimensity 8300
        "mt6896", // Dimensity 8200
        "mt6895", // Dimensity 8100
        "gs201", // Tensor G2
        "gs101", // Tensor G1
    )

    private val FLAGSHIP_ADRENO_REGEX = Regex("""adreno\D*(7[345]\d|8\d{2})\b""")
    private val BALANCED_ADRENO_REGEX = Regex("""adreno\D*(64\d|65\d|66\d|71\d|72\d)\b""")
    private val BALANCED_MALI_REGEX = Regex("""mali-g(68|77|78|615|710|715)\b""")

    @Volatile
    private var assessmentCache: AssessmentCache? = null

    /** Raw inputs [resolve] matched on, exposed so diagnostics can show exactly what detection saw. */
    data class DetectionInputs(
        val socModel: String,
        val hardware: String,
        val totalRamMiB: Long,
        val gpuRenderer: String? = null,
    )

    internal data class Assessment(val inputs: DetectionInputs, val budget: DevicePerformanceBudget)

    internal class AssessmentCache(private val baseline: DetectionInputs) {
        private var last: Assessment? = null

        @Synchronized
        fun current(gpuRenderer: String?): Assessment {
            val renderer = gpuRenderer?.trim()?.takeIf { it.isNotEmpty() }
            // A reader racing the adapter publication can still pass null; never
            // let that stale provisional read replace a refined assessment.
            last?.takeIf { renderer == null || it.inputs.gpuRenderer == renderer }?.let { return it }
            val inputs = baseline.copy(gpuRenderer = renderer)
            return Assessment(
                inputs = inputs,
                budget = resolve(
                    totalRamMiB = inputs.totalRamMiB,
                    gpuRenderer = renderer.orEmpty(),
                    socModel = inputs.socModel,
                    hardware = inputs.hardware,
                ),
            ).also { last = it }
        }
    }

    internal fun assessment(context: Context): Assessment {
        val cache = assessmentCache ?: synchronized(this) {
            assessmentCache ?: AssessmentCache(readInputs(context)).also { assessmentCache = it }
        }
        return cache.current(WebGpuAdapterIdentity.renderer.value)
    }

    fun fromContext(context: Context): DevicePerformanceBudget = assessment(context).budget

    private fun readInputs(context: Context): DetectionInputs {
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        activityManager?.getMemoryInfo(memInfo)
        val totalRamMiB = if (memInfo.totalMem > 0L) memInfo.totalMem / BYTES_PER_MIB else 0L
        val socModel = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Build.SOC_MODEL.takeUnless { it.equals(Build.UNKNOWN, ignoreCase = true) }.orEmpty()
        } else {
            ""
        }
        val socManufacturer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Build.SOC_MANUFACTURER.takeUnless { it.equals(Build.UNKNOWN, ignoreCase = true) }.orEmpty()
        } else {
            ""
        }
        val hardware = sequenceOf(socManufacturer, Build.HARDWARE, Build.BOARD)
            .filter { !it.isNullOrBlank() && !it.equals(Build.UNKNOWN, ignoreCase = true) }
            .joinToString(" ")

        return DetectionInputs(
            socModel = socModel,
            hardware = hardware,
            totalRamMiB = totalRamMiB,
        )
    }

    fun resolve(
        totalRamMiB: Long,
        gpuRenderer: String = "",
        socModel: String = "",
        hardware: String = "",
    ): DevicePerformanceBudget {
        val gpu = gpuRenderer.trim().lowercase()
        val chipText = "$socModel $hardware".trim().lowercase()
        val chipTokens = chipText.split(Regex("""[^a-z0-9+]+""")).filter { it.isNotEmpty() }.toSet()

        val isMaliG57 = gpu.contains("mali-g57") ||
            gpu.contains("mali g57") ||
            chipText.contains("helio g99") ||
            chipText.contains("helio g100") ||
            chipTokens.any { it in MALI_G57_CHIPS }

        val isAdreno613 = (gpu.contains("adreno") && gpu.contains("613")) ||
            chipText.contains("snapdragon 4 gen 2") ||
            chipTokens.any { it in ADRENO_613_CHIPS }

        if (isMaliG57) {
            return constrainedBudget(artCnnTileSize = 256)
        }
        if (isAdreno613) {
            return constrainedBudget(artCnnTileSize = 384)
        }
        if (totalRamMiB <= CONSTRAINED_RAM_MIB) {
            return constrainedBudget(artCnnTileSize = 256)
        }

        val isFlagshipChipOrGpu = chipTokens.any { it in FLAGSHIP_CHIPS } ||
            chipTokens.any { it in FLAGSHIP_PLATFORM_CODENAMES } ||
            chipText.contains("snapdragon 8") ||
            chipText.contains("tensor g3") ||
            chipText.contains("tensor g4") ||
            chipText.contains("tensor g5") ||
            FLAGSHIP_ADRENO_REGEX.containsMatchIn(gpu) ||
            gpu.contains("immortalis-g7") ||
            gpu.contains("immortalis-g9")

        if (isFlagshipChipOrGpu) {
            return if (totalRamMiB >= FLAGSHIP_RAM_MIB) {
                DevicePerformanceBudget(
                    tier = DevicePerformanceTier.FLAGSHIP,
                    artCnnTileSize = 512,
                    preloadAhead = 3,
                    preloadBehind = 2,
                    decodedCacheCap = 9,
                    allowPageLevelNeuralBake = true,
                )
            } else {
                balancedBudget()
            }
        }

        val isBalancedChipOrGpu = chipTokens.any { it in BALANCED_CHIPS } ||
            chipText.contains("snapdragon 7") ||
            BALANCED_ADRENO_REGEX.containsMatchIn(gpu) ||
            BALANCED_MALI_REGEX.containsMatchIn(gpu)

        if (isBalancedChipOrGpu) {
            return balancedBudget()
        }

        // RAM-floor safety net (Bryan + Gemini, Dec 17, 2026): an unrecognized
        // device carrying flagship-class RAM is far more likely next year's
        // flagship than a budget part, so it lands on BALANCED instead of the
        // floor — the SM8845 sat in CONSTRAINED for exactly this reason until
        // it was allow-listed. The net sits BELOW every explicit detection:
        // the weak-chip checks (Mali G57, Adreno 613) and the low-RAM check
        // above run first and always win, so known budget hardware (e.g. the
        // TCL tablet) keeps its CONSTRAINED budget no matter its RAM.
        return if (totalRamMiB >= FLAGSHIP_RAM_MIB) {
            balancedBudget()
        } else {
            constrainedBudget(artCnnTileSize = 256)
        }
    }

    private fun balancedBudget() = DevicePerformanceBudget(
        tier = DevicePerformanceTier.BALANCED,
        artCnnTileSize = 384,
        preloadAhead = 2,
        preloadBehind = 1,
        decodedCacheCap = 7,
        allowPageLevelNeuralBake = false,
    )

    private fun constrainedBudget(artCnnTileSize: Int) = DevicePerformanceBudget(
        tier = DevicePerformanceTier.CONSTRAINED,
        artCnnTileSize = artCnnTileSize,
        preloadAhead = 1,
        preloadBehind = 1,
        decodedCacheCap = 6,
        allowPageLevelNeuralBake = false,
    )
}
