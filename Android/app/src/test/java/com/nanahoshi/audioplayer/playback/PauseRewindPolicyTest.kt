package com.nanahoshi.audioplayer.playback

import androidx.media3.common.Player
import org.junit.Assert.*
import org.junit.Test

class PauseRewindPolicyTest {
    private var now = 0L
    private val policy = PauseRewindPolicy { now }
    private var tuning = PlaybackTuning(pauseRewindEnabled = true)
    private fun edge(
        play: Boolean, ready: Boolean = true, trial: Boolean = false, duration: Long = 180_000,
        position: Long = 15_000, loop: AbLoopState = AbLoopState(),
    ) = policy.onPlayWhenReadyChanged(play, ready, trial, duration, position, tuning, loop)

    @Test fun defaultOffAndNonReadyOrShortPausesDoNotArm() {
        tuning = PlaybackTuning()
        edge(false)
        tuning = tuning.copy(pauseRewindEnabled = true)
        now += 5000
        assertNull(edge(true))
        edge(false, ready = false)
        now += 5000
        assertNull(edge(true))
        edge(false, duration = 179_999)
        now += 5000
        assertNull(edge(true))
    }

    @Test fun thresholdAndSingleConsumption() {
        edge(false)
        now += 4999
        assertNull(edge(true))
        now++
        assertNull(edge(true))
        edge(false)
        now += 5000
        assertEquals(10_000L, edge(true))
        assertNull(edge(true))
    }

    @Test fun secondsAreBoundedAndPositionNeverNegative() {
        for ((seconds, expected) in listOf(1 to 12_000L, 30 to 5000L)) {
            tuning = tuning.copy(pauseRewindSeconds = seconds)
            edge(false)
            now += 5000
            assertEquals(expected, edge(true))
        }
        edge(false)
        now += 5000
        assertEquals(0L, edge(true, position = 100))
    }

    @Test fun activeLoopOnlyClampsToA() {
        edge(false)
        now += 5000
        assertEquals(14_000L, edge(true, loop = AbLoopState("1", 14_000, 18_000)))
        edge(false)
        now += 5000
        assertEquals(10_000L, edge(true, loop = AbLoopState("1", 14_000)))
    }

    @Test fun trialAndNonReadyResumesConsumeWithoutSeeking() {
        edge(false, trial = true)
        now += 5000
        assertNull(edge(true))
        edge(false)
        now += 5000
        assertNull(edge(true, trial = true))
        edge(false)
        now += 5000
        assertNull(edge(true, ready = false))
        assertNull(edge(true))
    }

    @Test fun manualSeekTransitionEndAndDisableInvalidateAnchor() {
        val resets = listOf(
            { policy.onDiscontinuity(Player.DISCONTINUITY_REASON_SEEK) },
            { policy.onPlaybackStateChanged(Player.STATE_ENDED) },
            { policy.onMediaItemTransition() },
            { policy.onTuningChanged(PlaybackTuning()) },
            { policy.clear() },
        )
        for (reset in resets) {
            edge(false)
            reset()
            now += 5000
            assertNull(edge(true))
        }
    }

    @Test fun reasonOnlyFalseAfterSeekDoesNotRearm() {
        edge(true)
        edge(false)
        policy.onDiscontinuity(Player.DISCONTINUITY_REASON_SEEK)
        edge(false)
        now += 5000
        assertNull(edge(true))
    }
}
