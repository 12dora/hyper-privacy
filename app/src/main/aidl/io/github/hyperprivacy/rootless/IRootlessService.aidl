package io.github.hyperprivacy.rootless;

/**
 * Rootless mode's Shizuku UserService (RootlessService), running as shell (uid 2000) or root.
 * Deliberately narrow: firewall-chain commands for catalog FIREWALL targets and a package count per
 * app uid, nothing else; no generic exec.
 * Methods never throw; they return ShellFirewall result codes or tri-state flags.
 */
interface IRootlessService {
    /** Reserved by Shizuku: ends the service process. */
    void destroy() = 16777114;

    /** Enables the OEM deny chain 3; a ShellFirewall.RESULT_* code. */
    int enableChain() = 1;

    /** Whether the OEM deny chain 3 is enabled; a ShellFirewall.FLAG_* code. */
    int getChainEnabled() = 2;

    /** Allows or cuts the package's network; a ShellFirewall.RESULT_* code. */
    int setNetworking(String packageName, boolean allowed) = 3;

    /** The package's entry in the chain: a Networking code (FLAG_TRUE = allowed). */
    int getNetworking(String packageName) = 4;

    /** Exact number of packages on an app uid (shell sees all packages); -1 on failure or a non-app uid. */
    int countPackagesForUid(int uid) = 5;
}
