package io.github.hyperprivacy.core

import io.github.hyperprivacy.core.rootless.Networking
import io.github.hyperprivacy.core.rootless.RootlessPlan
import io.github.hyperprivacy.core.rootless.RootlessPlan.Change
import io.github.hyperprivacy.core.rootless.RootlessPlan.Eligibility
import io.github.hyperprivacy.core.rootless.RootlessPlan.PackageFacts
import io.github.hyperprivacy.core.rootless.RootlessPlan.RuleState
import io.github.hyperprivacy.core.rootless.ShellFirewall
import io.github.hyperprivacy.core.rule.Catalog
import io.github.hyperprivacy.core.rule.Rule
import io.github.hyperprivacy.core.rule.RuleKind
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RootlessTest {
    private val rules = RootlessPlan.RULES
    private val solo: (String) -> PackageFacts? = { PackageFacts(uid = 10_000 + it.length, packagesSharingUid = 1) }
    private val defaults: (Rule) -> Boolean = { it.defaultOn }

    @Test
    fun `rules are exactly the catalog FIREWALL rules in catalog order`() {
        assertEquals(Catalog.rules.filter { it.kind == RuleKind.FIREWALL }.map { it.id }, rules.map { it.id })
        assertTrue(rules.isNotEmpty())
        assertTrue(rules.all { it.kind == RuleKind.FIREWALL })
        assertEquals(rules.flatMap { it.packages }.toSet(), RootlessPlan.TARGETS)
    }

    @Test
    fun `only valid catalog targets pass the service allowlist`() {
        RootlessPlan.TARGETS.forEach { assertTrue(RootlessPlan.isTarget(it), it) }
        listOf(null, "", "com.android.chrome", "android", "com.miui.analytics; reboot", "com.miui.analytics ")
            .forEach { assertFalse(RootlessPlan.isTarget(it), "$it") }
    }

    @Test
    fun `package names are validated`() {
        assertTrue(ShellFirewall.isValidPackageName("com.miui.analytics"))
        assertTrue(ShellFirewall.isValidPackageName("com.xiaomi.simactivate.service"))
        listOf(null, "", "analytics", "-rf", "com..miui", "com.miui.", "1com.x", "com.x\nfoo", "com.x y", "a.b/c")
            .forEach { assertFalse(ShellFirewall.isValidPackageName(it), "$it") }
        assertFalse(ShellFirewall.isValidPackageName("a." + "b".repeat(300)))
    }

    @Test
    fun `argv is fixed and carries the package as one argument`() {
        assertEquals(
            listOf("/system/bin/cmd", "connectivity", "set-package-networking-enabled", "false", "com.miui.analytics"),
            ShellFirewall.setNetworkingArgv("com.miui.analytics", allowed = false),
        )
        assertEquals(
            listOf("/system/bin/cmd", "connectivity", "get-package-networking-enabled", "com.miui.analytics"),
            ShellFirewall.getNetworkingArgv("com.miui.analytics"),
        )
        assertEquals(
            listOf("/system/bin/cmd", "connectivity", "set-chain3-enabled", "true"),
            ShellFirewall.enableChainArgv(),
        )
        assertEquals(listOf("/system/bin/cmd", "connectivity", "get-chain3-enabled"), ShellFirewall.chainStateArgv())
        assertThrows<IllegalArgumentException> { ShellFirewall.setNetworkingArgv("x; reboot", allowed = true) }
        assertThrows<IllegalArgumentException> { ShellFirewall.getNetworkingArgv("") }
    }

    @Test
    fun `output is parsed`() {
        val pkg = "com.miui.analytics"
        assertEquals(Networking.DENIED, ShellFirewall.parseNetworking(pkg, "com.miui.analytics:deny\n"))
        assertEquals(Networking.ALLOWED, ShellFirewall.parseNetworking(pkg, "  com.miui.analytics:allow  "))
        assertEquals(Networking.UNKNOWN, ShellFirewall.parseNetworking(pkg, "com.other.app:deny"))
        assertEquals(Networking.UNKNOWN, ShellFirewall.parseNetworking(pkg, "Exception: NameNotFound"))
        assertEquals(true, ShellFirewall.parseChainEnabled("chain:enabled\n"))
        assertEquals(false, ShellFirewall.parseChainEnabled("chain:disabled"))
        assertNull(ShellFirewall.parseChainEnabled("Unknown command"))
        val disabled = "Disabled networking for com.miui.analytics, appId 10245\n"
        assertTrue(ShellFirewall.isSetConfirmed(pkg, false, disabled))
        assertTrue(ShellFirewall.isSetConfirmed(pkg, true, "Enabled networking for com.miui.analytics, appId 10245"))
        assertFalse(ShellFirewall.isSetConfirmed(pkg, true, "Disabled networking for com.miui.analytics, appId 10245"))
        assertFalse(ShellFirewall.isSetConfirmed(pkg, false, "Disabled networking for com.miui.analyticsx, appId 1"))
    }

    @Test
    fun `wire codes round-trip`() {
        Networking.entries.forEach { assertEquals(it, Networking.of(it.code)) }
        assertEquals(Networking.UNKNOWN, Networking.of(42))
        listOf(true, false, null).forEach { assertEquals(it, ShellFirewall.decodeFlag(ShellFirewall.encodeFlag(it))) }
    }

    @Test
    fun `switches decide deny, defaults apply when absent`() {
        val targets = RootlessPlan.targets(rules, master = true, isEnabled = defaults, facts = solo)
        rules.forEach { rule ->
            rule.packages.forEach { pkg ->
                assertEquals(rule.defaultOn, targets.single { it.packageName == pkg }.deny, rule.id)
            }
        }
    }

    @Test
    fun `master off allows every eligible target`() {
        val targets = RootlessPlan.targets(rules, master = false, isEnabled = { true }, facts = solo)
        assertTrue(targets.none { it.deny })
        val steps = RootlessPlan.steps(targets, current = { Networking.DENIED }, chainEnabled = true)
        assertFalse(steps.enableChain)
        assertEquals(RootlessPlan.TARGETS.map { Change(it, allowed = true) }.toSet(), steps.changes.toSet())
    }

    @Test
    fun `shared, system and missing packages are never touched`() {
        val shared = rules.first().packages.first()
        val system = rules.last().packages.first()
        val facts: (String) -> PackageFacts? = {
            when (it) {
                shared -> PackageFacts(uid = 10_300, packagesSharingUid = 2)
                system -> PackageFacts(uid = 1000, packagesSharingUid = 1)
                else -> null
            }
        }
        val targets = RootlessPlan.targets(rules, master = true, isEnabled = { true }, facts = facts)
        assertEquals(Eligibility.UNSUPPORTED, targets.single { it.packageName == shared }.eligibility)
        assertEquals(Eligibility.UNSUPPORTED, targets.single { it.packageName == system }.eligibility)
        assertTrue(targets.none { it.deny })
        val steps = RootlessPlan.steps(targets, current = { Networking.UNKNOWN }, chainEnabled = false)
        assertTrue(steps.isEmpty)
        val denied: (String) -> Networking = { Networking.DENIED }
        assertEquals(RuleState.UNSUPPORTED, RootlessPlan.ruleState(rules.first(), true, targets, denied, true))
        val missing = rules.first { r -> r.packages.none { it == shared || it == system } }
        assertEquals(RuleState.NOT_INSTALLED, RootlessPlan.ruleState(missing, true, targets, denied, true))
    }

    @Test
    fun `steps are idempotent and enable the chain only when cutting`() {
        val targets = RootlessPlan.targets(rules, master = true, isEnabled = { true }, facts = solo)
        val first = RootlessPlan.steps(targets, current = { Networking.ALLOWED }, chainEnabled = false)
        assertTrue(first.enableChain)
        assertTrue(first.changes.all { !it.allowed })
        assertEquals(RootlessPlan.TARGETS.size, first.changes.size)
        assertTrue(RootlessPlan.steps(targets, current = { Networking.DENIED }, chainEnabled = true).isEmpty)
        assertFalse(RootlessPlan.steps(targets, current = { Networking.DENIED }, chainEnabled = null).isEmpty)

        val none = RootlessPlan.targets(rules, master = true, isEnabled = { false }, facts = solo)
        val off = RootlessPlan.steps(none, current = { Networking.ALLOWED }, chainEnabled = false)
        assertTrue(off.isEmpty, "never enables (nor disables) the chain when nothing is cut")
    }

    @Test
    fun `unknown read-back is set explicitly`() {
        val targets = RootlessPlan.targets(rules, master = true, isEnabled = { false }, facts = solo)
        val steps = RootlessPlan.steps(targets, current = { Networking.UNKNOWN }, chainEnabled = true)
        assertEquals(RootlessPlan.TARGETS.size, steps.changes.size)
        assertTrue(steps.changes.all { it.allowed })
    }

    @Test
    fun `rule state follows switches and verified read-back`() {
        val rule = rules.first()
        val targets = RootlessPlan.targets(rules, master = true, isEnabled = { true }, facts = solo)
        assertEquals(RuleState.BLOCKED, RootlessPlan.ruleState(rule, true, targets, { Networking.DENIED }, true))
        assertEquals(RuleState.PENDING, RootlessPlan.ruleState(rule, true, targets, { Networking.DENIED }, false))
        assertEquals(RuleState.PENDING, RootlessPlan.ruleState(rule, true, targets, { Networking.DENIED }, null))
        assertEquals(RuleState.PENDING, RootlessPlan.ruleState(rule, true, targets, { Networking.UNKNOWN }, true))
        assertEquals(RuleState.OFF, RootlessPlan.ruleState(rule, false, targets, { Networking.DENIED }, true))
        assertFalse(RootlessPlan.isOn(master = false, switchOn = true))
        assertTrue(RootlessPlan.isOn(master = true, switchOn = true))
    }

    @Test
    fun `non-firewall rules are ignored`() {
        val other = Catalog.rules.first { it.kind != RuleKind.FIREWALL }
        val targets = RootlessPlan.targets(listOf(other), master = true, isEnabled = { true }, facts = solo)
        assertTrue(targets.isEmpty())
    }
}
