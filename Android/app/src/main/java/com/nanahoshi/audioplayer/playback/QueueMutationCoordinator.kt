package com.nanahoshi.audioplayer.playback

import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.room.withTransaction
import com.nanahoshi.audioplayer.R
import com.nanahoshi.audioplayer.text.TextRef
import com.nanahoshi.audioplayer.text.UserFacingException
import com.nanahoshi.audioplayer.data.ContentIdentity
import com.nanahoshi.audioplayer.data.LibraryRepository
import com.nanahoshi.audioplayer.data.ListeningProgressRepository
import com.nanahoshi.audioplayer.data.PrivacyPreferences
import com.nanahoshi.audioplayer.data.RemovalCleanup
import com.nanahoshi.audioplayer.data.reconcileReorderedIds
import com.nanahoshi.audioplayer.data.db.PlaybackStateEntity
import com.nanahoshi.audioplayer.data.db.QueuedTrack
import com.nanahoshi.audioplayer.data.db.QueueItemEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal sealed interface QueueEdit {
    data class Intent(val value: PlaybackIntent) : QueueEdit
    data class Select(val id: Long, val restart: Boolean) : QueueEdit
    data class PlaySaved(val item: QueuePlayable.Saved) : QueueEdit
    data class Move(val from: Int, val to: Int) : QueueEdit
    data class Reorder(val orderedIds: List<Long>) : QueueEdit
    data class Remove(val id: Long) : QueueEdit
    data class Undo(val token: Long) : QueueEdit
    data class Exit(val autoResume: Boolean?, val token: Long, val automatic: Boolean = false) : QueueEdit
    data class Delete(val tracks: List<Long>, val folders: List<Long>, val files: List<Long>) : QueueEdit
}

internal val QueueEdit.passive: Boolean
    get() = when (this) {
        is QueueEdit.Move, is QueueEdit.Reorder, is QueueEdit.Remove, is QueueEdit.Delete -> true
        is QueueEdit.Intent -> value is PlaybackIntent.AppendToQueue || value is PlaybackIntent.InsertNext
        else -> false
    }

internal fun QueueEdit.allowedDuringTrial(): Boolean = when (this) {
    is QueueEdit.Exit -> true
    is QueueEdit.Intent -> when (value) {
        is PlaybackIntent.StartTrial, is PlaybackIntent.PlaySingleNext, is PlaybackIntent.PlayAtPosition -> true
        is PlaybackIntent.ReplaceContext -> value.items.isNotEmpty()
        else -> false
    }
    else -> false
}

internal class IntentRevisions {
    private val latest = java.util.concurrent.atomic.AtomicLong()
    fun reserve(): Long = latest.incrementAndGet()
    fun current(): Long = latest.get()

    suspend fun selectAsset(
        unavailable: () -> Unit, resolve: suspend () -> PlaybackIntent?, dispatch: (PlaybackIntent, Long) -> Unit,
    ): Boolean {
        val revision = reserve()
        val intent = withContext(Dispatchers.IO) { resolve() }
        if (!accepts(revision)) return false
        if (intent == null) {
            unavailable()
            return false
        }
        dispatch(intent, revision)
        return true
    }

    fun submit(edit: QueueEdit, reserved: Long? = null): Long? = when {
        // Natural completion owns the active trial token, not an async preparation ticket.
        // execute() rechecks the token under the queue lock before touching the timeline.
        edit is QueueEdit.Exit && edit.automatic -> reserved
        edit.passive -> null
        reserved != null -> reserved
        else -> reserve()
    }
    fun accepts(revision: Long?) = revision == null || revision == latest.get()
}

internal fun reconcilePassiveSelection(
    committed: SuspendedQueueSnapshot,
    live: SuspendedQueueSnapshot,
    preEditRows: List<QueuedTrack>,
    postEditRows: List<QueuedTrack>,
): SuspendedQueueSnapshot {
    val survivingIndex = postEditRows.indexOfFirst { it.queueItemId == live.queueItemId }
    if (survivingIndex >= 0) return live.copy(index = survivingIndex)
    if (postEditRows.isEmpty()) {
        return SuspendedQueueSnapshot(-1L, 0, 0L, false, live.repeatMode)
    }
    val livePreIndex = preEditRows.indexOfFirst { it.queueItemId == live.queueItemId }
    if (livePreIndex >= 0) {
        val survivingIds = postEditRows.mapTo(HashSet()) { it.queueItemId }
        val targetId = preEditRows.drop(livePreIndex + 1).firstOrNull { it.queueItemId in survivingIds }?.queueItemId
            ?: preEditRows.take(livePreIndex).lastOrNull { it.queueItemId in survivingIds }?.queueItemId
        val targetIndex = postEditRows.indexOfFirst { it.queueItemId == targetId }
            .takeIf { it >= 0 } ?: live.index.coerceIn(0, postEditRows.lastIndex)
        return SuspendedQueueSnapshot(
            queueItemId = postEditRows[targetIndex].queueItemId,
            index = targetIndex,
            positionMs = 0L,
            wasPlaying = live.wasPlaying,
            repeatMode = live.repeatMode,
        )
    }
    return committed.restored(postEditRows).copy(wasPlaying = live.wasPlaying, repeatMode = live.repeatMode)
}

private data class Commit(
    val rows: List<QueuedTrack>,
    val selection: SuspendedQueueSnapshot,
    val inserted: List<Long>,
    val before: List<QueueItemEntity>,
    val restoring: Boolean,
    val start: Boolean,
    val cleanup: RemovalCleanup?,
)

internal fun computeMoveSteps(currentIds: List<Long>, targetIds: List<Long>): List<Pair<Int, Int>> {
    if (currentIds == targetIds || currentIds.size != targetIds.size) return emptyList()
    var firstDiff = 0
    while (firstDiff < currentIds.size && currentIds[firstDiff] == targetIds[firstDiff]) firstDiff++
    var lastDiff = currentIds.lastIndex
    while (lastDiff > firstDiff && currentIds[lastDiff] == targetIds[lastDiff]) lastDiff--
    if (firstDiff < lastDiff) {
        if (currentIds[firstDiff] == targetIds[lastDiff] &&
            currentIds.subList(firstDiff + 1, lastDiff + 1) == targetIds.subList(firstDiff, lastDiff)
        ) {
            return listOf(firstDiff to lastDiff)
        }
        if (currentIds[lastDiff] == targetIds[firstDiff] &&
            currentIds.subList(firstDiff, lastDiff) == targetIds.subList(firstDiff + 1, lastDiff + 1)
        ) {
            return listOf(lastDiff to firstDiff)
        }
    }
    val working = currentIds.toMutableList()
    val steps = mutableListOf<Pair<Int, Int>>()
    for (targetIdx in targetIds.indices) {
        val curIdx = working.indexOf(targetIds[targetIdx])
        if (curIdx < 0) return emptyList()
        if (curIdx != targetIdx) {
            steps += curIdx to targetIdx
            working.add(targetIdx, working.removeAt(curIdx))
        }
    }
    return steps
}

private fun Player.order() = (0 until mediaItemCount).map { getMediaItemAt(it).mediaId.toLongOrNull() }

/** Entry points run on main; only immutable values cross the Room/IO boundary. */
internal class QueueMutationCoordinator(
    private val context: Context,
    private val library: LibraryRepository,
    private val progress: ListeningProgressRepository,
    privacy: PrivacyPreferences,
    scope: CoroutineScope,
) {
    private val db = library.db
    private val queue = db.queue()
    private val queueMutex = Mutex()
    val ownership = QueueOwnership()
    val abLoopSignals = AbLoopSignals()
    var abLoop: AbLoopCoordinator? = null
    val sleepSignals = SleepSignals()
    var sleep: SleepTimerCoordinator? = null
    val stereo = StereoChannelAudioProcessor()
    val channelMode = MutableStateFlow(ChannelMode.NORMAL)
    val repeat = MutableStateFlow(Player.REPEAT_MODE_OFF)
    val speed = MutableStateFlow(1f)

    suspend fun changeRepeat(player: Player, requested: Int?) = locked {
        if (ownership.trialOwnershipToken != null || isTrialMediaId(player.currentMediaItem?.mediaId)) return@locked
        val next = requested ?: nextRepeatMode(player.repeatMode)
        if (next !in Player.REPEAT_MODE_OFF..Player.REPEAT_MODE_ALL) return@locked
        ownership.clearRepeatSuppression()
        player.repeatMode = next
    }

    suspend fun changeSpeed(player: Player, value: Float? = null) {
        val id = player.currentMediaItem?.mediaId?.toLongOrNull() ?: return
        locked {
            if (ownership.trialOwnershipToken != null || player.currentMediaItem?.mediaId != id.toString()) return@locked
            val row = queue.snapshot().firstOrNull { it.queueItemId == id } ?: return@locked
            val key = ContentIdentity.resolve(row)?.workKey
            val rate = clampPlaybackSpeed(value ?: key?.let { progress.workPref(it)?.playbackSpeed } ?: 1f)
            if (player.currentMediaItem?.mediaId != id.toString()) return@locked
            player.setPlaybackSpeed(rate)
            if (value != null && key != null) db.history().saveSpeed(key, rate, System.currentTimeMillis())
        }
    }

    val revisions = IntentRevisions()
    private var controlRevision = 0L
    fun controlChanged() { controlRevision++ }
    val checkpoints = ProgressCheckpoints(scope, db, progress, privacy, ownership, queueMutex)
    val trial = MutableStateFlow<TrialSessionState?>(null)
    val undoEvent = MutableStateFlow<QueueUndoEvent?>(null)
    private var trialItem: Pair<String, QueuePlayable>? = null

    suspend fun recoverTrial(player: Player, failed: MediaItem): Boolean {
        val (id, playable) = trialItem ?: return false
        if (id != failed.mediaId) return false
        val candidate = withContext(Dispatchers.IO) {
            playable.mediaItem(0, playable.playbackTarget(context)).buildUpon().setMediaId(id).build()
        }
        return locked {
            if (trialItem?.first != id || player.currentMediaItem?.mediaId != id ||
                candidate.localConfiguration?.uri == failed.localConfiguration?.uri
            ) return@locked false
            val position = player.currentPosition
            val play = player.playWhenReady
            player.setMediaItem(candidate, position)
            player.prepare()
            player.playWhenReady = play
            true
        }
    }

    fun releaseTrial() {
        if (ownership.trialOwnershipToken != null) ownership.advance()
        trial.value = null
        trialItem = null
    }

    suspend fun <T> locked(block: suspend () -> T): T = queueMutex.withLock { block() }

    fun dismiss(token: Long) {
        if (ownership.undo?.replaceToken == token) invalidateUndo()
    }

    fun invalidateUndo() {
        ownership.invalidate()
        undoEvent.value = null
    }

    private suspend fun probe(rows: List<QueuedTrack>) = withContext(Dispatchers.IO) {
        rows.associate { it.queueItemId to it.toMediaItem(context) }
    }

    // Do not retry a stale probe inside the non-reentrant lock.
    suspend fun withRevalidatedQueue(block: suspend (List<MediaItem>, List<QueuedTrack>) -> Unit) {
        while (true) {
            val rows = queue.snapshot()
            val media = probe(rows)
            val applied = locked {
                if (queue.snapshot() != rows) false else {
                    block(rows.map { media.getValue(it.queueItemId) }, rows)
                    true
                }
            }
            if (applied) return
        }
    }

    private suspend fun selection(player: Player, rows: List<QueuedTrack>): SuspendedQueueSnapshot {
        ownership.suspended?.let { return it.restored(rows) }
        val id = player.currentMediaItem?.mediaId?.toLongOrNull()
        val index = rows.indexOfFirst { it.queueItemId == id }
        val repeat = if (id != null && ownership.suppressedRepeatId == id) Player.REPEAT_MODE_ONE else player.repeatMode
        if (index >= 0) return SuspendedQueueSnapshot(
            rows[index].queueItemId, index, player.currentPosition.coerceAtLeast(0),
            player.playWhenReady && player.playbackState != Player.STATE_ENDED, repeat,
        )
        val saved = restoredQueueSelection(rows, queue.playbackState())
        return SuspendedQueueSnapshot(
            rows.getOrNull(saved.index)?.queueItemId ?: -1, saved.index, saved.positionMs, false, repeat,
        )
    }

    suspend fun coldRestore(player: Player, generation: Long) {
        withRevalidatedQueue { items, rows ->
            if (!ownership.canRestore(generation) || player.mediaItemCount != 0 || rows.isEmpty()) return@withRevalidatedQueue
            val selected = selection(player, rows)
            checkpoints.bind(rows, selected.queueItemId, restoring = true, start = false)
            applyFull(player, items, selected)
        }
    }

    private fun applyFull(player: Player, media: List<MediaItem>, selected: SuspendedQueueSnapshot) {
        if (media.isEmpty()) {
            player.pause()
            player.clearMediaItems()
            player.repeatMode = selected.repeatMode
            return
        }
        if (!selected.wasPlaying) player.pause()
        player.setMediaItems(media, selected.index, selected.positionMs)
        player.repeatMode = selected.repeatMode
        player.playWhenReady = selected.wasPlaying
        player.prepare()
    }

    private suspend fun startTrial(player: Player, intent: PlaybackIntent.StartTrial, revision: Long?) {
        val media = withContext(Dispatchers.IO) { intent.item.trialMediaItem(intent.item.playbackTarget(context)) }
        locked {
            val rows = queue.snapshot()
            val formal = selection(player, rows)
            if (!revisions.accepts(revision)) return@locked
            val suspendedTitle = trial.value?.suspendedTitle ?: rows.getOrNull(formal.index)?.title
            if (ownership.suspended == null && player.currentMediaItem?.mediaId == formal.queueItemId.toString()) {
                val row = rows.getOrNull(formal.index)
                if (row != null) {
                    val snapshot = checkpoints.captureOutgoing(row, formal.positionMs, player.duration)
                    // Flush the live formal position BEFORE granting ownership to the trial.
                    db.withTransaction {
                        if (snapshot != null) checkpoints.outgoing(row, snapshot)
                        queue.savePlayback(formal.state())
                    }
                }
            }
            if (!revisions.accepts(revision)) return@locked
            ownership.beginTrial(formal, revision ?: revisions.current())
            trialItem = media.mediaId to intent.item
            trial.value = TrialSessionState(intent.title, intent.sourceWorkKey, suspendedTitle)
            try {
                player.repeatMode = Player.REPEAT_MODE_OFF
                player.setMediaItem(media)
                player.prepare()
                player.play()
            } catch (error: Exception) {
                releaseTrial()
                player.repeatMode = formal.repeatMode
                throw error
            }
        }
    }

    private fun SuspendedQueueSnapshot.state() =
        PlaybackStateEntity(queueItemId = queueItemId, positionMs = positionMs)

    private suspend fun executeReorderFast(player: Player, edit: QueueEdit, revision: Long?): Boolean {
        var recovery: Pair<Long, SuspendedQueueSnapshot>? = null
        try {
            var alignedHandled = true
            locked {
                if (!revisions.accepts(revision) || ownership.suspended != null) return@locked
                val rows = queue.snapshot()
                val order = rows.map { it.queueItemId }
                val targetOrder = when (edit) {
                    is QueueEdit.Reorder -> reconcileReorderedIds(order, edit.orderedIds)
                    is QueueEdit.Move -> {
                        if (edit.from !in rows.indices || edit.to !in rows.indices || edit.from == edit.to) return@locked
                        order.toMutableList().apply { add(edit.to, removeAt(edit.from)) }
                    }
                    else -> return@locked
                }
                if (targetOrder == order) return@locked
                if (player.order() != order) {
                    alignedHandled = false
                    return@locked
                }
                val formal = selection(player, rows)
                val initialControl = controlRevision
                val byId = rows.associateBy { it.queueItemId }
                val newRows = targetOrder.map(byId::getValue)
                withContext(NonCancellable) {
                    val committed = formal.restored(newRows)
                    db.withTransaction {
                        check(queue.snapshot() == rows)
                        targetOrder.forEachIndexed { index, id ->
                            if (order[index] != id) queue.updatePosition(id, index)
                        }
                        queue.savePlayback(committed.state())
                    }
                    var finalSelection = committed
                    var liveRemoved = false
                    var revisionAtSave = initialControl
                    while (true) {
                        val observed = controlRevision
                        val live = selection(player, rows)
                        liveRemoved = newRows.none { it.queueItemId == live.queueItemId }
                        val latest = reconcilePassiveSelection(committed, live, rows, newRows)
                        val drift = observed != revisionAtSave || latest.queueItemId != finalSelection.queueItemId ||
                            latest.wasPlaying != finalSelection.wasPlaying ||
                            (!latest.wasPlaying && latest.positionMs != finalSelection.positionMs)
                        finalSelection = latest
                        if (!drift && !checkpoints.hasPending) break
                        checkpoints.flushBeforeAdvance(latest.state(), false)
                        revisionAtSave = observed
                    }
                    ownership.invalidate()
                    ownership.modified = newRows.isNotEmpty()
                    undoEvent.value = null
                    ownership.advance()
                    val selected = finalSelection.copy(
                        repeatMode = ownership.repeatFor(finalSelection.queueItemId, finalSelection.repeatMode, false),
                    )
                    checkpoints.bind(newRows, selected.queueItemId, restoring = false, start = false)
                    recovery = ownership.queueGeneration to selected
                    player.repeatMode = selected.repeatMode
                    computeMoveSteps(order, targetOrder).forEach { (from, to) ->
                        player.moveMediaItem(from, to)
                    }
                    if (liveRemoved || player.currentMediaItem?.mediaId != selected.queueItemId.toString()) {
                        player.seekTo(selected.index, selected.positionMs)
                    }
                    if (player.playbackState == Player.STATE_IDLE) player.prepare()
                    check(player.order() == targetOrder)
                }
            }
            return alignedHandled
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            val (generation, expected) = recovery ?: throw error
            withRevalidatedQueue { items, rows ->
                if (ownership.canRestore(generation)) applyFull(player, items, expected.restored(rows))
            }
            return true
        }
    }

    suspend fun execute(
        player: Player, edit: QueueEdit, revision: Long?,
        recoveryOption: PlaybackRecoveryOption? = null,
        stillCurrent: () -> Boolean = { true },
        recoveryValid: () -> Boolean = { true },
    ) {
        if (edit is QueueEdit.Move || edit is QueueEdit.Reorder) {
            if (executeReorderFast(player, edit, revision)) return
        }
        val intent = (edit as? QueueEdit.Intent)?.value
        val requested = when (intent) {
            is PlaybackIntent.StartTrial -> return startTrial(player, intent, revision)
            is PlaybackIntent.ReplaceContext -> intent.items
            is PlaybackIntent.AppendToQueue -> intent.items.ifEmpty { return }
            is PlaybackIntent.InsertNext -> intent.items.ifEmpty { return }
            is PlaybackIntent.PlaySingleNext -> listOf(intent.item)
            is PlaybackIntent.PlayAtPosition -> listOf(intent.target)
            null -> listOfNotNull((edit as? QueueEdit.PlaySaved)?.item)
        }.toList()
        val savedTracks = requested.filterIsInstance<QueuePlayable.Saved>().map { it.track.id }.distinct()
            .chunked(500).flatMap { db.tracks().getByIds(it) }.associateBy { it.id }
        // Refresh saved file bindings before the probe without collapsing repeated occurrences.
        val inputs = requested.map { item ->
            if (item is QueuePlayable.Saved) QueuePlayable.Saved(savedTracks.getValue(item.track.id)) else item
        }
        val undo = if (edit is QueueEdit.Undo) ownership.undo?.takeIf { it.replaceToken == edit.token } ?: return else null
        val undoMedia = undo?.let { snapshot ->
            val tracks = snapshot.trackIds.chunked(500).flatMap { db.tracks().getByIds(it) }.associateBy { it.id }
            if (!snapshot.valid(snapshot.replaceToken, tracks.keys)) {
                dismiss(snapshot.replaceToken)
                return
            }
            withContext(Dispatchers.IO) {
                snapshot.rows.associate { row ->
                    val track = tracks[row.trackId]
                    row.queueItemId to (track?.toPlayableItem(row.queueItemId, context) ?: row.toMediaItem(context))
                }
            }
        }
        val targets = withContext(Dispatchers.IO) {
            val selected = when (intent) {
                is PlaybackIntent.ReplaceContext -> inputs.getOrNull(intent.startIndex)
                is PlaybackIntent.PlayAtPosition, is PlaybackIntent.PlaySingleNext -> inputs.firstOrNull()
                else -> null
            }
            if (selected is QueuePlayable.Saved && !selected.track.readableForSelection(context)) {
                throw UserFacingException(TextRef.Res(R.string.player_error_missing_audio_address))
            }
            inputs.map { it.playbackTarget(context) }
        }
        if (recoveryOption != null) {
            // Never apply the old local override to a newly rebound track.
            check(inputs.single() == requested.single())
        }
        var recovery: Pair<Long, SuspendedQueueSnapshot>? = null
        var cleanup: RemovalCleanup? = null
        try {
            withRevalidatedQueue { media, rows ->
                if (!revisions.accepts(revision)) return@withRevalidatedQueue
                if (ownership.suspended != null && !edit.allowedDuringTrial()) return@withRevalidatedQueue
                if (edit is QueueEdit.Exit && ownership.trialOwnershipToken != edit.token) return@withRevalidatedQueue
                if (undo != null && ownership.undo !== undo) return@withRevalidatedQueue
                if (edit is QueueEdit.Move && (edit.from !in rows.indices || edit.to !in rows.indices || edit.from == edit.to)) {
                    return@withRevalidatedQueue
                }
                if (edit is QueueEdit.Remove && rows.none { it.queueItemId == edit.id }) return@withRevalidatedQueue
                if (edit is QueueEdit.Select && rows.none { it.queueItemId == edit.id }) return@withRevalidatedQueue
                val formal = selection(player, rows)
                if (!revisions.accepts(revision)) return@withRevalidatedQueue
                if (!stillCurrent()) return@withRevalidatedQueue
                // The suspended snapshot supplies the anchor; do not touch the trial timeline
                // until the replacement or single-next transaction has actually committed.
                val inTrial = ownership.suspended != null
                val current = rows.getOrNull(formal.index)?.takeIf {
                    !inTrial && player.currentMediaItem?.mediaId == it.queueItemId.toString()
                }
                val outgoing = current?.let {
                    checkpoints.captureOutgoing(it, formal.positionMs, player.duration)
                }
                val order = rows.map { it.queueItemId }
                val aligned = !inTrial && player.order() == order
                val initialControl = controlRevision
                withContext(NonCancellable) {
                    val commit = db.withTransaction {
                        check(queue.snapshot() == rows)
                        if (undo != null && !undo.valid(undo.replaceToken, library.existingTrackIds(undo.trackIds))) {
                            return@withTransaction null
                        }
                        if (current != null && outgoing != null) checkpoints.outgoing(current, outgoing)
                        val result = commit(edit, intent, inputs, rows, formal, undo, inTrial)
                        if (!revisions.accepts(revision) || !recoveryValid()) {
                            throw CancellationException("Superseded selection")
                        }
                        result
                    }
                    if (commit == null) {
                        invalidateUndo()
                        return@withContext
                    }
                    cleanup = commit.cleanup
                    val changed = commit.rows.map { it.queueItemId } != order
                    if (edit is QueueEdit.Delete && !changed) {
                        val previous = ownership.undo
                        if (previous != null && !previous.valid(previous.replaceToken, library.existingTrackIds(previous.trackIds))) {
                            invalidateUndo()
                        }
                        return@withContext
                    }
                    var finalSelection = commit.selection
                    var liveRemoved = false
                    if (edit.passive && current != null) {
                        var revisionAtSave = initialControl
                        while (true) {
                            val observed = controlRevision
                            val live = selection(player, rows)
                            liveRemoved = commit.rows.none { it.queueItemId == live.queueItemId }
                            val latest = reconcilePassiveSelection(commit.selection, live, rows, commit.rows)
                            // Normal playback continuously advances; only a control event, a changed
                            // occurrence or a stationary seek requires another durable write.
                            val drift = observed != revisionAtSave || latest.queueItemId != finalSelection.queueItemId ||
                                latest.wasPlaying != finalSelection.wasPlaying ||
                                (!latest.wasPlaying && latest.positionMs != finalSelection.positionMs)
                            finalSelection = latest
                            if (!drift && !checkpoints.hasPending) break
                            checkpoints.flushBeforeAdvance(latest.state(), edit is QueueEdit.Delete)
                            revisionAtSave = observed
                        }
                    }
                    when {
                        intent is PlaybackIntent.ReplaceContext && inputs.isNotEmpty() ->
                            ownership.remember(commit.before, rows, formal)
                        undo != null -> {
                            ownership.restoreUndo(undo)
                        }
                        changed || intent is PlaybackIntent.ReplaceContext -> {
                            ownership.invalidate()
                            ownership.modified = commit.rows.isNotEmpty()
                        }
                        edit is QueueEdit.Delete -> ownership.invalidate()
                    }
                    undoEvent.value = ownership.undo?.let { QueueUndoEvent(it.replaceToken, it.previousItems.size) }
                    // The service can expire sleep while a trial exit is suspended in Room.
                    if (inTrial && commit.restoring && ownership.suspended?.sleepExpired == true) {
                        finalSelection = finalSelection.copy(wasPlaying = false, sleepExpired = true)
                    }
                    ownership.advance()
                    trialItem = null
                    trial.value = null
                    val selected = finalSelection.copy(repeatMode = ownership.repeatFor(
                        finalSelection.queueItemId, undo?.preSuppressionRepeatMode ?: finalSelection.repeatMode,
                        intent is PlaybackIntent.PlaySingleNext,
                    ))
                    checkpoints.bind(commit.rows, selected.queueItemId, commit.restoring, commit.start)
                    recovery = ownership.queueGeneration to selected
                    val prepared = order.zip(media).toMap() + undoMedia.orEmpty() +
                        commit.inserted.mapIndexed { i, id -> id to inputs[i].mediaItem(id, targets[i]) }
                    val next = commit.rows.map { prepared.getValue(it.queueItemId) }
                    // Rebuild even an existing occurrence: its old URI may be the failing one.
                    // Keep the database identity, metadata and subtitle bindings intact.
                    if (recoveryOption != null) {
                        val refreshed = inputs.single().mediaItem(checkNotNull(selected.queueItemId), targets.single())
                        val replacement = if (recoveryOption is PlaybackRecoveryOption.LocalCopy) {
                            refreshed.buildUpon().setUri(recoveryOption.targetUri).setMimeType(null).build()
                        } else refreshed
                        applyFull(player, next.toMutableList().apply { set(selected.index, replacement) }, selected)
                        return@withContext
                    }
                    // Preserve buffered playback on simple edits; replace a stale controller wholesale.
                    when {
                        !aligned || player.order() != order || intent is PlaybackIntent.ReplaceContext ||
                            undo != null || rows.isEmpty() ||
                            commit.rows.isEmpty() || edit is QueueEdit.Delete -> applyFull(player, next, selected)
                        else -> {
                            player.repeatMode = selected.repeatMode
                            when {
                                edit is QueueEdit.Move -> player.moveMediaItem(edit.from, edit.to)
                                edit is QueueEdit.Reorder -> computeMoveSteps(order, commit.rows.map { it.queueItemId })
                                    .forEach { (from, to) -> player.moveMediaItem(from, to) }
                                edit is QueueEdit.Remove -> player.removeMediaItem(order.indexOf(edit.id))
                                commit.inserted.isNotEmpty() -> {
                                    val at = commit.rows.indexOfFirst { it.queueItemId == commit.inserted.first() }
                                    player.addMediaItems(at, commit.inserted.map(prepared::getValue))
                                }
                            }
                            if (commit.start || liveRemoved || player.currentMediaItem?.mediaId != selected.queueItemId.toString()) {
                                player.seekTo(selected.index, selected.positionMs)
                            }
                            if (player.playbackState == Player.STATE_IDLE) player.prepare()
                            if (!edit.passive) player.playWhenReady = selected.wasPlaying
                        }
                    }
                    check(player.order() == commit.rows.map { it.queueItemId })
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            val (generation, expected) = recovery ?: throw error
            withRevalidatedQueue { items, rows ->
                if (ownership.canRestore(generation)) applyFull(player, items, expected.restored(rows))
            }
        } finally {
            cleanup?.let { withContext(NonCancellable + Dispatchers.IO) { library.finishRemoval(it) } }
        }
    }

    private suspend fun commit(
        edit: QueueEdit, intent: PlaybackIntent?, inputs: List<QueuePlayable>, rows: List<QueuedTrack>,
        formal: SuspendedQueueSnapshot, undo: QueueUndoSnapshot?, inTrial: Boolean,
    ): Commit {
        val before = if (intent is PlaybackIntent.ReplaceContext) queue.items() else emptyList()
        var selected = formal
        var inserted = emptyList<Long>()
        var start = false
        var restart = false
        var explicit: Long? = null
        var target: Long? = null
        var cleanup: RemovalCleanup? = null
        when (intent) {
            is PlaybackIntent.ReplaceContext -> {
                val index = intent.startIndex.coerceIn(0, inputs.lastIndex.coerceAtLeast(0))
                inserted = library.writeMixedQueue(inputs, true, index, intent.explicitPositionMs ?: 0)
                target = inserted.getOrNull(index)
                restart = intent.startFromZero
                explicit = intent.explicitPositionMs
            }
            is PlaybackIntent.AppendToQueue -> inserted = library.writeMixedQueue(inputs, false)
            is PlaybackIntent.InsertNext, is PlaybackIntent.PlaySingleNext -> {
                inserted = library.insertMixedQueueAfter(formal.queueItemId, inputs).queueItemIds
                if (intent is PlaybackIntent.PlaySingleNext) {
                    target = inserted.first()
                    restart = intent.startFromZero
                }
            }
            is PlaybackIntent.PlayAtPosition -> {
                val item = intent.target
                val identity = (item as? QueuePlayable.Remote)?.let { ContentIdentity.resolve(it.item) }
                val match = rows.filter { row ->
                    when (item) {
                        is QueuePlayable.Saved -> row.trackId == item.track.id
                        is QueuePlayable.Remote -> identity != null && ContentIdentity.resolve(row) == identity
                    }
                }
                target = match.firstOrNull { it.queueItemId == formal.queueItemId }?.queueItemId
                    ?: match.firstOrNull()?.queueItemId
                if (target == null) {
                    inserted = library.insertMixedQueueAfter(formal.queueItemId, inputs).queueItemIds
                    target = inserted.first()
                }
                explicit = intent.positionMs
            }
            is PlaybackIntent.StartTrial -> error("trial cannot commit")
            null -> when (edit) {
                is QueueEdit.Select -> {
                    target = edit.id
                    restart = queueClickAction(
                        rows.indexOfFirst { it.queueItemId == edit.id }, formal.index, edit.restart, formal.wasPlaying,
                    ) == QueueClickAction.PLAY_FROM_START
                }
                is QueueEdit.PlaySaved -> {
                    target = rows.firstOrNull { it.trackId == edit.item.track.id }?.queueItemId
                    if (target == null) {
                        inserted = library.writeMixedQueue(inputs, false)
                        target = inserted.single()
                    }
                }
                is QueueEdit.Move -> {
                    val order = rows.toMutableList()
                    order.add(edit.to, order.removeAt(edit.from))
                    order.forEachIndexed { index, row ->
                        if (rows[index].queueItemId != row.queueItemId) queue.updatePosition(row.queueItemId, index)
                    }
                }
                is QueueEdit.Reorder -> {
                    val currentIds = rows.map { it.queueItemId }
                    val targetIds = reconcileReorderedIds(currentIds, edit.orderedIds)
                    targetIds.forEachIndexed { index, id ->
                        if (currentIds[index] != id) queue.updatePosition(id, index)
                    }
                }
                is QueueEdit.Remove -> {
                    queue.delete(edit.id)
                    library.compactQueue()
                }
                is QueueEdit.Exit -> selected = formal.restored(rows, edit.autoResume)
                is QueueEdit.Undo -> {
                    checkNotNull(undo)
                    queue.clear()
                    undo.previousItems.forEach { queue.insert(it) }
                    selected = undo.selection
                }
                is QueueEdit.Delete -> cleanup = library.deleteRows(edit.tracks, edit.folders, edit.files)
                is QueueEdit.Intent -> error("missing intent")
            }
        }
        val after = queue.snapshot()
        selected = selected.restored(after)
        if (target != null) {
            val index = after.indexOfFirst { it.queueItemId == target }
            val row = after[index]
            val same = target == formal.queueItemId && !restart && explicit == null
            val saved = if (same || restart || explicit != null) null else
                ContentIdentity.resolve(row)?.let { progress.progress(it.contentKey) }
            val position = ResumePolicy.startPositionMs(
                saved?.positionMs ?: 0, saved?.durationMs ?: row.durationMs, saved?.completed == true,
                explicit, restart, formal.positionMs.takeIf { same },
            )
            selected = SuspendedQueueSnapshot(row.queueItemId, index, position, true, formal.repeatMode)
            start = !same
        }
        queue.savePlayback(selected.state())
        val restoring = undo != null || edit is QueueEdit.Exit || (inTrial && target == null)
        return Commit(after, selected, inserted, before, restoring, start, cleanup)
    }
}

internal fun nextRepeatMode(mode: Int) = when (mode) {
    Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ONE
    Player.REPEAT_MODE_ONE -> Player.REPEAT_MODE_ALL
    else -> Player.REPEAT_MODE_OFF
}

internal fun clampPlaybackSpeed(speed: Float) = if (speed.isFinite()) speed.coerceIn(.75f, 2f) else 1f
