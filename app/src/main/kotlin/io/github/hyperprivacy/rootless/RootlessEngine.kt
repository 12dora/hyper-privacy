package io.github.hyperprivacy.rootless

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.os.IBinder
import io.github.hyperprivacy.BuildConfig
import io.github.hyperprivacy.core.rootless.Networking
import io.github.hyperprivacy.core.rootless.RootlessPlan
import io.github.hyperprivacy.core.rootless.RootlessPlan.Target
import io.github.hyperprivacy.core.rootless.ShellFirewall
import io.github.hyperprivacy.ui.rootless.ShizukuState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku

/**
 * Applies rootless mode through the Shizuku UserService ([RootlessService]) and reads the result
 * back. Shared by the page ([RootlessController]) and the boot hook ([RootlessBoot]); runs are
 * serialized, so the two never interleave commands.
 *
 * Runs on the engine's own scope: a caller that goes away (the page closes) does not cancel an
 * apply half-way, and the idle unbind is always scheduled. The service process is started on
 * demand and stopped again after [IDLE_MS] without use, so nothing of ours keeps running with
 * shell rights in between.
 */
internal object RootlessEngine {
    private const val BIND_TIMEOUT_MS = 10_000L
    private const val IDLE_MS = 30_000L
    private const val PROCESS_SUFFIX = "rootless"

    /** A reconcile whose switches keep changing under it gives up after this many passes. */
    private const val MAX_PASSES = 3

    /** Result of one [reconcile]. */
    data class Snapshot(
        val targets: List<Target>,
        /** Read-back per eligible target; empty when Shizuku was not contacted. */
        val current: Map<String, Networking>,
        val chainEnabled: Boolean?,
        /** The service answered (the read-back is fresh). */
        val reached: Boolean,
        /** Shizuku was not needed, or every command succeeded and the read-back matches the switches. */
        val ok: Boolean,
    ) {
        fun networking(packageName: String): Networking = current[packageName] ?: Networking.UNKNOWN

        /** Shizuku was meant to be used: the outcome says whether the device matches the switches. */
        val attempted: Boolean get() = reached || !ok
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()

    // Changed only under [mutex].
    private var session: Session? = null
    private var sessionCount = 0L
    private var idleUnbind: Job? = null

    private val mutableLatest = MutableStateFlow<Snapshot?>(null)

    /** The last [reconcile]'s result (from the page or the boot hook); `null` before the first. */
    val latest: StateFlow<Snapshot?> = mutableLatest.asStateFlow()

    /**
     * Whether [reconcile] would contact Shizuku: rootless mode is [available] (the module is not
     * active), Shizuku is ready, and the switches want a cut or an earlier clean-up is unfinished
     * ([RootlessStore.cleanupPending]). Reads preferences.
     */
    fun needsShizuku(store: RootlessStore, available: Boolean): Boolean =
        available && ShizukuGate.status.value == ShizukuState.READY && (store.enabled || store.cleanupPending)

    /**
     * Brings the device in line with [store] and reads it back when [needsShizuku]; otherwise no
     * command is sent and only the targets are computed. Runs to completion even if the caller is
     * cancelled. Should the switches change while it runs, it runs again, so a clean-up the user
     * asked for meanwhile is never marked done by an older pass.
     */
    suspend fun reconcile(context: Context, store: RootlessStore, available: Boolean): Snapshot {
        val app = context.applicationContext
        return scope.async { mutex.withLock { reconcileLocked(app, store, available) } }.await()
    }

    private suspend fun reconcileLocked(app: Context, store: RootlessStore, available: Boolean): Snapshot {
        try {
            var passes = 0
            var snapshot: Snapshot
            do {
                val generation = store.generation
                snapshot = pass(app, store, needsShizuku(store, available))
                passes++
                val settled = !snapshot.attempted || store.settle(generation, snapshot.reached && snapshot.ok)
            } while (!settled && passes < MAX_PASSES)
            mutableLatest.value = snapshot
            return snapshot
        } finally {
            scheduleIdleUnbind()
        }
    }

    /** One pass; never throws. */
    private suspend fun pass(app: Context, store: RootlessStore, contact: Boolean): Snapshot {
        val targets = runCatching {
            RootlessPlan.targets(RootlessPlan.RULES, store.enabled, store::isEnabled, packageFacts(app))
        }.getOrDefault(emptyList())
        val untouched = Snapshot(targets, emptyMap(), null, reached = false, ok = true)
        if (!contact) return untouched
        idleUnbind?.cancel()
        val remote = connect(app) ?: return Snapshot(targets, emptyMap(), null, reached = false, ok = false)
        // Binding can take seconds: the module may have become active meanwhile, and then owns the chain.
        if (ModuleGuard.isActive(app)) return untouched
        return runCatching { applyTargets(remote, targets) }.getOrNull()
            ?: Snapshot(targets, emptyMap(), null, reached = false, ok = false)
    }

    private fun scheduleIdleUnbind() {
        idleUnbind?.cancel()
        if (session == null) return
        idleUnbind = scope.launch {
            delay(IDLE_MS)
            mutex.withLock { endSession() }
        }
    }

    private fun applyTargets(remote: IRootlessService, targets: List<Target>): Snapshot {
        val eligible = targets.filter { it.eligible }.map { it.packageName }
        val before = read(remote, targets, eligible)
        val steps = RootlessPlan.steps(targets, before::networking, before.chainEnabled)
        if (steps.isEmpty) return before
        var ok = true
        if (steps.enableChain) ok = remote.enableChain() == ShellFirewall.RESULT_OK
        steps.changes.forEach { change ->
            ok = remote.setNetworking(change.packageName, change.allowed) == ShellFirewall.RESULT_OK && ok
        }
        val after = read(remote, targets, eligible)
        return after.copy(ok = ok && after.ok)
    }

    /** Reads the chain and every eligible target; `ok` says whether that already matches [targets]. */
    private fun read(remote: IRootlessService, targets: List<Target>, eligible: List<String>): Snapshot {
        val chain = ShellFirewall.decodeFlag(remote.getChainEnabled())
        val current = eligible.associateWith { Networking.of(remote.getNetworking(it)) }
        val matches = RootlessPlan.steps(targets, { current[it] ?: Networking.UNKNOWN }, chain).isEmpty
        return Snapshot(targets, current, chain, reached = true, ok = matches)
    }

    /**
     * One binding of the service. Shizuku 13.1.5 caches its connection bookkeeping per
     * [Shizuku.UserServiceArgs] tag and `unbindUserService(remove = true)` does not clear that cache,
     * so each session uses a tag of its own: a new bind never joins a dying connection, and a late
     * callback only ever reaches the session it belongs to (which is then no longer current).
     */
    private class Session(val args: Shizuku.UserServiceArgs) : ServiceConnection {
        val connected = CompletableDeferred<IRootlessService?>()

        /** Shizuku linked to the service's death, so its own clean-up flushes the cache on exit. */
        @Volatile
        var linked = false

        @Volatile
        var remote: IRootlessService? = null

        // Shizuku calls back on the main thread.
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            linked = binder != null
            remote = binder?.takeIf { it.pingBinder() }?.let { IRootlessService.Stub.asInterface(it) }
            connected.complete(remote)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            remote = null
            connected.complete(null)
        }
    }

    private suspend fun connect(context: Context): IRootlessService? {
        session?.remote?.takeIf { alive(it) }?.let { return it }
        endSession()
        val next = Session(userServiceArgs(context, ++sessionCount))
        session = next
        if (runCatching { Shizuku.bindUserService(next.args, next) }.isFailure) {
            endSession()
            return null
        }
        val remote = withTimeoutOrNull(BIND_TIMEOUT_MS) { next.connected.await() }
        if (remote == null) endSession()
        return remote
    }

    /**
     * Stops the current session's service process (`remove = true`), and flushes Shizuku's
     * connection cache for it (`remove = false`) unless Shizuku's own death handling will. The flush
     * runs on the main thread, where Shizuku's callbacks walk the same unsynchronized set.
     */
    private suspend fun endSession() {
        val ending = session ?: return
        session = null
        runCatching { Shizuku.unbindUserService(ending.args, ending, true) }
        if (!ending.linked) {
            withContext(Dispatchers.Main) { runCatching { Shizuku.unbindUserService(ending.args, ending, false) } }
        }
        ending.connected.complete(null)
    }

    /**
     * Not a daemon: Shizuku stops the service with this app's process. The version restarts a
     * service left over from an older build of this app; the tag is unique per session (see [Session]).
     */
    private fun userServiceArgs(context: Context, id: Long): Shizuku.UserServiceArgs {
        val component = ComponentName(context.packageName, RootlessService::class.java.name)
        return Shizuku.UserServiceArgs(component)
            .tag("$PROCESS_SUFFIX-$id")
            .daemon(false)
            .processNameSuffix(PROCESS_SUFFIX)
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)
    }

    private fun alive(remote: IRootlessService): Boolean =
        runCatching { remote.asBinder().pingBinder() }.getOrDefault(false)
}
