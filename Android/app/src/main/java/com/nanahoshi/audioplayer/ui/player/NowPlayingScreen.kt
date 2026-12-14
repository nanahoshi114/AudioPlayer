package com.nanahoshi.audioplayer.ui.player

import com.nanahoshi.audioplayer.AudioPlayerApplication
import com.nanahoshi.audioplayer.text.asString
import com.nanahoshi.audioplayer.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.lazy.items
import com.nanahoshi.audioplayer.data.db.DownloadStatus
import com.nanahoshi.audioplayer.data.matches
import com.nanahoshi.audioplayer.data.operation
import com.nanahoshi.audioplayer.data.SubtitleTask
import com.nanahoshi.audioplayer.playback.SubtitleLanguageDelete
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.CollectionsBookmark
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.outlined.CollectionsBookmark
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Subtitles
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.WatchLater
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.WatchLater
import androidx.compose.material3.HorizontalDivider
import com.nanahoshi.audioplayer.data.BedtimeAnchor
import com.nanahoshi.audioplayer.data.WorkReturnTarget
import com.nanahoshi.audioplayer.playback.SleepTimerState
import com.nanahoshi.audioplayer.playback.SubtitleDisplayMode
import com.nanahoshi.audioplayer.playback.PlaybackPhase
import com.nanahoshi.audioplayer.playback.PlaybackRecoveryOption
import com.nanahoshi.audioplayer.playback.PlaybackRecoveryPlan
import com.nanahoshi.audioplayer.playback.PlayerUiState
import com.nanahoshi.audioplayer.playback.TrialSessionState
import com.nanahoshi.audioplayer.data.ConfirmedSubtitlePlan
import com.nanahoshi.audioplayer.data.TaskKey
import com.nanahoshi.audioplayer.data.TaskKind
import com.nanahoshi.audioplayer.data.TaskProgressSnapshot
import com.nanahoshi.audioplayer.data.TrackSource
import com.nanahoshi.audioplayer.data.db.QueuedTrack
import com.nanahoshi.audioplayer.data.db.TrackEntity
import com.nanahoshi.audioplayer.data.db.TranslateMark
import com.nanahoshi.audioplayer.data.db.WhisperJobEntity
import com.nanahoshi.audioplayer.data.effectiveWhisperBase
import com.nanahoshi.audioplayer.data.fraction
import com.nanahoshi.audioplayer.japaneseasmr.JapaneseAsmrClient
import com.nanahoshi.audioplayer.text.PersistedErrors
import com.nanahoshi.audioplayer.playback.SubtitleCue
import com.nanahoshi.audioplayer.playback.hasTranslation
import com.nanahoshi.audioplayer.playback.indexAt
import com.nanahoshi.audioplayer.playback.line
import com.nanahoshi.audioplayer.playback.playbackProgress
import com.nanahoshi.audioplayer.playback.playbackSeekPosition
import com.nanahoshi.audioplayer.playback.textAt
import com.nanahoshi.audioplayer.ui.components.AppAssistChip
import com.nanahoshi.audioplayer.ui.components.AppOutlinedButton
import com.nanahoshi.audioplayer.ui.components.AppPrimaryButton
import com.nanahoshi.audioplayer.ui.components.AppTextButton
import com.nanahoshi.audioplayer.ui.components.AppTonalButton
import com.nanahoshi.audioplayer.ui.components.AppTopBar
import com.nanahoshi.audioplayer.ui.components.BookmarkExportDialog
import com.nanahoshi.audioplayer.ui.components.ChapterSplitConfirmDialog
import com.nanahoshi.audioplayer.ui.components.ChapterSplitProgressDialog
import com.nanahoshi.audioplayer.ui.components.ConfirmActionDialog
import com.nanahoshi.audioplayer.ui.components.CoverImage
import com.nanahoshi.audioplayer.ui.components.DeleteSubtitleLanguageDialog
import com.nanahoshi.audioplayer.ui.components.EmptyState
import com.nanahoshi.audioplayer.ui.components.InfoNoticeDialog
import com.nanahoshi.audioplayer.ui.components.ModalSheetHeader
import com.nanahoshi.audioplayer.ui.components.RoundedProgress
import com.nanahoshi.audioplayer.ui.components.SegmentedTabBar
import com.nanahoshi.audioplayer.ui.components.SourceBadge
import com.nanahoshi.audioplayer.ui.components.StatusBadge
import com.nanahoshi.audioplayer.ui.components.StatusTone
import com.nanahoshi.audioplayer.ui.components.SubtitleSearchSheet
import com.nanahoshi.audioplayer.ui.components.formatDuration
import com.nanahoshi.audioplayer.ui.components.ReorderableRowSurface
import com.nanahoshi.audioplayer.ui.components.pressScale
import com.nanahoshi.audioplayer.ui.components.rememberLocalNetworkAccess
import com.nanahoshi.audioplayer.ui.components.rememberOptimisticReorderList
import com.nanahoshi.audioplayer.ui.components.reorderableAnimateModifier
import com.nanahoshi.audioplayer.ui.rememberNotificationPermissionRequester
import com.nanahoshi.audioplayer.ui.theme.LocalDarkTheme
import com.nanahoshi.audioplayer.ui.theme.LocalReduceMotion
import com.nanahoshi.audioplayer.ui.theme.Motion
import com.nanahoshi.audioplayer.ui.theme.SubtitleLarge
import com.nanahoshi.audioplayer.ui.theme.SubtitleReader
import com.nanahoshi.audioplayer.ui.theme.pressSpec
import kotlinx.coroutines.launch
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun NowPlayingScreen(
    onBack: () -> Unit,
    onVerifyJapaneseAsmr: (String, Long, String?) -> Unit,
    viewModel: PlayerViewModel = viewModel(),
    coverModifier: Modifier = Modifier,
    onOpenCollection: (com.nanahoshi.audioplayer.bilibili.BiliCollection) -> Unit = {},
    onOpenLibraryWork: (Long) -> Unit = {},
    onOpenBiliVideo: (Long) -> Unit = {},
    onOpenLibraryFolder: (Long?) -> Unit = {},
    onOpenOnlineWork: (String) -> Unit = {},
    onOpenModelSettings: () -> Unit = {},
    onOpenTranslateSettings: () -> Unit = onOpenModelSettings,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val trialSession by viewModel.trialSession.collectAsStateWithLifecycle()
    val subtitlePrepReadiness by viewModel.subtitlePrepReadiness.collectAsStateWithLifecycle()
    val pendingSubtitlePlan by viewModel.pendingSubtitlePlan.collectAsStateWithLifecycle()
    val wrongTargetPrompt by viewModel.wrongTargetPrompt.collectAsStateWithLifecycle()
    val activeWhisperJob by viewModel.activeWhisperJob.collectAsStateWithLifecycle()
    val failedWhisperJob by viewModel.failedWhisperJob.collectAsStateWithLifecycle()
    val taskProgress by viewModel.taskProgress.collectAsStateWithLifecycle()
    val workReturnTarget by viewModel.workReturnTarget.collectAsStateWithLifecycle()
    val currentContentKey by viewModel.currentContentKey.collectAsStateWithLifecycle()
    val isCurrentFavorite by viewModel.isCurrentFavorite.collectAsStateWithLifecycle()
    val isCurrentWatchLater by viewModel.isCurrentWatchLater.collectAsStateWithLifecycle()
    val bookmarks by viewModel.bookmarksForCurrentItem.collectAsStateWithLifecycle()
    val subtitleDisplayMode by viewModel.subtitleDisplayMode.collectAsStateWithLifecycle()
    val subtitleOffsetMs by viewModel.subtitleOffsetMs.collectAsStateWithLifecycle()
    val readerFontScale by viewModel.readerFontScale.collectAsStateWithLifecycle()
    val readerLineSpacing by viewModel.readerLineSpacing.collectAsStateWithLifecycle()
    val desktopSubtitlesEnabled by viewModel.desktopSubtitlesEnabled.collectAsStateWithLifecycle()
    val desktopLocked by viewModel.desktopLocked.collectAsStateWithLifecycle()
    val showDesktopUnlockHint by viewModel.showDesktopUnlockHint.collectAsStateWithLifecycle()
    val repeatMode by viewModel.repeatMode.collectAsStateWithLifecycle()
    val playbackSpeed by viewModel.playbackSpeed.collectAsStateWithLifecycle()
    val channelMode by viewModel.channelMode.collectAsStateWithLifecycle()
    val channelStatus by viewModel.channelStatus.collectAsStateWithLifecycle()
    val playbackTuning by viewModel.playbackTuning.collectAsStateWithLifecycle()
    val recoveryPlan by viewModel.recoveryPlan.collectAsStateWithLifecycle()
    val abLoopState by viewModel.abLoopState.collectAsStateWithLifecycle()
    val bedtimeAnchor by viewModel.bedtimeAnchor.collectAsStateWithLifecycle()
    val sleepTimerState by viewModel.sleepTimerState.collectAsStateWithLifecycle()
    val jaFailure by viewModel.client.jaPlaybackFailure.collectAsStateWithLifecycle()
    jaFailure?.takeIf { it.queueId == state.queueItemId }?.let { failure ->
        val verifyPost = failure.postId?.takeIf { failure.reason == com.nanahoshi.audioplayer.japaneseasmr.JaFailure.VERIFY }
        val close = { viewModel.client.dismissJaPlaybackFailure(failure) }
        if (verifyPost != null) {
            ConfirmActionDialog(
                message = stringResource(failure.messageRes),
                confirmLabel = stringResource(R.string.download_verify_continue),
                dismissLabel = stringResource(R.string.common_close),
                destructive = false,
                onConfirm = {
                    close()
                    onVerifyJapaneseAsmr(JapaneseAsmrClient.postUrl(verifyPost), failure.queueId, failure.mediaKey)
                },
                onDismiss = close,
            )
        } else {
            InfoNoticeDialog(
                message = stringResource(failure.messageRes),
                confirmLabel = stringResource(R.string.common_close),
                onDismiss = close,
            )
        }
    }
    val collectionLink by viewModel.collectionLink.collectAsStateWithLifecycle()
    val queue by viewModel.queue.collectAsStateWithLifecycle(emptyList())
    val queueUndoEvent by viewModel.client.queueUndoEvent.collectAsStateWithLifecycle()
    val remaining by viewModel.client.sleepRemainingMs.collectAsStateWithLifecycle()
    val sleepNoticeAtMs by viewModel.client.sleepNoticeAtMs.collectAsStateWithLifecycle()
    var sleepDialog by remember { mutableStateOf(false) }
    var queueExpanded by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    val queueSheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val queueScope = rememberCoroutineScope()
    DisposableEffect(queueExpanded) {
        viewModel.client.setQueueSheetVisible(queueExpanded)
        onDispose {
            if (queueExpanded) viewModel.client.setQueueSheetVisible(false)
        }
    }
    fun closeQueue() {
        queueScope.launch { queueSheet.hide() }.invokeOnCompletion {
            if (!queueSheet.isVisible) queueExpanded = false
        }
    }
    val subtitleState by viewModel.subtitles.collectAsStateWithLifecycle()
    val subtitleSelection by viewModel.subtitleSelection.collectAsStateWithLifecycle()
    val selected = subtitleSelection.queueItemId == state.queueItemId
    val loaded = if (selected) subtitleState.forItem(state.queueItemId) else null
    val current = queue.find { it.queueItemId == state.queueItemId }
    // 点击时快照曲目身份；字幕弹层和确认框在自动切歌后仍操作原来那一首。
    var pickerRequest by remember { mutableStateOf<QueuedTrack?>(null) }
    var pickerTitle by remember { mutableStateOf("") }
    var pickerResolution by remember { mutableStateOf<SubtitlePickerResolution?>(null) }
    fun openSubtitlePicker() {
        val row = current ?: return
        pickerRequest = row
        pickerTitle = row.title.ifBlank { state.title }
        pickerResolution = SubtitlePickerResolution.Loading
    }
    LaunchedEffect(pickerRequest) {
        val row = pickerRequest ?: return@LaunchedEffect
        pickerResolution = run {
            val track = viewModel.trackForQueueItem(row)
            track?.takeIf { it.id > 0L }?.let { SubtitlePickerResolution.Ready(it) }
                ?: SubtitlePickerResolution.Unlisted
        }
    }
    val chapters by viewModel.chapters.collectAsStateWithLifecycle()
    val canSplitCurrent by viewModel.canSplitCurrent.collectAsStateWithLifecycle()
    val splitPreview by viewModel.splitPreview.collectAsStateWithLifecycle()
    val splitTaskState by viewModel.splitTaskState.collectAsStateWithLifecycle()
    var chaptersOpen by remember(state.queueItemId) { mutableStateOf(false) }
    val chapter = chapters.lastOrNull { it.startMs <= state.positionMs }
    val totalDurationMs = state.durationMs.takeIf { it > 0L } ?: current?.durationMs?.takeIf { it > 0L }
    if (chaptersOpen && chapters.isNotEmpty()) {
        ModalBottomSheet(
            onDismissRequest = { chaptersOpen = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            dragHandle = null,
            sheetGesturesEnabled = false,
        ) {
            ModalSheetHeader(
                title = stringResource(R.string.player_chapters),
                onDismiss = { chaptersOpen = false },
                titleStyle = MaterialTheme.typography.titleLarge,
                showDivider = false,
            )
            if (canSplitCurrent) {
                AppTonalButton(
                    text = stringResource(R.string.player_split_chapters),
                    leadingIcon = Icons.Default.ContentCut,
                    onClick = {
                        chaptersOpen = false
                        viewModel.requestSplitCurrent()
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 480.dp).navigationBarsPadding()) {
                itemsIndexed(chapters, key = { _, entry -> entry.startMs }) { index, entry ->
                    val startText = formatDuration(entry.startMs)
                    val chapterDurationMs = if (index < chapters.lastIndex) {
                        (chapters[index + 1].startMs - entry.startMs).takeIf { it > 0L }
                    } else {
                        totalDurationMs?.let { (it - entry.startMs).takeIf { span -> span > 0L } }
                    }
                    ListItem(
                        headlineContent = { Text(entry.title) },
                        supportingContent = {
                            Text(
                                if (chapterDurationMs != null) {
                                    stringResource(
                                        R.string.player_chapter_time_with_duration,
                                        startText,
                                        formatDuration(chapterDurationMs),
                                    )
                                } else {
                                    startText
                                },
                            )
                        },
                        colors = ListItemDefaults.colors(
                            containerColor = if (entry == chapter) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
                        ),
                        modifier = Modifier.clickable { viewModel.client.seekTo(entry.startMs) },
                    )
                }
            }
        }
    }
    val translationJobs by viewModel.translationJobs.collectAsStateWithLifecycle(emptyList())
    val subtitleTask = current?.let { row ->
        translationJobs.firstOrNull {
            it.status in setOf(DownloadStatus.QUEUED, DownloadStatus.RUNNING) &&
                it.matches(row, loaded?.generatedFingerprint)
        }
    }
    val subtitleBusy = subtitleTask != null || activeWhisperJob != null
    val cues = loaded?.cues.orEmpty()
    val effectiveDisplayMode = if (selected) subtitleDisplayMode else SubtitleDisplayMode.TRANSLATED
    val subtitle = cues.lastOrNull { state.positionMs in it.startMs until it.endMs }
        ?.line(effectiveDisplayMode).orEmpty()
    var showSubtitles by remember { mutableStateOf(false) }
    var moreMenu by remember { mutableStateOf(false) }
    var audioTuningSheet by remember { mutableStateOf(false) }
    var bookmarksSheet by remember { mutableStateOf(false) }
    var bookmarkExportText by remember { mutableStateOf<String?>(null) }
    var subtitleSearchOpen by remember { mutableStateOf(false) }
    var subtitleSearchInitialQuery by remember { mutableStateOf("") }
    var confirmDesktopLock by remember { mutableStateOf(false) }
    var awaitingOverlayReturn by rememberSaveable { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<PendingSubtitleDelete?>(null) }
    var pendingClearBindingTrackId by remember(state.queueItemId) { mutableStateOf<Long?>(null) }
    var pendingAltRecovery by remember(state.queueItemId, recoveryPlan?.generation) {
        mutableStateOf<PlaybackRecoveryOption.AltSourceTrack?>(null)
    }
    fun requestSubtitleDelete(mode: SubtitleDeleteMode) {
        current?.let {
            pendingDelete = PendingSubtitleDelete(it, mode, loaded?.generatedFingerprint, loaded?.overlayOutputName)
        }
    }
    var fullTitle by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val appGraph = remember(context) { (context.applicationContext as AudioPlayerApplication).graph }
    val localNetwork = rememberLocalNetworkAccess { viewModel.reportLocalNetworkDenied() }
    val notificationPermission = rememberNotificationPermissionRequester()
    var prepWantTranslate by rememberSaveable { mutableStateOf(false) }
    var prepForceRegenerate by rememberSaveable { mutableStateOf(false) }
    var awaitingSettingsReturn by rememberSaveable { mutableStateOf(false) }
    fun openSubtitlePrep(translate: Boolean, forceRegenerate: Boolean = false, targetRow: QueuedTrack? = current) {
        prepWantTranslate = translate
        prepForceRegenerate = forceRegenerate
        viewModel.openSubtitlePrep(
            translate = translate,
            forceRegenerate = forceRegenerate,
            targetRow = targetRow,
        )
    }
    fun toggleDesktopSubtitles() {
        val target = !desktopSubtitlesEnabled
        if (!viewModel.setDesktopSubtitlesEnabled(target) && target) {
            awaitingOverlayReturn = true
            viewModel.showMessage(R.string.player_error_desktop_overlay)
            runCatching {
                context.startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:${context.packageName}"),
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }.onFailure { awaitingOverlayReturn = false }
        }
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentPendingPlan by rememberUpdatedState(pendingSubtitlePlan)
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                if (awaitingOverlayReturn) {
                    awaitingOverlayReturn = false
                    viewModel.setDesktopSubtitlesEnabled(true)
                }
                if (awaitingSettingsReturn || currentPendingPlan != null) {
                    awaitingSettingsReturn = false
                    currentPendingPlan?.let { parked ->
                        prepWantTranslate = parked.wantTranslate
                        prepForceRegenerate = parked.forceRegenerate
                    }
                    viewModel.resumePendingSubtitlePlan()
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    WhisperPromptDialog(viewModel)
    if (fullTitle) {
        InfoNoticeDialog(
            title = stringResource(R.string.player_edit_title),
            message = listOfNotNull(
                state.title,
                state.artist.takeIf { it.isNotBlank() },
            ).joinToString("\n\n"),
            onDismiss = { fullTitle = false },
            scrollable = true,
        )
    }
    pendingDelete?.let { target ->
        if (target.mode == SubtitleDeleteMode.ALL_GENERATED) {
            ConfirmActionDialog(
                message = stringResource(R.string.player_delete_generated_subtitle_confirm),
                confirmLabel = stringResource(R.string.common_delete),
                destructive = true,
                onConfirm = {
                    pendingDelete = null
                    if (target.row.queueItemId == state.queueItemId && loaded?.hasManualBinding != true) {
                        showSubtitles = false
                    }
                    viewModel.discardGeneratedSubtitles(target.row)
                },
                onDismiss = { pendingDelete = null },
            )
        } else {
            val langTarget = if (target.mode == SubtitleDeleteMode.CHINESE_ONLY) {
                SubtitleLanguageDelete.CHINESE
            } else {
                SubtitleLanguageDelete.ORIGINAL
            }
            DeleteSubtitleLanguageDialog(
                target = langTarget,
                translationOverlay = target.generatedFingerprint == null,
                onConfirm = {
                    pendingDelete = null
                    viewModel.deleteSubtitleLanguage(
                        target.generatedFingerprint,
                        target.overlayOutputName,
                        langTarget,
                    )
                },
                onDismiss = { pendingDelete = null },
            )
        }
    }
    if (confirmClear) {
        ConfirmActionDialog(
            message = stringResource(R.string.player_clear_queue_confirm),
            confirmLabel = stringResource(R.string.player_clear_queue),
            destructive = true,
            onConfirm = {
                confirmClear = false
                viewModel.client.clearQueue()
                closeQueue()
            },
            onDismiss = { confirmClear = false },
        )
    }
    val dark = LocalDarkTheme.current
    val reduce = LocalReduceMotion.current
    LaunchedEffect(state.hasMedia) {
        if (!state.hasMedia) showSubtitles = false
    }
    val primaryGlow = MaterialTheme.colorScheme.primaryContainer.copy(alpha = if (dark) 0.34f else 0.42f)
    val tertiaryGlow = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = if (dark) 0.22f else 0.26f)
    Box(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .drawBehind {
                drawRect(
                    Brush.radialGradient(
                        colors = listOf(primaryGlow, Color.Transparent),
                        center = Offset(size.width * 0.2f, size.height * 0.14f),
                        radius = size.maxDimension * 0.62f,
                    ),
                )
                drawRect(
                    Brush.radialGradient(
                        colors = listOf(tertiaryGlow, Color.Transparent),
                        center = Offset(size.width * 0.85f, size.height * 0.56f),
                        radius = size.maxDimension * 0.52f,
                    ),
                )
            },
    ) {
        if (!state.hasMedia) {
            Column(Modifier.fillMaxSize()) {
                AppTopBar(
                    title = stringResource(R.string.player_now_playing),
                    onBack = onBack,
                    containerColor = Color.Transparent,
                )
                EmptyState(
                    title = stringResource(R.string.player_empty_no_track_title),
                    message = stringResource(R.string.player_empty_no_track_message),
                    modifier = Modifier.fillMaxSize(),
                )
            }
        } else {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val compactHeight = maxHeight < 400.dp
                Column(Modifier.fillMaxSize()) {
                    AnimatedContent(
                        targetState = showSubtitles,
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        transitionSpec = {
                            if (reduce) {
                                EnterTransition.None togetherWith ExitTransition.None
                            } else {
                                fadeIn(tween(Motion.medium, easing = Motion.enter)) togetherWith
                                    fadeOut(tween(Motion.short, easing = Motion.exit))
                            }
                        },
                        label = "playerStage",
                    ) { subtitlesVisible ->
                        if (!subtitlesVisible) {
                            val swipeDismissEnabled = !(
                                queueExpanded ||
                                    chaptersOpen ||
                                    audioTuningSheet ||
                                    bookmarksSheet ||
                                    sleepDialog ||
                                    fullTitle ||
                                    moreMenu ||
                                    confirmDesktopLock ||
                                    confirmClear ||
                                    pendingDelete != null ||
                                    pendingClearBindingTrackId != null ||
                                    pendingAltRecovery != null ||
                                    pickerRequest != null ||
                                    subtitleSearchOpen ||
                                    bookmarkExportText != null ||
                                    subtitlePrepReadiness != null ||
                                    pendingSubtitlePlan != null ||
                                    wrongTargetPrompt != null ||
                                    splitPreview != null ||
                                    splitTaskState != null ||
                                    viewModel.whisperPrompt != null ||
                                    viewModel.translatePrompt ||
                                    jaFailure?.queueId == state.queueItemId
                                )
                            val coverScrollState = rememberScrollState()
                            val density = LocalDensity.current
                            val swipeHaptic = LocalHapticFeedback.current
                            val thresholdPx = with(density) { 112.dp.toPx() }
                            val velocityThresholdPx = with(density) { 900.dp.toPx() }
                            val minDragForFlingPx = with(density) { 28.dp.toPx() }
                            var rawDragOffsetPx by remember { mutableFloatStateOf(0f) }
                            var swipeDragging by remember { mutableStateOf(false) }
                            val latestSwipeEnabled by rememberUpdatedState(swipeDismissEnabled)
                            val latestOnBack by rememberUpdatedState(onBack)
                            val settledOffsetPx by animateFloatAsState(
                                targetValue = if (reduce) 0f else dampenedSwipeOffset(rawDragOffsetPx),
                                animationSpec = if (reduce || swipeDragging) snap() else spring(dampingRatio = 0.78f, stiffness = 420f),
                                label = "nowPlayingSwipeOffset",
                            )
                            val displayOffsetPx = if (reduce) 0f else if (swipeDragging) dampenedSwipeOffset(rawDragOffsetPx) else settledOffsetPx
                            val swipeConnection = remember(coverScrollState, thresholdPx, velocityThresholdPx, minDragForFlingPx) {
                                object : NestedScrollConnection {
                                    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                                        if (!latestSwipeEnabled || source != NestedScrollSource.UserInput) return Offset.Zero
                                        if (rawDragOffsetPx > 0f && available.y < 0f) {
                                            swipeDragging = true
                                            val consumedY = available.y.coerceAtLeast(-rawDragOffsetPx)
                                            rawDragOffsetPx = (rawDragOffsetPx + consumedY).coerceAtLeast(0f)
                                            return Offset(0f, consumedY)
                                        }
                                        return Offset.Zero
                                    }

                                    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                                        if (!latestSwipeEnabled || source != NestedScrollSource.UserInput) return Offset.Zero
                                        if (coverScrollState.value == 0 && available.y > 0f) {
                                            swipeDragging = true
                                            rawDragOffsetPx += available.y
                                            return Offset(0f, available.y)
                                        }
                                        return Offset.Zero
                                    }

                                    override suspend fun onPreFling(available: Velocity): Velocity {
                                        if (rawDragOffsetPx <= 0f) return Velocity.Zero
                                        val dismissed = latestSwipeEnabled && shouldDismissNowPlayingSwipe(
                                            dragOffsetPx = rawDragOffsetPx,
                                            velocityYPx = available.y,
                                            thresholdPx = thresholdPx,
                                            velocityThresholdPx = velocityThresholdPx,
                                            minDragForFlingPx = minDragForFlingPx,
                                        )
                                        swipeDragging = false
                                        rawDragOffsetPx = 0f
                                        if (dismissed) {
                                            swipeHaptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            latestOnBack()
                                        }
                                        return available
                                    }
                                }
                            }
                            LaunchedEffect(swipeDismissEnabled) {
                                if (!swipeDismissEnabled && (rawDragOffsetPx != 0f || swipeDragging)) {
                                    swipeDragging = false
                                    rawDragOffsetPx = 0f
                                }
                            }
                            Column(
                                Modifier
                                    .fillMaxSize()
                                    .nestedScroll(swipeConnection)
                                    .graphicsLayer {
                                        if (!reduce && displayOffsetPx > 0f) {
                                            translationY = displayOffsetPx
                                            alpha = 1f - (displayOffsetPx / (thresholdPx * 3f)).coerceIn(0f, 0.25f)
                                        }
                                    },
                            ) {
                                AppTopBar(
                                    title = stringResource(R.string.player_now_playing),
                                    onBack = onBack,
                                    containerColor = Color.Transparent,
                                    modifier = Modifier.pointerInput(coverScrollState) {
                                        var velocityTracker: VelocityTracker? = null
                                        detectVerticalDragGestures(
                                            onDragStart = {
                                                if (latestSwipeEnabled && coverScrollState.value == 0) {
                                                    swipeDragging = true
                                                    velocityTracker = VelocityTracker()
                                                }
                                            },
                                            onDragCancel = {
                                                swipeDragging = false
                                                rawDragOffsetPx = 0f
                                                velocityTracker = null
                                            },
                                            onDragEnd = {
                                                val velocityY = velocityTracker?.calculateVelocity()?.y ?: 0f
                                                velocityTracker = null
                                                val dismissed = latestSwipeEnabled && shouldDismissNowPlayingSwipe(
                                                    dragOffsetPx = rawDragOffsetPx,
                                                    velocityYPx = velocityY,
                                                    thresholdPx = thresholdPx,
                                                    velocityThresholdPx = velocityThresholdPx,
                                                    minDragForFlingPx = minDragForFlingPx,
                                                )
                                                swipeDragging = false
                                                rawDragOffsetPx = 0f
                                                if (dismissed) {
                                                    swipeHaptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                    latestOnBack()
                                                }
                                            },
                                            onVerticalDrag = { change, dragAmount ->
                                                if (!latestSwipeEnabled || coverScrollState.value != 0) return@detectVerticalDragGestures
                                                velocityTracker?.addPosition(change.uptimeMillis, change.position)
                                                val next = (rawDragOffsetPx + dragAmount).coerceAtLeast(0f)
                                                if (next != rawDragOffsetPx) {
                                                    rawDragOffsetPx = next
                                                    change.consume()
                                                }
                                            },
                                        )
                                    },
                                    actions = {
                                        current?.takeIf { it.source == TrackSource.JAPANESE_ASMR }?.let { row ->
                                            val postId = row.workno?.takeIf { id -> id.isNotEmpty() && id.all { it in '0'..'9' } }
                                                ?: return@let
                                            IconButton(onClick = {
                                                onVerifyJapaneseAsmr(JapaneseAsmrClient.postUrl(postId), row.queueItemId, row.fileKey)
                                            }) {
                                                Icon(Icons.Default.OpenInBrowser, contentDescription = stringResource(R.string.a11y_verify_current_post))
                                            }
                                        }
                                        current?.let { SourceBadge(it.source, Modifier.padding(end = 4.dp)) }
                                        val activeCollection = com.nanahoshi.audioplayer.playback.playingBiliCollection(current, collectionLink)
                                        Box {
                                            IconButton(onClick = { moreMenu = true }) {
                                                Icon(
                                                    Icons.Default.MoreVert,
                                                    contentDescription = stringResource(R.string.a11y_player_more),
                                                )
                                            }
                                            DropdownMenu(
                                                expanded = moreMenu,
                                                onDismissRequest = { moreMenu = false },
                                            ) {
                                                workReturnTarget?.let { target ->
                                                    val returnLabelRes = when (target) {
                                                        is WorkReturnTarget.Work -> R.string.player_return_to_work
                                                        is WorkReturnTarget.BiliVideo -> R.string.player_return_to_video
                                                        is WorkReturnTarget.Folder -> R.string.player_return_to_folder
                                                    }
                                                    DropdownMenuItem(
                                                        text = { Text(stringResource(returnLabelRes)) },
                                                        leadingIcon = { Icon(Icons.Default.FolderOpen, contentDescription = null) },
                                                        onClick = {
                                                            moreMenu = false
                                                            when (target) {
                                                                is WorkReturnTarget.Work -> onOpenLibraryWork(target.folderId)
                                                                is WorkReturnTarget.BiliVideo -> onOpenBiliVideo(target.folderId)
                                                                is WorkReturnTarget.Folder -> onOpenLibraryFolder(target.folderId)
                                                            }
                                                        },
                                                    )
                                                }
                                                if (activeCollection != null) {
                                                    DropdownMenuItem(
                                                        text = { Text(stringResource(R.string.player_collection_label, activeCollection.title)) },
                                                        leadingIcon = { Icon(Icons.Default.CollectionsBookmark, contentDescription = null) },
                                                        onClick = {
                                                            moreMenu = false
                                                            onOpenCollection(activeCollection)
                                                        },
                                                    )
                                                }
                                                DropdownMenuItem(
                                                    text = {
                                                        Text(
                                                            stringResource(
                                                                if (isCurrentFavorite) R.string.player_unfavorite else R.string.player_favorite,
                                                            ),
                                                        )
                                                    },
                                                    enabled = trialSession == null,
                                                    leadingIcon = {
                                                        Icon(
                                                            if (isCurrentFavorite) Icons.Default.Favorite else Icons.Outlined.FavoriteBorder,
                                                            contentDescription = null,
                                                            tint = if (isCurrentFavorite && trialSession == null) {
                                                                MaterialTheme.colorScheme.primary
                                                            } else {
                                                                LocalContentColor.current
                                                            },
                                                        )
                                                    },
                                                    onClick = {
                                                        moreMenu = false
                                                        viewModel.toggleFavorite()
                                                    },
                                                )
                                                DropdownMenuItem(
                                                    text = {
                                                        Text(
                                                            stringResource(
                                                                if (isCurrentWatchLater) R.string.player_remove_watch_later else R.string.player_watch_later,
                                                            ),
                                                        )
                                                    },
                                                    enabled = trialSession == null,
                                                    leadingIcon = {
                                                        Icon(
                                                            if (isCurrentWatchLater) Icons.Default.WatchLater else Icons.Outlined.WatchLater,
                                                            contentDescription = null,
                                                            tint = if (isCurrentWatchLater && trialSession == null) {
                                                                MaterialTheme.colorScheme.primary
                                                            } else {
                                                                LocalContentColor.current
                                                            },
                                                        )
                                                    },
                                                    onClick = {
                                                        moreMenu = false
                                                        viewModel.toggleWatchLater()
                                                    },
                                                )
                                                DropdownMenuItem(
                                                    text = {
                                                        Text(
                                                            if (bookmarks.isEmpty()) {
                                                                stringResource(R.string.player_bookmarks)
                                                            } else {
                                                                stringResource(R.string.player_bookmarks_count, bookmarks.size)
                                                            },
                                                        )
                                                    },
                                                    leadingIcon = {
                                                        Icon(
                                                            if (bookmarks.isNotEmpty()) Icons.Default.Bookmark else Icons.Outlined.BookmarkBorder,
                                                            contentDescription = null,
                                                        )
                                                    },
                                                    onClick = {
                                                        moreMenu = false
                                                        bookmarksSheet = true
                                                    },
                                                )
                                                DropdownMenuItem(
                                                    text = { Text(stringResource(R.string.player_add_bookmark)) },
                                                    leadingIcon = { Icon(Icons.Default.BookmarkAdd, contentDescription = null) },
                                                    onClick = {
                                                        moreMenu = false
                                                        if (trialSession != null) {
                                                            viewModel.showMessage(R.string.player_bookmark_trial_disabled)
                                                        } else {
                                                            viewModel.addBookmark()
                                                        }
                                                    },
                                                )
                                                HorizontalDivider()
                                                DropdownMenuItem(
                                                    text = { Text(stringResource(R.string.player_audio_tuning)) },
                                                    leadingIcon = { Icon(Icons.Default.Speed, contentDescription = null) },
                                                    onClick = {
                                                        moreMenu = false
                                                        audioTuningSheet = true
                                                    },
                                                )
                                                DropdownMenuItem(
                                                    text = {
                                                        Text(
                                                            stringResource(
                                                                if (desktopSubtitlesEnabled) {
                                                                    R.string.player_desktop_subtitle_disable
                                                                } else {
                                                                    R.string.player_desktop_subtitle_enable
                                                                },
                                                            ),
                                                        )
                                                    },
                                                    leadingIcon = {
                                                        Icon(
                                                            if (desktopSubtitlesEnabled) Icons.Filled.Subtitles else Icons.Outlined.Subtitles,
                                                            contentDescription = null,
                                                            tint = if (desktopSubtitlesEnabled) MaterialTheme.colorScheme.primary else LocalContentColor.current,
                                                        )
                                                    },
                                                    onClick = {
                                                        moreMenu = false
                                                        toggleDesktopSubtitles()
                                                    },
                                                )
                                                if (desktopSubtitlesEnabled) {
                                                    DropdownMenuItem(
                                                        text = {
                                                            Text(
                                                                stringResource(
                                                                    if (desktopLocked) {
                                                                        R.string.player_unlock_desktop_subtitle
                                                                    } else {
                                                                        R.string.desktop_subtitle_lock
                                                                    },
                                                                ),
                                                            )
                                                        },
                                                        leadingIcon = {
                                                            Icon(
                                                                if (desktopLocked) Icons.Default.LockOpen else Icons.Default.Lock,
                                                                contentDescription = null,
                                                            )
                                                        },
                                                        onClick = {
                                                            moreMenu = false
                                                            if (desktopLocked) {
                                                                viewModel.unlockDesktop()
                                                            } else {
                                                                confirmDesktopLock = true
                                                            }
                                                        },
                                                    )
                                                }
                                            }
                                        }
                                    },
                                )
                                if (!compactHeight) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(top = 2.dp, bottom = 4.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(width = 36.dp, height = 4.dp)
                                                .clip(CircleShape)
                                                .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.28f)),
                                        )
                                    }
                                }
                                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                                    val viewportHeight = maxHeight
                                    val compact = maxHeight < 480.dp || LocalDensity.current.fontScale >= 1.3f
                                    val cover = minOf(maxWidth * 0.74f, maxHeight * 0.42f, if (compact) 144.dp else 296.dp)
                                        .coerceAtLeast(48.dp)
                                    FillTailScrollColumn(
                                        minHeight = viewportHeight,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .verticalScroll(coverScrollState)
                                            .padding(horizontal = 20.dp),
                                    ) {
                                        Box(Modifier.padding(top = 8.dp)) {
                                            CoverImage(
                                                state.coverUri,
                                                modifier = coverModifier
                                                    .size(cover)
                                                    .shadow(16.dp, MaterialTheme.shapes.extraLarge),
                                                size = null,
                                                shape = MaterialTheme.shapes.extraLarge,
                                            )
                                        }
                                        Text(
                                            state.title,
                                            style = MaterialTheme.typography.titleLarge,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                            textAlign = TextAlign.Center,
                                            modifier = Modifier.padding(top = 16.dp)
                                                .clip(MaterialTheme.shapes.small)
                                                .clickable(onClickLabel = stringResource(R.string.player_view_full_title)) { fullTitle = true }
                                                .padding(vertical = 4.dp),
                                        )
                                        if (state.artist.isNotBlank()) {
                                            Text(
                                                state.artist,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                textAlign = TextAlign.Center,
                                            )
                                        }
                                        val hasCollection = com.nanahoshi.audioplayer.playback.playingBiliCollection(current, collectionLink) != null
                                        if (hasCollection || chapters.isNotEmpty()) {
                                            FlowRow(
                                                modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                                                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                                                verticalArrangement = Arrangement.spacedBy(6.dp),
                                            ) {
                                                PlayerCollectionAction(current, collectionLink, onOpenCollection)
                                                if (chapters.isNotEmpty()) {
                                                    AppAssistChip(
                                                        label = chapter?.let { stringResource(R.string.player_chapter_label, it.title) }
                                                            ?: stringResource(R.string.player_chapters),
                                                        onClick = { chaptersOpen = true },
                                                        leadingIcon = Icons.Default.CollectionsBookmark,
                                                        modifier = Modifier.widthIn(max = 260.dp),
                                                    )
                                                }
                                            }
                                        }
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .heightIn(min = 96.dp)
                                                .clip(MaterialTheme.shapes.medium)
                                                .then(
                                                    if (cues.isNotEmpty()) {
                                                        Modifier.clickable(onClickLabel = stringResource(R.string.player_view_full_subtitle)) { showSubtitles = true }
                                                    } else {
                                                        Modifier
                                                    },
                                                )
                                                .padding(vertical = 10.dp),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            val activeJob = activeWhisperJob
                                            when {
                                                subtitle.isNotEmpty() -> CueLine(subtitle)
                                                cues.isNotEmpty() -> Text(
                                                    stringResource(R.string.player_tap_for_subtitles),
                                                    textAlign = TextAlign.Center,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                                                )
                                                activeJob != null -> WhisperProgress(
                                                    job = activeJob,
                                                    progress = taskProgress[TaskKey(TaskKind.WHISPER, activeJob.id)],
                                                    onStop = { viewModel.cancelWhisper(activeJob.id) },
                                                )
                                                loaded?.generatedEmpty == true -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                                    Text(
                                                        stringResource(R.string.player_no_voice),
                                                        textAlign = TextAlign.Center,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        modifier = Modifier.padding(bottom = 8.dp),
                                                    )
                                                    FlowRow(
                                                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                                    ) {
                                                        AppOutlinedButton(
                                                            text = stringResource(R.string.player_delete_subtitle),
                                                            onClick = { requestSubtitleDelete(SubtitleDeleteMode.ALL_GENERATED) },
                                                            destructive = true,
                                                        )
                                                        AppOutlinedButton(
                                                            text = stringResource(R.string.player_choose_subtitle),
                                                            onClick = { openSubtitlePicker() },
                                                        )
                                                    }
                                                }
                                                loaded != null -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                                    val disabled = loaded.disabledByUser
                                                    val notice = loaded.notice
                                                    when {
                                                        disabled -> Text(
                                                            stringResource(R.string.player_subtitle_disabled_notice),
                                                            style = MaterialTheme.typography.bodySmall,
                                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                            textAlign = TextAlign.Center,
                                                            modifier = Modifier.padding(bottom = 8.dp),
                                                        )
                                                        notice != null -> Text(
                                                            notice,
                                                            style = MaterialTheme.typography.bodySmall,
                                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                            textAlign = TextAlign.Center,
                                                            modifier = Modifier.padding(bottom = 8.dp),
                                                        )
                                                        failedWhisperJob?.takeIf { !PersistedErrors.isCancelled(it.error) } != null -> Text(
                                                            stringResource(R.string.player_subtitle_failed_notice),
                                                            style = MaterialTheme.typography.bodySmall,
                                                            color = MaterialTheme.colorScheme.error,
                                                            textAlign = TextAlign.Center,
                                                            modifier = Modifier.padding(bottom = 8.dp),
                                                        )
                                                    }
                                                    FlowRow(
                                                        Modifier.fillMaxWidth(),
                                                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                                    ) {
                                                        // 用户明确关闭字幕时只保留「选择字幕」，避免误触重新生成。
                                                        if (!disabled) {
                                                            AppTonalButton(
                                                                text = stringResource(R.string.player_generate_subtitle_translate),
                                                                onClick = {
                                                                    openSubtitlePrep(
                                                                        translate = true,
                                                                        forceRegenerate = false,
                                                                        targetRow = current,
                                                                    )
                                                                },
                                                            )
                                                            AppOutlinedButton(
                                                                text = stringResource(R.string.player_generate_subtitle),
                                                                onClick = {
                                                                    openSubtitlePrep(
                                                                        translate = false,
                                                                        forceRegenerate = false,
                                                                        targetRow = current,
                                                                    )
                                                                },
                                                            )
                                                        }
                                                        AppOutlinedButton(
                                                            text = stringResource(R.string.player_choose_subtitle),
                                                            onClick = { openSubtitlePicker() },
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        } else {
                            val failedReaderNotice = if (loaded?.notice == null && failedWhisperJob?.takeIf { !PersistedErrors.isCancelled(it.error) } != null) {
                                stringResource(R.string.player_subtitle_failed_notice)
                            } else {
                                null
                            }
                            BoxWithConstraints(Modifier.fillMaxSize()) {
                                SubtitleReader(
                                    mediaId = state.queueItemId,
                                    cues = cues,
                                    positionMs = state.positionMs,
                                    displayMode = effectiveDisplayMode,
                                    translating = subtitleTask?.operation == SubtitleTask.TRANSLATE,
                                    canDelete = loaded?.generated == true,
                                    onDisplayMode = viewModel::setSubtitleDisplayMode,
                                    readerFontScale = readerFontScale,
                                    readerLineSpacing = readerLineSpacing,
                                    onReaderFontScale = viewModel::setReaderFontScale,
                                    onReaderLineSpacing = viewModel::setReaderLineSpacing,
                                    canAdjustOffset = loaded?.offsetKey != null &&
                                        (loaded.unshiftedCues.isNotEmpty() || subtitleOffsetMs != 0L),
                                    subtitleOffsetMs = subtitleOffsetMs,
                                    onAdjustOffset = viewModel::adjustSubtitleOffset,
                                    onResetOffset = viewModel::resetSubtitleOffset,
                                    onTranslate = {
                                        val targetRow = current
                                        val targetLoaded = loaded
                                        notificationPermission.run {
                                            viewModel.requestTranslation(targetRow, targetLoaded)
                                        }
                                    },
                                    canTranslate = loaded?.canTranslate == true,
                                    onStop = { subtitleTask?.id?.let(viewModel::cancelSubtitleOperation) },
                                    polishing = subtitleTask?.operation == SubtitleTask.POLISH,
                                    onPolish = {
                                        val targetRow = current
                                        val targetLoaded = loaded
                                        notificationPermission.run {
                                            viewModel.requestPolish(targetRow, targetLoaded)
                                        }
                                    },
                                    onStopPolish = { subtitleTask?.id?.let(viewModel::cancelSubtitleOperation) },
                                    whisperJob = activeWhisperJob,
                                    whisperProgress = activeWhisperJob?.let { taskProgress[TaskKey(TaskKind.WHISPER, it.id)] },
                                    onStopWhisper = { activeWhisperJob?.let { viewModel.cancelWhisper(it.id) } },
                                    canSelectSubtitle = current != null,
                                    hasManualBinding = loaded?.hasManualBinding == true,
                                    disabledByUser = loaded?.disabledByUser == true,
                                    canRegenerate = current != null && activeWhisperJob == null && loaded?.disabledByUser != true,
                                    onSelectSubtitle = { openSubtitlePicker() },
                                    onRegenerate = {
                                        openSubtitlePrep(
                                            translate = cues.hasTranslation(),
                                            forceRegenerate = true,
                                            targetRow = current,
                                        )
                                    },
                                    // 解除关联同样以点击时的曲目为准。
                                    onClearBinding = {
                                        pendingClearBindingTrackId = current?.trackId?.takeIf { it > 0L }
                                    },
                                    canDeleteChinese = !subtitleBusy && cues.hasTranslation() &&
                                        (loaded?.generated == true || loaded?.overlayOutputName != null),
                                    canDeleteOriginal = !subtitleBusy && cues.hasTranslation() && loaded?.generated == true,
                                    onDeleteChinese = { requestSubtitleDelete(SubtitleDeleteMode.CHINESE_ONLY) },
                                    onDeleteOriginal = { requestSubtitleDelete(SubtitleDeleteMode.ORIGINAL_ONLY) },
                                    onDelete = { requestSubtitleDelete(SubtitleDeleteMode.ALL_GENERATED) },
                                    onSeek = { viewModel.client.seekTo(it, clearLoopIfOutside = true) },
                                    onBookmarkCue = { cue ->
                                        val key = currentContentKey
                                        if (trialSession != null) {
                                            viewModel.showMessage(R.string.player_bookmark_trial_disabled)
                                        } else if (!key.isNullOrBlank()) {
                                            viewModel.addBookmarkAt(
                                                expectedContentKey = key,
                                                positionMs = cue.startMs,
                                                subtitleExcerpt = cue.line(effectiveDisplayMode).takeIf { it.isNotBlank() },
                                            )
                                        }
                                    },
                                    onBookmarkClip = { clipCues, note ->
                                        val key = currentContentKey
                                        if (trialSession != null) {
                                            viewModel.showMessage(R.string.player_bookmark_trial_disabled)
                                        } else if (!key.isNullOrBlank()) {
                                            viewModel.addSubtitleClipBookmark(
                                                expectedContentKey = key,
                                                cues = clipCues,
                                                displayMode = effectiveDisplayMode,
                                                note = note,
                                            )
                                        }
                                    },
                                    onAbLoopRange = { startMs, endMs ->
                                        viewModel.setAbLoopRange(startMs, endMs)
                                    },
                                    onOpenLibrarySearch = { queryText ->
                                        subtitleSearchInitialQuery = queryText
                                        subtitleSearchOpen = true
                                    },
                                    trackDurationMs = state.durationMs,
                                    onBack = { showSubtitles = false },
                                    embedded = true,
                                    compactEmbedded = maxHeight < 160.dp,
                                    trackTitle = state.title,
                                    coverUri = state.coverUri,
                                    originalLanguageLabel = formatSubtitleLanguageLabel(loaded?.language),
                                    subtitleLoading = current != null && loaded == null,
                                    generatedEmpty = loaded?.generatedEmpty == true,
                                    canGenerate = current != null && loaded != null && !loaded.disabledByUser && !loaded.generatedEmpty,
                                    onGenerateTranslate = {
                                        openSubtitlePrep(
                                            translate = true,
                                            forceRegenerate = false,
                                            targetRow = current,
                                        )
                                    },
                                    onGenerateOriginal = {
                                        openSubtitlePrep(
                                            translate = false,
                                            forceRegenerate = false,
                                            targetRow = current,
                                        )
                                    },
                                    emptyNotice = loaded?.notice,
                                    emptyErrorNotice = failedReaderNotice,
                                )
                            }
                        }
                    }
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 16.dp)
                            .padding(top = if (compactHeight) 0.dp else 4.dp, bottom = if (compactHeight) 4.dp else 10.dp),
                    ) {
                        val isLoadingPhase = state.phase == PlaybackPhase.Preparing ||
                            state.phase == PlaybackPhase.Buffering ||
                            state.phase == PlaybackPhase.Recovering
                        val errorPhase = state.phase as? PlaybackPhase.Error
                        val bannerEnter = if (reduce) {
                            EnterTransition.None
                        } else {
                            fadeIn(tween(Motion.medium, easing = Motion.enter)) +
                                slideInVertically(tween(Motion.medium, easing = Motion.enter)) { it / 2 }
                        }
                        val bannerExit = if (reduce) {
                            ExitTransition.None
                        } else {
                            fadeOut(tween(Motion.short, easing = Motion.exit)) +
                                slideOutVertically(tween(Motion.short, easing = Motion.exit)) { it / 2 }
                        }
                        AnimatedVisibility(
                            visible = desktopSubtitlesEnabled && desktopLocked,
                            enter = bannerEnter,
                            exit = bannerExit,
                        ) {
                            DesktopSubtitleLockedBanner(
                                explanationRes = viewModel.desktopLockExplanation,
                                showUnlockHint = showDesktopUnlockHint,
                                onUnlock = viewModel::unlockDesktop,
                                onDismissHint = viewModel::dismissDesktopUnlockHint,
                                modifier = Modifier.padding(bottom = 8.dp),
                            )
                        }
                        AnimatedVisibility(
                            visible = trialSession != null,
                            enter = bannerEnter,
                            exit = bannerExit,
                        ) {
                            trialSession?.let { activeTrial ->
                                TrialSessionBanner(
                                    session = activeTrial,
                                    onReturn = viewModel::exitTrial,
                                    modifier = Modifier.padding(bottom = 8.dp),
                                )
                            }
                        }
                        AnimatedVisibility(
                            visible = errorPhase != null,
                            enter = bannerEnter,
                            exit = bannerExit,
                        ) {
                            errorPhase?.let { err ->
                                PlaybackErrorBanner(
                                    error = err,
                                    recoveryPlan = recoveryPlan,
                                    onRetry = viewModel::retryCurrentItem,
                                    onApplyLocalCopy = viewModel::applyRecoveryOption,
                                    onRequestAltSource = { option -> pendingAltRecovery = option },
                                    onOpenWorkDetails = { option ->
                                        if (option.isBiliVideo) onOpenBiliVideo(option.workId)
                                        else onOpenLibraryWork(option.workId)
                                    },
                                    onDismissRecovery = viewModel::dismissRecoveryPlan,
                                    modifier = Modifier.padding(bottom = 8.dp),
                                )
                            }
                        }
                        val bannerBedtimeAnchor = bedtimeAnchor?.takeIf { it.shouldShowBanner && trialSession == null }
                        AnimatedVisibility(
                            visible = sleepNoticeAtMs != null || bannerBedtimeAnchor != null,
                            enter = bannerEnter,
                            exit = bannerExit,
                        ) {
                            SleepNoticeBanner(
                                bedtimeAnchor = bannerBedtimeAnchor,
                                onRestoreAnchor = viewModel::restoreBedtimeAnchor,
                                onDismiss = {
                                    viewModel.client.dismissSleepNotice()
                                    viewModel.dismissBedtimeAnchorBanner()
                                },
                                modifier = Modifier.padding(bottom = 8.dp),
                            )
                        }
                        AnimatedVisibility(
                            visible = isLoadingPhase,
                            enter = if (reduce) EnterTransition.None else fadeIn(tween(Motion.short, easing = Motion.enter)),
                            exit = if (reduce) ExitTransition.None else fadeOut(tween(Motion.short, easing = Motion.exit)),
                        ) {
                            Text(
                                text = stringResource(R.string.player_buffering_cancel),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 4.dp),
                            )
                        }
                        if (!compactHeight) {
                            PlayerQuickBar(
                                repeatMode = repeatMode,
                                onCycleRepeatMode = viewModel::cycleRepeatMode,
                                playbackSpeed = playbackSpeed,
                                channelMode = channelMode,
                                onOpenAudioTuning = { audioTuningSheet = true },
                                isFavorite = isCurrentFavorite,
                                favoriteEnabled = trialSession == null,
                                onToggleFavorite = { viewModel.toggleFavorite() },
                                bookmarkCount = bookmarks.size,
                                onOpenBookmarks = { bookmarksSheet = true },
                                abLoop = abLoopState,
                                onMarkAbLoopPoint = viewModel::markAbLoopPoint,
                                playbackTuning = playbackTuning,
                                modifier = Modifier.padding(bottom = 2.dp),
                            )
                        }
                        SeekBar(
                            state = state,
                            onSeek = viewModel.client::seekTo,
                            abLoop = abLoopState,
                            onMarkAbPoint = viewModel::markAbLoopPoint,
                            onClearAbLoop = viewModel::clearAbLoop,
                        )
                        BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = if (compactHeight) 0.dp else 4.dp)) {
                            val wrapControls = maxWidth < 268.dp
                            val ultraTight = maxWidth < 284.dp
                            val tight = maxWidth < 340.dp
                            val playHPadding = when {
                                ultraTight -> 0.dp
                                tight -> 4.dp
                                else -> 10.dp
                            }
                            val transportGap = when {
                                ultraTight -> 0.dp
                                tight -> 2.dp
                                else -> 6.dp
                            }
                            if (wrapControls) {
                                FlowRow(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                                    verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
                                ) {
                                    IconButton(onClick = viewModel.client::previous, modifier = Modifier.size(48.dp)) {
                                        Icon(Icons.Default.SkipPrevious, contentDescription = stringResource(R.string.a11y_previous), modifier = Modifier.size(32.dp))
                                    }
                                    IconButton(
                                        onClick = { viewModel.seekBack() },
                                        enabled = state.canSeekBack,
                                        modifier = Modifier.size(48.dp),
                                    ) {
                                        Icon(Icons.Default.Replay10, contentDescription = stringResource(R.string.a11y_seek_back_10s), modifier = Modifier.size(28.dp))
                                    }
                                    PlayButton(
                                        phase = state.phase,
                                        onClick = {
                                            if (state.phase is PlaybackPhase.Error) viewModel.retryPlayback()
                                            else viewModel.client.toggle()
                                        },
                                        horizontalPadding = 0.dp,
                                    )
                                    IconButton(
                                        onClick = { viewModel.seekForward() },
                                        enabled = state.canSeekForward,
                                        modifier = Modifier.size(48.dp),
                                    ) {
                                        Icon(Icons.Default.Forward10, contentDescription = stringResource(R.string.a11y_seek_forward_10s), modifier = Modifier.size(28.dp))
                                    }
                                    IconButton(onClick = viewModel.client::next, modifier = Modifier.size(48.dp)) {
                                        Icon(Icons.Default.SkipNext, contentDescription = stringResource(R.string.a11y_next), modifier = Modifier.size(32.dp))
                                    }
                                }
                            } else {
                                Row(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(transportGap, Alignment.CenterHorizontally),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    IconButton(onClick = viewModel.client::previous, modifier = Modifier.size(48.dp)) {
                                        Icon(Icons.Default.SkipPrevious, contentDescription = stringResource(R.string.a11y_previous), modifier = Modifier.size(32.dp))
                                    }
                                    IconButton(
                                        onClick = { viewModel.seekBack() },
                                        enabled = state.canSeekBack,
                                        modifier = Modifier.size(48.dp),
                                    ) {
                                        Icon(Icons.Default.Replay10, contentDescription = stringResource(R.string.a11y_seek_back_10s), modifier = Modifier.size(28.dp))
                                    }
                                    PlayButton(
                                        phase = state.phase,
                                        onClick = {
                                            if (state.phase is PlaybackPhase.Error) viewModel.retryPlayback()
                                            else viewModel.client.toggle()
                                        },
                                        horizontalPadding = playHPadding,
                                    )
                                    IconButton(
                                        onClick = { viewModel.seekForward() },
                                        enabled = state.canSeekForward,
                                        modifier = Modifier.size(48.dp),
                                    ) {
                                        Icon(Icons.Default.Forward10, contentDescription = stringResource(R.string.a11y_seek_forward_10s), modifier = Modifier.size(28.dp))
                                    }
                                    IconButton(onClick = viewModel.client::next, modifier = Modifier.size(48.dp)) {
                                        Icon(Icons.Default.SkipNext, contentDescription = stringResource(R.string.a11y_next), modifier = Modifier.size(32.dp))
                                    }
                                }
                            }
                        }
                        Row(
                            Modifier.fillMaxWidth().padding(top = if (compactHeight) 4.dp else 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            val sleepActive = sleepTimerState != SleepTimerState.Off || remaining != null
                            val sleepLabel = when (val currentTimer = sleepTimerState) {
                                is SleepTimerState.EndOfTrack -> stringResource(R.string.player_sleep_end_of_track)
                                is SleepTimerState.EndOfChapter -> stringResource(R.string.player_sleep_end_of_chapter)
                                is SleepTimerState.Minutes -> formatDuration(remaining ?: currentTimer.totalMs)
                                SleepTimerState.Off -> remaining?.let { formatDuration(it) }
                                    ?: stringResource(R.string.player_sleep_timer)
                            }
                            PlayerDockAction(
                                icon = if (sleepActive) Icons.Filled.Timer else Icons.Outlined.Timer,
                                label = sleepLabel,
                                active = sleepActive,
                                onClick = { sleepDialog = true },
                                modifier = Modifier.weight(1f),
                            )
                            PlayerDockAction(
                                icon = if (showSubtitles) Icons.Filled.Subtitles else Icons.Outlined.Subtitles,
                                label = stringResource(R.string.player_subtitles),
                                active = showSubtitles,
                                contentDescription = stringResource(
                                    if (showSubtitles) R.string.a11y_show_cover else R.string.a11y_show_subtitles,
                                ),
                                onClick = { showSubtitles = !showSubtitles },
                                modifier = Modifier.weight(1f),
                            )
                            if (chapters.isNotEmpty()) {
                                PlayerDockAction(
                                    icon = Icons.Outlined.CollectionsBookmark,
                                    label = stringResource(R.string.player_chapters),
                                    active = chaptersOpen,
                                    onClick = { chaptersOpen = true },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            PlayerDockAction(
                                icon = Icons.AutoMirrored.Filled.QueueMusic,
                                label = stringResource(R.string.player_queue),
                                active = queueExpanded,
                                onClick = { queueExpanded = true },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }
    }
    if (sleepDialog) {
        SleepTimerDialog(
            onDismiss = { sleepDialog = false },
            onStartMinutes = viewModel::startSleepMinutes,
            onStartCustomMs = viewModel.client::startSleepTimer,
            onStartAtTrackEnd = viewModel::startSleepAtTrackEnd,
            onStartAtChapterEnd = viewModel::startSleepAtChapterEnd,
            sleepTimerState = sleepTimerState,
            remainingMs = remaining,
            hasChapters = chapters.isNotEmpty(),
            onCancelTimer = viewModel::cancelSleepTimer,
            bedtimeAnchor = bedtimeAnchor?.takeIf { trialSession == null },
            onRestoreBedtimeAnchor = viewModel::restoreBedtimeAnchor,
        )
    }
    if (audioTuningSheet) {
        AudioTuningSheet(
            repeatMode = repeatMode,
            onRepeatModeChange = viewModel::setRepeatMode,
            playbackSpeed = playbackSpeed,
            onPlaybackSpeedChange = viewModel::setPlaybackSpeed,
            channelMode = channelMode,
            channelStatus = channelStatus,
            onChannelModeChange = viewModel::setChannelMode,
            onDismiss = { audioTuningSheet = false },
            abLoop = abLoopState,
            onSetAbLoopA = viewModel::setAbLoopA,
            onSetAbLoopB = viewModel::setAbLoopB,
            onClearAbLoop = viewModel::clearAbLoop,
            playbackTuning = playbackTuning,
            onLoudnessBoostEnabledChange = viewModel::setLoudnessBoostEnabled,
            onLoudnessBoostLevelMbChange = viewModel::setLoudnessBoostLevelMb,
            onPauseRewindEnabledChange = viewModel::setPauseRewindEnabled,
            onPauseRewindSecondsChange = viewModel::setPauseRewindSeconds,
        )
    }
    if (bookmarksSheet) {
        BookmarksSheet(
            contentKey = currentContentKey,
            bookmarks = bookmarks,
            trialActive = trialSession != null,
            onJump = viewModel::jumpToBookmark,
            onAddBookmark = { note -> viewModel.addBookmark(note = note, expectedContentKey = currentContentKey) },
            onDeleteBookmark = viewModel::deleteBookmark,
            onEditBookmark = viewModel::editBookmark,
            onAbLoopBookmark = viewModel::setAbLoopRange,
            onExportBookmarks = {
                queueScope.launch {
                    val exported = viewModel.exportCurrentBookmarksText(state.title.takeIf { it.isNotBlank() })
                    if (exported.isNotBlank()) {
                        bookmarkExportText = exported
                    } else {
                        viewModel.showMessage(R.string.bookmark_export_empty)
                    }
                }
            },
            onDismiss = { bookmarksSheet = false },
        )
    }
    bookmarkExportText?.let { text ->
        BookmarkExportDialog(
            text = text,
            onDismiss = { bookmarkExportText = null },
        )
    }
    if (subtitleSearchOpen) {
        SubtitleSearchSheet(
            initialQuery = subtitleSearchInitialQuery,
            workFolderId = (workReturnTarget as? WorkReturnTarget.Work)?.folderId,
            workTitle = null,
            defaultToCurrentWork = false,
            onSearch = viewModel::searchLibrarySubtitles,
            onJumpHit = viewModel::jumpToSubtitleHit,
            onDismiss = { subtitleSearchOpen = false },
        )
    }
    pendingClearBindingTrackId?.let { trackId ->
        ConfirmActionDialog(
            title = stringResource(R.string.player_clear_subtitle_binding),
            message = stringResource(R.string.player_clear_subtitle_binding_confirm),
            confirmLabel = stringResource(R.string.common_confirm),
            destructive = true,
            onConfirm = {
                pendingClearBindingTrackId = null
                viewModel.clearSubtitleBinding(trackId)
            },
            onDismiss = { pendingClearBindingTrackId = null },
        )
    }
    pendingAltRecovery?.let { altOption ->
        AltSourceRecoveryConfirmDialog(
            option = altOption,
            onConfirm = {
                pendingAltRecovery = null
                viewModel.applyRecoveryOption(altOption)
            },
            onDismiss = { pendingAltRecovery = null },
        )
    }
    if (confirmDesktopLock) {
        ConfirmActionDialog(
            title = stringResource(R.string.player_desktop_subtitle_lock_title),
            message = stringResource(viewModel.desktopLockExplanation),
            confirmLabel = stringResource(R.string.player_desktop_subtitle_lock_confirm),
            destructive = false,
            onConfirm = {
                confirmDesktopLock = false
                viewModel.setDesktopLocked(true)
            },
            onDismiss = { confirmDesktopLock = false },
        )
    }
    if (queueExpanded) {
        val queueEditingLocked = trialSession != null
        val reduceMotion = LocalReduceMotion.current
        val haptic = LocalHapticFeedback.current
        val listState = rememberLazyListState()
        val optimisticQueue = rememberOptimisticReorderList(
            sourceItems = queue,
            keyOf = { it.queueItemId },
            enabled = !queueEditingLocked,
        ) { orderedIds ->
            viewModel.client.reorder(orderedIds)
        }
        val reorderState = rememberReorderableLazyListState(listState) { from, to ->
            if (optimisticQueue.onMove(from.index, to.index)) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            }
        }
        LaunchedEffect(state.queueItemId) {
            if (optimisticQueue.isDragging) return@LaunchedEffect
            val index = optimisticQueue.items.indexOfFirst { it.queueItemId == state.queueItemId }
            if (index >= 0) listState.scrollToItem(index)
        }
        ModalBottomSheet(
            onDismissRequest = { queueExpanded = false },
            sheetState = queueSheet,
            sheetGesturesEnabled = false,
            dragHandle = null,
        ) {
            ModalSheetHeader(
                title = stringResource(R.string.player_queue_title),
                onDismiss = { closeQueue() },
                showDivider = false,
                trailing = {
                    AppOutlinedButton(
                        text = stringResource(R.string.player_clear_queue),
                        onClick = { confirmClear = true },
                        enabled = queue.isNotEmpty() && !queueEditingLocked,
                        destructive = true,
                        compact = true,
                    )
                },
            )
            if (queueEditingLocked) {
                Surface(
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                ) {
                    FlowRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        StatusBadge(
                            text = stringResource(R.string.player_trial_badge),
                            tone = StatusTone.Active,
                        )
                        Text(
                            text = stringResource(R.string.player_trial_queue_locked),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                }
            } else if (!queueEditingLocked) {
                queueUndoEvent?.let { undoEvent ->
                    Surface(
                        shape = MaterialTheme.shapes.large,
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 14.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.player_queue_switched),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            AppOutlinedButton(
                                text = stringResource(R.string.player_queue_undo),
                                onClick = { viewModel.client.undoLastQueueReplace(undoEvent.token) },
                                compact = true,
                            )
                            IconButton(onClick = { viewModel.client.dismissQueueUndo(undoEvent.token) }) {
                                Icon(
                                    Icons.Default.Close,
                                    contentDescription = stringResource(R.string.a11y_dismiss_hint),
                                )
                            }
                        }
                    }
                }
            }
            if (optimisticQueue.items.isEmpty()) {
                EmptyState(
                    title = stringResource(R.string.player_queue_empty_title),
                    message = stringResource(R.string.player_queue_empty_message),
                    modifier = Modifier.padding(bottom = 24.dp),
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxWidth().heightIn(max = 480.dp).navigationBarsPadding(),
                ) {
                    itemsIndexed(optimisticQueue.items, key = { _, item -> item.queueItemId }) { index, item ->
                        ReorderableItem(
                            reorderState,
                            key = item.queueItemId,
                            animateItemModifier = reorderableAnimateModifier(reduceMotion),
                        ) { isDragging ->
                            val playing = item.queueItemId == state.queueItemId
                            ReorderableRowSurface(
                                isDragging = isDragging,
                                reduceMotion = reduceMotion,
                                color = when {
                                    playing -> MaterialTheme.colorScheme.secondaryContainer
                                    isDragging -> MaterialTheme.colorScheme.surfaceContainerHigh
                                    else -> Color.Transparent
                                },
                            ) {
                                ListItem(
                                    headlineContent = { Text(item.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                    supportingContent = item.artist?.takeIf { it.isNotBlank() }?.let { artist ->
                                        { Text(artist, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                                    },
                                    leadingContent = {
                                        Icon(
                                            Icons.Default.DragHandle,
                                            contentDescription = stringResource(R.string.a11y_drag_sort),
                                            tint = if (queueEditingLocked) {
                                                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                                            } else {
                                                LocalContentColor.current
                                            },
                                            modifier = Modifier
                                                .size(48.dp)
                                                .then(
                                                    if (queueEditingLocked) {
                                                        Modifier
                                                    } else {
                                                        Modifier.draggableHandle(
                                                            onDragStarted = {
                                                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                                optimisticQueue.onDragStarted()
                                                            },
                                                            onDragStopped = { optimisticQueue.onDragStopped() },
                                                        )
                                                    },
                                                )
                                                .padding(12.dp),
                                        )
                                    },
                                    trailingContent = {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            if (playing) {
                                                AppOutlinedButton(
                                                    text = stringResource(R.string.player_restart_from_beginning),
                                                    onClick = {
                                                        viewModel.client.playQueueItem(item.queueItemId, restartIfCurrent = true)
                                                        closeQueue()
                                                    },
                                                    compact = true,
                                                )
                                            }
                                            IconButton(
                                                onClick = { viewModel.client.remove(index, item.queueItemId) },
                                                enabled = !queueEditingLocked,
                                            ) {
                                                Icon(Icons.Default.Delete, contentDescription = stringResource(R.string.a11y_queue_remove))
                                            }
                                        }
                                    },
                                    modifier = Modifier.clickable {
                                        viewModel.client.playQueueItem(item.queueItemId, restartIfCurrent = false)
                                        closeQueue()
                                    },
                                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
    pickerRequest?.let { request ->
        val resolution = pickerResolution ?: SubtitlePickerResolution.Loading
        com.nanahoshi.audioplayer.ui.components.TrackSubtitlePickerSheet(
            track = (resolution as? SubtitlePickerResolution.Ready)?.track,
            trackTitle = pickerTitle.ifBlank { request.title },
            loading = resolution == SubtitlePickerResolution.Loading,
            actions = viewModel.subtitlePickerActions,
            onDismiss = {
                pickerRequest = null
                pickerTitle = ""
                pickerResolution = null
            },
        )
    }
    splitPreview?.let { preview ->
        ChapterSplitConfirmDialog(
            preview = preview,
            onConfirm = viewModel::confirmSplit,
            onDismiss = viewModel::dismissSplitPreview,
        )
    }
    splitTaskState?.let { task ->
        ChapterSplitProgressDialog(
            state = task,
            onCancel = viewModel::cancelSplit,
        )
    }
    subtitlePrepReadiness?.let { readiness ->
        val engineId = appGraph.credentials.resolvedWhisperModel()
        val endpoint = effectiveWhisperBase(engineId, appGraph.credentials.whisperBaseUrl(engineId))
        val effectiveTranslate = pendingSubtitlePlan?.wantTranslate ?: prepWantTranslate
        val effectiveForceRegenerate = pendingSubtitlePlan?.forceRegenerate ?: prepForceRegenerate
        fun parkAndNavigate(navigate: () -> Unit) {
            viewModel.parkPendingSubtitlePlan(
                ConfirmedSubtitlePlan(
                    target = readiness.target,
                    requestedAtMs = System.currentTimeMillis(),
                    wantTranslate = effectiveTranslate,
                    forceRegenerate = effectiveForceRegenerate,
                    engineId = engineId,
                    endpoint = endpoint,
                    saveToLibraryConfirmed = false,
                    cloudUploadConfirmed = false,
                    dlsiteMode = null,
                ),
            )
            awaitingSettingsReturn = true
            viewModel.dismissSubtitlePrep()
            navigate()
        }
        SubtitlePrepSheet(
            readiness = readiness,
            wantTranslate = effectiveTranslate,
            forceRegenerate = effectiveForceRegenerate,
            engineId = engineId,
            endpoint = endpoint,
            onConfirm = { plan ->
                notificationPermission.run {
                    localNetwork.run(readiness.needsLocalNetworkPermission || viewModel.generateNeedsLocalNetwork()) {
                        viewModel.executeConfirmedSubtitlePlan(plan)
                    }
                }
            },
            onDismiss = viewModel::dismissSubtitlePrep,
            onConfigureModel = { parkAndNavigate(onOpenModelSettings) },
            onConfigureTranslate = { parkAndNavigate(onOpenTranslateSettings) },
            onRequestLocalNetworkPermission = {
                localNetwork.run(true) {
                    viewModel.reinspectParkedSubtitlePrep(
                        translate = effectiveTranslate,
                        forceRegenerate = effectiveForceRegenerate,
                    )
                }
            },
        )
    }
    wrongTargetPrompt?.let { plan ->
        ConfirmActionDialog(
            title = stringResource(R.string.subtitle_prep_wrong_target_title),
            message = stringResource(R.string.subtitle_prep_wrong_target_message, plan.target.title),
            confirmLabel = stringResource(R.string.subtitle_prep_wrong_target_confirm),
            dismissLabel = stringResource(R.string.common_cancel),
            destructive = false,
            onConfirm = {
                notificationPermission.run {
                    viewModel.confirmWrongTargetExecution()
                }
            },
            onDismiss = viewModel::dismissWrongTargetPrompt,
        )
    }
}

/**
 * 垂直可滚动舞台布局：保证总高不低于 [minHeight]，并把剩余高度分给最后一个子项。
 * 在竖屏下让字幕区填满到底部进度条之间；在横屏或分屏等高度不足时仍按内容自然高度滚动。
 */
@Composable
private fun FillTailScrollColumn(
    minHeight: Dp,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val minHeightPx = with(LocalDensity.current) { minHeight.roundToPx().coerceAtLeast(0) }
    Layout(
        content = content,
        modifier = modifier,
    ) { measurables, constraints ->
        if (measurables.isEmpty()) {
            val h = minHeightPx.coerceIn(constraints.minHeight, constraints.maxHeight)
            return@Layout layout(constraints.minWidth, h) {}
        }
        // 滚动容器会给出 Infinity 最大高度；先把除最后一项外的内容按自然高度测量，再计算余量。
        val childConstraints = constraints.copy(
            minWidth = 0,
            minHeight = 0,
            maxHeight = Constraints.Infinity,
        )
        val head = measurables.dropLast(1).map { it.measure(childConstraints) }
        val headHeight = head.sumOf { it.height }
        val remaining = (minHeightPx - headHeight).coerceAtLeast(0)
        val tail = measurables.last().measure(
            childConstraints.copy(minHeight = remaining),
        )
        val contentWidth = maxOf(
            head.maxOfOrNull { it.width } ?: 0,
            tail.width,
        )
        val totalWidth = contentWidth.coerceIn(constraints.minWidth, constraints.maxWidth)
        val totalHeight = maxOf(constraints.minHeight, minHeightPx, headHeight + tail.height)
            .coerceAtMost(constraints.maxHeight)
        layout(totalWidth, totalHeight) {
            var y = 0
            for (placeable in head) {
                placeable.placeRelative(x = (totalWidth - placeable.width) / 2, y = y)
                y += placeable.height
            }
            tail.placeRelative(x = (totalWidth - tail.width) / 2, y = y)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TrialSessionBanner(
    session: TrialSessionState,
    onReturn: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                StatusBadge(
                    text = stringResource(R.string.player_trial_badge),
                    tone = StatusTone.Active,
                )
                val returnDesc = stringResource(R.string.a11y_player_trial_return)
                AppOutlinedButton(
                    text = stringResource(R.string.player_trial_return),
                    onClick = onReturn,
                    compact = true,
                    modifier = Modifier.semantics { contentDescription = returnDesc },
                )
            }
            session.suspendedTitle?.takeIf { it.isNotBlank() }?.let { suspended ->
                Text(
                    text = suspended,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun formatRecoverySourceLabel(sourceLabel: String): String = when (sourceLabel.uppercase(java.util.Locale.ROOT)) {
    TrackSource.ASMR.name -> "asmr.one"
    TrackSource.DLSITE.name -> "DLsite"
    TrackSource.JAPANESE_ASMR.name -> "Japanese ASMR"
    TrackSource.BILIBILI.name -> stringResource(R.string.library_badge_bilibili)
    TrackSource.YOUTUBE.name -> stringResource(R.string.clipboard_source_youtube)
    TrackSource.LOCAL.name -> stringResource(R.string.online_source_local)
    else -> sourceLabel
}

@Composable
private fun AltSourceRecoveryConfirmDialog(
    option: PlaybackRecoveryOption.AltSourceTrack,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sourceDisplay = formatRecoverySourceLabel(option.sourceLabel)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.player_recovery_alt_confirm_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(R.string.player_recovery_alt_source_row, sourceDisplay),
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (option.workTitle.isNotBlank()) {
                    Text(
                        text = stringResource(R.string.player_recovery_alt_work_row, option.workTitle),
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (option.trackTitle.isNotBlank()) {
                    Text(
                        text = stringResource(R.string.player_recovery_alt_track_row, option.trackTitle),
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                option.durationDeltaMs?.takeIf { it > 0L }?.let { deltaMs ->
                    val deltaText = if (deltaMs in 1L..999L) {
                        stringResource(R.string.player_recovery_alt_duration_delta_subsecond)
                    } else {
                        formatDuration(deltaMs)
                    }
                    Text(
                        text = stringResource(R.string.player_recovery_alt_duration_delta, deltaText),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (!option.sameVersion) {
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = stringResource(R.string.player_recovery_alt_version_warning),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        )
                    }
                }
            }
        },
        confirmButton = {
            AppPrimaryButton(
                text = stringResource(R.string.player_recovery_alt_confirm_action),
                onClick = onConfirm,
            )
        },
        dismissButton = {
            AppTextButton(
                text = stringResource(R.string.common_cancel),
                onClick = onDismiss,
            )
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlaybackErrorBanner(
    error: PlaybackPhase.Error,
    recoveryPlan: PlaybackRecoveryPlan?,
    onRetry: () -> Unit,
    onApplyLocalCopy: (PlaybackRecoveryOption.LocalCopy) -> Unit,
    onRequestAltSource: (PlaybackRecoveryOption.AltSourceTrack) -> Unit,
    onOpenWorkDetails: (PlaybackRecoveryOption.OpenWorkDetails) -> Unit,
    onDismissRecovery: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val options = recoveryPlan?.options.orEmpty()
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    Icons.Outlined.ErrorOutline,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = error.message.ifBlank { stringResource(R.string.player_status_failed) },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (recoveryPlan != null) {
                    IconButton(onClick = onDismissRecovery) {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = stringResource(R.string.a11y_player_recovery_dismiss),
                            tint = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (error.retryable) {
                    AppTonalButton(
                        text = stringResource(R.string.common_retry),
                        onClick = onRetry,
                        leadingIcon = Icons.Default.Refresh,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                    )
                }
                options.forEach { option ->
                    when (option) {
                        is PlaybackRecoveryOption.LocalCopy -> {
                            val localCopyDesc = stringResource(R.string.a11y_player_play_local_copy)
                            AppOutlinedButton(
                                text = stringResource(R.string.player_recovery_local_copy),
                                onClick = { onApplyLocalCopy(option) },
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                                modifier = Modifier.semantics { contentDescription = localCopyDesc },
                            )
                        }
                        is PlaybackRecoveryOption.AltSourceTrack -> {
                            AppOutlinedButton(
                                text = stringResource(
                                    R.string.player_recovery_alt_source_action,
                                    formatRecoverySourceLabel(option.sourceLabel),
                                ),
                                onClick = { onRequestAltSource(option) },
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                            )
                        }
                        is PlaybackRecoveryOption.OpenWorkDetails -> {
                            AppOutlinedButton(
                                text = stringResource(R.string.player_recovery_open_work),
                                onClick = { onOpenWorkDetails(option) },
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SleepNoticeBanner(
    bedtimeAnchor: BedtimeAnchor?,
    onRestoreAnchor: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = if (bedtimeAnchor != null) MaterialTheme.shapes.large else CircleShape,
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = modifier.fillMaxWidth(),
    ) {
        if (bedtimeAnchor != null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        Icons.Outlined.Timer,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = stringResource(R.string.player_sleep_timer_notice_banner),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
                val restoreDesc = stringResource(R.string.a11y_player_bedtime_anchor_restore)
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    AppOutlinedButton(
                        text = stringResource(
                            R.string.player_bedtime_anchor_restore_short,
                            formatDuration(bedtimeAnchor.positionMs),
                        ),
                        onClick = onRestoreAnchor,
                        compact = true,
                        modifier = Modifier.semantics { contentDescription = restoreDesc },
                    )
                    AppOutlinedButton(
                        text = stringResource(R.string.player_got_it),
                        onClick = onDismiss,
                        compact = true,
                    )
                }
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 14.dp, end = 6.dp, top = 2.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    Icons.Outlined.Timer,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = stringResource(R.string.player_sleep_timer_notice_banner),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                AppOutlinedButton(
                    text = stringResource(R.string.player_got_it),
                    onClick = onDismiss,
                    compact = true,
                )
            }
        }
    }
}

internal fun formatSubtitleLanguageLabel(language: String?): String? {
    val raw = language.orEmpty().trim().replace('_', '-').removePrefix("ai-").removePrefix("AI-")
    if (raw.isEmpty()) return null
    val lower = raw.lowercase(java.util.Locale.ROOT)
    if (lower == "und" || lower == "auto" || lower == "unknown") return null
    val locale = java.util.Locale.forLanguageTag(raw)
    val langCode = locale.language.lowercase(java.util.Locale.ROOT)
    if (langCode.isEmpty() || langCode == "und") return null
    val display = locale.getDisplayLanguage(java.util.Locale.SIMPLIFIED_CHINESE).trim()
    return display.takeIf { it.isNotEmpty() && !it.equals(raw, ignoreCase = true) && !it.equals(langCode, ignoreCase = true) }
}
