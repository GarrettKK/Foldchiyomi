package eu.kanade.presentation.reader.settings

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import eu.kanade.domain.manga.model.readerOrientation
import eu.kanade.domain.manga.model.readingMode
import eu.kanade.domain.manga.model.trimOverride
import eu.kanade.presentation.theme.inkSelectedChipColors
import eu.kanade.tachiyomi.ui.reader.setting.ReaderOrientation
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.setting.ReaderSettingsViewModel
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import eu.kanade.tachiyomi.ui.reader.viewer.webgpu.WebGpuViewer
import eu.kanade.tachiyomi.ui.reader.viewer.webtoon.WebtoonViewer
import mihon.app.di.appGraph
import tachiyomi.i18n.*
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.CheckboxItem
import tachiyomi.presentation.core.components.HeadingItem
import tachiyomi.presentation.core.components.SettingsChipRow
import tachiyomi.presentation.core.components.SettingsItemsPaddings
import tachiyomi.presentation.core.components.SliderItem
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import java.text.NumberFormat

@Composable
internal fun ColumnScope.ReadingModePage(viewModel: ReaderSettingsViewModel) {
    HeadingItem(MR.strings.pref_category_for_this_series)
    val manga by viewModel.mangaFlow.collectAsState()
    val viewer by viewModel.viewerFlow.collectAsState()

    val readingMode = remember(manga) { ReadingMode.fromPreference(manga?.readingMode?.toInt()) }
    SettingsChipRow(MR.strings.pref_category_reading_mode) {
        ReadingMode.entries.map {
            FilterChip(
                colors = inkSelectedChipColors(),
                selected = it == readingMode,
                onClick = { viewModel.onChangeReadingMode(it) },
                label = { Text(stringResource(it.stringRes)) },
            )
        }
    }

    if (viewer is WebGpuViewer) {
        val default = LocalContext.current.appGraph.readerPreferences.defaultReadingMode.get()
        val resolved = ReadingMode.fromPreference(
            when {
                readingMode == ReadingMode.DEFAULT -> default
                else -> manga?.readingMode?.toInt() ?: default
            },
        )
        if (resolved == ReadingMode.LEFT_TO_RIGHT || resolved == ReadingMode.RIGHT_TO_LEFT) {
            val dualPageView by viewModel.preferences.dualPageView.collectAsState()
            SettingsChipRow(MR.strings.pref_dual_page_view) {
                ReaderPreferences.DualPageView.entries.map {
                    FilterChip(
                        colors = inkSelectedChipColors(),
                        selected = it == dualPageView,
                        onClick = { viewModel.preferences.dualPageView.set(it) },
                        label = { Text(stringResource(it.titleRes)) },
                    )
                }
            }
        }

        if (resolved == ReadingMode.WEBTOON || resolved == ReadingMode.CONTINUOUS_VERTICAL) {
            val numberFormat = remember { NumberFormat.getPercentInstance() }
            val continuousMinWidth by viewModel.preferences.continuousMinWidth.collectAsState()
            SliderItem(
                value = continuousMinWidth,
                valueRange = ReaderPreferences.let { 1..100 },
                label = stringResource(MR.strings.pref_continuous_minwidth),
                valueString = numberFormat.format(continuousMinWidth / 100f),
                onChange = {
                    viewModel.preferences.continuousMinWidth.set(it)
                },
                pillColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            )

            if (resolved == ReadingMode.CONTINUOUS_VERTICAL) {
                val continuousGap by viewModel.preferences.continuousGap.collectAsState()
                SliderItem(
                    value = continuousGap,
                    valueRange = ReaderPreferences.let { 1..100 },
                    label = stringResource(MR.strings.pref_continuous_gap),
                    valueString = numberFormat.format(continuousGap / 100f),
                    onChange = {
                        viewModel.preferences.continuousGap.set(it)
                    },
                    pillColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                )
            }

            CheckboxItem(
                label = stringResource(MR.strings.pref_webtoon_disable_zoom_out),
                pref = viewModel.preferences.webtoonDisableZoomOut,
            )
        }
    }

    val orientation = remember(manga) { ReaderOrientation.fromPreference(manga?.readerOrientation?.toInt()) }
    SettingsChipRow(MR.strings.rotation_type) {
        ReaderOrientation.entries.map {
            FilterChip(
                colors = inkSelectedChipColors(),
                selected = it == orientation,
                onClick = { viewModel.onChangeOrientation(it) },
                label = { Text(stringResource(it.stringRes)) },
            )
        }
    }

    when (viewer) {
        is WebtoonViewer -> WebtoonViewerSettings(viewModel)
        is WebGpuViewer -> WebGpuViewerSettings(viewModel)
        else -> PagerViewerSettings(viewModel)
    }
}

@Composable
private fun ColumnScope.PagerViewerSettings(viewModel: ReaderSettingsViewModel) {
    HeadingItem(MR.strings.pager_viewer)

    val navigationModePager by viewModel.preferences.navigationModePager.collectAsState()
    val pagerNavInverted by viewModel.preferences.pagerNavInverted.collectAsState()
    TapZonesItems(
        selected = navigationModePager,
        onSelect = viewModel.preferences.navigationModePager::set,
        invertMode = pagerNavInverted,
        onSelectInvertMode = viewModel.preferences.pagerNavInverted::set,
    )

    val imageScaleType by viewModel.preferences.imageScaleType.collectAsState()
    SettingsChipRow(MR.strings.pref_image_scale_type) {
        ReaderPreferences.ImageScaleType.mapIndexed { index, it ->
            FilterChip(
                colors = inkSelectedChipColors(),
                selected = imageScaleType == index + 1,
                onClick = { viewModel.preferences.imageScaleType.set(index + 1) },
                label = { Text(stringResource(it)) },
            )
        }
    }

    val zoomStart by viewModel.preferences.zoomStart.collectAsState()
    SettingsChipRow(MR.strings.pref_zoom_start) {
        ReaderPreferences.ZoomStart.mapIndexed { index, it ->
            FilterChip(
                colors = inkSelectedChipColors(),
                selected = zoomStart == index + 1,
                onClick = { viewModel.preferences.zoomStart.set(index + 1) },
                label = { Text(stringResource(it)) },
            )
        }
    }

    // The global trim choice, Off/Safe here as in Settings - Aggressive is per-series
    // only and lives in the WebGPU sheet above.
    val cropBorders by viewModel.preferences.cropBorders.collectAsState()
    SettingsChipRow(MR.strings.pref_trim_page_margins) {
        listOf(ReaderPreferences.TrimMode.OFF, ReaderPreferences.TrimMode.SAFE).map {
            FilterChip(
                colors = inkSelectedChipColors(),
                selected = it == cropBorders,
                onClick = { viewModel.preferences.cropBorders.set(it) },
                label = { Text(stringResource(it.titleRes)) },
            )
        }
    }

    CheckboxItem(
        label = stringResource(MR.strings.pref_landscape_zoom),
        pref = viewModel.preferences.landscapeZoom,
    )

    CheckboxItem(
        label = stringResource(MR.strings.pref_navigate_pan),
        pref = viewModel.preferences.navigateToPan,
    )

    val dualPageSplitPaged by viewModel.preferences.dualPageSplitPaged.collectAsState()
    CheckboxItem(
        label = stringResource(MR.strings.pref_dual_page_split),
        pref = viewModel.preferences.dualPageSplitPaged,
    )

    if (dualPageSplitPaged) {
        CheckboxItem(
            label = stringResource(MR.strings.pref_dual_page_invert),
            pref = viewModel.preferences.dualPageInvertPaged,
        )
    }

    val dualPageRotateToFit by viewModel.preferences.dualPageRotateToFit.collectAsState()
    CheckboxItem(
        label = stringResource(MR.strings.pref_page_rotate),
        pref = viewModel.preferences.dualPageRotateToFit,
    )

    if (dualPageRotateToFit) {
        CheckboxItem(
            label = stringResource(MR.strings.pref_page_rotate_invert),
            pref = viewModel.preferences.dualPageRotateToFitInvert,
        )
    }
}

@Composable
private fun ColumnScope.WebtoonViewerSettings(viewModel: ReaderSettingsViewModel) {
    val numberFormat = remember { NumberFormat.getPercentInstance() }

    HeadingItem(MR.strings.webtoon_viewer)

    val navigationModeWebtoon by viewModel.preferences.navigationModeWebtoon.collectAsState()
    val webtoonNavInverted by viewModel.preferences.webtoonNavInverted.collectAsState()
    TapZonesItems(
        selected = navigationModeWebtoon,
        onSelect = viewModel.preferences.navigationModeWebtoon::set,
        invertMode = webtoonNavInverted,
        onSelectInvertMode = viewModel.preferences.webtoonNavInverted::set,
    )

    val webtoonSidePadding by viewModel.preferences.webtoonSidePadding.collectAsState()
    SliderItem(
        value = webtoonSidePadding,
        valueRange = ReaderPreferences.let { it.WEBTOON_PADDING_MIN..it.WEBTOON_PADDING_MAX },
        label = stringResource(MR.strings.pref_webtoon_side_padding),
        valueString = numberFormat.format(webtoonSidePadding / 100f),
        onChange = {
            viewModel.preferences.webtoonSidePadding.set(it)
        },
        pillColor = MaterialTheme.colorScheme.surfaceContainerHighest,
    )

    CheckboxItem(
        label = stringResource(MR.strings.pref_crop_borders),
        pref = viewModel.preferences.cropBordersWebtoon,
    )

    val dualPageSplitWebtoon by viewModel.preferences.dualPageSplitWebtoon.collectAsState()
    CheckboxItem(
        label = stringResource(MR.strings.pref_dual_page_split),
        pref = viewModel.preferences.dualPageSplitWebtoon,
    )

    if (dualPageSplitWebtoon) {
        CheckboxItem(
            label = stringResource(MR.strings.pref_dual_page_invert),
            pref = viewModel.preferences.dualPageInvertWebtoon,
        )
    }

    val dualPageRotateToFitWebtoon by viewModel.preferences.dualPageRotateToFitWebtoon.collectAsState()
    CheckboxItem(
        label = stringResource(MR.strings.pref_page_rotate),
        pref = viewModel.preferences.dualPageRotateToFitWebtoon,
    )

    if (dualPageRotateToFitWebtoon) {
        CheckboxItem(
            label = stringResource(MR.strings.pref_page_rotate_invert),
            pref = viewModel.preferences.dualPageRotateToFitInvertWebtoon,
        )
    }

    CheckboxItem(
        label = stringResource(MR.strings.pref_double_tap_zoom),
        pref = viewModel.preferences.webtoonDoubleTapZoomEnabled,
    )
    CheckboxItem(
        label = stringResource(MR.strings.pref_webtoon_disable_zoom_out),
        pref = viewModel.preferences.webtoonDisableZoomOut,
    )
}

@Composable
private fun ColumnScope.TapZonesItems(
    selected: Int,
    onSelect: (Int) -> Unit,
    invertMode: ReaderPreferences.TappingInvertMode,
    onSelectInvertMode: (ReaderPreferences.TappingInvertMode) -> Unit,
) {
    SettingsChipRow(MR.strings.pref_viewer_nav) {
        ReaderPreferences.TapZones.mapIndexed { index, it ->
            FilterChip(
                colors = inkSelectedChipColors(),
                selected = selected == index,
                onClick = { onSelect(index) },
                label = { Text(stringResource(it)) },
            )
        }
    }

    if (selected != 5) {
        SettingsChipRow(MR.strings.pref_read_with_tapping_inverted) {
            ReaderPreferences.TappingInvertMode.entries.map {
                FilterChip(
                    colors = inkSelectedChipColors(),
                    selected = it == invertMode,
                    onClick = { onSelectInvertMode(it) },
                    label = { Text(stringResource(it.titleRes)) },
                )
            }
        }
    }
}

@Composable
private fun ColumnScope.WebGpuViewerSettings(viewModel: ReaderSettingsViewModel) {
    HeadingItem(MR.strings.webgpu_viewer)

    val manga by viewModel.mangaFlow.collectAsState()
    val viewer by viewModel.viewerFlow.collectAsState()

    val readingMode = remember(manga) { ReadingMode.fromPreference(manga?.readingMode?.toInt()) }
    val default = LocalContext.current.appGraph.readerPreferences.defaultReadingMode.get()
    val resolved = ReadingMode.fromPreference(
        when {
            readingMode == ReadingMode.DEFAULT -> default
            else -> manga?.readingMode?.toInt() ?: default
        },
    )
    val isDual = (viewer as? WebGpuViewer)?.isDualPageMode() == true
    val continuous = resolved == ReadingMode.WEBTOON || resolved == ReadingMode.CONTINUOUS_VERTICAL

    // The webtoon modes read the webtoon section's settings, as WebGpuConfig does.
    val navigationModePref =
        if (continuous) viewModel.preferences.navigationModeWebtoon else viewModel.preferences.navigationModePager
    val navInvertedPref =
        if (continuous) viewModel.preferences.webtoonNavInverted else viewModel.preferences.pagerNavInverted
    val navigationMode by navigationModePref.collectAsState()
    val navInverted by navInvertedPref.collectAsState()
    TapZonesItems(
        selected = navigationMode,
        onSelect = navigationModePref::set,
        invertMode = navInverted,
        onSelectInvertMode = navInvertedPref::set,
    )

    CheckboxItem(
        label = stringResource(MR.strings.pref_double_tap_zoom),
        pref = if (continuous) {
            viewModel.preferences.webtoonDoubleTapZoomEnabled
        } else {
            viewModel.preferences.pagerDoubleTapZoomEnabled
        },
    )

    if (continuous) {
        // No trim control at all here: trim can never work in the continuous modes, so
        // the sheet shows only what works in this mode (hide, don't grey out).
    } else {
        val bubbleZoom by viewModel.preferences.bubbleZoom.collectAsState()
        CheckboxItem(
            label = stringResource(MR.strings.pref_bubble_zoom),
            pref = viewModel.preferences.bubbleZoom,
        )
        if (bubbleZoom) {
            val gesture by viewModel.preferences.bubbleZoomGesture.collectAsState()
            SettingsChipRow(MR.strings.pref_bubble_zoom_gesture) {
                ReaderPreferences.BubbleZoomGesture.entries.forEach {
                    FilterChip(
                        colors = inkSelectedChipColors(),
                        selected = it == gesture,
                        onClick = { viewModel.preferences.bubbleZoomGesture.set(it) },
                        label = { Text(stringResource(it.titleRes)) },
                    )
                }
            }
        }
        CheckboxItem(
            label = stringResource(MR.strings.pref_panel_zoom),
            pref = viewModel.preferences.panelZoom,
        )
        CheckboxItem(
            label = stringResource(MR.strings.pref_page_turn_sound),
            pref = viewModel.preferences.pageTurnSound,
        )

        // This series' own trim choice. Aggressive exists only here - it is never a
        // global default - and "Use default" hands the series back to the global choice.
        val trimOverride = remember(manga) {
            manga?.trimOverride ?: ReaderPreferences.TrimOverride.DEFAULT
        }
        val globalTrimMode by viewModel.preferences.cropBorders.collectAsState()
        SettingsChipRow(MR.strings.pref_trim_page_margins) {
            ReaderPreferences.TrimOverride.entries.map {
                FilterChip(
                    colors = inkSelectedChipColors(),
                    selected = it == trimOverride,
                    onClick = { viewModel.onChangeTrimOverride(it) },
                    label = { Text(stringResource(it.titleRes)) },
                )
            }
        }
        Text(
            text = stringResource((trimOverride.mode ?: globalTrimMode).summaryRes),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(
                start = SettingsItemsPaddings.Horizontal,
                end = SettingsItemsPaddings.Horizontal,
                bottom = SettingsItemsPaddings.Vertical,
            ),
        )
    }

    if (isDual) {
        val transitionAnimation by viewModel.preferences.transitionAnimationDual.collectAsState()
        SettingsChipRow(MR.strings.pref_transition_animation_dual) {
            (
                ReaderPreferences.TransitionAnimation.entries - ReaderPreferences.TransitionAnimation.FLIP_LEFT -
                    ReaderPreferences.TransitionAnimation.FLIP_RIGHT
                ).forEach {
                FilterChip(
                    colors = inkSelectedChipColors(),
                    selected = it == transitionAnimation,
                    onClick = { viewModel.preferences.transitionAnimationDual.set(it) },
                    label = { Text(stringResource(it.titleRes)) },
                )
            }
        }
        val cutoutMode by viewModel.preferences.cutoutModeDual.collectAsState()
        SettingsChipRow(MR.strings.pref_cutout_mode_dual) {
            ReaderPreferences.CutoutMode.entries.forEach {
                FilterChip(
                    colors = inkSelectedChipColors(),
                    selected = it == cutoutMode,
                    onClick = { viewModel.preferences.cutoutModeDual.set(it) },
                    label = { Text(stringResource(it.titleRes)) },
                )
            }
        }
        return
    }

    if (resolved != ReadingMode.WEBTOON && resolved != ReadingMode.CONTINUOUS_VERTICAL) {
        val imageScaleType by viewModel.preferences.imageScaleType.collectAsState()
        val selectedScaleType = ReaderPreferences.ImageScaleType.getOrNull(imageScaleType - 1)
        SettingsChipRow(MR.strings.pref_image_scale_type) {
            ReaderPreferences.ImageScaleTypeWebGpuViewer.forEach {
                FilterChip(
                    colors = inkSelectedChipColors(),
                    selected = selectedScaleType == it,
                    onClick = {
                        viewModel.preferences.imageScaleType.set(ReaderPreferences.ImageScaleType.indexOf(it) + 1)
                    },
                    label = { Text(stringResource(it)) },
                )
            }
        }

        if (selectedScaleType == MR.strings.scale_type_smart_fit) {
            val fillPreference = viewModel.preferences.smartFitFillPercent
            val fill by fillPreference.collectAsState()
            val percentFormat = remember { NumberFormat.getPercentInstance() }
            SliderItem(
                value = fill,
                valueRange = 50..100,
                label = stringResource(MR.strings.pref_smart_fit_fill),
                valueString = percentFormat.format(fill / 100f),
                onChange = fillPreference::set,
                pillColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            )
        }

        val zoomStart by viewModel.preferences.zoomStart.collectAsState()
        SettingsChipRow(MR.strings.pref_zoom_start) {
            ReaderPreferences.ZoomStart.mapIndexed { index, it ->
                FilterChip(
                    colors = inkSelectedChipColors(),
                    selected = zoomStart == index + 1,
                    onClick = { viewModel.preferences.zoomStart.set(index + 1) },
                    label = { Text(stringResource(it)) },
                )
            }
        }

        CheckboxItem(
            label = stringResource(MR.strings.pref_landscape_zoom),
            pref = viewModel.preferences.landscapeZoom,
        )

        CheckboxItem(
            label = stringResource(MR.strings.pref_navigate_pan),
            pref = viewModel.preferences.navigateToPan,
        )

        val transitionAnimation by viewModel.preferences.transitionAnimation.collectAsState()
        SettingsChipRow(MR.strings.pref_transition_animation) {
            ReaderPreferences.TransitionAnimation.entries.forEach {
                FilterChip(
                    colors = inkSelectedChipColors(),
                    selected = it == transitionAnimation,
                    onClick = { viewModel.preferences.transitionAnimation.set(it) },
                    label = { Text(stringResource(it.titleRes)) },
                )
            }
        }

        val cutoutMode by viewModel.preferences.cutoutMode.collectAsState()
        SettingsChipRow(MR.strings.pref_cutout_mode) {
            ReaderPreferences.CutoutMode.entries.forEach {
                FilterChip(
                    colors = inkSelectedChipColors(),
                    selected = it == cutoutMode,
                    onClick = { viewModel.preferences.cutoutMode.set(it) },
                    label = { Text(stringResource(it.titleRes)) },
                )
            }
        }
    }
}
