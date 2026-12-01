package io.github.hyperprivacy.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import io.github.hyperprivacy.conflict.ModuleScanner
import io.github.hyperprivacy.core.config.ConfigCodec
import io.github.hyperprivacy.core.conflict.DeclaredScope
import io.github.hyperprivacy.core.conflict.OverlapArea
import io.github.hyperprivacy.core.conflict.OverlapHit
import io.github.hyperprivacy.core.conflict.SwitchOff
import io.github.hyperprivacy.core.system.AppListConfig
import io.github.hyperprivacy.ui.apps.AppSwitch
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * What [ConflictController.turnOff] switched off, so the user can take it back exactly: each key's
 * value before (`null`: not stored, the default), the ones of them the overview state reads through
 * the shared pending writes ([shared]), and how many switches changed ([count]).
 */
internal class TurnOffRestore(val previous: Map<String, Boolean?>, val shared: Set<String>, val count: Int)

/** The preference keys behind [switch]; all app-list hiding is the hide keys that are on in [current]. */
internal fun keysOf(switch: SwitchOff, current: Map<String, *>): List<String> = when (switch) {
    is SwitchOff.BuiltInRule -> listOf(ConfigCodec.key(switch.id))
    is SwitchOff.Sdk -> listOf(AppSwitch.Sdk(switch.packageName, switch.sdkId).key)
    is SwitchOff.AppRule -> listOf(AppSwitch.AppRule(switch.packageName, switch.ruleId).key)
    is SwitchOff.Suspect -> listOf(AppSwitch.Suspect(switch.packageName, switch.root).key)
    is SwitchOff.HideApps -> listOf(AppSwitch.HideApps(switch.packageName).key)
    SwitchOff.HideAllApps -> current.keys.filter { it.startsWith(AppListConfig.HIDE_PREFIX) && current[it] == true }
    SwitchOff.SelfHide -> listOf(AppListConfig.SELF_HIDE_KEY)
}

/** Whether the overview state reads [switch] through the shared pending writes (per-app switches it does not). */
private fun isShared(switch: SwitchOff) = switch is SwitchOff.BuiltInRule || switch == SwitchOff.SelfHide

/**
 * The Home hint about other Xposed modules that overlap with this one ([ModuleScanner]), and its
 * one action: turning off what of this module conflicts with one of them ([turnOff]). Other
 * modules are only ever read, never changed. Scanning runs on [Dispatchers.IO]; state is confined to [worker].
 *
 * A dismissed hint stays dismissed for the modules and areas it named (stored locally, never in
 * the remote preferences); a module that appears later, or a known one found doing more, raises it
 * again. Settings and the detail page list every module, dismissed or not. The scopes modules
 * declare are read only when the detail page asks ([loadScopes]).
 */
internal class ConflictController(
    context: Context,
    private val scope: CoroutineScope,
    private val worker: CoroutineDispatcher,
    private val prefs: () -> SharedPreferences?,
    private val pendingWrites: PendingWrites,
    private val onChange: () -> Unit,
) : ConflictModel {
    private val appContext = context.applicationContext
    private val scanner by lazy { ModuleScanner(appContext) }
    private val dismissedStore by lazy { appContext.getSharedPreferences(DISMISSED_FILE, Context.MODE_PRIVATE) }
    private var hits: List<OverlapHit> = emptyList()

    /**
     * Declared scopes by package, read once the detail page asked ([scopesWanted]) and again after
     * every scan, so a module found later or updated meanwhile is covered (the scanner caches per
     * build, so an unchanged module costs nothing). Worker only.
     */
    private var scopes: Map<String, DeclaredScope> = emptyMap()
    private var scopesWanted = false

    /** A scan is running; a refresh meanwhile only asks for one more pass ([again]). Both on [worker]. */
    private var scanning = false
    private var again = false

    /**
     * Looks for overlapping modules; called on resume and when packages change. Calls are
     * coalesced: one scan at a time, and at most one more after it, however many requests came.
     */
    fun refresh() {
        scope.launch(worker) {
            if (scanning) {
                again = true
                return@launch
            }
            scanning = true
            try {
                do {
                    again = false
                    hits = withContext(Dispatchers.IO) {
                        runCatching { scanner.overlapping() }.getOrDefault(emptyList())
                    }
                    if (scopesWanted) scopes = scanner.scopesOf(hits)
                    onChange()
                } while (again)
            } finally {
                scanning = false
            }
        }
    }

    override fun dismiss() {
        scope.launch(worker) {
            val all = dismissed() + hits.flatMap { hit -> hit.areas.map { dismissKey(hit.packageName, it) } }
            runCatching { dismissedStore.edit { putStringSet(DISMISSED_KEY, all) } }
            onChange()
        }
    }

    override fun restoreHint() {
        scope.launch(worker) {
            runCatching { dismissedStore.edit { remove(DISMISSED_KEY) } }
            onChange()
        }
    }

    override fun loadScopes() {
        scope.launch(worker) {
            scopesWanted = true
            scopes = scanner.scopesOf(hits)
            onChange()
        }
    }

    /** The hint to show, or `null`. */
    fun ui(): ConflictUi? {
        val seen = dismissed()
        val visible = modules().map { module ->
            module.copy(areas = module.areas.filter { dismissKey(module.packageName, it) !in seen })
        }
        return ConflictUi.of(visible)
    }

    /** Every overlapping module, dismissed ones included, or `null` when there is none. */
    fun all(): ConflictUi? = ConflictUi.of(modules())

    /** Whether a module and area found now is dismissed from the hint (older or stale entries do not count). */
    val anyDismissed: Boolean
        get() {
            val seen = dismissed()
            return seen.isNotEmpty() && hits.any { hit -> hit.areas.any { dismissKey(hit.packageName, it) in seen } }
        }

    private fun modules(): List<ConflictModule> = hits.map {
        val scope = scopes[it.packageName]
        ConflictModule(it.packageName, it.label, it.areas.toList(), scope ?: DeclaredScope.Unknown, scope != null)
    }

    /**
     * Turns off [switches] in one commit, on the worker; the result undoes exactly that ([restore]).
     * `null` when nothing changed: everything was already off (a second tap before the page
     * updated, so the first undo is kept) or the preferences could not be written.
     */
    override suspend fun turnOff(switches: List<SwitchOff>): TurnOffRestore? = withContext(worker) {
        val target = prefs() ?: return@withContext null
        val raw = runCatching { target.all }.getOrNull() ?: return@withContext null
        // What the screens show: writes of ours still on their way count.
        val current = pendingWrites.overlay(raw)
        val changed = switches.map { switch -> keysOf(switch, current).filter { current[it] != false } }
            .filter { it.isNotEmpty() }
        if (changed.isEmpty()) return@withContext null
        val keys = changed.flatten().distinct()
        val shared = switches.filter(::isShared).flatMap { keysOf(it, current) }.filterTo(HashSet()) { it in keys }
        shared.forEach { pendingWrites.put(it, false) }
        onChange()
        // Committed on the worker, so a call queued behind this one already reads the result.
        // KTX edit(commit = true) drops commit()'s result, which decides here.
        @SuppressLint("UseKtx")
        val written = runCatching {
            target.edit().apply { keys.forEach { putBoolean(it, false) } }.commit()
        }.getOrDefault(false)
        if (!written) {
            shared.forEach(pendingWrites::remove)
            onChange()
            return@withContext null
        }
        TurnOffRestore(keys.associateWith { current[it] as? Boolean }, shared, changed.size)
    }

    /** Puts back exactly what [turnOff] changed: each value as it was, or no value where none was stored. */
    override fun restore(restore: TurnOffRestore) {
        scope.launch(worker) {
            val target = prefs() ?: return@launch
            // Only switches that were on were turned off: unstored ones were on by default.
            restore.shared.forEach { pendingWrites.put(it, restore.previous[it] ?: true) }
            onChange()
            val written = runCatching {
                target.edit {
                    restore.previous.forEach { (key, value) ->
                        if (value == null) remove(key) else putBoolean(key, value)
                    }
                }
            }
            if (written.isFailure) {
                restore.shared.forEach(pendingWrites::remove)
                onChange()
            }
        }
    }

    /** Dismissed `package|AREA` pairs; entries of an older format (package only) are simply not matched. */
    private fun dismissed(): Set<String> =
        runCatching { dismissedStore.getStringSet(DISMISSED_KEY, null) }.getOrNull().orEmpty()

    private fun dismissKey(packageName: String, area: OverlapArea) = "$packageName|${area.name}"

    private companion object {
        const val DISMISSED_FILE = "conflict"
        const val DISMISSED_KEY = "dismissed"
    }
}

/** The declared scopes of [hits], read off the main thread; modules no longer found are not in the result. */
private suspend fun ModuleScanner.scopesOf(hits: List<OverlapHit>): Map<String, DeclaredScope> {
    val packages = hits.map { it.packageName }
    return withContext(Dispatchers.IO) {
        packages.associateWith { runCatching { declaredScope(it) }.getOrDefault(DeclaredScope.Unknown) }
    }
}
