package com.nanahoshi.audioplayer.playback

import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.nanahoshi.audioplayer.asmr.AsmrClient
import com.nanahoshi.audioplayer.bilibili.BilibiliClient
import com.nanahoshi.audioplayer.data.CredentialStore
import com.nanahoshi.audioplayer.data.LibraryRepository
import com.nanahoshi.audioplayer.data.TrackSource
import com.nanahoshi.audioplayer.data.db.PlaybackStateEntity
import com.nanahoshi.audioplayer.data.db.TrackEntity
import com.nanahoshi.audioplayer.dlsite.DlsiteClient
import com.nanahoshi.audioplayer.dlsite.RemotePlayable
import com.nanahoshi.audioplayer.withIsolatedApp
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MixedQueueTransactionAndroidTest {
    @Test fun duplicatesAnchorFallbackAndSelectionRollback() = runBlocking {
        withIsolatedApp { app ->
            val db = app.inMemoryDatabase()
            try {
                val credentials = CredentialStore(app)
                val library = LibraryRepository(app, db, BilibiliClient(credentials), AsmrClient(), DlsiteClient(credentials))
                val track = TrackEntity(
                    source = TrackSource.LOCAL, title = "A", artist = null, durationMs = 60000,
                    coverUri = null, localUri = "/fixture/a", bvid = null, cid = null, page = null, addedAt = 1,
                )
                val id = db.tracks().insert(track)
                val a = QueuePlayable.Saved(track.copy(id = id))
                val b = QueuePlayable.Remote(RemotePlayable(
                    "B", null, null, "https://www.youtube.com/watch?v=AbC", TrackSource.YOUTUBE, "", workno = "AbC",
                ))
                val ids = library.writeMixedQueue(listOf(a, b, a), true, 1, 7890)
                val selected = PlaybackStateEntity(queueItemId = ids[1], positionMs = 7890)
                assertEquals(selected, db.queue().playbackState())
                val inserted = library.insertMixedQueueAfter(ids[1], listOf(a, a))
                assertEquals(2, inserted.index)
                assertNotEquals(inserted.queueItemIds.first(), inserted.queueItemIds.last())
                assertEquals(ids.take(2) + inserted.queueItemIds + ids.last(), db.queue().items().map { it.id })
                assertEquals(2, library.insertMixedQueueAfter(Long.MAX_VALUE, listOf(b)).index)
                val before = db.queue().items()
                val rolledBack = runCatching {
                    db.withTransaction {
                        library.writeMixedQueue(listOf(b), true, 0, 10)
                        error("rollback")
                    }
                }.exceptionOrNull()
                assertEquals("rollback", rolledBack?.message)
                assertEquals(before, db.queue().items())
                assertEquals(selected, db.queue().playbackState())
                assertEquals(setOf(id), library.existingTrackIds(setOf(id, Long.MAX_VALUE)))
            } finally {
                db.close()
            }
        }
    }
}
