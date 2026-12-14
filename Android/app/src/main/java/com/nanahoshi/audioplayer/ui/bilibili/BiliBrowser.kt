package com.nanahoshi.audioplayer.ui.bilibili

import com.nanahoshi.audioplayer.text.resolveNoUrl
import androidx.compose.ui.platform.LocalContext
import com.nanahoshi.audioplayer.R
import androidx.compose.ui.res.stringResource
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Deselect
import androidx.compose.material.icons.filled.LibraryAdd
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.nanahoshi.audioplayer.bilibili.*
import com.nanahoshi.audioplayer.ui.CollapsingTop
import com.nanahoshi.audioplayer.ui.asmr.PendingOnlineSearch
import com.nanahoshi.audioplayer.ui.asmr.SearchHandoffQuery
import com.nanahoshi.audioplayer.ui.canCollapseHeader
import com.nanahoshi.audioplayer.ui.components.AppFilterChip
import com.nanahoshi.audioplayer.ui.components.AppOutlinedButton
import com.nanahoshi.audioplayer.ui.components.AppOutlinedIconButton
import com.nanahoshi.audioplayer.ui.components.AppPrimaryButton
import com.nanahoshi.audioplayer.ui.components.AppTextButton
import com.nanahoshi.audioplayer.ui.components.AppTonalIconButton
import com.nanahoshi.audioplayer.ui.components.CoverImage
import com.nanahoshi.audioplayer.ui.components.DropdownFilterButton
import com.nanahoshi.audioplayer.ui.components.EmptyState
import com.nanahoshi.audioplayer.ui.components.ErrorState
import com.nanahoshi.audioplayer.ui.components.LabelBadge
import com.nanahoshi.audioplayer.ui.components.LoadMoreOnScrollEnd
import com.nanahoshi.audioplayer.ui.components.ResetOnNewSearch
import com.nanahoshi.audioplayer.ui.components.RoundedProgress
import com.nanahoshi.audioplayer.ui.components.SearchField
import com.nanahoshi.audioplayer.ui.components.SelectableLeading
import com.nanahoshi.audioplayer.ui.components.SelectionAction
import com.nanahoshi.audioplayer.ui.components.SelectionTopBar
import com.nanahoshi.audioplayer.ui.components.TopBarOverride
import com.nanahoshi.audioplayer.ui.components.formatDuration
import com.nanahoshi.audioplayer.ui.theme.enterSpec

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun BiliBrowser(
    topBarOwnerKey: String,
    onOpenCollection: (BiliCollection) -> Unit = {},
    pendingUploaderSearch: PendingOnlineSearch.BiliUploader? = null,
    onConsumeSearch: (Long) -> Unit = {},
    handoffQuery: SearchHandoffQuery? = null,
    onConsumeHandoff: (Long) -> Unit = {},
    viewModel: BiliBrowserViewModel = viewModel(),
    onExplicitSearch: (String) -> Unit = {},
    searchHistory: List<com.nanahoshi.audioplayer.data.db.SearchHistoryEntity> = emptyList(),
    onClearSearchHistory: () -> Unit = {},
) {
    LaunchedEffect(pendingUploaderSearch?.id) {
        pendingUploaderSearch?.let { request ->
            viewModel.searchUploader(request.name)
            onConsumeSearch(request.id)
        }
    }
    LaunchedEffect(handoffQuery?.token) {
        handoffQuery?.let { request ->
            viewModel.closeUploader()
            viewModel.switchMode(BiliSearchMode.VIDEO)
            viewModel.updateQuery(request.query)
            viewModel.search()
            onConsumeHandoff(request.token)
        }
    }
    val videoStats by viewModel.videoStats.collectAsStateWithLifecycle()
    val videoState = rememberLazyListState()
    val userState = rememberLazyListState()
    val collectionState = key(viewModel.uploader?.mid) { rememberLazyListState() }
    ResetOnNewSearch(collectionState, viewModel.collections.revision)
    val uploadState = key(viewModel.uploader?.mid) { rememberLazyListState() }
    val uploader = viewModel.uploader
    val users = uploader == null && viewModel.mode == BiliSearchMode.UPLOADER
    val videoPage = viewModel.shownVideos
    val items = videoPage.items
    val selecting = viewModel.selected.isNotEmpty()
    val loading = if (users) viewModel.uploaders.loading else videoPage.loading
    val error = if (users) viewModel.uploaders.error else videoPage.error
    val hasMore = if (users) viewModel.uploaders.hasMore else videoPage.hasMore
    val paused = if (users) viewModel.uploaders.paused else videoPage.paused
    val count = if (users) viewModel.uploaders.items.size else items.size
    val searched = if (users) viewModel.uploaders.searched else videoPage.searched
    val showingCatalogue = uploader != null && viewModel.showingCollections
    val activeListState = when {
        showingCatalogue -> collectionState
        uploader != null -> uploadState
        users -> userState
        else -> videoState
    }
    val activeIsEmpty = if (showingCatalogue) viewModel.collections.items.isEmpty() else count == 0
    val activeResetKey = when {
        uploader != null && viewModel.showingCollections -> "collection:${uploader.mid}:${viewModel.collections.revision}"
        uploader != null -> "upload:${uploader.mid}:${viewModel.uploads.revision}"
        users -> "user:${viewModel.uploaders.revision}"
        else -> "video:${viewModel.videos.revision}"
    }
    val more = { if (users) viewModel.uploaders.loadMore() else videoPage.loadMore() }
    ResetOnNewSearch(videoState, viewModel.videos.revision)
    ResetOnNewSearch(userState, viewModel.uploaders.revision)
    ResetOnNewSearch(uploadState, viewModel.uploads.revision)
    if (!showingCatalogue) {
        LoadMoreOnScrollEnd(
            state = activeListState,
            itemCount = count,
            canLoadMore = hasMore && !paused,
            loading = loading,
            hasError = error != null,
            onLoadMore = more,
        )
    }
    BackHandler(selecting || uploader != null || viewModel.resolving || viewModel.choice != null) {
        when {
            viewModel.resolving || viewModel.choice != null -> viewModel.cancelParts()
            viewModel.selected.isNotEmpty() -> viewModel.clearSelection()
            else -> viewModel.closeUploader()
        }
    }
    if (selecting) {
        TopBarOverride(topBarOwnerKey) {
            val allSelected = items.isNotEmpty() && items.all { it.bvid in viewModel.selected }
            SelectionTopBar(
                count = viewModel.selected.size,
                onClose = viewModel::clearSelection,
                actions = listOf(
                    SelectionAction(
                        stringResource(if (allSelected) R.string.bilibili_deselect_all else R.string.bilibili_select_all_loaded),
                        if (allSelected) Icons.Default.Deselect else Icons.Default.SelectAll,
                        viewModel::selectAll,
                    ),
                    SelectionAction(
                        stringResource(R.string.common_add_to_library),
                        Icons.Default.LibraryAdd,
                        onClick = { viewModel.prepare(BiliAction.SAVE, items.filter { it.bvid in viewModel.selected }) },
                        enabled = !viewModel.resolving && !viewModel.working,
                    ),
                ),
            )
        }
    }
    CollapsingTop(
        resetKey = activeResetKey,
        isEmpty = activeIsEmpty,
        canCollapse = activeListState::canCollapseHeader,
        header = {
            if (uploader == null) {
                Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AppFilterChip(
                        selected = !users,
                        onClick = { viewModel.switchMode(BiliSearchMode.VIDEO) },
                        label = stringResource(R.string.bilibili_mode_video),
                    )
                    AppFilterChip(
                        selected = users,
                        onClick = { viewModel.switchMode(BiliSearchMode.UPLOADER) },
                        label = stringResource(R.string.bilibili_mode_uploader),
                    )
                }
                SearchField(
                    value = viewModel.query,
                    onValueChange = viewModel::updateQuery,
                    placeholder = stringResource(if (users) R.string.bilibili_search_user_hint else R.string.bilibili_search_video_hint),
                    onSearch = { onExplicitSearch(viewModel.query); viewModel.search() },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    showSubmitButton = true,
                    submitEnabled = !viewModel.working && !loading,
                )
                if (!users) BiliSearchFilters(
                    order = viewModel.videoOrder,
                    duration = viewModel.videoDuration,
                    onOrder = viewModel::updateVideoOrder,
                    onDuration = viewModel::updateVideoDuration,
                    enabled = !viewModel.working,
                )
                if (searchHistory.isNotEmpty()) {
                    com.nanahoshi.audioplayer.ui.asmr.SearchHistoryBar(
                        entries = searchHistory,
                        onPick = { picked ->
                            viewModel.updateQuery(picked)
                            onExplicitSearch(picked)
                            viewModel.search()
                        },
                        onClear = onClearSearchHistory,
                    )
                }
            } else {
                Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AppFilterChip(
                        selected = !showingCatalogue,
                        onClick = { viewModel.showCollections(false) },
                        label = stringResource(R.string.bilibili_submissions),
                    )
                    AppFilterChip(
                        selected = showingCatalogue,
                        onClick = { viewModel.showCollections(true) },
                        label = stringResource(R.string.bilibili_collections),
                    )
                }
            }
        },
        pinned = {
            if (uploader != null && !selecting) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = viewModel::closeUploader) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.bilibili_back_results))
                    }
                    Column(Modifier.weight(1f)) {
                        Text(uploader.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(R.string.bilibili_uid_label, uploader.mid), style = MaterialTheme.typography.bodySmall)
                    }
                    AppOutlinedIconButton(
                        onClick = viewModel::refreshUploader,
                        icon = Icons.Default.Refresh,
                        contentDescription = stringResource(R.string.a11y_refresh),
                    )
                }
            }
            if (!showingCatalogue) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        if (loading) stringResource(R.string.bilibili_loading)
                        else stringResource(if (users) R.string.bilibili_count_uploaders else R.string.bilibili_count_videos, count),
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (loading) AppOutlinedButton(stringResource(R.string.common_stop), onClick = viewModel::cancelSearch, compact = true)
                    if (!selecting && !users && items.isNotEmpty()) AppOutlinedButton(
                        stringResource(R.string.bilibili_select_all_loaded),
                        onClick = viewModel::selectAll,
                        compact = true,
                    )
                }
                if (viewModel.resolving) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(stringResource(R.string.bilibili_reading_parts), Modifier.weight(1f))
                        AppOutlinedButton(stringResource(R.string.common_stop), onClick = viewModel::cancelParts, compact = true)
                    }
                }
                if (loading || viewModel.resolving || viewModel.working) RoundedProgress(progress = null)
            }
        },
    ) { topInset ->
        when {
            showingCatalogue -> CollectionCatalogue(viewModel, onOpenCollection, collectionState, topInset.fillMaxSize())
            count == 0 && !loading && error == null -> EmptyState(
                title = stringResource(
                    when {
                        uploader != null -> R.string.bilibili_empty_video_title
                        searched && users -> R.string.bilibili_empty_uploader_title
                        searched -> R.string.bilibili_empty_video_title
                        else -> R.string.bilibili_empty_search_title
                    },
                ),
                message = stringResource(
                    when {
                        uploader != null -> R.string.bilibili_empty_uploader_message
                        users -> R.string.bilibili_empty_user_hint
                        else -> R.string.bilibili_empty_video_hint
                    },
                ),
                modifier = topInset.fillMaxSize(),
            )
            else -> LazyColumn(
                state = activeListState,
                modifier = topInset.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 24.dp),
            ) {
                if (users) {
                    items(viewModel.uploaders.items, key = { it.mid }) { user ->
                        ListItem(
                            headlineContent = { Text(user.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                            supportingContent = {
                                Column {
                                    Text(
                                        stringResource(R.string.bilibili_user_summary, user.mid, user.fans ?: "—", user.videos ?: "—"),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                    if (user.signature.isNotBlank()) Text(user.signature, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                            },
                            leadingContent = { CoverImage(user.avatar, shape = MaterialTheme.shapes.small) },
                            modifier = Modifier.clickable { viewModel.openUploader(user) },
                        )
                    }
                } else {
                    items(items, key = { it.bvid }) { video ->
                        val stats = videoStats[video.bvid]
                        val savedCount = stats?.savedCount ?: 0
                        val downloaded = stats?.downloadedCount ?: 0
                        val active = stats?.activeCount ?: 0
                        val selected = video.bvid in viewModel.selected
                        val busy = viewModel.resolving || viewModel.working
                        val colors = MaterialTheme.colorScheme
                        val containerColor by animateColorAsState(
                            targetValue = if (selected) colors.secondaryContainer else Color.Transparent,
                            animationSpec = enterSpec(),
                            label = "biliVideoSelection",
                        )
                        ListItem(
                            headlineContent = { Text(video.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                            supportingContent = {
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    val metadata = listOfNotNull(
                                        video.author.takeIf { it.isNotBlank() },
                                        formatDuration(video.durationMs).takeIf { video.durationMs > 0 },
                                    ).joinToString(" · ")
                                    if (metadata.isNotEmpty()) Text(metadata, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    if (savedCount > 0) LabelBadge(stringResource(R.string.bilibili_saved_parts, savedCount), colors.onSurfaceVariant)
                                    if (downloaded > 0) LabelBadge(stringResource(R.string.bilibili_downloaded_parts, downloaded), colors.tertiary)
                                    if (active > 0) LabelBadge(stringResource(R.string.bilibili_active_parts, active), colors.primary)
                                    if (savedCount == 0 && downloaded == 0 && active == 0) {
                                        LabelBadge(stringResource(R.string.bilibili_bvid_label, video.bvid), colors.onSurfaceVariant)
                                    }
                                }
                            },
                            leadingContent = {
                                SelectableLeading(
                                    selecting = selecting,
                                    selected = selected,
                                    onToggle = { viewModel.toggle(video.bvid) },
                                    label = "biliVideoLead",
                                ) {
                                    CoverImage(video.coverUrl, shape = MaterialTheme.shapes.small)
                                }
                            },
                            trailingContent = if (selecting) null else {
                                {
                                    AppTonalIconButton(
                                        onClick = { viewModel.prepare(BiliAction.SAVE, listOf(video)) },
                                        icon = Icons.Default.LibraryAdd,
                                        contentDescription = stringResource(R.string.a11y_add_to_library),
                                        enabled = !busy,
                                    )
                                }
                            },
                            colors = ListItemDefaults.colors(containerColor = containerColor),
                            modifier = Modifier.combinedClickable(
                                onClick = {
                                    if (selecting) viewModel.toggle(video.bvid)
                                    else if (!busy) viewModel.prepare(BiliAction.PLAY, listOf(video))
                                },
                                onLongClick = { viewModel.toggle(video.bvid) },
                            ),
                        )
                    }
                }
                if (error != null) item(key = "error") {
                    ErrorState(
                        message = LocalContext.current.resolveNoUrl(error, R.string.bilibili_error_page_network),
                        onRetry = more,
                    )
                } else if (hasMore && !loading) item(key = "more") {
                    AppOutlinedButton(
                        text = stringResource(R.string.bilibili_load_more),
                        onClick = more,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
            }
        }
    }
    viewModel.choice?.let { choice ->
        val allParts = choice.groups.sumOf { it.parts.size }
        val play = choice.action == BiliAction.PLAY
        AlertDialog(
            onDismissRequest = viewModel::cancelParts,
            title = { Text(stringResource(R.string.bilibili_select_parts_action, stringResource(choice.action.labelRes))) },
            text = {
                Column {
                    if (!play) AppOutlinedButton(
                        text = stringResource(if (choice.selected.size == allParts) R.string.bilibili_deselect_all else R.string.bilibili_select_all),
                        onClick = viewModel::selectAllParts,
                        compact = true,
                    )
                    LazyColumn(Modifier.heightIn(max = 420.dp).then(if (play) Modifier.selectableGroup() else Modifier)) {
                        for (group in choice.groups) {
                            item(key = group.video.bvid) {
                                Text(group.video.title, Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.titleSmall)
                            }
                            items(group.parts, key = { "${it.bvid}:${it.cid}" }) { part ->
                                val checked = (part.bvid to part.cid) in choice.selected
                                val choiceModifier = if (play) {
                                    Modifier.selectable(checked, role = Role.RadioButton, onClick = { viewModel.togglePart(part) })
                                } else {
                                    Modifier.toggleable(checked, role = Role.Checkbox, onValueChange = { viewModel.togglePart(part) })
                                }
                                Row(
                                    Modifier.fillMaxWidth().heightIn(min = 48.dp).then(choiceModifier),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (play) RadioButton(selected = checked, onClick = null)
                                    else Checkbox(checked = checked, onCheckedChange = null)
                                    Column(Modifier.weight(1f)) {
                                        Text("P${part.page} · ${part.title}", maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        Text(formatDuration(part.durationMs), style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }
                        }
                        if (choice.failed.isNotEmpty()) item(key = "failures-heading") {
                            Text(stringResource(R.string.bilibili_failures_heading), color = MaterialTheme.colorScheme.error)
                        }
                        items(choice.failed) { Text(it, Modifier.padding(vertical = 4.dp), style = MaterialTheme.typography.bodySmall) }
                    }
                }
            },
            confirmButton = {
                AppPrimaryButton(
                    text = stringResource(choice.action.labelRes),
                    onClick = viewModel::confirmParts,
                    enabled = choice.selected.isNotEmpty(),
                )
            },
            dismissButton = { AppTextButton(stringResource(R.string.common_cancel), onClick = viewModel::cancelParts) },
        )
    }
}

@Composable
internal fun BiliSearchFilters(
    order: BiliVideoOrder,
    duration: BiliVideoDuration,
    onOrder: (BiliVideoOrder) -> Unit,
    onDuration: (BiliVideoDuration) -> Unit,
    enabled: Boolean = true,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        DropdownFilterButton(
            options = BiliVideoOrder.entries,
            selected = order,
            optionLabel = { stringResource(it.labelRes) },
            onSelect = onOrder,
            active = order != BiliVideoOrder.TOTAL_RANK,
            modifier = Modifier.weight(1f),
            enabled = enabled,
        )
        DropdownFilterButton(
            options = BiliVideoDuration.entries,
            selected = duration,
            optionLabel = { stringResource(it.labelRes) },
            onSelect = onDuration,
            active = duration != BiliVideoDuration.ALL,
            modifier = Modifier.weight(1f),
            enabled = enabled,
        )
    }
}
