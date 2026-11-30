package io.github.hyperprivacy.core

import io.github.hyperprivacy.core.scope.ScopeBatch
import io.github.hyperprivacy.core.scope.ScopeBatch.Kind
import io.github.hyperprivacy.core.scope.ScopeBatch.Part
import io.github.hyperprivacy.core.scope.ScopeBatch.Request
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ScopeBatchTest {
    private enum class Client { TRACKER, CATALOG }

    private val batch = ScopeBatch<Client>()

    @Test
    fun `taps before the send go out as one request`() {
        assertTrue(batch.add(Client.TRACKER, listOf("a")))
        assertTrue(batch.add(Client.TRACKER, listOf("b", "c")))
        assertEquals(setOf("a", "b", "c"), batch.requesting(Client.TRACKER), "queued counts as requesting")
        assertEquals(Request(1, listOf("a", "b", "c")), batch.send())
        assertNull(batch.send(), "nothing new: no second request")
    }

    @Test
    fun `an ask while a request is open re-sends the union as a new generation`() {
        batch.add(Client.TRACKER, listOf("a", "b"))
        batch.send()
        assertTrue(batch.add(Client.TRACKER, listOf("c")))
        assertEquals(Request(2, listOf("a", "b", "c")), batch.send())
        assertEquals(2, batch.openGeneration)
    }

    @Test
    fun `asking again for what the open request covers sends nothing`() {
        batch.add(Client.TRACKER, listOf("a", "b"))
        batch.send()
        assertFalse(batch.add(Client.TRACKER, listOf("a")))
        assertNull(batch.send())
    }

    @Test
    fun `a superseded generation's failure is LSPosed replacing it and is ignored`() {
        batch.add(Client.TRACKER, listOf("a"))
        batch.send()
        batch.add(Client.TRACKER, listOf("b"))
        batch.send()
        assertNull(batch.onFailed(1))
        assertEquals(setOf("a", "b"), batch.requesting(Client.TRACKER))
        assertEquals(2, batch.openGeneration)
    }

    @Test
    fun `the current generation's failure denies every package in it`() {
        batch.add(Client.TRACKER, listOf("a", "b"))
        batch.send()
        val answer = assertNotNull(batch.onFailed(1))
        assertEquals(Kind.FAILED, answer.kind)
        assertTrue(answer.first)
        assertEquals(Part(setOf("a", "b"), emptySet(), setOf("a", "b")), answer.parts[Client.TRACKER])
        assertTrue(batch.requesting.isEmpty())
        assertNull(batch.openGeneration)
        assertNull(batch.onFailed(1), "answered once")
    }

    @Test
    fun `an approval of a subset approves those and denies the rest`() {
        batch.add(Client.TRACKER, listOf("a", "b", "c"))
        batch.send()
        val answer = assertNotNull(batch.onApproved(1, listOf("a", "c")))
        assertEquals(Kind.APPROVED, answer.kind)
        assertEquals(Part(setOf("a", "b", "c"), setOf("a", "c"), setOf("a", "b", "c")), answer.parts[Client.TRACKER])
        assertTrue(batch.requesting.isEmpty())
    }

    @Test
    fun `removing drops a package from the open request without a re-send`() {
        batch.add(Client.TRACKER, listOf("a", "b"))
        batch.send()
        batch.remove(Client.TRACKER, listOf("a"))
        assertEquals(setOf("b"), batch.requesting)
        assertNull(batch.send())
        val answer = assertNotNull(batch.onApproved(1, listOf("a", "b")))
        val part = assertNotNull(answer.parts[Client.TRACKER])
        assertEquals(setOf("a", "b"), part.approved, "the client still learns what was added, to take it out")
        assertEquals(setOf("b"), part.current)
    }

    @Test
    fun `an open request left covering nothing wanted is not re-sent, and its answer is current for none`() {
        batch.add(Client.TRACKER, listOf("a"))
        batch.send()
        batch.remove(Client.TRACKER, listOf("a"))
        assertTrue(batch.requesting.isEmpty())
        assertNull(batch.send())
        val answer = assertNotNull(batch.onFailed(1))
        assertEquals(emptySet<String>(), answer.parts[Client.TRACKER]?.current)
    }

    @Test
    fun `a removed package is not carried into the next generation, and an empty list is never sent`() {
        batch.add(Client.TRACKER, listOf("a"))
        batch.send()
        batch.remove(Client.TRACKER, listOf("a"))
        batch.add(Client.TRACKER, listOf("b"))
        assertEquals(Request(2, listOf("b")), batch.send())
        batch.remove(Client.TRACKER, listOf("b"))
        batch.add(Client.TRACKER, emptyList())
        assertNull(batch.send())
    }

    @Test
    fun `removing a queued package before the send cancels it`() {
        batch.add(Client.TRACKER, listOf("a"))
        batch.remove(Client.TRACKER, listOf("a"))
        assertNull(batch.send())
    }

    @Test
    fun `a timeout is reported once and keeps the request open for a late approval`() {
        batch.add(Client.TRACKER, listOf("a", "b"))
        batch.send()
        val timeout = assertNotNull(batch.onTimeout(1))
        assertEquals(Kind.NO_RESPONSE, timeout.kind)
        assertTrue(timeout.first)
        assertNull(batch.onTimeout(1))
        assertEquals(1, batch.openGeneration, "still open")
        assertEquals(emptySet<String>(), batch.requesting(Client.TRACKER), "no longer requesting: can ask again")

        val late = assertNotNull(batch.onApproved(1, listOf("a", "b")))
        assertFalse(late.first)
        assertEquals(setOf("a", "b"), late.parts[Client.TRACKER]?.approved)
        assertTrue(batch.requesting.isEmpty())
    }

    @Test
    fun `asking again after a timeout re-sends the union, and a racing approval of the old one still counts`() {
        batch.add(Client.CATALOG, listOf("a"))
        batch.add(Client.TRACKER, listOf("u"))
        batch.send()
        batch.onTimeout(1)
        assertTrue(batch.requesting.isEmpty())
        assertTrue(batch.add(Client.CATALOG, listOf("a")))
        assertEquals(setOf("a"), batch.requesting(Client.CATALOG))
        assertEquals(Request(2, listOf("a", "u")), batch.send())
        assertEquals(setOf("a", "u"), batch.requesting)
        val late = assertNotNull(batch.onApproved(1, listOf("a")))
        assertEquals(setOf("a"), late.parts[Client.CATALOG]?.approved)
        assertEquals(setOf("u"), batch.requesting)
        assertNull(batch.onFailed(1), "answered")
    }

    @Test
    fun `a late approval of a superseded generation is applied and settles those packages`() {
        batch.add(Client.TRACKER, listOf("a"))
        batch.send()
        batch.add(Client.TRACKER, listOf("b"))
        batch.send()
        val answer = assertNotNull(batch.onApproved(1, listOf("a")))
        assertTrue(answer.first)
        assertEquals(Part(setOf("a"), setOf("a"), setOf("a")), answer.parts[Client.TRACKER], "a was still wanted")
        assertEquals(setOf("b"), batch.requesting, "a is granted; b still waits on generation 2")
        assertEquals(2, batch.openGeneration)
        assertNull(batch.onFailed(1), "already answered")
    }

    @Test
    fun `a newer approval listing a package an earlier one settled answers only what still waited`() {
        batch.add(Client.TRACKER, listOf("a"))
        batch.send()
        batch.add(Client.TRACKER, listOf("b"))
        batch.send()
        batch.onApproved(1, listOf("a"))
        // b was uninstalled before generation 2 was approved: LSPosed lists only a.
        val answer = assertNotNull(batch.onApproved(2, listOf("a")))
        assertEquals(Part(setOf("a", "b"), setOf("a"), setOf("b")), answer.parts[Client.TRACKER])
    }

    @Test
    fun `a client whose packages an earlier approval settled has nothing current in the newer one`() {
        batch.add(Client.CATALOG, listOf("android", "c1"))
        batch.send()
        batch.add(Client.TRACKER, listOf("u1"))
        batch.send()
        batch.onApproved(1, listOf("android", "c1"))
        val answer = assertNotNull(batch.onApproved(2, listOf("android", "c1", "u1")))
        assertEquals(emptySet<String>(), answer.parts[Client.CATALOG]?.current)
        assertEquals(setOf("u1"), answer.parts[Client.TRACKER]?.current)
    }

    @Test
    fun `packages granted outside the app are dropped and not sent again`() {
        batch.add(Client.TRACKER, listOf("a", "b"))
        batch.send()
        batch.remove(Client.TRACKER, listOf("a"))
        batch.add(Client.TRACKER, listOf("c"))
        assertEquals(Request(2, listOf("b", "c")), batch.send())
        batch.remove(Client.TRACKER, listOf("b", "c"))
        val timeout = assertNotNull(batch.onTimeout(2))
        assertEquals(emptySet<String>(), timeout.parts[Client.TRACKER]?.current, "nothing to report")
    }

    @Test
    fun `clients share one request and each gets only its own share`() {
        batch.add(Client.TRACKER, listOf("u1"))
        batch.add(Client.CATALOG, listOf("android", "c1"))
        assertEquals(Request(1, listOf("u1", "android", "c1")), batch.send())
        val answer = assertNotNull(batch.onApproved(1, listOf("u1", "c1")))
        assertEquals(Part(setOf("u1"), setOf("u1"), setOf("u1")), answer.parts[Client.TRACKER])
        assertEquals(Part(setOf("android", "c1"), setOf("c1"), setOf("android", "c1")), answer.parts[Client.CATALOG])
    }

    @Test
    fun `a catalog ask never supersedes tracker packages away`() {
        batch.add(Client.TRACKER, listOf("u1"))
        batch.send()
        batch.add(Client.CATALOG, listOf("c1"))
        assertEquals(Request(2, listOf("u1", "c1")), batch.send())
        assertNull(batch.onFailed(1))
        val answer = assertNotNull(batch.onFailed(2))
        assertEquals(setOf("u1"), answer.parts[Client.TRACKER]?.current)
        assertEquals(setOf("c1"), answer.parts[Client.CATALOG]?.current)
    }

    @Test
    fun `a package both clients want stays until both let go`() {
        batch.add(Client.TRACKER, listOf("x"))
        batch.add(Client.CATALOG, listOf("x"))
        batch.remove(Client.TRACKER, listOf("x"))
        assertEquals(setOf("x"), batch.requesting(Client.CATALOG))
        assertEquals(emptySet<String>(), batch.requesting(Client.TRACKER))
        batch.remove(Client.CATALOG, listOf("x"))
        assertNull(batch.send())
    }

    @Test
    fun `a package asked again meanwhile survives the open request's denial`() {
        batch.add(Client.TRACKER, listOf("a"))
        batch.send()
        batch.onTimeout(1)
        batch.add(Client.TRACKER, listOf("a"))
        batch.onFailed(1)
        assertEquals(setOf("a"), batch.requesting)
        assertEquals(Request(2, listOf("a")), batch.send())
    }

    @Test
    fun `expiry stops waiting silently`() {
        batch.add(Client.TRACKER, listOf("a"))
        batch.send()
        batch.onTimeout(1)
        batch.expire(1)
        assertTrue(batch.requesting.isEmpty())
        assertNull(batch.openGeneration)
        assertNull(batch.onApproved(1, listOf("a")))
    }
}
