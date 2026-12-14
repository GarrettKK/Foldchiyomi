package eu.kanade.presentation.manga.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import coil3.compose.AsyncImage
import eu.kanade.presentation.util.rememberResourceBitmapPainter
import eu.kanade.tachiyomi.R

enum class MangaCover(val ratio: Float) {
    Square(1f / 1f),
    Book(2f / 3f),
    ;

    @Composable
    operator fun invoke(
        data: Any?,
        modifier: Modifier = Modifier,
        contentDescription: String = "",
        shape: Shape = MaterialTheme.shapes.extraSmall,
        onClick: (() -> Unit)? = null,
    ) {
        AsyncImage(
            model = data,
            placeholder = CoverPlaceholderPainter,
            error = rememberResourceBitmapPainter(id = R.drawable.cover_error),
            contentDescription = contentDescription,
            modifier = modifier
                .aspectRatio(ratio)
                .clip(shape)
                .then(
                    if (onClick != null) {
                        Modifier.clickable(
                            role = Role.Button,
                            onClick = onClick,
                        )
                    } else {
                        Modifier
                    },
                ),
            contentScale = ContentScale.Crop,
        )
    }
}

private val CoverPlaceholderColor = Color(0x1F888888)
private val CoverPlaceholderPainter = ColorPainter(CoverPlaceholderColor)

/** Placeholder aspect (width / height) used until a cover's true shape has been learned. */
const val COVER_PLACEHOLDER_ASPECT = 2f / 3f

/**
 * Cover shown at its natural (true) aspect ratio instead of being cropped into a fixed
 * [MangaCover] ratio. The caller owns the aspect: pass the learned aspect for this cover, or
 * [COVER_PLACEHOLDER_ASPECT] until the first load reports the image's intrinsic size through
 * [onAspectLearned]. Once an aspect is learned for an item it must never be re-measured.
 */
@Composable
fun MangaCoverNatural(
    data: Any?,
    aspectRatio: Float,
    modifier: Modifier = Modifier,
    contentDescription: String = "",
    shape: Shape = MaterialTheme.shapes.extraSmall,
    onAspectLearned: ((Float) -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    AsyncImage(
        model = data,
        placeholder = CoverPlaceholderPainter,
        error = rememberResourceBitmapPainter(id = R.drawable.cover_error),
        contentDescription = contentDescription,
        modifier = modifier
            .aspectRatio(aspectRatio.coerceIn(0.2f, 5f))
            .clip(shape)
            .then(
                if (onClick != null) {
                    Modifier.clickable(
                        role = Role.Button,
                        onClick = onClick,
                    )
                } else {
                    Modifier
                },
            ),
        contentScale = ContentScale.Fit,
        onSuccess = { state ->
            if (onAspectLearned != null) {
                val image = state.result.image
                if (image.width > 0 && image.height > 0) {
                    onAspectLearned(image.width.toFloat() / image.height.toFloat())
                }
            }
        },
    )
}
