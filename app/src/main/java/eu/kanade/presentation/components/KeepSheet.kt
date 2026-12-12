package eu.kanade.presentation.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.util.isTabletUi
import tachiyomi.domain.library.service.KeepBehavior
import tachiyomi.i18n.*
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.AdaptiveSheet
import tachiyomi.presentation.core.i18n.stringResource

/**
 * The one-time Keep sheet. Shown the first time a title is kept (and no remembered
 * default exists yet): it asks, in plain words, what "Keep" should do — just track the
 * title, also download the next chapters, or download everything unread — with
 * "don't ask again" pre-ticked. After a default exists, Keep is a single tap and this
 * sheet never appears again unless a title has no applicable behaviour.
 */
@Composable
fun KeepSheet(
    title: String,
    onDismissRequest: () -> Unit,
    onConfirm: (behavior: KeepBehavior, rememberDefault: Boolean) -> Unit,
) {
    AdaptiveSheet(
        isTabletUi = isTabletUi(),
        enableImplicitDismiss = true,
        onDismissRequest = onDismissRequest,
    ) {
        var selected by remember { mutableStateOf(KeepBehavior.DOWNLOAD_NEXT) }
        var remember by remember { mutableStateOf(true) }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = stringResource(MR.strings.keep_sheet_title, title),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(bottom = 8.dp),
            )

            KeepOptionRow(
                selected = selected == KeepBehavior.JUST_KEEP,
                onClick = { selected = KeepBehavior.JUST_KEEP },
                label = stringResource(MR.strings.keep_option_just),
                description = stringResource(MR.strings.keep_option_just_desc),
            )
            KeepOptionRow(
                selected = selected == KeepBehavior.DOWNLOAD_NEXT,
                onClick = { selected = KeepBehavior.DOWNLOAD_NEXT },
                label = stringResource(MR.strings.keep_option_next),
                description = stringResource(MR.strings.keep_option_next_desc),
            )
            KeepOptionRow(
                selected = selected == KeepBehavior.DOWNLOAD_ALL,
                onClick = { selected = KeepBehavior.DOWNLOAD_ALL },
                label = stringResource(MR.strings.keep_option_all),
                description = stringResource(MR.strings.keep_option_all_desc),
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { remember = !remember }
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(
                    checked = remember,
                    onCheckedChange = { remember = it },
                )
                Text(
                    text = stringResource(MR.strings.keep_sheet_remember),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(start = 8.dp),
                )
            }

            Button(
                onClick = { onConfirm(selected, remember) },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
            ) {
                Text(text = stringResource(MR.strings.action_keep))
            }
        }
    }
}

@Composable
private fun KeepOptionRow(
    selected: Boolean,
    onClick: () -> Unit,
    label: String,
    description: String,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(
            selected = selected,
            onClick = onClick,
        )
        Column(modifier = Modifier.padding(start = 8.dp)) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** The in-words statement of what Keep does for a kept title, shown in its meta line. */
@Composable
fun keepBehaviorMetaText(behavior: KeepBehavior): String {
    return stringResource(
        when (behavior) {
            KeepBehavior.JUST_KEEP -> MR.strings.keep_meta_just
            KeepBehavior.DOWNLOAD_NEXT -> MR.strings.keep_meta_next
            KeepBehavior.DOWNLOAD_ALL -> MR.strings.keep_meta_all
        },
    )
}
