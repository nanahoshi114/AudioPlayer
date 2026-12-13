package com.nanahoshi.audioplayer.data

import com.nanahoshi.audioplayer.data.db.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

internal class MemoryHistory : ListeningHistoryDao {
    val positions = mutableMapOf<String, ListeningProgressEntity>()
    val events = mutableMapOf<String, RecentPlaybackEntity>()
    val prefs = mutableMapOf<String, WorkListeningPrefEntity>()
    val shifts = mutableMapOf<Pair<String, String>, SubtitleOffsetPrefEntity>()

    override suspend fun saveProgress(row: ListeningProgressEntity) { positions[row.contentKey] = row }
    override suspend fun saveRecent(row: RecentPlaybackEntity) { events[row.workKey] = row }
    override suspend fun saveWorkPref(row: WorkListeningPrefEntity) { prefs[row.workKey] = row }
    override suspend fun saveOffset(row: SubtitleOffsetPrefEntity) { shifts[row.contentKey to row.subtitleSourceKey] = row }
    override suspend fun progress(key: String) = positions[key]
    override suspend fun deleteProgress(key: String) { positions.remove(key) }
    override suspend fun recent(limit: Int) = events.values.take(limit)
    override suspend fun clearRecentHistory() = events.clear()
    override suspend fun workPref(key: String) = prefs[key]
    override suspend fun offset(key: String, subtitle: String) = shifts[key to subtitle]
    override suspend fun offsets(key: String) = shifts.values.filter { it.contentKey == key }
    override suspend fun deleteOffsets(key: String) { shifts.keys.removeAll { it.first == key } }
    override suspend fun continueListeningWorks(limit: Int) = positions.values.take(limit)
    override suspend fun workListeningHint(workKey: String) = positions.values.firstOrNull { it.workKey == workKey }
}

class ListeningProgressPolicyTest {
    private val position = ListeningProgressEntity("c", "w", null, 6000, 30000, false, 1, "t", sourceKind = "LOCAL")
    private val event = RecentPlaybackEntity("w", "c", 1, "t", sourceKind = "LOCAL")

    @Test fun independentReadAndWriteMatrix() = runBlocking {
        for (resume in listOf(false, true)) for (history in listOf(false, true)) {
            val dao = MemoryHistory()
            val repo = ListeningProgressRepository(dao, MutableStateFlow(resume), MutableStateFlow(history))
            repo.upsertProgress(position.copy(artworkUrlSnapshot = "https://example.invalid/art?expires=1"))
            repo.upsertRecent(event, ListeningEvent.PLAY)
            assertEquals(resume, dao.positions.isNotEmpty())
            assertEquals(history, dao.events.isNotEmpty())
            assertNull(dao.progress("c")?.artworkUrlSnapshot)
            dao.saveRecent(event)
            dao.saveProgress(position)
            assertEquals(resume, repo.progress("c") != null)
            assertEquals(resume, repo.workListeningHint("w") != null)
            assertEquals(resume, repo.continueListeningWorks(1).isNotEmpty())
            assertEquals(history, repo.recentPlayback(1).isNotEmpty())
        }
    }

    @Test fun restoreNeverLogsAndClearDoesNotDestroyResume() = runBlocking {
        val dao = MemoryHistory()
        val resume = MutableStateFlow(true)
        val history = MutableStateFlow(true)
        val repo = ListeningProgressRepository(dao, resume, history)
        repo.upsertProgress(position)
        repo.upsertRecent(event, ListeningEvent.PLAY)
        history.value = false
        resume.value = false
        repo.upsertProgress(position.copy(positionMs = 0))
        repo.clearRecentHistory()
        history.value = true
        resume.value = true
        for (cause in listOf(ListeningEvent.UNDO, ListeningEvent.TRIAL_EXIT, ListeningEvent.COLD_RESTORE)) {
            repo.upsertRecent(event, cause)
        }
        assertTrue(repo.recentPlayback(5).isEmpty())
        assertEquals(position, repo.progress("c"))
        repo.upsertRecent(event, ListeningEvent.PLAY)
        assertEquals(event, repo.recentPlayback(1).single())
    }
}
