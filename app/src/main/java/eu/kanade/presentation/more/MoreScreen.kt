package eu.kanade.presentation.more

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.more.settings.widget.SwitchPreferenceWidget
import eu.kanade.presentation.more.settings.widget.TextPreferenceWidget
import eu.kanade.presentation.theme.InkSection
import eu.kanade.presentation.theme.paperBackground
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.ui.more.DownloadQueueState
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.automirroredrounded.Help
import mihon.icons.materialsymbols.automirroredrounded.Label
import mihon.icons.materialsymbols.rounded.CloudOff
import mihon.icons.materialsymbols.rounded.Download
import mihon.icons.materialsymbols.rounded.Info
import mihon.icons.materialsymbols.rounded.Person
import mihon.icons.materialsymbols.rounded.QueryStats
import mihon.icons.materialsymbols.rounded.Settings
import mihon.icons.materialsymbols.rounded.Storage
import tachiyomi.core.common.Constants
import tachiyomi.i18n.*
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.ScrollbarLazyColumn
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun MoreScreen(
    downloadQueueStateProvider: () -> DownloadQueueState,
    downloadedOnly: Boolean,
    onDownloadedOnlyChange: (Boolean) -> Unit,
    incognitoMode: Boolean,
    onIncognitoModeChange: (Boolean) -> Unit,
    onClickDownloadQueue: () -> Unit,
    onClickCategories: () -> Unit,
    onClickStats: () -> Unit,
    onClickReaderProfile: () -> Unit,
    onClickDataAndStorage: () -> Unit,
    onClickSettings: () -> Unit,
    onClickAbout: () -> Unit,
    libraryTitlesCount: Int?,
    downloadedChaptersCount: Int?,
) {
    val uriHandler = LocalUriHandler.current

    Scaffold(containerColor = MaterialTheme.paperBackground) { contentPadding ->
        tachiyomi.presentation.core.components.adaptive.AdaptiveContentContainer {
            ScrollbarLazyColumn(contentPadding = contentPadding) {
                item {
                    MoreSummaryCard(
                        libraryTitlesCount = libraryTitlesCount,
                        downloadedChaptersCount = downloadedChaptersCount,
                    )
                }

                item {
                    InkSection(
                        text = stringResource(MR.strings.pref_category_reading),
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
                item {
                    MoreGroupCard {
                        SwitchPreferenceWidget(
                            title = stringResource(MR.strings.label_downloaded_only),
                            subtitle = stringResource(MR.strings.downloaded_only_summary),
                            icon = MaterialSymbols.Rounded.CloudOff,
                            checked = downloadedOnly,
                            onCheckedChanged = onDownloadedOnlyChange,
                        )
                        MoreGroupDivider()
                        SwitchPreferenceWidget(
                            title = stringResource(MR.strings.pref_incognito_mode),
                            subtitle = stringResource(MR.strings.pref_incognito_mode_summary),
                            icon = ImageVector.vectorResource(R.drawable.ic_glasses_24dp),
                            checked = incognitoMode,
                            onCheckedChanged = onIncognitoModeChange,
                        )
                    }
                }

                item {
                    InkSection(text = stringResource(MR.strings.pref_category_downloads))
                }
                item {
                    MoreGroupCard {
                        val downloadQueueState = downloadQueueStateProvider()
                        TextPreferenceWidget(
                            title = stringResource(MR.strings.label_download_queue),
                            subtitle = when (downloadQueueState) {
                                DownloadQueueState.Stopped -> null
                                is DownloadQueueState.Paused -> {
                                    val pending = downloadQueueState.pending
                                    if (pending == 0) {
                                        stringResource(MR.strings.paused)
                                    } else {
                                        "${stringResource(MR.strings.paused)} • ${
                                            pluralStringResource(
                                                MR.plurals.download_queue_summary,
                                                count = pending,
                                                pending,
                                            )
                                        }"
                                    }
                                }
                                is DownloadQueueState.Downloading -> {
                                    val pending = downloadQueueState.pending
                                    pluralStringResource(
                                        MR.plurals.download_queue_summary,
                                        count = pending,
                                        pending,
                                    )
                                }
                            },
                            icon = MaterialSymbols.Rounded.Download,
                            onPreferenceClick = onClickDownloadQueue,
                        )
                    }
                }

                item {
                    InkSection(text = stringResource(MR.strings.label_library))
                }
                item {
                    MoreGroupCard {
                        TextPreferenceWidget(
                            title = stringResource(MR.strings.categories),
                            icon = MaterialSymbols.AutoMirroredRounded.Label,
                            onPreferenceClick = onClickCategories,
                        )
                        MoreGroupDivider()
                        TextPreferenceWidget(
                            title = stringResource(MR.strings.label_stats),
                            icon = MaterialSymbols.Rounded.QueryStats,
                            onPreferenceClick = onClickStats,
                        )
                        MoreGroupDivider()
                        TextPreferenceWidget(
                            title = stringResource(MR.strings.reader_profile_title),
                            icon = MaterialSymbols.Rounded.Person,
                            onPreferenceClick = onClickReaderProfile,
                        )
                    }
                }

                item {
                    InkSection(text = stringResource(MR.strings.more_group_app))
                }
                item {
                    MoreGroupCard {
                        TextPreferenceWidget(
                            title = stringResource(MR.strings.label_settings),
                            icon = MaterialSymbols.Rounded.Settings,
                            onPreferenceClick = onClickSettings,
                        )
                        MoreGroupDivider()
                        TextPreferenceWidget(
                            title = stringResource(MR.strings.label_data_storage),
                            icon = MaterialSymbols.Rounded.Storage,
                            onPreferenceClick = onClickDataAndStorage,
                        )
                        MoreGroupDivider()
                        TextPreferenceWidget(
                            title = stringResource(MR.strings.pref_category_about),
                            icon = MaterialSymbols.Rounded.Info,
                            onPreferenceClick = onClickAbout,
                        )
                        MoreGroupDivider()
                        TextPreferenceWidget(
                            title = stringResource(MR.strings.label_help),
                            icon = MaterialSymbols.AutoMirroredRounded.Help,
                            onPreferenceClick = { uriHandler.openUri(Constants.URL_HELP) },
                        )
                    }
                }

                item {
                    Spacer(
                        modifier = Modifier.height(
                            24.dp + eu.kanade.presentation.theme.LocalFloatingNavHeight.current,
                        ),
                    )
                }
            }
        }
    }
}

/**
 * The dashboard's identity card, replacing the lone logo band: the app's name and
 * version, plus a one-line snapshot of the library (titles, downloaded chapters).
 * The counts arrive asynchronously; the line simply appears once they're known.
 */
@Composable
private fun MoreSummaryCard(
    libraryTitlesCount: Int?,
    downloadedChaptersCount: Int?,
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 16.dp),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ),
    ) {
        Row(
            modifier = Modifier.padding(20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_mihon),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(48.dp),
            )

            Spacer(modifier = Modifier.width(16.dp))

            Column {
                Text(
                    text = stringResource(MR.strings.app_name),
                    style = MaterialTheme.typography.titleLarge,
                )
                Text(
                    text = "${stringResource(MR.strings.version)} ${BuildConfig.VERSION_NAME}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (libraryTitlesCount != null && downloadedChaptersCount != null) {
                    Text(
                        text = "${
                            pluralStringResource(
                                MR.plurals.more_summary_titles,
                                libraryTitlesCount,
                                libraryTitlesCount,
                            )
                        } · ${
                            pluralStringResource(
                                MR.plurals.more_summary_downloaded,
                                downloadedChaptersCount,
                                downloadedChaptersCount,
                            )
                        }",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun MoreGroupCard(
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ),
    ) {
        Column(content = content)
    }
}

@Composable
private fun MoreGroupDivider() {
    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
}
