package com.nanahoshi.audioplayer.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.nanahoshi.audioplayer.AppGraph
import com.nanahoshi.audioplayer.R
import com.nanahoshi.audioplayer.data.ByteSizeFormatter
import com.nanahoshi.audioplayer.data.SplitEvent
import com.nanahoshi.audioplayer.data.SplitPreview
import com.nanahoshi.audioplayer.data.SplitTaskPhase
import com.nanahoshi.audioplayer.data.SplitTaskState
import com.nanahoshi.audioplayer.data.db.TrackEntity
import com.nanahoshi.audioplayer.text.TextRef
import com.nanahoshi.audioplayer.text.UserFacingException
import com.nanahoshi.audioplayer.text.asString
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** 管理单页的章节切分预览、任务发起与自有任务 Snackbar 去重提示。 */
internal class ChapterSplitUiController(
    private val graph: AppGraph,
    private val scope: CoroutineScope,
) {
    private val mutablePreview = MutableStateFlow<SplitPreview?>(null)
    val preview: StateFlow<SplitPreview?> = mutablePreview.asStateFlow()
    val taskState: StateFlow<SplitTaskState?> = graph.jaChapterSplits.state

    private val ownedTaskIds = mutableSetOf<String>()
    private var previewTrack: TrackEntity? = null
    private var previewJob: Job? = null

    init {
        scope.launch {
            graph.jaChapterSplits.events.collect { event ->
                val taskId = when (event) {
                    is SplitEvent.Completed -> event.completion.taskId
                    is SplitEvent.Failed -> event.taskId
                    is SplitEvent.Cancelled -> event.taskId
                }
                val owned = synchronized(ownedTaskIds) { ownedTaskIds.remove(taskId) }
                if (!owned) return@collect
                when (event) {
                    is SplitEvent.Completed -> {
                        val completion = event.completion
                        if (completion.reusedCount > 0) {
                            graph.show(
                                R.string.ja_split_completed_reused,
                                completion.createdOrUpdatedCount,
                                completion.reusedCount,
                            )
                        } else {
                            graph.show(R.string.ja_split_completed, completion.createdOrUpdatedCount)
                        }
                    }
                    is SplitEvent.Cancelled -> graph.show(R.string.ja_split_cancelled)
                    is SplitEvent.Failed -> graph.show(
                        TextRef.Res(R.string.ja_split_failed, listOf(event.reason)),
                    )
                }
            }
        }
    }

    fun request(track: TrackEntity) {
        previewJob?.cancel()
        previewJob = scope.launch {
            try {
                val result = graph.jaChapterSplits.preview(track)
                previewTrack = track
                mutablePreview.value = result
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                graph.showError(error, R.string.ja_split_source_unreadable)
            }
        }
    }

    fun confirm() {
        val current = mutablePreview.value ?: return
        val track = previewTrack?.takeIf { it.id == current.sourceTrackId } ?: return
        if (current.unsupportedReason != null || current.slices.isEmpty()) return
        mutablePreview.value = null
        previewTrack = null
        try {
            val taskId = graph.jaChapterSplits.startSplit(track)
            synchronized(ownedTaskIds) { ownedTaskIds.add(taskId) }
        } catch (error: UserFacingException) {
            graph.show(error.userText)
        } catch (error: Exception) {
            graph.showError(error, R.string.ja_split_output_failed)
        }
    }

    fun dismissPreview() {
        previewJob?.cancel()
        mutablePreview.value = null
        previewTrack = null
    }

    fun cancel(taskId: String) {
        graph.jaChapterSplits.cancel(taskId)
    }
}

@Composable
internal fun ChapterSplitConfirmDialog(
    preview: SplitPreview,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val canConfirm = preview.unsupportedReason == null && preview.slices.isNotEmpty()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.ja_split_confirm_title)) },
        text = {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item {
                    Text(
                        text = preview.sourceTitle,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                val sourceFormat = preview.format
                if (preview.sourceSizeBytes > 0L) {
                    item {
                        Text(
                            text = if (sourceFormat != null) {
                                stringResource(
                                    R.string.ja_split_confirm_source_format_size,
                                    sourceFormat.name,
                                    ByteSizeFormatter.format(preview.sourceSizeBytes),
                                )
                            } else {
                                stringResource(
                                    R.string.ja_split_confirm_source_size_only,
                                    ByteSizeFormatter.format(preview.sourceSizeBytes),
                                )
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                item {
                    Text(
                        text = stringResource(R.string.ja_split_confirm_lossless_note),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                if (preview.unsupportedReason == null && preview.estimatedOutputBytes > 0L) {
                    item {
                        Text(
                            text = stringResource(
                                R.string.ja_split_confirm_estimated_size,
                                ByteSizeFormatter.format(preview.estimatedOutputBytes),
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (preview.excludedIntroMs > 0L) {
                    item {
                        Text(
                            text = stringResource(
                                R.string.ja_split_confirm_excluded_intro,
                                formatDuration(preview.excludedIntroMs),
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (preview.hasExistingSplits) {
                    item {
                        Text(
                            text = stringResource(R.string.ja_split_confirm_existing_splits),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.secondary,
                        )
                    }
                }
                if (preview.unsupportedReason != null) {
                    item {
                        Text(
                            text = preview.unsupportedReason.asString(),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
                if (preview.slices.isNotEmpty()) {
                    item { HorizontalDivider() }
                    item {
                        Text(
                            text = stringResource(R.string.ja_split_confirm_chapters_header, preview.slices.size),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                items(preview.slices, key = { it.index }) { slice ->
                    val spanMs = (slice.webEndMs - slice.webStartMs).coerceAtLeast(0L)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Text(
                            text = stringResource(R.string.ja_split_chapter_index, slice.index),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            softWrap = false,
                        )
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = slice.title,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = stringResource(
                                    R.string.ja_split_confirm_chapter_span,
                                    formatDuration(slice.webStartMs),
                                    formatDuration(slice.webEndMs),
                                    formatDuration(spanMs),
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                enabled = canConfirm,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.ja_split_confirm_button))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.common_cancel))
            }
        },
    )
}

@Composable
internal fun ChapterSplitProgressDialog(
    state: SplitTaskState,
    onCancel: (String) -> Unit,
) {
    val progressDesc = stringResource(R.string.a11y_ja_split_progress)
    val progress = when (state.phase) {
        SplitTaskPhase.SPLITTING -> when {
            state.totalBytes > 0L -> (state.bytesProcessed.toFloat() / state.totalBytes.toFloat()).coerceIn(0f, 1f)
            state.totalChapters > 0 -> (state.completedChapters.toFloat() / state.totalChapters.toFloat()).coerceIn(0f, 1f)
            else -> null
        }
        SplitTaskPhase.PREPARING, SplitTaskPhase.COMMITTING -> null
    }
    val statusText = when (state.phase) {
        SplitTaskPhase.PREPARING -> stringResource(R.string.ja_split_progress_preparing)
        SplitTaskPhase.SPLITTING -> stringResource(
            R.string.ja_split_progress_splitting,
            state.completedChapters.coerceAtMost(state.totalChapters),
            state.totalChapters,
        )
        SplitTaskPhase.COMMITTING -> stringResource(R.string.ja_split_progress_committing)
    }
    AlertDialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        title = { Text(stringResource(R.string.ja_split_progress_title)) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = state.sourceTitle,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                RoundedProgress(
                    progress = progress,
                    modifier = Modifier.semantics { contentDescription = progressDesc },
                )
                if (state.phase == SplitTaskPhase.SPLITTING && state.totalBytes > 0L) {
                    Text(
                        text = stringResource(
                            R.string.ja_split_progress_bytes,
                            ByteSizeFormatter.format(state.bytesProcessed),
                            ByteSizeFormatter.format(state.totalBytes),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(
                onClick = { onCancel(state.taskId) },
                enabled = state.phase != SplitTaskPhase.COMMITTING,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.common_cancel))
            }
        },
    )
}
