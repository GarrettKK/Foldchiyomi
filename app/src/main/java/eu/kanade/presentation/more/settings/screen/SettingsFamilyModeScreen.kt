package eu.kanade.presentation.more.settings.screen

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.presentation.more.settings.Preference
import mihon.app.di.appGraph
import tachiyomi.domain.family.FamilyModePreferences
import tachiyomi.i18n.*
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState

object SettingsFamilyModeScreen : SearchableSettings {

    @ReadOnlyComposable
    @Composable
    override fun getTitleRes() = MR.strings.pref_category_family_mode

    @Composable
    override fun getPreferences(): List<Preference> {
        val context = LocalContext.current
        val familyPreferences = remember { context.appGraph.familyModePreferences }
        return listOf(getFamilyGroup(familyPreferences))
    }

    @Composable
    private fun getFamilyGroup(
        familyPreferences: FamilyModePreferences,
    ): Preference.PreferenceGroup {
        val navigator = LocalNavigator.currentOrThrow
        val authorizer = rememberParentAuthorizer(familyPreferences)
        val pinHash by familyPreferences.parentPinHash.collectAsState()
        var showSetPin by remember { mutableStateOf(false) }
        val hasPin = pinHash.isNotEmpty()

        val items = mutableListOf<Preference.PreferenceItem<out Any, out Any>>()

        items += Preference.PreferenceItem.SwitchPreference(
            preference = familyPreferences.enabled,
            title = stringResource(MR.strings.pref_family_mode_enable),
            subtitle = stringResource(MR.strings.pref_family_mode_enable_summary),
            onValueChanged = { newValue ->
                if (newValue) {
                    // Anyone may turn Family Mode ON.
                    true
                } else {
                    // Turning it OFF is a parent action; the switch stays on
                    // until authorization completes.
                    authorizer.authorize { familyPreferences.enabled.set(false) }
                    false
                }
            },
        )

        items += Preference.PreferenceItem.TextPreference(
            title = stringResource(MR.strings.family_mode_manage),
            subtitle = stringResource(MR.strings.family_mode_manage_summary),
            onClick = {
                authorizer.authorize { navigator.push(FamilyModeEditorScreen) }
            },
        )

        if (hasPin) {
            items += Preference.PreferenceItem.TextPreference(
                title = stringResource(MR.strings.family_mode_parent_pin_change),
                onClick = {
                    authorizer.authorize { showSetPin = true }
                },
            )
            items += Preference.PreferenceItem.TextPreference(
                title = stringResource(MR.strings.family_mode_parent_pin_remove),
                onClick = {
                    authorizer.authorize { familyPreferences.clearParentPin() }
                },
            )
        } else {
            items += Preference.PreferenceItem.TextPreference(
                title = stringResource(MR.strings.family_mode_parent_pin_set),
                subtitle = stringResource(MR.strings.family_mode_parent_pin_summary),
                onClick = { showSetPin = true },
            )
        }

        ParentPinPromptDialog(authorizer, familyPreferences)
        if (showSetPin) {
            ParentPinSetDialog(
                preferences = familyPreferences,
                onDismiss = { showSetPin = false },
                onDone = { showSetPin = false },
            )
        }

        return Preference.PreferenceGroup(
            title = stringResource(MR.strings.pref_category_family_mode),
            preferenceItems = items,
        )
    }
}
