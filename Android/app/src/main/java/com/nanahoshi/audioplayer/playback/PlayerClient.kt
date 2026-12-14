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
import com.nanahoshi.audioplayer.data.BedtimeAnchor
import com.nanahoshi.audioplayer.data.BedtimeAnchorStore
import com.nanahoshi.audioplayer.data.ContentIdentity
import com.nanahoshi.audioplayer.data.ContentIdentityResolver
import com.nanahoshi.audioplayer.data.anchorKey
import com.nanahoshi.audioplayer.data.storedIdentity
import com.nanahoshi.audioplayer.data.playable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.CancellationException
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

internal enum class SeekOrPlayResult { PERFORMED, UNAVAILABLE, SUPERSEDED }

class PlayerClient internal constructor(
    context: Context,
    private val library: LibraryRepository,
    privacy: PrivacyPreferences = PrivacyPreferences(context),
    progress: ListeningProgressRepository = ListeningProgressRepository(library.db.history(), privacy),
    controller: Player?,
    private val bedtimeAnchorStore: BedtimeAnchorStore = BedtimeAnchorStore(context),
    private val contentResolver: ContentIdentityResolver = ContentIdentityResolver(context, library.db),
    private val onRemovalRejected: (String) -> Unit = {},
) {
    constructor(
        context: Context, library: LibraryRepository, privacy: PrivacyPreferences = PrivacyPreferences(context),
        progress: ListeningProgressRepository = ListeningProgressRepository(library.db.history(), privacy),
        bedtimeAnchorStore: BedtimeAnchorStore = BedtimeAnchorStore(context),
        contentResolver: ContentIdentityResolver = ContentIdentityResolver(context, library.db),
        onRemovalRejected: (String) -> Unit = {},
    ) : this(context, library, privacy, progress, null, bedtimeAnchorStore, contentResolver, onRemovalRejected)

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
    private val _queueSheetVisible = MutableStateFlow(false)
    val queueSheetVisible: StateFlow<Boolean> = _queueSheetVisible

    fun setQueueSheetVisible(visible: Boolean) { _queueSheetVisible.value = visible }
    private var recoveringId: String? = null
    private var terminal: Pair<String, PlaybackPhase.Error>? = null
    private var readyId: String? = null

    internal val hiddenEntries = com.nanahoshi.audioplayer.data.HiddenWorkEntriesRepository(library.db, contentResolver)
    private val recoveryLibrary = PlaybackFailureRecoveryLibrary(appContext, library, contentResolver, hiddenEntries)
    private val recovery = PlaybackFailureRecoveryState()
    val recoveryPlan = recovery.plan

    fun dismissRecoveryPlan() { recovery.reset() }
    fun retryCurrentItem() = retryPlayback()

    /** Call only after explicit selection (and version confirmation for AltSourceTrack). */
    fun applyRecoveryOption(option: PlaybackRecoveryOption) {
        val plan = recoveryPlan.value
        fun notice(res: Int) = onRemovalRejected(appContext.getString(res))
        fun unavailable() = notice(R.string.player_recovery_option_unavailable)
        if (plan == null || plan.options.none { it === option }) return unavailable()
        if (option is PlaybackRecoveryOption.OpenWorkDetails) {
            dismissRecoveryPlan()
            return // Navigation belongs to the screen.
        }
        val id = terminal?.first?.toLongOrNull() ?: return unavailable()
        val revision = reserveSelectionRevision()
        val expectedGeneration = recovery.currentGeneration()
        scope.launch {
            try {
                val player = ready.await()
                fun current() = recoveryPlan.value === plan && isSelectionRevisionCurrent(revision) &&
                    player.currentMediaItem?.mediaId == id.toString() && trialSession.value == null
                val track = withContext(Dispatchers.IO) {
                    val fresh = recoveryLibrary.resolve(id, plan.failingUri)
                    if (fresh?.trackId != plan.trackId || fresh.workId != plan.workId || option !in fresh.options) {
                        return@withContext null
                    }
                    val target = when (option) {
                        is PlaybackRecoveryOption.LocalCopy -> option.trackId
                        is PlaybackRecoveryOption.AltSourceTrack -> option.trackId
                        else -> return@withContext null
                    }
                    library.db.tracks().getById(target)
                }
                if (!current()) return@launch
                if (track == null) {
                    dismissRecoveryPlan()
                    return@launch unavailable()
                }
                val local = option as? PlaybackRecoveryOption.LocalCopy
                val position = if (local?.trackId == plan.trackId) player.currentPosition.coerceAtLeast(0L) else 0L
                val intent = PlaybackIntent.PlayAtPosition(QueuePlayable.Saved(track), position)
                coordinator.execute(
                    player, QueueEdit.Intent(intent), revision, option, stillCurrent = ::current,
                    recoveryValid = { recovery.matches(expectedGeneration) },
                )
                if (!isSelectionRevisionCurrent(revision)) return@launch
                val selected = player.currentMediaItem?.mediaId?.toLongOrNull()
                val row = library.queueSnapshot().firstOrNull { it.queueItemId == selected }
                if (!isSelectionRevisionCurrent(revision) || player.currentMediaItem?.mediaId != selected.toString()) {
                    return@launch
                }
                if (row?.trackId != track.id) return@launch unavailable()
                if (recoveryPlan.value === plan) resetPhase(player)
                if (option is PlaybackRecoveryOption.AltSourceTrack) notice(R.string.player_recovery_switched_version)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                unavailable()
            }
        }
    }

    internal fun recovering(player: Player) {
        dismissRecoveryPlan()
        recoveringId = player.currentMediaItem?.mediaId
        terminal = null
        publish(player)
    }

    internal fun failed(player: Player, message: String, retryable: Boolean, offline: Boolean) {
        recoveringId = null
        val item = player.currentMediaItem
        val request = recovery.reset(item?.mediaId)
        val id = item?.mediaId ?: return
        terminal = id to PlaybackPhase.Error(message, retryable, offline)
        publish(player)
        val queueId = id.toLongOrNull() ?: return
        val uri = item.localConfiguration?.uri?.toString()
        scope.launch {
            val plan = withContext(Dispatchers.IO) { recoveryLibrary.resolve(queueId, uri) } ?: return@launch
            if (terminal?.first == id && plan.options.isNotEmpty()) {
                recovery.publish(request, player.currentMediaItem?.mediaId, plan)
            }
        }
    }

    internal fun resetPhase(player: Player) {
        dismissRecoveryPlan()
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

    val abLoopState: StateFlow<AbLoopState> = coordinator.abLoopSignals.state
    val bedtimeAnchor: StateFlow<BedtimeAnchor?> = bedtimeAnchorStore.anchor
    val sleepTimerState: StateFlow<SleepTimerState> = coordinator.sleepSignals.state
    val sleepRemainingMs: StateFlow<Long?> = coordinator.sleepSignals.remaining
    val sleepNoticeAtMs: StateFlow<Long?> = coordinator.sleepSignals.notice
    val channelStatus = coordinator.stereo.status
    internal val tuningPreferences by lazy { PlaybackTuningPreferences(appContext) }
    val playbackTuning get() = tuningPreferences.state
    fun setLoudnessBoostEnabled(value: Boolean) = tuningPreferences.setLoudnessBoostEnabled(value)
    fun setLoudnessBoostLevelMb(value: Int) = tuningPreferences.setLoudnessBoostLevelMb(value)
    fun setPauseRewindEnabled(value: Boolean) = tuningPreferences.setPauseRewindEnabled(value)
    fun setPauseRewindSeconds(value: Int) = tuningPreferences.setPauseRewindSeconds(value)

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
        reserveSelectionRevision()
        dismissRecoveryPlan()
        scope.launch {
            withController {
                coordinator.locked {
                    val error = state.value.phase as? PlaybackPhase.Error ?: return@locked
                    if (!error.retryable || currentMediaItem == null) return@locked
                    clearJaPlaybackFailure()
                    resetPhase(this)
                    coordinator.checkpoints.explicitPlay()
                    prepare()
                    play()
                }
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
                    if (sameLocalReference(local.toString(), currentMediaItem?.localConfiguration?.uri?.toString())) {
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
            when (val action = playbackToggle(state.value.phase, playWhenReady)) {
                PlaybackToggle.PAUSE -> pause()
                PlaybackToggle.REPLAY -> {
                    coordinator.checkpoints.explicitPlay()
                    seekTo(0)
                    play()
                }
                PlaybackToggle.PLAY, PlaybackToggle.RETRY -> {
                    if (action == PlaybackToggle.RETRY) {
                        reserveSelectionRevision()
                        dismissRecoveryPlan()
                    }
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

    fun next(): Job {
        reserveSelectionRevision()
        dismissRecoveryPlan()
        return scope.launch {
            withController {
                coordinator.locked {
                    coordinator.controlChanged()
                    seekToNext()
                }
            }
        }
    }

    fun previous(): Job {
        reserveSelectionRevision()
        dismissRecoveryPlan()
        return scope.launch {
            withController {
                coordinator.locked {
                    coordinator.controlChanged()
                    seekToPrevious()
                }
            }
        }
    }

    fun seekTo(positionMs: Long, clearLoopIfOutside: Boolean = false) = scope.launch {
        withController {
            coordinator.controlChanged()
            if (clearLoopIfOutside) coordinator.abLoop?.clearIfOutside(positionMs)
            seekTo(positionMs)
        }
    }

    fun seekBack(): Job = seekByStep(forward = false)

    fun seekForward(): Job = seekByStep(forward = true)

    private fun seekByStep(forward: Boolean): Job = scope.launch {
        withController {
            if (seekStepIfAvailable(forward)) publish(this)
        }
    }

    private fun loop(action: AbLoopCoordinator.() -> Unit) {
        scope.launch { ready.await(); coordinator.abLoop?.action() }
    }

    fun markAbLoopPoint() = loop { markPoint() }
    fun setAbLoopA(positionMs: Long? = null) = loop { setPointA(positionMs) }
    fun setAbLoopB(positionMs: Long? = null) = loop { setPointB(positionMs) }
    fun setAbLoopRange(startMs: Long, endMs: Long) = loop { setRange(startMs, endMs) }
    fun clearAbLoop() = loop { clear() }

    fun dismissBedtimeAnchorBanner() {
        bedtimeAnchorStore.dismissBanner()
        dismissSleepNotice()
    }

    /** Reserve before reading Room so a newer selection wins during either lookup. */
    internal suspend fun seekOrPlayAt(
        positionMs: Long,
        matches: (ContentIdentity) -> Boolean,
        allowed: suspend () -> Boolean = { true },
        resolve: suspend () -> QueuePlayable?,
    ): SeekOrPlayResult = withContext(Dispatchers.Main.immediate) {
        val revision = reserveSelectionRevision()
        val controller = ready.await()
        val available = allowed()
        if (!isSelectionRevisionCurrent(revision)) return@withContext SeekOrPlayResult.SUPERSEDED
        if (!available) return@withContext SeekOrPlayResult.UNAVAILABLE
        val id = controller.currentMediaItem?.mediaId?.toLongOrNull()
        if (id != null && coordinator.ownership.trialOwnershipToken == null) {
            val row = library.queueSnapshot().firstOrNull { it.queueItemId == id }
            if (!isSelectionRevisionCurrent(revision)) return@withContext SeekOrPlayResult.SUPERSEDED
            if (row != null && ContentIdentity.resolve(row)?.let(matches) == true &&
                coordinator.ownership.trialOwnershipToken == null && controller.currentMediaItem?.mediaId == id.toString()
            ) {
                coordinator.controlChanged()
                coordinator.abLoop?.clearIfOutside(positionMs)
                controller.seekTo(positionMs)
                return@withContext SeekOrPlayResult.PERFORMED
            }
        }
        val target = withContext(Dispatchers.IO) { resolve() }
        if (!isSelectionRevisionCurrent(revision)) return@withContext SeekOrPlayResult.SUPERSEDED
        if (target == null) return@withContext SeekOrPlayResult.UNAVAILABLE
        dispatch(PlaybackIntent.PlayAtPosition(target, positionMs), selectionRevision = revision)
        SeekOrPlayResult.PERFORMED
    }

    private suspend fun resolveAnchor(anchor: BedtimeAnchor): ContentIdentity? {
        fun matches(id: ContentIdentity) = anchorKey(id.contentKey) == anchor.contentKey
        library.queueSnapshot().mapNotNull { ContentIdentity.resolve(it) }.firstOrNull(::matches)?.let { return it }
        if (!anchor.contentKey.startsWith("digest:") && !anchor.workKey.startsWith("digest:")) {
            return storedIdentity(anchor.contentKey, anchor.workKey)
        }
        return contentResolver.resolveTracks(library.db.tracks().observeAll().first()).values.firstOrNull(::matches)
    }

    fun restoreBedtimeAnchor() {
        val anchor = bedtimeAnchor.value ?: return onRemovalRejected(
            appContext.getString(R.string.player_bedtime_anchor_unavailable),
        )
        scope.launch {
            val restored = try {
                seekOrPlayAt(anchor.positionMs, { anchorKey(it.contentKey) == anchor.contentKey }) {
                    resolveAnchor(anchor)?.let { contentResolver.playable(it) }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                SeekOrPlayResult.UNAVAILABLE
            }
            val message = when (restored) {
                SeekOrPlayResult.PERFORMED -> {
                    if (bedtimeAnchor.value == anchor) dismissBedtimeAnchorBanner()
                    R.string.player_bedtime_anchor_restored
                }
                SeekOrPlayResult.UNAVAILABLE -> R.string.player_bedtime_anchor_unavailable
                SeekOrPlayResult.SUPERSEDED -> return@launch
            }
            onRemovalRejected(appContext.getString(message))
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

    fun reorder(orderedIds: List<Long>): Job = submit(QueueEdit.Reorder(orderedIds))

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
        recovery.trackChanged(id)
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
