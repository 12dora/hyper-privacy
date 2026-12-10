package io.github.hyperprivacy.core

import io.github.hyperprivacy.core.rootless.Networking
import io.github.hyperprivacy.core.rootless.RootlessPlan
import io.github.hyperprivacy.core.rootless.RootlessPlan.Change
import io.github.hyperprivacy.core.rootless.RootlessPlan.Eligibility
import io.github.hyperprivacy.core.rootless.RootlessPlan.PackageFacts
import io.github.hyperprivacy.core.rootless.RootlessPlan.RuleState
import io.github.hyperprivacy.core.rootless.ShellFirewall
import io.github.hyperprivacy.core.rootless.ShellPackages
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

    private fun firewall(id: String, vararg packages: String): Rule =
        rules.first().copy(id = id, packages = packages.toSet())

    private fun facts(vararg entries: Pair<String, PackageFacts>): (String) -> PackageFacts? {
        val map = entries.toMap()
        return { map[it] }
    }

    @Test
    fun `a package targeted by an on and an off rule stays cut`() {
        val on = firewall("a.on", "com.example.shared")
        val off = firewall("a.off", "com.example.shared")
        listOf(listOf(on, off), listOf(off, on)).forEach { pair ->
            val targets = RootlessPlan.targets(pair, master = true, isEnabled = { it === on }, facts = solo)
            assertEquals(1, targets.size)
            assertTrue(targets.single().deny)
        }
    }

    @Test
    fun `mixed steps cut, restore and skip in one run`() {
        val cutNow = firewall("r.cut", "com.example.cut")
        val restore = firewall("r.restore", "com.example.restore")
        val keptCut = firewall("r.kept", "com.example.kept")
        val keptOpen = firewall("r.open", "com.example.open")
        val on = setOf(cutNow, keptCut)
        val targets = RootlessPlan.targets(
            listOf(cutNow, restore, keptCut, keptOpen),
            master = true,
            isEnabled = { it in on },
            facts = solo,
        )
        val current = mapOf(
            "com.example.cut" to Networking.ALLOWED,
            "com.example.restore" to Networking.DENIED,
            "com.example.kept" to Networking.DENIED,
            "com.example.open" to Networking.ALLOWED,
        )
        val steps = RootlessPlan.steps(targets, { current.getValue(it) }, chainEnabled = true)
        assertFalse(steps.enableChain)
        assertEquals(
            setOf(Change("com.example.cut", allowed = false), Change("com.example.restore", allowed = true)),
            steps.changes.toSet(),
        )
    }

    @Test
    fun `rule state branches`() {
        val rule = firewall("s.one", "com.example.one")
        val eligible = RootlessPlan.targets(listOf(rule), master = true, isEnabled = { true }, facts = solo)
        assertEquals(RuleState.PENDING, RootlessPlan.ruleState(rule, true, eligible, { Networking.ALLOWED }, true))

        val missing = RootlessPlan.targets(listOf(rule), master = true, isEnabled = { true }, facts = { null })
        assertEquals(RuleState.NOT_INSTALLED, RootlessPlan.ruleState(rule, false, missing, { Networking.DENIED }, true))

        val sharedFacts = facts("com.example.one" to PackageFacts(10_400, packagesSharingUid = 3))
        val shared = RootlessPlan.targets(listOf(rule), master = true, isEnabled = { true }, facts = sharedFacts)
        assertEquals(RuleState.UNSUPPORTED, RootlessPlan.ruleState(rule, false, shared, { Networking.DENIED }, true))
    }

    @Test
    fun `multi-package rules aggregate their targets`() {
        val rule = firewall("m.rule", "com.example.a", "com.example.b")
        fun state(facts: (String) -> PackageFacts?, current: (String) -> Networking): RuleState {
            val targets = RootlessPlan.targets(listOf(rule), master = true, isEnabled = { true }, facts = facts)
            return RootlessPlan.ruleState(rule, true, targets, current, true)
        }
        val app = PackageFacts(10_500, packagesSharingUid = 1)
        val sharedUid = PackageFacts(10_501, packagesSharingUid = 2)
        val denied: (String) -> Networking = { Networking.DENIED }
        assertEquals(RuleState.UNSUPPORTED, state(facts("com.example.b" to sharedUid), denied))
        assertEquals(RuleState.BLOCKED, state(facts("com.example.a" to app), denied))
        val both = facts("com.example.a" to app, "com.example.b" to app.copy(uid = 10_502))
        val half: (String) -> Networking = { if (it == "com.example.a") Networking.DENIED else Networking.ALLOWED }
        assertEquals(RuleState.PENDING, state(both, half))
        assertEquals(RuleState.BLOCKED, state(both, denied))
    }

    @Test
    fun `uid policy applies across users`() {
        val rule = firewall("u.rule", "com.example.user")
        fun eligibility(uid: Int, sharing: Int): Eligibility {
            val facts = facts("com.example.user" to PackageFacts(uid, sharing))
            return RootlessPlan.targets(listOf(rule), master = true, isEnabled = { true }, facts = facts)
                .single().eligibility
        }
        assertEquals(Eligibility.ELIGIBLE, eligibility(110_245, 1))
        assertEquals(Eligibility.UNSUPPORTED, eligibility(101_000, 1))
        assertEquals(Eligibility.UNSUPPORTED, eligibility(10_245, 0))
    }

    @Test
    fun `noisy, CRLF and empty outputs`() {
        val pkg = "com.miui.analytics"
        val noisy = "WARNING: linker: something\nchain:disabled? no\ncom.miui.analytics:deny\nextra"
        assertEquals(Networking.DENIED, ShellFirewall.parseNetworking(pkg, noisy))
        assertEquals(Networking.ALLOWED, ShellFirewall.parseNetworking(pkg, "com.miui.analytics:allow\r\n"))
        assertEquals(Networking.UNKNOWN, ShellFirewall.parseNetworking(pkg, ""))
        assertEquals(Networking.UNKNOWN, ShellFirewall.parseNetworking(pkg, "xcom.miui.analytics:deny"))
        assertEquals(true, ShellFirewall.parseChainEnabled("noise\r\nchain:enabled\r\n"))
        assertNull(ShellFirewall.parseChainEnabled(""))
        assertNull(ShellFirewall.parseChainEnabled("chain:enabledness"))
        val enabled = "noise\r\nEnabled networking for com.miui.analytics, appId 1\r\n"
        assertTrue(ShellFirewall.isSetConfirmed(pkg, true, enabled))
        assertFalse(ShellFirewall.isSetConfirmed(pkg, true, ""))
    }

    @Test
    fun `package name boundaries`() {
        val max = "a." + "b".repeat(253)
        assertEquals(255, max.length)
        assertTrue(ShellFirewall.isValidPackageName(max))
        assertFalse(ShellFirewall.isValidPackageName(max + "c"))
        assertFalse(ShellFirewall.isValidPackageName("com.1a"))
        assertTrue(ShellFirewall.isValidPackageName("com.a1_b"))
    }

    @Test
    fun `packages on a uid are counted from shell output`() {
        assertEquals(
            listOf("/system/bin/cmd", "package", "list", "packages", "--uid", "10106"),
            ShellPackages.packagesForUidArgv(10_106),
        )
        assertEquals(1, ShellPackages.parsePackageCount("package:com.mobiletools.systemhelper uid:10106\n"))
        assertEquals(2, ShellPackages.parsePackageCount("package:a.b uid:10200\r\npackage:c.d uid:10200\r\n"))
        assertEquals(0, ShellPackages.parsePackageCount(""))
        assertEquals(1, ShellPackages.parsePackageCount("WARNING: noise\n  package:a.b uid:10200\nError: x"))
        assertTrue(ShellPackages.isAppUid(10_000))
        assertTrue(ShellPackages.isAppUid(1_019_999))
        listOf(-1, 0, 1000, 2000, 9_999, 20_000, 101_000).forEach { assertFalse(ShellPackages.isAppUid(it), "$it") }
        assertThrows<IllegalArgumentException> { ShellPackages.packagesForUidArgv(1000) }
    }
}
