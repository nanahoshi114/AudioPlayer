package com.nanahoshi.audioplayer.playback

import androidx.media3.common.Player
import com.nanahoshi.audioplayer.data.db.QueueItemEntity
import com.nanahoshi.audioplayer.data.reconcileReorderedIds
import com.nanahoshi.audioplayer.queuedTrack
import org.junit.Assert.*
import org.junit.Test

class QueueMutationCoordinatorTest {
    private val rows = listOf(queuedTrack(22), queuedTrack(11))
    private val saved = SuspendedQueueSnapshot(11, 0, 98000, true, Player.REPEAT_MODE_ONE)
    private val item = QueuePlayable.Saved(rows.first().toTrack())

    @Test fun unavailableAssetProbesNeverOwnNaturalTrialExit() = kotlinx.coroutines.runBlocking {
        val revisions = IntentRevisions()
        val owner = QueueOwnership()
        owner.beginTrial(saved, revisions.reserve())
        val token = requireNotNull(owner.trialOwnershipToken)
        // Both BookmarkRepository and SystemCollectionRepository use this admission path.
        var notices = 0
        val dispatch: (PlaybackIntent, Long) -> Unit = { _, _ -> fail("unavailable") }
        assertFalse(revisions.selectAsset({}, { null }, dispatch))
        assertFalse(revisions.selectAsset({ notices++ }, { null }, dispatch))
        assertEquals(1, notices)
        val cancelled = runCatching {
            revisions.selectAsset({}, { throw kotlinx.coroutines.CancellationException() }, dispatch)
        }.exceptionOrNull()
        assertTrue(cancelled is kotlinx.coroutines.CancellationException)
        val pending = revisions.current()
        val exit = QueueEdit.Exit(null, token, automatic = true)
        assertTrue(revisions.accepts(revisions.submit(exit)))
        assertEquals(token, owner.trialOwnershipToken)
        assertTrue(revisions.accepts(pending))
        assertEquals(saved, owner.suspended)
    }

    @Test fun passiveEditUsesLiveOccurrencePositionAndPausedIntentAfterRoomSuspends() {
        val pre = listOf(queuedTrack(11), queuedTrack(22))
        val live = saved.copy(queueItemId = 22, index = 1, positionMs = 531, wasPlaying = false)
        assertEquals(live.copy(index = 0), reconcilePassiveSelection(saved, live, pre, rows))
        val paused = saved.copy(positionMs = 1200, wasPlaying = false)
        assertEquals(paused.copy(index = 1), reconcilePassiveSelection(saved, paused, pre, rows))
    }

    @Test fun removingLiveTrackDuringTransitionAdvancesToSuccessorAtZero() {
        val a = queuedTrack(1)
        val b = queuedTrack(2)
        val c = queuedTrack(3)
        val x = queuedTrack(4)
        val y = queuedTrack(5)
        val committedA = SuspendedQueueSnapshot(1, 0, 42000, true, Player.REPEAT_MODE_ALL)
        val liveB = SuspendedQueueSnapshot(2, 1, 120, true, Player.REPEAT_MODE_ALL)

        assertEquals(
            SuspendedQueueSnapshot(3, 1, 0L, true, Player.REPEAT_MODE_ALL),
            reconcilePassiveSelection(committedA, liveB, listOf(a, b, c), listOf(a, c)),
        )
        assertEquals(
            SuspendedQueueSnapshot(1, 0, 0L, true, Player.REPEAT_MODE_ALL),
            reconcilePassiveSelection(committedA, liveB, listOf(a, b), listOf(a)),
        )
        val liveBOfFour = SuspendedQueueSnapshot(2, 2, 300, false, Player.REPEAT_MODE_OFF)
        assertEquals(
            SuspendedQueueSnapshot(3, 0, 0L, false, Player.REPEAT_MODE_OFF),
            reconcilePassiveSelection(committedA, liveBOfFour, listOf(x, y, b, c), listOf(c)),
        )
        assertEquals(
            SuspendedQueueSnapshot(-1L, 0, 0L, false, Player.REPEAT_MODE_ALL),
            reconcilePassiveSelection(committedA, liveB, listOf(a, b), emptyList()),
        )
    }

    @Test fun reservedSelectionRevisionIsSupersededByNewerSubmitButNotPassiveEdits() {
        val revisions = IntentRevisions()
        val slow = revisions.reserve()
        val append = revisions.submit(QueueEdit.Intent(PlaybackIntent.AppendToQueue(listOf(item))))
        val remove = revisions.submit(QueueEdit.Remove(11))
        assertTrue(revisions.accepts(slow))
        assertTrue(revisions.accepts(append))
        assertTrue(revisions.accepts(remove))

        val fast = revisions.submit(QueueEdit.Intent(PlaybackIntent.PlaySingleNext(item)))
        assertFalse(revisions.accepts(slow))
        assertTrue(revisions.accepts(fast))
        assertEquals(slow, revisions.submit(QueueEdit.Intent(PlaybackIntent.ReplaceContext(listOf(item))), slow))
        assertFalse(revisions.accepts(slow))
        assertTrue(revisions.accepts(fast))
    }

    @Test fun naturalTrialExitPreservesNewerReservedSelectionWhileManualExitSupersedesIt() {
        val revisions = IntentRevisions()
        val owner = QueueOwnership()
        val trialRev = requireNotNull(revisions.submit(QueueEdit.Intent(PlaybackIntent.StartTrial(item, null, "trial"))))
        owner.beginTrial(saved, trialRev)
        val (token, expectedRev) = requireNotNull(owner.naturalTrialExit())
        assertEquals(trialRev, expectedRev)

        val autoWhileCurrent = revisions.submit(QueueEdit.Exit(null, token, automatic = true), expectedRev)
        assertTrue(revisions.accepts(autoWhileCurrent))

        val newerFormal = revisions.reserve()
        val autoAfterNewer = revisions.submit(QueueEdit.Exit(null, token, automatic = true), expectedRev)
        assertFalse(revisions.accepts(autoAfterNewer))
        assertTrue(revisions.accepts(newerFormal))

        val manualExit = revisions.submit(QueueEdit.Exit(null, token, automatic = false))
        assertTrue(revisions.accepts(manualExit))
        assertFalse(revisions.accepts(newerFormal))

        owner.advance()
        assertNull(owner.naturalTrialExit())
        assertNull(owner.trialSelectionRevision)
    }

    @Test fun selectionRevisionsSupersedeSlowProbesButNotOrderedEdits() {
        val revisions = IntentRevisions()
        val replace = revisions.submit(QueueEdit.Intent(PlaybackIntent.ReplaceContext(listOf(item))))
        val append = revisions.submit(QueueEdit.Intent(PlaybackIntent.AppendToQueue(listOf(item))))
        assertTrue(revisions.accepts(replace))
        val trial = revisions.submit(QueueEdit.Intent(PlaybackIntent.StartTrial(item, null, "trial")))
        val next = revisions.submit(QueueEdit.Intent(PlaybackIntent.InsertNext(listOf(item))))
        val exact = revisions.submit(QueueEdit.Intent(PlaybackIntent.PlayAtPosition(item, 800)))
        assertFalse(revisions.accepts(replace))
        assertFalse(revisions.accepts(trial))
        assertTrue(revisions.accepts(append))
        assertTrue(revisions.accepts(next))
        assertTrue(revisions.accepts(exact))
    }

    @Test fun trialRejectsFormalMutationsButAllowsExplicitHandoff() {
        listOf(QueueEdit.Move(1, 0), QueueEdit.Remove(11), QueueEdit.Delete(listOf(1), emptyList(), emptyList()),
            QueueEdit.Intent(PlaybackIntent.ReplaceContext(emptyList())),
            QueueEdit.Intent(PlaybackIntent.AppendToQueue(listOf(item))),
            QueueEdit.Intent(PlaybackIntent.InsertNext(listOf(item))), QueueEdit.Undo(1)
        ).forEach { assertFalse(it.allowedDuringTrial()) }
        assertTrue(QueueEdit.Intent(PlaybackIntent.PlaySingleNext(item)).allowedDuringTrial())
        assertTrue(QueueEdit.Intent(PlaybackIntent.ReplaceContext(listOf(item))).allowedDuringTrial())
        assertTrue(QueueEdit.Exit(false, 1).allowedDuringTrial())
    }

    @Test fun undoKeepsRepeatSuppressedUntilInsertedOccurrenceActuallyEnds() {
        val owner = QueueOwnership()
        owner.repeatFor(11, Player.REPEAT_MODE_ONE, true)
        owner.remember(rows.mapIndexed { i, r -> QueueItemEntity(id = r.queueItemId, position = i) }, rows, saved)
        val snapshot = checkNotNull(owner.undo)
        owner.repeatFor(99, Player.REPEAT_MODE_ONE, false)
        owner.restoreUndo(snapshot)
        assertEquals(11L, owner.suppressedRepeatId)
        assertEquals(Player.REPEAT_MODE_OFF, owner.repeatFor(11, snapshot.preSuppressionRepeatMode, false))
        assertFalse(owner.leaveSingle(11))
        assertTrue(owner.leaveSingle(22))
        assertFalse(owner.leaveSingle(22))
    }

    @Test fun reconcileReorderedIdsFiltersDeletedAndAppendsConcurrentAdditions() {
        assertEquals(emptyList<Long>(), reconcileReorderedIds(emptyList(), listOf(1L, 2L)))
        assertEquals(listOf(3L, 1L, 2L), reconcileReorderedIds(listOf(1L, 2L, 3L), listOf(3L, 1L, 2L)))
        assertEquals(
            listOf(3L, 1L, 4L, 5L),
            reconcileReorderedIds(listOf(1L, 3L, 4L, 5L), listOf(3L, 2L, 3L, 1L, 99L)),
        )
    }

    @Test fun computeMoveStepsUsesSingleMoveAndConvergesForAnyPermutation() {
        assertEquals(emptyList<Pair<Int, Int>>(), computeMoveSteps(listOf(1L, 2L, 3L), listOf(1L, 2L, 3L)))
        assertEquals(listOf(0 to 2), computeMoveSteps(listOf(1L, 2L, 3L, 4L), listOf(2L, 3L, 1L, 4L)))
        assertEquals(listOf(3 to 1), computeMoveSteps(listOf(1L, 2L, 3L, 4L), listOf(1L, 4L, 2L, 3L)))

        val start = listOf(10L, 20L, 30L, 40L, 50L)
        val target = listOf(50L, 20L, 40L, 10L, 30L)
        val working = start.toMutableList()
        computeMoveSteps(start, target).forEach { (from, to) ->
            working.add(to, working.removeAt(from))
        }
        assertEquals(target, working)
    }

    @Test fun queueEditReorderIsPassiveRejectedDuringTrialAndPreservesReservedSelection() {
        val reorder = QueueEdit.Reorder(listOf(22L, 11L))
        assertTrue(reorder.passive)
        assertFalse(reorder.allowedDuringTrial())
        val revisions = IntentRevisions()
        val reserved = revisions.reserve()
        assertTrue(revisions.accepts(revisions.submit(reorder)))
        assertTrue(revisions.accepts(reserved))
    }
}
