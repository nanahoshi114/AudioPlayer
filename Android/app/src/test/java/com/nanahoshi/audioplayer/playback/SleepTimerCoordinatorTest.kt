package com.nanahoshi.audioplayer.playback

import androidx.media3.common.Player
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class SleepTimerCoordinatorTest {
    private class Output : SleepOutput {
        override var volume = .67f
        override var pauseAtEnd = false
        override var mediaId = "9"
        override var positionMs = 500L
        override var durationMs = 2_000L
        override var playing = true
        override fun pause() { playing = false }
    }

    private val out = Output()
    private val signals = SleepSignals()
    private val owner = QueueOwnership()
    private var now = 0L
    private fun CoroutineScope.timer() = SleepTimerCoordinator(this, out, signals, owner, { now }, { _, pos, _ -> pos + 100 })

    @Test fun exactVolumeOnReplacementPauseCancelAndExpiration() = runBlocking {
        val timer = timer()
        withTimeout(4000) {
            repeat(4) { step ->
                timer.minutes(20_000)
                yield()
                now += 10_000
                while (out.volume == .67f) delay(10)
                assertEquals(.335f, out.volume, .0001f)
                when (step) {
                    0 -> timer.track()
                    1 -> timer.playbackChanged()
                    2 -> timer.cancel()
                    else -> {
                        owner.beginTrial(SuspendedQueueSnapshot(2, 0, 50, true, 0))
                        now += 10_000
                        while (out.playing) delay(10)
                        assertTrue(owner.suspended!!.sleepExpired)
                        assertNotNull(signals.notice.value)
                    }
                }
                assertEquals(.67f, out.volume, 0f)
            }
        }
    }

    @Test fun occurrenceReplacementDisarmsAndChapterIsFrozen() = runBlocking {
        val timer = timer()
        timer.track()
        assertTrue(out.pauseAtEnd)
        timer.transition("10")
        assertFalse(out.pauseAtEnd)
        assertTrue(out.playing)
        timer.chapter()
        yield()
        assertEquals(SleepTimerState.EndOfChapter(9, 600), signals.state.value)
        out.positionMs = 620
        withTimeout(2000) { while (out.playing) delay(10) }
        assertFalse(out.pauseAtEnd)
        assertEquals(SleepTimerState.Off, signals.state.value)
        out.playing = true
        timer.track()
        timer.playbackChanged(ended = true)
        assertFalse(out.playing)
        assertFalse(out.pauseAtEnd)
    }

    @Test fun pendingChapterLookupCannotReplaceNextTimer() = runBlocking {
        val gate = CompletableDeferred<Long>()
        val timer = SleepTimerCoordinator(this, out, signals, owner, { now }, { _, _, _ ->
            withContext(NonCancellable) { gate.await() }
        })
        timer.chapter()
        yield()
        timer.track()
        gate.complete(900)
        yield()
        assertEquals(SleepTimerState.EndOfTrack("9"), signals.state.value)
        timer.cancel()
        assertFalse(out.pauseAtEnd)
    }

    @Test fun repeatAndSpeed() {
        assertEquals(Player.REPEAT_MODE_ONE, nextRepeatMode(Player.REPEAT_MODE_OFF))
        assertEquals(Player.REPEAT_MODE_ALL, nextRepeatMode(Player.REPEAT_MODE_ONE))
        assertEquals(Player.REPEAT_MODE_OFF, nextRepeatMode(Player.REPEAT_MODE_ALL))
        assertEquals(.75f, clampPlaybackSpeed(.5f), 0f)
        assertEquals(2f, clampPlaybackSpeed(3f), 0f)
        assertEquals(1f, clampPlaybackSpeed(Float.NaN), 0f)
    }

    @Test fun failedChapterProbeAndNaturalTrialEndPreserveFadingMinutes() = runBlocking {
        val timer = SleepTimerCoordinator(this, out, signals, owner, { now }, { _, _, _ -> null })
        timer.minutes(20_000)
        yield()
        now = 10_000
        withTimeout(2000) { while (out.volume == .67f) delay(10) }
        timer.chapter()
        yield()
        assertEquals(SleepTimerState.Minutes(20_000), signals.state.value)
        out.mediaId = "trial:fixture"
        owner.beginTrial(SuspendedQueueSnapshot(2, 0, 50, true, 0))
        timer.transition(out.mediaId)
        timer.playbackChanged(ended = true)
        assertEquals(SleepTimerState.Minutes(20_000), signals.state.value)
        assertEquals(.335f, out.volume, .0001f)
        out.mediaId = "2"
        timer.transition(out.mediaId)
        now = 20_000
        withTimeout(2000) { while (out.playing) delay(10) }
        assertEquals(.67f, out.volume, 0f)
        assertEquals(SleepTimerState.Off, signals.state.value)
    }

    @Test fun onlineChapterBoundaryTriggersAndUnavailableReportsFeedback() = runBlocking {
        var unavailableCount = 0
        var resolvedBoundary: Long? = null
        val timer = SleepTimerCoordinator(
            this,
            out,
            signals,
            owner,
            { now },
            chapterEnd = { _, pos, dur -> resolvedBoundary ?: dur.takeIf { it > pos } },
            onChapterUnavailable = { unavailableCount++ },
        )
        out.positionMs = 500L
        out.durationMs = 0L
        resolvedBoundary = null
        timer.chapter()
        yield()
        assertEquals(1, unavailableCount)
        assertEquals(SleepTimerState.Off, signals.state.value)

        // 在线/未拆分 JA 章节：解析到下一章节边界后可触发播完本章结束定时。
        out.playing = true
        out.durationMs = 1_500L
        resolvedBoundary = 900L
        timer.chapter()
        yield()
        assertEquals(1, unavailableCount)
        assertEquals(SleepTimerState.EndOfChapter(9, 900L), signals.state.value)
        assertTrue(out.pauseAtEnd)
        out.positionMs = 920L
        withTimeout(2000) { while (out.playing) delay(10) }
        assertFalse(out.pauseAtEnd)
        assertEquals(SleepTimerState.Off, signals.state.value)
    }
}
