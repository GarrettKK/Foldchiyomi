package eu.kanade.tachiyomi.ui.manga.editinfo

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactoryKey
import dev.zacsweers.metrox.viewmodel.assistedMetroViewModel
import eu.kanade.presentation.components.RemoteAiConsent
import eu.kanade.presentation.manga.MangaEditInfoScreen
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.data.track.mangaupdates.MangaUpdatesFillSource
import eu.kanade.tachiyomi.data.track.mangaupdates.dto.MURecord
import eu.kanade.tachiyomi.source.model.SManga
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import mihon.core.metro.AppCoroutineScope
import tachiyomi.domain.ai.AiConsentDeclined
import tachiyomi.domain.ai.AiMetadataFixer
import tachiyomi.domain.ai.GEMINI_DESTINATION
import tachiyomi.domain.ai.MangaMetadataProposal
import tachiyomi.domain.ai.MangaMetadataSnapshot
import tachiyomi.domain.ai.MetadataFixResult
import tachiyomi.domain.manga.interactor.UpdateMangaUserEdits
import tachiyomi.i18n.*
import tachiyomi.i18n.MR
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUserEdits
import tachiyomi.domain.manga.model.MetadataField
import tachiyomi.domain.manga.model.MetadataSuggestion
import tachiyomi.domain.manga.model.pendingMetadataSuggestions

/**
 * Edit-info screen: the reader's own metadata layer for one book. What he saves here is
 * stored apart from the source's facts and locked per field — a source refresh updates
 * its own copy underneath and can never overwrite a field he set. Where a source value
 * has since moved away from one of his locked fields, it waits here as a suggestion he
 * can take or leave; nothing about it is applied on its own.
 */
class MangaEditInfoScreen(
    private val manga: Manga,
) : Screen() {
    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow

        val viewModel = assistedMetroViewModel<Model, Model.Factory> { create(manga = manga) }
        val state by viewModel.state.collectAsState()

        androidx.compose.runtime.LaunchedEffect(Unit) {
            viewModel.events.collect { event ->
                when (event) {
                    Event.Saved -> navigator.pop()
                }
            }
        }

        MangaEditInfoScreen(
            state = state,
            navigateUp = navigator::pop,
            onTitleChange = viewModel::onTitleChange,
            onAuthorChange = viewModel::onAuthorChange,
            onArtistChange = viewModel::onArtistChange,
            onDescriptionChange = viewModel::onDescriptionChange,
            onGenresChange = viewModel::onGenresChange,
            onStatusChange = viewModel::onStatusChange,
            onSave = viewModel::save,
            onAcceptSuggestion = viewModel::acceptSuggestion,
            onDismissSuggestion = viewModel::dismissSuggestion,
            onResetToSource = viewModel::resetToSource,
            onOpenSearch = viewModel::openSearch,
            onCloseSearch = viewModel::closeSearch,
            onSearchQueryChange = viewModel::onSearchQueryChange,
            onSearch = viewModel::search,
            onFillFromResult = viewModel::fillFromResult,
            onFixWithAi = viewModel::fixWithAi,
            onAiFixFieldToggled = viewModel::onAiFixFieldToggled,
            onAiFixApply = viewModel::applyAiFix,
            onAiFixDismiss = viewModel::dismissAiFix,
        )
    }

    @AssistedInject
    class Model(
        @Assisted private val manga: Manga,
        @AppCoroutineScope private val appScope: CoroutineScope,
        private val updateMangaUserEdits: UpdateMangaUserEdits,
        private val trackerManager: TrackerManager,
        private val mangaUpdatesFillSource: MangaUpdatesFillSource,
        private val aiMetadataFixer: AiMetadataFixer,
        private val remoteAiConsent: RemoteAiConsent,
    ) : ViewModel() {

        private val _events = Channel<Event>()
        val events = _events.receiveAsFlow()

        val state: StateFlow<State>
            field = MutableStateFlow(State.from(manga))

        @AssistedFactory
        @ManualViewModelAssistedFactoryKey
        @ContributesIntoMap(AppScope::class)
        interface Factory : ManualViewModelAssistedFactory {
            fun create(manga: Manga): Model
        }

        fun onTitleChange(value: String) = state.update { it.copy(title = value) }
        fun onAuthorChange(value: String) = state.update { it.copy(author = value) }
        fun onArtistChange(value: String) = state.update { it.copy(artist = value) }
        fun onDescriptionChange(value: String) = state.update { it.copy(description = value) }
        fun onGenresChange(value: String) = state.update { it.copy(genres = value) }
        fun onStatusChange(value: Long) = state.update { it.copy(status = value) }

        /**
         * Saves the form as his layer. A field whose text matches the source's value is
         * left unlocked (null) — it already shows that value and can keep following the
         * source; only a real difference becomes a lock.
         */
        fun save() {
            val current = state.value
            val book = current.manga
            // Clearing a field hands it back to the source, same as retyping the
            // source's value. Locks this save creates or changes are seeded with
            // the source's current value, so the disagreement he just made on
            // purpose doesn't immediately come back as a "suggestion"
            val edits = MangaUserEdits(
                title = current.title.trim()
                    .takeIf { it.isNotEmpty() && it != book.remoteTitle },
                author = current.author.trim()
                    .takeIf { it.isNotEmpty() && it != (book.remoteAuthor ?: "") },
                artist = current.artist.trim()
                    .takeIf { it.isNotEmpty() && it != (book.remoteArtist ?: "") },
                description = current.description.trim()
                    .takeIf { it.isNotEmpty() && it != (book.remoteDescription ?: "") },
                genre = current.genres.toGenreList()
                    .takeIf { it.isNotEmpty() && it != (book.remoteGenre ?: emptyList<String>()) },
                status = current.status.takeIf { it != book.remoteStatus },
                dismissedSuggestions = book.userEdits.dismissedSuggestions,
            ).seededAgainst(previous = book.userEdits, manga = book)
            appScope.launch {
                if (updateMangaUserEdits(book.id, edits)) {
                    _events.send(Event.Saved)
                }
            }
        }

        /** Takes a suggestion: the field's lock is released, so the source value shows. */
        fun acceptSuggestion(field: MetadataField) {
            val current = state.value
            val book = current.manga
            val newEdits = book.userEdits.withFieldCleared(field)
            appScope.launch {
                if (updateMangaUserEdits(book.id, newEdits)) {
                    val updated = book.withEdits(newEdits)
                    state.update {
                        State.from(updated).copy(
                            // Keep whatever he has typed into the other fields
                            title = if (field == MetadataField.TITLE) updated.title else it.title,
                            author = if (field == MetadataField.AUTHOR) updated.author.orEmpty() else it.author,
                            artist = if (field == MetadataField.ARTIST) updated.artist.orEmpty() else it.artist,
                            description = if (field == MetadataField.DESCRIPTION) {
                                updated.description.orEmpty()
                            } else {
                                it.description
                            },
                            genres = if (field == MetadataField.GENRE) {
                                updated.genre.orEmpty().joinToString(", ")
                            } else {
                                it.genres
                            },
                            status = if (field == MetadataField.STATUS) updated.status else it.status,
                            searchOpen = it.searchOpen,
                            searchQuery = it.searchQuery,
                            hasTrackers = it.hasTrackers,
                        )
                    }
                }
            }
        }

        /** Leaves a suggestion: the source value's hash is remembered, not re-offered. */
        fun dismissSuggestion(suggestion: MetadataSuggestion) {
            val current = state.value
            val book = current.manga
            val newEdits = book.userEdits.withDismissed(suggestion.field, suggestion.sourceValueHash)
            appScope.launch {
                if (updateMangaUserEdits(book.id, newEdits)) {
                    val updated = book.withEdits(newEdits)
                    state.update { it.copy(manga = updated, suggestions = updated.pendingMetadataSuggestions()) }
                }
            }
        }

        /** Throws his whole layer for this book away; the source's info shows again. */
        fun resetToSource() {
            val book = state.value.manga
            appScope.launch {
                if (updateMangaUserEdits(book.id, MangaUserEdits())) {
                    _events.send(Event.Saved)
                }
            }
        }

        fun openSearch() {
            state.update {
                it.copy(
                    searchOpen = true,
                    hasTrackers = trackerManager.loggedInTrackers().isNotEmpty(),
                )
            }
        }

        fun closeSearch() = state.update { it.copy(searchOpen = false) }

        fun onSearchQueryChange(value: String) = state.update { it.copy(searchQuery = value) }

        /**
         * Asks MangaUpdates and every signed-in tracker for matches. MangaUpdates
         * needs no sign-in, so it is always searched; it is also the one source
         * that carries genres, so a fill from it can fill the genres field —
         * tracker results never do (they have none, and an empty fill leaves the
         * field alone). Everything fills the form for him to review before
         * saving — searching alone changes nothing.
         */
        fun search() {
            val query = state.value.searchQuery.trim()
            if (query.isEmpty()) return
            state.update { it.copy(searching = true, searchResults = emptyList(), searchDone = false) }
            viewModelScope.launch {
                val mangaUpdatesDeferred = async {
                    // A MangaUpdates outage must not sink the tracker results,
                    // so its failure reads as "no matches from there".
                    runCatching { mangaUpdatesFillSource.search(query) }
                        .getOrDefault(emptyList())
                        .map { it.toFillSearchResult() }
                }
                val trackerResults = trackerManager.loggedInTrackers()
                    .map { tracker ->
                        async {
                            runCatching { tracker.search(query) }
                                .getOrDefault(emptyList())
                                .map { hit ->
                                    SearchResult(
                                        trackerName = tracker.name,
                                        title = hit.title,
                                        authors = hit.authors,
                                        artists = hit.artists,
                                        summary = hit.summary,
                                        publishingStatus = hit.publishing_status,
                                        coverUrl = hit.cover_url,
                                    )
                                }
                        }
                    }
                    .awaitAll()
                    .flatten()
                state.update {
                    it.copy(
                        searching = false,
                        searchResults = trackerResults + mangaUpdatesDeferred.await(),
                        searchDone = true,
                    )
                }
            }
        }

        fun fillFromResult(result: SearchResult) {
            state.update {
                it.copy(
                    searchOpen = false,
                    title = result.title.ifEmpty { it.title },
                    author = result.authors.joinToString(", ").ifEmpty { it.author },
                    artist = result.artists.joinToString(", ").ifEmpty { it.artist },
                    description = result.summary.ifEmpty { it.description },
                    genres = result.genres.joinToString(", ").ifEmpty { it.genres },
                    status = publishingStatusToMangaStatus(result.publishingStatus) ?: it.status,
                )
            }
        }

        private var aiFixJob: Job? = null

        /**
         * "Fix with AI": asks the cloud AI (through the consent gate) to
         * propose corrected metadata for the form's current values. The
         * proposal lands in [AiFixUiState.Review] — nothing is filled, let
         * alone saved, until the reader approves fields there and then
         * saves the form as usual. With AI unavailable the button only
         * explains the Settings → AI setup.
         */
        fun fixWithAi() {
            if (aiFixJob?.isActive == true) return
            if (!aiMetadataFixer.isAvailable) {
                state.update { it.copy(aiFix = AiFixUiState.NeedsSetup) }
                return
            }
            val current = state.value
            val snapshot = MangaMetadataSnapshot(
                title = current.title,
                author = current.author.ifBlank { null },
                artist = current.artist.ifBlank { null },
                description = current.description.ifBlank { null },
                genres = current.genres.toGenreList(),
                status = current.status,
            )
            aiFixJob = viewModelScope.launch {
                try {
                    // Consent FIRST, while no progress dialog is up: the
                    // consent dialog is hosted at the activity root, and the
                    // modal Working dialog — shown first — stacks in front
                    // of it, leaving its categories and Send button
                    // unreachable behind the spinner (the request then
                    // waits on a tap that can never land). Only once the
                    // reader has approved does Working appear, at the
                    // moment the send actually starts; propose() re-checks
                    // the approved selection through the consent gate
                    // before anything is sent.
                    val prompt = aiMetadataFixer.buildPrompt(snapshot)
                    val selected = remoteAiConsent.authorize(
                        GEMINI_DESTINATION,
                        prompt,
                        MR.strings.ai_fix_consent_title,
                    )
                    if (selected == null) {
                        state.update { it.copy(aiFix = AiFixUiState.Idle) }
                        return@launch
                    }
                    state.update { it.copy(aiFix = AiFixUiState.Working) }
                    val result = aiMetadataFixer.propose(snapshot) { _, _ -> selected }
                    state.update { it.copy(aiFix = result.toAiFixUiState()) }
                } catch (e: AiConsentDeclined) {
                    state.update { it.copy(aiFix = AiFixUiState.Idle) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    state.update { it.copy(aiFix = AiFixUiState.Failed(e.message)) }
                }
            }
        }

        fun onAiFixFieldToggled(field: MetadataField, checked: Boolean) {
            state.update {
                val review = it.aiFix as? AiFixUiState.Review ?: return@update it
                it.copy(
                    aiFix = review.copy(
                        selected = if (checked) review.selected + field else review.selected - field,
                    ),
                )
            }
        }

        fun dismissAiFix() {
            aiFixJob?.cancel()
            state.update { it.copy(aiFix = AiFixUiState.Idle) }
        }

        /**
         * Fills ONLY the fields the reader approved in the review dialog
         * into the form. Unapproved fields keep their form values, and
         * nothing persists until the form's own Save — the same contract
         * as a tracker fill.
         */
        fun applyAiFix() {
            val review = state.value.aiFix as? AiFixUiState.Review ?: return
            val proposal = review.proposal
            val selected = review.selected
            state.update {
                it.copy(
                    aiFix = AiFixUiState.Idle,
                    title = if (MetadataField.TITLE in selected) {
                        proposal.title ?: it.title
                    } else {
                        it.title
                    },
                    author = if (MetadataField.AUTHOR in selected) {
                        proposal.author ?: it.author
                    } else {
                        it.author
                    },
                    artist = if (MetadataField.ARTIST in selected) {
                        proposal.artist ?: it.artist
                    } else {
                        it.artist
                    },
                    description = if (MetadataField.DESCRIPTION in selected) {
                        proposal.description ?: it.description
                    } else {
                        it.description
                    },
                    genres = if (MetadataField.GENRE in selected) {
                        proposal.genres?.joinToString(", ") ?: it.genres
                    } else {
                        it.genres
                    },
                    status = if (MetadataField.STATUS in selected) {
                        proposal.status ?: it.status
                    } else {
                        it.status
                    },
                )
            }
        }
    }

    sealed interface Event {
        data object Saved : Event
    }

    /** Fix-with-AI flow state, rendered by the presentation screen. */
    sealed interface AiFixUiState {
        data object Idle : AiFixUiState
        data object Working : AiFixUiState
        data object NeedsSetup : AiFixUiState
        data object NoSuggestions : AiFixUiState
        data object TimedOut : AiFixUiState

        /** The request failed; [message] is the failure's own reason, when it has one. */
        data class Failed(val message: String?) : AiFixUiState

        /** A proposal awaiting per-field approval; [selected] starts as every proposed field. */
        data class Review(
            val proposal: MangaMetadataProposal,
            val selected: Set<MetadataField>,
        ) : AiFixUiState
    }

    @Immutable
    data class SearchResult(
        val trackerName: String,
        val title: String,
        val authors: List<String>,
        val artists: List<String>,
        val summary: String,
        val publishingStatus: String,
        val coverUrl: String,
        /** Only MangaUpdates supplies these; empty means "leave the field alone". */
        val genres: List<String> = emptyList(),
        /** MangaUpdates' series type (Manga/Manhwa/…), shown in the result row to help pick the right record. Display only — never filled or stored. */
        val type: String = "",
        /** True when this row came from the MangaUpdates fill source rather than a tracker, so the dialog can group the two apart. */
        val fromMangaUpdatesFill: Boolean = false,
    )

    @Immutable
    data class State(
        val manga: Manga,
        val title: String,
        val author: String,
        val artist: String,
        val description: String,
        val genres: String,
        val status: Long,
        val suggestions: List<MetadataSuggestion>,
        val searchOpen: Boolean = false,
        val searchQuery: String = "",
        val searching: Boolean = false,
        val searchDone: Boolean = false,
        val searchResults: List<SearchResult> = emptyList(),
        val hasTrackers: Boolean = false,
        val aiFix: AiFixUiState = AiFixUiState.Idle,
    ) {
        companion object {
            fun from(manga: Manga): State = State(
                manga = manga,
                title = manga.title,
                author = manga.author.orEmpty(),
                artist = manga.artist.orEmpty(),
                description = manga.description.orEmpty(),
                genres = manga.genre.orEmpty().joinToString(", "),
                status = manga.status,
                suggestions = manga.pendingMetadataSuggestions(),
                searchQuery = manga.title,
            )
        }
    }
}

/** This book with a new edits layer applied: the shown values follow from it. */
private fun Manga.withEdits(edits: MangaUserEdits): Manga = copy(
    userEdits = edits,
    title = edits.title ?: remoteTitle,
    author = edits.author ?: remoteAuthor,
    artist = edits.artist ?: remoteArtist,
    description = edits.description ?: remoteDescription,
    genre = edits.genre ?: remoteGenre,
    status = edits.status ?: remoteStatus,
)

private fun String.toGenreList(): List<String> =
    split(',').map { it.trim() }.filter { it.isNotEmpty() }.distinct()

/**
 * A MangaUpdates record in the dialog's fill shape. Its credits arrive typed
 * per person, so Author-typed names go to the author field and Artist-typed
 * names to the artist field — the two lists are never merged. The status is
 * free text ("2 Volumes (Complete) / …") and rides along verbatim; the form
 * fill maps it through the same text matcher the tracker fills use. The
 * record's release year is deliberately not carried — the app has nowhere to
 * store a year, so it is ignored here (Bryan's ruling, Nov 30, 2026). Title
 * and description reach this mapper already HTML-decoded by the fill source.
 */
internal fun MURecord.toFillSearchResult(): MangaEditInfoScreen.SearchResult =
    MangaEditInfoScreen.SearchResult(
        trackerName = "MangaUpdates",
        title = title.orEmpty(),
        authors = authors.filter { it.type == "Author" }.map { it.name },
        artists = authors.filter { it.type == "Artist" }.map { it.name },
        summary = description.orEmpty(),
        publishingStatus = status.orEmpty(),
        coverUrl = image?.url?.original.orEmpty(),
        genres = genres.map { it.genre },
        type = type.orEmpty(),
        fromMangaUpdatesFill = true,
    )

/**
 * How a finished fix request lands in the UI. A genuine empty proposal is
 * "no suggestions"; a failure keeps its own reason and must never be
 * mistaken for one.
 */
internal fun MetadataFixResult.toAiFixUiState(): MangaEditInfoScreen.AiFixUiState = when (this) {
    is MetadataFixResult.Success ->
        if (proposal.isEmpty) {
            MangaEditInfoScreen.AiFixUiState.NoSuggestions
        } else {
            MangaEditInfoScreen.AiFixUiState.Review(proposal, proposal.fields())
        }
    MetadataFixResult.TimedOut -> MangaEditInfoScreen.AiFixUiState.TimedOut
    is MetadataFixResult.Failed -> MangaEditInfoScreen.AiFixUiState.Failed(message)
}

/** Trackers describe status in their own words; map the common ones, else leave his. */
internal fun publishingStatusToMangaStatus(publishingStatus: String): Long? {
    val text = publishingStatus.lowercase()
    return when {
        "hiatus" in text -> SManga.ON_HIATUS.toLong()
        "cancel" in text -> SManga.CANCELLED.toLong()
        "finish" in text || "complet" in text || "ended" in text -> SManga.COMPLETED.toLong()
        "publish" in text || "ongoing" in text || "current" in text -> SManga.ONGOING.toLong()
        else -> null
    }
}
