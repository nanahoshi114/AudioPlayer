package com.nanahoshi.audioplayer.ui.bilibili

import com.nanahoshi.audioplayer.bilibili.BiliCollectionKind
import com.nanahoshi.audioplayer.R
import androidx.compose.ui.res.stringResource
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Deselect
import androidx.compose.material.icons.filled.LibraryAdd
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.nanahoshi.audioplayer.bilibili.BiliCollection
import com.nanahoshi.audioplayer.ui.components.AppFilterChip
import com.nanahoshi.audioplayer.ui.components.AppOutlinedButton
import com.nanahoshi.audioplayer.ui.components.AppPrimaryButton
import com.nanahoshi.audioplayer.ui.components.AppTextButton
import com.nanahoshi.audioplayer.ui.components.AppTonalButton
import com.nanahoshi.audioplayer.ui.components.AppTonalIconButton
import com.nanahoshi.audioplayer.ui.components.AppTopBar
import com.nanahoshi.audioplayer.ui.components.BiliCollectionHeroHeader
import com.nanahoshi.audioplayer.ui.components.ConfirmActionDialog
import com.nanahoshi.audioplayer.ui.components.CoverImage
import com.nanahoshi.audioplayer.ui.components.DropdownFilterButton
import com.nanahoshi.audioplayer.ui.components.EmptyState
import com.nanahoshi.audioplayer.ui.components.ErrorState
import com.nanahoshi.audioplayer.ui.components.ImmersiveTopBar
import com.nanahoshi.audioplayer.ui.components.ImmersiveWorkScaffold
import com.nanahoshi.audioplayer.ui.components.LoadingState
import com.nanahoshi.audioplayer.ui.components.ModalSheetHeader
import com.nanahoshi.audioplayer.ui.components.ResetOnNewSearch
import com.nanahoshi.audioplayer.ui.components.RoundedProgress
import com.nanahoshi.audioplayer.ui.components.SectionHeader
import com.nanahoshi.audioplayer.ui.components.SelectableLeading
import com.nanahoshi.audioplayer.ui.components.SelectionAction
import com.nanahoshi.audioplayer.ui.components.SelectionTopBar
import com.nanahoshi.audioplayer.ui.components.formatDuration
import com.nanahoshi.audioplayer.ui.theme.enterSpec

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun BiliCollectionScreen(
    initial: BiliCollection? = null,
    playlistId: Long? = null,
    onBack: () -> Unit,
    model: BiliCollectionViewModel = viewModel(key = "collection:${playlistId ?: initial?.key}"),
) {
    LaunchedEffect(playlistId, initial?.key) { model.open(initial, playlistId) }
    LaunchedEffect(model.removed) { if (model.removed) onBack() }
    val back = {
        when {
            model.committing -> Unit
            model.preparing -> model.cancelPreparation()
            model.loading -> { model.stopRefresh(); onBack() }
            model.busy -> Unit
            model.selected.isNotEmpty() -> model.clearSelection()
            else -> onBack()
        }
    }
    BackHandler(onBack = back)
    var menu by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    val state = rememberLazyListState()
    // 列表项以 bvid 为 key，切换排序后 Compose 会锚定原首项跟着滚走，这里随排序版本号回到顶部。
    ResetOnNewSearch(state, model.sortRevision)
    val pageState = rememberScrollState()
    val collection = model.collection
    val selecting = model.selected.isNotEmpty()
    val error = model.error
    if (collection == null) {
        Column(Modifier.fillMaxSize()) {
            AppTopBar(stringResource(R.string.bilibili_collection_fallback), onBack = back)
            if (error != null) ErrorState(error, onRetry = { model.open(initial, playlistId) })
            else LoadingState()
        }
    } else {
        ImmersiveWorkScaffold(
            listState = state,
            pageState = pageState,
            loading = false,
            selectionBar = if (selecting) {
                {
                    val allSelected = model.videos.isNotEmpty() && model.videos.all { it.bvid in model.selected }
                    SelectionTopBar(
                        count = model.selected.size,
                        onClose = model::clearSelection,
                        actions = listOf(
                            SelectionAction(
                                stringResource(if (allSelected) R.string.bilibili_deselect_all else R.string.bilibili_select_all_loaded),
                                if (allSelected) Icons.Default.Deselect else Icons.Default.SelectAll,
                                model::selectAll,
                                enabled = !model.busy,
                            ),
                            SelectionAction(
                                stringResource(R.string.bilibili_play_selected),
                                Icons.Default.PlayArrow,
                                onClick = { model.prepareSelection(CollectionAction.PLAY) },
                                enabled = !model.busy,
                            ),
                            SelectionAction(
                                stringResource(R.string.bilibili_add_queue),
                                Icons.AutoMirrored.Filled.PlaylistAdd,
                                onClick = { model.prepareSelection(CollectionAction.APPEND) },
                                enabled = !model.busy,
                            ),
                            SelectionAction(
                                stringResource(R.string.common_add_to_library),
                                Icons.Default.LibraryAdd,
                                onClick = { model.prepareSelection(CollectionAction.SAVE) },
                                enabled = !model.busy,
                            ),
                            SelectionAction(
                                stringResource(R.string.bilibili_copy_playlist),
                                Icons.AutoMirrored.Filled.QueueMusic,
                                onClick = { model.prepareSelection(CollectionAction.COPY) },
                                enabled = !model.busy,
                            ),
                        ),
                    )
                }
            } else {
                null
            },
            topBar = { containerAlpha ->
                ImmersiveTopBar(
                    title = collection.title,
                    containerAlpha = containerAlpha,
                    fadeTitleWithContainer = true,
                    onBack = back,
                    actions = {
                        Box {
                            IconButton(onClick = { menu = true }, enabled = !model.busy) {
                                Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.bilibili_collection_actions))
                            }
                            DropdownMenu(menu && !model.busy, { menu = false }) {
                                CollectionMenuItems(
                                    saved = model.savedId != null,
                                    onAction = { action ->
                                        menu = false
                                        model.prepare(action)
                                    },
                                    onUnbookmark = {
                                        menu = false
                                        removing = true
                                    },
                                )
                            }
                        }
                    },
                )
            },
            header = { topBarInset, heroMeasureModifier ->
                BiliCollectionHeroHeader(
                    title = collection.title,
                    kindLabel = stringResource(collection.kind.labelRes),
                    mid = collection.mid,
                    countText = stringResource(
                        if (model.complete) R.string.bilibili_video_count else R.string.bilibili_video_count_incomplete,
                        model.videos.size,
                    ),
                    coverUrl = collection.coverUrl,
                    description = collection.description,
                    topBarInset = topBarInset,
                    modifier = heroMeasureModifier,
                )
                val saved = model.savedId != null
                FlowRow(
                    Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    AppFilterChip(
                        selected = saved,
                        onClick = { if (saved) removing = true else model.bookmark() },
                        enabled = !model.busy,
                        leadingIcon = { Icon(if (saved) Icons.Default.Bookmark else Icons.Outlined.BookmarkBorder, null) },
                        label = stringResource(if (saved) R.string.bilibili_bookmarked else R.string.bilibili_bookmark),
                    )
                    AppOutlinedButton(
                        stringResource(R.string.bilibili_refresh_catalogue),
                        onClick = model::refresh,
                        enabled = !model.busy && !model.loading,
                        compact = true,
                        leadingIcon = Icons.Default.Refresh,
                    )
                }
                CollectionPlaybackActions(selecting, !model.busy, onAction = { model.prepare(it) })
                if (model.running) {
                    RoundedProgress(progress = null)
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(model.progress, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        if (!model.committing && (model.preparing || model.loading)) {
                            AppOutlinedButton(
                                stringResource(R.string.common_stop),
                                onClick = { if (model.preparing) model.cancelPreparation() else model.stopRefresh() },
                                compact = true,
                            )
                        }
                    }
                }
                if (error != null && model.videos.isNotEmpty()) {
                    Surface(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                        shape = MaterialTheme.shapes.large,
                        color = MaterialTheme.colorScheme.errorContainer,
                    ) {
                        FlowRow(
                            Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            itemVerticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(error, style = MaterialTheme.typography.bodySmall)
                            AppOutlinedButton(
                                stringResource(R.string.bilibili_retry_read),
                                onClick = model::refresh,
                                enabled = !model.busy && !model.loading,
                                compact = true,
                            )
                        }
                    }
                }
                if (model.refreshIncomplete) Text(
                    stringResource(R.string.bilibili_catalogue_refresh_incomplete, model.refreshIncompleteCount),
                    Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (model.complete && model.videos.isEmpty()) Text(
                    stringResource(
                        when (collection.kind) {
                            BiliCollectionKind.SEASON -> R.string.bilibili_collection_empty_season
                            BiliCollectionKind.SERIES -> R.string.bilibili_collection_empty_series
                        },
                    ),
                    Modifier.padding(16.dp),
                )
            },
            controls = {
                SectionHeader(stringResource(R.string.bilibili_videos))
                FlowRow(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    CollectionSortSelector(
                        sort = model.sort,
                        onSort = { next ->
                            if (model.updateSort(next)) state.requestScrollToItem(0)
                        },
                        enabled = !model.busy,
                    )
                    if (!selecting && model.videos.isNotEmpty()) AppOutlinedButton(
                        stringResource(R.string.bilibili_select_all_loaded),
                        onClick = model::selectAll,
                        enabled = !model.busy,
                        compact = true,
                    )
                }
            },
        ) {
            if (model.videos.isEmpty() && error != null) {
                item("error") { ErrorState(error, onRetry = model::refresh) }
            } else {
                items(model.videos, key = { it.bvid }) { video ->
                    val selected = video.bvid in model.selected
                    val containerColor by animateColorAsState(
                        targetValue = if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
                        animationSpec = enterSpec(),
                        label = "biliCollectionSelection",
                    )
                    ListItem(
                        headlineContent = { Text(video.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                        supportingContent = {
                            Text("${formatDuration(video.durationMs)} · ${video.bvid}", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        },
                        leadingContent = {
                            SelectableLeading(
                                selecting = selecting,
                                selected = selected,
                                onToggle = { model.toggle(video.bvid) },
                                enabled = !model.busy,
                                label = "biliCollectionLead",
                            ) {
                                CoverImage(video.coverUrl, shape = MaterialTheme.shapes.small)
                            }
                        },
                        trailingContent = if (selecting) null else {
                            {
                                AppTonalIconButton(
                                    onClick = { model.prepare(CollectionAction.SAVE, listOf(video)) },
                                    icon = Icons.Default.LibraryAdd,
                                    contentDescription = stringResource(R.string.a11y_add_to_library),
                                    enabled = !model.busy,
                                )
                            }
                        },
                        colors = ListItemDefaults.colors(containerColor = containerColor),
                        modifier = Modifier.combinedClickable(
                            enabled = !model.busy,
                            onClick = { if (selecting) model.toggle(video.bvid) else model.prepare(CollectionAction.SINGLE, listOf(video)) },
                            onLongClick = { model.toggle(video.bvid) },
                        ),
                    )
                }
            }
        }
    }
    model.pending?.let { prepared ->
        CollectionFailureDialog(prepared, model::continuePending, model::retryPending, model::cancelPreparation)
    }
    model.incompleteCopy?.let { range ->
        val count = if (range.total > 0) "${range.count}/${range.total}" else range.count.toString()
        AlertDialog(
            onDismissRequest = model::cancelPreparation,
            title = { Text(stringResource(R.string.bilibili_copy_incomplete_title)) },
            text = { Text(stringResource(R.string.bilibili_copy_incomplete_message, count)) },
            confirmButton = {
                if (range.count > 0) {
                    AppTonalButton(stringResource(R.string.common_continue), onClick = model::continueIncompleteCopy)
                }
            },
            dismissButton = {
                AppTextButton(stringResource(R.string.common_cancel), onClick = model::cancelPreparation)
            },
        )
    }
    if (model.singleParts.isNotEmpty()) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = model::dismissParts,
            sheetState = sheetState,
        ) {
            ModalSheetHeader(
                title = stringResource(R.string.bilibili_select_parts),
                onDismiss = model::dismissParts,
            )
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 480.dp)
                    .navigationBarsPadding(),
                contentPadding = PaddingValues(bottom = 16.dp),
            ) {
                items(model.singleParts, key = { it.cid }) { part ->
                    ListItem(
                        headlineContent = { Text("P${part.page} · ${part.title}") },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .clickable { model.playPart(part) },
                    )
                }
            }
        }
    }
    model.copyName?.let { initialName ->
        var name by rememberSaveable(initialName) { mutableStateOf(initialName) }
        AlertDialog(onDismissRequest = model::dismissCopy, title = { Text(stringResource(R.string.bilibili_copy_playlist)) },
            text = {
                Column {
                    OutlinedTextField(name, { name = it }, singleLine = true, label = { Text(stringResource(R.string.bilibili_playlist_name)) })
                    Text(stringResource(R.string.bilibili_copy_help), style = MaterialTheme.typography.bodySmall)
                    model.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                AppPrimaryButton(
                    text = stringResource(R.string.bilibili_next_choose),
                    onClick = { model.confirmCopyName(name) },
                    enabled = name.isNotBlank(),
                )
            },
            dismissButton = { AppTextButton(stringResource(R.string.common_cancel), onClick = model::dismissCopy) },
        )
    }
    if (removing) {
        ConfirmActionDialog(
            title = stringResource(R.string.bilibili_remove_playlist),
            message = stringResource(R.string.bilibili_remove_playlist_message),
            confirmLabel = stringResource(R.string.bilibili_remove),
            dismissLabel = stringResource(R.string.common_keep),
            onConfirm = { removing = false; model.unbookmark() },
            onDismiss = { removing = false },
        )
    }
}

/** 路由参数解码失败时的兜底页：保留顶栏与返回，不再白屏。 */
@Composable
internal fun BiliCollectionRouteError(onBack: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        AppTopBar(stringResource(R.string.bilibili_collection_title), onBack = onBack)
        EmptyState(
            title = stringResource(R.string.bilibili_collection_open_failed_title),
            message = stringResource(R.string.bilibili_collection_open_failed_message),
            icon = Icons.Outlined.ErrorOutline,
            actionLabel = stringResource(R.string.common_back),
            onAction = onBack,
        )
    }
}

@Composable
internal fun CollectionFailureDialog(
    prepared: CollectionPreparation,
    onContinue: () -> Unit,
    onRetry: () -> Unit,
    onCancel: () -> Unit,
) {
    val hasRemaining = prepared.details.isNotEmpty()
    AlertDialog(
        onDismissRequest = onCancel,
        title = {
            Text(stringResource(if (hasRemaining) R.string.bilibili_video_partial_read_failed else R.string.bilibili_video_read_failed))
        },
        text = { LazyColumn { items(prepared.failed) { Text(it, Modifier.padding(vertical = 4.dp)) } } },
        confirmButton = {
            if (hasRemaining) {
                AppPrimaryButton(stringResource(R.string.bilibili_continue_remaining, prepared.details.size), onClick = onContinue)
            } else {
                AppPrimaryButton(stringResource(R.string.common_retry), onClick = onRetry)
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (hasRemaining) AppOutlinedButton(stringResource(R.string.common_retry), onClick = onRetry)
                AppTextButton(stringResource(R.string.common_cancel), onClick = onCancel)
            }
        },
    )
}

@Composable
internal fun CollectionPlaybackActions(selecting: Boolean, enabled: Boolean, onAction: (CollectionAction) -> Unit) {
    if (selecting) return
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        AppPrimaryButton(
            stringResource(R.string.bilibili_play_all_sorted),
            onClick = { onAction(CollectionAction.PLAY) },
            enabled = enabled,
            modifier = Modifier.weight(1f),
        )
        AppTonalButton(
            stringResource(R.string.bilibili_add_queue),
            onClick = { onAction(CollectionAction.APPEND) },
            enabled = enabled,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
internal fun CollectionSortSelector(sort: CollectionSort, onSort: (CollectionSort) -> Unit, enabled: Boolean = true) {
    DropdownFilterButton(
        options = CollectionSort.entries,
        selected = sort,
        buttonLabel = stringResource(R.string.bilibili_sort_label, stringResource(sort.labelRes)),
        optionLabel = { stringResource(it.labelRes) },
        onSelect = onSort,
        enabled = enabled,
    )
}

@Composable
internal fun CollectionMenuItems(saved: Boolean, onAction: (CollectionAction) -> Unit, onUnbookmark: () -> Unit) {
    for ((label, action) in listOf(stringResource(R.string.bilibili_add_to_library) to CollectionAction.SAVE,
        stringResource(R.string.bilibili_copy_playlist) to CollectionAction.COPY)) {
        DropdownMenuItem(text = { Text(label) }, onClick = { onAction(action) })
    }
    if (saved) DropdownMenuItem(text = { Text(stringResource(R.string.bilibili_remove_playlist)) }, onClick = onUnbookmark)
}
