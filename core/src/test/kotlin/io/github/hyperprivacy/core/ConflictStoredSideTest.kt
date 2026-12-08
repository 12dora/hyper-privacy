package io.github.hyperprivacy.core

import io.github.hyperprivacy.core.config.ConfigCodec
import io.github.hyperprivacy.core.conflict.ConflictFix
import io.github.hyperprivacy.core.conflict.DeclaredScope
import io.github.hyperprivacy.core.conflict.OverlapArea
import io.github.hyperprivacy.core.conflict.OverlapTarget
import io.github.hyperprivacy.core.conflict.StoredSide
import io.github.hyperprivacy.core.rule.Catalog
import io.github.hyperprivacy.core.system.AppListConfig
import io.github.hyperprivacy.core.tracker.OriginHints
import io.github.hyperprivacy.core.tracker.TrackerOrigin
import io.github.hyperprivacy.core.tracker.TrackerProtection
import io.github.hyperprivacy.core.tracker.TrackerRules
import io.github.hyperprivacy.core.tracker.Trackers
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ConflictStoredSideTest {
    private val pkg = "com.example.user"
    private val sdk = Trackers.all.first {
        it.switchable && it.defaultBlock && OverlapArea.of(TrackerRules.categoryOf(it.category)) != null
    }
    private val area = OverlapArea.of(TrackerRules.categoryOf(sdk.category))!!

    /** Every app rule off globally, so only what a test turns on counts. */
    private val rulesOff: Map<String, Any?> = Catalog.protectedAppRules.associate { ConfigCodec.key(it.id) to false }

    private fun protectedWith(vararg extra: Pair<String, Any?>): Map<String, Any?> =
        rulesOff + (TrackerProtection.protectKey(pkg) to TrackerProtection.encodeDetected(listOf(sdk.id))) + extra

    @Test
    fun `nothing stored is nothing on`() {
        val ours = StoredSide.of(emptyMap<String, Any?>() + rulesOff, emptyList(), selfHidden = false)
        assertTrue(ours.appOptions.isEmpty())
        assertTrue(ours.systemOptions.isEmpty())
    }

    @Test
    fun `a protected app's stored SDKs count as their switches say, with the default block`() {
        assertEquals(listOf(sdk.id), StoredSide.of(protectedWith(), emptyList(), false).appOptions[pkg]?.get(area))
        val off = protectedWith(TrackerProtection.blockKey(pkg, sdk.id) to false)
        assertEquals(null, StoredSide.of(off, emptyList(), false).appOptions[pkg])
        // Not protected: its switches do nothing.
        val unprotected = rulesOff + (TrackerProtection.blockKey(pkg, sdk.id) to true)
        assertTrue(StoredSide.of(unprotected, emptyList(), false).appOptions.isEmpty())
    }

    @Test
    fun `app rules, suspects and app-list hiding are read from their keys`() {
        val rule = Catalog.protectedAppRules.first { OverlapArea.of(it.category) != null }
        val origin = OriginHints(suspects = listOf(OriginHints.Suspect("com.ads.", listOf("AdActivity")))).encode()
        val raw = protectedWith(
            TrackerProtection.blockKey(pkg, sdk.id) to false,
            TrackerRules.appRuleKey(pkg, rule.id) to true,
            TrackerOrigin.originKey(pkg) to origin,
            TrackerOrigin.suspectKey(pkg, "com.ads.") to true,
            AppListConfig.hideKey("com.example.other") to true,
        )
        val ours = StoredSide.of(raw, emptyList(), selfHidden = true)
        assertTrue(rule.id in ours.appOptions[pkg]?.get(OverlapArea.of(rule.category)!!).orEmpty())
        assertEquals(
            listOf(OverlapTarget.SUSPECT_PREFIX + "com.ads."),
            ours.appOptions[pkg]?.get(OverlapArea.ADS)?.filter { it.startsWith(OverlapTarget.SUSPECT_PREFIX) },
        )
        val hiding = mapOf(OverlapArea.APP_LIST to listOf(OverlapTarget.HIDE_APPS))
        assertEquals(hiding, ours.appOptions["com.example.other"])
        assertEquals(
            mapOf(OverlapArea.APP_LIST to listOf(OverlapTarget.HIDE_SELF, OverlapTarget.HIDE_APPS)),
            ours.systemOptions,
        )
    }

    @Test
    fun `turning off what the fix offers resolves the area, turning it back on does not`() {
        val scope = DeclaredScope.Apps(setOf(pkg))
        val on = StoredSide.of(protectedWith(), emptyList(), false)
        assertEquals(listOf(area), ConflictFix.unresolved(scope, listOf(area), on))
        val off = StoredSide.of(protectedWith(TrackerProtection.blockKey(pkg, sdk.id) to false), emptyList(), false)
        assertEquals(emptyList(), ConflictFix.unresolved(scope, listOf(area), off))
        val back = StoredSide.of(protectedWith(TrackerProtection.blockKey(pkg, sdk.id) to true), emptyList(), false)
        assertEquals(listOf(area), ConflictFix.unresolved(scope, listOf(area), back))
    }
}
