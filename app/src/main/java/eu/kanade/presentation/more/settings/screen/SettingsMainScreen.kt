package eu.kanade.presentation.more.settings.screen

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.graphics.ColorUtils
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.Navigator
import cafe.adriel.voyager.navigator.currentOrThrow
import dev.icerock.moko.resources.StringResource
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.AppBarActions
import eu.kanade.presentation.more.settings.screen.about.AboutScreen
import eu.kanade.presentation.more.settings.widget.TextPreferenceWidget
import eu.kanade.presentation.util.LocalBackPress
import eu.kanade.presentation.util.Screen
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.automirroredrounded.ChromeReaderMode
import mihon.icons.materialsymbols.rounded.Code
import mihon.icons.materialsymbols.rounded.CollectionsBookmark
import mihon.icons.materialsymbols.rounded.Download
import mihon.icons.materialsymbols.rounded.Explore
import mihon.icons.materialsymbols.rounded.Folder
import mihon.icons.materialsymbols.rounded.Info
import mihon.icons.materialsymbols.rounded.Palette
import mihon.icons.materialsymbols.rounded.PeopleAlt
import mihon.icons.materialsymbols.rounded.Public
import mihon.icons.materialsymbols.rounded.Search
import mihon.icons.materialsymbols.rounded.Security
import mihon.icons.materialsymbols.rounded.Settings
import mihon.icons.materialsymbols.rounded.Storage
import mihon.icons.materialsymbols.rounded.Sync
import tachiyomi.i18n.*
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import cafe.adriel.voyager.core.screen.Screen as VoyagerScreen

object SettingsMainScreen : Screen() {

    @Composable
    override fun Content() {
        Content(twoPane = false)
    }

    @Composable
    private fun getPalerSurface(): Color {
        val surface = MaterialTheme.colorScheme.surface
        val dark = isSystemInDarkTheme()
        return remember(surface, dark) {
            val arr = FloatArray(3)
            ColorUtils.colorToHSL(surface.toArgb(), arr)
            arr[2] = if (dark) {
                arr[2] - 0.05f
            } else {
                arr[2] + 0.02f
            }.coerceIn(0f, 1f)
            Color.hsl(arr[0], arr[1], arr[2])
        }
    }

    @Composable
    fun Content(twoPane: Boolean) {
        val navigator = LocalNavigator.currentOrThrow
        val backPress = LocalBackPress.currentOrThrow
        val containerColor = if (twoPane) getPalerSurface() else MaterialTheme.colorScheme.surface
        val topBarState = rememberTopAppBarState()

        Scaffold(
            topBarScrollBehavior = TopAppBarDefaults.pinnedScrollBehavior(topBarState),
            topBar = { scrollBehavior ->
                AppBar(
                    title = stringResource(MR.strings.label_settings),
                    navigateUp = backPress::invoke,
                    actions = {
                        AppBarActions(
                            listOf(
                                AppBar.Action(
                                    title = stringResource(MR.strings.action_search),
                                    icon = MaterialSymbols.Rounded.Search,
                                    onClick = { navigator.navigate(SettingsSearchScreen(), twoPane) },
                                ),
                            ),
                        )
                    },
                    scrollBehavior = scrollBehavior,
                )
            },
            containerColor = containerColor,
            content = { contentPadding ->
                val state = rememberLazyListState()
                val activeScreenClass = if (twoPane) navigator.items.firstOrNull()?.let { it::class } else null

                if (twoPane && activeScreenClass != null) {
                    val flatIndex = remember(activeScreenClass) {
                        var cursor = 1 // account for inline search bar
                        var found = -1
                        for (group in groups) {
                            cursor += 1 // section header
                            for (item in group.items) {
                                if (item.screen::class == activeScreenClass) {
                                    found = cursor
                                    break
                                }
                                cursor += 1
                            }
                            if (found >= 0) break
                        }
                        found
                    }
                    LaunchedEffect(flatIndex) {
                        if (flatIndex >= 0) {
                            state.animateScrollToItem(flatIndex)
                            if (flatIndex > 0) {
                                topBarState.contentOffset = topBarState.heightOffsetLimit
                            }
                        }
                    }
                }

                LazyColumn(
                    state = state,
                    contentPadding = contentPadding,
                ) {
                    item(key = "settings_inline_search") {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp)
                                .clip(RoundedCornerShape(24.dp))
                                .clickable { navigator.navigate(SettingsSearchScreen(), twoPane) },
                            shape = RoundedCornerShape(24.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Icon(
                                    imageVector = MaterialSymbols.Rounded.Search,
                                    contentDescription = stringResource(MR.strings.action_search_settings),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    text = stringResource(MR.strings.action_search_settings),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }

                    groups.forEach { group ->
                        item(key = "header_${group.titleRes.hashCode()}") {
                            Text(
                                text = stringResource(group.titleRes),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(
                                    start = 16.dp,
                                    end = 16.dp,
                                    top = 16.dp,
                                    bottom = 4.dp,
                                ),
                            )
                        }
                        items(
                            items = group.items,
                            key = { item -> item.titleRes.hashCode() },
                        ) { item ->
                            val selected = twoPane && activeScreenClass == item.screen::class
                            var modifier: Modifier = Modifier
                            var contentColor = LocalContentColor.current
                            if (twoPane) {
                                modifier = Modifier
                                    .padding(horizontal = 8.dp)
                                    .clip(RoundedCornerShape(24.dp))
                                    .then(
                                        if (selected) {
                                            Modifier.background(MaterialTheme.colorScheme.surfaceVariant)
                                        } else {
                                            Modifier
                                        },
                                    )
                                if (selected) {
                                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            }
                            CompositionLocalProvider(LocalContentColor provides contentColor) {
                                TextPreferenceWidget(
                                    modifier = modifier,
                                    title = stringResource(item.titleRes),
                                    subtitle = item.formatSubtitle(),
                                    icon = item.icon,
                                    onPreferenceClick = { navigator.navigate(item.screen, twoPane) },
                                )
                            }
                        }
                    }
                }
            },
        )
    }

    private fun Navigator.navigate(screen: VoyagerScreen, twoPane: Boolean) {
        if (twoPane) replaceAll(screen) else push(screen)
    }

    private data class SettingsGroup(
        val titleRes: StringResource,
        val items: List<Item>,
    )

    private data class Item(
        val titleRes: StringResource,
        val subtitleRes: StringResource? = null,
        val formatSubtitle: @Composable () -> String? = { subtitleRes?.let { stringResource(it) } },
        val icon: ImageVector,
        val screen: VoyagerScreen,
    )

    private val groups = listOf(
        SettingsGroup(
            titleRes = MR.strings.settings_group_reading_display,
            items = listOf(
                Item(
                    titleRes = MR.strings.pref_category_appearance,
                    subtitleRes = MR.strings.pref_appearance_summary,
                    icon = MaterialSymbols.Rounded.Palette,
                    screen = SettingsAppearanceScreen,
                ),
                Item(
                    titleRes = MR.strings.pref_category_library,
                    subtitleRes = MR.strings.pref_library_summary,
                    icon = MaterialSymbols.Rounded.CollectionsBookmark,
                    screen = SettingsLibraryScreen,
                ),
                Item(
                    titleRes = MR.strings.pref_category_reader,
                    subtitleRes = MR.strings.pref_reader_summary,
                    icon = MaterialSymbols.AutoMirroredRounded.ChromeReaderMode,
                    screen = SettingsReaderScreen,
                ),
                Item(
                    titleRes = MR.strings.pref_category_performance,
                    subtitleRes = MR.strings.pref_performance_summary,
                    icon = MaterialSymbols.Rounded.Settings,
                    screen = SettingsPerformanceScreen,
                ),
            ),
        ),
        SettingsGroup(
            titleRes = MR.strings.settings_group_content_sync,
            items = listOf(
                Item(
                    titleRes = MR.strings.pref_category_downloads,
                    subtitleRes = MR.strings.pref_downloads_summary,
                    icon = MaterialSymbols.Rounded.Download,
                    screen = SettingsDownloadScreen,
                ),
                Item(
                    titleRes = MR.strings.pref_category_tracking,
                    subtitleRes = MR.strings.pref_tracking_summary,
                    icon = MaterialSymbols.Rounded.Sync,
                    screen = SettingsTrackingScreen,
                ),
                Item(
                    titleRes = MR.strings.pref_category_sync,
                    subtitleRes = MR.strings.pref_sync_summary,
                    icon = MaterialSymbols.Rounded.Folder,
                    screen = SettingsSyncScreen,
                ),
                Item(
                    titleRes = MR.strings.browse,
                    subtitleRes = MR.strings.pref_browse_summary,
                    icon = MaterialSymbols.Rounded.Explore,
                    screen = SettingsBrowseScreen,
                ),
            ),
        ),
        SettingsGroup(
            titleRes = MR.strings.settings_group_system,
            items = listOf(
                Item(
                    titleRes = MR.strings.label_data_storage,
                    subtitleRes = MR.strings.pref_backup_summary,
                    icon = MaterialSymbols.Rounded.Storage,
                    screen = SettingsDataScreen,
                ),
                Item(
                    titleRes = MR.strings.pref_category_security,
                    subtitleRes = MR.strings.pref_security_summary,
                    icon = MaterialSymbols.Rounded.Security,
                    screen = SettingsSecurityScreen,
                ),
                Item(
                    titleRes = MR.strings.pref_category_ai,
                    subtitleRes = MR.strings.pref_ai_summary,
                    icon = MaterialSymbols.Rounded.Public,
                    screen = SettingsAiScreen,
                ),
                Item(
                    titleRes = MR.strings.pref_category_family_mode,
                    subtitleRes = MR.strings.pref_family_mode_summary,
                    icon = MaterialSymbols.Rounded.PeopleAlt,
                    screen = SettingsFamilyModeScreen,
                ),
                Item(
                    titleRes = MR.strings.pref_category_advanced,
                    subtitleRes = MR.strings.pref_advanced_summary,
                    icon = MaterialSymbols.Rounded.Code,
                    screen = SettingsAdvancedScreen,
                ),
                Item(
                    titleRes = MR.strings.pref_category_about,
                    formatSubtitle = {
                        "${stringResource(MR.strings.app_name)} ${AboutScreen.getVersionName(withBuildDate = false)}"
                    },
                    icon = MaterialSymbols.Rounded.Info,
                    screen = AboutScreen,
                ),
            ),
        ),
    )
}
