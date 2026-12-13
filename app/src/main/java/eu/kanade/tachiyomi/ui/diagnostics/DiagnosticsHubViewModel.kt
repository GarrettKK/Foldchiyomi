package eu.kanade.tachiyomi.ui.diagnostics

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import eu.kanade.presentation.components.RemoteAiConsent
import eu.kanade.tachiyomi.data.diagnostics.AppDiagnosticsCollector
import eu.kanade.tachiyomi.data.diagnostics.RepositoryProber
import eu.kanade.tachiyomi.data.diagnostics.SourceHealthResultsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import tachiyomi.domain.ai.AiConsentDeclined
import tachiyomi.domain.ai.AiDiagnosticsSummarizer
import tachiyomi.domain.diagnostics.DiagnosticsReport
import tachiyomi.domain.diagnostics.RepositoryFact
import tachiyomi.i18n.*
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.adaptive.InkCurlWindowState

@Immutable
data class DiagnosticsHubState(
    val report: DiagnosticsReport? = null,
    val isLoading: Boolean = false,
    val isCheckingRepositories: Boolean = false,
    val aiSummary: String? = null,
    val isSummarizing: Boolean = false,
    val aiFailed: Boolean = false,
    val aiAvailable: Boolean = false,
)

/**
 * App Diagnostics hub: local checks over [AppDiagnosticsCollector] (no
 * network, no telemetry), an opt-in repository connectivity check, and the
 * consent-gated AI summary. AI availability comes from
 * [AiDiagnosticsSummarizer.isAvailable], which is false while Family Mode
 * is on — the summary button simply isn't offered then.
 */
@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
class DiagnosticsHubViewModel(
    private val appDiagnosticsCollector: AppDiagnosticsCollector,
    private val repositoryProber: RepositoryProber,
    private val aiDiagnosticsSummarizer: AiDiagnosticsSummarizer,
    private val remoteAiConsent: RemoteAiConsent,
    private val sourceHealthResultsStore: SourceHealthResultsStore,
) : ViewModel() {

    private val _state = MutableStateFlow(
        DiagnosticsHubState(aiAvailable = aiDiagnosticsSummarizer.isAvailable),
    )
    val state: StateFlow<DiagnosticsHubState> = _state.asStateFlow()

    private var loadJob: Job? = null
    private var summaryJob: Job? = null
    private var repositoryFacts: List<RepositoryFact> = emptyList()

    fun runLocalCheck(windowState: InkCurlWindowState) {
        loadJob?.cancel()
        // A refreshed report must never receive a summary of the old one:
        // cancel any in-flight summary and clear its state up front.
        summaryJob?.cancel()
        loadJob = viewModelScope.launch {
            _state.update {
                it.copy(
                    isLoading = true,
                    isSummarizing = false,
                    aiAvailable = aiDiagnosticsSummarizer.isAvailable,
                )
            }
            try {
                val report = appDiagnosticsCollector.collectReport(
                    windowState = windowState,
                    sourceOutcomes = sourceHealthResultsStore.latestOutcomes,
                    repositoryFacts = repositoryFacts,
                )
                _state.update {
                    it.copy(
                        report = report,
                        isLoading = false,
                        // A fresh report invalidates a summary of the old one.
                        aiSummary = null,
                        aiFailed = false,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(isLoading = false) }
            }
        }
    }

    fun checkRepositories(windowState: InkCurlWindowState) {
        if (_state.value.isCheckingRepositories) return
        viewModelScope.launch {
            _state.update { it.copy(isCheckingRepositories = true) }
            try {
                repositoryFacts = repositoryProber.probeRepositories()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A failed probe round leaves the previous facts in place.
            }
            _state.update { it.copy(isCheckingRepositories = false) }
            runLocalCheck(windowState)
        }
    }

    fun explainWithAi() {
        val report = _state.value.report ?: return
        if (_state.value.isSummarizing || !aiDiagnosticsSummarizer.isAvailable) return
        summaryJob = viewModelScope.launch {
            _state.update { it.copy(isSummarizing = true, aiFailed = false) }
            try {
                val markdown = AppDiagnosticsCollector.renderMarkdown(report)
                val summary = aiDiagnosticsSummarizer.summarize(markdown) { destination, prompt ->
                    remoteAiConsent.authorize(destination, prompt, MR.strings.diagnostics_ai_consent_title)
                }
                _state.update {
                    // Publish only if the report this summary explains is
                    // still the current one; a refresh in the meantime
                    // discards it instead of contradicting the new report.
                    if (it.report !== report) {
                        it.copy(isSummarizing = false)
                    } else {
                        it.copy(
                            isSummarizing = false,
                            aiSummary = summary,
                            aiFailed = summary == null,
                        )
                    }
                }
            } catch (e: AiConsentDeclined) {
                // Declined: nothing was sent, nothing to show.
                _state.update { it.copy(isSummarizing = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(isSummarizing = false, aiFailed = true) }
            }
        }
    }

    fun buildExportMarkdown(): String? {
        return _state.value.report?.let { AppDiagnosticsCollector.renderMarkdown(it) }
    }
}
