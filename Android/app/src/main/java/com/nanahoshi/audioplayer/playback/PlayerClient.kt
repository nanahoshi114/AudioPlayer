package com.nanahoshi.audioplayer.playback

import com.nanahoshi.audioplayer.R
import com.nanahoshi.audioplayer.text.resolve
import android.content.ComponentName
import android.content.Context
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.nanahoshi.audioplayer.data.LibraryRepository
import com.nanahoshi.audioplayer.data.LocalAudio
import com.nanahoshi.audioplayer.data.TrackSource
import com.nanahoshi.audioplayer.data.ListeningProgressRepository
import com.nanahoshi.audioplayer.data.PrivacyPreferences
import com.nanahoshi.audioplayer.data.isJaSplitIdentity
import com.nanahoshi.audioplayer.data.db.PlaybackStateEntity
import com.nanahoshi.audioplayer.data.db.QueuedTrack
import com.nanahoshi.audioplayer.data.db.TrackEntity
import com.nanahoshi.audioplayer.dlsite.RemotePlayable
import com.nanahoshi.audioplayer.japaneseasmr.JaArticle
import com.nanahoshi.audioplayer.japaneseasmr.JaFailure
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class PlayerUiState(
    val queueItemId: Long = -1,
    val title: String = "",
    val artist: String = "",
    val coverUri: String? = null,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val hasMedia: Boolean = false,
    val canSeekBack: Boolean = false,
    val canSeekForward: Boolean = false,
    val playWhenReady: Boolean = false,
    val phase: PlaybackPhase = PlaybackPhase.Idle,
)

internal data class StoredAudioRequest(
    val path: String,
    val title: String,
    val artist: String? = null,
    val trackId: Long? = null,
    val source: com.nanahoshi.audioplayer.data.TrackSource? = null,
    val workKey: String? = null,
    val workCode: String? = null,
    val fileKey: String? = null,
    val remoteUrl: String? = null,
)

internal data class JaPlaybackFailure(val queueId: Long, val reason: JaFailure, val postId: String?, val mediaKey: String?) {
    val messageRes: Int get() = when (reason) {
        JaFailure.MEDIA_VERIFY, JaFailure.WORK_FILE_MISSING, JaFailure.SPLIT_FILE_MISSING, JaFailure.UNSAFE -> reason.messageRes
        else -> R.string.player_ja_playback_failed
    }
}

internal fun resolveFallbackStartPositionMs(
    queueItemId: Long,
    restartIfCurrent: Boolean,
    persistedState: PlaybackStateEntity?,
): Long = if (!restartIfCurrent && persistedState?.queueItemId == queueItemId && persistedState.positionMs > 0L) {
    persistedState.positionMs
} else {
    0L
}

internal enum class QueueClickAction { KEEP_PLAYING, RESUME, PLAY_FROM_START }

internal fun queueClickAction(
    targetIndex: Int,
    currentIndex: Int,
    restartIfCurrent: Boolean,
    isPlaying: Boolean,
): QueueClickAction = when {
    targetIndex != currentIndex || restartIfCurrent -> QueueClickAction.PLAY_FROM_START
    isPlaying -> QueueClickAction.KEEP_PLAYING
    else -> QueueClickAction.RESUME
}

class PlayerClient internal constructor(
    context: Context,
    private val library: LibraryRepository,
    privacy: PrivacyPreferences = PrivacyPreferences(context),
    progress: ListeningProgressRepository = ListeningProgressRepository(library.db.history(), privacy),
    controller: Player?,
    private val onRemovalRejected: (String) -> Unit = {},
) {
    constructor(
        context: Context, library: LibraryRepository, privacy: PrivacyPreferences = PrivacyPreferences(context),
        progress: ListeningProgressRepository = ListeningProgressRepository(library.db.history(), privacy),
        onRemovalRejected: (String) -> Unit = {},
    ) : this(context, library, privacy, progress, null, onRemovalRejected)

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main.immediate + CoroutineExceptionHandler { _, error ->
            android.util.Log.w("PlayerClient", "controller operation failed: ${error.javaClass.simpleName}")
        },
    )
    private val ready = CompletableDeferred<Player>()
    internal val coordinator = QueueMutationCoordinator(appContext, library, progress, privacy, scope)
    val trialSession: StateFlow<TrialSessionState?> = coordinator.trial
    val queueUndoEvent: StateFlow<QueueUndoEvent?> = coordinator.undoEvent
    private var recoveringId: String? = null
    private var terminal: Pair<String, PlaybackPhase.Error>? = null
    private var readyId: String? = null

    internal fun recovering(player: Player) {
        recoveringId = player.currentMediaItem?.mediaId
        terminal = null
        publish(player)
    }

    internal fun failed(player: Player, message: String, retryable: Boolean, offline: Boolean) {
        recoveringId = null
        val id = player.currentMediaItem?.mediaId ?: return
        terminal = id to PlaybackPhase.Error(message, retryable, offline)
        publish(player)
    }

    internal fun resetPhase(player: Player) {
        recoveringId = null
        terminal = null
        readyId = player.currentMediaItem?.mediaId?.takeIf { player.playbackState == Player.STATE_READY }
        publish(player)
    }

    private val _state = MutableStateFlow(PlayerUiState())
    val state: StateFlow<PlayerUiState> = _state
    private val _jaPlaybackFailure = MutableStateFlow<JaPlaybackFailure?>(null)
    internal val jaPlaybackFailure: StateFlow<JaPlaybackFailure?> = _jaPlaybackFailure

    internal fun reportJaPlaybackFailure(failure: JaPlaybackFailure) {
        _jaPlaybackFailure.value = failure
    }

    internal fun dismissJaPlaybackFailure(failure: JaPlaybackFailure) {
        _jaPlaybackFailure.compareAndSet(failure, null)
    }

    internal fun clearJaPlaybackFailure() {
        _jaPlaybackFailure.value = null
    }

    internal suspend fun recoverLocalCopy(player: Player, failed: MediaItem): Boolean {
        if (isTrialMediaId(failed.mediaId)) return coordinator.recoverTrial(player, failed)
        var recovered = false
        coordinator.withRevalidatedQueue { items, rows ->
            val current = player.currentMediaItem
            if (current?.mediaId != failed.mediaId || current.localConfiguration?.uri != failed.localConfiguration?.uri) {
                return@withRevalidatedQueue
            }
            val replacement = items.firstOrNull { it.mediaId == failed.mediaId } ?: return@withRevalidatedQueue
            val uri = replacement.localConfiguration?.uri
            val split = rows.firstOrNull { it.queueItemId.toString() == failed.mediaId }
                ?.remoteUrl.isJaSplitIdentity()
            val isJa = failed.mediaMetadata.extras?.getBoolean(EXTRA_JA_LOCAL_COPY) == true &&
                (uri?.scheme == "japaneseasmr" && (uri.host == "audio" || uri.host == "split") ||
                    split && uri?.scheme == "file" && uri != failed.localConfiguration?.uri)
            val isBili = failed.mediaMetadata.extras?.getBoolean(EXTRA_BILI_LOCAL_COPY) == true &&
                uri?.scheme == "bilibili" && uri.host == "audio"
            if (!isJa && !isBili) return@withRevalidatedQueue
            val index = player.currentMediaItemIndex
            val position = player.currentPosition.coerceAtLeast(0L)
            val shouldPlay = player.playWhenReady
            player.replaceMediaItem(index, replacement)
            player.seekTo(index, position)
            player.prepare()
            player.playWhenReady = shouldPlay
            recovered = true
        }
        return recovered
    }

    internal suspend fun refreshJaArticle(article: JaArticle, rootId: Long, cleanup: Boolean): LibraryRepository.JaRefreshResult {
        val probe = library.probeJaRefresh(article.post.postId, cleanup)
        return coordinator.locked {
            val suspendedId = coordinator.ownership.suspended?.queueItemId
            val result = library.refreshJapaneseAsmrPost(article.post.postId, rootId, cleanup, article, probe) {
                suspendedId ?: state.value.queueItemId
            }
            if (result.removed > 0 || result.queueIds.isNotEmpty()) coordinator.invalidateUndo()
            if (result.queueIds.isNotEmpty()) {
                coordinator.ownership.advance(exitTrial = false)
                val rows = library.queueSnapshot()
                coordinator.ownership.revalidateSuspended(rows)
                coordinator.checkpoints.bind(rows, coordinator.ownership.protectedId(state.value.queueItemId), false, false)
                if (trialSession.value == null) withController { removeQueueMedia(result.queueIds) }
            }
            result
        }
    }

    private fun Player.removeQueueMedia(queueIds: List<Long>) {
        for (index in mediaItemCount - 1 downTo 0) {
            if (getMediaItemAt(index).mediaId.toLongOrNull() in queueIds) removeMediaItem(index)
        }
    }

    val sleepTimerState: StateFlow<SleepTimerState> = coordinator.sleepSignals.state
    val sleepRemainingMs: StateFlow<Long?> = coordinator.sleepSignals.remaining
    val sleepNoticeAtMs: StateFlow<Long?> = coordinator.sleepSignals.notice
    val channelStatus = coordinator.stereo.status
    val channelMode: StateFlow<ChannelMode> = coordinator.channelMode
    val repeatMode: StateFlow<Int> = coordinator.repeat
    val playbackSpeed: StateFlow<Float> = coordinator.speed

    init {
        if (controller != null) ready.complete(controller) else connect(context)
    }

    private fun connect(context: Context) {
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val future = MediaController.Builder(context, token).buildAsync()
        future.addListener(
            {
                try {
                    val controller = future.get()
                    controller.addListener(object : Player.Listener {
                        override fun onEvents(player: Player, events: Player.Events) {
                            publish(player)
                        }
                    })
                    ready.complete(controller)
                    publish(controller)
                } catch (error: java.util.concurrent.CancellationException) {
                    ready.completeExceptionally(error)
                } catch (error: InterruptedException) {
                    Thread.currentThread().interrupt()
                    ready.completeExceptionally(error)
                    onRemovalRejected(appContext.getString(R.string.player_error_playback))
                } catch (error: java.util.concurrent.ExecutionException) {
                    val cause = error.cause ?: error
                    ready.completeExceptionally(cause)
                    onRemovalRejected(appContext.getString(R.string.player_error_playback))
                } catch (error: Exception) {
                    ready.completeExceptionally(error)
                    onRemovalRejected(appContext.getString(R.string.player_error_playback))
                }
            },
            ContextCompat.getMainExecutor(context),
        )
    }

    fun retryPlayback() {
        scope.launch {
            withController {
                val error = state.value.phase as? PlaybackPhase.Error ?: return@withController
                if (!error.retryable || currentMediaItem == null) return@withController
                clearJaPlaybackFailure()
                resetPhase(this)
                coordinator.checkpoints.explicitPlay()
                prepare()
                play()
            }
        }
    }

    fun playOfflineFallbackIfAvailable() {
        scope.launch {
            withController {
                val id = currentMediaItem?.mediaId?.toLongOrNull() ?: return@withController
                val row = library.queueSnapshot().firstOrNull { it.queueItemId == id } ?: return@withController
                val local = withContext(Dispatchers.IO) {
                    val candidate = row.playbackTarget(appContext).local?.toString() ?: row.localUri ?: return@withContext null
                    if (!LocalAudio.hasStoredCopy(appContext, candidate)) return@withContext null
                    if (candidate.startsWith("/")) android.net.Uri.fromFile(java.io.File(candidate))
                    else android.net.Uri.parse(candidate)
                } ?: return@withController
                coordinator.locked {
                    if (library.queueSnapshot().none { it == row } || currentMediaItem?.mediaId != id.toString()) {
                        return@locked
                    }
                    val at = currentMediaItemIndex
                    val position = currentPosition.coerceAtLeast(0)
                    val item = row.toMediaItem(PlaybackTarget(local)).buildUpon().setUri(local).build()
                    clearJaPlaybackFailure()
                    resetPhase(this)
                    coordinator.checkpoints.explicitPlay()
                    replaceMediaItem(at, item)
                    seekTo(at, position)
                    prepare()
                    play()
                }
            }
        }
    }

    fun playTrial(item: RemotePlayable, sourceWorkKey: String?) {
        val trial = if (item.source == TrackSource.DLSITE) item.copy(fileKey = null) else item
        dispatch(PlaybackIntent.StartTrial(QueuePlayable.Remote(trial), sourceWorkKey, trial.title))
    }

    fun toggle() = scope.launch {
        withController {
            coordinator.controlChanged()
            when (playbackToggle(state.value.phase, playWhenReady)) {
                PlaybackToggle.PAUSE -> pause()
                PlaybackToggle.REPLAY -> {
                    coordinator.checkpoints.explicitPlay()
                    seekTo(0)
                    play()
                }
                PlaybackToggle.PLAY, PlaybackToggle.RETRY -> {
                    coordinator.checkpoints.explicitPlay()
                    if (playbackState == Player.STATE_IDLE) {
                        resetPhase(this)
                        prepare()
                    }
                    play()
                }
            }
        }
    }

    fun next() = scope.launch { withController { coordinator.controlChanged(); seekToNext() } }

    fun previous() = scope.launch { withController { coordinator.controlChanged(); seekToPrevious() } }

    fun seekTo(positionMs: Long) = scope.launch { withController { coordinator.controlChanged(); seekTo(positionMs) } }

    fun seekBack(): Job = seekByStep(forward = false)

    fun seekForward(): Job = seekByStep(forward = true)

    private fun seekByStep(forward: Boolean): Job = scope.launch {
        withController {
            if (seekStepIfAvailable(forward)) publish(this)
        }
    }

    private fun timer(action: SleepTimerCoordinator.() -> Unit) {
        scope.launch { ready.await(); coordinator.sleep?.action() }
    }

    fun startSleepTimer(totalMs: Long) = timer { minutes(totalMs) }
    fun startSleepAtTrackEnd() = timer { track() }
    fun startSleepAtChapterEnd() = timer { chapter() }
    fun cancelSleepTimer() = timer { cancel() }
    fun dismissSleepNotice() { coordinator.sleepSignals.notice.value = null }

    fun setChannelMode(mode: ChannelMode) {
        coordinator.stereo.mode = mode
        coordinator.channelMode.value = mode
    }

    fun setRepeatMode(mode: Int) = scope.launch { coordinator.changeRepeat(ready.await(), mode) }
    fun cycleRepeatMode() = scope.launch { coordinator.changeRepeat(ready.await(), null) }
    fun setPlaybackSpeed(speed: Float) = scope.launch { coordinator.changeSpeed(ready.await(), speed) }

    // FIFO admission for additive/structural edits; slow selection probes never hold this lock.
    private val editOrder = Mutex()

    internal suspend fun selectAsset(
        unavailable: () -> Unit = {}, resolve: suspend () -> PlaybackIntent?,
    ) = coordinator.revisions.selectAsset(unavailable, resolve) { intent, revision ->
        dispatch(intent, selectionRevision = revision)
    }

    fun reserveSelectionRevision(): Long = coordinator.revisions.reserve()
    internal fun isSelectionRevisionCurrent(revision: Long): Boolean = coordinator.revisions.accepts(revision)

    private fun submit(edit: QueueEdit, selectionRevision: Long? = null): Job {
        if (trialSession.value != null && !edit.allowedDuringTrial()) return scope.launch {}
        val revision = coordinator.revisions.submit(edit, selectionRevision)
        if (selectionRevision != null && !coordinator.revisions.accepts(revision)) return scope.launch {}
        return scope.launch {
            if (edit.passive) editOrder.withLock { executeEdit(edit, revision) }
            else executeEdit(edit, revision)
        }
    }

    private suspend fun executeEdit(edit: QueueEdit, revision: Long?) {
        try {
            coordinator.execute(ready.await(), edit, revision)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: com.nanahoshi.audioplayer.text.UserFacingException) {
            onRemovalRejected(appContext.resolve(error.userText))
        } catch (error: com.nanahoshi.audioplayer.data.LibraryRemovalRejected) {
            onRemovalRejected(appContext.resolve(error.userText))
        } catch (_: Exception) {
            onRemovalRejected(appContext.getString(R.string.player_error_queue_prepare))
        }
    }

    fun dispatch(intent: PlaybackIntent, selectionRevision: Long? = null): Job =
        submit(QueueEdit.Intent(intent), selectionRevision)

    fun exitTrialAndRestore(autoResume: Boolean? = null) {
        val token = coordinator.ownership.trialOwnershipToken ?: return
        submit(QueueEdit.Exit(autoResume, token, automatic = false))
    }

    internal fun naturalEnd(mediaId: String?): Job? {
        coordinator.sleep?.playbackChanged(ended = true)
        if (!isTrialMediaId(mediaId)) return null
        val token = coordinator.ownership.trialOwnershipToken ?: return null
        return submit(QueueEdit.Exit(autoResume = null, token = token, automatic = true))
    }

    fun dismissQueueUndo(token: Long) = coordinator.dismiss(token)
    fun undoLastQueueReplace(token: Long) = submit(QueueEdit.Undo(token))

    fun playTrack(track: TrackEntity): Job = if (track.id > 0) {
        submit(QueueEdit.PlaySaved(QueuePlayable.Saved(track)))
    } else scope.launch {}

    fun selectQueueOccurrence(queueItemId: Long, restartIfCurrent: Boolean = false) =
        submit(QueueEdit.Select(queueItemId, restartIfCurrent))

    fun playQueueItem(queueItemId: Long, restartIfCurrent: Boolean = false) =
        selectQueueOccurrence(queueItemId, restartIfCurrent)

    internal fun resumeVerifiedTrack(queueItemId: Long, mediaKey: String?, article: JaArticle) = scope.launch {
        coordinator.locked {
            if (state.value.queueItemId != queueItemId || !library.jaQueueMatches(article, queueItemId, mediaKey)) return@locked
            withController {
                if (currentMediaItem?.mediaId != queueItemId.toString()) return@withController
                if (playbackState == Player.STATE_IDLE) {
                    recovering(this)
                    prepare()
                }
                play()
            }
        }
    }

    fun append(tracks: List<TrackEntity>) = appendItems(tracks.map(QueuePlayable::Saved))
    fun playNext(tracks: List<TrackEntity>) = dispatch(PlaybackIntent.InsertNext(tracks.map(QueuePlayable::Saved)))
    fun clearQueue() = replaceAndPlay(emptyList())

    fun replaceAndPlayItems(items: List<QueuePlayable>, startIndex: Int = 0, startPositionMs: Long = -1L) =
        dispatch(PlaybackIntent.ReplaceContext(items, startIndex, explicitPositionMs = startPositionMs.takeIf { it >= 0 }))

    fun appendItems(items: List<QueuePlayable>) = dispatch(PlaybackIntent.AppendToQueue(items))

    internal fun playStored(request: StoredAudioRequest) = playStoredAudio(request)

    internal fun playStoredAudio(request: StoredAudioRequest): Job {
        val revision = reserveSelectionRevision()
        return scope.launch {
            val item = resolveStoredAudioPlayable(appContext, library, request) ?: run {
                if (coordinator.revisions.accepts(revision)) {
                    onRemovalRejected(appContext.getString(R.string.player_error_missing_audio_address))
                }
                return@launch
            }
            dispatch(PlaybackIntent.PlaySingleNext(item), selectionRevision = revision)
        }
    }

    fun replaceAndPlayRemote(items: List<RemotePlayable>, startIndex: Int = 0) =
        dispatch(PlaybackIntent.ReplaceContext(items.map(QueuePlayable::Remote), startIndex))

    fun replaceAndPlay(tracks: List<TrackEntity>, startIndex: Int = 0) =
        dispatch(PlaybackIntent.ReplaceContext(tracks.map(QueuePlayable::Saved), startIndex))

    fun move(from: Int, to: Int) = submit(QueueEdit.Move(from, to))

    @Suppress("UNUSED_PARAMETER")
    fun remove(index: Int, queueItemId: Long) = submit(QueueEdit.Remove(queueItemId))

    fun publishNow() = scope.launch { withController { publish(this) } }

    fun deleteTrack(trackId: Long) = removeFromLibrary(listOf(trackId), emptyList())

    fun removeFromLibrary(
        trackIds: List<Long>,
        folderIds: List<Long>,
        fileIds: List<Long> = emptyList(),
    ) = submit(QueueEdit.Delete(trackIds, folderIds, fileIds))

    private suspend fun withController(block: suspend Player.() -> Unit) {
        val controller = ready.await()
        withContext(Dispatchers.Main.immediate) { controller.block() }
    }

    /** 服务恢复与队列操作共用同一把锁：恢复应用不会覆盖抢先发生的用户队列操作。 */
    internal suspend fun <T> withQueueLock(block: suspend () -> T): T = coordinator.locked { block() }

    private fun publish(player: Player) {
        val metadata = player.mediaMetadata
        val duration = player.duration.takeIf { it > 0 } ?: 0L
        val id = player.currentMediaItem?.mediaId
        val phase = reducePlaybackPhase(
            hasMedia = player.mediaItemCount > 0,
            playbackState = player.playbackState,
            playWhenReady = player.playWhenReady,
            isPlaying = player.isPlaying,
            hasBeenReady = id != null && readyId == id,
            suppressed = player.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE,
            recovering = id != null && recoveringId == id,
            error = terminal?.takeIf { it.first == id }?.second,
        )
        _state.value = PlayerUiState(
            phase = phase,
            playWhenReady = player.playWhenReady,
            queueItemId = player.currentMediaItem?.mediaId?.toLongOrNull() ?: -1L,
            title = metadata.title?.toString().orEmpty(),
            artist = metadata.artist?.toString().orEmpty(),
            coverUri = metadata.artworkUri?.toString(),
            isPlaying = player.isPlaying,
            positionMs = player.currentPosition.coerceAtLeast(0L),
            durationMs = duration,
            hasMedia = player.mediaItemCount > 0,
            canSeekBack = player.isCommandAvailable(Player.COMMAND_SEEK_BACK),
            canSeekForward = player.isCommandAvailable(Player.COMMAND_SEEK_FORWARD),
        )
    }
}
