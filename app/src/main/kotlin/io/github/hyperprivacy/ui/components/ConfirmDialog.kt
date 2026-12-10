package io.github.hyperprivacy.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import io.github.hyperprivacy.R
import io.github.hyperprivacy.ui.Dimens

/** Material's dialog inset, so titles and bodies line up across the app's dialogs. */
internal val DialogPadding = 24.dp

/**
 * The app's dialog shell: Material's container, with the tighter vertical rhythm the stock
 * `AlertDialog` lacks (it adds a further 24dp above and below its buttons). Scrolls at large font
 * scales or in landscape, so the last content and the buttons stay reachable.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AppDialog(
    onDismissRequest: () -> Unit,
    properties: DialogProperties = DialogProperties(),
    content: @Composable ColumnScope.() -> Unit,
) {
    BasicAlertDialog(onDismissRequest = onDismissRequest, properties = properties) {
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            color = AlertDialogDefaults.containerColor,
            tonalElevation = AlertDialogDefaults.TonalElevation,
        ) {
            Column(
                Modifier.verticalScroll(rememberScrollState()).padding(top = DialogPadding, bottom = Dimens.Tiny),
                content = content,
            )
        }
    }
}

/**
 * A title, a body and end-aligned buttons (dismiss, then confirm). [dismissLabel] null leaves out the
 * dismiss button. [onDismiss] handles outside taps and back; [onDismissClick] is the dismiss button's
 * own action, which differs only when that button is a real choice rather than "cancel".
 */
@Composable
internal fun ConfirmDialog(
    title: String,
    body: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    dismissLabel: String? = stringResource(R.string.action_cancel),
    onDismissClick: () -> Unit = onDismiss,
    confirmEnabled: Boolean = true,
    properties: DialogProperties = DialogProperties(),
) {
    AppDialog(onDismissRequest = onDismiss, properties = properties) {
        Text(
            text = title,
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.padding(horizontal = DialogPadding).semantics { heading() },
        )
        Text(
            text = body,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = DialogPadding, end = DialogPadding, top = Dimens.Small),
        )
        Row(
            modifier = Modifier
                .align(Alignment.End)
                .padding(top = Dimens.Small, end = Dimens.Small + Dimens.Tiny),
            horizontalArrangement = Arrangement.spacedBy(Dimens.Small),
        ) {
            if (dismissLabel != null) {
                TextButton(onClick = onDismissClick) { Text(dismissLabel) }
            }
            TextButton(onClick = onConfirm, enabled = confirmEnabled) { Text(confirmLabel) }
        }
    }
}
