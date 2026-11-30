package io.github.hyperprivacy.status

import android.content.SharedPreferences
import android.content.pm.PackageManager
import androidx.core.content.edit
import io.github.hyperprivacy.core.health.TargetPresence
import java.io.File

/**
 * Whether an installed app build removed the code a METHOD rule hooks ([TargetPresence]), cached
 * per build so each APK is scanned at most once per (versionCode, lastUpdateTime). Rows are
 * `<pkg>|<prefix>` → `versionCode,lastUpdateTime,0|1`; one row per pair, overwritten by the next
 * build. Every answer is cached, "cannot tell" (stored as not removed) included, so an APK that
 * cannot be read is not rescanned on every health pass.
 *
 * Scanning reads whole APKs: call it off the main thread, and only for would-be BROKEN results.
 */
internal class TargetScans(private val prefs: SharedPreferences, private val pm: PackageManager) {
    /** Whether [packageName]'s installed build provably ships no type under [prefix]; false when unknown. */
    @Synchronized
    fun isRemoved(packageName: String, prefix: String): Boolean {
        val info = runCatching { pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0)) }
            .getOrNull() ?: return false
        val app = info.applicationInfo ?: return false
        val build = AppBuild(info.longVersionCode, info.lastUpdateTime)
        val key = key(packageName, prefix)
        val cached = decode(prefs.getString(key, null))
        if (cached != null && cached.build == build) return cached.removed
        val apks = (listOfNotNull(app.sourceDir) + app.splitSourceDirs.orEmpty()).map(::File)
        val removed = TargetPresence.isRemoved(apks, prefix)
        prefs.edit { putString(key, encode(Row(build, removed))) }
        return removed
    }

    /** An app build: a reinstall of the same versionCode (another lastUpdateTime) is scanned again. */
    internal data class AppBuild(val versionCode: Long, val lastUpdateTime: Long)

    /** One cached answer. */
    internal data class Row(val build: AppBuild, val removed: Boolean)

    internal companion object {
        const val FILE_NAME = "target_scans"
        private const val SEPARATOR = ','
        private const val FIELDS = 3
        private const val REMOVED = "1"
        private const val NOT_REMOVED = "0"

        fun key(packageName: String, prefix: String): String = "$packageName|$prefix"

        fun encode(row: Row): String = listOf(
            row.build.versionCode,
            row.build.lastUpdateTime,
            if (row.removed) REMOVED else NOT_REMOVED,
        ).joinToString(SEPARATOR.toString())

        /** The row stored as [text]; `null` for a missing or malformed one. */
        fun decode(text: String?): Row? {
            val fields = text?.split(SEPARATOR)?.takeIf { it.size == FIELDS } ?: return null
            val version = fields[0].toLongOrNull()
            val updated = fields[1].toLongOrNull()
            val flag = fields[2].takeIf { it == REMOVED || it == NOT_REMOVED }
            return if (version == null || updated == null || flag == null) {
                null
            } else {
                Row(AppBuild(version, updated), flag == REMOVED)
            }
        }
    }
}
