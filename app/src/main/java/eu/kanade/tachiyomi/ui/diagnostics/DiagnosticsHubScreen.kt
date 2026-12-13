package eu.kanade.tachiyomi.ui.diagnostics

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import dev.zacsweers.metrox.viewmodel.metroViewModel
import eu.kanade.presentation.more.diagnostics.DiagnosticsHubScreenContent
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.util.system.copyToClipboard
import eu.kanade.tachiyomi.util.system.toast
import tachiyomi.i18n.*
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.adaptive.LocalInkCurlWindowState

class DiagnosticsHubScreen : Screen() {

    @Composable
    override fun Content() {
        val context = LocalContext.current
        val navigator = LocalNavigator.currentOrThrow
        val windowState = LocalInkCurlWindowState.current
        val viewModel = metroViewModel<DiagnosticsHubViewModel>()
        val state by viewModel.state.collectAsStateWithLifecycle()

        LaunchedEffect(Unit) {
            viewModel.runLocalCheck(windowState)
        }

        DiagnosticsHubScreenContent(
            state = state,
            onNavigateUp = navigator::pop,
            onRunLocalCheck = { viewModel.runLocalCheck(windowState) },
            onCheckRepositories = { viewModel.checkRepositories(windowState) },
            onCopyDiagnostics = {
                viewModel.buildExportMarkdown()?.let { markdown ->
                    context.copyToClipboard("InkCurl Diagnostics", markdown)
                    context.toast(MR.strings.diagnostics_copied_toast)
                }
            },
            onOpenSourceHealth = { navigator.push(SourceHealthScreen()) },
            onExplainWithAi = viewModel::explainWithAi,
        )
    }
}
