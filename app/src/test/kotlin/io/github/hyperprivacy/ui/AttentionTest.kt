package io.github.hyperprivacy.ui

import io.github.hyperprivacy.core.health.Health
import io.github.hyperprivacy.core.rule.Category
import io.github.hyperprivacy.core.rule.Rule
import io.github.hyperprivacy.core.rule.RulePayload
import io.github.hyperprivacy.core.rule.Text
import io.github.hyperprivacy.core.status.DisplayStatus
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Only states the user can act on are counted as "needs attention". A pending check
 * ([Health.NEEDS_REVIEW]) clears itself when the updated app runs, so it is labelled but never counted.
 */
class AttentionTest {
    private fun rule(id: String) = Rule(
        id = id,
        packages = setOf(PKG),
        title = Text(id, id),
        summary = Text(id, id),
        payload = RulePayload.Domains(listOf("$id.example.com")),
        category = Category.ANALYTICS,
        evidence = "test",
    )

    private fun item(id: String, health: Health, enabled: Boolean = true) = RuleItem(
        rule = rule(id),
        enabled = enabled,
        status = DisplayStatus.ACTIVE,
        hits = 0,
        apps = listOf(AppStatus(PKG, "App", DisplayStatus.ACTIVE, 0, health)),
        health = health,
    )

    @Test
    fun `only broken and idle need attention`() {
        val needing = Health.entries.filter { it.needsAttention }.toSet()
        assertEquals(setOf(Health.BROKEN, Health.IDLE), needing)
        assertTrue(Health.NEEDS_REVIEW.hasNote)
        assertFalse(Health.NOT_APPLICABLE.hasNote)
    }

    @Test
    fun `a pending check is shown but not counted`() {
        val pending = item("a", Health.NEEDS_REVIEW)
        assertNull(pending.attention)
        assertEquals(Health.NEEDS_REVIEW, pending.note)
        assertTrue(attentionOf(listOf(pending), suspected = 0).isEmpty)
    }

    @Test
    fun `the overview counts broken and idle rules only`() {
        val items = listOf(
            item("a", Health.BROKEN),
            item("b", Health.NEEDS_REVIEW),
            item("c", Health.IDLE),
            item("d", Health.OK),
            item("e", Health.BROKEN, enabled = false),
        )
        val attention = attentionOf(items, suspected = 0)
        assertEquals(Attention(broken = 1, idle = 1), attention)
        assertEquals(2, attention.rules)
        assertFalse(attention.isEmpty)
    }

    @Test
    fun `category and app counts skip the pending check`() {
        val items = listOf(item("a", Health.BROKEN), item("b", Health.NEEDS_REVIEW), item("c", Health.NEEDS_REVIEW))
        val apps = listOf(AppLabel(PKG, "App"))
        assertEquals(1, groupByCategory(items).single().attentionCount)
        assertEquals(1, summarizeApps(items, apps).single().attentionCount)
        val onlyPending = items.drop(1)
        assertEquals(0, groupByCategory(onlyPending).single().attentionCount)
        assertEquals(0, summarizeApps(onlyPending, apps).single().attentionCount)
    }

    private companion object {
        const val PKG = "com.example.app"
    }
}
