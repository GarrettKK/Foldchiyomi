package eu.kanade.domain.base

import android.content.Context
import dev.icerock.moko.resources.StringResource
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.preference.getEnum
import tachiyomi.i18n.*
import tachiyomi.i18n.MR

@Inject
@SingleIn(AppScope::class)
class BasePreferences(
    val context: Context,
    preferenceStore: PreferenceStore,
) {

    val downloadedOnly: Preference<Boolean> = preferenceStore.getBoolean(
        Preference.appStateKey("pref_downloaded_only"),
        false,
    )

    val incognitoMode: Preference<Boolean> = preferenceStore.getBoolean(Preference.appStateKey("incognito_mode"), false)

    val extensionInstaller: ExtensionInstallerPreference = ExtensionInstallerPreference(context, preferenceStore)

    val shownOnboardingFlow: Preference<Boolean> = preferenceStore.getBoolean(
        Preference.appStateKey("onboarding_complete"),
        false,
    )

    enum class ExtensionInstaller(val titleRes: StringResource, val requiresSystemPermission: Boolean) {
        LEGACY(MR.strings.ext_installer_legacy, true),
        PACKAGEINSTALLER(MR.strings.ext_installer_packageinstaller, true),
        SHIZUKU(MR.strings.ext_installer_shizuku, false),
        PRIVATE(MR.strings.ext_installer_private, false),
    }

    enum class PerformanceProfile(
        val titleRes: StringResource,
        val summaryRes: StringResource,
    ) {
        STANDARD(
            MR.strings.pref_performance_profile_standard,
            MR.strings.pref_performance_profile_standard_summary,
        ),
        LOW_RAM_POWER(
            MR.strings.pref_performance_profile_low_ram,
            MR.strings.pref_performance_profile_low_ram_summary,
        ),
        EINK_NXTPAPER(
            MR.strings.pref_performance_profile_eink,
            MR.strings.pref_performance_profile_eink_summary,
        ),
    }

    val performanceProfile: Preference<PerformanceProfile> = preferenceStore.getEnum(
        "pref_performance_profile",
        PerformanceProfile.STANDARD,
    )

    val reduceMotion: Preference<Boolean> = preferenceStore.getBoolean(
        "pref_reduce_motion",
        false,
    )

    val highQualityRenderer: Preference<Boolean> = preferenceStore.getBoolean("pref_high_quality_renderer_key", true)
}
