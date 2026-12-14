package com.nanahoshi.audioplayer.ui.playlist

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.WatchLater
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.nanahoshi.audioplayer.R
import com.nanahoshi.audioplayer.bilibili.BiliCollection
import com.nanahoshi.audioplayer.data.CollectionTargetKind
import com.nanahoshi.audioplayer.data.WorkReturnTarget
import com.nanahoshi.audioplayer.data.db.BiliCollectionEntity
import com.nanahoshi.audioplayer.data.db.FolderEntity
import com.nanahoshi.audioplayer.data.db.PlaylistEntity
import com.nanahoshi.audioplayer.data.db.PlaylistTrack
import com.nanahoshi.audioplayer.data.db.RecentPlaybackEntity
import com.nanahoshi.audioplayer.data.db.SystemCollectionEntity
import com.nanahoshi.audioplayer.data.db.UserBookmarkEntity
import com.nanahoshi.audioplayer.ui.bilibili.BiliCollectionScreen
import com.nanahoshi.audioplayer.ui.components.AppFilterChip
import com.nanahoshi.audioplayer.ui.components.AppOutlinedButton
import com.nanahoshi.audioplayer.ui.components.AppPrimaryButton
import com.nanahoshi.audioplayer.ui.components.AppTextButton
import com.nanahoshi.audioplayer.ui.components.AppTonalButton
import com.nanahoshi.audioplayer.ui.components.AppTopBar
import com.nanahoshi.audioplayer.ui.components.BookmarkEditDialog
import com.nanahoshi.audioplayer.ui.components.BookmarkExportDialog
import com.nanahoshi.audioplayer.ui.components.ConfirmActionDialog
import com.nanahoshi.audioplayer.ui.components.CoverImage
import com.nanahoshi.audioplayer.ui.components.EmptyState
import com.nanahoshi.audioplayer.ui.components.LabelBadge
import com.nanahoshi.audioplayer.ui.components.LoadingState
import com.nanahoshi.audioplayer.ui.components.ReorderableRowSurface
import com.nanahoshi.audioplayer.ui.components.SectionHeader
import com.nanahoshi.audioplayer.ui.components.formatDuration
import com.nanahoshi.audioplayer.ui.components.rememberOptimisticReorderList
import com.nanahoshi.audioplayer.ui.components.reorderableAnimateModifier
import com.nanahoshi.audioplayer.ui.theme.LocalReduceMotion
import kotlinx.coroutines.launch
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

private enum class SystemQuickTab { FAVORITES, WATCH_LATER, RECENT, BOOKMARKS }

private fun onlineWorkCodeFromKey(workKey: String): String? = when {
    workKey.startsWith("rj:") -> workKey.substringAfter("rj:").takeIf { it.isNotBlank() }
    workKey.startsWith("dlsite:") -> workKey.substringAfterLast(':').takeIf { it.isNotBlank() }
    workKey.startsWith("ja:rj:") -> workKey.substringAfter("ja:rj:").takeIf { it.isNotBlank() }
    else -> null
}

@Composable
fun PlaylistListScreen(
    onOpen: (Long) -> Unit,
    onOpenBiliCollection: (Long) -> Unit = onOpen,
    onOpenLibraryWork: (Long) -> Unit = {},
    onOpenBiliVideo: (Long) -> Unit = {},
    onOpenLibraryFolder: (Long?) -> Unit = {},
    onOpenOnlineWork: (String) -> Unit = {},
    viewModel: PlaylistViewModel = viewModel(),
) {
    val systemTabs by viewModel.systemTabs.collectAsStateWithLifecycle(SystemTabs())
    val recentHistoryEnabled by viewModel.recentHistoryEnabled.collectAsStateWithLifecycle()
    val editablePlaylists by viewModel.editablePlaylists.collectAsStateWithLifecycle(emptyList())
    val allPlaylists by viewModel.playlists.collectAsStateWithLifecycle(emptyList())
    val coverFolders by viewModel.coverFolders.collectAsStateWithLifecycle(null)
    val sources by viewModel.collectionSources.collectAsStateWithLifecycle(null)
    val sourcesByPlaylist = remember(sources) { sources?.associateBy { it.playlistId }.orEmpty() }
    val onlinePlaylists = remember(allPlaylists, sourcesByPlaylist) {
        allPlaylists.filter { it.id in sourcesByPlaylist }
    }
    var activeTab by rememberSaveable { mutableStateOf(SystemQuickTab.FAVORITES) }
    var expandSystemTab by rememberSaveable(activeTab) { mutableStateOf(false) }
    var confirmingClearRecent by remember { mutableStateOf(false) }
    var editingBookmark by remember { mutableStateOf<UserBookmarkEntity?>(null) }
    var bookmarkExportText by remember { mutableStateOf<String?>(null) }
    var creating by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<PlaylistEntity?>(null) }
    var deleting by remember { mutableStateOf<PlaylistEntity?>(null) }
    val listState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()
    val fabExpanded by remember(listState) {
        derivedStateOf { listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset < 48 }
    }

    fun navigateReturnTarget(target: WorkReturnTarget?, fallbackWorkKey: String? = null) {
        when (target) {
            is WorkReturnTarget.Work -> onOpenLibraryWork(target.folderId)
            is WorkReturnTarget.BiliVideo -> onOpenBiliVideo(target.folderId)
            is WorkReturnTarget.Folder -> onOpenLibraryFolder(target.folderId)
            null -> {
                val code = fallbackWorkKey?.let(::onlineWorkCodeFromKey)
                if (code != null) onOpenOnlineWork(code) else viewModel.showTargetNotFound()
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            state = listState,
            contentPadding = PaddingValues(bottom = 96.dp),
        ) {
            item(key = "system-quick-header") {
                SectionHeader(stringResource(R.string.playlist_section_system))
                LazyRow(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    item(key = "tab-favorites") {
                        val count = systemTabs.favorites.size
                        val base = stringResource(R.string.playlist_tab_favorites)
                        AppFilterChip(
                            selected = activeTab == SystemQuickTab.FAVORITES,
                            onClick = { activeTab = SystemQuickTab.FAVORITES },
                            label = if (count > 0) "$base ($count)" else base,
                            leadingIcon = { Icon(Icons.Default.Favorite, contentDescription = null) },
                        )
                    }
                    item(key = "tab-watch-later") {
                        val count = systemTabs.watchLater.size
                        val base = stringResource(R.string.playlist_tab_watch_later)
                        AppFilterChip(
                            selected = activeTab == SystemQuickTab.WATCH_LATER,
                            onClick = { activeTab = SystemQuickTab.WATCH_LATER },
                            label = if (count > 0) "$base ($count)" else base,
                            leadingIcon = { Icon(Icons.Default.WatchLater, contentDescription = null) },
                        )
                    }
                    item(key = "tab-recent") {
                        val count = systemTabs.recentPlayback.size
                        val base = stringResource(R.string.playlist_tab_recent)
                        AppFilterChip(
                            selected = activeTab == SystemQuickTab.RECENT,
                            onClick = { activeTab = SystemQuickTab.RECENT },
                            label = if (count > 0) "$base ($count)" else base,
                            leadingIcon = { Icon(Icons.Default.History, contentDescription = null) },
                        )
                    }
                    item(key = "tab-bookmarks") {
                        val count = systemTabs.bookmarks.size
                        val base = stringResource(R.string.playlist_tab_bookmarks)
                        AppFilterChip(
                            selected = activeTab == SystemQuickTab.BOOKMARKS,
                            onClick = { activeTab = SystemQuickTab.BOOKMARKS },
                            label = if (count > 0) "$base ($count)" else base,
                            leadingIcon = { Icon(Icons.Default.Bookmark, contentDescription = null) },
                        )
                    }
                }
            }
            item(key = "system-quick-content") {
                val exportBookmarksHeader = stringResource(R.string.playlist_export_bookmarks_header)
                SystemQuickSectionCard(
                    tab = activeTab,
                    systemTabs = systemTabs,
                    recentHistoryEnabled = recentHistoryEnabled,
                    expanded = expandSystemTab,
                    onToggleExpand = { expandSystemTab = !expandSystemTab },
                    onPlayCollection = viewModel::play,
                    onOpenCollection = { row ->
                        coroutineScope.launch {
                            val fallback = if (row.targetKind == CollectionTargetKind.WORK.name) row.targetKey else null
                            navigateReturnTarget(viewModel.open(row), fallback)
                        }
                    },
                    onRemoveCollection = viewModel::remove,
                    onPlayRecent = viewModel::play,
                    onOpenRecent = { row ->
                        coroutineScope.launch {
                            navigateReturnTarget(viewModel.openWork(row.workKey), row.workKey)
                        }
                    },
                    onClearRecent = { confirmingClearRecent = true },
                    onPlayBookmark = viewModel::play,
                    onOpenBookmark = { row ->
                        coroutineScope.launch {
                            navigateReturnTarget(viewModel.openWork(row.workKey), row.workKey)
                        }
                    },
                    onEditBookmark = { row -> editingBookmark = row },
                    onDeleteBookmark = { row -> viewModel.deleteBookmark(row.id) },
                    onExportBookmarks = {
                        coroutineScope.launch {
                            val exported = viewModel.exportAllBookmarksText(exportBookmarksHeader)
                            bookmarkExportText = exported
                        }
                    },
                )
            }
            item(key = "my-playlists-header") {
                SectionHeader(
                    title = stringResource(R.string.playlist_section_my_playlists),
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            if (editablePlaylists.isEmpty()) {
                item(key = "my-playlists-empty") {
                    EmptyState(
                        title = stringResource(R.string.playlist_empty_title),
                        message = stringResource(R.string.playlist_empty_message),
                        modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                    )
                }
            } else {
                items(editablePlaylists, key = { "editable-${it.id}" }) { playlist ->
                    PlaylistSummaryRow(
                        playlist = playlist,
                        collectionEntity = null,
                        viewModel = viewModel,
                        folders = coverFolders,
                        onClick = { onOpen(playlist.id) },
                        trailingContent = {
                            PlaylistActionsMenu(
                                onRename = { renaming = playlist },
                                onDelete = { deleting = playlist },
                            )
                        },
                    )
                }
            }
            if (onlinePlaylists.isNotEmpty()) {
                item(key = "online-collections-header") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.playlist_section_online_collections),
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        LabelBadge(
                            text = stringResource(R.string.playlist_online_readonly_badge),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                items(onlinePlaylists, key = { "online-${it.id}" }) { playlist ->
                    val collectionEntity = sourcesByPlaylist[playlist.id]
                    PlaylistSummaryRow(
                        playlist = playlist,
                        collectionEntity = collectionEntity,
                        viewModel = viewModel,
                        folders = coverFolders,
                        onClick = if (sources != null) ({ onOpenBiliCollection(playlist.id) }) else null,
                        trailingContent = null,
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
    if (confirmingClearRecent) {
        ConfirmActionDialog(
            title = stringResource(R.string.playlist_clear_recent_confirm_title),
            message = stringResource(R.string.playlist_clear_recent_confirm_message),
            confirmLabel = stringResource(R.string.playlist_clear_recent),
            destructive = true,
            onConfirm = {
                confirmingClearRecent = false
                viewModel.clearRecentHistory()
            },
            onDismiss = { confirmingClearRecent = false },
        )
    }
    editingBookmark?.let { target ->
        BookmarkEditDialog(
            initialNote = target.note,
            onSave = { updated ->
                viewModel.editBookmark(target.id, updated)
                editingBookmark = null
            },
            onDismiss = { editingBookmark = null },
        )
    }
    bookmarkExportText?.let { text ->
        BookmarkExportDialog(
            text = text,
            onDismiss = { bookmarkExportText = null },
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

@Composable
private fun SystemQuickSectionCard(
    tab: SystemQuickTab,
    systemTabs: SystemTabs,
    recentHistoryEnabled: Boolean,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    onPlayCollection: (SystemCollectionEntity) -> Unit,
    onOpenCollection: (SystemCollectionEntity) -> Unit,
    onRemoveCollection: (SystemCollectionEntity) -> Unit,
    onPlayRecent: (RecentPlaybackEntity) -> Unit,
    onOpenRecent: (RecentPlaybackEntity) -> Unit,
    onClearRecent: () -> Unit,
    onPlayBookmark: (UserBookmarkEntity) -> Unit,
    onOpenBookmark: (UserBookmarkEntity) -> Unit,
    onEditBookmark: (UserBookmarkEntity) -> Unit,
    onDeleteBookmark: (UserBookmarkEntity) -> Unit,
    onExportBookmarks: () -> Unit,
) {
    val maxCollapsed = 5
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        Column(Modifier.fillMaxWidth()) {
            when (tab) {
                SystemQuickTab.FAVORITES, SystemQuickTab.WATCH_LATER -> {
                    val items = if (tab == SystemQuickTab.FAVORITES) systemTabs.favorites else systemTabs.watchLater
                    if (items.isEmpty()) {
                        Text(
                            text = stringResource(
                                if (tab == SystemQuickTab.FAVORITES) R.string.playlist_system_empty_favorites
                                else R.string.playlist_system_empty_watch_later,
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp),
                        )
                    } else {
                        val shown = if (expanded) items else items.take(maxCollapsed)
                        shown.forEachIndexed { index, row ->
                            if (index > 0) HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                            val kindLabel = stringResource(
                                if (row.targetKind == CollectionTargetKind.WORK.name) R.string.playlist_collection_kind_work
                                else R.string.playlist_collection_kind_track,
                            )
                            val subtitle = row.subtitleSnapshot?.takeIf { it.isNotBlank() }?.let { "$kindLabel · $it" } ?: kindLabel
                            ListItem(
                                headlineContent = {
                                    Text(row.titleSnapshot, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                },
                                supportingContent = {
                                    Text(subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                },
                                leadingContent = {
                                    CoverImage(row.artworkUrlSnapshot, size = 40.dp, shape = MaterialTheme.shapes.small)
                                },
                                trailingContent = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        IconButton(onClick = { onOpenCollection(row) }) {
                                            Icon(
                                                Icons.Default.FolderOpen,
                                                contentDescription = stringResource(R.string.a11y_open_work),
                                            )
                                        }
                                        IconButton(onClick = { onRemoveCollection(row) }) {
                                            Icon(
                                                Icons.Default.Close,
                                                contentDescription = stringResource(R.string.a11y_remove_collection_item),
                                            )
                                        }
                                    }
                                },
                                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 48.dp)
                                    .clickable { onPlayCollection(row) },
                            )
                        }
                        if (items.size > maxCollapsed) {
                            SystemExpandToggle(expanded = expanded, total = items.size, onToggle = onToggleExpand)
                        }
                    }
                }
                SystemQuickTab.RECENT -> {
                    val items = systemTabs.recentPlayback
                    if (!recentHistoryEnabled) {
                        Text(
                            text = stringResource(R.string.playlist_system_recent_disabled),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp),
                        )
                    } else if (items.isEmpty()) {
                        Text(
                            text = stringResource(R.string.playlist_system_empty_recent),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp),
                        )
                    } else {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 2.dp),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            AppOutlinedButton(
                                text = stringResource(R.string.playlist_clear_recent),
                                onClick = onClearRecent,
                                destructive = true,
                                compact = true,
                            )
                        }
                        val shown = if (expanded) items else items.take(maxCollapsed)
                        shown.forEachIndexed { index, row ->
                            if (index > 0) HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                            ListItem(
                                headlineContent = {
                                    Text(row.titleSnapshot, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                },
                                supportingContent = row.subtitleSnapshot?.takeIf { it.isNotBlank() }?.let { sub ->
                                    { Text(sub, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                                },
                                leadingContent = {
                                    CoverImage(row.artworkUrlSnapshot, size = 40.dp, shape = MaterialTheme.shapes.small)
                                },
                                trailingContent = {
                                    IconButton(onClick = { onOpenRecent(row) }) {
                                        Icon(
                                            Icons.Default.FolderOpen,
                                            contentDescription = stringResource(R.string.a11y_open_work),
                                        )
                                    }
                                },
                                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 48.dp)
                                    .clickable { onPlayRecent(row) },
                            )
                        }
                        if (items.size > maxCollapsed) {
                            SystemExpandToggle(expanded = expanded, total = items.size, onToggle = onToggleExpand)
                        }
                    }
                }
                SystemQuickTab.BOOKMARKS -> {
                    val items = systemTabs.bookmarks
                    if (items.isEmpty()) {
                        Text(
                            text = stringResource(R.string.playlist_system_empty_bookmarks),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp),
                        )
                    } else {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 2.dp),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            AppOutlinedButton(
                                text = stringResource(R.string.bookmark_export_action),
                                onClick = onExportBookmarks,
                                compact = true,
                            )
                        }
                        val shown = if (expanded) items else items.take(maxCollapsed)
                        shown.forEachIndexed { index, row ->
                            if (index > 0) HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                            val headline = row.note.ifBlank {
                                row.subtitleExcerpt?.takeIf { it.isNotBlank() }
                                    ?: stringResource(R.string.playlist_bookmark_untitled)
                            }
                            val endMs = row.endPositionMs?.takeIf { it > row.positionMs }
                            val timeText = if (endMs != null) {
                                stringResource(
                                    R.string.bookmark_range_badge,
                                    formatDuration(row.positionMs),
                                    formatDuration(endMs),
                                )
                            } else {
                                formatDuration(row.positionMs)
                            }
                            val excerptSub = row.subtitleExcerpt?.takeIf { it.isNotBlank() && it != headline }
                            ListItem(
                                headlineContent = {
                                    Text(headline, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                },
                                supportingContent = {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        LabelBadge(
                                            text = timeText,
                                            color = if (endMs != null) {
                                                MaterialTheme.colorScheme.tertiary
                                            } else {
                                                MaterialTheme.colorScheme.primary
                                            },
                                        )
                                        if (excerptSub != null) {
                                            Text(
                                                text = excerptSub,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f, fill = false),
                                            )
                                        }
                                    }
                                },
                                leadingContent = {
                                    Icon(
                                        Icons.Default.Bookmark,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                    )
                                },
                                trailingContent = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        IconButton(onClick = { onEditBookmark(row) }) {
                                            Icon(
                                                Icons.Default.Edit,
                                                contentDescription = stringResource(R.string.a11y_bookmark_edit),
                                            )
                                        }
                                        IconButton(onClick = { onOpenBookmark(row) }) {
                                            Icon(
                                                Icons.Default.FolderOpen,
                                                contentDescription = stringResource(R.string.a11y_open_work),
                                            )
                                        }
                                        IconButton(onClick = { onDeleteBookmark(row) }) {
                                            Icon(
                                                Icons.Default.Delete,
                                                contentDescription = stringResource(R.string.a11y_delete_bookmark),
                                            )
                                        }
                                    }
                                },
                                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 48.dp)
                                    .clickable { onPlayBookmark(row) },
                            )
                        }
                        if (items.size > maxCollapsed) {
                            SystemExpandToggle(expanded = expanded, total = items.size, onToggle = onToggleExpand)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SystemExpandToggle(
    expanded: Boolean,
    total: Int,
    onToggle: () -> Unit,
) {
    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center,
    ) {
        AppTextButton(
            text = if (expanded) {
                stringResource(R.string.playlist_system_collapse)
            } else {
                stringResource(R.string.playlist_system_expand, total)
            },
            onClick = onToggle,
            trailingIcon = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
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
    val reduceMotion = LocalReduceMotion.current
    val haptic = LocalHapticFeedback.current
    val listState = rememberLazyListState()
    val optimisticRows = rememberOptimisticReorderList(
        sourceItems = rows,
        keyOf = { it.itemId },
        enabled = true,
    ) { orderedIds ->
        viewModel.reorder(playlistId, orderedIds)
    }
    val reorderState = rememberReorderableLazyListState(listState) { from, to ->
        if (optimisticRows.onMove(from.index, to.index)) {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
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
            if (optimisticRows.items.isEmpty()) {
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
                    itemsIndexed(optimisticRows.items, key = { _, row -> row.itemId }) { index, row ->
                        ReorderableItem(
                            reorderState,
                            key = row.itemId,
                            animateItemModifier = reorderableAnimateModifier(reduceMotion),
                        ) { isDragging ->
                            PlaylistTrackRow(
                                row = row,
                                isDragging = isDragging,
                                reduceMotion = reduceMotion,
                                handleModifier = Modifier.draggableHandle(
                                    onDragStarted = {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        optimisticRows.onDragStarted()
                                    },
                                    onDragStopped = { optimisticRows.onDragStopped() },
                                ),
                                onClick = { viewModel.playFromItem(playlistId, row.itemId) },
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
    isDragging: Boolean,
    reduceMotion: Boolean,
    handleModifier: Modifier,
    onClick: () -> Unit,
    onDelete: () -> Unit,
) {
    ReorderableRowSurface(
        isDragging = isDragging,
        reduceMotion = reduceMotion,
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
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        )
    }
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
