package io.github.hyperprivacy.ui.apps

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What the Apps tab's batch operations select, write and request. */
class AppsBatchTest {
    private fun app(
        pkg: String,
        label: String = pkg,
        scan: ScanState = ScanState.DONE,
        protected: Boolean = false,
        scoped: Boolean = false,
        requesting: Boolean = false,
    ) = UserAppUi(
        packageName = pkg,
        label = label,
        scan = scan,
        sdks = emptyList(),
        appRules = emptyList(),
        protected = protected,
        scoped = scoped,
        requesting = requesting,
        hideApps = false,
        strict = false,
    )

    @Test
    fun `pending scans and read-only modules are not selectable`() {
        val apps = listOf(
            app("a"),
            app("b", scan = ScanState.PENDING),
            app("c", scan = ScanState.FAILED),
        )
        assertEquals(listOf("a", "c"), selectablePackages(apps, canEdit = true))
        assertEquals(emptyList(), selectablePackages(apps, canEdit = false))
    }

    @Test
    fun `select all covers the filtered list only`() {
        val apps = listOf(app("com.a", "Alpha"), app("com.b", "Beta"), app("com.c", "Alphabet", ScanState.PENDING))
        val shown = apps.filter { AppsSearch(active = true, query = "alph").matches(it) }
        assertEquals(listOf("com.a"), selectablePackages(shown, canEdit = true))
    }

    @Test
    fun `selection adds and removes without duplicates`() {
        val one = toggleSelection(emptySet(), listOf("a", "b"), true)
        assertEquals(setOf("a", "b"), toggleSelection(one, listOf("b"), true))
        assertEquals(setOf("a"), toggleSelection(one, listOf("b", "x"), false))
        assertTrue(toggleSelection(setOf("a"), listOf("a"), false).isEmpty())
    }

    @Test
    fun `selection keeps only what is still shown`() {
        assertEquals(setOf("c"), staleSelection(setOf("a", "b", "c"), listOf("a", "b")))
        assertTrue(staleSelection(setOf("a"), listOf("a", "b")).isEmpty())
    }

    @Test
    fun `a batch writes only apps that change and are checked`() {
        val on = setOf("a")
        val pending = setOf("p")
        val writes = batchWrites(
            packages = listOf("a", "b", "p", "b", "c"),
            on = true,
            isProtected = { it in on },
            isPending = { it in pending },
        )
        assertEquals(listOf("b", "c"), writes)
        assertEquals(
            listOf("a"),
            batchWrites(listOf("a", "b", "p"), on = false, isProtected = { it in on }, isPending = { it in pending }),
        )
    }

    @Test
    fun `an unchanged batch writes nothing`() {
        assertTrue(batchWrites(listOf("a"), on = true, isProtected = { true }, isPending = { false }).isEmpty())
        assertTrue(batchWrites(emptyList(), on = true, isProtected = { false }, isPending = { false }).isEmpty())
    }

    @Test
    fun `the page offers a switch only when it changes something`() {
        val state = AppsUi(
            loaded = true,
            apps = listOf(app("a", protected = true), app("b"), app("p", scan = ScanState.PENDING)),
        )
        assertEquals(listOf("b"), state.batchTargets(listOf("a", "b", "p", "unknown"), on = true))
        assertEquals(listOf("a"), state.batchTargets(listOf("a", "b", "p", "unknown"), on = false))
        assertTrue(state.batchTargets(listOf("a"), on = true).isEmpty())
    }

    @Test
    fun `scope is offered for protected apps without scope or open request`() {
        val apps = listOf(
            app("waiting", protected = true),
            app("asked", protected = true, requesting = true),
            app("granted", protected = true, scoped = true),
            app("off"),
        )
        assertEquals(listOf("waiting"), scopeCandidates(apps))
        assertTrue(scopeCandidates(apps.filter { it.packageName != "waiting" }).isEmpty())
    }

    @Test
    fun `select hint shows only on a plain list to someone who can select`() {
        fun hint(
            seen: Boolean = false,
            canEdit: Boolean = true,
            loaded: Boolean = true,
            searching: Boolean = false,
            selecting: Boolean = false,
            selectable: Int = 2,
        ) = showSelectHint(seen, canEdit, loaded, searching, selecting, selectable)
        assertTrue(hint())
        assertFalse(hint(seen = true))
        assertFalse(hint(canEdit = false))
        assertFalse(hint(loaded = false))
        assertFalse(hint(searching = true))
        assertFalse(hint(selecting = true))
        assertFalse(hint(selectable = 0))
    }
}
