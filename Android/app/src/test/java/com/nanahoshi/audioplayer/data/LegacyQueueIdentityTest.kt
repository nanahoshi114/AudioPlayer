package com.nanahoshi.audioplayer.data

import com.nanahoshi.audioplayer.dlsite.DlsiteClient
import com.nanahoshi.audioplayer.data.db.DlsiteOriginalEntryEntity
import com.nanahoshi.audioplayer.data.db.DownloadStatus
import com.nanahoshi.audioplayer.data.db.WhisperJobEntity
import com.nanahoshi.audioplayer.playback.*
import com.nanahoshi.audioplayer.queuedTrack
import org.junit.Assert.*
import org.junit.Test

class LegacyQueueIdentityTest {
    @Test fun legacyAsmrIndexRequiresInternalIdExactFileAndUnambiguousRoot() {
        val base = listOf(
            LegacyAsmrHint(99999L, "VJ000123", "asmr:Audio"),
            LegacyAsmrHint(88888L, "RJ0123", "other"),
        )
        val index = LegacyAsmrIndex(base)
        assertEquals("VJ000123", index.code("99999", "Audio"))
        assertNull(index.code("123", "Audio"))
        assertNull(index.code("99999", "audio"))
        assertEquals("RJ000123", index.code("rj000123", "Audio"))

        assertNull(LegacyAsmrIndex(base + LegacyAsmrHint(99999L, "BJ000123", "Audio")).code("99999", "Audio"))
        assertNull(LegacyAsmrIndex(base + LegacyAsmrHint(99999L, "VJ0123", "Audio")).code("99999", "Audio"))
        assertNull(
            LegacyAsmrIndex(
                listOf(
                    LegacyAsmrHint(99999L, "VJ000123", "Audio"),
                    LegacyAsmrHint(99999L, "BJ000123", "Audio"),
                    LegacyAsmrHint(99999L, "VJ000123", "Audio"),
                ),
            ).code("99999", "Audio"),
        )

        val unresolved = queuedTrack(source = TrackSource.ASMR, workno = "99999", fileKey = "Audio")
        assertTrue(unresolved.hasUnresolvedAsmrIdentity())
        val resolved = index.resolve(unresolved)
        assertEquals("VJ000123", resolved.workSourceId)
        assertFalse(resolved.hasUnresolvedAsmrIdentity())

        val alreadyResolved = unresolved.copy(workSourceId = "RJ00999999")
        assertEquals(alreadyResolved, index.resolve(alreadyResolved))

        val mismatched = queuedTrack(source = TrackSource.ASMR, workno = "99999", fileKey = "Missing")
        assertEquals(mismatched, index.resolve(mismatched))
    }

    @Test fun originalAudioPathHardensWorkCodePathAndUniqueness() {
        fun entry(workno: String, relativePath: String, localPath: String, kind: String = "AUDIO") =
            DlsiteOriginalEntryEntity(workno, relativePath, kind, 1024L, localPath)

        val entries = listOf(
            entry("RJ00123", "sub/track.wav", "/files/rj00123_track.wav"),
            entry("RJ00123", "sub/track.wav", "/files/rj00123_track.vtt", kind = "SUBTITLE"),
            entry("RJ0123", "sub/track.wav", "/files/rj0123_track.wav"),
            entry("VJ00123", "sub/track.wav", "/files/vj00123_track.wav"),
        )
        assertEquals("/files/rj00123_track.wav", originalAudioPath("RJ00123", "original:sub/track.wav", entries) { true })
        assertEquals("/files/rj00123_track.wav", originalAudioPath("rj00123", "original:sub\\./track.wav", entries) { true })
        assertEquals("/files/rj0123_track.wav", originalAudioPath("RJ0123", "original:sub/track.wav", entries) { true })
        assertNull(originalAudioPath("RJ000123", "original:sub/track.wav", entries) { true })
        assertNull(originalAudioPath("RJ00123", "original:sub/track.wav", entries) { false })
        assertNull(originalAudioPath("RJ00123", "sub/track.wav", entries) { true })
        assertNull(originalAudioPath("RJ00123", "original:../track.wav", entries) { true })
        assertNull(originalAudioPath("RJ00123", "original:sub/../track.wav", entries) { true })
        assertNull(originalAudioPath("RJ00123", "original:sub/only_sub.vtt", listOf(
            entry("RJ00123", "sub/only_sub.vtt", "/files/only.vtt", kind = "SUBTITLE"),
        )) { true })
        assertNull(originalAudioPath("RJ00123", "original:sub/track.wav", listOf(
            entry("RJ00123", "sub/track.wav", "/files/a.wav"),
            entry("rj00123", "sub\\track.wav", "/files/b.wav"),
        )) { true })
    }

    @Test fun detachedWorkPreservesIdentityAndUsesSeparateLocalPath() {
        for (source in listOf(TrackSource.ASMR, TrackSource.DLSITE)) {
            val request = StoredAudioRequest("/files/a.mp3", "a", source = source, workCode = "BJ000123",
                fileKey = "A", remoteUrl = "https://example.invalid/audio")
            val id = requireNotNull(ContentIdentity.resolve(request))
            val remote = detachedWorkAudio(request, id)
            assertEquals(request.path, remote.localPath)
            assertEquals(request.remoteUrl, remote.remoteUrl)
            assertEquals(id, ContentIdentity.resolve(remote))
            assertEquals("BJ000123", QueuePlayable.Remote(remote).queueRow(0).workSourceId)
        }
    }

    @Test fun reconnectSentinelsNeverAssociateUnrelatedGeneratedJobsOrOverlays() {
        for ((source, url) in listOf(TrackSource.ASMR to ASMR_LOOKUP, TrackSource.DLSITE to DlsiteClient.PLAY_REFERER)) {
            val a = queuedTrack(source = source, workno = "RJ00123", fileKey = "A", remoteUrl = url)
            val b = a.copy(fileKey = "B")
            val key = checkNotNull(a.whisperRemoteIdentity())
            assertNotEquals(url, key)
            assertFalse(matchesGeneratedIdentity(key, b.whisperRemoteIdentity()))
            assertNotEquals(a.overlayIdentity(), b.overlayIdentity())
            assertNull(a.downloadLookupUrl())
            assertFalse(matchesGeneratedIdentity(url, url))
            val job = WhisperJobEntity(id = 1, title = "job", fingerprint = "shared", trackId = null,
                localPath = "/file", remoteJobId = null, status = DownloadStatus.QUEUED, progress = 0f,
                error = null, awaitRemoteUrl = key)
            val targets = WhisperMatchTargets(emptySet(), b.whisperRemoteIdentity(), setOf("/file"), "shared")
            assertFalse(targets.matches(job))
            assertTrue(targets.copy(remoteIdentity = key).matches(job))
            assertNull(storedQueueRow(null, "/file", url).overlayIdentity())
            assertNull(a.copy(workno = null).whisperRemoteIdentity())
        }
    }

    @Test fun revokedSafGrantNeverQualifiesAsPlayableLocalAudio() {
        val uri = "content://documents/document/audio"
        assertFalse(localResumeAllowed(TrackSource.LOCAL, uri) { false })
        assertFalse(localResumeAllowed(TrackSource.LOCAL, null) { true })
        assertTrue(localResumeAllowed(TrackSource.LOCAL, uri) { it == uri })
    }
}
