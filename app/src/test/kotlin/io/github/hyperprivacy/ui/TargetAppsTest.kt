package io.github.hyperprivacy.ui

import io.github.hyperprivacy.core.rule.Catalog
import io.github.hyperprivacy.status.TargetScans
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class TargetAppsTest {
    private val system = "System framework"

    @Test
    fun `system scope rules list system_server so their health is not hidden`() {
        val rule = assertNotNull(Catalog.byId("settings.identifiers"))
        assertEquals(setOf(Catalog.SYSTEM_SCOPE), rule.packages)
        val targets = targetApps(rule, emptyList(), system)
        assertEquals(listOf(AppLabel(Catalog.SYSTEM_SCOPE, system)), targets)
    }

    @Test
    fun `app rules list only their installed apps, in the given order`() {
        val rule = Catalog.rules.first { Catalog.SYSTEM_SCOPE !in it.packages && it.packages.size > 1 }
        val (first, second) = rule.packages.sorted()
        val installed = listOf(AppLabel(second, "B"), AppLabel("not.a.target", "X"), AppLabel(first, "A"))
        assertEquals(listOf(AppLabel(second, "B"), AppLabel(first, "A")), targetApps(rule, installed, system))
        assertEquals(emptyList(), targetApps(rule, emptyList(), system))
    }

    @Test
    fun `system_server comes first and only once`() {
        val rule = assertNotNull(Catalog.byId("settings.identifiers"))
        val withApp = rule.copy(packages = setOf(Catalog.SYSTEM_SCOPE, "com.example.app"))
        val installed = listOf(AppLabel("com.example.app", "App"), AppLabel(Catalog.SYSTEM_SCOPE, "stale"))
        assertEquals(
            listOf(AppLabel(Catalog.SYSTEM_SCOPE, system), AppLabel("com.example.app", "App")),
            targetApps(withApp, installed, system),
        )
    }

    @Test
    fun `target scan rows round-trip and reject malformed text`() {
        val row = TargetScans.Row(TargetScans.AppBuild(40_001_380, 1_700_000_000_000), removed = true)
        assertEquals(row, TargetScans.decode(TargetScans.encode(row)))
        val kept = row.copy(removed = false)
        assertEquals(kept, TargetScans.decode(TargetScans.encode(kept)))
        listOf(null, "", "1,2", "1,2,3", "x,2,1", "1,y,0", "1,2,1,4").forEach {
            assertNull(TargetScans.decode(it), it)
        }
        assertEquals("pkg|com.xiaomi.analytics.", TargetScans.key("pkg", "com.xiaomi.analytics."))
    }
}
