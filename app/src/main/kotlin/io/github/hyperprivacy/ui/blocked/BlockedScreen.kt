package io.github.hyperprivacy.ui.blocked

import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import io.github.hyperprivacy.R
import io.github.hyperprivacy.status.HitRow
import io.github.hyperprivacy.ui.Dimens
import io.github.hyperprivacy.ui.HyperPrivacyTheme
import io.github.hyperprivacy.ui.UiState
import io.github.hyperprivacy.ui.components.AppIcons
import io.github.hyperprivacy.ui.components.BackButton
import io.github.hyperprivacy.ui.components.IconBadge
import io.github.hyperprivacy.ui.components.SectionHeader
import io.github.hyperprivacy.ui.components.SingleCard
import io.github.hyperprivacy.ui.components.countString
import io.github.hyperprivacy.ui.components.groupedItems
import io.github.hyperprivacy.ui.components.labelRes
import io.github.hyperprivacy.ui.components.listPadding
import io.github.hyperprivacy.ui.home.OptionSwitcher
import io.github.hyperprivacy.ui.sampleState
import java.util.Calendar
import java.util.Date
import java.util.Locale

private val VIEW_OPTIONS = listOf(BlockedView.RULE to R.string.blocked_by_rule, BlockedView.APP to R.string.view_by_app)

/**
 * What was blocked how often since the counts were last cleared: by rule (catalog categories, then
 * protected third-party apps) or by app. Long lists show their top entries with a "show all" row;
 * an app unfolds its own rules. Clearing restarts the counts and leaves rule health alone.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BlockedScreen(
    state: UiState,
    onOpenRule: (String) -> Unit,
    onClear: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    memory: BlockedMemory = rememberBlockedMemory(),
) {
    val stats = state.blocked
    val view = memory.view
    val expanded = memory.expanded
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.blocked_title)) },
                navigationIcon = { BackButton(onBack) },
                actions = {
                    if (!stats.isEmpty) {
                        TextButton(onClick = { confirmClear = true }) { Text(stringResource(R.string.blocked_clear)) }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
    ) { inner ->
        LazyColumn(Modifier.fillMaxSize(), state = memory.list, contentPadding = listPadding(inner)) {
            // Until the first state arrives there is nothing to show, and "nothing blocked" would flash.
            if (!state.loaded) return@LazyColumn
            item(key = "summary") { Summary(stats) }
            if (stats.isEmpty) {
                item(key = "empty") { Empty() }
                return@LazyColumn
            }
            item(key = "view") {
                OptionSwitcher(
                    options = VIEW_OPTIONS,
                    selected = view,
                    onSelect = { memory.view = it },
                    modifier = Modifier.padding(top = Dimens.Small),
                )
            }
            val lineActions = LineActions(
                openRule = onOpenRule,
                isOpenable = { state.rule(it) != null },
                toggle = memory::toggle,
            )
            when (view) {
                BlockedView.RULE -> stats.byRule.forEach { ruleSection(it, it.key in expanded, lineActions) }
                BlockedView.APP -> appList(stats.byApp, expanded, lineActions)
            }
        }
    }
    if (confirmClear) {
        ClearDialog(
            onConfirm = {
                confirmClear = false
                memory.collapse()
                onClear()
            },
            onDismiss = { confirmClear = false },
        )
    }
}

private fun LazyListScope.ruleSection(section: CountSection, expanded: Boolean, actions: LineActions) {
    item(key = "section/${section.key}") {
        SectionHeader(
            text = section.category?.let { stringResource(it.labelRes()) }
                ?: stringResource(R.string.blocked_third_party),
            trailing = { CountText(section.total) },
        )
    }
    val lines = shownRows(section.rows, SECTION_LIMIT, expanded).map<CountRow, Line> { Line.Rule(it, section.key) } +
        listOfNotNull(moreLine(section.key, section.rows.size, SECTION_LIMIT, expanded, apps = false))
    groupedItems(lines, key = { it.key }) { LineRow(it, actions) }
}

private fun LazyListScope.appList(apps: List<AppCount>, expanded: List<String>, actions: LineActions) {
    val allApps = APP_KEY_PREFIX in expanded
    val lines = ArrayList<Line>()
    shownRows(apps, APP_LIMIT, allApps).forEach { app ->
        val group = APP_KEY_PREFIX + app.packageName
        val open = group in expanded
        lines += Line.App(app, open)
        if (open) {
            val all = "$group/all" in expanded
            shownRows(app.rows, SECTION_LIMIT, all).forEach { lines += Line.Rule(it, group) }
            moreLine("$group/all", app.rows.size, SECTION_LIMIT, all, apps = false)?.let(lines::add)
        }
    }
    moreLine(APP_KEY_PREFIX, apps.size, APP_LIMIT, allApps, apps = true)?.let(lines::add)
    item(key = "apps-gap") { Spacer(Modifier.height(Dimens.GroupGap)) }
    groupedItems(lines, key = { it.key }) { LineRow(it, actions) }
}

private fun moreLine(group: String, size: Int, limit: Int, expanded: Boolean, apps: Boolean): Line? =
    if (size > limit) Line.More(group, size, expanded, apps) else null

/** The total, and since when it counts once the counts were cleared. */
@Composable
private fun Summary(stats: BlockedStats) {
    val colors = MaterialTheme.colorScheme
    val since = stats.clearedAt?.let { stringResource(R.string.blocked_since, shortDate(it)) }
    SingleCard {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = Dimens.TallRowMinHeight)
                .padding(horizontal = Dimens.Gutter, vertical = Dimens.RowVertical)
                .semantics(mergeDescendants = true) {},
            horizontalArrangement = Arrangement.spacedBy(Dimens.Gutter),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconBadge(AppIcons.Block, colors.secondaryContainer, colors.onSecondaryContainer)
            Column(Modifier.weight(1f)) {
                Text(countString(R.plurals.summary_blocked, stats.total), style = MaterialTheme.typography.titleMedium)
                if (since != null) {
                    Text(since, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
            }
        }
    }
}

/** A short localized date: month and day, with the year when it is not this year's. */
private fun shortDate(millis: Long): String {
    val locale = Locale.getDefault()
    val year = { at: Long -> Calendar.getInstance().apply { timeInMillis = at }.get(Calendar.YEAR) }
    val skeleton = if (year(millis) == year(System.currentTimeMillis())) "MMMd" else "yMMMd"
    return android.icu.text.SimpleDateFormat(DateFormat.getBestDateTimePattern(locale, skeleton), locale)
        .format(Date(millis))
}

@Composable
private fun Empty() {
    SingleCard(Modifier.padding(top = Dimens.GroupGap)) {
        Text(
            text = stringResource(R.string.blocked_empty),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Dimens.Gutter, vertical = Dimens.RowVertical + Dimens.Tiny),
        )
    }
}

@Composable
private fun ClearDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.blocked_clear_title)) },
        text = { Text(stringResource(R.string.blocked_clear_body)) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(stringResource(R.string.blocked_clear)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

@Preview(showBackground = true, heightDp = 800)
@Composable
private fun BlockedScreenPreview() {
    HyperPrivacyTheme {
        val state = sampleState()
        val rows = listOf(HitRow("com.example.reader", "tracker.suspect", 7))
        val stats = blockedStats(state.rules, rows, { "阅读" }, clearedAt = System.currentTimeMillis())
        BlockedScreen(state.copy(loaded = true, blocked = stats), {}, {}, {})
    }
}
