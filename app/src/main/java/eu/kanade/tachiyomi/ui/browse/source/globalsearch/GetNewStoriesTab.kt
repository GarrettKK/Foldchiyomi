package eu.kanade.tachiyomi.ui.browse.source.globalsearch

import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cafe.adriel.voyager.core.screen.Screen
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import dev.zacsweers.metrox.viewmodel.metroViewModel
import eu.kanade.presentation.browse.GetNewStoriesScreen
import eu.kanade.presentation.components.TabContent
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceScreen
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import tachiyomi.i18n.*
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun Screen.getNewStoriesTab(): TabContent {
    val navigator = LocalNavigator.currentOrThrow
    val viewModel = metroViewModel<GetNewStoriesViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val jumpBackIn by viewModel.jumpBackIn.collectAsStateWithLifecycle()
    val storefront by viewModel.storefront.collectAsStateWithLifecycle()
    val vibeState by viewModel.vibeState.collectAsStateWithLifecycle()
    val coroutineScope = rememberCoroutineScope()
    val context = LocalContext.current
    val openFailed = stringResource(MR.strings.storefront_open_failed)

    return TabContent(
        // Short tab label ("Browse") — the screen header already carries the full
        // "Get New Stories" name, so the tab row never needs to ellipsise it.
        titleRes = MR.strings.label_browse,
        content = { contentPadding, _ ->
            GetNewStoriesScreen(
                state = state,
                jumpBackIn = jumpBackIn,
                storefront = storefront,
                contentPadding = contentPadding,
                onChangeSearchQuery = viewModel::updateSearchQuery,
                onSearch = { viewModel.search() },
                onChangeSearchFilter = viewModel::setSourceFilter,
                getManga = { viewModel.getManga(it) },
                onClickSource = {
                    navigator.push(BrowseSourceScreen(it.id, state.searchQuery))
                },
                onClickItem = { navigator.push(MangaScreen(it.id, true)) },
                onLongClickItem = { navigator.push(MangaScreen(it.id, true)) },
                onClickJumpBackIn = { navigator.push(MangaScreen(it)) },
                onOpenStorefrontTitle = { recommendation ->
                    coroutineScope.launch {
                        try {
                            val title = viewModel.openStorefrontTitle(recommendation)
                            navigator.push(MangaScreen(title.id, true))
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            Toast.makeText(context, openFailed, Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                onRetryStorefront = viewModel::refreshStorefront,
                vibeState = vibeState,
                onVibeSearchClick = viewModel::onVibeSearchClick,
                onDismissVibeSetupHint = viewModel::dismissVibeSetupHint,
            )
        },
    )
}
