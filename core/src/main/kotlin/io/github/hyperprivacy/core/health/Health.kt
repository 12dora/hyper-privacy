package io.github.hyperprivacy.core.health

/**
 * Whether a rule still matches its target app, from most to least urgent: states the user can act
 * on ([BROKEN], [IDLE]) come before [NEEDS_REVIEW], which settles itself once the app runs.
 * Declaration order is the aggregation order: across a rule's packages the first (most urgent)
 * state wins, so a rule that is [OK] in one app and [NOT_APPLICABLE] in another is [OK] overall.
 */
public enum class Health {
    /**
     * The enforcement point was not found in a process that ran this boot, although the rule was
     * active in this package on this device before and its code is still shipped: the vendor
     * changed the interface.
     */
    BROKEN,

    /**
     * The rule blocked something in this package up to an app update, and the new build has run
     * with the rule hooked for [RuleHealth.IDLE_DAYS] days without a block here or in any other
     * package of the rule, and the silence is unusual for the channel's past rate: the vendor may
     * have moved the reporting channel.
     */
    IDLE,

    /**
     * The app version differs from the reference (the surveyed baseline on the surveyed device,
     * else the version the rule was last active with here) and the rule has not been active with
     * this version here yet; the rule may need re-checking.
     */
    NEEDS_REVIEW,

    /** Hooked; nothing suggests the rule is stale. */
    OK,

    /** Installed, but no process has reported since boot. */
    NOT_RUN,

    /**
     * The target class or sink does not exist in this package on this device: this app (or this
     * model's build of it) never shipped what the rule targets, or the installed version removed
     * it (see [HealthSignals.targetRemoved]). Never needs attention.
     */
    NOT_APPLICABLE,

    /** The target app is not installed. */
    NOT_INSTALLED,
    ;

    public companion object {
        /** The most urgent of [states]; [NOT_INSTALLED] when there are none. */
        public fun worst(states: Collection<Health>): Health = states.minOrNull() ?: NOT_INSTALLED
    }
}
