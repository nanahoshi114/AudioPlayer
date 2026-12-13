package com.nanahoshi.audioplayer.playback

import androidx.media3.common.Player
import com.nanahoshi.audioplayer.data.db.QueueItemEntity
import com.nanahoshi.audioplayer.queuedTrack
import org.junit.Assert.*
import org.junit.Test

class QueueUndoAndTrialTest {
    private val rows = listOf(7L, 8L, 7L).mapIndexed { index, track ->
        queuedTrack(queueItemId = 11L + index, position = index, trackId = track)
    }
    private val items = rows.map { QueueItemEntity(id = it.queueItemId, trackId = it.trackId, position = it.position) }
    private val formal = SuspendedQueueSnapshot(13, 2, 12345, true, Player.REPEAT_MODE_ONE)

    @Test fun trialWinsColdRestoreAndProtectsSuspendedJaIdAcrossSecondTrial() {
        val owner = QueueOwnership()
        val generation = owner.queueGeneration
        assertTrue(owner.canRestore(generation))
        val cold = formal.copy(wasPlaying = false)
        owner.beginTrial(cold)
        val token = owner.trialOwnershipToken
        assertFalse(owner.canRestore(generation))
        assertFalse(owner.canRestore(owner.queueGeneration))
        owner.beginTrial(formal.copy(queueItemId = 90))
        assertNotEquals(token, owner.trialOwnershipToken)
        assertEquals(13L, owner.protectedId(-1))
        assertEquals(cold, owner.suspended!!.restored(rows))
        owner.advance()
        assertFalse(owner.canRestore(generation))
        assertTrue(owner.canRestore(owner.queueGeneration))
        assertEquals(99L, owner.protectedId(99))
    }

    @Test fun sleepOverridesExplicitAutoResumeAndDeletedSuspendedTrackNeverTransfersPosition() {
        val owner = QueueOwnership()
        owner.beginTrial(formal)
        owner.expireSleep()
        val restored = owner.suspended!!.restored(rows.dropLast(1), true)
        assertEquals(12L, restored.queueItemId)
        assertEquals(0L, restored.positionMs)
        assertFalse(restored.wasPlaying)
        assertEquals(Player.REPEAT_MODE_ONE, restored.repeatMode)
        assertEquals(-1L, formal.restored(emptyList()).queueItemId)
        assertFalse(formal.restored(emptyList()).wasPlaying)
    }

    @Test fun repeatOneSuppressedForOneOccurrenceNotSameTrack() {
        val owner = QueueOwnership()
        assertEquals(Player.REPEAT_MODE_OFF, owner.repeatFor(15, Player.REPEAT_MODE_ONE, singleNext = true))
        assertFalse(owner.leaveSingle(15))
        owner.beginTrial(formal)
        assertFalse(owner.leaveSingle(null))
        owner.advance()
        assertTrue(owner.leaveSingle(13))
        assertFalse(owner.leaveSingle(13))
        assertEquals(Player.REPEAT_MODE_ALL, owner.repeatFor(16, Player.REPEAT_MODE_ALL, singleNext = true))
    }

    @Test fun undoKeepsExactDuplicateOccurrenceAndChecksEveryForeignKey() {
        val owner = QueueOwnership()
        owner.remember(items, rows, formal)
        val undo = requireNotNull(owner.undo)
        assertEquals(listOf(11L, 12L, 13L), undo.previousItems.map { it.id })
        assertEquals(listOf(7L, 8L, 7L), undo.previousItems.map { it.trackId })
        assertEquals(13L, undo.previousQueueItemId)
        assertTrue(undo.valid(undo.replaceToken, setOf(7L, 8L)))
        assertFalse(undo.valid(undo.replaceToken, setOf(7L)))
        owner.remember(items, rows, formal)
        assertFalse(owner.undo!!.valid(undo.replaceToken, setOf(7L, 8L)))
        owner.invalidate()
        assertNull(owner.undo)
    }

    @Test fun singleItemRequiresManualEditAndEmptyNeverTriggersUndo() {
        val owner = QueueOwnership()
        owner.remember(items.take(1), rows.take(1), formal)
        assertNull(owner.undo)
        owner.modified = true
        owner.remember(items.take(1), rows.take(1), formal)
        assertNotNull(owner.undo)
        owner.modified = true
        owner.remember(emptyList(), emptyList(), formal)
        assertNull(owner.undo)
    }

    @Test fun trialIdsAndStaleWritesAreRejected() {
        assertTrue(isTrialMediaId("trial:abc"))
        assertFalse(isTrialMediaId(null))
        assertFalse(isTrialMediaId("13"))
        val owner = QueueOwnership()
        val snapshot = ProgressSnapshot(owner.queueGeneration, 13, "a", "w", 54321, 60000, SnapshotReason.PAUSE, 8)
        assertTrue(snapshot.accepted(owner.queueGeneration, 7))
        assertFalse(snapshot.accepted(owner.queueGeneration, 9))
        owner.advance()
        assertFalse(snapshot.accepted(owner.queueGeneration, 7))
    }
}
