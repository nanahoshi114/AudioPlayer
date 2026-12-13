package com.nanahoshi.audioplayer

import com.nanahoshi.audioplayer.bilibili.BiliImportMode
import com.nanahoshi.audioplayer.bilibili.BiliVideoHit
import com.nanahoshi.audioplayer.data.db.FileKind
import com.nanahoshi.audioplayer.data.db.LibraryFileEntity
import com.nanahoshi.audioplayer.text.TextRef
import com.nanahoshi.audioplayer.ui.bilibili.biliPlaybackPlan
import com.nanahoshi.audioplayer.ui.importing.selectedBiliTracks
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import com.nanahoshi.audioplayer.bilibili.BiliImportRequest
import com.nanahoshi.audioplayer.bilibili.BiliPart
import com.nanahoshi.audioplayer.data.*
import com.nanahoshi.audioplayer.data.db.TrackEntity
import com.nanahoshi.audioplayer.ui.asmr.*
import com.nanahoshi.audioplayer.ui.library.*
import com.nanahoshi.audioplayer.ui.player.SubtitlePrepFacts
import com.nanahoshi.audioplayer.ui.player.inspectReadiness
import com.nanahoshi.audioplayer.ui.settings.*
import com.nanahoshi.audioplayer.youtube.YouTubeVideo
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class Phase2CCoreTest {
    @Test fun legacyEntriesRoundTrip() {
        for (route in listOf(Routes.Downloads, Routes.SubtitleTasks, Routes.Stored, Routes.CacheSettings)) {
            val entry = requireNotNull(offlineHubEntry(route))
            assertEquals(route, Routes.offlineHub(entry.tab, entry.initialSubtitles))
            assertEquals(route == Routes.SubtitleTasks, entry.initialSubtitles)
        }
        assertNull(offlineHubEntry(Routes.Settings))
    }

    @Test fun shareClearsBeforeDeliveryAndRecreationNeverReplays() {
        val events = mutableListOf<String>()
        for (fresh in listOf(true, false)) {
            consumeShare(fresh, " ", "RJ01234567", { events += "suppress" }, { events += "clear" }, { events += it })
        }
        assertEquals(listOf("suppress", "clear", "RJ01234567", "suppress", "clear"), events)
        consumeShare(true, "a".repeat(50000), "ignored", {}, {}) { assertEquals(MAX_IMPORT_CLIPBOARD_LENGTH, it.length) }
    }

    @Test fun explicitInputBypassesClipboardMemoryAndNeverPlaysMultiPart() = runBlocking {
        var reads = 0
        var plays = 0
        var notices = 0
        val target = ClipboardTarget(ClipboardSource.ASMR, "RJ01234567")
        val bv = ClipboardTarget(ClipboardSource.BILIBILI, "BV1rj1234567")
        val part = BiliPart(bv.id, 42, 1, "one", "UP", 1000, "")
        val multi = ClipboardImportPreview(bv, "video", null, parts = listOf(part, part.copy(cid = 43)))
        val controller = ClipboardImportController(this, object : ClipboardImportBackend {
            override suspend fun preview(target: ClipboardTarget): ClipboardImportPreview {
                reads++
                return if (target == bv) multi else ClipboardImportPreview(target, "work", null, true)
            }
            override suspend fun chooseBiliParts(preview: ClipboardImportPreview) = error("unexpected")
            override suspend fun save(preview: ClipboardImportPreview, biliRequests: List<BiliImportRequest>) = error("unexpected")
            override suspend fun playNow(preview: ClipboardImportPreview) { plays++ }
        }, { ClipboardImportCandidate(target).fingerprint }, { fail() }, { notices++ })
        controller.submitManualInput(target.id)
        yield()
        val saved = requireNotNull(controller.state).preview
        assertEquals(target, saved.target)
        assertFalse(saved.canPlayDirectly)
        assertTrue(saved.copy(singleSavedTrackId = 8).canPlayDirectly)
        controller.handleSharedText(target.id)
        yield()
        assertEquals(2, reads)
        controller.submitManualInput(bv.id)
        yield()
        controller.playNow()
        assertEquals(0, plays)
        assertFalse(multi.canPlayDirectly)
        assertTrue(multi.copy(parts = listOf(part)).canPlayDirectly)
        val yt = YouTubeVideo("abc12345678", "title", "artist", "", 0)
        assertTrue(ClipboardImportPreview(ClipboardTarget(ClipboardSource.YOUTUBE, yt.id), "song", null,
            youtubeVideo = yt).canPlayDirectly)
        controller.submitManualInput("content://invalid/RJ01234567")
        assertNull(controller.state)
        assertEquals(1, notices)
    }

    private val audio = TrackEntity(4, TrackSource.ASMR, "a", null, 0, null, null, null, null, null, 0, 2)
    @Test fun intersectionAndOfflinePlaybackUseDifferentScopes() {
        val tracks = (1L..4).map { audio.copy(id = it) }
        val list = LibraryListing(emptyList(), tracks.map { LibraryEntry.Audio(it) })
        assertEquals(2, LibraryMatches(setOf(1, 2), null).apply(list).entries.size)
        assertEquals(3, LibraryMatches(null, setOf(2, 3, 4)).apply(list).entries.size)
        val both = LibraryMatches(setOf(1, 3), setOf(2, 3, 4)).apply(list)
        assertEquals(listOf(LibraryEntry.Audio(tracks[2], true)), both.entries)
        val queue = offlineQueue(requireNotNull(both.playbackCandidates), 1) { it.id == 3L }
        assertEquals(0, queue.startIndex)
        assertEquals(2, queue.skipped)
        assertEquals(R.string.offline_skipped, queue.notice)
        assertEquals(R.string.offline_none, offlineQueue(tracks, 1) { false }.notice)
        assertNull(offlineQueue(tracks, 1) { true }.notice)
    }

    @Test fun privacyAndReset() {
        assertEquals(3, OnlineSearchSource.entries.map { it.sourceScope }.distinct().size)
        assertNull(explicitQuery(false, "music"))
        assertEquals("music", explicitQuery(true, " music "))
        for (input in listOf("https://example.org", "token abc", "RJ01234567", "01234567")) {
            assertNull(explicitQuery(true, input))
        }
        for (origin in listOf(SearchOrigin.AUTOMATIC, SearchOrigin.CLIPBOARD)) {
            assertNull(SearchHistoryAdmission.accept("music", origin))
        }
        with(AsmrBlockingFilters()) { assertFalse(shouldSkipAsmrSearch(site, language, excludeAi)) }
    }

    @Test fun watchLaterResolvesOnlyRequestedPartsAfterImportOrReuse() = runBlocking {
        val bv = "BV1rj1234567"
        val video = BiliVideoHit(bv, "title", "UP", "", 2000)
        val part = BiliPart(bv, 42, 1, "one", "UP", 1000, "")
        val request = BiliImportRequest(video, listOf(part.copy(cid = 43), part.copy(cid = 99)), BiliImportMode.SPLIT)
        val all = listOf(audio.copy(id = 1, bvid = bv, cid = 42), audio.copy(id = 2, bvid = bv, cid = 43))
        for (saved in listOf(false, true)) {
            var imported = false
            val lookedUp = mutableListOf<Pair<String, Long>>()
            val result = selectedBiliTracks(request, saved, {
                imported = true
                all
            }) { id, cid ->
                assertTrue(saved || imported)
                lookedUp += id to cid
                all.find { it.bvid == id && it.cid == cid }
            }
            assertEquals(!saved, imported)
            assertEquals(listOf(bv to 43L, bv to 99L), lookedUp)
            assertEquals(listOf(all.last()), result)
        }
    }

    @Test fun batchSelectionReadsOnlyCurrentAndExplicitDirectories() = runBlocking {
        val reads = mutableListOf<Long>()
        val direct = audio.copy(title = "z")
        val child = audio.copy(id = 6, folderId = 3, title = "a")
        val result = directBatchTracks(2, TrackSource.ASMR, effectiveLibrarySort(LibrarySort.ADDED, 1),
            setOf(4, 9), setOf(3)) { folder ->
            reads += folder
            when (folder) {
                2L -> listOf(direct, audio.copy(id = 5))
                3L -> listOf(child, audio.copy(id = 7, source = TrackSource.DLSITE))
                else -> error("unexpected descendant")
            }
        }
        assertEquals(listOf(2L, 3L), reads)
        assertEquals(listOf(child, direct), result)
    }

    @Test fun sharedFiltersSurviveNewWorkObserver() = runBlocking {
        val offline = MutableStateFlow(false)
        val subtitles = MutableStateFlow(false)
        val library = libraryFilterFlags(offline, subtitles)
        offline.value = true
        subtitles.value = true
        val work = libraryFilterFlags(offline, subtitles)
        assertEquals(true to true, work.first())
        offline.value = false
        assertEquals(false to true, library.first())
        assertEquals(library.first(), work.first())
    }

    @Test fun partClickCannotFallbackButBulkMaySkipFirstPart() {
        val parts = (1L..4L).map { audio.copy(id = it) }
        fun plan(id: Long?) = biliPlaybackPlan(parts, id, true) { it.id % 2L == 0L }
        assertEquals(listOf(2L, 4L), plan(null).items.map { it.id })
        assertEquals(0, plan(null).startIndex)
        assertEquals(1, plan(4).startIndex)
        assertEquals(-1, plan(3).startIndex)
        assertEquals(2, plan(4).skipped)
        assertEquals(R.string.offline_skipped, plan(4).notice)
        assertEquals(R.string.offline_none, biliPlaybackPlan(parts, null, true) { false }.notice)
        assertEquals(2, biliPlaybackPlan(parts, 3, false) { error("unexpected probe") }.startIndex)
    }

    @Test fun subtitleNamesRejectUnreadableLocalEvenWithRemoteFallback() {
        val file = LibraryFileEntity(1, 2, "a.srt", FileKind.TEXT, "remote", 0, 1, "hash")
        val names = readableSubtitleNames(listOf(file, file.copy(name = "missing.srt", localUri = "content:expired"),
            file.copy(name = "empty.vtt", localUri = ""), file.copy(name = "blank.srt", remoteUrl = " "),
            file.copy(name = "b.lrc", localUri = "ok"), file.copy(name = "cover.jpg"))) { it == "ok" }
        assertEquals(listOf("a.srt", "b.lrc"), names[2L])
    }

    @Test fun advancedPiecesKeepFirstPerKindAndGenreOrTrimmedName() {
        val tag = SearchPiece(PieceKind.TAG, "first", "17")
        val actor = SearchPiece(PieceKind.VA, "  name ")
        val circle = SearchPiece(PieceKind.CIRCLE, "name")
        assertEquals(listOf(tag, actor, circle), distinctSearchPieces(listOf(
            tag, tag.copy(name = "alias"), actor, actor.copy(name = "name"), circle,
        )))
    }

    @Test fun busyImportRejectsBothExplicitInputsWithoutStoringThem() = runBlocking {
        val release = CompletableDeferred<Unit>()
        val messages = mutableListOf<TextRef>()
        val controller = ClipboardImportController(this, object : ClipboardImportBackend {
            override suspend fun preview(target: ClipboardTarget) = ClipboardImportPreview(target, "work", null)
            override suspend fun chooseBiliParts(preview: ClipboardImportPreview) = error("unexpected")
            override suspend fun save(preview: ClipboardImportPreview, biliRequests: List<BiliImportRequest>): String {
                release.await()
                return "ok"
            }
        }, { null }, { fail() }, { messages += it })
        controller.submitManualInput("RJ01234567")
        yield()
        controller.confirm()
        try {
            controller.handleSharedText("RJ000001")
            controller.submitManualInput("RJ000002")
            assertEquals(List(2) { TextRef.Res(R.string.import_busy_notice) }, messages)
            assertEquals("RJ01234567", controller.state?.preview?.target?.id)
            assertTrue(controller.state?.busy == true)
        } finally { release.complete(Unit) }
    }

    @Test fun directoryOrSelectionInvalidationRejectsLateAndFrozenPreviews() {
        val slot = BatchPreviewSlot<Long>()
        val shown = summarizeBatch(emptyList(), 0, "engine")
        val old = Job()
        slot.begin(old)
        slot.dismiss()
        assertTrue(old.isCancelled)
        val fresh = Job()
        slot.begin(fresh)
        slot.publish(old, 1, shown)
        assertNull(slot.summary.value)
        slot.publish(fresh, 2, shown)
        assertSame(shown, slot.summary.value)
        slot.dismiss()
        assertNull(slot.summary.value)
        assertNull(slot.take(shown))
        val replacement = shown.copy()
        slot.begin(fresh)
        slot.publish(fresh, 3, replacement)
        assertNull(slot.take(shown))
        assertEquals(3L, slot.take(replacement))
        assertNull(slot.take(replacement))
        fresh.complete()
    }

    @Test fun setupPaths() {
        for (id in listOf(SENSE_VOICE_MODEL, PARAKEET_MODEL)) assertEquals(WhisperSetupPath.ON_DEVICE, whisperSetupPath(id))
        for (id in listOf(WHISPER_MODEL_GEMINI, WHISPER_MODEL_QWEN)) assertEquals(WhisperSetupPath.CLOUD, whisperSetupPath(id))
        assertEquals(WhisperSetupPath.SELF_HOSTED_LAN, whisperSetupPath(WHISPER_MODEL_QWEN3))
    }

    @Test fun boundedInspectionAndSerialSubmission() = runBlocking {
        val tracks = listOf(audio, audio, audio.copy(id = 6), audio.copy(id = 7, source = TrackSource.LOCAL))
        assertEquals(listOf(audio), batchTracks(tracks, setOf(6), TrackSource.ASMR))
        var active = 0
        var peak = 0
        val rows = inspectBatch((1..8).toList()) { n ->
            active++
            peak = maxOf(active, peak)
            yield()
            active--
            val target = SubtitlePrepTarget("key$n", "work", "title", TrackSource.ASMR, -1,
                n.toLong(), null, null, null, null, null)
            inspectReadiness(SubtitlePrepFacts(target, n != 2, true, n != 3, true, n == 4, true, n == 5, 10))
        }
        assertTrue(peak in 2..4)
        val summary = summarizeBatch(rows, 8, "engine")
        assertEquals(1, summary.unavailable)
        assertEquals(1, summary.needsDownload)
        assertEquals(1, summary.needsCloudAuthorization)
        assertEquals(1, summary.needsLocalNetworkPermission)
        val order = mutableListOf<Long?>()
        val count = submitBatch(rows + rows, false, false, null) {
            assertEquals(0, active++)
            yield()
            active--
            order += it.target.trackId
            if (it.target.trackId == 6L) WhisperStart.AlreadyRunning else WhisperStart.Started
        }
        assertEquals(listOf(1L, 6L, 7L, 8L), order)
        assertEquals(3, count)
        assertEquals(6, submitBatch(rows, true, true, null) { WhisperStart.Started })
    }
}
