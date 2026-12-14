package com.nanahoshi.audioplayer.data

import com.nanahoshi.audioplayer.data.db.AppDatabase
import com.nanahoshi.audioplayer.data.db.FolderEntity
import com.nanahoshi.audioplayer.playback.PlayerClient
import com.nanahoshi.audioplayer.playback.SeekOrPlayResult
import com.nanahoshi.audioplayer.playback.SubtitleSource
import com.nanahoshi.audioplayer.playback.searchSubtitleCues
import com.nanahoshi.audioplayer.playback.matchesSubtitleText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

data class SubtitleLibraryHit(
    val contentKey: String,
    val workKey: String,
    val trackId: Long,
    val trackTitle: String,
    val workTitle: String?,
    val startMs: Long,
    val endMs: Long,
    val matchedText: String,
    val secondaryText: String?,
)

internal fun Map<Long, FolderEntity>.lineage(folderId: Long?): List<FolderEntity> = buildList {
    var id = folderId
    val seen = mutableSetOf<Long>()
    while (id != null && seen.add(id)) {
        val folder = this@lineage[id] ?: break
        add(folder)
        id = folder.parentId
    }
}

private fun List<FolderEntity>.workRoot() = firstOrNull { it.asmrSourceId != null || it.biliBvid != null }

internal fun List<FolderEntity>.workTitle(): String? = (workRoot() ?: firstOrNull())?.name

/** Scope snapshots to one search. A later tap must use fresh visibility data. */
internal class SubtitleVisibility(private val hiddenTracks: suspend (Long) -> Set<Long>) {
    private val byRoot = mutableMapOf<Long, Set<Long>>()

    suspend fun allows(trackId: Long, lineage: List<FolderEntity>): Boolean {
        val rootId = lineage.workRoot()?.id ?: return true
        return trackId !in byRoot.getOrPut(rootId) { hiddenTracks(rootId) }
    }
}

class SubtitleSearchRepository(
    private val db: AppDatabase,
    private val subtitles: SubtitleSource,
    private val contentResolver: ContentIdentityResolver,
    private val player: PlayerClient,
    private val hiddenEntries: HiddenWorkEntriesRepository,
) {
    private fun visibility() = SubtitleVisibility { hiddenEntries.snapshot(it).tracks }

    private suspend fun visibleNow(trackId: Long): Boolean = withContext(Dispatchers.IO) {
        val track = db.tracks().getById(trackId) ?: return@withContext false
        val folders = db.folders().all().associateBy { it.id }
        visibility().allows(track.id, folders.lineage(track.folderId))
    }

    suspend fun search(
        query: String, workFolderId: Long? = null, maxPerTrack: Int = 5, maxTotal: Int = 80,
    ): List<SubtitleLibraryHit> = withContext(Dispatchers.IO) {
        if (query.isBlank() || maxPerTrack <= 0 || maxTotal <= 0) return@withContext emptyList()
        val folders = db.folders().all().associateBy { it.id }
        val tracks = if (workFolderId == null) db.tracks().observeAll().first() else {
            folders.keys.filter { id -> folders.lineage(id).any { it.id == workFolderId } }
                .chunked(500).flatMap { db.tracks().inFolders(it) }
        }
        val identities = contentResolver.resolveTracks(tracks)
        val visibility = visibility()
        val hits = mutableListOf<SubtitleLibraryHit>()
        for (track in tracks) {
            currentCoroutineContext().ensureActive()
            val identity = identities[track.id] ?: continue
            val lineage = folders.lineage(track.folderId)
            if (!visibility.allows(track.id, lineage)) continue
            val cues = subtitles.loadLocalCuesForSearch(track)
            val matches = searchSubtitleCues(cues, query)
            for ((_, cue) in matches.take(maxPerTrack)) {
                val translated = !matchesSubtitleText(cue.text, query)
                hits += SubtitleLibraryHit(
                    identity.contentKey, identity.workKey, track.id, track.title,
                    lineage.workTitle(), cue.startMs, cue.endMs,
                    if (translated) cue.translation.orEmpty() else cue.text,
                    if (translated) cue.text else cue.translation,
                )
                if (hits.size >= maxTotal) return@withContext hits
            }
        }
        hits
    }

    /** False means the caller should report unavailability, not that a newer tap won. */
    suspend fun jumpToHit(hit: SubtitleLibraryHit): Boolean {
        val result = player.seekOrPlayAt(
            hit.startMs,
            matches = { it.contentKey == hit.contentKey },
            allowed = { visibleNow(hit.trackId) },
        ) {
            storedIdentity(hit.contentKey, hit.workKey)?.let { contentResolver.playable(it) }
        }
        return result != SeekOrPlayResult.UNAVAILABLE
    }
}
