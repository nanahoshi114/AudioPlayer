package com.nanahoshi.audioplayer.data

import com.nanahoshi.audioplayer.data.db.HistoryAndAssetsDao
import com.nanahoshi.audioplayer.data.db.ListeningHistoryDao
import com.nanahoshi.audioplayer.data.db.ListeningProgressEntity
import com.nanahoshi.audioplayer.data.db.RecentPlaybackEntity
import com.nanahoshi.audioplayer.data.db.SubtitleOffsetPrefEntity
import com.nanahoshi.audioplayer.data.db.WorkListeningPrefEntity
import kotlinx.coroutines.flow.StateFlow

enum class ListeningEvent { PLAY, COLD_RESTORE, TRIAL_EXIT, UNDO }

class ListeningProgressRepository internal constructor(
    private val dao: ListeningHistoryDao,
    private val resume: StateFlow<Boolean>,
    private val history: StateFlow<Boolean>,
) {
    constructor(dao: HistoryAndAssetsDao, privacy: PrivacyPreferences) :
        this(dao, privacy.resumeProgressEnabled, privacy.recentHistoryEnabled)

    suspend fun progress(contentKey: String) = if (resume.value) dao.progress(contentKey) else null

    suspend fun upsertProgress(row: ListeningProgressEntity) {
        if (resume.value) dao.saveProgress(row.copy(artworkUrlSnapshot = stableArtwork(row.artworkUrlSnapshot)))
    }

    suspend fun recentPlayback(limit: Int) =
        if (history.value) dao.recent(limit.coerceAtLeast(0)) else emptyList()

    suspend fun upsertRecent(row: RecentPlaybackEntity, event: ListeningEvent) {
        if (history.value && event == ListeningEvent.PLAY) {
            dao.saveRecent(row.copy(artworkUrlSnapshot = stableArtwork(row.artworkUrlSnapshot)))
        }
    }

    suspend fun clearRecentHistory() = dao.clearRecentHistory()

    suspend fun continueListeningWorks(limit: Int) =
        if (resume.value) dao.continueListeningWorks(limit.coerceAtLeast(0)) else emptyList()

    suspend fun workListeningHint(workKey: String) =
        if (resume.value) dao.workListeningHint(workKey) else null

    suspend fun workPref(workKey: String): WorkListeningPrefEntity? {
        val row = dao.workPref(workKey) ?: return null
        return if (resume.value) row else row.copy(lastContentKey = null, lastFolderId = null, lastTrackId = null)
    }

    suspend fun setDefaultFolder(workKey: String, folderId: Long, identity: FolderIdentity) =
        updateDefault(workKey, folderId, identity.key)

    suspend fun clearDefaultFolder(workKey: String) = updateDefault(workKey, null, null)

    private suspend fun updateDefault(workKey: String, id: Long?, key: String?) {
        val now = System.currentTimeMillis()
        val previous = dao.workPref(workKey) ?: WorkListeningPrefEntity(workKey, updatedAtMs = now)
        dao.saveWorkPref(previous.copy(defaultFolderId = id, defaultFolderKey = key, updatedAtMs = now))
    }

    suspend fun upsertWorkPref(row: WorkListeningPrefEntity) {
        if (resume.value) return dao.saveWorkPref(row)
        val previous = dao.workPref(row.workKey)
        dao.saveWorkPref(row.copy(
            lastContentKey = previous?.lastContentKey,
            lastFolderId = previous?.lastFolderId,
            lastTrackId = previous?.lastTrackId,
        ))
    }

    suspend fun subtitleOffset(contentKey: String, subtitleSourceKey: String) =
        dao.offset(contentKey, subtitleSourceKey)

    suspend fun upsertSubtitleOffset(row: SubtitleOffsetPrefEntity) = dao.saveOffset(row)

    private fun stableArtwork(value: String?) = value?.takeIf {
        it.startsWith("https://") && it.none { ch -> ch in "?#@" }
    }
}

internal fun preferredProgress(a: ListeningProgressEntity, b: ListeningProgressEntity?) =
    listOfNotNull(a, b).maxWith(compareBy(
        { it.completed || it.positionMs > 0 }, { it.lastPlayedAtMs }, { it.positionMs }, { it.completed },
    ))

// Must run inside the same transaction as attachWork, even if resume is currently disabled.
internal suspend fun ListeningHistoryDao.adoptListeningIdentity(old: ContentIdentity, new: ContentIdentity, trackId: Long) {
    if (old.contentKey == new.contentKey) return
    progress(old.contentKey)?.let { local ->
        saveProgress(preferredProgress(local, progress(new.contentKey)).copy(
            contentKey = new.contentKey, workKey = new.workKey, trackId = trackId, sourceKind = new.source.name,
        ))
        deleteProgress(old.contentKey)
    }
    for (row in offsets(old.contentKey)) {
        val existing = offset(new.contentKey, row.subtitleSourceKey)
        if (existing == null || row.updatedAtMs > existing.updatedAtMs) saveOffset(row.copy(contentKey = new.contentKey))
    }
    deleteOffsets(old.contentKey)
}

internal suspend fun HistoryAndAssetsDao.adoptIdentity(
    old: ContentIdentity, new: ContentIdentity, trackId: Long, indexed: Boolean = false,
) {
    if (old.contentKey == new.contentKey) return
    adoptListeningIdentity(old, new, trackId)
    moveBookmarks(old.contentKey, new.contentKey, new.workKey)
    moveCollection(old.contentKey, new.contentKey, "TRACK", new.source.name)
    removeCollection(old.contentKey, "TRACK")
    if (indexed) return
    moveLastContent(old.contentKey, new.contentKey)
    // A previous sibling may already have moved the entire work.
    val works = listOf(old.workKey, new.workKey)
    moveHiddenTrack(old.contentKey, new.contentKey, works)
    removeHiddenTrack(old.contentKey, works)
    if (old.workKey != new.workKey) {
        moveCollection(old.workKey, new.workKey, "WORK", new.source.name)
        removeCollection(old.workKey, "WORK")
        // Replace only the length-framed namespace; never split or normalize folder names.
        val oldPrefix = FolderIdentity(old.workKey, emptyList()).key
        val newPrefix = FolderIdentity(new.workKey, emptyList()).key
        fun rekey(key: String) = when {
            key == old.workKey -> new.workKey
            key.startsWith(oldPrefix) -> newPrefix + key.removePrefix(oldPrefix)
            else -> key
        }
        for (folder in hiddenFolders(old.workKey)) {
            val target = rekey(folder.targetKey)
            if (target != folder.targetKey) {
                moveHiddenFolder(old.workKey, folder.targetKey, target)
                removeHiddenFolder(old.workKey, folder.targetKey)
            }
        }
        moveHiddenWork(old.workKey, new.workKey)
        clearHiddenWork(old.workKey)
        workPref(old.workKey)?.let { local ->
            val existing = workPref(new.workKey)
            val preferred = if (existing == null || local.updatedAtMs > existing.updatedAtMs) local else existing
            val fallback = if (preferred === local) existing else local
            saveWorkPref(preferred.copy(
                workKey = new.workKey,
                defaultFolderKey = (preferred.defaultFolderKey ?: fallback?.defaultFolderKey)?.let(::rekey),
                defaultFolderId = (if (preferred.defaultFolderKey != null || preferred.defaultFolderId != null)
                    preferred else fallback)?.defaultFolderId,
                lastContentKey = preferred.lastContentKey ?: fallback?.lastContentKey,
                lastFolderId = (if (preferred.lastContentKey != null) preferred else fallback)?.lastFolderId,
                lastTrackId = (if (preferred.lastContentKey != null) preferred else fallback)?.lastTrackId,
                playbackSpeed = preferred.playbackSpeed ?: fallback?.playbackSpeed,
            ))
            removeWorkPref(old.workKey)
        }
    }
}

// Capture both indexes inside the attach transaction. Content work keys and entry
// namespaces are deliberately different for DLsite and for local subdirectories.
internal suspend fun HistoryAndAssetsDao.adoptTree(
    before: WorkEntryIndex, after: WorkEntryIndex, source: TrackSource, remainingWorks: Set<String>,
) {
    val routes = mutableMapOf(after.workKey to mutableSetOf(before.workKey))
    for ((id, old) in before.tracks) {
        val new = after.tracks.getValue(id)
        adoptIdentity(old, new, id, indexed = true)
        routes.getOrPut(new.workKey) { mutableSetOf() }.add(old.workKey)
    }
    for ((destination, origins) in routes) {
        val rows = origins.mapNotNull { workPref(it) }
        val merged = mergeAdoptedPrefs(destination, rows, workPref(destination), before, after, remainingWorks)
        if (merged != null) saveWorkPref(merged)
        for (origin in origins) {
            if (origin !in remainingWorks && origin != destination) {
                moveCollection(origin, destination, "WORK", source.name)
                removeCollection(origin, "WORK")
                removeWorkPref(origin)
            }
            for (row in hiddenEntries(origin)) {
                val kind = WorkEntryKind.valueOf(row.targetKind)
                val ids = if (kind == WorkEntryKind.FOLDER) before.folders.keys else before.tracks.keys
                val id = ids.singleOrNull { before.key(kind, it) == row.targetKey } ?: continue
                val key = checkNotNull(after.key(kind, id))
                hide(row.copy(workKey = after.workKey, targetKey = key))
                unhide(origin, row.targetKind, row.targetKey)
            }
        }
    }
}

internal fun mergeAdoptedPrefs(
    destination: String, origins: List<WorkListeningPrefEntity>, existing: WorkListeningPrefEntity?,
    before: WorkEntryIndex, after: WorkEntryIndex, remainingWorks: Set<String>,
): WorkListeningPrefEntity? {
    val rows = origins.mapNotNull { pref ->
        val owned = before.tracks.filter { (id, old) ->
            if (pref.workKey == before.workKey) destination == after.workKey
            else old.workKey == pref.workKey && after.tracks[id]?.workKey == destination
        }
        val id = pref.lastTrackId ?: owned.entries.singleOrNull { it.value.contentKey == pref.lastContentKey }?.key
        val last = id?.takeIf {
            it in owned && (pref.lastContentKey == null || pref.lastContentKey == owned[it]?.contentKey) &&
                (pref.lastFolderId == null || pref.lastFolderId == before.parents[it])
        }
        val folder = pref.defaultFolderKey?.let { key ->
            before.folders.keys.singleOrNull { before.key(WorkEntryKind.FOLDER, it) == key }
        } ?: pref.defaultFolderId?.takeIf { pref.defaultFolderKey == null && it in before.folders }
        val shared = pref.workKey in remainingWorks
        if (shared && last == null && folder == null) return@mapNotNull null
        pref.copy(lastContentKey = after.tracks[last]?.contentKey, lastTrackId = last,
            lastFolderId = after.parents[last], defaultFolderId = folder,
            defaultFolderKey = folder?.let { after.key(WorkEntryKind.FOLDER, it) },
            playbackSpeed = pref.playbackSpeed.takeUnless { shared })
    }
    if (rows.isEmpty()) return null
    val current = existing?.let { pref ->
        // A destination may predate the import. Keep its stable key but never its obsolete local IDs.
        val id = after.tracks.entries.singleOrNull { it.value.contentKey == pref.lastContentKey }?.key
        pref.copy(lastTrackId = id, lastFolderId = after.parents[id])
    }
    val ranked = (listOfNotNull(current) + rows).sortedByDescending { it.updatedAtMs }
    val last = ranked.firstOrNull { it.lastContentKey != null }
    val folder = ranked.firstNotNullOfOrNull { pref ->
        val id = if (pref.defaultFolderKey == null) pref.defaultFolderId else after.folders.keys.singleOrNull {
            after.key(WorkEntryKind.FOLDER, it) == pref.defaultFolderKey
        }
        id?.let { after.key(WorkEntryKind.FOLDER, it)?.let { key -> id to key } }
    }
    return ranked.first().copy(
        workKey = destination, lastContentKey = last?.lastContentKey,
        lastTrackId = last?.lastTrackId, lastFolderId = last?.lastFolderId,
        defaultFolderId = folder?.first, defaultFolderKey = folder?.second,
        playbackSpeed = ranked.firstNotNullOfOrNull { it.playbackSpeed },
    )
}
