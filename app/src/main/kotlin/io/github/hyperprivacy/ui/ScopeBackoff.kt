package io.github.hyperprivacy.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import androidx.compose.runtime.Immutable
import io.github.hyperprivacy.BuildConfig
import io.github.hyperprivacy.core.rule.Catalog
import io.github.hyperprivacy.core.scope.DeviceCoverage
import io.github.hyperprivacy.core.scope.InjectionPolicy
import io.github.hyperprivacy.core.status.RepeatedExitDetector
import io.github.hyperprivacy.core.system.VendorTrust
import io.github.hyperprivacy.core.tracker.TrackerProtection
import io.github.hyperprivacy.status.ExitAlerts
import io.github.hyperprivacy.status.bootTimeMillis
import io.github.libxposed.service.XposedService
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One recent abnormal process exit for a currently scoped app, awaiting user confirmation. */
@Immutable
internal data class ExitAlert(val packageName: String, val label: String, val timestamp: Long)

/** Device, scope, preferences and alert-store boundary of [ScopeBackoff]; every method runs on the worker. */
internal interface BackoffEnvironment {
    val ownPackage: String

    fun recentAlerts(now: Long): Map<String, Long>

    fun dismissAlert(packageName: String, timestamp: Long)

    fun currentGrantedScope(): Set<String>?

    fun protectedThirdPartyPackages(): Set<String>

    fun launcherPackages(): Set<String>

    fun isSystemPackage(packageName: String): Boolean

    fun labelOf(packageName: String): String

    fun removeScope(packageName: String): Boolean

    fun refreshScopes()
}

/**
 * User-confirmed per-app LSPosed scope backoff after abnormal process exits.
 *
 * Refreshes from [ScopeSync.check] on [worker] and surfaces at most one alert at a time for a
 * currently granted catalog hooked app or currently tracker-protected scoped third-party app.
 * Never reduces protection silently: removing an app from scope happens only when the user
 * confirms [pause], leaves stored settings intact, and relies on the existing missing-scope UI to
 * restore the scope explicitly later.
 */
internal class ScopeBackoff(
    private val scope: CoroutineScope,
    private val worker: CoroutineDispatcher,
    private val env: BackoffEnvironment,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val mutableAlert = MutableStateFlow<ExitAlert?>(null)
    private var expiryJob: Job? = null

    /** Most recent eligible abnormal-exit alert, or `null` when none applies. */
    val alert: StateFlow<ExitAlert?> = mutableAlert.asStateFlow()

    /** Re-evaluates the active alert against the freshly read [granted] scope. Worker only. */
    fun refresh(granted: Set<String>?) {
        updateAlert(granted)
    }

    /** Dismisses [alert] and promotes the next eligible alert, if any. Safe from any thread. */
    fun dismiss(alert: ExitAlert) {
        scope.launch(worker) {
            env.dismissAlert(alert.packageName, alert.timestamp)
            updateAlert(env.currentGrantedScope())
        }
    }

    /**
     * Confirms pausing [alert]: rechecks that the exact alert is still active and its package is
     * still granted and eligible, removes ONLY that package from the LSPosed scope, verifies
     * removal, dismisses the alert, and refreshes both catalog and tracker scopes so the UI
     * updates. Stored settings stay intact; any mismatch or failure returns `false`.
     */
    suspend fun pause(alert: ExitAlert): Boolean = withContext(worker) {
        if (mutableAlert.value != alert) return@withContext false
        val granted = env.currentGrantedScope()
        val recent = env.recentAlerts(now())
        if (!matchesCurrent(alert, recent, granted)) {
            publish(selectAlert(recent, granted))
            return@withContext false
        }
        if (!env.removeScope(alert.packageName)) return@withContext false
        env.dismissAlert(alert.packageName, alert.timestamp)
        env.refreshScopes()
        if (mutableAlert.value == alert) {
            updateAlert(env.currentGrantedScope())
        }
        true
    }

    private fun updateAlert(granted: Set<String>?) {
        val recent = if (granted.isNullOrEmpty()) emptyMap() else env.recentAlerts(now())
        publish(selectAlert(recent, granted))
    }

    private fun publish(next: ExitAlert?) {
        if (mutableAlert.value == next && (next == null || expiryJob?.isActive == true)) return
        expiryJob?.cancel()
        mutableAlert.value = next
        expiryJob = next?.let { shown ->
            val delayMs = (shown.timestamp + ExitAlerts.WINDOW_MS - now() + 1L).coerceAtLeast(1L)
            scope.launch(worker) {
                delay(delayMs)
                expiryJob = null
                if (mutableAlert.value == shown) {
                    updateAlert(env.currentGrantedScope())
                }
            }
        }
    }

    private fun matchesCurrent(alert: ExitAlert, recent: Map<String, Long>, granted: Set<String>?): Boolean {
        if (granted == null || recent[alert.packageName] != alert.timestamp) return false
        val launchers by lazy { env.launcherPackages() }
        val protectedApps by lazy { env.protectedThirdPartyPackages() }
        return isEligible(alert.packageName, granted, { launchers }, { protectedApps })
    }

    private fun selectAlert(recent: Map<String, Long>, granted: Set<String>?): ExitAlert? {
        if (granted.isNullOrEmpty() || recent.isEmpty()) return null
        val launchers by lazy { env.launcherPackages() }
        val protectedApps by lazy { env.protectedThirdPartyPackages() }
        val winner = recent.entries
            .asSequence()
            .filter { (pkg, _) -> isEligible(pkg, granted, { launchers }, { protectedApps }) }
            .sortedWith(ALERT_ORDER)
            .firstOrNull()
            ?: return null
        return ExitAlert(
            packageName = winner.key,
            label = env.labelOf(winner.key).ifBlank { winner.key },
            timestamp = winner.value,
        )
    }

    private fun isProtectedTarget(packageName: String): Boolean =
        packageName.isBlank() || packageName in FORBIDDEN_PACKAGES || packageName == env.ownPackage

    private fun isExcludedTarget(packageName: String, launchers: () -> Set<String>): Boolean =
        packageName == BuildConfig.APPLICATION_ID ||
            InjectionPolicy.isExcluded(packageName) ||
            packageName in launchers()

    private fun isEligible(
        packageName: String,
        granted: Set<String>,
        launchers: () -> Set<String>,
        protectedApps: () -> Set<String>,
    ): Boolean {
        if (packageName !in granted) return false
        if (isProtectedTarget(packageName) || isExcludedTarget(packageName, launchers)) return false
        if (packageName in Catalog.hookedPackages) return true
        return packageName !in Catalog.allPackages &&
            packageName in protectedApps() &&
            !env.isSystemPackage(packageName)
    }

    private companion object {
        val FORBIDDEN_PACKAGES: Set<String> = setOf(
            Catalog.SYSTEM_SCOPE,
            DeviceCoverage.FRAMEWORK_PACKAGE,
            "system_server",
        )

        val ALERT_ORDER: Comparator<Map.Entry<String, Long>> =
            compareByDescending<Map.Entry<String, Long>> { it.value }.thenBy { it.key }
    }
}

/** Live Android implementation of [BackoffEnvironment]; opens [ExitAlerts] lazily on the worker. */
internal class AndroidBackoffEnvironment(
    context: Context,
    private val service: () -> XposedService?,
    private val prefs: () -> SharedPreferences?,
    private val broker: ScopeBroker,
    private val label: (String) -> String,
    private val onRefreshScopes: () -> Unit,
) : BackoffEnvironment {
    private val appContext = context.applicationContext
    private val alerts by lazy { ExitAlerts(appContext) }

    override val ownPackage: String get() = appContext.packageName

    override fun recentAlerts(now: Long): Map<String, Long> {
        val bootAt = bootTimeMillis()
        val pm = appContext.packageManager
        val flags = PackageManager.PackageInfoFlags.of(0)
        return runCatching { alerts.recent(now) }
            .getOrDefault(emptyMap())
            .filter { (pkg, at) ->
                at >= bootAt &&
                    runCatching { pm.getPackageInfo(pkg, flags).lastUpdateTime }
                        .getOrNull()
                        ?.let { at >= it } == true
            }
    }

    override fun dismissAlert(packageName: String, timestamp: Long) {
        runCatching { alerts.dismiss(packageName, timestamp) }
    }

    override fun currentGrantedScope(): Set<String>? = service()?.let { runCatching { it.scope.toSet() }.getOrNull() }

    override fun protectedThirdPartyPackages(): Set<String> {
        val stored = prefs()?.let { runCatching { it.all }.getOrNull() } ?: return emptySet()
        return TrackerProtection.protectedPackages(stored)
    }

    // Home queries stay within existing <queries> visibility; static launchers act as a fallback.
    @SuppressLint("QueryPermissionsNeeded")
    override fun launcherPackages(): Set<String> {
        val pm = appContext.packageManager
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val result = HashSet<String>(RepeatedExitDetector.knownLaunchers)
        runCatching {
            val defaultFlags = PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong())
            pm.resolveActivity(home, defaultFlags)?.activityInfo?.packageName?.let(result::add)
        }
        runCatching {
            pm.queryIntentActivities(home, PackageManager.ResolveInfoFlags.of(0))
                .mapNotNullTo(result) { it.activityInfo?.packageName }
        }
        return result
    }

    override fun isSystemPackage(packageName: String): Boolean {
        if (VendorTrust.isVendorNamespace(packageName)) return true
        val info = runCatching {
            appContext.packageManager.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0))
        }.getOrNull() ?: return true
        return info.flags and SYSTEM_FLAGS != 0
    }

    override fun labelOf(packageName: String): String = label(packageName).ifBlank { packageName }

    override fun removeScope(packageName: String): Boolean = broker.removeScope(packageName)

    override fun refreshScopes() = onRefreshScopes()

    private companion object {
        const val SYSTEM_FLAGS = ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP
    }
}
