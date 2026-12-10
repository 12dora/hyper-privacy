package io.github.hyperprivacy.rootless

import android.content.Context
import io.github.hyperprivacy.ModuleConnection
import io.github.hyperprivacy.status.StatusStore
import io.github.hyperprivacy.status.systemReport

/**
 * Whether the LSPosed module enforces the FIREWALL rules itself, in which case rootless mode must
 * stay out of the way: the framework has bound this app ([ModuleConnection]), or the module's
 * system_server half reported this boot (it keeps enforcing until the next reboot even if the
 * module was disabled meanwhile, and it may report before this process is bound).
 */
internal object ModuleGuard {
    @Volatile
    private var statusStore: StatusStore? = null

    /** Reads SharedPreferences: call off the main thread. */
    fun isActive(context: Context): Boolean {
        if (ModuleConnection.service.value != null) return true
        return runCatching {
            val store = statusStore ?: StatusStore(context.applicationContext).also { statusStore = it }
            store.systemReport().reportedThisBoot
        }.getOrDefault(false)
    }
}
