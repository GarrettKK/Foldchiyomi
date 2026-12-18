package eu.kanade.tachiyomi.data.diagnostics

import android.content.Context
import android.os.Build
import ca.mpreg.webgpuviewer.diagnostics.WebGpuDiagnosticRingBuffer
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.crash.recovery.ReaderSessionSnapshot
import eu.kanade.tachiyomi.crash.recovery.ReaderSessionSnapshotStore
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.extension.model.Extension
import eu.kanade.tachiyomi.ui.reader.viewer.webgpu.DevicePerformanceProfile
import mihon.domain.extension.interactor.GetExtensionStores
import tachiyomi.domain.diagnostics.DiagnosticRedactor
import tachiyomi.domain.diagnostics.DiagnosticsEnvironmentFacts
import tachiyomi.domain.diagnostics.DiagnosticsReport
import tachiyomi.domain.diagnostics.DiagnosticsReportBuilder
import tachiyomi.domain.diagnostics.ExtensionLoadingFacts
import tachiyomi.domain.diagnostics.NotLoadedExtensionFact
import tachiyomi.domain.diagnostics.NotLoadedExtensionReason
import tachiyomi.domain.diagnostics.ReaderSessionFacts
import tachiyomi.domain.diagnostics.RendererEventFacts
import tachiyomi.domain.diagnostics.RepositoryFact
import tachiyomi.domain.diagnostics.SourceProbeOutcome
import tachiyomi.presentation.core.components.adaptive.InkCurlWindowState

/**
 * Local-only diagnostics bundle builder (zero telemetry, zero Crashlytics, zero webhooks).
 * Combines device/posture snapshot, latest reader session snapshot, WebGPU diagnostic ring
 * buffer, and latest source health probe results, passing all output through [DiagnosticRedactor].
 */
@Inject
@SingleIn(AppScope::class)
class AppDiagnosticsCollector(
    private val context: Context,
    private val extensionManager: ExtensionManager,
    private val getExtensionStores: GetExtensionStores,
) {

    /**
     * Full hub report: the local facts behind [collectRedactedMarkdown], plus
     * extension loading and configured repositories, classified by
     * [DiagnosticsReportBuilder]. [repositoryFacts] carries probe results
     * from a repository check; stores without a result stay "not checked".
     * All local reads — no network happens here.
     */
    suspend fun collectReport(
        windowState: InkCurlWindowState? = null,
        sourceOutcomes: List<SourceProbeOutcome> = emptyList(),
        repositoryFacts: List<RepositoryFact> = emptyList(),
    ): DiagnosticsReport {
        val (detectionInputs, budget) = DevicePerformanceProfile.assessment(context)
        val sessionSnapshot = ReaderSessionSnapshotStore.fromContext(context).load()
        val ringEntries = WebGpuDiagnosticRingBuffer.shared.snapshot()

        val loadedExtensions = extensionManager.getLoadedExtensions()
        val notLoadedExtensions = extensionManager.getNotLoadedExtensions()
        val stores = getExtensionStores.get()
        val probedByTarget = repositoryFacts.associateBy { it.sanitizedTarget }
        val repositories = stores.map { store ->
            val target = DiagnosticRedactor.sanitizeUrlTarget(store.indexUrl)
            probedByTarget[target]
                ?: RepositoryFact(name = store.name, sanitizedTarget = target, reachable = null)
        }

        return DiagnosticsReportBuilder.build(
            environment = DiagnosticsEnvironmentFacts(
                appVersion = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                deviceSummary = "${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE}, API ${Build.VERSION.SDK_INT})",
                performanceTier = "${budget.tier.name} (tile=${budget.artCnnTileSize}, preload=${budget.preloadAhead}/${budget.preloadBehind}, cache=${budget.decodedCacheCap})",
                performanceDetectionInputs = formatDetectionInputs(detectionInputs),
                postureSummary = windowState?.let {
                    "${it.widthClass.name}/${it.heightClass.name}, posture=${it.posture.name}, verticalHinge=${it.hasVerticalHinge}, twoPane=${it.canShowTwoPane}"
                } ?: "unavailable",
            ),
            readerSession = sessionSnapshot?.let {
                ReaderSessionFacts(
                    viewerMode = it.viewerMode,
                    pageIndex = it.pageIndex,
                    postureBucket = it.postureBucket,
                    cleanExit = it.cleanExit,
                    consecutiveWebGpuCrashes = it.consecutiveWebGpuCrashes,
                    lastCrashInWebGpu = it.lastCrashInWebGpu,
                )
            },
            rendererEvents = RendererEventFacts(
                totalCount = ringEntries.size,
                errorCount = ringEntries.count {
                    it.category == WebGpuDiagnosticRingBuffer.Category.UNC_CAPTURED_ERROR ||
                        it.category == WebGpuDiagnosticRingBuffer.Category.SHADER_COMPILATION ||
                        it.category == WebGpuDiagnosticRingBuffer.Category.DEVICE_LOST
                },
                recentLines = ringEntries.takeLast(25).map { entry ->
                    "[${entry.monotonicMs}ms] ${entry.category.name} / ${entry.label}: ${entry.message}"
                },
            ),
            sourceOutcomes = sourceOutcomes,
            extensionLoading = ExtensionLoadingFacts(
                loadedCount = loadedExtensions.size,
                notLoaded = notLoadedExtensions.map { it.toFact() },
            ),
            repositories = repositories,
        )
    }

    private fun formatDetectionInputs(inputs: DevicePerformanceProfile.DetectionInputs): String =
        "SoC model: ${inputs.socModel.ifBlank { "unknown" }} · " +
            "Hardware/board: ${inputs.hardware.ifBlank { "unknown" }} · " +
            "Total RAM: ${inputs.totalRamMiB} MiB · " +
            "GPU adapter: ${inputs.gpuRenderer ?: "not reported (provisional)"}"

    private fun Extension.NotLoaded.toFact(): NotLoadedExtensionFact = when (val loadReason = reason) {
        is Extension.NotLoaded.Reason.Untrusted -> NotLoadedExtensionFact(
            name = name,
            reason = NotLoadedExtensionReason.UNTRUSTED,
        )
        is Extension.NotLoaded.Reason.Failed -> NotLoadedExtensionFact(
            name = name,
            reason = NotLoadedExtensionReason.FAILED,
            detail = DiagnosticRedactor.redact(loadReason.message).take(160),
        )
        Extension.NotLoaded.Reason.Unsigned -> NotLoadedExtensionFact(
            name = name,
            reason = NotLoadedExtensionReason.UNSIGNED,
        )
        Extension.NotLoaded.Reason.UnsupportedLibVersion -> NotLoadedExtensionFact(
            name = name,
            reason = NotLoadedExtensionReason.UNSUPPORTED_LIB,
        )
        Extension.NotLoaded.Reason.Malformed -> NotLoadedExtensionFact(
            name = name,
            reason = NotLoadedExtensionReason.MALFORMED,
        )
        Extension.NotLoaded.Reason.Filtered -> NotLoadedExtensionFact(
            name = name,
            reason = NotLoadedExtensionReason.FILTERED,
        )
    }

    fun collectRedactedMarkdown(
        windowState: InkCurlWindowState? = null,
        sourceOutcomes: List<SourceProbeOutcome> = emptyList(),
    ): String {
        val (detectionInputs, budget) = DevicePerformanceProfile.assessment(context)
        val sessionSnapshot = ReaderSessionSnapshotStore.fromContext(context).load()
        val ringEntries = WebGpuDiagnosticRingBuffer.shared.snapshot()

        return renderRedactedMarkdown(
            appVersion = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
            deviceSummary = "${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE}, API ${Build.VERSION.SDK_INT})",
            performanceTier = "${budget.tier.name} (tile=${budget.artCnnTileSize}, preload=${budget.preloadAhead}/${budget.preloadBehind}, cache=${budget.decodedCacheCap})",
            performanceDetectionInputs = formatDetectionInputs(detectionInputs),
            postureSummary = windowState?.let {
                "${it.widthClass.name}/${it.heightClass.name}, posture=${it.posture.name}, verticalHinge=${it.hasVerticalHinge}, twoPane=${it.canShowTwoPane}"
            } ?: "unavailable",
            sessionSnapshot = sessionSnapshot,
            ringEntries = ringEntries,
            sourceOutcomes = sourceOutcomes,
        )
    }

    companion object {
        /** Renders a hub [DiagnosticsReport] as the redacted markdown used for export and the AI summary. */
        fun renderMarkdown(report: DiagnosticsReport): String {
            val raw = buildString {
                appendLine("# InkCurl Local Diagnostics")
                appendLine()
                appendLine(
                    "Checks: OK ${report.okCount} · Warning ${report.warningCount} · " +
                        "Failed ${report.failedCount} · Not checked ${report.notCheckedCount}",
                )
                for (check in report.checks) {
                    appendLine()
                    appendLine("## ${check.title} — ${check.status.name}")
                    appendLine(check.summary)
                    for (detail in check.details) {
                        appendLine("- $detail")
                    }
                }
            }
            return DiagnosticRedactor.redact(raw)
        }

        fun renderRedactedMarkdown(
            appVersion: String,
            deviceSummary: String,
            performanceTier: String,
            postureSummary: String,
            performanceDetectionInputs: String = "",
            sessionSnapshot: ReaderSessionSnapshot?,
            ringEntries: List<WebGpuDiagnosticRingBuffer.Entry>,
            sourceOutcomes: List<SourceProbeOutcome>,
        ): String {
            val raw = buildString {
                appendLine("# InkCurl Local Diagnostics")
                appendLine()
                appendLine("## Environment")
                appendLine("- App version: $appVersion")
                appendLine("- Device: $deviceSummary")
                appendLine("- Performance budget: $performanceTier")
                if (performanceDetectionInputs.isNotBlank()) {
                    appendLine("- Performance detection: $performanceDetectionInputs")
                }
                appendLine("- Posture snapshot: $postureSummary")
                appendLine()

                appendLine("## Reader Session Snapshot")
                if (sessionSnapshot == null) {
                    appendLine("_No active reader session snapshot._")
                } else {
                    appendLine("- Viewer: ${sessionSnapshot.viewerMode.ifBlank { "unknown" }}")
                    appendLine("- Page index: ${sessionSnapshot.pageIndex}")
                    appendLine("- Posture bucket: ${sessionSnapshot.postureBucket}")
                    appendLine("- Clean exit: ${sessionSnapshot.cleanExit}")
                    appendLine("- Consecutive WebGPU crashes: ${sessionSnapshot.consecutiveWebGpuCrashes} (lastCrashInWebGpu=${sessionSnapshot.lastCrashInWebGpu})")
                }
                appendLine()

                appendLine("## WebGPU Diagnostic Ring Buffer (${ringEntries.size} entries)")
                if (ringEntries.isEmpty()) {
                    appendLine("_Ring buffer empty._")
                } else {
                    for (entry in ringEntries.takeLast(25)) {
                        appendLine("- [${entry.monotonicMs}ms] ${entry.category.name} / ${entry.label}: ${entry.message}")
                    }
                }
                appendLine()

                appendLine("## Source Health Summary (${sourceOutcomes.size} scanned)")
                if (sourceOutcomes.isEmpty()) {
                    appendLine("_No source health scan run yet._")
                } else {
                    val failing = sourceOutcomes.filter { it.isDeadOrFailing }
                    val healthy = sourceOutcomes.count { it.isSuccess }
                    appendLine("- Healthy/Slow: $healthy · Failing: ${failing.size} · Non-failure/Other: ${sourceOutcomes.size - healthy - failing.size}")
                    for (outcome in sourceOutcomes) {
                        appendLine("- ${outcome.sourceName} (${outcome.category.name}): ${outcome.sanitizedSummary} [${outcome.sanitizedTarget ?: "no-url"}]")
                    }
                }
            }
            return DiagnosticRedactor.redact(raw)
        }
    }
}
