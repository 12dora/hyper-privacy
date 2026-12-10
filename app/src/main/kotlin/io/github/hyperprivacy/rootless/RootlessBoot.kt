package io.github.hyperprivacy.rootless

import android.content.Context
import io.github.hyperprivacy.ModuleConnection
import io.github.hyperprivacy.ui.rootless.ShizukuState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku

/**
 * Re-applies rootless mode in the background, without UI or ViewModel. Firewall cuts live in
 * memory only and are gone after a reboot. Shizuku hands its binder to this app when our process
 * starts while its server runs, so the binder arriving is the moment to apply; [RootlessSchedule]
 * makes sure the process gets started after a reboot (boot receiver, retry job).
 *
 * Cheap when unused: with the master switch off and nothing to clean up it reads one preferences
 * file and stops, and once this boot's cuts are verified it does not contact Shizuku at all. Never
 * crashes the process when Shizuku is absent (every call is guarded).
 */
internal object RootlessBoot {
    /** The framework binds this app shortly after process start; the module then owns the rules. */
    private const val MODULE_BIND_WAIT_MS = 3_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Call once from [android.app.Application.onCreate]. */
    fun init(context: Context) {
        val app = context.applicationContext
        ShizukuGate.init(app)
        // Only launches a coroutine, so it may run on the main thread.
        runCatching { Shizuku.addBinderReceivedListenerSticky { scope.launch { runOnce(app, binderWaitMs = 0) } } }
    }

    /**
     * Applies once if rootless mode needs it: something to do (mode on and this boot not verified,
     * or a clean-up pending), Shizuku ready within [binderWaitMs], and the module not active.
     * Never throws.
     */
    suspend fun runOnce(context: Context, binderWaitMs: Long) {
        val app = context.applicationContext
        runCatching {
            val store = RootlessStore(app)
            val pending = store.cleanupPending
            if (!pending && (!store.enabled || RootlessSchedule.verifiedThisBoot(app, store))) {
                RootlessSchedule.sync(app, store)
                return@runCatching
            }
            val bound = withTimeoutOrNull(MODULE_BIND_WAIT_MS) { ModuleConnection.service.filterNotNull().first() }
            if (bound != null || ModuleGuard.isActive(app)) {
                // The module enforces the rules until the next reboot: stop the retries for this boot.
                RootlessSchedule.stopRetries(app)
                return@runCatching
            }
            if (!awaitReady(binderWaitMs)) return@runCatching
            if (ModuleGuard.isActive(app)) return@runCatching
            RootlessEngine.reconcile(app, store, available = true)
        }
    }

    private suspend fun awaitReady(waitMs: Long): Boolean {
        if (ShizukuGate.refresh() == ShizukuState.READY) return true
        if (waitMs <= 0) return false
        return withTimeoutOrNull(waitMs) { ShizukuGate.status.first { it == ShizukuState.READY } } != null
    }
}
