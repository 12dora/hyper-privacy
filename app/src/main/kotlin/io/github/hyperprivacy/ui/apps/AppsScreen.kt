package io.github.hyperprivacy.ui.apps

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.material3.TopAppBarState
import androidx.compose.material3.rememberTopAppBarState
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
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import io.github.hyperprivacy.R
import io.github.hyperprivacy.core.rule.Text
import io.github.hyperprivacy.core.tracker.TrackerCategory
import io.github.hyperprivacy.ui.Dimens
import io.github.hyperprivacy.ui.HyperPrivacyTheme
import io.github.hyperprivacy.ui.components.AppIcon
import io.github.hyperprivacy.ui.components.AppIcons
import io.github.hyperprivacy.ui.components.BackButton
import io.github.hyperprivacy.ui.components.IconBadge
import io.github.hyperprivacy.ui.components.NavRow
import io.github.hyperprivacy.ui.components.SearchField
import io.github.hyperprivacy.ui.components.SingleCard
import io.github.hyperprivacy.ui.components.TabTopBar
import io.github.hyperprivacy.ui.components.groupedItems
import io.github.hyperprivacy.ui.components.listPadding

/**
 * The Apps tab: user-installed apps outside the catalog: icon, name, one line on what the offline scan found,
 * and the protection switch. The list fills in while apps are checked; [onlyTrackers] narrows it to
 * apps with at least one detected SDK, and [search] to apps whose label or package matches.
 *
 * A long press selects an app and turns the title bar into the selection bar; [selection] holds the
 * picked packages. Protected apps that lack LSPosed scope without a request open are offered one
 * request for all of them above the list.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AppsScreen(
    state: AppsUi,
    canEdit: Boolean,
    onlyTrackers: Boolean,
    search: AppsSearch,
    actions: AppsActions,
    modifier: Modifier = Modifier,
    selection: Set<String> = emptySet(),
    listState: LazyListState = rememberLazyListState(),
    barState: TopAppBarState = rememberTopAppBarState(),
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(barState)
    val shown = remember(state.apps, onlyTrackers, search) {
        state.apps.filter { (!onlyTrackers || it.sdkCount > 0) && search.matches(it) }
    }
    val selectable = remember(shown, canEdit) { selectablePackages(shown, canEdit) }
    val selecting = selection.isNotEmpty()
    // Picked apps that a filter or search hides (or that can no longer be edited) leave the selection.
    LaunchedEffect(selectable, selection, state.loaded) {
        val stale = staleSelection(selection, selectable)
        if (state.loaded && stale.isNotEmpty()) actions.onSelect(stale, false)
    }
    val scopeNeeded = remember(state.apps) { scopeCandidates(state.apps) }
    Scaffold(
        modifier = modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            if (selecting) {
                SelectionBar(
                    state = state,
                    selection = selection,
                    allSelected = selection.containsAll(selectable),
                    scrollBehavior = scrollBehavior,
                    actions = actions,
                    selectable = selectable,
                )
            } else if (search.active) {
                AppsSearchBar(search.query, actions.onQueryChange) {
                    actions.onQueryChange("")
                    actions.onSearchChange(false)
                }
            } else {
                TabTopBar(stringResource(R.string.apps_title), scrollBehavior) {
                    IconButton(onClick = { actions.onSearchChange(true) }) {
                        Icon(Icons.Outlined.Search, contentDescription = stringResource(R.string.action_search))
                    }
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { inner ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().imePadding(),
            state = listState,
            contentPadding = listPadding(inner),
        ) {
            if (canEdit && scopeNeeded.isNotEmpty()) {
                item(key = "scope") { ScopeBanner(scopeNeeded.size) { actions.onRequestScope(scopeNeeded) } }
            }
            if (!search.active) {
                item(key = "intro") { Intro() }
                item(key = "defaults") { DefaultsEntry(actions.onOpenDefaults) }
            }
            item(key = "filter") { FilterRow(state, onlyTrackers, actions.onFilterChange) }
            when {
                !state.loaded -> item(key = "loading") { Loading() }

                shown.isEmpty() && !state.scanning -> item(key = "empty") {
                    val empty = when {
                        search.filtering -> R.string.apps_search_empty
                        onlyTrackers -> R.string.apps_empty_filtered
                        else -> R.string.apps_empty
                    }
                    EmptyText(stringResource(empty))
                }

                else -> groupedItems(shown, key = { "app/${it.packageName}" }) { app ->
                    UserAppRow(
                        app = app,
                        canEdit = canEdit,
                        selecting = selecting,
                        selected = app.packageName in selection,
                        onToggle = { actions.onToggle(app.packageName, it) },
                        onOpen = { actions.onOpen(app.packageName) },
                        onSelect = { actions.onSelect(listOf(app.packageName), it) },
                    )
                }
            }
        }
    }
}

/**
 * The title bar while apps are picked: close, the count, select all, and a menu with the two batch
 * switches (each only when it would change something).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SelectionBar(
    state: AppsUi,
    selection: Set<String>,
    allSelected: Boolean,
    scrollBehavior: TopAppBarScrollBehavior,
    actions: AppsActions,
    selectable: List<String>,
) {
    TabTopBar(
        title = stringResource(R.string.apps_selected, selection.size),
        scrollBehavior = scrollBehavior,
        navigationIcon = {
            IconButton(onClick = actions.onClearSelection) {
                Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.action_cancel))
            }
        },
    ) {
        TextButton(onClick = { if (allSelected) actions.onClearSelection() else actions.onSelect(selectable, true) }) {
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
private fun ScopeBanner(count: Int, onGrant: () -> Unit) {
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

/** The title bar while searching: back closes the search, the field filters by label or package. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppsSearchBar(query: String, onQueryChange: (String) -> Unit, onClose: () -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (query.isEmpty()) focus.requestFocus() }
    TopAppBar(
        navigationIcon = { BackButton(onClose) },
        title = { SearchField(query, onQueryChange, focus, R.string.apps_search_hint) },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
    )
}

@Composable
private fun Intro() {
    Text(
        text = stringResource(R.string.apps_intro),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = Dimens.Gutter, vertical = Dimens.Small),
    )
}

/**
 * The way to the default settings: one row at the top of the list, where the switches they feed
 * are, rather than an unlabeled icon in the title bar or a page deep in Settings.
 */
@Composable
private fun DefaultsEntry(onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    SingleCard(Modifier.padding(bottom = Dimens.Small)) {
        NavRow(
            title = stringResource(R.string.apps_defaults),
            summary = stringResource(R.string.apps_defaults_summary),
            onClick = onClick,
            leading = { IconBadge(AppIcons.Tune, colors.secondaryContainer, colors.onSecondaryContainer) },
        )
    }
}

@Composable
private fun FilterRow(state: AppsUi, onlyTrackers: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = Dimens.Small),
        horizontalArrangement = Arrangement.spacedBy(Dimens.Gutter),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FilterChip(
            selected = onlyTrackers,
            onClick = { onChange(!onlyTrackers) },
            label = { Text(stringResource(R.string.apps_filter_trackers)) },
            leadingIcon = if (onlyTrackers) {
                { Icon(Icons.Filled.Check, contentDescription = null, Modifier.size(FilterChipDefaults.IconSize)) }
            } else {
                null
            },
        )
        if (state.loaded && state.scanning) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(Dimens.Small),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(Modifier.size(Dimens.StatusIcon), strokeWidth = Dimens.RowGap)
                Text(
                    text = stringResource(R.string.apps_scanning, state.scanned, state.total),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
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
 * instead, and apps that cannot be switched (scan pending, no write access) cannot be selected.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun UserAppRow(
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
    val description = stringResource(
        if (selecting) R.string.apps_select_description else R.string.apps_protect_description,
        app.label,
    )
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
        AppIcon(app.packageName, Dimens.ListIcon)
        Column(Modifier.weight(1f)) {
            Text(app.label, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = summary,
                style = MaterialTheme.typography.bodySmall,
                color = tint.takeOrElse { MaterialTheme.colorScheme.onSurfaceVariant },
            )
        }
        if (selecting) {
            Checkbox(checked = selected, onCheckedChange = null, enabled = switchable)
        } else {
            Switch(
                checked = app.protected,
                onCheckedChange = onToggle,
                enabled = switchable,
                modifier = Modifier.semantics { contentDescription = description },
            )
        }
    }
}

@Composable
internal fun Loading() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = Dimens.Gutter * 2),
        horizontalArrangement = Arrangement.Center,
    ) {
        CircularProgressIndicator()
    }
}

@Composable
internal fun EmptyText(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = Dimens.Gutter * 2),
    )
}

internal fun sampleApps(): AppsUi {
    val sdk = SdkUi(
        id = "umeng-analytics",
        name = Text("友盟统计", "Umeng Analytics"),
        category = TrackerCategory.ANALYTICS,
        blockable = true,
        defaultBlock = true,
        blocked = true,
        hits = 12,
    )
    val rule = AppRuleUi("mediadrm.device-id", Text("隔离 DRM 设备号", "Isolate DRM device ID"), Text("", ""), true, 0)
    fun app(pkg: String, label: String, scan: ScanState, sdks: List<SdkUi>, protected: Boolean, scoped: Boolean) =
        UserAppUi(
            pkg, label, scan, sdks, listOf(rule), protected, scoped,
            requesting = false, hideApps = false, strict = false,
        )
    return AppsUi(
        loaded = true,
        apps = listOf(
            app("com.example.reader", "阅读", ScanState.DONE, listOf(sdk, sdk.copy(id = "x")), true, true),
            app("com.example.notes", "便签", ScanState.DONE, emptyList(), false, false),
            app("com.example.shop", "购物", ScanState.DONE, listOf(sdk), true, false),
            app("com.example.maps", "地图", ScanState.PENDING, emptyList(), false, false),
        ),
        scanned = 3,
        total = 4,
    )
}

@Preview(showBackground = true, heightDp = 640)
@Composable
private fun AppsScreenPreview() {
    HyperPrivacyTheme {
        AppsScreen(
            sampleApps(),
            canEdit = true,
            onlyTrackers = false,
            search = AppsSearch(),
            actions = AppsActions({}, {}, {}, { _, _ -> }, {}),
        )
    }
}
