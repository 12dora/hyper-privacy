package io.github.hyperprivacy.ui

import io.github.hyperprivacy.BuildConfig
import io.github.hyperprivacy.core.rule.Catalog
import io.github.hyperprivacy.core.scope.DeviceCoverage
import io.github.hyperprivacy.core.scope.InjectionPolicy
import io.github.hyperprivacy.status.ExitAlerts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ScopeBackoffTest {
    @Test
    fun `shows only eligible granted catalog hooked apps and skips forbidden targets`() {
        val env = FakeBackoffEnv().apply {
            granted = setOf(
                Catalog.SYSTEM_SCOPE,
                DeviceCoverage.FRAMEWORK_PACKAGE,
                "system_server",
                BuildConfig.APPLICATION_ID,
                MIUI_LAUNCHER,
                THIRD_PARTY_LAUNCHER,
                EXCLUDED_APP,
                FIREWALL_ONLY_APP,
                ARBITRARY_APP,
                SYSTEM_THIRD_PARTY,
                CATALOG_APP,
            )
            protectedApps = setOf(SYSTEM_THIRD_PARTY)
            launchers = setOf(MIUI_LAUNCHER, THIRD_PARTY_LAUNCHER)
            systemPackages = setOf(SYSTEM_THIRD_PARTY)
            labels = mapOf(CATALOG_APP to "Shop")
            recent.putAll(
                mapOf(
                    Catalog.SYSTEM_SCOPE to T3,
                    DeviceCoverage.FRAMEWORK_PACKAGE to T3,
                    "system_server" to T3,
                    BuildConfig.APPLICATION_ID to T3,
                    MIUI_LAUNCHER to T3,
                    THIRD_PARTY_LAUNCHER to T3,
                    EXCLUDED_APP to T3,
                    FIREWALL_ONLY_APP to T3,
                    ARBITRARY_APP to T3,
                    SYSTEM_THIRD_PARTY to T3,
                    CATALOG_APP to T1,
                ),
            )
        }
        val backoff = newBackoff(env)

        backoff.refresh(env.granted)

        assertEquals(ExitAlert(CATALOG_APP, "Shop", T1), backoff.alert.value)
    }

    @Test
    fun `shows tracker-protected scoped third-party app only while granted and protected`() {
        val env = FakeBackoffEnv().apply {
            granted = setOf(TRACKER_APP)
            protectedApps = setOf(TRACKER_APP)
            labels = mapOf(TRACKER_APP to "Tracker App")
            recent[TRACKER_APP] = T1
        }
        val backoff = newBackoff(env)

        backoff.refresh(env.granted)
        assertEquals(ExitAlert(TRACKER_APP, "Tracker App", T1), backoff.alert.value)

        env.protectedApps = emptySet()
        backoff.refresh(env.granted)
        assertNull(backoff.alert.value)

        env.protectedApps = setOf(TRACKER_APP)
        backoff.refresh(emptySet())
        assertNull(backoff.alert.value)

        backoff.refresh(null)
        assertNull(backoff.alert.value)
    }

    @Test
    fun `picks most recent eligible alert and dismiss promotes the next one`() {
        val env = FakeBackoffEnv().apply {
            granted = setOf(CATALOG_APP, TRACKER_APP)
            protectedApps = setOf(TRACKER_APP)
            labels = mapOf(CATALOG_APP to "Shop", TRACKER_APP to "Tracker App")
            recent[CATALOG_APP] = T1
            recent[TRACKER_APP] = T2
        }
        val backoff = newBackoff(env)

        backoff.refresh(env.granted)
        val first = ExitAlert(TRACKER_APP, "Tracker App", T2)
        assertEquals(first, backoff.alert.value)

        backoff.dismiss(first)
        assertEquals(listOf(TRACKER_APP to T2), env.dismissed)
        val second = ExitAlert(CATALOG_APP, "Shop", T1)
        assertEquals(second, backoff.alert.value)

        backoff.dismiss(second)
        assertNull(backoff.alert.value)
    }

    @Test
    fun `pause removes only confirmed package, refreshes scopes and dismisses alert`(): Unit = runBlocking {
        val env = FakeBackoffEnv().apply {
            granted = setOf(CATALOG_APP, TRACKER_APP)
            protectedApps = setOf(TRACKER_APP)
            labels = mapOf(CATALOG_APP to "Shop", TRACKER_APP to "Tracker App")
            recent[CATALOG_APP] = T1
            recent[TRACKER_APP] = T2
        }
        val backoff = newBackoff(env)
        env.onRefresh = { backoff.refresh(env.granted) }
        backoff.refresh(env.granted)

        val current = ExitAlert(TRACKER_APP, "Tracker App", T2)
        assertTrue(backoff.pause(current))
        assertEquals(listOf(TRACKER_APP), env.removed)
        assertEquals(listOf(TRACKER_APP to T2), env.dismissed)
        assertEquals(1, env.refreshCount)
        assertEquals(setOf(CATALOG_APP), env.granted)
        assertEquals(ExitAlert(CATALOG_APP, "Shop", T1), backoff.alert.value)
        // Stored protection preference is untouched.
        assertTrue(TRACKER_APP in env.protectedApps)
    }

    @Test
    fun `pause rejects stale alert, timestamp change, lost grant or removal failure`(): Unit = runBlocking {
        val env = FakeBackoffEnv().apply {
            granted = setOf(TRACKER_APP)
            protectedApps = setOf(TRACKER_APP)
            labels = mapOf(TRACKER_APP to "Tracker App")
            recent[TRACKER_APP] = T1
        }
        val backoff = newBackoff(env)
        backoff.refresh(env.granted)
        val original = ExitAlert(TRACKER_APP, "Tracker App", T1)

        // Mismatched alert is ignored.
        assertFalse(backoff.pause(original.copy(timestamp = T2)))
        assertTrue(env.removed.isEmpty())

        // Failed removeScope keeps alert undismissed and skips scope refresh.
        env.removeSucceeds = false
        assertFalse(backoff.pause(original))
        assertEquals(listOf(TRACKER_APP), env.removed)
        assertTrue(env.dismissed.isEmpty())
        assertEquals(0, env.refreshCount)
        assertEquals(original, backoff.alert.value)

        // Newer exit timestamp invalidates pausing the older alert and refreshes the shown alert.
        env.removeSucceeds = true
        env.removed.clear()
        env.recent[TRACKER_APP] = T2
        assertFalse(backoff.pause(original))
        assertTrue(env.removed.isEmpty())
        val updated = ExitAlert(TRACKER_APP, "Tracker App", T2)
        assertEquals(updated, backoff.alert.value)

        // Lost TrackerProtection invalidates pausing.
        env.protectedApps = emptySet()
        assertFalse(backoff.pause(updated))
        assertTrue(env.removed.isEmpty())
        assertNull(backoff.alert.value)

        // Lost grant invalidates pausing.
        env.protectedApps = setOf(TRACKER_APP)
        backoff.refresh(env.granted)
        assertEquals(updated, backoff.alert.value)
        env.granted = emptySet()
        assertFalse(backoff.pause(updated))
        assertTrue(env.removed.isEmpty())
        assertNull(backoff.alert.value)
    }

    @Test
    fun `expires displayed alert after window elapses and cancels cleanly`(): Unit = runBlocking {
        val env = FakeBackoffEnv().apply {
            granted = setOf(TRACKER_APP)
            protectedApps = setOf(TRACKER_APP)
            labels = mapOf(TRACKER_APP to "Tracker App")
            recent[TRACKER_APP] = T1
        }
        val job = SupervisorJob()
        var currentNow = T1 + ExitAlerts.WINDOW_MS - EXPIRY_MARGIN_MS
        val backoff = ScopeBackoff(
            scope = CoroutineScope(job + Dispatchers.Unconfined),
            worker = Dispatchers.Unconfined,
            env = env,
            now = { currentNow },
        )

        backoff.refresh(env.granted)
        assertEquals(ExitAlert(TRACKER_APP, "Tracker App", T1), backoff.alert.value)

        currentNow = T1 + ExitAlerts.WINDOW_MS + 1L
        withTimeout(EXPIRY_TIMEOUT_MS) { backoff.alert.first { it == null } }
        assertNull(backoff.alert.value)
        job.cancel()
    }

    private fun newBackoff(env: FakeBackoffEnv): ScopeBackoff = ScopeBackoff(
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
        worker = Dispatchers.Unconfined,
        env = env,
        now = { NOW },
    )

    private companion object {
        const val NOW = 10_000L
        const val T1 = 1_000L
        const val T2 = 2_000L
        const val T3 = 3_000L
        const val EXPIRY_MARGIN_MS = 25L
        const val EXPIRY_TIMEOUT_MS = 2_000L
        const val MIUI_LAUNCHER = "com.miui.home"
        const val THIRD_PARTY_LAUNCHER = "com.example.launcher"
        const val FIREWALL_ONLY_APP = "com.miui.analytics"
        const val ARBITRARY_APP = "com.example.arbitrary"
        const val SYSTEM_THIRD_PARTY = "com.example.system"
        const val TRACKER_APP = "com.example.protected"
        val CATALOG_APP: String = Catalog.hookedPackages.first {
            it != Catalog.SYSTEM_SCOPE && it != MIUI_LAUNCHER
        }
        val EXCLUDED_APP: String = InjectionPolicy.excludedPackages.first()
    }
}

private class FakeBackoffEnv : BackoffEnvironment {
    var granted: Set<String>? = emptySet()
    var protectedApps: Set<String> = emptySet()
    var launchers: Set<String> = setOf("com.miui.home")
    var systemPackages: Set<String> = emptySet()
    var labels: Map<String, String> = emptyMap()
    val recent: MutableMap<String, Long> = LinkedHashMap()
    var removeSucceeds: Boolean = true
    var onRefresh: () -> Unit = {}

    val dismissed = ArrayList<Pair<String, Long>>()
    val removed = ArrayList<String>()
    var refreshCount = 0

    override val ownPackage: String = BuildConfig.APPLICATION_ID

    override fun recentAlerts(now: Long): Map<String, Long> {
        val cutoff = (now - ExitAlerts.WINDOW_MS).coerceAtLeast(1L)
        return recent.filterValues { it in cutoff..now }
    }

    override fun dismissAlert(packageName: String, timestamp: Long) {
        dismissed += packageName to timestamp
        val current = recent[packageName]
        if (current != null && current <= timestamp) recent.remove(packageName)
    }

    override fun currentGrantedScope(): Set<String>? = granted?.toSet()

    override fun protectedThirdPartyPackages(): Set<String> = protectedApps

    override fun launcherPackages(): Set<String> = launchers

    override fun isSystemPackage(packageName: String): Boolean = packageName in systemPackages

    override fun labelOf(packageName: String): String = labels[packageName] ?: packageName

    override fun removeScope(packageName: String): Boolean {
        removed += packageName
        if (!removeSucceeds) return false
        granted = granted?.minus(packageName)
        return true
    }

    override fun refreshScopes() {
        refreshCount++
        onRefresh()
    }
}
