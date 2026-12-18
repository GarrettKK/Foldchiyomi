package eu.kanade.presentation.more

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.R

@Composable
fun LogoHeader(
    iconPadding: PaddingValues = PaddingValues(),
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        InkCurlBrandMark(
            modifier = Modifier
                .padding(iconPadding)
                .size(64.dp),
        )

        HorizontalDivider()
    }
}

@Composable
internal fun InkCurlBrandMark(modifier: Modifier = Modifier) {
    val artwork = if (MaterialTheme.colorScheme.surface.luminance() < 0.5f) {
        R.drawable.ic_launcher_foreground_night
    } else {
        R.drawable.ic_launcher_foreground
    }
    Icon(
        painter = painterResource(artwork),
        contentDescription = null,
        tint = Color.Unspecified,
        modifier = modifier,
    )
}
