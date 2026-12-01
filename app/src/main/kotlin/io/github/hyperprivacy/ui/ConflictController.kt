package io.github.hyperprivacy.ui

import android.content.Context
import androidx.core.content.edit
import io.github.hyperprivacy.conflict.ModuleScanner
import io.github.hyperprivacy.core.conflict.DeclaredScope
import io.github.hyperprivacy.core.conflict.OverlapArea
import io.github.hyperprivacy.core.conflict.OverlapHit
import io.github.hyperprivacy.core.conflict.SwitchOff
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
    /** The preference writes of [turnOff] and [restore]. */
    private val writes: ConflictWrites,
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
            val asked = hits
            val loaded = scanner.scopesOf(asked)
            // A scan finished meanwhile and read the scopes of what it found: those are newer.
            scopes = if (hits == asked) {
                loaded
            } else {
                hits.mapNotNull { hit ->
                    (scopes[hit.packageName] ?: loaded[hit.packageName])?.let { hit.packageName to it }
                }.toMap()
            }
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

    /** Turns off [switches] in one commit, on the worker; the result undoes exactly that ([restore]). */
    override suspend fun turnOff(switches: List<SwitchOff>): TurnOffRestore? = withContext(worker) {
        writes.turnOff(switches)
    }

    /** Puts back exactly what [turnOff] changed. */
    override fun restore(restore: TurnOffRestore) {
        scope.launch(worker) { writes.restore(restore) }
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
