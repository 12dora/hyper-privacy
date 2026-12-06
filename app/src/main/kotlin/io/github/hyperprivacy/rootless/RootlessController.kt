package io.github.hyperprivacy.rootless

import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import io.github.hyperprivacy.ModuleConnection
import io.github.hyperprivacy.core.rootless.RootlessPlan
import io.github.hyperprivacy.ui.rootless.RootlessModel
import io.github.hyperprivacy.ui.rootless.RootlessRuleState
import io.github.hyperprivacy.ui.rootless.RootlessRuleUi
import io.github.hyperprivacy.ui.rootless.RootlessUi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Backs the rootless page ([RootlessModel]). Every change of the switches, of Shizuku's state or
 * of the module's binding triggers one reconcile ([RootlessEngine.reconcile]); requests arriving
 * meanwhile are merged into the next one. The page is rendered from the engine's latest result,
 * so an apply done by the boot hook ([RootlessBoot]) shows up here too.
 *
 * Nothing is sent through Shizuku while the LSPosed module is active ([moduleActive], called off
 * the main thread); the page then reads `available = false`. The first reconcile waits up to
 * [SETTLE_MS] for the framework to bind this process, as the main screen does, and the engine
 * checks again right before it applies.
 *
 * Preferences and Binder calls all run off the main thread; the public calls only update the
 * page optimistically and hand off.
 *
 * @param scope owner's scope (e.g. `viewModelScope`); work stops with it, while an apply already
 *   running completes and the service process is stopped by the engine once idle.
 */
internal class RootlessController(
    context: Context,
    private val scope: CoroutineScope,
    private val moduleActive: () -> Boolean = { ModuleGuard.isActive(context) },
) : RootlessModel {
    private val app: Context = context.applicationContext
    private val worker = Dispatchers.IO.limitedParallelism(1)
    private val requests = Channel<Unit>(Channel.CONFLATED)

    /** Reads its file on first use: only touched on [worker]. */
    private val store by lazy { RootlessStore(app) }

    private val mutableState = MutableStateFlow(RootlessUi())
    override val state: StateFlow<RootlessUi> = mutableState.asStateFlow()

    /** Confined to [worker]. */
    private var available = false
    private var applying = false
    private var settled = false

    init {
        ShizukuGate.init(app)
        scope.launch(worker) {
            withTimeoutOrNull(SETTLE_MS) { ModuleConnection.service.filterNotNull().first() }
            requests.receiveAsFlow().collect { guarded { reconcile() } }
        }
        scope.launch {
            combine(ShizukuGate.status, ModuleConnection.service) { status, service -> status to (service != null) }
                .distinctUntilChanged()
                .collect { requests.trySend(Unit) }
        }
        scope.launch(worker) {
            RootlessEngine.latest.filterNotNull().collect { guarded { render() } }
        }
    }

    override fun refresh() {
        scope.launch(Dispatchers.IO) {
            ShizukuGate.refresh()
            requests.trySend(Unit)
        }
    }

    override fun setEnabled(on: Boolean) {
        mutableState.update { it.copy(enabled = on) }
        scope.launch(worker) {
            store.setEnabled(on)
            requests.trySend(Unit)
        }
    }

    override fun setRuleEnabled(ruleId: String, on: Boolean) {
        if (RootlessPlan.RULES.none { it.id == ruleId }) return
        mutableState.update { ui ->
            ui.copy(rules = ui.rules.map { if (it.ruleId == ruleId) it.copy(enabled = on) else it })
        }
        scope.launch(worker) {
            store.setRuleEnabled(ruleId, on)
            requests.trySend(Unit)
        }
    }

    override fun requestPermission() {
        scope.launch(Dispatchers.IO) {
            // No dialog when the user chose "don't ask again" or Shizuku is not running: grant it there.
            if (!ShizukuGate.requestPermission()) launchShizuku()
        }
    }

    override fun openShizuku() {
        scope.launch(Dispatchers.IO) { launchShizuku() }
    }

    private fun launchShizuku() {
        val launch = runCatching {
            app.packageManager.getLaunchIntentForPackage(ShizukuGate.MANAGER_PACKAGE)
        }.getOrNull()
        val intent = launch ?: Intent(Intent.ACTION_VIEW, DOWNLOAD_URL.toUri()).addCategory(Intent.CATEGORY_BROWSABLE)
        runCatching { app.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    private suspend fun reconcile() {
        available = !moduleActive()
        if (RootlessEngine.needsShizuku(store, available)) {
            applying = true
            mutableState.update { it.copy(applying = true) }
        }
        try {
            RootlessEngine.reconcile(app, store, available)
        } finally {
            applying = false
            settled = true
        }
        render()
    }

    private fun render() {
        val snapshot = RootlessEngine.latest.value ?: return
        val master = store.enabled
        val rules = RootlessPlan.RULES.map { rule ->
            val enabled = store.isEnabled(rule)
            val on = RootlessPlan.isOn(master, enabled)
            val state = RootlessPlan.ruleState(rule, on, snapshot.targets, snapshot::networking, snapshot.chainEnabled)
            RootlessRuleUi(rule.id, enabled, state.toUi())
        }
        mutableState.value = RootlessUi(
            available = available,
            shizuku = ShizukuGate.status.value,
            enabled = master,
            rules = rules,
            applying = applying,
            failed = !snapshot.ok,
            cleanupPending = store.cleanupPending,
            settled = settled,
        )
    }

    /** Keeps the request loop alive across failures, but never swallows cancellation. */
    private inline fun guarded(block: () -> Unit) {
        runCatching(block).onFailure { if (it is CancellationException) throw it }
    }

    private fun RootlessPlan.RuleState.toUi(): RootlessRuleState = when (this) {
        RootlessPlan.RuleState.NOT_INSTALLED -> RootlessRuleState.NOT_INSTALLED
        RootlessPlan.RuleState.UNSUPPORTED -> RootlessRuleState.UNSUPPORTED
        RootlessPlan.RuleState.OFF -> RootlessRuleState.OFF
        RootlessPlan.RuleState.BLOCKED -> RootlessRuleState.BLOCKED
        RootlessPlan.RuleState.PENDING -> RootlessRuleState.PENDING
    }

    private companion object {
        const val DOWNLOAD_URL = "https://shizuku.rikka.app/download/"

        /** Same grace as the main screen gives the framework to bind this process. */
        const val SETTLE_MS = 1_000L
    }
}
