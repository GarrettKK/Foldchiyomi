package eu.kanade.presentation.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

// Keep marks in the margins. Artwork always gets its own unobstructed surface.
@Composable
internal fun InkSection(text: String, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp)
            .semantics(mergeDescendants = true) { heading() },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(width = 4.dp, height = 18.dp)
                .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(2.dp)),
        )
        Text(
            text = text,
            modifier = Modifier.padding(start = 10.dp),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
internal fun Modifier.inkPanel(selected: Boolean = false): Modifier {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(18.dp)
    return padding(horizontal = 12.dp, vertical = 3.dp)
        .clip(shape)
        .background(if (selected) colors.primaryContainer else colors.surfaceContainerLow)
        .border(1.dp, if (selected) colors.primary else colors.outlineVariant.copy(alpha = 0.45f), shape)
}

@Composable
internal fun Modifier.inkSearchField(): Modifier = fillMaxWidth()
    .padding(horizontal = 16.dp, vertical = 8.dp)
    .glassChrome(RoundedCornerShape(28.dp))
