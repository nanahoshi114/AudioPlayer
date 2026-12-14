package com.nanahoshi.audioplayer.ui.asmr

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.nanahoshi.audioplayer.AudioPlayerApplication
import com.nanahoshi.audioplayer.R
import com.nanahoshi.audioplayer.bilibili.BiliPart
import com.nanahoshi.audioplayer.bilibili.BiliVideoHit
import com.nanahoshi.audioplayer.data.SearchOrigin
import com.nanahoshi.audioplayer.data.TrackSource
import com.nanahoshi.audioplayer.data.db.SearchHistoryEntity
import com.nanahoshi.audioplayer.dlsite.RemotePlayable
import com.nanahoshi.audioplayer.playback.PlaybackContextBuilder
import com.nanahoshi.audioplayer.playback.PlaybackIntent
import com.nanahoshi.audioplayer.playback.QueuePlayable
import com.nanahoshi.audioplayer.ui.components.AppOutlinedButton
import com.nanahoshi.audioplayer.ui.components.AppTextButton
import com.nanahoshi.audioplayer.ui.components.CoverImage
import com.nanahoshi.audioplayer.ui.components.EmptyState
import com.nanahoshi.audioplayer.ui.components.ResetOnNewSearch
import com.nanahoshi.audioplayer.ui.components.RoundedProgress
import com.nanahoshi.audioplayer.ui.components.SearchField
import com.nanahoshi.audioplayer.ui.components.formatDuration
import com.nanahoshi.audioplayer.youtube.YouTubeVideo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class SearchHandoffQuery(
    val token: Long,
    val source: OnlineSearchSource,
    val query: String,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AggregatedSearchScreen(
    onOpenWork: (String) -> Unit,
    onHandoff: (SearchHandoff) -> Unit,
    searchHistory: List<SearchHistoryEntity> = emptyList(),
    onClearSearchHistory: () -> Unit = {},
    viewModel: AggregatedOnlineSearchViewModel = viewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var draftQuery by rememberSaveable { mutableStateOf(state.query) }
    val context = LocalContext.current
    val graph = remember(context) { (context.applicationContext as AudioPlayerApplication).graph }
    val scope = rememberCoroutineScope()
    var biliInspectJob by remember { mutableStateOf<Job?>(null) }
    var resolvingBiliBvid by remember { mutableStateOf<String?>(null) }
    var pickingBiliParts by remember { mutableStateOf<Pair<String, List<BiliPart>>?>(null) }

    fun cancelPendingBiliInspect() {
        biliInspectJob?.cancel()
        biliInspectJob = null
        resolvingBiliBvid = null
        pickingBiliParts = null
    }

    LaunchedEffect(state.revision) {
        cancelPendingBiliInspect()
    }

    fun submitSearch(raw: String, origin: SearchOrigin) {
        cancelPendingBiliInspect()
        val cleaned = raw.trim()
        draftQuery = cleaned
        viewModel.search(cleaned, origin)
    }

    fun playBiliParts(
        parts: List<BiliPart>,
        startIndex: Int,
        revision: Long = graph.player.reserveSelectionRevision(),
    ) {
        if (parts.isEmpty()) return
        graph.launchGuarded(scope, R.string.common_load_failed) {
            val items = withContext(Dispatchers.IO) {
                parts.map { graph.biliCollections.playable(it) }
            }
            if (items.size == 1) {
                graph.player.dispatch(
                    PlaybackIntent.PlaySingleNext(items.single()),
                    selectionRevision = revision,
                )
            } else {
                PlaybackContextBuilder.build(items, startIndex.coerceIn(0, items.lastIndex))?.let {
                    graph.player.dispatch(it, selectionRevision = revision)
                }
            }
        }
    }

    fun onClickBiliHit(hit: BiliVideoHit) {
        if (resolvingBiliBvid != null) return
        val searchRevision = state.revision
        val clickRevision = graph.player.reserveSelectionRevision()
        resolvingBiliBvid = hit.bvid
        biliInspectJob = scope.launch {
            val currentJob = coroutineContext[Job]
            try {
                when (val choice = viewModel.inspectBilibili(hit.bvid)) {
                    BiliPlaybackChoice.Superseded -> Unit
                    is BiliPlaybackChoice.Single -> {
                        if (graph.player.isSelectionRevisionCurrent(clickRevision)) {
                            playBiliParts(listOf(choice.part), 0, clickRevision)
                        }
                    }
                    is BiliPlaybackChoice.PickPart -> {
                        if (graph.player.isSelectionRevisionCurrent(clickRevision)) {
                            pickingBiliParts = hit.title to choice.parts
                        }
                    }
                    BiliPlaybackChoice.Unavailable -> {
                        if (graph.player.isSelectionRevisionCurrent(clickRevision)) {
                            graph.show(R.string.common_load_failed)
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (state.revision == searchRevision && graph.player.isSelectionRevisionCurrent(clickRevision)) {
                    graph.show(R.string.common_load_failed)
                }
            } finally {
                if (biliInspectJob === currentJob) {
                    resolvingBiliBvid = null
                    biliInspectJob = null
                }
            }
        }
    }

    fun onClickYouTubeVideo(video: YouTubeVideo) {
        val revision = graph.player.reserveSelectionRevision()
        graph.launchGuarded(scope, R.string.common_load_failed) {
            val playable = withContext(Dispatchers.IO) {
                val saved = graph.db.tracks().findYouTube(video.id)?.takeIf { it.id > 0L }
                if (saved != null) {
                    QueuePlayable.Saved(saved)
                } else {
                    QueuePlayable.Remote(
                        RemotePlayable(
                            video.title,
                            video.author,
                            video.coverUrl,
                            video.watchUrl,
                            TrackSource.YOUTUBE,
                            "https://www.youtube.com/",
                            video.durationMs,
                            video.id,
                            "audio",
                        ),
                    )
                }
            }
            graph.player.dispatch(PlaybackIntent.PlaySingleNext(playable), selectionRevision = revision)
        }
    }

    Column(Modifier.fillMaxSize()) {
        SearchField(
            value = draftQuery,
            onValueChange = { draftQuery = it },
            placeholder = stringResource(R.string.online_aggregated_search_hint),
            onSearch = { submitSearch(draftQuery, SearchOrigin.MANUAL_SUBMIT) },
            showSubmitButton = true,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        )
        if (searchHistory.isNotEmpty()) {
            SearchHistoryBar(
                entries = searchHistory,
                onPick = { picked -> submitSearch(picked, SearchOrigin.MANUAL_SUBMIT) },
                onClear = onClearSearchHistory,
            )
        }
        if (resolvingBiliBvid != null) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.online_aggregated_bili_resolving),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            RoundedProgress(progress = null, modifier = Modifier.padding(horizontal = 16.dp))
        }
        if (state.query.isBlank()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                EmptyState(
                    title = stringResource(R.string.online_aggregated_empty_title),
                    message = stringResource(R.string.online_aggregated_empty_message),
                )
            }
        } else {
            val listState = rememberLazyListState()
            ResetOnNewSearch(listState, state.revision)
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(bottom = 24.dp),
            ) {
                item(key = "section-works-header") {
                    AggregatedSectionHeader(
                        title = stringResource(R.string.online_source_works),
                        onViewAll = { onHandoff(viewModel.handoff(AggregatedSectionType.WORKS)) },
                    )
                }
                when (val worksState = state.works) {
                    SectionState.Idle -> Unit
                    SectionState.Loading -> item(key = "section-works-loading") {
                        AggregatedSectionLoading()
                    }
                    SectionState.Empty -> item(key = "section-works-empty") {
                        AggregatedSectionEmpty()
                    }
                    is SectionState.Error -> item(key = "section-works-error") {
                        AggregatedSectionError(
                            message = worksState.message,
                            onRetry = { viewModel.retrySection(AggregatedSectionType.WORKS) },
                        )
                    }
                    is SectionState.Success -> {
                        items(worksState.items, key = { "agg-work:${dedupeKey(it.sourceId)}" }) { item ->
                            OnlineResultCard(item) {
                                if (item.sourceId.isNotBlank()) onOpenWork(item.sourceId)
                            }
                        }
                    }
                }

                item(key = "section-bili-divider") {
                    HorizontalDivider(Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                }
                item(key = "section-bili-header") {
                    AggregatedSectionHeader(
                        title = stringResource(R.string.library_badge_bilibili),
                        onViewAll = { onHandoff(viewModel.handoff(AggregatedSectionType.BILIBILI)) },
                    )
                }
                when (val biliState = state.bilibili) {
                    SectionState.Idle -> Unit
                    SectionState.Loading -> item(key = "section-bili-loading") {
                        AggregatedSectionLoading()
                    }
                    SectionState.Empty -> item(key = "section-bili-empty") {
                        AggregatedSectionEmpty()
                    }
                    is SectionState.Error -> item(key = "section-bili-error") {
                        AggregatedSectionError(
                            message = biliState.message,
                            onRetry = { viewModel.retrySection(AggregatedSectionType.BILIBILI) },
                        )
                    }
                    is SectionState.Success -> {
                        items(biliState.items, key = { "agg-bili:${it.bvid}" }) { hit ->
                            AggregatedMediaPreviewRow(
                                title = hit.title,
                                author = hit.author,
                                durationMs = hit.durationMs,
                                coverUrl = hit.coverUrl,
                                enabled = resolvingBiliBvid == null,
                                onClick = { onClickBiliHit(hit) },
                            )
                        }
                    }
                }

                item(key = "section-yt-divider") {
                    HorizontalDivider(Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                }
                item(key = "section-yt-header") {
                    AggregatedSectionHeader(
                        title = stringResource(R.string.clipboard_source_youtube),
                        onViewAll = { onHandoff(viewModel.handoff(AggregatedSectionType.YOUTUBE)) },
                    )
                }
                when (val ytState = state.youtube) {
                    SectionState.Idle -> Unit
                    SectionState.Loading -> item(key = "section-yt-loading") {
                        AggregatedSectionLoading()
                    }
                    SectionState.Empty -> item(key = "section-yt-empty") {
                        AggregatedSectionEmpty()
                    }
                    is SectionState.Error -> item(key = "section-yt-error") {
                        AggregatedSectionError(
                            message = ytState.message,
                            onRetry = { viewModel.retrySection(AggregatedSectionType.YOUTUBE) },
                        )
                    }
                    is SectionState.Success -> {
                        items(ytState.items, key = { "agg-yt:${it.id}" }) { video ->
                            AggregatedMediaPreviewRow(
                                title = video.title,
                                author = video.author,
                                durationMs = video.durationMs,
                                coverUrl = video.coverUrl,
                                enabled = true,
                                onClick = { onClickYouTubeVideo(video) },
                            )
                        }
                    }
                }
            }
        }
    }

    pickingBiliParts?.let { (videoTitle, parts) ->
        AlertDialog(
            onDismissRequest = { pickingBiliParts = null },
            title = {
                Text(
                    text = videoTitle.ifBlank { stringResource(R.string.online_aggregated_bili_pick_part_title) },
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            text = {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                    itemsIndexed(parts, key = { _, part -> "${part.bvid}:${part.cid}" }) { index, part ->
                        ListItem(
                            headlineContent = {
                                Text(
                                    text = stringResource(
                                        R.string.online_aggregated_bili_part_label,
                                        part.page,
                                        part.title,
                                    ),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            supportingContent = if (part.durationMs > 0L) {
                                { Text(formatDuration(part.durationMs)) }
                            } else {
                                null
                            },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clickable {
                                    pickingBiliParts = null
                                    playBiliParts(parts, index)
                                },
                        )
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                AppTextButton(
                    text = stringResource(R.string.common_cancel),
                    onClick = { pickingBiliParts = null },
                )
            },
        )
    }
}

@Composable
private fun AggregatedSectionHeader(
    title: String,
    onViewAll: () -> Unit,
) {
    val viewAllDesc = stringResource(R.string.a11y_online_aggregated_view_all, title)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        AppOutlinedButton(
            text = stringResource(R.string.online_aggregated_view_all),
            onClick = onViewAll,
            compact = true,
            modifier = Modifier.semantics { contentDescription = viewAllDesc },
        )
    }
}

@Composable
private fun AggregatedSectionLoading() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = stringResource(R.string.common_loading),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        RoundedProgress(progress = null)
    }
}

@Composable
private fun AggregatedSectionEmpty() {
    Text(
        text = stringResource(R.string.online_aggregated_section_empty),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
    )
}

@Composable
private fun AggregatedSectionError(
    message: String,
    onRetry: () -> Unit,
) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = message.ifBlank { stringResource(R.string.common_load_failed) },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            AppOutlinedButton(
                text = stringResource(R.string.common_retry),
                onClick = onRetry,
                compact = true,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AggregatedMediaPreviewRow(
    title: String,
    author: String,
    durationMs: Long,
    coverUrl: String?,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    ListItem(
        headlineContent = {
            Text(
                text = title,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        },
        supportingContent = {
            val metadata = listOf(author, if (durationMs > 0L) formatDuration(durationMs) else "")
                .filter { it.isNotBlank() }
                .joinToString(" · ")
            if (metadata.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = metadata,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        },
        leadingContent = {
            CoverImage(coverUrl, shape = MaterialTheme.shapes.small)
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(enabled = enabled, onClick = onClick),
    )
}
