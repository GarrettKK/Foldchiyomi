package eu.kanade.tachiyomi.ui.profile

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import dev.icerock.moko.resources.StringResource
import dev.zacsweers.metrox.viewmodel.metroViewModel
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.theme.paperBackground
import eu.kanade.presentation.util.Screen
import eu.kanade.presentation.util.toDurationString
import eu.kanade.tachiyomi.data.profile.ReaderAvatar
import eu.kanade.tachiyomi.data.profile.ReaderProfile
import eu.kanade.tachiyomi.data.profile.ReaderProfileStats
import tachiyomi.i18n.*
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import java.text.NumberFormat
import kotlin.time.Duration.Companion.milliseconds

internal class ReaderProfileScreen : Screen() {
    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val model = metroViewModel<ReaderProfileViewModel>()
        val state by model.state.collectAsStateWithLifecycle()
        var editing by rememberSaveable { mutableStateOf(false) }

        Scaffold(
            containerColor = MaterialTheme.paperBackground,
            topBar = { scrollBehavior ->
                AppBar(
                    title = stringResource(MR.strings.reader_profile_title),
                    navigateUp = navigator::pop,
                    scrollBehavior = scrollBehavior,
                )
            },
        ) { padding ->
            Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                LazyColumn(
                    modifier = Modifier.widthIn(max = 580.dp).fillMaxWidth().padding(horizontal = 16.dp),
                    contentPadding = padding,
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    item {
                        ProfileCard(modifier = Modifier.padding(top = 12.dp)) {
                            val profile = state.profile
                            if (profile != null) {
                                val avatarName = stringResource(profile.avatar.label())
                                ProfileAvatar(
                                    profile.avatar,
                                    Modifier.size(68.dp).semantics { contentDescription = avatarName },
                                )
                                Text(
                                    text = profile.displayName.ifBlank {
                                        stringResource(MR.strings.reader_profile_default_name)
                                    },
                                    style = MaterialTheme.typography.headlineMedium.copy(fontFamily = FontFamily.Serif),
                                )
                                TextButton(onClick = { editing = true }) {
                                    Text(stringResource(MR.strings.action_edit))
                                }
                            } else {
                                Text(
                                    stringResource(
                                        if (state.loadFailed) {
                                            MR.strings.reader_profile_load_failed
                                        } else {
                                            MR.strings.loading
                                        },
                                    ),
                                )
                            }
                        }
                    }
                    item { ProfileStats(state.stats) }
                    item {
                        ProfileCard(modifier = Modifier.padding(bottom = 16.dp)) {
                            Text(
                                stringResource(MR.strings.reader_profile_badges),
                                style = MaterialTheme.typography.titleLarge.copy(fontFamily = FontFamily.Serif),
                            )
                            if (state.badges.isEmpty()) {
                                Text(stringResource(MR.strings.reader_profile_no_badges))
                            }
                        }
                    }
                }
            }
        }

        val profile = state.profile
        if (editing && profile != null) {
            EditProfile(
                profile = profile,
                saving = state.saving,
                saveFailed = state.saveFailed,
                onDismiss = {
                    model.clearSaveError()
                    editing = false
                },
                onSave = { model.save(it) { editing = false } },
            )
        }
    }
}

@Composable
private fun ProfileStats(stats: ReaderProfileStats?) {
    val context = LocalContext.current
    val unknown = stringResource(MR.strings.unknown)
    val duration = stats?.recordedReadMillis?.milliseconds?.toDurationString(
        context,
        fallback = stringResource(MR.strings.reader_profile_under_second),
    )
    val chapterCount = stats?.libraryChaptersRead?.let { NumberFormat.getIntegerInstance().format(it) }
    ProfileCard {
        Text(
            stringResource(MR.strings.label_stats),
            style = MaterialTheme.typography.titleLarge.copy(fontFamily = FontFamily.Serif),
        )
        if (stats == null) {
            Text(stringResource(MR.strings.loading))
        } else {
            Stat(MR.strings.reader_profile_chapters, chapterCount ?: unknown)
            Stat(MR.strings.reader_profile_time, duration ?: unknown)
            Stat(MR.strings.reader_profile_genres, stats.favoriteGenres.joinToString().ifEmpty { unknown })
            Stat(MR.strings.reader_profile_authors, stats.favoriteAuthors.joinToString().ifEmpty { unknown })
            Text(
                stringResource(MR.strings.reader_profile_favorites_basis),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun Stat(label: StringResource, value: String) {
    Column {
        Text(stringResource(label), style = MaterialTheme.typography.labelLarge)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun ProfileCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            content = content,
        )
    }
}

@Composable
private fun EditProfile(
    profile: ReaderProfile,
    saving: Boolean,
    saveFailed: Boolean,
    onDismiss: () -> Unit,
    onSave: (ReaderProfile) -> Unit,
) {
    var displayName by rememberSaveable { mutableStateOf(profile.displayName) }
    var avatar by rememberSaveable { mutableStateOf(profile.avatar) }
    val nameTooLong = !ReaderProfile.isNameValid(displayName)
    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text(stringResource(MR.strings.reader_profile_edit)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = displayName,
                    onValueChange = { displayName = it },
                    enabled = !saving,
                    singleLine = true,
                    label = { Text(stringResource(MR.strings.reader_profile_display_name)) },
                    isError = nameTooLong,
                    supportingText = if (nameTooLong) {
                        { Text(stringResource(MR.strings.reader_profile_name_limit, ReaderProfile.MAX_NAME_LENGTH)) }
                    } else {
                        null
                    },
                )
                Text(stringResource(MR.strings.reader_profile_avatar), style = MaterialTheme.typography.titleSmall)
                Column(Modifier.selectableGroup()) {
                    for (preset in ReaderAvatar.entries) {
                        Row(
                            modifier = Modifier.fillMaxWidth().selectable(
                                selected = preset == avatar,
                                enabled = !saving,
                                role = Role.RadioButton,
                                onClick = { avatar = preset },
                            ).padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            RadioButton(selected = preset == avatar, enabled = !saving, onClick = null)
                            ProfileAvatar(preset, Modifier.size(36.dp))
                            Text(stringResource(preset.label()))
                        }
                    }
                }
                if (saveFailed) {
                    Text(stringResource(MR.strings.reader_profile_save_failed), color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(ReaderProfile(displayName, avatar)) },
                enabled = !saving && !nameTooLong,
            ) {
                Text(stringResource(MR.strings.action_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !saving) {
                Text(stringResource(MR.strings.action_cancel))
            }
        },
    )
}

private fun ReaderAvatar.label(): StringResource = when (this) {
    ReaderAvatar.Book -> MR.strings.reader_profile_avatar_book
    ReaderAvatar.Moon -> MR.strings.reader_profile_avatar_moon
    ReaderAvatar.Lantern -> MR.strings.reader_profile_avatar_lantern
    ReaderAvatar.Mountain -> MR.strings.reader_profile_avatar_mountain
}

/** Original bundled ink illustrations drawn on a 48-unit artboard. */
@Composable
private fun ProfileAvatar(avatar: ReaderAvatar, modifier: Modifier) {
    val ink = MaterialTheme.colorScheme.onPrimaryContainer
    val paper = MaterialTheme.colorScheme.primaryContainer
    Canvas(modifier) {
        scale(size.width / 48, size.height / 48, pivot = Offset.Zero) {
            drawCircle(paper, radius = 24f, center = Offset(24f, 24f))
            when (avatar) {
                ReaderAvatar.Book -> {
                    val pages = bookPath()
                    drawPath(pages, ink)
                    drawLine(paper, Offset(24f, 17f), Offset(24f, 34f), 1.5f, StrokeCap.Round)
                }
                ReaderAvatar.Moon -> {
                    drawCircle(ink, 11f, Offset(22f, 25f))
                    drawCircle(paper, 10f, Offset(28f, 20f))
                    drawCircle(ink, 2f, Offset(34f, 13f))
                    drawCircle(ink, 1.2f, Offset(37f, 23f))
                }
                ReaderAvatar.Lantern -> {
                    drawRoundRect(ink, topLeft = Offset(16f, 15f), size = Size(16f, 19f))
                    drawLine(ink, Offset(24f, 10f), Offset(24f, 15f), 2f, StrokeCap.Round)
                    drawLine(ink, Offset(24f, 34f), Offset(24f, 39f), 2f, StrokeCap.Round)
                    drawLine(paper, Offset(24f, 19f), Offset(24f, 30f), 2f, StrokeCap.Round)
                }
                ReaderAvatar.Mountain -> {
                    val peaks = Path().apply {
                        moveTo(8f, 34f)
                        lineTo(20f, 14f)
                        lineTo(27f, 25f)
                        lineTo(32f, 19f)
                        lineTo(40f, 34f)
                        close()
                    }
                    drawPath(peaks, ink)
                    drawCircle(ink, 2f, Offset(32f, 12f))
                }
            }
        }
    }
}

private fun bookPath() = Path().apply {
    moveTo(11f, 15f)
    quadraticTo(18f, 13f, 24f, 17f)
    quadraticTo(30f, 13f, 37f, 15f)
    lineTo(37f, 32f)
    quadraticTo(30f, 30f, 24f, 34f)
    quadraticTo(18f, 30f, 11f, 32f)
    close()
}
