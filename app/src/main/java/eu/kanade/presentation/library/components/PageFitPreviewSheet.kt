package eu.kanade.presentation.library.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaCover
import tachiyomi.i18n.*
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.adaptive.LocalInkCurlWindowState
import tachiyomi.presentation.core.i18n.stringResource
import kotlin.math.roundToInt

/**
 * Pure geometry & scale spec for the live "Try page fit" viewport preview.
 */
@Immutable
data class PageFitPreviewSpec(
    val scaleType: Int,
    val contentScale: ContentScale,
    val heightFraction: Float,
    val widthFraction: Float,
    val trimPaddingDp: Int,
    val showsSmartFitSlider: Boolean,
)

fun computePageFitPreviewSpec(
    scaleType: Int,
    smartFitFillPercent: Int,
    trimMode: ReaderPreferences.TrimMode,
): PageFitPreviewSpec {
    val clampedScale = scaleType.coerceIn(1, ReaderPreferences.ImageScaleType.size)
    val clampedFill = smartFitFillPercent.coerceIn(SMART_FIT_MIN_PERCENT, SMART_FIT_MAX_PERCENT)
    val trimPadding = when (trimMode) {
        ReaderPreferences.TrimMode.OFF -> 12
        ReaderPreferences.TrimMode.SAFE -> 5
        ReaderPreferences.TrimMode.AGGRESSIVE -> 0
    }

    return when (clampedScale) {
        // 1: Fit screen
        1 -> PageFitPreviewSpec(
            scaleType = 1,
            contentScale = ContentScale.Fit,
            heightFraction = 1f,
            widthFraction = 1f,
            trimPaddingDp = trimPadding,
            showsSmartFitSlider = false,
        )
        // 2: Stretch
        2 -> PageFitPreviewSpec(
            scaleType = 2,
            contentScale = ContentScale.FillBounds,
            heightFraction = 1f,
            widthFraction = 1f,
            trimPaddingDp = trimPadding,
            showsSmartFitSlider = false,
        )
        // 3: Fit width
        3 -> PageFitPreviewSpec(
            scaleType = 3,
            contentScale = ContentScale.FillWidth,
            heightFraction = 1f,
            widthFraction = 1f,
            trimPaddingDp = trimPadding,
            showsSmartFitSlider = false,
        )
        // 4: Fit height
        4 -> PageFitPreviewSpec(
            scaleType = 4,
            contentScale = ContentScale.FillHeight,
            heightFraction = 1f,
            widthFraction = 1f,
            trimPaddingDp = trimPadding,
            showsSmartFitSlider = false,
        )
        // 5: Original size (native unscaled preview)
        5 -> PageFitPreviewSpec(
            scaleType = 5,
            contentScale = ContentScale.Inside,
            heightFraction = 0.72f,
            widthFraction = 0.72f,
            trimPaddingDp = trimPadding,
            showsSmartFitSlider = false,
        )
        // 6: Smart fit (fills target % of viewport height)
        else -> PageFitPreviewSpec(
            scaleType = 6,
            contentScale = ContentScale.Fit,
            heightFraction = clampedFill / 100f,
            widthFraction = 1f,
            trimPaddingDp = trimPadding,
            showsSmartFitSlider = true,
        )
    }
}

const val SMART_FIT_MIN_PERCENT = 60
const val SMART_FIT_MAX_PERCENT = 100

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PageFitPreviewSheet(
    manga: Manga,
    initialScaleType: Int,
    initialSmartFitFillPercent: Int,
    initialTrimMode: ReaderPreferences.TrimMode,
    onDismiss: () -> Unit,
    onSave: (scaleType: Int, smartFitFillPercent: Int, trimMode: ReaderPreferences.TrimMode) -> Unit,
    onApplyAndResume: (scaleType: Int, smartFitFillPercent: Int, trimMode: ReaderPreferences.TrimMode) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val windowState = LocalInkCurlWindowState.current

    var selectedScaleType by remember(initialScaleType) {
        mutableIntStateOf(initialScaleType.coerceIn(1, ReaderPreferences.ImageScaleType.size))
    }
    var smartFitPercent by remember(initialSmartFitFillPercent) {
        mutableIntStateOf(initialSmartFitFillPercent.coerceIn(SMART_FIT_MIN_PERCENT, SMART_FIT_MAX_PERCENT))
    }
    var selectedTrimMode by remember(initialTrimMode) {
        mutableStateOf(initialTrimMode)
    }

    val spec = remember(selectedScaleType, smartFitPercent, selectedTrimMode) {
        computePageFitPreviewSpec(
            scaleType = selectedScaleType,
            smartFitFillPercent = smartFitPercent,
            trimMode = selectedTrimMode,
        )
    }

    val viewportAspect = if (windowState.canShowTwoPane) 4f / 3f else 9f / 16f

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = stringResource(MR.strings.page_fit_preview_title),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = manga.title,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            // Live interactive reader viewport frame
            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                Surface(
                    modifier = Modifier
                        .widthIn(max = if (windowState.canShowTwoPane) 280.dp else 185.dp)
                        .fillMaxWidth()
                        .aspectRatio(viewportAspect),
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.surface)
                            .padding(spec.trimPaddingDp.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        AsyncImage(
                            model = MangaCover(
                                mangaId = manga.id,
                                sourceId = manga.source,
                                isMangaFavorite = manga.favorite,
                                url = manga.thumbnailUrl,
                                lastModified = manga.coverLastModified,
                            ),
                            contentDescription = manga.title,
                            contentScale = spec.contentScale,
                            modifier = Modifier
                                .fillMaxWidth(spec.widthFraction)
                                .fillMaxHeight(spec.heightFraction)
                                .clip(RoundedCornerShape(4.dp)),
                        )
                    }
                }
            }

            // Scale mode selector
            Text(
                text = stringResource(MR.strings.pref_image_scale_type),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ReaderPreferences.ImageScaleType.forEachIndexed { index, labelRes ->
                    val modeValue = index + 1
                    FilterChip(
                        selected = selectedScaleType == modeValue,
                        onClick = { selectedScaleType = modeValue },
                        label = { Text(stringResource(labelRes)) },
                    )
                }
            }

            // Smart Fit fill slider (only when Smart Fit is active)
            if (spec.showsSmartFitSlider) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(MR.strings.page_fit_smart_fill_label),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "$smartFitPercent%",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Slider(
                        value = smartFitPercent.toFloat(),
                        onValueChange = { raw ->
                            smartFitPercent = ((raw / 5f).roundToInt() * 5)
                                .coerceIn(SMART_FIT_MIN_PERCENT, SMART_FIT_MAX_PERCENT)
                        },
                        valueRange = SMART_FIT_MIN_PERCENT.toFloat()..SMART_FIT_MAX_PERCENT.toFloat(),
                        steps = ((SMART_FIT_MAX_PERCENT - SMART_FIT_MIN_PERCENT) / 5) - 1,
                    )
                }
            }

            // Margin trim selector
            Text(
                text = stringResource(MR.strings.pref_crop_borders),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ReaderPreferences.TrimMode.entries.forEach { mode ->
                    FilterChip(
                        selected = selectedTrimMode == mode,
                        onClick = { selectedTrimMode = mode },
                        label = { Text(stringResource(mode.titleRes)) },
                    )
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            // Action CTAs
            Button(
                onClick = { onApplyAndResume(selectedScaleType, smartFitPercent, selectedTrimMode) },
                modifier = Modifier.fillMaxWidth(),
                shape = CircleShape,
            ) {
                Text(stringResource(MR.strings.action_apply_and_resume))
            }

            OutlinedButton(
                onClick = { onSave(selectedScaleType, smartFitPercent, selectedTrimMode) },
                modifier = Modifier.fillMaxWidth(),
                shape = CircleShape,
            ) {
                Text(stringResource(MR.strings.action_save_page_fit))
            }
        }
    }
}
