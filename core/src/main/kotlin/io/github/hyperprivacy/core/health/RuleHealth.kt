package io.github.hyperprivacy.core.health

import io.github.hyperprivacy.core.rule.Rule
import io.github.hyperprivacy.core.rule.RuleKind
import io.github.hyperprivacy.core.status.HookState
import java.util.concurrent.TimeUnit

/**
 * Everything known about one rule in one target package. All timestamps are wall-clock millis.
 *
 * @property ruleState latest reported install state of the rule; ignored unless [ruleReportedAt]
 *   is from the current boot.
 * @property sinkStates install state of each network sink in this package, **current boot only**
 *   (the caller filters out older reports).
 * @property lastProcessSeenAt latest evidence that a process of this package was alive (process
 *   start or a report from it).
 * @property activeSince when the rule was first reported ACTIVE in this package (reset after a
 *   MISSED report); the start of the idle clock when nothing was ever blocked.
 * @property lastHitAt when the rule last blocked something in this package.
 * @property enabled whether the user has the rule switched on; a disabled rule cannot be idle.
 * @property onSurveyedDevice whether this device and ROM build are the ones [baselineVersionCode]
 *   was surveyed on (see `Baseline.isSurveyed`); elsewhere the baseline says nothing and
 *   [history] is the version reference.
 * @property history whether the rule was ever active in this package on this device, and with
 *   which app version last.
 * @property sinksEverActive sinks of this package that were ACTIVE at least once on this device.
 * @property targetRemoved the installed version provably no longer ships the target: for a METHOD
 *   rule, a complete scan of the package's APKs and shared libraries found no type in the Java
 *   package of the hooked class (see [TargetPresence]). `false` when unknown; callers check it
 *   only for would-be [Health.BROKEN] and [Health.NEEDS_REVIEW] results.
 */
public data class HealthSignals(
    val installed: Boolean,
    val currentVersionCode: Long? = null,
    val baselineVersionCode: Long? = null,
    val onSurveyedDevice: Boolean = false,
    val history: ActivationHistory = ActivationHistory.NEVER,
    val ruleState: HookState? = null,
    val ruleReportedAt: Long? = null,
    val sinkStates: Map<String, HookState> = emptyMap(),
    val sinksEverActive: Set<String> = emptySet(),
    val lastProcessSeenAt: Long? = null,
    val activeSince: Long? = null,
    val lastHitAt: Long? = null,
    val enabled: Boolean = true,
    val targetRemoved: Boolean = false,
)

/** Evaluation time ([now]) and the wall-clock time of the current boot ([bootAt]). */
public data class HealthClock(val now: Long, val bootAt: Long)

/**
 * Decides whether a rule may be stale in one package. Pure; see [evaluate] for the precedence.
 *
 * Sink names follow the status contract: `dns` and `tls` are host sinks, `url.*` are HTTP-client
 * sinks.
 */
public object RuleHealth {
    /** Days without a block, while the app keeps running, after which a rule counts as [Health.IDLE]. */
    public const val IDLE_DAYS: Long = 7

    /** [IDLE_DAYS] in millis. */
    public val IDLE_WINDOW_MS: Long = TimeUnit.DAYS.toMillis(IDLE_DAYS)

    private const val SINK_DNS = "dns"
    private const val SINK_TLS = "tls"
    private const val URL_SINK_PREFIX = "url."

    /** Kinds whose silence is meaningful: FIREWALL never reports hits, IDENTIFIER depends on third-party callers. */
    private val IDLE_KINDS = setOf(RuleKind.DOMAIN, RuleKind.URL, RuleKind.METHOD)

    public fun evaluate(rule: Rule, signals: HealthSignals, clock: HealthClock): Health =
        evaluate(rule.kind, signals, clock, idleApplies = !rule.preventive)

    /**
     * First match wins:
     * 1. [Health.NOT_INSTALLED];
     * 2. [Health.NOT_APPLICABLE]: the vendor removed the target from the installed version
     *    ([HealthSignals.targetRemoved]) and the rule did not report ACTIVE this boot (a live
     *    ACTIVE report always wins over the scan); nothing is left to block, after a reboot too;
     * 3. [Health.BROKEN]: the target is missing this boot (the rule reported MISSED, or for
     *    DOMAIN/URL every relevant sink reported this boot is MISSED) and it was active here
     *    before (see [wasActive]): it was renamed, moved or reshaped, so the rule needs fixing;
     * 4. [Health.NOT_APPLICABLE]: the target is missing this boot and never was active here;
     * 5. [Health.NEEDS_REVIEW]: the installed version and the [reviewReference] are known and differ,
     *    and the rule has not been ACTIVE with the installed version here (see [versionChanged]);
     * 6. [Health.NOT_RUN]: nothing from this package since boot;
     * 7. [Health.IDLE]: see [isIdle]; never when [idleApplies] is false ([Rule.preventive] rules);
     * 8. [Health.OK].
     */
    public fun evaluate(
        kind: RuleKind,
        signals: HealthSignals,
        clock: HealthClock,
        idleApplies: Boolean = true,
    ): Health {
        val ruleState = signals.ruleState.takeIf { isThisBoot(signals.ruleReportedAt, clock) }
        val missing = ruleState == HookState.MISSED || allSinksMissed(kind, signals.sinkStates)
        return when {
            !signals.installed -> Health.NOT_INSTALLED
            signals.targetRemoved && ruleState != HookState.ACTIVE -> Health.NOT_APPLICABLE
            missing && wasActive(kind, signals) -> Health.BROKEN
            missing -> Health.NOT_APPLICABLE
            versionChanged(signals) -> Health.NEEDS_REVIEW
            ruleState == null && !isThisBoot(signals.lastProcessSeenAt, clock) -> Health.NOT_RUN
            idleApplies && ruleState == HookState.ACTIVE && isIdle(kind, signals, clock) -> Health.IDLE
            else -> Health.OK
        }
    }

    /** Evaluates every package of [rule]; [signals] returns the inputs for one package. */
    public fun evaluateAll(rule: Rule, clock: HealthClock, signals: (String) -> HealthSignals): Map<String, Health> =
        rule.packages.sorted().associateWith { evaluate(rule, signals(it), clock) }

    /**
     * An enabled, ACTIVE rule of a kind in [IDLE_KINDS] whose package was seen within the idle
     * window, and which has not blocked anything for at least the window since it last blocked
     * (or, if it never did, since it became active). A clock that went backwards never yields idle.
     */
    private fun isIdle(kind: RuleKind, signals: HealthSignals, clock: HealthClock): Boolean {
        if (kind !in IDLE_KINDS || !signals.enabled) return false
        val seenAt = signals.lastProcessSeenAt ?: signals.ruleReportedAt ?: return false
        if (clock.now - seenAt > IDLE_WINDOW_MS) return false
        val quietSince = listOfNotNull(signals.lastHitAt, signals.activeSince).maxOrNull() ?: return false
        return clock.now - quietSince >= IDLE_WINDOW_MS
    }

    private fun isThisBoot(at: Long?, clock: HealthClock): Boolean = at != null && at >= clock.bootAt

    /**
     * The version the installed one is compared with: the surveyed baseline on the surveyed device
     * and ROM build, else the version this rule was last ACTIVE with on this device. In the latter
     * case every ACTIVE report refreshes the reference, so a difference means no process of the
     * installed version has shown the rule active yet; once one does, the review clears itself.
     */
    public fun reviewReference(signals: HealthSignals): Long? =
        if (signals.onSurveyedDevice) signals.baselineVersionCode else signals.history.lastActiveVersion

    /**
     * The installed version differs from the [reviewReference] and the rule was not yet ACTIVE with
     * it here. On the surveyed device the baseline is the reference, but an ACTIVE report from the
     * installed version ([ActivationHistory.lastActiveVersion]) settles the review there too, so
     * it never sticks once the new version has run with the rule active.
     */
    private fun versionChanged(signals: HealthSignals): Boolean {
        val current = signals.currentVersionCode ?: return false
        if (signals.history.lastActiveVersion == current) return false
        val reference = reviewReference(signals) ?: return false
        return current != reference
    }

    /** The rule, or (DOMAIN/URL) one of its relevant sinks, was ACTIVE in this package on this device before. */
    private fun wasActive(kind: RuleKind, signals: HealthSignals): Boolean =
        signals.history.everActive || signals.sinksEverActive.any { isRelevantSink(kind, it) }

    private fun allSinksMissed(kind: RuleKind, sinks: Map<String, HookState>): Boolean {
        val relevant = sinks.filterKeys { isRelevantSink(kind, it) }.values
        return relevant.isNotEmpty() && relevant.all { it == HookState.MISSED }
    }

    private fun isRelevantSink(kind: RuleKind, sink: String): Boolean = when (kind) {
        RuleKind.DOMAIN -> sink == SINK_DNS || sink == SINK_TLS || sink.startsWith(URL_SINK_PREFIX)
        RuleKind.URL -> sink.startsWith(URL_SINK_PREFIX)
        else -> false
    }
}
