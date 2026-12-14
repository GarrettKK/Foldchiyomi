package eu.kanade.presentation.browse

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.kanade.presentation.manga.components.BookPresentationFormat
import eu.kanade.presentation.manga.components.COVER_PLACEHOLDER_ASPECT
import eu.kanade.presentation.manga.components.PhysicalBookCover
import eu.kanade.presentation.manga.components.MangaCoverNatural
import eu.kanade.presentation.theme.LocalFloatingNavHeight
import eu.kanade.presentation.theme.glassChrome
import eu.kanade.presentation.theme.inkSelectedChipColors
import eu.kanade.presentation.theme.paperBackground
import eu.kanade.presentation.util.formatChapterNumber
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.GetNewStoriesViewModel
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.SearchViewModel
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.SourceFilter
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.StorefrontGenre
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.StorefrontState
import eu.kanade.tachiyomi.util.lang.toTimestampString
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Explore
import mihon.icons.materialsymbols.rounded.Search
import tachiyomi.domain.history.model.HistoryWithRelations
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.asMangaCover
import tachiyomi.i18n.*
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.adaptive.AdaptiveContentContainer
import tachiyomi.presentation.core.components.adaptive.AdaptiveGridMath
import tachiyomi.presentation.core.i18n.stringResource

/**
 * Get New Stories landing: one glass search pill with the scope line directly under it,
 * All / Manga / Comics scope chips, and — before any search — a discovery state with the
 * storefront rails plus an adaptive multi-column "Jump back in" cover grid of recently
 * sampled (read but not kept) titles instead of dead empty space. Results reuse the
 * global-search content list.
 */
@Composable
fun GetNewStoriesScreen(
    state: SearchViewModel.State,
    jumpBackIn: List<HistoryWithRelations>,
    storefront: StorefrontState,
    contentPadding: PaddingValues,
    onChangeSearchQuery: (String?) -> Unit,
    onSearch: () -> Unit,
    onChangeSearchFilter: (SourceFilter) -> Unit,
    getManga: @Composable (Manga) -> State<Manga>,
    onClickSource: (Source) -> Unit,
    onClickItem: (Manga) -> Unit,
    onLongClickItem: (Manga) -> Unit,
    onClickJumpBackIn: (Long) -> Unit,
    onOpenStorefrontTitle: (Manga) -> Unit,
    onRetryStorefront: () -> Unit,
    vibeState: GetNewStoriesViewModel.VibeUiState,
    onVibeSearchClick: () -> Unit,
    onDismissVibeSetupHint: () -> Unit,
) {
    var genre by rememberSaveable { mutableStateOf<StorefrontGenre?>(null) }
    val floatingNavHeight = LocalFloatingNavHeight.current
    val bottomClearance = contentPadding.calculateBottomPadding() + floatingNavHeight + 16.dp

    AdaptiveContentContainer(
        modifier = Modifier.background(MaterialTheme.paperBackground),
        maxContentWidth = 960.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(
                    top = contentPadding.calculateTopPadding(),
                    start = contentPadding.calculateStartPadding(LocalLayoutDirection.current),
                    end = contentPadding.calculateEndPadding(LocalLayoutDirection.current),
                ),
        ) {
            OutlinedTextField(
                value = state.searchQuery ?: "",
                onValueChange = onChangeSearchQuery,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
                    .glassChrome(RoundedCornerShape(28.dp)),
                placeholder = { Text(text = stringResource(MR.strings.action_global_search_hint)) },
                leadingIcon = {
                    Icon(
                        imageVector = MaterialSymbols.Rounded.Search,
                        contentDescription = null,
                    )
                },
                singleLine = true,
                shape = RoundedCornerShape(28.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    unfocusedContainerColor = Color.Transparent,
                    focusedContainerColor = Color.Transparent,
                    unfocusedBorderColor = Color.Transparent,
                    focusedBorderColor = Color.Transparent,
                ),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onSearch() }),
            )

            val scopeRes = when (state.sourceFilter) {
                SourceFilter.MangaOnly -> MR.strings.get_new_stories_scope_manga
                SourceFilter.ComicsOnly -> MR.strings.get_new_stories_scope_comics
                else -> MR.strings.get_new_stories_scope_all
            }
            Text(
                text = stringResource(scopeRes),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp),
            )

            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = state.sourceFilter == SourceFilter.All,
                    onClick = { onChangeSearchFilter(SourceFilter.All) },
                    label = { Text(text = stringResource(MR.strings.all)) },
                    colors = inkSelectedChipColors(),
                    modifier = Modifier.heightIn(min = 48.dp),
                )
                FilterChip(
                    selected = state.sourceFilter == SourceFilter.MangaOnly,
                    onClick = { onChangeSearchFilter(SourceFilter.MangaOnly) },
                    label = { Text(text = stringResource(MR.strings.label_manga)) },
                    colors = inkSelectedChipColors(),
                    modifier = Modifier.heightIn(min = 48.dp),
                )
                FilterChip(
                    selected = state.sourceFilter == SourceFilter.ComicsOnly,
                    onClick = { onChangeSearchFilter(SourceFilter.ComicsOnly) },
                    label = { Text(text = stringResource(MR.strings.label_comics)) },
                    colors = inkSelectedChipColors(),
                    modifier = Modifier.heightIn(min = 48.dp),
                )
                FilterChip(
                    selected = vibeState.active,
                    onClick = onVibeSearchClick,
                    leadingIcon = {
                        if (vibeState.searching) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp))
                        } else {
                            Icon(
                                imageVector = MaterialSymbols.Rounded.Explore,
                                contentDescription = null,
                            )
                        }
                    },
                    label = { Text(text = stringResource(MR.strings.vibe_search)) },
                    colors = inkSelectedChipColors(),
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }

            if (vibeState.noSuggestions) {
                Text(
                    text = stringResource(MR.strings.vibe_search_no_suggestions),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }

            if (state.searchQuery.isNullOrBlank() || state.items.isEmpty()) {
                // Never searched yet (items only exist once a search runs): discovery state.
                DiscoveryContent(
                    jumpBackIn = jumpBackIn,
                    storefront = storefront,
                    genre = genre,
                    onGenreChange = { genre = it },
                    onOpenStorefrontTitle = onOpenStorefrontTitle,
                    onRetryStorefront = onRetryStorefront,
                    bottomPadding = bottomClearance,
                    onClickJumpBackIn = onClickJumpBackIn,
                )
            } else {
                GlobalSearchContent(
                    items = state.filteredItems,
                    contentPadding = PaddingValues(bottom = bottomClearance),
                    getManga = getManga,
                    onClickSource = onClickSource,
                    onClickItem = onClickItem,
                    onLongClickItem = onLongClickItem,
                )
            }
        }
    }

    if (vibeState.showSetupHint) {
        AlertDialog(
            onDismissRequest = onDismissVibeSetupHint,
            title = { Text(text = stringResource(MR.strings.vibe_search)) },
            text = { Text(text = stringResource(MR.strings.vibe_search_setup_hint)) },
            confirmButton = {
                TextButton(onClick = onDismissVibeSetupHint) {
                    Text(text = stringResource(MR.strings.action_ok))
                }
            },
        )
    }
}

@Composable
private fun DiscoveryContent(
    jumpBackIn: List<HistoryWithRelations>,
    storefront: StorefrontState,
    genre: StorefrontGenre?,
    onGenreChange: (StorefrontGenre?) -> Unit,
    onOpenStorefrontTitle: (Manga) -> Unit,
    onRetryStorefront: () -> Unit,
    bottomPadding: Dp,
    onClickJumpBackIn: (Long) -> Unit,
) {
    val visibleGenres = if (genre == null) StorefrontGenre.entries else listOf(genre)
    val rails = remember(storefront.titles, visibleGenres) {
        visibleGenres.map { tag -> tag to storefront.titles.filter(tag::matches).take(12) }
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = bottomPadding),
    ) {
        if (!storefront.offline) {
            item(key = "storefront_genres") {
                val genreChips = remember { listOf(null) + StorefrontGenre.entries }
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(
                        items = genreChips,
                        key = { it?.name ?: "all" },
                        contentType = { "storefront_genre_chip" },
                    ) { tag ->
                        FilterChip(
                            selected = genre == tag,
                            onClick = { onGenreChange(tag) },
                            label = { Text(stringResource(tag?.labelRes() ?: MR.strings.all)) },
                            colors = inkSelectedChipColors(),
                        )
                    }
                }
            }
        }
        if (storefront.loading) {
            item(key = "storefront_loading") {
                Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }
        } else if (storefront.offline || storefront.titles.isEmpty()) {
            item(key = "storefront_empty") {
                Text(
                    text = stringResource(
                        if (storefront.offline) MR.strings.storefront_offline else MR.strings.storefront_empty,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
                TextButton(onClick = onRetryStorefront, modifier = Modifier.padding(horizontal = 8.dp)) {
                    Text(stringResource(MR.strings.action_retry))
                }
            }
        } else {
            if (genre == null) {
                item(key = "storefront_popular") {
                    StorefrontRail(
                        stringResource(MR.strings.storefront_popular),
                        storefront.titles.take(12),
                        onOpenStorefrontTitle,
                    )
                }
                item(key = "storefront_genre_heading") {
                    Text(
                        text = stringResource(MR.strings.storefront_highlights),
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.padding(start = 16.dp, top = 16.dp, end = 16.dp),
                    )
                }
            }
            items(rails, key = { "storefront_genre_${it.first.name}" }) { (tag, titles) ->
                StorefrontRail(stringResource(tag.labelRes()), titles, onOpenStorefrontTitle)
            }
        }
        if (jumpBackIn.isNotEmpty()) {
            item(key = "discovery_hint") {
                Text(
                    text = stringResource(MR.strings.get_new_stories_discovery_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
            }
            item(key = "jump_back_in_header") {
                Text(
                    text = stringResource(MR.strings.label_jump_back_in),
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp),
                )
            }
            item(key = "jump_back_in_grid") {
                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                ) {
                    val columns = AdaptiveGridMath.computeColumns(
                        availableWidthDp = maxWidth.value.coerceAtLeast(1f),
                        minCardWidthDp = 152f,
                        minColumns = 2,
                        maxColumns = 5,
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        jumpBackIn.chunked(columns).forEach { rowEntries ->
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                rowEntries.forEach { entry ->
                                    Box(modifier = Modifier.weight(1f)) {
                                        JumpBackInCard(
                                            entry = entry,
                                            onClick = { onClickJumpBackIn(entry.mangaId) },
                                        )
                                    }
                                }
                                repeat(columns - rowEntries.size) {
                                    Box(modifier = Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun StorefrontGenre.labelRes() = when (this) {
    StorefrontGenre.Action -> MR.strings.storefront_action
    StorefrontGenre.Fantasy -> MR.strings.storefront_fantasy
    StorefrontGenre.Romance -> MR.strings.storefront_romance
}

@Composable
private fun StorefrontRail(title: String, titles: List<Manga>, onOpen: (Manga) -> Unit) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.padding(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 6.dp),
    )
    if (titles.isEmpty()) {
        Text(
            text = stringResource(MR.strings.storefront_no_genre_titles),
            modifier = Modifier.padding(horizontal = 16.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }
    LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(titles, key = { "${it.source}:${it.url}" }) { manga ->
            var aspect by remember(manga.thumbnailUrl) { mutableFloatStateOf(COVER_PLACEHOLDER_ASPECT) }
            Column(
                modifier = Modifier.width(124.dp).clickable { onOpen(manga) }.padding(bottom = 6.dp),
            ) {
                MangaCoverNatural(
                    data = manga.asMangaCover(),
                    aspectRatio = aspect,
                    modifier = Modifier.fillMaxWidth().heightIn(max = 220.dp),
                    onAspectLearned = { aspect = it },
                )
                Text(
                    text = manga.title,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }
    }
}

@Composable
private fun JumpBackInCard(
    entry: HistoryWithRelations,
    onClick: () -> Unit,
) {
    var aspect by remember(entry.mangaId) { mutableFloatStateOf(COVER_PLACEHOLDER_ASPECT) }
    val readAt = remember(entry.readAt) { entry.readAt?.toTimestampString() ?: "" }

    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(4.dp),
    ) {
        PhysicalBookCover(
            data = entry.coverData,
            aspectRatio = aspect,
            format = BookPresentationFormat.BOOK,
            modifier = Modifier.fillMaxWidth(),
            onAspectLearned = { learned -> aspect = learned },
        )
        Text(
            text = entry.title,
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp),
        )
        Text(
            text = if (entry.chapterNumber > -1) {
                stringResource(
                    MR.strings.recent_manga_time,
                    formatChapterNumber(entry.chapterNumber),
                    readAt,
                )
            } else {
                stringResource(MR.strings.history_opened_time, readAt)
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}
