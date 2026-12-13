package com.nanahoshi.audioplayer.playback

import androidx.media3.common.Player
import com.nanahoshi.audioplayer.data.db.QueueItemEntity
import com.nanahoshi.audioplayer.data.db.QueuedTrack

sealed interface PlaybackIntent {
    data class ReplaceContext(
        val items: List<QueuePlayable>,
        val startIndex: Int = 0,
        val startFromZero: Boolean = false,
        val explicitPositionMs: Long? = null,
        val contextLabel: String? = null,
    ) : PlaybackIntent

    data class PlaySingleNext(
        val item: QueuePlayable, val startFromZero: Boolean = false, val contextLabel: String? = null,
    ) : PlaybackIntent

    data class InsertNext(val items: List<QueuePlayable>) : PlaybackIntent
    data class AppendToQueue(val items: List<QueuePlayable>) : PlaybackIntent
    data class StartTrial(val item: QueuePlayable, val sourceWorkKey: String?, val title: String) : PlaybackIntent
    data class PlayAtPosition(val target: QueuePlayable, val positionMs: Long) : PlaybackIntent
}

data class TrialSessionState(val title: String, val sourceWorkKey: String?, val suspendedTitle: String?)
data class QueueUndoEvent(val token: Long, val replacedCount: Int)

internal data class SuspendedQueueSnapshot(
    val queueItemId: Long,
    val index: Int,
    val positionMs: Long,
    val wasPlaying: Boolean,
    val repeatMode: Int,
    val sleepExpired: Boolean = false,
) {
    fun restored(rows: List<QueuedTrack>, autoResume: Boolean? = null): SuspendedQueueSnapshot {
        val match = rows.indexOfFirst { it.queueItemId == queueItemId }
        val at = if (match >= 0) match else index.coerceIn(0, rows.lastIndex.coerceAtLeast(0))
        return copy(
            queueItemId = rows.getOrNull(at)?.queueItemId ?: -1,
            index = at,
            positionMs = if (match >= 0) positionMs else 0,
            wasPlaying = rows.isNotEmpty() && !sleepExpired && (autoResume ?: wasPlaying),
        )
    }
}

internal data class QueueUndoSnapshot(
    val replaceToken: Long,
    val previousItems: List<QueueItemEntity>,
    val rows: List<QueuedTrack>,
    val selection: SuspendedQueueSnapshot,
    val manuallyModified: Boolean,
    val suppressedRepeatId: Long? = null,
    val preSuppressionRepeatMode: Int = selection.repeatMode,
) {
    val previousQueueItemId get() = selection.queueItemId
    val trackIds = previousItems.mapNotNull { it.trackId }.toSet()
    fun valid(token: Long, surviving: Set<Long>) = token == replaceToken && surviving.containsAll(trackIds)
}

internal class QueueOwnership {
    var queueGeneration = 0L
        private set
    var trialOwnershipToken: Long? = null
        private set
    var trialSelectionRevision: Long? = null
        private set
    var suspended: SuspendedQueueSnapshot? = null
        private set
    var suppressedRepeatId: Long? = null
        private set
    var modified = false
    var undo: QueueUndoSnapshot? = null
        private set
    private var replaceToken = 0L

    fun canRestore(generation: Long) = generation == queueGeneration && trialOwnershipToken == null
    fun protectedId(current: Long) = suspended?.queueItemId ?: current

    fun beginTrial(formal: SuspendedQueueSnapshot, selectionRevision: Long = 0L) {
        if (suspended == null) suspended = formal
        trialOwnershipToken = ++queueGeneration
        trialSelectionRevision = selectionRevision
    }

    fun revalidateSuspended(rows: List<QueuedTrack>) {
        suspended = suspended?.restored(rows)
    }

    fun expireSleep() {
        suspended = suspended?.copy(wasPlaying = false, sleepExpired = true)
    }

    fun advance(exitTrial: Boolean = true) {
        queueGeneration++
        if (exitTrial) {
            trialOwnershipToken = null
            trialSelectionRevision = null
            suspended = null
        }
    }

    fun naturalTrialExit(): Pair<Long, Long>? =
        trialOwnershipToken?.let { token -> trialSelectionRevision?.let { rev -> token to rev } }

    fun remember(items: List<QueueItemEntity>, rows: List<QueuedTrack>, selection: SuspendedQueueSnapshot) {
        undo = if (items.isNotEmpty() && (items.size > 1 || modified)) {
            QueueUndoSnapshot(++replaceToken, items, rows, selection, modified, suppressedRepeatId,
                if (suppressedRepeatId != null) Player.REPEAT_MODE_ONE else selection.repeatMode)
        } else null
        modified = false
    }

    fun restoreUndo(snapshot: QueueUndoSnapshot) {
        invalidate()
        modified = snapshot.manuallyModified
        suppressedRepeatId = snapshot.suppressedRepeatId?.takeIf {
            it == snapshot.previousQueueItemId && snapshot.preSuppressionRepeatMode == Player.REPEAT_MODE_ONE
        }
    }

    fun invalidate() { undo = null }

    fun repeatFor(id: Long, previous: Int, singleNext: Boolean): Int {
        if (singleNext && previous == Player.REPEAT_MODE_ONE) suppressedRepeatId = id
        else if (id != suppressedRepeatId) suppressedRepeatId = null
        return if (id == suppressedRepeatId) Player.REPEAT_MODE_OFF else previous
    }

    fun clearRepeatSuppression() { suppressedRepeatId = null }

    fun leaveSingle(id: Long?): Boolean {
        val inserted = suppressedRepeatId ?: return false
        if (trialOwnershipToken != null || id == inserted) return false
        suppressedRepeatId = null
        return true
    }
}
