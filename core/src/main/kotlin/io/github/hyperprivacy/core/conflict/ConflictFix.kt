package io.github.hyperprivacy.core.conflict

import io.github.hyperprivacy.core.rule.Catalog

/** One switch of this module to turn off because another module does the same work. */
public sealed interface SwitchOff {
    /** A built-in rule (catalog apps and system_server). */
    public data class BuiltInRule(val id: String) : SwitchOff

    /** A detected SDK in a protected app. */
    public data class Sdk(val packageName: String, val sdkId: String) : SwitchOff

    /** A protected-app rule in one app. */
    public data class AppRule(val packageName: String, val ruleId: String) : SwitchOff

    /** Suspected ad components under [root] in a protected app. */
    public data class Suspect(val packageName: String, val root: String) : SwitchOff

    /** App-list hiding for one app. */
    public data class HideApps(val packageName: String) : SwitchOff

    /** App-list hiding for every app that has it on. */
    public data object HideAllApps : SwitchOff

    /** Hiding this module from other apps. */
    public data object SelfHide : SwitchOff
}

/**
 * The one-tap way out of an overlap with one module: the switches of this module that conflict
 * with it, and nothing else. Only what [OurSide] has on is ever named. Pure.
 */
public object ConflictFix {
    private const val SUSPECT = OverlapTarget.SUSPECT_PREFIX

    /** What to turn off for a module of [scope] overlapping in [areas]; empty when nothing of ours is on there. */
    public fun of(scope: DeclaredScope, areas: Collection<OverlapArea>, ours: OurSide): List<SwitchOff> =
        switchesOf(areas.flatMap { OverlapTargets.conflicting(scope, it, ours) })

    /**
     * The [areas] where something of ours still conflicts with a module of [scope]: an area is
     * resolved once its fix ([of]) is empty, so turning off exactly what the fix offered resolves
     * it. An unknown scope counts as acting everywhere, so it is never resolved too early.
     */
    public fun unresolved(scope: DeclaredScope, areas: Collection<OverlapArea>, ours: OurSide): List<OverlapArea> =
        areas.filter { of(scope, listOf(it), ours).isNotEmpty() }

    /**
     * [targets] as distinct switches. App-list hiding on system_server stands for every hiding app
     * ([SwitchOff.HideAllApps], which then replaces the per-app ones); hiding this module is only
     * named on system_server.
     */
    public fun switchesOf(targets: List<OverlapTarget>): List<SwitchOff> {
        val found = LinkedHashSet<SwitchOff>()
        targets.forEach { target ->
            target.rules.filter { !it.isProtectedAppRule }.forEach { found += SwitchOff.BuiltInRule(it.id) }
            target.options.forEach { id -> switchOf(target.packageName, id)?.let(found::add) }
        }
        if (SwitchOff.HideAllApps in found) found.removeAll { it is SwitchOff.HideApps }
        return found.toList()
    }

    private fun switchOf(pkg: String, id: String): SwitchOff? = when {
        pkg == Catalog.SYSTEM_SCOPE -> when (id) {
            OverlapTarget.HIDE_APPS -> SwitchOff.HideAllApps
            OverlapTarget.HIDE_SELF -> SwitchOff.SelfHide
            else -> null
        }

        id == OverlapTarget.HIDE_APPS -> SwitchOff.HideApps(pkg)

        id == OverlapTarget.HIDE_SELF -> null

        id.startsWith(SUSPECT) -> SwitchOff.Suspect(pkg, id.removePrefix(SUSPECT))

        id in Catalog.protectedAppRuleIds -> SwitchOff.AppRule(pkg, id)

        else -> SwitchOff.Sdk(pkg, id)
    }
}
