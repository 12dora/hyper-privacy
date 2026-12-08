package io.github.hyperprivacy.core.health

import io.github.hyperprivacy.core.status.HookState

/**
 * What this device remembers about a rule (or a sink) in one package, across boots and app
 * updates. It separates "this app never shipped the target" ([Health.NOT_APPLICABLE]) from "the
 * target went away" ([Health.BROKEN]), and gives the version reference for [Health.NEEDS_REVIEW]
 * on devices other than the surveyed one.
 *
 * @property firstActiveAt wall-clock millis of the first ACTIVE report seen here; `null` if the
 *   rule was never active in this package on this device.
 * @property lastActiveVersion app versionCode at the latest ACTIVE report; `null` if never active
 *   or the version was unknown every time.
 * @property lastActiveVersionSince wall-clock millis of the first ACTIVE report with
 *   [lastActiveVersion]: since when the installed build has been running with the rule active
 *   (the start of the [Health.IDLE] clock after an app update); `null` if unknown (rows stored
 *   before it was tracked, or the version was never known).
 *   A process of the old build reporting after the new one restarts it, which only delays
 *   [Health.IDLE].
 */
public data class ActivationHistory(
    val firstActiveAt: Long? = null,
    val lastActiveVersion: Long? = null,
    val lastActiveVersionSince: Long? = null,
) {
    public val everActive: Boolean get() = firstActiveAt != null

    /**
     * The history after a report of [state] received at [at] from an app running [versionCode].
     * MISSED never erases history. An ACTIVE report with an unknown version keeps the last known one
     * and its [lastActiveVersionSince]; one with a new version restarts [lastActiveVersionSince] at
     * [at], one with the same version keeps it.
     */
    public fun record(state: HookState, at: Long, versionCode: Long?): ActivationHistory = when {
        state != HookState.ACTIVE -> this
        versionCode == null || versionCode == lastActiveVersion -> copy(firstActiveAt = firstActiveAt ?: at)
        else -> ActivationHistory(firstActiveAt ?: at, versionCode, lastActiveVersionSince = at)
    }

    public companion object {
        public val NEVER: ActivationHistory = ActivationHistory()

        /**
         * History for a row stored before history was tracked. An ACTIVE row proves activation
         * (since [activeSince], else [reportedAt]); a MISSED row proves nothing, so it reads as never
         * active. The version (and since when it ran) is unknown either way and is filled in by the
         * next ACTIVE report.
         */
        public fun fromLegacy(state: HookState, activeSince: Long?, reportedAt: Long): ActivationHistory =
            if (state == HookState.ACTIVE) ActivationHistory(firstActiveAt = activeSince ?: reportedAt) else NEVER
    }
}
