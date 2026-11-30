package io.github.hyperprivacy.core.health

import io.github.hyperprivacy.core.rule.Rule
import io.github.hyperprivacy.core.rule.RulePayload
import io.github.hyperprivacy.core.tracker.CodePrefixMatcher
import io.github.hyperprivacy.core.tracker.DexScanner
import java.io.File

/**
 * Whether an app version still ships the code a METHOD rule hooks, to tell a vendor that removed a
 * component ([Health.NOT_APPLICABLE]) from one that renamed or reshaped it ([Health.BROKEN]).
 *
 * The test is the Java package of the hooked class (`com.xiaomi.analytics.` for
 * `com.xiaomi.analytics.Analytics`): a removed SDK leaves no type under it in any dex, while a
 * renamed or moved class usually leaves its siblings or references behind. Every doubt answers
 * "not removed", so a stale rule is never hidden.
 */
public object TargetPresence {
    private const val OWNER = "target"

    /**
     * The Java package prefix (with a trailing dot) of the class [rule] hooks; `null` when [rule]
     * is not a METHOD rule or the class is in the default package (R8 output such as `q5`, where
     * a prefix would match every top-level class).
     */
    public fun packagePrefix(rule: Rule): String? =
        (rule.payload as? RulePayload.Method)?.className?.let(::packagePrefix)

    /**
     * `com.foo.` for `com.foo.Bar` and for a nested `com.foo.Bar$Inner`; `null` for a class in the
     * default package, a blank name or a malformed one (an empty package segment).
     */
    public fun packagePrefix(className: String): String? {
        val pkg = className.trim().substringBeforeLast('.', missingDelimiterValue = "")
        if (pkg.isEmpty() || pkg.split('.').any { it.isEmpty() }) return null
        return "$pkg."
    }

    /**
     * Whether [apks] (base APK first, then splits) and the app's shared [libraries] (each a jar or
     * APK of its own) provably contain no type under [prefix]: true only when [DexScanner] read
     * every dex of every file in full and found none. An unreadable file, a library without dex
     * (its code compiled elsewhere), a bound reached, malformed dex, a prefix the matcher cannot use
     * or any other failure answers false.
     */
    // A corrupt APK must never crash the caller; any failure means "cannot tell", i.e. not removed.
    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    public fun isRemoved(apks: List<File>, prefix: String, libraries: List<File> = emptyList()): Boolean = try {
        val matcher = CodePrefixMatcher(listOf(prefix to OWNER))
        !matcher.isEmpty && (listOf(apks) + libraries.map { listOf(it) }).all { files ->
            val scan = DexScanner.scanApksDetailed(files, matcher)
            scan.complete && scan.ids.isEmpty()
        }
    } catch (_: Exception) {
        false
    }
}
