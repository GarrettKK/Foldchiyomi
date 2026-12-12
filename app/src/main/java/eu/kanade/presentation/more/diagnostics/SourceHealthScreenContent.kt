package eu.kanade.presentation.more.diagnostics

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.components.AppBar
import eu.kanade.tachiyomi.ui.diagnostics.SourceHealthState
import tachiyomi.domain.diagnostics.SourceHealthCategory
import tachiyomi.domain.diagnostics.SourceProbeOutcome
import tachiyomi.i18n.*
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun SourceHealthScreenContent(
    state: SourceHealthState,
    onNavigateUp: () -> Unit,
    onStartScan: () -> Unit,
    onStopScan: () -> Unit,
    onCopyDiagnostics: () -> Unit,
    onMigrateSource: (Long) -> Unit,
) {
    Scaffold(
        topBar = { scrollBehavior ->
            AppBar(
                title = stringResource(MR.strings.pref_source_health_diagnostics),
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
            item(key = "controls") {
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
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (state.isScanning) {
                                OutlinedButton(
                                    onClick = onStopScan,
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text(stringResource(MR.strings.action_stop_scan))
                                }
                            } else {
                                Button(
                                    onClick = onStartScan,
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text(stringResource(MR.strings.action_scan_sources))
                                }
                            }
                        }

                        OutlinedButton(
                            onClick = onCopyDiagnostics,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(stringResource(MR.strings.action_copy_diagnostics))
                        }

                        if (state.isScanning && state.total > 0) {
                            val progress = (state.completed.toFloat() / state.total.toFloat()).coerceIn(0f, 1f)
                            LinearProgressIndicator(
                                progress = { progress },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Text(
                                text = stringResource(
                                    MR.strings.source_health_scanning_progress,
                                    state.completed,
                                    state.total,
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            if (state.offlineDetected) {
                item(key = "offline_banner") {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        ),
                    ) {
                        Text(
                            text = stringResource(MR.strings.source_health_offline_notice),
                            modifier = Modifier.padding(14.dp),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                }
            }

            if (!state.isScanning && state.outcomes.isEmpty()) {
                item(key = "empty") {
                    Text(
                        text = stringResource(MR.strings.source_health_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                }
            }

            val failing = state.failingOutcomes
            if (failing.isNotEmpty()) {
                item(key = "failing_header") {
                    Text(
                        text = stringResource(MR.strings.source_health_section_failing, failing.size),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                items(items = failing, key = { "fail_${it.sourceId}" }) { outcome ->
                    SourceHealthRow(
                        outcome = outcome,
                        affectedTitles = state.affectedLibraryCounts[outcome.sourceId] ?: 0,
                        onMigrate = { onMigrateSource(outcome.sourceId) },
                    )
                }
            }

            val nonFailing = state.nonFailingOutcomes
            if (nonFailing.isNotEmpty()) {
                item(key = "other_header") {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = stringResource(MR.strings.source_health_section_other, nonFailing.size),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                items(items = nonFailing, key = { "ok_${it.sourceId}" }) { outcome ->
                    SourceHealthRow(
                        outcome = outcome,
                        affectedTitles = state.affectedLibraryCounts[outcome.sourceId] ?: 0,
                        onMigrate = null,
                    )
                }
            }
        }
    }
}

@Composable
private fun SourceHealthRow(
    outcome: SourceProbeOutcome,
    affectedTitles: Int,
    onMigrate: (() -> Unit)?,
) {
    val containerColor = when {
        outcome.isDeadOrFailing -> MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f)
        outcome.category == SourceHealthCategory.CLOUDFLARE_BLOCKED ||
            outcome.category == SourceHealthCategory.SLOW -> MaterialTheme.colorScheme.surfaceContainer
        else -> MaterialTheme.colorScheme.surfaceContainerLowest
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = containerColor),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = outcome.sourceName,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${outcome.category.name} · ${outcome.sanitizedSummary}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (affectedTitles > 0) {
                    Text(
                        text = stringResource(MR.strings.source_health_affected_titles, affectedTitles),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            if (onMigrate != null) {
                TextButton(onClick = onMigrate) {
                    Text(stringResource(MR.strings.action_migrate_source))
                }
            }
        }
    }
}
