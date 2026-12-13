package com.nanahoshi.audioplayer.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.nanahoshi.audioplayer.asmr.AsmrClient
import com.nanahoshi.audioplayer.bilibili.BilibiliClient
import com.nanahoshi.audioplayer.data.*
import com.nanahoshi.audioplayer.data.db.*
import com.nanahoshi.audioplayer.dlsite.DlsiteClient
import com.nanahoshi.audioplayer.withIsolatedApp
import java.lang.reflect.Proxy
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TrialCoordinationAndroidTest {
    // Only the Media3 transport is simulated. Room, client dispatch, trial ownership,
    // queue commits and sleep expiry all use the application implementations.
    private class Transport : SleepOutput {
        var timeline = emptyList<MediaItem>()
        var index = 0
        var ended = false
        override val mediaId get() = timeline.getOrNull(index)?.mediaId
        override val durationMs = 90_000L
        override var positionMs = 0L
        override var playing = true
        override var volume = .8f
        override var pauseAtEnd = false
        override fun pause() { playing = false }

        @Suppress("UNCHECKED_CAST")
        val player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, args ->
            when (method.name) {
                "getCurrentMediaItem" -> timeline.getOrNull(index)
                "getCurrentMediaItemIndex" -> index
                "getMediaItemCount" -> timeline.size
                "getMediaItemAt" -> timeline[args!![0] as Int]
                "getCurrentPosition" -> positionMs
                "getDuration" -> 90_000L
                "getRepeatMode" -> Player.REPEAT_MODE_OFF
                "getPlayWhenReady", "isPlaying" -> playing
                "getPlaybackState" -> if (ended) Player.STATE_ENDED else Player.STATE_READY
                "getVolume" -> volume
                "setPlayWhenReady" -> { playing = args!![0] as Boolean }
                "setMediaItem" -> {
                    timeline = listOf(args!![0] as MediaItem)
                    index = 0
                    positionMs = 0
                    ended = false
                }
                "setMediaItems" -> {
                    timeline = args!![0] as List<MediaItem>
                    index = args[1] as Int
                    positionMs = args[2] as Long
                    ended = false
                }
                "pause" -> pause()
                "play" -> { playing = true }
                "prepare", "setRepeatMode" -> Unit
                else -> error(method.name)
            }
        } as Player
    }

    @Test fun detachedHistoryUsesPositionButAnExistingRootNeverFallsThroughHiddenItems() = runBlocking {
        withIsolatedApp { app ->
            val db = app.inMemoryDatabase()
            try {
                val credentials = CredentialStore(app)
                val library = LibraryRepository(app, db, BilibiliClient(credentials), AsmrClient(), DlsiteClient(credentials))
                val privacy = PrivacyPreferences(app)
                val client = PlayerClient(app, library, privacy, controller = Transport().player)
                val resolver = ContentIdentityResolver(app, db)
                val hidden = HiddenWorkEntriesRepository(db, resolver)
                val collections = SystemCollectionRepository(db, privacy, resolver, client,
                    BookmarkRepository(db.history(), resolver, client), library, hidden)
                val bvid = "BV1abcdefghj"
                val recent = RecentPlaybackEntity("bili:work:$bvid", "bili:$bvid:cid:10", 1, "title", sourceKind = "BILIBILI")
                db.history().saveProgress(ListeningProgressEntity(recent.contentKey, recent.workKey,
                    positionMs = 12_000, durationMs = 90_000, completed = false, lastPlayedAtMs = 1,
                    titleSnapshot = "part", sourceKind = "BILIBILI"))
                val detached = collections.recentIntent(recent) as PlaybackIntent.PlayAtPosition
                assertEquals(12_000L, detached.positionMs)
                assertTrue(detached.target is QueuePlayable.Remote)
                val folder = db.folders().insert(FolderEntity(name = "video", position = 0, biliBvid = bvid))
                suspend fun add(cid: Long, page: Int) = db.tracks().insert(TrackEntity(
                    0, TrackSource.BILIBILI, "part", null, 90000, null, null, bvid, cid, page, 0, folder))
                val later = add(10, 2)
                val first = add(11, 1)
                val context = collections.recentIntent(recent) as PlaybackIntent.ReplaceContext
                assertEquals(listOf(first, later), context.items.map { (it as QueuePlayable.Saved).track.id })
                assertEquals(1, context.startIndex)
                assertTrue(hidden.setHidden(folder, WorkEntryKind.TRACK, later, true))
                val fallback = collections.recentIntent(recent) as PlaybackIntent.ReplaceContext
                assertEquals(0, fallback.startIndex)
                assertNull(fallback.explicitPositionMs)
                assertTrue(hidden.setHidden(folder, WorkEntryKind.TRACK, first, true))
                assertNull(collections.recentIntent(recent))
            } finally {
                db.close()
            }
        }
    }

    @Test fun failedAssetsAndNaturalTrialEndRestoreFormalTimelineDuringFade() = runBlocking {
        withIsolatedApp { app ->
            val db = app.inMemoryDatabase()
            try {
                val credentials = CredentialStore(app)
                val library = LibraryRepository(app, db, BilibiliClient(credentials), AsmrClient(), DlsiteClient(credentials))
                val privacy = PrivacyPreferences(app)
                val transport = Transport()
                val client = PlayerClient(app, library, privacy, controller = transport.player)
                val resolver = ContentIdentityResolver(app, db)
                val bookmarks = BookmarkRepository(db.history(), resolver, client)
                val collections = SystemCollectionRepository(db, privacy, resolver, client, bookmarks,
                    library, HiddenWorkEntriesRepository(db, resolver))
                val audio = TrackEntity(0, TrackSource.BILIBILI, "part", null, 90000, null,
                    null, "BV1abcdefghj", 123L, 1, 0)
                val part = QueuePlayable.Saved(audio.copy(id = db.tracks().insert(audio)))
                val queueIds = library.writeMixedQueue(listOf(part, part), true, 1, 17_000)
                withContext(Dispatchers.Main) {
                    val coordinator = client.coordinator
                    coordinator.coldRestore(transport.player, coordinator.ownership.queueGeneration)
                    transport.player.play()
                    assertEquals(queueIds[1].toString(), transport.mediaId)
                    var now = 0L
                    val timer = SleepTimerCoordinator(this, transport, coordinator.sleepSignals,
                        coordinator.ownership, { now }, chapterEnd = { _, _, _ -> null })
                    coordinator.sleep = timer
                    try {
                        client.dispatch(PlaybackIntent.StartTrial(part, null, "trial")).join()
                        assertTrue(isTrialMediaId(transport.mediaId))
                        assertNotNull(client.trialSession.value)
                        val missing = UserBookmarkEntity(contentKey = "local:/missing/never.wav",
                            workKey = "local:/missing", positionMs = 20, note = "", createdAtMs = 0)
                        assertFalse(bookmarks.jump(missing))
                        var notices = 0
                        collections.play(SystemCollectionEntity("FAVORITE", missing.contentKey, "TRACK",
                            "missing", sourceKind = "LOCAL", addedAtMs = 1)) { notices++ }
                        assertEquals(1, notices)
                        timer.minutes(20_000)
                        yield()
                        now = 10_000
                        withTimeout(3000) { while (transport.volume == .8f) delay(10) }
                        assertEquals(.4f, transport.player.volume, .001f)
                        transport.ended = true
                        transport.playing = false
                        requireNotNull(client.naturalEnd(transport.mediaId)).join()
                        assertNull(client.trialSession.value)
                        assertEquals(queueIds.map { it.toString() }, transport.timeline.map { it.mediaId })
                        assertEquals(queueIds[1].toString(), transport.mediaId)
                        assertEquals(17_000L, transport.player.currentPosition)
                        assertTrue(transport.player.playWhenReady)
                        assertEquals(SleepTimerState.Minutes(20_000), client.sleepTimerState.value)
                        now = 20_000
                        withTimeout(3000) { while (transport.playing) delay(10) }
                        assertEquals(.8f, transport.player.volume, 0f)
                        assertEquals(SleepTimerState.Off, client.sleepTimerState.value)
                    } finally {
                        timer.cancel()
                    }
                }
            } finally {
                db.close()
            }
        }
    }
}
