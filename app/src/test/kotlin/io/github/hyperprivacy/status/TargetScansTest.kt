package io.github.hyperprivacy.status

import android.content.SharedPreferences
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TargetScansTest {
    private val pkg = "com.miui.securitycenter"
    private val className = "com.xiaomi.analytics.Analytics"
    private val prefix = "com.xiaomi.analytics."
    private val key = TargetScans.key(pkg, prefix)

    /** A fake device: [code] per package, a scan that answers [removed] and counts its calls. */
    private class Device {
        val prefs = MemoryPrefs()
        val code = HashMap<String, InstalledCode>()
        var removed = true
        var scans = 0
        var bootClasses = emptySet<String>()

        fun scans(version: String = "2:1", relevant: Set<String>? = null) = TargetScans(
            prefs = prefs,
            cacheVersion = version,
            relevantKeys = { relevant ?: prefs.all.keys },
            installed = { code[it] },
            onBootPath = { it in bootClasses },
            scan = { _, _ ->
                scans++
                removed
            },
        )
    }

    private fun build(version: Long, updated: Long = 1, libraries: List<File> = emptyList()) =
        InstalledCode(version, updated, listOf(File("/data/app/base.apk")), libraries)

    @Test
    fun `each build is scanned once`() {
        val device = Device().apply { code[pkg] = build(40_001_380) }
        val scans = device.scans()
        assertTrue(scans.isRemoved(pkg, className))
        assertTrue(scans.isRemoved(pkg, className))
        assertTrue(device.scans().isRemoved(pkg, className), "the cache survives a new instance")
        assertEquals(1, device.scans)
    }

    @Test
    fun `a new version, reinstall or library update rescans`(@TempDir dir: File) {
        val lib = File(dir, "lib.jar").apply { writeBytes(ByteArray(1)) }
        val device = Device().apply { code[pkg] = build(1) }
        val scans = device.scans()
        scans.isRemoved(pkg, className)
        device.code[pkg] = build(2)
        device.removed = false
        assertFalse(scans.isRemoved(pkg, className))
        device.code[pkg] = build(2, updated = 5)
        scans.isRemoved(pkg, className)
        device.code[pkg] = build(2, updated = 5, libraries = listOf(lib))
        scans.isRemoved(pkg, className)
        lib.writeBytes(ByteArray(2))
        scans.isRemoved(pkg, className)
        assertEquals(5, device.scans)
        scans.isRemoved(pkg, className)
        assertEquals(5, device.scans)
    }

    @Test
    fun `failures are cached as not removed`() {
        val device = Device().apply {
            code[pkg] = build(1)
            removed = false
        }
        assertFalse(device.scans().isRemoved(pkg, className))
        assertFalse(device.scans().isRemoved(pkg, className))
        assertEquals(1, device.scans)
    }

    @Test
    fun `framework classes, default-package classes and missing packages are never removed`() {
        val device = Device().apply {
            code[pkg] = build(1)
            bootClasses = setOf("android.telephony.SmsManager")
        }
        val scans = device.scans()
        assertFalse(scans.isRemoved(pkg, "android.telephony.SmsManager"))
        assertFalse(scans.isRemoved(pkg, "q5"))
        assertFalse(scans.isRemoved("not.installed", className))
        assertEquals(0, device.scans)
    }

    @Test
    fun `a module or format change drops the cache`() {
        val device = Device().apply { code[pkg] = build(1) }
        device.scans(version = "2:1").isRemoved(pkg, className)
        device.prefs.edit().putString("other|x.", "1:1:-,1").apply()
        device.scans(version = "2:2").isRemoved(pkg, className)
        assertEquals(2, device.scans)
        assertNull(device.prefs.getString("other|x.", null))
    }

    @Test
    fun `rows no rule needs and uninstalled packages are pruned`() {
        val device = Device().apply { code[pkg] = build(1) }
        device.scans().isRemoved(pkg, className)
        device.prefs.edit().putString("retired|x.", "1:1:-,1").apply()
        device.scans(relevant = setOf(key)).isRemoved(pkg, className)
        assertNull(device.prefs.getString("retired|x.", null))
        device.code.remove(pkg)
        assertFalse(device.scans().isRemoved(pkg, className))
        assertNull(device.prefs.getString(key, null))
    }

    @Test
    fun `rows round-trip and malformed ones are rejected`() {
        val row = TargetScans.Row("40001380:1700000000000:-", removed = true)
        assertEquals(row, TargetScans.decode(TargetScans.encode(row)))
        val kept = row.copy(removed = false)
        assertEquals(kept, TargetScans.decode(TargetScans.encode(kept)))
        listOf(null, "", "1", ",1", "1:1:-,2", "1:1:-,").forEach { assertNull(TargetScans.decode(it), it) }
        assertEquals("pkg|com.xiaomi.analytics.", TargetScans.key("pkg", prefix))
    }

    @Test
    fun `the fingerprint follows the build and each library`(@TempDir dir: File) {
        val lib = File(dir, "lib.jar").apply { writeBytes(ByteArray(1)) }
        val plain = TargetScans.fingerprint(build(1))
        assertEquals(plain, TargetScans.fingerprint(build(1)))
        assertNotEquals(plain, TargetScans.fingerprint(build(2)))
        assertNotEquals(plain, TargetScans.fingerprint(build(1, updated = 2)))
        val withLib = TargetScans.fingerprint(build(1, libraries = listOf(lib)))
        assertNotEquals(plain, withLib)
        lib.writeBytes(ByteArray(2))
        assertNotEquals(withLib, TargetScans.fingerprint(build(1, libraries = listOf(lib))))
    }

    @Test
    fun `catalog keys cover the analytics rule`() {
        assertTrue(key in TargetScans.catalogKeys())
        assertTrue(TargetScans.catalogKeys().none { it.startsWith("system|") })
    }
}

/** An in-memory [SharedPreferences] holding strings only, enough for [TargetScans]. */
private class MemoryPrefs : SharedPreferences {
    private val values = HashMap<String, Any?>()

    override fun getAll(): Map<String, *> = HashMap(values)

    override fun getString(key: String, defValue: String?): String? = values[key] as String? ?: defValue

    override fun getStringSet(key: String, defValues: Set<String>?): Set<String>? = defValues

    override fun getInt(key: String, defValue: Int): Int = defValue

    override fun getLong(key: String, defValue: Long): Long = defValue

    override fun getFloat(key: String, defValue: Float): Float = defValue

    override fun getBoolean(key: String, defValue: Boolean): Boolean = defValue

    override fun contains(key: String): Boolean = key in values

    override fun edit(): SharedPreferences.Editor = Editor()

    override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener) =
        Unit

    override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener) =
        Unit

    private inner class Editor : SharedPreferences.Editor {
        private val puts = HashMap<String, Any?>()
        private val removes = HashSet<String>()
        private var clear = false

        override fun putString(key: String, value: String?) = this.also { puts[key] = value }

        override fun putStringSet(key: String, values: Set<String>?) = this.also { puts[key] = values }

        override fun putInt(key: String, value: Int) = this.also { puts[key] = value }

        override fun putLong(key: String, value: Long) = this.also { puts[key] = value }

        override fun putFloat(key: String, value: Float) = this.also { puts[key] = value }

        override fun putBoolean(key: String, value: Boolean) = this.also { puts[key] = value }

        override fun remove(key: String) = this.also { removes += key }

        override fun clear() = this.also { clear = true }

        override fun commit(): Boolean {
            if (clear) values.clear()
            removes.forEach(values::remove)
            values.putAll(puts)
            return true
        }

        override fun apply() {
            commit()
        }
    }
}
