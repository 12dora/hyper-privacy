package io.github.hyperprivacy.rootless

import android.content.Context
import android.content.pm.PackageManager
import io.github.hyperprivacy.core.rootless.RootlessPlan.PackageFacts

/**
 * Looks up a target package: its uid and sharing, or `null` when not installed. A shared user id
 * is named `<sharedUserId>:<uid>` by [PackageManager.getNameForUid], so a uid is counted as
 * shared even when package visibility hides the other packages on it.
 */
internal fun packageFacts(context: Context): (String) -> PackageFacts? {
    val pm = context.packageManager
    return { packageName ->
        runCatching {
            val uid = pm.getPackageUid(packageName, PackageManager.PackageInfoFlags.of(0))
            val sharing = pm.getPackagesForUid(uid)?.size ?: 0
            val shared = pm.getNameForUid(uid) != packageName
            PackageFacts(uid, if (shared) maxOf(sharing, 2) else sharing)
        }.getOrNull()
    }
}
