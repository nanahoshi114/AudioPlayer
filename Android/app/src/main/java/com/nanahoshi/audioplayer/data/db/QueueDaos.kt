package com.nanahoshi.audioplayer.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.nanahoshi.audioplayer.data.LegacyAsmrHint
import com.nanahoshi.audioplayer.data.LegacyAsmrIndex
import com.nanahoshi.audioplayer.data.hasUnresolvedAsmrIdentity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

// Shared by migration and late recovery after the work is imported or linked.
internal const val LEGACY_ASMR_HINTS = """
    WITH RECURSIVE ancestry(folder, internalId, code, path) AS (
        SELECT id, asmrWorkId, asmrSourceId, '' FROM folders WHERE asmrSourceId IS NOT NULL
        UNION ALL
        SELECT f.id, COALESCE(f.asmrWorkId, a.internalId), a.code, a.path || f.name || '/'
        FROM folders f JOIN ancestry a ON f.parentId = a.folder WHERE f.asmrSourceId IS NULL
    )
    SELECT COALESCE(t.asmrWorkId, a.internalId) AS asmrWorkId, a.code AS code,
           COALESCE(NULLIF(t.fileHash, ''), a.path || t.title) AS fileKey
    FROM tracks t JOIN ancestry a ON a.folder = t.folderId
    WHERE t.source = 'ASMR' AND COALESCE(t.asmrWorkId, a.internalId) IS NOT NULL
"""

private suspend fun QueueDao.withLegacyCodes(rows: List<QueuedTrack>): List<QueuedTrack> {
    if (rows.none { it.hasUnresolvedAsmrIdentity() }) return rows
    val index = LegacyAsmrIndex(legacyAsmrHints())
    return rows.map(index::resolve)
}

// Resolve by actual ancestry, never by numeric work ID (RJ/VJ/BJ may share digits).
private const val IDENTITY_CTE = """
    WITH RECURSIVE roots(folderId, code, relativePath) AS (
        SELECT id, asmrSourceId, '' FROM folders WHERE asmrSourceId IS NOT NULL
        UNION ALL
        SELECT f.id, roots.code, roots.relativePath || f.name || '/'
        FROM folders f JOIN roots ON f.parentId = roots.folderId
        WHERE f.asmrSourceId IS NULL
    ), identity AS (
        SELECT t.id,
            CASE WHEN t.source = 'JAPANESE_ASMR' THEN COALESCE(j.postId, s.postId)
                 WHEN length(d.workno) > length(roots.code) THEN d.workno
                 ELSE COALESCE(roots.code, d.workno) END AS workSourceId,
            CASE WHEN t.source = 'ASMR' AND NULLIF(t.fileHash, '') IS NULL THEN roots.relativePath || t.title
            WHEN d.playFileKey IS NOT NULL AND (
                SELECT COUNT(*) FROM dlsite_original_entries e
                WHERE e.workno = d.workno AND e.playFileKey = d.playFileKey
            ) = 1 THEN d.playFileKey ELSE 'original:' || d.relativePath END AS originalKey
        FROM tracks t
        LEFT JOIN roots ON roots.folderId = t.folderId
        LEFT JOIN dlsite_original_entries d ON d.trackId = t.id AND t.source = 'DLSITE'
        LEFT JOIN japaneseasmr_download_entries j ON j.trackId = t.id AND t.source = 'JAPANESE_ASMR'
        LEFT JOIN japaneseasmr_chapter_splits s ON s.trackId = t.id AND t.source = 'JAPANESE_ASMR'
    )
"""

data class TrackIdentityHints(
    val id: Long,
    val workSourceId: String?,
    val fileKey: String?,
)

private const val QUEUE_SELECT = IDENTITY_CTE + """
        SELECT queue_items.id AS queueItemId, queue_items.position AS position,
            tracks.id AS trackId, tracks.folderId, tracks.fileHash, tracks.asmrWorkId,
            COALESCE(identity.workSourceId, queue_items.workSourceId) AS workSourceId,
            COALESCE(tracks.source, queue_items.source) AS source,
            COALESCE(tracks.title, queue_items.title, '') AS title,
            COALESCE(tracks.artist, queue_items.artist) AS artist,
            COALESCE(tracks.durationMs, 0) AS durationMs,
            COALESCE(tracks.coverUri, queue_items.coverUri) AS coverUri,
            tracks.localUri AS localUri, tracks.bvid AS bvid, tracks.cid AS cid, tracks.page AS page,
            COALESCE(queue_items.remoteUrl, CASE WHEN tracks.remoteUrl LIKE 'japaneseasmr://file?%' OR tracks.remoteUrl LIKE 'japaneseasmr://split?%' THEN tracks.remoteUrl END) AS remoteUrl,
            queue_items.referer AS referer,
            COALESCE(japaneseasmr_media.postId, queue_items.workno) AS workno,
            COALESCE(japaneseasmr_media.mediaKey, identity.originalKey, queue_items.fileKey) AS fileKey,
            COALESCE(japaneseasmr_media.kind, queue_items.mediaKind) AS mediaKind,
            COALESCE(japaneseasmr_media.pathHash, queue_items.mediaPathHash) AS mediaPathHash,
            COALESCE(tracks.youtubeVideoId, CASE WHEN queue_items.source = 'YOUTUBE' THEN queue_items.workno END) AS youtubeVideoId
        FROM queue_items
        LEFT JOIN tracks ON tracks.id = queue_items.trackId
        LEFT JOIN identity ON identity.id = tracks.id
        LEFT JOIN japaneseasmr_media ON japaneseasmr_media.trackId = tracks.id AND tracks.source = 'JAPANESE_ASMR'
        ORDER BY queue_items.position ASC
        """

@Dao
interface QueueDao {
    @Query(IDENTITY_CTE + """
        SELECT t.* FROM tracks t JOIN identity i ON i.id = t.id
        WHERE t.source = :source AND i.workSourceId IN (:codes)
    """)
    suspend fun identityCandidates(source: String, codes: List<String>): List<TrackEntity>

    @Query("SELECT * FROM downloads WHERE localPath = :path AND status = 'DONE' ORDER BY id DESC LIMIT 1")
    suspend fun storedIdentity(path: String): DownloadEntity?

    @Query("SELECT * FROM tracks WHERE source = 'LOCAL' AND localUri IS NOT NULL")
    suspend fun localCandidates(): List<TrackEntity>

    @Query(IDENTITY_CTE + """
        SELECT identity.id, COALESCE(m.postId, identity.workSourceId) AS workSourceId,
               COALESCE(m.mediaKey, identity.originalKey) AS fileKey
        FROM identity LEFT JOIN japaneseasmr_media m ON m.trackId = identity.id
        WHERE identity.id IN (:ids)
    """)
    suspend fun identityHints(ids: List<Long>): List<TrackIdentityHints>

    @Query(LEGACY_ASMR_HINTS)
    suspend fun legacyAsmrHints(): List<LegacyAsmrHint>

    @Query(QUEUE_SELECT)
    fun observeRows(): Flow<List<QueuedTrack>>

    @Query(QUEUE_SELECT)
    suspend fun snapshotRows(): List<QueuedTrack>

    fun observe(): Flow<List<QueuedTrack>> = observeRows().map { withLegacyCodes(it) }

    suspend fun snapshot(): List<QueuedTrack> = withLegacyCodes(snapshotRows())

    @Query("SELECT id FROM queue_items WHERE trackId = :trackId ORDER BY position ASC LIMIT 1")
    suspend fun firstIdForTrack(trackId: Long): Long?

    @Query("SELECT COALESCE(MAX(position), -1) FROM queue_items")
    suspend fun maxPosition(): Int

    @Insert
    suspend fun insert(item: QueueItemEntity): Long

    @Query("DELETE FROM queue_items")
    suspend fun clear()

    @Query("DELETE FROM queue_items WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("SELECT * FROM queue_items ORDER BY position ASC")
    suspend fun items(): List<QueueItemEntity>

    @Query("UPDATE queue_items SET mediaKind = :kind WHERE id = :id AND trackId IS NULL AND source = 'JAPANESE_ASMR'")
    suspend fun setJaMediaKind(id: Long, kind: String)

    @Query("UPDATE queue_items SET position = :position WHERE id = :id")
    suspend fun updatePosition(id: Long, position: Int)

    @Query("SELECT * FROM playback_state WHERE id = 0")
    suspend fun playbackState(): PlaybackStateEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun savePlayback(state: PlaybackStateEntity)
}