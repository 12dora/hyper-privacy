package io.github.hyperprivacy.ui

import android.net.Uri
import androidx.activity.ComponentActivity
import io.github.hyperprivacy.core.config.ConfigBackup
import io.github.hyperprivacy.core.config.ProtectionPause
import io.github.hyperprivacy.core.conflict.SwitchOff
import io.github.hyperprivacy.ui.apps.AppSwitch
import io.github.hyperprivacy.ui.apps.AppsUi
import io.github.hyperprivacy.ui.rootless.RootlessModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/*
 * What the screens read and call. [MainViewModel] backs it with the remote preferences, the status
 * store and LSPosed; debug builds can swap in sample data instead ([DemoFactory]).
 */

/** The LSPosed scope of the catalog's system apps. */
internal interface ScopeModel {
    /** One-shot request outcomes. */
    val messages: Flow<ScopeResult>

    /** Asks LSPosed to add the missing entries; only ever on a user tap. */
    fun request()
}

/** The global pause switch. */
internal interface PauseModel {
    fun pause(option: ProtectionPause.Option)

    fun resume()
}

/** The hint about an overlapping module. */
internal interface ConflictModel {
    /** Turns off [switches] of this module; the result undoes it, `null` when nothing changed. */
    suspend fun turnOff(switches: List<SwitchOff>): TurnOffRestore?

    fun restore(restore: TurnOffRestore)

    /** Hides the Overview hint for the modules and areas it names now. */
    fun dismiss()

    /** Shows the Overview hint again for everything dismissed so far. */
    fun restoreHint()
}

/** User-installed apps and their protection. */
internal interface AppsModel {
    val state: StateFlow<AppsUi>

    /** Lists and scans apps the first time an Apps page is shown; later calls do nothing. */
    fun start()

    /** Turns protection on or off for [packages] in one write and, on, one LSPosed request. */
    fun setProtected(packages: Collection<String>, on: Boolean)

    fun setProtected(packageName: String, on: Boolean) = setProtected(listOf(packageName), on)

    /** Asks LSPosed again for an app whose protection is on but which is not in the scope yet. */
    fun retryScope(packageName: String) = requestScope(listOf(packageName))

    /** Asks LSPosed in one request for the scope of protected [packages] that lack it. */
    fun requestScope(packages: Collection<String>)

    fun set(switch: AppSwitch, on: Boolean)

    /** Apps left visible to restricted apps (the list itself is part of [state]). */
    val allowlist: AllowlistModel
}

/** Edits the apps left visible to apps that have app-list hiding on. */
internal interface AllowlistModel {
    /** Adds [packageName] to, or removes it from, the list. */
    fun setAllowed(packageName: String, on: Boolean)

    /** Goes back to the built-in list. */
    fun reset()
}

/** The blocked counts shown on Overview and their page. */
internal fun interface CountsModel {
    /** Restarts the counts from zero; rule health keeps the full history. */
    fun clear()
}

/** Configuration export and import. */
internal interface BackupModel {
    /** A file read and checked, waiting for the user to confirm. */
    val pendingImport: StateFlow<ConfigBackup?>

    val importing: StateFlow<Boolean>

    /** The file text of the current configuration, or `null` when it cannot be read. */
    suspend fun export(): String?

    fun read(uri: Uri)

    fun confirm()

    fun dismiss()
}

internal interface UiModel {
    val state: StateFlow<UiState>
    val device: ScopeModel
    val trackers: AppsModel
    val pause: PauseModel
    val conflicts: ConflictModel
    val config: BackupModel
    val rootless: RootlessModel
    val counts: CountsModel

    fun setRulesEnabled(ruleIds: Collection<String>, enabled: Boolean)

    fun setSwitch(switch: ModuleSwitch, enabled: Boolean)

    fun resetDefaults()

    fun refreshObserved()

    fun clearObserved()

    suspend fun diagnosticReport(includeUserApps: Boolean?): ReportOutcome
}

/**
 * Builds the sample-data model of debug builds' demo mode, or `null` when [activity] was not
 * launched for it. Release builds define no factory at all (`src/release`), and the caller also
 * checks `BuildConfig.DEBUG`, so R8 drops the call.
 */
internal fun interface DemoFactory {
    fun create(activity: ComponentActivity): UiModel?
}
