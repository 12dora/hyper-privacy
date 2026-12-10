package io.github.hyperprivacy.core

import io.github.hyperprivacy.core.conflict.ConflictFix
import io.github.hyperprivacy.core.conflict.DeclaredScope
import io.github.hyperprivacy.core.conflict.OurSide
import io.github.hyperprivacy.core.conflict.OverlapArea
import io.github.hyperprivacy.core.conflict.OverlapTarget
import io.github.hyperprivacy.core.conflict.OverlapTargets
import io.github.hyperprivacy.core.conflict.SwitchOff
import io.github.hyperprivacy.core.rule.Catalog
import io.github.hyperprivacy.core.rule.Category
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ConflictFixTest {
    private val adRule = Catalog.rules.first {
        it.category == Category.ADS && !it.isProtectedAppRule && Catalog.SYSTEM_SCOPE !in it.packages
    }
    private val adApp = adRule.packages.first()
    private val idRule = Catalog.rules.first {
        it.category == Category.DEVICE_ID && !it.isProtectedAppRule && adApp !in it.packages
    }
    private val appRule = Catalog.protectedAppRules.first()
    private val protectedApp = "com.example.user"
    private val ours = OurSide(
        enabledRules = listOf(adRule, idRule),
        appOptions = mapOf(
            protectedApp to mapOf(
                OverlapArea.ADS to listOf("sdk.ads", OverlapTarget.SUSPECT_PREFIX + "com.ads."),
                OverlapArea.APP_LIST to listOf(OverlapTarget.HIDE_APPS),
            ),
            "com.example.other" to mapOf(OverlapArea.ADS to listOf("sdk.other", appRule.id)),
        ),
        systemOptions = mapOf(OverlapArea.APP_LIST to listOf(OverlapTarget.HIDE_SELF, OverlapTarget.HIDE_APPS)),
    )

    @Test
    fun `declared apps turn off what the page lists there, nothing else`() {
        val off = ConflictFix.of(DeclaredScope.Apps(setOf(adApp, protectedApp)), listOf(OverlapArea.ADS), ours)
        assertEquals(
            setOf(
                SwitchOff.BuiltInRule(adRule.id),
                SwitchOff.Sdk(protectedApp, "sdk.ads"),
                SwitchOff.Suspect(protectedApp, "com.ads."),
            ),
            off.toSet(),
        )
    }

    @Test
    fun `an all-apps or unknown scope turns off every feature of the area`() {
        listOf(DeclaredScope.AllApps, DeclaredScope.Unknown).forEach { scope ->
            val off = ConflictFix.of(scope, listOf(OverlapArea.ADS), ours).toSet()
            assertTrue(SwitchOff.BuiltInRule(adRule.id) in off, "$scope: built-in rules count, wherever they act")
            assertTrue(SwitchOff.Sdk("com.example.other", "sdk.other") in off, "$scope")
            assertTrue(SwitchOff.AppRule("com.example.other", appRule.id) in off, "$scope")
            assertTrue(SwitchOff.Suspect(protectedApp, "com.ads.") in off, "$scope")
            assertTrue(SwitchOff.BuiltInRule(idRule.id) !in off, "$scope: another area")
            assertTrue(off.none { it is SwitchOff.HideApps || it == SwitchOff.SelfHide }, "$scope: another area")
        }
    }

    @Test
    fun `a module in several areas turns off the union`() {
        val off = ConflictFix.of(DeclaredScope.Unknown, listOf(OverlapArea.ADS, OverlapArea.DEVICE_ID), ours)
        assertTrue(SwitchOff.BuiltInRule(adRule.id) in off)
        assertTrue(SwitchOff.BuiltInRule(idRule.id) in off)
    }

    @Test
    fun `switches are distinct`() {
        val twice = adRule.copy(packages = setOf(adApp, "com.example.second"))
        val both = OurSide(listOf(twice), mapOf(protectedApp to mapOf(OverlapArea.ADS to listOf("sdk.ads", "sdk.ads"))))
        val off = ConflictFix.of(DeclaredScope.AllApps, listOf(OverlapArea.ADS, OverlapArea.ADS), both)
        assertEquals(2, off.size)
        assertEquals(setOf(SwitchOff.BuiltInRule(twice.id), SwitchOff.Sdk(protectedApp, "sdk.ads")), off.toSet())
    }

    @Test
    fun `app-list hiding on system_server stands for every hiding app`() {
        val all = ConflictFix.of(DeclaredScope.AllApps, listOf(OverlapArea.APP_LIST), ours)
        assertEquals(setOf(SwitchOff.SelfHide, SwitchOff.HideAllApps), all.toSet())
        val onSystem = ConflictFix.of(DeclaredScope.Apps(setOf("android")), listOf(OverlapArea.APP_LIST), ours)
        assertEquals(setOf(SwitchOff.SelfHide, SwitchOff.HideAllApps), onSystem.toSet())
        val oneApp = ConflictFix.of(DeclaredScope.Apps(setOf(protectedApp)), listOf(OverlapArea.APP_LIST), ours)
        assertEquals(listOf(SwitchOff.HideApps(protectedApp)), oneApp)
    }

    @Test
    fun `nothing on gives nothing to turn off`() {
        val none = OurSide(emptyList(), emptyMap())
        OverlapArea.entries.forEach { area ->
            listOf(DeclaredScope.AllApps, DeclaredScope.Unknown, DeclaredScope.Apps(setOf("android"))).forEach {
                assertEquals(emptyList(), ConflictFix.of(it, listOf(area), none))
            }
        }
        val elsewhere = DeclaredScope.Apps(setOf("com.example.none"))
        assertEquals(emptyList(), ConflictFix.of(elsewhere, OverlapArea.entries, ours))
    }

    @Test
    fun `an area is resolved once what its fix offered is off`() {
        val scope = DeclaredScope.Apps(setOf(adApp, protectedApp))
        val areas = listOf(OverlapArea.ADS, OverlapArea.APP_LIST, OverlapArea.DEVICE_ID)
        // DEVICE_ID: idRule does not act on the declared apps, so nothing of ours conflicts there.
        assertEquals(listOf(OverlapArea.ADS, OverlapArea.APP_LIST), ConflictFix.unresolved(scope, areas, ours))
        val off = ConflictFix.of(scope, listOf(OverlapArea.ADS), ours).toSet()
        val after = OurSide(
            enabledRules = ours.enabledRules.filter { SwitchOff.BuiltInRule(it.id) !in off },
            appOptions = mapOf(protectedApp to mapOf(OverlapArea.APP_LIST to listOf(OverlapTarget.HIDE_APPS))),
            systemOptions = ours.systemOptions,
        )
        assertEquals(listOf(OverlapArea.APP_LIST), ConflictFix.unresolved(scope, areas, after))
        // Turned back on (or undone): unresolved again.
        assertEquals(listOf(OverlapArea.ADS, OverlapArea.APP_LIST), ConflictFix.unresolved(scope, areas, ours))
    }

    @Test
    fun `an unknown scope stays unresolved while anything of the area is on anywhere`() {
        val elsewhere = OurSide(
            enabledRules = emptyList(),
            appOptions = mapOf("com.example.other" to mapOf(OverlapArea.ADS to listOf("sdk.other"))),
        )
        val unknown = ConflictFix.unresolved(DeclaredScope.Unknown, OverlapArea.entries, elsewhere)
        assertEquals(listOf(OverlapArea.ADS), unknown)
        val declared = ConflictFix.unresolved(DeclaredScope.Apps(setOf(adApp)), OverlapArea.entries, elsewhere)
        assertEquals(emptyList(), declared)
        val none = OurSide(emptyList(), emptyMap())
        assertEquals(emptyList(), ConflictFix.unresolved(DeclaredScope.Unknown, OverlapArea.entries, none))
    }

    @Test
    fun `the page's list is unchanged for an all-apps scope`() {
        val listed = OverlapTargets.of(DeclaredScope.AllApps, OverlapArea.ADS, ours)!!
        assertTrue(listed.all { it.rules.isEmpty() })
        val conflicting = OverlapTargets.conflicting(DeclaredScope.AllApps, OverlapArea.ADS, ours)
        assertTrue(conflicting.any { it.rules.isNotEmpty() })
    }

    @Test
    fun `protected-app rules, self-hiding off system_server and unknown system options name nothing`() {
        val protectedRule = Catalog.protectedAppRules.first()
        val targets = listOf(
            OverlapTarget(adApp, listOf(protectedRule), emptyList()),
            OverlapTarget(protectedApp, emptyList(), listOf(OverlapTarget.HIDE_SELF)),
            OverlapTarget(Catalog.SYSTEM_SCOPE, emptyList(), listOf("sdk.ads", OverlapTarget.SUSPECT_PREFIX + "x")),
        )
        assertEquals(emptyList(), ConflictFix.switchesOf(targets))
    }
}
