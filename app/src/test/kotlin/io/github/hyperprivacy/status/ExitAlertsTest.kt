package io.github.hyperprivacy.status

import android.content.SharedPreferences
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ExitAlertsTest {
    private val pkgA = "com.example.alpha"
    private val pkgB = "com.example.beta"
    private val baseNow = 10_000_000L

    @Test
    fun `normal path with no valid alerts does not open preferences`() {
        var opened = 0
        val fake = FakePrefs()
        val alerts = ExitAlerts {
            opened++
            fake.prefs
        }
        alerts.record(emptyMap(), baseNow)
        alerts.record(
            mapOf(
                pkgA to 0L,
                pkgB to -5L,
                "com.example.future" to baseNow + 1L,
                "com.example.expired" to baseNow - ExitAlerts.WINDOW_MS - 1L,
                "" to baseNow,
            ),
            baseNow,
        )
        assertEquals(0, opened)
        assertEquals(0, fake.writes)
    }

    @Test
    fun `recent respects 15 minute window, clock rollback, and stale or invalid pruning`() {
        val fake = FakePrefs()
        val alerts = ExitAlerts { fake.prefs }
        val atBoundary = baseNow - ExitAlerts.WINDOW_MS
        alerts.record(mapOf(pkgA to atBoundary, pkgB to baseNow), baseNow)

        val writesAfterRecord = fake.writes
        assertEquals(mapOf(pkgA to atBoundary, pkgB to baseNow), alerts.recent(baseNow))
        assertEquals(writesAfterRecord, fake.writes)

        // Clock rolling backwards hides future alerts without pruning them.
        assertEquals(mapOf(pkgA to atBoundary), alerts.recent(baseNow - 1L))
        assertEquals(mapOf(pkgA to atBoundary, pkgB to baseNow), alerts.recent(baseNow))

        // Advancing past the window prunes expired rows and rejects 0 / Long.MIN_VALUE.
        fake.map["bad.min"] = Long.MIN_VALUE
        fake.map["bad.zero"] = 0L
        assertEquals(mapOf(pkgB to baseNow), alerts.recent(baseNow + 1L))
        assertFalse(pkgA in fake.map)
        assertFalse("bad.min" in fake.map)
        assertFalse("bad.zero" in fake.map)
    }

    @Test
    fun `dismiss blocks replays without suppressing newer alerts`() {
        val fake = FakePrefs()
        val alerts = ExitAlerts { fake.prefs }
        val t1 = baseNow - 60_000L
        val t2 = baseNow - 10_000L

        alerts.record(mapOf(pkgA to t1), baseNow)
        alerts.dismiss(pkgA, t1)
        assertEquals(emptyMap(), alerts.recent(baseNow))

        val writesAfterDismiss = fake.writes
        alerts.record(mapOf(pkgA to t1), baseNow)
        alerts.record(mapOf(pkgA to t1 - 1_000L), baseNow)
        alerts.dismiss(pkgA, t1 - 1_000L)
        assertEquals(writesAfterDismiss, fake.writes)
        assertEquals(emptyMap(), alerts.recent(baseNow))

        // Strictly newer alert surfaces, and dismissing an older timestamp does not suppress it.
        alerts.record(mapOf(pkgA to t2), baseNow)
        alerts.dismiss(pkgA, t1)
        assertEquals(mapOf(pkgA to t2), alerts.recent(baseNow))
    }

    @Test
    fun `stored entries are bounded and evict oldest first`() {
        val fake = FakePrefs()
        val alerts = ExitAlerts { fake.prefs }
        val total = ExitAlerts.MAX_ENTRIES + 20
        val batch = (1..total).associate { i -> "com.example.pkg$i" to (baseNow - (total - i) * 1_000L) }
        alerts.record(batch, baseNow)

        assertEquals(ExitAlerts.MAX_ENTRIES, fake.map.size)
        assertFalse("com.example.pkg1" in fake.map)
        assertTrue("com.example.pkg$total" in fake.map)
    }

    @Test
    fun `concurrent calls across instances stay consistent`() {
        val fake = FakePrefs()
        val threads = 6
        val pool = Executors.newFixedThreadPool(threads)
        val start = CountDownLatch(1)
        val errors = ArrayList<Throwable>()
        try {
            val futures = (0 until threads).map { worker ->
                pool.submit {
                    start.await()
                    val instance = ExitAlerts { fake.prefs }
                    for (step in 1..40) {
                        val pkg = "com.example.c${(worker * 13 + step) % 50}"
                        val ts = baseNow + step.toLong()
                        instance.record(mapOf(pkg to ts), ts)
                        if (step % 3 == 0) instance.dismiss(pkg, ts)
                        instance.recent(ts)
                    }
                }
            }
            start.countDown()
            futures.forEach { runCatching { it.get(10, TimeUnit.SECONDS) }.onFailure(errors::add) }
        } finally {
            pool.shutdownNow()
        }
        assertEquals(emptyList(), errors)
        assertTrue(fake.map.size <= ExitAlerts.MAX_ENTRIES)
    }
}

private class FakePrefs {
    val map = HashMap<String, Any?>()
    var writes = 0

    val prefs: SharedPreferences = Proxy.newProxyInstance(
        SharedPreferences::class.java.classLoader,
        arrayOf(SharedPreferences::class.java),
    ) { _, method, _ ->
        when (method.name) {
            "getAll" -> HashMap(map)
            "edit" -> editor()
            else -> null
        }
    } as SharedPreferences

    private fun editor(): SharedPreferences.Editor {
        val puts = HashMap<String, Any?>()
        val removes = HashSet<String>()
        return Proxy.newProxyInstance(
            SharedPreferences.Editor::class.java.classLoader,
            arrayOf(SharedPreferences.Editor::class.java),
        ) { proxy, method, args ->
            when (method.name) {
                "putLong" -> proxy.also { puts[args[0] as String] = args[1] }
                "remove" -> proxy.also { removes += args[0] as String }
                "apply" -> apply(puts, removes)
                "commit" -> true.also { apply(puts, removes) }
                else -> proxy
            }
        } as SharedPreferences.Editor
    }

    private fun apply(puts: Map<String, Any?>, removes: Set<String>) {
        removes.forEach(map::remove)
        map.putAll(puts)
        writes++
    }
}
