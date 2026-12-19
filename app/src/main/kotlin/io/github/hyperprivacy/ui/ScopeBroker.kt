package io.github.hyperprivacy.ui

import io.github.hyperprivacy.core.scope.InjectionPolicy
import io.github.hyperprivacy.core.scope.ScopeBatch
import io.github.libxposed.service.XposedService
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import java.util.EnumMap

/**
 * The module app's only caller of `requestScope`. LSPosed keeps one pending request per module, and a
 * new call replaces its notification and fails the previous one; so tracker protection
 * ([io.github.hyperprivacy.ui.apps.ScopeRequests]) and the catalog ([ScopeSync]) both ask through
 * here, and asks made within [DEBOUNCE_MS] of each other go out as one notification. A later ask
 * re-sends everything still waiting in one list ([ScopeBatch]), so nothing is silently dropped.
 *
 * Each answer goes to every client with packages in the answered request, with that client's share
 * only; each says what it would report, and the broker shows one message for the whole answer
 * ([messages], [mergeScopeResults]), on whichever page is in front: a request mixing catalog and
 * tracker apps gives one message, not one per page.
 *
 * State is confined to [worker]; every method is called there and binder callbacks hop onto it.
 */
internal class ScopeBroker(
    private val scope: CoroutineScope,
    private val worker: CoroutineDispatcher,
    private val service: () -> XposedService?,
) {
    enum class Client { TRACKER, CATALOG }

    /**
     * One client's handling of an answer: [result] is the outcome for its share as a whole. Returns
     * what to tell the user about its share, or `null` for nothing.
     */
    fun interface Listener {
        fun onAnswer(part: ScopeBatch.Part, first: Boolean, result: ScopeResult): ScopeResult?
    }

    private class Registration(val listener: Listener, val onChange: () -> Unit)

    private val batch = ScopeBatch<Client>()
    private val clients = EnumMap<Client, Registration>(Client::class.java)
    private var debounce: Job? = null
    private var timeout: Job? = null
    private var expiry: Job? = null
    private val results = Channel<ScopeResult>(Channel.BUFFERED)

    /** One message per answered request, merged across clients; collected once, by the navigation shell. */
    val messages: Flow<ScopeResult> = results.receiveAsFlow()

    fun register(client: Client, onChange: () -> Unit, listener: Listener) {
        clients[client] = Registration(listener, onChange)
    }

    /**
     * [client]'s packages in a queued or open request that has not timed out. A timed-out request is
     * still listened to (a late approval applies) but no longer counts, so the user can ask again.
     */
    fun requesting(client: Client): Set<String> = batch.requesting(client)

    /** Asks LSPosed for [packages] on behalf of [client], together with whatever else is waiting. */
    fun request(client: Client, packages: Collection<String>) {
        val allowed = packages.filterNot(InjectionPolicy::isExcluded)
        if (allowed.isEmpty() || !batch.add(client, allowed)) return
        debounce?.cancel()
        debounce = scope.launch(worker) {
            delay(DEBOUNCE_MS)
            send()
        }
    }

    /** Stops asking for [packages] on behalf of [client]; an open request is left as it is. */
    fun remove(client: Client, packages: Collection<String>) {
        batch.remove(client, packages)
    }

    /**
     * Removes a single [packageName] from the LSPosed scope and stops asking for it on behalf of
     * every client. Returns `true` only when [packageName] was granted, `removeScope` succeeded,
     * and a fresh scope read confirms it is no longer granted. Worker only.
     */
    fun removeScope(packageName: String): Boolean {
        val target = service() ?: return false
        val current = runCatching { target.scope.toSet() }.getOrNull() ?: return false
        if (packageName !in current) return false
        val packages = listOf(packageName)
        Client.entries.forEach { batch.remove(it, packages) }
        val removed = runCatching { target.removeScope(packages) }.isSuccess &&
            runCatching { target.scope.toSet() }.getOrNull()?.let { packageName !in it } == true
        if (removed) changed()
        return removed
    }

    private fun send() {
        val request = batch.send() ?: return
        cancelTimers()
        val generation = request.generation
        val target = service()
        val callback = Callback(generation)
        val sent = target != null && runCatching { target.requestScope(request.packages, callback) }.isSuccess
        if (!sent) {
            deliver(batch.onFailed(generation), ScopeResult.UNSUPPORTED)
            return
        }
        timeout = scope.launch(worker) {
            delay(TIMEOUT_MS)
            deliver(batch.onTimeout(generation), ScopeResult.NO_RESPONSE)
        }
        expiry = scope.launch(worker) {
            delay(EXPIRY_MS)
            batch.expire(generation)
            changed()
        }
        changed()
    }

    private fun deliver(answer: ScopeBatch.Answer<Client>?, failure: ScopeResult) {
        if (answer == null) return
        if (batch.openGeneration == null) cancelTimers()
        val reports = answer.parts.mapNotNull { (client, part) ->
            val result = when (answer.kind) {
                // Approved means: something still waiting was added; an approval that only repeats
                // earlier ones is no approval of what this client still waits for.
                ScopeBatch.Kind.APPROVED ->
                    if (part.approved.any { it in part.current }) ScopeResult.APPROVED else ScopeResult.DENIED

                ScopeBatch.Kind.FAILED -> failure

                ScopeBatch.Kind.NO_RESPONSE -> ScopeResult.NO_RESPONSE
            }
            clients[client]?.listener?.onAnswer(part, answer.first, result)
        }
        mergeScopeResults(reports)?.let(results::trySend)
        changed()
    }

    private fun cancelTimers() {
        timeout?.cancel()
        expiry?.cancel()
    }

    private fun changed() = clients.values.forEach { it.onChange() }

    private inner class Callback(private val generation: Int) : XposedService.OnScopeEventListener {
        override fun onScopeRequestApproved(approved: List<String>) {
            scope.launch(worker) { deliver(batch.onApproved(generation, approved), ScopeResult.DENIED) }
        }

        // Also how LSPosed tells a request it was replaced by a newer one: ignored then.
        override fun onScopeRequestFailed(message: String) {
            scope.launch(worker) { deliver(batch.onFailed(generation), ScopeResult.DENIED) }
        }
    }

    private companion object {
        /** Taps this close together share one notification. */
        const val DEBOUNCE_MS = 700L

        /** How long to wait before saying there was no answer yet; the request stays open. */
        const val TIMEOUT_MS = 60_000L

        /** LSPosed fails the request after an hour; a bit more in case it never calls back. */
        const val EXPIRY_MS = 61 * 60_000L
    }
}

/**
 * The one message for an answer whose clients reported [reports]. An approval wins (a restart first:
 * it asks something of the user); otherwise every client got the same failure or timeout, since a
 * failure or a timeout is for the whole request.
 */
internal fun mergeScopeResults(reports: Collection<ScopeResult>): ScopeResult? =
    reports.minByOrNull(RESULT_PRIORITY::indexOf)

/** [mergeScopeResults] order, most important first. */
private val RESULT_PRIORITY = listOf(
    ScopeResult.APPROVED_REBOOT,
    ScopeResult.APPROVED,
    ScopeResult.UNSUPPORTED,
    ScopeResult.DENIED,
    ScopeResult.NO_RESPONSE,
)
