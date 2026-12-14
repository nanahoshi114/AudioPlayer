package com.nanahoshi.audioplayer.data

import com.nanahoshi.audioplayer.R
import com.nanahoshi.audioplayer.text.TextRef
import org.junit.Assert.*
import org.junit.Test

class PortableBackupTest {
    private val item = PortablePlaylistItem("yt:abcd", "yt:abcd", "YOUTUBE", "track")
    private val progress = PortableListeningProgress("yt:abcd", "yt:abcd", 10, 100, false, 50,
        "track", artworkUrlSnapshot = "https://example.org/p.png", source = "YOUTUBE")
    private val bookmark = PortableBookmark("yt:abcd", "yt:abcd", 10, 20, "note", "excerpt", 5)
    private val bundle = PortableBackupBundle(
        exportedAtMs = 9,
        playlists = listOf(PortablePlaylist("list", 1, 2, listOf(item))),
        listeningProgress = listOf(progress),
        bookmarks = listOf(bookmark),
        subtitleOffsets = listOf(PortableSubtitleOffset("yt:abcd", "sub:1", -120, 9)),
        workPrefs = listOf(PortableWorkPref("yt:abcd", playbackSpeed = 1.2f, updatedAtMs = 9)),
        collections = listOf(PortableCollection("FAVORITE", "yt:abcd", "TRACK", "track", source = "YOUTUBE", addedAtMs = 5)),
        hiddenEntries = listOf(PortableHiddenEntry("rj:RJ01234567", "TRACK", "asmr:RJ01234567:key:a.wav", 4)),
    )

    @Test fun preparedStreamUsesOnlyValidatedRowsForPreviewAndImport() {
        val raw = encodePortableBackup(bundle).replace("\"YOUTUBE\"", "\"ASMR\"")
        val prepared: PreparedPortableImport = preparePortableImport(raw.byteInputStream())
        assertEquals(prepared.bundle.preview(), prepared.preview)
        assertEquals(0, prepared.preview.playlistItems)
        assertTrue(prepared.bundle.listeningProgress.isEmpty())
        assertTrue(prepared.bundle.collections.isEmpty())
        assertEquals(1, prepared.preview.bookmarks)
        assertThrows(PortableBackupException::class.java) {
            preparePortableImport(ByteArray(PORTABLE_BACKUP_MAX_BYTES + 1).inputStream())
        }
    }

    @Test fun sourceAndTargetKindsMustMatchBothKeys() {
        val pairs = listOf(
            Triple("BILIBILI", "bili:BV1:cid:2", "bili:work:BV1"),
            Triple("ASMR", "asmr:RJ01234567:key:a", "rj:RJ01234567"),
            Triple("DLSITE", "dlsite:RJ01234567:play:a", "dlsite:rj:RJ01234567"),
            Triple("JAPANESE_ASMR", "ja_split:RJ01234567:a:b", "ja:rj:RJ01234567"),
            Triple("JAPANESE_ASMR", "ja:1:file", "ja:post:1"),
        )
        for ((source, content, work) in pairs) {
            val valid = progress.copy(source = source, contentKey = content, workKey = work)
            val collection = bundle.collections.single().copy(source = source, targetKey = work, targetKind = "WORK")
            val clean = bundle.copy(
                listeningProgress = listOf(valid, valid.copy(contentKey = item.contentKey), valid.copy(workKey = item.workKey)),
                collections = listOf(collection, collection.copy(targetKey = item.workKey)),
            ).filtered()
            assertEquals(listOf(valid), clean.listeningProgress)
            assertEquals(listOf(collection), clean.collections)
        }
        val wrong = bundle.collections.single().copy(source = "ASMR", targetKey = "rj:RJ01234567")
        assertTrue(bundle.copy(collections = listOf(wrong)).filtered().collections.isEmpty())
    }

    @Test fun invalidTimestampsCannotWinMerges() {
        val bad = Long.MAX_VALUE
        val raw = encodePortableBackup(bundle).replace("\"exportedAtMs\": 9", "\"exportedAtMs\": $bad")
        assertThrows(PortableBackupException::class.java) { decodePortableBackup(raw) }
        val list = bundle.playlists.single()
        val clean = bundle.copy(
            includesPrivacyHistory = true,
            playlists = listOf(list.copy(createdAt = -1), list.copy(updatedAt = bad)),
            listeningProgress = listOf(progress.copy(lastPlayedAtMs = bad)),
            bookmarks = listOf(bookmark.copy(createdAtMs = bad)),
            subtitleOffsets = listOf(bundle.subtitleOffsets.single().copy(updatedAtMs = bad)),
            workPrefs = listOf(bundle.workPrefs.single().copy(updatedAtMs = bad)),
            collections = listOf(bundle.collections.single().copy(addedAtMs = bad)),
            hiddenEntries = listOf(bundle.hiddenEntries.single().copy(hiddenAtMs = bad)),
            recentPlayback = listOf(PortableRecentPlayback("yt:a", "yt:a", bad, "a", source = "YOUTUBE")),
            searchHistory = listOf(PortableSearchHistory("works", "music", bad)),
        ).filtered()
        assertEquals(PortableBackupBundle(exportedAtMs = 9, includesPrivacyHistory = true), clean)
    }

    @Test fun subtitleOffsetBoundsAreSymmetric() {
        val offsets = listOf(Long.MIN_VALUE, 123L, Long.MAX_VALUE).map { bundle.subtitleOffsets.single().copy(offsetMs = it) }
        assertEquals(listOf(-600_000L, 123L, 600_000L),
            bundle.copy(subtitleOffsets = offsets).filtered().subtitleOffsets.map { it.offsetMs })
    }

    @Test fun roundTripAndUnknownFields() {
        val json = encodePortableBackup(bundle)
        assertEquals(bundle, decodePortableBackup(json))
        val decoded = decodePortableBackup(json.replaceFirst("{", """{"queue_items":[],"downloads":[],"apiKey":"private","localUri":"file:///x","remoteUrl":"x","trackId":1,"folderId":2,"whisper_jobs":[],"dlsite_original_works":[],"clipboard":"x","refresh_token":"x","""))
        assertEquals(json, encodePortableBackup(decoded))
        for (name in listOf("queue_items", "downloads", "apiKey", "localUri", "remoteUrl", "trackId", "folderId",
            "whisper_jobs", "dlsite_original_works", "clipboard", "refresh_token", "private")) assertFalse(json.contains(name))
        assertEquals(1, decoded.preview().playlistItems)
    }

    @Test fun privacyRequiresOptInAndReadmission() {
        val rows = listOf("piano", "https://example.org", "TOKEN=private", "SESSDATA", "www.example.com")
            .map { PortableSearchHistory("works", it, 8) } + PortableSearchHistory("invalid", "voice", 9)
        val data = bundle.copy(searchHistory = rows, recentPlayback = listOf(
            PortableRecentPlayback("yt:abcd", "yt:abcd", 3, "recent title", source = "YOUTUBE")))
        assertEquals(bundle, decodePortableBackup(encodePortableBackup(data)))
        val allowed = decodePortableBackup(encodePortableBackup(data.copy(includesPrivacyHistory = true)))
        assertTrue(allowed.preview().hasPrivacyData)
        assertEquals(rows.take(1), allowed.searchHistory)
        assertEquals(data.recentPlayback, allowed.recentPlayback)
    }

    @Test fun stripsSensitiveLocatorsAcrossSections() {
        for (url in listOf("http://a/b", "https://a/b?x", "https://a/b#x", "https://a@b/c", "content://x",
            "file:///a", "https://a/SIGNature", "https://a/KEY", "https://a/%74oken", "https://a/Auth",
            "https://a/Expires", "https://a/cookie", "https://a/sig=x", "https://a/sessdata")) {
            assertNull(url, sanitizePortableArtworkUrl(url))
        }
        val data = bundle.copy(
            listeningProgress = listOf(progress.copy(artworkUrlSnapshot = "https://a/b?private", titleSnapshot = "cookie=private")),
            bookmarks = listOf(bookmark.copy(note = "api_key=private"), bookmark.copy(contentKey = "local:/private")),
            collections = listOf(bundle.collections.single().copy(artworkUrlSnapshot = "https://a/sign/private")),
            hiddenEntries = listOf(PortableHiddenEntry("x", "FOLDER", "folder:12", 2)),
        )
        val json = encodePortableBackup(data)
        assertFalse("private" in json)
        assertTrue(decodePortableBackup(json).hiddenEntries.isEmpty())
    }

    @Test fun typedValidationAndStreamingLimit() {
        fun rejects(id: Int, action: () -> Unit) {
            val error = assertThrows(PortableBackupException::class.java) { action() }
            assertEquals(TextRef.Res(id), error.userText)
        }
        for (invalid in listOf("{", "{}", """{"exportedAtMs":1}""", """{"format":"wrong","schemaVersion":1}"""))
            rejects(R.string.backup_error_invalid_format) { decodePortableBackup(invalid) }
        rejects(R.string.backup_error_unsupported_version) {
            decodePortableBackup("""{"format":"audioplayer-backup","schemaVersion":2}""")
        }
        rejects(R.string.backup_error_file_too_large) { decodePortableBackup("x".repeat(PORTABLE_BACKUP_MAX_BYTES + 1)) }
        val input = ByteArray(PORTABLE_BACKUP_MAX_BYTES + 10).inputStream()
        rejects(R.string.backup_error_file_too_large) { readPortableStream(input) }
        assertEquals(9, input.available())
    }

    @Test fun mergeOrderAndBounds() {
        assertTrue(progress.beats(null))
        assertFalse(progress.beats(progress))
        assertTrue(progress.copy(lastPlayedAtMs = 51, positionMs = 0).beats(progress))
        assertFalse(progress.copy(lastPlayedAtMs = 49, completed = true).beats(progress))
        assertTrue(progress.copy(completed = true, positionMs = 0).beats(progress))
        assertTrue(progress.copy(positionMs = 11).beats(progress))
        assertFalse(5L.newerThan(5L))
        assertTrue(6L.newerThan(5L))
        assertEquals(bookmark.dedupKey(), bookmark.copy(createdAtMs = 6, subtitleExcerpt = null).dedupKey())
        assertNotEquals(bookmark.dedupKey(), bookmark.copy(note = "other").dedupKey())
        val clean = bundle.copy(bookmarks = listOf(bookmark.copy(positionMs = -4, endPositionMs = -1)),
            workPrefs = listOf(0f, 3f).map { bundle.workPrefs.single().copy(playbackSpeed = it) }).filtered()
        assertEquals(0L, clean.bookmarks.single().positionMs)
        assertNull(clean.bookmarks.single().endPositionMs)
        assertEquals(listOf(.75f, 2f), clean.workPrefs.map { it.playbackSpeed })
        assertTrue(missingPlaylistTracks(listOf(null), emptyList()).isEmpty())
        assertEquals(listOf(3L, 1L), missingPlaylistTracks(listOf(3, null, 2, 3, 1), listOf(2)))
    }

    @Test fun preservesLibraryAndAppSubtitleOffsetKeysWhileBlockingPaths() {
        val hex = "a".repeat(64)
        val validKeys = listOf(
            "LIBRARY_FILE:$hex",
            "APP_FILE:$hex",
            "LOCAL_FILE:$hex",
            "EXTERNAL_URI:$hex",
            "BILIBILI:$hex",
            "generated:$hex",
        )
        val rejectedKeys = listOf("file:///a", "content://a", "local:/a", "APP_FILE:dir/sub")
        val allOffsets = (validKeys + rejectedKeys).map { PortableSubtitleOffset("yt:abcd", it, 250L, 9L) }
        val roundTripped = decodePortableBackup(encodePortableBackup(bundle.copy(subtitleOffsets = allOffsets)))
        assertEquals(validKeys, roundTripped.subtitleOffsets.map { it.subtitleSourceKey })
    }

    @Test fun stripsCookieAssignmentsAndCapsOversizedFields() {
        val cookieNotes = listOf(
            "SAPISID=alpha9988",
            "bili_jct=beta9988",
            "DedeUserID=99887766",
            "__Secure-3PAPISID=gamma9988",
            "sessionid=delta9988",
            "SID=epsilon9988",
        )
        val massiveNote = "a".repeat(3 * 1024 * 1024)
        val data = bundle.copy(
            bookmarks = cookieNotes.map { bookmark.copy(note = it) } + bookmark.copy(note = massiveNote),
            listeningProgress = listOf(progress.copy(titleSnapshot = "SAPISID=alpha9988")),
        )
        val json = encodePortableBackup(data)
        for (token in listOf("alpha9988", "beta9988", "99887766", "gamma9988", "delta9988", "epsilon9988")) {
            assertFalse(token in json)
        }
        val decoded = decodePortableBackup(json)
        assertTrue(decoded.bookmarks.dropLast(1).all { it.note.isEmpty() })
        assertTrue(decoded.listeningProgress.single().titleSnapshot.isEmpty())
        assertEquals(4_096, decoded.bookmarks.last().note.length)
    }
}
