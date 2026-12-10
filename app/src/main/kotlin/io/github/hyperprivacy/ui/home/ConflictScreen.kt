package io.github.hyperprivacy.ui.home

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import io.github.hyperprivacy.R
import io.github.hyperprivacy.core.conflict.ConflictFix
import io.github.hyperprivacy.core.conflict.DeclaredScope
import io.github.hyperprivacy.core.conflict.OurSide
import io.github.hyperprivacy.core.conflict.OverlapArea
import io.github.hyperprivacy.core.conflict.OverlapTargets
import io.github.hyperprivacy.core.conflict.SwitchOff
import io.github.hyperprivacy.core.rule.Category
import io.github.hyperprivacy.ui.ConflictModule
import io.github.hyperprivacy.ui.ConflictUi
import io.github.hyperprivacy.ui.Dimens
import io.github.hyperprivacy.ui.HyperPrivacyTheme
import io.github.hyperprivacy.ui.apps.EmptyText
import io.github.hyperprivacy.ui.apps.Note
import io.github.hyperprivacy.ui.components.BackButton
import io.github.hyperprivacy.ui.components.MonoText
import io.github.hyperprivacy.ui.components.groupedItems
import io.github.hyperprivacy.ui.components.listPadding

/** What overlapping in [this] means, and the usual way out; data, so every area reads the same. */
private class AreaCopy(@StringRes val symptom: Int, @StringRes val fix: Int)

private fun OverlapArea.copy(): AreaCopy = when (this) {
    OverlapArea.APP_LIST -> AreaCopy(R.string.conflict_applist_body, R.string.conflict_fix_applist_body)
    OverlapArea.ADS -> AreaCopy(R.string.conflict_ads_body, R.string.conflict_fix_rules_body)
    OverlapArea.PRIVACY -> AreaCopy(R.string.conflict_privacy_body, R.string.conflict_fix_rules_body)
    OverlapArea.DEVICE_ID -> AreaCopy(R.string.conflict_device_body, R.string.conflict_fix_rules_body)
}

/**
 * What the detail page shows: every overlapping module ([overlaps], dismissed ones included), what
 * this module does ([ours], to intersect with each module's declared scope), app labels by package,
 * and the categories that have rules on this device.
 */
internal class ConflictDetails(
    val overlaps: ConflictUi?,
    val canEdit: Boolean,
    val ruleCategories: Set<Category>,
    val ours: OurSide = OurSide(emptyList(), emptyMap()),
    val labels: Map<String, String> = emptyMap(),
    /** Some overlap was dismissed from Overview; the page offers to show it there again. */
    val dismissed: Boolean = false,
    /** The installed apps are listed; until then app-level targets are not shown (they would read "none"). */
    val appsLoaded: Boolean = true,
)

/**
 * The overlap hint in full: for each module found on this device, its own label and package, then
 * one row per area it overlaps in with the likely symptom, a suggestion and the way to the matching
 * switches of this module. Where the module declares its scope, the row also lists the apps both
 * act on and exactly which rules or options of this module are on there. Under each module, one
 * tap turns off everything of this module that conflicts with it ([ConflictFix]); other modules
 * are never changed. Without data the page says so instead of showing anything partial.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ConflictScreen(
    details: ConflictDetails,
    actions: ConflictActions,
    modifier: Modifier = Modifier,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
) {
    val modules = details.overlaps?.modules.orEmpty()
    // Offered only once everything it depends on is read: an unread scope or app list would miscount.
    val fixes: Map<String, List<SwitchOff>> = remember(modules, details.ours, details.canEdit, details.appsLoaded) {
        if (!details.canEdit || !details.appsLoaded) {
            emptyMap()
        } else {
            modules.filter { it.scopeLoaded }
                .associate { it.packageName to ConflictFix.of(it.scope, it.areas, details.ours) }
        }
    }
    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = {
                    Text(stringResource(R.string.conflict_detail_title), maxLines = 1, overflow = TextOverflow.Ellipsis)
                },
                navigationIcon = { BackButton(actions.onBack) },
                actions = {
                    if (details.dismissed) {
                        TextButton(onClick = actions.onRestoreHint) {
                            Text(stringResource(R.string.conflict_restore_hint))
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { inner ->
        LazyColumn(Modifier.fillMaxSize(), contentPadding = listPadding(inner)) {
            if (modules.isEmpty()) {
                item(key = "empty") { EmptyText(stringResource(R.string.conflict_detail_empty)) }
                return@LazyColumn
            }
            item(key = "intro") { Note(R.string.conflict_detail_intro_body) }
            modules.forEach { module -> moduleSection(module, details, fixes[module.packageName], actions) }
        }
    }
}

/**
 * One module: its header, a row per area, then turning off everything of ours it conflicts with
 * ([fix]; `null` while not known), or, when nothing of ours conflicts any more, a line saying so.
 */
private fun LazyListScope.moduleSection(
    module: ConflictModule,
    details: ConflictDetails,
    fix: List<SwitchOff>?,
    actions: ConflictActions,
) {
    item(key = "module/${module.packageName}") { ModuleHeader(module) }
    groupedItems(module.areas, key = { "module/${module.packageName}/$it" }) { area ->
        // Pure and bounded by the inputs; recomputed only when they change.
        val targets = remember(module.scope, area, details.ours) { OverlapTargets.of(module.scope, area, details.ours) }
        AreaRow(
            area = area,
            hasRules = area.category in details.ruleCategories,
            actions = actions,
        ) {
            if (targets != null && details.appsLoaded) {
                TargetList(
                    key = "${module.packageName}/$area",
                    targets = targets,
                    allApps = module.scope == DeclaredScope.AllApps,
                    labels = details.labels,
                    actions = actions,
                )
            }
        }
    }
    if (fix == null) return
    if (fix.isEmpty()) {
        item(key = "module/${module.packageName}/resolved") {
            Text(
                text = stringResource(R.string.conflict_resolved),
                modifier = Modifier.fillMaxWidth().padding(horizontal = Dimens.Gutter, vertical = Dimens.Small),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }
    item(key = "module/${module.packageName}/off") {
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = Dimens.Small),
            horizontalArrangement = Arrangement.End,
        ) {
            val label = pluralStringResource(R.plurals.conflict_turn_off, fix.size, fix.size)
            // One per module: TalkBack also says which module it belongs to.
            FilledTonalButton(
                onClick = { actions.onTurnOff(fix) },
                modifier = Modifier.semantics { contentDescription = "$label, ${module.label}" },
            ) {
                Text(label)
            }
        }
    }
}

/** The module as the device names it, with its package (labels can repeat, packages cannot). */
@Composable
private fun ModuleHeader(module: ConflictModule) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Dimens.Gutter)
            .padding(top = Dimens.GroupGap + Dimens.Small, bottom = Dimens.Small)
            .semantics(mergeDescendants = true) { heading() },
    ) {
        Text(
            text = module.label,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        MonoText(module.packageName, Modifier.padding(top = Dimens.RowGap))
    }
}

@Composable
private fun AreaRow(area: OverlapArea, hasRules: Boolean, actions: ConflictActions, targets: @Composable () -> Unit) {
    val copy = area.copy()
    val areaLabel = stringResource(area.labelRes())
    val openRules = stringResource(R.string.conflict_open_rules)
    Column(
        Modifier
            .fillMaxWidth()
            .padding(start = Dimens.Gutter, end = Dimens.Small, top = Dimens.RowVertical)
            .padding(bottom = if (hasRules) 0.dp else Dimens.RowVertical),
    ) {
        Column(
            modifier = Modifier.padding(end = Dimens.Small).semantics(mergeDescendants = true) {},
            verticalArrangement = Arrangement.spacedBy(Dimens.Tiny),
        ) {
            Text(areaLabel, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = stringResource(copy.symptom),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(copy.fix),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        targets()
        if (!hasRules) return@Column
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            // Every area has this button: TalkBack also says which area it belongs to.
            TextButton(
                onClick = { actions.onOpenRules(area.category) },
                modifier = Modifier.semantics { contentDescription = "$openRules, $areaLabel" },
            ) {
                Text(openRules)
            }
        }
    }
}

@Preview(showBackground = true, heightDp = 900)
@Composable
private fun ConflictScreenPreview() {
    HyperPrivacyTheme {
        val conflict = ConflictUi.of(
            listOf(
                ConflictModule("com.example.hide", "Example Module", listOf(OverlapArea.APP_LIST)),
                ConflictModule("com.example.clean", "Cleaner", listOf(OverlapArea.ADS, OverlapArea.DEVICE_ID)),
            ),
        )
        val details = ConflictDetails(conflict, canEdit = true, ruleCategories = Category.entries.toSet())
        ConflictScreen(details, actions = ConflictActions({}, {}, {}))
    }
}
