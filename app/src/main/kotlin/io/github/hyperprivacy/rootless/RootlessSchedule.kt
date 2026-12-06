package io.github.hyperprivacy.rootless

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings

/**
 * Gets this process started after a reboot so rootless mode can apply again. Shizuku (13.6) hands
 * its binder only to apps whose process starts while its server runs; it does not push it to us
 * when it starts later. So:
 *
 * - [RootlessBootReceiver] is enabled while rootless mode is on (or a clean-up is pending): the
 *   boot broadcast starts the process, and [RootlessBoot] applies if Shizuku already runs.
 * - [RootlessJobService], a periodic job, is scheduled while rootless mode is on and this boot's
 *   cuts are not verified yet: each run starts the process and applies if Shizuku runs by then.
 *   Once a reconcile verified everything this boot, the job is cancelled until the next boot.
 *
 * Both are off whenever rootless mode is off and nothing is left to clean up. Binder calls: call
 * off the main thread.
 */
internal object RootlessSchedule {
    /** "No boot": never equal to [bootCount]. */
    const val NO_BOOT = -1

    private const val JOB_ID = 0x5a17
    private const val PERIOD_MS = 15 * 60 * 1000L

    /** What was last applied in this process (receiver enabled, job scheduled); `null`: unknown. */
    @Volatile
    private var applied: Pair<Boolean, Boolean>? = null

    /** This boot's number (`Settings.Global.BOOT_COUNT`, readable without permission); [NO_BOOT] if unknown. */
    fun bootCount(context: Context): Int =
        runCatching { Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, NO_BOOT) }
            .getOrDefault(NO_BOOT)

    /** Every cut the switches want was verified in this boot: nothing to retry until the next one. */
    fun verifiedThisBoot(context: Context, store: RootlessStore): Boolean {
        val boot = bootCount(context)
        return boot != NO_BOOT && store.verifiedBoot == boot
    }

    /** Makes the receiver and the job match [store]; cheap when nothing changed in this process. */
    @Synchronized
    fun sync(context: Context, store: RootlessStore) {
        val app = context.applicationContext
        val receiver = store.enabled || store.cleanupPending
        val job = store.enabled && !verifiedThisBoot(app, store)
        if (applied == (receiver to job)) return
        runCatching {
            setReceiver(app, receiver)
            setJob(app, job)
            applied = receiver to job
        }
    }

    /**
     * Cancels the retry job until the next boot (the module enforces the rules this boot). The boot
     * receiver stays as it is and schedules the job again after a reboot if it is still needed.
     */
    @Synchronized
    fun stopRetries(context: Context) {
        runCatching {
            setJob(context.applicationContext, scheduled = false)
            applied = applied?.copy(second = false)
        }
    }

    private fun setReceiver(context: Context, enabled: Boolean) {
        val state = if (enabled) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        } else {
            PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
        }
        context.packageManager.setComponentEnabledSetting(
            ComponentName(context, RootlessBootReceiver::class.java),
            state,
            PackageManager.DONT_KILL_APP,
        )
    }

    private fun setJob(context: Context, scheduled: Boolean) {
        val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
        if (!scheduled) {
            scheduler.cancel(JOB_ID)
            return
        }
        // Re-scheduling would restart the period; keep a job that is already pending.
        if (scheduler.getPendingJob(JOB_ID) != null) return
        val job = JobInfo.Builder(JOB_ID, ComponentName(context, RootlessJobService::class.java))
            .setPeriodic(PERIOD_MS)
            .setPersisted(true)
            .build()
        scheduler.schedule(job)
    }
}
