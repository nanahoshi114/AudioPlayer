package com.nanahoshi.audioplayer.data

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.nanahoshi.audioplayer.assertSchemaMatchesFresh
import com.nanahoshi.audioplayer.data.db.AppDatabase
import com.nanahoshi.audioplayer.data.db.DownloadEntity
import com.nanahoshi.audioplayer.data.db.DownloadStatus
import com.nanahoshi.audioplayer.data.db.ListeningProgressEntity
import com.nanahoshi.audioplayer.data.db.TrackEntity
import com.nanahoshi.audioplayer.withIsolatedApp
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class Migration25To26AndroidTest {
    @Test
    fun resolvesSavedThenReadableCopyThenRemoteAndRejectsMissingLocal() = runBlocking {
        withIsolatedApp { app ->
            val db = app.inMemoryDatabase()
            try {
                val resolver = ContentIdentityResolver(app, db)
                val file = app.filesDir.resolve("fixture.m4a").apply { writeBytes(byteArrayOf(1)) }
                val track = TrackEntity(
                    source = TrackSource.YOUTUBE, title = "item", artist = null, durationMs = 30000,
                    coverUri = null, localUri = null, bvid = null, cid = null, page = null, addedAt = 0,
                    youtubeVideoId = "AbC123",
                )
                val identity = requireNotNull(ContentIdentity.resolve(track))
                val id = db.tracks().insert(track)
                db.downloads().insert(DownloadEntity(
                    trackId = id, title = "copy", bytesDone = 1, bytesTotal = 1, status = DownloadStatus.DONE,
                    error = null, source = "YOUTUBE", workKey = "AbC123", fileKey = "audio", localPath = file.path,
                ))
                assertEquals(PlayableResolution.Saved(track.copy(id = id)), resolver.resolvePlayable(identity))
                db.tracks().delete(id)
                assertEquals(PlayableResolution.Offline(file.path), resolver.resolvePlayable(identity))
                file.writeBytes(byteArrayOf())
                val remote = resolver.resolvePlayable(identity) as PlayableResolution.Remote
                assertEquals(identity, ContentIdentity.resolve(remote.item))
                val local = requireNotNull(ContentIdentity.resolve(track.copy(source = TrackSource.LOCAL, localUri = file.path)))
                assertEquals(PlayableResolution.Unavailable, resolver.resolvePlayable(local))
            } finally {
                db.close()
            }
        }
    }

    @Test
    fun preservesQueueAndMatchesFreshSchema() = runBlocking {
        withIsolatedApp { app ->
            val name = "upgrade.db"
            val seed = Room.databaseBuilder(app, AppDatabase::class.java, name).build()
            try {
                assertEquals(27, seed.openHelper.writableDatabase.version)
            } finally {
                seed.close()
            }
            SQLiteDatabase.openDatabase(app.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READWRITE).use { old ->
                old.removeV26SchemaChanges()
                old.execSQL("INSERT INTO folders(id,name,position,asmrWorkId,asmrSourceId) VALUES(1,'root',0,99999,'RJ00123456')")
                old.execSQL("INSERT INTO folders(id,parentId,name,position) VALUES(2,1,'child',0)")
                old.execSQL("""
                    INSERT INTO tracks(id,source,title,durationMs,addedAt,folderId,asmrWorkId,fileHash)
                    VALUES(7,'ASMR','voice',30000,1,2,99999,'asmr:abc')
                """)
                old.execSQL("INSERT INTO queue_items(id,trackId,position) VALUES(8,7,0)")
                old.execSQL("INSERT INTO queue_items(id,position,source,workno,fileKey) VALUES(9,1,'YOUTUBE','aBc','audio')")
                old.execSQL("INSERT INTO queue_items(id,position,source,workno,fileKey) VALUES(10,2,'ASMR','99999','abc')")
                old.execSQL("INSERT INTO queue_items(id,position,source,workno,fileKey) VALUES(11,3,'ASMR','99999','other')")
                old.execSQL("INSERT INTO playback_state(id,queueItemId,positionMs) VALUES(0,8,6500)")
                old.version = 25
            }
            val db = Room.databaseBuilder(app, AppDatabase::class.java, name)
                .addMigrations(AppDatabase.MIGRATION_25_26, AppDatabase.MIGRATION_26_27).build()
            try {
                assertEquals(27, db.openHelper.writableDatabase.version)
                assertSchemaMatchesFresh(db, app)
                val queue = db.queue().snapshot()
                assertEquals(queue, db.queue().observe().first())
                assertEquals(listOf(8L, 9L, 10L, 11L), queue.map { it.queueItemId })
                assertNull(db.queue().items().first().workSourceId)
                assertEquals("asmr:RJ00123456:key:abc", ContentIdentity.resolve(queue.first())?.contentKey)
                assertEquals("yt:aBc", ContentIdentity.resolve(queue[1])?.contentKey)
                assertEquals("RJ00123456", queue[2].workSourceId)
                assertEquals(ContentIdentity.resolve(queue.first()), ContentIdentity.resolve(queue[2]))
                assertNull(queue[3].workSourceId)
                assertTrue(queue[3].hasUnresolvedAsmrIdentity())
                db.tracks().insert(TrackEntity(
                    source = TrackSource.ASMR, title = "other", artist = null, durationMs = 15000,
                    coverUri = null, localUri = null, bvid = null, cid = null, page = null, addedAt = 2,
                    folderId = 2L, asmrWorkId = 99999L, fileHash = "asmr:other",
                ))
                val deferred = db.queue().snapshot()
                assertEquals(deferred, db.queue().observe().first())
                assertEquals("RJ00123456", deferred[3].workSourceId)
                assertEquals("asmr:RJ00123456:key:other", ContentIdentity.resolve(deferred[3])?.contentKey)
                assertEquals(6500L, db.queue().playbackState()?.positionMs)
                val progress = ListeningProgressEntity("key", "work", 7, 6500, 30000, false, 1, "voice", sourceKind = "ASMR")
                db.history().saveProgress(progress)
                db.tracks().delete(7)
                assertEquals(progress.copy(trackId = null), db.history().progress("key"))
            } finally {
                db.close()
            }
        }
    }
}
