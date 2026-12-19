package io.github.hyperprivacy.xposed

import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.Context
import android.content.pm.PackageManager
import android.os.Process
import android.os.SystemClock
import android.system.OsConstants
import io.github.hyperprivacy.core.status.ExitReason
import io.github.hyperprivacy.core.status.ProcessExitRecord
import io.github.hyperprivacy.core.status.ProcessMeta
import io.github.hyperprivacy.core.status.RepeatedExitDetector
import io.github.hyperprivacy.core.status.StatusBatch
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Queries bounded historical exit reasons for this app's own package in the main process only,
 * feeds structured metadata (no traces or raw logs) into [RepeatedExitDetector], and immediately
 * ships an alert [ProcessMeta] batch when a repeated abnormal foreground exit sequence is found.
 */
internal class RepeatedExitProbe(
    private val log: HookLog,
    private val context: () -> Context?,
    private val delivery: ReportDelivery,
    private val executor: () -> ScheduledExecutorService,
) {
    private val scheduled = AtomicBoolean(false)

    /**
     * Schedules one asynchronous probe on the shared worker thread after [PROBE_DELAY_MS] when
     * running in the app's main process (`Application.getProcessName() == packageName`).
     */
    fun schedule(packageName: String) {
        if (packageName in RepeatedExitDetector.knownLaunchers) return
        if (Application.getProcessName() != packageName) return
        if (!scheduled.compareAndSet(false, true)) return
        log.guard("schedule repeated exit probe") {
            executor().schedule({ probe(packageName) }, PROBE_DELAY_MS, TimeUnit.MILLISECONDS)
        } ?: scheduled.set(false)
    }

    private fun probe(packageName: String) {
        log.guard("repeated exit probe") {
            val ctx = context() ?: return@guard
            if (ctx.packageName != packageName) return@guard
            val am = ctx.getSystemService(ActivityManager::class.java) ?: return@guard
            val reasons = am.getHistoricalProcessExitReasons(packageName, ALL_PIDS, RepeatedExitDetector.MAX_HISTORY)
            if (reasons.size < RepeatedExitDetector.MIN_CONSECUTIVE) return@guard
            val now = System.currentTimeMillis()
            val elapsed = SystemClock.elapsedRealtime()
            val info = ctx.packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
            val repeatedExitAt = RepeatedExitDetector.detect(
                packageName = packageName,
                exits = reasons.map(::toRecord),
                now = now,
                bootAt = now - elapsed,
                lastUpdateAt = info.lastUpdateTime,
            )?.takeIf { it > 0L } ?: return@guard
            val startedAt = now - (elapsed - Process.getStartElapsedRealtime())
            val meta = ProcessMeta(packageName, info.longVersionCode, startedAt, repeatedExitAt)
            delivery.send(StatusBatch(meta = listOf(meta)))
        }
    }

    private fun toRecord(info: ApplicationExitInfo): ProcessExitRecord = ProcessExitRecord(
        processName = info.processName,
        pid = info.pid,
        reason = classifyReason(info.reason, info.status),
        foreground = info.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND,
        timestamp = info.timestamp,
    )

    private fun classifyReason(reason: Int, status: Int): ExitReason = when (reason) {
        ApplicationExitInfo.REASON_CRASH -> ExitReason.CRASH
        ApplicationExitInfo.REASON_CRASH_NATIVE -> ExitReason.CRASH_NATIVE
        ApplicationExitInfo.REASON_SIGNALED -> classifySignal(status)
        ApplicationExitInfo.REASON_EXIT_SELF -> ExitReason.NORMAL
        ApplicationExitInfo.REASON_USER_REQUESTED, ApplicationExitInfo.REASON_USER_STOPPED -> ExitReason.USER
        ApplicationExitInfo.REASON_LOW_MEMORY -> ExitReason.LOW_MEMORY
        else -> ExitReason.OTHER
    }

    private fun classifySignal(status: Int): ExitReason =
        if (status == OsConstants.SIGKILL) ExitReason.SIGKILL else ExitReason.OTHER

    private companion object {
        const val PROBE_DELAY_MS = 350L
        const val ALL_PIDS = 0
    }
}
