package io.github.hyperprivacy.ui.rootless

import kotlinx.coroutines.flow.StateFlow

/*
 * Rootless mode: without LSPosed, the FIREWALL rules (whole-app network cuts of vendor reporting
 * apps) are applied through Shizuku with shell (uid 2000) rights. Everything else needs the module.
 */

/** Where Shizuku stands, in the order the user has to fix it. */
internal enum class ShizukuState {
    /** The Shizuku manager app is not installed. */
    NOT_INSTALLED,

    /** Installed, but its service is not running (it has to be started again after every reboot). */
    NOT_RUNNING,

    /** Running, but this app has not been granted access (or the user denied it). */
    NO_PERMISSION,

    /** Running and granted; commands can be sent. */
    READY,
}

/** What one FIREWALL rule does right now in rootless mode. */
internal enum class RootlessRuleState {
    /** The target app is not installed on this device. */
    NOT_INSTALLED,

    /** The target shares its uid with other packages (or is not an app uid): never cut. */
    UNSUPPORTED,

    /** Switched off, or rootless mode is off: the app's network is left alone. */
    OFF,

    /** Switched on and verified as cut in the kernel firewall. */
    BLOCKED,

    /** Switched on but not (yet) applied: Shizuku is unavailable, or the last attempt failed. */
    PENDING,
}

internal data class RootlessRuleUi(
    val ruleId: String,
    /** Switch value (the user's choice, or the rule's default). */
    val enabled: Boolean,
    val state: RootlessRuleState,
)

internal data class RootlessUi(
    /**
     * `false` while the LSPosed module is active (it enforces these rules itself): the rootless
     * entry is then hidden and nothing is applied through Shizuku.
     */
    val available: Boolean = false,
    val shizuku: ShizukuState = ShizukuState.NOT_INSTALLED,
    /** The master switch of rootless mode. */
    val enabled: Boolean = false,
    /** One entry per catalog FIREWALL rule, in catalog order. */
    val rules: List<RootlessRuleUi> = emptyList(),
    /** An apply is in progress. */
    val applying: Boolean = false,
    /** The last apply failed (Shizuku died, command rejected …); cleared by the next success. */
    val failed: Boolean = false,
    /**
     * Cuts made earlier still have to be lifted (mode or a rule was turned off while Shizuku was
     * unavailable): those apps stay offline until Shizuku is reachable again.
     */
    val cleanupPending: Boolean = false,
    /**
     * The first check after start-up is done (the module had its chance to bind): until then
     * [available] is not meaningful yet, so the page must not act on it being `false`.
     */
    val settled: Boolean = false,
) {
    /** Rules currently verified as cut. */
    val blockedCount: Int get() = rules.count { it.state == RootlessRuleState.BLOCKED }

    /** Rootless protection is on and at least one rule is verified as applied. */
    val active: Boolean get() = available && enabled && blockedCount > 0
}

/** What the rootless page reads and calls. */
internal interface RootlessModel {
    val state: StateFlow<RootlessUi>

    /** Re-reads the Shizuku state and the firewall state (on resume of the page). */
    fun refresh()

    /** Turns rootless mode on (applies the switches) or off (clears every cut it owns). */
    fun setEnabled(on: Boolean)

    fun setRuleEnabled(ruleId: String, on: Boolean)

    /** Asks Shizuku for access; only ever on a user tap. */
    fun requestPermission()

    /** Opens the Shizuku manager app (to start its service), or its download page when missing. */
    fun openShizuku()
}
