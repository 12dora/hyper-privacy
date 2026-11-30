package io.github.hyperprivacy.core.rule

/**
 * Install-time signature check of a METHOD rule ([RulePayload.Method.params] /
 * [RulePayload.Method.returns]): `null` means "not pinned". Names are binary names as
 * `Class.getName` returns them, so `int` and `java.lang.Integer` never match each other.
 *
 * An entry may instead be [OBFUSCATED] (`?`): any non-primitive, non-array type whose simple name
 * is an R8-style short identifier (`q5`, `k5`, `a.b.c3`), for a type the vendor renames from one
 * release to the next. It is deliberately loose (it also fits e.g. `android.net.Uri`), so the
 * rest of the signature must pin the method, and the hook installer additionally insists on
 * exactly one match ([io.github.hyperprivacy.core.method.MethodSelection]).
 */
public data class MethodShape(val params: List<String>?, val returns: String?) {
    /** Whether any pinned entry is the [OBFUSCATED] token. */
    public val hasObfuscatedTypes: Boolean get() = returns == OBFUSCATED || params?.contains(OBFUSCATED) == true

    /** Whether a method taking [paramNames] and returning [returnName] has this shape. */
    public fun accepts(paramNames: List<String>, returnName: String): Boolean =
        paramsFit(paramNames) && (returns == null || fits(returns, returnName))

    private fun paramsFit(paramNames: List<String>): Boolean =
        params == null || (params.size == paramNames.size && params.indices.all { fits(params[it], paramNames[it]) })

    public companion object {
        /** Token standing for one R8-renamed type in [params] or [returns]. */
        public const val OBFUSCATED: String = "?"

        private const val OBFUSCATED_MAX_LENGTH = 3

        /** `Class.getName` of the eight primitive types and `void`. */
        public val PRIMITIVE_NAMES: Set<String> =
            setOf("boolean", "byte", "short", "char", "int", "long", "float", "double", "void")

        /** Whether [binaryName] is a class (not a primitive or array) with an R8-style short simple name. */
        public fun isObfuscatedType(binaryName: String): Boolean {
            if (binaryName in PRIMITIVE_NAMES || binaryName.startsWith('[')) return false
            val simple = binaryName.substring(binaryName.lastIndexOfAny(charArrayOf('.', '$')) + 1)
            return simple.length in 1..OBFUSCATED_MAX_LENGTH
        }

        private fun fits(pinned: String, actual: String): Boolean =
            if (pinned == OBFUSCATED) isObfuscatedType(actual) else pinned == actual
    }
}
