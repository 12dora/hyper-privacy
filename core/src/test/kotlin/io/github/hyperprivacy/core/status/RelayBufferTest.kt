package io.github.hyperprivacy.core.status

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class RelayBufferTest {
    @Test
    fun `add preserves most recent repeatedExitAt for same versionCode`() {
        val buffer = RelayBuffer()
        buffer.add(StatusBatch(meta = listOf(ProcessMeta(PKG, 7, 10, repeatedExitAt = 500))))
        // Regular heartbeat without an exit alert must not clobber the buffered alert.
        buffer.add(StatusBatch(meta = listOf(ProcessMeta(PKG, 7, 20))))
        // An older alert timestamp must not regress repeatedExitAt.
        buffer.add(StatusBatch(meta = listOf(ProcessMeta(PKG, 7, 30, repeatedExitAt = 400))))
        assertEquals(
            listOf(ProcessMeta(PKG, 7, 30, repeatedExitAt = 500)),
            buffer.take(Int.MAX_VALUE).meta,
        )

        // A newer alert timestamp for the same versionCode advances repeatedExitAt.
        buffer.add(StatusBatch(meta = listOf(ProcessMeta(PKG, 7, 30, repeatedExitAt = 500))))
        buffer.add(StatusBatch(meta = listOf(ProcessMeta(PKG, 7, 40, repeatedExitAt = 600))))
        assertEquals(
            listOf(ProcessMeta(PKG, 7, 40, repeatedExitAt = 600)),
            buffer.take(Int.MAX_VALUE).meta,
        )
    }

    @Test
    fun `add drops previous repeatedExitAt when versionCode changes`() {
        val buffer = RelayBuffer()
        buffer.add(StatusBatch(meta = listOf(ProcessMeta(PKG, 7, 10, repeatedExitAt = 500))))
        buffer.add(StatusBatch(meta = listOf(ProcessMeta(PKG, 8, 20))))
        assertEquals(
            listOf(ProcessMeta(PKG, 8, 20, repeatedExitAt = 0)),
            buffer.take(Int.MAX_VALUE).meta,
        )

        buffer.add(StatusBatch(meta = listOf(ProcessMeta(PKG, 8, 20, repeatedExitAt = 700))))
        buffer.add(StatusBatch(meta = listOf(ProcessMeta(PKG, 9, 30, repeatedExitAt = 100))))
        assertEquals(
            listOf(ProcessMeta(PKG, 9, 30, repeatedExitAt = 100)),
            buffer.take(Int.MAX_VALUE).meta,
        )
    }

    @Test
    fun `restore preserves repeatedExitAt for same versionCode and respects version change`() {
        val buffer = RelayBuffer()
        buffer.add(StatusBatch(meta = listOf(ProcessMeta(PKG, 7, 10, repeatedExitAt = 500))))
        val taken = buffer.take(Int.MAX_VALUE)

        // Regular meta arrived while the failed delivery was in flight.
        buffer.add(StatusBatch(meta = listOf(ProcessMeta(PKG, 7, 20))))
        buffer.restore(taken)
        assertEquals(
            listOf(ProcessMeta(PKG, 7, 20, repeatedExitAt = 500)),
            buffer.take(Int.MAX_VALUE).meta,
        )

        // Newer row arrived with an even fresher alert: keep the newer alert.
        buffer.add(StatusBatch(meta = listOf(ProcessMeta(PKG, 7, 25, repeatedExitAt = 650))))
        buffer.restore(taken)
        assertEquals(
            listOf(ProcessMeta(PKG, 7, 25, repeatedExitAt = 650)),
            buffer.take(Int.MAX_VALUE).meta,
        )

        // App updated to a new versionCode while delivery was in flight: keep only newer version metadata.
        buffer.add(StatusBatch(meta = listOf(ProcessMeta(PKG, 8, 30))))
        buffer.restore(taken)
        assertEquals(
            listOf(ProcessMeta(PKG, 8, 30, repeatedExitAt = 0)),
            buffer.take(Int.MAX_VALUE).meta,
        )
    }

    @Test
    fun `meta merge preserves insertion order and capacity cap`() {
        val buffer = RelayBuffer(maxMeta = 2)
        buffer.add(
            StatusBatch(
                meta = listOf(
                    ProcessMeta(PKG, 7, 10, repeatedExitAt = 500),
                    ProcessMeta(OTHER_PKG, 1, 15),
                    ProcessMeta(DROPPED_PKG, 1, 20, repeatedExitAt = 900),
                ),
            ),
        )
        // Existing key still updates at cap and keeps its original insertion position.
        buffer.add(StatusBatch(meta = listOf(ProcessMeta(PKG, 7, 25))))
        assertEquals(
            listOf(
                ProcessMeta(PKG, 7, 25, repeatedExitAt = 500),
                ProcessMeta(OTHER_PKG, 1, 15),
            ),
            buffer.take(Int.MAX_VALUE).meta,
        )
    }

    private companion object {
        const val PKG = "com.example.shop"
        const val OTHER_PKG = "com.example.other"
        const val DROPPED_PKG = "com.example.dropped"
    }
}
