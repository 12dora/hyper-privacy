package io.github.hyperprivacy.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.hyperprivacy.R
import io.github.hyperprivacy.ui.components.ConfirmDialog
import kotlinx.coroutines.launch

@Composable
internal fun ExitAlertPrompt(shell: Shell) {
    val live = shell.model as? MainViewModel ?: return
    val resources = LocalResources.current
    val backoff = live.backoff
    val alert by backoff.alert.collectAsStateWithLifecycle()
    var pendingError by remember { mutableStateOf<String?>(null) }
    ShowOnScopeHost(shell, pendingError) { pendingError = null }
    val current = alert ?: return
    key(current.packageName, current.timestamp) {
        var submitting by remember { mutableStateOf(false) }
        ExitAlertDialog(
            alert = current,
            submitting = submitting,
            onPause = {
                if (submitting) return@ExitAlertDialog
                submitting = true
                shell.scope.launch {
                    if (!backoff.pause(current)) {
                        submitting = false
                        pendingError = resources.getString(R.string.exit_alert_pause_failed)
                    }
                }
            },
            onDismiss = { if (!submitting) backoff.dismiss(current) },
        )
    }
}

@Composable
internal fun ExitAlertDialog(alert: ExitAlert, submitting: Boolean, onPause: () -> Unit, onDismiss: () -> Unit) {
    val label = alert.label.trim()
    val target = if (label.isEmpty() || label == alert.packageName) {
        alert.packageName
    } else {
        "$label (${alert.packageName})"
    }
    ConfirmDialog(
        title = stringResource(R.string.exit_alert_title),
        body = stringResource(R.string.exit_alert_body, target),
        confirmLabel = stringResource(R.string.exit_alert_pause),
        onConfirm = { if (!submitting) onPause() },
        onDismiss = { if (!submitting) onDismiss() },
        dismissLabel = stringResource(R.string.exit_alert_ignore),
        confirmEnabled = !submitting,
        properties = DialogProperties(dismissOnBackPress = !submitting, dismissOnClickOutside = !submitting),
    )
}
