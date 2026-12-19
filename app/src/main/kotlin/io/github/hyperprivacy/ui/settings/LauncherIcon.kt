package io.github.hyperprivacy.ui.settings

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.compose.runtime.Immutable
import io.github.hyperprivacy.core.conflict.ModuleOverlap

@Immutable
internal data class LauncherIconState(val hidden: Boolean = false, val canHide: Boolean = false) {
    val enabled: Boolean get() = hidden || canHide

    fun canApply(hide: Boolean): Boolean = !hide || canHide
}

internal object LauncherIcon {
    const val ALIAS_CLASS: String = "io.github.hyperprivacy.ui.LauncherAlias"

    fun component(context: Context): ComponentName = ComponentName(context, ALIAS_CLASS)

    fun canHide(frameworkBound: Boolean, hasSettingsEntry: Boolean): Boolean = frameworkBound && hasSettingsEntry

    fun state(context: Context, frameworkBound: Boolean): LauncherIconState = LauncherIconState(
        hidden = isHidden(context),
        canHide = canHide(frameworkBound, hasSettingsEntry(context)),
    )

    fun isHidden(context: Context): Boolean = runCatching {
        context.packageManager.getComponentEnabledSetting(component(context)) ==
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
    }.getOrDefault(false)

    // Queries only this app's own package, which is always visible without extra manifest permissions.
    @SuppressLint("QueryPermissionsNeeded")
    fun hasSettingsEntry(context: Context): Boolean = runCatching {
        val intent = Intent(Intent.ACTION_MAIN)
            .addCategory(ModuleOverlap.SETTINGS_CATEGORY)
            .setPackage(context.packageName)
        val info = context.packageManager
            .resolveActivity(intent, PackageManager.ResolveInfoFlags.of(0))
            ?.activityInfo
        info != null && info.packageName == context.packageName && info.name != ALIAS_CLASS
    }.getOrDefault(false)

    fun setHidden(context: Context, hidden: Boolean, frameworkBound: Boolean): LauncherIconState = toggle(
        current = state(context, frameworkBound),
        hide = hidden,
        live = true,
        setComponentState = { next ->
            runCatching {
                context.packageManager.setComponentEnabledSetting(
                    component(context),
                    next,
                    PackageManager.DONT_KILL_APP,
                )
            }
        },
        readState = { state(context, frameworkBound) },
    )

    fun toggle(
        current: LauncherIconState,
        hide: Boolean,
        live: Boolean,
        setComponentState: (Int) -> Unit,
        readState: () -> LauncherIconState,
    ): LauncherIconState {
        if (!current.canApply(hide)) return current
        if (!live) return current.copy(hidden = hide)
        setComponentState(componentStateFor(hide))
        return readState()
    }

    fun componentStateFor(hidden: Boolean): Int = if (hidden) {
        PackageManager.COMPONENT_ENABLED_STATE_DISABLED
    } else {
        PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
    }
}
