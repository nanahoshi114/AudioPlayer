package com.nanahoshi.audioplayer.data

import com.nanahoshi.audioplayer.data.db.DownloadStatus
import com.nanahoshi.audioplayer.data.db.TranslationJobEntity
import com.nanahoshi.audioplayer.data.db.WhisperJobEntity
import com.nanahoshi.audioplayer.japaneseasmr.jaSplitChapterIdentity
import com.nanahoshi.audioplayer.playback.overlayFileName
import com.nanahoshi.audioplayer.playback.legacyJaWorkOverlay
import com.nanahoshi.audioplayer.playback.storedQueueRow
import com.nanahoshi.audioplayer.playback.versionedOverlayFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SplitSubtitleIdentityTest {
    private val full = "japaneseasmr://file?rj=RJ01234567&path=audio.wav"
    private val chapterA = jaSplitChapterIdentity("RJ01234567", "audio.wav", "aaaaaaaaaaaaaaaa")
    private val chapterB = jaSplitChapterIdentity("RJ01234567", "audio.wav", "bbbbbbbbbbbbbbbb")

    @Test fun overlayUsesStableUrlAcrossCatalogAndReimport() {
        val names = listOf(full, chapterA, chapterB).map { url ->
            val expected = "extra-${sha256Hex("url:$url").take(16)}.json"
            assertEquals(expected, overlayFileName(11, url, "/old/audio.wav", 12))
            assertEquals(expected, overlayFileName(null, url, "/old/audio.wav", null))
            assertEquals(expected, overlayFileName(42, url, "/new/audio.wav", 43))
            expected
        }
        assertEquals(3, names.toSet().size)
    }

    @Test fun translationMatchesStableIdentityBeforeTrackId() {
        for (url in listOf(full, chapterA, chapterB)) {
            val job = TranslationJobEntity(title = "Audio", trackId = 11, remoteUrl = url, queueItemId = 12,
                status = DownloadStatus.DONE, error = null)
            assertTrue(job.matches(storedQueueRow(null, null, url), null))
            assertTrue(job.matches(storedQueueRow(42, "/new/audio.wav", url), null))
            for (other in listOf(full, chapterA, chapterB) - url) {
                assertFalse(job.matches(storedQueueRow(11, null, other), null))
            }
        }
    }

    @Test fun deduplicatesAllJapaneseStableUrisSymmetrically() {
        val identities = listOf("japaneseasmr://audio?post=123&media=t:main", full, chapterA, chapterB)
        for (url in identities) {
            val job = TranslationJobEntity(title = "Audio", trackId = 11, remoteUrl = url, queueItemId = 12,
                status = DownloadStatus.RUNNING, error = null)
            for (otherId in listOf(null, 42L)) {
                val other = job.copy(trackId = otherId, queueItemId = 13)
                assertTrue(job.sameTarget(other))
                assertTrue(other.sameTarget(job))
            }
            for (otherUrl in (identities - url) + listOf(null)) {
                val other = job.copy(remoteUrl = otherUrl)
                assertFalse(job.sameTarget(other))
                assertFalse(other.sameTarget(job))
            }
        }
    }

    @Test fun legacyRetryRequiresBothTheVersionedNameAndTheOriginalInput() {
        val fingerprint = "123456789abcdef0"
        val file = checkNotNull(legacyJaWorkOverlay(File("/subtitles"), 11, full))
        val legacy = versionedOverlayFile(file, fingerprint)
        val job = TranslationJobEntity(title = "Audio", trackId = 11, remoteUrl = full, queueItemId = null,
            status = DownloadStatus.FAILED, error = null, sourceFingerprint = fingerprint, outputFilename = legacy.name)
        assertTrue(job.canMigrateLegacyOverlay(fingerprint, legacy.name))
        assertFalse(job.canMigrateLegacyOverlay("1234567890000000", legacy.name))
        assertFalse(job.copy(outputFilename = file.name).canMigrateLegacyOverlay(fingerprint, legacy.name))
        assertFalse(job.canMigrateLegacyOverlay(fingerprint, null))
    }

    @Test fun whisperMatchesEachChapterAndWholeWorkIndependently() {
        val saved = storedQueueRow(42, "/new/A.wav", chapterA).copy(source = TrackSource.JAPANESE_ASMR)
        val targets = resolveReadOnlyMatchTargets(saved, null, null, File("/data/files"), null, emptyList())
        val job = WhisperJobEntity(title = "Audio", fingerprint = "aabbcc", trackId = 11,
            localPath = "/old/A.wav", remoteJobId = null, status = DownloadStatus.RUNNING,
            progress = 0f, error = null, awaitRemoteUrl = chapterA)
        assertTrue(matchesActiveWhisper(job, targets))
        assertFalse(matchesActiveWhisper(job.copy(awaitRemoteUrl = chapterB), targets))
        assertFalse(matchesActiveWhisper(job.copy(awaitRemoteUrl = full), targets))

        val libraryTrack = saved.toTrack().copy(remoteUrl = chapterA)
        val projected = resolveReadOnlyMatchTargets(saved.copy(remoteUrl = null), null, null,
            File("/data/files"), libraryTrack, emptyList())
        assertEquals(chapterA, projected.remoteIdentity)
        assertNotEquals(full, projected.remoteIdentity)
    }
}
