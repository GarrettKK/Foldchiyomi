package eu.kanade.presentation.more.settings.screen.appearance

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import dev.icerock.moko.resources.StringResource
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.presentation.more.settings.widget.TextPreferenceWidget
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.ui.main.MainActivity
import tachiyomi.i18n.*
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

@Composable
internal fun launcherIconPreference(): Preference.PreferenceItem.CustomPreference {
    val context = LocalContext.current
    val launcher = remember(context.applicationContext) { LauncherIcons(context.applicationContext) }
    var active by remember { mutableStateOf(launcher.current()) }
    var open by rememberSaveable { mutableStateOf(false) }
    var failed by rememberSaveable { mutableStateOf(false) }
    val title = stringResource(MR.strings.pref_launcher_icon)

    if (open) {
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text(title) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
                    for (choice in LauncherIcon.entries) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 56.dp)
                                .selectable(
                                    selected = active == choice,
                                    role = Role.RadioButton,
                                    onClick = {
                                        failed = !launcher.set(choice)
                                        active = launcher.current()
                                        if (!failed) open = false
                                    },
                                )
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            RadioButton(selected = active == choice, onClick = null)
                            LauncherIconPreview(choice)
                            Text(stringResource(choice.label))
                        }
                    }
                    if (failed) {
                        Text(
                            stringResource(MR.strings.pref_launcher_icon_failed),
                            modifier = Modifier.padding(top = 8.dp),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { open = false }) {
                    Text(stringResource(MR.strings.action_close))
                }
            },
        )
    }

    return Preference.PreferenceItem.CustomPreference(title = title) {
        TextPreferenceWidget(
            title = title,
            subtitle = stringResource(active.label),
            onPreferenceClick = {
                active = launcher.current()
                failed = false
                open = true
            },
        )
    }
}

@Composable
private fun LauncherIconPreview(choice: LauncherIcon) {
    // Show both explicit variants. The automatic option uses Android's system configuration.
    if (choice == LauncherIcon.System) return
    val context = LocalContext.current
    val pixels = with(LocalDensity.current) { 42.dp.roundToPx() }
    val bitmap = remember(context, choice, pixels) {
        ContextCompat.getDrawable(context, choice.icon)?.toBitmap(pixels, pixels)?.asImageBitmap()
    }
    if (bitmap != null) Image(bitmap, contentDescription = null, modifier = Modifier.size(42.dp))
}

private enum class LauncherIcon(val suffix: String, val icon: Int, val label: StringResource) {
    System("System", R.mipmap.ic_launcher, MR.strings.pref_launcher_icon_system),
    Day("Day", R.mipmap.ic_launcher_day, MR.strings.pref_launcher_icon_day),
    Night("Night", R.mipmap.ic_launcher_night, MR.strings.pref_launcher_icon_night),
}

private class LauncherIcons(context: Context) {
    private val packageManager = context.packageManager
    private val components = LauncherIcon.entries.associateWith {
        ComponentName(context.packageName, "${MainActivity::class.java.name}Icon${it.suffix}")
    }

    fun current(): LauncherIcon = LauncherIcon.entries.firstOrNull { icon ->
        when (packageManager.getComponentEnabledSetting(components.getValue(icon))) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
            PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> icon == LauncherIcon.System
            else -> false
        }
    } ?: LauncherIcon.System

    fun set(icon: LauncherIcon): Boolean {
        val enabled = components.getValue(icon)
        val previous = components.values.associateWith(packageManager::getComponentEnabledSetting)
        val changes = components.values.associateWith {
            when {
                it == enabled -> PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                else -> PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            }
        }.filter { (component, state) -> previous[component] != state }

        if (changes.isEmpty()) return true
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.setComponentEnabledSettings(
                    changes.map { (component, state) ->
                        PackageManager.ComponentEnabledSetting(component, state, PackageManager.DONT_KILL_APP)
                    },
                )
            } else {
                // Keep an available launcher entry even if a later package manager call fails.
                changes[enabled]?.let { update(enabled, it) }
                changes.filterKeys { it != enabled }.forEach { (component, state) ->
                    update(component, state)
                }
            }
            true
        } catch (_: RuntimeException) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                // Re-enable the old entry first, then restore the other previous states.
                val active = previous.entries.firstOrNull { (component, state) ->
                    state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED ||
                        (state == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT &&
                            component == components.getValue(LauncherIcon.System))
                }
                if (active != null && runCatching { update(active.key, active.value) }.isSuccess) {
                    previous.filterKeys { it != active.key }.forEach { (component, state) ->
                        runCatching { update(component, state) }
                    }
                }
            }
            false
        }
    }

    private fun update(component: ComponentName, state: Int) {
        packageManager.setComponentEnabledSetting(component, state, PackageManager.DONT_KILL_APP)
    }
}
