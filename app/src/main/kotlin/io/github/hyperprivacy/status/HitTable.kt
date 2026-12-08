package io.github.hyperprivacy.status

import android.content.SharedPreferences
import androidx.core.content.edit
import io.github.hyperprivacy.core.status.StatusRelay

/** Displayed hits ([StoredStatus.displayedHits]) of one rule in one package. */
internal data class HitRow(val packageName: String, val ruleId: String, val hits: Long)

/**
 * The hit counts the UI shows, read from [StatusStore]'s rule rows ([rules], `package|ruleId`).
 * Clearing moves each row's [StoredStatus.clearedHits] baseline up to its total rather than
 * zeroing it, so rule health keeps the full history. When the counts were cleared lives in
 * [counts], apart from the rule rows, so no scan of those ever sees it. Writes to [rules] hold
 * [STATUS_ROW_LOCK], like every read-modify-write of them.
 */
internal class HitTable(private val rules: SharedPreferences, val counts: SharedPreferences) {
    /**
     * The protected-app rules ([StatusRelay.isProtectedAppRuleId]: SDKs, suspects, app-level rules)
     * of [packages] with displayed hits above zero, read off the main thread. Catalog rules of a
     * package that is also protected are left out: the catalog counts them.
     */
    fun of(packages: Set<String>): List<HitRow> {
        if (packages.isEmpty()) return emptyList()
        return rules.all.mapNotNull { (key, value) ->
            val pkg = key.substringBefore(KEY_SEPARATOR, missingDelimiterValue = "")
            val ruleId = key.substringAfter(KEY_SEPARATOR)
            if (pkg !in packages || !StatusRelay.isProtectedAppRuleId(ruleId)) return@mapNotNull null
            val hits = StatusRows.decode(value as? String)?.displayedHits ?: 0
            if (hits > 0) HitRow(pkg, ruleId, hits) else null
        }
    }

    /**
     * Restarts every displayed count from zero in one write: each row's baseline becomes its
     * total, which health keeps reading. Stamps the time for [clearedAt].
     */
    fun clear() {
        synchronized(STATUS_ROW_LOCK) {
            rules.edit {
                rules.all.forEach { (key, value) ->
                    val stored = StatusRows.decode(value as? String) ?: return@forEach
                    if (stored.clearedHits != stored.totalHits) {
                        putString(key, StatusRows.encode(stored.copy(clearedHits = stored.totalHits)))
                    }
                }
            }
        }
        counts.edit { putLong(CLEARED_AT_KEY, System.currentTimeMillis()) }
    }

    /** When the counts were last cleared (wall-clock millis), or `null` if never. */
    fun clearedAt(): Long? = counts.getLong(CLEARED_AT_KEY, 0L).takeIf { it > 0 }

    companion object {
        const val KEY_SEPARATOR = "|"
        private const val CLEARED_AT_KEY = "cleared_at"
    }
}
