package io.github.hyperprivacy.rootless

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Enabled only while rootless mode is on or a clean-up is pending ([RootlessSchedule]). Receiving
 * the boot broadcast starts this process, so a running Shizuku hands over its binder and
 * [RootlessBoot] applies; it also schedules the retry job for a Shizuku started later.
 *
 * A reboot removed every cut, so a clean-up still pending from the last boot is done by now.
 */
internal class RootlessBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val app = context.applicationContext
        val result = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                runCatching {
                    val store = RootlessStore(app)
                    if (store.cleanupPending) store.settle(store.generation, done = true)
                    RootlessSchedule.sync(app, store)
                }
            } finally {
                result.finish()
            }
        }
    }
}
