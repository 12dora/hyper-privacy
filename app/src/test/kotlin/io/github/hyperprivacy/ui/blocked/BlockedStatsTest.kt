package io.github.hyperprivacy.ui.blocked

import io.github.hyperprivacy.core.health.Health
import io.github.hyperprivacy.core.rule.Catalog
import io.github.hyperprivacy.core.rule.Category
import io.github.hyperprivacy.core.rule.Rule
import io.github.hyperprivacy.core.status.DisplayStatus
import io.github.hyperprivacy.core.tracker.TrackerOrigin
import io.github.hyperprivacy.core.tracker.TrackerProtection
import io.github.hyperprivacy.core.tracker.Trackers
import io.github.hyperprivacy.status.HitRow
import io.github.hyperprivacy.ui.AppStatus
import io.github.hyperprivacy.ui.RuleItem
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BlockedStatsTest {
    private val categories = Catalog.rules.map { it.category }.distinct()
    private val first = categories.first()
    private val second = categories.last()

    private fun rule(category: Category, index: Int = 0): Rule = Catalog.rules.filter { it.category == category }[index]

    /** A rule with its hits per app, as (package, label, hits). */
    private fun item(rule: Rule, vararg apps: Triple<String, String, Long>) = RuleItem(
        rule = rule,
        enabled = true,
        status = DisplayStatus.ACTIVE,
        hits = apps.sumOf { it.third },
        apps = apps.map { (pkg, label, hits) -> AppStatus(pkg, label, DisplayStatus.ACTIVE, hits, Health.OK) },
        health = Health.OK,
    )

    private val labels = mapOf("user.a" to "User A", "user.b" to "User B")

    private fun stats(rules: List<RuleItem>, rows: List<HitRow> = emptyList(), clearedAt: Long? = null) =
        blockedStats(rules, rows, { labels[it] ?: it }, clearedAt)

    @Test
    fun `nothing counted is empty`() {
        val empty = stats(listOf(item(rule(first), Triple("sys.a", "A", 0))))
        assertTrue(empty.isEmpty)
        assertEquals(emptyList(), empty.byRule)
        assertEquals(emptyList(), empty.byApp)
        assertNull(empty.clearedAt)
        assertEquals(5L, stats(emptyList(), clearedAt = 5).clearedAt)
    }

    @Test
    fun `rules group by category in catalog order, rows by count, zero rows hidden`() {
        val low = item(rule(second), Triple("sys.a", "A", 2))
        val high = item(rule(first, 0), Triple("sys.a", "A", 3), Triple("sys.b", "B", 4))
        val higher = item(rule(first, 1), Triple("sys.b", "B", 9))
        val zero = item(rule(first, 2), Triple("sys.a", "A", 0))
        val result = stats(listOf(low, high, zero, higher))
        assertEquals(listOf(first, second), result.byRule.map { it.category })
        assertEquals(listOf(higher.id, high.id), result.byRule[0].rows.map { it.key })
        assertEquals(listOf(9L, 7L), result.byRule[0].rows.map { it.hits })
        assertEquals(16L, result.byRule[0].total)
        assertEquals(high.id, result.byRule[0].rows[1].ruleId)
        assertEquals(CountLabel.Named(high.rule.title), result.byRule[0].rows[1].label)
        assertEquals(18L, result.total)
    }

    @Test
    fun `third-party rows are summed per rule across apps, in a last section`() {
        val sdk = Trackers.all.first()
        val sdkRule = TrackerProtection.ruleId(sdk.id)
        val appRule = Catalog.protectedAppRules.first()
        val rows = listOf(
            HitRow("user.a", sdkRule, 5),
            HitRow("user.b", sdkRule, 6),
            HitRow("user.a", TrackerOrigin.SUSPECT_RULE_ID, 20),
            HitRow("user.b", appRule.id, 1),
            HitRow("user.b", "tracker.gone", 2),
            HitRow("user.a", "zero", 0),
        )
        val result = stats(listOf(item(rule(first), Triple("sys.a", "A", 1))), rows)
        val third = result.byRule.last()
        assertNull(third.category)
        assertEquals(CountSection.THIRD_PARTY_KEY, third.key)
        assertEquals(
            listOf(
                CountRow(TrackerOrigin.SUSPECT_RULE_ID, CountLabel.Suspect, 20),
                CountRow(sdkRule, CountLabel.Named(sdk.displayName), 11),
                CountRow("tracker.gone", CountLabel.Unknown("tracker.gone"), 2),
                CountRow(appRule.id, CountLabel.Named(appRule.title), 1),
            ),
            third.rows,
        )
        assertEquals(35L, result.total)
    }

    @Test
    fun `apps merge catalog and third-party counts, highest first, with their own rules`() {
        val sys = item(rule(first), Triple("sys.a", "System A", 4), Triple("sys.b", "System B", 0))
        val sdkRule = TrackerProtection.ruleId(Trackers.all.first().id)
        val rows = listOf(HitRow("user.a", sdkRule, 10), HitRow("user.a", TrackerOrigin.SUSPECT_RULE_ID, 3))
        val result = stats(listOf(sys), rows)
        assertEquals(listOf("user.a", "sys.a"), result.byApp.map { it.packageName })
        assertEquals(listOf("User A", "System A"), result.byApp.map { it.label })
        assertEquals(listOf(13L, 4L), result.byApp.map { it.total })
        assertEquals(listOf(sdkRule, TrackerOrigin.SUSPECT_RULE_ID), result.byApp[0].rows.map { it.key })
        assertEquals(sys.id, result.byApp[1].rows.single().ruleId)
    }

    @Test
    fun `a rule counted twice for one app is one row, so list keys stay unique`() {
        val sys = item(rule(first), Triple("user.a", "User A", 4))
        val result = stats(listOf(sys), listOf(HitRow("user.a", sys.id, 3)))
        val app = result.byApp.single()
        assertEquals(listOf(sys.id), app.rows.map { it.key })
        assertEquals(7L, app.total)
        assertEquals(result.byRule.flatMap { it.rows }.size, result.byRule.flatMap { it.rows }.map { it.key }.size)
    }

    @Test
    fun `long lists show their top entries until expanded`() {
        val rows = (1..8).toList()
        assertEquals(listOf(1, 2, 3, 4, 5), shownRows(rows, SECTION_LIMIT, expanded = false))
        assertEquals(rows, shownRows(rows, SECTION_LIMIT, expanded = true))
        assertEquals(listOf(1, 2), shownRows(listOf(1, 2), SECTION_LIMIT, expanded = false))
        assertEquals(10, shownRows((1..20).toList(), APP_LIMIT, expanded = false).size)
    }
}
