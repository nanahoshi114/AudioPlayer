package com.nanahoshi.audioplayer.ui.components

import com.nanahoshi.audioplayer.playback.SubtitleOffsetKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections

class SubtitleOffsetWriterTest {
    @Test fun rejectedPersistenceRollsBackOptimisticOffsetWithoutReportingError() = runBlocking {
        val key = SubtitleOffsetKey("bili:BV1:cid:2", "BILIBILI:auto", automatic = true)
        var errors = 0
        val attempted = CompletableDeferred<Unit>()
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val writer = subtitleOffsetWriter(
            scope,
            persist = { _, _ ->
                attempted.complete(Unit)
                false
            },
            onError = { errors += 1 },
        )
        try {
            assertEquals(300L, writer.step(key, 100L, 200L))
            withTimeout(3_000) { attempted.await() }
            withTimeout(3_000) { while (key in writer.pendingOffsets.value) delay(5) }
            assertEquals(0, errors)
            assertEquals(100L, writer.displayedOffset(key, 100L))
        } finally {
            scope.cancel()
        }
    }

    @Test fun sharedReaderPickerResetAndRebindingDuringDebounce() = runBlocking {
        val original = SubtitleOffsetKey("local:1", "caption", 7, 2, 3)
        val writes = mutableListOf<Pair<SubtitleOffsetKey, Long?>>()
        val writer = subtitleOffsetWriter(this, persist = { key, offset -> writes.add(key to offset) })
        writer.step(original, 500, 200)
        delay(10)
        assertEquals(0L, writer.reset(original.copy(), 500))
        assertEquals(0L, writer.displayedOffset(original, 500))
        withTimeout(2000) { while (writes.isEmpty()) delay(10) }
        assertEquals(listOf(original to null), writes)
        writer.step(original, 0, 100)
        var current = original.copy(bindingVersion = 4)
        writer.step(current, 0, -100)
        current = current.copy(contentKey = "asmr:1")
        writer.step(current, 0, 300)
        withTimeout(2000) { while (writes.size < 2) delay(10) }
        delay(200)
        assertEquals(listOf(original to null, current to 300L), writes)
    }

    @Test fun sourceKeysDebounceIndependentlyAndRollBackOnlyFailedKey() = runBlocking {
        val writes = mutableListOf<Pair<String, Long?>>()
        val writer = KeyedSubtitleOffsetWriter<String>(this, debounceMs = 20, persist = { key, value ->
            if (key == "bad") error("fixture")
            writes += key to value
        })
        writer.step("manual", 0, 100)
        writer.step("manual", 0, 500)
        writer.step("bad", 10, 100)
        writer.step("ai", 0, -100)
        withTimeout(3000) { while (writes.size < 2 || "bad" in writer.pendingOffsets.value) delay(5) }
        assertEquals(setOf("manual" to 600L, "ai" to -100L), writes.toSet())
        assertEquals(10L, writer.displayedOffset("bad", 10))
    }

    private val trackId = 7L

    @Test
    fun rapidBurstsAccumulateAndPersistOnlyTheLatestValue(): Unit = runBlocking {
        val writes = mutableListOf<Long?>()
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val writer = KeyedSubtitleOffsetWriter<Long>(scope, persist = { _, offset -> writes += offset })
        try {
            assertEquals(-500L, writer.step(trackId, 0L, -500L))
            assertEquals(-1000L, writer.step(trackId, 0L, -500L))
            assertEquals(-500L, writer.step(trackId, 0L, 500L))
            assertEquals(-1000L, writer.step(trackId, 0L, -500L))
            assertEquals(-1000L, writer.pendingOffsets.value[trackId])

            withTimeout(5_000) {
                while (writes.lastOrNull() != -1000L) delay(5)
            }
            assertEquals(-1000L, writes.last())

            // Room 回流尚未追上时保持乐观值。
            assertEquals(-1000L, writer.displayedOffset(trackId, 0L))
            assertEquals(-1000L, writer.pendingOffsets.value[trackId])

            // 已落盘值追上后清除覆盖，不会一直停在旧乐观值。
            withTimeout(5_000) {
                while (writer.pendingOffsets.value[trackId] != null) {
                    writer.sync(trackId, -1000L)
                    delay(5)
                }
            }
            assertEquals(-1000L, writer.displayedOffset(trackId, -1000L))
            assertNull(writer.pendingOffsets.value[trackId])

            // 归零按既有约定落盘为 null。
            assertEquals(0L, writer.reset(trackId, -1000L))
            withTimeout(5_000) {
                while (writes.lastOrNull() != null) delay(5)
            }
            assertNull(writes.last())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun slowPersistenceKeepsMonotonicOptimismAndWritesTheLatestValueLast(): Unit = runBlocking {
        val firstWrite = CompletableDeferred<Unit>()
        val writes = Collections.synchronizedList(mutableListOf<Long?>())
        val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val writer = KeyedSubtitleOffsetWriter<Long>(scope, persist = { _, offset ->
            writes += offset
            if (writes.size == 1) firstWrite.await()
        })
        try {
            writer.step(trackId, 0L, -500L)
            withTimeout(5_000) { while (writes.size < 1) delay(5) }
            assertEquals(listOf<Long?>(-500L), writes)

            writer.step(trackId, 0L, -500L)
            writer.step(trackId, 0L, 500L)
            writer.step(trackId, 0L, -500L)
            assertEquals(-1000L, writer.pendingOffsets.value[trackId])

            firstWrite.complete(Unit)
            withTimeout(5_000) { while (writes.size < 2) delay(5) }
            assertEquals(listOf<Long?>(-500L, -1000L), writes)
            assertEquals(-1000L, writer.pendingOffsets.value[trackId])
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun persistenceFailureRollsBackAndKeepsLaterClicksWorking(): Unit = runBlocking {
        var fail = true
        val errors = Collections.synchronizedList(mutableListOf<Throwable>())
        val writes = Collections.synchronizedList(mutableListOf<Long?>())
        val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val writer = KeyedSubtitleOffsetWriter<Long>(
            scope,
            persist = { _, offset ->
                if (fail) throw IllegalStateException("fixture failure")
                writes += offset
            },
            onError = { errors += it },
        )
        try {
            writer.step(trackId, 0L, -500L)
            withTimeout(5_000) { while (errors.isEmpty()) delay(5) }
            assertTrue(errors.single() is IllegalStateException)
            assertNull(writer.pendingOffsets.value[trackId])

            fail = false
            assertEquals(500L, writer.step(trackId, 0L, 500L))
            withTimeout(5_000) { while (writes.isEmpty()) delay(5) }
            assertEquals(listOf<Long?>(500L), writes)
            assertEquals(500L, writer.pendingOffsets.value[trackId])
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun writesSurviveCancellationOfTheSheetScope(): Unit = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val writes = Collections.synchronizedList(mutableListOf<Long?>())
        val writerScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val sheetScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val writer = KeyedSubtitleOffsetWriter<Long>(writerScope, persist = { _, offset ->
            started.complete(Unit)
            release.await()
            writes += offset
        })
        try {
            writer.step(trackId, 0L, -500L)
            withTimeout(5_000) { started.await() }
            sheetScope.cancel()
            release.complete(Unit)
            withTimeout(5_000) { while (writes.isEmpty()) delay(5) }
            assertEquals(listOf<Long?>(-500L), writes)
        } finally {
            sheetScope.cancel()
            writerScope.cancel()
        }
    }

    @Test
    fun externalBindingResetDropsTheStaleOverlay(): Unit = runBlocking {
        val releaseWrite = CompletableDeferred<Unit>()
        val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val writer = KeyedSubtitleOffsetWriter<Long>(scope, persist = { _, _ -> releaseWrite.await() })
        try {
            writer.step(trackId, -500L, -500L)
            assertEquals(-1000L, writer.displayedOffset(trackId, -500L))
            // 同一曲目换绑到归零的字幕：已落盘值变化且不是本次写入结果。
            assertEquals(0L, writer.displayedOffset(trackId, 0L))
            assertNull(writer.pendingOffsets.value[trackId])
            releaseWrite.complete(Unit)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun clearCancelsInFlightWriteAndAllowsFreshEditsAfterRebind(): Unit = runBlocking {
        val started = CompletableDeferred<Unit>()
        val writes = Collections.synchronizedList(mutableListOf<Long?>())
        val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val writer = KeyedSubtitleOffsetWriter<Long>(scope, persist = { _, offset ->
            if (started.complete(Unit)) {
                delay(5_000)
            }
            writes += offset
        })
        try {
            writer.step(trackId, 0L, 500L)
            withTimeout(5_000) { started.await() }
            writer.clear(trackId)
            assertNull(writer.pendingOffsets.value[trackId])

            writer.step(trackId, 0L, -500L)
            withTimeout(5_000) { while (writes.isEmpty()) delay(5) }
            assertEquals(listOf<Long?>(-500L), writes)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun earlyRoomEmissionDuringInFlightPersistKeepsNewerPendingValue(): Unit = runBlocking {
        val firstPersistStarted = CompletableDeferred<Unit>()
        val allowFirstReturn = CompletableDeferred<Unit>()
        val writes = Collections.synchronizedList(mutableListOf<Long?>())
        val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val writer = KeyedSubtitleOffsetWriter<Long>(scope, persist = { _, offset ->
            writes += offset
            if (writes.size == 1) {
                firstPersistStarted.complete(Unit)
                allowFirstReturn.await()
            }
        })
        try {
            assertEquals(500L, writer.step(trackId, 0L, 500L))
            withTimeout(5_000) { firstPersistStarted.await() }

            // 第一次写入尚在途，用户继续加 500ms，同时 Room 先回流了 +500ms。
            assertEquals(1000L, writer.step(trackId, 0L, 500L))
            assertEquals(1000L, writer.displayedOffset(trackId, 500L))
            assertEquals(1000L, writer.pendingOffsets.value[trackId])

            allowFirstReturn.complete(Unit)
            withTimeout(5_000) { while (writes.size < 2) delay(5) }
            assertEquals(listOf<Long?>(500L, 1000L), writes)
            assertEquals(1000L, writer.displayedOffset(trackId, 500L))
            writer.sync(trackId, 1000L)
            assertNull(writer.pendingOffsets.value[trackId])
        } finally {
            scope.cancel()
        }
    }
}