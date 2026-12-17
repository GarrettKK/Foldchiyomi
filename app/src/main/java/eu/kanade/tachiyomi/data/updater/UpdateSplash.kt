package eu.kanade.tachiyomi.data.updater

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import eu.kanade.presentation.theme.paperBackground
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import tachiyomi.domain.release.interactor.GetApplicationRelease
import tachiyomi.domain.release.model.Release
import java.util.concurrent.atomic.AtomicBoolean

internal const val SNOOZE_MS = 86_400_000L

internal fun isSnoozed(until: Long, now: Long) = until > now && until - now <= SNOOZE_MS

internal object LibraryUpdatePrompt {
    private val started = AtomicBoolean()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val pending = MutableStateFlow<Release?>(null)
    val release = pending.asStateFlow()

    private fun preferences(context: Context) =
        context.getSharedPreferences("library_update_prompt", Context.MODE_PRIVATE)

    fun checkOnce(context: Context, checker: AppUpdateChecker) {
        if (!started.compareAndSet(false, true)) return
        scope.launch {
            try {
                val result = withTimeoutOrNull(15_000L) { checker.checkForUpdate() }
                if (result !is GetApplicationRelease.Result.NewUpdate) return@launch
                val candidate = result.release
                val until = preferences(context).getLong(candidate.version, 0L)
                if (!isSnoozed(until, System.currentTimeMillis())) pending.value = candidate
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // The optional launch check must never interrupt reading.
            }
        }
    }

    fun dismiss() {
        pending.value = null
    }

    fun snooze(context: Context, tag: String) {
        dismiss()
        preferences(context).edit().putLong(tag, System.currentTimeMillis() + SNOOZE_MS).apply()
    }
}

/**
 * The update prompt as a splash screen on app open (Bryan's Dec 17, 2026
 * call, replacing the Library Home update card): when the launch check
 * finds a stable update, this full-screen warm-paper splash is the first
 * thing shown. Update now hands off to the existing update screen;
 * Remind me tomorrow snoozes this version for 24h; Not now (or back)
 * dismisses until the next launch check.
 */
@Composable
internal fun UpdateSplash(
    release: Release,
    onUpdateNow: () -> Unit,
) {
    val context = LocalContext.current
    Dialog(
        onDismissRequest = LibraryUpdatePrompt::dismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.paperBackground,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    // Scrollable so nothing clips in short landscape or
                    // split-screen windows with enlarged fonts (Codex P2
                    // on PR #62).
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 32.dp, vertical = 48.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = "InkCurl",
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    text = "A new version is available",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = release.version,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(40.dp))
                Button(onClick = onUpdateNow) {
                    Text("Update now")
                }
                Spacer(Modifier.height(8.dp))
                TextButton(onClick = { LibraryUpdatePrompt.snooze(context, release.version) }) {
                    Text("Remind me tomorrow")
                }
                TextButton(onClick = LibraryUpdatePrompt::dismiss) {
                    Text("Not now")
                }
            }
        }
    }
}
