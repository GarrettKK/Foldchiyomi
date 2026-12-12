package eu.kanade.presentation.more.settings.screen

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.core.net.toUri
import com.hippo.unifile.UniFile
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.tachiyomi.data.sync.SyncManager
import eu.kanade.tachiyomi.data.sync.SyncPreferences
import eu.kanade.tachiyomi.util.system.toast
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.launch
import logcat.LogPriority
import mihon.app.di.appGraph
import tachiyomi.core.common.storage.displayablePath
import tachiyomi.core.common.util.system.logcat
import tachiyomi.i18n.*
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState

object SettingsSyncScreen : SearchableSettings {

    @ReadOnlyComposable
    @Composable
    override fun getTitleRes() = MR.strings.pref_category_sync

    @Composable
    override fun getPreferences(): List<Preference> {
        val context = LocalContext.current
        val syncPreferences = remember { context.appGraph.syncPreferences }
        val syncManager = remember { context.appGraph.syncManager }
        return listOf(getSyncGroup(syncPreferences, syncManager))
    }

    @Composable
    private fun getSyncGroup(
        syncPreferences: SyncPreferences,
        syncManager: SyncManager,
    ): Preference.PreferenceGroup {
        val items = syncControlItems(syncPreferences, syncManager) +
            Preference.PreferenceItem.InfoPreference(
                stringResource(MR.strings.pref_sync_info),
            )

        return Preference.PreferenceGroup(
            title = stringResource(MR.strings.pref_category_sync),
            preferenceItems = items,
        )
    }

    /**
     * The sync controls themselves — folder picker, durable status line,
     * Sync now, Turn off — shared between this screen and the Data and
     * storage screen (where they sit next to Create/Restore backup:
     * backup is the emergency snapshot, sync is the continuous merge, and
     * having both sets of controls in one place keeps the two from being
     * mistaken for each other).
     */
    @Composable
    internal fun syncControlItems(
        syncPreferences: SyncPreferences,
        syncManager: SyncManager,
    ): List<Preference.PreferenceItem<out Any, out Any>> {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // Same folder-picker pattern as the storage location in SettingsDataScreen:
    // OpenDocumentTree + a persistable read/write grant on the picked folder.
    val pickSyncFolder = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri != null) {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            try {
                context.contentResolver.takePersistableUriPermission(uri, flags)
            } catch (e: SecurityException) {
                logcat(LogPriority.ERROR, e)
                context.toast(MR.strings.file_picker_uri_permission_unsupported)
            }

            UniFile.fromUri(context, uri)?.let {
                syncPreferences.syncFolderUri.set(it.uri.toString())
                // A new folder means a new sync file: forget the old
                // folder's resolved file and the stale status line.
                syncPreferences.syncFileUri.set("")
                syncPreferences.lastSyncOutcome.set("")
                syncPreferences.lastSyncAt.set(0L)
                syncManager.onFolderChanged()
            }
        }
    }

    val folderUri by syncPreferences.syncFolderUri.collectAsState()
    val folderSubtitle = if (folderUri.isBlank()) {
        stringResource(MR.strings.no_location_set)
    } else {
        remember(folderUri) {
            UniFile.fromUri(context, folderUri.toUri())?.displayablePath
        } ?: stringResource(MR.strings.invalid_location, folderUri)
    }

    val items = mutableListOf<Preference.PreferenceItem<out Any, out Any>>(
        Preference.PreferenceItem.TextPreference(
            title = stringResource(MR.strings.pref_sync_choose_folder),
            subtitle = folderSubtitle,
            onClick = {
                try {
                    pickSyncFolder.launch(null)
                } catch (e: ActivityNotFoundException) {
                    context.toast(MR.strings.file_picker_error)
                }
            },
        ),
    )

    // Durable sync status: the picked folder alone used to read as
    // "sync is on" even when every write was failing. Show the last
    // pass's outcome so a broken sync is visible here, not just in logs.
    if (folderUri.isNotBlank()) {
        val lastOutcome by syncPreferences.lastSyncOutcome.collectAsState()
        val lastSyncAt by syncPreferences.lastSyncAt.collectAsState()
        if (lastOutcome.isNotBlank() && lastSyncAt > 0L) {
            val statusText = if (lastOutcome == SyncManager.Outcome.SUCCESS.name) {
                val formatted = remember(lastSyncAt) {
                    DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                        .format(Date(lastSyncAt))
                }
                stringResource(MR.strings.pref_sync_last_synced, formatted)
            } else {
                stringResource(MR.strings.pref_sync_last_failed)
            }
            items += Preference.PreferenceItem.InfoPreference(statusText)
        }

        items += Preference.PreferenceItem.TextPreference(
            title = stringResource(MR.strings.pref_sync_now),
            onClick = {
                // An explicit pass: it ignores the failure backoff, so this
                // is also how a recovered folder proves itself. The status
                // line above updates from the recorded outcome.
                scope.launch { syncManager.syncNow() }
            },
        )

        items += Preference.PreferenceItem.TextPreference(
            title = stringResource(MR.strings.pref_sync_turn_off),
            onClick = {
                // S1 shipped with no way to un-pick a folder; turning
                // sync off must always be one tap away.
                syncPreferences.syncFolderUri.set("")
                syncPreferences.syncFileUri.set("")
                syncPreferences.lastSyncOutcome.set("")
                syncPreferences.lastSyncAt.set(0L)
                syncManager.onFolderChanged()
            },
        )
    }

        return items
    }
}
