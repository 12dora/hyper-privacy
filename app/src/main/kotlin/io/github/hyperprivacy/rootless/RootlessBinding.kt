package io.github.hyperprivacy.rootless

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.os.IBinder
import io.github.hyperprivacy.BuildConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku

/**
 * The binding of rootless mode's Shizuku UserService ([RootlessService]). Not thread-safe on its
 * own: [RootlessEngine] calls it only under its mutex. No Shizuku Binder call runs on the main
 * thread.
 */
internal object RootlessBinding {
    private const val BIND_TIMEOUT_MS = 10_000L
    private const val DISCONNECT_TIMEOUT_MS = 2_000L
    private const val PROCESS_SUFFIX = "rootless"

    private var session: Session? = null

    /** A service process may be running (it is stopped by [endSession]). */
    val bound: Boolean get() = session != null

    /**
     * One binding of the service, i.e. one call of [Shizuku.bindUserService]. Callbacks reach it
     * through [Router] while it is [current]; a callback for an older binding then lands here, which
     * is harmless: every live binder of this service is the same narrow interface.
     */
    private class Session {
        val connected = CompletableDeferred<IRootlessService?>()
        val disconnected = CompletableDeferred<Unit>()

        @Volatile
        var remote: IRootlessService? = null

        /** A live binder arrived: Shizuku linked to its death and cleans up its cache when it exits. */
        @Volatile
        var linked = false
    }

    @Volatile
    private var current: Session? = null

    /**
     * The only [ServiceConnection] ever handed to Shizuku, with one fixed tag ([userServiceArgs]).
     * Shizuku 13.1.5 caches its connection bookkeeping per tag and `unbindUserService(remove = true)`
     * never clears that cache, so this keeps it at one entry holding this one object: re-binding
     * adds nothing to a set Shizuku may be walking on the main thread, and a binding that never
     * connected is simply reused by the next bind. Shizuku calls back on the main thread.
     */
    private object Router : ServiceConnection {
        // No Binder call here (main thread): connect() checks the binder is alive.
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val target = current ?: return
            val remote = binder?.let { IRootlessService.Stub.asInterface(it) } ?: return
            target.remote = remote
            target.connected.complete(remote)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            val target = current ?: return
            target.remote = null
            target.connected.complete(null)
            target.disconnected.complete(Unit)
        }
    }

    /** The connected service, binding it first if needed; `null` when that fails or times out. */
    suspend fun connect(context: Context): IRootlessService? {
        session?.remote?.takeIf { alive(it) }?.let { return it }
        endSession()
        val next = Session()
        session = next
        current = next
        if (runCatching { Shizuku.bindUserService(userServiceArgs(context), Router) }.isFailure) {
            endSession()
            return null
        }
        // A dead-on-arrival binder counts as no binder: Shizuku could not link to its death either.
        val remote = withTimeoutOrNull(BIND_TIMEOUT_MS) { next.connected.await() }?.takeIf { alive(it) }
        next.linked = remote != null
        if (remote == null) endSession()
        return remote
    }

    /**
     * Stops the session's service process (`remove = true`, a Binder call made here, off the main
     * thread). If it had connected, Shizuku's death handling then clears its cached connection on
     * the main thread: wait for that, then let the main thread finish the callback it is running
     * (an empty hop to Main, no Binder call), so the next bind never races it. A binding that
     * never connected leaves its cache entry for the next bind to reuse.
     */
    suspend fun endSession() {
        val ending = session ?: return
        session = null
        args?.let { userService -> runCatching { Shizuku.unbindUserService(userService, Router, true) } }
        if (ending.linked) {
            withTimeoutOrNull(DISCONNECT_TIMEOUT_MS) { ending.disconnected.await() }
            withContext(Dispatchers.Main) {
                // Nothing to do: reaching the main thread means the callback it was running has ended.
            }
        }
        ending.connected.complete(null)
    }

    @Volatile
    private var args: Shizuku.UserServiceArgs? = null

    /**
     * Not a daemon: Shizuku stops the service with this app's process. The version restarts a
     * service left over from an older build of this app. One fixed tag (see [Router]).
     */
    private fun userServiceArgs(context: Context): Shizuku.UserServiceArgs = args ?: run {
        val component = ComponentName(context.packageName, RootlessService::class.java.name)
        Shizuku.UserServiceArgs(component)
            .tag(PROCESS_SUFFIX)
            .daemon(false)
            .processNameSuffix(PROCESS_SUFFIX)
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)
            .also { args = it }
    }

    private fun alive(remote: IRootlessService): Boolean =
        runCatching { remote.asBinder().pingBinder() }.getOrDefault(false)
}
