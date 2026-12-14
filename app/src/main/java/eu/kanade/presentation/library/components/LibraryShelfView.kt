package eu.kanade.presentation.library.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import eu.kanade.tachiyomi.ui.library.LibraryItem
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.CollectionsBookmark
import mihon.icons.materialsymbols.rounded.ViewModule
import kotlin.math.abs
import tachiyomi.domain.manga.model.MangaCover as MangaCoverModel

enum class LibraryViewMode {
    Grid,
    Shelf,
}

@Immutable
data class ShelfResumeInfo(
    val chapterLabel: String? = null,
    val isNextUp: Boolean = false,
)

@Composable
fun LibraryViewModeToggle(
    mode: LibraryViewMode,
    onModeChange: (LibraryViewMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    val pillShape = RoundedCornerShape(50)
    Row(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(pillShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh, pillShape)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, pillShape)
            .padding(3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        ViewModeSegment(
            label = "Grid",
            icon = MaterialSymbols.Rounded.ViewModule,
            selected = mode == LibraryViewMode.Grid,
            onClick = { onModeChange(LibraryViewMode.Grid) },
        )
        ViewModeSegment(
            label = "Shelf",
            icon = MaterialSymbols.Rounded.CollectionsBookmark,
            selected = mode == LibraryViewMode.Shelf,
            onClick = { onModeChange(LibraryViewMode.Shelf) },
        )
    }
}

@Composable
private fun ViewModeSegment(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val segmentShape = RoundedCornerShape(50)
    val containerColor = if (selected) {
        MaterialTheme.colorScheme.primary
    } else {
        Color.Transparent
    }
    val contentColor = if (selected) {
        MaterialTheme.colorScheme.onPrimary
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

    Row(
        modifier = Modifier
            .heightIn(min = 42.dp)
            .clip(segmentShape)
            .background(containerColor, segmentShape)
            .semantics {
                this.selected = selected
                this.role = Role.Tab
            }
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = contentColor,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = contentColor,
            maxLines = 1,
        )
    }
}

@Composable
fun LibraryShelfView(
    items: List<LibraryItem>,
    magazineIds: Set<Long>,
    categoryLabelFor: (LibraryItem) -> String,
    resumeInfoFor: (LibraryItem) -> ShelfResumeInfo,
    getLearnedAspect: (Long) -> Float?,
    onAspectLearned: (Long, Float) -> Unit,
    activeIndex: Int,
    onActiveIndexChange: (Int) -> Unit,
    onTapCover: (LibraryItem) -> Unit,
    onResumeClick: (LibraryItem) -> Unit,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
    bottomViewportInset: Dp = 0.dp,
    readingStats: ReadingStats? = null,
    showExtensionTrackPromo: Boolean = false,
    onClickExtensionTrack: () -> Unit = {},
    onDismissExtensionTrackPromo: () -> Unit = {},
) {
    if (items.isEmpty()) {
        // The empty message replaces the deck and metadata, but the global
        // cards are not title-dependent: the Extension Track way in and the
        // reading stats stay visible for an empty filter too, as in Grid.
        Column(
            modifier = modifier
                .fillMaxSize()
                .padding(bottom = bottomViewportInset)
                .verticalScroll(rememberScrollState())
                .padding(contentPadding)
                .padding(horizontal = 20.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.padding(top = 48.dp),
            ) {
                Icon(
                    imageVector = MaterialSymbols.Rounded.CollectionsBookmark,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(40.dp),
                )
                Text(
                    text = "Your shelf is empty",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = "Titles in this category will appear here",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
            ShelfGlobalCards(
                readingStats = readingStats,
                showExtensionTrackPromo = showExtensionTrackPromo,
                onClickExtensionTrack = onClickExtensionTrack,
                onDismissExtensionTrackPromo = onDismissExtensionTrackPromo,
            )
        }
        return
    }

    val coercedIndex = activeIndex.coerceIn(0, items.lastIndex)
    val activeItem = items[coercedIndex]
    val activeManga = activeItem.libraryManga.manga
    val surfaceColor = MaterialTheme.colorScheme.surface

    Box(modifier = modifier.fillMaxSize()) {
        // Soft cover-art backdrop synced to the active title; no blur layers for 6 GB RAM safety.
        AsyncImage(
            model = activeManga.toCoverModel(),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = 1.15f
                    scaleY = 1.15f
                    alpha = 0.36f
                },
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colorStops = arrayOf(
                            0.0f to surfaceColor.copy(alpha = 0.72f),
                            0.55f to surfaceColor.copy(alpha = 0.94f),
                            1.0f to surfaceColor,
                        ),
                    ),
                ),
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(bottom = bottomViewportInset)
                .verticalScroll(rememberScrollState())
                .padding(contentPadding)
                .padding(horizontal = 20.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            // Top-aligned on purpose: a centred arrangement inside a
            // fillMaxSize scrollable column can push the first children (the
            // deck, then the card's header lines) above the visible origin
            // when the content is taller than the viewport, and the scroll
            // range cannot recover them — the deck "vanishes" and the shelf
            // reads as a sheet over the backdrop art. The empty state above
            // already uses this top-aligned form.
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            // Shelf-by-posture (Road to 2.0): a wide window — foldable open or
            // tablet — gets the Netflix-style rail of big covers; a narrow one
            // (phone / folded cover screen) keeps the single hero deck. The
            // decision uses the width this pane actually gets, so the two-pane
            // detail layout falls back to the deck in its narrower start pane.
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                if (shelfUsesRail(maxWidth.value, items.size)) {
                    ShelfCoverRail(
                        items = items,
                        coercedIndex = coercedIndex,
                        getLearnedAspect = getLearnedAspect,
                        onAspectLearned = onAspectLearned,
                        onActiveIndexChange = onActiveIndexChange,
                        onTapCover = onTapCover,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    ShelfCoverDeck(
                        items = items,
                        coercedIndex = coercedIndex,
                        magazineIds = magazineIds,
                        getLearnedAspect = getLearnedAspect,
                        onAspectLearned = onAspectLearned,
                        onActiveIndexChange = onActiveIndexChange,
                        onTapCover = onTapCover,
                    )
                }
            }

            ShelfMetadataCard(
                item = activeItem,
                index = coercedIndex,
                totalCount = items.size,
                categoryLabel = categoryLabelFor(activeItem),
                resumeInfo = resumeInfoFor(activeItem),
                onResumeClick = { onResumeClick(activeItem) },
            )

            // The Library Home cards live in Shelf mode too, below the
            // metadata card in the same scroll.
            ShelfGlobalCards(
                readingStats = readingStats,
                showExtensionTrackPromo = showExtensionTrackPromo,
                onClickExtensionTrack = onClickExtensionTrack,
                onDismissExtensionTrackPromo = onDismissExtensionTrackPromo,
            )
        }
    }
}

/**
 * The global (not title-dependent) Library Home cards as they appear in
 * Shelf mode: the Extension Track way in — promo until dismissed, then the
 * permanent entry row — and the "Your reading, gently" stats card when
 * there are stats. Rendered under the shelf content and in the empty
 * state alike.
 */
@Composable
private fun ShelfGlobalCards(
    readingStats: ReadingStats?,
    showExtensionTrackPromo: Boolean,
    onClickExtensionTrack: () -> Unit,
    onDismissExtensionTrackPromo: () -> Unit,
) {
    if (showExtensionTrackPromo) {
        ExtensionTrackPromoCard(
            onClick = onClickExtensionTrack,
            onDismiss = onDismissExtensionTrackPromo,
        )
    } else {
        ExtensionTrackEntryRow(onClick = onClickExtensionTrack)
    }

    if (readingStats != null) {
        ReadingGentlyCard(stats = readingStats)
    }
}

@Composable
private fun ShelfCoverDeck(
    items: List<LibraryItem>,
    coercedIndex: Int,
    magazineIds: Set<Long>,
    getLearnedAspect: (Long) -> Float?,
    onAspectLearned: (Long, Float) -> Unit,
    onActiveIndexChange: (Int) -> Unit,
    onTapCover: (LibraryItem) -> Unit,
) {
    val density = LocalDensity.current
    val thresholdPx = with(density) { 90.dp.toPx() }
    val flyOutPx = with(density) { 320.dp.toPx() }
    val dragOffsetX = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()

    val currentIndex by rememberUpdatedState(coercedIndex)
    val currentItems by rememberUpdatedState(items)
    val currentOnIndexChange by rememberUpdatedState(onActiveIndexChange)

    LaunchedEffect(coercedIndex) {
        if (dragOffsetX.value != 0f) {
            dragOffsetX.snapTo(0f)
        }
    }

    val maxBackDepth = minOf(items.size - 1, 3)
    val dragProgress = (abs(dragOffsetX.value) / thresholdPx).coerceIn(0f, 1f)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(320.dp),
        contentAlignment = Alignment.Center,
    ) {
        for (depth in maxBackDepth downTo 0) {
            val itemIndex = (coercedIndex + depth) % items.size
            val cardItem = items[itemIndex]
            val isTop = depth == 0
            val isMagazine = cardItem.id in magazineIds
            val aspect = (getLearnedAspect(cardItem.id) ?: 0.68f).coerceIn(0.45f, 1.6f)

            val maxDeckHeight = 300.dp
            val maxDeckWidth = 240.dp
            val rawWidth = maxDeckHeight * aspect
            val (cardWidth, cardHeight) = if (rawWidth <= maxDeckWidth) {
                rawWidth to maxDeckHeight
            } else {
                maxDeckWidth to (maxDeckWidth / aspect)
            }

            val effectiveDepth = if (isTop) 0f else (depth - dragProgress).coerceAtLeast(0f)
            val stackOffsetX = with(density) { (effectiveDepth * 18f).dp.toPx() }
            val stackScale = 1f - effectiveDepth * 0.06f
            val stackRotation = effectiveDepth * 2.5f
            val stackAlpha = (1f - effectiveDepth * 0.14f).coerceIn(0.45f, 1f)

            val gestureModifier = if (isTop) {
                Modifier
                    .pointerInput(items.size, coercedIndex) {
                        val velocityTracker = VelocityTracker()
                        detectHorizontalDragGestures(
                            onDragStart = {
                                velocityTracker.resetTracking()
                            },
                            onHorizontalDrag = { change, dragAmount ->
                                change.consume()
                                velocityTracker.addPointerInputChange(change)
                                scope.launch {
                                    dragOffsetX.snapTo(dragOffsetX.value + dragAmount)
                                }
                            },
                            onDragEnd = {
                                val velocityX = velocityTracker.calculateVelocity().x
                                val offset = dragOffsetX.value
                                val count = currentItems.size
                                val shouldFlick = count > 1 &&
                                    (abs(offset) > thresholdPx || abs(velocityX) > 650f)
                                if (shouldFlick) {
                                    val goNext = if (abs(offset) > thresholdPx) {
                                        offset < 0f
                                    } else {
                                        velocityX < 0f
                                    }
                                    scope.launch {
                                        dragOffsetX.animateTo(
                                            targetValue = if (goNext) -flyOutPx else flyOutPx,
                                            animationSpec = tween(durationMillis = 140),
                                        )
                                        val nextIndex = if (goNext) {
                                            (currentIndex + 1) % count
                                        } else {
                                            (currentIndex - 1 + count) % count
                                        }
                                        currentOnIndexChange(nextIndex)
                                        dragOffsetX.snapTo(0f)
                                    }
                                } else {
                                    scope.launch {
                                        dragOffsetX.animateTo(
                                            targetValue = 0f,
                                            animationSpec = spring(
                                                dampingRatio = Spring.DampingRatioMediumBouncy,
                                                stiffness = Spring.StiffnessMedium,
                                            ),
                                        )
                                    }
                                }
                            },
                            onDragCancel = {
                                scope.launch {
                                    dragOffsetX.animateTo(
                                        targetValue = 0f,
                                        animationSpec = spring(
                                            dampingRatio = Spring.DampingRatioMediumBouncy,
                                            stiffness = Spring.StiffnessMedium,
                                        ),
                                    )
                                }
                            },
                        )
                    }
                    .clickable { onTapCover(cardItem) }
            } else {
                Modifier
            }

            val coverShape = RoundedCornerShape(12.dp)
            Box(
                modifier = Modifier
                    .graphicsLayer {
                        if (isTop) {
                            translationX = dragOffsetX.value
                            rotationZ = (dragOffsetX.value / thresholdPx).coerceIn(-1.5f, 1.5f) * 8f
                        } else {
                            translationX = stackOffsetX
                            scaleX = stackScale
                            scaleY = stackScale
                            rotationZ = stackRotation
                            alpha = stackAlpha
                        }
                    }
                    .then(gestureModifier),
                contentAlignment = Alignment.Center,
            ) {
                if (isTop && !isMagazine) {
                    // Subtle stacked paper-edge backing for non-magazine titles.
                    Box(
                        modifier = Modifier
                            .offset(x = 4.dp, y = 4.dp)
                            .width(cardWidth)
                            .height(cardHeight)
                            .clip(coverShape)
                            .background(MaterialTheme.colorScheme.surfaceContainerHighest, coverShape)
                            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, coverShape),
                    )
                }

                Box(
                    modifier = Modifier
                        .width(cardWidth)
                        .height(cardHeight)
                        .shadow(
                            elevation = if (isTop) 12.dp else (6 - depth).coerceAtLeast(2).dp,
                            shape = coverShape,
                        )
                        .clip(coverShape)
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh, coverShape),
                ) {
                    AsyncImage(
                        model = cardItem.libraryManga.manga.toCoverModel(),
                        contentDescription = cardItem.libraryManga.manga.title,
                        contentScale = ContentScale.Fit,
                        onSuccess = { state ->
                            val image = state.result.image
                            if (image.width > 0 && image.height > 0) {
                                onAspectLearned(
                                    cardItem.id,
                                    image.width.toFloat() / image.height.toFloat(),
                                )
                            }
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
    }
}

/** Shelf-by-posture decision: the rail needs a genuinely wide pane and enough books to fill it. */
internal fun shelfUsesRail(paneWidthDp: Float, itemCount: Int): Boolean =
    paneWidthDp >= 600f && itemCount >= 3

/** How many cover slots the rail aims to show at once for a pane width. */
internal fun shelfRailVisibleTarget(paneWidthDp: Float): Int = when {
    paneWidthDp >= 950f -> 5
    paneWidthDp >= 700f -> 4
    else -> 3
}

/** Index of the item whose centre sits closest to the viewport centre, or null when empty. */
internal fun shelfRailCenteredIndex(
    itemIndices: List<Int>,
    itemCentersPx: List<Int>,
    viewportCenterPx: Int,
): Int? {
    if (itemIndices.isEmpty() || itemIndices.size != itemCentersPx.size) return null
    var best = 0
    var bestDistance = Int.MAX_VALUE
    for (i in itemCentersPx.indices) {
        val distance = abs(itemCentersPx[i] - viewportCenterPx)
        if (distance < bestDistance) {
            bestDistance = distance
            best = i
        }
    }
    return itemIndices[best]
}

/**
 * Wide-window Shelf: a horizontal rail of big true-shape covers (Netflix-style,
 * about five across on a tablet, fewer in a narrower pane). The active book sits
 * centred at full size with its neighbours slightly smaller beside it; tapping a
 * neighbour centres it, tapping the centred book opens it. Emphasis is size and
 * shadow only — the art itself stays clean and uncropped. Only visible covers
 * are composed, so the rail stays light on 6 GB tablets.
 */
@Composable
private fun ShelfCoverRail(
    items: List<LibraryItem>,
    coercedIndex: Int,
    getLearnedAspect: (Long) -> Float?,
    onAspectLearned: (Long, Float) -> Unit,
    onActiveIndexChange: (Int) -> Unit,
    onTapCover: (LibraryItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier = modifier) {
        val railWidth = maxWidth
        val slotWidth = railWidth / shelfRailVisibleTarget(railWidth.value)
        val coverHeight = 300.dp
        val coverShape = RoundedCornerShape(12.dp)
        val listState = rememberLazyListState(initialFirstVisibleItemIndex = coercedIndex)
        val scope = rememberCoroutineScope()
        val currentIndex by rememberUpdatedState(coercedIndex)
        val currentOnIndexChange by rememberUpdatedState(onActiveIndexChange)

        // Once scrolling settles, the cover nearest the centre becomes active
        // so the metadata card below the rail follows the rail.
        LaunchedEffect(listState) {
            snapshotFlow { listState.isScrollInProgress }
                .distinctUntilChanged()
                .filter { !it }
                .collect {
                    val layout = listState.layoutInfo
                    val centered = shelfRailCenteredIndex(
                        itemIndices = layout.visibleItemsInfo.map { it.index },
                        itemCentersPx = layout.visibleItemsInfo.map { it.offset + it.size / 2 },
                        viewportCenterPx = (layout.viewportStartOffset + layout.viewportEndOffset) / 2,
                    )
                    if (centered != null && centered != currentIndex) {
                        currentOnIndexChange(centered)
                    }
                }
        }

        LazyRow(
            state = listState,
            flingBehavior = rememberSnapFlingBehavior(listState),
            contentPadding = PaddingValues(horizontal = (railWidth - slotWidth) / 2),
            modifier = Modifier
                .fillMaxWidth()
                .height(320.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            itemsIndexed(
                items = items,
                key = { _, item -> item.id },
                contentType = { _, _ -> "shelf_cover" },
            ) { index, item ->
                val isActive = index == coercedIndex
                val aspect = (getLearnedAspect(item.id) ?: 0.68f).coerceIn(0.45f, 1.6f)
                var itemCoverWidth = coverHeight * aspect
                var itemCoverHeight = coverHeight
                if (itemCoverWidth > slotWidth - 16.dp) {
                    itemCoverWidth = slotWidth - 16.dp
                    itemCoverHeight = itemCoverWidth / aspect
                }

                Box(
                    modifier = Modifier
                        .width(slotWidth)
                        .height(320.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .width(itemCoverWidth)
                            .height(itemCoverHeight)
                            .graphicsLayer {
                                val scale = if (isActive) 1f else 0.9f
                                scaleX = scale
                                scaleY = scale
                            }
                            .shadow(
                                elevation = if (isActive) 12.dp else 4.dp,
                                shape = coverShape,
                            )
                            .clip(coverShape)
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh, coverShape)
                            .semantics {
                                selected = isActive
                                role = Role.Button
                            }
                            .clickable {
                                if (isActive) {
                                    onTapCover(item)
                                } else {
                                    onActiveIndexChange(index)
                                    scope.launch { listState.animateScrollToItem(index) }
                                }
                            },
                    ) {
                        AsyncImage(
                            model = item.libraryManga.manga.toCoverModel(),
                            contentDescription = item.libraryManga.manga.title,
                            contentScale = ContentScale.Fit,
                            onSuccess = { state ->
                                val image = state.result.image
                                if (image.width > 0 && image.height > 0) {
                                    onAspectLearned(
                                        item.id,
                                        image.width.toFloat() / image.height.toFloat(),
                                    )
                                }
                            },
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ShelfMetadataCard(
    item: LibraryItem,
    index: Int,
    totalCount: Int,
    categoryLabel: String,
    resumeInfo: ShelfResumeInfo,
    onResumeClick: () -> Unit,
) {
    val cardShape = RoundedCornerShape(24.dp)
    val manga = item.libraryManga.manga
    val author = manga.author?.trim().orEmpty()
    val ctaLabel = if (!resumeInfo.chapterLabel.isNullOrBlank()) {
        "Resume • ${resumeInfo.chapterLabel}"
    } else {
        "Start reading"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 420.dp)
            .shadow(elevation = 6.dp, shape = cardShape)
            .clip(cardShape)
            .background(
                color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.88f),
                shape = cardShape,
            )
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, cardShape)
            .padding(horizontal = 20.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = buildAnnotatedString {
                withStyle(
                    SpanStyle(
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold,
                    ),
                ) {
                    append(categoryLabel.uppercase())
                }
                withStyle(
                    SpanStyle(
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    ),
                ) {
                    append(" • ${index + 1} of $totalCount")
                }
            },
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )

        Text(
            text = manga.title,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )

        if (author.isNotBlank()) {
            Text(
                text = author,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Text(
            text = "${item.libraryManga.totalChapters} chapters · ${item.downloadCount} downloaded · ${item.unreadCount} unread",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )

        Spacer(modifier = Modifier.height(6.dp))

        Button(
            onClick = onResumeClick,
            shape = RoundedCornerShape(50),
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
        ) {
            Text(
                text = ctaLabel,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Text(
            text = "Flick the cover off the deck · tap to open",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp),
        )
    }
}

private fun tachiyomi.domain.manga.model.Manga.toCoverModel(): MangaCoverModel = MangaCoverModel(
    mangaId = id,
    sourceId = source,
    isMangaFavorite = favorite,
    url = thumbnailUrl,
    lastModified = coverLastModified,
)
