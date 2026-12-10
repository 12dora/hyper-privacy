package io.github.hyperprivacy.xposed

import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OwnPackageGateTest {
    private val boot = object : ClassLoader(null) {}
    private val app = object : ClassLoader(null) {}
    private val gate = OwnPackageGate { it === boot }

    @Test
    fun `a secondary package is rejected`() {
        assertFalse(gate.admit(false, app))
        assertTrue(gate.admit(true, app)) // Rejecting it did not consume the flag.
    }

    @Test
    fun `the first package is admitted once`() {
        assertTrue(gate.admit(true, app))
        assertFalse(gate.admit(true, app))
        assertFalse(gate.admit(true, object : ClassLoader(null) {}))
    }

    @Test
    fun `a boot loader callback is rejected and does not consume the flag`() {
        assertFalse(gate.admit(true, boot))
        assertFalse(gate.admit(true, boot))
        assertTrue(gate.admit(true, app))
        assertFalse(gate.admit(true, app))
    }

    @Test
    fun `the default check admits an app loader`() {
        assertTrue(OwnPackageGate().admit(true, checkNotNull(OwnPackageGateTest::class.java.classLoader)))
    }

    @Test
    fun `the default check matches the runtime's boot loader`() {
        assertTrue(isBootClassLoader(boot, boot = boot))
        assertFalse(isBootClassLoader(app, boot = boot))
    }

    @Test
    fun `concurrent admits let exactly one through`() {
        val threads = 16
        val pool = Executors.newFixedThreadPool(threads)
        try {
            val start = CountDownLatch(1)
            val results = (1..threads).map {
                pool.submit<Boolean> {
                    start.await()
                    gate.admit(true, app)
                }
            }
            start.countDown()
            assertEquals(1, results.count { it.get(10, TimeUnit.SECONDS) })
        } finally {
            pool.shutdownNow()
        }
    }
}
