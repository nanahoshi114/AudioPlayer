package com.nanahoshi.audioplayer.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

// Prefer an exact match. A stripped legacy key may resolve only one work in its namespace.
private const val ORIGINAL_WORK_KEY = """
    COALESCE(
        (SELECT workno FROM dlsite_original_works WHERE workno = :workno),
        (SELECT MIN(workno) FROM dlsite_original_works
         WHERE substr(workno, 1, 2) = substr(:workno, 1, 2)
           AND ltrim(substr(workno, 3), '0') = ltrim(substr(:workno, 3), '0')
           AND (substr(workno, 3, 1) != '0' OR substr(:workno, 3, 1) != '0')
         GROUP BY substr(workno, 1, 2) HAVING COUNT(*) = 1),
        :workno
    )
"""

@Dao
interface DlsiteOriginalDao {
    @Query("SELECT * FROM dlsite_original_works WHERE workno = $ORIGINAL_WORK_KEY")
    suspend fun work(workno: String): DlsiteOriginalWorkEntity?

    @Query("SELECT * FROM dlsite_original_works WHERE workno = $ORIGINAL_WORK_KEY")
    fun observeWork(workno: String): Flow<DlsiteOriginalWorkEntity?>

    @Query("SELECT * FROM dlsite_original_works")
    suspend fun works(): List<DlsiteOriginalWorkEntity>

    @Query("SELECT * FROM dlsite_original_entries WHERE workno = $ORIGINAL_WORK_KEY")
    suspend fun entries(workno: String): List<DlsiteOriginalEntryEntity>

    @Query("SELECT * FROM dlsite_original_entries")
    suspend fun allEntries(): List<DlsiteOriginalEntryEntity>

    @Query("SELECT * FROM dlsite_original_entries")
    fun observeEntries(): Flow<List<DlsiteOriginalEntryEntity>>

    @Query("SELECT * FROM dlsite_original_entries WHERE localPath = :path GROUP BY localPath HAVING COUNT(*) = 1")
    suspend fun entryForPath(path: String): DlsiteOriginalEntryEntity?

    @Query("SELECT * FROM dlsite_original_entries WHERE trackId = :trackId LIMIT 1")
    suspend fun entryForTrack(trackId: Long): DlsiteOriginalEntryEntity?

    @Query("SELECT * FROM dlsite_original_entries WHERE workno = $ORIGINAL_WORK_KEY AND playFileKey = :key GROUP BY workno HAVING COUNT(*) = 1")
    suspend fun entryForPlay(workno: String, key: String): DlsiteOriginalEntryEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertWork(work: DlsiteOriginalWorkEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertEntries(entries: List<DlsiteOriginalEntryEntity>)

    @Query("DELETE FROM dlsite_original_works WHERE workno = :workno")
    suspend fun deleteWork(workno: String)

    @Query("DELETE FROM dlsite_original_entries WHERE workno = :workno")
    suspend fun deleteEntries(workno: String)
}