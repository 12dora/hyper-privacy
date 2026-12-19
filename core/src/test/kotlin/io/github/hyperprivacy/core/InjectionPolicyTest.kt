package io.github.hyperprivacy.core

import io.github.hyperprivacy.core.config.ConfigBackup
import io.github.hyperprivacy.core.rule.Catalog
import io.github.hyperprivacy.core.scope.DeviceCoverage
import io.github.hyperprivacy.core.scope.InjectionPolicy
import io.github.hyperprivacy.core.scope.PackageRules
import io.github.hyperprivacy.core.scope.ScopeExport
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class InjectionPolicyTest {
    @Test
    fun `only Xiaomi Auto is excluded from LSPosed injection`() {
        assertEquals(setOf(XIAOMI_AUTO), InjectionPolicy.excludedPackages)
        assertTrue(InjectionPolicy.isExcluded(XIAOMI_AUTO))
        assertFalse(InjectionPolicy.isExcluded("com.mi.health"))
        assertFalse(InjectionPolicy.isExcluded("com.miui.carlink"))
        assertFalse(InjectionPolicy.isExcluded("com.xiaomi.smarthome"))
        assertEquals(listOf(XIAOMI_AUTO), InjectionPolicy.excludedIn(listOf(Catalog.SYSTEM_SCOPE, XIAOMI_AUTO)))
        assertEquals(emptyList(), InjectionPolicy.excludedIn(listOf(Catalog.SYSTEM_SCOPE, "com.mi.health")))
    }

    @Test
    fun `excluded package is absent from active rules, scope, exported scope list and in-process rules`() {
        assertFalse(XIAOMI_AUTO in Catalog.hookedPackages)
        assertFalse(XIAOMI_AUTO in Catalog.scope)
        assertFalse(XIAOMI_AUTO in ScopeExport.scopeList().lines())
        assertTrue(Catalog.rules.none { XIAOMI_AUTO in it.packages })
        assertEquals(emptyList(), Catalog.rulesFor(XIAOMI_AUTO))
        assertEquals(emptyList(), PackageRules.catalog.inProcess(XIAOMI_AUTO))
        assertNull(Catalog.byId("telecom-auth.report"), "single-target rule for excluded app is omitted")
    }

    @Test
    fun `other packages on shared rules remain intact`() {
        val analytics = assertNotNull(Catalog.byId("thirdparty.analytics"))
        assertEquals(setOf("com.mi.health", "com.miui.core"), analytics.packages)

        val sharedRules = mapOf(
            "onetrack.domains" to "com.mi.health",
            "xiaomi-ads.domains" to "com.mi.health",
            "location.collection" to "com.miui.carlink",
            "location.sdk-stats" to "com.miui.core",
            "sentry.domains" to "com.xiaomi.smarthome",
            "thirdparty.sdk-logs" to "com.miui.player",
            "httpdns.resolvers" to "com.mi.health",
        )
        sharedRules.forEach { (ruleId, preservedPkg) ->
            val rule = assertNotNull(Catalog.byId(ruleId), ruleId)
            assertFalse(XIAOMI_AUTO in rule.packages, ruleId)
            assertTrue(preservedPkg in rule.packages, "$ruleId should keep $preservedPkg")
            assertTrue(preservedPkg in Catalog.scope, "$preservedPkg should stay in scope")
        }
    }

    @Test
    fun `excluded package stays in catalog metadata without misleading coverage or scope re-request`() {
        assertTrue(XIAOMI_AUTO in Catalog.allPackages)
        assertFalse(ConfigBackup.isConfigurable(XIAOMI_AUTO, SELF))

        val systemOnly = Catalog.rules.filter { it.packages == setOf(Catalog.SYSTEM_SCOPE) }
        assertEquals(systemOnly, DeviceCoverage.applicableRules(Catalog.rules, setOf(XIAOMI_AUTO)))
        assertEquals(emptyList(), DeviceCoverage.missingScope(setOf(XIAOMI_AUTO), listOf(Catalog.SYSTEM_SCOPE)))
    }

    private companion object {
        const val XIAOMI_AUTO = "com.mi.car.mobile"
        const val SELF = "io.github.hyperprivacy"
    }
}
