package io.github.hyperprivacy.status

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import androidx.core.content.edit
import io.github.hyperprivacy.BuildConfig
import io.github.hyperprivacy.core.health.TargetPresence
import io.github.hyperprivacy.core.rule.Catalog
import io.github.hyperprivacy.core.scope.DeviceCoverage
import java.io.File

/**
 * The code an installed package runs: its build, its APKs (base first, then splits) and its
 * shared libraries (`<uses-library>` and static libraries, outside the boot class path).
 */
internal data class InstalledCode(
    val versionCode: Long,
    val lastUpdateTime: Long,
    val apks: List<File>,
    val libraries: List<File> = emptyList(),
)

/**
 * Whether an installed package removed the code a METHOD rule hooks ([TargetPresence]), cached so
 * each package is scanned at most once per build of its code. Rows are `<pkg>|<prefix>` →
 * `<fingerprint>,0|1`, where the fingerprint is the app's versionCode and lastUpdateTime plus the
 * path, mtime and size of each shared library ([fingerprint]), so a library update rescans too.
 * Every answer is cached, "cannot tell" (stored as not removed) included, so an APK that cannot be
 * read is not rescanned on every health pass.
 *
 * The whole cache is dropped when [cacheVersion] (the scan format and the module build) changes,
 * so a module update never serves an answer an older scanner gave; rows for packages that are no
 * longer installed or pairs no rule needs any more ([relevantKeys]) are pruned.
 *
 * A class the boot class loader can load ([onBootPath]) belongs to the framework, not the app, and
 * is never reported removed. Scanning reads whole APKs: call it off the main thread, and only for
 * would-be BROKEN or NEEDS_REVIEW results.
 */
internal class TargetScans(
    private val prefs: SharedPreferences,
    private val cacheVersion: String,
    private val relevantKeys: () -> Set<String>,
    private val installed: (String) -> InstalledCode?,
    private val onBootPath: (String) -> Boolean = ::isBootClass,
    private val scan: (InstalledCode, String) -> Boolean = { code, prefix ->
        TargetPresence.isRemoved(code.apks, prefix, code.libraries)
    },
) {
    private var checked = false

    /**
     * Whether [packageName]'s installed code provably ships no type in the Java package of
     * [className]; false when unknown.
     */
    @Synchronized
    fun isRemoved(packageName: String, className: String): Boolean {
        dropIfOutdated()
        val prefix = TargetPresence.packagePrefix(className)?.takeUnless { onBootPath(className) } ?: return false
        val key = key(packageName, prefix)
        val code = installed(packageName) ?: return false.also { prefs.edit { remove(key) } }
        val fingerprint = fingerprint(code)
        val cached = decode(prefs.getString(key, null))
        if (cached != null && cached.fingerprint == fingerprint) return cached.removed
        val removed = scan(code, prefix)
        prefs.edit { putString(key, encode(Row(fingerprint, removed))) }
        return removed
    }

    /** Once per instance: clears the cache after a format or module change, else prunes stale rows. */
    private fun dropIfOutdated() {
        if (checked) return
        checked = true
        if (prefs.getString(VERSION_KEY, null) != cacheVersion) {
            prefs.edit {
                clear()
                putString(VERSION_KEY, cacheVersion)
            }
            return
        }
        val stale = prefs.all.keys - relevantKeys() - VERSION_KEY
        if (stale.isNotEmpty()) prefs.edit { stale.forEach(::remove) }
    }

    /** One cached answer for one build of a package's code. */
    internal data class Row(val fingerprint: String, val removed: Boolean)

    internal companion object {
        const val FILE_NAME = "target_scans"

        /** Bumped whenever the scan or the row format changes meaning. */
        const val FORMAT = 2
        private const val VERSION_KEY = "_version"
        private const val SEPARATOR = ','
        private const val REMOVED = "1"
        private const val NOT_REMOVED = "0"
        private const val FNV_OFFSET = -0x340d631b7bdddcdbL
        private const val FNV_PRIME = 0x100000001b3L
        private const val HEX = 16

        fun create(context: Context): TargetScans {
            val pm = context.packageManager
            return TargetScans(
                prefs = context.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE),
                cacheVersion = "$FORMAT:${BuildConfig.VERSION_CODE}",
                relevantKeys = ::catalogKeys,
                installed = { installedCode(pm, it) },
            )
        }

        fun key(packageName: String, prefix: String): String = "$packageName|$prefix"

        /** Every row a catalog METHOD rule can need: its packages (as installed) × its class's package. */
        fun catalogKeys(): Set<String> = Catalog.rules.flatMapTo(HashSet()) { rule ->
            val prefix = TargetPresence.packagePrefix(rule) ?: return@flatMapTo emptyList<String>()
            rule.packages.filter { it != Catalog.SYSTEM_SCOPE }.map { key(DeviceCoverage.versionPackage(it), prefix) }
        }

        /** The app build, plus each shared library's path, mtime and size (hashed). */
        fun fingerprint(code: InstalledCode): String {
            var hash = FNV_OFFSET
            code.libraries.joinToString("\n") { "${it.path}|${it.lastModified()}|${it.length()}" }.forEach { c ->
                hash = (hash xor c.code.toLong()) * FNV_PRIME
            }
            val libraries = if (code.libraries.isEmpty()) "-" else hash.toULong().toString(HEX)
            return "${code.versionCode}:${code.lastUpdateTime}:$libraries"
        }

        fun encode(row: Row): String = row.fingerprint + SEPARATOR + if (row.removed) REMOVED else NOT_REMOVED

        /** The row stored as [text]; `null` for a missing or malformed one. */
        fun decode(text: String?): Row? {
            val fingerprint = text?.substringBeforeLast(SEPARATOR, missingDelimiterValue = "").orEmpty()
            val flag = text?.substringAfterLast(SEPARATOR)
            return if (fingerprint.isEmpty() || (flag != REMOVED && flag != NOT_REMOVED)) {
                null
            } else {
                Row(fingerprint, flag == REMOVED)
            }
        }

        /** Whether the framework (boot class path) ships [className]; such a class is never the app's. */
        fun isBootClass(className: String): Boolean =
            runCatching { Class.forName(className, false, null) }.isSuccess ||
                runCatching { Class.forName(className, false, ClassLoader.getSystemClassLoader()) }.isSuccess

        /** [packageName]'s build, APKs and shared libraries; `null` when not installed or unreadable. */
        private fun installedCode(pm: PackageManager, packageName: String): InstalledCode? = runCatching {
            val flags = PackageManager.PackageInfoFlags.of(PackageManager.GET_SHARED_LIBRARY_FILES.toLong())
            val info = pm.getPackageInfo(packageName, flags)
            val app = info.applicationInfo ?: return null
            val apks = (listOfNotNull(app.sourceDir) + app.splitSourceDirs.orEmpty()).map(::File)
            val libraries = app.sharedLibraryFiles.orEmpty().map(::File).filter { it !in apks }
            InstalledCode(info.longVersionCode, info.lastUpdateTime, apks, libraries)
        }.getOrNull()
    }
}
