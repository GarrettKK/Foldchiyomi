/*
 * Adapted from ShinKu (https://github.com/Harrys-HQ/ShinKu), Copyright (c) ShinKu contributors.
 * Licensed under the Apache License, Version 2.0.
 */
package eu.kanade.presentation.more.settings.widget

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import tachiyomi.domain.ai.GeminiModel
import tachiyomi.domain.ai.GeminiModels
import tachiyomi.i18n.*
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import tachiyomi.core.common.preference.Preference as StoredPreference

/**
 * Model picker fed by the live Gemini catalog: an "Automatic" entry, one
 * entry per model the user's key can access, a saved-model fallback when the
 * saved value is not in the catalog, a catalog refresh row, a status line,
 * and a validated custom-model field. Loading the catalog sends only the API
 * key to Google (no user content), so it is not consent-gated; generation
 * calls always are.
 */
@Composable
fun geminiModelPreferences(
    modelPreference: StoredPreference<String>,
    apiKey: String,
    autoLoad: Boolean = true,
    enabled: Boolean = true,
    loadModels: suspend (key: String, forceRefresh: Boolean) -> List<GeminiModel>,
): List<Preference.PreferenceItem<out Any, out Any>> {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val selected by modelPreference.collectAsState()
    var catalog by remember(apiKey) { mutableStateOf<List<GeminiModel>?>(null) }
    var loading by remember(apiKey) { mutableStateOf(false) }
    var error by remember(apiKey) { mutableStateOf<String?>(null) }

    suspend fun load(forceRefresh: Boolean) {
        if (loading || apiKey.isBlank()) return
        loading = true
        error = null
        try {
            catalog = loadModels(apiKey, forceRefresh)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            catalog = null
            error = e.message
        } finally {
            loading = false
        }
    }

    LaunchedEffect(apiKey, autoLoad) { if (autoLoad) load(false) }
    val entries = linkedMapOf("auto" to stringResource(MR.strings.gemini_model_automatic))
    catalog.orEmpty().forEach { entries[it.id] = "${it.displayName} (${it.id})" }
    if (selected.isNotBlank() && selected !in entries) {
        entries[selected] = stringResource(MR.strings.gemini_saved_model, selected)
    }
    val catalogStatus = when {
        loading -> stringResource(MR.strings.gemini_catalog_loading)
        error != null -> error!!
        catalog == null -> stringResource(MR.strings.gemini_catalog_key_needed)
        catalog!!.isEmpty() -> stringResource(MR.strings.gemini_catalog_empty)
        else -> stringResource(MR.strings.gemini_catalog_loaded, catalog!!.size)
    }
    return listOf(
        Preference.PreferenceItem.ListPreference(
            preference = modelPreference,
            title = stringResource(MR.strings.pref_gemini_model),
            subtitle = stringResource(MR.strings.gemini_model_summary),
            entries = entries,
            enabled = enabled,
        ),
        Preference.PreferenceItem.TextPreference(
            title = stringResource(
                if (loading) MR.strings.gemini_catalog_loading else MR.strings.gemini_catalog_refresh,
            ),
            subtitle = stringResource(MR.strings.gemini_catalog_refresh_summary),
            enabled = enabled && !loading,
            onClick = {
                if (apiKey.isBlank()) {
                    context.toast(MR.strings.gemini_catalog_key_needed)
                } else {
                    scope.launch { load(true) }
                }
            },
        ),
        Preference.PreferenceItem.InfoPreference(catalogStatus),
        Preference.PreferenceItem.EditTextPreference(
            preference = modelPreference,
            title = stringResource(MR.strings.gemini_custom_model),
            subtitle = stringResource(MR.strings.gemini_custom_model_summary),
            enabled = enabled,
            onValueChanged = { value ->
                val valid = runCatching { GeminiModels.resolve(value) }.isSuccess
                if (!valid) context.toast(MR.strings.gemini_model_invalid)
                valid
            },
        ),
    )
}
