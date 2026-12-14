package com.nanahoshi.audioplayer.ui.youtube

import android.app.Application
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Deselect
import androidx.compose.material.icons.filled.LibraryAdd
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.nanahoshi.audioplayer.R
import com.nanahoshi.audioplayer.data.TrackSource
import com.nanahoshi.audioplayer.data.db.DownloadStatus
import com.nanahoshi.audioplayer.data.db.TrackEntity
import com.nanahoshi.audioplayer.dlsite.RemotePlayable
import com.nanahoshi.audioplayer.graph
import com.nanahoshi.audioplayer.playback.PlaybackIntent
import com.nanahoshi.audioplayer.playback.QueuePlayable
import com.nanahoshi.audioplayer.text.TextRef
import com.nanahoshi.audioplayer.text.asString
import com.nanahoshi.audioplayer.text.resIdOrNull
import com.nanahoshi.audioplayer.text.resolveUserError
import com.nanahoshi.audioplayer.ui.CollapsingTop
import com.nanahoshi.audioplayer.ui.canCollapseHeader
import com.nanahoshi.audioplayer.ui.components.AccountCard
import com.nanahoshi.audioplayer.ui.components.AppOutlinedButton
import com.nanahoshi.audioplayer.ui.components.AppPrimaryButton
import com.nanahoshi.audioplayer.ui.components.AppTextButton
import com.nanahoshi.audioplayer.ui.components.AppTopBar
import com.nanahoshi.audioplayer.ui.components.AppTonalButton
import com.nanahoshi.audioplayer.ui.components.AppTonalIconButton
import com.nanahoshi.audioplayer.ui.components.ConfirmActionDialog
import com.nanahoshi.audioplayer.ui.components.CoverImage
import com.nanahoshi.audioplayer.ui.components.EmptyState
import com.nanahoshi.audioplayer.ui.components.ErrorState
import com.nanahoshi.audioplayer.ui.components.InfoNoticeDialog
import com.nanahoshi.audioplayer.ui.components.LabelBadge
import com.nanahoshi.audioplayer.ui.components.ResetOnNewSearch
import com.nanahoshi.audioplayer.ui.components.RoundedProgress
import com.nanahoshi.audioplayer.ui.components.SearchField
import com.nanahoshi.audioplayer.ui.components.SecretTextField
import com.nanahoshi.audioplayer.ui.components.SelectableLeading
import com.nanahoshi.audioplayer.ui.components.SelectionAction
import com.nanahoshi.audioplayer.ui.components.SelectionState
import com.nanahoshi.audioplayer.ui.components.SelectionTopBar
import com.nanahoshi.audioplayer.ui.components.TopBarOverride
import com.nanahoshi.audioplayer.ui.components.formatDuration
import com.nanahoshi.audioplayer.ui.theme.LocalReduceMotion
import com.nanahoshi.audioplayer.ui.theme.LocalSourceColors
import com.nanahoshi.audioplayer.ui.theme.Motion
import com.nanahoshi.audioplayer.youtube.YouTubeVideo
import com.nanahoshi.audioplayer.youtube.normalizeYouTubeCookie
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

internal data class YouTubeVideoState(
    val track: TrackEntity? = null,
    val downloaded: Boolean = false,
    val downloading: Boolean = false,
)

class YouTubeViewModel(app: Application) : AndroidViewModel(app) {
    private val graph = app.graph()
    var query by mutableStateOf("")
    var videos by mutableStateOf<List<YouTubeVideo>>(emptyList()); private set
    private val selection = SelectionState<String>()
    val selected: Set<String> get() = selection.ids
    var loading by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set
    var partial by mutableStateOf(false); private set
    val tracks = graph.db.tracks().observeAll()
    val downloads = graph.downloads.observe()
    internal val videoStates: StateFlow<Map<String, YouTubeVideoState>> = combine(tracks, downloads) { allTracks, allJobs ->
        val stored = allTracks.filter { it.source == TrackSource.YOUTUBE && !it.youtubeVideoId.isNullOrBlank() }
            .associateBy { it.youtubeVideoId!! }
        val active = allJobs.filter {
            it.source == TrackSource.YOUTUBE.name &&
                (it.status == DownloadStatus.QUEUED || it.status == DownloadStatus.RUNNING)
        }.mapNotNullTo(mutableSetOf()) { it.workKey }
        (stored.keys + active).associateWith { videoId ->
            val track = stored[videoId]
            val downloaded = track?.localUri?.let { it.startsWith("/") && File(it).isFile } == true
            YouTubeVideoState(track = track, downloaded = downloaded, downloading = videoId in active)
        }
    }.flowOn(Dispatchers.IO).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())
    private var request: Job? = null
    private var saving = false
    var searchRevision by mutableStateOf(0L); private set
    private var generation = 0L

    init {
        viewModelScope.launch {
            var revision = graph.credentials.youtubeSession.value
            graph.credentials.youtubeSession.collect { next ->
                if (next != revision) {
                    revision = next
                    cancelSearch()
                    videos = emptyList(); selection.clear(); error = null; partial = false
                }
            }
        }
    }

    fun cancelSearch() { generation++; request?.cancel(); request = null; loading = false }

    fun search(listId: String? = null) {
        searchRevision++
        cancelSearch()
        val token = generation
        loading = true; error = null; partial = false; selection.clear(); videos = emptyList()
        request = viewModelScope.launch {
            try {
                val result = if (listId != null) graph.youtube.playlist(listId) else graph.youtube.lookup(query)
                if (token == generation) { videos = result.videos; partial = result.partial }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (token == generation) error = getApplication<Application>().resolveUserError(failure, R.string.youtube_error_read_failed)
            } finally {
                if (token == generation) loading = false
            }
        }
    }

    fun toggle(id: String) = selection.toggle(id)
    fun clearSelection() = selection.clear()
    fun selectAll() = selection.toggleAll(videos.map { it.id })

    private fun action(onFinally: () -> Unit = {}, block: suspend () -> Unit) {
        graph.launchGuarded(viewModelScope, R.string.youtube_error_operation_failed, onFinally = onFinally, block = block)
    }

    private suspend fun YouTubeVideo.toQueuePlayable(): QueuePlayable {
        val track = graph.db.tracks().findYouTube(id)?.takeIf { it.id > 0L }
        return if (track != null) {
            QueuePlayable.Saved(track)
        } else {
            QueuePlayable.Remote(
                RemotePlayable(
                    title, author, coverUrl, watchUrl, TrackSource.YOUTUBE,
                    "https://www.youtube.com/", durationMs, id, "audio",
                ),
            )
        }
    }

    fun play(video: YouTubeVideo, asPlaylistContext: Boolean = false) {
        val revision = graph.player.reserveSelectionRevision()
        action {
            if (asPlaylistContext) {
                val snapshot = videos
                val startIndex = snapshot.indexOfFirst { it.id == video.id }.coerceAtLeast(0)
                val items = withContext(Dispatchers.IO) {
                    (snapshot.ifEmpty { listOf(video) }).map { it.toQueuePlayable() }
                }
                graph.player.dispatch(
                    PlaybackIntent.ReplaceContext(items, startIndex = startIndex),
                    selectionRevision = revision,
                )
            } else {
                val playable = withContext(Dispatchers.IO) { video.toQueuePlayable() }
                graph.player.dispatch(PlaybackIntent.PlaySingleNext(playable), selectionRevision = revision)
            }
        }
    }

    fun saveSelection() {
        if (saving) return
        saving = true
        action(onFinally = { saving = false }) {
            val targets = videos.filter { it.id in selected }
            var existing = 0
            for (video in targets) {
                if (graph.db.tracks().findYouTube(video.id) != null) existing++
            }
            targets.forEach { graph.library.saveYouTube(it) }
            // 只移除本次快照中已保存的条目，保留用户在这期间新勾选的内容。
            selection.removeAll(targets.map { it.id })
            graph.show(
                when {
                    targets.isEmpty() -> TextRef.Res(R.string.youtube_no_videos_to_add)
                    existing == targets.size -> TextRef.Res(R.string.youtube_selected_in_library)
                    existing == 0 -> TextRef.Res(R.string.youtube_added_count, listOf(targets.size))
                    else -> TextRef.Res(
                        R.string.youtube_added_partial,
                        listOf(targets.size - existing, existing),
                    )
                },
            )
        }
    }

    fun save(video: YouTubeVideo) = action {
        graph.library.saveYouTube(video)
        graph.show(R.string.youtube_added_library)
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun YouTubeBrowser(
    playlistId: String? = null,
    onBack: (() -> Unit)? = null,
    topBarOwnerKey: String? = null,
    handoffQuery: com.nanahoshi.audioplayer.ui.asmr.SearchHandoffQuery? = null,
    onConsumeHandoff: (Long) -> Unit = {},
    viewModel: YouTubeViewModel = viewModel(key = "youtube:${playlistId ?: "search"}"),
    onExplicitSearch: (String) -> Unit = {},
    searchHistory: List<com.nanahoshi.audioplayer.data.db.SearchHistoryEntity> = emptyList(),
    onClearSearchHistory: () -> Unit = {},
) {
    val videoStates by viewModel.videoStates.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    ResetOnNewSearch(listState, viewModel.searchRevision)
    LaunchedEffect(playlistId) { if (playlistId != null) viewModel.search(playlistId) }
    LaunchedEffect(handoffQuery?.token, playlistId) {
        if (playlistId == null) {
            handoffQuery?.let { request ->
                viewModel.query = request.query
                viewModel.search()
                onConsumeHandoff(request.token)
            }
        }
    }
    val selecting = viewModel.selected.isNotEmpty()
    BackHandler(selecting) { viewModel.clearSelection() }
    val selectionBar: (@Composable () -> Unit)? = if (selecting) {
        {
            val allSelected = viewModel.selected.size == viewModel.videos.size
            SelectionTopBar(
                count = viewModel.selected.size,
                onClose = viewModel::clearSelection,
                actions = listOf(
                    SelectionAction(
                        stringResource(if (allSelected) R.string.youtube_deselect_all else R.string.youtube_select_all_loaded),
                        if (allSelected) Icons.Default.Deselect else Icons.Default.SelectAll,
                        viewModel::selectAll,
                    ),
                    SelectionAction(stringResource(R.string.common_add_to_library), Icons.Default.LibraryAdd, viewModel::saveSelection),
                ),
            )
        }
    } else {
        null
    }
    val overrideOwner = topBarOwnerKey?.takeIf { playlistId == null }
    if (overrideOwner != null && selectionBar != null) TopBarOverride(overrideOwner, selectionBar)
    Column(Modifier.fillMaxSize()) {
        if (overrideOwner == null) {
            if (selectionBar != null) {
                selectionBar()
            } else if (onBack != null) {
                AppTopBar(
                    title = stringResource(if (playlistId == "LL") R.string.youtube_liked_title else R.string.youtube_watch_later_title),
                    onBack = onBack,
                    actions = {
                        IconButton(onClick = { viewModel.search(playlistId) }, enabled = !viewModel.loading) {
                            Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.a11y_refresh))
                        }
                    },
                )
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            CollapsingTop(
                resetKey = viewModel.searchRevision,
                isEmpty = viewModel.videos.isEmpty(),
                canCollapse = listState::canCollapseHeader,
                header = {
                    if (playlistId == null) {
                        SearchField(
                            value = viewModel.query,
                            onValueChange = { viewModel.query = it },
                            placeholder = stringResource(R.string.youtube_search_hint),
                            onSearch = { onExplicitSearch(viewModel.query); viewModel.search() },
                            showSubmitButton = true,
                            submitEnabled = !viewModel.loading,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                        if (searchHistory.isNotEmpty()) {
                            com.nanahoshi.audioplayer.ui.asmr.SearchHistoryBar(
                                entries = searchHistory,
                                onPick = { picked ->
                                    viewModel.query = picked
                                    onExplicitSearch(picked)
                                    viewModel.search()
                                },
                                onClear = onClearSearchHistory,
                            )
                        }
                    }
                },
                pinned = {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (viewModel.loading) {
                            Text(
                                stringResource(R.string.youtube_loading),
                                Modifier.weight(1f),
                                style = MaterialTheme.typography.bodySmall,
                            )
                            AppOutlinedButton(stringResource(R.string.common_stop), onClick = { viewModel.cancelSearch() }, compact = true)
                        } else {
                            Text(
                                stringResource(R.string.youtube_video_count, viewModel.videos.size),
                                Modifier.weight(1f),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        if (!selecting && viewModel.videos.isNotEmpty()) {
                            AppOutlinedButton(stringResource(R.string.youtube_select_all_loaded), onClick = viewModel::selectAll, compact = true)
                        }
                    }
                    if (viewModel.loading) RoundedProgress(progress = null)
                    if (viewModel.partial) {
                        Text(
                            stringResource(R.string.youtube_partial),
                            Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                },
            ) { topInset ->
                val errorText = viewModel.error
                when {
                    !viewModel.loading && viewModel.videos.isEmpty() && errorText != null -> ErrorState(
                        message = errorText,
                        onRetry = { viewModel.search(playlistId) },
                        modifier = topInset.fillMaxSize(),
                    )
                    !viewModel.loading && viewModel.videos.isEmpty() -> EmptyState(
                        title = stringResource(
                            if (playlistId == null) R.string.youtube_empty_search_title
                            else R.string.youtube_empty_playlist_title,
                        ),
                        message = stringResource(
                            if (playlistId == null) R.string.youtube_empty_search_message
                            else R.string.youtube_empty_playlist_message,
                        ),
                        modifier = topInset.fillMaxSize(),
                    )
                    else -> LazyColumn(
                        state = listState,
                        modifier = topInset.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = 24.dp),
                    ) {
                        if (errorText != null) {
                            item(key = "error") {
                                ErrorState(errorText, onRetry = { viewModel.search(playlistId) })
                            }
                        }
                        items(viewModel.videos, key = { it.id }) { video ->
                            val status = videoStates[video.id]
                            val track = status?.track
                            val downloaded = status?.downloaded == true
                            val downloading = status?.downloading == true
                            val selected = video.id in viewModel.selected
                            val reduce = LocalReduceMotion.current
                            val containerColor by animateColorAsState(
                                targetValue = if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
                                animationSpec = if (reduce) snap() else tween(Motion.short),
                                label = "youtubeVideoSelection",
                            )
                            ListItem(
                                headlineContent = { Text(video.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                                supportingContent = {
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        val metadata = listOf(video.author, formatDuration(video.durationMs))
                                            .filter { it.isNotBlank() }
                                            .joinToString(" · ")
                                        if (metadata.isNotEmpty()) {
                                            Text(metadata, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                        val (statusRes, statusColor) = when {
                                            downloaded -> R.string.youtube_downloaded to MaterialTheme.colorScheme.tertiary
                                            downloading -> R.string.youtube_downloading to MaterialTheme.colorScheme.primary
                                            track != null -> R.string.youtube_in_library to MaterialTheme.colorScheme.tertiary
                                            else -> R.string.youtube_not_in_library to MaterialTheme.colorScheme.onSurfaceVariant
                                        }
                                        LabelBadge(stringResource(statusRes), statusColor)
                                    }
                                },
                                leadingContent = {
                                    SelectableLeading(
                                        selecting = selecting,
                                        selected = selected,
                                        onToggle = { viewModel.toggle(video.id) },
                                        label = "youtubeVideoLead",
                                    ) {
                                        CoverImage(video.coverUrl, shape = MaterialTheme.shapes.small)
                                    }
                                },
                                trailingContent = if (selecting) null else {
                                    {
                                        if (track == null) {
                                            AppTonalIconButton(
                                                onClick = { viewModel.save(video) },
                                                icon = Icons.Default.LibraryAdd,
                                                contentDescription = stringResource(R.string.a11y_add_to_library),
                                            )
                                        } else {
                                            Icon(
                                                Icons.Default.Check,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.tertiary,
                                                modifier = Modifier.padding(12.dp),
                                            )
                                        }
                                    }
                                },
                                colors = ListItemDefaults.colors(containerColor = containerColor),
                                modifier = Modifier.combinedClickable(
                                    onClick = {
                                        if (selecting) viewModel.toggle(video.id)
                                        else viewModel.play(video, asPlaylistContext = playlistId != null)
                                    },
                                    onLongClick = { viewModel.toggle(video.id) },
                                ),
                            )
                        }
                    }
                }
            }
        }
    }
}

class YouTubeAccountViewModel(app: Application) : AndroidViewModel(app) {
    private val graph = app.graph()
    var saved by mutableStateOf(!graph.credentials.youtubeCookie().isNullOrBlank()); private set
    var status by mutableStateOf<TextRef>(
        TextRef.Res(if (saved) R.string.youtube_saved_login else R.string.youtube_no_login),
    ); private set
    val loggedIn get() = status.resIdOrNull() == R.string.youtube_status_logged_in
    private var job: Job? = null

    init {
        if (saved) verifyLogin()
    }

    fun savedCookie(): String = graph.credentials.youtubeCookie().orEmpty()
    fun save(raw: String): Boolean {
        val cookie = normalizeYouTubeCookie(raw)
        if (cookie.isBlank() || !cookie.contains('=')) return false
        job?.cancel()
        graph.credentials.saveYouTubeCookie(cookie)
        graph.youtube.resetSession()
        saved = true
        status = TextRef.Res(R.string.youtube_saved_confirming)
        verifyLogin()
        return true
    }

    private fun verifyLogin() {
        job = viewModelScope.launch {
            try {
                status = graph.youtube.accountStatus()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                status = TextRef.Res(R.string.youtube_saved_offline)
            }
        }
    }

    fun clear() {
        job?.cancel()
        graph.credentials.saveYouTubeCookie("")
        graph.youtube.resetSession()
        saved = false
        status = TextRef.Res(R.string.youtube_logged_out)
    }
}

@Composable
fun YouTubeAccountCard(onOpenList: (String) -> Unit, viewModel: YouTubeAccountViewModel = viewModel()) {
    var editing by rememberSaveable { mutableStateOf(false) }
    var help by rememberSaveable { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    val loggedIn = viewModel.loggedIn
    val cookieLabel = stringResource(if (viewModel.saved) R.string.youtube_update_cookie else R.string.youtube_save_cookie)
    AccountCard(
        title = "YouTube",
        loggedIn = loggedIn,
        badgeText = stringResource(when {
            loggedIn -> R.string.youtube_status_logged_in
            viewModel.saved -> R.string.mine_bili_badge_saved
            else -> R.string.mine_bili_not_logged_in
        }),
        icon = Icons.Default.PlayCircle,
        accentColor = LocalSourceColors.current.youtube,
        helpDescription = stringResource(R.string.a11y_youtube_login_help),
        onHelp = { help = true },
    ) {
        Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                viewModel.status.asString(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AppTonalButton(
                    stringResource(R.string.youtube_liked_title),
                    onClick = { onOpenList("LL") },
                    modifier = Modifier.weight(1f),
                )
                AppTonalButton(
                    stringResource(R.string.youtube_watch_later_title),
                    onClick = { onOpenList("WL") },
                    modifier = Modifier.weight(1f),
                )
            }
            if (loggedIn) {
                AppOutlinedButton(cookieLabel, onClick = { editing = true }, modifier = Modifier.fillMaxWidth())
            } else {
                AppPrimaryButton(cookieLabel, onClick = { editing = true }, modifier = Modifier.fillMaxWidth())
            }
            if (viewModel.saved) {
                AppTextButton(
                    stringResource(R.string.youtube_logout),
                    onClick = { confirmClear = true },
                    destructive = true,
                )
            }
        }
    }
    if (help) {
        InfoNoticeDialog(
            title = stringResource(R.string.youtube_login_help_title),
            message = stringResource(R.string.youtube_cookie_help),
            onDismiss = { help = false },
        )
    }
    if (editing) {
        var draft by remember { mutableStateOf(viewModel.savedCookie()) }
        var showSecret by rememberSaveable { mutableStateOf(false) }
        val normalized = normalizeYouTubeCookie(draft)
        val invalid = draft.isNotBlank() && (normalized.isBlank() || !normalized.contains('='))
        AlertDialog(
            onDismissRequest = { editing = false },
            title = { Text(stringResource(R.string.youtube_login_info_title)) },
            text = {
                SecretTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    label = stringResource(R.string.youtube_cookie_label),
                    visible = showSecret,
                    onToggleVisible = { showSecret = !showSecret },
                    singleLine = false,
                    isError = invalid,
                    supportingText = {
                        Text(
                            stringResource(if (invalid) R.string.youtube_cookie_invalid else R.string.youtube_cookie_hint),
                            color = if (invalid) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                AppPrimaryButton(
                    stringResource(R.string.common_save),
                    onClick = { if (viewModel.save(draft)) editing = false },
                    enabled = draft.isNotBlank() && !invalid,
                )
            },
            dismissButton = { AppTextButton(stringResource(R.string.common_cancel), onClick = { editing = false }) },
        )
    }
    if (confirmClear) {
        ConfirmActionDialog(
            title = stringResource(R.string.youtube_logout_title),
            message = stringResource(R.string.youtube_logout_message),
            confirmLabel = stringResource(R.string.youtube_logout),
            onConfirm = {
                confirmClear = false
                viewModel.clear()
            },
            onDismiss = { confirmClear = false },
        )
    }
}
