package com.nanahoshi.audioplayer.playback

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class AbLoopCoordinatorTest {
    private class Output : AbLoopOutput {
        override var mediaId: String? = "7"
        override var positionMs = 0L
        override var durationMs = 3000L
        override var playing = false
        override var playWhenReady = true
        var plays = 0
        val seeks = mutableListOf<Long>()
        val itemSeeks = mutableListOf<Pair<Int, Long>>()
        val windowDurations = mutableMapOf<Int, Long>()
        override fun durationMsOf(index: Int) = windowDurations[index] ?: durationMs
        override fun seekToItem(index: Int, positionMs: Long) { itemSeeks += index to positionMs }
        override fun seekTo(positionMs: Long) { seeks += positionMs }
        override fun play() { plays++ }
    }

    private val out = Output()
    private val signals = AbLoopSignals()
    private var now = 0L
    private var short = 0
    private fun CoroutineScope.loop() = AbLoopCoordinator(this, out, signals, { now }) { short++ }

    @Test fun reverseMarksKeepFirstPointUntilValid() = runBlocking {
        val loop = loop()
        assertFalse(loop.setPointB(0))
        out.positionMs = 1200
        loop.markPoint()
        out.positionMs = 701
        loop.markPoint()
        assertEquals(1, short)
        assertEquals(AbLoopState("7", 1200), signals.state.value)
        out.positionMs = 700
        loop.markPoint()
        assertEquals(AbLoopState("7", 700, 1200), signals.state.value)
        assertTrue(out.seeks.isEmpty())
        loop.markPoint()
        assertFalse(signals.state.value.hasA)
    }

    @Test fun boundsEndedAndTransition() = runBlocking {
        val loop = loop()
        assertFalse(loop.setRange(-1, 900))
        assertFalse(loop.setRange(2501, 4000))
        assertTrue(loop.setRange(100, 4000))
        assertEquals(listOf(100L), out.seeks)
        loop.setPointA(2500)
        assertEquals(AbLoopState("7", 2500, 3000), signals.state.value)
        now += 200
        assertTrue(loop.handleEnded())
        assertEquals(2500L, out.seeks.last())
        out.playWhenReady = false
        now += 200
        assertTrue(loop.handleEnded())
        assertEquals(1, out.plays)
        loop.setPointA(4000)
        assertEquals(AbLoopState("7", 3000), signals.state.value)
        out.mediaId = "8"
        assertFalse(loop.setPointB(0))
        loop.transition("8")
        assertFalse(loop.handleEnded())
        assertEquals(AbLoopState(), signals.state.value)
    }

    @Test fun autoAdvanceRestoresOccurrenceAndSuppressesOnlyOneTransition() = runBlocking {
        val loop = loop()
        loop.setRange(100, 3000)
        assertFalse(loop.handleAutoTransition("7", -1, "8"))
        assertFalse(loop.handleAutoTransition("6", 2, "8"))
        out.mediaId = "8"
        assertTrue(loop.handleAutoTransition("7", 2, "8"))
        assertEquals(listOf(2 to 100L), out.itemSeeks)
        loop.transition("8")
        assertTrue(signals.state.value.isActive)
        loop.transition("9")
        assertFalse(signals.state.value.hasA)
        loop.setRange(100, 3000)
        assertTrue(loop.handleAutoTransition("8", 3, "9"))
        loop.transition("8")
        loop.transition("9")
        assertFalse(signals.state.value.hasA)
    }

    @Test fun repeatOneAutoTransitionLoopsToPointAWithCooldown() = runBlocking {
        val loop = loop()
        out.positionMs = 100
        loop.setRange(100, 3000)
        assertTrue(loop.handleAutoTransition("7", 2, "7"))
        assertEquals(listOf(100L), out.seeks)
        assertTrue(signals.state.value.isActive)
        now = 200
        assertTrue(loop.handleAutoTransition("7", 2, "7"))
        assertEquals(listOf(100L, 100L), out.seeks)
        now = 399
        assertFalse(loop.handleAutoTransition("7", 2, "7"))
        assertFalse(signals.state.value.hasA)

        out.positionMs = 100
        loop.setRange(100, 3000)
        assertTrue(loop.handleAutoTransition("7", 2, "7"))
        loop.transition("8")
        assertFalse(signals.state.value.hasA)
    }

    @Test fun shorterNextTrackUsesOutgoingDurationAndPreservesLoop() = runBlocking {
        val loop = loop()
        out.durationMs = 180_000L
        out.windowDurations[2] = 180_000L
        assertTrue(loop.setRange(120_000L, 180_000L))
        out.durationMs = 30_000L
        out.mediaId = "8"
        assertTrue(loop.handleAutoTransition("7", 2, "8"))
        assertEquals(listOf(120_000L, 2 to 120_000L).drop(1), out.itemSeeks)
        assertTrue(signals.state.value.isActive)

        // Fallback to capturedDurationMs when outgoing window duration is unavailable (-1L).
        loop.clear()
        out.itemSeeks.clear()
        out.mediaId = "7"
        out.durationMs = 180_000L
        out.windowDurations[2] = -1L
        assertTrue(loop.setRange(120_000L, 180_000L))
        out.durationMs = 30_000L
        out.mediaId = "8"
        assertTrue(loop.handleAutoTransition("7", 2, "8"))
        assertEquals(listOf(2 to 120_000L), out.itemSeeks)
        assertTrue(signals.state.value.isActive)
    }

    @Test fun rapidRepeatedEofStopsSeeking() = runBlocking {
        val loop = loop()
        loop.setRange(0, 3000)
        assertTrue(loop.handleEnded())
        now = 200
        assertTrue(loop.handleEnded())
        now = 399
        assertFalse(loop.handleEnded())
        assertEquals(listOf(0L, 0L), out.seeks)
        assertFalse(signals.state.value.hasA)
    }

    @Test fun shortenedDurationRejectsUnreachableStart() = runBlocking {
        val loop = loop()
        out.positionMs = 1000
        repeat(2) { step ->
            out.durationMs = 0
            loop.setRange(1000, 3000)
            out.durationMs = 1000
            if (step == 0) assertFalse(loop.handleEnded())
            else assertFalse(loop.handleAutoTransition("7", 2, "8"))
            assertFalse(signals.state.value.hasA)
        }
        assertTrue(out.itemSeeks.isEmpty() && out.seeks.isEmpty())
    }

    @Test fun explicitJumpsUseHalfOpenLoopBounds() = runBlocking {
        val loop = loop()
        loop.setPointA(100)
        loop.clearIfOutside(0)
        assertTrue(signals.state.value.hasA)
        loop.setPointB(900)
        loop.clearIfOutside(100)
        loop.clearIfOutside(899)
        assertTrue(signals.state.value.isActive)
        loop.clearIfOutside(900)
        assertFalse(signals.state.value.hasA)
        loop.setRange(100, 900)
        loop.clearIfOutside(99)
        assertFalse(signals.state.value.hasA)
    }

    @Test fun pollingRespectsCooldownPauseAndClear() = runBlocking {
        val loop = loop()
        try {
            loop.setRange(0, 500)
            out.positionMs = 500
            out.playing = true
            loop.onIsPlayingChanged(true)
            withTimeout(2000) { while (out.seeks.isEmpty()) delay(10) }
            now = 199
            delay(120)
            assertEquals(1, out.seeks.size)
            now = 200
            withTimeout(2000) { while (out.seeks.size < 2) delay(10) }
            loop.onIsPlayingChanged(false)
            now = 500
            delay(100)
            assertEquals(listOf(0L, 0L), out.seeks)
        } finally {
            loop.clear()
        }
    }

    @Test fun timerOnlyReportsValidStartsAndNaturalExpiry() = runBlocking {
        val output = object : SleepOutput {
            override var volume = 1f
            override var pauseAtEnd = false
            override val mediaId = "7"
            override val positionMs = 5L
            override val durationMs = 20L
            override val playing = false
            override fun pause() = Unit
        }
        var starts = 0
        var expires = 0
        var boundary = 5L
        val timer = SleepTimerCoordinator(this, output, SleepSignals(), QueueOwnership(), { now },
            { _, _, _ -> boundary }, onStarted = { starts++ }, onExpired = { expires++ })
        timer.minutes(0)
        timer.chapter()
        yield()
        assertEquals(0, starts)
        timer.minutes(10)
        timer.cancel()
        timer.track()
        timer.cancel()
        assertEquals(0, expires)
        boundary = 15
        timer.chapter()
        yield()
        timer.playbackChanged(ended = true)
        assertEquals(3, starts)
        assertEquals(1, expires)
    }
}
