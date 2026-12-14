package eu.kanade.tachiyomi.ui.library

import androidx.compose.runtime.Immutable
import androidx.compose.ui.util.fastAny
import androidx.compose.ui.util.fastFilter
import androidx.compose.ui.util.fastMap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import eu.kanade.core.util.fastFilterNot
import eu.kanade.domain.base.BasePreferences
import eu.kanade.domain.chapter.interactor.SetReadStatus
import eu.kanade.domain.family.FamilyModeGate
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.domain.source.interactor.GetSourceTags
import eu.kanade.domain.source.interactor.SourceTags
import eu.kanade.domain.source.interactor.isComicsChipMember
import eu.kanade.domain.source.interactor.isMangaChipMember
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.presentation.library.components.HomeChip
import eu.kanade.presentation.library.components.LibraryToolbarTitle
import eu.kanade.presentation.library.components.LibraryViewMode
import eu.kanade.presentation.library.components.ReadingStats
import eu.kanade.presentation.library.components.SeriesDetailSheetData
import eu.kanade.presentation.library.components.ShelfResumeInfo
import eu.kanade.presentation.library.components.buildSurroundingChapterRows
import eu.kanade.presentation.library.components.seriesProgressPercent
import eu.kanade.presentation.manga.DownloadAction
import eu.kanade.presentation.util.formatChapterNumber
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.download.DownloadCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.library.CategoryLayoutPreferences
import eu.kanade.tachiyomi.data.library.LayoutPreferenceStore
import eu.kanade.tachiyomi.data.library.LibraryFilter
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.util.chapter.getNextUnread
import eu.kanade.tachiyomi.util.removeCovers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.withContext
import mihon.core.common.utils.mutate
import mihon.core.metro.AppCoroutineScope
import mihon.domain.library.model.search.QueryNode
import mihon.feature.library.matches
import tachiyomi.core.common.preference.CheckboxState
import tachiyomi.core.common.preference.TriState
import tachiyomi.core.common.preference.getAndSet
import tachiyomi.core.common.util.lang.SubscriberGate
import tachiyomi.core.common.util.lang.compareToWithCollator
import tachiyomi.core.common.util.lang.pausedWhileUnsubscribed
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.SetMangaCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.chapter.interactor.GetBookmarkedChaptersByMangaId
import tachiyomi.domain.chapter.interactor.GetChapter
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.history.interactor.GetHistory
import tachiyomi.domain.history.interactor.GetNextChapters
import tachiyomi.domain.history.model.HistoryWithRelations
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.library.model.LibrarySort
import tachiyomi.domain.library.model.isHot
import tachiyomi.domain.library.model.isUpdateSoon
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.manga.model.applyFilter
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.track.interactor.GetTracksPerManga
import tachiyomi.domain.track.model.Track
import tachiyomi.source.local.isLocal
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random
import kotlin.time.Duration.Companion.seconds

@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
class LibraryViewModel(
    @AppCoroutineScope private val appScope: CoroutineScope,
    private val getLibraryManga: GetLibraryManga,
    private val getCategories: GetCategories,
    private val getTracksPerManga: GetTracksPerManga,
    private val getNextChapters: GetNextChapters,
    private val getChaptersByMangaId: GetChaptersByMangaId,
    private val getBookmarkedChaptersByMangaId: GetBookmarkedChaptersByMangaId,
    private val setReadStatus: SetReadStatus,
    private val updateManga: UpdateManga,
    private val setMangaCategories: SetMangaCategories,
    private val preferences: BasePreferences,
    private val libraryPreferences: LibraryPreferences,
    private val coverCache: CoverCache,
    private val sourceManager: SourceManager,
    private val downloadManager: DownloadManager,
    private val downloadCache: DownloadCache,
    private val trackerManager: TrackerManager,
    private val layoutPreferences: LayoutPreferenceStore,
    private val getHistory: GetHistory,
    private val getChapter: GetChapter,
    private val uiPreferences: UiPreferences,
    private val getSourceTags: GetSourceTags,
    private val familyModeGate: FamilyModeGate,
) : ViewModel() {

    /** Live Family Mode state for the Library header chip. */
    val familyModeEnabled: StateFlow<Boolean> = familyModeGate.snapshot
        .map { it.config.enabled }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), familyModeGate.isEnabled())

    private val subscriberGate = SubscriberGate()

    private val searchQuery = MutableStateFlow<String?>(null)

    /**
     * Whether books in hidden categories are revealed. Session-only on purpose: it
     * lives in this ViewModel's memory, is never written to a preference, and closing
     * the app conceals them again.
     */
    private val showHiddenCategories = MutableStateFlow(false)

    private val selection = MutableStateFlow(emptySet</* Manga */ Long>())

    private val dialog = MutableStateFlow<Dialog?>(null)

    private val activeCategoryIndex = MutableStateFlow(libraryPreferences.lastUsedCategory.get())

    private val homeChip = MutableStateFlow(HomeChip.All)

    private val homeViewMode = MutableStateFlow(LibraryViewMode.Grid)

    private val activeShelfIndex = MutableStateFlow(0)

    private val detailSheetData = MutableStateFlow<SeriesDetailSheetData?>(null)

    private var detailLoadJob: Job? = null

    /**
     * Continue Reading history, Family-Mode filtered before it can reach the
     * home surface: blocked titles never appear (cover, title, or count).
     * Re-emits whenever the gate snapshot changes, so toggling Family Mode
     * while the Library is open re-filters immediately.
     */
    private val continueReadingHistory = combine(
        getHistory.subscribe(""),
        familyModeGate.snapshot,
    ) { history, _ -> history }
        .map { familyModeGate.filterHistory(it) }

    /**
     * "Your reading, gently" stats for Library Home, from gate-filtered
     * per-chapter history (see [readingStatsFlow]). Null until the first
     * computation lands, and null whenever there is no reading in the window.
     */
    private val readingStats: StateFlow<ReadingStats?> = readingStatsFlow(
        getHistory = getHistory,
        getLibraryManga = getLibraryManga,
        getChapter = getChapter,
        familyModeGate = familyModeGate,
    ).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    fun dismissExtensionTrackPromo() {
        uiPreferences.extensionTrackPromoDismissed.set(true)
    }

    private val homeData = combine(
        uiPreferences.libraryHomeEnabled.changes(),
        homeChip,
        getSourceTags.subscribe(),
        libraryPreferences.magazineMangaIds.changes(),
        continueReadingHistory,
    ) { enabled, chip, tags, magazineIds, history ->
        HomeData(
            enabled = enabled,
            chip = chip,
            comicsSourceIds = tags.comicsSourceIds,
            mangaSourceIds = tags.mangaSourceIds,
            magazineIds = magazineIds.mapNotNullTo(mutableSetOf()) { it.toLongOrNull() },
            continueReading = history
                .sortedByDescending { it.readAt }
                .take(CONTINUE_READING_LIMIT),
        )
    }
        .map { data ->
            // The card's "p. N" comes from the history query itself, which
            // projects each chapter's last page read — no per-item chapter
            // reads on the rail's data path.
            data.copy(
                continueReadingPages = data.continueReading.associate { entry ->
                    entry.mangaId to entry.lastPageRead
                },
            )
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), HomeData())

    /**
     * True cover aspects (width / height) learned from Coil loads this session, keyed by manga id.
     * In-memory only; an item's aspect is never re-measured once learned.
     */
    private val coverAspectCache = ConcurrentHashMap<Long, Float>()

    fun learnedCoverAspect(mangaId: Long): Float? = coverAspectCache[mangaId]

    fun onCoverAspectLearned(mangaId: Long, aspect: Float) {
        if (aspect > 0f) {
            coverAspectCache.putIfAbsent(mangaId, aspect)
        }
    }

    private val displayPreferences = combine(
        libraryPreferences.categoryTabs.changes(),
        libraryPreferences.categoryNumberOfItems.changes(),
        libraryPreferences.showContinueReadingButton.changes(),
        ::DisplayPreferences,
    )

    private val library = combine(
        searchQuery.debounce(0.25.seconds),
        getCategories.subscribe(),
        getFavoritesFlow(),
        combine(getTracksPerManga.subscribe(), trackerManager.loggedInTrackersFlow(), ::Pair),
        getLibraryItemPreferencesFlow(),
    ) { query, categories, favorites, (tracksMap, trackers), itemPreferences ->
        val search = query?.takeIf { it.isNotEmpty() }?.let(QueryNode::from)
        val matching = if (search == null) favorites else favorites.filter { search.matches(it) }
        val data = LibraryData(
            isInitialized = true,
            showSystemCategory = matching.any { Category.UNCATEGORIZED_ID in it.libraryManga.categories },
            categories = categories,
            favorites = matching,
            tracksMap = tracksMap,
            loggedInTrackerIds = trackers.mapTo(mutableSetOf()) { it.id },
        )
        Triple(data, itemPreferences, query != null)
    }
        .let { rawLibrary ->
            combine(rawLibrary, showHiddenCategories, layoutPreferences.categoryChanges) { (data, itemPreferences, searching), showHidden, snapshot ->
                val visible = data.applyHiddenFilter(showHidden)
                val default = layoutPreferences.category(snapshot, null)
                val byCategory = visible.categories.associateWith { category ->
                    if (searching) default else layoutPreferences.category(snapshot, category)
                }
                val grouped = visible.favorites.applyGrouping(visible.categories, visible.showSystemCategory)

                val displayed = (grouped + (null to visible.favorites)).mapValues { (category, items) ->
                    val settings = byCategory[category] ?: default
                    items.applyFilters(
                        visible.tracksMap,
                        settings.trackerFilters.filterKeys { it in visible.loggedInTrackerIds },
                        itemPreferences,
                        settings.filters,
                    )
                }.applySort(visible.tracksMap, visible.loggedInTrackerIds) { byCategory[it] ?: default }

                fun CategoryLayoutPreferences.hasFilters(): Boolean =
                    filters.any { (filter, value) ->
                        value != TriState.DISABLED &&
                            (filter != LibraryFilter.CustomInterval || itemPreferences.skipOutsideReleasePeriod)
                    } || trackerFilters.any { (id, value) -> id in visible.loggedInTrackerIds && value != TriState.DISABLED }

                Library(
                    data = visible,
                    groupedFavorites = grouped.keys.associateWith { displayed.getValue(it) },
                    homeIds = displayed.getValue(null),
                    filteredCategories = byCategory.filterValues { it.hasFilters() }.keys,
                    hasDefaultFilters = default.hasFilters(),
                )
            }
        }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope + subscriberGate, SharingStarted.Eagerly, null)

    private val homeProjection: StateFlow<HomeProjection> = combine(
        library,
        homeData,
    ) { library, home ->
        computeHomeProjection(
            favoritesById = library?.data?.favoritesById.orEmpty(),
            homeIds = library?.homeIds.orEmpty(),
            showHiddenCategories = library?.data?.showHiddenCategories == true,
            chip = home.chip,
            magazineIds = home.magazineIds,
            comicsSourceIds = home.comicsSourceIds,
            mangaSourceIds = home.mangaSourceIds,
            continueReading = home.continueReading,
        )
    }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope + subscriberGate, subscriberGate.whileSubscribed(5.seconds), HomeProjection())

    private val baseState: StateFlow<State> = combine(
        library,
        combine(searchQuery, selection, dialog, ::Triple),
        combine(activeCategoryIndex, displayPreferences, ::Pair),
        combine(homeData, homeProjection, ::Pair),
        combine(homeViewMode, activeShelfIndex, detailSheetData, ::Triple),
    ) { library, (searchQuery, selection, dialog), (activeCategoryIndex, display), (home, projection), (viewMode, shelfIndex, detailData) ->
        State(
            isLoading = library == null,
            searchQuery = searchQuery,
            selection = selection,
            hasDefaultFilters = library?.hasDefaultFilters == true,
            filteredCategories = library?.filteredCategories.orEmpty(),
            showCategoryTabs = display.showCategoryTabs,
            showMangaCount = display.showMangaCount,
            showMangaContinueButton = display.showMangaContinueButton,
            dialog = dialog,
            libraryData = library?.data ?: LibraryData(),
            activeCategoryIndex = activeCategoryIndex,
            groupedFavorites = library?.groupedFavorites.orEmpty(),
            homeEnabled = home.enabled,
            homeChip = home.chip,
            homeChipCounts = projection.homeChipCounts,
            homeTotalTitles = projection.orderedHomeItems.size,
            homeItems = projection.homeItems,
            magazineItems = projection.magazineItems,
            magazineIds = home.magazineIds,
            comicsSourceIds = home.comicsSourceIds,
            continueReading = projection.continueReading,
            continueReadingPages = home.continueReadingPages,
            continueReadingProgress = projection.continueReadingProgress,
            homeViewMode = viewMode,
            activeShelfIndex = shelfIndex,
            detailSheetData = detailData,
            shelfResumeInfo = projection.shelfResumeInfo,
        )
    }
        .stateIn(viewModelScope + subscriberGate, subscriberGate.whileSubscribed(5.seconds), State())

    val state: StateFlow<State> = combine(
        baseState,
        readingStats,
        uiPreferences.extensionTrackPromoDismissed.changes(),
    ) { base, stats, promoDismissed ->
        base.copy(
            readingStats = stats,
            extensionTrackPromoDismissed = promoDismissed,
        )
    }
        .stateIn(viewModelScope + subscriberGate, subscriberGate.whileSubscribed(5.seconds), State())

    private data class DisplayPreferences(
        val showCategoryTabs: Boolean,
        val showMangaCount: Boolean,
        val showMangaContinueButton: Boolean,
    )

    private data class Library(
        val data: LibraryData,
        val groupedFavorites: Map<Category, List</* LibraryItem */ Long>>,
        val homeIds: List<Long>,
        val filteredCategories: Set<Category>,
        val hasDefaultFilters: Boolean,
    )

    internal data class HomeProjection(
        val orderedHomeItems: List<LibraryItem> = emptyList(),
        val magazineItems: List<LibraryItem> = emptyList(),
        val homeItems: List<LibraryItem> = emptyList(),
        val homeChipCounts: Map<HomeChip, Int> = emptyMap(),
        val continueReading: List<HistoryWithRelations> = emptyList(),
        val continueReadingProgress: Map<Long, Int> = emptyMap(),
        val shelfResumeInfo: Map<Long, ShelfResumeInfo> = emptyMap(),
    )

    internal companion object {
        const val CONTINUE_READING_LIMIT = 12

        internal fun computeHomeProjection(
            favoritesById: Map<Long, LibraryItem>,
            homeIds: List<Long>,
            showHiddenCategories: Boolean,
            chip: HomeChip,
            magazineIds: Set<Long>,
            comicsSourceIds: Set<Long>,
            mangaSourceIds: Set<Long>,
            continueReading: List<HistoryWithRelations>,
        ): HomeProjection {
            val orderedHomeItems = homeIds.mapNotNull { favoritesById[it] }
            val orderedHomeIds = homeIds.toHashSet()
            val magazineItems = orderedHomeItems.filter { it.id in magazineIds }
            val nonMagazineItems = orderedHomeItems.filter { it.id !in magazineIds }
            // One shared classification predicate for filtering and counts alike
            // (see LibraryChipClassification), so the two can never disagree.
            val sourceTags = SourceTags(
                comicsSourceIds = comicsSourceIds,
                mangaSourceIds = mangaSourceIds,
            )
            val homeItems = when (chip) {
                HomeChip.All -> nonMagazineItems
                HomeChip.Manga -> nonMagazineItems.filter {
                    it.libraryManga.isMangaChipMember(sourceTags)
                }
                HomeChip.Comics -> nonMagazineItems.filter {
                    it.libraryManga.isComicsChipMember(sourceTags)
                }
                // The Magazines chip filters the home list to magazine titles — the
                // same list the "Your Magazines" section shows.
                HomeChip.Magazines -> magazineItems
                HomeChip.Hot -> orderedHomeItems.filter { it.badges.isHot }
                HomeChip.UpdateSoon -> orderedHomeItems.filter { it.badges.isUpdateSoon }
            }
            // Live chip counts from the same lists the chips filter to, so a count
            // can never disagree with what tapping the chip shows.
            val homeChipCounts = mapOf(
                HomeChip.All to nonMagazineItems.size,
                HomeChip.Manga to nonMagazineItems.count {
                    it.libraryManga.isMangaChipMember(sourceTags)
                },
                HomeChip.Comics to nonMagazineItems.count {
                    it.libraryManga.isComicsChipMember(sourceTags)
                },
                HomeChip.Magazines to magazineItems.size,
                HomeChip.Hot to orderedHomeItems.count { it.badges.isHot },
                HomeChip.UpdateSoon to orderedHomeItems.count { it.badges.isUpdateSoon },
            )
            val shelfResumeInfoByManga = buildMap {
                continueReading.forEach { entry ->
                    if (entry.chapterNumber >= 0.0) {
                        put(
                            entry.mangaId,
                            ShelfResumeInfo(
                                chapterLabel = "Ch. ${formatChapterNumber(entry.chapterNumber)}",
                                isNextUp = false,
                            ),
                        )
                    }
                }
                favoritesById.forEach { (mangaId, item) ->
                    if (mangaId !in this && item.libraryManga.hasStarted && item.libraryManga.unreadCount > 0) {
                        put(
                            mangaId,
                            ShelfResumeInfo(
                                chapterLabel = "${item.libraryManga.unreadCount} unread",
                                isNextUp = true,
                            ),
                        )
                    }
                }
            }
            val visibleContinueReading = if (showHiddenCategories) {
                continueReading
            } else {
                continueReading.filter { it.mangaId in orderedHomeIds }
            }
            val continueReadingProgress = continueReading.mapNotNull { entry ->
                val libraryManga = favoritesById[entry.mangaId]?.libraryManga ?: return@mapNotNull null
                val percent = seriesProgressPercent(
                    readCount = libraryManga.readCount,
                    totalChapters = libraryManga.totalChapters,
                ) ?: return@mapNotNull null
                entry.mangaId to percent
            }.toMap()

            return HomeProjection(
                orderedHomeItems = orderedHomeItems,
                magazineItems = magazineItems,
                homeItems = homeItems,
                homeChipCounts = homeChipCounts,
                continueReading = visibleContinueReading,
                continueReadingProgress = continueReadingProgress,
                shelfResumeInfo = shelfResumeInfoByManga,
            )
        }
    }

    /**
     * Takes the books whose categories are all hidden out of the library: the list,
     * the category tabs and library search (which runs on this same list) all stop
     * showing them. A book in no category, or in any visible one, stays. History and
     * Updates read from their own queries and are untouched — hiding is a library
     * view tidy-up, not a lock.
     */
    private fun LibraryData.applyHiddenFilter(showHidden: Boolean): LibraryData {
        val hiddenIds = categories.filter { it.isHidden }.mapTo(mutableSetOf()) { it.id }
        if (hiddenIds.isEmpty()) {
            return copy(hasAnyFavorites = favorites.isNotEmpty())
        }
        if (showHidden) {
            return copy(
                hasHiddenCategories = true,
                showHiddenCategories = true,
                hasAnyFavorites = favorites.isNotEmpty(),
            )
        }
        val visible = favorites.filter { item ->
            val own = item.libraryManga.categories.filter { it != Category.UNCATEGORIZED_ID }
            own.isEmpty() || own.any { it !in hiddenIds }
        }
        return copy(
            favorites = visible,
            categories = categories.filter { !it.isHidden },
            showSystemCategory = visible.any { it.libraryManga.categories.contains(0) },
            hasHiddenCategories = true,
            hasAnyFavorites = favorites.isNotEmpty(),
        )
    }

    private fun List<LibraryItem>.applyFilters(
        trackMap: Map<Long, List<Track>>,
        trackingFilter: Map<Long, TriState>,
        preferences: ItemPreferences,
        filters: Map<LibraryFilter, TriState>,
    ): List<LibraryItem> {
        val downloadedOnly = preferences.globalFilterDownloaded
        val skipOutsideReleasePeriod = preferences.skipOutsideReleasePeriod
        val filterDownloaded = if (downloadedOnly) TriState.ENABLED_IS else filters.getValue(LibraryFilter.Downloaded)
        val filterUnread = filters.getValue(LibraryFilter.Unread)
        val filterStarted = filters.getValue(LibraryFilter.Started)
        val filterBookmarked = filters.getValue(LibraryFilter.Bookmarked)
        val filterCompleted = filters.getValue(LibraryFilter.Completed)
        val filterIntervalCustom = filters.getValue(LibraryFilter.CustomInterval)

        val isNotLoggedInAnyTrack = trackingFilter.isEmpty()

        val excludedTracks = trackingFilter.mapNotNull { if (it.value == TriState.ENABLED_NOT) it.key else null }
        val includedTracks = trackingFilter.mapNotNull { if (it.value == TriState.ENABLED_IS) it.key else null }
        val trackFiltersIsIgnored = includedTracks.isEmpty() && excludedTracks.isEmpty()

        val filterFnDownloaded: (LibraryItem) -> Boolean = {
            applyFilter(filterDownloaded) { it.isLocal || it.downloadCount > 0 }
        }

        val filterFnUnread: (LibraryItem) -> Boolean = {
            applyFilter(filterUnread) { it.libraryManga.unreadCount > 0 }
        }

        val filterFnStarted: (LibraryItem) -> Boolean = {
            applyFilter(filterStarted) { it.libraryManga.hasStarted }
        }

        val filterFnBookmarked: (LibraryItem) -> Boolean = {
            applyFilter(filterBookmarked) { it.libraryManga.hasBookmarks }
        }

        val filterFnCompleted: (LibraryItem) -> Boolean = {
            applyFilter(filterCompleted) { it.libraryManga.manga.status.toInt() == SManga.COMPLETED }
        }

        val filterFnIntervalCustom: (LibraryItem) -> Boolean = {
            if (skipOutsideReleasePeriod) {
                applyFilter(filterIntervalCustom) { it.libraryManga.manga.fetchInterval < 0 }
            } else {
                true
            }
        }

        val filterFnTracking: (LibraryItem) -> Boolean = tracking@{ item ->
            if (isNotLoggedInAnyTrack || trackFiltersIsIgnored) return@tracking true

            val mangaTracks = trackMap[item.id].orEmpty().map { it.trackerId }

            val isExcluded = excludedTracks.isNotEmpty() && mangaTracks.fastAny { it in excludedTracks }
            val isIncluded = includedTracks.isEmpty() || mangaTracks.fastAny { it in includedTracks }

            !isExcluded && isIncluded
        }

        return fastFilter {
            filterFnDownloaded(it) &&
                filterFnUnread(it) &&
                filterFnStarted(it) &&
                filterFnBookmarked(it) &&
                filterFnCompleted(it) &&
                filterFnIntervalCustom(it) &&
                filterFnTracking(it)
        }
    }

    private fun List<LibraryItem>.applyGrouping(
        categories: List<Category>,
        showSystemCategory: Boolean,
    ): Map<Category, List<LibraryItem>> {
        val groupCache = mutableMapOf<Long, MutableList<LibraryItem>>()
        forEach { item ->
            item.libraryManga.categories.forEach { categoryId ->
                groupCache.getOrPut(categoryId) { mutableListOf() }.add(item)
            }
        }
        return categories.filter { showSystemCategory || !it.isSystemCategory }
            .associateWith { groupCache[it.id]?.toList().orEmpty() }
    }

    private fun Map<Category?, List<LibraryItem>>.applySort(
        trackMap: Map<Long, List<Track>>,
        loggedInTrackerIds: Set<Long>,
        settingsFor: (Category?) -> CategoryLayoutPreferences,
    ): Map<Category?, List<Long>> {
        // The collator already ignores case, and lowercasing on every comparison is slow on large libraries
        val sortAlphabetically: (LibraryItem, LibraryItem) -> Int = { manga1, manga2 ->
            manga1.libraryManga.manga.title.compareToWithCollator(manga2.libraryManga.manga.title)
        }

        // Books missing the credit sort after those that have it, in both
        // directions: the direction is applied inside, so the caller's reversed()
        // must not run for these types (it would flip the missing ones to the top)
        fun compareCredits(a: String?, b: String?, ascending: Boolean): Int {
            val aMissing = a.isNullOrBlank()
            val bMissing = b.isNullOrBlank()
            return when {
                aMissing && bMissing -> 0
                aMissing -> 1
                bMissing -> -1
                else -> a!!.compareToWithCollator(b!!).let { if (ascending) it else -it }
            }
        }

        val defaultTrackerScoreSortValue = -1.0
        val trackerScores by lazy {
            val trackerMap = trackerManager.getAll(loggedInTrackerIds).associateBy { e -> e.id }
            trackMap.mapValues { entry ->
                when {
                    entry.value.isEmpty() -> null
                    else ->
                        entry.value
                            .mapNotNull { trackerMap[it.trackerId]?.get10PointScore(it) }
                            .average()
                }
            }
        }

        fun LibrarySort.comparator(): Comparator<LibraryItem> = Comparator { manga1, manga2 ->
            when (this.type) {
                LibrarySort.Type.Alphabetical -> {
                    sortAlphabetically(manga1, manga2)
                }
                LibrarySort.Type.LastRead -> {
                    manga1.libraryManga.lastRead.compareTo(manga2.libraryManga.lastRead)
                }
                LibrarySort.Type.LastUpdate -> {
                    manga1.libraryManga.manga.lastUpdate.compareTo(manga2.libraryManga.manga.lastUpdate)
                }
                LibrarySort.Type.UnreadCount -> when {
                    // Ensure unread content comes first
                    manga1.libraryManga.unreadCount == manga2.libraryManga.unreadCount -> 0
                    manga1.libraryManga.unreadCount == 0L -> if (this.isAscending) 1 else -1
                    manga2.libraryManga.unreadCount == 0L -> if (this.isAscending) -1 else 1
                    else -> manga1.libraryManga.unreadCount.compareTo(manga2.libraryManga.unreadCount)
                }
                LibrarySort.Type.TotalChapters -> {
                    manga1.libraryManga.totalChapters.compareTo(manga2.libraryManga.totalChapters)
                }
                LibrarySort.Type.LatestChapter -> {
                    manga1.libraryManga.latestUpload.compareTo(manga2.libraryManga.latestUpload)
                }
                LibrarySort.Type.ChapterFetchDate -> {
                    manga1.libraryManga.chapterFetchedAt.compareTo(manga2.libraryManga.chapterFetchedAt)
                }
                LibrarySort.Type.DateAdded -> {
                    compareValues(manga1.libraryManga.manga.favoriteAt, manga2.libraryManga.manga.favoriteAt)
                }
                LibrarySort.Type.Author -> {
                    compareCredits(
                        manga1.libraryManga.manga.author,
                        manga2.libraryManga.manga.author,
                        this.isAscending,
                    )
                }
                LibrarySort.Type.Artist -> {
                    compareCredits(
                        manga1.libraryManga.manga.artist,
                        manga2.libraryManga.manga.artist,
                        this.isAscending,
                    )
                }
                LibrarySort.Type.TrackerMean -> {
                    val item1Score = trackerScores[manga1.id] ?: defaultTrackerScoreSortValue
                    val item2Score = trackerScores[manga2.id] ?: defaultTrackerScoreSortValue
                    item1Score.compareTo(item2Score)
                }
                LibrarySort.Type.Random -> {
                    error("Why Are We Still Here? Just To Suffer?")
                }
            }
        }

        return mapValues { (category, items) ->
            val settings = settingsFor(category)
            val sort = settings.sort
            if (sort.type == LibrarySort.Type.Random) {
                return@mapValues items.shuffled(Random(settings.randomSeed)).map { it.id }
            }

            val comparator = sort.comparator()
                .let {
                    if (
                        sort.isAscending ||
                        sort.type is LibrarySort.Type.Author ||
                        sort.type is LibrarySort.Type.Artist
                    ) {
                        it
                    } else {
                        it.reversed()
                    }
                }
                .thenComparator(sortAlphabetically)

            items.sortedWith(comparator).map { it.id }
        }
    }

    private fun getLibraryItemPreferencesFlow(): Flow<ItemPreferences> {
        return combine(
            libraryPreferences.downloadBadge.changes(),
            libraryPreferences.unreadBadge.changes(),
            libraryPreferences.localBadge.changes(),
            libraryPreferences.languageBadge.changes(),
            libraryPreferences.autoUpdateMangaRestrictions.changes(),

            preferences.downloadedOnly.changes(),
        ) {
            ItemPreferences(
                downloadBadge = it[0] as Boolean,
                unreadBadge = it[1] as Boolean,
                localBadge = it[2] as Boolean,
                languageBadge = it[3] as Boolean,
                skipOutsideReleasePeriod = LibraryPreferences.MANGA_OUTSIDE_RELEASE_PERIOD in (it[4] as Set<*>),
                globalFilterDownloaded = it[5] as Boolean,
            )
        }
    }

    private fun getFavoritesFlow(): Flow<List<LibraryItem>> {
        return combine(
            // Family Mode: ineligible titles are removed completely at this
            // funnel, so Library, Shelf, home grid, and counts never see them.
            // The gate snapshot is a combine input so toggling the mode
            // re-filters the already-loaded library immediately.
            getLibraryManga.subscribe()
                .map { list ->
                    if (familyModeGate.isEnabled()) {
                        list.filter { familyModeGate.isVisible(it.manga) }
                    } else {
                        list
                    }
                },
            getLibraryItemPreferencesFlow(),
            downloadCache.changes.pausedWhileUnsubscribed(),
            familyModeGate.snapshot,
        ) { libraryManga, preferences, _, _ ->
            val sources = libraryManga
                .mapTo(mutableSetOf()) { it.manga.source }
                .associateWith { sourceManager.getOrStub(it) }
            val downloadCounts = downloadManager.getDownloadCounts(libraryManga.map { it.manga })
            val nowMillis = System.currentTimeMillis()
            libraryManga.map { manga ->
                val source = sources.getValue(manga.manga.source)
                val downloadCount = downloadCounts.getValue(manga.id)
                LibraryItem(
                    libraryManga = manga,
                    downloadCount = downloadCount,
                    unreadCount = manga.unreadCount,
                    isLocal = manga.manga.isLocal(),
                    sourceName = source.name.lowercase(),
                    sourceLanguage = source.lang,
                    badges = LibraryItem.Badges(
                        downloadCount = if (preferences.downloadBadge) {
                            downloadCount
                        } else {
                            0
                        },
                        unreadCount = if (preferences.unreadBadge) {
                            manga.unreadCount
                        } else {
                            0
                        },
                        isLocal = if (preferences.localBadge) {
                            manga.manga.isLocal()
                        } else {
                            false
                        },
                        sourceLanguage = if (preferences.languageBadge) {
                            source.lang
                        } else {
                            ""
                        },
                        isHot = manga.isHot(nowMillis),
                        isUpdateSoon = manga.isUpdateSoon(nowMillis),
                    ),
                )
            }
        }
    }

    private suspend fun getCategoryIds(manga: Manga): Set<Long> {
        return state.value.libraryData.favoritesById[manga.id]
            ?.libraryManga
            ?.categories
            // The library reports no category as 0
            ?.filterTo(mutableSetOf()) { it != 0L }
            ?: getCategories.await(manga.id).mapTo(mutableSetOf()) { it.id }
    }

    suspend fun getNextUnreadChapter(manga: Manga): Chapter? {
        val chapters = getChaptersByMangaId.await(manga.id, applyScanlatorFilter = true)
        return withContext(Dispatchers.Default) { chapters.getNextUnread(manga, downloadManager) }
    }

    suspend fun getNextUnreadChapter(mangaId: Long): Chapter? {
        val manga = state.value.libraryData.favoritesById[mangaId]?.libraryManga?.manga ?: return null
        return getNextUnreadChapter(manga)
    }

    /**
     * Queues the amount specified of unread chapters from the list of selected manga
     */
    fun performDownloadAction(action: DownloadAction) {
        when (action) {
            DownloadAction.NEXT_1_CHAPTER -> downloadNextChapters(1)
            DownloadAction.NEXT_5_CHAPTERS -> downloadNextChapters(5)
            DownloadAction.NEXT_10_CHAPTERS -> downloadNextChapters(10)
            DownloadAction.NEXT_25_CHAPTERS -> downloadNextChapters(25)
            DownloadAction.UNREAD_CHAPTERS -> downloadNextChapters(null)
            DownloadAction.BOOKMARKED_CHAPTERS -> downloadBookmarkedChapters()
            DownloadAction.ALL_CHAPTERS -> downloadAllChapters()
        }
        clearSelection()
    }

    private fun downloadNextChapters(amount: Int?) {
        val mangas = selectedManga
        appScope.launch {
            mangas.forEach { manga ->
                val chapters = getNextChapters.await(manga.id)
                    .fastFilterNot { chapter ->
                        downloadManager.getQueuedDownloadOrNull(chapter.id) != null ||
                            downloadManager.isChapterDownloaded(
                                chapter.name,
                                chapter.scanlator,
                                chapter.url,
                                manga.remoteTitle,
                                manga.source,
                            )
                    }
                    .let { if (amount != null) it.take(amount) else it }

                downloadManager.downloadChapters(manga, chapters)
            }
        }
    }

    /** Queues every chapter of the selected entries that is not downloaded or queued yet, read or not. */
    private fun downloadAllChapters() {
        val mangas = selectedManga
        appScope.launch {
            mangas.forEach { manga ->
                val chapters = getChaptersByMangaId.await(manga.id, applyScanlatorFilter = true)
                    .fastFilterNot { chapter ->
                        downloadManager.getQueuedDownloadOrNull(chapter.id) != null ||
                            downloadManager.isChapterDownloaded(
                                chapter.name,
                                chapter.scanlator,
                                chapter.url,
                                manga.remoteTitle,
                                manga.source,
                            )
                    }
                downloadManager.downloadChapters(manga, chapters)
            }
        }
    }

    private fun downloadBookmarkedChapters() {
        val mangas = selectedManga
        appScope.launch {
            mangas.forEach { manga ->
                val chapters = getBookmarkedChaptersByMangaId.await(manga.id)
                    .fastFilterNot { chapter ->
                        downloadManager.getQueuedDownloadOrNull(chapter.id) != null ||
                            downloadManager.isChapterDownloaded(
                                chapter.name,
                                chapter.scanlator,
                                chapter.url,
                                manga.remoteTitle,
                                manga.source,
                            )
                    }
                downloadManager.downloadChapters(manga, chapters)
            }
        }
    }

    /**
     * Marks mangas' chapters read status.
     */
    fun markReadSelection(read: Boolean) {
        val selection = selectedManga
        appScope.launch {
            selection.forEach { manga ->
                setReadStatus.await(
                    manga = manga,
                    read = read,
                )
            }
        }
        clearSelection()
    }

    /**
     * Remove the selected manga.
     *
     * @param mangas the list of manga to delete.
     * @param deleteFromLibrary whether to delete manga from library.
     * @param deleteChapters whether to delete downloaded chapters.
     */
    fun removeMangas(mangas: List<Manga>, deleteFromLibrary: Boolean, deleteChapters: Boolean) {
        appScope.launch {
            if (deleteFromLibrary) {
                val toDelete = mangas.map {
                    it.removeCovers(coverCache)
                    MangaUpdate(it.id) {
                        favoriteAt = null
                    }
                }
                updateManga.awaitAll(toDelete)
            }

            if (deleteChapters) {
                mangas.forEach { manga ->
                    val source = sourceManager.get(manga.source) as? HttpSource
                    if (source != null) {
                        downloadManager.deleteManga(manga, source)
                    }
                }
            }
        }
    }

    /**
     * Bulk update categories of manga using old and new common categories.
     *
     * @param mangaList the list of manga to move.
     * @param addCategories the categories to add for all mangas.
     * @param removeCategories the categories to remove in all mangas.
     */
    fun setMangaCategories(mangaList: List<Manga>, addCategories: List<Long>, removeCategories: List<Long>) {
        appScope.launch {
            mangaList.forEach { manga ->
                val categoryIds = getCategoryIds(manga)
                    .subtract(removeCategories.toSet())
                    .plus(addCategories)
                    .toList()

                setMangaCategories.await(manga.id, categoryIds)
            }
        }
    }

    fun setHomeChip(chip: HomeChip) {
        homeChip.update { chip }
        activeShelfIndex.update { 0 }
    }

    fun setHomeViewMode(mode: LibraryViewMode) {
        homeViewMode.update { mode }
        if (mode != LibraryViewMode.Shelf) {
            dismissSeriesDetail()
        }
    }

    fun setActiveShelfIndex(index: Int) {
        activeShelfIndex.update { index.coerceAtLeast(0) }
    }

    fun categoryLabelFor(item: LibraryItem): String {
        val home = homeData.value
        if (item.id in home.magazineIds) return "Magazines"
        val sourceTags = SourceTags(
            comicsSourceIds = home.comicsSourceIds,
            mangaSourceIds = home.mangaSourceIds,
        )
        return if (item.libraryManga.isComicsChipMember(sourceTags)) {
            "Comics"
        } else {
            "Manga"
        }
    }

    fun openSeriesDetail(item: LibraryItem) {
        detailLoadJob?.cancel()
        detailLoadJob = viewModelScope.launch(Dispatchers.IO) {
            val manga = item.libraryManga.manga
            val chapters = getChaptersByMangaId.await(item.id)
            val downloadedChapterIds = chapters
                .filter { chapter ->
                    downloadManager.isChapterDownloaded(
                        chapter.name,
                        chapter.scanlator,
                        chapter.url,
                        manga.remoteTitle,
                        manga.source,
                    )
                }
                .mapTo(mutableSetOf()) { it.id }

            val historyEntry = homeData.value.continueReading.firstOrNull { it.mangaId == item.id }
            val lastReadChapter = historyEntry?.let { entry ->
                chapters.firstOrNull { it.id == entry.chapterId }
            } ?: chapters
                .filter { it.read || it.lastPageRead > 0L }
                .maxByOrNull { if (it.isRecognizedNumber) it.chapterNumber else Double.NEGATIVE_INFINITY }

            val lastReadPageNumber = lastReadChapter?.let { (it.lastPageRead + 1).toInt().coerceAtLeast(1) }
            val nextUpChapter = chapters.getNextUnread(manga, downloadManager)

            val lastReadChapterLabel = lastReadChapter?.let { ch ->
                if (ch.isRecognizedNumber) {
                    "Ch. ${formatChapterNumber(ch.chapterNumber)}"
                } else {
                    ch.name.trim().ifBlank { null }
                }
            }
            val nextUpChapterLabel = nextUpChapter?.let { ch ->
                if (ch.isRecognizedNumber) {
                    "Ch. ${formatChapterNumber(ch.chapterNumber)}"
                } else {
                    ch.name.trim().ifBlank { null }
                }
            }

            val surroundingChapters = buildSurroundingChapterRows(
                chapters = chapters,
                downloadedChapterIds = downloadedChapterIds,
                lastReadChapterId = lastReadChapter?.id,
                nextUpChapterId = nextUpChapter?.id,
            )

            detailSheetData.value = SeriesDetailSheetData(
                manga = manga,
                categoryLabel = categoryLabelFor(item),
                totalChapters = item.libraryManga.totalChapters,
                downloadedCount = downloadedChapterIds.size,
                unreadCount = item.libraryManga.unreadCount,
                lastReadChapterLabel = lastReadChapterLabel,
                lastReadPageNumber = lastReadPageNumber,
                nextUpChapter = nextUpChapter,
                nextUpChapterLabel = nextUpChapterLabel,
                surroundingChapters = surroundingChapters,
                learnedAspect = learnedCoverAspect(item.id),
            )
        }
    }

    fun dismissSeriesDetail() {
        detailLoadJob?.cancel()
        detailLoadJob = null
        detailSheetData.value = null
    }

    fun toggleMagazine(mangaId: Long) {
        libraryPreferences.magazineMangaIds.getAndSet { ids ->
            if ("$mangaId" in ids) ids - "$mangaId" else ids + "$mangaId"
        }
    }

    fun getRandomLibraryItemForCurrentCategory(): LibraryItem? {
        val state = state.value
        return state.getItemsForCategoryId(state.activeCategory?.id).randomOrNull()
    }

    fun showSettingsDialog() {
        dialog.update { Dialog.SettingsSheet }
    }

    private var lastSelectionCategory: Long? = null

    /**
     * Reads from [selection] rather than [state], which is derived asynchronously and can still
     * hold the previous selection immediately after a toggle.
     */
    private val selectedManga: List<Manga>
        get() {
            val favoritesById = state.value.libraryData.favoritesById
            return selection.value.mapNotNull { favoritesById[it]?.libraryManga?.manga }
        }

    fun clearSelection() {
        lastSelectionCategory = null
        selection.update { setOf() }
    }

    fun toggleSelection(category: Category, manga: LibraryManga) {
        selection.update { selection ->
            val newSelection = selection.mutate { set ->
                if (!set.remove(manga.id)) set.add(manga.id)
            }
            lastSelectionCategory = category.id.takeIf { newSelection.isNotEmpty() }
            newSelection
        }
    }

    /**
     * Selects all mangas between and including the given manga and the last pressed manga from the
     * same category as the given manga
     */
    fun toggleRangeSelection(category: Category, manga: LibraryManga) {
        val state = state.value
        selection.update { selection ->
            val newSelection = selection.mutate { list ->
                val lastSelected = list.lastOrNull()
                if (lastSelectionCategory != category.id) {
                    list.add(manga.id)
                    return@mutate
                }

                val items = state.getItemsForCategoryId(category.id).fastMap { it.id }
                val lastMangaIndex = items.indexOf(lastSelected)
                val curMangaIndex = items.indexOf(manga.id)

                val selectionRange = when {
                    lastMangaIndex < curMangaIndex -> lastMangaIndex..curMangaIndex
                    curMangaIndex < lastMangaIndex -> curMangaIndex..lastMangaIndex
                    // We shouldn't reach this point
                    else -> return@mutate
                }
                selectionRange.mapNotNull { items[it] }.let(list::addAll)
            }
            lastSelectionCategory = category.id
            newSelection
        }
    }

    fun selectAll() {
        lastSelectionCategory = null
        val state = state.value
        selection.update { selection ->
            selection.mutate { list ->
                state.getItemsForCategoryId(state.activeCategory?.id).map { it.id }.let(list::addAll)
            }
        }
    }

    fun invertSelection() {
        lastSelectionCategory = null
        val state = state.value
        selection.update { selection ->
            selection.mutate { list ->
                val itemIds = state.getItemsForCategoryId(state.activeCategory?.id).fastMap { it.id }
                val (toRemove, toAdd) = itemIds.partition { it in list }
                list.removeAll(toRemove)
                list.addAll(toAdd)
            }
        }
    }

    fun search(query: String?) {
        searchQuery.update { query }
    }

    fun toggleShowHiddenCategories() {
        showHiddenCategories.update { !it }
    }

    fun updateActiveCategoryIndex(index: Int) {
        activeCategoryIndex.update { index }
        // Coerce here rather than reading it back off [state], which is derived asynchronously
        // and would still hold the previous index at this point.
        val lastIndex = state.value.displayedCategories.lastIndex.coerceAtLeast(0)
        libraryPreferences.lastUsedCategory.set(index.coerceIn(0, lastIndex))
    }

    fun openChangeCategoryDialog() {
        viewModelScope.launch {
            // Create a copy of selected manga
            val mangaList = selectedManga

            // Hide the default category because it has a different behavior than the ones from db.
            val categories = state.value.displayedCategories.filter { it.id != 0L }

            val mangaCategoryIds = mangaList.map { getCategoryIds(it) }
            val common = mangaCategoryIds.reduceOrNull { set1, set2 -> set1 intersect set2 }.orEmpty()
            val mix = mangaCategoryIds.flatten().toSet() - common
            val preselected = categories
                .map {
                    when (it.id) {
                        in common -> CheckboxState.State.Checked(it)
                        in mix -> CheckboxState.TriState.Exclude(it)
                        else -> CheckboxState.State.None(it)
                    }
                }

            dialog.update { Dialog.ChangeCategory(mangaList, preselected) }
        }
    }

    fun openDeleteMangaDialog() {
        dialog.update { Dialog.DeleteManga(selectedManga) }
    }

    fun closeDialog() {
        dialog.update { null }
    }

    sealed interface Dialog {
        data object SettingsSheet : Dialog
        data class ChangeCategory(
            val manga: List<Manga>,
            val initialSelection: List<CheckboxState<Category>>,
        ) : Dialog

        data class DeleteManga(val manga: List<Manga>) : Dialog
    }

    @Immutable
    private data class HomeData(
        val enabled: Boolean = false,
        val chip: HomeChip = HomeChip.All,
        val comicsSourceIds: Set<Long> = emptySet(),
        val mangaSourceIds: Set<Long> = emptySet(),
        val magazineIds: Set<Long> = emptySet(),
        val continueReading: List<HistoryWithRelations> = emptyList(),
        val continueReadingPages: Map<Long, Long> = emptyMap(),
    )

    @Immutable
    private data class ItemPreferences(
        val downloadBadge: Boolean,
        val unreadBadge: Boolean,
        val localBadge: Boolean,
        val languageBadge: Boolean,
        val skipOutsideReleasePeriod: Boolean,

        val globalFilterDownloaded: Boolean,
    )

    @Immutable
    data class LibraryData(
        val isInitialized: Boolean = false,
        val showSystemCategory: Boolean = false,
        val categories: List<Category> = emptyList(),
        val favorites: List<LibraryItem> = emptyList(),
        val tracksMap: Map</* Manga */ Long, List<Track>> = emptyMap(),
        val loggedInTrackerIds: Set<Long> = emptySet(),
        val hasHiddenCategories: Boolean = false,
        val showHiddenCategories: Boolean = false,
        val hasAnyFavorites: Boolean = false,
    ) {
        val favoritesById by lazy { favorites.associateBy { it.id } }
    }

    @Immutable
    data class State(
        val isInitialized: Boolean = false,
        val isLoading: Boolean = true,
        val searchQuery: String? = null,
        val selection: Set</* Manga */ Long> = setOf(),
        val hasDefaultFilters: Boolean = false,
        val filteredCategories: Set<Category> = emptySet(),
        val showCategoryTabs: Boolean = false,
        val showMangaCount: Boolean = false,
        val showMangaContinueButton: Boolean = false,
        val dialog: Dialog? = null,
        val libraryData: LibraryData = LibraryData(),
        private val activeCategoryIndex: Int = 0,
        private val groupedFavorites: Map<Category, List</* LibraryItem */ Long>> = emptyMap(),
        val homeEnabled: Boolean = false,
        val homeChip: HomeChip = HomeChip.All,
        val homeChipCounts: Map<HomeChip, Int> = emptyMap(),
        val homeTotalTitles: Int = 0,
        val homeItems: List<LibraryItem> = emptyList(),
        val magazineItems: List<LibraryItem> = emptyList(),
        val magazineIds: Set<Long> = emptySet(),
        val comicsSourceIds: Set<Long> = emptySet(),
        val continueReading: List<HistoryWithRelations> = emptyList(),
        val continueReadingPages: Map<Long, Long> = emptyMap(),
        val continueReadingProgress: Map<Long, Int> = emptyMap(),
        val homeViewMode: LibraryViewMode = LibraryViewMode.Grid,
        val activeShelfIndex: Int = 0,
        val detailSheetData: SeriesDetailSheetData? = null,
        val shelfResumeInfo: Map<Long, ShelfResumeInfo> = emptyMap(),
        val readingStats: ReadingStats? = null,
        val extensionTrackPromoDismissed: Boolean = false,
    ) {
        val displayedCategories: List<Category> = groupedFavorites.keys.toList()

        val coercedActiveCategoryIndex = activeCategoryIndex.coerceIn(
            minimumValue = 0,
            maximumValue = displayedCategories.lastIndex.coerceAtLeast(0),
        )

        val activeCategory: Category? = displayedCategories.getOrNull(coercedActiveCategoryIndex)
        val hasActiveFilters: Boolean
            get() = if (homeEnabled || searchQuery != null) hasDefaultFilters else activeCategory in filteredCategories

        fun hasFiltersForCategory(category: Category): Boolean =
            if (searchQuery != null) hasDefaultFilters else category in filteredCategories

        // Emptiness is judged before the hidden filter: a library whose books are all
        // in hidden categories is not an empty library
        val isLibraryEmpty = !libraryData.hasAnyFavorites

        val selectionMode = selection.isNotEmpty()

        val selectedManga by lazy { selection.mapNotNull { libraryData.favoritesById[it]?.libraryManga?.manga } }

        fun getItemsForCategoryId(categoryId: Long?): List<LibraryItem> {
            if (categoryId == null) return emptyList()
            val category = displayedCategories.find { it.id == categoryId } ?: return emptyList()
            return getItemsForCategory(category)
        }

        fun getItemsForCategory(category: Category): List<LibraryItem> {
            return groupedFavorites[category].orEmpty().mapNotNull { libraryData.favoritesById[it] }
        }

        fun getItemCountForCategory(category: Category): Int? {
            return if (showMangaCount || !searchQuery.isNullOrEmpty()) groupedFavorites[category]?.size else null
        }

        fun getToolbarTitle(
            defaultTitle: String,
            defaultCategoryTitle: String,
            page: Int,
        ): LibraryToolbarTitle {
            val category = displayedCategories.getOrNull(page) ?: return LibraryToolbarTitle(defaultTitle)
            val categoryName = category.let {
                if (it.isSystemCategory) defaultCategoryTitle else it.name
            }
            val title = if (showCategoryTabs) defaultTitle else categoryName
            val count = when {
                !showMangaCount -> null
                !showCategoryTabs -> getItemCountForCategory(category)
                // Whole library count
                else -> libraryData.favorites.size
            }
            return LibraryToolbarTitle(title, count)
        }
    }
}
