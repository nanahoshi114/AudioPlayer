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
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.media3.common.Player
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.layout.width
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
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.nanahoshi.audioplayer.data.BedtimeAnchor
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Switch
import com.nanahoshi.audioplayer.playback.AbLoopState
import com.nanahoshi.audioplayer.playback.ChannelMode
import com.nanahoshi.audioplayer.playback.ChannelStatus
import com.nanahoshi.audioplayer.playback.PlaybackTuning
import com.nanahoshi.audioplayer.playback.PlayerUiState
import com.nanahoshi.audioplayer.playback.SleepTimerState
import com.nanahoshi.audioplayer.data.db.UserBookmarkEntity
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.HorizontalDivider
import com.nanahoshi.audioplayer.ui.components.AppOutlinedButton
import com.nanahoshi.audioplayer.ui.components.BookmarkEditDialog
import com.nanahoshi.audioplayer.ui.components.LabelBadge
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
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
import com.nanahoshi.audioplayer.ui.components.AppFilterChip
import com.nanahoshi.audioplayer.ui.components.AppPrimaryButton
import com.nanahoshi.audioplayer.ui.components.AppTextButton
import com.nanahoshi.audioplayer.ui.components.AppTonalButton
import com.nanahoshi.audioplayer.ui.components.AppTopBar
import com.nanahoshi.audioplayer.ui.components.ConfirmActionDialog
import com.nanahoshi.audioplayer.ui.components.CoverImage
import com.nanahoshi.audioplayer.ui.components.DeleteSubtitleLanguageDialog
import com.nanahoshi.audioplayer.ui.components.EmptyState
import com.nanahoshi.audioplayer.ui.components.InfoNoticeDialog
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SleepTimerDialog(
    onDismiss: () -> Unit,
    onStartMinutes: (Int) -> Unit,
    onStartCustomMs: (Long) -> Unit,
    onStartAtTrackEnd: () -> Unit,
    onStartAtChapterEnd: () -> Unit,
    sleepTimerState: SleepTimerState = SleepTimerState.Off,
    remainingMs: Long? = null,
    hasChapters: Boolean = false,
    onCancelTimer: (() -> Unit)? = null,
    bedtimeAnchor: BedtimeAnchor? = null,
    onRestoreBedtimeAnchor: (() -> Unit)? = null,
) {
    var customExpanded by remember { mutableStateOf(false) }
    var minutes by remember { mutableStateOf("") }
    var seconds by remember { mutableStateOf("") }
    val reduce = LocalReduceMotion.current
    val input = validateSleepTimerInput(minutes, seconds)
    val active = sleepTimerState != SleepTimerState.Off || remainingMs != null
    val activeText = when (sleepTimerState) {
        is SleepTimerState.EndOfTrack -> stringResource(R.string.player_sleep_active_end_of_track)
        is SleepTimerState.EndOfChapter -> stringResource(R.string.player_sleep_active_end_of_chapter)
        is SleepTimerState.Minutes -> stringResource(
            R.string.player_sleep_timer_active_remaining,
            formatDuration(remainingMs ?: sleepTimerState.totalMs),
        )
        SleepTimerState.Off -> remainingMs?.let {
            stringResource(R.string.player_sleep_timer_active_remaining, formatDuration(it))
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.player_sleep_timer)) },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                if (active && activeText != null) {
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.fillMaxWidth().padding(bottom = if (onCancelTimer != null) 0.dp else 12.dp),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                Icons.Outlined.Timer,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = activeText,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                    if (onCancelTimer != null) {
                        AppTonalButton(
                            text = stringResource(R.string.player_cancel_timer),
                            onClick = {
                                onCancelTimer()
                                onDismiss()
                            },
                            destructive = true,
                            leadingIcon = Icons.Default.Close,
                            modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 12.dp),
                        )
                    }
                }
                if (bedtimeAnchor != null && onRestoreBedtimeAnchor != null) {
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 12.dp),
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.player_bedtime_anchor_card_title),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = bedtimeAnchor.titleSnapshot.ifBlank {
                                        stringResource(R.string.player_now_playing)
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                LabelBadge(
                                    text = formatDuration(bedtimeAnchor.positionMs),
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                            ) {
                                AppOutlinedButton(
                                    text = stringResource(R.string.player_bedtime_anchor_restore),
                                    onClick = {
                                        onRestoreBedtimeAnchor()
                                        onDismiss()
                                    },
                                    compact = true,
                                )
                            }
                        }
                    }
                }
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    sleepTimerPresets.forEach { preset ->
                        val isPresetActive = (sleepTimerState as? SleepTimerState.Minutes)?.totalMs == preset * 60_000L
                        AppFilterChip(
                            selected = isPresetActive,
                            onClick = {
                                onStartMinutes(preset)
                                onDismiss()
                            },
                            label = stringResource(R.string.player_timer_preset_minutes, preset),
                        )
                    }
                    AppFilterChip(
                        selected = sleepTimerState is SleepTimerState.EndOfTrack,
                        onClick = {
                            onStartAtTrackEnd()
                            onDismiss()
                        },
                        label = stringResource(R.string.player_sleep_end_of_track),
                    )
                    if (hasChapters) {
                        AppFilterChip(
                            selected = sleepTimerState is SleepTimerState.EndOfChapter,
                            onClick = {
                                onStartAtChapterEnd()
                                onDismiss()
                            },
                            label = stringResource(R.string.player_sleep_end_of_chapter),
                        )
                    }
                }
                AppTextButton(
                    text = stringResource(R.string.player_sleep_custom_duration),
                    onClick = { customExpanded = !customExpanded },
                    trailingIcon = if (customExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                    modifier = Modifier.padding(top = 8.dp).align(Alignment.CenterHorizontally),
                )
                AnimatedVisibility(
                    visible = customExpanded,
                    enter = if (reduce) EnterTransition.None else expandVertically() + fadeIn(),
                    exit = if (reduce) ExitTransition.None else shrinkVertically() + fadeOut(),
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(top = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = minutes,
                            onValueChange = { minutes = it.filter(Char::isDigit).take(4) },
                            label = { Text(stringResource(R.string.player_timer_minutes)) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedTextField(
                            value = seconds,
                            onValueChange = { seconds = it.filter(Char::isDigit).take(2) },
                            label = { Text(stringResource(R.string.player_timer_seconds)) },
                            singleLine = true,
                            isError = input.secondsOutOfRange,
                            supportingText = if (input.secondsOutOfRange) {
                                { Text(stringResource(R.string.player_timer_seconds_error)) }
                            } else {
                                null
                            },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        },
        confirmButton = {
            if (customExpanded) {
                AppPrimaryButton(
                    text = stringResource(R.string.player_start_timer),
                    onClick = {
                        onStartCustomMs(input.totalMs)
                        onDismiss()
                    },
                    enabled = input.valid,
                )
            }
        },
        dismissButton = {
            AppTextButton(
                text = stringResource(R.string.common_close),
                onClick = onDismiss,
            )
        },
    )
}

private val sleepTimerPresets = listOf(15, 30, 45, 60)
private val playbackSpeedPresets = listOf(0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f)
internal val loudnessBoostPresetMbs = listOf(0, 300, 600, 900, 1200)
internal val pauseRewindSecondOptions = listOf(3, 5, 8, 10)

@Composable
internal fun formatLoudnessGainDb(levelMb: Int): String {
    val db = (levelMb.coerceIn(0, 1200) / 100f).roundToInt()
    return if (db <= 0) {
        stringResource(R.string.player_loudness_boost_gain_zero)
    } else {
        stringResource(R.string.player_loudness_boost_gain_plus, db)
    }
}

internal fun formatSpeedShort(speed: Float): String {
    val rounded = (speed * 100f).roundToInt() / 100f
    return when {
        abs(rounded - rounded.roundToInt()) < 0.005f -> String.format(Locale.US, "%.1f", rounded)
        abs(rounded * 10f - (rounded * 10f).roundToInt()) < 0.05f -> String.format(Locale.US, "%.1f", rounded)
        else -> String.format(Locale.US, "%.2f", rounded)
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun AudioTuningSheet(
    repeatMode: Int,
    onRepeatModeChange: (Int) -> Unit,
    playbackSpeed: Float,
    onPlaybackSpeedChange: (Float) -> Unit,
    channelMode: ChannelMode,
    channelStatus: ChannelStatus,
    onChannelModeChange: (ChannelMode) -> Unit,
    onDismiss: () -> Unit,
    abLoop: AbLoopState = AbLoopState(),
    onSetAbLoopA: () -> Unit = {},
    onSetAbLoopB: () -> Unit = {},
    onClearAbLoop: () -> Unit = {},
    playbackTuning: PlaybackTuning = PlaybackTuning(),
    onLoudnessBoostEnabledChange: (Boolean) -> Unit = {},
    onLoudnessBoostLevelMbChange: (Int) -> Unit = {},
    onPauseRewindEnabledChange: (Boolean) -> Unit = {},
    onPauseRewindSecondsChange: (Int) -> Unit = {},
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        ModalSheetHeader(
            title = stringResource(R.string.player_audio_tuning),
            onDismiss = onDismiss,
            showDivider = false,
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.player_repeat_mode),
                style = MaterialTheme.typography.titleMedium,
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf(
                    Player.REPEAT_MODE_OFF to R.string.player_repeat_off,
                    Player.REPEAT_MODE_ONE to R.string.player_repeat_one,
                    Player.REPEAT_MODE_ALL to R.string.player_repeat_all,
                ).forEach { (mode, labelRes) ->
                    AppFilterChip(
                        selected = repeatMode == mode,
                        onClick = { onRepeatModeChange(mode) },
                        label = stringResource(labelRes),
                    )
                }
            }
            HorizontalDivider()
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.player_playback_speed),
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = stringResource(R.string.player_speed_value, playbackSpeed),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                playbackSpeedPresets.forEach { preset ->
                    AppFilterChip(
                        selected = abs(playbackSpeed - preset) < 0.02f,
                        onClick = { onPlaybackSpeedChange(preset) },
                        label = stringResource(R.string.player_speed_short, formatSpeedShort(preset)),
                    )
                }
            }
            Slider(
                value = playbackSpeed.coerceIn(0.75f, 2.0f),
                onValueChange = { raw ->
                    val snapped = ((raw * 20f).roundToInt() / 20f).coerceIn(0.75f, 2.0f)
                    onPlaybackSpeedChange(snapped)
                },
                valueRange = 0.75f..2.0f,
                modifier = Modifier.fillMaxWidth(),
            )
            HorizontalDivider()
            Text(
                text = stringResource(R.string.player_channel_mode),
                style = MaterialTheme.typography.titleMedium,
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf(
                    ChannelMode.NORMAL to R.string.player_channel_normal,
                    ChannelMode.SWAP_LR to R.string.player_channel_swap_lr,
                    ChannelMode.MONO_MIX to R.string.player_channel_mono_mix,
                ).forEach { (mode, labelRes) ->
                    AppFilterChip(
                        selected = channelMode == mode,
                        onClick = { onChannelModeChange(mode) },
                        label = stringResource(labelRes),
                    )
                }
            }
            if (channelMode != ChannelMode.NORMAL && channelStatus == ChannelStatus.BYPASSED) {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Outlined.ErrorOutline,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = stringResource(R.string.player_channel_bypassed_notice),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
            HorizontalDivider()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .toggleable(
                        value = playbackTuning.loudnessBoostEnabled,
                        role = Role.Switch,
                        onValueChange = onLoudnessBoostEnabledChange,
                    ),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier.weight(1f).padding(end = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.player_loudness_boost),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    if (playbackTuning.loudnessBoostEnabled) {
                        Text(
                            text = formatLoudnessGainDb(playbackTuning.loudnessBoostLevelMb),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                Switch(
                    checked = playbackTuning.loudnessBoostEnabled,
                    onCheckedChange = null,
                )
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                loudnessBoostPresetMbs.forEach { presetMb ->
                    AppFilterChip(
                        selected = playbackTuning.loudnessBoostLevelMb == presetMb,
                        enabled = playbackTuning.loudnessBoostEnabled,
                        onClick = { onLoudnessBoostLevelMbChange(presetMb) },
                        label = formatLoudnessGainDb(presetMb),
                    )
                }
            }
            Slider(
                value = playbackTuning.loudnessBoostLevelMb.coerceIn(0, 1200).toFloat(),
                onValueChange = { raw ->
                    val snapped = ((raw / 100f).roundToInt() * 100).coerceIn(0, 1200)
                    onLoudnessBoostLevelMbChange(snapped)
                },
                enabled = playbackTuning.loudnessBoostEnabled,
                valueRange = 0f..1200f,
                steps = 11,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                text = stringResource(R.string.player_loudness_boost_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            HorizontalDivider()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .toggleable(
                        value = playbackTuning.pauseRewindEnabled,
                        role = Role.Switch,
                        onValueChange = onPauseRewindEnabledChange,
                    ),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.player_pause_rewind),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f).padding(end = 12.dp),
                )
                Switch(
                    checked = playbackTuning.pauseRewindEnabled,
                    onCheckedChange = null,
                )
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                pauseRewindSecondOptions.forEach { sec ->
                    AppFilterChip(
                        selected = playbackTuning.pauseRewindSeconds == sec,
                        enabled = playbackTuning.pauseRewindEnabled,
                        onClick = { onPauseRewindSecondsChange(sec) },
                        label = stringResource(R.string.player_pause_rewind_seconds_option, sec),
                    )
                }
            }
            Text(
                text = stringResource(R.string.player_pause_rewind_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            HorizontalDivider()
            Text(
                text = stringResource(R.string.player_ab_loop),
                style = MaterialTheme.typography.titleMedium,
            )
            val abStatusText = when {
                abLoop.isActive && abLoop.pointAMs != null && abLoop.pointBMs != null -> stringResource(
                    R.string.player_ab_loop_range,
                    formatDuration(abLoop.pointAMs),
                    formatDuration(abLoop.pointBMs),
                )
                abLoop.hasA && abLoop.pointAMs != null -> stringResource(
                    R.string.player_ab_loop_point_a,
                    formatDuration(abLoop.pointAMs),
                )
                else -> stringResource(R.string.player_ab_loop_inactive)
            }
            Text(
                text = abStatusText,
                style = MaterialTheme.typography.bodySmall,
                color = if (abLoop.isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AppOutlinedButton(
                    text = stringResource(R.string.player_ab_loop_set_a),
                    onClick = onSetAbLoopA,
                )
                AppOutlinedButton(
                    text = stringResource(R.string.player_ab_loop_set_b),
                    onClick = onSetAbLoopB,
                    enabled = abLoop.hasA,
                )
                AppOutlinedButton(
                    text = stringResource(R.string.player_ab_loop_clear),
                    onClick = onClearAbLoop,
                    enabled = abLoop.hasA || abLoop.isActive,
                    destructive = true,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun BookmarksSheet(
    contentKey: String?,
    bookmarks: List<UserBookmarkEntity>,
    trialActive: Boolean,
    onJump: (UserBookmarkEntity) -> Unit,
    onAddBookmark: (note: String) -> Unit,
    onDeleteBookmark: (Long) -> Unit,
    onDismiss: () -> Unit,
    onEditBookmark: (Long, String) -> Unit = { _, _ -> },
    onAbLoopBookmark: ((Long, Long) -> Unit)? = null,
    onExportBookmarks: (() -> Unit)? = null,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var note by remember(contentKey) { mutableStateOf("") }
    var editingBookmark by remember { mutableStateOf<UserBookmarkEntity?>(null) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        ModalSheetHeader(
            title = stringResource(R.string.player_bookmarks),
            onDismiss = onDismiss,
            showDivider = false,
            trailing = if (bookmarks.isNotEmpty() && onExportBookmarks != null) {
                {
                    AppOutlinedButton(
                        text = stringResource(R.string.bookmark_export_action),
                        onClick = onExportBookmarks,
                        compact = true,
                        modifier = Modifier.padding(end = 4.dp),
                    )
                }
            } else {
                null
            },
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding(),
        ) {
            if (trialActive) {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                ) {
                    Text(
                        text = stringResource(R.string.player_bookmark_trial_disabled),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    )
                }
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = note,
                        onValueChange = { note = it.take(120) },
                        label = { Text(stringResource(R.string.player_bookmark_note_label)) },
                        placeholder = { Text(stringResource(R.string.player_bookmark_note_placeholder)) },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    AppTonalButton(
                        text = stringResource(R.string.player_add_bookmark),
                        leadingIcon = Icons.Default.BookmarkAdd,
                        onClick = {
                            onAddBookmark(note.trim())
                            note = ""
                        },
                    )
                }
            }
            if (bookmarks.isEmpty()) {
                EmptyState(
                    title = stringResource(R.string.player_bookmarks_empty_title),
                    message = stringResource(R.string.player_bookmarks_empty_message),
                    modifier = Modifier.padding(bottom = 24.dp),
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp),
                ) {
                    items(bookmarks, key = { it.id }) { bookmark ->
                        val endMs = bookmark.endPositionMs?.takeIf { it > bookmark.positionMs }
                        val badgeText = if (endMs != null) {
                            stringResource(
                                R.string.bookmark_range_badge,
                                formatDuration(bookmark.positionMs),
                                formatDuration(endMs),
                            )
                        } else {
                            formatDuration(bookmark.positionMs)
                        }
                        val excerptText = bookmark.subtitleExcerpt?.takeIf { it.isNotBlank() && bookmark.note.isNotBlank() }
                        val showAbButton = endMs != null && onAbLoopBookmark != null
                        ListItem(
                            headlineContent = {
                                FlowRow(
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    itemVerticalAlignment = Alignment.CenterVertically,
                                ) {
                                    LabelBadge(
                                        text = badgeText,
                                        color = if (endMs != null) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary,
                                    )
                                    val titleText = bookmark.note.takeIf { it.isNotBlank() }
                                        ?: bookmark.subtitleExcerpt?.takeIf { it.isNotBlank() }
                                    if (titleText != null) {
                                        Text(
                                            text = titleText,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            },
                            supportingContent = if (excerptText != null || showAbButton) {
                                {
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        if (excerptText != null) {
                                            Text(
                                                text = excerptText,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                        if (endMs != null && onAbLoopBookmark != null) {
                                            AppOutlinedButton(
                                                text = stringResource(R.string.bookmark_ab_loop),
                                                onClick = {
                                                    onAbLoopBookmark(bookmark.positionMs, endMs)
                                                    onDismiss()
                                                },
                                                compact = true,
                                            )
                                        }
                                    }
                                }
                            } else {
                                null
                            },
                            trailingContent = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    IconButton(onClick = { editingBookmark = bookmark }) {
                                        Icon(
                                            Icons.Default.Edit,
                                            contentDescription = stringResource(R.string.a11y_bookmark_edit),
                                        )
                                    }
                                    IconButton(onClick = { onDeleteBookmark(bookmark.id) }) {
                                        Icon(
                                            Icons.Default.Delete,
                                            contentDescription = stringResource(R.string.a11y_player_delete_bookmark),
                                        )
                                    }
                                }
                            },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            modifier = Modifier.clickable {
                                onJump(bookmark)
                                onDismiss()
                            },
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
        }
    }
    editingBookmark?.let { target ->
        BookmarkEditDialog(
            initialNote = target.note,
            onSave = { updated ->
                onEditBookmark(target.id, updated)
                editingBookmark = null
            },
            onDismiss = { editingBookmark = null },
        )
    }
}

@Composable
internal fun ReaderStyleDialog(
    fontScale: Float,
    lineSpacing: Float,
    onFontScaleChange: (Float) -> Unit,
    onLineSpacingChange: (Float) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.player_reader_style_title)) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = stringResource(R.string.player_reader_font_scale, (fontScale * 100f).roundToInt()),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Slider(
                    value = fontScale.coerceIn(0.75f, 2.0f),
                    onValueChange = { raw ->
                        onFontScaleChange(((raw * 20f).roundToInt() / 20f).coerceIn(0.75f, 2.0f))
                    },
                    valueRange = 0.75f..2.0f,
                )
                Text(
                    text = stringResource(R.string.player_reader_line_spacing, lineSpacing),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Slider(
                    value = lineSpacing.coerceIn(0.75f, 2.0f),
                    onValueChange = { raw ->
                        onLineSpacingChange(((raw * 20f).roundToInt() / 20f).coerceIn(0.75f, 2.0f))
                    },
                    valueRange = 0.75f..2.0f,
                )
            }
        },
        confirmButton = {
            AppPrimaryButton(
                text = stringResource(R.string.common_done),
                onClick = onDismiss,
            )
        },
        dismissButton = {
            AppOutlinedButton(
                text = stringResource(R.string.player_reader_style_reset),
                onClick = {
                    onFontScaleChange(1.0f)
                    onLineSpacingChange(1.0f)
                },
            )
        },
    )
}

@Composable
internal fun SubtitleManageDialog(
    regenerateAllowed: Boolean,
    hasManualBinding: Boolean,
    canDeleteChinese: Boolean,
    canDeleteOriginal: Boolean,
    canDeleteGenerated: Boolean,
    onRegenerate: () -> Unit,
    onClearBinding: () -> Unit,
    onDeleteChinese: () -> Unit,
    onDeleteOriginal: () -> Unit,
    onDeleteGenerated: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.player_subtitle_manage_title)) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.player_subtitle_manage_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (regenerateAllowed) {
                    AppOutlinedButton(
                        text = stringResource(R.string.player_regenerate_subtitle),
                        onClick = {
                            onDismiss()
                            onRegenerate()
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (hasManualBinding) {
                    AppOutlinedButton(
                        text = stringResource(R.string.player_clear_subtitle_binding),
                        onClick = {
                            onDismiss()
                            onClearBinding()
                        },
                        destructive = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (canDeleteChinese) {
                    AppOutlinedButton(
                        text = stringResource(R.string.player_delete_chinese_subtitle),
                        onClick = {
                            onDismiss()
                            onDeleteChinese()
                        },
                        destructive = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (canDeleteOriginal) {
                    AppOutlinedButton(
                        text = stringResource(R.string.player_delete_original_subtitle),
                        onClick = {
                            onDismiss()
                            onDeleteOriginal()
                        },
                        destructive = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (canDeleteGenerated) {
                    AppOutlinedButton(
                        text = stringResource(R.string.player_delete_generated_subtitle),
                        onClick = {
                            onDismiss()
                            onDeleteGenerated()
                        },
                        destructive = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
        confirmButton = {
            AppTextButton(
                text = stringResource(R.string.common_close),
                onClick = onDismiss,
            )
        },
    )
}

/** 字幕选择弹层的目标曲目解析结果；Loading 期间不闪示「未入库曲目」。 */
internal sealed interface SubtitlePickerResolution {
    data object Loading : SubtitlePickerResolution
    data object Unlisted : SubtitlePickerResolution
    data class Ready(val track: TrackEntity) : SubtitlePickerResolution
}

internal enum class SubtitleDeleteMode { ALL_GENERATED, CHINESE_ONLY, ORIGINAL_ONLY }

internal data class PendingSubtitleDelete(
    val row: com.nanahoshi.audioplayer.data.db.QueuedTrack,
    val mode: SubtitleDeleteMode,
    val generatedFingerprint: String?,
    val overlayOutputName: String?,
)

@Composable
internal fun WhisperPromptDialog(viewModel: PlayerViewModel) {
    when (val prompt = viewModel.whisperPrompt) {
        WhisperPrompt.NeedSettings -> InfoNoticeDialog(
            message = stringResource(R.string.player_whisper_setup_help),
            confirmLabel = stringResource(R.string.player_got_it),
            onDismiss = viewModel::dismissWhisperPrompt,
        )
        is WhisperPrompt.NeedModelDownload -> InfoNoticeDialog(
            message = com.nanahoshi.audioplayer.data.missingOfflineWhisperModelMessage(prompt.model).asString(),
            confirmLabel = stringResource(R.string.player_got_it),
            onDismiss = viewModel::dismissWhisperPrompt,
        )
        is WhisperPrompt.NeedDownload -> ConfirmActionDialog(
            message = stringResource(R.string.player_download_for_subtitle),
            confirmLabel = stringResource(R.string.common_download),
            destructive = false,
            onConfirm = viewModel::confirmWhisperDownload,
            onDismiss = viewModel::dismissWhisperPrompt,
        )
        null -> Unit
    }
    if (viewModel.translatePrompt) {
        InfoNoticeDialog(
            message = stringResource(R.string.player_translate_setup_help),
            confirmLabel = stringResource(R.string.player_got_it),
            onDismiss = viewModel::dismissTranslatePrompt,
        )
    }
}
