package io.github.hyperprivacy.core.scope

/**
 * The module app's one LSPosed scope request at a time, shared by every part of the app that asks
 * ([C] names them, e.g. tracker protection and the catalog), kept pure for tests; timers and binder
 * calls live in the app.
 *
 * LSPosed keeps one pending request per module: a new `requestScope` replaces the notification and
 * fails the previous callback. So requests are never fired one per tap. [add] queues packages and
 * the app calls [send] after a short debounce; [send] asks for the union of what the open request
 * still covers and what was queued, as a new generation that supersedes the open one. Only the
 * current generation's failure counts ([onFailed]); a superseded one's is LSPosed's replace signal
 * and is ignored. An approval counts whichever generation it answers: the packages were granted.
 *
 * A timeout ([onTimeout]) is reported once and takes the request's packages out of [requesting], so
 * the user can ask again (which re-sends them as a new generation); the request itself stays open, so
 * a late approval is still applied. LSPosed's own notification expires after an hour ([expire]).
 */
public class ScopeBatch<C : Any> {
    /** One `requestScope` call to make: never empty. */
    public data class Request(public val generation: Int, public val packages: List<String>)

    /** How a generation ended, as far as one answer tells. */
    public enum class Kind {
        /** LSPosed approved; [Part.approved] holds what it added (possibly nothing of one client's). */
        APPROVED,

        /** The current request failed: denied, never ask, dismissed, expired, or could not be sent. */
        FAILED,

        /** No answer in time; the request stays open. */
        NO_RESPONSE,
    }

    /**
     * One client's share of an answered generation.
     *
     * @property packages the client's packages in the generation, as sent.
     * @property approved those LSPosed added.
     * @property current those whose answer this is: for an approval, the ones the client still wanted
     *   (not removed, not settled by an earlier approval), whichever generation it answers; for a
     *   failure or timeout, the ones the open generation still asks for.
     */
    public data class Part(
        public val packages: Set<String>,
        public val approved: Set<String>,
        public val current: Set<String>,
    )

    /**
     * An answer to one generation, split by client.
     *
     * @property first whether this is the generation's first answer (a timeout counts as one).
     */
    public data class Answer<C>(
        public val generation: Int,
        public val kind: Kind,
        public val first: Boolean,
        public val parts: Map<C, Part>,
    )

    private class Generation<C>(val id: Int, val packages: List<String>, val owners: Map<String, Set<C>>) {
        var reported = false

        /**
         * This generation's answer split by client: who asked when it was sent plus who wants each
         * package now ([wants]); [current] are the packages whose answer this is.
         */
        fun answer(kind: Kind, approved: Set<String>, wants: Map<String, Set<C>>, current: Set<String>): Answer<C> {
            val first = !reported
            reported = true
            val packages = LinkedHashMap<C, MutableSet<String>>()
            val currentByClient = LinkedHashMap<C, MutableSet<String>>()
            for (pkg in this.packages) {
                val now = wants[pkg].orEmpty()
                for (client in owners[pkg].orEmpty() + now) {
                    packages.getOrPut(client) { LinkedHashSet() }.add(pkg)
                    if (pkg in current && client in now) currentByClient.getOrPut(client) { LinkedHashSet() }.add(pkg)
                }
            }
            val parts = packages.mapValues { (client, pkgs) ->
                Part(pkgs, pkgs.filterTo(LinkedHashSet()) { it in approved }, currentByClient[client].orEmpty())
            }
            return Answer(id, kind, first, parts)
        }
    }

    /** Who wants each package that is queued or in the open request. */
    private val wants = LinkedHashMap<String, MutableSet<C>>()

    /** Wanted, not yet sent (or open but timed out: asked again). */
    private val queued = LinkedHashSet<String>()

    private var open: Generation<C>? = null

    /** The open generation's packages still wanted. */
    private val openWanted = LinkedHashSet<String>()

    /** Superseded generations that may still be approved; their failures are ignored. */
    private val superseded = LinkedHashMap<Int, Generation<C>>()
    private var nextGeneration = 1

    /** The open generation, `null` when none. */
    public val openGeneration: Int? get() = open?.id

    /** Every package queued or in an open request that has not timed out: a new ask would add nothing. */
    public val requesting: Set<String> get() = if (open?.reported == false) queued + openWanted else queued.toSet()

    /** [client]'s share of [requesting]. */
    public fun requesting(client: C): Set<String> =
        requesting.filterTo(LinkedHashSet()) { client in wants[it].orEmpty() }

    /**
     * Wants [packages] for [client]. Returns whether a [send] is due: something is queued that the
     * open request does not already ask for (a timed-out request is asked again).
     */
    public fun add(client: C, packages: Collection<String>): Boolean {
        val reask = open?.reported == true
        for (pkg in packages) {
            wants.getOrPut(pkg) { LinkedHashSet() }.add(client)
            if (pkg !in openWanted || reask) queued.add(pkg)
        }
        return queued.isNotEmpty()
    }

    /**
     * Stops wanting [packages] for [client]; a package another client wants stays. An open request
     * that then covers nothing wanted is not re-sent: its answer just has nothing current.
     */
    public fun remove(client: C, packages: Collection<String>) {
        for (pkg in packages) {
            val owners = wants[pkg] ?: continue
            owners.remove(client)
            if (owners.isEmpty()) drop(pkg)
        }
    }

    /** The request to make now, superseding the open one; `null` when nothing new is queued. */
    public fun send(): Request? {
        if (queued.isEmpty()) return null
        val packages = (openWanted + queued).toList()
        open?.let { previous ->
            superseded[previous.id] = previous
            if (superseded.size > MAX_SUPERSEDED) superseded.remove(superseded.keys.first())
        }
        val owners = packages.associateWith { wants[it].orEmpty().toSet() }
        val generation = Generation(nextGeneration++, packages, owners)
        open = generation
        openWanted.clear()
        openWanted.addAll(packages)
        queued.clear()
        return Request(generation.id, packages)
    }

    /** LSPosed added [approved] (the installed part of the list) for [generation], current or superseded. */
    public fun onApproved(generation: Int, approved: Collection<String>): Answer<C>? {
        val answered = open?.takeIf { it.id == generation } ?: superseded[generation] ?: return null
        val added = answered.packages.filterTo(LinkedHashSet()) { it in approved }
        // Whichever generation it answers, an approval is the answer for what is still wanted; packages
        // already settled (by an earlier approval, or removed) are not current: no second report.
        val answer = answered.answer(Kind.APPROVED, added, wants, wants.keys)
        added.forEach(::drop)
        settle(answered)
        return answer
    }

    /**
     * [generation] failed. Only the current generation's failure is an answer: every package in it is
     * denied. A superseded generation's is LSPosed replacing it and is ignored (`null`).
     */
    public fun onFailed(generation: Int): Answer<C>? {
        val failed = open?.takeIf { it.id == generation }
        if (failed == null) {
            superseded.remove(generation)
            return null
        }
        val answer = failed.answer(Kind.FAILED, emptySet(), wants, openWanted)
        settle(failed)
        return answer
    }

    /** The local wait for [generation] ran out: reported once; the request stays open. */
    public fun onTimeout(generation: Int): Answer<C>? {
        val waiting = open?.takeIf { it.id == generation && !it.reported } ?: return null
        return waiting.answer(Kind.NO_RESPONSE, emptySet(), wants, openWanted)
    }

    /** LSPosed's notification for [generation] is gone for sure: stop waiting, silently. */
    public fun expire(generation: Int) {
        superseded.remove(generation)
        open?.takeIf { it.id == generation }?.let(::settle)
    }

    /** [generation] is answered: no longer open or awaiting an approval. */
    private fun settle(generation: Generation<C>) {
        superseded.remove(generation.id)
        if (generation !== open) return
        // Packages asked again meanwhile stay queued for the next request.
        openWanted.filter { it !in queued }.forEach { wants.remove(it) }
        openWanted.clear()
        open = null
    }

    private fun drop(pkg: String) {
        wants.remove(pkg)
        queued.remove(pkg)
        openWanted.remove(pkg)
    }

    private companion object {
        /** A superseded request is failed by LSPosed right away; a few kept for a racing approval are plenty. */
        const val MAX_SUPERSEDED = 16
    }
}
