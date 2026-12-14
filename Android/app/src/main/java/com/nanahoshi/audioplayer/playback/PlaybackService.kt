package com.nanahoshi.audioplayer.playback

import com.nanahoshi.audioplayer.text.resolve
import com.nanahoshi.audioplayer.text.UserFacingError
import com.nanahoshi.audioplayer.text.TextRef
import com.nanahoshi.audioplayer.R
import android.content.res.Configuration
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import com.nanahoshi.audioplayer.data.hasUnresolvedAsmrIdentity
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.session.SessionCommand
import androidx.media3.session.CommandButton
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import android.os.Bundle
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.nanahoshi.audioplayer.AudioPlayerApplication
import com.nanahoshi.audioplayer.data.db.DownloadEntity
import com.nanahoshi.audioplayer.data.db.DownloadStatus
import com.nanahoshi.audioplayer.data.db.JaSplitPlaybackPath
import com.nanahoshi.audioplayer.data.db.PlaybackStateEntity
import com.nanahoshi.audioplayer.data.db.QueuedTrack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import com.nanahoshi.audioplayer.data.ContentIdentity
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import com.nanahoshi.audioplayer.data.TrackSource
import com.nanahoshi.audioplayer.japaneseasmr.JA_WORK_DOWNLOAD
import com.nanahoshi.audioplayer.japaneseasmr.JaFailure
import com.nanahoshi.audioplayer.japaneseasmr.JapaneseAsmrException
import com.nanahoshi.audioplayer.japaneseasmr.JaMediaKind
import com.nanahoshi.audioplayer.japaneseasmr.JaMediaKindChanged
import androidx.media3.common.MimeTypes
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URI
import java.net.URISyntaxException

internal const val ACTION_UNLOCK_DESKTOP_SUBTITLE = "com.nanahoshi.audioplayer.UNLOCK_DESKTOP_SUBTITLE"
internal const val SEEK_STEP_MS = 10_000L

/**
 * 恢复时选中的队列位置。找不到上次播放项（队列被改写或清空）时回到首项并把进度归零，
 * 不能把旧位置套到另一首曲目上。
 */
internal data class RestoredQueueSelection(val index: Int, val positionMs: Long)

internal fun restoredQueueSelection(rows: List<QueuedTrack>, state: PlaybackStateEntity?): RestoredQueueSelection {
    val matched = state?.queueItemId?.let { id -> rows.indexOfFirst { it.queueItemId == id } } ?: -1
    return RestoredQueueSelection(
        index = matched.coerceAtLeast(0),
        positionMs = rows.getOrNull(matched)?.let { resolveFallbackStartPositionMs(it.queueItemId, false, state) } ?: 0L,
    )
}

internal data class QueueRefreshKey(
    val trackId: Long?,
    val source: TrackSource,
    val localUri: String?,
    val bvid: String?,
    val cid: Long?,
    val remoteUrl: String?,
    val workno: String?,
    val fileKey: String?,
    val mediaKind: String?,
    val mediaPathHash: String?,
    val workSourceId: String? = null,
)

private fun QueuedTrack.hasRefreshableMedia() =
    source == TrackSource.JAPANESE_ASMR || source == TrackSource.BILIBILI

internal fun queueRefreshSnapshot(rows: List<QueuedTrack>): Map<Long, QueueRefreshKey> =
    rows.asSequence().filter { it.hasRefreshableMedia() }.associate { row ->
        row.queueItemId to QueueRefreshKey(
            row.trackId, row.source, row.localUri, row.bvid, row.cid, row.remoteUrl,
            row.workno, row.fileKey, row.mediaKind, row.mediaPathHash, row.workSourceId,
        )
    }

internal data class DoneDownloadRefreshKey(
    val id: Long,
    val source: String?,
    val kind: String?,
    val workKey: String?,
    val fileKey: String?,
    val localPath: String?,
)

internal fun doneDownloadRefreshSnapshot(rows: List<DownloadEntity>): Set<DoneDownloadRefreshKey> =
    rows.asSequence().filter {
        it.status == DownloadStatus.DONE &&
            (it.source == TrackSource.JAPANESE_ASMR.name || it.source == TrackSource.BILIBILI.name ||
                it.kind == JA_WORK_DOWNLOAD)
    }.map { DoneDownloadRefreshKey(it.id, it.source, it.kind, it.workKey, it.fileKey, it.localPath) }.toSet()

internal fun queueRefreshes(
    queue: Flow<List<QueuedTrack>>,
    downloads: Flow<List<DownloadEntity>>,
    splits: Flow<List<JaSplitPlaybackPath>>,
): Flow<List<QueuedTrack>> = combine(
    queue.distinctUntilChanged { old, new -> queueRefreshSnapshot(old) == queueRefreshSnapshot(new) },
    downloads.map(::doneDownloadRefreshSnapshot).distinctUntilChanged(),
    splits.distinctUntilChanged(),
) { rows, _, _ -> rows }

internal class PlaybackRecovery {
    private var retriedMediaId: String? = null

    fun reset() {
        retriedMediaId = null
    }

    fun onPlaybackStateChanged(state: Int) {
        if (state == Player.STATE_READY) reset()
    }

    fun tryRetry(mediaId: String): Boolean {
        if (retriedMediaId == mediaId) return false
        retriedMediaId = mediaId
        return true
    }
}

internal fun shouldApplyQueueMediaReplacement(
    oldUri: String?,
    oldMime: String?,
    isJaLocalCopy: Boolean,
    isBiliLocalCopy: Boolean,
    candidateUri: String?,
    candidateMime: String?,
    persistedLocalUri: String?,
): Boolean {
    if (oldUri == candidateUri && oldMime == candidateMime) return false
    if (!isJaLocalCopy && !isBiliLocalCopy) return true

    val candidate = candidateUri?.parseQueueUri()
    val recoverable = when (candidate?.scheme) {
        "japaneseasmr" -> isJaLocalCopy && (candidate.host == "audio" || candidate.host == "split")
        "bilibili" -> isBiliLocalCopy && candidate.host == "audio"
        else -> false
    }
    return !recoverable || !sameLocalReference(oldUri, persistedLocalUri)
}

internal fun normalizeLocalReference(uri: String): String = uri.queueLocalFilePath() ?: uri

internal fun sameLocalReference(a: String?, b: String?): Boolean {
    if (a == null || b == null) return false
    if (a == b) return true
    val path = a.queueLocalFilePath() ?: return false
    return path == b.queueLocalFilePath()
}

private fun String.queueLocalFilePath(): String? {
    val rawPath = when {
        startsWith("/") -> this
        startsWith("file:") -> parseQueueUri()?.normalize()?.path
        else -> null
    }
    if (rawPath.isNullOrBlank()) return null
    return try {
        java.io.File(rawPath).toPath().normalize().toString()
    } catch (_: java.nio.file.InvalidPathException) {
        null
    }
}

private fun String.parseQueueUri(): URI? = try {
    URI(this)
} catch (_: URISyntaxException) {
    null
}

class PlaybackService : MediaSessionService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var player: ExoPlayer? = null
    private var session: MediaSession? = null
    private var subtitles: PlaybackSubtitles? = null
    private val boost = LoudnessBoostController()
    private val rewind = PauseRewindPolicy({ android.os.SystemClock.elapsedRealtime() }, initialPlayWhenReady = false)
    private val recovery = PlaybackRecovery()
    private var selectedMediaId: String? = null
    private var restoreJob: Job? = null
    private val client get() = (application as AudioPlayerApplication).graph.player

    @androidx.annotation.OptIn(UnstableApi::class)
    override fun onCreate() {
        super.onCreate()
        val graph = (application as AudioPlayerApplication).graph
        val stereo = graph.player.coordinator.stereo
        val renderers = object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(
                context: android.content.Context, enableFloatOutput: Boolean, enableAudioOutputPlaybackParams: Boolean,
            ): androidx.media3.exoplayer.audio.AudioSink {
                val sink = DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParams)
                    .setAudioProcessors(arrayOf(stereo))
                    .build()
                return object : ForwardingAudioSink(sink) {
                    override fun configure(format: androidx.media3.common.Format, size: Int, channels: IntArray?) {
                        super.configure(format, size, channels)
                        if (format.sampleMimeType != MimeTypes.AUDIO_RAW ||
                            (enableFloatOutput && format.pcmEncoding == C.ENCODING_PCM_FLOAT)
                        ) stereo.bypass()
                    }
                }
            }
        }
        val exoPlayer = ExoPlayer.Builder(this, renderers)
            .setMediaSourceFactory(
                DefaultMediaSourceFactory(
                    BiliPlaybackDataSource.Factory(this, graph.bilibili, graph.asmr, graph.dlsite, graph.db, graph.youtube, graph.japaneseAsmr, httpRoot = graph.httpRoot),
                ).setLoadErrorHandlingPolicy(object : DefaultLoadErrorHandlingPolicy() {
                    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long =
                        if (loadErrorInfo.exception.isJapaneseTerminalError()) C.TIME_UNSET
                        else super.getRetryDelayMsFor(loadErrorInfo)
                }),
            )
            .setAudioAttributes(AudioAttributes.DEFAULT, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .setSeekBackIncrementMs(SEEK_STEP_MS)
            .setSeekForwardIncrementMs(SEEK_STEP_MS)
            .build()
        val coordinator = graph.player.coordinator
        val checkpoints = coordinator.checkpoints
        val chapterResolver = com.nanahoshi.audioplayer.japaneseasmr.JaChapterResolver(
            graph.db,
            graph.japaneseAsmr,
            applicationContext,
        )
        val abLoop = AbLoopCoordinator(
            scope, object : AbLoopOutput {
                override val mediaId get() = exoPlayer.currentMediaItem?.mediaId
                override val positionMs get() = exoPlayer.currentPosition
                override val durationMs get() = exoPlayer.duration
                override val playing get() = exoPlayer.isPlaying
                override val playWhenReady get() = exoPlayer.playWhenReady
                override fun durationMsOf(index: Int): Long {
                    val timeline = exoPlayer.currentTimeline
                    if (index !in 0 until timeline.windowCount) return -1L
                    val duration = timeline.getWindow(index, androidx.media3.common.Timeline.Window()).durationMs
                    return duration.takeIf { it != androidx.media3.common.C.TIME_UNSET && it > 0L } ?: -1L
                }
                override fun seekTo(positionMs: Long) = exoPlayer.seekTo(positionMs)
                override fun seekToItem(index: Int, positionMs: Long) = exoPlayer.seekTo(index, positionMs)
                override fun play() = exoPlayer.play()
            }, coordinator.abLoopSignals, android.os.SystemClock::elapsedRealtime,
            onTooShort = { graph.show(R.string.player_ab_loop_too_short) },
        )
        coordinator.abLoop = abLoop

        // A short timer may expire before Room returns. Only expire its own captured anchor.
        var capture: Job? = null
        var recorded = false
        var pendingExpiry: Long? = null
        fun captureAnchor() {
            capture?.cancel()
            recorded = false
            pendingExpiry = null
            val item = exoPlayer.currentMediaItem ?: return
            if (coordinator.ownership.trialOwnershipToken != null || isTrialMediaId(item.mediaId)) return
            val id = item.mediaId.toLongOrNull() ?: return
            val position = exoPlayer.currentPosition.coerceAtLeast(0L)
            val metadata = item.mediaMetadata
            val now = System.currentTimeMillis()
            capture = scope.launch {
                val row = try {
                    graph.library.queueSnapshot().firstOrNull { it.queueItemId == id }
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    null
                } ?: return@launch
                if (coordinator.ownership.trialOwnershipToken != null) return@launch
                val identity = ContentIdentity.resolve(row) ?: return@launch
                graph.bedtimeAnchorStore.recordStart(
                    identity.contentKey, identity.workKey, id, position,
                    metadata.title?.toString().orEmpty(), metadata.artist?.toString(), now,
                )
                recorded = true
                pendingExpiry?.let(graph.bedtimeAnchorStore::markExpired)
            }
        }
        val sleep = SleepTimerCoordinator(
            scope, object : SleepOutput {
                override var volume: Float
                    get() = exoPlayer.volume
                    set(value) { exoPlayer.volume = value }
                override var pauseAtEnd: Boolean
                    get() = exoPlayer.pauseAtEndOfMediaItems
                    set(value) { exoPlayer.pauseAtEndOfMediaItems = value }
                override val mediaId get() = exoPlayer.currentMediaItem?.mediaId
                override val positionMs get() = exoPlayer.currentPosition
                override val durationMs get() = exoPlayer.duration.takeIf { it > 0L } ?: 0L
                override val playing get() = exoPlayer.isPlaying
                override fun pause() = exoPlayer.pause()
            }, coordinator.sleepSignals, coordinator.ownership, android.os.SystemClock::elapsedRealtime,
            chapterEnd = { queueItemId, positionMs, durationMs ->
                graph.db.chapterBoundary(queueItemId, positionMs, chapterResolver, durationMs)
            },
            onStarted = ::captureAnchor,
            onExpired = {
                val now = System.currentTimeMillis()
                if (recorded) graph.bedtimeAnchorStore.markExpired(now) else pendingExpiry = now
            },
            onChapterUnavailable = { graph.show(R.string.player_sleep_chapter_unavailable) },
        )
        coordinator.sleep = sleep
        val tuning = graph.playbackTuning.state
        scope.launch {
            tuning.collect {
                boost.update(exoPlayer.audioSessionId, it)
                rewind.onTuningChanged(it)
            }
        }
        scope.launch { coordinator.trial.collect { rewind.clear() } }
        exoPlayer.addListener(object : Player.Listener {
            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                boost.update(audioSessionId, tuning.value)
            }

            override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
                if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) client.dismissRecoveryPlan()
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int,
            ) {
                coordinator.controlChanged()
                rewind.onDiscontinuity(reason)
                if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION) {
                    if (abLoop.handleAutoTransition(
                            oldPosition.mediaItem?.mediaId, oldPosition.mediaItemIndex, newPosition.mediaItem?.mediaId,
                        )
                    ) return
                    checkpoints.checkpoint(exoPlayer, SnapshotReason.AUTO, oldPosition)
                } else if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                    if (oldPosition.mediaItem?.mediaId != newPosition.mediaItem?.mediaId) {
                        checkpoints.checkpoint(exoPlayer, SnapshotReason.TRANSITION, oldPosition)
                    } else {
                        checkpoints.checkpoint(exoPlayer, SnapshotReason.SEEK)
                    }
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                abLoop.onIsPlayingChanged(isPlaying)
                if (!isPlaying && exoPlayer.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE) {
                    sleep.playbackChanged()
                }
                if (isPlaying) checkpoints.checkpoint(exoPlayer, SnapshotReason.RESUMED)
                else if (exoPlayer.playWhenReady && exoPlayer.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE) {
                    checkpoints.checkpoint(exoPlayer, SnapshotReason.PAUSE)
                }
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                val mediaId = exoPlayer.currentMediaItem?.mediaId
                if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) rewind.clear()
                else rewind.onPlayWhenReadyChanged(
                    playWhenReady, exoPlayer.playbackState == Player.STATE_READY,
                    coordinator.ownership.trialOwnershipToken != null || isTrialMediaId(mediaId),
                    exoPlayer.duration, exoPlayer.currentPosition, tuning.value, client.abLoopState.value,
                )?.let { exoPlayer.seekTo(it) }
                coordinator.controlChanged()
                if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) {
                    sleep.playbackChanged(ended = true)
                } else if (!playWhenReady) {
                    if (exoPlayer.playbackState == Player.STATE_ENDED || isTrialMediaId(selectedMediaId)) {
                        sleep.handoffPaused()
                    } else {
                        sleep.playbackChanged()
                    }
                }
                if (!playWhenReady) checkpoints.checkpoint(exoPlayer, SnapshotReason.PAUSE)
            }

            override fun onPlaybackParametersChanged(playbackParameters: androidx.media3.common.PlaybackParameters) {
                coordinator.speed.value = playbackParameters.speed
            }

            override fun onRepeatModeChanged(repeatMode: Int) {
                coordinator.repeat.value = repeatMode
                if (coordinator.ownership.trialOwnershipToken != null &&
                    isTrialMediaId(exoPlayer.currentMediaItem?.mediaId) && repeatMode != Player.REPEAT_MODE_OFF
                ) {
                    exoPlayer.repeatMode = Player.REPEAT_MODE_OFF
                }
            }

            override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
                rewind.onMediaItemTransition()
                coordinator.controlChanged()
                val mediaId = mediaItem?.mediaId
                abLoop.transition(mediaId)
                sleep.transition(mediaId)
                if (mediaId != selectedMediaId) {
                    if (isTrialMediaId(mediaId)) exoPlayer.setPlaybackSpeed(1f)
                    else scope.launch { coordinator.changeSpeed(exoPlayer) }
                }
                val leavingSingle = selectedMediaId?.toLongOrNull()?.let { it == coordinator.ownership.suppressedRepeatId } == true
                if (selectedMediaId != mediaId) {
                    selectedMediaId = mediaId
                    recovery.reset()
                    graph.player.clearJaPlaybackFailure()
                    graph.player.resetPhase(exoPlayer)
                }
                if (leavingSingle && mediaId != null && coordinator.ownership.leaveSingle(mediaId.toLongOrNull())) {
                    exoPlayer.repeatMode = Player.REPEAT_MODE_ONE
                }
                if (exoPlayer.isPlaying) checkpoints.checkpoint(exoPlayer, SnapshotReason.RESUMED)
                else if (reason != Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) {
                    checkpoints.checkpoint(exoPlayer, SnapshotReason.SELECTED)
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                rewind.onPlaybackStateChanged(playbackState)
                recovery.onPlaybackStateChanged(playbackState)
                if (playbackState == Player.STATE_ENDED && exoPlayer.mediaItemCount > 0) {
                    if (abLoop.handleEnded()) return
                    val endedId = exoPlayer.currentMediaItem?.mediaId
                    graph.player.naturalEnd(endedId)
                    if (!isTrialMediaId(endedId)) {
                        checkpoints.checkpoint(exoPlayer, SnapshotReason.ENDED)
                        val inserted = coordinator.ownership.suppressedRepeatId
                        if (inserted != null && exoPlayer.currentMediaItem?.mediaId == inserted.toString() &&
                            exoPlayer.mediaItemCount > 1 && exoPlayer.playWhenReady
                        ) {
                            // An insertion after the last occurrence has no natural successor.
                            exoPlayer.seekTo(0, 0)
                        }
                    }
                }
                if (playbackState != Player.STATE_READY) return
                graph.player.resetPhase(exoPlayer)
                graph.player.clearJaPlaybackFailure()
                if (exoPlayer.duration <= 0) return
                val trackId = exoPlayer.currentMediaItem?.mediaMetadata?.extras?.getLong(EXTRA_TRACK_ID) ?: return
                if (trackId <= 0) return
                val duration = exoPlayer.duration
                scope.launch {
                    if (graph.db.japaneseAsmr().mediaForTrack(trackId) != null) {
                        graph.db.tracks().fillDuration(trackId, duration)
                        graph.db.japaneseAsmr().fillDuration(trackId, duration)
                    }
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                rewind.clear()
                sleep.playbackChanged()
                val item = exoPlayer.currentMediaItem ?: return
                val uri = item.localConfiguration?.uri
                val scheme = uri?.scheme
                fun terminal(reason: JaFailure? = null) {
                    val message = playbackErrorMessage(error)
                    val offline = item.mediaMetadata.extras?.let {
                        it.getBoolean(EXTRA_JA_LOCAL_COPY) || it.getBoolean(EXTRA_BILI_LOCAL_COPY)
                    } == true
                    graph.player.failed(exoPlayer, message, reason != JaFailure.UNSAFE, offline)
                    if (reason == null || isTrialMediaId(item.mediaId)) {
                        graph.messages.value = message
                        return
                    }
                    val queueId = item.mediaId.toLongOrNull() ?: return
                    val postId = uri?.getQueryParameter("post")?.takeIf { it.isNotEmpty() && it.all { char -> char in '0'..'9' } }
                    graph.player.reportJaPlaybackFailure(JaPlaybackFailure(queueId, reason, postId, uri?.getQueryParameter("media")))
                }
                val isJaLocal = item.mediaMetadata.extras?.getBoolean(EXTRA_JA_LOCAL_COPY) == true
                val isBiliLocal = item.mediaMetadata.extras?.getBoolean(EXTRA_BILI_LOCAL_COPY) == true
                if ((isJaLocal || isBiliLocal) &&
                    generateSequence<Throwable>(error) { it.cause }.any { it is JaLocalCopyLost }
                ) {
                    if (!recovery.tryRetry(item.mediaId)) {
                        terminal(if (isJaLocal) JaFailure.MEDIA else null)
                    } else {
                        graph.player.recovering(exoPlayer)
                        scope.launch {
                            val recovered = try {
                                graph.player.recoverLocalCopy(exoPlayer, item)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                false
                            }
                            if (!recovered &&
                                exoPlayer.currentMediaItem?.let { it.mediaId == item.mediaId && it.localConfiguration?.uri == uri } == true
                            ) {
                                terminal(if (isJaLocal) JaFailure.MEDIA else null)
                            }
                        }
                    }
                    return
                }
                val changed = generateSequence<Throwable>(error) { it.cause }.filterIsInstance<JaMediaKindChanged>().firstOrNull()
                if (changed != null && uri != null && recovery.tryRetry(item.mediaId)) {
                    graph.player.recovering(exoPlayer)
                    val index = exoPlayer.currentMediaItemIndex
                    val position = exoPlayer.currentPosition.coerceAtLeast(0L)
                    val address = uri.buildUpon().clearQuery().apply {
                        for (key in uri.queryParameterNames - "kind") appendQueryParameter(key, uri.getQueryParameter(key))
                        appendQueryParameter("kind", changed.kind.name)
                    }.build()
                    exoPlayer.replaceMediaItem(index, item.buildUpon().setUri(address)
                        .setMimeType(MimeTypes.APPLICATION_M3U8.takeIf { changed.kind == JaMediaKind.HLS }).build())
                    exoPlayer.seekTo(index, position)
                    exoPlayer.prepare()
                    return
                }
                val jaError = generateSequence<Throwable>(error) { it.cause }.filterIsInstance<JapaneseAsmrException>().firstOrNull()
                val invalid = jaError?.failure
                if (jaError?.isJapaneseTerminalError() == true) {
                    terminal(jaError.failure)
                    return
                }
                if ((scheme == "bilibili" || scheme == "asmr" || scheme == "dlsite" || scheme == "remote" || scheme == "japaneseasmr") &&
                    recovery.tryRetry(item.mediaId)
                ) {
                    graph.player.recovering(exoPlayer)
                    if (scheme == "japaneseasmr") uri?.getQueryParameter("post")?.let(graph.japaneseAsmr::invalidate)
                    val index = exoPlayer.currentMediaItemIndex
                    val position = exoPlayer.currentPosition.coerceAtLeast(0L)
                    exoPlayer.seekTo(index, position)
                    exoPlayer.prepare()
                } else if (scheme == "japaneseasmr" || invalid != null) {
                    terminal(invalid ?: JaFailure.MEDIA)
                } else {
                    terminal()
                }
            }
        })
        player = exoPlayer
        // Session 必须在 onCreate 返回前建好：onBind 经 onGetSession 取它。
        val unlock = SessionCommand(ACTION_UNLOCK_DESKTOP_SUBTITLE, Bundle.EMPTY)
        val button = CommandButton.Builder(CommandButton.ICON_SUBTITLES)
            .setSessionCommand(unlock)
            .setDisplayName(getString(R.string.player_unlock_desktop_subtitle)).build()
        val mediaSession = MediaSession.Builder(this, exoPlayer)
            .setCallback(object : MediaSession.Callback {
                override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
                    val base = super.onConnect(session, controller)
                    if (!base.isAccepted || !(controller.isTrusted || session.isMediaNotificationController(controller))) return base
                    return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                        .setAvailableSessionCommands(base.availableSessionCommands.buildUpon().add(unlock).build())
                        .setAvailablePlayerCommands(base.availablePlayerCommands).build()
                }

                override fun onCustomCommand(
                    session: MediaSession, controller: MediaSession.ControllerInfo, command: SessionCommand, args: Bundle,
                ): com.google.common.util.concurrent.ListenableFuture<SessionResult> {
                    if (command != unlock || !(controller.isTrusted || session.isMediaNotificationController(controller))) {
                        return super.onCustomCommand(session, controller, command, args)
                    }
                    graph.subtitleDisplay.unlockDesktop()
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }
            }).build()
        session = mediaSession
        scope.launch {
            graph.subtitleDisplay.desktop.map { it.showUnlockHint }.distinctUntilChanged().collect { locked ->
                mediaSession.setMediaButtonPreferences(if (locked) listOf(button) else emptyList())
            }
        }
        subtitles = PlaybackSubtitles(
            this, scope, exoPlayer, graph.currentSubtitles, graph.subtitleDisplay,
            onDesktopUnavailable = { graph.show(R.string.player_error_desktop_overlay) },
        )
        val restoreGeneration = coordinator.ownership.queueGeneration
        restoreJob = scope.launch {
            try {
                coordinator.coldRestore(exoPlayer, restoreGeneration)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                graph.showRaw(playbackErrorDetail(error, ::resolve) ?: getString(R.string.player_error_restore))
            }
        }
        scope.launch {
            var unresolved = emptySet<Long>()
            graph.db.queue().observe().collect { rows ->
                val missing = rows.filter { it.hasUnresolvedAsmrIdentity() }.map { it.queueItemId }.toSet()
                if ((missing - unresolved).isNotEmpty()) graph.show(R.string.player_error_missing_audio_address)
                unresolved = missing
                coordinator.locked {
                    if (graph.db.queue().snapshot() == rows) checkpoints.refresh(rows)
                }
            }
        }
        scope.launch {
            queueRefreshes(
                graph.db.queue().observe(), graph.downloads.observe(), graph.db.jaChapterSplits().observePlaybackPaths(),
            ).map { rows ->
                withContext(Dispatchers.IO) {
                    queueRefreshSnapshot(rows) to rows.asSequence().filter { it.hasRefreshableMedia() }
                        .associate { it.queueItemId to it.resolveMediaItem(this@PlaybackService) }
                }
            }.collect { (expected, replacements) ->
                graph.player.withQueueLock {
                    if (coordinator.ownership.trialOwnershipToken != null ||
                        queueRefreshSnapshot(graph.db.queue().snapshot()) != expected
                    ) return@withQueueLock
                    for (index in 0 until exoPlayer.mediaItemCount) {
                        val old = exoPlayer.getMediaItemAt(index)
                        val resolved = replacements[old.mediaId.toLongOrNull()] ?: continue
                        val candidate = resolved.item
                        val oldUri = old.localConfiguration?.uri
                        val candidateUri = candidate.localConfiguration?.uri
                        if (!shouldApplyQueueMediaReplacement(
                                oldUri = oldUri?.toString(),
                                oldMime = old.localConfiguration?.mimeType,
                                isJaLocalCopy = old.mediaMetadata.extras?.getBoolean(EXTRA_JA_LOCAL_COPY) == true,
                                isBiliLocalCopy = old.mediaMetadata.extras?.getBoolean(EXTRA_BILI_LOCAL_COPY) == true,
                                candidateUri = candidateUri?.toString(),
                                candidateMime = candidate.localConfiguration?.mimeType,
                                persistedLocalUri = resolved.persistedLocal?.toString(),
                            )
                        ) continue
                        val current = index == exoPlayer.currentMediaItemIndex
                        val position = exoPlayer.currentPosition
                        val requestedPlay = exoPlayer.playWhenReady
                        exoPlayer.replaceMediaItem(index, candidate)
                        if (current) {
                            exoPlayer.seekTo(index, position)
                            if (exoPlayer.playbackState == Player.STATE_IDLE) exoPlayer.prepare()
                            exoPlayer.playWhenReady = requestedPlay
                        }
                    }
                }
            }
        }
        scope.launch {
            while (isActive) {
                delay(5_000)
                if (!isTrialMediaId(exoPlayer.currentMediaItem?.mediaId)) {
                    checkpoints.checkpoint(exoPlayer, SnapshotReason.HEARTBEAT)
                }
            }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        subtitles?.relayout()
    }

    private fun finalCheckpoint() {
        val current = player ?: return
        if (isTrialMediaId(current.currentMediaItem?.mediaId)) return
        client.coordinator.checkpoints.checkpoint(current, SnapshotReason.DESTROY)
    }

    override fun onTaskRemoved(rootIntent: android.content.Intent?) {
        finalCheckpoint()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        rewind.clear()
        boost.release()
        client.dismissRecoveryPlan()
        client.coordinator.abLoop?.clear()
        client.coordinator.abLoop = null
        client.coordinator.sleep?.cancel()
        client.coordinator.sleep = null
        client.coordinator.repeat.value = Player.REPEAT_MODE_OFF
        client.coordinator.speed.value = 1f
        finalCheckpoint()
        if (isTrialMediaId(player?.currentMediaItem?.mediaId)) client.coordinator.releaseTrial()
        restoreJob?.cancel()
        restoreJob = null
        subtitles?.close()
        subtitles = null
        scope.cancel()
        session?.release()
        session = null
        player?.release()
        player = null
        super.onDestroy()
    }

    private fun Throwable.isJapaneseTerminalError() = generateSequence(this) { it.cause }.any {
        it is JaMediaKindChanged || it is JapaneseAsmrException && it.failure in setOf(
            JaFailure.VERIFY, JaFailure.MEDIA_VERIFY, JaFailure.MISSING, JaFailure.GONE,
            JaFailure.MEDIA_GONE, JaFailure.WORK_FILE_MISSING, JaFailure.SPLIT_FILE_MISSING, JaFailure.REOPEN, JaFailure.UNSAFE,
        )
    }

    private fun playbackErrorMessage(error: PlaybackException): String =
        playbackErrorDetail(error, ::resolve) ?: getString(R.string.player_error_playback)


}

internal fun playbackErrorDetail(error: Throwable, resolve: (TextRef) -> String): String? =
    generateSequence(error) { it.cause }
        .mapNotNull { (it as? UserFacingError)?.userText ?: it.message?.let(TextRef::Raw) }
        .map { resolve(it).trim() }
        .lastOrNull {
            it.isNotEmpty() && "://" !in it && "res:#" !in it &&
                "Source error" !in it && !it.startsWith("androidx.media3")
        }
