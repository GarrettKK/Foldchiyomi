package eu.kanade.presentation.library.components

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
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
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImage
import eu.kanade.tachiyomi.ui.library.LibraryItem
import kotlin.math.abs
import kotlinx.coroutines.launch
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.CollectionsBookmark
import mihon.icons.materialsymbols.rounded.ViewModule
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
    compact: Boolean = false,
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
            compact = compact,
            label = "Grid",
            icon = MaterialSymbols.Rounded.ViewModule,
            selected = mode == LibraryViewMode.Grid,
            onClick = { onModeChange(LibraryViewMode.Grid) },
        )
        ViewModeSegment(
            compact = compact,
            label = "My Shelf",
            icon = MaterialSymbols.Rounded.CollectionsBookmark,
            selected = mode == LibraryViewMode.Shelf,
            onClick = { onModeChange(LibraryViewMode.Shelf) },
        )
    }
}

@Composable
private fun ViewModeSegment(
    compact: Boolean,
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
            .heightIn(min = 48.dp)
            .widthIn(min = 48.dp)
            .clip(segmentShape)
            .background(containerColor, segmentShape)
            .semantics {
                this.selected = selected
                this.role = Role.Tab
            }
            .clickable(onClick = onClick)
            .padding(horizontal = if (compact) 15.dp else 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = if (compact) label else null,
            tint = contentColor,
            modifier = Modifier.size(18.dp),
        )
        if (!compact) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = contentColor,
                maxLines = 1,
            )
        }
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
    updateCard: (@Composable () -> Unit)? = null,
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
            // The update card heads the Shelf too, as it heads the Grid.
            updateCard?.invoke()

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
    val groups = remember(items, magazineIds) {
        shelfGroups(
            items.map { item ->
                val manga = item.libraryManga.manga
                ShelfTitle(manga.source, item.sourceLanguage, manga.title, item.id in magazineIds)
            },
        )
    }
    val seriesIndex = remember(groups, coercedIndex) { groups.indexOfFirst { coercedIndex in it } }
    val group = groups[seriesIndex]
    val covers = remember(items, groups, coercedIndex) {
        groups.mapIndexed { index, volumes ->
            if (index == seriesIndex) activeItem else items[volumes.first()]
        }
    }
    val activeManga = activeItem.libraryManga.manga
    var expandedId by rememberSaveable { mutableStateOf<Long?>(null) }
    val expand: () -> Unit = {
        if (group.size > 1) expandedId = activeItem.id else onTapCover(activeItem)
    }
    if (expandedId == activeItem.id && group.size > 1) {
        VolumeGallery(
            volumes = group.map { items[it] },
            onDismiss = { expandedId = null },
            onSelect = { volume ->
                expandedId = null
                onActiveIndexChange(items.indexOfFirst { it.id == volume.id })
                onTapCover(volume)
            },
        )
    } else if (expandedId != null) {
        LaunchedEffect(activeItem.id, group) { expandedId = null }
    }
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
            // The update card heads the Shelf too, as it heads the Grid.
            updateCard?.invoke()

            // Dispose the deck's gesture scope and drag offset if a flick's targets change.
            val coverIds = remember(covers) { covers.map { it.id } }
            key(groups, coverIds) {
                ShelfCoverDeck(
                    items = covers,
                    coercedIndex = seriesIndex,
                    magazineIds = magazineIds,
                    getLearnedAspect = getLearnedAspect,
                    onAspectLearned = onAspectLearned,
                    onActiveIndexChange = { onActiveIndexChange(groups[it].first()) },
                    onTapCover = { onTapCover(activeItem) },
                    onExpand = expand,
                )
            }

            ShelfMetadataCard(
                item = activeItem,
                index = seriesIndex,
                totalCount = groups.size,
                volumeCount = group.size,
                onExpand = expand,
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
    onExpand: () -> Unit,
) {
    val density = LocalDensity.current
    val thresholdPx = with(density) { 90.dp.toPx() }
    val flyOutPx = with(density) { 480.dp.toPx() }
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

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 320.dp)
            .padding(vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        for (depth in maxBackDepth downTo 0) {
            val direction = if (dragOffsetX.value > 0f) -1 else 1
            val itemIndex = (coercedIndex + direction * depth + items.size) % items.size
            val cardItem = items[itemIndex]
            val isTop = depth == 0
            val isMagazine = cardItem.id in magazineIds
            val aspect = (getLearnedAspect(cardItem.id) ?: 0.68f).coerceIn(0.45f, 1.6f)

            val maxDeckHeight = maxWidth.coerceIn(300.dp, 420.dp)
            val maxDeckWidth = (maxWidth * 0.78f).coerceAtMost(320.dp)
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
                        // The release decision reads these synchronous
                        // accumulators, never the Animatable: the offset was
                        // previously read back from dragOffsetX at release,
                        // but that value is fed by fire-and-forget launched
                        // snapTo calls and can lag the finger, and the
                        // tracker's release-instant estimate alone
                        // under-reads short flicks (it only ever sees
                        // post-touch-slop samples, tail-weighted), so real
                        // flicks evaluated as settles and sprang back.
                        var totalDragX = 0f
                        var dragStartMs = 0L
                        detectHorizontalDragGestures(
                            onDragStart = {
                                velocityTracker.resetTracking()
                                totalDragX = 0f
                                dragStartMs = SystemClock.uptimeMillis()
                            },
                            onHorizontalDrag = { change, dragAmount ->
                                change.consume()
                                velocityTracker.addPointerInputChange(change)
                                totalDragX += dragAmount
                                scope.launch {
                                    dragOffsetX.snapTo(totalDragX)
                                }
                            },
                            onDragEnd = {
                                val count = currentItems.size
                                val trackerVelocityX = velocityTracker.calculateVelocity().x
                                val elapsedSec = (SystemClock.uptimeMillis() - dragStartMs) / 1000f
                                val averageVelocityX = if (elapsedSec > 0f) {
                                    totalDragX / elapsedSec
                                } else {
                                    0f
                                }
                                val velocityX = if (abs(averageVelocityX) > abs(trackerVelocityX)) {
                                    averageVelocityX
                                } else {
                                    trackerVelocityX
                                }
                                val delta = shelfFlickDelta(
                                    offsetPx = totalDragX,
                                    velocityXPx = velocityX,
                                    itemCount = count,
                                    thresholdPx = thresholdPx,
                                )
                                if (delta != 0) {
                                    val goNext = delta > 0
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
                    .combinedClickable(
                        onClick = { onTapCover(cardItem) },
                        onLongClickLabel = "Explore series",
                        onLongClick = onExpand,
                    )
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

/**
 * Release decision for a shelf deck flick: +1 advances to the next book,
 * -1 goes back to the previous one, 0 settles back onto the current book.
 * Distance past the bar decides by drag direction; below it, only a fast
 * enough release velocity carries the flick, judged by its direction.
 */
internal fun shelfFlickDelta(
    offsetPx: Float,
    velocityXPx: Float,
    itemCount: Int,
    thresholdPx: Float,
    velocityThresholdPx: Float = 650f,
): Int {
    if (itemCount <= 1) return 0
    val byDistance = abs(offsetPx) > thresholdPx
    if (!byDistance && abs(velocityXPx) <= velocityThresholdPx) return 0
    val goNext = if (byDistance) offsetPx < 0f else velocityXPx < 0f
    return if (goNext) 1 else -1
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

@Composable
private fun VolumeGallery(
    volumes: List<LibraryItem>,
    onDismiss: () -> Unit,
    onSelect: (LibraryItem) -> Unit,
) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(modifier = Modifier.fillMaxSize()) {
            Column(modifier = Modifier.safeDrawingPadding().padding(horizontal = 16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "${volumes.size} volumes",
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onDismiss) { Text("Back to shelf") }
                }
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(150.dp),
                    contentPadding = PaddingValues(vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(20.dp),
                ) {
                    items(volumes, key = { it.id }) { volume ->
                        val manga = volume.libraryManga.manga
                        Column(
                            modifier = Modifier.clickable { onSelect(volume) },
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            AsyncImage(
                                model = manga.toCoverModel(),
                                contentDescription = null,
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxWidth().aspectRatio(0.68f),
                            )
                            Text(
                                text = manga.title,
                                textAlign = TextAlign.Center,
                                style = MaterialTheme.typography.titleSmall,
                            )
                        }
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
    volumeCount: Int,
    onExpand: () -> Unit,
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

        if (volumeCount > 1) {
            TextButton(onClick = onExpand) { Text("View all $volumeCount volumes") }
        }
        Text(
            text = if (volumeCount > 1) "Hold the cover to see all volumes" else "Swipe to browse · Tap for details",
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
