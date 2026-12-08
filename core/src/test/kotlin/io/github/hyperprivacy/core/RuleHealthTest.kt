package io.github.hyperprivacy.core

import io.github.hyperprivacy.core.health.ActivationHistory
import io.github.hyperprivacy.core.health.Health
import io.github.hyperprivacy.core.health.HealthClock
import io.github.hyperprivacy.core.health.HealthSignals
import io.github.hyperprivacy.core.health.RuleHealth
import io.github.hyperprivacy.core.rule.Catalog
import io.github.hyperprivacy.core.rule.RuleKind
import io.github.hyperprivacy.core.status.HookState
import io.github.hyperprivacy.core.status.HookState.ACTIVE
import io.github.hyperprivacy.core.status.HookState.MISSED
import org.junit.jupiter.api.Test
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals

class RuleHealthTest {
    private val day = TimeUnit.DAYS.toMillis(1)
    private val minute = TimeUnit.MINUTES.toMillis(1)
    private val hour = TimeUnit.HOURS.toMillis(1)
    private val window = RuleHealth.IDLE_WINDOW_MS
    private val boot = 1_000 * day
    private val now = boot + 20 * day
    private val clock = HealthClock(now = now, bootAt = boot)

    /** Long-running boot, for cases about the "seen within the window" edge. */
    private val longBoot = HealthClock(now = now, bootAt = now - 4 * window)

    private val na = Health.NOT_APPLICABLE
    private val d = RuleKind.DOMAIN
    private val u = RuleKind.URL
    private val m = RuleKind.METHOD

    private val activeBefore = ActivationHistory(firstActiveAt = boot - day, lastActiveVersion = 100)

    /**
     * Healthy baseline: installed on the surveyed device, versions match, active here before and
     * ACTIVE this boot, seen just now, hit recently.
     */
    private val h = HealthSignals(
        installed = true,
        currentVersionCode = 100,
        baselineVersionCode = 100,
        onSurveyedDevice = true,
        history = activeBefore,
        ruleState = ACTIVE,
        ruleReportedAt = now - 1,
        lastProcessSeenAt = now - 1,
        activeSince = boot + 1,
        lastHitAt = now - day,
    )

    private data class Case(
        val name: String,
        val kind: RuleKind,
        val signals: HealthSignals,
        val expected: Health,
        val clock: HealthClock? = null,
    )

    /** A busy channel: blocked [BUSY_HITS] times over the 30 days before its last block. */
    private fun busyHistory(lastHitAt: Long, version: Long, since: Long?) = ActivationHistory(
        firstActiveAt = lastHitAt - 30 * day,
        lastActiveVersion = version,
        lastActiveVersionSince = since,
    )

    /**
     * A busy channel blocked here while build 100 ran until a minute before the app updated to 200,
     * which has run with the rule ACTIVE for [quietFor] without a block here or in any other
     * package of the rule.
     */
    private fun quiet(quietFor: Long) = h.copy(
        currentVersionCode = 200,
        history = busyHistory(now - quietFor - minute, version = 200, since = now - quietFor),
        totalHits = BUSY_HITS,
        lastHitAt = now - quietFor - minute,
        lastHitVersion = 100,
        ruleLastHitAt = now - quietFor - minute,
        activeSince = now - quietFor - 2 * day,
    )

    private fun sinks(vararg pairs: Pair<String, HookState>) = h.copy(sinkStates = mapOf(*pairs))

    /** Same package, but nothing was ever active here on this device. */
    private val neverActive = h.copy(history = ActivationHistory.NEVER, ruleState = null, ruleReportedAt = null)

    private val notInstalledCases = listOf(
        Case("not installed wins", d, h.copy(installed = false, ruleState = MISSED), Health.NOT_INSTALLED),
        Case("not installed, nothing known", RuleKind.FIREWALL, HealthSignals(installed = false), Health.NOT_INSTALLED),
    )

    private val brokenCases = listOf(
        Case("missed this boot", m, h.copy(ruleState = MISSED), Health.BROKEN),
        Case("missed exactly at boot", m, h.copy(ruleState = MISSED, ruleReportedAt = boot), Health.BROKEN),
        Case(
            "missed before boot is stale",
            m,
            h.copy(ruleState = MISSED, ruleReportedAt = boot - 1, lastProcessSeenAt = boot - 1),
            Health.NOT_RUN,
        ),
        Case("broken beats version change", m, h.copy(ruleState = MISSED, currentVersionCode = 200), Health.BROKEN),
        Case("broken beats idle", d, quiet(window).copy(ruleState = MISSED), Health.BROKEN),
        Case("domain: all sinks missed", d, sinks("dns" to MISSED, "tls" to MISSED, "url.ok" to MISSED), Health.BROKEN),
        Case("domain: one sink active", d, sinks("dns" to MISSED, "tls" to ACTIVE, "url.okhttp" to MISSED), Health.OK),
        Case("domain: unrelated sink", d, sinks("dns" to MISSED, "tls" to MISSED, "id.miui" to ACTIVE), Health.BROKEN),
        Case("url: all url sinks missed", u, sinks("url.java" to MISSED, "dns" to ACTIVE), Health.BROKEN),
        Case("url: one url sink active", u, sinks("url.java" to ACTIVE, "url.okhttp" to MISSED), Health.OK),
        Case("url: no url sink reported", u, sinks("dns" to MISSED), Health.OK),
        Case(
            "domain: webview sink active",
            d,
            sinks("dns" to MISSED, "tls" to MISSED, "url.webview" to ACTIVE),
            Health.OK,
        ),
        Case("url: webview sink active", u, sinks("url.okhttp" to MISSED, "url.webview" to ACTIVE), Health.OK),
        Case("method ignores sinks", m, sinks("dns" to MISSED, "url.java" to MISSED), Health.OK),
        Case(
            "domain: sinks missed, one was active before",
            d,
            neverActive.copy(sinkStates = mapOf("dns" to MISSED, "tls" to MISSED), sinksEverActive = setOf("tls")),
            Health.BROKEN,
        ),
    )

    private val notApplicableCases = listOf(
        Case("method class absent, never active", m, neverActive.copy(ruleState = MISSED, ruleReportedAt = now), na),
        Case(
            "not applicable beats version change",
            m,
            neverActive.copy(ruleState = MISSED, ruleReportedAt = now, currentVersionCode = 200),
            na,
        ),
        Case(
            "never active, stale miss is just not run",
            m,
            neverActive.copy(ruleState = MISSED, ruleReportedAt = boot - 1, lastProcessSeenAt = boot - 1),
            Health.NOT_RUN,
        ),
        Case(
            "firewall never eligible",
            RuleKind.FIREWALL,
            neverActive.copy(ruleState = MISSED, ruleReportedAt = now),
            na,
        ),
        Case(
            "domain: no sink ever active",
            d,
            neverActive.copy(sinkStates = mapOf("dns" to MISSED, "tls" to MISSED)),
            na,
        ),
        Case(
            "domain: only an unrelated sink was active",
            d,
            neverActive.copy(sinkStates = mapOf("dns" to MISSED), sinksEverActive = setOf("id.miui")),
            na,
        ),
        Case(
            "url: only a host sink was active",
            u,
            neverActive.copy(sinkStates = mapOf("url.java" to MISSED), sinksEverActive = setOf("dns")),
            na,
        ),
        Case(
            "not installed beats not applicable",
            m,
            neverActive.copy(installed = false, ruleState = MISSED),
            Health.NOT_INSTALLED,
        ),
    )

    /** The vendor removed the target from the installed version ([HealthSignals.targetRemoved]). */
    private val removedCases = listOf(
        Case("missed, target removed", m, h.copy(ruleState = MISSED, targetRemoved = true), na),
        Case("missed, code still shipped", m, h.copy(ruleState = MISSED, targetRemoved = false), Health.BROKEN),
        Case(
            "removed in an update, other device",
            m,
            h.copy(onSurveyedDevice = false, currentVersionCode = 101, ruleState = MISSED, targetRemoved = true),
            na,
        ),
        Case(
            "removed, never active",
            m,
            neverActive.copy(ruleState = MISSED, ruleReportedAt = now, targetRemoved = true),
            na,
        ),
        Case("removed but hooked this boot", m, h.copy(targetRemoved = true), Health.OK),
        Case(
            "removed stays not applicable after a reboot",
            m,
            h.copy(ruleState = MISSED, ruleReportedAt = boot - 1, lastProcessSeenAt = boot - 1, targetRemoved = true),
            na,
        ),
        Case(
            "removed beats a pending review",
            m,
            h.copy(
                onSurveyedDevice = false,
                currentVersionCode = 101,
                ruleReportedAt = boot - 1,
                lastProcessSeenAt = boot - 1,
                targetRemoved = true,
            ),
            na,
        ),
        Case(
            "removed, but active this boot with a new version: the live report wins",
            m,
            h.copy(currentVersionCode = 101, targetRemoved = true),
            Health.NEEDS_REVIEW,
        ),
        Case(
            "not installed beats removed",
            m,
            h.copy(installed = false, ruleState = MISSED, targetRemoved = true),
            Health.NOT_INSTALLED,
        ),
    )

    private val reviewCases = listOf(
        Case("version upgraded", d, h.copy(currentVersionCode = 101), Health.NEEDS_REVIEW),
        Case("version downgraded", d, h.copy(currentVersionCode = 99), Health.NEEDS_REVIEW),
        Case(
            "version changed, not run",
            RuleKind.FIREWALL,
            HealthSignals(installed = true, currentVersionCode = 2, baselineVersionCode = 1, onSurveyedDevice = true),
            Health.NEEDS_REVIEW,
        ),
        Case("no baseline", d, h.copy(currentVersionCode = 5, baselineVersionCode = null), Health.OK),
        Case("unknown current version", d, h.copy(currentVersionCode = null), Health.OK),
        Case("version change beats idle", d, quiet(window).copy(currentVersionCode = 1), Health.NEEDS_REVIEW),
        Case(
            "surveyed device: active with the installed version settles the review",
            d,
            h.copy(currentVersionCode = 200, history = activeBefore.copy(lastActiveVersion = 200)),
            Health.OK,
        ),
        Case(
            "surveyed device: settled even before this boot's report",
            m,
            h.copy(
                currentVersionCode = 200,
                history = activeBefore.copy(lastActiveVersion = 200),
                ruleReportedAt = boot - 1,
                lastProcessSeenAt = boot - 1,
            ),
            Health.NOT_RUN,
        ),
        Case(
            "surveyed device: active only with another version",
            d,
            h.copy(currentVersionCode = 200, history = activeBefore.copy(lastActiveVersion = 150)),
            Health.NEEDS_REVIEW,
        ),
        Case(
            "surveyed device: never active, baseline differs",
            d,
            neverActive.copy(currentVersionCode = 200),
            Health.NEEDS_REVIEW,
        ),
    )

    /** Any other device: the baseline (100) means nothing, the version last seen active does. */
    private val elsewhere = h.copy(
        onSurveyedDevice = false,
        currentVersionCode = 300,
        history = activeBefore.copy(lastActiveVersion = 300),
    )

    private val historyReviewCases = listOf(
        Case("other device, active with this version", d, elsewhere, Health.OK),
        Case(
            "updated, not yet active with the new version",
            m,
            elsewhere.copy(currentVersionCode = 301, ruleReportedAt = boot - 1, lastProcessSeenAt = boot - 1),
            Health.NEEDS_REVIEW,
        ),
        Case(
            "updated, old process still reported active",
            m,
            elsewhere.copy(currentVersionCode = 301),
            Health.NEEDS_REVIEW,
        ),
        Case(
            "updated, then missed: broken",
            m,
            elsewhere.copy(currentVersionCode = 301, ruleState = MISSED),
            Health.BROKEN,
        ),
        Case("downgraded", d, elsewhere.copy(currentVersionCode = 299), Health.NEEDS_REVIEW),
        Case(
            "no history version yet",
            d,
            elsewhere.copy(history = activeBefore.copy(lastActiveVersion = null)),
            Health.OK,
        ),
        Case(
            "never active, no history",
            d,
            neverActive.copy(onSurveyedDevice = false, currentVersionCode = 300),
            Health.OK,
        ),
        Case("unknown installed version", d, elsewhere.copy(currentVersionCode = null), Health.OK),
    )

    private val notRunCases = listOf(
        Case("installed, never reported", d, HealthSignals(installed = true), Health.NOT_RUN),
        Case(
            "only previous boot",
            d,
            h.copy(ruleReportedAt = boot - day, lastProcessSeenAt = boot - day),
            Health.NOT_RUN,
        ),
        Case("process seen, no rule state", d, h.copy(ruleState = null, ruleReportedAt = null), Health.OK),
        Case(
            "firewall reported by system_server",
            RuleKind.FIREWALL,
            h.copy(lastProcessSeenAt = null, lastHitAt = null),
            Health.OK,
        ),
    )

    private val idleCases = listOf(
        Case("domain: updated build quiet exactly the window", d, quiet(window), Health.IDLE),
        Case("updated build quiet 1 ms short", d, quiet(window - 1), Health.OK),
        Case("url quiet", u, quiet(window + day), Health.IDLE),
        Case("method quiet", m, quiet(window + day), Health.IDLE),
        Case("firewall exempt", RuleKind.FIREWALL, quiet(window + day), Health.OK),
        Case("identifier exempt", RuleKind.IDENTIFIER, quiet(window + day), Health.OK),
        Case("disabled never idle", d, quiet(window + day).copy(enabled = false), Health.OK),
        Case(
            "never blocked here: the app does not use the channel",
            d,
            quiet(3 * window).copy(lastHitAt = null, lastHitVersion = null, ruleLastHitAt = null),
            Health.OK,
        ),
        Case("blocked with the installed version", d, quiet(3 * window).copy(lastHitVersion = 200), Health.OK),
        Case(
            "never updated, quiet for long",
            d,
            h.copy(lastHitAt = now - 3 * window, lastHitVersion = 100, totalHits = BUSY_HITS),
            Health.OK,
        ),
        Case("rare channel: hit once, then updated", d, quiet(3 * window).copy(totalHits = 1), Health.OK),
        Case(
            "rare channel: 5 hits over 12 days, then updated and quiet for 8 days",
            d,
            quiet(window + day).copy(
                history = ActivationHistory(now - window - 2 * day - 12 * day, 200, now - window - day),
                totalHits = 5,
            ),
            Health.OK,
        ),
        Case(
            "rare channel quiet long enough to be unusual",
            d,
            quiet(3 * window).copy(
                history = ActivationHistory(now - 3 * window - day - 12 * day, 200, now - 3 * window),
                totalHits = 5,
            ),
            Health.IDLE,
        ),
        Case(
            "one-shot channel: a single hit right after activation",
            d,
            quiet(window).copy(history = ActivationHistory(now - window - day, 200, now - window), totalHits = 1),
            Health.OK,
        ),
        Case(
            "a burst right after activation counts over at least the window",
            d,
            quiet(window).copy(history = ActivationHistory(now - window - day, 200, now - window), totalHits = 4),
            Health.OK,
        ),
        Case(
            "a burst of the expected hits right after activation",
            d,
            quiet(window).copy(
                history = ActivationHistory(now - window - day, 200, now - window),
                totalHits = RuleHealth.IDLE_EXPECTED_HITS,
            ),
            Health.IDLE,
        ),
        Case(
            "first activation unknown: no usual rate",
            d,
            quiet(3 * window).let { it.copy(history = it.history.copy(firstActiveAt = null)) },
            Health.OK,
        ),
        Case("hit version unknown (legacy row)", d, quiet(3 * window).copy(lastHitVersion = null), Health.OK),
        Case("installed version unknown", d, quiet(3 * window).copy(currentVersionCode = null), Health.OK),
        Case(
            "installed build not yet active with the rule",
            d,
            quiet(3 * window).copy(
                baselineVersionCode = 200,
                history = busyHistory(now - 3 * window - day, version = 150, since = now - 3 * window),
            ),
            Health.OK,
        ),
        Case(
            "new build active for less than the window",
            d,
            quiet(window - 1).copy(
                history = busyHistory(now - window - minute, version = 200, since = now - window + 1),
            ),
            Health.OK,
        ),
        Case(
            "since when the new build runs is unknown",
            d,
            quiet(window).copy(history = busyHistory(now - window - minute, version = 200, since = null)),
            Health.OK,
        ),
        Case(
            "busy channel went quiet on the old build before the update",
            d,
            quiet(window).copy(
                history = ActivationHistory(now - 24 * day, 200, now - window),
                totalHits = 200,
                lastHitAt = now - 17 * day,
                ruleLastHitAt = now - 17 * day,
                activeSince = now - 24 * day,
            ),
            Health.OK,
        ),
        Case(
            "busy channel left unused overnight before the update",
            d,
            quiet(window).copy(
                history = busyHistory(now - window - 20 * hour, version = 200, since = now - window),
                lastHitAt = now - window - 20 * hour,
                ruleLastHitAt = now - window - 20 * hour,
            ),
            Health.IDLE,
        ),
        Case(
            "busy channel updated right after its last block",
            d,
            quiet(window).copy(
                history = ActivationHistory(now - window - minute - window, 200, now - window),
                totalHits = 200,
                activeSince = now - window - minute - window,
            ),
            Health.IDLE,
        ),
        Case("still blocks in another package", d, quiet(3 * window).copy(ruleLastHitAt = now - day), Health.OK),
        Case("blocked elsewhere a window ago", d, quiet(3 * window).copy(ruleLastHitAt = now - window), Health.IDLE),
        Case("re-activated recently", d, quiet(3 * window).copy(activeSince = now - day), Health.OK),
        Case(
            "other device: blocked in 299, quiet in 300",
            d,
            elsewhere.copy(
                history = busyHistory(now - window - minute, version = 300, since = now - window),
                totalHits = BUSY_HITS,
                lastHitAt = now - window - minute,
                lastHitVersion = 299,
                ruleLastHitAt = now - window - minute,
                activeSince = now - 2 * window,
            ),
            Health.IDLE,
        ),
        Case(
            "process not seen within window",
            d,
            quiet(3 * window).copy(lastProcessSeenAt = now - window - 1, ruleReportedAt = now - window - 1),
            Health.OK,
            longBoot,
        ),
        Case(
            "process seen exactly at window edge",
            d,
            quiet(3 * window).copy(lastProcessSeenAt = now - window, ruleReportedAt = now - window),
            Health.IDLE,
            longBoot,
        ),
        Case(
            "clock went backwards",
            d,
            quiet(3 * window).copy(
                history = busyHistory(now - 3 * window - day, version = 200, since = now + window),
            ),
            Health.OK,
        ),
        Case("hit in the future", d, quiet(3 * window).copy(lastHitAt = now + window), Health.OK),
        Case("seen in the future", d, quiet(window).copy(lastProcessSeenAt = now + day), Health.IDLE),
    )

    @Test
    fun `evaluation table`() {
        val all = notInstalledCases + brokenCases + notApplicableCases + removedCases + reviewCases +
            historyReviewCases +
            notRunCases + idleCases +
            Case("healthy", d, h, Health.OK)
        val failures = all.mapNotNull { case ->
            val actual = RuleHealth.evaluate(case.kind, case.signals, case.clock ?: clock)
            "${case.name}: expected ${case.expected}, got $actual".takeIf { actual != case.expected }
        }
        assertEquals(emptyList(), failures)
    }

    @Test
    fun `preventive rules are never idle`() {
        val preventive = Catalog.byId("httpdns.resolvers")!!
        assertEquals(true, preventive.preventive)
        assertEquals(Health.OK, RuleHealth.evaluate(preventive, quiet(window + day), clock))
        assertEquals(Health.IDLE, RuleHealth.evaluate(preventive.copy(preventive = false), quiet(window + day), clock))
    }

    @Test
    fun `worst picks the most urgent state`() {
        assertEquals(Health.NOT_INSTALLED, Health.worst(emptyList()))
        assertEquals(Health.OK, Health.worst(listOf(Health.NOT_INSTALLED, Health.NOT_RUN, Health.OK)))
        assertEquals(Health.IDLE, Health.worst(listOf(Health.OK, Health.IDLE)))
        assertEquals(Health.IDLE, Health.worst(listOf(Health.NEEDS_REVIEW, Health.IDLE)))
        assertEquals(Health.BROKEN, Health.worst(Health.entries))
        assertEquals(Health.OK, Health.worst(listOf(Health.NOT_APPLICABLE, Health.OK, Health.NOT_APPLICABLE)))
        assertEquals(Health.NOT_RUN, Health.worst(listOf(Health.NOT_APPLICABLE, Health.NOT_RUN)))
        assertEquals(Health.NOT_APPLICABLE, Health.worst(listOf(Health.NOT_INSTALLED, Health.NOT_APPLICABLE)))
    }

    @Test
    fun `ui order of states`() {
        val expected = listOf(
            Health.BROKEN,
            Health.IDLE,
            Health.NEEDS_REVIEW,
            Health.OK,
            Health.NOT_RUN,
            Health.NOT_APPLICABLE,
            Health.NOT_INSTALLED,
        )
        assertEquals(expected, Health.entries)
    }

    @Test
    fun `evaluateAll covers every package`() {
        val rule = Catalog.rules.first { it.packages.size > 1 }
        val first = rule.packages.first()
        val result = RuleHealth.evaluateAll(rule, clock) { pkg -> if (pkg == first) h else HealthSignals(false) }
        assertEquals(rule.packages, result.keys)
        assertEquals(Health.OK, result.getValue(first))
        assertEquals(Health.NOT_INSTALLED, result.filterKeys { it != first }.values.first())
    }

    private companion object {
        /** Hundreds of blocks a day: silence for a week after an update is unusual. */
        const val BUSY_HITS = 10_000L
    }
}
