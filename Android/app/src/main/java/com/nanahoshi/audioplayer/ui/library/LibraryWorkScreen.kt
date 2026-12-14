package com.nanahoshi.audioplayer.ui.library

import com.nanahoshi.audioplayer.R
import androidx.compose.ui.res.stringResource
import com.nanahoshi.audioplayer.ui.asmr.workLabel
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.nanahoshi.audioplayer.data.HiddenEntries
import com.nanahoshi.audioplayer.data.TrackSource
import com.nanahoshi.audioplayer.data.WorkEntryKind
import com.nanahoshi.audioplayer.data.db.LibraryFileEntity
import com.nanahoshi.audioplayer.data.db.TrackEntity
import com.nanahoshi.audioplayer.data.isSubtitleFile
import com.nanahoshi.audioplayer.playback.playbackProgress
import com.nanahoshi.audioplayer.ui.asmr.SearchPiece
import com.nanahoshi.audioplayer.ui.asmr.searchPieceForCircle
import com.nanahoshi.audioplayer.ui.asmr.searchPieceForTag
import com.nanahoshi.audioplayer.ui.asmr.searchPieceForVa
import com.nanahoshi.audioplayer.ui.components.AppFilterChip
import com.nanahoshi.audioplayer.ui.components.AppOutlinedButton
import com.nanahoshi.audioplayer.ui.components.AppPrimaryButton
import com.nanahoshi.audioplayer.ui.components.AppTopBar
import com.nanahoshi.audioplayer.ui.components.EmptyState
import com.nanahoshi.audioplayer.ui.components.ImmersiveTopBar
import com.nanahoshi.audioplayer.ui.components.ImmersiveWorkScaffold
import com.nanahoshi.audioplayer.ui.components.LoadingState
import com.nanahoshi.audioplayer.ui.components.SegmentedTabBar
import com.nanahoshi.audioplayer.ui.components.SelectionTopBar
import com.nanahoshi.audioplayer.ui.components.StatusBadge
import com.nanahoshi.audioplayer.ui.components.StatusTone
import com.nanahoshi.audioplayer.ui.components.SubtitleSearchSheet
import com.nanahoshi.audioplayer.ui.components.WorkHeader
import com.nanahoshi.audioplayer.ui.components.formatDuration
import com.nanahoshi.audioplayer.ui.components.pressScale
import com.nanahoshi.audioplayer.ui.components.rememberLocalNetworkAccess
import com.nanahoshi.audioplayer.ui.components.toWorkFacts
import com.nanahoshi.audioplayer.ui.rememberNotificationPermissionRequester
import com.nanahoshi.audioplayer.ui.theme.LocalDarkTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun LibraryWorkScreen(
    folderId: Long,
    onBack: () -> Unit,
    onOpenPreview: (Long) -> Unit,
    onOpenOnline: (String) -> Unit,
    onVerifyJaDownload: (String) -> Unit = {},
    onVerifyJaRefresh: (String) -> Unit = {},
    onSearchWorkPiece: (SearchPiece) -> Unit = {},
    onOpenModelSettings: () -> Unit = {},
    viewModel: LibraryViewModel = viewModel(),
) {
    LaunchedEffect(folderId) { viewModel.openWork(folderId) }
    val location by viewModel.workLocation.collectAsStateWithLifecycle()
    val loaded by viewModel.workListing.collectAsStateWithLifecycle()
    val workMissing by viewModel.workMissing.collectAsStateWithLifecycle()
    val request = location?.request
    val listing = loaded?.takeIf { it.request === request }?.listing
    val folders = listing?.folders.orEmpty()
    val showSubtitleFiles by viewModel.showSubtitleFiles.collectAsStateWithLifecycle()
    val offlineOnly by viewModel.offlineOnly.collectAsStateWithLifecycle()
    val withSubtitlesOnly by viewModel.withSubtitlesOnly.collectAsStateWithLifecycle()
    val listedEntries = listing?.entries.orEmpty()
    val entries = if (showSubtitleFiles) listedEntries else listedEntries.filterNot {
        it is LibraryEntry.File && isSubtitleFile(it.file.name)
    }
    val hiddenSubtitleCount = if (showSubtitleFiles) 0
        else (listing?.hiddenSubtitleCount ?: 0) + listedEntries.size - entries.size
    val workFileSource = request?.source
    val workSources by viewModel.workSources.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val cachePrompt by viewModel.cachePrompt.collectAsStateWithLifecycle()
    val pendingAudioDelete by viewModel.pendingAudioDelete.collectAsStateWithLifecycle()
    val playlists by viewModel.playlists.collectAsStateWithLifecycle(emptyList())
    val splittableTrackIds by viewModel.splittableTrackIds.collectAsStateWithLifecycle()
    val workContinueHint by viewModel.workContinueHint.collectAsStateWithLifecycle()
    val workLastFolderId by viewModel.workLastFolderId.collectAsStateWithLifecycle()
    val workDefaultFolderId by viewModel.workDefaultFolderId.collectAsStateWithLifecycle()
    val showHiddenEntries by viewModel.showHiddenEntries.collectAsStateWithLifecycle()
    val hiddenEntries by viewModel.hiddenWorkEntries.collectAsStateWithLifecycle(HiddenEntries())
    val visibleTracks = remember(entries) { entries.filterIsInstance<LibraryEntry.Audio>().map { it.track } }
    val selectedTracks by viewModel.selectedTrackIds.collectAsStateWithLifecycle()
    val selectedFolders by viewModel.selectedFolderIds.collectAsStateWithLifecycle()
    val selectedFiles by viewModel.selectedFileIds.collectAsStateWithLifecycle()
    val selecting = selectedTracks.isNotEmpty() || selectedFolders.isNotEmpty() || selectedFiles.isNotEmpty()
    var selectionPlan by remember { mutableStateOf<LibrarySelectionPlan?>(null) }
    LaunchedEffect(selecting, selectedTracks, selectedFolders, selectedFiles, request?.folderId, workFileSource, hiddenEntries) {
        selectionPlan = if (selecting) withContext(Dispatchers.IO) { viewModel.selectionPlan() } else null
    }
    val selectedLocalRemoval by viewModel.selectedLocalRemoval.collectAsStateWithLifecycle()
    val removalSelection = LibraryViewModel.LocalRemovalSelection(selectedTracks, selectedFolders, selectedFiles, workFileSource)
    val removalPlan = selectedLocalRemoval?.takeIf { it.first == removalSelection }?.second
    var menu by remember { mutableStateOf(false) }
    var pickingPlaylist by remember { mutableStateOf(false) }
    var confirmRemoveWork by remember { mutableStateOf(false) }
    var bindingTrack by remember { mutableStateOf<TrackEntity?>(null) }
    var bindingSubtitleFile by remember { mutableStateOf<LibraryFileEntity?>(null) }
    var batchBindingOpen by remember { mutableStateOf(false) }
    var subtitleSearchOpen by remember { mutableStateOf(false) }
    val batchSubtitlePrep by viewModel.batchSubtitlePrep.collectAsStateWithLifecycle()
    var lastBatchSelectionMode by rememberSaveable { mutableStateOf(false) }
    var refreshBatchPrepOnResume by rememberSaveable { mutableStateOf(false) }
    val headerFolder = location?.path?.firstOrNull()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val notificationPermission = rememberNotificationPermissionRequester()
    val localNetwork = rememberLocalNetworkAccess { viewModel.showMessage(R.string.whisper_error_local_network) }
    DisposableEffect(lifecycleOwner, batchSubtitlePrep != null, refreshBatchPrepOnResume, lastBatchSelectionMode) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && refreshBatchPrepOnResume) {
                refreshBatchPrepOnResume = false
                if (viewModel.batchSubtitlePrep.value != null) {
                    viewModel.prepareBatchWhisper(lastBatchSelectionMode)
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val openTree = rememberLauncherForActivityResult(OpenPersistableTree()) { uri ->
        if (uri != null) {
            persistRead(context, uri)
            viewModel.recognizeIntoWork(folderId, uri)
        }
    }
    fun leaveOrUp() {
        if (selecting) {
            viewModel.clearSelection()
        } else if (!viewModel.upInWork()) {
            onBack()
        }
    }
    fun openHiddenAncestorParent(ancestorId: Long) {
        val path = location?.path.orEmpty()
        val idx = path.indexOfFirst { it.id == ancestorId }
        val targetId = if (idx > 0) path[idx - 1].id else path.firstOrNull()?.id
        if (targetId != null) viewModel.goToWorkAncestor(targetId)
    }
    BackHandler { leaveOrUp() }

    val facts = headerFolder?.toWorkFacts()
    val sourceId = headerFolder?.asmrSourceId.orEmpty()

    val title = stringResource(R.string.library_work_title)
    val directHiddenLabel = stringResource(R.string.library_entry_hidden_badge)
    val inheritedHiddenLabel = stringResource(R.string.library_entry_inherited_hidden_badge)
    val pageState = rememberScrollState()
    if (workMissing || headerFolder == null || facts == null) {
        Column(Modifier.fillMaxSize()) {
            AppTopBar(title, onBack = { leaveOrUp() })
            if (workMissing) {
                EmptyState(
                    stringResource(R.string.library_work_not_found),
                    modifier = Modifier.fillMaxSize(),
                    actionLabel = stringResource(R.string.common_back),
                    onAction = onBack,
                )
            } else {
                LoadingState(stringResource(R.string.library_work_loading), Modifier.weight(1f).fillMaxWidth())
            }
        }
    } else {
        ImmersiveWorkScaffold(
            listState = viewModel.workListState(request?.folderId),
            pageState = pageState,
            loading = listing == null || (busy && folders.isEmpty() && entries.isEmpty()),
            selectionBar = if (selecting) {
                {
                    SelectionTopBar(
                        count = selectedTracks.size + selectedFolders.size + selectedFiles.size,
                        onClose = viewModel::clearSelection,
                        actions = buildLibrarySelectionActions(
                            context = context,
                            includeAudioActions = selectionPlan?.includeAudioActions ?: false,
                            removalPlan = removalPlan,
                            onPlayNext = viewModel::playNextSelection,
                            onAppend = viewModel::appendSelection,
                            onDownload = { notificationPermission.run { viewModel.downloadSelection() } },
                            onPickPlaylist = { pickingPlaylist = true },
                            onDeleteDownloaded = { plan -> viewModel.deleteDownloadedSelection(removalSelection, plan) },
                            selectionPlan = selectionPlan,
                            onBatchWhisper = {
                                lastBatchSelectionMode = true
                                viewModel.prepareBatchWhisper(selection = true)
                            },
                        ),
                    )
                }
            } else {
                null
            },
            topBar = { containerAlpha ->
                ImmersiveTopBar(
                    title = facts.title.ifBlank { facts.sourceId.ifBlank { title } },
                    containerAlpha = containerAlpha,
                    fadeTitleWithContainer = true,
                    onBack = { leaveOrUp() },
                    actions = {
                        Box {
                            IconButton(onClick = { menu = true }) {
                                Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.a11y_work_actions))
                            }
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                if (sourceId.isNotBlank()) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.library_work_online_details)) },
                                        onClick = {
                                            menu = false
                                            onOpenOnline(sourceId)
                                        },
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.library_search_subtitles)) },
                                    onClick = {
                                        menu = false
                                        subtitleSearchOpen = true
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.library_batch_bind_subtitles)) },
                                    onClick = {
                                        menu = false
                                        batchBindingOpen = true
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.library_batch_whisper_folder)) },
                                    onClick = {
                                        menu = false
                                        lastBatchSelectionMode = false
                                        viewModel.prepareBatchWhisper(selection = false)
                                    },
                                )
                                val currentDirId = request?.folderId
                                val inSubfolder = currentDirId != null && currentDirId != headerFolder.id
                                val isCurrentDefault = inSubfolder && workDefaultFolderId == currentDirId
                                if (inSubfolder && !isCurrentDefault) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.library_set_default_folder)) },
                                        onClick = {
                                            menu = false
                                            viewModel.setDefaultListeningFolder()
                                        },
                                    )
                                }
                                if (workDefaultFolderId != null) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.library_clear_default_folder)) },
                                        onClick = {
                                            menu = false
                                            viewModel.clearDefaultListeningFolder()
                                        },
                                    )
                                }
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            stringResource(
                                                if (showHiddenEntries) R.string.library_hide_hidden_entries
                                                else R.string.library_show_hidden_entries,
                                            ),
                                        )
                                    },
                                    onClick = {
                                        menu = false
                                        viewModel.toggleHiddenEntries()
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.library_remove_from_library)) },
                                    onClick = {
                                        menu = false
                                        confirmRemoveWork = true
                                    },
                                )
                            }
                        }
                    },
                )
            },
            header = { topBarInset, heroMeasureModifier ->
                WorkHeader(
                    facts = facts,
                    coverUrl = headerFolder.coverUri,
                    topBarInset = topBarInset,
                    onSearchCircle = { searchPieceForCircle(it)?.let(onSearchWorkPiece) },
                    onSearchVa = { searchPieceForVa(it)?.let(onSearchWorkPiece) },
                    onSearchTag = { searchPieceForTag(it)?.let(onSearchWorkPiece) },
                    modifier = heroMeasureModifier,
                )
                if (headerFolder.asmrWorkId != null) {
                    FlowRow(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        AppPrimaryButton(
                            text = stringResource(R.string.library_download_whole_work),
                            onClick = { notificationPermission.run { viewModel.cacheFolder(headerFolder.id) } },
                            leadingIcon = Icons.Default.Download,
                        )
                        if (TrackSource.JAPANESE_ASMR in workSources) {
                            AppOutlinedButton(
                                text = stringResource(R.string.library_refresh_ja),
                                onClick = { viewModel.refreshJapaneseArticles(headerFolder.id) },
                                leadingIcon = Icons.Default.Refresh,
                            )
                        }
                        if (workFileSource != TrackSource.JAPANESE_ASMR) {
                            AppOutlinedButton(
                                text = stringResource(R.string.library_link_local_folder),
                                onClick = { openTree.launch(null) },
                                leadingIcon = Icons.Default.FolderOpen,
                            )
                        }
                    }
                }
                workContinueHint?.let { hint ->
                    WorkContinueHintCard(
                        trackTitle = hint.trackTitle,
                        positionMs = hint.positionMs,
                        durationMs = hint.durationMs,
                        onResume = viewModel::resumeCurrentWork,
                    )
                }
            },
            controls = {
                val toggleSubDesc = stringResource(R.string.a11y_show_subtitle_files)
                val anyFilterActive = offlineOnly || withSubtitlesOnly || showSubtitleFiles
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.library_files_section),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f),
                    )
                    if (workDefaultFolderId != null && workDefaultFolderId == request?.folderId) {
                        StatusBadge(
                            text = stringResource(R.string.library_default_folder_badge),
                            tone = StatusTone.Success,
                        )
                    }
                    if (showHiddenEntries) {
                        StatusBadge(
                            text = stringResource(R.string.library_showing_hidden_badge),
                            tone = StatusTone.Active,
                        )
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LibraryFilterPrefix(active = anyFilterActive)
                    AppFilterChip(
                        selected = offlineOnly,
                        onClick = viewModel::toggleOfflineOnly,
                        label = stringResource(R.string.library_filter_offline),
                        leadingIcon = filterSelectedCheckIcon(offlineOnly),
                    )
                    AppFilterChip(
                        selected = withSubtitlesOnly,
                        onClick = viewModel::toggleWithSubtitlesOnly,
                        label = stringResource(R.string.library_filter_with_subtitles),
                        leadingIcon = filterSelectedCheckIcon(withSubtitlesOnly),
                    )
                    AppFilterChip(
                        selected = showSubtitleFiles,
                        onClick = viewModel::toggleSubtitleFiles,
                        label = stringResource(R.string.library_show_subtitle_files),
                        leadingIcon = filterSelectedCheckIcon(showSubtitleFiles),
                        modifier = Modifier.semantics { contentDescription = toggleSubDesc },
                    )
                }
                if (workSources.size > 1) {
                    SegmentedTabBar(
                        options = workSources,
                        selected = workFileSource,
                        label = { it.workLabel() },
                        onSelect = viewModel::useWorkSource,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                }
                val subfolderTrail = location?.path.orEmpty().drop(1).map { LibraryCrumb(it.id, it.name) }
                if (subfolderTrail.isNotEmpty()) {
                    LibraryBreadcrumb(
                        trail = subfolderTrail,
                        rootLabel = stringResource(R.string.library_root_label),
                        onRoot = { viewModel.goToWorkAncestor(headerFolder.id) },
                        onCrumb = { index -> viewModel.goToWorkAncestor(subfolderTrail[index].id) },
                        revealCurrent = true,
                    )
                }
            },
        ) {
            if (folders.isEmpty() && entries.isEmpty()) {
                item(key = "empty") {
                    if (offlineOnly || withSubtitlesOnly) {
                        EmptyState(
                            title = stringResource(R.string.library_empty_filter_title),
                            message = stringResource(R.string.library_empty_filter_message),
                            actionLabel = stringResource(R.string.library_clear_filters),
                            onAction = viewModel::clearExtraFilters,
                        )
                    } else if (hiddenSubtitleCount > 0) {
                        EmptyState(
                            title = stringResource(R.string.library_hidden_subtitles_title),
                            message = stringResource(R.string.library_hidden_subtitles_message, hiddenSubtitleCount),
                            actionLabel = stringResource(R.string.library_show_subtitle_files),
                            onAction = viewModel::toggleSubtitleFiles,
                        )
                    } else {
                        EmptyState(
                            title = stringResource(R.string.library_empty_folder_title),
                            message = stringResource(R.string.library_work_folder_empty_message),
                        )
                    }
                }
            }
            items(folders, key = { "folder-${it.id}" }) { folder ->
                val isLastFolder = folder.id == workLastFolderId
                val isDefaultFolder = folder.id == workDefaultFolderId
                val directlyHidden = hiddenEntries.directlyHidden(WorkEntryKind.FOLDER, folder.id)
                val inheritedHidden = folder.id in hiddenEntries.inheritedHiddenFolderIds
                val hiddenAncestorId = hiddenEntries.hiddenAncestor(WorkEntryKind.FOLDER, folder.id)
                val hiddenLabel = when {
                    directlyHidden -> stringResource(R.string.library_entry_hidden_badge)
                    inheritedHidden -> stringResource(R.string.library_entry_inherited_hidden_badge)
                    else -> null
                }
                val folderRow: @Composable (Modifier) -> Unit = { rowModifier ->
                    FolderRow(
                        modifier = rowModifier,
                        folder = folder,
                        selected = folder.id in selectedFolders,
                        selecting = selecting,
                        onClick = {
                            if (selecting) viewModel.toggleFolder(folder.id) else viewModel.openWorkFolder(request, folder)
                        },
                        onLongClick = { viewModel.beginSelection(folderId = folder.id) },
                        onCache = null,
                        onRecognize = null,
                        onDelete = null,
                        hiddenStatusLabel = hiddenLabel,
                        onHide = if (!directlyHidden && !inheritedHidden) {
                            { viewModel.setEntryHidden(WorkEntryKind.FOLDER, folder.id, true) }
                        } else null,
                        onUnhide = if (directlyHidden) {
                            { viewModel.setEntryHidden(WorkEntryKind.FOLDER, folder.id, false) }
                        } else null,
                        onOpenHiddenAncestor = if (inheritedHidden && hiddenAncestorId != null) {
                            { openHiddenAncestorParent(hiddenAncestorId) }
                        } else null,
                    )
                }
                if (isLastFolder || isDefaultFolder) {
                    val dark = LocalDarkTheme.current
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = if (dark) 0.24f else 0.32f),
                        modifier = libraryMotionModifier()
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Column(Modifier.fillMaxWidth()) {
                            FlowRow(
                                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                if (isDefaultFolder) {
                                    StatusBadge(
                                        text = stringResource(R.string.library_default_folder_badge),
                                        tone = StatusTone.Success,
                                    )
                                }
                                if (isLastFolder) {
                                    StatusBadge(
                                        text = stringResource(R.string.library_continue_listening_recent),
                                        tone = StatusTone.Active,
                                    )
                                }
                            }
                            folderRow(Modifier)
                        }
                    }
                } else {
                    folderRow(libraryMotionModifier())
                }
            }
            libraryEntries(
                entries = entries,
                selectedTracks = selectedTracks,
                selectedFiles = selectedFiles,
                selecting = selecting,
                onTrackClick = { track -> if (selecting) viewModel.toggleTrack(track.id) else viewModel.playInWork(track, listing?.playbackCandidates ?: visibleTracks) },
                onTrackLongClick = { track -> viewModel.beginSelection(trackId = track.id) },
                onTrackAppend = viewModel::append,
                onTrackPlayNext = viewModel::playNext,
                onTrackDownload = { track -> notificationPermission.run { viewModel.downloadTrack(track) } },
                onTrackDeleteDownloaded = viewModel::deleteDownloadedTrack,
                onTrackDelete = null,
                onTrackBindSubtitle = { track -> bindingTrack = track },
                onFileClick = { file ->
                    if (viewModel.canInteractWithWorkFile(request, file)) {
                        if (selecting) viewModel.toggleFile(file.id) else onOpenPreview(file.id)
                    }
                },
                onFileLongClick = { file ->
                    if (viewModel.canInteractWithWorkFile(request, file)) {
                        viewModel.beginSelection(fileId = file.id)
                    }
                },
                onFileDelete = null,
                onFileBindSubtitle = { file -> bindingSubtitleFile = file },
                onFileDeleteDownloaded = viewModel::deleteDownloadedFile,
                splittableTrackIds = splittableTrackIds,
                onTrackSplitChapters = viewModel::requestSplit,
                trackHiddenStatusLabel = { track ->
                    when {
                        hiddenEntries.directlyHidden(WorkEntryKind.TRACK, track.id) -> directHiddenLabel
                        track.id in hiddenEntries.inheritedHiddenTrackIds -> inheritedHiddenLabel
                        else -> null
                    }
                },
                onTrackHide = { track -> viewModel.setEntryHidden(WorkEntryKind.TRACK, track.id, true) },
                onTrackUnhide = { track -> viewModel.setEntryHidden(WorkEntryKind.TRACK, track.id, false) },
                onTrackOpenHiddenAncestor = { track ->
                    hiddenEntries.hiddenAncestor(WorkEntryKind.TRACK, track.id)?.let(::openHiddenAncestorParent)
                },
                isTrackDirectlyHidden = { track -> hiddenEntries.directlyHidden(WorkEntryKind.TRACK, track.id) },
                isTrackInheritedHidden = { track -> track.id in hiddenEntries.inheritedHiddenTrackIds },
            )
        }
    }

    LibrarySharedDialogs(
        viewModel = viewModel,
        cachePrompt = cachePrompt,
        pickingPlaylist = pickingPlaylist,
        playlists = playlists,
        pendingAudioDelete = pendingAudioDelete,
        bindingTrack = bindingTrack,
        bindingSubtitleFile = bindingSubtitleFile,
        onDismissPlaylist = { pickingPlaylist = false },
        onDismissBindingTrack = { bindingTrack = null },
        onDismissBindingFile = { bindingSubtitleFile = null },
        onVerifyJaDownload = onVerifyJaDownload,
        onVerifyJaRefresh = onVerifyJaRefresh,
    )
    if (confirmRemoveWork) {
        ConfirmRemoveDialog(
            message = stringResource(R.string.library_remove_work_message),
            onConfirm = {
                confirmRemoveWork = false
                viewModel.deleteFolder(headerFolder?.id ?: folderId)
                onBack()
            },
            onDismiss = { confirmRemoveWork = false },
        )
    }
    if (batchBindingOpen && headerFolder != null) {
        BatchSubtitleMatchSheet(
            currentFolderId = request?.folderId ?: headerFolder.id,
            viewModel = viewModel,
            onDismiss = { batchBindingOpen = false },
        )
    }
    if (subtitleSearchOpen && headerFolder != null) {
        SubtitleSearchSheet(
            workFolderId = headerFolder.id,
            workTitle = facts?.title,
            onSearch = viewModel::searchLibrarySubtitles,
            onJumpHit = viewModel::jumpToSubtitleHit,
            onDismiss = { subtitleSearchOpen = false },
        )
    }
    batchSubtitlePrep?.let { summary ->
        BatchSubtitlePrepSheet(
            summary = summary,
            onConfirm = { shown, downloadConfirmed, cloudUploadConfirmed, dlsiteMode ->
                val runConfirm = {
                    viewModel.confirmBatchWhisper(
                        shown = shown,
                        downloadConfirmed = downloadConfirmed,
                        cloudUploadConfirmed = cloudUploadConfirmed,
                        dlsiteMode = dlsiteMode,
                    )
                    if (lastBatchSelectionMode && selecting) {
                        viewModel.clearSelection()
                    }
                }
                if (downloadConfirmed && shown.needsDownload > 0) {
                    notificationPermission.run(runConfirm)
                } else {
                    runConfirm()
                }
            },
            onDismiss = viewModel::dismissBatchWhisper,
            onConfigureModel = {
                refreshBatchPrepOnResume = true
                onOpenModelSettings()
            },
            onRequestLocalNetworkPermission = {
                refreshBatchPrepOnResume = true
                localNetwork.run(true) {
                    refreshBatchPrepOnResume = false
                    viewModel.prepareBatchWhisper(lastBatchSelectionMode)
                }
            },
        )
    }
}

@Composable
internal fun LibraryFilterPrefix(active: Boolean, modifier: Modifier = Modifier) {
    val tint = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(
            imageVector = Icons.Default.FilterList,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = stringResource(R.string.library_filter_prefix),
            style = MaterialTheme.typography.labelMedium,
            color = tint,
            maxLines = 1,
            softWrap = false,
        )
    }
}

internal fun filterSelectedCheckIcon(selected: Boolean): (@Composable () -> Unit)? =
    if (!selected) null else {
        { Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
    }

@Composable
private fun WorkContinueHintCard(
    trackTitle: String,
    positionMs: Long,
    durationMs: Long,
    onResume: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    Surface(
        onClick = onResume,
        interactionSource = interaction,
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .heightIn(min = 48.dp)
            .pressScale(interaction),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    Icons.Default.PlayCircle,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp),
                )
                Text(
                    text = stringResource(R.string.library_work_continue_title, trackTitle),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = formatDuration(positionMs),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.8f),
                    maxLines = 1,
                    softWrap = false,
                )
            }
            if (durationMs > 0L) {
                LinearProgressIndicator(
                    progress = { playbackProgress(positionMs, durationMs) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .padding(bottom = 6.dp)
                        .height(2.5.dp)
                        .clip(CircleShape),
                    trackColor = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.16f),
                    strokeCap = StrokeCap.Round,
                )
            }
        }
    }
}
