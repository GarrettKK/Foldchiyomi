package tachiyomi.domain.diagnostics

import androidx.compose.runtime.Immutable

/** Health of a single diagnostics check, as shown in the App Diagnostics hub counts header. */
enum class DiagnosticCheckStatus {
    OK,
    WARNING,
    FAILED,
    NOT_CHECKED,
}

enum class DiagnosticCheckId {
    ENVIRONMENT,
    READER_SESSION,
    RENDERER_EVENTS,
    SOURCE_HEALTH,
    EXTENSION_LOADING,
    REPOSITORIES,
}

/**
 * One check card in the App Diagnostics hub. [title], [summary] and [details]
 * are plain English: the same text feeds the hub UI, the redacted markdown
 * export, and (after redaction + sanitization) the AI summary prompt.
 */
@Immutable
data class DiagnosticCheck(
    val id: DiagnosticCheckId,
    val title: String,
    val status: DiagnosticCheckStatus,
    val summary: String,
    val details: List<String> = emptyList(),
)

/** The full local diagnostics picture: one [DiagnosticCheck] per area, in display order. */
@Immutable
data class DiagnosticsReport(
    val checks: List<DiagnosticCheck>,
) {
    fun count(status: DiagnosticCheckStatus): Int = checks.count { it.status == status }

    val okCount: Int get() = count(DiagnosticCheckStatus.OK)
    val warningCount: Int get() = count(DiagnosticCheckStatus.WARNING)
    val failedCount: Int get() = count(DiagnosticCheckStatus.FAILED)
    val notCheckedCount: Int get() = count(DiagnosticCheckStatus.NOT_CHECKED)

    fun check(id: DiagnosticCheckId): DiagnosticCheck = checks.first { it.id == id }
}

/** App/device facts for the environment check. Plain strings, already formatted by the caller. */
data class DiagnosticsEnvironmentFacts(
    val appVersion: String,
    val deviceSummary: String,
    val performanceTier: String,
    val postureSummary: String,
    /** Raw performance-tier detection inputs, so a tier miss explains itself. Blank when not collected. */
    val performanceDetectionInputs: String = "",
)

/** Facts about the most recent reader session snapshot, or null when none exists yet. */
data class ReaderSessionFacts(
    val viewerMode: String,
    val pageIndex: Int,
    val postureBucket: String,
    val cleanExit: Boolean,
    val consecutiveWebGpuCrashes: Int,
    val lastCrashInWebGpu: Boolean,
)

/** Facts about the renderer (WebGPU) diagnostic ring buffer. */
data class RendererEventFacts(
    val totalCount: Int,
    val errorCount: Int,
    val recentLines: List<String> = emptyList(),
)

/** Why an installed extension provides no sources. Mirrors the app-side load failure reasons. */
enum class NotLoadedExtensionReason {
    UNTRUSTED,
    FAILED,
    UNSIGNED,
    UNSUPPORTED_LIB,
    MALFORMED,
    FILTERED,
}

data class NotLoadedExtensionFact(
    val name: String,
    val reason: NotLoadedExtensionReason,
    val detail: String? = null,
)

data class ExtensionLoadingFacts(
    val loadedCount: Int,
    val notLoaded: List<NotLoadedExtensionFact> = emptyList(),
)

/**
 * One configured extension repository (store). [reachable] is null until the
 * user runs the repository check; the URL is only ever carried sanitized.
 */
data class RepositoryFact(
    val name: String,
    val sanitizedTarget: String?,
    val reachable: Boolean? = null,
)

/**
 * Pure mapping from collected facts to hub checks. No Android, no I/O: the
 * app-side collector gathers facts, this builder classifies them. Rules of
 * thumb, carried from the source-health classifier: a single failed probe
 * never marks anything permanently dead, and offline/unchecked states are
 * NOT_CHECKED or WARNING — never FAILED.
 */
object DiagnosticsReportBuilder {

    fun build(
        environment: DiagnosticsEnvironmentFacts,
        readerSession: ReaderSessionFacts?,
        rendererEvents: RendererEventFacts,
        sourceOutcomes: List<SourceProbeOutcome>,
        extensionLoading: ExtensionLoadingFacts,
        repositories: List<RepositoryFact>,
    ): DiagnosticsReport = DiagnosticsReport(
        checks = listOf(
            environmentCheck(environment),
            readerSessionCheck(readerSession),
            rendererEventsCheck(rendererEvents),
            sourceHealthCheck(sourceOutcomes),
            extensionLoadingCheck(extensionLoading),
            repositoriesCheck(repositories),
        ),
    )

    private fun environmentCheck(facts: DiagnosticsEnvironmentFacts): DiagnosticCheck = DiagnosticCheck(
        id = DiagnosticCheckId.ENVIRONMENT,
        title = "App & device environment",
        status = DiagnosticCheckStatus.OK,
        summary = "Environment collected from this device.",
        details = buildList {
            add("App version: ${facts.appVersion}")
            add("Device: ${facts.deviceSummary}")
            add("Performance budget: ${facts.performanceTier}")
            if (facts.performanceDetectionInputs.isNotBlank()) {
                add("Performance detection: ${facts.performanceDetectionInputs}")
            }
            add("Posture snapshot: ${facts.postureSummary}")
        },
    )

    private fun readerSessionCheck(facts: ReaderSessionFacts?): DiagnosticCheck {
        if (facts == null) {
            return DiagnosticCheck(
                id = DiagnosticCheckId.READER_SESSION,
                title = "Reader session",
                status = DiagnosticCheckStatus.NOT_CHECKED,
                summary = "No reader session snapshot yet — open a chapter and this fills in.",
            )
        }
        val troubled = !facts.cleanExit || facts.consecutiveWebGpuCrashes > 0
        return DiagnosticCheck(
            id = DiagnosticCheckId.READER_SESSION,
            title = "Reader session",
            status = if (troubled) DiagnosticCheckStatus.WARNING else DiagnosticCheckStatus.OK,
            summary = when {
                facts.consecutiveWebGpuCrashes > 0 ->
                    "Last session recorded ${facts.consecutiveWebGpuCrashes} consecutive renderer crash(es)."
                !facts.cleanExit -> "Last session did not exit cleanly."
                else -> "Last session exited cleanly."
            },
            details = listOf(
                "Viewer: ${facts.viewerMode.ifBlank { "unknown" }}",
                "Page index: ${facts.pageIndex}",
                "Posture bucket: ${facts.postureBucket}",
                "Clean exit: ${facts.cleanExit}",
                "Consecutive WebGPU crashes: ${facts.consecutiveWebGpuCrashes} (lastCrashInWebGpu=${facts.lastCrashInWebGpu})",
            ),
        )
    }

    private fun rendererEventsCheck(facts: RendererEventFacts): DiagnosticCheck = when {
        facts.totalCount == 0 -> DiagnosticCheck(
            id = DiagnosticCheckId.RENDERER_EVENTS,
            title = "Renderer events",
            status = DiagnosticCheckStatus.NOT_CHECKED,
            summary = "No renderer events recorded yet.",
        )
        facts.errorCount > 0 -> DiagnosticCheck(
            id = DiagnosticCheckId.RENDERER_EVENTS,
            title = "Renderer events",
            status = DiagnosticCheckStatus.WARNING,
            summary = "${facts.errorCount} error event(s) among ${facts.totalCount} recorded renderer events.",
            details = facts.recentLines,
        )
        else -> DiagnosticCheck(
            id = DiagnosticCheckId.RENDERER_EVENTS,
            title = "Renderer events",
            status = DiagnosticCheckStatus.OK,
            summary = "${facts.totalCount} renderer events recorded, no errors.",
            details = facts.recentLines,
        )
    }

    private fun sourceHealthCheck(outcomes: List<SourceProbeOutcome>): DiagnosticCheck {
        if (outcomes.isEmpty()) {
            return DiagnosticCheck(
                id = DiagnosticCheckId.SOURCE_HEALTH,
                title = "Source health",
                status = DiagnosticCheckStatus.NOT_CHECKED,
                summary = "No source scan run yet — open Source health to scan installed sources.",
            )
        }
        val failing = outcomes.filter { it.isDeadOrFailing }
        // Count by category, not isSuccess: the classifier also marks SLOW
        // outcomes as success, and slow sources must land in the warning
        // branch below instead of reading as fully healthy.
        val healthy = outcomes.count { it.category == SourceHealthCategory.HEALTHY }
        val details = outcomes.map {
            "${it.sourceName} (${it.category.name}): ${it.sanitizedSummary} [${it.sanitizedTarget ?: "no-url"}]"
        }
        return when {
            failing.isNotEmpty() -> DiagnosticCheck(
                id = DiagnosticCheckId.SOURCE_HEALTH,
                title = "Source health",
                status = DiagnosticCheckStatus.FAILED,
                summary = "${failing.size} of ${outcomes.size} scanned sources are failing. " +
                    "A single failed probe does not mean a source is permanently dead.",
                details = details,
            )
            healthy < outcomes.size -> DiagnosticCheck(
                id = DiagnosticCheckId.SOURCE_HEALTH,
                title = "Source health",
                status = DiagnosticCheckStatus.WARNING,
                summary = "$healthy of ${outcomes.size} scanned sources healthy; the rest are slow, blocked, or unconfirmed.",
                details = details,
            )
            else -> DiagnosticCheck(
                id = DiagnosticCheckId.SOURCE_HEALTH,
                title = "Source health",
                status = DiagnosticCheckStatus.OK,
                summary = "All ${outcomes.size} scanned sources healthy.",
                details = details,
            )
        }
    }

    private fun extensionLoadingCheck(facts: ExtensionLoadingFacts): DiagnosticCheck {
        if (facts.notLoaded.isEmpty()) {
            return DiagnosticCheck(
                id = DiagnosticCheckId.EXTENSION_LOADING,
                title = "Extension loading",
                status = DiagnosticCheckStatus.OK,
                summary = "${facts.loadedCount} installed extensions loaded.",
            )
        }
        val details = facts.notLoaded.map { extension ->
            val reasonText = when (extension.reason) {
                NotLoadedExtensionReason.UNTRUSTED -> "signature not trusted yet — review and trust it in Browse → Extensions"
                NotLoadedExtensionReason.FAILED -> "failed to load${extension.detail?.let { ": $it" } ?: ""}"
                NotLoadedExtensionReason.UNSIGNED -> "no signature to check"
                NotLoadedExtensionReason.UNSUPPORTED_LIB -> "built for an extension library this app version can't run"
                NotLoadedExtensionReason.MALFORMED -> "required package metadata is missing"
                NotLoadedExtensionReason.FILTERED -> "held back by its content warning setting"
            }
            "${extension.name}: $reasonText"
        }
        val failedCount = facts.notLoaded.count { it.reason == NotLoadedExtensionReason.FAILED }
        val untrustedCount = facts.notLoaded.count { it.reason == NotLoadedExtensionReason.UNTRUSTED }
        return DiagnosticCheck(
            id = DiagnosticCheckId.EXTENSION_LOADING,
            title = "Extension loading",
            status = if (failedCount > 0) DiagnosticCheckStatus.FAILED else DiagnosticCheckStatus.WARNING,
            summary = buildString {
                append("${facts.loadedCount} extensions loaded, ${facts.notLoaded.size} not loaded")
                if (untrustedCount > 0) append(" — $untrustedCount waiting for review and trust")
                append(".")
            },
            details = details,
        )
    }

    private fun repositoriesCheck(repositories: List<RepositoryFact>): DiagnosticCheck {
        if (repositories.isEmpty()) {
            return DiagnosticCheck(
                id = DiagnosticCheckId.REPOSITORIES,
                title = "Repositories",
                status = DiagnosticCheckStatus.NOT_CHECKED,
                summary = "No extension repositories configured.",
            )
        }
        val details = repositories.map { repo ->
            val reach = when (repo.reachable) {
                true -> "reachable"
                false -> "unreachable"
                null -> "not checked"
            }
            "${repo.name} [${repo.sanitizedTarget ?: "no-url"}]: $reach"
        }
        val unchecked = repositories.count { it.reachable == null }
        val unreachable = repositories.count { it.reachable == false }
        return when {
            unchecked > 0 -> DiagnosticCheck(
                id = DiagnosticCheckId.REPOSITORIES,
                title = "Repositories",
                status = DiagnosticCheckStatus.NOT_CHECKED,
                summary = "${repositories.size} repositories configured — run Check repositories to probe them.",
                details = details,
            )
            unreachable > 0 -> DiagnosticCheck(
                id = DiagnosticCheckId.REPOSITORIES,
                title = "Repositories",
                status = DiagnosticCheckStatus.WARNING,
                summary = "$unreachable of ${repositories.size} repositories did not answer. " +
                    "One failed probe does not mean a repository is gone for good.",
                details = details,
            )
            else -> DiagnosticCheck(
                id = DiagnosticCheckId.REPOSITORIES,
                title = "Repositories",
                status = DiagnosticCheckStatus.OK,
                summary = "All ${repositories.size} repositories reachable.",
                details = details,
            )
        }
    }
}
