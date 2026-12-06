package io.github.hyperprivacy.rootless

import android.content.Context
import io.github.hyperprivacy.core.rootless.Networking
import io.github.hyperprivacy.core.rootless.RootlessPlan
import io.github.hyperprivacy.core.rootless.RootlessPlan.Target
import io.github.hyperprivacy.core.rootless.ShellFirewall
import io.github.hyperprivacy.ui.rootless.ShizukuState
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
    private const val IDLE_MS = 30_000L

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
            record(app, store, snapshot)
            mutableLatest.value = snapshot
            return snapshot
        } finally {
            scheduleIdleUnbind()
        }
    }

    /** One pass; never throws. */
    private suspend fun pass(app: Context, store: RootlessStore, contact: Boolean): Snapshot {
        val local = targets(app, store, countForUid = null)
        val untouched = Snapshot(local, emptyMap(), null, reached = false, ok = true)
        val failed = untouched.copy(ok = false)
        if (!contact) return untouched
        idleUnbind?.cancel()
        val remote = RootlessBinding.connect(app) ?: return failed
        // Binding can take seconds: the module may have become active meanwhile, and then owns the chain.
        if (ModuleGuard.isActive(app)) return untouched
        return runCatching {
            // Again with the shell's exact package counts, which settle shared user ids with one member.
            applyTargets(remote, targets(app, store, countForUid = remote::countPackagesForUid))
        }.getOrNull() ?: failed
    }

    private fun targets(app: Context, store: RootlessStore, countForUid: ((Int) -> Int)?): List<Target> = runCatching {
        RootlessPlan.targets(RootlessPlan.RULES, store.enabled, store::isEnabled, packageFacts(app, countForUid))
    }.getOrDefault(emptyList())

    /**
     * Remembers whether this boot's cuts are verified (cuts are lost on reboot) and lets
     * [RootlessSchedule] start or stop the boot receiver and the retry job accordingly.
     */
    private fun record(app: Context, store: RootlessStore, snapshot: Snapshot) {
        runCatching {
            if (snapshot.attempted && store.enabled) {
                val verified = snapshot.reached && snapshot.ok
                store.setVerifiedBoot(if (verified) RootlessSchedule.bootCount(app) else RootlessSchedule.NO_BOOT)
            }
            RootlessSchedule.sync(app, store)
        }
    }

    private fun scheduleIdleUnbind() {
        idleUnbind?.cancel()
        if (!RootlessBinding.bound) return
        idleUnbind = scope.launch {
            delay(IDLE_MS)
            mutex.withLock { RootlessBinding.endSession() }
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
}
