/*
 * Adapted from ShinKu (https://github.com/Harrys-HQ/ShinKu), Copyright (c) ShinKu contributors.
 * Licensed under the Apache License, Version 2.0.
 */
package eu.kanade.presentation.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.icerock.moko.resources.StringResource
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import tachiyomi.domain.ai.RemoteAiContext
import tachiyomi.domain.ai.RemoteAiPrompt
import tachiyomi.i18n.*
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

/**
 * Single-pending-request consent broker for cloud AI sends. Feature code
 * calls [authorize] / [authorizeSimple] (wired as the `authorize` callback of
 * the domain consent gate); [RemoteAiConsentDialog] renders the request and
 * completes the decision. If another request is already pending, new
 * requests are declined immediately. Leaving the screen (pause/dispose)
 * auto-declines, so a request can never be approved after its context is gone.
 * A request left unanswered past [CONSENT_TIMEOUT_MS] also resolves as a
 * decline, so no caller can suspend forever on a dialog that never surfaces.
 */
@Inject
@SingleIn(AppScope::class)
class RemoteAiConsent {

    sealed interface Request {
        val destination: String
        val title: StringResource
    }

    class ContextRequest(
        override val destination: String,
        val prompt: RemoteAiPrompt,
        override val title: StringResource,
    ) : Request {
        val decision = CompletableDeferred<Set<RemoteAiContext>?>()
    }

    class SimpleRequest(
        override val destination: String,
        val promptText: String,
        override val title: StringResource,
    ) : Request {
        val decision = CompletableDeferred<Boolean>()
    }

    val pending = MutableStateFlow<Request?>(null)

    suspend fun authorize(destination: String, prompt: RemoteAiPrompt, title: StringResource): Set<RemoteAiContext>? {
        val request = ContextRequest(destination, prompt, title)
        if (!pending.compareAndSet(null, request)) return null
        return try {
            // Bounded: a consent dialog that can never be reached (e.g.
            // stacked behind another modal) must resolve as a decline
            // instead of suspending the caller forever.
            withTimeoutOrNull(CONSENT_TIMEOUT_MS) { request.decision.await() }
        } finally {
            pending.compareAndSet(request, null)
        }
    }

    suspend fun authorizeSimple(destination: String, promptText: String, title: StringResource): Boolean {
        val request = SimpleRequest(destination, promptText, title)
        if (!pending.compareAndSet(null, request)) return false
        return try {
            withTimeoutOrNull(CONSENT_TIMEOUT_MS) { request.decision.await() } ?: false
        } finally {
            pending.compareAndSet(request, null)
        }
    }

    companion object {
        /**
         * Ceiling for one consent decision. Generous enough to read the
         * prompt preview and pick categories; a prompt left unanswered
         * longer than this is treated as declined.
         */
        const val CONSENT_TIMEOUT_MS = 120_000L
    }
}

@Composable
fun RemoteAiConsentDialog(consent: RemoteAiConsent) {
    val request by consent.pending.collectAsStateWithLifecycle()
    val current = request ?: return
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LifecycleResumeEffect(current) {
        onPauseOrDispose {
            when (current) {
                is RemoteAiConsent.ContextRequest -> current.decision.complete(null)
                is RemoteAiConsent.SimpleRequest -> current.decision.complete(false)
            }
        }
    }
    val resumed = { lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) }
    when (current) {
        is RemoteAiConsent.ContextRequest -> SelectRemoteAiContextDialog(
            destination = current.destination,
            prompt = current.prompt,
            title = stringResource(current.title),
            onDecision = { current.decision.complete(it.takeIf { resumed() }) },
        )
        is RemoteAiConsent.SimpleRequest -> ApproveAiCallDialog(
            destination = current.destination,
            promptText = current.promptText,
            title = stringResource(current.title),
            onDecision = { current.decision.complete(it && resumed()) },
        )
    }
}

@Composable
private fun SelectRemoteAiContextDialog(
    destination: String,
    prompt: RemoteAiPrompt,
    title: String,
    onDecision: (Set<RemoteAiContext>?) -> Unit,
) {
    var selected by remember(prompt) { mutableStateOf(emptySet<RemoteAiContext>()) }
    AlertDialog(
        onDismissRequest = { onDecision(null) },
        title = { Text(text = title) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    text = destination,
                    style = MaterialTheme.typography.labelLarge,
                )
                prompt.categories.forEach { category ->
                    val checked = category in selected
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .toggleable(checked, role = Role.Checkbox) {
                                selected = if (it) selected + category else selected - category
                            },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked, onCheckedChange = null)
                        Text(
                            stringResource(
                                when (category) {
                                    RemoteAiContext.PAGE_TEXT -> MR.strings.remote_ai_context_page
                                    RemoteAiContext.TRANSLATION_INPUT -> MR.strings.remote_ai_context_translation
                                    RemoteAiContext.SERIES_DETAILS -> MR.strings.remote_ai_context_series
                                    RemoteAiContext.READING_HISTORY -> MR.strings.remote_ai_context_history
                                    RemoteAiContext.GENRE_PREFERENCES -> MR.strings.remote_ai_context_genres
                                    RemoteAiContext.DIAGNOSTICS_REPORT -> MR.strings.remote_ai_context_diagnostics
                                },
                            ),
                        )
                    }
                }
                Text(
                    text = stringResource(MR.strings.ai_consent_prompt_preview),
                    style = MaterialTheme.typography.labelLarge,
                )
                Text(
                    text = prompt.render(selected),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = prompt.canSend(selected),
                onClick = { onDecision(selected) },
            ) {
                Text(text = stringResource(MR.strings.ai_consent_send))
            }
        },
        dismissButton = {
            TextButton(onClick = { onDecision(null) }) {
                Text(text = stringResource(MR.strings.action_cancel))
            }
        },
    )
}

@Composable
private fun ApproveAiCallDialog(
    destination: String,
    promptText: String,
    title: String,
    onDecision: (Boolean) -> Unit,
) {
    AlertDialog(
        onDismissRequest = { onDecision(false) },
        title = { Text(text = title) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    text = destination,
                    style = MaterialTheme.typography.labelLarge,
                )
                Text(
                    text = stringResource(MR.strings.ai_consent_prompt_preview),
                    style = MaterialTheme.typography.labelLarge,
                )
                Text(
                    text = promptText,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onDecision(true) }) {
                Text(text = stringResource(MR.strings.ai_consent_send))
            }
        },
        dismissButton = {
            TextButton(onClick = { onDecision(false) }) {
                Text(text = stringResource(MR.strings.action_cancel))
            }
        },
    )
}
