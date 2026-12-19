package io.github.hyperprivacy.core.status

/**
 * Facts about one hooked process, sent alongside its rule reports so the app can tell which app
 * version actually ran and when.
 *
 * @property versionCode the host's own installed `longVersionCode`.
 * @property processStartAt wall-clock millis at which the process started.
 * @property repeatedExitAt latest matching abnormal foreground exit epoch millis when a repeated
 *   exit alert was detected, or `0` for normal process reports.
 */
public data class ProcessMeta(
    val packageName: String,
    val versionCode: Long,
    val processStartAt: Long,
    val repeatedExitAt: Long = 0L,
) {
    public companion object {
        /**
         * Name system_server reports the module's own code version under: the version of the
         * module APK it loaded at boot, which differs from the installed one after an update
         * until the device restarts. Has no dot, so it never collides with a package name.
         */
        public const val MODULE: String = "module"
    }
}

/**
 * Wire format for [ProcessMeta] rows: `package  versionCode  processStartAt` per line, with an
 * optional 4th `repeatedExitAt` column emitted only when [ProcessMeta.repeatedExitAt] is positive.
 */
public object MetaCodec {
    internal const val MIN_FIELD_COUNT = 3
    internal const val MAX_FIELD_COUNT = 4

    public fun encode(rows: Iterable<ProcessMeta>): String = TsvRows.encode(rows.map(::fields))

    internal fun fields(it: ProcessMeta): List<String> = if (it.repeatedExitAt > 0L) {
        listOf(
            it.packageName,
            it.versionCode.toString(),
            it.processStartAt.toString(),
            it.repeatedExitAt.toString(),
        )
    } else {
        listOf(it.packageName, it.versionCode.toString(), it.processStartAt.toString())
    }

    public fun decode(text: String?, maxRows: Int = TsvRows.DEFAULT_MAX_ROWS): List<ProcessMeta> =
        TsvRows.decode(text, MIN_FIELD_COUNT, MAX_FIELD_COUNT, maxRows, ::parse)

    internal fun parse(fields: List<String>): ProcessMeta? {
        val pkg = fields[0].ifEmpty { return null }
        val code = fields[1].toLongOrNull()?.takeIf { it >= 0 } ?: return null
        val startedAt = fields[2].toLongOrNull()?.takeIf { it >= 0 } ?: return null
        val repeatedExitAt = if (fields.size == MAX_FIELD_COUNT) {
            fields[MIN_FIELD_COUNT].toLongOrNull()?.takeIf { it > 0 }
        } else {
            0L
        } ?: return null
        return ProcessMeta(pkg, code, startedAt, repeatedExitAt)
    }
}
