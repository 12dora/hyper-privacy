package io.github.hyperprivacy.ui.blocked

import androidx.compose.runtime.Immutable
import io.github.hyperprivacy.core.rule.Catalog
import io.github.hyperprivacy.core.rule.Category
import io.github.hyperprivacy.core.rule.Text
import io.github.hyperprivacy.core.tracker.TrackerOrigin
import io.github.hyperprivacy.core.tracker.TrackerProtection
import io.github.hyperprivacy.core.tracker.Trackers
import io.github.hyperprivacy.status.HitRow
import io.github.hyperprivacy.ui.RuleItem

/* The blocked-count page's data: what was blocked how often, by rule and by app. Pure, so it is unit-tested. */

/** Rows a rule section shows before "show all". */
internal const val SECTION_LIMIT = 5

/** Apps the by-app list shows before "show all". */
internal const val APP_LIMIT = 10

/** What a count row is named after. */
internal sealed interface CountLabel {
    /** A catalog rule, a protected-app rule or a tracker SDK, by its own title. */
    data class Named(val text: Text) : CountLabel

    /** Suspected ad components ([TrackerOrigin.SUSPECT_RULE_ID]), all packages together. */
    data object Suspect : CountLabel

    /** A rule this build no longer knows (e.g. an SDK dropped from the database): its id. */
    data class Unknown(val ruleId: String) : CountLabel
}

/** One counted rule; [ruleId] is set for catalog rules, which have a detail page. */
@Immutable
internal data class CountRow(val key: String, val label: CountLabel, val hits: Long, val ruleId: String? = null)

/** One section of the by-rule view: a catalog category, or protected third-party apps ([category] `null`). */
@Immutable
internal data class CountSection(val category: Category?, val rows: List<CountRow>) {
    val key: String get() = category?.let { "c:${it.name}" } ?: THIRD_PARTY_KEY
    val total: Long = rows.sumOf { it.hits }

    companion object {
        const val THIRD_PARTY_KEY = "third-party"
    }
}

/** One app of the by-app view, with what was blocked in it. */
@Immutable
internal data class AppCount(val packageName: String, val label: String, val rows: List<CountRow>) {
    val total: Long = rows.sumOf { it.hits }
}

/** Blocked counts since [clearedAt] (wall-clock millis; `null` if never cleared). */
@Immutable
internal data class BlockedStats(
    val byRule: List<CountSection> = emptyList(),
    val byApp: List<AppCount> = emptyList(),
    val clearedAt: Long? = null,
) {
    val total: Long = byRule.sumOf { it.total }

    /** What protected third-party apps blocked (the last section, when there is one). */
    val thirdPartyTotal: Long = byRule.filter { it.category == null }.sumOf { it.total }
    val isEmpty: Boolean get() = total == 0L
}

/** The first [limit] of [rows] unless [expanded]; the rest stay behind a "show all" row. */
internal fun <T> shownRows(rows: List<T>, limit: Int, expanded: Boolean): List<T> =
    if (expanded || rows.size <= limit) rows else rows.take(limit)

/**
 * Builds the page from the catalog [rules] (displayed hits per installed target, as the System
 * tab has them) and [protectedRows], the rows of protected user apps. Zero counts are left out.
 * Sections follow the catalog's category order, third-party apps last; rows and apps are sorted
 * by count, highest first. Third-party rows are summed per
 * rule across apps. [appLabel] names a protected app; catalog targets carry their own label.
 */
internal fun blockedStats(
    rules: List<RuleItem>,
    protectedRows: List<HitRow>,
    appLabel: (String) -> String,
    clearedAt: Long? = null,
): BlockedStats {
    val counted = rules.filter { it.hits > 0 }
    val catalogSections = Category.entries.mapNotNull { category ->
        counted.filter { it.rule.category == category }
            .map { CountRow(it.id, CountLabel.Named(it.rule.title), it.hits, ruleId = it.id) }
            .takeIf { it.isNotEmpty() }
            ?.let { CountSection(category, it.ranked()) }
    }
    val thirdParty = protectedRows.filter { it.hits > 0 }
    val thirdPartyRows = thirdParty.groupBy { it.ruleId }.map { (ruleId, rows) ->
        CountRow(ruleId, labelOf(ruleId), rows.sumOf { it.hits })
    }
    val thirdPartySection = thirdPartyRows.takeIf { it.isNotEmpty() }
        ?.let { CountSection(category = null, rows = it.ranked()) }
    val sections = catalogSections + listOfNotNull(thirdPartySection)

    val perApp = LinkedHashMap<String, Pair<String, MutableList<CountRow>>>()
    counted.forEach { item ->
        item.apps.filter { it.hits > 0 }.forEach { app ->
            perApp.getOrPut(app.packageName) { app.label to ArrayList() }.second +=
                CountRow(item.id, CountLabel.Named(item.rule.title), app.hits, ruleId = item.id)
        }
    }
    thirdParty.forEach { row ->
        perApp.getOrPut(row.packageName) { appLabel(row.packageName) to ArrayList() }.second +=
            CountRow(row.ruleId, labelOf(row.ruleId), row.hits)
    }
    val apps = perApp.map { (pkg, entry) -> AppCount(pkg, entry.first, entry.second.ranked()) }
        .sortedWith(compareByDescending<AppCount> { it.total }.thenBy { it.label })
    return BlockedStats(sections, apps, clearedAt)
}

/** Highest count first; ties keep a stable order by key. */
private val ROW_ORDER = compareByDescending<CountRow> { it.hits }.thenBy { it.key }

/**
 * One row per key (rows sharing one are summed, so list keys stay unique whatever the store
 * holds), highest count first.
 */
private fun List<CountRow>.ranked(): List<CountRow> = groupBy { it.key }
    .map { (_, same) -> same.first().copy(hits = same.sumOf { it.hits }) }
    .sortedWith(ROW_ORDER)

/** The name of a rule reported by a protected app: an SDK, a protected-app rule or the suspects. */
private fun labelOf(ruleId: String): CountLabel {
    if (ruleId == TrackerOrigin.SUSPECT_RULE_ID) return CountLabel.Suspect
    TrackerProtection.sdkIdOf(ruleId)?.let(Trackers::byId)?.let { return CountLabel.Named(it.displayName) }
    Catalog.protectedAppRules.firstOrNull { it.id == ruleId }?.let { return CountLabel.Named(it.title) }
    return CountLabel.Unknown(ruleId)
}
