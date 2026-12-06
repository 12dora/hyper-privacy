package io.github.hyperprivacy.ui.rootless

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.hyperprivacy.R
import io.github.hyperprivacy.core.rule.Catalog
import io.github.hyperprivacy.ui.Dimens
import io.github.hyperprivacy.ui.HyperPrivacyTheme
import io.github.hyperprivacy.ui.apps.Note
import io.github.hyperprivacy.ui.components.BackButton
import io.github.hyperprivacy.ui.components.GroupedSurface
import io.github.hyperprivacy.ui.components.SectionHeader
import io.github.hyperprivacy.ui.components.SwitchRow
import io.github.hyperprivacy.ui.components.TitleSummary
import io.github.hyperprivacy.ui.components.groupedItems
import io.github.hyperprivacy.ui.components.listPadding

private val ProgressHeight = 4.dp

/** Callbacks of the rootless page. */
internal class RootlessActions(
    val onBack: () -> Unit,
    val onOpenShizuku: () -> Unit,
    val onRequestPermission: () -> Unit,
    val onEnabledChange: (Boolean) -> Unit,
    val onRuleChange: (String, Boolean) -> Unit,
    val onRetry: () -> Unit,
)

/** Reads [model], and re-reads Shizuku and the firewall whenever the page comes back to the front. */
@Composable
internal fun RootlessScreen(model: RootlessModel, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val ui by model.state.collectAsStateWithLifecycle()
    // Runs on entering and on every resume, e.g. when returning from the Shizuku app.
    LifecycleResumeEffect(model) {
        model.refresh()
        onPauseOrDispose {}
    }
    // The module took over (or a restored page outlived it): nothing to set up here any more.
    LaunchedEffect(ui.settled, ui.available) { if (ui.settled && !ui.available) onBack() }
    val actions = remember(model, onBack) {
        RootlessActions(
            onBack = onBack,
            onOpenShizuku = model::openShizuku,
            onRequestPermission = model::requestPermission,
            onEnabledChange = model::setEnabled,
            onRuleChange = model::setRuleEnabled,
            onRetry = model::refresh,
        )
    }
    RootlessContent(ui, actions, modifier)
}

/**
 * Where Shizuku stands with its one next step, the master switch, then one switch per firewall rule.
 * While a change is being applied the bar shows progress and the switches rest; a failed apply is one
 * line under the master switch.
 */
@Composable
internal fun RootlessContent(ui: RootlessUi, actions: RootlessActions, modifier: Modifier = Modifier) {
    val rules = remember(ui.rules) { ui.rules.mapNotNull { item -> Catalog.byId(item.ruleId)?.let { item to it } } }
    Scaffold(modifier = modifier, topBar = { RootlessTopBar(ui.applying, actions.onBack) }) { inner ->
        LazyColumn(Modifier.fillMaxSize(), contentPadding = listPadding(inner)) {
            item(key = "shizuku") {
                GroupedSurface(index = 0, count = 2) {
                    ShizukuRow(ui.shizuku, actions.onOpenShizuku, actions.onRequestPermission)
                }
            }
            item(key = "enabled") {
                GroupedSurface(index = 1, count = 2) {
                    SwitchRow(
                        title = stringResource(R.string.rootless_enable),
                        checked = ui.enabled,
                        // Turning off always works; turning on needs a connected Shizuku.
                        enabled = !ui.applying && (ui.enabled || ui.shizuku == ShizukuState.READY),
                        onCheckedChange = actions.onEnabledChange,
                    )
                }
            }
            if (ui.failed) item(key = "failed") { FailedNote(retry = !ui.applying, onRetry = actions.onRetry) }
            if (ui.cleanupPending) item(key = "cleanup") { CleanupNote() }
            item(key = "rules-title") { SectionHeader(stringResource(R.string.rootless_rules)) }
            groupedItems(rules, key = { it.first.ruleId }) { (item, rule) ->
                RuleSwitchRow(item, rule, idle = !ui.applying, onChange = actions.onRuleChange)
            }
            item(key = "note") { Note(R.string.rootless_note) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RootlessTopBar(applying: Boolean, onBack: () -> Unit) {
    Column {
        TopAppBar(
            title = { Text(stringResource(R.string.rootless_title), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = { BackButton(onBack) },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
        )
        // Always reserved, so the list does not jump when an apply starts.
        Box(Modifier.fillMaxWidth().height(ProgressHeight)) {
            if (applying) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
}

/** The state of Shizuku and, unless it is ready, the step that moves it on. */
@Composable
private fun ShizukuRow(state: ShizukuState, onOpen: () -> Unit, onGrant: () -> Unit) {
    val action = state.actionRes()
    val click = if (action == null) {
        Modifier.semantics(mergeDescendants = true) {}
    } else {
        Modifier.clickable(
            role = Role.Button,
            onClickLabel = stringResource(action),
            onClick = if (state == ShizukuState.NO_PERMISSION) onGrant else onOpen,
        )
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = Dimens.RowMinHeight)
            .then(click)
            .padding(horizontal = Dimens.Gutter, vertical = Dimens.RowVertical),
        horizontalArrangement = Arrangement.spacedBy(Dimens.Gutter),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TitleSummary(stringResource(R.string.rootless_shizuku), stringResource(state.summaryRes()), Modifier.weight(1f))
        if (action != null) {
            Text(
                text = stringResource(action),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

/** The one error line, with a way to try again once nothing is being applied. */
@Composable
private fun FailedNote(retry: Boolean, onRetry: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = Dimens.Gutter, end = Dimens.Small),
        horizontalArrangement = Arrangement.spacedBy(Dimens.Small),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.rootless_failed),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.weight(1f).padding(vertical = Dimens.Small),
        )
        if (retry) TextButton(onClick = onRetry) { Text(stringResource(R.string.rootless_retry)) }
    }
}

@Composable
private fun CleanupNote() {
    Text(
        text = stringResource(R.string.rootless_cleanup),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.tertiary,
        modifier = Modifier.padding(horizontal = Dimens.Gutter, vertical = Dimens.Small),
    )
}

@StringRes
private fun ShizukuState.summaryRes(): Int = when (this) {
    ShizukuState.NOT_INSTALLED -> R.string.rootless_shizuku_missing
    ShizukuState.NOT_RUNNING -> R.string.rootless_shizuku_stopped
    ShizukuState.NO_PERMISSION -> R.string.rootless_shizuku_denied
    ShizukuState.READY -> R.string.rootless_shizuku_ready
}

/** The label of the step offered in this state, `null` when nothing is left to do. */
@StringRes
private fun ShizukuState.actionRes(): Int? = when (this) {
    ShizukuState.NOT_INSTALLED -> R.string.rootless_action_install
    ShizukuState.NOT_RUNNING -> R.string.rootless_action_start
    ShizukuState.NO_PERMISSION -> R.string.rootless_action_grant
    ShizukuState.READY -> null
}

@Preview(showBackground = true, heightDp = 800)
@Composable
private fun RootlessScreenPreview() {
    HyperPrivacyTheme {
        RootlessContent(sampleRootless().copy(failed = true, cleanupPending = true), previewActions)
    }
}

@Preview(showBackground = true, heightDp = 800)
@Composable
private fun RootlessScreenSetupPreview() {
    HyperPrivacyTheme {
        RootlessContent(sampleRootless().copy(shizuku = ShizukuState.NOT_RUNNING, enabled = false), previewActions)
    }
}

private val previewActions = RootlessActions({}, {}, {}, {}, { _, _ -> }, {})
