package eu.kanade.presentation.crash

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.crash.recovery.CrashRecoveryPolicy
import eu.kanade.tachiyomi.crash.recovery.ReaderSessionSnapshot
import tachiyomi.i18n.*
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

/**
 * Cold-start recovery sheet (Extension Track, Anchor 1): shown when the
 * previous reader session ended uncleanly within the last 10 minutes.
 *
 * Non-blocking — every path out (resume, safe resume, export, dismiss) is a
 * plain callback and the dialog never gates the library behind it. When the
 * crash-loop guard has tripped, Safe 2D Mode is the filled/highlighted
 * primary action instead of plain Resume.
 */
@Composable
fun CrashRecoverySheet(
    snapshot: ReaderSessionSnapshot,
    onResume: () -> Unit,
    onResumeSafeMode: () -> Unit,
    onExport: () -> Unit,
    onDismiss: () -> Unit,
) {
    val safeIsDefault = CrashRecoveryPolicy.defaultAction(snapshot) ==
        CrashRecoveryPolicy.RecoveryAction.RESUME_SAFE_2D

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(MR.strings.crash_recovery_title)) },
        text = {
            Column {
                Text(text = stringResource(MR.strings.crash_recovery_description))
                if (safeIsDefault) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = stringResource(MR.strings.crash_recovery_safe_hint),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Spacer(modifier = Modifier.height(16.dp))
                if (safeIsDefault) {
                    Button(onClick = onResumeSafeMode, modifier = Modifier.fillMaxWidth()) {
                        Text(text = stringResource(MR.strings.crash_recovery_resume_safe))
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedButton(onClick = onResume, modifier = Modifier.fillMaxWidth()) {
                        Text(text = stringResource(MR.strings.crash_recovery_resume))
                    }
                } else {
                    Button(onClick = onResume, modifier = Modifier.fillMaxWidth()) {
                        Text(text = stringResource(MR.strings.crash_recovery_resume))
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedButton(onClick = onResumeSafeMode, modifier = Modifier.fillMaxWidth()) {
                        Text(text = stringResource(MR.strings.crash_recovery_resume_safe))
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedButton(onClick = onExport, modifier = Modifier.fillMaxWidth()) {
                    Text(text = stringResource(MR.strings.crash_recovery_export))
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(MR.strings.crash_recovery_dismiss))
            }
        },
    )
}
