package eu.kanade.tachiyomi.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.theme.glassChrome
import eu.kanade.presentation.theme.inkCurlAccent
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.ExpandLess
import mihon.icons.materialsymbols.rounded.LocalLibrary
import mihon.icons.materialsymbols.rounded.Search
import mihon.icons.materialsymbols.roundedfilled.PlayArrow
import tachiyomi.i18n.*
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

/**
 * The Thumb Deck: a floating fake-glass control cluster for wide postures
 * (Library Home gap round-2 item 8 / wishlist §2.B floating dock). Holds the
 * three one-handed actions — Library, Search (Get New Stories) and Resume —
 * in the holding-side bottom corner so a tablet or unfolded foldable can be
 * driven with one thumb. The top bar stays information-only and no artwork
 * is resized for it; content keeps the clearance the nav chrome reports.
 */
@Composable
fun ThumbDeckDock(
    actions: List<ThumbDeckAction>,
    selectedAction: ThumbDeckAction?,
    resumeTitle: String?,
    onAction: (ThumbDeckAction) -> Unit,
    onExpandToFullNav: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .wrapContentWidth()
            .glassChrome(RoundedCornerShape(32.dp))
            .padding(horizontal = 6.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        actions.forEach { action ->
            ThumbDeckActionButton(
                action = action,
                selected = action == selectedAction,
                resumeTitle = resumeTitle,
                onClick = { onAction(action) },
            )
        }
        IconButton(
            onClick = onExpandToFullNav,
            modifier = Modifier.size(48.dp),
        ) {
            Icon(
                imageVector = MaterialSymbols.Rounded.ExpandLess,
                contentDescription = stringResource(MR.strings.action_show_full_navigation),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ThumbDeckActionButton(
    action: ThumbDeckAction,
    selected: Boolean,
    resumeTitle: String?,
    onClick: () -> Unit,
) {
    val label = stringResource(
        when (action) {
            ThumbDeckAction.LIBRARY -> MR.strings.label_library
            ThumbDeckAction.SEARCH -> MR.strings.action_search
            ThumbDeckAction.RESUME -> MR.strings.action_resume
        },
    )
    val icon: ImageVector = when (action) {
        ThumbDeckAction.LIBRARY -> MaterialSymbols.Rounded.LocalLibrary
        ThumbDeckAction.SEARCH -> MaterialSymbols.Rounded.Search
        ThumbDeckAction.RESUME -> MaterialSymbols.RoundedFilled.PlayArrow
    }
    val isResume = action == ThumbDeckAction.RESUME
    val containerColor = when {
        isResume -> MaterialTheme.inkCurlAccent
        selected -> MaterialTheme.colorScheme.onSurface
        else -> MaterialTheme.colorScheme.surface.copy(alpha = 0f)
    }
    val contentColor = when {
        isResume -> MaterialTheme.colorScheme.onPrimary
        selected -> MaterialTheme.colorScheme.surface
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val description = if (isResume && resumeTitle != null) "$label: $resumeTitle" else label

    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(24.dp))
            .background(containerColor)
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .semantics { contentDescription = description },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = contentColor,
            modifier = Modifier.size(22.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = if (selected || isResume) FontWeight.SemiBold else FontWeight.Medium,
            ),
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * The small reveal zone left in the dock corner while the Thumb Deck is
 * auto-hidden by scrolling. Tapping it brings the deck back.
 */
@Composable
fun ThumbDeckRevealHandle(
    onReveal: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .wrapContentWidth()
            .glassChrome(RoundedCornerShape(16.dp))
            .clickable(role = Role.Button, onClick = onReveal)
            .padding(horizontal = 14.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = MaterialSymbols.Rounded.ExpandLess,
            contentDescription = stringResource(MR.strings.action_show_thumb_deck),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
    }
}
