package com.nanahoshi.audioplayer.ui.bilibili

import com.nanahoshi.audioplayer.R
import com.nanahoshi.audioplayer.text.TextRef
import androidx.compose.ui.res.stringResource
import android.app.Application
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.nanahoshi.audioplayer.ui.components.subtitlePickerActions
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nanahoshi.audioplayer.data.LocalAudio
import com.nanahoshi.audioplayer.playback.PlaybackIntent
import com.nanahoshi.audioplayer.playback.QueuePlayable
import com.nanahoshi.audioplayer.ui.library.OfflineQueue
import com.nanahoshi.audioplayer.ui.library.offlineQueue
import com.nanahoshi.audioplayer.data.LocalRemovalPlan
import com.nanahoshi.audioplayer.data.TrackSource
import com.nanahoshi.audioplayer.data.canonicalPath
import com.nanahoshi.audioplayer.data.db.FolderEntity
import com.nanahoshi.audioplayer.data.db.TrackEntity
import com.nanahoshi.audioplayer.graph
import com.nanahoshi.audioplayer.ui.components.*
import com.nanahoshi.audioplayer.ui.library.PlaylistPickDialog
import com.nanahoshi.audioplayer.ui.library.TrackRow
import com.nanahoshi.audioplayer.ui.library.deleteDownloadedNotice
import com.nanahoshi.audioplayer.ui.library.hasTargets
import com.nanahoshi.audioplayer.ui.rememberNotificationPermissionRequester
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.combine

internal fun biliPlaybackPlan(
    items: List<TrackEntity>,
    clickedId: Long?,
    offlineOnly: Boolean,
    readable: (TrackEntity) -> Boolean,
): OfflineQueue<TrackEntity> {
    val selected = if (clickedId == null) 0 else items.indexOfFirst { it.id == clickedId }
    val plan = offlineQueue(items, selected) { !offlineOnly || readable(it) }
    // Only a bulk action may start at the first surviving part.
    return if (clickedId == null && plan.items.isNotEmpty()) plan.copy(startIndex = 0) else plan
}

class BiliVideoViewModel(app: Application) : AndroidViewModel(app) {
    private val graph = app.graph()
    var folder by mutableStateOf<FolderEntity?>(null); private set
    var tracks by mutableStateOf<List<TrackEntity>>(emptyList()); private set
    var loaded by mutableStateOf(false); private set
    var selected by mutableStateOf<Set<Long>>(emptySet()); private set
    val playlists = graph.library.observePlaylists()
    var subtitleIds by mutableStateOf<Set<Long>>(emptySet()); private set
    var bindingTrack by mutableStateOf<TrackEntity?>(null); private set
    internal val subtitlePickerActions = graph.subtitlePickerActions(viewModelScope)
    fun hasSubtitle(track: TrackEntity) = track.id in subtitleIds
    fun bindPartSubtitle(track: TrackEntity) { bindingTrack = tracks.singleOrNull { it.id == track.id } }
    fun dismissPartSubtitle() { bindingTrack = null }
    private var observer: Job? = null

    fun open(id: Long) {
        observer?.cancel()
        bindingTrack = null
        subtitleIds = emptySet()
        observer = viewModelScope.launch {
            launch { graph.subtitleBindings.observePartBadges(id).collect { subtitleIds = it } }
            combine(graph.library.observeFolder(id), graph.library.observeTracksIn(id)) { root, items -> root to items }
                .collect { (root, items) ->
                    folder = root?.takeIf { it.biliBvid != null }
                    tracks = items.filter { it.bvid == folder?.biliBvid }.sortedWith(compareBy({ it.page ?: Int.MAX_VALUE }, { it.id }))
                    bindingTrack = tracks.singleOrNull { it.id == bindingTrack?.id }
                    selected = selected.intersect(tracks.map { it.id }.toSet())
                    loaded = true
                }
        }
    }
    fun toggle(id: Long) { selected = if (id in selected) selected - id else selected + id }
    fun clear() { selected = emptySet() }
    fun all() { selected = if (selected.size == tracks.size) emptySet() else tracks.map { it.id }.toSet() }
    private fun chosen() = tracks.filter { it.id in selected }
    private enum class QueueAction { PLAY, NEXT, APPEND }

    private fun enqueue(items: List<TrackEntity>, operation: QueueAction, clickedId: Long? = null) {
        val offline = graph.libraryOfflineOnly.value
        val revision = if (operation == QueueAction.PLAY) graph.player.reserveSelectionRevision() else null
        action {
            val plan = if (offline) withContext(Dispatchers.IO) {
                biliPlaybackPlan(items, clickedId, true) {
                    LocalAudio.hasStoredCopy(getApplication<Application>(), it.localUri)
                }
            } else biliPlaybackPlan(items, clickedId, false) { true }
            if (revision != null && !graph.player.isSelectionRevisionCurrent(revision)) return@action
            if (plan.items.isEmpty() || plan.startIndex < 0) {
                when {
                    !offline -> graph.show(R.string.library_no_audio_to_add)
                    plan.items.isEmpty() -> graph.show(R.string.offline_none, plan.skipped)
                    else -> graph.show(R.string.offline_part_unavailable, plan.skipped)
                }
                return@action
            }
            plan.notice?.let { graph.show(it, plan.skipped) }
            when (operation) {
                QueueAction.PLAY -> graph.player.dispatch(
                    PlaybackIntent.ReplaceContext(plan.items.map(QueuePlayable::Saved), plan.startIndex), revision,
                )
                QueueAction.NEXT -> graph.player.playNext(plan.items)
                QueueAction.APPEND -> graph.player.append(plan.items)
            }
        }
    }

    fun play(track: TrackEntity) = enqueue(tracks, QueueAction.PLAY, track.id)
    fun playAll() = enqueue(tracks, QueueAction.PLAY)
    fun playSelection() { enqueue(chosen(), QueueAction.PLAY); clear() }
    fun next(items: List<TrackEntity> = chosen()) { enqueue(items, QueueAction.NEXT); clear() }
    fun append(items: List<TrackEntity> = chosen()) { enqueue(items, QueueAction.APPEND); clear() }
    private fun action(block: suspend () -> Unit) { viewModelScope.launch {
        try { block() } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { graph.showError(failure, R.string.bilibili_operation_failed) }
    } }
    fun download(items: List<TrackEntity> = chosen()) = action {
        val added = graph.downloads.enqueue(items)
        clear()
        graph.show(
            if (added > 0) TextRef.Res(R.string.bilibili_added_download_count, listOf(added))
            else TextRef.Res(R.string.bilibili_already_local_or_downloading),
        )
    }
    internal data class PendingDelete(
        val plan: LocalRemovalPlan,
        val audioCount: Int,
        val associationCount: Int,
        val generatedSubtitleCount: Int,
        val customSubtitleCount: Int,
    )
    internal var pendingDelete by mutableStateOf<PendingDelete?>(null); private set

    fun deleteDownloads(items: List<TrackEntity> = chosen()) = action {
        val ids = items.map { it.id }.toSet()
        if (ids.isEmpty()) return@action
        val plan = graph.library.localRemovalPlan(ids, emptySet(), emptySet(), TrackSource.BILIBILI)
        if (!plan.hasTargets) return@action
        val downloadGroups = plan.audioDownloads.groupBy { it.localUri?.let(::canonicalPath) ?: "id:${it.id}" }
        val audioCount = downloadGroups.size
        val associationCount = plan.audioAssociations.distinctBy { it.id }.size
        val generatedSubtitleCount = downloadGroups.values.count { group ->
            group.any { graph.subtitles.hasRemovableSubtitlesForTrack(it) }
        }
        val customSubtitleCount = plan.customSubtitlePaths.distinct().size
        if (generatedSubtitleCount > 0 || customSubtitleCount > 0 || (audioCount > 0 && associationCount > 0)) {
            pendingDelete = PendingDelete(
                plan = plan,
                audioCount = audioCount,
                associationCount = associationCount,
                generatedSubtitleCount = generatedSubtitleCount,
                customSubtitleCount = customSubtitleCount,
            )
        } else {
            val result = graph.downloads.deleteLocalTargets(plan, deleteSubtitles = true, graph.subtitleBindings)
            clear()
            graph.show(deleteDownloadedNotice(result))
        }
    }
    fun confirmDelete(deleteSubtitles: Boolean) {
        val pending = pendingDelete ?: return
        pendingDelete = null
        action {
            val result = graph.downloads.deleteLocalTargets(pending.plan, deleteSubtitles, graph.subtitleBindings)
            clear()
            graph.show(deleteDownloadedNotice(result))
        }
    }
    fun cancelDelete() { pendingDelete = null }
    fun createPlaylistAndAdd(name: String) = action {
        graph.library.createPlaylistAndAdd(name, chosen().map { it.id })
        clear()
    }

    fun addToPlaylist(id: Long) = action { graph.library.addTracksToPlaylist(id, chosen().map { it.id }); clear() }
    fun remove() { folder?.let { graph.player.removeFromLibrary(emptyList(), listOf(it.id)) } }
}

@Composable
fun BiliVideoScreen(
    folderId: Long,
    onBack: () -> Unit,
    onSearchUploader: (String) -> Unit = {},
    initialTrackId: Long? = null,
    viewModel: BiliVideoViewModel = viewModel(),
) {
    LaunchedEffect(folderId) { viewModel.open(folderId) }
    LaunchedEffect(viewModel.loaded, viewModel.folder) { if (viewModel.loaded && viewModel.folder == null) onBack() }
    val selecting = viewModel.selected.isNotEmpty()
    val notificationPermission = rememberNotificationPermissionRequester()
    BackHandler(selecting) { viewModel.clear() }
    var menu by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    var pickingPlaylist by remember { mutableStateOf(false) }
    val playlists by viewModel.playlists.collectAsStateWithLifecycle(emptyList())
    val state = rememberLazyListState()
    var scrolledToInitial by rememberSaveable(folderId, initialTrackId) { mutableStateOf(false) }
    LaunchedEffect(folderId, initialTrackId, viewModel.tracks) {
        val targetId = initialTrackId?.takeIf { it > 0L } ?: return@LaunchedEffect
        if (scrolledToInitial || viewModel.tracks.isEmpty()) return@LaunchedEffect
        val idx = viewModel.tracks.indexOfFirst { it.id == targetId }
        if (idx >= 0) {
            scrolledToInitial = true
            state.scrollToItem(idx)
        }
    }
    val pageState = rememberScrollState()
    val title = stringResource(R.string.bilibili_video_title)
    val folder = viewModel.folder
    if (folder == null) {
        Column(Modifier.fillMaxSize()) {
            AppTopBar(title, onBack = onBack)
            LoadingState(stringResource(R.string.bilibili_reading_video))
        }
    } else {
        ImmersiveWorkScaffold(
            listState = state,
            pageState = pageState,
            selectionBar = if (selecting) {
                {
                    SelectionTopBar(
                        count = viewModel.selected.size,
                        onClose = viewModel::clear,
                        actions = listOf(
                            SelectionAction(stringResource(R.string.bilibili_play_selected), Icons.Default.PlayArrow, viewModel::playSelection),
                            SelectionAction(stringResource(R.string.library_play_next), Icons.Default.SkipNext, { viewModel.next() }),
                            SelectionAction(stringResource(R.string.library_add_queue), Icons.AutoMirrored.Filled.PlaylistAdd, { viewModel.append() }),
                            SelectionAction(stringResource(R.string.bilibili_download_track), Icons.Default.Download, { notificationPermission.run { viewModel.download() } }),
                            SelectionAction(stringResource(R.string.library_add_playlist), Icons.AutoMirrored.Filled.QueueMusic, { pickingPlaylist = true }),
                            SelectionAction(stringResource(R.string.bilibili_delete_downloads), Icons.Default.Delete, { viewModel.deleteDownloads() }, destructive = true),
                        ),
                    )
                }
            } else {
                null
            },
            topBar = { containerAlpha ->
                ImmersiveTopBar(
                    title = folder.name,
                    containerAlpha = containerAlpha,
                    fadeTitleWithContainer = true,
                    onBack = onBack,
                    actions = {
                        Box {
                            IconButton(onClick = { menu = true }) {
                                Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.a11y_video_actions))
                            }
                            DropdownMenu(menu, { menu = false }) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.library_remove_from_library)) },
                                    onClick = {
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
                BiliVideoHeroHeader(
                    title = folder.name,
                    bvid = folder.biliBvid.orEmpty(),
                    uploader = viewModel.tracks.firstOrNull()?.artist,
                    partCount = viewModel.tracks.size,
                    totalDurationText = formatDuration(viewModel.tracks.sumOf { it.durationMs }),
                    coverUrl = folder.coverUri,
                    topBarInset = topBarInset,
                    onSearchUploader = onSearchUploader,
                    modifier = heroMeasureModifier,
                )
                if (!selecting) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        AppPrimaryButton(
                            stringResource(R.string.bilibili_play_all),
                            onClick = viewModel::playAll,
                            enabled = viewModel.tracks.isNotEmpty(),
                            leadingIcon = Icons.Default.PlayArrow,
                            modifier = Modifier.weight(1f),
                        )
                        AppTonalButton(
                            stringResource(R.string.bilibili_download_all_tracks),
                            onClick = { notificationPermission.run { viewModel.download(viewModel.tracks) } },
                            enabled = viewModel.tracks.isNotEmpty(),
                            leadingIcon = Icons.Default.Download,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            },
            controls = {
                SectionHeader(stringResource(R.string.bilibili_parts))
                FlowRow(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    val allSelected = selecting && viewModel.selected.size == viewModel.tracks.size
                    AppOutlinedButton(
                        text = stringResource(if (allSelected) R.string.bilibili_deselect_all else R.string.bilibili_select_all),
                        onClick = viewModel::all,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                    )
                }
            },
        ) {
            items(viewModel.tracks, key = { it.id }) { track ->
                TrackRow(
                    track = track.copy(title = "P${track.page ?: 1} · ${track.title.removePrefix(folder.name + " - ")}"),
                    hasSubtitle = viewModel.hasSubtitle(track),
                    selected = track.id in viewModel.selected,
                    selecting = selecting,
                    onClick = { if (selecting) viewModel.toggle(track.id) else viewModel.play(track) },
                    onLongClick = { viewModel.toggle(track.id) },
                    onAppend = { viewModel.append(listOf(track)) },
                    onPlayNext = { viewModel.next(listOf(track)) },
                    onDownload = { notificationPermission.run { viewModel.download(listOf(track)) } },
                    onDeleteDownloaded = { viewModel.deleteDownloads(listOf(track)) },
                    onDelete = null,
                    onBindSubtitle = { viewModel.bindPartSubtitle(track) },
                )
            }
        }
    }
    if (pickingPlaylist) PlaylistPickDialog(
        playlists = playlists,
        onPick = { pickingPlaylist = false; viewModel.addToPlaylist(it) },
        onCreateAndAdd = { name -> pickingPlaylist = false; viewModel.createPlaylistAndAdd(name) },
        onDismiss = { pickingPlaylist = false },
    )
    if (removing) {
        ConfirmActionDialog(
            title = stringResource(R.string.library_remove_from_library),
            message = stringResource(R.string.bilibili_remove_video_message),
            confirmLabel = stringResource(R.string.common_remove),
            onConfirm = { removing = false; viewModel.remove() },
            onDismiss = { removing = false },
        )
    }
    viewModel.bindingTrack?.let { binding ->
        TrackSubtitlePickerSheet(
            track = binding,
            trackTitle = binding.title,
            loading = false,
            actions = viewModel.subtitlePickerActions,
            onDismiss = viewModel::dismissPartSubtitle,
        )
    }
    viewModel.pendingDelete?.let { pending ->
        com.nanahoshi.audioplayer.ui.components.DeleteAudioDialog(
            itemCount = pending.audioCount,
            associationCount = pending.associationCount,
            subtitleCount = pending.generatedSubtitleCount,
            customSubtitleCount = pending.customSubtitleCount,
            onConfirm = viewModel::confirmDelete,
            onCancel = viewModel::cancelDelete,
        )
    }
}
