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
 * Re-applies rootless mode whenever Shizuku (re)starts. Firewall cuts live in memory only and are
 * gone after a reboot, and Shizuku hands its binder to this app (starting its process through
 * `ShizukuProvider`) each time its server starts, so that is the moment to apply again: in the
 * background, without UI or ViewModel.
 *
 * Cheap when unused: with the master switch off and nothing to clean up it reads one preferences
 * file and stops. Never crashes the process when Shizuku is absent (every call is guarded).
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
        runCatching { Shizuku.addBinderReceivedListenerSticky { onBinderReceived(app) } }
    }

    private fun onBinderReceived(app: Context) {
        scope.launch {
            runCatching {
                val store = RootlessStore(app)
                if (!store.enabled && !store.cleanupPending) return@runCatching
                if (ShizukuGate.refresh() != ShizukuState.READY) return@runCatching
                val bound = withTimeoutOrNull(MODULE_BIND_WAIT_MS) { ModuleConnection.service.filterNotNull().first() }
                if (bound != null || ModuleGuard.isActive(app)) return@runCatching
                RootlessEngine.reconcile(app, store, available = true)
            }
        }
    }
}
