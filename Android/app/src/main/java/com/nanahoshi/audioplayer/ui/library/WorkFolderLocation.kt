package com.nanahoshi.audioplayer.ui.library

import com.nanahoshi.audioplayer.AppGraph
import com.nanahoshi.audioplayer.data.HiddenEntries
import com.nanahoshi.audioplayer.data.LibraryRepository
import com.nanahoshi.audioplayer.data.LibrarySort
import com.nanahoshi.audioplayer.data.TrackSource
import com.nanahoshi.audioplayer.data.db.FolderEntity
import com.nanahoshi.audioplayer.data.db.JaChapterSplitEntity
import com.nanahoshi.audioplayer.data.db.TrackEntity
import com.nanahoshi.audioplayer.data.isSubtitleFile
import com.nanahoshi.audioplayer.data.orderBySplitChapters
import com.nanahoshi.audioplayer.data.resolveLibraryFileSource
import com.nanahoshi.audioplayer.data.sortedForLibrary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

/** Each visit owns its results, including when the same directory is entered again. */
internal class WorkFolderRequest(val pathIds: List<Long>, val source: TrackSource?, val forward: Boolean = false) {
    val folderId: Long get() = pathIds.last()
}

internal data class LoadedWorkFolder(val request: WorkFolderRequest, val listing: LibraryListing)

internal data class WorkFolderLocation(
    val path: List<FolderEntity>,
    val request: WorkFolderRequest = WorkFolderRequest(path.map { it.id }, null),
) {
    fun enter(folder: FolderEntity): WorkFolderLocation =
        if (folder.parentId == request.folderId && folder.id !in request.pathIds)
            move(path + folder, forward = true) else this

    fun passThroughSingleChild(
        listing: LibraryListing, loaded: Boolean,
        visitedFolderIds: Set<Long> = request.pathIds.toSet(),
    ): WorkFolderLocation {
        if (!request.forward || !loaded || listing.entries.isNotEmpty() || listing.hiddenSubtitleCount != 0) return this
        val child = listing.folders.singleOrNull() ?: return this
        if (child.id in visitedFolderIds || child.asmrSourceId != null || child.biliBvid != null) return this
        val source = request.source?.name ?: path.last().contentSource
        if (path.last().contentSource?.let { it != source } == true) return this
        if (child.contentSource != null && child.contentSource != source) return this
        return enter(child)
    }

    fun ancestor(folderId: Long): WorkFolderLocation {
        val index = path.indexOfFirst { it.id == folderId }
        return if (index in 0 until path.lastIndex) move(path.take(index + 1)) else this
    }

    fun move(path: List<FolderEntity>, source: TrackSource? = request.source, forward: Boolean = false): WorkFolderLocation {
        val ids = path.map { it.id }
        val next = if (request.pathIds == ids && request.source == source) request
        else WorkFolderRequest(ids, source, forward)
        return WorkFolderLocation(path, next)
    }
}

internal fun LibraryRepository.observeWorkPath(request: WorkFolderRequest) =
    observeVisibleWorkPath(request.pathIds, request.source).map { request to it }

internal fun AppGraph.observeWorkSubtitleTrackIds(
    folderId: Long,
    source: TrackSource?,
): Flow<Set<Long>> = combine(
    db.invalidationTracker.createFlow(
        "folders",
        "tracks",
        "track_subtitles",
        "library_files",
        "whisper_jobs",
        "dlsite_original_entries",
        "japaneseasmr_download_entries",
        "japaneseasmr_chapter_splits",
    ),
    subtitleDisplay.crossSourceFallback,
    subtitles.revision,
) { _, _, _ ->
    subtitleBindings.resolveWorkSubtitleTrackIds(folderId, source)
}.flowOn(Dispatchers.IO).distinctUntilChanged()

private fun LibraryRepository.observeSplitOrderIn(
    folderId: Long?,
): Flow<List<JaChapterSplitEntity>> =
    if (folderId == null) flowOf(emptyList())
    else db.invalidationTracker.createFlow("japaneseasmr_chapter_splits")
        .map { db.jaChapterSplits().entriesInFolder(folderId) }
        .flowOn(Dispatchers.IO)
        .distinctUntilChanged()

internal fun LibraryRepository.observeFolderListing(
    folderId: Long?,
    sort: LibrarySort,
    source: TrackSource?,
    showSubtitleFiles: Boolean = false,
    hidden: Flow<HiddenEntries> = flowOf(HiddenEntries()),
    subtitleTrackIds: Flow<Set<Long>?> = flowOf(null),
) = combine(
    combine(
        observeChildFolders(folderId, source),
        observeTracksIn(folderId),
        observeSplitOrderIn(folderId),
    ) { folders, tracks, splitEntries -> Triple(folders, tracks, splitEntries) },
    observeFilesIn(folderId),
    observeJaFileIds(),
    subtitleTrackIds,
    hidden,
) { (folders, tracks, splitEntries), files, jaFileIds, resolvedSubtitleTrackIds, excluded ->
    val shownTracks = if (source == null) tracks else tracks.filter { it.source == source }
    val shownFiles = if (source == null) files else files.filter { resolveLibraryFileSource(it, jaFileIds) == source }
    val hiddenSubtitleCount = if (showSubtitleFiles) 0 else shownFiles.count { isSubtitleFile(it.name) }
    val mixed = mixedEntries(
        tracks = shownTracks.filterNot { it.id in excluded.tracks },
        files = shownFiles,
        sort = sort,
        subtitlePool = shownFiles,
        showSubtitleFiles = showSubtitleFiles,
        subtitleTrackIds = resolvedSubtitleTrackIds,
    )
    LibraryListing(
        folders = folders.filterNot { it.id in excluded.folders }.sortedForLibrary(sort),
        entries = orderSplitEntries(mixed, splitEntries),
        hiddenSubtitleCount = hiddenSubtitleCount,
    )
}

private fun orderSplitEntries(
    entries: List<LibraryEntry>,
    splitEntries: List<JaChapterSplitEntity>,
): List<LibraryEntry> = orderBySplitChapters(entries, splitEntries) { (it as? LibraryEntry.Audio)?.track }
