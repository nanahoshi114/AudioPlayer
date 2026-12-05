package com.nanahoshi.audioplayer.ui.playlist

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.nanahoshi.audioplayer.R
import com.nanahoshi.audioplayer.bilibili.BiliCollection
import com.nanahoshi.audioplayer.data.db.BiliCollectionEntity
import com.nanahoshi.audioplayer.data.db.FolderEntity
import com.nanahoshi.audioplayer.data.db.PlaylistEntity
import com.nanahoshi.audioplayer.data.db.PlaylistTrack
import com.nanahoshi.audioplayer.ui.bilibili.BiliCollectionScreen
import com.nanahoshi.audioplayer.ui.components.AppPrimaryButton
import com.nanahoshi.audioplayer.ui.components.AppTextButton
import com.nanahoshi.audioplayer.ui.components.AppTonalButton
import com.nanahoshi.audioplayer.ui.components.AppTopBar
import com.nanahoshi.audioplayer.ui.components.ConfirmActionDialog
import com.nanahoshi.audioplayer.ui.components.CoverImage
import com.nanahoshi.audioplayer.ui.components.EmptyState
import com.nanahoshi.audioplayer.ui.components.LoadingState
import com.nanahoshi.audioplayer.ui.components.formatDuration
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

@Composable
fun PlaylistListScreen(
    onOpen: (Long) -> Unit,
    onOpenBiliCollection: (Long) -> Unit = onOpen,
    viewModel: PlaylistViewModel = viewModel(),
) {
    val playlists by viewModel.playlists.collectAsStateWithLifecycle(emptyList())
    val coverFolders by viewModel.coverFolders.collectAsStateWithLifecycle(null)
    val sources by viewModel.collectionSources.collectAsStateWithLifecycle(null)
    val sourcesByPlaylist = remember(sources) { sources?.associateBy { it.playlistId }.orEmpty() }
    var creating by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<PlaylistEntity?>(null) }
    var deleting by remember { mutableStateOf<PlaylistEntity?>(null) }
    val listState = rememberLazyListState()
    val fabExpanded by remember(listState) {
        derivedStateOf { listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset < 48 }
    }
    Box(Modifier.fillMaxSize()) {
        if (playlists.isEmpty()) {
            EmptyState(
                title = stringResource(R.string.playlist_empty_title),
                message = stringResource(R.string.playlist_empty_message),
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                state = listState,
                contentPadding = PaddingValues(bottom = 96.dp),
            ) {
                items(playlists, key = { it.id }) { playlist ->
                    val collectionEntity = sourcesByPlaylist[playlist.id]
                    PlaylistSummaryRow(
                        playlist = playlist,
                        collectionEntity = collectionEntity,
                        viewModel = viewModel,
                        folders = coverFolders,
                        onClick = if (sources != null) {
                            {
                                if (collectionEntity != null) onOpenBiliCollection(playlist.id) else onOpen(playlist.id)
                            }
                        } else null,
                        trailingContent = if (sources != null && collectionEntity == null) {
                            {
                                PlaylistActionsMenu(
                                    onRename = { renaming = playlist },
                                    onDelete = { deleting = playlist },
                                )
                            }
                        } else {
                            null
                        },
                    )
                }
            }
        }
        ExtendedFloatingActionButton(
            text = { Text(stringResource(R.string.playlist_new)) },
            icon = { Icon(Icons.Default.Add, contentDescription = stringResource(R.string.playlist_new_title)) },
            onClick = { creating = true },
            expanded = fabExpanded,
            modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
        )
    }
    if (creating) {
        NameDialog(
            title = stringResource(R.string.playlist_new_title),
            confirmLabel = stringResource(R.string.playlist_create),
            initial = "",
            onDismiss = { creating = false },
            onConfirm = {
                viewModel.create(it)
                creating = false
            },
        )
    }
    renaming?.let { playlist ->
        NameDialog(
            title = stringResource(R.string.playlist_rename),
            confirmLabel = stringResource(R.string.playlist_save_name),
            initial = playlist.name,
            onDismiss = { renaming = null },
            onConfirm = {
                viewModel.rename(playlist.id, it)
                renaming = null
            },
        )
    }
    deleting?.let { playlist ->
        ConfirmActionDialog(
            title = stringResource(R.string.playlist_delete),
            message = stringResource(R.string.playlist_delete_message, playlist.name),
            confirmLabel = stringResource(R.string.common_delete),
            onConfirm = {
                viewModel.delete(playlist.id)
                deleting = null
            },
            onDismiss = { deleting = null },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistDetailScreen(
    playlistId: Long,
    onBack: () -> Unit,
    onDeleted: () -> Unit,
    viewModel: PlaylistViewModel = viewModel(),
) {
    val playlistFlow = remember(playlistId) { viewModel.playlist(playlistId) }
    val playlist by playlistFlow.collectAsStateWithLifecycle(null)
    val sources by viewModel.collectionSources.collectAsStateWithLifecycle(null)
    var online by remember(playlistId) { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(sources, playlistId) {
        if (online == null && sources != null) online = sources!!.any { it.playlistId == playlistId }
    }
    if (online == null) {
        LoadingState(stringResource(R.string.playlist_loading), Modifier.fillMaxSize())
        return
    }
    if (online == true) {
        BiliCollectionScreen(playlistId = playlistId, onBack = onBack)
        return
    }
    val rowsFlow = remember(playlistId) { viewModel.playlistTracks(playlistId) }
    val rows by rowsFlow.collectAsStateWithLifecycle(emptyList())
    var renaming by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var pendingRemove by remember(playlistId) { mutableStateOf<PlaylistTrack?>(null) }
    val listState = rememberLazyListState()
    val reorderState = rememberReorderableLazyListState(listState) { from, to ->
        viewModel.move(playlistId, from.index, to.index)
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            AppTopBar(
                title = playlist?.name ?: stringResource(R.string.playlist_title),
                onBack = onBack,
                actions = {
                    PlaylistActionsMenu(
                        onRename = { renaming = true },
                        onDelete = { confirmDelete = true },
                    )
                },
            )
            val playDescription = stringResource(R.string.a11y_playlist_replace_queue)
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AppPrimaryButton(
                    stringResource(R.string.playlist_play),
                    onClick = { viewModel.playReplacing(playlistId) },
                    enabled = rows.isNotEmpty(),
                    leadingIcon = Icons.Default.PlayArrow,
                    modifier = Modifier.weight(1f).semantics { contentDescription = playDescription },
                )
                AppTonalButton(
                    stringResource(R.string.playlist_add_queue),
                    onClick = { viewModel.appendToQueue(playlistId) },
                    enabled = rows.isNotEmpty(),
                    leadingIcon = Icons.AutoMirrored.Filled.PlaylistAdd,
                    modifier = Modifier.weight(1f),
                )
            }
            if (rows.isEmpty()) {
                EmptyState(
                    title = stringResource(R.string.playlist_detail_empty_title),
                    message = stringResource(R.string.playlist_detail_empty_message),
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 24.dp),
                ) {
                    itemsIndexed(rows, key = { _, row -> row.itemId }) { index, row ->
                        ReorderableItem(reorderState, key = row.itemId) {
                            PlaylistTrackRow(
                                row = row,
                                handleModifier = Modifier.draggableHandle(),
                                onClick = { viewModel.playFrom(playlistId, index) },
                                onDelete = { pendingRemove = row },
                            )
                        }
                    }
                }
            }
        }
    }

    pendingRemove?.let { track ->
        ConfirmActionDialog(
            title = stringResource(R.string.playlist_remove_track_title),
            message = stringResource(R.string.playlist_remove_track_message, track.title),
            confirmLabel = stringResource(R.string.common_remove),
            onConfirm = {
                viewModel.removeItem(playlistId, track.itemId)
                pendingRemove = null
            },
            onDismiss = { pendingRemove = null },
        )
    }
    if (confirmDelete) {
        ConfirmActionDialog(
            title = stringResource(R.string.playlist_delete),
            message = stringResource(R.string.playlist_delete_message, playlist?.name.orEmpty()),
            confirmLabel = stringResource(R.string.common_delete),
            onConfirm = {
                confirmDelete = false
                viewModel.delete(playlistId)
                onDeleted()
            },
            onDismiss = { confirmDelete = false },
        )
    }
    if (renaming) {
        NameDialog(
            title = stringResource(R.string.playlist_rename),
            confirmLabel = stringResource(R.string.playlist_save_name),
            initial = playlist?.name.orEmpty(),
            onDismiss = { renaming = false },
            onConfirm = {
                viewModel.rename(playlistId, it)
                renaming = false
            },
        )
    }
}

@Composable
private fun PlaylistActionsMenu(onRename: () -> Unit, onDelete: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.a11y_playlist_actions))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.playlist_rename)) },
                onClick = {
                    expanded = false
                    onRename()
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.playlist_delete)) },
                onClick = {
                    expanded = false
                    onDelete()
                },
            )
        }
    }
}

@Composable
private fun PlaylistSummaryRow(
    playlist: PlaylistEntity,
    collectionEntity: BiliCollectionEntity?,
    viewModel: PlaylistViewModel,
    folders: Map<Long, FolderEntity>?,
    onClick: (() -> Unit)?,
    trailingContent: (@Composable () -> Unit)?,
) {
    val source = remember(collectionEntity) { collectionEntity?.let(viewModel::collection) }
    if (source != null && onClick != null) {
        OnlinePlaylistSummary(playlist.name, source, onClick)
        return
    }
    val rowsFlow = remember(playlist.id) { viewModel.playlistTracks(playlist.id) }
    val rows by rowsFlow.collectAsStateWithLifecycle(emptyList())
    val covers = remember(rows, folders) {
        if (folders == null) emptyList() else playlistCoverUris(rows, folders)
    }
    ListItem(
        headlineContent = { Text(playlist.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = { Text(stringResource(R.string.playlist_track_count, rows.size), maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingContent = {
            Box(Modifier.size(48.dp)) {
                covers.forEachIndexed { index, coverUri ->
                    CoverImage(
                        coverUri,
                        modifier = Modifier.offset(x = (index * 8).dp),
                        size = 32.dp,
                    )
                }
            }
        },
        trailingContent = trailingContent,
        modifier = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier,
    )
}

@Composable
private fun PlaylistTrackRow(
    row: PlaylistTrack,
    handleModifier: Modifier,
    onClick: () -> Unit,
    onDelete: () -> Unit,
) {
    ListItem(
        headlineContent = { Text(row.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = { Text(row.artist?.ifBlank { null } ?: formatDuration(row.durationMs), maxLines = 1, overflow = TextOverflow.Ellipsis) },
        modifier = Modifier.clickable(onClick = onClick),
        leadingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.DragHandle, contentDescription = stringResource(R.string.a11y_drag_sort), modifier = Modifier.size(48.dp).then(handleModifier).padding(12.dp))
                CoverImage(row.coverUri, size = 44.dp, shape = MaterialTheme.shapes.small)
            }
        },
        trailingContent = {
            IconButton(onClick = onDelete) {
                Icon(Icons.Default.Delete, contentDescription = stringResource(R.string.a11y_playlist_remove))
            }
        },
    )
}

@Composable
private fun NameDialog(
    title: String,
    confirmLabel: String,
    initial: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var text by remember(initial) { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(value = text, onValueChange = { text = it }, singleLine = true, modifier = Modifier.fillMaxWidth())
        },
        confirmButton = {
            AppPrimaryButton(confirmLabel, onClick = { onConfirm(text.trim()) }, enabled = text.isNotBlank())
        },
        dismissButton = { AppTextButton(stringResource(R.string.common_cancel), onClick = onDismiss) },
    )
}

@Composable
internal fun OnlinePlaylistSummary(name: String, source: BiliCollection, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = { Text(stringResource(R.string.playlist_online_summary, stringResource(source.kind.labelRes), source.total), maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingContent = { CoverImage(source.coverUrl) },
        modifier = Modifier.clickable(onClick = onClick),
    )
}
