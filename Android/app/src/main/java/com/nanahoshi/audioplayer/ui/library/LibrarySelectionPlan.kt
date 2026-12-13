package com.nanahoshi.audioplayer.ui.library

import com.nanahoshi.audioplayer.data.TrackSource
import com.nanahoshi.audioplayer.data.db.FolderEntity
import com.nanahoshi.audioplayer.data.db.TrackEntity
import com.nanahoshi.audioplayer.data.isJaSplitIdentity

data class LibrarySelectionPlan(
    val tracks: List<TrackEntity>, val skipped: Int, val hiddenSkipped: Int = 0,
) {
    val downloadable = tracks.filterNot { it.source == TrackSource.LOCAL || it.remoteUrl.isJaSplitIdentity() }
    val includeAudioActions get() = tracks.isNotEmpty()
}

internal fun librarySelectionPlan(
    folders: List<FolderEntity>, ordered: List<TrackEntity>, selectedFolders: Set<Long>, selectedTracks: Set<Long>,
    source: TrackSource?, files: Int = 0, hiddenTrackIds: Set<Long> = emptySet(),
): LibrarySelectionPlan {
    val byId = folders.associateBy { it.id }
    val populated = mutableSetOf<Long>()
    val candidates = ordered.distinctBy { it.id }.filter { track ->
        if (track.id <= 0 || (source != null && track.source != source)) return@filter false
        var folder = track.folderId
        val seen = mutableSetOf<Long>()
        var included = track.id in selectedTracks
        while (folder != null && folder in byId && seen.add(folder)) {
            if (folder in selectedFolders) {
                populated.add(folder)
                included = true
            }
            folder = byId[folder]?.parentId
        }
        included
    }
    val missing = selectedTracks - candidates.map { it.id }.toSet()
    val tracks = candidates.filterNot { it.id in hiddenTrackIds }
    val hidden = candidates.size - tracks.size
    return LibrarySelectionPlan(tracks, files + missing.size + selectedFolders.size - populated.size + hidden, hidden)
}
