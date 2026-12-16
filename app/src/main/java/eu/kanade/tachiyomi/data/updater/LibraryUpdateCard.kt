package eu.kanade.tachiyomi.data.updater

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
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

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun LibraryUpdateCard(tag: String, onView: () -> Unit) {
    val context = LocalContext.current
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
            Text("InkCurl $tag is available")
            androidx.compose.foundation.layout.FlowRow {
                TextButton(onClick = onView) { Text("View update") }
                TextButton(onClick = { LibraryUpdatePrompt.snooze(context, tag) }) {
                    Text("Remind me tomorrow")
                }
                TextButton(onClick = LibraryUpdatePrompt::dismiss) { Text("Dismiss") }
            }
        }
    }
}
