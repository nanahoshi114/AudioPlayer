package com.nanahoshi.audioplayer.ui.player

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
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Loop
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.foundation.layout.PaddingValues
import androidx.media3.common.Player
import com.nanahoshi.audioplayer.playback.ChannelMode
import kotlin.math.abs
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.nanahoshi.audioplayer.playback.AbLoopState
import com.nanahoshi.audioplayer.playback.PlaybackPhase
import com.nanahoshi.audioplayer.playback.PlaybackTuning
import com.nanahoshi.audioplayer.playback.PlayerUiState
import com.nanahoshi.audioplayer.data.TaskKey
import com.nanahoshi.audioplayer.data.TaskKind
import com.nanahoshi.audioplayer.data.TaskProgressSnapshot
import com.nanahoshi.audioplayer.data.TrackSource
import com.nanahoshi.audioplayer.data.db.QueuedTrack
import com.nanahoshi.audioplayer.data.db.TrackEntity
import com.nanahoshi.audioplayer.data.db.TranslateMark
import com.nanahoshi.audioplayer.data.db.WhisperJobEntity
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
import com.nanahoshi.audioplayer.ui.components.AppOutlinedButton
import com.nanahoshi.audioplayer.ui.components.AppTopBar
import com.nanahoshi.audioplayer.ui.components.ConfirmActionDialog
import com.nanahoshi.audioplayer.ui.components.CoverImage
import com.nanahoshi.audioplayer.ui.components.DeleteSubtitleLanguageDialog
import com.nanahoshi.audioplayer.ui.components.EmptyState
import com.nanahoshi.audioplayer.ui.components.InfoNoticeDialog
import com.nanahoshi.audioplayer.ui.components.LabelBadge
import com.nanahoshi.audioplayer.ui.components.ModalSheetHeader
import com.nanahoshi.audioplayer.ui.components.RoundedProgress
import com.nanahoshi.audioplayer.ui.components.SegmentedTabBar
import com.nanahoshi.audioplayer.ui.components.SourceBadge
import com.nanahoshi.audioplayer.ui.components.formatDuration
import com.nanahoshi.audioplayer.ui.components.pressScale
import com.nanahoshi.audioplayer.ui.components.rememberLocalNetworkAccess
import com.nanahoshi.audioplayer.ui.theme.LocalDarkTheme
import com.nanahoshi.audioplayer.ui.theme.LocalReduceMotion
import com.nanahoshi.audioplayer.ui.theme.Motion
import com.nanahoshi.audioplayer.ui.theme.SubtitleLarge
import com.nanahoshi.audioplayer.ui.theme.SubtitleReader
import com.nanahoshi.audioplayer.ui.theme.pressSpec
import kotlinx.coroutines.launch
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

@Composable
internal fun CueLine(text: String) {
    val reduce = LocalReduceMotion.current
    AnimatedContent(
        targetState = text,
        transitionSpec = {
            if (reduce) {
                EnterTransition.None togetherWith ExitTransition.None
            } else {
                fadeIn(tween(Motion.short, easing = Motion.enter)) togetherWith
                    fadeOut(tween(Motion.short, easing = Motion.exit))
            }
        },
        label = "subtitleLine",
    ) { line ->
        Text(
            line,
            style = SubtitleLarge,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth(),
        )
    }
}

@Composable
internal fun WhisperProgress(
    job: WhisperJobEntity,
    progress: TaskProgressSnapshot?,
    onStop: () -> Unit,
) {
    val translating = TranslateMark.isActive(job.translateStatus)
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            stringResource(
                if (translating) R.string.player_translating_subtitles else R.string.player_transcribing_subtitles,
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        RoundedProgress(
            progress = progress?.fraction(),
            modifier = Modifier.padding(top = 8.dp),
        )
        AppOutlinedButton(
            text = stringResource(R.string.common_stop),
            onClick = onStop,
            modifier = Modifier.padding(top = 8.dp),
        )
    }
}

@Composable
internal fun PlayButton(
    phase: PlaybackPhase,
    onClick: () -> Unit,
    horizontalPadding: Dp = 10.dp,
) {
    val interaction = remember { MutableInteractionSource() }
    val reduce = LocalReduceMotion.current
    val haptic = LocalHapticFeedback.current
    val isLoading = phase == PlaybackPhase.Preparing ||
        phase == PlaybackPhase.Buffering ||
        phase == PlaybackPhase.Recovering
    val isError = phase is PlaybackPhase.Error
    val activeShape = phase == PlaybackPhase.Playing || isLoading
    val corner by animateDpAsState(
        targetValue = if (activeShape) 24.dp else 36.dp,
        animationSpec = if (reduce) snap() else spring(dampingRatio = 0.7f, stiffness = 420f),
        label = "playButtonCorner",
    )
    val containerColor = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    val contentColor = if (isError) MaterialTheme.colorScheme.onError else MaterialTheme.colorScheme.onPrimary
    val a11yLabel = when {
        isLoading -> stringResource(R.string.a11y_player_buffering_cancel)
        phase == PlaybackPhase.Ended -> stringResource(R.string.player_restart_from_beginning)
        isError -> stringResource(R.string.common_retry)
        phase == PlaybackPhase.Playing -> stringResource(R.string.a11y_pause)
        else -> stringResource(R.string.a11y_play)
    }
    Surface(
        onClick = {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onClick()
        },
        interactionSource = interaction,
        shape = RoundedCornerShape(corner),
        color = containerColor,
        contentColor = contentColor,
        shadowElevation = 4.dp,
        modifier = Modifier
            .padding(horizontal = horizontalPadding)
            .size(72.dp)
            .pressScale(interaction)
            .semantics {
                role = Role.Button
                contentDescription = a11yLabel
            },
    ) {
        Box(contentAlignment = Alignment.Center) {
            when {
                isLoading -> CircularProgressIndicator(
                    modifier = Modifier.size(30.dp),
                    color = contentColor,
                    strokeWidth = 3.dp,
                )
                phase == PlaybackPhase.Ended -> Icon(
                    Icons.Default.Replay,
                    contentDescription = null,
                    modifier = Modifier.size(36.dp),
                )
                isError -> Icon(
                    Icons.Default.Refresh,
                    contentDescription = null,
                    modifier = Modifier.size(36.dp),
                )
                phase == PlaybackPhase.Playing -> Icon(
                    Icons.Default.Pause,
                    contentDescription = null,
                    modifier = Modifier.size(36.dp),
                )
                else -> Icon(
                    Icons.Default.PlayArrow,
                    contentDescription = null,
                    modifier = Modifier.size(36.dp),
                )
            }
        }
    }
}

@Composable
internal fun PlayerCollectionAction(
    row: com.nanahoshi.audioplayer.data.db.QueuedTrack?,
    link: com.nanahoshi.audioplayer.playback.PlayingBiliCollectionLink?,
    onOpen: (com.nanahoshi.audioplayer.bilibili.BiliCollection) -> Unit,
) {
    val collection = com.nanahoshi.audioplayer.playback.playingBiliCollection(row, link) ?: return
    val interaction = remember { MutableInteractionSource() }
    Surface(
        onClick = { onOpen(collection) },
        interactionSource = interaction,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier
            .widthIn(max = 260.dp)
            .heightIn(min = 48.dp)
            .pressScale(interaction)
            .semantics { role = Role.Button },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                Icons.Default.CollectionsBookmark,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = stringResource(R.string.player_collection_label, collection.title),
                style = MaterialTheme.typography.labelLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun PlayerDockAction(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    contentDescription: String? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    Surface(
        onClick = onClick,
        interactionSource = interaction,
        shape = CircleShape,
        color = if (active) {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.72f)
        },
        contentColor = if (active) {
            MaterialTheme.colorScheme.onSecondaryContainer
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        border = if (active) {
            null
        } else {
            BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
        },
        modifier = modifier
            .heightIn(min = 52.dp)
            .pressScale(interaction)
            .semantics { role = Role.Button },
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(
                icon,
                contentDescription = contentDescription,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun SeekBar(
    state: PlayerUiState,
    onSeek: (Long) -> Unit,
    abLoop: AbLoopState = AbLoopState(),
    onMarkAbPoint: (() -> Unit)? = null,
    onClearAbLoop: (() -> Unit)? = null,
) {
    val duration = state.durationMs
    val canScrub = duration > 0L
    var dragValue by remember(state.queueItemId, canScrub) { mutableStateOf<Float?>(null) }
    val previewPosition = dragValue?.let { playbackSeekPosition(it, duration) }
    val showAbLoop = (abLoop.hasA || abLoop.isActive) && canScrub
    val primaryColor = MaterialTheme.colorScheme.primary
    val tertiaryColor = MaterialTheme.colorScheme.tertiary
    Column {
        Box(Modifier.fillMaxWidth()) {
            Slider(
                value = dragValue ?: playbackProgress(state.positionMs, duration),
                enabled = canScrub,
                onValueChange = { dragValue = it },
                onValueChangeFinished = {
                    dragValue?.let { playbackSeekPosition(it, duration) }?.let(onSeek)
                    dragValue = null
                },
            )
            if (showAbLoop) {
                Canvas(
                    modifier = Modifier
                        .matchParentSize()
                        .padding(horizontal = 10.dp),
                ) {
                    val width = size.width
                    val centerY = size.height / 2f
                    val aFraction = abLoop.pointAMs?.let { playbackProgress(it, duration) }
                    val bFraction = abLoop.pointBMs?.let { playbackProgress(it, duration) }
                    if (aFraction != null && bFraction != null && bFraction > aFraction) {
                        val barHeight = 6.dp.toPx()
                        val left = width * aFraction
                        val right = width * bFraction
                        drawRoundRect(
                            color = tertiaryColor.copy(alpha = 0.55f),
                            topLeft = Offset(left, centerY - barHeight / 2f),
                            size = Size((right - left).coerceAtLeast(2.dp.toPx()), barHeight),
                            cornerRadius = CornerRadius(barHeight / 2f, barHeight / 2f),
                        )
                    }
                    val markerWidth = 3.dp.toPx()
                    val markerHeight = 14.dp.toPx()
                    if (aFraction != null) {
                        val x = (width * aFraction - markerWidth / 2f).coerceIn(0f, (width - markerWidth).coerceAtLeast(0f))
                        drawRoundRect(
                            color = primaryColor,
                            topLeft = Offset(x, centerY - markerHeight / 2f),
                            size = Size(markerWidth, markerHeight),
                            cornerRadius = CornerRadius(markerWidth / 2f, markerWidth / 2f),
                        )
                    }
                    if (bFraction != null) {
                        val x = (width * bFraction - markerWidth / 2f).coerceIn(0f, (width - markerWidth).coerceAtLeast(0f))
                        drawRoundRect(
                            color = tertiaryColor,
                            topLeft = Offset(x, centerY - markerHeight / 2f),
                            size = Size(markerWidth, markerHeight),
                            cornerRadius = CornerRadius(markerWidth / 2f, markerWidth / 2f),
                        )
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(
                formatDuration(previewPosition ?: state.positionMs),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                if (canScrub) formatDuration(duration) else stringResource(R.string.player_duration_unknown),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (showAbLoop) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val badgeText = if (abLoop.isActive && abLoop.pointAMs != null && abLoop.pointBMs != null) {
                    stringResource(
                        R.string.player_ab_loop_range_short,
                        formatDuration(abLoop.pointAMs),
                        formatDuration(abLoop.pointBMs),
                    )
                } else {
                    stringResource(
                        R.string.player_ab_loop_a_short,
                        formatDuration(abLoop.pointAMs ?: 0L),
                    )
                }
                Box(Modifier.weight(1f)) {
                    LabelBadge(
                        text = badgeText,
                        color = if (abLoop.isActive) tertiaryColor else primaryColor,
                    )
                }
                if (!abLoop.isActive && onMarkAbPoint != null) {
                    AppOutlinedButton(
                        text = stringResource(R.string.player_ab_loop_set_b),
                        onClick = onMarkAbPoint,
                        compact = true,
                    )
                }
                if (onClearAbLoop != null) {
                    AppOutlinedButton(
                        text = stringResource(R.string.player_ab_loop_clear),
                        onClick = onClearAbLoop,
                        compact = true,
                    )
                }
            }
        }
    }
}

@Composable
internal fun repeatModeLabelRes(repeatMode: Int): Int = when (repeatMode) {
    Player.REPEAT_MODE_ONE -> R.string.player_repeat_one
    Player.REPEAT_MODE_ALL -> R.string.player_repeat_all
    else -> R.string.player_repeat_off
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PlayerQuickBar(
    repeatMode: Int,
    onCycleRepeatMode: () -> Unit,
    playbackSpeed: Float,
    channelMode: ChannelMode,
    onOpenAudioTuning: () -> Unit,
    isFavorite: Boolean,
    favoriteEnabled: Boolean = true,
    onToggleFavorite: () -> Unit,
    bookmarkCount: Int,
    onOpenBookmarks: () -> Unit,
    modifier: Modifier = Modifier,
    abLoop: AbLoopState = AbLoopState(),
    onMarkAbLoopPoint: (() -> Unit)? = null,
    playbackTuning: PlaybackTuning = PlaybackTuning(),
) {
    val repeatLabel = stringResource(repeatModeLabelRes(repeatMode))
    val repeatActive = repeatMode != Player.REPEAT_MODE_OFF
    val tuningActive = abs(playbackSpeed - 1f) >= 0.02f ||
        channelMode != ChannelMode.NORMAL ||
        playbackTuning.loudnessBoostEnabled ||
        playbackTuning.pauseRewindEnabled
    val abActive = abLoop.hasA || abLoop.isActive
    val speedLabel = stringResource(R.string.player_speed_short, formatSpeedShort(playbackSpeed))
    val tuningA11y = stringResource(R.string.a11y_player_audio_tuning)
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = onCycleRepeatMode,
            modifier = Modifier.size(48.dp),
        ) {
            Icon(
                imageVector = if (repeatMode == Player.REPEAT_MODE_ONE) Icons.Default.RepeatOne else Icons.Default.Repeat,
                contentDescription = stringResource(R.string.a11y_player_repeat_mode, repeatLabel),
                tint = if (repeatActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (onMarkAbLoopPoint != null) {
            IconButton(
                onClick = onMarkAbLoopPoint,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.Loop,
                    contentDescription = stringResource(
                        when {
                            abLoop.isActive -> R.string.a11y_player_ab_loop_clear
                            abLoop.hasA -> R.string.a11y_player_ab_loop_set_b
                            else -> R.string.a11y_player_ab_loop_set_a
                        },
                    ),
                    tint = if (abActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        val interaction = remember { MutableInteractionSource() }
        Surface(
            onClick = onOpenAudioTuning,
            interactionSource = interaction,
            shape = CircleShape,
            color = if (tuningActive) {
                MaterialTheme.colorScheme.secondaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.72f)
            },
            contentColor = if (tuningActive) {
                MaterialTheme.colorScheme.onSecondaryContainer
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            border = if (tuningActive) {
                null
            } else {
                BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
            },
            modifier = Modifier
                .heightIn(min = 48.dp)
                .pressScale(interaction)
                .semantics {
                    role = Role.Button
                    contentDescription = tuningA11y
                },
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    Icons.Default.Speed,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = speedLabel,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        IconButton(
            onClick = onToggleFavorite,
            enabled = favoriteEnabled,
            modifier = Modifier.size(48.dp),
        ) {
            Icon(
                imageVector = if (isFavorite && favoriteEnabled) Icons.Default.Favorite else Icons.Outlined.FavoriteBorder,
                contentDescription = stringResource(
                    when {
                        !favoriteEnabled -> R.string.player_collection_trial_disabled
                        isFavorite -> R.string.a11y_player_unfavorite
                        else -> R.string.a11y_player_favorite
                    },
                ),
                tint = when {
                    !favoriteEnabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
                    isFavorite -> MaterialTheme.colorScheme.primary
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
        }
        IconButton(
            onClick = onOpenBookmarks,
            modifier = Modifier.size(48.dp),
        ) {
            Icon(
                imageVector = if (bookmarkCount > 0) Icons.Default.Bookmark else Icons.Outlined.BookmarkBorder,
                contentDescription = stringResource(R.string.a11y_player_bookmarks),
                tint = if (bookmarkCount > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun DesktopSubtitleLockedBanner(
    explanationRes: Int,
    showUnlockHint: Boolean,
    onUnlock: () -> Unit,
    onDismissHint: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val unlockDesc = stringResource(R.string.a11y_desktop_unlock_button)
    val interaction = remember { MutableInteractionSource() }
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Surface(
            onClick = onUnlock,
            interactionSource = interaction,
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .pressScale(interaction)
                .semantics {
                    role = Role.Button
                    contentDescription = unlockDesc
                },
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                Icon(
                    Icons.Default.LockOpen,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.size(8.dp))
                Text(
                    text = stringResource(R.string.player_desktop_subtitle_locked_pill),
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (showUnlockHint) {
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(explanationRes),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = onDismissHint) {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = stringResource(R.string.a11y_dismiss_hint),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
    }
}
