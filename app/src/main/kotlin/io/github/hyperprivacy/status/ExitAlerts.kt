package io.github.hyperprivacy.status

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlin.math.abs

/** Private, non-backed-up exit alerts: one signed [Long] per package (>0 active, <0 dismissed). */
internal class ExitAlerts internal constructor(private val prefsProvider: () -> SharedPreferences) {
    private val prefs: SharedPreferences by lazy { prefsProvider() }

    constructor(context: Context) : this(
        { (context.applicationContext ?: context).getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE) },
    )

    fun record(alerts: Map<String, Long>, now: Long) {
        if (alerts.isEmpty() || now <= 0L) return
        val cutoff = (now - WINDOW_MS).coerceAtLeast(1L)
        val valid = alerts.filter { (pkg, at) -> pkg.isNotEmpty() && at in cutoff..now }
        if (valid.isEmpty()) return
        val recorded = update(cutoff) { current, puts ->
            valid.forEach { (pkg, at) -> if (at > abs(current[pkg] ?: 0L)) puts[pkg] = at }
        }
        if (recorded) mutableUpdates.tryEmit(Unit)
    }

    fun recent(now: Long): Map<String, Long> {
        if (now <= 0L) return emptyMap()
        val cutoff = (now - WINDOW_MS).coerceAtLeast(1L)
        synchronized(LOCK) {
            val (current, stale) = load(cutoff)
            if (stale.isNotEmpty()) prefs.edit { stale.forEach(::remove) }
            return current.filterValues { it in cutoff..now }
        }
    }

    fun dismiss(packageName: String, timestamp: Long) {
        if (packageName.isEmpty() || timestamp <= 0L) return
        update(cutoff = 1L) { current, puts ->
            val prev = current[packageName]
            if (prev == null || timestamp > abs(prev) || timestamp == prev) {
                puts[packageName] = -timestamp
            }
        }
    }

    private fun update(cutoff: Long, mutate: (Map<String, Long>, MutableMap<String, Long>) -> Unit): Boolean =
        synchronized(LOCK) {
            val (current, remove) = load(cutoff)
            val puts = HashMap<String, Long>()
            mutate(current, puts)
            current.putAll(puts)
            if (current.size > MAX_ENTRIES) {
                current.entries.sortedByDescending { abs(it.value) }.drop(MAX_ENTRIES).forEach { (pkg, _) ->
                    puts.remove(pkg)
                    remove += pkg
                }
            }
            if (puts.isNotEmpty() || remove.isNotEmpty()) {
                prefs.edit {
                    remove.forEach(::remove)
                    puts.forEach(::putLong)
                }
            }
            puts.isNotEmpty()
        }

    private fun load(cutoff: Long): Pair<HashMap<String, Long>, MutableSet<String>> {
        val current = HashMap<String, Long>()
        val remove = HashSet<String>()
        prefs.all.forEach { (key, raw) ->
            val v = (raw as? Long)?.takeIf { it != 0L && it != Long.MIN_VALUE && abs(it) >= cutoff }
            if (key.isNotEmpty() && v != null) current[key] = v else remove += key
        }
        return current to remove
    }

    internal companion object {
        const val FILE_NAME = "exit_alerts"
        const val WINDOW_MS = 15 * 60_000L
        const val MAX_ENTRIES = 128
        private val LOCK = Any()
        private val mutableUpdates = MutableSharedFlow<Unit>(
            extraBufferCapacity = 1,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )

        /** Emits in-process whenever [record] persists at least one newer alert timestamp. */
        val updates: SharedFlow<Unit> = mutableUpdates.asSharedFlow()
    }
}
