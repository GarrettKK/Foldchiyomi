package eu.kanade.tachiyomi.ui.diagnostics

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import dev.zacsweers.metrox.viewmodel.metroViewModel
import eu.kanade.presentation.more.diagnostics.SourceHealthScreenContent
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.ui.browse.migration.manga.MigrateMangaScreen
import eu.kanade.tachiyomi.util.system.copyToClipboard
import eu.kanade.tachiyomi.util.system.toast
import tachiyomi.i18n.*
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.adaptive.LocalInkCurlWindowState

class SourceHealthScreen : Screen() {

    @Composable
    override fun Content() {
        val context = LocalContext.current
        val navigator = LocalNavigator.currentOrThrow
        val windowState = LocalInkCurlWindowState.current
        val viewModel = metroViewModel<SourceHealthViewModel>()
        val state by viewModel.state.collectAsStateWithLifecycle()

        SourceHealthScreenContent(
            state = state,
            onNavigateUp = navigator::pop,
            onStartScan = viewModel::startScan,
            onStopScan = viewModel::cancelScan,
            onCopyDiagnostics = {
                val markdown = viewModel.buildRedactedDiagnostics(windowState)
                context.copyToClipboard("InkCurl Diagnostics", markdown)
                context.toast(MR.strings.diagnostics_copied_toast)
            },
            onMigrateSource = { sourceId ->
                navigator.push(MigrateMangaScreen(sourceId))
            },
        )
    }
}
