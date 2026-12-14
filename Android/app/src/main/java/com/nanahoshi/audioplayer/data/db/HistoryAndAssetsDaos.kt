package com.nanahoshi.audioplayer.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow
import androidx.room.Query
import androidx.room.Upsert

interface ListeningHistoryDao {
    @Upsert suspend fun saveProgress(row: ListeningProgressEntity)
    @Upsert suspend fun saveRecent(row: RecentPlaybackEntity)
    @Upsert suspend fun saveWorkPref(row: WorkListeningPrefEntity)
    @Upsert suspend fun saveOffset(row: SubtitleOffsetPrefEntity)

    @Query("SELECT * FROM listening_progress WHERE contentKey = :key")
    suspend fun progress(key: String): ListeningProgressEntity?

    @Query("DELETE FROM listening_progress WHERE contentKey = :key")
    suspend fun deleteProgress(key: String)

    @Query("SELECT * FROM recent_playback ORDER BY playedAtMs DESC, workKey LIMIT :limit")
    suspend fun recent(limit: Int): List<RecentPlaybackEntity>

    @Query("DELETE FROM recent_playback")
    suspend fun clearRecentHistory()

    @Query("SELECT * FROM work_listening_prefs WHERE workKey = :key")
    suspend fun workPref(key: String): WorkListeningPrefEntity?

    @Query("SELECT * FROM subtitle_offset_prefs WHERE contentKey = :key AND subtitleSourceKey = :subtitle")
    suspend fun offset(key: String, subtitle: String): SubtitleOffsetPrefEntity?

    @Query("SELECT * FROM subtitle_offset_prefs WHERE contentKey = :key")
    suspend fun offsets(key: String): List<SubtitleOffsetPrefEntity>

    @Query("DELETE FROM subtitle_offset_prefs WHERE contentKey = :key")
    suspend fun deleteOffsets(key: String)

    @Query("""
        SELECT * FROM listening_progress AS p
        WHERE p.completed = 0 AND p.positionMs > 0 AND p.contentKey = (
            SELECT contentKey FROM listening_progress WHERE workKey = p.workKey
            ORDER BY lastPlayedAtMs DESC, contentKey LIMIT 1
        )
        ORDER BY lastPlayedAtMs DESC, contentKey LIMIT :limit
    """)
    suspend fun continueListeningWorks(limit: Int): List<ListeningProgressEntity>

    @Query("SELECT * FROM listening_progress WHERE workKey = :workKey ORDER BY lastPlayedAtMs DESC, contentKey LIMIT 1")
    suspend fun workListeningHint(workKey: String): ListeningProgressEntity?
}

@Dao
interface HistoryAndAssetsDao : ListeningHistoryDao {
    @Query("SELECT * FROM listening_progress ORDER BY lastPlayedAtMs DESC, contentKey")
    suspend fun allProgress(): List<ListeningProgressEntity>

    @Query("SELECT * FROM work_listening_prefs ORDER BY updatedAtMs DESC, workKey")
    suspend fun allWorkPrefs(): List<WorkListeningPrefEntity>

    @Query("SELECT * FROM subtitle_offset_prefs ORDER BY updatedAtMs DESC, contentKey, subtitleSourceKey")
    suspend fun allOffsets(): List<SubtitleOffsetPrefEntity>

    @Query("SELECT * FROM user_bookmarks ORDER BY createdAtMs ASC, id ASC")
    suspend fun allBookmarks(): List<UserBookmarkEntity>

    @Query("SELECT * FROM system_collections ORDER BY addedAtMs DESC, collectionType, targetKey, targetKind")
    suspend fun allCollections(): List<SystemCollectionEntity>

    @Query("SELECT * FROM hidden_work_entries ORDER BY hiddenAtMs DESC, workKey, targetKind, targetKey")
    suspend fun allHiddenEntries(): List<HiddenWorkEntryEntity>

    @Query("SELECT * FROM recent_playback ORDER BY playedAtMs DESC, workKey")
    suspend fun allRecent(): List<RecentPlaybackEntity>

    @Query("SELECT * FROM search_history ORDER BY searchedAtMs DESC, id DESC")
    suspend fun allSearchHistory(): List<SearchHistoryEntity>

    @Query("SELECT offsetMs FROM subtitle_offset_prefs WHERE contentKey = :key AND subtitleSourceKey = :subtitle")
    fun observeOffset(key: String, subtitle: String): Flow<Long?>

    @Insert suspend fun addBookmark(row: UserBookmarkEntity): Long

    @Query("SELECT * FROM user_bookmarks ORDER BY createdAtMs DESC, id DESC")
    fun bookmarks(): Flow<List<UserBookmarkEntity>>

    @Query("SELECT * FROM user_bookmarks WHERE contentKey = :key ORDER BY positionMs")
    suspend fun bookmarksFor(key: String): List<UserBookmarkEntity>

    @Query("UPDATE user_bookmarks SET note = :note WHERE id = :id")
    suspend fun editBookmark(id: Long, note: String)

    @Query("DELETE FROM user_bookmarks WHERE id = :id")
    suspend fun deleteBookmark(id: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun recordQuery(row: SearchHistoryEntity)

    @Query("SELECT * FROM search_history WHERE sourceScope = :scope ORDER BY searchedAtMs DESC, id DESC LIMIT :count")
    suspend fun searches(scope: String, count: Int): List<SearchHistoryEntity>

    @Query("DELETE FROM search_history")
    suspend fun clearSearchHistory()

    @Upsert suspend fun saveCollection(row: SystemCollectionEntity)
    @Query("SELECT * FROM hidden_work_entries WHERE workKey = :work")
    suspend fun hiddenEntries(work: String): List<HiddenWorkEntryEntity>

    @Query("DELETE FROM hidden_work_entries WHERE workKey = :work AND targetKind = :kind AND targetKey = :key")
    suspend fun unhide(work: String, kind: String, key: String)

    @Query("SELECT * FROM system_collections WHERE collectionType = :type ORDER BY addedAtMs DESC, targetKey, targetKind")
    fun collections(type: String): Flow<List<SystemCollectionEntity>>

    @Query("DELETE FROM system_collections WHERE collectionType = :type AND targetKey = :key AND targetKind = :kind")
    suspend fun removeMember(type: String, key: String, kind: String): Int

    @Query("SELECT * FROM recent_playback ORDER BY playedAtMs DESC, workKey")
    fun observeRecent(): Flow<List<RecentPlaybackEntity>>

    @Query("SELECT * FROM recent_playback WHERE workKey = :workKey")
    suspend fun recentForWork(workKey: String): RecentPlaybackEntity?

    @Upsert suspend fun hide(row: HiddenWorkEntryEntity)

    @Query("UPDATE user_bookmarks SET contentKey = :target, workKey = :work WHERE contentKey = :old")
    suspend fun moveBookmarks(old: String, target: String, work: String)

    @Query("UPDATE OR IGNORE system_collections SET targetKey = :target, sourceKind = :source WHERE targetKey = :old AND targetKind = :kind")
    suspend fun moveCollection(old: String, target: String, kind: String, source: String)

    @Query("DELETE FROM system_collections WHERE targetKey = :key AND targetKind = :kind")
    suspend fun removeCollection(key: String, kind: String)

    @Query("UPDATE OR IGNORE hidden_work_entries SET targetKey = :target WHERE targetKey = :old AND targetKind = 'TRACK' AND workKey IN (:works)")
    suspend fun moveHiddenTrack(old: String, target: String, works: List<String>)

    @Query("DELETE FROM hidden_work_entries WHERE targetKey = :key AND targetKind = 'TRACK' AND workKey IN (:works)")
    suspend fun removeHiddenTrack(key: String, works: List<String>)

    @Query("SELECT * FROM hidden_work_entries WHERE workKey = :work AND targetKind = 'FOLDER'")
    suspend fun hiddenFolders(work: String): List<HiddenWorkEntryEntity>

    @Query("UPDATE OR IGNORE hidden_work_entries SET targetKey = :target WHERE workKey = :work AND targetKind = 'FOLDER' AND targetKey = :old")
    suspend fun moveHiddenFolder(work: String, old: String, target: String)

    @Query("DELETE FROM hidden_work_entries WHERE workKey = :work AND targetKind = 'FOLDER' AND targetKey = :old")
    suspend fun removeHiddenFolder(work: String, old: String)

    @Query("UPDATE OR IGNORE hidden_work_entries SET workKey = :target WHERE workKey = :old")
    suspend fun moveHiddenWork(old: String, target: String)

    @Query("DELETE FROM hidden_work_entries WHERE workKey = :key")
    suspend fun clearHiddenWork(key: String)

    @Query("UPDATE work_listening_prefs SET lastContentKey = :target WHERE lastContentKey = :old")
    suspend fun moveLastContent(old: String, target: String)

    @Query("DELETE FROM work_listening_prefs WHERE workKey = :key")
    suspend fun removeWorkPref(key: String)

    @Transaction
    suspend fun saveSpeed(key: String, speed: Float, now: Long) {
        val pref = workPref(key) ?: WorkListeningPrefEntity(key, updatedAtMs = now)
        saveWorkPref(pref.copy(playbackSpeed = speed, updatedAtMs = now))
    }
}
