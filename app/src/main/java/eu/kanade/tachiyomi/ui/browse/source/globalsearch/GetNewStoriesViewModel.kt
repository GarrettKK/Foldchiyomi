package eu.kanade.tachiyomi.ui.browse.source.globalsearch

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import eu.kanade.domain.family.FamilyModeGate
import eu.kanade.domain.source.interactor.GetSourceTags
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.presentation.components.RemoteAiConsent
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.util.system.isOnline
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import tachiyomi.domain.ai.AiConsentDeclined
import tachiyomi.domain.ai.VibeSearch
import tachiyomi.domain.history.interactor.GetHistory
import tachiyomi.domain.history.model.HistoryWithRelations
import tachiyomi.domain.manga.interactor.GetFavorites
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.*
import tachiyomi.i18n.MR

/**
 * Search VM for the Get New Stories tab. Subclasses [SearchViewModel] (rather than replacing
 * it) so the existing global-search machinery — including INTENT_SEARCH_FILTER deep links,
 * which still land on [GlobalSearchViewModel] — keeps working untouched. Scoping is done by
 * filtering the enabled sources through the shared source-tag system ([GetSourceTags]):
 * All / Manga / Comics chips map to [SourceFilter] cases here.
 */
@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
class GetNewStoriesViewModel(
    sourcePreferences: SourcePreferences,
    sourceManager: SourceManager,
    extensionManager: ExtensionManager,
    private val materializeTitle: NetworkToLocalManga,
    getManga: GetManga,
    private val getSourceTags: GetSourceTags,
    getHistory: GetHistory,
    private val getFavorites: GetFavorites,
    private val storefrontFeed: StorefrontFeed,
    private val context: Context,
    private val vibeSearch: VibeSearch,
    private val remoteAiConsent: RemoteAiConsent,
    familyModeGate: FamilyModeGate,
) : SearchViewModel(
    initialState = State(sourceFilter = SourceFilter.All),
    sourcePreferences = sourcePreferences,
    sourceManager = sourceManager,
    extensionManager = extensionManager,
    networkToLocalManga = materializeTitle,
    getManga = getManga,
    preferences = sourcePreferences,
    familyModeGate = familyModeGate,
) {

    /** Non-null view of the base class's gate for this screen's own flows. */
    private val gate: FamilyModeGate = familyModeGate

    /**
     * "Jump back in": recently read titles that were sampled but never kept — the
     * discovery screen's bridge to History. Local data only; tapping one opens its
     * details, where Keep lives.
     */
    val jumpBackIn: StateFlow<List<HistoryWithRelations>> = combine(
        getHistory.subscribe(""),
        gate.snapshot,
    ) { history, _ -> history }
        .map { history ->
            // Family Mode: blocked titles never resurface as "jump back in".
            gate.filterHistory(history)
                .filterNot { it.coverData.isMangaFavorite }
                .distinctBy { it.mangaId }
                .sortedByDescending { it.readAt }
                .take(JUMP_BACK_IN_LIMIT)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val storefrontRefresh = MutableStateFlow(0)

    private val sourceSettings = combine(
        sourcePreferences.enabledLanguages.changes(),
        sourcePreferences.disabledSources.changes(),
        sourcePreferences.hideInLibraryItems.changes(),
    ) { languages, disabled, hideOwned -> FeedSettings(languages, disabled, hideOwned) }

    @OptIn(ExperimentalCoroutinesApi::class)
    val storefront: StateFlow<StorefrontState> = combine(
        extensionManager.loadedExtensionsFlow,
        state.map { it.sourceFilter }.distinctUntilChanged(),
        sourceSettings,
        storefrontRefresh,
        gate.snapshot,
    ) { extensions, scope, settings, _, _ ->
        Triple(extensions.flatMap { it.sources }.filterIsInstance<CatalogueSource>(), scope, settings)
    }
        .flatMapLatest { (installed, scope, settings) ->
            flow {
                emit(StorefrontState())
                if (!context.isOnline()) {
                    emit(StorefrontState(loading = false, offline = true))
                    return@flow
                }
                val tags = getSourceTags.await()
                val eligible = installed.asSequence()
                    .filter { it.lang in settings.languages && it.id.toString() !in settings.disabled }
                    // Family Mode: the storefront only draws from approved sources.
                    .filter { gate.isSourceApproved(it.id) }
                    .filter {
                        when (scope) {
                            SourceFilter.All -> true
                            SourceFilter.PinnedOnly -> it.id.toString() in pinnedSources
                            SourceFilter.MangaOnly -> it.id in tags.mangaSourceIds
                            SourceFilter.ComicsOnly -> it.id in tags.comicsSourceIds
                        }
                    }
                    .distinctBy { it.id }
                    .sortedWith(compareBy({ it.id.toString() !in pinnedSources }, { it.id }))
                    .take(8)
                    .toList()
                val owned = if (settings.hideOwned) {
                    getFavorites.await().mapTo(mutableSetOf()) { it.source to it.url }
                } else {
                    emptySet()
                }
                emit(
                    StorefrontState(
                        // Family Mode: per-title filter on top of the approved-source gate.
                        titles = gate.filterNetworkVisible(storefrontFeed.load(eligible, owned)),
                        loading = false,
                    ),
                )
            }.catch {
                emit(StorefrontState(loading = false))
            }
        }
        .flowOn(Dispatchers.IO)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000, replayExpirationMillis = 0), StorefrontState())

    fun refreshStorefront() = storefrontRefresh.update { it + 1 }

    /**
     * Vibe search state for the Discover search row. [active] is the chip's
     * selected state; the actual AI call happens in [search] while active.
     */
    data class VibeUiState(
        val active: Boolean = false,
        val searching: Boolean = false,
        val showSetupHint: Boolean = false,
        val noSuggestions: Boolean = false,
    )

    private val _vibeState = MutableStateFlow(VibeUiState())
    val vibeState: StateFlow<VibeUiState> = _vibeState

    private var vibeJob: Job? = null
    private var lastVibeQuery: String? = null
    private var lastVibeTitles: List<String> = emptyList()

    /**
     * Toggles vibe search. With AI unavailable the chip does not arm: the UI
     * explains that AI has to be enabled with a key in Settings → AI first,
     * and nothing else happens.
     */
    fun onVibeSearchClick() {
        val current = _vibeState.value
        when {
            current.active -> _vibeState.update { it.copy(active = false, noSuggestions = false) }
            !vibeSearch.isAvailable -> _vibeState.update { it.copy(showSetupHint = true) }
            else -> _vibeState.update { it.copy(active = true, noSuggestions = false) }
        }
    }

    fun dismissVibeSetupHint() {
        _vibeState.update { it.copy(showSetupHint = false) }
    }

    /**
     * While vibe search is active, a search first asks the AI (through the
     * consent gate) for real titles matching the typed description, then
     * searches those titles across the sources like any other search.
     * Declining the consent prompt, an engine failure, or an answer with no
     * usable titles all fall back to the plain literal search — declining
     * sends nothing, ever.
     */
    override fun search() {
        val query = state.value.searchQuery
        if (!_vibeState.value.active || query.isNullOrBlank()) {
            super.search()
            return
        }

        // A filter change re-runs search() for the same description: reuse
        // the already-consented titles instead of prompting again.
        if (query == lastVibeQuery && lastVibeTitles.isNotEmpty()) {
            noteExternalSearch(query)
            searchQueries(lastVibeTitles)
            return
        }

        vibeJob?.cancel()
        vibeJob = viewModelScope.launch {
            _vibeState.update { it.copy(searching = true, noSuggestions = false) }
            try {
                val titles = vibeSearch.search(query) { destination, prompt ->
                    remoteAiConsent.authorize(destination, prompt, MR.strings.vibe_search_consent_title)
                }
                lastVibeQuery = query
                lastVibeTitles = titles
                if (titles.isEmpty()) {
                    _vibeState.update { it.copy(noSuggestions = true) }
                    super.search()
                } else {
                    noteExternalSearch(query)
                    searchQueries(titles)
                }
            } catch (e: AiConsentDeclined) {
                super.search()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                super.search()
            } finally {
                _vibeState.update { it.copy(searching = false) }
            }
        }
    }

    // Untapped recommendations are not inserted into the reader's database.
    suspend fun openStorefrontTitle(manga: Manga): Manga = materializeTitle(manga)

    private data class FeedSettings(
        val languages: Set<String>,
        val disabled: Set<String>,
        val hideOwned: Boolean,
    )

    override suspend fun getEnabledSources(): List<Source> {
        val tags = getSourceTags.await()
        return super.getEnabledSources()
            .filter { source ->
                when (state.value.sourceFilter) {
                    SourceFilter.All -> true
                    SourceFilter.PinnedOnly -> "${source.id}" in pinnedSources
                    SourceFilter.MangaOnly -> source.id in tags.mangaSourceIds
                    SourceFilter.ComicsOnly -> source.id in tags.comicsSourceIds
                }
            }
    }

    private companion object {
        const val JUMP_BACK_IN_LIMIT = 8
    }
}
