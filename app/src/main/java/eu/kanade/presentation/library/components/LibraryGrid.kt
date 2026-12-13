package eu.kanade.presentation.library.components

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.ui.library.LibraryItem
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.roundedfilled.PlayArrow
import tachiyomi.domain.library.model.LibraryDisplayMode
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.i18n.*
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

@Composable
internal fun LibraryGrid(
    items: List<LibraryItem>,
    mode: LibraryDisplayMode,
    columns: Int,
    contentPadding: PaddingValues,
    selection: Set<Long>,
    onClick: (LibraryManga) -> Unit,
    onLongClick: (LibraryManga) -> Unit,
    onClickContinueReading: ((LibraryManga) -> Unit)?,
    searchQuery: String?,
    onGlobalSearchClicked: () -> Unit,
) {
    LazyLibraryGrid(
        modifier = Modifier.fillMaxSize(),
        columns = columns,
        contentPadding = contentPadding,
    ) {
        globalSearchItem(searchQuery, onGlobalSearchClicked)

        items(items, key = { it.id }, contentType = { "library_grid_item" }) { item ->
            val selected = item.id in selection
            val colors = MaterialTheme.colorScheme
            val captionColor = if (selected) colors.onSecondaryContainer else colors.onSurface
            val showTitle = mode != LibraryDisplayMode.CoverOnlyGrid
            val titleLines = if (mode == LibraryDisplayMode.ComfortableGrid) 2 else 1
            Column(
                modifier = Modifier
                    .clip(MaterialTheme.shapes.small)
                    .background(if (selected) colors.secondaryContainer else colors.surface)
                    .heightIn(min = 48.dp)
                    .combinedClickable(
                        onClick = { onClick(item.libraryManga) },
                        onLongClick = { onLongClick(item.libraryManga) },
                    )
                    .padding(4.dp),
            ) {
                LibraryNaturalCover(
                    cover = item.cover,
                    title = item.libraryManga.manga.title,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (showTitle) {
                    Text(
                        text = item.libraryManga.manga.title,
                        style = MaterialTheme.typography.titleSmall,
                        color = captionColor,
                        minLines = titleLines,
                        maxLines = titleLines,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                FlowRow {
                    DownloadsBadge(count = item.badges.downloadCount)
                    UnreadBadge(count = item.badges.unreadCount)
                    LanguageBadge(isLocal = item.badges.isLocal, sourceLanguage = item.badges.sourceLanguage)
                }
                if (onClickContinueReading != null && item.unreadCount > 0) {
                    FilledIconButton(onClick = { onClickContinueReading(item.libraryManga) }) {
                        Icon(
                            imageVector = MaterialSymbols.RoundedFilled.PlayArrow,
                            contentDescription = stringResource(MR.strings.action_resume),
                        )
                    }
                }
            }
        }
    }
}
