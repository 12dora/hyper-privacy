package io.github.hyperprivacy.ui

import android.app.Application
import android.content.SharedPreferences
import android.os.SystemClock
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.hyperprivacy.BuildConfig
import io.github.hyperprivacy.ModuleConnection
import io.github.hyperprivacy.R
import io.github.hyperprivacy.core.config.ConfigBackup
import io.github.hyperprivacy.core.config.ConfigCodec
import io.github.hyperprivacy.core.conflict.OurSide
import io.github.hyperprivacy.core.conflict.StoredSide
import io.github.hyperprivacy.core.health.RebootAdvice
import io.github.hyperprivacy.core.health.RebootReason
import io.github.hyperprivacy.core.health.SystemHalf
import io.github.hyperprivacy.core.rule.Catalog
import io.github.hyperprivacy.core.system.AppListConfig
import io.github.hyperprivacy.core.tracker.TrackerProtection
import io.github.hyperprivacy.rootless.RootlessController
import io.github.hyperprivacy.status.ExitAlerts
import io.github.hyperprivacy.status.StatusStore
import io.github.hyperprivacy.status.systemReport
import io.github.hyperprivacy.ui.apps.TrackerController
import io.github.hyperprivacy.ui.blocked.BlockedStats
import io.github.hyperprivacy.ui.blocked.blockedStats
import io.github.hyperprivacy.ui.rootless.RootlessModel
import io.github.libxposed.service.XposedService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicReference

/**
 * Owns the UI state. Everything that touches preferences, the status store or the package manager runs
 * on a single background thread; state is rebuilt on request, at most once per [THROTTLE_MS].
 */
internal class MainViewModel(application: Application) :
    AndroidViewModel(application),
    UiModel {
    private val worker = Dispatchers.Default.limitedParallelism(1)
    private val rebuildRequests = Channel<Unit>(Channel.CONFLATED)
    private val mutableState = MutableStateFlow(UiState())
    override val state: StateFlow<UiState> = mutableState.asStateFlow()

    private val pendingWrites = PendingWrites()
    private val changeListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        rebuildRequests.trySend(
            Unit,
        )
    }

    // Shared with onCleared(), which runs on the main thread.
    private val remotePrefs = AtomicReference<SharedPreferences?>(null)

    @Volatile
    private var backend: Backend? = null

    // Confined to [worker].
    private var boundService: XposedService? = null
    private var framework: String? = null
    private var settled = false
    private var observed: List<ObservedEndpointUi> = emptyList()

    /** The one sender of LSPosed scope requests, shared by the catalog and tracker protection. */
    private val scopeBroker = ScopeBroker(
        scope = viewModelScope,
        worker = worker,
        service = { boundService },
    )

    /** Installed apps and LSPosed scope: refreshed on resume, scope requested on a user tap. */
    override val device = ScopeSync(
        scope = viewModelScope,
        worker = worker,
        rebootFlag = RebootFlag(application),
        broker = scopeBroker,
        service = { boundService },
        installed = { backend?.view?.apps?.packages },
        refreshApps = { backend?.refreshApps() },
        onChange = { rebuildRequests.trySend(Unit) },
        onChecked = { backoff.refresh(it) },
    )

    /** User-installed apps and tracker protection; starts when an Apps page is first shown. */
    override val trackers = TrackerController(
        context = application,
        scope = viewModelScope,
        worker = worker,
        prefs = { remotePrefs.get() },
        status = { backend?.store },
        service = { boundService },
        scopeBroker = scopeBroker,
    )

    /** User-confirmed per-app LSPosed scope backoff after abnormal exits. */
    val backoff: ScopeBackoff = ScopeBackoff(
        scope = viewModelScope,
        worker = worker,
        env = AndroidBackoffEnvironment(
            context = application,
            service = { boundService },
            prefs = { remotePrefs.get() },
            broker = scopeBroker,
            label = { pkg -> backend?.view?.apps?.labelOf(pkg) ?: pkg },
            onRefreshScopes = {
                device.check()
                rebuildRequests.trySend(Unit)
                trackers.refresh()
            },
        ),
    )

    /** The global pause switch. */
    override val pause = PauseController(
        context = application,
        scope = viewModelScope,
        worker = worker,
        prefs = { remotePrefs.get() },
        onChange = { rebuildRequests.trySend(Unit) },
    )

    /** Other Xposed modules that overlap with this one. */
    override val conflicts = ConflictController(
        context = application,
        scope = viewModelScope,
        worker = worker,
        writes = ConflictWrites(
            prefs = { remotePrefs.get() },
            pendingWrites = pendingWrites,
            appsPending = trackers.pending::overlay,
            onAppsWritten = { trackers.onPreferencesChanged(written = it) },
            onChange = { rebuildRequests.trySend(Unit) },
        ),
        onChange = { rebuildRequests.trySend(Unit) },
    )

    /** Configuration export and import. */
    override val config = ConfigTransfer(
        context = application,
        scope = viewModelScope,
        worker = worker,
        prefs = { remotePrefs.get() },
        pendingWrites = pendingWrites,
        status = { backend?.store },
        clearAppsPending = { trackers.onPreferencesChanged(overwritten = true) },
        moduleVersion = { backend?.versionName.orEmpty() },
        onChange = { rebuildRequests.trySend(Unit) },
    )

    /** Rootless mode: the firewall rules applied through Shizuku while the module is inactive. */
    override val rootless: RootlessModel = RootlessController(context = application, scope = viewModelScope)

    /** Clearing the blocked counts; the rebuild after it reads them back. */
    override val counts = CountsModel {
        viewModelScope.launch(worker) {
            backend?.let { runCatching { it.store.hits.clear() } }
            rebuildRequests.trySend(Unit)
        }
    }

    init {
        viewModelScope.launch(worker) {
            val loaded = Backend.create(application, changeListener)
            backend = loaded
            // Bind the current service before the first rebuild so the module never flashes as unreachable.
            bind(ModuleConnection.service.value)
            launch { ModuleConnection.service.collect(::bind) }
            launch { ExitAlerts.updates.collect { device.check() } }
            launch {
                delay(SETTLE_MS)
                settled = true
                rebuildRequests.trySend(Unit)
            }
            rebuildRequests.trySend(Unit)
            rebuildRequests.receiveAsFlow().collect {
                rebuild(loaded)
                delay(THROTTLE_MS)
            }
        }
    }

    /** Switches one or more rules in a single preferences commit (a row switch, or a category bulk switch). */
    override fun setRulesEnabled(ruleIds: Collection<String>, enabled: Boolean) = write(
        ruleIds.map(ConfigCodec::key),
        enabled,
    )

    /**
     * The Markdown diagnostic report; built on the worker, which reads preferences and the package
     * manager. Rows about user-installed apps are only included when the user chose so at export:
     * with [includeUserApps] `null` and such rows present, the answer is [ReportOutcome.AskUserApps].
     */
    override suspend fun diagnosticReport(includeUserApps: Boolean?): ReportOutcome = withContext(worker) {
        val loaded = backend ?: return@withContext ReportOutcome.Failed
        val health = loaded.health
        if (includeUserApps == null && runCatching { health.reportMentionsUserApps() }.getOrDefault(false)) {
            return@withContext ReportOutcome.AskUserApps
        }
        val stored = remotePrefs.get()?.let { runCatching { it.all }.getOrNull() }.orEmpty()
        runCatching {
            health.report(loaded.versionName, includeUserApps == true) { rule ->
                pendingWrites.resolve(stored, ConfigCodec.key(rule.id), rule.defaultOn)
            }
        }.map(ReportOutcome::Ready).getOrDefault(ReportOutcome.Failed)
    }

    override fun setSwitch(switch: ModuleSwitch, enabled: Boolean) = write(listOf(switch.key), enabled)

    override fun resetDefaults() {
        viewModelScope.launch(worker) {
            val prefs = remotePrefs.get() ?: return@launch
            pause.resume()
            val rules = backend?.view?.rules ?: Catalog.rules
            // Everything an import can write: rule switches, per-app options, default and app-list
            // settings, including switch writes not visible yet (they would otherwise survive the reset).
            val stored = runCatching { prefs.all }.getOrNull().orEmpty()
            val unseen = trackers.pendingKeys.associateWith { true }
            val keys = ConfigBackup.resetKeys(stored) + ConfigBackup.resetKeys(unseen) + pendingWrites.keys() +
                rules.map { ConfigCodec.key(it.id) } + ConfigCodec.OBSERVE_KEY
            // Committed before the pending values are dropped, so nothing stale shows in between.
            val removed = runCatching { prefs.edit(commit = true) { keys.forEach(::remove) } }.isSuccess
            if (removed) {
                pendingWrites.clear()
                trackers.onPreferencesChanged(overwritten = true)
            }
            rebuildRequests.trySend(Unit)
        }
    }

    /** Reloads the endpoint list; only the list changes, so no full rebuild is needed. */
    override fun refreshObserved() {
        viewModelScope.launch(worker) {
            val current = backend?.let { runCatching { it.endpoints.observed() }.getOrNull() } ?: return@launch
            publishObserved(current)
        }
    }

    override fun clearObserved() {
        viewModelScope.launch(worker) {
            backend?.let { runCatching { it.store.clearObserved() } }
            publishObserved(emptyList())
        }
    }

    override fun onCleared() {
        backend?.store?.unregisterListener(changeListener)
        remotePrefs.getAndSet(null)?.unregisterOnSharedPreferenceChangeListener(changeListener)
    }

    private fun publishObserved(list: List<ObservedEndpointUi>) {
        if (list == observed) return
        observed = list
        mutableState.update { it.copy(observed = list) }
    }

    private fun write(keys: List<String>, value: Boolean) {
        viewModelScope.launch(worker) {
            val prefs = remotePrefs.get() ?: return@launch
            keys.forEach { pendingWrites.put(it, value) }
            rebuildRequests.trySend(Unit)
            runCatching { prefs.edit { keys.forEach { putBoolean(it, value) } } }.onFailure {
                keys.forEach(pendingWrites::remove)
                rebuildRequests.trySend(Unit)
            }
        }
    }

    private fun bind(service: XposedService?) {
        if (service === boundService && (service == null || remotePrefs.get() != null)) return
        boundService = service
        val prefs = service?.let { runCatching { it.getRemotePreferences(ConfigCodec.PREFS_GROUP) }.getOrNull() }
        remotePrefs.getAndSet(prefs)?.unregisterOnSharedPreferenceChangeListener(changeListener)
        prefs?.registerOnSharedPreferenceChangeListener(changeListener)
        prefs?.let { viewModelScope.launch(worker) { ensureModuleSecret(it) } }
        framework = service?.let { runCatching { "${it.frameworkName} ${it.frameworkVersion}" }.getOrNull() }
        device.check()
        trackers.refresh()
        rebuildRequests.trySend(Unit)
    }

    private fun rebuild(backend: Backend) {
        trackers.onPreferencesChanged()
        val prefs = remotePrefs.get()
        val stored = prefs?.let { runCatching { it.all }.getOrNull() }.orEmpty()
        val snapshot = backend.view.snapshot { rule ->
            pendingWrites.resolve(stored, ConfigCodec.key(rule.id), rule.defaultOn)
        }
        val rebootReason = RebootAdvice.reason(
            runCatching { backend.store.systemReport() }.getOrNull().let { report ->
                SystemHalf(
                    scopeRebootPending = device.rebootPending,
                    installedVersion = BuildConfig.VERSION_CODE.toLong(),
                    systemReportedThisBoot = report?.reportedThisBoot ?: false,
                    systemModuleVersion = report?.moduleVersion,
                    systemInScope = device.systemInScope,
                    uptimeMs = SystemClock.elapsedRealtime(),
                )
            },
        )
        val until = pause.resolve(stored).also(pause::track)
        val selfHidden = pendingWrites.resolve(stored, AppListConfig.SELF_HIDE_KEY, AppListConfig.EMPTY.hideSelf)
        val hidingApps = selfHidden || AppListConfig.decode(stored).restricted.isNotEmpty()
        val protectedApps = TrackerProtection.protectedPackages(stored).size
        val suspected = runCatching { backend.health.suspected() }.getOrDefault(emptyList())
            .sortedByDescending { it.lastSeen }
            .map { it.toUi(backend.view.apps) }
        val blocked = backend.blocked(snapshot.rules, TrackerProtection.protectedPackages(stored))
        mutableState.value = UiState(
            loaded = true,
            module = resolveModuleState(
                bound = boundService != null,
                prefsReachable = prefs != null,
                settled = settled,
                snapshot = snapshot,
                rebootReason = rebootReason,
            ),
            framework = framework,
            versionName = backend.versionName,
            byCategory = snapshot.byCategory,
            apps = snapshot.apps,
            rules = snapshot.rules,
            enabledCount = snapshot.enabledCount,
            totalHits = snapshot.totalHits,
            protectedHits = blocked.thirdPartyTotal,
            blocked = blocked,
            attention = attentionOf(snapshot.rules, suspected.size),
            suspected = suspected,
            diagnosticMode = pendingWrites.resolve(stored, ConfigCodec.OBSERVE_KEY, ConfigCodec.OBSERVE_DEFAULT),
            selfHidden = selfHidden,
            observed = observed,
            scope = device.ui,
            rebootReason = rebootReason,
            pausedUntil = until,
            otherProtectionOn = hidingApps || protectedApps > 0,
            protectedApps = protectedApps,
            conflict = conflicts.ui(storedSide(stored, snapshot.rules, selfHidden, pendingWrites, trackers.pending)),
            overlaps = conflicts.all(),
            overlapsDismissed = conflicts.anyDismissed,
        )
    }

    private companion object {
        const val THROTTLE_MS = 200L
        const val SETTLE_MS = 1_000L
    }
}

/**
 * What is on, for the overlap hint, from the preferences only ([StoredSide]: never a scan, so it
 * costs no app listing), with [pending] writes applied; `null` (the hint kept whole) when the
 * preferences are unreachable or read empty ([stored] empty).
 */
private fun storedSide(
    stored: Map<String, *>,
    rules: List<RuleItem>,
    selfHidden: Boolean,
    vararg pending: PendingWrites,
): OurSide? {
    if (stored.isEmpty()) return null
    val raw = pending.fold<PendingWrites, Map<String, *>>(stored) { map, writes -> writes.overlay(map) }
    return StoredSide.of(raw, rules.filter { it.enabled }.map { it.rule }, selfHidden)
}

/** What [MainViewModel.diagnosticReport] produced. */
internal sealed interface ReportOutcome {
    data class Ready(val text: String) : ReportOutcome

    /** The report would list user-installed apps: ask whether to include them, then build again. */
    data object AskUserApps : ReportOutcome

    data object Failed : ReportOutcome
}

/** Module-wide switches besides the rule switches; hooks and system_server apply them live. */
internal enum class ModuleSwitch(val key: String) {
    /** Diagnostics mode ([ConfigCodec.OBSERVE_KEY]). */
    DIAGNOSTICS(ConfigCodec.OBSERVE_KEY),

    /** Hide the module from third-party apps ([AppListConfig.SELF_HIDE_KEY]). */
    SELF_HIDE(AppListConfig.SELF_HIDE_KEY),
}

/** Objects that must not be created on the main thread. */
private class Backend(
    val store: StatusStore,
    val health: RuleHealthSource,
    view: RuleCatalogView,
    val versionName: String,
    /** The localised name of system_server, read again whenever the apps are reloaded. */
    private val systemLabel: () -> String,
) {
    /** Rebuilt by [refreshApps] when apps are installed or removed; written on the worker only. */
    @Volatile
    var view: RuleCatalogView = view
        private set

    val endpoints: ObservedEndpointsSource get() = StatusStoreEndpoints(store, view.apps)

    /** The blocked counts of the catalog [rules] and of the [protectedApps], off the main thread. */
    fun blocked(rules: List<RuleItem>, protectedApps: Set<String>): BlockedStats = blockedStats(
        rules = rules,
        protectedRows = runCatching { store.hits.of(protectedApps) }.getOrDefault(emptyList()),
        appLabel = view.apps::labelOf,
        clearedAt = runCatching { store.hits.clearedAt() }.getOrNull(),
    )

    /** Reloads the installed target apps; cheap (one package manager call) when nothing changed. */
    fun refreshApps() {
        val pm = store.packageManager
        val installed = InstalledApps.installed(pm, Catalog.allPackages)
        if (view.apps.matches(installed)) return
        view = RuleCatalogView(store, health, InstalledApps.load(pm, installed, systemLabel()), Catalog.rules)
    }

    companion object {
        fun create(application: Application, listener: SharedPreferences.OnSharedPreferenceChangeListener): Backend {
            val store = StatusStore(application)
            store.registerListener(listener)
            val health: RuleHealthSource = StoreHealthSource(store)
            val pm = application.packageManager
            val systemLabel = { application.getString(R.string.conflict_system_label) }
            val apps = InstalledApps.load(pm, InstalledApps.installed(pm, Catalog.allPackages), systemLabel())
            val version = runCatching { pm.getPackageInfo(application.packageName, 0).versionName }
                .getOrNull().orEmpty()
            val view = RuleCatalogView(store, health, apps, Catalog.rules)
            return Backend(store, health, view, version, systemLabel)
        }
    }
}

internal fun resolveModuleState(
    bound: Boolean,
    prefsReachable: Boolean,
    settled: Boolean,
    snapshot: RuleSnapshot,
    rebootReason: RebootReason = RebootReason.NONE,
): ModuleState = when {
    !bound -> if (settled) ModuleState.INACTIVE else ModuleState.CHECKING
    !prefsReachable -> ModuleState.UNAVAILABLE
    rebootReason != RebootReason.NONE -> ModuleState.NEEDS_REBOOT
    snapshot.enabledCount > 0 && !snapshot.anyReported -> ModuleState.NEEDS_REBOOT
    else -> ModuleState.ACTIVE
}
