package io.github.hyperprivacy.core.conflict

import io.github.hyperprivacy.core.rule.Catalog
import io.github.hyperprivacy.core.rule.Category
import io.github.hyperprivacy.core.rule.Rule
import io.github.hyperprivacy.core.system.AppListConfig
import io.github.hyperprivacy.core.tracker.TrackerOrigin
import io.github.hyperprivacy.core.tracker.TrackerProtection
import io.github.hyperprivacy.core.tracker.TrackerRules
import io.github.hyperprivacy.core.tracker.Trackers

/**
 * [OurSide] from the preferences alone, never from an app scan: what the hooks enforce. A protected
 * app's SDKs and suspected components are the scan result stored with its protection (written
 * together with it, so a protected app always has one), its switches and app rules are read with
 * the same defaults the Apps pages use, and app-list hiding is every hide key that is on. Pure.
 */
public object StoredSide {
    /** What is on under [raw] (stored values with pending writes applied), with [enabledRules] and self-hiding. */
    public fun of(raw: Map<String, *>, enabledRules: List<Rule>, selfHidden: Boolean): OurSide {
        val options = HashMap<String, HashMap<OverlapArea, MutableList<String>>>()
        fun add(pkg: String, category: Category?, id: String) {
            val area = category?.let(OverlapArea::of) ?: return
            options.getOrPut(pkg) { HashMap() }.getOrPut(area) { ArrayList() } += id
        }
        TrackerProtection.protectedPackages(raw).forEach { pkg ->
            TrackerProtection.detected(raw, pkg).orEmpty().mapNotNull(Trackers::byId)
                .filter { it.switchable && TrackerProtection.isBlocked(raw, pkg, it) }
                .forEach { add(pkg, TrackerRules.categoryOf(it.category), it.id) }
            Catalog.protectedAppRules.filter { TrackerRules.isAppRuleOn(raw, pkg, it) }
                .forEach { add(pkg, it.category, it.id) }
            TrackerOrigin.origin(raw, pkg).suspects.filter { TrackerOrigin.isSuspectBlocked(raw, pkg, it.prefix) }
                .forEach { add(pkg, Category.ADS, OverlapTarget.SUSPECT_PREFIX + it.prefix) }
        }
        val hiding = AppListConfig.decode(raw).restricted
        hiding.forEach { add(it, Category.APP_LIST, OverlapTarget.HIDE_APPS) }
        val system = listOfNotNull(
            OverlapTarget.HIDE_SELF.takeIf { selfHidden },
            OverlapTarget.HIDE_APPS.takeIf { hiding.isNotEmpty() },
        )
        return OurSide(
            enabledRules = enabledRules,
            appOptions = options.mapValues { (_, byArea) -> byArea.mapValues { it.value.toList() } },
            systemOptions = if (system.isEmpty()) emptyMap() else mapOf(OverlapArea.APP_LIST to system),
        )
    }
}
