package eu.kanade.presentation.library.components

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.foundation.lazy.staggeredgrid.items
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.lerp as rectLerp
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import coil3.compose.AsyncImage
import eu.kanade.presentation.manga.components.BookPresentationFormat
import eu.kanade.presentation.manga.components.COVER_PLACEHOLDER_ASPECT
import eu.kanade.presentation.manga.components.PhysicalBookCover
import eu.kanade.presentation.theme.InkSection
import eu.kanade.presentation.theme.glassChrome
import eu.kanade.presentation.theme.inkSelectedChipColors
import eu.kanade.presentation.theme.paperBackground
import eu.kanade.presentation.theme.paperElevatedColor
import eu.kanade.presentation.theme.warmProgressTrackColor
import eu.kanade.presentation.util.formatChapterNumber
import eu.kanade.presentation.util.relativeTimeSpanString
import eu.kanade.tachiyomi.ui.library.LibraryItem
import kotlin.math.abs
import kotlin.math.sign
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.FilterList
import mihon.icons.materialsymbols.rounded.KeyboardArrowLeft
import mihon.icons.materialsymbols.rounded.KeyboardArrowRight
import mihon.icons.materialsymbols.rounded.Search
import mihon.icons.materialsymbols.rounded.Settings
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.history.model.HistoryWithRelations
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.manga.model.MangaCover as MangaCoverModel
import tachiyomi.i18n.*
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.adaptive.AdaptiveListDetailPane
import tachiyomi.presentation.core.components.adaptive.LocalInkCurlWindowState
import tachiyomi.presentation.core.components.material.PullRefresh
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource

enum class HomeChip {
    All,
    Manga,
    Comics,
    Magazines,
    Hot,
    UpdateSoon,
}

// Fallback top reservation used only until the header pill reports its real
// measured height (see onSizeChanged on the header below) — the pill is a dynamic
// Column whose height also follows font scale.
private val GlassHeaderHeightFallback = 128.dp

private val SectionHeaderStyle
    @Composable
    get() = MaterialTheme.typography.titleMedium.copy(
        fontSize = 18.sp,
        fontWeight = FontWeight.SemiBold,
    )

/**
 * Library Home surface: Continue Reading cards in the prime spot, a single true-shape
 * cover grid filtered by the All / Manga / Comics chips, and the "Your Magazines"
 * section below. The chips live in a floating fake-glass pill (translucent gradient +
 * bright edge + shadow, no backdrop blur) with the content scrolling beneath it, over a
 * warm paper background. All state (unread / downloaded / local / language) lives in
 * caption meta pills under the covers — never on the art — and already honours the
 * existing badge preferences via [LibraryItem.badges].
 */
@Composable
fun LibraryHomeContent(
    continueReading: List<HistoryWithRelations>,
    continueReadingPages: Map<Long, Long>,
    continueReadingProgress: Map<Long, Int>,
    items: List<LibraryItem>,
    magazineItems: List<LibraryItem>,
    magazineIds: Set<Long>,
    comicsSourceIds: Set<Long> = emptySet(),
    chip: HomeChip,
    chipCounts: Map<HomeChip, Int>,
    totalTitles: Int,
    onChipChange: (HomeChip) -> Unit,
    onClickSettings: () -> Unit,
    onClickLayoutSettings: () -> Unit,
    hasActiveFilters: Boolean,
    onClickSearch: () -> Unit,
    selection: Set<Long>,
    contentPadding: PaddingValues,
    columns: Int,
    onRefresh: suspend () -> Boolean,
    onClickManga: (Long) -> Unit,
    onContinueReadingClicked: (HistoryWithRelations) -> Unit,
    onToggleSelection: (LibraryManga) -> Unit,
    onToggleMagazine: (Long) -> Unit,
    getLearnedAspect: (Long) -> Float?,
    onAspectLearned: (Long, Float) -> Unit,
    viewMode: LibraryViewMode = LibraryViewMode.Grid,
    onViewModeChange: (LibraryViewMode) -> Unit = {},
    activeShelfIndex: Int = 0,
    onActiveShelfIndexChange: (Int) -> Unit = {},
    shelfResumeInfo: Map<Long, ShelfResumeInfo> = emptyMap(),
    categoryLabelFor: (LibraryItem) -> String = { "Manga" },
    onTapShelfCover: (LibraryItem) -> Unit = {},
    onResumeShelfItem: (LibraryItem) -> Unit = {},
    inlineDetailData: SeriesDetailSheetData? = null,
    onInlineDetailResume: (Chapter?) -> Unit = {},
    onInlineDetailKeep: () -> Unit = {},
    onInlineDetailTryPageFit: () -> Unit = {},
    onInlineDetailChapterClick: (Chapter) -> Unit = {},
    onInlineDetailClose: () -> Unit = {},
    readingStats: ReadingStats? = null,
    showExtensionTrackPromo: Boolean = false,
    onClickExtensionTrack: () -> Unit = {},
    onDismissExtensionTrackPromo: () -> Unit = {},
) {
    var optionsItem by remember { mutableStateOf<LibraryItem?>(null) }

    // Measured FULL height of the floating header pill (content + inner
    // padding), fed back as part of the grid's top content padding. The pill's
    // height is dynamic (title row + scrolling filters), so a fixed
    // reservation overlaps content on narrow widths.
    val density = LocalDensity.current
    var headerHeight by remember { mutableStateOf(GlassHeaderHeightFallback) }
    val gridState = rememberLazyStaggeredGridState()
    val shelfScrollState = rememberScrollState()
    val isShelfScrolled by remember(shelfScrollState) {
        derivedStateOf { shelfScrollState.value > 0 }
    }
    val miniStripListState = rememberSaveable(saver = LazyListState.Saver) { LazyListState() }
    val collapseThresholdPx = with(density) { CONTINUE_COLLAPSE_THRESHOLD_DP.dp.roundToPx() }
    val expandThresholdPx = with(density) { CONTINUE_EXPAND_HYSTERESIS_DP.dp.roundToPx() }

    var lastAutoCollapsed by rememberSaveable { mutableStateOf(false) }
    // Start with the compact strip. Expand restores the scroll-linked deck.
    var manualCollapseOverride by rememberSaveable { mutableStateOf<Boolean?>(true) }
    var wasScrolledAwayDuringManualCollapse by rememberSaveable { mutableStateOf(false) }

    val selectionActive = selection.isNotEmpty()
    val isGridScrolled by remember(gridState) {
        derivedStateOf {
            gridState.firstVisibleItemIndex > 0 || gridState.firstVisibleItemScrollOffset > 0
        }
    }
    // Scroll-linked crossfade for the deck -> mini strip handoff: the deck
    // dissolves as it scrolls away instead of staying solid underneath the
    // expanding strip. Read in the deck item's graphicsLayer (draw phase), so
    // scrolling does not recompose the deck.
    val deckFadeRangePx = with(density) { CONTINUE_DECK_FADE_RANGE_DP.dp.roundToPx() }
    // The deck is the grid's first item (the update prompt moved to a
    // launch splash); the deck's fade/collapse math is deck-relative.
    val deckIndex = 0
    val deckAlphaState = remember(gridState, deckFadeRangePx, deckIndex) {
        derivedStateOf {
            val (deckFirstIndex, deckFirstOffsetPx) = deckRelativeScroll(
                firstVisibleItemIndex = gridState.firstVisibleItemIndex,
                firstVisibleItemScrollOffsetPx = gridState.firstVisibleItemScrollOffset,
                deckIndex = deckIndex,
            )
            continueReadingDeckAlpha(
                firstVisibleItemIndex = deckFirstIndex,
                firstVisibleItemScrollOffsetPx = deckFirstOffsetPx,
                fadeRangePx = deckFadeRangePx,
            )
        }
    }
    val isContinueCollapsed by remember(
        gridState,
        collapseThresholdPx,
        expandThresholdPx,
        continueReading.size,
        selectionActive,
        deckIndex,
    ) {
        derivedStateOf {
            val (deckFirstIndex, deckFirstOffsetPx) = deckRelativeScroll(
                firstVisibleItemIndex = gridState.firstVisibleItemIndex,
                firstVisibleItemScrollOffsetPx = gridState.firstVisibleItemScrollOffset,
                deckIndex = deckIndex,
            )
            computeContinueReadingCollapsed(
                firstVisibleItemIndex = deckFirstIndex,
                firstVisibleItemScrollOffsetPx = deckFirstOffsetPx,
                collapseThresholdPx = collapseThresholdPx,
                expandThresholdPx = expandThresholdPx,
                previouslyCollapsed = lastAutoCollapsed,
                manualOverride = manualCollapseOverride,
                itemCount = continueReading.size,
                selectionMode = selectionActive,
            )
        }
    }

    LaunchedEffect(isContinueCollapsed, manualCollapseOverride, continueReading.size, selectionActive) {
        if (manualCollapseOverride == null && continueReading.isNotEmpty() && !selectionActive) {
            lastAutoCollapsed = isContinueCollapsed
        }
    }

    LaunchedEffect(
        manualCollapseOverride,
        gridState.firstVisibleItemIndex,
        gridState.firstVisibleItemScrollOffset,
        expandThresholdPx,
        deckIndex,
    ) {
        val (deckFirstIndex, deckFirstOffsetPx) = deckRelativeScroll(
            firstVisibleItemIndex = gridState.firstVisibleItemIndex,
            firstVisibleItemScrollOffsetPx = gridState.firstVisibleItemScrollOffset,
            deckIndex = deckIndex,
        )
        when (manualCollapseOverride) {
            true -> {
                if (deckFirstIndex > 0 ||
                    deckFirstOffsetPx >= collapseThresholdPx
                ) {
                    wasScrolledAwayDuringManualCollapse = true
                } else if (
                    shouldClearManualCollapseOnReturnToTop(
                        firstVisibleItemIndex = deckFirstIndex,
                        firstVisibleItemScrollOffsetPx = deckFirstOffsetPx,
                        expandThresholdPx = expandThresholdPx,
                        wasScrolledAway = wasScrolledAwayDuringManualCollapse,
                    )
                ) {
                    manualCollapseOverride = null
                    wasScrolledAwayDuringManualCollapse = false
                    lastAutoCollapsed = false
                }
            }
            false -> {
                if (deckFirstIndex == 0 &&
                    deckFirstOffsetPx < expandThresholdPx
                ) {
                    manualCollapseOverride = null
                    lastAutoCollapsed = false
                }
            }
            null -> {
                if (wasScrolledAwayDuringManualCollapse) {
                    wasScrolledAwayDuringManualCollapse = false
                }
            }
        }
    }

    val showMiniBoxStrip = viewMode != LibraryViewMode.Shelf &&
        continueReading.isNotEmpty() &&
        !selectionActive &&
        isContinueCollapsed

    val scope = rememberCoroutineScope()
    var isRefreshing by remember { mutableStateOf(false) }

    // --- Library-open animation (cold entry only; see LibraryOpenAnimation) ---
    // Claimed once per process by the gate, and only when the surface opens in
    // Grid view with covers to show and the system animator enabled. Shelf as
    // the persisted view, reduced motion, or an empty first frame all skip it.
    val context = LocalContext.current
    var introSettled by remember { mutableStateOf(false) }
    val introClaimed = remember {
        viewMode == LibraryViewMode.Grid &&
            items.isNotEmpty() &&
            !isAnimatorDisabled(context) &&
            LibraryOpenAnimationGate.tryClaim()
    }
    val introActive = introClaimed && !introSettled
    // Real grid cover bounds (root coords), recorded only while the intro runs;
    // the overlay FLIPs its full-size covers into these rects.
    val introTargets = remember { mutableStateMapOf<Long, Rect>() }
    var rootPosition by remember { mutableStateOf(Offset.Zero) }
    // Any mid-animation change of filter chip, view mode, or column count
    // (fold / rotation) settles the intro instantly.
    val introStartParams = remember { Triple(chip, viewMode, columns) }
    LaunchedEffect(chip, viewMode, columns) {
        if (introActive && Triple(chip, viewMode, columns) != introStartParams) {
            introSettled = true
        }
    }

    Box(
        modifier = Modifier
            .background(MaterialTheme.paperBackground)
            .onGloballyPositioned { rootPosition = it.positionInRoot() }
            .padding(
                start = contentPadding.calculateStartPadding(LocalLayoutDirection.current),
                end = contentPadding.calculateEndPadding(LocalLayoutDirection.current),
            ),
    ) {
        if (viewMode == LibraryViewMode.Shelf) {
            val windowState = LocalInkCurlWindowState.current
            // The caller's bottom padding (nav inset + floating-dock clearance
            // folded in by the Scaffold) becomes a viewport inset on the
            // shelf/grid below, so no card can rest hidden under the dock;
            // the in-scroll bottom padding is just the tail gap.
            val shelfContentPadding = PaddingValues(
                top = contentPadding.calculateTopPadding() + 8.dp + headerHeight + 8.dp,
                bottom = 16.dp,
            )
            val bottomViewportInset = contentPadding.calculateBottomPadding()
            if (windowState.canShowTwoPane && inlineDetailData != null) {
                AdaptiveListDetailPane(
                    startContent = {
                        LibraryShelfView(
                            items = items,
                            magazineIds = magazineIds,
                            categoryLabelFor = categoryLabelFor,
                            resumeInfoFor = { item -> shelfResumeInfo[item.id] ?: ShelfResumeInfo() },
                            getLearnedAspect = getLearnedAspect,
                            onAspectLearned = onAspectLearned,
                            activeIndex = activeShelfIndex,
                            onActiveIndexChange = onActiveShelfIndexChange,
                            onTapCover = onTapShelfCover,
                            onResumeClick = onResumeShelfItem,
                            contentPadding = shelfContentPadding,
                            scrollState = shelfScrollState,
                            bottomViewportInset = bottomViewportInset,
                    readingStats = readingStats,
                    showExtensionTrackPromo = showExtensionTrackPromo,
                    onClickExtensionTrack = onClickExtensionTrack,
                    onDismissExtensionTrackPromo = onDismissExtensionTrackPromo,
                        )
                    },
                    endContent = {
                        SeriesDetailPaneContent(
                            data = inlineDetailData,
                            showCloseButton = false,
                            onClose = onInlineDetailClose,
                            onResumeClick = onInlineDetailResume,
                            onKeepClick = onInlineDetailKeep,
                            onTryPageFitClick = onInlineDetailTryPageFit,
                            onChapterClick = onInlineDetailChapterClick,
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(
                                    top = shelfContentPadding.calculateTopPadding(),
                                    bottom = shelfContentPadding.calculateBottomPadding(),
                                ),
                        )
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                LibraryShelfView(
                    items = items,
                    magazineIds = magazineIds,
                    categoryLabelFor = categoryLabelFor,
                    resumeInfoFor = { item -> shelfResumeInfo[item.id] ?: ShelfResumeInfo() },
                    getLearnedAspect = getLearnedAspect,
                    onAspectLearned = onAspectLearned,
                    activeIndex = activeShelfIndex,
                    onActiveIndexChange = onActiveShelfIndexChange,
                    onTapCover = onTapShelfCover,
                    onResumeClick = onResumeShelfItem,
                    contentPadding = shelfContentPadding,
                    scrollState = shelfScrollState,
                    bottomViewportInset = bottomViewportInset,
                    readingStats = readingStats,
                    showExtensionTrackPromo = showExtensionTrackPromo,
                    onClickExtensionTrack = onClickExtensionTrack,
                    onDismissExtensionTrackPromo = onDismissExtensionTrackPromo,
                )
            }
        } else {
            Column(modifier = Modifier.fillMaxSize()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.paperBackground)
                        .onSizeChanged { size ->
                            if (size.height > 0) {
                                val measured = with(density) { size.height.toDp() }
                                if (measured != headerHeight) headerHeight = measured
                            }
                        },
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(
                                start = 16.dp,
                                end = 16.dp,
                                top = contentPadding.calculateTopPadding() + 8.dp,
                                bottom = 8.dp,
                            ),
                    ) {
                        LibraryHomeHeaderContent(
                            totalTitles = totalTitles,
                            chip = chip,
                            chipCounts = chipCounts,
                            viewMode = viewMode,
                            hasActiveFilters = hasActiveFilters,
                            onChipChange = onChipChange,
                            onViewModeChange = onViewModeChange,
                            onClickSearch = onClickSearch,
                            onClickLayoutSettings = onClickLayoutSettings,
                            onClickSettings = onClickSettings,
                            // Dec 14 lock: the filter chips collapse away on
                            // scroll; the title row and view toggle stay.
                            chipsFolded = isGridScrolled,
                        )
                    }

                    AnimatedVisibility(
                        visible = showMiniBoxStrip,
                        // Tweened, not the default spring: a spring's overshoot
                        // bounces the header height, which resizes the grid
                        // viewport mid-scroll and makes the whole list judder
                        // during the deck -> strip handoff.
                        enter = expandVertically(
                            animationSpec = tween(durationMillis = 300, easing = FastOutSlowInEasing),
                        ) + fadeIn(animationSpec = tween(durationMillis = 300)),
                        exit = shrinkVertically(
                            animationSpec = tween(durationMillis = 250, easing = FastOutSlowInEasing),
                        ) + fadeOut(animationSpec = tween(durationMillis = 250)),
                    ) {
                        ContinueReadingMiniBoxStrip(
                            entries = continueReading,
                            lastPageReadByManga = continueReadingPages,
                            progressByManga = continueReadingProgress,
                            listState = miniStripListState,
                            getLearnedAspect = getLearnedAspect,
                            onAspectLearned = onAspectLearned,
                            onClickEntry = onContinueReadingClicked,
                            onExpandClick = {
                                manualCollapseOverride = null
                                wasScrolledAwayDuringManualCollapse = false
                                lastAutoCollapsed = false
                                scope.launch { gridState.animateScrollToItem(0) }
                            },
                        )
                    }

                    if (isGridScrolled || showMiniBoxStrip) {
                        HorizontalDivider(
                            thickness = 1.dp,
                            color = MaterialTheme.colorScheme.outlineVariant,
                        )
                    }
                }

                PullRefresh(
                    refreshing = isRefreshing,
                    enabled = selection.isEmpty(),
                    onRefresh = {
                        scope.launch {
                            if (!onRefresh()) return@launch
                            // Fake refresh status but hide it after a second as it's a long running task
                            isRefreshing = true
                            delay(1.seconds)
                            isRefreshing = false
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        // Dock-aware viewport inset: the caller's bottom
                        // padding already carries the floating dock's
                        // clearance (folded in by the Scaffold), so ending
                        // the scroll viewport there means no section heading
                        // or card can rest hidden under the dock at any
                        // scroll position — content scrolls in the area
                        // above it instead of sliding underneath.
                        .padding(bottom = contentPadding.calculateBottomPadding()),
                ) {
                    LazyVerticalStaggeredGrid(
                        state = gridState,
                        columns = if (columns > 0) {
                            StaggeredGridCells.Fixed(columns)
                        } else {
                            StaggeredGridCells.Adaptive(160.dp)
                        },
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            start = 8.dp,
                            end = 8.dp,
                            top = 12.dp,
                            bottom = 16.dp,
                        ),
                        horizontalArrangement = Arrangement.spacedBy(CommonMangaItemDefaults.GridHorizontalSpacer),
                        verticalItemSpacing = CommonMangaItemDefaults.GridVerticalSpacer,
                    ) {
                        if (continueReading.isNotEmpty() && manualCollapseOverride != true && !isContinueCollapsed) {
                            item(key = "home_continue_reading", span = StaggeredGridItemSpan.FullLine) {
                                // animateItem: a collapse (manual "Mini boxes"
                                // or the scroll-driven auto-collapse) fades the
                                // deck out/in and slides the items below into
                                // place instead of the deck vanishing in one
                                // frame while the strip is still animating.
                                // Crucially the item leaves the grid entirely
                                // once collapsed, so the grid reclaims its
                                // height — the Dec 14 lock is full-size at
                                // rest, collapsed to the pinned mini strip on
                                // scroll, never a deck-sized blank. The
                                // graphicsLayer alpha is the scroll crossfade
                                // (see deckAlphaState).
                                Box(
                                    modifier = Modifier
                                        .animateItem(
                                            fadeInSpec = tween(durationMillis = 250),
                                            fadeOutSpec = tween(durationMillis = 250),
                                            placementSpec = spring(
                                                dampingRatio = Spring.DampingRatioNoBouncy,
                                                stiffness = Spring.StiffnessMediumLow,
                                            ),
                                        )
                                        .graphicsLayer { alpha = deckAlphaState.value },
                                ) {
                                    ContinueReadingDeck(
                                        entries = continueReading,
                                        lastPageReadByManga = continueReadingPages,
                                        progressByManga = continueReadingProgress,
                                        getLearnedAspect = getLearnedAspect,
                                        onAspectLearned = onAspectLearned,
                                        onClickEntry = onContinueReadingClicked,
                                        onOpenTitle = onClickManga,
                                        onMiniBoxesClick = {
                                            wasScrolledAwayDuringManualCollapse = false
                                            manualCollapseOverride = true
                                        },
                                    )
                                }
                            }
                        }

                if (items.isNotEmpty()) {
                    item(key = "home_grid_header", span = StaggeredGridItemSpan.FullLine) {
                        InkSection(
                            text = when (chip) {
                                HomeChip.All -> stringResource(MR.strings.home_section_manga_comics)
                                HomeChip.Manga -> stringResource(MR.strings.label_manga)
                                HomeChip.Comics -> stringResource(MR.strings.label_comics)
                                HomeChip.Magazines -> stringResource(MR.strings.label_your_magazines)
                                HomeChip.Hot -> stringResource(MR.strings.label_chip_hot)
                                HomeChip.UpdateSoon -> stringResource(MR.strings.label_chip_update_soon)
                            },
                        )
                    }
                }

                if (items.isEmpty()) {
                    item(key = "home_chip_empty", span = StaggeredGridItemSpan.FullLine) {
                        Text(
                            text = stringResource(MR.strings.home_chip_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 24.dp),
                        )
                    }
                } else {
                    items(
                        items = items,
                        key = { it.id },
                        contentType = { "library_home_grid_item" },
                    ) { item ->
                        HomeGridItem(
                            item = item,
                            learnedAspect = getLearnedAspect(item.id),
                            onAspectLearned = { onAspectLearned(item.id, it) },
                            isSelected = item.id in selection,
                            format = if (item.id in magazineIds) {
                                BookPresentationFormat.MAGAZINE
                            } else if (item.libraryManga.manga.source in comicsSourceIds) {
                                BookPresentationFormat.COMIC_FLOPPY
                            } else {
                                BookPresentationFormat.BOOK
                            },
                            coverModifier = if (introActive) {
                                Modifier.onGloballyPositioned { coords ->
                                    introTargets[item.id] = coords.boundsInRoot()
                                }
                            } else {
                                Modifier
                            },
                            onClick = {
                                if (selection.isNotEmpty()) {
                                    onToggleSelection(item.libraryManga)
                                } else {
                                    onClickManga(item.id)
                                }
                            },
                            onLongClick = {
                                if (selection.isNotEmpty()) {
                                    onToggleSelection(item.libraryManga)
                                } else {
                                    optionsItem = item
                                }
                            },
                        )
                    }
                }

                // When the Magazines chip is selected the grid above IS the magazine
                // list, so the separate section would only duplicate it. The section
                // (header included) renders ONLY when at least one magazine item
                // exists — no header over an empty state on a library with none.
                if (chip != HomeChip.Magazines && magazineItems.isNotEmpty()) {
                    item(key = "home_magazines_header", span = StaggeredGridItemSpan.FullLine) {
                        InkSection(text = stringResource(MR.strings.label_your_magazines))
                    }
                }

                if (chip == HomeChip.Magazines || magazineItems.isEmpty()) {
                    // Filtered into the main grid above, or no magazines to show.
                } else {
                    items(
                        items = magazineItems,
                        key = { "magazine_${it.id}" },
                        contentType = { "library_home_grid_item" },
                    ) { item ->
                        HomeGridItem(
                            item = item,
                            learnedAspect = getLearnedAspect(item.id),
                            onAspectLearned = { onAspectLearned(item.id, it) },
                            isSelected = item.id in selection,
                            format = BookPresentationFormat.MAGAZINE,
                            onClick = {
                                if (selection.isNotEmpty()) {
                                    onToggleSelection(item.libraryManga)
                                } else {
                                    onClickManga(item.id)
                                }
                            },
                            onLongClick = {
                                if (selection.isNotEmpty()) {
                                    onToggleSelection(item.libraryManga)
                                } else {
                                    optionsItem = item
                                }
                            },
                        )
                    }
                }

                // Library Home stays covers-first: no stats card in the home
                // flow (overall stats live on the Extension Track screen and,
                // per the Dec 14 design, behind the profile button), and the
                // Extension Track promo renders only until dismissed — its X
                // removes it completely, with no permanent entry row left
                // behind (Dec 11 rule).
                if (showExtensionTrackPromo) {
                    item(key = "home_extension_track_entry", span = StaggeredGridItemSpan.FullLine) {
                        ExtensionTrackPromoCard(
                            onClick = onClickExtensionTrack,
                            onDismiss = onDismissExtensionTrackPromo,
                            modifier = Modifier.padding(start = 8.dp, end = 8.dp, bottom = 8.dp),
                        )
                    }
                }
            }
            }
            }
        }

        // Open-animation overlay: above the (fully loaded) grid, below the
        // header, so chip taps still land and a chip switch settles it.
        if (introActive && items.isNotEmpty()) {
            LibraryOpenAnimationOverlay(
                items = items.take(LibraryOpenAnimation.MAX_ITEMS),
                getLearnedAspect = getLearnedAspect,
                onAspectLearned = onAspectLearned,
                targetBounds = introTargets,
                rootPosition = rootPosition,
                topPadding = if (viewMode == LibraryViewMode.Grid) {
                    headerHeight + 12.dp
                } else {
                    contentPadding.calculateTopPadding() + 8.dp + headerHeight + 16.dp
                },
                onSettled = { introSettled = true },
            )
        }

        // Floating fake-glass pill header preserved for Shelf mode; Grid mode docks
        // the solid warm-paper header + mini-box strip cleanly above the grid.
        if (viewMode == LibraryViewMode.Shelf) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        start = 12.dp,
                        end = 12.dp,
                        top = contentPadding.calculateTopPadding() + 8.dp,
                    )
                    .glassChrome(RoundedCornerShape(28.dp))
                    .onSizeChanged { size ->
                        if (size.height > 0) {
                            val measured = with(density) { size.height.toDp() }
                            if (measured != headerHeight) headerHeight = measured
                        }
                    }
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            ) {
                LibraryHomeHeaderContent(
                    totalTitles = totalTitles,
                    chip = chip,
                    chipCounts = chipCounts,
                    viewMode = viewMode,
                    hasActiveFilters = hasActiveFilters,
                    onChipChange = onChipChange,
                    onViewModeChange = onViewModeChange,
                    onClickSearch = onClickSearch,
                    onClickLayoutSettings = onClickLayoutSettings,
                    onClickSettings = onClickSettings,
                    chipsFolded = isShelfScrolled,
                )
            }
        }
    }

    optionsItem?.let { item ->
        val isMagazine = item.id in magazineIds
        AlertDialog(
            onDismissRequest = { optionsItem = null },
            title = { Text(text = item.libraryManga.manga.title) },
            text = {
                Column {
                    Text(
                        text = stringResource(
                            if (isMagazine) {
                                MR.strings.action_remove_from_magazines
                            } else {
                                MR.strings.action_mark_as_magazine
                            },
                        ),
                        modifier = Modifier
                            .combinedClickable(
                                onClick = {
                                    onToggleMagazine(item.id)
                                    optionsItem = null
                                },
                            )
                            .fillMaxWidth()
                            .padding(vertical = 16.dp),
                    )
                    Text(
                        text = stringResource(MR.strings.action_select_item),
                        modifier = Modifier
                            .combinedClickable(
                                onClick = {
                                    onToggleSelection(item.libraryManga)
                                    optionsItem = null
                                },
                            )
                            .fillMaxWidth()
                            .padding(vertical = 16.dp),
                    )
                }
            },
            confirmButton = {},
        )
    }
}

@Composable
private fun HomeChipButton(
    label: String,
    count: Int?,
    selected: Boolean,
    onClick: () -> Unit,
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = {
            Text(
                text = if (count != null) {
                    stringResource(MR.strings.home_chip_label, label, count)
                } else {
                    label
                },
            )
        },
        colors = inkSelectedChipColors(),
    )
}

@Composable
private fun LibraryHomeHeaderContent(
    totalTitles: Int,
    chip: HomeChip,
    chipCounts: Map<HomeChip, Int>,
    viewMode: LibraryViewMode,
    hasActiveFilters: Boolean,
    onChipChange: (HomeChip) -> Unit,
    onViewModeChange: (LibraryViewMode) -> Unit,
    onClickSearch: () -> Unit,
    onClickLayoutSettings: () -> Unit,
    onClickSettings: () -> Unit,
    chipsFolded: Boolean = false,
) {
    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(MR.strings.label_my_library),
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = pluralStringResource(MR.plurals.more_summary_titles, totalTitles, totalTitles),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(onClick = onClickSearch) {
            Icon(
                imageVector = MaterialSymbols.Rounded.Search,
                contentDescription = stringResource(MR.strings.action_search),
            )
        }
        val filterIcon: @Composable () -> Unit = {
            Icon(
                imageVector = MaterialSymbols.Rounded.FilterList,
                contentDescription = stringResource(MR.strings.action_filter),
            )
        }
        if (hasActiveFilters) {
            FilledIconButton(onClick = onClickLayoutSettings, content = filterIcon)
        } else {
            IconButton(onClick = onClickLayoutSettings, content = filterIcon)
        }
        IconButton(onClick = onClickSettings) {
            Icon(
                imageVector = MaterialSymbols.Rounded.Settings,
                contentDescription = stringResource(MR.strings.label_settings),
            )
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val compactMode = maxWidth < 600.dp || LocalDensity.current.fontScale > 1.3f
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            horizontalArrangement = if (viewMode == LibraryViewMode.Shelf) {
                Arrangement.spacedBy(8.dp, androidx.compose.ui.Alignment.End)
            } else {
                Arrangement.spacedBy(8.dp)
            },
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
        ) {
            // The chips fold away when their view scrolls off the top.
            // Keep the view-mode toggle available throughout the animation.
            AnimatedVisibility(
                visible = !chipsFolded,
                modifier = Modifier.weight(1f),
                enter = fadeIn(animationSpec = tween(durationMillis = 200)) +
                    expandHorizontally(
                        animationSpec = tween(durationMillis = 250, easing = FastOutSlowInEasing),
                    ),
                exit = fadeOut(animationSpec = tween(durationMillis = 150)) +
                    shrinkHorizontally(
                        animationSpec = tween(durationMillis = 250, easing = FastOutSlowInEasing),
                    ),
            ) {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                ) {
                HomeChipButton(
                    label = stringResource(MR.strings.all),
                    count = chipCounts[HomeChip.All],
                    selected = chip == HomeChip.All,
                    onClick = { onChipChange(HomeChip.All) },
                )
                HomeChipButton(
                    label = stringResource(MR.strings.label_manga),
                    count = chipCounts[HomeChip.Manga],
                    selected = chip == HomeChip.Manga,
                    onClick = { onChipChange(HomeChip.Manga) },
                )
                HomeChipButton(
                    label = stringResource(MR.strings.label_comics),
                    count = chipCounts[HomeChip.Comics],
                    selected = chip == HomeChip.Comics,
                    onClick = { onChipChange(HomeChip.Comics) },
                )
                val magazineCount = chipCounts[HomeChip.Magazines] ?: 0
                if (magazineCount > 0) {
                    HomeChipButton(
                        label = stringResource(MR.strings.label_magazines),
                        count = magazineCount,
                        selected = chip == HomeChip.Magazines,
                        onClick = { onChipChange(HomeChip.Magazines) },
                    )
                }
                val hotCount = chipCounts[HomeChip.Hot] ?: 0
                if (hotCount > 0) {
                    HomeChipButton(
                        label = stringResource(MR.strings.label_chip_hot),
                        count = hotCount,
                        selected = chip == HomeChip.Hot,
                        onClick = { onChipChange(HomeChip.Hot) },
                    )
                }
                val updateSoonCount = chipCounts[HomeChip.UpdateSoon] ?: 0
                if (updateSoonCount > 0) {
                    HomeChipButton(
                        label = stringResource(MR.strings.label_chip_update_soon),
                        count = updateSoonCount,
                        selected = chip == HomeChip.UpdateSoon,
                        onClick = { onChipChange(HomeChip.UpdateSoon) },
                    )
                }
                }
            }
            LibraryViewModeToggle(
                compact = compactMode,
                mode = viewMode,
                onModeChange = onViewModeChange,
            )
        }
    }
}

/**
 * Library Home's cover: same true-shape behaviour as MangaCoverNatural (aspect
 * learned from the first successful load, art never cropped beyond its own
 * shape), but a failed or loading cover is a designed paper-toned card bearing
 * the title in theme type — never the stock grey image glyph. Scoped to Library
 * Home surfaces (grid + rail); other screens keep the stock error painter.
 */
@Composable
private fun HomeCover(
    data: Any?,
    title: String,
    aspectRatio: Float,
    modifier: Modifier = Modifier,
    onAspectLearned: ((Float) -> Unit)? = null,
) {
    var showFallback by remember(data) { mutableStateOf(true) }
    Box(
        modifier = modifier
            .aspectRatio(aspectRatio.coerceIn(0.2f, 5f))
            .clip(MaterialTheme.shapes.extraSmall),
    ) {
        AsyncImage(
            model = data,
            contentDescription = "",
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Fit,
            onLoading = { showFallback = true },
            onError = { showFallback = true },
            onSuccess = { state ->
                showFallback = false
                if (onAspectLearned != null) {
                    val image = state.result.image
                    if (image.width > 0 && image.height > 0) {
                        onAspectLearned(image.width.toFloat() / image.height.toFloat())
                    }
                }
            },
        )
        if (showFallback) {
            CoverFallbackCard(title = title)
        }
    }
}

@Composable
private fun CoverFallbackCard(title: String) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.paperElevatedColor)
            .border(
                width = 1.dp,
                color = MaterialTheme.colorScheme.outlineVariant,
                shape = MaterialTheme.shapes.extraSmall,
            )
            .padding(8.dp),
        contentAlignment = androidx.compose.ui.Alignment.Center,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            maxLines = 4,
            overflow = TextOverflow.Ellipsis,
        )
    }
}


// Prototype flyaway timing curve (fly-left / fly-right transition in the
// prototype's deck CSS): a slow build, then the card accelerates off.
private val DeckFlyEasing = CubicBezierEasing(0.55f, 0.06f, 0.85f, 0.36f)

/**
 * Continue Reading as the prototype's stacked deck: the in-progress covers
 * share one stage, fanned symmetrically (top card full size; ±1 and ±2 peek
 * with the prototype's offsets, rotation, and scale), and the top card is
 * flicked off the stage to advance. Mechanics mirror the prototype's
 * layoutDeck / goDeck / drag handlers: no wrap-around (the ends resist at
 * 0.35x and always spring home), the card being revealed rises toward the
 * front while the top card is pulled away, and the flyaway carries the
 * dismissed card fully off the stage — rotating to 26 degrees on a slight
 * upward arc and fading only in its last sliver. Reduced motion (animator
 * duration scale 0) commits instantly with no flight. At most five covers
 * ever compose (top + the visible fan), so the deck stays cheap on 6 GB
 * tablets. Entries arrive already Family-Mode-filtered from the ViewModel;
 * the deck consumes the same list the old rail did and adds no filtering of
 * its own. Tap on the top card opens the title; the Resume button resumes
 * directly (the old rail card's tap behaviour).
 */
@Composable
private fun ContinueReadingDeck(
    entries: List<HistoryWithRelations>,
    lastPageReadByManga: Map<Long, Long>,
    progressByManga: Map<Long, Int>,
    getLearnedAspect: (Long) -> Float?,
    onAspectLearned: (Long, Float) -> Unit,
    onClickEntry: (HistoryWithRelations) -> Unit,
    onOpenTitle: (Long) -> Unit,
    onMiniBoxesClick: () -> Unit,
) {
    if (entries.isEmpty()) return
    val context = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()

    val entryIds = remember(entries) { entries.map { it.mangaId } }
    var activeIndex by remember(entryIds) { mutableIntStateOf(0) }
    val index = activeIndex.coerceIn(0, entries.lastIndex)
    val topEntry = entries[index]

    val dragX = remember { Animatable(0f) }
    val dragY = remember { Animatable(0f) }
    val flyRotation = remember { Animatable(0f) }
    var isFlying by remember { mutableStateOf(false) }
    var isDragging by remember { mutableStateOf(false) }
    var flyDistancePx by remember { mutableFloatStateOf(0f) }
    var stageWidthPx by remember { mutableFloatStateOf(0f) }
    var lastDragEndMs by remember { mutableLongStateOf(0L) }

    // Prototype thresholds, CSS px read as dp: flick past 84, or velocity past
    // 0.45 px/ms; the reveal rises over 170; the drag lift clamps at 26.
    val flickDistancePx = with(density) { 84.dp.toPx() }
    val flickVelocityPx = with(density) { 450.dp.toPx() }
    val revealRangePx = with(density) { 170.dp.toPx() }
    val liftClampPx = with(density) { 26.dp.toPx() }

    // One direction convention, mirrored in RTL: the deck's logic (fan,
    // flick direction, flight) runs in logical LTR coordinates, and dirSign
    // converts to physical pixels — in RTL the next card peeks on the left,
    // a next-flick travels right, and the arrows swap sides and chevrons.
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val dirSign = if (isRtl) -1f else 1f

    // End resistance: the first card dragged right (and the last dragged
    // left) trails the finger at 0.35x, so it reads as "no more cards that
    // way" and always springs home. Takes logical (LTR) coordinates.
    fun resisted(raw: Float): Float = when {
        index == 0 && raw > 0f -> raw * 0.35f
        index == entries.lastIndex && raw < 0f -> raw * 0.35f
        else -> raw
    }

    fun settle() {
        scope.launch {
            launch {
                dragX.animateTo(
                    targetValue = 0f,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioMediumBouncy,
                        stiffness = Spring.StiffnessMedium,
                    ),
                )
            }
            launch {
                dragY.animateTo(
                    targetValue = 0f,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioMediumBouncy,
                        stiffness = Spring.StiffnessMedium,
                    ),
                )
            }
        }
    }

    fun advance(dir: Int, fly: Boolean) {
        val target = index + dir
        if (target !in entries.indices) {
            settle()
            return
        }
        if (!fly || isAnimatorDisabled(context)) {
            activeIndex = target
            scope.launch {
                dragX.snapTo(0f)
                dragY.snapTo(0f)
                flyRotation.snapTo(0f)
            }
            return
        }
        if (isFlying) return
        isFlying = true
        scope.launch {
            // Flyaway distance: half the stage plus the card's full width and
            // margin, so the card fully exits at any size (prototype fly-left /
            // fly-right: translateX(±(50vw + 115%)) with rotate(∓26deg) and a
            // slight upward arc). dragX is physical, so the target carries
            // dirSign; flyRotation stays in logical units (rendered × dirSign).
            val distance = stageWidthPx / 2f + with(density) { 240.dp.toPx() }
            flyDistancePx = distance
            var completed = false
            try {
                launch {
                    flyRotation.animateTo(
                        targetValue = if (dir > 0) -26f else 26f,
                        animationSpec = tween(durationMillis = 500, easing = DeckFlyEasing),
                    )
                }
                launch {
                    dragY.animateTo(
                        targetValue = -liftClampPx,
                        animationSpec = tween(durationMillis = 500, easing = DeckFlyEasing),
                    )
                }
                dragX.animateTo(
                    targetValue = (if (dir > 0) -distance else distance) * dirSign,
                    animationSpec = tween(durationMillis = 500, easing = DeckFlyEasing),
                )
                completed = true
            } finally {
                // The flight lock releases on cancellation as well as on
                // completion — a cancelled flight (e.g. the composable
                // leaving composition mid-flight) must never strand the
                // arrows and title tap disabled. The index commits only
                // for a flight that actually completed.
                withContext(NonCancellable) {
                    if (completed) {
                        activeIndex = target
                    }
                    dragX.snapTo(0f)
                    dragY.snapTo(0f)
                    flyRotation.snapTo(0f)
                }
                isFlying = false
            }
        }
    }

    Column(modifier = Modifier.padding(bottom = 24.dp)) {
        // Section header with the Mini boxes action, as the rail had it:
        // collapse Continue Reading to the compact strip from the top of
        // Library Home, without scrolling first.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 8.dp, end = 4.dp, bottom = 6.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = stringResource(MR.strings.label_continue_reading),
                style = SectionHeaderStyle,
            )
            Surface(
                onClick = onMiniBoxesClick,
                shape = RoundedCornerShape(999.dp),
                color = MaterialTheme.paperElevatedColor,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Text(
                    text = stringResource(MR.strings.action_mini_boxes),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
        }
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(288.dp)
                .onSizeChanged { stageWidthPx = it.width.toFloat() },
            contentAlignment = androidx.compose.ui.Alignment.Center,
        ) {
            // Zero overlays on cover art: at rest, no cover may reach the
            // prev/next arrows (48 dp button + 4 dp edge padding + 4 dp gap
            // at each side). The binding case is the ±1 neighbour: its fan
            // offset (20 dp) plus its scaled half-width (cardW × 0.955 / 2)
            // must stay inside the stage half minus the 56 dp arrow zone.
            // Only narrow windows actually shrink the card; typical phones
            // and tablets keep the full 204 dp.
            val maxCardWidth = ((maxWidth - 152.dp) / 0.955f).coerceIn(96.dp, 204.dp)
            // Farthest cards first so the top card draws last (prototype
            // z-order: top 5, ±1 at 4, ±2 at 3).
            for (rel in listOf(2, -2, 1, -1, 0)) {
                val cardIndex = index + rel
                if (cardIndex !in entries.indices) continue
                val entry = entries[cardIndex]
                val isTop = rel == 0
                // dragX is physical; the deck logic runs on logical (LTR) dx.
                val eff = resisted(dragX.value * dirSign)

                var fanXPx = 0f
                var fanRotation = 0f
                var fanScale = 1f
                var fanAlpha = 1f
                if (!isTop) {
                    val side = sign(rel.toFloat())
                    val depth = abs(rel)
                    // Prototype fan (layoutDeck): ±1 -> 20px / 2.6deg / 0.955,
                    // ±2 -> 19px / 2.5deg / 0.91. The prototype dims peeking
                    // cards with a brightness filter; the app fades alpha
                    // instead (Shelf deck precedent, and no overlays ever go
                    // on cover art).
                    var fanXDp = side * if (depth == 1) 20f else 19f
                    fanRotation = side * if (depth == 1) 2.6f else 2.5f
                    fanScale = if (depth == 1) 0.955f else 0.91f
                    fanAlpha = if (depth == 1) 0.92f else 0.8f
                    // The card being revealed rises toward the front as the
                    // top card is pulled away — the reveal is already under
                    // way before the throw lands.
                    if (!isFlying && depth == 1 &&
                        ((eff < 0f && rel == 1) || (eff > 0f && rel == -1))
                    ) {
                        val prog = (abs(eff) / revealRangePx).coerceIn(0f, 1f)
                        fanXDp *= (1f - prog * 0.75f)
                        fanRotation *= (1f - prog)
                        fanScale += prog * 0.032f
                        fanAlpha += (1f - fanAlpha) * prog
                    }
                    fanXPx = with(density) { fanXDp.dp.toPx() } * dirSign
                }

                val topRotation = if (isFlying) {
                    flyRotation.value
                } else {
                    (with(density) { eff.toDp().value } * 0.07f).coerceIn(-16f, 16f)
                }
                val topAlpha = if (isFlying && flyDistancePx > 0f) {
                    // Fully visible for almost the whole flight; the fade is
                    // only the last sliver, once it is past the edge.
                    val p = (abs(dragX.value) / flyDistancePx).coerceIn(0f, 1f)
                    1f - ((p - 0.72f) / 0.28f).coerceIn(0f, 1f)
                } else {
                    1f
                }

                val gestureModifier = if (isTop) {
                    Modifier
                        // Keyed on the ordered entry IDs, not just size +
                        // index: a history reorder with the same size and
                        // index must restart the gesture block, or a swipe
                        // would advance a stale, discarded index.
                        .pointerInput(entryIds, index) {
                            val velocityTracker = VelocityTracker()
                            var dragStartY = 0f
                            var totalDx = 0f
                            try {
                                detectHorizontalDragGestures(
                                onDragStart = { offset ->
                                    velocityTracker.resetTracking()
                                    dragStartY = offset.y
                                    totalDx = 0f
                                    isDragging = true
                                },
                                onHorizontalDrag = { change, dragAmount ->
                                    change.consume()
                                    velocityTracker.addPointerInputChange(change)
                                    totalDx += dragAmount
                                    // Never compete with a flight: a drag
                                    // landing mid-flight must not snapTo
                                    // dragX, which would cancel the flight's
                                    // animateTo and strand its lock.
                                    if (!isFlying) {
                                        scope.launch {
                                            dragX.snapTo(totalDx)
                                            // The card leans into the throw: a
                                            // whisper of the vertical drift too.
                                            dragY.snapTo(
                                                ((change.position.y - dragStartY) * 0.3f)
                                                    .coerceIn(-liftClampPx, liftClampPx),
                                            )
                                        }
                                    }
                                },
                                onDragEnd = {
                                    isDragging = false
                                    lastDragEndMs = SystemClock.uptimeMillis()
                                    // The flight owns dragX; a drag that ends
                                    // mid-flight neither flies nor settles.
                                    if (!isFlying) {
                                        // Flick maths runs on logical (LTR)
                                        // coordinates; dragX/velocity physical.
                                        val velocityX = velocityTracker.calculateVelocity().x * dirSign
                                        val raw = dragX.value * dirSign
                                        val flick = abs(raw) > flickDistancePx ||
                                            abs(velocityX) > flickVelocityPx
                                        if (flick) {
                                            val dir = if (abs(raw) > flickDistancePx) {
                                                if (raw < 0f) 1 else -1
                                            } else {
                                                if (velocityX < 0f) 1 else -1
                                            }
                                            advance(dir, fly = true)
                                        } else {
                                            settle()
                                        }
                                    }
                                },
                                onDragCancel = {
                                    isDragging = false
                                    lastDragEndMs = SystemClock.uptimeMillis()
                                    if (!isFlying) {
                                        settle()
                                    }
                                },
                                )
                            } finally {
                                // A restart of this block (reorder / index
                                // change) cancels the detector without
                                // firing onDragEnd/onDragCancel: never
                                // strand the drag state or its offset.
                                if (isDragging) {
                                    isDragging = false
                                    lastDragEndMs = SystemClock.uptimeMillis()
                                    if (!isFlying) {
                                        settle()
                                    }
                                }
                            }
                        }
                        .combinedClickable(
                            onClick = {
                                // A real drag suppresses the tap that follows
                                // it (prototype: 350 ms), so letting go of a
                                // swipe can never open anything.
                                if (!isFlying &&
                                    SystemClock.uptimeMillis() - lastDragEndMs > 350L
                                ) {
                                    onOpenTitle(entry.mangaId)
                                }
                            },
                        )
                } else {
                    Modifier
                }

                Box(
                    modifier = Modifier
                        .graphicsLayer {
                            if (isTop) {
                                // eff / topRotation are logical; render physical.
                                translationX = eff * dirSign
                                translationY = dragY.value
                                rotationZ = topRotation * dirSign
                                val topScale = if (isDragging) 1.015f else 1f
                                scaleX = topScale
                                scaleY = topScale
                                alpha = topAlpha
                            } else {
                                translationX = fanXPx
                                rotationZ = fanRotation * dirSign
                                scaleX = fanScale
                                scaleY = fanScale
                                alpha = fanAlpha
                            }
                        }
                        .then(gestureModifier)
                        .then(
                            if (isTop) {
                                // The cover image itself carries no
                                // description; name the title-opening action
                                // after the title it opens (distinct from
                                // the Resume button below the deck).
                                val openTitleLabel = stringResource(
                                    MR.strings.home_deck_open_title,
                                    entry.title,
                                )
                                Modifier.semantics { contentDescription = openTitleLabel }
                            } else {
                                Modifier
                            },
                        ),
                    contentAlignment = androidx.compose.ui.Alignment.Center,
                ) {
                    ContinueReadingDeckCard(
                        entry = entry,
                        learnedAspect = getLearnedAspect(entry.mangaId),
                        onAspectLearned = { onAspectLearned(entry.mangaId, it) },
                        cardWidthCap = maxCardWidth,
                    )
                }
            }

            // Prev / next arrows — the mouse-and-keyboard way through the
            // deck (prototype deck-arrow buttons, disabled at the ends).
            // CenterStart/CenterEnd already follow the layout direction, so
            // placement mirrors itself in RTL; only the chevrons swap
            // explicitly. Hidden while a cover is moving (drag, flight, or
            // the spring back to rest after a released drag): the moving
            // cover passes the arrow zone, and its glass backing must never
            // paint over cover art in transit either.
            if (entries.size > 1 && !isFlying && !isDragging && dragX.value == 0f) {
                IconButton(
                    onClick = { advance(-1, fly = true) },
                    enabled = index > 0,
                    modifier = Modifier
                        .align(androidx.compose.ui.Alignment.CenterStart)
                        .padding(start = 4.dp)
                        .glassChrome(RoundedCornerShape(50))
                        .zIndex(2f),
                ) {
                    Icon(
                        imageVector = if (isRtl) {
                            MaterialSymbols.Rounded.KeyboardArrowRight
                        } else {
                            MaterialSymbols.Rounded.KeyboardArrowLeft
                        },
                        contentDescription = stringResource(MR.strings.home_deck_previous_cover),
                    )
                }
                IconButton(
                    onClick = { advance(1, fly = true) },
                    enabled = index < entries.lastIndex,
                    modifier = Modifier
                        .align(androidx.compose.ui.Alignment.CenterEnd)
                        .padding(end = 4.dp)
                        .glassChrome(RoundedCornerShape(50))
                        .zIndex(2f),
                ) {
                    Icon(
                        imageVector = if (isRtl) {
                            MaterialSymbols.Rounded.KeyboardArrowLeft
                        } else {
                            MaterialSymbols.Rounded.KeyboardArrowRight
                        },
                        contentDescription = stringResource(MR.strings.home_deck_next_cover),
                    )
                }
            }
        }

        // Metadata + Resume for the top book (prototype deck pairing).
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 12.dp),
            horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally,
        ) {
            Text(
                text = stringResource(MR.strings.home_deck_position, index + 1, entries.size),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = topEntry.title,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 4.dp),
            )
            ContinueReadingLeftOff(
                entry = topEntry,
                lastPageRead = lastPageReadByManga[topEntry.mangaId] ?: 0L,
            )
            progressByManga[topEntry.mangaId]?.let { percent ->
                Text(
                    text = stringResource(MR.strings.home_percent_through, percent),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    modifier = Modifier.padding(top = 2.dp),
                )
                LinearProgressIndicator(
                    progress = { percent / 100f },
                    modifier = Modifier
                        .widthIn(max = 280.dp)
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.warmProgressTrackColor,
                )
            }
            Button(
                onClick = { onClickEntry(topEntry) },
                shape = RoundedCornerShape(50),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
                modifier = Modifier
                    .padding(top = 12.dp)
                    .widthIn(min = 180.dp)
                    .height(48.dp),
            ) {
                Text(
                    text = stringResource(MR.strings.action_resume),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun ContinueReadingDeckCard(
    entry: HistoryWithRelations,
    learnedAspect: Float?,
    onAspectLearned: (Float) -> Unit,
    cardWidthCap: Dp = 204.dp,
) {
    var aspect by remember(entry.mangaId) {
        mutableFloatStateOf(learnedAspect ?: COVER_PLACEHOLDER_ASPECT)
    }
    val coercedAspect = aspect.coerceIn(0.45f, 1.6f)
    val maxHeight = 260.dp
    // The stage caps the width on narrow windows so resting covers never
    // reach the prev/next arrows (see ContinueReadingDeck).
    val maxWidth = minOf(204.dp, cardWidthCap)
    val rawWidth = maxHeight * coercedAspect
    val (cardWidth, cardHeight) = if (rawWidth <= maxWidth) {
        rawWidth to maxHeight
    } else {
        maxWidth to (maxWidth / coercedAspect)
    }
    val coverShape = RoundedCornerShape(12.dp)
    Box(
        modifier = Modifier
            .width(cardWidth)
            .height(cardHeight)
            .shadow(elevation = 10.dp, shape = coverShape)
            .clip(coverShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh, coverShape),
    ) {
        HomeCover(
            data = entry.coverData,
            title = entry.title,
            aspectRatio = aspect,
            modifier = Modifier.fillMaxSize(),
            onAspectLearned = if (learnedAspect == null) {
                { learned ->
                    aspect = learned
                    onAspectLearned(learned)
                }
            } else {
                null
            },
        )
    }
}

/**
 * The "You left off" lines under the deck's top cover — same wording rules as
 * the History screen (see the guard notes inline): an unrecognised chapter
 * number (-1) never prints, and its cards fold the opened-time into the meta
 * line instead of showing a second time line.
 */
@Composable
private fun ContinueReadingLeftOff(
    entry: HistoryWithRelations,
    lastPageRead: Long,
) {
    val metaStyle = MaterialTheme.typography.bodySmall
    val metaColor = MaterialTheme.colorScheme.onSurfaceVariant
    val recognisedChapter = hasRecognisedChapterNumber(entry.chapterNumber)
    if (recognisedChapter) {
        val chapterText = formatChapterNumber(entry.chapterNumber)
        Text(
            text = if (lastPageRead > 0L) {
                stringResource(
                    MR.strings.home_you_left_off_page,
                    chapterText,
                    (lastPageRead + 1).toInt(),
                )
            } else {
                stringResource(MR.strings.home_you_left_off, chapterText)
            },
            style = metaStyle,
            color = metaColor,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
        entry.readAt?.let { readAt ->
            Text(
                text = relativeTimeSpanString(readAt.time),
                style = metaStyle,
                color = metaColor,
                maxLines = 1,
                textAlign = TextAlign.Center,
            )
        }
    } else {
        Text(
            text = if (entry.readAt != null) {
                stringResource(
                    MR.strings.history_opened_time,
                    relativeTimeSpanString(entry.readAt!!.time),
                )
            } else {
                stringResource(MR.strings.home_opened)
            },
            style = metaStyle,
            color = metaColor,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}


@Composable
private fun ContinueReadingMiniBoxStrip(
    entries: List<HistoryWithRelations>,
    lastPageReadByManga: Map<Long, Long>,
    progressByManga: Map<Long, Int>,
    listState: LazyListState,
    getLearnedAspect: (Long) -> Float?,
    onAspectLearned: (Long, Float) -> Unit,
    onClickEntry: (HistoryWithRelations) -> Unit,
    onExpandClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 10.dp),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
    ) {
        // Card width is derived from the row's actual width so the next card
        // always peeks by the same deliberate amount (see
        // miniStripCardWidthDp); a fixed card width sliced the second card at
        // whatever remainder the pill and paddings happened to leave.
        BoxWithConstraints(modifier = Modifier.weight(1f)) {
        val cardWidth = if (entries.size == 1) {
            (maxWidth - 24.dp).coerceAtLeast(1.dp)
        } else {
            miniStripCardWidthDp(maxWidth.value).dp
        }
            LazyRow(
                state = listState,
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(start = 16.dp, end = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(entries, key = { "mini_${it.mangaId}" }) { entry ->
                    ContinueReadingMiniBoxCard(
                        entry = entry,
                        lastPageRead = lastPageReadByManga[entry.mangaId] ?: 0L,
                        progressPercent = progressByManga[entry.mangaId],
                        learnedAspect = getLearnedAspect(entry.mangaId),
                        onAspectLearned = { onAspectLearned(entry.mangaId, it) },
                        onClick = { onClickEntry(entry) },
                        cardWidth = cardWidth,
                    )
                }
            }
        }
        Surface(
            onClick = onExpandClick,
            shape = RoundedCornerShape(999.dp),
            color = MaterialTheme.paperElevatedColor,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.padding(end = 14.dp),
        ) {
            Text(
                text = stringResource(MR.strings.action_expand),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            )
        }
    }
}

@Composable
private fun ContinueReadingMiniBoxCard(
    entry: HistoryWithRelations,
    lastPageRead: Long,
    progressPercent: Int?,
    learnedAspect: Float?,
    onAspectLearned: (Float) -> Unit,
    onClick: () -> Unit,
    cardWidth: Dp = MINI_STRIP_CARD_PREFERRED_WIDTH_DP.dp,
) {
    var aspect by remember(entry.mangaId) {
        mutableFloatStateOf(learnedAspect ?: COVER_PLACEHOLDER_ASPECT)
    }
    val recognisedChapter = hasRecognisedChapterNumber(entry.chapterNumber)
    val subtitle = if (recognisedChapter) {
        val chapterText = formatChapterNumber(entry.chapterNumber)
        if (lastPageRead > 0L) {
            stringResource(MR.strings.home_you_left_off_page, chapterText, (lastPageRead + 1).toInt())
        } else {
            stringResource(MR.strings.home_you_left_off, chapterText)
        }
    } else {
        stringResource(MR.strings.home_opened)
    }

    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.paperElevatedColor,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.width(cardWidth),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                HomeCover(
                    data = entry.coverData,
                    title = entry.title,
                    aspectRatio = aspect,
                    modifier = Modifier.width(34.dp),
                    onAspectLearned = if (learnedAspect == null) {
                        { learned ->
                            aspect = learned
                            onAspectLearned(learned)
                        }
                    } else {
                        null
                    },
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = entry.title,
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (progressPercent != null) {
                LinearProgressIndicator(
                    progress = { progressPercent / 100f },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.5.dp),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.warmProgressTrackColor,
                )
            }
        }
    }
}

@Composable
private fun HomeGridItem(
    item: LibraryItem,
    learnedAspect: Float?,
    onAspectLearned: (Float) -> Unit,
    isSelected: Boolean,
    format: BookPresentationFormat,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    coverModifier: Modifier = Modifier,
) {
    val manga = item.libraryManga.manga
    var aspect by remember(manga.id) {
        mutableFloatStateOf(learnedAspect ?: COVER_PLACEHOLDER_ASPECT)
    }

    Column(
        modifier = Modifier
            .clip(MaterialTheme.shapes.small)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .then(
                if (isSelected) {
                    Modifier.background(MaterialTheme.colorScheme.secondary)
                } else {
                    Modifier
                },
            )
            .padding(4.dp),
    ) {
        PhysicalBookCover(
            data = MangaCoverModel(
                mangaId = manga.id,
                sourceId = manga.source,
                isMangaFavorite = manga.favorite,
                url = manga.thumbnailUrl,
                lastModified = manga.coverLastModified,
            ),
            aspectRatio = aspect,
            format = format,
            modifier = Modifier
                .fillMaxWidth()
                .alpha(if (isSelected) 0.76f else 1f)
                .then(coverModifier),
            onAspectLearned = if (learnedAspect == null) {
                { learned ->
                    aspect = learned
                    onAspectLearned(learned)
                }
            } else {
                null
            },
        )
        HomeMetaPills(item = item)
        Text(
            text = manga.title,
            style = MaterialTheme.typography.titleSmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(4.dp),
        )
        // Author line: Manga.author is the display field — Train 2's per-field
        // user value is already applied over the source author there, with the
        // source's raw value kept separately in remoteAuthor. Fall back to the
        // (likewise display) artist when no author is set.
        val authorText = manga.author?.takeIf { it.isNotBlank() }
            ?: manga.artist?.takeIf { it.isNotBlank() }
        if (authorText != null) {
            Text(
                text = authorText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
        // Per-title series progress for titles part-way through; read/total ride
        // on the grid item already, no extra data needed.
        val libraryManga = item.libraryManga
        if (isPartWayThrough(libraryManga.readCount, libraryManga.totalChapters)) {
            val percent = seriesProgressPercent(
                readCount = libraryManga.readCount,
                totalChapters = libraryManga.totalChapters,
            ) ?: 0
            LinearProgressIndicator(
                progress = { percent / 100f },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.warmProgressTrackColor,
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp),
            ) {
                Text(
                    text = stringResource(MR.strings.home_percent, percent),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    text = pluralStringResource(
                        MR.plurals.manga_num_chapters,
                        libraryManga.totalChapters.toInt(),
                        libraryManga.totalChapters.toString(),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * State as caption pills under the cover — the art itself stays clean. The values come
 * from [LibraryItem.badges], which the ViewModel already zeroes out when the matching
 * badge preference is off, so the existing badge preferences are respected as-is.
 */
@Composable
private fun HomeMetaPills(item: LibraryItem) {
    val badges = item.badges
    if (
        badges.unreadCount <= 0 &&
        badges.downloadCount <= 0 &&
        !badges.isLocal &&
        badges.sourceLanguage.isEmpty() &&
        !badges.isHot &&
        !badges.isUpdateSoon
    ) {
        return
    }
    // FlowRow, not Row: in narrow folded cells the pills wrap to a second line
    // instead of clipping off the edge of the caption.
    FlowRow(
        modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (badges.isHot) {
            MetaPill(
                text = stringResource(MR.strings.label_chip_hot),
                contentColor = MaterialTheme.colorScheme.primary,
            )
        }
        if (badges.isUpdateSoon) {
            MetaPill(text = stringResource(MR.strings.label_chip_update_soon))
        }
        if (badges.unreadCount > 0) {
            MetaPill(text = stringResource(MR.strings.home_unread_pill, badges.unreadCount.toInt()))
        }
        if (badges.downloadCount > 0) {
            MetaPill(text = stringResource(MR.strings.home_downloaded_pill, badges.downloadCount))
        }
        if (badges.isLocal) {
            MetaPill(text = stringResource(MR.strings.local_source))
        }
        if (badges.sourceLanguage.isNotEmpty()) {
            MetaPill(text = badges.sourceLanguage.uppercase())
        }
    }
}

@Composable
private fun MetaPill(
    text: String,
    contentColor: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    Surface(
        shape = RoundedCornerShape(50),
        color = MaterialTheme.paperElevatedColor,
        contentColor = contentColor,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

/** True when the system animator is disabled (reduced motion): intro never plays. */
private fun isAnimatorDisabled(context: Context): Boolean =
    Settings.Global.getFloat(
        context.contentResolver,
        Settings.Global.ANIMATOR_DURATION_SCALE,
        1f,
    ) == 0f

/**
 * FLIP overlay for the library-open animation. The real grid underneath is
 * already loaded and laid out, so this costs no latency: during the HOLD phase
 * the overlay shows the first covers full-size (1 column on phone widths, 2 on
 * wide widths) and records their bounds; during SHRINK it redraws each cover
 * absolutely positioned, interpolating its rect from the full-size start to
 * the real grid cell (recorded by the grid items themselves into
 * [targetBounds]) with the [LibraryOpenAnimation] stagger. Covers whose grid
 * cell is not composed yet (below the fold) fade out in place. Any press or
 * scroll on the overlay settles instantly via [onSettled].
 */
@Composable
private fun LibraryOpenAnimationOverlay(
    items: List<LibraryItem>,
    getLearnedAspect: (Long) -> Float?,
    onAspectLearned: (Long, Float) -> Unit,
    targetBounds: Map<Long, Rect>,
    rootPosition: Offset,
    topPadding: Dp,
    onSettled: () -> Unit,
) {
    val density = LocalDensity.current
    val startBounds = remember { mutableStateMapOf<Long, Rect>() }
    // -1 = still holding; otherwise ms elapsed since the shrink started.
    var shrinkElapsedMs by remember { mutableLongStateOf(-1L) }
    val itemCount = items.size

    LaunchedEffect(Unit) {
        delay(LibraryOpenAnimation.HOLD_MS)
        var startMs = -1L
        while (true) {
            val elapsed = withFrameMillis { frameMs ->
                if (startMs < 0L) startMs = frameMs
                frameMs - startMs
            }
            shrinkElapsedMs = elapsed
            if (LibraryOpenAnimation.isShrinkComplete(elapsed, itemCount)) break
        }
        onSettled()
    }

    val totalShrinkMs = LibraryOpenAnimation.totalShrinkMs(itemCount)
    val backgroundAlpha = if (shrinkElapsedMs < 0L || totalShrinkMs <= 0L) {
        1f
    } else {
        1f - (shrinkElapsedMs.toFloat() / totalShrinkMs).coerceIn(0f, 1f)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.paperBackground.copy(alpha = backgroundAlpha))
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (
                            event.type == PointerEventType.Press ||
                            event.type == PointerEventType.Scroll
                        ) {
                            event.changes.forEach { it.consume() }
                            onSettled()
                        }
                    }
                }
            },
    ) {
        if (shrinkElapsedMs < 0L) {
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val introColumns = LibraryOpenAnimation.introColumns(maxWidth.value.toInt())
                LazyVerticalGrid(
                    columns = GridCells.Fixed(introColumns),
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = 8.dp,
                        end = 8.dp,
                        top = topPadding,
                        bottom = 16.dp,
                    ),
                    horizontalArrangement = Arrangement.spacedBy(
                        CommonMangaItemDefaults.GridHorizontalSpacer,
                    ),
                    verticalArrangement = Arrangement.spacedBy(
                        CommonMangaItemDefaults.GridVerticalSpacer,
                    ),
                    userScrollEnabled = false,
                ) {
                    gridItems(items, key = { it.id }) { item ->
                        IntroCover(
                            item = item,
                            learnedAspect = getLearnedAspect(item.id),
                            onAspectLearned = { onAspectLearned(item.id, it) },
                            modifier = Modifier.onGloballyPositioned { coords ->
                                startBounds[item.id] = coords.boundsInRoot()
                            },
                        )
                    }
                }
            }
        } else {
            items.forEachIndexed { index, item ->
                val start = startBounds[item.id] ?: return@forEachIndexed
                val progress = LibraryOpenAnimation.itemProgress(
                    shrinkElapsedMs = shrinkElapsedMs,
                    index = index,
                    itemCount = itemCount,
                )
                val target = targetBounds[item.id]
                val rect = if (target != null) {
                    rectLerp(start, target, progress)
                } else {
                    start
                }
                Box(
                    modifier = Modifier
                        .offset(
                            x = with(density) { (rect.left - rootPosition.x).toDp() },
                            y = with(density) { (rect.top - rootPosition.y).toDp() },
                        )
                        .size(
                            width = with(density) { rect.width.toDp() },
                            height = with(density) { rect.height.toDp() },
                        )
                        .alpha(if (target == null) 1f - progress else 1f),
                ) {
                    IntroCover(
                        item = item,
                        learnedAspect = getLearnedAspect(item.id),
                        onAspectLearned = { onAspectLearned(item.id, it) },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
    }
}

/** A lone true-shape cover for the intro overlay — same art treatment as the
 *  grid's [HomeCover], without the caption stack. */
@Composable
private fun IntroCover(
    item: LibraryItem,
    learnedAspect: Float?,
    onAspectLearned: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val manga = item.libraryManga.manga
    var aspect by remember(manga.id) {
        mutableFloatStateOf(learnedAspect ?: COVER_PLACEHOLDER_ASPECT)
    }
    HomeCover(
        data = MangaCoverModel(
            mangaId = manga.id,
            sourceId = manga.source,
            isMangaFavorite = manga.favorite,
            url = manga.thumbnailUrl,
            lastModified = manga.coverLastModified,
        ),
        title = manga.title,
        aspectRatio = aspect,
        modifier = modifier.fillMaxWidth(),
        onAspectLearned = if (learnedAspect == null) {
            { learned ->
                aspect = learned
                onAspectLearned(learned)
            }
        } else {
            null
        },
    )
}
