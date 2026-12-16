package eu.kanade.presentation.updates

import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.components.relativeDateText
import eu.kanade.presentation.manga.components.COVER_PLACEHOLDER_ASPECT
import eu.kanade.presentation.manga.components.ChapterDownloadAction
import eu.kanade.presentation.manga.components.ChapterDownloadIndicator
import eu.kanade.presentation.manga.components.DotSeparatorText
import eu.kanade.presentation.manga.components.MangaCoverNatural
import eu.kanade.presentation.theme.InkSection
import eu.kanade.presentation.theme.inkPanel
import eu.kanade.presentation.util.relativeTimeSpanString
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.ui.updates.UpdatesItem
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Download
import mihon.icons.materialsymbols.rounded.ExpandMore
import mihon.icons.materialsymbols.roundedfilled.Bookmark
import mihon.icons.materialsymbols.roundedfilled.Circle
import tachiyomi.domain.updates.model.UpdatesWithRelations
import tachiyomi.i18n.*
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.DISABLED_ALPHA
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.selectedBackground

internal fun LazyListScope.updatesLastUpdatedItem(
    lastUpdated: Long,
) {
    item(key = "updates-lastUpdated") {
        Box(
            modifier = Modifier
                .animateItem(fadeInSpec = null, fadeOutSpec = null)
                .padding(horizontal = MaterialTheme.padding.medium, vertical = MaterialTheme.padding.small),
        ) {
            Text(
                // A plain status line: "Never" over a screen full of updates read as
                // broken; say "not checked yet" until the first check has happened.
                text = if (lastUpdated <= 0L) {
                    stringResource(MR.strings.updates_not_checked_yet)
                } else {
                    stringResource(MR.strings.updates_last_update_info, relativeTimeSpanString(lastUpdated))
                },
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

internal fun LazyListScope.updatesUiItems(
    uiModels: List<UpdatesUiModel>,
    selectionMode: Boolean,
    isScrolledCompact: Boolean = false,
    expandedWhileTucked: Set<String> = emptySet(),
    onToggleCompactGroup: (String) -> Unit = {},
    onUpdateSelected: (UpdatesItem, Boolean, Boolean) -> Unit,
    onClickCover: (UpdatesItem) -> Unit,
    onClickUpdate: (UpdatesItem) -> Unit,
    onDownloadChapter: (List<UpdatesItem>, ChapterDownloadAction) -> Unit,
    onToggleTitleGroup: (String) -> Unit,
) {
    items(
        items = uiModels,
        contentType = {
            when (it) {
                is UpdatesUiModel.Header -> "header"
                is UpdatesUiModel.TitleHeader -> "titleHeader"
                is UpdatesUiModel.Item -> "item"
                is UpdatesUiModel.GroupToggle -> "groupToggle"
            }
        },
        key = {
            when (it) {
                is UpdatesUiModel.Header -> "updatesHeader-${it.hashCode()}"
                is UpdatesUiModel.TitleHeader -> "updatesTitle-${it.groupKey}"
                is UpdatesUiModel.Item -> "updates-${it.item.update.mangaId}-${it.item.update.chapterId}"
                is UpdatesUiModel.GroupToggle -> "updatesToggle-${it.groupKey}"
            }
        },
    ) { item ->
        when (item) {
            is UpdatesUiModel.Header -> {
                InkSection(
                    modifier = Modifier.animateItem(),
                    text = relativeDateText(item.date),
                )
            }
            is UpdatesUiModel.TitleHeader -> {
                val expandedInCompactMode = isScrolledCompact && item.groupKey in expandedWhileTucked
                val compactTucked = isScrolledCompact && !expandedInCompactMode
                UpdatesTitleHeader(
                    modifier = Modifier.animateItem(),
                    titleHeader = item,
                    selectionMode = selectionMode,
                    compactTucked = compactTucked,
                    isScrolledCompact = isScrolledCompact,
                    expandedInCompactMode = expandedInCompactMode,
                    onClickCover = { onClickCover(item.item) }.takeIf { !selectionMode },
                    onDownloadAll = {
                        onDownloadChapter(
                            item.chapters.filter {
                                it.downloadStateProvider() == Download.State.NOT_DOWNLOADED
                            },
                            ChapterDownloadAction.START,
                        )
                    }.takeIf { !selectionMode },
                    onToggle = {
                        if (isScrolledCompact) {
                            onToggleCompactGroup(item.groupKey)
                        } else {
                            onToggleTitleGroup(item.groupKey)
                        }
                    },
                )
            }
            is UpdatesUiModel.GroupToggle -> {
                UpdatesGroupToggle(
                    modifier = Modifier.animateItem(),
                    groupToggle = item,
                    enabled = !selectionMode,
                    onToggle = { onToggleTitleGroup(item.groupKey) },
                )
            }
            is UpdatesUiModel.Item -> {
                val updatesItem = item.item
                UpdatesUiItem(
                    modifier = Modifier
                        .animateItem()
                        .padding(start = 28.dp),
                    update = updatesItem.update,
                    selected = updatesItem.selected,
                    grouped = true,
                    readProgress = updatesItem.update.lastPageRead
                        .takeIf { !updatesItem.update.read && it > 0L }
                        ?.let {
                            stringResource(
                                MR.strings.chapter_progress,
                                it + 1,
                            )
                        },
                    onLongClick = {
                        onUpdateSelected(updatesItem, !updatesItem.selected, true)
                    },
                    onClick = {
                        when {
                            selectionMode -> onUpdateSelected(updatesItem, !updatesItem.selected, false)
                            else -> onClickUpdate(updatesItem)
                        }
                    },
                    onClickCover = { onClickCover(updatesItem) }.takeIf { !selectionMode },
                    onDownloadChapter = { action: ChapterDownloadAction ->
                        onDownloadChapter(listOf(updatesItem), action)
                    }.takeIf { !selectionMode },
                    downloadStateProvider = updatesItem.downloadStateProvider,
                    downloadProgressProvider = updatesItem.downloadProgressProvider,
                )
            }
        }
    }
}

/**
 * One title's header row within a date section: whole true-shape cover, the title,
 * a caption pill with the new-chapter count (state lives in the caption, never on
 * the art), one Download-all action for the whole group, and the expand chevron.
 * When [compactTucked] is active while scrolled, renders as a single-row compact card
 * that expands its chapter rows in place on tap.
 */
@Composable
private fun UpdatesTitleHeader(
    titleHeader: UpdatesUiModel.TitleHeader,
    selectionMode: Boolean,
    compactTucked: Boolean,
    isScrolledCompact: Boolean,
    expandedInCompactMode: Boolean,
    onClickCover: (() -> Unit)?,
    onDownloadAll: (() -> Unit)?,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val update = titleHeader.item.update
    var coverAspect by remember(update.mangaId) { mutableFloatStateOf(COVER_PLACEHOLDER_ASPECT) }
    val chapterCount = titleHeader.chapters.size
    // Mirrors COLLAPSED_GROUP_SIZE in UpdatesViewModel: at or below it every chapter
    // is already visible, so in non-compact mode the header only toggles > 3 chapters;
    // when compact-tucked on scroll, tapping any tucked card expands it in place.
    val collapsible = isScrolledCompact || chapterCount > 3
    val hasUndownloaded = titleHeader.chapters.any {
        it.downloadStateProvider() == Download.State.NOT_DOWNLOADED
    }

    Row(
        modifier = modifier
            .inkPanel()
            .clickable(enabled = !selectionMode && collapsible, onClick = onToggle)
            .height(if (compactTucked) 58.dp else 76.dp)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MangaCoverNatural(
            data = update.coverData,
            aspectRatio = coverAspect,
            modifier = Modifier
                .padding(vertical = 6.dp)
                .fillMaxHeight(),
            onAspectLearned = { learned -> coverAspect = learned },
            onClick = onClickCover,
        )

        Column(
            modifier = Modifier
                .padding(horizontal = MaterialTheme.padding.medium)
                .weight(1f),
        ) {
            Text(
                text = update.mangaTitle,
                maxLines = if (compactTucked) 1 else 2,
                style = MaterialTheme.typography.titleSmall,
                overflow = TextOverflow.Ellipsis,
            )

            Spacer(modifier = Modifier.height(if (compactTucked) 2.dp else 4.dp))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    shape = MaterialTheme.shapes.small,
                ) {
                    Text(
                        text = pluralStringResource(
                            MR.plurals.updates_group_new_chapters,
                            chapterCount,
                            chapterCount,
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
                if (compactTucked) {
                    Text(
                        text = stringResource(MR.strings.updates_tap_to_expand),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        if (onDownloadAll != null && hasUndownloaded) {
            TextButton(onClick = onDownloadAll) {
                Icon(
                    imageVector = MaterialSymbols.Rounded.Download,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(text = stringResource(MR.strings.updates_group_download_all))
            }
        }

        if (!selectionMode && collapsible) {
            val rotated = if (isScrolledCompact) expandedInCompactMode else titleHeader.expanded
            Icon(
                imageVector = MaterialSymbols.Rounded.ExpandMore,
                contentDescription = null,
                modifier = Modifier.graphicsLayer {
                    rotationZ = if (rotated) 180f else 0f
                },
            )
        }
    }
}

@Composable
private fun UpdatesGroupToggle(
    groupToggle: UpdatesUiModel.GroupToggle,
    enabled: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .clickable(enabled = enabled, onClick = onToggle)
            .padding(
                start = 28.dp + MaterialTheme.padding.medium,
                end = MaterialTheme.padding.medium,
                top = 8.dp,
                bottom = 8.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = if (groupToggle.expanded) {
                stringResource(MR.strings.updates_group_show_fewer)
            } else {
                stringResource(MR.strings.updates_group_show_all_chapters, groupToggle.chapterCount)
            },
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
        )
        Icon(
            imageVector = MaterialSymbols.Rounded.ExpandMore,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .padding(start = 4.dp)
                .height(18.dp)
                .graphicsLayer { rotationZ = if (groupToggle.expanded) 180f else 0f },
        )
    }
}

@Composable
private fun UpdatesUiItem(
    update: UpdatesWithRelations,
    selected: Boolean,
    readProgress: String?,
    grouped: Boolean = false,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onClickCover: (() -> Unit)?,
    onDownloadChapter: ((ChapterDownloadAction) -> Unit)?,
    // Download Indicator
    downloadStateProvider: () -> Download.State,
    downloadProgressProvider: () -> Int,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    val textAlpha = if (update.read) DISABLED_ALPHA else 1f
    var coverAspect by remember(update.mangaId) { mutableFloatStateOf(COVER_PLACEHOLDER_ASPECT) }

    Row(
        modifier = modifier
            .then(if (grouped) Modifier else Modifier.inkPanel())
            .selectedBackground(selected)
            .combinedClickable(
                onClick = onClick,
                onLongClick = {
                    onLongClick()
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                },
            )
            .height(64.dp)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Grouped chapter rows carry no cover of their own: the title header above
        // already shows it, and repeating it per row drowns the chapter names.
        if (!grouped) {
            MangaCoverNatural(
                data = update.coverData,
                aspectRatio = coverAspect,
                modifier = Modifier
                    .padding(vertical = 6.dp)
                    .fillMaxHeight(),
                onAspectLearned = { learned -> coverAspect = learned },
                onClick = onClickCover,
            )
        }

        Column(
            modifier = Modifier
                .padding(horizontal = MaterialTheme.padding.medium)
                .weight(1f),
        ) {
            if (grouped) {
                // Under a title header the book's name is already on screen, so the
                // chapter name becomes the primary line and the meta drops below it.
                Text(
                    text = update.chapterName,
                    maxLines = 1,
                    style = MaterialTheme.typography.bodyMedium,
                    color = LocalContentColor.current.copy(alpha = textAlpha),
                    overflow = TextOverflow.Ellipsis,
                )

                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (!update.read) {
                        Icon(
                            imageVector = MaterialSymbols.RoundedFilled.Circle,
                            contentDescription = stringResource(MR.strings.unread),
                            modifier = Modifier
                                .height(8.dp)
                                .padding(end = 4.dp),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                    if (update.bookmark) {
                        Icon(
                            imageVector = MaterialSymbols.RoundedFilled.Bookmark,
                            contentDescription = stringResource(MR.strings.action_filter_bookmarked),
                            modifier = Modifier.height(12.dp),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                        Spacer(modifier = Modifier.width(2.dp))
                    }
                    if (readProgress != null) {
                        Text(
                            text = readProgress,
                            maxLines = 1,
                            style = MaterialTheme.typography.bodySmall,
                            color = LocalContentColor.current.copy(alpha = DISABLED_ALPHA),
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            } else {
                Text(
                    text = update.mangaTitle,
                    maxLines = 1,
                    style = MaterialTheme.typography.bodyMedium,
                    color = LocalContentColor.current.copy(alpha = textAlpha),
                    overflow = TextOverflow.Ellipsis,
                )

                Row(verticalAlignment = Alignment.CenterVertically) {
                    var textHeight by remember { mutableIntStateOf(0) }
                    if (!update.read) {
                        Icon(
                            imageVector = MaterialSymbols.RoundedFilled.Circle,
                            contentDescription = stringResource(MR.strings.unread),
                            modifier = Modifier
                                .height(8.dp)
                                .padding(end = 4.dp),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                    if (update.bookmark) {
                        Icon(
                            imageVector = MaterialSymbols.RoundedFilled.Bookmark,
                            contentDescription = stringResource(MR.strings.action_filter_bookmarked),
                            modifier = Modifier
                                .sizeIn(maxHeight = with(LocalDensity.current) { textHeight.toDp() - 2.dp }),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                        Spacer(modifier = Modifier.width(2.dp))
                    }
                    Text(
                        text = update.chapterName,
                        maxLines = 1,
                        style = MaterialTheme.typography.bodySmall,
                        color = LocalContentColor.current.copy(alpha = textAlpha),
                        overflow = TextOverflow.Ellipsis,
                        onTextLayout = { textHeight = it.size.height },
                        modifier = Modifier
                            .weight(weight = 1f, fill = false),
                    )
                    if (readProgress != null) {
                        DotSeparatorText()
                        Text(
                            text = readProgress,
                            maxLines = 1,
                            color = LocalContentColor.current.copy(alpha = DISABLED_ALPHA),
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        ChapterDownloadIndicator(
            enabled = onDownloadChapter != null,
            modifier = Modifier.padding(start = 4.dp),
            downloadStateProvider = downloadStateProvider,
            downloadProgressProvider = downloadProgressProvider,
            onClick = { onDownloadChapter?.invoke(it) },
        )
    }
}
