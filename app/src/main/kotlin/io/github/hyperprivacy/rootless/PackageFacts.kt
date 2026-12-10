package io.github.hyperprivacy.rootless

import android.content.Context
import android.content.pm.PackageManager
import io.github.hyperprivacy.core.rootless.RootlessPlan.PackageFacts
import java.util.concurrent.ConcurrentHashMap

/**
 * Exact package counts per uid as the shell reported them ([IRootlessService.countPackagesForUid]),
 * for this process's lifetime: lets the page show a confirmed single-member shared uid as such
 * without contacting Shizuku again.
 */
private val exactCounts = ConcurrentHashMap<Int, Int>()

/**
 * Looks up a target package: its uid and sharing, or `null` when not installed.
 *
 * A shared user id is named `<sharedUserId>:<uid>` by [PackageManager.getNameForUid], and package
 * visibility may hide the other packages on it, so this app alone cannot tell a shared user id
 * with one member (e.g. com.mobiletools.systemhelper) from a real shared uid. Then [countForUid]
 * (the shell's exact count, `-1` if unknown) decides, else a count confirmed earlier in this
 * process; without either the uid is treated as shared, the safe side.
 */
internal fun packageFacts(context: Context, countForUid: ((Int) -> Int)? = null): (String) -> PackageFacts? {
    val pm = context.packageManager
    return { packageName ->
        runCatching {
            val uid = pm.getPackageUid(packageName, PackageManager.PackageInfoFlags.of(0))
            val visible = pm.getPackagesForUid(uid)?.size ?: 0
            val sharedUser = pm.getNameForUid(uid) != packageName
            val sharing = if (sharedUser && visible <= 1) exactCount(uid, countForUid) ?: maxOf(visible, 2) else visible
            PackageFacts(uid, sharing)
        }.getOrNull()
    }
}

private fun exactCount(uid: Int, countForUid: ((Int) -> Int)?): Int? {
    val fresh = countForUid?.let { count -> runCatching { count(uid) }.getOrDefault(-1) }?.takeIf { it > 0 }
    if (fresh != null) exactCounts[uid] = fresh
    return fresh ?: exactCounts[uid]
}
