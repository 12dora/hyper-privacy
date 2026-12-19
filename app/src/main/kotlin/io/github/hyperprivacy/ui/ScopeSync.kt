package io.github.hyperprivacy.ui

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Immutable
import androidx.core.content.edit
import io.github.hyperprivacy.core.rule.Catalog
import io.github.hyperprivacy.core.scope.DeviceCoverage
import io.github.hyperprivacy.core.scope.InjectionPolicy
import io.github.hyperprivacy.core.scope.ScopeBatch
import io.github.hyperprivacy.status.bootTimeMillis
import io.github.libxposed.service.XposedService
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/** Outcome of a scope request, shown once as a snackbar. */
internal enum class ScopeResult {
    /** Apps were added; they pick the module up when they next start. */
    APPROVED,

    /** system_server was added: the device must restart. */
    APPROVED_REBOOT,

    /** LSPosed refused, or the user declined. */
    DENIED,

    /** LSPosed did not answer in time; its notification may still be pending. */
    NO_RESPONSE,

    /** The framework could not take the request at all. */
    UNSUPPORTED,
}

/** Installed targets the module is not injected into. Empty means the Home row is hidden. */
@Immutable
internal data class ScopeUi(
    val missingApps: Int = 0,
    val systemMissing: Boolean = false,
    val requesting: Boolean = false,
) {
    val isEmpty: Boolean get() = missingApps == 0 && !systemMissing
}

/**
 * Keeps the UI in step with the device: which catalog apps are installed ([refreshApps]) and whether
 * the LSPosed scope covers them. LSPosed does not add apps that are installed after the module was
 * enabled, so the gap is computed on resume and closed only when the user asks ([request]); nothing
 * is ever requested automatically.
 *
 * Requests go through the module-wide [ScopeBroker], shared with tracker protection, so the two never
 * replace each other's LSPosed notification; this class judges only its own share of each answer.
 *
 * State is confined to [worker]; binder callbacks hop onto it. [service], [installed] and
 * [refreshApps] are called there too.
 */
internal class ScopeSync(
    private val scope: CoroutineScope,
    private val worker: CoroutineDispatcher,
    private val rebootFlag: RebootFlag,
    private val broker: ScopeBroker,
    private val service: () -> XposedService?,
    private val installed: () -> Set<String>?,
    private val refreshApps: () -> Unit,
    private val onChange: () -> Unit,
    private val onChecked: (Set<String>?) -> Unit = {},
) : ScopeModel {
    /** Every scope request outcome, the catalog's and tracker protection's, merged per answer by the broker. */
    override val messages: Flow<ScopeResult> get() = broker.messages

    private var missing: List<String> = emptyList()

    init {
        broker.register(ScopeBroker.Client.CATALOG, onChange, ::onAnswer)
    }

    /** Whether the LSPosed scope covers system_server; `null` while unknown (no service, binder error). */
    var systemInScope: Boolean? = null
        private set

    val ui: ScopeUi
        get() = ScopeUi(
            missingApps = missing.count { it != Catalog.SYSTEM_SCOPE },
            systemMissing = Catalog.SYSTEM_SCOPE in missing,
            // A request that timed out leaves the button back, so the user can ask again.
            requesting = broker.requesting(ScopeBroker.Client.CATALOG).isNotEmpty(),
        )

    /** Whether system_server was added to the scope since this boot started. */
    val rebootPending: Boolean get() = rebootFlag.isPending

    /**
     * Re-reads installed apps and the granted scope. Called on resume and when a package is added or
     * removed while the UI is visible; safe from any thread.
     */
    fun refresh() {
        scope.launch(worker) {
            refreshApps()
            check()
            onChange()
        }
    }

    /** Asks LSPosed to add the missing entries; it shows its own approval prompt. Only ever on a user tap. */
    override fun request() {
        scope.launch(worker) { requestNow() }
    }

    /**
     * Re-reads the granted scope; worker only. Unknown (no service, binder error) hides the row. Entries
     * found granted (e.g. added in the LSPosed manager) are no longer asked for, and excluded packages
     * left in scope by older versions are removed.
     */
    fun check() {
        val apps = installed()
        val target = service()
        val granted = target?.let { runCatching { it.scope }.getOrNull() }
        var effective = granted?.toSet()
        if (target != null && granted != null) {
            val excluded = InjectionPolicy.excludedIn(granted)
            if (excluded.isNotEmpty() && runCatching { target.removeScope(excluded) }.isSuccess) {
                effective = effective?.minus(excluded.toSet())
            }
            broker.remove(ScopeBroker.Client.CATALOG, granted)
        }
        missing = if (apps == null || effective == null) emptyList() else DeviceCoverage.missingScope(apps, effective)
        systemInScope = if (apps == null || effective == null) null else Catalog.SYSTEM_SCOPE !in missing
        onChecked(effective)
    }

    private fun requestNow() {
        if (missing.isEmpty() || service() == null) return
        if (broker.requesting(ScopeBroker.Client.CATALOG).isNotEmpty()) return
        broker.request(ScopeBroker.Client.CATALOG, missing)
        onChange()
    }

    /**
     * The catalog's share of one answered request: what to tell the user, or `null`. Only the first
     * answer counts, and only for entries still waiting on it (see `ScopeBatch.Part.current`); later
     * ones just refresh.
     */
    private fun onAnswer(part: ScopeBatch.Part, first: Boolean, result: ScopeResult): ScopeResult? {
        if (Catalog.SYSTEM_SCOPE in part.approved) rebootFlag.mark()
        if (result != ScopeResult.NO_RESPONSE) check()
        if (!first || part.current.isEmpty()) return null
        // Said once, by the answer that added it: an approval repeating an earlier one adds nothing.
        val systemNow = Catalog.SYSTEM_SCOPE in part.approved && Catalog.SYSTEM_SCOPE in part.current
        return if (systemNow && result == ScopeResult.APPROVED) ScopeResult.APPROVED_REBOOT else result
    }
}

/** Remembers, across app restarts, that system_server joined the scope and the device has not restarted since. */
internal class RebootFlag(context: Context) {
    private val prefs: SharedPreferences by lazy {
        context.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)
    }

    val isPending: Boolean get() = prefs.getLong(KEY, 0L) >= bootTimeMillis()

    fun mark() = prefs.edit { putLong(KEY, System.currentTimeMillis()) }

    private companion object {
        const val FILE_NAME = "scope"
        const val KEY = "system_added_at"
    }
}
