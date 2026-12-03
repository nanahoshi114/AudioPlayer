package com.nanahoshi.audioplayer.japaneseasmr

import com.nanahoshi.audioplayer.data.TrackSource
import com.nanahoshi.audioplayer.data.db.JaDownloadDao
import com.nanahoshi.audioplayer.data.db.JaDownloadEntryEntity
import com.nanahoshi.audioplayer.data.db.JaDownloadPackageEntity
import com.nanahoshi.audioplayer.data.db.JaDownloadWorkEntity
import com.nanahoshi.audioplayer.data.db.JapaneseAsmrDao
import com.nanahoshi.audioplayer.data.db.JapaneseAsmrMediaEntity
import com.nanahoshi.audioplayer.data.db.JapaneseAsmrPostEntity
import com.nanahoshi.audioplayer.data.db.QueuedTrack
import com.nanahoshi.audioplayer.data.db.TrackDao
import com.nanahoshi.audioplayer.data.db.TrackEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class JaChapterResolverTest {
    @Test
    fun savedLegacySnapshotResolvesWholeWorkWithoutAnyMediaRows() = runBlocking {
        val db = FakeStores(
            initialPosts = listOf(post("100", "RJ01234567", JaChapterState.READY, encodedChapters, null)),
            initialEntries = listOf(entry("RJ01234567", "100", "RJ01234567.m4a", trackId = 10L)),
            initialTracks = listOf(
                track(10L, remoteUrl = "japaneseasmr://file?rj=RJ01234567&path=RJ01234567.m4a", durationMs = 2_000_000L),
            ),
        )
        val resolver = JaChapterResolver(db.ja, db.downloads, db.tracks, fetchArticle = {
            error("Legacy whole-work chapters must resolve offline")
        })
        assertEquals(sampleChapters, resolver.resolve(db.tracks.getById(10L)))
    }

    private val sampleChapters = listOf(
        JaChapter(0L, "Prologue"),
        JaChapter(600_000L, "Main"),
        JaChapter(1_800_000L, "Epilogue"),
    )
    private val encodedChapters = Json.encodeToString(sampleChapters)

    @Test
    fun splitUriAlwaysReturnsEmptyWithoutTouchingOnlineFetcher() = runBlocking {
        val db = FakeStores(
            initialPosts = listOf(post("100", "RJ01234567", JaChapterState.READY, encodedChapters, "t:main")),
            initialMedia = listOf(media("100", "t:main", 2_000_000L, encodedChapters, trackId = 1L)),
            initialEntries = listOf(entry("RJ01234567", "100", "RJ01234567.mp3", trackId = 1L, localPath = "/whole.mp3")),
            initialTracks = listOf(track(99L, remoteUrl = jaSplitChapterIdentity("RJ01234567", "k", "v1"), durationMs = 2_000_000L)),
        )
        var fetched = false
        val resolver = JaChapterResolver(db.ja, db.downloads, db.tracks, fetchArticle = {
            fetched = true
            error("must not fetch online")
        })
        val queuedSplit = queued(
            trackId = 99L,
            remoteUrl = jaSplitChapterIdentity("RJ01234567", "k", "v1"),
            workno = "100",
            fileKey = "t:main",
            durationMs = 2_000_000L,
        )
        assertTrue(resolver.resolve(queuedSplit).isEmpty())
        assertTrue(resolver.resolve(db.tracks.getById(99L)).isEmpty())
        assertTrue(!fetched)
    }

    @Test
    fun wholeWorkFileSupportsThreeStatesAndNeverFetchesOnline() = runBlocking {
        val db = FakeStores()
        var fetched = false
        val resolver = JaChapterResolver(
            db.ja,
            db.downloads,
            db.tracks,
            fetchArticle = {
                fetched = true
                error("file path must stay offline")
            },
            readDurationMs = { path -> if (path == "/files/RJ01234567.m4a") 2_000_000L else null },
        )

        db.posts["100"] = post("100", "RJ01234567", JaChapterState.READY, encodedChapters, "t:main")
        db.media["100" to "t:main"] = media("100", "t:main", 2_005_000L, encodedChapters)
        db.entries["RJ01234567" to "RJ01234567.m4a"] = entry(
            rj = "RJ01234567",
            postId = "100",
            relativePath = "RJ01234567.m4a",
            localPath = "/files/RJ01234567.m4a",
        )
        val unlibraryRow = queued(
            trackId = null,
            remoteUrl = "japaneseasmr://file?rj=RJ01234567&path=RJ01234567.m4a",
            workno = "RJ01234567",
            fileKey = "RJ01234567.m4a",
            durationMs = 0L,
            localUri = "/files/RJ01234567.m4a",
        )
        assertEquals(sampleChapters, resolver.resolve(unlibraryRow))

        // EMPTY state blocks fallback even if legacy media row has chapters.
        db.posts["100"] = post("100", "RJ01234567", JaChapterState.EMPTY, null, null)
        assertTrue(resolver.resolve(unlibraryRow).isEmpty())

        // null state (v24 legacy) falls back only when mediaForPost has exactly 1 row with chapters.
        db.posts["100"] = post("100", "RJ01234567", null, null, null)
        assertEquals(sampleChapters, resolver.resolve(unlibraryRow))

        db.media["100" to "t:second"] = media("100", "t:second", 100_000L, null)
        assertTrue(resolver.resolve(unlibraryRow).isEmpty())
        assertTrue(!fetched)
    }

    @Test
    fun wholeWorkFileForbidsCrossPostGuessingAndRejectsTrimmedOrMismatchedSingleFile() = runBlocking {
        val db = FakeStores(
            initialPosts = listOf(
                post("100", "RJ01234567", JaChapterState.EMPTY, null, null),
                post("200", "RJ01234567", JaChapterState.READY, encodedChapters, "t:other"),
            ),
            initialMedia = listOf(media("200", "t:other", 2_000_000L, encodedChapters)),
            initialEntries = listOf(
                entry("RJ01234567", "100", "RJ01234567.m4a", trackId = 10L, localPath = "/files/RJ01234567.m4a"),
                entry("RJ01234567", "200", "other/RJ01234567.m4a", trackId = 20L, localPath = "/files/other.m4a"),
            ),
            initialTracks = listOf(
                track(10L, remoteUrl = "japaneseasmr://file?rj=RJ01234567&path=RJ01234567.m4a", durationMs = 2_000_000L),
                track(20L, remoteUrl = "japaneseasmr://file?rj=RJ01234567&path=other%2FRJ01234567.m4a", durationMs = 1_700_000L),
            ),
        )
        val resolver = JaChapterResolver(db.ja, db.downloads, db.tracks)
        assertTrue(resolver.resolve(db.tracks.getById(10L)).isEmpty())
        // Trimmed file: last chapter startMs (1_800_000) >= durationMs (1_700_000)
        assertTrue(resolver.resolve(db.tracks.getById(20L)).isEmpty())

        // Single file exceeding 30s tolerance against refMs
        db.tracksMap[20L] = track(20L, remoteUrl = "japaneseasmr://file?rj=RJ01234567&path=other%2FRJ01234567.m4a", durationMs = 2_100_000L)
        assertTrue(resolver.resolve(db.tracks.getById(20L)).isEmpty())
    }

    @Test
    fun multiAudioBatchProtectsAgainstBlindSpotsAndNonMasterFiles() = runBlocking {
        val db = FakeStores(
            initialPosts = listOf(post("100", "RJ01234567", JaChapterState.READY, encodedChapters, "t:main")),
            initialMedia = listOf(media("100", "t:main", 2_000_000L, encodedChapters)),
            initialEntries = listOf(
                entry("RJ01234567", "100", "main/rj_0123-4567.m4a", trackId = 1L, localPath = "/files/master.m4a"),
                entry("RJ01234567", "100", "tracks/01_intro.m4a", trackId = 2L, localPath = "/files/01.m4a"),
                entry("RJ01234567", "100", "tracks/02_main.m4a", trackId = 3L, localPath = "/files/02.m4a"),
            ),
            initialTracks = listOf(
                track(1L, remoteUrl = "japaneseasmr://file?rj=RJ01234567&path=main%2Frj_0123-4567.m4a", durationMs = 2_000_000L),
                track(2L, remoteUrl = "japaneseasmr://file?rj=RJ01234567&path=tracks%2F01_intro.m4a", durationMs = 600_000L),
                track(3L, remoteUrl = "japaneseasmr://file?rj=RJ01234567&path=tracks%2F02_main.m4a", durationMs = 1_200_000L),
            ),
        )
        val resolver = JaChapterResolver(db.ja, db.downloads, db.tracks)
        // Master file normalized stem matches RJ01234567, all sibling durations > 0, unique longest & >= 1.3x
        assertEquals(sampleChapters, resolver.resolve(db.tracks.getById(1L)))
        // Sub-track does not match RJ stem
        assertTrue(resolver.resolve(db.tracks.getById(2L)).isEmpty())

        // Blind spot: sibling track has unknown duration 0 and unreadable local file -> must fail
        db.tracksMap[3L] = track(3L, remoteUrl = "japaneseasmr://file?rj=RJ01234567&path=tracks%2F02_main.m4a", durationMs = 0L)
        assertTrue(resolver.resolve(db.tracks.getById(1L)).isEmpty())

        // Not uniquely longest: sibling has same duration
        db.tracksMap[3L] = track(3L, remoteUrl = "japaneseasmr://file?rj=RJ01234567&path=tracks%2F02_main.m4a", durationMs = 2_000_000L)
        assertTrue(resolver.resolve(db.tracks.getById(1L)).isEmpty())

        // Leading zero mismatch on RJ stem
        db.entries.remove("RJ01234567" to "main/rj_0123-4567.m4a")
        db.entries["RJ01234567" to "main/RJ1234567.m4a"] = entry("RJ01234567", "100", "main/RJ1234567.m4a", trackId = 1L)
        db.tracksMap[3L] = track(3L, remoteUrl = "japaneseasmr://file?rj=RJ01234567&path=tracks%2F02_main.m4a", durationMs = 1_200_000L)
        assertTrue(resolver.resolve(db.tracks.getById(1L)).isEmpty())
    }

    @Test
    fun onlineAudioUsesSavedMediaOrFallsBackToArticleFetcher() = runBlocking {
        val db = FakeStores(
            initialMedia = listOf(media("100", "t:saved", 2_000_000L, encodedChapters)),
        )
        var fetchedPost: String? = null
        val resolver = JaChapterResolver(db.ja, db.downloads, db.tracks, fetchArticle = { postId ->
            fetchedPost = postId
            JaArticle(
                JaPostRef(postId, "RJ01234567", "title", null, JapaneseAsmrClient.postUrl(postId), null),
                emptyList(),
                listOf(JaMediaRef("t:online", "online", listOf(JaCandidate("https://a.invalid/1.mp3", null)), sampleChapters)),
            )
        })
        assertEquals(
            sampleChapters,
            resolver.resolve(queued(trackId = null, remoteUrl = null, workno = "100", fileKey = "t:saved")),
        )
        assertEquals(null, fetchedPost)
        assertEquals(
            sampleChapters,
            resolver.resolve(queued(trackId = null, remoteUrl = null, workno = "100", fileKey = "t:online")),
        )
        assertEquals("100", fetchedPost)
    }

    private fun post(postId: String, rj: String, state: String?, chapters: String?, mediaKey: String?) =
        JapaneseAsmrPostEntity(
            postId = postId,
            rootFolderId = 1L,
            articleFolderId = null,
            rj = rj,
            title = "Post $postId",
            coverUri = null,
            publishedAt = null,
            url = JapaneseAsmrClient.postUrl(postId),
            refreshedAt = null,
            chapterState = state,
            chapters = chapters,
            chapterMediaKey = mediaKey,
        )

    private fun media(postId: String, key: String, durationMs: Long, chapters: String?, trackId: Long? = null) =
        JapaneseAsmrMediaEntity(
            postId = postId,
            mediaKey = key,
            trackId = trackId,
            kind = JaMediaKind.DIRECT.name,
            title = key,
            durationMs = durationMs,
            chapters = chapters,
        )

    private fun entry(
        rj: String,
        postId: String,
        relativePath: String,
        trackId: Long? = null,
        localPath: String? = null,
    ) = JaDownloadEntryEntity(
        rj = rj,
        postId = postId,
        relativePath = relativePath,
        kind = "AUDIO",
        size = 1024L,
        sha256 = null,
        localPath = localPath,
        packageKey = null,
        trackId = trackId,
    )

    private fun track(id: Long, remoteUrl: String? = null, durationMs: Long = 0L, localUri: String? = null) =
        TrackEntity(
            id = id,
            source = TrackSource.JAPANESE_ASMR,
            title = "Track $id",
            artist = null,
            durationMs = durationMs,
            coverUri = null,
            localUri = localUri,
            bvid = null,
            cid = null,
            page = null,
            addedAt = 0L,
            remoteUrl = remoteUrl,
        )

    private fun queued(
        trackId: Long?,
        remoteUrl: String?,
        workno: String?,
        fileKey: String?,
        durationMs: Long = 0L,
        localUri: String? = null,
    ) = QueuedTrack(
        queueItemId = 1L,
        position = 0,
        trackId = trackId,
        source = TrackSource.JAPANESE_ASMR,
        title = "Queued",
        artist = null,
        durationMs = durationMs,
        coverUri = null,
        localUri = localUri,
        bvid = null,
        cid = null,
        page = null,
        remoteUrl = remoteUrl,
        referer = null,
        workno = workno,
        fileKey = fileKey,
    )

    private class FakeStores(
        initialPosts: List<JapaneseAsmrPostEntity> = emptyList(),
        initialMedia: List<JapaneseAsmrMediaEntity> = emptyList(),
        initialEntries: List<JaDownloadEntryEntity> = emptyList(),
        initialTracks: List<TrackEntity> = emptyList(),
    ) {
        val posts = initialPosts.associateBy { it.postId }.toMutableMap()
        val media = initialMedia.associateBy { it.postId to it.mediaKey }.toMutableMap()
        val entries = initialEntries.associateBy { it.rj to it.relativePath }.toMutableMap()
        val tracksMap = initialTracks.associateBy { it.id }.toMutableMap()

        val ja = object : JapaneseAsmrDao {
            override suspend fun post(postId: String) = this@FakeStores.posts[postId]
            override suspend fun postsForRoot(rootId: Long) = this@FakeStores.posts.values.filter { it.rootFolderId == rootId }
            override suspend fun covers() = emptyList<String>()
            override suspend fun media(postId: String, key: String) = this@FakeStores.media[postId to key]
            override suspend fun mediaForPost(postId: String) = this@FakeStores.media.values.filter { it.postId == postId }
            override suspend fun mediaForTrack(trackId: Long) = this@FakeStores.media.values.firstOrNull { it.trackId == trackId }
            override suspend fun track(postId: String, key: String) =
                this@FakeStores.media[postId to key]?.trackId?.let { tracksMap[it] }
            override suspend fun fillDuration(trackId: Long, duration: Long) = Unit
            override suspend fun upsertPost(post: JapaneseAsmrPostEntity) {
                this@FakeStores.posts[post.postId] = post
            }
            override suspend fun updateChapterSnapshot(postId: String, state: String?, chapters: String?, mediaKey: String?) {
                this@FakeStores.posts[postId]?.let {
                    this@FakeStores.posts[postId] = it.copy(chapterState = state, chapters = chapters, chapterMediaKey = mediaKey)
                }
            }
            override suspend fun deleteMedia(postId: String, key: String) {
                this@FakeStores.media.remove(postId to key)
            }
            override suspend fun upsertMedia(media: JapaneseAsmrMediaEntity) {
                this@FakeStores.media[media.postId to media.mediaKey] = media
            }
        }

        val downloads = object : JaDownloadDao {
            override suspend fun work(rj: String): JaDownloadWorkEntity? = null
            override suspend fun fileIds(): List<Long> = emptyList()
            override suspend fun entries(rj: String) = this@FakeStores.entries.values.filter { it.rj == rj }
            override suspend fun entry(rj: String, path: String) = this@FakeStores.entries[rj to path]
            override suspend fun storedEntries() = this@FakeStores.entries.values.filter { it.localPath != null }
            override suspend fun entryForPath(path: String) = this@FakeStores.entries.values.firstOrNull { it.localPath == path }
            override suspend fun clearPath(path: String) = Unit
            override suspend fun entryForTrack(trackId: Long) = this@FakeStores.entries.values.firstOrNull { it.trackId == trackId }
            override suspend fun paths(): List<String> = emptyList()
            override suspend fun clearTrackPath(trackId: Long) = Unit
            override suspend fun packages(rj: String): List<JaDownloadPackageEntity> = emptyList()
            override suspend fun saveWork(work: JaDownloadWorkEntity) = Unit
            override suspend fun saveEntries(entries: List<JaDownloadEntryEntity>) = Unit
            override suspend fun savePackages(packages: List<JaDownloadPackageEntity>) = Unit
        }

        val tracks = object : TrackDao {
            val items get() = tracksMap
            override suspend fun forBvid(bvid: String): List<TrackEntity> = emptyList()
            override suspend fun update(value: TrackEntity) {
                tracksMap[value.id] = value
            }
            override fun observeAll(): Flow<List<TrackEntity>> = emptyFlow()
            override fun observeIn(folderId: Long?): Flow<List<TrackEntity>> = emptyFlow()
            override suspend fun inFolder(folderId: Long?): List<TrackEntity> = emptyList()
            override suspend fun inFolders(folderIds: List<Long>): List<TrackEntity> = emptyList()
            override suspend fun getById(id: Long) = tracksMap[id]
            override suspend fun getByIds(ids: List<Long>) = ids.mapNotNull { tracksMap[it] }
            override suspend fun findByLocalUri(uri: String) = tracksMap.values.firstOrNull { it.localUri == uri }
            override suspend fun usesLocalGrant(uri: String) = false
            override suspend fun hasOtherRemoteUrl(url: String, trackId: Long?) = false
            override suspend fun idsForRemoteUrl(url: String): List<Long> = emptyList()
            override suspend fun withAbsoluteLocalPaths(): List<TrackEntity> = emptyList()
            override suspend fun onlineWithLocal(): List<TrackEntity> = emptyList()
            override suspend fun biliWithLocal(): List<TrackEntity> = emptyList()
            override suspend fun findYouTube(videoId: String): TrackEntity? = null
            override suspend fun youtubeWithLocal(): List<TrackEntity> = emptyList()
            override suspend fun findByBvid(bvid: String, cid: Long): TrackEntity? = null
            override suspend fun insert(track: TrackEntity) = track.id
            override suspend fun delete(id: Long) {
                tracksMap.remove(id)
            }
            override suspend fun fillDuration(id: Long, duration: Long) = Unit
            override suspend fun setFolder(id: Long, folderId: Long?) = Unit
            override suspend fun findAsmr(workId: Long, hash: String): TrackEntity? = null
            override suspend fun forAsmrWork(workId: Long): List<TrackEntity> = emptyList()
            override suspend fun updateRemoteUrl(id: Long, url: String) = Unit
            override suspend fun updateLocalUri(id: Long, path: String) = Unit
            override suspend fun clearLocalUri(id: Long) = Unit
            override suspend fun attachWork(
                id: Long,
                source: TrackSource,
                artist: String?,
                cover: String?,
                url: String?,
                workId: Long,
                hash: String,
            ) = Unit
        }
    }
}
