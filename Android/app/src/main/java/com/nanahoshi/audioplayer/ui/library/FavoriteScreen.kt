package com.nanahoshi.audioplayer.ui.library

import com.nanahoshi.audioplayer.R
import com.nanahoshi.audioplayer.text.TextRef
import com.nanahoshi.audioplayer.text.resolveUserError
import androidx.compose.ui.res.stringResource
import android.app.Application
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Deselect
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import com.nanahoshi.audioplayer.ui.components.AppOutlinedButton
import com.nanahoshi.audioplayer.ui.components.AppPrimaryButton
import com.nanahoshi.audioplayer.ui.components.AppTopBar
import com.nanahoshi.audioplayer.ui.components.CoverImage
import com.nanahoshi.audioplayer.ui.components.EmptyState
import com.nanahoshi.audioplayer.ui.components.ErrorState
import com.nanahoshi.audioplayer.ui.components.LabelBadge
import com.nanahoshi.audioplayer.ui.components.LoadMoreOnScrollEnd
import com.nanahoshi.audioplayer.ui.components.LoadingState
import com.nanahoshi.audioplayer.ui.components.SelectionState
import com.nanahoshi.audioplayer.ui.components.formatDuration
import com.nanahoshi.audioplayer.ui.theme.LocalReduceMotion
import com.nanahoshi.audioplayer.ui.theme.Motion
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.nanahoshi.audioplayer.bilibili.BiliPart
import com.nanahoshi.audioplayer.bilibili.BiliVideoDetails
import com.nanahoshi.audioplayer.bilibili.FavFolder
import com.nanahoshi.audioplayer.bilibili.FavVideo
import com.nanahoshi.audioplayer.data.LocalAudio
import com.nanahoshi.audioplayer.data.TrackSource
import com.nanahoshi.audioplayer.data.db.DownloadStatus
import com.nanahoshi.audioplayer.graph
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

internal data class FavoriteVideoStats(
    val savedCount: Int,
    val downloadedCount: Int,
    val activeCount: Int,
    val totalParts: Int? = null,
) {
    val importedParts get() = savedCount
    val unknownTotal get() = totalParts == null || totalParts <= 0 || totalParts < importedParts
    val fullyImported get() = !unknownTotal && importedParts == totalParts
}

class FavoriteViewModel(app: Application) : AndroidViewModel(app) {
    private val graph = app.graph()
    val folders = MutableStateFlow<List<FavFolder>>(emptyList())
    val opened = MutableStateFlow<FavFolder?>(null)
    val videos = MutableStateFlow<List<FavVideo>>(emptyList())
    private val selection = SelectionState<String>()
    val selected = selection.flow
    val loading = MutableStateFlow(false)
    val importing = MutableStateFlow(false)
    val hasMore = MutableStateFlow(false)
    val error = MutableStateFlow<String?>(null)
    private val knownPartCounts = MutableStateFlow<Map<String, Int>>(emptyMap())
    internal val videoStats: StateFlow<Map<String, FavoriteVideoStats>> = combine(
        graph.db.tracks().observeAll(),
        graph.downloads.observe(),
        knownPartCounts,
        videos,
    ) { allTracks, allJobs, totals, visible ->
        val appContext = getApplication<Application>()
        val tracksByBvid = allTracks.filter { it.source == TrackSource.BILIBILI && !it.bvid.isNullOrBlank() }
            .groupBy { it.bvid!! }
        val jobsByBvid = allJobs.filter { it.source == TrackSource.BILIBILI.name && !it.workKey.isNullOrBlank() }
            .groupBy { it.workKey!! }
        val bvids = tracksByBvid.keys + jobsByBvid.keys + visible.map { it.bvid }
        bvids.associateWith { bvid ->
            val saved = tracksByBvid[bvid].orEmpty()
            val videoJobs = jobsByBvid[bvid].orEmpty()
            val active = videoJobs.count { it.status == DownloadStatus.QUEUED || it.status == DownloadStatus.RUNNING }
            val downloaded = (
                saved.filter { LocalAudio.hasStoredCopy(appContext, it.localUri) }.map { it.cid.toString() } +
                    videoJobs.filter { it.status == DownloadStatus.DONE && LocalAudio.hasStoredCopy(appContext, it.localPath) }
                        .mapNotNull { it.fileKey }
                ).toSet().size
            FavoriteVideoStats(
                savedCount = saved.mapNotNull { it.cid }.distinct().size,
                downloadedCount = downloaded,
                activeCount = active,
                totalParts = totals[bvid],
            )
        }
    }.flowOn(Dispatchers.IO).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())
    private var nextPage = 1
    private var paging = false
    private var pagingJob: Job? = null
    private var generation = 0L

    init { reloadFolders() }

    suspend fun trialParts(bvid: String): List<com.nanahoshi.audioplayer.bilibili.BiliPart> {
        val parts = graph.bilibili.videoDetails(bvid).parts
        knownPartCounts.value = knownPartCounts.value + (bvid to parts.size)
        return parts
    }

    fun playPartTrial(part: com.nanahoshi.audioplayer.bilibili.BiliPart) {
        val page = "https://www.bilibili.com/video/${part.bvid}"
        graph.player.playTrial(
            com.nanahoshi.audioplayer.dlsite.RemotePlayable(
                part.title, part.artist, part.coverUrl, page, TrackSource.BILIBILI, page,
                part.durationMs, part.bvid, part.cid.toString(),
            ),
            "bili:work:${part.bvid}",
        )
    }

    fun reloadFolders() {
        if (loading.value || opened.value != null) return
        loading.value = true
        error.value = null
        viewModelScope.launch {
            try {
                folders.value = graph.bilibili.favoriteFolders()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Log.w("Favorites", "folders ${failure.javaClass.simpleName}")
                error.value = getApplication<Application>().resolveUserError(failure, R.string.bilibili_favorites_read_failed)
            } finally {
                loading.value = false
            }
        }
    }

    fun open(folder: FavFolder) {
        stopPaging()
        opened.value = folder
        videos.value = emptyList()
        selection.clear()
        hasMore.value = true
        nextPage = 1
        loadMore()
    }

    fun closeFolder() {
        stopPaging()
        opened.value = null
        videos.value = emptyList()
        selection.clear()
        hasMore.value = false
        error.value = null
    }

    /** 换收藏夹时先作废旧分页，否则旧任务的 paging/loading 会盖住新文件夹的首次加载。 */
    private fun stopPaging() {
        generation++
        pagingJob?.cancel()
        pagingJob = null
        if (paging) loading.value = false
        paging = false
    }

    fun loadMore() {
        val folder = opened.value ?: return
        if (!hasMore.value || paging) return
        val page = nextPage
        val token = generation
        paging = true
        loading.value = true
        error.value = null
        pagingJob = viewModelScope.launch {
            try {
                val result = graph.bilibili.favoriteVideos(folder.id, page)
                if (token != generation) return@launch
                videos.value = (videos.value + result.videos).distinctBy { it.bvid }
                hasMore.value = result.hasMore
                nextPage = page + 1
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (token != generation) return@launch
                Log.w("Favorites", "videos ${failure.javaClass.simpleName}")
                error.value = getApplication<Application>().resolveUserError(failure, R.string.bilibili_favorites_read_failed)
            } finally {
                if (token == generation) {
                    paging = false
                    loading.value = false
                }
            }
        }
    }

    fun toggle(bvid: String) {
        selection.toggle(bvid)
    }

    fun toggleAll() {
        selection.toggleAll(videos.value.map { it.bvid })
    }

    fun importSelected() {
        if (importing.value) return
        val bvids = selected.value.toList()
        if (bvids.isEmpty()) {
            graph.show(R.string.bilibili_select_video)
            return
        }
        viewModelScope.launch {
            importing.value = true
            try {
                val details = mutableListOf<BiliVideoDetails>()
                val failed = mutableListOf<String>()
                val failedBvids = mutableSetOf<String>()
                for (bvid in bvids) {
                    try {
                        details += graph.bilibili.videoDetails(bvid)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        failedBvids += bvid
                        failed += getApplication<Application>().getString(R.string.bilibili_part_read_failed, bvid)
                    }
                }
                if (details.isNotEmpty()) {
                    knownPartCounts.value = knownPartCounts.value + details.associate { it.video.bvid to it.parts.size }
                }
                if (details.isEmpty()) {
                    graph.show(R.string.bilibili_no_importable_videos)
                    return@launch
                }
                val requests = graph.biliImportRequests.choose(details, failed) ?: return@launch
                val requestedBvids = requests.map { it.video.bvid }.toSet()
                details.filter { it.video.bvid !in requestedBvids }.forEach {
                    failedBvids += it.video.bvid
                }
                val succeededBvids = mutableSetOf<String>()
                for (request in requests) {
                    try {
                        graph.library.importBili(request)
                        succeededBvids += request.video.bvid
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        failedBvids += request.video.bvid
                    }
                }
                selection.removeAll(succeededBvids)
                val failureCount = failedBvids.size
                graph.show(
                    when {
                        succeededBvids.isEmpty() -> TextRef.Res(R.string.bilibili_add_failed)
                        failureCount == 0 -> TextRef.Res(R.string.online_added_to_library)
                        else -> TextRef.Res(R.string.bilibili_added_with_failures, listOf(failureCount))
                    },
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                graph.showError(failure, R.string.bilibili_add_failed)
            } finally {
                importing.value = false
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun FavoriteScreen(onBack: () -> Unit, viewModel: FavoriteViewModel = viewModel()) {
    val folders by viewModel.folders.collectAsStateWithLifecycle()
    val opened by viewModel.opened.collectAsStateWithLifecycle()
    val videos by viewModel.videos.collectAsStateWithLifecycle()
    val selected by viewModel.selected.collectAsStateWithLifecycle()
    val loading by viewModel.loading.collectAsStateWithLifecycle()
    val importing by viewModel.importing.collectAsStateWithLifecycle()
    val hasMore by viewModel.hasMore.collectAsStateWithLifecycle()
    val error by viewModel.error.collectAsStateWithLifecycle()
    val videoStats by viewModel.videoStats.collectAsStateWithLifecycle()
    val folder = opened
    val listState = key(folder?.id) { rememberLazyListState() }
    val loadError = error
    val coroutineScope = rememberCoroutineScope()
    var expandedBvids by remember(folder?.id) { mutableStateOf(emptySet<String>()) }
    var partsCache by remember(folder?.id) { mutableStateOf<Map<String, List<BiliPart>>>(emptyMap()) }
    var loadingParts by remember(folder?.id) { mutableStateOf(emptySet<String>()) }
    var failedParts by remember(folder?.id) { mutableStateOf(emptySet<String>()) }

    fun loadParts(bvid: String) {
        if (bvid in loadingParts) return
        loadingParts = loadingParts + bvid
        failedParts = failedParts - bvid
        coroutineScope.launch {
            try {
                val fetched = viewModel.trialParts(bvid)
                partsCache = partsCache + (bvid to fetched)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failedParts = failedParts + bvid
            } finally {
                loadingParts = loadingParts - bvid
            }
        }
    }

    BackHandler(enabled = folder != null) { viewModel.closeFolder() }

    LoadMoreOnScrollEnd(
        state = listState,
        itemCount = videos.size,
        canLoadMore = folder != null && hasMore,
        loading = loading,
        hasError = loadError != null,
        loadWhenEmpty = true,
        onLoadMore = viewModel::loadMore,
    )

    Column(Modifier.fillMaxSize()) {
        AppTopBar(
            title = folder?.title ?: stringResource(R.string.bilibili_favorites_title),
            onBack = { if (folder != null) viewModel.closeFolder() else onBack() },
            actions = {
                if (folder != null && videos.isNotEmpty()) {
                    val allSelected = selected.size == videos.size
                    IconButton(onClick = viewModel::toggleAll, enabled = !importing) {
                        Icon(
                            if (allSelected) Icons.Default.Deselect else Icons.Default.SelectAll,
                            contentDescription = stringResource(
                                if (allSelected) R.string.bilibili_deselect_all else R.string.bilibili_select_all_loaded,
                            ),
                        )
                    }
                }
            },
        )
        when {
            folder == null && loadError != null -> ErrorState(
                loadError,
                onRetry = viewModel::reloadFolders,
                modifier = Modifier.weight(1f),
            )
            folder == null && folders.isEmpty() && !loading -> EmptyState(
                title = stringResource(R.string.bilibili_favorites_empty_title),
                message = stringResource(R.string.bilibili_favorites_empty_message),
                actionLabel = stringResource(R.string.common_retry),
                onAction = viewModel::reloadFolders,
                modifier = Modifier.weight(1f),
            )
            folder == null -> LazyColumn(
                Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(bottom = 24.dp),
            ) {
                items(folders, key = { it.id }) { item ->
                    ListItem(
                        headlineContent = { Text(item.title) },
                        supportingContent = { Text(stringResource(R.string.bilibili_media_count, item.mediaCount)) },
                        modifier = Modifier.clickable { viewModel.open(item) },
                    )
                }
            }
            videos.isEmpty() && loadError != null -> ErrorState(
                loadError,
                onRetry = viewModel::loadMore,
                modifier = Modifier.weight(1f),
            )
            videos.isEmpty() && !loading && !hasMore -> EmptyState(
                title = stringResource(R.string.bilibili_favorite_detail_empty_title),
                message = stringResource(R.string.bilibili_favorite_detail_empty_message),
                modifier = Modifier.weight(1f),
            )
            else -> LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(bottom = 24.dp),
            ) {
                items(videos, key = { it.bvid }) { video ->
                    val stats = videoStats[video.bvid]
                    val checked = video.bvid in selected
                    val reduce = LocalReduceMotion.current
                    val containerColor by animateColorAsState(
                        targetValue = if (checked) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
                        animationSpec = if (reduce) snap() else tween(Motion.short),
                        label = "favoriteVideoSelected",
                    )
                    val visibleStats = stats?.takeIf { it.importedParts > 0 || it.downloadedCount > 0 || it.activeCount > 0 }
                    val isExpanded = video.bvid in expandedBvids
                    Column(Modifier.fillMaxWidth()) {
                        ListItem(
                            headlineContent = { Text(video.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                            supportingContent = if (video.author.isNotBlank() || visibleStats != null) {
                                {
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        if (video.author.isNotBlank()) {
                                            Text(video.author, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                        if (visibleStats != null) {
                                            val colors = MaterialTheme.colorScheme
                                            FlowRow(
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                            ) {
                                                if (visibleStats.importedParts > 0) {
                                                    if (!visibleStats.unknownTotal && visibleStats.totalParts != null) {
                                                        LabelBadge(
                                                            stringResource(
                                                                R.string.bilibili_favorites_saved_parts_known,
                                                                visibleStats.importedParts,
                                                                visibleStats.totalParts,
                                                            ),
                                                            colors.onSurfaceVariant,
                                                        )
                                                    } else {
                                                        LabelBadge(
                                                            stringResource(
                                                                R.string.bilibili_favorites_saved_parts_unknown,
                                                                visibleStats.importedParts,
                                                            ),
                                                            colors.onSurfaceVariant,
                                                        )
                                                        LabelBadge(
                                                            stringResource(R.string.bilibili_favorites_total_unknown),
                                                            colors.onSurfaceVariant,
                                                        )
                                                    }
                                                }
                                                if (visibleStats.downloadedCount > 0) {
                                                    LabelBadge(
                                                        stringResource(R.string.bilibili_downloaded_parts, visibleStats.downloadedCount),
                                                        colors.tertiary,
                                                    )
                                                }
                                                if (visibleStats.activeCount > 0) {
                                                    LabelBadge(
                                                        stringResource(R.string.bilibili_active_parts, visibleStats.activeCount),
                                                        colors.primary,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            } else {
                                null
                            },
                            leadingContent = { CoverImage(video.coverUrl) },
                            trailingContent = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    IconButton(
                                        onClick = {
                                            if (isExpanded) {
                                                expandedBvids = expandedBvids - video.bvid
                                            } else {
                                                expandedBvids = expandedBvids + video.bvid
                                                if (video.bvid !in partsCache) loadParts(video.bvid)
                                            }
                                        },
                                    ) {
                                        Icon(
                                            if (isExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                            contentDescription = stringResource(R.string.a11y_bilibili_expand_parts),
                                        )
                                    }
                                    Checkbox(checked = checked, onCheckedChange = null, enabled = !importing)
                                }
                            },
                            colors = ListItemDefaults.colors(containerColor = containerColor),
                            modifier = Modifier.toggleable(
                                value = checked,
                                enabled = !importing,
                                role = Role.Checkbox,
                                onValueChange = { viewModel.toggle(video.bvid) },
                            ),
                        )
                        if (isExpanded) {
                            Surface(
                                shape = MaterialTheme.shapes.medium,
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 24.dp, end = 16.dp, bottom = 8.dp),
                            ) {
                                Column(Modifier.fillMaxWidth()) {
                                    Text(
                                        text = stringResource(R.string.bilibili_favorites_trial_hint),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    )
                                    val cachedParts = partsCache[video.bvid]
                                    when {
                                        video.bvid in loadingParts -> Text(
                                            text = stringResource(R.string.bilibili_favorites_trial_loading),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                        )
                                        video.bvid in failedParts -> Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 12.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            Text(
                                                text = stringResource(R.string.bilibili_favorites_trial_failed),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.error,
                                                modifier = Modifier.weight(1f),
                                            )
                                            AppOutlinedButton(
                                                text = stringResource(R.string.common_retry),
                                                onClick = { loadParts(video.bvid) },
                                                compact = true,
                                            )
                                        }
                                        cachedParts.isNullOrEmpty() -> Text(
                                            text = stringResource(R.string.bilibili_no_parts),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                        )
                                        else -> cachedParts.forEachIndexed { index, part ->
                                            if (index > 0) HorizontalDivider(modifier = Modifier.padding(horizontal = 12.dp))
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .heightIn(min = 48.dp)
                                                    .clickable { viewModel.playPartTrial(part) }
                                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            ) {
                                                Icon(
                                                    Icons.Default.PlayArrow,
                                                    contentDescription = stringResource(R.string.a11y_bilibili_play_part_trial),
                                                    tint = MaterialTheme.colorScheme.primary,
                                                )
                                                Column(Modifier.weight(1f)) {
                                                    Text(
                                                        text = "P${part.page} · ${part.title}",
                                                        style = MaterialTheme.typography.bodyMedium,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                    if (part.durationMs > 0L) {
                                                        Text(
                                                            text = formatDuration(part.durationMs),
                                                            style = MaterialTheme.typography.labelMedium,
                                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                            maxLines = 1,
                                                            softWrap = false,
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                if (loadError != null) {
                    item("page-error") { ErrorState(loadError, onRetry = viewModel::loadMore) }
                }
            }
        }
        if (loading || importing) {
            LoadingState()
        }
        if (folder != null) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                tonalElevation = 2.dp,
            ) {
                AppPrimaryButton(
                    text = if (selected.isEmpty()) {
                        stringResource(R.string.common_add_to_library)
                    } else {
                        stringResource(R.string.bilibili_favorites_add_count, selected.size)
                    },
                    onClick = viewModel::importSelected,
                    enabled = !importing && selected.isNotEmpty(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }
        }
    }
}
