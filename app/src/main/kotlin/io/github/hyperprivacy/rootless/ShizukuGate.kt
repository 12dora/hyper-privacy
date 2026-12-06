package io.github.hyperprivacy.rootless

import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.HandlerThread
import io.github.hyperprivacy.ui.rootless.ShizukuState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import rikka.shizuku.Shizuku

/**
 * Process-wide view of Shizuku, kept current by its binder received/dead and permission-result
 * listeners. Those run on a background thread of ours ([handler]): computing the state makes
 * Binder calls, which must stay off the main thread. Every Shizuku API call is guarded: they throw
 * while no binder has been received (or after it died), and nothing here may crash the app.
 *
 * A server older than API 11 ([Shizuku.isPreV11]) is reported as [ShizukuState.NOT_RUNNING]: this
 * client cannot talk to it, and updating and restarting Shizuku is the fix either way. A running
 * binder counts even without the manager app (Sui provides the same API).
 */
internal object ShizukuGate {
    const val MANAGER_PACKAGE = "moe.shizuku.privileged.api"
    private const val REQUEST_CODE = 0x5a1

    private val mutableStatus = MutableStateFlow(ShizukuState.NOT_INSTALLED)
    val status: StateFlow<ShizukuState> = mutableStatus.asStateFlow()

    /** Set by [init]; a PackageManager rather than a Context, so no Context lives in a static field. */
    @Volatile
    private var packageManager: PackageManager? = null

    /** Not the object's monitor: [init] holds that on the main thread. */
    private val refreshLock = Any()

    private val handler: Handler by lazy {
        Handler(HandlerThread("HyperPrivacyShizuku").apply { start() }.looper)
    }

    private val onBinderReceived = Shizuku.OnBinderReceivedListener { refresh() }
    private val onBinderDead = Shizuku.OnBinderDeadListener { refresh() }
    private val onPermissionResult = Shizuku.OnRequestPermissionResultListener { _, _ -> refresh() }

    /**
     * Registers the listeners once per process; the sticky one also reports a binder that already
     * arrived. Cheap on the calling (main) thread: the first state is computed on [handler].
     */
    @Synchronized
    fun init(context: Context) {
        if (packageManager != null) return
        packageManager = context.applicationContext.packageManager
        handler.post { refresh() }
        runCatching {
            Shizuku.addBinderReceivedListenerSticky(onBinderReceived, handler)
            Shizuku.addBinderDeadListener(onBinderDead, handler)
            Shizuku.addRequestPermissionResultListener(onPermissionResult, handler)
        }
    }

    /** Re-reads the state (e.g. after the user installed or opened the manager). Binder calls: not on main. */
    fun refresh(): ShizukuState = synchronized(refreshLock) {
        // Computing and publishing together: a slower caller cannot overwrite a newer state (e.g. a
        // binder death seen on the listener thread) with the stale one it computed before.
        compute().also { mutableStatus.value = it }
    }

    /**
     * Asks Shizuku for access; call only from a user action, off the main thread. Returns `false`
     * when Shizuku will not show its dialog (the user chose "deny and don't ask again", or it is not
     * running): the caller should send the user to the manager app instead.
     */
    fun requestPermission(): Boolean = runCatching {
        if (!alive() || Shizuku.shouldShowRequestPermissionRationale()) {
            false
        } else {
            Shizuku.requestPermission(REQUEST_CODE)
            true
        }
    }.getOrDefault(false)

    private fun compute(): ShizukuState {
        if (!alive()) return notRunning()
        val granted = runCatching { Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }.getOrNull()
        return when {
            granted == true -> ShizukuState.READY

            // It throws once the binder is gone: that is "not running", not "no permission".
            granted == null && !alive() -> notRunning()

            else -> ShizukuState.NO_PERMISSION
        }
    }

    private fun alive(): Boolean = runCatching { Shizuku.pingBinder() && !Shizuku.isPreV11() }.getOrDefault(false)

    private fun notRunning(): ShizukuState =
        if (managerInstalled()) ShizukuState.NOT_RUNNING else ShizukuState.NOT_INSTALLED

    private fun managerInstalled(): Boolean {
        val pm = packageManager ?: return false
        return runCatching {
            pm.getPackageInfo(MANAGER_PACKAGE, PackageManager.PackageInfoFlags.of(0))
        }.isSuccess
    }
}
