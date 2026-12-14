package com.nanahoshi.audioplayer.ui.library

import com.nanahoshi.audioplayer.playback.QueuePlayable
import com.nanahoshi.audioplayer.playback.PlaybackContextBuilder
import com.nanahoshi.audioplayer.playback.PlaybackIntent
import com.nanahoshi.audioplayer.text.resolveUserError
import com.nanahoshi.audioplayer.asmr.AsmrErrorKind
import com.nanahoshi.audioplayer.text.resolveNoUrl
import androidx.annotation.StringRes
import com.nanahoshi.audioplayer.R
import com.nanahoshi.audioplayer.data.SubtitleLibraryHit
import com.nanahoshi.audioplayer.text.TextRef
import com.nanahoshi.audioplayer.text.UserFacingException

import androidx.room.withTransaction
import com.nanahoshi.audioplayer.data.entryWorkKey
import com.nanahoshi.audioplayer.data.HiddenEntries
import com.nanahoshi.audioplayer.data.WorkEntryKind
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import android.app.Application
import android.content.Context
import com.nanahoshi.audioplayer.AppGraph
import android.net.Uri
import androidx.compose.foundation.lazy.LazyListState
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.nanahoshi.audioplayer.asmr.AsmrException
import com.nanahoshi.audioplayer.asmr.WorkFacts
import com.nanahoshi.audioplayer.bilibili.BilibiliException
import com.nanahoshi.audioplayer.data.BatchExternalPair
import com.nanahoshi.audioplayer.data.BindExternalResult
import com.nanahoshi.audioplayer.data.CacheCandidate
import com.nanahoshi.audioplayer.data.DeleteResult
import com.nanahoshi.audioplayer.data.DlsiteDownloadMode
import com.nanahoshi.audioplayer.data.FormatConflict
import com.nanahoshi.audioplayer.data.LibrarySort
import com.nanahoshi.audioplayer.data.db.ListeningProgressEntity
import com.nanahoshi.audioplayer.data.LocalAudio
import com.nanahoshi.audioplayer.data.PlayableResolution
import com.nanahoshi.audioplayer.data.localResumeAllowed
import com.nanahoshi.audioplayer.data.LocalRemoval
import com.nanahoshi.audioplayer.data.LocalRemovalPlan
import com.nanahoshi.audioplayer.data.SplitPreview
import com.nanahoshi.audioplayer.data.SplitTaskState
import com.nanahoshi.audioplayer.data.canonicalPath
import com.nanahoshi.audioplayer.data.findFormatConflicts
import com.nanahoshi.audioplayer.data.idsToDrop
import com.nanahoshi.audioplayer.data.TrackSource
import com.nanahoshi.audioplayer.data.WorkFill
import com.nanahoshi.audioplayer.data.isSubtitleFile
import com.nanahoshi.audioplayer.data.loadWorkSubtitleCatalog
import com.nanahoshi.audioplayer.data.localRemoval
import com.nanahoshi.audioplayer.data.resolveLibraryFileSource
import com.nanahoshi.audioplayer.data.sortedForLibrary
import com.nanahoshi.audioplayer.data.db.FolderEntity
import com.nanahoshi.audioplayer.data.db.LibraryFileEntity
import com.nanahoshi.audioplayer.data.db.TrackEntity
import com.nanahoshi.audioplayer.data.db.TrackSubtitleBindingEntity
import com.nanahoshi.audioplayer.graph
import com.nanahoshi.audioplayer.japaneseasmr.JaChapterResolver
import com.nanahoshi.audioplayer.playback.SubtitleCandidateEntry
import com.nanahoshi.audioplayer.playback.WorkSubtitleCandidate
import com.nanahoshi.audioplayer.playback.nearestSubtitleWorkRoot
import com.nanahoshi.audioplayer.playback.pickSubtitleName
import com.nanahoshi.audioplayer.ui.components.ChapterSplitUiController
import com.nanahoshi.audioplayer.ui.components.SelectionState
import com.nanahoshi.audioplayer.ui.components.SubtitlePickerActions
import com.nanahoshi.audioplayer.ui.components.subtitlePickerActions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class ContinueTargetKind { WORK, FOLDER, BILIBILI_VIDEO }

internal val FolderEntity.continueKind: ContinueTargetKind
    get() = when {
        !biliBvid.isNullOrBlank() -> ContinueTargetKind.BILIBILI_VIDEO
        !asmrSourceId.isNullOrBlank() -> ContinueTargetKind.WORK
        else -> ContinueTargetKind.FOLDER
    }

data class ContinueListeningWorkUi(
    val folderId: Long, val workKey: String, val targetKind: ContinueTargetKind, val title: String, val coverUri: String?,
    val trackTitle: String, val positionMs: Long, val durationMs: Long,
)

data class WorkContinueHintUi(
    val folderId: Long?, val trackId: Long?, val contentKey: String,
    val trackTitle: String, val positionMs: Long, val durationMs: Long,
)

private data class IndexedAudio(val root: FolderEntity, val track: TrackEntity, val workKey: String)

private data class ListeningState(
    val recent: List<ListeningMatch> = emptyList(),
    val current: ListeningMatch? = null,
    val lastFolderId: Long? = null,
)

private data class ListeningMatch(
    val root: FolderEntity, val track: TrackEntity, val progress: ListeningProgressEntity,
)

@OptIn(ExperimentalCoroutinesApi::class)
class LibraryViewModel(app: Application) : AndroidViewModel(app) {
    private val graph = app.graph()

    suspend fun searchLibrarySubtitles(query: String, workFolderId: Long? = null): List<SubtitleLibraryHit> =
        graph.subtitleSearch.search(query, workFolderId)

    fun jumpToSubtitleHit(hit: SubtitleLibraryHit) {
        graph.launchGuarded(viewModelScope, R.string.player_subtitle_search_unavailable) {
            if (!graph.subtitleSearch.jumpToHit(hit)) graph.show(R.string.player_subtitle_search_unavailable)
        }
    }

    private val appContext = app.applicationContext
    private val batchWhisper = LibraryBatchWhisper(graph, appContext)
    val removalPolicy = graph.library.observeAllFolders().map {
        com.nanahoshi.audioplayer.data.LibraryRemovalPolicy(it)
    }.stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.WhileSubscribed(5000), null)
    val currentFolderId = MutableStateFlow<Long?>(null)
    val pendingLibraryFolder = graph.pendingLibraryFolder.asStateFlow()
    fun consumePendingLibraryFolder(request: com.nanahoshi.audioplayer.PendingLibraryFolder) {
        if (graph.pendingLibraryFolder.compareAndSet(request, null)) {
            goToFolder(request.folderId)
        }
    }
    private val listStates = mutableMapOf<LibraryListKey, LazyListState>()

    internal fun listState(key: LibraryListKey): LazyListState =
        listStates.getOrPut(key) { LazyListState() }

    internal fun workListState(folderId: Long?): LazyListState =
        listState(LibraryListKey(folderId, LibrarySourceFilter.ALL, isSearching = false))

    private fun resetFolderScroll(folderId: Long) {
        listStates.remove(LibraryListKey(folderId, LibrarySourceFilter.ALL, isSearching = false))
    }

    val currentFolder = currentFolderId.flatMapLatest { id ->
        if (id == null) kotlinx.coroutines.flow.flowOf(null) else graph.library.observeFolder(id)
    }
    val sort = graph.librarySort.sort
    val playlists = graph.library.observePlaylists()
    val sourceFilter = MutableStateFlow(LibrarySourceFilter.ALL)
    val searchQuery = MutableStateFlow("")
    val onlineRjSuggestion: StateFlow<String?> = combine(searchQuery, currentFolderId, ::onlineLookupSuggestion)
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val workFileSource = MutableStateFlow<TrackSource?>(null)
    val workSources = MutableStateFlow<List<TrackSource>>(emptyList())
    val workRootId = MutableStateFlow<Long?>(null)
    private val listeningSharing = SharingStarted.WhileSubscribed(5_000, replayExpirationMillis = 0)
    private val listeningState = graph.privacyPreferences.resumeProgressEnabled.flatMapLatest { enabled ->
        if (!enabled) return@flatMapLatest flowOf(ListeningState())
        // Build the identity index on library changes, not on each five-second checkpoint.
        val index = combine(graph.library.observeTracks(), graph.library.observeAllFolders()) { tracks, folders ->
            val byId = folders.associateBy { it.id }
            val identities = graph.contentResolver.resolveTracks(tracks)
            tracks.mapNotNull { track ->
                val identity = identities[track.id] ?: return@mapNotNull null
                val folder = byId[track.folderId] ?: return@mapNotNull null
                val seen = mutableSetOf<Long>()
                val root = generateSequence(folder) { byId[it.parentId] }.takeWhile { seen.add(it.id) }
                    .firstOrNull { it.asmrSourceId != null || it.biliBvid != null } ?: folder
                identity.contentKey to IndexedAudio(root, track, identity.workKey)
            }.groupBy({ it.first }, { it.second })
        }
        val changes = graph.db.invalidationTracker.createFlow("listening_progress", "work_listening_prefs")
        combine(index, changes, workRootId, workFileSource) { tracks, _, root, source ->
            fun match(progress: ListeningProgressEntity): ListeningMatch? {
                val matches = tracks[progress.contentKey] ?: return null
                val item = matches.firstOrNull { it.track.id == progress.trackId } ?: matches.singleOrNull() ?: return null
                return ListeningMatch(item.root, item.track, progress)
            }
            // Skip detached rows without loading the entire history in the usual case.
            val repository = graph.listeningProgress
            var limit = 3
            var recent: List<ListeningMatch>
            do {
                val rows = repository.continueListeningWorks(limit)
                recent = rows.mapNotNull(::match).distinctBy { it.root.id }.take(3)
                if (rows.size < limit || limit == Int.MAX_VALUE) break
                limit = (limit * 2L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            } while (recent.size < 3 && tracks.isNotEmpty())
            if (root == null) return@combine ListeningState(recent)
            val candidates = tracks.values.asSequence().flatten()
                .filter { it.root.id == root && (source == null || it.track.source == source) }.toList()
            val latest = candidates.map { it.workKey }.distinct().mapNotNull { repository.workListeningHint(it) }
                .maxByOrNull { it.lastPlayedAtMs }
            val current = latest?.takeIf { !it.completed && it.positionMs > 0 }?.let(::match)
                ?.takeIf { it.root.id == root }
            val last = latest?.let { repository.workPref(it.workKey)?.lastFolderId }
                ?.takeIf { id -> candidates.any { it.track.folderId == id } }
            ListeningState(recent, current, last ?: current?.track?.folderId)
        }
    }.flowOn(Dispatchers.IO).stateIn(viewModelScope, listeningSharing, ListeningState())

    val continueListeningWorks: StateFlow<List<ContinueListeningWorkUi>> = listeningState.map { state ->
        state.recent.map { (root, track, progress) ->
            ContinueListeningWorkUi(root.id, progress.workKey, root.continueKind, root.name, root.coverUri ?: track.coverUri,
                track.title, progress.positionMs, progress.durationMs)
        }
    }.stateIn(viewModelScope, listeningSharing, emptyList())

    val workContinueHint: StateFlow<WorkContinueHintUi?> = listeningState.map { state ->
        val match = state.current
        match?.run {
            WorkContinueHintUi(track.folderId, track.id, progress.contentKey, track.title,
                progress.positionMs, progress.durationMs)
        }
    }.stateIn(viewModelScope, listeningSharing, null)

    val workLastFolderId: StateFlow<Long?> = listeningState.map { it.lastFolderId }
        .stateIn(viewModelScope, listeningSharing, null)

    fun resumeContinueListeningWork(item: ContinueListeningWorkUi) {
        resumeMatch(listeningState.value.recent.firstOrNull {
            it.root.id == item.folderId && it.progress.workKey == item.workKey
        })
    }

    fun resumeCurrentWork() {
        resumeMatch(listeningState.value.current?.takeIf { it.root.id == workRootId.value })
    }

    private fun resumeMatch(match: ListeningMatch?) {
        fun unavailable() { graph.show(R.string.player_error_missing_audio_address) }
        if (match == null) return unavailable()
        val revision = graph.player.reserveSelectionRevision()
        fun unavailableIfCurrent() {
            if (graph.player.isSelectionRevisionCurrent(revision)) unavailable()
        }
        viewModelScope.launch {
            val track = graph.library.track(match.track.id) ?: return@launch unavailableIfCurrent()
            val progress = graph.listeningProgress.workListeningHint(match.progress.workKey) ?: return@launch
            if (progress.completed || progress.contentKey != match.progress.contentKey) return@launch
            val valid = withContext(Dispatchers.IO) {
                val id = graph.contentResolver.resolveTracks(listOf(track))[track.id] ?: return@withContext false
                if (id.contentKey != progress.contentKey ||
                    !localResumeAllowed(track.source, track.localUri) { LocalAudio.hasStoredCopy(appContext, it) }
                ) return@withContext false
                when (val resolved = graph.contentResolver.resolvePlayable(id)) {
                    is PlayableResolution.Saved -> resolved.track.id == track.id
                    is PlayableResolution.Offline -> LocalAudio.hasStoredCopy(appContext, resolved.uri)
                    is PlayableResolution.Remote -> true
                    PlayableResolution.Unavailable -> false
                }
            }
            if (!valid) return@launch unavailableIfCurrent()
            val siblings = graph.library.tracksIn(track.folderId)
            val intent = when (match.root.continueKind) {
                ContinueTargetKind.BILIBILI_VIDEO -> {
                    val parts = playableTracks(siblings.filter { it.bvid == match.root.biliBvid })
                        .sortedWith(compareBy({ it.page ?: Int.MAX_VALUE }, { it.id }))
                    PlaybackContextBuilder.tracks(parts, parts.indexOfFirst { it.id == track.id })
                }
                ContinueTargetKind.WORK -> folderContext(track, siblings, track.source, match.root.id)
                ContinueTargetKind.FOLDER -> folderContext(track, siblings, null, null)
            } ?: return@launch if (offlineOnly.value) Unit else unavailableIfCurrent()
            if (graph.privacyPreferences.resumeProgressEnabled.value) {
                graph.player.dispatch(intent.copy(explicitPositionMs = progress.positionMs), selectionRevision = revision)
            }
        }
    }

    internal val workLocation = MutableStateFlow<WorkFolderLocation?>(null)
    internal val workMissing = MutableStateFlow(false)
    private var openedWorkId: Long? = null
    val showSubtitleFiles = graph.librarySort.showSubtitleFiles
    private var workPathJob: Job? = null
    val showHiddenEntries = MutableStateFlow(false)
    internal val hiddenWorkEntries = workRootId.flatMapLatest { root ->
        if (root == null) flowOf(HiddenEntries()) else graph.hiddenEntries.observe(root)
    }

    fun toggleHiddenEntries() { showHiddenEntries.value = !showHiddenEntries.value }

    fun setEntryHidden(kind: WorkEntryKind, id: Long, hidden: Boolean) {
        val root = workLocation.value?.path?.first()?.id ?: return
        launch {
            if (!graph.hiddenEntries.setHidden(root, kind, id, hidden)) graph.show(R.string.library_operation_failed)
        }
    }

    internal val workDefaultFolderId: StateFlow<Long?> = combine(
        workRootId,
        workFileSource,
        graph.db.invalidationTracker.createFlow("work_listening_prefs", "folders", "hidden_work_entries"),
    ) { rootId, source, _ -> rootId to source }
        .mapLatest { (rootId, source) ->
            if (rootId == null) return@mapLatest null
            withContext(Dispatchers.IO) {
                val root = graph.library.folder(rootId) ?: return@withContext null
                val pref = graph.listeningProgress.workPref(root.entryWorkKey()) ?: return@withContext null
                if (pref.defaultFolderId == null && pref.defaultFolderKey == null) return@withContext null
                val tree = graph.hiddenEntries.index(rootId)
                    ?: return@withContext pref.defaultFolderId?.takeIf { it != rootId }
                val hidden = graph.hiddenEntries.snapshot(rootId)
                val path = tree.defaultPath(pref, source, hidden)
                path.lastOrNull()?.id?.takeIf { it != rootId }
            }
        }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    fun setDefaultListeningFolder() = changeDefault(false)
    fun clearDefaultListeningFolder() = changeDefault(true)

    private fun changeDefault(clear: Boolean) {
        val location = workLocation.value ?: return
        launch {
            var updated: Int? = null
            graph.db.withTransaction {
                val tree = graph.hiddenEntries.index(location.path.first().id) ?: return@withTransaction
                val id = location.request.folderId
                if (clear || id == location.path.first().id) {
                    graph.listeningProgress.clearDefaultFolder(tree.workKey)
                    updated = R.string.library_default_folder_cleared
                } else if (tree.key(WorkEntryKind.FOLDER, id) != null && tree.paths[id]?.map { it.id } == location.request.pathIds) {
                    graph.listeningProgress.setDefaultFolder(tree.workKey, id, tree.folders.getValue(id))
                    updated = R.string.library_default_folder_set
                } else {
                    graph.show(R.string.library_operation_failed)
                }
            }
            updated?.let(graph::show)
        }
    }

    private suspend fun initialDirectory(rootId: Long) {
        val current = workLocation.value ?: return
        if (current.request.folderId != rootId || current.path.size != 1) return
        val source = current.request.source
        val (path, fallback) = graph.db.withTransaction {
            val pref = graph.listeningProgress.workPref(current.path.first().entryWorkKey())
            if (pref?.defaultFolderId == null && pref?.defaultFolderKey == null) return@withTransaction current.path to false
            val tree = graph.hiddenEntries.index(rootId) ?: return@withTransaction current.path to true
            val hidden = tree.hidden(graph.db.history().hiddenEntries(tree.workKey))
            val path = tree.defaultPath(pref, source, hidden)
            val valid = graph.library.originalContentsByFolder()
            val visible = path.zipWithNext().all { (parent, child) ->
                child.contentSource != TrackSource.DLSITE.name || valid[parent.id]?.folders?.contains(child.id) != false
            }
            if (!visible) current.path to true else path to (path.size == 1)
        }
        if (workLocation.value?.request !== current.request) return
        val next = WorkFolderLocation(path, WorkFolderRequest(path.map { it.id }, source, forward = !fallback))
        updateWorkLocation(next)
        passForward(next)
    }

    // Consume once per explicit entry, never on later Room invalidations or Back.
    private suspend fun passForward(start: WorkFolderLocation) {
        var current = start
        while (current.request.forward && workLocation.value?.request === current.request) {
            val request = current.request
            // Inspect the actual level, not just the filtered projection.
            val listing = graph.library.observeFolderListing(
                request.folderId, LibrarySort.NAME, request.source, showSubtitleFiles.value,
            ).first()
            if (workLocation.value?.request !== request) return
            val next = current.passThroughSingleChild(listing, loaded = true)
            if (next === current) return
            if (!showHiddenEntries.value && next.request.folderId in graph.hiddenEntries.snapshot(request.pathIds.first()).folders) return
            if (workLocation.value?.request !== request) return
            updateWorkLocation(next)
            current = next
        }
    }

    val offlineOnly = graph.libraryOfflineOnly
    val withSubtitlesOnly = graph.libraryWithSubtitlesOnly
    fun toggleOfflineOnly() = setOfflineOnly(!offlineOnly.value)
    fun setOfflineOnly(enabled: Boolean) { offlineOnly.value = enabled }
    fun toggleWithSubtitlesOnly() = setWithSubtitlesOnly(!withSubtitlesOnly.value)
    fun setWithSubtitlesOnly(enabled: Boolean) { withSubtitlesOnly.value = enabled }
    fun clearExtraFilters() {
        setOfflineOnly(false)
        setWithSubtitlesOnly(false)
    }

    private val extras = libraryFilterFlags(offlineOnly, withSubtitlesOnly)

    internal val workListing = combine(
        workLocation.map { it?.request }.distinctUntilChanged(),
        showSubtitleFiles,
    ) { request, showSubtitles -> request to showSubtitles }
        .flatMapLatest { (request, showSubtitles) ->
            if (request == null) emptyFlow()
            else graph.library.observeFolderListing(
                folderId = request.folderId,
                sort = LibrarySort.NAME,
                source = request.source,
                showSubtitleFiles = showSubtitles,
                hidden = showHiddenEntries.flatMapLatest { show ->
                    if (show) flowOf(HiddenEntries()) else hiddenWorkEntries
                },
                subtitleTrackIds = graph.observeWorkSubtitleTrackIds(request.folderId, request.source),
            ).combine(extras.flatMapLatest { (offline, subtitles) ->
                graph.libraryMatches(appContext, offline, subtitles, request.source)
            }) { list, matches -> LoadedWorkFolder(request, matches.apply(list)) }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    private val chapterResolver = JaChapterResolver(graph.db, context = appContext)
    private val splitCatalogUpdates = graph.db.invalidationTracker.createFlow(
        "japaneseasmr_posts",
        "japaneseasmr_media",
        "japaneseasmr_download_entries",
        "tracks",
    )
    val splittableTrackIds: StateFlow<Set<Long>> = combine(
        workLocation.map { it?.request }.distinctUntilChanged(),
        splitCatalogUpdates,
    ) { request, _ -> request }
        .mapLatest { request ->
            if (request == null) return@mapLatest emptySet()
            if (request.source != null && request.source != TrackSource.JAPANESE_ASMR) return@mapLatest emptySet()
            val candidates = graph.library.tracksIn(request.folderId).filter { track ->
                track.id > 0L &&
                    track.source == TrackSource.JAPANESE_ASMR &&
                    track.remoteUrl?.startsWith("japaneseasmr://file?") == true &&
                    LocalAudio.hasStoredCopy(appContext, track.localUri)
            }
            if (candidates.isEmpty()) return@mapLatest emptySet()
            candidates.mapNotNullTo(mutableSetOf()) { track ->
                track.id.takeIf { chapterResolver.resolve(track).size >= 2 }
            }
        }
        .flowOn(Dispatchers.IO)
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptySet())

    private val splitController = ChapterSplitUiController(graph, viewModelScope)
    val splitPreview: StateFlow<SplitPreview?> = splitController.preview
    val splitTaskState: StateFlow<SplitTaskState?> = splitController.taskState

    fun requestSplit(track: TrackEntity) = splitController.request(track)

    fun confirmSplit() = splitController.confirm()

    fun dismissSplitPreview() = splitController.dismissPreview()

    fun cancelSplit(taskId: String) = splitController.cancel(taskId)
    private val listingSort = combine(sort, workRootId) { global, root ->
        effectiveLibrarySort(global, root)
    }
    private var openJob: Job? = null
    private var sourceCheckJob: Job? = null
    private var openGeneration = 0
    internal val listing = combine(
        currentFolderId,
        sourceFilter,
        searchQuery,
        listingSort,
        workFileSource,
    ) { folderId, filter, query, sortMode, workSource ->
        LibraryRequest(libraryListKey(folderId, filter, query), query.trim(), sortMode, workSource)
    }.combine(extras) { request, (offline, subtitles) ->
        request.copy(listKey = request.listKey.copy(offlineOnly = offline, withSubtitlesOnly = subtitles))
    }.flatMapLatest { request ->
        val (folderId, filter, isSearching) = request.listKey
        when {
            isSearching -> acrossLibrary { folders, tracks, files ->
                val found = searchListing(request.query, request.sort, folders, tracks, files, folderId)
                applySearchSourceFilter(found, filter)
            }
            filter == LibrarySourceFilter.LOCAL -> combine(
                graph.library.observeChildFolders(folderId),
                graph.library.observeTracksIn(folderId),
                graph.library.observeFilesIn(folderId),
            ) { folders, tracks, files ->
                LibraryListing(
                    folders = folders
                        .filter { it.isOrdinaryFolder() }
                        .sortedForLibrary(request.sort),
                    entries = mixedEntries(
                        tracks.filter { it.source == TrackSource.LOCAL },
                        emptyList(),
                        request.sort,
                        files,
                    ),
                )
            }
            filter != LibrarySourceFilter.ALL -> acrossLibrary { folders, tracks, _ ->
                filteredListing(filter, request.sort, folders, tracks)
            }
            else -> graph.library.observeFolderListing(folderId, request.sort, request.workSource)
        }.combine(graph.libraryMatches(appContext, request.listKey.offlineOnly,
            request.listKey.withSubtitlesOnly, request.workSource)) { list, matches ->
            LoadedLibraryListing(request.listKey, matches.apply(list))
        }
    }
    val biliAuthors = graph.library.observeTracks().map { tracks ->
        tracks.filter { it.source == TrackSource.BILIBILI && it.folderId != null }
            .associate { it.folderId!! to it.artist.orEmpty() }
    }.stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.WhileSubscribed(5000), emptyMap())

    private val busyCounter = BusyCounter()
    val busy get() = busyCounter.busy
    private val trackSelection = SelectionState<Long>()
    private val folderSelection = SelectionState<Long>()
    private val fileSelection = SelectionState<Long>()
    val selectedTrackIds = trackSelection.flow
    val selectedFolderIds = folderSelection.flow
    val selectedFileIds = fileSelection.flow
    private val metaRequested = mutableSetOf<Long>()

    fun toggleSubtitleFiles() {
        val next = !showSubtitleFiles.value
        graph.librarySort.setShowSubtitleFiles(next)
        if (!next) {
            val visibleSubtitleIds = workListing.value?.listing?.entries.orEmpty()
                .mapNotNullTo(mutableSetOf()) { entry ->
                    (entry as? LibraryEntry.File)?.file?.takeIf { isSubtitleFile(it.name) }?.id
                }
            fileSelection.removeAll(visibleSubtitleIds)
        }
    }

    init {
        viewModelScope.launch {
            combine(workLocation, showSubtitleFiles, selectedFileIds) { location, show, ids ->
                if (location != null && !show) ids else emptySet()
            }.distinctUntilChanged().flatMapLatest { ids ->
                if (ids.isNotEmpty()) graph.library.observeAllFiles() else emptyFlow()
            }.collect { files ->
                if (workLocation.value != null && !showSubtitleFiles.value) {
                    val selected = fileSelection.ids
                    val hidden = files.filter { it.id in selected && isSubtitleFile(it.name) }.map { it.id }
                    fileSelection.removeAll(hidden)
                }
            }
        }
        viewModelScope.launch {
            combine(currentFolderId, currentFolder) { id, folder -> id to folder }.collect { (id, folder) ->
                if (workLocation.value != null) return@collect
                if (id == null) {
                    clearWorkSource()
                    return@collect
                }
                if (folder == null || folder.id != id) return@collect
                val inside = folder.asmrSourceId != null || folder.asmrWorkId != null
                if (!inside) clearWorkSource()
            }
        }
        viewModelScope.launch {
            val listings = workLocation.map { it == null }.distinctUntilChanged()
                .flatMapLatest { ordinary -> if (ordinary) listing else emptyFlow() }
            listings.collect { current ->
                current.prefetchMissingMeta { folder ->
                    if (!metaRequested.add(folder.id)) return@prefetchMissingMeta
                    viewModelScope.launch {
                        try {
                            graph.library.ensureWorkMeta(folder.id)
                        } catch (cancelled: CancellationException) {
                            metaRequested.remove(folder.id)
                            throw cancelled
                        } catch (_: Exception) {
                            // 失败后放回集合，下次列表刷新还能重试，否则作品标签会永久缺失。
                            metaRequested.remove(folder.id)
                        }
                    }
                }
            }
        }
    }

    suspend fun openInlineHitFolder(hit: InlineTrackHit): InlineHitDestination? {
        val destination = graph.db.withTransaction {
            val track = graph.db.tracks().getById(hit.track.id) ?: return@withTransaction null
            if (track.folderId != hit.folderId || track.source != hit.source) return@withTransaction null
            val folders = graph.db.folders().all().associateBy { it.id }
            val root = workRootOf(track.folderId, folders) ?: folders[track.folderId] ?: return@withTransaction null
            val target = InlineTrackHit(track, hit.workFolderId).destination(root)
            if (target is InlineHitDestination.Work) {
                val path = graph.hiddenEntries.index(root.id)?.paths?.get(target.targetFolderId)
                    ?: return@withTransaction null
                if (path.drop(1).any { it.contentSource != null && it.contentSource != target.source.name }) {
                    return@withTransaction null
                }
            }
            target
        }
        graph.pendingWorkDestination.set(destination as? InlineHitDestination.Work)
        return destination
    }

    fun consumePendingWorkDestination(folderId: Long): InlineHitDestination.Work? {
        val pending = graph.pendingWorkDestination.get()?.takeIf { it.workRootId == folderId } ?: return null
        return if (graph.pendingWorkDestination.compareAndSet(pending, null)) pending else null
    }

    fun openWork(folderId: Long) = openDestination(folderId, consumePendingWorkDestination(folderId))

    private fun openDestination(folderId: Long, hit: InlineHitDestination.Work?) {
        if (hit == null && openedWorkId == folderId) return
        batchWhisper.dismiss()
        openedWorkId = folderId
        showHiddenEntries.value = false
        workPathJob?.cancel()
        workMissing.value = false
        workPathJob = viewModelScope.launch {
            val folder = graph.library.folder(folderId)
            if (folder == null) {
                markWorkMissing()
                return@launch
            }
            if (hit == null) {
                workLocation.value = WorkFolderLocation(listOf(folder))
                openFolder(folder)
            } else {
                openJob?.cancel()
                sourceCheckJob?.cancel()
                openGeneration++
                val location = graph.db.withTransaction {
                    val tree = graph.hiddenEntries.index(folderId) ?: return@withTransaction null
                    val track = graph.db.tracks().getById(hit.trackId) ?: return@withTransaction null
                    val path = tree.paths[hit.targetFolderId] ?: return@withTransaction null
                    if (folder.asmrSourceId == null || track.folderId != hit.targetFolderId || track.source != hit.source ||
                        path.drop(1).any { it.contentSource != null && it.contentSource != hit.source.name }) {
                        return@withTransaction null
                    }
                    val hidden = track.id in tree.hidden(graph.db.history().hiddenEntries(tree.workKey)).tracks
                    Triple(WorkFolderLocation(path, WorkFolderRequest(path.map { it.id }, hit.source)),
                        hidden, (tree.tracks.values.map { it.source } + hit.source).distinct())
                } ?: return@launch markWorkMissing()
                val (destination, showHidden, sources) = location
                workRootId.value = folderId
                workSources.value = sources
                showHiddenEntries.value = showHidden
                updateWorkLocation(destination)
            }
            workLocation.map { it?.request }.distinctUntilChanged()
                .flatMapLatest { request ->
                    if (request == null) emptyFlow() else graph.library.observeWorkPath(request)
                }.collect { (request, path) ->
                    val location = workLocation.value ?: return@collect
                    if (location.request !== request) return@collect
                    if (path.isEmpty()) markWorkMissing()
                    else updateWorkLocation(location.move(path))
                }
        }
    }

    private fun markWorkMissing() {
        openJob?.cancel()
        openGeneration += 1
        workMissing.value = true
        workLocation.value = null
        currentFolderId.value = null
        clearSelection()
        clearWorkSource()
    }

    private fun updateWorkLocation(location: WorkFolderLocation) {
        if (workLocation.value?.request !== location.request) {
            currentFolderId.value = location.request.folderId
            workFileSource.value = location.request.source
            clearSelection()
        }
        workLocation.value = location
    }

    internal fun openWorkFolder(request: WorkFolderRequest?, folder: FolderEntity) {
        val location = workLocation.value ?: return
        if (location.request !== request) return
        val next = location.enter(folder)
        if (next === location) return
        resetFolderScroll(folder.id)
        updateWorkLocation(next)
        launch { passForward(next) }
    }

    internal fun goToWorkAncestor(folderId: Long) {
        val location = workLocation.value ?: return
        updateWorkLocation(location.ancestor(folderId))
    }

    internal fun upInWork(): Boolean {
        val path = workLocation.value?.path ?: return false
        val parent = path.getOrNull(path.lastIndex - 1) ?: return false
        goToWorkAncestor(parent.id)
        return true
    }

    fun openFolder(folder: FolderEntity) {
        resetFolderScroll(folder.id)
        searchQuery.value = ""
        currentFolderId.value = folder.id
        clearSelection()
        openJob?.cancel()
        openGeneration += 1
        val generation = openGeneration
        val initialRequest = workLocation.value?.request
        val work = !folder.asmrSourceId.isNullOrBlank()
        if (work) {
            sourceCheckJob?.cancel()
            workRootId.value = folder.id
            workFileSource.value = null
            workSources.value = emptyList()
        } else if (folder.asmrWorkId == null) {
            sourceCheckJob?.cancel()
            workRootId.value = null
            workFileSource.value = null
            workSources.value = emptyList()
        }
        openJob = viewModelScope.launch {
            if (work) busyCounter.begin()
            try {
                graph.library.ensureWorkMeta(folder.id)
                if (work && graph.library.ensureWorkFiles(folder.id) == WorkFill.EMPTY) {
                    graph.show(R.string.library_work_files_not_found)
                }
                if (work && generation == openGeneration && workRootId.value == folder.id) {
                    applyWorkSources(folder.id, initialRequest)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                graph.showError(failure, R.string.library_work_files_not_found)
            } finally {
                if (work) busyCounter.end()
            }
        }
    }

    fun useWorkSource(source: TrackSource) {
        val location = workLocation.value ?: return
        if (location.request.source == source) return
        val root = location.path.first()
        resetFolderScroll(root.id)
        updateWorkLocation(location.move(listOf(root), source))
        openJob?.cancel()
        sourceCheckJob?.cancel()
        openGeneration += 1
        openJob = viewModelScope.launch {
            busyCounter.begin()
            try {
                val fill = graph.library.ensureWorkSource(root.id, source)
                if (fill == WorkFill.EMPTY) {
                    graph.show(
                        if (source == TrackSource.DLSITE) R.string.library_purchased_files_unavailable
                        else R.string.library_work_files_not_found,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if ((failure as? AsmrException)?.kind == AsmrErrorKind.NOT_FOUND) {
                    graph.show(R.string.library_asmr_not_listed)
                } else {
                    graph.showError(failure, R.string.library_work_files_not_found)
                }
            } finally {
                busyCounter.end()
            }
        }
    }

    private suspend fun applyWorkSources(folderId: Long, initialRequest: WorkFolderRequest?) {
        val sources = graph.library.prepareWorkSources(folderId) ?: return
        val choices = buildList {
            if (sources.hasPlay || sources.purchased == true) add(TrackSource.DLSITE)
            if (sources.hasAsmr) add(TrackSource.ASMR)
            if (sources.hasJapaneseAsmr) add(TrackSource.JAPANESE_ASMR)
        }
        val default = when {
            sources.hasPlay -> TrackSource.DLSITE
            sources.hasAsmr -> TrackSource.ASMR
            sources.hasJapaneseAsmr -> TrackSource.JAPANESE_ASMR
            else -> null
        }
        val untouched = initialRequest != null && workLocation.value?.request === initialRequest
        if (default != null) showWorkSources(default, choices)
        if (untouched) initialDirectory(folderId)
        if (sources.hasPlay || sources.purchased != null) return
        // 购买状态在后台确认，保持当前来源。
        sourceCheckJob = viewModelScope.launch {
            val purchased = graph.library.checkPurchased(folderId)
            if (purchased && workRootId.value == folderId) {
                workSources.value = (listOf(TrackSource.DLSITE) + workSources.value).distinct()
            }
        }
    }

    private fun showWorkSources(defaultSource: TrackSource, choices: List<TrackSource>) {
        val location = workLocation.value
        if (location != null) {
            val folderSource = location.path.last().contentSource
            val source = location.request.source?.takeIf { it in choices } ?: if (location.path.size == 1) defaultSource else when (folderSource) {
                TrackSource.ASMR.name -> TrackSource.ASMR
                TrackSource.DLSITE.name -> TrackSource.DLSITE
                TrackSource.JAPANESE_ASMR.name -> TrackSource.JAPANESE_ASMR
                else -> defaultSource
            }
            updateWorkLocation(location.move(location.path, source))
        } else if (workFileSource.value != defaultSource) {
            workFileSource.value = defaultSource
            clearSelection()
        }
        workSources.value = choices
    }

    fun setSourceFilter(filter: LibrarySourceFilter) {
        sourceFilter.value = filter
        clearSelection()
        if (filter == LibrarySourceFilter.LOCAL) leaveOnlineWork()
    }

    private fun leaveOnlineWork() {
        viewModelScope.launch {
            var id = currentFolderId.value
            while (id != null) {
                val folder = graph.library.folder(id) ?: break
                if (folder.asmrSourceId == null && folder.asmrWorkId == null) break
                id = folder.parentId
            }
            if (currentFolderId.value != id) currentFolderId.value = id
        }
    }

    fun updateSearch(text: String) {
        searchQuery.value = text
        clearSelection()
    }

    fun up() {
        val id = currentFolderId.value ?: return
        openJob?.cancel()
        openGeneration += 1
        viewModelScope.launch {
            currentFolderId.value = graph.library.folder(id)?.parentId
            clearSelection()
        }
    }

    fun goToFolder(targetFolderId: Long?) {
        searchQuery.value = ""
        if (currentFolderId.value == targetFolderId) return
        openJob?.cancel()
        sourceCheckJob?.cancel()
        openGeneration += 1
        clearSelection()
        if (targetFolderId == null) {
            clearWorkSource()
            currentFolderId.value = null
            return
        }
        viewModelScope.launch {
            val target = graph.library.folder(targetFolderId)
            if (target == null) {
                clearWorkSource()
                currentFolderId.value = null
            } else {
                openFolder(target)
            }
        }
    }

    private fun clearWorkSource() {
        sourceCheckJob?.cancel()
        workRootId.value = null
        workFileSource.value = null
        workSources.value = emptyList()
    }

    fun importFile(uri: Uri, play: Boolean) {
        val revision = if (play) graph.player.reserveSelectionRevision() else null
        launch {
            val track = graph.library.importFile(uri, currentFolderId.value)
            if (play) {
                graph.player.dispatch(PlaybackIntent.PlaySingleNext(QueuePlayable.Saved(track)), selectionRevision = revision)
            } else graph.show(R.string.library_imported)
        }
    }

    fun importFolder(uri: Uri, keepStructure: Boolean) = launch {
        val count = graph.library.importTree(uri, currentFolderId.value, keepStructure)
        if (count == 0) graph.show(R.string.library_folder_no_audio)
        else graph.show(R.string.library_imported_count, count)
    }

    fun recognizeFolder(folderId: Long, input: String) = launch {
        graph.messages.value = graph.library.recognizeLocalFolder(folderId, input)
    }

    fun recognizeIntoWork(folderId: Long, tree: Uri) = launch {
        graph.messages.value = graph.library.recognizeLocalTree(folderId, tree, workFileSource.value)
    }

    fun downloadTrack(track: TrackEntity) = launch {
        val count = downloadTracks(listOf(track), skipSplits = false) ?: return@launch
        if (count == 0) graph.show(R.string.library_already_local_or_downloading)
        else graph.show(R.string.library_added_download_count, count)
    }

    fun downloadSelection() = launch {
        val plan = selectionPlan()
        val count = downloadTracks(plan.downloadable) ?: return@launch
        clearSelection()
        val skipped = plan.skipped + plan.tracks.size - plan.downloadable.size
        if (skipped > 0) graph.show(R.string.library_selection_summary, plan.downloadable.size, skipped)
        else if (count == 0) graph.show(R.string.library_no_audio_to_download)
        else graph.show(R.string.library_added_download_count, count)
    }

    private suspend fun downloadTracks(tracks: List<TrackEntity>, skipSplits: Boolean = true) =
        enqueueLibraryDownloads(graph, appContext, tracks, skipSplits)

    internal data class AudioSelection(val tracks: Set<Long>, val folders: Set<Long>, val source: TrackSource?)

    internal val hasSelectedAudio = combine(
        selectedTrackIds, selectedFolderIds, workFileSource, ::AudioSelection,
    ).flatMapLatest { selection ->
        if (selection.tracks.isEmpty() && selection.folders.isEmpty()) flowOf(null)
        else graph.library.observeLocalRemovalTracks(selection.tracks, selection.folders, selection.source)
            .map { tracks -> selection.takeIf { tracks.isNotEmpty() } }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    internal fun canInteractWithWorkFile(request: WorkFolderRequest?, file: LibraryFileEntity): Boolean =
        request != null && workLocation.value?.request === request && (showSubtitleFiles.value || !isSubtitleFile(file.name))

    internal data class LocalRemovalSelection(
        val tracks: Set<Long>,
        val folders: Set<Long>,
        val files: Set<Long>,
        val source: TrackSource?,
    )

    internal val selectedLocalRemoval = combine(
        selectedTrackIds, selectedFolderIds, selectedFileIds, workFileSource, ::LocalRemovalSelection,
    ).flatMapLatest { selection ->
        if (selection.tracks.isEmpty() && selection.folders.isEmpty() && selection.files.isEmpty()) flowOf(null)
        else graph.library.observeLocalRemovalTargets(selection.tracks, selection.folders, selection.files, selection.source)
            .map { plan ->
                plan.takeIf { it.hasTargets }?.let { selection to it }
            }
    }.flowOn(Dispatchers.IO).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    internal data class PendingAudioDelete(
        val plan: LocalRemovalPlan,
        val audioCount: Int,
        val associationCount: Int,
        val otherFileCount: Int,
        val workSubtitleCount: Int,
        val generatedSubtitleCount: Int,
        val customSubtitleCount: Int,
    )

    internal val pendingAudioDelete = MutableStateFlow<PendingAudioDelete?>(null)

    fun deleteDownloadedTrack(track: TrackEntity) = launch {
        requestDeleteDownloaded(graph.library.localRemovalPlan(setOf(track.id), emptySet(), emptySet(), track.source))
    }

    fun deleteDownloadedFile(file: LibraryFileEntity) = launch {
        requestDeleteDownloaded(graph.library.localRemovalPlan(emptySet(), emptySet(), setOf(file.id), workFileSource.value))
    }

    internal fun deleteDownloadedSelection(selection: LocalRemovalSelection, plan: LocalRemovalPlan) = launch {
        if (selection != LocalRemovalSelection(selectedTrackIds.value, selectedFolderIds.value, selectedFileIds.value, workFileSource.value)) return@launch
        clearSelection()
        requestDeleteDownloaded(plan)
    }

    private suspend fun requestDeleteDownloaded(plan: LocalRemovalPlan) {
        if (!plan.hasTargets) return
        val downloadGroups = plan.audioDownloads.groupBy { it.localUri?.let(::canonicalPath) ?: "id:${it.id}" }
        val audioCount = downloadGroups.size
        val associationCount = plan.audioAssociations.distinctBy { it.id }.size
        val otherFileCount = plan.otherFiles.distinctBy { it.localUri?.let(::canonicalPath) ?: "id:${it.id}" }.size
        val workSubtitleCount = plan.subtitleFiles.distinctBy { it.localUri?.let(::canonicalPath) ?: "id:${it.id}" }.size
        val generatedSubtitleCount = downloadGroups.values.count { tracks ->
            tracks.any { graph.subtitles.hasRemovableSubtitlesForTrack(it) }
        }
        val customSubtitleCount = plan.customSubtitlePaths.distinct().size
        val showDialog = generatedSubtitleCount > 0 ||
            workSubtitleCount > 0 ||
            customSubtitleCount > 0 ||
            otherFileCount > 0 ||
            (audioCount > 0 && associationCount > 0)
        if (showDialog) {
            pendingAudioDelete.value = PendingAudioDelete(
                plan = plan,
                audioCount = audioCount,
                associationCount = associationCount,
                otherFileCount = otherFileCount,
                workSubtitleCount = workSubtitleCount,
                generatedSubtitleCount = generatedSubtitleCount,
                customSubtitleCount = customSubtitleCount,
            )
        } else {
            applyLocalRemoval(plan, deleteSubtitles = true)
        }
    }

    fun confirmAudioDelete(deleteSubtitles: Boolean) {
        val pending = pendingAudioDelete.value ?: return
        pendingAudioDelete.value = null
        launch { applyLocalRemoval(pending.plan, deleteSubtitles) }
    }

    private suspend fun applyLocalRemoval(plan: LocalRemovalPlan, deleteSubtitles: Boolean) {
        val result = graph.downloads.deleteLocalTargets(plan, deleteSubtitles, graph.subtitleBindings)
        graph.show(deleteDownloadedNotice(result))
    }

    fun cancelAudioDelete() {
        pendingAudioDelete.value = null
    }

    private val cacheFlow = LibraryCacheFlow(graph, appContext, viewModelScope, { workFileSource.value }, { workLocation.value })
    val cachePrompt get() = cacheFlow.cachePrompt

    fun answerCache(answer: Any?) = cacheFlow.answerCache(answer)

    fun cancelCacheWait(prompt: CachePrompt.JapaneseWaiting) = cacheFlow.cancelCacheWait(prompt)

    fun cacheFolder(folderId: Long) = cacheFlow.cacheFolder(folderId)

    fun refreshJapaneseArticles(rootId: Long) = cacheFlow.refreshJapaneseArticles(rootId)


    fun createPlaylistAndAdd(name: String, track: TrackEntity? = null) = launch {
        val plan = if (track == null) selectionPlan() else LibrarySelectionPlan(listOf(track), 0)
        if (plan.tracks.isEmpty()) return@launch graph.show(R.string.library_no_audio_to_add)
        graph.library.createPlaylistAndAdd(name, plan.tracks.map { it.id })
        if (track == null) clearSelection()
        playlistNotice(plan)
    }

    fun addSelectionToPlaylist(playlistId: Long) = launch {
        val plan = selectionPlan()
        if (plan.tracks.isEmpty()) return@launch graph.show(R.string.library_no_audio_to_add)
        graph.library.addToPlaylist(playlistId, plan.tracks.map { it.id })
        clearSelection()
        playlistNotice(plan)
    }

    private fun playlistNotice(plan: LibrarySelectionPlan) {
        if (plan.skipped > 0) graph.show(R.string.library_selection_summary, plan.tracks.size, plan.skipped)
        else graph.show(R.string.library_added_playlist)
    }

    fun toggleSort() {
        graph.librarySort.toggle()
    }

    fun note(text: String) {
        graph.messages.value = text
    }

    fun deleteFile(id: Long) = launch {
        graph.library.deleteFile(id)
    }

    fun deleteTrack(id: Long) {
        graph.player.deleteTrack(id)
    }

    fun deleteFolder(id: Long) {
        graph.player.removeFromLibrary(emptyList(), listOf(id))
    }

    private val selectionParents = combine(
        selectedTrackIds,
        selectedFileIds,
        graph.library.observeTracks(),
        graph.library.observeAllFiles(),
    ) { tracks, files, allTracks, allFiles ->
        buildList {
            allTracks.forEach { if (it.id in tracks) add(it.folderId) }
            allFiles.forEach { if (it.id in files) add(it.folderId) }
        }
    }

    val canRemoveSelection = combine(
        removalPolicy,
        selectionParents,
        selectedFolderIds,
    ) { policy, parents, folders ->
        policy?.allows(parents, folders) == true
    }.stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.WhileSubscribed(5000), false)

    fun deleteSelection() {
        val tracks = selectedTrackIds.value.toList()
        val folders = selectedFolderIds.value.toList()
        val files = selectedFileIds.value.toList()
        clearSelection()
        graph.player.removeFromLibrary(tracks, folders, files)
    }

    fun beginSelection(trackId: Long? = null, folderId: Long? = null, fileId: Long? = null) {
        batchWhisper.dismiss()
        if (trackSelection.isEmpty && folderSelection.isEmpty && fileSelection.isEmpty) {
            trackSelection.replace(listOfNotNull(trackId).toSet())
            folderSelection.replace(listOfNotNull(folderId).toSet())
            fileSelection.replace(listOfNotNull(fileId).toSet())
        } else if (trackId != null) {
            toggleTrack(trackId)
        } else if (folderId != null) {
            toggleFolder(folderId)
        } else if (fileId != null) {
            toggleFile(fileId)
        }
    }

    fun toggleTrack(id: Long) {
        batchWhisper.dismiss()
        trackSelection.toggle(id)
    }

    fun toggleFolder(id: Long) {
        batchWhisper.dismiss()
        folderSelection.toggle(id)
    }

    fun toggleFile(id: Long) {
        batchWhisper.dismiss()
        fileSelection.toggle(id)
    }

    // Both ordinary navigation and work path/source changes clear selection here.
    fun clearSelection() {
        batchWhisper.dismiss()
        trackSelection.clear()
        folderSelection.clear()
        fileSelection.clear()
    }

    private suspend fun playableTracks(items: List<TrackEntity>) = playbackPlan(items, 0).items

    private suspend fun playbackPlan(items: List<TrackEntity>, selected: Int): OfflineQueue<TrackEntity> {
        if (!offlineOnly.value) return OfflineQueue(items, 0, selected)
        val result = withContext(Dispatchers.IO) {
            offlineQueue(items, selected) { track -> LocalAudio.hasStoredCopy(appContext, track.localUri) }
        }
        result.notice?.let { graph.show(it, result.skipped) }
        return result
    }

    fun playNextSelection() = enqueueSelection(true)
    fun appendSelection() = enqueueSelection(false)

    private fun enqueueSelection(next: Boolean) = launch {
        val plan = selectionPlan()
        clearSelection()
        if (plan.tracks.isEmpty()) {
            graph.show(R.string.library_no_audio_to_add)
            return@launch
        }
        val selected = if (withSubtitlesOnly.value) {
            val matches = graph.libraryMatches(appContext, false, true, workFileSource.value).first()
            plan.tracks.filter { matches.accepts(it.id) }
        } else plan.tracks
        if (selected.isEmpty()) {
            graph.show(R.string.library_no_audio_to_add)
            return@launch
        }
        val items = playableTracks(selected).map(QueuePlayable::Saved)
        if (items.isEmpty()) return@launch
        graph.player.dispatch(if (next) PlaybackIntent.InsertNext(items) else PlaybackIntent.AppendToQueue(items))
        val skipped = plan.skipped + plan.tracks.size - selected.size
        if (skipped > 0 && items.size == selected.size) {
            graph.show(R.string.library_selection_summary, items.size, skipped)
        }
    }

    fun playInlineHit(hit: InlineTrackHit) {
        val revision = graph.player.reserveSelectionRevision()
        viewModelScope.launch {
            if (hit.track.id in graph.hiddenEntries.snapshot(hit.workFolderId).tracks) {
                graph.show(R.string.library_no_audio_to_add)
                return@launch
            }
            if (playableTracks(listOf(hit.track)).isNotEmpty()) {
                graph.player.dispatch(PlaybackIntent.PlaySingleNext(QueuePlayable.Saved(hit.track)), revision)
            }
        }
    }

    fun play(track: TrackEntity, visibleTracks: List<TrackEntity> = emptyList()) {
        if (currentFolderId.value == null || track.folderId != currentFolderId.value || visibleTracks.isEmpty()) {
            val revision = graph.player.reserveSelectionRevision()
            viewModelScope.launch {
                if (playableTracks(listOf(track)).isNotEmpty()) {
                    graph.player.dispatch(PlaybackIntent.PlaySingleNext(QueuePlayable.Saved(track)), revision)
                }
            }
        } else playInWork(track, visibleTracks)
    }

    fun playInWork(track: TrackEntity, visibleTracks: List<TrackEntity>) {
        val source = workFileSource.value
        val revision = graph.player.reserveSelectionRevision()
        viewModelScope.launch {
            folderContext(track, visibleTracks, source, explicitHiddenClick = showHiddenEntries.value)?.let {
                graph.player.dispatch(it, selectionRevision = revision)
            }
        }
    }

    private suspend fun folderContext(
        track: TrackEntity,
        tracks: List<TrackEntity>,
        source: TrackSource?,
        root: Long? = workRootId.value,
        explicitHiddenClick: Boolean = false,
    ): PlaybackIntent.ReplaceContext? {
        val folder = track.folderId ?: return null
        val order = effectiveLibrarySort(sort.value, root)
        val splits = graph.db.jaChapterSplits().entriesInFolder(folder)
        val siblings = tracks.filter { it.folderId == folder }
        val hidden = root?.let { graph.hiddenEntries.snapshot(it) } ?: HiddenEntries()
        val excluded = hidden.excludedForClick(track.id, explicitHiddenClick)
        val visible = siblings.filter { it.id !in excluded && (source == null || it.source == source) }
        val selected = visible.indexOfFirst { it.id == track.id }
        if (selected < 0) return null
        val playable = playbackPlan(visible, selected)
        if (playable.startIndex < 0) return null
        return PlaybackContextBuilder.tracks(playable.items, playable.startIndex, order, source, splits)
    }

    fun playNext(track: TrackEntity) = launch {
        if (playableTracks(listOf(track)).isNotEmpty()) {
            graph.player.dispatch(PlaybackIntent.InsertNext(listOf(QueuePlayable.Saved(track))))
        }
    }

    fun append(track: TrackEntity) = launch {
        if (playableTracks(listOf(track)).isNotEmpty()) {
            graph.player.dispatch(PlaybackIntent.AppendToQueue(listOf(QueuePlayable.Saved(track))))
        }
    }

    suspend fun selectionPlan(): LibrarySelectionPlan {
        val selectedFolders = selectedFolderIds.value
        val selectedTracks = selectedTrackIds.value
        val files = selectedFileIds.value.size
        val source = workFileSource.value
        val tracks = graph.library.orderedSelection(
            currentFolderId.value, selectedFolders, selectedTracks,
            effectiveLibrarySort(graph.librarySort.sort.value, workRootId.value),
        )
        val folders = graph.library.allFolders()
        val byId = folders.associateBy { it.id }
        val roots = tracks.mapNotNull { workRootOf(it.folderId, byId)?.id }.distinct()
        val hidden = roots.flatMap { graph.hiddenEntries.snapshot(it).tracks }.toSet()
        return librarySelectionPlan(folders, tracks, selectedFolders, selectedTracks, source, files, hidden)
    }

    val batchSubtitlePrep = batchWhisper.summary

    fun prepareBatchWhisper(selection: Boolean) = launch {
        val request = workLocation.value?.request ?: return@launch
        val root = request.pathIds.first()
        batchWhisper.prepare(root, request.source) {
            directBatchTracks(
                request.folderId, request.source, effectiveLibrarySort(sort.value, root),
                if (selection) selectedTrackIds.value else null,
                if (selection) selectedFolderIds.value else emptySet(),
                graph.library::tracksIn,
            )
        }
    }

    fun dismissBatchWhisper() = batchWhisper.dismiss()

    fun confirmBatchWhisper(
        shown: BatchSubtitlePrepSummary,
        downloadConfirmed: Boolean = false,
        cloudUploadConfirmed: Boolean = false,
        dlsiteMode: DlsiteDownloadMode? = null,
    ) = launch {
        val count = batchWhisper.confirm(shown, downloadConfirmed, cloudUploadConfirmed, dlsiteMode) ?: return@launch
        graph.show(R.string.batch_whisper_result, count, shown.total - count)
    }

    private suspend fun selectedTracks() = selectionPlan().tracks

    fun showMessage(@StringRes id: Int) = graph.show(id)

    internal val subtitlePickerActions: SubtitlePickerActions = graph.subtitlePickerActions(viewModelScope)

    private val subtitleOps = LibrarySubtitleOps(graph, appContext, viewModelScope, { workFileSource.value }, { workRootId.value })

    internal suspend fun listWorkTracksForSubtitle(
        file: LibraryFileEntity,
    ): List<Pair<TrackEntity, TrackSubtitleBindingEntity?>> = subtitleOps.listWorkTracksForSubtitle(file)

    internal suspend fun bindSubtitleFileToTrack(file: LibraryFileEntity, track: TrackEntity) =
        subtitleOps.bindSubtitleFileToTrack(file, track)

    internal suspend fun loadBatchSubtitleSetup(currentFolderId: Long?): BatchSubtitleSetup =
        subtitleOps.loadBatchSubtitleSetup(currentFolderId)

    internal suspend fun commitBatchLibrarySubtitles(pairs: List<Pair<Long, Long>>) =
        subtitleOps.commitBatchLibrarySubtitles(pairs)

    internal suspend fun commitBatchExternalSubtitles(
        pairs: List<BatchExternalPair>,
        treeUri: Uri,
    ): BindExternalResult = subtitleOps.commitBatchExternalSubtitles(pairs, treeUri)

    internal suspend fun commitBatchExternalCopies(pairs: List<BatchExternalPair>): Int =
        subtitleOps.commitBatchExternalCopies(pairs)


    private fun acrossLibrary(
        block: (List<FolderEntity>, List<TrackEntity>, List<LibraryFileEntity>) -> LibraryListing,
    ) = combine(
        graph.library.observeAllFolders(),
        graph.library.observeTracks(),
        graph.library.observeAllFiles(),
        block,
    )

    private fun launch(block: suspend () -> Unit) {
        viewModelScope.launch {
            busyCounter.begin()
            try {
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: BilibiliException) {
                graph.showRaw(appContext.resolveNoUrl(error.userText, R.string.bilibili_error_read_failed))
            } catch (error: AsmrException) {
                graph.showRaw(appContext.resolveNoUrl(error.userText, R.string.library_refresh_failed))
            } catch (error: Exception) {
                graph.showError(error, R.string.library_operation_failed)
            } finally {
                busyCounter.end()
            }
        }
    }
}

internal inline fun LoadedLibraryListing.prefetchMissingMeta(fetch: (FolderEntity) -> Unit) {
    if (key.isSearching) return
    listing.folders.filter { it.asmrSourceId != null && it.workMeta.isNullOrBlank() }.forEach(fetch)
}

internal fun libraryFilterFlags(offlineOnly: StateFlow<Boolean>, withSubtitlesOnly: StateFlow<Boolean>) =
    combine(offlineOnly, withSubtitlesOnly) { offline, subtitles -> offline to subtitles }

internal suspend fun enqueueLibraryDownloads(
    graph: AppGraph,
    appContext: Context,
    tracks: List<TrackEntity>,
    skipSplits: Boolean = true,
): Int? {
    val dlsite = withContext(Dispatchers.IO) {
        tracks.filter { it.source == TrackSource.DLSITE && !LocalAudio.hasStoredCopy(appContext, it.localUri) }
    }
    if (dlsite.isEmpty()) return graph.downloads.enqueue(tracks, skipSplits = skipSplits)
    val works = linkedSetOf<String>()
    for (track in dlsite) {
        val workno = graph.downloads.requestWorkno(track) ?: throw UserFacingException(TextRef.Res(R.string.library_missing_work_id))
        works.add(workno)
    }
    val mode = graph.dlsiteDownloadRequests.choose(
        works.toList(),
        allowPartial = dlsite.all { !it.fileHash.isNullOrBlank() },
    ) ?: return null
    if (mode == DlsiteDownloadMode.PARTIAL) return graph.downloads.enqueue(tracks, skipSplits = skipSplits)
    return graph.downloads.enqueueWithDlsiteArchives(works, tracks)
}
