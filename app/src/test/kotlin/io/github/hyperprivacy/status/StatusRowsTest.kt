package io.github.hyperprivacy.status

import io.github.hyperprivacy.core.health.ActivationHistory
import io.github.hyperprivacy.core.status.HookState
import io.github.hyperprivacy.core.status.HookState.ACTIVE
import io.github.hyperprivacy.core.status.HookState.MISSED
import io.github.hyperprivacy.core.status.RuleReport
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class StatusRowsTest {
    private val full = StoredStatus(
        state = ACTIVE,
        totalHits = 42,
        reportedAt = 1_000,
        lastHitAt = 900,
        activeSince = 100,
        history = ActivationHistory(firstActiveAt = 50, lastActiveVersion = 200, lastActiveVersionSince = 600),
        lastHitVersion = 100,
    )

    private fun report(state: HookState = ACTIVE, hits: Long = 0) = RuleReport("com.example", "rule", state, hits)

    @Test
    fun `ten-field rows round-trip`() {
        assertEquals("ACTIVE,42,1000,900,100,50,200,600,100,0", StatusRows.encode(full))
        assertEquals(full, StatusRows.decode(StatusRows.encode(full)))
        val empty = StoredStatus(MISSED, 0, 5)
        assertEquals(empty, StatusRows.decode(StatusRows.encode(empty)))
        val cleared = full.copy(clearedHits = 40)
        assertEquals("ACTIVE,42,1000,900,100,50,200,600,100,40", StatusRows.encode(cleared))
        assertEquals(cleared, StatusRows.decode(StatusRows.encode(cleared)))
    }

    @Test
    fun `nine-field rows read as never cleared, an empty baseline too`() {
        assertEquals(full, StatusRows.decode("ACTIVE,42,1000,900,100,50,200,600,100"))
        assertEquals(full, StatusRows.decode("ACTIVE,42,1000,900,100,50,200,600,100,"))
        assertEquals(42L, full.displayedHits)
    }

    @Test
    fun `displayed hits count from the clear and are never negative`() {
        val cleared = full.copy(clearedHits = 42)
        assertEquals(0L, cleared.displayedHits)
        assertEquals(42L, cleared.totalHits)
        val next = StatusRows.next(cleared, report(hits = 3), now = 2_000, version = 300)
        assertEquals(45L, next.totalHits)
        assertEquals(42L, next.clearedHits)
        assertEquals(3L, next.displayedHits)
        assertEquals(0L, full.copy(clearedHits = 50).displayedHits)
    }

    @Test
    fun `clearing keeps what health reads`() {
        val cleared = StatusRows.decode(StatusRows.encode(full.copy(clearedHits = full.totalHits)))
        assertEquals(full.copy(clearedHits = 42), cleared)
        assertEquals(full.totalHits, cleared?.totalHits)
        assertEquals(full.lastHitAt, cleared?.lastHitAt)
        assertEquals(full.lastHitVersion, cleared?.lastHitVersion)
        assertEquals(full.history, cleared?.history)
    }

    @Test
    fun `seven-field rows keep their history and get null new fields`() {
        val decoded = StatusRows.decode("ACTIVE,42,1000,900,100,50,200")
        assertEquals(ActivationHistory(firstActiveAt = 50, lastActiveVersion = 200), decoded?.history)
        assertNull(decoded?.history?.lastActiveVersionSince)
        assertNull(decoded?.lastHitVersion)
        assertEquals(900L, decoded?.lastHitAt)
    }

    @Test
    fun `older rows are still read`() {
        assertEquals(StoredStatus(ACTIVE, 3, 9, history = ActivationHistory(9)), StatusRows.decode("ACTIVE,3,9"))
        assertEquals(
            StoredStatus(ACTIVE, 3, 9, lastHitAt = 8, activeSince = 7, history = ActivationHistory(7)),
            StatusRows.decode("ACTIVE,3,9,8,7"),
        )
    }

    @Test
    fun `unknown sizes are rejected, later formats read up to the tenth field`() {
        listOf("ACTIVE,3,9,8", "ACTIVE,3,9,8,7,6", "ACTIVE,3,9,8,7,6,5,4", "ACTIVE,3", "").forEach {
            assertNull(StatusRows.decode(it), it)
        }
        assertNull(StatusRows.decode(null))
        assertEquals(full, StatusRows.decode(StatusRows.encode(full) + ",x,y"))
        assertEquals(full.copy(clearedHits = 7), StatusRows.decode("ACTIVE,42,1000,900,100,50,200,600,100,7,x"))
    }

    @Test
    fun `the rule's last hit is the latest across its packages`() {
        assertNull(StatusRows.lastHitAcross(emptyList()))
        assertNull(StatusRows.lastHitAcross(listOf(null, StoredStatus(ACTIVE, 0, 5))))
        assertEquals(900L, StatusRows.lastHitAcross(listOf(full, null, full.copy(lastHitAt = 300))))
        assertEquals(1_500L, StatusRows.lastHitAcross(listOf(full, StoredStatus(ACTIVE, 1, 5, lastHitAt = 1_500))))
    }

    @Test
    fun `a hit records the version that ran`() {
        val next = StatusRows.next(full, report(hits = 2), now = 2_000, version = 300)
        assertEquals(2_000L, next.lastHitAt)
        assertEquals(300L, next.lastHitVersion)
        assertEquals(44L, next.totalHits)
        assertEquals(ActivationHistory(50, 300, 2_000), next.history)
    }

    @Test
    fun `a hit with an unknown version clears the hit version`() {
        val next = StatusRows.next(full, report(hits = 1), now = 2_000, version = null)
        assertNull(next.lastHitVersion)
        assertEquals(full.history, next.history)
    }

    @Test
    fun `no hit keeps the previous hit and its version`() {
        val next = StatusRows.next(full, report(), now = 2_000, version = 300)
        assertEquals(900L, next.lastHitAt)
        assertEquals(100L, next.lastHitVersion)
        assertEquals(100L, next.activeSince)
        val missed = StatusRows.next(full, report(state = MISSED), now = 2_000, version = 300)
        assertEquals(100L, missed.lastHitVersion)
        assertNull(missed.activeSince)
        assertEquals(full.history, missed.history)
    }
}
