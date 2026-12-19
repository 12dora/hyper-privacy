package io.github.hyperprivacy.core.scope

/**
 * Compatibility policy for packages that must never be injected by LSPosed.
 *
 * Unlike hook-level exclusions (such as `HTTPDNS_EXCLUDED_APPS`), packages listed here abort or
 * self-terminate as soon as any LSPosed module is loaded into their process, even with zero hooks
 * installed. No hook change can help, so they are kept out of the module's LSPosed scope altogether
 * and pruned from any existing scope granted by an earlier version.
 */
public object InjectionPolicy {
    /**
     * Packages excluded from LSPosed injection:
     * - `com.mi.car.mobile` (Xiaomi Auto 2.11.2): sends itself `SIGKILL` even with only a
     *   completely empty LSPosed module in scope; runs normally when unscoped.
     */
    public val excludedPackages: Set<String> = sortedSetOf(
        "com.mi.car.mobile",
    )

    /** Whether [packageName] is incompatible with LSPosed injection and must stay out of scope. */
    public fun isExcluded(packageName: String): Boolean = packageName in excludedPackages

    /** Excluded packages currently present in [grantedScope], in a stable order for `removeScope`. */
    public fun excludedIn(grantedScope: Collection<String>): List<String> {
        val granted = grantedScope as? Set<String> ?: grantedScope.toHashSet()
        return excludedPackages.filter { it in granted }
    }
}
