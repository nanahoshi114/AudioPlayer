package com.nanahoshi.audioplayer.playback

import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackPhaseReducerTest {
    private val failure = PlaybackPhase.Error("failed", retryable = true, hasOfflineFallback = false)

    @Test fun recoveryPrecedesErrorAndEmptyQueuePrecedesEnded() {
        assertEquals(PlaybackPhase.Idle, reducePlaybackPhase(false, Player.STATE_ENDED, true, false, error = failure))
        assertEquals(PlaybackPhase.Recovering,
            reducePlaybackPhase(true, Player.STATE_IDLE, true, false, recovering = true, error = failure))
        assertEquals(failure, reducePlaybackPhase(true, Player.STATE_IDLE, true, false, error = failure))
        assertEquals(PlaybackToggle.RETRY, playbackToggle(failure, true))
    }

    @Test fun loadingToggleCancelsIntentBeforeReady() {
        for (ready in listOf(false, true)) {
            val phase = reducePlaybackPhase(true, Player.STATE_BUFFERING, true, false, ready)
            assertEquals(if (ready) PlaybackPhase.Buffering else PlaybackPhase.Preparing, phase)
            assertEquals(PlaybackToggle.PAUSE, playbackToggle(phase, true))
            val paused = reducePlaybackPhase(true, Player.STATE_BUFFERING, false, false, ready)
            assertEquals(PlaybackPhase.Paused, paused)
            assertEquals(PlaybackToggle.PLAY, playbackToggle(paused, false))
        }
    }

    @Test fun suppressionAndEndedAreNotPauses() {
        assertEquals(PlaybackPhase.Suppressed, reducePlaybackPhase(true, Player.STATE_READY, true, false, suppressed = true))
        assertEquals(PlaybackPhase.Playing, reducePlaybackPhase(true, Player.STATE_READY, true, true))
        for (intent in listOf(true, false)) {
            val phase = reducePlaybackPhase(true, Player.STATE_ENDED, intent, false)
            assertEquals(PlaybackPhase.Ended, phase)
            assertEquals(PlaybackToggle.REPLAY, playbackToggle(phase, intent))
        }
    }
}
