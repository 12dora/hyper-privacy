package io.github.hyperprivacy.xposed

import java.util.concurrent.atomic.AtomicBoolean

/**
 * Admits the process's own package exactly once, and only from a load that carries app code.
 *
 * Long-lived processes (systemui) get extra first-package callbacks for resource-only `LoadedApk`s,
 * which hand over the boot loader. Installing from those would re-hook and let a rule that cannot
 * find its app class overwrite the earlier ACTIVE status with MISSED.
 */
internal class OwnPackageGate(private val isBootLoader: (ClassLoader) -> Boolean = { isBootClassLoader(it) }) {
    private val once = AtomicBoolean(false)

    /** A boot-loader callback is rejected before the flag is touched, so a later real load still installs. */
    fun admit(isFirstPackage: Boolean, classLoader: ClassLoader): Boolean =
        isFirstPackage && !isBootLoader(classLoader) && once.compareAndSet(false, true)
}

/** On Android `Object.class.getClassLoader()` is the BootClassLoader instance, not null. */
internal fun isBootClassLoader(classLoader: ClassLoader, boot: ClassLoader? = Any::class.java.classLoader): Boolean =
    classLoader === boot || classLoader.javaClass.name == "java.lang.BootClassLoader"
