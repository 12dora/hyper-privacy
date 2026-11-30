package io.github.hyperprivacy.core

import io.github.hyperprivacy.core.health.TargetPresence
import io.github.hyperprivacy.core.rule.Catalog
import io.github.hyperprivacy.core.rule.RuleKind
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class TargetPresenceTest {
    @Test
    fun `package prefix of a class name`() {
        assertEquals("com.xiaomi.analytics.", TargetPresence.packagePrefix("com.xiaomi.analytics.Analytics"))
        assertEquals("com.foo.", TargetPresence.packagePrefix("com.foo.Bar\$Inner"))
        assertEquals("com.foo.", TargetPresence.packagePrefix("com.foo.Bar\$Inner\$1"))
        assertEquals("a.", TargetPresence.packagePrefix("a.B"))
    }

    @Test
    fun `no prefix for the default package or malformed names`() {
        assertNull(TargetPresence.packagePrefix("q5"))
        assertNull(TargetPresence.packagePrefix("Outer\$Inner"))
        assertNull(TargetPresence.packagePrefix(""))
        assertNull(TargetPresence.packagePrefix(".Foo"))
        assertNull(TargetPresence.packagePrefix("com..Foo"))
    }

    @Test
    fun `only method rules have a prefix`() {
        val analytics = assertNotNull(Catalog.byId("xiaomi-analytics.method"))
        assertEquals("com.xiaomi.analytics.", TargetPresence.packagePrefix(analytics))
        Catalog.rules.filter { it.kind != RuleKind.METHOD }.forEach {
            assertNull(TargetPresence.packagePrefix(it), it.id)
        }
    }
}
