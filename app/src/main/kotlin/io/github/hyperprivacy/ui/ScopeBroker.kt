package io.github.hyperprivacy.ui

import io.github.hyperprivacy.core.scope.ScopeBatch
import io.github.libxposed.service.XposedService
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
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
 * only, so each reports it once on its own page: a request mixing catalog and tracker apps gives one
 * message on Home and one on Apps.
 *
 * State is confined to [worker]; every method is called there and binder callbacks hop onto it.
 */
internal class ScopeBroker(
    private val scope: CoroutineScope,
    private val worker: CoroutineDispatcher,
    private val service: () -> XposedService?,
) {
    enum class Client { TRACKER, CATALOG }

    /** One client's handling of an answer: [result] is the outcome for its share as a whole. */
    fun interface Listener {
        fun onAnswer(part: ScopeBatch.Part, first: Boolean, result: ScopeResult)
    }

    private class Registration(val listener: Listener, val onChange: () -> Unit)

    private val batch = ScopeBatch<Client>()
    private val clients = EnumMap<Client, Registration>(Client::class.java)
    private var debounce: Job? = null
    private var timeout: Job? = null
    private var expiry: Job? = null

    fun register(client: Client, onChange: () -> Unit, listener: Listener) {
        clients[client] = Registration(listener, onChange)
    }

    /** [client]'s packages in a queued or open request, also one that timed out but may still be approved. */
    fun requesting(client: Client): Set<String> = batch.requesting(client)

    /** [client]'s packages in a queued or open request that has not timed out. */
    fun awaiting(client: Client): Set<String> = batch.awaiting(client)

    /** Asks LSPosed for [packages] on behalf of [client], together with whatever else is waiting. */
    fun request(client: Client, packages: Collection<String>) {
        if (!batch.add(client, packages)) return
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
        for ((client, part) in answer.parts) {
            val result = when (answer.kind) {
                ScopeBatch.Kind.APPROVED -> if (part.approved.isEmpty()) ScopeResult.DENIED else ScopeResult.APPROVED
                ScopeBatch.Kind.FAILED -> failure
                ScopeBatch.Kind.NO_RESPONSE -> ScopeResult.NO_RESPONSE
            }
            clients[client]?.listener?.onAnswer(part, answer.first, result)
        }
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
