package eu.kanade.presentation.manga

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImage
import dev.icerock.moko.resources.StringResource
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.AppBarTitle
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.ui.manga.editinfo.MangaEditInfoScreen
import eu.kanade.tachiyomi.ui.manga.editinfo.MangaEditInfoScreen.AiFixUiState
import tachiyomi.domain.manga.model.MetadataField
import tachiyomi.domain.manga.model.MetadataSuggestion
import tachiyomi.i18n.*
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.components.material.TextButton
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun MangaEditInfoScreen(
    state: MangaEditInfoScreen.State,
    navigateUp: () -> Unit,
    onTitleChange: (String) -> Unit,
    onAuthorChange: (String) -> Unit,
    onArtistChange: (String) -> Unit,
    onDescriptionChange: (String) -> Unit,
    onGenresChange: (String) -> Unit,
    onStatusChange: (Long) -> Unit,
    onSave: () -> Unit,
    onAcceptSuggestion: (MetadataField) -> Unit,
    onDismissSuggestion: (MetadataSuggestion) -> Unit,
    onResetToSource: () -> Unit,
    onOpenSearch: () -> Unit,
    onCloseSearch: () -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onSearch: () -> Unit,
    onFillFromResult: (MangaEditInfoScreen.SearchResult) -> Unit,
    onFixWithAi: () -> Unit,
    onAiFixFieldToggled: (MetadataField, Boolean) -> Unit,
    onAiFixApply: () -> Unit,
    onAiFixDismiss: () -> Unit,
) {
    var showResetConfirm by remember { mutableStateOf(false) }
    var showDiscardConfirm by remember { mutableStateOf(false) }

    // Dirtiness is measured against the form exactly as the screen opened
    // (the State.from(manga) values on first composition), never against an
    // empty/default state, so opening the screen and leaving straight away
    // stays silent. Save pops the screen via Event.Saved -> navigator.pop(),
    // which does not go through either back path below, so a successful save
    // never prompts.
    var initialForm by remember { mutableStateOf(state.editFormSnapshot()) }
    val isDirty = state.editFormSnapshot() != initialForm

    // Accepting a suggestion is NOT an unsaved edit: the ViewModel persists
    // it straight away and rewrites that one form field to the source value.
    // Rebase just that field in the baseline to the value the ViewModel
    // applies (the suggestion's source value, in form shape), so an
    // accept-only visit stays clean. Typing in any other field is untouched
    // by this and still reads dirty. Tracker fill deliberately does NOT go
    // through here — filled values are unsaved and must stay dirty.
    val handleAcceptSuggestion: (MetadataSuggestion) -> Unit = { suggestion ->
        onAcceptSuggestion(suggestion.field)
        val source = suggestion.sourceValue
        initialForm = when (suggestion.field) {
            MetadataField.TITLE -> initialForm.copy(title = source ?: "")
            MetadataField.AUTHOR -> initialForm.copy(author = source ?: "")
            MetadataField.ARTIST -> initialForm.copy(artist = source ?: "")
            MetadataField.DESCRIPTION -> initialForm.copy(description = source ?: "")
            MetadataField.GENRE -> initialForm.copy(genres = source ?: "")
            MetadataField.STATUS -> source?.toLongOrNull()
                ?.let { initialForm.copy(status = it) }
                ?: initialForm
        }
    }
    val requestNavigateUp: () -> Unit = {
        if (isDirty) {
            showDiscardConfirm = true
        } else {
            navigateUp()
        }
    }

    // System / predictive back. Registered after the navigator's own
    // BackHandler, so while the form is dirty this one wins and the pop
    // is held until he confirms.
    BackHandler(enabled = isDirty) {
        showDiscardConfirm = true
    }

    Scaffold(
        topBar = { topBarScrollBehavior ->
            AppBar(
                titleContent = {
                    AppBarTitle(
                        title = stringResource(MR.strings.action_edit_info),
                        subtitle = stringResource(
                            MR.strings.edit_info_source_value,
                            state.manga.remoteTitle,
                        ),
                    )
                },
                navigateUp = requestNavigateUp,
                actions = {
                    TextButton(onClick = onSave) {
                        Text(text = stringResource(MR.strings.action_save))
                    }
                },
                scrollBehavior = topBarScrollBehavior,
            )
        },
    ) { contentPadding ->
        val book = state.manga
        LazyColumn(
            modifier = Modifier.padding(contentPadding),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(MaterialTheme.padding.medium),
            verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.medium),
        ) {
            item {
                Text(
                    text = stringResource(MR.strings.edit_info_clear_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            item {
                OutlinedButton(
                    onClick = onOpenSearch,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(text = stringResource(MR.strings.edit_info_fill_from_tracker))
                }
            }
            item {
                OutlinedButton(
                    onClick = onFixWithAi,
                    enabled = state.aiFix !is AiFixUiState.Working,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(text = stringResource(MR.strings.ai_fix_with_ai))
                }
            }

            item {
                EditField(
                    label = stringResource(MR.strings.title),
                    value = state.title,
                    onValueChange = onTitleChange,
                    locked = book.userEdits.title != null,
                    sourceValue = book.remoteTitle,
                    suggestion = state.suggestions.forField(MetadataField.TITLE),
                    onAcceptSuggestion = handleAcceptSuggestion,
                    onDismissSuggestion = onDismissSuggestion,
                )
            }
            item {
                EditField(
                    label = stringResource(MR.strings.author),
                    value = state.author,
                    onValueChange = onAuthorChange,
                    locked = book.userEdits.author != null,
                    sourceValue = book.remoteAuthor,
                    suggestion = state.suggestions.forField(MetadataField.AUTHOR),
                    onAcceptSuggestion = handleAcceptSuggestion,
                    onDismissSuggestion = onDismissSuggestion,
                )
            }
            item {
                EditField(
                    label = stringResource(MR.strings.artist),
                    value = state.artist,
                    onValueChange = onArtistChange,
                    locked = book.userEdits.artist != null,
                    sourceValue = book.remoteArtist,
                    suggestion = state.suggestions.forField(MetadataField.ARTIST),
                    onAcceptSuggestion = handleAcceptSuggestion,
                    onDismissSuggestion = onDismissSuggestion,
                )
            }
            item {
                EditField(
                    label = stringResource(MR.strings.edit_info_genres),
                    value = state.genres,
                    onValueChange = onGenresChange,
                    locked = book.userEdits.genre != null,
                    sourceValue = book.remoteGenre?.joinToString(", "),
                    suggestion = state.suggestions.forField(MetadataField.GENRE),
                    onAcceptSuggestion = handleAcceptSuggestion,
                    onDismissSuggestion = onDismissSuggestion,
                    supportingHint = stringResource(MR.strings.edit_info_genres_hint),
                )
            }
            item {
                StatusField(
                    status = state.status,
                    onStatusChange = onStatusChange,
                    locked = book.userEdits.status != null,
                    sourceValue = statusLabel(book.remoteStatus),
                    suggestion = state.suggestions.forField(MetadataField.STATUS),
                    onAcceptSuggestion = handleAcceptSuggestion,
                    onDismissSuggestion = onDismissSuggestion,
                )
            }
            item {
                EditField(
                    label = stringResource(MR.strings.edit_info_description),
                    value = state.description,
                    onValueChange = onDescriptionChange,
                    locked = book.userEdits.description != null,
                    sourceValue = book.remoteDescription,
                    suggestion = state.suggestions.forField(MetadataField.DESCRIPTION),
                    onAcceptSuggestion = handleAcceptSuggestion,
                    onDismissSuggestion = onDismissSuggestion,
                    singleLine = false,
                    minLines = 4,
                )
            }

            item {
                Button(
                    onClick = onSave,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(text = stringResource(MR.strings.action_save))
                }
            }

            if (book.userEdits.hasEdits) {
                item {
                    TextButton(
                        onClick = { showResetConfirm = true },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = stringResource(MR.strings.edit_info_reset_to_source),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        }
    }

    if (showResetConfirm) {
        AlertDialog(
            onDismissRequest = { showResetConfirm = false },
            text = { Text(text = stringResource(MR.strings.edit_info_reset_confirm)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showResetConfirm = false
                        onResetToSource()
                    },
                ) {
                    Text(text = stringResource(MR.strings.edit_info_reset_to_source))
                }
            },
            dismissButton = {
                TextButton(onClick = { showResetConfirm = false }) {
                    Text(text = stringResource(MR.strings.action_cancel))
                }
            },
        )
    }

    if (showDiscardConfirm) {
        AlertDialog(
            onDismissRequest = { showDiscardConfirm = false },
            title = { Text(text = stringResource(MR.strings.edit_info_discard_title)) },
            text = { Text(text = stringResource(MR.strings.edit_info_discard_message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDiscardConfirm = false
                        navigateUp()
                    },
                ) {
                    Text(text = stringResource(MR.strings.edit_info_discard))
                }
            },
            dismissButton = {
                TextButton(onClick = { showDiscardConfirm = false }) {
                    Text(text = stringResource(MR.strings.edit_info_keep_editing))
                }
            },
        )
    }

    if (state.searchOpen) {
        TrackerSearchDialog(
            state = state,
            onClose = onCloseSearch,
            onQueryChange = onSearchQueryChange,
            onSearch = onSearch,
            onFill = onFillFromResult,
        )
    }

    when (val aiFix = state.aiFix) {
        AiFixUiState.Idle -> Unit
        AiFixUiState.Working -> {
            AlertDialog(
                onDismissRequest = onAiFixDismiss,
                title = { Text(text = stringResource(MR.strings.ai_fix_with_ai)) },
                text = {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.medium),
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator()
                        Text(text = stringResource(MR.strings.ai_fix_working))
                    }
                },
                confirmButton = {},
                dismissButton = {
                    TextButton(onClick = onAiFixDismiss) {
                        Text(text = stringResource(MR.strings.action_cancel))
                    }
                },
            )
        }
        AiFixUiState.NeedsSetup -> {
            AlertDialog(
                onDismissRequest = onAiFixDismiss,
                title = { Text(text = stringResource(MR.strings.ai_fix_with_ai)) },
                text = { Text(text = stringResource(MR.strings.ai_fix_setup_hint)) },
                confirmButton = {
                    TextButton(onClick = onAiFixDismiss) {
                        Text(text = stringResource(MR.strings.action_ok))
                    }
                },
            )
        }
        AiFixUiState.NoSuggestions -> {
            AlertDialog(
                onDismissRequest = onAiFixDismiss,
                title = { Text(text = stringResource(MR.strings.ai_fix_with_ai)) },
                text = { Text(text = stringResource(MR.strings.ai_fix_no_suggestions)) },
                confirmButton = {
                    TextButton(onClick = onAiFixDismiss) {
                        Text(text = stringResource(MR.strings.action_ok))
                    }
                },
            )
        }
        AiFixUiState.TimedOut -> {
            AlertDialog(
                onDismissRequest = onAiFixDismiss,
                title = { Text(text = stringResource(MR.strings.ai_fix_with_ai)) },
                text = { Text(text = stringResource(MR.strings.ai_fix_timed_out)) },
                confirmButton = {
                    TextButton(onClick = onAiFixDismiss) {
                        Text(text = stringResource(MR.strings.action_ok))
                    }
                },
            )
        }
        is AiFixUiState.Failed -> {
            AlertDialog(
                onDismissRequest = onAiFixDismiss,
                title = { Text(text = stringResource(MR.strings.ai_fix_with_ai)) },
                text = {
                    Text(
                        text = aiFix.message?.let { stringResource(MR.strings.ai_fix_failed, it) }
                            ?: stringResource(MR.strings.ai_fix_failed_generic),
                    )
                },
                confirmButton = {
                    TextButton(onClick = onAiFixDismiss) {
                        Text(text = stringResource(MR.strings.action_ok))
                    }
                },
            )
        }
        is AiFixUiState.Review -> {
            AiFixReviewDialog(
                state = state,
                review = aiFix,
                onFieldToggled = onAiFixFieldToggled,
                onApply = onAiFixApply,
                onDismiss = onAiFixDismiss,
            )
        }
    }
}

/**
 * Per-field review of an AI metadata proposal: every proposed field shows
 * its current and suggested values with its own checkbox. Only checked
 * fields are filled into the form when the reader taps Apply — and even
 * then, nothing persists until the form's own Save.
 */
@Composable
private fun AiFixReviewDialog(
    state: MangaEditInfoScreen.State,
    review: AiFixUiState.Review,
    onFieldToggled: (MetadataField, Boolean) -> Unit,
    onApply: () -> Unit,
    onDismiss: () -> Unit,
) {
    val proposal = review.proposal
    data class FieldRow(
        val field: MetadataField,
        val label: String,
        val current: String,
        val suggested: String,
    )

    val rows = buildList {
        proposal.title?.let {
            add(FieldRow(MetadataField.TITLE, stringResource(MR.strings.title), state.title, it))
        }
        proposal.author?.let {
            add(FieldRow(MetadataField.AUTHOR, stringResource(MR.strings.author), state.author, it))
        }
        proposal.artist?.let {
            add(FieldRow(MetadataField.ARTIST, stringResource(MR.strings.artist), state.artist, it))
        }
        proposal.genres?.let {
            add(
                FieldRow(
                    MetadataField.GENRE,
                    stringResource(MR.strings.edit_info_genres),
                    state.genres,
                    it.joinToString(", "),
                ),
            )
        }
        proposal.status?.let {
            add(
                FieldRow(
                    MetadataField.STATUS,
                    stringResource(MR.strings.status),
                    statusLabel(state.status),
                    statusLabel(it),
                ),
            )
        }
        proposal.description?.let {
            add(
                FieldRow(
                    MetadataField.DESCRIPTION,
                    stringResource(MR.strings.edit_info_description),
                    state.description.truncatedForDisplay(singleLine = false),
                    it.truncatedForDisplay(singleLine = false),
                ),
            )
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(MR.strings.ai_fix_review_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.medium),
            ) {
                rows.forEach { row ->
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
                    ) {
                        Checkbox(
                            checked = row.field in review.selected,
                            onCheckedChange = { checked -> onFieldToggled(row.field, checked) },
                        )
                        Column(
                            verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.extraSmall),
                        ) {
                            Text(
                                text = row.label,
                                style = MaterialTheme.typography.titleSmall,
                            )
                            Text(
                                text = stringResource(MR.strings.ai_fix_current, row.current),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = stringResource(MR.strings.ai_fix_suggested, row.suggested),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onApply,
                enabled = review.selected.isNotEmpty(),
            ) {
                Text(text = stringResource(MR.strings.ai_fix_apply))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(MR.strings.action_cancel))
            }
        },
    )
}

private fun List<MetadataSuggestion>.forField(field: MetadataField): MetadataSuggestion? =
    firstOrNull { it.field == field }

/** The editable form fields only — search/suggestion state is not an edit. */
private data class EditFormSnapshot(
    val title: String,
    val author: String,
    val artist: String,
    val description: String,
    val genres: String,
    val status: Long,
)

private fun MangaEditInfoScreen.State.editFormSnapshot(): EditFormSnapshot = EditFormSnapshot(
    title = title,
    author = author,
    artist = artist,
    description = description,
    genres = genres,
    status = status,
)

@Composable
private fun EditField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    locked: Boolean,
    sourceValue: String?,
    suggestion: MetadataSuggestion?,
    onAcceptSuggestion: (MetadataSuggestion) -> Unit,
    onDismissSuggestion: (MetadataSuggestion) -> Unit,
    supportingHint: String? = null,
    singleLine: Boolean = true,
    minLines: Int = 1,
) {
    Column(verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.extraSmall)) {
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            label = { Text(text = label) },
            singleLine = singleLine,
            minLines = minLines,
            supportingText = {
                Column {
                    if (locked) {
                        Text(text = stringResource(MR.strings.edit_info_locked))
                        if (!sourceValue.isNullOrEmpty()) {
                            Text(
                                text = stringResource(
                                    MR.strings.edit_info_source_value,
                                    sourceValue.truncatedForDisplay(singleLine),
                                ),
                            )
                        }
                        Text(text = stringResource(MR.strings.edit_info_unlock_hint))
                    } else if (value.isNotEmpty() && value != (sourceValue ?: "")) {
                        Text(text = stringResource(MR.strings.edit_info_will_lock))
                    }
                    if (supportingHint != null) {
                        Text(text = supportingHint)
                    }
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )
        if (suggestion != null) {
            SuggestionCard(
                suggestion = suggestion,
                displayValue = suggestion.sourceValue?.truncatedForDisplay(singleLine),
                onAccept = { onAcceptSuggestion(suggestion) },
                onDismiss = { onDismissSuggestion(suggestion) },
            )
        }
    }
}

/** Long source texts (a full description) are capped in hints and suggestion cards. */
private fun String.truncatedForDisplay(singleLine: Boolean): String =
    if (singleLine || length <= 240) this else take(240) + "…"

/**
 * Inline status picker — deliberately no dropdown/popup here. The old
 * exposed-dropdown popup raced predictive-back dismissal and crashed
 * (IllegalStateException: "This input is not added to any dispatcher.");
 * a windowless chip row has no popup back input to race.
 */
@Composable
private fun StatusField(
    status: Long,
    onStatusChange: (Long) -> Unit,
    locked: Boolean,
    sourceValue: String,
    suggestion: MetadataSuggestion?,
    onAcceptSuggestion: (MetadataSuggestion) -> Unit,
    onDismissSuggestion: (MetadataSuggestion) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.extraSmall)) {
        Text(
            text = stringResource(MR.strings.status),
            style = MaterialTheme.typography.titleSmall,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
            verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.extraSmall),
        ) {
            STATUS_OPTIONS.forEach { (value, labelRes) ->
                FilterChip(
                    selected = status == value,
                    onClick = { onStatusChange(value) },
                    label = { Text(text = stringResource(labelRes)) },
                )
            }
        }
        Column {
            if (locked) {
                Text(
                    text = stringResource(MR.strings.edit_info_locked),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = stringResource(MR.strings.edit_info_source_value, sourceValue),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = stringResource(MR.strings.edit_info_unlock_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else if (statusLabel(status) != sourceValue) {
                Text(
                    text = stringResource(MR.strings.edit_info_will_lock),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (suggestion != null) {
            SuggestionCard(
                suggestion = suggestion,
                displayValue = suggestion.sourceValue?.toLongOrNull()?.let { statusLabel(it) },
                onAccept = { onAcceptSuggestion(suggestion) },
                onDismiss = { onDismissSuggestion(suggestion) },
            )
        }
    }
}

@Composable
private fun SuggestionCard(
    suggestion: MetadataSuggestion,
    displayValue: String? = suggestion.sourceValue,
    onAccept: () -> Unit,
    onDismiss: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        shape = MaterialTheme.shapes.small,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(MaterialTheme.padding.medium),
            verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.extraSmall),
        ) {
            Text(
                text = stringResource(
                    MR.strings.edit_info_suggestion,
                    displayValue ?: "",
                ),
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = stringResource(MR.strings.edit_info_suggestion_immediate),
                style = MaterialTheme.typography.bodySmall,
            )
            Row {
                TextButton(onClick = onAccept) {
                    Text(text = stringResource(MR.strings.edit_info_suggestion_accept))
                }
                TextButton(onClick = onDismiss) {
                    Text(text = stringResource(MR.strings.edit_info_suggestion_dismiss))
                }
            }
        }
    }
}

@Composable
private fun TrackerSearchDialog(
    state: MangaEditInfoScreen.State,
    onClose: () -> Unit,
    onQueryChange: (String) -> Unit,
    onSearch: () -> Unit,
    onFill: (MangaEditInfoScreen.SearchResult) -> Unit,
) {
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Scaffold(
            topBar = { scrollBehavior ->
                AppBar(
                    title = stringResource(MR.strings.edit_info_fill_from_tracker),
                    navigateUp = onClose,
                    scrollBehavior = scrollBehavior,
                )
            },
        ) { contentPadding ->
            Column(
                modifier = Modifier
                    .padding(contentPadding)
                    .padding(MaterialTheme.padding.medium),
                verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.medium),
            ) {
                if (!state.hasTrackers) {
                    Text(
                        text = stringResource(MR.strings.edit_info_search_no_trackers),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    text = stringResource(MR.strings.edit_info_search_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
                ) {
                    OutlinedTextField(
                        value = state.searchQuery,
                        onValueChange = onQueryChange,
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    Button(onClick = onSearch, enabled = !state.searching) {
                        Text(text = stringResource(MR.strings.action_search))
                    }
                }
                when {
                    state.searching -> CircularProgressIndicator()
                    state.searchDone && state.searchResults.isEmpty() -> {
                        Text(text = stringResource(MR.strings.no_results_found))
                    }
                    else -> {
                        // Tracker results first, MangaUpdates fill results after;
                        // when both are present, headers keep the two apart —
                        // only the MangaUpdates ones can fill genres.
                        val (fillResults, trackerResults) =
                            state.searchResults.partition { it.fromMangaUpdatesFill }
                        val grouped = trackerResults.isNotEmpty() && fillResults.isNotEmpty()
                        LazyColumn(
                            verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
                        ) {
                            if (grouped) {
                                item {
                                    Text(
                                        text = stringResource(MR.strings.edit_info_search_from_trackers),
                                        style = MaterialTheme.typography.titleSmall,
                                    )
                                }
                            }
                            items(trackerResults) { result ->
                                SearchResultRow(result = result, onFill = onFill)
                            }
                            if (grouped) {
                                item {
                                    Text(
                                        text = stringResource(MR.strings.edit_info_search_from_mangaupdates),
                                        style = MaterialTheme.typography.titleSmall,
                                    )
                                }
                            }
                            items(fillResults) { result ->
                                SearchResultRow(result = result, onFill = onFill)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchResultRow(
    result: MangaEditInfoScreen.SearchResult,
    onFill: (MangaEditInfoScreen.SearchResult) -> Unit,
) {
    Surface(
        onClick = { onFill(result) },
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(MaterialTheme.padding.small),
            horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
        ) {
            if (result.coverUrl.isNotEmpty()) {
                AsyncImage(
                    model = result.coverUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(width = 40.dp, height = 56.dp)
                        .clip(MaterialTheme.shapes.extraSmall),
                )
            }
            Column {
                Text(
                    text = result.title,
                    style = MaterialTheme.typography.titleSmall,
                )
                val byline = result.authors.joinToString(", ")
                if (byline.isNotEmpty()) {
                    Text(
                        text = byline,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (result.artists.isNotEmpty()) {
                    Text(
                        text = stringResource(MR.strings.artist) + ": " +
                            result.artists.joinToString(", "),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (result.summary.isNotEmpty()) {
                    Text(
                        text = result.summary,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 2,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = listOf(result.trackerName, result.type, result.publishingStatus)
                        .filter { it.isNotEmpty() }
                        .joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }
    }
}

private val STATUS_OPTIONS: List<Pair<Long, StringResource>> = listOf(
    SManga.UNKNOWN.toLong() to MR.strings.unknown,
    SManga.ONGOING.toLong() to MR.strings.ongoing,
    SManga.COMPLETED.toLong() to MR.strings.completed,
    SManga.LICENSED.toLong() to MR.strings.licensed,
    SManga.PUBLISHING_FINISHED.toLong() to MR.strings.publishing_finished,
    SManga.CANCELLED.toLong() to MR.strings.cancelled,
    SManga.ON_HIATUS.toLong() to MR.strings.on_hiatus,
)

@Composable
private fun statusLabel(status: Long): String {
    val res = STATUS_OPTIONS.firstOrNull { it.first == status }?.second ?: MR.strings.unknown
    return stringResource(res)
}
