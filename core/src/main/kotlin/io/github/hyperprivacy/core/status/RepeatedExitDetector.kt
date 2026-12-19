package io.github.hyperprivacy.core.status

/** Classified cause of one historical process exit, mapped from platform exit metadata. */
public enum class ExitReason {
    CRASH,
    CRASH_NATIVE,
    SIGKILL,
    NORMAL,
    USER,
    LOW_MEMORY,
    OTHER,
}

/**
 * Minimal structured metadata of one historical process exit. Never holds raw traces, logs, or
 * free-form descriptions.
 */
public data class ProcessExitRecord(
    val processName: String,
    val pid: Int,
    val reason: ExitReason,
    val foreground: Boolean,
    val timestamp: Long,
)

/**
 * Pure detector for repeated abnormal foreground exits of an app's main process.
 *
 * Matches only when the main process ([ProcessExitRecord.processName] == `packageName`) has at
 * least [MIN_CONSECUTIVE] consecutive distinct foreground crashes, native crashes, or SIGKILLs
 * within the last [WINDOW_MS] (no earlier than device boot or the package's last update, and no
 * later than `now`). Exits of other processes are ignored; invalid or future timestamps are
 * rejected; any non-matching main-process exit (normal exit, user stop, low-memory kill,
 * background exit, or other reason) resets the consecutive streak.
 */
public object RepeatedExitDetector {
    public const val MIN_CONSECUTIVE: Int = 3
    public const val WINDOW_MS: Long = 120_000L
    public const val MAX_HISTORY: Int = 32

    public val knownLaunchers: Set<String> = setOf(
        "com.miui.home",
        "com.mi.android.globallauncher",
        "com.android.launcher3",
    )

    /**
     * Returns the latest matching exit epoch millis when repeated abnormal foreground exits are
     * detected, or `null` otherwise.
     */
    public fun detect(
        packageName: String,
        exits: List<ProcessExitRecord>,
        now: Long,
        bootAt: Long,
        lastUpdateAt: Long,
    ): Long? {
        if (packageName.isEmpty() || now <= 0L || exits.isEmpty()) return null
        val earliest = maxOf(now - WINDOW_MS, bootAt, lastUpdateAt, 1L)
        if (earliest > now) return null

        val matches = exits.asSequence()
            .take(MAX_HISTORY)
            .filter { it.processName == packageName && it.timestamp in earliest..now }
            .sortedByDescending { it.timestamp }
            .takeWhile(::isMatchingAbnormal)
            .distinctBy(::distinctKey)
            .take(MIN_CONSECUTIVE)
            .toList()

        return if (matches.size == MIN_CONSECUTIVE) matches.first().timestamp else null
    }

    private fun isMatchingAbnormal(exit: ProcessExitRecord): Boolean = exit.foreground && when (exit.reason) {
        ExitReason.CRASH, ExitReason.CRASH_NATIVE, ExitReason.SIGKILL -> true
        ExitReason.NORMAL, ExitReason.USER, ExitReason.LOW_MEMORY, ExitReason.OTHER -> false
    }

    private fun distinctKey(exit: ProcessExitRecord): Long = if (exit.pid > 0) exit.pid.toLong() else -exit.timestamp
}
