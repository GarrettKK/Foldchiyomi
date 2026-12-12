package eu.kanade.presentation.more.settings.screen

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import dev.icerock.moko.resources.StringResource
import eu.kanade.presentation.components.RemoteAiConsent
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.presentation.more.settings.widget.geminiModelPreferences
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import mihon.app.di.appGraph
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.domain.ai.AiConsentDeclined
import tachiyomi.domain.ai.AiPreferences
import tachiyomi.domain.ai.CloudGeminiEngine
import tachiyomi.domain.ai.GEMINI_DESTINATION
import tachiyomi.domain.ai.GEMINI_TEST_PROMPT
import tachiyomi.domain.ai.GeminiApi
import tachiyomi.domain.ai.forAiContext
import tachiyomi.domain.ai.sendApprovedAiCall
import tachiyomi.i18n.*
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState

object SettingsAiScreen : SearchableSettings {

    @ReadOnlyComposable
    @Composable
    override fun getTitleRes() = MR.strings.pref_category_ai

    @Composable
    override fun getPreferences(): List<Preference> {
        val context = LocalContext.current
        val aiPreferences = remember { context.appGraph.aiPreferences }
        val networkHelper = remember { context.appGraph.networkHelper }
        val engine = remember { context.appGraph.cloudGeminiEngine }
        val consent = remember { context.appGraph.remoteAiConsent }
        return listOf(
            getAiGroup(aiPreferences),
            getGeminiGroup(aiPreferences, networkHelper, engine, consent),
        )
    }

    @Composable
    private fun getAiGroup(aiPreferences: AiPreferences): Preference.PreferenceGroup {
        return Preference.PreferenceGroup(
            title = stringResource(MR.strings.pref_category_ai),
            preferenceItems = listOf(
                Preference.PreferenceItem.SwitchPreference(
                    preference = aiPreferences.aiEnabled,
                    title = stringResource(MR.strings.pref_ai_enable),
                    subtitle = stringResource(MR.strings.pref_ai_enable_summary),
                ),
                Preference.PreferenceItem.InfoPreference(
                    stringResource(MR.strings.pref_ai_privacy_summary),
                ),
            ),
        )
    }

    @Composable
    private fun getGeminiGroup(
        aiPreferences: AiPreferences,
        networkHelper: NetworkHelper,
        engine: CloudGeminiEngine,
        consent: RemoteAiConsent,
    ): Preference.PreferenceGroup {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val aiEnabled by aiPreferences.aiEnabled.collectAsState()
        val apiKey by aiPreferences.geminiApiKey.collectAsState()
        var isTesting by remember { mutableStateOf(false) }
        var testStatus by remember { mutableStateOf<StringResource?>(null) }
        var testDetail by remember { mutableStateOf<String?>(null) }

        val items = mutableListOf<Preference.PreferenceItem<out Any, out Any>>()
        items += Preference.PreferenceItem.EditTextPreference(
            preference = aiPreferences.geminiApiKey,
            title = stringResource(MR.strings.pref_gemini_api_key),
            subtitle = stringResource(MR.strings.pref_gemini_api_key_summary),
            enabled = aiEnabled,
            isSensitive = true,
        )
        items += geminiModelPreferences(
            modelPreference = aiPreferences.geminiModel,
            apiKey = apiKey,
            autoLoad = aiEnabled,
            enabled = aiEnabled,
            loadModels = { key, refresh ->
                withContext(Dispatchers.IO) {
                    GeminiApi(networkHelper.client.forAiContext()).listTextModels(key, refresh)
                }
            },
        )
        if (testStatus != null || testDetail != null) {
            items += Preference.PreferenceItem.InfoPreference(
                listOfNotNull(
                    testStatus?.let { stringResource(it) },
                    testDetail,
                ).joinToString("\n"),
            )
        }
        items += Preference.PreferenceItem.TextPreference(
            title = stringResource(MR.strings.connection_test),
            subtitle = stringResource(MR.strings.connection_test_summary),
            enabled = aiEnabled && !isTesting,
            onClick = {
                val key = aiPreferences.geminiApiKey.get().trim()
                if (key.isBlank()) {
                    testStatus = MR.strings.connection_failed
                    testDetail = context.stringResource(MR.strings.gemini_catalog_key_needed)
                    context.toast(MR.strings.gemini_catalog_key_needed)
                } else if (!isTesting) {
                    isTesting = true
                    testStatus = MR.strings.connection_testing
                    testDetail = null
                    scope.launch {
                        try {
                            val startTime = System.currentTimeMillis()
                            // Consent-gated even though this is "just" a test: the
                            // exact prompt and destination are approved first, and
                            // declining makes zero network calls.
                            val answeredModel = sendApprovedAiCall(
                                destination = GEMINI_DESTINATION,
                                prompt = GEMINI_TEST_PROMPT,
                                authorize = { destination, prompt ->
                                    consent.authorizeSimple(destination, prompt, MR.strings.ai_consent_title)
                                },
                                send = {
                                    engine.testConnection().getOrThrow().model
                                },
                            )
                            val latency = System.currentTimeMillis() - startTime
                            testStatus = MR.strings.connection_succeeded
                            testDetail = context.stringResource(
                                MR.strings.ai_connection_success_detail,
                                answeredModel,
                                latency,
                            )
                        } catch (e: AiConsentDeclined) {
                            testStatus = null
                            testDetail = context.stringResource(MR.strings.ai_consent_declined)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            testStatus = MR.strings.connection_failed
                            testDetail = (e.message ?: "Gemini request failed")
                                .replace(key, "[redacted]")
                                .take(400)
                        } finally {
                            isTesting = false
                        }
                    }
                }
            },
        )

        return Preference.PreferenceGroup(
            title = stringResource(MR.strings.ai_group_gemini),
            preferenceItems = items,
        )
    }
}
