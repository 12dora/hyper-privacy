package io.github.hyperprivacy.ui

import android.annotation.SuppressLint
import android.content.SharedPreferences
import io.github.hyperprivacy.core.config.ConfigCodec
import io.github.hyperprivacy.core.conflict.SwitchOff
import io.github.hyperprivacy.core.rule.Catalog
import io.github.hyperprivacy.core.system.AppListConfig
import io.github.hyperprivacy.core.tracker.TrackerRules
import io.github.hyperprivacy.core.tracker.Trackers
import io.github.hyperprivacy.ui.apps.AppSwitch

/**
 * What [ConflictWrites.turnOff] switched off, so the user can take it back exactly: each key's
 * value before (`null`: not stored, the default), the keys the overview state reads through the
 * shared pending writes with the value they showed ([shared]), and how many switches changed ([count]).
 */
internal class TurnOffRestore(val previous: Map<String, Boolean?>, val shared: Map<String, Boolean>, val count: Int)

/** The preference keys behind [switch]; all app-list hiding is the hide keys that are on in [current]. */
internal fun keysOf(switch: SwitchOff, current: Map<String, *>): List<String> = when (switch) {
    is SwitchOff.BuiltInRule -> listOf(ConfigCodec.key(switch.id))
    is SwitchOff.Sdk -> listOf(AppSwitch.Sdk(switch.packageName, switch.sdkId).key)
    is SwitchOff.AppRule -> listOf(AppSwitch.AppRule(switch.packageName, switch.ruleId).key)
    is SwitchOff.Suspect -> listOf(AppSwitch.Suspect(switch.packageName, switch.root).key)
    is SwitchOff.HideApps -> listOf(AppSwitch.HideApps(switch.packageName).key)
    SwitchOff.HideAllApps -> current.keys.filter { it.startsWith(AppListConfig.HIDE_PREFIX) && current[it] == true }
    SwitchOff.SelfHide -> listOf(AppListConfig.SELF_HIDE_KEY)
}

/**
 * Whether [switch] is on under [current] (stored values with pending writes applied), each with the
 * default the screens use when nothing is stored: a rule's own, an SDK's default block (and only a
 * switchable SDK), an app rule's global switch then its own default, `false` for suspected
 * components and app-list hiding, `true` for hiding this module.
 */
internal fun isOn(switch: SwitchOff, key: String, current: Map<String, *>): Boolean {
    val stored = current[key] as? Boolean
    return when (switch) {
        is SwitchOff.BuiltInRule -> stored ?: Catalog.byId(switch.id)?.defaultOn ?: false
        SwitchOff.SelfHide -> stored ?: AppListConfig.EMPTY.hideSelf
        else -> isAppSwitchOn(switch, stored, current)
    }
}

/** [isOn] for the per-app switches (and all app-list hiding); [stored] is the switch's own value, if any. */
private fun isAppSwitchOn(switch: SwitchOff, stored: Boolean?, current: Map<String, *>): Boolean = when (switch) {
    is SwitchOff.Sdk -> Trackers.byId(switch.sdkId)?.takeIf { it.switchable }
        ?.let { stored ?: it.defaultBlock } ?: false

    is SwitchOff.AppRule -> Catalog.protectedAppRules.firstOrNull { it.id == switch.ruleId }
        ?.let { TrackerRules.isAppRuleOn(current, switch.packageName, it) } ?: false

    else -> stored ?: false
}

/** The keys to write off for [switches] under [current], one list per switch that is on (keys that are on only). */
internal fun planTurnOff(switches: List<SwitchOff>, current: Map<String, *>): List<List<String>> = switches.distinct()
    .map { switch -> keysOf(switch, current).filter { isOn(switch, it, current) } }
    .filter { it.isNotEmpty() }

/** Whether the overview state reads [switch] through the shared pending writes (per-app switches it does not). */
private fun isShared(switch: SwitchOff) = switch is SwitchOff.BuiltInRule || switch == SwitchOff.SelfHide

/**
 * The writes behind the overlap page's one-tap action: turning switches off in one commit and
 * putting them back exactly. Synchronous; the caller runs it on the worker. Rules and self-hiding
 * show through [pendingWrites] until stored; per-app switches go through the Apps state, whose own
 * pending writes are overlaid when reading ([appsPending]) and dropped once written ([onAppsWritten]).
 */
internal class ConflictWrites(
    private val prefs: () -> SharedPreferences?,
    private val pendingWrites: PendingWrites,
    private val appsPending: (Map<String, *>) -> Map<String, *> = { it },
    private val onAppsWritten: (Collection<String>) -> Unit = {},
    private val onChange: () -> Unit = {},
) {
    /**
     * Turns off [switches] that are on; the result undoes exactly that. `null` when nothing
     * changed: everything was already off (a second tap before the page updated, so the first undo
     * is kept) or the preferences could not be read or written.
     */
    fun turnOff(switches: List<SwitchOff>): TurnOffRestore? {
        val target = prefs() ?: return null
        val raw = runCatching { target.all }.getOrNull() ?: return null
        // What the screens show: writes still on their way count.
        val current = appsPending(pendingWrites.overlay(raw))
        val changed = planTurnOff(switches, current)
        if (changed.isEmpty()) return null
        val keys = changed.flatten().distinct()
        val sharedKeys = switches.filter(::isShared).flatMap { keysOf(it, current) }.toSet()
        // Every key written was on: that is what the screens showed before.
        val shared = keys.filter { it in sharedKeys }.associateWith { true }
        shared.keys.forEach { pendingWrites.put(it, false) }
        onChange()
        if (!commit(target) { keys.forEach { putBoolean(it, false) } }) {
            shared.keys.forEach(pendingWrites::remove)
            onChange()
            return null
        }
        onAppsWritten(keys - shared.keys)
        onChange()
        return TurnOffRestore(keys.associateWith { current[it] as? Boolean }, shared, changed.size)
    }

    /** Puts back exactly what [turnOff] changed: each value as it was, or no value where none was stored. */
    fun restore(restore: TurnOffRestore): Boolean {
        val target = prefs() ?: return false
        restore.shared.forEach { (key, value) -> pendingWrites.put(key, value) }
        onChange()
        val written = commit(target) {
            restore.previous.forEach { (key, value) -> if (value == null) remove(key) else putBoolean(key, value) }
        }
        if (!written) {
            restore.shared.keys.forEach(pendingWrites::remove)
        } else {
            onAppsWritten(restore.previous.keys - restore.shared.keys)
        }
        onChange()
        return written
    }

    /**
     * One synchronous commit, so a call queued behind this one already reads the result.
     * KTX edit(commit = true) drops commit()'s result, which decides here.
     */
    @SuppressLint("UseKtx")
    private fun commit(target: SharedPreferences, change: SharedPreferences.Editor.() -> Unit): Boolean =
        runCatching { target.edit().apply(change).commit() }.getOrDefault(false)
}
