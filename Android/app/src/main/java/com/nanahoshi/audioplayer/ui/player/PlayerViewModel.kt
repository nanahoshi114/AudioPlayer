package com.nanahoshi.audioplayer.ui.player

import com.nanahoshi.audioplayer.playback.TrialSessionState
import com.nanahoshi.audioplayer.playback.SubtitleDisplayMode
import com.nanahoshi.audioplayer.playback.SubtitleCue
import com.nanahoshi.audioplayer.playback.line
import com.nanahoshi.audioplayer.playback.resolveCueEndMs
import com.nanahoshi.audioplayer.playback.ChannelMode
import com.nanahoshi.audioplayer.playback.textAt
import com.nanahoshi.audioplayer.data.WorkReturnTarget
import com.nanahoshi.audioplayer.data.workReturnTarget
import androidx.room.withTransaction
import com.nanahoshi.audioplayer.data.CollectionTarget
import com.nanahoshi.audioplayer.data.CollectionTargetKind
import android.app.Application
import com.nanahoshi.audioplayer.data.ConfirmedSubtitlePlan
import com.nanahoshi.audioplayer.data.ContentIdentity
import com.nanahoshi.audioplayer.data.SubtitlePrepReadiness
import kotlinx.coroutines.flow.MutableStateFlow
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.nanahoshi.audioplayer.R
import com.nanahoshi.audioplayer.data.SubtitleLibraryHit
import com.nanahoshi.audioplayer.data.DlsiteDownloadMode
import com.nanahoshi.audioplayer.data.LocalAudio
import com.nanahoshi.audioplayer.data.SplitPreview
import com.nanahoshi.audioplayer.data.SplitTaskState
import com.nanahoshi.audioplayer.data.SubtitleTask
import com.nanahoshi.audioplayer.data.SubtitleTaskStopped
import com.nanahoshi.audioplayer.data.TaskKey
import com.nanahoshi.audioplayer.data.TaskProgressSnapshot
import com.nanahoshi.audioplayer.data.TrackSource
import com.nanahoshi.audioplayer.data.WhisperStart
import com.nanahoshi.audioplayer.data.WhisperExecutionAuthorization
import com.nanahoshi.audioplayer.data.executionContentKey
import com.nanahoshi.audioplayer.data.hasUnresolvedAsmrIdentity
import com.nanahoshi.audioplayer.data.db.QueuedTrack
import com.nanahoshi.audioplayer.data.db.TrackEntity
import com.nanahoshi.audioplayer.data.db.WhisperJobEntity
import com.nanahoshi.audioplayer.data.effectiveWhisperBase
import com.nanahoshi.audioplayer.data.isLocalNetworkAddress
import com.nanahoshi.audioplayer.data.WHISPER_MODEL_GEMINI
import com.nanahoshi.audioplayer.data.geminiWhisperEndpoint
import com.nanahoshi.audioplayer.data.matchesActiveWhisper
import com.nanahoshi.audioplayer.data.matchesFailedWhisper
import com.nanahoshi.audioplayer.graph
import com.nanahoshi.audioplayer.japaneseasmr.JaChapter
import com.nanahoshi.audioplayer.japaneseasmr.JaChapterResolver
import com.nanahoshi.audioplayer.playback.LoadedSubtitles
import com.nanahoshi.audioplayer.playback.PlayingBiliCollection
import com.nanahoshi.audioplayer.playback.PlayingBiliVideo
import com.nanahoshi.audioplayer.playback.SubtitleLanguageDelete
import com.nanahoshi.audioplayer.playback.SubtitleLanguageDeleteResult
import com.nanahoshi.audioplayer.playback.biliVideoId
import com.nanahoshi.audioplayer.ui.components.ChapterSplitUiController
import com.nanahoshi.audioplayer.ui.components.SubtitlePickerActions
import com.nanahoshi.audioplayer.ui.components.subtitlePickerActions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerViewModel(app: Application) : AndroidViewModel(app) {
    private data class WhisperMatches(
        val queueItemId: Long,
        val active: WhisperJobEntity?,
        val failed: WhisperJobEntity?,
    )

    private data class ChapterMatches(
        val queueItemId: Long,
        val chapters: List<JaChapter>,
    )

    private val graph = app.graph()

    suspend fun searchLibrarySubtitles(query: String, workFolderId: Long? = null): List<SubtitleLibraryHit> =
        graph.subtitleSearch.search(query, workFolderId)

    fun jumpToSubtitleHit(hit: SubtitleLibraryHit) {
        graph.launchGuarded(viewModelScope, R.string.player_subtitle_search_unavailable) {
            if (!graph.subtitleSearch.jumpToHit(hit)) graph.show(R.string.player_subtitle_search_unavailable)
        }
    }

    val state = graph.player.state
    val queue = graph.library.observeQueue()
    val client = graph.player
    val abLoopState = client.abLoopState
    val bedtimeAnchor = client.bedtimeAnchor
    fun markAbLoopPoint() = client.markAbLoopPoint()
    fun setAbLoopA() = client.setAbLoopA()
    fun setAbLoopB() = client.setAbLoopB()
    fun setAbLoopRange(startMs: Long, endMs: Long) = client.setAbLoopRange(startMs, endMs)
    fun clearAbLoop() = client.clearAbLoop()
    fun dismissBedtimeAnchorBanner() = client.dismissBedtimeAnchorBanner()
    fun restoreBedtimeAnchor() = client.restoreBedtimeAnchor()
    val trialSession: StateFlow<TrialSessionState?> = client.trialSession
    private val readiness = MutableStateFlow<SubtitlePrepReadiness?>(null)
    val subtitlePrepReadiness: StateFlow<SubtitlePrepReadiness?> = readiness
    private val pending = MutableStateFlow<ConfirmedSubtitlePlan?>(null)
    val pendingSubtitlePlan: StateFlow<ConfirmedSubtitlePlan?> = pending
    private val wrongTarget = MutableStateFlow<ConfirmedSubtitlePlan?>(null)
    val wrongTargetPrompt: StateFlow<ConfirmedSubtitlePlan?> = wrongTarget
    private data class PrepRequest(
        val row: QueuedTrack,
        val translate: Boolean,
        val forceRegenerate: Boolean,
        val geminiModel: String?,
    )

    private var frozen: PrepRequest? = null
    private var inspection: Job? = null
    private var executing = false

    val recoveryPlan = client.recoveryPlan
    fun applyRecoveryOption(option: com.nanahoshi.audioplayer.playback.PlaybackRecoveryOption) =
        client.applyRecoveryOption(option)
    fun dismissRecoveryPlan() = client.dismissRecoveryPlan()
    fun retryCurrentItem() = client.retryCurrentItem()
    fun retryPlayback() = client.retryPlayback()
    fun playOfflineFallback() = client.playOfflineFallbackIfAvailable()
    fun exitTrial() { client.exitTrialAndRestore() }

    private val currentQueueItemId = state.map { it.queueItemId }.distinctUntilChanged()
    private val collectionTracker = PlayingBiliCollection(
        viewModelScope,
        combine(currentQueueItemId, queue, graph.credentials.biliSession) { id, rows, session ->
            PlayingBiliVideo(rows.firstOrNull { it.queueItemId == id }.biliVideoId(), id, session)
        },
        graph.bilibili.videoCollections,
    ) { bvid -> graph.bilibili.videoDetails(bvid).collection }
    internal val collectionLink = collectionTracker.link
    internal val subtitles = graph.currentSubtitles.state
    internal val subtitleSelection = graph.currentSubtitles.selection
    internal val translationJobs = graph.translator.jobs
    val taskProgress: StateFlow<Map<TaskKey, TaskProgressSnapshot>> = graph.taskProgress.snapshots

    private val currentTrackFlow = combine(currentQueueItemId, queue) { id, rows ->
        rows.firstOrNull { it.queueItemId == id }?.copy(position = 0)
    }.distinctUntilChanged()
    private val display = graph.subtitleDisplay
    private val sharing = SharingStarted.WhileSubscribed(5_000)
    val subtitleDisplayMode = subtitleSelection.map { it.displayMode }
        .stateIn(viewModelScope, sharing, subtitleSelection.value.displayMode)
    fun setSubtitleDisplayMode(mode: SubtitleDisplayMode) =
        graph.currentSubtitles.setDisplayMode(state.value.queueItemId, mode)
    fun cycleSubtitleDisplayMode() {
        val modes = SubtitleDisplayMode.entries
        setSubtitleDisplayMode(modes[(subtitleSelection.value.displayMode.ordinal + 1) % modes.size])
    }

    val subtitleOffsetMs = combine(currentQueueItemId, subtitles) { id, snapshot ->
        snapshot.forItem(id)?.appliedOffsetMs ?: 0L
    }.stateIn(viewModelScope, sharing, 0L)
    fun adjustSubtitleOffset(deltaMs: Long) = graph.currentSubtitles.nudgeOffset(state.value.queueItemId, deltaMs)
    fun resetSubtitleOffset() = graph.currentSubtitles.resetOffset(state.value.queueItemId)
    val readerFontScale = display.readerFontScale
    val readerLineSpacing = display.readerLineSpacing
    fun setReaderFontScale(scale: Float) = display.setReaderFontScale(scale)
    fun setReaderLineSpacing(scale: Float) = display.setReaderLineSpacing(scale)

    fun deleteOriginalSubtitle() = deleteReaderLanguage(SubtitleLanguageDelete.ORIGINAL)
    fun deleteTranslatedSubtitle() = deleteReaderLanguage(SubtitleLanguageDelete.CHINESE)
    private fun deleteReaderLanguage(language: SubtitleLanguageDelete) {
        val loaded = subtitles.value.forItem(state.value.queueItemId) ?: return
        if (trialSession.value != null || loaded.disabledByUser) return
        if (loaded.generatedFingerprint == null &&
            (language != SubtitleLanguageDelete.CHINESE || loaded.overlayOutputName == null)) return
        deleteSubtitleLanguage(loaded.generatedFingerprint, loaded.overlayOutputName, language)
    }

    fun unbindSubtitle() {
        val id = state.value.queueItemId
        if (trialSession.value != null || subtitles.value.forItem(id)?.hasManualBinding != true) return
        viewModelScope.launch {
            val row = currentRow() ?: return@launch
            if (row.queueItemId == id && state.value.queueItemId == id) row.trackId?.let(::clearSubtitleBinding)
        }
    }

    fun regenerateSubtitle(translate: Boolean = false) {
        val id = state.value.queueItemId
        if (id > 0 && trialSession.value == null && subtitles.value.forItem(id)?.disabledByUser == false) {
            openSubtitlePrep(translate, forceRegenerate = true)
        }
    }

    val desktopSubtitlesEnabled = display.desktop.map { it.enabled }
        .stateIn(viewModelScope, SharingStarted.Eagerly, display.desktop.value.enabled)

    /** False means the caller must request overlay access and retry after returning. */
    fun setDesktopSubtitlesEnabled(enabled: Boolean): Boolean {
        val allowed = !enabled || android.provider.Settings.canDrawOverlays(getApplication<Application>())
        display.enableDesktop(enabled && allowed)
        return allowed
    }

    val desktopLocked = display.desktop.map { it.locked }.stateIn(viewModelScope, sharing, display.desktop.value.locked)
    val desktopLockExplanation = R.string.desktop_lock_explanation
    val showDesktopUnlockHint = combine(display.desktop, display.unlockHintDismissed) { desktop, dismissed ->
        desktop.showUnlockHint && !dismissed
    }.stateIn(viewModelScope, sharing, false)
    fun setDesktopLocked(locked: Boolean) = display.lockDesktop(locked)
    fun unlockDesktop() = display.unlockDesktop()
    fun dismissDesktopUnlockHint() { display.unlockHintDismissed.value = true }

    val playbackTuning = client.playbackTuning
    fun setLoudnessBoostEnabled(value: Boolean) = client.setLoudnessBoostEnabled(value)
    fun setLoudnessBoostLevelMb(value: Int) = client.setLoudnessBoostLevelMb(value)
    fun setPauseRewindEnabled(value: Boolean) = client.setPauseRewindEnabled(value)
    fun setPauseRewindSeconds(value: Int) = client.setPauseRewindSeconds(value)

    val channelMode = client.channelMode
    val channelStatus = client.channelStatus
    fun setChannelMode(mode: ChannelMode) = client.setChannelMode(mode)
    val repeatMode = client.repeatMode
    fun cycleRepeatMode() = client.cycleRepeatMode()
    fun setRepeatMode(mode: Int) = client.setRepeatMode(mode)
    val playbackSpeed = client.playbackSpeed
    fun setPlaybackSpeed(speed: Float) = client.setPlaybackSpeed(speed)
    val sleepTimerState = client.sleepTimerState
    fun startSleepMinutes(minutes: Int) = client.startSleepTimer(minutes * 60_000L)
    fun startSleepAtTrackEnd() = client.startSleepAtTrackEnd()
    fun startSleepAtChapterEnd() = client.startSleepAtChapterEnd()
    fun cancelSleepTimer() = client.cancelSleepTimer()

    val currentContentKey: StateFlow<String?> = currentTrackFlow.map { row ->
        row?.let { ContentIdentity.resolve(it) }?.contentKey
    }.stateIn(viewModelScope, sharing, null)

    val isCurrentFavorite: StateFlow<Boolean> = combine(currentTrackFlow, graph.collectionsRepository.favorites) { row, rows ->
        val id = row?.let { ContentIdentity.resolve(it) } ?: return@combine false
        rows.any { it.targetKind == CollectionTargetKind.TRACK.name && it.targetKey == id.contentKey }
    }.stateIn(viewModelScope, sharing, false)

    val isCurrentWatchLater: StateFlow<Boolean> = combine(currentTrackFlow, graph.collectionsRepository.watchLater) { row, rows ->
        val id = row?.let { ContentIdentity.resolve(it) } ?: return@combine false
        rows.any { it.targetKind == CollectionTargetKind.TRACK.name && it.targetKey == id.contentKey }
    }.stateIn(viewModelScope, sharing, false)

    val bookmarksForCurrentItem = combine(currentTrackFlow, graph.bookmarks.bookmarks) { row, bookmarks ->
        val key = row?.let { ContentIdentity.resolve(it) }?.contentKey
        bookmarks.filter { it.contentKey == key }
    }.stateIn(viewModelScope, sharing, emptyList())

    private val workReturnMatches = combine(currentTrackFlow, graph.db.invalidationTracker.createFlow(
        "folders", "tracks", "japaneseasmr_posts",
    )) { row, _ -> row }.mapLatest<QueuedTrack?, Pair<Long, WorkReturnTarget?>?> { row ->
        row?.let { it.queueItemId to graph.library.workReturnTarget(it) }
    }.flowOn(Dispatchers.IO).shareIn(viewModelScope, sharing, replay = 1)

    val workReturnTarget: StateFlow<WorkReturnTarget?> = combine(currentQueueItemId, workReturnMatches) { id, matches ->
        matches?.takeIf { it.first == id }?.second
    }.stateIn(viewModelScope, sharing, null)

    fun showMessage(@androidx.annotation.StringRes messageRes: Int) {
        graph.show(messageRes)
    }

    fun deleteBookmark(id: Long) {
        graph.launchGuarded(viewModelScope, R.string.playlist_operation_failed) {
            graph.bookmarks.delete(id)
        }
    }

    fun jumpToBookmark(bookmark: com.nanahoshi.audioplayer.data.db.UserBookmarkEntity) {
        graph.launchGuarded(viewModelScope, R.string.playlist_operation_failed) {
            val liveId = state.value.queueItemId
            val row = currentRow()
            if (trialSession.value == null && liveId > 0L && row != null && row.queueItemId == liveId &&
                ContentIdentity.resolve(row)?.contentKey == bookmark.contentKey) {
                client.seekTo(bookmark.positionMs, clearLoopIfOutside = true)
            } else {
                graph.bookmarks.jump(bookmark)
            }
        }
    }

    fun addBookmark(note: String = "", withSubtitleExcerpt: Boolean = true, expectedContentKey: String? = null) {
        val snapshot = state.value
        if (trialSession.value != null || snapshot.queueItemId <= 0) return
        val excerpt = if (withSubtitleExcerpt) subtitles.value.forItem(snapshot.queueItemId)?.cues
            ?.textAt(snapshot.positionMs)?.takeIf { it.isNotBlank() } else null
        graph.launchGuarded(viewModelScope, R.string.playlist_operation_failed) {
            val row = currentRow() ?: return@launchGuarded
            if (row.queueItemId != snapshot.queueItemId || state.value.queueItemId != snapshot.queueItemId ||
                trialSession.value != null) return@launchGuarded
            if (expectedContentKey != null && ContentIdentity.resolve(row)?.contentKey != expectedContentKey) {
                return@launchGuarded
            }
            if (graph.bookmarks.add(row, snapshot.positionMs, note, excerpt) != null) {
                graph.show(R.string.player_bookmark_added)
            }
        }
    }

    fun editBookmark(id: Long, note: String) {
        graph.launchGuarded(viewModelScope, R.string.playlist_operation_failed) {
            graph.bookmarks.edit(id, note)
            graph.show(R.string.player_bookmark_updated)
        }
    }

    suspend fun exportCurrentBookmarksText(headerTitle: String? = null): String {
        if (trialSession.value != null) return ""
        val key = currentRow()?.let { ContentIdentity.resolve(it) }?.contentKey ?: return ""
        return graph.bookmarks.exportPlainText(graph.db.history().bookmarksFor(key), headerTitle)
    }

    fun addSubtitleClipBookmark(
        expectedContentKey: String, cues: List<SubtitleCue>, displayMode: SubtitleDisplayMode, note: String = "",
    ) {
        if (cues.isEmpty()) return
        val ordered = cues.sortedBy { it.startMs }
        val start = ordered.first().startMs.coerceAtLeast(0)
        val rawEnd = ordered.maxOf { it.endMs }
        val resolvedEnd = resolveCueEndMs(rawEnd, start, state.value.durationMs)
        val excerpt = buildString {
            for (cue in ordered) {
                if (length >= 600) break
                if (isNotEmpty()) append('\n')
                append(cue.line(displayMode).take(600 - length))
            }
            if (lastOrNull()?.isHighSurrogate() == true) deleteCharAt(lastIndex)
        }.trim()
        addBookmarkAt(expectedContentKey, start, excerpt, note, endPositionMs = resolvedEnd)
    }

    fun addBookmarkAt(
        expectedContentKey: String, positionMs: Long, subtitleExcerpt: String?, note: String = "",
        endPositionMs: Long? = null,
    ) {
        val origin = state.value.queueItemId
        if (origin <= 0 || trialSession.value != null || expectedContentKey.isBlank()) return
        graph.launchGuarded(viewModelScope, R.string.playlist_operation_failed) {
            var added = false
            graph.db.withTransaction {
                val row = graph.db.queue().snapshot().singleOrNull { it.queueItemId == origin } ?: return@withTransaction
                if (state.value.queueItemId != origin || trialSession.value != null ||
                    ContentIdentity.resolve(row)?.contentKey != expectedContentKey) return@withTransaction
                added = graph.bookmarks.add(row, positionMs.coerceAtLeast(0), note, subtitleExcerpt, endPositionMs) != null
            }
            if (added) graph.show(if (endPositionMs != null && endPositionMs != Long.MAX_VALUE &&
                endPositionMs > positionMs.coerceAtLeast(0))
                R.string.player_bookmark_clip_added else R.string.player_bookmark_added)
        }
    }

    private val whisperSharing = SharingStarted.WhileSubscribed(replayExpirationMillis = 0)
    private val whisperMatches = combine(currentTrackFlow, subtitles, graph.whisper.observe(), ::Triple)
        .mapLatest { (row, subtitleState, jobs) ->
            if (row == null || jobs.isEmpty()) return@mapLatest null
            val targets = graph.whisper.resolveReadOnlyMatchTargets(row, subtitleState.loaded, subtitleState.queueItemId)
            WhisperMatches(
                queueItemId = row.queueItemId,
                active = jobs.firstOrNull { matchesActiveWhisper(it, targets) },
                failed = jobs.firstOrNull { matchesFailedWhisper(it, targets) },
            )
        }.flowOn(Dispatchers.IO).shareIn(viewModelScope, whisperSharing, replay = 1)

    val activeWhisperJob: StateFlow<WhisperJobEntity?> = combine(currentQueueItemId, whisperMatches) { id, matches ->
        matches?.takeIf { it.queueItemId == id }?.active
    }.stateIn(viewModelScope, whisperSharing, null)
    val failedWhisperJob: StateFlow<WhisperJobEntity?> = combine(currentQueueItemId, whisperMatches) { id, matches ->
        matches?.takeIf { it.queueItemId == id }?.failed
    }.stateIn(viewModelScope, whisperSharing, null)

    private val chapterResolver = JaChapterResolver(graph.db, graph.japaneseAsmr, app)
    private val chapterUpdates = graph.db.invalidationTracker.createFlow(
        "japaneseasmr_posts",
        "japaneseasmr_media",
        "japaneseasmr_download_entries",
        "tracks",
    )
    private val chapterMatches = combine(currentTrackFlow, chapterUpdates) { row, _ -> row }
        .mapLatest { row ->
            if (row == null) null
            else ChapterMatches(row.queueItemId, chapterResolver.resolve(row))
        }.flowOn(Dispatchers.IO).shareIn(viewModelScope, whisperSharing, replay = 1)

    internal val chapters: StateFlow<List<JaChapter>> = combine(currentQueueItemId, chapterMatches) { id, matches ->
        matches?.takeIf { it.queueItemId == id }?.chapters.orEmpty()
    }.stateIn(viewModelScope, whisperSharing, emptyList())

    private val splitController = ChapterSplitUiController(graph, viewModelScope)
    val splitPreview: StateFlow<SplitPreview?> = splitController.preview
    val splitTaskState: StateFlow<SplitTaskState?> = splitController.taskState

    private val splittableTrackMatch = combine(currentTrackFlow, chapterUpdates) { row, _ -> row }
        .mapLatest { row ->
            val trackId = row?.trackId?.takeIf { it > 0L } ?: return@mapLatest null
            if (row.source != TrackSource.JAPANESE_ASMR) return@mapLatest null
            if (row.remoteUrl?.startsWith("japaneseasmr://split?") == true) return@mapLatest null
            val track = graph.db.tracks().getById(trackId) ?: return@mapLatest null
            if (track.source != TrackSource.JAPANESE_ASMR || track.id <= 0L) return@mapLatest null
            if (track.remoteUrl?.startsWith("japaneseasmr://file?") != true) return@mapLatest null
            if (!LocalAudio.hasStoredCopy(getApplication(), track.localUri)) return@mapLatest null
            row.queueItemId to track
        }.flowOn(Dispatchers.IO).shareIn(viewModelScope, whisperSharing, replay = 1)

    val canSplitCurrent: StateFlow<Boolean> = combine(
        currentQueueItemId,
        splittableTrackMatch,
        chapters,
    ) { id, match, resolvedChapters ->
        match != null && match.first == id && resolvedChapters.size >= 2
    }.stateIn(viewModelScope, whisperSharing, false)

    fun requestSplitCurrent() {
        viewModelScope.launch {
            val row = currentRow() ?: return@launch
            val trackId = row.trackId?.takeIf { it > 0L } ?: return@launch
            val track = withContext(Dispatchers.IO) {
                graph.db.tracks().getById(trackId)?.takeIf {
                    it.source == TrackSource.JAPANESE_ASMR &&
                        it.id > 0L &&
                        it.remoteUrl?.startsWith("japaneseasmr://file?") == true &&
                        LocalAudio.hasStoredCopy(getApplication(), it.localUri)
                }
            } ?: return@launch
            splitController.request(track)
        }
    }

    fun confirmSplit() = splitController.confirm()

    fun dismissSplitPreview() = splitController.dismissPreview()

    fun cancelSplit(taskId: String) = splitController.cancel(taskId)

    internal var whisperPrompt by mutableStateOf<WhisperPrompt?>(null)
        private set
    internal var translatePrompt by mutableStateOf(false)
        private set

    fun seekBack(): Job = client.seekBack()

    fun seekForward(): Job = client.seekForward()

    fun cancelWhisper(id: Long): Unit = graph.whisper.cancel(id)

    internal suspend fun chapters(row: QueuedTrack?): List<JaChapter> = withContext(Dispatchers.IO) {
        chapterResolver.resolve(row)
    }

    fun showChinese(queueItemId: Long, chinese: Boolean) =
        graph.currentSubtitles.showChinese(queueItemId, chinese)

    fun dismissWhisperPrompt() {
        whisperPrompt = null
    }

    fun dismissTranslatePrompt() {
        translatePrompt = false
    }

    fun generateNeedsLocalNetwork(): Boolean {
        val whisperBase = effectiveWhisperBase(
            graph.credentials.resolvedWhisperModel(),
            graph.credentials.whisperBaseUrl(),
        )
        return isLocalNetworkAddress(whisperBase)
    }

    fun reportLocalNetworkDenied() {
        graph.show(R.string.whisper_error_local_network)
    }

    fun requestTranslation(target: QueuedTrack? = null, snapshotLoaded: LoadedSubtitles? = null) =
        requestSubtitleOperation(SubtitleTask.TRANSLATE, target, snapshotLoaded)

    fun requestPolish(target: QueuedTrack? = null, snapshotLoaded: LoadedSubtitles? = null) =
        requestSubtitleOperation(SubtitleTask.POLISH, target, snapshotLoaded)

    private fun requestSubtitleOperation(
        task: SubtitleTask,
        target: QueuedTrack? = null,
        snapshotLoaded: LoadedSubtitles? = null,
    ) {
        // 点击瞬间的曲目身份；此后自动切歌不得改变操作对象。
        val itemId = target?.queueItemId ?: client.state.value.queueItemId
        val loaded = snapshotLoaded ?: subtitles.value.forItem(itemId) ?: return
        if (task == SubtitleTask.TRANSLATE && !loaded.canTranslate) return
        viewModelScope.launch {
            val row = target ?: graph.library.queueSnapshot().firstOrNull { it.queueItemId == itemId } ?: return@launch
            submitSubtitleOperation(task, row, loaded)
        }
    }

    fun cancelSubtitleOperation(id: Long) = graph.translator.cancel(id)

    private suspend fun submitSubtitleOperation(task: SubtitleTask, row: QueuedTrack, loaded: LoadedSubtitles?) {
        if (!graph.credentials.hasTranslate()) {
            translatePrompt = true
            return
        }
        try {
            if (graph.translator.submit(task, row, loaded)) showChinese(row.queueItemId, true)
        } catch (stopped: SubtitleTaskStopped) {
            graph.show(stopped.userText)
        } catch (cancelled: CancellationException) {
            if (!coroutineContext.isActive) throw cancelled
        } catch (_: Exception) {
            graph.show(R.string.player_subtitle_create_failed)
        }
    }

    fun requestGenerate(translate: Boolean, forceRegenerate: Boolean = false, targetRow: QueuedTrack? = null) =
        openSubtitlePrep(translate, forceRegenerate, targetRow)

    fun openSubtitlePrep(translate: Boolean, forceRegenerate: Boolean = false, targetRow: QueuedTrack? = null) {
        if (executing) return
        inspection?.cancel()
        readiness.value = null
        wrongTarget.value = null
        pending.value = null
        frozen = null
        val id = state.value.queueItemId
        inspection = viewModelScope.launch {
            try {
                val row = targetRow ?: graph.library.queueSnapshot().firstOrNull { it.queueItemId == id } ?: return@launch
                if (row.hasUnresolvedAsmrIdentity()) {
                    graph.show(R.string.player_error_missing_audio_address)
                    return@launch
                }
                val info = inspector.inspectReadiness(row)
                frozen = PrepRequest(row, translate, forceRegenerate, geminiModel())
                readiness.value = info
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                graph.show(R.string.player_no_audio_for_subtitle)
            }
        }
    }

    fun dismissSubtitlePrep() {
        inspection?.cancel()
        if (readiness.value != null) pending.value = null
        readiness.value = null
        if (pending.value == null && wrongTarget.value == null) frozen = null
    }

    fun parkPendingSubtitlePlan(plan: ConfirmedSubtitlePlan) {
        if (plan.target != readiness.value?.target) return
        pending.value = plan.copy(saveToLibraryConfirmed = false, cloudUploadConfirmed = false,
            librarySaveConfirmed = false, downloadConfirmed = false, approvedOperations = emptySet())
        readiness.value = null
    }

    fun resumePendingSubtitlePlan() = reinspectParkedSubtitlePrep()

    fun reinspectParkedSubtitlePrep(translate: Boolean? = null, forceRegenerate: Boolean? = null) {
        val plan = pending.value
        val request = parkedTarget(frozen, plan) { it.row.executionContentKey() } ?: return
        openSubtitlePrep(translate ?: plan?.wantTranslate ?: request.translate,
            forceRegenerate ?: plan?.forceRegenerate ?: request.forceRegenerate, request.row)
    }

    fun dismissWrongTargetPrompt() {
        wrongTarget.value = null
        frozen = null
    }

    fun confirmWrongTargetExecution() {
        val plan = wrongTarget.value ?: return
        wrongTarget.value = null
        execute(plan, originalConfirmed = true)
    }

    fun executeConfirmedSubtitlePlan(plan: ConfirmedSubtitlePlan) {
        if (plan.target != readiness.value?.target) return
        execute(plan.pinScope(readiness.value ?: return), originalConfirmed = false)
    }

    private fun geminiModel() = if (graph.credentials.resolvedWhisperModel() == WHISPER_MODEL_GEMINI) {
        graph.credentials.whisperModelNameInput(WHISPER_MODEL_GEMINI)
    } else null

    private fun endpoint(model: String) = effectiveWhisperBase(model, graph.credentials.whisperBaseUrl(model))

    private val inspector = SubtitleReadinessInspector(graph, getApplication<Application>())

    private fun execute(plan: ConfirmedSubtitlePlan, originalConfirmed: Boolean) {
        val request = frozen ?: return
        val row = request.row
        if (executing || request.translate != plan.wantTranslate || request.forceRegenerate != plan.forceRegenerate) return
        executing = true
        readiness.value = null
        pending.value = null
        viewModelScope.launch {
            try {
                val info = inspector.inspectReadiness(row)
                val current = currentRow()?.let {
                    ContentIdentity.resolve(it)?.contentKey ?: "queue:${it.queueItemId}"
                }
                val model = graph.credentials.resolvedWhisperModel()
                if (plan.engineId != model || plan.endpoint != endpoint(model) || request.geminiModel != geminiModel()) {
                    graph.show(R.string.whisper_error_endpoint_changed)
                    frozen = request.copy(geminiModel = geminiModel())
                    readiness.value = info
                    return@launch
                }
                val decision = subtitleDecision(plan, info, current, model, endpoint(model), originalConfirmed)
                when (decision) {
                    SubtitleDecision.RECHECK -> { readiness.value = info; return@launch }
                    SubtitleDecision.WRONG_TARGET -> { wrongTarget.value = plan; return@launch }
                    SubtitleDecision.IMPORT_AND_DOWNLOAD -> importSubtitleTarget(row)
                    else -> Unit
                }
                val temporary = decision == SubtitleDecision.TEMP_MEDIA
                val saved = if (temporary) null else inspector.subtitleTrack(row)
                val target = row.copy(trackId = saved?.id)
                if (!temporary && decision != SubtitleDecision.LOCAL && saved == null) {
                    readiness.value = inspector.inspectReadiness(row)
                    graph.show(R.string.player_add_to_library_first)
                    return@launch
                }
                // A network import may have taken long enough for the engine/endpoint to change.
                if (graph.credentials.resolvedWhisperModel() != model || endpoint(model) != plan.endpoint ||
                    request.geminiModel != geminiModel()
                ) {
                    graph.show(R.string.whisper_error_endpoint_changed)
                    frozen = request.copy(geminiModel = geminiModel())
                    readiness.value = inspector.inspectReadiness(row)
                    return@launch
                }
                val confirmedEndpoint = if (model == WHISPER_MODEL_GEMINI) {
                    geminiWhisperEndpoint(request.geminiModel)
                } else plan.endpoint
                val authorization = WhisperExecutionAuthorization(
                    plan.target.contentKey, model, confirmedEndpoint,
                    if (model == WHISPER_MODEL_GEMINI) requireNotNull(confirmedEndpoint).substringAfterLast('/') else model,
                    plan.cloudUploadConfirmed,
                )
                val result = if (temporary) {
                    graph.whisper.startWithTempMedia(target, plan.wantTranslate, model, plan.forceRegenerate,
                        plan.requestedAtMs, authorization)
                } else if (decision == SubtitleDecision.LOCAL) {
                    graph.whisper.startIfLocal(target, plan.wantTranslate, model, plan.forceRegenerate, plan.requestedAtMs, authorization)
                } else {
                    val mode = if (info.dlsiteNeedsModeChoice) DlsiteDownloadMode.valueOf(checkNotNull(plan.dlsiteMode))
                        else DlsiteDownloadMode.PARTIAL
                    graph.whisper.startAfterDownload(target, plan.wantTranslate, model, mode,
                        plan.forceRegenerate, plan.requestedAtMs, authorization)
                }
                report(result, target, plan.wantTranslate, plan.requestedAtMs, temporary)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                graph.show(R.string.player_subtitle_create_failed)
            } finally {
                executing = false
                if (readiness.value == null && wrongTarget.value == null) frozen = null
            }
        }
    }

    private suspend fun importSubtitleTarget(row: QueuedTrack) {
        when (row.source) {
            TrackSource.ASMR -> {
                val code = requireNotNull(row.workSourceId ?: row.workno)
                val work = graph.asmr.loadWork(code)
                graph.library.ensureAsmrWork(work)
            }
            TrackSource.DLSITE -> {
                val code = requireNotNull(row.workSourceId ?: row.workno)
                val product = graph.dlsite.showcase(code)
                val tree = graph.dlsite.playTree(code, product.circle, product.coverUrl)
                graph.library.saveOnlineWork(product.facts().copy(sourceId = code), product.coverUrl, null,
                    tree, emptyList(), TrackSource.DLSITE)
            }
            TrackSource.JAPANESE_ASMR -> graph.library.importJapaneseAsmrPost(
                graph.japaneseAsmr.article(requireNotNull(row.workno)),
            )
            TrackSource.BILIBILI -> {
                val bvid = requireNotNull(row.bvid ?: row.workno)
                val cid = requireNotNull(row.cid ?: row.fileKey?.toLongOrNull())
                val part = graph.bilibili.videoDetails(bvid).parts.single { it.bvid == bvid && it.cid == cid }
                graph.library.importParts(listOf(part))
            }
            TrackSource.YOUTUBE -> graph.library.saveYouTube(graph.youtube.videoInfo(requireNotNull(row.youtubeVideoId ?: row.workno)))
            TrackSource.LOCAL -> return
        }
    }

    fun discardGeneratedSubtitles(target: QueuedTrack) {
        viewModelScope.launch {
            graph.subtitles.discardGeneratedOnly(target)
        }
    }

    fun deleteSubtitleLanguage(
        generatedFingerprint: String?,
        overlayOutputName: String?,
        target: SubtitleLanguageDelete,
    ) {
        viewModelScope.launch {
            val result = when {
                generatedFingerprint != null -> graph.subtitles.deleteGeneratedLanguage(generatedFingerprint, target)
                overlayOutputName != null && target == SubtitleLanguageDelete.CHINESE ->
                    graph.subtitles.deleteTranslationOverlayByName(overlayOutputName, currentRow())
                else -> SubtitleLanguageDeleteResult.NOT_APPLICABLE
            }
            when (result) {
                SubtitleLanguageDeleteResult.BUSY -> graph.show(R.string.subtitle_delete_language_busy)
                SubtitleLanguageDeleteResult.FAILED -> graph.show(R.string.player_error_subtitle_delete)
                SubtitleLanguageDeleteResult.DELETED, SubtitleLanguageDeleteResult.NOT_APPLICABLE -> Unit
            }
        }
    }

    fun clearSubtitleBinding(trackId: Long) {
        if (trackId <= 0L) return
        viewModelScope.launch {
            graph.subtitleBindings.clearBinding(trackId)
        }
    }

    internal suspend fun trackForQueueItem(row: QueuedTrack?): TrackEntity? = withContext(Dispatchers.IO) {
        row?.trackId?.takeIf { it > 0L }?.let { graph.db.tracks().getById(it) }
    }

    internal val subtitlePickerActions: SubtitlePickerActions = graph.subtitlePickerActions(viewModelScope)

    fun confirmWhisperDownload() {
        val prompt = whisperPrompt as? WhisperPrompt.NeedDownload ?: return
        whisperPrompt = null
        openSubtitlePrep(prompt.translate, prompt.forceRegenerate, prompt.row)
    }

    fun toggleFavorite(kind: CollectionTargetKind = CollectionTargetKind.TRACK) =
        toggleCollection(kind, true)

    fun toggleWatchLater(kind: CollectionTargetKind = CollectionTargetKind.TRACK) =
        toggleCollection(kind, false)

    private fun toggleCollection(kind: CollectionTargetKind, favorite: Boolean) {
        if (trialSession.value != null) {
            graph.show(R.string.player_collection_trial_disabled)
            return
        }
        val origin = state.value.queueItemId
        graph.launchGuarded(viewModelScope, R.string.playlist_operation_failed) {
            val row = currentRow() ?: return@launchGuarded
            if (row.queueItemId != origin || state.value.queueItemId != origin || trialSession.value != null) {
                return@launchGuarded
            }
            val identity = ContentIdentity.resolve(row)
                ?: return@launchGuarded graph.show(R.string.player_error_missing_audio_address)
            val target = CollectionTarget(identity, kind, row.title)
            if (favorite) graph.collectionsRepository.toggleFavorite(target)
            else graph.collectionsRepository.toggleWatchLater(target)
        }
    }

    private suspend fun currentRow() =
        graph.library.queueSnapshot().find { it.queueItemId == client.state.value.queueItemId }

    private suspend fun report(result: WhisperStart, row: QueuedTrack, translate: Boolean, requestedAt: Long, temporary: Boolean = false) {
        when (result) {
            WhisperStart.Started -> {
                if (translate) showChinese(row.queueItemId, true)
                graph.show(
                    when {
                        temporary && translate -> R.string.player_started_temp_subtitle_translate
                        temporary -> R.string.player_started_temp_subtitle
                        translate -> R.string.player_started_subtitle_translate
                        else -> R.string.player_started_subtitle
                    },
                )
            }
            WhisperStart.AlreadyRunning -> graph.show(R.string.player_subtitle_already_running)
            WhisperStart.AlreadyDone -> {
                // 已有结果复用时也把此前关闭/改选的字幕关联切回生成字幕。
                val trackId = row.trackId?.takeIf { it > 0L }
                val switched = trackId != null &&
                    graph.subtitleBindings.bindGeneratedIfOlder(trackId, requestedAt)
                graph.currentSubtitles.refresh()
                if (switched) graph.show(R.string.player_switched_to_generated_subtitle)
                if (translate) translateExisting(row)
            }
            WhisperStart.Unavailable -> graph.show(R.string.player_no_audio_for_subtitle)
            is WhisperStart.BackgroundUnavailable -> graph.show(result.message)
            is WhisperStart.NeedModelDownload -> whisperPrompt = WhisperPrompt.NeedModelDownload(result.model)
        }
    }

    private suspend fun translateExisting(row: QueuedTrack) {
        // 刚切回生成字幕或已在后台切歌时，直接加载最新字幕状态再提交翻译。
        val loaded = graph.subtitles.load(row)
        if (!loaded.canTranslate && loaded.cues.isNotEmpty()) return
        submitSubtitleOperation(SubtitleTask.TRANSLATE, row, loaded.takeIf { it.canTranslate })
    }

}

internal sealed interface WhisperPrompt {
    data object NeedSettings : WhisperPrompt
    data class NeedModelDownload(val model: String) : WhisperPrompt
    data class NeedDownload(
        val row: QueuedTrack,
        val translate: Boolean,
        val model: String,
        val forceRegenerate: Boolean = false,
        val requestedAt: Long = System.currentTimeMillis(),
    ) : WhisperPrompt
}
