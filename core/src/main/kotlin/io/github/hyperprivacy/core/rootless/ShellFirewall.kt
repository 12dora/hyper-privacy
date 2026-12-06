package io.github.hyperprivacy.core.rootless

import io.github.hyperprivacy.core.firewall.UidPolicy

/**
 * The `cmd connectivity` shell commands rootless mode runs (through Shizuku, as shell uid 2000 or
 * root), and the parsing of their output. They drive the same kernel (BPF) chain the module uses in
 * system_server, `FIREWALL_CHAIN_OEM_DENY_3`, so a cut also covers native and Cronet traffic.
 *
 * Every argv is fixed and run without a shell, so a package name can never become extra arguments
 * or shell syntax; names are still validated ([isValidPackageName]) before they reach an argv.
 *
 * Output formats (AOSP ConnectivityService shell command, verified on HyperOS):
 * `get-package-networking-enabled` prints `<pkg>:deny` or `<pkg>:allow`; `get-chain3-enabled`
 * prints `chain:enabled` or `chain:disabled`; `set-package-networking-enabled` prints
 * `Enabled networking for <pkg>, appId <n>` or `Disabled networking for <pkg>, appId <n>`.
 */
public object ShellFirewall {
    /** Absolute path, so nothing depends on the remote process's PATH. */
    public const val CMD: String = "/system/bin/cmd"

    private const val SERVICE = "connectivity"
    private const val MAX_PACKAGE_NAME = 255
    private val PACKAGE_NAME = Regex("""[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z][A-Za-z0-9_]*)+""")

    /** Result codes of the remote service's commands; nothing else crosses the binder. */
    public const val RESULT_OK: Int = 0

    /** The command ran but reported failure (non-zero exit, unexpected output). */
    public const val RESULT_FAILED: Int = 1

    /** Refused before running: not a valid package name, or not a catalog FIREWALL target. */
    public const val RESULT_REJECTED: Int = 2

    /** The command did not finish in time and was killed. */
    public const val RESULT_TIMEOUT: Int = 3

    /** The command could not be started, or anything else went wrong. */
    public const val RESULT_ERROR: Int = 4

    /** Wire encoding of a tri-state flag (chain enabled, networking allowed). */
    public const val FLAG_TRUE: Int = 1
    public const val FLAG_FALSE: Int = 0
    public const val FLAG_UNKNOWN: Int = -1

    /** A syntactically valid Android package name (at least two segments, no shell metacharacters). */
    public fun isValidPackageName(name: String?): Boolean =
        name != null && name.length <= MAX_PACKAGE_NAME && PACKAGE_NAME.matches(name)

    public fun enableChainArgv(): List<String> = listOf(CMD, SERVICE, "set-chain3-enabled", "true")

    public fun chainStateArgv(): List<String> = listOf(CMD, SERVICE, "get-chain3-enabled")

    public fun setNetworkingArgv(packageName: String, allowed: Boolean): List<String> {
        require(isValidPackageName(packageName)) { "invalid package name" }
        return listOf(CMD, SERVICE, "set-package-networking-enabled", allowed.toString(), packageName)
    }

    public fun getNetworkingArgv(packageName: String): List<String> {
        require(isValidPackageName(packageName)) { "invalid package name" }
        return listOf(CMD, SERVICE, "get-package-networking-enabled", packageName)
    }

    /** Parses `get-package-networking-enabled` output for [packageName]. */
    public fun parseNetworking(packageName: String, output: String): Networking {
        output.lineSequence().map { it.trim() }.forEach { line ->
            when (line) {
                "$packageName:deny" -> return Networking.DENIED
                "$packageName:allow" -> return Networking.ALLOWED
            }
        }
        return Networking.UNKNOWN
    }

    /** Parses `get-chain3-enabled` output; `null` when unrecognised. */
    public fun parseChainEnabled(output: String): Boolean? {
        output.lineSequence().map { it.trim() }.forEach { line ->
            when (line) {
                "chain:enabled" -> return true
                "chain:disabled" -> return false
            }
        }
        return null
    }

    /** Whether `set-package-networking-enabled` output confirms the change for [packageName]. */
    public fun isSetConfirmed(packageName: String, allowed: Boolean, output: String): Boolean {
        val verb = if (allowed) "Enabled" else "Disabled"
        val expected = "$verb networking for $packageName,"
        return output.lineSequence().any { it.trim().startsWith(expected) }
    }

    public fun encodeFlag(value: Boolean?): Int = when (value) {
        true -> FLAG_TRUE
        false -> FLAG_FALSE
        null -> FLAG_UNKNOWN
    }

    public fun decodeFlag(code: Int): Boolean? = when (code) {
        FLAG_TRUE -> true
        FLAG_FALSE -> false
        else -> null
    }
}

/**
 * Counts the packages on a uid through the shell: `cmd package list packages --uid <uid>` prints one
 * `package:<pkg> uid:<uid>` line per package. Shell sees every package, so this is exact where this
 * app's package visibility hides some (a shared user id with a single member, for instance).
 */
public object ShellPackages {
    /** A regular application uid of any user: the only uids whose packages may be counted. */
    public fun isAppUid(uid: Int): Boolean =
        uid >= 0 && uid % UidPolicy.PER_USER_RANGE in UidPolicy.FIRST_APPLICATION_UID..UidPolicy.LAST_APPLICATION_UID

    public fun packagesForUidArgv(uid: Int): List<String> {
        require(isAppUid(uid)) { "not an app uid" }
        return listOf(ShellFirewall.CMD, "package", "list", "packages", "--uid", uid.toString())
    }

    /** Number of `package:` lines in `list packages --uid` output (`0` for none). */
    public fun parsePackageCount(output: String): Int = output.lineSequence().count { it.trim().startsWith("package:") }
}

/** A package's entry in the firewall chain, as read back from the device. */
public enum class Networking {
    ALLOWED,
    DENIED,

    /** Could not be read (command failed, unexpected output, Shizuku unavailable). */
    UNKNOWN,
    ;

    /** Wire code ([ShellFirewall.FLAG_TRUE] = allowed). */
    public val code: Int
        get() = ShellFirewall.encodeFlag(
            when (this) {
                ALLOWED -> true
                DENIED -> false
                UNKNOWN -> null
            },
        )

    public companion object {
        public fun of(code: Int): Networking = when (ShellFirewall.decodeFlag(code)) {
            true -> ALLOWED
            false -> DENIED
            null -> UNKNOWN
        }
    }
}
