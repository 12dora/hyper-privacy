package io.github.hyperprivacy.status

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.core.content.edit
import io.github.hyperprivacy.core.health.ActivationHistory
import io.github.hyperprivacy.core.status.HookState
import io.github.hyperprivacy.core.status.ObservedEndpoint
import io.github.hyperprivacy.core.status.RuleReport
import io.github.hyperprivacy.core.status.SinkReport
import io.github.hyperprivacy.core.status.saturatingAdd

/**
 * Latest known status of one rule in one package.
 *
 * @property lastHitAt when a report with a non-zero hit delta was last received (receipt time,
 *   so at most one flush interval late); `null` if the rule never blocked anything here.
 * @property activeSince when the rule was first reported ACTIVE after being MISSED or unknown;
 *   `null` while MISSED.
 * @property history whether the rule was ever ACTIVE here on this device, and with which app
 *   version last (since when); survives MISSED reports and reboots.
 * @property lastHitVersion versionCode the package ran at the report that set [lastHitAt]; `null`
 *   if never hit, unknown then, or the row predates it.
 */
internal data class StoredStatus(
    val state: HookState,
    val totalHits: Long,
    val reportedAt: Long,
    val lastHitAt: Long? = null,
    val activeSince: Long? = null,
    val history: ActivationHistory = ActivationHistory.NEVER,
    val lastHitVersion: Long? = null,
) {
    /** Reports from before the current boot say nothing about whether hooks are live now. */
    val isFromCurrentBoot: Boolean get() = reportedAt >= bootTimeMillis()
}

/** Wall-clock time of the current boot. */
internal fun bootTimeMillis(): Long = System.currentTimeMillis() - SystemClock.elapsedRealtime()

/**
 * App-private persistence for status reports: rule status keyed by `package|ruleId`, sink states
 * ([SinkTable]), process facts per package ([MetaTable]) and the diagnostics table of observed
 * endpoints ([ObservedTable]). Rule health queries live in `StatusHealth.kt`.
 *
 * Rule rows are keyed by `package|ruleId`; their format is [StatusRows].
 */
internal class StatusStore(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)
    private val sinks = SinkTable(context.getSharedPreferences(SINKS_FILE_NAME, Context.MODE_PRIVATE))
    private val observed = ObservedTable(context.getSharedPreferences(OBSERVED_FILE_NAME, Context.MODE_PRIVATE))

    /** Running per-sink cost totals (diagnostics mode); one row per sink, never per package. */
    val perf = PerfTable(context.getSharedPreferences(PERF_FILE_NAME, Context.MODE_PRIVATE))

    /**
     * Vendor-trusted signers as system_server last reported them. Not in [allPrefs]: no UI shows
     * them, so they must not trigger UI rebuilds.
     */
    val trust = TrustTable(context.getSharedPreferences(TRUST_FILE_NAME, Context.MODE_PRIVATE))

    /** Process facts (version that ran, start and last-seen times) per package. */
    val meta = MetaTable(context.getSharedPreferences(META_FILE_NAME, Context.MODE_PRIVATE))

    /** Used by health queries for the installed state and version of target packages. */
    val packageManager: PackageManager = context.packageManager

    /**
     * Whether an app build removed a METHOD rule's target, per build. Not in [allPrefs]: a cached
     * scan changes no report, so it must not trigger UI rebuilds.
     */
    val targetScans = TargetScans.create(context)

    private val allPrefs: List<SharedPreferences> get() = listOf(prefs, sinks.prefs, observed.prefs, meta.prefs)

    /**
     * Merges [reports] into the stored rows (see [StatusRows.next]). [versionOf] gives the
     * versionCode the reporting app ran as (`null` if unknown).
     */
    @Synchronized
    fun merge(reports: List<RuleReport>, versionOf: (String) -> Long? = { null }) {
        if (reports.isEmpty()) return
        val now = System.currentTimeMillis()
        prefs.edit {
            reports.forEach { report ->
                val key = key(report.packageName, report.ruleId)
                val previous = StatusRows.decode(prefs.getString(key, null))
                val stored = StatusRows.next(previous, report, now, versionOf(report.packageName))
                putString(key, StatusRows.encode(stored))
            }
        }
    }

    fun get(packageName: String, ruleId: String): StoredStatus? = StatusRows.decode(
        prefs.getString(key(packageName, ruleId), null),
    )

    /** Hits of every rule reported by [packages] (protected user apps), read off the main thread. */
    fun totalHitsOf(packages: Set<String>): Long {
        if (packages.isEmpty()) return 0
        return prefs.all.entries.sumOf { (key, value) ->
            val pkg = key.substringBefore(KEY_SEPARATOR, missingDelimiterValue = "")
            if (pkg in packages) StatusRows.decode(value as? String)?.totalHits ?: 0 else 0
        }
    }

    /** Replaces the stored state of each reported sink, stamped with the receipt time. */
    fun mergeSinks(reports: List<SinkReport>) = sinks.merge(reports, System.currentTimeMillis())

    /**
     * Latest known state of every sink in every package, keeping only those reported at or after
     * [since] (wall-clock millis). Rows stored before sinks carried a time count as reported at 0.
     */
    fun sinkStates(since: Long = 0): List<SinkReport> = sinks.states(since)

    /** Per package, the sinks that were ACTIVE at least once on this device. */
    fun sinksEverActive(): Map<String, Set<String>> = sinks.everActive()

    /** Accumulates diagnostics endpoints (count deltas) from a report. */
    fun mergeObserved(endpoints: List<ObservedEndpoint>) = observed.merge(endpoints)

    /** Observed endpoints (running totals), most recently seen first. */
    fun observedEndpoints(): List<ObservedEndpoint> = observed.all()

    /** Clears what diagnostics mode collected: observed endpoints and sink costs. */
    fun clearObserved() {
        observed.clear()
        perf.clear()
    }

    /** Listens to every table: rule status, sinks, process facts and observed endpoints. */
    fun registerListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) =
        allPrefs.forEach { it.registerOnSharedPreferenceChangeListener(listener) }

    fun unregisterListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) =
        allPrefs.forEach { it.unregisterOnSharedPreferenceChangeListener(listener) }

    private companion object {
        const val FILE_NAME = "status"
        const val SINKS_FILE_NAME = "status_sinks"
        const val OBSERVED_FILE_NAME = "status_observed"
        const val META_FILE_NAME = "status_meta"
        const val PERF_FILE_NAME = "status_perf"
        const val TRUST_FILE_NAME = "status_trust"
        const val KEY_SEPARATOR = "|"

        fun key(packageName: String, ruleId: String) = "$packageName$KEY_SEPARATOR$ruleId"
    }
}

/**
 * Rule rows of [StatusStore] and how one report updates them; pure, so it is unit-tested without a
 * device.
 *
 * Rows are
 * `STATE,hits,reportedAt,lastHitAt,activeSince,firstActiveAt,lastActiveVersion,lastActiveVersionSince,lastHitVersion`;
 * rows with 3, 5 or 7 fields predate the later columns and are still read (missing ones are `null`),
 * and rows with more than 9 fields (a later format) are read up to the 9th.
 */
internal object StatusRows {
    private const val SEPARATOR = ","

    /** Rows written before hit and activation times were tracked. */
    private const val LEGACY_FIELD_COUNT = 3

    /** Rows written before activation history was tracked. */
    private const val PRE_HISTORY_FIELD_COUNT = 5

    /** Rows written before the version-since and hit-version columns were tracked. */
    private const val PRE_HIT_VERSION_FIELD_COUNT = 7
    private const val FIELD_COUNT = 9
    private const val STATE_INDEX = 0
    private const val HITS_INDEX = 1
    private const val REPORTED_AT_INDEX = 2
    private const val LAST_HIT_INDEX = 3
    private const val ACTIVE_SINCE_INDEX = 4
    private const val FIRST_ACTIVE_INDEX = 5
    private const val LAST_ACTIVE_VERSION_INDEX = 6
    private const val LAST_ACTIVE_VERSION_SINCE_INDEX = 7
    private const val LAST_HIT_VERSION_INDEX = 8
    private val OLDER_FIELD_COUNTS = setOf(LEGACY_FIELD_COUNT, PRE_HISTORY_FIELD_COUNT, PRE_HIT_VERSION_FIELD_COUNT)

    /**
     * [previous] after [report], received at [now] from an app running [version] (`null` if
     * unknown): state is replaced, hits (deltas) are accumulated, hit and activation times tracked.
     * [version] is recorded with an ACTIVE report as [ActivationHistory.lastActiveVersion], and with
     * a report that carries hits as [StoredStatus.lastHitVersion] (an unknown version clears it
     * rather than leaving an older build pinned).
     */
    fun next(previous: StoredStatus?, report: RuleReport, now: Long, version: Long?): StoredStatus {
        val activeSince = when {
            report.state != HookState.ACTIVE -> null
            previous?.state == HookState.ACTIVE -> previous.activeSince ?: now
            else -> now
        }
        val hit = report.hits > 0
        return StoredStatus(
            state = report.state,
            totalHits = saturatingAdd(previous?.totalHits ?: 0, report.hits),
            reportedAt = now,
            lastHitAt = if (hit) now else previous?.lastHitAt,
            activeSince = activeSince,
            history = (previous?.history ?: ActivationHistory.NEVER).record(report.state, now, version),
            lastHitVersion = if (hit) version else previous?.lastHitVersion,
        )
    }

    /**
     * The latest block among [statuses] (one rule's rows across its packages; `null` where a package
     * has none): the rule's `HealthSignals.ruleLastHitAt`. `null` if it never blocked anywhere.
     */
    fun lastHitAcross(statuses: Collection<StoredStatus?>): Long? = statuses.mapNotNull { it?.lastHitAt }.maxOrNull()

    fun encode(status: StoredStatus): String = listOf(
        status.state.name,
        status.totalHits,
        status.reportedAt,
        status.lastHitAt ?: "",
        status.activeSince ?: "",
        status.history.firstActiveAt ?: "",
        status.history.lastActiveVersion ?: "",
        status.history.lastActiveVersionSince ?: "",
        status.lastHitVersion ?: "",
    ).joinToString(SEPARATOR)

    fun decode(text: String?): StoredStatus? {
        val fields = text?.split(SEPARATOR) ?: return null
        val size = fields.size
        if (size !in OLDER_FIELD_COUNTS && size < FIELD_COUNT) return null
        val state = HookState.parse(fields[STATE_INDEX]) ?: return null
        val hits = fields[HITS_INDEX].toLongOrNull() ?: return null
        val at = fields[REPORTED_AT_INDEX].toLongOrNull() ?: return null
        val activeSince = fields.getOrNull(ACTIVE_SINCE_INDEX)?.toLongOrNull()
        val current = size >= FIELD_COUNT
        val history = if (size >= PRE_HIT_VERSION_FIELD_COUNT) {
            ActivationHistory(
                firstActiveAt = fields[FIRST_ACTIVE_INDEX].toLongOrNull(),
                lastActiveVersion = fields[LAST_ACTIVE_VERSION_INDEX].toLongOrNull(),
                lastActiveVersionSince = if (current) fields[LAST_ACTIVE_VERSION_SINCE_INDEX].toLongOrNull() else null,
            )
        } else {
            ActivationHistory.fromLegacy(state, activeSince, at)
        }
        return StoredStatus(
            state = state,
            totalHits = hits,
            reportedAt = at,
            lastHitAt = fields.getOrNull(LAST_HIT_INDEX)?.toLongOrNull(),
            activeSince = activeSince,
            history = history,
            lastHitVersion = if (current) fields[LAST_HIT_VERSION_INDEX].toLongOrNull() else null,
        )
    }
}
