package io.github.hyperprivacy.ui.apps

import android.annotation.SuppressLint
import android.content.SharedPreferences
import io.github.hyperprivacy.core.tracker.AppDefaults
import io.github.hyperprivacy.core.tracker.TrackerOrigin
import io.github.hyperprivacy.core.tracker.TrackerProtection
import io.github.hyperprivacy.trackers.AppScan
import io.github.hyperprivacy.ui.PendingWrites

/**
 * Writes the scan results of [writes] (on) or removes them (off) in one editor and one commit;
 * apps protected for the first time ([defaultsApplied] is false) also get the default settings, and
 * are added to [defaulted]. Committed synchronously (on the worker): the scope follows only a write
 * known to have landed. KTX edit(commit = true) drops commit()'s result, which is what decides here.
 */
@SuppressLint("UseKtx")
internal fun SharedPreferences.commitProtection(
    writes: List<String>,
    on: Boolean,
    pending: PendingWrites,
    result: (String) -> AppScan,
    defaultsApplied: (String) -> Boolean,
    defaulted: MutableList<String>,
): Boolean = runCatching {
    val editor = edit()
    if (on) {
        // Switch writes still on their way count as set.
        val raw = pending.overlay(all)
        val defaults = AppDefaults.read(raw)
        writes.forEach { pkg ->
            val scan = result(pkg)
            editor.putScanResult(pkg, scan)
            // Once per app, the first time it is protected.
            if (!defaultsApplied(pkg)) {
                defaults.applyTo(raw, pkg, scan.ids).forEach(editor::putBoolean)
                defaulted += pkg
            }
        }
    } else {
        writes.forEach { editor.removeScanResult(it) }
    }
    editor.commit()
}.getOrDefault(false)

/** The remote copy of one scan result, read by the hooks of a protected [packageName]. */
internal fun SharedPreferences.Editor.putScanResult(packageName: String, result: AppScan) {
    putString(TrackerProtection.protectKey(packageName), TrackerProtection.encodeDetected(result.ids))
    val origin = result.hints.encode()
    val originKey = TrackerOrigin.originKey(packageName)
    if (origin.isEmpty()) remove(originKey) else putString(originKey, origin)
}

internal fun SharedPreferences.Editor.removeScanResult(packageName: String) {
    remove(TrackerProtection.protectKey(packageName))
    remove(TrackerOrigin.originKey(packageName))
}

