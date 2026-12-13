package com.nanahoshi.audioplayer.playback

import androidx.media3.common.Player
import com.nanahoshi.audioplayer.data.TrackSource
import com.nanahoshi.audioplayer.data.db.DownloadStatus
import com.nanahoshi.audioplayer.data.db.JaSplitPlaybackPath
import com.nanahoshi.audioplayer.downloadEntity
import com.nanahoshi.audioplayer.japaneseasmr.JA_WORK_DOWNLOAD
import com.nanahoshi.audioplayer.queuedTrack
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackQueueRefreshTest {
    private val ja = queuedTrack(queueItemId = 1, source = TrackSource.JAPANESE_ASMR, mediaKind = "DIRECT")
    private val bili = queuedTrack(queueItemId = 2, position = 1, source = TrackSource.BILIBILI)
    private val jaDone = downloadEntity(id = 1, source = TrackSource.JAPANESE_ASMR.name, status = DownloadStatus.DONE)
    private val jaAudio = "japaneseasmr://audio?post=123&media=sample&kind=DIRECT"
    private val jaSplit = "japaneseasmr://split?rj=RJ01234567&source=sample&version=1"

    @Test
    fun splitPathChangesRefreshAnUnchangedDetachedQueue() = runBlocking {
        val rows = listOf(ja.copy(trackId = null, remoteUrl = jaSplit))
        val path = JaSplitPlaybackPath("RJ01234567", "sample", "1", "/first.wav", active = true)
        val splits = MutableStateFlow(listOf(path))
        val refreshed = Channel<List<Long>>(Channel.UNLIMITED)
        val collector = launch {
            queueRefreshes(flowOf(rows), flowOf(emptyList()), splits).collect {
                refreshed.send(it.map { row -> row.queueItemId })
            }
        }
        try {
            withTimeout(3_000) {
                assertEquals(listOf(1L), refreshed.receive())
                splits.value = listOf(path.copy(localPath = "/second.wav"))
                assertEquals(listOf(1L), refreshed.receive())
                splits.value = emptyList()
                assertEquals(listOf(1L), refreshed.receive())
            }
        } finally {
            collector.cancel()
        }
    }

    @Test
    fun readyAllowsSameItemToRecoverAgainAfterBuffering() {
        val recovery = PlaybackRecovery()
        assertTrue(recovery.tryRetry("1"))
        recovery.onPlaybackStateChanged(Player.STATE_BUFFERING)
        assertFalse(recovery.tryRetry("1"))
        recovery.onPlaybackStateChanged(Player.STATE_READY)
        assertTrue(recovery.tryRetry("1"))
        assertFalse(recovery.tryRetry("1"))
    }

    @Test
    fun queueSnapshotIgnoresReorderingDurationAndDisplayMetadata() {
        val snapshot = queueRefreshSnapshot(listOf(ja, bili))
        val reordered = listOf(bili.copy(position = 0), ja.copy(position = 1))
        val renamed = ja.copy(durationMs = 10_000, title = "new title", artist = "new artist", coverUri = "new cover")
        val unrelated = queuedTrack(queueItemId = 3, localUri = "/unrelated.wav")

        assertEquals(setOf(1L, 2L), snapshot.keys)
        assertEquals(snapshot, queueRefreshSnapshot(reordered))
        assertEquals(snapshot, queueRefreshSnapshot(listOf(renamed, bili, unrelated)))
    }

    @Test
    fun queueSnapshotTracksLocalBindingsAndRemoteMediaIdentity() {
        val bound = ja.copy(localUri = "/original.wav")
        val rebound = ja.copy(localUri = "/replacement.wav")
        val online = queueRefreshSnapshot(listOf(ja))
        val local = queueRefreshSnapshot(listOf(bound))

        assertNotEquals(online, local)
        assertNotEquals(local, queueRefreshSnapshot(listOf(bound.copy(localUri = null))))
        assertNotEquals(local, queueRefreshSnapshot(listOf(rebound)))
        assertNotEquals(online, queueRefreshSnapshot(listOf(ja.copy(mediaKind = "HLS"))))
        assertNotEquals(online, queueRefreshSnapshot(listOf(ja.copy(mediaPathHash = "new-path"))))
    }

    @Test
    fun downloadSnapshotIgnoresProgressHiddenAndUnrelatedJobs() {
        val running = downloadEntity(id = 2, source = TrackSource.BILIBILI.name, status = DownloadStatus.RUNNING)
        val unrelated = downloadEntity(id = 3, source = TrackSource.YOUTUBE.name, status = DownloadStatus.DONE)
        val progress = jaDone.copy(bytesDone = 1_024, bytesTotal = 2_048, progressSummary = "summary")
        val snapshot = doneDownloadRefreshSnapshot(listOf(jaDone))

        assertEquals(snapshot, doneDownloadRefreshSnapshot(listOf(progress, running, unrelated)))
        assertEquals(snapshot, doneDownloadRefreshSnapshot(listOf(jaDone.copy(dismissedAt = 100))))
    }

    @Test
    fun downloadSnapshotTracksCompletedAudioAndWholeWorkJobs() {
        val biliRunning = downloadEntity(id = 2, source = TrackSource.BILIBILI.name, status = DownloadStatus.RUNNING)
        val biliDone = biliRunning.copy(status = DownloadStatus.DONE, localPath = "/bili.m4s")
        val work = downloadEntity(id = 3, kind = JA_WORK_DOWNLOAD, status = DownloadStatus.RUNNING)
        val workDone = work.copy(status = DownloadStatus.DONE)
        val snapshot = doneDownloadRefreshSnapshot(listOf(jaDone, biliDone))

        assertEquals(setOf(1L, 2L), snapshot.map { it.id }.toSet())
        assertNotEquals(snapshot, doneDownloadRefreshSnapshot(listOf(jaDone, biliRunning)))
        assertNotEquals(snapshot, doneDownloadRefreshSnapshot(listOf(biliDone)))
        assertNotEquals(snapshot, doneDownloadRefreshSnapshot(listOf(jaDone, biliDone.copy(localPath = "/new.m4s"))))
        assertEquals(snapshot, doneDownloadRefreshSnapshot(listOf(jaDone, biliDone, work)))
        assertNotEquals(snapshot, doneDownloadRefreshSnapshot(listOf(jaDone, biliDone, workDone)))
    }

    @Test
    fun recoverableJapaneseAudioAndSplitFallbacksKeepPersistedLocalCopy() {
        assertFalse(replaceJaLocal("file:///downloads/a%20b.wav", jaAudio, "/downloads/a b.wav"))
        assertFalse(replaceJaLocal("/downloads/chapter.wav", jaSplit, "file:///downloads/chapter.wav"))
        assertFalse(replaceJaLocal("file:/downloads/chapter%20one.wav", jaSplit, "file:///downloads/chapter%20one.wav"))
    }

    @Test
    fun recoverableBiliFallbackKeepsTheExactContentUri() {
        val content = "content://provider/audio/12?access=one"
        val biliAudio = "bilibili://audio?bvid=BV1234567890&cid=12"

        assertFalse(shouldApplyQueueMediaReplacement(content, null, false, true, biliAudio, null, content))
        assertTrue(shouldApplyQueueMediaReplacement(content, null, false, true, biliAudio, null, "content://provider/audio/12"))
    }

    @Test
    fun removedOrReboundLocalReferencesAllowFallback() {
        assertTrue(replaceJaLocal("file:///old.wav", jaAudio, null))
        assertTrue(replaceJaLocal("file:///old.wav", jaAudio, "/new.wav"))
    }

    @Test
    fun missingWholeWorkFileAndNewSplitGenerationAllowReplacement() {
        val old = "file:///old.wav"
        val missing = "japaneseasmr://file?rj=RJ01234567&path=old.wav"

        assertTrue(replaceJaLocal(old, missing, old))
        assertTrue(replaceJaLocal(old, "file:///new.wav", "/new.wav"))
    }

    @Test
    fun onlineItemCanUpgradeToLocalOrRefreshItsUriOrMimeType() {
        val local = "file:///downloaded.wav"
        val hls = "application/x-mpegURL"

        assertTrue(shouldApplyQueueMediaReplacement(jaAudio, null, false, false, local, null, local))
        assertTrue(shouldApplyQueueMediaReplacement(jaAudio, null, false, false, "$jaAudio&path=new", null, null))
        assertTrue(shouldApplyQueueMediaReplacement(jaAudio, null, false, false, jaAudio, hls, null))
        assertFalse(shouldApplyQueueMediaReplacement(jaAudio, hls, false, false, jaAudio, hls, null))
    }

    private fun replaceJaLocal(old: String, candidate: String, persisted: String?): Boolean =
        shouldApplyQueueMediaReplacement(old, null, true, false, candidate, null, persisted)

    @Test fun refreshAndCompletionAreOccurrenceScoped() {
        val changed = ja.copy(workSourceId = "123")
        assertNotEquals(queueRefreshSnapshot(listOf(ja)), queueRefreshSnapshot(listOf(changed)))
        assertFalse(naturalEndAllowed(-1, 0, null))
        assertFalse(naturalEndAllowed(1, 30000, 1L to 30000L))
        assertTrue(naturalEndAllowed(1, 30000, 1L to 29000L))
        assertTrue(naturalEndAllowed(2, 30000, 1L to 30000L))
    }
}
