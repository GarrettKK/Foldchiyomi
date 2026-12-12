package eu.kanade.presentation.more.settings.screen

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.fragment.app.FragmentActivity
import eu.kanade.tachiyomi.util.system.AuthenticatorUtil.authenticate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.domain.family.FamilyModePreferences
import tachiyomi.i18n.*
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource as composeStringResource

/**
 * Parent authorization for Family Mode changes (turning the mode off,
 * editing approvals/blocks, changing the PIN).
 *
 * If a parent PIN is set, authorization is PIN entry (see
 * [ParentPinPromptDialog]). Otherwise it falls back to device biometrics /
 * credential via [AuthenticatorUtil.authenticate], which returns true on
 * devices with no authentication support — in that state there is nothing
 * to check against, and the settings screen nudges the parent to set a PIN.
 */
class ParentAuthorizer(
    private val preferences: FamilyModePreferences,
    private val context: Context,
    private val scope: CoroutineScope,
) {
    /** Non-null while a PIN prompt for this action is on screen. */
    var pinPromptAction by mutableStateOf<(() -> Unit)?>(null)
        private set

    fun authorize(action: () -> Unit) {
        if (preferences.hasParentPin()) {
            pinPromptAction = action
        } else {
            scope.launch {
                val activity = context as? FragmentActivity
                val allowed = activity == null ||
                    activity.authenticate(title = context.stringResource(MR.strings.family_mode_auth_title))
                if (allowed) action()
            }
        }
    }

    fun dismissPinPrompt() {
        pinPromptAction = null
    }

    fun completePinPrompt() {
        val action = pinPromptAction
        pinPromptAction = null
        action?.invoke()
    }
}

@Composable
fun rememberParentAuthorizer(preferences: FamilyModePreferences): ParentAuthorizer {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    return remember(preferences, context) { ParentAuthorizer(preferences, context, scope) }
}

/** Renders the PIN prompt while [ParentAuthorizer.pinPromptAction] is set. */
@Composable
fun ParentPinPromptDialog(
    authorizer: ParentAuthorizer,
    preferences: FamilyModePreferences,
) {
    if (authorizer.pinPromptAction == null) return

    var pin by remember { mutableStateOf("") }
    var showError by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = authorizer::dismissPinPrompt,
        title = { Text(text = composeStringResource(MR.strings.family_mode_pin_enter_title)) },
        text = {
            Column {
                OutlinedTextField(
                    value = pin,
                    onValueChange = {
                        pin = it.filter { c -> c.isDigit() }.take(MAX_PIN_LENGTH)
                        showError = false
                    },
                    singleLine = true,
                    isError = showError,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                )
                if (showError) {
                    Text(
                        text = composeStringResource(MR.strings.family_mode_pin_wrong),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (preferences.verifyParentPin(pin)) {
                        authorizer.completePinPrompt()
                    } else {
                        showError = true
                    }
                },
            ) {
                Text(text = composeStringResource(MR.strings.action_ok))
            }
        },
        dismissButton = {
            TextButton(onClick = authorizer::dismissPinPrompt) {
                Text(text = composeStringResource(MR.strings.action_cancel))
            }
        },
    )
}

/** Set-a-new-PIN dialog (enter + confirm). Used for first set and change. */
@Composable
fun ParentPinSetDialog(
    preferences: FamilyModePreferences,
    onDismiss: () -> Unit,
    onDone: () -> Unit,
) {
    var pin by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var showMismatch by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = composeStringResource(MR.strings.family_mode_pin_set_title)) },
        text = {
            Column {
                OutlinedTextField(
                    value = pin,
                    onValueChange = {
                        pin = it.filter { c -> c.isDigit() }.take(MAX_PIN_LENGTH)
                        showMismatch = false
                    },
                    singleLine = true,
                    label = { Text(text = composeStringResource(MR.strings.family_mode_pin_set_title)) },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                )
                OutlinedTextField(
                    value = confirm,
                    onValueChange = {
                        confirm = it.filter { c -> c.isDigit() }.take(MAX_PIN_LENGTH)
                        showMismatch = false
                    },
                    singleLine = true,
                    isError = showMismatch,
                    label = { Text(text = composeStringResource(MR.strings.family_mode_pin_confirm_title)) },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                )
                if (showMismatch) {
                    Text(
                        text = composeStringResource(MR.strings.family_mode_pin_mismatch),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = pin.length >= MIN_PIN_LENGTH,
                onClick = {
                    if (pin == confirm) {
                        preferences.setParentPin(pin)
                        onDone()
                    } else {
                        showMismatch = true
                    }
                },
            ) {
                Text(text = composeStringResource(MR.strings.action_ok))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = composeStringResource(MR.strings.action_cancel))
            }
        },
    )
}

private const val MIN_PIN_LENGTH = 4
private const val MAX_PIN_LENGTH = 8
