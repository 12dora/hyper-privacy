package io.github.hyperprivacy.ui.apps

import io.github.hyperprivacy.core.rule.Catalog
import io.github.hyperprivacy.core.scope.Protection
import io.github.hyperprivacy.core.scope.ScopeBatch
import io.github.hyperprivacy.core.scope.ScopeDecisions
import io.github.hyperprivacy.ui.ScopeBroker
import io.github.hyperprivacy.ui.ScopeResult
import io.github.libxposed.service.XposedService
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/**
 * Per-app LSPosed scope for tracker protection: which apps the module is injected into, requests
 * (only ever on a user tap) and removal when protection is turned off. Requires
 * `staticScope=false` in module.prop: with a static scope LSPosed refuses packages outside
 * scope.list.
 *
 * Requests go through the module-wide [ScopeBroker], which merges taps made close together (and the
 * catalog's requests) into one LSPosed notification and re-sends whatever is still waiting when more
 * is asked for, so no app is silently dropped. Each answered request gives one message, whatever
 * the number of apps in it, shown by the broker ([ScopeBroker.messages]) merged with the catalog's.
 *
 * The scope is derived state: whether protection is on lives only in the remote preferences, and
 * [protection] reads them (tri-state: an unreadable preference is [Protection.UNKNOWN] and never
 * removes anything). Every answer from LSPosed, however late (after the request timed out, or
 * after protection was turned off and on again), re-reads the scope and is decided per app from
 * the state at that moment ([ScopeDecisions.onAnswer]): an app whose protection is definitely off
 * is taken back out. State is confined to the broker's worker.
 */
internal class ScopeRequests(
    private val broker: ScopeBroker,
    private val service: () -> XposedService?,
    private val protection: (String) -> Protection,
    onChange: () -> Unit,
) {
    /** Never emits: outcomes are merged and shown from [ScopeBroker.messages]. Kept for the Apps model. */
    val messages: Flow<ScopeResult> = emptyFlow()

    /** Packages in the module scope as last read successfully; empty until then. */
    var granted: Set<String> = emptySet()
        private set

    /** Whether [granted] comes from a successful read. */
    private var known = false

    init {
        broker.register(ScopeBroker.Client.TRACKER, onChange, ::onAnswer)
    }

    /**
     * Packages in a request not answered and not timed out yet. A timed-out request still applies a
     * late approval, but its apps can be asked for again (re-sent with everything still waiting).
     */
    val requesting: Set<String> get() = broker.requesting(ScopeBroker.Client.TRACKER)

    /**
     * Re-reads the scope; a failed read keeps the previous answer. Apps found in it (e.g. added in
     * the LSPosed manager) are no longer asked for: not re-sent, and no answer reported for them.
     */
    fun check() {
        val read = service()?.let { runCatching { it.scope.toSet() }.getOrNull() } ?: return
        granted = read
        known = true
        broker.remove(ScopeBroker.Client.TRACKER, read)
    }

    /**
     * Takes every app in [candidates] (the listed user apps) whose protection is definitely off
     * back out of the scope, e.g. one left behind by a request approved after protection was turned
     * off. Apps whose protection cannot be read right now stay.
     */
    fun reconcile(candidates: Collection<String>) {
        if (!known) return
        val open = requesting
        val stale = candidates.filter { it in granted && it !in open && ScopeDecisions.shouldRemove(protection(it)) }
        if (stale.isNotEmpty()) remove(stale)
    }

    /** Asks LSPosed to add [packages] (those already in the scope are skipped); merged with other asks. */
    fun request(packages: Collection<String>) {
        if (service() == null) return
        val missing = packages.filter { it !in granted }
        if (missing.isNotEmpty()) broker.request(ScopeBroker.Client.TRACKER, missing)
    }

    /** Takes user apps back out of the scope (catalog targets keep theirs) and stops asking for them. */
    fun remove(packages: Collection<String>) {
        val users = packages.filter { it !in Catalog.scope }
        if (users.isEmpty()) return
        broker.remove(ScopeBroker.Client.TRACKER, users)
        val target = service() ?: return
        if (runCatching { target.removeScope(users) }.isSuccess) granted = granted - users.toSet()
    }

    /** One answered request: each app decided on its own; returns the one message for all of them. */
    private fun onAnswer(part: ScopeBatch.Part, first: Boolean, result: ScopeResult): ScopeResult? {
        if (result == ScopeResult.NO_RESPONSE) return result.takeIf { first && part.current.isNotEmpty() }
        check()
        // LSPosed's own answer wins over a scope read that may predate it.
        granted = granted + part.approved
        val stale = ArrayList<String>()
        var report = false
        var approvedReported = false
        for (pkg in part.packages) {
            val approved = pkg in part.approved
            when (ScopeDecisions.onAnswer(protection(pkg), pkg in part.current, first)) {
                ScopeDecisions.Answer.REMOVE -> if (pkg in granted) stale += pkg

                ScopeDecisions.Answer.REPORT -> {
                    report = true
                    approvedReported = approvedReported || approved
                }

                ScopeDecisions.Answer.IGNORE -> Unit
            }
        }
        if (stale.isNotEmpty()) remove(stale)
        return if (report) reportOf(result, approvedReported) else null
    }

    private fun reportOf(result: ScopeResult, approvedReported: Boolean): ScopeResult = when {
        approvedReported -> ScopeResult.APPROVED

        // Only apps whose answer did not count were approved: for the ones that did, it is a no.
        result == ScopeResult.APPROVED -> ScopeResult.DENIED

        else -> result
    }
}
