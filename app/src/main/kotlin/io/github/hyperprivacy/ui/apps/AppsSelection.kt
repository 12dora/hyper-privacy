package io.github.hyperprivacy.ui.apps

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import io.github.hyperprivacy.R
import io.github.hyperprivacy.ui.Dimens
import io.github.hyperprivacy.ui.components.AppIcon
import io.github.hyperprivacy.ui.components.BackButton
import io.github.hyperprivacy.ui.components.SearchField
import io.github.hyperprivacy.ui.components.SingleCard
import io.github.hyperprivacy.ui.components.TabTopBar

/**
 * The title bar while apps are picked: close, the count, select all, and a menu with the two batch
 * switches (each only when it would change something).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SelectionBar(
    state: AppsUi,
    selection: Set<String>,
    allSelected: Boolean,
    scrollBehavior: TopAppBarScrollBehavior,
    actions: AppsActions,
    selectable: List<String>,
) {
    TabTopBar(
        title = pluralStringResource(R.plurals.apps_selected, selection.size, selection.size),
        scrollBehavior = scrollBehavior,
        navigationIcon = {
            IconButton(onClick = actions.onClearSelection) {
                Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.action_cancel))
            }
        },
    ) {
        TextButton(
            onClick = { if (allSelected) actions.onClearSelection() else actions.onSelect(selectable, true) },
            enabled = selectable.isNotEmpty(),
        ) {
            Text(stringResource(if (allSelected) R.string.apps_select_none else R.string.apps_select_all))
        }
        var open by remember { mutableStateOf(false) }
        Box {
            IconButton(onClick = { open = true }) {
                Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.action_more))
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                listOf(true to R.string.apps_protect_on, false to R.string.apps_protect_off).forEach { (on, label) ->
                    DropdownMenuItem(
                        text = { Text(stringResource(label)) },
                        enabled = state.batchTargets(selection, on).isNotEmpty(),
                        onClick = {
                            open = false
                            actions.onProtectSelected(selection.toList(), on)
                        },
                    )
                }
            }
        }
    }
}

/** One compact row above the list: protected apps still without LSPosed scope, and the one request for all. */
@Composable
internal fun ScopeBanner(count: Int, onGrant: () -> Unit) {
    SingleCard(Modifier.padding(bottom = Dimens.Small)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = Dimens.RowMinHeight)
                .padding(start = Dimens.Gutter, end = Dimens.Small),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = pluralStringResource(R.plurals.apps_scope_needed_count, count, count),
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onGrant) { Text(stringResource(R.string.apps_scope_grant)) }
        }
    }
}

/** The one-time hint above the list that a long press selects: one compact row with a close button. */
@Composable
internal fun SelectHint(onDismiss: () -> Unit) {
    SingleCard(Modifier.padding(bottom = Dimens.Small)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = Dimens.RowMinHeight)
                .padding(start = Dimens.Gutter, end = Dimens.Small),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.apps_select_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onDismiss) {
                Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.action_dismiss))
            }
        }
    }
}

/** The title bar while searching: back closes the search, the field filters by label or package. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AppsSearchBar(query: String, onQueryChange: (String) -> Unit, onClose: () -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (query.isEmpty()) focus.requestFocus() }
    TopAppBar(
        navigationIcon = { BackButton(onClose) },
        title = { SearchField(query, onQueryChange, focus, R.string.apps_search_hint) },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
    )
}

/** The one secondary line of an app row; [Color.Unspecified] keeps the default tint. */
@Composable
internal fun appSummary(app: UserAppUi): Pair<String, Color> {
    val separator = stringResource(R.string.common_separator)
    val found = when (app.scan) {
        ScanState.PENDING -> stringResource(R.string.apps_scan_pending)

        ScanState.FAILED -> stringResource(R.string.apps_scan_failed)

        ScanState.DONE -> if (app.sdkCount > 0) {
            pluralStringResource(R.plurals.apps_sdk_count, app.sdkCount, app.sdkCount)
        } else {
            stringResource(R.string.apps_no_sdk)
        }
    }
    return when {
        // Waiting for the answer to an open request, or for the user to ask (denied, expired).
        app.awaitingScope -> stringResource(
            if (app.requesting) R.string.apps_awaiting_scope else R.string.apps_scope_needed,
        ) to MaterialTheme.colorScheme.tertiary

        app.protected -> stringResource(R.string.apps_protected) + separator + found to Color.Unspecified

        else -> found to Color.Unspecified
    }
}

/**
 * One app. Tapping opens it, a long press selects it; while [selecting] the row is a checkbox row
 * instead: the checkbox leads, a tap toggles the selection, and the protection switch stays as a
 * display-only status (so protected apps do not read as unchecked). Apps that cannot be switched
 * (scan pending, no write access) cannot be selected.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun UserAppRow(
    app: UserAppUi,
    canEdit: Boolean,
    selecting: Boolean,
    selected: Boolean,
    onToggle: (Boolean) -> Unit,
    onOpen: () -> Unit,
    onSelect: (Boolean) -> Unit,
) {
    val (summary, tint) = appSummary(app)
    val switchable = app.selectable(canEdit)
    val haptics = LocalHapticFeedback.current
    val behavior = if (selecting) {
        Modifier.toggleable(value = selected, enabled = switchable, role = Role.Checkbox, onValueChange = onSelect)
    } else {
        Modifier.combinedClickable(
            role = Role.Button,
            onLongClick = if (switchable) {
                {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    onSelect(true)
                }
            } else {
                null
            },
            onClick = onOpen,
        )
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = Dimens.TallRowMinHeight)
            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
            .then(behavior)
            .padding(horizontal = Dimens.Gutter, vertical = Dimens.RowVertical),
        horizontalArrangement = Arrangement.spacedBy(Dimens.Gutter),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selecting) Checkbox(checked = selected, onCheckedChange = null, enabled = switchable)
        AppIcon(app.packageName, Dimens.ListIcon)
        Column(Modifier.weight(1f)) {
            Text(app.label, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = summary,
                style = MaterialTheme.typography.bodySmall,
                color = tint.takeOrElse { MaterialTheme.colorScheme.onSurfaceVariant },
            )
        }
        val description = stringResource(R.string.apps_protect_description, app.label)
        Switch(
            checked = app.protected,
            // While selecting it is status only: no taps or focus of its own (the row's toggleable takes
            // them), and nothing merged into the row, whose summary already says "Protected". Its colors
            // stay normal: a disabled switch is too faint to read on a selected row.
            onCheckedChange = if (selecting) null else onToggle,
            enabled = switchable,
            modifier = if (selecting) {
                Modifier.clearAndSetSemantics {}
            } else {
                Modifier.semantics { contentDescription = description }
            },
        )
    }
}
