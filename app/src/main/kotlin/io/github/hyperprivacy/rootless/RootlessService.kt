package io.github.hyperprivacy.rootless

import io.github.hyperprivacy.core.rootless.Networking
import io.github.hyperprivacy.core.rootless.RootlessPlan
import io.github.hyperprivacy.core.rootless.ShellFirewall
import io.github.hyperprivacy.core.rootless.ShellPackages
import java.io.Reader
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.system.exitProcess

/**
 * Rootless mode's Shizuku UserService. Shizuku instantiates it by name (no-arg constructor, kept in
 * proguard-rules.pro) in its own app_process running as shell (uid 2000) or root, with no
 * Application and no Context.
 *
 * It only runs the fixed argv of [ShellFirewall] and [ShellPackages], directly (no shell), and only
 * for catalog FIREWALL targets ([RootlessPlan.isTarget]) or app uids ([ShellPackages.isAppUid]).
 * Nothing is thrown across the binder: every call returns a result code, flag or count.
 */
class RootlessService : IRootlessService.Stub() {
    /** Shizuku's documented contract: destroy() (transaction 16777114) ends this remote process. */
    @Suppress("ExitOutsideMain") // The remote process has no main() of ours; exiting is how it stops.
    override fun destroy() {
        exitProcess(0)
    }

    override fun enableChain(): Int {
        val ran = run(ShellFirewall.enableChainArgv())
        return ran.failure ?: if (ran.exitCode == 0) ShellFirewall.RESULT_OK else ShellFirewall.RESULT_FAILED
    }

    override fun getChainEnabled(): Int {
        val ran = run(ShellFirewall.chainStateArgv())
        if (ran.failure != null) return ShellFirewall.FLAG_UNKNOWN
        return ShellFirewall.encodeFlag(ShellFirewall.parseChainEnabled(ran.output))
    }

    override fun setNetworking(packageName: String?, allowed: Boolean): Int {
        if (packageName == null || !RootlessPlan.isTarget(packageName)) return ShellFirewall.RESULT_REJECTED
        val ran = run(ShellFirewall.setNetworkingArgv(packageName, allowed))
        val confirmed = ran.exitCode == 0 && ShellFirewall.isSetConfirmed(packageName, allowed, ran.output)
        return ran.failure ?: if (confirmed) ShellFirewall.RESULT_OK else ShellFirewall.RESULT_FAILED
    }

    override fun getNetworking(packageName: String?): Int {
        if (packageName == null || !RootlessPlan.isTarget(packageName)) return Networking.UNKNOWN.code
        val ran = run(ShellFirewall.getNetworkingArgv(packageName))
        if (ran.failure != null) return Networking.UNKNOWN.code
        return ShellFirewall.parseNetworking(packageName, ran.output).code
    }

    override fun countPackagesForUid(uid: Int): Int {
        if (!ShellPackages.isAppUid(uid)) return COUNT_FAILED
        val ran = run(ShellPackages.packagesForUidArgv(uid))
        if (ran.failure != null || ran.exitCode != 0) return COUNT_FAILED
        return ShellPackages.parsePackageCount(ran.output)
    }

    /** A finished command, or [failure] ([ShellFirewall.RESULT_TIMEOUT] / [ShellFirewall.RESULT_ERROR]). */
    private class Ran(val exitCode: Int, val output: String, val failure: Int? = null)

    /** Runs [argv] with stdout and stderr merged, killed after [TIMEOUT_MS]; never throws. */
    private fun run(argv: List<String>): Ran = runCatching {
        val process = ProcessBuilder(argv).redirectErrorStream(true).start()
        runCatching { process.outputStream.close() } // No input: cmd must not wait on stdin.
        val output = AtomicReference("")
        // Read on a separate thread so a stuck command cannot block us past the timeout.
        val reader = thread(isDaemon = true, name = "rootless-cmd") {
            runCatching { process.inputStream.bufferedReader().use { output.set(readBounded(it)) } }
        }
        if (process.waitFor(TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
            reader.join(READER_JOIN_MS)
            Ran(process.exitValue(), output.get())
        } else {
            process.destroyForcibly()
            Ran(exitCode = -1, output = "", failure = ShellFirewall.RESULT_TIMEOUT)
        }
    }.getOrElse { Ran(exitCode = -1, output = "", failure = ShellFirewall.RESULT_ERROR) }

    /**
     * The first [MAX_OUTPUT] characters of [reader]; the rest is read and dropped, so the command
     * never blocks on a full pipe and memory stays bounded whatever it prints.
     */
    private fun readBounded(reader: Reader): String {
        val kept = CharArray(MAX_OUTPUT)
        var length = 0
        while (length < MAX_OUTPUT) {
            val read = reader.read(kept, length, MAX_OUTPUT - length)
            if (read < 0) return kept.concatToString(0, length)
            length += read
        }
        val discard = CharArray(DRAIN_CHUNK)
        do {
            val drained = reader.read(discard)
        } while (drained >= 0)
        return kept.concatToString(0, length)
    }

    private companion object {
        const val TIMEOUT_MS = 5_000L
        const val COUNT_FAILED = -1
        const val READER_JOIN_MS = 1_000L
        const val MAX_OUTPUT = 4_096
        const val DRAIN_CHUNK = 1_024
    }
}
