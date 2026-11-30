package io.github.hyperprivacy.core

import io.github.hyperprivacy.core.method.MethodSelection
import io.github.hyperprivacy.core.rule.Catalog
import io.github.hyperprivacy.core.rule.MethodPattern
import io.github.hyperprivacy.core.rule.MethodShape
import io.github.hyperprivacy.core.rule.RulePayload
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class MethodShapeTest {
    @ParameterizedTest
    @ValueSource(strings = ["q5", "k5", "a.b.c3", "a", "com.x.Outer\$a", "Abc"])
    fun `obfuscated token accepts short R8 class names`(name: String) {
        assertTrue(MethodShape(null, MethodShape.OBFUSCATED).accepts(emptyList(), name), name)
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "java.lang.String", "int", "void", "[Lq5;", "[B", "android.net.Uri", "java.util.Map",
            "java.io.a", "a.b.Long", "a.b.", "",
        ],
    )
    fun `obfuscated token rejects other types`(name: String) {
        assertFalse(MethodShape(null, MethodShape.OBFUSCATED).accepts(emptyList(), name), name)
    }

    @Test
    fun `token applies per parameter and exact names stay exact`() {
        val shape = MethodShape(listOf("int", MethodShape.OBFUSCATED), "void")
        assertTrue(shape.hasObfuscatedTypes)
        assertTrue(shape.accepts(listOf("int", "q5"), "void"))
        assertFalse(shape.accepts(listOf("int", "java.lang.String"), "void"))
        assertFalse(shape.accepts(listOf("q5", "q5"), "void"))
        assertFalse(shape.accepts(listOf("int"), "void"))
        assertFalse(MethodShape(listOf("q5"), "void").accepts(listOf("k5"), "void"))
        assertFalse(MethodShape(listOf("q5"), "void").hasObfuscatedTypes)
        assertFalse(MethodShape(null, null).hasObfuscatedTypes)
    }

    @Test
    fun `renamed rules need a unique match`() {
        val named = RulePayload.Method("a.B", MethodPattern.parse("track"))
        assertFalse(named.needsUniqueMatch)
        val exact = RulePayload.Method("a.B", MethodPattern.parse("track"), params = listOf("q5"), returns = "int")
        assertFalse(exact.needsUniqueMatch)
        assertTrue(
            RulePayload.Method("a.B", MethodPattern.parse("track"), params = listOf("?"), returns = "int")
                .needsUniqueMatch,
        )
        val returnsToken = RulePayload.Method(
            "a.B",
            MethodPattern.parse("track"),
            params = listOf("int"),
            returns = MethodShape.OBFUSCATED,
        )
        assertTrue(returnsToken.needsUniqueMatch)
        assertTrue(
            RulePayload.Method("a.B", MethodPattern.parse("a"), params = listOf("int"), returns = "int")
                .needsUniqueMatch,
        )
    }

    @Test
    fun `token without a full pinned signature is refused`() {
        assertThrows<IllegalArgumentException> {
            RulePayload.Method("a.B", MethodPattern.parse("track"), params = listOf("?"))
        }
        assertThrows<IllegalArgumentException> {
            RulePayload.Method("a.B", MethodPattern.parse("track"), returns = "?")
        }
    }

    @Test
    fun `selection hooks a lone renamed candidate and refuses several`() {
        assertEquals(MethodSelection.Hook(listOf("a")), MethodSelection.of(listOf("a"), requireUnique = true))
        val none = emptyList<String>()
        assertEquals(MethodSelection.Hook(none), MethodSelection.of(none, requireUnique = true))
        assertEquals(MethodSelection.Ambiguous(2), MethodSelection.of(listOf("a", "b"), requireUnique = true))
        val two = listOf("a", "b")
        assertEquals(MethodSelection.Hook(two), MethodSelection.of(two, requireUnique = false))
    }

    @Test
    fun `guard apk-collect matches the old and new builds only`() {
        val payload = assertNotNull(
            Catalog.rules.firstOrNull { it.id == "guard.apk-collect" }?.payload as? RulePayload.Method,
        )
        val params = listOf("android.content.Context", "java.lang.Object")
        // dexdump of CollectPackagesAction: guardprovider 330 (q5) and 360 (k5); <init> is no declared method.
        val b = Triple("b", listOf("java.lang.String", "[B", "int"), "java.lang.String")
        val build330 = listOf(Triple("a", params, "q5"), b)
        val build360 = listOf(Triple("a", params, "k5"), b)
        assertTrue(payload.needsUniqueMatch)
        for (build in listOf(build330, build360)) {
            val hits = build.filter { (name, p, r) -> payload.matches(name, p, r) }
            assertEquals(listOf(build.first()), hits)
        }
        assertFalse(payload.matches("a", params, "java.lang.String"))
        assertFalse(payload.matches("a", listOf("android.content.Context"), "k5"))
    }
}
