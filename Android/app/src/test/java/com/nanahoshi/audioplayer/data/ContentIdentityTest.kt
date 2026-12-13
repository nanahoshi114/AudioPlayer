package com.nanahoshi.audioplayer.data

import com.nanahoshi.audioplayer.data.db.*
import com.nanahoshi.audioplayer.data.TrackSource.*
import com.nanahoshi.audioplayer.dlsite.RemotePlayable
import com.nanahoshi.audioplayer.japaneseasmr.jaSplitChapterIdentity
import com.nanahoshi.audioplayer.playback.StoredAudioRequest
import com.nanahoshi.audioplayer.playback.QueuePlayable
import com.nanahoshi.audioplayer.playback.queueRow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ContentIdentityTest {
    private val base = TrackEntity(1, LOCAL, "voice", null, 30000, null, "/music/A", null, null, null, 0)

    private fun remote(source: TrackSource, code: String, file: String?) =
        RemotePlayable("voice", null, null, "https://example.invalid/", source, "", workno = code, fileKey = file)

    @Test fun videoKeysNeverUsePageOrFoldCase() {
        val bili = base.copy(source = BILIBILI, bvid = "BVabc", page = 42)
        assertNull(ContentIdentity.resolve(bili))
        val expected = ContentIdentity.resolve(remote(BILIBILI, "BVabc", "73"))
        assertEquals("bili:BVabc:cid:73", expected?.contentKey)
        assertEquals(expected, ContentIdentity.resolve(bili.copy(cid = 73)))
        assertEquals(expected, ContentIdentity.resolve(StoredAudioRequest("/x", "t", source = BILIBILI,
            workKey = "BVabc", fileKey = "73")))
        val yt = ContentIdentity.resolve(remote(YOUTUBE, "aBc_123", "audio"))
        assertEquals("yt:aBc_123", yt?.contentKey)
        assertEquals(yt, ContentIdentity.resolve(base.copy(source = YOUTUBE, youtubeVideoId = "aBc_123")))
        assertNotEquals(yt, ContentIdentity.resolve(remote(YOUTUBE, "abc_123", "audio")))
    }

    @Test fun sameAcrossRemoteQueueImportDownloadDetachReimport() {
        for (prefix in listOf("RJ", "VJ", "BJ")) {
            val code = prefix + "00123456"
            val item = remote(ASMR, "123456", "Dir/./File").copy(workSourceId = code)
            val expected = requireNotNull(ContentIdentity.resolve(item))
            assertEquals("asmr:$code:key:Dir/File", expected.contentKey)
            assertEquals("rj:$code", expected.workKey)
            val row = QueuePlayable.Remote(item).queueRow(0)
            assertEquals(code, row.workSourceId)
            val queued = QueuedTrack(1, 0, null, ASMR, "t", null, 0, null, null, null, null, null,
                row.remoteUrl, row.referer, row.workno, row.fileKey, workSourceId = row.workSourceId)
            assertEquals(expected, ContentIdentity.resolve(queued))
            val saved = base.copy(source = ASMR, asmrWorkId = 123456, fileHash = "asmr:Dir/File", localUri = null)
            assertNull(ContentIdentity.resolve(saved))
            for (track in listOf(saved, saved.copy(localUri = "/download"), saved.copy(localUri = null), saved.copy(id = 99))) {
                assertEquals(expected, ContentIdentity.resolve(track, code))
            }
            assertEquals(expected, ContentIdentity.resolve(StoredAudioRequest("/download", "t", source = ASMR,
                workCode = code, fileKey = "Dir/File")))
            assertTrue(expected.acceptsLegacy(requireNotNull(ContentIdentity.resolve(saved, prefix + "123456"))))
            assertFalse(expected.acceptsLegacy(requireNotNull(ContentIdentity.resolve(saved, "BJ123457"))))
        }
    }

    @Test fun temporaryAddressesStayOutOfIdentityAndQueue() {
        val item = remote(ASMR, "123", "key").copy(workSourceId = "RJ00123", remoteUrl = "https://example.invalid/a?expires=1")
        assertEquals(ASMR_LOOKUP, QueuePlayable.Remote(item).queueRow(0).remoteUrl)
        assertEquals("asmr:RJ00123:key:key", ContentIdentity.resolve(item)?.contentKey)
        assertNull(ContentIdentity.resolve(item.copy(fileKey = item.remoteUrl)))
        val yt = item.copy(source = YOUTUBE, workno = "yT", workSourceId = null)
        assertEquals("https://www.youtube.com/watch?v=yT", QueuePlayable.Remote(yt).queueRow(0).remoteUrl)
    }

    @Test fun dlsitePlayAndOriginalAliases() {
        val play = ContentIdentity.resolve(remote(DLSITE, "VJ00123", "Key"))
        assertEquals("dlsite:VJ:VJ00123", play?.workKey)
        val original = base.copy(source = DLSITE, localUri = "/generation-92/CD/a")
        assertEquals(play, ContentIdentity.resolve(original, "VJ00123", "Key"))
        assertEquals("dlsite:VJ00123:orig:CD/a",
            ContentIdentity.resolve(original, "VJ00123", "original:CD/a")?.contentKey)
        assertNotEquals(play, ContentIdentity.resolve(remote(DLSITE, "RJ00123", "Key")))
        assertNull(ContentIdentity.resolve(remote(DLSITE, "VJ00123", null)))
    }

    @Test fun japaneseMediaFileAndVersionedSplits() {
        val track = base.copy(source = JAPANESE_ASMR)
        val online = ContentIdentity.resolve(remote(JAPANESE_ASMR, "42", "t:abc"))
        assertEquals("ja:42:t:abc", online?.contentKey)
        assertEquals(online, ContentIdentity.resolve(track, "42", "t:abc"))
        val file = track.copy(remoteUrl = "japaneseasmr://file?rj=RJ00123&path=Dir%2FOne")
        assertEquals("ja:42:Dir/One", ContentIdentity.resolve(file, "42")?.contentKey)
        fun split(version: String) = ContentIdentity.resolve(track.copy(
            remoteUrl = jaSplitChapterIdentity("RJ00123", "source", version)), "42")
        assertEquals("ja_split:RJ00123:source:v1", split("v1")?.contentKey)
        assertNotEquals(split("v1"), split("v2"))
    }

    @Test fun foldersAndDocumentGrants() {
        val direct = base.copy(localUri = "content://docs/document/A%2FB")
        assertEquals(ContentIdentity.resolve(direct),
            ContentIdentity.resolve(base.copy(localUri = "content://docs/tree/A/document/A%2fB")))
        assertNotEquals(ContentIdentity.resolve(direct), ContentIdentity.resolve(base))
        assertEquals(ContentIdentity.resolve(base), ContentIdentity.resolve(base.copy(localUri = "file:///music/./A")))
        val a = FolderIdentity("RJ001", listOf("A/B"))
        assertNotEquals(a.key, FolderIdentity("RJ001", listOf("A", "B")).key)
        assertNotEquals(a.key, FolderIdentity("RJ001", listOf("a/b")).key)
        assertNull(FolderIdentity.match(a.key, mapOf(1L to a, 2L to a)))
        assertNull(FolderIdentity.match(a.key, emptyMap()))
    }

    @Test fun adoptionMergesProgressAndOffsetsIndependently() = runBlocking {
        val dao = MemoryHistory()
        val old = requireNotNull(ContentIdentity.resolve(base))
        val new = requireNotNull(ContentIdentity.resolve(remote(ASMR, "RJ001", "key")))
        val progress = ListeningProgressEntity(old.contentKey, old.workKey, 1, 8000, 30000, false, 2, "voice", sourceKind = "LOCAL")
        dao.saveProgress(progress)
        dao.saveProgress(progress.copy(contentKey = new.contentKey, positionMs = 0, lastPlayedAtMs = 3))
        dao.saveOffset(SubtitleOffsetPrefEntity(old.contentKey, "a", 200, 1))
        dao.saveOffset(SubtitleOffsetPrefEntity(new.contentKey, "a", 400, 2))
        dao.saveOffset(SubtitleOffsetPrefEntity(old.contentKey, "b", -100, 1))
        dao.adoptListeningIdentity(old, new, 1)
        assertNull(dao.progress(old.contentKey))
        assertTrue(dao.offsets(old.contentKey).isEmpty())
        assertEquals(8000L, dao.progress(new.contentKey)?.positionMs)
        assertEquals("ASMR", dao.progress(new.contentKey)?.sourceKind)
        assertEquals(400L, dao.offset(new.contentKey, "a")?.offsetMs)
        assertEquals(-100L, dao.offset(new.contentKey, "b")?.offsetMs)
        assertEquals(6000L, preferredProgress(progress, progress.copy(lastPlayedAtMs = 4, positionMs = 6000)).positionMs)
    }
}
