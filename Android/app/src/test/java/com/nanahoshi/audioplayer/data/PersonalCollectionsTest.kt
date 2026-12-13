package com.nanahoshi.audioplayer.data

import com.nanahoshi.audioplayer.data.db.*
import com.nanahoshi.audioplayer.ui.playlist.SystemTabs
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PersonalCollectionsTest {
    private val identity = ContentIdentity("yt:id", "yt:id", TrackSource.YOUTUBE)

    @Test fun typesAndKindsIsolateSameKeyAcrossTabs() {
        val rows = SystemCollectionType.entries.flatMap { type ->
            CollectionTargetKind.entries.map { CollectionTarget(identity, it, "title").row(type, 1) }
        }
        assertEquals(4, rows.map { Triple(it.collectionType, it.targetKey, it.targetKind) }.distinct().size)
        val tabs = SystemTabs(rows.take(2), rows.drop(2))
        assertTrue(tabs.favorites.all { it.collectionType == "FAVORITE" })
        assertTrue(tabs.watchLater.all { it.collectionType == "WATCH_LATER" })
        assertEquals(identity, tabs.favorites.first().trackIdentity())
    }

    @Test fun detachedTrackIdentityRetainsZeros() {
        val id = ContentIdentity("dlsite:VJ000001:play:x", "dlsite:VJ:VJ000001", TrackSource.DLSITE)
        assertEquals(id, CollectionTarget(id, CollectionTargetKind.TRACK, "title")
            .row(SystemCollectionType.FAVORITE, 0).trackIdentity())
    }

    @Test fun disabledHistoryDoesNotSubscribeToRows() = runBlocking {
        val enabled = MutableStateFlow(false)
        var subscriptions = 0
        val item = RecentPlaybackEntity("yt:id", "yt:id", 1, "title", sourceKind = "YOUTUBE")
        val recent = recentWhenEnabled(enabled, flow { subscriptions++; emit(listOf(item)) })
        assertTrue(recent.first().isEmpty())
        assertEquals(0, subscriptions)
        enabled.value = true
        assertEquals(listOf(item), recent.first())
        enabled.value = false
        assertTrue(recent.first().isEmpty())
    }

    @Test fun defaultPreferenceIsIndependentOfResumeAndSpeed() = runBlocking {
        val dao = MemoryHistory()
        val repo = ListeningProgressRepository(dao, MutableStateFlow(false), MutableStateFlow(false))
        val previous = WorkListeningPrefEntity("w", lastFolderId = 7, playbackSpeed = 1.5f, updatedAtMs = 0)
        dao.saveWorkPref(previous)
        val key = FolderIdentity("w", listOf("a"))
        repo.setDefaultFolder("w", 8, key)
        assertEquals(key.key, repo.workPref("w")?.defaultFolderKey)
        assertNull(repo.workPref("w")?.lastFolderId)
        repo.clearDefaultFolder("w")
        assertEquals(previous, dao.workPref("w")?.copy(updatedAtMs = 0))
    }

    @Test fun emptyPlaylistAcceptsDistinctExistingTracksInOrder() {
        assertEquals(listOf(5L, 3L), playlistAdditions(listOf(5, 3, 5, 9, -1), setOf(5, 3), emptySet()))
        assertEquals(listOf(3L), playlistAdditions(listOf(5, 3), setOf(5, 3), setOf(5)))
    }
}
