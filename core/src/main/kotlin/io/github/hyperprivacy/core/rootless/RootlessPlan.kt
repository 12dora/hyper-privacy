package io.github.hyperprivacy.core.rootless

import io.github.hyperprivacy.core.firewall.UidPolicy
import io.github.hyperprivacy.core.rule.Catalog
import io.github.hyperprivacy.core.rule.Rule
import io.github.hyperprivacy.core.rule.RuleKind

/**
 * Pure planning for rootless mode: which catalog FIREWALL targets to deny or allow, which shell
 * commands that takes given what the device reports, and what each rule's state then is.
 *
 * Stateless and idempotent: every run derives the desired state from the switches alone and
 * compares it with a fresh read-back, so nothing remembers what an earlier run did. It only ever
 * touches catalog FIREWALL targets, never a package that shares its uid ([UidPolicy]), puts
 * switched-off targets explicitly back to allowed, and never disables the chain (the module or the
 * ROM may use it too).
 */
public object RootlessPlan {
    /** The catalog FIREWALL rules, in catalog order: the only rules rootless mode applies. */
    public val RULES: List<Rule> by lazy { Catalog.rules.filter { it.kind == RuleKind.FIREWALL } }

    /** Every package rootless mode may ever send a command for. */
    public val TARGETS: Set<String> by lazy { RULES.flatMapTo(LinkedHashSet()) { it.packages } }

    /** Whether [packageName] is a valid catalog FIREWALL target (the remote service's allowlist). */
    public fun isTarget(packageName: String?): Boolean =
        ShellFirewall.isValidPackageName(packageName) && packageName in TARGETS

    /** What the package manager says about an installed target. */
    public data class PackageFacts(val uid: Int, val packagesSharingUid: Int)

    public enum class Eligibility {
        NOT_INSTALLED,

        /** Shares its uid, or is not an app uid: cutting it would cut others too, so never touched. */
        UNSUPPORTED,
        ELIGIBLE,
    }

    /** One target package and whether its network should be cut. */
    public data class Target(val packageName: String, val eligibility: Eligibility, val deny: Boolean) {
        val eligible: Boolean get() = eligibility == Eligibility.ELIGIBLE
    }

    /** Shell changes to make: enable the chain first, then set each package. */
    public data class Steps(val enableChain: Boolean, val changes: List<Change>) {
        val isEmpty: Boolean get() = !enableChain && changes.isEmpty()
    }

    public data class Change(val packageName: String, val allowed: Boolean)

    /** Per-rule outcome; mirrors the app's `RootlessRuleState`. */
    public enum class RuleState { NOT_INSTALLED, UNSUPPORTED, OFF, BLOCKED, PENDING }

    /** A rule is in force when rootless mode ([master]) and the rule's own switch are both on. */
    public fun isOn(master: Boolean, switchOn: Boolean): Boolean = master && switchOn

    /**
     * The desired state of every FIREWALL target in [rules] (other kinds are ignored). [isEnabled]
     * gives each rule's switch (stored value, else [Rule.defaultOn]); [facts] gives an installed
     * package's uid facts, `null` when not installed. A package targeted by several rules is cut
     * when any of them is on.
     */
    public fun targets(
        rules: List<Rule>,
        master: Boolean,
        isEnabled: (Rule) -> Boolean,
        facts: (String) -> PackageFacts?,
    ): List<Target> {
        val deny = LinkedHashMap<String, Boolean>()
        rules.filter { it.kind == RuleKind.FIREWALL }.forEach { rule ->
            val on = isOn(master, isEnabled(rule))
            rule.packages.forEach { pkg -> deny[pkg] = (deny[pkg] ?: false) || on }
        }
        return deny.map { (pkg, cut) ->
            val fact = facts(pkg)
            val eligibility = when {
                fact == null -> Eligibility.NOT_INSTALLED
                UidPolicy.refusal(fact.uid, fact.packagesSharingUid) != null -> Eligibility.UNSUPPORTED
                else -> Eligibility.ELIGIBLE
            }
            Target(pkg, eligibility, deny = cut && eligibility == Eligibility.ELIGIBLE)
        }
    }

    /**
     * Commands moving the device from [current] (read back per package) to [targets]. Only
     * eligible targets are touched; a package already in the wanted state is left alone. The chain
     * is enabled only when something is to be cut and it is not known to be enabled already.
     */
    public fun steps(targets: List<Target>, current: (String) -> Networking, chainEnabled: Boolean?): Steps {
        val changes = targets.filter { it.eligible }.mapNotNull { target ->
            val now = current(target.packageName)
            when {
                target.deny && now != Networking.DENIED -> Change(target.packageName, allowed = false)
                !target.deny && now != Networking.ALLOWED -> Change(target.packageName, allowed = true)
                else -> null
            }
        }
        val needsChain = targets.any { it.deny } && chainEnabled != true
        return Steps(enableChain = needsChain, changes = changes)
    }

    /**
     * The state of [rule] given whether it is in force ([on], see [isOn]), the [targets] computed
     * for the same switches, the read-back [current] state and whether the chain is enabled.
     * BLOCKED needs every eligible target verified as denied with the chain enabled.
     */
    public fun ruleState(
        rule: Rule,
        on: Boolean,
        targets: List<Target>,
        current: (String) -> Networking,
        chainEnabled: Boolean?,
    ): RuleState {
        val own = targets.filter { it.packageName in rule.packages }
        val eligible = own.filter { it.eligible }
        return when {
            eligible.isEmpty() && own.all { it.eligibility == Eligibility.NOT_INSTALLED } -> RuleState.NOT_INSTALLED
            eligible.isEmpty() -> RuleState.UNSUPPORTED
            !on -> RuleState.OFF
            chainEnabled == true && eligible.all { current(it.packageName) == Networking.DENIED } -> RuleState.BLOCKED
            else -> RuleState.PENDING
        }
    }
}
