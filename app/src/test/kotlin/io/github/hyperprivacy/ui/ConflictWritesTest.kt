package io.github.hyperprivacy.ui

import android.content.SharedPreferences
import io.github.hyperprivacy.core.config.ConfigCodec
import io.github.hyperprivacy.core.conflict.SwitchOff
import io.github.hyperprivacy.core.rule.Catalog
import io.github.hyperprivacy.core.system.AppListConfig
import io.github.hyperprivacy.core.tracker.TrackerOrigin
import io.github.hyperprivacy.core.tracker.TrackerProtection
import io.github.hyperprivacy.core.tracker.TrackerRules
import io.github.hyperprivacy.core.tracker.Trackers
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ConflictWritesTest {
    private val app = "com.example.user"
    private val onRule = Catalog.rules.first { it.defaultOn && !it.isProtectedAppRule }
    private val offRule = Catalog.rules.first { !it.defaultOn && !it.isProtectedAppRule }
    private val sdk = Trackers.all.first { it.switchable && it.defaultBlock }
    private val appRule = Catalog.protectedAppRules.first()

    private val onRuleKey = ConfigCodec.key(onRule.id)
    private val offRuleKey = ConfigCodec.key(offRule.id)
    private val sdkKey = TrackerProtection.blockKey(app, sdk.id)
    private val suspectKey = TrackerOrigin.suspectKey(app, "com.ads.")
    private val hideKey = AppListConfig.hideKey(app)

    private val all = listOf(
        SwitchOff.BuiltInRule(onRule.id),
        SwitchOff.BuiltInRule(offRule.id),
        SwitchOff.Sdk(app, sdk.id),
        SwitchOff.Suspect(app, "com.ads."),
        SwitchOff.HideAllApps,
        SwitchOff.SelfHide,
    )

    @Test
    fun `every switch maps to the key its screen writes`() {
        val current = mapOf(hideKey to true, AppListConfig.hideKey("com.example.off") to false, onRuleKey to true)
        assertEquals(listOf(onRuleKey), keysOf(SwitchOff.BuiltInRule(onRule.id), current))
        assertEquals(listOf(sdkKey), keysOf(SwitchOff.Sdk(app, sdk.id), current))
        assertEquals(
            listOf(TrackerRules.appRuleKey(app, appRule.id)),
            keysOf(SwitchOff.AppRule(app, appRule.id), current),
        )
        assertEquals(listOf(suspectKey), keysOf(SwitchOff.Suspect(app, "com.ads."), current))
        assertEquals(listOf(hideKey), keysOf(SwitchOff.HideApps(app), current))
        assertEquals(listOf(hideKey), keysOf(SwitchOff.HideAllApps, current), "only hide keys that are on")
        assertEquals(listOf(AppListConfig.SELF_HIDE_KEY), keysOf(SwitchOff.SelfHide, current))
    }

    @Test
    fun `turning off writes only what is on, in one commit`() {
        val prefs = MemoryPrefs(mapOf(hideKey to true))
        val pending = PendingWrites()
        val restore = assertNotNull(ConflictWrites({ prefs }, pending).turnOff(all))
        assertEquals(1, prefs.commits)
        // Absent: the default-on rule, the default-blocked SDK and self-hiding are on; the others off.
        val off = mapOf(onRuleKey to false, sdkKey to false, hideKey to false, AppListConfig.SELF_HIDE_KEY to false)
        assertEquals<Map<String, Any?>>(off, prefs.values)
        assertTrue(offRuleKey !in prefs.values && suspectKey !in prefs.values, "default-off keys stay absent")
        assertEquals(4, restore.count)
        assertEquals(setOf(onRuleKey, AppListConfig.SELF_HIDE_KEY), restore.shared.keys)
        assertEquals(false, pending.resolve(emptyMap<String, Any>(), onRuleKey, true))
    }

    @Test
    fun `a second tap changes nothing and keeps the first undo`() {
        val prefs = MemoryPrefs(mapOf(hideKey to true))
        val writes = ConflictWrites({ prefs }, PendingWrites())
        assertNotNull(writes.turnOff(all))
        assertNull(writes.turnOff(all))
        assertEquals(1, prefs.commits)
    }

    @Test
    fun `a failed commit takes back the pending values`() {
        val prefs = MemoryPrefs(mapOf(hideKey to true)).apply { failCommit = true }
        val pending = PendingWrites()
        assertNull(ConflictWrites({ prefs }, pending).turnOff(all))
        assertEquals<Set<String>>(emptySet(), pending.keys())
        assertEquals<Map<String, Any?>>(mapOf(hideKey to true), prefs.values)
    }

    @Test
    fun `undo puts back exactly what was stored, absent as absent`() {
        val before = mapOf(hideKey to true, onRuleKey to true, "other" to "kept")
        val prefs = MemoryPrefs(before)
        val pending = PendingWrites()
        val writes = ConflictWrites({ prefs }, pending)
        val restore = assertNotNull(writes.turnOff(all))
        assertTrue(writes.restore(restore))
        assertEquals<Map<String, Any?>>(before, prefs.values)
        assertEquals(true, pending.resolve(prefs.values, AppListConfig.SELF_HIDE_KEY, false))
    }

    @Test
    fun `apps' pending writes count, and are superseded once written`() {
        val prefs = MemoryPrefs(emptyMap())
        val written = ArrayList<String>()
        val writes = ConflictWrites(
            prefs = { prefs },
            pendingWrites = PendingWrites(),
            appsPending = { it + (suspectKey to true) },
            onAppsWritten = { written += it },
        )
        val restore = assertNotNull(writes.turnOff(listOf(SwitchOff.Suspect(app, "com.ads."))))
        assertEquals<Map<String, Any?>>(mapOf(suspectKey to false), prefs.values)
        assertEquals(listOf(suspectKey), written)
        assertEquals<Map<String, Boolean?>>(mapOf(suspectKey to true), restore.previous)
    }
}

/** An in-memory [SharedPreferences] that counts commits and can refuse them. */
private class MemoryPrefs(initial: Map<String, Any?>) : SharedPreferences {
    val values = HashMap(initial)
    var commits = 0
    var failCommit = false

    override fun getAll(): Map<String, *> = HashMap(values)

    override fun getString(key: String, defValue: String?): String? = values[key] as? String ?: defValue

    override fun getStringSet(key: String, defValues: Set<String>?): Set<String>? = defValues

    override fun getInt(key: String, defValue: Int): Int = defValue

    override fun getLong(key: String, defValue: Long): Long = defValue

    override fun getFloat(key: String, defValue: Float): Float = defValue

    override fun getBoolean(key: String, defValue: Boolean): Boolean = values[key] as? Boolean ?: defValue

    override fun contains(key: String): Boolean = key in values

    override fun edit(): SharedPreferences.Editor = Editor()

    override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener) = Unit

    override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener) =
        Unit

    private inner class Editor : SharedPreferences.Editor {
        private val puts = HashMap<String, Any?>()
        private val removes = HashSet<String>()

        override fun putString(key: String, value: String?) = this.also { puts[key] = value }

        override fun putStringSet(key: String, values: Set<String>?) = this.also { puts[key] = values }

        override fun putInt(key: String, value: Int) = this.also { puts[key] = value }

        override fun putLong(key: String, value: Long) = this.also { puts[key] = value }

        override fun putFloat(key: String, value: Float) = this.also { puts[key] = value }

        override fun putBoolean(key: String, value: Boolean) = this.also { puts[key] = value }

        override fun remove(key: String) = this.also { removes += key }

        override fun clear() = this.also { values.clear() }

        override fun commit(): Boolean {
            if (failCommit) return false
            commits++
            removes.forEach(values::remove)
            values.putAll(puts)
            return true
        }

        override fun apply() {
            commit()
        }
    }
}
