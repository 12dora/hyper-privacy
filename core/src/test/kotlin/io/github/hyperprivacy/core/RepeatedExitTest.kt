package io.github.hyperprivacy.core

import io.github.hyperprivacy.core.status.ExitReason
import io.github.hyperprivacy.core.status.MetaCodec
import io.github.hyperprivacy.core.status.ProcessExitRecord
import io.github.hyperprivacy.core.status.ProcessMeta
import io.github.hyperprivacy.core.status.RelayBuffer
import io.github.hyperprivacy.core.status.RelayPayload
import io.github.hyperprivacy.core.status.RepeatedExitDetector
import io.github.hyperprivacy.core.status.StatusBatch
import io.github.hyperprivacy.core.status.StatusRelay
import io.github.hyperprivacy.core.status.clampedTo
import org.junit.jupiter.api.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RepeatedExitTest {
    private fun exit(
        pid: Int,
        timestamp: Long,
        reason: ExitReason = ExitReason.CRASH,
        foreground: Boolean = true,
        processName: String = PKG,
    ) = ProcessExitRecord(processName, pid, reason, foreground, timestamp)

    private fun detect(
        exits: List<ProcessExitRecord>,
        now: Long = NOW,
        bootAt: Long = BOOT_AT,
        lastUpdateAt: Long = UPDATE_AT,
    ) = RepeatedExitDetector.detect(PKG, exits, now, bootAt, lastUpdateAt)

    @Test
    fun `detects 3 consecutive distinct foreground crashes, native crashes or sigkill`() {
        val mixed = listOf(
            exit(pid = 103, timestamp = NOW - 1_000L, reason = ExitReason.SIGKILL),
            exit(pid = 102, timestamp = NOW - 10_000L, reason = ExitReason.CRASH_NATIVE),
            exit(pid = 101, timestamp = NOW - 20_000L, reason = ExitReason.CRASH),
        )
        assertEquals(NOW - 1_000L, detect(mixed))
        assertEquals(NOW - 1_000L, detect(mixed.reversed()), "order-independent")
        assertNull(detect(mixed.drop(1)), "fewer than 3 exits do not match")
    }

    @Test
    fun `requires 3 distinct exits and deduplicates repeated pids`() {
        val duplicateOnlyTwo = listOf(
            exit(pid = 201, timestamp = NOW - 1_000L),
            exit(pid = 201, timestamp = NOW - 2_000L),
            exit(pid = 200, timestamp = NOW - 3_000L),
        )
        assertNull(detect(duplicateOnlyTwo))

        val duplicateWithThird = listOf(
            exit(pid = 203, timestamp = NOW - 1_000L),
            exit(pid = 203, timestamp = NOW - 1_000L),
            exit(pid = 202, timestamp = NOW - 2_000L),
            exit(pid = 201, timestamp = NOW - 3_000L),
        )
        assertEquals(NOW - 1_000L, detect(duplicateWithThird))
    }

    @Test
    fun `ignores other processes completely`() {
        val interleaved = listOf(
            exit(pid = 303, timestamp = NOW - 1_000L),
            exit(pid = 901, timestamp = NOW - 2_000L, reason = ExitReason.NORMAL, processName = "$PKG:remote"),
            exit(pid = 302, timestamp = NOW - 3_000L),
            exit(pid = 902, timestamp = NOW - 4_000L, reason = ExitReason.LOW_MEMORY, processName = "$PKG:push"),
            exit(pid = 301, timestamp = NOW - 5_000L),
        )
        assertEquals(NOW - 1_000L, detect(interleaved))

        val onlySubprocess = listOf(
            exit(pid = 911, timestamp = NOW - 1_000L, processName = "$PKG:webview"),
            exit(pid = 912, timestamp = NOW - 2_000L, processName = "$PKG:webview"),
            exit(pid = 913, timestamp = NOW - 3_000L, processName = "$PKG:webview"),
        )
        assertNull(detect(onlySubprocess))
    }

    @Test
    fun `resets on normal exits`() {
        val resetAfter = listOf(
            exit(pid = 404, timestamp = NOW - 500L, reason = ExitReason.NORMAL),
            exit(pid = 403, timestamp = NOW - 1_000L),
            exit(pid = 402, timestamp = NOW - 2_000L),
            exit(pid = 401, timestamp = NOW - 3_000L),
        )
        assertNull(detect(resetAfter))

        val resetBetween = listOf(
            exit(pid = 404, timestamp = NOW - 1_000L),
            exit(pid = 403, timestamp = NOW - 2_000L, reason = ExitReason.NORMAL),
            exit(pid = 402, timestamp = NOW - 3_000L),
            exit(pid = 401, timestamp = NOW - 4_000L),
        )
        assertNull(detect(resetBetween))

        val threeAfterNormal = listOf(
            exit(pid = 404, timestamp = NOW - 1_000L),
            exit(pid = 403, timestamp = NOW - 2_000L),
            exit(pid = 402, timestamp = NOW - 3_000L),
            exit(pid = 401, timestamp = NOW - 4_000L, reason = ExitReason.NORMAL),
        )
        assertEquals(NOW - 1_000L, detect(threeAfterNormal))
    }

    @Test
    fun `rejects background, user, low-memory and other exits`() {
        val background = listOf(
            exit(pid = 503, timestamp = NOW - 1_000L, foreground = false),
            exit(pid = 502, timestamp = NOW - 2_000L),
            exit(pid = 501, timestamp = NOW - 3_000L),
        )
        assertNull(detect(background))

        val user = listOf(
            exit(pid = 513, timestamp = NOW - 1_000L),
            exit(pid = 512, timestamp = NOW - 2_000L, reason = ExitReason.USER),
            exit(pid = 511, timestamp = NOW - 3_000L),
            exit(pid = 510, timestamp = NOW - 4_000L),
        )
        assertNull(detect(user))

        val lowMemory = listOf(
            exit(pid = 523, timestamp = NOW - 1_000L),
            exit(pid = 522, timestamp = NOW - 2_000L, reason = ExitReason.LOW_MEMORY),
            exit(pid = 521, timestamp = NOW - 3_000L),
            exit(pid = 520, timestamp = NOW - 4_000L),
        )
        assertNull(detect(lowMemory))

        val other = listOf(
            exit(pid = 533, timestamp = NOW - 1_000L, reason = ExitReason.OTHER),
            exit(pid = 532, timestamp = NOW - 2_000L),
            exit(pid = 531, timestamp = NOW - 3_000L),
        )
        assertNull(detect(other))
    }

    @Test
    fun `rejects stale, future, pre-boot and pre-update exits`() {
        val windowStart = NOW - RepeatedExitDetector.WINDOW_MS
        val exactBoundary = listOf(
            exit(pid = 603, timestamp = NOW - 1_000L),
            exit(pid = 602, timestamp = NOW - 2_000L),
            exit(pid = 601, timestamp = windowStart),
        )
        assertEquals(NOW - 1_000L, detect(exactBoundary))

        val stale = listOf(
            exit(pid = 603, timestamp = NOW - 1_000L),
            exit(pid = 602, timestamp = NOW - 2_000L),
            exit(pid = 601, timestamp = windowStart - 1L),
        )
        assertNull(detect(stale))

        val future = listOf(
            exit(pid = 613, timestamp = NOW + 1L),
            exit(pid = 612, timestamp = NOW - 1_000L),
            exit(pid = 611, timestamp = NOW - 2_000L),
        )
        assertNull(detect(future))

        val preBoot = listOf(
            exit(pid = 623, timestamp = NOW - 1_000L),
            exit(pid = 622, timestamp = NOW - 2_000L),
            exit(pid = 621, timestamp = NOW - 5_000L),
        )
        assertNull(detect(preBoot, bootAt = NOW - 4_000L))
        assertEquals(NOW - 1_000L, detect(preBoot, bootAt = NOW - 5_000L))

        val preUpdate = listOf(
            exit(pid = 633, timestamp = NOW - 1_000L),
            exit(pid = 632, timestamp = NOW - 2_000L),
            exit(pid = 631, timestamp = NOW - 5_000L),
        )
        assertNull(detect(preUpdate, lastUpdateAt = NOW - 4_000L))
        assertEquals(NOW - 1_000L, detect(preUpdate, lastUpdateAt = NOW - 5_000L))
    }

    @Test
    fun `meta codec preserves normal wire byte for byte and supports optional 4th alert column`() {
        val normal = ProcessMeta(PKG, 7L, 1_000L)
        assertEquals("$PKG\t7\t1000", MetaCodec.encode(listOf(normal)))
        assertEquals(listOf(normal), MetaCodec.decode("$PKG\t7\t1000"))

        val alert = ProcessMeta(PKG, 7L, 1_000L, repeatedExitAt = 2_000L)
        assertEquals("$PKG\t7\t1000\t2000", MetaCodec.encode(listOf(alert)))
        assertEquals(listOf(normal, alert), MetaCodec.decode(MetaCodec.encode(listOf(normal, alert))))

        val bad = listOf(
            "$PKG\t7\t1000\t0",
            "$PKG\t7\t1000\t-5",
            "$PKG\t7\t1000\tx",
            "$PKG\t7\t1000\t",
            "$PKG\t7\t1000\t2000\textra",
        ).joinToString("\n")
        assertEquals(emptyList(), MetaCodec.decode(bad))
    }

    @Test
    fun `relay payload preserves normal meta wire and round-trips alert column`() {
        val normalBatch = StatusBatch(meta = listOf(ProcessMeta(PKG, 7L, 1_000L)))
        assertContentEquals("m\t$PKG\t7\t1000".toByteArray(Charsets.UTF_8), RelayPayload.encode(normalBatch))
        assertEquals(normalBatch, RelayPayload.decode(RelayPayload.encode(normalBatch)))

        val alertBatch = StatusBatch(meta = listOf(ProcessMeta(PKG, 7L, 1_000L, repeatedExitAt = 2_000L)))
        val encoded = RelayPayload.encode(alertBatch)
        assertContentEquals("m\t$PKG\t7\t1000\t2000".toByteArray(Charsets.UTF_8), encoded)
        assertEquals(alertBatch, RelayPayload.decode(encoded))

        val malformed = "m\t$PKG\t7\t1000\t0\nm\t$PKG\t7\t1000\t-1\nm\t$PKG\t7\t1000\t2000\textra\n"
        assertEquals(StatusBatch(), RelayPayload.decode(malformed.toByteArray(Charsets.UTF_8)))
    }

    @Test
    fun `discards future repeated exit timestamps, clamps process start and preserves alerts in relay buffer`() {
        val untrusted = ProcessMeta(PKG, 7L, Long.MAX_VALUE, repeatedExitAt = Long.MAX_VALUE)
        assertEquals(ProcessMeta(PKG, 7L, NOW, repeatedExitAt = 0L), untrusted.clampedTo(NOW))
        val justFuture = ProcessMeta(PKG, 7L, 10L, repeatedExitAt = NOW + 1L)
        assertEquals(ProcessMeta(PKG, 7L, 10L, repeatedExitAt = 0L), justFuture.clampedTo(NOW))
        assertEquals(ProcessMeta(PKG, 7L, 10L, repeatedExitAt = NOW), ProcessMeta(PKG, 7L, 10L, NOW).clampedTo(NOW))
        assertEquals(ProcessMeta(PKG, 7L, 10L, repeatedExitAt = 0L), ProcessMeta(PKG, 7L, 10L, -5L).clampedTo(NOW))
        val validAlert = ProcessMeta(PKG, 7L, Long.MAX_VALUE, repeatedExitAt = NOW - 1_000L)
        assertEquals(ProcessMeta(PKG, 7L, NOW, repeatedExitAt = NOW - 1_000L), validAlert.clampedTo(NOW))

        val accepted = StatusRelay.accept(
            batch = StatusBatch(meta = listOf(untrusted)),
            ownedByCaller = { it == PKG },
            isKnownSink = { false },
            now = NOW,
        )
        assertEquals(ProcessMeta(PKG, 7L, NOW, repeatedExitAt = 0L), accepted.meta.single())

        val buffer = RelayBuffer()
        val alert = ProcessMeta(PKG, 7L, 1_000L, repeatedExitAt = 900L)
        buffer.add(StatusBatch(meta = listOf(alert)))
        buffer.add(StatusBatch(meta = listOf(ProcessMeta(PKG, 7L, 1_000L))))
        val taken = buffer.take(Int.MAX_VALUE)
        assertEquals(alert, taken.meta.single(), "normal flush must not erase buffered alert")

        buffer.add(StatusBatch(meta = listOf(ProcessMeta(PKG, 7L, 1_000L))))
        buffer.restore(taken)
        assertEquals(alert, buffer.take(Int.MAX_VALUE).meta.single(), "restore must keep alert for same version")
    }

    private companion object {
        const val PKG = "com.example.shop"
        const val NOW = 1_700_000_600_000L
        const val BOOT_AT = 1_700_000_000_000L
        const val UPDATE_AT = 1_699_999_000_000L
    }
}
