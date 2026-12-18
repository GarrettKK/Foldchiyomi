package eu.kanade.presentation.more.settings.screen

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.collectAsState as collectAsComposeState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import ca.mpreg.webgpuviewer.renderer.WebGpuAdapterIdentity
import eu.kanade.domain.base.BasePreferences.PerformanceProfile
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.viewer.webgpu.DevicePerformanceProfile
import eu.kanade.tachiyomi.ui.reader.viewer.webgpu.PerformanceProfileResolver
import kotlinx.collections.immutable.toPersistentMap
import mihon.app.di.appGraph
import tachiyomi.i18n.*
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState

object SettingsPerformanceScreen : SearchableSettings {

    @ReadOnlyComposable
    @Composable
    override fun getTitleRes() = MR.strings.pref_category_performance

    @Composable
    override fun getPreferences(): List<Preference> {
        val context = LocalContext.current
        val graph = remember { context.appGraph }
        val basePreferences = remember { graph.basePreferences }
        val readerPreferences = remember { graph.readerPreferences }

        val adapterRenderer by WebGpuAdapterIdentity.renderer.collectAsComposeState()
        val hardwareBudget = remember(context, adapterRenderer) {
            DevicePerformanceProfile.fromContext(context)
        }
        val selectedProfile by basePreferences.performanceProfile.collectAsState()
        val resolved = remember(selectedProfile, hardwareBudget) {
            PerformanceProfileResolver.resolve(selectedProfile, hardwareBudget)
        }

        val profileEntries = PerformanceProfile.entries.associateWith { profile ->
            stringResource(profile.titleRes)
        }.toPersistentMap()

        return listOf(
            Preference.PreferenceItem.ListPreference(
                preference = basePreferences.performanceProfile,
                entries = profileEntries,
                title = stringResource(MR.strings.pref_performance_profile),
                subtitle = stringResource(selectedProfile.summaryRes),
                onValueChanged = { newProfile ->
                    val cfg = PerformanceProfileResolver.resolve(newProfile, hardwareBudget)
                    basePreferences.reduceMotion.set(cfg.reduceMotion)
                    basePreferences.highQualityRenderer.set(cfg.highQualityRenderer)
                    readerPreferences.pageTransitions.set(!cfg.disablePageTurnAnimations)
                    if (cfg.disablePageTurnAnimations) {
                        readerPreferences.transitionAnimation.set(ReaderPreferences.TransitionAnimation.BASIC)
                        readerPreferences.transitionAnimationDual.set(ReaderPreferences.TransitionAnimation.BASIC)
                    }
                    true
                },
            ),
            Preference.PreferenceItem.TextPreference(
                title = stringResource(MR.strings.pref_performance_detected_hardware),
                subtitle = "${hardwareBudget.tier.name} · tile ${hardwareBudget.artCnnTileSize}px · preload ${hardwareBudget.preloadAhead}/${hardwareBudget.preloadBehind} · cache ${hardwareBudget.decodedCacheCap}",
                enabled = false,
            ),
            Preference.PreferenceItem.TextPreference(
                title = stringResource(MR.strings.pref_performance_effective_budget),
                subtitle = "${resolved.effectiveBudget.tier.name} · tile ${resolved.effectiveBudget.artCnnTileSize}px · preload ${resolved.effectiveBudget.preloadAhead}/${resolved.effectiveBudget.preloadBehind} · cache ${resolved.effectiveBudget.decodedCacheCap} · neuralBake=${resolved.effectiveBudget.allowPageLevelNeuralBake}",
                enabled = false,
            ),
            Preference.PreferenceGroup(
                title = stringResource(MR.strings.pref_performance_group_tuning),
                preferenceItems = kotlinx.collections.immutable.persistentListOf(
                    Preference.PreferenceItem.SwitchPreference(
                        preference = basePreferences.reduceMotion,
                        title = stringResource(MR.strings.pref_reduce_motion),
                        subtitle = stringResource(MR.strings.pref_reduce_motion_summary),
                        onValueChanged = { reduce ->
                            readerPreferences.pageTransitions.set(!reduce)
                            true
                        },
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = basePreferences.highQualityRenderer,
                        title = stringResource(MR.strings.pref_high_quality_renderer),
                        subtitle = stringResource(MR.strings.pref_high_quality_renderer_summary),
                    ),
                ),
            ),
        )
    }
}
