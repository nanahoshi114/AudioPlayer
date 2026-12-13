package com.nanahoshi.audioplayer.playback

import com.nanahoshi.audioplayer.data.db.PlaybackStateEntity
import org.junit.Assert.assertEquals
import org.junit.Test

class PlayerClientPhase0Test {
    @Test
    fun selectingPlayingOccurrenceDoesNothing() {
        assertEquals(
            QueueClickAction.KEEP_PLAYING,
            queueClickAction(targetIndex = 2, currentIndex = 2, restartIfCurrent = false, isPlaying = true),
        )
    }

    @Test
    fun selectingPausedOccurrenceResumesWithoutSeeking() {
        assertEquals(
            QueueClickAction.RESUME,
            queueClickAction(targetIndex = 2, currentIndex = 2, restartIfCurrent = false, isPlaying = false),
        )
    }

    @Test
    fun explicitRestartSeeksEvenOnCurrentOccurrence() {
        for (playing in listOf(true, false)) {
            assertEquals(
                QueueClickAction.PLAY_FROM_START,
                queueClickAction(targetIndex = 2, currentIndex = 2, restartIfCurrent = true, isPlaying = playing),
            )
        }
    }

    @Test
    fun anotherOccurrenceStartsAtZeroEvenForTheSameTrack() {
        for (playing in listOf(true, false)) {
            assertEquals(
                QueueClickAction.PLAY_FROM_START,
                queueClickAction(targetIndex = 3, currentIndex = 2, restartIfCurrent = false, isPlaying = playing),
            )
        }
    }

    private val saved = PlaybackStateEntity(queueItemId = 42L, positionMs = 12_345L)

    @Test
    fun fallbackRestoresOnlyTheSavedOccurrence() {
        assertEquals(12_345L, resolveFallbackStartPositionMs(42L, false, saved))
        assertEquals(0L, resolveFallbackStartPositionMs(43L, false, saved))
    }

    @Test
    fun fallbackExplicitRestartIgnoresSavedPosition() {
        assertEquals(0L, resolveFallbackStartPositionMs(42L, true, saved))
    }

    @Test
    fun fallbackWithoutValidProgressStartsAtZero() {
        assertEquals(0L, resolveFallbackStartPositionMs(42L, false, null))
        assertEquals(0L, resolveFallbackStartPositionMs(42L, false, saved.copy(positionMs = -1L)))
        assertEquals(0L, resolveFallbackStartPositionMs(42L, false, saved.copy(positionMs = 0L)))
    }

    @Test
    fun restoreRacePreservesProgressWhicheverSideAcquiresTheQueueLockFirst() {
        // Click wins: the controller is empty and the queue has been reordered.
        val reordered = listOf(43L, 42L)
        val index = reordered.indexOf(saved.queueItemId)
        assertEquals(saved.positionMs, resolveFallbackStartPositionMs(reordered[index], false, saved))

        // Service wins: the controller already holds the restored occurrence.
        assertEquals(
            QueueClickAction.RESUME,
            queueClickAction(targetIndex = index, currentIndex = index, restartIfCurrent = false, isPlaying = false),
        )
    }
}
