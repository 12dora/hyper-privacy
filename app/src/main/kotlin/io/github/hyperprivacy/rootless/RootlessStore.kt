package io.github.hyperprivacy.rootless

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import io.github.hyperprivacy.core.config.ConfigCodec
import io.github.hyperprivacy.core.rule.Rule
import java.util.concurrent.atomic.AtomicLong

/**
 * Rootless mode's switches, in a local preferences file of this app: LSPosed's remote preferences
 * do not exist without the module, and these switches must not change what the module does once
 * it is installed. Rule keys reuse the `rule.<id>` schema ([ConfigCodec.key]); absent means
 * [Rule.defaultOn].
 *
 * Every switch write bumps a process-wide [generation], so a reconcile can tell whether the switches
 * changed while it ran ([settle]). Reads the file on first use: create and use it off the main thread.
 */
internal class RootlessStore(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)

    /** The master switch; off by default (rootless mode is opt-in). */
    val enabled: Boolean get() = prefs.getBoolean(ENABLED_KEY, false)

    /**
     * Set while cuts may remain that the switches no longer want (switched off while Shizuku was
     * unavailable, or the clean-up failed); the next reconcile that reaches Shizuku lifts them.
     */
    val cleanupPending: Boolean get() = prefs.getBoolean(CLEANUP_KEY, false)

    /**
     * The boot ([RootlessSchedule.bootCount]) in which a reconcile last verified every cut the
     * switches want; reset by any switch write and by a failed apply. Cuts are lost on reboot, so
     * only a match with the current boot means "nothing left to do".
     */
    val verifiedBoot: Int get() = prefs.getInt(VERIFIED_KEY, RootlessSchedule.NO_BOOT)

    fun setVerifiedBoot(boot: Int) {
        prefs.edit { putInt(VERIFIED_KEY, boot) }
    }

    /** Changes with every switch write in this process. */
    val generation: Long get() = GENERATION.get()

    fun isEnabled(rule: Rule): Boolean = prefs.getBoolean(ConfigCodec.key(rule.id), rule.defaultOn)

    /**
     * Turning something off while rootless mode is on marks the clean-up as pending in the same
     * step, so no reconcile can miss it. With the mode off nothing is cut, so nothing is pending.
     */
    fun setEnabled(on: Boolean) {
        write(ENABLED_KEY, on)
    }

    fun setRuleEnabled(ruleId: String, on: Boolean) {
        write(ConfigCodec.key(ruleId), on)
    }

    private fun write(key: String, on: Boolean) {
        synchronized(LOCK) {
            val wasEnabled = prefs.getBoolean(ENABLED_KEY, false)
            prefs.edit {
                putBoolean(key, on)
                if (!on && wasEnabled) putBoolean(CLEANUP_KEY, true)
                putInt(VERIFIED_KEY, RootlessSchedule.NO_BOOT)
            }
            GENERATION.incrementAndGet()
        }
    }

    /**
     * Records the outcome of a reconcile that computed its targets at [generation]: [done] (the
     * device matches the switches, or a reboot removed every cut) clears [cleanupPending]; a
     * failure leaves it as it is (a failed turn-on leaves nothing to clean up). Does nothing and
     * returns `false` when the switches changed meanwhile: the outcome is stale and the caller
     * must run again. Atomic with the switch writes.
     */
    fun settle(generation: Long, done: Boolean): Boolean = synchronized(LOCK) {
        if (GENERATION.get() != generation) return@synchronized false
        if (done) prefs.edit { putBoolean(CLEANUP_KEY, false) }
        true
    }

    private companion object {
        const val FILE_NAME = "rootless"
        const val ENABLED_KEY = "enabled"
        const val CLEANUP_KEY = "cleanup"
        const val VERIFIED_KEY = "verified_boot"

        /** Shared by every instance: they all edit the same (process-cached) preferences file. */
        val LOCK = Any()
        val GENERATION = AtomicLong()
    }
}
