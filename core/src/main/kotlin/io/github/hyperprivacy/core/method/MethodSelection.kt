package io.github.hyperprivacy.core.method

/** Outcome of [MethodSelection.of]. */
public sealed interface MethodSelection<out T> {
    /** The methods to hook (possibly none). */
    public data class Hook<T>(val targets: List<T>) : MethodSelection<T>

    /** [count] candidates matched a rule that needs exactly one, so none is hooked. */
    public data class Ambiguous(val count: Int) : MethodSelection<Nothing>

    public companion object {
        /**
         * Picks what to hook among [candidates] (methods already matching the rule's name and
         * shape). A rule located by renamed identifiers ([requireUnique]) may hook only a single
         * candidate: with several, any guess could silence an unrelated method after a release
         * reshuffles the names, so none is chosen. Other rules hook every candidate.
         */
        public fun <T> of(candidates: List<T>, requireUnique: Boolean): MethodSelection<T> =
            if (requireUnique && candidates.size > 1) Ambiguous(candidates.size) else Hook(candidates)
    }
}
