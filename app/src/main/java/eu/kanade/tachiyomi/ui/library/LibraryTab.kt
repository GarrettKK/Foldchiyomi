package eu.kanade.tachiyomi.ui.library

import eu.kanade.tachiyomi.data.updater.LibraryUpdateCard
import eu.kanade.tachiyomi.data.updater.LibraryUpdatePrompt
import eu.kanade.tachiyomi.ui.more.NewUpdateScreen
import androidx.activity.compose.BackHandler
import androidx.activity.compose.ReportDrawnWhen
import androidx.compose.animation.graphics.res.animatedVectorResource
import androidx.compose.animation.graphics.res.rememberAnimatedVectorPainter
import androidx.compose.animation.graphics.vector.AnimatedImageVector
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.util.fastAll
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.Navigator
import cafe.adriel.voyager.navigator.currentOrThrow
import cafe.adriel.voyager.navigator.tab.LocalTabNavigator
import cafe.adriel.voyager.navigator.tab.TabOptions
import dev.zacsweers.metrox.viewmodel.metroViewModel
import eu.kanade.presentation.category.components.ChangeCategoryDialog
import eu.kanade.presentation.library.DeleteLibraryMangaDialog
import eu.kanade.presentation.library.LibrarySettingsDialog
import eu.kanade.presentation.library.components.LibraryContent
import eu.kanade.presentation.library.components.LibraryHomeContent
import eu.kanade.presentation.library.components.LibraryToolbar
import eu.kanade.presentation.library.components.LibraryViewMode
import eu.kanade.presentation.library.components.LocalComicsGuide
import eu.kanade.presentation.library.components.PageFitPreviewSheet
import eu.kanade.presentation.library.components.SeriesDetailSheetData
import eu.kanade.presentation.library.components.SeriesDetailSheetModal
import eu.kanade.presentation.manga.components.LibraryBottomActionMenu
import eu.kanade.presentation.more.onboarding.GETTING_STARTED_URL
import eu.kanade.presentation.util.Tab
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.library.LibraryUpdateJob
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceScreen
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.GlobalSearchScreen
import eu.kanade.tachiyomi.data.library.LayoutPreferenceStore
import eu.kanade.tachiyomi.ui.category.CategoryScreen
import eu.kanade.tachiyomi.ui.home.HomeScreen
import eu.kanade.tachiyomi.ui.main.MainActivity
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.setting.SettingsScreen
import eu.kanade.tachiyomi.util.system.workManager
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import mihon.feature.migration.config.MigrationConfigScreen
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.i18n.*
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.adaptive.LocalInkCurlWindowState
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.LoadingScreen
import tachiyomi.source.local.LocalSource
import tachiyomi.source.local.isLocal

data object LibraryTab : Tab {

    override val options: TabOptions
        @Composable
        get() {
            val isSelected = LocalTabNavigator.current.current.key == key
            val image = AnimatedImageVector.animatedVectorResource(R.drawable.anim_library_enter)
            return TabOptions(
                index = 0u,
                title = stringResource(MR.strings.label_library),
                icon = rememberAnimatedVectorPainter(image, isSelected),
            )
        }

    override suspend fun onReselect(navigator: Navigator) {
        requestOpenSettingsSheet()
    }

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val haptic = LocalHapticFeedback.current

        val viewModel = metroViewModel<LibraryViewModel>()
        val settingsViewModel = metroViewModel<LibrarySettingsViewModel>()
        val state by viewModel.state.collectAsStateWithLifecycle()
        val familyModeEnabled by viewModel.familyModeEnabled.collectAsStateWithLifecycle()

        val snackbarHostState = remember { SnackbarHostState() }
        val windowState = LocalInkCurlWindowState.current
        val window = currentLibraryWindowState()
        val posture = window.libraryPosture()
        val layoutSnapshot by settingsViewModel.layoutPreferences.changes.collectAsStateWithLifecycle()
        val layoutProblem by settingsViewModel.layoutPreferences.problem.collectAsStateWithLifecycle()
        val display = settingsViewModel.layoutPreferences.display(layoutSnapshot, posture, window.isLandscape)
        val showingHome = state.homeEnabled && state.searchQuery == null
        val maxColumns = ((window.windowSize.width.value - 32f) / 52f).toInt().coerceIn(1, 10)

        val openChapterInReader: (Long, Long) -> Unit = { mangaId, chapterId ->
            context.startActivity(ReaderActivity.newIntent(context, mangaId, chapterId))
        }
        val resumeManga: (Long, Chapter?) -> Unit = { mangaId, chapter ->
            scope.launch {
                val target = chapter ?: viewModel.getNextUnreadChapter(mangaId)
                if (target != null) {
                    openChapterInReader(target.mangaId, target.id)
                } else {
                    snackbarHostState.showSnackbar(
                        context.stringResource(MR.strings.no_next_chapter),
                    )
                }
            }
        }
        var pageFitPreviewTarget by remember { mutableStateOf<SeriesDetailSheetData?>(null) }
        val onTryPageFitClick: () -> Unit = {
            state.detailSheetData?.let { detailData ->
                if (!windowState.canShowTwoPane) {
                    viewModel.dismissSeriesDetail()
                }
                pageFitPreviewTarget = detailData
            }
        }

        LaunchedEffect(windowState.canShowTwoPane, state.homeViewMode, state.homeItems, state.activeShelfIndex) {
            if (windowState.canShowTwoPane && state.homeViewMode == LibraryViewMode.Shelf) {
                val activeItem = state.homeItems.getOrNull(
                    state.activeShelfIndex.coerceIn(0, state.homeItems.lastIndex.coerceAtLeast(0)),
                )
                if (activeItem != null) {
                    if (state.detailSheetData?.manga?.id != activeItem.id) {
                        viewModel.openSeriesDetail(activeItem)
                    }
                } else if (state.detailSheetData != null) {
                    viewModel.dismissSeriesDetail()
                }
            }
        }

        LaunchedEffect(layoutProblem) {
            val message = when (layoutProblem) {
                LayoutPreferenceStore.Problem.Recovered -> MR.strings.library_layout_preferences_recovered
                LayoutPreferenceStore.Problem.Unreadable -> MR.strings.library_layout_preferences_unreadable
                LayoutPreferenceStore.Problem.NewerVersion -> MR.strings.library_layout_preferences_newer
                LayoutPreferenceStore.Problem.WriteFailed -> MR.strings.library_layout_preferences_write_failed
                null -> return@LaunchedEffect
            }
            snackbarHostState.showSnackbar(context.stringResource(message))
        }

        val onClickRefresh: suspend (Category?) -> Boolean = { category ->
            val started = LibraryUpdateJob.startNow(context.workManager, category)
            scope.launch {
                val msgRes = when {
                    !started -> MR.strings.update_already_running
                    category != null -> MR.strings.updating_category
                    else -> MR.strings.updating_library
                }
                snackbarHostState.showSnackbar(context.stringResource(msgRes))
            }
            started
        }

        val homeSurfaceActive = showingHome && state.selection.isEmpty() && !state.isLoading &&
            (!state.isLibraryEmpty || state.hasActiveFilters)

        Scaffold(
            topBar = { scrollBehavior ->
                if (homeSurfaceActive) return@Scaffold
                val title = state.getToolbarTitle(
                    defaultTitle = stringResource(MR.strings.label_library),
                    defaultCategoryTitle = stringResource(MR.strings.label_default),
                    page = state.coercedActiveCategoryIndex,
                )
                LibraryToolbar(
                    hasActiveFilters = state.hasActiveFilters,
                    selectedCount = state.selection.size,
                    title = title,
                    onClickUnselectAll = viewModel::clearSelection,
                    onClickSelectAll = viewModel::selectAll,
                    onClickInvertSelection = viewModel::invertSelection,
                    onClickFilter = viewModel::showSettingsDialog,
                    onClickRefresh = { scope.launch { onClickRefresh(state.activeCategory) } },
                    onClickGlobalUpdate = { scope.launch { onClickRefresh(null) } },
                    onClickOpenRandomManga = {
                        scope.launch {
                            val randomItem = viewModel.getRandomLibraryItemForCurrentCategory()
                            if (randomItem != null) {
                                navigator.push(MangaScreen(randomItem.libraryManga.manga.id))
                            } else {
                                snackbarHostState.showSnackbar(
                                    context.stringResource(MR.strings.information_no_entries_found),
                                )
                            }
                        }
                    },
                    hasHiddenCategories = state.libraryData.hasHiddenCategories,
                    hiddenCategoriesRevealed = state.libraryData.showHiddenCategories,
                    onClickToggleHiddenCategories = viewModel::toggleShowHiddenCategories,
                    searchQuery = state.searchQuery,
                    onSearchQueryChange = viewModel::search,
                    // For scroll overlay when no tab
                    scrollBehavior = scrollBehavior.takeIf { !state.showCategoryTabs },
                    familyMode = familyModeEnabled,
                )
            },
            bottomBar = {
                LibraryBottomActionMenu(
                    visible = state.selectionMode,
                    onChangeCategoryClicked = viewModel::openChangeCategoryDialog,
                    onMarkAsReadClicked = { viewModel.markReadSelection(true) },
                    onMarkAsUnreadClicked = { viewModel.markReadSelection(false) },
                    onDownloadClicked = viewModel::performDownloadAction
                        .takeIf { state.selectedManga.fastAll { !it.isLocal() } },
                    onDeleteClicked = viewModel::openDeleteMangaDialog,
                    onMigrateClicked = {
                        val selection = state.selection
                        viewModel.clearSelection()
                        navigator.push(MigrationConfigScreen(selection))
                    },
                )
            },
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        ) { contentPadding ->
            when {
                state.isLoading -> {
                    LoadingScreen(Modifier.padding(contentPadding))
                }
                state.searchQuery.isNullOrEmpty() && !state.hasActiveFilters && state.isLibraryEmpty -> {
                    val handler = LocalUriHandler.current
                    LocalComicsGuide(
                        onOpenStorageSettings = {
                            navigator.push(SettingsScreen(SettingsScreen.Destination.DataAndStorage))
                        },
                        onOpenLocalSource = { navigator.push(BrowseSourceScreen(LocalSource.ID, null)) },
                        onOpenGettingStarted = { handler.openUri(GETTING_STARTED_URL) },
                        modifier = Modifier.padding(contentPadding),
                    )
                }
                showingHome -> {
                    val update by LibraryUpdatePrompt.release.collectAsStateWithLifecycle()
                    val candidate = update?.takeIf { !familyModeEnabled && state.selection.isEmpty() }
                    LibraryHomeContent(
                        updateCard = candidate?.let { release ->
                            @Composable {
                                LibraryUpdateCard(release.version) {
                                    navigator.push(
                                        NewUpdateScreen(
                                            release.version,
                                            release.info,
                                            release.releaseLink,
                                            release.downloadLink,
                                            release.digest,
                                        ),
                                    )
                                    LibraryUpdatePrompt.dismiss()
                                }
                            }
                        },
                        continueReading = state.continueReading,
                        continueReadingPages = state.continueReadingPages,
                        continueReadingProgress = state.continueReadingProgress,
                        items = state.homeItems,
                        magazineItems = state.magazineItems,
                        magazineIds = state.magazineIds,
                        comicsSourceIds = state.comicsSourceIds,
                        chip = state.homeChip,
                        chipCounts = state.homeChipCounts,
                        totalTitles = state.homeTotalTitles,
                        onChipChange = viewModel::setHomeChip,
                        onClickSettings = { navigator.push(SettingsScreen()) },
                        onClickLayoutSettings = viewModel::showSettingsDialog,
                        hasActiveFilters = state.hasActiveFilters,
                        // Same search-open path as the classic toolbar's search
                        // action: LibraryToolbar/SearchToolbar opens search by
                        // setting the query to "" via onSearchQueryChange =
                        // viewModel::search. That flips homeSurfaceActive off
                        // above, so the stock toolbar (with the live search
                        // field) returns and typing filters through the
                        // existing LibraryContent path.
                        onClickSearch = { viewModel.search("") },
                        selection = state.selection,
                        contentPadding = contentPadding,
                        columns = display.homeColumns.coerceAtMost(maxColumns),
                        onRefresh = { onClickRefresh(null) },
                        onClickManga = { navigator.push(MangaScreen(it)) },
                        onContinueReadingClicked = { entry ->
                            val libraryManga = state.libraryData.favoritesById[entry.mangaId]?.libraryManga
                            if (libraryManga != null) {
                                scope.launch {
                                    val chapter = viewModel.getNextUnreadChapter(libraryManga.manga)
                                    if (chapter != null) {
                                        context.startActivity(
                                            ReaderActivity.newIntent(context, chapter.mangaId, chapter.id),
                                        )
                                    } else {
                                        snackbarHostState.showSnackbar(
                                            context.stringResource(MR.strings.no_next_chapter),
                                        )
                                    }
                                }
                            }
                        },
                        onToggleSelection = { libraryManga ->
                            val category = state.activeCategory ?: state.displayedCategories.firstOrNull()
                            if (category != null) {
                                viewModel.toggleSelection(category, libraryManga)
                            }
                        },
                        onToggleMagazine = viewModel::toggleMagazine,
                        getLearnedAspect = viewModel::learnedCoverAspect,
                        onAspectLearned = viewModel::onCoverAspectLearned,
                        viewMode = state.homeViewMode,
                        onViewModeChange = viewModel::setHomeViewMode,
                        activeShelfIndex = state.activeShelfIndex,
                        onActiveShelfIndexChange = viewModel::setActiveShelfIndex,
                        shelfResumeInfo = state.shelfResumeInfo,
                        categoryLabelFor = viewModel::categoryLabelFor,
                        onTapShelfCover = viewModel::openSeriesDetail,
                        onResumeShelfItem = { item -> resumeManga(item.id, null) },
                        inlineDetailData = state.detailSheetData.takeIf { windowState.canShowTwoPane },
                        onInlineDetailResume = { chapter ->
                            state.detailSheetData?.let { data -> resumeManga(data.manga.id, chapter) }
                        },
                        onInlineDetailKeep = {
                            state.detailSheetData?.let { data ->
                                viewModel.dismissSeriesDetail()
                                navigator.push(MangaScreen(data.manga.id))
                            }
                        },
                        onInlineDetailTryPageFit = onTryPageFitClick,
                        onInlineDetailChapterClick = { chapter ->
                            openChapterInReader(chapter.mangaId, chapter.id)
                        },
                        onInlineDetailClose = viewModel::dismissSeriesDetail,
                        readingStats = state.readingStats,
                        showExtensionTrackPromo = !state.extensionTrackPromoDismissed,
                        onClickExtensionTrack = { navigator.push(ExtensionTrackScreen()) },
                        onDismissExtensionTrackPromo = viewModel::dismissExtensionTrackPromo,
                    )
                }
                else -> {
                    LibraryContent(
                        categories = state.displayedCategories,
                        searchQuery = state.searchQuery,
                        selection = state.selection,
                        contentPadding = contentPadding,
                        currentPage = state.coercedActiveCategoryIndex,
                        hasActiveFilters = state::hasFiltersForCategory,
                        showPageTabs = state.showCategoryTabs || !state.searchQuery.isNullOrEmpty(),
                        onChangeCurrentPage = viewModel::updateActiveCategoryIndex,
                        onClickManga = { navigator.push(MangaScreen(it)) },
                        onContinueReadingClicked = { it: LibraryManga ->
                            scope.launch {
                                val chapter = viewModel.getNextUnreadChapter(it.manga)
                                if (chapter != null) {
                                    context.startActivity(
                                        ReaderActivity.newIntent(context, chapter.mangaId, chapter.id),
                                    )
                                } else {
                                    snackbarHostState.showSnackbar(context.stringResource(MR.strings.no_next_chapter))
                                }
                            }
                            Unit
                        }.takeIf { state.showMangaContinueButton },
                        onToggleSelection = viewModel::toggleSelection,
                        onToggleRangeSelection = { category, manga ->
                            viewModel.toggleRangeSelection(category, manga)
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        },
                        onRefresh = { onClickRefresh(state.activeCategory) },
                        onGlobalSearchClicked = {
                            navigator.push(GlobalSearchScreen(viewModel.state.value.searchQuery ?: ""))
                        },
                        getItemCountForCategory = { state.getItemCountForCategory(it) },
                        displayMode = display.mode,
                        columns = display.columns.coerceAtMost(maxColumns),
                        getItemsForCategory = { state.getItemsForCategory(it) },
                    )
                }
            }
        }

        val onDismissRequest = viewModel::closeDialog
        when (val dialog = state.dialog) {
            is LibraryViewModel.Dialog.SettingsSheet -> run {
                LibrarySettingsDialog(
                    onDismissRequest = onDismissRequest,
                    viewModel = settingsViewModel,
                    category = state.activeCategory.takeUnless { showingHome || state.searchQuery != null },
                    posture = posture,
                    isLandscape = window.isLandscape,
                    home = showingHome,
                    display = display,
                    maxColumns = maxColumns,
                )
            }
            is LibraryViewModel.Dialog.ChangeCategory -> {
                ChangeCategoryDialog(
                    initialSelection = dialog.initialSelection,
                    onDismissRequest = onDismissRequest,
                    onEditCategories = {
                        viewModel.clearSelection()
                        navigator.push(CategoryScreen())
                    },
                    onConfirm = { include, exclude ->
                        viewModel.clearSelection()
                        viewModel.setMangaCategories(dialog.manga, include, exclude)
                    },
                )
            }
            is LibraryViewModel.Dialog.DeleteManga -> {
                DeleteLibraryMangaDialog(
                    containsLocalManga = dialog.manga.any(Manga::isLocal),
                    onDismissRequest = onDismissRequest,
                    onConfirm = { deleteManga, deleteChapter ->
                        viewModel.removeMangas(dialog.manga, deleteManga, deleteChapter)
                        viewModel.clearSelection()
                    },
                )
            }
            null -> {}
        }

        if (!windowState.canShowTwoPane) {
            state.detailSheetData?.let { detailData ->
                SeriesDetailSheetModal(
                    data = detailData,
                    onDismiss = viewModel::dismissSeriesDetail,
                    onResumeClick = { chapter ->
                        viewModel.dismissSeriesDetail()
                        resumeManga(detailData.manga.id, chapter)
                    },
                    onKeepClick = {
                        viewModel.dismissSeriesDetail()
                        navigator.push(MangaScreen(detailData.manga.id))
                    },
                    onTryPageFitClick = onTryPageFitClick,
                    onChapterClick = { chapter ->
                        viewModel.dismissSeriesDetail()
                        openChapterInReader(chapter.mangaId, chapter.id)
                    },
                )
            }
        }

        pageFitPreviewTarget?.let { target ->
            val readerPrefs = settingsViewModel.readerPreferences
            PageFitPreviewSheet(
                manga = target.manga,
                initialScaleType = readerPrefs.imageScaleType.get(),
                initialSmartFitFillPercent = readerPrefs.smartFitFillPercent.get(),
                initialTrimMode = readerPrefs.cropBorders.get(),
                onDismiss = { pageFitPreviewTarget = null },
                onSave = { scaleType, fillPercent, trimMode ->
                    readerPrefs.imageScaleType.set(scaleType)
                    readerPrefs.smartFitFillPercent.set(fillPercent)
                    readerPrefs.cropBorders.set(trimMode)
                    pageFitPreviewTarget = null
                    scope.launch {
                        snackbarHostState.showSnackbar(
                            context.stringResource(MR.strings.page_fit_saved_snackbar),
                        )
                    }
                },
                onApplyAndResume = { scaleType, fillPercent, trimMode ->
                    readerPrefs.imageScaleType.set(scaleType)
                    readerPrefs.smartFitFillPercent.set(fillPercent)
                    readerPrefs.cropBorders.set(trimMode)
                    pageFitPreviewTarget = null
                    resumeManga(target.manga.id, target.nextUpChapter)
                },
            )
        }

        BackHandler(enabled = state.selectionMode || state.searchQuery != null) {
            when {
                state.selectionMode -> viewModel.clearSelection()
                state.searchQuery != null -> viewModel.search(null)
            }
        }

        LaunchedEffect(state.selectionMode, state.dialog) {
            HomeScreen.showBottomNav(!state.selectionMode)
        }

        LaunchedEffect(state.isLoading) {
            if (!state.isLoading) {
                (context as? MainActivity)?.ready = true
            }
        }
        // Lets startup be measured up to the library, not just its loading screen
        ReportDrawnWhen { !state.isLoading }

        LaunchedEffect(Unit) {
            launch { queryEvent.receiveAsFlow().collect(viewModel::search) }
            launch { requestSettingsSheetEvent.receiveAsFlow().collectLatest { viewModel.showSettingsDialog() } }
        }
    }

    // For invoking search from other screen
    private val queryEvent = Channel<String>()
    suspend fun search(query: String) = queryEvent.send(query)

    // For opening settings sheet in LibraryController
    private val requestSettingsSheetEvent = Channel<Unit>()
    private suspend fun requestOpenSettingsSheet() = requestSettingsSheetEvent.send(Unit)
}
