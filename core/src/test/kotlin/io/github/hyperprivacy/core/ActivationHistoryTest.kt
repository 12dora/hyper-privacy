package io.github.hyperprivacy.core

import io.github.hyperprivacy.core.health.ActivationHistory
import io.github.hyperprivacy.core.rule.Baseline
import io.github.hyperprivacy.core.rule.DeviceBuild
import io.github.hyperprivacy.core.status.HookState
import io.github.hyperprivacy.core.status.HookState.ACTIVE
import io.github.hyperprivacy.core.status.HookState.MISSED
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ActivationHistoryTest {
    private val never = ActivationHistory.NEVER
    private val seen = ActivationHistory(firstActiveAt = 10, lastActiveVersion = 100)
    private val running = ActivationHistory(firstActiveAt = 10, lastActiveVersion = 100, lastActiveVersionSince = 20)

    private data class Step(
        val name: String,
        val before: ActivationHistory,
        val state: HookState,
        val version: Long?,
        val expected: ActivationHistory,
    )

    @Test
    fun `record table`() {
        val steps = listOf(
            Step("first activation stamps time and version", never, ACTIVE, 100, ActivationHistory(50, 100, 50)),
            Step("first activation, version unknown", never, ACTIVE, null, ActivationHistory(50, null, null)),
            Step("missed while never active stays never", never, MISSED, 100, never),
            Step("missed after activation keeps history", seen, MISSED, 200, seen),
            Step("active after update moves version and time", seen, ACTIVE, 200, ActivationHistory(10, 200, 50)),
            Step("active again keeps the first time", seen, ACTIVE, 100, seen),
            Step("unknown version keeps the last known", seen, ACTIVE, null, seen),
            Step("same version keeps since when it runs", running, ACTIVE, 100, running),
            Step("unknown version keeps since when the last known runs", running, ACTIVE, null, running),
            Step("missed keeps since when the version runs", running, MISSED, 200, running),
            Step("update restarts since when the version runs", running, ACTIVE, 200, ActivationHistory(10, 200, 50)),
            Step(
                "first known version after unknown ones",
                ActivationHistory(10),
                ACTIVE,
                100,
                ActivationHistory(10, 100, 50),
            ),
        )
        val failures = steps.mapNotNull { step ->
            val actual = step.before.record(step.state, at = 50, versionCode = step.version)
            "${step.name}: expected ${step.expected}, got $actual".takeIf { actual != step.expected }
        }
        assertEquals(emptyList(), failures)
    }

    @Test
    fun `legacy rows`() {
        assertEquals(ActivationHistory(7), ActivationHistory.fromLegacy(ACTIVE, activeSince = 7, reportedAt = 9))
        assertEquals(ActivationHistory(9), ActivationHistory.fromLegacy(ACTIVE, activeSince = null, reportedAt = 9))
        assertEquals(never, ActivationHistory.fromLegacy(MISSED, activeSince = null, reportedAt = 9))
        assertFalse(never.everActive)
        assertTrue(seen.everActive)
    }

    @Test
    fun `baseline applies only on the surveyed device and build`() {
        val rom = Baseline.device.incremental
        val cases = listOf(
            DeviceBuild(model = "X", device = "nezha", incremental = rom) to true,
            DeviceBuild(model = "NEZHA", device = "other", incremental = rom) to true,
            DeviceBuild(model = "X", device = "nezha", incremental = "OS4.0.6.0.XPACNXM") to false,
            DeviceBuild(model = "X", device = "aurora", incremental = rom) to false,
            DeviceBuild(model = "", device = "", incremental = "") to false,
        )
        assertEquals(cases.map { it.second }, cases.map { Baseline.isSurveyed(it.first) })
    }
}
