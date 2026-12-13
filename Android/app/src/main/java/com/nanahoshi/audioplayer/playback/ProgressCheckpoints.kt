package com.nanahoshi.audioplayer.playback

import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.room.withTransaction
import com.nanahoshi.audioplayer.data.ContentIdentity
import com.nanahoshi.audioplayer.data.ListeningEvent
import com.nanahoshi.audioplayer.data.ListeningProgressRepository
import com.nanahoshi.audioplayer.data.PrivacyPreferences
import com.nanahoshi.audioplayer.data.db.AppDatabase
import com.nanahoshi.audioplayer.data.db.ListeningProgressEntity
import com.nanahoshi.audioplayer.data.db.PlaybackStateEntity
import com.nanahoshi.audioplayer.data.db.QueuedTrack
import com.nanahoshi.audioplayer.data.db.RecentPlaybackEntity
import com.nanahoshi.audioplayer.data.db.WorkListeningPrefEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class SnapshotReason { MUTATION, HEARTBEAT, PAUSE, SEEK, SELECTED, TRANSITION, AUTO, ENDED, RESUMED, DESTROY }

data class ProgressSnapshot(
    val queueGeneration: Long,
    val queueItemId: Long,
    val contentKey: String,
    val workKey: String,
    val positionMs: Long,
    val durationMs: Long,
    val reason: SnapshotReason,
    val sequence: Long,
) {
    internal fun accepted(generation: Long, lastSequence: Long) =
        queueGeneration == generation && sequence > lastSequence && queueItemId > 0
}

/** All captures happen on main. Writes outlive the service but serialize with queue commits. */
internal class ProgressCheckpoints(
    private val scope: CoroutineScope,
    private val db: AppDatabase,
    private val progress: ListeningProgressRepository,
    private val privacy: PrivacyPreferences,
    private val ownership: QueueOwnership,
    private val queueMutex: Mutex,
) {
    private var rows = emptyMap<Long, QueuedTrack>()
    private var sequence = 0L
    private var lastWritten = 0L
    private data class Pending(
        val snapshot: ProgressSnapshot, val row: QueuedTrack,
        val save: Boolean, val recent: Boolean,
    )
    // Main-thread journal. A Room commit may suspend while Media3 reports A -> B or a pause.
    private val pending = linkedMapOf<Long, Pending>()
    val hasPending get() = pending.isNotEmpty()
    private var recentId: Long? = null
    private var activeId: Long? = null
    private var lastDuration = 0L
    private var lastSeek: Pair<Long, Long>? = null

    fun bind(queue: List<QueuedTrack>, selected: Long, restoring: Boolean, start: Boolean) {
        rows = queue.associateBy { it.queueItemId }
        if (restoring || start || selected != activeId) {
            recentId = selected.takeIf { restoring }
            activeId = null
            lastSeek = null
            lastDuration = 0
        }
    }

    fun refresh(queue: List<QueuedTrack>) {
        if (queue.map { it.queueItemId } == rows.keys.toList()) rows = queue.associateBy { it.queueItemId }
    }

    fun explicitPlay() { recentId = null }

    fun captureOutgoing(row: QueuedTrack, position: Long, duration: Long): ProgressSnapshot? {
        if (activeId != row.queueItemId || !privacy.resumeProgressEnabled.value) return null
        return capture(row, position, duration, SnapshotReason.MUTATION)
    }

    private fun capture(row: QueuedTrack, position: Long, duration: Long, reason: SnapshotReason): ProgressSnapshot {
        val identity = ContentIdentity.resolve(row)
        return ProgressSnapshot(
            ownership.queueGeneration, row.queueItemId, identity?.contentKey.orEmpty(), identity?.workKey.orEmpty(),
            position.coerceAtLeast(0), duration.takeIf { it > 0 } ?: row.durationMs.coerceAtLeast(0), reason, ++sequence,
        )
    }

    @OptIn(UnstableApi::class)
    fun checkpoint(
        player: Player, reason: SnapshotReason, old: Player.PositionInfo? = null,
    ) {
        val mediaId = if (old != null) old.mediaItem?.mediaId else player.currentMediaItem?.mediaId
        if (ownership.trialOwnershipToken != null || isTrialMediaId(mediaId)) return
        val id = mediaId?.toLongOrNull() ?: return
        val row = rows[id] ?: return
        val position = old?.positionMs ?: player.currentPosition
        val duration = if (old == null) player.duration else if (activeId == id) lastDuration else row.durationMs
        if (reason == SnapshotReason.SEEK && old == null) lastSeek = id to position
        if (reason == SnapshotReason.ENDED || reason == SnapshotReason.AUTO) {
            if (activeId != id || !naturalEndAllowed(id, position, lastSeek)) return
        }
        if (reason == SnapshotReason.RESUMED) {
            if (activeId != id) lastSeek = null
            activeId = id
            lastDuration = duration
        } else if (activeId == id && duration > 0) lastDuration = duration
        if (reason == SnapshotReason.HEARTBEAT && !player.isPlaying) return
        val snapshot = capture(row, position, duration, reason)
        val logRecent = reason == SnapshotReason.RESUMED && recentId != id && privacy.recentHistoryEnabled.value
        if (reason == SnapshotReason.RESUMED) recentId = id
        val saveProgress = privacy.resumeProgressEnabled.value
        val played = activeId == id && reason != SnapshotReason.SELECTED
        // Never write oldPosition into the incoming selection, even when the content key is identical.
        val state = if (old == null) PlaybackStateEntity(queueItemId = id, positionMs = snapshot.positionMs) else null
        pending[snapshot.sequence] = Pending(snapshot, row, saveProgress && played, logRecent)
        scope.launch {
            queueMutex.withLock {
                val write = pending.remove(snapshot.sequence) ?: return@withLock
                if (!snapshot.accepted(ownership.queueGeneration, lastWritten) || ownership.trialOwnershipToken != null) {
                    return@withLock
                }
                db.withTransaction {
                    if (state != null) db.queue().savePlayback(state)
                    writeProgress(write)
                }
                lastWritten = snapshot.sequence
            }
        }
    }

    // Caller owns the queue lock. Never transfer an outgoing position into the new selection.
    suspend fun flushBeforeAdvance(state: PlaybackStateEntity, removedTracks: Boolean) {
        val writes = pending.values.filter { it.snapshot.accepted(ownership.queueGeneration, lastWritten) }
        db.withTransaction {
            for (write in writes) {
                val id = write.row.trackId
                val detached = removedTracks && id != null && db.tracks().getById(id) == null
                writeProgress(if (detached) write.copy(row = write.row.copy(trackId = null, folderId = null)) else write)
            }
            db.queue().savePlayback(state)
        }
        writes.lastOrNull()?.let { lastWritten = it.snapshot.sequence }
        pending.keys.removeAll { it <= lastWritten || pending[it]?.snapshot?.queueGeneration != ownership.queueGeneration }
    }

    private suspend fun writeProgress(write: Pending) {
        val (snapshot, row) = write
        if (write.save) persist(snapshot, row)
        if (write.recent && snapshot.contentKey.isNotEmpty()) {
            progress.upsertRecent(RecentPlaybackEntity(
                snapshot.workKey, snapshot.contentKey, System.currentTimeMillis(), row.title,
                row.artist, row.coverUri, row.source.name,
            ), ListeningEvent.PLAY)
        }
    }

    suspend fun outgoing(row: QueuedTrack, snapshot: ProgressSnapshot) {
        if (snapshot.accepted(ownership.queueGeneration, lastWritten)) {
            persist(snapshot, row)
        }
    }

    private suspend fun persist(snapshot: ProgressSnapshot, row: QueuedTrack) {
        if (snapshot.contentKey.isEmpty() || !privacy.resumeProgressEnabled.value) return
        val previous = progress.progress(snapshot.contentKey)
        val event = when (snapshot.reason) {
            SnapshotReason.ENDED -> ResumePolicy.Event.NATURAL_END
            SnapshotReason.AUTO -> ResumePolicy.Event.AUTO_TRANSITION
            SnapshotReason.RESUMED, SnapshotReason.HEARTBEAT -> ResumePolicy.Event.RESUMED
            SnapshotReason.SEEK -> ResumePolicy.Event.SEEK
            else -> ResumePolicy.Event.HEARTBEAT
        }
        val duration = snapshot.durationMs.takeIf { it > 0 } ?: previous?.durationMs ?: 0
        val completed = ResumePolicy.completed(
            previous?.completed == true, event, snapshot.positionMs, duration, snapshot.queueItemId,
        )
        val now = System.currentTimeMillis()
        progress.upsertProgress(ListeningProgressEntity(
            snapshot.contentKey, snapshot.workKey, row.trackId, snapshot.positionMs, duration, completed, now,
            row.title, row.artist, row.coverUri, row.source.name,
        ))
        val pref = progress.workPref(snapshot.workKey) ?: WorkListeningPrefEntity(snapshot.workKey, updatedAtMs = now)
        progress.upsertWorkPref(pref.copy(
            lastContentKey = snapshot.contentKey, lastTrackId = row.trackId, lastFolderId = row.folderId, updatedAtMs = now,
        ))
    }
}

internal fun naturalEndAllowed(id: Long, position: Long, seek: Pair<Long, Long>?) =
    id > 0 && (seek == null || seek.first != id || position > seek.second)
