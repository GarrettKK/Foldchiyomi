package eu.kanade.presentation.more.diagnostics

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.components.AppBar
import eu.kanade.tachiyomi.ui.diagnostics.DiagnosticsHubState
import tachiyomi.domain.diagnostics.DiagnosticCheck
import tachiyomi.domain.diagnostics.DiagnosticCheckId
import tachiyomi.domain.diagnostics.DiagnosticCheckStatus
import tachiyomi.i18n.*
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun DiagnosticsHubScreenContent(
    state: DiagnosticsHubState,
    onNavigateUp: () -> Unit,
    onRunLocalCheck: () -> Unit,
    onCheckRepositories: () -> Unit,
    onCopyDiagnostics: () -> Unit,
    onOpenSourceHealth: () -> Unit,
    onExplainWithAi: () -> Unit,
) {
    Scaffold(
        topBar = { scrollBehavior ->
            AppBar(
                title = stringResource(MR.strings.pref_app_diagnostics),
                navigateUp = onNavigateUp,
                scrollBehavior = scrollBehavior,
            )
        },
    ) { contentPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(contentPadding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "actions") {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    ),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = onRunLocalCheck,
                            enabled = !state.isLoading,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(stringResource(MR.strings.action_run_local_check))
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedButton(
                                onClick = onCheckRepositories,
                                enabled = !state.isCheckingRepositories && !state.isLoading,
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(stringResource(MR.strings.action_check_repositories))
                            }
                            OutlinedButton(
                                onClick = onOpenSourceHealth,
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(stringResource(MR.strings.action_open_source_health))
                            }
                        }
                        OutlinedButton(
                            onClick = onCopyDiagnostics,
                            enabled = state.report != null,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(stringResource(MR.strings.action_copy_diagnostics))
                        }
                    }
                }
            }

            val report = state.report
            if (state.isLoading && report == null) {
                item(key = "loading") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 24.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator()
                    }
                    Text(
                        text = stringResource(MR.strings.diagnostics_loading),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (report != null) {
                item(key = "counts") {
                    Text(
                        text = stringResource(
                            MR.strings.diagnostics_hub_counts,
                            report.okCount,
                            report.warningCount,
                            report.failedCount,
                            report.notCheckedCount,
                        ),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                items(items = report.checks, key = { "check_${it.id}" }) { check ->
                    DiagnosticCheckCard(check = check)
                }
            }

            item(key = "ai_summary") {
                AiSummaryCard(
                    state = state,
                    onExplainWithAi = onExplainWithAi,
                )
            }
        }
    }
}

@Composable
private fun DiagnosticCheckCard(check: DiagnosticCheck) {
    val containerColor = when (check.status) {
        DiagnosticCheckStatus.FAILED -> MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f)
        DiagnosticCheckStatus.WARNING -> MaterialTheme.colorScheme.surfaceContainer
        DiagnosticCheckStatus.OK -> MaterialTheme.colorScheme.surfaceContainerLowest
        DiagnosticCheckStatus.NOT_CHECKED -> MaterialTheme.colorScheme.surfaceContainerLow
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = containerColor),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(checkTitleResource(check.id)),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = stringResource(checkStatusResource(check.status)),
                    style = MaterialTheme.typography.labelMedium,
                    color = when (check.status) {
                        DiagnosticCheckStatus.FAILED -> MaterialTheme.colorScheme.error
                        DiagnosticCheckStatus.WARNING -> MaterialTheme.colorScheme.tertiary
                        DiagnosticCheckStatus.OK -> MaterialTheme.colorScheme.primary
                        DiagnosticCheckStatus.NOT_CHECKED -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
            Text(
                text = check.summary,
                style = MaterialTheme.typography.bodyMedium,
            )
            check.details.forEach { detail ->
                Text(
                    text = "• $detail",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun AiSummaryCard(
    state: DiagnosticsHubState,
    onExplainWithAi: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(MR.strings.diagnostics_ai_summary_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = stringResource(MR.strings.diagnostics_ai_advisory),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val summary = state.aiSummary
            when {
                state.isSummarizing -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CircularProgressIndicator()
                        Text(stringResource(MR.strings.diagnostics_ai_explaining))
                    }
                }
                summary != null -> {
                    Text(
                        text = summary,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                !state.aiAvailable -> {
                    Text(
                        text = stringResource(MR.strings.diagnostics_ai_unavailable),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                else -> {
                    Button(
                        onClick = onExplainWithAi,
                        enabled = state.report != null,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(MR.strings.diagnostics_ai_explain))
                    }
                    if (state.aiFailed) {
                        Text(
                            text = stringResource(MR.strings.diagnostics_ai_failed),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        }
    }
}

private fun checkTitleResource(id: DiagnosticCheckId) = when (id) {
    DiagnosticCheckId.ENVIRONMENT -> MR.strings.diagnostics_check_environment
    DiagnosticCheckId.READER_SESSION -> MR.strings.diagnostics_check_reader_session
    DiagnosticCheckId.RENDERER_EVENTS -> MR.strings.diagnostics_check_renderer_events
    DiagnosticCheckId.SOURCE_HEALTH -> MR.strings.diagnostics_check_source_health
    DiagnosticCheckId.EXTENSION_LOADING -> MR.strings.diagnostics_check_extension_loading
    DiagnosticCheckId.REPOSITORIES -> MR.strings.diagnostics_check_repositories
}

private fun checkStatusResource(status: DiagnosticCheckStatus) = when (status) {
    DiagnosticCheckStatus.OK -> MR.strings.diagnostics_status_ok
    DiagnosticCheckStatus.WARNING -> MR.strings.diagnostics_status_warning
    DiagnosticCheckStatus.FAILED -> MR.strings.diagnostics_status_failed
    DiagnosticCheckStatus.NOT_CHECKED -> MR.strings.diagnostics_status_not_checked
}
