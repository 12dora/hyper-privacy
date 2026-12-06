package io.github.hyperprivacy.rootless

import android.app.job.JobParameters
import android.app.job.JobService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Periodic retry while rootless mode is on and this boot's cuts are not verified
 * ([RootlessSchedule]). A run starts this process (so a running Shizuku hands over its binder),
 * gives the binder a few seconds and applies once ([RootlessBoot.runOnce]); a run after this
 * boot was verified does not contact Shizuku. No network or other constraints.
 */
internal class RootlessJobService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onStartJob(params: JobParameters): Boolean {
        scope.launch {
            try {
                RootlessBoot.runOnce(applicationContext, BINDER_WAIT_MS)
            } finally {
                runCatching { jobFinished(params, false) }
            }
        }
        return true
    }

    /** The engine finishes an apply on its own scope; the next period simply tries again. */
    override fun onStopJob(params: JobParameters): Boolean = false

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private companion object {
        /** Shizuku delivers its binder within moments of the process start. */
        const val BINDER_WAIT_MS = 5_000L
    }
}
