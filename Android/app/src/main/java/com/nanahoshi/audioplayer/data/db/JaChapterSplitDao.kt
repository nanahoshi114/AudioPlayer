package com.nanahoshi.audioplayer.data.db

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Entity(
    tableName = "japaneseasmr_chapter_splits",
    primaryKeys = ["rj", "sourceKey", "contentVersion"],
    indices = [
        Index("trackId"),
        Index("folderId"),
        Index("localPath"),
        Index(value = ["rj", "sourceKey", "active"], name = "index_japaneseasmr_chapter_splits_active"),
    ],
)
data class JaChapterSplitEntity(
    val rj: String,
    val sourceKey: String,
    val contentVersion: String,
    val postId: String,
    val sourcePath: String,
    val sourceSha256: String,
    val webStartMs: Long,
    val webEndMs: Long,
    val actualStartUs: Long,
    val actualEndUs: Long,
    val chapterIndex: Int,
    val title: String,
    val fileName: String,
    val localPath: String? = null,
    val durationMs: Long,
    val size: Long,
    val active: Boolean = true,
    val folderId: Long? = null,
    val trackId: Long? = null,
    val updatedAt: Long,
)

data class SplitTrackPath(val id: Long, val localUri: String, val remoteUrl: String?)

data class JaSplitPlaybackPath(
    val rj: String,
    val sourceKey: String,
    val contentVersion: String,
    val localPath: String,
    val active: Boolean,
)

@Dao
interface JaChapterSplitDao {
    // Retained inactive chapters can still be referenced by the playback queue.
    @Query("""
        SELECT rj, sourceKey, contentVersion, localPath, active FROM japaneseasmr_chapter_splits
        WHERE localPath IS NOT NULL ORDER BY rj, sourceKey, contentVersion
    """)
    fun observePlaybackPaths(): Flow<List<JaSplitPlaybackPath>>

    @Query("SELECT * FROM japaneseasmr_chapter_splits WHERE rj = :rj ORDER BY sourceKey ASC, chapterIndex ASC")
    suspend fun entriesForWork(rj: String): List<JaChapterSplitEntity>

    @Query("SELECT * FROM japaneseasmr_chapter_splits WHERE rj = :rj AND sourceKey = :sourceKey ORDER BY chapterIndex ASC")
    suspend fun entriesForSource(rj: String, sourceKey: String): List<JaChapterSplitEntity>

    @Query("SELECT * FROM japaneseasmr_chapter_splits WHERE rj = :rj AND sourceKey = :sourceKey AND active = 1 ORDER BY chapterIndex ASC")
    suspend fun activeEntriesForSource(rj: String, sourceKey: String): List<JaChapterSplitEntity>

    @Query("SELECT * FROM japaneseasmr_chapter_splits WHERE rj = :rj AND sourceKey = :sourceKey AND contentVersion = :contentVersion")
    suspend fun entry(rj: String, sourceKey: String, contentVersion: String): JaChapterSplitEntity?

    @Query("SELECT * FROM japaneseasmr_chapter_splits WHERE trackId = :trackId LIMIT 1")
    suspend fun entryForTrack(trackId: Long): JaChapterSplitEntity?

    @Query("SELECT * FROM japaneseasmr_chapter_splits WHERE localPath = :path LIMIT 1")
    suspend fun entryForPath(path: String): JaChapterSplitEntity?

    @Query("SELECT * FROM japaneseasmr_chapter_splits WHERE folderId = :folderId ORDER BY chapterIndex ASC")
    suspend fun entriesInFolder(folderId: Long): List<JaChapterSplitEntity>

    @Query("SELECT * FROM japaneseasmr_chapter_splits WHERE localPath IS NOT NULL")
    suspend fun storedEntries(): List<JaChapterSplitEntity>

    @Query("SELECT * FROM japaneseasmr_chapter_splits WHERE active = 0")
    suspend fun inactiveEntries(): List<JaChapterSplitEntity>

    @Query("SELECT DISTINCT localPath FROM japaneseasmr_chapter_splits WHERE localPath IS NOT NULL")
    suspend fun paths(): List<String>

    @Query("SELECT DISTINCT localPath FROM japaneseasmr_chapter_splits WHERE localPath IS NOT NULL AND active = 1")
    suspend fun activePaths(): List<String>

    @Query("SELECT id, localUri, remoteUrl FROM tracks WHERE localUri LIKE '/%' OR localUri LIKE 'file:%'")
    suspend fun trackPaths(): List<SplitTrackPath>

    @Query("""
        SELECT EXISTS(SELECT 1 FROM playlist_items WHERE trackId = :trackId)
            OR EXISTS(SELECT 1 FROM queue_items WHERE trackId = :trackId OR remoteUrl IN (:identity, :localPath))
            OR EXISTS(SELECT 1 FROM track_subtitles WHERE trackId = :trackId)
            OR EXISTS(SELECT 1 FROM whisper_jobs WHERE status <> 'FAILED' AND
                (trackId = :trackId OR awaitRemoteUrl = :identity OR localPath = :localPath))
            OR EXISTS(SELECT 1 FROM translation_jobs WHERE status <> 'FAILED' AND
                (trackId = :trackId OR remoteUrl = :identity OR localUri = :localPath))
    """)
    suspend fun hasReferences(trackId: Long?, identity: String, localPath: String?): Boolean

    @Query("UPDATE japaneseasmr_chapter_splits SET localPath = NULL WHERE localPath = :path")
    suspend fun clearPath(path: String)

    @Query("UPDATE japaneseasmr_chapter_splits SET localPath = NULL WHERE trackId = :trackId")
    suspend fun clearTrackPath(trackId: Long)

    @Query("UPDATE japaneseasmr_chapter_splits SET trackId = NULL WHERE trackId = :trackId")
    suspend fun clearTrackReference(trackId: Long)

    @Query("UPDATE japaneseasmr_chapter_splits SET folderId = NULL WHERE folderId IN (:folderIds)")
    suspend fun detachFolders(folderIds: List<Long>)

    @Query("UPDATE japaneseasmr_chapter_splits SET trackId = NULL WHERE trackId IN (:trackIds)")
    suspend fun detachTracks(trackIds: List<Long>)

    @Upsert
    suspend fun saveEntries(entries: List<JaChapterSplitEntity>)

    @Delete
    suspend fun deleteEntries(entries: List<JaChapterSplitEntity>)
}
