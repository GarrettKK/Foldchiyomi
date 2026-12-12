package eu.kanade.tachiyomi.ui.download

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SmallExtendedFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.animateFloatingActionButton
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import dev.zacsweers.metrox.viewmodel.metroViewModel
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.AppBarActions
import eu.kanade.presentation.components.DropdownMenu
import eu.kanade.presentation.components.NestedMenuItem
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.data.download.model.Download
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.automirroredrounded.Sort
import mihon.icons.materialsymbols.rounded.DragHandle
import mihon.icons.materialsymbols.rounded.MoreVert
import mihon.icons.materialsymbols.roundedfilled.Pause
import mihon.icons.materialsymbols.roundedfilled.PlayArrow
import sh.calvin.reorderable.ReorderableCollectionItemScope
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import tachiyomi.i18n.*
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.Pill
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.EmptyScreen
import tachiyomi.presentation.core.util.plus

object DownloadQueueScreen : Screen() {

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val viewModel = metroViewModel<DownloadQueueViewModel>()
        val uiState by viewModel.uiState.collectAsStateWithLifecycle()
        val isRunning by viewModel.isDownloaderRunning.collectAsStateWithLifecycle()

        val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior(rememberTopAppBarState())
        var fabExpanded by remember { mutableStateOf(true) }
        val nestedScrollConnection = remember {
            object : NestedScrollConnection {
                override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                    fabExpanded = available.y >= 0
                    return scrollBehavior.nestedScrollConnection.onPreScroll(available, source)
                }

                override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                    return scrollBehavior.nestedScrollConnection.onPostScroll(consumed, available, source)
                }

                override suspend fun onPreFling(available: Velocity): Velocity {
                    return scrollBehavior.nestedScrollConnection.onPreFling(available)
                }

                override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                    return scrollBehavior.nestedScrollConnection.onPostFling(consumed, available)
                }
            }
        }

        Scaffold(
            topBar = {
                AppBar(
                    titleContent = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = stringResource(MR.strings.label_download_queue),
                                maxLines = 1,
                                modifier = Modifier.weight(1f, false),
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (uiState.totalCount > 0) {
                                val pillAlpha = if (isSystemInDarkTheme()) 0.12f else 0.08f
                                Pill(
                                    text = "${uiState.totalCount}",
                                    modifier = Modifier.padding(start = 4.dp),
                                    color = MaterialTheme.colorScheme.onBackground
                                        .copy(alpha = pillAlpha),
                                    fontSize = 14.sp,
                                )
                            }
                        }
                    },
                    navigateUp = navigator::pop,
                    actions = {
                        if (uiState.groups.isNotEmpty()) {
                            var sortExpanded by remember { mutableStateOf(false) }
                            val onDismissRequest = { sortExpanded = false }
                            DropdownMenu(
                                expanded = sortExpanded,
                                onDismissRequest = onDismissRequest,
                            ) {
                                NestedMenuItem(
                                    text = { Text(text = stringResource(MR.strings.action_order_by_upload_date)) },
                                    children = { closeMenu ->
                                        DropdownMenuItem(
                                            text = { Text(text = stringResource(MR.strings.action_newest)) },
                                            onClick = {
                                                viewModel.reorderQueue(
                                                    { it.dateUpload },
                                                    true,
                                                )
                                                closeMenu()
                                            },
                                        )
                                        DropdownMenuItem(
                                            text = { Text(text = stringResource(MR.strings.action_oldest)) },
                                            onClick = {
                                                viewModel.reorderQueue(
                                                    { it.dateUpload },
                                                    false,
                                                )
                                                closeMenu()
                                            },
                                        )
                                    },
                                )
                                NestedMenuItem(
                                    text = { Text(text = stringResource(MR.strings.action_order_by_chapter_number)) },
                                    children = { closeMenu ->
                                        DropdownMenuItem(
                                            text = { Text(text = stringResource(MR.strings.action_asc)) },
                                            onClick = {
                                                viewModel.reorderQueue(
                                                    { it.chapterNumber },
                                                    false,
                                                )
                                                closeMenu()
                                            },
                                        )
                                        DropdownMenuItem(
                                            text = { Text(text = stringResource(MR.strings.action_desc)) },
                                            onClick = {
                                                viewModel.reorderQueue(
                                                    { it.chapterNumber },
                                                    true,
                                                )
                                                closeMenu()
                                            },
                                        )
                                    },
                                )
                            }

                            AppBarActions(
                                listOf(
                                    AppBar.Action(
                                        title = stringResource(MR.strings.action_sort),
                                        icon = MaterialSymbols.AutoMirroredRounded.Sort,
                                        onClick = { sortExpanded = true },
                                    ),
                                    AppBar.OverflowAction(
                                        title = stringResource(MR.strings.action_cancel_all),
                                        onClick = { viewModel.clearQueue() },
                                    ),
                                ),
                            )
                        }
                    },
                    scrollBehavior = scrollBehavior,
                )
            },
            floatingActionButton = {
                SmallExtendedFloatingActionButton(
                    text = {
                        val id = if (isRunning) {
                            MR.strings.action_pause
                        } else {
                            MR.strings.action_resume
                        }
                        Text(text = stringResource(id))
                    },
                    icon = {
                        val icon = if (isRunning) {
                            MaterialSymbols.RoundedFilled.Pause
                        } else {
                            MaterialSymbols.RoundedFilled.PlayArrow
                        }
                        Icon(imageVector = icon, contentDescription = null)
                    },
                    onClick = {
                        if (isRunning) {
                            viewModel.pauseDownloads()
                        } else {
                            viewModel.startDownloads()
                        }
                    },
                    expanded = fabExpanded,
                    modifier = Modifier.animateFloatingActionButton(
                        visible = uiState.groups.isNotEmpty(),
                        alignment = Alignment.BottomEnd,
                    ),
                )
            },
        ) { contentPadding ->
            if (uiState.groups.isEmpty()) {
                EmptyScreen(
                    stringRes = MR.strings.information_no_downloads,
                    modifier = Modifier.padding(contentPadding),
                )
                return@Scaffold
            }

            DownloadQueueContent(
                uiState = uiState,
                contentPadding = contentPadding,
                nestedScrollConnection = nestedScrollConnection,
                onToggleRaceView = viewModel::toggleRaceView,
                onCommitGroupOrder = viewModel::commitGroupOrder,
                onMoveToTop = viewModel::moveToTop,
                onMoveToBottom = viewModel::moveToBottom,
                onMoveSeriesToTop = viewModel::moveSeriesToTop,
                onMoveSeriesToBottom = viewModel::moveSeriesToBottom,
                onCancel = viewModel::cancel,
                onCancelSeries = viewModel::cancelSeries,
            )
        }
    }
}

@Composable
private fun DownloadQueueContent(
    uiState: DownloadQueueUiState,
    contentPadding: PaddingValues,
    nestedScrollConnection: NestedScrollConnection,
    onToggleRaceView: (Boolean) -> Unit,
    onCommitGroupOrder: (List<DownloadGroup>) -> Unit,
    onMoveToTop: (Long) -> Unit,
    onMoveToBottom: (Long) -> Unit,
    onMoveSeriesToTop: (Long) -> Unit,
    onMoveSeriesToBottom: (Long) -> Unit,
    onCancel: (Long) -> Unit,
    onCancelSeries: (Long) -> Unit,
) {
    val lazyListState = rememberLazyListState()
    val localGroups = remember { mutableStateListOf<DownloadGroup>() }
    var pendingDragCommit by remember { mutableStateOf(false) }

    val listPadding = contentPadding + PaddingValues(bottom = 88.dp)
    val reorderableState = rememberReorderableLazyListState(lazyListState, listPadding) { from, to ->
        val fromParsed = DownloadRow.parseRowKey(from.key) ?: return@rememberReorderableLazyListState
        val toParsed = DownloadRow.parseRowKey(to.key) ?: return@rememberReorderableLazyListState
        val (fromSourceId, fromChapterId) = fromParsed
        val (toSourceId, toChapterId) = toParsed
        if (fromSourceId != toSourceId) return@rememberReorderableLazyListState

        val groupIndex = localGroups.indexOfFirst { it.sourceId == fromSourceId }
        if (groupIndex == -1) return@rememberReorderableLazyListState

        val group = localGroups[groupIndex]
        val fromItemIndex = group.items.indexOfFirst { it.chapterId == fromChapterId }
        val toItemIndex = group.items.indexOfFirst { it.chapterId == toChapterId }
        if (fromItemIndex == -1 || toItemIndex == -1 || fromItemIndex == toItemIndex) {
            return@rememberReorderableLazyListState
        }

        val mutableItems = group.items.toMutableList()
        val moved = mutableItems.removeAt(fromItemIndex)
        mutableItems.add(toItemIndex, moved)
        localGroups[groupIndex] = group.copy(items = mutableItems)
        pendingDragCommit = true
    }

    LaunchedEffect(uiState.groups, reorderableState.isAnyItemDragging) {
        if (!reorderableState.isAnyItemDragging) {
            if (pendingDragCommit) {
                pendingDragCommit = false
                onCommitGroupOrder(localGroups.toList())
            } else {
                localGroups.clear()
                localGroups.addAll(uiState.groups)
            }
        }
    }

    Box(modifier = Modifier.nestedScroll(nestedScrollConnection)) {
        LazyColumn(
            state = lazyListState,
            contentPadding = listPadding,
            modifier = Modifier.fillMaxSize(),
        ) {
            if (uiState.isMultiSourceRaceEligible) {
                item(key = "race-controls") {
                    RaceViewHeaderBar(
                        sourceCount = uiState.raceEntries.size,
                        raceEnabled = uiState.isRaceViewEnabled,
                        onToggle = onToggleRaceView,
                        modifier = Modifier.animateItem(),
                    )
                }

                if (uiState.showRaceView) {
                    itemsIndexed(
                        items = uiState.raceEntries,
                        key = { _, entry -> entry.key },
                    ) { _, entry ->
                        SourceRaceCard(
                            entry = entry,
                            modifier = Modifier
                                .padding(horizontal = 16.dp, vertical = 4.dp)
                                .animateItem(),
                        )
                    }
                }
            }

            localGroups.forEach { group ->
                item(key = group.headerKey) {
                    DownloadSourceHeader(
                        name = group.sourceName,
                        count = group.items.size,
                        modifier = Modifier.animateItem(),
                    )
                }

                itemsIndexed(
                    items = group.items,
                    key = { _, row -> row.key },
                ) { index, row ->
                    ReorderableItem(
                        state = reorderableState,
                        key = row.key,
                    ) { isDragging ->
                        DownloadQueueRowItem(
                            row = row,
                            isDragging = isDragging,
                            canMoveToTop = index > 0,
                            canMoveToBottom = index < group.items.lastIndex,
                            onMoveToTop = { onMoveToTop(row.chapterId) },
                            onMoveToBottom = { onMoveToBottom(row.chapterId) },
                            onMoveSeriesToTop = { onMoveSeriesToTop(row.mangaId) },
                            onMoveSeriesToBottom = { onMoveSeriesToBottom(row.mangaId) },
                            onCancel = { onCancel(row.chapterId) },
                            onCancelSeries = { onCancelSeries(row.mangaId) },
                            modifier = Modifier.animateItem(),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RaceViewHeaderBar(
    sourceCount: Int,
    raceEnabled: Boolean,
    onToggle: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "Source Race",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Text(
                text = "$sourceCount sources competing live",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        FilterChip(
            selected = raceEnabled,
            onClick = { onToggle(!raceEnabled) },
            label = {
                Text(
                    text = if (raceEnabled) "Live ranking" else "Show race",
                    style = MaterialTheme.typography.labelMedium,
                )
            },
        )
    }
}

@Composable
private fun SourceRaceCard(
    entry: SourceRaceEntry,
    modifier: Modifier = Modifier,
) {
    val animatedProgress by animateFloatAsState(
        targetValue = entry.activeProgressFraction,
        label = "raceProgress-${entry.sourceId}",
    )
    val containerColor = if (entry.isLeader) {
        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
    } else {
        MaterialTheme.colorScheme.surfaceContainerLow
    }
    val borderColor = if (entry.isLeader) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
    } else {
        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
    }
    val rankBadgeColor = if (entry.isLeader) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.surfaceContainerHighest
    }
    val rankTextColor = if (entry.isLeader) {
        MaterialTheme.colorScheme.onPrimary
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = containerColor,
        border = BorderStroke(1.dp, borderColor),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = rankBadgeColor,
                ) {
                    Text(
                        text = "#${entry.rank}",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = rankTextColor,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = entry.sourceName,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(modifier = Modifier.width(8.dp))
                val statusSummary = buildString {
                    if (entry.completedCount > 0) {
                        append("${entry.completedCount} done")
                        if (entry.remainingCount > 0) append(" · ")
                    }
                    if (entry.remainingCount > 0) {
                        append("${entry.remainingCount} left")
                    }
                }
                if (statusSummary.isNotEmpty()) {
                    Text(
                        text = statusSummary,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (entry.activeMangaTitle != null || entry.activeChapterName != null) {
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val subtitle = listOfNotNull(entry.activeMangaTitle, entry.activeChapterName)
                        .joinToString(" — ")
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (entry.activeTotalPages > 0) {
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "${entry.activeDownloadedImages}/${entry.activeTotalPages}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else if (entry.activeProgressPercent > 0) {
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "${entry.activeProgressPercent}%",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
            LinearProgressIndicator(
                progress = { animatedProgress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp),
                strokeCap = StrokeCap.Round,
                color = if (entry.isLeader) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.secondary
                },
                trackColor = MaterialTheme.colorScheme.surfaceVariant,
            )
        }
    }
}

@Composable
private fun DownloadSourceHeader(
    name: String,
    count: Int,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "$name ($count)",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun ReorderableCollectionItemScope.DownloadQueueRowItem(
    row: DownloadRow,
    isDragging: Boolean,
    canMoveToTop: Boolean,
    canMoveToBottom: Boolean,
    onMoveToTop: () -> Unit,
    onMoveToBottom: () -> Unit,
    onMoveSeriesToTop: () -> Unit,
    onMoveSeriesToBottom: () -> Unit,
    onCancel: () -> Unit,
    onCancelSeries: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val containerColor = if (isDragging) {
        MaterialTheme.colorScheme.surfaceContainerHigh
    } else {
        MaterialTheme.colorScheme.background
    }
    val animatedProgress by animateFloatAsState(
        targetValue = row.progressFraction,
        label = "rowProgress-${row.chapterId}",
    )
    var menuExpanded by remember { mutableStateOf(false) }

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = containerColor,
        tonalElevation = if (isDragging) 4.dp else 0.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = MaterialSymbols.Rounded.DragHandle,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .padding(horizontal = 16.dp, vertical = 12.dp)
                    .draggableHandle(),
            )

            Column(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = row.mangaTitle,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (row.progressLabel.isNotEmpty()) {
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = row.progressLabel,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                }

                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = row.chapterName,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )

                Spacer(modifier = Modifier.height(6.dp))
                LinearProgressIndicator(
                    progress = { animatedProgress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp),
                    strokeCap = StrokeCap.Round,
                    color = when (row.status) {
                        Download.State.ERROR -> MaterialTheme.colorScheme.error
                        else -> MaterialTheme.colorScheme.primary
                    },
                    trackColor = MaterialTheme.colorScheme.surfaceVariant,
                )
            }

            Box(modifier = Modifier.padding(end = 4.dp)) {
                IconButton(onClick = { menuExpanded = true }) {
                    Icon(
                        imageVector = MaterialSymbols.Rounded.MoreVert,
                        contentDescription = stringResource(MR.strings.action_menu),
                        tint = MaterialTheme.colorScheme.onBackground,
                    )
                }

                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                ) {
                    if (canMoveToTop) {
                        DropdownMenuItem(
                            text = { Text(text = stringResource(MR.strings.action_move_to_top)) },
                            onClick = {
                                menuExpanded = false
                                onMoveToTop()
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(text = stringResource(MR.strings.action_move_to_top_all_for_series)) },
                        onClick = {
                            menuExpanded = false
                            onMoveSeriesToTop()
                        },
                    )
                    if (canMoveToBottom) {
                        DropdownMenuItem(
                            text = { Text(text = stringResource(MR.strings.action_move_to_bottom)) },
                            onClick = {
                                menuExpanded = false
                                onMoveToBottom()
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(text = stringResource(MR.strings.action_move_to_bottom_all_for_series)) },
                        onClick = {
                            menuExpanded = false
                            onMoveSeriesToBottom()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(text = stringResource(MR.strings.action_cancel)) },
                        onClick = {
                            menuExpanded = false
                            onCancel()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(text = stringResource(MR.strings.cancel_all_for_series)) },
                        onClick = {
                            menuExpanded = false
                            onCancelSeries()
                        },
                    )
                }
            }
        }
    }
}
