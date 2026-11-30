package io.github.hyperprivacy.ui

import io.github.hyperprivacy.core.rule.Catalog
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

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
}
