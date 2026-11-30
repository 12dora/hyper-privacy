package io.github.hyperprivacy.ui

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** One message per scope answer, whatever the number of clients in it. */
class ScopeBrokerTest {
    @Test
    fun `nothing to say gives no message`() {
        assertNull(mergeScopeResults(emptyList()))
    }

    @Test
    fun `a restart outranks a plain approval, which outranks a client whose apps were not added`() {
        assertEquals(
            ScopeResult.APPROVED_REBOOT,
            mergeScopeResults(listOf(ScopeResult.APPROVED, ScopeResult.APPROVED_REBOOT)),
        )
        assertEquals(ScopeResult.APPROVED, mergeScopeResults(listOf(ScopeResult.DENIED, ScopeResult.APPROVED)))
    }

    @Test
    fun `a failure or timeout of the whole request is said once`() {
        assertEquals(ScopeResult.DENIED, mergeScopeResults(listOf(ScopeResult.DENIED, ScopeResult.DENIED)))
        assertEquals(
            ScopeResult.NO_RESPONSE,
            mergeScopeResults(listOf(ScopeResult.NO_RESPONSE, ScopeResult.NO_RESPONSE)),
        )
        assertEquals(ScopeResult.UNSUPPORTED, mergeScopeResults(listOf(ScopeResult.UNSUPPORTED)))
    }
}
